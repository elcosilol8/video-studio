package com.rotalex.videostudio.core.engine.engine2.sync

import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.core.Rational
import com.rotalex.videostudio.core.engine.engine2.core.Stats
import kotlin.math.abs

/**
 * Audio/video synchronization for the strict engine.
 *
 * Audio is sample-exact (48 kHz), video is frame-exact (rational fps).
 * This module converts between the two domains without float drift,
 * measures drift from observed sync points, and plans correction
 * (resample ratio or frame drop/dup) that keeps lip-sync inside a
 * declared tolerance over the whole render, not just at the start.
 */

data class AudioFormat(
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int = 16,
) {
    init {
        require(sampleRate in setOf(22050, 44100, 48000, 96000))
        require(channels in 1..8)
        require(bitsPerSample in setOf(16, 24, 32))
    }

    val bytesPerFrame: Int get() = channels * bitsPerSample / 8

    fun bytesForSamples(samples: Long): Long = samples * bytesPerFrame

    companion object {
        val STEREO_48K = AudioFormat(48000, 2)
        val MONO_48K = AudioFormat(48000, 1)
    }
}

class AvTimeline(
    val frameRate: FrameRate,
    val audio: AudioFormat,
) {
    /** Exact sample index where a video frame starts (floor). */
    fun sampleAtFrame(frame: Long): Long = (Rational(frame * audio.sampleRate.toLong(), 1) / frameRate.rate).floorToLong()

    /** Exact frame containing an audio sample (floor). */
    fun frameAtSample(sample: Long): Long = (Rational(sample, audio.sampleRate.toLong()) * frameRate.rate).floorToLong()

    /** Samples spanned by [frames] video frames, exact rational. */
    fun samplesForFrames(frames: Long): Rational = Rational(frames * audio.sampleRate.toLong(), 1) / frameRate.rate

    /**
     * Per-frame sample counts for a range, distributing the fractional
     * remainder deterministically (Bresenham-style) so the total is exact
     * and no frame is off by more than one sample.
     */
    fun sampleCountsPerFrame(
        startFrame: Long,
        frames: Int,
    ): List<Long> {
        require(frames >= 0)
        val counts = ArrayList<Long>(frames)
        var previous = sampleAtFrame(startFrame)
        for (i in 1..frames) {
            val next = sampleAtFrame(startFrame + i)
            counts += next - previous
            previous = next
        }
        return counts
    }

    /** Offset in milliseconds between a frame and a sample position. */
    fun offsetMillis(
        frame: Long,
        sample: Long,
    ): Double {
        val frameMicros = frameRate.frameToMicros(frame)
        val sampleMicros = sample * 1_000_000L / audio.sampleRate
        return (sampleMicros - frameMicros) / 1000.0
    }
}

data class SyncPoint(
    val frame: Long,
    val sample: Long,
)

data class DriftEstimate(
    val offsetMillisAtStart: Double,
    val driftMillisPerMinute: Double,
    val maxAbsOffsetMillis: Double,
    val points: Int,
) {
    fun offsetAtMillis(elapsedMillis: Long): Double = offsetMillisAtStart + driftMillisPerMinute * elapsedMillis / 60_000.0

    fun withinTolerance(
        toleranceMillis: Double,
        durationMillis: Long,
    ): Boolean {
        val start = abs(offsetAtMillis(0))
        val end = abs(offsetAtMillis(durationMillis))
        return maxOf(start, end) <= toleranceMillis
    }
}

object DriftAnalyzer {
    /**
     * Least-squares fit of offset vs time over observed sync points.
     * Robust variant: median-based Theil-Sen slope for outlier resistance
     * when enough points exist.
     */
    fun estimate(
        timeline: AvTimeline,
        points: List<SyncPoint>,
    ): DriftEstimate {
        require(points.size >= 2) { "need at least 2 sync points" }
        val xs = points.map { timeline.frameRate.frameToMicros(it.frame) / 1000.0 } // ms
        val ys = points.map { timeline.offsetMillis(it.frame, it.sample) }
        val slopePerMillis = theilSenSlope(xs, ys)
        val intercepts = xs.indices.map { ys[it] - slopePerMillis * xs[it] }
        val intercept = Stats.median(intercepts)
        val maxAbs = ys.maxOf { abs(it) }
        return DriftEstimate(
            offsetMillisAtStart = intercept,
            driftMillisPerMinute = slopePerMillis * 60_000.0,
            maxAbsOffsetMillis = maxAbs,
            points = points.size,
        )
    }

