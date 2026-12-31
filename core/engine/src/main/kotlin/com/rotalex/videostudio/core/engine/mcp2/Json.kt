package com.rotalex.videostudio.core.engine.mcp2

/**
 * Minimal, deterministic JSON value model used by the MCP surface.
 *
 * The engine deliberately does not depend on a serialization library in this
 * package: tool arguments arrive as JSON from an AI client, must be validated
 * against a schema, fingerprinted for idempotency, redacted for audit, and
 * diffed for dry-run plans. A small value model with a canonical writer makes
 * all four operations exact and testable. The transport adapter (official MCP
 * Kotlin SDK, see docs/numero-94.md) converts its own JsonElement type to and
 * from [JsonValue] at the boundary; nothing inside this package sees it.
 */
sealed interface JsonValue {
    /** Canonical JSON text: sorted object keys, minimal escapes, no spaces. */
    fun canonical(): String

    /** Human-oriented JSON text with two-space indentation. */
    fun pretty(indent: Int = 0): String

    /** Structural size estimate used for payload budgets (bytes of canonical form). */
    fun byteSize(): Int = canonical().encodeToByteArray().size

    /** Depth of nesting; scalars are 0. Guards against hostile payloads. */
    fun depth(): Int

    /** Total node count, including this node. */
    fun nodeCount(): Int
}

data object JsonNull : JsonValue {
    override fun canonical(): String = "null"

    override fun pretty(indent: Int): String = "null"

    override fun depth(): Int = 0

    override fun nodeCount(): Int = 1

    override fun toString(): String = "null"
}

data class JsonBool(
    val value: Boolean,
) : JsonValue {
    override fun canonical(): String = if (value) "true" else "false"

    override fun pretty(indent: Int): String = canonical()

    override fun depth(): Int = 0

    override fun nodeCount(): Int = 1
}

/**
 * JSON number. Stored as [Double] plus the original lexeme when parsed, so
 * integers up to 2^53 round-trip exactly and canonical form is stable.
 * NaN and infinities are rejected: they are not JSON.
 */
class JsonNumber private constructor(
    val value: Double,
    private val lexeme: String?,
) : JsonValue {
    init {
        require(value.isFinite()) { "JSON numbers must be finite, got $value" }
    }

    fun isIntegral(): Boolean = value == kotlin.math.floor(value) && kotlin.math.abs(value) < 9.007199254740992E15

    fun toLongExact(): Long? = if (isIntegral()) value.toLong() else null

    fun toIntExact(): Int? {
        val l = toLongExact() ?: return null
        return if (l in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) l.toInt() else null
    }

    override fun canonical(): String {
        if (isIntegral()) return value.toLong().toString()
        // Shortest round-trip representation; strip a trailing ".0" defensively.
        var s = value.toString()
        if (s.endsWith(".0")) s = s.dropLast(2)
        return s
    }

    override fun pretty(indent: Int): String = canonical()

    override fun depth(): Int = 0

    override fun nodeCount(): Int = 1

    override fun equals(other: Any?): Boolean = other is JsonNumber && other.value == value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = canonical()

    companion object {
        fun of(value: Long): JsonNumber = JsonNumber(value.toDouble(), value.toString())

        fun of(value: Int): JsonNumber = JsonNumber(value.toDouble(), value.toString())

        fun of(value: Double): JsonNumber = JsonNumber(value, null)

        internal fun parsed(lexeme: String): JsonNumber {
            val v = lexeme.toDoubleOrNull() ?: throw JsonParseException("invalid number '$lexeme'", 0)
            return JsonNumber(v, lexeme)
        }
    }
}

data class JsonString(
    val value: String,
) : JsonValue {
    override fun canonical(): String = quote(value)

    override fun pretty(indent: Int): String = canonical()

    override fun depth(): Int = 0

    override fun nodeCount(): Int = 1

    companion object {
        /** JSON string quoting with the mandatory escapes; control chars as \uXXXX. */
        fun quote(s: String): String {
            val sb = StringBuilder(s.length + 2)
            sb.append('"')
            for (c in s) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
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
            return sb.toString()
        }
    }
}

