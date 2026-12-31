package com.rotalex.videostudio.core.engine.encode

/**
 * Quality metrics and acceptance thresholds (idea 72). PSNR/SSIM/VMAF
 * values arrive from measurement tools; this layer owns what they mean:
 * per-rung floors, regression detection against a reference encode, and
 * bits-per-pixel reporting so quality claims stay tied to bitrate.
 */

/** Measured quality of one encode versus its source. */
public data class QualityMeasurement(
    public val psnrDb: Double,
    public val ssim: Double,
    public val vmaf: Double,
    public val videoBytes: Long,
    public val frames: Long,
    public val width: Int,
    public val height: Int,
) {
    init {
        require(psnrDb >= 0.0) { "psnrDb must not be negative" }
        require(ssim in 0.0..1.0) { "ssim must be in [0,1]" }
        require(vmaf in 0.0..100.0) { "vmaf must be in [0,100]" }
        require(videoBytes >= 0L && frames > 0L) { "bad size/frames" }
        require(width > 0 && height > 0) { "dimensions must be positive" }
    }

    /** Bits per pixel actually spent. */
    public val bitsPerPixel: Double
        get() = videoBytes * 8.0 / (frames.toDouble() * width * height)
}

/** Acceptance floors for one rung. */
public data class QualityFloor(
    public val minPsnrDb: Double,
    public val minSsim: Double,
    public val minVmaf: Double,
) {
    init {
        require(minPsnrDb >= 0.0 && minSsim in 0.0..1.0 && minVmaf in 0.0..100.0) { "bad quality floor" }
    }

    /** Metrics below the floor, named. */
    public fun violations(measurement: QualityMeasurement): List<String> {
        val result = mutableListOf<String>()
        if (measurement.psnrDb < minPsnrDb) result.add("psnr ${measurement.psnrDb} < $minPsnrDb")
        if (measurement.ssim < minSsim) result.add("ssim ${measurement.ssim} < $minSsim")
        if (measurement.vmaf < minVmaf) result.add("vmaf ${measurement.vmaf} < $minVmaf")
        return result
    }

    /** True when the measurement meets every floor. */
    public fun accepts(measurement: QualityMeasurement): Boolean = violations(measurement).isEmpty()
}

/** Per-rung floors and regression comparison. */
public object QualityMetrics {
    /** Floor for a ladder rung; proxy is judged leniently, master strictly. */
    public fun floorFor(rung: LadderRung): QualityFloor =
        when (rung) {
            LadderRung.PROXY -> QualityFloor(28.0, 0.90, 65.0)
            LadderRung.DRAFT -> QualityFloor(32.0, 0.94, 78.0)
            LadderRung.FINAL -> QualityFloor(38.0, 0.97, 90.0)
            LadderRung.MASTER -> QualityFloor(42.0, 0.985, 95.0)
        }

    /**
     * Regression verdict versus a reference measurement: quality drop
     * beyond tolerance at equal-or-higher bitrate is a regression; a drop
     * bought with a large bitrate saving is a tradeoff, reported as such.
     */
    public fun regressionVerdict(
        reference: QualityMeasurement,
        candidate: QualityMeasurement,
        vmafTolerance: Double = 1.0,
    ): String {
        require(vmafTolerance >= 0.0) { "vmafTolerance must not be negative" }
        val vmafDelta = candidate.vmaf - reference.vmaf
        val sizeRatio =
            if (reference.videoBytes == 0L) {
                1.0
            } else {
                candidate.videoBytes.toDouble() / reference.videoBytes.toDouble()
            }
        return when {
            vmafDelta >= -vmafTolerance && sizeRatio <= 1.05 -> "ok"
            vmafDelta >= -vmafTolerance && sizeRatio > 1.05 -> "bigger without quality gain"
            vmafDelta < -vmafTolerance && sizeRatio < 0.85 -> "tradeoff: smaller, lower quality"
            else -> "regression"
        }
    }

    /** PSNR from mean squared error; infinite PSNR capped at 60 dB. */
    public fun psnrFromMse(
        mse: Double,
        maxSample: Double = 255.0,
    ): Double {
        require(mse >= 0.0 && maxSample > 0.0) { "bad mse/maxSample" }
        if (mse == 0.0) return 60.0
        val psnr = 20.0 * kotlin.math.log10(maxSample) - 10.0 * kotlin.math.log10(mse)
        return minOf(psnr, 60.0)
    }
}
