package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Local metrics (number 98): counters, gauges, histograms and summaries
 * with label cardinality guards and Prometheus text exposition, so the same
 * numbers can be scraped by a local Prometheus, rendered in the TUI, or
 * asserted in tests. No registry magic: a [MetricsRegistry] is a value the
 * caller owns and passes around.
 */

public typealias Labels = Map<String, String>

public fun labelsOf(vararg pairs: Pair<String, String>): Labels = mapOf(*pairs)

internal fun canonicalLabels(labels: Labels): String = labels.toSortedMap().entries.joinToString(",") { "${it.key}=\"${it.value}\"" }

internal fun validateMetricName(name: String) {
    require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' || it == ':' }) {
        "invalid metric name: '$name'"
    }
    require(!name.first().isDigit()) { "metric name must not start with a digit: '$name'" }
}

public class Counter(
    public val name: String,
    public val help: String = "",
) {
    private val series = mutableMapOf<String, Double>()
    private val labelSets = mutableMapOf<String, Labels>()

    init {
        validateMetricName(name)
    }

    public fun inc(
        labels: Labels = emptyMap(),
        amount: Double = 1.0,
    ) {
        require(amount >= 0.0) { "counter '$name' cannot decrease" }
        val key = canonicalLabels(labels)
        series[key] = (series[key] ?: 0.0) + amount
        labelSets.putIfAbsent(key, labels)
    }

    public fun value(labels: Labels = emptyMap()): Double = series[canonicalLabels(labels)] ?: 0.0

    public fun total(): Double = series.values.sum()

    public val seriesCount: Int get() = series.size

    public fun seriesSnapshot(): List<Pair<Labels, Double>> =
        series.entries.sortedBy { it.key }.map { labelSets.getValue(it.key) to it.value }

    /** Rate per second between two snapshots of the same counter. */
    public fun ratePerSecond(
        previousTotal: Double,
        elapsedMs: Long,
    ): Double {
        require(elapsedMs > 0) { "elapsed must be positive" }
        val delta = total() - previousTotal
        // Counter reset (process restart) reads as rate from zero.
        val effective = if (delta < 0) total() else delta
        return effective * 1000.0 / elapsedMs
    }
}

public class Gauge(
    public val name: String,
    public val help: String = "",
) {
    private val series = mutableMapOf<String, Double>()
    private val labelSets = mutableMapOf<String, Labels>()

    init {
        validateMetricName(name)
    }

    public fun set(
        value: Double,
        labels: Labels = emptyMap(),
    ) {
        val key = canonicalLabels(labels)
        series[key] = value
        labelSets.putIfAbsent(key, labels)
    }

    public fun add(
        delta: Double,
        labels: Labels = emptyMap(),
    ) {
        set(value(labels) + delta, labels)
    }

    public fun value(labels: Labels = emptyMap()): Double = series[canonicalLabels(labels)] ?: 0.0

    public val seriesCount: Int get() = series.size

    public fun seriesSnapshot(): List<Pair<Labels, Double>> =
        series.entries.sortedBy { it.key }.map { labelSets.getValue(it.key) to it.value }
}

/**
 * Classic histogram with cumulative buckets. Quantiles are estimated by
 * linear interpolation inside the bucket (Prometheus `histogram_quantile`
 * semantics), which is the honest precision bucketed data allows.
 */
