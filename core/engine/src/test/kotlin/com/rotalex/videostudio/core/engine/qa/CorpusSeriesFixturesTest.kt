package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CorpusSeriesFixturesTest {
    private fun candidate(
        id: String,
        hash: Long,
        preset: String = "p1",
    ): CorpusCandidate = CorpusCandidate(id, preset, hash)

    @Test
    fun diverseSelectionSpreadsAcrossHashSpace() {
        val candidates =
            listOf(
                candidate("a", 0L),
                candidate("b", 1L),
                candidate("c", 3L),
                candidate("d", -1L),
                candidate("e", -2L),
                candidate("f", 0x0F0F0F0F0F0F0F0FL),
            )
        val selected = CorpusSelection.selectDiverse(candidates, 3)
        assertEquals(3, selected.size)
        val coverage = CorpusSelection.coverage(candidates, selected, maxDistance = 4)
        assertTrue(coverage >= 0.8, "coverage $coverage")
        // Deterministic.
        assertEquals(selected, CorpusSelection.selectDiverse(candidates, 3))
        assertEquals(candidates.size, CorpusSelection.selectDiverse(candidates, 99).size)
    }

    @Test
    fun redundantPairsWithinPresetOnly() {
        val entries =
            listOf(
                candidate("a", 100L, "p1"),
                candidate("b", 101L, "p1"),
                candidate("c", 100L, "p2"),
                candidate("d", -100L, "p1"),
            )
        val pairs = CorpusSelection.redundantPairs(entries, maxDistance = 2)
        assertEquals(listOf("a" to "b"), pairs)
    }

    @Test
    fun coverageMatrixHolesAndSuggestion() {
        val matrix =
            CoverageMatrix(
                mapOf(
                    "preset" to listOf("neon", "poster"),
                    "aspect" to listOf("9:16", "1:1"),
                    "theme" to listOf("dark", "light"),
                ),
            )
        assertEquals(8, matrix.totalCells)
        matrix.markCovered(mapOf("preset" to "neon", "aspect" to "9:16", "theme" to "dark"))
        assertEquals(0.125, matrix.coverageFraction(), 1e-9)
        assertEquals(7, matrix.holes().size)
        val suggestion = matrix.suggestNext()
        assertTrue(
            suggestion != null &&
                suggestion !in
                listOf(
                    mapOf("preset" to "neon", "aspect" to "9:16", "theme" to "dark"),
                ),
        )
        val presetCoverage = matrix.dimensionCoverage("preset")
        assertEquals(0.25, presetCoverage.getValue("neon"), 1e-9)
        assertEquals(0.0, presetCoverage.getValue("poster"), 1e-9)
        assertEquals(QaVerdict.FAIL, matrix.toCheckResult(minCoverage = 0.8).verdict)
    }

    @Test
    fun reviewQueueTriage() {
        val changes =
            listOf(
                GoldenChange("g1", "neon", perceptualDistance = 1, mismatchFraction = 0.0001, psnrDb = 55.0, 0),
                GoldenChange("g2", "neon", perceptualDistance = 30, mismatchFraction = 0.4, psnrDb = 18.0, 0),
                GoldenChange("g3", "poster", perceptualDistance = 12, mismatchFraction = 0.05, psnrDb = 28.0, 0),
            ) +
                (4..9).map {
                    GoldenChange("g$it", "kinetic", perceptualDistance = 15, mismatchFraction = 0.1, psnrDb = 25.0, 0)
                }
        val triage = ReviewQueue.triage(changes, systematicThreshold = 5)
        assertEquals(listOf("g1"), triage.autoApprovable.map { it.entryId })
        assertEquals("g2", triage.needsReview.first().entryId)
        assertEquals(listOf("kinetic"), triage.systematicPresets)
        assertTrue(ReviewQueue.estimatedReviewMinutes(triage) > 0)
    }

    @Test
    fun failureClassification() {
        assertEquals(
            FailureKind.DETERMINISM,
            FailureTriage.classify(CheckResult.fail("seek-purity", "seek(t) purity", "order-dependent")),
        )
        assertEquals(
            FailureKind.AUDIO,
            FailureTriage.classify(CheckResult.fail("audio-gate", "audio gate", "LUFS out of range")),
        )
        assertEquals(
            FailureKind.HARNESS,
            FailureTriage.classify(CheckResult.error("x", "x", RuntimeException("boom"))),
        )
        assertTrue(FailureTriage.suggestedAction(FailureKind.DETERMINISM).contains("goldens"))
    }

    @Test
    fun bisectFindsFirstBad() {
        val (index, evaluations) = FailureTriage.bisectFirstBad(0, 1000) { it >= 437 }
        assertEquals(437, index)
        assertTrue(evaluations <= 12, "evaluations $evaluations")
        assertEquals(-1, FailureTriage.bisectFirstBad(0, 100) { false }.first)
        assertEquals(0, FailureTriage.bisectFirstBad(0, 100) { true }.first)
    }

    @Test
    fun ddminMinimises() {
        val input = (1..20).toList()
        val minimised =
            FailureTriage.ddmin(input) { subset ->
                7 in subset && 13 in subset
            }
        assertEquals(listOf(7, 13), minimised)
    }

    @Test
    fun timeSeriesBasics() {
        val series = TimeSeries("queue")
        series.append(3000, 3.0)
        series.append(1000, 1.0)
        series.append(2000, 2.0)
        assertEquals(listOf(1000L, 2000L, 3000L), series.all().map { it.timestampEpochMs })
        assertEquals(2.0, series.valueAt(2500)!!, 1e-9)
        assertEquals(2.5, series.interpolatedAt(2500)!!, 1e-9)
        assertNull(series.valueAt(500))
        val stats = series.stats(0, 4000)
        assertEquals(3, stats.count)
        assertEquals(2.0, stats.mean, 1e-9)
    }

    @Test
    fun lttbDownsamplingKeepsShapeAndEndpoints() {
        val series = TimeSeries("spiky")
        for (i in 0 until 1000) {
            val value = if (i == 500) 100.0 else 1.0
            series.append(i.toLong(), value)
        }
        val downsampled = series.downsampleLttb(50)
        assertEquals(50, downsampled.size)
        assertEquals(0L, downsampled.first().timestampEpochMs)
        assertEquals(999L, downsampled.last().timestampEpochMs)
        assertTrue(downsampled.any { it.value == 100.0 }, "spike must survive LTTB")
        assertEquals(40, series.sparkline(40).length)
    }

    @Test
    fun timeSeriesStoreAndPrune() {
        val store = TimeSeriesStore()
        store.record("a", 1000, 1.0)
        store.record("b", 1000, 2.0)
        store.record("a", 2000, 3.0)
        assertEquals(mapOf("a" to 3.0, "b" to 2.0), store.latestValues())
        assertEquals(2, store.pruneAll(cutoffEpochMs = 1500))
        assertEquals(1, store.totalPoints())
    }

    @Test
    fun incidentTimelineMergesAndCollapses() {
        val transitions =
            listOf(
                AlertTransition("disk", AlertState.INACTIVE, AlertState.FIRING, 10_000, 5.0, true, Severity.HIGH),
                AlertTransition("disk", AlertState.FIRING, AlertState.RESOLVED, 70_000, 50.0, true, Severity.HIGH),
            )
        val errors =
            (0 until 5).map { i ->
                LogRecord(11_000L + i * 1000, LogLevel.ERROR, "encode", "failed", errorType = "IOException")
            }
        val slowSpan =
            Span(
                TraceContext.seeded(3L),
                "render",
                startEpochMs = 9000,
                endEpochMs = 50_000,
            )
        val events = IncidentTimeline.build(transitions, errors, listOf(slowSpan))
        assertEquals(1, events.count { it.kind == IncidentEventKind.ERROR_LOG })
        assertTrue(events.single { it.kind == IncidentEventKind.ERROR_LOG }.detail.contains("x5"))
        assertEquals(60_000L, IncidentTimeline.incidentDurationMs(events))
        assertTrue(IncidentTimeline.render(events).contains("ALERT_FIRING"))
    }

    @Test
    fun notificationPolicyRoutes() {
        val policy =
            NotificationPolicy(
                quietWindows = listOf(SilenceWindow(23 * 60, 7 * 60)),
                utcOffsetMinutes = 0,
                maxImmediatePerHour = 2,
            )
        val noon = 12L * 3600 * 1000
        val night = 2L * 3600 * 1000
        assertEquals(
            NotificationPolicy.Route.IMMEDIATE,
            policy.route(Severity.HIGH, noon, immediateSentLastHour = 0),
        )
        assertEquals(
            NotificationPolicy.Route.DIGEST,
            policy.route(Severity.HIGH, night, immediateSentLastHour = 0),
        )
        assertEquals(
            NotificationPolicy.Route.IMMEDIATE,
            policy.route(Severity.CRITICAL, night, immediateSentLastHour = 99),
        )
        assertEquals(
            NotificationPolicy.Route.DIGEST,
            policy.route(Severity.HIGH, noon, immediateSentLastHour = 2),
        )
        assertEquals(
            NotificationPolicy.Route.DROP,
            policy.route(Severity.LOW, noon, immediateSentLastHour = 0),
        )
    }

    @Test
    fun digestFlush() {
        val digest = NotificationDigest(maxItems = 2)
        repeat(4) { i ->
            digest.add(IncidentEvent(i.toLong(), IncidentEventKind.ERROR_LOG, "error $i"))
        }
        assertEquals(4, digest.pending)
        val text = digest.flush()
        assertTrue(text.contains("digest: 4 events"), text)
        assertEquals(0, digest.pending)
        assertEquals("", digest.flush())
    }

    @Test
    fun syntheticFramesGroundTruth() {
        val bars = SyntheticFrames.colorBars(70, 20)
        assertEquals(7, bars.distinctColors())
        val ramp = SyntheticFrames.lumaRamp(256, 4)
        assertEquals(0, ramp.lumaAt(0, 0))
        assertEquals(255, ramp.lumaAt(255, 0))
        val checker = SyntheticFrames.checkerboard(64, 64, cell = 8)
        assertTrue(SharpnessQa.laplacianVariance(checker) > 1000.0)
        val noiseA = SyntheticFrames.noise(32, 32, seed = 5L)
        val noiseB = SyntheticFrames.noise(32, 32, seed = 5L)
        assertEquals(noiseA, noiseB)
        val text = SyntheticFrames.textBlocks(320, 180)
        assertEquals(2, text.distinctColors())
    }

    @Test
    fun syntheticAudioGroundTruth() {
        val clicks = SyntheticAudio.clickTrack(48_000, 2000, bpm = 120.0)
        assertTrue(AudioQa.peak(clicks) > 0.5)
        assertTrue(AudioQa.silenceFraction(clicks) > 0.5)
        val pink = SyntheticAudio.pinkNoise(48_000, 1000, seed = 3L)
        val pinkAgain = SyntheticAudio.pinkNoise(48_000, 1000, seed = 3L)
        assertTrue(pink.samplesCopy().contentEquals(pinkAgain.samplesCopy()))
        val speech = SyntheticAudio.speechLike(48_000, 3000, seed = 4L)
        assertTrue(AudioQa.peak(speech) > 0.1)
        assertTrue(AudioQa.silenceSegments(speech, minMs = 100).isNotEmpty())
        val joined = SyntheticAudio.concat(listOf(clicks, clicks))
        assertEquals(clicks.frameCount * 2, joined.frameCount)
        val faded =
            SyntheticAudio.withFades(
                PcmAudio.sine(48_000, 1000, 440.0, amplitude = 0.5),
                100,
                100,
            )
        assertEquals(0f, faded.sample(0, 0))
    }

    @Test
    fun qaSelfCheckPasses() {
        val report = QaSelfCheck.run()
        assertEquals(
            QaVerdict.PASS,
            report.verdict,
            QaReporters.text(report, includePassing = true),
        )
        assertFalse(report.results.any { it.verdict == QaVerdict.SKIPPED })
    }
}
