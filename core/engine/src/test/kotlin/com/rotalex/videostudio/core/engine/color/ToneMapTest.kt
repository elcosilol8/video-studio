package com.rotalex.videostudio.core.engine.color

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToneMapTest {
    @Test
    fun `reinhard curve properties`() {
        val mapper = ReinhardToneMap(white = 4.0)
        assertEquals(0.0, mapper.curve(0.0), 1e-12)
        assertEquals(1.0, mapper.curve(4.0), 1e-9) // white maps to 1
        assertTrue(mapper.curve(0.18) in 0.1..0.2)
        assertTrue(mapper.curve(100.0) > 1.0) // extended Reinhard overshoots
        assertTrue(ToneMappers.isMonotonic(mapper))
    }

    @Test
    fun `aces curve properties`() {
        assertEquals(0.0, AcesToneMap.curve(0.0), 1e-12)
        assertEquals(0.8, AcesToneMap.curve(1.0), 0.01)
        assertTrue(AcesToneMap.curve(16.0) <= 1.0)
        assertTrue(AcesToneMap.curve(16.0) > 0.95)
        assertTrue(ToneMappers.isMonotonic(AcesToneMap))
        val mapped = AcesToneMap.map(Vec3(0.5, 1.0, 4.0))
        assertTrue(mapped.inRange())
    }

    @Test
    fun `hable curve properties`() {
        val mapper = HableToneMap()
        assertEquals(0.0, mapper.curve(0.0), 1e-12)
        assertEquals(1.0, mapper.curve(11.2 / 2.0), 0.05)
        assertTrue(ToneMappers.isMonotonic(mapper))
    }

    @Test
    fun `bt2390 maps source peak to target peak`() {
        val mapper =
            Bt2390ToneMap(
                sourcePeakNits = 1000.0,
                targetPeakNits = 100.0,
            )
        // Linear 1000/10000 = 0.1 (PQ-normalized domain) -> output 1.0
        // in target-peak units.
        assertEquals(1.0, mapper.mapLuminance(0.1), 0.02)
        assertEquals(0.0, mapper.mapLuminance(0.0), 1e-9)
        assertTrue(ToneMappers.isMonotonic(mapper, maxInput = 0.4))
        // Mid gray stays reasonable.
        val mid = mapper.mapLuminance(0.01) // 100 nits in
        assertTrue(mid in 0.3..1.0, "mid=$mid")
    }

    @Test
    fun `bt2390 pq curve endpoints`() {
        val mapper = Bt2390ToneMap(1000.0, 100.0)
        val pqIn = PqTransfer.encodeNits(1000.0)
        val pqOut = mapper.curvePq(pqIn)
        assertEquals(PqTransfer.encodeNits(100.0), pqOut, 1e-6)
        assertEquals(0.0, mapper.curvePq(0.0), 1e-9)
    }

    @Test
    fun `exponential and agx curves`() {
        val exp = ExponentialToneMap(1.0)
        assertEquals(0.0, exp.curve(0.0), 1e-12)
        assertEquals(1.0 - Math.exp(-1.0), exp.curve(1.0), 1e-12)
        assertTrue(ToneMappers.isMonotonic(exp))
        assertEquals(0.0, AgxToneMap.curve(0.0), 1e-12)
        assertTrue(AgxToneMap.curve(0.18) in 0.3..0.7)
        assertTrue(AgxToneMap.curve(16.0) <= 1.0)
        assertTrue(ToneMappers.isMonotonic(AgxToneMap))
    }

    @Test
    fun `no tone map passes through`() {
        val color = Vec3(0.2, 0.5, 2.0)
        assertEquals(color, NoToneMap.map(color))
    }

    @Test
    fun `soft clip compresses smoothly`() {
        assertEquals(0.5, GamutMapping.softClipChannel(0.5), 1e-12)
        assertEquals(0.8, GamutMapping.softClipChannel(0.8), 1e-12)
        val above = GamutMapping.softClipChannel(2.0)
        assertTrue(above in 0.8..1.0)
        assertTrue(GamutMapping.softClipChannel(100.0) < 1.0)
        assertTrue(GamutMapping.softClipChannel(-1.0) > -0.2)
        assertTrue(GamutMapping.softClipChannel(-1.0) < 0.0)
        val clipped = GamutMapping.softClip(Vec3(2.0, 0.5, -1.0))
        assertTrue(clipped.inRange(-0.2, 1.0))
    }

    @Test
    fun `desaturate to gamut preserves luma`() {
        val outOfGamut = Vec3(1.4, 0.2, -0.1)
        val mapped = GamutMapping.desaturateToGamut(outOfGamut)
        assertTrue(mapped.inRange())
        val yBefore = YCbCr.luma(outOfGamut, RgbColorSpace.REC709)
        val yAfter = YCbCr.luma(mapped, RgbColorSpace.REC709)
        assertEquals(yBefore.coerceIn(0.0, 1.0), yAfter, 0.02)
        // In-gamut colors untouched.
        val inside = Vec3(0.2, 0.5, 0.8)
        assertEquals(inside, GamutMapping.desaturateToGamut(inside))
    }

    @Test
    fun `convert with gamut mapping lands in gamut`() {
        val rec2020Green = Vec3(0.0, 1.0, 0.0)
        val mapped =
            GamutMapping.convertWithGamutMapping(
                rec2020Green,
                RgbColorSpace.REC2020,
                RgbColorSpace.SRGB,
            )
        assertTrue(mapped.inRange())
        // Still green-dominant.
        assertTrue(mapped.y > mapped.x && mapped.y > mapped.z)
    }

    @Test
    fun `out of gamut fraction`() {
        val samples =
            listOf(
                Vec3(0.5, 0.5, 0.5),
                Vec3(2.0, 0.0, 0.0),
                Vec3(0.0, 0.0, 0.0),
                Vec3(-0.1, 0.5, 0.5),
            )
        assertEquals(0.5, GamutMapping.outOfGamutFraction(samples), 1e-9)
        assertEquals(0.0, GamutMapping.outOfGamutFraction(emptyList()), 1e-9)
    }

    @Test
    fun `hdr metadata measurements`() {
        val samples =
            listOf(
                Vec3(0.1, 0.1, 0.1), // 1000 nits gray
                Vec3(0.01, 0.01, 0.01), // 100 nits
                Vec3(0.0, 0.0, 0.0),
            )
        assertEquals(1000.0, HdrMetadata.maxCll(samples), 1e-6)
        assertEquals(
            (1000.0 + 100.0) / 3.0,
            HdrMetadata.maxFall(samples),
            1e-6,
        )
        assertEquals(1000.0, HdrMetadata.percentileNits(samples, 100.0), 1e-6)
        assertEquals(1000.0, HdrMetadata.suggestedSourcePeak(samples), 1e-9)
    }

    @Test
    fun `tone mapper registry and bake`() {
        assertNotNull(ToneMappers.byName("aces"))
        assertNotNull(ToneMappers.byName("bt.2390"))
        assertNotNull(ToneMappers.byName("reinhard"))
        assertNull(ToneMappers.byName("nope"))
        val lut = ToneMappers.bakeToLut(AcesToneMap, size = 17, inputMax = 4.0)
        assertEquals(17, lut.size)
        val mapped = lut.apply(Vec3(1.0, 1.0, 1.0))
        assertEquals(AcesToneMap.curve(1.0), mapped.y, 0.02)
        assertFalse(lut.isIdentity())
    }

    @Test
    fun `input for output inverts curve`() {
        val input = ToneMappers.inputForOutput(AcesToneMap, 0.8)
        assertEquals(0.8, AcesToneMap.curve(input), 1e-6)
        assertTrue(input in 0.5..2.0)
    }

    @Test
    fun `exposed wrapper applies stops first`() {
        val exposed = ToneMappers.exposed(AcesToneMap, 1.0)
        assertEquals(
            AcesToneMap.curve(1.0),
            exposed.mapLuminance(0.5),
            1e-9,
        )
    }

    @Test
    fun `curve distance`() {
        assertEquals(
            0.0,
            ToneMappers.curveDistance(AcesToneMap, AcesToneMap),
            1e-12,
        )
        assertTrue(
            ToneMappers.curveDistance(AcesToneMap, ReinhardToneMap()) > 0.01,
        )
    }
}
