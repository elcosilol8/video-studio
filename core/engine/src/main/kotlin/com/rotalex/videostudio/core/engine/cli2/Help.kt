package com.rotalex.videostudio.core.engine.cli2

/**
 * Help, man-page and markdown generation from the spec tree.
 * One renderer, three surfaces, so documentation cannot drift from parsing.
 */
object HelpRenderer {
    fun usageLine(
        path: List<String>,
        spec: CommandSpec,
    ): String =
        buildString {
            append("Usage: ").append(path.joinToString(" "))
            if (spec.isGroup) {
                append(" <command> [options]")
            } else {
                if (spec.options.any { !it.hidden }) append(" [options]")
                for (arg in spec.args) append(' ').append(arg.usageFragment())
            }
        }

    fun render(
        path: List<String>,
        spec: CommandSpec,
        width: Int = 80,
        color: Boolean = false,
    ): String {
        val w = width.coerceIn(40, 200)
        val sb = StringBuilder()

        fun title(text: String) {
            sb.append(if (color) Ansi.bold(text) else text).append('\n')
        }
        if (spec.help.isNotEmpty()) {
            TextUtil.wrap(spec.help, w).forEach { sb.append(it).append('\n') }
            sb.append('\n')
        }
        sb.append(usageLine(path, spec)).append('\n')
        spec.deprecated?.let { sb.append("\nDeprecated: $it\n") }
        if (spec.longHelp.isNotEmpty()) {
            sb.append('\n')
            TextUtil.wrap(spec.longHelp, w).forEach { sb.append(it).append('\n') }
        }

        if (spec.isGroup) {
            val groups = spec.visibleChildren().groupBy { it.group ?: "Commands" }
            for ((groupName, children) in groups) {
                sb.append('\n')
                title("$groupName:")
                val nameWidth = children.maxOf { displayName(it).length }
                for (child in children) {
                    val left = "  " + TextUtil.padEndVisible(displayName(child), nameWidth)
                    val helpText =
                        child.help +
                            if (child.deprecated != null) " (deprecated)" else ""
                    appendWrapped(sb, left, helpText, w)
                }
            }
        }

        if (spec.args.isNotEmpty()) {
            sb.append('\n')
            title("Arguments:")
            val nameWidth = spec.args.maxOf { it.name.length + 2 }
            for (arg in spec.args) {
                val left = "  " + TextUtil.padEndVisible("<${arg.name}>", nameWidth)
                var helpText = arg.help
                if (arg.choices.isNotEmpty()) {
                    helpText += " [${arg.choices.joinToString("|")}]"
                }
                if (!arg.required && arg.default != null) {
                    helpText += " (default: ${arg.default})"
                }
                appendWrapped(sb, left, helpText.trim(), w)
            }
        }

        val ownOptions = spec.options.filter { !it.hidden }
        if (ownOptions.isNotEmpty()) {
            val groups = ownOptions.groupBy { it.group ?: "Options" }
            for ((groupName, opts) in groups) {
                sb.append('\n')
                title("$groupName:")
                renderOptions(sb, opts, w)
            }
        }

        sb.append('\n')
        title("Global options:")
        renderOptions(
            sb,
            GLOBAL_OPTIONS.filter { g ->
                spec.options.none { it.name == g.name }
            },
            w,
        )

        if (spec.examples.isNotEmpty()) {
            sb.append('\n')
            title("Examples:")
            for (example in spec.examples) sb.append("  $example\n")
        }
        if (spec.isGroup) {
            sb.append("\nRun '${path.joinToString(" ")} <command> --help' for command details.\n")
        }
        return sb.toString().trimEnd() + "\n"
    }

    private fun displayName(spec: CommandSpec): String =
        if (spec.aliases.isEmpty()) {
            spec.name
        } else {
            spec.name + " (${spec.aliases.joinToString(", ")})"
        }

    private fun optionLeft(opt: OptionSpec): String {
        val short = opt.short?.let { "-$it, " } ?: "    "
        val value = if (opt.isFlag) "" else " <${opt.displayMetavar()}>"
        val neg = if (opt.negatable) " / --no-${opt.name}" else ""
        return "  $short${opt.longForm}$value$neg"
    }

