package com.rotalex.videostudio.core.engine.video

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class TimeRemapTest {
    @Test
    fun `easing endpoints and monotonicity`() {
        for (easing in RemapEasing.entries) {
            assertEquals(0.0, applyRemapEasing(easing, 0.0), 1e-9, "$easing at 0")
            if (easing != RemapEasing.HOLD) {
                assertEquals(
                    1.0,
                    applyRemapEasing(easing, 1.0),
                    1e-9,
                    "$easing at 1",
                )
            }
            var previous = -1.0
            for (i in 0..20) {
                val value = applyRemapEasing(easing, i / 20.0)
                assertTrue(value >= previous, "$easing not monotonic")
                previous = value
            }
        }
        assertEquals(0.0, applyRemapEasing(RemapEasing.HOLD, 0.999), 1e-9)
    }

    @Test
    fun `identity remap`() {
        val remap = TimeRemap.identity(Rational(10, 1))
        assertEquals(5.0, remap.sourceTimeAt(5.0), 1e-9)
        assertEquals(1.0, remap.speedAt(5.0), 1e-9)
        assertEquals(1.0, remap.averageSpeed(), 1e-9)
        assertTrue(remap.isMonotonicForward)
        assertFalse(remap.hasFreeze)
        assertFalse(remap.hasReverse)
        // Flat extrapolation outside range.
        assertEquals(0.0, remap.sourceTimeAt(-3.0), 1e-9)
        assertEquals(10.0, remap.sourceTimeAt(99.0), 1e-9)
    }

    @Test
    fun `constant speed slow and fast`() {
        val slow = TimeRemap.constantSpeed(0.5, Rational(10, 1))
        assertEquals(Rational(20, 1), slow.outputDuration)
        assertEquals(5.0, slow.sourceTimeAt(10.0), 1e-9)
        assertEquals(0.5, slow.speedAt(10.0), 1e-9)

        val fast = TimeRemap.constantSpeed(2.0, Rational(10, 1))
        assertEquals(Rational(5, 1), fast.outputDuration)
        assertEquals(2.0, fast.speedAt(2.0), 1e-9)
    }

    @Test
    fun `reverse playback`() {
        val reverse = TimeRemap.constantSpeed(-1.0, Rational(10, 1))
        assertEquals(10.0, reverse.sourceTimeAt(0.0), 1e-9)
        assertEquals(0.0, reverse.sourceTimeAt(10.0), 1e-9)
        assertEquals(-1.0, reverse.speedAt(5.0), 1e-9)
        assertTrue(reverse.hasReverse)
        assertFalse(reverse.isMonotonicForward)
    }

    @Test
    fun `freeze frame`() {
        val freeze = TimeRemap.freeze(Rational(3, 1), Rational(2, 1))
        assertEquals(3.0, freeze.sourceTimeAt(0.0), 1e-9)
        assertEquals(3.0, freeze.sourceTimeAt(1.0), 1e-9)
        assertEquals(3.0, freeze.sourceTimeAt(2.0), 1e-9)
        assertTrue(freeze.hasFreeze)
        val plan =
            freeze.samplePlan(
                FrameRate.FPS_30,
                FrameRate.FPS_30,
                sourceFrameCount = 300,
            )
        assertTrue(plan.all { it.sourceFrame == 90L })
        assertTrue(plan.all { it.isFreeze })
    }

    @Test
    fun `speed ramp slows the middle`() {
        val remap =
            TimeRemap.speedRamp(
                sourceDuration = Rational(10, 1),
                rampStart = Rational(4, 1),
                rampEnd = Rational(6, 1),
                slowSpeed = 0.25,
            )
        // Ramp section: 2s of source over 8s of output.
        assertEquals(Rational(16, 1), remap.outputDuration)
        assertEquals(4.0, remap.sourceTimeAt(4.0), 1e-6)
        assertEquals(6.0, remap.sourceTimeAt(12.0), 1e-6)
        assertEquals(10.0, remap.sourceTimeAt(16.0), 1e-6)
        assertTrue(remap.isMonotonicForward)
    }

    @Test
    fun `boomerang goes forward then back`() {
        val remap = TimeRemap.boomerang(Rational(5, 1))
        assertEquals(Rational(10, 1), remap.outputDuration)
        assertEquals(5.0, remap.sourceTimeAt(5.0), 1e-9)
        assertEquals(0.0, remap.sourceTimeAt(10.0), 1e-9)
        assertTrue(remap.hasReverse)
        // Source 2.5s is shown twice.
        assertEquals(2, remap.outputTimesForSource(2.5).size)
    }

    @Test
    fun `sample plan maps output frames to source frames`() {
        val remap = TimeRemap.constantSpeed(0.5, Rational(1, 1))
        val plan =
            remap.samplePlan(
                FrameRate.FPS_30,
                FrameRate.FPS_30,
                sourceFrameCount = 30,
            )
        assertEquals(60, plan.size)
        assertEquals(0L, plan[0].sourceFrame)
        // Half speed: output frame 2 shows source frame 1.
        assertEquals(1L, plan[2].sourceFrame)
        assertEquals(29L, plan.last().sourceFrame)
        assertTrue(plan.all { abs(it.subFrameFraction) <= 0.5 })
        // Every source frame is shown (repeated), none skipped.
        assertTrue(remap.skippedFrames(plan, 30).isEmpty())
        assertTrue(remap.repeatedFrames(plan).isNotEmpty())
    }

    @Test
    fun `fast plan skips frames`() {
        val remap = TimeRemap.constantSpeed(4.0, Rational(2, 1))
        val plan =
            remap.samplePlan(
                FrameRate.FPS_30,
                FrameRate.FPS_30,
                sourceFrameCount = 60,
            )
        assertEquals(15, plan.size)
        assertTrue(remap.skippedFrames(plan, 60).isNotEmpty())
    }

    @Test
    fun `eased segment speed varies`() {
        val remap =
            TimeRemap(
                listOf(
                    RemapKeyframe(
                        Rational.ZERO,
                        Rational.ZERO,
                        RemapEasing.EASE_IN_OUT,
                    ),
                    RemapKeyframe(Rational(10, 1), Rational(10, 1)),
                ),
            )
        // Slow at ends, fast in the middle.
        assertTrue(remap.speedAt(0.5) < remap.speedAt(5.0))
        assertTrue(remap.speedAt(9.5) < remap.speedAt(5.0))
        assertEquals(5.0, remap.sourceTimeAt(5.0), 1e-9)
    }

    @Test
    fun `inverse lookup`() {
        val remap = TimeRemap.identity(Rational(10, 1))
        val times = remap.outputTimesForSource(3.0)
        assertEquals(1, times.size)
        assertEquals(3.0, times[0], 1e-6)
        assertTrue(remap.outputTimesForSource(20.0).isEmpty())
    }

    @Test
    fun `shift and scale output`() {
        val remap = TimeRemap.identity(Rational(10, 1))
        val shifted = remap.shifted(Rational(5, 1))
        assertEquals(Rational(5, 1), shifted.keyframes.first().outputTime)
        assertEquals(0.0, shifted.sourceTimeAt(5.0), 1e-9)
        val scaled = remap.scaledOutput(2.0)
        assertEquals(Rational(20, 1), scaled.outputDuration)
        assertEquals(5.0, scaled.sourceTimeAt(10.0), 1e-9)
    }

    @Test
    fun `validate catches out of range source`() {
        val remap =
            TimeRemap(
                listOf(
                    RemapKeyframe(Rational.ZERO, Rational.ZERO),
                    RemapKeyframe(Rational(5, 1), Rational(20, 1)),
                ),
            )
        val problems = remap.validate(Rational(10, 1))
        assertTrue(problems.any { it.contains("outside") })
        assertTrue(remap.validate(Rational(30, 1)).isEmpty())
    }

    @Test
    fun `source range and duration`() {
        val remap = TimeRemap.boomerang(Rational(5, 1))
        assertEquals(Rational.ZERO to Rational(5, 1), remap.sourceRange)
        assertEquals(Rational(10, 1), remap.outputDuration)
    }
}
