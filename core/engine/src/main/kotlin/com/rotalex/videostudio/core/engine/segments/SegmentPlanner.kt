package com.rotalex.videostudio.core.engine.segments

/**
 * GOP-aligned segment planning (idea 54).
 *
 * A timeline is cut into independently encoded segments whose boundaries sit
 * on GOP boundaries (default GOP = 60 frames). Every segment therefore starts
 * with a keyframe, can be encoded/cached/replaced alone, and the final file
 * is a stream-copy concatenation. Planning is pure: same input, same plan.
 */

/** Frame rate as an exact rational; never a float in identity math. */
public data class FrameRate(
    public val numerator: Int,
    public val denominator: Int,
) {
    init {
        require(numerator > 0) { "fps numerator must be positive" }
        require(denominator > 0) { "fps denominator must be positive" }
    }

    /** Frames per second as a double, for display/estimation only. */
    public val fps: Double get() = numerator.toDouble() / denominator.toDouble()

    /** Duration of [frames] frames in microseconds, rounded half-up. */
    public fun microsForFrames(frames: Long): Long {
        require(frames >= 0L) { "frames must not be negative" }
        return (frames * 1_000_000L * denominator + numerator / 2) / numerator
    }

    /** Frame index containing [micros], floor semantics. */
    public fun frameAtMicros(micros: Long): Long {
        require(micros >= 0L) { "micros must not be negative" }
        return micros * numerator / (1_000_000L * denominator)
    }

    public companion object {
        public val FPS_24: FrameRate = FrameRate(24, 1)
        public val FPS_25: FrameRate = FrameRate(25, 1)
        public val FPS_30: FrameRate = FrameRate(30, 1)
        public val FPS_50: FrameRate = FrameRate(50, 1)
        public val FPS_60: FrameRate = FrameRate(60, 1)
        public val FPS_23_976: FrameRate = FrameRate(24000, 1001)
        public val FPS_29_97: FrameRate = FrameRate(30000, 1001)
        public val FPS_59_94: FrameRate = FrameRate(60000, 1001)
    }
}

/** Half-open frame range [startFrame, endFrameExclusive). */
public data class FrameRange(
    public val startFrame: Long,
    public val endFrameExclusive: Long,
) {
    init {
        require(startFrame >= 0L) { "startFrame must not be negative" }
        require(endFrameExclusive >= startFrame) { "end before start" }
    }

    /** Number of frames in the range. */
    public val frameCount: Long get() = endFrameExclusive - startFrame

    /** True when the range contains no frame. */
    public val isEmpty: Boolean get() = frameCount == 0L

    /** True when [frame] lies inside the range. */
    public fun contains(frame: Long): Boolean = frame >= startFrame && frame < endFrameExclusive

    /** True when the two ranges share at least one frame. */
    public fun overlaps(other: FrameRange): Boolean = startFrame < other.endFrameExclusive && other.startFrame < endFrameExclusive

    /** Intersection, or null when disjoint. */
    public fun intersect(other: FrameRange): FrameRange? {
        val s = maxOf(startFrame, other.startFrame)
        val e = minOf(endFrameExclusive, other.endFrameExclusive)
        return if (e > s) FrameRange(s, e) else null
    }

    /** Smallest range covering both; requires adjacency or overlap. */
    public fun union(other: FrameRange): FrameRange {
        require(overlaps(other) || endFrameExclusive == other.startFrame || other.endFrameExclusive == startFrame) {
            "cannot union disjoint ranges"
        }
        return FrameRange(minOf(startFrame, other.startFrame), maxOf(endFrameExclusive, other.endFrameExclusive))
    }

    /** Range shifted by [delta] frames. */
    public fun shifted(delta: Long): FrameRange = FrameRange(startFrame + delta, endFrameExclusive + delta)
}

/** Why a segment boundary exists; recorded for diagnostics and invalidation. */
public enum class BoundaryReason {
    TIMELINE_START,
    GOP_GRID,
    SCENE_CUT,
    MAX_SEGMENT_LENGTH,
    TIMELINE_END,
    MANUAL_MARKER,
}

