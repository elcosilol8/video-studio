package com.rotalex.videostudio.core.engine.libs

/**
 * Minimal, strict JSON value model + parser + writer.
 *
 * Why not kotlinx-serialization here? The integrating module may use it
 * (Compottie itself depends on it), but the engine contract must parse
 * Lottie/dotLottie manifests, SBOMs and adapter configs standalone and
 * deterministically: duplicate keys, trailing commas, NaN/Infinity,
 * unescaped control characters and lone surrogates are all rejected,
 * numbers keep their raw text so round-tripping a Lottie file does not
 * rewrite `1e2` into `100.0`, and object key order is preserved.
 */
sealed interface JsonValue {
    fun render(
        pretty: Boolean = false,
        indent: Int = 2,
    ): String {
        val sb = StringBuilder()
        writeTo(sb, if (pretty) 0 else -1, indent)
        return sb.toString()
    }

    fun writeTo(
        sb: StringBuilder,
        level: Int,
        indent: Int,
    )

    data object Null : JsonValue {
        override fun writeTo(
            sb: StringBuilder,
            level: Int,
            indent: Int,
        ) {
            sb.append("null")
        }
    }

    data class Bool(
        val value: Boolean,
    ) : JsonValue {
        override fun writeTo(
            sb: StringBuilder,
            level: Int,
            indent: Int,
        ) {
            sb.append(value)
        }
    }

