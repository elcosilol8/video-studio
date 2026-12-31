package com.rotalex.videostudio.core.engine.cli2

/**
 * argv parser over a [CommandSpec] tree.
 *
 * Supported surface (POSIX-flavoured, matching what Clikt would give us):
 * subcommands + aliases anywhere before positionals, `--opt value`,
 * `--opt=value`, `-o value`, `-ovalue`, `-o=value`, bundled short flags
 * (`-yq`), `--no-<flag>` negation, `--` terminator, negative numbers as
 * values, comma lists for multiple options, env/config/default fallback
 * with provenance, unique-prefix abbreviation (opt-in), typo suggestions.
 */
sealed class ParseResult {
    data class Success(
        val parsed: ParsedCommand,
    ) : ParseResult()

    data class Help(
        val path: List<String>,
        val spec: CommandSpec,
    ) : ParseResult()

    data class Version(
        val path: List<String>,
    ) : ParseResult()

    data class Failure(
        val error: CliError,
        val path: List<String>,
        val spec: CommandSpec?,
    ) : ParseResult()
}

data class ParserOptions(
    val allowAbbreviations: Boolean = false,
    val env: Map<String, String> = emptyMap(),
    val config: Map<String, String> = emptyMap(), // configKey -> raw value
    val version: String = "0.1.0",
)

object CliParser {
    fun parse(
        root: CommandSpec,
        argv: List<String>,
        options: ParserOptions = ParserOptions(),
    ): ParseResult {
        // Phase 1: walk the command tree. Global options may appear before
        // the subcommand; leaf options after it. We collect raw tokens per
        // level, then validate once the leaf is known.
        var node = root
        val path = mutableListOf(root.name)
        val deferred = mutableListOf<String>() // option tokens seen at group levels
        var i = 0
        var sawTerminator = false
        while (i < argv.size) {
            val token = argv[i]
            if (token == "--") {
                sawTerminator = true
                i++
                break
            }
            if (token == "--version" && node === root) {
                return ParseResult.Version(path)
            }
            if (token.startsWith("-") && token != "-") {
                // Option at this level: defer with its value if it takes one
                // and is not a known flag of the current node/globals.
                deferred.add(token)
                val takesValue = optionTakesValue(node, token, options)
                if (takesValue &&
                    !token.contains('=') &&
                    i + 1 < argv.size &&
                    !looksLikeOption(argv[i + 1], node)
                ) {
                    deferred.add(argv[i + 1])
                    i++
                } else if (takesValue &&
                    !token.contains('=') &&
                    i + 1 < argv.size &&
                    isNegativeNumber(argv[i + 1])
                ) {
                    deferred.add(argv[i + 1])
                    i++
                }
                i++
                continue
            }
            val child = node.child(token)
            if (child != null) {
                node = child
                path.add(child.name)
                i++
                continue
            }
            if (node.isGroup) {
                val names =
                    node
                        .visibleChildren()
                        .flatMap { listOf(it.name) + it.aliases }
                val suggestions = TextUtil.suggest(token, names)
                val hint =
                    when {
                        suggestions.isNotEmpty() ->
                            "did you mean: ${suggestions.joinToString(", ")}?"
                        else -> "run '${path.joinToString(" ")} --help' to list commands"
                    }
                return failure(
                    "unknown-command",
                    "unknown command '$token' for '${path.joinToString(" ")}'",
                    hint,
                    path,
                    node,
                )
            }
            break // first positional of a leaf command
        }
        val rest = if (sawTerminator) listOf("--") + argv.drop(i) else argv.drop(i)
        val leafTokens = deferred + rest

        if (node.isGroup) {
            // A group with no subcommand: help, unless only --help was given
            // (same thing) or an unknown option sneaks in.
            val unknown =
                leafTokens.firstOrNull {
                    it.startsWith("-") &&
                        it != "--" &&
                        it != "-h" &&
                        it != "--help" &&
                        resolveOption(node, it, options) == null &&
                        GLOBAL_OPTIONS.none { g -> matchesOptionToken(g, it) }
                }
            if (unknown != null) {
                return failure(
                    "unknown-option",
                    "unknown option '$unknown'",
                    "run '${path.joinToString(" ")} --help'",
                    path,
                    node,
                )
            }
            return ParseResult.Help(path, node)
        }
        return parseLeaf(root, node, path, leafTokens, options)
    }

    private fun failure(
        code: String,
        message: String,
        hint: String?,
        path: List<String>,
        spec: CommandSpec?,
    ): ParseResult.Failure =
        ParseResult.Failure(
            CliError(code, message, hint, ExitCode.USAGE),
            path,
            spec,
        )

