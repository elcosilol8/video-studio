package com.rotalex.videostudio.core.engine.encode

/**
 * Size/time estimation for ladder rungs (idea 72). Estimates are explicit
 * models with named constants, calibrated by measured speed when available.
 * They exist to choose rungs and schedule work, never to promise bytes:
 * CRF output size depends on content, and the model says so via a range.
 */

/** Estimated output for one rung. */
public data class RungEstimate(
    public val rung: LadderRung,
    public val estimatedVideoBytes: Long,
    public val estimatedAudioBytes: Long,
    public val estimatedEncodeSeconds: Double,
    public val sizeLowBytes: Long,
    public val sizeHighBytes: Long,
) {
    /** Total estimated bytes (video + audio). */
    public val totalBytes: Long get() = estimatedVideoBytes + estimatedAudioBytes
}

/** Pure estimation model. */
public object LadderEstimation {
    /**
     * Reference bits-per-pixel at CRF 18 for motion graphics content.
     * Each +6 CRF roughly halves bitrate; each -6 doubles it.
     */
    public const val REFERENCE_BITS_PER_PIXEL_CRF18: Double = 0.12

    /** Default x264-medium throughput at 1080x1920 on a medium machine. */
    public const val REFERENCE_FRAMES_PER_SECOND: Double = 45.0

    /** Reference pixel count for [REFERENCE_FRAMES_PER_SECOND]. */
    public const val REFERENCE_PIXELS: Long = 1080L * 1920L

    /** Bits per pixel implied by a CRF value under the halving model. */
    public fun bitsPerPixelForCrf(crf: Int): Double {
        require(crf in 0..63) { "CRF must be in 0..63" }
        return REFERENCE_BITS_PER_PIXEL_CRF18 * Math.pow(2.0, (18 - crf) / 6.0)
    }

    /** Estimated video bitrate for a rung, bits per second. */
    public fun videoBitsPerSecond(
        spec: LadderRungSpec,
        frameRateFps: Double,
    ): Double {
        require(frameRateFps > 0.0) { "frameRateFps must be positive" }
        return when (val rc = spec.profile.rateControl) {
            is RateControl.Crf ->
                spec.pixels * bitsPerPixelForCrf(rc.value) * frameRateFps *
                    codecEfficiency(spec.profile.codec)
            is RateControl.Bitrate -> rc.bitsPerSecond.toDouble()
            RateControl.Lossless -> spec.pixels * 1.5 * frameRateFps
        }
    }

    /** Relative bitrate of a codec at equal quality (x264 = 1.0). */
    public fun codecEfficiency(codec: VideoCodec): Double =
        when (codec) {
            VideoCodec.H264_X264 -> 1.0
            VideoCodec.H265_X265 -> 0.65
            VideoCodec.AV1_SVT -> 0.55
            VideoCodec.VP9 -> 0.70
        }

    /**
     * Estimates one rung. [calibration] overrides the reference throughput
     * when its profile fingerprint matches the rung profile.
     */
    public fun estimate(
        source: LadderSource,
        spec: LadderRungSpec,
        calibration: SpeedCalibration? = null,
    ): RungEstimate {
        val duration = source.durationSeconds
        val videoBytes = (videoBitsPerSecond(spec, source.frameRate.fps) * duration / 8.0).toLong()
        val audioBytes = (spec.audioBitrateBitsPerSecond * duration / 8.0).toLong()
        val fps =
            if (calibration != null && calibration.profileFingerprint == spec.profile.fingerprint) {
                calibration.scaledTo(spec.width, spec.height).framesPerSecond
            } else {
                REFERENCE_FRAMES_PER_SECOND * (REFERENCE_PIXELS.toDouble() / spec.pixels) / spec.profile.relativeTimeFactor
            }
        val seconds = if (fps > 0.0) source.totalFrames / fps else 0.0
        val total = videoBytes + audioBytes
        return RungEstimate(
            rung = spec.rung,
            estimatedVideoBytes = videoBytes,
            estimatedAudioBytes = audioBytes,
            estimatedEncodeSeconds = seconds,
            sizeLowBytes = (total * 0.6).toLong(),
            sizeHighBytes = (total * 1.6).toLong(),
        )
    }

    /** Estimates every rung of a ladder. */
    public fun estimateLadder(
        source: LadderSource,
        ladder: List<LadderRungSpec>,
        calibrations: List<SpeedCalibration> = emptyList(),
    ): List<RungEstimate> =
        ladder.map { spec ->
            estimate(source, spec, calibrations.firstOrNull { it.profileFingerprint == spec.profile.fingerprint })
        }

    /**
     * Picks the highest rung whose estimate fits [byteBudget] and
     * [secondBudget]; null when even proxy does not fit.
     */
    public fun highestRungWithinBudget(
        estimates: List<RungEstimate>,
        byteBudget: Long,
        secondBudget: Double,
    ): RungEstimate? {
        require(byteBudget >= 0L && secondBudget >= 0.0) { "budgets must not be negative" }
        return estimates
            .filter { it.totalBytes <= byteBudget && it.estimatedEncodeSeconds <= secondBudget }
            .maxByOrNull { it.rung.ordinal }
    }
}

/** Ladder planning entry point combining build + estimate + choice. */
public object LadderPlanner {
    /** A built ladder with estimates and the recommended rung. */
    public data class LadderPlan(
        public val source: LadderSource,
        public val rungs: List<LadderRungSpec>,
        public val estimates: List<RungEstimate>,
        public val recommended: LadderRung,
        public val problems: List<String>,
    )

    /**
     * Plans a ladder and recommends FINAL normally, DRAFT when the time
     * budget cannot hold FINAL, MASTER only when explicitly requested and
     * affordable. Recommendation logic is explicit, not hidden scoring.
     */
    public fun plan(
        source: LadderSource,
        policy: LadderPolicy = LadderPolicy(),
        secondBudget: Double = Double.POSITIVE_INFINITY,
        wantMaster: Boolean = false,
        calibrations: List<SpeedCalibration> = emptyList(),
    ): LadderPlan {
        val rungs = EncodeLadder.build(source, policy)
        val estimates = LadderEstimation.estimateLadder(source, rungs, calibrations)

        fun seconds(rung: LadderRung): Double = estimates.first { it.rung == rung }.estimatedEncodeSeconds
        val recommended =
            when {
                wantMaster && seconds(LadderRung.MASTER) <= secondBudget -> LadderRung.MASTER
                seconds(LadderRung.FINAL) <= secondBudget -> LadderRung.FINAL
                seconds(LadderRung.DRAFT) <= secondBudget -> LadderRung.DRAFT
                else -> LadderRung.PROXY
            }
        return LadderPlan(source, rungs, estimates, recommended, EncodeLadder.validate(rungs))
    }
}
