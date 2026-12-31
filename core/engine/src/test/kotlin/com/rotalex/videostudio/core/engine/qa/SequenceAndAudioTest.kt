package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class SequenceAndAudioTest {
    private fun summary(
        index: Int,
        luma: Double,
        hash: Long,
    ): FrameSummary = FrameSummary(index, index * 33L, luma, 0, 255, hash, hash * 31)

    @Test
    fun frozenRunsDetected() {
        val frames = (0 until 40).map { summary(it, 100.0, if (it < 20) 7L else it.toLong()) }
        val issues = FrameSequenceQa.frozenRuns(frames, minRun = 15)
        assertEquals(1, issues.size)
        assertEquals(0, issues[0].startFrame)
        assertEquals(19, issues[0].endFrame)
        assertTrue(FrameSequenceQa.frozenRuns(frames, minRun = 25).isEmpty())
    }

    @Test
    fun blackAndWhiteRunsDetected() {
        val frames =
            (0 until 20).map {
                summary(it, if (it in 5..9) 1.0 else 120.0, it.toLong())
            }
        val issues = FrameSequenceQa.blankRuns(frames)
        assertEquals(1, issues.size)
        assertEquals("black", issues[0].kind)
    }

    @Test
    fun flickerDetectedButRampIsNotFlicker() {
        val flickering = (0 until 30).map { summary(it, if (it % 2 == 0) 80.0 else 120.0, it.toLong()) }
        assertTrue(FrameSequenceQa.flicker(flickering).isNotEmpty())
        val ramp = (0 until 30).map { summary(it, 50.0 + it * 4, it.toLong()) }
        assertTrue(FrameSequenceQa.flicker(ramp).isEmpty())
    }

    @Test
    fun hardCutsDetected() {
        val frames =
            listOf(
                summary(0, 100.0, 0L),
                summary(1, 100.0, 1L),
                summary(2, 100.0, -1L),
            )
        val cuts = FrameSequenceQa.hardCuts(frames, hashDistance = 28)
        assertEquals(1, cuts.size)
        assertEquals(2, cuts[0].startFrame)
    }

    @Test
    fun contentRectFindsLetterbox() {
        val frame =
            ArgbFrame.of(100, 100) { _, y ->
                if (y in 20 until 80) {
                    ArgbFrame.packArgb(255, 200, 200, 200)
                } else {
                    ArgbFrame.packArgb(255, 0, 0, 0)
                }
            }
        val rect = FrameSequenceQa.contentRect(frame)
        assertEquals(20, rect.y)
        assertEquals(60, rect.height)
    }

    @Test
    fun firstFrameCompleteGate() {
        val blank = ArgbFrame.solid(64, 64, ArgbFrame.packArgb(255, 0, 0, 0))
        assertEquals(QaVerdict.FAIL, FrameSequenceQa.firstFrameComplete(blank).verdict)
        val rich =
            ArgbFrame.of(64, 64) { x, y ->
                ArgbFrame.packArgb(255, x * 4, y * 4, (x + y) * 2)
            }
        assertEquals(QaVerdict.PASS, FrameSequenceQa.firstFrameComplete(rich).verdict)
    }

    @Test
    fun loopSeamWarnsOnJump() {
        val a = ArgbFrame.solid(32, 32, ArgbFrame.packArgb(255, 10, 10, 10))
        val b = ArgbFrame.solid(32, 32, ArgbFrame.packArgb(255, 240, 240, 240))
        assertEquals(QaVerdict.PASS, FrameSequenceQa.loopSeam(listOf(a, a)).verdict)
        assertEquals(QaVerdict.WARN, FrameSequenceQa.loopSeam(listOf(a, b)).verdict)
    }

    @Test
    fun motionMagnitudes() {
        val a = ArgbFrame.solid(16, 16, ArgbFrame.packArgb(255, 0, 0, 0))
        val b = ArgbFrame.solid(16, 16, ArgbFrame.packArgb(255, 100, 100, 100))
        val motion = FrameSequenceQa.motionMagnitudes(listOf(a, a, b))
        assertEquals(0.0, motion[0], 1e-9)
        assertEquals(100.0, motion[1], 1e-9)
    }

    @Test
    fun safeZoneChecks() {
        val safe = SafeZoneSpec.REELS.safeRect(1080, 1920)
        assertTrue(safe.width < 1080 && safe.height < 1920)
        val inside =
            SafeZoneQa.contentInsideSafeZone(
                1080,
                1920,
                PixelRect(safe.x + 10, safe.y + 10, 200, 100),
            )
        assertEquals(QaVerdict.PASS, inside.verdict)
        val escaping =
            SafeZoneQa.contentInsideSafeZone(
                1080,
                1920,
                PixelRect(0, 1800, 1080, 100),
            )
        assertEquals(QaVerdict.FAIL, escaping.verdict)
    }

    @Test
    fun contrastMath() {
        val black = ArgbFrame.packArgb(255, 0, 0, 0)
        val white = ArgbFrame.packArgb(255, 255, 255, 255)
        assertEquals(21.0, ContrastQa.contrastRatio(white, black), 0.1)
        assertEquals(1.0, ContrastQa.contrastRatio(white, white), 1e-9)
        val darkFrame = ArgbFrame.solid(64, 64, ArgbFrame.packArgb(255, 10, 17, 40))
        val result =
            ContrastQa.captionContrast(
                darkFrame,
                PixelRect(0, 40, 64, 20),
                white,
            )
        assertEquals(QaVerdict.PASS, result.verdict)
    }

    @Test
    fun sharpnessSeparatesEdgesFromBlur() {
        val checker =
            ArgbFrame.of(64, 64) { x, y ->
                if ((x + y) % 2 == 0) {
                    ArgbFrame.packArgb(255, 255, 255, 255)
                } else {
                    ArgbFrame.packArgb(255, 0, 0, 0)
                }
            }
        val flat = ArgbFrame.solid(64, 64, ArgbFrame.packArgb(255, 128, 128, 128))
        assertTrue(SharpnessQa.laplacianVariance(checker) > SharpnessQa.laplacianVariance(flat))
        assertEquals(QaVerdict.FAIL, SharpnessQa.sharpnessCheck(flat, 40.0).verdict)
    }

    @Test
    fun sineStatsAndLoudness() {
        val tone = PcmAudio.sine(48_000, 2000, 1000.0, amplitude = 0.5, channels = 2)
        val stats = AudioQa.stats(tone)
        assertEquals(0.5, stats.peakLinear, 0.01)
        assertEquals(-6.02, stats.peakDbfs, 0.1)
        assertTrue(stats.truePeakDbfs >= stats.peakDbfs - 0.01)
        assertEquals(0L, stats.clippedSamples)
        // A -6 dBFS 1 kHz stereo tone lands near -6 LUFS (K-weight ~unity at 1 kHz).
        assertTrue(
            abs(stats.integratedLufs - (-6.0)) < 2.0,
            "LUFS was ${stats.integratedLufs}",
        )
        assertTrue(stats.silenceFraction < 0.05)
    }

    @Test
    fun silenceIsSilent() {
        val silence = PcmAudio.silence(48_000, 1000, channels = 2)
        val stats = AudioQa.stats(silence)
        assertEquals(0.0, stats.peakLinear, 1e-9)
        assertTrue(stats.integratedLufs.isInfinite() && stats.integratedLufs < 0)
        assertEquals(1.0, stats.silenceFraction, 1e-9)
        assertEquals(QaVerdict.FAIL, AudioQa.audioGate(silence).verdict)
    }

    @Test
    fun audioGatePassesAtTargetLoudness() {
        // Amplitude chosen so integrated loudness sits in -15.5..-13.5 LUFS.
        val tone = PcmAudio.sine(48_000, 3000, 1000.0, amplitude = 0.19, channels = 2)
        val result = AudioQa.audioGate(tone)
        assertEquals(
            QaVerdict.PASS,
            result.verdict,
            "gate failed: ${result.message} measurements=${result.measurements}",
        )
    }

    @Test
    fun clippingAndDcDetected() {
        val clipped = PcmAudio(48_000, 1, FloatArray(4800) { if (it % 2 == 0) 1f else -1f })
        assertEquals(4800L, AudioQa.clippedSamples(clipped))
        val dc = PcmAudio(48_000, 1, FloatArray(4800) { 0.25f })
        assertEquals(0.25, AudioQa.dcOffset(dc), 1e-6)
    }

    @Test
    fun silenceSegmentsFound() {
        val tone = PcmAudio.sine(48_000, 1000, 440.0, amplitude = 0.5)
        val gap = PcmAudio.silence(48_000, 800)
        val combined =
            PcmAudio(
                48_000,
                1,
                tone.samplesCopy() + gap.samplesCopy() + tone.samplesCopy(),
            )
        val segments = AudioQa.silenceSegments(combined, minMs = 300)
        assertEquals(1, segments.size)
        assertTrue(segments[0].first in 900..1100, "segment ${segments[0]}")
    }

    @Test
    fun stereoBalanceAndCorrelation() {
        val mono = PcmAudio.sine(48_000, 1000, 440.0, amplitude = 0.5, channels = 2)
        assertEquals(0.0, AudioQa.stereoBalanceDb(mono), 0.01)
        assertEquals(1.0, AudioQa.phaseCorrelation(mono), 0.001)
        val left = mono.channelData(0)
        val inverted =
            PcmAudio(
                48_000,
                2,
                FloatArray(left.size * 2) { i -> if (i % 2 == 0) left[i / 2] else -left[i / 2] },
            )
        assertEquals(-1.0, AudioQa.phaseCorrelation(inverted), 0.001)
    }

    @Test
    fun spectralAnalysisFindsTone() {
        val tone = PcmAudio.sine(48_000, 1000, 1000.0, amplitude = 0.5)
        val dominant = SpectralQa.dominantFrequencyHz(tone)
        assertTrue(abs(dominant - 1000.0) < 25.0, "dominant was $dominant")
        val centroid = SpectralQa.spectralCentroidHz(tone)
        assertTrue(abs(centroid - 1000.0) < 150.0, "centroid was $centroid")
        val bands = SpectralQa.bandEnergyFractions(tone)
        assertTrue(bands.getValue("mid") > 0.9, "bands $bands")
    }

    @Test
    fun fftMatchesKnownTransform() {
        // Impulse -> flat spectrum.
        val impulse = DoubleArray(8) { if (it == 0) 1.0 else 0.0 }
        val spectrum = SpectralQa.fft(impulse)
        for (bin in spectrum) assertEquals(1.0, bin.magnitude, 1e-9)
        // DC -> only bin 0.
        val dc = SpectralQa.fft(DoubleArray(8) { 1.0 })
        assertEquals(8.0, dc[0].magnitude, 1e-9)
        assertEquals(0.0, dc[1].magnitude, 1e-9)
    }
}
