package com.rotalex.videostudio.core.engine.mcp

/**
 * JSON-Schema subset used to declare MCP tool inputs and to validate calls.
 *
 * The subset is intentionally small (objects, arrays, strings, numbers,
 * booleans, enums, ranges, lengths, patterns, required fields, closed
 * objects) but complete for the engine's ~10 tools. Schemas serialize to
 * standard JSON Schema for `tools/list`, and validation reports every
 * violation with a JSON-pointer-like path instead of stopping at the first.
 */

/** A declarative input schema for one tool argument (or a nested value). */
public sealed interface McpSchema {
    /** Human description shown to the calling model; required, never blank. */
    public val description: String

    /** JSON Schema type name. */
    public val typeName: String

    /** Serializes to JSON Schema (draft 2020-12 subset). */
    public fun toJsonSchema(): JsonValue.Obj

    /** String with optional length bounds, pattern, and enum of allowed values. */
    public data class Str(
        override val description: String,
        public val minLength: Int = 0,
        public val maxLength: Int = 4096,
        public val pattern: String? = null,
        public val enumValues: List<String>? = null,
        public val default: String? = null,
    ) : McpSchema {
        init {
            require(description.isNotBlank()) { "schema description must not be blank" }
            require(minLength >= 0 && maxLength >= minLength) { "invalid length bounds" }
            if (enumValues != null) {
                require(enumValues.isNotEmpty() && enumValues.distinct().size == enumValues.size) {
                    "enumValues must be non-empty and distinct"
                }
                if (default != null) require(default in enumValues) { "default must be in enumValues" }
            }
            if (pattern != null) Regex(pattern) // fail fast on an invalid pattern
        }

        override val typeName: String get() = "string"

        override fun toJsonSchema(): JsonValue.Obj {
            var obj =
                jsonObjOf(
                    "type" to JsonValue.Str("string"),
                    "description" to JsonValue.Str(description),
                )
            if (minLength > 0) obj = obj.with("minLength", JsonValue.Num.of(minLength))
            obj = obj.with("maxLength", JsonValue.Num.of(maxLength))
            if (pattern != null) obj = obj.with("pattern", JsonValue.Str(pattern))
            if (enumValues != null) {
                obj = obj.with("enum", JsonValue.Arr(enumValues.map { JsonValue.Str(it) }))
            }
            if (default != null) obj = obj.with("default", JsonValue.Str(default))
            return obj
        }
    }

    /** Number (integer when [integer] is set) with optional inclusive bounds. */
    public data class Num(
        override val description: String,
        public val integer: Boolean = false,
        public val minimum: Double? = null,
        public val maximum: Double? = null,
        public val default: Double? = null,
    ) : McpSchema {
        init {
            require(description.isNotBlank()) { "schema description must not be blank" }
            if (minimum != null && maximum != null) {
                require(minimum <= maximum) { "minimum must not exceed maximum" }
            }
            if (default != null) {
                if (minimum != null) require(default >= minimum) { "default below minimum" }
                if (maximum != null) require(default <= maximum) { "default above maximum" }
                if (integer) require(default == Math.floor(default)) { "integer default must be integral" }
            }
        }

        override val typeName: String get() = if (integer) "integer" else "number"

        override fun toJsonSchema(): JsonValue.Obj {
            var obj =
                jsonObjOf(
                    "type" to JsonValue.Str(typeName),
                    "description" to JsonValue.Str(description),
                )
            if (minimum != null) obj = obj.with("minimum", JsonValue.Num(minimum))
            if (maximum != null) obj = obj.with("maximum", JsonValue.Num(maximum))
            if (default != null) obj = obj.with("default", JsonValue.Num(default))
            return obj
        }
    }

    /** Boolean flag. */
    public data class Bool(
        override val description: String,
        public val default: Boolean? = null,
    ) : McpSchema {
        init {
            require(description.isNotBlank()) { "schema description must not be blank" }
        }

        override val typeName: String get() = "boolean"

        override fun toJsonSchema(): JsonValue.Obj {
            var obj =
                jsonObjOf(
                    "type" to JsonValue.Str("boolean"),
                    "description" to JsonValue.Str(description),
                )
            if (default != null) obj = obj.with("default", JsonValue.Bool(default))
            return obj
        }
    }

