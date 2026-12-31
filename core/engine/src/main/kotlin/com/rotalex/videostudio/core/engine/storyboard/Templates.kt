package com.rotalex.videostudio.core.engine.storyboard

/**
 * Format templates for short-form pieces: named beat structures with
 * target time shares, a skeleton-script generator, and a conformance
 * checker that compares a real breakdown against the template.
 *
 * Templates are planning aids derived from the account's format rules
 * (hook first, one idea per beat, payoff + CTA at the end); they do not
 * force content, they make deviations explicit and measurable.
 */

/** One slot of a format template. */
data class TemplateSlot(
    val kind: BeatKind,
    val label: String,
    /** Target share of total duration, 0..1. */
    val targetShare: Double,
    val guidance: String,
    val required: Boolean = true,
) {
    init {
        require(targetShare in 0.0..1.0) { "targetShare out of range" }
    }
}

/** A named format: ordered slots whose shares should sum to ~1. */
data class FormatTemplate(
    val id: String,
    val name: String,
    val targetSeconds: Double,
    val slots: List<TemplateSlot>,
) {
    init {
        StoryboardIds.requireValid(id, "template id")
        require(targetSeconds > 0) { "targetSeconds must be > 0" }
        require(slots.isNotEmpty()) { "template needs slots" }
    }

    val shareSum: Double get() = slots.sumOf { it.targetShare }

    /** Target seconds per slot, in order. */
    fun slotSeconds(): List<Double> = slots.map { StoryboardMath.seconds3(it.targetShare * targetSeconds) }

    /** Cumulative start second of each slot. */
    fun slotStarts(): List<Double> {
        val starts = mutableListOf<Double>()
        var cursor = 0.0
        for (seconds in slotSeconds()) {
            starts.add(StoryboardMath.seconds3(cursor))
            cursor += seconds
        }
        return starts
    }
}

object FormatTemplates {
    /** Hook -> problem -> reveal -> proof -> payoff -> CTA (~45s). */
    val HOOK_PROBLEM_SOLUTION =
        FormatTemplate(
            id = "hook-problem-solution",
            name = "Hook / problema / solución",
            targetSeconds = 45.0,
            slots =
                listOf(
                    TemplateSlot(
                        BeatKind.HOOK,
                        "Hook",
                        0.08,
                        "Primera frase: error o dato que frena el scroll.",
                    ),
                    TemplateSlot(
                        BeatKind.CONFLICT,
                        "Problema",
                        0.22,
                        "El problema con evidencia, no opinión.",
                    ),
                    TemplateSlot(
                        BeatKind.REVEAL,
                        "Revelación",
                        0.25,
                        "La causa real o el mecanismo que lo explica.",
                    ),
                    TemplateSlot(
                        BeatKind.ESCALATION,
                        "Prueba",
                        0.20,
                        "Ejemplo o mini-experimento que lo demuestra.",
                    ),
                    TemplateSlot(
                        BeatKind.PAYOFF,
                        "Cierre",
                        0.15,
                        "La lección en una frase + micro-acción.",
                    ),
                    TemplateSlot(
                        BeatKind.CALL_TO_ACTION,
                        "CTA",
                        0.10,
                        "Una sola acción: guardar, comentar o seguir.",
                    ),
                ),
        )

    /** Mini-story with reversal (~60s). */
    val MINI_STORY =
        FormatTemplate(
            id = "mini-story",
            name = "Mini-historia con giro",
            targetSeconds = 60.0,
            slots =
                listOf(
                    TemplateSlot(
                        BeatKind.HOOK,
                        "Hook",
                        0.07,
                        "Imagen o frase completa desde el frame 0.",
                    ),
                    TemplateSlot(
                        BeatKind.SETUP,
                        "Situación",
                        0.18,
                        "Quién, dónde, qué quiere.",
                    ),
                    TemplateSlot(
                        BeatKind.INCITING,
                        "Incidente",
                        0.15,
                        "Algo cambia y obliga a actuar.",
                    ),
                    TemplateSlot(
                        BeatKind.ESCALATION,
                        "Escalada",
                        0.25,
                        "Cada intento cuesta más que el anterior.",
                    ),
                    TemplateSlot(
                        BeatKind.REVERSAL,
                        "Giro",
                        0.15,
                        "Lo que parecía una cosa era otra.",
                    ),
                    TemplateSlot(
                        BeatKind.PAYOFF,
                        "Desenlace",
                        0.12,
                        "Resolución con la lección implícita.",
                    ),
                    TemplateSlot(
                        BeatKind.CALL_TO_ACTION,
                        "CTA",
                        0.08,
                        "Micro-acción para hoy.",
                    ),
                ),
        )

