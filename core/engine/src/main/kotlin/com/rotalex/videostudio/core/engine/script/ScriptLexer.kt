package com.rotalex.videostudio.core.engine.script

/**
 * Lexer for the deterministic script language ("ScriptLayer").
 *
 * The language is a reduced, JS-flavored subset: no `eval`, no prototypes,
 * no dates, no I/O. Everything a script can observe comes from the host
 * (frame size, time, seeded RNG), which is what makes a script layer
 * reproducible frame-for-frame. Tokens carry 1-based line/column so errors
 * point at the author's text, not at engine internals.
 */

/** Source position, 1-based line and column. */
public data class SourcePos(
    public val line: Int,
    public val column: Int,
) {
    override fun toString(): String = "$line:$column"
}

/** Script failure with source position; [phase] is lex/parse/runtime/limit. */
public class ScriptException(
    public val phase: String,
    public val pos: SourcePos?,
    message: String,
) : RuntimeException(
        buildString {
            append("script ").append(phase).append(" error")
            if (pos != null) append(" at ").append(pos)
            append(": ").append(message)
        },
    )

/** Token kinds of the script language. */
public enum class TokenKind {
    NUMBER,
    STRING,
    IDENT,
    LET,
    CONST,
    IF,
    ELSE,
    FOR,
    WHILE,
    FUNCTION,
    RETURN,
    BREAK,
    CONTINUE,
    TRUE,
    FALSE,
    NULL,
    PLUS,
    MINUS,
    STAR,
    SLASH,
    PERCENT,
    EQ,
    NEQ,
    LT,
    LTE,
    GT,
    GTE,
    AND,
    OR,
    NOT,
    ASSIGN,
    PLUS_ASSIGN,
    MINUS_ASSIGN,
    STAR_ASSIGN,
    SLASH_ASSIGN,
    PERCENT_ASSIGN,
    INC,
    DEC,
    QUESTION,
    COLON,
    DOT,
    COMMA,
    SEMICOLON,
    LPAREN,
    RPAREN,
    LBRACE,
    RBRACE,
    LBRACKET,
    RBRACKET,
    ARROW,
    EOF,
}

/** One lexed token; [text] is the raw lexeme, [number]/[string] the decoded literal. */
public data class Token(
    public val kind: TokenKind,
    public val text: String,
    public val pos: SourcePos,
    public val number: Double? = null,
    public val string: String? = null,
) {
    override fun toString(): String = "$kind '$text' at $pos"
}

/**
 * Tokenizes [source]. Enforces hard caps (source length, token count, string
 * length) before the parser runs, so hostile or accidental megabyte scripts
 * fail cheaply and deterministically.
 */
