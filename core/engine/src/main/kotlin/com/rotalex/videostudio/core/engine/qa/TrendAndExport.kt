package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Trend analysis over QA/perf history and a backpressure-aware exporter
 * (numbers 97/98): slow regressions that no single run catches (frame time
 * creeping 0.5% per week), changepoints after a merge, and the batching
 * queue that ships logs/metrics off-box when the user opts in.
 */
public object TrendAnalysis {
    public data class LinearTrend(
        val slopePerUnit: Double,
        val intercept: Double,
        val rSquared: Double,
        val points: Int,
    ) {
        public fun predict(x: Double): Double = intercept + slopePerUnit * x
    }

    /** Ordinary least squares over (x, y) points. */
    public fun linearRegression(points: List<Pair<Double, Double>>): LinearTrend {
        require(points.size >= 2) { "need at least 2 points" }
        val n = points.size.toDouble()
        val meanX = points.sumOf { it.first } / n
        val meanY = points.sumOf { it.second } / n
        var sxy = 0.0
        var sxx = 0.0
        var syy = 0.0
        for ((x, y) in points) {
            sxy += (x - meanX) * (y - meanY)
            sxx += (x - meanX) * (x - meanX)
            syy += (y - meanY) * (y - meanY)
        }
        val slope = if (sxx == 0.0) 0.0 else sxy / sxx
        val intercept = meanY - slope * meanX
        val rSquared =
            if (sxx == 0.0 || syy == 0.0) {
                0.0
            } else {
                (sxy * sxy) / (sxx * syy)
            }
        return LinearTrend(slope, intercept, rSquared.coerceIn(0.0, 1.0), points.size)
    }

    /**
     * Theil-Sen robust slope: median of pairwise slopes. Immune to the
     * single slow CI run that wrecks least squares. O(n^2) pairs, capped.
     */
    public fun theilSenSlope(points: List<Pair<Double, Double>>): Double {
        require(points.size >= 2) { "need at least 2 points" }
        val slopes = mutableListOf<Double>()
        for (i in points.indices) {
            for (j in i + 1 until points.size) {
                val dx = points[j].first - points[i].first
                if (dx != 0.0) slopes += (points[j].second - points[i].second) / dx
                if (slopes.size > 200_000) break
            }
            if (slopes.size > 200_000) break
        }
        if (slopes.isEmpty()) return 0.0
        return QaMath.median(slopes.toDoubleArray())
    }

    /**
     * Creep check: is this metric trending the wrong way fast enough to
     * matter? [xUnitMs] converts slope to "per week" style reporting.
     */
    public fun creepCheck(
        id: String,
        title: String,
        history: List<TimePoint>,
        maxRelativeGrowthPerWeek: Double = 0.02,
        lowerIsBetter: Boolean = true,
    ): CheckResult {
        if (history.size < 5) {
            return CheckResult.skipped(id, title, "only ${history.size} history points")
        }
        val weekMs = 7.0 * 24 * 3600 * 1000
        val origin = history.first().timestampEpochMs
        val points =
            history.map {
                (it.timestampEpochMs - origin) / weekMs to it.value
            }
        val slopePerWeek = theilSenSlope(points)
        val baseline = QaMath.median(history.take(5).map { it.value }.toDoubleArray())
        val relativePerWeek = if (baseline == 0.0) 0.0 else slopePerWeek / abs(baseline)
        val worsening = if (lowerIsBetter) relativePerWeek else -relativePerWeek
        val measurement =
            Measurement(
                "relativeGrowthPerWeek",
                relativePerWeek,
                "",
                "<= $maxRelativeGrowthPerWeek",
                worsening <= maxRelativeGrowthPerWeek,
            )
        return if (worsening <= maxRelativeGrowthPerWeek) {
            CheckResult.pass(id, title, listOf(measurement))
        } else {
            CheckResult.fail(
                id,
                title,
                "metric creeping ${QaMath.formatFixed(worsening * 100, 1)}%/week " +
                    "(budget ${QaMath.formatFixed(maxRelativeGrowthPerWeek * 100, 1)}%/week)",
                Severity.MEDIUM,
                listOf(measurement),
            )
        }
    }

    /**
     * Single changepoint detection (binary segmentation, mean shift):
     * returns the index where the mean shifts most, with the shift size in
     * pooled standard deviations. Null when no shift is convincing.
     */
    public data class Changepoint(
        val index: Int,
        val meanBefore: Double,
        val meanAfter: Double,
        val effectStdDevs: Double,
    )