    /** Array of [items] with size bounds. */
    public data class Arr(
        override val description: String,
        public val items: McpSchema,
        public val minItems: Int = 0,
        public val maxItems: Int = 256,
        public val uniqueItems: Boolean = false,
    ) : McpSchema {
        init {
            require(description.isNotBlank()) { "schema description must not be blank" }
            require(minItems >= 0 && maxItems >= minItems) { "invalid item bounds" }
        }

        override val typeName: String get() = "array"

        override fun toJsonSchema(): JsonValue.Obj {
            var obj =
                jsonObjOf(
                    "type" to JsonValue.Str("array"),
                    "description" to JsonValue.Str(description),
                    "items" to items.toJsonSchema(),
                    "maxItems" to JsonValue.Num.of(maxItems),
                )
            if (minItems > 0) obj = obj.with("minItems", JsonValue.Num.of(minItems))
            if (uniqueItems) obj = obj.with("uniqueItems", JsonValue.Bool(true))
            return obj
        }
    }

    /**
     * Object with named [properties]. Closed by default: unknown keys are a
     * validation error, which keeps model hallucinations from silently
     * reaching the engine.
     */
    public data class Obj(
        override val description: String,
        public val properties: Map<String, McpSchema>,
        public val required: Set<String> = emptySet(),
        public val additionalProperties: Boolean = false,
    ) : McpSchema {
        init {
            require(description.isNotBlank()) { "schema description must not be blank" }
            require(required.all { it in properties }) { "required keys must be declared properties" }
            require(properties.keys.all { NAME_PATTERN.matches(it) }) {
                "property names must match ${NAME_PATTERN.pattern}"
            }
        }

        override val typeName: String get() = "object"

        override fun toJsonSchema(): JsonValue.Obj {
            val props = LinkedHashMap<String, JsonValue>()
            for ((name, schema) in properties) props[name] = schema.toJsonSchema()
            var obj =
                jsonObjOf(
                    "type" to JsonValue.Str("object"),
                    "description" to JsonValue.Str(description),
                    "properties" to JsonValue.Obj(props),
                    "additionalProperties" to JsonValue.Bool(additionalProperties),
                )
            if (required.isNotEmpty()) {
                val ordered = properties.keys.filter { it in required }
                obj = obj.with("required", JsonValue.Arr(ordered.map { JsonValue.Str(it) }))
            }
            return obj
        }

        public companion object {
            /** Allowed argument names: camelCase identifiers. */
            public val NAME_PATTERN: Regex = Regex("[a-z][a-zA-Z0-9]{0,63}")
        }
    }

    /** Any JSON value (escape hatch for free-form metadata; size-capped by validation). */
    public data class AnyValue(
        override val description: String,
        public val maxNodes: Int = 512,
    ) : McpSchema {
        init {
            require(description.isNotBlank()) { "schema description must not be blank" }
            require(maxNodes >= 1) { "maxNodes must be positive" }
        }

        override val typeName: String get() = "any"

        override fun toJsonSchema(): JsonValue.Obj =
            jsonObjOf(
                "description" to JsonValue.Str(description),
            )
    }
}

/** One validation violation: where, what was expected, what arrived. */
public data class ValidationIssue(
    public val path: String,
    public val expected: String,
    public val actual: String,
) {
    /** JSON form used in error `data`. */
    public fun toJson(): JsonValue.Obj =
        jsonObjOf(
            "path" to JsonValue.Str(path),
            "expected" to JsonValue.Str(expected),
            "actual" to JsonValue.Str(actual),
        )

    override fun toString(): String = "$path: expected $expected, got $actual"
}

/** Result of validating a value against a schema. */
public sealed interface ValidationResult {
    /** Valid; [value] has defaults applied for absent optional fields. */
    public data class Valid(
        public val value: JsonValue,
    ) : ValidationResult

    /** Invalid; [issues] lists every violation found (capped, see validator). */
    public data class Invalid(
        public val issues: List<ValidationIssue>,
    ) : ValidationResult {
        /** Converts to the typed JSON-RPC error sent to the client. */
        public fun toRpcError(tool: String): JsonRpcError =
            JsonRpcError(
                RpcErrorCodes.VALIDATION_FAILED,
                "Validation failed for tool '$tool': ${issues.firstOrNull()?.toString() ?: "unknown"}" +
                    if (issues.size > 1) " (+${issues.size - 1} more)" else "",
                jsonObjOf(
                    "tool" to JsonValue.Str(tool),
                    "issues" to JsonValue.Arr(issues.map { it.toJson() }),
                ),
            )
    }
}

/**
 * Validates values against [McpSchema]s, applying declared defaults.
 * Collects up to [maxIssues] violations so a caller can fix everything in
 * one round-trip instead of playing whack-a-mole.
 */