    data class Num(
        val raw: String,
    ) : JsonValue {
        init {
            require(isValidNumber(raw)) { "invalid JSON number: $raw" }
        }

        val double: Double get() = raw.toDouble()
        val longOrNull: Long? get() = raw.toLongOrNull()
        val intOrNull: Int? get() = raw.toIntOrNull()
        val isIntegral: Boolean get() = raw.none { it == '.' || it == 'e' || it == 'E' }

        override fun writeTo(
            sb: StringBuilder,
            level: Int,
            indent: Int,
        ) {
            sb.append(raw)
        }

        companion object {
            fun of(v: Int): Num = Num(v.toString())

            fun of(v: Long): Num = Num(v.toString())

            fun of(v: Double): Num {
                require(v.isFinite()) { "JSON cannot represent $v" }
                return Num(formatDouble(v))
            }

            fun formatDouble(v: Double): String {
                if (v == 0.0) return "0"
                if (v == v.toLong().toDouble() && kotlin.math.abs(v) < 1e15) return v.toLong().toString()
                // Kotlin's toString is shortest-round-trip; strip a trailing .0.
                val s = v.toString()
                return if (s.endsWith(".0")) s.dropLast(2) else s
            }

            fun isValidNumber(s: String): Boolean {
                if (s.isEmpty()) return false
                var i = 0
                if (s[i] == '-') {
                    i++
                    if (i >= s.length) return false
                }
                if (s[i] == '0') {
                    i++
                } else if (s[i] in '1'..'9') {
                    while (i < s.length && s[i].isDigit()) i++
                } else {
                    return false
                }
                if (i < s.length && s[i] == '.') {
                    i++
                    if (i >= s.length || !s[i].isDigit()) return false
                    while (i < s.length && s[i].isDigit()) i++
                }
                if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                    i++
                    if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                    if (i >= s.length || !s[i].isDigit()) return false
                    while (i < s.length && s[i].isDigit()) i++
                }
                return i == s.length
            }
        }
    }

    data class Str(
        val value: String,
    ) : JsonValue {
        override fun writeTo(
            sb: StringBuilder,
            level: Int,
            indent: Int,
        ) {
            writeEscaped(sb, value)
        }
    }

    data class Arr(
        val items: List<JsonValue>,
    ) : JsonValue {
        override fun writeTo(
            sb: StringBuilder,
            level: Int,
            indent: Int,
        ) {
            if (items.isEmpty()) {
                sb.append("[]")
                return
            }
            sb.append('[')
            items.forEachIndexed { index, item ->
                if (index > 0) sb.append(',')
                if (level >= 0) {
                    sb.append('\n')
                    repeat((level + 1) * indent) { sb.append(' ') }
                }
                item.writeTo(sb, if (level >= 0) level + 1 else -1, indent)
            }
            if (level >= 0) {
                sb.append('\n')
                repeat(level * indent) { sb.append(' ') }
            }
            sb.append(']')
        }

        operator fun get(index: Int): JsonValue? = items.getOrNull(index)

        fun doubles(): List<Double>? = items.map { (it as? Num)?.double ?: return null }
    }

    data class Obj(
        val entries: List<Pair<String, JsonValue>>,
    ) : JsonValue {
        private val byKey: Map<String, JsonValue> by lazy { entries.toMap() }

        operator fun get(key: String): JsonValue? = byKey[key]

        fun has(key: String): Boolean = byKey.containsKey(key)

        val keys: List<String> get() = entries.map { it.first }

        fun str(key: String): String? = (this[key] as? Str)?.value

        fun num(key: String): Double? = (this[key] as? Num)?.double

        fun int(key: String): Int? = (this[key] as? Num)?.let { it.intOrNull ?: it.double.toInt() }

        fun bool(key: String): Boolean? = (this[key] as? Bool)?.value

        fun arr(key: String): Arr? = this[key] as? Arr

        fun obj(key: String): Obj? = this[key] as? Obj

        fun with(
            key: String,
            value: JsonValue,
        ): Obj {
            val idx = entries.indexOfFirst { it.first == key }
            return if (idx < 0) {
                Obj(entries + (key to value))
            } else {
                Obj(entries.toMutableList().also { it[idx] = key to value })
            }
        }

        fun without(key: String): Obj = Obj(entries.filter { it.first != key })

        /** Sorted-key copy: canonical form for hashing / cache keys. */
        fun canonical(): Obj = Obj(entries.sortedBy { it.first }.map { (k, v) -> k to canonicalValue(v) })

        override fun writeTo(
            sb: StringBuilder,
            level: Int,
            indent: Int,
        ) {
            if (entries.isEmpty()) {
                sb.append("{}")
                return
            }
            sb.append('{')
            entries.forEachIndexed { index, (key, value) ->
                if (index > 0) sb.append(',')
                if (level >= 0) {
                    sb.append('\n')
                    repeat((level + 1) * indent) { sb.append(' ') }
                }
                writeEscaped(sb, key)
                sb.append(':')
                if (level >= 0) sb.append(' ')
                value.writeTo(sb, if (level >= 0) level + 1 else -1, indent)
            }
            if (level >= 0) {
                sb.append('\n')
                repeat(level * indent) { sb.append(' ') }
            }
            sb.append('}')
        }
    }

    companion object {
        fun canonicalValue(v: JsonValue): JsonValue =
            when (v) {
                is Obj -> v.canonical()
                is Arr -> Arr(v.items.map { canonicalValue(it) })
                else -> v
            }

        fun writeEscaped(
            sb: StringBuilder,
            s: String,
        ) {
            sb.append('"')
            for (c in s) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    '\b' -> sb.append("\\b")
                    '' -> sb.append("\\f")
                    else ->
                        if (c.code < 0x20) {
                            sb.append("\\u")
                            sb.append(c.code.toString(16).padStart(4, '0'))
                        } else {
                            sb.append(c)
                        }
                }
            }
            sb.append('"')
        }

        fun of(value: Any?): JsonValue =
            when (value) {
                null -> Null
                is JsonValue -> value
                is Boolean -> Bool(value)
                is Int -> Num.of(value)
                is Long -> Num.of(value)
                is Double -> Num.of(value)
                is Float -> Num.of(value.toDouble())
                is String -> Str(value)
                is List<*> -> Arr(value.map { of(it) })
                is Map<*, *> -> Obj(value.entries.map { it.key.toString() to of(it.value) })
                else -> Str(value.toString())
            }
    }
}

data class JsonParseOptions(
    val maxDepth: Int = 200,
    val maxBytes: Int = 32 * 1024 * 1024,
    val rejectDuplicateKeys: Boolean = true,
)

object JsonParser {
    fun parse(
        text: String,
        options: JsonParseOptions = JsonParseOptions(),
    ): LibResult<JsonValue> = LibResult.catching { Parser(text, options).parseDocument() }

    fun parseOrThrow(
        text: String,
        options: JsonParseOptions = JsonParseOptions(),
    ): JsonValue = Parser(text, options).parseDocument()

