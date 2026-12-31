package com.rotalex.videostudio.core.engine.i18n

import kotlin.math.ceil

/**
 * Translation expansion and fit prediction.
 *
 * A caption that fits in English routinely overflows in German and a
 * narration that fits its slot in Spanish may not in Portuguese. This
 * file predicts translated length from per-language expansion factors
 * (relative to English, the usual pivot) and turns the prediction into
 * concrete verdicts: will this cue still be readable, will this voice
 * segment still fit its slot, what budget should the design reserve.
 *
 * Factors are planning heuristics from localization practice, not
 * guarantees; [TranslationQa] checks the real text once it exists.
 */
object TextExpansion {
    /**
     * Average character-count factor relative to English for the same
     * content. Values below 1 contract (CJK), above 1 expand.
     */
    private val FACTOR_VS_ENGLISH: Map<String, Double> =
        mapOf(
            "en" to 1.00,
            "es" to 1.25,
            "pt" to 1.25,
            "fr" to 1.20,
            "it" to 1.25,
            "de" to 1.30,
            "nl" to 1.15,
            "ca" to 1.20,
            "gl" to 1.25,
            "eu" to 1.10,
            "pl" to 1.15,
            "cs" to 1.10,
            "sk" to 1.10,
            "hu" to 1.15,
            "ro" to 1.20,
            "bg" to 1.10,
            "hr" to 1.10,
            "sr" to 1.10,
            "sl" to 1.10,
            "ru" to 1.15,
            "uk" to 1.15,
            "el" to 1.15,
            "tr" to 1.10,
            "sv" to 1.10,
            "da" to 1.10,
            "nb" to 1.10,
            "fi" to 1.10,
            "ar" to 1.10,
            "he" to 0.95,
            "fa" to 1.05,
            "ur" to 1.05,
            "hi" to 1.10,
            "bn" to 1.10,
            "ta" to 1.15,
            "te" to 1.15,
            "th" to 0.90,
            "vi" to 1.10,
            "id" to 1.15,
            "ms" to 1.15,
            "fil" to 1.20,
            "ja" to 0.60,
            "zh" to 0.55,
            "ko" to 0.75,
        )

    /** Expansion factor of [language] relative to English (1.0 unknown). */
    fun factorVsEnglish(language: String): Double = FACTOR_VS_ENGLISH[language.lowercase()] ?: 1.10

    /** Languages with a measured factor, sorted. */
    fun knownLanguages(): List<String> = FACTOR_VS_ENGLISH.keys.sorted()

    /**
     * Predicted character count of [sourceText] translated from
     * [source] to [target]. Short strings expand proportionally more
     * (a one-word button can double), so a small-string bonus applies.
     */
    fun estimateLength(
        sourceText: String,
        source: LanguageTag,
        target: LanguageTag,
    ): Int {
        val sourceLength = TextMetrics.graphemeCount(sourceText)
        if (sourceLength == 0) return 0
        if (source.language == target.language) return sourceLength
        val ratio = factorVsEnglish(target.language) / factorVsEnglish(source.language)
        val shortBonus =
            when {
                sourceLength <= 5 -> 1.30
                sourceLength <= 10 -> 1.15
                sourceLength <= 20 -> 1.05
                else -> 1.00
            }
        return ceil(sourceLength * ratio * shortBonus).toInt()
    }

    /** Predicted length range (optimistic..pessimistic, ±15%). */
    fun estimateLengthRange(
        sourceText: String,
        source: LanguageTag,
        target: LanguageTag,
    ): IntRange {
        val estimate = estimateLength(sourceText, source, target)
        val low = (estimate * 0.85).toInt().coerceAtLeast(1)
        val high = ceil(estimate * 1.15).toInt()
        return low..high
    }

    /**
     * Character budget a design should reserve for [sourceText] when it
     * will ship in [targets]: the worst predicted length across targets.
     */
    fun recommendedBudget(
        sourceText: String,
        source: LanguageTag,
        targets: List<LanguageTag>,
    ): Int {
        if (targets.isEmpty()) return TextMetrics.graphemeCount(sourceText)
        return targets.maxOf { estimateLengthRange(sourceText, source, it).last }
    }

    /** True when the predicted translation fits [maxChars]. */
    fun fitsBudget(
        sourceText: String,
        source: LanguageTag,
        target: LanguageTag,
        maxChars: Int,
    ): Boolean = estimateLength(sourceText, source, target) <= maxChars
}

