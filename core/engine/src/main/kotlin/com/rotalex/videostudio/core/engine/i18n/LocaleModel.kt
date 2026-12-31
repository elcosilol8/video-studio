package com.rotalex.videostudio.core.engine.i18n

/**
 * Locale model for video-studio localization (#106).
 *
 * Everything in this package is pure, deterministic Kotlin/JVM: no wall
 * clock, no platform locale, no external dependency. A [LanguageTag] is a
 * BCP 47 tag restricted to the subtags video production actually uses:
 * language, optional script, optional region and variants. Extensions and
 * private-use subtags are rejected at parse time instead of being carried
 * silently, because catalog keys, subtitle tracks and voice scripts must
 * compare equal across machines.
 */

/** Writing direction of a language or script. */
enum class TextDirection {
    LTR,
    RTL,
    ;

    /** True when text runs right to left. */
    val isRtl: Boolean get() = this == RTL

    /** The opposite direction, used for embedded opposite-direction runs. */
    fun opposite(): TextDirection = if (this == LTR) RTL else LTR
}

/**
 * A canonical BCP 47 language tag such as `es-AR`, `pt-BR`, `zh-Hans-CN`
 * or `sr-Latn`.
 *
 * Canonical form: language lowercase, script title case, region uppercase,
 * variants lowercase, joined with `-`. Underscores are accepted on input
 * (`es_AR`) because many subtitle tools emit them, but never produced.
 */
