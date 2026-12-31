package com.rotalex.videostudio.core.engine.color

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ColorSpaceTest {
    private fun assertVecEquals(
        expected: Vec3,
        actual: Vec3,
        eps: Double = 1e-6,
    ) {
        assertEquals(expected.x, actual.x, eps, "x")
        assertEquals(expected.y, actual.y, eps, "y")
        assertEquals(expected.z, actual.z, eps, "z")
    }

    @Test
    fun `vec3 arithmetic`() {
        val a = Vec3(1.0, 2.0, 3.0)
        val b = Vec3(4.0, 5.0, 6.0)
        assertVecEquals(Vec3(5.0, 7.0, 9.0), a + b)
        assertVecEquals(Vec3(-3.0, -3.0, -3.0), a - b)
        assertVecEquals(Vec3(2.0, 4.0, 6.0), a * 2.0)
        assertEquals(32.0, a.dot(b), 1e-9)
        assertTrue(Vec3(0.5, 0.5, 0.5).inRange())
        assertFalse(Vec3(1.2, 0.5, 0.5).inRange())
        assertVecEquals(
            Vec3(1.0, 0.5, 0.0),
            Vec3(1.2, 0.5, -0.3).clamped(),
        )
    }

    @Test
    fun `mat3 inverse and product`() {
        val m =
            Mat3(
                2.0,
                0.5,
                0.0,
                0.0,
                3.0,
                0.25,
                0.1,
                0.0,
                1.5,
            )
        val product = m.times(m.inverse())
        val v = Vec3(0.3, 0.7, 0.1)
        assertVecEquals(v, product.apply(v), 1e-9)
        assertVecEquals(v, m.inverse().apply(m.apply(v)), 1e-9)
        assertEquals(1.0, Mat3.IDENTITY.determinant(), 1e-12)
    }

    @Test
    fun `srgb white maps to D65 xyz`() {
        val xyz = RgbColorSpace.SRGB.toXyz(Vec3.ONE)
        val d65 = WhitePoint.D65.toXyz()
        assertVecEquals(d65, xyz, 1e-4)
        assertEquals(1.0, xyz.y, 1e-9)
    }

    @Test
    fun `srgb rgb to xyz known values`() {
        // Pure red linear sRGB -> XYZ approx (0.4124, 0.2126, 0.0193)
        val xyz = RgbColorSpace.SRGB.toXyz(Vec3(1.0, 0.0, 0.0))
        assertEquals(0.4124, xyz.x, 1e-3)
        assertEquals(0.2126, xyz.y, 1e-3)
        assertEquals(0.0193, xyz.z, 1e-3)
    }

    @Test
    fun `luma coefficients per space`() {
        val rec709 = RgbColorSpace.REC709.lumaCoefficients()
        assertEquals(0.2126, rec709.x, 1e-3)
        assertEquals(0.7152, rec709.y, 1e-3)
        assertEquals(0.0722, rec709.z, 1e-3)
        val rec2020 = RgbColorSpace.REC2020.lumaCoefficients()
        assertEquals(0.2627, rec2020.x, 1e-3)
        assertEquals(0.6780, rec2020.y, 1e-3)
        assertEquals(0.0593, rec2020.z, 1e-3)
        // Coefficients sum to 1 (white luminance).
        assertEquals(1.0, rec2020.x + rec2020.y + rec2020.z, 1e-9)
    }

    @Test
    fun `xyz round trip in every space`() {
        val rgb = Vec3(0.25, 0.5, 0.75)
        for (space in RgbColorSpace.all()) {
            val back = space.fromXyz(space.toXyz(rgb))
            assertVecEquals(rgb, back, 1e-9)
        }
    }

    @Test
    fun `convert srgb to rec2020 keeps white and gray`() {
        val white =
            RgbColorSpace.SRGB.convertTo(
                Vec3.ONE,
                RgbColorSpace.REC2020,
            )
        assertVecEquals(Vec3.ONE, white, 1e-6)
        val gray =
            RgbColorSpace.SRGB.convertTo(
                Vec3(0.5, 0.5, 0.5),
                RgbColorSpace.REC2020,
            )
        assertVecEquals(Vec3(0.5, 0.5, 0.5), gray, 1e-6)
        // Saturated sRGB red is inside Rec.2020 gamut.
        val red =
            RgbColorSpace.SRGB.convertTo(
                Vec3(1.0, 0.0, 0.0),
                RgbColorSpace.REC2020,
            )
        assertTrue(RgbColorSpace.REC2020.inGamut(red))
        // And back.
        val back =
            RgbColorSpace.REC2020.convertTo(
                red,
                RgbColorSpace.SRGB,
            )
        assertVecEquals(Vec3(1.0, 0.0, 0.0), back, 1e-9)
    }

    @Test
    fun `rec2020 green is outside srgb gamut`() {
        val green =
            RgbColorSpace.REC2020.convertTo(
                Vec3(0.0, 1.0, 0.0),
                RgbColorSpace.SRGB,
            )
        assertFalse(RgbColorSpace.SRGB.inGamut(green))
    }

    @Test
    fun `gamut areas ordered by size`() {
        val srgb = RgbColorSpace.SRGB.gamutAreaXy()
        val p3 = RgbColorSpace.DISPLAY_P3.gamutAreaXy()
        val rec2020 = RgbColorSpace.REC2020.gamutAreaXy()
        assertTrue(srgb < p3)
        assertTrue(p3 < rec2020)
    }

    @Test
    fun `chromatic adaptation maps white to white`() {
        val d65Xyz = WhitePoint.D65.toXyz()
        val adapted =
            ChromaticAdaptation.bradford(
                d65Xyz,
                WhitePoint.D65,
                WhitePoint.D50,
            )
        assertVecEquals(WhitePoint.D50.toXyz(), adapted, 1e-6)
        val vonKries =
            ChromaticAdaptation.vonKries(
                d65Xyz,
                WhitePoint.D65,
                WhitePoint.D50,
            )
        assertVecEquals(WhitePoint.D50.toXyz(), vonKries, 1e-6)
        // Same white is identity.
        assertVecEquals(
            d65Xyz,
            ChromaticAdaptation.bradford(
                d65Xyz,
                WhitePoint.D65,
                WhitePoint.D65,
            ),
            1e-12,
        )
    }

    @Test
    fun `space lookup by name`() {
        assertNotNull(RgbColorSpace.byName("rec.2020"))
        assertNotNull(RgbColorSpace.byName("sRGB"))
        assertNull(RgbColorSpace.byName("nope"))
        assertTrue(RgbColorSpace.all().size >= 8)
    }

    @Test
    fun `ycbcr round trip`() {
        val rgb = Vec3(0.8, 0.3, 0.1)
        for (space in listOf(RgbColorSpace.REC709, RgbColorSpace.REC2020)) {
            val ycbcr = YCbCr.fromRgb(rgb, space)
            assertVecEquals(rgb, YCbCr.toRgb(ycbcr, space), 1e-9)
        }
        // Gray has zero chroma.
        val gray = YCbCr.fromRgb(Vec3(0.5, 0.5, 0.5), RgbColorSpace.REC709)
        assertEquals(0.5, gray.x, 1e-9)
        assertEquals(0.0, gray.y, 1e-9)
        assertEquals(0.0, gray.z, 1e-9)
    }

    @Test
    fun `ycbcr quantization limited range`() {
        val black =
            YCbCr.quantize(
                Vec3(0.0, 0.0, 0.0),
                8,
                YCbCr.Range.LIMITED,
            )
        assertEquals(listOf(16, 128, 128), black.toList())
        val white =
            YCbCr.quantize(
                Vec3(1.0, 0.0, 0.0),
                8,
                YCbCr.Range.LIMITED,
            )
        assertEquals(listOf(235, 128, 128), white.toList())
        val white10 =
            YCbCr.quantize(
                Vec3(1.0, 0.0, 0.0),
                10,
                YCbCr.Range.LIMITED,
            )
        assertEquals(listOf(940, 512, 512), white10.toList())
        // Round trip within one code value.
        val original = Vec3(0.4, 0.1, -0.2)
        val codes = YCbCr.quantize(original, 10, YCbCr.Range.LIMITED)
        val back = YCbCr.dequantize(codes, 10, YCbCr.Range.LIMITED)
        assertVecEquals(original, back, 0.002)
    }

    @Test
    fun `hsv hsl round trips`() {
        val rgb = Vec3(0.8, 0.3, 0.1)
        assertVecEquals(rgb, HsvHsl.hsvToRgb(HsvHsl.rgbToHsv(rgb)), 1e-9)
        assertVecEquals(rgb, HsvHsl.hslToRgb(HsvHsl.rgbToHsl(rgb)), 1e-9)
        val redHsv = HsvHsl.rgbToHsv(Vec3(1.0, 0.0, 0.0))
        assertEquals(0.0, redHsv.x, 1e-9)
        assertEquals(1.0, redHsv.y, 1e-9)
        assertEquals(1.0, redHsv.z, 1e-9)
        val greenHsv = HsvHsl.rgbToHsv(Vec3(0.0, 1.0, 0.0))
        assertEquals(120.0, greenHsv.x, 1e-9)
        val grayHsl = HsvHsl.rgbToHsl(Vec3(0.5, 0.5, 0.5))
        assertEquals(0.0, grayHsl.y, 1e-9)
        assertEquals(0.5, grayHsl.z, 1e-9)
    }

    @Test
    fun `signed pow handles negatives`() {
        assertEquals(-8.0, signedPow(-2.0, 3.0), 1e-9)
        assertEquals(0.25, signedPow(0.5, 2.0), 1e-9)
        assertTrue(abs(signedPow(-0.25, 0.5) + 0.5) < 1e-9)
    }
}
