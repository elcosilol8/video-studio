package com.rotalex.videostudio.core.engine.engine2.encode

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.Canvas
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EncodeTest {
    private fun segment(
        index: Int,
        start: Long,
        frames: Long = 120,
    ): EncodeSegment =
        EncodeSegment(
            index,
            FrameRange(start, start + frames),
            EncodeProfile.H264_REEL,
            Canvas.VERTICAL_1080,
            Density.X1,
            FrameRate.FPS_30,
        )

    @Test
    fun profileValidation() {
        assertTrue(EncodeProfile.H264_REEL.validate().isEmpty())
        val bad = EncodeProfile.H264_REEL.copy(gopFrames = 0, targetBitrateKbps = 1)
        assertTrue(bad.validate().isNotEmpty())
        val registry = EncodeProfileRegistry()
        assertTrue(registry.get("h264-reel-v1") != null)
        // Same identity, different params: refused.
        val conflict = registry.register(EncodeProfile.H264_REEL.copy(targetBitrateKbps = 9999))
        assertFalse(conflict.isOk)
    }

    @Test
    fun segmentPlannerKeyframeAligned() {
        val segments =
            SegmentPlanner.plan(
                FrameRange(0, 1800),
                EncodeProfile.H264_REEL,
                Canvas.VERTICAL_1080,
                Density.X1,
                FrameRate.FPS_30,
                targetSegmentFrames = 100,
            )
        assertEquals(emptyList<String>(), SegmentPlanner.validate(segments, FrameRange(0, 1800)))
        assertTrue(segments.all { it.keyframeAligned })
        assertEquals(1800L, segments.sumOf { it.frames })
    }

    @Test
    fun bitrateLadderMonotonicAndPick() {
        val ladder = BitrateLadder.verticalReelLadder()
        assertEquals(emptyList<String>(), BitrateLadder.validate(ladder))
        val picked = BitrateLadder.pick(ladder, Density.X1, 60_000, maxBytes = 200_000_000)
        assertEquals("1080p", picked?.label)
        val cheap = BitrateLadder.pick(ladder, Density.X2, 60_000, maxBytes = 10_000_000)
        assertTrue(cheap == null || cheap.profile.estimatedBytes(60_000) <= 10_000_000)
    }

    @Test
    fun poolAssignsBoundedAndFairPerAccount() {
        val pool = EncodePool(EncodePoolConfig(workers = 2, maxQueued = 10, maxInFlightPerAccount = 1))
        val a = AccountId("cuenta-a")
        val b = AccountId("cuenta-b")
        pool.submit(a, segment(0, 0), LogicalTime(0))
        pool.submit(a, segment(1, 120), LogicalTime(0))
        pool.submit(b, segment(2, 240), LogicalTime(0))
        val assignments = pool.assign(LogicalTime(0))
        // One per account despite 2 workers and 2 queued from A.
        assertEquals(2, assignments.size)
        assertEquals(setOf(a, b), assignments.map { it.task.account }.toSet())
        val first = assignments.first()
        assertTrue(pool.complete(first.task.id, 1_000_000, LogicalTime(5000)).isOk)
        val next = pool.assign(LogicalTime(5000))
        assertEquals(1, next.size)
    }

    @Test
    fun poolBackpressureAndRetry() {
        val pool =
            EncodePool(
                EncodePoolConfig(workers = 1, maxQueued = 1, maxInFlightPerAccount = 1, maxAttempts = 2),
            )
        val a = AccountId("cuenta-a")
        val task = pool.submit(a, segment(0, 0), LogicalTime(0)).valueOrNull()!!
        assertFalse(pool.submit(a, segment(1, 120), LogicalTime(0)).isOk)
        pool.assign(LogicalTime(0))
        pool.fail(task.id, "encoder died", LogicalTime(100))
        assertEquals(EncodeTaskState.RETRY_WAIT, pool.task(task.id)?.state)
        assertTrue(pool.assign(LogicalTime(200)).isEmpty())
        val retried = pool.assign(LogicalTime(60_000))
        assertEquals(1, retried.size)
        pool.fail(task.id, "died again", LogicalTime(61_000))
        assertEquals(EncodeTaskState.FAILED, pool.task(task.id)?.state)
    }

    @Test
    fun poolDrainAndStop() {
        val pool = EncodePool(EncodePoolConfig(workers = 1, maxQueued = 10, maxInFlightPerAccount = 1))
        val a = AccountId("cuenta-a")
        val task = pool.submit(a, segment(0, 0), LogicalTime(0)).valueOrNull()!!
        pool.drain()
        assertFalse(pool.submit(a, segment(1, 120), LogicalTime(0)).isOk)
        assertFalse(pool.stop(LogicalTime(0)).isOk)
        pool.assign(LogicalTime(0))
        pool.complete(task.id, 100, LogicalTime(1000))
        assertTrue(pool.isIdle())
        assertTrue(pool.stop(LogicalTime(1000)).isOk)
        assertEquals(PoolState.STOPPED, pool.state())
    }

    @Test
    fun concatStreamCopyWhenUniform() {
        val outputs =
            listOf(
                SegmentOutput(segment(0, 0), 1000, 120, true, "digest-a"),
                SegmentOutput(segment(1, 120), 1000, 120, true, "digest-a"),
            )
        val plan = ConcatPlanner.plan(outputs, FrameRange(0, 240)).valueOrNull()!!
        assertEquals(ConcatStrategy.STREAM_COPY, plan.strategy)
        assertEquals(240L, plan.totalFrames)
    }

    @Test
    fun concatReencodeWhenMixedOrNonKeyframe() {
        val mixed =
            listOf(
                SegmentOutput(segment(0, 0), 1000, 120, true, "digest-a"),
                SegmentOutput(segment(1, 120), 1000, 120, true, "digest-b"),
            )
        assertEquals(
            ConcatStrategy.REENCODE,
            ConcatPlanner.plan(mixed, FrameRange(0, 240)).valueOrNull()?.strategy,
        )
        val nonKeyframe =
            listOf(
                SegmentOutput(segment(0, 0), 1000, 120, true, "digest-a"),
                SegmentOutput(segment(1, 120), 1000, 120, false, "digest-a"),
            )
        assertEquals(
            ConcatStrategy.REENCODE,
            ConcatPlanner.plan(nonKeyframe, FrameRange(0, 240)).valueOrNull()?.strategy,
        )
    }

    @Test
    fun concatRejectsGapsAndShortSegments() {
        val gap =
            listOf(
                SegmentOutput(segment(0, 0), 1000, 120, true, "d"),
                SegmentOutput(segment(1, 240), 1000, 120, true, "d"),
            )
        assertFalse(ConcatPlanner.plan(gap, FrameRange(0, 360)).isOk)
        val short = listOf(SegmentOutput(segment(0, 0), 1000, 119, true, "d"))
        assertFalse(ConcatPlanner.plan(short, FrameRange(0, 120)).isOk)
    }

    @Test
    fun outputVerificationGate() {
        val expectation = OutputVerifier.reelExpectation(frames = 1800, durationMillis = 60_000)
        val good =
            OutputProbe(
                frames = 1800,
                durationMillis = 60_050,
                width = 1080,
                height = 1920,
                loudness = Loudness(-14.2, -1.5, 8.0),
                hasAudio = true,
                hasVideo = true,
                fileBytes = 90_000_000,
            )
        assertTrue(OutputVerifier.verify(expectation, good).ok)
        val loud = good.copy(loudness = Loudness(-8.0, -0.2, 8.0))
        val loudResult = OutputVerifier.verify(expectation, loud)
        assertFalse(loudResult.ok)
        assertTrue(loudResult.problems.any { it.contains("loudness") })
        assertTrue(loudResult.problems.any { it.contains("true peak") })
        val short = good.copy(frames = 1700)
        assertFalse(OutputVerifier.verify(expectation, short).ok)
    }

    @Test
    fun thumbnailPlanning() {
        val candidates =
            (0 until 100).map { i ->
                FrameStats(
                    frame = i * 18L,
                    meanLuma = if (i == 0) 0.01 else 0.55,
                    lumaVariance = 0.1,
                    sharpness = if (i == 50) 1.0 else 0.5,
                )
            }
        val cover = ThumbnailPlanner.pickCover(candidates)
        assertEquals(50 * 18L, cover?.frame)
        val previews = ThumbnailPlanner.pickPreviews(candidates, 5, 1800)
        assertEquals(5, previews.size)
        val sheet = ThumbnailPlanner.planSpriteSheet(1800, 60, Canvas.VERTICAL_1080, Density.of(1, 4))
        assertEquals(30, sheet.frames.size)
        assertEquals(270, sheet.thumbWidth)
        assertEquals(0L, sheet.frameAtPosition(0.0))
        assertTrue(sheet.frameAtPosition(1.0) > 0)
        val crop = ThumbnailPlanner.gridCrop(Canvas.VERTICAL_1080)
        assertEquals(1080, crop[2])
        assertEquals(1440, crop[3])
    }

    @Test
    fun fakeExecutorRetries() {
        val executor = FakeEncodeExecutor(failFirstAttempts = mapOf(0 to 1))
        assertFalse(executor.encode(segment(0, 0)).isOk)
        assertTrue(executor.encode(segment(0, 0)).isOk)
        assertTrue(executor.encode(segment(1, 120)).isOk)
    }
}
