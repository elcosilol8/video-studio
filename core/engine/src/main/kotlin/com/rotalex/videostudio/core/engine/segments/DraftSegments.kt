package com.rotalex.videostudio.core.engine.segments

/**
 * Real draft segments (idea 54): a draft is a genuinely encoded segment at
 * reduced resolution/quality with the same GOP alignment and frame range as
 * its final counterpart, stored under a distinct CAS kind. It is playable,
 * scrubbable and concat-able with other drafts; it is never a placeholder,
 * a poster frame, or a stretched thumbnail.
 */

/** Draft reduction policy. Scale is an exact rational divisor. */
public data class DraftPolicy(
    public val scaleDivisor: Int = 2,
    public val qualityOffset: Int = 10,
    public val presetName: String = "veryfast",
    public val keepAudio: Boolean = true,
    public val minWidth: Int = 270,
    public val minHeight: Int = 480,
) {
    init {
        require(scaleDivisor in 1..8) { "scaleDivisor must be in 1..8" }
        require(qualityOffset in 0..30) { "qualityOffset must be in 0..30" }
        require(presetName.isNotBlank()) { "presetName required" }
        require(minWidth > 0 && minHeight > 0) { "minimum draft size must be positive" }
    }
}

/** Derived draft canvas + encode identity for one final segment. */
public data class DraftSegmentSpec(
    public val segmentIndex: Int,
    public val range: FrameRange,
    public val draftCanvas: CanvasIdentity,
    public val draftEncode: EncodeIdentity,
    public val draftKeyInputs: SegmentKeyInputs,
) {
    /** CAS key of the draft object. */
    public val draftKey: CasKey get() = CasKeys.segmentKey(draftKeyInputs)
}

/** Draft derivation. Even dimensions are mandatory for 4:2:0 chroma. */
public object DraftSegments {
    /** Rounds [value] down to an even number, at least 2. */
    public fun evenDown(value: Int): Int {
        require(value > 0) { "value must be positive" }
        val even = value - value % 2
        return maxOf(2, even)
    }

    /** Draft dimensions for a final canvas under [policy]. */
    public fun draftDimensions(
        finalWidth: Int,
        finalHeight: Int,
        policy: DraftPolicy,
    ): Pair<Int, Int> {
        require(finalWidth > 0 && finalHeight > 0) { "final dimensions must be positive" }
        var width = evenDown(finalWidth / policy.scaleDivisor)
        var height = evenDown(finalHeight / policy.scaleDivisor)
        if (width < policy.minWidth || height < policy.minHeight) {
            // Scale back up proportionally until both minimums hold, never
            // exceeding the final canvas.
            val widthScale = policy.minWidth.toDouble() / width
            val heightScale = policy.minHeight.toDouble() / height
            val scale = maxOf(widthScale, heightScale)
            width = evenDown(minOf(finalWidth, (width * scale).toInt() + 2))
            height = evenDown(minOf(finalHeight, (height * scale).toInt() + 2))
        }
        return width to height
    }

    /**
     * Derives the draft spec for one segment. GOP size and frame range are
     * inherited unchanged: that is what keeps draft concat legal and lets a
     * draft stand in for its final segment frame-for-frame.
     */
    public fun derive(
        segment: PlannedSegment,
        finalInputs: SegmentKeyInputs,
        policy: DraftPolicy = DraftPolicy(),
    ): DraftSegmentSpec {
        val (width, height) = draftDimensions(finalInputs.canvas.width, finalInputs.canvas.height, policy)
        val draftCanvas = finalInputs.canvas.copy(width = width, height = height)
        val draftEncode =
            finalInputs.encode.copy(
                profileFingerprint = finalInputs.encode.profileFingerprint + "|draft:" + policy.presetName,
                qualityValue = finalInputs.encode.qualityValue + policy.qualityOffset,
            )
        val draftInputs =
            finalInputs.copy(
                kind = CasObjectKind.DRAFT_SEGMENT,
                canvas = draftCanvas,
                encode = draftEncode,
                audioFingerprint = if (policy.keepAudio) finalInputs.audioFingerprint else "",
                extraFields = finalInputs.extraFields + ("draftScaleDivisor" to policy.scaleDivisor.toString()),
            )
        return DraftSegmentSpec(segment.index, segment.range, draftCanvas, draftEncode, draftInputs)
    }

    /**
     * Mixed-resolution preview plan: segments with a ready final use it,
     * the rest use their draft. Reports which indexes are still draft-only
     * so the UI can badge them honestly instead of implying final quality.
     */
    public fun previewSources(
        manifest: SegmentManifest,
        draftReadyIndexes: Set<Int>,
    ): PreviewSources {
        val finalIndexes = mutableListOf<Int>()
        val draftIndexes = mutableListOf<Int>()
        val missingIndexes = mutableListOf<Int>()
        for (entry in manifest.entries) {
            when {
                entry.isUsable -> finalIndexes.add(entry.segmentIndex)
                entry.segmentIndex in draftReadyIndexes -> draftIndexes.add(entry.segmentIndex)
                else -> missingIndexes.add(entry.segmentIndex)
            }
        }
        return PreviewSources(finalIndexes, draftIndexes, missingIndexes)
    }

    /** Estimated draft bytes from final bytes and pixel/quality reduction. */
    public fun estimateDraftBytes(
        finalBytes: Long,
        finalCanvas: CanvasIdentity,
        draftCanvas: CanvasIdentity,
        policy: DraftPolicy,
    ): Long {
        require(finalBytes >= 0L) { "finalBytes must not be negative" }
        val pixelRatio = draftCanvas.pixels.toDouble() / finalCanvas.pixels.toDouble()
        // Each +6 CRF roughly halves bitrate; qualityOffset is in CRF points.
        val qualityRatio = Math.pow(0.5, policy.qualityOffset / 6.0)
        return (finalBytes * pixelRatio * qualityRatio).toLong().coerceAtLeast(1L)
    }
}

/** Which source realizes each segment in a preview. */
public data class PreviewSources(
    public val finalIndexes: List<Int>,
    public val draftIndexes: List<Int>,
    public val missingIndexes: List<Int>,
) {
    /** True when the preview can play end to end (final or draft everywhere). */
    public val isPlayable: Boolean get() = missingIndexes.isEmpty()

    /** True when every segment is already final quality. */
    public val isFullyFinal: Boolean get() = draftIndexes.isEmpty() && missingIndexes.isEmpty()
}
