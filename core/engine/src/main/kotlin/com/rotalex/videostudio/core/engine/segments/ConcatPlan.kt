package com.rotalex.videostudio.core.engine.segments

/**
 * Stream-copy concatenation plan (idea 54).
 *
 * Because every segment starts on a GOP boundary with a keyframe and shares
 * codec parameters, the final mux is a concat-demuxer stream copy: no
 * re-encode, no generation loss, cost proportional to bytes copied. This
 * file models that plan as data and validates the preconditions that make
 * stream copy legal, instead of discovering them inside ffmpeg.
 */

/** Container/codec parameters that must match across segments for stream copy. */
public data class SegmentStreamParameters(
    public val codec: String,
    public val profile: String,
    public val level: String,
    public val width: Int,
    public val height: Int,
    public val pixelFormat: String,
    public val frameRate: FrameRate,
    public val timebaseNumerator: Int,
    public val timebaseDenominator: Int,
    public val colorPrimaries: Int,
    public val transferCharacteristics: Int,
    public val matrixCoefficients: Int,
    public val fullRange: Boolean,
    public val audioCodec: String = "",
    public val audioSampleRate: Int = 0,
    public val audioChannels: Int = 0,
) {
    init {
        require(codec.isNotBlank() && profile.isNotBlank()) { "codec/profile required" }
        require(width > 0 && height > 0) { "dimensions must be positive" }
        require(timebaseNumerator > 0 && timebaseDenominator > 0) { "timebase must be positive" }
        require(audioSampleRate >= 0 && audioChannels >= 0) { "audio parameters must not be negative" }
    }

    /** Fields that differ from [other], named for error reporting. */
    public fun differences(other: SegmentStreamParameters): List<String> {
        val diffs = mutableListOf<String>()
        if (codec != other.codec) diffs.add("codec")
        if (profile != other.profile) diffs.add("profile")
        if (level != other.level) diffs.add("level")
        if (width != other.width) diffs.add("width")
        if (height != other.height) diffs.add("height")
        if (pixelFormat != other.pixelFormat) diffs.add("pixelFormat")
        if (frameRate != other.frameRate) diffs.add("frameRate")
        if (timebaseNumerator != other.timebaseNumerator || timebaseDenominator != other.timebaseDenominator) diffs.add("timebase")
        if (colorPrimaries != other.colorPrimaries) diffs.add("colorPrimaries")
        if (transferCharacteristics != other.transferCharacteristics) diffs.add("transferCharacteristics")
        if (matrixCoefficients != other.matrixCoefficients) diffs.add("matrixCoefficients")
        if (fullRange != other.fullRange) diffs.add("fullRange")
        if (audioCodec != other.audioCodec) diffs.add("audioCodec")
        if (audioSampleRate != other.audioSampleRate) diffs.add("audioSampleRate")
        if (audioChannels != other.audioChannels) diffs.add("audioChannels")
        return diffs
    }
}

/** One input of the concat: CAS object plus its place on the output timeline. */
public data class ConcatInput(
    public val segmentIndex: Int,
    public val key: CasKey,
    public val range: FrameRange,
    public val byteSize: Long,
    public val startsWithKeyframe: Boolean,
    public val parameters: SegmentStreamParameters,
) {
    init {
        require(segmentIndex >= 0) { "segmentIndex must not be negative" }
        require(byteSize > 0L) { "concat input must have bytes" }
    }
}

/** A concat precondition violation, precise enough to act on. */
public sealed interface ConcatProblem {
    /** Segment [segmentIndex] does not start with a keyframe. */
    public data class MissingKeyframe(
        public val segmentIndex: Int,
    ) : ConcatProblem

    /** Segment [segmentIndex] stream parameters differ in [fields]. */
    public data class ParameterMismatch(
        public val segmentIndex: Int,
        public val fields: List<String>,
    ) : ConcatProblem

    /** Timeline gap/overlap before segment [segmentIndex]. */
    public data class TimelineDiscontinuity(
        public val segmentIndex: Int,
        public val expectedStart: Long,
        public val actualStart: Long,
    ) : ConcatProblem

    /** Segment [segmentIndex] is not GOP-aligned at its start. */
    public data class NotGopAligned(
        public val segmentIndex: Int,
        public val startFrame: Long,
    ) : ConcatProblem

    /** No inputs at all. */
    public data object EmptyPlan : ConcatProblem
}

