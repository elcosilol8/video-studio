package com.rotalex.videostudio.core.engine.data

import com.rotalex.videostudio.core.engine.a11y.SemanticKind
import com.rotalex.videostudio.core.engine.a11y.SemanticLedger
import com.rotalex.videostudio.core.engine.a11y.SemanticPriority
import kotlin.math.abs
import kotlin.math.max

/** Severity of a script-check finding. */
enum class CheckSeverity { ERROR, WARNING, INFO }

/** One semantic script-check finding. */
data class ScriptFinding(
    val severity: CheckSeverity,
    val code: String,
    val message: String,
    val eventId: String? = null,
    val timeMs: Long? = null,
)

/** Script-check configuration: the editorial contract, as numbers. */
data class ScriptCheckConfig(
    val maxHookMs: Long = 3_000L,
    val maxSentenceWords: Int = 22,
    val maxWordsPerMinute: Double = 190.0,
    val minWordsPerMinute: Double = 110.0,
    val maxSilenceGapMs: Long = 2_500L,
    val requireCallToAction: Boolean = true,
    val requireOnScreenTextForNumbers: Boolean = true,
    val maxCaptionCps: Double = 20.0,
    val forbiddenPhrases: List<String> = emptyList(),
    val requiredPhrases: List<String> = emptyList(),
)

/** Full script-check report. */
data class ScriptCheckReport(
    val findings: List<ScriptFinding>,
    val wordCount: Int,
    val estimatedDurationMs: Long,
    val wordsPerMinute: Double,
    val hookMs: Long?,
    val readingLevel: Double,
) {
    /** Errors only. */
    val errors: List<ScriptFinding> get() = findings.filter { it.severity == CheckSeverity.ERROR }

    /** True when there are no errors. */
    val passes: Boolean get() = errors.isEmpty()

    /** Score 0..100: errors cost 15, warnings 4, info 1. */
    val score: Int get() {
        var penalty = 0
        for (finding in findings) {
            penalty +=
                when (finding.severity) {
                    CheckSeverity.ERROR -> 15
                    CheckSeverity.WARNING -> 4
                    CheckSeverity.INFO -> 1
                }
        }
        return max(0, 100 - penalty)
    }
}

/**
 * Semantic check of a video script against its ledger: does the script
 * hook fast, speak at a readable pace, show numbers on screen, avoid
 * dead air, end with a call to action, and stay captionable? This is
 * the editorial gate that runs before rendering, on meaning rather than
 * pixels. Rules are explicit and configurable; no opaque scoring model.
 */
object SemanticScriptCheck {
    private val numberPattern = Regex("""\d+([.,]\d+)?\s*(%|por ciento|percent|x|veces|segundos|seconds|minutos|minutes)?""")
    private val ctaPatterns =
        listOf(
            "seguime",
            "seguí",
            "follow",
            "suscribite",
            "subscribe",
            "comentá",
            "comment",
            "guardá",
            "save this",
            "compartí",
            "share",
            "probalo",
            "try it",
            "link",
            "hacelo ahora",
            "do it now",
            "empezá",
            "start now",
        )

    /** Runs all checks over [ledger] with [config]. */
    fun check(
        ledger: SemanticLedger,
        config: ScriptCheckConfig = ScriptCheckConfig(),
    ): ScriptCheckReport {
        val findings = mutableListOf<ScriptFinding>()
        val speech =
            ledger.events.filter {
                it.kind == SemanticKind.DIALOGUE || it.kind == SemanticKind.NARRATION
            }
        val fullText = speech.joinToString(" ") { it.text }
        val words = tokenize(fullText)
        val speechMs = speech.sumOf { it.range.durationMs }
        val wpm = if (speechMs == 0L) 0.0 else words.size * 60_000.0 / speechMs

        checkHook(ledger, speech, config, findings)
        checkPace(words.size, speechMs, wpm, config, findings)
        checkSentences(speech, config, findings)
        checkSilence(ledger, config, findings)
        checkNumbersOnScreen(ledger, speech, config, findings)
        checkCallToAction(fullText, config, findings)
        checkCaptionability(speech, config, findings)
        checkPhrases(fullText, config, findings)
        checkLedgerHealth(ledger, findings)

        return ScriptCheckReport(
            findings =
                findings.sortedWith(
                    compareBy({ it.severity.ordinal }, { it.timeMs ?: 0L }, { it.code }),
                ),
            wordCount = words.size,
            estimatedDurationMs = ledger.timelineMs,
            wordsPerMinute = wpm,
            hookMs = speech.firstOrNull()?.range?.startMs,
            readingLevel = readingLevel(fullText),
        )
    }

