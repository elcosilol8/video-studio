package com.rotalex.videostudio.core.engine.design

/**
 * The `design-check` command as a pure class: arguments and file contents
 * in, exit code and output text out. No framework, no process globals, no
 * direct file IO, so the real binary, tests and a future MCP adapter all
 * drive the exact same logic. Exit codes: 0 ok, 1 findings, 2 could not
 * check (bad arguments, unreadable input, un-checkable design).
 */

/** File access the command needs, injected by the host binary. */
public interface DesignCliIo {
    /** Returns file text, or null when the file does not exist. */
    public fun readText(path: String): String?
}

/** In-memory IO for tests and embedded use. */
public class MapDesignCliIo(
    private val files: Map<String, String>,
) : DesignCliIo {
    override fun readText(path: String): String? = files[path]
}

/** What the command produced: exit code plus separated output streams. */
public data class CliResult(
    public val exitCode: Int,
    public val stdout: String,
    public val stderr: String = "",
)

/** Parsed command line; [error] non-null means exit 2 with usage. */
public data class ParsedDesignArgs(
    public val subcommand: String = "check",
    public val recipePath: String? = null,
    public val productPath: String? = null,
    public val designPath: String? = null,
    public val accountId: String? = null,
    public val json: Boolean = false,
    public val strict: Boolean = false,
    public val gate: Boolean = false,
    public val gatePolicy: GatePolicy = GatePolicy.STANDARD,
    public val staleWarnings: Boolean = false,
    public val adjustVerbs: List<AdjustVerb> = emptyList(),
    public val adaptCanvas: CanvasSpec? = null,
    public val tokenFormat: String = "json",
    public val help: Boolean = false,
    public val error: String? = null,
)

/** Usage text; also the `--help` output. */
public val DESIGN_CHECK_USAGE: String =
    """
    video-studio design-check - deterministic design rules for declared scenes

    usage:
      design-check check   --recipe <file> [--product PRODUCT.md] [--design DESIGN.md]
                           [--json] [--strict] [--gate] [--gate-policy standard|strict|advisory]
                           [--stale-warnings]
      design-check adjust  --recipe <file> --verb <bolder|quieter|distill|typeset|layout|
                           animate|polish|harden|adapt> [--verb ...] [--canvas 9:16|1:1|16:9]
                           [--product PRODUCT.md] [--design DESIGN.md] [--json]
      design-check tokens  --recipe <file> [--format json|css|kotlin]
                           [--product PRODUCT.md] [--design DESIGN.md]
      design-check score   --recipe <file> [--json]

    exit codes: 0 ok, 1 findings, 2 could not check
    """.trimIndent()

/**
 * Parses arguments without touching IO. The first positional token is the
 * subcommand (`check` when omitted); flags may appear in any order.
 */
