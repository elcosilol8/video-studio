package com.rotalex.videostudio.core.engine.cli2

/**
 * Batch scripts (`vs batch run file.vsbatch`): one CLI command per line
 * plus variables, loops, conditionals, retry and checkpoints. The point
 * is reproducible factory runs — a 90-reel plan as a reviewable file —
 * so execution is deterministic, every step reports its exit code, and a
 * checkpoint lets a crashed run resume without duplicating work.
 *
 * ```
 * # comment
 * set account = hazlo-ahora
 * each day in 1,2,3
 *   video create dia-$day --project reels --preset story-arc
 *   render enqueue dia-$day --priority normal
 * end
 * if $account == hazlo-ahora
 *   schedule add dia-1 --platform instagram --date 2027-01-04
 * else
 *   echo skipping schedule
 * end
 * retry 3 render tick --frames 600
 * ```
 */
sealed class BatchNode {
    data class Command(
        val argv: List<String>,
        val line: Int,
        val raw: String,
    ) : BatchNode()

    data class SetVar(
        val name: String,
        val value: String,
        val line: Int,
    ) : BatchNode()

    data class Echo(
        val text: String,
        val line: Int,
    ) : BatchNode()

    data class Each(
        val variable: String,
        val items: List<String>,
        val body: List<BatchNode>,
        val line: Int,
    ) : BatchNode()

    data class If(
        val condition: String,
        val thenBody: List<BatchNode>,
        val elseBody: List<BatchNode>,
        val line: Int,
    ) : BatchNode()

    data class Retry(
        val attempts: Int,
        val command: Command,
        val line: Int,
    ) : BatchNode()
}

class BatchParseException(
    message: String,
    val line: Int,
) : RuntimeException("line $line: $message")

object BatchParser {
    fun parse(script: String): List<BatchNode> {
        val lines = script.lines()
        val (nodes, next) = parseBlock(lines, 0, stopWords = emptySet())
        if (next < lines.size) {
            throw BatchParseException("unexpected '${lines[next].trim()}'", next + 1)
        }
        return nodes
    }

