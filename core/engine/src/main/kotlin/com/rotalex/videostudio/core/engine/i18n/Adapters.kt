package com.rotalex.videostudio.core.engine.i18n

/**
 * Adapter boundaries for external libraries and services (#106,
 * libraries-first rule).
 *
 * The engine owns these interfaces; concrete integrations (ICU4J for
 * full CLDR data, a cloud TTS, an MT provider, moko-resources/Lyricist
 * string resources in the apps) plug in behind them. numero-106.md
 * records the research: licenses, maintenance, targets, and why none of
 * them is a hard dependency of this pure-JVM package. Every interface
 * ships with a deterministic fake so pipelines and tests run offline.
 */

// ---- Locale data ------------------------------------------------------------

/** Source of locale profiles; built-in table or an ICU-backed adapter. */
interface LocaleDataProvider {
    fun profile(tag: LanguageTag): LocaleProfile

    fun supportedTags(): List<LanguageTag>

    fun supports(tag: LanguageTag): Boolean
}

/** Provider over the built-in [LocaleProfiles] table. */
object BuiltInLocaleData : LocaleDataProvider {
    override fun profile(tag: LanguageTag): LocaleProfile = LocaleProfiles.resolve(tag)

    override fun supportedTags(): List<LanguageTag> = LocaleProfiles.tags()

    override fun supports(tag: LanguageTag): Boolean = LocaleProfiles.supports(tag)
}

// ---- Message formatting -----------------------------------------------------

/**
 * Message formatting engine. The built-in implementation covers the
 * ICU subset in [MessageFormatter]; an ICU4J adapter would implement
 * this same interface on JVM when full CLDR behaviour is required.
 */
interface MessageEngine {
    fun format(
        pattern: String,
        locale: LanguageTag,
        args: Map<String, Any?>,
    ): String

    fun isValid(pattern: String): Boolean

    fun placeholders(pattern: String): Set<String>
}

/** Built-in [MessageEngine] over [MessageFormatter]. */
object BuiltInMessageEngine : MessageEngine {
    override fun format(
        pattern: String,
        locale: LanguageTag,
        args: Map<String, Any?>,
    ): String = MessageFormatter.format(pattern, locale, args)

    override fun isValid(pattern: String): Boolean = MessageFormatter.isValid(pattern)

    override fun placeholders(pattern: String): Set<String> = MessageFormatter.placeholders(pattern)
}

// ---- Text to speech -----------------------------------------------------------

/** A voice offered by a TTS engine. */
data class TtsVoice(
    val id: String,
    val locale: LanguageTag,
    val displayName: String,
    val gender: GrammaticalGender = GrammaticalGender.OTHER,
    /** True when the voice is a local/offline model. */
    val offline: Boolean = false,
)

/** Synthesis request for one segment. */
data class TtsRequest(
    val segment: VoiceSegment,
    val voiceId: String,
    /** SSML when the engine supports it; plain text otherwise. */
    val ssml: String? = null,
    val sampleRateHz: Int = 24000,
) {
    init {
        require(sampleRateHz in setOf(8000, 16000, 22050, 24000, 44100, 48000)) {
            "unsupported sample rate: $sampleRateHz"
        }
    }
}

/** Word timing returned by engines with alignment support. */
data class SpokenWord(
    val word: String,
    val startMs: Long,
    val endMs: Long,
)

/** Synthesis result metadata; audio bytes stay with the caller. */
data class TtsResult(
    val durationMs: Long,
    val sampleRateHz: Int,
    val words: List<SpokenWord> = emptyList(),
    /** Opaque handle to produced audio in the caller's store. */
    val audioRef: String? = null,
)

/**
 * TTS engine boundary. Implementations may wrap a cloud API, an on-device
 * model or a studio recording workflow; the engine only needs voices,
 * durations and word timings to plan captions.
 */
interface TtsEngine {
    val engineId: String

    fun voices(locale: LanguageTag): List<TtsVoice>

    fun supportsSsml(): Boolean

    fun synthesize(request: TtsRequest): TtsResult
}

/**
 * Deterministic fake TTS: duration from [VoiceScript.estimateMs], word
 * timings distributed by word length (same model as karaoke). Lets the
 * whole narration->caption pipeline be tested without audio.
 */
