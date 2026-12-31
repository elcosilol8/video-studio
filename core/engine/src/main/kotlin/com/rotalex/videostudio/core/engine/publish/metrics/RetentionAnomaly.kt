package com.rotalex.videostudio.core.engine.publish.metrics

import com.rotalex.videostudio.core.engine.publish.core.clampDouble
import com.rotalex.videostudio.core.engine.publish.core.safeRatio
import kotlin.math.abs

/**
 * Retention curves, funnels, cohorts and anomaly detection: the analyses that
 * turn raw counters into editorial decisions. A retention curve is the share
 * of viewers still watching at each second; its shape (hook drop, mid sag,
 * end cliff) is what the decision loop acts on.
 */

/** Share of viewers still watching at [second] (0-based from the start). */
data class RetentionPoint(
    val second: Double,
    val share: Double,
)

data class RetentionCurve(
    val videoId: String,
    val durationSeconds: Double,
    val points: List<RetentionPoint>,
) {
    init {
        require(durationSeconds > 0) { "duration must be positive" }
        require(points.isNotEmpty()) { "a retention curve needs points" }
        require(points.all { it.share in 0.0..1.5 }) { "retention share out of range" }
    }

    private val sorted: List<RetentionPoint> get() = points.sortedBy { it.second }

    /** Interpolated share at an arbitrary second, clamped to the curve ends. */
    fun shareAt(second: Double): Double {
        val ordered = sorted
        if (second <= ordered.first().second) return ordered.first().share
        if (second >= ordered.last().second) return ordered.last().share
        for ((a, b) in ordered.zipWithNext()) {
            if (second in a.second..b.second) {
                val fraction = safeRatio(second - a.second, b.second - a.second)
                return a.share + (b.share - a.share) * fraction
            }
        }
        return ordered.last().share
    }

    fun shareAtFraction(fraction: Double): Double {
        require(fraction in 0.0..1.0) { "fraction out of range" }
        return shareAt(fraction * durationSeconds)
    }

    /** Area under the curve normalised by duration: mean share watching. */
    fun areaUnderCurve(): Double {
        val ordered = sorted
        var area = 0.0
        for ((a, b) in ordered.zipWithNext()) {
            area += (b.second - a.second) * (a.share + b.share) / 2.0
        }
        return area / durationSeconds
    }

    /** Expected watch seconds per view implied by the curve. */
    fun expectedWatchSeconds(): Double = areaUnderCurve() * durationSeconds

    val hookRetention: Double get() = shareAt(minOf(3.0, durationSeconds))
    val midpointRetention: Double get() = shareAtFraction(0.5)
    val completionShare: Double get() = shareAt(durationSeconds)

    /**
     * Steepest drop segment: where viewers leave fastest, as
     * (startSecond, endSecond, shareLost). The editorial fix targets here.
     */
    fun steepestDrop(): Triple<Double, Double, Double> {
        val ordered = sorted
        var best = Triple(0.0, 0.0, 0.0)
        for ((a, b) in ordered.zipWithNext()) {
            val lost = a.share - b.share
            val rate = safeRatio(lost, b.second - a.second)
            val bestRate = safeRatio(best.third, best.second - best.first)
            if (rate > bestRate) best = Triple(a.second, b.second, lost)
        }
        return best
    }

    /** Seconds where the curve crosses [share] going down, if it does. */
    fun crossingSecond(share: Double): Double? {
        val ordered = sorted
        for ((a, b) in ordered.zipWithNext()) {
            if (a.share >= share && b.share < share) {
                val fraction = safeRatio(a.share - share, a.share - b.share)
                return a.second + (b.second - a.second) * fraction
            }
        }
        return null
    }

    /** Resamples to [buckets] evenly spaced shares for comparison/charting. */
    fun resample(buckets: Int): List<Double> {
        require(buckets >= 2) { "buckets must be at least 2" }
        return (0 until buckets).map { index ->
            shareAt(durationSeconds * index / (buckets - 1))
        }
    }

    companion object {
        /** Builds a curve from per-second viewer counts. */
        fun fromViewerCounts(
            videoId: String,
            durationSeconds: Double,
            viewersPerSecond: List<Long>,
        ): RetentionCurve {
            require(viewersPerSecond.isNotEmpty()) { "viewer counts must not be empty" }
            val start = maxOf(viewersPerSecond.first(), 1L).toDouble()
            val points =
                viewersPerSecond.mapIndexed { index, viewers ->
                    RetentionPoint(
                        second = durationSeconds * index / maxOf(viewersPerSecond.size - 1, 1),
                        share = clampDouble(viewers / start, 0.0, 1.5),
                    )
                }
            return RetentionCurve(videoId, durationSeconds, points)
        }
    }
}

enum class RetentionDiagnosis {
    STRONG_HOOK_STRONG_BODY,
    WEAK_HOOK,
    MID_SAG,
    END_CLIFF,
    STEADY_DECLINE,
    LOOPING,
}

