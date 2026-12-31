package com.rotalex.videostudio.core.engine.motion2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs

class MotionCoreTest {
    @Test
    fun easingEndpointsAreExact() {
        for (easing in Easing.entries) {
            assertEquals(0.0, easing.apply(0.0), 1e-12, easing.name)
            assertEquals(1.0, easing.apply(1.0), 1e-12, easing.name)
            assertEquals(0.0, easing.apply(-3.0), 1e-12, easing.name)
            assertEquals(1.0, easing.apply(4.0), 1e-12, easing.name)
        }
    }

    @Test
    fun monotonicEasingsNeverGoBackwards() {
        val monotonic =
            listOf(
                Easing.LINEAR,
                Easing.OUT_CUBIC,
                Easing.IN_OUT_QUART,
                Easing.OUT_EXPO,
                Easing.IN_OUT_SINE,
                Easing.OUT_CIRC,
            )
        for (easing in monotonic) {
            var prev = -1.0
            for (i in 0..100) {
                val v = easing.apply(i / 100.0)
                assertTrue(v >= prev - 1e-12, "${easing.name} at $i")
                prev = v
            }
        }
    }

    @Test
    fun backAndElasticOvershoot() {
        val backMax = (0..200).maxOf { Easing.OUT_BACK.apply(it / 200.0) }
        assertTrue(backMax > 1.05, "back overshoot $backMax")
        val elasticMax = (0..400).maxOf { Easing.OUT_ELASTIC.apply(it / 400.0) }
        assertTrue(elasticMax > 1.1, "elastic overshoot $elasticMax")
        val anticipateMin = (0..200).minOf { Easing.ANTICIPATE.apply(it / 200.0) }
        assertTrue(anticipateMin < -0.05, "anticipate pulls back $anticipateMin")
    }

    @Test
    fun springSettlesAndOvershootsByDamping() {
        val bouncy = SpringSpec.BOUNCY
        assertTrue(bouncy.overshoot() > 0.15)
        assertEquals(0.0, SpringSpec.STIFF.overshoot(), 1e-3)
        val settle = bouncy.settleTime()
        assertEquals(1.0, bouncy.valueAt(settle + 0.5, 0.0, 1.0), 0.01)
        assertEquals(0.0, bouncy.valueAt(0.0, 0.0, 1.0), 1e-12)
        assertEquals(0.0, bouncy.valueAt(-1.0, 0.0, 1.0), 1e-12)
        // Critically damped never overshoots.
        val critical = SpringSpec(170.0, 1.0)
        for (i in 0..100) {
            assertTrue(critical.valueAt(i * 0.02, 0.0, 1.0) <= 1.0 + 1e-9)
        }
        // Overdamped approaches monotonically.
        val over = SpringSpec(170.0, 1.8)
        var prev = 0.0
        for (i in 0..100) {
            val v = over.valueAt(i * 0.02, 0.0, 1.0)
            assertTrue(v >= prev - 1e-9)
            prev = v
        }
    }

    @Test
    fun rngIsDeterministicAndBounded() {
        val a = Rng(42L)
        val b = Rng(42L)
        repeat(200) {
            assertEquals(a.nextDouble(), b.nextDouble(), 0.0)
        }
        val rng = Rng(7L)
        repeat(1000) {
            val v = rng.nextDouble()
            assertTrue(v in 0.0..1.0)
            val n = rng.rangeInt(3, 9)
            assertTrue(n in 3..8)
        }
        val shuffled = Rng(1L).shuffled((1..20).toList())
        assertEquals((1..20).toSet(), shuffled.toSet())
        assertEquals(shuffled, Rng(1L).shuffled((1..20).toList()))
    }

    @Test
    fun gaussianHasSaneMoments() {
        val rng = Rng(99L)
        val samples = DoubleArray(8000) { rng.gaussian(10.0, 2.0) }
        val mean = samples.average()
        val variance = samples.map { (it - mean) * (it - mean) }.average()
        assertEquals(10.0, mean, 0.12)
        assertEquals(4.0, variance, 0.35)
    }

    @Test
    fun hash01IsStableAndDistributed() {
        assertEquals(hash01(5L, 10L), hash01(5L, 10L), 0.0)
        val values = (0L until 2000L).map { hash01(5L, it) }
        assertTrue(values.all { it in 0.0..1.0 })
        assertEquals(0.5, values.average(), 0.04)
    }