    private fun checkHook(
        ledger: SemanticLedger,
        speech: List<com.rotalex.videostudio.core.engine.a11y.SemanticEvent>,
        config: ScriptCheckConfig,
        findings: MutableList<ScriptFinding>,
    ) {
        val firstSpeech = speech.firstOrNull()
        if (firstSpeech == null) {
            findings += ScriptFinding(CheckSeverity.ERROR, "no-speech", "script has no dialogue or narration")
            return
        }
        if (firstSpeech.range.startMs > config.maxHookMs) {
            findings +=
                ScriptFinding(
                    CheckSeverity.WARNING,
                    "late-hook",
                    "first speech at ${firstSpeech.range.startMs}ms, hook budget ${config.maxHookMs}ms",
                    firstSpeech.id,
                    firstSpeech.range.startMs,
                )
        }
        val firstSentence = sentences(firstSpeech.text).firstOrNull().orEmpty()
        if (tokenize(firstSentence).size > 14) {
            findings +=
                ScriptFinding(
                    CheckSeverity.INFO,
                    "long-hook-sentence",
                    "opening sentence has ${tokenize(firstSentence).size} words; hooks land faster short",
                    firstSpeech.id,
                    firstSpeech.range.startMs,
                )
        }
        val hasVisualHook =
            ledger.events.any {
                it.range.startMs <= config.maxHookMs &&
                    (it.kind == SemanticKind.IMPORTANT_VISUAL || it.kind == SemanticKind.ON_SCREEN_TEXT)
            }
        if (!hasVisualHook) {
            findings +=
                ScriptFinding(
                    CheckSeverity.INFO,
                    "no-visual-hook",
                    "no important visual or on-screen text in the first ${config.maxHookMs}ms",
                    null,
                    0L,
                )
        }
    }

    private fun checkPace(
        wordCount: Int,
        speechMs: Long,
        wpm: Double,
        config: ScriptCheckConfig,
        findings: MutableList<ScriptFinding>,
    ) {
        if (wordCount == 0 || speechMs == 0L) return
        if (wpm > config.maxWordsPerMinute) {
            findings +=
                ScriptFinding(
                    CheckSeverity.WARNING,
                    "speech-too-fast",
                    "pace ${wpm.toInt()} wpm exceeds ${config.maxWordsPerMinute.toInt()} wpm",
                )
        }
        if (wpm < config.minWordsPerMinute) {
            findings +=
                ScriptFinding(
                    CheckSeverity.INFO,
                    "speech-slow",
                    "pace ${wpm.toInt()} wpm below ${config.minWordsPerMinute.toInt()} wpm",
                )
        }
    }

    private fun checkSentences(
        speech: List<com.rotalex.videostudio.core.engine.a11y.SemanticEvent>,
        config: ScriptCheckConfig,
        findings: MutableList<ScriptFinding>,
    ) {
        for (event in speech) {
            for (sentence in sentences(event.text)) {
                val count = tokenize(sentence).size
                if (count > config.maxSentenceWords) {
                    findings +=
                        ScriptFinding(
                            CheckSeverity.WARNING,
                            "long-sentence",
                            "sentence of $count words (max ${config.maxSentenceWords}): \"${sentence.take(60)}...\"",
                            event.id,
                            event.range.startMs,
                        )
                }
            }
            if (event.text.isNotBlank() &&
                !event.text
                    .trim()
                    .last()
                    .let { it in ".!?…" }
            ) {
                findings +=
                    ScriptFinding(
                        CheckSeverity.INFO,
                        "unterminated-speech",
                        "speech event does not end with terminal punctuation",
                        event.id,
                        event.range.startMs,
                    )
            }
        }
    }

