package com.rotalex.videostudio.core.engine.mcp2

/**
 * JSON Schema (draft 2020-12 subset) model, validator, builder and renderer.
 *
 * Every MCP tool declares an input schema; the model that calls the tool is
 * not trusted to respect it, so arguments are validated here before any
 * permission or execution logic runs. The supported subset covers what tool
 * inputs actually need: types, enums, numeric/string/array bounds, object
 * shape, composition (allOf/anyOf/oneOf/not), local $ref/$defs, formats used
 * by the factory (uuid-ish ids, slugs, colors, durations, URIs), defaults and
 * examples. Unsupported keywords are rejected at schema-build time rather
 * than silently ignored, because a silently ignored constraint is a hole.
 */
sealed interface Schema {
    fun toJson(): JsonObject

    fun describe(): String
}

enum class JsonType(
    val wire: String,
) {
    STRING("string"),
    NUMBER("number"),
    INTEGER("integer"),
    BOOLEAN("boolean"),
    OBJECT("object"),
    ARRAY("array"),
    NULL("null"),
    ;

    companion object {
        fun fromWire(wire: String): JsonType? = entries.firstOrNull { it.wire == wire }
    }
}

data class StringSchema(
    val minLength: Int? = null,
    val maxLength: Int? = null,
    val pattern: String? = null,
    val format: String? = null,
    val enumValues: List<String>? = null,
    val default: String? = null,
    val examples: List<String> = emptyList(),
    val description: String? = null,
) : Schema {
    init {
        require(minLength == null || minLength >= 0) { "minLength must be >= 0" }
        require(maxLength == null || maxLength >= 0) { "maxLength must be >= 0" }
        require(minLength == null || maxLength == null || minLength <= maxLength) { "minLength > maxLength" }
        require(enumValues == null || enumValues.isNotEmpty()) { "enum must not be empty" }
        require(enumValues == null || enumValues.distinct().size == enumValues.size) { "enum values must be distinct" }
        if (pattern != null) Regex(pattern) // fail fast on a broken pattern
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("type" to jStr("string"))
        description?.let { fields["description"] = jStr(it) }
        minLength?.let { fields["minLength"] = jNum(it) }
        maxLength?.let { fields["maxLength"] = jNum(it) }
        pattern?.let { fields["pattern"] = jStr(it) }
        format?.let { fields["format"] = jStr(it) }
        enumValues?.let { fields["enum"] = it.toJsonArray() }
        default?.let { fields["default"] = jStr(it) }
        if (examples.isNotEmpty()) fields["examples"] = examples.toJsonArray()
        return JsonObject(fields)
    }

    override fun describe(): String =
        when {
            enumValues != null -> "one of ${enumValues.joinToString("|")}"
            format != null -> "string ($format)"
            pattern != null -> "string matching /$pattern/"
            else -> "string"
        }
}

data class NumberSchema(
    val integer: Boolean = false,
    val minimum: Double? = null,
    val maximum: Double? = null,
    val exclusiveMinimum: Double? = null,
    val exclusiveMaximum: Double? = null,
    val multipleOf: Double? = null,
    val default: Double? = null,
    val description: String? = null,
) : Schema {
    init {
        require(minimum == null || maximum == null || minimum <= maximum) { "minimum > maximum" }
        require(multipleOf == null || multipleOf > 0) { "multipleOf must be positive" }
        require(default == null || default.isFinite()) { "default must be finite" }
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("type" to jStr(if (integer) "integer" else "number"))
        description?.let { fields["description"] = jStr(it) }
        minimum?.let { fields["minimum"] = jNum(it) }
        maximum?.let { fields["maximum"] = jNum(it) }
        exclusiveMinimum?.let { fields["exclusiveMinimum"] = jNum(it) }
        exclusiveMaximum?.let { fields["exclusiveMaximum"] = jNum(it) }
        multipleOf?.let { fields["multipleOf"] = jNum(it) }
        default?.let { fields["default"] = jNum(it) }
        return JsonObject(fields)
    }

    override fun describe(): String {
        val base = if (integer) "integer" else "number"
        val lo = exclusiveMinimum?.let { ">$it" } ?: minimum?.let { ">=$it" }
        val hi = exclusiveMaximum?.let { "<$it" } ?: maximum?.let { "<=$it" }
        val bounds = listOfNotNull(lo, hi).joinToString(", ")
        return if (bounds.isEmpty()) base else "$base ($bounds)"
    }
}

