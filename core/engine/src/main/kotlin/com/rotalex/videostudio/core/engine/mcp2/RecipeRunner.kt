package com.rotalex.videostudio.core.engine.mcp2

/**
 * Recipe execution with checkpoints, compensation and approval gates.
 *
 * Each step runs through [OperationExecutor.call], so permissions, dry-run
 * gates, quotas, idempotency and audit apply to recipe steps exactly as to
 * direct calls — a recipe is never a privilege-escalation path. Step outputs
 * bind into scope as `steps.<id>` (and `<bindAs>`), conditions skip steps,
 * loops are bounded, failures trigger compensations in reverse order, and a
 * checkpoint after every step lets a paused run (approval gate) resume
 * without re-running completed work.
 */
enum class StepStatus(
    val label: String,
) {
    SUCCEEDED("succeeded"),
    FAILED("failed"),
    SKIPPED("skipped"),
    COMPENSATED("compensated"),
    WAITING_APPROVAL("waiting_approval"),
}

data class StepResult(
    val stepId: String,
    val title: String,
    val toolName: String,
    val status: StepStatus,
    val output: JsonObject? = null,
    val effects: List<PlannedEffect> = emptyList(),
    val costUnits: Long = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val approvalId: String? = null,
    val attempts: Int = 1,
) {
    fun toJson(): JsonObject =
        jObj(
            "stepId" to jStr(stepId),
            "title" to jStr(title),
            "toolName" to jStr(toolName),
            "status" to jStr(status.label),
            "output" to (output ?: JsonNull),
            "costUnits" to jNum(costUnits),
            "errorCode" to errorCode.toJson(),
            "errorMessage" to errorMessage.toJson(),
            "approvalId" to approvalId.toJson(),
            "attempts" to jNum(attempts),
        )
}

enum class RunStatus(
    val label: String,
) {
    SUCCEEDED("succeeded"),
    FAILED("failed"),
    WAITING_APPROVAL("waiting_approval"),
    PARTIAL("partial"),
}

data class RecipeRunReport(
    val recipeName: String,
    val status: RunStatus,
    val stepResults: List<StepResult>,
    val totalCostUnits: Long,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    /** Scope snapshot for resume; contains variables and step outputs. */
    val checkpoint: JsonObject,
    val compensatedStepIds: List<String> = emptyList(),
) {
    fun toJson(): JsonObject =
        jObj(
            "recipeName" to jStr(recipeName),
            "status" to jStr(status.label),
            "steps" to JsonArray(stepResults.map { it.toJson() }),
            "totalCostUnits" to jNum(totalCostUnits),
            "startedAtMs" to jNum(startedAtMs),
            "finishedAtMs" to jNum(finishedAtMs),
            "compensatedStepIds" to compensatedStepIds.toJsonArray(),
        )
}

