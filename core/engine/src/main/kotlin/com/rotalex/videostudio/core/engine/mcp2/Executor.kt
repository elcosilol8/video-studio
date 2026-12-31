package com.rotalex.videostudio.core.engine.mcp2

/**
 * The execution pipeline every tool call passes through, in order:
 *
 *  1. resolve tool (unknown names get suggestions, never a guess)
 *  2. payload budget (size/depth/nodes) before any parsing-heavy work
 *  3. schema validation of arguments, defaults materialized
 *  4. policy: account, grant validity, deny rules, scope, project, risk tier
 *  5. approval gate (freeze call, human decides, fingerprint-bound consume)
 *  6. dry-run gate (plan token bound to arguments and state fingerprint)
 *  7. rate limit and quota check with the cost model estimate
 *  8. idempotency replay/conflict detection
 *  9. handler execution against state
 * 10. quota settlement, cost ledger, idempotency store, audit append
 *
 * Every exit path appends to the audit log, including denials. A call that
 * cannot be audited must not execute; here audit is in-memory and append
 * cannot fail, and the real adapter must preserve that ordering.
 */
data class CallRequest(
    val toolName: String,
    val arguments: JsonObject = JsonObject.EMPTY,
    val grant: Grant,
    val nowMs: Long,
    val dryRun: Boolean = false,
    val planToken: String? = null,
    val approvalId: String? = null,
    val idempotencyKey: String? = null,
    /** Internal recursion guard for recipes calling recipes. */
    val depth: Int = 0,
)

data class CallResult(
    val toolName: String,
    val payload: JsonObject,
    val effects: List<PlannedEffect>,
    val costUnits: Long,
    val auditId: String,
    val dryRun: Boolean,
    val plan: DryRunPlan? = null,
    val replayed: Boolean = false,
) {
    /** MCP tool result content: structured content plus a text rendering. */
    fun toToolResultJson(): JsonObject =
        jObj(
            "content" to
                jArr(
                    jObj("type" to jStr("text"), "text" to jStr(payload.pretty())),
                ),
            "structuredContent" to payload,
            "isError" to jBool(false),
            "_meta" to
                jObj(
                    "toolName" to jStr(toolName),
                    "costUnits" to jNum(costUnits),
                    "auditId" to jStr(auditId),
                    "dryRun" to jBool(dryRun),
                    "replayed" to jBool(replayed),
                    "effects" to JsonArray(effects.map { it.toJson() }),
                ),
        )
}

