package com.rotalex.videostudio.core.engine.encode

/**
 * PNG sequence vs rawvideo pipe decision (idea 57), driven by a measured
 * fraction instead of folklore: render a sample, measure what share of
 * wall time PNG write+read+decode actually takes, and choose the pipe
 * when that share crosses a threshold or when disk space cannot hold the
 * sequence. The decision record keeps the measurements that justified it.
 */

/** Chosen frame transport between renderer and encoder. */
public enum class FrameTransport { PNG_SEQUENCE, RAWVIDEO_PIPE }

/** Measured inputs to the decision. Times are wall milliseconds. */
public data class TransportMeasurements(
    public val sampleFrames: Int,
    public val renderMillis: Long,
    public val pngWriteMillis: Long,
    public val pngReadDecodeMillis: Long,
    public val encodeMillis: Long,
    public val pngBytesPerFrame: Long,
    public val totalFrames: Long,
    public val freeDiskBytes: Long,
) {
    init {
        require(sampleFrames > 0) { "sampleFrames must be positive" }
        require(renderMillis >= 0L && pngWriteMillis >= 0L && pngReadDecodeMillis >= 0L && encodeMillis >= 0L) {
            "times must not be negative"
        }
        require(pngBytesPerFrame >= 0L && totalFrames >= 0L && freeDiskBytes >= 0L) { "sizes must not be negative" }
    }

    /** PNG handling share of the measured pipeline wall time, in [0,1]. */
    public val pngTimeFraction: Double
        get() {
            val total = renderMillis + pngWriteMillis + pngReadDecodeMillis + encodeMillis
            return if (total == 0L) 0.0 else (pngWriteMillis + pngReadDecodeMillis).toDouble() / total.toDouble()
        }

    /** Projected PNG sequence size for the whole render. */
    public val projectedPngBytes: Long get() = pngBytesPerFrame * totalFrames

    /** True when the PNG sequence cannot fit the free disk. */
    public val pngExceedsDisk: Boolean get() = projectedPngBytes > freeDiskBytes
}

/** Decision with its justification, stored in the render report. */
public data class TransportDecision(
    public val transport: FrameTransport,
    public val pngTimeFraction: Double,
    public val threshold: Double,
    public val reason: String,
    public val projectedPngBytes: Long,
)

/** Pure decision rule. */
public object PipeDecision {
    /** Default PNG-time share above which the pipe wins. */
    public const val DEFAULT_PNG_FRACTION_THRESHOLD: Double = 0.15

    /**
     * Chooses transport. Disk impossibility overrides everything; then the
     * measured PNG fraction; a pipe also requires export-legal backpressure
     * upstream, which the caller guarantees by construction of the plan.
     */
    public fun decide(
        measurements: TransportMeasurements,
        threshold: Double = DEFAULT_PNG_FRACTION_THRESHOLD,
        forcePngForDebugging: Boolean = false,
    ): TransportDecision {
        require(threshold in 0.0..1.0) { "threshold must be in [0,1]" }
        val fraction = measurements.pngTimeFraction
        return when {
            forcePngForDebugging ->
                TransportDecision(
                    FrameTransport.PNG_SEQUENCE,
                    fraction,
                    threshold,
                    "forced PNG sequence for frame inspection",
                    measurements.projectedPngBytes,
                )
            measurements.pngExceedsDisk ->
                TransportDecision(
                    FrameTransport.RAWVIDEO_PIPE,
                    fraction,
                    threshold,
                    "PNG sequence (${measurements.projectedPngBytes} B) exceeds free disk (${measurements.freeDiskBytes} B)",
                    measurements.projectedPngBytes,
                )
            fraction >= threshold ->
                TransportDecision(
                    FrameTransport.RAWVIDEO_PIPE,
                    fraction,
                    threshold,
                    "measured PNG handling fraction $fraction >= threshold $threshold",
                    measurements.projectedPngBytes,
                )
            else ->
                TransportDecision(
                    FrameTransport.PNG_SEQUENCE,
                    fraction,
                    threshold,
                    "measured PNG handling fraction $fraction below threshold $threshold; PNG keeps frames inspectable",
                    measurements.projectedPngBytes,
                )
        }
    }

    /**
     * Extrapolates sample measurements to the full render, scaling times
     * linearly by frame count. Used to report projected savings.
     */
    public fun projectedSavingsMillis(measurements: TransportMeasurements): Long {
        if (measurements.sampleFrames == 0) return 0L
        val perFramePng = (measurements.pngWriteMillis + measurements.pngReadDecodeMillis).toDouble() / measurements.sampleFrames
        return (perFramePng * measurements.totalFrames).toLong()
    }
}
