package com.rotalex.videostudio.core.engine.engine2.encode

import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict

/**
 * Segment concatenation and output verification.
 *
 * Encoded segments are joined into the final file. Joining is only valid
 * when every segment shares codec parameters and starts at a keyframe;
 * this module proves those preconditions and plans the join (stream copy
 * vs re-encode), then verifies the joined output against expectations
 * (duration, frame count, loudness) before it may be published.
 */

data class SegmentOutput(
    val segment: EncodeSegment,
    val actualBytes: Long,
    val actualFrames: Long,
    val startsWithKeyframe: Boolean,
    val codecParametersDigest: String,
) {
    init {
        require(actualBytes >= 0 && actualFrames >= 0)
    }

    val frameCountMatches: Boolean get() = actualFrames == segment.frames
}

enum class ConcatStrategy { STREAM_COPY, REENCODE }

data class ConcatPlan(
    val strategy: ConcatStrategy,
    val segments: List<SegmentOutput>,
    val totalFrames: Long,
    val totalEstimatedBytes: Long,
    val reasons: List<String>,
) {
    fun render(): String =
        buildString {
            appendLine("concat strategy=$strategy segments=${segments.size} frames=$totalFrames bytes~$totalEstimatedBytes")
            reasons.forEach { appendLine("  $it") }
        }
}

object ConcatPlanner {
    fun plan(
        outputs: List<SegmentOutput>,
        total: FrameRange,
    ): Outcome<ConcatPlan> {
        if (outputs.isEmpty()) {
            return Outcome.err(StateConflict("concat", "segments present", "none"))
        }
        val sorted = outputs.sortedBy { it.segment.index }
        val reasons = mutableListOf<String>()
        var strategy = ConcatStrategy.STREAM_COPY

        // Coverage and contiguity.
        if (sorted
                .first()
                .segment.range.start != total.start
        ) {
            return Outcome.err(
                StateConflict("concat", "starts at ${total.start}", "starts at ${sorted.first().segment.range.start}"),
            )
        }
        if (sorted
                .last()
                .segment.range.endExclusive != total.endExclusive
        ) {
            return Outcome.err(
                StateConflict("concat", "ends at ${total.endExclusive}", "ends at ${sorted.last().segment.range.endExclusive}"),
            )
        }
        for (i in 1 until sorted.size) {
            if (sorted[i].segment.range.start != sorted[i - 1].segment.range.endExclusive) {
                return Outcome.err(StateConflict("concat", "contiguous segments", "gap/overlap at segment $i"))
            }
        }
        // Frame counts must match plan exactly; a short segment means a
        // truncated encode that stream copy would silently propagate.
        val mismatched = sorted.filter { !it.frameCountMatches }
        if (mismatched.isNotEmpty()) {
            return Outcome.err(
                StateConflict(
                    "concat",
                    "exact frame counts",
                    "segments ${mismatched.map { it.segment.index }} have wrong frame counts",
                ),
            )
        }
        val digests = sorted.map { it.codecParametersDigest }.distinct()
        if (digests.size > 1) {
            strategy = ConcatStrategy.REENCODE
            reasons += "codec parameters differ across segments (${digests.size} variants): re-encode required"
        }
        val nonKeyframe = sorted.drop(1).filter { !it.startsWithKeyframe }
        if (nonKeyframe.isNotEmpty()) {
            strategy = ConcatStrategy.REENCODE
            reasons += "segments ${nonKeyframe.map { it.segment.index }} do not start with a keyframe"
        }
        val profiles = sorted.map { it.segment.profile.identity() }.distinct()
        if (profiles.size > 1) {
            strategy = ConcatStrategy.REENCODE
            reasons += "mixed encode profiles: $profiles"
        }
        if (strategy == ConcatStrategy.STREAM_COPY) {
            reasons += "uniform codec parameters and keyframe-aligned segments: stream copy is lossless"
        }
        return Outcome.ok(
            ConcatPlan(
                strategy = strategy,
                segments = sorted,
                totalFrames = sorted.sumOf { it.actualFrames },
                totalEstimatedBytes = sorted.sumOf { it.actualBytes },
                reasons = reasons,
            ),
        )
    }
}

