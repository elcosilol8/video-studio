package com.rotalex.videostudio.core.engine.qa

/**
 * Storage side of local observability (number 98): an append-only event
 * journal with a checksum chain, log querying/aggregation, retention and
 * rotation policy, and the diagnostics bundle a user can attach to a bug
 * report without leaking secrets.
 */

/**
 * Append-only journal. Each entry chains the previous entry's hash, so a
 * truncated or edited journal is detectable on replay. Entries are
 * line-serialised for crash safety: a torn last line loses one entry, not
 * the file.
 */
public data class JournalEntry(
    val sequence: Long,
    val timestampEpochMs: Long,
    val type: String,
    val payload: Map<String, String> = emptyMap(),
    val previousHash: Long = 0L,
    val hash: Long = 0L,
) {
    public fun computeHash(): Long =
        ContentHash.combine(
            previousHash,
            sequence,
            timestampEpochMs,
            ContentHash.fnv1a64(type),
            Canonical.hashOf(payload),
        )

    public fun serialize(): String =
        buildString {
            append(sequence).append('|')
            append(timestampEpochMs).append('|')
            append(escapeField(type)).append('|')
            append(ContentHash.hex64(previousHash)).append('|')
            append(ContentHash.hex64(hash)).append('|')
            append(
                payload.toSortedMap().entries.joinToString(";") {
                    "${escapeField(it.key)}=${escapeField(it.value)}"
                },
            )
        }

    public companion object {
        internal fun escapeField(raw: String): String =
            raw
                .replace("\\", "\\\\")
                .replace("|", "\\p")
                .replace(";", "\\s")
                .replace("=", "\\e")
                .replace("\n", "\\n")

        internal fun unescapeField(raw: String): String {
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                if (raw[i] == '\\' && i + 1 < raw.length) {
                    when (raw[i + 1]) {
                        'p' -> sb.append('|')
                        's' -> sb.append(';')
                        'e' -> sb.append('=')
                        'n' -> sb.append('\n')
                        '\\' -> sb.append('\\')
                        else -> sb.append(raw[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(raw[i])
                    i++
                }
            }
            return sb.toString()
        }

        public fun parse(line: String): JournalEntry? {
            val parts = line.split('|')
            if (parts.size != 6) return null
            val sequence = parts[0].toLongOrNull() ?: return null
            val timestamp = parts[1].toLongOrNull() ?: return null
            val previousHash = parts[3].toULongOrNull(16)?.toLong() ?: return null
            val hash = parts[4].toULongOrNull(16)?.toLong() ?: return null
            val payload =
                if (parts[5].isEmpty()) {
                    emptyMap()
                } else {
                    parts[5]
                        .split(';')
                        .mapNotNull { pair ->
                            val eq = pair.indexOf('=')
                            if (eq <= 0) {
                                null
                            } else {
                                unescapeField(pair.substring(0, eq)) to
                                    unescapeField(pair.substring(eq + 1))
                            }
                        }.toMap()
                }
            return JournalEntry(
                sequence,
                timestamp,
                unescapeField(parts[2]),
                payload,
                previousHash,
                hash,
            )
        }
    }
}

public class EventJournal {
    private val entries = mutableListOf<JournalEntry>()
    private var nextSequence = 1L
    private var lastHash = 0L

    public fun append(
        type: String,
        timestampEpochMs: Long,
        payload: Map<String, String> = emptyMap(),
    ): JournalEntry {
        val draft = JournalEntry(nextSequence, timestampEpochMs, type, payload, lastHash, 0L)
        val entry = draft.copy(hash = draft.computeHash())
        entries += entry
        nextSequence++
        lastHash = entry.hash
        return entry
    }

    public fun entries(): List<JournalEntry> = entries.toList()

    public val size: Int get() = entries.size

    public fun headHash(): Long = lastHash

    public fun serialize(): String = entries.joinToString("\n") { it.serialize() }

    /**
     * Verifies sequence monotonicity and the hash chain. Returns the index
     * of the first broken entry, or -1 when the journal is intact.
     */
    public fun verify(): Int {
        var previousHash = 0L
        var expectedSequence = entries.firstOrNull()?.sequence ?: 1L
        for ((index, entry) in entries.withIndex()) {
            if (entry.sequence != expectedSequence) return index
            if (entry.previousHash != previousHash) return index
            if (entry.hash != entry.computeHash()) return index
            previousHash = entry.hash
            expectedSequence++
        }
        return -1
    }

    public fun byType(type: String): List<JournalEntry> = entries.filter { it.type == type }

    public fun since(timestampEpochMs: Long): List<JournalEntry> = entries.filter { it.timestampEpochMs >= timestampEpochMs }

    /**
     * Compaction: drops entries older than [cutoffEpochMs] but keeps a
     * checkpoint entry carrying the dropped head hash, so the chain still
     * verifies from the checkpoint forward.
     */
    public fun compact(
        cutoffEpochMs: Long,
        nowEpochMs: Long,
    ): Int {
        val kept = entries.filter { it.timestampEpochMs >= cutoffEpochMs }
        val dropped = entries.size - kept.size
        if (dropped == 0) return 0
        val checkpoint =
            JournalEntry(
                sequence = (kept.firstOrNull()?.sequence ?: nextSequence) - 1,
                timestampEpochMs = nowEpochMs,
                type = "journal.checkpoint",
                payload = mapOf("droppedEntries" to dropped.toString()),
                previousHash = 0L,
                hash = 0L,
            )
        val checkpointWithHash = checkpoint.copy(hash = checkpoint.computeHash())
        // Re-chain kept entries onto the checkpoint.
        val rechained = mutableListOf<JournalEntry>()
        var previous = checkpointWithHash.hash
        for (entry in kept) {
            val draft = entry.copy(previousHash = previous, hash = 0L)
            val rechainedEntry = draft.copy(hash = draft.computeHash())
            rechained += rechainedEntry
            previous = rechainedEntry.hash
        }
        entries.clear()
        entries += checkpointWithHash
        entries += rechained
        lastHash = previous
        return dropped
    }

    public companion object {
        /** Parses serialised lines; torn/malformed lines are skipped and counted. */
        public fun parse(text: String): Pair<EventJournal, Int> {
            val journal = EventJournal()
            var malformed = 0
            for (line in text.lines()) {
                if (line.isBlank()) continue
                val entry = JournalEntry.parse(line.trim())
                if (entry == null) {
                    malformed++
                } else {
                    journal.entries += entry
                    journal.nextSequence = entry.sequence + 1
                    journal.lastHash = entry.hash
                }
            }
            return journal to malformed
        }
    }
}

/** Querying and aggregation over log records (the local `grep | jq` ). */
public object LogQuery {
    public data class Filter(
        val minLevel: LogLevel? = null,
        val loggerPrefix: String? = null,
        val messageContains: String? = null,
        val traceId: String? = null,
        val fromEpochMs: Long? = null,
        val toEpochMs: Long? = null,
        val fieldEquals: Map<String, String> = emptyMap(),
    ) {
        public fun matches(record: LogRecord): Boolean {
            if (minLevel != null && !record.level.atLeast(minLevel)) return false
            if (loggerPrefix != null && !record.logger.startsWith(loggerPrefix)) return false
            if (messageContains != null &&
                !record.message.contains(messageContains, ignoreCase = true)
            ) {
                return false
            }
            if (traceId != null && record.traceId != traceId) return false
            if (fromEpochMs != null && record.timestampEpochMs < fromEpochMs) return false
            if (toEpochMs != null && record.timestampEpochMs > toEpochMs) return false
            for ((key, expected) in fieldEquals) {
                val actual = record.fields[key]?.renderText() ?: return false
                if (actual != expected) return false
            }
            return true
        }
    }

    public fun filter(
        records: List<LogRecord>,
        filter: Filter,
    ): List<LogRecord> = records.filter { filter.matches(it) }

    public fun countByLevel(records: List<LogRecord>): Map<LogLevel, Int> = records.groupingBy { it.level }.eachCount()

    public fun countByLogger(
        records: List<LogRecord>,
        topN: Int = 10,
    ): List<Pair<String, Int>> =
        records
            .groupingBy { it.logger }
            .eachCount()
            .entries
            .map { it.key to it.value }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
            .take(topN)

    /** Error rate per time bucket; buckets with no records report 0. */
    public fun errorRateBuckets(
        records: List<LogRecord>,
        bucketMs: Long,
        fromEpochMs: Long,
        toEpochMs: Long,
    ): List<Pair<Long, Double>> {
        require(bucketMs > 0 && toEpochMs >= fromEpochMs) { "bad bucket range" }
        val bucketCount = ((toEpochMs - fromEpochMs) / bucketMs + 1).toInt()
        val totals = LongArray(bucketCount)
        val errors = LongArray(bucketCount)
        for (record in records) {
            if (record.timestampEpochMs < fromEpochMs || record.timestampEpochMs > toEpochMs) continue
            val bucket = ((record.timestampEpochMs - fromEpochMs) / bucketMs).toInt()
            totals[bucket]++
            if (record.level.atLeast(LogLevel.ERROR)) errors[bucket]++
        }
        return (0 until bucketCount).map { bucket ->
            val start = fromEpochMs + bucket * bucketMs
            val rate = if (totals[bucket] == 0L) 0.0 else errors[bucket].toDouble() / totals[bucket]
            start to rate
        }
    }

    /** Most frequent error shapes (logger + error type), for triage. */
    public fun topErrors(
        records: List<LogRecord>,
        topN: Int = 10,
    ): List<Triple<String, String, Int>> =
        records
            .filter { it.level.atLeast(LogLevel.ERROR) }
            .groupingBy { it.logger to it.errorType }
            .eachCount()
            .entries
            .map { Triple(it.key.first, it.key.second, it.value) }
            .sortedWith(
                compareByDescending<Triple<String, String, Int>> { it.third }
                    .thenBy { it.first }
                    .thenBy { it.second },
            ).take(topN)

    /**
     * Parses a tiny query language: `level>=WARN logger:render msg~timeout
     * trace:abc123 field:key=value`. Unknown tokens are ignored, not fatal.
     */
    public fun parseQuery(query: String): Filter {
        var filter = Filter()
        for (token in query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            when {
                token.startsWith("level>=") ->
                    LogLevel.parse(token.removePrefix("level>="))?.let {
                        filter = filter.copy(minLevel = it)
                    }
                token.startsWith("level:") ->
                    LogLevel.parse(token.removePrefix("level:"))?.let {
                        filter = filter.copy(minLevel = it)
                    }
                token.startsWith("logger:") ->
                    filter = filter.copy(loggerPrefix = token.removePrefix("logger:"))
                token.startsWith("msg~") ->
                    filter = filter.copy(messageContains = token.removePrefix("msg~"))
                token.startsWith("trace:") ->
                    filter = filter.copy(traceId = token.removePrefix("trace:"))
                token.startsWith("field:") -> {
                    val pair = token.removePrefix("field:")
                    val eq = pair.indexOf('=')
                    if (eq > 0) {
                        filter =
                            filter.copy(
                                fieldEquals =
                                    filter.fieldEquals +
                                        (pair.substring(0, eq) to pair.substring(eq + 1)),
                            )
                    }
                }
                else -> filter = filter.copy(messageContains = token)
            }
        }
        return filter
    }
}

/**
 * Retention/rotation policy for local observability files: size cap, age
 * cap and count cap, evaluated as a pure decision over file metadata.
 */
public data class RetentionPolicy(
    val maxTotalBytes: Long = 200L * 1024 * 1024,
    val maxAgeMs: Long = 14L * 24 * 3600 * 1000,
    val maxFiles: Int = 30,
    val maxFileBytes: Long = 10L * 1024 * 1024,
) {
    init {
        require(maxTotalBytes > 0 && maxFiles > 0 && maxFileBytes > 0) { "bad retention policy" }
    }

    public data class StoredFile(
        val name: String,
        val sizeBytes: Long,
        val modifiedEpochMs: Long,
        val isActive: Boolean = false,
    )

    /** Files to delete, oldest first; the active file is never deleted. */
    public fun evictions(
        files: List<StoredFile>,
        nowEpochMs: Long,
    ): List<String> {
        val sorted = files.sortedBy { it.modifiedEpochMs }
        val evict = mutableListOf<String>()
        var remaining = sorted.filter { !it.isActive }.toMutableList()
        // Age cap.
        val aged = remaining.filter { nowEpochMs - it.modifiedEpochMs > maxAgeMs }
        evict += aged.map { it.name }
        remaining.removeAll(aged.toSet())
        // Count cap (active file counts toward the total).
        val activeCount = files.count { it.isActive }
        while (remaining.size + activeCount > maxFiles && remaining.isNotEmpty()) {
            evict += remaining.removeAt(0).name
        }
        // Size cap.
        var totalBytes =
            remaining.sumOf { it.sizeBytes } +
                files.filter { it.isActive }.sumOf { it.sizeBytes }
        while (totalBytes > maxTotalBytes && remaining.isNotEmpty()) {
            val victim = remaining.removeAt(0)
            evict += victim.name
            totalBytes -= victim.sizeBytes
        }
        return evict
    }

    public fun shouldRotate(activeFileBytes: Long): Boolean = activeFileBytes >= maxFileBytes

    /** Rotated name: `app.log` -> `app.2026-12-30T02-22-24.log` style suffix. */
    public fun rotatedName(
        baseName: String,
        timestampEpochMs: Long,
    ): String {
        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val extension = if (dot > 0) baseName.substring(dot) else ""
        return "$stem.$timestampEpochMs$extension"
    }
}

/**
 * Diagnostics bundle: everything needed to reproduce a bug, nothing that
 * leaks. Built as an in-memory file map so the caller decides transport
 * (zip, folder, paste). Redaction runs over every text payload.
 */
public class DiagnosticsBundle(
    public val createdAtEpochMs: Long,
    private val redactor: Redactor = Redactor(),
    private val maxTotalBytes: Long = 5L * 1024 * 1024,
) {
    private val files = LinkedHashMap<String, String>()
    private var truncatedFiles = 0

    public fun addText(
        name: String,
        content: String,
    ) {
        require(name.isNotBlank() && !name.contains("..")) { "bad bundle file name: '$name'" }
        val redacted = redactor.redactText(content)
        val currentBytes = files.values.sumOf { it.length.toLong() }
        val budget = maxTotalBytes - currentBytes
        if (budget <= 0) {
            truncatedFiles++
            return
        }
        files[name] =
            if (redacted.length > budget) {
                truncatedFiles++
                redacted.substring(0, budget.toInt()) + "\n... [truncated by bundle size cap]"
            } else {
                redacted
            }
    }

    public fun addLogs(
        name: String,
        records: List<LogRecord>,
    ) {
        addText(name, records.joinToString("\n") { it.redacted(redactor).toJsonLine() })
    }

    public fun addSpans(
        name: String,
        spans: List<Span>,
    ) {
        addText(name, spans.joinToString("\n") { it.toJsonLine() })
    }

    public fun addMetrics(
        name: String,
        registry: MetricsRegistry,
    ) {
        addText(name, registry.prometheusExposition())
    }

    public fun addHealth(
        name: String,
        report: HealthReport,
    ) {
        addText(name, report.toJson())
    }

    public fun addQaReport(
        name: String,
        report: QaReport,
    ) {
        addText(name, QaReporters.json(report))
    }

    public fun fileNames(): List<String> = files.keys.toList()

    public fun file(name: String): String? = files[name]

    public fun totalBytes(): Long = files.values.sumOf { it.length.toLong() }

    public fun truncatedCount(): Int = truncatedFiles

    /** Manifest with per-file hashes so the receiver can verify integrity. */
    public fun manifest(): String =
        buildString {
            appendLine("# video-studio diagnostics bundle")
            appendLine("createdAtEpochMs: $createdAtEpochMs")
            appendLine("files: ${files.size}")
            appendLine("truncatedFiles: $truncatedFiles")
            for ((name, content) in files.toSortedMap()) {
                appendLine("$name bytes=${content.length} sha256=${ContentHash.sha256Hex(content)}")
            }
        }.trimEnd()

    public fun filesSnapshot(): Map<String, String> = LinkedHashMap(files)
}

/**
 * Heartbeat/watchdog: a component that stops beating is stuck, not slow.
 * The watchdog reports which components missed their deadline.
 */
public class Watchdog(
    private val defaultDeadlineMs: Long = 30_000L,
) {
    private data class Beat(
        val lastBeatEpochMs: Long,
        val deadlineMs: Long,
    )

    private val beats = mutableMapOf<String, Beat>()

    public fun register(
        component: String,
        nowEpochMs: Long,
        deadlineMs: Long = defaultDeadlineMs,
    ) {
        require(deadlineMs > 0) { "deadline must be positive" }
        beats[component] = Beat(nowEpochMs, deadlineMs)
    }

    public fun beat(
        component: String,
        nowEpochMs: Long,
    ) {
        val existing = beats[component]
        beats[component] = Beat(nowEpochMs, existing?.deadlineMs ?: defaultDeadlineMs)
    }

    public fun unregister(component: String) {
        beats.remove(component)
    }

    /** Components past deadline at [nowEpochMs], most overdue first. */
    public fun overdue(nowEpochMs: Long): List<Pair<String, Long>> =
        beats.entries
            .map { (name, beat) -> name to (nowEpochMs - beat.lastBeatEpochMs - beat.deadlineMs) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }

    public fun healthCheck(nowEpochMs: Long): HealthCheckResult {
        val overdue = overdue(nowEpochMs)
        return if (overdue.isEmpty()) {
            HealthCheckResult("watchdog", HealthStatus.UP, "${beats.size} components beating", checkedAtEpochMs = nowEpochMs)
        } else {
            HealthCheckResult(
                "watchdog",
                HealthStatus.DOWN,
                overdue.joinToString("; ") { "${it.first} overdue by ${it.second}ms" },
                checkedAtEpochMs = nowEpochMs,
            )
        }
    }
}
