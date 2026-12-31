package com.rotalex.videostudio.core.engine.i18n

import kotlin.math.roundToLong

/**
 * Voice script preparation for text-to-speech: sentence segmentation that
 * respects abbreviations, TTS-sized chunking, number/symbol expansion,
 * SSML generation, duration estimation and a pronunciation lexicon.
 *
 * The engine never calls a TTS service itself; [TtsEngine] adapters live
 * in Adapters.kt. Everything here is deterministic text preparation.
 */

/** Prosody controls for one voice segment. */
data class Prosody(
    /** Speaking rate multiplier, 1.0 = profile pace. */
    val rate: Double = 1.0,
    /** Pitch shift in semitones, -12..12. */
    val pitchSemitones: Double = 0.0,
    /** Volume 0.0..1.0. */
    val volume: Double = 1.0,
) {
    init {
        require(rate in 0.25..4.0) { "rate out of range: $rate" }
        require(pitchSemitones in -12.0..12.0) { "pitch out of range: $pitchSemitones" }
        require(volume in 0.0..1.0) { "volume out of range: $volume" }
    }

    companion object {
        val NORMAL = Prosody()
        val SLOW = Prosody(rate = 0.85)
        val FAST = Prosody(rate = 1.15)
        val EMPHATIC = Prosody(rate = 0.95, pitchSemitones = 1.0)
    }
}

/** An emphasis span inside a segment, by character offsets. */
data class EmphasisSpan(
    val start: Int,
    val end: Int,
    val level: Level = Level.MODERATE,
) {
    enum class Level { REDUCED, MODERATE, STRONG }

    init {
        require(start >= 0 && end > start) { "invalid emphasis span $start..$end" }
    }
}

/** One TTS-ready chunk of a voice script. */
data class VoiceSegment(
    val text: String,
    val locale: LanguageTag,
    val speaker: String? = null,
    val prosody: Prosody = Prosody.NORMAL,
    val pauseAfterMs: Long = 300,
    val emphasis: List<EmphasisSpan> = emptyList(),
) {
    init {
        require(text.isNotBlank()) { "voice segment text must not be blank" }
        require(pauseAfterMs >= 0) { "pauseAfterMs must be >= 0" }
    }

    /** Estimated spoken duration at the locale pace, excluding pause. */
    fun estimatedMs(): Long = VoiceScript.estimateMs(text, LocaleProfiles.resolve(locale), prosody.rate)

    /** Estimated duration including the trailing pause. */
    fun estimatedTotalMs(): Long = estimatedMs() + pauseAfterMs
}

/** A whole voice script: ordered segments for one locale. */
data class VoiceScriptDocument(
    val locale: LanguageTag,
    val segments: List<VoiceSegment>,
    val title: String? = null,
) {
    /** Total estimated duration including pauses. */
    fun estimatedTotalMs(): Long = segments.sumOf { it.estimatedTotalMs() }

    /** Plain text of the whole script, segments space-joined. */
    fun plainText(): String = segments.joinToString(" ") { it.text }

    /** Speakers in first-appearance order. */
    fun speakers(): List<String> = segments.mapNotNull { it.speaker }.distinct()

    /** Segments for one speaker. */
    fun forSpeaker(speaker: String): List<VoiceSegment> = segments.filter { it.speaker == speaker }
}