public class SchemaValidator(
    private val maxIssues: Int = 32,
) {
    init {
        require(maxIssues >= 1) { "maxIssues must be positive" }
    }

    /** Validates [value] against [schema]; [rootPath] prefixes issue paths (`$` by default). */
    public fun validate(
        schema: McpSchema,
        value: JsonValue,
        rootPath: String = "$",
    ): ValidationResult {
        val issues = ArrayList<ValidationIssue>()
        val normalized = validateInto(schema, value, rootPath, issues)
        return if (issues.isEmpty()) {
            ValidationResult.Valid(normalized)
        } else {
            ValidationResult.Invalid(issues.take(maxIssues))
        }
    }

    private fun issue(
        issues: MutableList<ValidationIssue>,
        path: String,
        expected: String,
        actual: String,
    ) {
        if (issues.size < maxIssues) issues.add(ValidationIssue(path, expected, actual))
    }

    private fun describe(value: JsonValue): String =
        when (value) {
            JsonValue.Null -> "null"
            is JsonValue.Bool -> "boolean ${value.value}"
            is JsonValue.Num -> "number ${JsonWriter.formatNumber(value.value)}"
            is JsonValue.Str -> "string of length ${value.value.length}"
            is JsonValue.Arr -> "array of ${value.size} items"
            is JsonValue.Obj -> "object with keys ${value.keys.sorted()}"
        }

    private fun validateInto(
        schema: McpSchema,
        value: JsonValue,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): JsonValue =
        when (schema) {
            is McpSchema.Str -> validateString(schema, value, path, issues)
            is McpSchema.Num -> validateNumber(schema, value, path, issues)
            is McpSchema.Bool -> {
                if (value !is JsonValue.Bool) {
                    issue(issues, path, "boolean", describe(value))
                }
                value
            }
            is McpSchema.Arr -> validateArray(schema, value, path, issues)
            is McpSchema.Obj -> validateObject(schema, value, path, issues)
            is McpSchema.AnyValue -> {
                val nodes = value.nodeCount()
                if (nodes > schema.maxNodes) {
                    issue(issues, path, "at most ${schema.maxNodes} JSON nodes", "$nodes nodes")
                }
                value
            }
        }

    private fun validateString(
        schema: McpSchema.Str,
        value: JsonValue,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): JsonValue {
        val str = (value as? JsonValue.Str)?.value
        if (str == null) {
            issue(issues, path, "string", describe(value))
            return value
        }
        if (str.length < schema.minLength) {
            issue(issues, path, "string of at least ${schema.minLength} chars", "string of length ${str.length}")
        }
        if (str.length > schema.maxLength) {
            issue(issues, path, "string of at most ${schema.maxLength} chars", "string of length ${str.length}")
        }
        if (schema.pattern != null && !Regex(schema.pattern).containsMatchIn(str)) {
            issue(issues, path, "string matching /${schema.pattern}/", "string \"$str\"")
        }
        if (schema.enumValues != null && str !in schema.enumValues) {
            issue(issues, path, "one of ${schema.enumValues}", "string \"$str\"")
        }
        return value
    }

    private fun validateNumber(
        schema: McpSchema.Num,
        value: JsonValue,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): JsonValue {
        val num = value as? JsonValue.Num
        if (num == null) {
            issue(issues, path, schema.typeName, describe(value))
            return value
        }
        if (schema.integer && !num.isIntegral) {
            issue(issues, path, "integer", describe(value))
        }
        if (schema.minimum != null && num.value < schema.minimum) {
            issue(issues, path, ">= ${JsonWriter.formatNumber(schema.minimum)}", describe(value))
        }
        if (schema.maximum != null && num.value > schema.maximum) {
            issue(issues, path, "<= ${JsonWriter.formatNumber(schema.maximum)}", describe(value))
        }
        return value
    }

    private fun validateArray(
        schema: McpSchema.Arr,
        value: JsonValue,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): JsonValue {
        val arr = value as? JsonValue.Arr
        if (arr == null) {
            issue(issues, path, "array", describe(value))
            return value
        }
        if (arr.size < schema.minItems) {
            issue(issues, path, "at least ${schema.minItems} items", "${arr.size} items")
        }
        if (arr.size > schema.maxItems) {
            issue(issues, path, "at most ${schema.maxItems} items", "${arr.size} items")
        }
        if (schema.uniqueItems) {
            val seen = HashSet<String>()
            arr.items.forEachIndexed { index, item ->
                if (!seen.add(JsonWriter.canonical(item))) {
                    issue(issues, "$path[$index]", "unique item", "duplicate of an earlier item")
                }
            }
        }
        val normalized =
            arr.items.mapIndexed { index, item ->
                validateInto(schema.items, item, "$path[$index]", issues)
            }
        return JsonValue.Arr(normalized)
    }

    private fun validateObject(
        schema: McpSchema.Obj,
        value: JsonValue,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): JsonValue {
        val obj = value as? JsonValue.Obj
        if (obj == null) {
            issue(issues, path, "object", describe(value))
            return value
        }
        if (!schema.additionalProperties) {
            for (key in obj.keys) {
                if (key !in schema.properties) {
                    issue(
                        issues,
                        "$path.$key",
                        "no unknown properties (allowed: ${schema.properties.keys.sorted()})",
                        "unknown property",
                    )
                }
            }
        }
        val out = LinkedHashMap<String, JsonValue>()
        for ((name, propertySchema) in schema.properties) {
            val present = obj[name]
            when {
                present != null -> out[name] = validateInto(propertySchema, present, "$path.$name", issues)
                name in schema.required ->
                    issue(issues, "$path.$name", "required ${propertySchema.typeName}", "missing")
                else -> defaultOf(propertySchema)?.let { out[name] = it }
            }
        }
        if (schema.additionalProperties) {
            for ((key, member) in obj.members) {
                if (key !in out) out[key] = member
            }
        }
        return JsonValue.Obj(out)
    }

    private fun defaultOf(schema: McpSchema): JsonValue? =
        when (schema) {
            is McpSchema.Str -> schema.default?.let { JsonValue.Str(it) }
            is McpSchema.Num -> schema.default?.let { JsonValue.Num(it) }
            is McpSchema.Bool -> schema.default?.let { JsonValue.Bool(it) }
            is McpSchema.Arr, is McpSchema.Obj, is McpSchema.AnyValue -> null
        }
}

