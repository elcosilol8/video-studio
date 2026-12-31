package com.rotalex.videostudio.core.engine.mcp2

/**
 * Dry-run planning.
 *
 * Before an AI agent writes, it can ask "what would this do?" and get a plan:
 * planned effects, field-level diffs against current state, cost estimate,
 * risk assessment, warnings and preconditions. The plan carries a token
 * bound to (tool, effective arguments, state fingerprint, expiry). Applying
 * with that token proves the agent reviewed this exact call against this
 * exact state; if state moved meanwhile, the token is stale and the agent
 * must re-plan instead of blindly applying.
 *
 * Planning executes the handler against a snapshot of [FactoryState], so the
 * plan is faithful by construction — the same code path as apply, minus
 * commit. Handlers must therefore be pure with respect to state they are
 * given (no external side effects); external effects (publish, notify) are
 * reported as planned effects, not performed.
 */
data class DryRunPlan(
    val token: String,
    val toolName: String,
    val arguments: JsonObject,
    val argumentsFingerprint: String,
    val stateFingerprintBefore: String,
    val effects: List<PlannedEffect>,
    val stateDiff: List<JsonChange>,
    val estimatedCostUnits: Long,
    val riskTier: RiskTier,
    val warnings: List<String>,
    val preconditions: List<PreconditionResult>,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    /** Result the handler produced against the snapshot (ids may differ at apply). */
    val previewResult: JsonObject,
) {
    val hasIrreversibleEffects: Boolean get() = effects.any { !it.reversible }
    val destructiveEffects: List<PlannedEffect>
        get() = effects.filter { it.kind == EffectKind.DELETE || it.kind == EffectKind.PUBLISH }
    val preconditionsOk: Boolean get() = preconditions.all { it.satisfied }

    fun riskScore(): Int {
        var score = riskTier.level * 10
        score += destructiveEffects.size * 15
        if (hasIrreversibleEffects) score += 20
        score += effects.size.coerceAtMost(10)
        if (estimatedCostUnits > 1_000) score += 10
        if (estimatedCostUnits > 10_000) score += 10
        if (!preconditionsOk) score += 25
        return score.coerceAtMost(100)
    }

    fun riskLabel(): String =
        when {
            riskScore() < 15 -> "low"
            riskScore() < 35 -> "moderate"
            riskScore() < 60 -> "high"
            else -> "critical"
        }

    fun summary(): String =
        buildString {
            append(toolName).append(" plan (").append(riskLabel()).append(" risk, ")
            append(estimatedCostUnits).append(" cost units): ")
            if (effects.isEmpty()) {
                append("no state changes")
            } else {
                append(effects.joinToString("; ") { it.summary })
            }
            if (warnings.isNotEmpty()) append(" Warnings: ").append(warnings.joinToString("; "))
        }

    fun toJson(): JsonObject =
        jObj(
            "planToken" to jStr(token),
            "toolName" to jStr(toolName),
            "arguments" to (Redactor.redactJson(arguments) as JsonObject),
            "effects" to JsonArray(effects.map { it.toJson() }),
            "stateDiff" to
                JsonArray(
                    stateDiff.take(200).map {
                        jObj(
                            "pointer" to jStr(it.pointer),
                            "kind" to jStr(it.kind.name.lowercase()),
                            "before" to (it.before ?: JsonNull),
                            "after" to (it.after ?: JsonNull),
                        )
                    },
                ),
            "stateDiffTruncated" to jBool(stateDiff.size > 200),
            "estimatedCostUnits" to jNum(estimatedCostUnits),
            "riskTier" to jStr(riskTier.label),
            "riskScore" to jNum(riskScore()),
            "riskLabel" to jStr(riskLabel()),
            "warnings" to warnings.toJsonArray(),
            "preconditions" to JsonArray(preconditions.map { it.toJson() }),
            "preconditionsOk" to jBool(preconditionsOk),
            "createdAtMs" to jNum(createdAtMs),
            "expiresAtMs" to jNum(expiresAtMs),
            "previewResult" to previewResult,
            "summary" to jStr(summary()),
        )
}

data class PreconditionResult(
    val name: String,
    val satisfied: Boolean,
    val detail: String,
) {
    fun toJson(): JsonObject =
        jObj(
            "name" to jStr(name),
            "satisfied" to jBool(satisfied),
            "detail" to jStr(detail),
        )
}

