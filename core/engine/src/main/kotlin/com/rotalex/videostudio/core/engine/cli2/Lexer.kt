package com.rotalex.videostudio.core.engine.cli2

/**
 * Shell-line lexer for batch scripts, the TUI command line and `vs exec`.
 * Handles quoting, escapes, variable expansion and operators; it does not
 * execute anything and never touches the process environment directly —
 * variables come from a map the caller supplies (determinism).
 */
enum class TokenKind { WORD, PIPE, AND_IF, OR_IF, SEMI, REDIRECT_OUT, REDIRECT_APPEND, REDIRECT_IN }

data class Token(
    val text: String,
    val kind: TokenKind,
    val start: Int,
    val end: Int,
    val quoted: Boolean = false,
) {
    val isOperator: Boolean get() = kind != TokenKind.WORD
}

class LexException(
    message: String,
    val position: Int,
) : RuntimeException(message)

object ShellLexer {
    /**
     * Tokenize one logical line. [env] backs `$VAR`, `${VAR}`, `${VAR:-def}`,
     * `${VAR-def}`, `${#VAR}` (length); [home] backs a leading `~/`.
     * `#` starts a comment only at a word boundary, like POSIX shells.
     */
    fun tokenize(
        line: String,
        env: Map<String, String> = emptyMap(),
        home: String? = null,
    ): List<Token> {
        val tokens = mutableListOf<Token>()
        var i = 0
        val n = line.length
        while (i < n) {
            val c = line[i]
            when {
                c.isWhitespace() -> i++
                c == '#' -> return tokens // comment to end of line
                c == '|' && line.getOrNull(i + 1) == '|' -> {
                    tokens.add(Token("||", TokenKind.OR_IF, i, i + 2))
                    i += 2
                }
                c == '|' -> {
                    tokens.add(Token("|", TokenKind.PIPE, i, i + 1))
                    i++
                }
                c == '&' && line.getOrNull(i + 1) == '&' -> {
                    tokens.add(Token("&&", TokenKind.AND_IF, i, i + 2))
                    i += 2
                }
                c == ';' -> {
                    tokens.add(Token(";", TokenKind.SEMI, i, i + 1))
                    i++
                }
                c == '>' && line.getOrNull(i + 1) == '>' -> {
                    tokens.add(Token(">>", TokenKind.REDIRECT_APPEND, i, i + 2))
                    i += 2
                }
                c == '>' -> {
                    tokens.add(Token(">", TokenKind.REDIRECT_OUT, i, i + 1))
                    i++
                }
                c == '<' -> {
                    tokens.add(Token("<", TokenKind.REDIRECT_IN, i, i + 1))
                    i++
                }
                else -> {
                    val start = i
                    val sb = StringBuilder()
                    var quoted = false
                    // Leading ~/ expands only unquoted at word start.
                    if (c == '~' &&
                        home != null &&
                        (line.getOrNull(i + 1) == '/' || i + 1 == n)
                    ) {
                        sb.append(home)
                        i++
                    }
                    while (i < n) {
                        val ch = line[i]
                        when {
                            ch.isWhitespace() || ch in "|&;<>#" && sb.isNotEmpty() && ch == '#' -> break
                            ch in "|&;<>" -> break
                            ch == '\'' -> {
                                quoted = true
                                i++
                                val close = line.indexOf('\'', i)
                                if (close < 0) throw LexException("unterminated single quote", start)
                                sb.append(line, i, close)
                                i = close + 1
                            }
                            ch == '"' -> {
                                quoted = true
                                i++
                                var closed = false
                                while (i < n) {
                                    val d = line[i]
                                    when {
                                        d == '"' -> {
                                            closed = true
                                            i++
                                            break
                                        }
                                        d == '\\' && line.getOrNull(i + 1) in listOf('"', '\\', '$', '`') -> {
                                            sb.append(line[i + 1])
                                            i += 2
                                        }
                                        d == '$' -> {
                                            val (text, next) = expandVar(line, i, env)
                                            sb.append(text)
                                            i = next
                                        }
                                        else -> {
                                            sb.append(d)
                                            i++
                                        }
                                    }
                                }
                                if (!closed) throw LexException("unterminated double quote", start)
                            }
                            ch == '\\' -> {
                                val next =
                                    line.getOrNull(i + 1)
                                        ?: throw LexException("trailing backslash", i)
                                if (next == '\n') {
                                    i += 2
                                } // line continuation
                                else {
                                    sb.append(next)
                                    i += 2
                                }
                            }
                            ch == '$' -> {
                                val (text, next) = expandVar(line, i, env)
                                sb.append(text)
                                i = next
                            }
                            else -> {
                                sb.append(ch)
                                i++
                            }
                        }
                        if (i < n && (line[i].isWhitespace() || line[i] in "|&;<>")) break
                    }
                    tokens.add(Token(sb.toString(), TokenKind.WORD, start, i, quoted))
                }
            }
        }
        return tokens
    }

