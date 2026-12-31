package com.rotalex.videostudio.core.engine.factory

/** Rollups over the catalog: storage, production cadence, stale content. */
object CatalogAnalytics {
    data class StorageReport(
        val totalBytes: Long,
        val byProject: Map<String, Long>,
        val byKind: Map<AssetKind, Long>,
        val largestAssets: List<CatalogAsset>,
        val duplicateBytes: Long,
        val unusedAssetBytes: Long,
    ) {
        fun describe(): String =
            "total ${TextRules.humanBytes(totalBytes)}, " +
                "duplicates ${TextRules.humanBytes(duplicateBytes)}, " +
                "unused ${TextRules.humanBytes(unusedAssetBytes)}"
    }

    fun storageReport(
        projects: List<Project>,
        assets: List<CatalogAsset>,
        nowEpochSec: Long,
    ): StorageReport =
        StorageReport(
            totalBytes =
                projects.sumOf { it.storageBytes } +
                    assets.sumOf { it.sizeBytes },
            byProject =
                projects
                    .associate { it.name to it.storageBytes }
                    .filterValues { it > 0 },
            byKind = AssetRules.storageByKind(assets),
            largestAssets = AssetRules.largest(assets, 10),
            duplicateBytes = AssetRules.reclaimableBytes(assets),
            unusedAssetBytes =
                assets
                    .filter { it.isUnused(nowEpochSec) }
                    .sumOf { it.sizeBytes },
        )

    /** Videos created per ISO week, oldest first, gaps filled with zeros. */
    fun productionByWeek(
        videos: List<CatalogVideo>,
        weeksBack: Int,
        nowEpochSec: Long,
    ): List<Pair<String, Int>> {
        require(weeksBack in 1..104) { "weeksBack out of range" }
        val nowDate = FactoryTime.fromEpochSec(nowEpochSec).date
        val buckets = linkedMapOf<String, Int>()
        for (offset in weeksBack - 1 downTo 0) {
            val date = nowDate.plusDays(-7L * offset)
            val (year, week, _) = FactoryTime.isoWeek(date)
            buckets["$year-W${week.toString().padStart(2, '0')}"] = 0
        }
        for (video in videos) {
            val date = FactoryTime.fromEpochSec(video.createdAtEpochSec).date
            val (year, week, _) = FactoryTime.isoWeek(date)
            val key = "$year-W${week.toString().padStart(2, '0')}"
            if (key in buckets) buckets[key] = buckets.getValue(key) + 1
        }
        return buckets.entries.map { it.key to it.value }
    }

    fun videosByStatus(videos: List<CatalogVideo>): Map<VideoStatus, Int> = videos.groupingBy { it.status }.eachCount()

    fun videosByKind(videos: List<CatalogVideo>): Map<VideoKind, Int> = videos.groupingBy { it.kind }.eachCount()

    fun topTags(
        videos: List<CatalogVideo>,
        limit: Int = 20,
    ): List<Pair<String, Int>> =
        videos
            .flatMap { it.tags }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key to it.value }

    fun staleDrafts(
        videos: List<CatalogVideo>,
        nowEpochSec: Long,
        thresholdDays: Long = 30,
    ): List<CatalogVideo> =
        videos
            .filter { it.isStaleDraft(nowEpochSec, thresholdDays) }
            .sortedBy { it.updatedAtEpochSec }

    fun averageDurationMs(videos: List<CatalogVideo>): Long =
        if (videos.isEmpty()) {
            0L
        } else {
            videos.sumOf { it.spec.durationMs } / videos.size
        }

    fun publishRate(videos: List<CatalogVideo>): Double {
        if (videos.isEmpty()) return 0.0
        val published = videos.count { it.status == VideoStatus.PUBLISHED }
        return published.toDouble() / videos.size
    }

    /** Linear storage growth forecast from daily snapshots. */
    fun forecastStorageBytes(
        snapshots: List<Pair<Long, Long>>,
        atEpochSec: Long,
    ): Long? {
        if (snapshots.size < 2) return null
        val sorted = snapshots.sortedBy { it.first }
        val first = sorted.first()
        val last = sorted.last()
        val elapsed = last.first - first.first
        if (elapsed <= 0) return null
        val ratePerSec = (last.second - first.second).toDouble() / elapsed
        val projected = last.second + ratePerSec * (atEpochSec - last.first)
        return projected.toLong().coerceAtLeast(0)
    }

    fun daysUntilStorageFull(
        currentBytes: Long,
        limitBytes: Long,
        growthBytesPerDay: Long,
    ): Long? {
        if (limitBytes < 0) return null
        if (currentBytes >= limitBytes) return 0L
        if (growthBytesPerDay <= 0) return null
        return (limitBytes - currentBytes) / growthBytesPerDay
    }

    data class TemplateUsageReport(
        val templateId: String,
        val name: String,
        val useCount: Int,
        val forkCount: Int,
        val averageRating: Double?,
    )

    fun templateUsage(templates: List<CatalogTemplate>): List<TemplateUsageReport> =
        templates
            .map {
                TemplateUsageReport(
                    it.id,
                    it.name,
                    it.useCount,
                    it.forkCount,
                    it.averageRating(),
                )
            }.sortedByDescending { it.useCount }

    fun unusedTemplates(
        templates: List<CatalogTemplate>,
        nowEpochSec: Long,
        thresholdDays: Long = 180,
    ): List<CatalogTemplate> =
        templates.filter {
            it.useCount == 0 &&
                nowEpochSec - it.createdAtEpochSec > thresholdDays * 86_400L &&
                it.status != TemplateStatus.ARCHIVED
        }
}
