package com.rotalex.videostudio.core.engine.web

/** Publish calendar + analytics dashboard models for the web UI (#91).
 *  Publishing itself belongs to the publish lane; this is the calendar the
 *  user drags videos around in and the numbers they read. */
enum class PublishPlatform(
    val label: String,
    val maxCaptionChars: Int,
    val maxHashtags: Int,
) {
    INSTAGRAM("Instagram", 2200, 30),
    TIKTOK("TikTok", 2200, 100),
    YOUTUBE("YouTube Shorts", 5000, 15),
    THREADS("Threads", 500, 10),
    X("X", 280, 10),
    ;

    companion object {
        fun parse(s: String?) = entries.firstOrNull { it.name.equals(s, true) }
    }
}

data class ScheduledPost(
    val id: String,
    val videoId: String,
    val platform: PublishPlatform,
    val scheduledAtMs: Long,
    val caption: String = "",
    val hashtags: List<String> = emptyList(),
    val status: String = "scheduled",
) {
    fun validate(): List<String> {
        val issues = mutableListOf<String>()
        if (caption.length > platform.maxCaptionChars) {
            issues += "caption exceeds ${platform.label} limit ${platform.maxCaptionChars}"
        }
        if (hashtags.size > platform.maxHashtags) {
            issues += "too many hashtags for ${platform.label}"
        }
        if (status !in setOf("draft", "scheduled", "publishing", "published", "failed")) {
            issues += "unknown status"
        }
        return issues
    }

    fun captionWithHashtags(): String =
        (
            caption.trim() +
                if (hashtags.isEmpty()) {
                    ""
                } else {
                    "\n" + hashtags.joinToString(" ") { "#$it" }
                }
        ).trim()
}

object PublishCalendar {
    data class DayBucket(
        val dayStartMs: Long,
        val posts: List<ScheduledPost>,
    )

    fun bucketByDay(
        posts: List<ScheduledPost>,
        fromDayMs: Long,
        days: Int,
        utcOffsetMs: Long = -3 * 3600_000L,
    ): List<DayBucket> {
        val dayMs = 24 * 3600_000L

        fun dayStart(atMs: Long): Long = Math.floorDiv(atMs + utcOffsetMs, dayMs) * dayMs - utcOffsetMs
        val start = dayStart(fromDayMs)
        return (0 until days).map { offset ->
            val day = start + offset * dayMs
            DayBucket(
                day,
                posts
                    .filter { dayStart(it.scheduledAtMs) == day }
                    .sortedBy { it.scheduledAtMs },
            )
        }
    }

    fun conflicts(
        posts: List<ScheduledPost>,
        minGapMs: Long = 3600_000,
    ): List<Pair<ScheduledPost, ScheduledPost>> {
        val sorted =
            posts
                .filter { it.status == "scheduled" }
                .sortedBy { it.scheduledAtMs }
        val out = mutableListOf<Pair<ScheduledPost, ScheduledPost>>()
        for (i in sorted.indices) {
            for (j in i + 1 until sorted.size) {
                val a = sorted[i]
                val b = sorted[j]
                if (b.scheduledAtMs - a.scheduledAtMs >= minGapMs) break
                if (a.platform == b.platform) out += a to b
            }
        }
        return out
    }

    /** Next free slot at/after `fromMs` honoring per-platform gap and quiet hours. */
    fun nextSlot(
        posts: List<ScheduledPost>,
        platform: PublishPlatform,
        fromMs: Long,
        minGapMs: Long = 3 * 3600_000L,
        quietStartHour: Int = 23,
        quietEndHour: Int = 7,
        utcOffsetMs: Long = -3 * 3600_000L,
    ): Long {
        var candidate = fromMs
        val taken =
            posts
                .filter { it.platform == platform && it.status == "scheduled" }
                .map { it.scheduledAtMs }
                .sorted()
        repeat(200) {
            val localHour =
                ((candidate + utcOffsetMs) / 3600_000 % 24)
                    .toInt()
                    .let { if (it < 0) it + 24 else it }
            val inQuiet =
                if (quietStartHour > quietEndHour) {
                    localHour >= quietStartHour || localHour < quietEndHour
                } else {
                    localHour in quietStartHour until quietEndHour
                }
            val clash = taken.any { kotlin.math.abs(it - candidate) < minGapMs }
            if (!inQuiet && !clash) return candidate
            candidate += if (inQuiet) 3600_000L else minGapMs / 2
        }
        return candidate
    }

