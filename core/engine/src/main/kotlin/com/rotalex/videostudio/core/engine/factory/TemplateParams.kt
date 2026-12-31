package com.rotalex.videostudio.core.engine.factory

enum class ParameterType {
    TEXT,
    MULTILINE,
    NUMBER,
    INTEGER,
    BOOLEAN,
    COLOR,
    ENUM,
    ASSET,
    DURATION_MS,
    PERCENT,
    FONT,
    DATE,
    LIST_TEXT,
}

/**
 * One typed template parameter. Values travel as strings in metadata maps;
 * this schema is what validates, defaults and migrates them.
 */
data class TemplateParameter(
    val key: String,
    val label: String,
    val type: ParameterType,
    val required: Boolean = false,
    val defaultValue: String? = null,
    val enumOptions: List<String> = emptyList(),
    val minValue: Double? = null,
    val maxValue: Double? = null,
    val maxLength: Int? = null,
    val pattern: String? = null,
    val helpText: String = "",
    val group: String = "general",
) {
    init {
        require(key.matches(Regex("^[a-z][a-zA-Z0-9_]*$"))) { "invalid parameter key: $key" }
        require(label.isNotBlank()) { "parameter label required" }
        if (type == ParameterType.ENUM) {
            require(enumOptions.isNotEmpty()) { "enum parameter needs options" }
            require(defaultValue == null || defaultValue in enumOptions) {
                "enum default must be one of the options"
            }
        }
        if (minValue != null && maxValue != null) {
            require(minValue <= maxValue) { "min above max" }
        }
        if (defaultValue != null) {
            val problem = validateValue(defaultValue)
            require(problem == null) { "invalid default for $key: $problem" }
        }
    }

    /** Returns a problem description, or null when the value is valid. */
    fun validateValue(value: String): String? {
        if (maxLength != null && value.length > maxLength) {
            return "longer than $maxLength chars"
        }
        if (pattern != null && !Regex(pattern).matches(value)) {
            return "does not match pattern $pattern"
        }
        return when (type) {
            ParameterType.TEXT, ParameterType.MULTILINE, ParameterType.FONT ->
                if (required && value.isBlank()) "required" else null
            ParameterType.NUMBER, ParameterType.PERCENT -> {
                val number = value.toDoubleOrNull() ?: return "not a number"
                when {
                    minValue != null && number < minValue -> "below minimum $minValue"
                    maxValue != null && number > maxValue -> "above maximum $maxValue"
                    type == ParameterType.PERCENT && number !in 0.0..100.0 ->
                        "percent out of 0..100"
                    else -> null
                }
            }
            ParameterType.INTEGER, ParameterType.DURATION_MS -> {
                val number = value.toLongOrNull() ?: return "not an integer"
                when {
                    minValue != null && number < minValue -> "below minimum $minValue"
                    maxValue != null && number > maxValue -> "above maximum $maxValue"
                    type == ParameterType.DURATION_MS && number <= 0 ->
                        "duration must be positive"
                    else -> null
                }
            }
            ParameterType.BOOLEAN ->
                if (value == "true" || value == "false") null else "not a boolean"
            ParameterType.COLOR ->
                if (TextRules.isHexColor(value)) null else "not a hex color"
            ParameterType.ENUM ->
                if (value in enumOptions) null else "not one of $enumOptions"
            ParameterType.ASSET ->
                if (IdFactory.kindOf(value) == IdKind.ASSET) null else "not an asset id"
            ParameterType.DATE ->
                if (FactoryTime.parseIsoDate(value) != null) null else "not an ISO date"
            ParameterType.LIST_TEXT -> {
                val items = value.split('\n').filter { it.isNotBlank() }
                if (required && items.isEmpty()) "at least one item required" else null
            }
        }
    }

    fun coerce(value: String): String =
        when (type) {
            ParameterType.COLOR ->
                if (TextRules.isHexColor(value)) {
                    TextRules.normalizeHexColor(value)
                } else {
                    value
                }
            ParameterType.BOOLEAN -> value.lowercase()
            ParameterType.TEXT, ParameterType.MULTILINE -> value.trim()
            ParameterType.NUMBER, ParameterType.PERCENT ->
                value.toDoubleOrNull()?.let { formatNumber(it) } ?: value
            else -> value.trim()
        }

    companion object {
        fun formatNumber(value: Double): String =
            if (value == value.toLong().toDouble()) {
                value.toLong().toString()
            } else {
                value.toString()
            }
    }
}

