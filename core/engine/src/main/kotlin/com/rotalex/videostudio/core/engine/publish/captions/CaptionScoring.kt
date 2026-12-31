package com.rotalex.videostudio.core.engine.publish.captions

import com.rotalex.videostudio.core.engine.publish.core.foldDiacritics
import com.rotalex.videostudio.core.engine.publish.core.graphemeCount

/**
 * Hook and caption scoring heuristics. These are transparent, inspectable
 * rules (not a black-box model): every point of score names the feature that
 * earned it, so a creator can argue with the score and improve the caption.
 */

data class HookScore(
    val total: Double,
    val features: Map<String, Double>,
    val suggestions: List<String>,
)

object HookScorer {
    private val curiosityWords =
        listOf(
            "por qué",
            "porque",
            "cómo",
            "como",
            "secreto",
            "error",
            "nadie",
            "nunca",
            "siempre",
            "why",
            "how",
            "secret",
            "mistake",
            "nobody",
            "never",
            "always",
            "por que",
            "segredo",
            "erro",
        )
    private val payoffWords =
        listOf(
            "sin",
            "gratis",
            "rápido",
            "rapido",
            "fácil",
            "facil",
            "minutos",
            "free",
            "fast",
            "easy",
            "minutes",
            "grátis",
            "rápido",
        )
    private val weakOpeners =
        listOf(
            "hola",
            "buenas",
            "hoy les",
            "en este video",
            "en este vídeo",
            "hi guys",
            "hello",
            "in this video",
            "olá",
            "hoje vou",
        )

    /**
     * Scores a hook line in [0, 1]: brevity, specificity (numbers), curiosity
     * and payoff language, question form, and penalties for throat-clearing
     * openers and vague superlatives.
     */
    fun score(hook: String): HookScore {
        val text = hook.trim()
        val lower = foldDiacritics(text).lowercase()
        val features = linkedMapOf<String, Double>()
        val suggestions = mutableListOf<String>()

        val graphemes = graphemeCount(text)
        features["brevity"] =
            when {
                graphemes == 0 -> 0.0
                graphemes <= 45 -> 0.25
                graphemes <= 70 -> 0.18
                graphemes <= 100 -> 0.10
                else -> 0.0
            }
        if (graphemes > 70) suggestions += "shorten the hook; the first line must land instantly"

        val hasNumber = text.any { it.isDigit() }
        features["specificity"] = if (hasNumber) 0.20 else 0.0
        if (!hasNumber) suggestions += "add a concrete number or timeframe"

        features["curiosity"] = if (curiosityWords.any { lower.contains(foldDiacritics(it)) }) 0.20 else 0.0
        if (features["curiosity"] == 0.0) {
            suggestions += "open a curiosity gap (why/how/the mistake/nobody tells you)"
        }

        features["payoff"] = if (payoffWords.any { lower.contains(foldDiacritics(it)) }) 0.15 else 0.0

        features["question"] = if (text.contains('?') || text.contains('¿')) 0.10 else 0.0

        val weakOpener = weakOpeners.any { lower.startsWith(foldDiacritics(it)) }
        features["opener"] = if (weakOpener) -0.20 else 0.10
        if (weakOpener) suggestions += "cut the greeting; start with the claim"

        val vague =
            listOf("increíble", "increible", "amazing", "best ever", "el mejor")
                .any { lower.contains(foldDiacritics(it)) }
        if (vague) {
            features["vague_superlative"] = -0.10
            suggestions += "replace the superlative with evidence"
        }

        val total = features.values.sum().coerceIn(0.0, 1.0)
        return HookScore(total, features, suggestions)
    }

    /** Ranks hook alternatives, best first, stable on ties. */
    fun rank(hooks: List<String>): List<Pair<String, HookScore>> =
        hooks
            .map { it to score(it) }
            .sortedWith(
                compareByDescending<Pair<String, HookScore>> { it.second.total }
                    .thenBy { it.first },
            )
}

data class CaptionQuality(
    val total: Double,
    val hookScore: Double,
    val structureScore: Double,
    val ctaScore: Double,
    val readabilityScore: Double,
    val suggestions: List<String>,
)

object CaptionQualityScorer {
    /** Whole-caption quality: hook, structure, CTA presence, readability. */
    fun score(draft: CaptionDraft): CaptionQuality {
        val hook = HookScorer.score(draft.hook)
        val suggestions = hook.suggestions.toMutableList()

        var structure = 0.0
        if (draft.hook.isNotBlank()) structure += 0.4
        if (draft.body.isNotBlank()) structure += 0.3 else suggestions += "add a body with the substance"
        if (draft.hashtags.isNotEmpty()) structure += 0.3

        val cta =
            when {
                draft.callToAction.isBlank() -> {
                    suggestions += "add one specific call to action"
                    0.0
                }
                graphemeCount(draft.callToAction) <= 60 -> 1.0
                else -> 0.6
            }

        val assembled = draft.assemble()
        val sentences = assembled.split(Regex("[.!?]")).filter { it.isNotBlank() }
        val averageSentence =
            if (sentences.isEmpty()) {
                0.0
            } else {
                sentences.sumOf { graphemeCount(it) }.toDouble() / sentences.size
            }
        val readability =
            when {
                averageSentence == 0.0 -> 0.0
                averageSentence <= 80 -> 1.0
                averageSentence <= 120 -> 0.7
                else -> {
                    suggestions += "shorten sentences; average is ${averageSentence.toInt()} characters"
                    0.4
                }
            }

        val total =
            (hook.total * 0.4 + structure * 0.2 + cta * 0.2 + readability * 0.2)
                .coerceIn(0.0, 1.0)
        return CaptionQuality(total, hook.total, structure, cta, readability, suggestions)
    }
}
