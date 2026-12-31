package com.rotalex.videostudio.core.engine.design

/**
 * Token extraction from an approved design: the palette, type scale, radii,
 * spacing, caption geometry and motion values that actually shipped,
 * named and deduplicated so the next preset starts from the system instead
 * of from memory. Exports as JSON, CSS custom properties and Kotlin.
 */

/** One named design token with its category and string value. */
public data class DesignToken(
    public val name: String,
    public val category: String,
    public val value: String,
)

/**
 * The extracted token set of one design, with provenance: which video and
 * account it came from and the score it shipped with.
 */
public data class DesignTokens(
    public val sourceVideoId: String,
    public val accountId: String,
    public val sourceScore: Int?,
    public val colors: List<DesignToken>,
    public val typography: List<DesignToken>,
    public val spacing: List<DesignToken>,
    public val radii: List<DesignToken>,
    public val motion: List<DesignToken>,
    public val captions: List<DesignToken>,
) {
    public val all: List<DesignToken>
        get() = colors + typography + spacing + radii + motion + captions

    public fun tokenNamed(name: String): DesignToken? = all.firstOrNull { it.name == name }
}

/**
 * Extracts tokens from [design]. The caller asserts approval by passing the
 * shipping [score]; extraction itself refuses designs with structural
 * problems, because tokens from a broken recipe would canonize the break.
 */
public fun extractTokens(
    design: VideoDesign,
    score: ScoreCard? = null,
): DesignTokens {
    val problems = validateDesign(design)
    require(problems.isEmpty()) {
        "cannot extract tokens from an un-checkable design: ${problems.joinToString("; ")}"
    }
    return DesignTokens(
        sourceVideoId = design.id,
        accountId = design.accountId,
        sourceScore = score?.score,
        colors = extractColorTokens(design),
        typography = extractTypographyTokens(design),
        spacing = extractSpacingTokens(design),
        radii = extractRadiusTokens(design),
        motion = extractMotionTokens(design),
        captions = extractCaptionTokens(design),
    )
}

private fun kebab(name: String): String =
    name
        .trim()
        .lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .ifEmpty { "token" }

private fun extractColorTokens(design: VideoDesign): List<DesignToken> {
    val seen = mutableListOf<Pair<String, RgbColor>>()
    val tokens = mutableListOf<DesignToken>()

    fun consider(
        name: String,
        color: RgbColor,
        category: String,
    ) {
        val duplicate = seen.firstOrNull { it.second.distanceTo(color) <= 4.0 }
        if (duplicate != null) return
        val tokenName = "color-${kebab(name)}"
        if (tokens.any { it.name == tokenName }) return
        seen += tokenName to color
        tokens += DesignToken(tokenName, category, color.toHex())
    }
    for (entry in design.palette.colors) {
        consider(entry.name, entry.color, "color/${entry.role.name.lowercase()}")
    }
    for (scene in design.scenes) {
        scene.palette?.colors?.forEach { entry ->
            consider("${scene.id}-${entry.name}", entry.color, "color/${entry.role.name.lowercase()}")
        }
        for (text in scene.texts) {
            consider("text-${text.role.name.lowercase()}", text.color, "color/text")
        }
        scene.captions?.let { captions ->
            consider("caption", captions.color, "color/caption")
            captions.backdropColor?.let { consider("caption-backdrop", it, "color/caption") }
        }
    }
    return tokens
}

private fun extractTypographyTokens(design: VideoDesign): List<DesignToken> {
    val typography = design.typography
    val tokens =
        mutableListOf(
            DesignToken("font-display", "typography", typography.displayFont),
            DesignToken("font-body", "typography", typography.bodyFont),
            DesignToken("font-mono", "typography", typography.monoFont),
            DesignToken("type-display-size", "typography", "${typography.displaySizePx}px"),
            DesignToken("type-support-size", "typography", "${typography.supportSizePx}px"),
            DesignToken("type-caption-size", "typography", "${typography.captionSizePx}px"),
            DesignToken("type-display-weight", "typography", typography.displayWeight.toString()),
            DesignToken("type-body-weight", "typography", typography.bodyWeight.toString()),
            DesignToken("type-line-height", "typography", formatDecimal(typography.lineHeightRatio)),
            DesignToken("type-display-tracking", "typography", "${typography.displayTrackingEm}em"),
        )
    val scale = typeScale(typography.captionSizePx)
    scale.forEachIndexed { index, size ->
        tokens += DesignToken("type-scale-$index", "typography/scale", "${size}px")
    }
    return tokens
}

private fun extractSpacingTokens(design: VideoDesign): List<DesignToken> {
    val gaps = sortedSetOf<Int>()
    gaps += design.canvas.safeLeftPx
    gaps += design.canvas.safeRightPx
    for (scene in design.scenes) {
        scene.captions?.let { captions ->
            gaps += captions.band.x
            gaps += design.canvas.height - captions.band.bottom
        }
        for (text in scene.texts) {
            text.bounds?.let { bounds ->
                gaps += bounds.x
                gaps += bounds.y - design.canvas.safeTopPx
            }
        }
    }
    val usable = gaps.filter { it in 4..640 }
    return usable.mapIndexed { index, gap ->
        DesignToken("space-$index", "spacing", "${gap}px")
    }
}

