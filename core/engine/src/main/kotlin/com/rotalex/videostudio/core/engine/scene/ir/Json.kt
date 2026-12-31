package com.rotalex.videostudio.core.engine.scene.ir

/**
 * JSON propio (RFC 8259), sin dependencias: parser estricto + escritor.
 *
 * Decisiones:
 *  - Números como Double + texto original: el IR solo necesita doubles y
 *    enteros chicos; guardar el lexema permite detectar enteros exactos.
 *  - Objetos con orden de inserción preservado al leer; el escritor
 *    canónico ordena claves (salida estable para diff/hash de documento).
 *  - Errores con posición (índice + línea/columna) para diagnósticos.
 *  - Rechaza duplicados de clave, NaN/Infinity, comas colgantes y
 *    caracteres de control sin escapar: documentos del motor, no web.
 *  - Profundidad máxima configurable (protección ante documentos hostiles).
 */

sealed interface JsonValue {
    fun canonical(): String = JsonWriter.write(this, canonical = true)

    data object Null : JsonValue

    data class Bool(
        val value: Boolean,
    ) : JsonValue

    data class Num(
        val value: Double,
        val lexeme: String = Value.fmt(value),
    ) : JsonValue {
        val isIntegral: Boolean get() =
            value.isFinite() &&
                value == kotlin.math.floor(value) &&
                value >= Int.MIN_VALUE.toDouble() &&
                value <= Int.MAX_VALUE.toDouble()

        fun asInt(): Int? = if (isIntegral) value.toInt() else null

        fun asLong(): Long? = if (value.isFinite() && value == kotlin.math.floor(value)) value.toLong() else null
    }

    data class Str(
        val value: String,
    ) : JsonValue

    data class Arr(
        val items: List<JsonValue>,
    ) : JsonValue

    data class Obj(
        val fields: Map<String, JsonValue>,
    ) : JsonValue {
        operator fun get(key: String): JsonValue? = fields[key]

        fun has(key: String): Boolean = key in fields

        fun keys(): Set<String> = fields.keys
    }

    companion object {
        fun obj(vararg pairs: Pair<String, JsonValue>): Obj = Obj(linkedMapOf(*pairs))

        fun arr(items: Iterable<JsonValue>): Arr = Arr(items.toList())

        fun str(s: String): Str = Str(s)

        fun num(x: Double): Num = Num(x)

        fun num(x: Int): Num = Num(x.toDouble(), x.toString())

        fun bool(b: Boolean): Bool = Bool(b)
    }
}

class JsonParseException(
    message: String,
    val position: Int,
    val line: Int,
    val column: Int,
) : IllegalArgumentException("$message (línea $line, columna $column)")

object JsonParser {
    const val DEFAULT_MAX_DEPTH = 256

    fun parse(
        text: String,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): JsonValue {
        val p = Parser(text, maxDepth)
        p.skipWs()
        val v = p.parseValue(0)
        p.skipWs()
        if (!p.atEnd()) p.fail("contenido extra tras el valor raíz")
        return v
    }

    /** Parsea sin lanzar: devuelve valor o diagnóstico listo para el bag. */
    fun parseOrDiagnostic(
        text: String,
        bag: DiagnosticBag,
    ): JsonValue? =
        try {
            parse(text)
        } catch (e: JsonParseException) {
            bag.error(
                DiagnosticCode.JSON_PARSE,
                e.message ?: "JSON inválido",
                position = e.position,
            )
            null
        }

    private class Parser(
        private val src: String,
        private val maxDepth: Int,
    ) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= src.length

        fun fail(
            message: String,
            at: Int = pos,
        ): Nothing {
            var line = 1
            var col = 1
            for (i in 0 until minOf(at, src.length)) {
                if (src[i] == '\n') {
                    line++
                    col = 1
                } else {
                    col++
                }
            }
            throw JsonParseException(message, at, line, col)
        }

        fun skipWs() {
            while (pos < src.length && src[pos] in " \t\n\r") pos++
        }

        fun parseValue(depth: Int): JsonValue {
            if (depth > maxDepth) fail("profundidad máxima superada ($maxDepth)")
            if (atEnd()) fail("fin inesperado, se esperaba un valor")
            return when (val c = src[pos]) {
                '{' -> parseObj(depth)
                '[' -> parseArr(depth)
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
                '-', in '0'..'9' -> parseNum()
                else -> fail("carácter inesperado: '$c'")
            }
        }

        private fun expectLiteral(lit: String) {
            if (!src.startsWith(lit, pos)) fail("literal inválido, se esperaba '$lit'")
            pos += lit.length
        }

