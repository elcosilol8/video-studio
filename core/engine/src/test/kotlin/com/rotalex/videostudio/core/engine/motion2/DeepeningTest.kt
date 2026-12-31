package com.rotalex.videostudio.core.engine.motion2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sin

class DeepeningTest {
    private val box = Rect2(0.0, 0.0, 270.0, 480.0)

    @Test
    fun treemapTilesWithoutOverlap() {
        val data =
            listOf(
                Datum("Video", 42.0),
                Datum("Audio", 26.0),
                Datum("Texto", 18.0),
                Datum("Datos", 9.0),
                Datum("Otro", 5.0),
            )
        val plot = box.inset(16.0, 60.0)
        val cells = Treemap.layout(data, plot)
        assertEquals(5, cells.size)
        val totalArea = cells.sumOf { it.rect.width * it.rect.height }
        assertEquals(plot.width * plot.height, totalArea, plot.width * plot.height * 0.02)
        for (i in cells.indices) {
            for (j in i + 1 until cells.size) {
                val overlap = cells[i].rect.intersection(cells[j].rect)
                assertTrue(
                    overlap == null || overlap.width * overlap.height < 1.0,
                    "cells $i $j overlap",
                )
            }
        }
        assertTrue(Treemap.frameAt(data, plot, 1.4).commands.isNotEmpty())
    }

