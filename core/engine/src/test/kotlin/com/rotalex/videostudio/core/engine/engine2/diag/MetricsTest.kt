package com.rotalex.videostudio.core.engine.engine2.diag

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MetricsTest {

    @Test
    fun countersGaugesHistograms() {
        val registry = MetricsRegistry()
        registry.increment("renders_total", mapOf("account" to "cuenta-a"))
        registry.increment("renders_total", mapOf("account" to "cuenta-a"), by = 4)
        registry.increment("renders_total", mapOf("account" to "cuenta-b"))
        assertEquals(5L, registry.counter("renders_total", mapOf("account" to "cuenta-a")))
        assertEquals(1L, registry.counter("renders_total", mapOf("account" to "cuenta-b")))

        registry.setGauge("queue_depth", 12.0)
        registry.addGauge("queue_depth", -2.0)
        assertEquals(10.0, registry.gauge("queue_depth")!!, 1e-9)

        repeat(100) { registry.observe("chunk_millis", (it + 1).toDouble()) }
        val histogram = registry.histogram("chunk_millis")!!
        assertEquals(100, histogram.count)
        assertEquals(50.5, histogram.median, 1e-9)
        assertTrue(histogram.p95 >= 95.0)
        assertEquals(100.0, histogram.max, 1e-9)
    }

    @Test
    fun prometheusRenderSortedAndLabeled() {
        val registry = MetricsRegistry()
        registry.increment("zeta_total")
        registry.increment("alpha_total", mapOf("account" to "cuenta-a"))
        registry.setGauge("queue_depth", 3.0)
        registry.observe("chunk_millis", 42.0)
        val rendered = registry.renderPrometheus()
        val lines = rendered.lines().filter { it.isNotBlank() }
        assertTrue(lines.first().startsWith("alpha_total{account=\"cuenta-a\"} 1"))
        assertTrue(rendered.contains("chunk_millis_count 1"))
        assertTrue(rendered.contains("queue_depth 3.0"))
        val snapshot = registry.snapshot(LogicalTime(1000))
        assertEquals(1000L, snapshot.at.millis)
        assertEquals(1, snapshot.histograms.size)
    }
}
