package com.rotalex.videostudio.core.engine.design

/**
 * Per-account context: PRODUCT.md (audience, job, constraints) and
 * DESIGN.md (palette, typography, bans, tone). The checker reads both on
 * every run; when a file is absent it falls back to declared defaults and
 * says so in the report, so "no context" is a visible state, not a silent
 * one. Parsing is deliberately small Markdown: headings, `key: value`
 * lines and `- item` lists. Anything else is kept as prose or reported as
 * a diagnostic, never guessed at.
 */

/** Explicit bans an account can declare in DESIGN.md. */
public enum class DesignBan {
    GRADIENT_TEXT,
    VIOLET_BLUE_GRADIENT,
    NESTED_CARDS,
    ICON_TILE_ABOVE_TITLE,
    KICKER,
    DECORATIVE_NUMBERING,
    BOUNCE_EASING,
    ELASTIC_EASING,
    DECORATIVE_GRID,
    DEFAULT_FONTS,
    SECOND_ACCENT,
    ;

    public companion object {
        /** Maps DESIGN.md spellings (`gradient-text`, `no kicker`) to bans. */
        public fun parseOrNull(text: String): DesignBan? =
            when (
                text
                    .trim()
                    .lowercase()
                    .removePrefix("no ")
                    .replace('_', '-')
                    .replace(' ', '-')
            ) {
                "gradient-text" -> GRADIENT_TEXT
                "violet-blue-gradient", "violet-gradient" -> VIOLET_BLUE_GRADIENT
                "nested-cards", "nested-card" -> NESTED_CARDS
                "icon-tile-above-title", "icon-tile" -> ICON_TILE_ABOVE_TITLE
                "kicker", "eyebrow" -> KICKER
                "decorative-numbering", "decorative-numbers" -> DECORATIVE_NUMBERING
                "bounce", "bounce-easing" -> BOUNCE_EASING
                "elastic", "elastic-easing" -> ELASTIC_EASING
                "decorative-grid", "grid-background" -> DECORATIVE_GRID
                "default-fonts", "default-font" -> DEFAULT_FONTS
                "second-accent" -> SECOND_ACCENT
                else -> null
            }
    }
}

/** PRODUCT.md content: who the video is for and what it must respect. */
public data class ProductContext(
    public val accountId: String,
    public val audience: String,
    public val job: String,
    public val constraints: List<String> = emptyList(),
    public val toneWords: List<String> = emptyList(),
    public val platform: String = "vertical short-form",
    public val language: String = "es",
)

/** DESIGN.md content: the account's declared visual system. */
public data class DesignContext(
    public val background: RgbColor? = null,
    public val ink: RgbColor? = null,
    public val accent: RgbColor? = null,
    public val displayFont: String? = null,
    public val bodyFont: String? = null,
    public val monoFont: String? = null,
    public val defaultFontReason: String? = null,
    public val bans: Set<DesignBan> = emptySet(),
    public val bannedColors: List<RgbColor> = emptyList(),
    public val bannedFonts: List<String> = emptyList(),
    public val tone: String? = null,
    public val captionMinPxOverride: Int? = null,
) {
    /** True when the account banned [ban] explicitly. */
    public fun bans(ban: DesignBan): Boolean = ban in bans

    /** True when [fontFamily] is banned by name in DESIGN.md. */
    public fun bansFont(fontFamily: String): Boolean = bannedFonts.any { normalizeFontName(it) == normalizeFontName(fontFamily) }

    /** True when [color] is on the banned list (exact hex match). */
    public fun bansColor(color: RgbColor): Boolean = color in bannedColors
}

/** A parse problem tied to a source line; parsing never throws on bad input. */
public data class ContextDiagnostic(
    public val source: String,
    public val line: Int,
    public val message: String,
    public val isError: Boolean = false,
) {
    override fun toString(): String = "$source:$line: $message"
}

/**
 * The resolved context for one check run, including which parts fell back
 * to defaults. [usedDefaults] is reported verbatim so a run without
 * PRODUCT.md/DESIGN.md declares that fact instead of hiding it.
 */
