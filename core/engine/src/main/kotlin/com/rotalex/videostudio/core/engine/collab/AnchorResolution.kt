package com.rotalex.videostudio.core.engine.collab

/**
 * Anchor remapping across timeline edits. When an editor inserts, deletes,
 * trims or retimes material, review comments must follow their content or be
 * declared orphaned — never silently point at the wrong frame.
 */

sealed interface TimelineEdit {
    /** Frames inserted at [atFrame]; content at/after it shifts right. */
    data class InsertFrames(
        val atFrame: Long,
        val count: Long,
    ) : TimelineEdit {
        init {
            require(atFrame >= 0 && count > 0) { "insert needs atFrame>=0, count>0" }
        }
    }

    /** Frames removed; content after shifts left (ripple delete). */
    data class DeleteFrames(
        val range: FrameRange,
    ) : TimelineEdit

    /** A clip moves from [from] to start at [toStartFrame]. */
    data class MoveRange(
        val from: FrameRange,
        val toStartFrame: Long,
    ) : TimelineEdit {
        init {
            require(toStartFrame >= 0) { "destination must not be negative" }
        }
    }

    /** Speed change over [range]: duration scales by denominator/numerator. */
    data class RetimeRange(
        val range: FrameRange,
        val speedNumerator: Int,
        val speedDenominator: Int,
    ) : TimelineEdit {
        init {
            require(speedNumerator > 0 && speedDenominator > 0) { "speed must be positive" }
        }

        val newLength: Long get() =
            (range.lengthFrames * speedDenominator + speedNumerator / 2) / speedNumerator
        val deltaFrames: Long get() = newLength - range.lengthFrames
    }

    /** Clip trimmed: its timeline range becomes [newRange]. */
    data class TrimClip(
        val clipId: String,
        val oldRange: FrameRange,
        val newRange: FrameRange,
    ) : TimelineEdit

    /** Clip removed entirely; its anchors orphan. */
    data class RemoveClip(
        val clipId: String,
    ) : TimelineEdit

    /** Element removed; its anchors orphan. */
    data class RemoveElement(
        val elementId: String,
    ) : TimelineEdit
}

enum class OrphanPolicy {
    /** Keep anchor at nearest surviving frame, flagged orphaned. */
    CLAMP_TO_NEAREST,

    /** Keep original anchor untouched, flagged orphaned. */
    KEEP_ORIGINAL,

    /** Move anchor to global (whole video), flagged orphaned. */
    DEMOTE_TO_GLOBAL,
}

data class RemapResult(
    val anchor: Anchor,
    val orphaned: Boolean,
    /** 1000 = exact follow, lower when clamped/shrunk, 0 = lost. */
    val confidencePermille: Int,
    val notes: List<String>,
)

object AnchorRemapper {
    fun remap(
        anchor: Anchor,
        edit: TimelineEdit,
        policy: OrphanPolicy = OrphanPolicy.CLAMP_TO_NEAREST,
    ): RemapResult {
        // Identity removals orphan regardless of frame arithmetic.
        when (edit) {
            is TimelineEdit.RemoveClip ->
                if (anchor is Anchor.ClipAnchor && anchor.clipId == edit.clipId) {
                    return orphan(anchor, policy, "clip ${edit.clipId} removed")
                }
            is TimelineEdit.RemoveElement ->
                if (anchor is Anchor.ElementAnchor && anchor.elementId == edit.elementId) {
                    return orphan(anchor, policy, "element ${edit.elementId} removed")
                }
            else -> Unit
        }
        if (anchor is Anchor.ClipAnchor && edit is TimelineEdit.TrimClip && anchor.clipId == edit.clipId) {
            return remapClipTrim(anchor, edit, policy)
        }
        val range = anchor.range ?: return RemapResult(anchor, false, 1000, emptyList())
        val mapped = remapRange(range, edit)
        return when {
            mapped.range == null -> orphan(anchor, policy, mapped.notes.joinToString("; "))
            mapped.range == range && mapped.confidence == 1000 ->
                RemapResult(anchor, false, 1000, mapped.notes)
            else ->
                RemapResult(
                    rebuild(anchor, mapped.range),
                    false,
                    mapped.confidence,
                    mapped.notes,
                )
        }
    }

    /** Applies edits in order; confidence compounds multiplicatively. */
    fun remapAll(
        anchor: Anchor,
        edits: List<TimelineEdit>,
        policy: OrphanPolicy = OrphanPolicy.CLAMP_TO_NEAREST,
    ): RemapResult {
        var current = anchor
        var confidence = 1000
        val notes = mutableListOf<String>()
        for (edit in edits) {
            val step = remap(current, edit, policy)
            current = step.anchor
            notes.addAll(step.notes)
            confidence = confidence * step.confidencePermille / 1000
            if (step.orphaned) return RemapResult(current, true, confidence, notes)
        }
        return RemapResult(current, false, confidence, notes)
    }

    data class RangeRemap(
        val range: FrameRange?,
        val confidence: Int,
        val notes: List<String>,
    )

