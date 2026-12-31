package com.rotalex.videostudio.core.engine.publish.metrics

import com.rotalex.videostudio.core.engine.publish.core.EpochWindow
import com.rotalex.videostudio.core.engine.publish.core.safeRatio
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Metrics ingestion and statistics. Platform numbers arrive as snapshots
 * (cumulative counters read at an instant), not as clean event streams, so
 * the model here is snapshot-first: deduplicate by identity, derive deltas
 * between consecutive snapshots, and aggregate with the rule each metric
 * declares (counters sum, gauges take the max, rates average weighted).
 */

enum class MetricUnit {
    COUNT,
    SECONDS,
    HOURS,
    RATIO,
    MICROS,
}

enum class Aggregation {
    SUM,
    MAX,
    MEAN,
    LAST,
}

data class MetricDefinition(
    val id: String,
    val unit: MetricUnit,
    val aggregation: Aggregation,
    val higherIsBetter: Boolean,
    val description: String,
)

object MetricCatalog {
    val all: List<MetricDefinition> =
        listOf(
            MetricDefinition(
                id = "views",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "total plays counted by the platform",
            ),
            MetricDefinition(
                id = "unique_viewers",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.MAX,
                higherIsBetter = true,
                description = "distinct accounts that watched",
            ),
            MetricDefinition(
                id = "watch_time_seconds",
                unit = MetricUnit.SECONDS,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "aggregate watch time",
            ),
            MetricDefinition(
                id = "average_view_duration_seconds",
                unit = MetricUnit.SECONDS,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "mean seconds watched per view",
            ),
            MetricDefinition(
                id = "completion_rate",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "share of views reaching the end",
            ),
            MetricDefinition(
                id = "retention_3s",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "share still watching at 3 seconds",
            ),
            MetricDefinition(
                id = "retention_50pct",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "share still watching at the midpoint",
            ),
            MetricDefinition(
                id = "likes",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "likes",
            ),
            MetricDefinition(
                id = "comments",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "comments",
            ),
            MetricDefinition(
                id = "shares",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "shares and sends",
            ),
            MetricDefinition(
                id = "saves",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "saves/bookmarks",
            ),
            MetricDefinition(
                id = "follows",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "new follows attributed to the post",
            ),
            MetricDefinition(
                id = "unfollows",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = false,
                description = "unfollows attributed to the post",
            ),
            MetricDefinition(
                id = "profile_visits",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "profile visits from the post",
            ),
            MetricDefinition(
                id = "link_clicks",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "outbound link clicks",
            ),
            MetricDefinition(
                id = "impressions",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "times the post was shown",
            ),
            MetricDefinition(
                id = "reach",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.MAX,
                higherIsBetter = true,
                description = "distinct accounts reached",
            ),
            MetricDefinition(
                id = "engagement_rate",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "interactions divided by views",
            ),
            MetricDefinition(
                id = "share_rate",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "shares divided by views",
            ),
            MetricDefinition(
                id = "save_rate",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "saves divided by views",
            ),
            MetricDefinition(
                id = "comment_rate",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "comments divided by views",
            ),
            MetricDefinition(
                id = "follow_conversion",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "follows divided by profile visits",
            ),
            MetricDefinition(
                id = "non_follower_view_share",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "share of views from non-followers",
            ),
            MetricDefinition(
                id = "rewatch_rate",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "share of views that looped",
            ),
            MetricDefinition(
                id = "skip_rate",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = false,
                description = "share swiping away in the first seconds",
            ),
            MetricDefinition(
                id = "negative_feedback",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = false,
                description = "hide/not-interested signals",
            ),
            MetricDefinition(
                id = "reports",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = false,
                description = "policy reports against the post",
            ),
            MetricDefinition(
                id = "revenue_micros",
                unit = MetricUnit.MICROS,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "attributed revenue in micro-units",
            ),
            MetricDefinition(
                id = "rpm_micros",
                unit = MetricUnit.MICROS,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "revenue per thousand views in micro-units",
            ),
            MetricDefinition(
                id = "ctr",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "click-through rate where applicable",
            ),
            MetricDefinition(
                id = "thumbnail_ctr",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "thumbnail click-through rate",
            ),
            MetricDefinition(
                id = "audience_retention_auc",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "area under the retention curve",
            ),
            MetricDefinition(
                id = "peak_concurrent_viewers",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.MAX,
                higherIsBetter = true,
                description = "peak concurrent viewers for live",
            ),
            MetricDefinition(
                id = "story_replies",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "story replies",
            ),
            MetricDefinition(
                id = "story_exits",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = false,
                description = "story exits before completion",
            ),
            MetricDefinition(
                id = "search_impressions",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "impressions from search surfaces",
            ),
            MetricDefinition(
                id = "hashtag_page_views",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "views from hashtag/topic pages",
            ),
            MetricDefinition(
                id = "for_you_views",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "views from the recommendation feed",
            ),
            MetricDefinition(
                id = "following_feed_views",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "views from the following feed",
            ),
            MetricDefinition(
                id = "external_views",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "views from embeds and external shares",
            ),
            MetricDefinition(
                id = "avg_watch_percentage",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = true,
                description = "mean percentage of the video watched",
            ),
            MetricDefinition(
                id = "subscribers_gained",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "subscribers gained",
            ),
            MetricDefinition(
                id = "subscribers_lost",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = false,
                description = "subscribers lost",
            ),
            MetricDefinition(
                id = "watch_time_hours",
                unit = MetricUnit.HOURS,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "aggregate watch time in hours",
            ),
            MetricDefinition(
                id = "engaged_views",
                unit = MetricUnit.COUNT,
                aggregation = Aggregation.SUM,
                higherIsBetter = true,
                description = "views passing the engaged-view threshold",
            ),
            MetricDefinition(
                id = "swipe_away_rate",
                unit = MetricUnit.RATIO,
                aggregation = Aggregation.MEAN,
                higherIsBetter = false,
                description = "share swiping away before 3 seconds",
            ),
        )