private fun extractRadiusTokens(design: VideoDesign): List<DesignToken> {
    val radii = sortedSetOf<Int>()
    for (scene in design.scenes) {
        for (node in scene.containers.flatten()) {
            if (node.cornerRadiusPx > 0) radii += node.cornerRadiusPx
        }
    }
    if (radii.isEmpty()) radii += 24
    return radii.mapIndexed { index, radius ->
        DesignToken("radius-$index", "radius", "${radius}px")
    }
}

private fun extractMotionTokens(design: VideoDesign): List<DesignToken> {
    val tokens = mutableListOf<DesignToken>()
    val durations = sortedSetOf<Int>()
    val easings = linkedSetOf<EasingKind>()
    for (scene in design.scenes) {
        for (use in scene.motion.easings) {
            durations += use.durationMs
            easings += use.kind
        }
    }
    if (durations.isEmpty()) durations += 450
    durations.forEachIndexed { index, duration ->
        tokens += DesignToken("motion-duration-$index", "motion", "${duration}ms")
    }
    easings.forEach { kind ->
        tokens +=
            DesignToken(
                "motion-easing-${kind.name.lowercase().replace('_', '-')}",
                "motion",
                kind.name.lowercase().replace('_', '-'),
            )
    }
    tokens += DesignToken("motion-authored-moments", "motion", "1")
    return tokens
}

private fun extractCaptionTokens(design: VideoDesign): List<DesignToken> {
    val captions = design.scenes.mapNotNull { it.captions }.firstOrNull()
    val safe = design.canvas.safeRect()
    return listOf(
        DesignToken("caption-size", "caption", "${captions?.sizePx ?: design.typography.captionSizePx}px"),
        DesignToken("caption-max-lines", "caption", "${captions?.maxLines ?: 2}"),
        DesignToken("caption-karaoke", "caption", "${captions?.karaoke ?: true}"),
        DesignToken("safe-top", "caption/safe-zone", "${design.canvas.safeTopPx}px"),
        DesignToken("safe-bottom", "caption/safe-zone", "${design.canvas.safeBottomPx}px"),
        DesignToken("safe-rect", "caption/safe-zone", "${safe.x},${safe.y},${safe.width},${safe.height}"),
        DesignToken("canvas", "caption/safe-zone", "${design.canvas.width}x${design.canvas.height}"),
    )
}

/** JSON export: provenance plus tokens grouped by category. */
public fun tokensToJson(tokens: DesignTokens): JsonValue.Obj {
    fun group(list: List<DesignToken>): JsonValue.Arr =
        jsonArray(
            list.map { token ->
                jsonObject(
                    "name" to token.name.json(),
                    "category" to token.category.json(),
                    "value" to token.value.json(),
                )
            },
        )
    return jsonObject(
        "sourceVideo" to tokens.sourceVideoId.json(),
        "account" to tokens.accountId.json(),
        "sourceScore" to tokens.sourceScore?.json(),
        "colors" to group(tokens.colors),
        "typography" to group(tokens.typography),
        "spacing" to group(tokens.spacing),
        "radii" to group(tokens.radii),
        "motion" to group(tokens.motion),
        "captions" to group(tokens.captions),
    )
}

/** CSS custom properties export, one `--token: value;` per line. */
public fun renderTokensCss(tokens: DesignTokens): String =
    buildString {
        appendLine(
            "/* design tokens from ${tokens.sourceVideoId} (${tokens.accountId})" +
                (tokens.sourceScore?.let { ", score $it" } ?: "") + " */",
        )
        appendLine(":root {")
        for (token in tokens.all) {
            appendLine("  --${token.name}: ${token.value};")
        }
        appendLine("}")
    }.trimEnd()

/**
 * Kotlin export: a constants object the next preset can compile against.
 * Values stay strings so the file is valid without knowing token types.
 */
public fun renderTokensKotlin(
    tokens: DesignTokens,
    objectName: String = "DesignTokens",
): String =
    buildString {
        appendLine(
            "// Design tokens extracted from ${tokens.sourceVideoId} (${tokens.accountId})" +
                (tokens.sourceScore?.let { ", score $it" } ?: "") + ".",
        )
        appendLine("public object $objectName {")
        var currentCategory: String? = null
        for (token in tokens.all) {
            val category = token.category.substringBefore('/')
            if (category != currentCategory) {
                currentCategory = category
                appendLine()
                appendLine("    // $category")
            }
            val constant = token.name.uppercase().replace('-', '_')
            appendLine("    public const val $constant: String = \"${token.value.replace("\"", "\\\"")}\"")
        }
        appendLine("}")
    }.trimEnd()

/**
 * Builds a DESIGN.md-ready [DesignContext] from extracted tokens, closing
 * the loop: an approved design becomes the account's declared system.
 */
public fun contextFromTokens(
    tokens: DesignTokens,
    bans: Set<DesignBan> = emptySet(),
): DesignContext {
    fun colorToken(name: String): RgbColor? = tokens.tokenNamed(name)?.value?.let { RgbColor.parseOrNull(it) }
    return DesignContext(
        background = colorToken("color-background"),
        ink = colorToken("color-ink"),
        accent = colorToken("color-accent"),
        displayFont = tokens.tokenNamed("font-display")?.value,
        bodyFont = tokens.tokenNamed("font-body")?.value,
        monoFont = tokens.tokenNamed("font-mono")?.value,
        bans = bans,
        captionMinPxOverride =
            tokens
                .tokenNamed("caption-size")
                ?.value
                ?.removeSuffix("px")
                ?.toIntOrNull(),
    )
}
