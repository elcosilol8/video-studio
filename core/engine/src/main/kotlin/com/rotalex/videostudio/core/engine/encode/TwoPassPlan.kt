package com.rotalex.videostudio.core.engine.encode

/**
 * Two-pass and constrained-quality planning (idea 72). When a destination
 * imposes a hard size ceiling, CRF alone cannot promise bytes; the plan
 * switches to bitrate-targeted two-pass (or CRF with VBV cap when the
 * ceiling is soft) and computes the exact target from duration and audio.
 */

/** How a size constraint will be honored. */
public enum class SizeStrategy {
    /** Plain CRF: quality-targeted, size floats. */
    CRF_ONLY,

    /** CRF with VBV ceiling: quality-targeted, peaks capped. */
    CRF_WITH_VBV_CAP,

    /** Two-pass bitrate: size-targeted, quality floats. */
    TWO_PASS_BITRATE,
}

/** Inputs for size-constrained planning. */
public data class SizeConstraint(
    public val maxFileBytes: Long,
    public val durationSeconds: Double,
    public val audioBitsPerSecond: Long,
    public val containerOverheadFraction: Double = 0.01,
    public val hardLimit: Boolean = true,
) {
    init {
        require(maxFileBytes > 0L) { "maxFileBytes must be positive" }
        require(durationSeconds > 0.0) { "durationSeconds must be positive" }
        require(audioBitsPerSecond >= 0L) { "audioBitsPerSecond must not be negative" }
        require(containerOverheadFraction in 0.0..0.2) { "overhead fraction out of range" }
    }

    /** Bytes available for video after audio and container overhead. */
    public val videoByteBudget: Long
        get() {
            val usable = maxFileBytes * (1.0 - containerOverheadFraction)
            val audioBytes = audioBitsPerSecond * durationSeconds / 8.0
            return (usable - audioBytes).toLong()
        }

    /** Video bitrate that exactly fills the budget. */
    public val targetVideoBitsPerSecond: Long
        get() = (videoByteBudget * 8.0 / durationSeconds).toLong()
}

/** A resolved size plan. */
public data class TwoPassPlan(
    public val strategy: SizeStrategy,
    public val profile: EncodeProfile,
    public val targetVideoBitsPerSecond: Long,
    public val estimatedFileBytes: Long,
    public val passLogName: String,
) {
    /** ffmpeg arguments for pass 1 (analysis, null output) as data. */
    public fun firstPassArguments(inputName: String): List<String> {
        require(strategy == SizeStrategy.TWO_PASS_BITRATE) { "first pass only for two-pass plans" }
        return listOf("ffmpeg", "-hide_banner", "-nostdin", "-y", "-i", inputName) +
            profile.ffmpegArguments() +
            listOf("-pass", "1", "-passlogfile", passLogName, "-an", "-f", "null", "-")
    }

    /** ffmpeg arguments for pass 2 (final encode) as data. */
    public fun secondPassArguments(
        inputName: String,
        outputName: String,
    ): List<String> {
        require(strategy == SizeStrategy.TWO_PASS_BITRATE) { "second pass only for two-pass plans" }
        return listOf("ffmpeg", "-hide_banner", "-nostdin", "-y", "-i", inputName) +
            profile.ffmpegArguments() +
            listOf("-pass", "2", "-passlogfile", passLogName, outputName)
    }
}

/** Pure size-strategy selection. */
public object TwoPassPlanner {
    /**
     * Chooses strategy: hard limits always two-pass; soft limits use
     * CRF+VBV when the CRF estimate exceeds the budget, plain CRF otherwise.
     */
    public fun plan(
        baseProfile: EncodeProfile,
        constraint: SizeConstraint,
        crfEstimatedFileBytes: Long,
    ): TwoPassPlan {
        require(crfEstimatedFileBytes >= 0L) { "estimate must not be negative" }
        require(constraint.videoByteBudget > 0L) { "audio alone exceeds the size limit" }
        val target = constraint.targetVideoBitsPerSecond
        return when {
            constraint.hardLimit ->
                TwoPassPlan(
                    strategy = SizeStrategy.TWO_PASS_BITRATE,
                    profile =
                        baseProfile.copy(
                            rateControl =
                                RateControl.Bitrate(
                                    bitsPerSecond = target,
                                    maxBitsPerSecond = (target * 1.5).toLong(),
                                    bufferBits = target * 2L,
                                ),
                        ),
                    targetVideoBitsPerSecond = target,
                    estimatedFileBytes = constraint.maxFileBytes,
                    passLogName = "ffmpeg2pass",
                )
            crfEstimatedFileBytes > constraint.maxFileBytes ->
                TwoPassPlan(
                    strategy = SizeStrategy.CRF_WITH_VBV_CAP,
                    profile =
                        baseProfile.copy(
                            rateControl =
                                RateControl.Bitrate(
                                    bitsPerSecond = target,
                                    maxBitsPerSecond = (target * 1.25).toLong(),
                                    bufferBits = target,
                                ),
                        ),
                    targetVideoBitsPerSecond = target,
                    estimatedFileBytes = constraint.maxFileBytes,
                    passLogName = "",
                )
            else ->
                TwoPassPlan(
                    strategy = SizeStrategy.CRF_ONLY,
                    profile = baseProfile,
                    targetVideoBitsPerSecond = target,
                    estimatedFileBytes = crfEstimatedFileBytes,
                    passLogName = "",
                )
        }
    }

    /** Minimum duration a size limit can hold at a quality bitrate floor. */
    public fun maxDurationSeconds(
        maxFileBytes: Long,
        minVideoBitsPerSecond: Long,
        audioBitsPerSecond: Long,
    ): Double {
        require(maxFileBytes > 0L && minVideoBitsPerSecond > 0L && audioBitsPerSecond >= 0L) { "bad inputs" }
        return maxFileBytes * 8.0 / (minVideoBitsPerSecond + audioBitsPerSecond)
    }
}