public class Histogram(
    public val name: String,
    public val help: String = "",
    buckets: DoubleArray = DEFAULT_BUCKETS,
) {
    public val bucketBounds: DoubleArray = buckets.copyOf().also { it.sort() }

    private class Series(
        val bucketCounts: LongArray,
        var sum: Double,
        var count: Long,
    )

    private val series = mutableMapOf<String, Series>()
    private val labelSets = mutableMapOf<String, Labels>()

    init {
        validateMetricName(name)
        require(bucketBounds.isNotEmpty()) { "histogram needs buckets" }
    }

    public fun observe(
        value: Double,
        labels: Labels = emptyMap(),
    ) {
        require(!value.isNaN()) { "cannot observe NaN in '$name'" }
        val key = canonicalLabels(labels)
        val entry =
            series.getOrPut(key) {
                labelSets[key] = labels
                Series(LongArray(bucketBounds.size + 1), 0.0, 0L)
            }
        var placed = false
        for (i in bucketBounds.indices) {
            if (value <= bucketBounds[i]) {
                entry.bucketCounts[i]++
                placed = true
                break
            }
        }
        if (!placed) entry.bucketCounts[bucketBounds.size]++
        entry.sum += value
        entry.count++
    }

    public fun count(labels: Labels = emptyMap()): Long = series[canonicalLabels(labels)]?.count ?: 0L

    public fun sum(labels: Labels = emptyMap()): Double = series[canonicalLabels(labels)]?.sum ?: 0.0

    public fun mean(labels: Labels = emptyMap()): Double {
        val entry = series[canonicalLabels(labels)] ?: return 0.0
        return if (entry.count == 0L) 0.0 else entry.sum / entry.count
    }

    /** Cumulative bucket counts including the +Inf bucket, Prometheus-style. */
    public fun cumulativeBuckets(labels: Labels = emptyMap()): List<Pair<Double, Long>> {
        val entry =
            series[canonicalLabels(labels)]
                ?: return bucketBounds.map { it to 0L } + (Double.POSITIVE_INFINITY to 0L)
        val out = mutableListOf<Pair<Double, Long>>()
        var cumulative = 0L
        for (i in bucketBounds.indices) {
            cumulative += entry.bucketCounts[i]
            out += bucketBounds[i] to cumulative
        }
        cumulative += entry.bucketCounts[bucketBounds.size]
        out += Double.POSITIVE_INFINITY to cumulative
        return out
    }

    public fun quantile(
        q: Double,
        labels: Labels = emptyMap(),
    ): Double {
        require(q in 0.0..1.0) { "quantile out of range" }
        val entry = series[canonicalLabels(labels)] ?: return 0.0
        if (entry.count == 0L) return 0.0
        val rank = q * entry.count
        var cumulative = 0L
        var previousBound = 0.0
        var previousCumulative = 0L
        for (i in bucketBounds.indices) {
            cumulative += entry.bucketCounts[i]
            if (cumulative >= rank) {
                val bucketCount = cumulative - previousCumulative
                if (bucketCount == 0L) return bucketBounds[i]
                val fraction = (rank - previousCumulative) / bucketCount
                return previousBound + fraction * (bucketBounds[i] - previousBound)
            }
            previousBound = bucketBounds[i]
            previousCumulative = cumulative
        }
        return bucketBounds.last()
    }

    public val seriesCount: Int get() = series.size

    public fun labelSetsSnapshot(): List<Labels> = series.keys.sorted().map { labelSets.getValue(it) }

    public companion object {
        /** Seconds-oriented default buckets (render/encode durations). */
        public val DEFAULT_BUCKETS: DoubleArray =
            doubleArrayOf(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 30.0, 60.0)

        /** Millisecond buckets for frame times. */
        public val FRAME_MS_BUCKETS: DoubleArray =
            doubleArrayOf(1.0, 2.0, 4.0, 8.0, 12.0, 16.7, 25.0, 33.3, 50.0, 100.0, 250.0)
    }
}

/** Sliding-window summary with exact quantiles over retained samples. */
public class Summary(
    public val name: String,
    public val help: String = "",
    private val windowSize: Int = 1024,
) {
    init {
        validateMetricName(name)
        require(windowSize >= 16) { "window too small" }
    }

    private val samples = ArrayDeque<Double>(windowSize)
    private var totalCount = 0L
    private var totalSum = 0.0

    public fun observe(value: Double) {
        require(!value.isNaN()) { "cannot observe NaN in '$name'" }
        if (samples.size >= windowSize) samples.removeFirst()
        samples.addLast(value)
        totalCount++
        totalSum += value
    }

    public val count: Long get() = totalCount
    public val retained: Int get() = samples.size

    public fun mean(): Double = if (totalCount == 0L) 0.0 else totalSum / totalCount

    public fun quantile(q: Double): Double {
        if (samples.isEmpty()) return 0.0
        return QaMath.percentile(samples.toDoubleArray(), q * 100.0)
    }

    public fun stdDev(): Double = if (samples.size < 2) 0.0 else QaMath.stdDev(samples.toDoubleArray(), population = false)
}