class FakeTtsEngine(
    override val engineId: String = "fake-tts",
    private val voiceCatalog: List<TtsVoice> = defaultVoices(),
) : TtsEngine {
    override fun voices(locale: LanguageTag): List<TtsVoice> =
        voiceCatalog
            .filter { it.locale.sameLanguageAs(locale) }
            .sortedByDescending { it.locale.matchScore(locale) }

    override fun supportsSsml(): Boolean = true

    override fun synthesize(request: TtsRequest): TtsResult {
        val segment = request.segment
        val duration = segment.estimatedMs()
        val words = TextMetrics.words(segment.text)
        val weights = words.map { TextMetrics.graphemeCount(it).coerceAtLeast(2).toDouble() }
        val totalWeight = weights.sum().coerceAtLeast(1.0)
        val spoken = mutableListOf<SpokenWord>()
        var cursor = 0.0
        words.forEachIndexed { index, word ->
            val share = weights[index] / totalWeight * duration
            val start = cursor
            cursor += share
            spoken +=
                SpokenWord(
                    word = word,
                    startMs = start.toLong(),
                    endMs = if (index == words.lastIndex) duration else cursor.toLong(),
                )
        }
        return TtsResult(
            durationMs = duration,
            sampleRateHz = request.sampleRateHz,
            words = spoken,
            audioRef = "fake://${request.voiceId}/${segment.text.hashCode()}",
        )
    }

    companion object {
        /** One fake voice per shipped narration locale. */
        fun defaultVoices(): List<TtsVoice> =
            listOf(
                TtsVoice("fake-es-ar-f", Locales.ES_AR, "Fake Rioplatense", GrammaticalGender.FEMININE, true),
                TtsVoice("fake-es-es-m", Locales.ES_ES, "Fake Peninsular", GrammaticalGender.MASCULINE, true),
                TtsVoice("fake-en-us-f", Locales.EN_US, "Fake US", GrammaticalGender.FEMININE, true),
                TtsVoice("fake-en-gb-m", Locales.EN_GB, "Fake UK", GrammaticalGender.MASCULINE, true),
                TtsVoice("fake-pt-br-f", Locales.PT_BR, "Fake Brasileiro", GrammaticalGender.FEMININE, true),
                TtsVoice("fake-fr-m", Locales.FR, "Fake Français", GrammaticalGender.MASCULINE, true),
                TtsVoice("fake-de-f", Locales.DE, "Fake Deutsch", GrammaticalGender.FEMININE, true),
                TtsVoice("fake-it-m", Locales.IT, "Fake Italiano", GrammaticalGender.MASCULINE, true),
                TtsVoice("fake-ja-f", Locales.JA, "Fake Japanese", GrammaticalGender.FEMININE, true),
            )
    }
}

/** Picks the best voice for a locale/gender preference. */
object VoiceSelector {
    fun select(
        engine: TtsEngine,
        locale: LanguageTag,
        preferredGender: GrammaticalGender? = null,
        preferOffline: Boolean = false,
    ): TtsVoice? {
        val candidates = engine.voices(locale)
        if (candidates.isEmpty()) return null
        return candidates.maxWithOrNull(
            compareBy<TtsVoice> { it.locale.matchScore(locale) }
                .thenBy { if (preferredGender != null && it.gender == preferredGender) 1 else 0 }
                .thenBy { if (preferOffline && it.offline) 1 else 0 },
        )
    }
}

// ---- Machine translation ------------------------------------------------------

/** One MT request segment. */
data class MtRequest(
    val text: String,
    val sourceLocale: LanguageTag,
    val targetLocale: LanguageTag,
    val glossary: Glossary? = null,
)

/** One MT result segment with provider confidence when available. */
data class MtResult(
    val text: String,
    val providerId: String,
    val confidence: Double? = null,
)

/**
 * Machine-translation boundary. Real providers plug in behind this;
 * output always passes through [TranslationQa] and glossary checks
 * before it can reach a catalog or subtitle track.
 */
interface MachineTranslationProvider {
    val providerId: String

    fun supportedPairs(): List<Pair<LanguageTag, LanguageTag>>

    fun translate(request: MtRequest): MtResult

    fun translateBatch(requests: List<MtRequest>): List<MtResult> = requests.map { translate(it) }
}

/**
 * Dictionary-based fake MT: word-by-word substitution from a supplied
 * dictionary, unknown words pass through, glossary terms enforced.
 * Deterministic and obviously not a real translator — it exists so the
 * pipeline (TM lookup -> MT -> QA -> catalog) is testable offline.
 */
