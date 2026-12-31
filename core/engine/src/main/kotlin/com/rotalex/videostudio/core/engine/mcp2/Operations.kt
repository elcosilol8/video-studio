package com.rotalex.videostudio.core.engine.mcp2

/**
 * Operation descriptors: the contract between the factory and an AI client.
 *
 * One descriptor drives everything the surface needs — tools/list output,
 * argument validation, permission checks, dry-run planning, cost estimation,
 * approval policy, skill documentation and conformance tests. Keeping those
 * derivations from a single declaration is what prevents the classic drift
 * where the docs promise one thing and the handler does another.
 */

/** MCP tool annotations (hints for clients; never a substitute for policy). */
data class ToolAnnotations(
    val readOnlyHint: Boolean,
    val destructiveHint: Boolean,
    val idempotentHint: Boolean,
    val openWorldHint: Boolean,
) {
    fun toJson(): JsonObject =
        jObj(
            "readOnlyHint" to jBool(readOnlyHint),
            "destructiveHint" to jBool(destructiveHint),
            "idempotentHint" to jBool(idempotentHint),
            "openWorldHint" to jBool(openWorldHint),
        )

    companion object {
        fun forRisk(
            tier: RiskTier,
            idempotent: Boolean,
        ): ToolAnnotations =
            ToolAnnotations(
                readOnlyHint = tier == RiskTier.READ,
                destructiveHint = tier == RiskTier.DESTRUCTIVE || tier == RiskTier.ADMIN,
                idempotentHint = idempotent,
                openWorldHint = tier == RiskTier.PUBLISH,
            )
    }
}

/** How an operation's cost scales, for quota and dry-run estimates. */
sealed interface CostModel {
    /** Estimated cost units for these arguments; deterministic, no I/O. */
    fun estimate(args: JsonObject): Long

    fun describe(): String

    data class Fixed(
        val units: Long,
    ) : CostModel {
        override fun estimate(args: JsonObject): Long = units

        override fun describe(): String = "$units units per call"
    }

    /** Base cost plus per-item cost of an array argument. */
    data class PerItem(
        val base: Long,
        val perItem: Long,
        val arrayField: String,
    ) : CostModel {
        override fun estimate(args: JsonObject): Long {
            val count = args.arr(arrayField)?.items?.size ?: 0
            return base + perItem * count
        }

        override fun describe(): String = "$base + $perItem per item in '$arrayField'"
    }

    /** Render-style cost: proportional to frames = duration × fps × resolution factor. */
    data class RenderFrames(
        val unitsPerMegapixelSecond: Double,
        val durationField: String = "durationMs",
        val widthField: String = "width",
        val heightField: String = "height",
    ) : CostModel {
        override fun estimate(args: JsonObject): Long {
            val durationMs = args.long(durationField) ?: 45_000L
            val width = args.int(widthField) ?: 1080
            val height = args.int(heightField) ?: 1920
            val megapixels = width.toDouble() * height.toDouble() / 1_000_000.0
            val seconds = durationMs / 1_000.0
            return maxOf(1L, (megapixels * seconds * unitsPerMegapixelSecond).toLong())
        }

        override fun describe(): String = "$unitsPerMegapixelSecond units per megapixel-second"
    }

    /** Text-generation style cost proportional to input characters. */
    data class PerCharacter(
        val base: Long,
        val unitsPerThousandChars: Long,
        val textField: String,
    ) : CostModel {
        override fun estimate(args: JsonObject): Long {
            val chars = args.string(textField)?.length ?: 0
            return base + unitsPerThousandChars * ((chars + 999) / 1000)
        }

        override fun describe(): String = "$base + $unitsPerThousandChars per 1000 chars in '$textField'"
    }
}

/** Side-effect categories a dry-run plan can report. */
enum class EffectKind {
    CREATE,
    UPDATE,
    DELETE,
    ENQUEUE,
    PUBLISH,
    NOTIFY,
    CHARGE,
    READ,
}

data class PlannedEffect(
    val kind: EffectKind,
    val resourceType: String,
    /** Null when the id is assigned at apply time. */
    val resourceId: String?,
    val summary: String,
    /** Field-level changes for UPDATE effects, when known before applying. */
    val changes: List<JsonChange> = emptyList(),
    val reversible: Boolean = true,
    /** Operation that undoes this effect, when one exists. */
    val compensationTool: String? = null,
) {
    fun toJson(): JsonObject =
        jObj(
            "kind" to jStr(kind.name.lowercase()),
            "resourceType" to jStr(resourceType),
            "resourceId" to resourceId.toJson(),
            "summary" to jStr(summary),
            "reversible" to jBool(reversible),
            "compensationTool" to compensationTool.toJson(),
            "changes" to
                JsonArray(
                    changes.map {
                        jObj(
                            "pointer" to jStr(it.pointer),
                            "kind" to jStr(it.kind.name.lowercase()),
                            "before" to (it.before ?: JsonNull),
                            "after" to (it.after ?: JsonNull),
                        )
                    },
                ),
        )
}

