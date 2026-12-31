package com.rotalex.videostudio.core.engine.qa

/**
 * Local tracing (number 98): spans for render pipelines
 * (plan -> chunks -> raster -> encode -> publish) with W3C trace-context
 * propagation, so a trace started by the CLI survives into the web backend,
 * the Android app and the MCP server without a vendor SDK.
 *
 * Ids derive from a seeded RNG in tests and from caller-supplied entropy in
 * production; the span model itself is pure data.
 */

public data class TraceContext(
    val traceId: String,
    val spanId: String,
    val sampled: Boolean = true,
    val parentSpanId: String = "",
) {
    init {
        require(isValidTraceId(traceId)) { "invalid trace id: '$traceId'" }
        require(isValidSpanId(spanId)) { "invalid span id: '$spanId'" }
    }

    /** W3C `traceparent` header value: `00-<traceId>-<spanId>-<flags>`. */
    public fun toTraceparent(): String = "00-$traceId-$spanId-${if (sampled) "01" else "00"}"

    public fun child(newSpanId: String): TraceContext = TraceContext(traceId, newSpanId, sampled, parentSpanId = spanId)

    public companion object {
        public fun isValidTraceId(raw: String): Boolean =
            raw.length == 32 &&
                raw.all { it in '0'..'9' || it in 'a'..'f' } &&
                raw.any { it != '0' }

        public fun isValidSpanId(raw: String): Boolean =
            raw.length == 16 &&
                raw.all { it in '0'..'9' || it in 'a'..'f' } &&
                raw.any { it != '0' }

        /** Parses a `traceparent` header; null on anything malformed. */
        public fun parseTraceparent(header: String): TraceContext? {
            val parts = header.trim().split('-')
            if (parts.size != 4) return null
            val (version, traceId, spanId, flags) = parts
            if (version.length != 2 || version == "ff") return null
            if (!isValidTraceId(traceId) || !isValidSpanId(spanId)) return null
            if (flags.length != 2 || flags.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
            val sampled = (flags.toIntOrNull(16) ?: 0) and 1 == 1
            return TraceContext(traceId, spanId, sampled)
        }

        /** Deterministic ids from a seed (tests, replayable renders). */
        public fun seeded(seed: Long): TraceContext {
            val rng = SplitMix64(seed)
            val traceId =
                "%016x%016x"
                    .format(rng.nextLong(), rng.nextLong())
                    .replace(Regex("^0+$"), "00000000000000000000000000000001")
            var spanId = "%016x".format(rng.nextLong())
            if (spanId.all { it == '0' }) spanId = "0000000000000001"
            return TraceContext(traceId, spanId, sampled = true)
        }

        public fun newSpanId(rng: SplitMix64): String {
            var id = "%016x".format(rng.nextLong())
            if (id.all { it == '0' }) id = "0000000000000001"
            return id
        }
    }
}

public enum class SpanKind { INTERNAL, SERVER, CLIENT, PRODUCER, CONSUMER }

public enum class SpanStatus { UNSET, OK, ERROR }

public data class SpanEvent(
    val name: String,
    val timestampEpochMs: Long,
    val attributes: Map<String, LogValue> = emptyMap(),
)

public data class Span(
    val context: TraceContext,
    val name: String,
    val kind: SpanKind = SpanKind.INTERNAL,
    val startEpochMs: Long,
    val endEpochMs: Long = 0L,
    val status: SpanStatus = SpanStatus.UNSET,
    val statusMessage: String = "",
    val attributes: Map<String, LogValue> = emptyMap(),
    val events: List<SpanEvent> = emptyList(),
    val serviceName: String = "video-studio",
) {
    public val traceId: String get() = context.traceId
    public val spanId: String get() = context.spanId
    public val parentSpanId: String get() = context.parentSpanId
    public val finished: Boolean get() = endEpochMs > 0L
    public val durationMs: Long get() = if (finished) maxOf(0L, endEpochMs - startEpochMs) else 0L

    public fun finish(
        endEpochMs: Long,
        status: SpanStatus = SpanStatus.OK,
        message: String = "",
    ): Span = copy(endEpochMs = maxOf(endEpochMs, startEpochMs), status = status, statusMessage = message)

    public fun withAttribute(
        key: String,
        value: LogValue,
    ): Span = copy(attributes = attributes + (key to value))

    public fun withEvent(event: SpanEvent): Span = copy(events = events + event)

    /** One-line JSON export (OTLP-shaped subset, stable key order). */
    public fun toJsonLine(): String =
        buildString {
            append("{\"traceId\":").append(JsonEscape.quoted(traceId))
            append(",\"spanId\":").append(JsonEscape.quoted(spanId))
            if (parentSpanId.isNotEmpty()) {
                append(",\"parentSpanId\":").append(JsonEscape.quoted(parentSpanId))
            }
            append(",\"name\":").append(JsonEscape.quoted(name))
            append(",\"kind\":").append(JsonEscape.quoted(kind.name))
            append(",\"service\":").append(JsonEscape.quoted(serviceName))
            append(",\"startMs\":").append(startEpochMs)
            append(",\"endMs\":").append(endEpochMs)
            append(",\"durationMs\":").append(durationMs)
            append(",\"status\":").append(JsonEscape.quoted(status.name))
            if (statusMessage.isNotEmpty()) {
                append(",\"statusMessage\":").append(JsonEscape.quoted(statusMessage))
            }
            if (attributes.isNotEmpty()) {
                append(",\"attributes\":{")
                attributes.toSortedMap().entries.forEachIndexed { index, (key, value) ->
                    if (index > 0) append(',')
                    append(JsonEscape.quoted(key)).append(':').append(value.renderJson())
                }
                append('}')
            }
            append('}')
        }
}

/**
 * Builds spans with explicit start/end times. The builder is deliberately
 * not thread-confined magic: callers pass contexts explicitly, which keeps
 * async chunk rendering honest about parentage.
 */
public class Tracer(
    public val serviceName: String = "video-studio",
    private val idRng: SplitMix64 = SplitMix64(0x5EEDL),
    private val sink: (Span) -> Unit = {},
) {
    private val finishedSpans = mutableListOf<Span>()

    public fun startRoot(
        name: String,
        startEpochMs: Long,
        seed: Long? = null,
    ): Span {
        val context =
            if (seed != null) {
                TraceContext.seeded(seed)
            } else {
                val traceId = "%016x%016x".format(idRng.nextLong(), idRng.nextLong())
                TraceContext(
                    if (traceId.all { it == '0' }) "00000000000000000000000000000001" else traceId,
                    TraceContext.newSpanId(idRng),
                )
            }
        return Span(context, name, SpanKind.INTERNAL, startEpochMs, serviceName = serviceName)
    }

    public fun startChild(
        parent: Span,
        name: String,
        startEpochMs: Long,
        kind: SpanKind = SpanKind.INTERNAL,
    ): Span =
        Span(
            parent.context.child(TraceContext.newSpanId(idRng)),
            name,
            kind,
            startEpochMs,
            serviceName = serviceName,
        )

    public fun startFromRemote(
        remote: TraceContext,
        name: String,
        startEpochMs: Long,
        kind: SpanKind = SpanKind.SERVER,
    ): Span =
        Span(
            remote.child(TraceContext.newSpanId(idRng)),
            name,
            kind,
            startEpochMs,
            serviceName = serviceName,
        )

    public fun finish(
        span: Span,
        endEpochMs: Long,
        status: SpanStatus = SpanStatus.OK,
        message: String = "",
    ): Span {
        val finished = span.finish(endEpochMs, status, message)
        finishedSpans += finished
        sink(finished)
        return finished
    }

    /** Runs [block] inside a child span; exceptions mark the span ERROR and rethrow. */
    public fun <T> traced(
        parent: Span,
        name: String,
        startEpochMs: Long,
        endEpochMs: () -> Long,
        block: (Span) -> T,
    ): T {
        val span = startChild(parent, name, startEpochMs)
        return try {
            val result = block(span)
            finish(span, endEpochMs(), SpanStatus.OK)
            result
        } catch (t: Throwable) {
            finish(span, endEpochMs(), SpanStatus.ERROR, "${t::class.simpleName}: ${t.message}")
            throw t
        }
    }

    public fun finished(): List<Span> = finishedSpans.toList()

    public fun clear() {
        finishedSpans.clear()
    }
}

/** Analysis over a finished trace: tree shape, self-time, critical path. */
public object TraceAnalysis {
    public data class SpanNode(
        val span: Span,
        val children: List<SpanNode>,
        val depth: Int,
    ) {
        /** Time in this span excluding direct children (clamped at 0). */
        public val selfTimeMs: Long
            get() = maxOf(0L, span.durationMs - children.sumOf { it.span.durationMs })

        public fun flatten(): List<SpanNode> = listOf(this) + children.flatMap { it.flatten() }
    }

    /** Builds the forest for one trace; orphans (missing parent) become roots. */
    public fun forest(spans: List<Span>): List<SpanNode> {
        val byId = spans.associateBy { it.spanId }
        val childrenOf = mutableMapOf<String, MutableList<Span>>()
        val roots = mutableListOf<Span>()
        for (span in spans) {
            val parent = span.parentSpanId
            if (parent.isEmpty() || parent !in byId) {
                roots += span
            } else {
                childrenOf.getOrPut(parent) { mutableListOf() } += span
            }
        }

        fun build(
            span: Span,
            depth: Int,
        ): SpanNode =
            SpanNode(
                span,
                (childrenOf[span.spanId] ?: emptyList())
                    .sortedWith(compareBy<Span> { it.startEpochMs }.thenBy { it.spanId })
                    .map { build(it, depth + 1) },
                depth,
            )
        return roots
            .sortedWith(compareBy<Span> { it.startEpochMs }.thenBy { it.spanId })
            .map { build(it, 0) }
    }

    /**
     * Critical path: from the root, repeatedly descend into the child that
     * ends last (the one the parent was waiting on). Returns span names.
     */
    public fun criticalPath(spans: List<Span>): List<Span> {
        val roots = forest(spans)
        if (roots.isEmpty()) return emptyList()
        var node = roots.maxByOrNull { it.span.endEpochMs } ?: return emptyList()
        val path = mutableListOf<Span>()
        while (true) {
            path += node.span
            node = node.children.maxByOrNull { it.span.endEpochMs } ?: break
        }
        return path
    }

    /** Total wall time covered by the trace (first start to last end). */
    public fun traceDurationMs(spans: List<Span>): Long {
        if (spans.isEmpty()) return 0L
        return spans.maxOf { it.endEpochMs } - spans.minOf { it.startEpochMs }
    }

    /** Self-time aggregated by span name, slowest first. */
    public fun selfTimeByName(spans: List<Span>): List<Pair<String, Long>> {
        val totals = mutableMapOf<String, Long>()
        for (root in forest(spans)) {
            for (node in root.flatten()) {
                totals[node.span.name] = (totals[node.span.name] ?: 0L) + node.selfTimeMs
            }
        }
        return totals.entries
            .map { it.key to it.value }
            .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })
    }

    public fun errorSpans(spans: List<Span>): List<Span> = spans.filter { it.status == SpanStatus.ERROR }

    /** ASCII waterfall for terminal diagnostics. */
    public fun waterfall(
        spans: List<Span>,
        width: Int = 60,
    ): String {
        require(width >= 10) { "width too small" }
        if (spans.isEmpty()) return "(empty trace)"
        val start = spans.minOf { it.startEpochMs }
        val total = maxOf(1L, traceDurationMs(spans))
        val nodes = forest(spans).flatMap { it.flatten() }
        val nameWidth = nodes.maxOf { it.depth * 2 + it.span.name.length }.coerceAtMost(40)
        return buildString {
            for (node in nodes) {
                val label = "  ".repeat(node.depth) + node.span.name
                append(label.padEnd(nameWidth))
                append(" |")
                val offset = ((node.span.startEpochMs - start) * width / total).toInt()
                val length = maxOf(1, (node.span.durationMs * width / total).toInt())
                append(" ".repeat(offset.coerceAtMost(width)))
                append((if (node.span.status == SpanStatus.ERROR) "X" else "#").repeat(length))
                append(" ").append(node.span.durationMs).append("ms")
                appendLine()
            }
        }.trimEnd()
    }

    /** Sanity checks over a trace: unfinished spans, clock skew, orphans. */
    public fun validate(spans: List<Span>): List<String> {
        val problems = mutableListOf<String>()
        val byId = spans.associateBy { it.spanId }
        if (byId.size != spans.size) problems += "duplicate span ids"
        for (span in spans) {
            if (!span.finished) problems += "span '${span.name}' (${span.spanId}) never finished"
            if (span.endEpochMs in 1 until span.startEpochMs) {
                problems += "span '${span.name}' ends before it starts"
            }
            val parent = byId[span.parentSpanId]
            if (span.parentSpanId.isNotEmpty() && parent == null) {
                problems += "span '${span.name}' parent ${span.parentSpanId} missing"
            }
            if (parent != null && span.startEpochMs < parent.startEpochMs) {
                problems += "span '${span.name}' starts before parent '${parent.name}' (clock skew?)"
            }
            if (parent != null && parent.finished && span.endEpochMs > parent.endEpochMs) {
                problems += "span '${span.name}' ends after parent '${parent.name}'"
            }
        }
        val traceIds = spans.map { it.traceId }.toSet()
        if (traceIds.size > 1) problems += "spans from ${traceIds.size} traces mixed"
        return problems
    }
}

