package com.rotalex.videostudio.core.engine.mcp2

/**
 * Operational metrics for the MCP surface, derived from the audit log.
 *
 * Because every call is audited with outcome, tier, cost and duration, tool
 * metrics need no separate instrumentation path that could drift from
 * reality: they are a fold over audit entries. Exports are JSON for the
 * factory UI and a Prometheus-style text exposition for scrapers.
 */
data class ToolMetrics(
    val toolName: String,
    val calls: Int,
    val succeeded: Int,
    val denied: Int,
    val failed: Int,
    val dryRuns: Int,
    val approvalsRequested: Int,
    val totalCostUnits: Long,
    val meanDurationMs: Double,
    val p95DurationMs: Long,
) {
    val successRate: Double get() = if (calls == 0) 1.0 else succeeded.toDouble() / calls
    val denialRate: Double get() = if (calls == 0) 0.0 else denied.toDouble() / calls

    fun toJson(): JsonObject =
        jObj(
            "toolName" to jStr(toolName),
            "calls" to jNum(calls),
            "succeeded" to jNum(succeeded),
            "denied" to jNum(denied),
            "failed" to jNum(failed),
            "dryRuns" to jNum(dryRuns),
            "approvalsRequested" to jNum(approvalsRequested),
            "totalCostUnits" to jNum(totalCostUnits),
            "meanDurationMs" to jNum(meanDurationMs),
            "p95DurationMs" to jNum(p95DurationMs),
            "successRate" to jNum(successRate),
            "denialRate" to jNum(denialRate),
        )
}

data class PrincipalMetrics(
    val principalId: String,
    val calls: Int,
    val denied: Int,
    val destructive: Int,
    val totalCostUnits: Long,
    val distinctTools: Int,
) {
    fun toJson(): JsonObject =
        jObj(
            "principalId" to jStr(principalId),
            "calls" to jNum(calls),
            "denied" to jNum(denied),
            "destructive" to jNum(destructive),
            "totalCostUnits" to jNum(totalCostUnits),
            "distinctTools" to jNum(distinctTools),
        )
}

object Metrics {
    fun perTool(entries: List<AuditEntry>): List<ToolMetrics> =
        entries
            .groupBy { it.toolName }
            .map { (tool, own) ->
                val durations = own.map { it.durationMs }.sorted()
                ToolMetrics(
                    toolName = tool,
                    calls = own.size,
                    succeeded = own.count { it.outcome == AuditOutcome.ALLOWED },
                    denied = own.count { it.outcome == AuditOutcome.DENIED },
                    failed = own.count { it.outcome == AuditOutcome.FAILED },
                    dryRuns = own.count { it.outcome == AuditOutcome.DRY_RUN },
                    approvalsRequested = own.count { it.outcome == AuditOutcome.APPROVAL_REQUESTED },
                    totalCostUnits = own.sumOf { it.costUnits },
                    meanDurationMs =
                        if (durations.isEmpty()) {
                            0.0
                        } else {
                            durations.average()
                        },
                    p95DurationMs = percentile(durations, 95.0),
                )
            }.sortedByDescending { it.calls }

    fun perPrincipal(entries: List<AuditEntry>): List<PrincipalMetrics> =
        entries
            .groupBy { it.principalId }
            .map { (principal, own) ->
                PrincipalMetrics(
                    principalId = principal,
                    calls = own.size,
                    denied = own.count { it.outcome == AuditOutcome.DENIED },
                    destructive =
                        own.count {
                            it.riskTier.level >= RiskTier.DESTRUCTIVE.level &&
                                it.outcome == AuditOutcome.ALLOWED
                        },
                    totalCostUnits = own.sumOf { it.costUnits },
                    distinctTools = own.map { it.toolName }.toSet().size,
                )
            }.sortedByDescending { it.calls }

    /** Nearest-rank percentile over a sorted list; 0 for empty input. */
    fun percentile(
        sortedValues: List<Long>,
        percentile: Double,
    ): Long {
        if (sortedValues.isEmpty()) return 0
        require(percentile in 0.0..100.0) { "percentile must be 0..100" }
        val rank = kotlin.math.ceil(percentile / 100.0 * sortedValues.size).toInt()
        return sortedValues[(rank - 1).coerceIn(0, sortedValues.lastIndex)]
    }

    data class WindowComparison(
        val toolName: String,
        val currentCalls: Int,
        val previousCalls: Int,
        val currentDenialRate: Double,
        val previousDenialRate: Double,
    ) {
        val callDeltaFraction: Double
            get() =
                if (previousCalls == 0) {
                    if (currentCalls == 0) 0.0 else 1.0
                } else {
                    (currentCalls - previousCalls).toDouble() / previousCalls
                }
    }

