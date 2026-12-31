package com.rotalex.videostudio.core.engine.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How values between samples are interpolated. */
enum class Interpolation { STEP, LINEAR, SMOOTHSTEP, CATMULL_ROM }

/** One sample of a data series. */
data class DataPoint(
    val timeMs: Long,
    val value: Double,
)

/** Summary statistics of a series. */
data class SeriesStats(
    val count: Int,
    val min: Double,
    val max: Double,
    val mean: Double,
    val median: Double,
    val stdDev: Double,
    val firstValue: Double,
    val lastValue: Double,
    val totalChange: Double,
    val percentChange: Double?,
)

/**
 * An immutable time series for data-driven animation: metrics, prices,
 * sensor logs, CSV imports. Sampling is a pure function of time with
 * selectable interpolation, so charts animate deterministically and can
 * be scrubbed. Normalisation helpers map data into design space without
 * mutating the source.
 */
class DataSeries(
    points: List<DataPoint>,
    val name: String = "",
) {
    /** Points sorted by time; duplicate times keep the last value. */
    val points: List<DataPoint>

    init {
        val byTime = sortedMapOf<Long, Double>()
        for (point in points) {
            require(point.value.isFinite()) { "series values must be finite" }
            byTime[point.timeMs] = point.value
        }
        this.points = byTime.map { (time, value) -> DataPoint(time, value) }
    }

    /** True when the series has no points. */
    val isEmpty: Boolean get() = points.isEmpty()

    /** Number of points. */
    val size: Int get() = points.size

    /** First timestamp, or null when empty. */
    val startMs: Long? get() = points.firstOrNull()?.timeMs

    /** Last timestamp, or null when empty. */
    val endMs: Long? get() = points.lastOrNull()?.timeMs

    /** Covered duration in ms. */
    val durationMs: Long get() = if (points.size < 2) 0L else points.last().timeMs - points.first().timeMs

    /** Value at [timeMs] with [interpolation]; clamps outside the range. */
    fun sample(
        timeMs: Long,
        interpolation: Interpolation = Interpolation.LINEAR,
    ): Double {
        if (points.isEmpty()) return 0.0
        if (points.size == 1) return points.first().value
        if (timeMs <= points.first().timeMs) return points.first().value
        if (timeMs >= points.last().timeMs) return points.last().value
        val index = segmentIndex(timeMs)
        val a = points[index]
        val b = points[index + 1]
        val t = (timeMs - a.timeMs).toDouble() / (b.timeMs - a.timeMs)
        return when (interpolation) {
            Interpolation.STEP -> a.value
            Interpolation.LINEAR -> a.value + (b.value - a.value) * t
            Interpolation.SMOOTHSTEP -> {
                val s = t * t * (3.0 - 2.0 * t)
                a.value + (b.value - a.value) * s
            }
            Interpolation.CATMULL_ROM -> {
                val p0 = points[max(0, index - 1)].value
                val p1 = a.value
                val p2 = b.value
                val p3 = points[min(points.lastIndex, index + 2)].value
                catmullRom(p0, p1, p2, p3, t)
            }
        }
    }

    private fun catmullRom(
        p0: Double,
        p1: Double,
        p2: Double,
        p3: Double,
        t: Double,
    ): Double {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5 * (
            2.0 * p1 +
                (-p0 + p2) * t +
                (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2 +
                (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3
        )
    }

    private fun segmentIndex(timeMs: Long): Int {
        var low = 0
        var high = points.size - 2
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (points[mid].timeMs <= timeMs) low = mid else high = mid - 1
        }
        return low
    }

    /** Summary statistics; empty series yields zeroes. */
    fun stats(): SeriesStats {
        if (points.isEmpty()) return SeriesStats(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, null)
        val values = points.map { it.value }
        val mean = values.average()
        val sorted = values.sorted()
        val median =
            if (sorted.size % 2 == 1) {
                sorted[sorted.size / 2]
            } else {
                (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
            }
        val variance = values.sumOf { (it - mean) * (it - mean) } / values.size
        val first = values.first()
        val last = values.last()
        return SeriesStats(
            count = values.size,
            min = sorted.first(),
            max = sorted.last(),
            mean = mean,
            median = median,
            stdDev = sqrt(variance),
            firstValue = first,
            lastValue = last,
            totalChange = last - first,
            percentChange = if (first != 0.0) (last - first) / abs(first) * 100.0 else null,
        )
    }

    /** New series with values mapped into [outMin, outMax] by data min/max. */
    fun normalized(
        outMin: Double = 0.0,
        outMax: Double = 1.0,
    ): DataSeries {
        if (points.isEmpty()) return this
        val stats = stats()
        val span = stats.max - stats.min
        return DataSeries(
            points.map { point ->
                val fraction = if (span == 0.0) 0.5 else (point.value - stats.min) / span
                DataPoint(point.timeMs, outMin + fraction * (outMax - outMin))
            },
            name,
        )
    }

    /** New series with values z-scored (mean 0, stdDev 1). */
    fun zScored(): DataSeries {
        val stats = stats()
        if (stats.stdDev == 0.0) return DataSeries(points.map { DataPoint(it.timeMs, 0.0) }, name)
        return DataSeries(points.map { DataPoint(it.timeMs, (it.value - stats.mean) / stats.stdDev) }, name)
    }

    /** Moving average over a centred time window. */
    fun movingAverage(windowMs: Long): DataSeries {
        require(windowMs >= 0L) { "window must be >= 0" }
        return DataSeries(
            points.map { point ->
                val inWindow = points.filter { abs(it.timeMs - point.timeMs) <= windowMs / 2 }
                DataPoint(point.timeMs, inWindow.map { it.value }.average())
            },
            name,
        )
    }

    /** Derivative series: value change per second between samples. */
    fun derivative(): DataSeries {
        if (points.size < 2) return DataSeries(emptyList(), name)
        return DataSeries(
            points.zipWithNext().map { (a, b) ->
                val dtSec = (b.timeMs - a.timeMs) / 1000.0
                DataPoint(b.timeMs, if (dtSec == 0.0) 0.0 else (b.value - a.value) / dtSec)
            },
            name,
        )
    }

    /** Cumulative sum series (running total). */
    fun cumulative(): DataSeries {
        var sum = 0.0
        return DataSeries(
            points.map { point ->
                sum += point.value
                DataPoint(point.timeMs, sum)
            },
            name,
        )
    }

    /** Resamples onto a regular grid. */
    fun resample(
        stepMs: Long,
        interpolation: Interpolation = Interpolation.LINEAR,
    ): DataSeries {
        require(stepMs > 0L) { "step must be positive" }
        if (points.isEmpty()) return this
        val start = points.first().timeMs
        val end = points.last().timeMs
        val out = mutableListOf<DataPoint>()
        var time = start
        while (time <= end) {
            out += DataPoint(time, sample(time, interpolation))
            time += stepMs
        }
        if (out.last().timeMs != end) out += DataPoint(end, sample(end, interpolation))
        return DataSeries(out, name)
    }

    /**
     * Downsamples to at most [maxPoints] preserving visual extrema
     * (min/max per bucket, in time order). For chart rendering of long
     * series without losing spikes.
     */
    fun downsampleExtrema(maxPoints: Int): DataSeries {
        require(maxPoints >= 2) { "maxPoints must be >= 2" }
        if (points.size <= maxPoints) return this
        val buckets = max(1, maxPoints / 2)
        val bucketSize = points.size.toDouble() / buckets
        val out = mutableListOf<DataPoint>()
        for (bucket in 0 until buckets) {
            val from = (bucket * bucketSize).toInt()
            val to = min(points.size, ((bucket + 1) * bucketSize).toInt())
            if (from >= to) continue
            val slice = points.subList(from, to)
            val minPoint = slice.minByOrNull { it.value }!!
            val maxPoint = slice.maxByOrNull { it.value }!!
            val ordered = listOf(minPoint, maxPoint).distinct().sortedBy { it.timeMs }
            out += ordered
        }
        return DataSeries(out, name)
    }

    /** Points where the series crosses [threshold] upward/downward. */
    fun crossings(threshold: Double): List<DataPoint> {
        val out = mutableListOf<DataPoint>()
        for ((a, b) in points.zipWithNext()) {
            val aSide = a.value - threshold
            val bSide = b.value - threshold
            if (aSide == 0.0) continue
            if ((aSide < 0 && bSide >= 0) || (aSide > 0 && bSide <= 0)) {
                val t = abs(aSide) / (abs(aSide) + abs(bSide))
                out +=
                    DataPoint(
                        a.timeMs + ((b.timeMs - a.timeMs) * t).toLong(),
                        threshold,
                    )
            }
        }
        return out
    }

    /** Local maxima/minima above a prominence threshold. */
    fun extrema(minProminence: Double = 0.0): List<DataPoint> {
        if (points.size < 3) return emptyList()
        val out = mutableListOf<DataPoint>()
        for (i in 1 until points.lastIndex) {
            val prev = points[i - 1].value
            val current = points[i].value
            val next = points[i + 1].value
            val isPeak = current > prev && current > next
            val isValley = current < prev && current < next
            if ((isPeak || isValley) &&
                min(abs(current - prev), abs(current - next)) >= minProminence
            ) {
                out += points[i]
            }
        }
        return out
    }

    companion object {
        /** Builds from equally spaced values. */
        fun fromValues(
            values: List<Double>,
            startMs: Long = 0L,
            stepMs: Long = 1000L,
            name: String = "",
        ): DataSeries = DataSeries(values.mapIndexed { index, value -> DataPoint(startMs + index * stepMs, value) }, name)

        /**
         * Parses simple CSV: one "timeMs,value" (or just "value") per line.
         * Header lines and blanks are skipped; bad lines are reported by
         * throwing with the line number, never silently dropped.
         */
        fun parseCsv(
            text: String,
            name: String = "",
            stepMs: Long = 1000L,
        ): DataSeries {
            val points = mutableListOf<DataPoint>()
            var autoTime = 0L
            for ((index, rawLine) in text.lines().withIndex()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                val parts = line.split(",").map { it.trim() }
                val numeric = parts.map { it.toDoubleOrNull() }
                when {
                    parts.size == 2 && numeric.all { it != null } ->
                        points += DataPoint(numeric[0]!!.toLong(), numeric[1]!!)
                    parts.size == 1 && numeric[0] != null -> {
                        points += DataPoint(autoTime, numeric[0]!!)
                        autoTime += stepMs
                    }
                    index == 0 && numeric.any { it == null } -> continue // header
                    else -> throw IllegalArgumentException("bad CSV line ${index + 1}: $rawLine")
                }
            }
            return DataSeries(points, name)
        }
    }
}
