package com.rotalex.videostudio.core.engine.cli2

/**
 * Progress/event streaming model for long commands (render watch, batch
 * runs, queue ticks): typed events, NDJSON encoding, coalescing of
 * high-frequency progress, and a tail/follow log reader. Deterministic:
 * timestamps arrive with the events, never from a wall clock here.
 */
enum class EventKind {
    STARTED,
    PROGRESS,
    LOG,
    WARNING,
    DONE,
    FAILED,
    HEARTBEAT,
    SNAPSHOT,
}

data class CliEvent(
    val kind: EventKind,
    val atMs: Long,
    val subject: String,
    val message: String = "",
    val fraction: Double? = null,
    val fields: Map<String, String> = emptyMap(),
) {
    fun toJson(): JsonValue =
        jsonObj {
            "kind" to kind.name.lowercase()
            "at" to atMs
            "subject" to subject
            if (message.isNotEmpty()) put("message", message)
            fraction?.let { put("fraction", it) }
            for ((k, v) in fields) put(k, v)
        }

    fun toNdjson(): String = Json.write(toJson())

    companion object {
        fun fromJson(obj: JsonValue.Obj): CliEvent? {
            val kind =
                EventKind.entries.firstOrNull {
                    it.name.equals(obj.str("kind"), true)
                } ?: return null
            val known = setOf("kind", "at", "subject", "message", "fraction")
            return CliEvent(
                kind,
                obj.long("at") ?: 0,
                obj.str("subject") ?: "",
                obj.str("message") ?: "",
                obj.num("fraction"),
                obj.fields
                    .filterKeys { it !in known }
                    .mapValues { it.value.display() },
            )
        }

        fun parseNdjson(text: String): List<CliEvent> =
            text.lines().filter { it.isNotBlank() }.mapNotNull { line ->
                (Json.parseOrNull(line) as? JsonValue.Obj)?.let { fromJson(it) }
            }
    }
}

/**
 * Coalesces progress events: at most one per [minIntervalMs] per subject,
 * always keeping the first, the latest and terminal events. This is what
 * keeps `render watch --format ndjson` from flooding a pipe at 30fps.
 */
class EventCoalescer(
    private val minIntervalMs: Long = 250,
) {
    private val lastEmittedAt = LinkedHashMap<String, Long>()
    private val pending = LinkedHashMap<String, CliEvent>()
    var dropped: Int = 0
        private set

    fun offer(event: CliEvent): List<CliEvent> {
        if (event.kind != EventKind.PROGRESS) {
            val flushed = pending.remove(event.subject)
            return listOfNotNull(flushed, event)
        }
        val last = lastEmittedAt[event.subject]
        return if (last == null ||
            event.atMs - last >= minIntervalMs ||
            (event.fraction ?: 0.0) >= 1.0
        ) {
            lastEmittedAt[event.subject] = event.atMs
            pending.remove(event.subject)
            listOf(event)
        } else {
            if (pending.put(event.subject, event) != null) dropped++
            emptyList()
        }
    }

    fun flush(): List<CliEvent> {
        val out = pending.values.toList()
        pending.clear()
        return out
    }
}

/** Render-job progress tracker turning tick snapshots into events. */
class RenderEventTracker {
    private val lastStatus = LinkedHashMap<String, RenderStatus>()
    private val lastFraction = LinkedHashMap<String, Double>()

    fun observe(
        jobs: List<RenderJob>,
        atMs: Long,
    ): List<CliEvent> {
        val events = mutableListOf<CliEvent>()
        for (job in jobs) {
            val previous = lastStatus[job.id]
            when {
                previous == null && job.status == RenderStatus.RUNNING ->
                    events.add(
                        CliEvent(
                            EventKind.STARTED,
                            atMs,
                            job.id,
                            "render started",
                            job.fraction,
                        ),
                    )
                previous != null && previous != job.status -> {
                    val kind =
                        when (job.status) {
                            RenderStatus.DONE -> EventKind.DONE
                            RenderStatus.FAILED -> EventKind.FAILED
                            RenderStatus.CANCELLED -> EventKind.WARNING
                            RenderStatus.RUNNING -> EventKind.STARTED
                            RenderStatus.QUEUED -> EventKind.LOG
                        }
                    events.add(
                        CliEvent(
                            kind,
                            atMs,
                            job.id,
                            "render ${job.status.name.lowercase()}",
                            job.fraction,
                            mapOf(
                                "videoId" to job.videoId,
                                "attempt" to job.attempt.toString(),
                            ),
                        ),
                    )
                }
                job.status == RenderStatus.RUNNING &&
                    lastFraction[job.id] != job.fraction ->
                    events.add(
                        CliEvent(
                            EventKind.PROGRESS,
                            atMs,
                            job.id,
                            "",
                            job.fraction,
                            mapOf(
                                "frames" to
                                    "${job.progressFrames}/${job.totalFrames}",
                            ),
                        ),
                    )
            }
            lastStatus[job.id] = job.status
            lastFraction[job.id] = job.fraction
        }
        return events
    }

    fun summary(jobs: List<RenderJob>): JsonValue =
        jsonObj {
            "total" to jobs.size
            for (status in RenderStatus.entries) {
                put(status.name.lowercase(), jobs.count { it.status == status })
            }
            "overallFraction" to
                if (jobs.isEmpty()) {
                    0.0
                } else {
                    jobs.sumOf { it.progressFrames }.toDouble() /
                        maxOf(1L, jobs.sumOf { it.totalFrames })
                }
        }
}

