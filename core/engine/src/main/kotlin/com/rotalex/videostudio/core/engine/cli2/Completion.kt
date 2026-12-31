package com.rotalex.videostudio.core.engine.cli2

/**
 * Shell completion generation (bash, zsh, fish, PowerShell) plus the
 * dynamic completion engine behind `vs completion complete -- <words>`,
 * which can complete live values (project slugs, preset names) that a
 * static script cannot know.
 */
enum class Shell {
    BASH,
    ZSH,
    FISH,
    POWERSHELL,
    ;

    companion object {
        fun parse(raw: String): Shell? = entries.firstOrNull { it.name.equals(raw, true) }
    }
}

data class CompletionCandidate(
    val value: String,
    val description: String = "",
    val kind: String = "value",
)

object CompletionGenerator {
    fun generate(
        root: CommandSpec,
        shell: Shell,
    ): String =
        when (shell) {
            Shell.BASH -> bash(root)
            Shell.ZSH -> zsh(root)
            Shell.FISH -> fish(root)
            Shell.POWERSHELL -> powershell(root)
        }

    /** Every command path (without root) with its options, for generators. */
    private fun entries(root: CommandSpec): List<Pair<List<String>, CommandSpec>> = root.walk().filter { !it.second.hidden }

    private fun allOptionNames(spec: CommandSpec): List<String> =
        (spec.options + GLOBAL_OPTIONS)
            .filter { !it.hidden }
            .flatMap { opt ->
                listOf(opt.longForm) +
                    if (opt.negatable) listOf("--no-${opt.name}") else emptyList()
            }

    private fun bash(root: CommandSpec): String {
        val sb = StringBuilder()
        sb.append("# bash completion for ${root.name} (generated)\n")
        sb.append("_${root.name}() {\n")
        sb.append("  local cur prev words cword\n")
        sb.append("  _init_completion || return\n")
        sb.append("  local cmd=\"\"\n")
        sb.append("  local i\n")
        sb.append("  for ((i=1; i<cword; i++)); do\n")
        sb.append("    case \"\${words[i]}\" in -*) ;; *) cmd=\"\$cmd \${words[i]}\";; esac\n")
        sb.append("  done\n")
        sb.append("  cmd=\"\${cmd# }\"\n")
        sb.append("  case \"\$cmd\" in\n")
        for ((path, spec) in entries(root)) {
            val key = path.drop(1).joinToString(" ")
            val children = spec.visibleChildren().flatMap { listOf(it.name) + it.aliases }
            val words = (children + allOptionNames(spec)).joinToString(" ")
            sb.append("    \"$key\") COMPREPLY=( \$(compgen -W \"$words\" -- \"\$cur\") ) ;;\n")
        }
        sb.append("    *) COMPREPLY=( \$(compgen -W \"--help --version\" -- \"\$cur\") ) ;;\n")
        sb.append("  esac\n}\n")
        sb.append("complete -F _${root.name} ${root.name}\n")
        return sb.toString()
    }

    private fun zsh(root: CommandSpec): String {
        val sb = StringBuilder()
        sb.append("#compdef ${root.name}\n")
        sb.append("# zsh completion for ${root.name} (generated)\n")
        sb.append("_${root.name}() {\n")
        sb.append("  local -a commands options\n")
        sb.append("  commands=(\n")
        for (child in root.visibleChildren()) {
            sb.append("    '${child.name}:${escapeZsh(child.help)}'\n")
        }
        sb.append("  )\n")
        sb.append("  options=(\n")
        for (opt in GLOBAL_OPTIONS) {
            sb.append("    '${opt.longForm}[${escapeZsh(opt.help)}]'\n")
        }
        sb.append("  )\n")
        sb.append("  _arguments -C \\\n")
        sb.append("    '1:command:->cmd' \\\n")
        sb.append("    '*::arg:->args' \\\n")
        sb.append("    \$options\n")
        sb.append("  case \$state in\n")
        sb.append("    cmd) _describe 'command' commands ;;\n")
        sb.append("    args)\n")
        sb.append("      case \$words[1] in\n")
        for (child in root.visibleChildren()) {
            val subs = child.visibleChildren().joinToString(" ") { it.name }
            val opts = allOptionNames(child).joinToString(" ")
            sb.append("        ${child.name}) _arguments '*: :($subs $opts)' ;;\n")
        }
        sb.append("      esac ;;\n")
        sb.append("  esac\n}\n")
        sb.append("_${root.name} \"\$@\"\n")
        return sb.toString()
    }

