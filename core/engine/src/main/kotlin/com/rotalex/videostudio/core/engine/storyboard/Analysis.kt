package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.max
import kotlin.math.min

/**
 * Script analysis: per-character statistics, dialogue balance, location
 * usage, readability of narration text, and structural ratios used to
 * judge whether a piece fits short-form constraints.
 *
 * Readability uses Fernández-Huerta (Spanish) and Flesch Reading Ease
 * (English) with the syllable counter from [NarrationTiming]; scores are
 * comparable across drafts of the same script, not absolute truths.
 */

/** Statistics for one speaking character. */
data class CharacterStats(
    val name: String,
    val lines: Int,
    val words: Int,
    val scenes: List<Int>,
    val firstScene: Int,
    val lastScene: Int,
    val estimatedSeconds: Double,
    val shareOfDialogue: Double,
    val averageLineWords: Double,
    val longestLineWords: Int,
    val questions: Int,
    val exclamations: Int,
)

/** Usage statistics for one location. */
data class LocationStats(
    val locationKey: String,
    val scenes: List<Int>,
    val estimatedSeconds: Double,
    val dayScenes: Int,
    val nightScenes: Int,
    val interiorScenes: Int,
    val exteriorScenes: Int,
)

/** Whole-script analysis summary. */
data class ScriptAnalysis(
    val title: String,
    val sceneCount: Int,
    val characterCount: Int,
    val locationCount: Int,
    val dialogueWords: Int,
    val actionWords: Int,
    val dialogueRatio: Double,
    val estimatedSeconds: Double,
    val characters: List<CharacterStats>,
    val locations: List<LocationStats>,
    val readability: Double,
    val averageSentenceWords: Double,
)

object ScriptAnalysisEngine {
    /** Full analysis under a narration [profile]. */
    fun analyze(
        script: Script,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): ScriptAnalysis {
        val timing = NarrationTiming.timeScript(script, profile)
        val totalWords = max(1, script.totalWordCount)
        val spokenText = script.scenes.joinToString(" ") { it.spokenText() }
        return ScriptAnalysis(
            title = script.title,
            sceneCount = script.sceneCount,
            characterCount = script.characters.size,
            locationCount = script.locations.size,
            dialogueWords = script.dialogueWordCount,
            actionWords = script.actionWordCount,
            dialogueRatio =
                StoryboardMath.roundTo(
                    script.dialogueWordCount.toDouble() / totalWords,
                    4,
                ),
            estimatedSeconds = timing.totalSeconds,
            characters = characterStats(script, profile),
            locations = locationStats(script, timing),
            readability = readability(spokenText, profile.language),
            averageSentenceWords = averageSentenceWords(spokenText),
        )
    }

    /** Per-character stats sorted by dialogue words descending. */
    fun characterStats(
        script: Script,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): List<CharacterStats> {
        val totalDialogue = max(1, script.dialogueWordCount)
        return script.characters
            .map { name ->
                var lines = 0
                var words = 0
                var seconds = 0.0
                var longest = 0
                var questions = 0
                var exclamations = 0
                val scenes = mutableListOf<Int>()
                for (scene in script.scenes) {
                    var spokeHere = false
                    for (element in scene.elements) {
                        if (!element.isSpoken || element.character != name) {
                            continue
                        }
                        spokeHere = true
                        lines++
                        words += element.wordCount
                        longest = max(longest, element.wordCount)
                        seconds +=
                            NarrationTiming
                                .estimate(
                                    element.text,
                                    profile,
                                ).totalSeconds
                        questions += element.text.count { it == '?' }
                        exclamations += element.text.count { it == '!' }
                    }
                    if (spokeHere) scenes.add(scene.number)
                }
                CharacterStats(
                    name = name,
                    lines = lines,
                    words = words,
                    scenes = scenes,
                    firstScene = scenes.firstOrNull() ?: 0,
                    lastScene = scenes.lastOrNull() ?: 0,
                    estimatedSeconds = StoryboardMath.seconds3(seconds),
                    shareOfDialogue =
                        StoryboardMath.roundTo(
                            words.toDouble() / totalDialogue,
                            4,
                        ),
                    averageLineWords =
                        if (lines == 0) {
                            0.0
                        } else {
                            StoryboardMath.roundTo(words.toDouble() / lines, 2)
                        },
                    longestLineWords = longest,
                    questions = questions,
                    exclamations = exclamations,
                )
            }.sortedWith(
                compareByDescending<CharacterStats> { it.words }
                    .thenBy { it.name },
            )
    }

