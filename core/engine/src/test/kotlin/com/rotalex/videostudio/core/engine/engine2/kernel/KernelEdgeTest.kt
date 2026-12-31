package com.rotalex.videostudio.core.engine.engine2.kernel

import com.rotalex.videostudio.core.engine.engine2.core.Vec2
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sin

class KernelEdgeTest {
    @Test
    fun sharpenAndEdgeDetect() {
        val flat = RgbaImage.solid(8, 8, 0.5f, 0.5f, 0.5f)
        val sharpened = ReferenceKernels.sharpen(flat, 1f)
        assertEquals(0.5f, sharpened.get(4, 4, 0), 0.01f)
        val edges = ReferenceKernels.edgeDetect(flat)
        assertEquals(0f, edges.get(4, 4, 0), 0.01f)
        val split =
            RgbaImage(
                8,
                8,
                FloatArray(256) { i ->
                    val x = (i / 4) % 8
                    if (i % 4 == 3) {
                        1f
                    } else if (x < 4) {
                        0f
                    } else {
                        1f
                    }
                },
            )
        val splitEdges = ReferenceKernels.edgeDetect(split)
        assertTrue(splitEdges.get(4, 4, 0) > 0.5f)
    }

    @Test
    fun vignetteDarkensCorners() {
        val image = RgbaImage.solid(101, 101, 1f, 1f, 1f)
        val vignetted = ReferenceKernels.vignette(image, strength = 0.8f)
        assertEquals(1f, vignetted.get(50, 50, 0), 0.01f)
        assertTrue(vignetted.get(0, 0, 0) < 0.4f)
    }

    @Test
    fun equalizeSpreadsHistogram() {
        // Mostly dark image with a bright patch.
        val image =
            RgbaImage(
                10,
                10,
                FloatArray(400) { i ->
                    val pixel = i / 4
                    if (i % 4 == 3) {
                        1f
                    } else if (pixel < 90) {
                        0.1f
                    } else {
                        0.9f
                    }
                },
            )
        val equalized = ImageOps.equalize(image)
        val statsBefore = ImageOps.stats(image)
        val statsAfter = ImageOps.stats(equalized)
        assertTrue(statsAfter.lumaVariance >= statsBefore.lumaVariance * 0.5)
        val histogram = ImageOps.lumaHistogram(image)
        assertEquals(100, histogram.sum())
    }

    @Test
    fun morphologyOpeningRemovesSpeckle() {
        val image = RgbaImage.solid(21, 21, 0f, 0f, 0f)
        image.set(10, 10, 1f, 1f, 1f, 1f)
        val opened = ImageOps.opening(image, radius = 1)
        assertEquals(0f, opened.get(10, 10, 0), 0.01f)
        val block = RgbaImage.solid(21, 21, 0f, 0f, 0f)
        for (y in 8..12) for (x in 8..12) block.set(x, y, 1f, 1f, 1f, 1f)
        val openedBlock = ImageOps.opening(block, radius = 1)
        assertEquals(1f, openedBlock.get(10, 10, 0), 0.01f)
    }

    @Test
    fun featherMaskRamp() {
        val mask = BooleanArray(100) { it % 10 < 5 }
        val feathered = ImageOps.featherMask(mask, 10, 10, featherPixels = 2f)
        assertTrue(feathered[0] > 0.9f)
        assertTrue(feathered[9] < 0.1f)
        assertTrue(feathered[4] in 0.4f..0.9f)
    }

    @Test
    fun biquadLowPassAttenuatesHighFrequency() {
        val sampleRate = 48000
        val highFreq = DoubleArray(sampleRate) { i -> sin(2 * Math.PI * 12000 * i / sampleRate) }
        val lowFreq = DoubleArray(sampleRate) { i -> sin(2 * Math.PI * 100 * i / sampleRate) }
        val filterHigh = AudioKernels.Biquad.lowPass(sampleRate, 1000.0)
        val filteredHigh = filterHigh.processBlock(highFreq)
        val filterLow = AudioKernels.Biquad.lowPass(sampleRate, 1000.0)
        val filteredLow = filterLow.processBlock(lowFreq)
        assertTrue(AudioKernels.rms(filteredHigh) < AudioKernels.rms(highFreq) * 0.3)
        assertTrue(AudioKernels.rms(filteredLow) > AudioKernels.rms(lowFreq) * 0.8)
    }

    @Test
    fun compressorReducesPeaks() {
        val sampleRate = 48000
        val loud = DoubleArray(sampleRate) { i -> 0.9 * sin(2 * Math.PI * 440 * i / sampleRate) }
        val compressor =
            AudioKernels.Compressor(
                sampleRate,
                thresholdDb = -20.0,
                ratio = 4.0,
            )
        val compressed = compressor.processBlock(loud)
        // Skip attack transient.
        val tail = compressed.copyOfRange(sampleRate / 2, sampleRate)
        assertTrue(AudioKernels.peak(tail) < 0.9)
        assertTrue(AudioKernels.peak(tail) > 0.1)
    }

    @Test
    fun sincResamplePreservesTone() {
        val sampleRate = 48000
        val tone = DoubleArray(sampleRate) { i -> 0.5 * sin(2 * Math.PI * 440 * i / sampleRate) }
        val down = AudioKernels.resampleSinc(tone, 48000, 24000)
        assertEquals(sampleRate / 2, down.size)
        assertEquals(0.5, AudioKernels.peak(down), 0.05)
        val mixed =
            AudioKernels.mix(
                listOf(
                    AudioKernels.Track(DoubleArray(100) { 0.5 }, gainDb = 0.0, offsetSamples = 0),
                    AudioKernels.Track(DoubleArray(100) { 0.5 }, gainDb = -6.0, offsetSamples = 50),
                ),
            )
        assertEquals(150, mixed.size)
        assertTrue(abs(mixed[75] - 0.75) < 0.01)
    }

    @Test
    fun sdfCompositeShapes() {
        val ring = SdfShapes.ring(Vec2(50.0, 50.0), radius = 30.0, thickness = 10.0)
        assertTrue(ring.distance(Vec2(80.0, 50.0)) <= 0.0)
        assertTrue(ring.distance(Vec2(50.0, 50.0)) > 0.0)
        val box = SdfShapes.roundedBox(Vec2(50.0, 50.0), 40.0, 20.0, cornerRadius = 10.0)
        assertTrue(box.distance(Vec2(50.0, 50.0)) < 0.0)
        assertTrue(box.distance(Vec2(95.0, 50.0)) > 0.0)
        val subtracted =
            SdfShapes.subtract(
                SdfShapes.circle(Vec2(50.0, 50.0), 30.0),
                SdfShapes.circle(Vec2(50.0, 50.0), 15.0),
            )
        assertTrue(subtracted.distance(Vec2(50.0, 50.0)) > 0.0)
        assertTrue(subtracted.distance(Vec2(72.0, 50.0)) < 0.0)
        val repeated = SdfShapes.repeat(SdfShapes.circle(Vec2.ZERO, 5.0), 20.0, 20.0)
        assertEquals(
            repeated.distance(Vec2(3.0, 3.0)),
            repeated.distance(Vec2(23.0, 23.0)),
            1e-9,
        )
    }
}