    private val byId: Map<String, MetricDefinition> = all.associateBy { it.id }

    fun of(id: String): MetricDefinition? = byId[id]

    fun require(id: String): MetricDefinition = byId[id] ?: throw IllegalArgumentException("unknown metric: $id")

    fun ids(): Set<String> = byId.keys

    fun byUnit(unit: MetricUnit): List<MetricDefinition> = all.filter { it.unit == unit }
}

/** One cumulative counter reading for one post at one instant. */
data class MetricSnapshot(
    val platform: Platform,
    val remotePostId: String,
    val videoId: String,
    val accountId: String,
    val observedAtEpochSecond: Long,
    val values: Map<String, Double>,
) {
    /** Identity for deduplication: same post, same instant, same source read. */
    val dedupeKey: String get() = "${platform.id}|$remotePostId|$observedAtEpochSecond"

    fun value(metricId: String): Double? = values[metricId]
}

/**
 * In-memory snapshot store with the semantics the persistent store must keep:
 * idempotent ingestion (re-reading the same snapshot changes nothing),
 * monotonic counters repaired by clamping to the running maximum (platforms
 * occasionally report a lower cumulative count after spam purges), and
 * time-ordered reads per post.
 */
class MetricStore {
    private val snapshots = mutableMapOf<String, MetricSnapshot>()
    private val counterHighWater = mutableMapOf<String, Double>()

    /** Returns true when the snapshot was new information. */
    fun ingest(snapshot: MetricSnapshot): Boolean {
        val existing = snapshots[snapshot.dedupeKey]
        if (existing != null && existing.values == snapshot.values) return false
        val repaired = repairCounters(snapshot)
        snapshots[snapshot.dedupeKey] = repaired
        return true
    }

    fun ingestAll(batch: List<MetricSnapshot>): Int = batch.count { ingest(it) }

