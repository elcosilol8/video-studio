package com.rotalex.videostudio.core.engine.qa

/**
 * Suite runner and reporters (number 97).
 *
 * A suite is a registry of named checks with tags and dependencies. The
 * runner executes in a deterministic order (dependency-topological, then
 * registration order), isolates failures (one throwing check never hides
 * the rest), honours tag selection for CI lanes, and renders the report as
 * text / Markdown / JSON / JUnit XML from the same [QaReport] value.
 */

public class QaCheckDef(
    public val id: String,
    public val title: String,
    public val tags: Set<String> = emptySet(),
    public val dependsOn: Set<String> = emptySet(),
    public val severity: Severity = Severity.MEDIUM,
    public val body: () -> CheckResult,
) {
    init {
        require(id.isNotBlank()) { "check id must not be blank" }
        require(id !in dependsOn) { "check '$id' depends on itself" }
    }
}

public class QaSuite(
    public val name: String,
) {
    private val checks = LinkedHashMap<String, QaCheckDef>()

    public fun register(def: QaCheckDef): QaSuite {
        require(def.id !in checks) { "duplicate check id '${def.id}' in suite '$name'" }
        checks[def.id] = def
        return this
    }

    public fun check(
        id: String,
        title: String,
        tags: Set<String> = emptySet(),
        dependsOn: Set<String> = emptySet(),
        severity: Severity = Severity.MEDIUM,
        body: () -> CheckResult,
    ): QaSuite = register(QaCheckDef(id, title, tags, dependsOn, severity, body))

    public fun checkIds(): List<String> = checks.keys.toList()

    public fun tags(): Set<String> = checks.values.flatMap { it.tags }.toSet()

    /**
     * Deterministic execution order: Kahn topological sort with registration
     * order as tie-break. Cycles and unknown dependencies are harness errors
     * reported before anything runs.
     */
    public fun executionOrder(selected: Set<String>? = null): List<QaCheckDef> {
        val included =
            if (selected == null) {
                checks.values.toList()
            } else {
                // Selecting a check pulls in its transitive dependencies.
                val wanted = LinkedHashSet<String>()

                fun include(id: String) {
                    val def = checks[id] ?: throw IllegalArgumentException("unknown check '$id'")
                    for (dep in def.dependsOn) include(dep)
                    wanted += id
                }
                for (id in selected) include(id)
                checks.values.filter { it.id in wanted }
            }
        val includedIds = included.map { it.id }.toSet()
        for (def in included) {
            for (dep in def.dependsOn) {
                require(dep in checks) { "check '${def.id}' depends on unknown '$dep'" }
                require(dep in includedIds) { "dependency '$dep' of '${def.id}' not selected" }
            }
        }
        val registrationIndex = checks.keys.withIndex().associate { it.value to it.index }
        val remaining = included.toMutableList()
        val done = mutableSetOf<String>()
        val order = mutableListOf<QaCheckDef>()
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { def -> def.dependsOn.all { it in done } }
            require(ready.isNotEmpty()) {
                "dependency cycle among ${remaining.map { it.id }}"
            }
            val next = ready.minByOrNull { registrationIndex.getValue(it.id) }!!
            order += next
            done += next.id
            remaining -= next
        }
        return order
    }

    /**
     * Runs the suite. [tagFilter] selects checks carrying any of the tags
     * (plus dependencies). A check whose dependency failed is SKIPPED with
     * the reason, not run against a broken precondition. [nanoClock] is
     * injected so durations are testable; pass a constant for pure runs.
     */
    public fun run(
        tagFilter: Set<String>? = null,
        nanoClock: () -> Long = { 0L },
        startedAtEpochMs: Long = 0L,
    ): QaReport {
        val selected =
            if (tagFilter == null) {
                null
            } else {
                checks.values
                    .filter { def -> def.tags.any { it in tagFilter } }
                    .map { it.id }
                    .toSet()
            }
        val order = executionOrder(selected)
        val resultsById = LinkedHashMap<String, CheckResult>()
        for (def in order) {
            val failedDependency =
                def.dependsOn.firstOrNull { dep ->
                    resultsById[dep]?.verdict?.let { it.isBlocking || it == QaVerdict.SKIPPED } == true
                }
            val result =
                if (failedDependency != null) {
                    CheckResult.skipped(def.id, def.title, "dependency '$failedDependency' failed")
                } else {
                    val start = nanoClock()
                    try {
                        val raw = def.body()
                        // The registry id/title win over whatever the body returned,
                        // so reports always match the suite definition.
                        raw.copy(
                            id = def.id,
                            title = def.title,
                            durationNanos = maxOf(0L, nanoClock() - start),
                        )
                    } catch (t: Throwable) {
                        CheckResult
                            .error(def.id, def.title, t)
                            .copy(durationNanos = maxOf(0L, nanoClock() - start))
                    }
                }
            resultsById[def.id] = result
        }
        return QaReport(name, resultsById.values.toList(), startedAtEpochMs)
    }
}