data class JsonArray(
    val items: List<JsonValue>,
) : JsonValue {
    override fun canonical(): String = items.joinToString(",", "[", "]") { it.canonical() }

    override fun pretty(indent: Int): String {
        if (items.isEmpty()) return "[]"
        val pad = "  ".repeat(indent + 1)
        val closePad = "  ".repeat(indent)
        return items.joinToString(",\n", "[\n", "\n$closePad]") { pad + it.pretty(indent + 1) }
    }

    override fun depth(): Int = if (items.isEmpty()) 1 else 1 + items.maxOf { it.depth() }

    override fun nodeCount(): Int = 1 + items.sumOf { it.nodeCount() }

    operator fun get(index: Int): JsonValue? = items.getOrNull(index)

    val size: Int get() = items.size
}

data class JsonObject(
    val fields: Map<String, JsonValue>,
) : JsonValue {
    override fun canonical(): String =
        fields.entries
            .sortedBy { it.key }
            .joinToString(",", "{", "}") { "${JsonString.quote(it.key)}:${it.value.canonical()}" }

    override fun pretty(indent: Int): String {
        if (fields.isEmpty()) return "{}"
        val pad = "  ".repeat(indent + 1)
        val closePad = "  ".repeat(indent)
        return fields.entries
            .sortedBy { it.key }
            .joinToString(",\n", "{\n", "\n$closePad}") { "$pad${JsonString.quote(it.key)}: ${it.value.pretty(indent + 1)}" }
    }

    override fun depth(): Int = if (fields.isEmpty()) 1 else 1 + fields.values.maxOf { it.depth() }

    override fun nodeCount(): Int = 1 + fields.values.sumOf { it.nodeCount() }

    operator fun get(key: String): JsonValue? = fields[key]

    fun string(key: String): String? = (fields[key] as? JsonString)?.value

    fun bool(key: String): Boolean? = (fields[key] as? JsonBool)?.value

    fun number(key: String): Double? = (fields[key] as? JsonNumber)?.value

    fun long(key: String): Long? = (fields[key] as? JsonNumber)?.toLongExact()

    fun int(key: String): Int? = (fields[key] as? JsonNumber)?.toIntExact()

    fun obj(key: String): JsonObject? = fields[key] as? JsonObject

    fun arr(key: String): JsonArray? = fields[key] as? JsonArray

    fun stringList(key: String): List<String>? = arr(key)?.items?.map { (it as? JsonString)?.value ?: return null }

    fun with(
        key: String,
        value: JsonValue,
    ): JsonObject = JsonObject(fields + (key to value))

    fun without(key: String): JsonObject = JsonObject(fields - key)

    fun merge(other: JsonObject): JsonObject = JsonObject(fields + other.fields)

    companion object {
        val EMPTY = JsonObject(emptyMap())

        fun of(vararg pairs: Pair<String, JsonValue>): JsonObject = JsonObject(mapOf(*pairs))
    }
}

/** Convenience builders so call sites stay readable. */
fun jObj(vararg pairs: Pair<String, JsonValue>): JsonObject = JsonObject(mapOf(*pairs))

fun jArr(vararg items: JsonValue): JsonArray = JsonArray(items.toList())

fun jArr(items: List<JsonValue>): JsonArray = JsonArray(items)

fun jStr(value: String): JsonString = JsonString(value)

fun jNum(value: Long): JsonNumber = JsonNumber.of(value)

fun jNum(value: Int): JsonNumber = JsonNumber.of(value)

fun jNum(value: Double): JsonNumber = JsonNumber.of(value)

fun jBool(value: Boolean): JsonBool = JsonBool(value)

fun String?.toJson(): JsonValue = if (this == null) JsonNull else JsonString(this)

fun Boolean.toJson(): JsonBool = JsonBool(this)

fun Int.toJson(): JsonNumber = JsonNumber.of(this)

fun Long.toJson(): JsonNumber = JsonNumber.of(this)

fun Double.toJson(): JsonNumber = JsonNumber.of(this)

fun List<String>.toJsonArray(): JsonArray = JsonArray(map { JsonString(it) })

class JsonParseException(
    message: String,
    val position: Int,
) : Exception("$message (at offset $position)")

/**
 * Recursive-descent JSON parser (RFC 8259) with hard limits. MCP tool
 * arguments are untrusted input produced by a model; depth and node caps stop
 * stack exhaustion and memory blow-ups before validation even starts.
 */
object JsonParser {
    const val MAX_DEPTH = 64
    const val MAX_NODES = 100_000
    const val MAX_INPUT_CHARS = 4_000_000