data class ParameterSchema(
    val parameters: List<TemplateParameter>,
) {
    init {
        val keys = parameters.map { it.key }
        require(keys.distinct().size == keys.size) { "duplicate parameter keys" }
    }

    fun parameter(key: String): TemplateParameter? = parameters.firstOrNull { it.key == key }

    fun groups(): Map<String, List<TemplateParameter>> = parameters.groupBy { it.group }

    fun defaults(): Map<String, String> =
        parameters
            .mapNotNull { param ->
                param.defaultValue?.let { param.key to param.coerce(it) }
            }.toMap()

    data class BindingResult(
        val values: Map<String, String>,
        val problems: Map<String, String>,
        val unknownKeys: Set<String>,
    ) {
        val isValid: Boolean get() = problems.isEmpty()

        fun throwIfInvalid() {
            if (!isValid) {
                throw FactoryException(
                    FactoryErrorCode.PARAMETER_INVALID,
                    problems.entries.joinToString("; ") { "${it.key}: ${it.value}" },
                    problems,
                )
            }
        }
    }

    /**
     * Binds user input over defaults, coercing and validating every value.
     * Unknown keys are reported, not silently kept.
     */
    fun bind(input: Map<String, String>): BindingResult {
        val values = defaults().toMutableMap()
        val problems = mutableMapOf<String, String>()
        val knownKeys = parameters.map { it.key }.toSet()
        for ((key, raw) in input) {
            val param = parameter(key)
            if (param == null) continue
            val coerced = param.coerce(raw)
            val problem = param.validateValue(coerced)
            if (problem != null) {
                problems[key] = problem
            } else {
                values[key] = coerced
            }
        }
        for (param in parameters) {
            if (param.required && param.key !in values && param.key !in problems) {
                problems[param.key] = "required"
            }
        }
        return BindingResult(values, problems, input.keys - knownKeys)
    }

    fun validate(values: Map<String, String>): Map<String, String> = bind(values).problems

    /**
     * Migrates bound values from an older schema: renames applied first,
     * removed keys dropped, new keys filled from defaults, values that no
     * longer validate reported instead of silently kept.
     */
    fun migrate(
        oldValues: Map<String, String>,
        renames: Map<String, String> = emptyMap(),
    ): BindingResult {
        val renamed =
            oldValues.entries.associate { (key, value) ->
                (renames[key] ?: key) to value
            }
        val known = parameters.map { it.key }.toSet()
        return bind(renamed.filterKeys { it in known })
    }

    fun diffAgainst(other: ParameterSchema): SchemaDiff {
        val mine = parameters.associateBy { it.key }
        val theirs = other.parameters.associateBy { it.key }
        return SchemaDiff(
            added = theirs.keys - mine.keys,
            removed = mine.keys - theirs.keys,
            typeChanged =
                mine.keys
                    .intersect(theirs.keys)
                    .filter { mine.getValue(it).type != theirs.getValue(it).type }
                    .toSet(),
            becameRequired =
                mine.keys
                    .intersect(theirs.keys)
                    .filter { !mine.getValue(it).required && theirs.getValue(it).required }
                    .toSet(),
        )
    }

    data class SchemaDiff(
        val added: Set<String>,
        val removed: Set<String>,
        val typeChanged: Set<String>,
        val becameRequired: Set<String>,
    ) {
        /** Breaking changes need a major template version bump. */
        val isBreaking: Boolean
            get() =
                removed.isNotEmpty() ||
                    typeChanged.isNotEmpty() ||
                    becameRequired.isNotEmpty()
    }
}

/** Common parameter building blocks shared by starter templates. */
object CommonParameters {
    fun title(required: Boolean = true): TemplateParameter =
        TemplateParameter(
            key = "title",
            label = "Title",
            type = ParameterType.TEXT,
            required = required,
            maxLength = 90,
            group = "content",
        )

    fun subtitle(): TemplateParameter =
        TemplateParameter(
            key = "subtitle",
            label = "Subtitle",
            type = ParameterType.TEXT,
            maxLength = 140,
            group = "content",
        )

    fun body(): TemplateParameter =
        TemplateParameter(
            key = "body",
            label = "Body text",
            type = ParameterType.MULTILINE,
            maxLength = 600,
            group = "content",
        )

    fun callToAction(): TemplateParameter =
        TemplateParameter(
            key = "callToAction",
            label = "Call to action",
            type = ParameterType.TEXT,
            defaultValue = "Seguime para más",
            maxLength = 60,
            group = "content",
        )

    fun primaryColor(): TemplateParameter =
        TemplateParameter(
            key = "primaryColor",
            label = "Primary color",
            type = ParameterType.COLOR,
            defaultValue = "#0A1128",
            group = "style",
        )

    fun accentColor(): TemplateParameter =
        TemplateParameter(
            key = "accentColor",
            label = "Accent color",
            type = ParameterType.COLOR,
            defaultValue = "#FFC300",
            group = "style",
        )

    fun durationMs(defaultMs: Long = 45_000): TemplateParameter =
        TemplateParameter(
            key = "durationMs",
            label = "Duration (ms)",
            type = ParameterType.DURATION_MS,
            defaultValue = defaultMs.toString(),
            minValue = 3_000.0,
            maxValue = 180_000.0,
            group = "timing",
        )

    fun musicTrack(): TemplateParameter =
        TemplateParameter(
            key = "musicTrack",
            label = "Music track",
            type = ParameterType.ASSET,
            group = "audio",
        )

    fun voiceEnabled(): TemplateParameter =
        TemplateParameter(
            key = "voiceEnabled",
            label = "Voice-over",
            type = ParameterType.BOOLEAN,
            defaultValue = "true",
            group = "audio",
        )

    fun captionsEnabled(): TemplateParameter =
        TemplateParameter(
            key = "captionsEnabled",
            label = "Burned captions",
            type = ParameterType.BOOLEAN,
            defaultValue = "true",
            group = "style",
        )

    fun aspectRatio(): TemplateParameter =
        TemplateParameter(
            key = "aspectRatio",
            label = "Aspect ratio",
            type = ParameterType.ENUM,
            defaultValue = "9:16",
            enumOptions = AspectRatio.entries.map { it.label },
            group = "format",
        )

    fun standardSet(): List<TemplateParameter> =
        listOf(
            title(),
            subtitle(),
            body(),
            callToAction(),
            primaryColor(),
            accentColor(),
            durationMs(),
            voiceEnabled(),
            captionsEnabled(),
            aspectRatio(),
        )
}