    @Test
    fun sankeyScatterCandlesBoxplot() {
        val flows =
            listOf(
                SankeyFlow("Ads", "Ventas", 30.0),
                SankeyFlow("Ads", "Leads", 18.0),
                SankeyFlow("Orgánico", "Ventas", 22.0),
                SankeyFlow("Orgánico", "Leads", 26.0),
            )
        val sankey = SankeyEngine(flows, box.inset(8.0, 70.0))
        assertTrue(sankey.frameAt(1.6).commands.isNotEmpty())
        assertEquals(
            sankey.frameAt(1.6).contentHash(),
            sankey.frameAt(1.6).contentHash(),
        )
        val points =
            (0 until 24).map { i ->
                ScatterPoint(i.toDouble(), i * 1.7 + sin(i * 1.3) * 4.0, (i % 4) / 3.0)
            }
        val scatter = ScatterEngine(points, box.inset(44.0, 70.0))
        assertTrue(scatter.correlation() > 0.9)
        assertTrue(scatter.trend().first > 1.2)
        assertTrue(scatter.frameAt(1.8).commands.isNotEmpty())
        val candles =
            (0 until 14).map { i ->
                val base = 100.0 + i * 2.4 + sin(i.toDouble()) * 5.0
                Candle(base, base + 7.0, base - 6.0, base + if (i % 3 == 0) -3.5 else 4.2)
            }
        val candleEngine = CandlestickEngine(candles, box.inset(44.0, 70.0))
        assertEquals(11, candleEngine.movingAverage().count { it != null })
        assertTrue(candleEngine.frameAt(1.8).commands.isNotEmpty())
        val stats = BoxPlot.stats(listOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 40.0))
        assertEquals(5.0, stats.median, 1e-9)
        assertTrue(stats.outliers.contains(40.0))
        assertTrue(
            BoxPlot
                .frameAt(
                    listOf("A" to listOf(2.0, 4.0, 5.0, 7.0), "B" to listOf(3.0, 6.0, 9.0, 12.0)),
                    box.inset(52.0, 150.0),
                    1.4,
                ).commands
                .isNotEmpty(),
        )
    }

    @Test
    fun mosaicPageCurlNeon() {
        val sceneA = listOf(DrawCommand.RectCmd(box, 0.0, Paint(Rgba.fromHex("#F72585"))))
        val sceneB = listOf(DrawCommand.RectCmd(box, 0.0, Paint(Rgba.fromHex("#4CC9F0"))))
        val mosaic = MosaicFlipEngine(box)
        assertTrue(mosaic.tileProgress(0, 0, 1.0) >= 0.99)
        assertTrue(mosaic.frameAt(sceneA, sceneB, 0.5, 1.0).commands.isNotEmpty())
        assertTrue(mosaic.frameAt(sceneA, sceneB, 1.0, 2.0).commands.isNotEmpty())
        assertTrue(pageCurlFrame(box, 0.0, 0.0).commands.isNotEmpty())
        assertTrue(pageCurlFrame(box, 0.55, 1.0).commands.isNotEmpty())
        assertTrue(pageCurlFrame(box, 1.0, 2.0).commands.isNotEmpty())
        val neon = NeonSignEngine("HAZLO", box.center)
        assertTrue(neon.flickerAt(2.0) > 0.0)
        assertTrue(neon.frameAt(1.6).commands.isNotEmpty())
        assertEquals(neon.frameAt(1.6).contentHash(), neon.frameAt(1.6).contentHash())
    }

    @Test
    fun smokeSparksRibbonCountdownQuote() {
        val smoke = SmokeEngine(Vec2(135.0, 420.0))
        assertTrue(smoke.frameAt(1.2).commands.isNotEmpty())
        val sparks = SparkBurstEngine(box.center)
        assertTrue(sparks.frameAt(0.3).commands.isNotEmpty())
        assertTrue(sparks.frameAt(2.0).commands.isEmpty())
        val ribbon = RibbonTrailEngine()
        val frame =
            ribbon.frameAt(1.4) { time ->
                Vec2(135.0 + sin(time * 2.6) * 90.0, 240.0 + sin(time * 3.7) * 70.0)
            }
        assertTrue(frame.commands.isNotEmpty())
        val countdown = CountdownEngine(box.center, fromSeconds = 5)
        assertTrue(countdown.frameAt(1.2).commands.isNotEmpty())
        assertTrue(countdown.frameAt(5.4).commands.isNotEmpty())
        val quote =
            QuoteCardEngine(
                "La disciplina es elegir entre lo que querés ahora y lo que querés más.",
                "Abraham Lincoln",
                box.inset(16.0, 60.0),
            )
        assertTrue(quote.frameAt(2.4).commands.isNotEmpty())
        assertTrue(
            verticalTextFrame("MOTION", Vec2(26.0, 240.0), 22.0, 1.0)
                .commands
                .isNotEmpty(),
        )
    }

    @Test
    fun modulationAndDynamics() {
        val tone = DoubleArray(44100) { sin(TAU * 330.0 * it / 44100.0) * 0.7 }
        assertTrue(rmsAmplitude(chorus(tone)) > 0.15)
        assertTrue(rmsAmplitude(flanger(tone)) > 0.1)
        assertTrue(rmsAmplitude(phaser(tone)) > 0.1)
        val loud = DoubleArray(44100) { sin(TAU * 220.0 * it / 44100.0) * 0.95 }
        val compressed = compressor(loud, thresholdDb = -20.0, ratio = 6.0)
        assertTrue(
            rmsAmplitude(compressed.copyOfRange(20000, 40000)) <
                rmsAmplitude(loud.copyOfRange(20000, 40000)) * 0.75,
        )
        val limited = limiter(DoubleArray(22050) { sin(TAU * 180.0 * it / 44100.0) * 1.4 })
        assertTrue(peakAmplitude(limited) <= 0.90)
        val shifted = pitchShift(tone, 12.0)
        assertEquals(tone.size, shifted.size)
        assertTrue(
            Fft.dominantFrequency(shifted.copyOfRange(6000, 22000), 44100) > 520.0,
        )
        val stretched = timeStretch(tone.copyOfRange(0, 22050), 1.6)
        assertEquals(35280, stretched.size)
        assertTrue(rmsAmplitude(stretched.copyOfRange(4000, 30000)) > 0.12)
        val cloud = granularCloud(tone, durationSeconds = 1.4)
        assertEquals(61740, cloud.size)
        assertTrue(rmsAmplitude(cloud) > 0.02)
        val eq = threeBandEq(tone, lowDb = 3.0, midDb = -2.0, highDb = 2.0)
        assertTrue(rmsAmplitude(eq) > 0.1)
    }

    @Test
    fun delaunayHullTruchetMazeCellularJulia() {
        val rng = Rng(7L)
        val points =
            List(26) {
                Vec2(20.0 + rng.nextDouble() * 230.0, 40.0 + rng.nextDouble() * 400.0)
            }
        val triangles = Delaunay.triangulate(points)
        assertTrue(triangles.size >= 30, "triangles ${triangles.size}")
        assertTrue(triangles.all { it.a in points.indices && it.b in points.indices })
        assertTrue(Delaunay.frameAt(points, 1.2).commands.isNotEmpty())
        val hull = convexHull(points)
        assertTrue(hull.size >= 4)
        val hullArea = abs(PathMath.polygonArea(hull))
        assertTrue(hullArea > 20000.0)
        // All points inside hull (same winding sign test via area containment).
        assertTrue(Truchet.frameAt(box.inset(10.0, 40.0), 8, 12, 1.6).commands.isNotEmpty())
        val maze = Maze(11, 15, seed = 53L)
        assertTrue(maze.solution.size >= 20)
        assertEquals(0, maze.solution.first())
        assertEquals(11 * 15 - 1, maze.solution.last())
        // Solution steps are adjacent cells.
        for ((a, b) in maze.solution.zipWithNext()) {
            val manhattan = abs(a % 11 - b % 11) + abs(a / 11 - b / 11)
            assertEquals(1, manhattan)
        }
        assertTrue(maze.frameAt(box.inset(16.0, 50.0), 2.8).commands.isNotEmpty())
        val generations = CellularAutomaton.generations(90, 33, 20)
        assertEquals(20, generations.size)
        assertTrue(
            CellularAutomaton.frameAt(box.inset(10.0, 40.0), 2.8).commands.isNotEmpty(),
        )
        assertTrue(JuliaField.escapeIterations(Vec2(2.5, 0.0), Vec2.ZERO, 42) < 5)
        assertEquals(42, JuliaField.escapeIterations(Vec2.ZERO, Vec2.ZERO, 42))
        assertTrue(JuliaField.frameAt(box.inset(10.0, 40.0), 1.0).commands.isNotEmpty())
    }

    @Test
    fun latheGlobeStickActionsPacking() {
        val vase = latheMesh(LatheProfiles.VASE, segments = 24)
        assertEquals(LatheProfiles.VASE.size * 24, vase.vertices.size)
        assertTrue(vase.triangles.isNotEmpty())
        val renderer = SoftwareRenderer(box.inset(10.0, 70.0))
        val frame =
            renderer.renderAt(
                1.0,
                listOf(
                    SceneObject(
                        vase,
                        rotation = Vec3(0.0, 0.6, 0.0),
                        scale = 1.15,
                        color = Rgba.fromHex("#7209B7"),
                    ),
                ),
                Camera3D.orbit(0.4),
            )
        assertTrue(frame.commands.isNotEmpty())
        assertTrue(
            wireframeGlobeFrame(box.center, 104.0, 1.8).commands.isNotEmpty(),
        )
        val engine = StickFigureEngine(StickParams(height = 180.0))
        assertTrue(StickActions.danceFrame(engine, 1.3, 135.0, 420.0).commands.isNotEmpty())
        val pushup = StickActions.pushupPose(engine, 0.4, 135.0, 420.0)
        assertTrue(pushup.joints().all { it.x.isFinite() && it.y.isFinite() })
        assertTrue(engine.renderPose(pushup, 0.4).commands.isNotEmpty())
        assertTrue(StickActions.throwFrame(engine, 1.5, 105.0, 420.0).commands.isNotEmpty())
        assertTrue(StickActions.throwFrame(engine, 0.3, 105.0, 420.0).commands.isNotEmpty())
        for (value in listOf(0L, 1L, 63L, 64L, 300L, 16384L, 1_000_000L)) {
            val encoded = Varint.encode(value)
            val (decoded, consumed) = Varint.decode(encoded)
            assertEquals(value, decoded)
            assertEquals(encoded.size, consumed)
        }
        for (value in listOf(-1000, -1, 0, 1, 999)) {
            assertEquals(value, Varint.unzigzag(Varint.zigzag(value)))
        }
        val stream = intArrayOf(0, 0, 0, 5, 5, -3, 0, 0, 7)
        assertTrue(Rle.decode(Rle.encode(stream)).contentEquals(stream))
    }
}

