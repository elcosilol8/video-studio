package com.rotalex.videostudio.core.engine.i18n

/**
 * String catalog: every user-visible string of a video project keyed,
 * translated per locale, resolved with fallback, validated before render.
 *
 * Resolution walks the requested tag's fallback chain, then the catalog
 * default locale's chain. A missing key is a reportable defect, not a
 * crash: [StringCatalog.format] returns the key itself so QA sees it on
 * screen, and [StringCatalog.validate] lists it.
 */

/** One catalog key with its per-locale message patterns. */
data class CatalogEntry(
    val key: String,
    val messages: Map<LanguageTag, String>,
    val description: String? = null,
    /** Where the string appears: overlay, caption, voice, ui... */
    val context: String? = null,
    /** Hard character budget for overlays, when the design imposes one. */
    val maxLength: Int? = null,
) {
    init {
        require(key.isNotBlank()) { "catalog key must not be blank" }
        require(KEY_PATTERN.matches(key)) {
            "catalog key must be dotted lowercase: '$key'"
        }
        if (maxLength != null) require(maxLength > 0) { "maxLength must be positive" }
    }

    /** Locales this entry is translated into. */
    val locales: Set<LanguageTag> get() = messages.keys

    /** Message for exactly [locale], no fallback. */
    fun exact(locale: LanguageTag): String? = messages[locale]

    /**
     * Message resolved through [locale]'s fallback chain; null when no
     * ancestor locale has it.
     */
    fun resolve(locale: LanguageTag): String? {
        for (candidate in locale.fallbackChain()) {
            messages[candidate]?.let { return it }
        }
        return null
    }

    /** The locale that actually supplied [resolve], for diagnostics. */
    fun resolvedLocale(locale: LanguageTag): LanguageTag? = locale.fallbackChain().firstOrNull { it in messages }

    companion object {
        private val KEY_PATTERN = Regex("[a-z0-9]+(\\.[a-z0-9_]+)*")
    }
}

/** Severity of a catalog validation finding. */
enum class CatalogIssueSeverity { ERROR, WARNING }

/** One validation finding, tied to a key and optionally a locale. */
data class CatalogIssue(
    val key: String,
    val locale: LanguageTag?,
    val severity: CatalogIssueSeverity,
    val code: String,
    val detail: String,
)

/** Coverage of one locale: translated / total, plus the missing keys. */
data class LocaleCoverage(
    val locale: LanguageTag,
    val translated: Int,
    val total: Int,
    val missingKeys: List<String>,
) {
    /** 0.0..1.0; an empty catalog counts as fully covered. */
    val fraction: Double get() = if (total == 0) 1.0 else translated.toDouble() / total

    /** Whole percent, rounded down (never claim 100% early). */
    val percent: Int get() = (fraction * 100).toInt()
}

/**
 * An immutable catalog. Build with [Builder] or [fromProperties];
 * combine with [merge] (later catalogs win per key+locale).
 */