    @Test
    fun noiseIsBoundedAndContinuous() {
        val noise = Noise2D(3L)
        for (i in 0 until 60) {
            for (j in 0 until 60) {
                val v = noise.fbm(i * 0.23, j * 0.23, 4)
                assertTrue(abs(v) <= 1.05, "fbm $v")
                val s = noise.simplex(i * 0.31, j * 0.31)
                assertTrue(abs(s) <= 1.25, "simplex $s")
            }
        }
        val a = noise.value(1.25, 2.5)
        val b = noise.value(1.251, 2.5)
        assertTrue(abs(a - b) < 0.01, "continuity")
        assertEquals(a, Noise2D(3L).value(1.25, 2.5), 0.0)
    }

    @Test
    fun vecAndRectMath() {
        val v = Vec2(3.0, 4.0)
        assertEquals(5.0, v.length(), 1e-12)
        assertEquals(1.0, v.normalized().length(), 1e-12)
        assertEquals(Vec2(0.0, 1.0).x, Vec2.RIGHT.rotate(PI / 2).x, 1e-12)
        val rect = Rect2(0.0, 0.0, 100.0, 50.0)
        assertTrue(rect.contains(Vec2(50.0, 25.0)))
        assertFalse(rect.contains(Vec2(150.0, 25.0)))
        assertEquals(
            Rect2(50.0, 25.0, 50.0, 25.0),
            rect.intersection(Rect2(50.0, 25.0, 100.0, 100.0)),
        )
        assertEquals(null, rect.intersection(Rect2(200.0, 0.0, 10.0, 10.0)))
    }

    @Test
    fun colorMath() {
        assertEquals(21.0, Rgba.BLACK.contrastRatio(Rgba.WHITE), 0.05)
        val yellow = Rgba.fromHex("#FFC300")
        assertEquals(1.0, yellow.r, 1e-9)
        assertEquals(0xFFC300 / 255.0 * 0 + 195.0 / 255.0, yellow.g, 1e-9)
        val roundTrip = Rgba.fromArgb(yellow.toArgbInt().toLong() and 0xFFFFFFFFL)
        assertEquals(yellow.r, roundTrip.r, 0.01)
        val mid = lerpHsv(Rgba.fromHex("#FF0000"), Rgba.fromHex("#0000FF"), 0.5)
        assertTrue(mid.b > 0.4 && mid.r > 0.4, "hue shortest arc $mid")
        val ramp = ColorRamp.heat()
        assertEquals(ramp.colorAt(0.0), ramp.sample(5).first())
        assertEquals(5, ramp.sample(5).size)
    }

    @Test
    fun bezierArcLengthAndSplit() {
        val line = CubicBezier.line(Vec2(0.0, 0.0), Vec2(30.0, 40.0))
        assertEquals(50.0, line.length(), 0.2)
        assertEquals(Vec2(15.0, 20.0).x, line.point(0.5).x, 1e-9)
        val curve = CubicBezier(Vec2(0.0, 0.0), Vec2(0.0, 100.0), Vec2(100.0, 100.0), Vec2(100.0, 0.0))
        val (left, right) = curve.split(0.5)
        assertEquals(curve.point(0.5).x, left.point(1.0).x, 1e-9)
        assertEquals(curve.point(0.5).x, right.point(0.0).x, 1e-9)
        val byArc = curve.sampleByArcLength(11)
        val gaps = byArc.zipWithNext().map { (a, b) -> a.distanceTo(b) }
        assertTrue(gaps.max() / gaps.min() < 1.35, "even arc spacing $gaps")
    }

    @Test
    fun pathMathOperations() {
        val square =
            listOf(
                Vec2(0.0, 0.0),
                Vec2(10.0, 0.0),
                Vec2(10.0, 10.0),
                Vec2(0.0, 10.0),
            )
        assertEquals(40.0, PathMath.length(square, closed = true), 1e-9)
        assertEquals(100.0, abs(PathMath.polygonArea(square)), 1e-9)
        assertEquals(Vec2(5.0, 5.0).x, PathMath.polygonCentroid(square).x, 1e-9)
        assertTrue(PathMath.pointInPolygon(Vec2(5.0, 5.0), square))
        assertFalse(PathMath.pointInPolygon(Vec2(15.0, 5.0), square))
        val half = PathMath.prefix(square, 0.5, closed = true)
        assertEquals(20.0, PathMath.length(half), 0.01)
        val resampled = PathMath.resample(square, 8, closed = true)
        assertEquals(8, resampled.size)
        val clipped = PathMath.clipToRect(square, Rect2(0.0, 0.0, 5.0, 10.0))
        assertEquals(50.0, abs(PathMath.polygonArea(clipped)), 0.01)
        val simplified =
            PathMath.simplify(
                listOf(Vec2(0.0, 0.0), Vec2(5.0, 0.01), Vec2(10.0, 0.0)),
                0.1,
            )
        assertEquals(2, simplified.size)
        val star = PathMath.star(Vec2.ZERO, 10.0, 4.0, 5)
        assertEquals(10, star.size)
    }

