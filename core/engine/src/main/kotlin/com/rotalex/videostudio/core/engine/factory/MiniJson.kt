package com.rotalex.videostudio.core.engine.factory

/**
 * Minimal JSON value model, writer and recursive-descent parser. The factory
 * core stays dependency-free; adapters that need full JSON (kotlinx
 * serialization) sit behind the manifest format defined in ImportExport.
 */
sealed interface JsonValue {
    data class Obj(
        val fields: Map<String, JsonValue>,
    ) : JsonValue {
        operator fun get(key: String): JsonValue? = fields[key]

        fun string(key: String): String? = (fields[key] as? Str)?.value

        fun long(key: String): Long? = (fields[key] as? Num)?.value?.toLong()

        fun bool(key: String): Boolean? = (fields[key] as? Bool)?.value

        fun array(key: String): List<JsonValue> = (fields[key] as? Arr)?.items ?: emptyList()

        fun obj(key: String): Obj? = fields[key] as? Obj
    }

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
}

object JsonWriter {
    fun write(
        value: JsonValue,
        indent: Int? = null,
    ): String {
        val builder = StringBuilder()
        writeInto(builder, value, indent, 0)
        return builder.toString()
    }

    private fun writeInto(
        builder: StringBuilder,
        value: JsonValue,
        indent: Int?,
        depth: Int,
    ) {
        when (value) {
            is JsonValue.Obj -> {
                if (value.fields.isEmpty()) {
                    builder.append("{}")
                    return
                }
                builder.append('{')
                val entries = value.fields.entries.sortedBy { it.key }
                entries.forEachIndexed { index, (key, fieldValue) ->
                    if (index > 0) builder.append(',')
                    newline(builder, indent, depth + 1)
                    builder.append('"').append(TextRules.escapeJson(key)).append("\":")
                    if (indent != null) builder.append(' ')
                    writeInto(builder, fieldValue, indent, depth + 1)
                }
                newline(builder, indent, depth)
                builder.append('}')
            }
            is JsonValue.Arr -> {
                if (value.items.isEmpty()) {
                    builder.append("[]")
                    return
                }
                builder.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) builder.append(',')
                    newline(builder, indent, depth + 1)
                    writeInto(builder, item, indent, depth + 1)
                }
                newline(builder, indent, depth)
                builder.append(']')
            }
            is JsonValue.Str ->
                builder.append('"').append(TextRules.escapeJson(value.value)).append('"')
            is JsonValue.Num -> builder.append(formatNumber(value.value))
            is JsonValue.Bool -> builder.append(value.value.toString())
            JsonValue.Null -> builder.append("null")
        }
    }

    private fun newline(
        builder: StringBuilder,
        indent: Int?,
        depth: Int,
    ) {
        if (indent != null) {
            builder.append('\n').append(" ".repeat(indent * depth))
        }
    }

    fun formatNumber(value: Double): String =
        when {
            value.isNaN() || value.isInfinite() ->
                throw IllegalArgumentException("non-finite numbers are not JSON")
            value == value.toLong().toDouble() -> value.toLong().toString()
            else -> value.toString()
        }
}

class JsonParseException(
    message: String,
    val position: Int,
) : IllegalArgumentException("$message at position $position")

