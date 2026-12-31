package com.rotalex.videostudio.core.engine.encode

import com.rotalex.videostudio.core.engine.segments.FrameRate

/**
 * Encode ladder (idea 72): proxy / draft / final / master rungs derived
 * from one source description. Every rung shares GOP alignment and frame
 * range with the others, so any rung can stand in segment-for-segment and
 * upgrading a segment never changes its boundaries.
 */

/** Ladder rung, cheapest to most expensive. */
public enum class LadderRung(
    public val label: String,
) {
    PROXY("proxy"),
    DRAFT("draft"),
    FINAL("final"),
    MASTER("master"),
}

/** Source timeline description the ladder is derived from. */
public data class LadderSource(
    public val width: Int,
    public val height: Int,
    public val frameRate: FrameRate,
    public val totalFrames: Long,
    public val color: ColorDescription = ColorDescription.SRGB_FULL,
    public val hasAudio: Boolean = true,
) {
    init {
        require(width > 0 && height > 0) { "source dimensions must be positive" }
        require(totalFrames >= 0L) { "totalFrames must not be negative" }
    }

    /** Source pixel count. */
    public val pixels: Long get() = width.toLong() * height.toLong()

    /** Duration in seconds. */
    public val durationSeconds: Double get() = if (frameRate.fps == 0.0) 0.0 else totalFrames / frameRate.fps
}

/** One resolved rung: dimensions, profile, color, audio policy. */
public data class LadderRungSpec(
    public val rung: LadderRung,
    public val width: Int,
    public val height: Int,
    public val profile: EncodeProfile,
    public val color: ColorDescription,
    public val audioBitrateBitsPerSecond: Long,
    public val scaleDivisor: Int,
) {
    init {
        require(width > 0 && height > 0) { "rung dimensions must be positive" }
        require(width % 2 == 0 && height % 2 == 0) { "rung dimensions must be even for 4:2:0" }
        require(audioBitrateBitsPerSecond >= 0L) { "audio bitrate must not be negative" }
        require(scaleDivisor >= 1) { "scaleDivisor must be at least 1" }
    }

    /** Rung pixel count. */
    public val pixels: Long get() = width.toLong() * height.toLong()

    /** Pixel ratio versus a source pixel count. */
    public fun pixelRatio(sourcePixels: Long): Double {
        require(sourcePixels > 0L) { "sourcePixels must be positive" }
        return pixels.toDouble() / sourcePixels.toDouble()
    }
}

/** Ladder construction policy. */
public data class LadderPolicy(
    public val proxyDivisor: Int = 4,
    public val draftDivisor: Int = 2,
    public val proxyCrf: Int = 32,
    public val draftCrf: Int = 26,
    public val finalCrf: Int = 18,
    public val masterCrf: Int = 12,
    public val finalCodec: VideoCodec = VideoCodec.H264_X264,
    public val masterCodec: VideoCodec = VideoCodec.AV1_SVT,
    public val gopSize: Int = 60,
) {
    init {
        require(proxyDivisor >= draftDivisor && draftDivisor >= 1) { "divisors must satisfy proxy >= draft >= 1" }
        require(proxyCrf >= draftCrf && draftCrf >= finalCrf && finalCrf >= masterCrf) {
            "CRF must not increase toward master"
        }
        require(gopSize > 0) { "gopSize must be positive" }
    }
}

/** Pure ladder derivation. */
public object EncodeLadder {
    /** Even dimension after dividing, at least 2. */
    public fun scaledDimension(
        value: Int,
        divisor: Int,
    ): Int {
        require(value > 0 && divisor >= 1) { "invalid scale inputs" }
        val scaled = value / divisor
        return maxOf(2, scaled - scaled % 2)
    }