    private fun repairCounters(snapshot: MetricSnapshot): MetricSnapshot {
        val repaired =
            snapshot.values.mapValues { (metricId, value) ->
                val definition = MetricCatalog.of(metricId)
                if (definition?.aggregation == Aggregation.SUM && definition.unit == MetricUnit.COUNT) {
                    val key = "${snapshot.platform.id}|${snapshot.remotePostId}|$metricId"
                    val high = counterHighWater[key] ?: Double.NEGATIVE_INFINITY
                    val clamped = maxOf(value, high)
                    counterHighWater[key] = clamped
                    clamped
                } else {
                    value
                }
            }
        return snapshot.copy(values = repaired)
    }

    fun snapshotsFor(remotePostId: String): List<MetricSnapshot> =
        snapshots.values
            .filter { it.remotePostId == remotePostId }
            .sortedBy { it.observedAtEpochSecond }

    fun snapshotsForVideo(videoId: String): List<MetricSnapshot> =
        snapshots.values
            .filter { it.videoId == videoId }
            .sortedBy { it.observedAtEpochSecond }

    fun latestFor(remotePostId: String): MetricSnapshot? = snapshotsFor(remotePostId).lastOrNull()

    fun inWindow(window: EpochWindow): List<MetricSnapshot> =
        snapshots.values
            .filter { window.contains(it.observedAtEpochSecond) }
            .sortedBy { it.observedAtEpochSecond }

    val size: Int get() = snapshots.size

    /**
     * Growth of one metric for one post between two instants, from the
     * snapshots bracketing them. Null when either side has no reading.
     */
    fun growth(
        remotePostId: String,
        metricId: String,
        fromEpoch: Long,
        toEpoch: Long,
    ): Double? {
        val series = snapshotsFor(remotePostId)
        val start =
            series
                .lastOrNull { it.observedAtEpochSecond <= fromEpoch }
                ?.value(metricId) ?: series.firstOrNull()?.value(metricId) ?: return null
        val end =
            series
                .lastOrNull { it.observedAtEpochSecond <= toEpoch }
                ?.value(metricId) ?: return null
        return end - start
    }
}

/** A point in a derived time series. */
data class SeriesPoint(
    val epochSecond: Long,
    val value: Double,
)

object SeriesMath {
    /** Per-interval deltas of a cumulative series; first point deltas from 0. */
    fun deltas(points: List<SeriesPoint>): List<SeriesPoint> {
        val sorted = points.sortedBy { it.epochSecond }
        return sorted.mapIndexed { index, point ->
            val previous = if (index == 0) 0.0 else sorted[index - 1].value
            SeriesPoint(point.epochSecond, point.value - previous)
        }
    }

    /** Buckets points into fixed windows, summing values inside each bucket. */
    fun bucketSum(
        points: List<SeriesPoint>,
        window: EpochWindow,
        bucketSeconds: Long,
    ): List<SeriesPoint> =
        window.buckets(bucketSeconds).map { bucket ->
            SeriesPoint(
                bucket.startEpochSecond,
                points.filter { bucket.contains(it.epochSecond) }.sumOf { it.value },
            )
        }

    fun movingAverage(
        points: List<SeriesPoint>,
        windowSize: Int,
    ): List<SeriesPoint> {
        require(windowSize >= 1) { "windowSize must be positive" }
        val sorted = points.sortedBy { it.epochSecond }
        return sorted.mapIndexed { index, point ->
            val from = maxOf(0, index - windowSize + 1)
            val slice = sorted.subList(from, index + 1)
            SeriesPoint(point.epochSecond, slice.sumOf { it.value } / slice.size)
        }
    }

    /** Exponentially weighted moving average; alpha in (0, 1]. */
    fun ewma(
        points: List<SeriesPoint>,
        alpha: Double,
    ): List<SeriesPoint> {
        require(alpha in 0.0..1.0 && alpha > 0.0) { "alpha out of range: $alpha" }
        val sorted = points.sortedBy { it.epochSecond }
        val result = mutableListOf<SeriesPoint>()
        var current: Double? = null
        for (point in sorted) {
            current = if (current == null) point.value else alpha * point.value + (1 - alpha) * current
            result += SeriesPoint(point.epochSecond, current)
        }
        return result
    }

