package com.rotalex.videostudio.core.engine.factory

/** Saved view / smart collection: a named filter evaluated over videos. */
data class SmartFilter(
    val statuses: Set<VideoStatus> = emptySet(),
    val kinds: Set<VideoKind> = emptySet(),
    val tagsAll: Set<String> = emptySet(),
    val tagsAny: Set<String> = emptySet(),
    val projectId: String? = null,
    val ownerUserId: String? = null,
    val createdWithinDays: Long? = null,
    val minDurationMs: Long? = null,
    val maxDurationMs: Long? = null,
    val titleContains: String? = null,
    val hasTemplate: Boolean? = null,
) {
    fun matches(
        video: CatalogVideo,
        nowEpochSec: Long,
    ): Boolean {
        if (statuses.isNotEmpty() && video.status !in statuses) return false
        if (kinds.isNotEmpty() && video.kind !in kinds) return false
        if (tagsAll.isNotEmpty() && !video.tags.containsAll(tagsAll)) return false
        if (tagsAny.isNotEmpty() && video.tags.intersect(tagsAny).isEmpty()) return false
        if (projectId != null && video.projectId != projectId) return false
        if (ownerUserId != null && video.ownerUserId != ownerUserId) return false
        if (createdWithinDays != null &&
            nowEpochSec - video.createdAtEpochSec > createdWithinDays * 86_400L
        ) {
            return false
        }
        if (minDurationMs != null && video.spec.durationMs < minDurationMs) return false
        if (maxDurationMs != null && video.spec.durationMs > maxDurationMs) return false
        if (titleContains != null &&
            !video.title.contains(titleContains, ignoreCase = true)
        ) {
            return false
        }
        if (hasTemplate != null && (video.templateId != null) != hasTemplate) return false
        return true
    }

    fun apply(
        videos: List<CatalogVideo>,
        nowEpochSec: Long,
    ): List<CatalogVideo> =
        videos
            .filter { matches(it, nowEpochSec) }
            .sortedByDescending { it.updatedAtEpochSec }

    fun describe(): String {
        val parts = mutableListOf<String>()
        if (statuses.isNotEmpty()) parts += "status in ${statuses.joinToString()}"
        if (kinds.isNotEmpty()) parts += "kind in ${kinds.joinToString()}"
        if (tagsAll.isNotEmpty()) parts += "tags all ${tagsAll.joinToString()}"
        if (tagsAny.isNotEmpty()) parts += "tags any ${tagsAny.joinToString()}"
        if (createdWithinDays != null) parts += "created within ${createdWithinDays}d"
        if (titleContains != null) parts += "title contains '$titleContains'"
        return parts.joinToString("; ").ifEmpty { "all videos" }
    }
}

data class SavedView(
    val id: String,
    val accountId: String,
    val ownerUserId: String,
    val name: String,
    val filter: SmartFilter,
    val sort: SearchSort = SearchSort.NEWEST,
    val isShared: Boolean = false,
    val createdAtEpochSec: Long,
) {
    init {
        require(name.isNotBlank() && name.length <= 80) { "invalid view name" }
    }

    fun visibleTo(userId: String): Boolean = isShared || ownerUserId == userId
}

object BuiltInViews {
    fun all(
        accountId: String,
        userId: String,
        nowEpochSec: Long,
    ): List<SavedView> =
        listOf(
            SavedView(
                "view_drafts",
                accountId,
                userId,
                "Drafts",
                SmartFilter(statuses = setOf(VideoStatus.DRAFT)),
                createdAtEpochSec = nowEpochSec,
            ),
            SavedView(
                "view_review",
                accountId,
                userId,
                "Awaiting review",
                SmartFilter(statuses = setOf(VideoStatus.IN_REVIEW)),
                createdAtEpochSec = nowEpochSec,
            ),
            SavedView(
                "view_scheduled",
                accountId,
                userId,
                "Scheduled",
                SmartFilter(statuses = setOf(VideoStatus.SCHEDULED)),
                sort = SearchSort.OLDEST,
                createdAtEpochSec = nowEpochSec,
            ),
            SavedView(
                "view_published_30d",
                accountId,
                userId,
                "Published (30d)",
                SmartFilter(
                    statuses = setOf(VideoStatus.PUBLISHED),
                    createdWithinDays = 30,
                ),
                createdAtEpochSec = nowEpochSec,
            ),
            SavedView(
                "view_failed",
                accountId,
                userId,
                "Failed renders",
                SmartFilter(statuses = setOf(VideoStatus.FAILED)),
                createdAtEpochSec = nowEpochSec,
            ),
            SavedView(
                "view_mine",
                accountId,
                userId,
                "Mine",
                SmartFilter(ownerUserId = userId),
                createdAtEpochSec = nowEpochSec,
            ),
        )
}

/** Bulk operations with per-item outcomes; never half-applies silently. */
object BulkOperations {
    data class BulkResult<T>(
        val succeeded: List<T>,
        val failures: Map<String, String>,
    ) {
        val total: Int get() = succeeded.size + failures.size
        val allSucceeded: Boolean get() = failures.isEmpty()

        fun describe(): String =
            "${succeeded.size}/$total succeeded" +
                if (failures.isEmpty()) "" else ", failures: ${failures.keys}"
    }

