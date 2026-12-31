package com.rotalex.videostudio.core.engine.mcp

/**
 * Minimal, dependency-free JSON value model used by the MCP layer.
 *
 * The engine deliberately avoids a serialization dependency: MCP messages are
 * small, must round-trip byte-stably for cache keys and audit logs, and must
 * reject malformed input with precise offsets instead of failing opaquely.
 * Object members preserve insertion order so generated documents (tool
 * schemas, skill docs, invocation plans) are deterministic.
 */
public sealed interface JsonValue {
    /** JSON `null`. */
    public data object Null : JsonValue

    /** JSON boolean. */
    public data class Bool(
        public val value: Boolean,
    ) : JsonValue

    /**
     * JSON number. Stored as [Double] plus the original literal when parsed,
     * so integers up to 2^53 round-trip exactly and `1e3` is not rewritten
     * unless the value is constructed programmatically.
     */
    public data class Num(
        public val value: Double,
        public val literal: String? = null,
    ) : JsonValue {
        init {
            require(value.isFinite()) { "JSON numbers must be finite, got $value" }
        }

        /** True when the value has no fractional part and fits in a [Long]. */
        public val isIntegral: Boolean
            get() =
                value == Math.floor(value) &&
                    value >= Long.MIN_VALUE.toDouble() &&
                    value <= Long.MAX_VALUE.toDouble()

        /** Exact [Long] view, or null when fractional / out of range. */
        public fun asLongOrNull(): Long? = if (isIntegral) value.toLong() else null

        /** Exact [Int] view, or null when fractional / out of range. */
        public fun asIntOrNull(): Int? {
            val l = asLongOrNull() ?: return null
            return if (l >= Int.MIN_VALUE && l <= Int.MAX_VALUE) l.toInt() else null
        }

        public companion object {
            /** Builds a number from a [Long] without precision loss in the literal. */
            public fun of(value: Long): Num = Num(value.toDouble(), value.toString())

            /** Builds a number from an [Int]. */
            public fun of(value: Int): Num = Num(value.toDouble(), value.toString())
        }
    }

    /** JSON string (already unescaped). */
    public data class Str(
        public val value: String,
    ) : JsonValue

    /** JSON array. */
    public data class Arr(
        public val items: List<JsonValue>,
    ) : JsonValue {
        public val size: Int get() = items.size

        public operator fun get(index: Int): JsonValue = items[index]
    }

    /** JSON object with insertion-ordered members. */
    public data class Obj(
        public val members: Map<String, JsonValue>,
    ) : JsonValue {
        init {
            require(members is LinkedHashMap || members.size <= 1) {
                "JsonValue.Obj requires insertion-ordered members; use objOf()"
            }
        }

        public val size: Int get() = members.size
        public val keys: Set<String> get() = members.keys

        public operator fun get(key: String): JsonValue? = members[key]

        public operator fun contains(key: String): Boolean = key in members

        /** Returns a copy with [key] set (appended when new, replaced in place otherwise). */
        public fun with(
            key: String,
            value: JsonValue,
        ): Obj {
            val copy = LinkedHashMap(members)
            copy[key] = value
            return Obj(copy)
        }

        /** Returns a copy without [key]; unchanged when absent. */
        public fun without(key: String): Obj {
            if (key !in members) return this
            val copy = LinkedHashMap(members)
            copy.remove(key)
            return Obj(copy)
        }

        /** Merges [other] over this object; later keys win, order is stable. */
        public fun merged(other: Obj): Obj {
            val copy = LinkedHashMap(members)
            copy.putAll(other.members)
            return Obj(copy)
        }
    }

    /** Short type name used in validation error messages: null/boolean/number/string/array/object. */
    public val typeName: String
        get() =
            when (this) {
                Null -> "null"
                is Bool -> "boolean"
                is Num -> "number"
                is Str -> "string"
                is Arr -> "array"
                is Obj -> "object"
            }

    /** String value or null when this is not a [Str]. */
    public fun asStringOrNull(): String? = (this as? Str)?.value

    /** Boolean value or null when this is not a [Bool]. */
    public fun asBooleanOrNull(): Boolean? = (this as? Bool)?.value

    /** Object view or null. */
    public fun asObjectOrNull(): Obj? = this as? Obj

    /** Array view or null. */
    public fun asArrayOrNull(): Arr? = this as? Arr

    /** Number view or null. */
    public fun asNumberOrNull(): Num? = this as? Num