/** Loudness measurement summary (EBU R128 style values, supplied by probe). */
data class Loudness(
    val integratedLufs: Double,
    val truePeakDbtp: Double,
    val loudnessRangeLu: Double,
)

data class OutputExpectation(
    val totalFrames: Long,
    val durationMillis: Long,
    val durationToleranceMillis: Long,
    val width: Int,
    val height: Int,
    val targetLufs: Double,
    val lufsTolerance: Double,
    val maxTruePeakDbtp: Double,
    val hasAudio: Boolean,
    val hasVideo: Boolean,
)

data class OutputProbe(
    val frames: Long,
    val durationMillis: Long,
    val width: Int,
    val height: Int,
    val loudness: Loudness?,
    val hasAudio: Boolean,
    val hasVideo: Boolean,
    val fileBytes: Long,
)

data class VerificationResult(
    val ok: Boolean,
    val problems: List<String>,
    val warnings: List<String>,
) {
    fun render(): String =
        buildString {
            appendLine("output verification ok=$ok")
            problems.forEach { appendLine("  FAIL $it") }
            warnings.forEach { appendLine("  warn $it") }
        }
}

object OutputVerifier {
    /**
     * The publish gate for a finished file: exact frames, duration within
     * tolerance, exact dimensions, loudness at target (the factory
     * standard is -14 LUFS), true peak below ceiling.
     */
    fun verify(
        expectation: OutputExpectation,
        probe: OutputProbe,
    ): VerificationResult {
        val problems = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        if (probe.frames != expectation.totalFrames) {
            problems += "frame count ${probe.frames} != expected ${expectation.totalFrames}"
        }
        val durationDelta = kotlin.math.abs(probe.durationMillis - expectation.durationMillis)
        if (durationDelta > expectation.durationToleranceMillis) {
            problems += "duration ${probe.durationMillis}ms off by ${durationDelta}ms " +
                "(tolerance ${expectation.durationToleranceMillis}ms)"
        }
        if (probe.width != expectation.width || probe.height != expectation.height) {
            problems += "dimensions ${probe.width}x${probe.height} != ${expectation.width}x${expectation.height}"
        }
        if (expectation.hasVideo && !probe.hasVideo) problems += "missing video stream"
        if (expectation.hasAudio && !probe.hasAudio) problems += "missing audio stream"
        if (probe.fileBytes <= 0) problems += "empty output file"
        if (expectation.hasAudio) {
            val loudness = probe.loudness
            if (loudness == null) {
                problems += "no loudness measurement for audio output"
            } else {
                val lufsDelta = kotlin.math.abs(loudness.integratedLufs - expectation.targetLufs)
                if (lufsDelta > expectation.lufsTolerance) {
                    problems += "loudness ${loudness.integratedLufs} LUFS off target " +
                        "${expectation.targetLufs} by ${"%.2f".format(lufsDelta)} LU"
                }
                if (loudness.truePeakDbtp > expectation.maxTruePeakDbtp) {
                    problems += "true peak ${loudness.truePeakDbtp} dBTP above ceiling ${expectation.maxTruePeakDbtp}"
                }
                if (loudness.loudnessRangeLu > 20.0) {
                    warnings += "loudness range ${loudness.loudnessRangeLu} LU is very wide for short-form"
                }
            }
        }
        return VerificationResult(problems.isEmpty(), problems, warnings)
    }

    /** Factory expectation for a vertical reel. */
    fun reelExpectation(
        frames: Long,
        durationMillis: Long,
    ): OutputExpectation =
        OutputExpectation(
            totalFrames = frames,
            durationMillis = durationMillis,
            durationToleranceMillis = 100,
            width = 1080,
            height = 1920,
            targetLufs = -14.0,
            lufsTolerance = 1.0,
            maxTruePeakDbtp = -1.0,
            hasAudio = true,
            hasVideo = true,
        )
}
