package com.rotalex.videostudio.core.engine.publish.calendar

import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.core.CivilTime
import com.rotalex.videostudio.core.engine.publish.core.Weekday
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.core.clampDouble
import com.rotalex.videostudio.core.engine.publish.core.safeRatio
import com.rotalex.videostudio.core.engine.publish.platforms.Platform

/**
 * Posting-time optimisation. A generic prior (weekday x hour engagement shape
 * for short vertical video) is blended with the account's own measured history
 * using Bayesian shrinkage: with little history the prior dominates, with
 * hundreds of posts the account's own rhythm takes over. Scores are relative
 * indices in [0, 1], never promised view counts.
 */

object PostingTimePrior {
    /** Rows Monday..Sunday, columns hour 0..23, account-local time. */
    val table: Array<DoubleArray> =
        arrayOf(
            doubleArrayOf(
                0.167,
                0.136,
                0.087,
                0.064,
                0.110,
                0.223,
                0.380,
                0.509,
                0.511,
                0.397,
                0.305,
                0.345,
                0.460,
                0.457,
                0.326,
                0.239,
                0.266,
                0.399,
                0.607,
                0.782,
                0.825,
                0.774,
                0.649,
                0.428,
            ),
            doubleArrayOf(
                0.167,
                0.136,
                0.087,
                0.064,
                0.110,
                0.223,
                0.380,
                0.509,
                0.511,
                0.397,
                0.305,
                0.345,
                0.460,
                0.457,
                0.326,
                0.239,
                0.266,
                0.399,
                0.607,
                0.782,
                0.825,
                0.774,
                0.649,
                0.428,
            ),
            doubleArrayOf(
                0.167,
                0.136,
                0.087,
                0.064,
                0.110,
                0.223,
                0.380,
                0.509,
                0.511,
                0.397,
                0.305,
                0.345,
                0.460,
                0.457,
                0.326,
                0.239,
                0.266,
                0.399,
                0.607,
                0.782,
                0.825,
                0.774,
                0.649,
                0.428,
            ),
            doubleArrayOf(
                0.167,
                0.136,
                0.087,
                0.064,
                0.110,
                0.223,
                0.380,
                0.509,
                0.511,
                0.397,
                0.305,
                0.345,
                0.460,
                0.457,
                0.326,
                0.239,
                0.266,
                0.399,
                0.607,
                0.782,
                0.825,
                0.774,
                0.649,
                0.428,
            ),
            doubleArrayOf(
                0.176,
                0.143,
                0.091,
                0.067,
                0.115,
                0.234,
                0.399,
                0.534,
                0.537,
                0.417,
                0.320,
                0.362,
                0.483,
                0.480,
                0.342,
                0.250,
                0.279,
                0.419,
                0.637,
                0.821,
                0.866,
                0.812,
                0.681,
                0.449,
            ),
            doubleArrayOf(
                0.167,
                0.136,
                0.087,
                0.060,
                0.087,
                0.138,
                0.178,
                0.217,
                0.288,
                0.400,
                0.524,
                0.621,
                0.665,
                0.627,
                0.503,
                0.367,
                0.313,
                0.373,
                0.516,
                0.672,
                0.780,
                0.833,
                0.764,
                0.526,
            ),
            doubleArrayOf(
                0.157,
                0.128,
                0.081,
                0.056,
                0.082,
                0.130,
                0.167,
                0.204,
                0.271,
                0.376,
                0.493,
                0.583,
                0.625,
                0.589,
                0.473,
                0.345,
                0.294,
                0.350,
                0.485,
                0.632,
                0.734,
                0.783,
                0.718,
                0.495,
            ),
        )

    fun score(
        weekday: Weekday,
        hour: Int,
    ): Double {
        require(hour in 0..23) { "hour out of range: $hour" }
        return table[weekday.ordinal][hour]
    }

    fun score(
        date: CivilDate,
        time: CivilTime,
    ): Double = score(date.weekday, time.hour)

    /** Best hours of a weekday under the prior alone, best first. */
    fun bestHours(
        weekday: Weekday,
        count: Int = 3,
    ): List<Int> = (0..23).sortedByDescending { score(weekday, it) }.take(count)

    fun bestSlotOfWeek(): Pair<Weekday, Int> {
        var bestDay = Weekday.MONDAY
        var bestHour = 0
        var bestScore = -1.0
        for (day in Weekday.entries) {
            for (hour in 0..23) {
                val value = score(day, hour)
                if (value > bestScore) {
                    bestScore = value
                    bestDay = day
                    bestHour = hour
                }
            }
        }
        return bestDay to bestHour
    }
}