data class LanguageTag(
    val language: String,
    val script: String? = null,
    val region: String? = null,
    val variants: List<String> = emptyList(),
) {
    init {
        require(language.length in 2..8 && language.all { it.isLetter() }) {
            "invalid language subtag: '$language'"
        }
        require(language == language.lowercase()) { "language must be lowercase: '$language'" }
        if (script != null) {
            require(script.length == 4 && script.all { it.isLetter() }) {
                "invalid script subtag: '$script'"
            }
            require(script == script.lowercase().replaceFirstChar { it.uppercase() }) {
                "script must be title case: '$script'"
            }
        }
        if (region != null) {
            val alpha = region.length == 2 && region.all { it.isLetter() }
            val numeric = region.length == 3 && region.all { it.isDigit() }
            require(alpha || numeric) { "invalid region subtag: '$region'" }
            require(region == region.uppercase()) { "region must be uppercase: '$region'" }
        }
        for (variant in variants) {
            require(variant.length in 4..8 && variant.all { it.isLetterOrDigit() }) {
                "invalid variant subtag: '$variant'"
            }
            require(variant == variant.lowercase()) { "variant must be lowercase: '$variant'" }
        }
        require(variants.distinct().size == variants.size) { "duplicate variants: $variants" }
    }

    /** Canonical BCP 47 rendering, e.g. `zh-Hans-CN`. */
    override fun toString(): String =
        buildString {
            append(language)
            if (script != null) append('-').append(script)
            if (region != null) append('-').append(region)
            for (variant in variants) append('-').append(variant)
        }

    /** True when this tag is only a language, e.g. `es`. */
    val isLanguageOnly: Boolean get() = script == null && region == null && variants.isEmpty()

    /**
     * Writing direction implied by the script when present, otherwise by
     * the language's default script. Unknown languages are LTR.
     */
    val direction: TextDirection
        get() {
            if (script != null) return if (script in RTL_SCRIPTS) TextDirection.RTL else TextDirection.LTR
            return if (language in RTL_LANGUAGES) TextDirection.RTL else TextDirection.LTR
        }

    /** Convenience for [direction]. */
    val isRtl: Boolean get() = direction.isRtl

    /**
     * The next less specific tag: variants drop first, then region, then
     * script. `zh-Hans-CN` -> `zh-Hans` -> `zh` -> null.
     */
    fun parent(): LanguageTag? =
        when {
            variants.isNotEmpty() -> copy(variants = variants.dropLast(1))
            region != null -> copy(region = null)
            script != null -> copy(script = null)
            else -> null
        }

    /**
     * This tag followed by every parent, most specific first. This is the
     * chain catalog and profile resolution walk: `es-AR` resolves against
     * `es-AR`, then `es`.
     */
    fun fallbackChain(): List<LanguageTag> {
        val chain = mutableListOf<LanguageTag>()
        var current: LanguageTag? = this
        while (current != null) {
            chain += current
            current = current.parent()
        }
        return chain
    }

    /** The language-only tag, e.g. `es-AR` -> `es`. */
    fun languageOnly(): LanguageTag = LanguageTag(language)

    /** This tag with [region] set (or cleared when null). */
    fun withRegion(region: String?): LanguageTag = copy(region = region?.uppercase())

    /** This tag with [script] set (or cleared when null). */
    fun withScript(script: String?): LanguageTag = copy(script = script?.lowercase()?.replaceFirstChar { it.uppercase() })

    /**
     * RFC 4647 basic filtering: a range matches when it is a prefix of the
     * tag at subtag granularity. The range `es` matches `es-AR`; the range
     * `es-AR` does not match `es`. `*` matches everything.
     */
    fun matchesRange(range: String): Boolean {
        if (range == "*") return true
        val parsed = parseOrNull(range) ?: return false
        if (parsed.language != language) return false
        if (parsed.script != null && parsed.script != script) return false
        if (parsed.region != null && parsed.region != region) return false
        return variants.containsAll(parsed.variants)
    }

    /**
     * How well this tag satisfies a request for [requested], higher is
     * better, negative means unusable. Exact match beats same language and
     * script, which beats same language only; a different language never
     * matches. Used by negotiation and track selection.
     */
    fun matchScore(requested: LanguageTag): Int {
        if (this == requested) return 100
        if (language != requested.language) return -1
        var score = 40
        if (script != null && script == requested.script) score += 25
        if (script == null && requested.script == null) score += 10
        if (region != null && region == requested.region) score += 25
        if (region == null && requested.region != null) score += 5
        if (region != null && requested.region != null && region != requested.region) score -= 10
        score += variants.intersect(requested.variants.toSet()).size * 2
        return score
    }

    /** True when both tags share the same base language. */
    fun sameLanguageAs(other: LanguageTag): Boolean = language == other.language

    companion object {
        /** Languages whose default script is right-to-left. */
        val RTL_LANGUAGES: Set<String> =
            setOf(
                "ar",
                "ckb",
                "dv",
                "fa",
                "he",
                "iw",
                "ks",
                "ku",
                "nqo",
                "ps",
                "sd",
                "ug",
                "ur",
                "yi",
            )

        /** Scripts that are right-to-left regardless of language. */
        val RTL_SCRIPTS: Set<String> =
            setOf(
                "Adlm",
                "Arab",
                "Hebr",
                "Mand",
                "Nkoo",
                "Rohg",
                "Samr",
                "Syrc",
                "Thaa",
            )

        /** Grandfathered / legacy tags mapped to their modern replacement. */
        val LEGACY_ALIASES: Map<String, String> =
            mapOf(
                "iw" to "he",
                "in" to "id",
                "ji" to "yi",
                "jw" to "jv",
                "sh" to "sr-Latn",
                "i-klingon" to "tlh",
                "zh-min-nan" to "nan",
                "zh-guoyu" to "cmn",
                "zh-hakka" to "hak",
                "zh-xiang" to "hsn",
                "no-bok" to "nb",
                "no-nyn" to "nn",
                "art-lojban" to "jbo",
                "cel-gaulish" to "xtg",
                "en-gb-oed" to "en-GB",
                "i-ami" to "ami",
                "i-bnn" to "bnn",
                "i-enochian" to "und",
                "i-hak" to "hak",
                "i-lux" to "lb",
                "i-mingo" to "und",
                "i-navajo" to "nv",
                "i-pwn" to "pwn",
                "i-tao" to "tao",
                "i-tay" to "tay",
                "i-tsu" to "tsu",
                "sgn-be-fr" to "sfb",
                "sgn-be-nl" to "vgt",
                "sgn-ch-de" to "sgg",
            )

        /**
         * Parses [raw] into canonical form.
         *
         * @throws IllegalArgumentException on malformed input, extensions
         * (`-u-`, `-x-`) or empty subtags.
         */
        fun parse(raw: String): LanguageTag {
            val cleaned = raw.trim().replace('_', '-')
            require(cleaned.isNotEmpty()) { "empty language tag" }
            LEGACY_ALIASES[cleaned.lowercase()]?.let { return parse(it) }
            val parts = cleaned.split('-')
            require(parts.none { it.isEmpty() }) { "empty subtag in '$raw'" }
            val language = parts[0].lowercase()
            require(language.length in 2..8 && language.all { it.isLetter() }) {
                "invalid language subtag in '$raw'"
            }
            require(language != "x" && language != "i") {
                "private-use / grandfathered tag not supported: '$raw'"
            }
            var script: String? = null
            var region: String? = null
            val variants = mutableListOf<String>()
            for (part in parts.drop(1)) {
                when {
                    part.length == 1 ->
                        throw IllegalArgumentException(
                            "extensions not supported in '$raw' (singleton '$part')",
                        )
                    script == null &&
                        region == null &&
                        variants.isEmpty() &&
                        part.length == 4 &&
                        part.all { it.isLetter() } ->
                        script = part.lowercase().replaceFirstChar { it.uppercase() }
                    region == null &&
                        variants.isEmpty() &&
                        (
                            (part.length == 2 && part.all { it.isLetter() }) ||
                                (part.length == 3 && part.all { it.isDigit() })
                        ) ->
                        region = part.uppercase()
                    part.length in 4..8 && part.all { it.isLetterOrDigit() } ->
                        variants += part.lowercase()
                    else -> throw IllegalArgumentException("invalid subtag '$part' in '$raw'")
                }
            }
            val mapped = LEGACY_ALIASES[language]
            val base =
                if (mapped != null && script == null && region == null) {
                    parse(mapped)
                } else {
                    LanguageTag(language, script, region, variants)
                }
            return if (mapped != null && (script != null || region != null || variants.isNotEmpty())) {
                val aliasTag = parse(mapped)
                LanguageTag(
                    aliasTag.language,
                    script ?: aliasTag.script,
                    region ?: aliasTag.region,
                    variants,
                )
            } else {
                base
            }
        }

        /** Parses [raw], returning null instead of throwing. */
        fun parseOrNull(raw: String): LanguageTag? =
            try {
                parse(raw)
            } catch (e: IllegalArgumentException) {
                null
            }

        /** Builds a tag from parts, canonicalizing case. */
        fun of(
            language: String,
            script: String? = null,
            region: String? = null,
        ): LanguageTag =
            LanguageTag(
                language.lowercase(),
                script?.lowercase()?.replaceFirstChar { it.uppercase() },
                region?.uppercase(),
            )
    }
}

