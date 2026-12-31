package com.rotalex.videostudio.core.engine.i18n

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Translation memory, glossary enforcement and translation QA.
 *
 * Fuzzy matching blends character edit distance with token overlap and
 * penalises number/placeholder differences, because a 95% match with a
 * different number is a defect, not leverage. Everything is
 * deterministic: same memory + same query = same ranking.
 */

/** Edit-distance and similarity primitives. */
object TextSimilarity {
    /** Levenshtein distance, O(n*m) time, O(m) memory. */
    fun levenshtein(
        a: String,
        b: String,
    ): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] =
                    min(
                        min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost,
                    )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    /** Damerau-Levenshtein (adjacent transposition costs 1). */
    fun damerauLevenshtein(
        a: String,
        b: String,
    ): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                d[i][j] =
                    min(
                        min(d[i - 1][j] + 1, d[i][j - 1] + 1),
                        d[i - 1][j - 1] + cost,
                    )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    d[i][j] = min(d[i][j], d[i - 2][j - 2] + 1)
                }
            }
        }
        return d[n][m]
    }

    /** Longest common subsequence length (for diff-style scoring). */
    fun longestCommonSubsequence(
        a: String,
        b: String,
    ): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var previous = IntArray(b.length + 1)
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                current[j] =
                    if (a[i - 1] == b[j - 1]) {
                        previous[j - 1] + 1
                    } else {
                        max(previous[j], current[j - 1])
                    }
            }
            val swap = previous
            previous = current
            current = swap
            current.fill(0)
        }
        return previous[b.length]
    }

    /** Normalised similarity 0.0..1.0 from edit distance. */
    fun editSimilarity(
        a: String,
        b: String,
    ): Double {
        val maxLength = max(a.length, b.length)
        if (maxLength == 0) return 1.0
        return 1.0 - levenshtein(a, b).toDouble() / maxLength
    }

    /** Sørensen-Dice coefficient over token multisets. */
    fun tokenDice(
        a: String,
        b: String,
    ): Double {
        val tokensA = tokenize(a)
        val tokensB = tokenize(b)
        if (tokensA.isEmpty() && tokensB.isEmpty()) return 1.0
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0.0
        val countsB = tokensB.groupingBy { it }.eachCount().toMutableMap()
        var overlap = 0
        for (token in tokensA) {
            val available = countsB[token] ?: 0
            if (available > 0) {
                overlap++
                countsB[token] = available - 1
            }
        }
        return 2.0 * overlap / (tokensA.size + tokensB.size)
    }

    /** Jaccard similarity over token sets. */
    fun tokenJaccard(
        a: String,
        b: String,
    ): Double {
        val setA = tokenize(a).toSet()
        val setB = tokenize(b).toSet()
        if (setA.isEmpty() && setB.isEmpty()) return 1.0
        val union = setA union setB
        if (union.isEmpty()) return 1.0
        return (setA intersect setB).size.toDouble() / union.size
    }

    /** Lowercase word tokens, punctuation dropped. */
    fun tokenize(text: String): List<String> = TextMetrics.words(text.lowercase())

    /** Numbers appearing in [text], in order, as written. */
    fun numbersIn(text: String): List<String> = Regex("""\d+(?:[.,]\d+)?""").findAll(text).map { it.value }.toList()

    /** `{placeholder}` names appearing in [text]. */
    fun placeholdersIn(text: String): Set<String> =
        Regex("""\{([A-Za-z0-9_.]+)""")
            .findAll(text)
            .map { it.groupValues[1] }
            .toSet()

    /** Markup tag names appearing in [text]. */
    fun tagsIn(text: String): List<String> = SubtitleMarkup.tagsIn(text)

    /**
     * Blended fuzzy score 0.0..1.0 for translation memory: edit
     * similarity and token Dice, penalised when numbers or placeholders
     * differ. Case and punctuation differences are forgiven partially
     * by comparing normalised forms too and taking the best.
     */
    fun fuzzyScore(
        query: String,
        candidate: String,
    ): Double {
        if (query == candidate) return 1.0
        val normalizedQuery = normalize(query)
        val normalizedCandidate = normalize(candidate)
        if (normalizedQuery == normalizedCandidate) return 0.99
        val edit = editSimilarity(normalizedQuery, normalizedCandidate)
        val dice = tokenDice(normalizedQuery, normalizedCandidate)
        var score = 0.55 * edit + 0.45 * dice
        if (numbersIn(query) != numbersIn(candidate)) score -= 0.15
        if (placeholdersIn(query) != placeholdersIn(candidate)) score -= 0.15
        if (tagsIn(query) != tagsIn(candidate)) score -= 0.05
        return score.coerceIn(0.0, 1.0)
    }

    /** Lowercase, punctuation-light, whitespace-collapsed form. */
    fun normalize(text: String): String =
        TextMetrics.collapseWhitespace(
            text.lowercase().replace(Regex("""[^\p{L}\p{N}\s{}]"""), " "),
        )
}

