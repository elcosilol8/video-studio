package com.rotalex.videostudio.core.engine.cli2

/**
 * Declarative command specification: the single source of truth that the
 * parser, help renderer, shell completions, man/markdown generators, the
 * TUI command palette and the Clikt adapter plan all derive from.
 * Keeping the spec as data (not annotations/reflection) is what lets the
 * same tree drive a JVM CLI today and a native/JS front-end later.
 */
enum class ValueType {
    STRING,
    INT,
    LONG,
    DOUBLE,
    BOOL,
    ENUM,
    PATH,
    DURATION,
    BYTES,
    RESOLUTION,
    DATE,
    TIME,
    COLOR,
    SLUG,
    PERCENT,
    FPS,
    CRON,
    TAG,
    ;

    /** Validate + normalize one raw value; returns error text or null. */
    fun validate(
        raw: String,
        choices: List<String> = emptyList(),
    ): String? =
        when (this) {
            STRING, PATH -> if (raw.isEmpty()) "value must not be empty" else null
            INT -> if (raw.toIntOrNull() == null) "'$raw' is not an integer" else null
            LONG -> if (raw.toLongOrNull() == null) "'$raw' is not an integer" else null
            DOUBLE -> if (raw.toDoubleOrNull() == null) "'$raw' is not a number" else null
            BOOL -> if (parseBool(raw) == null) "'$raw' is not a boolean (true/false)" else null
            ENUM ->
                if (choices.isNotEmpty() && raw !in choices) {
                    "'$raw' is not one of: ${choices.joinToString(", ")}"
                } else {
                    null
                }
            DURATION ->
                if (Validate.parseDurationMs(raw) == null) {
                    "'$raw' is not a duration (try 45s, 1m30s, 01:30)"
                } else {
                    null
                }
            BYTES ->
                if (Validate.parseBytes(raw) == null) {
                    "'$raw' is not a size (try 512MB, 1.5GiB)"
                } else {
                    null
                }
            RESOLUTION ->
                if (Resolution.named(raw) == null) {
                    "'$raw' is not a resolution (try 1080x1920, reel, square)"
                } else {
                    null
                }
            DATE -> if (!Validate.isValidDate(raw)) "'$raw' is not a date (yyyy-mm-dd)" else null
            TIME -> if (Validate.parseTimeOfDay(raw) == null) "'$raw' is not a time (HH:MM)" else null
            COLOR -> if (!Validate.isHexColor(raw)) "'$raw' is not a hex color (#RRGGBB)" else null
            SLUG -> if (!Validate.isSlug(raw)) "'$raw' is not a slug (lowercase-words)" else null
            PERCENT -> if (Validate.parsePercent(raw) == null) "'$raw' is not a percent 0-100" else null
            FPS -> if (Validate.parseFps(raw) == null) "'$raw' is not an fps value 1-240" else null
            CRON -> if (!Validate.isValidCron(raw)) "'$raw' is not a 5-field cron expression" else null
            TAG -> if (!Validate.isTag(Validate.normalizeTag(raw))) "'$raw' is not a tag" else null
        }

    fun metavar(): String =
        when (this) {
            STRING -> "TEXT"
            INT, LONG -> "N"
            DOUBLE -> "NUM"
            BOOL -> "BOOL"
            ENUM -> "VALUE"
            PATH -> "PATH"
            DURATION -> "DUR"
            BYTES -> "SIZE"
            RESOLUTION -> "WxH"
            DATE -> "DATE"
            TIME -> "HH:MM"
            COLOR -> "#HEX"
            SLUG -> "SLUG"
            PERCENT -> "PCT"
            FPS -> "FPS"
            CRON -> "CRON"
            TAG -> "TAG"
        }

    companion object {
        fun parseBool(raw: String): Boolean? =
            when (raw.lowercase()) {
                "true", "yes", "y", "1", "on" -> true
                "false", "no", "n", "0", "off" -> false
                else -> null
            }
    }
}

data class OptionSpec(
    val name: String, // long name without --
    val short: Char? = null,
    val type: ValueType = ValueType.STRING,
    val help: String = "",
    val required: Boolean = false,
    val default: String? = null,
    val choices: List<String> = emptyList(),
    val multiple: Boolean = false, // repeatable / comma lists
    val isFlag: Boolean = false, // boolean switch, takes no value
    val negatable: Boolean = false, // --no-<name> accepted
    val envVar: String? = null,
    val configKey: String? = null,
    val metavar: String? = null,
    val min: Double? = null,
    val max: Double? = null,
    val conflicts: List<String> = emptyList(),
    val requires: List<String> = emptyList(),
    val deprecated: String? = null, // migration note when set
    val hidden: Boolean = false,
    val group: String? = null,
) {
    val longForm: String get() = "--$name"

    fun displayMetavar(): String = metavar ?: type.metavar()

    fun usageFragment(): String =
        when {
            isFlag -> longForm
            multiple -> "$longForm <${displayMetavar()}>..."
            else -> "$longForm <${displayMetavar()}>"
        }

    /** Range check after type validation, for numeric option types. */
    fun rangeError(raw: String): String? {
        val v = raw.toDoubleOrNull() ?: return null
        if (min != null && v < min) return "$longForm must be >= ${trimNum(min)} (got $raw)"
        if (max != null && v > max) return "$longForm must be <= ${trimNum(max)} (got $raw)"
        return null
    }

    private fun trimNum(d: Double): String = if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()
}

