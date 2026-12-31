package com.rotalex.videostudio.core.engine.engine2.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class DeterministicTest {
    @Test
    fun rngIsDeterministicPerSeed() {
        val a = SeededRng(42)
        val b = SeededRng(42)
        repeat(100) { assertEquals(a.nextLong(), b.nextLong()) }
    }

    @Test
    fun rngDifferentSeedsDiverge() {
        assertNotEquals(SeededRng(1).nextLong(), SeededRng(2).nextLong())
    }

    @Test
    fun rngNextIntRespectsBoundAndIsUniformish() {
        val rng = SeededRng(7)
        val counts = IntArray(6)
        repeat(60_000) {
            val value = rng.nextInt(6)
            assertTrue(value in 0..5)
            counts[value]++
        }
        for (count in counts) {
            assertTrue(abs(count - 10_000) < 1_500, "count $count too far from uniform")
        }
    }

    @Test
    fun rngShuffleIsPermutationAndDeterministic() {
        val input = (1..50).toList()
        val a = SeededRng(3).shuffled(input)
        val b = SeededRng(3).shuffled(input)
        assertEquals(a, b)
        assertEquals(input.toSet(), a.toSet())
        assertEquals(input, (1..50).toList())
    }

    @Test
    fun rngForkStreamsDiffer() {
        val base = SeededRng(9)
        val childA = base.fork(1).nextLong()
        val childB = SeededRng(9).fork(2).nextLong()
        assertNotEquals(childA, childB)
    }

    @Test
    fun canonicalWriterPreventsConcatenationCollisions() {
        val a = CanonicalWriter().field("x", "ab").field("y", "c").build()
        val b = CanonicalWriter().field("x", "a").field("y", "bc").build()
        assertNotEquals(a, b)
        assertNotEquals(Hashing.sha256Hex(a), Hashing.sha256Hex(b))
    }

    @Test
    fun canonicalRoundTrip() {
        val text =
            CanonicalWriter()
                .field("name", "hola;mundo=con:simbolos")
                .field("n", 42)
                .field("flag", true)
                .list("item", listOf("a", "b"))
                .build()
        val parsed = CanonicalReader.parse(text)!!
        assertEquals("hola;mundo=con:simbolos", parsed.fields["name"])
        assertEquals("42", parsed.fields["n"])
        assertEquals("1", parsed.fields["flag"])
        assertEquals("2", parsed.fields["item_n"])
        assertEquals("b", parsed.fields["item_1"])
    }

    @Test
    fun canonicalReaderRejectsMalformed() {
        assertNull(CanonicalReader.parse("x=5:ab;"))
        assertNull(CanonicalReader.parse("x=2:ab"))
        assertNull(CanonicalReader.parse("X=2:ab;"))
        assertNull(CanonicalReader.parse("x=2:ab;x=2:cd;")) // duplicate
        assertNull(CanonicalReader.parse("x=-1:;"))
    }

    @Test
    fun rationalArithmeticExact() {
        val ntsc = Rational(30000, 1001)
        assertEquals(Rational(30000, 1001), ntsc.normalized())
        assertEquals(Rational(1, 2), Rational(2, 4).normalized())
        assertEquals(Rational(5, 6), Rational(1, 2) + Rational(1, 3))
        assertEquals(Rational(1, 6), Rational(1, 2) - Rational(1, 3))
        assertEquals(Rational(1, 2), Rational(2, 3) * Rational(3, 4))
        assertEquals(Rational(8, 9), Rational(2, 3) / Rational(3, 4))
        assertTrue(Rational(1, 3) < Rational(1, 2))
        assertEquals(3L, Rational(7, 2).floorToLong())
        assertEquals(4L, Rational(7, 2).ceilToLong())
        assertEquals(-4L, Rational(-7, 2).floorToLong())
        assertEquals(4L, Rational(7, 2).roundToLong())
        assertEquals(-4L, Rational(-7, 2).roundToLong())
    }

    @Test
    fun rationalParseAndApproximate() {
        assertEquals(Rational(3, 2), Rational.parse("3/2"))
        assertEquals(Rational(5, 1), Rational.parse("5"))
        assertNull(Rational.parse("1/0"))
        assertNull(Rational.parse("abc"))
        val approx = Rational.approximate(29.97, 1001)
        assertTrue(abs(approx.toDouble() - 29.97) < 0.001)
        val pi = Rational.approximate(Math.PI, 1000)
        assertTrue(abs(pi.toDouble() - Math.PI) < 0.001)
    }

    @Test
    fun statsMedianPercentileMad() {
        val values = listOf(1.0, 2.0, 3.0, 4.0, 100.0)
        assertEquals(3.0, Stats.median(values))
        assertEquals(100.0, Stats.percentile(values, 95.0))
        assertEquals(1.0, Stats.mad(values))
        assertEquals(22.0, Stats.mean(values))
        assertTrue(Stats.coefficientOfVariation(values) > 1.0)
        assertEquals(0.0, Stats.coefficientOfVariation(listOf(5.0, 5.0, 5.0)))
    }

    @Test
    fun mannWhitneyAndCliffsDelta() {
        val fast = listOf(10.0, 11.0, 9.0, 10.5, 9.5, 10.2, 9.8)
        val slow = listOf(20.0, 21.0, 19.0, 20.5, 19.5, 20.2, 19.8)
        val z = Stats.mannWhitneyZ(slow, fast)
        assertTrue(z > 2.5, "z=$z")
        assertEquals(1.0, Stats.cliffsDelta(slow, fast), 1e-9)
        assertEquals(-1.0, Stats.cliffsDelta(fast, slow), 1e-9)
        assertEquals(0.0, Stats.cliffsDelta(fast, fast), 1e-9)
    }

    @Test
    fun frameRangeOps() {
        val a = FrameRange(10, 30)
        val b = FrameRange(25, 40)
        assertTrue(a.overlaps(b))
        assertEquals(FrameRange(25, 30), a.intersect(b))
        assertEquals(FrameRange(10, 40), a.unionIfContiguous(b))
        assertNull(FrameRange(0, 5).unionIfContiguous(FrameRange(10, 15)))
        val (left, right) = a.splitAt(20)
        assertEquals(FrameRange(10, 20), left)
        assertEquals(FrameRange(20, 30), right)
        val coalesced =
            FrameRange.coalesce(
                listOf(FrameRange(30, 40), FrameRange(0, 10), FrameRange(10, 30), FrameRange(100, 110)),
            )
        assertEquals(listOf(FrameRange(0, 40), FrameRange(100, 110)), coalesced)
        assertEquals(50L, FrameRange.totalLength(coalesced))
    }

    @Test
    fun backoffDeterministicAndBounded() {
        val policy = BackoffPolicy(100, 1000, jitterFraction = 0.25, seed = 1)
        val first = (0..5).map { policy.delayForAttempt(it, "task-1") }
        val second = (0..5).map { policy.delayForAttempt(it, "task-1") }
        assertEquals(first, second)
        assertTrue(first.all { it in 0..1000 })
        assertTrue(first.last() >= first.first())
    }

    @Test
    fun hashingHexRoundTrip() {
        val bytes = byteArrayOf(0, 1, 127, -128, -1, 42)
        val hex = Hashing.hex(bytes)
        assertEquals("00017f80ff2a", hex)
        assertTrue(bytes.contentEquals(Hashing.unhex(hex)!!))
        assertNull(Hashing.unhex("xyz"))
        assertTrue(Hashing.isHex(Hashing.sha256Hex("hola"), 64))
        assertFalse(Hashing.isHex("abcd", 64))
    }

    @Test
    fun outcomeCombinators() {
        val ok = Outcome.ok(2).map { it * 3 }.flatMap { Outcome.ok(it + 1) }
        assertEquals(7, ok.valueOrNull())
        val err = Outcome.err<Int>(InvalidInput("x", "bad")).map { it * 2 }
        assertFalse(err.isOk)
        assertEquals("invalid_input", err.errorOrNull()?.code)
        assertEquals(99, err.recover { 99 })
    }
}