/** Validated concat plan, ready to render as an ffmpeg command (as data). */
public data class ConcatPlan(
    public val inputs: List<ConcatInput>,
    public val outputName: String,
    public val gopSize: Int,
    public val frameRate: FrameRate,
) {
    init {
        require(outputName.isNotBlank()) { "outputName required" }
        require(gopSize > 0) { "gopSize must be positive" }
    }

    /** Total output frames. */
    public val totalFrames: Long get() = inputs.sumOf { it.range.frameCount }

    /** Total bytes copied by the stream-copy mux. */
    public val totalBytes: Long get() = inputs.sumOf { it.byteSize }

    /** Output duration in microseconds. */
    public val durationMicros: Long get() = frameRate.microsForFrames(totalFrames)

    /** All precondition violations; empty means stream copy is legal. */
    public fun validate(): List<ConcatProblem> {
        if (inputs.isEmpty()) return listOf(ConcatProblem.EmptyPlan)
        val problems = mutableListOf<ConcatProblem>()
        val reference = inputs.first().parameters
        var cursor = 0L
        for (input in inputs) {
            if (!input.startsWithKeyframe) problems.add(ConcatProblem.MissingKeyframe(input.segmentIndex))
            if (input.range.startFrame % gopSize != 0L && input.segmentIndex != inputs.lastIndex) {
                // Only interior starts must be aligned; the tail start is also a
                // segment start, so in practice every start except a trimmed
                // final segment is checked by the planner already.
                problems.add(ConcatProblem.NotGopAligned(input.segmentIndex, input.range.startFrame))
            }
            if (input.range.startFrame != cursor) {
                problems.add(ConcatProblem.TimelineDiscontinuity(input.segmentIndex, cursor, input.range.startFrame))
            }
            val diffs = reference.differences(input.parameters)
            if (diffs.isNotEmpty()) problems.add(ConcatProblem.ParameterMismatch(input.segmentIndex, diffs))
            cursor = input.range.endFrameExclusive
        }
        return problems
    }

    /** True when [validate] finds nothing. */
    public fun isValid(): Boolean = validate().isEmpty()

    /**
     * ffmpeg concat-demuxer list file content. Paths come from [pathFor] so
     * the caller controls CAS layout; single quotes are escaped per ffmpeg
     * concat syntax.
     */
    public fun concatListContent(pathFor: (CasKey) -> String): String {
        val sb = StringBuilder()
        for (input in inputs) {
            val path = pathFor(input.key).replace("'", "'\\''")
            sb.append("file '").append(path).append("'\n")
        }
        return sb.toString()
    }

    /**
     * ffmpeg argument vector (data, not a shell string): concat demuxer in,
     * stream copy out, faststart for progressive playback.
     */
    public fun ffmpegArguments(concatListPath: String): List<String> =
        listOf(
            "ffmpeg",
            "-hide_banner",
            "-nostdin",
            "-y",
            "-f",
            "concat",
            "-safe",
            "0",
            "-i",
            concatListPath,
            "-map",
            "0",
            "-c",
            "copy",
            "-movflags",
            "+faststart",
            outputName,
        )

    /** Estimated mux wall time at [copyBytesPerSecond] sustained throughput. */
    public fun estimatedMuxMillis(copyBytesPerSecond: Long): Long {
        require(copyBytesPerSecond > 0L) { "throughput must be positive" }
        return (totalBytes * 1000L + copyBytesPerSecond - 1L) / copyBytesPerSecond
    }
}

/** Builds concat plans from manifests. */
public object ConcatPlans {
    /**
     * Builds a plan from a complete manifest. [parametersFor] supplies the
     * probed stream parameters per entry; [keyframeFor] the probe result.
     * Throws when the manifest is incomplete: concat never guesses.
     */
    public fun fromManifest(
        manifest: SegmentManifest,
        outputName: String,
        parametersFor: (ManifestEntry) -> SegmentStreamParameters,
        keyframeFor: (ManifestEntry) -> Boolean = { true },
    ): ConcatPlan {
        require(manifest.isComplete()) {
            "manifest incomplete: missing segments ${manifest.missingEntries().map { it.segmentIndex }}"
        }
        val inputs =
            manifest.entries.map { entry ->
                ConcatInput(entry.segmentIndex, entry.key, entry.range, entry.byteSize, keyframeFor(entry), parametersFor(entry))
            }
        return ConcatPlan(inputs, outputName, manifest.gopSize, manifest.frameRate)
    }
}
