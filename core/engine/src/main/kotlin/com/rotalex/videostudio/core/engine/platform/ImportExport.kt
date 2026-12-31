package com.rotalex.videostudio.core.engine.platform

/**
 * Number 101 — import/export bundles.
 *
 * Library-first note (docs/numero-101.md): kotlinx-serialization (Apache-2.0,
 * JetBrains, full KMP) plus Okio (Apache-2.0, Square, KMP) are the
 * recommended production JSON/IO stack. This file keeps a small strict JSON
 * reader/writer and the bundle semantics (manifest, checksums, conflict
 * policy, id remapping) dependency-free so the package compiles standalone
 * and the semantics are testable without the libraries; the adapter swaps
 * the parser, not the policy.
 */

/** A JSON value. Numbers keep their raw text to avoid float surprises. */
public sealed interface JsonValue {
    public data object Null : JsonValue

    public data class Bool(
        public val value: Boolean,
    ) : JsonValue

    public data class Number(
        public val raw: String,
    ) : JsonValue {
        public fun toLongOrNull(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()

        public fun toDoubleOrNull(): Double? = raw.toDoubleOrNull()
    }

    public data class Text(
        public val value: String,
    ) : JsonValue

    public data class Array(
        public val items: List<JsonValue>,
    ) : JsonValue

    public data class Object(
        public val fields: Map<String, JsonValue>,
    ) : JsonValue {
        public fun text(key: String): String? = (fields[key] as? Text)?.value

        public fun number(key: String): Long? = (fields[key] as? Number)?.toLongOrNull()

        public fun bool(key: String): Boolean? = (fields[key] as? Bool)?.value

        public fun array(key: String): List<JsonValue>? = (fields[key] as? Array)?.items

        public fun obj(key: String): Object? = fields[key] as? Object
    }
}

/** Serializes [value] as compact JSON with sorted object keys (canonical). */
public fun JsonValue.toJsonString(): String {
    val out = StringBuilder()
    writeJson(this, out)
    return out.toString()
}

private fun writeJson(
    value: JsonValue,
    out: StringBuilder,
) {
    when (value) {
        JsonValue.Null -> out.append("null")
        is JsonValue.Bool -> out.append(if (value.value) "true" else "false")
        is JsonValue.Number -> out.append(value.raw)
        is JsonValue.Text -> writeJsonString(value.value, out)
        is JsonValue.Array -> {
            out.append('[')
            value.items.forEachIndexed { index, item ->
                if (index > 0) out.append(',')
                writeJson(item, out)
            }
            out.append(']')
        }
        is JsonValue.Object -> {
            out.append('{')
            value.fields.keys.sorted().forEachIndexed { index, key ->
                if (index > 0) out.append(',')
                writeJsonString(key, out)
                out.append(':')
                writeJson(value.fields.getValue(key), out)
            }
            out.append('}')
        }
    }
}

private fun writeJsonString(
    text: String,
    out: StringBuilder,
) {
    out.append('"')
    for (c in text) {
        when (c) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else ->
                if (c.code < 0x20) {
                    out.append("\\u")
                    out.append(c.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(c)
                }
        }
    }
    out.append('"')
}

/**
 * Strict JSON parser: no trailing commas, no comments, no duplicate keys,
 * bounded depth and input size. Imported bundles are untrusted input.
 */
public class JsonParser(
    private val maxDepth: Int = 64,
    private val maxInputChars: Int = 16 * 1024 * 1024,
) {
    init {
        platformRequire(maxDepth in 1..512, "json.depth", "max depth out of range")
        platformRequire(maxInputChars > 0, "json.size", "max input must be positive")
    }

    public fun parse(text: String): JsonValue {
        platformRequire(text.length <= maxInputChars, "json.too_large", "input exceeds $maxInputChars chars")
        val cursor = Cursor(text)
        val value = parseValue(cursor, 0)
        cursor.skipWhitespace()
        platformRequire(cursor.atEnd(), "json.trailing", "trailing content at ${cursor.position}")
        return value
    }

    private class Cursor(
        val text: String,
    ) {
        var position: Int = 0

        fun atEnd(): Boolean = position >= text.length

        fun peek(): Char = if (atEnd()) '\u0000' else text[position]

        fun next(): Char = if (atEnd()) '\u0000' else text[position++]

        fun skipWhitespace() {
            while (!atEnd() && text[position] in " \t\n\r") position++
        }

        fun expect(c: Char) {
            platformRequire(next() == c, "json.syntax", "expected '$c' at ${position - 1}")
        }
    }

    private fun parseValue(
        cursor: Cursor,
        depth: Int,
    ): JsonValue {
        platformRequire(depth <= maxDepth, "json.depth", "nesting deeper than $maxDepth")
        cursor.skipWhitespace()
        return when (val c = cursor.peek()) {
            '{' -> parseObject(cursor, depth)
            '[' -> parseArray(cursor, depth)
            '"' -> JsonValue.Text(parseString(cursor))
            't' -> {
                expectLiteral(cursor, "true")
                JsonValue.Bool(true)
            }
            'f' -> {
                expectLiteral(cursor, "false")
                JsonValue.Bool(false)
            }
            'n' -> {
                expectLiteral(cursor, "null")
                JsonValue.Null
            }
            '-', in '0'..'9' -> parseNumber(cursor)
            else -> throw PlatformException("json.syntax", "unexpected character '$c' at ${cursor.position}")
        }
    }

    private fun expectLiteral(
        cursor: Cursor,
        literal: String,
    ) {
        for (c in literal) cursor.expect(c)
    }

    private fun parseObject(
        cursor: Cursor,
        depth: Int,
    ): JsonValue.Object {
        cursor.expect('{')
        val fields = LinkedHashMap<String, JsonValue>()
        cursor.skipWhitespace()
        if (cursor.peek() == '}') {
            cursor.next()
            return JsonValue.Object(fields)
        }
        while (true) {
            cursor.skipWhitespace()
            platformRequire(cursor.peek() == '"', "json.syntax", "object key must be a string at ${cursor.position}")
            val key = parseString(cursor)
            platformRequire(key !in fields, "json.duplicate_key", "duplicate key '$key'")
            cursor.skipWhitespace()
            cursor.expect(':')
            fields[key] = parseValue(cursor, depth + 1)
            cursor.skipWhitespace()
            when (cursor.next()) {
                ',' -> continue
                '}' -> return JsonValue.Object(fields)
                else -> throw PlatformException("json.syntax", "expected ',' or '}' at ${cursor.position - 1}")
            }
        }
    }

    private fun parseArray(
        cursor: Cursor,
        depth: Int,
    ): JsonValue.Array {
        cursor.expect('[')
        val items = ArrayList<JsonValue>()
        cursor.skipWhitespace()
        if (cursor.peek() == ']') {
            cursor.next()
            return JsonValue.Array(items)
        }
        while (true) {
            items.add(parseValue(cursor, depth + 1))
            cursor.skipWhitespace()
            when (cursor.next()) {
                ',' -> continue
                ']' -> return JsonValue.Array(items)
                else -> throw PlatformException("json.syntax", "expected ',' or ']' at ${cursor.position - 1}")
            }
        }
    }

    private fun parseString(cursor: Cursor): String {
        cursor.expect('"')
        val out = StringBuilder()
        while (true) {
            platformRequire(!cursor.atEnd(), "json.syntax", "unterminated string")
            when (val c = cursor.next()) {
                '"' -> return out.toString()
                '\\' -> {
                    when (val escaped = cursor.next()) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            val first = parseHex4(cursor)
                            if (first in 0xD800..0xDBFF && cursor.peek() == '\\') {
                                val saved = cursor.position
                                cursor.next()
                                if (cursor.peek() == 'u') {
                                    cursor.next()
                                    val second = parseHex4(cursor)
                                    if (second in 0xDC00..0xDFFF) {
                                        val codePoint = 0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00)
                                        out.appendCodePointCompat(codePoint)
                                    } else {
                                        out.append(first.toChar())
                                        out.append(second.toChar())
                                    }
                                } else {
                                    cursor.position = saved
                                    out.append(first.toChar())
                                }
                            } else {
                                out.append(first.toChar())
                            }
                        }
                        else -> throw PlatformException("json.syntax", "invalid escape '\\$escaped'")
                    }
                }
                else -> {
                    platformRequire(c.code >= 0x20, "json.syntax", "unescaped control character in string")
                    out.append(c)
                }
            }
        }
    }

    private fun parseHex4(cursor: Cursor): Int {
        var value = 0
        repeat(4) {
            val digit = hexDigit(cursor.next())
            platformRequire(digit >= 0, "json.syntax", "invalid \\u escape")
            value = (value shl 4) or digit
        }
        return value
    }

    private fun hexDigit(c: Char): Int =
        when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

    private fun parseNumber(cursor: Cursor): JsonValue.Number {
        val start = cursor.position
        if (cursor.peek() == '-') cursor.next()
        platformRequire(cursor.peek().isDigit(), "json.syntax", "invalid number at $start")
        if (cursor.peek() == '0') {
            cursor.next()
        } else {
            while (cursor.peek().isDigit()) cursor.next()
        }
        if (cursor.peek() == '.') {
            cursor.next()
            platformRequire(cursor.peek().isDigit(), "json.syntax", "digits required after decimal point")
            while (cursor.peek().isDigit()) cursor.next()
        }
        if (cursor.peek() == 'e' || cursor.peek() == 'E') {
            cursor.next()
            if (cursor.peek() == '+' || cursor.peek() == '-') cursor.next()
            platformRequire(cursor.peek().isDigit(), "json.syntax", "digits required in exponent")
            while (cursor.peek().isDigit()) cursor.next()
        }
        return JsonValue.Number(cursor.text.substring(start, cursor.position))
    }
}