class DictionaryMtProvider(
    private val dictionary: Map<String, String>,
    override val providerId: String = "dictionary-fake",
    private val pairs: List<Pair<LanguageTag, LanguageTag>> =
        listOf(Locales.ES to Locales.EN, Locales.EN to Locales.ES),
) : MachineTranslationProvider {
    override fun supportedPairs(): List<Pair<LanguageTag, LanguageTag>> = pairs

    override fun translate(request: MtRequest): MtResult {
        val translated =
            Regex("""[\p{L}]+""").replace(request.text) { match ->
                val word = match.value
                val replacement = dictionary[word.lowercase()] ?: return@replace word
                when {
                    word.all { it.isUpperCase() } && word.length > 1 -> replacement.uppercase()
                    word.first().isUpperCase() ->
                        replacement.replaceFirstChar { it.uppercase() }
                    else -> replacement
                }
            }
        val enforced = request.glossary?.enforce(translated) ?: translated
        val known =
            TextMetrics
                .words(request.text.lowercase())
                .count { it in dictionary }
        val total = TextMetrics.wordCount(request.text).coerceAtLeast(1)
        return MtResult(
            text = enforced,
            providerId = providerId,
            confidence = known.toDouble() / total,
        )
    }
}

/**
 * Translation pipeline: exact TM hit wins, then high fuzzy match, then
 * MT, then QA. The result records which path produced it so reviewers
 * know what to trust.
 */
enum class TranslationSource { TM_EXACT, TM_FUZZY, MACHINE, UNTRANSLATED }

data class PipelineResult(
    val text: String,
    val source: TranslationSource,
    val score: Double,
    val issues: List<TranslationIssue>,
) {
    val needsReview: Boolean
        get() =
            source != TranslationSource.TM_EXACT ||
                issues.any { it.severity == CatalogIssueSeverity.ERROR }
}

class TranslationPipeline(
    private val memory: TranslationMemory,
    private val mt: MachineTranslationProvider? = null,
    private val glossary: Glossary? = null,
    private val fuzzyThreshold: Double = 0.85,
) {
    init {
        require(fuzzyThreshold in 0.0..1.0) { "fuzzyThreshold out of range" }
    }

    fun translate(
        text: String,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
    ): PipelineResult {
        val exact = memory.exact(text, sourceLocale, targetLocale)
        if (exact != null) {
            return PipelineResult(
                exact.target,
                TranslationSource.TM_EXACT,
                1.0,
                TranslationQa.check(text, exact.target, sourceLocale, targetLocale, glossary),
            )
        }
        val fuzzy =
            memory
                .search(text, sourceLocale, targetLocale, fuzzyThreshold, 1)
                .firstOrNull()
        if (fuzzy != null) {
            return PipelineResult(
                fuzzy.unit.target,
                TranslationSource.TM_FUZZY,
                fuzzy.score,
                TranslationQa.check(
                    text,
                    fuzzy.unit.target,
                    sourceLocale,
                    targetLocale,
                    glossary,
                ),
            )
        }
        if (mt != null) {
            val result = mt.translate(MtRequest(text, sourceLocale, targetLocale, glossary))
            return PipelineResult(
                result.text,
                TranslationSource.MACHINE,
                result.confidence ?: 0.0,
                TranslationQa.check(text, result.text, sourceLocale, targetLocale, glossary),
            )
        }
        return PipelineResult(
            text,
            TranslationSource.UNTRANSLATED,
            0.0,
            TranslationQa.check(text, text, sourceLocale, targetLocale, glossary),
        )
    }

    /** Batch translation preserving input order. */
    fun translateBatch(
        texts: List<String>,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
    ): List<PipelineResult> = texts.map { translate(it, sourceLocale, targetLocale) }

    /**
     * Translates a whole subtitle track segment by segment, preserving
     * timing; line breaks are re-applied for the target locale.
     */
    fun translateTrack(
        track: SubtitleTrack,
        targetLocale: LanguageTag,
    ): SubtitleTrack {
        val profile = LocaleProfiles.resolve(targetLocale)
        val cues =
            track.cues.map { cue ->
                val result = translate(cue.plainOneLine, track.locale, targetLocale)
                cue.copy(
                    text = LineBreaker.breakLines(result.text, profile).joinToString("\n"),
                )
            }
        return SubtitleTrack(targetLocale, cues, track.title, track.forced, track.sdh)
    }

    /**
     * Translates missing catalog entries for [targetLocale] from the
     * catalog default locale, returning a merged catalog. Existing
     * translations are never overwritten.
     */
    fun translateCatalog(
        catalog: StringCatalog,
        targetLocale: LanguageTag,
    ): StringCatalog {
        val additions = mutableListOf<CatalogEntry>()
        for (key in catalog.keys()) {
            val entry = catalog.entry(key) ?: continue
            if (entry.resolve(targetLocale) != null) continue
            val source = entry.resolve(catalog.defaultLocale) ?: continue
            val result = translate(source, catalog.defaultLocale, targetLocale)
            if (result.source == TranslationSource.UNTRANSLATED) continue
            additions +=
                CatalogEntry(
                    key = key,
                    messages = mapOf(targetLocale to result.text),
                )
        }
        return catalog.merge(StringCatalog(additions, catalog.defaultLocale))
    }
}

