package com.rotalex.videostudio.core.engine.i18n

/**
 * ICU-style message format subset: named arguments, `plural`,
 * `selectordinal`, `select` (gender and friends), `number` and `date`
 * sub-formats, `#` for the plural number, apostrophe quoting. Nested
 * messages work: a plural branch can contain a select and vice versa.
 *
 * Example:
 * `{count, plural, =0 {Sin videos} one {# video} other {# videos}}`
 * `{gender, select, feminine {Ella} masculine {Él} other {Elle}} publicó`
 *
 * This is deliberately the subset translators need; it is not ICU
 * MessageFormat 2.0. numero-106.md records the ICU4J adapter option.
 */

/** A parsed message node. */
sealed interface MessageNode {
    /** Literal text. */
    data class Text(
        val value: String,
    ) : MessageNode

    /** `{name}` — plain substitution. */
    data class Argument(
        val name: String,
    ) : MessageNode

    /** `#` inside a plural branch: the (offset-adjusted) number. */
    data object Pound : MessageNode

    /** `{name, number[, integer|percent|currency:XXX|compact]}`. */
    data class NumberArg(
        val name: String,
        val style: String? = null,
    ) : MessageNode

    /** `{name, date[, short|long|pattern]}` over [CivilDateTime]. */
    data class DateArg(
        val name: String,
        val style: String? = null,
    ) : MessageNode

    /**
     * `{name, plural, offset:N =0 {...} one {...} other {...}}`.
     * [exact] holds `=N` matches (checked before categories, against the
     * original value); [options] holds category branches. `other` is
     * required and enforced by the parser.
     */
    data class Plural(
        val name: String,
        val offset: Double,
        val exact: Map<Double, List<MessageNode>>,
        val options: Map<PluralCategory, List<MessageNode>>,
        val ordinal: Boolean = false,
    ) : MessageNode

    /** `{name, select, feminine {...} other {...}}`. `other` required. */
    data class Select(
        val name: String,
        val options: Map<String, List<MessageNode>>,
    ) : MessageNode
}

/** Parse failure with the character position in the pattern. */
class MessageFormatException(
    message: String,
    val position: Int,
) : IllegalArgumentException("$message (at $position)")

/** Parser + formatter for the message subset described above. */
object MessageFormatter {
    /** Parses [pattern] into nodes. @throws MessageFormatException */
    fun parse(pattern: String): List<MessageNode> {
        val parser = Parser(pattern)
        val nodes = parser.parseMessage(stopAtBrace = false)
        if (!parser.atEnd()) {
            throw MessageFormatException("unbalanced '}'", parser.position)
        }
        return nodes
    }

    /** True when [pattern] parses. */
    fun isValid(pattern: String): Boolean =
        try {
            parse(pattern)
            true
        } catch (e: MessageFormatException) {
            false
        }

    /** All argument names referenced anywhere in [pattern], sorted. */
    fun placeholders(pattern: String): Set<String> {
        val names = sortedSetOf<String>()

        fun visit(nodes: List<MessageNode>) {
            for (node in nodes) {
                when (node) {
                    is MessageNode.Argument -> names += node.name
                    is MessageNode.NumberArg -> names += node.name
                    is MessageNode.DateArg -> names += node.name
                    is MessageNode.Plural -> {
                        names += node.name
                        node.exact.values.forEach(::visit)
                        node.options.values.forEach(::visit)
                    }
                    is MessageNode.Select -> {
                        names += node.name
                        node.options.values.forEach(::visit)
                    }
                    is MessageNode.Text, MessageNode.Pound -> Unit
                }
            }
        }
        visit(parse(pattern))
        return names
    }