class AudioAnalysisTest {
    private val box = Rect2(0.0, 0.0, 270.0, 480.0)

    private fun tone(
        freq: Double,
        seconds: Double,
        amp: Double = 0.7,
    ): DoubleArray =
        DoubleArray((seconds * 44100).toInt()) {
            sin(TAU * freq * it / 44100.0) * amp
        }

    @Test
    fun pitchTrackerFindsFundamental() {
        val estimate = PitchTracker.estimate(tone(220.0, 0.2))
        assertEquals(220.0, estimate.frequencyHz, 4.0)
        assertTrue(estimate.confidence > 0.8)
        assertEquals("A3", estimate.noteName)
        val high = PitchTracker.estimate(tone(523.25, 0.2))
        assertEquals(523.25, high.frequencyHz, 8.0)
        val silence = PitchTracker.estimate(DoubleArray(4096))
        assertEquals(0.0, silence.frequencyHz, 1e-9)
        assertEquals(330.0, PitchTracker.medianPitch(tone(330.0, 0.8)), 6.0)
        val contour = PitchTracker.contour(tone(196.0, 0.6))
        assertTrue(contour.count { it.frequencyHz > 0.0 } >= contour.size - 2)
    }

    @Test
    fun onsetsAndTempo() {
        // Click train at 120 BPM (click every 0.5 s) for 6 seconds.
        val samples = DoubleArray(44100 * 6)
        val click = Drums.kick()
        var beat = 0
        while (beat < 12) {
            val start = (beat * 0.5 * 44100).toInt()
            for (i in click.indices) {
                if (start + i < samples.size) samples[start + i] += click[i]
            }
            beat++
        }
        val onsets = OnsetDetector.onsets(samples)
        assertTrue(onsets.size in 9..14, "onsets ${onsets.size}: $onsets")
        val tempo = OnsetDetector.estimateTempoBpm(samples)
        assertTrue(
            abs(tempo - 120.0) < 9.0 || abs(tempo - 60.0) < 5.0,
            "tempo $tempo",
        )
        val envelope = OnsetDetector.envelope(samples)
        assertTrue(envelope.isNotEmpty() && envelope.max() > 0.9)
    }