    /** Per-location stats sorted by screen time descending. */
    fun locationStats(
        script: Script,
        timing: ScriptTiming,
    ): List<LocationStats> {
        val timingByScene = timing.scenes.associateBy { it.sceneNumber }
        return script.locations
            .map { key ->
                val scenes = script.scenesAt(key)
                LocationStats(
                    locationKey = key,
                    scenes = scenes.map { it.number },
                    estimatedSeconds =
                        StoryboardMath.seconds3(
                            scenes.sumOf {
                                timingByScene[it.number]?.totalSeconds ?: 0.0
                            },
                        ),
                    dayScenes =
                        scenes.count {
                            it.heading.timeOfDay == TimeOfDay.DAY ||
                                it.heading.timeOfDay == TimeOfDay.MORNING
                        },
                    nightScenes = scenes.count { it.heading.timeOfDay.isNightLike },
                    interiorScenes =
                        scenes.count {
                            it.heading.kind == SceneHeadingKind.INT
                        },
                    exteriorScenes =
                        scenes.count {
                            it.heading.kind == SceneHeadingKind.EXT
                        },
                )
            }.sortedWith(
                compareByDescending<LocationStats> { it.estimatedSeconds }
                    .thenBy { it.locationKey },
            )
    }

    /**
     * Readability score 0..100 (higher = easier).
     * Spanish: Fernández-Huerta. English: Flesch Reading Ease.
     */
    fun readability(
        text: String,
        language: NarrationLanguage,
    ): Double {
        val words = TextMetrics.words(text)
        if (words.isEmpty()) return 0.0
        val sentences = max(1, TextMetrics.sentenceCount(text))
        val syllables =
            words.sumOf {
                NarrationTiming.countSyllables(it, language)
            }
        val syllablesPer100Words = syllables.toDouble() / words.size * 100
        val sentencesPer100Words = sentences.toDouble() / words.size * 100
        val score =
            when (language) {
                NarrationLanguage.SPANISH ->
                    206.84 - 0.60 * syllablesPer100Words -
                        1.02 * sentencesPer100Words
                NarrationLanguage.ENGLISH -> {
                    val wordsPerSentence = words.size.toDouble() / sentences
                    val syllablesPerWord = syllables.toDouble() / words.size
                    206.835 - 1.015 * wordsPerSentence -
                        84.6 * syllablesPerWord
                }
            }
        return StoryboardMath.roundTo(
            StoryboardMath.clamp(score, 0.0, 100.0),
            1,
        )
    }

    /** Qualitative band for a readability score (Spanish labels). */
    fun readabilityBand(score: Double): String =
        when {
            score >= 90 -> "muy fácil"
            score >= 80 -> "fácil"
            score >= 70 -> "bastante fácil"
            score >= 60 -> "normal"
            score >= 50 -> "bastante difícil"
            score >= 30 -> "difícil"
            else -> "muy difícil"
        }

    fun averageSentenceWords(text: String): Double {
        val sentences = TextMetrics.sentences(text)
        if (sentences.isEmpty()) return 0.0
        val words = TextMetrics.wordCount(text)
        return StoryboardMath.roundTo(words.toDouble() / sentences.size, 2)
    }

    /** Longest spoken lines in the script (character, scene, words). */
    fun longestLines(
        script: Script,
        limit: Int = 5,
    ): List<LongLine> {
        val lines = mutableListOf<LongLine>()
        for (scene in script.scenes) {
            for (element in scene.elements) {
                if (element.isSpoken) {
                    lines.add(
                        LongLine(
                            character = element.character ?: "",
                            sceneNumber = scene.number,
                            words = element.wordCount,
                            text = element.text,
                        ),
                    )
                }
            }
        }
        return lines
            .sortedWith(
                compareByDescending<LongLine> { it.words }
                    .thenBy { it.sceneNumber },
            ).take(limit)
    }

