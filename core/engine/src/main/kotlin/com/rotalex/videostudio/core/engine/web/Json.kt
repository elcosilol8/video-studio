package com.rotalex.videostudio.core.engine.web

/** Minimal strict JSON model/parser/writer: the wire format of the factory API (#90).
 *  Deliberately dependency-free here; the Ktor adapter may swap in kotlinx.serialization
 *  behind [JsonCodec] without changing handlers. Numbers keep their raw lexeme so
 *  64-bit ids and frame counts never round-trip through Double. */
sealed interface JsonValue {
    fun render(
        pretty: Boolean = false,
        indent: Int = 0,
    ): String

    fun asObject(): JsonObject? = this as? JsonObject

    fun asArray(): JsonArray? = this as? JsonArray

    fun asString(): String? = (this as? JsonString)?.value

    fun asLong(): Long? =
        (this as? JsonNumber)?.raw?.let {
            it.toLongOrNull() ?: it.toDoubleOrNull()?.let { d -> if (d == d.toLong().toDouble()) d.toLong() else null }
        }

    fun asDouble(): Double? = (this as? JsonNumber)?.raw?.toDoubleOrNull()

    fun asBool(): Boolean? = (this as? JsonBool)?.value

    val isNull get() = this is JsonNull
}

data object JsonNull : JsonValue {
    override fun render(
        pretty: Boolean,
        indent: Int,
    ) = "null"
}

data class JsonBool(
    val value: Boolean,
) : JsonValue {
    override fun render(
        pretty: Boolean,
        indent: Int,
    ) = value.toString()
}

data class JsonNumber(
    val raw: String,
) : JsonValue {
    init {
        require(raw.matches(NUMBER_RE)) { "invalid JSON number: $raw" }
    }

    override fun render(
        pretty: Boolean,
        indent: Int,
    ) = raw

    companion object {
        val NUMBER_RE = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        fun of(v: Long) = JsonNumber(v.toString())

        fun of(v: Int) = JsonNumber(v.toString())

        fun of(v: Double): JsonNumber {
            require(v.isFinite()) { "non-finite JSON number" }
            return JsonNumber(
                if (v == v.toLong().toDouble() && kotlin.math.abs(v) < 1e15) {
                    v.toLong().toString()
                } else {
                    v.toString()
                },
            )
        }
    }
}

data class JsonString(
    val value: String,
) : JsonValue {
    override fun render(
        pretty: Boolean,
        indent: Int,
    ) = JsonWriter.quote(value)
}

data class JsonArray(
    val items: List<JsonValue>,
) : JsonValue {
    override fun render(
        pretty: Boolean,
        indent: Int,
    ): String {
        if (items.isEmpty()) return "[]"
        if (!pretty) return items.joinToString(",", "[", "]") { it.render() }
        val pad = "  ".repeat(indent + 1)
        val close = "  ".repeat(indent)
        return items.joinToString(",\n", "[\n", "\n$close]") { pad + it.render(true, indent + 1) }
    }

    operator fun get(i: Int): JsonValue? = items.getOrNull(i)
}

data class JsonObject(
    val fields: LinkedHashMap<String, JsonValue>,
) : JsonValue {
    constructor(vararg pairs: Pair<String, JsonValue>) : this(linkedMapOf(*pairs))

    override fun render(
        pretty: Boolean,
        indent: Int,
    ): String {
        if (fields.isEmpty()) return "{}"
        if (!pretty) {
            return fields.entries.joinToString(",", "{", "}") {
                JsonWriter.quote(it.key) + ":" + it.value.render()
            }
        }
        val pad = "  ".repeat(indent + 1)
        val close = "  ".repeat(indent)
        return fields.entries.joinToString(",\n", "{\n", "\n$close]".replace(']', '}')) {
            pad + JsonWriter.quote(it.key) + ": " + it.value.render(true, indent + 1)
        }
    }

    operator fun get(key: String): JsonValue? = fields[key]

    fun string(key: String): String? = fields[key]?.asString()

    fun long(key: String): Long? = fields[key]?.asLong()

    fun int(key: String): Int? =
        fields[key]?.asLong()?.let {
            if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else null
        }

    fun double(key: String): Double? = fields[key]?.asDouble()

    fun bool(key: String): Boolean? = fields[key]?.asBool()

    fun obj(key: String): JsonObject? = fields[key]?.asObject()

    fun arr(key: String): JsonArray? = fields[key]?.asArray()

    fun with(
        key: String,
        value: JsonValue,
    ): JsonObject = JsonObject(LinkedHashMap(fields).apply { put(key, value) })

    fun without(key: String): JsonObject = JsonObject(LinkedHashMap(fields).apply { remove(key) })
}

