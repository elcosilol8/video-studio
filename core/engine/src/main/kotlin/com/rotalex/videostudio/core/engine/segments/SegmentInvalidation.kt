package com.rotalex.videostudio.core.engine.segments

/**
 * Change-driven invalidation (idea 54).
 *
 * An edit invalidates only the segments it can affect. Changes carry a frame
 * range and a scope; scope decides whether the blast radius is the touched
 * segments, everything after them (timing shift), or the whole timeline
 * (global style/canvas). Audio-only and metadata changes never invalidate
 * video segments. The result is exact segment indexes, not a full rebuild.
 */

/** Blast radius of a change. */
public enum class ChangeScope {
    /** Only segments overlapping the range (local scene/preset edit). */
    LOCAL,

    /** Overlapping segments and everything after (insert/delete/retime). */
    FROM_RANGE_ONWARD,

    /** Whole timeline (canvas, global style, frame rate, codec profile). */
    GLOBAL,

    /** No video segment (audio, captions, metadata, publishing fields). */
    NONE,
}

/** Kinds of edit the editor can report, with their default scope. */
public enum class ChangeKind(
    public val defaultScope: ChangeScope,
) {
    SCENE_CONTENT(ChangeScope.LOCAL),
    SCENE_PRESET(ChangeScope.LOCAL),
    TEXT_CONTENT(ChangeScope.LOCAL),
    ASSET_REPLACED(ChangeScope.LOCAL),
    SCENE_INSERTED(ChangeScope.FROM_RANGE_ONWARD),
    SCENE_DELETED(ChangeScope.FROM_RANGE_ONWARD),
    SCENE_RETIMED(ChangeScope.FROM_RANGE_ONWARD),
    TRANSITION_CHANGED(ChangeScope.LOCAL),
    GLOBAL_STYLE(ChangeScope.GLOBAL),
    CANVAS_CHANGED(ChangeScope.GLOBAL),
    FRAME_RATE_CHANGED(ChangeScope.GLOBAL),
    ENCODE_PROFILE_CHANGED(ChangeScope.GLOBAL),
    AUDIO_CHANGED(ChangeScope.NONE),
    CAPTIONS_CHANGED(ChangeScope.NONE),
    METADATA_CHANGED(ChangeScope.NONE),
}

/** One reported edit. [range] is in the pre-edit timeline for deletions. */
public data class TimelineChange(
    public val kind: ChangeKind,
    public val range: FrameRange,
    public val scopeOverride: ChangeScope? = null,
    public val description: String = "",
) {
    /** Effective scope: override wins over the kind default. */
    public val scope: ChangeScope get() = scopeOverride ?: kind.defaultScope
}

/** Invalidation verdict for one plan. */
public data class InvalidationResult(
    public val invalidatedIndexes: Set<Int>,
    public val keptIndexes: Set<Int>,
    public val reasonsByIndex: Map<Int, List<ChangeKind>>,
) {
    /** True when nothing must be re-encoded. */
    public val isNoOp: Boolean get() = invalidatedIndexes.isEmpty()

    /** True when every segment must be re-encoded. */
    public fun isFullRebuild(segmentCount: Int): Boolean = invalidatedIndexes.size == segmentCount && segmentCount > 0

    /** Fraction of segments kept, in [0,1]. */
    public fun keptFraction(segmentCount: Int): Double =
        if (segmentCount == 0) 1.0 else keptIndexes.size.toDouble() / segmentCount.toDouble()
}

/** Pure invalidation computation. */
public object SegmentInvalidation {
    /**
     * Computes invalidated segments for [changes] against [plan].
     * Transition changes also invalidate the following segment, because a
     * transition blends frames from both sides of its boundary.
     */
    public fun invalidate(
        plan: SegmentPlan,
        changes: List<TimelineChange>,
    ): InvalidationResult {
        val reasons = mutableMapOf<Int, MutableList<ChangeKind>>()

        fun mark(
            index: Int,
            kind: ChangeKind,
        ) {
            if (index in plan.segments.indices) reasons.getOrPut(index) { mutableListOf() }.add(kind)
        }
        for (change in changes) {
            when (change.scope) {
                ChangeScope.NONE -> Unit
                ChangeScope.GLOBAL -> for (segment in plan.segments) mark(segment.index, change.kind)
                ChangeScope.LOCAL -> {
                    for (segment in plan.segmentsOverlapping(change.range)) {
                        mark(segment.index, change.kind)
                        if (change.kind == ChangeKind.TRANSITION_CHANGED) mark(segment.index + 1, change.kind)
                    }
                    // A zero-length range at a boundary still touches the segment starting there.
                    if (change.range.isEmpty) {
                        plan.segmentAt(change.range.startFrame)?.let { mark(it.index, change.kind) }
                    }
                }
                ChangeScope.FROM_RANGE_ONWARD -> {
                    for (segment in plan.segments) {
                        if (segment.range.endFrameExclusive > change.range.startFrame) mark(segment.index, change.kind)
                    }
                }
            }
        }
        val invalidated = reasons.keys.toSortedSet()
        val kept =
            plan.segments
                .map { it.index }
                .filter { it !in invalidated }
                .toSortedSet()
        return InvalidationResult(invalidated, kept, reasons.mapValues { it.value.toList() })
    }

    /**
     * Frame-accurate variant: expands [range] by [guardFrames] on both sides
     * before mapping to segments. Used when an effect (blur, glow, motion
     * trail) can bleed outside its nominal range.
     */
    public fun invalidateWithGuard(
        plan: SegmentPlan,
        range: FrameRange,
        guardFrames: Long,
        kind: ChangeKind = ChangeKind.SCENE_CONTENT,
    ): InvalidationResult {
        require(guardFrames >= 0L) { "guardFrames must not be negative" }
        val expanded =
            FrameRange(
                maxOf(0L, range.startFrame - guardFrames),
                minOf(plan.totalFrames, range.endFrameExclusive + guardFrames),
            )
        return invalidate(plan, listOf(TimelineChange(kind, expanded)))
    }

    /**
     * Reconciles invalidation with CAS reality: a segment marked invalidated
     * whose new key already exists in the CAS needs no encode work. Returns
     * the indexes that truly need encoding.
     */
    public fun encodeWorkAfterCasLookup(
        result: InvalidationResult,
        newKeysByIndex: Map<Int, CasKey>,
        casContains: (CasKey) -> Boolean,
    ): Set<Int> =
        result.invalidatedIndexes
            .filter { index ->
                val key = newKeysByIndex[index]
                key == null || !casContains(key)
            }.toSortedSet()
}