data class BooleanSchema(
    val default: Boolean? = null,
    val description: String? = null,
) : Schema {
    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("type" to jStr("boolean"))
        description?.let { fields["description"] = jStr(it) }
        default?.let { fields["default"] = jBool(it) }
        return JsonObject(fields)
    }

    override fun describe(): String = "boolean"
}

data class ArraySchema(
    val items: Schema,
    val minItems: Int? = null,
    val maxItems: Int? = null,
    val uniqueItems: Boolean = false,
    val description: String? = null,
) : Schema {
    init {
        require(minItems == null || minItems >= 0) { "minItems must be >= 0" }
        require(minItems == null || maxItems == null || minItems <= maxItems) { "minItems > maxItems" }
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("type" to jStr("array"), "items" to items.toJson())
        description?.let { fields["description"] = jStr(it) }
        minItems?.let { fields["minItems"] = jNum(it) }
        maxItems?.let { fields["maxItems"] = jNum(it) }
        if (uniqueItems) fields["uniqueItems"] = jBool(true)
        return JsonObject(fields)
    }

    override fun describe(): String = "array of ${items.describe()}"
}

data class ObjectSchema(
    val properties: Map<String, Schema> = emptyMap(),
    val required: Set<String> = emptySet(),
    val additionalProperties: Boolean = false,
    val minProperties: Int? = null,
    val maxProperties: Int? = null,
    val description: String? = null,
) : Schema {
    init {
        require(required.all { it in properties }) {
            "required fields must be declared in properties: ${required - properties.keys}"
        }
        require(properties.keys.all { it.isNotBlank() }) { "property names must not be blank" }
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("type" to jStr("object"))
        description?.let { fields["description"] = jStr(it) }
        fields["properties"] = JsonObject(properties.mapValues { it.value.toJson() })
        if (required.isNotEmpty()) fields["required"] = required.sorted().toJsonArray()
        fields["additionalProperties"] = jBool(additionalProperties)
        minProperties?.let { fields["minProperties"] = jNum(it) }
        maxProperties?.let { fields["maxProperties"] = jNum(it) }
        return JsonObject(fields)
    }

    override fun describe(): String {
        if (properties.isEmpty()) return "object"
        val parts =
            properties.entries.sortedBy { it.key }.map { (name, schema) ->
                val mark = if (name in required) "" else "?"
                "$name$mark: ${schema.describe()}"
            }
        return "{ ${parts.joinToString(", ")} }"
    }
}

data class EnumSchema(
    val values: List<JsonValue>,
    val description: String? = null,
) : Schema {
    init {
        require(values.isNotEmpty()) { "enum must not be empty" }
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("enum" to JsonArray(values))
        description?.let { fields["description"] = jStr(it) }
        return JsonObject(fields)
    }

    override fun describe(): String = values.joinToString("|") { it.canonical() }
}

data class ConstSchema(
    val value: JsonValue,
    val description: String? = null,
) : Schema {
    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("const" to value)
        description?.let { fields["description"] = jStr(it) }
        return JsonObject(fields)
    }

    override fun describe(): String = value.canonical()
}

data class NullableSchema(
    val inner: Schema,
    val description: String? = null,
) : Schema {
    override fun toJson(): JsonObject =
        jObj(
            "anyOf" to jArr(inner.toJson(), jObj("type" to jStr("null"))),
        ).let { if (description == null) it else it.with("description", jStr(description)) }

    override fun describe(): String = "${inner.describe()} or null"
}

data class AllOfSchema(
    val parts: List<Schema>,
    val description: String? = null,
) : Schema {
    init {
        require(parts.isNotEmpty()) { "allOf needs at least one part" }
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("allOf" to JsonArray(parts.map { it.toJson() }))
        description?.let { fields["description"] = jStr(it) }
        return JsonObject(fields)
    }

    override fun describe(): String = parts.joinToString(" and ") { it.describe() }
}

data class AnyOfSchema(
    val parts: List<Schema>,
    val description: String? = null,
) : Schema {
    init {
        require(parts.isNotEmpty()) { "anyOf needs at least one part" }
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("anyOf" to JsonArray(parts.map { it.toJson() }))
        description?.let { fields["description"] = jStr(it) }
        return JsonObject(fields)
    }

    override fun describe(): String = parts.joinToString(" or ") { it.describe() }
}

data class OneOfSchema(
    val parts: List<Schema>,
    val description: String? = null,
) : Schema {
    init {
        require(parts.size >= 2) { "oneOf needs at least two parts" }
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("oneOf" to JsonArray(parts.map { it.toJson() }))
        description?.let { fields["description"] = jStr(it) }
        return JsonObject(fields)
    }

    override fun describe(): String = "exactly one of: " + parts.joinToString(" | ") { it.describe() }
}