    private fun parseBlock(
        lines: List<String>,
        start: Int,
        stopWords: Set<String>,
    ): Pair<List<BatchNode>, Int> {
        val nodes = mutableListOf<BatchNode>()
        var i = start
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            val lineNo = i + 1
            i++
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val firstWord = trimmed.substringBefore(' ')
            if (firstWord in stopWords) return nodes to (i - 1)
            when (firstWord) {
                "set", "let" -> {
                    val rest = trimmed.removePrefix(firstWord).trim()
                    val eq = rest.indexOf('=')
                    if (eq <= 0) {
                        throw BatchParseException(
                            "expected: set name = value",
                            lineNo,
                        )
                    }
                    val name = rest.substring(0, eq).trim()
                    if (!Regex("""[A-Za-z_][A-Za-z0-9_]*""").matches(name)) {
                        throw BatchParseException("invalid variable name '$name'", lineNo)
                    }
                    nodes.add(
                        BatchNode.SetVar(
                            name,
                            rest.substring(eq + 1).trim().trim('"', '\''),
                            lineNo,
                        ),
                    )
                }
                "echo" ->
                    nodes.add(
                        BatchNode.Echo(
                            trimmed.removePrefix("echo").trim(),
                            lineNo,
                        ),
                    )
                "each" -> {
                    // each <var> in a,b,c   |   each <var> in 1..9
                    val m =
                        Regex("""each\s+([A-Za-z_][A-Za-z0-9_]*)\s+in\s+(.+)""")
                            .matchEntire(trimmed)
                            ?: throw BatchParseException(
                                "expected: each <var> in a,b,c",
                                lineNo,
                            )
                    val items = expandItems(m.groupValues[2].trim(), lineNo)
                    val (body, after) = parseBlock(lines, i, setOf("end"))
                    expectEnd(lines, after, lineNo, "each")
                    i = after + 1
                    nodes.add(BatchNode.Each(m.groupValues[1], items, body, lineNo))
                }
                "if" -> {
                    val condition = trimmed.removePrefix("if").trim()
                    if (condition.isEmpty()) {
                        throw BatchParseException("if needs a condition", lineNo)
                    }
                    val (thenBody, afterThen) = parseBlock(lines, i, setOf("else", "end"))
                    var elseBody: List<BatchNode> = emptyList()
                    var after = afterThen
                    if (after < lines.size && lines[after].trim() == "else") {
                        val (parsed, afterElse) = parseBlock(lines, after + 1, setOf("end"))
                        elseBody = parsed
                        after = afterElse
                    }
                    expectEnd(lines, after, lineNo, "if")
                    i = after + 1
                    nodes.add(BatchNode.If(condition, thenBody, elseBody, lineNo))
                }
                "retry" -> {
                    val m =
                        Regex("""retry\s+(\d+)\s+(.+)""").matchEntire(trimmed)
                            ?: throw BatchParseException(
                                "expected: retry <n> <command>",
                                lineNo,
                            )
                    val attempts = m.groupValues[1].toInt()
                    if (attempts !in 1..10) {
                        throw BatchParseException("retry attempts must be 1..10", lineNo)
                    }
                    nodes.add(
                        BatchNode.Retry(
                            attempts,
                            BatchNode.Command(emptyList(), lineNo, m.groupValues[2]),
                            lineNo,
                        ),
                    )
                }
                "end", "else" -> throw BatchParseException(
                    "unexpected '$firstWord' without a matching block",
                    lineNo,
                )
                else -> nodes.add(BatchNode.Command(emptyList(), lineNo, trimmed))
            }
        }
        return nodes to i
    }

    private fun expectEnd(
        lines: List<String>,
        index: Int,
        openedAt: Int,
        kind: String,
    ) {
        if (index >= lines.size || lines[index].trim() != "end") {
            throw BatchParseException(
                "'$kind' block opened here is never closed with 'end'",
                openedAt,
            )
        }
    }

    private fun expandItems(
        spec: String,
        lineNo: Int,
    ): List<String> {
        val range = Regex("""(-?\d+)\.\.(-?\d+)(?:\s+step\s+(\d+))?""").matchEntire(spec)
        if (range != null) {
            val from = range.groupValues[1].toInt()
            val to = range.groupValues[2].toInt()
            val step = range.groupValues[3].ifEmpty { "1" }.toInt()
            if (step < 1) throw BatchParseException("step must be >= 1", lineNo)
            val out = mutableListOf<String>()
            if (from <= to) {
                var v = from
                while (v <= to) {
                    out.add(v.toString())
                    v += step
                }
            } else {
                var v = from
                while (v >= to) {
                    out.add(v.toString())
                    v -= step
                }
            }
            if (out.size > 10000) {
                throw BatchParseException("each range too large (${out.size} items)", lineNo)
            }
            return out
        }
        return spec
            .split(',')
            .map { it.trim().trim('"', '\'') }
            .filter { it.isNotEmpty() }
    }

    /** Flat plan listing with indentation, for `vs batch plan`. */
    fun plan(
        nodes: List<BatchNode>,
        indent: Int = 0,
    ): List<String> {
        val pad = "  ".repeat(indent)
        val out = mutableListOf<String>()
        for (node in nodes) {
            when (node) {
                is BatchNode.Command -> out.add("$pad${node.raw}")
                is BatchNode.SetVar -> out.add("${pad}set ${node.name} = ${node.value}")
                is BatchNode.Echo -> out.add("${pad}echo ${node.text}")
                is BatchNode.Retry -> out.add("${pad}retry ${node.attempts} ${node.command.raw}")
                is BatchNode.Each -> {
                    out.add("${pad}each ${node.variable} in ${node.items.joinToString(",")}")
                    out.addAll(plan(node.body, indent + 1))
                    out.add("${pad}end")
                }
                is BatchNode.If -> {
                    out.add("${pad}if ${node.condition}")
                    out.addAll(plan(node.thenBody, indent + 1))
                    if (node.elseBody.isNotEmpty()) {
                        out.add("${pad}else")
                        out.addAll(plan(node.elseBody, indent + 1))
                    }
                    out.add("${pad}end")
                }
            }
        }
        return out
    }

    fun countCommands(nodes: List<BatchNode>): Int =
        nodes.sumOf { node ->
            when (node) {
                is BatchNode.Command, is BatchNode.Retry -> 1
                is BatchNode.Each -> countCommands(node.body) * node.items.size
                is BatchNode.If ->
                    maxOf(
                        countCommands(node.thenBody),
                        countCommands(node.elseBody),
                    )
                else -> 0
            }
        }
}