private fun StringBuilder.appendCodePointCompat(codePoint: Int) {
    if (codePoint <= 0xFFFF) {
        append(codePoint.toChar())
    } else {
        val offset = codePoint - 0x10000
        append((0xD800 + (offset shr 10)).toChar())
        append((0xDC00 + (offset and 0x3FF)).toChar())
    }
}

/** One entity inside an export bundle. [payloadJson] is canonical JSON text. */
public data class BundleEntity(
    public val kind: String,
    public val id: String,
    public val updatedAtMs: Long,
    public val payloadJson: String,
    public val payloadSha256Hex: String,
    public val references: List<String>,
) {
    init {
        PlatformIds.requireValid(kind, "entity kind")
        platformRequire(id.isNotBlank(), "bundle.entity_id", "entity id must not be blank")
    }

    public fun hashMatches(): Boolean = constantTimeEquals(sha256Hex(payloadJson), payloadSha256Hex.lowercase())

    public companion object {
        /** Builds an entity, canonicalizing the payload JSON and stamping its hash. */
        public fun of(
            kind: String,
            id: String,
            updatedAtMs: Long,
            payload: JsonValue,
            references: List<String> = emptyList(),
        ): BundleEntity {
            val canonical = payload.toJsonString()
            return BundleEntity(kind, id, updatedAtMs, canonical, sha256Hex(canonical), references)
        }
    }
}

