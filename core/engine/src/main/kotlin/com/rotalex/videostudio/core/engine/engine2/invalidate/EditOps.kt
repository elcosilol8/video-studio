package com.rotalex.videostudio.core.engine.engine2.invalidate

import com.rotalex.videostudio.core.engine.engine2.core.FrameRange

/**
 * Timeline edit operations and their invalidation footprints.
 *
 * An edit (trim, split, move, ripple delete...) changes which source
 * frames map to which output frames. This module models clip placement
 * and computes, for each operation, the dirty output ranges — the input
 * to the invalidation graph. Getting this exactly right is what makes
 * incremental re-render both correct and fast.
 */

data class ClipPlacement(
    val clipId: String,
    val trackId: String,
    val outputStart: Long,
    val sourceStart: Long,
    val lengthFrames: Long,
    val speedNum: Long = 1,
    val speedDen: Long = 1,
) {
    init {
        require(outputStart >= 0 && sourceStart >= 0 && lengthFrames > 0)
        require(speedNum > 0 && speedDen > 0)
    }

    val outputRange: FrameRange get() = FrameRange(outputStart, outputStart + lengthFrames)

    /** Source frame shown at an output frame inside this clip. */
    fun sourceFrameAt(outputFrame: Long): Long {
        require(outputFrame in outputRange)
        val offset = outputFrame - outputStart
        return sourceStart + offset * speedNum / speedDen
    }

    fun overlaps(other: ClipPlacement): Boolean = trackId == other.trackId && outputRange.overlaps(other.outputRange)
}

class TimelineModel(
    clips: List<ClipPlacement>,
) {
    private val clipsByTrack: Map<String, List<ClipPlacement>> =
        clips.groupBy { it.trackId }.mapValues { (_, v) -> v.sortedBy { it.outputStart } }

    fun clips(trackId: String): List<ClipPlacement> = clipsByTrack[trackId] ?: emptyList()

    fun tracks(): List<String> = clipsByTrack.keys.sorted()

    fun allClips(): List<ClipPlacement> = clipsByTrack.values.flatten().sortedBy { it.outputStart }

    fun clipAt(
        trackId: String,
        frame: Long,
    ): ClipPlacement? = clips(trackId).firstOrNull { frame in it.outputRange }

    fun durationFrames(): Long = allClips().maxOfOrNull { it.outputRange.endExclusive } ?: 0

    /** Gaps (empty output ranges) on a track within [0, duration). */
    fun gaps(trackId: String): List<FrameRange> {
        val trackClips = clips(trackId)
        val gaps = mutableListOf<FrameRange>()
        var cursor = 0L
        for (clip in trackClips) {
            if (clip.outputStart > cursor) gaps += FrameRange(cursor, clip.outputStart)
            cursor = maxOf(cursor, clip.outputRange.endExclusive)
        }
        return gaps
    }

    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        for ((track, trackClips) in clipsByTrack) {
            for (i in 1 until trackClips.size) {
                if (trackClips[i].outputStart < trackClips[i - 1].outputRange.endExclusive) {
                    problems += "track $track: clips ${trackClips[i - 1].clipId} and ${trackClips[i].clipId} overlap"
                }
            }
        }
        val ids = allClips().map { it.clipId }
        if (ids.distinct().size != ids.size) problems += "duplicate clip ids"
        return problems
    }
}

sealed interface EditOp {
    /** Output ranges whose pixels may change because of this edit. */
    fun dirtyRanges(timeline: TimelineModel): List<FrameRange>

    data class TrimClip(
        val clipId: String,
        val newLengthFrames: Long,
    ) : EditOp {
        override fun dirtyRanges(timeline: TimelineModel): List<FrameRange> {
            val clip = timeline.allClips().firstOrNull { it.clipId == clipId } ?: return emptyList()
            val start = minOf(clip.outputStart + newLengthFrames, clip.outputRange.endExclusive)
            val end = maxOf(clip.outputStart + newLengthFrames, clip.outputRange.endExclusive)
            return if (end > start) listOf(FrameRange(start, end)) else emptyList()
        }
    }

    data class MoveClip(
        val clipId: String,
        val newOutputStart: Long,
    ) : EditOp {
        override fun dirtyRanges(timeline: TimelineModel): List<FrameRange> {
            val clip = timeline.allClips().firstOrNull { it.clipId == clipId } ?: return emptyList()
            return FrameRange.coalesce(
                listOf(
                    clip.outputRange,
                    FrameRange(newOutputStart, newOutputStart + clip.lengthFrames),
                ),
            )
        }
    }

    data class SplitClip(
        val clipId: String,
        val atOutputFrame: Long,
    ) : EditOp {
        override fun dirtyRanges(timeline: TimelineModel): List<FrameRange> {
            // A pure split changes no pixels; only metadata. Dirty nothing.
            val clip = timeline.allClips().firstOrNull { it.clipId == clipId } ?: return emptyList()
            return if (atOutputFrame in clip.outputRange) emptyList() else listOf(clip.outputRange)
        }
    }

