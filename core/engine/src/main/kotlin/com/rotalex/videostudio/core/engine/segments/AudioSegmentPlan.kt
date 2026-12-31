package com.rotalex.videostudio.core.engine.segments

/**
 * Audio alignment for segmented renders (idea 54). Video segments cut on
 * GOP boundaries; audio must cut on sample boundaries that line up with
 * the same timeline instants, accounting for AAC priming delay. This plan
 * computes exact sample ranges per segment so concat has no drift, gap
 * or overlap, and loudness normalization targets are carried as data.
 */

/** Audio format identity. */
public data class AudioFormat(
    public val sampleRate: Int = 48000,
    public val channels: Int = 2,
    public val codec: String = "aac",
    public val primingSamples: Int = 1024,
) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(channels in 1..8) { "channels must be in 1..8" }
        require(codec.isNotBlank()) { "codec required" }
        require(primingSamples >= 0) { "primingSamples must not be negative" }
    }

    /** Samples per AAC frame (1024) or Opus frame; priming default follows AAC. */
    public val samplesPerFrame: Int get() = if (codec == "aac") 1024 else 960
}

/** Loudness target carried through the ladder (EBU R128 style values). */
public data class LoudnessTarget(
    public val integratedLufs: Double = -14.0,
    public val truePeakDbtp: Double = -1.0,
    public val loudnessRangeLu: Double = 11.0,
) {
    init {
        require(integratedLufs in -70.0..0.0) { "integratedLufs out of range" }
        require(truePeakDbtp in -9.0..0.0) { "truePeakDbtp out of range" }
        require(loudnessRangeLu >= 0.0) { "loudnessRangeLu must not be negative" }
    }

    /** ffmpeg loudnorm filter argument as data. */
    public fun loudnormFilter(): String = "loudnorm=I=" + integratedLufs + ":TP=" + truePeakDbtp + ":LRA=" + loudnessRangeLu

    public companion object {
        /** Social-video default: -14 LUFS integrated. */
        public val SOCIAL: LoudnessTarget = LoudnessTarget(-14.0, -1.0, 11.0)

        /** Broadcast default: -23 LUFS integrated. */
        public val BROADCAST: LoudnessTarget = LoudnessTarget(-23.0, -1.0, 7.0)

        /** Podcast default: -16 LUFS integrated. */
        public val PODCAST: LoudnessTarget = LoudnessTarget(-16.0, -1.0, 11.0)
    }
}

/** Sample-exact audio range for one video segment. */
public data class AudioSegmentRange(
    public val segmentIndex: Int,
    public val startSample: Long,
    public val endSampleExclusive: Long,
    public val primingToTrimSamples: Int,
) {
    init {
        require(segmentIndex >= 0) { "segmentIndex must not be negative" }
        require(startSample >= 0L && endSampleExclusive >= startSample) { "bad sample range" }
        require(primingToTrimSamples >= 0) { "primingToTrimSamples must not be negative" }
    }

    /** Sample count in this segment. */
    public val sampleCount: Long get() = endSampleExclusive - startSample
}

/** Pure audio segment planning. */
public object AudioSegmentPlan {
    /**
     * Sample index of a video frame boundary: exact rational math,
     * rounded to nearest sample. Consecutive segments share the boundary
     * sample index, so ranges tile without drift at any frame rate.
     */
    public fun sampleAtFrame(
        frame: Long,
        frameRate: FrameRate,
        sampleRate: Int,
    ): Long {
        require(frame >= 0L && sampleRate > 0) { "invalid sampleAtFrame inputs" }
        val numerator = frame * sampleRate.toLong() * frameRate.denominator
        val denominator = frameRate.numerator.toLong()
        return (numerator + denominator / 2L) / denominator
    }

    /** Audio ranges tiling a whole segment plan. */
    public fun rangesFor(
        plan: SegmentPlan,
        format: AudioFormat,
    ): List<AudioSegmentRange> =
        plan.segments.map { segment ->
            AudioSegmentRange(
                segmentIndex = segment.index,
                startSample = sampleAtFrame(segment.range.startFrame, plan.frameRate, format.sampleRate),
                endSampleExclusive = sampleAtFrame(segment.range.endFrameExclusive, plan.frameRate, format.sampleRate),
                primingToTrimSamples = if (segment.index == 0) format.primingSamples else 0,
            )
        }

    /** Total samples for the plan; equals the last segment end. */
    public fun totalSamples(
        plan: SegmentPlan,
        format: AudioFormat,
    ): Long = sampleAtFrame(plan.totalFrames, plan.frameRate, format.sampleRate)

    /**
     * Drift between audio end and video end in samples. By construction
     * this is at most half a sample of rounding; anything larger means a
     * bug upstream, and this function exists to catch it in tests.
     */
    public fun endDriftSamples(
        plan: SegmentPlan,
        format: AudioFormat,
    ): Long {
        val ranges = rangesFor(plan, format)
        if (ranges.isEmpty()) return 0L
        val ideal =
            plan.totalFrames.toDouble() * format.sampleRate *
                plan.frameRate.denominator / plan.frameRate.numerator
        return ranges.last().endSampleExclusive - ideal.toLong()
    }

    /** ffmpeg audio trim arguments for one segment range, as data. */
    public fun trimArguments(
        range: AudioSegmentRange,
        format: AudioFormat,
    ): List<String> {
        val startSeconds = range.startSample.toDouble() / format.sampleRate
        val durationSeconds = range.sampleCount.toDouble() / format.sampleRate
        return listOf(
            "-ss",
            String.format(java.util.Locale.US, "%.6f", startSeconds),
            "-t",
            String.format(java.util.Locale.US, "%.6f", durationSeconds),
        )
    }
}
