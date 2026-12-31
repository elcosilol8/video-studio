package com.rotalex.videostudio.core.engine.publish.decision

/**
 * Format playbooks: proven short-video structures as data, so planning a week
 * is choosing structures deliberately (and rotating them) instead of
 * repeating whatever worked last. Performance per format feeds back through
 * the bandit in Experiments.kt.
 */

data class FormatPlaybook(
    val id: String,
    val name: String,
    val structure: String,
    val targetDurationSeconds: Int,
    val hookGuidance: String,
    val bodyGuidance: String,
    val ctaGuidance: String,
)

object FormatPlaybooks {
    val all: List<FormatPlaybook> =
        listOf(
            FormatPlaybook(
                id = "mini-story",
                name = "Mini historia",
                structure = "PAS + bucle abierto",
                targetDurationSeconds = 45,
                hookGuidance = "problema concreto",
                bodyGuidance = "agitar con evidencia",
                ctaGuidance = "micro-acción de hoy",
            ),
            FormatPlaybook(
                id = "listicle",
                name = "Lista numerada",
                structure = "N formas de X",
                targetDurationSeconds = 40,
                hookGuidance = "número + promesa",
                bodyGuidance = "un ítem por corte",
                ctaGuidance = "guardalo",
            ),
            FormatPlaybook(
                id = "mistake",
                name = "El error",
                structure = "error común + corrección",
                targetDurationSeconds = 35,
                hookGuidance = "el error",
                bodyGuidance = "por qué pasa y cómo se arregla",
                ctaGuidance = "probalo hoy",
            ),
            FormatPlaybook(
                id = "myth-bust",
                name = "Mito vs realidad",
                structure = "mito popular",
                targetDurationSeconds = 40,
                hookGuidance = "mito en pantalla",
                bodyGuidance = "evidencia en contra",
                ctaGuidance = "compartilo",
            ),
            FormatPlaybook(
                id = "before-after",
                name = "Antes/después",
                structure = "transformación visible",
                targetDurationSeconds = 30,
                hookGuidance = "antes",
                bodyGuidance = "proceso acelerado",
                ctaGuidance = "seguime para el proceso",
            ),
            FormatPlaybook(
                id = "tutorial",
                name = "Tutorial exprés",
                structure = "paso a paso",
                targetDurationSeconds = 60,
                hookGuidance = "resultado final",
                bodyGuidance = "pasos numerados",
                ctaGuidance = "guardalo y probalo",
            ),
            FormatPlaybook(
                id = "question-answer",
                name = "Pregunta y respuesta",
                structure = "pregunta de la audiencia",
                targetDurationSeconds = 40,
                hookGuidance = "pregunta textual",
                bodyGuidance = "respuesta con ejemplo",
                ctaGuidance = "dejá tu pregunta",
            ),
            FormatPlaybook(
                id = "data-story",
                name = "Dato que sorprende",
                structure = "estadística + contexto",
                targetDurationSeconds = 45,
                hookGuidance = "el dato",
                bodyGuidance = "qué significa para vos",
                ctaGuidance = "compartilo",
            ),
            FormatPlaybook(
                id = "challenge",
                name = "Desafío de N días",
                structure = "reto con seguimiento",
                targetDurationSeconds = 30,
                hookGuidance = "día 1 del reto",
                bodyGuidance = "progreso y fricción",
                ctaGuidance = "sumate al reto",
            ),
            FormatPlaybook(
                id = "comparison",
                name = "Comparación A vs B",
                structure = "dos opciones frente a frente",
                targetDurationSeconds = 45,
                hookGuidance = "A o B",
                bodyGuidance = "criterios uno por uno",
                ctaGuidance = "comentá tu elección",
            ),
            FormatPlaybook(
                id = "storytime",
                name = "Historia personal",
                structure = "anécdota con giro",
                targetDurationSeconds = 60,
                hookGuidance = "gancho narrativo",
                bodyGuidance = "tensión y giro",
                ctaGuidance = "seguime para la parte 2",
            ),
            FormatPlaybook(
                id = "checklist",
                name = "Checklist",
                structure = "lista accionable",
                targetDurationSeconds = 35,
                hookGuidance = "para qué sirve",
                bodyGuidance = "ítems tildados en pantalla",
                ctaGuidance = "guardalo",
            ),
        )

    private val byId = all.associateBy { it.id }

    fun of(id: String): FormatPlaybook? = byId[id]

    /**
     * Rotates formats for a planning window: no format repeats within
     * [minGap] posts, order follows the given preference ranking.
     */
    fun rotation(
        preferredIds: List<String>,
        count: Int,
        minGap: Int = 2,
    ): List<FormatPlaybook> {
        require(count >= 0) { "count must not be negative" }
        val pool =
            preferredIds
                .mapNotNull { byId[it] }
                .ifEmpty { all }
        val result = mutableListOf<FormatPlaybook>()
        var cursor = 0
        var guard = 0
        while (result.size < count && guard++ < count * pool.size + pool.size) {
            val candidate = pool[cursor % pool.size]
            cursor++
            val recent = result.takeLast(minGap).map { it.id }
            if (candidate.id in recent && pool.size > minGap) continue
            result += candidate
        }
        while (result.size < count) result += pool[result.size % pool.size]
        return result
    }

    /** Formats whose target duration fits a slot length budget. */
    fun fittingDuration(maxSeconds: Int): List<FormatPlaybook> =
        all
            .filter { it.targetDurationSeconds <= maxSeconds }
            .sortedByDescending { it.targetDurationSeconds }
}