    /** Linear interpolation of missing buckets (zero-filled input expected). */
    fun interpolateZeros(points: List<SeriesPoint>): List<SeriesPoint> {
        val sorted = points.sortedBy { it.epochSecond }
        if (sorted.size < 3) return sorted
        val result = sorted.toMutableList()
        var index = 0
        while (index < result.size) {
            if (result[index].value == 0.0) {
                var end = index
                while (end < result.size && result[end].value == 0.0) end++
                val before = if (index > 0) result[index - 1] else null
                val after = if (end < result.size) result[end] else null
                if (before != null && after != null) {
                    val span = (end - index + 1).toDouble()
                    for (i in index until end) {
                        val fraction = (i - index + 1) / span
                        result[i] =
                            result[i].copy(
                                value = before.value + (after.value - before.value) * fraction,
                            )
                    }
                }
                index = end
            } else {
                index++
            }
        }
        return result
    }
}

/** Descriptive statistics with explicit empty-input semantics (all zero). */
object Stats {
    fun mean(values: List<Double>): Double = if (values.isEmpty()) 0.0 else values.sum() / values.size

    fun median(values: List<Double>): Double = percentile(values, 50.0)

    /** Linear-interpolation percentile, p in [0, 100]. */
    fun percentile(
        values: List<Double>,
        p: Double,
    ): Double {
        require(p in 0.0..100.0) { "percentile out of range: $p" }
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        if (sorted.size == 1) return sorted[0]
        val rank = p / 100.0 * (sorted.size - 1)
        val low = rank.toInt()
        val high = minOf(low + 1, sorted.lastIndex)
        val fraction = rank - low
        return sorted[low] + (sorted[high] - sorted[low]) * fraction
    }

    fun variance(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val average = mean(values)
        return values.sumOf { (it - average) * (it - average) } / (values.size - 1)
    }

    fun stdDev(values: List<Double>): Double = sqrt(variance(values))

    /** Median absolute deviation: robust spread for anomaly detection. */
    fun mad(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val center = median(values)
        return median(values.map { abs(it - center) })
    }

    fun min(values: List<Double>): Double = values.minOrNull() ?: 0.0

    fun max(values: List<Double>): Double = values.maxOrNull() ?: 0.0

    fun sum(values: List<Double>): Double = values.sum()

    /** Coefficient of variation; 0 when the mean is 0. */
    fun coefficientOfVariation(values: List<Double>): Double = safeRatio(stdDev(values), abs(mean(values)))

    /** Pearson correlation; 0 when either side has no variance. */
    fun correlation(
        xs: List<Double>,
        ys: List<Double>,
    ): Double {
        require(xs.size == ys.size) { "series must have equal length" }
        if (xs.size < 2) return 0.0
        val meanX = mean(xs)
        val meanY = mean(ys)
        var numerator = 0.0
        var denomX = 0.0
        var denomY = 0.0
        for (i in xs.indices) {
            val dx = xs[i] - meanX
            val dy = ys[i] - meanY
            numerator += dx * dy
            denomX += dx * dx
            denomY += dy * dy
        }
        val denominator = sqrt(denomX * denomY)
        return if (denominator == 0.0) 0.0 else numerator / denominator
    }

    /** Least-squares slope of y over x (trend per unit x). */
    fun linearSlope(
        xs: List<Double>,
        ys: List<Double>,
    ): Double {
        require(xs.size == ys.size) { "series must have equal length" }
        if (xs.size < 2) return 0.0
        val meanX = mean(xs)
        val meanY = mean(ys)
        var numerator = 0.0
        var denominator = 0.0
        for (i in xs.indices) {
            numerator += (xs[i] - meanX) * (ys[i] - meanY)
            denominator += (xs[i] - meanX) * (xs[i] - meanX)
        }
        return if (denominator == 0.0) 0.0 else numerator / denominator
    }

