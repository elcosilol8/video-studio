package com.rotalex.videostudio.core.engine.director

import kotlin.math.abs

/** Idea 76 v2 — beam solver determinista + variantes + Pareto + explicación. */

enum class ViolationCode {
    FLASH_BEAT,
    FLASH_TOTAL,
    FLASH_WINDOW,
    MOTION,
    BUDGET,
    BUDGET_CATEGORY,
    SAFE_ZONE,
    TEXT_BEAT,
    TEXT_TOTAL,
    REPEAT_ADJACENT,
    COOLDOWN,
    MAX_SAME_PRESET,
    CATEGORY_RUN,
    FORBIDDEN_ADJACENCY,
    CATEGORY_MAX,
    FORBIDDEN_PRESET,
    FORBIDDEN_CATEGORY,
    FORBIDDEN_TAG,
    DURATION_MAX,
    CATEGORY_MIN_UNREACHABLE,
    REQUIRED_UNREACHABLE,
    DISTINCT_UNREACHABLE,
    DURATION_MIN_UNREACHABLE,
    TAG_UNREACHABLE,
}

data class Violation(
    val code: ViolationCode,
    val detail: String,
)

/** Violaciones duras de agregar [c] a un plan parcial [chosen] (beats ya elegidos). */
fun violationsFor(
    chosen: List<Candidate>,
    c: Candidate,
    rules: Rules,
): List<Violation> {
    val v = mutableListOf<Violation>()
    if (c.flash > rules.maxFlash) v += Violation(ViolationCode.FLASH_BEAT, "flash ${c.flash} > ${rules.maxFlash} en beat ${c.beat}")
    if (chosen.sumOf { it.flash } + c.flash > rules.maxTotalFlash) {
        v += Violation(ViolationCode.FLASH_TOTAL, "flash total ${chosen.sumOf { it.flash } + c.flash} > ${rules.maxTotalFlash}")
    }
    if (rules.flashWindowBeats > 0) {
        val window = chosen.takeLast(rules.flashWindowBeats - 1).sumOf { it.flash } + c.flash
        if (window > rules.maxFlashInWindow) {
            v += Violation(ViolationCode.FLASH_WINDOW, "flash en ventana ${rules.flashWindowBeats}: $window > ${rules.maxFlashInWindow}")
        }
    }
    if (c.motion > rules.maxMotion) v += Violation(ViolationCode.MOTION, "motion ${c.motion} > ${rules.maxMotion}")
    if (chosen.sumOf { it.cost } + c.cost > rules.budget) {
        v += Violation(ViolationCode.BUDGET, "costo ${chosen.sumOf { it.cost } + c.cost} > presupuesto ${rules.budget}")
    }
    rules.budgetPerCategory[c.category]?.let { cap ->
        val spent = chosen.filter { it.category == c.category }.sumOf { it.cost } + c.cost
        if (spent > cap) v += Violation(ViolationCode.BUDGET_CATEGORY, "categoría ${c.category}: $spent > $cap")
    }
    if (rules.safeZoneRequired && !c.safeZoneOk) v += Violation(ViolationCode.SAFE_ZONE, "fuera de safe-zone en beat ${c.beat}")
    if (c.textChars > rules.maxTextCharsPerBeat) {
        v += Violation(ViolationCode.TEXT_BEAT, "texto ${c.textChars} > ${rules.maxTextCharsPerBeat} en beat ${c.beat}")
    }
    if (chosen.sumOf { it.textChars } + c.textChars > rules.maxTotalTextChars) {
        v += Violation(ViolationCode.TEXT_TOTAL, "texto total > ${rules.maxTotalTextChars}")
    }
    val last = chosen.lastOrNull()
    if (rules.noRepeatAdjacent && last?.preset == c.preset) {
        v += Violation(ViolationCode.REPEAT_ADJACENT, "'${c.preset}' repetido adyacente en beat ${c.beat}")
    }
    if (rules.cooldownBeats > 0 && chosen.takeLast(rules.cooldownBeats).any { it.preset == c.preset }) {
        v += Violation(ViolationCode.COOLDOWN, "'${c.preset}' dentro de cooldown ${rules.cooldownBeats}")
    }
    if (chosen.count { it.preset == c.preset } + 1 > rules.maxSamePreset) {
        v += Violation(ViolationCode.MAX_SAME_PRESET, "'${c.preset}' supera ${rules.maxSamePreset} usos")
    }
    if (rules.maxSameCategoryRun < Int.MAX_VALUE) {
        var run = 1
        for (prev in chosen.asReversed()) {
            if (prev.category == c.category) run++ else break
        }
        if (run > rules.maxSameCategoryRun) {
            v += Violation(ViolationCode.CATEGORY_RUN, "racha de categoría ${c.category}: $run > ${rules.maxSameCategoryRun}")
        }
    }
    if (last != null && (last.preset to c.preset) in rules.forbiddenAdjacency) {
        v += Violation(ViolationCode.FORBIDDEN_ADJACENCY, "transición prohibida ${last.preset} -> ${c.preset}")
    }
    rules.categoryMax[c.category]?.let { cap ->
        if (chosen.count { it.category == c.category } + 1 > cap) {
            v += Violation(ViolationCode.CATEGORY_MAX, "categoría ${c.category} supera máximo $cap")
        }
    }
    if (c.preset in rules.forbiddenPresets) v += Violation(ViolationCode.FORBIDDEN_PRESET, "'${c.preset}' prohibido")
    if (c.category in rules.forbiddenCategories) v += Violation(ViolationCode.FORBIDDEN_CATEGORY, "categoría ${c.category} prohibida")
    val badTags = c.tags intersect rules.forbiddenTags
    if (badTags.isNotEmpty()) v += Violation(ViolationCode.FORBIDDEN_TAG, "tags prohibidos $badTags")
    if (chosen.sumOf { it.durationSec } + c.durationSec > rules.maxDurationSec) {
        v += Violation(ViolationCode.DURATION_MAX, "duración total > ${rules.maxDurationSec}s")
    }
    return v
}