/** Export bundle manifest: what is inside, from whom, at which schema. */
public data class ExportBundle(
    public val bundleId: String,
    public val formatVersion: Int,
    public val schemaVersion: Int,
    public val exportedAtMs: Long,
    public val sourceAccountId: String,
    public val appVersion: String,
    public val entities: List<BundleEntity>,
    public val bundleHashHex: String,
) {
    init {
        PlatformIds.requireValid(bundleId, "bundle")
        platformRequire(formatVersion >= 1, "bundle.format", "format version must be >= 1")
        val keys = entities.map { it.kind to it.id }
        platformRequire(keys.size == keys.toSet().size, "bundle.duplicate", "duplicate entity in bundle")
    }

    public fun computeBundleHashHex(): String {
        val fields = ArrayList<String>()
        fields.add(bundleId)
        fields.add(formatVersion.toString())
        fields.add(schemaVersion.toString())
        fields.add(sourceAccountId)
        for (entity in entities.sortedWith(compareBy({ it.kind }, { it.id }))) {
            fields.add(entity.kind)
            fields.add(entity.id)
            fields.add(entity.payloadSha256Hex)
        }
        return sha256(canonicalFields(*fields.toTypedArray())).toHex()
    }

    public fun hashMatches(): Boolean = constantTimeEquals(computeBundleHashHex(), bundleHashHex.lowercase())

    public fun entitiesOfKind(kind: String): List<BundleEntity> = entities.filter { it.kind == kind }

    public fun kinds(): Set<String> = entities.map { it.kind }.toSet()

    /** Serializes the whole bundle as one canonical JSON document. */
    public fun toJson(): String {
        val entityValues =
            entities.map { entity ->
                JsonValue.Object(
                    mapOf(
                        "kind" to JsonValue.Text(entity.kind),
                        "id" to JsonValue.Text(entity.id),
                        "updatedAtMs" to JsonValue.Number(entity.updatedAtMs.toString()),
                        "payload" to JsonParser().parse(entity.payloadJson),
                        "payloadSha256Hex" to JsonValue.Text(entity.payloadSha256Hex),
                        "references" to JsonValue.Array(entity.references.map { JsonValue.Text(it) }),
                    ),
                )
            }
        return JsonValue
            .Object(
                mapOf(
                    "bundleId" to JsonValue.Text(bundleId),
                    "formatVersion" to JsonValue.Number(formatVersion.toString()),
                    "schemaVersion" to JsonValue.Number(schemaVersion.toString()),
                    "exportedAtMs" to JsonValue.Number(exportedAtMs.toString()),
                    "sourceAccountId" to JsonValue.Text(sourceAccountId),
                    "appVersion" to JsonValue.Text(appVersion),
                    "entities" to JsonValue.Array(entityValues),
                    "bundleHashHex" to JsonValue.Text(bundleHashHex),
                ),
            ).toJsonString()
    }

    public companion object {
        public const val CURRENT_FORMAT_VERSION: Int = 1

        /** Builds a bundle and stamps its hash. */
        public fun build(
            bundleId: String,
            schemaVersion: Int,
            exportedAtMs: Long,
            sourceAccountId: String,
            appVersion: String,
            entities: List<BundleEntity>,
        ): ExportBundle {
            val draft =
                ExportBundle(
                    bundleId,
                    CURRENT_FORMAT_VERSION,
                    schemaVersion,
                    exportedAtMs,
                    sourceAccountId,
                    appVersion,
                    entities,
                    "",
                )
            return draft.copy(bundleHashHex = draft.computeBundleHashHex())
        }

        /** Parses a bundle document; structure errors are [PlatformException]s. */
        public fun fromJson(text: String): ExportBundle {
            val root =
                JsonParser().parse(text) as? JsonValue.Object
                    ?: throw PlatformException("bundle.format", "bundle root must be a JSON object")

            fun requiredText(key: String): String =
                root.text(key)
                    ?: throw PlatformException("bundle.format", "missing text field '$key'")

            fun requiredNumber(key: String): Long =
                root.number(key)
                    ?: throw PlatformException("bundle.format", "missing numeric field '$key'")
            val entityValues =
                root.array("entities")
                    ?: throw PlatformException("bundle.format", "missing entities array")
            val entities =
                entityValues.map { value ->
                    val obj =
                        value as? JsonValue.Object
                            ?: throw PlatformException("bundle.format", "entity must be an object")
                    val payload =
                        obj.fields["payload"]
                            ?: throw PlatformException("bundle.format", "entity missing payload")
                    BundleEntity(
                        kind = obj.text("kind") ?: throw PlatformException("bundle.format", "entity missing kind"),
                        id = obj.text("id") ?: throw PlatformException("bundle.format", "entity missing id"),
                        updatedAtMs = obj.number("updatedAtMs") ?: 0L,
                        payloadJson = payload.toJsonString(),
                        payloadSha256Hex =
                            obj.text("payloadSha256Hex")
                                ?: throw PlatformException("bundle.format", "entity missing payload hash"),
                        references =
                            obj
                                .array("references")
                                ?.mapNotNull { (it as? JsonValue.Text)?.value }
                                ?: emptyList(),
                    )
                }
            return ExportBundle(
                bundleId = requiredText("bundleId"),
                formatVersion = requiredNumber("formatVersion").toInt(),
                schemaVersion = requiredNumber("schemaVersion").toInt(),
                exportedAtMs = requiredNumber("exportedAtMs"),
                sourceAccountId = requiredText("sourceAccountId"),
                appVersion = requiredText("appVersion"),
                entities = entities,
                bundleHashHex = requiredText("bundleHashHex"),
            )
        }
    }
}