    @Test
    fun staggerOrders() {
        val fromStart = staggerDelays(5, 0.1, StaggerOrder.FROM_START)
        listOf(0.0, 0.1, 0.2, 0.3, 0.4).forEachIndexed { i, v ->
            assertEquals(v, fromStart[i], 1e-9)
        }
        val fromCenter = staggerDelays(5, 0.1, StaggerOrder.FROM_CENTER)
        assertEquals(0.0, fromCenter[2], 1e-12)
        assertTrue(fromCenter[0] > fromCenter[1])
        val random = staggerDelays(8, 0.1, StaggerOrder.RANDOM_SEEDED, seed = 3L)
        assertEquals(random, staggerDelays(8, 0.1, StaggerOrder.RANDOM_SEEDED, seed = 3L))
        assertEquals((0..7).map { it * 0.1 }.toSet(), random.toSet())
    }

    @Test
    fun keyframeTrackAndBeatGrid() {
        val track = KeyframeTrack.of(0.0 to 0.0, 1.0 to 10.0, 2.0 to 10.0)
        assertEquals(0.0, track.valueAt(-1.0), 1e-12)
        assertEquals(10.0, track.valueAt(5.0), 1e-12)
        assertTrue(track.valueAt(0.5) in 4.0..6.0)
        val grid = BeatGrid(bpm = 120.0)
        assertEquals(0.5, grid.secondsPerBeat, 1e-12)
        assertEquals(2.0, grid.beatAt(1.0), 1e-12)
        assertTrue(grid.isOnBeat(1.0))
        assertFalse(grid.isOnBeat(1.2))
        assertTrue(grid.pulse(1.0) > grid.pulse(1.2))
    }

    @Test
    fun seekClockPolicies() {
        val clock = SeekClock(durationSeconds = 2.0)
        assertEquals(0.5, clock.phaseAt(1.0), 1e-12)
        assertEquals(1.0, clock.phaseAt(9.0), 1e-12)
        val looping = SeekClock(durationSeconds = 2.0, loop = true)
        assertEquals(0.25, looping.phaseAt(2.5), 1e-12)
        val quantized = SeekClock(durationSeconds = 2.0, quantizeFps = 12.0)
        assertEquals(quantized.phaseAt(0.51), quantized.phaseAt(0.54), 1e-12)
    }

    @Test
    fun niceTicksAndCompactFormat() {
        val ticks = niceTicks(0.0, 97.0, 5)
        assertTrue(ticks.all { it in 0.0..97.0 })
        assertTrue(ticks.zipWithNext().all { (a, b) -> b > a })
        assertEquals("1.2k", formatCompact(1234.0))
        assertEquals("3M", formatCompact(3_000_000.0))
        assertEquals("42", formatCompact(42.0))
    }

    @Test
    fun frameHashIsDeterministic() {
        fun build(): MotionFrame {
            val b = FrameBuilder()
            b.circle(Vec2(10.0, 10.0), 5.0, Paint(Rgba.WHITE))
            b.text("hola", Vec2(0.0, 20.0), 16.0, Paint(Rgba.WHITE))
            return b.build(0.5)
        }
        assertEquals(build().contentHash(), build().contentHash())
        assertTrue(build().bounds() != null)
    }

    @Test
    fun windowAndEnvelopeHelpers() {
        assertEquals(0.5, windowProgress(1.5, 1.0, 1.0), 1e-12)
        assertEquals(0.0, envelope(0.0, 0.2, 0.2), 1e-12)
        assertEquals(1.0, envelope(0.5, 0.2, 0.2), 1e-12)
        assertEquals(0.25, pingPong(2.25), 1e-12)
        assertEquals(0.75, pingPong(1.25), 1e-12)
        assertEquals(0.5, quantizePhase(0.57, 4), 1e-12)
    }
}
