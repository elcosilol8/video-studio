package com.rotalex.videostudio.core.engine.collab

/**
 * Anchor suggestions from player state: when a reviewer starts a comment,
 * propose the most specific anchor available (selected element, clip under
 * playhead, transcript phrase, plain frame) ranked by specificity.
 */

data class PlayerState(
    val playheadFrame: Long,
    val selectedElementId: String? = null,
    val selectedTrackId: String? = null,
    val clipUnderPlayhead: ClipSpan? = null,
    val selectionRange: FrameRange? = null,
    val sceneId: String? = null,
) {
    data class ClipSpan(
        val clipId: String,
        val range: FrameRange,
        val sourceOffsetFrames: Long,
    )
}

data class AnchorSuggestion(
    val anchor: Anchor,
    val label: String,
    val specificity: Int,
)

object AnchorSuggestions {
    fun suggest(
        state: PlayerState,
        rate: FrameRate,
    ): List<AnchorSuggestion> {
        val suggestions = mutableListOf<AnchorSuggestion>()
        state.selectedElementId?.let { elementId ->
            suggestions.add(
                AnchorSuggestion(
                    Anchor.ElementAnchor(elementId, FrameRange.single(state.playheadFrame)),
                    "Element $elementId at ${rate.timecode(state.playheadFrame)}",
                    90,
                ),
            )
        }
        state.clipUnderPlayhead?.let { clip ->
            suggestions.add(
                AnchorSuggestion(
                    Anchor.ClipAnchor(
                        clip.clipId,
                        FrameRange.single(state.playheadFrame),
                        clip.sourceOffsetFrames,
                    ),
                    "Clip ${clip.clipId} at ${rate.timecode(state.playheadFrame)}",
                    80,
                ),
            )
        }
        state.selectionRange?.let { range ->
            suggestions.add(
                AnchorSuggestion(
                    Anchor.RangeAnchor(range, state.selectedTrackId),
                    "Selection ${range.describe(rate)}",
                    70,
                ),
            )
        }
        state.sceneId?.let { sceneId ->
            suggestions.add(
                AnchorSuggestion(
                    Anchor.SceneAnchor(sceneId, FrameRange.single(state.playheadFrame)),
                    "Scene $sceneId",
                    50,
                ),
            )
        }
        suggestions.add(
            AnchorSuggestion(
                Anchor.FrameAnchor(state.playheadFrame),
                "Frame ${rate.timecode(state.playheadFrame)}",
                40,
            ),
        )
        suggestions.add(AnchorSuggestion(Anchor.GlobalAnchor, "Whole video", 10))
        return suggestions.sortedByDescending { it.specificity }
    }

    /** Best single suggestion; element/clip beat plain frame. */
    fun best(
        state: PlayerState,
        rate: FrameRate,
    ): AnchorSuggestion = suggest(state, rate).first()

    /**
     * Snaps a frame to the nearest thread anchor or scene boundary within
     * [toleranceFrames], for precise comment placement.
     */
    fun snapFrame(
        frame: Long,
        threads: List<CommentThread>,
        boundaries: List<Long>,
        toleranceFrames: Long,
    ): Long {
        val candidates = threads.mapNotNull { it.anchor.range?.start } + boundaries
        val nearest =
            candidates
                .filter { kotlin.math.abs(it - frame) <= toleranceFrames }
                .minByOrNull { kotlin.math.abs(it - frame) }
        return nearest ?: frame
    }
}