/** Info de sufijo precalculada por beat: poda global O(reglas), no O(beats*candidatos). */
private class SuffixInfo(
    remaining: List<List<Candidate>>,
) {
    val beats: Int = remaining.size
    val categoryBeats: Map<String, Int> =
        remaining
            .flatMap { opts -> opts.map { it.category }.distinct() }
            .groupingBy { it }
            .eachCount()
    val presets: Set<String> = remaining.flatMap { opts -> opts.map { it.preset } }.toSet()
    val tags: Set<String> = remaining.flatMap { opts -> opts.flatMap { it.tags } }.toSet()
    val maxDuration: Double = remaining.sumOf { opts -> opts.maxOfOrNull { it.durationSec } ?: 0.0 }
}

/** ¿Todavía se pueden cumplir las reglas globales con los beats que quedan? Poda segura. */
private fun globalStillReachable(
    chosen: List<Candidate>,
    suffix: SuffixInfo,
    rules: Rules,
): Boolean {
    if (rules.categoryMin.isEmpty() &&
        rules.requiredPresets.isEmpty() &&
        rules.requiredTags.isEmpty() &&
        rules.minDistinctPresets == 0 &&
        rules.minDurationSec == 0.0
    ) {
        return true
    }
    for ((cat, min) in rules.categoryMin) {
        val have = chosen.count { it.category == cat }
        if (have + minOf(suffix.categoryBeats[cat] ?: 0, suffix.beats) < min) return false
    }
    for (preset in rules.requiredPresets) {
        if (chosen.none { it.preset == preset } && preset !in suffix.presets) return false
    }
    for (tag in rules.requiredTags) {
        if (chosen.none { tag in it.tags } && tag !in suffix.tags) return false
    }
    if (rules.minDistinctPresets > 0) {
        val chosenPresets = chosen.map { it.preset }.toSet()
        val futureDistinct = suffix.presets.count { it !in chosenPresets }
        if (chosenPresets.size + minOf(futureDistinct, suffix.beats) < rules.minDistinctPresets) return false
    }
    if (rules.minDurationSec > 0 &&
        chosen.sumOf { it.durationSec } + suffix.maxDuration < rules.minDurationSec
    ) {
        return false
    }
    return true
}