data class NotSchema(
    val inner: Schema,
    val description: String? = null,
) : Schema {
    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("not" to inner.toJson())
        description?.let { fields["description"] = jStr(it) }
        return JsonObject(fields)
    }

    override fun describe(): String = "not (${inner.describe()})"
}

/** Reference to a named definition inside a [SchemaDocument]. */
data class RefSchema(
    val name: String,
    val description: String? = null,
) : Schema {
    init {
        require(name.matches(Regex("[A-Za-z][A-Za-z0-9_]*"))) { "invalid \$defs name: $name" }
    }

    override fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonValue>("\$ref" to jStr("#/\$defs/$name"))
        description?.let { fields["description"] = jStr(it) }
        return JsonObject(fields)
    }

    override fun describe(): String = name
}

/** Accepts anything; used only where a payload is intentionally opaque. */
data object AnySchema : Schema {
    override fun toJson(): JsonObject = JsonObject.EMPTY

    override fun describe(): String = "any"
}

/** A root schema plus named definitions that [RefSchema] can point at. */
data class SchemaDocument(
    val root: Schema,
    val defs: Map<String, Schema> = emptyMap(),
) {
    init {
        val refs = collectRefs(root) + defs.values.flatMap { collectRefs(it) }
        val missing = refs - defs.keys
        require(missing.isEmpty()) { "unresolved schema refs: $missing" }
    }

    fun toJson(): JsonObject {
        val base = root.toJson()
        if (defs.isEmpty()) return base
        return base.with("\$defs", JsonObject(defs.mapValues { it.value.toJson() }))
    }

    companion object {
        fun collectRefs(schema: Schema): Set<String> =
            when (schema) {
                is RefSchema -> setOf(schema.name)
                is ArraySchema -> collectRefs(schema.items)
                is ObjectSchema ->
                    schema.properties.values
                        .flatMap { collectRefs(it) }
                        .toSet()
                is NullableSchema -> collectRefs(schema.inner)
                is AllOfSchema -> schema.parts.flatMap { collectRefs(it) }.toSet()
                is AnyOfSchema -> schema.parts.flatMap { collectRefs(it) }.toSet()
                is OneOfSchema -> schema.parts.flatMap { collectRefs(it) }.toSet()
                is NotSchema -> collectRefs(schema.inner)
                else -> emptySet()
            }
    }
}

data class SchemaViolation(
    val pointer: String,
    val message: String,
    val keyword: String,
) {
    override fun toString(): String = "${if (pointer.isEmpty()) "/" else pointer}: $message"
}

data class ValidationResult(
    val violations: List<SchemaViolation>,
) {
    val isValid: Boolean get() = violations.isEmpty()

    fun summary(max: Int = 5): String =
        violations.take(max).joinToString("; ") { it.toString() } +
            if (violations.size > max) "; … and ${violations.size - max} more" else ""

    companion object {
        val OK = ValidationResult(emptyList())
    }
}

/**
 * Validator. Collects every violation (not just the first) because the caller
 * is usually a model that can fix all of them in one retry; capping the list
 * keeps error payloads bounded.
 */