/** One planned segment: GOP-aligned, independently encodable. */
public data class PlannedSegment(
    public val index: Int,
    public val range: FrameRange,
    public val startReason: BoundaryReason,
    public val endReason: BoundaryReason,
) {
    init {
        require(index >= 0) { "index must not be negative" }
    }

    /** Number of frames in this segment. */
    public val frameCount: Long get() = range.frameCount

    /** Whole GOPs fully inside this segment for [gopSize]. */
    public fun wholeGops(gopSize: Int): Long {
        require(gopSize > 0) { "gopSize must be positive" }
        return frameCount / gopSize
    }

    /** True when the segment starts exactly on the GOP grid. */
    public fun startsOnGopGrid(gopSize: Int): Boolean {
        require(gopSize > 0) { "gopSize must be positive" }
        return range.startFrame % gopSize == 0L
    }
}

/** Planner knobs. Defaults implement the idea-54 contract: GOP 60. */
public data class SegmentPlannerConfig(
    public val gopSize: Int = DEFAULT_GOP_SIZE,
    public val gopsPerSegment: Int = 5,
    public val minSegmentFrames: Long = 60L,
    public val maxSegmentFrames: Long = 1800L,
    public val snapSceneCutsToGop: Boolean = true,
    public val allowShortTail: Boolean = true,
) {
    init {
        require(gopSize > 0) { "gopSize must be positive" }
        require(gopsPerSegment > 0) { "gopsPerSegment must be positive" }
        require(minSegmentFrames > 0L) { "minSegmentFrames must be positive" }
        require(maxSegmentFrames >= minSegmentFrames) { "maxSegmentFrames below minSegmentFrames" }
        require(maxSegmentFrames % gopSize == 0L) { "maxSegmentFrames must be GOP-aligned" }
    }

    /** Nominal segment length in frames before scene-cut adjustments. */
    public val nominalSegmentFrames: Long get() = gopSize.toLong() * gopsPerSegment

    public companion object {
        /** Idea-54 GOP length: 60 frames (2 s at 30 fps, 1 s at 60 fps). */
        public const val DEFAULT_GOP_SIZE: Int = 60
    }
}

/** A complete, validated segment plan for one timeline. */
public data class SegmentPlan(
    public val totalFrames: Long,
    public val frameRate: FrameRate,
    public val config: SegmentPlannerConfig,
    public val segments: List<PlannedSegment>,
) {
    init {
        require(totalFrames >= 0L) { "totalFrames must not be negative" }
        var cursor = 0L
        for ((i, segment) in segments.withIndex()) {
            require(segment.index == i) { "segment indexes must be sequential" }
            require(segment.range.startFrame == cursor) { "segments must be contiguous, gap at $i" }
            require(!segment.range.isEmpty) { "empty segment at $i" }
            cursor = segment.range.endFrameExclusive
        }
        require(cursor == totalFrames) { "plan covers $cursor of $totalFrames frames" }
    }

    /** Number of segments. */
    public val segmentCount: Int get() = segments.size

    /** Total duration in microseconds. */
    public val durationMicros: Long get() = frameRate.microsForFrames(totalFrames)

    /** Segment containing [frame], or null outside the timeline. */
    public fun segmentAt(frame: Long): PlannedSegment? {
        if (frame < 0L || frame >= totalFrames) return null
        var lo = 0
        var hi = segments.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val segment = segments[mid]
            when {
                frame < segment.range.startFrame -> hi = mid - 1
                frame >= segment.range.endFrameExclusive -> lo = mid + 1
                else -> return segment
            }
        }
        return null
    }

    /** Segments overlapping [range], in timeline order. */
    public fun segmentsOverlapping(range: FrameRange): List<PlannedSegment> = segments.filter { it.range.overlaps(range) }

    /** Shortest/longest segment frame counts, for balance diagnostics. */
    public fun frameCountSpread(): Long {
        if (segments.isEmpty()) return 0L
        return segments.maxOf { it.frameCount } - segments.minOf { it.frameCount }
    }

    /** True when every interior boundary sits on the GOP grid. */
    public fun isFullyGopAligned(): Boolean =
        segments.all { it.startsOnGopGrid(config.gopSize) } &&
            segments.dropLast(1).all { it.range.endFrameExclusive % config.gopSize == 0L }
}

/** Pure GOP-aligned segment planner. */
public object SegmentPlanner {
    /** Smallest GOP-grid frame >= [frame]. */
    public fun alignUp(
        frame: Long,
        gopSize: Int,
    ): Long {
        require(frame >= 0L && gopSize > 0) { "invalid alignUp input" }
        val remainder = frame % gopSize
        return if (remainder == 0L) frame else frame + (gopSize - remainder)
    }