        private fun parseObj(depth: Int): JsonValue.Obj {
            pos++ // {
            val fields = LinkedHashMap<String, JsonValue>()
            skipWs()
            if (!atEnd() && src[pos] == '}') {
                pos++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWs()
                if (atEnd() || src[pos] != '"') fail("se esperaba clave string en objeto")
                val keyPos = pos
                val key = parseString()
                if (key in fields) fail("clave duplicada: '$key'", keyPos)
                skipWs()
                if (atEnd() || src[pos] != ':') fail("se esperaba ':' tras la clave '$key'")
                pos++
                skipWs()
                fields[key] = parseValue(depth + 1)
                skipWs()
                if (atEnd()) fail("objeto sin cerrar")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(fields)
                    }
                    else -> fail("se esperaba ',' o '}' en objeto")
                }
            }
        }

        private fun parseArr(depth: Int): JsonValue.Arr {
            pos++ // [
            val items = mutableListOf<JsonValue>()
            skipWs()
            if (!atEnd() && src[pos] == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                skipWs()
                items += parseValue(depth + 1)
                skipWs()
                if (atEnd()) fail("arreglo sin cerrar")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> fail("se esperaba ',' o ']' en arreglo")
                }
            }
        }

        private fun parseString(): String {
            // src[pos] == '"'
            pos++
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("string sin cerrar")
                val c = src[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (atEnd()) fail("escape incompleto")
                        when (val e = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(parseUnicodeEscape())
                            else -> fail("escape inválido: '\\$e'", pos - 2)
                        }
                    }
                    c < ' ' -> fail("carácter de control sin escapar en string", pos - 1)
                    else -> sb.append(c)
                }
            }
        }

        private fun parseUnicodeEscape(): String {
            val first = readHex4()
            if (first in 0xD800..0xDBFF) {
                // Posible par sustituto: exige \uDC00-\uDFFF a continuación.
                if (pos + 1 < src.length && src[pos] == '\\' && src[pos + 1] == 'u') {
                    val save = pos
                    pos += 2
                    val second = readHex4()
                    if (second in 0xDC00..0xDFFF) {
                        val cp = 0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00)
                        return String(Character.toChars(cp))
                    }
                    pos = save
                }
                fail("sustituto alto sin su par bajo")
            }
            if (first in 0xDC00..0xDFFF) fail("sustituto bajo suelto")
            return first.toChar().toString()
        }

        private fun readHex4(): Int {
            if (pos + 4 > src.length) fail("escape \\u incompleto")
            var v = 0
            repeat(4) {
                val c = src[pos++]
                val d =
                    when (c) {
                        in '0'..'9' -> c - '0'
                        in 'a'..'f' -> c - 'a' + 10
                        in 'A'..'F' -> c - 'A' + 10
                        else -> fail("dígito hex inválido: '$c'", pos - 1)
                    }
                v = v * 16 + d
            }
            return v
        }

        private fun parseNum(): JsonValue.Num {
            val start = pos
            if (src[pos] == '-') pos++
            if (atEnd()) fail("número incompleto", start)
            when {
                src[pos] == '0' -> pos++
                src[pos] in '1'..'9' -> while (!atEnd() && src[pos].isDigit()) pos++
                else -> fail("número inválido", start)
            }
            if (!atEnd() && src[pos] == '.') {
                pos++
                if (atEnd() || !src[pos].isDigit()) fail("se esperaban dígitos tras '.'")
                while (!atEnd() && src[pos].isDigit()) pos++
            }
            if (!atEnd() && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (!atEnd() && (src[pos] == '+' || src[pos] == '-')) pos++
                if (atEnd() || !src[pos].isDigit()) fail("se esperaban dígitos en el exponente")
                while (!atEnd() && src[pos].isDigit()) pos++
            }
            val lexeme = src.substring(start, pos)
            val value = lexeme.toDoubleOrNull() ?: fail("número inválido: '$lexeme'", start)
            if (!value.isFinite()) fail("número fuera de rango: '$lexeme'", start)
            return JsonValue.Num(value, lexeme)
        }
    }
}

object JsonWriter {
    /**
     * Escribe JSON. [canonical]: claves ordenadas y sin espacios (estable
     * para hash/diff). [indent]: pretty-print con esa sangría por nivel.
     */
    fun write(
        value: JsonValue,
        canonical: Boolean = false,
        indent: String? = null,
    ): String {
        val sb = StringBuilder()
        writeInto(sb, value, canonical, indent, 0)
        return sb.toString()
    }

    private fun writeInto(
        sb: StringBuilder,
        value: JsonValue,
        canonical: Boolean,
        indent: String?,
        depth: Int,
    ) {
        when (value) {
            JsonValue.Null -> sb.append("null")
            is JsonValue.Bool -> sb.append(if (value.value) "true" else "false")
            is JsonValue.Num -> {
                require(value.value.isFinite()) { "JSON no admite NaN/Infinity" }
                sb.append(formatNum(value))
            }
            is JsonValue.Str -> writeString(sb, value.value)
            is JsonValue.Arr -> {
                if (value.items.isEmpty()) {
                    sb.append("[]")
                    return
                }
                sb.append('[')
                value.items.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    newline(sb, indent, depth + 1)
                    writeInto(sb, item, canonical, indent, depth + 1)
                }
                newline(sb, indent, depth)
                sb.append(']')
            }
            is JsonValue.Obj -> {
                if (value.fields.isEmpty()) {
                    sb.append("{}")
                    return
                }
                val entries =
                    if (canonical) {
                        value.fields.entries.sortedBy { it.key }
                    } else {
                        value.fields.entries.toList()
                    }
                sb.append('{')
                entries.forEachIndexed { i, (k, v) ->
                    if (i > 0) sb.append(',')
                    newline(sb, indent, depth + 1)
                    writeString(sb, k)
                    sb.append(if (indent != null) ": " else ":")
                    writeInto(sb, v, canonical, indent, depth + 1)
                }
                newline(sb, indent, depth)
                sb.append('}')
            }
        }
    }

    private fun newline(
        sb: StringBuilder,
        indent: String?,
        depth: Int,
    ) {
        if (indent != null) {
            sb.append('\n')
            repeat(depth) { sb.append(indent) }
        }
    }

    /** Enteros sin ".0"; el resto con formato exacto round-trip. */
    fun formatNum(num: JsonValue.Num): String {
        val v = num.value
        return if (num.isIntegral) v.toLong().toString() else Value.fmt(v)
    }

    fun writeString(
        sb: StringBuilder,
        s: String,
    ) {
        sb.append('"')
        for (c in s) {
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
                        sb.append("\\u%04x".format(c.code))
                    } else {
                        sb.append(c)
                    }
            }
        }
        sb.append('"')
    }
}