/** Sentence segmentation, chunking, expansion and SSML. */
object VoiceScript {
    private val ABBREVIATIONS: Map<String, Set<String>> =
        mapOf(
            "en" to
                setOf(
                    "mr",
                    "mrs",
                    "ms",
                    "dr",
                    "prof",
                    "sr",
                    "jr",
                    "st",
                    "vs",
                    "etc",
                    "e.g",
                    "i.e",
                    "fig",
                    "figs",
                    "no",
                    "vol",
                    "pp",
                    "ed",
                    "eds",
                    "al",
                    "approx",
                    "dept",
                    "est",
                    "inc",
                    "ltd",
                    "corp",
                    "jan",
                    "feb",
                    "mar",
                    "apr",
                    "jun",
                    "jul",
                    "aug",
                    "sep",
                    "sept",
                    "oct",
                    "nov",
                    "dec",
                    "mon",
                    "tue",
                    "tues",
                    "wed",
                    "thu",
                    "thur",
                    "thurs",
                    "fri",
                    "sat",
                    "sun",
                    "a.m",
                    "p.m",
                    "u.s",
                    "u.k",
                    "ph.d",
                    "m.d",
                    "b.a",
                    "m.a",
                ),
            "es" to
                setOf(
                    "sr",
                    "sra",
                    "srta",
                    "dr",
                    "dra",
                    "prof",
                    "lic",
                    "ing",
                    "arq",
                    "gral",
                    "cnel",
                    "cap",
                    "ten",
                    "sarg",
                    "pág",
                    "págs",
                    "núm",
                    "nro",
                    "vol",
                    "ed",
                    "eds",
                    "etc",
                    "ej",
                    "p.ej",
                    "aprox",
                    "depto",
                    "av",
                    "blvd",
                    "col",
                    "c.p",
                    "tel",
                    "ext",
                    "ud",
                    "uds",
                    "vs",
                    "a.c",
                    "d.c",
                    "ee.uu",
                ),
            "pt" to
                setOf(
                    "sr",
                    "sra",
                    "srta",
                    "dr",
                    "dra",
                    "prof",
                    "eng",
                    "arq",
                    "pág",
                    "págs",
                    "núm",
                    "vol",
                    "ed",
                    "etc",
                    "ex",
                    "p.ex",
                    "aprox",
                    "av",
                    "tel",
                    "vs",
                    "a.c",
                    "d.c",
                ),
            "fr" to
                setOf(
                    "m",
                    "mme",
                    "mlle",
                    "dr",
                    "pr",
                    "prof",
                    "p",
                    "pp",
                    "vol",
                    "éd",
                    "etc",
                    "ex",
                    "p.ex",
                    "env",
                    "av",
                    "bd",
                    "tél",
                    "vs",
                    "av.j.-c",
                    "apr.j.-c",
                ),
            "de" to
                setOf(
                    "dr",
                    "prof",
                    "bzw",
                    "z.b",
                    "d.h",
                    "u.a",
                    "usw",
                    "etc",
                    "ca",
                    "nr",
                    "s",
                    "abb",
                    "kap",
                    "abs",
                    "art",
                    "vgl",
                    "geb",
                    "gest",
                    "hrsg",
                    "aufl",
                    "bd",
                ),
            "it" to
                setOf(
                    "sig",
                    "sig.ra",
                    "dott",
                    "prof",
                    "ing",
                    "arch",
                    "pag",
                    "pagg",
                    "n",
                    "vol",
                    "ed",
                    "ecc",
                    "es",
                    "p.es",
                    "circa",
                    "avv",
                    "tel",
                    "vs",
                    "a.c",
                    "d.c",
                ),
            "nl" to setOf("dhr", "mevr", "dr", "prof", "ir", "ing", "blz", "nr", "vol", "red", "enz", "bijv", "ca", "vs", "tel"),
            "ca" to setOf("sr", "sra", "dr", "dra", "prof", "pàg", "núm", "vol", "ed", "etc", "ex", "p.ex", "aprox", "av", "tel", "vs"),
        )

    private val EXPANSIONS: Map<String, Map<String, String>> =
        mapOf(
            "en" to
                mapOf(
                    "Dr." to "Doctor",
                    "Mr." to "Mister",
                    "Mrs." to "Missus",
                    "Ms." to "Miss",
                    "Prof." to "Professor",
                    "Sr." to "Senior",
                    "Jr." to "Junior",
                    "St." to "Saint",
                    "vs." to "versus",
                    "etc." to "et cetera",
                    "e.g." to "for example",
                    "i.e." to "that is",
                    "approx." to "approximately",
                    "dept." to "department",
                    "est." to "established",
                ),
            "es" to
                mapOf(
                    "Dr." to "Doctor",
                    "Dra." to "Doctora",
                    "Sr." to "Señor",
                    "Sra." to "Señora",
                    "Srta." to "Señorita",
                    "Prof." to "Profesor",
                    "Lic." to "Licenciado",
                    "Ing." to "Ingeniero",
                    "Arq." to "Arquitecto",
                    "etc." to "etcétera",
                    "pág." to "página",
                    "núm." to "número",
                    "aprox." to "aproximadamente",
                    "Av." to "Avenida",
                    "Ud." to "Usted",
                    "Uds." to "Ustedes",
                    "vs." to "versus",
                ),
            "pt" to
                mapOf(
                    "Dr." to "Doutor",
                    "Dra." to "Doutora",
                    "Sr." to "Senhor",
                    "Sra." to "Senhora",
                    "Prof." to "Professor",
                    "etc." to "etcétera",
                    "pág." to "página",
                    "aprox." to "aproximadamente",
                    "Av." to "Avenida",
                ),
            "fr" to
                mapOf(
                    "Dr" to "Docteur",
                    "Pr" to "Professeur",
                    "etc." to "et cetera",
                    "p.ex." to "par exemple",
                    "env." to "environ",
                    "av." to "avenue",
                    "bd" to "boulevard",
                ),
            "de" to
                mapOf(
                    "Dr." to "Doktor",
                    "Prof." to "Professor",
                    "bzw." to "beziehungsweise",
                    "z.B." to "zum Beispiel",
                    "d.h." to "das heißt",
                    "u.a." to "unter anderem",
                    "usw." to "und so weiter",
                    "ca." to "circa",
                    "Nr." to "Nummer",
                ),
            "it" to
                mapOf(
                    "Dott." to "Dottore",
                    "Prof." to "Professore",
                    "Ing." to "Ingegnere",
                    "ecc." to "eccetera",
                    "pag." to "pagina",
                    "circa" to "circa",
                    "Avv." to "Avvocato",
                ),
        )

