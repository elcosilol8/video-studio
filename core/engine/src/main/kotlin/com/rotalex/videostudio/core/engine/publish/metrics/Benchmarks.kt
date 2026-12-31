package com.rotalex.videostudio.core.engine.publish.metrics

import com.rotalex.videostudio.core.engine.publish.core.clampDouble

/**
 * Reference benchmark bands for short vertical video, used to contextualise
 * an account's numbers ("top quartile for completion") instead of judging
 * them in a vacuum. Bands are editorial reference values, declared as data
 * and replaceable per niche; they are not promised platform statistics.
 */

data class BenchmarkBand(
    val metricId: String,
    val p25: Double,
    val p50: Double,
    val p75: Double,
) {
    init {
        require(p25 <= p50 && p50 <= p75) { "benchmark percentiles must be ordered" }
    }

    /** Approximate percentile of [value] within the band, in [0, 100]. */
    fun percentileOf(value: Double): Double =
        when {
            value <= p25 -> clampDouble(25.0 * value / maxOf(p25, 1e-9), 0.0, 25.0)
            value <= p50 -> 25.0 + 25.0 * (value - p25) / maxOf(p50 - p25, 1e-9)
            value <= p75 -> 50.0 + 25.0 * (value - p50) / maxOf(p75 - p50, 1e-9)
            else ->
                clampDouble(
                    75.0 + 25.0 * (value - p75) / maxOf(p75 - p50, 1e-9),
                    75.0,
                    99.0,
                )
        }

    fun quartileLabel(value: Double): String =
        when {
            value >= p75 -> "top quartile"
            value >= p50 -> "above median"
            value >= p25 -> "below median"
            else -> "bottom quartile"
        }
}

object Benchmarks {
    val bands: List<BenchmarkBand> =
        listOf(
            BenchmarkBand(
                metricId = "engagement_rate",
                p25 = 0.01,
                p50 = 0.025,
                p75 = 0.05,
            ),
            BenchmarkBand(
                metricId = "completion_rate",
                p25 = 0.25,
                p50 = 0.4,
                p75 = 0.6,
            ),
            BenchmarkBand(
                metricId = "share_rate",
                p25 = 0.001,
                p50 = 0.004,
                p75 = 0.012,
            ),
            BenchmarkBand(
                metricId = "save_rate",
                p25 = 0.001,
                p50 = 0.003,
                p75 = 0.01,
            ),
            BenchmarkBand(
                metricId = "comment_rate",
                p25 = 0.0005,
                p50 = 0.002,
                p75 = 0.006,
            ),
            BenchmarkBand(
                metricId = "follow_conversion",
                p25 = 0.02,
                p50 = 0.05,
                p75 = 0.12,
            ),
            BenchmarkBand(
                metricId = "non_follower_view_share",
                p25 = 0.3,
                p50 = 0.55,
                p75 = 0.8,
            ),
            BenchmarkBand(
                metricId = "retention_3s",
                p25 = 0.45,
                p50 = 0.65,
                p75 = 0.82,
            ),
            BenchmarkBand(
                metricId = "views_per_follower",
                p25 = 0.05,
                p50 = 0.15,
                p75 = 0.4,
            ),
        )

    private val byMetric = bands.associateBy { it.metricId }

    fun band(metricId: String): BenchmarkBand? = byMetric[metricId]

    /** Scores an aggregate against every band it has data for. */
    fun score(
        aggregate: MetricAggregate,
        followers: Long,
    ): List<BenchmarkScore> {
        val values = aggregate.values.toMutableMap()
        if (followers > 0) {
            values["views_per_follower"] = aggregate.views / followers
        }
        return bands
            .mapNotNull { band ->
                val value = values[band.metricId] ?: return@mapNotNull null
                BenchmarkScore(
                    metricId = band.metricId,
                    value = value,
                    percentile = band.percentileOf(value),
                    label = band.quartileLabel(value),
                )
            }.sortedByDescending { it.percentile }
    }

    /** Weakest benchmarked metric: the first thing to fix. */
    fun weakest(
        aggregate: MetricAggregate,
        followers: Long,
    ): BenchmarkScore? = score(aggregate, followers).minByOrNull { it.percentile }
}

data class BenchmarkScore(
    val metricId: String,
    val value: Double,
    val percentile: Double,
    val label: String,
)

/** Follower tiers: expectations scale with account size. */
enum class AccountTier(
    val minFollowers: Long,
    val label: String,
) {
    SEED(0, "seed (<1k)"),
    GROWING(1_000, "growing (1k-10k)"),
    ESTABLISHED(10_000, "established (10k-100k)"),
    LARGE(100_000, "large (100k-1M)"),
    MEGA(1_000_000, "mega (1M+)"),
    ;

    companion object {
        fun of(followers: Long): AccountTier = entries.lastOrNull { followers >= it.minFollowers } ?: SEED
    }
}