    public fun changepoint(
        values: DoubleArray,
        minSegment: Int = 5,
        minEffect: Double = 1.0,
    ): Changepoint? {
        require(minSegment >= 2) { "minSegment too small" }
        if (values.size < minSegment * 2) return null
        var best: Changepoint? = null
        var bestScore = 0.0
        for (split in minSegment..values.size - minSegment) {
            val before = values.copyOfRange(0, split)
            val after = values.copyOfRange(split, values.size)
            val meanBefore = QaMath.mean(before)
            val meanAfter = QaMath.mean(after)
            val pooledVariance =
                (
                    QaMath.variance(before) * before.size +
                        QaMath.variance(after) * after.size
                ) / values.size
            val pooledStd = sqrt(pooledVariance)
            if (pooledStd == 0.0) continue
            val effect = abs(meanAfter - meanBefore) / pooledStd
            // Weight by harmonic segment size so edge splits do not win by noise.
            val weight =
                sqrt(
                    split.toDouble() * (values.size - split) / values.size,
                )
            val score = effect * weight
            if (score > bestScore) {
                bestScore = score
                best = Changepoint(split, meanBefore, meanAfter, effect)
            }
        }
        return best?.takeIf { it.effectStdDevs >= minEffect }
    }

    /** Forecast when a metric crosses a ceiling at its current trend. */
    public fun weeksUntilCeiling(
        history: List<TimePoint>,
        ceiling: Double,
    ): Double? {
        if (history.size < 5) return null
        val weekMs = 7.0 * 24 * 3600 * 1000
        val origin = history.first().timestampEpochMs
        val points = history.map { (it.timestampEpochMs - origin) / weekMs to it.value }
        val trend = linearRegression(points)
        if (trend.slopePerUnit <= 0.0) return null
        val currentWeek = points.last().first
        val currentValue = trend.predict(currentWeek)
        if (currentValue >= ceiling) return 0.0
        return (ceiling - currentValue) / trend.slopePerUnit
    }
}

/** Perf baseline bookkeeping: named sample sets with provenance. */
public class BaselineStore {
    public data class Baseline(
        val name: String,
        val samples: DoubleArray,
        val recordedAtEpochMs: Long,
        val commitSha: String = "",
        val machineClass: String = "",
    ) {
        override fun equals(other: Any?): Boolean =
            other is Baseline &&
                name == other.name &&
                samples.contentEquals(other.samples) &&
                recordedAtEpochMs == other.recordedAtEpochMs

        override fun hashCode(): Int = 31 * name.hashCode() + samples.contentHashCode()
    }

    private val baselines = LinkedHashMap<String, Baseline>()

    public fun record(baseline: Baseline) {
        require(baseline.samples.size >= 3) { "baseline needs at least 3 samples" }
        baselines[baseline.name] = baseline
    }

    public fun get(name: String): Baseline? = baselines[name]

    public fun names(): List<String> = baselines.keys.sorted()

    /** Compares fresh samples against the stored baseline, if any. */
    public fun compare(
        name: String,
        candidateSamples: DoubleArray,
        unit: String = "ms",
        lowerIsBetter: Boolean = true,
    ): CheckResult {
        val baseline =
            baselines[name]
                ?: return CheckResult.skipped(
                    "baseline:$name",
                    "baseline $name",
                    "no baseline recorded yet",
                )
        return RegressionDetection.compareCheck(
            "baseline:$name",
            "baseline $name",
            baseline.samples,
            candidateSamples,
            unit,
            lowerIsBetter,
        )
    }

    /** Serialises baselines as text (one per line, samples comma-joined). */
    public fun serialize(): String =
        baselines.values.sortedBy { it.name }.joinToString("\n") { b ->
            listOf(
                b.name,
                b.recordedAtEpochMs.toString(),
                b.commitSha,
                b.machineClass,
                b.samples.joinToString(",") { QaMath.formatFixed(it, 4) },
            ).joinToString("|")
        }