/** Problems found validating a bundle before import. Empty means importable. */
public data class BundleValidation(
    public val problems: List<String>,
    public val warnings: List<String>,
) {
    public val ok: Boolean get() = problems.isEmpty()
}

/**
 * Validates [bundle] for import into an app at [appSchemaVersion]: hashes,
 * format/schema compatibility, known entity kinds, dangling references and
 * size limits. Nothing is imported when this reports problems.
 */
public fun validateBundle(
    bundle: ExportBundle,
    appSchemaVersion: Int,
    maxEntities: Int = 100_000,
    maxPayloadChars: Int = 4 * 1024 * 1024,
): BundleValidation {
    val problems = ArrayList<String>()
    val warnings = ArrayList<String>()
    if (bundle.formatVersion > ExportBundle.CURRENT_FORMAT_VERSION) {
        problems.add("bundle format ${bundle.formatVersion} is newer than supported ${ExportBundle.CURRENT_FORMAT_VERSION}")
    }
    if (bundle.schemaVersion > appSchemaVersion) {
        problems.add("bundle schema ${bundle.schemaVersion} is newer than app schema $appSchemaVersion; update the app first")
    } else if (bundle.schemaVersion < appSchemaVersion) {
        warnings.add("bundle schema ${bundle.schemaVersion} will be migrated to $appSchemaVersion on import")
    }
    if (!bundle.hashMatches()) problems.add("bundle hash mismatch; bundle was modified after export")
    if (bundle.entities.size > maxEntities) {
        problems.add("bundle has ${bundle.entities.size} entities, limit is $maxEntities")
    }
    val presentIds = bundle.entities.map { it.id }.toSet()
    for (entity in bundle.entities) {
        if (!entity.hashMatches()) {
            problems.add("entity ${entity.kind}/${entity.id} payload hash mismatch")
        }
        if (entity.payloadJson.length > maxPayloadChars) {
            problems.add("entity ${entity.kind}/${entity.id} payload exceeds $maxPayloadChars chars")
        }
        if (BundleEntityKinds.find(entity.kind) == null) {
            problems.add("unknown entity kind '${entity.kind}'")
        }
        for (reference in entity.references) {
            if (reference !in presentIds) {
                warnings.add("entity ${entity.kind}/${entity.id} references missing '$reference'")
            }
        }
    }
    return BundleValidation(problems, warnings)
}