    fun remapRange(
        range: FrameRange,
        edit: TimelineEdit,
    ): RangeRemap =
        when (edit) {
            is TimelineEdit.InsertFrames -> remapInsert(range, edit)
            is TimelineEdit.DeleteFrames -> remapDelete(range, edit)
            is TimelineEdit.MoveRange -> remapMove(range, edit)
            is TimelineEdit.RetimeRange -> remapRetime(range, edit)
            is TimelineEdit.TrimClip -> RangeRemap(range, 1000, emptyList()) // handled per-clip
            is TimelineEdit.RemoveClip, is TimelineEdit.RemoveElement ->
                RangeRemap(range, 1000, emptyList())
        }

    private fun remapInsert(
        range: FrameRange,
        edit: TimelineEdit.InsertFrames,
    ): RangeRemap =
        when {
            edit.atFrame <= range.start ->
                RangeRemap(range.shift(edit.count), 1000, listOf("shifted +${edit.count} by insert"))
            edit.atFrame > range.endInclusive ->
                RangeRemap(range, 1000, emptyList())
            else ->
                RangeRemap(
                    FrameRange(range.start, range.endInclusive + edit.count),
                    900,
                    listOf("insert inside range; range expanded"),
                )
        }

    private fun remapDelete(
        range: FrameRange,
        edit: TimelineEdit.DeleteFrames,
    ): RangeRemap {
        val hole = edit.range
        return when {
            hole.endInclusive < range.start ->
                RangeRemap(range.shift(-hole.lengthFrames), 1000, listOf("shifted -${hole.lengthFrames} by delete"))
            hole.start > range.endInclusive ->
                RangeRemap(range, 1000, emptyList())
            hole.contains(range) ->
                RangeRemap(null, 0, listOf("range fully deleted"))
            else -> {
                val survivors = range.subtract(hole)
                // Survivors after the hole shift left to close the gap.
                val shifted =
                    survivors.map { part ->
                        if (part.start > hole.endInclusive) part.shift(-hole.lengthFrames) else part
                    }
                val merged = FrameRange.mergeAll(shifted)
                val kept = merged.sumOf { it.lengthFrames }
                val confidence = (kept * 1000 / range.lengthFrames).toInt().coerceIn(1, 999)
                RangeRemap(
                    FrameRange(merged.first().start, merged.last().endInclusive),
                    confidence,
                    listOf("delete overlapped range; kept $kept/${range.lengthFrames} frames"),
                )
            }
        }
    }

    private fun remapMove(
        range: FrameRange,
        edit: TimelineEdit.MoveRange,
    ): RangeRemap {
        val from = edit.from
        if (from.contains(range)) {
            val delta = edit.toStartFrame - from.start
            return RangeRemap(range.shiftClamped(delta), 1000, listOf("followed move by $delta"))
        }
        if (!range.overlaps(from)) {
            // Ripple effect of the move on untouched material: removing `from`
            // shifts later content left, inserting at destination shifts right.
            var mapped = range
            if (mapped.start > from.endInclusive) mapped = mapped.shift(-from.lengthFrames)
            if (mapped.start >= edit.toStartFrame) mapped = mapped.shift(from.lengthFrames)
            return RangeRemap(mapped, 950, listOf("ripple from move"))
        }
        val overlap = range.intersect(from)!!
        val confidence = (overlap.lengthFrames * 1000 / range.lengthFrames).toInt()
        return if (confidence >= 500) {
            val delta = edit.toStartFrame - from.start
            RangeRemap(range.shiftClamped(delta), confidence, listOf("partially moved range followed move"))
        } else {
            RangeRemap(range, confidence, listOf("partially moved range stayed"))
        }
    }

    private fun remapRetime(
        range: FrameRange,
        edit: TimelineEdit.RetimeRange,
    ): RangeRemap {
        val zone = edit.range
        return when {
            zone.endInclusive < range.start ->
                RangeRemap(range.shiftClamped(edit.deltaFrames), 1000, listOf("shifted by retime delta"))
            zone.start > range.endInclusive -> RangeRemap(range, 1000, emptyList())
            zone.contains(range) -> {
                val scaleNum = edit.speedDenominator.toLong()
                val scaleDen = edit.speedNumerator.toLong()
                val newStart = zone.start + (range.start - zone.start) * scaleNum / scaleDen
                val newLength = (range.lengthFrames * scaleNum / scaleDen).coerceAtLeast(1)
                RangeRemap(
                    FrameRange.ofLength(newStart, newLength),
                    900,
                    listOf("retimed inside speed zone"),
                )
            }
            else -> RangeRemap(range, 600, listOf("range straddles retime boundary; kept"))
        }
    }

