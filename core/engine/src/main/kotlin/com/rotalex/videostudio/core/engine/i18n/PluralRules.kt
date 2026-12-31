package com.rotalex.videostudio.core.engine.i18n

import kotlin.math.abs
import kotlin.math.floor

/**
 * CLDR plural categories and the cardinal / ordinal rules for the
 * languages video-studio ships, implemented from the CLDR rule
 * expressions (Unicode CLDR, plural rules chart). This is the subset
 * needed for captions, counters and voice scripts; it is not a full CLDR
 * database. numero-106.md documents ICU4J as the adapter candidate if
 * full CLDR coverage is ever required on JVM.
 */
enum class PluralCategory {
    ZERO,
    ONE,
    TWO,
    FEW,
    MANY,
    OTHER,
    ;

    /** CLDR keyword, e.g. `few`. */
    val keyword: String get() = name.lowercase()

    companion object {
        /** Parses a CLDR keyword, null when unknown. */
        fun fromKeyword(keyword: String): PluralCategory? = entries.firstOrNull { it.keyword == keyword.lowercase() }
    }
}

/**
 * CLDR plural operands derived from the *written* form of a number, so
 * `1.0` and `1` can select different categories (they do in several
 * languages). [n] absolute value, [i] integer part, [v] visible fraction
 * digits with trailing zeros, [w] without, [f] fraction digits as an
 * integer with trailing zeros, [t] without.
 */
data class PluralOperands(
    val n: Double,
    val i: Long,
    val v: Int,
    val w: Int,
    val f: Long,
    val t: Long,
) {
    /** True when the value has no visible fraction. */
    val isInteger: Boolean get() = v == 0

    companion object {
        /** Operands from a decimal string such as `"1.50"` or `"-3"`. */
        fun fromString(raw: String): PluralOperands {
            val cleaned = raw.trim().replace(",", ".")
            val negative = cleaned.startsWith("-")
            val unsigned = cleaned.removePrefix("-").removePrefix("+")
            val dot = unsigned.indexOf('.')
            val intPart = if (dot < 0) unsigned else unsigned.substring(0, dot)
            val fracPart = if (dot < 0) "" else unsigned.substring(dot + 1)
            require(intPart.isNotEmpty() && intPart.all { it.isDigit() }) {
                "invalid number for plural operands: '$raw'"
            }
            require(fracPart.all { it.isDigit() }) {
                "invalid fraction for plural operands: '$raw'"
            }
            val trimmed = fracPart.trimEnd('0')
            val value = unsigned.toDouble() * if (negative) -1 else 1
            return PluralOperands(
                n = abs(value),
                i = intPart.toLong(),
                v = fracPart.length,
                w = trimmed.length,
                f = if (fracPart.isEmpty()) 0 else fracPart.toLong(),
                t = if (trimmed.isEmpty()) 0 else trimmed.toLong(),
            )
        }

        /**
         * Operands from a [Double]. Integral values get `v = 0`; others use
         * the shortest decimal rendering, matching how the number would be
         * shown to the viewer.
         */
        fun fromDouble(value: Double): PluralOperands {
            require(value.isFinite()) { "plural operands need a finite number: $value" }
            val a = abs(value)
            return if (a == floor(a) && a < 1e15) {
                PluralOperands(a, a.toLong(), 0, 0, 0, 0)
            } else {
                fromString(a.toString())
            }
        }

        /** Operands from a whole number. */
        fun fromLong(value: Long): PluralOperands = PluralOperands(abs(value).toDouble(), abs(value), 0, 0, 0, 0)
    }
}

/** A cardinal plural rule: operands in, category out. Pure and total. */
fun interface PluralRule {
    fun category(operands: PluralOperands): PluralCategory
}

/**
 * Registry of cardinal and ordinal plural rules by language code.
 * Unknown languages fall back to the `other`-only rule, which is correct
 * for the many languages without plural distinctions and a safe default
 * elsewhere (the `other` message form always exists).
 */