/** Violaciones globales de un plan completo (para verificar/explicar). */
fun globalViolations(
    plan: List<Candidate>,
    rules: Rules,
): List<Violation> {
    val v = mutableListOf<Violation>()
    for ((cat, min) in rules.categoryMin) {
        val have = plan.count { it.category == cat }
        if (have < min) v += Violation(ViolationCode.CATEGORY_MIN_UNREACHABLE, "categoría $cat: $have < mínimo $min")
    }
    for (preset in rules.requiredPresets) {
        if (plan.none { it.preset == preset }) {
            v += Violation(ViolationCode.REQUIRED_UNREACHABLE, "preset requerido '$preset' ausente")
        }
    }
    for (tag in rules.requiredTags) {
        if (plan.none { tag in it.tags }) {
            v += Violation(ViolationCode.TAG_UNREACHABLE, "tag requerido '$tag' ausente")
        }
    }
    if (plan.map { it.preset }.distinct().size < rules.minDistinctPresets) {
        v +=
            Violation(
                ViolationCode.DISTINCT_UNREACHABLE,
                "distintos ${plan.map { it.preset }.distinct().size} < ${rules.minDistinctPresets}",
            )
    }
    if (plan.sumOf { it.durationSec } < rules.minDurationSec) {
        v += Violation(ViolationCode.DURATION_MIN_UNREACHABLE, "duración ${plan.sumOf { it.durationSec }} < ${rules.minDurationSec}")
    }
    // duras incrementales re-verificadas en orden
    val prefix = mutableListOf<Candidate>()
    for (c in plan.sortedBy { it.beat }) {
        v += violationsFor(prefix, c, rules)
        prefix += c
    }
    return v
}

fun isValidPlan(
    plan: List<Candidate>,
    rules: Rules,
): Boolean = globalViolations(plan, rules).isEmpty()

/** Contribución efectiva de [c] tras [chosen]: score - penalizaciones + bonos, con razones. */
fun contribution(
    chosen: List<Candidate>,
    c: Candidate,
    rules: Rules,
): BeatContribution {
    var penalties = 0.0
    var bonuses = 0.0
    val reasons = mutableListOf<String>()
    if (rules.costPenaltyPerUnit > 0 && c.cost > 0) {
        val p = rules.costPenaltyPerUnit * c.cost
        penalties += p
        reasons += "costo ${c.cost} -> -$p"
    }
    if (rules.flashPenalty > 0 && c.flash > 0) {
        val p = rules.flashPenalty * c.flash
        penalties += p
        reasons += "flash ${c.flash} -> -$p"
    }
    if (chosen.any { it.preset == c.preset }) {
        if (rules.repeatPenalty >
            0
        ) {
            penalties += rules.repeatPenalty
            reasons += "repetición de '${c.preset}' -> -${rules.repeatPenalty}"
        }
    } else if (rules.diversityBonus > 0) {
        bonuses += rules.diversityBonus
        reasons += "preset nuevo '${c.preset}' -> +${rules.diversityBonus}"
    }
    chosen.lastOrNull()?.let { last ->
        rules.transitionPenalty[last.preset to c.preset]?.let { p ->
            penalties += p
            reasons += "transición ${last.preset}->${c.preset} -> -$p"
        }
    }
    if (rules.energyArcWeight > 0 && c.beat in rules.energyArc.indices) {
        val target = rules.energyArc[c.beat]
        val p = rules.energyArcWeight * abs(c.energy - target)
        penalties += p
        reasons += "energía ${c.energy} vs arco $target -> -$p"
    }
    if (reasons.isEmpty()) reasons += "score base sin ajustes"
    return BeatContribution(
        c.beat,
        c.preset,
        c.score,
        penalties,
        bonuses,
        c.score - penalties + bonuses,
        reasons,
    )
}

private data class Partial(
    val chosen: List<Candidate>,
    val score: Double,
    val contribs: List<BeatContribution>,
    val key: String = "",
    val cost: Int = 0,
    val flash: Double = 0.0,
)

/**
 * Beam search determinista. Orden total de desempate: score efectivo desc,
 * costo asc, flash asc, secuencia canónica asc. Mismo input = mismo plan.
 * Devuelve null si no hay plan válido (ver [diagnose] para el porqué).
 */
fun solve(
    beats: List<List<Candidate>>,
    rules: Rules,
    beamWidth: Int = 256,
): Plan? = solvePool(beats, rules, beamWidth).firstOrNull()