public fun parseDesignArgs(args: List<String>): ParsedDesignArgs {
    var parsed = ParsedDesignArgs()
    var index = 0

    fun fail(message: String): ParsedDesignArgs = parsed.copy(error = message)
    while (index < args.size) {
        val arg = args[index]

        fun nextValue(flag: String): String? {
            index++
            return args.getOrNull(index) ?: run {
                parsed = fail("$flag needs a value")
                null
            }
        }
        when {
            arg == "--help" || arg == "-h" -> parsed = parsed.copy(help = true)
            arg == "--json" -> parsed = parsed.copy(json = true)
            arg == "--strict" -> parsed = parsed.copy(strict = true)
            arg == "--gate" -> parsed = parsed.copy(gate = true)
            arg == "--stale-warnings" -> parsed = parsed.copy(staleWarnings = true)
            arg == "--recipe" -> nextValue(arg)?.let { parsed = parsed.copy(recipePath = it) }
            arg == "--product" -> nextValue(arg)?.let { parsed = parsed.copy(productPath = it) }
            arg == "--design" -> nextValue(arg)?.let { parsed = parsed.copy(designPath = it) }
            arg == "--account" -> nextValue(arg)?.let { parsed = parsed.copy(accountId = it) }
            arg == "--format" -> nextValue(arg)?.let { parsed = parsed.copy(tokenFormat = it.lowercase()) }
            arg == "--gate-policy" -> {
                val value = nextValue(arg)
                val policy =
                    when (value?.lowercase()) {
                        "standard" -> GatePolicy.STANDARD
                        "strict" -> GatePolicy.STRICT
                        "advisory", "advisory-only" -> GatePolicy.ADVISORY_ONLY
                        else -> null
                    }
                parsed =
                    if (policy == null) {
                        fail("unknown gate policy '$value'")
                    } else {
                        parsed.copy(gatePolicy = policy, gate = true)
                    }
            }
            arg == "--verb" -> {
                val value = nextValue(arg)
                val verb = value?.let { AdjustVerb.parseOrNull(it) }
                parsed =
                    if (verb == null) {
                        fail("unknown adjust verb '$value'")
                    } else {
                        parsed.copy(adjustVerbs = parsed.adjustVerbs + verb)
                    }
            }
            arg == "--canvas" -> {
                val value = nextValue(arg)
                val canvas =
                    when (value) {
                        "9:16" -> CanvasSpec.VERTICAL_9_16
                        "1:1" -> CanvasSpec.SQUARE_1_1
                        "16:9" -> CanvasSpec.HORIZONTAL_16_9
                        else -> null
                    }
                parsed =
                    if (canvas == null) {
                        fail("unknown canvas '$value', expected 9:16, 1:1 or 16:9")
                    } else {
                        parsed.copy(adaptCanvas = canvas)
                    }
            }
            arg.startsWith("--recipe=") -> parsed = parsed.copy(recipePath = arg.substringAfter('='))
            arg.startsWith("--product=") -> parsed = parsed.copy(productPath = arg.substringAfter('='))
            arg.startsWith("--design=") -> parsed = parsed.copy(designPath = arg.substringAfter('='))
            arg.startsWith("--verb=") -> {
                val value = arg.substringAfter('=')
                val verb = AdjustVerb.parseOrNull(value)
                parsed =
                    if (verb == null) {
                        fail("unknown adjust verb '$value'")
                    } else {
                        parsed.copy(adjustVerbs = parsed.adjustVerbs + verb)
                    }
            }
            arg.startsWith("-") -> return fail("unknown flag '$arg'")
            parsed.recipePath == null &&
                arg in setOf("check", "adjust", "tokens", "score") &&
                parsed.subcommand == "check" -> parsed = parsed.copy(subcommand = arg)
            parsed.recipePath == null -> parsed = parsed.copy(recipePath = arg)
            else -> return fail("unexpected argument '$arg'")
        }
        if (parsed.error != null) return parsed
        index++
    }
    if (parsed.help) return parsed
    if (parsed.recipePath == null) return fail("a recipe file is required")
    if (parsed.subcommand == "adjust" && parsed.adjustVerbs.isEmpty()) {
        return fail("adjust needs at least one --verb")
    }
    if (parsed.subcommand == "tokens" && parsed.tokenFormat !in setOf("json", "css", "kotlin")) {
        return fail("unknown token format '${parsed.tokenFormat}'")
    }
    return parsed
}

/**
 * The command itself. Construct once, call [run] per invocation; all state
 * lives in the arguments and the injected IO.
 */