/**
 * Full declaration of one callable operation.
 *
 * [name] uses dot notation (`videos.create`); the MCP tool name is the same
 * string, which clients accept and models read well. [sinceVersion] and
 * [deprecatedIn] drive compatibility checks and skill generation.
 */
data class OperationDescriptor(
    val name: String,
    val title: String,
    val description: String,
    val scope: Scope,
    val riskTier: RiskTier,
    val inputSchema: ObjectSchema,
    val outputSchema: ObjectSchema? = null,
    val costModel: CostModel = CostModel.Fixed(1),
    val idempotent: Boolean = false,
    /** True when the handler supports a faithful dry-run plan. */
    val supportsDryRun: Boolean = true,
    /** Argument naming the project this call touches, for project-scoped grants. */
    val projectIdField: String? = "projectId",
    val sinceVersion: SemVer = SemVer(1, 0, 0),
    val deprecatedIn: SemVer? = null,
    val replacedBy: String? = null,
    val tags: Set<String> = emptySet(),
    /** Worked example arguments; validated against the schema in tests. */
    val exampleArgs: JsonObject? = null,
    /** Preconditions a model should check first, rendered into the skill. */
    val preconditions: List<String> = emptyList(),
    /** Common failure codes and what to do about them. */
    val failureModes: Map<String, String> = emptyMap(),
) {
    init {
        require(name.matches(Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+"))) {
            "operation name must be dot notation like videos.create, got '$name'"
        }
        require(title.isNotBlank() && description.isNotBlank()) { "operation $name needs title and description" }
        require(description.length >= 30) {
            "operation $name description is too short to guide a model (${description.length} chars)"
        }
        if (deprecatedIn != null) {
            require(replacedBy != null) { "deprecated operation $name must name its replacement" }
        }
        if (riskTier == RiskTier.READ) {
            require(idempotent) { "read operation $name must be idempotent" }
        }
    }

    val annotations: ToolAnnotations get() = ToolAnnotations.forRisk(riskTier, idempotent)
    val isReadOnly: Boolean get() = riskTier == RiskTier.READ
    val needsApprovalByDefault: Boolean
        get() = riskTier == RiskTier.DESTRUCTIVE || riskTier == RiskTier.PUBLISH || riskTier == RiskTier.ADMIN

    fun projectIdOf(args: JsonObject): String? = projectIdField?.let { args.string(it) }

    /** MCP tools/list entry. */
    fun toToolJson(): JsonObject {
        val fields =
            linkedMapOf<String, JsonValue>(
                "name" to jStr(name),
                "title" to jStr(title),
                "description" to jStr(description),
                "inputSchema" to inputSchema.toJson(),
                "annotations" to annotations.toJson(),
            )
        outputSchema?.let { fields["outputSchema"] = it.toJson() }
        fields["_meta"] =
            jObj(
                "scope" to jStr(scope.toString()),
                "riskTier" to jStr(riskTier.label),
                "costModel" to jStr(costModel.describe()),
                "supportsDryRun" to jBool(supportsDryRun),
                "sinceVersion" to jStr(sinceVersion.toString()),
                "deprecatedIn" to (deprecatedIn?.toString()).toJson(),
                "replacedBy" to replacedBy.toJson(),
                "tags" to tags.sorted().toJsonArray(),
            )
        return JsonObject(fields)
    }

    fun validateArgs(args: JsonObject): ValidationResult = SchemaValidator().validate(inputSchema, args)

    /** Arguments with schema defaults materialized. */
    fun effectiveArgs(args: JsonObject): JsonObject = Defaults.apply(inputSchema, args) as JsonObject
}

/** Registry of operations with lookup, filtering and integrity checks. */
class OperationRegistry(
    operations: List<OperationDescriptor>,
) {
    private val byName: Map<String, OperationDescriptor>

    init {
        val duplicates = operations.groupBy { it.name }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "duplicate operation names: $duplicates" }
        byName = operations.associateBy { it.name }
        // Cross-reference integrity: replacements must exist.
        for (op in operations) {
            val replacement = op.replacedBy
            if (replacement != null) {
                require(replacement in byName) {
                    "operation ${op.name} is replacedBy unknown operation $replacement"
                }
            }
            // Example args must actually validate; a broken example teaches the model wrong.
            op.exampleArgs?.let { example ->
                val result = op.validateArgs(example)
                require(result.isValid) {
                    "example args for ${op.name} do not validate: ${result.summary()}"
                }
            }
        }
    }

    val size: Int get() = byName.size

    fun get(name: String): OperationDescriptor? = byName[name]

    fun require(name: String): OperationDescriptor =
        byName[name]
            ?: throw McpFailure(
                ErrorKind.METHOD_NOT_FOUND,
                "unknown_tool",
                "tool '$name' does not exist",
                details = jObj("tool" to jStr(name), "suggestions" to suggestionsFor(name).toJsonArray()),
                hint = "Call tools/list to see the available tools; do not invent tool names.",
            )

    fun all(): List<OperationDescriptor> = byName.values.sortedBy { it.name }

    fun byTag(tag: String): List<OperationDescriptor> = all().filter { tag in it.tags }

    fun byRiskTier(tier: RiskTier): List<OperationDescriptor> = all().filter { it.riskTier == tier }

    fun byScope(scope: Scope): List<OperationDescriptor> = all().filter { it.scope == scope }

    fun readOnly(): List<OperationDescriptor> = all().filter { it.isReadOnly }

    fun deprecated(): List<OperationDescriptor> = all().filter { it.deprecatedIn != null }

    fun namespaces(): Set<String> = all().map { it.name.substringBefore('.') }.toSortedSet()

    /** Operations available at [version] (introduced and not yet removed). */
    fun availableAt(version: SemVer): List<OperationDescriptor> =
        all().filter {
            it.sinceVersion <= version && (it.deprecatedIn == null || version < it.deprecatedIn)
        }

    /** Edit-distance suggestions for a mistyped tool name. */
    fun suggestionsFor(
        name: String,
        max: Int = 3,
    ): List<String> =
        byName.keys
            .map { it to levenshtein(name, it) }
            .filter { it.second <= maxOf(2, name.length / 3) }
            .sortedWith(compareBy({ it.second }, { it.first }))
            .take(max)
            .map { it.first }

    /** Integrity report used by conformance tests and the skill generator. */
    fun integrityReport(): RegistryReport {
        val problems = ArrayList<String>()
        for (op in all()) {
            if (op.exampleArgs == null && !op.isReadOnly) {
                problems.add("${op.name}: write operation without example args")
            }
            if (!op.supportsDryRun && op.riskTier.level >= RiskTier.EXPENSIVE.level) {
                problems.add("${op.name}: expensive/destructive operation without dry-run support")
            }
            if (op.failureModes.isEmpty()) {
                problems.add("${op.name}: no documented failure modes")
            }
            val unknownFormats = collectFormats(op.inputSchema).filter { it !in Formats.KNOWN }
            if (unknownFormats.isNotEmpty()) {
                problems.add("${op.name}: unknown string formats $unknownFormats")
            }
        }
        return RegistryReport(
            operationCount = size,
            namespaces = namespaces().toList(),
            byRiskTier = RiskTier.entries.associate { it.label to byRiskTier(it).size },
            problems = problems,
        )
    }

    private fun collectFormats(schema: Schema): Set<String> =
        when (schema) {
            is StringSchema -> schema.format?.let { setOf(it) } ?: emptySet()
            is ArraySchema -> collectFormats(schema.items)
            is ObjectSchema ->
                schema.properties.values
                    .flatMap { collectFormats(it) }
                    .toSet()
            is NullableSchema -> collectFormats(schema.inner)
            is AllOfSchema -> schema.parts.flatMap { collectFormats(it) }.toSet()
            is AnyOfSchema -> schema.parts.flatMap { collectFormats(it) }.toSet()
            is OneOfSchema -> schema.parts.flatMap { collectFormats(it) }.toSet()
            is NotSchema -> collectFormats(schema.inner)
            else -> emptySet()
        }

    companion object {
        fun levenshtein(
            a: String,
            b: String,
        ): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            var previous = IntArray(b.length + 1) { it }
            var current = IntArray(b.length + 1)
            for (i in 1..a.length) {
                current[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                }
                val tmp = previous
                previous = current
                current = tmp
            }
            return previous[b.length]
        }
    }
}