class StringCatalog(
    entries: List<CatalogEntry>,
    val defaultLocale: LanguageTag = Locales.ES_AR,
) {
    private val byKey: Map<String, CatalogEntry>

    init {
        val duplicates = entries.groupBy { it.key }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "duplicate catalog keys: $duplicates" }
        byKey = entries.associateBy { it.key }
    }

    /** All keys, sorted. */
    fun keys(): List<String> = byKey.keys.sorted()

    /** Number of entries. */
    val size: Int get() = byKey.size

    /** Entry for [key], or null. */
    fun entry(key: String): CatalogEntry? = byKey[key]

    /** True when [key] exists at all. */
    fun contains(key: String): Boolean = key in byKey

    /** Every locale present anywhere in the catalog, sorted by tag. */
    fun locales(): List<LanguageTag> =
        byKey.values
            .flatMap { it.locales }
            .distinct()
            .sortedBy { it.toString() }

    /**
     * Raw pattern for [key] in [locale]: fallback chain of the request,
     * then of the default locale. Null when the key or every locale is
     * missing.
     */
    fun pattern(
        key: String,
        locale: LanguageTag,
    ): String? {
        val entry = byKey[key] ?: return null
        return entry.resolve(locale) ?: entry.resolve(defaultLocale)
    }

    /** True when [key] resolves in [locale] without default fallback. */
    fun hasTranslation(
        key: String,
        locale: LanguageTag,
    ): Boolean = byKey[key]?.resolve(locale) != null

    /**
     * Formatted string. Missing keys render as the key; missing arguments
     * render as `{name}` (see [MessageFormatter.format]).
     */
    fun format(
        key: String,
        locale: LanguageTag,
        args: Map<String, Any?> = emptyMap(),
    ): String {
        val pattern = pattern(key, locale) ?: return key
        val effectiveLocale = byKey[key]?.resolvedLocale(locale) ?: defaultLocale
        return MessageFormatter.format(pattern, effectiveLocale, args)
    }

    /** Vararg convenience: `format(key, locale, "count" to 3)`. */
    fun format(
        key: String,
        locale: LanguageTag,
        vararg args: Pair<String, Any?>,
    ): String = format(key, locale, args.toMap())

    /** Coverage of [locale] counting fallback-chain hits as translated. */
    fun coverage(locale: LanguageTag): LocaleCoverage {
        val missing = keys().filter { byKey.getValue(it).resolve(locale) == null }
        return LocaleCoverage(
            locale = locale,
            translated = size - missing.size,
            total = size,
            missingKeys = missing,
        )
    }

    /** Coverage for every locale in the catalog plus [extra]. */
    fun coverageReport(extra: List<LanguageTag> = emptyList()): List<LocaleCoverage> =
        (locales() + extra)
            .distinct()
            .map { coverage(it) }
            .sortedBy { it.locale.toString() }

    /**
     * Keys whose translation in [locale] is identical to the default
     * locale's text — usually an untranslated copy, sometimes legit
     * (brand names). Reported as warnings by [validate].
     */
    fun identicalToDefault(locale: LanguageTag): List<String> {
        if (locale == defaultLocale) return emptyList()
        return keys().filter { key ->
            val entry = byKey.getValue(key)
            val translated = entry.resolve(locale)
            val source = entry.resolve(defaultLocale)
            translated != null &&
                source != null &&
                translated == source &&
                entry.resolvedLocale(locale)?.language != defaultLocale.language
        }
    }

    /**
     * Full validation:
     * - every pattern parses;
     * - placeholder sets match the default locale's pattern per key;
     * - plural branches cover the categories the locale can produce;
     * - select branches include `other` (parser) and match default keys;
     * - length budgets ([CatalogEntry.maxLength]) hold for the raw text;
     * - missing translations for [requiredLocales] are errors;
     * - identical-to-default translations are warnings.
     */
    fun validate(requiredLocales: List<LanguageTag> = emptyList()): List<CatalogIssue> {
        val issues = mutableListOf<CatalogIssue>()
        for (entry in byKey.values.sortedBy { it.key }) {
            val sourcePattern = entry.resolve(defaultLocale)
            if (sourcePattern == null) {
                issues +=
                    CatalogIssue(
                        entry.key,
                        defaultLocale,
                        CatalogIssueSeverity.ERROR,
                        "missing-default",
                        "no message in default locale $defaultLocale",
                    )
            }
            val sourcePlaceholders =
                sourcePattern?.let {
                    runCatching { MessageFormatter.placeholders(it) }.getOrNull()
                }
            val sourceSelects =
                sourcePattern?.let {
                    runCatching { MessageFormatter.selectBranches(it) }.getOrNull()
                }
            for ((locale, pattern) in entry.messages.entries.sortedBy { it.key.toString() }) {
                val parsed = runCatching { MessageFormatter.parse(pattern) }
                if (parsed.isFailure) {
                    issues +=
                        CatalogIssue(
                            entry.key,
                            locale,
                            CatalogIssueSeverity.ERROR,
                            "parse-error",
                            parsed.exceptionOrNull()?.message ?: "unparseable",
                        )
                    continue
                }
                if (pattern.isBlank()) {
                    issues +=
                        CatalogIssue(
                            entry.key,
                            locale,
                            CatalogIssueSeverity.ERROR,
                            "blank",
                            "message is blank",
                        )
                }
                if (sourcePlaceholders != null && locale != defaultLocale) {
                    val placeholders = MessageFormatter.placeholders(pattern)
                    if (placeholders != sourcePlaceholders) {
                        issues +=
                            CatalogIssue(
                                entry.key,
                                locale,
                                CatalogIssueSeverity.ERROR,
                                "placeholder-mismatch",
                                "expected $sourcePlaceholders, found $placeholders",
                            )
                    }
                }
                for ((arg, branches) in MessageFormatter.pluralBranches(pattern)) {
                    val needed = PluralRules.categoriesFor(locale.language)
                    val missing = needed - branches
                    if (missing.isNotEmpty()) {
                        issues +=
                            CatalogIssue(
                                entry.key,
                                locale,
                                CatalogIssueSeverity.ERROR,
                                "plural-branches-missing",
                                "argument '$arg' missing branches $missing for ${locale.language}",
                            )
                    }
                    val extra = branches - needed
                    if (extra.isNotEmpty()) {
                        issues +=
                            CatalogIssue(
                                entry.key,
                                locale,
                                CatalogIssueSeverity.WARNING,
                                "plural-branches-extra",
                                "argument '$arg' has unreachable branches $extra for ${locale.language}",
                            )
                    }
                }
                if (sourceSelects != null) {
                    for ((arg, keys) in MessageFormatter.selectBranches(pattern)) {
                        val sourceKeys = sourceSelects[arg]
                        if (sourceKeys != null && keys != sourceKeys) {
                            issues +=
                                CatalogIssue(
                                    entry.key,
                                    locale,
                                    CatalogIssueSeverity.WARNING,
                                    "select-keys-differ",
                                    "argument '$arg' keys $keys vs default $sourceKeys",
                                )
                        }
                    }
                }
                val maxLength = entry.maxLength
                if (maxLength != null) {
                    val visible = visibleLength(pattern)
                    if (visible > maxLength) {
                        issues +=
                            CatalogIssue(
                                entry.key,
                                locale,
                                CatalogIssueSeverity.WARNING,
                                "over-length-budget",
                                "$visible visible chars over budget $maxLength",
                            )
                    }
                }
            }
            for (required in requiredLocales) {
                if (entry.resolve(required) == null) {
                    issues +=
                        CatalogIssue(
                            entry.key,
                            required,
                            CatalogIssueSeverity.ERROR,
                            "missing-translation",
                            "no message resolving for $required",
                        )
                }
            }
        }
        for (locale in locales()) {
            for (key in identicalToDefault(locale)) {
                issues +=
                    CatalogIssue(
                        key,
                        locale,
                        CatalogIssueSeverity.WARNING,
                        "identical-to-default",
                        "same text as $defaultLocale; untranslated?",
                    )
            }
        }
        return issues
    }

    /** True when [validate] reports no errors for [requiredLocales]. */
    fun isValid(requiredLocales: List<LanguageTag> = emptyList()): Boolean =
        validate(requiredLocales).none { it.severity == CatalogIssueSeverity.ERROR }

    /**
     * Length of the longest rendering branch, approximating what a viewer
     * sees: literal text plus a placeholder allowance, longest plural /
     * select branch. Used for overlay budgets.
     */
    fun visibleLength(pattern: String): Int {
        fun lengthOf(nodes: List<MessageNode>): Int =
            nodes.sumOf { node ->
                when (node) {
                    is MessageNode.Text -> TextMetrics.graphemeCount(node.value)
                    is MessageNode.Argument -> 8
                    is MessageNode.NumberArg -> 6
                    is MessageNode.DateArg -> 10
                    MessageNode.Pound -> 4
                    is MessageNode.Plural ->
                        (node.exact.values + node.options.values).maxOfOrNull { lengthOf(it) } ?: 0
                    is MessageNode.Select ->
                        node.options.values.maxOfOrNull { lengthOf(it) } ?: 0
                }
            }
        return runCatching { lengthOf(MessageFormatter.parse(pattern)) }
            .getOrElse { TextMetrics.graphemeCount(pattern) }
    }

    /**
     * Merges [other] over this catalog: per key+locale the other wins,
     * metadata (description/context/budget) prefers the other's when set.
     */
    fun merge(other: StringCatalog): StringCatalog {
        val merged = LinkedHashMap<String, CatalogEntry>()
        for (entry in byKey.values) merged[entry.key] = entry
        for (entry in other.byKey.values) {
            val existing = merged[entry.key]
            merged[entry.key] =
                if (existing == null) {
                    entry
                } else {
                    CatalogEntry(
                        key = entry.key,
                        messages = existing.messages + entry.messages,
                        description = entry.description ?: existing.description,
                        context = entry.context ?: existing.context,
                        maxLength = entry.maxLength ?: existing.maxLength,
                    )
                }
        }
        return StringCatalog(merged.values.toList(), defaultLocale)
    }

    /** Sub-catalog with only keys starting with [prefix]. */
    fun subset(prefix: String): StringCatalog = StringCatalog(byKey.values.filter { it.key.startsWith(prefix) }, defaultLocale)

    /**
     * Serializes one locale as `key=value` properties text (sorted keys,
     * `#` comments for descriptions). Round-trips with [fromProperties].
     */
    fun toProperties(locale: LanguageTag): String {
        val out = StringBuilder()
        out.append("# locale: ").append(locale).append('\n')
        for (key in keys()) {
            val entry = byKey.getValue(key)
            val message = entry.messages[locale] ?: continue
            entry.description?.let { out.append("# ").append(it).append('\n') }
            out
                .append(key)
                .append('=')
                .append(message.replace("\\", "\\\\").replace("\n", "\\n"))
                .append('\n')
        }
        return out.toString()
    }

    /** Builder DSL; later `entry` calls for a key replace earlier ones. */
    class Builder(
        private val defaultLocale: LanguageTag = Locales.ES_AR,
    ) {
        private val entries = LinkedHashMap<String, CatalogEntry>()

        fun entry(
            key: String,
            description: String? = null,
            context: String? = null,
            maxLength: Int? = null,
            messages: Map<LanguageTag, String>,
        ): Builder =
            apply {
                entries[key] = CatalogEntry(key, messages, description, context, maxLength)
            }

        /** Convenience: `entry("home.title", "es" to "Inicio", "en" to "Home")`. */
        fun entry(
            key: String,
            vararg messages: Pair<String, String>,
        ): Builder =
            apply {
                entries[key] =
                    CatalogEntry(
                        key,
                        messages.associate { LanguageTag.parse(it.first) to it.second },
                    )
            }

        fun add(entry: CatalogEntry): Builder = apply { entries[entry.key] = entry }

        fun build(): StringCatalog = StringCatalog(entries.values.toList(), defaultLocale)
    }

    companion object {
        /**
         * Parses `key=value` properties text for one [locale]. `#` and
         * `!` start comments; `\n` and `\\` escapes are honoured.
         * Malformed lines are skipped and counted in [ParseResult].
         */
        data class ParseResult(
            val catalog: StringCatalog,
            val skippedLines: List<Int>,
        )

        fun fromProperties(
            text: String,
            locale: LanguageTag,
            defaultLocale: LanguageTag = locale,
        ): ParseResult {
            val entries = mutableListOf<CatalogEntry>()
            val skipped = mutableListOf<Int>()
            text.lines().forEachIndexed { index, rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                    return@forEachIndexed
                }
                val eq = line.indexOf('=')
                val colon = line.indexOf(':')
                val split =
                    when {
                        eq >= 0 -> eq
                        colon >= 0 -> colon
                        else -> -1
                    }
                if (split <= 0) {
                    skipped += index + 1
                    return@forEachIndexed
                }
                val key = line.substring(0, split).trim()
                val value =
                    line
                        .substring(split + 1)
                        .trim()
                        .replace("\\n", "\n")
                        .replace("\\\\", "\\")
                val entry =
                    runCatching {
                        CatalogEntry(key, mapOf(locale to value))
                    }.getOrNull()
                if (entry == null) skipped += index + 1 else entries += entry
            }
            return ParseResult(StringCatalog(entries, defaultLocale), skipped)
        }

        /** An empty catalog with the given default locale. */
        fun empty(defaultLocale: LanguageTag = Locales.ES_AR): StringCatalog = StringCatalog(emptyList(), defaultLocale)
    }
}