class SchemaValidator(
    private val defs: Map<String, Schema> = emptyMap(),
) {
    fun validate(
        schema: Schema,
        value: JsonValue,
    ): ValidationResult {
        val out = ArrayList<SchemaViolation>()
        validateInto(schema, value, "", out, 0)
        return ValidationResult(out.take(MAX_VIOLATIONS))
    }

    fun validate(
        document: SchemaDocument,
        value: JsonValue,
    ): ValidationResult = SchemaValidator(document.defs).validate(document.root, value)

    fun isValid(
        schema: Schema,
        value: JsonValue,
    ): Boolean = validate(schema, value).isValid

    private fun fail(
        out: MutableList<SchemaViolation>,
        pointer: String,
        keyword: String,
        message: String,
    ) {
        if (out.size < MAX_VIOLATIONS) out.add(SchemaViolation(pointer, message, keyword))
    }

    private fun validateInto(
        schema: Schema,
        value: JsonValue,
        pointer: String,
        out: MutableList<SchemaViolation>,
        depth: Int,
    ) {
        if (depth > 128) {
            fail(out, pointer, "depth", "schema/value nesting too deep")
            return
        }
        when (schema) {
            AnySchema -> Unit
            is RefSchema -> {
                val target = defs[schema.name]
                if (target == null) {
                    fail(out, pointer, "\$ref", "unknown definition '${schema.name}'")
                } else {
                    validateInto(target, value, pointer, out, depth + 1)
                }
            }
            is ConstSchema ->
                if (value != schema.value) {
                    fail(out, pointer, "const", "must equal ${schema.value.canonical()}, got ${value.canonical()}")
                }
            is EnumSchema ->
                if (schema.values.none { it == value }) {
                    fail(out, pointer, "enum", "must be one of ${schema.values.joinToString(", ") { it.canonical() }}")
                }
            is NullableSchema -> if (value != JsonNull) validateInto(schema.inner, value, pointer, out, depth + 1)
            is AllOfSchema -> schema.parts.forEach { validateInto(it, value, pointer, out, depth + 1) }
            is AnyOfSchema -> {
                val anyOk =
                    schema.parts.any { part ->
                        val probe = ArrayList<SchemaViolation>()
                        validateInto(part, value, pointer, probe, depth + 1)
                        probe.isEmpty()
                    }
                if (!anyOk) fail(out, pointer, "anyOf", "does not match any allowed shape: ${schema.describe()}")
            }
            is OneOfSchema -> {
                val matches =
                    schema.parts.count { part ->
                        val probe = ArrayList<SchemaViolation>()
                        validateInto(part, value, pointer, probe, depth + 1)
                        probe.isEmpty()
                    }
                if (matches != 1) fail(out, pointer, "oneOf", "must match exactly one shape, matched $matches")
            }
            is NotSchema -> {
                val probe = ArrayList<SchemaViolation>()
                validateInto(schema.inner, value, pointer, probe, depth + 1)
                if (probe.isEmpty()) fail(out, pointer, "not", "must not match ${schema.inner.describe()}")
            }
            is StringSchema -> validateString(schema, value, pointer, out)
            is NumberSchema -> validateNumber(schema, value, pointer, out)
            is BooleanSchema ->
                if (value !is JsonBool) {
                    fail(out, pointer, "type", "expected boolean, got ${typeName(value)}")
                }
            is ArraySchema -> validateArray(schema, value, pointer, out, depth)
            is ObjectSchema -> validateObject(schema, value, pointer, out, depth)
        }
    }

    private fun validateString(
        schema: StringSchema,
        value: JsonValue,
        pointer: String,
        out: MutableList<SchemaViolation>,
    ) {
        if (value !is JsonString) {
            fail(out, pointer, "type", "expected string, got ${typeName(value)}")
            return
        }
        val s = value.value
        schema.minLength?.let { if (s.length < it) fail(out, pointer, "minLength", "length ${s.length} < $it") }
        schema.maxLength?.let { if (s.length > it) fail(out, pointer, "maxLength", "length ${s.length} > $it") }
        schema.pattern?.let {
            if (!Regex(it).containsMatchIn(s)) fail(out, pointer, "pattern", "'$s' does not match /$it/")
        }
        schema.enumValues?.let {
            if (s !in it) fail(out, pointer, "enum", "must be one of ${it.joinToString(", ")}")
        }
        schema.format?.let { format ->
            val problem = Formats.check(format, s)
            if (problem != null) fail(out, pointer, "format", problem)
        }
    }

    private fun validateNumber(
        schema: NumberSchema,
        value: JsonValue,
        pointer: String,
        out: MutableList<SchemaViolation>,
    ) {
        if (value !is JsonNumber) {
            fail(out, pointer, "type", "expected ${if (schema.integer) "integer" else "number"}, got ${typeName(value)}")
            return
        }
        val n = value.value
        if (schema.integer && !value.isIntegral()) fail(out, pointer, "type", "expected integer, got ${value.canonical()}")
        schema.minimum?.let { if (n < it) fail(out, pointer, "minimum", "$n < $it") }
        schema.maximum?.let { if (n > it) fail(out, pointer, "maximum", "$n > $it") }
        schema.exclusiveMinimum?.let { if (n <= it) fail(out, pointer, "exclusiveMinimum", "$n <= $it") }
        schema.exclusiveMaximum?.let { if (n >= it) fail(out, pointer, "exclusiveMaximum", "$n >= $it") }
        schema.multipleOf?.let {
            val quotient = n / it
            if (kotlin.math.abs(quotient - kotlin.math.round(quotient)) > 1e-9) {
                fail(out, pointer, "multipleOf", "$n is not a multiple of $it")
            }
        }
    }

    private fun validateArray(
        schema: ArraySchema,
        value: JsonValue,
        pointer: String,
        out: MutableList<SchemaViolation>,
        depth: Int,
    ) {
        if (value !is JsonArray) {
            fail(out, pointer, "type", "expected array, got ${typeName(value)}")
            return
        }
        schema.minItems?.let { if (value.items.size < it) fail(out, pointer, "minItems", "${value.items.size} items < $it") }
        schema.maxItems?.let { if (value.items.size > it) fail(out, pointer, "maxItems", "${value.items.size} items > $it") }
        if (schema.uniqueItems) {
            val seen = HashSet<String>()
            for (item in value.items) {
                if (!seen.add(item.canonical())) {
                    fail(out, pointer, "uniqueItems", "duplicate item ${item.canonical()}")
                    break
                }
            }
        }
        value.items.forEachIndexed { index, item ->
            validateInto(schema.items, item, "$pointer/$index", out, depth + 1)
        }
    }

    private fun validateObject(
        schema: ObjectSchema,
        value: JsonValue,
        pointer: String,
        out: MutableList<SchemaViolation>,
        depth: Int,
    ) {
        if (value !is JsonObject) {
            fail(out, pointer, "type", "expected object, got ${typeName(value)}")
            return
        }
        for (name in schema.required.sorted()) {
            if (name !in value.fields) {
                fail(out, pointer + JsonPointer.format(listOf(name)), "required", "missing required field '$name'")
            }
        }
        schema.minProperties?.let {
            if (value.fields.size < it) fail(out, pointer, "minProperties", "${value.fields.size} properties < $it")
        }
        schema.maxProperties?.let {
            if (value.fields.size > it) fail(out, pointer, "maxProperties", "${value.fields.size} properties > $it")
        }
        for ((name, fieldValue) in value.fields.entries.sortedBy { it.key }) {
            val childPointer = pointer + JsonPointer.format(listOf(name))
            val propertySchema = schema.properties[name]
            if (propertySchema == null) {
                if (!schema.additionalProperties) {
                    fail(out, childPointer, "additionalProperties", "unknown field '$name'")
                }
            } else {
                validateInto(propertySchema, fieldValue, childPointer, out, depth + 1)
            }
        }
    }

    companion object {
        const val MAX_VIOLATIONS = 50

        fun typeName(value: JsonValue): String =
            when (value) {
                JsonNull -> "null"
                is JsonBool -> "boolean"
                is JsonNumber -> if (value.isIntegral()) "integer" else "number"
                is JsonString -> "string"
                is JsonArray -> "array"
                is JsonObject -> "object"
            }
    }
}