class RecipeRunner(
    private val executor: OperationExecutor,
) {
    /**
     * Runs [recipe]. When [resumeFrom] is given (a checkpoint from a report
     * that waited on approval), steps already succeeded are skipped and their
     * outputs restored into scope.
     */
    fun run(
        recipe: Recipe,
        variables: JsonObject,
        grant: Grant,
        nowMs: Long,
        depth: Int = 0,
        resumeFrom: JsonObject? = null,
        approvalIds: Map<String, String> = emptyMap(),
    ): Outcome<RecipeRunReport> {
        val problems = RecipeValidator.validate(recipe, executor.registry)
        if (problems.isNotEmpty()) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.VALIDATION_FAILED,
                    "recipe_invalid",
                    "recipe '${recipe.name}' is invalid: " + problems.joinToString("; "),
                ),
            )
        }
        val bound =
            when (val outcome = RecipePlanner.bindVariables(recipe, variables)) {
                is Outcome.Err -> return outcome
                is Outcome.Ok -> outcome.value
            }
        val ordered =
            when (val outcome = RecipeValidator.executionOrder(recipe)) {
                is Outcome.Err -> return outcome
                is Outcome.Ok -> outcome.value
            }

        // Scope: variables at top level, step outputs under "steps".
        val scopeFields = LinkedHashMap<String, JsonValue>()
        scopeFields.putAll(bound.fields)
        val stepOutputs = LinkedHashMap<String, JsonValue>()
        val completedStepIds = HashSet<String>()
        if (resumeFrom != null) {
            resumeFrom.obj("steps")?.fields?.let { stepOutputs.putAll(it) }
            resumeFrom.stringList("completedStepIds")?.let { completedStepIds.addAll(it) }
            // Restore bindAs aliases too.
            resumeFrom.obj("aliases")?.fields?.let { scopeFields.putAll(it) }
        }
        scopeFields["steps"] = JsonObject(stepOutputs)

        val results = ArrayList<StepResult>()
        val compensations = ArrayDeque<Pair<ToolStep, JsonObject>>()
        var totalCost = 0L
        var failure: McpFailure? = null
        var waitingApproval: String? = null

        fun currentScope(): JsonObject {
            scopeFields["steps"] = JsonObject(stepOutputs)
            return JsonObject(scopeFields)
        }

        fun checkpoint(): JsonObject =
            jObj(
                "steps" to JsonObject(stepOutputs),
                "completedStepIds" to completedStepIds.sorted().toJsonArray(),
                "aliases" to
                    JsonObject(
                        scopeFields.filterKeys { it != "steps" && it !in bound.fields },
                    ),
            )

        for (step in ordered) {
            if (step.id in completedStepIds) {
                results.add(
                    StepResult(
                        step.id,
                        step.title,
                        toolNameOf(step),
                        StepStatus.SKIPPED,
                        output = stepOutputs[step.id] as? JsonObject,
                    ),
                )
                continue
            }
            if (failure != null || waitingApproval != null) break

            when (step) {
                is ApprovalGateStep -> {
                    val approvalId = approvalIds[step.id]
                    if (approvalId == null) {
                        // Freeze a synthetic approval for the gate itself.
                        val approval =
                            executor.approvals.create(
                                accountId = grant.accountId,
                                requestedBy = grant.principalId,
                                requestedByKind = grant.principalKind,
                                toolName = "recipes.gate.${step.id}",
                                arguments = jObj("message" to jStr(step.message)),
                                effects = emptyList(),
                                costUnits = 0,
                                riskTier = RiskTier.WRITE,
                                reason = step.message,
                                nowMs = nowMs,
                                expiryMs = 24 * 60 * 60 * 1_000L,
                                quorum = 1,
                            )
                        waitingApproval = approval.id
                        results.add(
                            StepResult(
                                step.id,
                                step.title,
                                "(approval gate)",
                                StepStatus.WAITING_APPROVAL,
                                approvalId = approval.id,
                            ),
                        )
                    } else {
                        val approval = executor.approvals.get(grant.accountId, approvalId)
                        if (approval == null || !approval.isExecutableAt(nowMs)) {
                            waitingApproval = approvalId
                            results.add(
                                StepResult(
                                    step.id,
                                    step.title,
                                    "(approval gate)",
                                    StepStatus.WAITING_APPROVAL,
                                    approvalId = approvalId,
                                ),
                            )
                        } else {
                            completedStepIds.add(step.id)
                            stepOutputs[step.id] = jObj("approved" to jBool(true))
                            results.add(
                                StepResult(step.id, step.title, "(approval gate)", StepStatus.SUCCEEDED),
                            )
                        }
                    }
                }
                is ToolStep -> {
                    val outcome =
                        runToolStep(
                            step,
                            currentScope(),
                            grant,
                            nowMs,
                            depth,
                            approvalId = approvalIds[step.id],
                        )
                    results.add(outcome.result)
                    totalCost += outcome.result.costUnits
                    when (outcome.result.status) {
                        StepStatus.SUCCEEDED -> {
                            completedStepIds.add(step.id)
                            outcome.output?.let { output ->
                                stepOutputs[step.id] = output
                                step.bindAs?.let { alias -> scopeFields[alias] = output }
                            }
                            if (step.compensationTool != null) {
                                compensations.addLast(step to currentScope())
                            }
                        }
                        StepStatus.WAITING_APPROVAL -> waitingApproval = outcome.result.approvalId
                        StepStatus.FAILED -> {
                            if (!step.continueOnError) {
                                failure = outcome.failure
                            }
                        }
                        else -> Unit
                    }
                }
                is ForEachStep -> {
                    val loopOutcome =
                        runForEach(
                            step,
                            currentScope(),
                            grant,
                            nowMs,
                            depth,
                            approvalIds,
                        )
                    results.addAll(loopOutcome.results)
                    totalCost += loopOutcome.results.sumOf { it.costUnits }
                    if (loopOutcome.failure != null) {
                        failure = loopOutcome.failure
                    } else if (loopOutcome.waitingApproval != null) {
                        waitingApproval = loopOutcome.waitingApproval
                    } else {
                        completedStepIds.add(step.id)
                        stepOutputs[step.id] =
                            jObj(
                                "iterations" to jNum(loopOutcome.results.count { it.status == StepStatus.SUCCEEDED }),
                            )
                    }
                }
            }
        }

        // Compensation on failure, reverse order, best effort but reported.
        val compensated = ArrayList<String>()
        if (failure != null) {
            while (compensations.isNotEmpty()) {
                val (step, scopeAtStep) = compensations.removeLast()
                val compensationTool = step.compensationTool ?: continue
                val rendered =
                    Templates
                        .render(step.compensationArguments, scopeAtStep)
                        .valueOrNull() as? JsonObject ?: JsonObject.EMPTY
                val outcome =
                    executor.call(
                        CallRequest(
                            toolName = compensationTool,
                            arguments = rendered,
                            grant = grant,
                            nowMs = nowMs,
                            depth = depth,
                        ),
                    )
                if (outcome.isOk) compensated.add(step.id)
            }
        }

        val status =
            when {
                waitingApproval != null -> RunStatus.WAITING_APPROVAL
                failure != null && results.any { it.status == StepStatus.SUCCEEDED } -> RunStatus.PARTIAL
                failure != null -> RunStatus.FAILED
                results.any { it.status == StepStatus.FAILED } -> RunStatus.PARTIAL
                else -> RunStatus.SUCCEEDED
            }
        return Outcome.ok(
            RecipeRunReport(
                recipeName = recipe.name,
                status = status,
                stepResults = results,
                totalCostUnits = totalCost,
                startedAtMs = nowMs,
                finishedAtMs = nowMs,
                checkpoint = checkpoint(),
                compensatedStepIds = compensated,
            ),
        )
    }

    private data class ToolStepOutcome(
        val result: StepResult,
        val output: JsonObject?,
        val failure: McpFailure?,
    )

    private fun runToolStep(
        step: ToolStep,
        scope: JsonObject,
        grant: Grant,
        nowMs: Long,
        depth: Int,
        approvalId: String?,
        extraScope: JsonObject? = null,
    ): ToolStepOutcome {
        val effectiveScope = if (extraScope == null) scope else scope.merge(extraScope)
        step.condition?.let { condition ->
            when (val evaluated = Conditions.evaluate(condition, effectiveScope)) {
                is Outcome.Err -> return ToolStepOutcome(
                    StepResult(
                        step.id,
                        step.title,
                        step.toolName,
                        StepStatus.FAILED,
                        errorCode = evaluated.failure.code,
                        errorMessage = evaluated.failure.message,
                    ),
                    null,
                    evaluated.failure,
                )
                is Outcome.Ok ->
                    if (!evaluated.value) {
                        return ToolStepOutcome(
                            StepResult(step.id, step.title, step.toolName, StepStatus.SKIPPED),
                            null,
                            null,
                        )
                    }
            }
        }
        val rendered =
            when (val outcome = Templates.render(step.arguments, effectiveScope)) {
                is Outcome.Err -> return ToolStepOutcome(
                    StepResult(
                        step.id,
                        step.title,
                        step.toolName,
                        StepStatus.FAILED,
                        errorCode = outcome.failure.code,
                        errorMessage = outcome.failure.message,
                    ),
                    null,
                    outcome.failure,
                )
                is Outcome.Ok -> outcome.value as? JsonObject ?: JsonObject.EMPTY
            }

        var attempt = 0
        var lastFailure: McpFailure? = null
        while (attempt < step.retry.maxAttempts) {
            attempt++
            val outcome =
                executor.call(
                    CallRequest(
                        toolName = step.toolName,
                        arguments = rendered,
                        grant = grant,
                        nowMs = nowMs,
                        approvalId = approvalId,
                        // Deterministic idempotency per run+step+attempt-1: retries
                        // of the same step replay instead of duplicating effects.
                        idempotencyKey =
                            if (step.retry.maxAttempts > 1) {
                                "recipe-${step.id}-${Sha256.shortFingerprint(rendered, 12)}"
                            } else {
                                null
                            },
                        depth = depth,
                    ),
                )
            when (outcome) {
                is Outcome.Ok -> return ToolStepOutcome(
                    StepResult(
                        step.id,
                        step.title,
                        step.toolName,
                        StepStatus.SUCCEEDED,
                        output = outcome.value.payload,
                        effects = outcome.value.effects,
                        costUnits = outcome.value.costUnits,
                        attempts = attempt,
                    ),
                    outcome.value.payload,
                    null,
                )
                is Outcome.Err -> {
                    lastFailure = outcome.failure
                    if (outcome.failure.kind == ErrorKind.APPROVAL_REQUIRED) {
                        val pendingId = outcome.failure.details.string("approvalId")
                        return ToolStepOutcome(
                            StepResult(
                                step.id,
                                step.title,
                                step.toolName,
                                StepStatus.WAITING_APPROVAL,
                                errorCode = outcome.failure.code,
                                errorMessage = outcome.failure.message,
                                approvalId = pendingId,
                                attempts = attempt,
                            ),
                            null,
                            null,
                        )
                    }
                    if (!step.retry.shouldRetry(attempt, outcome.failure)) break
                    // Delay is computed but not slept: the runner is synchronous
                    // and deterministic; schedulers honor delayBeforeRetry.
                }
            }
        }
        val failure = lastFailure ?: McpFailure.internal("step ${step.id} failed without an error")
        return ToolStepOutcome(
            StepResult(
                step.id,
                step.title,
                step.toolName,
                StepStatus.FAILED,
                errorCode = failure.code,
                errorMessage = failure.message,
                attempts = attempt,
            ),
            null,
            failure,
        )
    }

    private data class LoopOutcome(
        val results: List<StepResult>,
        val failure: McpFailure?,
        val waitingApproval: String?,
    )

    private fun runForEach(
        step: ForEachStep,
        scope: JsonObject,
        grant: Grant,
        nowMs: Long,
        depth: Int,
        approvalIds: Map<String, String>,
    ): LoopOutcome {
        step.condition?.let { condition ->
            val evaluated = Conditions.evaluate(condition, scope)
            if (evaluated is Outcome.Ok && !evaluated.value) {
                return LoopOutcome(
                    listOf(StepResult(step.id, step.title, "(for each)", StepStatus.SKIPPED)),
                    null,
                    null,
                )
            }
        }
        val itemsValue = Templates.renderString(step.itemsTemplate, scope).valueOrNull()
        val items =
            (itemsValue as? JsonArray)?.items
                ?: return LoopOutcome(
                    listOf(
                        StepResult(
                            step.id,
                            step.title,
                            "(for each)",
                            StepStatus.FAILED,
                            errorCode = "loop_items_not_array",
                            errorMessage = "loop items template did not resolve to an array",
                        ),
                    ),
                    McpFailure.invalidParams("loop ${step.id} items did not resolve to an array"),
                    null,
                )
        if (items.size > step.maxIterations) {
            return LoopOutcome(
                listOf(
                    StepResult(
                        step.id,
                        step.title,
                        "(for each)",
                        StepStatus.FAILED,
                        errorCode = "loop_too_large",
                        errorMessage = "${items.size} items exceed maxIterations ${step.maxIterations}",
                    ),
                ),
                McpFailure(
                    ErrorKind.VALIDATION_FAILED,
                    "loop_too_large",
                    "loop ${step.id} has ${items.size} items, max is ${step.maxIterations}",
                    hint = "Split the batch or raise maxIterations deliberately in the recipe.",
                ),
                null,
            )
        }
        val results = ArrayList<StepResult>()
        for ((index, item) in items.withIndex()) {
            // Outputs of earlier body steps in this iteration bind as
            // steps.<bodyId> (and their bindAs alias) for later body steps.
            val iterationOutputs = LinkedHashMap<String, JsonValue>()
            val iterationAliases = LinkedHashMap<String, JsonValue>()
            for (bodyStep in step.body) {
                val itemScope =
                    JsonObject(
                        mapOf(
                            step.itemVariable to item,
                            "index" to jNum(index),
                            "steps" to
                                JsonObject(
                                    (scope.obj("steps")?.fields ?: emptyMap()) + iterationOutputs,
                                ),
                        ) + iterationAliases,
                    )
                val outcome =
                    runToolStep(
                        bodyStep.copy(id = "${step.id}[$index].${bodyStep.id}"),
                        scope,
                        grant,
                        nowMs,
                        depth,
                        approvalId = approvalIds[bodyStep.id],
                        extraScope = itemScope,
                    )
                results.add(outcome.result)
                outcome.output?.let { output ->
                    iterationOutputs[bodyStep.id] = output
                    bodyStep.bindAs?.let { alias -> iterationAliases[alias] = output }
                }
                if (outcome.result.status == StepStatus.WAITING_APPROVAL) {
                    return LoopOutcome(results, null, outcome.result.approvalId)
                }
                if (outcome.failure != null && !bodyStep.continueOnError) {
                    return LoopOutcome(results, outcome.failure, null)
                }
            }
        }
        return LoopOutcome(results, null, null)
    }

    private fun toolNameOf(step: RecipeStep): String =
        when (step) {
            is ToolStep -> step.toolName
            is ForEachStep -> "(for each)"
            is ApprovalGateStep -> "(approval gate)"
        }
}

