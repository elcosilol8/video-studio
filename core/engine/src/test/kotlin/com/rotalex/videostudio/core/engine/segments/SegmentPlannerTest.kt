package com.rotalex.videostudio.core.engine.segments
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SegmentPlannerTest {
    @Test fun planInvariant0() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(0L, FrameRate.FPS_30, config)
        assertEquals(0L, plan.totalFrames)
        assertEquals(0L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(0L, cursor)
    }

    @Test fun planInvariant1() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(1L, FrameRate.FPS_30, config)
        assertEquals(1L, plan.totalFrames)
        assertEquals(1L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(1L, cursor)
    }

    @Test fun planInvariant2() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(59L, FrameRate.FPS_30, config)
        assertEquals(59L, plan.totalFrames)
        assertEquals(59L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(59L, cursor)
    }

    @Test fun planInvariant3() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(60L, FrameRate.FPS_30, config)
        assertEquals(60L, plan.totalFrames)
        assertEquals(60L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(60L, cursor)
    }

    @Test fun planInvariant4() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(61L, FrameRate.FPS_30, config)
        assertEquals(61L, plan.totalFrames)
        assertEquals(61L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(61L, cursor)
    }

    @Test fun planInvariant5() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(300L, FrameRate.FPS_30, config)
        assertEquals(300L, plan.totalFrames)
        assertEquals(300L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(300L, cursor)
    }

    @Test fun planInvariant6() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(301L, FrameRate.FPS_30, config)
        assertEquals(301L, plan.totalFrames)
        assertEquals(301L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(301L, cursor)
    }

    @Test fun planInvariant7() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30, config)
        assertEquals(1800L, plan.totalFrames)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(1800L, cursor)
    }

    @Test fun planInvariant8() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(1801L, FrameRate.FPS_30, config)
        assertEquals(1801L, plan.totalFrames)
        assertEquals(1801L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(1801L, cursor)
    }

    @Test fun planInvariant9() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(3600L, FrameRate.FPS_30, config)
        assertEquals(3600L, plan.totalFrames)
        assertEquals(3600L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(3600L, cursor)
    }

    @Test fun planInvariant10() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 10, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(7200L, FrameRate.FPS_30, config)
        assertEquals(7200L, plan.totalFrames)
        assertEquals(7200L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(7200L, cursor)
    }

    @Test fun planInvariant11() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 3, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_30, config)
        assertEquals(900L, plan.totalFrames)
        assertEquals(900L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(900L, cursor)
    }

    @Test fun planInvariant12() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(12345L, FrameRate.FPS_30, config)
        assertEquals(12345L, plan.totalFrames)
        assertEquals(12345L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(12345L, cursor)
    }

    @Test fun planInvariant13() {
        val config = SegmentPlannerConfig(gopSize = 30, gopsPerSegment = 5, minSegmentFrames = 30L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(600L, FrameRate.FPS_30, config)
        assertEquals(600L, plan.totalFrames)
        assertEquals(600L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(600L, cursor)
    }

    @Test fun planInvariant14() {
        val config = SegmentPlannerConfig(gopSize = 120, gopsPerSegment = 2, minSegmentFrames = 120L, maxSegmentFrames = 3600L)
        val plan = SegmentPlanner.plan(600L, FrameRate.FPS_30, config)
        assertEquals(600L, plan.totalFrames)
        assertEquals(600L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(600L, cursor)
    }

    @Test fun planInvariant15() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(100000L, FrameRate.FPS_30, config)
        assertEquals(100000L, plan.totalFrames)
        assertEquals(100000L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(100000L, cursor)
    }

    @Test fun planInvariant16() {
        val config = SegmentPlannerConfig(gopSize = 60, gopsPerSegment = 5, minSegmentFrames = 60L, maxSegmentFrames = 1800L)
        val plan = SegmentPlanner.plan(2700L, FrameRate.FPS_30, config)
        assertEquals(2700L, plan.totalFrames)
        assertEquals(2700L, plan.segments.sumOf { it.frameCount })
        var cursor = 0L
        for (segment in plan.segments) {
            assertEquals(cursor, segment.range.startFrame)
            assertTrue(segment.frameCount > 0L)
            cursor = segment.range.endFrameExclusive
        }
        assertEquals(2700L, cursor)
    }

    @Test fun defaultGopIs60() {
        assertEquals(60, SegmentPlannerConfig.DEFAULT_GOP_SIZE)
    }

    @Test fun alignFunctions() {
        assertEquals(120L, SegmentPlanner.alignUp(61L, 60))
        assertEquals(60L, SegmentPlanner.alignUp(60L, 60))
        assertEquals(60L, SegmentPlanner.alignDown(119L, 60))
        assertEquals(120L, SegmentPlanner.alignNearest(95L, 60))
        assertEquals(60L, SegmentPlanner.alignNearest(85L, 60))
    }

    @Test fun sceneCutSnapsToGopGrid() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30, sceneCuts = listOf(305L))
        assertTrue(plan.segments.any { it.range.startFrame == 300L })
        assertTrue(plan.isFullyGopAligned())
    }

    @Test fun segmentAtFindsContainingSegment() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        assertEquals(0, plan.segmentAt(0L)?.index)
        assertEquals(plan.segments.last().index, plan.segmentAt(1799L)?.index)
        assertNull(plan.segmentAt(1800L))
        assertNull(plan.segmentAt(-1L))
    }

    @Test fun splitAndMergeRoundTrip() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val split = SegmentPlanner.splitSegment(plan, 0, 150L)
        assertNotNull(split)
        assertEquals(plan.segments.size + 1, split!!.segments.size)
        val merged = SegmentPlanner.mergeSegments(split, 0, 2)
        assertEquals(plan.segments.size, merged.segments.size)
        assertEquals(1800L, merged.totalFrames)
    }

    @Test fun replanTailKeepsHeadBoundaries() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val replanned = SegmentPlanner.replanTail(plan, 3600L, 900L)
        assertEquals(3600L, replanned.totalFrames)
        assertEquals(plan.segments[0].range, replanned.segments[0].range)
        assertEquals(plan.segments[1].range, replanned.segments[1].range)
    }

    @Test fun frameRateMath() {
        assertEquals(1_000_000L, FrameRate.FPS_30.microsForFrames(30L))
        assertEquals(30L, FrameRate.FPS_30.frameAtMicros(1_000_000L))
        assertEquals(2_000_000L, FrameRate.FPS_60.microsForFrames(120L))
    }

    @Test fun frameRangeOps() {
        val a = FrameRange(0L, 300L)
        val b = FrameRange(300L, 600L)
        assertFalse(a.overlaps(b))
        assertEquals(FrameRange(0L, 600L), a.union(b))
        assertEquals(FrameRange(150L, 300L), a.intersect(FrameRange(150L, 450L)))
        assertNull(a.intersect(b))
        assertTrue(a.contains(299L))
        assertFalse(a.contains(300L))
    }
}
