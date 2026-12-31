package com.rotalex.videostudio.core.engine.qa

/**
 * QA run history and the local observability dashboard model
 * (numbers 97/98): every gate run is recorded with its input fingerprint
 * so "when did this start failing?" is a query, and the dashboard snapshot
 * composes health, alerts, metrics and recent errors into one value the
 * web/TUI/Android surfaces render identically.
 */

/** One recorded QA run with provenance. */
public data class QaRunRecord(
    val runId: String,
    val suiteName: String,
    val startedAtEpochMs: Long,
    val verdict: QaVerdict,
    val passCount: Int,
    val failCount: Int,
    val warnCount: Int,
    val skippedCount: Int,
    val inputFingerprint: String,
    val commitSha: String = "",
    val failedCheckIds: List<String> = emptyList(),
) {
    public companion object {
        public fun of(
            runId: String,
            report: QaReport,
            inputDescription: String,
            commitSha: String = "",
        ): QaRunRecord =
            QaRunRecord(
                runId = runId,
                suiteName = report.suiteName,
                startedAtEpochMs = report.startedAtEpochMs,
                verdict = report.verdict,
                passCount = report.passCount,
                failCount = report.failCount,
                warnCount = report.warnCount,
                skippedCount = report.skippedCount,
                inputFingerprint = ContentHash.fingerprint(inputDescription),
                commitSha = commitSha,
                failedCheckIds =
                    report.results
                        .filter { it.verdict.isBlocking }
                        .map { it.id }
                        .sorted(),
            )
    }

    public fun serialize(): String =
        listOf(
            runId,
            suiteName,
            startedAtEpochMs.toString(),
            verdict.name,
            passCount.toString(),
            failCount.toString(),
            warnCount.toString(),
            skippedCount.toString(),
            inputFingerprint,
            commitSha,
            failedCheckIds.joinToString(","),
        ).joinToString("|")

    public object Parser {
        public fun parse(line: String): QaRunRecord? {
            val parts = line.split('|')
            if (parts.size != 11) return null
            val verdict = QaVerdict.entries.firstOrNull { it.name == parts[3] } ?: return null
            return QaRunRecord(
                runId = parts[0],
                suiteName = parts[1],
                startedAtEpochMs = parts[2].toLongOrNull() ?: return null,
                verdict = verdict,
                passCount = parts[4].toIntOrNull() ?: return null,
                failCount = parts[5].toIntOrNull() ?: return null,
                warnCount = parts[6].toIntOrNull() ?: return null,
                skippedCount = parts[7].toIntOrNull() ?: return null,
                inputFingerprint = parts[8],
                commitSha = parts[9],
                failedCheckIds = parts[10].split(',').filter { it.isNotEmpty() },
            )
        }
    }
}

public class QaRunHistory(
    private val maxRuns: Int = 1000,
) {
    private val runs = ArrayDeque<QaRunRecord>()

    public fun record(record: QaRunRecord) {
        runs.addLast(record)
        while (runs.size > maxRuns) runs.removeFirst()
    }

    public fun all(): List<QaRunRecord> = runs.toList()

    public val size: Int get() = runs.size

    public fun forSuite(suiteName: String): List<QaRunRecord> = runs.filter { it.suiteName == suiteName }

    /** First run where [checkId] started failing after passing. */
    public fun firstFailureOf(checkId: String): QaRunRecord? {
        var seenPassing = false
        for (run in runs) {
            val failing = checkId in run.failedCheckIds
            if (!failing) seenPassing = true
            if (failing && seenPassing) return run
        }
        return runs.firstOrNull { checkId in it.failedCheckIds }
    }

    /** Consecutive failing runs for a check, ending at the latest run. */
    public fun currentFailureStreak(checkId: String): Int {
        var streak = 0
        for (run in runs.reversed()) {
            if (checkId in run.failedCheckIds) streak++ else break
        }
        return streak
    }

    /** Pass rate over the last [window] runs of a suite. */
    public fun passRate(
        suiteName: String,
        window: Int = 50,
    ): Double {
        val recent = forSuite(suiteName).takeLast(window)
        if (recent.isEmpty()) return 1.0
        return recent.count { it.verdict == QaVerdict.PASS }.toDouble() / recent.size
    }

    /** Checks failing most often across history, worst first. */
    public fun mostFailingChecks(topN: Int = 10): List<Pair<String, Int>> {
        val counts = mutableMapOf<String, Int>()
        for (run in runs) {
            for (checkId in run.failedCheckIds) {
                counts[checkId] = (counts[checkId] ?: 0) + 1
            }
        }
        return counts.entries
            .map { it.key to it.value }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
            .take(topN)
    }

    public fun serialize(): String = runs.joinToString("\n") { it.serialize() }

    public companion object {
        public fun parse(text: String): Pair<QaRunHistory, Int> {
            val history = QaRunHistory()
            var malformed = 0
            for (line in text.lines()) {
                if (line.isBlank()) continue
                val record = QaRunRecord.Parser.parse(line.trim())
                if (record == null) malformed++ else history.record(record)
            }
            return history to malformed
        }
    }
}

/** One dashboard panel: a titled value with status and sparkline. */
public data class DashboardPanel(
    val id: String,
    val title: String,
    val valueText: String,
    val status: HealthStatus,
    val sparkline: String = "",
    val detail: String = "",
)

