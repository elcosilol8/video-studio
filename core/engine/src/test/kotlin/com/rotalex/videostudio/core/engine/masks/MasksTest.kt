package com.rotalex.videostudio.core.engine.masks

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class MasksTest {
    @Test
    fun `half float exact values round trip`() {
        val exact = listOf(0f, 1f, -1f, 0.5f, 2f, 65504f, 0.25f, -0.125f, 100f)
        for (value in exact) {
            assertEquals(value, HalfFloat.fromBits(HalfFloat.toBits(value)), "round trip $value")
            assertTrue(HalfFloat.isExact(value), "$value should be exact")
        }
        assertEquals(HalfFloat.ONE_BITS, HalfFloat.toBits(1f))
        assertEquals(HalfFloat.ZERO_BITS, HalfFloat.toBits(0f))
    }

    @Test
    fun `half float special values`() {
        assertTrue(HalfFloat.isInfinite(HalfFloat.toBits(Float.POSITIVE_INFINITY)))
        assertTrue(HalfFloat.isNaN(HalfFloat.toBits(Float.NaN)))
        assertTrue(HalfFloat.isInfinite(HalfFloat.toBits(1e9f)))
        assertEquals(0f, HalfFloat.fromBits(HalfFloat.toBits(1e-12f)))
        assertEquals(Float.POSITIVE_INFINITY, HalfFloat.fromBits(HalfFloat.INFINITY_BITS))
        assertTrue(HalfFloat.fromBits(HalfFloat.NAN_BITS).isNaN())
        // Subnormal: smallest positive half.
        assertEquals(HalfFloat.MIN_SUBNORMAL, HalfFloat.fromBits(0x0001))
        assertEquals(0x0001, HalfFloat.toBits(HalfFloat.MIN_SUBNORMAL))
    }

    @Test
    fun `half float rounding is nearest even`() {
        // 1 + 2^-11 is exactly between 1 and 1+2^-10; ties to even -> 1.
        val halfway = 1f + 0.00048828125f
        assertEquals(1f, HalfFloat.fromBits(HalfFloat.toBits(halfway)))
        val aboveHalfway = 1f + 0.0006f
        assertTrue(HalfFloat.fromBits(HalfFloat.toBits(aboveHalfway)) > 1f)
        assertTrue(HalfFloat.quantizationError(0.1f) > 0f)
        assertTrue(HalfFloat.quantizationError(0.1f) < 0.001f)
    }

    @Test
    fun `half float arithmetic and packing`() {
        val one = HalfFloat.toBits(1f)
        val two = HalfFloat.toBits(2f)
        assertEquals(3f, HalfFloat.fromBits(HalfFloat.add(one, two)))
        assertEquals(2f, HalfFloat.fromBits(HalfFloat.multiply(one, two)))
        assertEquals(0.5f, HalfFloat.fromBits(HalfFloat.divide(one, two)))
        assertEquals(-1f, HalfFloat.fromBits(HalfFloat.negate(one)))
        assertEquals(1.5f, HalfFloat.fromBits(HalfFloat.lerp(one, two, 0.5f)))
        val packed = HalfFloat.pack2(one, two)
        assertEquals(one, HalfFloat.unpackLow(packed))
        assertEquals(two, HalfFloat.unpackHigh(packed))
        assertEquals(HalfFloat.ONE_BITS, HalfFloat.saturate(HalfFloat.toBits(4f)))
        assertEquals(HalfFloat.ZERO_BITS, HalfFloat.saturate(HalfFloat.toBits(-2f)))
        assertTrue(HalfFloat.fromBits(HalfFloat.nextUp(one)) > 1f)
        assertTrue(HalfFloat.fromBits(HalfFloat.nextDown(one)) < 1f)
    }

    @Test
    fun `half matte storage`() {
        val matte = HalfMatte.fromFloats(2, 2, floatArrayOf(0f, 0.5f, 1f, 2.5f))
        assertEquals(0.5f, matte.get(1, 0))
        assertTrue(matte.hasHdrValues())
        matte.set(0, 0, 0.25f)
        assertEquals(0.25f, matte.get(0, 0))
        assertEquals(200L, HalfFloat.storageBytes(100)["f16"])
    }

    @Test
    fun `blend channel known values`() {
        assertEquals(0.25f, BlendModes.blendChannel(BlendMode.MULTIPLY, 0.5f, 0.5f))
        assertEquals(0.75f, BlendModes.blendChannel(BlendMode.SCREEN, 0.5f, 0.5f))
        assertEquals(0.5f, BlendModes.blendChannel(BlendMode.OVERLAY, 0.5f, 0.5f), 0.001f)
        assertEquals(0f, BlendModes.blendChannel(BlendMode.DIFFERENCE, 0.4f, 0.4f))
        assertEquals(1f, BlendModes.blendChannel(BlendMode.LINEAR_DODGE, 0.7f, 0.7f))
        assertEquals(0f, BlendModes.blendChannel(BlendMode.LINEAR_BURN, 0.3f, 0.3f))
        assertEquals(0.3f, BlendModes.blendChannel(BlendMode.DARKEN, 0.3f, 0.8f))
        assertEquals(0.8f, BlendModes.blendChannel(BlendMode.LIGHTEN, 0.3f, 0.8f))
        // Identity sources are no-ops.
        for (mode in BlendMode.entries) {
            val identity = BlendModes.identitySource(mode) ?: continue
            for (backdrop in listOf(0.1f, 0.45f, 0.9f)) {
                assertEquals(
                    backdrop,
                    BlendModes.blendChannel(mode, backdrop, identity),
                    0.002f,
                    "$mode identity $identity should preserve $backdrop",
                )
            }
        }
    }

    @Test
    fun `blend commutativity claims hold`() {
        for (mode in BlendMode.entries) {
            if (!BlendModes.isCommutative(mode)) continue
            val ab = BlendModes.blendChannel(mode, 0.3f, 0.75f)
            val ba = BlendModes.blendChannel(mode, 0.75f, 0.3f)
            assertEquals(ab, ba, 0.0001f, "$mode should commute")
        }
    }

    @Test
    fun `composite respects opacity coverage and alpha`() {
        val backdrop = Rgba(0f, 0f, 0f, 1f)
        val source = Rgba(1f, 1f, 1f, 1f)
        assertEquals(backdrop, BlendModes.composite(backdrop, source, opacity = 0f))
        assertEquals(backdrop, BlendModes.composite(backdrop, source, coverage = 0f))
        val half = BlendModes.composite(backdrop, source, opacity = 0.5f)
        assertEquals(0.5f, half.r, 0.001f)
        assertEquals(1f, half.a)
        val overTransparent = BlendModes.sourceOver(Rgba.TRANSPARENT, source)
        assertEquals(source, overTransparent)
        val hsl = BlendModes.blendHsl(HslBlendMode.LUMINOSITY, Rgba(1f, 0f, 0f), Rgba(0.5f, 0.5f, 0.5f))
        assertEquals(0.5f, BlendModes.luminosity(hsl), 0.01f)
    }

    @Test
    fun `mask shapes signed distance`() {
        val circle = CircleMask(Point2(50.0, 50.0), 20.0)
        assertEquals(-20.0, circle.signedDistance(Point2(50.0, 50.0)), 0.001)
        assertEquals(0.0, circle.signedDistance(Point2(70.0, 50.0)), 0.001)
        assertEquals(30.0, circle.signedDistance(Point2(100.0, 50.0)), 0.001)

        val rect = RoundedRectMask(Rect2(0.0, 0.0, 100.0, 60.0), cornerRadius = 10.0)
        assertTrue(rect.signedDistance(Point2(50.0, 30.0)) < 0)
        assertTrue(rect.signedDistance(Point2(150.0, 30.0)) > 0)
        assertTrue(rect.signedDistance(Point2(1.0, 1.0)) > 0) // rounded corner cut

        val ellipse = EllipseMask(Point2(0.0, 0.0), 40.0, 20.0)
        assertEquals(0.0, ellipse.signedDistance(Point2(40.0, 0.0)), 0.5)
        assertTrue(ellipse.signedDistance(Point2(0.0, 0.0)) < 0)
    }

    @Test
    fun `polygon mask area centroid and distance`() {
        val square =
            PolygonMask(
                listOf(Point2(0.0, 0.0), Point2(10.0, 0.0), Point2(10.0, 10.0), Point2(0.0, 10.0)),
            )
        assertEquals(100.0, square.area(), 0.001)
        assertEquals(Point2(5.0, 5.0), square.centroid())
        assertEquals(-5.0, square.signedDistance(Point2(5.0, 5.0)), 0.001)
        assertEquals(5.0, square.signedDistance(Point2(15.0, 5.0)), 0.001)
        assertEquals(1.0, square.coverage(Point2(5.0, 5.0)))
        assertEquals(0.0, square.coverage(Point2(20.0, 5.0)))
    }

    @Test
    fun `mask stack combine modes`() {
        val left = MaskLayer(CircleMask(Point2(30.0, 50.0), 25.0))
        val rightAdd = MaskLayer(CircleMask(Point2(70.0, 50.0), 25.0), MaskCombine.ADD)
        val rightSubtract = rightAdd.copy(combine = MaskCombine.SUBTRACT)
        val rightIntersect = rightAdd.copy(combine = MaskCombine.INTERSECT)
        val centre = Point2(50.0, 50.0)
        assertEquals(1.0, MaskStack.coverage(listOf(left, rightAdd), centre))
        assertEquals(0.0, MaskStack.coverage(listOf(left, rightSubtract), centre))
        assertEquals(1.0, MaskStack.coverage(listOf(left, rightIntersect), centre))
        assertEquals(0.0, MaskStack.coverage(listOf(left, rightIntersect), Point2(10.0, 50.0)))
        assertEquals(0.0, MaskStack.coverage(emptyList(), centre))

        val raster = MaskStack.rasterize(listOf(left), 100, 100)
        assertEquals(10_000, raster.size)
        assertTrue(raster.max() == 1f)
        assertTrue(raster.min() == 0f)
    }

    @Test
    fun `mask layer feather expansion inversion opacity`() {
        val shape = CircleMask(Point2(50.0, 50.0), 20.0)
        val feathered = MaskLayer(shape, featherPx = 10.0)
        val edge = feathered.coverage(Point2(70.0, 50.0))
        assertEquals(0.5, edge, 0.01)
        assertEquals(1.0, feathered.coverage(Point2(50.0, 50.0)))
        assertEquals(0.0, feathered.coverage(Point2(90.0, 50.0)))
        val expanded = MaskLayer(shape, expansionPx = 10.0)
        assertEquals(1.0, expanded.coverage(Point2(75.0, 50.0)))
        val inverted = MaskLayer(shape, inverted = true)
        assertEquals(0.0, inverted.coverage(Point2(50.0, 50.0)))
        assertEquals(1.0, inverted.coverage(Point2(90.0, 50.0)))
        val halfOpacity = MaskLayer(shape, opacity = 0.5)
        assertEquals(0.5, halfOpacity.coverage(Point2(50.0, 50.0)))
    }

    @Test
    fun `feather profiles and blur preserve uniform matte`() {
        assertEquals(1.0, Feather.coverageFromDistance(-10.0, 0.0))
        assertEquals(0.0, Feather.coverageFromDistance(10.0, 0.0))
        for (profile in FeatherProfile.entries) {
            val centre = Feather.coverageFromDistance(0.0, 20.0, profile)
            assertTrue(abs(centre - 0.5) < 0.05, "$profile centre $centre")
            assertTrue(Feather.coverageFromDistance(-20.0, 20.0, profile) > 0.95)
            assertTrue(Feather.coverageFromDistance(20.0, 20.0, profile) < 0.05)
        }
        val uniform = FloatArray(100) { 0.7f }
        val blurred = Feather.boxBlur(uniform, 10, 10, radius = 3)
        assertTrue(blurred.all { abs(it - 0.7f) < 0.001f })
        val kernel = Feather.gaussianKernel(4)
        assertEquals(1.0, kernel.sum(), 1e-9)
        assertEquals(9, kernel.size)
    }

    @Test
    fun `blur softens a hard edge`() {
        val matte = FloatArray(100 * 10) { index -> if (index % 100 < 50) 1f else 0f }
        val blurred = Feather.gaussianBlur(matte, 100, 10, radius = 4)
        val edgeValue = blurred[5 * 100 + 50]
        assertTrue(edgeValue in 0.2f..0.8f, "edge value $edgeValue")
        assertTrue(blurred[5 * 100 + 10] > 0.99f)
        assertTrue(blurred[5 * 100 + 90] < 0.01f)
    }

    @Test
    fun `matte algebra operations`() {
        val a = floatArrayOf(1f, 0.5f, 0f)
        val b = floatArrayOf(0.5f, 0.5f, 1f)
        assertTrue(MatteAlgebra.union(a, b).contentEquals(floatArrayOf(1f, 0.5f, 1f)))
        assertTrue(MatteAlgebra.intersect(a, b).contentEquals(floatArrayOf(0.5f, 0.5f, 0f)))
        assertTrue(MatteAlgebra.multiply(a, b).contentEquals(floatArrayOf(0.5f, 0.25f, 0f)))
        assertTrue(MatteAlgebra.subtract(a, b).contentEquals(floatArrayOf(0.5f, 0.25f, 0f)))
        assertEquals(0.75f, MatteAlgebra.screen(a, b)[1])
        assertEquals(0.5f, MatteAlgebra.xor(a, b)[1])
        assertEquals(2.0 / 3.0, MatteAlgebra.passRatio(a, 0.5f), 0.001)
        val levelled = MatteAlgebra.levels(floatArrayOf(0.1f, 0.5f, 0.9f), 0.1f, 0.9f)
        assertEquals(0f, levelled[0])
        assertEquals(0.5f, levelled[1], 0.001f)
        assertEquals(1f, levelled[2])
    }

    @Test
    fun `track matte extraction and application`() {
        val pixels = arrayOf(Rgba(1f, 1f, 1f, 1f), Rgba(0f, 0f, 0f, 1f), Rgba(1f, 0f, 0f, 0.5f))
        val luma = MatteAlgebra.trackMatte(pixels, TrackMatteMode.LUMA)!!
        assertEquals(1f, luma[0], 0.001f)
        assertEquals(0f, luma[1], 0.001f)
        assertNull(MatteAlgebra.trackMatte(pixels, TrackMatteMode.NONE))
        val inverted = MatteAlgebra.trackMatte(pixels, TrackMatteMode.ALPHA_INVERTED)!!
        assertEquals(0f, inverted[0])
        assertEquals(0.5f, inverted[2])
        val applied = MatteAlgebra.applyToPixels(pixels, floatArrayOf(1f, 0.5f, 0f))
        assertEquals(1f, applied[0].a)
        assertEquals(0.5f, applied[1].a)
        assertEquals(0f, applied[2].a)
    }

    @Test
    fun `matte morph grows and shrinks`() {
        val matte = FloatArray(100) { if (it == 55) 1f else 0f }
        val grown = MatteAlgebra.morph(matte, 10, 10, radius = 1)
        assertEquals(9, grown.count { it == 1f })
        val shrunk = MatteAlgebra.morph(grown, 10, 10, radius = -1)
        assertEquals(1, shrunk.count { it == 1f })
        assertEquals(1f, shrunk[55])
    }

    @Test
    fun `temporal matte smoothing reduces chatter`() {
        val frames =
            listOf(
                floatArrayOf(0f),
                floatArrayOf(1f),
                floatArrayOf(0f),
                floatArrayOf(1f),
            )
        val smoothed = MatteAlgebra.temporalSmooth(frames, alpha = 0.5f)
        assertEquals(4, smoothed.size)
        assertTrue(smoothed[1][0] < 1f)
        assertTrue(smoothed[2][0] > 0f)
    }

    @Test
    fun `adjustment layers transform and fuse`() {
        val pixels = arrayOf(Rgba(0.5f, 0.5f, 0.5f, 1f), Rgba(1f, 0f, 0f, 1f))
        val exposure = AdjustmentLayer("exp", listOf(ExposureAdjustment(1.0)))
        val brighter = exposure.applyToFrame(pixels)
        assertEquals(1f, brighter[0].r, 0.001f)
        val grey = AdjustmentLayer("grey", listOf(SaturationAdjustment(0f)))
        val desaturated = grey.applyToFrame(pixels)
        assertEquals(desaturated[1].r, desaturated[1].g, 0.001f)
        val masked = exposure.applyToFrame(pixels, floatArrayOf(1f, 0f))
        assertEquals(pixels[1], masked[1])
        val disabled = exposure.copy(enabled = false).applyToFrame(pixels)
        assertTrue(disabled.contentEquals(pixels))

        val fused = AdjustmentStack.fuse(listOf(exposure, grey))
        assertEquals(1, fused.size)
        assertEquals(2, fused.first().adjustments.size)
        val notFused = AdjustmentStack.fuse(listOf(exposure.copy(opacity = 0.5f), grey))
        assertEquals(2, notFused.size)
    }

    @Test
    fun `adjustment primitives`() {
        val color = Rgba(0.25f, 0.5f, 0.75f, 1f)
        assertEquals(Rgba(0.75f, 0.5f, 0.25f, 1f), InvertAdjustment.apply(color))
        val posterized = PosterizeAdjustment(2).apply(color)
        assertTrue(posterized.r == 0f && posterized.b == 1f)
        val curve = CurveAdjustment.sCurve()
        assertEquals(0f, curve.apply(Rgba.BLACK).r, 0.01f)
        assertEquals(1f, curve.apply(Rgba.WHITE).r, 0.01f)
        val hue = HueRotate(360.0).apply(color)
        assertEquals(color.r, hue.r, 0.01f)
        assertEquals(color.g, hue.g, 0.01f)
        val levels = LevelsAdjustment(0.25f, 0.75f).apply(color)
        assertEquals(0f, levels.r, 0.001f)
        assertEquals(1f, levels.b, 0.001f)
    }

    @Test
    fun `frame stats helpers`() {
        val pixels = arrayOf(Rgba.BLACK, Rgba.WHITE)
        assertEquals(0.5, AdjustmentStack.meanLuma(pixels), 0.01)
        val histogram = AdjustmentStack.lumaHistogram(pixels, bins = 2)
        assertEquals(0.5, histogram[0], 0.001)
        assertEquals(0.5, histogram[1], 0.001)
        val (clamped, clipped) = AdjustmentStack.clampWithReport(arrayOf(Rgba(2f, 0.5f, 0.5f)))
        assertEquals(1, clipped)
        assertEquals(1f, clamped[0].r)
        assertFalse(Feather.stats(floatArrayOf(1f, 0f)).mean == 0.0)
    }
}