/**
 * Pseudo-localization for layout testing: expands text, accents vowels
 * and brackets the result so truncation and hard-coded strings are
 * visible before real translation exists. Deterministic.
 */
object PseudoLocalizer {
    private val ACCENTS: Map<Char, Char> =
        mapOf(
            'a' to 'á',
            'e' to 'é',
            'i' to 'í',
            'o' to 'ó',
            'u' to 'ú',
            'A' to 'Á',
            'E' to 'É',
            'I' to 'Í',
            'O' to 'Ó',
            'U' to 'Ú',
            'n' to 'ñ',
            'c' to 'ç',
            'y' to 'ÿ',
        )

    /**
     * Pseudo-localizes the literal parts of a message pattern, leaving
     * placeholders untouched. [expansion] is the target growth factor
     * (1.4 ≈ German-from-English) achieved by padding with `·`.
     */
    fun pseudo(
        pattern: String,
        expansion: Double = 1.4,
    ): String {
        require(expansion >= 1.0) { "expansion must be >= 1.0" }
        val nodes =
            runCatching { MessageFormatter.parse(pattern) }.getOrNull()
                ?: return bracket(accent(pattern), expansion)
        val out = StringBuilder()

        fun render(nodes: List<MessageNode>) {
            for (node in nodes) {
                when (node) {
                    is MessageNode.Text -> out.append(accent(node.value))
                    is MessageNode.Argument -> out.append('{').append(node.name).append('}')
                    is MessageNode.NumberArg -> out.append('{').append(node.name).append('}')
                    is MessageNode.DateArg -> out.append('{').append(node.name).append('}')
                    MessageNode.Pound -> out.append('#')
                    is MessageNode.Plural -> {
                        val branch =
                            node.options[PluralCategory.OTHER]
                                ?: node.options.values.first()
                        render(branch)
                    }
                    is MessageNode.Select -> {
                        val branch = node.options["other"] ?: node.options.values.first()
                        render(branch)
                    }
                }
            }
        }
        render(nodes)
        return bracket(out.toString(), expansion)
    }

    private fun accent(text: String): String = text.map { ACCENTS[it] ?: it }.joinToString("")

    private fun bracket(
        text: String,
        expansion: Double,
    ): String {
        val target = (TextMetrics.graphemeCount(text) * expansion).toInt()
        val pad = (target - TextMetrics.graphemeCount(text)).coerceAtLeast(0)
        return "[${text}${"·".repeat(pad)}]"
    }

    /** Pseudo-localizes every entry of [catalog] into a new catalog. */
    fun pseudoCatalog(
        catalog: StringCatalog,
        expansion: Double = 1.4,
    ): StringCatalog {
        val pseudoLocale = LanguageTag.parse("qps-ploc")
        val entries =
            catalog.keys().map { key ->
                val entry = catalog.entry(key)!!
                val source = entry.resolve(catalog.defaultLocale) ?: key
                CatalogEntry(
                    key = key,
                    messages = entry.messages + (pseudoLocale to pseudo(source, expansion)),
                    description = entry.description,
                    context = entry.context,
                    maxLength = entry.maxLength,
                )
            }
        return StringCatalog(entries, catalog.defaultLocale)
    }
}
