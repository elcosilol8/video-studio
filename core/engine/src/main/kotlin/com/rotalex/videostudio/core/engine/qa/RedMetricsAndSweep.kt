package com.rotalex.videostudio.core.engine.qa

/**
 * Derived observability and parameter-sweep QA (numbers 97/98):
 * RED metrics (rate/errors/duration) computed from spans and logs without
 * extra instrumentation, and sweep evaluation that renders a preset across
 * a parameter grid and judges every cell plus the grid's consistency.
 */

/** RED metrics for one operation over a window. */
public data class RedMetrics(
    val operation: String,
    val requests: Int,
    val errors: Int,
    val errorRate: Double,
    val ratePerSecond: Double,
    val meanDurationMs: Double,
    val p50DurationMs: Double,
    val p95DurationMs: Double,
    val p99DurationMs: Double,
)

public object RedMetricsCalculator {
    /** RED from finished spans, grouped by span name. */
    public fun fromSpans(
        spans: List<Span>,
        fromEpochMs: Long,
        toEpochMs: Long,
    ): List<RedMetrics> {
        require(toEpochMs > fromEpochMs) { "empty window" }
        val inWindow = spans.filter { it.startEpochMs in fromEpochMs..toEpochMs && it.finished }
        val windowSeconds = (toEpochMs - fromEpochMs) / 1000.0
        return inWindow
            .groupBy { it.name }
            .entries
            .sortedBy { it.key }
            .map { (operation, operationSpans) ->
                val durations = operationSpans.map { it.durationMs.toDouble() }.toDoubleArray()
                val errors = operationSpans.count { it.status == SpanStatus.ERROR }
                RedMetrics(
                    operation = operation,
                    requests = operationSpans.size,
                    errors = errors,
                    errorRate = errors.toDouble() / operationSpans.size,
                    ratePerSecond = operationSpans.size / windowSeconds,
                    meanDurationMs = QaMath.mean(durations),
                    p50DurationMs = QaMath.percentile(durations, 50.0),
                    p95DurationMs = QaMath.percentile(durations, 95.0),
                    p99DurationMs = QaMath.percentile(durations, 99.0),
                )
            }
    }

    /** Error budget burn implied by RED metrics against an SLO target. */
    public fun burnRate(
        metrics: RedMetrics,
        targetFraction: Double,
    ): Double {
        require(targetFraction in 0.0..1.0 && targetFraction < 1.0) { "bad target" }
        val allowed = 1.0 - targetFraction
        return if (allowed <= 0.0) 0.0 else metrics.errorRate / allowed
    }

    /** Operations breaching an error-rate or p95 budget, worst first. */
    public fun breaches(
        metrics: List<RedMetrics>,
        maxErrorRate: Double = 0.01,
        maxP95DurationMs: Double = 30_000.0,
        minRequests: Int = 10,
    ): List<RedMetrics> =
        metrics
            .filter { it.requests >= minRequests }
            .filter { it.errorRate > maxErrorRate || it.p95DurationMs > maxP95DurationMs }
            .sortedWith(
                compareByDescending<RedMetrics> { it.errorRate }
                    .thenByDescending { it.p95DurationMs },
            )

    /** Feeds RED metrics into a registry (counters + histogram) for scraping. */
    public fun publishTo(
        metrics: List<RedMetrics>,
        registry: MetricsRegistry,
    ) {
        val requests = registry.counter("operation_requests_total", "requests by operation")
        val errors = registry.counter("operation_errors_total", "errors by operation")
        val duration =
            registry.histogram(
                "operation_duration_ms",
                "operation duration",
                Histogram.FRAME_MS_BUCKETS + doubleArrayOf(500.0, 1000.0, 5000.0, 30000.0),
            )
        for (metric in metrics) {
            val labels = labelsOf("operation" to metric.operation)
            requests.inc(labels, metric.requests.toDouble())
            if (metric.errors > 0) errors.inc(labels, metric.errors.toDouble())
            duration.observe(metric.p95DurationMs, labels)
        }
    }

    /** Log-derived error rate per logger (when spans are unavailable). */
    public fun errorRatesFromLogs(records: List<LogRecord>): List<Pair<String, Double>> {
        if (records.isEmpty()) return emptyList()
        return records
            .groupBy { it.logger }
            .entries
            .map { (logger, loggerRecords) ->
                val errors = loggerRecords.count { it.level.atLeast(LogLevel.ERROR) }
                logger to errors.toDouble() / loggerRecords.size
            }.sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
    }
}

/** One cell of a parameter sweep: parameters + rendered probe + timings. */
public data class SweepCell(
    val parameters: Map<String, String>,
    val frame: ArgbFrame,
    val renderHash: Long,
    val frameTimeMs: Double = 0.0,
) {
    public val cellId: String get() = Canonical.of(parameters)
}

public data class SweepReport(
    val presetId: String,
    val cells: Int,
    val distinctRenders: Int,
    val blankCells: List<String>,
    val duplicateCells: List<List<String>>,
    val slowestCell: String?,
    val verdict: QaVerdict,
    val problems: List<String>,
)

