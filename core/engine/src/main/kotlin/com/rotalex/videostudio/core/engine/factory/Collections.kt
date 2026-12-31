package com.rotalex.videostudio.core.engine.factory

enum class CollectionKind { PLAYLIST, SERIES, CAMPAIGN, SEASON, ARCHIVE_SET }

data class CollectionItem(
    val videoId: String,
    val position: Int,
    val addedAtEpochSec: Long,
    val note: String = "",
)

data class VideoCollection(
    val id: String,
    val accountId: String,
    val name: String,
    val slug: String,
    val kind: CollectionKind = CollectionKind.PLAYLIST,
    val description: String = "",
    val items: List<CollectionItem> = emptyList(),
    val coverAssetId: String? = null,
    val isPublic: Boolean = false,
    val ownerUserId: String,
    val createdAtEpochSec: Long,
    val updatedAtEpochSec: Long,
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.COLLECTION)) { "malformed collection id" }
        require(name.isNotBlank() && name.length <= 120) { "invalid collection name" }
        require(items.map { it.videoId }.distinct().size == items.size) {
            "duplicate video in collection"
        }
        require(items.map { it.position }.distinct().size == items.size) {
            "duplicate position in collection"
        }
    }

    val size: Int get() = items.size

    fun orderedItems(): List<CollectionItem> = items.sortedBy { it.position }

    fun videoIds(): List<String> = orderedItems().map { it.videoId }

    fun contains(videoId: String): Boolean = items.any { it.videoId == videoId }

    private fun renumber(items: List<CollectionItem>): List<CollectionItem> =
        items.mapIndexed { index, item -> item.copy(position = index) }

    fun add(
        videoId: String,
        nowEpochSec: Long,
        atPosition: Int? = null,
    ): VideoCollection {
        require(!contains(videoId)) { "video already in collection" }
        val ordered = orderedItems().toMutableList()
        val item = CollectionItem(videoId, ordered.size, nowEpochSec)
        if (atPosition == null) {
            ordered += item
        } else {
            require(atPosition in 0..ordered.size) { "position out of range" }
            ordered.add(atPosition, item)
        }
        return copy(
            items = renumber(ordered),
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )
    }

    fun remove(
        videoId: String,
        nowEpochSec: Long,
    ): VideoCollection {
        require(contains(videoId)) { "video not in collection" }
        return copy(
            items = renumber(orderedItems().filter { it.videoId != videoId }),
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )
    }

    fun move(
        videoId: String,
        toPosition: Int,
        nowEpochSec: Long,
    ): VideoCollection {
        val ordered = orderedItems().toMutableList()
        val from = ordered.indexOfFirst { it.videoId == videoId }
        require(from >= 0) { "video not in collection" }
        require(toPosition in ordered.indices) { "position out of range" }
        val item = ordered.removeAt(from)
        ordered.add(toPosition, item)
        return copy(
            items = renumber(ordered),
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )
    }

    fun reorder(
        videoIds: List<String>,
        nowEpochSec: Long,
    ): VideoCollection {
        require(videoIds.toSet() == videoIds().toSet() && videoIds.size == size) {
            "reorder must list every video exactly once"
        }
        val byId = items.associateBy { it.videoId }
        return copy(
            items =
                videoIds.mapIndexed { index, videoId ->
                    byId.getValue(videoId).copy(position = index)
                },
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )
    }

    fun shuffle(
        seed: Long,
        nowEpochSec: Long,
    ): VideoCollection {
        val shuffled = SeededRandom(seed).shuffled(videoIds())
        return reorder(shuffled, nowEpochSec)
    }

    fun nextAfter(videoId: String): String? {
        val ordered = videoIds()
        val index = ordered.indexOf(videoId)
        return if (index in 0 until ordered.lastIndex) ordered[index + 1] else null
    }

    fun previousBefore(videoId: String): String? {
        val ordered = videoIds()
        val index = ordered.indexOf(videoId)
        return if (index > 0) ordered[index - 1] else null
    }

    fun progress(watchedVideoIds: Set<String>): Double =
        if (size == 0) {
            0.0
        } else {
            videoIds().count { it in watchedVideoIds }.toDouble() / size
        }

    fun totalDurationMs(videosById: Map<String, CatalogVideo>): Long = videoIds().sumOf { videosById[it]?.spec?.durationMs ?: 0L }
}

/** Series scheduling: episode N publishes on a cadence from a start date. */
object SeriesScheduler {
    data class EpisodeSlot(
        val videoId: String,
        val episodeNumber: Int,
        val publishAtEpochSec: Long,
    )

    fun schedule(
        collection: VideoCollection,
        firstPublishAtEpochSec: Long,
        cadenceDays: Int,
        skipWeekends: Boolean = false,
    ): List<EpisodeSlot> {
        require(cadenceDays >= 1) { "cadence must be at least daily" }
        val slots = mutableListOf<EpisodeSlot>()
        var cursor = firstPublishAtEpochSec
        for ((index, videoId) in collection.videoIds().withIndex()) {
            if (index > 0) {
                cursor += cadenceDays * 86_400L
                if (skipWeekends) {
                    var date = FactoryTime.fromEpochSec(cursor).date
                    while (date.isWeekend()) {
                        cursor += 86_400L
                        date = FactoryTime.fromEpochSec(cursor).date
                    }
                }
            }
            slots += EpisodeSlot(videoId, index + 1, cursor)
        }
        return slots
    }

    fun conflicts(
        slots: List<EpisodeSlot>,
        existingPublishTimes: List<Long>,
        minGapSec: Long = 3_600,
    ): List<EpisodeSlot> =
        slots.filter { slot ->
            existingPublishTimes.any {
                kotlin.math.abs(it - slot.publishAtEpochSec) < minGapSec
            }
        }
}