    /** Delete and close the gap: everything after shifts earlier. */
    data class RippleDelete(
        val clipId: String,
    ) : EditOp {
        override fun dirtyRanges(timeline: TimelineModel): List<FrameRange> {
            val clip = timeline.allClips().firstOrNull { it.clipId == clipId } ?: return emptyList()
            val duration = timeline.durationFrames()
            return listOf(FrameRange(clip.outputStart, duration))
        }
    }

    data class ChangeSpeed(
        val clipId: String,
        val speedNum: Long,
        val speedDen: Long,
    ) : EditOp {
        override fun dirtyRanges(timeline: TimelineModel): List<FrameRange> {
            val clip = timeline.allClips().firstOrNull { it.clipId == clipId } ?: return emptyList()
            // Speed change alters every frame of the clip and shifts the rest
            // of the track if length changes; conservatively dirty to track end.
            val trackEnd =
                timeline.clips(clip.trackId).maxOfOrNull { it.outputRange.endExclusive }
                    ?: clip.outputRange.endExclusive
            return listOf(FrameRange(clip.outputStart, trackEnd))
        }
    }

    data class ReplaceAsset(
        val clipId: String,
    ) : EditOp {
        override fun dirtyRanges(timeline: TimelineModel): List<FrameRange> {
            val clip = timeline.allClips().firstOrNull { it.clipId == clipId } ?: return emptyList()
            return listOf(clip.outputRange)
        }
    }

    /** Global parameter change (grade, caption style): everything is dirty. */
    data class GlobalChange(
        val reason: String,
    ) : EditOp {
        override fun dirtyRanges(timeline: TimelineModel): List<FrameRange> = listOf(FrameRange(0, timeline.durationFrames()))
    }
}

object EditPlanner {
    /** Combined dirty ranges for a batch of edits, coalesced. */
    fun dirtyForBatch(
        timeline: TimelineModel,
        ops: List<EditOp>,
    ): List<FrameRange> = FrameRange.coalesce(ops.flatMap { it.dirtyRanges(timeline) })

    /**
     * Apply a trim/move/split/ripple to produce the new timeline model.
     * Returns null for an invalid operation.
     */
    fun apply(
        timeline: TimelineModel,
        op: EditOp,
    ): TimelineModel? {
        val clips = timeline.allClips().toMutableList()
        when (op) {
            is EditOp.TrimClip -> {
                val index = clips.indexOfFirst { it.clipId == op.clipId }
                if (index < 0 || op.newLengthFrames <= 0) return null
                clips[index] = clips[index].copy(lengthFrames = op.newLengthFrames)
            }
            is EditOp.MoveClip -> {
                val index = clips.indexOfFirst { it.clipId == op.clipId }
                if (index < 0 || op.newOutputStart < 0) return null
                clips[index] = clips[index].copy(outputStart = op.newOutputStart)
            }
            is EditOp.SplitClip -> {
                val index = clips.indexOfFirst { it.clipId == op.clipId }
                if (index < 0) return null
                val clip = clips[index]
                if (op.atOutputFrame <= clip.outputStart || op.atOutputFrame >= clip.outputRange.endExclusive) {
                    return null
                }
                val leftLength = op.atOutputFrame - clip.outputStart
                val rightSource = clip.sourceFrameAt(op.atOutputFrame)
                clips[index] = clip.copy(lengthFrames = leftLength)
                clips +=
                    clip.copy(
                        clipId = clip.clipId + "-b",
                        outputStart = op.atOutputFrame,
                        sourceStart = rightSource,
                        lengthFrames = clip.lengthFrames - leftLength,
                    )
            }
            is EditOp.RippleDelete -> {
                val clip = clips.firstOrNull { it.clipId == op.clipId } ?: return null
                clips.removeAll { it.clipId == op.clipId }
                for (i in clips.indices) {
                    val other = clips[i]
                    if (other.trackId == clip.trackId && other.outputStart >= clip.outputRange.endExclusive) {
                        clips[i] = other.copy(outputStart = other.outputStart - clip.lengthFrames)
                    }
                }
            }
            is EditOp.ChangeSpeed -> {
                val index = clips.indexOfFirst { it.clipId == op.clipId }
                if (index < 0 || op.speedNum <= 0 || op.speedDen <= 0) return null
                val clip = clips[index]
                // Keep source span constant: new length scales inversely.
                val sourceSpan = clip.lengthFrames * clip.speedNum / clip.speedDen
                val newLength = maxOf(1, sourceSpan * op.speedDen / op.speedNum)
                clips[index] =
                    clip.copy(
                        speedNum = op.speedNum,
                        speedDen = op.speedDen,
                        lengthFrames = newLength,
                    )
            }
            is EditOp.ReplaceAsset -> {
                if (clips.none { it.clipId == op.clipId }) return null
                // Placement unchanged; asset identity changes above this layer.
            }
            is EditOp.GlobalChange -> Unit
        }
        val model = TimelineModel(clips)
        return if (model.validate().isEmpty()) model else null
    }
}