/** String formats understood by the factory; unknown formats are a schema bug. */
object Formats {
    val KNOWN =
        setOf(
            "id",
            "slug",
            "uuid",
            "hex-color",
            "duration",
            "uri",
            "email",
            "date",
            "date-time",
            "timecode",
            "semver",
            "mime-type",
            "language-tag",
        )

    /** Returns a problem description, or null when [value] satisfies [format]. */
    fun check(
        format: String,
        value: String,
    ): String? =
        when (format) {
            "id" ->
                if (value.matches(Regex("[a-z][a-z0-9_]{1,63}"))) {
                    null
                } else {
                    "'$value' is not a factory id (lowercase letters, digits, underscores)"
                }
            "slug" ->
                if (value.matches(Regex("[a-z0-9]+(-[a-z0-9]+)*")) && value.length <= 80) {
                    null
                } else {
                    "'$value' is not a slug"
                }
            "uuid" ->
                if (value.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))) {
                    null
                } else {
                    "'$value' is not a UUID"
                }
            "hex-color" ->
                if (value.matches(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?"))) {
                    null
                } else {
                    "'$value' is not a #RRGGBB or #RRGGBBAA color"
                }
            "duration" ->
                if (parseDurationMs(value) != null) {
                    null
                } else {
                    "'$value' is not a duration like 500ms, 12s, 1m30s"
                }
            "uri" ->
                if (value.matches(Regex("[a-z][a-z0-9+.-]*://[^\\s]+")) || value.matches(Regex("[a-z][a-z0-9+.-]*:[^\\s]+"))) {
                    null
                } else {
                    "'$value' is not a URI"
                }
            "email" ->
                if (value.matches(Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))) {
                    null
                } else {
                    "'$value' is not an email address"
                }
            "date" -> if (isValidDate(value)) null else "'$value' is not a YYYY-MM-DD date"
            "date-time" ->
                if (value.matches(Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?(Z|[+-]\\d{2}:\\d{2})"))) {
                    null
                } else {
                    "'$value' is not an RFC 3339 date-time"
                }
            "timecode" ->
                if (parseTimecodeMs(value) != null) {
                    null
                } else {
                    "'$value' is not a timecode HH:MM:SS.mmm"
                }
            "semver" -> if (SemVer.parse(value) != null) null else "'$value' is not a semantic version"
            "mime-type" ->
                if (value.matches(Regex("[a-z]+/[a-z0-9.+-]+"))) {
                    null
                } else {
                    "'$value' is not a MIME type"
                }
            "language-tag" ->
                if (value.matches(Regex("[a-z]{2,3}(-[A-Z][a-z]{3})?(-[A-Z]{2})?"))) {
                    null
                } else {
                    "'$value' is not a BCP 47 language tag"
                }
            else -> "unknown format '$format'"
        }

    fun isValidDate(value: String): Boolean {
        val match = Regex("(\\d{4})-(\\d{2})-(\\d{2})").matchEntire(value) ?: return false
        val (year, month, day) = match.destructured
        val y = year.toInt()
        val m = month.toInt()
        val d = day.toInt()
        if (m !in 1..12 || d < 1) return false
        val leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
        val daysInMonth =
            when (m) {
                2 -> if (leap) 29 else 28
                4, 6, 9, 11 -> 30
                else -> 31
            }
        return d <= daysInMonth
    }

    /** Parses 500ms / 12s / 1m30s / 2h / 1.5s into milliseconds. */
    fun parseDurationMs(value: String): Long? {
        if (value.isBlank()) return null
        var rest = value.trim()
        var total = 0.0
        var matchedAny = false
        val part = Regex("^(\\d+(?:\\.\\d+)?)(ms|s|m|h)")
        while (rest.isNotEmpty()) {
            val match = part.find(rest) ?: return null
            val amount = match.groupValues[1].toDouble()
            val factor =
                when (match.groupValues[2]) {
                    "ms" -> 1.0
                    "s" -> 1_000.0
                    "m" -> 60_000.0
                    "h" -> 3_600_000.0
                    else -> return null
                }
            total += amount * factor
            matchedAny = true
            rest = rest.substring(match.value.length)
        }
        return if (matchedAny) total.toLong() else null
    }

    fun formatDurationMs(ms: Long): String {
        require(ms >= 0) { "duration must not be negative" }
        if (ms < 1_000) return "${ms}ms"
        val totalSeconds = ms / 1_000
        val millis = ms % 1_000
        val hours = totalSeconds / 3_600
        val minutes = (totalSeconds % 3_600) / 60
        val seconds = totalSeconds % 60
        val sb = StringBuilder()
        if (hours > 0) sb.append("${hours}h")
        if (minutes > 0) sb.append("${minutes}m")
        if (seconds > 0 || sb.isEmpty()) {
            sb.append(seconds)
            if (millis > 0) sb.append(".").append(millis.toString().padStart(3, '0').trimEnd('0'))
            sb.append("s")
        } else if (millis > 0) {
            sb.append("${millis}ms")
        }
        return sb.toString()
    }

    /** Parses HH:MM:SS.mmm (hours optional) into milliseconds. */
    fun parseTimecodeMs(value: String): Long? {
        val match = Regex("(?:(\\d+):)?([0-5]\\d):([0-5]\\d)(?:\\.(\\d{1,3}))?").matchEntire(value) ?: return null
        val hours = match.groupValues[1].ifEmpty { "0" }.toLong()
        val minutes = match.groupValues[2].toLong()
        val seconds = match.groupValues[3].toLong()
        val millis =
            match.groupValues[4]
                .padEnd(3, '0')
                .ifEmpty { "0" }
                .toLong()
        return ((hours * 60 + minutes) * 60 + seconds) * 1_000 + millis
    }

    fun formatTimecodeMs(ms: Long): String {
        require(ms >= 0) { "timecode must not be negative" }
        val hours = ms / 3_600_000
        val minutes = (ms % 3_600_000) / 60_000
        val seconds = (ms % 60_000) / 1_000
        val millis = ms % 1_000
        return "%02d:%02d:%02d.%03d".format(hours, minutes, seconds, millis)
    }
}