    fun bestTimesHint(platform: PublishPlatform): List<Int> =
        when (platform) {
            PublishPlatform.INSTAGRAM -> listOf(7, 12, 19, 21)
            PublishPlatform.TIKTOK -> listOf(6, 10, 19, 22)
            PublishPlatform.YOUTUBE -> listOf(12, 15, 18, 20)
            PublishPlatform.THREADS -> listOf(8, 12, 18)
            PublishPlatform.X -> listOf(9, 13, 17)
        }
}

data class VideoMetrics(
    val videoId: String,
    val views: Long,
    val likes: Long,
    val comments: Long,
    val shares: Long,
    val saves: Long,
    val watchTimeMs: Long,
    val avgViewDurationMs: Long,
    val durationMs: Long,
    val followersGained: Long,
) {
    val engagementRate: Double get() =
        if (views == 0L) 0.0 else (likes + comments + shares + saves).toDouble() / views
    val retentionRate: Double get() =
        if (durationMs == 0L) 0.0 else avgViewDurationMs.toDouble() / durationMs

    fun toJson() =
        jsonObj {
            "videoId" to videoId
            "views" to views
            "likes" to likes
            "comments" to comments
            "shares" to shares
            "saves" to saves
            "watchTimeMs" to watchTimeMs
            "avgViewDurationMs" to avgViewDurationMs
            "engagementRate" to engagementRate
            "retentionRate" to retentionRate
            "followersGained" to followersGained
        }
}

object Analytics {
    fun totals(metrics: List<VideoMetrics>): VideoMetrics =
        VideoMetrics(
            "total",
            metrics.sumOf { it.views },
            metrics.sumOf { it.likes },
            metrics.sumOf { it.comments },
            metrics.sumOf { it.shares },
            metrics.sumOf { it.saves },
            metrics.sumOf { it.watchTimeMs },
            if (metrics.isEmpty()) 0 else metrics.sumOf { it.avgViewDurationMs } / metrics.size,
            if (metrics.isEmpty()) 0 else metrics.sumOf { it.durationMs } / metrics.size,
            metrics.sumOf { it.followersGained },
        )

    fun topBy(
        metrics: List<VideoMetrics>,
        key: (VideoMetrics) -> Double,
        limit: Int = 5,
    ): List<VideoMetrics> = metrics.sortedByDescending(key).take(limit)

    /** Retention curve sampled at 10 points, monotonic decreasing model. */
    fun retentionCurve(
        metric: VideoMetrics,
        hookDropPercent: Double = 25.0,
    ): List<Double> {
        val end = metric.retentionRate.coerceIn(0.0, 1.0)
        return (0..10).map { i ->
            val t = i / 10.0
            val hook = if (i == 0) 1.0 else 1.0 - hookDropPercent / 100.0
            maxOf(end, hook + (end - hook) * t)
        }
    }

    fun verdict(
        metric: VideoMetrics,
        locale: String = "es",
    ): String {
        val es = locale.startsWith("es")
        return when {
            metric.views == 0L -> if (es) "sin datos todavía" else "no data yet"
            metric.retentionRate >= 0.7 && metric.engagementRate >= 0.05 ->
                if (es) "formato para repetir" else "repeat this format"
            metric.retentionRate < 0.35 ->
                if (es) "el hook pierde gente: acortar la intro" else "hook loses people: shorten the intro"
            metric.engagementRate < 0.01 ->
                if (es) "se mira pero no interactúa: cerrar con una acción" else "watched but no interaction: end with an action"
            else -> if (es) "rendimiento normal" else "normal performance"
        }
    }
}

object StockSearch {
    data class StockItem(
        val id: String,
        val title: String,
        val kind: AssetKind,
        val license: String,
        val source: String,
        val width: Int?,
        val height: Int?,
        val durationMs: Long?,
        val tags: List<String>,
    )

    fun filter(
        items: List<StockItem>,
        query: String,
        kind: AssetKind? = null,
        commercialOnly: Boolean = true,
    ): List<StockItem> {
        val q = query.trim().lowercase()
        return items.filter { item ->
            (kind == null || item.kind == kind) &&
                (!commercialOnly || item.license in setOf("CC0", "CC-BY", "Pexels", "Pixabay")) &&
                (
                    q.isEmpty() ||
                        item.title.lowercase().contains(q) ||
                        item.tags.any { it.contains(q) }
                )
        }
    }

    fun attribution(item: StockItem): String? =
        when (item.license) {
            "CC-BY" -> "\"${item.title}\" via ${item.source} (CC BY)"
            "CC0", "Pexels", "Pixabay" -> null
            else -> "\"${item.title}\" via ${item.source} (${item.license})"
        }
}