/** How import resolves an entity that already exists locally. */
public enum class ConflictStrategy {
    /** Keep local, skip incoming. */
    SKIP,

    /** Replace local with incoming. */
    OVERWRITE,

    /** Keep whichever was updated later; ties keep local. */
    NEWER_WINS,

    /** Import as a copy with a remapped id. */
    DUPLICATE,

    /** Abort the whole import on the first conflict. */
    FAIL,
}

/** What import will do with one entity. */
public enum class ImportAction { CREATE, UPDATE, SKIP, DUPLICATE_AS, CONFLICT_ABORT }

/** Planned import step for one entity. */
public data class ImportStep(
    public val entity: BundleEntity,
    public val action: ImportAction,
    public val targetId: String,
    public val reason: String,
)

/** Full import plan, computed before anything is written. */
public data class ImportPlan(
    public val bundleId: String,
    public val steps: List<ImportStep>,
    public val idRemapping: Map<String, String>,
) {
    public fun countByAction(): Map<ImportAction, Int> = steps.groupingBy { it.action }.eachCount()

    public val aborted: Boolean get() = steps.any { it.action == ImportAction.CONFLICT_ABORT }
}

/**
 * Plans importing [bundle] over [existing] (kind/id -> updatedAtMs).
 * DUPLICATE remaps ids deterministically from bundle id + entity id, and
 * references between duplicated entities are remapped consistently.
 */