    /** Z-scores against the series' own mean/std; zeros when std is 0. */
    fun zScores(values: List<Double>): List<Double> {
        val average = mean(values)
        val deviation = stdDev(values)
        if (deviation == 0.0) return values.map { 0.0 }
        return values.map { (it - average) / deviation }
    }

    /** Normal CDF via the error-function approximation (Abramowitz-Stegun). */
    fun normalCdf(z: Double): Double {
        if (z == 0.0) return 0.5
        val sign = if (z < 0) -1.0 else 1.0
        val x = abs(z) / sqrt(2.0)
        val t = 1.0 / (1.0 + 0.3275911 * x)
        val y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x)
        return 0.5 * (1.0 + sign * y)
    }

    /**
     * Two-proportion z-test for conversion-style metrics (e.g. follow rate
     * before/after a change). Returns the two-sided p-value.
     */
    fun twoProportionPValue(
        successesA: Long,
        trialsA: Long,
        successesB: Long,
        trialsB: Long,
    ): Double {
        require(trialsA > 0 && trialsB > 0) { "trials must be positive" }
        val pA = successesA.toDouble() / trialsA
        val pB = successesB.toDouble() / trialsB
        val pooled = (successesA + successesB).toDouble() / (trialsA + trialsB)
        val standardError = sqrt(pooled * (1 - pooled) * (1.0 / trialsA + 1.0 / trialsB))
        if (standardError == 0.0) return 1.0
        val z = (pA - pB) / standardError
        return (2.0 * (1.0 - normalCdf(abs(z)))).coerceIn(0.0, 1.0)
    }

    /**
     * Welch's t-test p-value (normal approximation) for mean-style metrics
     * such as average view duration across two cohorts of posts.
     */
    fun welchPValue(
        groupA: List<Double>,
        groupB: List<Double>,
    ): Double {
        require(groupA.size >= 2 && groupB.size >= 2) { "groups need at least 2 values" }
        val meanA = mean(groupA)
        val meanB = mean(groupB)
        val varA = variance(groupA) / groupA.size
        val varB = variance(groupB) / groupB.size
        val denominator = sqrt(varA + varB)
        if (denominator == 0.0) return 1.0
        val t = (meanA - meanB) / denominator
        return 2.0 * (1.0 - normalCdf(abs(t)))
    }

    /** Wilson score interval for a proportion; honest at small samples. */
    fun wilsonInterval(
        successes: Long,
        trials: Long,
        z: Double = 1.96,
    ): Pair<Double, Double> {
        require(trials > 0) { "trials must be positive" }
        val p = successes.toDouble() / trials
        val denominator = 1 + z * z / trials
        val center = (p + z * z / (2 * trials)) / denominator
        val margin = z * sqrt(p * (1 - p) / trials + z * z / (4.0 * trials * trials)) / denominator
        return maxOf(0.0, center - margin) to minOf(1.0, center + margin)
    }

    /** Log transform helper for heavy-tailed view counts. */
    fun log1p(values: List<Double>): List<Double> = values.map { ln(1.0 + maxOf(it, 0.0)) }
}

/** Aggregated view of one post/video/account over a window. */
data class MetricAggregate(
    val key: String,
    val values: Map<String, Double>,
    val snapshotCount: Int,
) {
    fun value(metricId: String): Double = values[metricId] ?: 0.0

    val views: Double get() = value("views")
    val interactions: Double
        get() = value("likes") + value("comments") + value("shares") + value("saves")

    val engagementRate: Double get() = safeRatio(interactions, views)
}

