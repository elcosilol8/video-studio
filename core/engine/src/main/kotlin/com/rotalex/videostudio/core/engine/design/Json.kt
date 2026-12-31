package com.rotalex.videostudio.core.engine.design

/**
 * Minimal JSON value model, writer and parser owned by this module. The
 * design checker must emit machine-readable reports without taking a new
 * dependency, and the value model keeps key order stable so reports diff
 * cleanly between runs.
 */

/** A JSON value. Objects preserve insertion order. */
public sealed interface JsonValue {
    public data class Obj(
        public val entries: List<Pair<String, JsonValue>>,
    ) : JsonValue {
        public operator fun get(key: String): JsonValue? = entries.firstOrNull { it.first == key }?.second
    }

    public data class Arr(
        public val items: List<JsonValue>,
    ) : JsonValue

    public data class Str(
        public val value: String,
    ) : JsonValue

    public data class Num(
        public val value: Double,
    ) : JsonValue

    public data class Bool(
        public val value: Boolean,
    ) : JsonValue

    public data object Null : JsonValue
}

/** Builds a JSON object from pairs, skipping null values so optional fields vanish. */
public fun jsonObject(vararg entries: Pair<String, JsonValue?>): JsonValue.Obj =
    JsonValue.Obj(entries.filter { it.second != null }.map { it.first to it.second!! })

/** Builds a JSON array. */
public fun jsonArray(items: List<JsonValue>): JsonValue.Arr = JsonValue.Arr(items)

public fun String.json(): JsonValue.Str = JsonValue.Str(this)

public fun Int.json(): JsonValue.Num = JsonValue.Num(toDouble())

public fun Double.json(): JsonValue.Num = JsonValue.Num(this)

public fun Boolean.json(): JsonValue.Bool = JsonValue.Bool(this)

/**
 * Serializes [value]. With [pretty] the output is indented two spaces and
 * ends without a trailing newline; compact mode emits no optional spaces.
 * Numbers that are integral print without a decimal point.
 */
public fun writeJson(
    value: JsonValue,
    pretty: Boolean = true,
): String {
    val builder = StringBuilder()
    writeValue(builder, value, pretty, depth = 0)
    return builder.toString()
}

private fun writeValue(
    builder: StringBuilder,
    value: JsonValue,
    pretty: Boolean,
    depth: Int,
) {
    when (value) {
        is JsonValue.Null -> builder.append("null")
        is JsonValue.Bool -> builder.append(if (value.value) "true" else "false")
        is JsonValue.Num -> builder.append(formatJsonNumber(value.value))
        is JsonValue.Str -> writeJsonString(builder, value.value)
        is JsonValue.Arr -> {
            if (value.items.isEmpty()) {
                builder.append("[]")
                return
            }
            builder.append('[')
            value.items.forEachIndexed { index, item ->
                if (index > 0) builder.append(',')
                if (pretty) {
                    builder.append('\n')
                    builder.append("  ".repeat(depth + 1))
                }
                writeValue(builder, item, pretty, depth + 1)
            }
            if (pretty) {
                builder.append('\n')
                builder.append("  ".repeat(depth))
            }
            builder.append(']')
        }
        is JsonValue.Obj -> {
            if (value.entries.isEmpty()) {
                builder.append("{}")
                return
            }
            builder.append('{')
            value.entries.forEachIndexed { index, (key, entryValue) ->
                if (index > 0) builder.append(',')
                if (pretty) {
                    builder.append('\n')
                    builder.append("  ".repeat(depth + 1))
                }
                writeJsonString(builder, key)
                builder.append(':')
                if (pretty) builder.append(' ')
                writeValue(builder, entryValue, pretty, depth + 1)
            }
            if (pretty) {
                builder.append('\n')
                builder.append("  ".repeat(depth))
            }
            builder.append('}')
        }
    }
}

private fun formatJsonNumber(value: Double): String {
    require(value.isFinite()) { "JSON cannot represent $value" }
    return if (value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15) {
        value.toLong().toString()
    } else {
        // Fixed-point with trailing zeros trimmed; report numbers are small.
        val scaled = kotlin.math.round(value * 10000.0) / 10000.0
        var text = scaled.toString()
        if (text.contains('.')) {
            text = text.trimEnd('0').trimEnd('.')
        }
        text
    }
}

private fun writeJsonString(
    builder: StringBuilder,
    value: String,
) {
    builder.append('"')
    for (char in value) {
        when (char) {
            '"' -> builder.append("\\\"")
            '\\' -> builder.append("\\\\")
            '\n' -> builder.append("\\n")
            '\r' -> builder.append("\\r")
            '\t' -> builder.append("\\t")
            '\b' -> builder.append("\\b")
            '\u000C' -> builder.append("\\f")
            else ->
                if (char.code < 0x20) {
                    builder.append("\\u")
                    builder.append(char.code.toString(16).padStart(4, '0'))
                } else {
                    builder.append(char)
                }
        }
    }
    builder.append('"')
}

