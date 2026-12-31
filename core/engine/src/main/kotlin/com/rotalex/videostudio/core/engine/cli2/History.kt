package com.rotalex.videostudio.core.engine.cli2

/**
 * Command history with frecency ranking, plus user aliases. History is
 * what makes the TUI palette and shell completion feel smart: commands
 * you run often in a project float up. Secrets are redacted on record,
 * never stored.
 */
data class HistoryEntry(
    val command: String,
    val atMs: Long,
    val exitCode: Int,
    val account: String = "",
    val durationMs: Long = 0,
    val runs: Int = 1,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "command" to command
            "at" to atMs
            "exitCode" to exitCode
            "account" to account
            "durationMs" to durationMs
            "runs" to runs
        }

    companion object {
        fun fromJson(obj: JsonValue.Obj): HistoryEntry? {
            val command = obj.str("command") ?: return null
            return HistoryEntry(
                command,
                obj.long("at") ?: 0,
                obj.long("exitCode")?.toInt() ?: 0,
                obj.str("account") ?: "",
                obj.long("durationMs") ?: 0,
                obj.long("runs")?.toInt() ?: 1,
            )
        }
    }
}

class CommandHistory(
    val capacity: Int = 1000,
) {
    private val entries = mutableListOf<HistoryEntry>()
    val size: Int get() = entries.size

    fun all(): List<HistoryEntry> = entries.toList()

    fun record(
        command: String,
        atMs: Long,
        exitCode: Int,
        account: String = "",
        durationMs: Long = 0,
    ) {
        val cleaned = Redactor.redact(command.trim())
        if (cleaned.isEmpty()) return
        // Consecutive duplicates collapse into the newest timestamp.
        val last = entries.lastOrNull()
        if (last?.command == cleaned) {
            entries[entries.lastIndex] =
                HistoryEntry(
                    cleaned,
                    atMs,
                    exitCode,
                    account,
                    durationMs,
                    last.runs + 1,
                )
            return
        }
        entries.add(HistoryEntry(cleaned, atMs, exitCode, account, durationMs))
        while (entries.size > capacity) entries.removeAt(0)
    }

    /** Most recent first, optionally filtered by substring. */
    fun recent(
        limit: Int = 20,
        contains: String? = null,
    ): List<HistoryEntry> =
        entries
            .asReversed()
            .filter { contains == null || it.command.contains(contains, true) }
            .take(limit)

    /**
     * Frecency: frequency weighted by recency decay. [nowMs] is injected;
     * a command run an hour ago counts more than one from last month.
     */
    fun frecency(
        nowMs: Long,
        limit: Int = 10,
        account: String? = null,
    ): List<Pair<String, Double>> {
        val scores = LinkedHashMap<String, Double>()
        for (entry in entries) {
            if (account != null &&
                entry.account.isNotEmpty() &&
                entry.account != account
            ) {
                continue
            }
            val ageHours = maxOf(0.0, (nowMs - entry.atMs) / 3_600_000.0)
            val decay =
                when {
                    ageHours < 1 -> 4.0
                    ageHours < 24 -> 2.0
                    ageHours < 24 * 7 -> 1.0
                    ageHours < 24 * 30 -> 0.5
                    else -> 0.25
                }
            val successBonus = if (entry.exitCode == 0) 1.0 else 0.5
            scores[entry.command] = (scores[entry.command] ?: 0.0) +
                decay * successBonus * entry.runs
        }
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key to it.value }
    }

    /** Prefix search for shell-style up-arrow completion. */
    fun searchPrefix(
        prefix: String,
        limit: Int = 10,
    ): List<String> =
        entries
            .asReversed()
            .map { it.command }
            .filter { it.startsWith(prefix) }
            .distinct()
            .take(limit)

    fun stats(): JsonValue {
        val byCommand = entries.groupBy { it.command.substringBefore(' ') }
        val failures = entries.count { it.exitCode != 0 }
        return jsonObj {
            "total" to entries.sumOf { it.runs }
            "failures" to failures
            "failureRate" to
                if (entries.isEmpty()) {
                    0.0
                } else {
                    failures.toDouble() / entries.size
                }
            "topCommands" to
                JsonValue.Arr(
                    byCommand.entries
                        .sortedByDescending { it.value.size }
                        .take(10)
                        .map { (name, runs) ->
                            jsonObj {
                                "command" to name
                                "runs" to runs.sumOf { it.runs }
                            }
                        },
                )
            "avgDurationMs" to
                if (entries.isEmpty()) {
                    0
                } else {
                    entries.sumOf { it.durationMs } / entries.size
                }
        }
    }

    fun serialize(): String =
        entries.joinToString("\n") {
            Json.write(it.toJson())
        }

    fun load(text: String) {
        entries.clear()
        for (line in text.lines()) {
            if (line.isBlank()) continue
            val parsed = Json.parseOrNull(line) as? JsonValue.Obj ?: continue
            HistoryEntry.fromJson(parsed)?.let { entries.add(it) }
        }
        while (entries.size > capacity) entries.removeAt(0)
    }

    fun clear() = entries.clear()
}

