package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ObservabilityTest {
    @Test
    fun logRecordJsonAndLogfmt() {
        val record =
            LogRecord(
                timestampEpochMs = 1000,
                level = LogLevel.INFO,
                logger = "render.chunk",
                message = "chunk done",
                fields = mapOf("chunk" to logNum(3), "account" to logText("acc-1")),
                traceId = "abc123",
            )
        val json = record.toJsonLine()
        assertTrue(json.contains("\"level\":\"INFO\""), json)
        assertTrue(json.contains("\"chunk\":3"), json)
        val logfmt = record.toLogfmt()
        assertTrue(logfmt.contains("level=info"), logfmt)
        assertTrue(logfmt.contains("msg=\"chunk done\""), logfmt)
    }

    @Test
    fun logLineParserRoundTrips() {
        val record =
            LogRecord(
                123456,
                LogLevel.WARN,
                "encode",
                "slow \"quoted\" message",
                traceId = "trace-1",
                sequence = 7,
            )
        val parsed = LogLineParser.parseLine(record.toJsonLine())
        assertNotNull(parsed)
        assertEquals(123456L, parsed!!.timestampEpochMs)
        assertEquals(LogLevel.WARN, parsed.level)
        assertEquals("slow \"quoted\" message", parsed.message)
        assertEquals("trace-1", parsed.traceId)
        val outcome = LogLineParser.parse(record.toJsonLine() + "\nnot json\n")
        assertEquals(1, outcome.records.size)
        assertEquals(1, outcome.malformedLines)
    }

    @Test
    fun redactorMasksSecrets() {
        val redactor = Redactor()
        assertTrue(redactor.isSensitiveField("api_token"))
        assertFalse(redactor.isSensitiveField("chunk_index"))
        val text =
            redactor.redactText(
                "auth Bearer abcdefgh12345678 for jessica@example.com at /home/jessica/project",
            )
        assertFalse(text.contains("abcdefgh12345678"), text)
        assertFalse(text.contains("jessica@example.com"), text)
        assertFalse(text.contains("/home/jessica"), text)
        val record =
            LogRecord(
                0,
                LogLevel.INFO,
                "x",
                "login",
                fields = mapOf("password" to logText("hunter2"), "user" to logText("jessica")),
            ).redacted(redactor)
        assertEquals("***", record.fields.getValue("password").renderText())
        assertEquals("jessica", record.fields.getValue("user").renderText())
    }

    @Test
    fun ringBufferDropsOldestAndCounts() {
        val sink = RingBufferSink(capacity = 3)
        repeat(5) { i ->
            sink.emit(LogRecord(i.toLong(), LogLevel.INFO, "x", "m$i"))
        }
        assertEquals(3, sink.size)
        assertEquals(2L, sink.dropped())
        assertEquals("m4", sink.snapshot().last().message)
        assertEquals(2, sink.since(3).size)
    }

    @Test
    fun samplingIsDeterministicAndKeepsErrors() {
        val policy = SamplingPolicy(infoKeepRate = 0.5, debugKeepRate = 0.0)
        val record = LogRecord(0, LogLevel.INFO, "x", "hello", traceId = "trace-42")
        assertEquals(policy.keep(record), policy.keep(record.copy(timestampEpochMs = 999)))
        assertFalse(policy.keep(LogRecord(0, LogLevel.DEBUG, "x", "dbg")))
        assertTrue(policy.keep(LogRecord(0, LogLevel.ERROR, "x", "err")))
    }

    @Test
    fun rateLimiterSuppressesAndSummarises() {
        val limiter = LogRateLimiter(maxPerWindow = 2, windowMs = 60_000)
        val record = LogRecord(1000, LogLevel.INFO, "render", "progress")
        assertTrue(limiter.allow(record))
        assertTrue(limiter.allow(record))
        assertFalse(limiter.allow(record))
        assertFalse(limiter.allow(record))
        assertEquals(2L, limiter.totalSuppressed())
        // Next window resets.
        assertTrue(limiter.allow(record.copy(timestampEpochMs = 1000 + 60_000)))
        // Errors always pass.
        assertTrue(limiter.allow(LogRecord(1000, LogLevel.ERROR, "render", "progress")))
        assertEquals(1, limiter.suppressionSummaries(2000).size)
    }

    @Test
    fun structuredLoggerAppliesContextAndRedaction() {
        val sink = ListSink()
        val logger =
            StructuredLogger(
                "render",
                sink,
                contextFields = mapOf("account" to logText("acc-1")),
            )
        logger.info("started", 1000, mapOf("token" to logText("secret-value")))
        logger.debug("hidden by level", 1000)
        assertEquals(1, sink.records.size)
        val record = sink.records.single()
        assertEquals("acc-1", record.fields.getValue("account").renderText())
        assertEquals("***", record.fields.getValue("token").renderText())
        val child = logger.child("chunk", mapOf("chunk" to logNum(2)))
        child.warn("slow", 2000)
        assertEquals("render.chunk", sink.records.last().logger)
        assertTrue(sink.records.last().sequence > record.sequence)
    }

    @Test
    fun traceparentRoundTripAndValidation() {
        val context = TraceContext.seeded(42L)
        val header = context.toTraceparent()
        val parsed = TraceContext.parseTraceparent(header)
        assertEquals(context.traceId, parsed!!.traceId)
        assertEquals(context.spanId, parsed.spanId)
        assertTrue(parsed.sampled)
        assertNull(TraceContext.parseTraceparent("garbage"))
        assertNull(TraceContext.parseTraceparent("00-" + "0".repeat(32) + "-" + "1".repeat(16) + "-01"))
        assertNull(TraceContext.parseTraceparent("ff-${context.traceId}-${context.spanId}-01"))
    }

    @Test
    fun tracerBuildsTreeAndAnalysisFindsCriticalPath() {
        val tracer = Tracer(idRng = SplitMix64(1L))
        val root = tracer.startRoot("render", startEpochMs = 0, seed = 9L)
        val plan = tracer.startChild(root, "plan", 0)
        tracer.finish(plan, 100)
        val encode = tracer.startChild(root, "encode", 100)
        val chunk = tracer.startChild(encode, "chunk-0", 100)
        tracer.finish(chunk, 900)
        tracer.finish(encode, 1000)
        tracer.finish(root, 1000)
        val spans = tracer.finished()
        assertEquals(1000L, TraceAnalysis.traceDurationMs(spans))
        val path = TraceAnalysis.criticalPath(spans).map { it.name }
        assertEquals(listOf("render", "encode", "chunk-0"), path)
        val selfTime = TraceAnalysis.selfTimeByName(spans).toMap()
        assertEquals(800L, selfTime.getValue("chunk-0"))
        assertEquals(100L, selfTime.getValue("encode"))
        assertTrue(TraceAnalysis.validate(spans).isEmpty())
        val waterfall = TraceAnalysis.waterfall(spans)
        assertTrue(waterfall.contains("encode"))
    }

    @Test
    fun traceValidationCatchesOrphans() {
        val orphan =
            Span(
                TraceContext("a".repeat(32), "b".repeat(16), parentSpanId = "c".repeat(16)),
                "orphan",
                startEpochMs = 0,
                endEpochMs = 10,
            )
        val problems = TraceAnalysis.validate(listOf(orphan))
        assertTrue(problems.any { it.contains("missing") }, problems.toString())
    }

    @Test
    fun spanStoreEvictsNonErrorsFirst() {
        val store = SpanStore(maxTraces = 2)

        fun span(
            trace: String,
            status: SpanStatus,
        ): Span =
            Span(
                TraceContext(trace.repeat(32).take(32), "1".repeat(16)),
                "op",
                startEpochMs = 0,
                endEpochMs = 10,
                status = status,
            )
        store.add(span("a", SpanStatus.ERROR))
        store.add(span("b", SpanStatus.OK))
        store.add(span("c", SpanStatus.OK))
        assertEquals(2, store.traceCount)
        assertEquals(1, store.tracesWithErrors().size)
        assertEquals(1L, store.evicted())
    }

    @Test
    fun metricsCounterGaugeHistogram() {
        val registry = MetricsRegistry()
        val renders = registry.counter("renders_total", "renders")
        renders.inc(labelsOf("preset" to "neon"))
        renders.inc(labelsOf("preset" to "neon"))
        renders.inc(labelsOf("preset" to "poster"))
        assertEquals(3.0, renders.total(), 1e-9)
        assertEquals(2.0, renders.value(labelsOf("preset" to "neon")), 1e-9)

        val queue = registry.gauge("queue_depth")
        queue.set(5.0)
        queue.add(-2.0)
        assertEquals(3.0, queue.value(), 1e-9)

        val frameTime = registry.histogram("frame_ms", buckets = Histogram.FRAME_MS_BUCKETS)
        repeat(90) { frameTime.observe(10.0) }
        repeat(10) { frameTime.observe(40.0) }
        assertEquals(100L, frameTime.count())
        assertEquals(13.0, frameTime.mean(), 0.01)
        val p50 = frameTime.quantile(0.5)
        assertTrue(p50 in 8.0..12.0, "p50 $p50")
        val cumulative = frameTime.cumulativeBuckets()
        assertEquals(100L, cumulative.last().second)
    }

    @Test
    fun prometheusExpositionShape() {
        val registry = MetricsRegistry()
        registry.counter("renders_total").inc(labelsOf("preset" to "neon"))
        registry.histogram("frame_ms", buckets = Histogram.FRAME_MS_BUCKETS).observe(12.0)
        val text = registry.prometheusExposition()
        assertTrue(text.contains("# TYPE renders_total counter"), text)
        assertTrue(text.contains("renders_total{preset=\"neon\"} 1"), text)
        assertTrue(text.contains("frame_ms_bucket{le=\"+Inf\"} 1"), text)
        assertTrue(text.contains("frame_ms_count 1"), text)
    }

    @Test
    fun cardinalityGuardRefusesNewSeries() {
        val registry = MetricsRegistry(maxSeriesPerMetric = 2)
        assertTrue(registry.incCounter("events", labelsOf("id" to "a")))
        assertTrue(registry.incCounter("events", labelsOf("id" to "b")))
        assertFalse(registry.incCounter("events", labelsOf("id" to "c")))
        assertTrue(registry.incCounter("events", labelsOf("id" to "a")))
        assertEquals(1L, registry.refusedSeriesCount())
    }

    @Test
    fun ewmaAndWindowedRate() {
        val ewma = Ewma(alpha = 0.5)
        ewma.update(10.0)
        ewma.update(10.0)
        ewma.update(10.0)
        assertEquals(10.0, ewma.mean, 1e-9)
        ewma.update(20.0)
        assertTrue(ewma.mean > 10.0)
        assertTrue(ewma.zScore(100.0) > 3.0)

        val rate = WindowedRate(windowMs = 1000, bucketCount = 10)
        repeat(5) { rate.record(5000) }
        assertEquals(5L, rate.countInWindow(5000))
        assertEquals(0L, rate.countInWindow(5000 + 20_000))
    }

    @Test
    fun summaryQuantiles() {
        val summary = Summary("encode_seconds", windowSize = 128)
        for (i in 1..100) summary.observe(i.toDouble())
        assertEquals(100L, summary.count)
        assertEquals(50.5, summary.mean(), 1e-9)
        assertTrue(summary.quantile(0.95) in 94.0..97.0)
    }
}