    /**
     * Dialogue balance: Gini-like concentration of dialogue share.
     * 0 = perfectly even across speakers, near 1 = one voice dominates.
     * Single-speaker scripts return 1.0 by definition.
     */
    fun dialogueConcentration(script: Script): Double {
        val stats = characterStats(script)
        if (stats.size <= 1) return if (stats.isEmpty()) 0.0 else 1.0
        val shares = stats.map { it.shareOfDialogue }.sorted()
        val n = shares.size
        var cumulative = 0.0
        for ((i, share) in shares.withIndex()) {
            cumulative += (i + 1) * share
        }
        val gini = (2 * cumulative) / (n * shares.sum()) - (n + 1).toDouble() / n
        return StoryboardMath.roundTo(StoryboardMath.clamp(gini, 0.0, 1.0), 4)
    }

    /**
     * Short-form fitness checks against a target duration window.
     * Returns findings; empty means the piece fits the format.
     */
    fun shortFormFindings(
        script: Script,
        targetSeconds: Double = 60.0,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        val timing = NarrationTiming.timeScript(script, profile)
        val drift = NarrationTiming.driftRatio(timing.totalSeconds, targetSeconds)
        when {
            drift > 0.25 ->
                findings.add(
                    Finding(
                        "over-target-duration",
                        Severity.WARNING,
                        "Estimated ${StoryboardMath.formatTimecode(timing.totalSeconds)} " +
                            "is ${(drift * 100).toInt()}% over the " +
                            "${StoryboardMath.formatTimecode(targetSeconds)} target; " +
                            "cut about " +
                            NarrationTiming.wordDeltaForTarget(
                                script.scenes.joinToString(" ") { it.spokenText() },
                                targetSeconds,
                                profile,
                            ) + " spoken words",
                        0,
                    ),
                )
            drift < -0.35 ->
                findings.add(
                    Finding(
                        "under-target-duration",
                        Severity.INFO,
                        "Estimated ${StoryboardMath.formatTimecode(timing.totalSeconds)} " +
                            "is ${(-drift * 100).toInt()}% under the " +
                            "${StoryboardMath.formatTimecode(targetSeconds)} target",
                        0,
                    ),
                )
        }
        val firstScene = script.scenes.firstOrNull()
        if (firstScene != null &&
            firstScene.dialogueWordCount == 0 &&
            script.sceneCount > 1
        ) {
            findings.add(
                Finding(
                    "silent-opening",
                    Severity.WARNING,
                    "First scene has no dialogue; the hook is purely visual",
                    firstScene.number,
                ),
            )
        }
        for (line in longestLines(script, 3)) {
            if (line.words > 45) {
                findings.add(
                    Finding(
                        "very-long-line",
                        Severity.INFO,
                        "${line.character} has a ${line.words}-word line in " +
                            "scene ${line.sceneNumber}; consider splitting",
                        line.sceneNumber,
                    ),
                )
            }
        }
        val analysis = analyze(script, profile)
        if (analysis.readability in 0.1..44.9 &&
            script.dialogueWordCount >= 80
        ) {
            findings.add(
                Finding(
                    "hard-to-follow",
                    Severity.INFO,
                    "Narration readability is ${analysis.readability} " +
                        "(${readabilityBand(analysis.readability)}); " +
                        "shorter sentences will land better spoken",
                    0,
                ),
            )
        }
        if (script.characters.size > 4 && timing.totalSeconds <= 90.0) {
            findings.add(
                Finding(
                    "many-voices-short-piece",
                    Severity.INFO,
                    "${script.characters.size} speaking characters in a " +
                        "${StoryboardMath.formatTimecode(timing.totalSeconds)} piece",
                    0,
                ),
            )
        }
        return findings
    }