/** One historical post outcome used to learn the account's rhythm. */
data class HistoricalPostOutcome(
    val platform: Platform,
    val publishedEpochSecond: Long,
    val views: Long,
    val interactions: Long,
    val followersAtPublish: Long,
) {
    /** Engagement per follower reached, the comparable unit across time. */
    val engagementRate: Double
        get() = safeRatio(interactions.toDouble(), maxOf(views, 1L).toDouble())

    val viewsPerFollower: Double
        get() = safeRatio(views.toDouble(), maxOf(followersAtPublish, 1L).toDouble())
}

/**
 * Learned weekday x hour surface for one platform. Cells accumulate outcome
 * sums; [blendedScore] shrinks each cell toward the prior with pseudo-count
 * [priorWeight] so a single lucky post cannot hijack the schedule.
 */
class LearnedPostingSurface(
    val platform: Platform,
    val priorWeight: Double = 8.0,
) {
    private val cellSums = Array(7) { DoubleArray(24) }
    private val cellCounts = Array(7) { IntArray(24) }
    private var totalOutcomes = 0
    private var outcomeSum = 0.0

    init {
        require(priorWeight > 0.0) { "priorWeight must be positive" }
    }

    fun observe(
        outcome: HistoricalPostOutcome,
        zone: ZoneRules,
    ) {
        if (outcome.platform != platform) return
        val civil = zone.toCivil(outcome.publishedEpochSecond)
        val value = outcomeValue(outcome)
        cellSums[civil.weekday.ordinal][civil.time.hour] += value
        cellCounts[civil.weekday.ordinal][civil.time.hour] += 1
        totalOutcomes++
        outcomeSum += value
    }

    fun observeAll(
        outcomes: List<HistoricalPostOutcome>,
        zone: ZoneRules,
    ) {
        for (outcome in outcomes) observe(outcome, zone)
    }

    val observationCount: Int get() = totalOutcomes

    /** Mean outcome value across history; 0 with no history. */
    val meanOutcome: Double get() = safeRatio(outcomeSum, totalOutcomes.toDouble())

    fun cellCount(
        weekday: Weekday,
        hour: Int,
    ): Int = cellCounts[weekday.ordinal][hour]

    /** Raw cell mean, or null when the cell has never been tried. */
    fun cellMean(
        weekday: Weekday,
        hour: Int,
    ): Double? {
        val count = cellCount(weekday, hour)
        if (count == 0) return null
        return cellSums[weekday.ordinal][hour] / count
    }

    /**
     * Prior-blended score normalised to [0, 1] against the best blended cell,
     * so scores are comparable within the surface regardless of raw scale.
     */
    fun blendedScore(
        weekday: Weekday,
        hour: Int,
    ): Double {
        val best = bestBlendedRaw()
        if (best <= 0.0) return PostingTimePrior.score(weekday, hour)
        return clampDouble(blendedRaw(weekday, hour) / best, 0.0, 1.0)
    }

    private fun blendedRaw(
        weekday: Weekday,
        hour: Int,
    ): Double {
        val count = cellCount(weekday, hour).toDouble()
        val prior = PostingTimePrior.score(weekday, hour) * priorScale()
        return (cellSums[weekday.ordinal][hour] + priorWeight * prior) / (count + priorWeight)
    }

    /** Scales the unit prior into outcome units using the observed mean. */
    private fun priorScale(): Double = if (totalOutcomes == 0) 1.0 else maxOf(meanOutcome, 1e-9)

    private fun bestBlendedRaw(): Double {
        var best = 0.0
        for (day in Weekday.entries) {
            for (hour in 0..23) {
                val value = blendedRaw(day, hour)
                if (value > best) best = value
            }
        }
        return best
    }

    fun bestHours(
        weekday: Weekday,
        count: Int = 3,
    ): List<Int> =
        (0..23)
            .sortedWith(
                compareByDescending<Int> { blendedScore(weekday, it) }.thenBy { it },
            ).take(count)

    /** Exploration candidates: high prior, low evidence. */
    fun underexploredHours(
        weekday: Weekday,
        count: Int = 3,
    ): List<Int> =
        (0..23)
            .filter { cellCount(weekday, it) < 3 }
            .sortedByDescending { PostingTimePrior.score(weekday, it) }
            .take(count)

    companion object {
        /**
         * Outcome value: views per follower, boosted by engagement rate.
         * Log-scaled so one viral outlier does not flatten every other cell.
         */
        fun outcomeValue(outcome: HistoricalPostOutcome): Double {
            val reach = kotlin.math.ln(1.0 + outcome.viewsPerFollower * 100.0)
            val engagementBoost = 1.0 + clampDouble(outcome.engagementRate, 0.0, 1.0)
            return reach * engagementBoost
        }
    }
}

