package com.rotalex.videostudio.core.engine.encode
import com.rotalex.videostudio.core.engine.segments.FrameRate
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LadderGeneratedTest {
    @Test fun ladderSource0_1080x1920() {
        val source = LadderSource(1080, 1920, FrameRate.FPS_30, 900L)
        val ladder = EncodeLadder.build(source)
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        for (spec in ladder) {
            assertEquals(0, spec.width % 2)
            assertEquals(0, spec.height % 2)
            assertTrue(spec.width <= 1080 && spec.height <= 1920)
            assertEquals(60, spec.profile.gopSize)
        }
        val estimates = LadderEstimation.estimateLadder(source, ladder)
        assertEquals(4, estimates.size)
        assertTrue(estimates.all { it.totalBytes > 0L && it.estimatedEncodeSeconds > 0.0 })
        val plan = LadderPlanner.plan(source, secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, plan.recommended)
    }

    @Test fun ladderSource1_720x1280() {
        val source = LadderSource(720, 1280, FrameRate.FPS_30, 900L)
        val ladder = EncodeLadder.build(source)
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        for (spec in ladder) {
            assertEquals(0, spec.width % 2)
            assertEquals(0, spec.height % 2)
            assertTrue(spec.width <= 720 && spec.height <= 1280)
            assertEquals(60, spec.profile.gopSize)
        }
        val estimates = LadderEstimation.estimateLadder(source, ladder)
        assertEquals(4, estimates.size)
        assertTrue(estimates.all { it.totalBytes > 0L && it.estimatedEncodeSeconds > 0.0 })
        val plan = LadderPlanner.plan(source, secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, plan.recommended)
    }

    @Test fun ladderSource2_1920x1080() {
        val source = LadderSource(1920, 1080, FrameRate.FPS_30, 900L)
        val ladder = EncodeLadder.build(source)
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        for (spec in ladder) {
            assertEquals(0, spec.width % 2)
            assertEquals(0, spec.height % 2)
            assertTrue(spec.width <= 1920 && spec.height <= 1080)
            assertEquals(60, spec.profile.gopSize)
        }
        val estimates = LadderEstimation.estimateLadder(source, ladder)
        assertEquals(4, estimates.size)
        assertTrue(estimates.all { it.totalBytes > 0L && it.estimatedEncodeSeconds > 0.0 })
        val plan = LadderPlanner.plan(source, secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, plan.recommended)
    }

    @Test fun ladderSource3_3840x2160() {
        val source = LadderSource(3840, 2160, FrameRate.FPS_30, 900L)
        val ladder = EncodeLadder.build(source)
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        for (spec in ladder) {
            assertEquals(0, spec.width % 2)
            assertEquals(0, spec.height % 2)
            assertTrue(spec.width <= 3840 && spec.height <= 2160)
            assertEquals(60, spec.profile.gopSize)
        }
        val estimates = LadderEstimation.estimateLadder(source, ladder)
        assertEquals(4, estimates.size)
        assertTrue(estimates.all { it.totalBytes > 0L && it.estimatedEncodeSeconds > 0.0 })
        val plan = LadderPlanner.plan(source, secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, plan.recommended)
    }

    @Test fun ladderSource4_1080x1080() {
        val source = LadderSource(1080, 1080, FrameRate.FPS_30, 900L)
        val ladder = EncodeLadder.build(source)
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        for (spec in ladder) {
            assertEquals(0, spec.width % 2)
            assertEquals(0, spec.height % 2)
            assertTrue(spec.width <= 1080 && spec.height <= 1080)
            assertEquals(60, spec.profile.gopSize)
        }
        val estimates = LadderEstimation.estimateLadder(source, ladder)
        assertEquals(4, estimates.size)
        assertTrue(estimates.all { it.totalBytes > 0L && it.estimatedEncodeSeconds > 0.0 })
        val plan = LadderPlanner.plan(source, secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, plan.recommended)
    }

    @Test fun ladderSource5_1080x1350() {
        val source = LadderSource(1080, 1350, FrameRate.FPS_30, 900L)
        val ladder = EncodeLadder.build(source)
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        for (spec in ladder) {
            assertEquals(0, spec.width % 2)
            assertEquals(0, spec.height % 2)
            assertTrue(spec.width <= 1080 && spec.height <= 1350)
            assertEquals(60, spec.profile.gopSize)
        }
        val estimates = LadderEstimation.estimateLadder(source, ladder)
        assertEquals(4, estimates.size)
        assertTrue(estimates.all { it.totalBytes > 0L && it.estimatedEncodeSeconds > 0.0 })
        val plan = LadderPlanner.plan(source, secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, plan.recommended)
    }

    @Test fun ladderSource6_640x360() {
        val source = LadderSource(640, 360, FrameRate.FPS_30, 900L)
        val ladder = EncodeLadder.build(source)
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        for (spec in ladder) {
            assertEquals(0, spec.width % 2)
            assertEquals(0, spec.height % 2)
            assertTrue(spec.width <= 640 && spec.height <= 360)
            assertEquals(60, spec.profile.gopSize)
        }
        val estimates = LadderEstimation.estimateLadder(source, ladder)
        assertEquals(4, estimates.size)
        assertTrue(estimates.all { it.totalBytes > 0L && it.estimatedEncodeSeconds > 0.0 })
        val plan = LadderPlanner.plan(source, secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, plan.recommended)
    }

    @Test fun ladderSource7_2560x1440() {
        val source = LadderSource(2560, 1440, FrameRate.FPS_30, 900L)
        val ladder = EncodeLadder.build(source)
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        for (spec in ladder) {
            assertEquals(0, spec.width % 2)
            assertEquals(0, spec.height % 2)
            assertTrue(spec.width <= 2560 && spec.height <= 1440)
            assertEquals(60, spec.profile.gopSize)
        }
        val estimates = LadderEstimation.estimateLadder(source, ladder)
        assertEquals(4, estimates.size)
        assertTrue(estimates.all { it.totalBytes > 0L && it.estimatedEncodeSeconds > 0.0 })
        val plan = LadderPlanner.plan(source, secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, plan.recommended)
    }

    @Test fun scaledDimensionEvenness() {
        for (value in listOf(1079, 1080, 1919, 1920, 721, 719)) {
            for (divisor in 1..4) {
                val scaled = EncodeLadder.scaledDimension(value, divisor)
                assertEquals(0, scaled % 2)
                assertTrue(scaled >= 2)
            }
        }
    }

    @Test fun budgetChoice() {
        val source = LadderSource(1080, 1920, FrameRate.FPS_30, 900L)
        val estimates = LadderEstimation.estimateLadder(source, EncodeLadder.build(source))
        assertNull(LadderEstimation.highestRungWithinBudget(estimates, 1L, 0.001))
        val generous = LadderEstimation.highestRungWithinBudget(estimates, Long.MAX_VALUE / 4, 100000.0)
        assertEquals(LadderRung.MASTER, generous?.rung)
    }
}