/** One translation-memory unit. */
data class TmUnit(
    val source: String,
    val target: String,
    val sourceLocale: LanguageTag,
    val targetLocale: LanguageTag,
    val context: String? = null,
    /** 0..100 human quality score when known. */
    val quality: Int? = null,
    /** Origin: project, import file, translator id... */
    val origin: String? = null,
) {
    init {
        require(source.isNotBlank() && target.isNotBlank()) {
            "TM unit source and target must not be blank"
        }
        if (quality != null) require(quality in 0..100) { "quality out of range" }
    }
}

/** A fuzzy match with its score and leverage band. */
data class TmMatch(
    val unit: TmUnit,
    val score: Double,
) {
    /** Leverage band label used in localization costing. */
    val band: String
        get() =
            when {
                score >= 0.999 -> "100"
                score >= 0.95 -> "95-99"
                score >= 0.85 -> "85-94"
                score >= 0.75 -> "75-84"
                score >= 0.50 -> "50-74"
                else -> "0-49"
            }

    /** True when the match can be applied without human review. */
    val isExact: Boolean get() = score >= 0.999
}

/**
 * In-memory translation memory for one language pair direction per
 * query. Units for other pairs are stored but never returned for a
 * mismatched query.
 */
class TranslationMemory(
    units: List<TmUnit> = emptyList(),
) {
    private val units: MutableList<TmUnit> = units.toMutableList()

    /** Number of stored units. */
    val size: Int get() = units.size

    /** All units, insertion order. */
    fun all(): List<TmUnit> = units.toList()

    /** Adds a unit; an identical source+pair replaces the old target. */
    fun add(unit: TmUnit) {
        val existing =
            units.indexOfFirst {
                it.source == unit.source &&
                    it.sourceLocale == unit.sourceLocale &&
                    it.targetLocale == unit.targetLocale
            }
        if (existing >= 0) units[existing] = unit else units += unit
    }

    /** Adds many units. */
    fun addAll(newUnits: Iterable<TmUnit>) {
        for (unit in newUnits) add(unit)
    }

    /** Exact source match for the pair, or null. */
    fun exact(
        source: String,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
    ): TmUnit? =
        units.firstOrNull {
            it.source == source &&
                it.sourceLocale.sameLanguageAs(sourceLocale) &&
                it.targetLocale.sameLanguageAs(targetLocale)
        }

    /**
     * Best fuzzy matches for [source], score >= [minScore], at most
     * [limit], best first; ties keep insertion order.
     */
    fun search(
        source: String,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
        minScore: Double = 0.5,
        limit: Int = 5,
    ): List<TmMatch> {
        require(minScore in 0.0..1.0) { "minScore out of range" }
        require(limit >= 1) { "limit must be >= 1" }
        return units
            .filter {
                it.sourceLocale.sameLanguageAs(sourceLocale) &&
                    it.targetLocale.sameLanguageAs(targetLocale)
            }.mapIndexed { index, unit ->
                Triple(unit, TextSimilarity.fuzzyScore(source, unit.source), index)
            }.filter { it.second >= minScore }
            .sortedWith(
                compareByDescending<Triple<TmUnit, Double, Int>> { it.second }
                    .thenBy { it.third },
            ).take(limit)
            .map { TmMatch(it.first, it.second) }
    }

    /**
     * Leverage report for a batch of source segments: how many fall in
     * each band, which is how translation cost is estimated.
     */
    fun leverage(
        sources: List<String>,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
    ): Map<String, Int> {
        val bands =
            linkedMapOf(
                "100" to 0,
                "95-99" to 0,
                "85-94" to 0,
                "75-84" to 0,
                "50-74" to 0,
                "0-49" to 0,
            )
        for (source in sources) {
            val best =
                search(source, sourceLocale, targetLocale, minScore = 0.0, limit = 1)
                    .firstOrNull()
            val band = best?.band ?: "0-49"
            bands[band] = bands.getValue(band) + 1
        }
        return bands
    }

    /** Units for one pair. */
    fun forPair(
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
    ): List<TmUnit> =
        units.filter {
            it.sourceLocale.sameLanguageAs(sourceLocale) &&
                it.targetLocale.sameLanguageAs(targetLocale)
        }

    /** Language pairs present, as `es->en` strings, sorted. */
    fun pairs(): List<String> =
        units
            .map { "${it.sourceLocale.language}->${it.targetLocale.language}" }
            .distinct()
            .sorted()

    /** Merges [other] into a new memory; this memory's units win ties. */
    fun merge(other: TranslationMemory): TranslationMemory {
        val merged = TranslationMemory(units)
        for (unit in other.units) {
            if (merged.exact(unit.source, unit.sourceLocale, unit.targetLocale) == null) {
                merged.add(unit)
            }
        }
        return merged
    }

    /**
     * TMX 1.4 subset export: one `<tu>` per unit, `xml:lang` variants.
     * Deterministic ordering (insertion order).
     */
    fun toTmx(): String {
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<tmx version=\"1.4\">\n")
        out
            .append("  <header creationtool=\"video-studio\" segtype=\"sentence\" ")
            .append("adminlang=\"en\" srclang=\"*all*\" datatype=\"PlainText\"/>\n")
        out.append("  <body>\n")
        for (unit in units) {
            out.append("    <tu")
            if (unit.context != null) {
                out.append(" tuid=\"").append(VoiceScript.escapeXml(unit.context)).append('"')
            }
            out.append(">\n")
            out
                .append("      <tuv xml:lang=\"")
                .append(unit.sourceLocale)
                .append("\"><seg>")
                .append(VoiceScript.escapeXml(unit.source))
                .append("</seg></tuv>\n")
            out
                .append("      <tuv xml:lang=\"")
                .append(unit.targetLocale)
                .append("\"><seg>")
                .append(VoiceScript.escapeXml(unit.target))
                .append("</seg></tuv>\n")
            out.append("    </tu>\n")
        }
        out.append("  </body>\n</tmx>")
        return out.toString()
    }

    companion object {
        /**
         * Parses the TMX subset [toTmx] emits (plus common variants:
         * `lang` instead of `xml:lang`, extra props ignored). Units with
         * fewer than two variants are skipped.
         */
        fun fromTmx(tmx: String): TranslationMemory {
            val memory = TranslationMemory()
            val tuPattern = Regex("""<tu[^>]*>(.*?)</tu>""", RegexOption.DOT_MATCHES_ALL)
            val tuvPattern =
                Regex(
                    """<tuv[^>]*(?:xml:lang|lang)="([^"]+)"[^>]*>\s*<seg>(.*?)</seg>""",
                    RegexOption.DOT_MATCHES_ALL,
                )
            for (tu in tuPattern.findAll(tmx)) {
                val variants =
                    tuvPattern
                        .findAll(tu.groupValues[1])
                        .map { tuv ->
                            LanguageTag.parseOrNull(tuv.groupValues[1]) to
                                unescapeXml(tuv.groupValues[2].trim())
                        }.filter { it.first != null }
                        .toList()
                if (variants.size < 2) continue
                val (sourceLocale, source) = variants[0]
                for ((targetLocale, target) in variants.drop(1)) {
                    if (source.isNotBlank() && target.isNotBlank()) {
                        memory.add(
                            TmUnit(
                                source = source,
                                target = target,
                                sourceLocale = sourceLocale!!,
                                targetLocale = targetLocale!!,
                            ),
                        )
                    }
                }
            }
            return memory
        }

        private fun unescapeXml(text: String): String =
            text
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&")
    }
}