/**
 * Registry with a cardinality guard: unbounded label values (render ids,
 * file names) are the classic way local metrics explode memory, so series
 * creation beyond [maxSeriesPerMetric] is refused and counted.
 */
public class MetricsRegistry(
    private val maxSeriesPerMetric: Int = 512,
) {
    private val counters = LinkedHashMap<String, Counter>()
    private val gauges = LinkedHashMap<String, Gauge>()
    private val histograms = LinkedHashMap<String, Histogram>()
    private val summaries = LinkedHashMap<String, Summary>()
    private var refusedSeries = 0L

    public fun counter(
        name: String,
        help: String = "",
    ): Counter = counters.getOrPut(name) { Counter(name, help) }

    public fun gauge(
        name: String,
        help: String = "",
    ): Gauge = gauges.getOrPut(name) { Gauge(name, help) }

    public fun histogram(
        name: String,
        help: String = "",
        buckets: DoubleArray = Histogram.DEFAULT_BUCKETS,
    ): Histogram = histograms.getOrPut(name) { Histogram(name, help, buckets) }

    public fun summary(
        name: String,
        help: String = "",
    ): Summary = summaries.getOrPut(name) { Summary(name, help) }

    /** Guarded counter increment: returns false when cardinality is exceeded. */
    public fun incCounter(
        name: String,
        labels: Labels = emptyMap(),
        amount: Double = 1.0,
    ): Boolean {
        val counter = counter(name)
        val isNewSeries = counter.seriesSnapshot().none { it.first == labels }
        if (isNewSeries && counter.seriesCount >= maxSeriesPerMetric) {
            refusedSeries++
            return false
        }
        counter.inc(labels, amount)
        return true
    }

    public fun refusedSeriesCount(): Long = refusedSeries

    public fun metricNames(): Set<String> = counters.keys + gauges.keys + histograms.keys + summaries.keys

    public fun totalSeries(): Int =
        counters.values.sumOf { it.seriesCount } +
            gauges.values.sumOf { it.seriesCount } +
            histograms.values.sumOf { it.seriesCount } +
            summaries.size

    /** Prometheus text exposition format (version 0.0.4). */
    public fun prometheusExposition(): String =
        buildString {
            for ((name, counter) in counters.toSortedMap()) {
                if (counter.help.isNotEmpty()) appendLine("# HELP $name ${counter.help}")
                appendLine("# TYPE $name counter")
                for ((labels, value) in counter.seriesSnapshot()) {
                    append(name).append(labelBlock(labels)).append(' ')
                    appendLine(formatValue(value))
                }
            }
            for ((name, gauge) in gauges.toSortedMap()) {
                if (gauge.help.isNotEmpty()) appendLine("# HELP $name ${gauge.help}")
                appendLine("# TYPE $name gauge")
                for ((labels, value) in gauge.seriesSnapshot()) {
                    append(name).append(labelBlock(labels)).append(' ')
                    appendLine(formatValue(value))
                }
            }
            for ((name, histogram) in histograms.toSortedMap()) {
                if (histogram.help.isNotEmpty()) appendLine("# HELP $name ${histogram.help}")
                appendLine("# TYPE $name histogram")
                for (labels in histogram.labelSetsSnapshot()) {
                    for ((bound, cumulative) in histogram.cumulativeBuckets(labels)) {
                        val le = if (bound.isInfinite()) "+Inf" else formatValue(bound)
                        append(name).append("_bucket")
                        append(labelBlock(labels + ("le" to le))).append(' ')
                        appendLine(cumulative.toString())
                    }
                    append(name).append("_sum").append(labelBlock(labels)).append(' ')
                    appendLine(formatValue(histogram.sum(labels)))
                    append(name).append("_count").append(labelBlock(labels)).append(' ')
                    appendLine(histogram.count(labels).toString())
                }
            }
            for ((name, summary) in summaries.toSortedMap()) {
                if (summary.help.isNotEmpty()) appendLine("# HELP $name ${summary.help}")
                appendLine("# TYPE $name summary")
                for (q in listOf(0.5, 0.9, 0.95, 0.99)) {
                    append(name).append(labelBlock(mapOf("quantile" to q.toString()))).append(' ')
                    appendLine(formatValue(summary.quantile(q)))
                }
                append(name).append("_sum ").appendLine(formatValue(summary.mean() * summary.count))
                append(name).append("_count ").appendLine(summary.count.toString())
            }
        }.trimEnd()

    private fun labelBlock(labels: Labels): String {
        if (labels.isEmpty()) return ""
        val inner =
            labels.toSortedMap().entries.joinToString(",") { (key, value) ->
                "$key=\"${value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")}\""
            }
        return "{$inner}"
    }

    private fun formatValue(value: Double): String =
        when {
            value.isNaN() -> "NaN"
            value.isInfinite() -> if (value > 0) "+Inf" else "-Inf"
            value == value.toLong().toDouble() && abs(value) < 1e15 -> value.toLong().toString()
            else -> QaMath.formatFixed(value, 6).trimEnd('0').trimEnd('.')
        }
}

