package com.rotalex.videostudio.core.engine.engine2.diag

import com.rotalex.videostudio.core.engine.engine2.core.Ids
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * Local tracing: spans with parent/child structure, attributes and events,
 * aggregated into per-operation latency summaries. No external collector
 * required; traces render as text or folded form for the CLI/MCP surfaces.
 */

enum class SpanStatus { OK, ERROR, UNSET }

data class SpanEvent(
    val name: String,
    val at: LogicalTime,
    val attributes: Map<String, String> = emptyMap(),
)

data class Span(
    val id: String,
    val traceId: String,
    val parentId: String?,
    val name: String,
    val startedAt: LogicalTime,
    val endedAt: LogicalTime?,
    val status: SpanStatus,
    val attributes: Map<String, String>,
    val events: List<SpanEvent>,
) {
    val durationMillis: Long? get() = endedAt?.let { it - startedAt }
    val isOpen: Boolean get() = endedAt == null
}

class Tracer(
    private val maxSpans: Int = 50_000,
) {
    init {
        require(maxSpans > 0)
    }

    private val spans = LinkedHashMap<String, Span>()
    private var sequence: Long = 0

    fun startSpan(
        name: String,
        traceId: String,
        parentId: String?,
        now: LogicalTime,
        attributes: Map<String, String> = emptyMap(),
    ): Span {
        sequence++
        val span =
            Span(
                id = Ids.sequential("span", sequence),
                traceId = traceId,
                parentId = parentId,
                name = name,
                startedAt = now,
                endedAt = null,
                status = SpanStatus.UNSET,
                attributes = attributes,
                events = emptyList(),
            )
        spans[span.id] = span
        while (spans.size > maxSpans) {
            val eldest = spans.keys.first()
            spans.remove(eldest)
        }
        return span
    }

    fun addEvent(
        spanId: String,
        name: String,
        now: LogicalTime,
        attributes: Map<String, String> = emptyMap(),
    ): Boolean {
        val span = spans[spanId] ?: return false
        spans[spanId] = span.copy(events = span.events + SpanEvent(name, now, attributes))
        return true
    }

    fun endSpan(
        spanId: String,
        now: LogicalTime,
        status: SpanStatus = SpanStatus.OK,
    ): Span? {
        val span = spans[spanId] ?: return null
        if (span.endedAt != null) return span
        val ended = span.copy(endedAt = now, status = status)
        spans[spanId] = ended
        return ended
    }

    fun span(id: String): Span? = spans[id]

    fun trace(traceId: String): List<Span> = spans.values.filter { it.traceId == traceId }.sortedBy { it.startedAt.millis }

    fun openSpans(): List<Span> = spans.values.filter { it.isOpen }

    data class OperationSummary(
        val name: String,
        val count: Int,
        val errors: Int,
        val medianMillis: Double,
        val p95Millis: Double,
        val maxMillis: Long,
    )

    fun summarize(): List<OperationSummary> {
        val finished = spans.values.filter { it.durationMillis != null }
        return finished.groupBy { it.name }.entries.sortedBy { it.key }.map { (name, group) ->
            val durations = group.map { it.durationMillis!!.toDouble() }
            OperationSummary(
                name = name,
                count = group.size,
                errors = group.count { it.status == SpanStatus.ERROR },
                medianMillis =
                    com.rotalex.videostudio.core.engine.engine2.core.Stats
                        .median(durations),
                p95Millis =
                    com.rotalex.videostudio.core.engine.engine2.core.Stats
                        .percentile(durations, 95.0),
                maxMillis = group.maxOf { it.durationMillis!! },
            )
        }
    }

    /** Render one trace as an indented tree with durations. */
    fun renderTrace(traceId: String): String {
        val traceSpans = trace(traceId)
        if (traceSpans.isEmpty()) return "trace $traceId: no spans\n"
        val byParent = traceSpans.groupBy { it.parentId }
        val roots = traceSpans.filter { it.parentId == null || traceSpans.none { s -> s.id == it.parentId } }
        val traceStart = traceSpans.minOf { it.startedAt.millis }
        return buildString {
            appendLine("trace $traceId spans=${traceSpans.size}")

            fun render(
                span: Span,
                indent: Int,
            ) {
                val offset = span.startedAt.millis - traceStart
                append("  ".repeat(indent))
                appendLine(
                    "${span.name} +${offset}ms dur=${span.durationMillis?.toString() ?: "open"}ms " +
                        "status=${span.status} ${span.attributes}",
                )
                span.events.forEach { event ->
                    append("  ".repeat(indent + 1))
                    appendLine("event ${event.name} at=+${event.at.millis - traceStart}ms ${event.attributes}")
                }
                byParent[span.id]
                    .orEmpty()
                    .sortedBy { it.startedAt.millis }
                    .forEach { render(it, indent + 1) }
            }
            roots.sortedBy { it.startedAt.millis }.forEach { render(it, 0) }
        }
    }

    fun renderSummary(): String =
        buildString {
            appendLine("span summary")
            for (summary in summarize()) {
                appendLine(
                    "  ${summary.name} count=${summary.count} errors=${summary.errors} " +
                        "median=${"%.1f".format(summary.medianMillis)}ms p95=${"%.1f".format(summary.p95Millis)}ms " +
                        "max=${summary.maxMillis}ms",
                )
            }
        }
}

