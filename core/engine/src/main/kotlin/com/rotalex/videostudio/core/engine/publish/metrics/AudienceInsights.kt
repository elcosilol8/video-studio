package com.rotalex.videostudio.core.engine.publish.metrics

import com.rotalex.videostudio.core.engine.publish.core.Weekday
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.platforms.Platform

/**
 * Audience segmentation over published posts: performance by platform,
 * weekday, hour and topic, with medians (robust to viral outliers) and the
 * sample size attached to every number.
 */

data class PostPerformance(
    val videoId: String,
    val platform: Platform,
    val publishedEpochSecond: Long,
    val topic: String,
    val formatId: String,
    val views: Long,
    val interactions: Long,
    val completionRate: Double,
) {
    val engagementRate: Double
        get() = if (views <= 0) 0.0 else interactions.toDouble() / views
}

data class SegmentStats(
    val segment: String,
    val postCount: Int,
    val medianViews: Double,
    val meanEngagementRate: Double,
    val medianCompletionRate: Double,
    val totalViews: Long,
)

object AudienceInsights {
    private fun summarise(
        segment: String,
        posts: List<PostPerformance>,
    ): SegmentStats =
        SegmentStats(
            segment = segment,
            postCount = posts.size,
            medianViews = Stats.median(posts.map { it.views.toDouble() }),
            meanEngagementRate = Stats.mean(posts.map { it.engagementRate }),
            medianCompletionRate = Stats.median(posts.map { it.completionRate }),
            totalViews = posts.sumOf { it.views },
        )

    fun byPlatform(posts: List<PostPerformance>): List<SegmentStats> =
        posts
            .groupBy { it.platform.id }
            .map { (segment, group) -> summarise(segment, group) }
            .sortedByDescending { it.medianViews }

    fun byWeekday(
        posts: List<PostPerformance>,
        zone: ZoneRules,
    ): List<SegmentStats> =
        posts
            .groupBy { zone.toCivil(it.publishedEpochSecond).weekday }
            .map { (weekday, group) -> summarise(weekday.name.lowercase(), group) }
            .sortedBy { Weekday.valueOf(it.segment.uppercase()).ordinal }

    fun byHour(
        posts: List<PostPerformance>,
        zone: ZoneRules,
    ): List<SegmentStats> =
        posts
            .groupBy { zone.toCivil(it.publishedEpochSecond).time.hour }
            .map { (hour, group) -> summarise(hour.toString().padStart(2, '0'), group) }
            .sortedBy { it.segment }

    fun byTopic(
        posts: List<PostPerformance>,
        minPosts: Int = 3,
    ): List<SegmentStats> =
        posts
            .groupBy { it.topic }
            .filter { it.value.size >= minPosts }
            .map { (segment, group) -> summarise(segment, group) }
            .sortedByDescending { it.medianViews }

    fun byFormat(
        posts: List<PostPerformance>,
        minPosts: Int = 3,
    ): List<SegmentStats> =
        posts
            .groupBy { it.formatId }
            .filter { it.value.size >= minPosts }
            .map { (segment, group) -> summarise(segment, group) }
            .sortedByDescending { it.medianViews }

    /**
     * Best segment by median views among those with enough posts to mean
     * something; null when nothing qualifies.
     */
    fun bestSegment(
        segments: List<SegmentStats>,
        minPosts: Int = 3,
    ): SegmentStats? = segments.filter { it.postCount >= minPosts }.maxByOrNull { it.medianViews }

    /** Share of total views each platform contributes. */
    fun platformViewShare(posts: List<PostPerformance>): Map<Platform, Double> {
        val total = posts.sumOf { it.views }
        if (total <= 0) return emptyMap()
        return posts
            .groupBy { it.platform }
            .mapValues { (_, group) -> group.sumOf { it.views }.toDouble() / total }
    }

    /**
     * Concentration risk: share of views from the single best post. Above
     * half, the account's numbers are one video, not a system.
     */
    fun topPostConcentration(posts: List<PostPerformance>): Double {
        val total = posts.sumOf { it.views }
        if (total <= 0) return 0.0
        return (posts.maxOfOrNull { it.views } ?: 0L).toDouble() / total
    }
}