public class DesignCheckCommand(
    private val io: DesignCliIo,
) {
    /** Runs one invocation and returns its exit code and output. */
    public fun run(args: List<String>): CliResult {
        val parsed = parseDesignArgs(args)
        if (parsed.help) return CliResult(exitCode = 0, stdout = DESIGN_CHECK_USAGE)
        if (parsed.error != null) {
            return CliResult(
                exitCode = 2,
                stdout = "",
                stderr = "error: ${parsed.error}\n\n$DESIGN_CHECK_USAGE",
            )
        }
        val recipePath =
            parsed.recipePath
                ?: return CliResult(2, "", "error: a recipe file is required")
        val recipeText =
            io.readText(recipePath)
                ?: return CliResult(2, "", "error: cannot read recipe '$recipePath'")
        val recipe = parseRecipe(recipeText)
        val design = recipe.design
        if (design == null || recipe.errors.isNotEmpty()) {
            val messages = recipe.diagnostics.joinToString("\n") { "  $it" }
            return CliResult(
                exitCode = 2,
                stdout = "",
                stderr = "error: recipe '$recipePath' could not be parsed\n$messages",
            )
        }
        val context = loadContext(parsed, design)
        val notes =
            recipe.diagnostics
                .filter { !it.isError }
                .joinToString("\n") { "note: $it" }
        return when (parsed.subcommand) {
            "check" -> runCheck(parsed, design, context, notes)
            "score" -> runScore(parsed, design, context)
            "adjust" -> runAdjust(parsed, design, context)
            "tokens" -> runTokens(parsed, design, context)
            else -> CliResult(2, "", "error: unknown subcommand '${parsed.subcommand}'")
        }
    }

    private fun loadContext(
        parsed: ParsedDesignArgs,
        design: VideoDesign,
    ): AccountContext {
        val productText = parsed.productPath?.let { io.readText(it) }
        val designText = parsed.designPath?.let { io.readText(it) }
        return parseAccountContext(
            accountId = parsed.accountId ?: design.accountId,
            productMarkdown = productText,
            designMarkdown = designText,
            productSource = parsed.productPath ?: "PRODUCT.md",
            designSource = parsed.designPath ?: "DESIGN.md",
        )
    }

    private fun checkerFor(parsed: ParsedDesignArgs): DesignChecker =
        DesignChecker(
            CheckerConfig(
                staleWaiverPolicy =
                    if (parsed.staleWarnings) {
                        StaleWaiverPolicy.WARN
                    } else {
                        StaleWaiverPolicy.FAIL
                    },
                strictWarnings = parsed.strict,
            ),
        )

    private fun runCheck(
        parsed: ParsedDesignArgs,
        design: VideoDesign,
        context: AccountContext,
        notes: String,
    ): CliResult {
        val report = checkerFor(parsed).check(design, context)
        val gate = if (parsed.gate) evaluateGate(report, parsed.gatePolicy) else null
        val exitCode = gate?.exitCode ?: report.exitCode
        val stdout =
            if (parsed.json) {
                val base = reportToJson(report)
                val withGate =
                    if (gate != null) {
                        JsonValue.Obj(base.entries + ("gate" to gateToJson(gate, parsed.gatePolicy)))
                    } else {
                        base
                    }
                writeJson(withGate)
            } else {
                buildString {
                    if (notes.isNotEmpty()) appendLine(notes)
                    append(renderHumanReport(report))
                    if (gate != null) {
                        appendLine()
                        append(renderGateLine(gate))
                    }
                }
            }
        return CliResult(exitCode = exitCode, stdout = stdout)
    }

    private fun runScore(
        parsed: ParsedDesignArgs,
        design: VideoDesign,
        context: AccountContext,
    ): CliResult {
        val report = checkerFor(parsed).check(design, context)
        val score =
            report.score
                ?: return CliResult(2, "", "error: design could not be checked: ${report.problems.joinToString("; ")}")
        val stdout =
            if (parsed.json) {
                writeJson(
                    jsonObject(
                        "video" to design.id.json(),
                        "account" to design.accountId.json(),
                        "score" to score.score.json(),
                        "grade" to score.grade.name.json(),
                        "p0" to score.p0.json(),
                        "p1" to score.p1.json(),
                        "p2" to score.p2.json(),
                        "p3" to score.p3.json(),
                        "waived" to score.waivedCount.json(),
                        "scoringVersion" to score.scoringVersion.json(),
                    ),
                )
            } else {
                "${design.id}: ${score.summaryLine()}"
            }
        return CliResult(exitCode = report.exitCode, stdout = stdout)
    }

    private fun runAdjust(
        parsed: ParsedDesignArgs,
        design: VideoDesign,
        context: AccountContext,
    ): CliResult {
        var current = design
        val allChanges = mutableListOf<String>()
        val allWarnings = mutableListOf<String>()
        for (verb in parsed.adjustVerbs) {
            val result =
                applyAdjust(
                    design = current,
                    context = context,
                    command = AdjustCommand(verb = verb, targetCanvas = parsed.adaptCanvas),
                )
            current = result.design
            allChanges += result.changes.map { "${verb.name.lowercase()}: $it" }
            allWarnings += result.warnings.map { "${verb.name.lowercase()}: $it" }
        }
        val reportAfter = checkerFor(parsed).check(current, context)
        val stdout =
            if (parsed.json) {
                writeJson(
                    jsonObject(
                        "video" to design.id.json(),
                        "verbs" to jsonArray(parsed.adjustVerbs.map { it.name.lowercase().json() }),
                        "changes" to jsonArray(allChanges.map { it.json() }),
                        "warnings" to jsonArray(allWarnings.map { it.json() }),
                        "recipe" to renderRecipe(current).json(),
                        "scoreAfter" to reportAfter.score?.score?.json(),
                        "exitCodeAfter" to reportAfter.exitCode.json(),
                    ),
                )
            } else {
                buildString {
                    appendLine("adjust ${parsed.adjustVerbs.joinToString(", ") { it.name.lowercase() }} on ${design.id}")
                    if (allChanges.isEmpty()) {
                        appendLine("changes: none")
                    } else {
                        appendLine("changes:")
                        allChanges.forEach { appendLine("  - $it") }
                    }
                    if (allWarnings.isNotEmpty()) {
                        appendLine("warnings:")
                        allWarnings.forEach { appendLine("  - $it") }
                    }
                    reportAfter.score?.let { appendLine("score after: ${it.summaryLine()}") }
                    appendLine()
                    append(renderRecipe(current))
                }
            }
        return CliResult(exitCode = 0, stdout = stdout)
    }

    private fun runTokens(
        parsed: ParsedDesignArgs,
        design: VideoDesign,
        context: AccountContext,
    ): CliResult {
        val report = checkerFor(parsed).check(design, context)
        if (report.exitCode == 2) {
            return CliResult(
                exitCode = 2,
                stdout = "",
                stderr = "error: cannot extract tokens: ${report.problems.joinToString("; ")}",
            )
        }
        val tokens = extractTokens(design, report.score)
        val stdout =
            when (parsed.tokenFormat) {
                "css" -> renderTokensCss(tokens)
                "kotlin" -> renderTokensKotlin(tokens)
                else -> writeJson(tokensToJson(tokens))
            }
        val stderr =
            if (report.failures.isNotEmpty()) {
                "warning: design has ${report.failures.size} failing finding(s); tokens extracted anyway"
            } else {
                ""
            }
        return CliResult(exitCode = 0, stdout = stdout, stderr = stderr)
    }
}