    fun parse(text: String): JsonValue {
        if (text.length > MAX_INPUT_CHARS) {
            throw JsonParseException("input exceeds $MAX_INPUT_CHARS characters", MAX_INPUT_CHARS)
        }
        val cursor = Cursor(text)
        cursor.skipWhitespace()
        val value = cursor.readValue(0)
        cursor.skipWhitespace()
        if (!cursor.atEnd()) throw JsonParseException("trailing content after JSON value", cursor.pos)
        return value
    }

    /** Parse or return null; for best-effort paths such as log recovery. */
    fun parseOrNull(text: String): JsonValue? =
        try {
            parse(text)
        } catch (e: JsonParseException) {
            null
        }

    private class Cursor(
        private val text: String,
    ) {
        var pos: Int = 0
        private var nodes: Int = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\n' || text[pos] == '\r')) pos++
        }

        private fun peek(): Char = if (pos < text.length) text[pos] else throw JsonParseException("unexpected end of input", pos)

        private fun expect(literal: String) {
            if (!text.startsWith(literal, pos)) throw JsonParseException("expected '$literal'", pos)
            pos += literal.length
        }

        fun readValue(depth: Int): JsonValue {
            if (depth > MAX_DEPTH) throw JsonParseException("nesting deeper than $MAX_DEPTH", pos)
            if (++nodes > MAX_NODES) throw JsonParseException("more than $MAX_NODES nodes", pos)
            return when (val c = peek()) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> JsonString(readString())
                't' -> {
                    expect("true")
                    JsonBool(true)
                }
                'f' -> {
                    expect("false")
                    JsonBool(false)
                }
                'n' -> {
                    expect("null")
                    JsonNull
                }
                '-', in '0'..'9' -> readNumber()
                else -> throw JsonParseException("unexpected character '$c'", pos)
            }
        }

        private fun readObject(depth: Int): JsonObject {
            pos++ // '{'
            val fields = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return JsonObject(fields)
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw JsonParseException("object key must be a string", pos)
                val key = readString()
                skipWhitespace()
                if (peek() != ':') throw JsonParseException("expected ':' after object key", pos)
                pos++
                skipWhitespace()
                val value = readValue(depth + 1)
                if (fields.put(key, value) != null) {
                    throw JsonParseException("duplicate object key '$key'", pos)
                }
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonObject(fields)
                    }
                    else -> throw JsonParseException("expected ',' or '}' in object", pos)
                }
            }
        }

        private fun readArray(depth: Int): JsonArray {
            pos++ // '['
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return JsonArray(items)
            }
            while (true) {
                skipWhitespace()
                items.add(readValue(depth + 1))
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonArray(items)
                    }
                    else -> throw JsonParseException("expected ',' or ']' in array", pos)
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (pos >= text.length) throw JsonParseException("unterminated string", pos)
                val c = text[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= text.length) throw JsonParseException("unterminated escape", pos)
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(readUnicodeEscape())
                            else -> throw JsonParseException("invalid escape '\\$e'", pos - 1)
                        }
                    }
                    else -> {
                        if (c.code < 0x20) throw JsonParseException("unescaped control character in string", pos - 1)
                        sb.append(c)
                    }
                }
            }
        }

        private fun readUnicodeEscape(): String {
            val first = readHex4()
            // Combine a surrogate pair when present; lone surrogates pass through
            // as-is because rejecting them would break round-tripping real-world text.
            if (first in 0xD800..0xDBFF && pos + 1 < text.length && text[pos] == '\\' && text[pos + 1] == 'u') {
                val saved = pos
                pos += 2
                val second = readHex4()
                if (second in 0xDC00..0xDFFF) {
                    val codePoint = 0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00)
                    return String(Character.toChars(codePoint))
                }
                pos = saved
            }
            return first.toChar().toString()
        }

        private fun readHex4(): Int {
            if (pos + 4 > text.length) throw JsonParseException("truncated \\u escape", pos)
            var value = 0
            repeat(4) {
                val digit =
                    text[pos++].digitToIntOrNull(16)
                        ?: throw JsonParseException("invalid hex digit in \\u escape", pos - 1)
                value = value * 16 + digit
            }
            return value
        }

        private fun readNumber(): JsonNumber {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= text.length) throw JsonParseException("truncated number", pos)
            when (text[pos]) {
                '0' -> pos++
                in '1'..'9' -> while (pos < text.length && text[pos].isDigit()) pos++
                else -> throw JsonParseException("invalid number", pos)
            }
            if (pos < text.length && text[pos] == '.') {
                pos++
                if (pos >= text.length || !text[pos].isDigit()) throw JsonParseException("digits required after decimal point", pos)
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= text.length || !text[pos].isDigit()) throw JsonParseException("digits required in exponent", pos)
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            return JsonNumber.parsed(text.substring(start, pos))
        }
    }
}

