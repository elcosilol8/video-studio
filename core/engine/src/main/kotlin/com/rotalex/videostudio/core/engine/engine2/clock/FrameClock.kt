package com.rotalex.videostudio.core.engine.engine2.clock

import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Rational

/**
 * The strict frame clock.
 *
 * Time in the engine is a frame index at an exact rational rate. Seconds
 * are derived, never accumulated as floats, so frame 10,000 at 30000/1001
 * fps lands on exactly the same microsecond on every machine. Preview
 * playback, render scheduling and audio sync all read this clock.
 */
class FrameClock(
    val frameRate: FrameRate,
    val totalFrames: Long,
) {
    init {
        require(totalFrames >= 0)
    }

    val durationMicros: Long get() = frameRate.durationMicros(totalFrames)
    val durationMillis: Long get() = durationMicros / 1000

    fun frameAtMicros(micros: Long): Long = frameRate.microsToFrame(micros).coerceIn(0, maxOf(0, totalFrames - 1))

    fun microsAtFrame(frame: Long): Long = frameRate.frameToMicros(frame)

    /** Exact progress of a frame in [0,1] as a rational. */
    fun progress(frame: Long): Rational =
        if (totalFrames == 0L) {
            Rational.ZERO
        } else {
            Rational(frame.coerceIn(0, totalFrames), totalFrames).normalized()
        }

    fun isValidFrame(frame: Long): Boolean = frame in 0 until totalFrames

    fun clampFrame(frame: Long): Long = if (totalFrames == 0L) 0 else frame.coerceIn(0, totalFrames - 1)

    /** Timecode HH:MM:SS:FF at the nominal (rounded) rate, for display only. */
    fun timecode(frame: Long): String {
        val nominal = frameRate.rate.roundToLong().coerceAtLeast(1)
        val totalSeconds = frame / nominal
        val ff = frame % nominal
        val ss = totalSeconds % 60
        val mm = (totalSeconds / 60) % 60
        val hh = totalSeconds / 3600
        return "%02d:%02d:%02d:%02d".format(hh, mm, ss, ff)
    }

    /** Frames in a millisecond window starting at [startFrame]. */
    fun framesInWindow(
        startFrame: Long,
        windowMillis: Long,
    ): FrameRange {
        val startMicros = microsAtFrame(startFrame)
        val endFrame = frameRate.microsToFrame(startMicros + windowMillis * 1000)
        return FrameRange(startFrame, minOf(totalFrames, maxOf(startFrame, endFrame)))
    }

    companion object {
        fun forDuration(
            frameRate: FrameRate,
            durationMillis: Long,
        ): FrameClock {
            val frames = (Rational(durationMillis, 1000) * frameRate.rate).ceilToLong()
            return FrameClock(frameRate, frames)
        }
    }
}

/**
 * Seekable playback position model for preview: play/pause/seek/step over
 * logical time. The position is a pure function of the event history, so
 * preview scrubbing is testable without a UI.
 */
class PlaybackModel(
    private val clock: FrameClock,
) {
    private var anchorFrame: Long = 0
    private var anchorTimeMillis: Long = 0
    private var playing: Boolean = false
    private var rate: Rational = Rational.ONE // playback speed multiplier

    fun isPlaying(): Boolean = playing

    fun rate(): Rational = rate

    fun positionAt(nowMillis: Long): Long {
        if (!playing) return anchorFrame
        val elapsedMillis = maxOf(0L, nowMillis - anchorTimeMillis)
        val advanced = (Rational(elapsedMillis, 1000) * clock.frameRate.rate * rate).floorToLong()
        return clock.clampFrame(anchorFrame + advanced)
    }

    fun play(nowMillis: Long) {
        anchorFrame = positionAt(nowMillis)
        anchorTimeMillis = nowMillis
        playing = true
    }

    fun pause(nowMillis: Long) {
        anchorFrame = positionAt(nowMillis)
        anchorTimeMillis = nowMillis
        playing = false
    }

    fun seek(
        frame: Long,
        nowMillis: Long,
    ) {
        anchorFrame = clock.clampFrame(frame)
        anchorTimeMillis = nowMillis
    }

    fun step(
        frames: Long,
        nowMillis: Long,
    ) {
        seek(positionAt(nowMillis) + frames, nowMillis)
    }

    fun setRate(
        newRate: Rational,
        nowMillis: Long,
    ) {
        require(newRate > Rational.ZERO && newRate <= Rational(8, 1))
        anchorFrame = positionAt(nowMillis)
        anchorTimeMillis = nowMillis
        rate = newRate
    }

    fun atEnd(nowMillis: Long): Boolean = clock.totalFrames > 0 && positionAt(nowMillis) >= clock.totalFrames - 1

    /** Loop region: when position passes [end], wrap to [start]. */
    fun applyLoop(
        nowMillis: Long,
        loop: FrameRange?,
    ): Long {
        val pos = positionAt(nowMillis)
        if (loop == null || loop.isEmpty || !playing) return pos
        if (pos < loop.endExclusive) return pos
        val overshoot = pos - loop.endExclusive
        val wrapped = loop.start + (overshoot % loop.length)
        anchorFrame = wrapped
        anchorTimeMillis = nowMillis
        return wrapped
    }
}

/**
 * Keyframe/time remapping: piecewise-linear mapping from output frames to
 * source frames (speed ramps, freeze frames). Exact rational slopes.
 */
class TimeRemap private constructor(
    private val points: List<Point>,
) {
    data class Point(
        val outputFrame: Long,
        val sourceFrame: Rational,
    )

    init {
        require(points.size >= 2)
        require(points.zipWithNext().all { (a, b) -> b.outputFrame > a.outputFrame })
    }

    fun sourceFrameAt(outputFrame: Long): Rational {
        if (outputFrame <= points.first().outputFrame) return points.first().sourceFrame
        if (outputFrame >= points.last().outputFrame) return points.last().sourceFrame
        val segment = points.zipWithNext().first { (a, b) -> outputFrame in a.outputFrame..b.outputFrame }
        val (a, b) = segment
        val t = Rational(outputFrame - a.outputFrame, b.outputFrame - a.outputFrame)
        return a.sourceFrame + (b.sourceFrame - a.sourceFrame) * t
    }

    /** Instantaneous speed (source frames per output frame) at a point. */
    fun speedAt(outputFrame: Long): Rational {
        val segment =
            points
                .zipWithNext()
                .firstOrNull { (a, b) -> outputFrame in a.outputFrame until b.outputFrame }
                ?: points.zipWithNext().last()
        val (a, b) = segment
        return (b.sourceFrame - a.sourceFrame) / Rational.of(b.outputFrame - a.outputFrame)
    }

    fun isFreezeAt(outputFrame: Long): Boolean = speedAt(outputFrame) == Rational.ZERO

    fun isReverseAt(outputFrame: Long): Boolean = speedAt(outputFrame) < Rational.ZERO

    companion object {
        fun identity(totalFrames: Long): TimeRemap =
            TimeRemap(
                listOf(
                    Point(0, Rational.ZERO),
                    Point(maxOf(1, totalFrames - 1), Rational.of(maxOf(0, totalFrames - 1))),
                ),
            )

        fun constantSpeed(
            totalFrames: Long,
            speed: Rational,
        ): TimeRemap {
            val last = maxOf(1, totalFrames - 1)
            return TimeRemap(listOf(Point(0, Rational.ZERO), Point(last, Rational.of(last) * speed)))
        }

        fun of(points: List<Point>): TimeRemap = TimeRemap(points.sortedBy { it.outputFrame })
    }
}