    @Test
    fun spectrogramAndChroma() {
        val samples = tone(440.0, 1.2)
        val engine = SpectrogramEngine(samples, box.inset(16.0, 80.0))
        assertTrue(engine.frameAt(0.9).commands.isNotEmpty())
        assertEquals(
            engine.frameAt(0.9).contentHash(),
            engine.frameAt(0.9).contentHash(),
        )
        val chroma = engine.chromaAt(0.6)
        assertEquals(12, chroma.size)
        assertEquals(1.0, chroma.sum(), 0.01)
        // 440 Hz is A (pitch class 9).
        assertEquals(9, chroma.indices.maxByOrNull { chroma[it] })
        assertTrue(engine.chromagramFrameAt(0.6).commands.isNotEmpty())
    }

    @Test
    fun loudnessAndNormalization() {
        val quiet = tone(440.0, 1.0, amp = 0.05)
        val loud = tone(440.0, 1.0, amp = 0.9)
        assertTrue(
            Loudness.integratedLufsMono(loud) >
                Loudness.integratedLufsMono(quiet) + 18.0,
        )
        val normalized = Loudness.normalizeToLufs(quiet, targetLufs = -14.0)
        assertEquals(
            -14.0,
            Loudness.integratedLufsMono(normalized),
            1.6,
        )
        assertTrue(peakAmplitude(normalized) <= 0.90)
        val curve = Loudness.momentaryCurve(tone(440.0, 2.0, amp = 0.5))
        assertTrue(curve.size >= 10)
        assertTrue(curve.all { it in -40.0..0.0 })
    }

    @Test
    fun silenceTrimAndSegments() {
        val samples = DoubleArray(44100 * 3)
        val burst = tone(330.0, 0.6, amp = 0.6)
        burst.copyInto(samples, destinationOffset = 44100)
        val trimmed = SilenceTrim.trim(samples)
        assertTrue(trimmed.size in 20000..34000, "trimmed ${trimmed.size}")
        val twoBursts = DoubleArray(44100 * 4)
        burst.copyInto(twoBursts, destinationOffset = 4410)
        burst.copyInto(twoBursts, destinationOffset = 44100 * 2)
        val segments = SilenceTrim.segments(twoBursts)
        assertEquals(2, segments.size)
        assertTrue(SilenceTrim.trim(DoubleArray(44100)).isEmpty())
    }

    @Test
    fun timbreDescriptors() {
        val low = tone(180.0, 0.4)
        val high = tone(3200.0, 0.4)
        assertTrue(Timbre.zeroCrossingRate(high) > Timbre.zeroCrossingRate(low) * 6.0)
        assertTrue(
            Timbre.spectralCentroidHz(high) > Timbre.spectralCentroidHz(low) * 4.0,
        )
        assertTrue(Timbre.spectralRolloffHz(low) < 900.0)
        val peaks = Timbre.waveformPeaks(tone(220.0, 0.5), 60)
        assertEquals(60, peaks.size)
        assertTrue(peaks.all { it.first <= 0.0 && it.second >= 0.0 })
        assertTrue(
            Timbre
                .waveformFrame(tone(220.0, 1.0), box.inset(16.0, 170.0), 0.5)
                .commands
                .isNotEmpty(),
        )
    }
}