/** JSON Pointer (RFC 6901) resolution and mutation helpers. */
object JsonPointer {
    fun parse(pointer: String): List<String> {
        if (pointer.isEmpty()) return emptyList()
        require(pointer.startsWith("/")) { "JSON pointer must be empty or start with '/': $pointer" }
        return pointer.substring(1).split("/").map { it.replace("~1", "/").replace("~0", "~") }
    }

    fun format(segments: List<String>): String = segments.joinToString("") { "/" + it.replace("~", "~0").replace("/", "~1") }

    fun resolve(
        root: JsonValue,
        pointer: String,
    ): JsonValue? {
        var current: JsonValue = root
        for (segment in parse(pointer)) {
            current =
                when (current) {
                    is JsonObject -> current.fields[segment] ?: return null
                    is JsonArray -> {
                        val index = segment.toIntOrNull() ?: return null
                        current.items.getOrNull(index) ?: return null
                    }
                    else -> return null
                }
        }
        return current
    }

    /** Returns a copy of [root] with [value] set at [pointer]; creates intermediate objects. */
    fun set(
        root: JsonValue,
        pointer: String,
        value: JsonValue,
    ): JsonValue {
        val segments = parse(pointer)
        if (segments.isEmpty()) return value
        return setAt(root, segments, 0, value)
    }

    private fun setAt(
        current: JsonValue,
        segments: List<String>,
        index: Int,
        value: JsonValue,
    ): JsonValue {
        val segment = segments[index]
        val last = index == segments.lastIndex
        return when (current) {
            is JsonObject -> {
                val child = current.fields[segment] ?: JsonObject.EMPTY
                current.with(segment, if (last) value else setAt(child, segments, index + 1, value))
            }
            is JsonArray -> {
                val i =
                    segment.toIntOrNull()
                        ?: throw IllegalArgumentException("array index expected in pointer, got '$segment'")
                require(i in 0..current.items.size) { "array index $i out of bounds" }
                val items = current.items.toMutableList()
                if (i == items.size) {
                    items.add(if (last) value else setAt(JsonObject.EMPTY, segments, index + 1, value))
                } else {
                    items[i] = if (last) value else setAt(items[i], segments, index + 1, value)
                }
                JsonArray(items)
            }
            else -> {
                // Scalar replaced by an object so the path can exist.
                val child = JsonObject.EMPTY
                JsonObject(mapOf(segment to if (last) value else setAt(child, segments, index + 1, value)))
            }
        }
    }

    fun remove(
        root: JsonValue,
        pointer: String,
    ): JsonValue {
        val segments = parse(pointer)
        if (segments.isEmpty()) return JsonNull
        return removeAt(root, segments, 0)
    }

    private fun removeAt(
        current: JsonValue,
        segments: List<String>,
        index: Int,
    ): JsonValue {
        val segment = segments[index]
        val last = index == segments.lastIndex
        return when (current) {
            is JsonObject -> {
                val child = current.fields[segment] ?: return current
                if (last) {
                    current.without(segment)
                } else {
                    current.with(segment, removeAt(child, segments, index + 1))
                }
            }
            is JsonArray -> {
                val i = segment.toIntOrNull() ?: return current
                if (i !in current.items.indices) return current
                val items = current.items.toMutableList()
                if (last) items.removeAt(i) else items[i] = removeAt(items[i], segments, index + 1)
                JsonArray(items)
            }
            else -> current
        }
    }
}

/** One structural difference between two JSON values, addressed by JSON pointer. */
data class JsonChange(
    val pointer: String,
    val kind: Kind,
    val before: JsonValue?,
    val after: JsonValue?,
) {
    enum class Kind { ADDED, REMOVED, CHANGED }

    fun describe(): String =
        when (kind) {
            Kind.ADDED -> "+ $pointer = ${after?.canonical()}"
            Kind.REMOVED -> "- $pointer (was ${before?.canonical()})"
            Kind.CHANGED -> "~ $pointer: ${before?.canonical()} -> ${after?.canonical()}"
        }
}