    private class Parser(
        private val text: String,
        private val options: JsonParseOptions,
    ) {
        private var pos = 0

        fun parseDocument(): JsonValue {
            if (text.length > options.maxBytes) {
                libFail(LibError.ResourceLimit("json bytes", options.maxBytes.toLong(), text.length.toLong()))
            }
            skipWs()
            val value = parseValue(0)
            skipWs()
            if (pos != text.length) fail("trailing content after JSON value")
            return value
        }

        private fun fail(message: String): Nothing = libFail(LibError.ParseFailure("$message at offset $pos", pos))

        private fun skipWs() {
            while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\n' || text[pos] == '\r')) pos++
        }

        private fun peek(): Char = if (pos < text.length) text[pos] else fail("unexpected end of input")

        private fun parseValue(depth: Int): JsonValue {
            if (depth > options.maxDepth) fail("nesting deeper than ${options.maxDepth}")
            return when (val c = peek()) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> JsonValue.Str(parseString())
                't' -> {
                    expectLiteral("true")
                    JsonValue.Bool(true)
                }
                'f' -> {
                    expectLiteral("false")
                    JsonValue.Bool(false)
                }
                'n' -> {
                    expectLiteral("null")
                    JsonValue.Null
                }
                '-', in '0'..'9' -> parseNumber()
                else -> fail("unexpected character '$c'")
            }
        }

        private fun expectLiteral(literal: String) {
            if (!text.startsWith(literal, pos)) fail("expected $literal")
            pos += literal.length
        }

        private fun parseObject(depth: Int): JsonValue.Obj {
            pos++ // {
            skipWs()
            val entries = mutableListOf<Pair<String, JsonValue>>()
            val seen = mutableSetOf<String>()
            if (peek() == '}') {
                pos++
                return JsonValue.Obj(entries)
            }
            while (true) {
                skipWs()
                if (peek() != '"') fail("object key must be a string")
                val key = parseString()
                if (options.rejectDuplicateKeys && !seen.add(key)) fail("duplicate key \"$key\"")
                skipWs()
                if (peek() != ':') fail("expected ':' after object key")
                pos++
                skipWs()
                entries += key to parseValue(depth + 1)
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(entries)
                    }
                    else -> fail("expected ',' or '}' in object")
                }
            }
        }

        private fun parseArray(depth: Int): JsonValue.Arr {
            pos++ // [
            skipWs()
            val items = mutableListOf<JsonValue>()
            if (peek() == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                skipWs()
                items += parseValue(depth + 1)
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> fail("expected ',' or ']' in array")
                }
            }
        }

        private fun parseString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (pos >= text.length) fail("unterminated string")
                val c = text[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= text.length) fail("unterminated escape")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(parseUnicodeEscape())
                            else -> fail("invalid escape \\$e")
                        }
                    }
                    c.code < 0x20 -> fail("unescaped control character in string")
                    else -> sb.append(c)
                }
            }
        }

        private fun parseUnicodeEscape(): String {
            val first = readHex4()
            if (first in 0xD800..0xDBFF) {
                // High surrogate must be followed by \uDC00-\uDFFF.
                if (pos + 1 < text.length && text[pos] == '\\' && text[pos + 1] == 'u') {
                    pos += 2
                    val second = readHex4()
                    if (second !in 0xDC00..0xDFFF) fail("invalid low surrogate")
                    val codePoint = 0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00)
                    return codePointToString(codePoint)
                }
                fail("lone high surrogate")
            }
            if (first in 0xDC00..0xDFFF) fail("lone low surrogate")
            return first.toChar().toString()
        }

        private fun readHex4(): Int {
            if (pos + 4 > text.length) fail("truncated \\u escape")
            var value = 0
            repeat(4) {
                val digit = Character.digit(text[pos++], 16)
                if (digit < 0) fail("invalid hex digit in \\u escape")
                value = (value shl 4) or digit
            }
            return value
        }

        private fun codePointToString(cp: Int): String {
            val v = cp - 0x10000
            return charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
        }

        private fun parseNumber(): JsonValue.Num {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= text.length) fail("truncated number")
            when {
                text[pos] == '0' -> pos++
                text[pos] in '1'..'9' -> while (pos < text.length && text[pos].isDigit()) pos++
                else -> fail("invalid number")
            }
            if (pos < text.length && text[pos] == '.') {
                pos++
                if (pos >= text.length || !text[pos].isDigit()) fail("digits required after decimal point")
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= text.length || !text[pos].isDigit()) fail("digits required in exponent")
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            return JsonValue.Num(text.substring(start, pos))
        }
    }
}

