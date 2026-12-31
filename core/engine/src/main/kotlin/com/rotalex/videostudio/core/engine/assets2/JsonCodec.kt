package com.rotalex.videostudio.core.engine.assets2

/**
 * Minimal deterministic JSON reader/writer plus the asset snapshot codec.
 *
 * Written from scratch on purpose: the compiled package must stay free of
 * external dependencies (see docs/numero-104.md for the library research and
 * the adapter seam where kotlinx-serialization would plug in).
 *
 * Parsed values use plain Kotlin types: `Map<String, Any?>`,
 * `List<Any?>`, `String`, `Double`, `Boolean`, `null`. Integral numbers that
 * fit in a Long are returned as Long so timestamps survive round-trips.
 */
object MiniJson {
    class ParseException(
        message: String,
        val position: Int,
    ) : Exception("$message at position $position")

    fun parse(text: String): Any? {
        val parser = Parser(text)
        parser.skipWhitespace()
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.atEnd()) throw ParseException("trailing characters", parser.pos)
        return value
    }

    fun parseOrNull(text: String): Any? =
        try {
            parse(text)
        } catch (e: ParseException) {
            null
        }

    /** Deterministic writer: object keys sorted, no insignificant spaces. */
    fun write(value: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, value)
        return sb.toString()
    }

    /** Pretty writer with two-space indent, keys sorted. */
    fun writePretty(
        value: Any?,
        indent: String = "  ",
    ): String {
        val sb = StringBuilder()
        writePrettyValue(sb, value, indent, 0)
        return sb.toString()
    }

    private fun writeValue(
        sb: StringBuilder,
        value: Any?,
    ) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is String -> writeString(sb, value)
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Double -> writeDouble(sb, value)
            is Float -> writeDouble(sb, value.toDouble())
            is Map<*, *> -> {
                sb.append('{')
                val entries = value.entries.sortedBy { it.key.toString() }
                for ((index, entry) in entries.withIndex()) {
                    if (index > 0) sb.append(',')
                    writeString(sb, entry.key.toString())
                    sb.append(':')
                    writeValue(sb, entry.value)
                }
                sb.append('}')
            }
            is Collection<*> -> {
                sb.append('[')
                for ((index, item) in value.withIndex()) {
                    if (index > 0) sb.append(',')
                    writeValue(sb, item)
                }
                sb.append(']')
            }
            is Array<*> -> writeValue(sb, value.toList())
            else -> writeString(sb, value.toString())
        }
    }

    private fun writePrettyValue(
        sb: StringBuilder,
        value: Any?,
        indent: String,
        depth: Int,
    ) {
        when (value) {
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append("{\n")
                val entries = value.entries.sortedBy { it.key.toString() }
                for ((index, entry) in entries.withIndex()) {
                    sb.append(indent.repeat(depth + 1))
                    writeString(sb, entry.key.toString())
                    sb.append(": ")
                    writePrettyValue(sb, entry.value, indent, depth + 1)
                    if (index < entries.size - 1) sb.append(',')
                    sb.append('\n')
                }
                sb.append(indent.repeat(depth)).append('}')
            }
            is Collection<*> -> {
                if (value.isEmpty()) {
                    sb.append("[]")
                    return
                }
                val scalarOnly = value.all { it == null || it is String || it is Number || it is Boolean }
                if (scalarOnly) {
                    writeValue(sb, value)
                    return
                }
                sb.append("[\n")
                val list = value.toList()
                for ((index, item) in list.withIndex()) {
                    sb.append(indent.repeat(depth + 1))
                    writePrettyValue(sb, item, indent, depth + 1)
                    if (index < list.size - 1) sb.append(',')
                    sb.append('\n')
                }
                sb.append(indent.repeat(depth)).append(']')
            }
            else -> writeValue(sb, value)
        }
    }

    private fun writeDouble(
        sb: StringBuilder,
        value: Double,
    ) {
        require(value.isFinite()) { "cannot write non-finite number to JSON" }
        if (value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15) {
            sb.append(value.toLong().toString())
        } else {
            sb.append(value.toString())
        }
    }

    private fun writeString(
        sb: StringBuilder,
        text: String,
    ) {
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u")
                        sb.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(
        private val text: String,
    ) {
        var pos: Int = 0
            private set

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\n\r") pos++
        }

        private fun fail(message: String): Nothing = throw ParseException(message, pos)

        private fun peek(): Char = if (pos < text.length) text[pos] else fail("unexpected end of input")

        fun parseValue(): Any? {
            skipWhitespace()
            return when (val ch = peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> fail("unexpected character '$ch'")
            }
        }

        private fun parseLiteral(
            word: String,
            value: Any?,
        ): Any? {
            if (!text.startsWith(word, pos)) fail("invalid literal")
            pos += word.length
            return value
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // {
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("expected object key")
                val key = parseString()
                skipWhitespace()
                if (peek() != ':') fail("expected ':'")
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // [
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (pos >= text.length) fail("unterminated string")
                val ch = text[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= text.length) fail("unterminated escape")
                        when (val esc = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(parseUnicodeEscape())
                            else -> fail("invalid escape '\\$esc'")
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) fail("control character in string")
                        sb.append(ch)
                    }
                }
            }
        }

        private fun parseUnicodeEscape(): String {
            val first = parseHex4()
            // Surrogate pair: high surrogate followed by \uDC00-\uDFFF.
            if (first in 0xD800..0xDBFF &&
                pos + 1 < text.length &&
                text[pos] == '\\' &&
                text[pos + 1] == 'u'
            ) {
                val saved = pos
                pos += 2
                val second = parseHex4()
                if (second in 0xDC00..0xDFFF) {
                    val codePoint = 0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00)
                    return String(Character.toChars(codePoint))
                }
                pos = saved
            }
            return first.toChar().toString()
        }

        private fun parseHex4(): Int {
            if (pos + 4 > text.length) fail("short unicode escape")
            var value = 0
            repeat(4) {
                val digit = Character.digit(text[pos++], 16)
                if (digit < 0) fail("invalid hex digit")
                value = value * 16 + digit
            }
            return value
        }

        private fun parseNumber(): Any {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= text.length) fail("invalid number")
            if (text[pos] == '0') {
                pos++
            } else {
                if (!text[pos].isDigit()) fail("invalid number")
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            var isDouble = false
            if (pos < text.length && text[pos] == '.') {
                isDouble = true
                pos++
                if (pos >= text.length || !text[pos].isDigit()) fail("invalid fraction")
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                isDouble = true
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= text.length || !text[pos].isDigit()) fail("invalid exponent")
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            val raw = text.substring(start, pos)
            return if (isDouble) {
                raw.toDoubleOrNull() ?: fail("invalid number '$raw'")
            } else {
                raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: fail("invalid number '$raw'")
            }
        }
    }
}