    /** Tutorial in steps (~60s). */
    val TUTORIAL =
        FormatTemplate(
            id = "tutorial",
            name = "Tutorial en pasos",
            targetSeconds = 60.0,
            slots =
                listOf(
                    TemplateSlot(
                        BeatKind.HOOK,
                        "Resultado primero",
                        0.10,
                        "Mostrar el resultado final antes de explicar.",
                    ),
                    TemplateSlot(
                        BeatKind.SETUP,
                        "Qué necesitás",
                        0.12,
                        "Materiales o requisitos en una lista corta.",
                    ),
                    TemplateSlot(
                        BeatKind.ESCALATION,
                        "Paso 1",
                        0.20,
                        "Primer paso visible, sin saltos.",
                    ),
                    TemplateSlot(
                        BeatKind.ESCALATION,
                        "Paso 2",
                        0.20,
                        "Segundo paso; el error común va acá.",
                    ),
                    TemplateSlot(
                        BeatKind.ESCALATION,
                        "Paso 3",
                        0.18,
                        "Tercer paso y verificación.",
                    ),
                    TemplateSlot(
                        BeatKind.PAYOFF,
                        "Resultado",
                        0.12,
                        "Comparar antes/después.",
                    ),
                    TemplateSlot(
                        BeatKind.CALL_TO_ACTION,
                        "CTA",
                        0.08,
                        "Guardar para hacerlo después.",
                    ),
                ),
        )

    /** Listicle: hook + N items + payoff (~45s). */
    fun listicle(
        items: Int = 3,
        targetSeconds: Double = 45.0,
    ): FormatTemplate {
        require(items in 2..7) { "listicle items must be 2..7" }
        val itemShare = 0.68 / items
        val slots =
            mutableListOf(
                TemplateSlot(
                    BeatKind.HOOK,
                    "Hook",
                    0.10,
                    "Promesa numerada: '$items cosas que...'.",
                ),
            )
        for (i in 1..items) {
            slots.add(
                TemplateSlot(
                    BeatKind.REVEAL,
                    "Ítem $i",
                    itemShare,
                    "Un ítem por beat, el más fuerte al final.",
                ),
            )
        }
        slots.add(
            TemplateSlot(
                BeatKind.PAYOFF,
                "Cierre",
                0.12,
                "Resumen en una frase.",
            ),
        )
        slots.add(
            TemplateSlot(
                BeatKind.CALL_TO_ACTION,
                "CTA",
                0.10,
                "Comentar cuál faltó.",
            ),
        )
        return FormatTemplate(
            id = "listicle-$items",
            name = "Lista de $items",
            targetSeconds = targetSeconds,
            slots = slots,
        )
    }

    /** Myth-busting: claim, test, verdict (~45s). */
    val MYTH_BUSTING =
        FormatTemplate(
            id = "myth-busting",
            name = "Mito vs evidencia",
            targetSeconds = 45.0,
            slots =
                listOf(
                    TemplateSlot(
                        BeatKind.HOOK,
                        "El mito",
                        0.12,
                        "La creencia común, textual.",
                    ),
                    TemplateSlot(
                        BeatKind.EXPOSITION,
                        "Origen",
                        0.15,
                        "De dónde sale la creencia.",
                    ),
                    TemplateSlot(
                        BeatKind.CONFLICT,
                        "La prueba",
                        0.33,
                        "Experimento o dato que la pone a prueba.",
                    ),
                    TemplateSlot(
                        BeatKind.REVERSAL,
                        "Veredicto",
                        0.20,
                        "Qué era verdad y qué no.",
                    ),
                    TemplateSlot(
                        BeatKind.PAYOFF,
                        "Qué hacer",
                        0.12,
                        "La alternativa con evidencia.",
                    ),
                    TemplateSlot(
                        BeatKind.CALL_TO_ACTION,
                        "CTA",
                        0.08,
                        "Compartir con quien cree el mito.",
                    ),
                ),
        )

    val ALL: List<FormatTemplate> =
        listOf(
            HOOK_PROBLEM_SOLUTION,
            MINI_STORY,
            TUTORIAL,
            MYTH_BUSTING,
        )

    fun byId(id: String): FormatTemplate? = ALL.firstOrNull { it.id == id }

    /**
     * Skeleton script text for a template: one scene per slot with the
     * guidance as a note and a placeholder narration line sized to the
     * slot's target seconds at [profile] rate.
     */
    fun skeleton(
        template: FormatTemplate,
        title: String = "Sin título",
        location: String = "ESTUDIO",
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): String {
        val sb = StringBuilder()
        sb.append("Title: ").append(title).append('\n')
        sb.append("Format: ").append(template.name).append("\n\n")
        val slotSeconds = template.slotSeconds()
        for ((i, slot) in template.slots.withIndex()) {
            sb
                .append("INT. ")
                .append(location)
                .append(" - DAY")
                .append(" #")
                .append(i + 1)
                .append("#\n\n")
            sb
                .append("# ")
                .append(slot.label)
                .append(" (")
                .append(slot.kind.label)
                .append(", ")
                .append(StoryboardMath.formatTimecode(slotSeconds[i]))
                .append(")\n\n")
            sb.append("[[").append(slot.guidance).append("]]\n\n")
            val words = targetWords(slotSeconds[i], profile)
            sb.append("NARRADOR (V.O.)\n")
            sb.append(placeholderText(slot, words)).append("\n\n")
        }
        return sb.toString()
    }

