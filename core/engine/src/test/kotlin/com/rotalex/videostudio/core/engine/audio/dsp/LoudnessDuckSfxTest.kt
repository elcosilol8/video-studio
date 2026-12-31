package com.rotalex.videostudio.core.engine.audio.dsp

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class LoudnessDuckSfxTest {
    private fun approx(
        a: Double,
        b: Double,
        eps: Double,
    ) = assertTrue(abs(a - b) < eps, "$a != $b (eps $eps)")

    @Test fun silenceIsMinusInf() {
        assertEquals(Double.NEGATIVE_INFINITY, integratedLufsMono(DoubleArray(48000)))
    }

    @Test fun fullScaleSine1kMono() {
        val l = integratedLufsMono(sine(1000.0, 2.0, amp = 1.0))
        assertTrue(l in -3.6..-2.4, "LUFS=$l")
    }

    @Test fun stereoDualMonoPlus3() {
        val s = sine(1000.0, 2.0, amp = 0.5)
        approx(integratedLufs(listOf(s, s)) - integratedLufsMono(s), 3.01, 0.15)
    }

    @Test fun halfAmpMinus6Lu() {
        approx(
            integratedLufsMono(sine(1000.0, 2.0, amp = 1.0)) -
                integratedLufsMono(sine(1000.0, 2.0, amp = 0.5)),
            6.02,
            0.2,
        )
    }

    @Test fun gatingIgnoresLongSilence() {
        val loud = sine(1000.0, 2.0, amp = 0.8)
        val withSilence = loud + DoubleArray(48000 * 8)
        // con gating, 8 s de silencio casi no bajan la integrada
        assertTrue(
            abs(integratedLufsMono(withSilence) - integratedLufsMono(loud)) < 1.0,
            "${integratedLufsMono(withSilence)} vs ${integratedLufsMono(loud)}",
        )
        // la aproximación RMS sin gating sí se hunde
        assertTrue(integratedLufsApprox(withSilence) < integratedLufsApprox(loud) - 5)
    }

    @Test fun kWeightingAttenuatesLowFreq() {
        val low = integratedLufsMono(sine(40.0, 2.0, amp = 0.8))
        val mid = integratedLufsMono(sine(1000.0, 2.0, amp = 0.8))
        assertTrue(low < mid - 3, "40Hz=$low 1k=$mid")
    }

    @Test fun momentarySeriesShape() {
        val m = momentaryLufs(listOf(sine(1000.0, 2.0, amp = 0.5)))
        assertTrue(m.size in 15..20)
        assertTrue(m.all { it in -12.0..-6.0 })
    }

    @Test fun shortTermMaxNearIntegratedForSteady() {
        val s = sine(1000.0, 5.0, amp = 0.5)
        approx(shortTermLufs(listOf(s)).max(), integratedLufsMono(s), 1.0)
    }

    @Test fun lraZeroForSteady() {
        assertTrue(loudnessRange(listOf(sine(1000.0, 6.0, amp = 0.5))) < 1.0)
    }

    @Test fun lraPositiveForDynamic() {
        val dyn = sine(1000.0, 4.0, amp = 0.05) + sine(1000.0, 4.0, amp = 0.9)
        assertTrue(loudnessRange(listOf(dyn)) > 5.0, "LRA=${loudnessRange(listOf(dyn))}")
    }

    @Test fun truePeakDetectsIntersample() {
        // seno a sr/4 con fase 45°: muestras en ±0.707, pico real 1.0 entre muestras
        val s = DoubleArray(4800) { sin(2 * PI * 12000.0 * it / 48000 + PI / 4) }
        approx(peak(s), 0.707, 0.01)
        assertTrue(truePeakDb(s) > -0.5, "TP=${truePeakDb(s)}")
        assertTrue(truePeakDb(s) > linToDb(peak(s)) + 2)
    }

    @Test fun truePeakOfDc() {
        approx(truePeakDb(DoubleArray(1000) { 0.5 }), linToDb(0.5), 0.1)
    }

    @Test fun normalizeHitsTarget() {
        val s = sine(1000.0, 2.0, amp = 0.1)
        val (out, gain) = normalizeLoudness(listOf(s, s), targetLufs = -14.0)
        assertTrue(gain > 0)
        approx(integratedLufs(out), -14.0, 0.3)
    }

    @Test fun normalizeRespectsCeiling() {
        // señal con crest bajo pero pico alto: pedir -6 LUFS chocaría el techo
        val s = sine(1000.0, 2.0, amp = 0.95)
        val (out, _) = normalizeLoudness(listOf(s), targetLufs = -3.0, ceilingDbtp = -1.0)
        assertTrue(truePeakDb(out[0]) <= -0.9, "TP=${truePeakDb(out[0])}")
    }

    @Test fun analyzeReportConsistent() {
        val r = analyzeLoudness(listOf(sine(1000.0, 3.0, amp = 0.5)))
        assertTrue(r.integratedLufs in -10.0..-8.0)
        approx(r.samplePeakDb, -6.02, 0.1)
        assertTrue(r.truePeakDbtp >= r.samplePeakDb - 0.01)
        approx(r.crestDb, 3.01, 0.2)
    }

    @Test fun approxLoudnessV1() {
        approx(integratedLufsApprox(sine(440.0, 1.0, amp = 1.0)), -3.7, 0.2)
    }

    @Test fun mergeIntervalsGap() {
        val merged = mergeIntervals(listOf(Interval(0, 100), Interval(150, 200), Interval(1000, 1100)), gapSamples = 60)
        assertEquals(listOf(Interval(0, 200), Interval(1000, 1100)), merged)
    }

    @Test fun duckFloorBeforeVoiceStarts() {
        val g =
            duckGainFromIntervals(
                48000,
                listOf(Interval(24000, 36000)),
                DuckParams(floorDb = -12.0, lookaheadMs = 120.0, attackMs = 30.0),
            )
        approx(g[0], 1.0, 1e-9)
        assertTrue(g[23999] < 0.3, "antes de la voz ya bajó: ${g[23999]}")
        approx(g[30000], dbToLin(-12.0), 0.01)
    }

    @Test fun duckReleasesAfterVoice() {
        val g =
            duckGainFromIntervals(
                96000,
                listOf(Interval(10000, 20000)),
                DuckParams(lookaheadMs = 50.0, attackMs = 10.0, releaseMs = 100.0, holdMs = 0.0),
            )
        approx(g[90000], 1.0, 1e-9)
        assertTrue(g[22000] in 0.3..0.95)
    }

    @Test fun duckOverlappingVoicesTakeMin() {
        val g = duckGainFromIntervals(48000, listOf(Interval(10000, 20000), Interval(15000, 30000)))
        assertTrue(g[25000] < 0.3)
    }

    @Test fun duckGainV1Compat() {
        val voice = BooleanArray(1000) { it in 500..600 }
        val g = duckGain(voice, lookahead = 100, release = 100)
        assertTrue(g[450] < 1.0 && g[550] < 0.3 && g[0] == 1.0)
    }

    @Test fun voiceActivityFindsBurst() {
        val voice = DoubleArray(48000) { if (it in 12000..24000) 0.5 * sin(2 * PI * 200 * it / 48000) else 0.0 }
        val iv = voiceActivity(voice)
        assertEquals(1, iv.size)
        assertTrue(abs(iv[0].startSample - 12000) < 4800)
    }

    @Test fun voiceActivitySilenceEmpty() {
        assertTrue(voiceActivity(DoubleArray(48000)).isEmpty())
    }

    @Test fun sidechainDucksMusicUnderVoice() {
        val music = sine(220.0, 1.0, amp = 0.5)
        val voice = DoubleArray(48000) { if (it in 12000..36000) 0.6 * sin(2 * PI * 300 * it / 48000) else 0.0 }
        val out = duckSidechain(music, voice)
        val during = rms(out.samples.sliceArray(20000..30000))
        val before = rms(out.samples.sliceArray(1000..8000))
        assertTrue(during < before * 0.5, "durante=$during antes=$before")
    }

    @Test fun sfxDeterministicPerSeed() {
        assertArrayEquals(synthSfx(SfxKind.WHOOSH, seed = 3), synthSfx(SfxKind.WHOOSH, seed = 3))
        assertFalse(synthSfx(SfxKind.WHOOSH, seed = 3).contentEquals(synthSfx(SfxKind.WHOOSH, seed = 4)))
    }

    @Test fun sfxAllKindsNonSilentBounded() {
        for (k in SfxKind.values()) {
            val s = synthSfx(k)
            assertTrue(s.isNotEmpty() && peak(s) > 0.1 && peak(s) < 1.6, "$k peak=${peak(s)}")
        }
    }

    @Test fun popDecays() {
        val s = synthSfx(SfxKind.POP)
        assertTrue(
            rms(s.takeLast(1000).toDoubleArray()) < rms(s.take(1000).toDoubleArray()),
        )
    }

    @Test fun riserGrows() {
        val s = synthSfx(SfxKind.RISER)
        assertTrue(
            rms(s.takeLast(4000).toDoubleArray()) > rms(s.take(4000).toDoubleArray()) * 2,
        )
    }

    @Test fun whooshEnvelopeEndsQuiet() {
        val s = synthSfx(SfxKind.WHOOSH)
        assertTrue(abs(s.first()) < 0.05 && abs(s.last()) < 0.05)
    }

    @Test fun sfxPitchChangesTone() {
        val lo = goertzel(synthSfx(SfxKind.BLIP, pitch = 1.0), 880.0, 48000)
        val hi = goertzel(synthSfx(SfxKind.BLIP, pitch = 2.0), 1760.0, 48000)
        assertTrue(lo > 0.2 && hi > 0.2)
    }

    @Test fun placeSfxExactSampleAndPan() {
        val l = DoubleArray(48000)
        val r = DoubleArray(48000)
        val rep = placeSfxEvents(l, r, listOf(SfxEvent(SfxKind.CLICK, atSample = 10000, gainDb = 0.0, pan = -1.0)))
        assertEquals(1, rep.placed)
        assertTrue(l.sliceArray(10000..11000).any { it != 0.0 })
        assertTrue(r.all { it == 0.0 })
        assertTrue(l.sliceArray(0..9999).all { it == 0.0 })
    }

    @Test fun sfxDensityLimitDrops() {
        val l = DoubleArray(96000)
        val r = DoubleArray(96000)
        val events = (0 until 10).map { SfxEvent(SfxKind.CLICK, atSample = it * 1000) }
        val rep = placeSfxEvents(l, r, events, maxPerSecond = 3)
        assertEquals(3, rep.placed)
        assertEquals(7, rep.droppedByDensity)
    }

    @Test fun sfxClippedCountedAtEnd() {
        val l = DoubleArray(1000)
        val r = DoubleArray(1000)
        val rep = placeSfxEvents(l, r, listOf(SfxEvent(SfxKind.DING, atSample = 900)))
        assertTrue(rep.clippedSamples > 0)
    }

    @Test fun placeSfxMonoCompat() {
        val mix = DoubleArray(10)
        placeSfx(mix, doubleArrayOf(1.0, 1.0), atSample = 3)
        assertEquals(1.0, mix[3])
        assertEquals(0.0, mix[2])
    }
}