    /** Returns expanded text and the index just past the expansion. */
    private fun expandVar(
        line: String,
        start: Int,
        env: Map<String, String>,
    ): Pair<String, Int> {
        val n = line.length
        if (line.getOrNull(start + 1) == '{') {
            val close = line.indexOf('}', start + 2)
            if (close < 0) throw LexException("unterminated \${...}", start)
            var inside = line.substring(start + 2, close)
            val lengthOf = inside.startsWith("#")
            if (lengthOf) inside = inside.substring(1)
            val colonDash = inside.indexOf(":-")
            val dash = if (colonDash < 0) inside.indexOf('-') else -1
            val name: String
            val fallback: String?
            val emptyCounts: Boolean
            when {
                colonDash >= 0 -> {
                    name = inside.substring(0, colonDash)
                    fallback = inside.substring(colonDash + 2)
                    emptyCounts = true
                }
                dash > 0 -> {
                    name = inside.substring(0, dash)
                    fallback = inside.substring(dash + 1)
                    emptyCounts = false
                }
                else -> {
                    name = inside
                    fallback = null
                    emptyCounts = false
                }
            }
            if (!Regex("""[A-Za-z_][A-Za-z0-9_]*""").matches(name)) {
                throw LexException("invalid variable name '$name'", start)
            }
            val value = env[name]
            val resolved =
                when {
                    value == null -> fallback ?: ""
                    emptyCounts && value.isEmpty() -> fallback ?: ""
                    else -> value
                }
            return (if (lengthOf) resolved.length.toString() else resolved) to (close + 1)
        }
        var j = start + 1
        if (j >= n || !(line[j].isLetter() || line[j] == '_')) {
            // Lone $ or $$ / $? style: keep literally, caller may interpret.
            val next = line.getOrNull(j)
            return if (next != null && next in "$?#@*0123456789") {
                (env[next.toString()] ?: "") to (j + 1)
            } else {
                "$" to (start + 1)
            }
        }
        while (j < n && (line[j].isLetterOrDigit() || line[j] == '_')) j++
        val name = line.substring(start + 1, j)
        return (env[name] ?: "") to j
    }

    /** Split tokens into pipeline stages / sequence items with their joiner. */
    data class Stage(
        val argv: List<String>,
        val joinerBefore: TokenKind?,
        val redirects: List<Pair<TokenKind, String>>,
    )

