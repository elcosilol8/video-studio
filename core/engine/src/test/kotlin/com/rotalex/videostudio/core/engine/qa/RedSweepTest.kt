package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RedSweepTest {
    private fun span(
        name: String,
        start: Long,
        duration: Long,
        error: Boolean = false,
    ): Span =
        Span(
            TraceContext.seeded(start + duration),
            name,
            startEpochMs = start,
            endEpochMs = start + duration,
            status = if (error) SpanStatus.ERROR else SpanStatus.OK,
        )

    @Test
    fun redMetricsFromSpans() {
        val spans =
            (0 until 20).map { i ->
                span("render", i * 1000L, duration = 100L + i, error = i < 2)
            } + (0 until 5).map { i -> span("encode", i * 1000L, duration = 5000L) }
        val metrics = RedMetricsCalculator.fromSpans(spans, 0, 60_000)
        assertEquals(2, metrics.size)
        val render = metrics.single { it.operation == "render" }
        assertEquals(20, render.requests)
        assertEquals(2, render.errors)
        assertEquals(0.1, render.errorRate, 1e-9)
        assertTrue(render.p95DurationMs >= render.p50DurationMs)
        assertEquals(10.0, RedMetricsCalculator.burnRate(render, 0.99), 0.01)
        val breaches = RedMetricsCalculator.breaches(metrics, maxErrorRate = 0.01, minRequests = 10)
        assertEquals(listOf("render"), breaches.map { it.operation })
    }

    @Test
    fun redMetricsPublishAndLogRates() {
        val registry = MetricsRegistry()
        val metrics =
            listOf(
                RedMetrics("render", 100, 3, 0.03, 2.0, 120.0, 100.0, 200.0, 300.0),
            )
        RedMetricsCalculator.publishTo(metrics, registry)
        assertTrue(registry.prometheusExposition().contains("operation_requests_total"))
        val logs =
            listOf(
                LogRecord(0, LogLevel.ERROR, "encode", "x"),
                LogRecord(1, LogLevel.INFO, "encode", "y"),
                LogRecord(2, LogLevel.INFO, "render", "z"),
            )
        val rates = RedMetricsCalculator.errorRatesFromLogs(logs)
        assertEquals("encode" to 0.5, rates.first())
    }

    private fun cell(
        params: Map<String, String>,
        hash: Long,
        blank: Boolean = false,
        timeMs: Double = 10.0,
    ): SweepCell =
        SweepCell(
            parameters = params,
            frame =
                if (blank) {
                    ArgbFrame.solid(16, 16, ArgbFrame.packArgb(255, 0, 0, 0))
                } else {
                    ArgbFrame.of(16, 16) { x, y -> ArgbFrame.packArgb(255, x * 16, y * 16, 99) }
                },
            renderHash = hash,
            frameTimeMs = timeMs,
        )

    @Test
    fun sweepPassesHealthyGrid() {
        val cells =
            SweepQa
                .grid(
                    mapOf("theme" to listOf("dark", "light"), "density" to listOf("low", "high")),
                ).mapIndexed { index, params -> cell(params, hash = index.toLong()) }
        val report = SweepQa.evaluate("neon", cells)
        assertEquals(QaVerdict.PASS, report.verdict, report.problems.toString())
        assertEquals(4, report.distinctRenders)
        assertEquals(QaVerdict.PASS, SweepQa.toCheckResult(report).verdict)
    }

    @Test
    fun sweepCatchesDeadParametersBlankAndSlow() {
        val dead =
            listOf(
                cell(mapOf("theme" to "dark"), hash = 7L),
                cell(mapOf("theme" to "light"), hash = 7L),
                cell(mapOf("theme" to "neon"), hash = 7L, blank = true),
                cell(mapOf("theme" to "poster"), hash = 7L, timeMs = 90.0),
            )
        val report = SweepQa.evaluate("broken", dead)
        assertEquals(QaVerdict.FAIL, report.verdict)
        assertTrue(report.problems.any { it.contains("blank") }, report.problems.toString())
        assertTrue(report.problems.any { it.contains("distinct") }, report.problems.toString())
        assertTrue(report.problems.any { it.contains("slowest") }, report.problems.toString())
        assertEquals(1, report.duplicateCells.size)
    }

    @Test
    fun gridCapAndSampling() {
        assertThrows(IllegalArgumentException::class.java) {
            SweepQa.grid(
                mapOf(
                    "a" to (1..20).map { it.toString() },
                    "b" to (1..20).map { it.toString() },
                ),
                maxCells = 100,
            )
        }
        val sampled =
            SweepQa.sampledGrid(
                mapOf("a" to (1..20).map { it.toString() }, "b" to (1..20).map { it.toString() }),
                sampleCount = 25,
                seed = 3L,
            )
        assertEquals(25, sampled.size)
        assertEquals(25, sampled.toSet().size)
        assertEquals(
            sampled,
            SweepQa.sampledGrid(
                mapOf("a" to (1..20).map { it.toString() }, "b" to (1..20).map { it.toString() }),
                sampleCount = 25,
                seed = 3L,
            ),
        )
    }
}