/** Thrown by [parseJson] with the character offset of the problem. */
public class JsonParseException(
    message: String,
    public val offset: Int,
) : IllegalArgumentException("$message at offset $offset")

/**
 * Parses JSON text into the value model. Supports the full JSON grammar
 * including string escapes and exponents; duplicate object keys keep the
 * first occurrence on lookup, matching report consumption.
 */
public fun parseJson(text: String): JsonValue {
    val parser = JsonParser(text)
    parser.skipWhitespace()
    val value = parser.parseValue()
    parser.skipWhitespace()
    if (!parser.atEnd()) throw JsonParseException("trailing content", parser.position)
    return value
}

private class JsonParser(
    private val text: String,
) {
    var position: Int = 0
        private set

    fun atEnd(): Boolean = position >= text.length

    fun skipWhitespace() {
        while (position < text.length && text[position] in " \t\n\r") position++
    }

    fun parseValue(): JsonValue {
        if (atEnd()) throw JsonParseException("unexpected end of input", position)
        return when (val char = text[position]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> JsonValue.Str(parseString())
            't' -> parseLiteral("true", JsonValue.Bool(true))
            'f' -> parseLiteral("false", JsonValue.Bool(false))
            'n' -> parseLiteral("null", JsonValue.Null)
            '-', in '0'..'9' -> parseNumber()
            else -> throw JsonParseException("unexpected character '$char'", position)
        }
    }

    private fun parseLiteral(
        literal: String,
        value: JsonValue,
    ): JsonValue {
        if (!text.startsWith(literal, position)) {
            throw JsonParseException("expected '$literal'", position)
        }
        position += literal.length
        return value
    }

    private fun parseObject(): JsonValue.Obj {
        position++
        val entries = mutableListOf<Pair<String, JsonValue>>()
        skipWhitespace()
        if (!atEnd() && text[position] == '}') {
            position++
            return JsonValue.Obj(entries)
        }
        while (true) {
            skipWhitespace()
            if (atEnd() || text[position] != '"') {
                throw JsonParseException("expected object key", position)
            }
            val key = parseString()
            skipWhitespace()
            if (atEnd() || text[position] != ':') {
                throw JsonParseException("expected ':' after key", position)
            }
            position++
            skipWhitespace()
            entries += key to parseValue()
            skipWhitespace()
            if (atEnd()) throw JsonParseException("unterminated object", position)
            when (text[position]) {
                ',' -> position++
                '}' -> {
                    position++
                    return JsonValue.Obj(entries)
                }
                else -> throw JsonParseException("expected ',' or '}'", position)
            }
        }
    }

    private fun parseArray(): JsonValue.Arr {
        position++
        val items = mutableListOf<JsonValue>()
        skipWhitespace()
        if (!atEnd() && text[position] == ']') {
            position++
            return JsonValue.Arr(items)
        }
        while (true) {
            skipWhitespace()
            items += parseValue()
            skipWhitespace()
            if (atEnd()) throw JsonParseException("unterminated array", position)
            when (text[position]) {
                ',' -> position++
                ']' -> {
                    position++
                    return JsonValue.Arr(items)
                }
                else -> throw JsonParseException("expected ',' or ']'", position)
            }
        }
    }

    private fun parseString(): String {
        position++
        val builder = StringBuilder()
        while (true) {
            if (atEnd()) throw JsonParseException("unterminated string", position)
            val char = text[position++]
            when (char) {
                '"' -> return builder.toString()
                '\\' -> {
                    if (atEnd()) throw JsonParseException("unterminated escape", position)
                    when (val escape = text[position++]) {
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
                                throw JsonParseException("truncated unicode escape", position)
                            }
                            val hex = text.substring(position, position + 4)
                            val code =
                                hex.toIntOrNull(16)
                                    ?: throw JsonParseException("bad unicode escape '$hex'", position)
                            builder.append(code.toChar())
                            position += 4
                        }
                        else -> throw JsonParseException("bad escape '\\$escape'", position - 1)
                    }
                }
                else -> builder.append(char)
            }
        }
    }

    private fun parseNumber(): JsonValue.Num {
        val start = position
        if (text[position] == '-') position++
        while (!atEnd() && text[position].isDigit()) position++
        if (!atEnd() && text[position] == '.') {
            position++
            while (!atEnd() && text[position].isDigit()) position++
        }
        if (!atEnd() && (text[position] == 'e' || text[position] == 'E')) {
            position++
            if (!atEnd() && (text[position] == '+' || text[position] == '-')) position++
            while (!atEnd() && text[position].isDigit()) position++
        }
        val token = text.substring(start, position)
        val value =
            token.toDoubleOrNull()
                ?: throw JsonParseException("bad number '$token'", start)
        return JsonValue.Num(value)
    }
}