/**
 * Parameter-sweep QA: a preset rendered across its parameter grid must
 * (a) never produce blank frames, (b) actually respond to parameters
 * (distinct renders), (c) not have dead parameter combinations producing
 * identical output, and (d) stay inside the frame budget in every cell.
 */
public object SweepQa {
    public fun evaluate(
        presetId: String,
        cells: List<SweepCell>,
        frameBudgetMs: Double = 33.3,
        minDistinctFraction: Double = 0.8,
    ): SweepReport {
        require(cells.isNotEmpty()) { "sweep has no cells" }
        val problems = mutableListOf<String>()
        val blankCells =
            cells
                .filter { it.frame.meanLuma() <= 4.0 || it.frame.meanLuma() >= 251.0 }
                .map { it.cellId }
        if (blankCells.isNotEmpty()) {
            problems += "${blankCells.size} blank cells"
        }
        val byHash = cells.groupBy { it.renderHash }
        val duplicateCells =
            byHash.values
                .filter { it.size > 1 }
                .map { group -> group.map { it.cellId }.sorted() }
        val distinctFraction = byHash.size.toDouble() / cells.size
        if (distinctFraction < minDistinctFraction) {
            problems += "only ${byHash.size}/${cells.size} distinct renders " +
                "(${QaMath.formatFixed(distinctFraction * 100, 0)}%); parameters may be dead"
        }
        val slowest = cells.maxByOrNull { it.frameTimeMs }
        if (slowest != null && slowest.frameTimeMs > frameBudgetMs) {
            problems += "slowest cell ${slowest.cellId} at " +
                "${QaMath.formatFixed(slowest.frameTimeMs, 1)}ms > ${frameBudgetMs}ms budget"
        }
        // Parameter sensitivity: for each parameter, does changing it ever
        // change the render (holding others fixed where comparable)?
        val parameterNames = cells.flatMap { it.parameters.keys }.toSet()
        for (parameter in parameterNames.sorted()) {
            val values = cells.mapNotNull { it.parameters[parameter] }.toSet()
            if (values.size < 2) continue
            val hashesByValue =
                cells
                    .groupBy { it.parameters[parameter] }
                    .mapValues { (_, group) -> group.map { it.renderHash }.toSet() }
            val allSame = hashesByValue.values.all { it == hashesByValue.values.first() }
            if (allSame && byHash.size == 1) {
                problems += "parameter '$parameter' never changes the render"
            }
        }
        return SweepReport(
            presetId = presetId,
            cells = cells.size,
            distinctRenders = byHash.size,
            blankCells = blankCells,
            duplicateCells = duplicateCells,
            slowestCell = slowest?.cellId,
            verdict = if (problems.isEmpty()) QaVerdict.PASS else QaVerdict.FAIL,
            problems = problems,
        )
    }

    public fun toCheckResult(report: SweepReport): CheckResult =
        CheckResult(
            id = "sweep:${report.presetId}",
            title = "parameter sweep ${report.presetId}",
            verdict = report.verdict,
            severity = if (report.verdict == QaVerdict.FAIL) Severity.HIGH else Severity.INFO,
            message = report.problems.joinToString("; "),
            measurements =
                listOf(
                    Measurement("cells", report.cells.toDouble()),
                    Measurement("distinctRenders", report.distinctRenders.toDouble()),
                    Measurement("blankCells", report.blankCells.size.toDouble(), "", "== 0", report.blankCells.isEmpty()),
                ),
        )

    /**
     * Cartesian grid of parameter values, capped: grids explode, so the cap
     * forces an explicit sampling decision instead of a 10k-render surprise.
     */
    public fun grid(
        parameters: Map<String, List<String>>,
        maxCells: Int = 256,
    ): List<Map<String, String>> {
        require(parameters.isNotEmpty()) { "no parameters" }
        var cells = listOf(emptyMap<String, String>())
        for ((name, values) in parameters.toSortedMap()) {
            require(values.isNotEmpty()) { "parameter '$name' has no values" }
            cells = cells.flatMap { cell -> values.map { value -> cell + (name to value) } }
            require(cells.size <= maxCells) {
                "grid exceeds $maxCells cells at parameter '$name'; sample instead"
            }
        }
        return cells
    }

    /** Seeded random sampling of a large grid (deterministic subset). */
    public fun sampledGrid(
        parameters: Map<String, List<String>>,
        sampleCount: Int,
        seed: Long = 13L,
    ): List<Map<String, String>> {
        require(sampleCount > 0) { "sampleCount must be positive" }
        val rng = Xoshiro256StarStar(seed)
        val seen = LinkedHashSet<Map<String, String>>()
        var attempts = 0
        while (seen.size < sampleCount && attempts < sampleCount * 50) {
            attempts++
            val cell =
                parameters.toSortedMap().mapValues { (_, values) ->
                    values[rng.nextInt(values.size)]
                }
            seen += cell
        }
        return seen.toList()
    }
}
