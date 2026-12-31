package com.rotalex.videostudio.core.engine.color

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeltaETest {
    @Test
    fun `lab of srgb white and black`() {
        val white = DeltaE.srgbToLab(Vec3.ONE)
        assertEquals(100.0, white.l, 0.01)
        assertEquals(0.0, white.a, 0.01)
        assertEquals(0.0, white.b, 0.01)
        val black = DeltaE.srgbToLab(Vec3.ZERO)
        assertEquals(0.0, black.l, 1e-9)
    }

    @Test
    fun `lab of srgb red known values`() {
        // sRGB red Lab D65 approx (53.24, 80.09, 67.20)
        val red = DeltaE.srgbToLab(Vec3(1.0, 0.0, 0.0))
        assertEquals(53.24, red.l, 0.05)
        assertEquals(80.09, red.a, 0.05)
        assertEquals(67.20, red.b, 0.05)
        assertTrue(red.chroma > 100.0)
        assertTrue(red.hueDeg in 35.0..45.0)
    }

    @Test
    fun `lab round trips`() {
        val lab = Lab(50.0, 20.0, -30.0)
        val xyz = DeltaE.labToXyz(lab)
        val back = DeltaE.xyzToLab(xyz)
        assertEquals(lab.l, back.l, 1e-9)
        assertEquals(lab.a, back.a, 1e-9)
        assertEquals(lab.b, back.b, 1e-9)
        val srgb = Vec3(0.8, 0.3, 0.1)
        val roundTrip = DeltaE.labToSrgb(DeltaE.srgbToLab(srgb))
        assertEquals(srgb.x, roundTrip.x, 1e-6)
        assertEquals(srgb.y, roundTrip.y, 1e-6)
        assertEquals(srgb.z, roundTrip.z, 1e-6)
        // LCh round trip.
        val lch = lab.toLch()
        val labBack = lch.toLab()
        assertEquals(lab.a, labBack.a, 1e-9)
        assertEquals(lab.b, labBack.b, 1e-9)
    }

    @Test
    fun `cie76 euclidean`() {
        assertEquals(
            0.0,
            DeltaE.cie76(Lab(50.0, 0.0, 0.0), Lab(50.0, 0.0, 0.0)),
            1e-12,
        )
        assertEquals(
            5.0,
            DeltaE.cie76(Lab(50.0, 0.0, 0.0), Lab(53.0, 4.0, 0.0)),
            1e-12,
        )
        // Black to white is 100.
        val bw =
            DeltaE.cie76(
                DeltaE.srgbToLab(Vec3.ZERO),
                DeltaE.srgbToLab(Vec3.ONE),
            )
        assertEquals(100.0, bw, 0.01)
    }

    @Test
    fun `cie94 smaller than cie76 for chromatic differences`() {
        val a = Lab(50.0, 60.0, 40.0)
        val b = Lab(50.0, 65.0, 42.0)
        assertTrue(DeltaE.cie94(a, b) < DeltaE.cie76(a, b))
        assertEquals(0.0, DeltaE.cie94(a, a), 1e-12)
    }

    @Test
    fun `ciede2000 reference pairs from Sharma Wu Dalal`() {
        // Published test pairs: (Lab1, Lab2, expected dE00).
        val pairs =
            listOf(
                Triple(
                    Lab(50.0000, 2.6772, -79.7751),
                    Lab(50.0000, 0.0000, -82.7485),
                    2.0425,
                ),
                Triple(
                    Lab(50.0000, 3.1571, -77.2803),
                    Lab(50.0000, 0.0000, -82.7485),
                    2.8615,
                ),
                Triple(
                    Lab(50.0000, 2.8361, -74.0200),
                    Lab(50.0000, 0.0000, -82.7485),
                    3.4412,
                ),
                Triple(
                    Lab(50.0000, -1.3802, -84.2814),
                    Lab(50.0000, 0.0000, -82.7485),
                    1.0000,
                ),
                Triple(
                    Lab(50.0000, -1.1848, -84.8006),
                    Lab(50.0000, 0.0000, -82.7485),
                    1.0000,
                ),
                Triple(
                    Lab(50.0000, 0.0000, 0.0000),
                    Lab(50.0000, -1.0000, 2.0000),
                    2.3669,
                ),
                Triple(
                    Lab(50.0000, 2.4900, -0.0010),
                    Lab(50.0000, -2.4900, 0.0009),
                    7.1792,
                ),
                Triple(
                    Lab(50.0000, 2.4900, -0.0010),
                    Lab(50.0000, -2.4900, 0.0010),
                    7.1792,
                ),
                Triple(
                    Lab(50.0000, 2.4900, -0.0010),
                    Lab(50.0000, -2.4900, 0.0011),
                    7.2195,
                ),
                Triple(
                    Lab(50.0000, 2.4900, -0.0010),
                    Lab(50.0000, -2.4900, 0.0012),
                    7.2195,
                ),
                Triple(
                    Lab(50.0000, -0.0010, 2.4900),
                    Lab(50.0000, 0.0009, -2.4900),
                    4.8045,
                ),
                Triple(
                    Lab(50.0000, -0.0010, 2.4900),
                    Lab(50.0000, 0.0010, -2.4900),
                    4.8045,
                ),
                Triple(
                    Lab(50.0000, -0.0010, 2.4900),
                    Lab(50.0000, 0.0011, -2.4900),
                    4.7461,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(50.0000, 0.0000, -2.5000),
                    4.3065,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(73.0000, 25.0000, -18.0000),
                    27.1492,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(61.0000, -5.0000, 29.0000),
                    22.8977,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(56.0000, -27.0000, -3.0000),
                    31.9030,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(58.0000, 24.0000, 15.0000),
                    19.4535,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(50.0000, 3.1736, 0.5854),
                    1.0000,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(50.0000, 3.2972, 0.0000),
                    1.0000,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(50.0000, 1.8634, 0.5757),
                    1.0000,
                ),
                Triple(
                    Lab(50.0000, 2.5000, 0.0000),
                    Lab(50.0000, 3.2592, 0.3350),
                    1.0000,
                ),
                Triple(
                    Lab(63.0109, -31.0961, -5.8663),
                    Lab(62.8187, -29.7946, -4.0864),
                    1.2630,
                ),
                Triple(
                    Lab(61.2901, 3.7196, -5.3901),
                    Lab(61.4292, 2.2480, -4.9620),
                    1.8731,
                ),
                Triple(
                    Lab(35.0831, -44.1164, 3.7933),
                    Lab(35.0232, -40.0716, 1.5901),
                    1.8645,
                ),
                Triple(
                    Lab(22.7233, 20.0904, -46.6940),
                    Lab(23.0331, 14.9730, -42.5619),
                    2.0373,
                ),
                Triple(
                    Lab(36.4612, 47.8580, 18.3852),
                    Lab(36.2715, 50.5065, 21.2231),
                    1.4146,
                ),
                Triple(
                    Lab(90.8027, -2.0831, 1.4410),
                    Lab(91.1528, -1.6435, 0.0447),
                    1.4441,
                ),
                Triple(
                    Lab(90.9257, -0.5406, -0.9208),
                    Lab(88.6381, -0.8985, -0.7239),
                    1.5381,
                ),
                Triple(
                    Lab(6.7747, -0.2908, -2.4247),
                    Lab(5.8714, -0.0985, -2.2286),
                    0.6377,
                ),
                Triple(
                    Lab(2.0776, 0.0795, -1.1350),
                    Lab(0.9033, -0.0636, -0.5514),
                    0.9082,
                ),
            )
        for ((index, triple) in pairs.withIndex()) {
            val (a, b, expected) = triple
            assertEquals(
                expected,
                DeltaE.ciede2000(a, b),
                0.0001,
                "pair ${index + 1}",
            )
            // Symmetric.
            assertEquals(
                DeltaE.ciede2000(a, b),
                DeltaE.ciede2000(b, a),
                1e-9,
                "pair ${index + 1} symmetry",
            )
        }
    }

    @Test
    fun `cmc delta e`() {
        val a = Lab(50.0, 20.0, 30.0)
        assertEquals(0.0, DeltaE.cmc(a, a), 1e-12)
        val b = Lab(52.0, 22.0, 28.0)
        assertTrue(DeltaE.cmc(a, b) > 0.0)
        // 2:1 weights lightness less than 1:1.
        assertTrue(
            DeltaE.cmc(a, Lab(55.0, 20.0, 30.0), l = 2.0) <
                DeltaE.cmc(a, Lab(55.0, 20.0, 30.0), l = 1.0),
        )
    }

    @Test
    fun `oklab known values and round trip`() {
        val white = DeltaE.linearSrgbToOkLab(Vec3.ONE)
        assertEquals(1.0, white.l, 1e-6)
        assertEquals(0.0, white.a, 1e-6)
        assertEquals(0.0, white.b, 1e-6)
        val red = DeltaE.linearSrgbToOkLab(Vec3(1.0, 0.0, 0.0))
        assertEquals(0.627955, red.l, 1e-4)
        assertEquals(0.224863, red.a, 1e-4)
        assertEquals(0.125846, red.b, 1e-4)
        val linear = Vec3(0.3, 0.5, 0.8)
        val back =
            DeltaE.okLabToLinearSrgb(
                DeltaE.linearSrgbToOkLab(linear),
            )
        assertEquals(linear.x, back.x, 1e-6)
        assertEquals(linear.y, back.y, 1e-6)
        assertEquals(linear.z, back.z, 1e-6)
        assertEquals(
            0.0,
            DeltaE.deltaEOk(white, white),
            1e-12,
        )
        assertTrue(
            DeltaE.deltaEOk(
                DeltaE.linearSrgbToOkLab(Vec3.ZERO),
                white,
            ) > 0.99,
        )
    }

    @Test
    fun `wcag contrast`() {
        assertEquals(
            21.0,
            DeltaE.contrastRatio(Vec3.ZERO, Vec3.ONE),
            0.01,
        )
        assertEquals(
            1.0,
            DeltaE.contrastRatio(Vec3.ONE, Vec3.ONE),
            1e-9,
        )
        assertTrue(DeltaE.meetsWcagAa(Vec3.ZERO, Vec3.ONE))
        assertTrue(DeltaE.meetsWcagAaa(Vec3.ZERO, Vec3.ONE))
        assertFalse(
            DeltaE.meetsWcagAa(Vec3(0.5, 0.5, 0.5), Vec3(0.6, 0.6, 0.6)),
        )
        assertEquals(
            1.0,
            DeltaE.relativeLuminance(Vec3.ONE),
            1e-9,
        )
        assertEquals(
            0.0,
            DeltaE.relativeLuminance(Vec3.ZERO),
            1e-12,
        )
    }

    @Test
    fun `interpretation and aggregates`() {
        assertEquals("imperceptible", DeltaE.interpretCiede2000(0.5))
        assertEquals("different colors", DeltaE.interpretCiede2000(9.0))
        val pairs =
            listOf(
                Lab(50.0, 0.0, 0.0) to Lab(50.0, 0.0, 0.0),
                Lab(50.0, 2.5, 0.0) to Lab(50.0, 0.0, -2.5),
            )
        assertEquals(4.3065, DeltaE.maxCiede2000(pairs), 1e-3)
        assertEquals(2.15325, DeltaE.meanCiede2000(pairs), 1e-3)
        assertEquals(0.0, DeltaE.meanCiede2000(emptyList()), 1e-12)
    }

    @Test
    fun `nearest in palette`() {
        val palette =
            listOf(
                DeltaE.srgbToLab(Vec3(1.0, 0.0, 0.0)),
                DeltaE.srgbToLab(Vec3(0.0, 1.0, 0.0)),
                DeltaE.srgbToLab(Vec3(0.0, 0.0, 1.0)),
            )
        val target = DeltaE.srgbToLab(Vec3(0.9, 0.1, 0.1))
        val (index, distance) = DeltaE.nearestInPalette(target, palette)!!
        assertEquals(0, index)
        assertTrue(distance < 10.0)
        assertEquals(null, DeltaE.nearestInPalette(target, emptyList()))
    }
}
