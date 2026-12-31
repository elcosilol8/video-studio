package com.rotalex.videostudio.core.engine.cli2

/**
 * Library adapters (libraries-first rule). The CLI core is dependency-free
 * so it compiles standalone in core/engine; production wiring binds these
 * interfaces to Clikt (parsing), Mordant (terminal rendering) and Kotter
 * (dynamic TUI sessions). Each adapter ships with a tested fake here, and
 * the mapping from our spec/output model to each library's concepts is
 * explicit data — no unverified integration is faked. See
 * docs/numero-93.md for the research behind the choices.
 */
data class LibraryDescriptor(
    val name: String,
    val coordinates: String,
    val versionObserved: String,
    val license: String,
    val targets: List<String>,
    val role: String,
    val strengths: List<String>,
    val weaknesses: List<String>,
    val recommended: Boolean,
)

object LibraryResearch {
    val clikt =
        LibraryDescriptor(
            name = "Clikt",
            coordinates = "com.github.ajalt.clikt:clikt",
            versionObserved = "5.0.3 (Feb 2025); 5.2.1 listed Nov 2026",
            license = "Apache-2.0",
            targets = listOf("JVM", "Native (linux/macos/windows)", "JS", "Wasm"),
            role = "argv parsing, subcommands, help, shell completion",
            strengths =
                listOf(
                    "Multiplatform, actively maintained by the Mordant author",
                    "POSIX-compliant parsing, type-safe delegates, nested subcommands",
                    "Built-in help formatting and completion generation",
                    "Used by Kotest, Amper and other Kotlin tools",
                ),
            weaknesses =
                listOf(
                    "Delegate-based API couples command definitions to classes",
                    "Help/completion output shape is library-defined, not ours",
                ),
            recommended = true,
        )
    val mordant =
        LibraryDescriptor(
            name = "Mordant",
            coordinates = "com.github.ajalt.mordant:mordant",
            versionObserved = "3.0.2 (Feb 2025); 3.1.1 listed Nov 2026",
            license = "Apache-2.0",
            targets = listOf("JVM", "Native", "JS", "iOS", "Wasm"),
            role = "styled terminal output: color, tables, panels, progress, markdown",
            strengths =
                listOf(
                    "Automatic terminal capability detection",
                    "Widgets: tables, lists, panels, progress animations",
                    "Same author/ecosystem as Clikt; they compose",
                ),
            weaknesses =
                listOf(
                    "Rendering/layout library, not a full-screen TUI event loop",
                    "JVM side splits into several interop artifacts (JNA/FFM/Graal)",
                ),
            recommended = true,
        )
    val kotter =
        LibraryDescriptor(
            name = "Kotter",
            coordinates = "com.varabyte.kotter:kotter",
            versionObserved = "1.3.0 (May 2026); 1.4.0 listed Jul 2026",
            license = "Apache-2.0",
            targets = listOf("JVM", "Native"),
            role = "declarative dynamic console sessions (live repaint, input)",
            strengths =
                listOf(
                    "Kotlin-idiomatic session DSL, repaint-in-place rendering",
                    "Input handling and test support artifacts",
                    "Good fit for watch screens and dashboards",
                ),
            weaknesses =
                listOf(
                    "Smaller ecosystem than Clikt/Mordant",
                    "No JS/Wasm targets; session model differs from our cell buffer",
                ),
            recommended = true,
        )
    val kotlinxCli =
        LibraryDescriptor(
            name = "kotlinx-cli",
            coordinates = "org.jetbrains.kotlinx:kotlinx-cli",
            versionObserved = "0.3.6 (2023)",
            license = "Apache-2.0",
            targets = listOf("JVM", "Native", "JS"),
            role = "argv parsing",
            strengths = listOf("Official JetBrains library, simple delegate API"),
            weaknesses =
                listOf(
                    "README declares it obsolete and effectively unmaintained",
                    "Experimental API, fewer features than Clikt",
                ),
            recommended = false,
        )
    val picocli =
        LibraryDescriptor(
            name = "picocli",
            coordinates = "info.picocli:picocli",
            versionObserved = "4.7.x",
            license = "Apache-2.0",
            targets = listOf("JVM"),
            role = "argv parsing (Java)",
            strengths = listOf("Mature, annotation-driven, GraalVM-friendly"),
            weaknesses =
                listOf(
                    "Java-first API, JVM only — blocks a native CLI binary",
                    "Reflection/annotations fight our data-driven spec",
                ),
            recommended = false,
        )

    val all: List<LibraryDescriptor> =
        listOf(clikt, mordant, kotter, kotlinxCli, picocli)

    fun recommendation(): String =
        "Clikt for parsing + Mordant for rendering + Kotter for live " +
            "sessions, each behind the interfaces in this file. The spec " +
            "tree stays the source of truth so the libraries remain " +
            "replaceable and the core keeps compiling without them."
}

