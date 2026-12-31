package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AccessibilityTrendTest {
    private fun strobeFrames(
        count: Int,
        periodFrames: Int,
    ): List<FrameSummary> =
        (0 until count).map { i ->
            val bright = (i / periodFrames) % 2 == 0
            FrameSummary(
                index = i,
                timeMs = i * 33L,
                meanLuma = if (bright) 240.0 else 20.0,
                minLuma = 0,
                maxLuma = 255,
                perceptualHash = i.toLong(),
                contentHash = i.toLong() * 7,
            )
        }

    @Test
    fun strobeFailsFlashCheck() {
        // Toggle every 2 frames at 30fps => ~7.5 flashes/second.
        val frames = strobeFrames(90, periodFrames = 2)
        val flashes = FlashQa.generalFlashes(frames)
        assertTrue(flashes.isNotEmpty())
        assertTrue(FlashQa.maxFlashesPerSecond(flashes) > 3)
        assertEquals(QaVerdict.FAIL, FlashQa.flashCheck(frames).verdict)
    }

    @Test
    fun gentleContentPassesFlashCheck() {
        val frames =
            (0 until 90).map { i ->
                FrameSummary(i, i * 33L, 100.0 + i * 0.5, 0, 255, i.toLong(), i.toLong())
            }
        assertEquals(QaVerdict.PASS, FlashQa.flashCheck(frames).verdict)
    }

    @Test
    fun redFlashDetected() {
        val red = ArgbFrame.solid(32, 32, ArgbFrame.packArgb(255, 255, 0, 0))
        val dark = ArgbFrame.solid(32, 32, ArgbFrame.packArgb(255, 10, 10, 10))
        val frames = (0 until 30).map { if ((it / 2) % 2 == 0) red else dark }
        val times = (0 until 30).map { it * 33L }
        assertEquals(QaVerdict.FAIL, FlashQa.redFlashCheck(frames, times).verdict)
        val calm = List(30) { dark }
        assertEquals(QaVerdict.PASS, FlashQa.redFlashCheck(calm, times).verdict)
    }

    @Test
    fun motionLoadWarnsOnSustainedChaos() {
        val calm = SyntheticFrames.movingBoxSequence(64, 64, 20)
        assertEquals(QaVerdict.PASS, MotionLoadQa.motionLoadCheck(calm).verdict)
        val chaotic =
            (0 until 120).map { i ->
                SyntheticFrames.noise(64, 64, seed = i.toLong())
            }
        val load = MotionLoadQa.analyse(chaotic)
        assertTrue(load.sustainedHighMotionMs > 3000, "load $load")
        assertEquals(QaVerdict.WARN, MotionLoadQa.motionLoadCheck(chaotic).verdict)
    }

    @Test
    fun textSizeChecks() {
        // 54px captions on a 1080-wide frame: cap-height ~2.5mm.
        assertEquals(QaVerdict.PASS, TextSizeQa.captionSizeCheck(54.0).verdict)
        assertEquals(QaVerdict.FAIL, TextSizeQa.captionSizeCheck(20.0).verdict)
        assertTrue(TextSizeQa.capHeightMm(54.0, 1080) > 2.0)
        assertEquals(QaVerdict.PASS, TextSizeQa.touchTargetCheck(160, 160).verdict)
        assertEquals(QaVerdict.FAIL, TextSizeQa.touchTargetCheck(60, 60).verdict)
    }

    @Test
    fun linearRegressionRecoversSlope() {
        val points = (0..10).map { it.toDouble() to (2.0 * it + 1.0) }
        val trend = TrendAnalysis.linearRegression(points)
        assertEquals(2.0, trend.slopePerUnit, 1e-9)
        assertEquals(1.0, trend.intercept, 1e-9)
        assertEquals(1.0, trend.rSquared, 1e-9)
        assertEquals(2.0, TrendAnalysis.theilSenSlope(points), 1e-9)
    }

    @Test
    fun theilSenIgnoresOutlier() {
        val points =
            (0..10).map { it.toDouble() to it.toDouble() } +
                listOf(5.0 to 1000.0)
        val robust = TrendAnalysis.theilSenSlope(points)
        assertTrue(kotlin.math.abs(robust - 1.0) < 0.3, "robust slope $robust")
    }

    @Test
    fun creepCheckCatchesSlowRegression() {
        val weekMs = 7L * 24 * 3600 * 1000
        val creeping =
            (0 until 12).map { week ->
                TimePoint(week * weekMs, 10.0 * Math.pow(1.05, week.toDouble()))
            }
        assertEquals(
            QaVerdict.FAIL,
            TrendAnalysis.creepCheck("creep", "frame time creep", creeping).verdict,
        )
        val stable = (0 until 12).map { week -> TimePoint(week * weekMs, 10.0) }
        assertEquals(
            QaVerdict.PASS,
            TrendAnalysis.creepCheck("creep", "frame time creep", stable).verdict,
        )
        val forecast = TrendAnalysis.weeksUntilCeiling(creeping, ceiling = 20.0)
        assertNotNull(forecast)
        assertTrue(forecast!! in 0.0..20.0, "forecast $forecast")
        assertNull(TrendAnalysis.weeksUntilCeiling(stable, ceiling = 20.0))
    }

    @Test
    fun changepointFound() {
        val rng = Xoshiro256StarStar(6L)
        val values =
            DoubleArray(100) { i ->
                (if (i < 60) 10.0 else 16.0) + rng.nextDouble() - 0.5
            }
        val changepoint = TrendAnalysis.changepoint(values)
        assertNotNull(changepoint)
        assertTrue(
            changepoint!!.index in 55..65,
            "changepoint at ${changepoint.index}",
        )
        assertTrue(changepoint.meanAfter > changepoint.meanBefore)
        val flat = DoubleArray(100) { 10.0 + rng.nextDouble() - 0.5 }
        assertNull(TrendAnalysis.changepoint(flat, minEffect = 2.0))
    }

    @Test
    fun baselineStoreRoundTripAndCompare() {
        val store = BaselineStore()
        store.record(
            BaselineStore.Baseline(
                "frame-time",
                DoubleArray(20) { 10.0 + it * 0.01 },
                recordedAtEpochMs = 1000,
                commitSha = "abc123",
                machineClass = "ci-linux",
            ),
        )
        val parsed = BaselineStore.parse(store.serialize())
        assertEquals(listOf("frame-time"), parsed.names())
        assertEquals(
            QaVerdict.PASS,
            parsed.compare("frame-time", DoubleArray(20) { 10.0 + it * 0.01 }).verdict,
        )
        assertEquals(
            QaVerdict.FAIL,
            parsed.compare("frame-time", DoubleArray(20) { 15.0 }).verdict,
        )
        assertEquals(
            QaVerdict.SKIPPED,
            parsed.compare("missing", DoubleArray(5) { 1.0 }).verdict,
        )
    }

    @Test
    fun batchExporterFlushAndBackpressure() {
        val exporter = BatchExporter<String>(maxQueueSize = 5, maxBatchSize = 2, flushIntervalMs = 1000)
        repeat(5) { assertTrue(exporter.offer("item-$it")) }
        assertTrue(!exporter.offer("overflow"))
        assertEquals(1L, exporter.droppedCount())
        val received = mutableListOf<String>()
        val exported =
            exporter.drain(nowEpochMs = 0) { batch ->
                received += batch
                true
            }
        assertEquals(5, exported)
        assertEquals(5, received.size)
        assertEquals(0, exporter.queued)
    }

    @Test
    fun batchExporterRetriesWithBackoffThenDrops() {
        val exporter =
            BatchExporter<String>(
                maxQueueSize = 10,
                maxBatchSize = 10,
                flushIntervalMs = 1000,
                maxRetries = 2,
            )
        exporter.offer("a")
        var attempts = 0
        val failing: (List<String>) -> Boolean = {
            attempts++
            false
        }
        assertEquals(0, exporter.flush(nowEpochMs = 0, transport = failing))
        assertEquals(1, exporter.queued)
        assertTrue(exporter.nextRetryAt() > 0)
        // Too early: no attempt.
        assertEquals(0, exporter.flush(nowEpochMs = 100, transport = failing))
        assertEquals(1, attempts)
        // After backoff, retry; third consecutive failure drops the batch.
        exporter.flush(nowEpochMs = exporter.nextRetryAt(), transport = failing)
        exporter.flush(nowEpochMs = exporter.nextRetryAt(), transport = failing)
        assertEquals(0, exporter.queued)
        assertEquals(1L, exporter.droppedCount())
        assertEquals(3L, exporter.failedBatchCount())
    }

    @Test
    fun batchExporterRecoversAfterTransientFailure() {
        val exporter = BatchExporter<Int>(maxBatchSize = 10)
        repeat(3) { exporter.offer(it) }
        var calls = 0
        val flaky: (List<Int>) -> Boolean = {
            calls++
            calls >= 2
        }
        assertEquals(0, exporter.flush(0, flaky))
        assertEquals(3, exporter.flush(exporter.nextRetryAt(), flaky))
        assertEquals(3L, exporter.exportedCount())
    }
}