    /** Compares two windows per tool; surfaces tools whose behavior shifted. */
    fun compareWindows(
        entries: List<AuditEntry>,
        currentStartMs: Long,
        currentEndMs: Long,
        previousStartMs: Long,
        previousEndMs: Long,
    ): List<WindowComparison> {
        val current =
            perTool(entries.filter { it.atMs in currentStartMs..currentEndMs })
                .associateBy { it.toolName }
        val previous =
            perTool(entries.filter { it.atMs in previousStartMs..previousEndMs })
                .associateBy { it.toolName }
        return (current.keys + previous.keys).sorted().map { tool ->
            WindowComparison(
                toolName = tool,
                currentCalls = current[tool]?.calls ?: 0,
                previousCalls = previous[tool]?.calls ?: 0,
                currentDenialRate = current[tool]?.denialRate ?: 0.0,
                previousDenialRate = previous[tool]?.denialRate ?: 0.0,
            )
        }
    }

    /** Prometheus text exposition; labels are escaped, values are integers. */
    fun prometheusText(
        entries: List<AuditEntry>,
        accountId: String,
    ): String {
        val own = entries.filter { it.accountId == accountId }
        val sb = StringBuilder()
        sb.appendLine("# HELP mcp_tool_calls_total Tool calls by outcome")
        sb.appendLine("# TYPE mcp_tool_calls_total counter")
        for (metrics in perTool(own)) {
            val tool = escapeLabel(metrics.toolName)
            sb.appendLine("mcp_tool_calls_total{tool=\"$tool\",outcome=\"allowed\"} ${metrics.succeeded}")
            sb.appendLine("mcp_tool_calls_total{tool=\"$tool\",outcome=\"denied\"} ${metrics.denied}")
            sb.appendLine("mcp_tool_calls_total{tool=\"$tool\",outcome=\"failed\"} ${metrics.failed}")
            sb.appendLine("mcp_tool_calls_total{tool=\"$tool\",outcome=\"dry_run\"} ${metrics.dryRuns}")
        }
        sb.appendLine("# HELP mcp_tool_cost_units_total Cost units by tool")
        sb.appendLine("# TYPE mcp_tool_cost_units_total counter")
        for (metrics in perTool(own)) {
            sb.appendLine(
                "mcp_tool_cost_units_total{tool=\"${escapeLabel(metrics.toolName)}\"} ${metrics.totalCostUnits}",
            )
        }
        sb.appendLine("# HELP mcp_audit_entries_total Audit entries in chain")
        sb.appendLine("# TYPE mcp_audit_entries_total gauge")
        sb.appendLine("mcp_audit_entries_total ${own.size}")
        return sb.toString()
    }

    private fun escapeLabel(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

    fun summaryJson(
        entries: List<AuditEntry>,
        accountId: String,
    ): JsonObject {
        val own = entries.filter { it.accountId == accountId }
        return jObj(
            "accountId" to jStr(accountId),
            "totalCalls" to jNum(own.size),
            "tools" to JsonArray(perTool(own).map { it.toJson() }),
            "principals" to JsonArray(perPrincipal(own).map { it.toJson() }),
            "anomalies" to
                JsonArray(
                    AuditAnomalies.detect(own, 0, Long.MAX_VALUE).map {
                        jObj(
                            "kind" to jStr(it.kind),
                            "principalId" to jStr(it.principalId),
                            "detail" to jStr(it.detail),
                            "count" to jNum(it.count),
                        )
                    },
                ),
        )
    }
}

/**
 * Health snapshot for operators: chain integrity, pending approvals, quota
 * headroom, session count and recent denial rate in one document.
 */
object HealthReport {
    fun build(
        executor: OperationExecutor,
        accountId: String,
        principalId: String,
        nowMs: Long,
        activeSessions: Int = 0,
    ): JsonObject {
        val verification = executor.audit.verify()
        val recent = executor.audit.query(accountId, limit = 200)
        val deniedRecent = recent.count { it.outcome == AuditOutcome.DENIED }
        val quotas = executor.quotas.allUsage(accountId, principalId, nowMs)
        val quotaWarnings = quotas.filter { it.fractionUsed >= 0.8 }.map { it.scope.label }
        val problems = ArrayList<String>()
        if (!verification.valid) problems.add("audit chain broken at sequence ${verification.firstBrokenSequence}")
        if (quotaWarnings.isNotEmpty()) problems.add("quota near limit: $quotaWarnings")
        val pendingApprovals = executor.approvals.pendingCount(accountId, nowMs)
        val expiring = executor.approvals.expiringSoon(accountId, nowMs, 60 * 60 * 1_000L).size
        if (expiring > 0) problems.add("$expiring approvals expire within an hour")
        return jObj(
            "status" to jStr(if (problems.isEmpty()) "ok" else "attention"),
            "problems" to problems.toJsonArray(),
            "auditChainValid" to jBool(verification.valid),
            "auditEntries" to jNum(executor.audit.size),
            "pendingApprovals" to jNum(pendingApprovals),
            "activeSessions" to jNum(activeSessions),
            "recentCalls" to jNum(recent.size),
            "recentDenied" to jNum(deniedRecent),
            "quotas" to JsonArray(quotas.map { it.toJson(nowMs) }),
            "stateIntegrityProblems" to executor.state.integrityProblems().toJsonArray(),
        )
    }
}