    private fun theilSenSlope(
        xs: List<Double>,
        ys: List<Double>,
    ): Double {
        if (xs.size > 200) {
            // Subsample pairs deterministically to bound O(n^2).
            val slopes = mutableListOf<Double>()
            val step = xs.size / 100
            for (i in xs.indices step step) {
                for (j in i + step until xs.size step step) {
                    if (xs[j] != xs[i]) slopes += (ys[j] - ys[i]) / (xs[j] - xs[i])
                }
            }
            return if (slopes.isEmpty()) 0.0 else Stats.median(slopes)
        }
        val slopes = mutableListOf<Double>()
        for (i in xs.indices) {
            for (j in i + 1 until xs.size) {
                if (xs[j] != xs[i]) slopes += (ys[j] - ys[i]) / (xs[j] - xs[i])
            }
        }
        return if (slopes.isEmpty()) 0.0 else Stats.median(slopes)
    }
}

enum class CorrectionKind { NONE, SHIFT, RESAMPLE, DROP_DUP_FRAMES }

data class CorrectionPlan(
    val kind: CorrectionKind,
    val shiftSamples: Long,
    val resampleRatio: Rational,
    val explanation: String,
)

object SyncCorrector {
    /**
     * Plan correction for an estimated drift over [durationMillis].
     * Constant offset -> shift; linear drift -> resample by an exact
     * rational ratio; huge drift -> frame drop/dup schedule is required
     * (reported, since it changes video identity and thus CAS keys).
     */
    fun plan(
        timeline: AvTimeline,
        drift: DriftEstimate,
        durationMillis: Long,
        toleranceMillis: Double = 20.0,
    ): CorrectionPlan {
        val endOffset = drift.offsetAtMillis(durationMillis)
        val maxOffset = maxOf(abs(drift.offsetMillisAtStart), abs(endOffset))
        if (maxOffset <= toleranceMillis) {
            return CorrectionPlan(
                CorrectionKind.NONE,
                0,
                Rational.ONE,
                "offset within ${toleranceMillis}ms tolerance over full duration",
            )
        }
        val driftTotal = endOffset - drift.offsetMillisAtStart
        if (abs(driftTotal) <= toleranceMillis) {
            val shift = (drift.offsetMillisAtStart / 1000.0 * timeline.audio.sampleRate).toLong()
            return CorrectionPlan(
                CorrectionKind.SHIFT,
                -shift,
                Rational.ONE,
                "constant offset ${"%.1f".format(drift.offsetMillisAtStart)}ms: shift audio by ${-shift} samples",
            )
        }
        if (abs(drift.driftMillisPerMinute) > 500.0) {
            return CorrectionPlan(
                CorrectionKind.DROP_DUP_FRAMES,
                0,
                Rational.ONE,
                "drift ${"%.1f".format(drift.driftMillisPerMinute)}ms/min too large for resample; " +
                    "frame drop/dup schedule required",
            )
        }
        // Audio runs long/short by driftTotal over duration: resample ratio
        // (duration + drift) / duration as an exact rational approximation.
        val ratio =
            Rational.approximate(
                (durationMillis + driftTotal) / durationMillis.toDouble(),
                maxDenominator = 1_000_000,
            )
        val shift = (drift.offsetMillisAtStart / 1000.0 * timeline.audio.sampleRate).toLong()
        return CorrectionPlan(
            CorrectionKind.RESAMPLE,
            -shift,
            ratio,
            "linear drift ${"%.2f".format(drift.driftMillisPerMinute)}ms/min: resample ratio $ratio plus shift ${-shift} samples",
        )
    }

    /**
     * Drop/dup schedule: which output frames repeat or skip to absorb a
     * constant rate mismatch, distributed evenly (Bresenham).
     */
    fun dropDupSchedule(
        totalFrames: Long,
        sourceRate: FrameRate,
        outputRate: FrameRate,
    ): List<Long> {
        require(totalFrames > 0)
        // source frame index for each output frame
        val ratio = sourceRate.rate / outputRate.rate
        return (0 until totalFrames).map { out ->
            (Rational.of(out) * ratio).floorToLong()
        }
    }
}