    private fun checkSilence(
        ledger: SemanticLedger,
        config: ScriptCheckConfig,
        findings: MutableList<ScriptFinding>,
    ) {
        val gaps =
            ledger.gaps(
                setOf(SemanticKind.DIALOGUE, SemanticKind.NARRATION, SemanticKind.MUSIC),
                config.maxSilenceGapMs,
            )
        for (gap in gaps) {
            // Intro/outro silence is less harmful than mid-video dead air.
            val midVideo = gap.startMs > 1_000L && gap.endMs < ledger.timelineMs - 1_000L
            findings +=
                ScriptFinding(
                    if (midVideo) CheckSeverity.WARNING else CheckSeverity.INFO,
                    "silence-gap",
                    "no speech or music for ${gap.durationMs}ms starting at ${gap.startMs}ms",
                    null,
                    gap.startMs,
                )
        }
    }

    private fun checkNumbersOnScreen(
        ledger: SemanticLedger,
        speech: List<com.rotalex.videostudio.core.engine.a11y.SemanticEvent>,
        config: ScriptCheckConfig,
        findings: MutableList<ScriptFinding>,
    ) {
        if (!config.requireOnScreenTextForNumbers) return
        val onScreen = ledger.ofKind(SemanticKind.ON_SCREEN_TEXT)
        for (event in speech) {
            val numbers = numberPattern.findAll(event.text).map { it.value.trim() }.toList()
            for (number in numbers) {
                val shown =
                    onScreen.any { textEvent ->
                        textEvent.range.overlaps(event.range.expanded(1_500L)) &&
                            textEvent.text.contains(number.filter { it.isDigit() }.take(3))
                    }
                if (!shown && number.any { it.isDigit() }) {
                    findings +=
                        ScriptFinding(
                            CheckSeverity.WARNING,
                            "number-not-shown",
                            "spoken number \"$number\" has no matching on-screen text",
                            event.id,
                            event.range.startMs,
                        )
                }
            }
        }
    }

    private fun checkCallToAction(
        fullText: String,
        config: ScriptCheckConfig,
        findings: MutableList<ScriptFinding>,
    ) {
        if (!config.requireCallToAction) return
        val lowered = fullText.lowercase()
        val tail = lowered.takeLast(max(80, lowered.length / 4))
        if (ctaPatterns.none { tail.contains(it) }) {
            findings +=
                ScriptFinding(
                    CheckSeverity.WARNING,
                    "missing-cta",
                    "no call to action detected in the closing quarter of the script",
                )
        }
    }

    private fun checkCaptionability(
        speech: List<com.rotalex.videostudio.core.engine.a11y.SemanticEvent>,
        config: ScriptCheckConfig,
        findings: MutableList<ScriptFinding>,
    ) {
        for (event in speech) {
            if (event.range.durationMs == 0L) continue
            val cps = event.text.trim().length * 1000.0 / event.range.durationMs
            if (cps > config.maxCaptionCps) {
                findings +=
                    ScriptFinding(
                        CheckSeverity.WARNING,
                        "caption-cps",
                        "speech needs ${cps.toInt()} cps captions (max ${config.maxCaptionCps.toInt()})",
                        event.id,
                        event.range.startMs,
                    )
            }
        }
        val overlapping = speech.zipWithNext().any { (a, b) -> a.range.overlaps(b.range) }
        if (overlapping) {
            findings +=
                ScriptFinding(
                    CheckSeverity.INFO,
                    "overlapping-speech",
                    "speech events overlap; captions will need speaker labels",
                )
        }
    }

