package com.rotalex.videostudio.core.engine.encode

import com.rotalex.videostudio.core.engine.segments.FrameRate

/**
 * Rawvideo pipe plan (idea 57): frames stream from the renderer into
 * ffmpeg stdin as rawvideo instead of a PNG sequence on disk. The plan is
 * data: dimensions, format, frame rate, buffering and the exact ffmpeg
 * input arguments. Execution (process spawn, writer thread) lives above
 * this layer; correctness of sizes and rates is decided here.
 */

/** Backpressure policy when the encoder consumes slower than the renderer. */
public enum class PipeBackpressure {
    /** Renderer blocks: bounded memory, deterministic, default. */
    BLOCK_RENDERER,

    /** Bounded queue then block: absorbs encoder jitter. */
    BOUNDED_QUEUE,

    /** Drop frames: only legal for live preview, never for export. */
    DROP_FRAMES_PREVIEW_ONLY,
}

/** Complete rawvideo pipe configuration. */
public data class RawVideoPipePlan(
    public val width: Int,
    public val height: Int,
    public val pixelFormat: PixelFormat,
    public val frameRate: FrameRate,
    public val totalFrames: Long,
    public val queueFrames: Int = 4,
    public val backpressure: PipeBackpressure = PipeBackpressure.BOUNDED_QUEUE,
) {
    init {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        require(totalFrames >= 0L) { "totalFrames must not be negative" }
        require(queueFrames >= 0) { "queueFrames must not be negative" }
        // Validates even-dimension requirements eagerly.
        pixelFormat.frameBytes(width, height)
    }

    /** Bytes of one raw frame on the pipe. */
    public val frameBytes: Long get() = pixelFormat.frameBytes(width, height)

    /** Total bytes that will cross the pipe. */
    public val totalBytes: Long get() = frameBytes * totalFrames

    /** Peak queued bytes under the configured backpressure. */
    public val queueBytes: Long
        get() =
            when (backpressure) {
                PipeBackpressure.BLOCK_RENDERER -> frameBytes
                PipeBackpressure.BOUNDED_QUEUE -> frameBytes * (queueFrames + 1L)
                PipeBackpressure.DROP_FRAMES_PREVIEW_ONLY -> frameBytes * 2L
            }

    /** Sustained pipe throughput required to keep up with realtime. */
    public fun realtimeBytesPerSecond(): Double = frameBytes * frameRate.fps

    /** ffmpeg input arguments for the rawvideo stdin pipe (data). */
    public fun ffmpegInputArguments(): List<String> =
        listOf(
            "-f",
            "rawvideo",
            "-pix_fmt",
            pixelFormat.ffmpegName,
            "-s",
            width.toString() + "x" + height.toString(),
            "-r",
            frameRate.numerator.toString() + "/" + frameRate.denominator.toString(),
            "-i",
            "pipe:0",
        )

    /** True when this plan is legal for a deterministic export. */
    public val isExportLegal: Boolean get() = backpressure != PipeBackpressure.DROP_FRAMES_PREVIEW_ONLY
}

/** Validation of a produced frame buffer against the plan. */
public object RawFrameValidation {
    /** Result of checking one frame buffer. */
    public sealed interface Result {
        /** Buffer size matches the plan exactly. */
        public data object Ok : Result

        /** Buffer size differs; [expected] vs [actual] bytes. */
        public data class WrongSize(
            public val expected: Long,
            public val actual: Long,
        ) : Result
    }

    /** Checks [actualBytes] against [plan]. */
    public fun check(
        plan: RawVideoPipePlan,
        actualBytes: Long,
    ): Result = if (actualBytes == plan.frameBytes) Result.Ok else Result.WrongSize(plan.frameBytes, actualBytes)

    /**
     * Frames contained in [streamBytes] and leftover bytes. A nonzero
     * remainder at EOF means a truncated final frame: hard error upstream.
     */
    public fun framesInStream(
        plan: RawVideoPipePlan,
        streamBytes: Long,
    ): Pair<Long, Long> {
        require(streamBytes >= 0L) { "streamBytes must not be negative" }
        return (streamBytes / plan.frameBytes) to (streamBytes % plan.frameBytes)
    }
}