    /** Builds all four rungs for [source] under [policy]. */
    public fun build(
        source: LadderSource,
        policy: LadderPolicy = LadderPolicy(),
    ): List<LadderRungSpec> {
        val proxy =
            LadderRungSpec(
                rung = LadderRung.PROXY,
                width = scaledDimension(source.width, policy.proxyDivisor),
                height = scaledDimension(source.height, policy.proxyDivisor),
                profile =
                    EncodeProfile(
                        VideoCodec.H264_X264,
                        X264Presets.ULTRAFAST,
                        null,
                        RateControl.Crf(policy.proxyCrf),
                        policy.gopSize,
                        bFrames = 0,
                    ),
                color = source.color,
                audioBitrateBitsPerSecond = if (source.hasAudio) 64_000L else 0L,
                scaleDivisor = policy.proxyDivisor,
            )
        val draft =
            LadderRungSpec(
                rung = LadderRung.DRAFT,
                width = scaledDimension(source.width, policy.draftDivisor),
                height = scaledDimension(source.height, policy.draftDivisor),
                profile =
                    EncodeProfile(
                        VideoCodec.H264_X264,
                        X264Presets.VERYFAST,
                        null,
                        RateControl.Crf(policy.draftCrf),
                        policy.gopSize,
                        bFrames = 2,
                    ),
                color = source.color,
                audioBitrateBitsPerSecond = if (source.hasAudio) 96_000L else 0L,
                scaleDivisor = policy.draftDivisor,
            )
        val finalProfile =
            when (policy.finalCodec) {
                VideoCodec.AV1_SVT ->
                    EncodeProfile(
                        VideoCodec.AV1_SVT,
                        null,
                        SvtAv1Preset.FINAL,
                        RateControl.Crf(policy.finalCrf),
                        policy.gopSize,
                        bFrames = 0,
                    )
                else ->
                    EncodeProfile(
                        policy.finalCodec,
                        X264Presets.MEDIUM,
                        null,
                        RateControl.Crf(policy.finalCrf),
                        policy.gopSize,
                        bFrames = 3,
                    )
            }
        val final =
            LadderRungSpec(
                rung = LadderRung.FINAL,
                width = scaledDimension(source.width, 1),
                height = scaledDimension(source.height, 1),
                profile = finalProfile,
                color = source.color,
                audioBitrateBitsPerSecond = if (source.hasAudio) 160_000L else 0L,
                scaleDivisor = 1,
            )
        val masterProfile =
            when (policy.masterCodec) {
                VideoCodec.AV1_SVT ->
                    EncodeProfile(
                        VideoCodec.AV1_SVT,
                        null,
                        SvtAv1Preset.MASTER,
                        RateControl.Crf(policy.masterCrf),
                        policy.gopSize,
                        bFrames = 0,
                        pixelFormat = "yuv420p10le",
                    )
                else ->
                    EncodeProfile(
                        policy.masterCodec,
                        X264Presets.SLOW,
                        null,
                        RateControl.Crf(policy.masterCrf),
                        policy.gopSize,
                        bFrames = 3,
                        pixelFormat = "yuv420p10le",
                    )
            }
        val master =
            LadderRungSpec(
                rung = LadderRung.MASTER,
                width = scaledDimension(source.width, 1),
                height = scaledDimension(source.height, 1),
                profile = masterProfile,
                color = source.color,
                audioBitrateBitsPerSecond = if (source.hasAudio) 256_000L else 0L,
                scaleDivisor = 1,
            )
        return listOf(proxy, draft, final, master)
    }

    /** Rung lookup in a built ladder. */
    public fun rung(
        ladder: List<LadderRungSpec>,
        rung: LadderRung,
    ): LadderRungSpec = ladder.firstOrNull { it.rung == rung } ?: throw IllegalArgumentException("rung $rung not in ladder")

    /**
     * Cheapest rung meeting a minimum width, for preview device classes.
     * Returns MASTER when nothing meets it (never silently undershoots).
     */
    public fun cheapestRungAtLeastWidth(
        ladder: List<LadderRungSpec>,
        minWidth: Int,
    ): LadderRungSpec {
        require(minWidth > 0) { "minWidth must be positive" }
        return ladder.sortedBy { it.rung.ordinal }.firstOrNull { it.width >= minWidth }
            ?: ladder.maxByOrNull { it.rung.ordinal } ?: throw IllegalArgumentException("empty ladder")
    }

    /** Validates ladder monotonicity: pixels and quality never decrease upward. */
    public fun validate(ladder: List<LadderRungSpec>): List<String> {
        val problems = mutableListOf<String>()
        val sorted = ladder.sortedBy { it.rung.ordinal }
        for (i in 1 until sorted.size) {
            if (sorted[i].pixels < sorted[i - 1].pixels) {
                problems.add("rung ${sorted[i].rung} has fewer pixels than ${sorted[i - 1].rung}")
            }
            if (sorted[i].profile.gopSize != sorted[0].profile.gopSize) {
                problems.add("rung ${sorted[i].rung} GOP differs from proxy GOP")
            }
        }
        if (sorted.map { it.rung }.toSet().size != sorted.size) problems.add("duplicate rungs")
        return problems
    }
}