object JsonDiff {
    /** Structural diff; arrays are compared element-wise (index-addressed). */
    fun diff(
        before: JsonValue,
        after: JsonValue,
        pointer: String = "",
    ): List<JsonChange> {
        if (before == after) return emptyList()
        return when {
            before is JsonObject && after is JsonObject -> {
                val out = ArrayList<JsonChange>()
                for (key in (before.fields.keys + after.fields.keys).sorted()) {
                    val childPointer = pointer + JsonPointer.format(listOf(key))
                    val b = before.fields[key]
                    val a = after.fields[key]
                    when {
                        b == null && a != null -> out.add(JsonChange(childPointer, JsonChange.Kind.ADDED, null, a))
                        b != null && a == null -> out.add(JsonChange(childPointer, JsonChange.Kind.REMOVED, b, null))
                        b != null && a != null -> out.addAll(diff(b, a, childPointer))
                    }
                }
                out
            }
            before is JsonArray && after is JsonArray -> {
                val out = ArrayList<JsonChange>()
                val max = maxOf(before.items.size, after.items.size)
                for (i in 0 until max) {
                    val childPointer = "$pointer/$i"
                    val b = before.items.getOrNull(i)
                    val a = after.items.getOrNull(i)
                    when {
                        b == null && a != null -> out.add(JsonChange(childPointer, JsonChange.Kind.ADDED, null, a))
                        b != null && a == null -> out.add(JsonChange(childPointer, JsonChange.Kind.REMOVED, b, null))
                        b != null && a != null -> out.addAll(diff(b, a, childPointer))
                    }
                }
                out
            }
            else -> listOf(JsonChange(pointer, JsonChange.Kind.CHANGED, before, after))
        }
    }

    /** RFC 7386 JSON Merge Patch: null deletes, objects merge recursively. */
    fun mergePatch(
        target: JsonValue,
        patch: JsonValue,
    ): JsonValue {
        if (patch !is JsonObject) return patch
        val base = (target as? JsonObject)?.fields?.toMutableMap() ?: mutableMapOf()
        for ((key, patchValue) in patch.fields) {
            if (patchValue == JsonNull) {
                base.remove(key)
            } else {
                base[key] = mergePatch(base[key] ?: JsonNull, patchValue)
            }
        }
        return JsonObject(base)
    }

    /** Builds a merge patch that turns [before] into [after] (best effort, exact for objects). */
    fun makeMergePatch(
        before: JsonValue,
        after: JsonValue,
    ): JsonValue {
        if (before == after) return JsonObject.EMPTY
        if (before !is JsonObject || after !is JsonObject) return after
        val patch = LinkedHashMap<String, JsonValue>()
        for (key in before.fields.keys - after.fields.keys) patch[key] = JsonNull
        for ((key, afterValue) in after.fields) {
            val beforeValue = before.fields[key]
            if (beforeValue == null) {
                patch[key] = afterValue
            } else if (beforeValue != afterValue) {
                patch[key] = makeMergePatch(beforeValue, afterValue)
            }
        }
        return JsonObject(patch)
    }
}

/** Pure-Kotlin SHA-256 (FIPS 180-4) so fingerprints need no platform crypto. */
object Sha256 {
    private val K =
        intArrayOf(
            0x428a2f98,
            0x71374491,
            0xb5c0fbcf.toInt(),
            0xe9b5dba5.toInt(),
            0x3956c25b,
            0x59f111f1,
            0x923f82a4.toInt(),
            0xab1c5ed5.toInt(),
            0xd807aa98.toInt(),
            0x12835b01,
            0x243185be,
            0x550c7dc3,
            0x72be5d74,
            0x80deb1fe.toInt(),
            0x9bdc06a7.toInt(),
            0xc19bf174.toInt(),
            0xe49b69c1.toInt(),
            0xefbe4786.toInt(),
            0x0fc19dc6,
            0x240ca1cc,
            0x2de92c6f,
            0x4a7484aa,
            0x5cb0a9dc,
            0x76f988da,
            0x983e5152.toInt(),
            0xa831c66d.toInt(),
            0xb00327c8.toInt(),
            0xbf597fc7.toInt(),
            0xc6e00bf3.toInt(),
            0xd5a79147.toInt(),
            0x06ca6351,
            0x14292967,
            0x27b70a85,
            0x2e1b2138,
            0x4d2c6dfc,
            0x53380d13,
            0x650a7354,
            0x766a0abb,
            0x81c2c92e.toInt(),
            0x92722c85.toInt(),
            0xa2bfe8a1.toInt(),
            0xa81a664b.toInt(),
            0xc24b8b70.toInt(),
            0xc76c51a3.toInt(),
            0xd192e819.toInt(),
            0xd6990624.toInt(),
            0xf40e3585.toInt(),
            0x106aa070,
            0x19a4c116,
            0x1e376c08,
            0x2748774c,
            0x34b0bcb5,
            0x391c0cb3,
            0x4ed8aa4a,
            0x5b9cca4f,
            0x682e6ff3,
            0x748f82ee,
            0x78a5636f,
            0x84c87814.toInt(),
            0x8cc70208.toInt(),
            0x90befffa.toInt(),
            0xa4506ceb.toInt(),
            0xbef9a3f7.toInt(),
            0xc67178f2.toInt(),
        )

