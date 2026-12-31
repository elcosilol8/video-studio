package com.rotalex.videostudio.core.engine.video

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FrameIndexTest {
    @Test
    fun `rational arithmetic and normalization`() {
        assertEquals(Rational(1, 2), Rational(2, 4).normalized())
        assertEquals(Rational(1, 2), Rational(-1, -2).normalized())
        assertEquals(Rational(-1, 2), Rational(1, -2).normalized())
        assertEquals(
            Rational(5, 6),
            Rational(1, 2) + Rational(1, 3),
        )
        assertEquals(
            Rational(1, 6),
            Rational(1, 2) - Rational(1, 3),
        )
        assertEquals(
            Rational(1, 6),
            Rational(1, 2) * Rational(1, 3),
        )
        assertEquals(
            Rational(3, 2),
            Rational(1, 2) / Rational(1, 3),
        )
        assertTrue(Rational(1, 3) < Rational(1, 2))
        assertEquals(0.5, Rational(1, 2).toDouble(), 1e-12)
        assertEquals(333L, Rational(1, 3).toMillisRounded())
    }

    @Test
    fun `rational parse`() {
        assertEquals(Rational(30000, 1001), Rational.parse("30000/1001"))
        assertEquals(Rational(2997, 100), Rational.parse("29.97"))
        assertEquals(Rational(24, 1), Rational.parse("24"))
        assertEquals(Rational(-1, 2), Rational.parse("-0.5"))
    }

    @Test
    fun `rational floor and ceil`() {
        assertEquals(3L, Rational(7, 2).floorToLong())
        assertEquals(4L, Rational(7, 2).ceilToLong())
        assertEquals(-4L, Rational(-7, 2).floorToLong())
        assertEquals(-3L, Rational(-7, 2).ceilToLong())
        assertEquals(2L, Rational(4, 2).floorToLong())
    }

    @Test
    fun `frame rate time conversions are exact`() {
        val rate = FrameRate.FPS_29_97
        assertEquals(Rational(1001, 30000), rate.frameDuration)
        assertEquals(Rational.ZERO, rate.timeOfFrame(0))
        // Frame 30000 at 30000/1001 is exactly 1001 seconds.
        assertEquals(Rational(1001, 1), rate.timeOfFrame(30000))
        assertEquals(30000L, rate.frameAtTime(Rational(1001, 1)))
        assertTrue(rate.isNtsc)
        assertTrue(rate.usesDropFrame)
        assertFalse(FrameRate.FPS_30.usesDropFrame)
    }

    @Test
    fun `nearest standard rate`() {
        assertEquals(
            FrameRate.FPS_29_97,
            FrameRate.nearestStandard(29.97),
        )
        assertEquals(FrameRate.FPS_24, FrameRate.nearestStandard(24.0))
        assertNull(FrameRate.nearestStandard(17.0, tolerance = 0.02))
        assertEquals(
            FrameRate.FPS_23_976,
            FrameRate.approximate(23.976),
        )
    }

    @Test
    fun `constant rate index basics`() {
        val index = FrameIndex.constantRate(300, FrameRate.FPS_30, gopSize = 100)
        assertEquals(300L, index.frameCount)
        assertEquals(Rational(10, 1), index.duration)
        assertEquals(listOf(0L, 100L, 200L), index.keyFrameIndices())
        assertEquals(listOf(100, 100, 100), index.gopSizes())
        assertTrue(index.isConstantFrameRate())
        assertTrue(index.validate().isEmpty())
        assertEquals(30.0, index.meanFps(), 1e-9)
    }

    @Test
    fun `frame at time clamps and floors`() {
        val index = FrameIndex.constantRate(90, FrameRate.FPS_30)
        assertEquals(0L, index.frameAtTime(Rational(-5, 1))?.index)
        assertEquals(30L, index.frameAtTime(Rational(1, 1))?.index)
        // Just before 1s still frame 29.
        assertEquals(29L, index.frameAtTime(Rational(999, 1000))?.index)
        assertEquals(89L, index.frameAtTime(Rational(100, 1))?.index)
    }

    @Test
    fun `nearest frame`() {
        val index = FrameIndex.constantRate(90, FrameRate.FPS_30)
        // 1.01s is closer to frame 30 (1.0) than 31 (1.0333).
        assertEquals(30L, index.nearestFrame(Rational(101, 100))?.index)
        assertEquals(31L, index.nearestFrame(Rational(103, 100))?.index)
    }

    @Test
    fun `seek plan uses previous keyframe`() {
        val index = FrameIndex.constantRate(1000, FrameRate.FPS_30, gopSize = 250)
        val plan = index.seekPlan(300)!!
        assertEquals(250L, plan.keyFrameIndex)
        assertEquals(50L, plan.decodeForwardFrames)
        assertFalse(plan.isDirect)
        assertTrue(index.seekPlan(250)!!.isDirect)
        assertNull(index.seekPlan(1000))
        assertEquals(249L, index.maxDecodeForward())
        val atTime = index.seekPlanAtTime(Rational(10, 1))!!
        assertEquals(300L, atTime.targetIndex)
    }

    @Test
    fun `frames in range`() {
        val index = FrameIndex.constantRate(90, FrameRate.FPS_30)
        val frames = index.framesInRange(Rational(1, 1), Rational(2, 1))
        assertEquals(30, frames.size)
        assertEquals(30L, frames.first().index)
        assertEquals(59L, frames.last().index)
    }

    @Test
    fun `cfr plan duplicates when upconverting`() {
        val index = FrameIndex.constantRate(30, FrameRate.FPS_30)
        val plan = index.cfrPlan(FrameRate.FPS_60)
        assertEquals(60, plan.size)
        // Every other tick duplicates the previous source frame.
        assertEquals(30, plan.count { it.duplicated })
        assertEquals(0L, plan[0].sourceIndex)
        assertEquals(0L, plan[1].sourceIndex)
        assertEquals(1L, plan[2].sourceIndex)
        assertTrue(plan.all { it.droppedBefore == 0L })
    }

    @Test
    fun `cfr plan drops when downconverting`() {
        val index = FrameIndex.constantRate(60, FrameRate.FPS_60)
        val plan = index.cfrPlan(FrameRate.FPS_30)
        assertEquals(30, plan.size)
        assertEquals(0, plan.count { it.duplicated })
        assertTrue(plan.last().droppedBefore > 0)
        assertEquals(
            (0L until 60L step 2).toList(),
            plan.map { it.sourceIndex },
        )
    }

    @Test
    fun `vfr index from pts`() {
        val pts =
            listOf(
                Rational(0, 1),
                Rational(1, 30),
                Rational(3, 30),
                Rational(4, 30),
                Rational(10, 30),
            )
        val index = FrameIndex.fromPts(pts, FrameRate.FPS_30)
        assertFalse(index.isConstantFrameRate())
        assertEquals(2L, index.frameAtTime(Rational(3, 30))?.index)
        assertTrue(index.validate().any { it.contains("gap") })
    }

    @Test
    fun `validate flags missing keyframe`() {
        val index =
            FrameIndex(
                listOf(
                    FrameEntry(0, Rational.ZERO, Rational.ZERO, keyFrame = false),
                ),
                FrameRate.FPS_30,
            )
        assertTrue(index.validate().any { it.contains("keyframe") })
    }

    @Test
    fun `timecode non drop`() {
        val tc = Timecode.ofFrame(30 * 61 + 15, FrameRate.FPS_30)
        assertEquals("00:01:01:15", tc.toString())
        assertEquals(
            30L * 61 + 15,
            Timecode.toFrame(tc, FrameRate.FPS_30),
        )
        val parsed = Timecode.parse("01:02:03:04")
        assertEquals(1, parsed.hours)
        assertEquals(4, parsed.frames)
        assertFalse(parsed.dropFrame)
    }

    @Test
    fun `timecode drop frame round trips`() {
        val rate = FrameRate.FPS_29_97
        // Known: frame 1800 at 29.97 DF is 00:01:00;02.
        val tc = Timecode.ofFrame(1800, rate)
        assertEquals("00:01:00;02", tc.toString())
        assertEquals(1800L, Timecode.toFrame(tc, rate))
        for (frame in listOf(0L, 1L, 1799L, 1800L, 17982L, 107892L)) {
            val code = Timecode.ofFrame(frame, rate)
            assertEquals(frame, Timecode.toFrame(code, rate), "frame $frame")
        }
        // One hour of 29.97 DF is frame 107892 = 01:00:00;00.
        assertEquals(
            "01:00:00;00",
            Timecode.ofFrame(107892, rate).toString(),
        )
    }

    @Test
    fun `clamp frame index`() {
        assertEquals(0L, clampFrameIndex(-5, 100))
        assertEquals(99L, clampFrameIndex(500, 100))
        assertEquals(50L, clampFrameIndex(50, 100))
        assertEquals(0L, clampFrameIndex(5, 0))
    }

    @Test
    fun `entry at index binary search`() {
        val index = FrameIndex.constantRate(100, FrameRate.FPS_25)
        assertEquals(42L, index.entryAt(42)?.index)
        assertNull(index.entryAt(100))
        assertNull(index.entryAt(-1))
    }
}