object RetentionAnalyzer {
    /**
     * Classifies a curve's shape. Thresholds are editorial heuristics for
     * short vertical video, declared here so the decision loop and reports
     * share one definition.
     */
    fun diagnose(curve: RetentionCurve): RetentionDiagnosis {
        val hook = curve.hookRetention
        val mid = curve.midpointRetention
        val end = curve.completionShare
        return when {
            end > 0.85 && curve.areaUnderCurve() > 0.8 -> RetentionDiagnosis.LOOPING
            hook < 0.55 -> RetentionDiagnosis.WEAK_HOOK
            hook >= 0.75 && mid >= 0.55 && end >= 0.4 ->
                RetentionDiagnosis.STRONG_HOOK_STRONG_BODY
            end < 0.25 && mid >= 0.5 -> RetentionDiagnosis.END_CLIFF
            mid < hook - 0.35 -> RetentionDiagnosis.MID_SAG
            else -> RetentionDiagnosis.STEADY_DECLINE
        }
    }

    fun advice(diagnosis: RetentionDiagnosis): String =
        when (diagnosis) {
            RetentionDiagnosis.WEAK_HOOK ->
                "viewers leave in the first 3s: open on the payoff, cut the intro"
            RetentionDiagnosis.MID_SAG ->
                "the middle sags: add a visual change or open loop at the drop point"
            RetentionDiagnosis.END_CLIFF ->
                "viewers leave before the end: move the payoff earlier or shorten"
            RetentionDiagnosis.STRONG_HOOK_STRONG_BODY ->
                "hook and body hold: replicate this structure"
            RetentionDiagnosis.LOOPING ->
                "viewers loop the video: the ending feeds the beginning, keep it"
            RetentionDiagnosis.STEADY_DECLINE ->
                "steady decline: tighten pacing throughout"
        }

    /** Mean curve across videos, resampled to a common bucket count. */
    fun averageCurve(
        curves: List<RetentionCurve>,
        buckets: Int = 20,
    ): List<Double> {
        if (curves.isEmpty()) return List(buckets) { 0.0 }
        val resampled = curves.map { it.resample(buckets) }
        return (0 until buckets).map { index ->
            resampled.sumOf { it[index] } / resampled.size
        }
    }

    /** Curve similarity: mean absolute difference of resampled shares. */
    fun distance(
        a: RetentionCurve,
        b: RetentionCurve,
        buckets: Int = 20,
    ): Double {
        val left = a.resample(buckets)
        val right = b.resample(buckets)
        return left.zip(right).sumOf { (x, y) -> abs(x - y) } / buckets
    }
}

/** One funnel step: viewers -> engaged -> profile -> follow -> click. */
data class FunnelStep(
    val name: String,
    val count: Long,
)

data class FunnelAnalysis(
    val steps: List<FunnelStep>,
    val stepConversions: List<Double>,
    val overallConversion: Double,
    val weakestStepIndex: Int,
)

object FunnelAnalyzer {
    fun analyze(steps: List<FunnelStep>): FunnelAnalysis {
        require(steps.isNotEmpty()) { "a funnel needs at least one step" }
        val conversions =
            steps.zipWithNext().map { (from, to) ->
                safeRatio(to.count.toDouble(), from.count.toDouble())
            }
        val overall =
            if (steps.size < 2) {
                1.0
            } else {
                safeRatio(steps.last().count.toDouble(), steps.first().count.toDouble())
            }
        val weakest =
            if (conversions.isEmpty()) {
                0
            } else {
                conversions.indices.minByOrNull { conversions[it] } ?: 0
            }
        return FunnelAnalysis(steps, conversions, overall, weakest)
    }

    /** Standard short-video funnel from an aggregate's counters. */
    fun standardFunnel(aggregate: MetricAggregate): FunnelAnalysis =
        analyze(
            listOf(
                FunnelStep("views", aggregate.views.toLong()),
                FunnelStep("engaged", aggregate.interactions.toLong()),
                FunnelStep("profile_visits", aggregate.value("profile_visits").toLong()),
                FunnelStep("follows", aggregate.value("follows").toLong()),
            ),
        )
}

/** Posts grouped by publish week, tracked as they age. */
data class CohortRow(
    val cohortKey: String,
    val postCount: Int,
    val medianViews: Double,
    val meanEngagementRate: Double,
    val medianCompletionRate: Double,
)

object CohortAnalyzer {
    fun summarize(cohorts: Map<String, List<MetricAggregate>>): List<CohortRow> =
        cohorts.entries.sortedBy { it.key }.map { (key, posts) ->
            CohortRow(
                cohortKey = key,
                postCount = posts.size,
                medianViews = Stats.median(posts.map { it.views }),
                meanEngagementRate = Stats.mean(posts.map { it.engagementRate }),
                medianCompletionRate = Stats.median(posts.map { it.value("completion_rate") }),
            )
        }

    /** True when the newest cohort beats the previous on median views. */
    fun isImproving(rows: List<CohortRow>): Boolean {
        if (rows.size < 2) return false
        return rows.last().medianViews > rows[rows.lastIndex - 1].medianViews
    }
}

