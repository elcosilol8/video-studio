package com.rotalex.videostudio.core.engine.character2

import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.engine.ParamSpec
import com.rotalex.videostudio.core.engine.engine2.engine.ParamType
import com.rotalex.videostudio.core.engine.engine2.engine.PresetContract
import com.rotalex.videostudio.core.engine.engine2.engine.PresetRegistry

/**
 * Character presets for the strict engine (numbers 64-67 wiring).
 *
 * Presets are how the factory addresses rendering: a preset id plus
 * validated params, digested into the CAS key. Characters had no preset
 * contracts, so no character scene could be requested, validated or cached
 * through that path. These contracts declare the character surface;
 * [nodeParams] translates validated preset params into pull node params
 * for [characterKindNodeFn] / [multiCharacterNodeFn], keeping one source
 * of truth for names and ranges.
 */
public object CharacterPresets {
    public const val TALKING_HEAD: String = "character_talking_head"
    public const val WAVE_INTRO: String = "character_wave_intro"
    public const val TWO_SHOT_DIALOGUE: String = "character_two_shot_dialogue"

    private fun commonParams(): List<ParamSpec> =
        listOf(
            ParamSpec(
                name = "seed",
                type = ParamType.INT,
                defaultValue = "42",
                minValue = 0.0,
                maxValue = 1_000_000.0,
            ),
            ParamSpec(
                name = "fps",
                type = ParamType.DOUBLE,
                defaultValue = "30",
                minValue = 1.0,
                maxValue = 120.0,
            ),
            ParamSpec(
                name = "background",
                type = ParamType.COLOR,
                defaultValue = "#0A1128",
            ),
        )

    private fun singleCharacterParams(clipDefault: String): List<ParamSpec> =
        listOf(
            ParamSpec(
                name = "rig",
                type = ParamType.ENUM,
                required = true,
                allowedValues = CharacterRigCatalog.rigIds(),
            ),
            ParamSpec(
                name = "expression",
                type = ParamType.ENUM,
                defaultValue = "neutral",
                allowedValues =
                    listOf(
                        "neutral",
                        "happy",
                        "sad",
                        "angry",
                        "surprised",
                        "fear",
                        "disgust",
                        "thinking",
                    ),
            ),
            ParamSpec(
                name = "clip",
                type = ParamType.ENUM,
                defaultValue = clipDefault,
                allowedValues = listOf("idle", "wave", "none"),
            ),
            ParamSpec(
                name = "scale",
                type = ParamType.DOUBLE,
                defaultValue = "90",
                minValue = 10.0,
                maxValue = 600.0,
            ),
        ) + commonParams()

    /** All character preset contracts, current version. */
    public fun contracts(): List<PresetContract> =
        listOf(
            PresetContract(TALKING_HEAD, 1, singleCharacterParams("idle")),
            PresetContract(WAVE_INTRO, 1, singleCharacterParams("wave")),
            PresetContract(
                TWO_SHOT_DIALOGUE,
                1,
                listOf(
                    ParamSpec(
                        name = "cast",
                        type = ParamType.STRING,
                        required = true,
                        maxLength = 128,
                    ),
                    ParamSpec(
                        name = "stage",
                        type = ParamType.ENUM,
                        defaultValue = "vertical",
                        allowedValues = listOf("vertical", "horizontal"),
                    ),
                ) + commonParams(),
            ),
        )

    /** Registers every character contract; conflicts surface as [Outcome.Err]. */
    public fun registerInto(registry: PresetRegistry): List<Outcome<PresetContract>> =
        contracts().map {
            registry.register(it)
        }

    /**
     * Pull node params for a validated single-character preset. Only
     * params the node function reads are emitted, so the CAS key contains
     * exactly what can change pixels.
     */
    public fun nodeParams(validated: PresetContract.Validated): Map<String, String> {
        val values = validated.values
        val params = LinkedHashMap<String, String>()
        for (key in listOf("rig", "expression", "clip", "seed", "fps", "scale", "background")) {
            values[key]?.let { params[key] = it }
        }
        return params
    }

    /** Stage for a validated two-shot preset. */
    public fun stageFor(validated: PresetContract.Validated): Stage =
        when (validated.values["stage"] ?: "vertical") {
            "vertical" -> {
                Stage.VERTICAL
            }

            "horizontal" -> {
                Stage.HORIZONTAL
            }

            else -> {
                throw IllegalArgumentException(
                    "unknown stage '${validated.values["stage"]}'",
                )
            }
        }
}