data class ArgSpec(
    val name: String,
    val type: ValueType = ValueType.STRING,
    val help: String = "",
    val required: Boolean = true,
    val variadic: Boolean = false,
    val choices: List<String> = emptyList(),
    val default: String? = null,
) {
    fun usageFragment(): String {
        val core = if (variadic) "<$name>..." else "<$name>"
        return if (required) core else "[$core]"
    }
}

data class CommandSpec(
    val name: String,
    val help: String = "",
    val longHelp: String = "",
    val aliases: List<String> = emptyList(),
    val options: List<OptionSpec> = emptyList(),
    val args: List<ArgSpec> = emptyList(),
    val subcommands: List<CommandSpec> = emptyList(),
    val examples: List<String> = emptyList(),
    val group: String? = null,
    val hidden: Boolean = false,
    val deprecated: String? = null,
    val mutating: Boolean = false, // changes factory state (dry-run relevant)
    val destructive: Boolean = false, // needs confirmation / --yes
    val requiresAuth: Boolean = false,
    val since: String? = null,
) {
    val isGroup: Boolean get() = subcommands.isNotEmpty()

    fun child(nameOrAlias: String): CommandSpec? = subcommands.firstOrNull { it.name == nameOrAlias || nameOrAlias in it.aliases }

    fun visibleChildren(): List<CommandSpec> = subcommands.filter { !it.hidden }

    fun option(name: String): OptionSpec? = options.firstOrNull { it.name == name }

    fun optionByShort(c: Char): OptionSpec? = options.firstOrNull { it.short == c }

    /** All leaf command paths under this node, e.g. ["project","create"]. */
    fun leafPaths(prefix: List<String> = emptyList()): List<List<String>> {
        val here = prefix + name
        if (subcommands.isEmpty()) return listOf(here)
        return subcommands.flatMap { it.leafPaths(here) }
    }

    fun walk(prefix: List<String> = emptyList()): List<Pair<List<String>, CommandSpec>> {
        val here = prefix + name
        return listOf(here to this) + subcommands.flatMap { it.walk(here) }
    }

    fun find(path: List<String>): CommandSpec? {
        var node = this
        // Accept paths with or without the root name.
        val rest = if (path.firstOrNull() == name) path.drop(1) else path
        for (segment in rest) node = node.child(segment) ?: return null
        return node
    }
}

/** Structural problems in a spec tree; empty means the tree is sound. */
fun validateSpecTree(root: CommandSpec): List<String> {
    val problems = mutableListOf<String>()

    fun visit(
        node: CommandSpec,
        path: String,
    ) {
        if (!Regex("""[a-z][a-z0-9-]*""").matches(node.name)) {
            problems.add("$path: command name '${node.name}' must be kebab-case")
        }
        val childNames = mutableSetOf<String>()
        for (child in node.subcommands) {
            for (n in listOf(child.name) + child.aliases) {
                if (!childNames.add(n)) problems.add("$path: duplicate subcommand/alias '$n'")
            }
        }
        val optNames = mutableSetOf<String>()
        val shorts = mutableSetOf<Char>()
        for (opt in node.options) {
            if (!Regex("""[a-z][a-z0-9-]*""").matches(opt.name)) {
                problems.add("$path: option '--${opt.name}' must be kebab-case")
            }
            if (!optNames.add(opt.name)) problems.add("$path: duplicate option '--${opt.name}'")
            opt.short?.let { if (!shorts.add(it)) problems.add("$path: duplicate short '-$it'") }
            if (opt.isFlag && opt.type != ValueType.BOOL) {
                problems.add("$path: flag '--${opt.name}' should use BOOL type")
            }
            if (opt.required && opt.default != null) {
                problems.add("$path: '--${opt.name}' is both required and defaulted")
            }
            if (opt.type == ValueType.ENUM && opt.choices.isEmpty()) {
                problems.add("$path: enum '--${opt.name}' declares no choices")
            }
            opt.default?.let { d ->
                opt.type.validate(d, opt.choices)?.let {
                    problems.add("$path: default of '--${opt.name}' is invalid: $it")
                }
            }
            for (other in opt.conflicts + opt.requires) {
                if (node.options.none { it.name == other } && other !in GLOBAL_OPTION_NAMES) {
                    problems.add("$path: '--${opt.name}' references unknown option '--$other'")
                }
            }
            if (opt.min != null && opt.max != null && opt.min > opt.max) {
                problems.add("$path: '--${opt.name}' has min > max")
            }
        }
        var seenOptional = false
        var seenVariadic = false
        val argNames = mutableSetOf<String>()
        for (arg in node.args) {
            if (!argNames.add(arg.name)) problems.add("$path: duplicate argument '${arg.name}'")
            if (seenVariadic) problems.add("$path: argument '${arg.name}' follows a variadic argument")
            if (arg.required && seenOptional) {
                problems.add("$path: required argument '${arg.name}' follows an optional one")
            }
            if (!arg.required) seenOptional = true
            if (arg.variadic) seenVariadic = true
            if (arg.type == ValueType.ENUM && arg.choices.isEmpty()) {
                problems.add("$path: enum argument '${arg.name}' declares no choices")
            }
        }
        if (node.isGroup && node.args.isNotEmpty()) {
            problems.add("$path: group commands cannot declare positional arguments")
        }
        for (child in node.subcommands) visit(child, "$path ${child.name}")
    }
    visit(root, root.name)
    return problems
}