    fun hash(data: ByteArray): ByteArray {
        var h0 = 0x6a09e667
        var h1 = 0xbb67ae85.toInt()
        var h2 = 0x3c6ef372
        var h3 = 0xa54ff53a.toInt()
        var h4 = 0x510e527f
        var h5 = 0x9b05688c.toInt()
        var h6 = 0x1f83d9ab
        var h7 = 0x5be0cd19
        val bitLength = data.size.toLong() * 8
        val paddedSize = ((data.size + 9 + 63) / 64) * 64
        val padded = ByteArray(paddedSize)
        data.copyInto(padded)
        padded[data.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[paddedSize - 1 - i] = (bitLength ushr (8 * i)).toByte()
        }
        val w = IntArray(64)
        var offset = 0
        while (offset < paddedSize) {
            for (i in 0 until 16) {
                val j = offset + i * 4
                w[i] = ((padded[j].toInt() and 0xff) shl 24) or ((padded[j + 1].toInt() and 0xff) shl 16) or
                    ((padded[j + 2].toInt() and 0xff) shl 8) or (padded[j + 3].toInt() and 0xff)
            }
            for (i in 16 until 64) {
                val s0 = rotr(w[i - 15], 7) xor rotr(w[i - 15], 18) xor (w[i - 15] ushr 3)
                val s1 = rotr(w[i - 2], 17) xor rotr(w[i - 2], 19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7
            for (i in 0 until 64) {
                val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = h + s1 + ch + K[i] + w[i]
                val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = s0 + maj
                h = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }
            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
            offset += 64
        }
        val out = ByteArray(32)
        val words = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        for (i in words.indices) {
            out[i * 4] = (words[i] ushr 24).toByte()
            out[i * 4 + 1] = (words[i] ushr 16).toByte()
            out[i * 4 + 2] = (words[i] ushr 8).toByte()
            out[i * 4 + 3] = words[i].toByte()
        }
        return out
    }

    private fun rotr(
        x: Int,
        n: Int,
    ): Int = (x ushr n) or (x shl (32 - n))

    fun hex(data: ByteArray): String = hash(data).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    fun hex(text: String): String = hex(text.encodeToByteArray())

    /** Short stable fingerprint of a JSON value, for idempotency and audit chains. */
    fun fingerprint(value: JsonValue): String = hex(value.canonical())

    fun shortFingerprint(
        value: JsonValue,
        chars: Int = 16,
    ): String = fingerprint(value).take(chars)
}

/** Deterministic seeded RNG (SplitMix64) for ids and test data; never wall-clock based. */
class SeededRng(
    seed: Long,
) {
    private var state: Long = seed

    fun nextLong(): Long {
        state += -7046029254386353131L // 0x9E3779B97F4A7C15
        var z = state
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        return ((nextLong() ushr 1) % bound).toInt()
    }

    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    fun nextHex(chars: Int): String {
        val sb = StringBuilder(chars)
        while (sb.length < chars) sb.append(nextLong().toULong().toString(16).padStart(16, '0'))
        return sb.substring(0, chars)
    }

    fun <T> pick(items: List<T>): T {
        require(items.isNotEmpty()) { "cannot pick from an empty list" }
        return items[nextInt(items.size)]
    }

    fun <T> shuffled(items: List<T>): List<T> {
        val copy = items.toMutableList()
        for (i in copy.lastIndex downTo 1) {
            val j = nextInt(i + 1)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        return copy
    }
}