/**
 * User aliases from config (`alias.<name> = "project list"`), expanded
 * before parsing with recursion detection. Built-in aliases cover the
 * commands people type fifty times a day.
 */
object Aliases {
    val builtin: Map<String, String> =
        mapOf(
            "ls" to "project list",
            "vids" to "video list",
            "queue" to "render list",
            "q" to "queue stats",
            "cal" to "schedule list",
            "stats" to "analytics summary",
            "doc" to "doctor",
        )

    fun fromConfig(config: CliConfig): Map<String, String> =
        config.values.entries
            .filter { it.key.startsWith("alias.") }
            .associate { it.key.removePrefix("alias.") to it.value }

    sealed class Expansion {
        data class Ok(
            val argv: List<String>,
            val via: List<String>,
        ) : Expansion()

        data class Err(
            val error: CliError,
        ) : Expansion()
    }

    /**
     * Expand the first word while it names an alias. Alias bodies are
     * lexed with the shell lexer; extra user args append at the end.
     * An alias that expands to itself (directly or in a cycle) errors.
     */
    fun expand(
        argv: List<String>,
        aliases: Map<String, String>,
    ): Expansion {
        if (argv.isEmpty()) return Expansion.Ok(argv, emptyList())
        var current = argv
        val via = mutableListOf<String>()
        var depth = 0
        while (true) {
            val head = current.firstOrNull() ?: break
            val body = aliases[head] ?: break
            if (head in via || depth >= 10) {
                return Expansion.Err(
                    CliError(
                        "alias-cycle",
                        "alias cycle detected: ${(via + head).joinToString(" -> ")}",
                        "fix the alias definitions in config",
                        ExitCode.USAGE,
                    ),
                )
            }
            via.add(head)
            depth++
            val bodyArgv =
                try {
                    ShellLexer.argv(body)
                } catch (e: LexException) {
                    return Expansion.Err(
                        CliError(
                            "invalid-alias",
                            "alias '$head' does not parse: ${e.message}",
                            exit = ExitCode.USAGE,
                        ),
                    )
                }
            if (bodyArgv.isEmpty()) break
            // Self-reference with extra words (ls = "ls -a") is a cycle too
            // unless the body head is a real command shadowed by the alias;
            // we treat any repeat as a cycle for predictability.
            current = bodyArgv + current.drop(1)
        }
        return Expansion.Ok(current, via)
    }

    fun validate(
        aliases: Map<String, String>,
        root: CommandSpec,
    ): List<String> {
        val problems = mutableListOf<String>()
        val commandNames =
            root
                .visibleChildren()
                .flatMap { listOf(it.name) + it.aliases }
                .toSet()
        for ((name, body) in aliases) {
            if (!Regex("""[a-z][a-z0-9-]*""").matches(name)) {
                problems.add("alias '$name' must be kebab-case")
            }
            if (name in commandNames) {
                problems.add("alias '$name' shadows a real command")
            }
            when (val expansion = expand(listOf(name), aliases)) {
                is Expansion.Err -> problems.add(expansion.error.message)
                is Expansion.Ok -> {
                    val target =
                        root.find(
                            expansion.argv.takeWhile {
                                !it.startsWith("-")
                            },
                        )
                    if (target == null) {
                        problems.add(
                            "alias '$name' points at unknown " +
                                "command '${expansion.argv.joinToString(" ")}'",
                        )
                    }
                }
            }
        }
        return problems
    }
}