/** Stores plans and validates tokens at apply time. */
class PlanStore(
    private val ttlMs: Long = 10 * 60 * 1_000L,
    private val seed: Long = 23L,
) {
    private val plans = LinkedHashMap<String, DryRunPlan>()
    private val rng = SeededRng(seed)
    private var sequence = 0L

    fun nextToken(): String {
        sequence++
        return "plan_${sequence.toString(36).padStart(4, '0')}${rng.nextHex(12)}"
    }

    fun store(plan: DryRunPlan) {
        plans[plan.token] = plan
    }

    fun get(token: String): DryRunPlan? = plans[token]

    /**
     * Validates that [token] authorizes applying [toolName] with [arguments]
     * against a state whose fingerprint is [currentStateFingerprint].
     * Consumes the plan on success: a token applies once.
     */
    fun consume(
        token: String,
        toolName: String,
        arguments: JsonObject,
        currentStateFingerprint: String,
        nowMs: Long,
    ): Outcome<DryRunPlan> {
        val plan =
            plans[token] ?: return Outcome.err(
                McpFailure(
                    ErrorKind.DRY_RUN_REQUIRED,
                    "unknown_plan_token",
                    "plan token '$token' is unknown; run a dry-run first",
                    hint = "Call the tool with dryRun=true and apply with the returned planToken.",
                ),
            )
        if (nowMs >= plan.expiresAtMs) {
            plans.remove(token)
            return Outcome.err(
                McpFailure(
                    ErrorKind.DRY_RUN_REQUIRED,
                    "plan_token_expired",
                    "plan token expired; state may have changed since planning",
                    hint = "Re-run the dry-run to get a fresh plan.",
                ),
            )
        }
        if (plan.toolName != toolName || plan.argumentsFingerprint != Sha256.fingerprint(arguments)) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.DRY_RUN_REQUIRED,
                    "plan_token_mismatch",
                    "plan token was issued for a different call",
                    details = jObj("plannedTool" to jStr(plan.toolName)),
                    hint = "Apply exactly the planned arguments, or plan the new call.",
                ),
            )
        }
        if (plan.stateFingerprintBefore != currentStateFingerprint) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.CONFLICT,
                    "plan_state_stale",
                    "factory state changed since this plan was made; the plan no longer describes reality",
                    hint = "Re-run the dry-run against current state and review the new diff.",
                ),
            )
        }
        plans.remove(token)
        return Outcome.ok(plan)
    }

    fun prune(nowMs: Long): Int {
        val expired = plans.values.filter { nowMs >= it.expiresAtMs }.map { it.token }
        expired.forEach { plans.remove(it) }
        return expired.size
    }

    val size: Int get() = plans.size

    fun ttlMs(): Long = ttlMs
}

/**
 * Builds plans by running a handler against a snapshot. [execute] is the same
 * handler invocation used at apply time, parameterized by state.
 */
class DryRunPlanner(
    private val planStore: PlanStore,
) {
    fun plan(
        descriptor: OperationDescriptor,
        arguments: JsonObject,
        state: FactoryState,
        accountId: String,
        nowMs: Long,
        execute: (FactoryState) -> HandlerResult,
    ): Outcome<DryRunPlan> {
        if (!descriptor.supportsDryRun) {
            return Outcome.err(
                McpFailure.unsupported("tool '${descriptor.name}' does not support dry-run planning"),
            )
        }
        val beforeJson = state.toJson(accountId)
        val beforeFingerprint = Sha256.fingerprint(beforeJson)
        val snapshot = state.snapshot()
        val result =
            try {
                execute(snapshot)
            } catch (e: McpFailure) {
                return Outcome.err(e)
            }
        val afterJson = snapshot.toJson(accountId)
        val diff = JsonDiff.diff(beforeJson, afterJson)
        val warnings = ArrayList<String>()
        if (descriptor.riskTier == RiskTier.PUBLISH) {
            warnings.add("This publishes outside the factory; the audience will see it.")
        }
        if (result.effects.any { !it.reversible }) {
            warnings.add(
                "Some effects are irreversible: " +
                    result.effects.filter { !it.reversible }.joinToString(", ") { it.summary },
            )
        }
        val estimated = descriptor.costModel.estimate(arguments)
        if (estimated > 10_000) warnings.add("High estimated cost: $estimated units.")
        if (diff.isEmpty() && descriptor.riskTier != RiskTier.READ) {
            warnings.add("Plan produces no state change; the call may be a no-op.")
        }
        val plan =
            DryRunPlan(
                token = planStore.nextToken(),
                toolName = descriptor.name,
                arguments = arguments,
                argumentsFingerprint = Sha256.fingerprint(arguments),
                stateFingerprintBefore = beforeFingerprint,
                effects = result.effects,
                stateDiff = diff,
                estimatedCostUnits = estimated,
                riskTier = descriptor.riskTier,
                warnings = warnings,
                preconditions = result.preconditions,
                createdAtMs = nowMs,
                expiresAtMs = nowMs + planStore.ttlMs(),
                previewResult = result.payload,
            )
        planStore.store(plan)
        return Outcome.ok(plan)
    }
}

/** What a handler returns: payload for the caller plus declared effects. */
data class HandlerResult(
    val payload: JsonObject,
    val effects: List<PlannedEffect> = emptyList(),
    val preconditions: List<PreconditionResult> = emptyList(),
    /** Actual cost when it differs from the estimate; null means "as estimated". */
    val actualCostUnits: Long? = null,
)

/** Context handed to handlers; everything a handler may legitimately need. */
data class CallContext(
    val accountId: String,
    val principalId: String,
    val principalKind: PrincipalKind,
    val grant: Grant,
    val nowMs: Long,
    val dryRun: Boolean,
    val audit: AuditLog,
    val approvals: ApprovalStore,
    val quotas: QuotaManager,
)

fun interface OperationHandler {
    fun handle(
        context: CallContext,
        state: FactoryState,
        args: JsonObject,
    ): HandlerResult
}