    /**
     * Plural branches used by [pattern] per argument name, for catalog
     * validation: a Russian translation must supply one/few/many/other.
     */
    fun pluralBranches(pattern: String): Map<String, Set<PluralCategory>> {
        val result = mutableMapOf<String, MutableSet<PluralCategory>>()

        fun visit(nodes: List<MessageNode>) {
            for (node in nodes) {
                when (node) {
                    is MessageNode.Plural -> {
                        result
                            .getOrPut(node.name) { mutableSetOf() }
                            .addAll(node.options.keys)
                        node.exact.values.forEach(::visit)
                        node.options.values.forEach(::visit)
                    }
                    is MessageNode.Select -> node.options.values.forEach(::visit)
                    else -> Unit
                }
            }
        }
        visit(parse(pattern))
        return result
    }

    /** Select keys used by [pattern] per argument name. */
    fun selectBranches(pattern: String): Map<String, Set<String>> {
        val result = mutableMapOf<String, MutableSet<String>>()

        fun visit(nodes: List<MessageNode>) {
            for (node in nodes) {
                when (node) {
                    is MessageNode.Select -> {
                        result
                            .getOrPut(node.name) { mutableSetOf() }
                            .addAll(node.options.keys)
                        node.options.values.forEach(::visit)
                    }
                    is MessageNode.Plural -> {
                        node.exact.values.forEach(::visit)
                        node.options.values.forEach(::visit)
                    }
                    else -> Unit
                }
            }
        }
        visit(parse(pattern))
        return result
    }

    /**
     * Formats [pattern] for [locale] with [args]. Missing arguments render
     * as `{name}` instead of throwing: a render must not die because one
     * overlay forgot a value, and the placeholder is visible in QA.
     * Use [formatStrict] in validation paths.
     */
    fun format(
        pattern: String,
        locale: LanguageTag,
        args: Map<String, Any?>,
    ): String {
        val profile = LocaleProfiles.resolve(locale)
        val out = StringBuilder()
        render(parse(pattern), locale, profile, args, pound = null, out)
        return out.toString()
    }

    /** Like [format] but throws on missing or mistyped arguments. */
    fun formatStrict(
        pattern: String,
        locale: LanguageTag,
        args: Map<String, Any?>,
    ): String {
        val required = placeholders(pattern)
        val missing = required.filter { it !in args }
        require(missing.isEmpty()) { "missing message arguments: $missing" }
        return format(pattern, locale, args)
    }

    private fun render(
        nodes: List<MessageNode>,
        locale: LanguageTag,
        profile: LocaleProfile,
        args: Map<String, Any?>,
        pound: Double?,
        out: StringBuilder,
    ) {
        for (node in nodes) {
            when (node) {
                is MessageNode.Text -> out.append(node.value)
                MessageNode.Pound ->
                    out.append(
                        if (pound == null) {
                            "#"
                        } else {
                            NumberFormats.formatDecimal(pound, profile, 0, 3)
                        },
                    )
                is MessageNode.Argument -> {
                    val value = args[node.name]
                    out.append(
                        when (value) {
                            null -> "{${node.name}}"
                            is Double -> NumberFormats.formatDecimal(value, profile, 0, 3)
                            is Float -> NumberFormats.formatDecimal(value.toDouble(), profile, 0, 3)
                            is Number -> NumberFormats.formatInteger(value.toLong(), profile)
                            is GrammaticalGender -> value.keyword
                            else -> value.toString()
                        },
                    )
                }
                is MessageNode.NumberArg -> out.append(renderNumber(node, profile, args))
                is MessageNode.DateArg -> out.append(renderDate(node, profile, args))
                is MessageNode.Plural -> {
                    val raw = (args[node.name] as? Number)?.toDouble()
                    if (raw == null) {
                        out.append("{${node.name}}")
                    } else {
                        val exactBranch = node.exact[raw]
                        val branch =
                            exactBranch ?: run {
                                val adjusted = raw - node.offset
                                val category =
                                    if (node.ordinal) {
                                        PluralRules.ordinalCategory(
                                            locale.language,
                                            adjusted.toLong(),
                                        )
                                    } else {
                                        PluralRules.category(locale.language, adjusted)
                                    }
                                node.options[category]
                                    ?: node.options.getValue(PluralCategory.OTHER)
                            }
                        render(branch, locale, profile, args, raw - node.offset, out)
                    }
                }
                is MessageNode.Select -> {
                    val key =
                        when (val value = args[node.name]) {
                            null -> null
                            is GrammaticalGender -> value.keyword
                            is Enum<*> -> value.name.lowercase()
                            else -> value.toString()
                        }
                    val branch =
                        (key?.let { node.options[it] })
                            ?: node.options.getValue("other")
                    render(branch, locale, profile, args, pound, out)
                }
            }
        }
    }