    /** Word-frequency table of spoken text (stopwords removed). */
    fun spokenWordFrequency(
        script: Script,
        language: NarrationLanguage = NarrationLanguage.SPANISH,
        limit: Int = 20,
    ): List<Pair<String, Int>> {
        val stopwords =
            when (language) {
                NarrationLanguage.SPANISH -> spanishStopwords
                NarrationLanguage.ENGLISH -> englishStopwords
            }
        val counts = mutableMapOf<String, Int>()
        for (scene in script.scenes) {
            for (word in TextMetrics.words(scene.spokenText())) {
                val key = word.lowercase()
                if (key.length < 3 || key in stopwords) continue
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        return counts.entries
            .map { it.key to it.value }
            .sortedWith(
                compareByDescending<Pair<String, Int>> { it.second }
                    .thenBy { it.first },
            ).take(limit)
    }

    private val spanishStopwords =
        setOf(
            "que",
            "los",
            "las",
            "una",
            "uno",
            "por",
            "con",
            "del",
            "para",
            "como",
            "pero",
            "más",
            "mas",
            "muy",
            "sin",
            "sobre",
            "también",
            "tambien",
            "esto",
            "esta",
            "este",
            "eso",
            "esa",
            "ese",
            "hay",
            "son",
            "era",
            "fue",
            "han",
            "sus",
            "nos",
            "les",
            "cuando",
            "donde",
            "porque",
            "entre",
            "hasta",
            "desde",
            "todo",
            "toda",
            "todos",
            "todas",
            "otro",
            "otra",
            "mismo",
            "misma",
            "cada",
            "solo",
            "sólo",
            "bien",
            "puede",
            "hace",
            "hacer",
            "tiene",
            "tienen",
            "está",
            "estan",
            "están",
        )

    private val englishStopwords =
        setOf(
            "the",
            "and",
            "but",
            "not",
            "you",
            "all",
            "can",
            "her",
            "was",
            "one",
            "our",
            "out",
            "day",
            "get",
            "has",
            "him",
            "his",
            "how",
            "man",
            "new",
            "now",
            "old",
            "see",
            "two",
            "way",
            "who",
            "did",
            "its",
            "let",
            "put",
            "say",
            "she",
            "too",
            "use",
            "that",
            "with",
            "have",
            "this",
            "will",
            "your",
            "from",
            "they",
            "know",
            "want",
            "been",
            "good",
            "much",
            "some",
            "time",
            "very",
            "when",
            "come",
            "here",
            "just",
            "like",
            "long",
            "make",
            "many",
            "more",
            "only",
            "over",
            "such",
            "take",
            "than",
            "them",
            "well",
            "were",
        )

    /** Scene-length distribution summary for pacing decisions. */
    fun sceneLengthStats(timing: ScriptTiming): SceneLengthStats {
        val lengths = timing.scenes.map { it.totalSeconds }
        if (lengths.isEmpty()) {
            return SceneLengthStats(0.0, 0.0, 0.0, 0.0, 0.0)
        }
        return SceneLengthStats(
            meanSeconds = StoryboardMath.seconds3(StoryboardMath.mean(lengths)),
            medianSeconds =
                StoryboardMath.seconds3(
                    StoryboardMath.median(lengths),
                ),
            minSeconds = StoryboardMath.seconds3(lengths.min()),
            maxSeconds = StoryboardMath.seconds3(lengths.max()),
            p90Seconds =
                StoryboardMath.seconds3(
                    StoryboardMath.percentile(lengths, 90.0),
                ),
        )
    }

    /** Ratio of night scenes; flags all-night or all-day pieces. */
    fun nightRatio(script: Script): Double {
        if (script.sceneCount == 0) return 0.0
        val night = script.scenes.count { it.heading.timeOfDay.isNightLike }
        return StoryboardMath.roundTo(
            night.toDouble() / script.sceneCount,
            4,
        )
    }

    internal fun clampShare(v: Double): Double = min(1.0, max(0.0, v))
}

/** One long spoken line. */
data class LongLine(
    val character: String,
    val sceneNumber: Int,
    val words: Int,
    val text: String,
)

/** Scene duration distribution. */
data class SceneLengthStats(
    val meanSeconds: Double,
    val medianSeconds: Double,
    val minSeconds: Double,
    val maxSeconds: Double,
    val p90Seconds: Double,
)