/** Well-known tags used across the factory, to avoid stringly-typed code. */
object Locales {
    val EN: LanguageTag = LanguageTag.parse("en")
    val EN_US: LanguageTag = LanguageTag.parse("en-US")
    val EN_GB: LanguageTag = LanguageTag.parse("en-GB")
    val ES: LanguageTag = LanguageTag.parse("es")
    val ES_AR: LanguageTag = LanguageTag.parse("es-AR")
    val ES_ES: LanguageTag = LanguageTag.parse("es-ES")
    val ES_MX: LanguageTag = LanguageTag.parse("es-MX")
    val PT: LanguageTag = LanguageTag.parse("pt")
    val PT_BR: LanguageTag = LanguageTag.parse("pt-BR")
    val PT_PT: LanguageTag = LanguageTag.parse("pt-PT")
    val FR: LanguageTag = LanguageTag.parse("fr")
    val DE: LanguageTag = LanguageTag.parse("de")
    val IT: LanguageTag = LanguageTag.parse("it")
    val NL: LanguageTag = LanguageTag.parse("nl")
    val JA: LanguageTag = LanguageTag.parse("ja")
    val KO: LanguageTag = LanguageTag.parse("ko")
    val ZH_HANS: LanguageTag = LanguageTag.parse("zh-Hans")
    val ZH_HANT: LanguageTag = LanguageTag.parse("zh-Hant")
    val AR: LanguageTag = LanguageTag.parse("ar")
    val HE: LanguageTag = LanguageTag.parse("he")
    val RU: LanguageTag = LanguageTag.parse("ru")
    val UK: LanguageTag = LanguageTag.parse("uk")
    val PL: LanguageTag = LanguageTag.parse("pl")
    val TR: LanguageTag = LanguageTag.parse("tr")
    val HI: LanguageTag = LanguageTag.parse("hi")
    val ID: LanguageTag = LanguageTag.parse("id")
    val VI: LanguageTag = LanguageTag.parse("vi")
    val TH: LanguageTag = LanguageTag.parse("th")

    /** The factory default when negotiation finds nothing better. */
    val DEFAULT: LanguageTag = ES_AR
}