    private fun renderOptions(
        sb: StringBuilder,
        opts: List<OptionSpec>,
        width: Int,
    ) {
        val leftWidth =
            opts
                .maxOf { TextUtil.displayWidth(optionLeft(it)) }
                .coerceAtMost(width / 2)
        for (opt in opts) {
            var helpText = opt.help
            val notes = mutableListOf<String>()
            if (opt.required) notes.add("required")
            opt.default?.let { notes.add("default: $it") }
            if (opt.choices.isNotEmpty()) notes.add(opt.choices.joinToString("|"))
            opt.envVar?.let { notes.add("env: $it") }
            opt.deprecated?.let { notes.add("deprecated: $it") }
            if (notes.isNotEmpty()) helpText += " [" + notes.joinToString("; ") + "]"
            appendWrapped(
                sb,
                TextUtil.padEndVisible(optionLeft(opt), leftWidth),
                helpText.trim(),
                width,
            )
        }
    }

    /** Two-column row; wraps the right column under a hanging indent. */
    private fun appendWrapped(
        sb: StringBuilder,
        left: String,
        right: String,
        width: Int,
    ) {
        if (right.isEmpty()) {
            sb.append(left.trimEnd()).append('\n')
            return
        }
        val gutter = 2
        val rightWidth = width - TextUtil.displayWidth(left) - gutter
        if (rightWidth < 20) {
            sb.append(left.trimEnd()).append('\n')
            TextUtil.wrap(right, width, "    ").forEach { sb.append(it).append('\n') }
            return
        }
        val lines = TextUtil.wrap(right, rightWidth)
        sb
            .append(left)
            .append(" ".repeat(gutter))
            .append(lines.first())
            .append('\n')
        val indent = " ".repeat(TextUtil.displayWidth(left) + gutter)
        for (line in lines.drop(1)) sb.append(indent).append(line).append('\n')
    }

    /** Whole-tree markdown reference, grouped by top-level command. */
    fun markdown(
        root: CommandSpec,
        version: String,
    ): String {
        val sb = StringBuilder()
        sb.append("# ${root.name} command reference\n\n")
        sb.append("Version $version. Generated from the command specification; ")
        sb.append("do not edit by hand.\n\n")
        sb.append("Global options apply to every command: ")
        sb.append(GLOBAL_OPTIONS.joinToString(", ") { "`${it.longForm}`" })
        sb.append(".\n")
        for ((path, spec) in root.walk().drop(1)) {
            if (spec.hidden) continue
            val level = "#".repeat(minOf(path.size, 4))
            sb.append("\n$level `${path.joinToString(" ")}`\n\n")
            if (spec.help.isNotEmpty()) sb.append(spec.help).append("\n\n")
            if (spec.longHelp.isNotEmpty()) sb.append(spec.longHelp).append("\n\n")
            sb.append("```\n").append(usageLine(path, spec)).append("\n```\n")
            if (spec.isGroup) {
                sb.append("\n| Command | Description |\n|---|---|\n")
                for (child in spec.visibleChildren()) {
                    sb.append("| `${child.name}` | ${child.help} |\n")
                }
            }
            if (spec.args.isNotEmpty()) {
                sb.append("\n| Argument | Type | Description |\n|---|---|---|\n")
                for (arg in spec.args) {
                    sb.append("| `<${arg.name}>` | ${arg.type.name.lowercase()} | ${arg.help} |\n")
                }
            }
            val opts = spec.options.filter { !it.hidden }
            if (opts.isNotEmpty()) {
                sb.append("\n| Option | Type | Default | Description |\n|---|---|---|---|\n")
                for (opt in opts) {
                    val type = if (opt.isFlag) "flag" else opt.type.name.lowercase()
                    sb.append("| `${opt.longForm}` | $type | ${opt.default ?: ""} | ${opt.help} |\n")
                }
            }
            if (spec.examples.isNotEmpty()) {
                sb.append("\nExamples:\n\n```sh\n")
                spec.examples.forEach { sb.append(it).append('\n') }
                sb.append("```\n")
            }
        }
        return sb.toString()
    }