class ColorGeometryTextTest {
    @Test
    fun srgbLinearRoundTrip() {
        val color = Rgba(0.25, 0.5, 0.75)
        val back = ColorScience.linearToSrgb(ColorScience.srgbToLinear(color))
        assertEquals(color.r, back.r, 1e-9)
        assertEquals(color.g, back.g, 1e-9)
        assertEquals(color.b, back.b, 1e-9)
    }

    @Test
    fun contrastAndReadableText() {
        assertEquals(21.0, ColorScience.contrastRatio(Rgba.BLACK, Rgba.WHITE), 0.01)
        assertEquals(Rgba.WHITE, ColorScience.readableTextOn(Rgba.BLACK))
        assertEquals(Rgba.BLACK, ColorScience.readableTextOn(Rgba.WHITE))
        assertTrue(ColorScience.meetsWcagAa(Rgba.BLACK, Rgba.WHITE))
    }

    @Test
    fun hslRoundTripAndOkLab() {
        val color = Rgba.fromHex("#FFC300")!!
        val back = ColorScience.fromHsl(ColorScience.toHsl(color))
        assertEquals(color.r, back.r, 0.01)
        assertEquals(color.g, back.g, 0.01)
        val labBack = ColorScience.fromOkLab(ColorScience.toOkLab(color))
        assertEquals(color.r, labBack.r, 0.01)
        assertEquals(0.0, ColorScience.deltaE(color, color), 1e-9)
        assertTrue(ColorScience.deltaE(Rgba.BLACK, Rgba.WHITE) > 0.9)
    }