/** One entry of an `Accept-Language` header or a preference list. */
data class LanguagePreference(
    val range: String,
    val quality: Double,
    val order: Int,
) {
    init {
        require(quality in 0.0..1.0) { "quality out of range: $quality" }
    }

    /** The parsed tag, or null for `*` / malformed ranges. */
    val tag: LanguageTag? get() = if (range == "*") null else LanguageTag.parseOrNull(range)

    /** True when this preference explicitly refuses a language (`q=0`). */
    val isRefusal: Boolean get() = quality == 0.0
}

/**
 * Locale negotiation: pick the best available locale for an ordered list
 * of user preferences, RFC 4647 lookup style with quality values.
 */
object LocaleNegotiator {
    /**
     * Parses an `Accept-Language` value such as
     * `es-AR,es;q=0.9,en;q=0.8,*;q=0.1`. Malformed entries are skipped,
     * never fatal: headers come from the outside world.
     */
    fun parseAcceptLanguage(header: String): List<LanguagePreference> {
        if (header.isBlank()) return emptyList()
        val result = mutableListOf<LanguagePreference>()
        header.split(',').forEachIndexed { index, rawEntry ->
            val entry = rawEntry.trim()
            if (entry.isEmpty()) return@forEachIndexed
            val pieces = entry.split(';').map { it.trim() }
            val range = pieces[0]
            if (range != "*" && LanguageTag.parseOrNull(range) == null) return@forEachIndexed
            var quality = 1.0
            for (piece in pieces.drop(1)) {
                if (piece.startsWith("q=")) {
                    quality = piece.removePrefix("q=").toDoubleOrNull() ?: return@forEachIndexed
                }
            }
            if (quality !in 0.0..1.0) return@forEachIndexed
            result += LanguagePreference(range, quality, index)
        }
        return result.sortedWith(
            compareByDescending<LanguagePreference> { it.quality }.thenBy { it.order },
        )
    }

    /**
     * Chooses the best of [available] for [preferences]. Refused ranges
     * (`q=0`) exclude matching locales even when a later wildcard would
     * accept them. Returns [default] when nothing matches; [default] need
     * not be in [available].
     */
    fun negotiate(
        preferences: List<LanguagePreference>,
        available: List<LanguageTag>,
        default: LanguageTag = Locales.DEFAULT,
    ): LanguageTag {
        if (available.isEmpty()) return default
        val refused = preferences.filter { it.isRefusal }
        val allowed =
            available.filter { candidate ->
                refused.none { candidate.matchesRange(it.range) }
            }
        if (allowed.isEmpty()) return default
        for (preference in preferences) {
            if (preference.isRefusal) continue
            if (preference.range == "*") return allowed.first()
            val requested = preference.tag ?: continue
            val best =
                allowed
                    .map { it to it.matchScore(requested) }
                    .filter { it.second >= 0 }
                    .maxWithOrNull(
                        compareBy<Pair<LanguageTag, Int>> { it.second }
                            .thenBy { -allowed.indexOf(it.first) },
                    )
            if (best != null) return best.first
        }
        return if (default in allowed) default else allowed.first()
    }

    /** Convenience overload taking an `Accept-Language` header. */
    fun negotiate(
        header: String,
        available: List<LanguageTag>,
        default: LanguageTag = Locales.DEFAULT,
    ): LanguageTag = negotiate(parseAcceptLanguage(header), available, default)

    /**
     * Ranks [available] for a single [requested] tag, best first, dropping
     * other languages. Ties keep the input order (stable, deterministic).
     */
    fun rank(
        requested: LanguageTag,
        available: List<LanguageTag>,
    ): List<LanguageTag> =
        available
            .mapIndexed { index, tag -> Triple(tag, tag.matchScore(requested), index) }
            .filter { it.second >= 0 }
            .sortedWith(
                compareByDescending<Triple<LanguageTag, Int, Int>> { it.second }
                    .thenBy { it.third },
            ).map { it.first }

    /**
     * Expands a preference list into an explicit fallback order of tags:
     * each preference followed by its parents, duplicates removed. This is
     * the order a catalog walks when a key is missing in the first choice.
     */
    fun fallbackOrder(
        preferences: List<LanguageTag>,
        default: LanguageTag,
    ): List<LanguageTag> {
        val seen = LinkedHashSet<LanguageTag>()
        for (preference in preferences) seen.addAll(preference.fallbackChain())
        seen.addAll(default.fallbackChain())
        return seen.toList()
    }
}

