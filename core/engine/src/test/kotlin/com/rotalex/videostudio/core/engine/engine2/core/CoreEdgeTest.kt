package com.rotalex.videostudio.core.engine.engine2.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class CoreEdgeTest {

    @Test
    fun rationalArithmeticExact() {
        assertEquals(Rational(1, 2), Rational(2, 4))
        assertEquals(Rational(5, 6), Rational(1, 2) + Rational(1, 3))
        assertEquals(Rational(1, 6), Rational(1, 2) - Rational(1, 3))
        assertEquals(Rational(2, 15), Rational(2, 3) * Rational(1, 5))
        assertEquals(Rational(10, 3), Rational(2, 3) / Rational(1, 5))
        assertTrue(Rational(30000, 1001) > Rational(29, 1))
        assertTrue(Rational(30000, 1001) < Rational(30, 1))
        assertEquals(29L, Rational(30000, 1001).floorToLong())
        assertEquals("30000/1001", Rational(30000, 1001).toString())
    }

    @Test
    fun seededRngDeterministicAndBounded() {
        val a = SeededRng(42)
        val b = SeededRng(42)
        repeat(1000) {
            val x = a.nextInt(100)
            assertEquals(x, b.nextInt(100))
            assertTrue(x in 0 until 100)
        }
        val c = SeededRng(7)
        repeat(1000) {
            val d = c.nextDouble()
            assertTrue(d >= 0.0 && d < 1.0)
        }
        val d = SeededRng(123)
        val e = SeededRng(123)
        repeat(100) { assertEquals(d.nextLong(), e.nextLong()) }
    }

    @Test
    fun canonicalWriterInjective() {
        val x = CanonicalWriter().field("a", "b=c").field("d", "e").build()
        val y = CanonicalWriter().field("a", "b").field("c", "d=e").build()
        assertTrue(x != y)
        val parsed = CanonicalReader.parse(x)
        assertEquals("b=c", parsed?.fields?.get("a"))
        assertEquals("e", parsed?.fields?.get("d"))
    }

    @Test
    fun frameRangeAlgebra() {
        val a = FrameRange(0, 120)
        val b = FrameRange(60, 180)
        assertEquals(120L, a.length)
        assertTrue(a.overlaps(b))
        assertEquals(FrameRange(60, 120), a.intersect(b))
        assertEquals(FrameRange(0, 180), a.unionIfContiguous(b))
        assertEquals(180L, FrameRange.totalLength(listOf(a, b)))
        assertFalse(a.contains(120))
        assertTrue(a.contains(119))
        val merged = FrameRange.coalesce(listOf(FrameRange(120, 240), FrameRange(0, 120), FrameRange(500, 600)))
        assertEquals(listOf(FrameRange(0, 240), FrameRange(500, 600)), merged)
    }

    @Test
    fun statsRobustSummaries() {
        val values = listOf(1.0, 2.0, 3.0, 4.0, 100.0)
        assertEquals(3.0, Stats.median(values), 1e-9)
        assertTrue(Stats.trimmedMean(values, 0.2) < Stats.mean(values))
        assertTrue(Stats.mad(values) > 0.0)
        assertEquals(0.0, Stats.coefficientOfVariation(listOf(5.0, 5.0, 5.0)), 1e-9)
        val delta = Stats.cliffsDelta(listOf(1.0, 2.0, 3.0), listOf(10.0, 11.0, 12.0))
        assertTrue(abs(delta) > 0.9)
    }

    @Test
    fun colorConversionsRoundTrip() {
        val red = Rgba(1.0, 0.0, 0.0)
        val linear = ColorScience.srgbToLinear(red)
        val back = ColorScience.linearToSrgb(linear)
        assertEquals(1.0, back.r, 0.01)
        assertEquals(0.0, back.g, 0.01)
        val hsl = ColorScience.toHsl(red)
        assertEquals(0.0, hsl.h, 1.0)
        assertEquals(1.0, hsl.s, 0.01)
        val white = Rgba(1.0, 1.0, 1.0)
        val black = Rgba(0.0, 0.0, 0.0)
        assertEquals(21.0, ColorScience.contrastRatio(white, black), 0.1)
        assertTrue(ColorScience.luminance(white) > ColorScience.luminance(black))
        assertTrue(ColorScience.meetsWcagAa(black, white))
    }

    @Test
    fun geometryBasics() {
        val rect = Rect(0.0, 0.0, 100.0, 50.0)
        assertEquals(5000.0, rect.area, 1e-9)
        assertTrue(rect.contains(Vec2(50.0, 25.0)))
        assertFalse(rect.contains(Vec2(150.0, 25.0)))
        val moved = Affine.translation(10.0, 20.0).apply(Vec2(1.0, 2.0))
        assertEquals(Vec2(11.0, 22.0), moved)
        val scaled = Affine.scaling(2.0, 3.0).apply(Vec2(4.0, 5.0))
        assertEquals(Vec2(8.0, 15.0), scaled)
        assertEquals(5.0, Vec2(3.0, 4.0).length(), 1e-9)
    }
}
