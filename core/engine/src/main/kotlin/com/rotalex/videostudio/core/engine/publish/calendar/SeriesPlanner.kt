package com.rotalex.videostudio.core.engine.publish.calendar

import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.platforms.Platform

/**
 * Series and content-pillar planning above the slot calendar: multi-part
 * series that must publish in order with sane spacing, and pillar rotation
 * that keeps a feed varied without manual bookkeeping.
 */

data class SeriesPlan(
    val seriesId: String,
    val title: String,
    val totalParts: Int,
    val platforms: Set<Platform>,
    val minGapHoursBetweenParts: Int = 20,
    val maxGapDaysBetweenParts: Int = 7,
) {
    init {
        require(totalParts >= 2) { "a series needs at least two parts" }
        require(minGapHoursBetweenParts >= 0) { "min gap must not be negative" }
        require(maxGapDaysBetweenParts >= 1) { "max gap must be positive" }
    }
}

data class SeriesIssue(
    val code: String,
    val message: String,
    val part: Int? = null,
)

object SeriesPlanner {
    /**
     * Validates a series against its placed posts: every part present exactly
     * once, in order, spaced between the min and max gap.
     */
    fun validate(
        plan: SeriesPlan,
        posts: List<PlannedPost>,
    ): List<SeriesIssue> {
        val issues = mutableListOf<SeriesIssue>()
        val parts = posts.filter { it.seriesId == plan.seriesId && it.seriesPart != null }
        val byPart = parts.groupBy { it.seriesPart!! }
        for (part in 1..plan.totalParts) {
            val placed = byPart[part].orEmpty()
            when {
                placed.isEmpty() ->
                    issues +=
                        SeriesIssue(
                            "series.part.missing",
                            "part $part of ${plan.totalParts} is not placed",
                            part,
                        )
                placed.size > 1 ->
                    issues +=
                        SeriesIssue(
                            "series.part.duplicate",
                            "part $part is placed ${placed.size} times",
                            part,
                        )
            }
        }
        val ordered = parts.sortedBy { it.seriesPart }
        for ((previous, next) in ordered.zipWithNext()) {
            val gapSeconds = next.epochSecond - previous.epochSecond
            when {
                gapSeconds <= 0 ->
                    issues +=
                        SeriesIssue(
                            "series.order",
                            "part ${next.seriesPart} publishes before part ${previous.seriesPart}",
                            next.seriesPart,
                        )
                gapSeconds < plan.minGapHoursBetweenParts * 3600L ->
                    issues +=
                        SeriesIssue(
                            "series.gap.short",
                            "parts ${previous.seriesPart}->${next.seriesPart} are " +
                                "${gapSeconds / 3600}h apart (minimum ${plan.minGapHoursBetweenParts}h)",
                            next.seriesPart,
                        )
                gapSeconds > plan.maxGapDaysBetweenParts * 86400L ->
                    issues +=
                        SeriesIssue(
                            "series.gap.long",
                            "parts ${previous.seriesPart}->${next.seriesPart} are " +
                                "${gapSeconds / 86400}d apart (maximum ${plan.maxGapDaysBetweenParts}d)",
                            next.seriesPart,
                        )
            }
        }
        return issues
    }

    /** Next part number to produce, or null when the series is complete. */
    fun nextPartToProduce(
        plan: SeriesPlan,
        producedParts: Set<Int>,
    ): Int? = (1..plan.totalParts).firstOrNull { it !in producedParts }

    fun completionRatio(
        plan: SeriesPlan,
        publishedParts: Set<Int>,
    ): Double = publishedParts.count { it in 1..plan.totalParts }.toDouble() / plan.totalParts
}

/** A content pillar: a recurring theme with a target share of the feed. */
data class ContentPillar(
    val id: String,
    val label: String,
    val targetShare: Double,
) {
    init {
        require(targetShare in 0.0..1.0) { "targetShare out of range" }
    }
}

