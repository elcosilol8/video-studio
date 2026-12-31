package com.rotalex.videostudio.core.engine.audio.dsp

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.*

class MixerWavTest {
    private fun approx(
        a: Double,
        b: Double,
        eps: Double,
    ) = assertTrue(abs(a - b) < eps, "$a != $b (eps $eps)")

    private val noMaster = MasterChain(limiter = null)

    private fun simpleMixer(
        track: Track,
        bus: Bus = Bus("main"),
        n: Int = 48000,
        master: MasterChain = noMaster,
    ) = Mixer(48000, n, listOf(track), listOf(bus), master)

    @Test fun beatMath() {
        assertEquals(24000, beatToSample(1.0, 120.0, 48000))
        assertEquals(24000, quantizeToBeat(25000, 120.0, 48000))
        assertEquals(12000, quantizeToBeat(13000, 120.0, 48000, subdivision = 2.0))
    }

    @Test fun automationLinearStepSmooth() {
        val lin = AutomationLane(listOf(AutomationPoint(0, 0.0), AutomationPoint(100, 10.0)))
        approx(lin.valueAt(50), 5.0, 1e-9)
        approx(lin.valueAt(-5), 0.0, 1e-9)
        approx(lin.valueAt(500), 10.0, 1e-9)
        val step = AutomationLane(listOf(AutomationPoint(0, 1.0), AutomationPoint(100, 2.0)), AutomationMode.STEP)
        approx(step.valueAt(99), 1.0, 1e-9)
        approx(step.valueAt(100), 2.0, 1e-9)
        val smooth = AutomationLane(listOf(AutomationPoint(0, 0.0), AutomationPoint(100, 10.0)), AutomationMode.SMOOTH)
        approx(smooth.valueAt(50), 5.0, 1e-9)
        assertTrue(smooth.valueAt(25) < 2.5)
    }

    @Test fun automationEmptyDefault() {
        approx(AutomationLane(emptyList(), defaultValue = 3.0).valueAt(10), 3.0, 1e-9)
    }

    @Test fun clipPlacementExact() {
        val clip = Clip(DoubleArray(100) { 0.5 }, startSample = 1000)
        val out = renderMix(simpleMixer(Track("t", "main", listOf(clip))))
        assertTrue(out.left.sliceArray(0..999).all { it == 0.0 })
        approx(out.left[1050], 0.5, 0.01)
        approx(out.right[1050], 0.5, 0.01)
    }

    @Test fun clipGainAndPan() {
        val clip = Clip(sine(440.0, 0.5, amp = 0.5), 0, gainDb = -6.0, pan = 1.0)
        val out = renderMix(simpleMixer(Track("t", "main", listOf(clip))))
        assertTrue(peak(out.left) < 0.01)
        approx(peak(out.right), 0.5 * dbToLin(-6.0) * sqrt(2.0), 0.02)
    }

    @Test fun clipOffsetAndLength() {
        val clip = Clip(DoubleArray(1000) { it.toDouble() / 1000 }, 0, offsetSamples = 500, lengthSamples = 100)
        approx(clip.sampleAt(0), 0.5, 1e-9)
        assertEquals(100, clip.effectiveLength)
    }

    @Test fun clipLoop() {
        val clip = Clip(doubleArrayOf(1.0, 0.0), 0, lengthSamples = 6, loop = true)
        assertEquals(1.0, clip.sampleAt(4))
        assertEquals(0.0, clip.sampleAt(5))
    }

    @Test fun clipFades() {
        val clip = Clip(DoubleArray(1000) { 1.0 }, 0, fadeInSamples = 100, fadeOutSamples = 100)
        approx(clip.sampleAt(0), 0.0, 1e-9)
        approx(clip.sampleAt(500), 1.0, 1e-9)
        assertTrue(clip.sampleAt(999) < 0.02)
    }

    @Test fun muteAndSolo() {
        val loud = Track("a", "main", listOf(Clip(sine(440.0, 0.5, amp = 0.5), 0)))
        val muted = loud.copy(name = "b", mute = true)
        val out = renderMix(Mixer(48000, 48000, listOf(loud, muted), listOf(Bus("main")), noMaster))
        approx(peak(out.left), 0.5, 0.02)
        val soloOut =
            renderMix(
                Mixer(
                    48000,
                    48000,
                    listOf(loud, loud.copy(name = "b", solo = true)),
                    listOf(Bus("main")),
                    noMaster,
                ),
            )
        approx(peak(soloOut.left), 0.5, 0.02) // solo la pista b, no suma doble
    }

    @Test fun busMuteSilences() {
        val out =
            renderMix(
                simpleMixer(
                    Track("t", "main", listOf(Clip(sine(440.0, 0.5, amp = 0.5), 0))),
                    bus = Bus("main", mute = true),
                ),
            )
        approx(peak(out.left), 0.0, 1e-12)
        assertFalse(out.buses[0].active)
    }

