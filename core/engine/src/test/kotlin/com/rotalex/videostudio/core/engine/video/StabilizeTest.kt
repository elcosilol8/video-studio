package com.rotalex.videostudio.core.engine.video

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class StabilizeTest {
    @Test
    fun `identity and translation`() {
        val p = Point2(3.0, 4.0)
        assertEquals(p, SimilarityTransform.IDENTITY.apply(p))
        val moved = SimilarityTransform.translation(10.0, -5.0).apply(p)
        assertEquals(Point2(13.0, -1.0), moved)
        assertTrue(SimilarityTransform.IDENTITY.isIdentity())
    }

    @Test
    fun `rotation about center keeps center fixed`() {
        val center = Point2(100.0, 50.0)
        val rotated = SimilarityTransform.rotationAbout(center, 37.0)
        val mapped = rotated.apply(center)
        assertEquals(center.x, mapped.x, 1e-9)
        assertEquals(center.y, mapped.y, 1e-9)
        assertEquals(37.0, rotated.rotationDeg, 1e-9)
        assertEquals(1.0, rotated.scale, 1e-9)
    }

    @Test
    fun `compose and inverse round trip`() {
        val a = SimilarityTransform(0.9, 0.2, 15.0, -7.0)
        val b = SimilarityTransform(1.1, -0.1, -3.0, 20.0)
        val p = Point2(123.0, 456.0)
        val composed = a.compose(b).apply(p)
        val sequential = a.apply(b.apply(p))
        assertEquals(sequential.x, composed.x, 1e-9)
        assertEquals(sequential.y, composed.y, 1e-9)
        val roundTrip = a.inverse().apply(a.apply(p))
        assertEquals(p.x, roundTrip.x, 1e-9)
        assertEquals(p.y, roundTrip.y, 1e-9)
        assertTrue(a.compose(a.inverse()).isIdentity(1e-9))
    }

    @Test
    fun `estimate recovers known transform`() {
        val truth =
            SimilarityTransform(
                a = 1.02 * cos(0.05),
                b = 1.02 * sin(0.05),
                tx = 12.0,
                ty = -8.0,
            )
        val from =
            listOf(
                Point2(0.0, 0.0),
                Point2(100.0, 0.0),
                Point2(0.0, 100.0),
                Point2(100.0, 100.0),
                Point2(50.0, 30.0),
                Point2(200.0, 80.0),
            )
        val to = from.map { truth.apply(it) }
        val estimated = SimilarityTransform.estimate(from, to)
        assertEquals(truth.a, estimated.a, 1e-9)
        assertEquals(truth.b, estimated.b, 1e-9)
        assertEquals(truth.tx, estimated.tx, 1e-9)
        assertEquals(truth.ty, estimated.ty, 1e-9)
    }

    @Test
    fun `estimate with one point is translation`() {
        val estimated =
            SimilarityTransform.estimate(
                listOf(Point2(10.0, 10.0)),
                listOf(Point2(25.0, 5.0)),
            )
        assertEquals(15.0, estimated.tx, 1e-9)
        assertEquals(-5.0, estimated.ty, 1e-9)
    }

    @Test
    fun `robust estimate rejects outliers`() {
        val truth = SimilarityTransform.translation(5.0, 3.0)
        val from =
            (0 until 20).map {
                Point2(it * 37.0 % 400, it * 91.0 % 300)
            }
        val to =
            from.mapIndexed { i, p ->
                if (i % 5 == 0) {
                    Point2(p.x + 200, p.y - 150) // outlier
                } else {
                    truth.apply(p)
                }
            }
        val (estimated, inliers) =
            SimilarityTransform.estimateRobust(
                from,
                to,
                maxResidualPx = 2.0,
            )
        assertEquals(5.0, estimated.tx, 0.5)
        assertEquals(3.0, estimated.ty, 0.5)
        assertTrue(inliers < from.size)
        assertTrue(inliers >= 12)
    }

    private fun syntheticTracks(
        frameCount: Int,
        shakeAmplitude: Double,
    ): List<FeatureTrack> {
        // Camera shakes sinusoidally; features move opposite.
        fun offset(frame: Int): Point2 =
            Point2(
                shakeAmplitude * sin(frame * 0.9),
                shakeAmplitude * cos(frame * 1.3),
            )
        return (0 until 24).map { id ->
            val base = Point2(100.0 + (id % 6) * 300.0, 100.0 + (id / 6) * 250.0)
            FeatureTrack(
                id,
                (0 until frameCount).map { frame -> base + offset(frame) },
            )
        }
    }

    @Test
    fun `frame to frame and accumulate`() {
        val tracks = syntheticTracks(30, 6.0)
        val (steps, inliers) = Stabilize.frameToFrame(tracks, 30)
        assertEquals(29, steps.size)
        assertTrue(inliers.all { it >= 20 })
        val path = Stabilize.accumulate(steps)
        assertEquals(30, path.size)
        assertTrue(path[0].isIdentity())
    }

    @Test
    fun `smoothing reduces jitter`() {
        val tracks = syntheticTracks(60, 8.0)
        val (steps, _) = Stabilize.frameToFrame(tracks, 60)
        val path = Stabilize.accumulate(steps)
        val smoothed = Stabilize.smoothPath(path, radius = 10)
        assertTrue(
            Stabilize.jitter(smoothed) < Stabilize.jitter(path),
            "jitter ${Stabilize.jitter(smoothed)} vs ${Stabilize.jitter(path)}",
        )
    }

    @Test
    fun `full stabilization produces corrections and zoom`() {
        val tracks = syntheticTracks(60, 10.0)
        val result =
            Stabilize.stabilize(
                tracks,
                60,
                1920,
                1080,
                StabilizeOptions(smoothingRadius = 12),
            )
        assertEquals(60, result.corrections.size)
        assertTrue(result.requiredZoom >= 1.0)
        assertTrue(result.maxCorrectionPx() > 0.0)
        assertTrue(result.meanCorrectionPx() <= result.maxCorrectionPx())
        // Corrected path is smoother than original.
        val correctedPath =
            result.corrections.indices.map { i ->
                result.corrections[i].compose(result.cameraPath[i])
            }
        assertTrue(
            Stabilize.jitter(correctedPath) <
                Stabilize.jitter(result.cameraPath),
        )
    }

    @Test
    fun `strength zero means no correction`() {
        val tracks = syntheticTracks(20, 10.0)
        val result =
            Stabilize.stabilize(
                tracks,
                20,
                1920,
                1080,
                StabilizeOptions(strength = 0.0),
            )
        assertTrue(result.corrections.all { it.isIdentity(1e-9) })
        assertEquals(1.0, result.requiredZoom, 1e-9)
    }

    @Test
    fun `required zoom for pure translation`() {
        // 96px horizontal shift on 1920 wide needs zoom (960+96)/960.
        val corrections =
            listOf(
                SimilarityTransform.translation(96.0, 0.0),
            )
        val zoom = Stabilize.requiredZoom(corrections, 1920, 1080)
        assertEquals(1.1, zoom, 1e-9)
        assertEquals(
            1.0,
            Stabilize.requiredZoom(
                listOf(SimilarityTransform.IDENTITY),
                1920,
                1080,
            ),
            1e-9,
        )
    }

    @Test
    fun `zoom crop is centered and even`() {
        val crop = Stabilize.zoomCrop(1920, 1080, 1.25)
        assertEquals(1536, crop.width)
        assertEquals(864, crop.height)
        assertEquals((1920 - 1536) / 2, crop.x)
        assertTrue(crop.inside(1920, 1080))
    }

    @Test
    fun `rolling shutter bands interpolate`() {
        val current = SimilarityTransform.translation(0.0, 0.0)
        val next = SimilarityTransform.translation(10.0, 0.0)
        val bands =
            Stabilize.rollingShutterCorrections(
                current,
                next,
                bands = 4,
                readoutFraction = 1.0,
            )
        assertEquals(4, bands.size)
        assertTrue(bands[0].tx < bands[3].tx)
        assertTrue(bands.all { it.tx in 0.0..10.0 })
    }

    @Test
    fun `detect cuts by large translation`() {
        val steps =
            listOf(
                SimilarityTransform.translation(2.0, 1.0),
                SimilarityTransform.translation(500.0, 0.0),
                SimilarityTransform.translation(1.0, 1.0),
            )
        assertEquals(setOf(2), Stabilize.detectCuts(steps, 120.0))
        assertTrue(Stabilize.detectCuts(steps, 1000.0).isEmpty())
    }

    @Test
    fun `smooth series box filter`() {
        val values = doubleArrayOf(0.0, 0.0, 10.0, 0.0, 0.0)
        val smoothed = Stabilize.smoothSeries(values, radius = 1)
        assertEquals(10.0 / 3.0, smoothed[2], 1e-9)
        assertTrue(smoothed[1] > 0.0)
        assertEquals(0.0, smoothed[0], 1e-9)
        val untouched = Stabilize.smoothSeries(values, radius = 0)
        assertTrue(values.contentEquals(untouched))
    }

    @Test
    fun `feature track helpers`() {
        val track =
            FeatureTrack(
                7,
                listOf(Point2(0.0, 0.0), Point2(3.0, 4.0), null, Point2(3.0, 4.0)),
            )
        assertEquals(3, track.visibleFrames)
        assertEquals(5.0, track.pathLength(), 1e-9)
        assertEquals(Point2(3.0, 4.0), track.at(1))
        assertEquals(null, track.at(99))
        assertTrue(abs(track.at(0)!!.distanceTo(track.at(1)!!) - 5.0) < 1e-9)
    }

    @Test
    fun `missing features fall back to identity steps`() {
        val tracks =
            listOf(
                FeatureTrack(0, listOf(Point2(0.0, 0.0), null, null)),
            )
        val (steps, inliers) = Stabilize.frameToFrame(tracks, 3)
        assertTrue(steps.all { it.isIdentity() })
        assertTrue(inliers.all { it == 0 })
    }
}
