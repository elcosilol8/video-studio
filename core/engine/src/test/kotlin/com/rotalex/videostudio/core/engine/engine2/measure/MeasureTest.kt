package com.rotalex.videostudio.core.engine.engine2.measure

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MeasureTest {
    private fun fingerprint(cpu: String = "cpu-a"): EnvFingerprint =
        EnvFingerprint(
            cpuModel = cpu,
            cores = 8,
            totalRamBytes = 16L * 1024 * 1024 * 1024,
            osName = "Linux",
            osVersion = "6.8",
            jvmVersion = "21",
            engineVersion = "2.0.0",
            storageKind = "nvme",
        )

    private fun measurement(
        name: String,
        durations: List<Double>,
        swap: Boolean = false,
        env: EnvFingerprint = fingerprint(),
    ): Measurement {
        val builder = MeasurementBuilder(name, env)
        builder.sampleMillis(999.0, LogicalTime(0), warmup = true)
        durations.forEachIndexed { i, duration ->
            builder.sampleMillis(
                duration,
                LogicalTime(i * 1000L),
                swapInPages = if (swap && i == 2) 10 else 0,
            )
        }
        return builder.build()
    }

    private val stable = listOf(100.0, 101.0, 99.0, 100.5, 99.5, 100.2, 99.8, 100.1, 99.9)

    @Test
    fun validMeasurementSummary() {
        val m = measurement("render", stable)
        assertTrue(m.isValid)
        val summary = m.summary().valueOrNull()!!
        assertEquals(9, summary.count)
        assertEquals(100.0, summary.medianMillis, 1.0)
        assertEquals(1, m.warmupCount)
    }

    @Test
    fun swapInvalidatesMeasurement() {
        val m = measurement("render", stable, swap = true)
        assertFalse(m.isValid)
        assertTrue(InvalidReason.SWAP_ACTIVITY in m.invalidReasons())
        assertFalse(m.summary().isOk)
    }

    @Test
    fun tooFewAndVarianceInvalid() {
        assertFalse(measurement("x", listOf(100.0, 101.0)).isValid)
        val noisy = measurement("x", listOf(10.0, 200.0, 15.0, 300.0, 12.0, 250.0, 11.0, 280.0, 13.0))
        assertTrue(InvalidReason.EXCESSIVE_VARIANCE in noisy.invalidReasons())
    }

    @Test
    fun gcDominatedInvalid() {
        val builder = MeasurementBuilder("gc", fingerprint())
        repeat(9) { i ->
            builder.sampleMillis(100.0, LogicalTime(i * 1000L), gcMillis = 50)
        }
        val m = builder.build()
        assertTrue(InvalidReason.GC_DOMINATED in m.invalidReasons())
    }

    @Test
    fun regressionImprovementAndRegression() {
        val baseline = measurement("base", stable)
        val faster = measurement("fast", stable.map { it * 0.5 })
        val comparison = Regression.compare(baseline, faster).valueOrNull()!!
        assertEquals(Verdict.IMPROVEMENT, comparison.verdict)
        assertEquals(2.0, comparison.speedup, 0.05)
        val slower = measurement("slow", stable.map { it * 1.5 })
        assertEquals(Verdict.REGRESSION, Regression.compare(baseline, slower).valueOrNull()?.verdict)
        val same = measurement("same", stable.map { it * 1.001 })
        assertEquals(Verdict.NO_CHANGE, Regression.compare(baseline, same).valueOrNull()?.verdict)
    }

    @Test
    fun comparisonRejectsInvalidOrForeignEnv() {
        val baseline = measurement("base", stable)
        val swapped = measurement("cand", stable.map { it * 0.5 }, swap = true)
        assertFalse(Regression.compare(baseline, swapped).isOk)
        val foreign = measurement("cand", stable.map { it * 0.5 }, env = fingerprint(cpu = "cpu-b"))
        assertFalse(Regression.compare(baseline, foreign).isOk)
    }

    @Test
    fun benchPlanInterleaves() {
        val plan = BenchPlan(warmupRounds = 1, measuredRounds = 3)
        val steps = plan.steps()
        assertEquals(8, steps.size)
        assertTrue(steps.take(2).all { it.warmup })
        // AB then BA alternation in measured rounds.
        val measured = steps.filter { !it.warmup }
        assertEquals(BenchPlan.Side.A, measured[0].side)
        assertEquals(BenchPlan.Side.B, measured[2].side)
    }

    @Test
    fun stoppingRule() {
        val rule = StoppingRule(minSamples = 5, maxSamples = 20, targetRelativeMad = 0.02)
        assertEquals(StoppingRule.Decision.CONTINUE, rule.decide(listOf(100.0, 101.0)))
        assertEquals(
            StoppingRule.Decision.STOP_STABLE,
            rule.decide(listOf(100.0, 100.5, 99.5, 100.2, 99.8, 100.1)),
        )
        assertEquals(
            StoppingRule.Decision.STOP_CAP,
            rule.decide(List(20) { 100.0 + it }),
        )
    }

    @Test
    fun perfBudgetUsesP95AndValidity() {
        val budget = PerfBudget("frame", BudgetKind.FRAME_MILLIS, limit = 33.0)
        val ok = measurement("frame", List(9) { 20.0 + it * 0.1 })
        assertEquals(BudgetStatus.PASS, PerfBudgets.checkMeasurement(budget, ok).status)
        val swapped = measurement("frame", List(9) { 20.0 }, swap = true)
        assertEquals(BudgetStatus.UNMEASURABLE, PerfBudgets.checkMeasurement(budget, swapped).status)
        val slow = measurement("frame", List(9) { 50.0 })
        assertEquals(BudgetStatus.FAIL, PerfBudgets.checkMeasurement(budget, slow).status)
        val hitRate = PerfBudget("cache", BudgetKind.CACHE_HIT_RATE_MIN, limit = 0.5)
        assertEquals(BudgetStatus.PASS, PerfBudgets.checkValue(hitRate, 0.8, "").status)
        assertEquals(BudgetStatus.FAIL, PerfBudgets.checkValue(hitRate, 0.2, "").status)
    }

    @Test
    fun throughputModel() {
        assertEquals(1000.0, ThroughputModel.predictedMillis(100, 10.0, 1), 1e-9)
        assertEquals(250.0, ThroughputModel.predictedMillis(100, 10.0, 4), 1e-9)
        assertEquals(4, ThroughputModel.workersForDeadline(100, 10.0, 300.0, 16))
        assertEquals(null, ThroughputModel.workersForDeadline(100, 10.0, 10.0, 4, encodeMillis = 50.0))
        assertTrue(ThroughputModel.amdahlSpeedup(4, 0.1) < 4.0)
        assertEquals(1.0, ThroughputModel.amdahlSpeedup(1, 0.5), 1e-9)
    }

    @Test
    fun profilerHotspotsAndFolded() {
        val profiler = Profiler()
        repeat(70) { profiler.add(StackSample(listOf("main", "render", "blur"))) }
        repeat(30) { profiler.add(StackSample(listOf("main", "render", "composite"))) }
        val hotspots = profiler.hotspots(2)
        assertEquals("blur", hotspots.first().function)
        assertEquals(0.7, hotspots.first().selfFraction, 1e-9)
        assertTrue(profiler.foldedStacks().contains("main;render;blur 70"))
        assertEquals(100L, profiler.totalNanos())
    }

    @Test
    fun memoryLeakSuspects() {
        val snapshots =
            (0..4).map { i ->
                MemorySnapshot(
                    atMillis = i * 1000L,
                    heapUsedBytes = 100_000_000L + i * 10_000_000L,
                    sites =
                        listOf(
                            AllocationSite("cache", 1_000_000L + i * 2_000_000L, 100),
                            AllocationSite("temp", 5_000_000L, 100),
                        ),
                )
            }
        val suspects = MemoryAnalyzer.leakSuspects(snapshots)
        assertEquals(listOf("cache"), suspects.map { it.site })
        assertTrue(MemoryAnalyzer.heapTrendMillis(snapshots) > 0)
    }

    @Test
    fun calibrationFromValidMeasurements() {
        val ops =
            mapOf(
                "composite" to measurement("composite", stable),
                "blur" to measurement("blur", stable.map { it * 0.2 }),
            )
        val model = Calibrator.calibrate(ops, null, 0, 1_000_000, LogicalTime(0)).valueOrNull()!!
        assertEquals(100.0, model.millisPerFrame("composite")!!, 1.0)
        assertFalse(Calibrator.isStale(model, fingerprint()))
        assertTrue(Calibrator.isStale(model, fingerprint(cpu = "other")))
        val invalid =
            Calibrator.calibrate(
                mapOf("x" to measurement("x", stable, swap = true)),
                null,
                0,
                1,
                LogicalTime(0),
            )
        assertFalse(invalid.isOk)
    }
}
