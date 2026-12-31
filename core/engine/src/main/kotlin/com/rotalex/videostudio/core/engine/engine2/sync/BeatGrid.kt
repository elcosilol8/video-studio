package com.rotalex.videostudio.core.engine.engine2.sync

import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.core.Rational
import kotlin.math.abs

/**
 * Beat grid and cut-on-beat planning: musical tempo as exact rational
 * frames-per-beat, scene cuts snapped to beats, and onset alignment
 * scoring. Deterministic: the same tempo map always yields the same cuts.
 */
data class TempoMap(
    val bpm: Rational,
    val firstBeatFrame: Long,
    val beatsPerBar: Int = 4,
) {
    init {
        require(bpm > Rational.ZERO)
        require(beatsPerBar >= 1)
    }

    fun framesPerBeat(frameRate: FrameRate): Rational = frameRate.rate * Rational(60, 1) / bpm

    fun beatFrame(
        beatIndex: Long,
        frameRate: FrameRate,
    ): Long = firstBeatFrame + (Rational.of(beatIndex) * framesPerBeat(frameRate)).roundToLong()

    fun barFrame(
        barIndex: Long,
        frameRate: FrameRate,
    ): Long = beatFrame(barIndex * beatsPerBar, frameRate)

    /** Nearest beat frame to [frame], and its signed offset. */
    fun nearestBeat(
        frame: Long,
        frameRate: FrameRate,
    ): Pair<Long, Long> {
        val fpb = framesPerBeat(frameRate)
        val approxIndex = ((Rational.of(frame - firstBeatFrame)) / fpb).roundToLong()
        var bestFrame = beatFrame(approxIndex, frameRate)
        var bestOffset = frame - bestFrame
        for (candidate in listOf(approxIndex - 1, approxIndex + 1)) {
            val candidateFrame = beatFrame(candidate, frameRate)
            val offset = frame - candidateFrame
            if (abs(offset) < abs(bestOffset)) {
                bestFrame = candidateFrame
                bestOffset = offset
            }
        }
        return bestFrame to bestOffset
    }

    fun beatsInRange(
        startFrame: Long,
        endFrame: Long,
        frameRate: FrameRate,
    ): List<Long> {
        val fpb = framesPerBeat(frameRate)
        val firstIndex =
            maxOf(
                0L,
                ((Rational.of(startFrame - firstBeatFrame)) / fpb).floorToLong() - 1,
            )
        val beats = mutableListOf<Long>()
        var index = firstIndex
        while (true) {
            val frame = beatFrame(index, frameRate)
            if (frame >= endFrame) break
            if (frame >= startFrame) beats += frame
            index++
        }
        return beats
    }

    companion object {
        fun ofBpm(
            bpm: Double,
            firstBeatFrame: Long,
            beatsPerBar: Int = 4,
        ): TempoMap = TempoMap(Rational.approximate(bpm, 1000), firstBeatFrame, beatsPerBar)
    }
}

object BeatPlanner {
    data class SnappedCut(
        val originalFrame: Long,
        val snappedFrame: Long,
        val offsetFrames: Long,
        val snapped: Boolean,
    )

    /**
     * Snap proposed cuts to the nearest beat when within [maxSnapFrames];
     * cuts farther than that stay put (a deliberate off-beat cut beats a
     * forced one). Minimum cut separation is preserved.
     */
    fun snapCuts(
        cuts: List<Long>,
        tempo: TempoMap,
        frameRate: FrameRate,
        maxSnapFrames: Long,
        minSeparationFrames: Long = 1,
    ): List<SnappedCut> {
        val sorted = cuts.sorted()
        val result = mutableListOf<SnappedCut>()
        var lastFrame = Long.MIN_VALUE / 2
        for (cut in sorted) {
            val (beatFrame, offset) = tempo.nearestBeat(cut, frameRate)
            val candidate = if (abs(offset) <= maxSnapFrames) beatFrame else cut
            val snapped = candidate != cut
            if (candidate - lastFrame < minSeparationFrames) {
                // Keep original if snapping would collide.
                if (cut - lastFrame >= minSeparationFrames) {
                    result += SnappedCut(cut, cut, 0, false)
                    lastFrame = cut
                }
                continue
            }
            result += SnappedCut(cut, candidate, candidate - cut, snapped)
            lastFrame = candidate
        }
        return result
    }

    /** Fraction of cuts landing exactly on a beat (alignment score). */
    fun alignmentScore(
        cuts: List<Long>,
        tempo: TempoMap,
        frameRate: FrameRate,
    ): Double {
        if (cuts.isEmpty()) return 1.0
        val onBeat = cuts.count { tempo.nearestBeat(it, frameRate).second == 0L }
        return onBeat.toDouble() / cuts.size
    }

    /** Mean absolute offset from the beat, in frames. */
    fun meanBeatOffset(
        cuts: List<Long>,
        tempo: TempoMap,
        frameRate: FrameRate,
    ): Double {
        if (cuts.isEmpty()) return 0.0
        return cuts.sumOf { abs(tempo.nearestBeat(it, frameRate).second) }.toDouble() / cuts.size
    }

    /**
     * Estimate tempo from onset frames: median inter-onset interval,
     * folded into a plausible BPM range by octave adjustment.
     */
    fun estimateTempo(
        onsetFrames: List<Long>,
        frameRate: FrameRate,
    ): TempoMap? {
        if (onsetFrames.size < 4) return null
        val sorted = onsetFrames.sorted()
        val intervals =
            sorted
                .zipWithNext()
                .map { (a, b) -> (b - a).toDouble() }
                .filter { it > 0 }
        if (intervals.isEmpty()) return null
        val medianInterval =
            com.rotalex.videostudio.core.engine.engine2.core.Stats
                .median(intervals)
        var bpm = frameRate.rate.toDouble() * 60.0 / medianInterval
        while (bpm < 60.0) bpm *= 2
        while (bpm > 180.0) bpm /= 2
        return TempoMap.ofBpm(bpm, sorted.first())
    }
}