    /** roff man page for one command path. */
    fun manPage(
        path: List<String>,
        spec: CommandSpec,
        version: String,
    ): String {
        fun esc(s: String) = s.replace("\\", "\\e").replace("-", "\\-")
        val sb = StringBuilder()
        val title = path.joinToString("-").uppercase()
        sb.append(".TH $title 1 \"\" \"video-studio $version\" \"User Commands\"\n")
        sb.append(".SH NAME\n${esc(path.joinToString(" "))}")
        if (spec.help.isNotEmpty()) sb.append(" \\- ${esc(spec.help)}")
        sb.append("\n.SH SYNOPSIS\n.B ${esc(usageLine(path, spec))}\n")
        if (spec.longHelp.isNotEmpty()) {
            sb.append(".SH DESCRIPTION\n${esc(spec.longHelp)}\n")
        }
        if (spec.isGroup) {
            sb.append(".SH COMMANDS\n")
            for (child in spec.visibleChildren()) {
                sb.append(".TP\n.B ${esc(child.name)}\n${esc(child.help)}\n")
            }
        }
        val opts = spec.options.filter { !it.hidden } + GLOBAL_OPTIONS
        sb.append(".SH OPTIONS\n")
        for (opt in opts) {
            sb.append(".TP\n.B ${esc(optionLeft(opt).trim())}\n${esc(opt.help)}")
            opt.default?.let { sb.append(" (default: ${esc(it)})") }
            sb.append('\n')
        }
        if (spec.examples.isNotEmpty()) {
            sb.append(".SH EXAMPLES\n")
            for (example in spec.examples) sb.append(".TP\n.B ${esc(example)}\n")
        }
        sb.append(".SH EXIT STATUS\n")
        for (exit in ExitCode.entries) {
            sb.append(".TP\n.B ${exit.code}\n${exit.label}\n")
        }
        return sb.toString()
    }

    /** Flat command index for the TUI palette and `vs help --all`. */
    fun commandIndex(root: CommandSpec): List<Pair<String, String>> =
        root
            .walk()
            .drop(1)
            .filter { !it.second.hidden && !it.second.isGroup }
            .map { (path, spec) -> path.joinToString(" ") to spec.help }
}

/** ANSI styling primitives; the only place escape codes are minted. */
object Ansi {
    const val ESC = "\u001B"
    const val RESET = "$ESC[0m"

    fun wrap(
        code: String,
        text: String,
    ): String = "$ESC[${code}m$text$RESET"

    fun bold(text: String) = wrap("1", text)

    fun dim(text: String) = wrap("2", text)

    fun italic(text: String) = wrap("3", text)

    fun underline(text: String) = wrap("4", text)

    fun fg(
        color: Int,
        text: String,
    ) = wrap("38;5;$color", text)

    fun bg(
        color: Int,
        text: String,
    ) = wrap("48;5;$color", text)

    fun trueColor(
        r: Int,
        g: Int,
        b: Int,
        text: String,
    ) = wrap("38;2;$r;$g;$b", text)

    fun hex(
        hexColor: String,
        text: String,
    ): String {
        val h = hexColor.removePrefix("#")
        if (h.length != 6) return text
        val r = h.substring(0, 2).toIntOrNull(16) ?: return text
        val g = h.substring(2, 4).toIntOrNull(16) ?: return text
        val b = h.substring(4, 6).toIntOrNull(16) ?: return text
        return trueColor(r, g, b, text)
    }

    // Semantic roles, mapped once so themes stay consistent.
    fun success(text: String) = fg(42, text)

    fun warning(text: String) = fg(214, text)

    fun error(text: String) = fg(196, text)

    fun info(text: String) = fg(39, text)

    fun accent(text: String) = fg(141, text)

    fun muted(text: String) = fg(245, text)

    fun cursorUp(n: Int) = "$ESC[${n}A"

    fun cursorTo(column: Int) = "$ESC[${column}G"

    fun clearLine() = "$ESC[2K"

    fun hideCursor() = "$ESC[?25l"

    fun showCursor() = "$ESC[?25h"

    fun altScreenEnter() = "$ESC[?1049h"

    fun altScreenExit() = "$ESC[?1049l"
}