/** Built-in recipes shipped with the factory; validated against the catalog in tests. */
object BuiltInRecipes {
    val weeklyBatch =
        Recipe(
            name = "weekly-batch",
            description = "Creates one video per topic from a template, sets scripts, validates and renders drafts.",
            variables =
                listOf(
                    RecipeVariable("projectId", S.id(), description = "Target project"),
                    RecipeVariable("templateId", S.id(), description = "Template to instantiate"),
                    RecipeVariable(
                        "topics",
                        S.arr(S.obj("title" to S.text(160), "script" to S.text(4000)), min = 1, max = 30),
                        description = "Topics with title and narration script",
                    ),
                ),
            steps =
                listOf(
                    ForEachStep(
                        id = "create_videos",
                        title = "Create and render each topic",
                        itemsTemplate = "{{topics}}",
                        maxIterations = 30,
                        body =
                            listOf(
                                ToolStep(
                                    id = "apply_template",
                                    title = "Create video from template",
                                    toolName = "templates.apply",
                                    arguments =
                                        jObj(
                                            "projectId" to jStr("{{projectId}}"),
                                            "templateId" to jStr("{{templateId}}"),
                                            "title" to jStr("{{item.title}}"),
                                        ),
                                ),
                                ToolStep(
                                    id = "set_script",
                                    title = "Set narration script",
                                    toolName = "videos.set_script",
                                    arguments =
                                        jObj(
                                            "projectId" to jStr("{{projectId}}"),
                                            "videoId" to jStr("{{steps.apply_template.id}}"),
                                            "script" to jStr("{{item.script}}"),
                                        ),
                                    continueOnError = true,
                                ),
                            ),
                    ),
                ),
        )