    private fun renderNumber(
        node: MessageNode.NumberArg,
        profile: LocaleProfile,
        args: Map<String, Any?>,
    ): String {
        val value =
            (args[node.name] as? Number)?.toDouble()
                ?: return "{${node.name}}"
        val style = node.style?.trim()?.lowercase()
        return when {
            style == null -> NumberFormats.formatDecimal(value, profile, 0, 3)
            style == "integer" -> NumberFormats.formatDecimal(value, profile, 0, 0)
            style == "percent" -> NumberFormats.formatPercent(value, profile)
            style == "compact" -> NumberFormats.formatCompact(value, profile)
            style == "ordinal" -> NumberFormats.formatOrdinal(value.toLong(), profile)
            style.startsWith("currency") -> {
                val code = style.substringAfter(':', profile.currencyCode).uppercase()
                NumberFormats.formatCurrency(value, code, profile)
            }
            style.startsWith("fraction:") -> {
                val digits = style.substringAfter(':').toIntOrNull() ?: 2
                NumberFormats.formatDecimal(value, profile, digits, digits)
            }
            else -> NumberFormats.formatDecimal(value, profile, 0, 3)
        }
    }

    private fun renderDate(
        node: MessageNode.DateArg,
        profile: LocaleProfile,
        args: Map<String, Any?>,
    ): String {
        val value = args[node.name] as? CivilDateTime ?: return "{${node.name}}"
        return when (val style = node.style?.trim()?.lowercase()) {
            null, "short" -> NumberFormats.formatDate(value, profile)
            "long" -> NumberFormats.formatDateLong(value, profile)
            "time" -> NumberFormats.formatTime(value, profile)
            else -> NumberFormats.formatDate(value, node.style ?: profile.datePattern, profile)
        }
    }