/** Options every command inherits; defined once, merged by the parser. */
val GLOBAL_OPTIONS: List<OptionSpec> =
    listOf(
        OptionSpec(
            "format",
            'f',
            ValueType.ENUM,
            "Output format",
            default = "human",
            choices = listOf("human", "json", "ndjson", "csv", "tsv", "yaml"),
            envVar = "VS_FORMAT",
            configKey = "output.format",
            group = "Global",
        ),
        OptionSpec(
            "color",
            null,
            ValueType.ENUM,
            "Color output: auto, always or never",
            default = "auto",
            choices = listOf("auto", "always", "never"),
            envVar = "VS_COLOR",
            configKey = "output.color",
            group = "Global",
        ),
        OptionSpec(
            "config",
            null,
            ValueType.PATH,
            "Path to the config file",
            envVar = "VS_CONFIG",
            group = "Global",
        ),
        OptionSpec(
            "profile",
            null,
            ValueType.SLUG,
            "Config profile to use",
            envVar = "VS_PROFILE",
            configKey = "profile",
            group = "Global",
        ),
        OptionSpec(
            "account",
            'a',
            ValueType.STRING,
            "Account id or slug to act on",
            envVar = "VS_ACCOUNT",
            configKey = "account",
            group = "Global",
        ),
        OptionSpec(
            "yes",
            'y',
            ValueType.BOOL,
            "Answer yes to confirmations",
            isFlag = true,
            group = "Global",
        ),
        OptionSpec(
            "dry-run",
            'n',
            ValueType.BOOL,
            "Print the plan without changing anything",
            isFlag = true,
            group = "Global",
        ),
        OptionSpec(
            "verbose",
            'v',
            ValueType.BOOL,
            "Verbose diagnostics on stderr",
            isFlag = true,
            group = "Global",
        ),
        OptionSpec(
            "quiet",
            'q',
            ValueType.BOOL,
            "Only print errors and machine output",
            isFlag = true,
            group = "Global",
        ),
        OptionSpec(
            "no-input",
            null,
            ValueType.BOOL,
            "Never prompt; fail instead",
            isFlag = true,
            envVar = "VS_NO_INPUT",
            group = "Global",
        ),
        OptionSpec(
            "help",
            'h',
            ValueType.BOOL,
            "Show help and exit",
            isFlag = true,
            group = "Global",
        ),
    )
val GLOBAL_OPTION_NAMES: Set<String> = GLOBAL_OPTIONS.map { it.name }.toSet()