public data class AccountContext(
    public val product: ProductContext,
    public val design: DesignContext,
    public val productSource: String?,
    public val designSource: String?,
    public val usedDefaults: List<String>,
    public val diagnostics: List<ContextDiagnostic> = emptyList(),
) {
    public val hasProductFile: Boolean get() = productSource != null
    public val hasDesignFile: Boolean get() = designSource != null

    /** Effective thresholds: account overrides applied over [base]. */
    public fun thresholds(base: DesignThresholds = DesignThresholds.DEFAULT): DesignThresholds =
        if (design.captionMinPxOverride != null) {
            base.copy(captionMinPx = design.captionMinPxOverride)
        } else {
            base
        }

    public companion object {
        /** Declared defaults used when an account has no context files yet. */
        public fun defaults(accountId: String): AccountContext =
            AccountContext(
                product =
                    ProductContext(
                        accountId = accountId,
                        audience = "unspecified audience",
                        job = "unspecified job",
                    ),
                design = DesignContext(),
                productSource = null,
                designSource = null,
                usedDefaults =
                    listOf(
                        "PRODUCT.md missing: audience and job are unspecified defaults",
                        "DESIGN.md missing: no declared palette, fonts or bans; rule defaults apply",
                    ),
            )
    }
}

/**
 * Parses PRODUCT.md and DESIGN.md text into an [AccountContext]. Either
 * text may be null (file absent); the corresponding defaults are used and
 * declared. [accountId] is the fallback identity when PRODUCT.md does not
 * name the account.
 */
public fun parseAccountContext(
    accountId: String,
    productMarkdown: String?,
    designMarkdown: String?,
    productSource: String = "PRODUCT.md",
    designSource: String = "DESIGN.md",
): AccountContext {
    val diagnostics = mutableListOf<ContextDiagnostic>()
    val usedDefaults = mutableListOf<String>()

    val product =
        if (productMarkdown == null) {
            usedDefaults += "PRODUCT.md missing: audience and job are unspecified defaults"
            ProductContext(accountId = accountId, audience = "unspecified audience", job = "unspecified job")
        } else {
            parseProduct(accountId, productMarkdown, productSource, diagnostics)
        }

    val design =
        if (designMarkdown == null) {
            usedDefaults += "DESIGN.md missing: no declared palette, fonts or bans; rule defaults apply"
            DesignContext()
        } else {
            parseDesign(designMarkdown, designSource, diagnostics)
        }

    return AccountContext(
        product = product,
        design = design,
        productSource = if (productMarkdown == null) null else productSource,
        designSource = if (designMarkdown == null) null else designSource,
        usedDefaults = usedDefaults,
        diagnostics = diagnostics,
    )
}

private class MarkdownDoc(
    val sections: Map<String, List<Pair<Int, String>>>,
    val title: String?,
)

private fun parseMarkdown(markdown: String): MarkdownDoc {
    val sections = linkedMapOf<String, MutableList<Pair<Int, String>>>()
    var current = ""
    var title: String? = null
    markdown.lines().forEachIndexed { index, raw ->
        val line = raw.trim()
        when {
            line.startsWith("# ") && title == null -> title = line.removePrefix("# ").trim()
            line.startsWith("## ") -> {
                current = line.removePrefix("## ").trim().lowercase()
                sections.getOrPut(current) { mutableListOf() }
            }
            line.startsWith("#") -> Unit
            line.isEmpty() -> Unit
            else -> sections.getOrPut(current) { mutableListOf() } += (index + 1) to line
        }
    }
    return MarkdownDoc(sections, title)
}

private fun sectionLines(
    doc: MarkdownDoc,
    vararg names: String,
): List<Pair<Int, String>> = names.firstNotNullOfOrNull { doc.sections[it] } ?: emptyList()

private fun keyValues(lines: List<Pair<Int, String>>): Map<String, Pair<Int, String>> {
    val result = linkedMapOf<String, Pair<Int, String>>()
    for ((lineNumber, line) in lines) {
        val cleaned = line.removePrefix("- ").removePrefix("* ").trim()
        val colon = cleaned.indexOf(':')
        if (colon <= 0) continue
        val key =
            cleaned
                .substring(0, colon)
                .trim()
                .lowercase()
                .replace(' ', '-')
        val value = cleaned.substring(colon + 1).trim()
        if (value.isNotEmpty()) result[key] = lineNumber to value
    }
    return result
}

private fun listItems(lines: List<Pair<Int, String>>): List<Pair<Int, String>> =
    lines
        .mapNotNull { (lineNumber, line) ->
            val cleaned = line.trim()
            when {
                cleaned.startsWith("- ") -> lineNumber to cleaned.removePrefix("- ").trim()
                cleaned.startsWith("* ") -> lineNumber to cleaned.removePrefix("* ").trim()
                else -> null
            }
        }.filter { it.second.isNotEmpty() }

private fun prose(lines: List<Pair<Int, String>>): String =
    lines
        .map { it.second }
        .filter { !it.startsWith("- ") && !it.startsWith("* ") }
        .joinToString(" ")
        .trim()

private fun splitWords(value: String): List<String> = value.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