/** One glossary term: approved translation plus forbidden variants. */
data class GlossaryTerm(
    val sourceTerm: String,
    val approvedTarget: String,
    val forbiddenTargets: List<String> = emptyList(),
    /** Part of speech / note for translators. */
    val note: String? = null,
    /** When true, the approved target must appear verbatim (brands). */
    val caseSensitive: Boolean = false,
) {
    init {
        require(sourceTerm.isNotBlank() && approvedTarget.isNotBlank()) {
            "glossary terms must not be blank"
        }
    }
}

/** A glossary violation in one segment pair. */
data class GlossaryViolation(
    val term: GlossaryTerm,
    val code: String,
    val detail: String,
)

/** Glossary for one language pair, with segment checking. */
class Glossary(
    val sourceLocale: LanguageTag,
    val targetLocale: LanguageTag,
    terms: List<GlossaryTerm> = emptyList(),
) {
    private val terms: MutableList<GlossaryTerm> = terms.toMutableList()

    val size: Int get() = terms.size

    fun all(): List<GlossaryTerm> = terms.toList()

    fun add(term: GlossaryTerm) {
        val existing =
            terms.indexOfFirst {
                it.sourceTerm.equals(term.sourceTerm, ignoreCase = true)
            }
        if (existing >= 0) terms[existing] = term else terms += term
    }

    /** Term for a source word/phrase, case-insensitive. */
    fun lookup(sourceTerm: String): GlossaryTerm? = terms.firstOrNull { it.sourceTerm.equals(sourceTerm, ignoreCase = true) }

    private fun containsTerm(
        text: String,
        term: String,
        caseSensitive: Boolean,
    ): Boolean {
        val pattern =
            Regex(
                """(?<![\p{L}\p{N}])${Regex.escape(term)}(?![\p{L}\p{N}])""",
                if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE),
            )
        return pattern.containsMatchIn(text)
    }

    /**
     * Checks one source/target pair: approved translation present when
     * the source term appears, forbidden variants absent everywhere.
     */
    fun check(
        source: String,
        target: String,
    ): List<GlossaryViolation> {
        val violations = mutableListOf<GlossaryViolation>()
        for (term in terms) {
            for (forbidden in term.forbiddenTargets) {
                if (containsTerm(target, forbidden, term.caseSensitive)) {
                    violations +=
                        GlossaryViolation(
                            term,
                            "forbidden-term",
                            "forbidden translation '$forbidden' for '${term.sourceTerm}'",
                        )
                }
            }
            if (containsTerm(source, term.sourceTerm, caseSensitive = false) &&
                !containsTerm(target, term.approvedTarget, term.caseSensitive)
            ) {
                violations +=
                    GlossaryViolation(
                        term,
                        "approved-term-missing",
                        "'${term.sourceTerm}' should be '${term.approvedTarget}'",
                    )
            }
        }
        return violations
    }

    /** Terms whose source form appears in [source] (translator hints). */
    fun applicableTerms(source: String): List<GlossaryTerm> = terms.filter { containsTerm(source, it.sourceTerm, caseSensitive = false) }

    /**
     * Applies approved translations to a draft target by replacing
     * forbidden variants. Only exact forbidden strings are replaced;
     * grammar around them is the translator's job.
     */
    fun enforce(target: String): String {
        var result = target
        for (term in terms) {
            for (forbidden in term.forbiddenTargets) {
                result =
                    result.replace(
                        Regex(
                            """(?<![\p{L}\p{N}])${Regex.escape(forbidden)}(?![\p{L}\p{N}])""",
                            if (term.caseSensitive) {
                                emptySet()
                            } else {
                                setOf(RegexOption.IGNORE_CASE)
                            },
                        ),
                        term.approvedTarget,
                    )
            }
        }
        return result
    }

    /** TSV export: source, approved, forbidden (`|`-joined), note. */
    fun toTsv(): String =
        terms.joinToString("\n") { term ->
            listOf(
                term.sourceTerm,
                term.approvedTarget,
                term.forbiddenTargets.joinToString("|"),
                term.note ?: "",
            ).joinToString("\t")
        }

    companion object {
        /** Parses the TSV shape [toTsv] emits; `#` lines are comments. */
        fun fromTsv(
            tsv: String,
            sourceLocale: LanguageTag,
            targetLocale: LanguageTag,
        ): Glossary {
            val glossary = Glossary(sourceLocale, targetLocale)
            for (line in tsv.lines()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val fields = line.split('\t')
                if (fields.size < 2) continue
                glossary.add(
                    GlossaryTerm(
                        sourceTerm = fields[0].trim(),
                        approvedTarget = fields[1].trim(),
                        forbiddenTargets =
                            fields
                                .getOrNull(2)
                                ?.split('|')
                                ?.map { it.trim() }
                                ?.filter { it.isNotEmpty() } ?: emptyList(),
                        note = fields.getOrNull(3)?.trim()?.ifEmpty { null },
                    ),
                )
            }
            return glossary
        }
    }
}