    /** Largest GOP-grid frame <= [frame]. */
    public fun alignDown(
        frame: Long,
        gopSize: Int,
    ): Long {
        require(frame >= 0L && gopSize > 0) { "invalid alignDown input" }
        return frame - frame % gopSize
    }

    /** Nearest GOP-grid frame; ties round up so a cut never moves earlier into the previous scene. */
    public fun alignNearest(
        frame: Long,
        gopSize: Int,
    ): Long {
        val down = alignDown(frame, gopSize)
        val up = alignUp(frame, gopSize)
        return if (frame - down < up - frame) down else up
    }

    /**
     * Plans [totalFrames] frames. [sceneCuts] and [manualMarkers] are frame
     * indexes where a boundary is desirable; they are snapped to the GOP grid
     * (when configured), filtered by min/max length, and merged with the
     * regular grid so no segment exceeds the configured maximum.
     */
    public fun plan(
        totalFrames: Long,
        frameRate: FrameRate,
        config: SegmentPlannerConfig = SegmentPlannerConfig(),
        sceneCuts: List<Long> = emptyList(),
        manualMarkers: List<Long> = emptyList(),
    ): SegmentPlan {
        require(totalFrames >= 0L) { "totalFrames must not be negative" }
        if (totalFrames == 0L) return SegmentPlan(0L, frameRate, config, emptyList())
        val reasons = sortedMapOf<Long, BoundaryReason>()
        reasons[0L] = BoundaryReason.TIMELINE_START
        for (cut in sceneCuts) {
            if (cut <= 0L || cut >= totalFrames) continue
            val snapped = if (config.snapSceneCutsToGop) alignNearest(cut, config.gopSize) else cut
            if (snapped in 1 until totalFrames) reasons.putIfAbsent(snapped, BoundaryReason.SCENE_CUT)
        }
        for (marker in manualMarkers) {
            if (marker <= 0L || marker >= totalFrames) continue
            val snapped = alignNearest(marker, config.gopSize)
            if (snapped in 1 until totalFrames) reasons[snapped] = BoundaryReason.MANUAL_MARKER
        }
        // Regular grid fills any stretch longer than the nominal length.
        var grid = config.nominalSegmentFrames
        while (grid < totalFrames) {
            reasons.putIfAbsent(grid, BoundaryReason.GOP_GRID)
            grid += config.nominalSegmentFrames
        }
        // Enforce max length by inserting grid boundaries inside long stretches.
        val withMax = sortedMapOf<Long, BoundaryReason>()
        var previous = 0L
        for ((boundary, reason) in reasons) {
            var cursor = previous
            while (boundary - cursor > config.maxSegmentFrames) {
                cursor += config.maxSegmentFrames
                if (cursor < totalFrames) withMax[cursor] = BoundaryReason.MAX_SEGMENT_LENGTH
            }
            withMax[boundary] = reason
            previous = boundary
        }
        var tailCursor = previous
        while (totalFrames - tailCursor > config.maxSegmentFrames) {
            tailCursor += config.maxSegmentFrames
            withMax[tailCursor] = BoundaryReason.MAX_SEGMENT_LENGTH
        }
        // Enforce min length: drop boundaries that create a too-short segment,
        // except manual markers, which the user placed deliberately.
        val kept = mutableListOf<Pair<Long, BoundaryReason>>()
        var lastKept = 0L
        for ((boundary, reason) in withMax) {
            if (boundary == 0L) {
                kept.add(boundary to reason)
                continue
            }
            val tooShort = boundary - lastKept < config.minSegmentFrames
            val tailTooShort = totalFrames - boundary in 1 until config.minSegmentFrames && !config.allowShortTail
            if ((tooShort || tailTooShort) && reason != BoundaryReason.MANUAL_MARKER) continue
            kept.add(boundary to reason)
            lastKept = boundary
        }
        val segments = mutableListOf<PlannedSegment>()
        for (i in kept.indices) {
            val start = kept[i].first
            val end = if (i + 1 < kept.size) kept[i + 1].first else totalFrames
            if (end <= start) continue
            val endReason = if (i + 1 < kept.size) kept[i + 1].second else BoundaryReason.TIMELINE_END
            segments.add(PlannedSegment(segments.size, FrameRange(start, end), kept[i].second, endReason))
        }
        return SegmentPlan(totalFrames, frameRate, config, segments)
    }

