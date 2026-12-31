package com.rotalex.videostudio.core.engine.character2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class VisemeTest {
    @Test fun arpabetMappingStripsStress() {
        assertEquals(Viseme.BMP, PhonemeMap.fromArpabet("M"))
        assertEquals(Viseme.EH, PhonemeMap.fromArpabet("AH1"))
        assertEquals(Viseme.EE, PhonemeMap.fromArpabet("IY0"))
        assertNull(PhonemeMap.fromArpabet("XX"))
        assertTrue(PhonemeMap.isVowelArpabet("AA2"))
        assertFalse(PhonemeMap.isVowelArpabet("K"))
    }

    @Test fun ipaMapping() {
        assertEquals(Viseme.SHCH, PhonemeMap.fromIpa("tʃ"))
        assertEquals(Viseme.TH, PhonemeMap.fromIpa("θ"))
        assertEquals(Viseme.TDN, PhonemeMap.fromIpa("ɾ"))
    }

    @Test fun spanishGraphemes() {
        val visemes = SpanishGraphemeMap.toVisemes("hola chico")
        assertEquals(Viseme.OH, visemes[0])
        assertTrue(visemes.contains(Viseme.SHCH))
        assertTrue(visemes.contains(Viseme.REST))
        assertEquals(3, SpanishGraphemeMap.estimateSyllables("banana"))
    }

    @Test fun weightsBlendAndNormalize() {
        val weights =
            VisemeWeights(
                mapOf(Viseme.AA to 2.0, Viseme.EE to 2.0),
            ).normalized()
        assertEquals(1.0, weights.total(), 1e-9)
        assertTrue(weights.jawOpen() in 0.6..0.75)
        val mouth = MouthShape.fromWeights(VisemeWeights.of(Viseme.BMP))
        assertEquals(1.0, mouth.lipPress, 1e-9)
        assertEquals(0.0, mouth.jawOpen, 1e-9)
    }
}

class LipSyncTest {
    private fun timeline(): LipSyncTimeline =
        LipSyncBuilder.fromArpabet(
            listOf(
                PhonemeEvent("HH", 0.0, 0.08),
                PhonemeEvent("AH1", 0.08, 0.22),
                PhonemeEvent("L", 0.22, 0.3),
                PhonemeEvent("OW1", 0.3, 0.5),
                PhonemeEvent("M", 0.6, 0.72),
                PhonemeEvent("AA1", 0.72, 0.95),
            ),
        )

    @Test fun dominantVisemeAtEventCenters() {
        val timeline = timeline()
        assertEquals(Viseme.OH, timeline.weightsAt(0.4).dominant())
        assertEquals(Viseme.BMP, timeline.weightsAt(0.66).dominant())
        assertEquals(Viseme.AA, timeline.weightsAt(0.85).dominant())
    }

    @Test fun silenceFallsBackToRest() {
        val timeline = timeline()
        assertEquals(Viseme.REST, timeline.weightsAt(2.0).dominant())
        assertTrue(timeline.mouthAt(2.0).jawOpen < 0.15)
    }

    @Test fun coarticulationAnticipatesClosure() {
        val timeline = timeline()
        // Before the M starts, lip press should already be rising.
        val before = timeline.mouthAt(0.55).lipPress
        val during = timeline.mouthAt(0.66).lipPress
        assertTrue(during > before)
        assertTrue(before > 0.0)
    }

    @Test fun weightsAlwaysNormalized() {
        val timeline = timeline()
        var time = 0.0
        while (time < 1.2) {
            assertEquals(1.0, timeline.weightsAt(time).total(), 1e-6)
            time += 0.01
        }
    }

    @Test fun closureQualityMetric() {
        val timeline = timeline()
        assertEquals(1.0, LipSyncQuality.closureHitRate(timeline, 0.5), 1e-9)
        assertTrue(LipSyncQuality.maxJawVelocity(timeline) < 30.0)
    }

    @Test fun spanishTextTimelineCoversDuration() {
        val timeline = LipSyncBuilder.fromSpanishText("hola mundo", 1.2)
        assertEquals(1.2, timeline.durationSeconds, 0.05)
        assertTrue(timeline.events.isNotEmpty())
    }

    @Test fun shiftAndScale() {
        val timeline = timeline().shifted(1.0)
        assertEquals(Viseme.OH, timeline.weightsAt(1.4).dominant())
        val scaled = timeline().scaled(2.0)
        assertEquals(Viseme.OH, scaled.weightsAt(0.8).dominant())
    }

    @Test fun amplitudeFallback() {
        val envelope = DoubleArray(60) { if (it in 20..40) 0.8 else 0.0 }
        val lipSync = AmplitudeLipSync(envelope, 30.0)
        assertTrue(lipSync.jawOpenAt(1.0) > 0.5)
        assertTrue(lipSync.jawOpenAt(0.1) < 0.2)
        val samples = FloatArray(16000) { 0.5f }
        val computed = AmplitudeLipSync.envelopeFromSamples(samples, 16000, 30.0)
        assertTrue(computed.isNotEmpty())
        assertTrue(computed[0] > 0.9)
    }
}