public class ScriptLexer(
    private val maxSourceChars: Int = 262_144,
    private val maxTokens: Int = 65_536,
    private val maxStringChars: Int = 8_192,
) {
    init {
        require(maxSourceChars >= 1 && maxTokens >= 1 && maxStringChars >= 1) {
            "lexer limits must be positive"
        }
    }

    /** Lexes the whole source; the final token is always [TokenKind.EOF]. */
    public fun tokenize(source: String): List<Token> {
        if (source.length > maxSourceChars) {
            throw ScriptException(
                "limit",
                SourcePos(1, 1),
                "source of ${source.length} chars exceeds limit $maxSourceChars",
            )
        }
        val cursor = Cursor(source)
        val tokens = ArrayList<Token>()
        while (true) {
            val token = cursor.next()
            tokens.add(token)
            if (tokens.size > maxTokens) {
                throw ScriptException("limit", token.pos, "token count exceeds limit $maxTokens")
            }
            if (token.kind == TokenKind.EOF) return tokens
        }
    }

    private inner class Cursor(
        private val source: String,
    ) {
        private var index = 0
        private var line = 1
        private var lineStart = 0

        private fun pos(): SourcePos = SourcePos(line, index - lineStart + 1)

        private fun atEnd(): Boolean = index >= source.length

        private fun peek(): Char = if (atEnd()) '\u0000' else source[index]

        private fun peekAt(offset: Int): Char = if (index + offset >= source.length) '\u0000' else source[index + offset]

        private fun advance(): Char {
            val c = source[index++]
            if (c == '\n') {
                line++
                lineStart = index
            }
            return c
        }

        private fun fail(
            message: String,
            at: SourcePos = pos(),
        ): Nothing = throw ScriptException("lex", at, message)

        fun next(): Token {
            skipWhitespaceAndComments()
            val start = pos()
            if (atEnd()) return Token(TokenKind.EOF, "", start)
            val c = peek()
            return when {
                c.isDigit() || (c == '.' && peekAt(1).isDigit()) -> readNumber(start)
                c == '"' || c == '\'' -> readString(start)
                c.isLetter() || c == '_' || c == '$' -> readIdentifier(start)
                else -> readPunctuation(start)
            }
        }

        private fun skipWhitespaceAndComments() {
            while (!atEnd()) {
                val c = peek()
                when {
                    c == ' ' || c == '\t' || c == '\r' || c == '\n' -> advance()
                    c == '/' && peekAt(1) == '/' -> {
                        while (!atEnd() && peek() != '\n') advance()
                    }
                    c == '/' && peekAt(1) == '*' -> {
                        val start = pos()
                        advance()
                        advance()
                        var closed = false
                        while (!atEnd()) {
                            if (peek() == '*' && peekAt(1) == '/') {
                                advance()
                                advance()
                                closed = true
                                break
                            }
                            advance()
                        }
                        if (!closed) fail("unterminated block comment", start)
                    }
                    else -> return
                }
            }
        }

        private fun readNumber(start: SourcePos): Token {
            val begin = index
            if (peek() == '0' && (peekAt(1) == 'x' || peekAt(1) == 'X')) {
                advance()
                advance()
                val hexStart = index
                while (peek().isDigit() || peek() in 'a'..'f' || peek() in 'A'..'F') advance()
                if (index == hexStart) fail("expected hex digits after 0x", start)
                val text = source.substring(begin, index)
                val value =
                    text.substring(2).toLongOrNull(16)?.toDouble()
                        ?: fail("hex literal out of range: $text", start)
                return Token(TokenKind.NUMBER, text, start, number = value)
            }
            while (peek().isDigit()) advance()
            if (peek() == '.') {
                advance()
                while (peek().isDigit()) advance()
            }
            if (peek() == 'e' || peek() == 'E') {
                advance()
                if (peek() == '+' || peek() == '-') advance()
                if (!peek().isDigit()) fail("expected exponent digits", start)
                while (peek().isDigit()) advance()
            }
            val text = source.substring(begin, index)
            val value = text.toDoubleOrNull() ?: fail("invalid number literal: $text", start)
            if (!value.isFinite()) fail("number literal out of range: $text", start)
            return Token(TokenKind.NUMBER, text, start, number = value)
        }

        private fun readString(start: SourcePos): Token {
            val quote = advance()
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated string literal", start)
                val c = advance()
                when {
                    c == quote -> {
                        val text = sb.toString()
                        if (text.length > maxStringChars) {
                            throw ScriptException(
                                "limit",
                                start,
                                "string literal exceeds $maxStringChars chars",
                            )
                        }
                        return Token(TokenKind.STRING, text, start, string = text)
                    }
                    c == '\n' -> fail("newline inside string literal", start)
                    c == '\\' -> readEscape(sb, start)
                    else -> sb.append(c)
                }
            }
        }

        private fun readEscape(
            sb: StringBuilder,
            start: SourcePos,
        ) {
            if (atEnd()) fail("unterminated escape sequence", start)
            when (val e = advance()) {
                'n' -> sb.append('\n')
                't' -> sb.append('\t')
                'r' -> sb.append('\r')
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                '0' -> sb.append('\u0000')
                '\\' -> sb.append('\\')
                '\'' -> sb.append('\'')
                '"' -> sb.append('"')
                '/' -> sb.append('/')
                'u' -> {
                    var value = 0
                    repeat(4) {
                        if (atEnd()) fail("truncated \\u escape", start)
                        val digit =
                            advance().digitToIntOrNull(16)
                                ?: fail("invalid hex digit in \\u escape", start)
                        value = (value shl 4) or digit
                    }
                    sb.append(value.toChar())
                }
                else -> fail("unknown escape '\\$e'", start)
            }
        }

        private fun readIdentifier(start: SourcePos): Token {
            val begin = index
            while (peek().isLetterOrDigit() || peek() == '_' || peek() == '$') advance()
            val text = source.substring(begin, index)
            if (text.length > 128) fail("identifier exceeds 128 chars", start)
            val kind = KEYWORDS[text] ?: TokenKind.IDENT
            return Token(kind, text, start)
        }

        private fun readPunctuation(start: SourcePos): Token {
            val three = source.substring(index, minOf(index + 3, source.length))
            val two = source.substring(index, minOf(index + 2, source.length))

            fun take(
                kind: TokenKind,
                length: Int,
            ): Token {
                val text = source.substring(index, index + length)
                repeat(length) { advance() }
                return Token(kind, text, start)
            }
            return when {
                three == "===" -> take(TokenKind.EQ, 3)
                three == "!==" -> take(TokenKind.NEQ, 3)
                two == "==" -> take(TokenKind.EQ, 2)
                two == "!=" -> take(TokenKind.NEQ, 2)
                two == "<=" -> take(TokenKind.LTE, 2)
                two == ">=" -> take(TokenKind.GTE, 2)
                two == "&&" -> take(TokenKind.AND, 2)
                two == "||" -> take(TokenKind.OR, 2)
                two == "+=" -> take(TokenKind.PLUS_ASSIGN, 2)
                two == "-=" -> take(TokenKind.MINUS_ASSIGN, 2)
                two == "*=" -> take(TokenKind.STAR_ASSIGN, 2)
                two == "/=" -> take(TokenKind.SLASH_ASSIGN, 2)
                two == "%=" -> take(TokenKind.PERCENT_ASSIGN, 2)
                two == "++" -> take(TokenKind.INC, 2)
                two == "--" -> take(TokenKind.DEC, 2)
                two == "=>" -> take(TokenKind.ARROW, 2)
                else ->
                    when (val c = advance()) {
                        '+' -> Token(TokenKind.PLUS, "+", start)
                        '-' -> Token(TokenKind.MINUS, "-", start)
                        '*' -> Token(TokenKind.STAR, "*", start)
                        '/' -> Token(TokenKind.SLASH, "/", start)
                        '%' -> Token(TokenKind.PERCENT, "%", start)
                        '<' -> Token(TokenKind.LT, "<", start)
                        '>' -> Token(TokenKind.GT, ">", start)
                        '!' -> Token(TokenKind.NOT, "!", start)
                        '=' -> Token(TokenKind.ASSIGN, "=", start)
                        '?' -> Token(TokenKind.QUESTION, "?", start)
                        ':' -> Token(TokenKind.COLON, ":", start)
                        '.' -> Token(TokenKind.DOT, ".", start)
                        ',' -> Token(TokenKind.COMMA, ",", start)
                        ';' -> Token(TokenKind.SEMICOLON, ";", start)
                        '(' -> Token(TokenKind.LPAREN, "(", start)
                        ')' -> Token(TokenKind.RPAREN, ")", start)
                        '{' -> Token(TokenKind.LBRACE, "{", start)
                        '}' -> Token(TokenKind.RBRACE, "}", start)
                        '[' -> Token(TokenKind.LBRACKET, "[", start)
                        ']' -> Token(TokenKind.RBRACKET, "]", start)
                        else -> fail("unexpected character '$c'", start)
                    }
            }
        }
    }

    public companion object {
        private val KEYWORDS: Map<String, TokenKind> =
            mapOf(
                "let" to TokenKind.LET,
                "const" to TokenKind.CONST,
                "if" to TokenKind.IF,
                "else" to TokenKind.ELSE,
                "for" to TokenKind.FOR,
                "while" to TokenKind.WHILE,
                "function" to TokenKind.FUNCTION,
                "return" to TokenKind.RETURN,
                "break" to TokenKind.BREAK,
                "continue" to TokenKind.CONTINUE,
                "true" to TokenKind.TRUE,
                "false" to TokenKind.FALSE,
                "null" to TokenKind.NULL,
            )

        /** Words that may never be used as identifiers (JS reserved words we reject loudly). */
        public val RESERVED: Set<String> =
            setOf(
                "var",
                "class",
                "new",
                "this",
                "typeof",
                "instanceof",
                "in",
                "of",
                "switch",
                "case",
                "default",
                "try",
                "catch",
                "finally",
                "throw",
                "async",
                "await",
                "yield",
                "delete",
                "void",
                "do",
                "extends",
                "super",
                "import",
                "export",
                "eval",
                "arguments",
            )
    }
}
