package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PerfAndSuiteTest {
    @Test
    fun budgetPassWarnFail() {
        val budget = PerfBudget("frame", "ms", BudgetStatistic.P95, 33.3)
        assertEquals(QaVerdict.PASS, budget.evaluate(DoubleArray(20) { 10.0 }).verdict)
        assertEquals(QaVerdict.WARN, budget.evaluate(DoubleArray(20) { 31.0 }).verdict)
        val fail = budget.evaluate(DoubleArray(20) { 40.0 })
        assertEquals(QaVerdict.FAIL, fail.verdict)
        assertTrue(fail.message.contains("exceeds"))
    }

    @Test
    fun sampleStats() {
        val stats = SampleStats.of(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 100.0))
        assertEquals(5, stats.count)
        assertEquals(3.0, stats.median, 1e-9)
        assertEquals(100.0, stats.max, 1e-9)
        assertTrue(stats.coefficientOfVariation > 1.0)
    }

    @Test
    fun regressionDetectionFindsRealSlowdown() {
        val rng = Xoshiro256StarStar(1L)
        val baseline = DoubleArray(40) { 10.0 + rng.nextDouble() }
        val candidate = DoubleArray(40) { 14.0 + rng.nextDouble() }
        val comparison = RegressionDetection.compare(baseline, candidate)
        assertEquals(QaVerdict.FAIL, comparison.verdict)
        assertTrue(comparison.pValue < 0.05)
        assertTrue(comparison.relativeChange > 0.3)
    }

    @Test
    fun regressionDetectionIgnoresNoise() {
        val rng = Xoshiro256StarStar(2L)
        val baseline = DoubleArray(40) { 10.0 + rng.nextDouble() * 2 }
        val candidate = DoubleArray(40) { 10.0 + rng.nextDouble() * 2 }
        val comparison = RegressionDetection.compare(baseline, candidate)
        assertEquals(QaVerdict.PASS, comparison.verdict)
    }

    @Test
    fun improvementIsNotARegression() {
        val rng = Xoshiro256StarStar(3L)
        val baseline = DoubleArray(40) { 14.0 + rng.nextDouble() }
        val candidate = DoubleArray(40) { 10.0 + rng.nextDouble() }
        assertEquals(
            QaVerdict.PASS,
            RegressionDetection.compare(baseline, candidate).verdict,
        )
    }

    @Test
    fun mannWhitneyKnownCase() {
        val (u, p) =
            RegressionDetection.mannWhitneyU(
                doubleArrayOf(1.0, 2.0, 3.0),
                doubleArrayOf(4.0, 5.0, 6.0),
            )
        assertEquals(9.0, u, 1e-9)
        assertTrue(p < 0.2, "p was $p")
        val (_, pSame) =
            RegressionDetection.mannWhitneyU(
                doubleArrayOf(1.0, 2.0, 3.0),
                doubleArrayOf(1.0, 2.0, 3.0),
            )
        assertTrue(pSame > 0.8, "pSame was $pSame")
    }

    @Test
    fun bootstrapCiIsSeededAndSane() {
        val baseline = DoubleArray(30) { 10.0 + it * 0.01 }
        val candidate = DoubleArray(30) { 12.0 + it * 0.01 }
        val ciA = RegressionDetection.bootstrapMedianRatioCi(baseline, candidate, seed = 5L)
        val ciB = RegressionDetection.bootstrapMedianRatioCi(baseline, candidate, seed = 5L)
        assertEquals(ciA, ciB)
        assertTrue(ciA.min > 1.1 && ciA.max < 1.3, "CI was $ciA")
    }

    @Test
    fun outlierTrimming() {
        val samples = DoubleArray(21) { if (it == 20) 10_000.0 else 10.0 + it * 0.01 }
        val trimmed = RegressionDetection.trimOutliers(samples)
        assertEquals(20, trimmed.size)
        assertTrue(trimmed.max() < 11.0)
    }

    @Test
    fun benchmarkHarnessWithScriptedClock() {
        var now = 0L
        val harness =
            BenchmarkHarness(
                nanoClock = { now },
                warmupRounds = 2,
                measureRounds = 5,
            )
        val result =
            harness.run("fake") {
                now += 5_000_000L // 5 ms per call
                42
            }
        assertEquals(5.0, result.stats.median, 1e-9)
        assertEquals(5, result.samplesMs.size)
    }

    @Test
    fun sizeBudgets() {
        assertEquals(1080L * 1920 * 4, SizeBudgets.frameBytes(1080, 1920))
        assertEquals(
            QaVerdict.PASS,
            SizeBudgets.sizeCheck("s", "size", 100, 200).verdict,
        )
        assertEquals(
            QaVerdict.FAIL,
            SizeBudgets.growthCheck("g", "growth", 100, 150, maxGrowthFraction = 0.10).verdict,
        )
        assertEquals(1000.0, SizeBudgets.bitrateKbps(125_000, 1000), 1e-9)
    }

    @Test
    fun suiteRunsInDependencyOrderAndSkipsDependents() {
        val order = mutableListOf<String>()
        val suite = QaSuite("demo")
        suite.check("c", "third", dependsOn = setOf("b")) {
            order += "c"
            CheckResult.pass("c", "third")
        }
        suite.check("a", "first") {
            order += "a"
            CheckResult.fail("a", "first", "boom")
        }
        suite.check("b", "second", dependsOn = setOf("a")) {
            order += "b"
            CheckResult.pass("b", "second")
        }
        val report = suite.run()
        assertEquals(listOf("a"), order)
        assertEquals(QaVerdict.FAIL, report.verdict)
        assertEquals(QaVerdict.SKIPPED, report.byId("b")!!.verdict)
        assertEquals(QaVerdict.SKIPPED, report.byId("c")!!.verdict)
        assertEquals(1, report.exitCode())
    }

    @Test
    fun suiteIsolatesThrowingChecks() {
        val suite = QaSuite("demo")
        suite.check("ok", "ok") { CheckResult.pass("ok", "ok") }
        suite.check("bad", "bad") { throw IllegalStateException("kaboom") }
        val report = suite.run()
        assertEquals(QaVerdict.PASS, report.byId("ok")!!.verdict)
        assertEquals(QaVerdict.ERROR, report.byId("bad")!!.verdict)
        assertEquals(2, report.exitCode())
    }

    @Test
    fun suiteTagSelectionPullsDependencies() {
        val suite = QaSuite("demo")
        suite.check("base", "base") { CheckResult.pass("base", "base") }
        suite.check("visual", "visual", tags = setOf("visual"), dependsOn = setOf("base")) {
            CheckResult.pass("visual", "visual")
        }
        suite.check("audio", "audio", tags = setOf("audio")) {
            CheckResult.pass("audio", "audio")
        }
        val report = suite.run(tagFilter = setOf("visual"))
        assertEquals(setOf("base", "visual"), report.results.map { it.id }.toSet())
    }

    @Test
    fun suiteDetectsCycles() {
        val suite = QaSuite("demo")
        suite.check("a", "a", dependsOn = setOf("b")) { CheckResult.pass("a", "a") }
        suite.check("b", "b", dependsOn = setOf("a")) { CheckResult.pass("b", "b") }
        assertThrows(IllegalArgumentException::class.java) { suite.run() }
    }

    @Test
    fun reportersRenderAllFormats() {
        val report =
            QaReport(
                "demo",
                listOf(
                    CheckResult.pass("ok", "fine"),
                    CheckResult.fail(
                        "bad",
                        "broken <thing>",
                        "it broke | badly",
                        measurements = listOf(Measurement("x", 1.5, "ms", "<= 1", false)),
                    ),
                ),
            )
        assertTrue(QaReporters.text(report).contains("[FAIL] bad"))
        assertTrue(QaReporters.markdown(report).contains("broken <thing>"))
        val json = QaReporters.json(report)
        assertTrue(json.contains("\"verdict\":\"FAIL\""), json)
        val xml = QaReporters.junitXml(report)
        assertTrue(xml.contains("failures=\"1\""), xml)
        assertTrue(xml.contains("&lt;thing&gt;"), xml)
        val annotations = QaReporters.githubAnnotations(report)
        assertTrue(annotations.startsWith("::error"), annotations)
    }

    @Test
    fun reportComparisonFindsRegressions() {
        val before =
            QaReport(
                "s",
                listOf(
                    CheckResult.pass("a", "a"),
                    CheckResult.fail("b", "b", "x"),
                    CheckResult.pass("gone", "gone"),
                ),
            )
        val after =
            QaReport(
                "s",
                listOf(
                    CheckResult.fail("a", "a", "y"),
                    CheckResult.pass("b", "b"),
                    CheckResult.pass("new", "new"),
                ),
            )
        val comparison = compareReports(before, after)
        assertEquals(listOf("a"), comparison.regressed)
        assertEquals(listOf("b"), comparison.improved)
        assertEquals(listOf("new"), comparison.added)
        assertEquals(listOf("gone"), comparison.removed)
        assertTrue(comparison.hasRegressions)
    }

    @Test
    fun flakinessTracker() {
        val tracker = FlakinessTracker(windowSize = 20)
        repeat(10) { i ->
            val verdict = if (i % 2 == 0) QaVerdict.PASS else QaVerdict.FAIL
            tracker.record(
                QaReport(
                    "s",
                    listOf(
                        CheckResult("flaky", "flaky", verdict),
                        CheckResult.pass("stable", "stable"),
                    ),
                ),
            )
        }
        assertTrue(tracker.flipRate("flaky") > 0.9)
        assertEquals(0.0, tracker.flipRate("stable"), 1e-9)
        assertEquals(listOf("flaky"), tracker.quarantineCandidates().map { it.first })
        assertFalse(tracker.quarantineCandidates().any { it.first == "stable" })
    }
}