    /** Spoken words that fill [seconds] at [profile] rate. */
    fun targetWords(
        seconds: Double,
        profile: VoiceProfile,
    ): Int =
        kotlin.math
            .round(seconds * profile.wordsPerMinute / 60.0)
            .toInt()
            .coerceAtLeast(1)

    private fun placeholderText(
        slot: TemplateSlot,
        words: Int,
    ): String {
        val seed =
            when (slot.kind) {
                BeatKind.HOOK -> "Esto es lo que nadie te cuenta"
                BeatKind.CALL_TO_ACTION -> "Guardá este video y empezá hoy"
                BeatKind.PAYOFF -> "La lección es simple y aplicable"
                else -> "Acá va el contenido de este bloque"
            }
        val seedWords = seed.split(" ")
        if (words <= seedWords.size) {
            return seedWords.take(words).joinToString(" ") + "."
        }
        val filler =
            listOf(
                "con",
                "un",
                "ejemplo",
                "claro",
                "y",
                "directo",
                "para",
                "que",
                "se",
                "entienda",
                "sin",
                "vueltas",
            )
        val result = seedWords.toMutableList()
        var i = 0
        while (result.size < words) {
            result.add(filler[i % filler.size])
            i++
        }
        return result.joinToString(" ") + "."
    }

    /** Conformance of one slot against the real breakdown. */
    data class SlotConformance(
        val slot: TemplateSlot,
        val matchedBeats: List<Beat>,
        val actualShare: Double,
        val shareDelta: Double,
    ) {
        val present: Boolean get() = matchedBeats.isNotEmpty()
    }

    /**
     * Compares a breakdown with a template: beats are assigned to slots
     * in order by kind (greedy), shares are computed from beat seconds.
     */
    fun conformance(
        template: FormatTemplate,
        breakdown: ScriptBreakdown,
    ): List<SlotConformance> {
        val beats = breakdown.allBeats()
        val total =
            beats
                .sumOf { it.estimatedSeconds }
                .coerceAtLeast(0.001)
        val used = mutableSetOf<String>()
        var cursor = 0
        return template.slots.map { slot ->
            val matched = mutableListOf<Beat>()
            // Consume beats from the cursor while kinds match the slot;
            // allow skipping one non-matching beat for required slots.
            var scanned = 0
            while (cursor < beats.size && scanned < 3) {
                val beat = beats[cursor]
                if (beat.kind == slot.kind && beat.id !in used) {
                    matched.add(beat)
                    used.add(beat.id)
                    cursor++
                    scanned = 0
                    // One slot may absorb several same-kind beats, but
                    // stop when its share is already covered.
                    val covered =
                        matched.sumOf { it.estimatedSeconds } /
                            total
                    if (covered >= slot.targetShare) break
                } else if (matched.isEmpty()) {
                    scanned++
                    cursor++
                } else {
                    break
                }
            }
            val actualShare = matched.sumOf { it.estimatedSeconds } / total
            SlotConformance(
                slot = slot,
                matchedBeats = matched,
                actualShare = StoryboardMath.roundTo(actualShare, 4),
                shareDelta =
                    StoryboardMath.roundTo(
                        actualShare - slot.targetShare,
                        4,
                    ),
            )
        }
    }

    /** Findings from template conformance. */
    fun conformanceFindings(
        template: FormatTemplate,
        breakdown: ScriptBreakdown,
        shareTolerance: Double = 0.12,
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (result in conformance(template, breakdown)) {
            if (!result.present && result.slot.required) {
                findings.add(
                    Finding(
                        "template-slot-missing",
                        Severity.WARNING,
                        "Template '${template.name}' slot " +
                            "'${result.slot.label}' " +
                            "(${result.slot.kind.label}) has no beat",
                        0,
                    ),
                )
            } else if (kotlin.math.abs(result.shareDelta) > shareTolerance) {
                findings.add(
                    Finding(
                        "template-slot-share",
                        Severity.INFO,
                        "Slot '${result.slot.label}' takes " +
                            "${(result.actualShare * 100).toInt()}% of the " +
                            "piece; template target is " +
                            "${(result.slot.targetShare * 100).toInt()}%",
                        result.matchedBeats.firstOrNull()?.sceneNumber ?: 0,
                    ),
                )
            }
        }
        val drift =
            NarrationTiming.driftRatio(
                breakdown.totalSeconds,
                template.targetSeconds,
            )
        if (kotlin.math.abs(drift) > 0.2) {
            findings.add(
                Finding(
                    "template-duration-drift",
                    Severity.INFO,
                    "Piece runs " +
                        StoryboardMath.formatTimecode(breakdown.totalSeconds) +
                        " vs template target " +
                        StoryboardMath.formatTimecode(template.targetSeconds),
                    0,
                ),
            )
        }
        return findings
    }

    /** Best-fitting template for a breakdown by missing required slots. */
    fun bestFit(breakdown: ScriptBreakdown): FormatTemplate =
        ALL.minByOrNull { template ->
            conformance(template, breakdown).count {
                !it.present && it.slot.required
            }
        } ?: HOOK_PROBLEM_SOLUTION
}
