package com.rotalex.videostudio.core.engine.engine2.diag

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagTest {
    @Test
    fun tracerTreeAndSummary() {
        val tracer = Tracer()
        val root = tracer.startSpan("render", "trace-1", null, LogicalTime(0))
        val child = tracer.startSpan("encode", "trace-1", root.id, LogicalTime(100))
        tracer.addEvent(child.id, "segment-done", LogicalTime(500))
        tracer.endSpan(child.id, LogicalTime(900))
        tracer.endSpan(root.id, LogicalTime(1000))
        val rendered = tracer.renderTrace("trace-1")
        assertTrue(rendered.contains("render"))
        assertTrue(rendered.contains("encode"))
        assertTrue(rendered.contains("segment-done"))
        val summary = tracer.summarize()
        assertEquals(2, summary.size)
        assertTrue(tracer.openSpans().isEmpty())
    }

    @Test
    fun structuredLogFiltering() {
        val log = StructuredLog(minLevel = LogLevel.WARN)
        log.info(LogicalTime(0), "engine", "started")
        log.warn(LogicalTime(1), "engine", "slow")
        log.error(LogicalTime(2), "cas", "corrupt")
        assertEquals(2, log.records().size)
        assertEquals(1L, log.dropped())
        assertEquals(1, log.errors().size)
        assertTrue(log.render().contains("[cas] corrupt"))
    }

    @Test
    fun alertFiresAfterDurationAndResolves() {
        val engine =
            AlertEngine(
                listOf(
                    AlertRule(
                        "queue",
                        "queued",
                        Comparison.ABOVE,
                        100.0,
                        forMillis = 1000,
                        cooldownMillis = 5000,
                        severity = AlertSeverity.WARN,
                        message = "queue high",
                    ),
                ),
            )
        assertTrue(engine.evaluate("queued", 150.0, LogicalTime(0)).isEmpty())
        assertEquals(AlertState.PENDING, engine.stateOf("queue"))
        assertTrue(engine.evaluate("queued", 150.0, LogicalTime(500)).isEmpty())
        val fired = engine.evaluate("queued", 160.0, LogicalTime(1500))
        assertEquals(1, fired.size)
        assertEquals(AlertState.FIRING, engine.stateOf("queue"))
        assertEquals(1, engine.activeAlerts().size)
        val resolved = engine.evaluate("queued", 50.0, LogicalTime(2000))
        assertEquals(AlertState.RESOLVED, resolved.first().state)
        assertTrue(engine.activeAlerts().isEmpty())
        // Cooldown suppresses immediate refire.
        assertTrue(engine.evaluate("queued", 200.0, LogicalTime(2500)).isEmpty())
        assertEquals(AlertState.RESOLVED, engine.stateOf("queue"))
    }

    @Test
    fun alertPendingResetsWhenValueRecovers() {
        val engine = AlertEngine.engineDefaults()
        engine.evaluate("queued_tasks", 6000.0, LogicalTime(0))
        assertEquals(AlertState.PENDING, engine.stateOf("queue-depth"))
        engine.evaluate("queued_tasks", 10.0, LogicalTime(1000))
        assertEquals(AlertState.INACTIVE, engine.stateOf("queue-depth"))
        // Swap alert fires immediately (forMillis=0).
        val fired = engine.evaluate("swap_pages_per_minute", 5.0, LogicalTime(2000))
        assertEquals(1, fired.size)
        assertEquals(AlertSeverity.CRITICAL, fired.first().severity)
        assertFalse(engine.render().isEmpty())
    }
}