    /** Deep-copies this value (containers are copied, leaves are immutable). */
    public fun deepCopy(): JsonValue =
        when (this) {
            Null, is Bool, is Num, is Str -> this
            is Arr -> Arr(items.map { it.deepCopy() })
            is Obj -> Obj(LinkedHashMap(members.mapValues { it.value.deepCopy() }))
        }

    /** Number of nodes in this tree, counting this node. Used for size limits. */
    public fun nodeCount(): Int =
        when (this) {
            Null, is Bool, is Num, is Str -> 1
            is Arr -> 1 + items.sumOf { it.nodeCount() }
            is Obj -> 1 + members.values.sumOf { it.nodeCount() }
        }

    /** Maximum nesting depth; a scalar has depth 0. */
    public fun depth(): Int =
        when (this) {
            Null, is Bool, is Num, is Str -> 0
            is Arr -> 1 + (items.maxOfOrNull { it.depth() } ?: 0)
            is Obj -> 1 + (members.values.maxOfOrNull { it.depth() } ?: 0)
        }

    /** Looks up a dotted path such as `params.arguments.width`; null when any hop misses. */
    public fun atPath(path: String): JsonValue? {
        if (path.isEmpty()) return this
        var current: JsonValue = this
        for (segment in path.split('.')) {
            current =
                when (val node = current) {
                    is Obj -> node[segment] ?: return null
                    is Arr -> {
                        val index = segment.toIntOrNull() ?: return null
                        node.items.getOrNull(index) ?: return null
                    }
                    else -> return null
                }
        }
        return current
    }
}

/** Builds an insertion-ordered [JsonValue.Obj] from pairs; duplicate keys keep the last value. */
public fun jsonObjOf(vararg pairs: Pair<String, JsonValue>): JsonValue.Obj {
    val map = LinkedHashMap<String, JsonValue>(pairs.size)
    for ((key, value) in pairs) map[key] = value
    return JsonValue.Obj(map)
}

/** Builds a [JsonValue.Arr]. */
public fun jsonArrOf(vararg items: JsonValue): JsonValue.Arr = JsonValue.Arr(items.toList())

/** Wraps a nullable string; null becomes [JsonValue.Null]. */
public fun jsonStrOrNull(value: String?): JsonValue = if (value == null) JsonValue.Null else JsonValue.Str(value)

/** Parse failure with the exact character offset in the input. */
public class JsonParseException(
    public val offset: Int,
    message: String,
) : IllegalArgumentException("$message (at offset $offset)")

/**
 * Strict JSON parser (RFC 8259): no trailing commas, no comments, no single
 * quotes, no unescaped control characters, duplicate object keys rejected
 * when [rejectDuplicateKeys] is set (the MCP default, since a duplicated
 * `method` or `id` is a classic smuggling vector).
 */