object JsonWriter {
    fun quote(s: String): String =
        buildString(s.length + 2) {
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
}

class JsonParseException(
    message: String,
    val position: Int,
) : Exception("$message at $position")

object JsonParser {
    const val MAX_DEPTH = 128
    const val MAX_INPUT = 8 * 1024 * 1024

    fun parse(text: String): JsonValue {
        require(text.length <= MAX_INPUT) { "JSON input too large" }
        val p = Cursor(text)
        p.skipWs()
        val v = p.value(0)
        p.skipWs()
        if (!p.atEnd()) throw JsonParseException("trailing content", p.pos)
        return v
    }

    fun parseOrNull(text: String): JsonValue? =
        try {
            parse(text)
        } catch (e: Exception) {
            null
        }

    private class Cursor(
        val s: String,
    ) {
        var pos = 0

        fun atEnd() = pos >= s.length

        fun skipWs() {
            while (pos < s.length && s[pos] in " \t\n\r") pos++
        }

        fun peek(): Char = if (pos < s.length) s[pos] else throw JsonParseException("unexpected end", pos)

        fun expect(c: Char) {
            if (peek() != c) throw JsonParseException("expected '$c'", pos)
            pos++
        }

        fun value(depth: Int): JsonValue {
            if (depth > MAX_DEPTH) throw JsonParseException("nesting too deep", pos)
            skipWs()
            return when (peek()) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> JsonString(string())
                't' -> {
                    literal("true")
                    JsonBool(true)
                }
                'f' -> {
                    literal("false")
                    JsonBool(false)
                }
                'n' -> {
                    literal("null")
                    JsonNull
                }
                else -> number()
            }
        }

        fun literal(word: String) {
            if (!s.startsWith(word, pos)) throw JsonParseException("bad literal", pos)
            pos += word.length
        }

        fun obj(depth: Int): JsonObject {
            expect('{')
            skipWs()
            val map = LinkedHashMap<String, JsonValue>()
            if (peek() == '}') {
                pos++
                return JsonObject(map)
            }
            while (true) {
                skipWs()
                val key = string()
                skipWs()
                expect(':')
                val v = value(depth + 1)
                if (map.put(key, v) != null) throw JsonParseException("duplicate key '$key'", pos)
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonObject(map)
                    }
                    else -> throw JsonParseException("expected ',' or '}'", pos)
                }
            }
        }

        fun arr(depth: Int): JsonArray {
            expect('[')
            skipWs()
            val items = mutableListOf<JsonValue>()
            if (peek() == ']') {
                pos++
                return JsonArray(items)
            }
            while (true) {
                items += value(depth + 1)
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonArray(items)
                    }
                    else -> throw JsonParseException("expected ',' or ']'", pos)
                }
            }
        }

        fun string(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) throw JsonParseException("unterminated string", pos)
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= s.length) throw JsonParseException("bad escape", pos)
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                val hi = hex4()
                                if (hi in 0xD800..0xDBFF &&
                                    pos + 1 < s.length &&
                                    s[pos] == '\\' &&
                                    s[pos + 1] == 'u'
                                ) {
                                    pos += 2
                                    val lo = hex4()
                                    if (lo in 0xDC00..0xDFFF) {
                                        sb.appendCodePoint(0x10000 + ((hi - 0xD800) shl 10) + (lo - 0xDC00))
                                    } else {
                                        throw JsonParseException("bad surrogate pair", pos)
                                    }
                                } else {
                                    sb.append(hi.toChar())
                                }
                            }
                            else -> throw JsonParseException("bad escape '\\$e'", pos)
                        }
                    }
                    c.code < 0x20 -> throw JsonParseException("control char in string", pos)
                    else -> sb.append(c)
                }
            }
        }

        fun hex4(): Int {
            if (pos + 4 > s.length) throw JsonParseException("bad \\u escape", pos)
            val v =
                s.substring(pos, pos + 4).toIntOrNull(16)
                    ?: throw JsonParseException("bad \\u escape", pos)
            pos += 4
            return v
        }

        fun number(): JsonNumber {
            val start = pos
            if (pos < s.length && s[pos] == '-') pos++
            if (pos >= s.length || !s[pos].isDigit()) throw JsonParseException("bad value", pos)
            if (s[pos] == '0') pos++ else while (pos < s.length && s[pos].isDigit()) pos++
            if (pos < s.length && s[pos] == '.') {
                pos++
                if (pos >= s.length || !s[pos].isDigit()) {
                    throw JsonParseException("bad fraction", pos)
                }
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= s.length || !s[pos].isDigit()) throw JsonParseException("bad exponent", pos)
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            return JsonNumber(s.substring(start, pos))
        }
    }
}

