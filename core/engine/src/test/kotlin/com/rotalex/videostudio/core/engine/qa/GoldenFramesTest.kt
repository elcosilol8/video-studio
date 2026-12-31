package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GoldenFramesTest {
    private fun gradient(
        w: Int = 64,
        h: Int = 64,
    ): ArgbFrame = ArgbFrame.of(w, h) { x, y -> ArgbFrame.packArgb(255, x * 255 / w, y * 255 / h, 128) }

    @Test
    fun identicalFramesMatchExactly() {
        val diff = GoldenCompare.compare(gradient(), gradient())
        assertEquals(QaVerdict.PASS, diff.verdict)
        assertTrue(diff.exactMatch)
        assertEquals(0.0, diff.meanAbsoluteError, 1e-9)
        assertTrue(diff.psnrDb.isInfinite())
        assertEquals(1.0, diff.ssim, 1e-9)
        assertNull(diff.mismatchBounds)
    }

    @Test
    fun singlePixelChangeIsLocalised() {
        val base = gradient()
        val changed =
            ArgbFrame.of(64, 64) { x, y ->
                if (x == 10 && y == 20) ArgbFrame.packArgb(255, 255, 255, 255) else base[x, y]
            }
        val diff = GoldenCompare.compare(base, changed)
        assertEquals(QaVerdict.FAIL, diff.verdict)
        assertEquals(1L, diff.exactMismatchPixels)
        assertEquals(PixelRect(10, 20, 1, 1), diff.mismatchBounds)
    }

    @Test
    fun channelToleranceAbsorbsJitter() {
        val base = ArgbFrame.solid(32, 32, ArgbFrame.packArgb(255, 100, 100, 100))
        val jittered = ArgbFrame.solid(32, 32, ArgbFrame.packArgb(255, 101, 99, 100))
        assertEquals(
            QaVerdict.FAIL,
            GoldenCompare.compare(base, jittered, GoldenTolerance.EXACT).verdict,
        )
        assertEquals(
            QaVerdict.PASS,
            GoldenCompare.compare(base, jittered, GoldenTolerance.RASTER_JITTER).verdict,
        )
    }

    @Test
    fun sizeMismatchIsAFindingNotACrash() {
        val diff = GoldenCompare.compare(gradient(64, 64), gradient(32, 64))
        assertEquals(QaVerdict.FAIL, diff.verdict)
        assertTrue(diff.reasons.single().contains("size mismatch"))
    }

    @Test
    fun ignoreRegionsExcludeVolatileArea() {
        val base = ArgbFrame.solid(64, 64, ArgbFrame.packArgb(255, 0, 0, 0))
        val changed =
            ArgbFrame.of(64, 64) { x, y ->
                if (x < 8 && y < 8) ArgbFrame.packArgb(255, 255, 255, 255) else base[x, y]
            }
        val tolerance = GoldenTolerance(ignoreRegions = listOf(PixelRect(0, 0, 8, 8)))
        assertEquals(QaVerdict.PASS, GoldenCompare.compare(base, changed, tolerance).verdict)
        assertEquals(QaVerdict.FAIL, GoldenCompare.compare(base, changed).verdict)
    }

    @Test
    fun ssimDropsWithStructuralChange() {
        val base = gradient()
        val inverted =
            ArgbFrame.of(64, 64) { x, y ->
                val p = base[x, y]
                ArgbFrame.packArgb(
                    255,
                    255 - ArgbFrame.redOf(p),
                    255 - ArgbFrame.greenOf(p),
                    255 - ArgbFrame.blueOf(p),
                )
            }
        val ssim = GoldenCompare.ssim(base, inverted)
        assertTrue(ssim < 0.5, "inverted SSIM should be low, was $ssim")
        assertEquals(1.0, GoldenCompare.ssim(base, base), 1e-9)
    }

    @Test
    fun tileMismatchLocalisesToQuadrant() {
        val base = ArgbFrame.solid(64, 64, ArgbFrame.packArgb(255, 10, 10, 10))
        val changed =
            ArgbFrame.of(64, 64) { x, y ->
                if (x >= 32 && y >= 32) ArgbFrame.packArgb(255, 200, 200, 200) else base[x, y]
            }
        val tiles = GoldenCompare.tileMismatch(base, changed, cols = 2, rows = 2)
        val hot = tiles.single { it.mismatchFraction > 0.9 }
        assertEquals(1, hot.col)
        assertEquals(1, hot.row)
        assertEquals(3, tiles.count { it.mismatchPixels == 0L })
    }

    @Test
    fun perceptualHashNearDuplicates() {
        val base = gradient()
        val noisy =
            ArgbFrame.of(64, 64) { x, y ->
                val p = base[x, y]
                ArgbFrame.packArgb(
                    255,
                    (ArgbFrame.redOf(p) + 2).coerceAtMost(255),
                    ArgbFrame.greenOf(p),
                    ArgbFrame.blueOf(p),
                )
            }
        val inverted =
            ArgbFrame.of(64, 64) { x, y ->
                val p = base[x, y]
                ArgbFrame.packArgb(255, 255 - ArgbFrame.redOf(p), 255 - ArgbFrame.greenOf(p), 128)
            }
        val nearDistance =
            PerceptualHash.hammingDistance(
                PerceptualHash.dHash(base),
                PerceptualHash.dHash(noisy),
            )
        val farDistance =
            PerceptualHash.hammingDistance(
                PerceptualHash.dHash(base),
                PerceptualHash.dHash(inverted),
            )
        assertTrue(nearDistance <= 4, "near duplicate distance $nearDistance")
        assertTrue(farDistance > nearDistance + 8, "far distance $farDistance")
        assertEquals(1.0, PerceptualHash.similarity(123L, 123L), 1e-9)
    }

    @Test
    fun nearDuplicateGroupsCluster() {
        val a = gradient()
        val a2 = gradient()
        val solid = ArgbFrame.of(64, 64) { x, y -> ArgbFrame.packArgb(255, 255 - x * 255 / 64, 255 - y * 255 / 64, 128) }
        val groups = PerceptualHash.nearDuplicateGroups(listOf(a, solid, a2), maxDistance = 2)
        assertTrue(groups.any { it == listOf(0, 2) }, "groups were $groups")
    }

    @Test
    fun histogramDistances() {
        val black = ArgbFrame.solid(16, 16, ArgbFrame.packArgb(255, 0, 0, 0))
        val white = ArgbFrame.solid(16, 16, ArgbFrame.packArgb(255, 255, 255, 255))
        val histBlack = HistogramQa.lumaHistogram(black)
        val histWhite = HistogramQa.lumaHistogram(white)
        assertEquals(1.0, HistogramQa.intersection(histBlack, histBlack), 1e-9)
        assertEquals(0.0, HistogramQa.intersection(histBlack, histWhite), 1e-9)
        assertTrue(HistogramQa.cumulativeDistance(histBlack, histWhite) > 0.9)
        val (blackFraction, whiteFraction) = HistogramQa.clippingFractions(black)
        assertEquals(1.0, blackFraction, 1e-9)
        assertEquals(0.0, whiteFraction, 1e-9)
    }

    @Test
    fun frameOperations() {
        val frame = gradient(64, 48)
        assertEquals(32, frame.downscaled(2).width)
        assertEquals(24, frame.downscaled(2).height)
        val crop = frame.cropped(PixelRect(8, 8, 16, 16))
        assertEquals(frame[8, 8], crop[0, 0])
        assertFalse(frame.isSolidColor())
        assertTrue(ArgbFrame.solid(4, 4, 0).isSolidColor())
        assertNotNull(frame.pixelsCopy())
    }

    @Test
    fun diffVisualizationAmplifies() {
        val base = ArgbFrame.solid(8, 8, ArgbFrame.packArgb(255, 100, 100, 100))
        val changed = ArgbFrame.solid(8, 8, ArgbFrame.packArgb(255, 110, 100, 100))
        val viz = GoldenCompare.diffVisualization(base, changed, gain = 4)
        assertEquals(40, ArgbFrame.redOf(viz[0, 0]))
        assertEquals(0, ArgbFrame.greenOf(viz[0, 0]))
    }

    @Test
    fun checkResultCarriesMeasurements() {
        val diff = GoldenCompare.compare(gradient(), gradient())
        val result = diff.toCheckResult("g1", "golden 1")
        assertEquals(QaVerdict.PASS, result.verdict)
        assertTrue(result.measurements.any { it.name == "ssim" })
    }
}