class ProceduralFaceTest {
    @Test fun seededRandomIsDeterministic() {
        val a = SeededRandom(42)
        val b = SeededRandom(42)
        for (i in 0L until 100L) {
            assertEquals(a.unitAt(i), b.unitAt(i), 0.0)
            assertTrue(a.unitAt(i) in 0.0..1.0)
        }
        val noise = a.noise1D(1.5, 1.0)
        assertTrue(abs(noise) <= 1.0)
        // Noise is continuous.
        assertTrue(abs(a.noise1D(2.0) - a.noise1D(2.001)) < 0.05)
    }

    @Test fun blinkScheduleClosesPeriodically() {
        val track = BlinkTrack(BlinkSettings(seed = 7))
        var maxClosure = 0.0
        var closedFrames = 0
        var time = 0.0
        while (time < 30.0) {
            val closure = track.closureAt(time)
            assertTrue(closure in 0.0..1.0)
            if (closure > maxClosure) maxClosure = closure
            if (closure > 0.9) closedFrames++
            time += 1.0 / 60.0
        }
        assertEquals(1.0, maxClosure, 1e-9)
        assertTrue(closedFrames > 10, "expected several blinks in 30s")
        // Same seed, same schedule.
        assertEquals(
            track.closureAt(5.123),
            BlinkTrack(BlinkSettings(seed = 7)).closureAt(5.123),
            0.0,
        )
    }

    @Test fun gazeStaysInRangeAndMoves() {
        val gaze = GazeTrack(GazeSettings(seed = 3))
        val directions = (0..100).map { gaze.directionAt(it * 0.1) }
        for (direction in directions) {
            assertTrue(abs(direction.x) <= 1.0 && abs(direction.y) <= 1.0)
        }
        val distinct = directions.map { "%.2f,%.2f".format(it.x, it.y) }.toSet()
        assertTrue(distinct.size > 10, "gaze should move over time")
        val focused = gaze.directionAt(1.0, Point2(1.0, 0.0))
        assertTrue(focused.x > 0.3)
    }

    @Test fun breathingOscillates() {
        val breathing = BreathingTrack(BreathingSettings(breathsPerMinute = 15.0))
        val values = (0..200).map { breathing.riseAt(it * 0.05) }
        assertTrue(values.max() > 0.8)
        assertTrue(values.min() < 0.3)
        assertTrue(values.all { it in 0.0..1.0 })
    }

    @Test fun fullFaceStateIsSane() {
        val face =
            ProceduralFace(
                blinkSettings = BlinkSettings(seed = 5),
                gazeSettings = GazeSettings(seed = 5),
                breathingSettings = BreathingSettings(seed = 5),
            )
        var time = 0.0
        while (time < 10.0) {
            val state = face.stateAt(time, BrowState.HAPPY, Point2(0.5, 0.0))
            assertTrue(state.isSane())
            time += 0.05
        }
        assertNotNull(face.blinkTrack())
    }
}

class BehaviorTest {
    @Test fun machineFollowsSituation() {
        val machine = StandardBehaviors.machine(seed = 9)
        var step =
            machine.step(
                BehaviorContext(Situation.IDLE, EmotionState.NEUTRAL, 0.0, 0.0),
            )
        assertEquals(Situation.IDLE, step.state.situation)
        step =
            machine.step(
                BehaviorContext(Situation.TALKING, EmotionState.NEUTRAL, 0.0, 2.0, speaking = true),
            )
        assertEquals(Situation.TALKING, step.state.situation)
        step =
            machine.step(
                BehaviorContext(Situation.SLEEPING, EmotionState.CALM, 0.0, 5.0),
            )
        assertEquals(Situation.SLEEPING, step.state.situation)
    }

    @Test fun minDurationPreventsFlicker() {
        val machine = StandardBehaviors.machine(seed = 9)
        machine.step(BehaviorContext(Situation.SURPRISED, EmotionState.SURPRISED, 0.0, 0.0))
        // Surprised is non-interruptible with min duration: immediate
        // situation change must not switch yet.
        val step =
            machine.step(
                BehaviorContext(Situation.TALKING, EmotionState.NEUTRAL, 0.0, 0.1),
            )
        assertEquals(Situation.SURPRISED, step.state.situation)
    }

    @Test fun guardsEvaluate() {
        val context =
            BehaviorContext(
                Situation.TALKING,
                EmotionState.HAPPY,
                3.0,
                10.0,
            )
        assertTrue(TransitionGuard.Always.allows(context))
        assertTrue(
            TransitionGuard
                .EmotionAbove(
                    TransitionGuard.EmotionAbove.Axis.VALENCE,
                    0.5,
                ).allows(context),
        )
        assertFalse(TransitionGuard.TimeInStateAbove(5.0).allows(context))
        assertTrue(
            TransitionGuard
                .All(
                    listOf(
                        TransitionGuard.SituationIs(Situation.TALKING),
                        TransitionGuard.Not(TransitionGuard.SituationIs(Situation.IDLE)),
                    ),
                ).allows(context),
        )
    }

    @Test fun emotionDriftApproachesTarget() {
        val drift = EmotionDrift()
        drift.update(EmotionState.HAPPY, 0.0)
        val after = drift.update(EmotionState.HAPPY, 3.0)
        assertTrue(after.valence > 0.6)
        assertEquals("joyful", EmotionState.HAPPY.label())
    }

    @Test fun browMapping() {
        assertEquals(BrowState.SURPRISED, browFor(Situation.SURPRISED, EmotionState.NEUTRAL))
        val angry = browFor(Situation.TALKING, EmotionState.ANGRY)
        assertTrue(angry.innerAngle > 0.3)
    }
}