/** Tiny JSON-path reader: `$.layers[0].ks.o.k` — enough for audits and tests. */
object JsonPath {
    fun query(
        root: JsonValue,
        path: String,
    ): JsonValue? {
        if (!path.startsWith("$")) return null
        var current: JsonValue = root
        var i = 1
        while (i < path.length) {
            when (path[i]) {
                '.' -> {
                    var j = i + 1
                    while (j < path.length && (path[j].isLetterOrDigit() || path[j] == '_' || path[j] == '-')) j++
                    if (j == i + 1) return null
                    val key = path.substring(i + 1, j)
                    current = (current as? JsonValue.Obj)?.get(key) ?: return null
                    i = j
                }
                '[' -> {
                    val close = path.indexOf(']', i)
                    if (close < 0) return null
                    val inside = path.substring(i + 1, close).trim()
                    current =
                        if (inside.startsWith("\"") && inside.endsWith("\"") && inside.length >= 2) {
                            (current as? JsonValue.Obj)?.get(inside.substring(1, inside.length - 1)) ?: return null
                        } else {
                            val index = inside.toIntOrNull() ?: return null
                            (current as? JsonValue.Arr)?.get(index) ?: return null
                        }
                    i = close + 1
                }
                else -> return null
            }
        }
        return current
    }

    /** All values at [key] anywhere in the tree, in document order. */
    fun findAll(
        root: JsonValue,
        key: String,
    ): List<JsonValue> {
        val out = mutableListOf<JsonValue>()

        fun walk(v: JsonValue) {
            when (v) {
                is JsonValue.Obj ->
                    v.entries.forEach { (k, child) ->
                        if (k == key) out += child
                        walk(child)
                    }
                is JsonValue.Arr -> v.items.forEach { walk(it) }
                else -> Unit
            }
        }
        walk(root)
        return out
    }

    fun depth(root: JsonValue): Int =
        when (root) {
            is JsonValue.Obj -> if (root.entries.isEmpty()) 1 else 1 + root.entries.maxOf { depth(it.second) }
            is JsonValue.Arr -> if (root.items.isEmpty()) 1 else 1 + root.items.maxOf { depth(it) }
            else -> 1
        }

    fun nodeCount(root: JsonValue): Int =
        when (root) {
            is JsonValue.Obj -> 1 + root.entries.sumOf { nodeCount(it.second) }
            is JsonValue.Arr -> 1 + root.items.sumOf { nodeCount(it) }
            else -> 1
        }
}

/** Builder DSL so SBOM/config generation does not string-concatenate JSON. */
class JsonObjBuilder {
    private val entries = mutableListOf<Pair<String, JsonValue>>()

    fun put(
        key: String,
        value: JsonValue,
    ): JsonObjBuilder = apply { entries += key to value }

    fun put(
        key: String,
        value: String?,
    ): JsonObjBuilder = apply { if (value != null) entries += key to JsonValue.Str(value) }

    fun put(
        key: String,
        value: Int,
    ): JsonObjBuilder = apply { entries += key to JsonValue.Num.of(value) }

    fun put(
        key: String,
        value: Long,
    ): JsonObjBuilder = apply { entries += key to JsonValue.Num.of(value) }

    fun put(
        key: String,
        value: Double,
    ): JsonObjBuilder = apply { entries += key to JsonValue.Num.of(value) }

    fun put(
        key: String,
        value: Boolean,
    ): JsonObjBuilder = apply { entries += key to JsonValue.Bool(value) }

    fun putStrings(
        key: String,
        values: List<String>,
    ): JsonObjBuilder = apply { entries += key to JsonValue.Arr(values.map { JsonValue.Str(it) }) }

    fun build(): JsonValue.Obj = JsonValue.Obj(entries.toList())
}

fun jsonObj(block: JsonObjBuilder.() -> Unit): JsonValue.Obj = JsonObjBuilder().apply(block).build()
