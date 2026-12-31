package com.rotalex.videostudio.core.engine.color

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class LutCubeTest {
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
    fun `identity lut passes colors through`() {
        val lut = Lut3d.identity(17)
        assertTrue(lut.isIdentity())
        for (color in listOf(
            Vec3(0.0, 0.0, 0.0),
            Vec3(1.0, 1.0, 1.0),
            Vec3(0.25, 0.5, 0.75),
            Vec3(0.1, 0.9, 0.3),
        )) {
            assertVecEquals(color, lut.apply(color), 1e-9)
            assertVecEquals(
                color,
                lut.apply(color, LutInterpolation.TRILINEAR),
                1e-9,
            )
        }
    }

    @Test
    fun `baked function lut applies function`() {
        val invert = Lut3d.bake(33) { Vec3(1 - it.x, 1 - it.y, 1 - it.z) }
        assertVecEquals(
            Vec3(0.75, 0.5, 0.25),
            invert.apply(Vec3(0.25, 0.5, 0.75)),
            1e-6,
        )
        assertFalse(invert.isIdentity())
    }

    @Test
    fun `tetrahedral exact on diagonal and lattice`() {
        val lut =
            Lut3d.bake(9) { rgb ->
                Vec3(rgb.x * rgb.x, rgb.y, 1.0 - rgb.z)
            }
        // Lattice point: exact.
        assertVecEquals(
            Vec3(0.25, 0.5, 0.5),
            lut.apply(Vec3(0.5, 0.5, 0.5)),
            1e-9,
        )
        // Tetrahedral and trilinear agree closely on smooth functions.
        val point = Vec3(0.31, 0.47, 0.83)
        val tetra = lut.apply(point, LutInterpolation.TETRAHEDRAL)
        val tri = lut.apply(point, LutInterpolation.TRILINEAR)
        assertVecEquals(tetra, tri, 0.02)
    }

    @Test
    fun `nearest interpolation snaps to lattice`() {
        val lut = Lut3d.identity(5)
        assertVecEquals(
            Vec3(0.25, 0.5, 0.75),
            lut.apply(Vec3(0.3, 0.44, 0.8), LutInterpolation.NEAREST),
            1e-9,
        )
    }

    @Test
    fun `domain mapping`() {
        val lut =
            Lut3d.identity(
                17,
                domainMin = Vec3.ZERO,
                domainMax = Vec3(4.0, 4.0, 4.0),
            )
        assertVecEquals(Vec3(2.0, 1.0, 0.5), lut.apply(Vec3(2.0, 1.0, 0.5)), 1e-9)
        // Out-of-domain clamps.
        assertVecEquals(Vec3(4.0, 4.0, 4.0), lut.apply(Vec3(9.0, 9.0, 9.0)), 1e-9)
    }

    @Test
    fun `resample and compose and blend`() {
        val invert = Lut3d.bake(17) { Vec3(1 - it.x, 1 - it.y, 1 - it.z) }
        val bigger = invert.resampled(33)
        assertEquals(33, bigger.size)
        assertTrue(lutMaxError(invert, bigger) < 1e-6)
        // Inverting twice is identity.
        val twice = invert.then(invert)
        assertTrue(twice.isIdentity(1e-6))
        // Blend halfway to identity.
        val half = Lut3d.identity(17).blend(invert, 0.5)
        assertVecEquals(
            Vec3(0.5, 0.5, 0.5),
            half.apply(Vec3(0.0, 1.0, 0.25)),
            1e-6,
        )
        // Strength 0 = identity, 1 = full.
        assertTrue(invert.withStrength(0.0).isIdentity(1e-9))
        assertTrue(
            lutMaxError(invert.withStrength(1.0), invert) < 1e-9,
        )
    }

    @Test
    fun `cube text round trip`() {
        val lut =
            Lut3d.bake(9, title = "Test LUT") { rgb ->
                Vec3(rgb.x * 0.9, rgb.y, rgb.z * 1.1)
            }
        val text = lut.toCubeText()
        assertTrue(text.contains("LUT_3D_SIZE 9"))
        assertTrue(text.contains("TITLE \"Test LUT\""))
        val parsed = CubeParser.parse(text)
        assertEquals("Test LUT", parsed.title)
        assertEquals(9, parsed.lut3d?.size)
        assertTrue(lutMaxError(lut, parsed.lut3d!!) < 1e-5)
    }

    @Test
    fun `cube parser handles comments and domain`() {
        val cube =
            """
            # comment line
            TITLE "mini"
            LUT_3D_SIZE 2
            DOMAIN_MIN 0.0 0.0 0.0
            DOMAIN_MAX 1.0 1.0 1.0
            0 0 0
            1 0 0
            0 1 0
            1 1 0
            0 0 1
            1 0 1
            0 1 1
            1 1 1
            """.trimIndent()
        val parsed = CubeParser.parse(cube)
        assertEquals("mini", parsed.title)
        assertVecEquals(
            Vec3(0.25, 0.5, 0.75),
            parsed.apply(Vec3(0.25, 0.5, 0.75)),
            1e-9,
        )
    }

    @Test
    fun `cube parser with 1d shaper`() {
        val cube =
            """
            LUT_1D_SIZE 2
            LUT_3D_SIZE 2
            0 0 0
            1 1 1
            0 0 0
            1 0 0
            0 1 0
            1 1 0
            0 0 1
            1 0 1
            0 1 1
            1 1 1
            """.trimIndent()
        val parsed = CubeParser.parse(cube)
        assertEquals(2, parsed.lut1d?.size)
        assertEquals(2, parsed.lut3d?.size)
        assertVecEquals(
            Vec3(0.5, 0.5, 0.5),
            parsed.apply(Vec3(0.5, 0.5, 0.5)),
            1e-9,
        )
    }

    @Test
    fun `cube parser rejects malformed input`() {
        assertThrows<IllegalArgumentException> {
            CubeParser.parse("LUT_3D_SIZE 2\n0 0 0\n")
        }
        assertThrows<IllegalArgumentException> {
            CubeParser.parse("0 0 0\n1 1 1\n")
        }
        assertThrows<IllegalArgumentException> {
            CubeParser.parse("LUT_3D_SIZE 2\n" + "0 0\n".repeat(8))
        }
        assertThrows<IllegalArgumentException> {
            CubeParser.parse("LUT_3D_SIZE two\n")
        }
    }

    @Test
    fun `lut1d curve`() {
        val gamma =
            Lut1d.bake(256) { rgb ->
                Vec3(
                    Math.pow(rgb.x, 1.0 / 2.2),
                    Math.pow(rgb.y, 1.0 / 2.2),
                    Math.pow(rgb.z, 1.0 / 2.2),
                )
            }
        assertEquals(
            Math.pow(0.5, 1.0 / 2.2),
            gamma.applyChannel(0.5, 0),
            1e-3,
        )
        val identity = Lut1d.identity(16)
        assertVecEquals(
            Vec3(0.3, 0.6, 0.9),
            identity.apply(Vec3(0.3, 0.6, 0.9)),
            1e-9,
        )
    }

    @Test
    fun `lut max error detects difference`() {
        val a = Lut3d.identity(17)
        val b = Lut3d.bake(17) { it * 0.5 }
        assertEquals(0.5, lutMaxError(a, b), 1e-6)
        assertEquals(0.0, lutMaxError(a, a), 1e-12)
    }
}