/** Bounded span store grouped by trace, with tail-based retention of errors. */
public class SpanStore(
    private val maxTraces: Int = 200,
) {
    init {
        require(maxTraces > 0) { "maxTraces must be positive" }
    }

    private val traces = LinkedHashMap<String, MutableList<Span>>()
    private var evictedTraces = 0L

    public fun add(span: Span) {
        val list = traces.getOrPut(span.traceId) { mutableListOf() }
        list += span
        while (traces.size > maxTraces) {
            // Evict the oldest trace without errors first; errors are evidence.
            val victim =
                traces.entries
                    .firstOrNull { (_, spans) ->
                        spans.none { it.status == SpanStatus.ERROR }
                    }?.key ?: traces.keys.first()
            traces.remove(victim)
            evictedTraces++
        }
    }

    public fun trace(traceId: String): List<Span> = traces[traceId]?.toList() ?: emptyList()

    public fun traceIds(): List<String> = traces.keys.toList()

    public fun evicted(): Long = evictedTraces

    public val traceCount: Int get() = traces.size
    public val spanCount: Int get() = traces.values.sumOf { it.size }

    /** Slowest traces by wall duration, for the "what was slow?" view. */
    public fun slowest(limit: Int = 10): List<Pair<String, Long>> =
        traces.entries
            .map { (id, spans) -> id to TraceAnalysis.traceDurationMs(spans) }
            .sortedByDescending { it.second }
            .take(limit)

    public fun tracesWithErrors(): List<String> =
        traces.entries
            .filter { (_, spans) -> spans.any { it.status == SpanStatus.ERROR } }
            .map { it.key }
}
