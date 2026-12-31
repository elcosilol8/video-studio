package com.rotalex.videostudio.core.engine.engine2.clock

import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Rational
import com.rotalex.videostudio.core.engine.engine2.sync.AudioFormat
import com.rotalex.videostudio.core.engine.engine2.sync.AvTimeline
import com.rotalex.videostudio.core.engine.engine2.sync.BeatPlanner
import com.rotalex.videostudio.core.engine.engine2.sync.CorrectionKind
import com.rotalex.videostudio.core.engine.engine2.sync.DriftAnalyzer
import com.rotalex.videostudio.core.engine.engine2.sync.SubtitleTiming
import com.rotalex.videostudio.core.engine.engine2.sync.SyncCorrector
import com.rotalex.videostudio.core.engine.engine2.sync.SyncPoint
import com.rotalex.videostudio.core.engine.engine2.sync.TempoMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ClockSyncTest {
    @Test
    fun frameClockExact() {
        val clock = FrameClock(FrameRate.NTSC_29_97, 30000)
        assertEquals(1001L * 1000, clock.durationMillis)
        assertEquals(0L, clock.frameAtMicros(0))
        assertEquals(Rational(1, 2), clock.progress(15000))
        assertEquals("00:01:00:00", FrameClock(FrameRate.FPS_30, 3600).timecode(1800))
    }

    @Test
    fun playbackModelSeekPlayPause() {
        val clock = FrameClock(FrameRate.FPS_30, 1800)
        val playback = PlaybackModel(clock)
        assertEquals(0L, playback.positionAt(0))
        playback.play(0)
        assertEquals(30L, playback.positionAt(1000))
        playback.pause(1000)
        assertEquals(30L, playback.positionAt(5000))
        playback.seek(300, 5000)
        assertEquals(300L, playback.positionAt(9000))
        playback.step(1, 9000)
        assertEquals(301L, playback.positionAt(9000))
        playback.setRate(Rational(2, 1), 9000)
        playback.play(9000)
        assertEquals(361L, playback.positionAt(10000))
    }

    @Test
    fun playbackLoopWraps() {
        val clock = FrameClock(FrameRate.FPS_30, 1800)
        val playback = PlaybackModel(clock)
        playback.seek(90, 0)
        playback.play(0)
        val loop = FrameRange(60, 120)
        val pos = playback.applyLoop(2000, loop)
        assertTrue(pos in 60 until 120)
    }

    @Test
    fun timeRemapSpeedAndFreeze() {
        val remap =
            TimeRemap.of(
                listOf(
                    TimeRemap.Point(0, Rational.ZERO),
                    TimeRemap.Point(100, Rational.of(50)), // half speed
                    TimeRemap.Point(200, Rational.of(50)), // freeze
                    TimeRemap.Point(300, Rational.of(250)), // 2x
                ),
            )
        assertEquals(Rational.of(25), remap.sourceFrameAt(50))
        assertEquals(Rational.of(50), remap.sourceFrameAt(150))
        assertTrue(remap.isFreezeAt(150))
        assertEquals(Rational(2, 1), remap.speedAt(250))
    }

    @Test
    fun easingEndpointsAndMonotonic() {
        for (name in Easings.names()) {
            val easing = Easings.byName(name)!!
            assertEquals(0.0, easing.apply(0.0), 1e-9, name)
            assertEquals(1.0, easing.apply(1.0), 1e-9, name)
        }
        val cubic = Easings.EASE_IN_OUT_CUBIC
        var previous = 0.0
        for (i in 0..100) {
            val value = cubic.apply(i / 100.0)
            assertTrue(value >= previous - 1e-9)
            previous = value
        }
        val bezier = Easings.cubicBezier(0.42, 0.0, 0.58, 1.0)
        assertEquals(0.5, bezier.apply(0.5), 0.01)
        assertTrue(bezier.apply(0.25) < 0.25)
    }

    @Test
    fun keyframeTrack() {
        val track =
            KeyframeTrack.doubles(
                listOf(
                    KeyframeTrack.Keyframe(0.0, 0.0, Easings.EASE_OUT_QUAD),
                    KeyframeTrack.Keyframe(0.5, 100.0),
                    KeyframeTrack.Keyframe(1.0, 100.0),
                ),
            )
        assertEquals(0.0, track.valueAt(0.0), 1e-9)
        assertEquals(100.0, track.valueAt(0.5), 1e-9)
        assertTrue(track.valueAt(0.25) > 50.0) // ease-out front-loads
        assertEquals(100.0, track.valueAt(2.0), 1e-9)
    }

    @Test
    fun avTimelineExactSamples() {
        val timeline = AvTimeline(FrameRate.FPS_30, AudioFormat.STEREO_48K)
        assertEquals(1600L, timeline.sampleAtFrame(1))
        assertEquals(48000L, timeline.sampleAtFrame(30))
        assertEquals(30L, timeline.frameAtSample(48000))
        val counts = timeline.sampleCountsPerFrame(0, 30)
        assertEquals(48000L, counts.sum())
        // NTSC: counts alternate but total is exact over 1001 frames.
        val ntsc = AvTimeline(FrameRate.NTSC_29_97, AudioFormat.STEREO_48K)
        val ntscCounts = ntsc.sampleCountsPerFrame(0, 1001)
        assertEquals(ntsc.sampleAtFrame(1001), ntscCounts.sum())
        assertTrue(ntscCounts.all { it in 1600..1603 })
    }

    @Test
    fun driftEstimationAndCorrection() {
        val timeline = AvTimeline(FrameRate.FPS_30, AudioFormat.STEREO_48K)
        // Audio drifts +100ms over 60 s (1800 frames).
        val points =
            (0..6).map { i ->
                val frame = i * 300L
                val idealSample = timeline.sampleAtFrame(frame)
                val driftSamples = (frame.toDouble() / 1800 * 0.1 * 48000).toLong()
                SyncPoint(frame, idealSample + driftSamples)
            }
        val drift = DriftAnalyzer.estimate(timeline, points)
        assertEquals(100.0, drift.driftMillisPerMinute, 5.0)
        val plan = SyncCorrector.plan(timeline, drift, durationMillis = 60_000)
        assertEquals(CorrectionKind.RESAMPLE, plan.kind)
        assertTrue(plan.resampleRatio.toDouble() > 1.0)
    }

    @Test
    fun constantOffsetCorrectionIsShift() {
        val timeline = AvTimeline(FrameRate.FPS_30, AudioFormat.STEREO_48K)
        val points =
            (0..4).map { i ->
                val frame = i * 300L
                SyncPoint(frame, timeline.sampleAtFrame(frame) + 2400) // +50ms
            }
        val drift = DriftAnalyzer.estimate(timeline, points)
        assertEquals(50.0, drift.offsetMillisAtStart, 2.0)
        val plan = SyncCorrector.plan(timeline, drift, 60_000)
        assertEquals(CorrectionKind.SHIFT, plan.kind)
        assertTrue(plan.shiftSamples < 0)
    }

    @Test
    fun subtitleTimingAndValidation() {
        val cue = SubtitleTiming.cueFromMillis(1, 1000, 3000, "hola mundo cruel", FrameRate.FPS_30)
        assertEquals(30L, cue.startFrame)
        assertEquals(90L, cue.endFrame)
        assertEquals(3, cue.words.size)
        assertEquals(90L, cue.words.last().endFrame)
        assertTrue(cue.words.zipWithNext().all { (a, b) -> a.endFrame == b.startFrame })
        val problems = SubtitleTiming.validate(listOf(cue), FrameRate.FPS_30)
        assertTrue(problems.isEmpty(), problems.toString())
        val tooFast =
            SubtitleTiming.cueFromMillis(
                2,
                0,
                500,
                "una frase larguisima que nadie puede leer en medio segundo",
                FrameRate.FPS_30,
            )
        assertTrue(SubtitleTiming.validate(listOf(tooFast), FrameRate.FPS_30).isNotEmpty())
        val srt = SubtitleTiming.toSrt(listOf(cue), FrameRate.FPS_30)
        assertTrue(srt.contains("00:00:01,000 --> 00:00:03,000"))
    }

    @Test
    fun subtitleSplit() {
        val cue =
            SubtitleTiming.cueFromMillis(
                1,
                0,
                6000,
                "primera parte de la frase y segunda parte de la frase completa",
                FrameRate.FPS_30,
            )
        val pieces = SubtitleTiming.splitCue(cue, maxChars = 30)
        assertTrue(pieces.size >= 2)
        assertTrue(pieces.all { it.text.length <= 32 })
        assertEquals(cue.endFrame, pieces.last().endFrame)
    }

    @Test
    fun beatGridSnapAndEstimate() {
        val tempo = TempoMap.ofBpm(120.0, firstBeatFrame = 0)
        // 120bpm at 30fps = 15 frames per beat.
        assertEquals(15L, tempo.beatFrame(1, FrameRate.FPS_30))
        assertEquals(60L, tempo.barFrame(1, FrameRate.FPS_30))
        val snapped =
            BeatPlanner.snapCuts(
                listOf(16, 44, 100),
                tempo,
                FrameRate.FPS_30,
                maxSnapFrames = 3,
            )
        assertEquals(15L, snapped[0].snappedFrame)
        assertEquals(45L, snapped[1].snappedFrame)
        assertEquals(100L, snapped[2].snappedFrame) // too far from beat (105)
        assertFalse(snapped[2].snapped)
        val onsets = (0..20).map { it * 15L }
        val estimated = BeatPlanner.estimateTempo(onsets, FrameRate.FPS_30)
        assertEquals(120.0, estimated!!.bpm.toDouble(), 1.0)
        assertTrue(abs(BeatPlanner.alignmentScore(listOf(15, 30, 47), tempo, FrameRate.FPS_30) - 2.0 / 3) < 1e-9)
    }
}