    private fun escapeZsh(s: String): String =
        s
            .replace("'", "")
            .replace(":", " -")
            .replace("[", "(")
            .replace("]", ")")

    private fun fish(root: CommandSpec): String {
        val sb = StringBuilder()
        sb.append("# fish completion for ${root.name} (generated)\n")
        sb.append("complete -c ${root.name} -f\n")
        for (child in root.visibleChildren()) {
            sb.append(
                "complete -c ${root.name} -n '__fish_use_subcommand' " +
                    "-a ${child.name} -d '${escapeFish(child.help)}'\n",
            )
            for (sub in child.visibleChildren()) {
                sb.append(
                    "complete -c ${root.name} " +
                        "-n '__fish_seen_subcommand_from ${child.name}' " +
                        "-a ${sub.name} -d '${escapeFish(sub.help)}'\n",
                )
                for (opt in sub.options.filter { !it.hidden }) {
                    val short = opt.short?.let { " -s $it" } ?: ""
                    val needsValue = if (opt.isFlag) "" else " -r"
                    sb.append(
                        "complete -c ${root.name} " +
                            "-n '__fish_seen_subcommand_from ${sub.name}'" +
                            "$short -l ${opt.name}$needsValue " +
                            "-d '${escapeFish(opt.help)}'\n",
                    )
                }
            }
            for (opt in child.options.filter { !it.hidden }) {
                val short = opt.short?.let { " -s $it" } ?: ""
                val needsValue = if (opt.isFlag) "" else " -r"
                sb.append(
                    "complete -c ${root.name} " +
                        "-n '__fish_seen_subcommand_from ${child.name}'" +
                        "$short -l ${opt.name}$needsValue -d '${escapeFish(opt.help)}'\n",
                )
            }
        }
        for (opt in GLOBAL_OPTIONS) {
            val short = opt.short?.let { " -s $it" } ?: ""
            sb.append(
                "complete -c ${root.name}$short -l ${opt.name} " +
                    "-d '${escapeFish(opt.help)}'\n",
            )
        }
        return sb.toString()
    }

    private fun escapeFish(s: String): String = s.replace("'", "\\'")

    private fun powershell(root: CommandSpec): String {
        val sb = StringBuilder()
        sb.append("# PowerShell completion for ${root.name} (generated)\n")
        sb.append("Register-ArgumentCompleter -CommandName ${root.name} -ScriptBlock {\n")
        sb.append("  param(\$wordToComplete, \$commandAst, \$cursorPosition)\n")
        sb.append("  \$commands = @{\n")
        for ((path, spec) in entries(root)) {
            val key = path.drop(1).joinToString(" ")
            val children = spec.visibleChildren().map { it.name }
            val words =
                (children + allOptionNames(spec))
                    .joinToString(", ") { "'$it'" }
            sb.append("    '$key' = @($words)\n")
        }
        sb.append("  }\n")
        sb.append("  \$typed = \$commandAst.CommandElements | Select-Object -Skip 1 |\n")
        sb.append("    ForEach-Object { \$_.ToString() } | Where-Object { \$_ -notlike '-*' }\n")
        sb.append("  \$key = (\$typed -join ' ').Trim()\n")
        sb.append("  \$candidates = \$commands[\$key]\n")
        sb.append("  if (-not \$candidates) { \$candidates = \$commands[''] }\n")
        sb.append("  \$candidates | Where-Object { \$_ -like \"\$wordToComplete*\" } |\n")
        sb.append("    ForEach-Object { [System.Management.Automation.CompletionResult]::new(\$_, \$_, 'ParameterValue', \$_) }\n")
        sb.append("}\n")
        return sb.toString()
    }
}

/**
 * Dynamic completion: given the words typed so far (last word may be a
 * partial), produce candidates. [valueProvider] supplies live values for
 * option/argument names (e.g. "project" -> slugs) when the shell script
 * delegates back to the binary.
 */
