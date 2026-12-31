package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs

/**
 * Time-series storage, downsampling and incident correlation (number 98).
 * The local dashboard reads from here: raw points for recent windows,
 * LTTB-downsampled points for charts, and a merged incident timeline that
 * lines up alerts, errors and slow traces on one clock.
 */

public data class TimePoint(
    val timestampEpochMs: Long,
    val value: Double,
)

public class TimeSeries(
    public val name: String,
    private val maxPoints: Int = 100_000,
) {
    init {
        require(maxPoints > 0) { "maxPoints must be positive" }
    }

    private val points = ArrayDeque<TimePoint>()
    private var dropped = 0L

    /** Appends a point; out-of-order points are inserted in timestamp order. */
    public fun append(
        timestampEpochMs: Long,
        value: Double,
    ) {
        require(!value.isNaN()) { "NaN point in series '$name'" }
        val point = TimePoint(timestampEpochMs, value)
        if (points.isEmpty() || timestampEpochMs >= points.last().timestampEpochMs) {
            points.addLast(point)
        } else {
            val list = points.toMutableList()
            val index = list.binarySearchBy(timestampEpochMs) { it.timestampEpochMs }
            list.add(if (index < 0) -index - 1 else index, point)
            points.clear()
            points.addAll(list)
        }
        while (points.size > maxPoints) {
            points.removeFirst()
            dropped++
        }
    }

    public val size: Int get() = points.size

    public fun droppedCount(): Long = dropped

    public fun all(): List<TimePoint> = points.toList()

    public fun window(
        fromEpochMs: Long,
        toEpochMs: Long,
    ): List<TimePoint> = points.filter { it.timestampEpochMs in fromEpochMs..toEpochMs }

    public fun latest(): TimePoint? = points.lastOrNull()

    /** Value at or before [timestampEpochMs] (step interpolation). */
    public fun valueAt(timestampEpochMs: Long): Double? {
        var result: Double? = null
        for (point in points) {
            if (point.timestampEpochMs > timestampEpochMs) break
            result = point.value
        }
        return result
    }

    /** Linear interpolation between neighbouring points. */
    public fun interpolatedAt(timestampEpochMs: Long): Double? {
        if (points.isEmpty()) return null
        if (timestampEpochMs <= points.first().timestampEpochMs) return points.first().value
        if (timestampEpochMs >= points.last().timestampEpochMs) return points.last().value
        val list = points.toList()
        for (i in 1 until list.size) {
            if (list[i].timestampEpochMs >= timestampEpochMs) {
                val before = list[i - 1]
                val after = list[i]
                val span = after.timestampEpochMs - before.timestampEpochMs
                if (span == 0L) return after.value
                val fraction = (timestampEpochMs - before.timestampEpochMs).toDouble() / span
                return QaMath.lerp(before.value, after.value, fraction)
            }
        }
        return points.last().value
    }

    public data class WindowStats(
        val count: Int,
        val mean: Double,
        val min: Double,
        val max: Double,
        val last: Double,
        val ratePerSecond: Double,
    )

    public fun stats(
        fromEpochMs: Long,
        toEpochMs: Long,
    ): WindowStats {
        val window = window(fromEpochMs, toEpochMs)
        if (window.isEmpty()) return WindowStats(0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val values = window.map { it.value }.toDoubleArray()
        val durationSeconds = (toEpochMs - fromEpochMs) / 1000.0
        val rate =
            if (durationSeconds > 0 && window.size >= 2) {
                (window.last().value - window.first().value) / durationSeconds
            } else {
                0.0
            }
        return WindowStats(
            count = window.size,
            mean = QaMath.mean(values),
            min = values.min(),
            max = values.max(),
            last = window.last().value,
            ratePerSecond = rate,
        )
    }

    /**
     * Largest-Triangle-Three-Buckets downsampling: keeps visual shape
     * (peaks/valleys) far better than stride sampling for charts.
     */
    public fun downsampleLttb(targetPoints: Int): List<TimePoint> {
        require(targetPoints >= 3) { "targetPoints must be >= 3" }
        val data = points.toList()
        if (data.size <= targetPoints) return data
        val sampled = mutableListOf(data.first())
        val bucketSize = (data.size - 2).toDouble() / (targetPoints - 2)
        var previousIndex = 0
        for (bucket in 0 until targetPoints - 2) {
            val bucketStart = (bucket * bucketSize).toInt() + 1
            val bucketEnd = minOf(((bucket + 1) * bucketSize).toInt() + 1, data.size - 1)
            // Average of the next bucket.
            val nextStart = bucketEnd
            val nextEnd = minOf(((bucket + 2) * bucketSize).toInt() + 1, data.size)
            var avgX = 0.0
            var avgY = 0.0
            val nextCount = maxOf(1, nextEnd - nextStart)
            for (i in nextStart until nextEnd) {
                avgX += data[i].timestampEpochMs.toDouble()
                avgY += data[i].value
            }
            avgX /= nextCount
            avgY /= nextCount
            // Point in this bucket forming the largest triangle.
            val previous = data[previousIndex]
            var bestIndex = bucketStart
            var bestArea = -1.0
            for (i in bucketStart until bucketEnd) {
                val area =
                    abs(
                        (previous.timestampEpochMs - avgX) * (data[i].value - previous.value) -
                            (previous.timestampEpochMs - data[i].timestampEpochMs) *
                            (avgY - previous.value),
                    ) / 2.0
                if (area > bestArea) {
                    bestArea = area
                    bestIndex = i
                }
            }
            sampled += data[bestIndex]
            previousIndex = bestIndex
        }
        sampled += data.last()
        return sampled
    }

    /** ASCII sparkline over the last [buckets] aggregated means. */
    public fun sparkline(buckets: Int = 40): String {
        require(buckets > 0) { "buckets must be positive" }
        if (points.isEmpty()) return ""
        val data = points.toList()
        val means = DoubleArray(buckets)
        val counts = IntArray(buckets)
        for ((index, point) in data.withIndex()) {
            val bucket = minOf(buckets - 1, index * buckets / data.size)
            means[bucket] += point.value
            counts[bucket]++
        }
        for (i in means.indices) if (counts[i] > 0) means[i] /= counts[i]
        val min = means.min()
        val max = means.max()
        val levels = "▁▂▃▄▅▆▇█"
        return buildString {
            for (value in means) {
                val fraction = if (max == min) 0.5 else (value - min) / (max - min)
                append(levels[(fraction * (levels.length - 1)).toInt()])
            }
        }
    }

    /** Prunes points older than [cutoffEpochMs]; returns how many. */
    public fun pruneOlderThan(cutoffEpochMs: Long): Int {
        var removed = 0
        while (points.isNotEmpty() && points.first().timestampEpochMs < cutoffEpochMs) {
            points.removeFirst()
            removed++
        }
        return removed
    }
}

/** Registry of named series with a shared retention sweep. */
public class TimeSeriesStore(
    private val maxPointsPerSeries: Int = 100_000,
) {
    private val series = LinkedHashMap<String, TimeSeries>()

    public fun series(name: String): TimeSeries = series.getOrPut(name) { TimeSeries(name, maxPointsPerSeries) }

    public fun record(
        name: String,
        timestampEpochMs: Long,
        value: Double,
    ) {
        series(name).append(timestampEpochMs, value)
    }

    public fun names(): List<String> = series.keys.sorted()

    public fun totalPoints(): Int = series.values.sumOf { it.size }

    public fun pruneAll(cutoffEpochMs: Long): Int = series.values.sumOf { it.pruneOlderThan(cutoffEpochMs) }

    /** Feeds alert evaluation: latest values as a metric map. */
    public fun latestValues(): Map<String, Double> = series.entries.mapNotNull { (name, s) -> s.latest()?.let { name to it.value } }.toMap()
}

public enum class IncidentEventKind { ALERT_FIRING, ALERT_RESOLVED, ERROR_LOG, SLOW_TRACE, HEALTH_CHANGE, NOTE }

public data class IncidentEvent(
    val timestampEpochMs: Long,
    val kind: IncidentEventKind,
    val title: String,
    val detail: String = "",
    val severity: Severity = Severity.MEDIUM,
    val traceId: String = "",
)

/**
 * Merges alerts, error logs and slow traces into one chronological incident
 * timeline, collapsing bursts of identical errors so the story stays readable.
 */
public object IncidentTimeline {
    public fun build(
        transitions: List<AlertTransition>,
        errorLogs: List<LogRecord>,
        spans: List<Span>,
        slowTraceThresholdMs: Long = 30_000L,
    ): List<IncidentEvent> {
        val events = mutableListOf<IncidentEvent>()
        for (transition in transitions) {
            when (transition.to) {
                AlertState.FIRING, AlertState.SILENCED ->
                    events +=
                        IncidentEvent(
                            transition.atEpochMs,
                            IncidentEventKind.ALERT_FIRING,
                            "alert ${transition.ruleId} firing",
                            "value=${transition.value}",
                            transition.severity,
                        )
                AlertState.RESOLVED ->
                    events +=
                        IncidentEvent(
                            transition.atEpochMs,
                            IncidentEventKind.ALERT_RESOLVED,
                            "alert ${transition.ruleId} resolved",
                            "value=${transition.value}",
                            Severity.INFO,
                        )
                else -> Unit
            }
        }
        // Collapse error bursts: same logger+type within 60 s is one event.
        val sortedErrors =
            errorLogs
                .filter { it.level.atLeast(LogLevel.ERROR) }
                .sortedBy { it.timestampEpochMs }
        var burstStart: LogRecord? = null
        var burstCount = 0

        fun flushBurst() {
            val start = burstStart ?: return
            events +=
                IncidentEvent(
                    start.timestampEpochMs,
                    IncidentEventKind.ERROR_LOG,
                    "${start.logger}: ${start.message}",
                    if (burstCount > 1) "x$burstCount in burst" else start.errorMessage,
                    Severity.HIGH,
                    start.traceId,
                )
            burstStart = null
            burstCount = 0
        }
        for (record in sortedErrors) {
            val current = burstStart
            if (current != null &&
                current.logger == record.logger &&
                current.errorType == record.errorType &&
                record.timestampEpochMs - current.timestampEpochMs <= 60_000L
            ) {
                burstCount++
            } else {
                flushBurst()
                burstStart = record
                burstCount = 1
            }
        }
        flushBurst()
        val slowRoots =
            spans.filter {
                it.parentSpanId.isEmpty() && it.durationMs >= slowTraceThresholdMs
            }
        for (span in slowRoots) {
            events +=
                IncidentEvent(
                    span.startEpochMs,
                    IncidentEventKind.SLOW_TRACE,
                    "slow trace ${span.name} (${span.durationMs}ms)",
                    severity = Severity.MEDIUM,
                    traceId = span.traceId,
                )
        }
        return events.sortedWith(
            compareBy<IncidentEvent> { it.timestampEpochMs }.thenBy { it.kind.ordinal },
        )
    }

    public fun render(events: List<IncidentEvent>): String =
        buildString {
            for (event in events) {
                append(event.timestampEpochMs)
                append(" [").append(event.kind.name).append("] ")
                append(event.title)
                if (event.detail.isNotEmpty()) append(" — ").append(event.detail)
                if (event.traceId.isNotEmpty()) append(" trace=").append(event.traceId.take(8))
                appendLine()
            }
        }.trimEnd()

    /** Incident duration: first firing to last resolution; null if unresolved. */
    public fun incidentDurationMs(events: List<IncidentEvent>): Long? {
        val firstFiring =
            events.firstOrNull { it.kind == IncidentEventKind.ALERT_FIRING }
                ?: return null
        val lastResolved =
            events.lastOrNull {
                it.kind == IncidentEventKind.ALERT_RESOLVED &&
                    it.timestampEpochMs >= firstFiring.timestampEpochMs
            } ?: return null
        return lastResolved.timestampEpochMs - firstFiring.timestampEpochMs
    }
}

/**
 * Notification routing policy: which severities go where, quiet hours, and
 * digest batching. Pure decision function; transport lives elsewhere.
 */
public data class NotificationPolicy(
    val immediateMinSeverity: Severity = Severity.HIGH,
    val digestMinSeverity: Severity = Severity.MEDIUM,
    val quietWindows: List<SilenceWindow> = emptyList(),
    val utcOffsetMinutes: Int = -180,
    val maxImmediatePerHour: Int = 10,
) {
    public enum class Route { IMMEDIATE, DIGEST, DROP }

    public fun route(
        severity: Severity,
        nowEpochMs: Long,
        immediateSentLastHour: Int,
    ): Route {
        if (severity.ordinal < digestMinSeverity.ordinal) return Route.DROP
        val minuteOfDay = (((nowEpochMs / 60_000L) + utcOffsetMinutes) % 1440 + 1440) % 1440
        val quiet = quietWindows.any { it.contains(minuteOfDay.toInt()) }
        val wantsImmediate = severity.atLeast(immediateMinSeverity)
        return when {
            wantsImmediate && severity == Severity.CRITICAL -> Route.IMMEDIATE
            wantsImmediate && quiet -> Route.DIGEST
            wantsImmediate && immediateSentLastHour >= maxImmediatePerHour -> Route.DIGEST
            wantsImmediate -> Route.IMMEDIATE
            else -> Route.DIGEST
        }
    }
}

/** Digest accumulator: batches low-severity events into one summary. */
public class NotificationDigest(
    private val maxItems: Int = 50,
) {
    private val items = mutableListOf<IncidentEvent>()
    private var overflow = 0

    public fun add(event: IncidentEvent) {
        if (items.size >= maxItems) {
            overflow++
        } else {
            items += event
        }
    }

    public val pending: Int get() = items.size + overflow

    public fun flush(): String {
        if (items.isEmpty() && overflow == 0) return ""
        val byKind = items.groupingBy { it.kind }.eachCount()
        val text =
            buildString {
                appendLine("digest: ${items.size + overflow} events")
                for ((kind, count) in byKind.toSortedMap(compareBy { it.ordinal })) {
                    appendLine("  ${kind.name}: $count")
                }
                for (event in items.take(10)) {
                    appendLine("  - ${event.title}")
                }
                if (items.size > 10) appendLine("  … and ${items.size - 10} more")
                if (overflow > 0) appendLine("  (+$overflow dropped by digest cap)")
            }.trimEnd()
        items.clear()
        overflow = 0
        return text
    }
}