/** Condition evaluator: `$var == value`, `!=`, numeric comparisons, `exists`. */
object BatchCondition {
    fun evaluate(
        condition: String,
        vars: Map<String, String>,
    ): Boolean {
        val expanded = expand(condition, vars)
        val trimmed = expanded.trim()
        if (trimmed.startsWith("not ")) {
            return !evaluate(trimmed.removePrefix("not ").trim(), vars)
        }
        if (trimmed.startsWith("exists ")) {
            val name = trimmed.removePrefix("exists ").trim().removePrefix("$")
            return vars.containsKey(name)
        }
        for (op in listOf("==", "!=", ">=", "<=", ">", "<")) {
            val idx = trimmed.indexOf(op)
            if (idx > 0) {
                val left = trimmed.substring(0, idx).trim().trim('"', '\'')
                val right = trimmed.substring(idx + op.length).trim().trim('"', '\'')
                val ln = left.toDoubleOrNull()
                val rn = right.toDoubleOrNull()
                return when (op) {
                    "==" -> if (ln != null && rn != null) ln == rn else left == right
                    "!=" -> if (ln != null && rn != null) ln != rn else left != right
                    ">=" -> ln != null && rn != null && ln >= rn
                    "<=" -> ln != null && rn != null && ln <= rn
                    ">" -> ln != null && rn != null && ln > rn
                    "<" -> ln != null && rn != null && ln < rn
                    else -> false
                }
            }
        }
        // Bare value: truthy when non-empty and not false/0.
        return trimmed.isNotEmpty() && trimmed != "false" && trimmed != "0"
    }

    fun expand(
        text: String,
        vars: Map<String, String>,
    ): String {
        var out = text
        // ${var} first, then $var (longest names first to avoid prefix clashes).
        out =
            Regex("""\$\{([A-Za-z_][A-Za-z0-9_]*)\}""").replace(out) {
                vars[it.groupValues[1]] ?: ""
            }
        for ((name, value) in vars.entries.sortedByDescending { it.key.length }) {
            out = out.replace("\$$name", value)
        }
        return out
    }
}

data class BatchStepResult(
    val line: Int,
    val command: String,
    val exitCode: Int,
    val output: String = "",
    val skipped: Boolean = false,
    val attempts: Int = 1,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "line" to line
            "command" to command
            "exitCode" to exitCode
            "skipped" to skipped
            "attempts" to attempts
            if (output.isNotEmpty()) put("output", output)
        }
}

data class BatchReport(
    val steps: List<BatchStepResult>,
    val variables: Map<String, String>,
    val stoppedEarly: Boolean,
) {
    val succeeded: Int get() = steps.count { it.exitCode == 0 && !it.skipped }
    val failed: Int get() = steps.count { it.exitCode != 0 }
    val skipped: Int get() = steps.count { it.skipped }
    val exitCode: Int get() = if (failed == 0) 0 else 1

    fun toJson(): JsonValue =
        jsonObj {
            "steps" to JsonValue.Arr(steps.map { it.toJson() })
            "succeeded" to succeeded
            "failed" to failed
            "skipped" to skipped
            "stoppedEarly" to stoppedEarly
            "variables" to
                JsonValue.Obj(
                    LinkedHashMap(
                        variables.mapValues { JsonValue.Str(it.value) },
                    ),
                )
        }
}