/**
 * Structured log records with level filtering and canonical rendering;
 * the local observability floor when no collector is configured.
 */
enum class LogLevel(
    val rank: Int,
) {
    DEBUG(0),
    INFO(1),
    WARN(2),
    ERROR(3),
}

data class LogRecord(
    val at: LogicalTime,
    val level: LogLevel,
    val component: String,
    val message: String,
    val fields: Map<String, String> = emptyMap(),
) {
    fun render(): String {
        val fieldsText =
            if (fields.isEmpty()) {
                ""
            } else {
                " " + fields.toSortedMap().entries.joinToString(" ") { "${it.key}=${it.value}" }
            }
        return "${at.millis} ${level.name} [$component] $message$fieldsText"
    }
}

class StructuredLog(
    private val minLevel: LogLevel = LogLevel.INFO,
    private val maxRecords: Int = 10_000,
) {
    private val records = ArrayDeque<LogRecord>()
    private var droppedByLevel: Long = 0

    fun log(record: LogRecord) {
        if (record.level.rank < minLevel.rank) {
            droppedByLevel++
            return
        }
        records.addLast(record)
        while (records.size > maxRecords) records.removeFirst()
    }

    fun debug(
        at: LogicalTime,
        component: String,
        message: String,
        fields: Map<String, String> = emptyMap(),
    ) = log(LogRecord(at, LogLevel.DEBUG, component, message, fields))

    fun info(
        at: LogicalTime,
        component: String,
        message: String,
        fields: Map<String, String> = emptyMap(),
    ) = log(LogRecord(at, LogLevel.INFO, component, message, fields))

    fun warn(
        at: LogicalTime,
        component: String,
        message: String,
        fields: Map<String, String> = emptyMap(),
    ) = log(LogRecord(at, LogLevel.WARN, component, message, fields))

    fun error(
        at: LogicalTime,
        component: String,
        message: String,
        fields: Map<String, String> = emptyMap(),
    ) = log(LogRecord(at, LogLevel.ERROR, component, message, fields))

    fun records(): List<LogRecord> = records.toList()

    fun byComponent(component: String): List<LogRecord> = records.filter { it.component == component }

    fun errors(): List<LogRecord> = records.filter { it.level == LogLevel.ERROR }

    fun dropped(): Long = droppedByLevel

    fun render(maxRecordsToShow: Int = 100): String = records.takeLast(maxRecordsToShow).joinToString("\n") { it.render() } + "\n"
}