    private fun isNegativeNumber(s: String): Boolean = Regex("""-\d+(\.\d+)?""").matches(s)

    private fun looksLikeOption(
        s: String,
        node: CommandSpec,
    ): Boolean {
        if (!s.startsWith("-") || s == "-") return false
        if (isNegativeNumber(s)) return false
        return true
    }

    private fun matchesOptionToken(
        opt: OptionSpec,
        token: String,
    ): Boolean {
        val name = token.removePrefix("--").substringBefore('=')
        if (token.startsWith("--")) return name == opt.name || name == "no-" + opt.name
        if (token.startsWith("-") && token.length >= 2) {
            return opt.short != null && token[1] == opt.short
        }
        return false
    }

    private fun resolveOption(
        node: CommandSpec,
        token: String,
        options: ParserOptions,
    ): OptionSpec? {
        val all = node.options + GLOBAL_OPTIONS
        if (token.startsWith("--")) {
            val name = token.removePrefix("--").substringBefore('=')
            all.firstOrNull { it.name == name }?.let { return it }
            if (name.startsWith("no-")) {
                all
                    .firstOrNull { it.name == name.removePrefix("no-") && it.negatable }
                    ?.let { return it }
            }
            if (options.allowAbbreviations) {
                val matches = all.filter { it.name.startsWith(name) }
                if (matches.size == 1) return matches[0]
            }
            return null
        }
        if (token.startsWith("-") && token.length >= 2) {
            return all.firstOrNull { it.short == token[1] }
        }
        return null
    }

    private fun optionTakesValue(
        node: CommandSpec,
        token: String,
        options: ParserOptions,
    ): Boolean {
        val opt = resolveOption(node, token, options) ?: return false
        if (opt.isFlag) return false
        // Bundled shorts: only the last char may take a value; `-ovalue`
        // carries it inline, so no following token is consumed.
        if (token.startsWith("-") && !token.startsWith("--") && token.length > 2) {
            return false
        }
        return true
    }

