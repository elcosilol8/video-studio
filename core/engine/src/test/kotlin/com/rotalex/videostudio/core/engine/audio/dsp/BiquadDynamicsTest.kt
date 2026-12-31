package com.rotalex.videostudio.core.engine.audio.dsp

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class BiquadDynamicsTest {
    private fun approx(
        a: Double,
        b: Double,
        eps: Double = 1e-6,
    ) = assertTrue(abs(a - b) < eps, "$a != $b (eps $eps)")

    @Test fun dbConversionsRoundTrip() {
        approx(dbToLin(linToDb(0.25)), 0.25)
        approx(linToDb(1.0), 0.0)
        approx(dbToLin(-6.0), 0.5012, 1e-3)
    }

    @Test fun panLawConstantPower() {
        for (p in listOf(-1.0, -0.5, 0.0, 0.5, 1.0)) {
            val (l, r) = panGains(p)
            approx(l * l + r * r, 1.0)
        }
    }

    @Test fun panExtremes() {
        approx(panGains(-1.0).first, 1.0)
        approx(panGains(1.0).second, 1.0)
        approx(panGains(0.0).first, sqrt(0.5))
    }

    @Test fun sinePeakAndRms() {
        val s = sine(440.0, 1.0, amp = 0.8)
        approx(peak(s), 0.8, 0.01)
        approx(rms(s), 0.8 / sqrt(2.0), 0.01)
    }

    @Test fun crestOfSineIs3Db() {
        approx(crestDb(sine(440.0, 1.0, amp = 1.0)), 3.01, 0.1)
    }

    @Test fun noiseSeedDeterministic() {
        assertArrayEquals(whiteNoise(0.1, seed = 7), whiteNoise(0.1, seed = 7))
        assertFalse(whiteNoise(0.1, seed = 7).contentEquals(whiteNoise(0.1, seed = 8)))
    }

    @Test fun pinkNoiseBounded() {
        assertTrue(peak(pinkNoise(1.0, amp = 0.5)) < 1.5)
    }

    @Test fun adsrShape() {
        val e = Adsr(0.1, 0.1, 0.5, 0.1).render(1.0)
        approx(e[4800], 1.0, 0.02)
        approx(e[24000], 0.5, 0.01)
        assertTrue(
            e.last() < 0.05,
        )
    }

    @Test fun fadesEndpoints() {
        val f = applyFades(DoubleArray(1000) { 1.0 }, 100, 100)
        approx(f[0], 0.0)
        approx(f[500], 1.0)
        assertTrue(
            f.last() < 0.02,
        )
    }

    @Test fun goertzelFindsTone() {
        val s = sine(1000.0, 0.5, amp = 0.6)
        approx(goertzel(s, 1000.0, 48000), 0.6, 0.02)
        assertTrue(
            goertzel(s, 3000.0, 48000) < 0.05,
        )
    }

    @Test fun resampleLength() {
        assertEquals(24000, resampleLinear(sine(440.0, 1.0), 48000, 24000).size)
        assertEquals(48000, resampleLinear(sine(440.0, 0.5), 24000, 48000).size)
    }

    @Test fun zeroCrossingApproxFreq() {
        approx(zeroCrossingRate(sine(440.0, 1.0), 48000), 440.0, 5.0)
    }

    @Test fun dcRemoval() {
        val s = DoubleArray(1000) { 0.3 + sin(it * 0.1) * 0.1 }
        approx(dcOffset(removeDc(s)), 0.0, 1e-9)
    }

    @Test fun softClipBoundedAndOdd() {
        assertTrue(abs(softClip(100.0)) < 1.0)
        approx(softClip(-0.5), -softClip(0.5))
    }

    @Test fun chirpLength() {
        assertEquals(48000, chirp(100.0, 1000.0, 1.0).size)
    }

    @Test fun delayShifts() {
        val d = delay(doubleArrayOf(1.0, 2.0, 3.0), 2)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 1.0), d)
    }

    @Test fun lowpassPassesLowBlocksHigh() {
        val c = rbjCoeffs(BiquadType.LOWPASS, 1000.0, 0.7071, 48000.0)
        approx(c.magnitudeDb(10.0, 48000.0), 0.0, 0.1)
        assertTrue(c.magnitudeDb(10000.0, 48000.0) < -30)
    }

    @Test fun highpassBlocksLowPassesHigh() {
        val c = rbjCoeffs(BiquadType.HIGHPASS, 1000.0, 0.7071, 48000.0)
        assertTrue(c.magnitudeDb(100.0, 48000.0) < -30)
        approx(c.magnitudeDb(10000.0, 48000.0), 0.0, 0.5)
    }

    @Test fun peakingCenterGainExact() {
        val c = rbjCoeffs(BiquadType.PEAKING, 1000.0, 1.0, 48000.0, 6.0)
        approx(c.magnitudeDb(1000.0, 48000.0), 6.0, 0.05)
        approx(c.magnitudeDb(50.0, 48000.0), 0.0, 0.3)
    }

    @Test fun peakingCut() {
        approx(rbjCoeffs(BiquadType.PEAKING, 500.0, 2.0, 48000.0, -9.0).magnitudeDb(500.0, 48000.0), -9.0, 0.05)
    }

    @Test fun lowShelfBoostsLowsOnly() {
        val c = rbjCoeffs(BiquadType.LOWSHELF, 200.0, 0.7071, 48000.0, 6.0)
        approx(c.magnitudeDb(20.0, 48000.0), 6.0, 0.5)
        approx(c.magnitudeDb(10000.0, 48000.0), 0.0, 0.3)
    }

    @Test fun highShelfBoostsHighsOnly() {
        val c = rbjCoeffs(BiquadType.HIGHSHELF, 8000.0, 0.7071, 48000.0, 6.0)
        approx(c.magnitudeDb(20000.0, 48000.0), 6.0, 0.7)
        approx(c.magnitudeDb(100.0, 48000.0), 0.0, 0.3)
    }

    @Test fun notchKillsCenter() {
        assertTrue(rbjCoeffs(BiquadType.NOTCH, 1000.0, 4.0, 48000.0).magnitudeDb(1000.0, 48000.0) < -40)
    }

    @Test fun bandpassPeakAtCenter() {
        val c = rbjCoeffs(BiquadType.BANDPASS, 1000.0, 2.0, 48000.0)
        assertTrue(c.magnitudeDb(1000.0, 48000.0) > c.magnitudeDb(200.0, 48000.0) + 10)
    }

    @Test fun allpassFlatMagnitude() {
        val c = rbjCoeffs(BiquadType.ALLPASS, 1000.0, 1.0, 48000.0)
        for (f in listOf(50.0, 500.0, 1000.0, 5000.0, 15000.0)) approx(c.magnitudeDb(f, 48000.0), 0.0, 1e-6)
    }

    @Test fun allCoeffsStable() {
        for (t in BiquadType.values()) {
            for (f in listOf(40.0, 400.0, 4000.0, 16000.0)) {
                assertTrue(rbjCoeffs(t, f, 4.0, 48000.0, 6.0).stable, "$t $f")
            }
        }
    }

    @Test fun invalidFreqThrows() {
        assertThrows(IllegalArgumentException::class.java) { rbjCoeffs(BiquadType.LOWPASS, 30000.0, 1.0, 48000.0) }
    }

    @Test fun biquadProcessAttenuatesHighTone() {
        val out = Biquad.lowpass(1000.0).processBlock(sine(8000.0, 0.2, amp = 1.0))
        assertTrue(rms(out.drop(2000).toDoubleArray()) < 0.05)
    }

    @Test fun biquadResetDeterministic() {
        val f = Biquad.lowpass(1000.0)
        val a = f.processBlock(sine(440.0, 0.1))
        f.reset()
        assertArrayEquals(a, f.processBlock(sine(440.0, 0.1)))
    }

    @Test fun eqResponseSumsBands() {
        val eq = ParametricEq(listOf(EqBand(BiquadType.PEAKING, 1000.0, 1.0, 3.0), EqBand(BiquadType.PEAKING, 1000.0, 1.0, 3.0)))
        approx(eq.responseDb(1000.0), 6.0, 0.1)
    }

    @Test fun eqDisabledBandIgnored() {
        val eq = ParametricEq(listOf(EqBand(BiquadType.PEAKING, 1000.0, 1.0, 12.0, enabled = false)))
        approx(eq.responseDb(1000.0), 0.0, 1e-9)
    }

    @Test fun voicePresetPresenceBoost() {
        assertTrue(ParametricEq.voice().responseDb(3000.0) > 2.0)
        assertTrue(
            ParametricEq.voice().responseDb(40.0) < -6,
        )
    }

    @Test fun musicBedLeavesHole() {
        assertTrue(ParametricEq.musicBed().responseDb(2000.0) < -2.0)
    }

    @Test fun staticGrAboveThreshold() {
        val p = CompressorParams(thresholdDb = -18.0, ratio = 4.0, kneeDb = 0.0)
        approx(staticGainReductionDb(-6.0, p), -9.0)
        approx(staticGainReductionDb(-30.0, p), 0.0)
    }

    @Test fun staticGrKneeSmooth() {
        val p = CompressorParams(thresholdDb = -18.0, ratio = 4.0, kneeDb = 12.0)
        val at = staticGainReductionDb(-18.0, p)
        assertTrue(at < 0 && at > -3)
        approx(staticGainReductionDb(-30.0, p), 0.0)
        assertTrue(staticGainReductionDb(-12.0, p) < at)
    }

    @Test fun compressorReducesLoudSine() {
        val input = sine(440.0, 0.5, amp = 0.9)
        val out = compress(input, CompressorParams(thresholdDb = -20.0, ratio = 4.0, attackMs = 1.0))
        assertTrue(peak(out.samples.drop(4800).toDoubleArray()) < peak(input) * 0.7)
        assertTrue(out.maxReductionDb < -3)
    }

    @Test fun compressorLeavesQuietAlone() {
        val input = sine(440.0, 0.2, amp = 0.01)
        val out = compress(input, CompressorParams(thresholdDb = -18.0, ratio = 4.0))
        approx(peak(out.samples), peak(input), 0.002)
    }

    @Test fun compressorMakeupGain() {
        val input = sine(440.0, 0.2, amp = 0.05)
        val out = compress(input, CompressorParams(thresholdDb = -6.0, makeupDb = 6.0))
        approx(peak(out.samples), peak(input) * dbToLin(6.0), 0.01)
    }

    @Test fun compressorRmsDetectorWorks() {
        val out =
            compress(
                sine(440.0, 0.5, amp = 0.9),
                CompressorParams(thresholdDb = -20.0, ratio = 4.0, detector = Detector.RMS, attackMs = 1.0),
            )
        assertTrue(out.maxReductionDb < -2)
    }

    @Test fun compressorLookaheadDelaysSignal() {
        val input = DoubleArray(4800) { if (it == 1000) 0.5 else 0.0 }
        val out = compress(input, CompressorParams(thresholdDb = 0.0, lookaheadMs = 10.0))
        val peakIdx = out.samples.indices.maxByOrNull { abs(out.samples[it]) }!!
        assertEquals(1000 + 480, peakIdx)
    }

    @Test fun gateAttenuatesQuiet() {
        val out = gate(sine(440.0, 0.3, amp = 0.001), GateParams(thresholdDb = -30.0))
        assertTrue(peak(out.samples.drop(4800).toDoubleArray()) < 0.0005)
    }

    @Test fun gatePassesLoud() {
        val input = sine(440.0, 0.3, amp = 0.5)
        val out = gate(input, GateParams(thresholdDb = -30.0))
        approx(peak(out.samples.drop(4800).toDoubleArray()), 0.5, 0.05)
    }

    @Test fun limiterCeilingRespected() {
        val out = limitLookahead(sine(440.0, 0.5, amp = 2.0), LimiterParams(ceilingDb = -1.0))
        assertTrue(peak(out.samples) <= dbToLin(-1.0) + 1e-9, "peak=${peak(out.samples)}")
    }

    @Test fun limiterTransparentUnderCeiling() {
        val input = sine(440.0, 0.2, amp = 0.3)
        val out = limitLookahead(input, LimiterParams(ceilingDb = -1.0, lookaheadMs = 5.0))
        // tras el delay de lookahead, la señal sale intacta
        approx(peak(out.samples), 0.3, 0.01)
        assertTrue(out.maxReductionDb > -0.01)
    }

    @Test fun limiterGainDropsBeforePeakExits() {
        val input = DoubleArray(48000) { if (it == 24000) 2.0 else 0.1 }
        val out = limitLookahead(input, LimiterParams(ceilingDb = -1.0, lookaheadMs = 5.0))
        val look = 240
        assertTrue(out.gainReductionDb[24000] < -3, "GR en entrada del pico: ${out.gainReductionDb[24000]}")
        assertTrue(abs(out.samples[24000 + look]) <= dbToLin(-1.0) + 1e-9)
    }

    @Test fun limiterReleaseRecovers() {
        val input = DoubleArray(48000) { if (it < 1000) 2.0 else 0.1 }
        val out = limitLookahead(input, LimiterParams(ceilingDb = -1.0, releaseMs = 20.0))
        assertTrue(out.gainReductionDb.last() > -0.5)
    }

    @Test fun simpleLimitScales() {
        approx(peak(limit(DoubleArray(10) { 2.0 }, -1.0)), dbToLin(-1.0), 1e-9)
    }

    @Test fun deEssReducesSibilanceMoreThanVowel() {
        val sib = deEss(sine(6500.0, 0.3, amp = 0.8))
        val vowel = deEss(sine(300.0, 0.3, amp = 0.8))
        assertTrue(sib.maxReductionDb < vowel.maxReductionDb - 1, "${sib.maxReductionDb} vs ${vowel.maxReductionDb}")
    }
}