/** Pool final ordenado de planes válidos (para variantes/Pareto). */
fun solvePool(
    beats: List<List<Candidate>>,
    rules: Rules,
    beamWidth: Int = 256,
): List<Plan> {
    require(beamWidth > 0)
    if (beats.isEmpty()) {
        val empty = Plan(emptyList(), 0.0)
        return if (isValidPlan(emptyList(), rules)) listOf(empty) else emptyList()
    }
    var beam = listOf(Partial(emptyList(), 0.0, emptyList()))
    for ((index, options) in beats.withIndex()) {
        val suffix = SuffixInfo(beats.drop(index + 1))
        val next = mutableListOf<Partial>()
        for (partial in beam) {
            for (c in options) {
                if (violationsFor(partial.chosen, c, rules).isNotEmpty()) continue
                val newChosen = partial.chosen + c
                if (!globalStillReachable(newChosen, suffix, rules)) continue
                val contrib = contribution(partial.chosen, c, rules)
                next +=
                    Partial(
                        newChosen,
                        partial.score + contrib.effective,
                        partial.contribs + contrib,
                        if (partial.key.isEmpty()) c.key else partial.key + "|" + c.key,
                        partial.cost + c.cost,
                        partial.flash + c.flash,
                    )
            }
        }
        if (next.isEmpty()) return emptyList()
        beam =
            next
                .distinctBy { it.key }
                .sortedWith(
                    compareByDescending<Partial> { it.score }
                        .thenBy { it.cost }
                        .thenBy { it.flash }
                        .thenBy { it.key },
                ).take(beamWidth)
    }
    return beam
        .filter { isValidPlan(it.chosen, rules) }
        .map { Plan(it.chosen, it.score, it.contribs) }
}

/**
 * Variantes diversas: del pool, elige greedy planes con distancia de Hamming
 * ≥ [minDistance] entre sí (el primero es el óptimo del beam). Si no alcanza,
 * relaja la distancia de a 1 hasta completar [k] o agotar el pool.
 */
fun solveVariants(
    beats: List<List<Candidate>>,
    rules: Rules,
    k: Int = 3,
    minDistance: Int = 2,
    beamWidth: Int = 512,
): List<Plan> {
    val pool = solvePool(beats, rules, beamWidth)
    if (pool.isEmpty() || k <= 0) return emptyList()
    var distance = minDistance
    while (true) {
        val picked = mutableListOf<Plan>()
        for (plan in pool) {
            if (picked.all { hamming(it, plan) >= distance }) picked += plan
            if (picked.size == k) break
        }
        if (picked.size == k || distance == 0) return picked
        distance--
    }
}

data class VariantSpec(
    val label: String,
    val rules: Rules,
)

/**
 * Variantes por perfil de pesos: mismo problema, distintas preferencias
 * (barato, sin flash, diverso, fiel al arco). Dedup por hash, orden estable.
 */
fun solveVariantProfiles(
    beats: List<List<Candidate>>,
    base: Rules,
    profiles: List<VariantSpec> = defaultProfiles(base),
): List<Pair<String, Plan>> {
    val seen = mutableSetOf<String>()
    val out = mutableListOf<Pair<String, Plan>>()
    for (profile in profiles) {
        val plan = solve(beats, profile.rules) ?: continue
        if (seen.add(plan.hash)) out += profile.label to plan
    }
    return out
}

fun defaultProfiles(base: Rules): List<VariantSpec> =
    listOf(
        VariantSpec("optimo", base),
        VariantSpec("barato", base.copy(costPenaltyPerUnit = base.costPenaltyPerUnit + 0.5)),
        VariantSpec("sin-flash", base.copy(flashPenalty = base.flashPenalty + 10.0)),
        VariantSpec(
            "diverso",
            base.copy(
                diversityBonus = base.diversityBonus + 1.0,
                repeatPenalty = base.repeatPenalty + 1.0,
                noRepeatAdjacent = true,
            ),
        ),
    )

/** Frente de Pareto del pool: nadie lo supera en score, costo y flash a la vez. */
fun paretoFrontier(
    beats: List<List<Candidate>>,
    rules: Rules,
    beamWidth: Int = 512,
): List<Plan> {
    val pool = solvePool(beats, rules, beamWidth)
    return pool.filter { a ->
        pool.none { b ->
            b !== a &&
                b.totalScore >= a.totalScore &&
                b.totalCost <= a.totalCost &&
                b.totalFlash <= a.totalFlash &&
                (b.totalScore > a.totalScore || b.totalCost < a.totalCost || b.totalFlash < a.totalFlash)
        }
    }
}
