package com.rotalex.videostudio.core.engine.mcp2

/**
 * Batch tool calls: many operations planned and applied as one unit.
 *
 * Agents routinely need "create these 12 videos" or "schedule the week".
 * One call at a time wastes turns and, worse, leaves half-applied state when
 * item 9 fails. A batch is planned as a whole (every item dry-run, total
 * cost, aggregate risk, approvals needed), then applied in one of two modes:
 *  - BEST_EFFORT: apply each item, report per-item outcomes.
 *  - ATOMIC_STATE: on any failure, factory state rolls back to the pre-batch
 *    snapshot. Audit, quota and cost records are NOT rolled back — they
 *    describe what was attempted, which is exactly what an operator needs.
 *
 * Batches are bounded, cannot contain publish/admin tools (those deserve
 * individual approval), and every item still passes the full executor
 * pipeline: a batch is never a permission shortcut.
 */
enum class BatchMode { BEST_EFFORT, ATOMIC_STATE }

data class BatchItem(
    val toolName: String,
    val arguments: JsonObject = JsonObject.EMPTY,
    val idempotencyKey: String? = null,
)

data class BatchRequest(
    val items: List<BatchItem>,
    val mode: BatchMode = BatchMode.BEST_EFFORT,
    val maxItems: Int = DEFAULT_MAX_ITEMS,
) {
    init {
        require(items.isNotEmpty()) { "batch must contain at least one item" }
        require(items.size <= maxItems) { "batch of ${items.size} exceeds limit $maxItems" }
        require(maxItems in 1..200) { "maxItems must be 1..200" }
    }

    companion object {
        const val DEFAULT_MAX_ITEMS = 50
    }
}

data class BatchPlan(
    val itemPlans: List<ItemPlan>,
    val totalEstimatedCostUnits: Long,
    val maxRiskTier: RiskTier,
    val approvalsNeeded: List<String>,
    val warnings: List<String>,
) {
    data class ItemPlan(
        val index: Int,
        val toolName: String,
        val plan: DryRunPlan?,
        val failure: McpFailure?,
    ) {
        val ok: Boolean get() = plan != null

        fun toJson(): JsonObject =
            jObj(
                "index" to jNum(index),
                "toolName" to jStr(toolName),
                "ok" to jBool(ok),
                "plan" to (plan?.toJson() ?: JsonNull),
                "error" to (failure?.toJson() ?: JsonNull),
            )
    }

    val allOk: Boolean get() = itemPlans.all { it.ok }

    fun toJson(): JsonObject =
        jObj(
            "items" to JsonArray(itemPlans.map { it.toJson() }),
            "totalEstimatedCostUnits" to jNum(totalEstimatedCostUnits),
            "maxRiskTier" to jStr(maxRiskTier.label),
            "approvalsNeeded" to approvalsNeeded.toJsonArray(),
            "warnings" to warnings.toJsonArray(),
            "allOk" to jBool(allOk),
        )
}

data class BatchItemResult(
    val index: Int,
    val toolName: String,
    val success: Boolean,
    val payload: JsonObject? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val costUnits: Long = 0,
    val auditId: String? = null,
) {
    fun toJson(): JsonObject =
        jObj(
            "index" to jNum(index),
            "toolName" to jStr(toolName),
            "success" to jBool(success),
            "payload" to (payload ?: JsonNull),
            "errorCode" to errorCode.toJson(),
            "errorMessage" to errorMessage.toJson(),
            "costUnits" to jNum(costUnits),
            "auditId" to auditId.toJson(),
        )
}

data class BatchReport(
    val mode: BatchMode,
    val results: List<BatchItemResult>,
    val totalCostUnits: Long,
    val rolledBack: Boolean,
) {
    val succeeded: Int get() = results.count { it.success }
    val failed: Int get() = results.count { !it.success }
    val allSucceeded: Boolean get() = failed == 0 && !rolledBack

    fun toJson(): JsonObject =
        jObj(
            "mode" to jStr(mode.name.lowercase()),
            "results" to JsonArray(results.map { it.toJson() }),
            "succeeded" to jNum(succeeded),
            "failed" to jNum(failed),
            "totalCostUnits" to jNum(totalCostUnits),
            "rolledBack" to jBool(rolledBack),
        )
}