/** Fit verdict for a predicted translation. */
enum class FitVerdict {
    /** Comfortably within limits. */
    FITS,

    /** Within limits but close; translator must stay concise. */
    TIGHT,

    /** Predicted to break a limit; re-time, split or shorten. */
    OVERFLOW,
}

/** Predicted fit of one subtitle cue after translation. */
data class CueFitAssessment(
    val sourceCue: SubtitleCue,
    val targetLocale: LanguageTag,
    val predictedChars: Int,
    val predictedCps: Double,
    val predictedLines: Int,
    val requiredDurationMs: Long,
    val verdict: FitVerdict,
    val reasons: List<String>,
)

/** Subtitle translation fit prediction and remediation hints. */
object SubtitleFit {
    /**
     * Predicts whether [cue] translated into [targetLocale] stays
     * readable in its current timing under the target profile rules.
     */
    fun assess(
        cue: SubtitleCue,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
        rules: SubtitleRules =
            SubtitleRules.fromProfile(
                LocaleProfiles.resolve(targetLocale),
            ),
    ): CueFitAssessment {
        val predictedChars =
            TextExpansion.estimateLength(
                cue.plainOneLine,
                sourceLocale,
                targetLocale,
            )
        val predictedCps =
            if (cue.durationMs == 0L) {
                Double.POSITIVE_INFINITY
            } else {
                predictedChars / cue.durationSeconds
            }
        val predictedLines =
            ceil(
                predictedChars.toDouble() / rules.maxLineChars,
            ).toInt().coerceAtLeast(1)
        val requiredMs =
            ReadingSpeed.requiredMs(
                "a".repeat(predictedChars),
                rules.maxCps,
            )
        val reasons = mutableListOf<String>()
        var verdict = FitVerdict.FITS
        if (predictedCps > rules.maxCps) {
            verdict = FitVerdict.OVERFLOW
            reasons +=
                "predicted %.1f CPS over %.1f limit".format(
                    predictedCps,
                    rules.maxCps,
                )
        } else if (predictedCps > rules.maxCps * rules.cpsWarningRatio) {
            verdict = FitVerdict.TIGHT
            reasons += "predicted CPS near the limit"
        }
        if (predictedLines > rules.maxLines) {
            verdict = FitVerdict.OVERFLOW
            reasons += "predicted $predictedLines lines over ${rules.maxLines}"
        } else if (predictedLines == rules.maxLines &&
            predictedChars > rules.maxLineChars * rules.maxLines * 0.9
        ) {
            if (verdict == FitVerdict.FITS) verdict = FitVerdict.TIGHT
            reasons += "predicted text nearly fills every line"
        }
        if (requiredMs > cue.durationMs && verdict == FitVerdict.FITS) {
            verdict = FitVerdict.TIGHT
            reasons += "needs $requiredMs ms, cue has ${cue.durationMs} ms"
        }
        return CueFitAssessment(
            sourceCue = cue,
            targetLocale = targetLocale,
            predictedChars = predictedChars,
            predictedCps = predictedCps,
            predictedLines = predictedLines,
            requiredDurationMs = requiredMs,
            verdict = verdict,
            reasons = reasons,
        )
    }

    /** Assessments for a whole track, worst verdicts first. */
    fun assessTrack(
        track: SubtitleTrack,
        targetLocale: LanguageTag,
    ): List<CueFitAssessment> =
        track.cues
            .map { assess(it, track.locale, targetLocale) }
            .sortedByDescending { it.verdict.ordinal }

    /** Fraction of cues predicted to overflow, 0.0..1.0. */
    fun overflowFraction(
        track: SubtitleTrack,
        targetLocale: LanguageTag,
    ): Double {
        if (track.isEmpty()) return 0.0
        val assessments = assessTrack(track, targetLocale)
        return assessments
            .count { it.verdict == FitVerdict.OVERFLOW }
            .toDouble() / assessments.size
    }

    /**
     * How many cues the translated text should be split into to stay
     * readable, assuming the same total duration can be subdivided.
     */
    fun suggestedCueCount(
        assessment: CueFitAssessment,
        rules: SubtitleRules,
    ): Int {
        val byLines =
            ceil(
                assessment.predictedLines.toDouble() / rules.maxLines,
            ).toInt()
        val bySpeed =
            ceil(
                assessment.requiredDurationMs.toDouble() /
                    assessment.sourceCue.durationMs.coerceAtLeast(1),
            ).toInt()
        return maxOf(1, byLines, bySpeed)
    }
}