public fun planImport(
    bundle: ExportBundle,
    existing: Map<Pair<String, String>, Long>,
    strategy: ConflictStrategy,
): ImportPlan {
    val steps = ArrayList<ImportStep>()
    val remapping = LinkedHashMap<String, String>()
    for (entity in bundle.entities.sortedWith(compareBy({ it.kind }, { it.id }))) {
        val existingUpdatedAt = existing[entity.kind to entity.id]
        if (existingUpdatedAt == null) {
            steps.add(ImportStep(entity, ImportAction.CREATE, entity.id, "not present locally"))
            continue
        }
        when (strategy) {
            ConflictStrategy.SKIP ->
                steps.add(ImportStep(entity, ImportAction.SKIP, entity.id, "exists locally; strategy=skip"))
            ConflictStrategy.OVERWRITE ->
                steps.add(ImportStep(entity, ImportAction.UPDATE, entity.id, "exists locally; strategy=overwrite"))
            ConflictStrategy.NEWER_WINS -> {
                if (entity.updatedAtMs > existingUpdatedAt) {
                    steps.add(ImportStep(entity, ImportAction.UPDATE, entity.id, "incoming is newer"))
                } else {
                    steps.add(ImportStep(entity, ImportAction.SKIP, entity.id, "local is newer or equal"))
                }
            }
            ConflictStrategy.DUPLICATE -> {
                val newId = PlatformIds.derived(entity.kind, "${bundle.bundleId}:${entity.kind}:${entity.id}")
                remapping[entity.id] = newId
                steps.add(ImportStep(entity, ImportAction.DUPLICATE_AS, newId, "exists locally; imported as copy"))
            }
            ConflictStrategy.FAIL ->
                steps.add(ImportStep(entity, ImportAction.CONFLICT_ABORT, entity.id, "exists locally; strategy=fail"))
        }
    }
    return ImportPlan(bundle.bundleId, steps, remapping)
}

/** Rewrites [references] through an import id remapping. */
public fun remapReferences(
    references: List<String>,
    remapping: Map<String, String>,
): List<String> = references.map { remapping[it] ?: it }

/** Dependency order for import: referenced entities before their referrers. */
public fun importOrder(entities: List<BundleEntity>): List<BundleEntity> {
    val byId = entities.associateBy { it.id }
    val visited = HashSet<String>()
    val visiting = HashSet<String>()
    val ordered = ArrayList<BundleEntity>()

    fun visit(entity: BundleEntity) {
        if (entity.id in visited) return
        platformRequire(visiting.add(entity.id), "bundle.cycle", "reference cycle at '${entity.id}'")
        for (reference in entity.references) {
            byId[reference]?.let { visit(it) }
        }
        visiting.remove(entity.id)
        visited.add(entity.id)
        ordered.add(entity)
    }
    for (entity in entities.sortedWith(compareBy({ it.kind }, { it.id }))) visit(entity)
    return ordered
}