    @Test fun gainAutomationInRender() {
        val track =
            Track(
                "t",
                "main",
                listOf(Clip(DoubleArray(48000) { 0.4 }, 0)),
                gainAutomationDb = AutomationLane(listOf(AutomationPoint(0, 0.0), AutomationPoint(48000, -20.0))),
            )
        val out = renderMix(simpleMixer(track))
        approx(out.left[100], 0.4, 0.02)
        assertTrue(out.left[47000] < 0.06)
    }

    @Test fun panAutomationInRender() {
        val track =
            Track(
                "t",
                "main",
                listOf(Clip(DoubleArray(48000) { 0.4 }, 0)),
                panAutomation = AutomationLane(listOf(AutomationPoint(0, -1.0), AutomationPoint(48000, 1.0))),
            )
        val out = renderMix(simpleMixer(track))
        assertTrue(out.left[100] > out.right[100] * 3)
        assertTrue(out.right[47000] > out.left[47000] * 3)
    }

    @Test fun busEqInsert() {
        val bus = Bus("main", eq = listOf(EqBand(BiquadType.LOWPASS, 500.0, 0.7071)))
        val out = renderMix(simpleMixer(Track("t", "main", listOf(Clip(sine(8000.0, 0.5, amp = 0.8), 0))), bus = bus))
        assertTrue(rms(out.left.drop(4800).toDoubleArray()) < 0.05)
    }

    @Test fun busCompressorInsert() {
        val bus = Bus("main", compressor = CompressorParams(thresholdDb = -20.0, ratio = 8.0, attackMs = 1.0))
        val out = renderMix(simpleMixer(Track("t", "main", listOf(Clip(sine(440.0, 0.5, amp = 0.95), 0))), bus = bus))
        assertTrue(peak(out.left.drop(4800).toDoubleArray()) < 0.6)
    }

    @Test fun busDuckingUnderVoiceIntervals() {
        val bus =
            Bus(
                "music",
                duckVoiceIntervals = listOf(Interval(12000, 36000)),
                duckParams = DuckParams(floorDb = -14.0, lookaheadMs = 100.0, attackMs = 20.0),
            )
        val out =
            renderMix(
                Mixer(
                    48000,
                    48000,
                    listOf(Track("m", "music", listOf(Clip(sine(220.0, 1.0, amp = 0.5), 0)))),
                    listOf(bus),
                    noMaster,
                ),
            )
        val during = rms(out.left.sliceArray(20000..30000))
        val before = rms(out.left.sliceArray(500..4000))
        assertTrue(during < before * 0.4, "durante=$during antes=$before")
    }

    @Test fun busSfxEventsPlaced() {
        val bus = Bus("sfx", sfxEvents = listOf(SfxEvent(SfxKind.POP, atSample = 24000, gainDb = -3.0)))
        val out = renderMix(Mixer(48000, 48000, emptyList(), listOf(bus), noMaster))
        assertEquals(1, out.sfxReport.placed)
        assertTrue(out.left.sliceArray(0..20000).all { it == 0.0 })
        assertTrue(peak(out.left) > 0.1)
    }

    @Test fun masterLimiterCeiling() {
        val out =
            renderMix(
                simpleMixer(
                    Track("t", "main", listOf(Clip(sine(440.0, 0.5, amp = 1.8), 0))),
                    master = MasterChain(limiter = LimiterParams(ceilingDb = -1.0)),
                ),
            )
        assertTrue(peak(out.left) <= dbToLin(-1.0) + 1e-9)
    }

    @Test fun masterNormalizeToMinus14() {
        val out =
            renderMix(
                simpleMixer(
                    Track("t", "main", listOf(Clip(sine(1000.0, 2.0, amp = 0.05), 0))),
                    n = 96000,
                    master = MasterChain(limiter = LimiterParams(-1.0), normalizeTargetLufs = -14.0),
                ),
            )
        approx(out.loudness.integratedLufs, -14.0, 0.5)
        assertTrue(out.normalizeGainDb > 0)
    }

    @Test fun renderDeterministic() {
        val mixer =
            simpleMixer(
                Track("t", "main", listOf(Clip(whiteNoise(0.5, seed = 9), 100))),
                bus = Bus("main", eq = ParametricEq.voice().bands, sfxEvents = listOf(SfxEvent(SfxKind.WHOOSH, 5000))),
            )
        val a = renderMix(mixer)
        val b = renderMix(mixer)
        assertArrayEquals(a.left, b.left)
        assertArrayEquals(a.right, b.right)
    }

    @Test fun invalidBusReferenceThrows() {
        assertThrows(IllegalArgumentException::class.java) {
            Mixer(48000, 100, listOf(Track("t", "nope")), listOf(Bus("main")))
        }
    }

