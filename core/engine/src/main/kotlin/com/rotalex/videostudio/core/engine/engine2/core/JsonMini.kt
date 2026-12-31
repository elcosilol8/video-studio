package com.rotalex.videostudio.core.engine.engine2.core

/**
 * Minimal deterministic JSON writer/parser for engine reports and
 * machine-readable CLI/MCP output. Object keys render sorted, numbers
 * render canonically, and the parser is strict (no trailing commas, no
 * unquoted keys, duplicate keys rejected). Not a general JSON library:
 * exactly the subset reports need, with zero dependencies.
 */

sealed interface JsonValue {
    data class Obj(
        val fields: Map<String, JsonValue>,
    ) : JsonValue

    data class Arr(
        val items: List<JsonValue>,
    ) : JsonValue

    data class Str(
        val value: String,
    ) : JsonValue

    data class Num(
        val value: Double,
    ) : JsonValue

    data class Bool(
        val value: Boolean,
    ) : JsonValue

    data object Null : JsonValue

    fun render(indent: Int = 0): String {
        val pad = "  ".repeat(indent)
        val childPad = "  ".repeat(indent + 1)
        return when (this) {
            is Obj -> {
                if (fields.isEmpty()) {
                    "{}"
                } else {
                    fields.toSortedMap().entries.joinToString(
                        separator = ",\n",
                        prefix = "{\n",
                        postfix = "\n$pad}",
                    ) { (key, value) ->
                        "$childPad${quote(key)}: ${value.render(indent + 1)}"
                    }
                }
            }
            is Arr -> {
                if (items.isEmpty()) {
                    "[]"
                } else {
                    items.joinToString(
                        separator = ",\n",
                        prefix = "[\n",
                        postfix = "\n$pad]",
                    ) { "$childPad${it.render(indent + 1)}" }
                }
            }
            is Str -> quote(value)
            is Num -> renderNumber(value)
            is Bool -> value.toString()
            Null -> "null"
        }
    }

    fun renderCompact(): String =
        when (this) {
            is Obj ->
                fields.toSortedMap().entries.joinToString(",", "{", "}") {
                    "${quote(it.key)}:${it.value.renderCompact()}"
                }
            is Arr -> items.joinToString(",", "[", "]") { it.renderCompact() }
            is Str -> quote(value)
            is Num -> renderNumber(value)
            is Bool -> value.toString()
            Null -> "null"
        }

    companion object {
        fun quote(text: String): String =
            buildString {
                append('"')
                for (char in text) {
                    when (char) {
                        '"' -> append("\\\"")
                        '\\' -> append("\\\\")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        '\b' -> append("\\b")
                        '' -> append("\\f")
                        else ->
                            if (char < ' ') {
                                append("\\u%04x".format(char.code))
                            } else {
                                append(char)
                            }
                    }
                }
                append('"')
            }

        fun renderNumber(value: Double): String {
            require(value.isFinite()) { "JSON cannot represent non-finite numbers" }
            return if (value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15) {
                value.toLong().toString()
            } else {
                // Strip trailing zeros from a fixed representation.
                val formatted = "%.6f".format(value).trimEnd('0').trimEnd('.')
                formatted
            }
        }

        fun obj(vararg fields: Pair<String, JsonValue>): Obj = Obj(mapOf(*fields))

        fun arr(items: List<JsonValue>): Arr = Arr(items)

        fun str(value: String): Str = Str(value)

        fun num(value: Long): Num = Num(value.toDouble())

        fun num(value: Double): Num = Num(value)

        fun bool(value: Boolean): Bool = Bool(value)
    }
}

object JsonParser {
    /** Strict parse; null on any malformation. */
    fun parse(text: String): JsonValue? {
        val parser = Parser(text)
        val value = parser.parseValue() ?: return null
        parser.skipWhitespace()
        return if (parser.atEnd()) value else null
    }

    private class Parser(
        private val text: String,
    ) {
        private var pos: Int = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\n\r") pos++
        }

        fun parseValue(): JsonValue? {
            skipWhitespace()
            if (atEnd()) return null
            return when (text[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()?.let { JsonValue.Str(it) }
                't' -> parseLiteral("true", JsonValue.Bool(true))
                'f' -> parseLiteral("false", JsonValue.Bool(false))
                'n' -> parseLiteral("null", JsonValue.Null)
                else -> parseNumber()
            }
        }

        private fun parseLiteral(
            literal: String,
            value: JsonValue,
        ): JsonValue? {
            if (!text.startsWith(literal, pos)) return null
            pos += literal.length
            return value
        }

        private fun parseObject(): JsonValue? {
            pos++ // {
            val fields = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[pos] == '}') {
                pos++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                val key = parseString() ?: return null
                skipWhitespace()
                if (atEnd() || text[pos] != ':') return null
                pos++
                val value = parseValue() ?: return null
                if (fields.put(key, value) != null) return null // duplicate key
                skipWhitespace()
                if (atEnd()) return null
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(fields)
                    }
                    else -> return null
                }
            }
        }

        private fun parseArray(): JsonValue? {
            pos++ // [
            val items = mutableListOf<JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[pos] == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                val value = parseValue() ?: return null
                items += value
                skipWhitespace()
                if (atEnd()) return null
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> return null
                }
            }
        }

        private fun parseString(): String? {
            if (atEnd() || text[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < text.length) {
                val char = text[pos++]
                when (char) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= text.length) return null
                        when (val escaped = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('')
                            'u' -> {
                                if (pos + 4 > text.length) return null
                                val hex = text.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> {
                        if (char < ' ') return null
                        sb.append(char)
                    }
                }
            }
            return null
        }

        private fun parseNumber(): JsonValue? {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            var digits = 0
            while (!atEnd() && text[pos].isDigit()) {
                pos++
                digits++
            }
            if (digits == 0) return null
            if (!atEnd() && text[pos] == '.') {
                pos++
                var fractionDigits = 0
                while (!atEnd() && text[pos].isDigit()) {
                    pos++
                    fractionDigits++
                }
                if (fractionDigits == 0) return null
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                var exponentDigits = 0
                while (!atEnd() && text[pos].isDigit()) {
                    pos++
                    exponentDigits++
                }
                if (exponentDigits == 0) return null
            }
            val value = text.substring(start, pos).toDoubleOrNull() ?: return null
            return JsonValue.Num(value)
        }
    }
}
