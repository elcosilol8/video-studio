package com.rotalex.videostudio.core.engine.video

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReframeTest {
    @Test
    fun `crop rect geometry`() {
        val rect = CropRect(10, 20, 100, 50)
        assertEquals(110, rect.right)
        assertEquals(70, rect.bottom)
        assertEquals(60.0, rect.centerX, 1e-9)
        assertEquals(2.0, rect.aspect, 1e-9)
        assertTrue(rect.inside(200, 200))
        assertFalse(rect.inside(100, 100))
        val clamped = CropRect(-50, 500, 100, 50).clampedTo(200, 200)
        assertEquals(0, clamped.x)
        assertEquals(150, clamped.y)
    }

    @Test
    fun `crop iou`() {
        val a = CropRect(0, 0, 100, 100)
        assertEquals(1.0, a.iou(a), 1e-9)
        assertEquals(0.0, a.iou(CropRect(200, 200, 10, 10)), 1e-9)
        val half = a.iou(CropRect(50, 0, 100, 100))
        assertEquals(1.0 / 3.0, half, 1e-9)
    }

    @Test
    fun `crop lerp`() {
        val a = CropRect(0, 0, 100, 100)
        val b = CropRect(100, 50, 200, 100)
        val mid = a.lerp(b, 0.5)
        assertEquals(50, mid.x)
        assertEquals(25, mid.y)
        assertEquals(150, mid.width)
        assertEquals(a, a.lerp(b, 0.0))
        assertEquals(b, a.lerp(b, 1.0))
    }

    @Test
    fun `aspect ratio reduction`() {
        assertEquals("16:9", AspectRatio(1920, 1080).toString())
        assertEquals("9:16", AspectRatio.VERTICAL_9_16.toString())
        assertTrue(AspectRatio.VERTICAL_9_16.isPortrait)
        assertFalse(AspectRatio.LANDSCAPE_16_9.isPortrait)
        assertEquals(1.0, AspectRatio.SQUARE.value, 1e-9)
    }

    @Test
    fun `max crop size fits frame`() {
        val (w, h) = Reframe.maxCropSize(1920, 1080, AspectRatio.VERTICAL_9_16)
        assertEquals(1080, h)
        assertEquals(607, w) // 1080 * 9/16 = 607.5 truncated
        val (w2, h2) = Reframe.maxCropSize(1080, 1920, AspectRatio.LANDSCAPE_16_9)
        assertEquals(1080, w2)
        assertEquals(607, h2)
        val center = Reframe.centerCrop(1920, 1080, AspectRatio.VERTICAL_9_16)
        assertTrue(center.inside(1920, 1080))
        assertEquals(0, center.width % 2)
        assertEquals(0, center.height % 2)
    }

    @Test
    fun `uniform saliency centers the crop`() {
        val saliency = SaliencyMap.uniform(32, 18)
        val crop = Reframe.bestCrop(saliency, 1920, 1080)
        val center = Reframe.centerCrop(1920, 1080, AspectRatio.VERTICAL_9_16)
        assertTrue(abs(crop.x - center.x) <= 16)
        assertEquals(center.width, crop.width)
    }

    @Test
    fun `saliency blob attracts crop`() {
        // Subject at left third.
        val left = SaliencyMap.gaussian(64, 36, cx = 0.2, cy = 0.5, sigma = 0.12)
        val cropLeft = Reframe.bestCrop(left, 1920, 1080)
        assertTrue(cropLeft.x < 400, "crop x=${cropLeft.x}")
        // Subject at right third.
        val right = SaliencyMap.gaussian(64, 36, cx = 0.8, cy = 0.5)
        val cropRight = Reframe.bestCrop(right, 1920, 1080)
        assertTrue(cropRight.x > 900, "crop x=${cropRight.x}")
        // Captured mass is high for the chosen crop.
        val mass = Reframe.capturedMass(left, cropLeft, 1920, 1080)
        assertTrue(mass > 0.85, "captured $mass")
    }

    @Test
    fun `saliency from luma finds edges`() {
        val w = 16
        val h = 16
        val luma =
            DoubleArray(w * h) { i ->
                if (i % w < w / 2) 0.0 else 1.0
            }
        val saliency = SaliencyMap.fromLuma(luma, w, h)
        val (peakX, _) = saliency.peakCell()
        // Peak sits on the vertical edge in the middle.
        assertTrue(peakX in 6..9, "peakX=$peakX")
        assertTrue(saliency.total() > 0)
        val normalized = saliency.normalized()
        val (nx, ny) = normalized.peakCell()
        assertEquals(1.0, normalized.at(nx, ny), 1e-9)
    }

    @Test
    fun `saliency centroid and blur`() {
        val blob = SaliencyMap.gaussian(32, 32, cx = 0.25, cy = 0.75)
        val (cx, cy) = blob.centroid()
        assertEquals(8.0, cx, 1.5)
        assertEquals(24.0, cy, 1.5)
        val blurred = blob.blurred(2)
        assertEquals(blob.gridWidth, blurred.gridWidth)
        assertTrue(blurred.total() > 0)
        // Blur spreads mass: peak decreases.
        val (px, py) = blob.peakCell()
        assertTrue(blurred.at(px, py) < blob.at(px, py))
    }

    @Test
    fun `integral image sums`() {
        val map = SaliencyMap.uniform(4, 3)
        assertEquals(12.0, map.total(), 1e-9)
        val integral = map.integralImage()
        assertEquals(12.0, integral.last(), 1e-9)
    }

    @Test
    fun `safe margin keeps crop off edges`() {
        val edge = SaliencyMap.gaussian(64, 36, cx = 0.02, cy = 0.5)
        val crop =
            Reframe.bestCrop(
                edge,
                1920,
                1080,
                ReframeOptions(safeMarginFraction = 0.05),
            )
        assertTrue(crop.x >= 90, "crop x=${crop.x}")
    }

    @Test
    fun `smooth path limits velocity`() {
        val crops =
            listOf(
                CropRect(0, 0, 600, 1080),
                CropRect(1200, 0, 600, 1080),
                CropRect(1200, 0, 600, 1080),
                CropRect(1200, 0, 600, 1080),
            )
        val smoothed =
            Reframe.smoothPath(
                crops,
                alpha = 1.0,
                maxVelocityPxPerFrame = 100.0,
            )
        assertEquals(0, smoothed[0].x)
        assertEquals(100, smoothed[1].x)
        assertEquals(200, smoothed[2].x)
        assertTrue(Reframe.meanVelocity(smoothed) <= 100.0)
        assertTrue(Reframe.meanVelocity(crops) > 100.0)
    }

    @Test
    fun `smooth path with cuts resets at cut`() {
        val crops =
            listOf(
                CropRect(0, 0, 600, 1080),
                CropRect(0, 0, 600, 1080),
                CropRect(1200, 0, 600, 1080),
                CropRect(1200, 0, 600, 1080),
            )
        val smoothed =
            Reframe.smoothPathWithCuts(
                crops,
                cutFrames = setOf(2),
                alpha = 0.1,
                maxVelocityPxPerFrame = 10.0,
            )
        // First frame after cut jumps straight to the new subject.
        assertEquals(1200, smoothed[2].x)
    }

    @Test
    fun `reframe sequence follows moving subject`() {
        val frames =
            (0 until 30).map { i ->
                val cx = 0.2 + 0.6 * i / 29.0
                SaliencyMap.gaussian(64, 36, cx = cx, cy = 0.5)
            }
        val path = Reframe.reframeSequence(frames, 1920, 1080)
        assertEquals(30, path.size)
        assertTrue(path.all { it.inside(1920, 1080) })
        assertTrue(path.last().x > path.first().x)
        // Path is smoother than raw jumps would allow checking velocity.
        assertTrue(Reframe.meanVelocity(path) < 60.0)
    }

    @Test
    fun `output scale`() {
        val crop = CropRect(0, 0, 540, 960)
        assertEquals(2.0, Reframe.outputScale(crop, 1080, 1920), 1e-9)
    }

    private fun abs(v: Int): Int = kotlin.math.abs(v)
}