data class SlotRecommendation(
    val date: CivilDate,
    val time: CivilTime,
    val epochSecond: Long,
    val score: Double,
    val rationale: String,
)

object SlotOptimizer {
    /**
     * Recommends the best upcoming slots in [windowStartDate, windowEndDate]
     * at half-hour resolution, honouring a minimum spacing between picks and
     * an optional set of already-occupied instants (with tolerance).
     */
    fun recommend(
        surface: LearnedPostingSurface,
        zone: ZoneRules,
        windowStartDate: CivilDate,
        windowEndDate: CivilDate,
        count: Int,
        minSpacingMinutes: Int = 180,
        occupiedEpochSeconds: List<Long> = emptyList(),
        allowedHours: IntRange = 6..23,
    ): List<SlotRecommendation> {
        require(count >= 1) { "count must be positive" }
        require(windowEndDate >= windowStartDate) { "window end before start" }
        val candidates = mutableListOf<SlotRecommendation>()
        var date = windowStartDate
        while (date <= windowEndDate) {
            for (hour in allowedHours) {
                for (minute in listOf(0, 30)) {
                    val time = CivilTime(hour, minute)
                    val epoch =
                        zone.toEpochSecond(
                            com.rotalex.videostudio.core.engine.publish.core
                                .CivilDateTime(date, time),
                        ) ?: continue
                    val score =
                        surface.blendedScore(date.weekday, hour) *
                            if (minute == 0) 1.0 else 0.99
                    candidates +=
                        SlotRecommendation(
                            date = date,
                            time = time,
                            epochSecond = epoch,
                            score = score,
                            rationale = rationaleFor(surface, date.weekday, hour),
                        )
                }
            }
            date = date.plusDays(1)
        }
        val picked = mutableListOf<SlotRecommendation>()
        for (candidate in candidates.sortedWith(
            compareByDescending<SlotRecommendation> { it.score }.thenBy { it.epochSecond },
        )) {
            if (picked.size >= count) break
            val tooCloseToPick =
                picked.any {
                    kotlin.math.abs(it.epochSecond - candidate.epochSecond) < minSpacingMinutes * 60L
                }
            val tooCloseToOccupied =
                occupiedEpochSeconds.any {
                    kotlin.math.abs(it - candidate.epochSecond) < minSpacingMinutes * 60L
                }
            if (!tooCloseToPick && !tooCloseToOccupied) picked += candidate
        }
        return picked.sortedBy { it.epochSecond }
    }

    private fun rationaleFor(
        surface: LearnedPostingSurface,
        weekday: Weekday,
        hour: Int,
    ): String {
        val observations = surface.cellCount(weekday, hour)
        return when {
            observations >= 10 -> "proven slot: $observations posts measured here"
            observations >= 3 -> "promising slot: $observations posts measured here"
            observations > 0 -> "early evidence: $observations post(s) measured here"
            else -> "prior only: no posts measured here yet"
        }
    }

    /**
     * Scores an existing plan's timing quality: mean blended score of its
     * posts, plus the share placed in the top quartile of their weekday.
     */
    fun planTimingQuality(
        posts: List<PlannedPost>,
        surface: LearnedPostingSurface,
        zone: ZoneRules,
    ): TimingQuality {
        val relevant = posts.filter { surface.platform in it.platforms }
        if (relevant.isEmpty()) return TimingQuality(0.0, 0.0, 0)
        val scores =
            relevant.map { post ->
                val civil = zone.toCivil(post.epochSecond)
                surface.blendedScore(civil.weekday, civil.time.hour)
            }
        val topQuartileShare = scores.count { it >= 0.75 }.toDouble() / scores.size
        return TimingQuality(
            meanScore = scores.average(),
            topQuartileShare = topQuartileShare,
            postCount = relevant.size,
        )
    }
}

data class TimingQuality(
    val meanScore: Double,
    val topQuartileShare: Double,
    val postCount: Int,
) {
    val grade: String
        get() =
            when {
                postCount == 0 -> "no data"
                meanScore >= 0.85 -> "excellent"
                meanScore >= 0.70 -> "good"
                meanScore >= 0.50 -> "mixed"
                else -> "poor"
            }
}