    private fun remapClipTrim(
        anchor: Anchor.ClipAnchor,
        edit: TimelineEdit.TrimClip,
        policy: OrphanPolicy,
    ): RemapResult {
        // The commented source moment survives iff its source offset is still
        // inside the trimmed clip's source window.
        val headTrim = (edit.newRange.start - edit.oldRange.start).coerceAtLeast(0)
        val tailTrim = (edit.oldRange.endInclusive - edit.newRange.endInclusive).coerceAtLeast(0)
        val sourceLength = edit.oldRange.lengthFrames
        val offset = anchor.sourceOffsetFrames
        if (offset < headTrim || offset >= sourceLength - tailTrim) {
            return orphan(anchor, policy, "commented moment trimmed out of clip ${edit.clipId}")
        }
        val newFrame = edit.newRange.start + (offset - headTrim)
        val newRange =
            if (anchor.range.isSingleFrame) {
                FrameRange.single(newFrame)
            } else {
                FrameRange(
                    maxOf(edit.newRange.start, newFrame - (anchor.range.centerFrame - anchor.range.start)),
                    minOf(edit.newRange.endInclusive, newFrame + (anchor.range.endInclusive - anchor.range.centerFrame)),
                )
            }
        return RemapResult(
            anchor.copy(range = newRange),
            false,
            950,
            listOf("followed clip trim to frame $newFrame"),
        )
    }

    private fun orphan(
        anchor: Anchor,
        policy: OrphanPolicy,
        reason: String,
    ): RemapResult {
        val kept =
            when (policy) {
                OrphanPolicy.KEEP_ORIGINAL -> anchor
                OrphanPolicy.DEMOTE_TO_GLOBAL -> Anchor.GlobalAnchor
                OrphanPolicy.CLAMP_TO_NEAREST -> anchor // frame unknown here; caller clamps with timeline length
            }
        return RemapResult(kept, true, 0, listOf("orphaned: $reason"))
    }

    /** Clamps an orphaned anchor into a timeline of [timelineFrames] frames. */
    fun clampOrphan(
        anchor: Anchor,
        timelineFrames: Long,
    ): Anchor {
        require(timelineFrames > 0) { "timeline must have frames" }
        val range = anchor.range ?: return anchor
        val clamped =
            FrameRange(
                range.start.coerceAtMost(timelineFrames - 1),
                range.endInclusive.coerceAtMost(timelineFrames - 1),
            )
        return rebuild(anchor, clamped)
    }

    fun rebuild(
        anchor: Anchor,
        newRange: FrameRange,
    ): Anchor =
        when (anchor) {
            is Anchor.FrameAnchor -> Anchor.FrameAnchor(newRange.start)
            is Anchor.RangeAnchor -> anchor.copy(range = newRange)
            is Anchor.ClipAnchor -> anchor.copy(range = newRange)
            is Anchor.TrackAnchor -> anchor.copy(range = newRange)
            is Anchor.ElementAnchor -> anchor.copy(range = newRange)
            is Anchor.SceneAnchor -> anchor.copy(range = newRange)
            Anchor.GlobalAnchor -> Anchor.GlobalAnchor
        }

    /** Batch remap for a whole thread list; returns updated threads + report. */
    data class BatchReport(
        val threads: List<CommentThread>,
        val moved: Int,
        val orphaned: Int,
        val unchanged: Int,
        val lowConfidence: List<ThreadId>,
    )

    fun remapThreads(
        threads: List<CommentThread>,
        edits: List<TimelineEdit>,
        policy: OrphanPolicy = OrphanPolicy.CLAMP_TO_NEAREST,
        timelineFrames: Long? = null,
    ): BatchReport {
        var moved = 0
        var orphaned = 0
        var unchanged = 0
        val low = mutableListOf<ThreadId>()
        val updated =
            threads.map { thread ->
                if (thread.status.isTerminal) {
                    unchanged++
                    return@map thread
                }
                val result = remapAll(thread.anchor, edits, policy)
                var anchor = result.anchor
                if (result.orphaned && policy == OrphanPolicy.CLAMP_TO_NEAREST && timelineFrames != null) {
                    anchor = clampOrphan(anchor, timelineFrames)
                }
                when {
                    result.orphaned -> orphaned++
                    anchor != thread.anchor -> moved++
                    else -> unchanged++
                }
                if (!result.orphaned && result.confidencePermille in 1..699) low.add(thread.id)
                if (anchor == thread.anchor && result.orphaned == thread.orphaned) {
                    thread
                } else {
                    thread.withAnchor(anchor, result.orphaned)
                }
            }
        return BatchReport(updated, moved, orphaned, unchanged, low)
    }
}

/** Drift check: does an anchor still point where its author intended? */
object AnchorDrift {
    data class Drift(
        val threadId: ThreadId,
        val frameDelta: Long,
        val orphaned: Boolean,
    )

    fun compare(
        original: List<CommentThread>,
        current: List<CommentThread>,
    ): List<Drift> {
        val byId = current.associateBy { it.id }
        return original
            .mapNotNull { before ->
                val after = byId[before.id] ?: return@mapNotNull null
                val a = before.anchor.range?.start ?: return@mapNotNull null
                val b = after.anchor.range?.start ?: return@mapNotNull null
                if (a == b && before.orphaned == after.orphaned) {
                    null
                } else {
                    Drift(before.id, b - a, after.orphaned)
                }
            }.sortedByDescending { kotlin.math.abs(it.frameDelta) }
    }
}