/** Typed accessors over a validated arguments object; throw [JsonRpcException] on misuse. */
public class ToolArguments(
    public val obj: JsonValue.Obj,
) {
    /** Required string argument. */
    public fun string(name: String): String = obj[name]?.asStringOrNull() ?: throw missing(name, "string")

    /** Optional string argument. */
    public fun stringOrNull(name: String): String? = obj[name]?.asStringOrNull()

    /** String argument with fallback when absent. */
    public fun string(
        name: String,
        fallback: String,
    ): String = stringOrNull(name) ?: fallback

    /** Required integer argument. */
    public fun int(name: String): Int = (obj[name] as? JsonValue.Num)?.asIntOrNull() ?: throw missing(name, "integer")

    /** Integer argument with fallback when absent. */
    public fun int(
        name: String,
        fallback: Int,
    ): Int = (obj[name] as? JsonValue.Num)?.asIntOrNull() ?: fallback

    /** Required long argument. */
    public fun long(name: String): Long = (obj[name] as? JsonValue.Num)?.asLongOrNull() ?: throw missing(name, "integer")

    /** Long argument with fallback when absent. */
    public fun long(
        name: String,
        fallback: Long,
    ): Long = (obj[name] as? JsonValue.Num)?.asLongOrNull() ?: fallback

    /** Required double argument. */
    public fun double(name: String): Double = (obj[name] as? JsonValue.Num)?.value ?: throw missing(name, "number")

    /** Double argument with fallback when absent. */
    public fun double(
        name: String,
        fallback: Double,
    ): Double = (obj[name] as? JsonValue.Num)?.value ?: fallback

    /** Required boolean argument. */
    public fun boolean(name: String): Boolean = obj[name]?.asBooleanOrNull() ?: throw missing(name, "boolean")

    /** Boolean argument with fallback when absent. */
    public fun boolean(
        name: String,
        fallback: Boolean,
    ): Boolean = obj[name]?.asBooleanOrNull() ?: fallback

    /** Required array argument. */
    public fun array(name: String): List<JsonValue> = (obj[name] as? JsonValue.Arr)?.items ?: throw missing(name, "array")

    /** Array argument, empty when absent. */
    public fun arrayOrEmpty(name: String): List<JsonValue> = (obj[name] as? JsonValue.Arr)?.items ?: emptyList()

    /** String array argument; non-string items are a validation-style error. */
    public fun stringList(name: String): List<String> =
        arrayOrEmpty(name).mapIndexed { index, item ->
            item.asStringOrNull()
                ?: throw JsonRpcException(
                    JsonRpcError.invalidParams("$name[$index] must be a string"),
                )
        }

    /** Required nested object argument. */
    public fun obj(name: String): ToolArguments = (obj[name] as? JsonValue.Obj)?.let { ToolArguments(it) } ?: throw missing(name, "object")

    /** Nested object argument or null. */
    public fun objOrNull(name: String): ToolArguments? = (obj[name] as? JsonValue.Obj)?.let { ToolArguments(it) }

    /** True when the argument is present (after defaults). */
    public operator fun contains(name: String): Boolean = name in obj

    private fun missing(
        name: String,
        type: String,
    ): JsonRpcException =
        JsonRpcException(
            JsonRpcError.invalidParams("argument '$name' must be a $type"),
        )
}