/** What the terminal can do, probed from injected env (never the process). */
data class TerminalCapabilities(
    val isTty: Boolean,
    val width: Int,
    val height: Int,
    val colorDepth: Int, // 0 none, 8, 256, 24-bit as 16777216
    val unicode: Boolean,
    val isCi: Boolean,
    val term: String,
) {
    val supportsColor: Boolean get() = colorDepth > 0

    fun shouldColor(mode: ColorMode): Boolean =
        when (mode) {
            ColorMode.ALWAYS -> true
            ColorMode.NEVER -> false
            ColorMode.AUTO -> isTty && supportsColor && !isCi
        }

    fun toJson(): JsonValue =
        jsonObj {
            "isTty" to isTty
            "width" to width
            "height" to height
            "colorDepth" to colorDepth
            "unicode" to unicode
            "isCi" to isCi
            "term" to term
        }
}

object CapabilityProbe {
    fun probe(
        env: Map<String, String>,
        isTty: Boolean,
        fallbackWidth: Int = 80,
        fallbackHeight: Int = 24,
    ): TerminalCapabilities {
        val term = env["TERM"] ?: ""
        val isCi =
            listOf(
                "CI",
                "GITHUB_ACTIONS",
                "GITLAB_CI",
                "JENKINS_URL",
                "BUILDKITE",
                "CIRCLECI",
            ).any { env.containsKey(it) }
        val noColor = env.containsKey("NO_COLOR")
        val forceColor =
            env["FORCE_COLOR"]?.let { it != "0" } == true ||
                env.containsKey("CLICOLOR_FORCE")
        val colorDepth =
            when {
                noColor && !forceColor -> 0
                term == "dumb" && !forceColor -> 0
                env["COLORTERM"] in setOf("truecolor", "24bit") -> 16777216
                term.contains("256color") -> 256
                term.contains("color") ||
                    term.startsWith("xterm") ||
                    term.startsWith("screen") ||
                    term.startsWith("tmux") -> 8
                forceColor -> 256
                else -> 0
            }
        val lang = env["LANG"] ?: env["LC_ALL"] ?: env["LC_CTYPE"] ?: ""
        val unicode =
            lang.contains("UTF-8", true) ||
                lang.contains("utf8", true) ||
                env["TERM_PROGRAM"] != null
        val width =
            env["COLUMNS"]?.toIntOrNull()?.takeIf { it in 20..500 }
                ?: fallbackWidth
        val height =
            env["LINES"]?.toIntOrNull()?.takeIf { it in 5..200 }
                ?: fallbackHeight
        return TerminalCapabilities(
            isTty,
            width,
            height,
            colorDepth,
            unicode,
            isCi,
            term,
        )
    }
}

/** Parsing boundary: production binds Clikt, tests bind the fake. */
interface ArgParserAdapter {
    val library: LibraryDescriptor

    fun parse(
        root: CommandSpec,
        argv: List<String>,
        options: ParserOptions,
    ): ParseResult
}

/** Our own parser behind the same interface (the standalone default). */
class BuiltinParserAdapter : ArgParserAdapter {
    override val library: LibraryDescriptor = LibraryResearch.clikt

    override fun parse(
        root: CommandSpec,
        argv: List<String>,
        options: ParserOptions,
    ): ParseResult = CliParser.parse(root, argv, options)
}

/**
 * Descriptor tree a Clikt binding would build from our spec: one node per
 * command with its options/args. Keeping this mapping explicit (and
 * tested) is what makes the future binding mechanical instead of a rewrite.
 */
data class AdapterCommandNode(
    val name: String,
    val help: String,
    val aliases: List<String>,
    val options: List<AdapterOption>,
    val args: List<String>,
    val children: List<AdapterCommandNode>,
)

data class AdapterOption(
    val names: List<String>,
    val type: String,
    val required: Boolean,
    val default: String?,
    val multiple: Boolean,
    val help: String,
)

object CliktMapping {
    fun mapCommand(spec: CommandSpec): AdapterCommandNode =
        AdapterCommandNode(
            name = spec.name,
            help = spec.help,
            aliases = spec.aliases,
            options =
                spec.options.filter { !it.hidden }.map { opt ->
                    AdapterOption(
                        names =
                            listOf(opt.longForm) +
                                listOfNotNull(opt.short?.let { "-$it" }),
                        type = cliktType(opt),
                        required = opt.required,
                        default = opt.default,
                        multiple = opt.multiple,
                        help = opt.help,
                    )
                },
            args = spec.args.map { it.name },
            children = spec.visibleChildren().map { mapCommand(it) },
        )

    private fun cliktType(opt: OptionSpec): String =
        when {
            opt.isFlag -> "flag"
            opt.type == ValueType.INT || opt.type == ValueType.LONG -> "int"
            opt.type == ValueType.DOUBLE ||
                opt.type == ValueType.PERCENT ||
                opt.type == ValueType.FPS -> "double"
            opt.type == ValueType.BOOL -> "boolean"
            opt.type == ValueType.ENUM -> "choice(${opt.choices.joinToString("|")})"
            opt.type == ValueType.PATH -> "path"
            else -> "string"
        }