/** One translation QA finding. */
data class TranslationIssue(
    val code: String,
    val severity: CatalogIssueSeverity,
    val detail: String,
)

/**
 * Segment-pair QA: the checks a localization pipeline runs before a
 * human ever sees the string.
 */
object TranslationQa {
    /**
     * Expected length ratio (target/source) ranges by language pair
     * family. German expands, CJK contracts; outside the range usually
     * means truncation or a copy-paste error.
     */
    fun expectedRatioRange(
        source: LanguageTag,
        target: LanguageTag,
    ): ClosedFloatingPointRange<Double> {
        val sourceScript = scriptFamily(source)
        val targetScript = scriptFamily(target)
        return when {
            sourceScript == targetScript -> 0.6..1.6
            targetScript == "cjk" -> 0.3..0.9
            sourceScript == "cjk" -> 1.2..3.0
            target.language in setOf("de", "nl", "fi", "hu") -> 0.8..1.8
            target.language in setOf("es", "pt", "fr", "it") -> 0.8..1.5
            else -> 0.5..1.8
        }
    }

    private fun scriptFamily(tag: LanguageTag): String =
        when {
            tag.language in setOf("ja", "zh", "ko") -> "cjk"
            tag.isRtl -> "rtl"
            tag.language in setOf("ru", "uk", "bg", "sr", "mk", "be") -> "cyrillic"
            tag.language in setOf("hi", "bn", "ta", "te", "th") -> "indic-thai"
            else -> "latin"
        }