object MetricAggregator {
    /**
     * Aggregates the latest snapshot per post (counters are cumulative, so
     * summing snapshots would double count; summing posts is correct).
     */
    fun aggregateLatestPerPost(
        snapshots: List<MetricSnapshot>,
        key: String,
    ): MetricAggregate {
        val latestPerPost =
            snapshots
                .groupBy { it.remotePostId }
                .values
                .mapNotNull { series -> series.maxByOrNull { it.observedAtEpochSecond } }
        return aggregatePosts(latestPerPost, key)
    }

    fun aggregatePosts(
        posts: List<MetricSnapshot>,
        key: String,
    ): MetricAggregate {
        val metricIds = posts.flatMap { it.values.keys }.distinct()
        val values =
            metricIds.associateWith { metricId ->
                val present = posts.mapNotNull { it.value(metricId) }
                when (MetricCatalog.of(metricId)?.aggregation) {
                    Aggregation.SUM, null -> present.sum()
                    Aggregation.MAX -> present.maxOrNull() ?: 0.0
                    Aggregation.MEAN -> Stats.mean(present)
                    Aggregation.LAST -> present.lastOrNull() ?: 0.0
                }
            }
        return MetricAggregate(key, values, posts.size)
    }

    /** Combines per-post aggregates into one, honouring each metric's rule. */
    fun combineAggregates(
        posts: List<MetricAggregate>,
        key: String,
    ): MetricAggregate {
        val metricIds = posts.flatMap { it.values.keys }.distinct()
        val values =
            metricIds.associateWith { metricId ->
                val present = posts.map { it.value(metricId) }
                when (MetricCatalog.of(metricId)?.aggregation) {
                    Aggregation.SUM, null -> present.sum()
                    Aggregation.MAX -> present.maxOrNull() ?: 0.0
                    Aggregation.MEAN -> Stats.mean(present)
                    Aggregation.LAST -> present.lastOrNull() ?: 0.0
                }
            }
        return MetricAggregate(key, values, posts.sumOf { it.snapshotCount })
    }

    fun byPlatform(snapshots: List<MetricSnapshot>): Map<Platform, MetricAggregate> =
        snapshots
            .groupBy { it.platform }
            .mapValues { (platform, group) -> aggregateLatestPerPost(group, platform.id) }

    fun byVideo(snapshots: List<MetricSnapshot>): Map<String, MetricAggregate> =
        snapshots
            .groupBy { it.videoId }
            .mapValues { (videoId, group) -> aggregateLatestPerPost(group, videoId) }

    /** Period-over-period comparison with significance for the headline rates. */
    fun compare(
        before: MetricAggregate,
        after: MetricAggregate,
    ): PeriodComparison {
        val metricIds = (before.values.keys + after.values.keys).distinct().sorted()
        val deltas =
            metricIds.map { metricId ->
                val definition = MetricCatalog.of(metricId)
                val beforeValue = before.value(metricId)
                val afterValue = after.value(metricId)
                MetricDelta(
                    metricId = metricId,
                    before = beforeValue,
                    after = afterValue,
                    absoluteChange = afterValue - beforeValue,
                    relativeChange =
                        if (beforeValue == 0.0) {
                            0.0
                        } else {
                            (afterValue - beforeValue) / abs(beforeValue)
                        },
                    improved =
                        when {
                            definition == null -> afterValue > beforeValue
                            definition.higherIsBetter -> afterValue > beforeValue
                            else -> afterValue < beforeValue
                        },
                )
            }
        return PeriodComparison(before.key, after.key, deltas)
    }
}

data class MetricDelta(
    val metricId: String,
    val before: Double,
    val after: Double,
    val absoluteChange: Double,
    val relativeChange: Double,
    val improved: Boolean,
)

data class PeriodComparison(
    val beforeKey: String,
    val afterKey: String,
    val deltas: List<MetricDelta>,
) {
    fun delta(metricId: String): MetricDelta? = deltas.firstOrNull { it.metricId == metricId }

    val improvedCount: Int get() = deltas.count { it.improved }
    val worsenedCount: Int get() = deltas.count { !it.improved && it.absoluteChange != 0.0 }
}