    public companion object {
        public fun parse(text: String): BaselineStore {
            val store = BaselineStore()
            for (line in text.lines()) {
                if (line.isBlank()) continue
                val parts = line.split('|')
                require(parts.size == 5) { "bad baseline line: '$line'" }
                val samples =
                    parts[4]
                        .split(',')
                        .map { it.toDoubleOrNull() ?: throw IllegalArgumentException("bad sample '$it'") }
                        .toDoubleArray()
                store.record(
                    Baseline(
                        name = parts[0],
                        samples = samples,
                        recordedAtEpochMs =
                            parts[1].toLongOrNull()
                                ?: throw IllegalArgumentException("bad timestamp"),
                        commitSha = parts[2],
                        machineClass = parts[3],
                    ),
                )
            }
            return store
        }
    }
}

/**
 * Batching exporter with backpressure: bounded queue, size/time flush
 * triggers, deterministic retry backoff with seeded jitter, and drop
 * accounting. Transport is a caller function returning success/failure;
 * time is a parameter throughout.
 */
public class BatchExporter<T>(
    private val maxQueueSize: Int = 1000,
    private val maxBatchSize: Int = 100,
    private val flushIntervalMs: Long = 30_000L,
    private val maxRetries: Int = 5,
    private val seed: Long = 17L,
) {
    init {
        require(maxQueueSize > 0 && maxBatchSize > 0 && flushIntervalMs > 0) { "bad exporter config" }
    }

    private val queue = ArrayDeque<T>()
    private var lastFlushEpochMs: Long = Long.MIN_VALUE
    private var dropped = 0L
    private var exported = 0L
    private var failedBatches = 0L
    private var consecutiveFailures = 0
    private var nextRetryEpochMs: Long = 0L
    private val jitterRng = SplitMix64(seed)

    /** Returns false when the queue is full (item dropped and counted). */
    public fun offer(item: T): Boolean {
        if (queue.size >= maxQueueSize) {
            dropped++
            return false
        }
        queue.addLast(item)
        return true
    }

    public val queued: Int get() = queue.size

    public fun droppedCount(): Long = dropped

    public fun exportedCount(): Long = exported

    public fun failedBatchCount(): Long = failedBatches

    public fun shouldFlush(nowEpochMs: Long): Boolean {
        if (queue.isEmpty()) return false
        if (nowEpochMs < nextRetryEpochMs) return false
        if (queue.size >= maxBatchSize) return true
        if (lastFlushEpochMs == Long.MIN_VALUE) return true
        return nowEpochMs - lastFlushEpochMs >= flushIntervalMs
    }

    /**
     * Flushes one batch through [transport]. On failure the batch returns
     * to the head of the queue and the next attempt is delayed by
     * exponential backoff with deterministic jitter; after [maxRetries]
     * consecutive failures the batch is dropped (counted) to unblock the queue.
     */
    public fun flush(
        nowEpochMs: Long,
        transport: (List<T>) -> Boolean,
    ): Int {
        if (queue.isEmpty() || nowEpochMs < nextRetryEpochMs) return 0
        val batchSize = minOf(maxBatchSize, queue.size)
        val batch = List(batchSize) { queue.removeFirst() }
        val success =
            try {
                transport(batch)
            } catch (_: Throwable) {
                false
            }
        lastFlushEpochMs = nowEpochMs
        return if (success) {
            exported += batch.size
            consecutiveFailures = 0
            nextRetryEpochMs = 0L
            batch.size
        } else {
            failedBatches++
            consecutiveFailures++
            if (consecutiveFailures > maxRetries) {
                dropped += batch.size
                consecutiveFailures = 0
                nextRetryEpochMs = 0L
            } else {
                // Requeue at head, preserving order.
                for (item in batch.asReversed()) queue.addFirst(item)
                val backoffMs = minOf(300_000L, 1000L shl minOf(consecutiveFailures, 8))
                val jitterMs = (jitterRng.nextDouble() * 1000).toLong()
                nextRetryEpochMs = nowEpochMs + backoffMs + jitterMs
            }
            0
        }
    }

    /** Drains everything currently flushable; returns total exported. */
    public fun drain(
        nowEpochMs: Long,
        transport: (List<T>) -> Boolean,
    ): Int {
        var total = 0
        while (queue.isNotEmpty() && nowEpochMs >= nextRetryEpochMs) {
            val flushed = flush(nowEpochMs, transport)
            if (flushed == 0) break
            total += flushed
        }
        return total
    }

    public fun nextRetryAt(): Long = nextRetryEpochMs
}