/**
 * Human-readable names for the languages and regions the factory ships.
 * Deliberately a small built-in table (see numero-106.md for why ICU4J is
 * an adapter candidate, not a hard dependency): unknown codes render as
 * the code itself rather than failing.
 */
object LocaleNames {
    private val LANGUAGE_ENGLISH: Map<String, String> =
        mapOf(
            "ar" to "Arabic",
            "bg" to "Bulgarian",
            "bn" to "Bengali",
            "ca" to "Catalan",
            "cs" to "Czech",
            "da" to "Danish",
            "de" to "German",
            "el" to "Greek",
            "en" to "English",
            "es" to "Spanish",
            "fa" to "Persian",
            "fi" to "Finnish",
            "fil" to "Filipino",
            "fr" to "French",
            "he" to "Hebrew",
            "hi" to "Hindi",
            "hr" to "Croatian",
            "hu" to "Hungarian",
            "id" to "Indonesian",
            "it" to "Italian",
            "ja" to "Japanese",
            "ko" to "Korean",
            "lt" to "Lithuanian",
            "lv" to "Latvian",
            "ms" to "Malay",
            "nl" to "Dutch",
            "no" to "Norwegian",
            "nb" to "Norwegian Bokmål",
            "nn" to "Norwegian Nynorsk",
            "pl" to "Polish",
            "pt" to "Portuguese",
            "ro" to "Romanian",
            "ru" to "Russian",
            "sk" to "Slovak",
            "sl" to "Slovenian",
            "sr" to "Serbian",
            "sv" to "Swedish",
            "ta" to "Tamil",
            "te" to "Telugu",
            "th" to "Thai",
            "tr" to "Turkish",
            "uk" to "Ukrainian",
            "ur" to "Urdu",
            "vi" to "Vietnamese",
            "zh" to "Chinese",
            "ga" to "Irish",
            "cy" to "Welsh",
            "mt" to "Maltese",
            "is" to "Icelandic",
            "mk" to "Macedonian",
            "be" to "Belarusian",
            "bs" to "Bosnian",
            "eu" to "Basque",
            "gl" to "Galician",
            "ast" to "Asturian",
            "qu" to "Quechua",
            "gn" to "Guarani",
            "ay" to "Aymara",
            "tl" to "Tagalog",
        )

    private val LANGUAGE_NATIVE: Map<String, String> =
        mapOf(
            "ar" to "العربية",
            "bg" to "български",
            "bn" to "বাংলা",
            "ca" to "català",
            "cs" to "čeština",
            "da" to "dansk",
            "de" to "Deutsch",
            "el" to "ελληνικά",
            "en" to "English",
            "es" to "español",
            "fa" to "فارسی",
            "fi" to "suomi",
            "fil" to "Filipino",
            "fr" to "français",
            "he" to "עברית",
            "hi" to "हिन्दी",
            "hr" to "hrvatski",
            "hu" to "magyar",
            "id" to "Bahasa Indonesia",
            "it" to "italiano",
            "ja" to "日本語",
            "ko" to "한국어",
            "lt" to "lietuvių",
            "lv" to "latviešu",
            "ms" to "Bahasa Melayu",
            "nl" to "Nederlands",
            "nb" to "norsk bokmål",
            "nn" to "norsk nynorsk",
            "pl" to "polski",
            "pt" to "português",
            "ro" to "română",
            "ru" to "русский",
            "sk" to "slovenčina",
            "sl" to "slovenščina",
            "sr" to "српски",
            "sv" to "svenska",
            "ta" to "தமிழ்",
            "te" to "తెలుగు",
            "th" to "ไทย",
            "tr" to "Türkçe",
            "uk" to "українська",
            "ur" to "اردو",
            "vi" to "Tiếng Việt",
            "zh" to "中文",
            "ga" to "Gaeilge",
            "cy" to "Cymraeg",
            "mt" to "Malti",
            "is" to "íslenska",
            "mk" to "македонски",
            "be" to "беларуская",
            "bs" to "bosanski",
            "eu" to "euskara",
            "gl" to "galego",
        )