private fun parseProduct(
    fallbackAccountId: String,
    markdown: String,
    source: String,
    diagnostics: MutableList<ContextDiagnostic>,
): ProductContext {
    val doc = parseMarkdown(markdown)
    val rootKeys = keyValues(sectionLines(doc, ""))
    val audienceLines = sectionLines(doc, "audience", "audiencia")
    val jobLines = sectionLines(doc, "job", "trabajo", "purpose", "propósito", "proposito")
    val constraintLines = sectionLines(doc, "constraints", "restricciones", "limits", "límites", "limites")
    val toneLines = sectionLines(doc, "tone", "tono", "voice", "voz")

    val audience =
        rootKeys["audience"]?.second ?: rootKeys["audiencia"]?.second
            ?: prose(audienceLines).ifEmpty { null }
    if (audience == null) {
        diagnostics += ContextDiagnostic(source, 1, "PRODUCT.md declares no audience; using unspecified default")
    }
    val job =
        rootKeys["job"]?.second ?: rootKeys["trabajo"]?.second
            ?: prose(jobLines).ifEmpty { null }
    if (job == null) {
        diagnostics += ContextDiagnostic(source, 1, "PRODUCT.md declares no job; using unspecified default")
    }
    val constraints =
        listItems(constraintLines).map { it.second } +
            splitWords(rootKeys["constraints"]?.second ?: rootKeys["restricciones"]?.second ?: "")
    val toneWords =
        splitWords(rootKeys["tone"]?.second ?: rootKeys["tono"]?.second ?: "") +
            listItems(toneLines).map { it.second } +
            splitWords(prose(toneLines))

    return ProductContext(
        accountId =
            rootKeys["account"]?.second ?: rootKeys["cuenta"]?.second
                ?: doc.title?.substringAfterLast(' ')?.takeIf { it.isNotBlank() }
                ?: fallbackAccountId,
        audience = audience ?: "unspecified audience",
        job = job ?: "unspecified job",
        constraints = constraints.distinct(),
        toneWords = toneWords.distinct(),
        platform =
            rootKeys["platform"]?.second ?: rootKeys["plataforma"]?.second
                ?: "vertical short-form",
        language = rootKeys["language"]?.second ?: rootKeys["idioma"]?.second ?: "es",
    )
}

private fun parseDesign(
    markdown: String,
    source: String,
    diagnostics: MutableList<ContextDiagnostic>,
): DesignContext {
    val doc = parseMarkdown(markdown)
    val paletteKeys = keyValues(sectionLines(doc, "palette", "paleta", "colors", "colores"))
    val typeKeys = keyValues(sectionLines(doc, "typography", "tipografía", "tipografia", "type"))
    val rootKeys = keyValues(sectionLines(doc, ""))
    val banLines = sectionLines(doc, "bans", "prohibiciones", "never", "nunca")
    val toneLines = sectionLines(doc, "tone", "tono")

    fun colorValue(
        keys: Map<String, Pair<Int, String>>,
        vararg names: String,
    ): RgbColor? {
        val entry = names.firstNotNullOfOrNull { keys[it] } ?: return null
        val token =
            entry.second.split(' ', ',', ';').firstOrNull { it.startsWith("#") }
                ?: entry.second
        val parsed = RgbColor.parseOrNull(token)
        if (parsed == null) {
            diagnostics +=
                ContextDiagnostic(
                    source,
                    entry.first,
                    "unparseable color '$token' for ${names.first()}",
                    isError = true,
                )
        }
        return parsed
    }

    fun stringValue(
        keys: Map<String, Pair<Int, String>>,
        vararg names: String,
    ): String? = names.firstNotNullOfOrNull { keys[it]?.second }?.trim('"', '\'')

    val bans = mutableSetOf<DesignBan>()
    val bannedColors = mutableListOf<RgbColor>()
    val bannedFonts = mutableListOf<String>()
    for ((lineNumber, item) in listItems(banLines)) {
        val ban = DesignBan.parseOrNull(item)
        val color = RgbColor.parseOrNull(item.trim())
        when {
            ban != null -> bans += ban
            color != null -> bannedColors += color
            item.startsWith("font:", ignoreCase = true) ->
                bannedFonts += item.substringAfter(':').trim()
            item.startsWith("color:", ignoreCase = true) -> {
                val parsed = RgbColor.parseOrNull(item.substringAfter(':').trim())
                if (parsed != null) {
                    bannedColors += parsed
                } else {
                    diagnostics += ContextDiagnostic(source, lineNumber, "unparseable banned color in '$item'", isError = true)
                }
            }
            else -> diagnostics += ContextDiagnostic(source, lineNumber, "unknown ban '$item' ignored")
        }
    }
    for (word in splitWords(rootKeys["bans"]?.second ?: "")) {
        val ban = DesignBan.parseOrNull(word)
        if (ban != null) bans += ban
    }

    val allKeys = doc.sections.values.fold(rootKeys) { acc, lines -> acc + keyValues(lines) }
    val captionMin =
        stringValue(allKeys, "caption-min-px", "caption-min")
            ?.filter { it.isDigit() }
            ?.toIntOrNull()
    if (captionMin != null && captionMin !in 24..160) {
        diagnostics += ContextDiagnostic(source, 1, "caption-min-px $captionMin outside sane range 24..160; ignored")
    }

    return DesignContext(
        background =
            colorValue(paletteKeys, "background", "fondo", "bg")
                ?: colorValue(rootKeys, "background", "fondo"),
        ink =
            colorValue(paletteKeys, "ink", "tinta", "text", "texto")
                ?: colorValue(rootKeys, "ink", "tinta"),
        accent =
            colorValue(paletteKeys, "accent", "acento")
                ?: colorValue(rootKeys, "accent", "acento"),
        displayFont =
            stringValue(typeKeys, "display", "display-font")
                ?: stringValue(rootKeys, "display-font"),
        bodyFont =
            stringValue(typeKeys, "body", "body-font", "text")
                ?: stringValue(rootKeys, "body-font"),
        monoFont =
            stringValue(typeKeys, "mono", "mono-font", "code")
                ?: stringValue(rootKeys, "mono-font"),
        defaultFontReason =
            stringValue(typeKeys, "default-font-reason", "font-reason", "reason")
                ?: stringValue(rootKeys, "default-font-reason", "font-reason"),
        bans = bans,
        bannedColors = bannedColors.distinct(),
        bannedFonts = bannedFonts.distinct(),
        tone = prose(toneLines).ifEmpty { null } ?: stringValue(rootKeys, "tone", "tono"),
        captionMinPxOverride = captionMin?.takeIf { it in 24..160 },
    )
}