/** Result of parsing: resolved command, typed accessors, provenance. */
class ParsedCommand(
    val path: List<String>, // e.g. [vs, project, create]
    val spec: CommandSpec,
    val values: Map<String, List<String>>, // option name -> raw values
    val flags: Set<String>,
    val positionals: Map<String, List<String>>,
    val sources: Map<String, ValueSource>,
    val warnings: List<String> = emptyList(),
) {
    val commandName: String get() = path.joinToString(" ")

    fun has(name: String): Boolean = name in flags || values[name]?.isNotEmpty() == true

    fun flag(name: String): Boolean =
        name in flags ||
            values[name]?.lastOrNull()?.let { ValueType.parseBool(it) } == true

    fun string(name: String): String? = values[name]?.lastOrNull()

    fun stringOr(
        name: String,
        fallback: String,
    ): String = string(name) ?: fallback

    fun strings(name: String): List<String> =
        values[name]?.flatMap { it.split(',') }?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: emptyList()

    fun int(name: String): Int? = string(name)?.toIntOrNull()

    fun intOr(
        name: String,
        fallback: Int,
    ): Int = int(name) ?: fallback

    fun long(name: String): Long? = string(name)?.toLongOrNull()

    fun double(name: String): Double? = string(name)?.toDoubleOrNull()

    fun durationMs(name: String): Long? = string(name)?.let { Validate.parseDurationMs(it) }

    fun bytes(name: String): Long? = string(name)?.let { Validate.parseBytes(it) }

    fun resolution(name: String): Resolution? = string(name)?.let { Resolution.named(it) }

    fun color(name: String): String? = string(name)?.let { Validate.normalizeHexColor(it) }

    fun percent(name: String): Double? = string(name)?.let { Validate.parsePercent(it) }

    fun arg(name: String): String? = positionals[name]?.firstOrNull()

    fun args(name: String): List<String> = positionals[name] ?: emptyList()

    fun format(): OutputFormat = OutputFormat.parse(stringOr("format", "human")) ?: OutputFormat.HUMAN

    fun sourceOf(name: String): ValueSource? = sources[name]

    fun toJson(): JsonValue =
        jsonObj {
            "command" to commandName
            "options" to
                JsonValue.Obj(
                    LinkedHashMap(
                        values.mapValues { (_, v) ->
                            if (v.size == 1) JsonValue.Str(v[0]) else jsonArr(v)
                        },
                    ),
                )
            "flags" to jsonArr(flags.sorted())
            "args" to
                JsonValue.Obj(
                    LinkedHashMap(
                        positionals.mapValues { (_, v) ->
                            if (v.size == 1) JsonValue.Str(v[0]) else jsonArr(v)
                        },
                    ),
                )
        }
}

/** Tiny DSL so the catalog reads like a table, not constructor noise. */
class CommandBuilder(
    private val name: String,
) {
    var help: String = ""
    var longHelp: String = ""
    var aliases: List<String> = emptyList()
    var group: String? = null
    var hidden: Boolean = false
    var deprecated: String? = null
    var mutating: Boolean = false
    var destructive: Boolean = false
    var requiresAuth: Boolean = false
    var since: String? = null
    private val options = mutableListOf<OptionSpec>()
    private val args = mutableListOf<ArgSpec>()
    private val children = mutableListOf<CommandSpec>()
    private val examples = mutableListOf<String>()

    fun opt(
        name: String,
        type: ValueType = ValueType.STRING,
        help: String = "",
        short: Char? = null,
        required: Boolean = false,
        default: String? = null,
        choices: List<String> = emptyList(),
        multiple: Boolean = false,
        envVar: String? = null,
        configKey: String? = null,
        min: Double? = null,
        max: Double? = null,
        conflicts: List<String> = emptyList(),
        requires: List<String> = emptyList(),
        deprecated: String? = null,
        hidden: Boolean = false,
    ) {
        options.add(
            OptionSpec(
                name,
                short,
                type,
                help,
                required,
                default,
                choices,
                multiple,
                isFlag = false,
                negatable = false,
                envVar = envVar,
                configKey = configKey,
                min = min,
                max = max,
                conflicts = conflicts,
                requires = requires,
                deprecated = deprecated,
                hidden = hidden,
            ),
        )
    }

    fun flag(
        name: String,
        help: String = "",
        short: Char? = null,
        negatable: Boolean = false,
        default: Boolean? = null,
        envVar: String? = null,
        configKey: String? = null,
    ) {
        options.add(
            OptionSpec(
                name,
                short,
                ValueType.BOOL,
                help,
                default = default?.toString(),
                isFlag = true,
                negatable = negatable,
                envVar = envVar,
                configKey = configKey,
            ),
        )
    }

    fun arg(
        name: String,
        type: ValueType = ValueType.STRING,
        help: String = "",
        required: Boolean = true,
        variadic: Boolean = false,
        choices: List<String> = emptyList(),
        default: String? = null,
    ) {
        args.add(ArgSpec(name, type, help, required, variadic, choices, default))
    }

    fun example(text: String) {
        examples.add(text)
    }

    fun sub(
        name: String,
        block: CommandBuilder.() -> Unit,
    ) {
        children.add(CommandBuilder(name).apply(block).build())
    }

    fun add(child: CommandSpec) {
        children.add(child)
    }

    fun build(): CommandSpec =
        CommandSpec(
            name,
            help,
            longHelp,
            aliases,
            options,
            args,
            children,
            examples,
            group,
            hidden,
            deprecated,
            mutating,
            destructive,
            requiresAuth,
            since,
        )
}

fun command(
    name: String,
    block: CommandBuilder.() -> Unit,
): CommandSpec = CommandBuilder(name).apply(block).build()