    /** Runs all checks on one pair; [glossary] adds term checks. */
    fun check(
        source: String,
        target: String,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
        glossary: Glossary? = null,
    ): List<TranslationIssue> {
        val issues = mutableListOf<TranslationIssue>()

        fun error(
            code: String,
            detail: String,
        ) {
            issues += TranslationIssue(code, CatalogIssueSeverity.ERROR, detail)
        }

        fun warning(
            code: String,
            detail: String,
        ) {
            issues += TranslationIssue(code, CatalogIssueSeverity.WARNING, detail)
        }

        if (target.isBlank()) {
            error("empty-target", "translation is empty")
            return issues
        }
        if (source.trim() == target.trim() &&
            sourceLocale.language != targetLocale.language &&
            TextMetrics.wordCount(source) > 2
        ) {
            warning("identical-to-source", "target equals source; untranslated?")
        }
        val sourcePlaceholders = TextSimilarity.placeholdersIn(source)
        val targetPlaceholders = TextSimilarity.placeholdersIn(target)
        if (sourcePlaceholders != targetPlaceholders) {
            error(
                "placeholder-mismatch",
                "source $sourcePlaceholders vs target $targetPlaceholders",
            )
        }
        val sourceNumbers = TextSimilarity.numbersIn(source)
        val targetNumbers = TextSimilarity.numbersIn(target)
        if (sourceNumbers != targetNumbers) {
            // Numbers may legitimately reformat (1,000 -> 1.000): compare
            // digit sequences ignoring separators before complaining.
            val sourceDigits = sourceNumbers.map { it.filter { c -> c.isDigit() } }
            val targetDigits = targetNumbers.map { it.filter { c -> c.isDigit() } }
            if (sourceDigits != targetDigits) {
                error(
                    "number-mismatch",
                    "source numbers $sourceNumbers vs target $targetNumbers",
                )
            }
        }
        val sourceTags = TextSimilarity.tagsIn(source)
        val targetTags = TextSimilarity.tagsIn(target)
        if (sourceTags != targetTags) {
            warning("tag-mismatch", "source tags $sourceTags vs target $targetTags")
        }
        val sourceEnd = source.trimEnd().lastOrNull()
        val targetEnd = target.trimEnd().lastOrNull()
        val terminal = setOf('.', '!', '?', '…', ':', ';')
        if (sourceEnd in terminal && targetEnd !in terminal) {
            warning(
                "terminal-punctuation",
                "source ends with '$sourceEnd', target with '$targetEnd'",
            )
        }
        if (source.firstOrNull()?.isUpperCase() == true &&
            target.firstOrNull()?.isLowerCase() == true &&
            targetLocale.language !in setOf("ja", "zh", "ko", "th", "ar", "he")
        ) {
            warning("capitalization", "source starts uppercase, target lowercase")
        }
        if (target.contains("  ")) {
            warning("double-space", "target contains double spaces")
        }
        if (target != target.trim()) {
            warning("edge-whitespace", "target has leading/trailing whitespace")
        }
        val sourceLength = TextMetrics.graphemeCount(source).coerceAtLeast(1)
        val ratio = TextMetrics.graphemeCount(target).toDouble() / sourceLength
        val range = expectedRatioRange(sourceLocale, targetLocale)
        if (sourceLength >= 20 && ratio !in range) {
            warning(
                "length-ratio",
                "target/source ratio %.2f outside %.2f..%.2f".format(
                    ratio,
                    range.start,
                    range.endInclusive,
                ),
            )
        }
        // Repeated word typo: "the the".
        val words = TextMetrics.words(target.lowercase())
        for (index in 1 until words.size) {
            if (words[index] == words[index - 1] && words[index].length > 2) {
                warning("repeated-word", "'${words[index]}' appears twice in a row")
                break
            }
        }
        if (glossary != null) {
            for (violation in glossary.check(source, target)) {
                error(violation.code, violation.detail)
            }
        }
        return issues
    }

    /** Batch check returning issues per segment index. */
    fun checkBatch(
        pairs: List<Pair<String, String>>,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
        glossary: Glossary? = null,
    ): Map<Int, List<TranslationIssue>> =
        pairs
            .mapIndexed { index, (source, target) ->
                index to check(source, target, sourceLocale, targetLocale, glossary)
            }.filter { it.second.isNotEmpty() }
            .toMap()

    /** True when no error-severity issue exists for the pair. */
    fun passes(
        source: String,
        target: String,
        sourceLocale: LanguageTag,
        targetLocale: LanguageTag,
        glossary: Glossary? = null,
    ): Boolean =
        check(source, target, sourceLocale, targetLocale, glossary)
            .none { it.severity == CatalogIssueSeverity.ERROR }

    /** Absolute length difference helper for subtitle fit checks. */
    fun lengthDelta(
        source: String,
        target: String,
    ): Int =
        abs(
            TextMetrics.graphemeCount(target) - TextMetrics.graphemeCount(source),
        )
}