/**
 * Executes a batch through a command runner (the dispatcher). Checkpoints
 * record completed `line:command` keys so a resume skips finished steps.
 */
class BatchRunner(
    private val runCommand: (List<String>) -> Pair<Int, String>,
    private val continueOnError: Boolean = false,
    private val completedKeys: MutableSet<String> = mutableSetOf(),
    private val onCheckpoint: (Set<String>) -> Unit = {},
) {
    fun run(
        nodes: List<BatchNode>,
        initialVars: Map<String, String> = emptyMap(),
    ): BatchReport {
        val vars = LinkedHashMap(initialVars)
        val steps = mutableListOf<BatchStepResult>()
        var stopped = false

        fun checkpointKey(
            line: Int,
            command: String,
        ) = "$line:$command"

        fun executeCommand(
            raw: String,
            line: Int,
            attempts: Int = 1,
        ): Boolean {
            val expanded = BatchCondition.expand(raw, vars)
            val key = checkpointKey(line, expanded)
            if (key in completedKeys) {
                steps.add(BatchStepResult(line, expanded, 0, skipped = true))
                return true
            }
            val argv =
                try {
                    ShellLexer.argv(expanded, vars)
                } catch (e: LexException) {
                    steps.add(
                        BatchStepResult(
                            line,
                            expanded,
                            ExitCode.USAGE.code,
                            "lex error: ${e.message}",
                        ),
                    )
                    return continueOnError
                }
            var attempt = 0
            var exit = 0
            var output = ""
            while (attempt < attempts) {
                attempt++
                val (code, out) = runCommand(argv)
                exit = code
                output = out
                if (exit == 0) break
            }
            steps.add(
                BatchStepResult(
                    line,
                    expanded,
                    exit,
                    output,
                    attempts = attempt,
                ),
            )
            if (exit == 0) {
                completedKeys.add(key)
                onCheckpoint(completedKeys.toSet())
                return true
            }
            return continueOnError
        }

        fun walk(nodes: List<BatchNode>): Boolean { // false = stop
            for (node in nodes) {
                val keepGoing =
                    when (node) {
                        is BatchNode.SetVar -> {
                            vars[node.name] = BatchCondition.expand(node.value, vars)
                            true
                        }
                        is BatchNode.Echo -> {
                            steps.add(
                                BatchStepResult(
                                    node.line,
                                    "echo",
                                    0,
                                    BatchCondition.expand(node.text, vars),
                                ),
                            )
                            true
                        }
                        is BatchNode.Command -> executeCommand(node.raw, node.line)
                        is BatchNode.Retry ->
                            executeCommand(node.command.raw, node.line, node.attempts)
                        is BatchNode.Each -> {
                            var ok = true
                            for (item in node.items) {
                                vars[node.variable] = item
                                if (!walk(node.body)) {
                                    ok = false
                                    break
                                }
                            }
                            ok
                        }
                        is BatchNode.If -> {
                            val branch =
                                if (BatchCondition.evaluate(node.condition, vars)) {
                                    node.thenBody
                                } else {
                                    node.elseBody
                                }
                            walk(branch)
                        }
                    }
                if (!keepGoing) {
                    stopped = true
                    return false
                }
            }
            return true
        }

        walk(nodes)
        return BatchReport(steps, vars, stopped)
    }

    companion object {
        fun checkpointToJson(keys: Set<String>): String = Json.write(jsonObj { "completed" to jsonArr(keys.sorted()) }, pretty = true)

        fun checkpointFromJson(text: String): MutableSet<String> {
            val parsed =
                Json.parseOrNull(text) as? JsonValue.Obj
                    ?: return mutableSetOf()
            return parsed
                .arr("completed")
                .mapNotNull { it.asStringOrNull() }
                .toMutableSet()
        }
    }
}