    fun stages(tokens: List<Token>): List<Stage> {
        val out = mutableListOf<Stage>()
        var argv = mutableListOf<String>()
        var redirects = mutableListOf<Pair<TokenKind, String>>()
        var joiner: TokenKind? = null
        var i = 0

        fun flush(nextJoiner: TokenKind?) {
            out.add(Stage(argv, joiner, redirects))
            argv = mutableListOf()
            redirects = mutableListOf()
            joiner = nextJoiner
        }
        while (i < tokens.size) {
            val t = tokens[i]
            when (t.kind) {
                TokenKind.WORD -> argv.add(t.text)
                TokenKind.REDIRECT_OUT, TokenKind.REDIRECT_APPEND, TokenKind.REDIRECT_IN -> {
                    val target =
                        tokens.getOrNull(i + 1)
                            ?: throw LexException("redirect without a target", t.start)
                    if (target.kind != TokenKind.WORD) {
                        throw LexException("redirect target must be a word", t.start)
                    }
                    redirects.add(t.kind to target.text)
                    i++
                }
                else -> flush(t.kind)
            }
            i++
        }
        if (argv.isNotEmpty() || redirects.isNotEmpty() || out.isEmpty()) flush(null)
        return out
    }

    fun argv(
        line: String,
        env: Map<String, String> = emptyMap(),
        home: String? = null,
    ): List<String> = tokenize(line, env, home).filter { it.kind == TokenKind.WORD }.map { it.text }

    /** True when the word contains unquoted glob metacharacters. */
    fun hasGlob(word: String): Boolean {
        var i = 0
        while (i < word.length) {
            when (word[i]) {
                '\\' -> i += 2
                '*', '?' -> return true
                '[' -> if (word.indexOf(']', i) > i) return true else i++
                else -> i++
            }
        }
        return false
    }

    /** Glob match with `*`, `?` and `[...]` (ranges and `!` negation). */
    fun globMatch(
        pattern: String,
        value: String,
    ): Boolean {
        // Iterative wildcard matching with backtracking on '*'.
        fun charClass(
            pat: String,
            start: Int,
            c: Char,
        ): Pair<Boolean, Int>? {
            var i = start + 1
            val negate = i < pat.length && (pat[i] == '!' || pat[i] == '^')
            if (negate) i++
            var matched = false
            var first = true
            while (i < pat.length && (pat[i] != ']' || first)) {
                first = false
                if (i + 2 < pat.length && pat[i + 1] == '-' && pat[i + 2] != ']') {
                    if (c in pat[i]..pat[i + 2]) matched = true
                    i += 3
                } else {
                    if (pat[i] == c) matched = true
                    i++
                }
            }
            if (i >= pat.length) return null // unterminated: literal '['
            return (matched xor negate) to (i + 1)
        }
        var p = 0
        var v = 0
        var starP = -1
        var starV = -1
        while (v < value.length) {
            if (p < pattern.length) {
                when (val pc = pattern[p]) {
                    '*' -> {
                        starP = p
                        starV = v
                        p++
                        continue
                    }
                    '?' -> {
                        p++
                        v++
                        continue
                    }
                    '[' -> {
                        val res = charClass(pattern, p, value[v])
                        if (res != null && res.first) {
                            p = res.second
                            v++
                            continue
                        }
                        if (res == null && value[v] == '[') {
                            p++
                            v++
                            continue
                        }
                    }
                    '\\' ->
                        if (p + 1 < pattern.length && pattern[p + 1] == value[v]) {
                            p += 2
                            v++
                            continue
                        }
                    else ->
                        if (pc == value[v]) {
                            p++
                            v++
                            continue
                        }
                }
            }
            if (starP >= 0) {
                p = starP + 1
                starV++
                v = starV
            } else {
                return false
            }
        }
        while (p < pattern.length && pattern[p] == '*') p++
        return p == pattern.length
    }

    /** Join logical lines: backslash-newline continuations and open quotes. */
    fun logicalLines(script: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        for (raw in script.lines()) {
            if (current.isNotEmpty()) current.append('\n')
            current.append(raw)
            val joined = current.toString()
            val openQuote =
                try {
                    tokenize(joined)
                    false
                } catch (e: LexException) {
                    e.message?.contains("unterminated") == true
                }
            if (!raw.endsWith("\\") && !openQuote) {
                out.add(joined)
                current.clear()
            } else if (raw.endsWith("\\")) {
                // keep the backslash; the lexer treats \<newline> as continuation
            }
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }
}