/** Semantic version with the comparison rules of semver.org §11. */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: List<String> = emptyList(),
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        compareValuesBy(this, other, SemVer::major, SemVer::minor, SemVer::patch).let {
            if (it != 0) return it
        }
        if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
        if (prerelease.isEmpty()) return 1 // release > prerelease
        if (other.prerelease.isEmpty()) return -1
        for (i in 0 until maxOf(prerelease.size, other.prerelease.size)) {
            val a = prerelease.getOrNull(i) ?: return -1
            val b = other.prerelease.getOrNull(i) ?: return 1
            val aNum = a.toLongOrNull()
            val bNum = b.toLongOrNull()
            val cmp =
                when {
                    aNum != null && bNum != null -> aNum.compareTo(bNum)
                    aNum != null -> -1 // numeric < alphanumeric
                    bNum != null -> 1
                    else -> a.compareTo(b)
                }
            if (cmp != 0) return cmp
        }
        return 0
    }

    fun bumpMajor(): SemVer = SemVer(major + 1, 0, 0)

    fun bumpMinor(): SemVer = SemVer(major, minor + 1, 0)

    fun bumpPatch(): SemVer = SemVer(major, minor, patch + 1)

    /** True when [other] can be served by a client built for this version (same major, not newer minor). */
    fun isCompatibleWith(other: SemVer): Boolean =
        major == other.major && (minor > other.minor || (minor == other.minor && patch >= other.patch))

    override fun toString(): String = "$major.$minor.$patch" + if (prerelease.isEmpty()) "" else "-" + prerelease.joinToString(".")

    companion object {
        fun parse(text: String): SemVer? {
            val match =
                Regex("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?")
                    .matchEntire(text) ?: return null
            val prerelease = match.groupValues[4].takeIf { it.isNotEmpty() }?.split(".") ?: emptyList()
            if (prerelease.any { it.isEmpty() }) return null
            return SemVer(
                match.groupValues[1].toInt(),
                match.groupValues[2].toInt(),
                match.groupValues[3].toInt(),
                prerelease,
            )
        }
    }
}