object JsonParser {
    fun parse(text: String): JsonValue {
        val parser = Parser(text)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.atEnd()) {
            throw JsonParseException("trailing content", parser.position)
        }
        return value
    }

    private class Parser(
        private val text: String,
    ) {
        var position: Int = 0
            private set

        fun atEnd(): Boolean = position >= text.length

        fun skipWhitespace() {
            while (position < text.length && text[position].isWhitespace()) {
                position += 1
            }
        }

        private fun peek(): Char {
            if (atEnd()) throw JsonParseException("unexpected end of input", position)
            return text[position]
        }

        private fun expect(char: Char) {
            skipWhitespace()
            if (atEnd() || text[position] != char) {
                throw JsonParseException("expected '$char'", position)
            }
            position += 1
        }

        fun parseValue(): JsonValue {
            skipWhitespace()
            return when (peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonValue.Str(parseString())
                't' -> parseLiteral("true", JsonValue.Bool(true))
                'f' -> parseLiteral("false", JsonValue.Bool(false))
                'n' -> parseLiteral("null", JsonValue.Null)
                else -> parseNumber()
            }
        }

        private fun parseLiteral(
            literal: String,
            value: JsonValue,
        ): JsonValue {
            if (!text.startsWith(literal, position)) {
                throw JsonParseException("invalid literal", position)
            }
            position += literal.length
            return value
        }

        private fun parseObject(): JsonValue.Obj {
            expect('{')
            val fields = mutableMapOf<String, JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[position] == '}') {
                position += 1
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                expect(':')
                fields[key] = parseValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> position += 1
                    '}' -> {
                        position += 1
                        return JsonValue.Obj(fields)
                    }
                    else -> throw JsonParseException("expected ',' or '}'", position)
                }
            }
        }

        private fun parseArray(): JsonValue.Arr {
            expect('[')
            val items = mutableListOf<JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[position] == ']') {
                position += 1
                return JsonValue.Arr(items)
            }
            while (true) {
                items += parseValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> position += 1
                    ']' -> {
                        position += 1
                        return JsonValue.Arr(items)
                    }
                    else -> throw JsonParseException("expected ',' or ']'", position)
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val builder = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonParseException("unterminated string", position)
                val char = text[position]
                position += 1
                when (char) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        if (atEnd()) {
                            throw JsonParseException("unterminated escape", position)
                        }
                        val escaped = text[position]
                        position += 1
                        when (escaped) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                if (position + 4 > text.length) {
                                    throw JsonParseException("bad unicode escape", position)
                                }
                                val hex = text.substring(position, position + 4)
                                val code =
                                    hex.toIntOrNull(16)
                                        ?: throw JsonParseException(
                                            "bad unicode escape",
                                            position,
                                        )
                                builder.append(code.toChar())
                                position += 4
                            }
                            else -> throw JsonParseException(
                                "invalid escape '\\$escaped'",
                                position,
                            )
                        }
                    }
                    else -> builder.append(char)
                }
            }
        }

        private fun parseNumber(): JsonValue.Num {
            val start = position
            if (!atEnd() && text[position] == '-') position += 1
            while (!atEnd() && text[position].isDigit()) position += 1
            if (!atEnd() && text[position] == '.') {
                position += 1
                while (!atEnd() && text[position].isDigit()) position += 1
            }
            if (!atEnd() && (text[position] == 'e' || text[position] == 'E')) {
                position += 1
                if (!atEnd() && (text[position] == '+' || text[position] == '-')) {
                    position += 1
                }
                while (!atEnd() && text[position].isDigit()) position += 1
            }
            val raw = text.substring(start, position)
            val value =
                raw.toDoubleOrNull()
                    ?: throw JsonParseException("invalid number '$raw'", start)
            return JsonValue.Num(value)
        }
    }
}

/** Builders to keep manifest construction readable. */
fun jsonObj(vararg fields: Pair<String, JsonValue>): JsonValue.Obj = JsonValue.Obj(fields.toMap())

fun jsonArr(items: List<JsonValue>): JsonValue.Arr = JsonValue.Arr(items)

fun jsonStr(value: String): JsonValue = JsonValue.Str(value)

fun jsonNum(value: Long): JsonValue = JsonValue.Num(value.toDouble())

fun jsonNum(value: Int): JsonValue = JsonValue.Num(value.toDouble())

fun jsonBool(value: Boolean): JsonValue = JsonValue.Bool(value)

fun jsonStrArr(values: Collection<String>): JsonValue.Arr = JsonValue.Arr(values.map { JsonValue.Str(it) })
