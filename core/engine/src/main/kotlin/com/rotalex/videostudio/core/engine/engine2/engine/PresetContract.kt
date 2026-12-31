package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.IdentityDigests
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.Validator

/**
 * Preset contract: the typed parameter schema every preset declares.
 *
 * The strict engine renders only validated parameters; the validated,
 * default-filled parameter set is what gets digested into the CAS key,
 * so two spellings of the same effective parameters share cache entries
 * and different effective parameters never collide.
 */

enum class ParamType { STRING, INT, DOUBLE, BOOLEAN, COLOR, ENUM }

data class ParamSpec(
    val name: String,
    val type: ParamType,
    val required: Boolean = false,
    val defaultValue: String? = null,
    val minValue: Double? = null,
    val maxValue: Double? = null,
    val allowedValues: List<String> = emptyList(),
    val maxLength: Int? = null,
) {
    init {
        require(name.matches(Regex("[a-z][a-z0-9_]*"))) { "param name must be snake_case: $name" }
        if (type == ParamType.ENUM) require(allowedValues.isNotEmpty())
    }
}

data class PresetContract(
    val presetId: String,
    val version: Int,
    val params: List<ParamSpec>,
) {
    init {
        require(version >= 1)
        require(params.distinctBy { it.name }.size == params.size) { "duplicate param names" }
    }

    data class Validated(
        val values: Map<String, String>,
        val digest: String,
        val appliedDefaults: List<String>,
    )

    /**
     * Validate raw parameters, fill defaults, reject unknowns. Unknown
     * parameters are errors, not ignored: silently dropping a parameter
     * would render something other than what was asked and cache it
     * under the wrong identity.
     */
    fun validate(raw: Map<String, String>): Outcome<Validated> {
        val validator = Validator()
        val known = params.associateBy { it.name }
        for (name in raw.keys) {
            validator.check(name in known, "unknown parameter '$name' for preset $presetId v$version")
        }
        val values = LinkedHashMap<String, String>()
        val appliedDefaults = mutableListOf<String>()
        for (spec in params) {
            val rawValue = raw[spec.name]
            when {
                rawValue != null -> {
                    validateValue(spec, rawValue, validator)
                    values[spec.name] = canonicalValue(spec, rawValue)
                }
                spec.defaultValue != null -> {
                    values[spec.name] = canonicalValue(spec, spec.defaultValue)
                    appliedDefaults += spec.name
                }
                spec.required -> validator.check(false, "missing required parameter '${spec.name}'")
            }
        }
        return validator.outcome {
            Validated(
                values = values.toSortedMap(),
                digest = IdentityDigests.paramsDigest(values),
                appliedDefaults = appliedDefaults,
            )
        }
    }

    private fun validateValue(
        spec: ParamSpec,
        value: String,
        validator: Validator,
    ) {
        when (spec.type) {
            ParamType.STRING -> {
                spec.maxLength?.let {
                    validator.check(value.length <= it, "parameter '${spec.name}' longer than $it chars")
                }
            }
            ParamType.INT -> {
                val parsed = value.toLongOrNull()
                validator.check(parsed != null, "parameter '${spec.name}' must be an integer: '$value'")
                if (parsed != null) checkRange(spec, parsed.toDouble(), validator)
            }
            ParamType.DOUBLE -> {
                val parsed = value.toDoubleOrNull()
                validator.check(parsed != null && parsed.isFinite(), "parameter '${spec.name}' must be a number: '$value'")
                if (parsed != null) checkRange(spec, parsed, validator)
            }
            ParamType.BOOLEAN ->
                validator.check(
                    value == "true" || value == "false",
                    "parameter '${spec.name}' must be true/false: '$value'",
                )
            ParamType.COLOR ->
                validator.check(
                    value.matches(Regex("#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?")),
                    "parameter '${spec.name}' must be #RRGGBB: '$value'",
                )
            ParamType.ENUM ->
                validator.check(
                    value in spec.allowedValues,
                    "parameter '${spec.name}' must be one of ${spec.allowedValues}: '$value'",
                )
        }
    }

    private fun checkRange(
        spec: ParamSpec,
        value: Double,
        validator: Validator,
    ) {
        spec.minValue?.let {
            validator.check(value >= it, "parameter '${spec.name}'=$value below minimum $it")
        }
        spec.maxValue?.let {
            validator.check(value <= it, "parameter '${spec.name}'=$value above maximum $it")
        }
    }

    /** Canonical spelling: "1.50" and "1.5" are the same parameter. */
    private fun canonicalValue(
        spec: ParamSpec,
        value: String,
    ): String =
        when (spec.type) {
            ParamType.INT -> value.toLongOrNull()?.toString() ?: value
            ParamType.DOUBLE ->
                value.toDoubleOrNull()?.let { parsed ->
                    if (parsed == parsed.toLong().toDouble()) {
                        parsed.toLong().toString()
                    } else {
                        parsed.toString()
                    }
                } ?: value
            ParamType.COLOR -> value.uppercase()
            ParamType.BOOLEAN -> value.lowercase()
            else -> value
        }

    /**
     * Compatibility between contract versions: adding optional params is
     * compatible; removing params, changing types, or tightening ranges
     * breaks existing renders and requires a major preset version.
     */
    fun compatibilityWith(newer: PresetContract): List<String> {
        val problems = mutableListOf<String>()
        val newerByName = newer.params.associateBy { it.name }
        for (spec in params) {
            val next = newerByName[spec.name]
            if (next == null) {
                problems += "parameter '${spec.name}' removed"
                continue
            }
            if (next.type != spec.type) {
                problems += "parameter '${spec.name}' type changed ${spec.type} -> ${next.type}"
            }
            if (!spec.required && next.required && next.defaultValue == null) {
                problems += "parameter '${spec.name}' became required without default"
            }
            val oldMin = spec.minValue
            val newMin = next.minValue
            if (oldMin != null && newMin != null && newMin > oldMin) {
                problems += "parameter '${spec.name}' minimum tightened $oldMin -> $newMin"
            }
            val oldMax = spec.maxValue
            val newMax = next.maxValue
            if (oldMax != null && newMax != null && newMax < oldMax) {
                problems += "parameter '${spec.name}' maximum tightened $oldMax -> $newMax"
            }
        }
        return problems
    }
}

class PresetRegistry {
    private val contracts = LinkedHashMap<String, PresetContract>()

    fun register(contract: PresetContract): Outcome<PresetContract> {
        val key = contract.presetId + "-v" + contract.version
        val existing = contracts[key]
        if (existing != null && existing != contract) {
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.StateConflict(
                    key,
                    "identical contract",
                    "different contract under same identity",
                ),
            )
        }
        contracts[key] = contract
        return Outcome.ok(contract)
    }

    fun get(
        presetId: String,
        version: Int,
    ): PresetContract? = contracts["$presetId-v$version"]

    fun latest(presetId: String): PresetContract? = contracts.values.filter { it.presetId == presetId }.maxByOrNull { it.version }

    fun all(): List<PresetContract> = contracts.values.sortedBy { it.presetId + it.version }
}