/**
 * Renders an [AccountContext] back to the two Markdown files, so a context
 * built programmatically (or extracted from an approved design) can be
 * stored next to the account and re-parsed losslessly for the fields the
 * checker reads.
 */
public fun renderProductMarkdown(context: AccountContext): String =
    buildString {
        appendLine("# PRODUCT ${context.product.accountId}")
        appendLine()
        appendLine("account: ${context.product.accountId}")
        appendLine("platform: ${context.product.platform}")
        appendLine("language: ${context.product.language}")
        appendLine()
        appendLine("## Audience")
        appendLine(context.product.audience)
        appendLine()
        appendLine("## Job")
        appendLine(context.product.job)
        if (context.product.constraints.isNotEmpty()) {
            appendLine()
            appendLine("## Constraints")
            context.product.constraints.forEach { appendLine("- $it") }
        }
        if (context.product.toneWords.isNotEmpty()) {
            appendLine()
            appendLine("## Tone")
            appendLine(context.product.toneWords.joinToString(", "))
        }
    }

/** Renders the DESIGN.md half of a context; see [renderProductMarkdown]. */
public fun renderDesignMarkdown(context: AccountContext): String =
    buildString {
        val design = context.design
        appendLine("# DESIGN ${context.product.accountId}")
        appendLine()
        appendLine("## Palette")
        design.background?.let { appendLine("- background: ${it.toHex()}") }
        design.ink?.let { appendLine("- ink: ${it.toHex()}") }
        design.accent?.let { appendLine("- accent: ${it.toHex()}") }
        appendLine()
        appendLine("## Typography")
        design.displayFont?.let { appendLine("- display: $it") }
        design.bodyFont?.let { appendLine("- body: $it") }
        design.monoFont?.let { appendLine("- mono: $it") }
        design.defaultFontReason?.let { appendLine("- default-font-reason: $it") }
        if (design.bans.isNotEmpty() || design.bannedColors.isNotEmpty() || design.bannedFonts.isNotEmpty()) {
            appendLine()
            appendLine("## Bans")
            design.bans.sortedBy { it.name }.forEach {
                appendLine("- ${it.name.lowercase().replace('_', '-')}")
            }
            design.bannedColors.forEach { appendLine("- color: ${it.toHex()}") }
            design.bannedFonts.forEach { appendLine("- font: $it") }
        }
        design.tone?.let {
            appendLine()
            appendLine("## Tone")
            appendLine(it)
        }
        design.captionMinPxOverride?.let {
            appendLine()
            appendLine("caption-min-px: $it")
        }
    }
