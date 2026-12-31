package com.rotalex.videostudio.core.engine.engine2.diag

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Stats

/**
 * Local metrics registry: counters, gauges and histograms with labels,
 * rendered in a Prometheus-style text format and as structured snapshots.
 * Deterministic label ordering; no external collector required.
 */
class MetricsRegistry {
    private data class SeriesKey(
        val name: String,
        val labels: Map<String, String>,
    ) {
        fun render(): String =
            if (labels.isEmpty()) {
                name
            } else {
                name +
                    labels.toSortedMap().entries.joinToString(",", "{", "}") {
                        "${it.key}=\"${it.value}\""
                    }
            }
    }

    private val counters = mutableMapOf<SeriesKey, Long>()
    private val gauges = mutableMapOf<SeriesKey, Double>()
    private val histograms = mutableMapOf<SeriesKey, MutableList<Double>>()

    fun increment(
        name: String,
        labels: Map<String, String> = emptyMap(),
        by: Long = 1,
    ) {
        require(by >= 0) { "counters only increase" }
        val key = SeriesKey(name, labels)
        counters[key] = (counters[key] ?: 0L) + by
    }

    fun setGauge(
        name: String,
        value: Double,
        labels: Map<String, String> = emptyMap(),
    ) {
        gauges[SeriesKey(name, labels)] = value
    }

    fun addGauge(
        name: String,
        delta: Double,
        labels: Map<String, String> = emptyMap(),
    ) {
        val key = SeriesKey(name, labels)
        gauges[key] = (gauges[key] ?: 0.0) + delta
    }

    fun observe(
        name: String,
        value: Double,
        labels: Map<String, String> = emptyMap(),
    ) {
        histograms.getOrPut(SeriesKey(name, labels)) { mutableListOf() } += value
    }

    fun counter(
        name: String,
        labels: Map<String, String> = emptyMap(),
    ): Long = counters[SeriesKey(name, labels)] ?: 0L

    fun gauge(
        name: String,
        labels: Map<String, String> = emptyMap(),
    ): Double? = gauges[SeriesKey(name, labels)]

    data class HistogramSummary(
        val count: Int,
        val sum: Double,
        val mean: Double,
        val median: Double,
        val p95: Double,
        val max: Double,
    )

    fun histogram(
        name: String,
        labels: Map<String, String> = emptyMap(),
    ): HistogramSummary? {
        val values = histograms[SeriesKey(name, labels)] ?: return null
        if (values.isEmpty()) return null
        return HistogramSummary(
            count = values.size,
            sum = values.sum(),
            mean = Stats.mean(values),
            median = Stats.median(values),
            p95 = Stats.percentile(values, 95.0),
            max = values.max(),
        )
    }

    /** Rate per second of a counter between two snapshots is caller's math;
     *  here we expose raw values with a timestamped snapshot. */
    data class Snapshot(
        val at: LogicalTime,
        val counters: Map<String, Long>,
        val gauges: Map<String, Double>,
        val histograms: Map<String, HistogramSummary>,
    )

    fun snapshot(now: LogicalTime): Snapshot =
        Snapshot(
            at = now,
            counters = counters.entries.associate { it.key.render() to it.value }.toSortedMap(),
            gauges = gauges.entries.associate { it.key.render() to it.value }.toSortedMap(),
            histograms =
                histograms.keys
                    .associate { key ->
                        key.render() to histogram(key.name, key.labels)!!
                    }.toSortedMap(),
        )

    fun renderPrometheus(): String =
        buildString {
            for ((key, value) in counters.entries.sortedBy { it.key.render() }) {
                appendLine("${key.render()} $value")
            }
            for ((key, value) in gauges.entries.sortedBy { it.key.render() }) {
                appendLine("${key.render()} $value")
            }
            for (key in histograms.keys.sortedBy { it.render() }) {
                val summary = histogram(key.name, key.labels) ?: continue
                appendLine("${key.render()}_count ${summary.count}")
                appendLine("${key.render()}_sum ${summary.sum}")
                appendLine("${key.render()}_p95 ${summary.p95}")
            }
        }

    fun clear() {
        counters.clear()
        gauges.clear()
        histograms.clear()
    }
}