class CompletionEngine(
    private val root: CommandSpec,
    private val valueProvider: (String) -> List<CompletionCandidate> = { emptyList() },
) {
    fun complete(words: List<String>): List<CompletionCandidate> {
        if (words.isEmpty()) return topLevel("")
        val partial = words.last()
        val before = words.dropLast(1)
        // Resolve the command path from the words before the partial.
        var node = root
        var i = 0
        while (i < before.size) {
            val word = before[i]
            val child = node.child(word)
            if (child != null) {
                node = child
                i++
                continue
            }
            break
        }
        val rest = before.drop(i)

        // Completing an option value: previous word is a value-taking option.
        val prev = rest.lastOrNull()
        if (prev != null && prev.startsWith("--") && !prev.contains('=')) {
            val opt =
                (node.options + GLOBAL_OPTIONS)
                    .firstOrNull { it.name == prev.removePrefix("--") }
            if (opt != null && !opt.isFlag) return optionValues(opt, partial)
        }
        if (prev != null && prev.startsWith("-") && prev.length == 2) {
            val opt =
                (node.options + GLOBAL_OPTIONS)
                    .firstOrNull { it.short == prev[1] }
            if (opt != null && !opt.isFlag) return optionValues(opt, partial)
        }

        // Completing --opt=<partial>
        if (partial.startsWith("--") && partial.contains('=')) {
            val name = partial.removePrefix("--").substringBefore('=')
            val valuePartial = partial.substringAfter('=')
            val opt = (node.options + GLOBAL_OPTIONS).firstOrNull { it.name == name }
            if (opt != null) {
                return optionValues(opt, valuePartial)
                    .map { it.copy(value = "--$name=${it.value}") }
            }
            return emptyList()
        }

        if (partial.startsWith("-")) {
            val used =
                rest
                    .filter { it.startsWith("--") }
                    .map { it.removePrefix("--").substringBefore('=') }
                    .toSet()
            return (node.options + GLOBAL_OPTIONS)
                .filter { !it.hidden }
                .filter { it.multiple || it.name !in used }
                .flatMap { opt ->
                    listOf(CompletionCandidate(opt.longForm, opt.help, "option")) +
                        if (opt.negatable) {
                            listOf(
                                CompletionCandidate(
                                    "--no-${opt.name}",
                                    "Disable ${opt.name}",
                                    "option",
                                ),
                            )
                        } else {
                            emptyList()
                        }
                }.filter { it.value.startsWith(partial) }
        }

        val out = mutableListOf<CompletionCandidate>()
        if (node.isGroup) {
            for (child in node.visibleChildren()) {
                out.add(CompletionCandidate(child.name, child.help, "command"))
                for (alias in child.aliases) {
                    out.add(CompletionCandidate(alias, child.help + " (alias)", "command"))
                }
            }
        } else {
            // Positional values: enum choices or live provider values.
            val positionalIndex = rest.count { !it.startsWith("-") }
            val arg =
                node.args.getOrNull(
                    minOf(positionalIndex, node.args.lastIndex.coerceAtLeast(0)),
                )
            if (arg != null) {
                out.addAll(arg.choices.map { CompletionCandidate(it, "", "choice") })
                out.addAll(valueProvider(arg.name))
            }
        }
        return out
            .filter { it.value.startsWith(partial) }
            .sortedBy { it.value }
    }

    private fun topLevel(partial: String): List<CompletionCandidate> =
        root
            .visibleChildren()
            .map { CompletionCandidate(it.name, it.help, "command") }
            .filter { it.value.startsWith(partial) }

    private fun optionValues(
        opt: OptionSpec,
        partial: String,
    ): List<CompletionCandidate> {
        val out = mutableListOf<CompletionCandidate>()
        out.addAll(opt.choices.map { CompletionCandidate(it, "", "choice") })
        when (opt.type) {
            ValueType.BOOL ->
                out.addAll(
                    listOf("true", "false")
                        .map { CompletionCandidate(it, "", "choice") },
                )
            ValueType.RESOLUTION ->
                out.addAll(
                    listOf("1080x1920", "1080x1080", "1920x1080", "540x960", "reel", "square")
                        .map { CompletionCandidate(it, "", "choice") },
                )
            ValueType.COLOR ->
                out.addAll(
                    listOf("#0A1128", "#FFC300", "#4CC9F0", "#FFFFFF", "#000000")
                        .map { CompletionCandidate(it, "", "choice") },
                )
            else -> {}
        }
        out.addAll(valueProvider(opt.name))
        // Multiple options complete comma-separated tails.
        val tail =
            if (opt.multiple && partial.contains(',')) {
                partial.substringAfterLast(',')
            } else {
                partial
            }
        val prefix =
            if (opt.multiple && partial.contains(',')) {
                partial.substringBeforeLast(',') + ","
            } else {
                ""
            }
        return out
            .filter { it.value.startsWith(tail) }
            .map { if (prefix.isEmpty()) it else it.copy(value = prefix + it.value) }
            .distinctBy { it.value }
    }
}