/** Report renderers. All output is deterministic for a given report. */
public object QaReporters {
    public fun text(
        report: QaReport,
        includePassing: Boolean = false,
    ): String =
        buildString {
            appendLine(report.summaryLine())
            for (result in report.results) {
                if (result.verdict == QaVerdict.PASS && !includePassing) continue
                appendLine("[${result.verdict.name}] ${result.id} — ${result.title}")
                if (result.message.isNotEmpty()) appendLine("    ${result.message}")
                for (measurement in result.measurements) {
                    val marker = if (measurement.withinBudget) "" else "  <-- OVER BUDGET"
                    appendLine("    ${measurement.render()}$marker")
                }
                for ((key, value) in result.evidence.toSortedMap()) {
                    appendLine("    $key=$value")
                }
            }
        }.trimEnd()

    public fun markdown(report: QaReport): String =
        buildString {
            appendLine("# QA report: ${report.suiteName}")
            appendLine()
            appendLine(
                "**Verdict:** ${report.verdict.name} · pass ${report.passCount} · " +
                    "warn ${report.warnCount} · fail ${report.failCount} · " +
                    "error ${report.errorCount} · skipped ${report.skippedCount}",
            )
            appendLine()
            appendLine("| Check | Verdict | Severity | Detail |")
            appendLine("|---|---|---|---|")
            for (result in report.results) {
                val detail =
                    (
                        result.message.ifEmpty {
                            result.measurements.joinToString(", ") { it.render() }
                        }
                    ).replace("|", "\\|").replace("\n", " ")
                appendLine(
                    "| `${result.id}` ${result.title} | ${result.verdict.name} | " +
                        "${result.severity.name} | $detail |",
                )
            }
        }.trimEnd()

    public fun json(report: QaReport): String =
        buildString {
            append("{\"suite\":").append(JsonEscape.quoted(report.suiteName))
            append(",\"verdict\":").append(JsonEscape.quoted(report.verdict.name))
            append(",\"startedAtEpochMs\":").append(report.startedAtEpochMs)
            append(",\"counts\":{\"pass\":").append(report.passCount)
            append(",\"warn\":").append(report.warnCount)
            append(",\"fail\":").append(report.failCount)
            append(",\"error\":").append(report.errorCount)
            append(",\"skipped\":").append(report.skippedCount).append('}')
            append(",\"results\":[")
            report.results.forEachIndexed { index, result ->
                if (index > 0) append(',')
                append("{\"id\":").append(JsonEscape.quoted(result.id))
                append(",\"title\":").append(JsonEscape.quoted(result.title))
                append(",\"verdict\":").append(JsonEscape.quoted(result.verdict.name))
                append(",\"severity\":").append(JsonEscape.quoted(result.severity.name))
                append(",\"message\":").append(JsonEscape.quoted(result.message))
                append(",\"durationNanos\":").append(result.durationNanos)
                append(",\"measurements\":[")
                result.measurements.forEachIndexed { mIndex, measurement ->
                    if (mIndex > 0) append(',')
                    append("{\"name\":").append(JsonEscape.quoted(measurement.name))
                    append(",\"value\":").append(jsonNumber(measurement.value))
                    append(",\"unit\":").append(JsonEscape.quoted(measurement.unit))
                    append(",\"budget\":").append(JsonEscape.quoted(measurement.budgetDescription))
                    append(",\"withinBudget\":").append(measurement.withinBudget)
                    append('}')
                }
                append("],\"evidence\":{")
                result.evidence.toSortedMap().entries.forEachIndexed { eIndex, (key, value) ->
                    if (eIndex > 0) append(',')
                    append(JsonEscape.quoted(key)).append(':').append(JsonEscape.quoted(value))
                }
                append("}}")
            }
            append("]}")
        }