/** Fluent builders so catalog definitions read like a table, not a tree of constructors. */
object S {
    fun str(description: String? = null): StringSchema = StringSchema(description = description)

    fun id(description: String? = null): StringSchema =
        StringSchema(format = "id", minLength = 2, maxLength = 64, description = description)

    fun slug(description: String? = null): StringSchema = StringSchema(format = "slug", maxLength = 80, description = description)

    fun text(
        maxLength: Int = 4_000,
        description: String? = null,
    ): StringSchema = StringSchema(maxLength = maxLength, description = description)

    fun color(description: String? = null): StringSchema = StringSchema(format = "hex-color", description = description)

    fun duration(description: String? = null): StringSchema = StringSchema(format = "duration", description = description)

    fun uri(description: String? = null): StringSchema = StringSchema(format = "uri", maxLength = 2_048, description = description)

    fun enumOf(
        vararg values: String,
        description: String? = null,
    ): StringSchema = StringSchema(enumValues = values.toList(), description = description)

    fun int(
        min: Long? = null,
        max: Long? = null,
        default: Long? = null,
        description: String? = null,
    ): NumberSchema =
        NumberSchema(
            integer = true,
            minimum = min?.toDouble(),
            maximum = max?.toDouble(),
            default = default?.toDouble(),
            description = description,
        )

    fun num(
        min: Double? = null,
        max: Double? = null,
        default: Double? = null,
        description: String? = null,
    ): NumberSchema = NumberSchema(minimum = min, maximum = max, default = default, description = description)

    fun bool(
        default: Boolean? = null,
        description: String? = null,
    ): BooleanSchema = BooleanSchema(default = default, description = description)

    fun arr(
        items: Schema,
        min: Int? = null,
        max: Int? = null,
        unique: Boolean = false,
        description: String? = null,
    ): ArraySchema = ArraySchema(items, min, max, unique, description)

    fun obj(
        vararg properties: Pair<String, Schema>,
        required: Set<String> = properties.map { it.first }.toSet(),
        additional: Boolean = false,
        description: String? = null,
    ): ObjectSchema = ObjectSchema(mapOf(*properties), required, additional, description = description)

    fun optObj(
        vararg properties: Pair<String, Schema>,
        description: String? = null,
    ): ObjectSchema = ObjectSchema(mapOf(*properties), emptySet(), false, description = description)

    fun nullable(inner: Schema): NullableSchema = NullableSchema(inner)

    fun ref(name: String): RefSchema = RefSchema(name)
}

/**
 * Applies declared defaults to an arguments object (recursively for nested
 * objects). Models routinely omit fields that have defaults; materializing
 * them before fingerprinting makes idempotency and audit see the effective
 * call, not the abbreviated one.
 */