    fun transitionVideos(
        service: CatalogService,
        accountId: String,
        actorUserId: String,
        videoIds: List<String>,
        target: VideoStatus,
        nowEpochSec: Long,
    ): BulkResult<CatalogVideo> {
        val succeeded = mutableListOf<CatalogVideo>()
        val failures = mutableMapOf<String, String>()
        for (videoId in videoIds) {
            try {
                succeeded +=
                    service.transitionVideo(
                        accountId,
                        actorUserId,
                        videoId,
                        target,
                        nowEpochSec,
                    )
            } catch (error: Exception) {
                failures[videoId] = error.message ?: error.javaClass.simpleName
            }
        }
        return BulkResult(succeeded, failures)
    }

    fun tagVideos(
        catalog: CatalogRepository,
        videoIds: List<String>,
        addTags: Set<String>,
        removeTags: Set<String>,
        nowEpochSec: Long,
    ): BulkResult<CatalogVideo> {
        val succeeded = mutableListOf<CatalogVideo>()
        val failures = mutableMapOf<String, String>()
        for (videoId in videoIds) {
            val video = catalog.video(videoId)
            if (video == null) {
                failures[videoId] = "video not found"
                continue
            }
            val newTags =
                (video.tags + addTags.map { TagRules.normalize(it) }) -
                    removeTags.map { TagRules.normalize(it) }.toSet()
            if (newTags.size > TagRules.MAX_TAGS_PER_RESOURCE) {
                failures[videoId] = "too many tags"
                continue
            }
            succeeded +=
                catalog.saveVideo(
                    video.copy(
                        tags = newTags,
                        updatedAtEpochSec = nowEpochSec,
                        revision = video.revision.next(),
                    ),
                )
        }
        return BulkResult(succeeded, failures)
    }

    fun moveVideosToProject(
        catalog: CatalogRepository,
        videoIds: List<String>,
        targetProjectId: String,
        nowEpochSec: Long,
    ): BulkResult<CatalogVideo> {
        val target =
            catalog.project(targetProjectId)
                ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "project not found")
        val succeeded = mutableListOf<CatalogVideo>()
        val failures = mutableMapOf<String, String>()
        for (videoId in videoIds) {
            val video = catalog.video(videoId)
            when {
                video == null -> failures[videoId] = "video not found"
                video.accountId != target.accountId ->
                    failures[videoId] = "video belongs to another account"
                video.projectId == targetProjectId -> succeeded += video
                else ->
                    succeeded +=
                        catalog.saveVideo(
                            video.copy(
                                projectId = targetProjectId,
                                updatedAtEpochSec = nowEpochSec,
                                revision = video.revision.next(),
                            ),
                        )
            }
        }
        return BulkResult(succeeded, failures)
    }
}

/** Naming conventions and near-duplicate detection for catalog hygiene. */
object NamingAndDuplicates {
    data class NamingProblem(
        val resourceId: String,
        val problem: String,
    )

    fun checkVideoNames(videos: List<CatalogVideo>): List<NamingProblem> {
        val problems = mutableListOf<NamingProblem>()
        for (video in videos) {
            if (video.title != video.title.trim()) {
                problems += NamingProblem(video.id, "title has surrounding whitespace")
            }
            if (video.title == video.title.uppercase() && video.title.length > 8) {
                problems += NamingProblem(video.id, "title is all caps")
            }
            if (video.title.endsWith(".mp4", ignoreCase = true)) {
                problems += NamingProblem(video.id, "title looks like a file name")
            }
            if (Regex("^(untitled|sin título|video ?\\d*)$", RegexOption.IGNORE_CASE)
                    .matches(video.title.trim())
            ) {
                problems += NamingProblem(video.id, "placeholder title")
            }
        }
        return problems
    }

    data class DuplicatePair(
        val firstId: String,
        val secondId: String,
        val similarity: Double,
    )

    fun nearDuplicateVideos(
        videos: List<CatalogVideo>,
        threshold: Double = 0.85,
    ): List<DuplicatePair> {
        val pairs = mutableListOf<DuplicatePair>()
        for (i in videos.indices) {
            for (j in i + 1 until videos.size) {
                val similarity =
                    TextRules.similarity(
                        videos[i].title,
                        videos[j].title,
                    )
                if (similarity >= threshold) {
                    pairs += DuplicatePair(videos[i].id, videos[j].id, similarity)
                }
            }
        }
        return pairs.sortedByDescending { it.similarity }
    }

    /** Suggests the next name in a numbered series: "Tip 3" -> "Tip 4". */
    fun nextInSeries(
        existingTitles: List<String>,
        baseTitle: String,
    ): String {
        val pattern = Regex("^" + Regex.escape(baseTitle) + "\\s*(\\d+)$")
        val maxNumber =
            existingTitles
                .mapNotNull { title ->
                    pattern
                        .matchEntire(title.trim())
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull()
                }.maxOrNull() ?: 0
        return if (baseTitle in existingTitles || maxNumber > 0) {
            "$baseTitle ${maxNumber + 1}"
        } else {
            baseTitle
        }
    }

    fun uniqueTitle(
        desired: String,
        existingTitles: Set<String>,
    ): String {
        if (desired !in existingTitles) return desired
        var suffix = 2
        while ("$desired ($suffix)" in existingTitles) suffix += 1
        return "$desired ($suffix)"
    }
}