    private fun checkPhrases(
        fullText: String,
        config: ScriptCheckConfig,
        findings: MutableList<ScriptFinding>,
    ) {
        val lowered = fullText.lowercase()
        for (phrase in config.forbiddenPhrases) {
            if (lowered.contains(phrase.lowercase())) {
                findings +=
                    ScriptFinding(
                        CheckSeverity.ERROR,
                        "forbidden-phrase",
                        "script contains forbidden phrase \"$phrase\"",
                    )
            }
        }
        for (phrase in config.requiredPhrases) {
            if (!lowered.contains(phrase.lowercase())) {
                findings +=
                    ScriptFinding(
                        CheckSeverity.ERROR,
                        "missing-required-phrase",
                        "script is missing required phrase \"$phrase\"",
                    )
            }
        }
    }

    private fun checkLedgerHealth(
        ledger: SemanticLedger,
        findings: MutableList<ScriptFinding>,
    ) {
        for (issue in ledger.validate()) {
            findings +=
                ScriptFinding(
                    when (issue.severity) {
                        SemanticPriority.CRITICAL, SemanticPriority.HIGH -> CheckSeverity.ERROR
                        SemanticPriority.NORMAL -> CheckSeverity.WARNING
                        else -> CheckSeverity.INFO
                    },
                    "ledger-${issue.code}",
                    issue.message,
                    issue.eventId,
                )
        }
        val coverage = ledger.coverage()
        if (coverage.uncoveredCriticalIds.isNotEmpty()) {
            findings +=
                ScriptFinding(
                    CheckSeverity.ERROR,
                    "uncovered-critical",
                    "critical events without text: ${coverage.uncoveredCriticalIds.joinToString()}",
                )
        }
    }

    /** Splits text into sentences on terminal punctuation. */
    fun sentences(text: String): List<String> = text.split(Regex("(?<=[.!?…])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }

    /** Word tokens of a text. */
    fun tokenize(text: String): List<String> = text.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }

    /**
     * Flesch-style reading ease adapted by syllable heuristic (vowel
     * groups). Higher = easier. Works acceptably for Spanish and English
     * scripts; it is a triage signal, not a linguistic claim.
     */
    fun readingLevel(text: String): Double {
        val words = tokenize(text)
        if (words.isEmpty()) return 0.0
        val sentenceCount = max(1, sentences(text).size)
        val syllables = words.sumOf { countSyllables(it) }
        val wordsPerSentence = words.size.toDouble() / sentenceCount
        val syllablesPerWord = syllables.toDouble() / words.size
        return 206.835 - 1.015 * wordsPerSentence - 84.6 * syllablesPerWord
    }

    private fun countSyllables(word: String): Int {
        val vowels = "aeiouáéíóúü"
        var count = 0
        var previousWasVowel = false
        for (ch in word) {
            val isVowel = ch in vowels
            if (isVowel && !previousWasVowel) count++
            previousWasVowel = isVowel
        }
        return max(1, count)
    }

    /** Repetition check: most repeated content word and its share. */
    fun repetition(text: String): Pair<String, Double>? {
        val stopWords =
            setOf(
                "el",
                "la",
                "los",
                "las",
                "de",
                "que",
                "y",
                "en",
                "un",
                "una",
                "es",
                "the",
                "a",
                "an",
                "and",
                "of",
                "to",
                "in",
                "is",
                "you",
                "it",
            )
        val words = tokenize(text).filter { it !in stopWords && it.length > 2 }
        if (words.isEmpty()) return null
        val counts = words.groupingBy { it }.eachCount()
        val (word, count) = counts.maxByOrNull { it.value } ?: return null
        return word to count.toDouble() / words.size
    }

    /** Absolute difference helper for callers comparing scores. */
    internal fun scoreDelta(
        a: ScriptCheckReport,
        b: ScriptCheckReport,
    ): Int = abs(a.score - b.score)
}
