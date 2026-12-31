package com.rotalex.videostudio.core.engine.director

/** Idea 76 v2 — explicación: por qué se eligió, por qué se rechazó, por qué no hay plan. */

data class Rejection(
    val candidate: Candidate,
    val violations: List<Violation>,
)

data class BeatExplanation(
    val beat: Int,
    val chosen: Candidate?,
    val contribution: BeatContribution?,
    val rejected: List<Rejection>,
    val beatenByScore: List<Candidate>,
)

data class PlanExplanation(
    val plan: Plan,
    val beats: List<BeatExplanation>,
    val summary: String,
)

/**
 * Explica un plan contra las alternativas de cada beat: qué candidatos
 * violaban reglas duras en ese contexto y cuáles eran válidos pero perdieron
 * por score efectivo local.
 */
fun explain(
    beats: List<List<Candidate>>,
    rules: Rules,
    plan: Plan,
): PlanExplanation {
    val explanations =
        beats.mapIndexed { index, options ->
            val chosenHere = plan.chosen.getOrNull(index)
            val prefix = plan.chosen.take(index)
            val rejected = mutableListOf<Rejection>()
            val beaten = mutableListOf<Candidate>()
            for (c in options) {
                if (chosenHere != null && c.key == chosenHere.key && c.score == chosenHere.score) continue
                val v = violationsFor(prefix, c, rules)
                if (v.isNotEmpty()) rejected += Rejection(c, v) else beaten += c
            }
            BeatExplanation(
                index,
                chosenHere,
                plan.contributions.getOrNull(index),
                rejected,
                beaten.sortedByDescending { contribution(prefix, it, rules).effective },
            )
        }
    val summary =
        buildString {
            append("plan ${plan.hash.take(12)} score=${"%.2f".format(plan.totalScore)} ")
            append("costo=${plan.totalCost} flash=${"%.2f".format(plan.totalFlash)} ")
            append("distintos=${plan.distinctPresets}/${plan.chosen.size}")
        }
    return PlanExplanation(plan, explanations, summary)
}

data class Diagnosis(
    val feasible: Boolean,
    val problems: List<String>,
    val emptyBeats: Map<Int, List<Rejection>>,
    val minPossibleCost: Int?,
)

/**
 * Diagnóstico de infactibilidad sin resolver: beats donde todo candidato
 * viola reglas estáticas, presupuesto por debajo del mínimo posible,
 * requeridos que ningún candidato ofrece, mínimos de categoría imposibles.
 */
fun diagnose(
    beats: List<List<Candidate>>,
    rules: Rules,
): Diagnosis {
    val problems = mutableListOf<String>()
    val emptyBeats = mutableMapOf<Int, List<Rejection>>()
    var minCost = 0
    var minCostKnown = true
    beats.forEachIndexed { index, options ->
        if (options.isEmpty()) {
            problems += "beat $index sin candidatos"
            emptyBeats[index] = emptyList()
            minCostKnown = false
            return@forEachIndexed
        }
        val staticallyOk = options.filter { violationsFor(emptyList(), it, rules).isEmpty() }
        if (staticallyOk.isEmpty()) {
            problems += "beat $index: todos los candidatos violan reglas duras"
            emptyBeats[index] = options.map { Rejection(it, violationsFor(emptyList(), it, rules)) }
            minCostKnown = false
        } else {
            minCost += staticallyOk.minOf { it.cost }
        }
    }
    if (minCostKnown && minCost > rules.budget) {
        problems += "presupuesto ${rules.budget} < costo mínimo posible $minCost"
    }
    val all = beats.flatten()
    for (preset in rules.requiredPresets) {
        if (all.none { it.preset == preset }) {
            problems += "preset requerido '$preset' no lo ofrece ningún candidato"
        }
    }
    for (tag in rules.requiredTags) {
        if (all.none { tag in it.tags }) {
            problems += "tag requerido '$tag' no lo ofrece ningún candidato"
        }
    }
    for ((cat, min) in rules.categoryMin) {
        val possible = beats.count { opts -> opts.any { it.category == cat } }
        if (possible < min) problems += "categoría $cat: mínimo $min pero solo $possible beats la ofrecen"
    }
    if (rules.minDistinctPresets > all.map { it.preset }.distinct().size) {
        problems += "minDistinctPresets ${rules.minDistinctPresets} > presets ofrecidos ${all.map { it.preset }.distinct().size}"
    }
    val maxDuration = beats.sumOf { opts -> opts.maxOfOrNull { it.durationSec } ?: 0.0 }
    if (maxDuration < rules.minDurationSec) {
        problems += "duración máxima posible ${maxDuration}s < mínimo ${rules.minDurationSec}s"
    }
    val minDuration = beats.sumOf { opts -> opts.minOfOrNull { it.durationSec } ?: 0.0 }
    if (minDuration > rules.maxDurationSec) {
        problems += "duración mínima posible ${minDuration}s > máximo ${rules.maxDurationSec}s"
    }
    return Diagnosis(problems.isEmpty(), problems, emptyBeats, if (minCostKnown) minCost else null)
}

/** Reparación sugerida: relaja de a una regla dura y reporta cuáles desbloquean un plan. */
fun suggestRelaxations(
    beats: List<List<Candidate>>,
    rules: Rules,
): List<String> {
    if (solve(beats, rules) != null) return listOf("ya hay plan válido; no hace falta relajar nada")
    val tries: List<Pair<String, Rules>> =
        listOf(
            "subir maxFlash a 1.0" to
                rules.copy(
                    maxFlash = 1.0,
                    maxTotalFlash = Double.MAX_VALUE,
                    flashWindowBeats = 0,
                ),
            "subir presupuesto x2" to rules.copy(budget = rules.budget * 2 + 10, budgetPerCategory = emptyMap()),
            "permitir repetición adyacente" to rules.copy(noRepeatAdjacent = false, cooldownBeats = 0),
            "no exigir safe-zone" to rules.copy(safeZoneRequired = false),
            "quitar mínimos/requeridos" to
                rules.copy(
                    categoryMin = emptyMap(),
                    requiredPresets = emptySet(),
                    requiredTags = emptySet(),
                    minDistinctPresets = 0,
                    minDurationSec = 0.0,
                ),
            "quitar prohibidos" to
                rules.copy(
                    forbiddenPresets = emptySet(),
                    forbiddenCategories = emptySet(),
                    forbiddenTags = emptySet(),
                    forbiddenAdjacency = emptySet(),
                ),
            "ampliar duración máxima" to rules.copy(maxDurationSec = Double.MAX_VALUE),
            "quitar topes de texto/motion" to
                rules.copy(
                    maxTextCharsPerBeat = Int.MAX_VALUE,
                    maxTotalTextChars = Int.MAX_VALUE,
                    maxMotion = Double.MAX_VALUE,
                ),
        )
    val working = tries.filter { (_, relaxed) -> solve(beats, relaxed) != null }.map { it.first }
    return if (working.isEmpty()) {
        listOf("ninguna relajación simple alcanza: revisar diagnose() y los candidatos")
    } else {
        working
    }
}