    private fun jsonNumber(value: Double): String =
        when {
            value.isNaN() -> "null"
            value.isInfinite() -> if (value > 0) "1e999" else "-1e999"
            value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15 -> value.toLong().toString()
            else -> QaMath.formatFixed(value, 6).trimEnd('0').trimEnd('.')
        }

    /** JUnit XML so any CI renders QA failures next to unit-test failures. */
    public fun junitXml(report: QaReport): String =
        buildString {
            appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<testsuite name=").append(xmlQuoted(report.suiteName))
            append(" tests=\"").append(report.results.size).append('"')
            append(" failures=\"").append(report.failCount).append('"')
            append(" errors=\"").append(report.errorCount).append('"')
            append(" skipped=\"").append(report.skippedCount).append('"')
            append(" time=\"").append(QaMath.formatFixed(report.totalDurationNanos / 1e9, 3)).append("\">")
            appendLine()
            for (result in report.results) {
                append("  <testcase classname=").append(xmlQuoted(report.suiteName))
                append(" name=").append(xmlQuoted("${result.id} ${result.title}"))
                append(" time=\"").append(QaMath.formatFixed(result.durationNanos / 1e9, 3)).append('"')
                when (result.verdict) {
                    QaVerdict.PASS, QaVerdict.WARN -> appendLine("/>")
                    QaVerdict.SKIPPED -> {
                        appendLine(">")
                        append("    <skipped message=").append(xmlQuoted(result.message)).appendLine("/>")
                        appendLine("  </testcase>")
                    }
                    QaVerdict.FAIL -> {
                        appendLine(">")
                        append("    <failure message=").append(xmlQuoted(result.message))
                        append(" type=").append(xmlQuoted(result.severity.name)).append('>')
                        append(xmlEscape(failureBody(result)))
                        appendLine("</failure>")
                        appendLine("  </testcase>")
                    }
                    QaVerdict.ERROR -> {
                        appendLine(">")
                        append("    <error message=").append(xmlQuoted(result.message)).append('>')
                        append(xmlEscape(failureBody(result)))
                        appendLine("</error>")
                        appendLine("  </testcase>")
                    }
                }
            }
            appendLine("</testsuite>")
        }.trimEnd()

    private fun failureBody(result: CheckResult): String =
        buildString {
            appendLine(result.message)
            for (measurement in result.measurements) appendLine(measurement.render())
            for ((key, value) in result.evidence.toSortedMap()) appendLine("$key=$value")
        }.trimEnd()

    public fun xmlEscape(raw: String): String =
        raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    private fun xmlQuoted(raw: String): String = "\"" + xmlEscape(raw) + "\""

    /**
     * GitHub Actions workflow commands: failures become annotations on the PR.
     * Newlines and % are escaped per the Actions spec.
     */
    public fun githubAnnotations(report: QaReport): String =
        buildString {
            for (result in report.results) {
                val level =
                    when (result.verdict) {
                        QaVerdict.FAIL, QaVerdict.ERROR -> "error"
                        QaVerdict.WARN -> "warning"
                        else -> continue
                    }
                append("::").append(level).append(" title=")
                append(actionsEscape("${report.suiteName}/${result.id}"))
                append("::")
                append(actionsEscape("${result.title}: ${result.message}"))
                appendLine()
            }
        }.trimEnd()

    private fun actionsEscape(raw: String): String =
        raw
            .replace("%", "%25")
            .replace("\r", "%0D")
            .replace("\n", "%0A")
            .replace(":", "%3A")
            .replace(",", "%2C")
}

