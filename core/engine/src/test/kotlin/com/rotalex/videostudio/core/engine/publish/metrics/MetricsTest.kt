package com.rotalex.videostudio.core.engine.publish.metrics

import com.rotalex.videostudio.core.engine.publish.core.EpochWindow
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class MetricsTest {
    private fun snapshot(
        postId: String = "post-1",
        at: Long = 1000,
        views: Double = 100.0,
        likes: Double = 10.0,
    ) = MetricSnapshot(
        platform = Platform.INSTAGRAM_REELS,
        remotePostId = postId,
        videoId = "video-1",
        accountId = "acc-1",
        observedAtEpochSecond = at,
        values = mapOf("views" to views, "likes" to likes, "completion_rate" to 0.5),
    )

    @Test
    fun `catalog covers the headline metrics`() {
        assertTrue(MetricCatalog.of("views") != null)
        assertTrue(MetricCatalog.of("completion_rate")?.unit == MetricUnit.RATIO)
        assertNull(MetricCatalog.of("nope"))
        assertTrue(MetricCatalog.all.size >= 40)
        assertFalse(MetricCatalog.require("skip_rate").higherIsBetter)
    }

    @Test
    fun `store ingestion is idempotent and repairs counters`() {
        val store = MetricStore()
        assertTrue(store.ingest(snapshot(at = 1000, views = 100.0)))
        assertFalse(store.ingest(snapshot(at = 1000, views = 100.0)))
        // Platform reports a lower cumulative count after a spam purge.
        assertTrue(store.ingest(snapshot(at = 2000, views = 90.0)))
        assertEquals(100.0, store.latestFor("post-1")?.value("views"))
        assertEquals(2, store.size)
        assertEquals(0.0, store.growth("post-1", "views", 1000, 2000))
        store.ingest(snapshot(at = 3000, views = 250.0))
        assertEquals(150.0, store.growth("post-1", "views", 1000, 3000))
    }

    @Test
    fun `series math deltas buckets and averages`() {
        val points =
            listOf(
                SeriesPoint(0, 100.0),
                SeriesPoint(10, 150.0),
                SeriesPoint(20, 210.0),
            )
        assertEquals(listOf(100.0, 50.0, 60.0), SeriesMath.deltas(points).map { it.value })
        val buckets = SeriesMath.bucketSum(points, EpochWindow(0, 30), 10)
        assertEquals(listOf(100.0, 150.0, 210.0), buckets.map { it.value })
        val moving = SeriesMath.movingAverage(points, 2)
        assertEquals(125.0, moving[1].value)
        val ewma = SeriesMath.ewma(points, 0.5)
        assertEquals(100.0, ewma[0].value)
        assertEquals(125.0, ewma[1].value)
        val interpolated =
            SeriesMath.interpolateZeros(
                listOf(SeriesPoint(0, 10.0), SeriesPoint(1, 0.0), SeriesPoint(2, 20.0)),
            )
        assertEquals(15.0, interpolated[1].value)
    }

    @Test
    fun `descriptive statistics`() {
        val values = listOf(1.0, 2.0, 3.0, 4.0, 100.0)
        assertEquals(22.0, Stats.mean(values))
        assertEquals(3.0, Stats.median(values))
        assertEquals(1.0, Stats.percentile(values, 0.0))
        assertEquals(100.0, Stats.percentile(values, 100.0))
        assertEquals(0.0, Stats.mean(emptyList()))
        assertTrue(Stats.stdDev(values) > 40.0)
        assertEquals(1.0, Stats.mad(values))
        assertEquals(1.0, Stats.correlation(values, values), 1e-9)
        assertEquals(2.0, Stats.linearSlope(listOf(0.0, 1.0, 2.0), listOf(1.0, 3.0, 5.0)), 1e-9)
    }

    @Test
    fun `significance tests behave`() {
        // Clearly different proportions.
        val significant = Stats.twoProportionPValue(10, 1000, 50, 1000)
        assertTrue(significant < 0.001, "p=$significant")
        // Identical proportions.
        assertEquals(1.0, Stats.twoProportionPValue(10, 100, 10, 100), 1e-9)
        val welch =
            Stats.welchPValue(
                listOf(1.0, 1.1, 0.9, 1.0, 1.05),
                listOf(2.0, 2.1, 1.9, 2.0, 2.05),
            )
        assertTrue(welch < 0.001, "welch p=$welch")
        val (low, high) = Stats.wilsonInterval(50, 100)
        assertTrue(low < 0.5 && high > 0.5)
        assertTrue(low >= 0.0 && high <= 1.0)
        assertEquals(0.5, Stats.normalCdf(0.0), 1e-6)
        assertTrue(Stats.normalCdf(1.96) in 0.974..0.976)
    }

    @Test
    fun `aggregation uses latest snapshot per post`() {
        val snapshots =
            listOf(
                snapshot(postId = "p1", at = 1000, views = 100.0, likes = 10.0),
                snapshot(postId = "p1", at = 2000, views = 300.0, likes = 30.0),
                snapshot(postId = "p2", at = 2000, views = 200.0, likes = 5.0),
            )
        val aggregate = MetricAggregator.aggregateLatestPerPost(snapshots, "acc")
        assertEquals(500.0, aggregate.views)
        assertEquals(35.0, aggregate.value("likes"))
        assertEquals(0.5, aggregate.value("completion_rate"))
        assertEquals(2, aggregate.snapshotCount)
        assertTrue(aggregate.engagementRate > 0.0)
    }

    @Test
    fun `period comparison marks improvement direction`() {
        val before = MetricAggregate("before", mapOf("views" to 100.0, "skip_rate" to 0.5), 5)
        val after = MetricAggregate("after", mapOf("views" to 150.0, "skip_rate" to 0.4), 5)
        val comparison = MetricAggregator.compare(before, after)
        assertEquals(0.5, comparison.delta("views")?.relativeChange)
        assertTrue(comparison.delta("views")?.improved == true)
        // Skip rate down is an improvement.
        assertTrue(comparison.delta("skip_rate")?.improved == true)
        assertEquals(2, comparison.improvedCount)
    }

    @Test
    fun `retention curve analysis`() {
        val curve =
            RetentionCurve(
                videoId = "v1",
                durationSeconds = 40.0,
                points =
                    listOf(
                        RetentionPoint(0.0, 1.0),
                        RetentionPoint(3.0, 0.8),
                        RetentionPoint(20.0, 0.6),
                        RetentionPoint(40.0, 0.45),
                    ),
            )
        assertEquals(0.8, curve.hookRetention, 1e-9)
        assertEquals(0.6, curve.midpointRetention, 1e-9)
        assertEquals(0.45, curve.completionShare, 1e-9)
        assertTrue(curve.areaUnderCurve() in 0.6..0.7)
        assertEquals(RetentionDiagnosis.STRONG_HOOK_STRONG_BODY, RetentionAnalyzer.diagnose(curve))
        val weakHook =
            RetentionCurve(
                "v2",
                40.0,
                listOf(RetentionPoint(0.0, 1.0), RetentionPoint(3.0, 0.4), RetentionPoint(40.0, 0.2)),
            )
        assertEquals(RetentionDiagnosis.WEAK_HOOK, RetentionAnalyzer.diagnose(weakHook))
        assertTrue(RetentionAnalyzer.advice(RetentionDiagnosis.WEAK_HOOK).contains("3s"))
        val (start, _, lost) = curve.steepestDrop()
        assertEquals(0.0, start)
        assertTrue(abs(lost - 0.2) < 1e-9)
        assertEquals(20, curve.resample(20).size)
    }

    @Test
    fun `retention from viewer counts`() {
        val curve =
            RetentionCurve.fromViewerCounts(
                "v",
                30.0,
                listOf(1000, 800, 600, 500),
            )
        assertEquals(1.0, curve.shareAt(0.0), 1e-9)
        assertEquals(0.5, curve.completionShare, 1e-9)
    }

    @Test
    fun `funnel analysis finds the weakest step`() {
        val funnel =
            FunnelAnalyzer.analyze(
                listOf(
                    FunnelStep("views", 10000),
                    FunnelStep("engaged", 1000),
                    FunnelStep("profile", 500),
                    FunnelStep("follows", 25),
                ),
            )
        assertEquals(0.1, funnel.stepConversions[0], 1e-9)
        assertEquals(0.0025, funnel.overallConversion, 1e-9)
        assertEquals(2, funnel.weakestStepIndex)
    }

    @Test
    fun `anomaly detection flags spikes not noise`() {
        val points =
            (0 until 20).map { index ->
                SeriesPoint(index * 86400L, if (index == 15) 5000.0 else 100.0 + index % 3)
            }
        val anomalies = AnomalyDetector.detect(points)
        assertEquals(1, anomalies.size)
        assertEquals(AnomalyKind.SPIKE, anomalies.first().kind)
        assertEquals(15, anomalies.first().index)
        val calm = (0 until 20).map { SeriesPoint(it * 86400L, 100.0 + it % 3) }
        assertTrue(AnomalyDetector.detect(calm).isEmpty())
        assertTrue(AnomalyDetector.detect(calm.take(3)).isEmpty())
    }

    @Test
    fun `level shift detection`() {
        val before = (0 until 14).map { SeriesPoint(it * 86400L, 100.0 + it % 2) }
        val after = (14 until 21).map { SeriesPoint(it * 86400L, 200.0 + it % 2) }
        val shift = AnomalyDetector.levelShift(before + after, recentWindow = 7)
        assertTrue(shift != null && shift > 0.8, "shift=$shift")
        val flat = (0 until 21).map { SeriesPoint(it * 86400L, 100.0 + it % 2) }
        assertNull(AnomalyDetector.levelShift(flat, recentWindow = 7))
    }

    @Test
    fun `velocity interpolation and trajectory`() {
        val published = 1_000_000L
        val snapshots =
            listOf(
                snapshot(at = published + 3600, views = 100.0),
                snapshot(at = published + 86400, views = 900.0),
                snapshot(at = published + 7 * 86400, views = 1000.0),
            )
        val firstDay = VelocityAnalyzer.viewsWithinHours(snapshots, published, 24.0)
        assertEquals(900.0, firstDay)
        val share = VelocityAnalyzer.firstDayShare(snapshots, published)
        assertEquals(0.9, share!!, 1e-9)
        assertTrue(VelocityAnalyzer.trajectory(0.95).contains("front-loaded"))
        assertTrue(VelocityAnalyzer.trajectory(0.1).contains("evergreen"))
    }

    @Test
    fun `cohort summary`() {
        val cohorts =
            mapOf(
                "2026-W50" to
                    listOf(
                        MetricAggregate("a", mapOf("views" to 100.0), 1),
                        MetricAggregate("b", mapOf("views" to 300.0), 1),
                    ),
                "2026-W51" to
                    listOf(
                        MetricAggregate("c", mapOf("views" to 500.0), 1),
                    ),
            )
        val rows = CohortAnalyzer.summarize(cohorts)
        assertEquals(200.0, rows[0].medianViews)
        assertTrue(CohortAnalyzer.isImproving(rows))
    }
}