    private class Parser(
        private val pattern: String,
    ) {
        var position: Int = 0
            private set

        fun atEnd(): Boolean = position >= pattern.length

        private fun peek(): Char? = pattern.getOrNull(position)

        private fun fail(message: String): Nothing = throw MessageFormatException(message, position)

        /**
         * Parses until end of input or (when [stopAtBrace]) the matching
         * `}`, which is left for the caller to consume.
         */
        fun parseMessage(stopAtBrace: Boolean): List<MessageNode> {
            val nodes = mutableListOf<MessageNode>()
            val text = StringBuilder()

            fun flush() {
                if (text.isNotEmpty()) {
                    nodes += MessageNode.Text(text.toString())
                    text.clear()
                }
            }
            while (!atEnd()) {
                when (val ch = peek()!!) {
                    '}' -> {
                        if (stopAtBrace) {
                            flush()
                            return nodes
                        }
                        fail("unbalanced '}'")
                    }
                    '{' -> {
                        flush()
                        nodes += parseArgument()
                    }
                    '#' -> {
                        flush()
                        nodes += MessageNode.Pound
                        position++
                    }
                    '\'' -> {
                        // ICU apostrophe quoting: '' is a literal quote;
                        // '...' quotes syntax characters literally.
                        val next = pattern.getOrNull(position + 1)
                        if (next == '\'') {
                            text.append('\'')
                            position += 2
                        } else if (next == '{' || next == '}' || next == '#' || next == '|') {
                            position++
                            while (!atEnd() && peek() != '\'') {
                                text.append(peek())
                                position++
                            }
                            if (atEnd()) fail("unterminated quoted literal")
                            position++
                        } else {
                            text.append('\'')
                            position++
                        }
                    }
                    else -> {
                        text.append(ch)
                        position++
                    }
                }
            }
            if (stopAtBrace) fail("unterminated '{'")
            flush()
            return nodes
        }

        private fun skipSpaces() {
            while (!atEnd() && peek()!!.isWhitespace()) position++
        }

        private fun parseIdentifier(what: String): String {
            skipSpaces()
            val start = position
            while (!atEnd() && (peek()!!.isLetterOrDigit() || peek() == '_' || peek() == '.')) {
                position++
            }
            if (position == start) fail("expected $what")
            return pattern.substring(start, position)
        }

        private fun expect(ch: Char) {
            skipSpaces()
            if (peek() != ch) fail("expected '$ch'")
            position++
        }

        private fun parseArgument(): MessageNode {
            expect('{')
            val name = parseIdentifier("argument name")
            skipSpaces()
            if (peek() == '}') {
                position++
                return MessageNode.Argument(name)
            }
            expect(',')
            val type = parseIdentifier("argument type").lowercase()
            return when (type) {
                "number", "date", "time" -> {
                    skipSpaces()
                    val style =
                        if (peek() == ',') {
                            position++
                            val start = position
                            var depth = 0
                            while (!atEnd()) {
                                val ch = peek()!!
                                if (ch == '{') depth++
                                if (ch == '}') {
                                    if (depth == 0) break
                                    depth--
                                }
                                position++
                            }
                            pattern.substring(start, position).trim()
                        } else {
                            null
                        }
                    expect('}')
                    if (type == "number") {
                        MessageNode.NumberArg(name, style)
                    } else {
                        MessageNode.DateArg(name, style ?: if (type == "time") "time" else null)
                    }
                }
                "plural", "selectordinal" -> {
                    expect(',')
                    parsePlural(name, ordinal = type == "selectordinal")
                }
                "select" -> {
                    expect(',')
                    parseSelect(name)
                }
                else -> fail("unknown argument type '$type'")
            }
        }

        private fun parsePlural(
            name: String,
            ordinal: Boolean,
        ): MessageNode {
            var offset = 0.0
            val exact = mutableMapOf<Double, List<MessageNode>>()
            val options = mutableMapOf<PluralCategory, List<MessageNode>>()
            while (true) {
                skipSpaces()
                if (peek() == '}') {
                    position++
                    break
                }
                if (atEnd()) fail("unterminated plural")
                if (pattern.startsWith("offset:", position)) {
                    position += "offset:".length
                    skipSpaces()
                    val start = position
                    while (!atEnd() && (peek()!!.isDigit() || peek() == '.')) position++
                    offset = pattern.substring(start, position).toDoubleOrNull()
                        ?: fail("invalid plural offset")
                    continue
                }
                if (peek() == '=') {
                    position++
                    val start = position
                    if (peek() == '-') position++
                    while (!atEnd() && (peek()!!.isDigit() || peek() == '.')) position++
                    val value =
                        pattern.substring(start, position).toDoubleOrNull()
                            ?: fail("invalid exact plural match")
                    expect('{')
                    exact[value] = parseMessage(stopAtBrace = true)
                    expect('}')
                    continue
                }
                val keyword = parseIdentifier("plural category")
                val category =
                    PluralCategory.fromKeyword(keyword)
                        ?: fail("unknown plural category '$keyword'")
                expect('{')
                options[category] = parseMessage(stopAtBrace = true)
                expect('}')
            }
            if (PluralCategory.OTHER !in options) {
                fail("plural for '$name' needs an 'other' branch")
            }
            return MessageNode.Plural(name, offset, exact, options, ordinal)
        }

        private fun parseSelect(name: String): MessageNode {
            val options = mutableMapOf<String, List<MessageNode>>()
            while (true) {
                skipSpaces()
                if (peek() == '}') {
                    position++
                    break
                }
                if (atEnd()) fail("unterminated select")
                val key = parseIdentifier("select key")
                expect('{')
                options[key] = parseMessage(stopAtBrace = true)
                expect('}')
            }
            if ("other" !in options) {
                fail("select for '$name' needs an 'other' branch")
            }
            return MessageNode.Select(name, options)
        }
    }
}