class BatchExecutor(
    private val executor: OperationExecutor,
) {
    /** Tools that must never ride inside a batch. */
    private fun forbiddenInBatch(descriptor: OperationDescriptor): String? =
        when {
            descriptor.riskTier == RiskTier.PUBLISH ->
                "publish tools need individual approval, not a batch"
            descriptor.riskTier == RiskTier.ADMIN ->
                "admin tools need individual approval, not a batch"
            descriptor.name == "recipes.run" ->
                "recipes are already graphs; do not nest them in a batch"
            else -> null
        }

    /** Dry-runs every item and aggregates cost/risk/approvals. */
    fun plan(
        batch: BatchRequest,
        grant: Grant,
        nowMs: Long,
    ): BatchPlan {
        val itemPlans = ArrayList<BatchPlan.ItemPlan>()
        val warnings = ArrayList<String>()
        var totalCost = 0L
        var maxTier = RiskTier.READ
        val approvalsNeeded = ArrayList<String>()

        for ((index, item) in batch.items.withIndex()) {
            val descriptor = executor.registry.get(item.toolName)
            if (descriptor == null) {
                itemPlans.add(
                    BatchPlan.ItemPlan(
                        index,
                        item.toolName,
                        null,
                        McpFailure(ErrorKind.METHOD_NOT_FOUND, "unknown_tool", "tool '${item.toolName}' does not exist"),
                    ),
                )
                continue
            }
            val forbidden = forbiddenInBatch(descriptor)
            if (forbidden != null) {
                itemPlans.add(
                    BatchPlan.ItemPlan(
                        index,
                        item.toolName,
                        null,
                        McpFailure(ErrorKind.UNSUPPORTED, "not_batchable", forbidden),
                    ),
                )
                continue
            }
            if (descriptor.riskTier.level > maxTier.level) maxTier = descriptor.riskTier
            if (descriptor.needsApprovalByDefault) approvalsNeeded.add(item.toolName)
            val outcome =
                executor.call(
                    CallRequest(item.toolName, item.arguments, grant, nowMs, dryRun = true),
                )
            when (outcome) {
                is Outcome.Ok -> {
                    val plan = outcome.value.plan
                    totalCost += plan?.estimatedCostUnits ?: 0
                    itemPlans.add(BatchPlan.ItemPlan(index, item.toolName, plan, null))
                }
                is Outcome.Err ->
                    itemPlans.add(
                        BatchPlan.ItemPlan(index, item.toolName, null, outcome.failure),
                    )
            }
        }
        if (totalCost > 10_000) warnings.add("Batch estimated cost is high: $totalCost units.")
        if (batch.mode == BatchMode.ATOMIC_STATE) {
            warnings.add("Atomic mode rolls back factory state on failure; audit and quota records remain.")
        }
        return BatchPlan(itemPlans, totalCost, maxTier, approvalsNeeded.distinct(), warnings)
    }

    /**
     * Applies a batch. When [requirePlan] is true (the default for agents),
     * the batch must plan cleanly first; a batch with a known-bad item is
     * refused before anything is applied.
     */
    fun apply(
        batch: BatchRequest,
        grant: Grant,
        nowMs: Long,
        requirePlan: Boolean = grant.principalKind == PrincipalKind.AI_AGENT,
        approvalIds: Map<Int, String> = emptyMap(),
    ): Outcome<BatchReport> {
        if (requirePlan) {
            val plan = plan(batch, grant, nowMs)
            if (!plan.allOk) {
                val firstBad = plan.itemPlans.first { !it.ok }
                return Outcome.err(
                    McpFailure(
                        ErrorKind.VALIDATION_FAILED,
                        "batch_plan_failed",
                        "batch item ${firstBad.index} (${firstBad.toolName}) does not plan cleanly: " +
                            (firstBad.failure?.message ?: "unknown"),
                        details = jObj("plan" to plan.toJson()),
                        hint = "Fix the failing items and re-plan the whole batch.",
                    ),
                )
            }
        }
        val snapshot = if (batch.mode == BatchMode.ATOMIC_STATE) executor.state.snapshot() else null
        val results = ArrayList<BatchItemResult>()
        var totalCost = 0L
        var anyFailure = false

        for ((index, item) in batch.items.withIndex()) {
            if (anyFailure && batch.mode == BatchMode.ATOMIC_STATE) {
                results.add(
                    BatchItemResult(
                        index,
                        item.toolName,
                        success = false,
                        errorCode = "skipped_after_failure",
                        errorMessage = "not attempted: earlier item failed in atomic batch",
                    ),
                )
                continue
            }
            // Agent grants need a plan token per write; plan each item right
            // before applying it so the token matches current state.
            val descriptor = executor.registry.get(item.toolName)
            val needsPlanToken =
                grant.requireDryRun &&
                    descriptor != null &&
                    descriptor.riskTier != RiskTier.READ
            var planToken: String? = null
            if (needsPlanToken) {
                val planned =
                    executor.call(
                        CallRequest(item.toolName, item.arguments, grant, nowMs, dryRun = true),
                    )
                when (planned) {
                    is Outcome.Ok -> planToken = planned.value.plan?.token
                    is Outcome.Err -> {
                        anyFailure = true
                        results.add(
                            BatchItemResult(
                                index,
                                item.toolName,
                                success = false,
                                errorCode = planned.failure.code,
                                errorMessage = planned.failure.message,
                            ),
                        )
                        continue
                    }
                }
            }
            val outcome =
                executor.call(
                    CallRequest(
                        toolName = item.toolName,
                        arguments = item.arguments,
                        grant = grant,
                        nowMs = nowMs,
                        planToken = planToken,
                        approvalId = approvalIds[index],
                        idempotencyKey = item.idempotencyKey,
                    ),
                )
            when (outcome) {
                is Outcome.Ok -> {
                    totalCost += outcome.value.costUnits
                    results.add(
                        BatchItemResult(
                            index,
                            item.toolName,
                            success = true,
                            payload = outcome.value.payload,
                            costUnits = outcome.value.costUnits,
                            auditId = outcome.value.auditId,
                        ),
                    )
                }
                is Outcome.Err -> {
                    anyFailure = true
                    results.add(
                        BatchItemResult(
                            index,
                            item.toolName,
                            success = false,
                            errorCode = outcome.failure.code,
                            errorMessage = outcome.failure.message,
                        ),
                    )
                }
            }
        }

        var rolledBack = false
        if (anyFailure && snapshot != null) {
            executor.state.absorb(snapshot)
            rolledBack = true
        }
        return Outcome.ok(BatchReport(batch.mode, results, totalCost, rolledBack))
    }
}