    /** Abbreviations that must not end a sentence in [language]. */
    fun abbreviations(language: String): Set<String> = ABBREVIATIONS[language.lowercase()] ?: ABBREVIATIONS.getValue("en")

    /** Spoken expansions of abbreviations in [language]. */
    fun expansions(language: String): Map<String, String> = EXPANSIONS[language.lowercase()] ?: emptyMap()

    private val SENTENCE_ENDERS: Set<Char> = setOf('.', '!', '?', '…', '。', '！', '？')
    private val CLOSERS: Set<Char> = setOf('"', '”', '»', ')', ']', '’', '\'')

    /**
     * Splits [text] into sentences. Handles abbreviations (`Dr.`,
     * `pág.`), decimals (`3.5`), initials (`J. R. R.`), ellipses and
     * closing quotes. Newlines are paragraph breaks and always split.
     */
    fun splitSentences(
        text: String,
        locale: LanguageTag,
    ): List<String> {
        val abbreviations = abbreviations(locale.language)
        val sentences = mutableListOf<String>()
        for (paragraph in text.split(Regex("\\n\\s*\\n|\\n"))) {
            val trimmed = paragraph.trim()
            if (trimmed.isEmpty()) continue
            sentences += splitParagraph(trimmed, abbreviations)
        }
        return sentences
    }