    @Test
    fun hexParsing() {
        assertEquals(Rgba(1.0, 0.0, 0.0), Rgba.fromHex("#FF0000"))
        assertEquals("#FF0000", Rgba(1.0, 0.0, 0.0).toHex())
        assertNull(Rgba.fromHex("#XYZ"))
        assertNull(Rgba.fromHex("#FF00"))
    }

    @Test
    fun geometryBasics() {
        val a = Vec2(3.0, 4.0)
        assertEquals(5.0, a.length(), 1e-9)
        assertEquals(Vec2(0.6, 0.8), a.normalized())
        val rect = Rect(0.0, 0.0, 100.0, 50.0)
        assertTrue(Vec2(50.0, 25.0) in rect)
        assertFalse(Vec2(150.0, 25.0) in rect)
        assertEquals(Rect(50.0, 25.0, 50.0, 25.0), rect.intersection(Rect(50.0, 25.0, 100.0, 100.0)))
        val fitted = Rect(0.0, 0.0, 200.0, 100.0).fitInside(Rect(0.0, 0.0, 100.0, 100.0))
        assertEquals(100.0, fitted.width, 1e-9)
        assertEquals(50.0, fitted.height, 1e-9)
    }

    @Test
    fun affineInverseAndComposition() {
        val transform = Affine.translation(10.0, 20.0) * Affine.rotation(0.5) * Affine.scaling(2.0, 3.0)
        val point = Vec2(7.0, -3.0)
        val roundTrip = transform.inverse()!!.apply(transform.apply(point))
        assertEquals(point.x, roundTrip.x, 1e-9)
        assertEquals(point.y, roundTrip.y, 1e-9)
    }

    @Test
    fun bezierEndpointsAndLength() {
        val curve = CubicBezier(Vec2(0.0, 0.0), Vec2(0.0, 100.0), Vec2(100.0, 100.0), Vec2(100.0, 0.0))
        assertEquals(Vec2(0.0, 0.0), curve.pointAt(0.0))
        assertEquals(Vec2(100.0, 0.0), curve.pointAt(1.0))
        assertTrue(curve.length() > 100.0)
        val (left, right) = curve.split(0.5)
        assertEquals(left.pointAt(1.0), right.pointAt(0.0))
        assertEquals(curve.pointAt(0.5), left.pointAt(1.0))
    }

    @Test
    fun polygonAreaCentroidContains() {
        val square = listOf(Vec2(0.0, 0.0), Vec2(10.0, 0.0), Vec2(10.0, 10.0), Vec2(0.0, 10.0))
        assertEquals(100.0, abs(Polygon.signedArea(square)), 1e-9)
        assertEquals(Vec2(5.0, 5.0), Polygon.centroid(square))
        assertTrue(Polygon.contains(square, Vec2(5.0, 5.0)))
        assertFalse(Polygon.contains(square, Vec2(15.0, 5.0)))
    }

    @Test
    fun textWrapAndFit() {
        val metrics = TableFontMetrics()
        val text = "una historia corta sobre hacer cosas hoy mismo sin postergar"
        val lines = TextLayout.wrapOptimal(text, 200.0, 20.0, metrics)
        assertTrue(lines.size >= 2)
        assertTrue(lines.all { metrics.measure(it, 20.0) <= 200.0 })
        val layout = TextLayout.layout(text, 200.0, 20.0, metrics, TextAlign.CENTER)
        assertFalse(layout.overflow)
        assertTrue(layout.lines.all { it.xOffset >= 0.0 })
        val fitted = TextLayout.fitFontSize(text, 200.0, 120.0, metrics)
        val check = TextLayout.layout(text, 200.0, fitted, metrics)
        assertTrue(check.height <= 120.0)
        assertTrue(TextLayout.ellipsize(text, 80.0, 20.0, metrics).endsWith("…"))
    }
}