/**
 * Exponentially weighted moving average + variance: the cheap online
 * statistic behind anomaly detection and adaptive budgets.
 */
public class Ewma(
    private val alpha: Double,
) {
    init {
        require(alpha in 0.0..1.0 && alpha > 0.0) { "alpha must be in (0, 1]" }
    }

    public var mean: Double = 0.0
        private set
    public var variance: Double = 0.0
        private set
    public var count: Long = 0L
        private set

    public fun update(value: Double): Double {
        count++
        if (count == 1L) {
            mean = value
            variance = 0.0
            return mean
        }
        val delta = value - mean
        mean += alpha * delta
        variance = (1 - alpha) * (variance + alpha * delta * delta)
        return mean
    }

    public val stdDev: Double get() = sqrt(variance)

    /** How many EWMA standard deviations [value] sits from the mean. */
    public fun zScore(value: Double): Double = if (stdDev == 0.0) 0.0 else (value - mean) / stdDev
}

/** Fixed-window rate counter (events per window) with bucketed history. */
public class WindowedRate(
    private val windowMs: Long,
    private val bucketCount: Int = 12,
) {
    init {
        require(windowMs > 0 && bucketCount > 0) { "bad window configuration" }
    }

    private val buckets = LongArray(bucketCount)
    private var currentBucketStartMs: Long = Long.MIN_VALUE
    private var currentIndex: Int = 0

    private fun advance(nowMs: Long) {
        if (currentBucketStartMs == Long.MIN_VALUE) {
            currentBucketStartMs = nowMs - (nowMs % windowMs)
            return
        }
        val bucketStart = nowMs - (nowMs % windowMs)
        val steps = ((bucketStart - currentBucketStartMs) / windowMs).toInt()
        if (steps <= 0) return
        if (steps >= bucketCount) {
            buckets.fill(0L)
            currentIndex = 0
        } else {
            repeat(steps) {
                currentIndex = (currentIndex + 1) % bucketCount
                buckets[currentIndex] = 0L
            }
        }
        currentBucketStartMs = bucketStart
    }

    public fun record(
        nowMs: Long,
        amount: Long = 1L,
    ) {
        advance(nowMs)
        buckets[currentIndex] += amount
    }

    /** Events in the trailing [bucketCount] windows including the current one. */
    public fun countInWindow(nowMs: Long): Long {
        advance(nowMs)
        return buckets.sum()
    }

    public fun ratePerSecond(nowMs: Long): Double = countInWindow(nowMs) * 1000.0 / (windowMs * bucketCount)

    public fun currentBucketCount(nowMs: Long): Long {
        advance(nowMs)
        return buckets[currentIndex]
    }
}