    val publishReady =
        Recipe(
            name = "publish-ready",
            description = "Validates a video, renders it, waits for approval, then schedules publication.",
            variables =
                listOf(
                    RecipeVariable("projectId", S.id()),
                    RecipeVariable("videoId", S.id()),
                    RecipeVariable("channelId", S.id()),
                    RecipeVariable("publishAtMs", S.int(0)),
                    RecipeVariable("caption", S.text(2200), required = false, default = jStr("")),
                ),
            steps =
                listOf(
                    ToolStep(
                        id = "validate",
                        title = "Validate video",
                        toolName = "videos.validate",
                        arguments =
                            jObj(
                                "projectId" to jStr("{{projectId}}"),
                                "videoId" to jStr("{{videoId}}"),
                            ),
                    ),
                    ToolStep(
                        id = "render",
                        title = "Render video",
                        toolName = "renders.enqueue",
                        arguments =
                            jObj(
                                "projectId" to jStr("{{projectId}}"),
                                "videoId" to jStr("{{videoId}}"),
                                "quality" to jStr("high"),
                            ),
                        compensationTool = "renders.cancel",
                        compensationArguments = jObj("renderId" to jStr("{{steps.render.id}}")),
                        dependsOn = setOf("validate"),
                    ),
                    ApprovalGateStep(
                        id = "human_review",
                        title = "Human review before publishing",
                        message = "Review the rendered video before it is scheduled for publication.",
                        dependsOn = setOf("render"),
                    ),
                    ToolStep(
                        id = "schedule",
                        title = "Schedule publication",
                        toolName = "publish.schedule",
                        arguments =
                            jObj(
                                "projectId" to jStr("{{projectId}}"),
                                "videoId" to jStr("{{videoId}}"),
                                "channelId" to jStr("{{channelId}}"),
                                "publishAtMs" to jStr("{{publishAtMs}}"),
                                "caption" to jStr("{{caption}}"),
                            ),
                        requiresApproval = true,
                        dependsOn = setOf("human_review"),
                    ),
                ),
        )

    val auditReview =
        Recipe(
            name = "audit-review",
            description = "Verifies the audit chain and summarizes recent agent activity.",
            steps =
                listOf(
                    ToolStep(
                        id = "verify",
                        title = "Verify audit chain",
                        toolName = "audit.verify",
                    ),
                    ToolStep(
                        id = "recent",
                        title = "List recent audit entries",
                        toolName = "audit.list",
                        arguments = jObj("limit" to jNum(100)),
                        dependsOn = setOf("verify"),
                    ),
                ),
        )

    val all: List<Recipe> = listOf(weeklyBatch, publishReady, auditReview)
}