public class JsonParser(
    private val maxDepth: Int = 128,
    private val maxNodes: Int = 100_000,
    private val rejectDuplicateKeys: Boolean = true,
) {
    init {
        require(maxDepth in 1..1024) { "maxDepth out of range: $maxDepth" }
        require(maxNodes >= 1) { "maxNodes must be positive" }
    }

    /** Parses [text] fully; trailing non-whitespace is an error. */
    public fun parse(text: String): JsonValue {
        val cursor = Cursor(text)
        cursor.skipWhitespace()
        val value = cursor.readValue(0)
        cursor.skipWhitespace()
        if (!cursor.atEnd()) throw JsonParseException(cursor.pos, "Trailing content after JSON value")
        if (value.nodeCount() > maxNodes) {
            throw JsonParseException(0, "JSON document exceeds $maxNodes nodes")
        }
        return value
    }

    private inner class Cursor(
        private val text: String,
    ) {
        var pos: Int = 0

        fun atEnd(): Boolean = pos >= text.length

        fun peek(): Char = if (atEnd()) '\u0000' else text[pos]

        fun skipWhitespace() {
            while (!atEnd() &&
                (
                    text[pos] == ' ' ||
                        text[pos] == '\t' ||
                        text[pos] == '\n' ||
                        text[pos] == '\r'
                )
            ) {
                pos++
            }
        }

        private fun fail(message: String): Nothing = throw JsonParseException(pos, message)

        fun readValue(depth: Int): JsonValue {
            if (depth > maxDepth) fail("JSON nesting exceeds $maxDepth levels")
            if (atEnd()) fail("Unexpected end of input")
            return when (val c = peek()) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> JsonValue.Str(readString())
                't' -> readLiteral("true", JsonValue.Bool(true))
                'f' -> readLiteral("false", JsonValue.Bool(false))
                'n' -> readLiteral("null", JsonValue.Null)
                '-', in '0'..'9' -> readNumber()
                else -> fail("Unexpected character '$c'")
            }
        }

        private fun readLiteral(
            word: String,
            value: JsonValue,
        ): JsonValue {
            if (!text.startsWith(word, pos)) fail("Invalid literal, expected $word")
            pos += word.length
            return value
        }

        private fun readObject(depth: Int): JsonValue.Obj {
            pos++ // '{'
            val members = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return JsonValue.Obj(members)
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("Object key must be a string")
                val keyPos = pos
                val key = readString()
                if (rejectDuplicateKeys && key in members) {
                    throw JsonParseException(keyPos, "Duplicate object key \"$key\"")
                }
                skipWhitespace()
                if (peek() != ':') fail("Expected ':' after object key")
                pos++
                skipWhitespace()
                members[key] = readValue(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(members)
                    }
                    else -> fail("Expected ',' or '}' in object")
                }
            }
        }

        private fun readArray(depth: Int): JsonValue.Arr {
            pos++ // '['
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                skipWhitespace()
                items.add(readValue(depth + 1))
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> fail("Expected ',' or ']' in array")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("Unterminated string")
                val c = text[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> readEscape(sb)
                    c < ' ' -> throw JsonParseException(pos - 1, "Unescaped control character in string")
                    else -> sb.append(c)
                }
            }
        }

        private fun readEscape(sb: StringBuilder) {
            if (atEnd()) fail("Unterminated escape sequence")
            when (val e = text[pos++]) {
                '"' -> sb.append('"')
                '\\' -> sb.append('\\')
                '/' -> sb.append('/')
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                'u' -> readUnicodeEscape(sb)
                else -> throw JsonParseException(pos - 1, "Invalid escape '\\$e'")
            }
        }

        private fun readUnicodeEscape(sb: StringBuilder) {
            val first = readHex4()
            when {
                first in 0xD800..0xDBFF -> {
                    // High surrogate: a low surrogate escape must follow.
                    if (pos + 1 < text.length && text[pos] == '\\' && text[pos + 1] == 'u') {
                        val save = pos
                        pos += 2
                        val second = readHex4()
                        if (second in 0xDC00..0xDFFF) {
                            val codePoint = 0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00)
                            sb.appendCodePointCompat(codePoint)
                        } else {
                            throw JsonParseException(save, "High surrogate not followed by low surrogate")
                        }
                    } else {
                        fail("Lone high surrogate in string escape")
                    }
                }
                first in 0xDC00..0xDFFF -> fail("Lone low surrogate in string escape")
                else -> sb.append(first.toChar())
            }
        }

        private fun readHex4(): Int {
            if (pos + 4 > text.length) fail("Truncated \\u escape")
            var value = 0
            repeat(4) {
                val c = text[pos++]
                val digit =
                    when (c) {
                        in '0'..'9' -> c - '0'
                        in 'a'..'f' -> c - 'a' + 10
                        in 'A'..'F' -> c - 'A' + 10
                        else -> throw JsonParseException(pos - 1, "Invalid hex digit '$c' in \\u escape")
                    }
                value = (value shl 4) or digit
            }
            return value
        }

        private fun readNumber(): JsonValue.Num {
            val start = pos
            if (peek() == '-') pos++
            when {
                peek() == '0' -> pos++
                peek() in '1'..'9' -> while (peek().isDigit()) pos++
                else -> fail("Invalid number")
            }
            if (peek() == '.') {
                pos++
                if (!peek().isDigit()) fail("Expected digit after decimal point")
                while (peek().isDigit()) pos++
            }
            if (peek() == 'e' || peek() == 'E') {
                pos++
                if (peek() == '+' || peek() == '-') pos++
                if (!peek().isDigit()) fail("Expected digit in exponent")
                while (peek().isDigit()) pos++
            }
            val literal = text.substring(start, pos)
            val value = literal.toDoubleOrNull() ?: throw JsonParseException(start, "Invalid number '$literal'")
            if (!value.isFinite()) throw JsonParseException(start, "Number out of range: '$literal'")
            return JsonValue.Num(value, literal)
        }
    }
}