data class RegistryReport(
    val operationCount: Int,
    val namespaces: List<String>,
    val byRiskTier: Map<String, Int>,
    val problems: List<String>,
) {
    val isClean: Boolean get() = problems.isEmpty()

    fun toJson(): JsonObject =
        jObj(
            "operationCount" to jNum(operationCount),
            "namespaces" to namespaces.toJsonArray(),
            "byRiskTier" to JsonObject(byRiskTier.mapValues { jNum(it.value) }),
            "problems" to problems.toJsonArray(),
        )
}

/**
 * Schema compatibility: is evolving [before] into [after] safe for existing
 * callers? Used to gate catalog changes in CI so a skill written against v1
 * keeps working, or fails loudly with a version bump.
 */
object SchemaCompatibility {
    data class Change(
        val pointer: String,
        val description: String,
        val breaking: Boolean,
    )

    fun diff(
        before: Schema,
        after: Schema,
        pointer: String = "",
    ): List<Change> {
        if (before == after) return emptyList()
        val out = ArrayList<Change>()
        when {
            before is ObjectSchema && after is ObjectSchema -> {
                for (name in before.properties.keys - after.properties.keys) {
                    out.add(Change("$pointer/$name", "property '$name' removed", breaking = true))
                }
                for (name in after.properties.keys - before.properties.keys) {
                    val required = name in after.required
                    out.add(
                        Change(
                            "$pointer/$name",
                            "property '$name' added${if (required) " (required)" else " (optional)"}",
                            breaking = required,
                        ),
                    )
                }
                for (name in before.properties.keys intersect after.properties.keys) {
                    if (name !in before.required && name in after.required) {
                        out.add(Change("$pointer/$name", "property '$name' became required", breaking = true))
                    }
                    out.addAll(diff(before.properties.getValue(name), after.properties.getValue(name), "$pointer/$name"))
                }
                if (before.additionalProperties && !after.additionalProperties) {
                    out.add(Change(pointer, "additionalProperties tightened", breaking = true))
                }
            }
            before is StringSchema && after is StringSchema -> {
                val beforeEnum = before.enumValues
                val afterEnum = after.enumValues
                if (beforeEnum != null && afterEnum != null) {
                    val removed = beforeEnum - afterEnum.toSet()
                    if (removed.isNotEmpty()) {
                        out.add(Change(pointer, "enum values removed: $removed", breaking = true))
                    }
                    val added = afterEnum - beforeEnum.toSet()
                    if (added.isNotEmpty()) {
                        out.add(Change(pointer, "enum values added: $added", breaking = false))
                    }
                } else if (beforeEnum == null && afterEnum != null) {
                    out.add(Change(pointer, "string constrained to an enum", breaking = true))
                }
                if ((after.maxLength ?: Int.MAX_VALUE) < (before.maxLength ?: Int.MAX_VALUE)) {
                    out.add(Change(pointer, "maxLength reduced", breaking = true))
                }
                if ((after.minLength ?: 0) > (before.minLength ?: 0)) {
                    out.add(Change(pointer, "minLength increased", breaking = true))
                }
                if (before.pattern != after.pattern && after.pattern != null) {
                    out.add(Change(pointer, "pattern changed", breaking = true))
                }
            }
            before is NumberSchema && after is NumberSchema -> {
                if (before.integer != after.integer && after.integer) {
                    out.add(Change(pointer, "number narrowed to integer", breaking = true))
                }
                if ((after.minimum ?: Double.NEGATIVE_INFINITY) > (before.minimum ?: Double.NEGATIVE_INFINITY)) {
                    out.add(Change(pointer, "minimum increased", breaking = true))
                }
                if ((after.maximum ?: Double.POSITIVE_INFINITY) < (before.maximum ?: Double.POSITIVE_INFINITY)) {
                    out.add(Change(pointer, "maximum reduced", breaking = true))
                }
            }
            before is ArraySchema && after is ArraySchema -> {
                out.addAll(diff(before.items, after.items, "$pointer/items"))
                if ((after.maxItems ?: Int.MAX_VALUE) < (before.maxItems ?: Int.MAX_VALUE)) {
                    out.add(Change(pointer, "maxItems reduced", breaking = true))
                }
            }
            before::class != after::class -> {
                out.add(
                    Change(
                        pointer,
                        "type changed from ${before.describe()} to ${after.describe()}",
                        breaking = true,
                    ),
                )
            }
            else -> out.add(Change(pointer, "schema changed: ${before.describe()} -> ${after.describe()}", breaking = false))
        }
        return out
    }

    fun isBreaking(
        before: OperationDescriptor,
        after: OperationDescriptor,
    ): Boolean {
        if (before.name != after.name) return true
        if (before.scope != after.scope) return true
        if (after.riskTier.level > before.riskTier.level) return true
        return diff(before.inputSchema, after.inputSchema).any { it.breaking }
    }

    /** Minimum version bump a catalog change requires. */
    fun requiredBump(changes: List<Change>): String =
        when {
            changes.any { it.breaking } -> "major"
            changes.isNotEmpty() -> "minor"
            else -> "patch"
        }
}