enum class AnomalyKind {
    SPIKE,
    DROP,
    LEVEL_SHIFT,
    FLATLINE,
}

data class Anomaly(
    val index: Int,
    val epochSecond: Long,
    val value: Double,
    val expected: Double,
    val robustZScore: Double,
    val kind: AnomalyKind,
)

object AnomalyDetector {
    /**
     * Robust anomaly detection using median/MAD z-scores, which a single
     * viral spike cannot inflate the way mean/std would. [threshold] is in
     * robust-sigma units; 3.5 is the classic Iglewicz-Hoaglin cut.
     */
    fun detect(
        points: List<SeriesPoint>,
        threshold: Double = 3.5,
    ): List<Anomaly> {
        require(threshold > 0) { "threshold must be positive" }
        if (points.size < 5) return emptyList()
        val values = points.map { it.value }
        val center = Stats.median(values)
        val mad = Stats.mad(values)
        if (mad == 0.0) return detectFlatline(points)
        return points.mapIndexedNotNull { index, point ->
            val robustZ = 0.6745 * (point.value - center) / mad
            if (abs(robustZ) < threshold) {
                null
            } else {
                Anomaly(
                    index = index,
                    epochSecond = point.epochSecond,
                    value = point.value,
                    expected = center,
                    robustZScore = robustZ,
                    kind = if (robustZ > 0) AnomalyKind.SPIKE else AnomalyKind.DROP,
                )
            }
        }
    }

    private fun detectFlatline(points: List<SeriesPoint>): List<Anomaly> {
        val values = points.map { it.value }
        val distinct = values.distinct()
        if (distinct.size != 1 || values.first() == 0.0) return emptyList()
        // A perfectly constant non-zero series usually means a stuck counter.
        return listOf(
            Anomaly(
                index = points.lastIndex,
                epochSecond = points.last().epochSecond,
                value = values.first(),
                expected = values.first(),
                robustZScore = 0.0,
                kind = AnomalyKind.FLATLINE,
            ),
        )
    }

    /**
     * Level-shift detection: compares the mean of the last [recentWindow]
     * points against everything before, with a Welch test. Returns the
     * relative shift when significant at [alpha], else null.
     */
    fun levelShift(
        points: List<SeriesPoint>,
        recentWindow: Int,
        alpha: Double = 0.05,
    ): Double? {
        require(recentWindow >= 2) { "recentWindow must be at least 2" }
        if (points.size < recentWindow + 2) return null
        val sorted = points.sortedBy { it.epochSecond }
        val recent = sorted.takeLast(recentWindow).map { it.value }
        val before = sorted.dropLast(recentWindow).map { it.value }
        val pValue = Stats.welchPValue(before, recent)
        if (pValue > alpha) return null
        val meanBefore = Stats.mean(before)
        if (meanBefore == 0.0) return null
        return (Stats.mean(recent) - meanBefore) / abs(meanBefore)
    }
}

/** Velocity: how fast a post accumulates views after publishing. */
object VelocityAnalyzer {
    /**
     * Views in the first [hours] after publish, interpolated from snapshots.
     * Early velocity is the strongest available predictor of total reach.
     */
    fun viewsWithinHours(
        snapshots: List<MetricSnapshot>,
        publishedEpochSecond: Long,
        hours: Double,
    ): Double? {
        val target = publishedEpochSecond + (hours * 3600).toLong()
        val series =
            snapshots
                .mapNotNull { snapshot ->
                    snapshot.value("views")?.let { SeriesPoint(snapshot.observedAtEpochSecond, it) }
                }.sortedBy { it.epochSecond }
        if (series.isEmpty()) return null
        if (target <= series.first().epochSecond) return series.first().value
        if (target >= series.last().epochSecond) return series.last().value
        for ((a, b) in series.zipWithNext()) {
            if (target in a.epochSecond..b.epochSecond) {
                val fraction =
                    safeRatio(
                        (target - a.epochSecond).toDouble(),
                        (b.epochSecond - a.epochSecond).toDouble(),
                    )
                return a.value + (b.value - a.value) * fraction
            }
        }
        return series.last().value
    }

    /** Share of the eventual total earned in the first day. */
    fun firstDayShare(
        snapshots: List<MetricSnapshot>,
        publishedEpochSecond: Long,
    ): Double? {
        val firstDay = viewsWithinHours(snapshots, publishedEpochSecond, 24.0) ?: return null
        val total = snapshots.maxOfOrNull { it.value("views") ?: 0.0 } ?: return null
        if (total <= 0.0) return null
        return clampDouble(firstDay / total, 0.0, 1.0)
    }

    /** Classifies a post's trajectory from its first-day share. */
    fun trajectory(firstDayShare: Double): String =
        when {
            firstDayShare >= 0.9 -> "front-loaded: distribution decided in day one"
            firstDayShare >= 0.6 -> "typical decay"
            firstDayShare >= 0.3 -> "slow burn: still being discovered"
            else -> "evergreen/search-driven"
        }
}