public data class DashboardSnapshot(
    val generatedAtEpochMs: Long,
    val overallStatus: HealthStatus,
    val panels: List<DashboardPanel>,
    val firingAlerts: List<String>,
    val recentErrors: List<String>,
) {
    public fun renderText(): String =
        buildString {
            appendLine("video-studio observability — ${overallStatus.name}")
            for (panel in panels) {
                append("[${panel.status.name}] ${panel.title}: ${panel.valueText}")
                if (panel.sparkline.isNotEmpty()) append("  ${panel.sparkline}")
                if (panel.detail.isNotEmpty()) append("  (${panel.detail})")
                appendLine()
            }
            if (firingAlerts.isNotEmpty()) {
                appendLine("firing alerts: ${firingAlerts.joinToString(", ")}")
            }
            if (recentErrors.isNotEmpty()) {
                appendLine("recent errors:")
                for (error in recentErrors) appendLine("  $error")
            }
        }.trimEnd()

    public fun toJson(): String =
        buildString {
            append("{\"generatedAt\":").append(generatedAtEpochMs)
            append(",\"status\":").append(JsonEscape.quoted(overallStatus.name))
            append(",\"panels\":[")
            panels.forEachIndexed { index, panel ->
                if (index > 0) append(',')
                append("{\"id\":").append(JsonEscape.quoted(panel.id))
                append(",\"title\":").append(JsonEscape.quoted(panel.title))
                append(",\"value\":").append(JsonEscape.quoted(panel.valueText))
                append(",\"status\":").append(JsonEscape.quoted(panel.status.name))
                append(",\"detail\":").append(JsonEscape.quoted(panel.detail))
                append('}')
            }
            append("],\"firingAlerts\":[")
            append(firingAlerts.joinToString(",") { JsonEscape.quoted(it) })
            append("]}")
        }
}

public object DashboardBuilder {
    /**
     * Composes a snapshot from whatever sources are wired; missing sources
     * simply omit their panel instead of rendering fake zeros.
     */
    public fun build(
        nowEpochMs: Long,
        health: HealthReport? = null,
        alertEngine: AlertEngine? = null,
        metrics: MetricsRegistry? = null,
        timeSeries: TimeSeriesStore? = null,
        recentLogs: List<LogRecord> = emptyList(),
        qaHistory: QaRunHistory? = null,
    ): DashboardSnapshot {
        val panels = mutableListOf<DashboardPanel>()
        health?.let {
            panels +=
                DashboardPanel(
                    id = "health",
                    title = "health",
                    valueText = it.status.name,
                    status = it.status,
                    detail = it.checks.joinToString(", ") { check -> "${check.name}=${check.status.name}" },
                )
        }
        alertEngine?.let { engine ->
            val firing = engine.firing()
            panels +=
                DashboardPanel(
                    id = "alerts",
                    title = "alerts",
                    valueText = "${firing.size} firing",
                    status =
                        when {
                            firing.any { alert -> alert.severity == Severity.CRITICAL } -> HealthStatus.DOWN
                            firing.isNotEmpty() -> HealthStatus.DEGRADED
                            else -> HealthStatus.UP
                        },
                    detail = firing.joinToString(", ") { it.ruleId },
                )
        }
        metrics?.let { registry ->
            panels +=
                DashboardPanel(
                    id = "metrics",
                    title = "metrics",
                    valueText = "${registry.metricNames().size} metrics / ${registry.totalSeries()} series",
                    status =
                        if (registry.refusedSeriesCount() > 0) {
                            HealthStatus.DEGRADED
                        } else {
                            HealthStatus.UP
                        },
                    detail =
                        if (registry.refusedSeriesCount() > 0) {
                            "${registry.refusedSeriesCount()} series refused (cardinality)"
                        } else {
                            ""
                        },
                )
        }
        timeSeries?.let { store ->
            for (name in store.names().take(6)) {
                val series = store.series(name)
                val latest = series.latest() ?: continue
                panels +=
                    DashboardPanel(
                        id = "series:$name",
                        title = name,
                        valueText = QaMath.formatFixed(latest.value, 2),
                        status = HealthStatus.UP,
                        sparkline = series.sparkline(24),
                    )
            }
        }
        qaHistory?.let { history ->
            val suites = history.all().map { it.suiteName }.toSet()
            for (suite in suites.sorted().take(4)) {
                val rate = history.passRate(suite)
                panels +=
                    DashboardPanel(
                        id = "qa:$suite",
                        title = "QA $suite",
                        valueText = "${QaMath.formatFixed(rate * 100, 0)}% pass",
                        status =
                            when {
                                rate >= 0.95 -> HealthStatus.UP
                                rate >= 0.8 -> HealthStatus.DEGRADED
                                else -> HealthStatus.DOWN
                            },
                        detail =
                            history
                                .mostFailingChecks(3)
                                .joinToString(", ") { "${it.first} x${it.second}" },
                    )
            }
        }
        val overall =
            when {
                panels.any { it.status == HealthStatus.DOWN } -> HealthStatus.DOWN
                panels.any { it.status == HealthStatus.DEGRADED } -> HealthStatus.DEGRADED
                panels.isEmpty() -> HealthStatus.UNKNOWN
                else -> HealthStatus.UP
            }
        val recentErrors =
            recentLogs
                .filter { it.level.atLeast(LogLevel.ERROR) }
                .takeLast(5)
                .map { "${it.logger}: ${it.message}" }
        return DashboardSnapshot(
            generatedAtEpochMs = nowEpochMs,
            overallStatus = overall,
            panels = panels,
            firingAlerts = alertEngine?.firing()?.map { it.ruleId } ?: emptyList(),
            recentErrors = recentErrors,
        )
    }
}