    fun countNodes(node: AdapterCommandNode): Int = 1 + node.children.sumOf { countNodes(it) }
}

/** Rendering boundary: production binds Mordant, tests bind the fake. */
interface TerminalAdapter {
    val library: LibraryDescriptor

    fun renderTable(
        table: Table,
        style: TableStyle,
        color: Boolean,
        width: Int,
    ): String

    fun renderProgress(
        fraction: Double,
        label: String,
        width: Int,
    ): String

    fun renderPanel(
        title: String,
        body: String,
        width: Int,
    ): String

    fun style(
        text: String,
        role: String,
        color: Boolean,
    ): String
}

class BuiltinTerminalAdapter : TerminalAdapter {
    override val library: LibraryDescriptor = LibraryResearch.mordant

    override fun renderTable(
        table: Table,
        style: TableStyle,
        color: Boolean,
        width: Int,
    ): String = table.render(style, color, width)

    override fun renderProgress(
        fraction: Double,
        label: String,
        width: Int,
    ): String = "$label ${Progress.bar(fraction, maxOf(10, width - label.length - 8))}"

    override fun renderPanel(
        title: String,
        body: String,
        width: Int,
    ): String {
        val buffer = CellBuffer(width, body.lines().size + 2)
        buffer.box(0, 0, width, buffer.height, title)
        body.lines().forEachIndexed { idx, line ->
            buffer.text(
                2,
                idx + 1,
                TextUtil.truncate(line, width - 4),
                CellStyle.PLAIN,
                width - 2,
            )
        }
        return buffer.toPlainText()
    }

    override fun style(
        text: String,
        role: String,
        color: Boolean,
    ): String {
        if (!color) return text
        return when (role) {
            "success" -> Ansi.success(text)
            "warning" -> Ansi.warning(text)
            "error" -> Ansi.error(text)
            "info" -> Ansi.info(text)
            "accent" -> Ansi.accent(text)
            "muted" -> Ansi.muted(text)
            "bold" -> Ansi.bold(text)
            else -> text
        }
    }
}

/** Recording fake for tests: captures every render call verbatim. */
class FakeTerminalAdapter(
    private val delegate: TerminalAdapter = BuiltinTerminalAdapter(),
) : TerminalAdapter {
    override val library: LibraryDescriptor = delegate.library
    val calls = mutableListOf<String>()

    override fun renderTable(
        table: Table,
        style: TableStyle,
        color: Boolean,
        width: Int,
    ): String {
        calls.add("table(${table.rows.size} rows, $style)")
        return delegate.renderTable(table, style, color, width)
    }

    override fun renderProgress(
        fraction: Double,
        label: String,
        width: Int,
    ): String {
        calls.add("progress($label, $fraction)")
        return delegate.renderProgress(fraction, label, width)
    }

    override fun renderPanel(
        title: String,
        body: String,
        width: Int,
    ): String {
        calls.add("panel($title)")
        return delegate.renderPanel(title, body, width)
    }

    override fun style(
        text: String,
        role: String,
        color: Boolean,
    ): String {
        calls.add("style($role)")
        return delegate.style(text, role, color)
    }
}

/** Live-session boundary: production binds Kotter, tests replay frames. */
interface TuiSessionAdapter {
    val library: LibraryDescriptor

    /** Paint one frame; returns the bytes that would go to the terminal. */
    fun paint(buffer: CellBuffer): String

    fun enter(): String

    fun exit(): String
}

class BuiltinTuiAdapter : TuiSessionAdapter {
    override val library: LibraryDescriptor = LibraryResearch.kotter
    private var previous: CellBuffer? = null

    override fun paint(buffer: CellBuffer): String {
        val frame = buffer.diffAnsi(previous)
        previous = buffer
        return frame
    }

    override fun enter(): String = Ansi.altScreenEnter() + Ansi.hideCursor()

    override fun exit(): String = Ansi.showCursor() + Ansi.altScreenExit()

    fun reset() {
        previous = null
    }
}

/** Plan describing how a Kotter session would host our TUI state. */
object KotterMapping {
    data class SessionPlan(
        val screens: List<String>,
        val liveRegions: List<String>,
        val inputModes: List<String>,
        val notes: List<String>,
    )

    fun plan(state: TuiState): SessionPlan =
        SessionPlan(
            screens = TuiScreen.entries.map { it.label },
            liveRegions =
                listOf(
                    "header",
                    "sidebar",
                    "main table",
                    "detail",
                    "status bar",
                    "toasts",
                ),
            inputModes = TuiMode.entries.map { it.name.lowercase() },
            notes =
                listOf(
                    "Kotter session block re-renders on state change; our cell " +
                        "buffer diff keeps the same contract without the dependency",
                    "Key events decode through KeyEvent.decode in both bindings",
                    "Snapshot mode (vs tui --snapshot) bypasses the session entirely",
                ),
        )
}
