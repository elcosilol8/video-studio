package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Narration / dialogue timing estimation.
 *
 * Model: spoken seconds = syllables / syllablesPerSecond, where the rate is
 * derived from a words-per-minute profile and the average syllables per word
 * of the language, plus deterministic pauses for punctuation. Numbers are
 * expanded to their spoken form (Spanish and English, 0..999,999) before
 * counting, because "2026" is not one syllable. Abbreviations that are read
 * letter by letter (e.g. `KMP`, `API`) count one syllable per letter.
 *
 * All functions are pure; a [VoiceProfile] fully determines the estimate.
 */

/** Language for syllable counting and number expansion. */
enum class NarrationLanguage {
    SPANISH,
    ENGLISH,
}

/**
 * Voice timing profile. [wordsPerMinute] is the conversational rate;
 * pauses are added on top of articulation time.
 */
data class VoiceProfile(
    val language: NarrationLanguage = NarrationLanguage.SPANISH,
    val wordsPerMinute: Double = 150.0,
    val sentencePauseSeconds: Double = 0.35,
    val clausePauseSeconds: Double = 0.16,
    val ellipsisPauseSeconds: Double = 0.6,
    val paragraphPauseSeconds: Double = 0.5,
    val minUtteranceSeconds: Double = 0.4,
) {
    init {
        require(wordsPerMinute in 60.0..320.0) { "wordsPerMinute out of range" }
        require(sentencePauseSeconds >= 0) { "sentencePauseSeconds < 0" }
        require(clausePauseSeconds >= 0) { "clausePauseSeconds < 0" }
        require(ellipsisPauseSeconds >= 0) { "ellipsisPauseSeconds < 0" }
        require(paragraphPauseSeconds >= 0) { "paragraphPauseSeconds < 0" }
        require(minUtteranceSeconds >= 0) { "minUtteranceSeconds < 0" }
    }

    /** Average syllables per word used to convert WPM to syllable rate. */
    val avgSyllablesPerWord: Double
        get() =
            when (language) {
                NarrationLanguage.SPANISH -> 2.1
                NarrationLanguage.ENGLISH -> 1.45
            }

    val syllablesPerSecond: Double
        get() = wordsPerMinute * avgSyllablesPerWord / 60.0

    /** Same profile at a different rate (clamped to the valid range). */
    fun withWpm(wpm: Double): VoiceProfile = copy(wordsPerMinute = StoryboardMath.clamp(wpm, 60.0, 320.0))

    companion object {
        /** Calm Spanish narration (documentary pace). */
        val ES_CALM = VoiceProfile(NarrationLanguage.SPANISH, 132.0)

        /** Default Spanish short-form narration. */
        val ES_DEFAULT = VoiceProfile(NarrationLanguage.SPANISH, 150.0)

        /** Fast Spanish short-form narration. */
        val ES_FAST = VoiceProfile(NarrationLanguage.SPANISH, 172.0)

        /** Default English narration. */
        val EN_DEFAULT = VoiceProfile(NarrationLanguage.ENGLISH, 155.0)

        /** Fast English short-form narration. */
        val EN_FAST = VoiceProfile(NarrationLanguage.ENGLISH, 178.0)
    }
}

/** Breakdown of one timing estimate; components sum to [totalSeconds]. */
data class TimingEstimate(
    val wordCount: Int,
    val syllableCount: Int,
    val articulationSeconds: Double,
    val pauseSeconds: Double,
    val totalSeconds: Double,
    val effectiveWpm: Double,
) {
    fun rounded(): TimingEstimate =
        copy(
            articulationSeconds = StoryboardMath.seconds3(articulationSeconds),
            pauseSeconds = StoryboardMath.seconds3(pauseSeconds),
            totalSeconds = StoryboardMath.seconds3(totalSeconds),
            effectiveWpm = StoryboardMath.roundTo(effectiveWpm, 1),
        )
}

/** Timing of one scene: dialogue, action allowance and total. */
data class SceneTiming(
    val sceneNumber: Int,
    val dialogueSeconds: Double,
    val actionSeconds: Double,
    val transitionSeconds: Double,
    val totalSeconds: Double,
    val dialogueWords: Int,
)

