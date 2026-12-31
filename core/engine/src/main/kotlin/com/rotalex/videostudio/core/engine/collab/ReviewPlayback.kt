package com.rotalex.videostudio.core.engine.collab

/**
 * Review playback model: markers on the timeline, a playlist that jumps
 * between unresolved threads, and chapter generation from scenes/rounds.
 * Pure model; the player UI consumes it.
 */

data class TimelineMarker(
    val frame: Long,
    val threadIds: List<ThreadId>,
    val highestKind: CommentKind,
    val hasBlocker: Boolean,
    val openCount: Int,
    val resolvedCount: Int,
)

object MarkerBuilder {
    /**
     * Clusters threads whose anchors start within [clusterWindowFrames]
     * into single markers, so dense feedback stays readable.
     */
    fun build(
        threads: List<CommentThread>,
        clusterWindowFrames: Long = 0,
    ): List<TimelineMarker> {
        require(clusterWindowFrames >= 0) { "cluster window must not be negative" }
        val timed =
            threads
                .filter { it.anchor.range != null && it.status != ThreadStatus.DELETED }
                .sortedWith(compareBy({ it.anchor.range!!.start }, { it.id.value }))
        if (timed.isEmpty()) return emptyList()
        val clusters = mutableListOf<MutableList<CommentThread>>()
        for (thread in timed) {
            val last = clusters.lastOrNull()
            val lastFrame =
                last
                    ?.first()
                    ?.anchor
                    ?.range
                    ?.start
            if (last != null &&
                lastFrame != null &&
                thread.anchor.range!!.start - lastFrame <= clusterWindowFrames
            ) {
                last.add(thread)
            } else {
                clusters.add(mutableListOf(thread))
            }
        }
        return clusters.map { cluster ->
            TimelineMarker(
                frame =
                    cluster
                        .first()
                        .anchor.range!!
                        .start,
                threadIds = cluster.map { it.id },
                highestKind = cluster.maxByOrNull { it.kind.ordinal }!!.kind,
                hasBlocker = cluster.any { it.kind == CommentKind.BLOCKER && it.status.isActive },
                openCount = cluster.count { it.status.isActive },
                resolvedCount = cluster.count { it.status == ThreadStatus.RESOLVED },
            )
        }
    }

    fun markerAt(
        markers: List<TimelineMarker>,
        frame: Long,
        toleranceFrames: Long,
    ): TimelineMarker? =
        markers
            .filter { kotlin.math.abs(it.frame - frame) <= toleranceFrames }
            .minByOrNull { kotlin.math.abs(it.frame - frame) }

    fun nextMarker(
        markers: List<TimelineMarker>,
        afterFrame: Long,
    ): TimelineMarker? = markers.filter { it.frame > afterFrame }.minByOrNull { it.frame }

    fun previousMarker(
        markers: List<TimelineMarker>,
        beforeFrame: Long,
    ): TimelineMarker? = markers.filter { it.frame < beforeFrame }.maxByOrNull { it.frame }
}

/** Ordered jump list through unresolved feedback. */
class ReviewPlaylist(
    threads: List<CommentThread>,
    nowMicros: Long = 0L,
) {
    private val items: List<CommentThread> =
        threads
            .filter { it.status.isActive && it.anchor.range != null }
            .sortedWith(compareBy({ it.anchor.range!!.start }, { it.id.value }))
    private var index: Int = -1

    val size: Int get() = items.size

    fun current(): CommentThread? = items.getOrNull(index)

    fun position(): Int = index

    fun next(): CommentThread? {
        if (index + 1 >= items.size) return null
        index++
        return items[index]
    }

    fun previous(): CommentThread? {
        if (index - 1 < 0) return null
        index--
        return items[index]
    }

    fun jumpTo(threadId: ThreadId): CommentThread? {
        val found = items.indexOfFirst { it.id == threadId }
        if (found < 0) return null
        index = found
        return items[index]
    }

    /** First item at or after [frame]; wraps to the start if none. */
    fun seek(frame: Long): CommentThread? {
        if (items.isEmpty()) return null
        val found = items.indexOfFirst { it.anchor.range!!.start >= frame }
        index = if (found < 0) 0 else found
        return items[index]
    }

    fun remaining(): Int = (items.size - index - 1).coerceAtLeast(0)

    fun progressPermille(): Int = if (items.isEmpty()) 1000 else (index + 1).coerceAtLeast(0) * 1000 / items.size

    fun frames(): List<Long> = items.map { it.anchor.range!!.start }

    fun blockersFirst(): List<CommentThread> =
        items.sortedWith(
            compareByDescending<CommentThread> { it.kind == CommentKind.BLOCKER }
                .thenBy { it.anchor.range!!.start },
        )
}

data class Chapter(
    val title: String,
    val startFrame: Long,
    val endFrame: Long,
    val threadCount: Int,
)

object ChapterBuilder {
    /**
     * Chapters from scene anchors; threads count into the chapter whose
     * range contains their anchor start. Scenes without ranges are skipped.
     */
    fun fromScenes(threads: List<CommentThread>): List<Chapter> {
        val scenes =
            threads
                .mapNotNull { thread ->
                    (thread.anchor as? Anchor.SceneAnchor)?.let { scene ->
                        scene.range?.let { scene.sceneId to it }
                    }
                }.distinctBy { it.first }
                .sortedBy { it.second.start }
        return scenes.map { (sceneId, range) ->
            Chapter(
                title = sceneId,
                startFrame = range.start,
                endFrame = range.endInclusive,
                threadCount =
                    threads.count { thread ->
                        thread.anchor.range
                            ?.start
                            ?.let { it in range } == true
                    },
            )
        }
    }

    /** Equal-length chapters for long videos without scene structure. */
    fun equalChapters(
        timelineFrames: Long,
        chapterFrames: Long,
        threads: List<CommentThread>,
    ): List<Chapter> {
        require(timelineFrames > 0 && chapterFrames > 0) { "frames must be positive" }
        val chapters = mutableListOf<Chapter>()
        var start = 0L
        var number = 1
        while (start < timelineFrames) {
            val end = minOf(timelineFrames - 1, start + chapterFrames - 1)
            chapters.add(
                Chapter(
                    title = "Chapter $number",
                    startFrame = start,
                    endFrame = end,
                    threadCount =
                        threads.count { thread ->
                            thread.anchor.range
                                ?.start
                                ?.let { it in start..end } == true
                        },
                ),
            )
            start = end + 1
            number++
        }
        return chapters
    }
}

/** Playback ranges to review: unresolved anchors padded with context. */
object ReviewRanges {
    fun paddedRanges(
        threads: List<CommentThread>,
        contextFrames: Long,
        timelineFrames: Long,
    ): List<FrameRange> {
        require(contextFrames >= 0 && timelineFrames > 0) { "invalid padding inputs" }
        val bounds = FrameRange(0, timelineFrames - 1)
        val ranges =
            threads
                .filter { it.status.isActive }
                .mapNotNull { it.anchor.range }
                .mapNotNull { it.expand(contextFrames, contextFrames).clampTo(bounds) }
        return FrameRange.mergeAll(ranges)
    }

    fun totalReviewFrames(
        threads: List<CommentThread>,
        contextFrames: Long,
        timelineFrames: Long,
    ): Long = paddedRanges(threads, contextFrames, timelineFrames).sumOf { it.lengthFrames }
}