// ---- Subtitle format registry -------------------------------------------------

/** A subtitle file format the engine can read/write. */
enum class SubtitleFileFormat(
    val extension: String,
    val mimeType: String,
) {
    SRT("srt", "application/x-subrip"),
    WEBVTT("vtt", "text/vtt"),
    ASS("ass", "text/x-ssa"),
    ;

    companion object {
        /** Format from a file name extension, null when unknown. */
        fun fromFileName(name: String): SubtitleFileFormat? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { it.extension == ext }
                ?: if (ext == "ssa") ASS else null
        }

        /** Format sniffed from content, null when unrecognisable. */
        fun detect(content: String): SubtitleFileFormat? =
            when {
                WebVttFormat.looksLikeVtt(content) -> WEBVTT
                AssFormat.looksLikeAss(content) -> ASS
                SrtFormat.looksLikeSrt(content) -> SRT
                else -> null
            }
    }
}

/** Format-agnostic subtitle IO over SRT / WebVTT / ASS. */
object SubtitleIo {
    /** Parses [content] in [format] (detected when null). */
    fun parse(
        content: String,
        locale: LanguageTag,
        format: SubtitleFileFormat? = null,
    ): SubtitleParseResult? =
        when (format ?: SubtitleFileFormat.detect(content)) {
            SubtitleFileFormat.SRT -> SrtFormat.parse(content, locale)
            SubtitleFileFormat.WEBVTT -> {
                val file = WebVttFormat.parse(content, locale)
                SubtitleParseResult(file.track, file.diagnostics)
            }
            SubtitleFileFormat.ASS -> {
                val file = AssFormat.parse(content, locale)
                SubtitleParseResult(file.track, file.diagnostics)
            }
            null -> SubtitleConvert.parseAny(content, locale)
        }

    /** Serializes [track] in [format] with default styling. */
    fun serialize(
        track: SubtitleTrack,
        format: SubtitleFileFormat,
        style: CaptionStyle = CaptionStyle.BROADCAST,
        playResX: Int = 1920,
        playResY: Int = 1080,
    ): String =
        when (format) {
            SubtitleFileFormat.SRT -> SrtFormat.serialize(track)
            SubtitleFileFormat.WEBVTT ->
                WebVttFormat.serialize(
                    track,
                    styles = listOf(style.toVttCss()),
                )
            SubtitleFileFormat.ASS ->
                AssFormat.serialize(
                    track,
                    listOf(style),
                    playResX,
                    playResY,
                )
        }

    /** Conventional file name: `video.es-AR.srt`, `video.en.forced.vtt`. */
    fun fileName(
        base: String,
        track: SubtitleTrack,
        format: SubtitleFileFormat,
    ): String {
        val flags =
            buildString {
                if (track.forced) append(".forced")
                if (track.sdh) append(".sdh")
            }
        return "$base.${track.locale}$flags.${format.extension}"
    }

    /**
     * Parses a conventional subtitle file name back into locale + flags.
     * Returns null when no locale segment is recognisable.
     */
    fun parseFileName(name: String): Triple<LanguageTag, Boolean, Boolean>? {
        val stem = name.substringBeforeLast('.', name)
        val parts = stem.split('.')
        if (parts.size < 2) return null
        var forced = false
        var sdh = false
        var locale: LanguageTag? = null
        for (part in parts.drop(1)) {
            when (part.lowercase()) {
                "forced" -> forced = true
                "sdh", "cc" -> sdh = true
                else -> if (locale == null) locale = LanguageTag.parseOrNull(part)
            }
        }
        return locale?.let { Triple(it, forced, sdh) }
    }
}