object PillarRotation {
    /**
     * Picks the next pillar by largest deficit against target share, never
     * repeating the previous pillar when an alternative has any deficit.
     * Deterministic: ties break by pillar id.
     */
    fun nextPillar(
        pillars: List<ContentPillar>,
        recentPillarIds: List<String>,
        windowSize: Int = 14,
    ): ContentPillar {
        require(pillars.isNotEmpty()) { "at least one pillar is required" }
        val window = recentPillarIds.takeLast(windowSize)
        val counts = window.groupingBy { it }.eachCount()
        val total = maxOf(window.size, 1)
        val scored =
            pillars
                .map { pillar ->
                    val actualShare = (counts[pillar.id] ?: 0).toDouble() / total
                    pillar to (pillar.targetShare - actualShare)
                }.sortedWith(
                    compareByDescending<Pair<ContentPillar, Double>> { it.second }
                        .thenBy { it.first.id },
                )
        val previous = recentPillarIds.lastOrNull()
        val best = scored.first()
        if (best.first.id == previous && scored.size > 1 && scored[1].second > -0.05) {
            return scored[1].first
        }
        return best.first
    }

    /** Plans the next [count] pillars given history, applying rotation. */
    fun planAhead(
        pillars: List<ContentPillar>,
        recentPillarIds: List<String>,
        count: Int,
    ): List<ContentPillar> {
        val history = recentPillarIds.toMutableList()
        val planned = mutableListOf<ContentPillar>()
        repeat(count) {
            val next = nextPillar(pillars, history)
            planned += next
            history += next.id
        }
        return planned
    }

    /** Share deviation per pillar over the window; 0 is perfectly on target. */
    fun deviations(
        pillars: List<ContentPillar>,
        recentPillarIds: List<String>,
    ): Map<String, Double> {
        val counts = recentPillarIds.groupingBy { it }.eachCount()
        val total = maxOf(recentPillarIds.size, 1)
        return pillars.associate { pillar ->
            pillar.id to ((counts[pillar.id] ?: 0).toDouble() / total - pillar.targetShare)
        }
    }
}

/** Editorial themes with seasonal windows (campaigns, dates, events). */
data class SeasonalTheme(
    val id: String,
    val label: String,
    val startMonth: Int,
    val startDay: Int,
    val endMonth: Int,
    val endDay: Int,
    val leadDays: Int = 14,
) {
    init {
        require(startMonth in 1..12 && endMonth in 1..12) { "month out of range" }
        require(startDay in 1..31 && endDay in 1..31) { "day out of range" }
    }

    /** True when [date] is inside the theme window or its lead-in period. */
    fun isActiveOn(date: CivilDate): Boolean {
        val start = safeDate(date.year, startMonth, startDay).plusDays(-leadDays.toLong())
        val end = safeDate(date.year, endMonth, endDay)
        return if (start <= end) {
            date in start..end
        } else {
            // Window wraps the year boundary (e.g. Dec 20 - Jan 6).
            date >= start || date <= end
        }
    }

    private fun safeDate(
        year: Int,
        month: Int,
        day: Int,
    ): CivilDate = CivilDate(year, month, minOf(day, CivilDate.daysInMonth(year, month)))
}

object SeasonalCalendar {
    val defaultThemes: List<SeasonalTheme> =
        listOf(
            SeasonalTheme("new-year", "Año nuevo / metas", 1, 1, 1, 15, leadDays = 10),
            SeasonalTheme("back-to-school", "Vuelta a clases", 2, 15, 3, 15, leadDays = 14),
            SeasonalTheme("mothers-day", "Día de la madre", 10, 1, 10, 20, leadDays = 14),
            SeasonalTheme("black-friday", "Black Friday", 11, 20, 11, 30, leadDays = 21),
            SeasonalTheme("christmas", "Navidad", 12, 1, 12, 25, leadDays = 21),
            SeasonalTheme("year-review", "Resumen del año", 12, 26, 12, 31, leadDays = 7),
        )

    fun activeThemes(
        date: CivilDate,
        themes: List<SeasonalTheme> = defaultThemes,
    ): List<SeasonalTheme> = themes.filter { it.isActiveOn(date) }
}