/** Human rendering of an event stream (one line per event). */
fun renderEventHuman(
    event: CliEvent,
    color: Boolean = false,
): String {
    val mark =
        when (event.kind) {
            EventKind.STARTED -> "▶"
            EventKind.PROGRESS -> "…"
            EventKind.LOG -> "·"
            EventKind.WARNING -> "!"
            EventKind.DONE -> "✓"
            EventKind.FAILED -> "✗"
            EventKind.HEARTBEAT -> "♥"
            EventKind.SNAPSHOT -> "▣"
        }
    val progress = event.fraction?.let { " " + Progress.bar(it, 16) } ?: ""
    val line = "$mark ${event.subject} ${event.message}$progress".trim()
    if (!color) return line
    return when (event.kind) {
        EventKind.DONE -> Ansi.success(line)
        EventKind.FAILED -> Ansi.error(line)
        EventKind.WARNING -> Ansi.warning(line)
        else -> line
    }
}

/**
 * Tail/follow over an in-memory log buffer: last N lines, grep filter,
 * and incremental reads by offset for `vs audit --follow`-style surfaces.
 */
class LogTail(
    private val capacity: Int = 5000,
) {
    private val lines = ArrayDeque<String>()
    private var totalSeen: Long = 0

    fun append(line: String) {
        lines.addLast(line)
        totalSeen++
        while (lines.size > capacity) lines.removeFirst()
    }

    fun appendAll(newLines: Iterable<String>) = newLines.forEach { append(it) }

    fun tail(
        count: Int,
        contains: String? = null,
        regex: String? = null,
    ): List<String> {
        val pattern =
            regex?.let {
                try {
                    Regex(it)
                } catch (e: Exception) {
                    null
                }
            }
        return lines
            .filter { line ->
                (contains == null || line.contains(contains, true)) &&
                    (pattern == null || pattern.containsMatchIn(line))
            }.takeLast(count)
    }

    /** Lines after [offset] (absolute), plus the new offset. */
    fun since(offset: Long): Pair<List<String>, Long> {
        val firstAvailable = totalSeen - lines.size
        val start = maxOf(offset, firstAvailable)
        val skip = (start - firstAvailable).toInt()
        return lines.drop(skip) to totalSeen
    }

    val size: Int get() = lines.size
    val offset: Long get() = totalSeen
}

/** Keybinding customization: parse, validate conflicts, merge over defaults. */
object Keymap {
    val defaults: Map<String, String> =
        linkedMapOf(
            "q" to "quit",
            "/" to "search",
            ":" to "command",
            "r" to "refresh",
            "s" to "sort",
            "?" to "help",
            "up" to "move-up",
            "down" to "move-down",
            "enter" to "open",
            "esc" to "back",
            "tab" to "cycle-pane",
        )
    val knownActions: Set<String> =
        defaults.values.toSet() +
            setOf(
                "move-up",
                "move-down",
                "page-up",
                "page-down",
                "first",
                "last",
                "screen-1",
                "screen-2",
                "screen-3",
                "screen-4",
                "screen-5",
                "screen-6",
                "screen-7",
                "screen-8",
            )

    data class Result(
        val bindings: Map<String, String>,
        val problems: List<String>,
    )

    /** Config form: `tui.keymap = "x=quit,space=open"` merged over defaults. */
    fun resolve(spec: String?): Result {
        val bindings = LinkedHashMap(defaults)
        val problems = mutableListOf<String>()
        if (spec.isNullOrBlank()) return Result(bindings, problems)
        for (entry in spec.split(',')) {
            val parts = entry.split('=', limit = 2).map { it.trim() }
            if (parts.size != 2 || parts.any { it.isEmpty() }) {
                problems.add("malformed keybinding '$entry' (want key=action)")
                continue
            }
            val (key, action) = parts
            if (action !in knownActions) {
                val near = TextUtil.suggest(action, knownActions)
                problems.add(
                    "unknown action '$action'" +
                        if (near.isNotEmpty()) {
                            " (did you mean ${near.joinToString(", ")}?)"
                        } else {
                            ""
                        },
                )
                continue
            }
            // Rebinding a key replaces it; two keys may share an action.
            bindings[key] = action
        }
        return Result(bindings, problems)
    }

    fun actionFor(
        bindings: Map<String, String>,
        event: KeyEvent,
    ): String? {
        return when (event) {
            is KeyEvent.CharKey -> bindings[event.char.toString()]
            is KeyEvent.Special ->
                bindings[
                    when (event.key) {
                        Key.UP -> "up"
                        Key.DOWN -> "down"
                        Key.ENTER -> "enter"
                        Key.ESCAPE -> "esc"
                        Key.TAB -> "tab"
                        Key.SPACE -> "space"
                        Key.PAGE_UP -> "page-up"
                        Key.PAGE_DOWN -> "page-down"
                        Key.HOME -> "home"
                        Key.END -> "end"
                        else -> return null
                    },
                ]
            is KeyEvent.Raw -> null
        }
    }

    fun describe(bindings: Map<String, String>): List<Pair<String, String>> =
        bindings.entries.sortedBy { it.value }.map { it.key to it.value }
}
