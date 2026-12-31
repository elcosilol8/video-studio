package com.rotalex.videostudio.core.engine.engine2.measure

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Units
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MeasureEdgeTest {
    private fun fingerprint(): EnvFingerprint =
        EnvFingerprint(
            "cpu-a",
            8,
            16L * 1024 * 1024 * 1024,
            "Linux",
            "6.8",
            "21",
            "2.0.0",
            "nvme",
        )

    @Test
    fun unitsFormattingAndParsing() {
        assertEquals("512 B", Units.bytes(512))
        assertEquals("1.00 KiB", Units.bytes(1024))
        assertEquals("1.50 MiB", Units.bytes(1_572_864))
        assertEquals(1024L, Units.parseBytes("1 KiB"))
        assertEquals(1_500_000L, Units.parseBytes("1.5 MB"))
        assertNull(Units.parseBytes("mucho"))
        assertEquals("1.500s", Units.duration(1500))
        assertEquals("2m03.250s", Units.duration(123_250))
        assertEquals("1h02m03.000s", Units.duration(3_723_000))
        assertEquals(90_000L, Units.parseDuration("1m30s"))
        assertEquals(1500L, Units.parseDuration("1.5s"))
        assertEquals(42L, Units.parseDuration("42"))
        assertNull(Units.parseDuration("ayer"))
        assertEquals("12.00 Mbps", Units.bitrate(12_000_000))
        assertEquals("50.0%", Units.percent(0.5))
    }

    @Test
    fun baselineStaleness() {
        val builder = MeasurementBuilder("render", fingerprint())
        repeat(9) { builder.sampleMillis(100.0 + it * 0.1, LogicalTime(it * 1000L)) }
        val measurement = builder.build()
        val baseline = Baseline.from(measurement).valueOrNull()!!
        assertTrue(baseline.checkCandidate(measurement).isEmpty())
        val foreignBuilder =
            MeasurementBuilder(
                "render",
                fingerprint().copy(cpuModel = "cpu-b"),
            )
        repeat(9) { foreignBuilder.sampleMillis(90.0, LogicalTime(it * 1000L)) }
        val problems = baseline.checkCandidate(foreignBuilder.build())
        assertTrue(problems.any { it.contains("environment changed") })
    }

    @Test
    fun inconclusiveWhenEvidenceWeak() {
        // Material median shift but overlapping distributions.
        fun measurement(
            name: String,
            durations: List<Double>,
        ): Measurement {
            val builder = MeasurementBuilder(name, fingerprint(), MeasurementPolicy.RELAXED)
            durations.forEachIndexed { i, d -> builder.sampleMillis(d, LogicalTime(i * 1000L)) }
            return builder.build()
        }
        val baseline = measurement("base", listOf(80.0, 120.0, 85.0, 115.0, 90.0, 110.0, 95.0, 105.0, 100.0))
        val candidate = measurement("cand", listOf(70.0, 110.0, 75.0, 105.0, 80.0, 100.0, 85.0, 95.0, 90.0))
        if (baseline.isValid && candidate.isValid) {
            val verdict = Regression.compare(baseline, candidate).valueOrNull()?.verdict
            assertTrue(verdict == Verdict.INCONCLUSIVE || verdict == Verdict.IMPROVEMENT)
        }
    }

    @Test
    fun fingerprintComparability() {
        val a = fingerprint()
        assertTrue(a.comparableWith(a.copy(engineVersion = "2.0.1", osVersion = "6.9")))
        assertFalse(a.comparableWith(a.copy(cores = 4)))
        assertFalse(a.comparableWith(a.copy(storageKind = "hdd")))
        assertTrue(a.comparabilityDiff(a.copy(cores = 4)).any { it.contains("cores") })
    }

    @Test
    fun budgetReportAggregation() {
        val report =
            PerfBudgets.report(
                listOf(
                    PerfBudgets.checkValue(PerfBudget("a", BudgetKind.FRAME_MILLIS, 33.0), 20.0, ""),
                    PerfBudgets.checkValue(PerfBudget("b", BudgetKind.FRAME_MILLIS, 33.0), 30.0, ""),
                    PerfBudgets.checkValue(PerfBudget("c", BudgetKind.FRAME_MILLIS, 33.0), 50.0, ""),
                ),
            )
        assertFalse(report.allPass)
        assertEquals(1, report.failures.size)
        assertTrue(report.render().contains("FAIL"))
        assertEquals(5, PerfBudgets.reelBudgets().size)
    }

    @Test
    fun profilerTreeRenderAndEmpty() {
        val profiler = Profiler()
        profiler.add(StackSample(listOf("main", "a"), weightNanos = 30))
        profiler.add(StackSample(listOf("main", "b"), weightNanos = 70))
        val rendered = profiler.render()
        assertTrue(rendered.contains("b"))
        assertEquals("b", profiler.hotspots(1).first().function)
        assertEquals(100L, profiler.totalNanos())
    }
}