class OperationExecutor(
    val registry: OperationRegistry = OperationCatalog.registry,
    private val handlers: Map<String, OperationHandler> = FactoryHandlers.handlers,
    val state: FactoryState = FactoryState(),
    val audit: AuditLog = AuditLog(),
    val approvals: ApprovalStore = ApprovalStore(),
    val quotas: QuotaManager = QuotaManager.creatorDefaults(),
    val rateLimiter: RateLimiter = RateLimiter(),
    val idempotency: IdempotencyStore = IdempotencyStore(),
    val planStore: PlanStore = PlanStore(),
    private val policy: PolicyEngine = PolicyEngine(),
    private val approvalPolicy: ApprovalPolicy = ApprovalPolicy(),
    private val budget: PayloadBudget = PayloadBudget.DEFAULT,
    val costLedger: CostLedger = CostLedger(),
) {
    private val planner = DryRunPlanner(planStore)

    fun call(request: CallRequest): Outcome<CallResult> {
        val startedAt = request.nowMs
        val descriptor =
            registry.get(request.toolName)
                ?: return deny(request, null, registry.requireFailure(request.toolName), startedAt)
        val grant = request.grant

        // 2. Payload budget.
        budget.checkArguments(request.arguments).failureOrNull()?.let {
            return deny(request, descriptor, it, startedAt)
        }

        // 3. Schema validation, then defaults.
        val validation = descriptor.validateArgs(request.arguments)
        if (!validation.isValid) {
            return deny(request, descriptor, McpFailure.validation(validation.violations), startedAt)
        }
        val effectiveArgs = descriptor.effectiveArgs(request.arguments)
        val estimatedCost = descriptor.costModel.estimate(effectiveArgs)

        // 4. Policy.
        val access =
            AccessRequest(
                accountId = grant.accountId,
                principalId = grant.principalId,
                toolName = descriptor.name,
                requiredScope = descriptor.scope,
                riskTier = descriptor.riskTier,
                projectId = descriptor.projectIdOf(effectiveArgs),
                estimatedCostUnits = estimatedCost,
            )
        val decision =
            policy.evaluate(
                grant,
                access,
                request.nowMs,
                hasPlanToken = request.planToken != null || request.dryRun,
            )
        if (decision is AccessDecision.Denied) {
            return deny(
                request,
                descriptor,
                McpFailure.permissionDenied(descriptor.name, decision.reason, descriptor.scope.toString()),
                startedAt,
            )
        }
        // 4b. Idempotency replay: a retry of an already-executed call
        // executes nothing, so it must not be stopped by the dry-run,
        // approval or plan gates below (policy/scope above still applies).
        if (!request.dryRun && request.idempotencyKey != null) {
            IdempotencyStore
                .validateKey(request.idempotencyKey)
                .failureOrNull()
                ?.let { return deny(request, descriptor, it, startedAt) }
            when (
                val lookup =
                    idempotency.lookup(
                        grant.accountId,
                        grant.principalId,
                        request.idempotencyKey,
                        descriptor.name,
                        effectiveArgs,
                        request.nowMs,
                    )
            ) {
                is IdempotencyStore.Lookup.Replay -> {
                    val entry =
                        audit.append(
                            AuditAppendRequest(
                                atMs = request.nowMs,
                                accountId = grant.accountId,
                                principalId = grant.principalId,
                                principalKind = grant.principalKind,
                                grantId = grant.id,
                                toolName = descriptor.name,
                                outcome = AuditOutcome.REPLAYED,
                                riskTier = descriptor.riskTier,
                                arguments = effectiveArgs,
                                idempotencyKey = request.idempotencyKey,
                            ),
                        )
                    return Outcome.ok(
                        CallResult(
                            toolName = descriptor.name,
                            payload = lookup.stored.result,
                            effects = emptyList(),
                            costUnits = 0,
                            auditId = entry.id,
                            dryRun = false,
                            replayed = true,
                        ),
                    )
                }
                is IdempotencyStore.Lookup.Conflict -> return deny(
                    request,
                    descriptor,
                    McpFailure(
                        ErrorKind.IDEMPOTENCY_CONFLICT,
                        "idempotency_conflict",
                        "idempotency key was already used for a different call",
                        hint = "Use a fresh key for a new call; reuse a key only to retry the identical call.",
                    ),
                    startedAt,
                )
                IdempotencyStore.Lookup.Miss -> Unit
            }
        }

        if (decision is AccessDecision.NeedsDryRun && !request.dryRun && request.planToken == null) {
            return deny(
                request,
                descriptor,
                McpFailure.dryRunRequired(descriptor.name, decision.reason),
                startedAt,
            )
        }

        val context =
            CallContext(
                accountId = grant.accountId,
                principalId = grant.principalId,
                principalKind = grant.principalKind,
                grant = grant,
                nowMs = request.nowMs,
                dryRun = request.dryRun,
                audit = audit,
                approvals = approvals,
                quotas = quotas,
            )
        val handler =
            handlers[descriptor.name]
                ?: return deny(
                    request,
                    descriptor,
                    McpFailure.internal("no handler registered for ${descriptor.name}"),
                    startedAt,
                )

        // Dry-run: plan against a snapshot, audit, return the plan.
        if (request.dryRun) {
            val planOutcome =
                planner.plan(descriptor, effectiveArgs, state, grant.accountId, request.nowMs) { snapshot ->
                    handler.handle(context.copy(dryRun = true), snapshot, effectiveArgs)
                }
            return when (planOutcome) {
                is Outcome.Err -> deny(request, descriptor, planOutcome.failure, startedAt, dryRun = true)
                is Outcome.Ok -> {
                    val plan = planOutcome.value
                    val entry =
                        audit.append(
                            AuditAppendRequest(
                                atMs = request.nowMs,
                                accountId = grant.accountId,
                                principalId = grant.principalId,
                                principalKind = grant.principalKind,
                                grantId = grant.id,
                                toolName = descriptor.name,
                                outcome = AuditOutcome.DRY_RUN,
                                riskTier = descriptor.riskTier,
                                arguments = effectiveArgs,
                                costUnits = 0,
                                planToken = plan.token,
                            ),
                        )
                    costLedger.record(
                        CostEntry(
                            request.nowMs,
                            grant.accountId,
                            grant.principalId,
                            descriptor.name,
                            estimatedCost,
                            0,
                            dryRun = true,
                        ),
                    )
                    Outcome.ok(
                        CallResult(
                            toolName = descriptor.name,
                            payload = plan.toJson(),
                            effects = plan.effects,
                            costUnits = 0,
                            auditId = entry.id,
                            dryRun = true,
                            plan = plan,
                        ),
                    )
                }
            }
        }

        // 5. Approval gate.
        val needsApproval =
            decision is AccessDecision.NeedsApproval ||
                approvalPolicy.needsApproval(descriptor.riskTier, estimatedCost, grant)
        if (needsApproval && descriptor.riskTier != RiskTier.READ) {
            if (request.approvalId == null) {
                return requestApproval(request, descriptor, effectiveArgs, estimatedCost, context, handler)
            }
            val consumed =
                approvals.consume(
                    grant.accountId,
                    request.approvalId,
                    descriptor.name,
                    effectiveArgs,
                    request.nowMs,
                )
            consumed.failureOrNull()?.let { return deny(request, descriptor, it, startedAt) }
        }

        // 6. Plan token, when supplied or required.
        if (request.planToken != null) {
            val currentFingerprint = state.fingerprint(grant.accountId)
            val consumed =
                planStore.consume(
                    request.planToken,
                    descriptor.name,
                    effectiveArgs,
                    currentFingerprint,
                    request.nowMs,
                )
            consumed.failureOrNull()?.let { return deny(request, descriptor, it, startedAt) }
        }

        // 7. Rate limit + quota.
        rateLimiter
            .check(grant.principalId, descriptor.riskTier, request.nowMs)
            .failureOrNull()
            ?.let { return deny(request, descriptor, it, startedAt) }
        val quotaScopes = quotaScopesFor(descriptor, estimatedCost)
        for ((scope, amount) in quotaScopes) {
            quotas
                .check(grant.accountId, grant.principalId, scope, amount, request.nowMs)
                .failureOrNull()
                ?.let { return deny(request, descriptor, it, startedAt) }
        }

        // 8. Execute. recipes.run is intercepted so steps go through this pipeline.
        val handlerOutcome: Outcome<HandlerResult> =
            if (descriptor.name == "recipes.run") {
                runRecipe(request, effectiveArgs, context)
            } else {
                Outcome.catching { handler.handle(context, state, effectiveArgs) }
            }
        val handlerResult =
            when (handlerOutcome) {
                is Outcome.Err -> return deny(request, descriptor, handlerOutcome.failure, startedAt, failed = true)
                is Outcome.Ok -> handlerOutcome.value
            }

        // 10. Settle.
        val actualCost = handlerResult.actualCostUnits ?: estimatedCost
        for ((scope, amount) in quotaScopes) {
            val settled = if (scope == QuotaScope.COST_UNITS) actualCost else amount
            quotas.consume(grant.accountId, grant.principalId, scope, settled, request.nowMs)
        }
        costLedger.record(
            CostEntry(
                request.nowMs,
                grant.accountId,
                grant.principalId,
                descriptor.name,
                estimatedCost,
                actualCost,
                dryRun = false,
            ),
        )
        val payload = budget.fitResult(handlerResult.payload) as? JsonObject ?: handlerResult.payload
        if (request.idempotencyKey != null) {
            idempotency.store(
                grant.accountId,
                grant.principalId,
                request.idempotencyKey,
                descriptor.name,
                effectiveArgs,
                payload,
                request.nowMs,
            )
        }
        val entry =
            audit.append(
                AuditAppendRequest(
                    atMs = request.nowMs,
                    accountId = grant.accountId,
                    principalId = grant.principalId,
                    principalKind = grant.principalKind,
                    grantId = grant.id,
                    toolName = descriptor.name,
                    outcome = AuditOutcome.ALLOWED,
                    riskTier = descriptor.riskTier,
                    arguments = effectiveArgs,
                    costUnits = actualCost,
                    approvalId = request.approvalId,
                    planToken = request.planToken,
                    idempotencyKey = request.idempotencyKey,
                ),
            )
        return Outcome.ok(
            CallResult(
                toolName = descriptor.name,
                payload = payload,
                effects = handlerResult.effects,
                costUnits = actualCost,
                auditId = entry.id,
                dryRun = false,
            ),
        )
    }

    private fun quotaScopesFor(
        descriptor: OperationDescriptor,
        estimatedCost: Long,
    ): List<Pair<QuotaScope, Long>> {
        val scopes = ArrayList<Pair<QuotaScope, Long>>()
        scopes.add(QuotaScope.TOOL_CALLS to 1L)
        // Cost is settled with the actual figure; check uses the estimate.
        scopes.add(QuotaScope.COST_UNITS to estimatedCost.coerceAtLeast(0))
        when {
            descriptor.name.startsWith("renders.") && descriptor.riskTier == RiskTier.EXPENSIVE ->
                scopes.add(QuotaScope.RENDER_UNITS to 1L)
            descriptor.name.startsWith("publish.") && descriptor.riskTier == RiskTier.PUBLISH ->
                scopes.add(QuotaScope.PUBLISHES to 1L)
        }
        return scopes
    }

    private fun requestApproval(
        request: CallRequest,
        descriptor: OperationDescriptor,
        effectiveArgs: JsonObject,
        estimatedCost: Long,
        context: CallContext,
        handler: OperationHandler,
    ): Outcome<CallResult> {
        // Plan first so the human sees exact effects; a call that would fail
        // anyway should fail now, not after approval.
        val planOutcome =
            planner.plan(descriptor, effectiveArgs, state, request.grant.accountId, request.nowMs) { snapshot ->
                handler.handle(context.copy(dryRun = true), snapshot, effectiveArgs)
            }
        val plan =
            when (planOutcome) {
                is Outcome.Err -> return deny(request, descriptor, planOutcome.failure, request.nowMs, failed = true)
                is Outcome.Ok -> planOutcome.value
            }
        val approval =
            approvals.create(
                accountId = request.grant.accountId,
                requestedBy = request.grant.principalId,
                requestedByKind = request.grant.principalKind,
                toolName = descriptor.name,
                arguments = effectiveArgs,
                effects = plan.effects,
                costUnits = estimatedCost,
                riskTier = descriptor.riskTier,
                reason = "${descriptor.title}: ${plan.summary()}",
                nowMs = request.nowMs,
                expiryMs = approvalPolicy.expiryMs,
                quorum = approvalPolicy.quorumFor(descriptor.riskTier),
            )
        audit.append(
            AuditAppendRequest(
                atMs = request.nowMs,
                accountId = request.grant.accountId,
                principalId = request.grant.principalId,
                principalKind = request.grant.principalKind,
                grantId = request.grant.id,
                toolName = descriptor.name,
                outcome = AuditOutcome.APPROVAL_REQUESTED,
                riskTier = descriptor.riskTier,
                arguments = effectiveArgs,
                costUnits = estimatedCost,
                approvalId = approval.id,
                planToken = plan.token,
            ),
        )
        return Outcome.err(McpFailure.approvalRequired(approval.id, descriptor.name))
    }

    private fun runRecipe(
        request: CallRequest,
        effectiveArgs: JsonObject,
        context: CallContext,
    ): Outcome<HandlerResult> {
        if (request.depth >= MAX_RECIPE_DEPTH) {
            return Outcome.err(
                McpFailure.unsupported("recipes cannot nest deeper than $MAX_RECIPE_DEPTH levels"),
            )
        }
        val recipeId = effectiveArgs.string("recipeId")!!
        val record =
            state.get(Collection.RECIPES, request.grant.accountId, recipeId)
                ?: return Outcome.err(McpFailure.notFound("recipe", recipeId))
        val definition = record.fields.obj("definition") ?: JsonObject.EMPTY
        val recipe =
            when (val decoded = RecipeCodec.decode(definition, record.string("name") ?: "recipe")) {
                is Outcome.Err -> return decoded
                is Outcome.Ok -> decoded.value
            }
        val variables = effectiveArgs.obj("variables") ?: JsonObject.EMPTY
        val runner = RecipeRunner(this)
        val report = runner.run(recipe, variables, request.grant, request.nowMs, depth = request.depth + 1)
        return when (report) {
            is Outcome.Err -> report
            is Outcome.Ok ->
                Outcome.ok(
                    HandlerResult(
                        payload = report.value.toJson().with("recipeId", jStr(recipeId)),
                        effects = report.value.stepResults.flatMap { it.effects },
                        actualCostUnits = report.value.totalCostUnits,
                    ),
                )
        }
    }

    private fun deny(
        request: CallRequest,
        descriptor: OperationDescriptor?,
        failure: McpFailure,
        atMs: Long,
        dryRun: Boolean = false,
        failed: Boolean = false,
    ): Outcome<CallResult> {
        audit.append(
            AuditAppendRequest(
                atMs = atMs,
                accountId = request.grant.accountId,
                principalId = request.grant.principalId,
                principalKind = request.grant.principalKind,
                grantId = request.grant.id,
                toolName = request.toolName,
                outcome =
                    when {
                        dryRun -> AuditOutcome.DRY_RUN
                        failed -> AuditOutcome.FAILED
                        else -> AuditOutcome.DENIED
                    },
                riskTier = descriptor?.riskTier ?: RiskTier.READ,
                arguments = request.arguments,
                errorCode = failure.code,
                approvalId = request.approvalId,
                planToken = request.planToken,
                idempotencyKey = request.idempotencyKey,
            ),
        )
        return Outcome.err(failure)
    }

    /** Tools visible to a grant, for tools/list filtering. */
    fun visibleTools(
        grant: Grant,
        nowMs: Long,
    ): List<OperationDescriptor> = policy.visibleTools(grant, registry.all(), nowMs)

    companion object {
        const val MAX_RECIPE_DEPTH = 3
    }
}

/** Helper so unknown-tool errors carry suggestions without throwing. */
private fun OperationRegistry.requireFailure(name: String): McpFailure =
    McpFailure(
        ErrorKind.METHOD_NOT_FOUND,
        "unknown_tool",
        "tool '$name' does not exist",
        details = jObj("tool" to jStr(name), "suggestions" to suggestionsFor(name).toJsonArray()),
        hint = "Call tools/list to see the available tools; do not invent tool names.",
    )