object PluralRules {
    private fun oneOther(oneWhen: (PluralOperands) -> Boolean): PluralRule =
        PluralRule { ops ->
            if (oneWhen(ops)) PluralCategory.ONE else PluralCategory.OTHER
        }

    private val otherOnly = PluralRule { PluralCategory.OTHER }

    // one: n = 1 (en, de, nl, sv, da partly, fi, et, hu partly, ...)
    private val oneEqualsOne = oneOther { it.n == 1.0 }

    // one: i = 1 and v = 0 (es, it, ca, gl, eu, ...)
    private val oneIntegerOne =
        PluralRule { ops ->
            when {
                ops.i == 1L && ops.v == 0 -> PluralCategory.ONE
                // CLDR es/it/ca add `many` for exact millions in newer data;
                // kept so counters like 1,000,000 pick the dedicated form.
                ops.v == 0 && ops.i != 0L && ops.i % 1_000_000L == 0L -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // one: i = 0,1 (fr, pt, fa, kab, ...)
    private val frenchLike =
        PluralRule { ops ->
            when {
                ops.i == 0L || ops.i == 1L -> PluralCategory.ONE
                ops.v == 0 && ops.i != 0L && ops.i % 1_000_000L == 0L -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // East Slavic / Balkan: ru, uk, be, hr, sr, bs
    private val eastSlavic =
        PluralRule { ops ->
            if (ops.v != 0) {
                PluralCategory.OTHER
            } else {
                val mod10 = ops.i % 10
                val mod100 = ops.i % 100
                when {
                    mod10 == 1L && mod100 != 11L -> PluralCategory.ONE
                    mod10 in 2..4 && mod100 !in 12..14 -> PluralCategory.FEW
                    mod10 == 0L || mod10 in 5..9 || mod100 in 11..14 -> PluralCategory.MANY
                    else -> PluralCategory.OTHER
                }
            }
        }

    // pl: one i=1,v=0; few i%10=2..4 & i%100!=12..14; many rest integers
    private val polish =
        PluralRule { ops ->
            if (ops.v != 0) {
                PluralCategory.OTHER
            } else {
                val mod10 = ops.i % 10
                val mod100 = ops.i % 100
                when {
                    ops.i == 1L -> PluralCategory.ONE
                    mod10 in 2..4 && mod100 !in 12..14 -> PluralCategory.FEW
                    ops.i != 1L && (mod10 in 0..1 || mod10 in 5..9 || mod100 in 12..14) ->
                        PluralCategory.MANY
                    else -> PluralCategory.OTHER
                }
            }
        }

    // cs, sk: one i=1; few i=2..4; many v!=0
    private val czechSlovak =
        PluralRule { ops ->
            when {
                ops.i == 1L && ops.v == 0 -> PluralCategory.ONE
                ops.i in 2..4 && ops.v == 0 -> PluralCategory.FEW
                ops.v != 0 -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // ar: zero/one/two/few/many/other, the full six-way split
    private val arabic =
        PluralRule { ops ->
            val mod100 = ops.n % 100.0
            when {
                ops.n == 0.0 -> PluralCategory.ZERO
                ops.n == 1.0 -> PluralCategory.ONE
                ops.n == 2.0 -> PluralCategory.TWO
                mod100 in 3.0..10.0 && ops.v == 0 -> PluralCategory.FEW
                mod100 in 11.0..99.0 && ops.v == 0 -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // ro, mo: one i=1,v=0; few v!=0 or n=0 or n%100=1..19
    private val romanian =
        PluralRule { ops ->
            when {
                ops.i == 1L && ops.v == 0 -> PluralCategory.ONE
                ops.v != 0 || ops.n == 0.0 || (ops.n % 100.0) in 1.0..19.0 -> PluralCategory.FEW
                else -> PluralCategory.OTHER
            }
        }

    // lt: one n%10=1 & n%100!=11..19; few n%10=2..9 & n%100!=11..19; many v!=0
    private val lithuanian =
        PluralRule { ops ->
            val mod10 = ops.i % 10
            val mod100 = ops.i % 100
            when {
                ops.v != 0 -> PluralCategory.MANY
                mod10 == 1L && mod100 !in 11..19 -> PluralCategory.ONE
                mod10 in 2..9 && mod100 !in 11..19 -> PluralCategory.FEW
                else -> PluralCategory.OTHER
            }
        }

    // lv: zero n%10=0 or n%100=11..19; one n%10=1 & n%100!=11 (v rules simplified)
    private val latvian =
        PluralRule { ops ->
            val mod10 = ops.i % 10
            val mod100 = ops.i % 100
            when {
                ops.v == 0 && (mod10 == 0L || mod100 in 11..19) -> PluralCategory.ZERO
                mod10 == 1L && mod100 != 11L -> PluralCategory.ONE
                else -> PluralCategory.OTHER
            }
        }

    // sl: one v=0 & i%100=1; two v=0 & i%100=2; few v=0 & i%100=3..4 or v!=0
    private val slovenian =
        PluralRule { ops ->
            val mod100 = ops.i % 100
            when {
                ops.v == 0 && mod100 == 1L -> PluralCategory.ONE
                ops.v == 0 && mod100 == 2L -> PluralCategory.TWO
                (ops.v == 0 && mod100 in 3..4) || ops.v != 0 -> PluralCategory.FEW
                else -> PluralCategory.OTHER
            }
        }

    // ga: one n=1; two n=2; few n=3..6; many n=7..10
    private val irish =
        PluralRule { ops ->
            when {
                ops.n == 1.0 -> PluralCategory.ONE
                ops.n == 2.0 -> PluralCategory.TWO
                ops.n in 3.0..6.0 && ops.v == 0 -> PluralCategory.FEW
                ops.n in 7.0..10.0 && ops.v == 0 -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // cy: zero n=0; one n=1; two n=2; few n=3; many n=6
    private val welsh =
        PluralRule { ops ->
            when (ops.n) {
                0.0 -> PluralCategory.ZERO
                1.0 -> PluralCategory.ONE
                2.0 -> PluralCategory.TWO
                3.0 -> PluralCategory.FEW
                6.0 -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // he: one i=1,v=0; two i=2,v=0; many v=0 & n!=0..10 & n%10=0
    private val hebrew =
        PluralRule { ops ->
            when {
                ops.i == 1L && ops.v == 0 -> PluralCategory.ONE
                ops.i == 2L && ops.v == 0 -> PluralCategory.TWO
                ops.v == 0 && ops.n > 10.0 && ops.i % 10L == 0L -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // hi, bn, gu, kn, pa, zu: one i=0 or n=1
    private val hindiLike = oneOther { it.i == 0L || it.n == 1.0 }

    // fil, tl: one v=0 & i=1,2,3 or i%10 != 4,6,9 (simplified CLDR)
    private val filipino =
        PluralRule { ops ->
            val mod10 = ops.i % 10
            when {
                ops.v == 0 && (ops.i in 1..3 || mod10 !in setOf(4L, 6L, 9L)) && ops.i != 0L ->
                    PluralCategory.ONE
                ops.v != 0 && ops.f % 10L !in setOf(4L, 6L, 9L) -> PluralCategory.ONE
                else -> PluralCategory.OTHER
            }
        }

    // da: one n=1 or t!=0 & i=0,1
    private val danish = oneOther { it.n == 1.0 || (it.t != 0L && it.i in 0..1) }

    // is: one t=0 & i%10=1 & i%100!=11, or t%10=1 & t%100!=11
    private val icelandic =
        oneOther { ops ->
            (ops.t == 0L && ops.i % 10 == 1L && ops.i % 100 != 11L) ||
                (ops.t % 10 == 1L && ops.t % 100 != 11L)
        }

    // mk: one v=0 & i%10=1 & i%100!=11
    private val macedonian =
        oneOther {
            it.v == 0 && it.i % 10 == 1L && it.i % 100 != 11L
        }

    // mt: one n=1; few n=0 or n%100=2..10; many n%100=11..19
    private val maltese =
        PluralRule { ops ->
            val mod100 = ops.n % 100.0
            when {
                ops.n == 1.0 -> PluralCategory.ONE
                ops.n == 0.0 || (ops.v == 0 && mod100 in 2.0..10.0) -> PluralCategory.FEW
                ops.v == 0 && mod100 in 11.0..19.0 -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // br: one n%10=1 & n%100!=11,71,91; two n%10=2 & ...; few n%10 in 3,4,9 ...
    private val breton =
        PluralRule { ops ->
            val mod10 = ops.i % 10
            val mod100 = ops.i % 100
            when {
                ops.v != 0 -> PluralCategory.OTHER
                mod10 == 1L && mod100 !in setOf(11L, 71L, 91L) -> PluralCategory.ONE
                mod10 == 2L && mod100 !in setOf(12L, 72L, 92L) -> PluralCategory.TWO
                mod10 in setOf(3L, 4L, 9L) &&
                    mod100 !in 10..19 &&
                    mod100 !in 70..79 &&
                    mod100 !in 90..99 -> PluralCategory.FEW
                ops.i != 0L && ops.i % 1_000_000L == 0L -> PluralCategory.MANY
                else -> PluralCategory.OTHER
            }
        }

    // gd: one n=1,11; two n=2,12; few n=3..10,13..19
    private val scottishGaelic =
        PluralRule { ops ->
            when {
                ops.n == 1.0 || ops.n == 11.0 -> PluralCategory.ONE
                ops.n == 2.0 || ops.n == 12.0 -> PluralCategory.TWO
                (ops.n in 3.0..10.0 || ops.n in 13.0..19.0) && ops.v == 0 -> PluralCategory.FEW
                else -> PluralCategory.OTHER
            }
        }

    private val CARDINAL: Map<String, PluralRule> =
        buildMap {
            // No plural distinction.
            for (lang in listOf(
                "ja",
                "zh",
                "ko",
                "th",
                "vi",
                "id",
                "ms",
                "my",
                "km",
                "lo",
                "bo",
                "dz",
                "jv",
                "su",
                "yo",
                "ig",
                "ha",
                "wo",
                "bm",
                "ee",
                "sg",
                "to",
                "sm",
                "mi",
            )) {
                put(lang, otherOnly)
            }
            // one: n = 1
            for (lang in listOf(
                "de",
                "nl",
                "sv",
                "fi",
                "et",
                "nb",
                "nn",
                "no",
                "fo",
                "fy",
                "af",
                "lb",
                "bg",
                "el",
                "hu",
                "tr",
                "az",
                "kk",
                "ky",
                "uz",
                "tk",
                "ug",
                "mn",
                "ne",
                "si",
                "ta",
                "te",
                "ml",
                "mr",
                "or",
                "as",
                "ps",
                "ku",
                "ckb",
                "ur",
                "sw",
                "am",
                "ti",
                "om",
                "so",
                "rw",
                "lg",
                "ak",
                "ln",
                "mg",
                "ny",
                "sn",
                "st",
                "tn",
                "xh",
                "zu",
                "eo",
                "ia",
                "vo",
                "chr",
                "haw",
            )) {
                put(lang, oneEqualsOne)
            }
            put("en", oneOther { it.i == 1L && it.v == 0 })
            // one: i = 1 and v = 0 (+ many for millions)
            for (lang in listOf("es", "it", "ca", "gl", "eu", "ast", "an", "sc", "vec", "lld")) {
                put(lang, oneIntegerOne)
            }
            // one: i = 0,1 (+ many for millions)
            for (lang in listOf("fr", "pt", "fa", "kab", "hy", "ast")) put(lang, frenchLike)
            put("ast", oneIntegerOne)
            // Slavic families.
            for (lang in listOf("ru", "uk", "be", "hr", "sr", "bs", "sh")) put(lang, eastSlavic)
            put("pl", polish)
            for (lang in listOf("cs", "sk")) put(lang, czechSlovak)
            put("sl", slovenian)
            put("mk", macedonian)
            // Others with their own shape.
            put("ar", arabic)
            put("ro", romanian)
            put("mo", romanian)
            put("lt", lithuanian)
            put("lv", latvian)
            put("ga", irish)
            put("cy", welsh)
            put("he", hebrew)
            put("iw", hebrew)
            for (lang in listOf("hi", "bn", "gu", "kn", "pa")) put(lang, hindiLike)
            put("fil", filipino)
            put("tl", filipino)
            put("da", danish)
            put("is", icelandic)
            put("mt", maltese)
            put("br", breton)
            put("gd", scottishGaelic)
            // Sami / dual-ish simplified to one/other for counters.
            for (lang in listOf("se", "smi", "smj", "smn", "sms")) put(lang, oneEqualsOne)
        }

    /** Languages with an explicit cardinal rule in this package, sorted. */
    fun supportedLanguages(): List<String> = CARDINAL.keys.sorted()

    /** True when [language] has an explicit rule (not the fallback). */
    fun supports(language: String): Boolean = language.lowercase() in CARDINAL

    /** The cardinal rule for [language]; `other`-only when unknown. */
    fun cardinalRule(language: String): PluralRule = CARDINAL[language.lowercase()] ?: otherOnly

    /** Cardinal category of [value] in [language]. */
    fun category(
        language: String,
        value: Double,
    ): PluralCategory = cardinalRule(language).category(PluralOperands.fromDouble(value))

    /** Cardinal category of a written number, preserving visible digits. */
    fun category(
        language: String,
        written: String,
    ): PluralCategory = cardinalRule(language).category(PluralOperands.fromString(written))

    /** Cardinal category for a tag's language. */
    fun category(
        tag: LanguageTag,
        value: Double,
    ): PluralCategory = category(tag.language, value)

    /**
     * Every category [language] can produce, discovered by probing a
     * deterministic sample set. Catalog validation uses this to demand
     * exactly the forms a translator must supply — no more, no less.
     */
    fun categoriesFor(language: String): Set<PluralCategory> {
        val found = LinkedHashSet<PluralCategory>()
        val probes =
            listOf(
                "0",
                "0.5",
                "1",
                "1.0",
                "1.5",
                "2",
                "2.5",
                "3",
                "4",
                "5",
                "6",
                "7",
                "8",
                "9",
                "10",
                "11",
                "12",
                "14",
                "15",
                "19",
                "20",
                "21",
                "22",
                "25",
                "31",
                "32",
                "41",
                "42",
                "51",
                "62",
                "71",
                "72",
                "91",
                "92",
                "100",
                "101",
                "102",
                "103",
                "111",
                "112",
                "122",
                "1000",
                // Note: the exact-million `many` of es/fr/it is intentionally
                // not probed here; demanding that branch from every catalog
                // would be noise. It stays available when authors write it.
            )
        for (probe in probes) found += category(language, probe)
        found += PluralCategory.OTHER
        return found
    }

    /**
     * Example values per category for [language], for translator UI:
     * `few -> [2, 3, 4]` in Russian. Deterministic probe order.
     */
    fun examplesFor(
        language: String,
        maxPerCategory: Int = 3,
    ): Map<PluralCategory, List<String>> {
        val examples = LinkedHashMap<PluralCategory, MutableList<String>>()
        val probes =
            (0..130).map { it.toString() } +
                listOf("0.5", "1.5", "2.5", "1000", "1000000")
        for (probe in probes) {
            val category = category(language, probe)
            val list = examples.getOrPut(category) { mutableListOf() }
            if (list.size < maxPerCategory) list += probe
        }
        return examples
    }

    // ---- Ordinals -------------------------------------------------------

    private val ORDINAL: Map<String, PluralRule> =
        buildMap {
            // en: one n%10=1 & n%100!=11; two n%10=2 & n%100!=12;
            //     few n%10=3 & n%100!=13
            put(
                "en",
                PluralRule { ops ->
                    val mod10 = ops.i % 10
                    val mod100 = ops.i % 100
                    when {
                        mod10 == 1L && mod100 != 11L -> PluralCategory.ONE
                        mod10 == 2L && mod100 != 12L -> PluralCategory.TWO
                        mod10 == 3L && mod100 != 13L -> PluralCategory.FEW
                        else -> PluralCategory.OTHER
                    }
                },
            )
            // fr, it, ca, gl: one n=1
            for (lang in listOf("fr", "it", "ca", "gl", "hu", "ro", "mo")) {
                put(lang, oneOther { it.n == 1.0 })
            }
            // es, pt, de, nl, ja, ko, zh, ru, ...: other only (suffix is fixed)
            // uk: few n%10=3 & n%100!=13
            put(
                "uk",
                PluralRule { ops ->
                    if (ops.i % 10 == 3L && ops.i % 100 != 13L) {
                        PluralCategory.FEW
                    } else {
                        PluralCategory.OTHER
                    }
                },
            )
            // be: few n%10=2,3 & n%100!=12,13
            put(
                "be",
                PluralRule { ops ->
                    if (ops.i % 10 in 2..3 && ops.i % 100 !in 12..13) {
                        PluralCategory.FEW
                    } else {
                        PluralCategory.OTHER
                    }
                },
            )
            // sv: one n%10=1,2 & n%100!=11,12
            put(
                "sv",
                PluralRule { ops ->
                    if (ops.i % 10 in 1..2 && ops.i % 100 !in 11..12) {
                        PluralCategory.ONE
                    } else {
                        PluralCategory.OTHER
                    }
                },
            )
            // ga: one n=1
            put("ga", oneOther { it.n == 1.0 })
            // cy: zero n=0,7,8,9; one n=1; two n=2; few n=3,4; many n=5,6
            put(
                "cy",
                PluralRule { ops ->
                    when (ops.i) {
                        0L, 7L, 8L, 9L -> PluralCategory.ZERO
                        1L -> PluralCategory.ONE
                        2L -> PluralCategory.TWO
                        3L, 4L -> PluralCategory.FEW
                        5L, 6L -> PluralCategory.MANY
                        else -> PluralCategory.OTHER
                    }
                },
            )
            // mk: one i%10=1 & i%100!=11; two i%10=2 & i%100!=12;
            //     many i%10=7,8 & i%100!=17,18
            put(
                "mk",
                PluralRule { ops ->
                    val mod10 = ops.i % 10
                    val mod100 = ops.i % 100
                    when {
                        mod10 == 1L && mod100 != 11L -> PluralCategory.ONE
                        mod10 == 2L && mod100 != 12L -> PluralCategory.TWO
                        mod10 in 7..8 && mod100 !in 17..18 -> PluralCategory.MANY
                        else -> PluralCategory.OTHER
                    }
                },
            )
            // fil/tl ordinal: one n=1
            put("fil", oneOther { it.n == 1.0 })
            put("tl", oneOther { it.n == 1.0 })
            // mr: one n=1; two n=2,3; few n=4
            put(
                "mr",
                PluralRule { ops ->
                    when (ops.n) {
                        1.0 -> PluralCategory.ONE
                        2.0, 3.0 -> PluralCategory.TWO
                        4.0 -> PluralCategory.FEW
                        else -> PluralCategory.OTHER
                    }
                },
            )
            // hi, bn, gu, pa, kn, or, as, te: one n=1; two n=2,3; few n=4,6...
            for (lang in listOf("hi", "bn", "gu", "pa", "kn", "or", "as")) {
                put(
                    lang,
                    PluralRule { ops ->
                        when (ops.n) {
                            1.0 -> PluralCategory.ONE
                            2.0, 3.0 -> PluralCategory.TWO
                            4.0 -> PluralCategory.FEW
                            6.0 -> PluralCategory.MANY
                            else -> PluralCategory.OTHER
                        }
                    },
                )
            }
        }

    /** Ordinal category of [value] in [language] (`1st/2nd/3rd/4th`). */
    fun ordinalCategory(
        language: String,
        value: Long,
    ): PluralCategory {
        val rule = ORDINAL[language.lowercase()] ?: return PluralCategory.OTHER
        return rule.category(PluralOperands.fromLong(value))
    }

    /** Languages with an explicit ordinal rule, sorted. */
    fun ordinalLanguages(): List<String> = ORDINAL.keys.sorted()
}

/**
 * Grammatical gender as used by `select` messages and agreement checks.
 * Not every language marks all of these; catalogs only use the values
 * their language needs.
 */
enum class GrammaticalGender {
    MASCULINE,
    FEMININE,
    NEUTER,
    COMMON,
    ANIMATE,
    INANIMATE,
    OTHER,
    ;

    /** Select keyword, e.g. `feminine`. */
    val keyword: String get() = name.lowercase()

    companion object {
        /** Parses a keyword, defaulting to [OTHER] for unknown values. */
        fun fromKeyword(keyword: String): GrammaticalGender = entries.firstOrNull { it.keyword == keyword.lowercase() } ?: OTHER
    }
}

/**
 * Gender agreement helper: pick the form of a word (article, adjective,
 * participle) for a gender, falling back to [GrammaticalGender.OTHER],
 * then to any declared form, so a missing form degrades instead of
 * crashing a render.
 */
class GenderForms(
    private val forms: Map<GrammaticalGender, String>,
) {
    init {
        require(forms.isNotEmpty()) { "gender forms must not be empty" }
    }

    /** The form for [gender] with documented fallbacks. */
    fun form(gender: GrammaticalGender): String =
        forms[gender]
            ?: forms[GrammaticalGender.OTHER]
            ?: forms[GrammaticalGender.COMMON]
            ?: forms.values.first()

    /** Genders with an explicit form. */
    fun declared(): Set<GrammaticalGender> = forms.keys

    /** True when [gender] has its own form (no fallback needed). */
    fun has(gender: GrammaticalGender): Boolean = gender in forms

    companion object {
        /** Spanish definite article: el / la / lo. */
        val ES_ARTICLE =
            GenderForms(
                mapOf(
                    GrammaticalGender.MASCULINE to "el",
                    GrammaticalGender.FEMININE to "la",
                    GrammaticalGender.NEUTER to "lo",
                ),
            )

        /** Spanish indefinite article: un / una. */
        val ES_INDEFINITE =
            GenderForms(
                mapOf(
                    GrammaticalGender.MASCULINE to "un",
                    GrammaticalGender.FEMININE to "una",
                ),
            )

        /** Portuguese definite article: o / a. */
        val PT_ARTICLE =
            GenderForms(
                mapOf(
                    GrammaticalGender.MASCULINE to "o",
                    GrammaticalGender.FEMININE to "a",
                ),
            )

        /** French definite article: le / la. */
        val FR_ARTICLE =
            GenderForms(
                mapOf(
                    GrammaticalGender.MASCULINE to "le",
                    GrammaticalGender.FEMININE to "la",
                ),
            )

        /** German definite article: der / die / das. */
        val DE_ARTICLE =
            GenderForms(
                mapOf(
                    GrammaticalGender.MASCULINE to "der",
                    GrammaticalGender.FEMININE to "die",
                    GrammaticalGender.NEUTER to "das",
                ),
            )

        /** Italian definite article: il / la. */
        val IT_ARTICLE =
            GenderForms(
                mapOf(
                    GrammaticalGender.MASCULINE to "il",
                    GrammaticalGender.FEMININE to "la",
                ),
            )
    }
}
