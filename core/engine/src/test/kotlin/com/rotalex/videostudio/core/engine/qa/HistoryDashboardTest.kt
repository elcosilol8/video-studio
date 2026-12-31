package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistoryDashboardTest {
    private fun report(
        verdict: QaVerdict,
        failed: List<String>,
        at: Long,
    ): QaReport =
        QaReport(
            "gate",
            failed.map { CheckResult.fail(it, it, "broken") } +
                listOf(CheckResult.pass("ok", "ok")),
            startedAtEpochMs = at,
        )

    @Test
    fun runHistoryQueries() {
        val history = QaRunHistory()
        history.record(QaRunRecord.of("r1", report(QaVerdict.PASS, emptyList(), 1000), "input-a", "sha1"))
        history.record(QaRunRecord.of("r2", report(QaVerdict.FAIL, listOf("audio"), 2000), "input-a", "sha2"))
        history.record(QaRunRecord.of("r3", report(QaVerdict.FAIL, listOf("audio", "palette"), 3000), "input-b", "sha3"))
        assertEquals(3, history.size)
        assertEquals("r2", history.firstFailureOf("audio")!!.runId)
        assertEquals(2, history.currentFailureStreak("audio"))
        assertEquals(1, history.currentFailureStreak("palette"))
        assertEquals(0, history.currentFailureStreak("never"))
        assertEquals(1.0 / 3.0, history.passRate("gate"), 1e-9)
        assertEquals("audio" to 2, history.mostFailingChecks().first())
    }

    @Test
    fun runHistorySerialisationRoundTrips() {
        val history = QaRunHistory()
        history.record(QaRunRecord.of("r1", report(QaVerdict.FAIL, listOf("audio"), 1000), "input", "sha1"))
        val (parsed, malformed) = QaRunHistory.parse(history.serialize() + "\ngarbage")
        assertEquals(1, malformed)
        assertEquals(1, parsed.size)
        assertEquals(listOf("audio"), parsed.all().single().failedCheckIds)
        assertEquals(history.all().single().inputFingerprint, parsed.all().single().inputFingerprint)
    }

    @Test
    fun dashboardComposesSources() {
        val healthRegistry = HealthRegistry()
        healthRegistry.register("disk") { HealthCheckResult("disk", HealthStatus.UP) }
        val engine = AlertEngine()
        engine.addRule(AlertRule("queue", "queue_depth", 10.0, severity = Severity.HIGH))
        engine.evaluate("queue", 50.0, 1000)
        val metrics = MetricsRegistry()
        metrics.counter("renders_total").inc()
        val series = TimeSeriesStore()
        repeat(10) { series.record("frame_ms", it * 1000L, 10.0 + it) }
        val history = QaRunHistory()
        history.record(QaRunRecord.of("r1", report(QaVerdict.PASS, emptyList(), 1000), "input"))
        val snapshot =
            DashboardBuilder.build(
                nowEpochMs = 5000,
                health = healthRegistry.runAll(5000),
                alertEngine = engine,
                metrics = metrics,
                timeSeries = series,
                recentLogs = listOf(LogRecord(4000, LogLevel.ERROR, "encode", "failed")),
                qaHistory = history,
            )
        assertEquals(HealthStatus.DEGRADED, snapshot.overallStatus)
        assertEquals(listOf("queue"), snapshot.firingAlerts)
        assertTrue(snapshot.panels.any { it.id == "series:frame_ms" && it.sparkline.isNotEmpty() })
        assertTrue(snapshot.renderText().contains("firing alerts: queue"))
        assertTrue(snapshot.toJson().contains("\"status\":\"DEGRADED\""))
        assertEquals(1, snapshot.recentErrors.size)
    }

    @Test
    fun dashboardWithNoSourcesIsUnknown() {
        val snapshot = DashboardBuilder.build(nowEpochMs = 0)
        assertEquals(HealthStatus.UNKNOWN, snapshot.overallStatus)
        assertTrue(snapshot.panels.isEmpty())
    }

    @Test
    fun qaTypesEdgeCases() {
        assertEquals(QaVerdict.ERROR, QaVerdict.FAIL.combine(QaVerdict.ERROR))
        assertEquals(QaVerdict.PASS, QaVerdict.SKIPPED.combine(QaVerdict.PASS))
        assertEquals(QaVerdict.SKIPPED, QaVerdict.SKIPPED.combine(QaVerdict.SKIPPED))
        assertEquals(Severity.HIGH, Severity.maxOf(Severity.LOW, Severity.HIGH))
        assertEquals(Severity.MEDIUM, Severity.parse("medium"))
        val rect = PixelRect(10, 10, 100, 50)
        assertEquals(PixelRect(60, 30, 50, 30), rect.intersect(PixelRect(60, 30, 100, 100)))
        assertTrue(rect.contains(10, 10))
        assertTrue(!rect.contains(110, 10))
        assertEquals(rect, PixelRect.parse("10,10,100,50"))
        assertNull(PixelRect.parse("junk"))
        val range = DoubleRange(-15.5, -13.5)
        assertTrue(-14.0 in range)
        assertEquals(-1.0, range.violation(-16.5), 1e-9)
        assertEquals(0.0, range.violation(-14.0), 1e-9)
        assertEquals("3.14", QaMath.formatFixed(3.14159, 2))
        assertEquals("-0.50", QaMath.formatFixed(-0.5, 2))
        assertEquals(50.0, QaMath.percentile(DoubleArray(101) { it.toDouble() }, 50.0), 1e-9)
    }

    @Test
    fun jsonEscapeRoundTrips() {
        val raw = "quote \" backslash \\ newline \n tab \t unicode á"
        assertEquals(raw, JsonEscape.unescape(JsonEscape.escape(raw)))
        assertEquals("\"a\"", JsonEscape.quoted("a"))
    }

    @Test
    fun reportExitCodesAndBlocking() {
        val warnings = QaReport("s", listOf(CheckResult.warn("w", "w", "careful")))
        assertEquals(0, warnings.exitCode())
        assertEquals(3, warnings.exitCode(warningsAsFailures = true))
        val mixed =
            QaReport(
                "s",
                listOf(
                    CheckResult.fail("low", "low", "x", Severity.LOW),
                    CheckResult.fail("crit", "crit", "y", Severity.CRITICAL),
                ),
            )
        assertEquals(listOf("crit", "low"), mixed.blockingFailures().map { it.id })
        assertEquals(listOf("crit"), mixed.blockingFailures(Severity.HIGH).map { it.id })
        assertNotNull(mixed.byId("low"))
    }
}
