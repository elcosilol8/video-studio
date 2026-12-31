package com.rotalex.videostudio.core.engine.segments

/**
 * Verification of an encoded segment before it enters the CAS as READY
 * (idea 54). A segment is trusted only when probe evidence matches the
 * plan: codec, dimensions, frame count, first packet keyframe, GOP
 * structure and color tags. Anything else is rejected with named reasons.
 */

/** Probe evidence for one encoded segment, as reported by ffprobe. */
public data class SegmentProbe(
    public val codec: String,
    public val profile: String,
    public val width: Int,
    public val height: Int,
    public val pixelFormat: String,
    public val frameCount: Long,
    public val firstPacketKeyframe: Boolean,
    public val keyframeFrameIndexes: List<Long>,
    public val colorPrimaries: Int,
    public val transferCharacteristics: Int,
    public val matrixCoefficients: Int,
    public val fullRange: Boolean,
    public val byteSize: Long,
    public val durationMicros: Long,
) {
    init {
        require(width > 0 && height > 0) { "probe dimensions must be positive" }
        require(frameCount >= 0L && byteSize >= 0L && durationMicros >= 0L) { "probe sizes must not be negative" }
    }
}

/** Expected segment properties from the plan + encode identity. */
public data class SegmentExpectation(
    public val range: FrameRange,
    public val canvas: CanvasIdentity,
    public val encode: EncodeIdentity,
    public val expectedCodecName: String,
) {
    /** Expected frame count. */
    public val frameCount: Long get() = range.frameCount
}

/** One verification failure, named precisely. */
public sealed interface VerificationProblem {
    /** Codec mismatch. */
    public data class CodecMismatch(
        public val expected: String,
        public val actual: String,
    ) : VerificationProblem

    /** Dimension mismatch. */
    public data class DimensionMismatch(
        public val expectedWidth: Int,
        public val expectedHeight: Int,
        public val actualWidth: Int,
        public val actualHeight: Int,
    ) : VerificationProblem

    /** Frame count mismatch. */
    public data class FrameCountMismatch(
        public val expected: Long,
        public val actual: Long,
    ) : VerificationProblem

    /** First packet is not a keyframe: stream-copy concat would break. */
    public data object FirstPacketNotKeyframe : VerificationProblem

    /** A keyframe inside the segment is off the GOP grid. */
    public data class KeyframeOffGopGrid(
        public val frameIndex: Long,
        public val gopSize: Int,
    ) : VerificationProblem

    /** Expected GOP keyframe missing at [frameIndex] (relative to segment). */
    public data class MissingGopKeyframe(
        public val frameIndex: Long,
    ) : VerificationProblem

    /** Pixel format mismatch. */
    public data class PixelFormatMismatch(
        public val expected: String,
        public val actual: String,
    ) : VerificationProblem

    /** Color description mismatch in [fields]. */
    public data class ColorMismatch(
        public val fields: List<String>,
    ) : VerificationProblem

    /** Empty file. */
    public data object EmptyFile : VerificationProblem

    /** Duration far from frame-count expectation. */
    public data class DurationMismatch(
        public val expectedMicros: Long,
        public val actualMicros: Long,
    ) : VerificationProblem
}

/** Verification verdict. */
public data class VerificationResult(
    public val problems: List<VerificationProblem>,
) {
    /** True when no problem was found. */
    public val isValid: Boolean get() = problems.isEmpty()
}

/** Pure verification logic. */
public object SegmentVerification {
    /**
     * Verifies [probe] against [expectation]. Keyframe indexes in the probe
     * are relative to the segment start. Duration tolerance is one frame.
     */
    public fun verify(
        probe: SegmentProbe,
        expectation: SegmentExpectation,
    ): VerificationResult {
        val problems = mutableListOf<VerificationProblem>()
        if (probe.byteSize == 0L) problems.add(VerificationProblem.EmptyFile)
        if (probe.codec != expectation.expectedCodecName) {
            problems.add(VerificationProblem.CodecMismatch(expectation.expectedCodecName, probe.codec))
        }
        if (probe.width != expectation.canvas.width || probe.height != expectation.canvas.height) {
            problems.add(
                VerificationProblem.DimensionMismatch(
                    expectation.canvas.width,
                    expectation.canvas.height,
                    probe.width,
                    probe.height,
                ),
            )
        }
        if (probe.pixelFormat != expectation.canvas.pixelFormat) {
            problems.add(VerificationProblem.PixelFormatMismatch(expectation.canvas.pixelFormat, probe.pixelFormat))
        }
        if (probe.frameCount != expectation.frameCount) {
            problems.add(VerificationProblem.FrameCountMismatch(expectation.frameCount, probe.frameCount))
        }
        if (!probe.firstPacketKeyframe) problems.add(VerificationProblem.FirstPacketNotKeyframe)
        val gop = expectation.encode.gopSize
        for (keyframe in probe.keyframeFrameIndexes) {
            if (keyframe % gop != 0L) problems.add(VerificationProblem.KeyframeOffGopGrid(keyframe, gop))
        }
        var expectedKeyframe = 0L
        while (expectedKeyframe < expectation.frameCount) {
            if (expectedKeyframe !in probe.keyframeFrameIndexes) {
                problems.add(VerificationProblem.MissingGopKeyframe(expectedKeyframe))
            }
            expectedKeyframe += gop
        }
        val colorFields = mutableListOf<String>()
        if (probe.colorPrimaries != expectation.canvas.colorPrimaries) colorFields.add("primaries")
        if (probe.transferCharacteristics != expectation.canvas.transferCharacteristics) colorFields.add("transfer")
        if (probe.matrixCoefficients != expectation.canvas.matrixCoefficients) colorFields.add("matrix")
        if (probe.fullRange != expectation.canvas.fullRange) colorFields.add("range")
        if (colorFields.isNotEmpty()) problems.add(VerificationProblem.ColorMismatch(colorFields))
        val expectedMicros = expectation.canvas.frameRate.microsForFrames(expectation.frameCount)
        val oneFrameMicros = expectation.canvas.frameRate.microsForFrames(1L)
        if (kotlin.math.abs(probe.durationMicros - expectedMicros) > oneFrameMicros) {
            problems.add(VerificationProblem.DurationMismatch(expectedMicros, probe.durationMicros))
        }
        return VerificationResult(problems)
    }

    /** Expected relative keyframe indexes for a segment of [frameCount] frames. */
    public fun expectedKeyframes(
        frameCount: Long,
        gopSize: Int,
    ): List<Long> {
        require(frameCount >= 0L && gopSize > 0) { "invalid keyframe inputs" }
        val result = mutableListOf<Long>()
        var frame = 0L
        while (frame < frameCount) {
            result.add(frame)
            frame += gopSize
        }
        return result
    }
}