    @Test fun fullTimelineVoiceMusicSfx() {
        // Escenario reel: voz 0.5-2.5s, música duckada, SFX en beat, master -14 LUFS
        val sr = 48000
        val n = sr * 3
        val voice = Track("voz", "voice", listOf(Clip(sine(300.0, 2.0, sr, 0.4), sr / 2)))
        val music = Track("musica", "music", listOf(Clip(sine(180.0, 3.0, sr, 0.35), 0)))
        val mixer =
            Mixer(
                sr,
                n,
                listOf(voice, music),
                listOf(
                    Bus(
                        "voice",
                        eq = ParametricEq.voice().bands,
                        compressor = CompressorParams(thresholdDb = -18.0, ratio = 3.0),
                    ),
                    Bus(
                        "music",
                        eq = ParametricEq.musicBed().bands,
                        duckVoiceIntervals = listOf(Interval(sr / 2, sr / 2 + sr * 2)),
                        sfxEvents = listOf(SfxEvent(SfxKind.POP, beatToSample(2.0, 120.0, sr))),
                    ),
                ),
                MasterChain(limiter = LimiterParams(-1.0), normalizeTargetLufs = -14.0),
            )
        val out = renderMix(mixer)
        approx(out.durationSeconds, 3.0, 1e-9)
        approx(out.loudness.integratedLufs, -14.0, 0.6)
        assertTrue(out.loudness.truePeakDbtp <= -0.8)
        assertEquals(2, out.buses.size)
        assertTrue(out.buses.all { it.active })
    }

    @Test fun wavRoundTripPcm16() {
        val s = sine(440.0, 0.5, amp = 0.7)
        val decoded = decodeWav(encodeWav(listOf(s), 48000, WavFormat.PCM16))
        assertEquals(48000, decoded.sr)
        assertEquals(1, decoded.channels.size)
        for (i in s.indices step 100) approx(decoded.channels[0][i], s[i], 1.0 / 32768 + 1e-4)
    }

    @Test fun wavRoundTripPcm24() {
        val s = sine(440.0, 0.2, amp = 0.7)
        val decoded = decodeWav(encodeWav(listOf(s, s), 44100, WavFormat.PCM24))
        assertEquals(2, decoded.channels.size)
        for (i in s.indices step 100) approx(decoded.channels[1][i], s[i], 1e-5)
    }

    @Test fun wavRoundTripFloat32Exact() {
        val s = sine(440.0, 0.2, amp = 0.7)
        val decoded = decodeWav(encodeWav(listOf(s), 48000, WavFormat.FLOAT32))
        for (i in s.indices step 100) approx(decoded.channels[0][i], s[i].toFloat().toDouble(), 1e-9)
    }

    @Test fun wavRoundTripPcm32() {
        val s = sine(440.0, 0.2, amp = 0.7)
        val decoded = decodeWav(encodeWav(listOf(s), 48000, WavFormat.PCM32))
        for (i in s.indices step 100) approx(decoded.channels[0][i], s[i], 1e-6)
    }

    @Test fun wavClipsOverFullScale() {
        val decoded = decodeWav(encodeWav(listOf(doubleArrayOf(2.0, -2.0)), 48000))
        approx(decoded.channels[0][0], 1.0, 0.001)
        approx(decoded.channels[0][1], -1.0, 0.001)
    }

    @Test fun wavHeaderTags() {
        val bytes = encodeWav(listOf(DoubleArray(10)), 48000)
        assertEquals("RIFF", String(bytes, 0, 4))
        assertEquals("WAVE", String(bytes, 8, 4))
        assertEquals("data", String(bytes, 36, 4))
        assertEquals(44 + 20, bytes.size)
    }

    @Test fun wavCorruptThrows() {
        assertThrows(WavException::class.java) { decodeWav(ByteArray(10)) }
        assertThrows(WavException::class.java) { decodeWav(ByteArray(100) { 65 }) }
    }

    @Test fun wavSkipsUnknownChunks() {
        // inserta un chunk LIST impar entre fmt y data: el parser debe saltarlo con padding
        val base = encodeWav(listOf(sine(440.0, 0.1, amp = 0.5)), 48000)
        val list = "LIST".toByteArray() + byteArrayOf(3, 0, 0, 0) + byteArrayOf(1, 2, 3, 0)
        val patched = base.sliceArray(0 until 36) + list + base.sliceArray(36 until base.size)
        // corregir tamaño RIFF
        val riffSize = patched.size - 8
        for (i in 0..3) patched[4 + i] = ((riffSize shr (8 * i)) and 0xFF).toByte()
        val decoded = decodeWav(patched)
        assertEquals(4800, decoded.frames)
        approx(peak(decoded.channels[0]), 0.5, 0.01)
    }

    @Test fun wavFileRoundTrip() {
        val f = File.createTempFile("mix", ".wav")
        try {
            writeWav(f, listOf(sine(440.0, 0.3, amp = 0.4), sine(550.0, 0.3, amp = 0.4)), 48000)
            val back = readWav(f)
            assertEquals(2, back.channels.size)
            approx(back.durationSeconds, 0.3, 0.01)
        } finally {
            f.delete()
        }
    }
}