    /**
     * Re-plans only the tail from [fromFrame] (GOP-aligned), keeping earlier
     * boundaries identical so their CAS entries stay valid after an edit that
     * changes the total length (for example an appended scene).
     */
    public fun replanTail(
        previous: SegmentPlan,
        newTotalFrames: Long,
        fromFrame: Long,
        sceneCuts: List<Long> = emptyList(),
    ): SegmentPlan {
        require(newTotalFrames >= 0L) { "newTotalFrames must not be negative" }
        val alignedFrom = alignDown(fromFrame.coerceIn(0L, minOf(previous.totalFrames, newTotalFrames)), previous.config.gopSize)
        val head = previous.segments.filter { it.range.endFrameExclusive <= alignedFrom }
        val headEnd = head.lastOrNull()?.range?.endFrameExclusive ?: 0L
        if (headEnd >= newTotalFrames) {
            val trimmed =
                head.filter { it.range.startFrame < newTotalFrames }.mapIndexed { i, s ->
                    if (s.range.endFrameExclusive <= newTotalFrames) {
                        s.copy(index = i)
                    } else {
                        s.copy(index = i, range = FrameRange(s.range.startFrame, newTotalFrames), endReason = BoundaryReason.TIMELINE_END)
                    }
                }
            return SegmentPlan(newTotalFrames, previous.frameRate, previous.config, trimmed)
        }
        val tailPlan =
            plan(
                totalFrames = newTotalFrames - headEnd,
                frameRate = previous.frameRate,
                config = previous.config,
                sceneCuts = sceneCuts.map { it - headEnd }.filter { it > 0L },
            )
        val tail =
            tailPlan.segments.map { segment ->
                segment.copy(
                    index = head.size + segment.index,
                    range = segment.range.shifted(headEnd),
                    startReason = if (segment.index == 0 && head.isNotEmpty()) BoundaryReason.GOP_GRID else segment.startReason,
                )
            }
        return SegmentPlan(newTotalFrames, previous.frameRate, previous.config, head + tail)
    }

    /** Splits one segment at the GOP boundary nearest [atFrame]; null when impossible. */
    public fun splitSegment(
        plan: SegmentPlan,
        segmentIndex: Int,
        atFrame: Long,
    ): SegmentPlan? {
        val segment = plan.segments.getOrNull(segmentIndex) ?: return null
        val cut = alignNearest(atFrame, plan.config.gopSize)
        if (cut <= segment.range.startFrame || cut >= segment.range.endFrameExclusive) return null
        val rebuilt = mutableListOf<PlannedSegment>()
        for (s in plan.segments) {
            if (s.index != segmentIndex) {
                rebuilt.add(s.copy(index = rebuilt.size))
                continue
            }
            rebuilt.add(PlannedSegment(rebuilt.size, FrameRange(s.range.startFrame, cut), s.startReason, BoundaryReason.MANUAL_MARKER))
            rebuilt.add(PlannedSegment(rebuilt.size, FrameRange(cut, s.range.endFrameExclusive), BoundaryReason.MANUAL_MARKER, s.endReason))
        }
        return SegmentPlan(plan.totalFrames, plan.frameRate, plan.config, rebuilt)
    }

    /** Merges [count] consecutive segments starting at [segmentIndex]. */
    public fun mergeSegments(
        plan: SegmentPlan,
        segmentIndex: Int,
        count: Int,
    ): SegmentPlan {
        require(count >= 2) { "merge needs at least two segments" }
        require(segmentIndex >= 0 && segmentIndex + count <= plan.segments.size) { "merge range out of bounds" }
        val group = plan.segments.subList(segmentIndex, segmentIndex + count)
        require(group.sumOf { it.frameCount } <= plan.config.maxSegmentFrames) { "merged segment exceeds max length" }
        val rebuilt = mutableListOf<PlannedSegment>()
        var i = 0
        while (i < plan.segments.size) {
            if (i == segmentIndex) {
                rebuilt.add(
                    PlannedSegment(
                        rebuilt.size,
                        FrameRange(group.first().range.startFrame, group.last().range.endFrameExclusive),
                        group.first().startReason,
                        group.last().endReason,
                    ),
                )
                i += count
            } else {
                rebuilt.add(plan.segments[i].copy(index = rebuilt.size))
                i++
            }
        }
        return SegmentPlan(plan.totalFrames, plan.frameRate, plan.config, rebuilt)
    }
}
