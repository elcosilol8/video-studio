package com.rotalex.videostudio.core.engine.collab

/**
 * Co-review session analytics: overlapping presence intervals, who reviewed
 * together, and coverage of the timeline by reviewer attention.
 */

data class PresenceInterval(
    val userId: UserId,
    val videoId: VideoId,
    val joinedAtMicros: Long,
    val leftAtMicros: Long,
) {
    init {
        require(leftAtMicros >= joinedAtMicros) { "interval inverted" }
    }

    val durationMicros: Long get() = leftAtMicros - joinedAtMicros

    fun overlaps(other: PresenceInterval): Boolean =
        videoId == other.videoId &&
            joinedAtMicros < other.leftAtMicros &&
            other.joinedAtMicros < leftAtMicros

    fun overlapMicros(other: PresenceInterval): Long {
        if (!overlaps(other)) return 0
        return minOf(leftAtMicros, other.leftAtMicros) -
            maxOf(joinedAtMicros, other.joinedAtMicros)
    }
}

object CoReviewAnalytics {
    /** Total time each pair of users was present together. */
    fun coPresence(intervals: List<PresenceInterval>): Map<Pair<UserId, UserId>, Long> {
        val totals = mutableMapOf<Pair<UserId, UserId>, Long>()
        for (i in intervals.indices) {
            for (j in i + 1 until intervals.size) {
                val a = intervals[i]
                val b = intervals[j]
                if (a.userId == b.userId) continue
                val overlap = a.overlapMicros(b)
                if (overlap <= 0) continue
                val key =
                    if (a.userId.value < b.userId.value) {
                        a.userId to b.userId
                    } else {
                        b.userId to a.userId
                    }
                totals[key] = (totals[key] ?: 0) + overlap
            }
        }
        return totals
    }

    fun totalPresenceByUser(intervals: List<PresenceInterval>): Map<UserId, Long> =
        intervals
            .groupBy { it.userId }
            .mapValues { (_, userIntervals) -> userIntervals.sumOf { it.durationMicros } }

    /** Peak simultaneous viewers and when it first happened. */
    data class Peak(
        val viewers: Int,
        val atMicros: Long,
    )

    fun peakConcurrency(intervals: List<PresenceInterval>): Peak {
        if (intervals.isEmpty()) return Peak(0, 0)
        val events = mutableListOf<Pair<Long, Int>>()
        for (interval in intervals) {
            events.add(interval.joinedAtMicros to 1)
            events.add(interval.leftAtMicros to -1)
        }
        // Leaves before joins at the same instant.
        val sorted = events.sortedWith(compareBy({ it.first }, { it.second }))
        var current = 0
        var peak = Peak(0, sorted.first().first)
        for ((at, delta) in sorted) {
            current += delta
            if (current > peak.viewers) peak = Peak(current, at)
        }
        return peak
    }

    /**
     * Timeline attention coverage: frames covered by at least one thread
     * anchor or cursor visit, as permille of the timeline.
     */
    fun attentionCoveragePermille(
        threads: List<CommentThread>,
        cursorFrames: List<Long>,
        timelineFrames: Long,
    ): Int {
        require(timelineFrames > 0) { "timelineFrames must be positive" }
        val ranges =
            threads.mapNotNull { it.anchor.range } +
                cursorFrames.map { FrameRange.single(it.coerceIn(0, timelineFrames - 1)) }
        val covered =
            FrameRange
                .coveredFrames(ranges)
                .coerceAtMost(timelineFrames)
        return (covered * 1000 / timelineFrames).toInt()
    }

    /** Unreviewed spans: timeline ranges with no thread anchor nearby. */
    fun unreviewedSpans(
        threads: List<CommentThread>,
        timelineFrames: Long,
        minSpanFrames: Long,
    ): List<FrameRange> {
        require(timelineFrames > 0 && minSpanFrames > 0) { "invalid span inputs" }
        val covered = FrameRange.mergeAll(threads.mapNotNull { it.anchor.range })
        val spans = mutableListOf<FrameRange>()
        var cursor = 0L
        for (range in covered) {
            if (range.start > cursor) {
                val span = FrameRange(cursor, range.start - 1)
                if (span.lengthFrames >= minSpanFrames) spans.add(span)
            }
            cursor = maxOf(cursor, range.endInclusive + 1)
        }
        if (cursor < timelineFrames) {
            val span = FrameRange(cursor, timelineFrames - 1)
            if (span.lengthFrames >= minSpanFrames) spans.add(span)
        }
        return spans
    }
}
