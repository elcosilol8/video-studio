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

class EncodeEdgeTest {
    @Test
    fun dimensionFitEvenAndAspect() {
        val fitted = DimensionFit.fitWithin(Canvas(1920, 1080), 1280, 1280)
        assertEquals(1280, fitted.width)
        assertEquals(720, fitted.height)
        assertTrue(fitted.width % 2 == 0 && fitted.height % 2 == 0)
        val unchanged = DimensionFit.fitWithin(Canvas(640, 480), 1280, 1280)
        assertEquals(Canvas(640, 480), unchanged)
    }

    @Test
    fun profileEstimatedBytes() {
        val reel = EncodeProfile.H264_REEL
        val bytes60s = reel.estimatedBytes(60_000)
        // (12000+192) kbps * 60s / 8 ≈ 91 MB.
        assertTrue(bytes60s in 85_000_000..97_000_000, "bytes=$bytes60s")
        assertTrue(EncodeProfile.H264_DRAFT.estimatedBytes(60_000) < bytes60s)
    }

    @Test
    fun poolMetricsAndCancel() {
        val pool = EncodePool(EncodePoolConfig(workers = 2, maxQueued = 10, maxInFlightPerAccount = 2))
        val account = AccountId("cuenta-a")

        fun segment(index: Int) =
            EncodeSegment(
                index,
                FrameRange(index * 120L, index * 120L + 120),
                EncodeProfile.H264_REEL,
                Canvas.VERTICAL_1080,
                Density.X1,
                FrameRate.FPS_30,
            )
        val t1 = pool.submit(account, segment(0), LogicalTime(0)).valueOrNull()!!
        val t2 = pool.submit(account, segment(1), LogicalTime(0)).valueOrNull()!!
        val assignments = pool.assign(LogicalTime(0))
        assertEquals(2, assignments.size)
        pool.complete(t1.id, 500_000, LogicalTime(4000))
        pool.cancel(t2.id, LogicalTime(4000))
        val metrics = pool.metrics()
        assertEquals(500_000L, metrics.totalOutputBytes)
        assertEquals(1, metrics.tasksByState["DONE"])
        assertEquals(1, metrics.tasksByState["CANCELLED"])
        assertTrue(metrics.totalBusyMillis > 0)
        assertTrue(pool.isIdle())
    }

    @Test
    fun segmentDurationAndPixels() {
        val segment =
            EncodeSegment(
                0,
                FrameRange(0, 1800),
                EncodeProfile.H264_REEL,
                Canvas.VERTICAL_1080,
                Density.X2,
                FrameRate.FPS_30,
            )
        assertEquals(60_000L, segment.durationMillis)
        assertEquals(2160, segment.pixelWidth)
        assertEquals(3840, segment.pixelHeight)
        assertTrue(segment.keyframeAligned)
        val unaligned = segment.copy(range = FrameRange(30, 90))
        assertFalse(unaligned.keyframeAligned)
    }

    @Test
    fun coverRenditionsAndGridCrop() {
        val renditions = ThumbnailPlanner.coverRenditions(Canvas.VERTICAL_1080)
        assertEquals(1080 to 1920, renditions.first { it.first == "full" }.second)
        assertEquals(540 to 960, renditions.first { it.first == "half" }.second)
        val sheet = ThumbnailPlanner.planSpriteSheet(3600, 120, Canvas.VERTICAL_1080, Density.of(1, 4), columns = 6)
        assertEquals(30, sheet.frames.size)
        assertEquals(5, sheet.rows)
        val uv = sheet.uvOf(0)
        assertEquals(0.0, uv[0], 1e-9)
        assertEquals(1.0 / 6, uv[2], 1e-9)
    }

    @Test
    fun audioDuckingMergesCloseRegions() {
        val music = AudioTrackPlan("music", TrackRole.MUSIC, 0, 60_000, -20.0, -3.0)
        // Two voice regions 200ms apart (< release 300ms) merge into one duck.
        val envelope =
            AudioPlanner.duckingEnvelope(
                music,
                listOf(10_000L..15_000L, 15_200L..20_000L),
            )
        assertEquals(-12.0, AudioPlanner.gainAt(envelope, 15_100), 1e-9)
        // No voice: flat envelope.
        val flat = AudioPlanner.duckingEnvelope(music, emptyList())
        assertEquals(0.0, AudioPlanner.gainAt(flat, 30_000), 1e-9)
    }
}