object Defaults {
    fun apply(
        schema: Schema,
        value: JsonValue,
        defs: Map<String, Schema> = emptyMap(),
    ): JsonValue =
        when (schema) {
            is RefSchema -> defs[schema.name]?.let { apply(it, value, defs) } ?: value
            is NullableSchema -> if (value == JsonNull) value else apply(schema.inner, value, defs)
            is ObjectSchema -> {
                if (value !is JsonObject) {
                    value
                } else {
                    val fields = value.fields.toMutableMap()
                    for ((name, propertySchema) in schema.properties) {
                        val present = fields[name]
                        if (present == null) {
                            defaultOf(propertySchema, defs)?.let { fields[name] = it }
                        } else {
                            fields[name] = apply(propertySchema, present, defs)
                        }
                    }
                    JsonObject(fields)
                }
            }
            is ArraySchema ->
                if (value is JsonArray) {
                    JsonArray(value.items.map { apply(schema.items, it, defs) })
                } else {
                    value
                }
            else -> value
        }

    fun defaultOf(
        schema: Schema,
        defs: Map<String, Schema> = emptyMap(),
    ): JsonValue? =
        when (schema) {
            is StringSchema -> schema.default?.let { jStr(it) }
            is NumberSchema -> schema.default?.let { jNum(it) }
            is BooleanSchema -> schema.default?.let { jBool(it) }
            is RefSchema -> defs[schema.name]?.let { defaultOf(it, defs) }
            is ObjectSchema -> {
                // An object default exists only when every required field has one.
                val fields = LinkedHashMap<String, JsonValue>()
                var complete = true
                for (name in schema.required) {
                    val d = schema.properties[name]?.let { defaultOf(it, defs) }
                    if (d == null) {
                        complete = false
                        break
                    }
                    fields[name] = d
                }
                if (complete && fields.isNotEmpty()) JsonObject(fields) else null
            }
            else -> null
        }
}

/** Generates a minimal valid example value for a schema; used in skill docs and conformance tests. */
object SchemaExamples {
    fun example(
        schema: Schema,
        defs: Map<String, Schema> = emptyMap(),
        depth: Int = 0,
    ): JsonValue {
        if (depth > 16) return JsonNull
        return when (schema) {
            AnySchema -> JsonObject.EMPTY
            is RefSchema -> defs[schema.name]?.let { example(it, defs, depth + 1) } ?: jStr(schema.name)
            is ConstSchema -> schema.value
            is EnumSchema -> schema.values.first()
            is NullableSchema -> example(schema.inner, defs, depth + 1)
            is AllOfSchema ->
                schema.parts.fold(JsonObject.EMPTY as JsonValue) { acc, part ->
                    val next = example(part, defs, depth + 1)
                    if (acc is JsonObject && next is JsonObject) acc.merge(next) else next
                }
            is AnyOfSchema -> example(schema.parts.first(), defs, depth + 1)
            is OneOfSchema -> example(schema.parts.first(), defs, depth + 1)
            is NotSchema -> jStr("example")
            is BooleanSchema -> jBool(schema.default ?: true)
            is NumberSchema -> {
                val base = schema.default ?: schema.minimum ?: schema.exclusiveMinimum?.plus(1) ?: 1.0
                val clamped = schema.maximum?.let { minOf(base, it) } ?: base
                if (schema.integer) jNum(clamped.toLong()) else jNum(clamped)
            }
            is StringSchema -> jStr(stringExample(schema))
            is ArraySchema -> {
                val count = maxOf(schema.minItems ?: 1, 1)
                JsonArray((0 until count).map { example(schema.items, defs, depth + 1) })
            }
            is ObjectSchema -> {
                val fields = LinkedHashMap<String, JsonValue>()
                for (name in schema.required.sorted()) {
                    fields[name] = example(schema.properties.getValue(name), defs, depth + 1)
                }
                JsonObject(fields)
            }
        }
    }

    private fun stringExample(schema: StringSchema): String {
        schema.default?.let { return it }
        schema.examples.firstOrNull()?.let { return it }
        schema.enumValues?.firstOrNull()?.let { return it }
        val base =
            when (schema.format) {
                "id" -> "example_id"
                "slug" -> "example-slug"
                "uuid" -> "00000000-0000-4000-8000-000000000001"
                "hex-color" -> "#FFC300"
                "duration" -> "12s"
                "uri" -> "videostudio://example"
                "email" -> "creator@example.com"
                "date" -> "2026-12-30"
                "date-time" -> "2026-12-30T12:00:00Z"
                "timecode" -> "00:00:12.000"
                "semver" -> "1.0.0"
                "mime-type" -> "video/mp4"
                "language-tag" -> "es-AR"
                else -> "example"
            }
        val min = schema.minLength ?: 0
        val padded = if (base.length < min) base + "x".repeat(min - base.length) else base
        val max = schema.maxLength
        return if (max != null && padded.length > max) padded.take(max) else padded
    }
}