    private fun splitParagraph(
        text: String,
        abbreviations: Set<String>,
    ): List<String> {
        val sentences = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch in SENTENCE_ENDERS) {
                // Ellipsis "..." counts as one ender.
                var end = i + 1
                if (ch == '.') {
                    while (end < text.length && text[end] == '.') end++
                }
                // Absorb closing quotes/brackets into the sentence.
                var after = end
                while (after < text.length && text[after] in CLOSERS) after++
                val atBoundary = after >= text.length || text[after].isWhitespace()
                if (atBoundary &&
                    !isAbbreviationPeriod(text, i, abbreviations) &&
                    !isDecimalPoint(text, i) &&
                    !isInitial(text, i)
                ) {
                    val sentence = text.substring(start, after).trim()
                    if (sentence.isNotEmpty()) sentences += sentence
                    start = after
                    while (start < text.length && text[start].isWhitespace()) start++
                    i = start
                    continue
                }
                i = end
                continue
            }
            i++
        }
        val tail = text.substring(start).trim()
        if (tail.isNotEmpty()) sentences += tail
        return sentences
    }

    private fun isAbbreviationPeriod(
        text: String,
        periodIndex: Int,
        abbreviations: Set<String>,
    ): Boolean {
        if (text[periodIndex] != '.') return false
        var start = periodIndex - 1
        while (start >= 0 && (text[start].isLetter() || text[start] == '.')) start--
        val token = text.substring(start + 1, periodIndex).lowercase()
        if (token in abbreviations) return true
        // Multi-dot abbreviations: e.g. / i.e. / EE.UU.
        val withDots = text.substring(start + 1, periodIndex + 1).lowercase()
        return abbreviations.any { "$it." == withDots || it == token }
    }

    private fun isDecimalPoint(
        text: String,
        periodIndex: Int,
    ): Boolean {
        if (text[periodIndex] != '.') return false
        val before = text.getOrNull(periodIndex - 1)
        val after = text.getOrNull(periodIndex + 1)
        return before?.isDigit() == true && after?.isDigit() == true
    }

    private fun isInitial(
        text: String,
        periodIndex: Int,
    ): Boolean {
        if (text[periodIndex] != '.') return false
        val before = text.getOrNull(periodIndex - 1) ?: return false
        if (!before.isUpperCase()) return false
        val beforeThat = text.getOrNull(periodIndex - 2)
        return beforeThat == null || beforeThat.isWhitespace() || beforeThat == '.'
    }

    /**
     * Splits a long sentence into breath groups at commas, semicolons,
     * colons and dashes when it exceeds [maxChars]; groups keep their
     * punctuation. Used before hard chunking so TTS pauses land well.
     */
    fun breathGroups(
        sentence: String,
        maxChars: Int,
    ): List<String> {
        if (TextMetrics.graphemeCount(sentence) <= maxChars) return listOf(sentence)
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < sentence.length) {
            val ch = sentence[i]
            current.append(ch)
            val isBreak =
                ch in setOf(',', ';', ':', '—', '–') &&
                    (i + 1 >= sentence.length || sentence[i + 1].isWhitespace())
            if (isBreak && TextMetrics.graphemeCount(current.toString()) >= maxChars / 2) {
                parts += current.toString().trim()
                current.clear()
                while (i + 1 < sentence.length && sentence[i + 1].isWhitespace()) i++
            }
            i++
        }
        if (current.isNotBlank()) parts += current.toString().trim()
        return parts.ifEmpty { listOf(sentence) }
    }

    /**
     * Segments [text] into TTS chunks of at most [maxChars] characters:
     * sentences first, breath groups for long sentences, word-boundary
     * hard splits as a last resort. Adjacent short sentences are packed
     * together up to the limit to reduce synthesis calls.
     */
    fun segment(
        text: String,
        locale: LanguageTag,
        maxChars: Int = 280,
        speaker: String? = null,
        prosody: Prosody = Prosody.NORMAL,
    ): List<VoiceSegment> {
        require(maxChars >= 20) { "maxChars too small for TTS chunking: $maxChars" }
        val sentences = splitSentences(text, locale)
        val pieces = mutableListOf<String>()
        for (sentence in sentences) {
            if (TextMetrics.graphemeCount(sentence) <= maxChars) {
                pieces += sentence
            } else {
                for (group in breathGroups(sentence, maxChars)) {
                    if (TextMetrics.graphemeCount(group) <= maxChars) {
                        pieces += group
                    } else {
                        pieces += hardSplit(group, maxChars)
                    }
                }
            }
        }
        val packed = mutableListOf<String>()
        for (piece in pieces) {
            val last = packed.lastOrNull()
            if (last != null &&
                TextMetrics.graphemeCount(last) + 1 + TextMetrics.graphemeCount(piece) <= maxChars &&
                !endsSentence(last) == false
            ) {
                packed[packed.lastIndex] = "$last $piece"
            } else if (last != null &&
                endsSentence(last) &&
                TextMetrics.graphemeCount(last) + 1 + TextMetrics.graphemeCount(piece) <= maxChars &&
                TextMetrics.graphemeCount(last) < maxChars / 3
            ) {
                packed[packed.lastIndex] = "$last $piece"
            } else {
                packed += piece
            }
        }
        return packed.mapIndexed { index, chunk ->
            VoiceSegment(
                text = chunk,
                locale = locale,
                speaker = speaker,
                prosody = prosody,
                pauseAfterMs = pauseAfter(chunk, index == packed.lastIndex),
            )
        }
    }

    private fun endsSentence(text: String): Boolean = text.trimEnd().lastOrNull() in SENTENCE_ENDERS

    /** Pause after a chunk: longer at paragraph/sentence ends. */
    fun pauseAfter(
        chunk: String,
        isLast: Boolean,
    ): Long =
        when {
            isLast -> 0
            chunk.trimEnd().endsWith("...") || chunk.trimEnd().endsWith("…") -> 600
            endsSentence(chunk) -> 400
            chunk.trimEnd().lastOrNull() in setOf(',', ';', ':') -> 200
            else -> 250
        }

    private fun hardSplit(
        text: String,
        maxChars: Int,
    ): List<String> {
        val words = text.split(' ').filter { it.isNotEmpty() }
        val chunks = mutableListOf<String>()
        var current = StringBuilder()
        for (word in words) {
            if (TextMetrics.graphemeCount(word) > maxChars) {
                if (current.isNotEmpty()) {
                    chunks += current.toString()
                    current = StringBuilder()
                }
                val clusters = TextMetrics.graphemes(word)
                var index = 0
                while (index < clusters.size) {
                    val end = minOf(index + maxChars, clusters.size)
                    chunks += clusters.subList(index, end).joinToString("")
                    index = end
                }
                continue
            }
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (TextMetrics.graphemeCount(candidate) <= maxChars) {
                current = StringBuilder(candidate)
            } else {
                chunks += current.toString()
                current = StringBuilder(word)
            }
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks
    }

    /**
     * Parses a dialogue script: `SPEAKER: line` rows, `#` comments and
     * `[pause 500]` / `[pause:500ms]` directives. Unlabelled lines
     * continue the previous speaker (or [defaultSpeaker]).
     */
    fun parseDialogue(
        script: String,
        locale: LanguageTag,
        defaultSpeaker: String? = null,
        maxChars: Int = 280,
    ): VoiceScriptDocument {
        val segments = mutableListOf<VoiceSegment>()
        var currentSpeaker = defaultSpeaker
        var pendingPauseMs: Long? = null
        for (rawLine in script.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val pauseMatch =
                Regex("""^\[pause[: ]\s*(\d+)\s*(ms|s)?]$""", RegexOption.IGNORE_CASE)
                    .matchEntire(line)
            if (pauseMatch != null) {
                val value = pauseMatch.groupValues[1].toLong()
                val pauseMs = if (pauseMatch.groupValues[2] == "s") value * 1000 else value
                // A pause directive extends the previous segment; at the
                // top of the script it is held for the first segment.
                if (segments.isNotEmpty()) {
                    segments[segments.lastIndex] =
                        segments.last().copy(pauseAfterMs = pauseMs)
                } else {
                    pendingPauseMs = pauseMs
                }
                continue
            }
            val speakerMatch =
                Regex("""^([A-Za-zÁÉÍÓÚÑáéíóúñ][\wÁÉÍÓÚÑáéíóúñ ]{0,40}):\s+(.*)$""")
                    .matchEntire(line)
            val text: String
            if (speakerMatch != null &&
                speakerMatch.groupValues[1].uppercase() == speakerMatch.groupValues[1]
            ) {
                currentSpeaker =
                    speakerMatch.groupValues[1]
                        .trim()
                        .lowercase()
                        .replaceFirstChar { it.uppercase() }
                text = speakerMatch.groupValues[2]
            } else {
                text = line
            }
            val chunks = segment(text, locale, maxChars, currentSpeaker)
            chunks.forEachIndexed { index, chunk ->
                val pause =
                    when {
                        index == chunks.lastIndex && pendingPauseMs != null -> pendingPauseMs!!
                        // segment() zeroes the last chunk pause (end of
                        // script); inside a dialogue each line still pauses.
                        index == chunks.lastIndex && chunk.pauseAfterMs == 0L ->
                            pauseAfter(chunk.text, isLast = false)
                        else -> chunk.pauseAfterMs
                    }
                segments += chunk.copy(pauseAfterMs = pause)
            }
            pendingPauseMs = null
        }
        return VoiceScriptDocument(locale, segments)
    }

    /**
     * Expands symbols and abbreviations for speech: `50%` -> `50 por
     * ciento`, `$5` -> `5 dólares`, `Dr.` -> `Doctor`, `3,5` stays a
     * number the engine reads, URLs become `enlace`. Language tables
     * cover es/en/pt/fr/de/it; others get abbreviation expansion only.
     */
    fun expandForSpeech(
        text: String,
        locale: LanguageTag,
    ): String {
        var result = text
        val language = locale.language
        // URLs and emails first: TTS mangles them character by character.
        result = result.replace(Regex("""https?://\S+|www\.\S+"""), linkWord(language))
        result =
            result.replace(
                Regex("""[\w.+-]+@[\w-]+\.[\w.]+"""),
                emailWord(language),
            )
        // Percent.
        val percentWord =
            when (language) {
                "es" -> "por ciento"
                "pt" -> "por cento"
                "fr" -> "pour cent"
                "de" -> "Prozent"
                "it" -> "per cento"
                else -> "percent"
            }
        result =
            result.replace(Regex("""(\d+(?:[.,]\d+)?)\s*%""")) { match ->
                "${match.groupValues[1]} $percentWord"
            }
        // Currency symbols before/after amounts.
        val currencies =
            listOf(
                "$" to
                    when (language) {
                        "es" -> "dólares"
                        "pt" -> "dólares"
                        "fr" -> "dollars"
                        "de" -> "Dollar"
                        "it" -> "dollari"
                        else -> "dollars"
                    },
                "€" to
                    when (language) {
                        "es" -> "euros"
                        "pt" -> "euros"
                        "fr" -> "euros"
                        "de" -> "Euro"
                        "it" -> "euro"
                        else -> "euros"
                    },
                "£" to
                    when (language) {
                        "es" -> "libras"
                        "pt" -> "libras"
                        "fr" -> "livres"
                        "de" -> "Pfund"
                        "it" -> "sterline"
                        else -> "pounds"
                    },
            )
        for ((symbol, word) in currencies) {
            val escaped = Regex.escape(symbol)
            result =
                result.replace(Regex("""$escaped\s*(\d+(?:[.,]\d+)?)""")) { match ->
                    "${match.groupValues[1]} $word"
                }
            result =
                result.replace(Regex("""(\d+(?:[.,]\d+)?)\s*$escaped""")) { match ->
                    "${match.groupValues[1]} $word"
                }
        }
        // Ordinal markers that engines skip: 1.º / 1.ª
        result =
            result.replace(Regex("""(\d+)\.º""")) { match ->
                when (language) {
                    "es", "pt" -> "${match.groupValues[1]}º"
                    else -> match.value
                }
            }
        // Abbreviations, longest first so EE.UU. wins over shorter keys.
        val table = expansions(language)
        for ((abbreviation, expansion) in table.entries.sortedByDescending { it.key.length }) {
            result =
                result.replace(
                    Regex("""(?<![\w])${Regex.escape(abbreviation)}(?![\w])"""),
                    expansion,
                )
        }
        // Ampersand and plus between words.
        val andWord =
            when (language) {
                "es" -> "y"
                "pt" -> "e"
                "fr" -> "et"
                "de" -> "und"
                "it" -> "e"
                else -> "and"
            }
        result = result.replace(Regex("""\s&\s"""), " $andWord ")
        result = TextMetrics.collapseWhitespace(result)
        return result
    }

    private fun linkWord(language: String): String =
        when (language) {
            "es" -> "enlace"
            "pt" -> "link"
            "fr" -> "lien"
            "de" -> "Link"
            "it" -> "link"
            else -> "link"
        }

    private fun emailWord(language: String): String =
        when (language) {
            "es" -> "correo electrónico"
            "pt" -> "e-mail"
            "fr" -> "e-mail"
            "de" -> "E-Mail"
            "it" -> "e-mail"
            else -> "email"
        }

    /**
     * Spells out integers in [text] for engines that read digits poorly.
     * Only standalone integers up to 999,999 in supported languages.
     */
    fun spellNumbers(
        text: String,
        locale: LanguageTag,
    ): String {
        if (!NumberWords.supports(locale.language)) return text
        return Regex("""(?<![\w.,])\d{1,6}(?![\w.,])""").replace(text) { match ->
            NumberWords.spell(match.value.toLong(), locale.language) ?: match.value
        }
    }

    /**
     * Estimated spoken milliseconds for [text] at the profile pace.
     * Word-based languages use words-per-minute; spaceless scripts use
     * characters-per-minute. Punctuation adds small pauses.
     */
    fun estimateMs(
        text: String,
        profile: LocaleProfile,
        rate: Double = 1.0,
    ): Long {
        require(rate > 0) { "rate must be positive" }
        val plain = SubtitleMarkup.strip(text)
        val baseMs =
            if (profile.estimatesByChars) {
                val chars =
                    TextMetrics.graphemeCount(
                        TextMetrics.collapseWhitespace(plain),
                    )
                chars.toDouble() / profile.charsPerMinute * 60_000
            } else {
                val words = TextMetrics.wordCount(plain)
                words.toDouble() / profile.wordsPerMinute * 60_000
            }
        val punctuationMs =
            plain.count { it in setOf(',', ';', ':') } * 150 +
                plain.count { it in setOf('.', '!', '?', '…') } * 300
        return ((baseMs + punctuationMs) / rate).roundToLong()
    }

    /** Estimated total for a script text, segmented. */
    fun estimateScriptMs(
        text: String,
        locale: LanguageTag,
        maxChars: Int = 280,
    ): Long = segment(text, locale, maxChars).sumOf { it.estimatedTotalMs() }

    /**
     * Words that must be spoken within [availableMs]: the inverse of
     * [estimateMs], for fitting narration into a fixed slot.
     */
    fun maxWordsForSlot(
        availableMs: Long,
        profile: LocaleProfile,
        rate: Double = 1.0,
    ): Int {
        if (profile.estimatesByChars) return 0
        return (availableMs * rate * profile.wordsPerMinute / 60_000).toInt()
    }

    // ---- SSML ---------------------------------------------------------------

    /** Escapes text for XML/SSML content. */
    fun escapeXml(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    /**
     * SSML for one segment: prosody, emphasis spans and trailing break.
     * Emphasis offsets refer to the segment text.
     */
    fun toSsml(segment: VoiceSegment): String {
        val out = StringBuilder()
        out.append("<speak xml:lang=\"").append(segment.locale).append("\">")
        appendSegmentSsml(out, segment)
        out.append("</speak>")
        return out.toString()
    }

    /** SSML for a whole document, one `<p>` per segment. */
    fun toSsml(document: VoiceScriptDocument): String {
        val out = StringBuilder()
        out.append("<speak xml:lang=\"").append(document.locale).append("\">")
        for (segment in document.segments) {
            out.append("<p>")
            appendSegmentSsml(out, segment)
            out.append("</p>")
        }
        out.append("</speak>")
        return out.toString()
    }

    private fun appendSegmentSsml(
        out: StringBuilder,
        segment: VoiceSegment,
    ) {
        val prosody = segment.prosody
        val needsProsody = prosody != Prosody.NORMAL
        if (needsProsody) {
            out.append("<prosody")
            if (prosody.rate != 1.0) {
                out.append(" rate=\"").append("%.0f%%".format(prosody.rate * 100)).append('"')
            }
            if (prosody.pitchSemitones != 0.0) {
                out
                    .append(" pitch=\"")
                    .append(if (prosody.pitchSemitones > 0) "+" else "")
                    .append("%.1fst".format(prosody.pitchSemitones))
                    .append('"')
            }
            if (prosody.volume != 1.0) {
                out.append(" volume=\"").append("%.0f".format(prosody.volume * 100)).append('"')
            }
            out.append('>')
        }
        out.append(emphasizedText(segment))
        if (needsProsody) out.append("</prosody>")
        if (segment.pauseAfterMs > 0) {
            out.append("<break time=\"").append(segment.pauseAfterMs).append("ms\"/>")
        }
    }

    private fun emphasizedText(segment: VoiceSegment): String {
        if (segment.emphasis.isEmpty()) return escapeXml(segment.text)
        val spans = segment.emphasis.sortedBy { it.start }
        val out = StringBuilder()
        var cursor = 0
        for (span in spans) {
            if (span.start < cursor) continue // overlapping span: skip
            out.append(escapeXml(segment.text.substring(cursor, span.start)))
            val level =
                when (span.level) {
                    EmphasisSpan.Level.REDUCED -> "reduced"
                    EmphasisSpan.Level.MODERATE -> "moderate"
                    EmphasisSpan.Level.STRONG -> "strong"
                }
            out
                .append("<emphasis level=\"")
                .append(level)
                .append("\">")
                .append(escapeXml(segment.text.substring(span.start, span.end)))
                .append("</emphasis>")
            cursor = span.end
        }
        out.append(escapeXml(segment.text.substring(cursor)))
        return out.toString()
    }

    /** SSML `say-as` for a value: cardinal, ordinal, date, telephone... */
    fun sayAs(
        value: String,
        interpretAs: String,
        format: String? = null,
    ): String {
        val formatAttr = if (format != null) " format=\"${escapeXml(format)}\"" else ""
        return "<say-as interpret-as=\"${escapeXml(interpretAs)}\"$formatAttr>" +
            escapeXml(value) + "</say-as>"
    }

    /** Strips SSML/XML tags back to plain text, breaks become spaces. */
    fun stripSsml(ssml: String): String =
        ssml
            .replace(Regex("""<break[^>]*/>"""), " ")
            .replace(Regex("""<[^>]+>"""), "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .let { TextMetrics.collapseWhitespace(it) }
}

/**
 * Pronunciation lexicon: grapheme -> phoneme / respelling overrides for
 * names and brand words a TTS engine would otherwise mangle. Applied as
 * SSML `<phoneme>` or as respelled plain text, per engine capability.
 */
class PronunciationLexicon(
    val locale: LanguageTag,
    entries: Map<String, String> = emptyMap(),
) {
    private val entries: MutableMap<String, String> =
        entries.mapKeys { it.key.lowercase() }.toMutableMap()

    /** Adds or replaces an entry; [phoneme] is IPA or a respelling. */
    fun put(
        word: String,
        phoneme: String,
    ) {
        require(word.isNotBlank() && phoneme.isNotBlank()) {
            "lexicon word and phoneme must not be blank"
        }
        entries[word.lowercase()] = phoneme
    }

    /** Phoneme for [word], case-insensitive, null when absent. */
    fun phoneme(word: String): String? = entries[word.lowercase()]

    /** Number of entries. */
    val size: Int get() = entries.size

    /** All words, sorted. */
    fun words(): List<String> = entries.keys.sorted()

    /**
     * Replaces lexicon words in [text] with `<phoneme>` SSML. The
     * original word stays as the element content for engines that
     * ignore the tag.
     */
    fun applySsml(
        text: String,
        alphabet: String = "ipa",
    ): String {
        var result = VoiceScript.escapeXml(text)
        for ((word, phoneme) in entries.entries.sortedByDescending { it.key.length }) {
            result =
                result.replace(
                    Regex("""(?i)(?<![\w])(${Regex.escape(word)})(?![\w])"""),
                ) { match ->
                    "<phoneme alphabet=\"$alphabet\" ph=\"${VoiceScript.escapeXml(phoneme)}\">" +
                        match.groupValues[1] + "</phoneme>"
                }
        }
        return result
    }

    /** Replaces lexicon words with their respelling (plain-text engines). */
    fun applyRespelling(text: String): String {
        var result = text
        for ((word, phoneme) in entries.entries.sortedByDescending { it.key.length }) {
            result =
                result.replace(
                    Regex("""(?i)(?<![\w])${Regex.escape(word)}(?![\w])"""),
                    phoneme,
                )
        }
        return result
    }

    /** PLS (Pronunciation Lexicon Specification) XML export. */
    fun toPlsXml(): String {
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out
            .append("<lexicon version=\"1.0\" alphabet=\"ipa\" xml:lang=\"")
            .append(locale)
            .append("\">\n")
        for (word in words()) {
            out
                .append("  <lexeme><grapheme>")
                .append(VoiceScript.escapeXml(word))
                .append("</grapheme><phoneme>")
                .append(VoiceScript.escapeXml(entries.getValue(word)))
                .append("</phoneme></lexeme>\n")
        }
        out.append("</lexicon>")
        return out.toString()
    }

    companion object {
        /** Parses the PLS subset emitted by [toPlsXml]. */
        fun fromPlsXml(
            xml: String,
            locale: LanguageTag,
        ): PronunciationLexicon {
            val lexicon = PronunciationLexicon(locale)
            val pattern =
                Regex(
                    """<lexeme>\s*<grapheme>([^<]+)</grapheme>\s*<phoneme>([^<]+)</phoneme>\s*</lexeme>""",
                )
            for (match in pattern.findAll(xml)) {
                lexicon.put(
                    match.groupValues[1].trim(),
                    match.groupValues[2].trim(),
                )
            }
            return lexicon
        }
    }
}

/** Timing plan: segments laid out on a timeline. */
data class VoiceTimelineEntry(
    val segment: VoiceSegment,
    val startMs: Long,
    val endMs: Long,
)

object VoiceTimeline {
    /** Lays segments back to back from [startMs] using estimates. */
    fun layout(
        document: VoiceScriptDocument,
        startMs: Long = 0,
    ): List<VoiceTimelineEntry> {
        val entries = mutableListOf<VoiceTimelineEntry>()
        var cursor = startMs
        for (segment in document.segments) {
            val duration = segment.estimatedMs()
            entries += VoiceTimelineEntry(segment, cursor, cursor + duration)
            cursor += duration + segment.pauseAfterMs
        }
        return entries
    }

    /**
     * Converts a voice timeline into subtitle cues (one per segment),
     * re-broken to the locale's line limits — narration and captions
     * from the same script stay in sync by construction.
     */
    fun toSubtitleTrack(
        document: VoiceScriptDocument,
        startMs: Long = 0,
    ): SubtitleTrack {
        val profile = LocaleProfiles.resolve(document.locale)
        val cues =
            layout(document, startMs).map { entry ->
                SubtitleCue(
                    startMs = entry.startMs,
                    endMs = maxOf(entry.endMs, entry.startMs + profile.subtitleMinCueMs),
                    text =
                        LineBreaker
                            .breakLines(entry.segment.text, profile)
                            .joinToString("\n"),
                    speaker = entry.segment.speaker,
                )
            }
        return SubtitleTrack(document.locale, cues, document.title)
    }

    /**
     * Rate multiplier needed to fit [document] into [slotMs], clamped to
     * a sane narration range; 1.0 when it already fits.
     */
    fun rateToFit(
        document: VoiceScriptDocument,
        slotMs: Long,
    ): Double {
        require(slotMs > 0) { "slotMs must be positive" }
        val estimated = document.estimatedTotalMs()
        if (estimated <= slotMs) return 1.0
        return (estimated.toDouble() / slotMs).coerceIn(1.0, 1.6)
    }
}