/** Metadata for one bundle entity kind. */
public data class BundleEntityKind(
    public val id: String,
    public val label: String,
    public val containsUserData: Boolean,
    public val defaultStrategy: ConflictStrategy,
    public val description: String,
)

/** Entity kinds a bundle may contain; unknown kinds fail validation. */
public object BundleEntityKinds {
    public val all: List<BundleEntityKind> =
        listOf(
            BundleEntityKind(
                id = "account-settings",
                label = "Account settings",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "plan, locale and preferences",
            ),
            BundleEntityKind(
                id = "project",
                label = "Project",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.DUPLICATE,
                description = "project document and scene graph",
            ),
            BundleEntityKind(
                id = "video",
                label = "Video",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.DUPLICATE,
                description = "video metadata and publication state",
            ),
            BundleEntityKind(
                id = "template",
                label = "Template",
                containsUserData = false,
                defaultStrategy = ConflictStrategy.NEWER_WINS,
                description = "reusable project template",
            ),
            BundleEntityKind(
                id = "preset",
                label = "Preset",
                containsUserData = false,
                defaultStrategy = ConflictStrategy.NEWER_WINS,
                description = "single motion/design preset",
            ),
            BundleEntityKind(
                id = "preset-pack",
                label = "Preset pack",
                containsUserData = false,
                defaultStrategy = ConflictStrategy.NEWER_WINS,
                description = "bundle of presets with an index",
            ),
            BundleEntityKind(
                id = "character",
                label = "Character",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.DUPLICATE,
                description = "rig, face and behavior definition",
            ),
            BundleEntityKind(
                id = "asset-ref",
                label = "Asset reference",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "reference to a stored asset by hash",
            ),
            BundleEntityKind(
                id = "design-tokens",
                label = "Design tokens",
                containsUserData = false,
                defaultStrategy = ConflictStrategy.NEWER_WINS,
                description = "token set and theme variants",
            ),
            BundleEntityKind(
                id = "director-plan",
                label = "Director plan",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.DUPLICATE,
                description = "shot list and camera plan",
            ),
            BundleEntityKind(
                id = "backup-profile",
                label = "Backup profile",
                containsUserData = false,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "retention and encryption settings",
            ),
            BundleEntityKind(
                id = "update-settings",
                label = "Update settings",
                containsUserData = false,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "channel and rollout preferences",
            ),
            BundleEntityKind(
                id = "api-token-meta",
                label = "API token metadata",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "token names/scopes, never secrets",
            ),
            BundleEntityKind(
                id = "webhook",
                label = "Webhook",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "webhook url and event subscriptions",
            ),
            BundleEntityKind(
                id = "plugin-config",
                label = "Plugin config",
                containsUserData = false,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "installed plugin configuration",
            ),
            BundleEntityKind(
                id = "quota-override",
                label = "Quota override",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "per-account quota adjustments",
            ),
            BundleEntityKind(
                id = "audit-export",
                label = "Audit export",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "exported audit entries",
            ),
            BundleEntityKind(
                id = "publish-calendar",
                label = "Publish calendar",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.DUPLICATE,
                description = "scheduled publication calendar",
            ),
            BundleEntityKind(
                id = "caption-set",
                label = "Caption set",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.DUPLICATE,
                description = "captions and subtitles",
            ),
            BundleEntityKind(
                id = "music-license",
                label = "Music license record",
                containsUserData = true,
                defaultStrategy = ConflictStrategy.SKIP,
                description = "track license and attribution",
            ),
        )

    private val byId: Map<String, BundleEntityKind> = all.associateBy { it.id }

    public fun find(id: String): BundleEntityKind? = byId[id]

    public fun require(id: String): BundleEntityKind =
        byId[id] ?: throw PlatformException("bundle.unknown_kind", "unknown entity kind '$id'")

    public fun userDataKinds(): List<BundleEntityKind> = all.filter { it.containsUserData }
}