/** Timing of a whole script with per-scene detail. */
data class ScriptTiming(
    val scenes: List<SceneTiming>,
    val totalSeconds: Double,
    val dialogueSeconds: Double,
    val actionSeconds: Double,
) {
    val totalMinutes: Double get() = totalSeconds / 60.0

    /** Classic screenplay rule of thumb comparison (1 page ~ 1 minute). */
    fun pageRuleMinutes(pages: Double): Double = pages
}

object NarrationTiming {
    /**
     * Estimates spoken duration of [text] under [profile].
     * Blank text estimates to zero (not the minimum utterance).
     */
    fun estimate(
        text: String,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): TimingEstimate {
        val expanded = expandNumbers(text, profile.language)
        val words = TextMetrics.words(expanded)
        if (words.isEmpty()) {
            return TimingEstimate(0, 0, 0.0, 0.0, 0.0, 0.0)
        }
        var syllables = 0
        for (word in words) syllables += countSyllables(word, profile.language)
        val articulation = syllables / profile.syllablesPerSecond
        val pauses = pauseSeconds(text, profile)
        var total = articulation + pauses
        if (total < profile.minUtteranceSeconds) {
            total = profile.minUtteranceSeconds
        }
        val effectiveWpm = if (total > 0) words.size / (total / 60.0) else 0.0
        return TimingEstimate(
            wordCount = words.size,
            syllableCount = syllables,
            articulationSeconds = articulation,
            pauseSeconds = pauses,
            totalSeconds = total,
            effectiveWpm = effectiveWpm,
        )
    }