/** Predicted fit of a narration segment in a fixed time slot. */
data class VoiceFitAssessment(
    val segment: VoiceSegment,
    val slotMs: Long,
    val estimatedMs: Long,
    val verdict: FitVerdict,
    val rateNeeded: Double,
    val maxWords: Int,
)

/** Narration slot fit and trimming help. */
object VoiceFit {
    /** Assesses [segment] against a [slotMs] narration slot. */
    fun assess(
        segment: VoiceSegment,
        slotMs: Long,
    ): VoiceFitAssessment {
        require(slotMs > 0) { "slotMs must be positive" }
        val estimated = segment.estimatedMs()
        val profile = LocaleProfiles.resolve(segment.locale)
        val verdict =
            when {
                estimated > slotMs -> FitVerdict.OVERFLOW
                estimated > slotMs * 0.9 -> FitVerdict.TIGHT
                else -> FitVerdict.FITS
            }
        return VoiceFitAssessment(
            segment = segment,
            slotMs = slotMs,
            estimatedMs = estimated,
            verdict = verdict,
            rateNeeded =
                if (estimated <= slotMs) {
                    1.0
                } else {
                    (estimated.toDouble() / slotMs).coerceAtMost(1.6)
                },
            maxWords = VoiceScript.maxWordsForSlot(slotMs, profile, segment.prosody.rate),
        )
    }

    private val FILLERS: Map<String, Set<String>> =
        mapOf(
            "es" to
                setOf(
                    "bueno",
                    "pues",
                    "este",
                    "eh",
                    "o sea",
                    "digamos",
                    "en realidad",
                    "básicamente",
                    "literalmente",
                    "tipo",
                    "como que",
                ),
            "en" to
                setOf(
                    "well",
                    "um",
                    "uh",
                    "like",
                    "you know",
                    "actually",
                    "basically",
                    "literally",
                    "i mean",
                    "sort of",
                    "kind of",
                ),
            "pt" to
                setOf(
                    "bem",
                    "então",
                    "tipo",
                    "sabe",
                    "na verdade",
                    "basicamente",
                ),
        )

    /** Filler phrases known for [language]. */
    fun fillers(language: String): Set<String> = FILLERS[language.lowercase()] ?: emptySet()

    /**
     * Removes filler phrases from [text] — the cheapest way to make a
     * narration fit its slot without losing content. Punctuation and
     * capitalisation of the remainder are repaired lightly.
     */
    fun trimFillers(
        text: String,
        locale: LanguageTag,
    ): String {
        var result = text
        for (filler in fillers(locale.language).sortedByDescending { it.length }) {
            result =
                result.replace(
                    Regex(
                        """(?i)(?<![\p{L}])${Regex.escape(filler)}(?![\p{L}])\s*,?\s*""",
                    ),
                    "",
                )
        }
        result =
            TextMetrics
                .collapseWhitespace(result)
                .replace(" .", ".")
                .replace(" ,", ",")
                .replace(",.", ".")
        if (result.isNotEmpty() && text.firstOrNull()?.isUpperCase() == true) {
            result = result.replaceFirstChar { it.uppercase() }
        }
        return result
    }

    /**
     * Trims [segment] to fit [slotMs]: fillers first, then trailing
     * clauses after commas, never cutting mid-word. Returns the segment
     * unchanged when it already fits.
     */
    fun trimToFit(
        segment: VoiceSegment,
        slotMs: Long,
    ): VoiceSegment {
        if (assess(segment, slotMs).verdict != FitVerdict.OVERFLOW) return segment
        var text = trimFillers(segment.text, segment.locale)
        var candidate = segment.copy(text = text)
        if (assess(candidate, slotMs).verdict != FitVerdict.OVERFLOW) return candidate
        // Drop trailing comma clauses while still overflowing.
        while (text.contains(",") && text.length > 20) {
            text = text.substringBeforeLast(",").trimEnd()
            if (!text.endsWith(".") && !text.endsWith("!") && !text.endsWith("?")) {
                text += "."
            }
            candidate = segment.copy(text = text)
            if (assess(candidate, slotMs).verdict != FitVerdict.OVERFLOW) {
                return candidate
            }
            text = text.removeSuffix(".")
        }
        return candidate
    }
}