/** Codec seam: production adapter can delegate to kotlinx.serialization. */
interface JsonCodec {
    fun encode(value: JsonValue): String

    fun decode(text: String): JsonValue
}

object BuiltinJsonCodec : JsonCodec {
    override fun encode(value: JsonValue) = value.render()

    override fun decode(text: String) = JsonParser.parse(text)
}

/** Small builder DSL used by handlers instead of string templates. */
class JsonObjectBuilder {
    val fields = LinkedHashMap<String, JsonValue>()

    infix fun String.to(v: String?) {
        fields[this] = v?.let { JsonString(it) } ?: JsonNull
    }

    infix fun String.to(v: Long?) {
        fields[this] = v?.let { JsonNumber.of(it) } ?: JsonNull
    }

    infix fun String.to(v: Int?) {
        fields[this] = v?.let { JsonNumber.of(it) } ?: JsonNull
    }

    infix fun String.to(v: Double?) {
        fields[this] = v?.let { JsonNumber.of(it) } ?: JsonNull
    }

    infix fun String.to(v: Boolean?) {
        fields[this] = v?.let { JsonBool(it) } ?: JsonNull
    }

    infix fun String.to(v: JsonValue) {
        fields[this] = v
    }

    fun putIf(
        key: String,
        v: JsonValue?,
    ) {
        if (v != null) fields[key] = v
    }

    fun build() = JsonObject(fields)
}

fun jsonObj(block: JsonObjectBuilder.() -> Unit): JsonObject = JsonObjectBuilder().apply(block).build()

fun jsonArr(values: Iterable<JsonValue>) = JsonArray(values.toList())

fun List<String>.toJsonArray() = JsonArray(map { JsonString(it) })

/** RFC 6901 JSON Pointer + RFC 7386 merge-patch, used by PATCH endpoints. */
object JsonPatch {
    fun pointer(
        root: JsonValue,
        pointer: String,
    ): JsonValue? {
        if (pointer.isEmpty()) return root
        if (!pointer.startsWith("/")) return null
        var cur: JsonValue = root
        for (raw in pointer.substring(1).split('/')) {
            val key = raw.replace("~1", "/").replace("~0", "~")
            cur =
                when (val c = cur) {
                    is JsonObject -> c.fields[key] ?: return null
                    is JsonArray -> c.items.getOrNull(key.toIntOrNull() ?: return null) ?: return null
                    else -> return null
                }
        }
        return cur
    }

    fun mergePatch(
        target: JsonValue,
        patch: JsonValue,
    ): JsonValue {
        if (patch !is JsonObject) return patch
        val base = (target as? JsonObject)?.fields ?: LinkedHashMap()
        val out = LinkedHashMap(base)
        for ((k, v) in patch.fields) {
            if (v is JsonNull) {
                out.remove(k)
            } else {
                out[k] = mergePatch(out[k] ?: JsonNull, v)
            }
        }
        return JsonObject(out)
    }

    /** Structural diff as merge-patch; null in result means "delete this key". */
    fun diff(
        before: JsonValue,
        after: JsonValue,
    ): JsonValue? {
        if (before == after) return null
        if (before !is JsonObject || after !is JsonObject) return after
        val out = LinkedHashMap<String, JsonValue>()
        for (k in before.fields.keys + after.fields.keys) {
            val b = before.fields[k]
            val a = after.fields[k]
            when {
                a == null -> out[k] = JsonNull
                b == null -> out[k] = a
                else -> diff(b, a)?.let { out[k] = it }
            }
        }
        return if (out.isEmpty()) null else JsonObject(out)
    }

    fun deepCopy(v: JsonValue): JsonValue =
        when (v) {
            is JsonObject -> JsonObject(LinkedHashMap(v.fields.mapValues { deepCopy(it.value) }))
            is JsonArray -> JsonArray(v.items.map { deepCopy(it) })
            else -> v
        }

    fun canonical(v: JsonValue): String =
        when (v) {
            is JsonObject ->
                v.fields.entries
                    .sortedBy { it.key }
                    .joinToString(",", "{", "}") { JsonWriter.quote(it.key) + ":" + canonical(it.value) }
            is JsonArray -> v.items.joinToString(",", "[", "]") { canonical(it) }
            is JsonNumber -> v.asDouble()?.let { JsonNumber.of(it).raw } ?: v.raw
            else -> v.render()
        }

    fun fingerprint(v: JsonValue): String = ETags.sha256Hex(canonical(v))
}
