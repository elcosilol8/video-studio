package com.rotalex.videostudio.core.engine.director

import java.security.MessageDigest

/**
 * Idea 76 v2 — director: la IA (o quien sea) propone candidatos por beat;
 * un solver determinista elige, repara o rechaza con explicación. Sin modelo
 * IA adentro: esto es el contrato verificable que un proponente debe cumplir.
 */

data class Candidate(
    val beat: Int, val preset: String, val score: Double,
    val flash: Double = 0.0, val cost: Int = 1, val safeZoneOk: Boolean = true,
    val category: String = "default", val motion: Double = 0.0,
    val durationSec: Double = 1.0, val textChars: Int = 0, val energy: Double = 0.5,
    val tags: Set<String> = emptySet(), val variant: String = "",
) {
    init {
        require(beat >= 0 && preset.isNotBlank() && cost >= 0)
        require(flash in 0.0..1.0 && motion >= 0 && durationSec > 0 && textChars >= 0 && energy in 0.0..1.0)
    }
    /** Identidad canónica para hash/dedup: beat:preset@variante. */
    val key: String get() = if (variant.isEmpty()) "$beat:$preset" else "$beat:$preset@$variant"
}

data class Rules(
    // --- duras por candidato / acumuladas ---
    val maxFlash: Double = 0.2,                    // por beat
    val maxTotalFlash: Double = Double.MAX_VALUE,  // suma en todo el plan
    val flashWindowBeats: Int = 0,                 // ventana móvil (0 = off)
    val maxFlashInWindow: Double = Double.MAX_VALUE,
    val maxMotion: Double = Double.MAX_VALUE,
    val budget: Int = 100,
    val budgetPerCategory: Map<String, Int> = emptyMap(),
    val safeZoneRequired: Boolean = true,
    val maxTextCharsPerBeat: Int = Int.MAX_VALUE,
    val maxTotalTextChars: Int = Int.MAX_VALUE,
    // --- duras de secuencia ---
    val noRepeatAdjacent: Boolean = true,
    val cooldownBeats: Int = 0,                    // un preset no reaparece dentro de N beats
    val maxSamePreset: Int = Int.MAX_VALUE,
    val maxSameCategoryRun: Int = Int.MAX_VALUE,
    val forbiddenAdjacency: Set<Pair<String, String>> = emptySet(), // (previo, siguiente)
    // --- duras globales ---
    val categoryMin: Map<String, Int> = emptyMap(),
    val categoryMax: Map<String, Int> = emptyMap(),
    val requiredPresets: Set<String> = emptySet(),
    val forbiddenPresets: Set<String> = emptySet(),
    val forbiddenCategories: Set<String> = emptySet(),
    val requiredTags: Set<String> = emptySet(),    // cada tag en ≥1 elegido
    val forbiddenTags: Set<String> = emptySet(),
    val minDistinctPresets: Int = 0,
    val minDurationSec: Double = 0.0,
    val maxDurationSec: Double = Double.MAX_VALUE,
    // --- blandas (penalizaciones/bonos en el score efectivo) ---
    val costPenaltyPerUnit: Double = 0.0,
    val flashPenalty: Double = 0.0,
    val repeatPenalty: Double = 0.0,               // por repetición no adyacente de preset ya usado
    val diversityBonus: Double = 0.0,              // por preset nuevo en el plan
    val transitionPenalty: Map<Pair<String, String>, Double> = emptyMap(),
    val energyArc: List<Double> = emptyList(),     // energía objetivo por beat
    val energyArcWeight: Double = 0.0,             // penaliza |energy - objetivo| * peso
)

data class BeatContribution(
    val beat: Int, val preset: String, val baseScore: Double,
    val penalties: Double, val bonuses: Double, val effective: Double,
    val reasons: List<String>,
)

data class Plan(val chosen: List<Candidate>, val totalScore: Double,
                val contributions: List<BeatContribution> = emptyList()) {
    val baseScore: Double get() = chosen.sumOf { it.score }
    val totalCost: Int get() = chosen.sumOf { it.cost }
    val totalFlash: Double get() = chosen.sumOf { it.flash }
    val totalDurationSec: Double get() = chosen.sumOf { it.durationSec }
    val distinctPresets: Int get() = chosen.map { it.preset }.distinct().size
    /** Hash canónico estable: mismo plan = mismo hash, sin importar orden de mapas. */
    val hash: String get() = sha256Hex(canonical())
    fun canonical(): String = chosen.sortedBy { it.beat }.joinToString("|") { it.key }
    fun presets(): List<String> = chosen.sortedBy { it.beat }.map { it.preset }
}

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

/** Distancia de Hamming entre planes (posiciones con preset distinto). */
fun hamming(a: Plan, b: Plan): Int {
    val pa = a.presets(); val pb = b.presets()
    return (0 until maxOf(pa.size, pb.size)).count { pa.getOrNull(it) != pb.getOrNull(it) }
}
