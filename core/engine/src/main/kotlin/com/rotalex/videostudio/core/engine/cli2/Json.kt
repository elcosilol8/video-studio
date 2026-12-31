package com.rotalex.videostudio.core.engine.cli2

import java.security.MessageDigest

/**
 * Minimal, dependency-free JSON model + parser + writer.
 *
 * The CLI's machine-readable output must not depend on a serialization
 * library being present in core/engine, so the envelope, config export,
 * batch checkpoints and support bundles all ride on this. Numbers keep
 * their raw text so integers never degrade into `1.0` in output.
 */
sealed class JsonValue {
    object Null : JsonValue()

    data class Bool(
        val value: Boolean,
    ) : JsonValue()

    data class Num(
        val value: Double,
        val raw: String? = null,
    ) : JsonValue() {
        constructor(value: Long) : this(value.toDouble(), value.toString())
        constructor(value: Int) : this(value.toDouble(), value.toString())

        val isIntegral: Boolean get() = value == value.toLong().toDouble() && !value.isInfinite()

        fun asLong(): Long = value.toLong()

        fun render(): String =
            raw ?: when {
                value.isNaN() || value.isInfinite() -> "null"
                isIntegral -> value.toLong().toString()
                else -> value.toString()
            }
    }

    data class Str(
        val value: String,
    ) : JsonValue()

    data class Arr(
        val items: List<JsonValue>,
    ) : JsonValue()

    data class Obj(
        val fields: LinkedHashMap<String, JsonValue>,
    ) : JsonValue() {
        operator fun get(key: String): JsonValue? = fields[key]

        fun str(key: String): String? = (fields[key] as? Str)?.value

        fun num(key: String): Double? = (fields[key] as? Num)?.value

        fun long(key: String): Long? = (fields[key] as? Num)?.asLong()

        fun bool(key: String): Boolean? = (fields[key] as? Bool)?.value

        fun obj(key: String): Obj? = fields[key] as? Obj

        fun arr(key: String): List<JsonValue> = (fields[key] as? Arr)?.items ?: emptyList()
    }

    fun typeName(): String =
        when (this) {
            Null -> "null"
            is Bool -> "boolean"
            is Num -> "number"
            is Str -> "string"
            is Arr -> "array"
            is Obj -> "object"
        }

    fun asStringOrNull(): String? = (this as? Str)?.value

    /** Display form used in tables/CSV: strings unquoted, null as empty. */
    fun display(): String =
        when (this) {
            Null -> ""
            is Bool -> value.toString()
            is Num -> render()
            is Str -> value
            is Arr -> items.joinToString(", ") { it.display() }
            is Obj -> Json.write(this)
        }

    fun truthy(): Boolean =
        when (this) {
            Null -> false
            is Bool -> value
            is Num -> value != 0.0
            is Str -> value.isNotEmpty() && value != "false"
            is Arr -> items.isNotEmpty()
            is Obj -> fields.isNotEmpty()
        }
}

class JsonParseException(
    message: String,
    val line: Int,
    val column: Int,
) : RuntimeException("$message at line $line, column $column")

object Json {
    // ---------- writing ----------

    fun write(
        value: JsonValue,
        pretty: Boolean = false,
        indent: String = "  ",
    ): String {
        val sb = StringBuilder()
        writeInto(sb, value, pretty, indent, 0)
        return sb.toString()
    }

    private fun writeInto(
        sb: StringBuilder,
        v: JsonValue,
        pretty: Boolean,
        indent: String,
        depth: Int,
    ) {
        when (v) {
            JsonValue.Null -> sb.append("null")
            is JsonValue.Bool -> sb.append(v.value)
            is JsonValue.Num -> sb.append(v.render())
            is JsonValue.Str -> sb.append(quote(v.value))
            is JsonValue.Arr -> {
                if (v.items.isEmpty()) {
                    sb.append("[]")
                    return
                }
                sb.append('[')
                v.items.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    if (pretty) sb.append('\n').append(indent.repeat(depth + 1))
                    writeInto(sb, item, pretty, indent, depth + 1)
                }
                if (pretty) sb.append('\n').append(indent.repeat(depth))
                sb.append(']')
            }
            is JsonValue.Obj -> {
                if (v.fields.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append('{')
                var first = true
                for ((k, item) in v.fields) {
                    if (!first) sb.append(',')
                    first = false
                    if (pretty) sb.append('\n').append(indent.repeat(depth + 1))
                    sb.append(quote(k)).append(if (pretty) ": " else ":")
                    writeInto(sb, item, pretty, indent, depth + 1)
                }
                if (pretty) sb.append('\n').append(indent.repeat(depth))
                sb.append('}')
            }
        }
    }