    private fun parseLeaf(
        root: CommandSpec,
        node: CommandSpec,
        path: List<String>,
        tokens: List<String>,
        options: ParserOptions,
    ): ParseResult {
        val allOptions =
            node.options +
                GLOBAL_OPTIONS.filter { g ->
                    node.options.none { it.name == g.name }
                }
        val byName = allOptions.associateBy { it.name }
        val byShort = allOptions.mapNotNull { o -> o.short?.let { it to o } }.toMap()
        val values = LinkedHashMap<String, MutableList<String>>()
        val flags = mutableSetOf<String>()
        val sources = LinkedHashMap<String, ValueSource>()
        val warnings = mutableListOf<String>()
        val positionals = mutableListOf<String>()
        var terminated = false
        var i = 0

        fun record(
            opt: OptionSpec,
            raw: String,
        ): ParseResult.Failure? {
            opt.type.validate(raw, opt.choices)?.let {
                return failure(
                    "invalid-value",
                    "invalid value for ${opt.longForm}: $it",
                    opt.choices
                        .takeIf { c -> c.isNotEmpty() }
                        ?.let { c -> "choices: ${c.joinToString(", ")}" },
                    path,
                    node,
                )
            }
            opt.rangeError(raw)?.let {
                return failure("invalid-value", it, null, path, node)
            }
            if (!opt.multiple && values[opt.name]?.isNotEmpty() == true) {
                warnings.add("${opt.longForm} given more than once; last value wins")
            }
            values.getOrPut(opt.name) { mutableListOf() }.add(raw)
            sources[opt.name] = ValueSource.CLI
            opt.deprecated?.let { warnings.add("${opt.longForm} is deprecated: $it") }
            return null
        }

        while (i < tokens.size) {
            val token = tokens[i]
            when {
                terminated -> positionals.add(token)
                token == "--" -> terminated = true
                token == "--help" || token == "-h" -> return ParseResult.Help(path, node)
                token == "--version" && path.size == 1 -> return ParseResult.Version(path)
                token.startsWith("--") -> {
                    val body = token.removePrefix("--")
                    val eq = body.indexOf('=')
                    val name = if (eq >= 0) body.substring(0, eq) else body
                    val inline = if (eq >= 0) body.substring(eq + 1) else null
                    var opt = byName[name]
                    var negated = false
                    if (opt == null && name.startsWith("no-")) {
                        val base = byName[name.removePrefix("no-")]
                        if (base != null && base.negatable) {
                            opt = base
                            negated = true
                        }
                    }
                    if (opt == null && options.allowAbbreviations) {
                        val matches = allOptions.filter { it.name.startsWith(name) }
                        if (matches.size == 1) {
                            opt = matches[0]
                        } else if (matches.size > 1) {
                            return failure(
                                "ambiguous-option",
                                "option '--$name' is ambiguous",
                                "matches: ${matches.joinToString(", ") { it.longForm }}",
                                path,
                                node,
                            )
                        }
                    }
                    if (opt == null) {
                        val suggestions =
                            TextUtil.suggest(
                                name,
                                allOptions.map { it.name } +
                                    allOptions.filter { it.negatable }.map { "no-" + it.name },
                            )
                        return failure(
                            "unknown-option",
                            "unknown option '--$name' for '${path.joinToString(" ")}'",
                            suggestions
                                .takeIf { it.isNotEmpty() }
                                ?.let { "did you mean: " + it.joinToString(", ") { s -> "--$s" } + "?" },
                            path,
                            node,
                        )
                    }
                    if (opt.isFlag) {
                        if (inline != null) {
                            val b =
                                ValueType.parseBool(inline)
                                    ?: return failure(
                                        "invalid-value",
                                        "${opt.longForm} takes no value (got '$inline')",
                                        null,
                                        path,
                                        node,
                                    )
                            if (b) flags.add(opt.name) else flags.remove(opt.name)
                            values.getOrPut(opt.name) { mutableListOf() }.add(b.toString())
                        } else if (negated) {
                            flags.remove(opt.name)
                            values.getOrPut(opt.name) { mutableListOf() }.add("false")
                        } else {
                            flags.add(opt.name)
                            values.getOrPut(opt.name) { mutableListOf() }.add("true")
                        }
                        sources[opt.name] = ValueSource.CLI
                        opt.deprecated?.let { warnings.add("${opt.longForm} is deprecated: $it") }
                    } else {
                        val raw =
                            inline ?: run {
                                val next = tokens.getOrNull(i + 1)
                                if (next == null ||
                                    (
                                        looksLikeOption(next, node) &&
                                            resolveOption(node, next, options) != null
                                    )
                                ) {
                                    return failure(
                                        "missing-value",
                                        "option ${opt.longForm} requires a value <${opt.displayMetavar()}>",
                                        null,
                                        path,
                                        node,
                                    )
                                }
                                i++
                                next
                            }
                        record(opt, raw)?.let { return it }
                    }
                }
                token.startsWith("-") && token.length > 1 && !isNegativeNumber(token) -> {
                    // Short cluster: flags bundle, a value option ends it.
                    var j = 1
                    var consumedNext = false
                    while (j < token.length) {
                        val c = token[j]
                        val opt =
                            byShort[c] ?: run {
                                val known = byShort.keys.map { "-$it" }
                                return failure(
                                    "unknown-option",
                                    "unknown option '-$c' for '${path.joinToString(" ")}'",
                                    TextUtil
                                        .suggest("-$c", known)
                                        .takeIf { it.isNotEmpty() }
                                        ?.let { "did you mean: ${it.joinToString(", ")}?" },
                                    path,
                                    node,
                                )
                            }
                        if (opt.isFlag) {
                            flags.add(opt.name)
                            values.getOrPut(opt.name) { mutableListOf() }.add("true")
                            sources[opt.name] = ValueSource.CLI
                            j++
                        } else {
                            val restOfToken = token.substring(j + 1)
                            val raw =
                                when {
                                    restOfToken.startsWith("=") -> restOfToken.substring(1)
                                    restOfToken.isNotEmpty() -> restOfToken
                                    else -> {
                                        val next =
                                            tokens.getOrNull(i + 1)
                                                ?: return failure(
                                                    "missing-value",
                                                    "option -${opt.short} requires a value <${opt.displayMetavar()}>",
                                                    null,
                                                    path,
                                                    node,
                                                )
                                        consumedNext = true
                                        next
                                    }
                                }
                            record(opt, raw)?.let { return it }
                            j = token.length
                        }
                    }
                    if (consumedNext) i++
                }
                else -> positionals.add(token)
            }
            i++
        }

        // Fallbacks: env, then config, then declared default.
        for (opt in allOptions) {
            if (values[opt.name]?.isNotEmpty() == true) continue
            val envRaw = opt.envVar?.let { options.env[it] }
            val configRaw = opt.configKey?.let { options.config[it] }
            val (raw, source) =
                when {
                    envRaw != null -> envRaw to ValueSource.ENV
                    configRaw != null -> configRaw to ValueSource.CONFIG
                    opt.default != null -> opt.default to ValueSource.DEFAULT
                    else -> null to null
                }
            if (raw != null && source != null) {
                if (opt.isFlag) {
                    val b = ValueType.parseBool(raw)
                    if (b == null) {
                        return failure(
                            "invalid-value",
                            "invalid boolean for ${opt.longForm} from ${source.name.lowercase()}: '$raw'",
                            null,
                            path,
                            node,
                        )
                    }
                    if (b) flags.add(opt.name)
                    values.getOrPut(opt.name) { mutableListOf() }.add(b.toString())
                } else {
                    opt.type.validate(raw, opt.choices)?.let {
                        return failure(
                            "invalid-value",
                            "invalid value for ${opt.longForm} from ${source.name.lowercase()}: $it",
                            null,
                            path,
                            node,
                        )
                    }
                    values.getOrPut(opt.name) { mutableListOf() }.add(raw)
                }
                sources[opt.name] = source
            }
        }

        // Required / conflicts / requires, checked on CLI-provided presence
        // for conflicts (a default must not conflict with an explicit flag).
        for (opt in allOptions) {
            if (opt.required && values[opt.name].isNullOrEmpty()) {
                return failure(
                    "missing-option",
                    "missing required option ${opt.longForm} <${opt.displayMetavar()}>",
                    opt.help.ifEmpty { null },
                    path,
                    node,
                )
            }
        }
        val cliPresent = sources.filterValues { it == ValueSource.CLI }.keys
        for (opt in allOptions) {
            if (opt.name !in cliPresent) continue
            for (other in opt.conflicts) {
                if (other in cliPresent) {
                    return failure(
                        "conflicting-options",
                        "${opt.longForm} cannot be used with --$other",
                        null,
                        path,
                        node,
                    )
                }
            }
            for (other in opt.requires) {
                if (values[other].isNullOrEmpty() && other !in flags) {
                    return failure(
                        "missing-option",
                        "${opt.longForm} requires --$other",
                        null,
                        path,
                        node,
                    )
                }
            }
        }
        if ("verbose" in flags && "quiet" in flags) {
            return failure(
                "conflicting-options",
                "--verbose cannot be used with --quiet",
                null,
                path,
                node,
            )
        }

        // Positional assignment.
        val assigned = LinkedHashMap<String, List<String>>()
        var p = 0
        for (arg in node.args) {
            when {
                arg.variadic -> {
                    val rest = positionals.drop(p)
                    if (arg.required && rest.isEmpty()) {
                        return failure(
                            "missing-argument",
                            "missing argument <${arg.name}>",
                            arg.help.ifEmpty { null },
                            path,
                            node,
                        )
                    }
                    for (v in rest) {
                        arg.type.validate(v, arg.choices)?.let {
                            return failure(
                                "invalid-value",
                                "invalid value for <${arg.name}>: $it",
                                null,
                                path,
                                node,
                            )
                        }
                    }
                    assigned[arg.name] = rest
                    p = positionals.size
                }
                p < positionals.size -> {
                    val v = positionals[p]
                    arg.type.validate(v, arg.choices)?.let {
                        return failure(
                            "invalid-value",
                            "invalid value for <${arg.name}>: $it",
                            arg.choices
                                .takeIf { c -> c.isNotEmpty() }
                                ?.let { c -> "choices: ${c.joinToString(", ")}" },
                            path,
                            node,
                        )
                    }
                    assigned[arg.name] = listOf(v)
                    p++
                }
                arg.default != null -> assigned[arg.name] = listOf(arg.default!!)
                arg.required -> return failure(
                    "missing-argument",
                    "missing argument <${arg.name}>",
                    arg.help.ifEmpty { null },
                    path,
                    node,
                )
                else -> assigned[arg.name] = emptyList()
            }
        }
        if (p < positionals.size) {
            return failure(
                "unexpected-argument",
                "unexpected argument '${positionals[p]}'",
                "run '${path.joinToString(" ")} --help' for usage",
                path,
                node,
            )
        }

        node.deprecated?.let { warnings.add("'${path.joinToString(" ")}' is deprecated: $it") }
        return ParseResult.Success(
            ParsedCommand(
                path,
                node,
                values.mapValues { it.value.toList() },
                flags,
                assigned,
                sources,
                warnings,
            ),
        )
    }
}