private fun StringBuilder.appendCodePointCompat(codePoint: Int) {
    if (codePoint <= 0xFFFF) {
        append(codePoint.toChar())
    } else {
        val v = codePoint - 0x10000
        append((0xD800 + (v shr 10)).toChar())
        append((0xDC00 + (v and 0x3FF)).toChar())
    }
}

/** Deterministic JSON writer: compact or pretty, keys in insertion order, minimal escaping. */
public object JsonWriter {
    /** Serializes [value]; [pretty] uses two-space indent and one member per line. */
    public fun write(
        value: JsonValue,
        pretty: Boolean = false,
    ): String {
        val sb = StringBuilder()
        writeInto(sb, value, pretty, 0)
        return sb.toString()
    }

    /** Canonical form for hashing: keys sorted recursively, compact, numbers normalized. */
    public fun canonical(value: JsonValue): String {
        val sb = StringBuilder()
        writeCanonical(sb, value)
        return sb.toString()
    }

    private fun writeCanonical(
        sb: StringBuilder,
        value: JsonValue,
    ) {
        when (value) {
            JsonValue.Null -> sb.append("null")
            is JsonValue.Bool -> sb.append(if (value.value) "true" else "false")
            is JsonValue.Num -> sb.append(formatNumber(value.value))
            is JsonValue.Str -> writeString(sb, value.value)
            is JsonValue.Arr -> {
                sb.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) sb.append(',')
                    writeCanonical(sb, item)
                }
                sb.append(']')
            }
            is JsonValue.Obj -> {
                sb.append('{')
                value.members.keys.sorted().forEachIndexed { index, key ->
                    if (index > 0) sb.append(',')
                    writeString(sb, key)
                    sb.append(':')
                    writeCanonical(sb, value.members.getValue(key))
                }
                sb.append('}')
            }
        }
    }

    private fun writeInto(
        sb: StringBuilder,
        value: JsonValue,
        pretty: Boolean,
        indent: Int,
    ) {
        when (value) {
            JsonValue.Null -> sb.append("null")
            is JsonValue.Bool -> sb.append(if (value.value) "true" else "false")
            is JsonValue.Num -> sb.append(value.literal ?: formatNumber(value.value))
            is JsonValue.Str -> writeString(sb, value.value)
            is JsonValue.Arr -> {
                if (value.items.isEmpty()) {
                    sb.append("[]")
                    return
                }
                sb.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) sb.append(',')
                    if (pretty) {
                        sb.append('\n')
                        repeat(indent + 1) { sb.append("  ") }
                    }
                    writeInto(sb, item, pretty, indent + 1)
                }
                if (pretty) {
                    sb.append('\n')
                    repeat(indent) { sb.append("  ") }
                }
                sb.append(']')
            }
            is JsonValue.Obj -> {
                if (value.members.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append('{')
                var first = true
                for ((key, member) in value.members) {
                    if (!first) sb.append(',')
                    first = false
                    if (pretty) {
                        sb.append('\n')
                        repeat(indent + 1) { sb.append("  ") }
                    }
                    writeString(sb, key)
                    sb.append(':')
                    if (pretty) sb.append(' ')
                    writeInto(sb, member, pretty, indent + 1)
                }
                if (pretty) {
                    sb.append('\n')
                    repeat(indent) { sb.append("  ") }
                }
                sb.append('}')
            }
        }
    }

    /** Escapes and quotes [value] as a JSON string literal. */
    public fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        writeString(sb, value)
        return sb.toString()
    }

    private fun writeString(
        sb: StringBuilder,
        value: String,
    ) {
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else ->
                    if (c < ' ') {
                        sb.append("\\u")
                        sb.append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(c)
                    }
            }
        }
        sb.append('"')
    }

    /** Shortest round-trip number formatting; integral values print without `.0`. */
    public fun formatNumber(value: Double): String {
        require(value.isFinite()) { "Cannot format non-finite number $value" }
        if (value == Math.floor(value) && Math.abs(value) < 1e15) {
            return value.toLong().toString()
        }
        return value.toString()
    }
}

/** Convenience: parse with default MCP limits. */
public fun parseJson(text: String): JsonValue = JsonParser().parse(text)

/** Convenience: compact serialization. */
public fun JsonValue.toJson(): String = JsonWriter.write(this)

/** Convenience: pretty serialization. */
public fun JsonValue.toPrettyJson(): String = JsonWriter.write(this, pretty = true)
