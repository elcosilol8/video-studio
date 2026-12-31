package com.rotalex.videostudio.core.engine.qa

/**
 * Structured logging for local observability (number 98).
 *
 * Design constraints from the factory vision: logs are local-first (files /
 * ring buffer on the user's machine), machine-parseable (JSON lines), and
 * safe to share in a diagnostics bundle (redaction at write time, not at
 * export time). Sampling and rate limiting are deterministic given the
 * record content, so a replayed run logs the same lines.
 */

public enum class LogLevel(
    public val rank: Int,
) {
    TRACE(0),
    DEBUG(1),
    INFO(2),
    WARN(3),
    ERROR(4),
    FATAL(5),
    ;

    public fun atLeast(other: LogLevel): Boolean = rank >= other.rank

    public companion object {
        public fun parse(raw: String): LogLevel? = entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

/** Typed log field value; avoids `Any` soup and formats deterministically. */
public sealed interface LogValue {
    public fun renderJson(): String

    public fun renderText(): String

    public data class Text(
        val value: String,
    ) : LogValue {
        override fun renderJson(): String = JsonEscape.quoted(value)

        override fun renderText(): String = value
    }

    public data class Number(
        val value: Double,
    ) : LogValue {
        override fun renderJson(): String =
            when {
                value.isNaN() || value.isInfinite() -> JsonEscape.quoted(value.toString())
                value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15 ->
                    value.toLong().toString()
                else -> QaMath.formatFixed(value, 6).trimEnd('0').trimEnd('.')
            }

        override fun renderText(): String = renderJson()
    }

    public data class Bool(
        val value: Boolean,
    ) : LogValue {
        override fun renderJson(): String = value.toString()

        override fun renderText(): String = value.toString()
    }

    public data object Null : LogValue {
        override fun renderJson(): String = "null"

        override fun renderText(): String = "null"
    }
}

public fun logText(value: String): LogValue = LogValue.Text(value)

public fun logNum(value: Double): LogValue = LogValue.Number(value)

public fun logNum(value: Long): LogValue = LogValue.Number(value.toDouble())

public fun logNum(value: Int): LogValue = LogValue.Number(value.toDouble())

public fun logBool(value: Boolean): LogValue = LogValue.Bool(value)

/**
 * One log record. [timestampEpochMs] is supplied by the caller (the engine
 * core never reads a wall clock); [sequence] orders records within a process
 * even when timestamps tie.
 */
public data class LogRecord(
    val timestampEpochMs: Long,
    val level: LogLevel,
    val logger: String,
    val message: String,
    val fields: Map<String, LogValue> = emptyMap(),
    val traceId: String = "",
    val spanId: String = "",
    val sequence: Long = 0L,
    val errorType: String = "",
    val errorMessage: String = "",
) {
    /** JSON-lines rendering with a fixed key order (diff- and grep-friendly). */
    public fun toJsonLine(): String =
        buildString {
            append("{\"ts\":").append(timestampEpochMs)
            append(",\"level\":").append(JsonEscape.quoted(level.name))
            append(",\"logger\":").append(JsonEscape.quoted(logger))
            append(",\"msg\":").append(JsonEscape.quoted(message))
            if (traceId.isNotEmpty()) append(",\"traceId\":").append(JsonEscape.quoted(traceId))
            if (spanId.isNotEmpty()) append(",\"spanId\":").append(JsonEscape.quoted(spanId))
            if (sequence != 0L) append(",\"seq\":").append(sequence)
            if (errorType.isNotEmpty()) {
                append(",\"error\":{\"type\":").append(JsonEscape.quoted(errorType))
                append(",\"message\":").append(JsonEscape.quoted(errorMessage)).append('}')
            }
            if (fields.isNotEmpty()) {
                append(",\"fields\":{")
                fields.toSortedMap().entries.forEachIndexed { index, (key, value) ->
                    if (index > 0) append(',')
                    append(JsonEscape.quoted(key)).append(':').append(value.renderJson())
                }
                append('}')
            }
            append('}')
        }

    /** logfmt rendering for humans tailing a file. */
    public fun toLogfmt(): String =
        buildString {
            append("ts=").append(timestampEpochMs)
            append(" level=").append(level.name.lowercase())
            append(" logger=").append(quoteIfNeeded(logger))
            append(" msg=").append(quoteIfNeeded(message))
            if (traceId.isNotEmpty()) append(" traceId=").append(traceId)
            if (spanId.isNotEmpty()) append(" spanId=").append(spanId)
            for ((key, value) in fields.toSortedMap()) {
                append(' ').append(key).append('=').append(quoteIfNeeded(value.renderText()))
            }
            if (errorType.isNotEmpty()) {
                append(" error=").append(quoteIfNeeded("$errorType: $errorMessage"))
            }
        }

    private fun quoteIfNeeded(raw: String): String =
        if (raw.isEmpty() || raw.any { it == ' ' || it == '=' || it == '"' }) {
            JsonEscape.quoted(raw)
        } else {
            raw
        }

    public fun withField(
        key: String,
        value: LogValue,
    ): LogRecord = copy(fields = fields + (key to value))

    public fun redacted(redactor: Redactor): LogRecord =
        copy(
            message = redactor.redactText(message),
            fields = fields.mapValues { (key, value) -> redactor.redactField(key, value) },
            errorMessage = redactor.redactText(errorMessage),
        )
}

/**
 * Redaction policy applied at write time. Field names matching sensitive
 * patterns are masked wholesale; free text is scrubbed for token-shaped
 * substrings (bearer tokens, API keys, emails, home paths).
 */
public class Redactor(
    private val sensitiveFieldPatterns: List<String> = DEFAULT_SENSITIVE_FIELDS,
    private val mask: String = "***",
) {
    public fun isSensitiveField(key: String): Boolean {
        val lower = key.lowercase()
        return sensitiveFieldPatterns.any { lower.contains(it) }
    }

    public fun redactField(
        key: String,
        value: LogValue,
    ): LogValue =
        when {
            isSensitiveField(key) -> LogValue.Text(mask)
            value is LogValue.Text -> LogValue.Text(redactText(value.value))
            else -> value
        }

    public fun redactText(text: String): String {
        var out = text
        out = BEARER_REGEX.replace(out) { "Bearer $mask" }
        out = API_KEY_REGEX.replace(out) { mask }
        out =
            EMAIL_REGEX.replace(out) { match ->
                val email = match.value
                val at = email.indexOf('@')
                if (at <= 1) mask else email.first() + mask + email.substring(at)
            }
        out = HOME_PATH_REGEX.replace(out) { "~/..." }
        out =
            LONG_HEX_REGEX.replace(out) { match ->
                // Keep short fingerprints (<=16 hex) — they are ids, not secrets.
                if (match.value.length <= 16) match.value else mask
            }
        return out
    }

    public companion object {
        public val DEFAULT_SENSITIVE_FIELDS: List<String> =
            listOf(
                "password",
                "passwd",
                "secret",
                "token",
                "api_key",
                "apikey",
                "authorization",
                "cookie",
                "credential",
                "private_key",
                "access_key",
                "refresh",
                "session_id",
            )

        private val BEARER_REGEX = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]{8,}")
        private val API_KEY_REGEX = Regex("\\b(sk|pk|ghp|gho|xox[baprs])[-_][A-Za-z0-9_-]{8,}\\b")
        private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        private val HOME_PATH_REGEX = Regex("/(?:home|Users)/[^/\\s]+")
        private val LONG_HEX_REGEX = Regex("\\b[0-9a-fA-F]{17,}\\b")
    }
}

/** Sink for log records. Implementations must not throw into caller code. */
public fun interface LogSink {
    public fun emit(record: LogRecord)
}

/** Bounded in-memory ring: the "recent logs" view and diagnostics source. */
public class RingBufferSink(
    private val capacity: Int = 2000,
) : LogSink {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val buffer = ArrayDeque<LogRecord>(capacity)
    private var droppedCount = 0L

    override fun emit(record: LogRecord) {
        if (buffer.size >= capacity) {
            buffer.removeFirst()
            droppedCount++
        }
        buffer.addLast(record)
    }

    public fun snapshot(): List<LogRecord> = buffer.toList()

    public fun dropped(): Long = droppedCount

    public val size: Int get() = buffer.size

    public fun since(timestampEpochMs: Long): List<LogRecord> = buffer.filter { it.timestampEpochMs >= timestampEpochMs }

    public fun byLevel(minLevel: LogLevel): List<LogRecord> = buffer.filter { it.level.atLeast(minLevel) }

    public fun byTrace(traceId: String): List<LogRecord> = buffer.filter { it.traceId == traceId }

    public fun clear() {
        buffer.clear()
    }
}

/** Collecting sink for tests and short-lived tools. */
public class ListSink : LogSink {
    public val records: MutableList<LogRecord> = mutableListOf()

    override fun emit(record: LogRecord) {
        records += record
    }
}

/** Fan-out sink; one failing sink never blocks the others. */
public class CompositeSink(
    private val sinks: List<LogSink>,
) : LogSink {
    override fun emit(record: LogRecord) {
        for (sink in sinks) {
            try {
                sink.emit(record)
            } catch (_: Throwable) {
                // Logging must never crash the render it describes.
            }
        }
    }
}

/**
 * Deterministic head sampling: the decision is a hash of (traceId or
 * message+logger), so all records of one trace are kept or dropped together
 * and a replay makes identical choices. Errors are never sampled out.
 */
public class SamplingPolicy(
    public val infoKeepRate: Double = 1.0,
    public val debugKeepRate: Double = 0.1,
    public val traceKeepRate: Double = 0.01,
) {
    init {
        require(infoKeepRate in 0.0..1.0 && debugKeepRate in 0.0..1.0 && traceKeepRate in 0.0..1.0) {
            "keep rates must be in 0..1"
        }
    }

    public fun keep(record: LogRecord): Boolean {
        val rate =
            when (record.level) {
                LogLevel.TRACE -> traceKeepRate
                LogLevel.DEBUG -> debugKeepRate
                LogLevel.INFO -> infoKeepRate
                LogLevel.WARN, LogLevel.ERROR, LogLevel.FATAL -> return true
            }
        if (rate >= 1.0) return true
        if (rate <= 0.0) return false
        val key = record.traceId.ifEmpty { record.logger + ":" + record.message }
        val hash = SplitMix64(ContentHash.fnv1a64(key)).nextDouble()
        return hash < rate
    }
}

/**
 * Token-bucket rate limiter per logger+message shape. Time is a parameter;
 * suppressed records are counted and summarised, never silently lost.
 */
public class LogRateLimiter(
    private val maxPerWindow: Int = 60,
    private val windowMs: Long = 60_000L,
) {
    init {
        require(maxPerWindow > 0 && windowMs > 0) { "bad limiter configuration" }
    }

    private class Bucket(
        var windowStartMs: Long,
        var count: Int,
        var suppressed: Long,
    )

    private val buckets = mutableMapOf<String, Bucket>()

    /** Returns true when the record may pass. */
    public fun allow(record: LogRecord): Boolean {
        if (record.level.atLeast(LogLevel.ERROR)) return true
        val key = record.logger + ":" + record.message
        val bucket = buckets.getOrPut(key) { Bucket(record.timestampEpochMs, 0, 0) }
        if (record.timestampEpochMs - bucket.windowStartMs >= windowMs) {
            bucket.windowStartMs = record.timestampEpochMs
            bucket.count = 0
        }
        return if (bucket.count < maxPerWindow) {
            bucket.count++
            true
        } else {
            bucket.suppressed++
            false
        }
    }

    public fun suppressedCount(
        logger: String,
        message: String,
    ): Long = buckets["$logger:$message"]?.suppressed ?: 0L

    public fun totalSuppressed(): Long = buckets.values.sumOf { it.suppressed }

    /** Summary records for buckets that suppressed anything (emit on flush). */
    public fun suppressionSummaries(nowEpochMs: Long): List<LogRecord> =
        buckets.entries.filter { it.value.suppressed > 0 }.map { (key, bucket) ->
            LogRecord(
                timestampEpochMs = nowEpochMs,
                level = LogLevel.WARN,
                logger = "observability.rate-limiter",
                message = "suppressed repeated log records",
                fields =
                    mapOf(
                        "shape" to logText(key),
                        "suppressed" to logNum(bucket.suppressed),
                    ),
            )
        }
}

/**
 * The logger facade: level filtering, sampling, rate limiting, redaction,
 * sequence numbering and context fields (account/project/render ids) in one
 * place, so call sites stay one line.
 */
public class StructuredLogger(
    public val name: String,
    private val sink: LogSink,
    public val minLevel: LogLevel = LogLevel.INFO,
    private val redactor: Redactor = Redactor(),
    private val sampling: SamplingPolicy = SamplingPolicy(),
    private val rateLimiter: LogRateLimiter? = null,
    private val contextFields: Map<String, LogValue> = emptyMap(),
    private val sequenceCounter: java.util.concurrent.atomic.AtomicLong =
        java.util.concurrent.atomic
            .AtomicLong(0),
) {
    public fun child(
        childName: String,
        extraFields: Map<String, LogValue> = emptyMap(),
    ): StructuredLogger =
        StructuredLogger(
            name = "$name.$childName",
            sink = sink,
            minLevel = minLevel,
            redactor = redactor,
            sampling = sampling,
            rateLimiter = rateLimiter,
            contextFields = contextFields + extraFields,
            sequenceCounter = sequenceCounter,
        )

    public fun log(
        level: LogLevel,
        message: String,
        timestampEpochMs: Long,
        fields: Map<String, LogValue> = emptyMap(),
        traceId: String = "",
        spanId: String = "",
        error: Throwable? = null,
    ): Boolean {
        if (!level.atLeast(minLevel)) return false
        val record =
            LogRecord(
                timestampEpochMs = timestampEpochMs,
                level = level,
                logger = name,
                message = message,
                fields = contextFields + fields,
                traceId = traceId,
                spanId = spanId,
                sequence = sequenceCounter.incrementAndGet(),
                errorType = error?.let { it::class.simpleName ?: "Throwable" } ?: "",
                errorMessage = error?.message ?: "",
            ).redacted(redactor)
        if (!sampling.keep(record)) return false
        if (rateLimiter != null && !rateLimiter.allow(record)) return false
        sink.emit(record)
        return true
    }

    public fun info(
        message: String,
        timestampEpochMs: Long,
        fields: Map<String, LogValue> = emptyMap(),
    ): Boolean = log(LogLevel.INFO, message, timestampEpochMs, fields)

    public fun warn(
        message: String,
        timestampEpochMs: Long,
        fields: Map<String, LogValue> = emptyMap(),
    ): Boolean = log(LogLevel.WARN, message, timestampEpochMs, fields)

    public fun error(
        message: String,
        timestampEpochMs: Long,
        error: Throwable? = null,
        fields: Map<String, LogValue> = emptyMap(),
    ): Boolean = log(LogLevel.ERROR, message, timestampEpochMs, fields, error = error)

    public fun debug(
        message: String,
        timestampEpochMs: Long,
        fields: Map<String, LogValue> = emptyMap(),
    ): Boolean = log(LogLevel.DEBUG, message, timestampEpochMs, fields)
}

/**
 * Parses JSON-lines log files back (the subset [LogRecord.toJsonLine]
 * emits). Tolerant: malformed lines are counted, not fatal, because a
 * crashed process may leave a torn final line.
 */
public object LogLineParser {
    public data class ParseOutcome(
        val records: List<LogRecord>,
        val malformedLines: Int,
    )

    public fun parse(text: String): ParseOutcome {
        val records = mutableListOf<LogRecord>()
        var malformed = 0
        for (line in text.lines()) {
            if (line.isBlank()) continue
            val record = parseLine(line)
            if (record == null) malformed++ else records += record
        }
        return ParseOutcome(records, malformed)
    }

    public fun parseLine(line: String): LogRecord? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        val ts = extractNumber(trimmed, "\"ts\":")?.toLong() ?: return null
        val level = extractString(trimmed, "\"level\":")?.let { LogLevel.parse(it) } ?: return null
        val logger = extractString(trimmed, "\"logger\":") ?: return null
        val message = extractString(trimmed, "\"msg\":") ?: return null
        return LogRecord(
            timestampEpochMs = ts,
            level = level,
            logger = logger,
            message = message,
            traceId = extractString(trimmed, "\"traceId\":") ?: "",
            spanId = extractString(trimmed, "\"spanId\":") ?: "",
            sequence = extractNumber(trimmed, "\"seq\":")?.toLong() ?: 0L,
        )
    }

    internal fun extractString(
        json: String,
        key: String,
    ): String? {
        val keyIndex = json.indexOf(key)
        if (keyIndex < 0) return null
        var i = keyIndex + key.length
        while (i < json.length && json[i] == ' ') i++
        if (i >= json.length || json[i] != '"') return null
        val sb = StringBuilder()
        i++
        while (i < json.length) {
            val c = json[i]
            if (c == '\\' && i + 1 < json.length) {
                sb.append(c).append(json[i + 1])
                i += 2
            } else if (c == '"') {
                return JsonEscape.unescape(sb.toString())
            } else {
                sb.append(c)
                i++
            }
        }
        return null
    }

    internal fun extractNumber(
        json: String,
        key: String,
    ): Double? {
        val keyIndex = json.indexOf(key)
        if (keyIndex < 0) return null
        var i = keyIndex + key.length
        while (i < json.length && json[i] == ' ') i++
        val start = i
        while (i < json.length && (json[i].isDigit() || json[i] in "-+.eE")) i++
        if (i == start) return null
        return json.substring(start, i).toDoubleOrNull()
    }
}