/** Typed accessors over parsed JSON objects, tolerant of Long/Double. */
@Suppress("UNCHECKED_CAST")
fun Any?.asJsonObject(): Map<String, Any?>? = this as? Map<String, Any?>

fun Map<String, Any?>.jsonString(key: String): String? = this[key] as? String

fun Map<String, Any?>.jsonLong(key: String): Long? =
    when (val v = this[key]) {
        is Long -> v
        is Int -> v.toLong()
        is Double -> v.toLong()
        is String -> v.toLongOrNull()
        else -> null
    }

fun Map<String, Any?>.jsonDouble(key: String): Double? =
    when (val v = this[key]) {
        is Double -> v
        is Long -> v.toDouble()
        is Int -> v.toDouble()
        is String -> v.toDoubleOrNull()
        else -> null
    }

fun Map<String, Any?>.jsonBoolean(key: String): Boolean? = this[key] as? Boolean

fun Map<String, Any?>.jsonStringList(key: String): List<String> = (this[key] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()

fun Map<String, Any?>.jsonObjectList(key: String): List<Map<String, Any?>> =
    (this[key] as? List<*>)?.mapNotNull { it.asJsonObject() } ?: emptyList()

/**
 * Snapshot codec: catalog <-> deterministic JSON document with a schema
 * version and a SHA-256 checksum over the payload, so a corrupted export is
 * detected before it replaces live data.
 */
object AssetSnapshotCodec {
    const val SCHEMA_VERSION: Int = 1

    fun assetToJson(asset: AssetRecord): Map<String, Any?> =
        linkedMapOf(
            "id" to asset.id.value,
            "accountId" to asset.accountId,
            "name" to asset.name,
            "kind" to asset.kind.name,
            "mime" to asset.mime.toString(),
            "sizeBytes" to asset.sizeBytes,
            "hash" to asset.hash.hex,
            "status" to asset.status.name,
            "source" to asset.source.name,
            "visibility" to asset.visibility.name,
            "role" to asset.role.name,
            "parentId" to asset.parentId?.value,
            "ownerId" to asset.ownerId,
            "description" to asset.description,
            "tags" to asset.tags.sorted(),
            "collectionIds" to asset.collectionIds.map { it.value }.sorted(),
            "projectIds" to asset.projectIds.sorted(),
            "licenseId" to asset.licenseId?.value,
            "durationMs" to asset.durationMs,
            "width" to asset.dimensions?.width,
            "height" to asset.dimensions?.height,
            "createdAtMs" to asset.createdAtMs,
            "updatedAtMs" to asset.updatedAtMs,
            "lastAccessedAtMs" to asset.lastAccessedAtMs,
            "accessCount" to asset.accessCount,
            "pinned" to asset.pinned,
            "legalHold" to asset.legalHold,
            "metadata" to asset.metadata,
            "version" to asset.version,
        )

    fun assetFromJson(json: Map<String, Any?>): AssetResult<AssetRecord> {
        fun missing(field: String): AssetResult<AssetRecord> =
            AssetResult.err(AssetErrorCode.PARSE_ERROR, "missing or invalid field '$field'")

        val id = json.jsonString("id")?.takeIf { AssetId.isValid(it) } ?: return missing("id")
        val accountId = json.jsonString("accountId") ?: return missing("accountId")
        val name = json.jsonString("name") ?: return missing("name")
        val kind =
            json.jsonString("kind")?.let {
                runCatching { MediaKind.valueOf(it) }.getOrNull()
            } ?: return missing("kind")
        val mime = json.jsonString("mime")?.let { MimeType.parse(it) } ?: return missing("mime")
        val sizeBytes = json.jsonLong("sizeBytes") ?: return missing("sizeBytes")
        val hash =
            json
                .jsonString("hash")
                ?.takeIf { ContentHash.isValid(it) }
                ?.let { ContentHash(it) } ?: return missing("hash")
        val createdAtMs = json.jsonLong("createdAtMs") ?: return missing("createdAtMs")
        val width = json.jsonLong("width")?.toInt()
        val height = json.jsonLong("height")?.toInt()
        val dimensions =
            if (width != null && height != null && width > 0 && height > 0) {
                Dimensions(width, height)
            } else {
                null
            }
        val metadata = LinkedHashMap<String, String>()
        json["metadata"].asJsonObject()?.forEach { (k, v) ->
            if (v is String) metadata[k] = v
        }
        return AssetResult.ok(
            AssetRecord(
                id = AssetId(id),
                accountId = accountId,
                name = name,
                kind = kind,
                mime = mime,
                sizeBytes = sizeBytes,
                hash = hash,
                status = enumOrDefault(json.jsonString("status"), AssetStatus.PENDING),
                source = enumOrDefault(json.jsonString("source"), AssetSource.UPLOAD),
                visibility = enumOrDefault(json.jsonString("visibility"), AssetVisibility.TEAM),
                role = enumOrDefault(json.jsonString("role"), AssetRole.ORIGINAL),
                parentId =
                    json
                        .jsonString("parentId")
                        ?.takeIf { AssetId.isValid(it) }
                        ?.let { AssetId(it) },
                ownerId = json.jsonString("ownerId") ?: "",
                description = json.jsonString("description") ?: "",
                tags = normalizeTags(json.jsonStringList("tags")),
                collectionIds =
                    json
                        .jsonStringList("collectionIds")
                        .filter { AssetId.isValid(it) }
                        .map { CollectionId(it) }
                        .toSet(),
                projectIds = json.jsonStringList("projectIds").toSet(),
                licenseId =
                    json
                        .jsonString("licenseId")
                        ?.takeIf { AssetId.isValid(it) }
                        ?.let { LicenseId(it) },
                durationMs = json.jsonLong("durationMs"),
                dimensions = dimensions,
                createdAtMs = createdAtMs,
                updatedAtMs = json.jsonLong("updatedAtMs") ?: createdAtMs,
                lastAccessedAtMs = json.jsonLong("lastAccessedAtMs") ?: createdAtMs,
                accessCount = json.jsonLong("accessCount") ?: 0,
                pinned = json.jsonBoolean("pinned") ?: false,
                legalHold = json.jsonBoolean("legalHold") ?: false,
                metadata = metadata,
                version = json.jsonLong("version") ?: 1,
            ),
        )
    }

    fun collectionToJson(collection: AssetCollection): Map<String, Any?> =
        linkedMapOf(
            "id" to collection.id.value,
            "accountId" to collection.accountId,
            "name" to collection.name,
            "parentId" to collection.parentId?.value,
            "description" to collection.description,
            "colorHex" to collection.colorHex,
            "createdAtMs" to collection.createdAtMs,
            "updatedAtMs" to collection.updatedAtMs,
            "version" to collection.version,
        )

    fun collectionFromJson(json: Map<String, Any?>): AssetResult<AssetCollection> {
        val id =
            json.jsonString("id")?.takeIf { AssetId.isValid(it) }
                ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "collection id missing")
        val createdAtMs =
            json.jsonLong("createdAtMs")
                ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "collection createdAtMs missing")
        return AssetResult.ok(
            AssetCollection(
                id = CollectionId(id),
                accountId = json.jsonString("accountId") ?: "",
                name = json.jsonString("name") ?: "",
                parentId =
                    json
                        .jsonString("parentId")
                        ?.takeIf { AssetId.isValid(it) }
                        ?.let { CollectionId(it) },
                description = json.jsonString("description") ?: "",
                colorHex = json.jsonString("colorHex"),
                createdAtMs = createdAtMs,
                updatedAtMs = json.jsonLong("updatedAtMs") ?: createdAtMs,
                version = json.jsonLong("version") ?: 1,
            ),
        )
    }

    /** Exports a snapshot as a checksummed JSON document. */
    fun export(
        snapshot: AssetCatalog.Snapshot,
        exportedAtMs: Long,
    ): String {
        val payload: Map<String, Any?> =
            linkedMapOf(
                "assets" to snapshot.assets.sortedBy { it.id.value }.map { assetToJson(it) },
                "collections" to
                    snapshot.collections
                        .sortedBy { it.id.value }
                        .map { collectionToJson(it) },
            )
        val payloadJson = MiniJson.write(payload)
        val document: Map<String, Any?> =
            linkedMapOf(
                "schemaVersion" to SCHEMA_VERSION,
                "exportedAtMs" to exportedAtMs,
                "assetCount" to snapshot.assets.size,
                "collectionCount" to snapshot.collections.size,
                "checksumSha256" to Hashing.sha256Hex(payloadJson.toByteArray(Charsets.UTF_8)),
                "payload" to payload,
            )
        return MiniJson.writePretty(document)
    }

    /** Imports a document produced by [export], verifying the checksum. */
    fun import(text: String): AssetResult<AssetCatalog.Snapshot> {
        val root =
            MiniJson.parseOrNull(text).asJsonObject()
                ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "document is not a JSON object")
        val schema =
            root.jsonLong("schemaVersion")
                ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "schemaVersion missing")
        if (schema != SCHEMA_VERSION.toLong()) {
            return AssetResult.err(
                AssetErrorCode.PARSE_ERROR,
                "unsupported schema version $schema (expected $SCHEMA_VERSION)",
            )
        }
        val payload =
            root["payload"].asJsonObject()
                ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "payload missing")
        val expectedChecksum = root.jsonString("checksumSha256")
        if (expectedChecksum != null) {
            val actual = Hashing.sha256Hex(MiniJson.write(payload).toByteArray(Charsets.UTF_8))
            if (actual != expectedChecksum) {
                return AssetResult.err(AssetErrorCode.CORRUPT_DATA, "snapshot checksum mismatch")
            }
        }
        val assets = ArrayList<AssetRecord>()
        for (assetJson in payload.jsonObjectList("assets")) {
            when (val result = assetFromJson(assetJson)) {
                is AssetResult.Ok -> assets.add(result.value)
                is AssetResult.Err -> return result
            }
        }
        val collections = ArrayList<AssetCollection>()
        for (collectionJson in payload.jsonObjectList("collections")) {
            when (val result = collectionFromJson(collectionJson)) {
                is AssetResult.Ok -> collections.add(result.value)
                is AssetResult.Err -> return result
            }
        }
        val duplicateIds = assets.groupBy { it.id }.filterValues { it.size > 1 }.keys
        if (duplicateIds.isNotEmpty()) {
            return AssetResult.err(
                AssetErrorCode.CORRUPT_DATA,
                "duplicate asset ids in snapshot",
                duplicateIds.map { it.value },
            )
        }
        return AssetResult.ok(AssetCatalog.Snapshot(assets, collections))
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(
        name: String?,
        default: T,
    ): T {
        if (name == null) return default
        return runCatching { enumValueOf<T>(name) }.getOrDefault(default)
    }
}
