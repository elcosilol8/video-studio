package com.rotalex.videostudio.core.engine.encode

import com.rotalex.videostudio.core.engine.segments.FrameRate

/**
 * Bandwidth and memory arithmetic for rawvideo pipes (idea 57).
 * All sizes are exact Long bytes; rates are doubles only at the final
 * presentation step. The point is deciding, before spawning anything,
 * whether a pipe fits memory and whether PNG intermediates would have
 * cost more disk traffic than the pipe costs RAM bandwidth.
 */

/** Bandwidth figures for one pipe configuration. */
public data class BandwidthReport(
    public val frameBytes: Long,
    public val bytesPerSecond: Double,
    public val totalBytes: Long,
    public val queueBytes: Long,
    public val pngSequenceBytesEstimate: Long,
) {
    /** Pipe throughput in MiB/s. */
    public val mebibytesPerSecond: Double get() = bytesPerSecond / 1048576.0

    /** Disk traffic avoided versus writing then reading a PNG sequence. */
    public val diskTrafficAvoidedBytes: Long get() = pngSequenceBytesEstimate * 2L

    /** Ratio of PNG-sequence bytes to raw pipe bytes (compression benefit). */
    public val pngCompressionRatio: Double
        get() = if (totalBytes == 0L) 0.0 else pngSequenceBytesEstimate.toDouble() / totalBytes.toDouble()
}

/** Pure bandwidth/memory calculations. */
public object PipeBandwidth {
    /**
     * Typical PNG size as a fraction of raw RGBA for flat motion-graphics
     * frames. Measured-order estimate, deliberately a named constant so a
     * measured value can replace it without hunting literals.
     */
    public const val TYPICAL_PNG_FRACTION_OF_RGBA: Double = 0.08

    /** Full report for [plan]; [pngFractionOfRaw] overrides the PNG estimate. */
    public fun report(
        plan: RawVideoPipePlan,
        pngFractionOfRaw: Double = TYPICAL_PNG_FRACTION_OF_RGBA,
    ): BandwidthReport {
        require(pngFractionOfRaw in 0.0..1.0) { "pngFractionOfRaw must be in [0,1]" }
        return BandwidthReport(
            frameBytes = plan.frameBytes,
            bytesPerSecond = plan.realtimeBytesPerSecond(),
            totalBytes = plan.totalBytes,
            queueBytes = plan.queueBytes,
            pngSequenceBytesEstimate = (plan.totalBytes * pngFractionOfRaw).toLong(),
        )
    }

    /** Bytes for [frames] frames of [width]x[height] in [format]. */
    public fun bytesForFrames(
        format: PixelFormat,
        width: Int,
        height: Int,
        frames: Long,
    ): Long {
        require(frames >= 0L) { "frames must not be negative" }
        return format.frameBytes(width, height) * frames
    }

    /** Sustained bytes/second at [frameRate]. */
    public fun bytesPerSecond(
        format: PixelFormat,
        width: Int,
        height: Int,
        frameRate: FrameRate,
    ): Double = format.frameBytes(width, height) * frameRate.fps

    /**
     * Largest queue (in frames) whose bytes fit [memoryBudgetBytes],
     * at least 1 so progress is always possible.
     */
    public fun maxQueueFrames(
        plan: RawVideoPipePlan,
        memoryBudgetBytes: Long,
    ): Int {
        require(memoryBudgetBytes > 0L) { "memoryBudgetBytes must be positive" }
        val frames = memoryBudgetBytes / plan.frameBytes
        return frames.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Seconds to move [bytes] at [bytesPerSecond]; the pipe is never the
     * bottleneck when this is far below encode time.
     */
    public fun transferSeconds(
        bytes: Long,
        bytesPerSecond: Double,
    ): Double {
        require(bytes >= 0L && bytesPerSecond > 0.0) { "invalid transfer inputs" }
        return bytes / bytesPerSecond
    }

    /**
     * Whether realtime pipe throughput fits a memory-bandwidth budget with
     * [headroomFraction] spare (renderer + encoder also touch the frames).
     */
    public fun fitsMemoryBandwidth(
        plan: RawVideoPipePlan,
        budgetBytesPerSecond: Double,
        headroomFraction: Double = 0.5,
    ): Boolean {
        require(budgetBytesPerSecond > 0.0) { "budget must be positive" }
        require(headroomFraction in 0.0..0.95) { "headroomFraction must be in [0,0.95]" }
        // Frame is written by renderer, read by encoder, read again by codec:
        // three touches is the honest multiplier.
        return plan.realtimeBytesPerSecond() * 3.0 <= budgetBytesPerSecond * (1.0 - headroomFraction)
    }

    /** Human-readable byte size, binary units, one decimal. */
    public fun formatBytes(bytes: Long): String {
        require(bytes >= 0L) { "bytes must not be negative" }
        val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return if (unit == 0) "$bytes B" else String.format("%.1f %s", value, units[unit])
    }
}