    /** Pause time contributed by punctuation in [text]. */
    fun pauseSeconds(
        text: String,
        profile: VoiceProfile,
    ): Double {
        var pauses = 0.0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '…' -> pauses += profile.ellipsisPauseSeconds
                ch == '.' &&
                    i + 2 < text.length &&
                    text[i + 1] == '.' &&
                    text[i + 2] == '.' -> {
                    pauses += profile.ellipsisPauseSeconds
                    i += 2
                }
                ch == '.' ||
                    ch == '!' ||
                    ch == '?' ||
                    ch == '¡' ||
                    ch == '¿' -> {
                    // Decimal points and abbreviations do not pause.
                    val prev = if (i > 0) text[i - 1] else ' '
                    val next = if (i + 1 < text.length) text[i + 1] else ' '
                    val decimal = prev.isDigit() && next.isDigit()
                    if (!decimal && ch != '¡' && ch != '¿') {
                        pauses += profile.sentencePauseSeconds
                    }
                }
                ch == ',' ||
                    ch == ';' ||
                    ch == ':' ||
                    ch == '—' ||
                    ch == '–' -> pauses += profile.clausePauseSeconds
                ch == '\n' -> pauses += profile.paragraphPauseSeconds
            }
            i++
        }
        // The final sentence pause is not heard; remove one if present.
        val trimmed = text.trimEnd()
        if (trimmed.endsWith(".") ||
            trimmed.endsWith("!") ||
            trimmed.endsWith("?")
        ) {
            pauses = max(0.0, pauses - profile.sentencePauseSeconds)
        }
        return pauses
    }

    /**
     * Syllable estimate for one word.
     *
     * Spanish: vowel groups with diphthong rules (strong+weak, weak+weak
     * merge; strong+strong and accented weak split), silent `u` in
     * que/qui/gue/gui, final `y` as vowel.
     * English: vowel groups, silent final `e`, `-le` ending, `y` as vowel
     * when not initial.
     * All-caps tokens of 2+ letters count one syllable per letter
     * (acronyms are spelled out), except a small pronounceable set.
     */
    fun countSyllables(
        word: String,
        language: NarrationLanguage,
    ): Int {
        val clean = word.trim().trim('\'', '’', '-', '"', '«', '»')
        if (clean.isEmpty()) return 0
        if (clean.length >= 2 &&
            TextMetrics.isAllCaps(clean) &&
            clean.all { it.isLetter() }
        ) {
            val pronounceable =
                setOf(
                    "NASA",
                    "FIFA",
                    "OTAN",
                    "ONU",
                    "IVA",
                    "LASER",
                    "RADAR",
                )
            if (clean.uppercase() !in pronounceable) return clean.length
        }
        val lower = clean.lowercase()
        return when (language) {
            NarrationLanguage.SPANISH -> spanishSyllables(lower)
            NarrationLanguage.ENGLISH -> englishSyllables(lower)
        }.coerceAtLeast(1)
    }

    private fun isSpanishStrong(ch: Char): Boolean = ch in "aeoáéó"

    private fun isSpanishWeak(ch: Char): Boolean = ch in "iuü"

    private fun isSpanishAccentedWeak(ch: Char): Boolean = ch == 'í' || ch == 'ú'

    private fun spanishSyllables(word: String): Int {
        // Normalize silent u: que/qui/gue/gui -> qe/qi/ge/gi for counting.
        val w =
            word
                .replace("que", "qe")
                .replace("qui", "qi")
                .replace("gue", "ge")
                .replace("gui", "gi")
        var count = 0
        var i = 0

        fun vowelAt(idx: Int): Char? {
            if (idx >= w.length) return null
            val ch = w[idx]
            if (isSpanishStrong(ch) ||
                isSpanishWeak(ch) ||
                isSpanishAccentedWeak(ch)
            ) {
                return ch
            }
            // Final y after a vowel behaves as weak vowel; standalone y too.
            if (ch == 'y' && (idx == w.length - 1 || w.length == 1)) return 'i'
            return null
        }
        while (i < w.length) {
            val v = vowelAt(i)
            if (v == null) {
                i++
                continue
            }
            count++
            // Consume a diphthong/triphthong when the next vowel merges.
            var j = i + 1
            var prev: Char = v
            while (true) {
                val next = vowelAt(j) ?: break
                val merges =
                    when {
                        isSpanishAccentedWeak(prev) || isSpanishAccentedWeak(next) ->
                            false
                        isSpanishStrong(prev) && isSpanishStrong(next) -> false
                        else -> true
                    }
                if (!merges) break
                prev = next
                j++
                // Triphthong max: weak+strong+weak; stop after 3 vowels.
                if (j - i >= 3) break
            }
            i = j
        }
        return count
    }

    private fun englishSyllables(word: String): Int {
        val w =
            word
                .filter { it.isLetter() || it == '\'' }
                .replace("'", "")
        if (w.isEmpty()) return 0
        if (w.length <= 3) return 1
        var count = 0
        var prevVowel = false
        for ((idx, ch) in w.withIndex()) {
            val vowel = ch in "aeiou" || (ch == 'y' && idx > 0)
            if (vowel && !prevVowel) count++
            prevVowel = vowel
        }
        // Silent final e, except consonant+le ("table", "little").
        if (w.endsWith("e") && count > 1) {
            val leEnding =
                w.endsWith("le") &&
                    w.length > 2 &&
                    w[w.length - 3] !in "aeiouy"
            if (!leEnding) count--
        }
        // -ed / -es endings that add no syllable.
        if ((w.endsWith("ed") || w.endsWith("es")) && count > 1) {
            val before = w[w.length - 3]
            if (before !in "aeiou" &&
                before != 't' &&
                before != 'd' &&
                before != 's' &&
                before != 'x' &&
                before != 'z'
            ) {
                // already counted via vowel group; no adjustment needed
            }
        }
        return max(1, count)
    }

    /**
     * Expands digit runs to spoken words so syllable counting is honest.
     * Handles integers up to 999,999, decimals with `.`/`,` and percents.
     * Years (1000..2999) read as full numbers, matching narration style.
     */
    fun expandNumbers(
        text: String,
        language: NarrationLanguage,
    ): String {
        val regex = Regex("""\d{1,3}(?:[.,]\d{3})+(?:[.,]\d+)?|\d+(?:[.,]\d+)?%?""")
        return regex.replace(text) { match ->
            val token = match.value
            val percent = token.endsWith("%")
            val body = token.removeSuffix("%")
            val spoken = speakNumberToken(body, language)
            if (percent) {
                spoken +
                    if (language == NarrationLanguage.SPANISH) {
                        " por ciento"
                    } else {
                        " percent"
                    }
            } else {
                spoken
            }
        }
    }

    private fun speakNumberToken(
        token: String,
        language: NarrationLanguage,
    ): String {
        // Thousands separators: 1.234.567 or 1,234,567 (groups of three).
        val thousands = Regex("""\d{1,3}([.,]\d{3})+""")
        if (thousands.matches(token)) {
            val digits = token.filter { it.isDigit() }
            val value = digits.toLongOrNull() ?: return token
            return speakInteger(value, language)
        }
        val decimalSep =
            when {
                token.contains('.') && token.contains(',') ->
                    if (token.lastIndexOf(',') > token.lastIndexOf('.')) ',' else '.'
                token.contains(',') -> ','
                token.contains('.') -> '.'
                else -> null
            }
        if (decimalSep == null) {
            val value = token.toLongOrNull() ?: return token
            return speakInteger(value, language)
        }
        val parts = token.split(decimalSep)
        if (parts.size != 2) return token
        val intPart = parts[0].filter { it.isDigit() }.toLongOrNull() ?: 0L
        val fracDigits = parts[1].filter { it.isDigit() }
        val joiner = if (language == NarrationLanguage.SPANISH) "coma" else "point"
        val fracSpoken =
            fracDigits
                .map { d ->
                    speakInteger((d - '0').toLong(), language)
                }.joinToString(" ")
        return speakInteger(intPart, language) + " " + joiner + " " + fracSpoken
    }

    /** Spoken form of an integer 0..999,999 (larger: digit by digit). */
    fun speakInteger(
        value: Long,
        language: NarrationLanguage,
    ): String {
        if (value < 0) {
            val minus = if (language == NarrationLanguage.SPANISH) "menos" else "minus"
            return minus + " " + speakInteger(-value, language)
        }
        if (value > 999_999) {
            return value
                .toString()
                .map { d ->
                    speakInteger((d - '0').toLong(), language)
                }.joinToString(" ")
        }
        return when (language) {
            NarrationLanguage.SPANISH -> spanishInteger(value.toInt())
            NarrationLanguage.ENGLISH -> englishInteger(value.toInt())
        }
    }

    private fun spanishInteger(n: Int): String {
        val units =
            listOf(
                "cero",
                "uno",
                "dos",
                "tres",
                "cuatro",
                "cinco",
                "seis",
                "siete",
                "ocho",
                "nueve",
                "diez",
                "once",
                "doce",
                "trece",
                "catorce",
                "quince",
                "dieciséis",
                "diecisiete",
                "dieciocho",
                "diecinueve",
                "veinte",
                "veintiuno",
                "veintidós",
                "veintitrés",
                "veinticuatro",
                "veinticinco",
                "veintiséis",
                "veintisiete",
                "veintiocho",
                "veintinueve",
            )
        val tens =
            listOf(
                "",
                "",
                "",
                "treinta",
                "cuarenta",
                "cincuenta",
                "sesenta",
                "setenta",
                "ochenta",
                "noventa",
            )
        val hundreds =
            listOf(
                "",
                "ciento",
                "doscientos",
                "trescientos",
                "cuatrocientos",
                "quinientos",
                "seiscientos",
                "setecientos",
                "ochocientos",
                "novecientos",
            )

        fun under1000(x: Int): String {
            if (x == 100) return "cien"
            val parts = mutableListOf<String>()
            val h = x / 100
            val rest = x % 100
            if (h > 0) parts.add(hundreds[h])
            if (rest > 0) {
                if (rest < 30) {
                    parts.add(units[rest])
                } else {
                    val t = rest / 10
                    val u = rest % 10
                    parts.add(
                        if (u == 0) tens[t] else tens[t] + " y " + units[u],
                    )
                }
            }
            return parts.joinToString(" ")
        }
        if (n < 1000) return if (n == 0) units[0] else under1000(n)
        val thousands = n / 1000
        val rest = n % 1000
        val head = if (thousands == 1) "mil" else under1000(thousands) + " mil"
        return if (rest == 0) head else head + " " + under1000(rest)
    }

    private fun englishInteger(n: Int): String {
        val units =
            listOf(
                "zero",
                "one",
                "two",
                "three",
                "four",
                "five",
                "six",
                "seven",
                "eight",
                "nine",
                "ten",
                "eleven",
                "twelve",
                "thirteen",
                "fourteen",
                "fifteen",
                "sixteen",
                "seventeen",
                "eighteen",
                "nineteen",
            )
        val tens =
            listOf(
                "",
                "",
                "twenty",
                "thirty",
                "forty",
                "fifty",
                "sixty",
                "seventy",
                "eighty",
                "ninety",
            )

        fun under100(x: Int): String =
            when {
                x < 20 -> units[x]
                x % 10 == 0 -> tens[x / 10]
                else -> tens[x / 10] + "-" + units[x % 10]
            }

        fun under1000(x: Int): String {
            val h = x / 100
            val rest = x % 100
            return when {
                h == 0 -> under100(rest)
                rest == 0 -> units[h] + " hundred"
                else -> units[h] + " hundred " + under100(rest)
            }
        }
        if (n < 1000) return under1000(n)
        val thousands = n / 1000
        val rest = n % 1000
        val head = under1000(thousands) + " thousand"
        return if (rest == 0) head else head + " " + under1000(rest)
    }

    /**
     * Times one scene: dialogue from narration estimate, action as a
     * visual allowance ([actionSecondsPerWord] per action word, clamped),
     * plus a fixed transition allowance when the scene closes with one.
     */
    fun timeScene(
        scene: Scene,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
        actionSecondsPerWord: Double = 0.12,
        minActionSeconds: Double = 0.8,
        maxActionSeconds: Double = 12.0,
        transitionSeconds: Double = 0.4,
    ): SceneTiming {
        var dialogue = 0.0
        for (element in scene.elements) {
            if (element.isSpoken) {
                dialogue += estimate(element.text, profile).totalSeconds
            }
        }
        val actionWords = scene.actionWordCount
        val action =
            if (actionWords == 0) {
                0.0
            } else {
                StoryboardMath.clamp(
                    actionWords * actionSecondsPerWord,
                    minActionSeconds,
                    maxActionSeconds,
                )
            }
        val transition =
            if (scene.closingTransition != null) {
                transitionSeconds
            } else {
                0.0
            }
        return SceneTiming(
            sceneNumber = scene.number,
            dialogueSeconds = StoryboardMath.seconds3(dialogue),
            actionSeconds = StoryboardMath.seconds3(action),
            transitionSeconds = StoryboardMath.seconds3(transition),
            totalSeconds = StoryboardMath.seconds3(dialogue + action + transition),
            dialogueWords = scene.dialogueWordCount,
        )
    }

    /** Times every scene of [script] and aggregates. */
    fun timeScript(
        script: Script,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): ScriptTiming {
        val scenes = script.scenes.map { timeScene(it, profile) }
        return ScriptTiming(
            scenes = scenes,
            totalSeconds = StoryboardMath.seconds3(scenes.sumOf { it.totalSeconds }),
            dialogueSeconds =
                StoryboardMath.seconds3(
                    scenes.sumOf { it.dialogueSeconds },
                ),
            actionSeconds =
                StoryboardMath.seconds3(
                    scenes.sumOf { it.actionSeconds },
                ),
        )
    }

    /**
     * Solves the WPM needed for [text] to fit [targetSeconds].
     * Returns null when even the fastest/slowest profile cannot fit
     * (pauses alone exceed the target, or text is empty).
     */
    fun requiredWpm(
        text: String,
        targetSeconds: Double,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
        minWpm: Double = 80.0,
        maxWpm: Double = 260.0,
    ): Double? {
        if (targetSeconds <= 0) return null
        val base = estimate(text, profile)
        if (base.wordCount == 0) return null
        val articulationBudget = targetSeconds - base.pauseSeconds
        if (articulationBudget <= 0.05) return null
        // syllables / (wpm * avgSyl / 60) = budget  =>  solve for wpm.
        val wpm =
            base.syllableCount * 60.0 /
                (articulationBudget * profile.avgSyllablesPerWord)
        if (wpm < minWpm || wpm > maxWpm) return null
        return StoryboardMath.roundTo(wpm, 1)
    }

    /**
     * Words that must be cut (or may be added, when negative) for [text]
     * to fit [targetSeconds] at [profile] rate.
     */
    fun wordDeltaForTarget(
        text: String,
        targetSeconds: Double,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): Int {
        val est = estimate(text, profile)
        if (est.wordCount == 0) return 0
        val secondsPerWord = est.totalSeconds / est.wordCount
        if (secondsPerWord <= 0) return 0
        val fittingWords = (targetSeconds / secondsPerWord).toInt()
        return est.wordCount - fittingWords
    }

    /**
     * Splits [text] into caption-sized chunks: at most [maxWords] words and
     * [maxChars] characters, breaking on clause punctuation first.
     * Deterministic greedy packing; chunks keep original punctuation.
     */
    fun captionChunks(
        text: String,
        maxWords: Int = 7,
        maxChars: Int = 42,
    ): List<String> {
        require(maxWords >= 1) { "maxWords must be >= 1" }
        require(maxChars >= 8) { "maxChars must be >= 8" }
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val chunks = mutableListOf<String>()
        var current = mutableListOf<String>()

        fun flush() {
            if (current.isNotEmpty()) {
                chunks.add(current.joinToString(" "))
                current = mutableListOf()
            }
        }
        for (token in tokens) {
            val candidate = (current + token).joinToString(" ")
            val wouldOverflow =
                current.isNotEmpty() &&
                    (current.size >= maxWords || candidate.length > maxChars)
            if (wouldOverflow) flush()
            current.add(token)
            // Prefer breaking right after clause/sentence punctuation.
            if (token.endsWith(",") ||
                token.endsWith(";") ||
                token.endsWith(":") ||
                token.endsWith(".") ||
                token.endsWith("!") ||
                token.endsWith("?")
            ) {
                if (current.size >= 3) flush()
            }
        }
        flush()
        return chunks
    }

    /**
     * Karaoke word timings for [text]: each word gets a start/end inside
     * [0, totalSeconds], proportional to its syllable count, pauses folded
     * into the preceding word's tail. Deterministic.
     */
    fun wordTimings(
        text: String,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): List<WordTiming> {
        val expanded = expandNumbers(text, profile.language)
        val rawWords =
            expanded
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
        if (rawWords.isEmpty()) return emptyList()
        val weights =
            rawWords.map { token ->
                val clean = token.trim(',', '.', ';', ':', '!', '?', '¡', '¿')
                val syllables = max(1, countSyllables(clean, profile.language))
                var weight = syllables.toDouble()
                if (token.endsWith(",") ||
                    token.endsWith(";") ||
                    token.endsWith(":")
                ) {
                    weight += profile.clausePauseSeconds *
                        profile.syllablesPerSecond
                }
                if (token.endsWith(".") ||
                    token.endsWith("!") ||
                    token.endsWith("?")
                ) {
                    weight += profile.sentencePauseSeconds *
                        profile.syllablesPerSecond
                }
                weight
            }
        val totalWeight = weights.sum()
        val totalSeconds = estimate(text, profile).totalSeconds
        val result = mutableListOf<WordTiming>()
        var cursor = 0.0
        for ((i, token) in rawWords.withIndex()) {
            val span =
                if (totalWeight > 0) {
                    totalSeconds * weights[i] / totalWeight
                } else {
                    0.0
                }
            result.add(
                WordTiming(
                    word = token,
                    startSeconds = StoryboardMath.seconds3(cursor),
                    endSeconds = StoryboardMath.seconds3(cursor + span),
                ),
            )
            cursor += span
        }
        return result
    }

    /** Checks whether [actual] is within [toleranceRatio] of [target]. */
    fun fitsTarget(
        actualSeconds: Double,
        targetSeconds: Double,
        toleranceRatio: Double = 0.05,
    ): Boolean {
        if (targetSeconds <= 0) return false
        return abs(actualSeconds - targetSeconds) <=
            targetSeconds * toleranceRatio
    }

    /** Signed drift of [actual] vs [target] as a ratio (0.1 = 10% over). */
    fun driftRatio(
        actualSeconds: Double,
        targetSeconds: Double,
    ): Double {
        if (targetSeconds <= 0) return 0.0
        return StoryboardMath.roundTo(
            (actualSeconds - targetSeconds) / targetSeconds,
            4,
        )
    }

    /** Longest / shortest scene timings, for pacing reports. */
    fun extremes(timing: ScriptTiming): Pair<SceneTiming?, SceneTiming?> {
        if (timing.scenes.isEmpty()) return null to null
        val longest = timing.scenes.maxByOrNull { it.totalSeconds }
        val shortest = timing.scenes.minByOrNull { it.totalSeconds }
        return longest to shortest
    }

    /** Cumulative start time of each scene (scene number -> start). */
    fun sceneStartTimes(timing: ScriptTiming): Map<Int, Double> {
        val result = LinkedHashMap<Int, Double>()
        var cursor = 0.0
        for (scene in timing.scenes) {
            result[scene.sceneNumber] = StoryboardMath.seconds3(cursor)
            cursor += scene.totalSeconds
        }
        return result
    }

    internal fun clampRate(wpm: Double): Double = min(320.0, max(60.0, wpm))
}

/** One word with its karaoke window. */
data class WordTiming(
    val word: String,
    val startSeconds: Double,
    val endSeconds: Double,
) {
    val durationSeconds: Double get() = endSeconds - startSeconds
}