/**
 * Baseline comparison of two QA reports: which checks regressed, improved,
 * appeared or vanished between runs (e.g. main vs PR).
 */
public data class ReportComparison(
    val regressed: List<String>,
    val improved: List<String>,
    val added: List<String>,
    val removed: List<String>,
    val stillFailing: List<String>,
) {
    public val hasRegressions: Boolean get() = regressed.isNotEmpty()

    public fun render(): String =
        buildString {
            appendLine("regressed: ${regressed.joinToString(", ").ifEmpty { "-" }}")
            appendLine("improved: ${improved.joinToString(", ").ifEmpty { "-" }}")
            appendLine("added: ${added.joinToString(", ").ifEmpty { "-" }}")
            appendLine("removed: ${removed.joinToString(", ").ifEmpty { "-" }}")
            append("still failing: ${stillFailing.joinToString(", ").ifEmpty { "-" }}")
        }
}

public fun compareReports(
    before: QaReport,
    after: QaReport,
): ReportComparison {
    fun rank(verdict: QaVerdict): Int =
        when (verdict) {
            QaVerdict.PASS -> 0
            QaVerdict.SKIPPED -> 1
            QaVerdict.WARN -> 2
            QaVerdict.FAIL -> 3
            QaVerdict.ERROR -> 4
        }
    val beforeById = before.results.associateBy { it.id }
    val afterById = after.results.associateBy { it.id }
    val common = beforeById.keys intersect afterById.keys
    return ReportComparison(
        regressed = common.filter { rank(afterById.getValue(it).verdict) > rank(beforeById.getValue(it).verdict) }.sorted(),
        improved = common.filter { rank(afterById.getValue(it).verdict) < rank(beforeById.getValue(it).verdict) }.sorted(),
        added = (afterById.keys - beforeById.keys).sorted(),
        removed = (beforeById.keys - afterById.keys).sorted(),
        stillFailing =
            common
                .filter {
                    beforeById.getValue(it).verdict.isBlocking && afterById.getValue(it).verdict.isBlocking
                }.sorted(),
    )
}

/**
 * Flakiness tracker: a check that flips verdicts across runs is worse than
 * a failing one, because it trains everyone to ignore red. Tracks flip rate
 * over a window and quarantines checks above a threshold.
 */
public class FlakinessTracker(
    private val windowSize: Int = 20,
) {
    init {
        require(windowSize >= 3) { "window too small" }
    }

    private val history = mutableMapOf<String, ArrayDeque<QaVerdict>>()

    public fun record(report: QaReport) {
        for (result in report.results) {
            if (result.verdict == QaVerdict.SKIPPED) continue
            val deque = history.getOrPut(result.id) { ArrayDeque() }
            deque.addLast(result.verdict)
            while (deque.size > windowSize) deque.removeFirst()
        }
    }

    public fun flipRate(checkId: String): Double {
        val deque = history[checkId] ?: return 0.0
        if (deque.size < 2) return 0.0
        var flips = 0
        val list = deque.toList()
        for (i in 1 until list.size) {
            val wasBlocking = list[i - 1].isBlocking
            val isBlocking = list[i].isBlocking
            if (wasBlocking != isBlocking) flips++
        }
        return flips.toDouble() / (list.size - 1)
    }

    public fun failureRate(checkId: String): Double {
        val deque = history[checkId] ?: return 0.0
        if (deque.isEmpty()) return 0.0
        return deque.count { it.isBlocking }.toDouble() / deque.size
    }

    public fun runs(checkId: String): Int = history[checkId]?.size ?: 0

    /** Checks whose flip rate exceeds [threshold] with enough history. */
    public fun quarantineCandidates(
        threshold: Double = 0.2,
        minRuns: Int = 8,
    ): List<Pair<String, Double>> =
        history.keys
            .filter { runs(it) >= minRuns && flipRate(it) > threshold }
            .map { it to flipRate(it) }
            .sortedByDescending { it.second }

    public fun checkIds(): Set<String> = history.keys.toSet()
}