    fun quote(s: String): String =
        buildString {
            append('"')
            for (c in s) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
                }
            }
            append('"')
        }

    /** Canonical form: object keys sorted recursively. Basis for hashing/diff. */
    fun canonical(value: JsonValue): String = write(sortKeys(value))

    fun sortKeys(value: JsonValue): JsonValue =
        when (value) {
            is JsonValue.Obj ->
                JsonValue.Obj(
                    LinkedHashMap(
                        value.fields.entries
                            .sortedBy { it.key }
                            .associate { it.key to sortKeys(it.value) },
                    ),
                )
            is JsonValue.Arr -> JsonValue.Arr(value.items.map { sortKeys(it) })
            else -> value
        }

    fun sha256Hex(value: JsonValue): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(canonical(value).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    // ---------- parsing ----------

    fun parse(text: String): JsonValue = Parser(text).parseDocument()

    fun parseOrNull(text: String): JsonValue? =
        try {
            parse(text)
        } catch (e: JsonParseException) {
            null
        }

    private class Parser(
        private val text: String,
    ) {
        private var pos = 0
        private var line = 1
        private var col = 1

        fun parseDocument(): JsonValue {
            skipWs()
            val v = parseValue()
            skipWs()
            if (pos < text.length) fail("trailing characters after document")
            return v
        }

        private fun fail(msg: String): Nothing = throw JsonParseException(msg, line, col)

        private fun peek(): Char? = text.getOrNull(pos)

        private fun advance(): Char {
            val c = text[pos++]
            if (c == '\n') {
                line++
                col = 1
            } else {
                col++
            }
            return c
        }

        private fun skipWs() {
            while (peek()?.isWhitespace() == true) advance()
        }

        private fun expect(c: Char) {
            if (peek() != c) fail("expected '$c'")
            advance()
        }

        private fun parseValue(): JsonValue {
            skipWs()
            return when (val c = peek() ?: fail("unexpected end of input")) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> JsonValue.Str(parseString())
                't' -> {
                    expectWord("true")
                    JsonValue.Bool(true)
                }
                'f' -> {
                    expectWord("false")
                    JsonValue.Bool(false)
                }
                'n' -> {
                    expectWord("null")
                    JsonValue.Null
                }
                else ->
                    if (c == '-' || c.isDigit()) {
                        parseNum()
                    } else {
                        fail("unexpected character '$c'")
                    }
            }
        }

        private fun expectWord(word: String) {
            for (c in word) {
                if (peek() != c) fail("expected '$word'")
                advance()
            }
        }

        private fun parseObj(): JsonValue.Obj {
            expect('{')
            skipWs()
            val fields = LinkedHashMap<String, JsonValue>()
            if (peek() == '}') {
                advance()
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWs()
                if (peek() != '"') fail("expected object key")
                val key = parseString()
                skipWs()
                expect(':')
                fields[key] = parseValue()
                skipWs()
                when (peek()) {
                    ',' -> advance()
                    '}' -> {
                        advance()
                        return JsonValue.Obj(fields)
                    }
                    else -> fail("expected ',' or '}' in object")
                }
            }
        }

        private fun parseArr(): JsonValue.Arr {
            expect('[')
            skipWs()
            val items = mutableListOf<JsonValue>()
            if (peek() == ']') {
                advance()
                return JsonValue.Arr(items)
            }
            while (true) {
                items.add(parseValue())
                skipWs()
                when (peek()) {
                    ',' -> advance()
                    ']' -> {
                        advance()
                        return JsonValue.Arr(items)
                    }
                    else -> fail("expected ',' or ']' in array")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val c = peek() ?: fail("unterminated string")
                advance()
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        val e = peek() ?: fail("unterminated escape")
                        advance()
                        when (e) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(parseUnicodeEscape())
                            else -> fail("invalid escape '\\$e'")
                        }
                    }
                    else -> {
                        if (c.code < 0x20) fail("control character in string")
                        sb.append(c)
                    }
                }
            }
        }

        private fun parseUnicodeEscape(): String {
            val hex =
                buildString {
                    repeat(4) {
                        val c = peek() ?: fail("truncated \\u escape")
                        if (c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F') {
                            fail("invalid hex digit in \\u escape")
                        }
                        append(c)
                        advance()
                    }
                }
            val code = hex.toInt(16)
            // Combine a surrogate pair when the low half follows.
            if (code in 0xD800..0xDBFF && text.startsWith("\\u", pos)) {
                val savePos = pos
                val saveCol = col
                advance()
                advance()
                val lowHex = text.substring(pos, minOf(pos + 4, text.length))
                val low = lowHex.toIntOrNull(16)
                if (low != null && low in 0xDC00..0xDFFF) {
                    repeat(4) { advance() }
                    val cp = 0x10000 + ((code - 0xD800) shl 10) + (low - 0xDC00)
                    return String(Character.toChars(cp))
                }
                pos = savePos
                col = saveCol
            }
            return code.toChar().toString()
        }

        private fun parseNum(): JsonValue.Num {
            val start = pos
            if (peek() == '-') advance()
            when {
                peek() == '0' -> advance()
                peek()?.isDigit() == true -> while (peek()?.isDigit() == true) advance()
                else -> fail("invalid number")
            }
            if (peek() == '.') {
                advance()
                if (peek()?.isDigit() != true) fail("expected digit after decimal point")
                while (peek()?.isDigit() == true) advance()
            }
            if (peek() == 'e' || peek() == 'E') {
                advance()
                if (peek() == '+' || peek() == '-') advance()
                if (peek()?.isDigit() != true) fail("expected digit in exponent")
                while (peek()?.isDigit() == true) advance()
            }
            val raw = text.substring(start, pos)
            return JsonValue.Num(raw.toDouble(), raw)
        }
    }

    // ---------- navigation & transforms ----------

    /**
     * Path query subset: `$.account.plan`, `items[0].id`, `items[-1]`,
     * `items[*].id` (collects into an array), `a.b` without the `$`.
     */
    fun query(
        root: JsonValue,
        path: String,
    ): JsonValue? {
        var p = path.trim()
        if (p.startsWith("$")) p = p.substring(1)
        if (p.startsWith(".")) p = p.substring(1)
        if (p.isEmpty()) return root
        val segments = mutableListOf<Any>() // String key or Int index or "*"
        var i = 0
        while (i < p.length) {
            when (p[i]) {
                '.' -> i++
                '[' -> {
                    val close = p.indexOf(']', i)
                    if (close < 0) return null
                    val inside = p.substring(i + 1, close).trim().trim('"', '\'')
                    segments.add(
                        when {
                            inside == "*" -> "*"
                            inside.toIntOrNull() != null -> inside.toInt()
                            else -> inside
                        },
                    )
                    i = close + 1
                }
                else -> {
                    var j = i
                    while (j < p.length && p[j] != '.' && p[j] != '[') j++
                    segments.add(p.substring(i, j))
                    i = j
                }
            }
        }
        var current: List<JsonValue> = listOf(root)
        var wildcard = false
        for (seg in segments) {
            val next = mutableListOf<JsonValue>()
            for (node in current) {
                when (seg) {
                    "*" -> {
                        wildcard = true
                        when (node) {
                            is JsonValue.Arr -> next.addAll(node.items)
                            is JsonValue.Obj -> next.addAll(node.fields.values)
                            else -> {}
                        }
                    }
                    is Int ->
                        (node as? JsonValue.Arr)?.let { arr ->
                            val idx = if (seg < 0) arr.items.size + seg else seg
                            arr.items.getOrNull(idx)?.let { next.add(it) }
                        }
                    is String -> (node as? JsonValue.Obj)?.fields?.get(seg)?.let { next.add(it) }
                }
            }
            current = next
            if (current.isEmpty()) return if (wildcard) JsonValue.Arr(emptyList()) else null
        }
        return if (wildcard) JsonValue.Arr(current) else current.firstOrNull()
    }

    /** Deep merge: objects merge recursively, everything else is replaced by [overlay]. */
    fun merge(
        base: JsonValue,
        overlay: JsonValue,
    ): JsonValue {
        if (base !is JsonValue.Obj || overlay !is JsonValue.Obj) return overlay
        val out = LinkedHashMap(base.fields)
        for ((k, v) in overlay.fields) {
            out[k] = out[k]?.let { merge(it, v) } ?: v
        }
        return JsonValue.Obj(out)
    }

    data class DiffEntry(
        val path: String,
        val kind: String,
        val before: JsonValue?,
        val after: JsonValue?,
    )

    /** Structural diff with dotted paths; arrays compare index by index. */
    fun diff(
        before: JsonValue,
        after: JsonValue,
        path: String = "$",
    ): List<DiffEntry> {
        if (canonical(before) == canonical(after)) return emptyList()
        return when {
            before is JsonValue.Obj && after is JsonValue.Obj -> {
                val out = mutableListOf<DiffEntry>()
                for (k in before.fields.keys + after.fields.keys) {
                    val b = before.fields[k]
                    val a = after.fields[k]
                    when {
                        b == null -> out.add(DiffEntry("$path.$k", "added", null, a))
                        a == null -> out.add(DiffEntry("$path.$k", "removed", b, null))
                        else -> out.addAll(diff(b, a, "$path.$k"))
                    }
                }
                out
            }
            before is JsonValue.Arr && after is JsonValue.Arr -> {
                val out = mutableListOf<DiffEntry>()
                for (i in 0 until maxOf(before.items.size, after.items.size)) {
                    val b = before.items.getOrNull(i)
                    val a = after.items.getOrNull(i)
                    when {
                        b == null -> out.add(DiffEntry("$path[$i]", "added", null, a))
                        a == null -> out.add(DiffEntry("$path[$i]", "removed", b, null))
                        else -> out.addAll(diff(b, a, "$path[$i]"))
                    }
                }
                out
            }
            else -> listOf(DiffEntry(path, "changed", before, after))
        }
    }

    /** Flatten nested objects into dotted keys; arrays stay as leaf values. */
    fun flatten(
        value: JsonValue,
        prefix: String = "",
    ): Map<String, JsonValue> {
        if (value !is JsonValue.Obj) return mapOf(prefix to value)
        val out = LinkedHashMap<String, JsonValue>()
        for ((k, v) in value.fields) {
            val key = if (prefix.isEmpty()) k else "$prefix.$k"
            if (v is JsonValue.Obj && v.fields.isNotEmpty()) {
                out.putAll(flatten(v, key))
            } else {
                out[key] = v
            }
        }
        return out
    }

    fun fromAny(value: Any?): JsonValue =
        when (value) {
            null -> JsonValue.Null
            is JsonValue -> value
            is Boolean -> JsonValue.Bool(value)
            is Int -> JsonValue.Num(value)
            is Long -> JsonValue.Num(value)
            is Double -> JsonValue.Num(value)
            is Float -> JsonValue.Num(value.toDouble())
            is String -> JsonValue.Str(value)
            is Enum<*> -> JsonValue.Str(value.name.lowercase())
            is Map<*, *> ->
                JsonValue.Obj(
                    LinkedHashMap(
                        value.entries.associate { it.key.toString() to fromAny(it.value) },
                    ),
                )
            is Iterable<*> -> JsonValue.Arr(value.map { fromAny(it) })
            is Array<*> -> JsonValue.Arr(value.map { fromAny(it) })
            else -> JsonValue.Str(value.toString())
        }
}

/** Small builder so handlers can assemble payloads without map noise. */
class JsonObjBuilder {
    private val fields = LinkedHashMap<String, JsonValue>()

    infix fun String.to(value: Any?) {
        fields[this] = Json.fromAny(value)
    }

    fun put(
        key: String,
        value: Any?,
    ) {
        fields[key] = Json.fromAny(value)
    }

    fun putIf(
        key: String,
        value: Any?,
    ) {
        if (value != null) put(key, value)
    }

    fun build(): JsonValue.Obj = JsonValue.Obj(fields)
}

fun jsonObj(block: JsonObjBuilder.() -> Unit): JsonValue.Obj = JsonObjBuilder().apply(block).build()

fun jsonArr(items: Iterable<Any?>): JsonValue.Arr = JsonValue.Arr(items.map { Json.fromAny(it) })