    private val REGION_ENGLISH: Map<String, String> =
        mapOf(
            "AR" to "Argentina",
            "MX" to "Mexico",
            "ES" to "Spain",
            "CO" to "Colombia",
            "CL" to "Chile",
            "PE" to "Peru",
            "VE" to "Venezuela",
            "UY" to "Uruguay",
            "PY" to "Paraguay",
            "BO" to "Bolivia",
            "EC" to "Ecuador",
            "GT" to "Guatemala",
            "CU" to "Cuba",
            "DO" to "Dominican Republic",
            "HN" to "Honduras",
            "SV" to "El Salvador",
            "NI" to "Nicaragua",
            "CR" to "Costa Rica",
            "PA" to "Panama",
            "PR" to "Puerto Rico",
            "US" to "United States",
            "GB" to "United Kingdom",
            "CA" to "Canada",
            "AU" to "Australia",
            "BR" to "Brazil",
            "PT" to "Portugal",
            "FR" to "France",
            "DE" to "Germany",
            "IT" to "Italy",
            "NL" to "Netherlands",
            "BE" to "Belgium",
            "CH" to "Switzerland",
            "AT" to "Austria",
            "JP" to "Japan",
            "KR" to "South Korea",
            "CN" to "China",
            "TW" to "Taiwan",
            "HK" to "Hong Kong",
            "IN" to "India",
            "ID" to "Indonesia",
            "VN" to "Vietnam",
            "TH" to "Thailand",
            "TR" to "Türkiye",
            "RU" to "Russia",
            "UA" to "Ukraine",
            "PL" to "Poland",
            "EG" to "Egypt",
            "SA" to "Saudi Arabia",
            "AE" to "United Arab Emirates",
            "IL" to "Israel",
            "IR" to "Iran",
            "PK" to "Pakistan",
            "BD" to "Bangladesh",
            "PH" to "Philippines",
            "MY" to "Malaysia",
            "SG" to "Singapore",
            "ZA" to "South Africa",
            "NG" to "Nigeria",
            "KE" to "Kenya",
            "419" to "Latin America",
            "150" to "Europe",
            "001" to "World",
        )

    private val SCRIPT_ENGLISH: Map<String, String> =
        mapOf(
            "Latn" to "Latin",
            "Hans" to "Simplified",
            "Hant" to "Traditional",
            "Cyrl" to "Cyrillic",
            "Arab" to "Arabic",
            "Hebr" to "Hebrew",
            "Deva" to "Devanagari",
            "Beng" to "Bengali",
            "Taml" to "Tamil",
            "Telu" to "Telugu",
            "Thai" to "Thai",
            "Hang" to "Hangul",
            "Jpan" to "Japanese",
            "Kore" to "Korean",
            "Grek" to "Greek",
            "Armn" to "Armenian",
            "Geor" to "Georgian",
            "Ethi" to "Ethiopic",
        )

    /** English name of a language code, or the code when unknown. */
    fun languageEnglish(code: String): String = LANGUAGE_ENGLISH[code.lowercase()] ?: code

    /** Native name (autonym) of a language code, or the code when unknown. */
    fun languageNative(code: String): String = LANGUAGE_NATIVE[code.lowercase()] ?: code

    /** English name of a region code, or the code when unknown. */
    fun regionEnglish(code: String): String = REGION_ENGLISH[code.uppercase()] ?: code

    /** English name of a script code, or the code when unknown. */
    fun scriptEnglish(code: String): String = SCRIPT_ENGLISH[code.lowercase().replaceFirstChar { it.uppercase() }] ?: code

    /** `Spanish (Argentina)`, `Chinese (Simplified, China)`, `English`. */
    fun displayName(tag: LanguageTag): String {
        val base = languageEnglish(tag.language)
        val qualifiers =
            listOfNotNull(
                tag.script?.let { scriptEnglish(it) },
                tag.region?.let { regionEnglish(it) },
            )
        return if (qualifiers.isEmpty()) base else "$base (${qualifiers.joinToString(", ")})"
    }

    /** Native display name, e.g. `español (Argentina)` for picker UIs. */
    fun displayNameNative(tag: LanguageTag): String {
        val base = languageNative(tag.language)
        val region = tag.region?.let { regionEnglish(it) }
        return if (region == null) base else "$base ($region)"
    }

    /** True when the built-in table knows this language. */
    fun knowsLanguage(code: String): Boolean = code.lowercase() in LANGUAGE_ENGLISH

    /** All language codes with a built-in name, sorted. */
    fun knownLanguages(): List<String> = LANGUAGE_ENGLISH.keys.sorted()
}
