package com.rotalex.videostudio.core.engine.platform

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Number 102 — design system depth: color science, design tokens with
 * alias resolution, typography/spacing scales and a design-check lint
 * engine (deepens idea 59 without touching the design package).
 *
 * Library-first note (docs/numero-102.md): Material Color Utilities
 * (Apache-2.0, Google; Java/Kotlin ports) is the reference for HCT tonal
 * palettes and should back production theme generation behind [ColorScience]
 * shaped APIs. The WCAG contrast math and token/lint semantics here are
 * standard formulas and project policy, kept dependency-free and testable.
 */

/** sRGB color with alpha, channels 0..255. */
public data class RgbColor(
    public val red: Int,
    public val green: Int,
    public val blue: Int,
    public val alpha: Int = 255,
) {
    init {
        platformRequire(red in 0..255 && green in 0..255 && blue in 0..255 && alpha in 0..255, "color.range", "channels must be 0..255")
    }

    public fun toHex(): String = "#" + listOf(red, green, blue).joinToString("") { it.toString(16).padStart(2, '0').uppercase() }

    public fun toHexWithAlpha(): String =
        "#" + listOf(alpha, red, green, blue).joinToString("") { it.toString(16).padStart(2, '0').uppercase() }

    /** Relative luminance per WCAG 2.x. */
    public fun relativeLuminance(): Double {
        fun channel(value: Int): Double {
            val srgb = value / 255.0
            return if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(red) + 0.7152 * channel(green) + 0.0722 * channel(blue)
    }

    /** WCAG contrast ratio against [other], 1.0 (none) .. 21.0 (black/white). */
    public fun contrastRatio(other: RgbColor): Double {
        val mine = relativeLuminance()
        val theirs = other.relativeLuminance()
        val lighter = max(mine, theirs)
        val darker = min(mine, theirs)
        return (lighter + 0.05) / (darker + 0.05)
    }

    public fun toHsl(): HslColor {
        val r = red / 255.0
        val g = green / 255.0
        val b = blue / 255.0
        val maxChannel = max(r, max(g, b))
        val minChannel = min(r, min(g, b))
        val lightness = (maxChannel + minChannel) / 2
        val delta = maxChannel - minChannel
        if (delta < 1e-9) return HslColor(0.0, 0.0, lightness)
        val saturation = if (lightness > 0.5) delta / (2 - maxChannel - minChannel) else delta / (maxChannel + minChannel)
        val hue =
            when (maxChannel) {
                r -> 60 * (((g - b) / delta) % 6)
                g -> 60 * ((b - r) / delta + 2)
                else -> 60 * ((r - g) / delta + 4)
            }
        return HslColor((hue + 360) % 360, saturation, lightness)
    }

    /** Alpha-composites this color over [background]. */
    public fun over(background: RgbColor): RgbColor {
        val a = alpha / 255.0

        fun blend(
            front: Int,
            back: Int,
        ): Int = (front * a + back * (1 - a)).roundToInt()
        return RgbColor(blend(red, background.red), blend(green, background.green), blend(blue, background.blue))
    }

    public fun withAlpha(alpha: Int): RgbColor = copy(alpha = alpha)

    /** Lightens toward white by [amount] 0..1. */
    public fun lighten(amount: Double): RgbColor = mix(WHITE, amount)

    /** Darkens toward black by [amount] 0..1. */
    public fun darken(amount: Double): RgbColor = mix(BLACK, amount)

    public fun mix(
        other: RgbColor,
        t: Double,
    ): RgbColor {
        val fraction = clamp01(t)

        fun channel(
            a: Int,
            b: Int,
        ): Int = (a + (b - a) * fraction).roundToInt()
        return RgbColor(channel(red, other.red), channel(green, other.green), channel(blue, other.blue), channel(alpha, other.alpha))
    }

    /** True when black text reads better on this color than white text. */
    public fun prefersDarkText(): Boolean = contrastRatio(BLACK) >= contrastRatio(WHITE)

    public companion object {
        public val BLACK: RgbColor = RgbColor(0, 0, 0)
        public val WHITE: RgbColor = RgbColor(255, 255, 255)

        /** Parses #RGB, #RRGGBB and #AARRGGBB. */
        public fun parseHex(text: String): RgbColor {
            val cleaned = text.trim().removePrefix("#")
            platformRequire(cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }, "color.hex", "bad hex color '$text'")
            return when (cleaned.length) {
                3 ->
                    RgbColor(
                        cleaned[0].toString().repeat(2).toInt(16),
                        cleaned[1].toString().repeat(2).toInt(16),
                        cleaned[2].toString().repeat(2).toInt(16),
                    )
                6 ->
                    RgbColor(
                        cleaned.substring(0, 2).toInt(16),
                        cleaned.substring(2, 4).toInt(16),
                        cleaned.substring(4, 6).toInt(16),
                    )
                8 ->
                    RgbColor(
                        cleaned.substring(2, 4).toInt(16),
                        cleaned.substring(4, 6).toInt(16),
                        cleaned.substring(6, 8).toInt(16),
                        cleaned.substring(0, 2).toInt(16),
                    )
                else -> throw PlatformException("color.hex", "expected #RGB, #RRGGBB or #AARRGGBB, got '$text'")
            }
        }
    }
}

/** HSL color: hue degrees 0..360, saturation/lightness 0..1. */
public data class HslColor(
    public val hueDegrees: Double,
    public val saturation: Double,
    public val lightness: Double,
) {
    init {
        platformRequire(saturation in 0.0..1.0 && lightness in 0.0..1.0, "hsl.range", "saturation/lightness must be 0..1")
    }

    public fun normalizedHue(): Double = ((hueDegrees % 360) + 360) % 360

    public fun toRgb(): RgbColor {
        val hue = normalizedHue()
        val chroma = (1 - abs(2 * lightness - 1)) * saturation
        val x = chroma * (1 - abs((hue / 60) % 2 - 1))
        val m = lightness - chroma / 2
        val (r, g, b) =
            when {
                hue < 60 -> Triple(chroma, x, 0.0)
                hue < 120 -> Triple(x, chroma, 0.0)
                hue < 180 -> Triple(0.0, chroma, x)
                hue < 240 -> Triple(0.0, x, chroma)
                hue < 300 -> Triple(x, 0.0, chroma)
                else -> Triple(chroma, 0.0, x)
            }

        fun channel(value: Double): Int = ((value + m) * 255).roundToInt().coerceIn(0, 255)
        return RgbColor(channel(r), channel(g), channel(b))
    }

    public fun rotateHue(degrees: Double): HslColor = copy(hueDegrees = normalizedHue() + degrees)

    public fun withLightness(lightness: Double): HslColor = copy(lightness = clamp01(lightness))

    public fun withSaturation(saturation: Double): HslColor = copy(saturation = clamp01(saturation))
}

/** Color harmony relationships derived from a seed hue. */
public enum class ColorHarmony { COMPLEMENTARY, ANALOGOUS, TRIADIC, SPLIT_COMPLEMENTARY, TETRADIC, MONOCHROMATIC }

/** Harmony palette (seed first) for [seed]. */
public fun harmonyPalette(
    seed: RgbColor,
    harmony: ColorHarmony,
): List<RgbColor> {
    val hsl = seed.toHsl()
    val hues =
        when (harmony) {
            ColorHarmony.COMPLEMENTARY -> listOf(0.0, 180.0)
            ColorHarmony.ANALOGOUS -> listOf(0.0, 30.0, 60.0)
            ColorHarmony.TRIADIC -> listOf(0.0, 120.0, 240.0)
            ColorHarmony.SPLIT_COMPLEMENTARY -> listOf(0.0, 150.0, 210.0)
            ColorHarmony.TETRADIC -> listOf(0.0, 90.0, 180.0, 270.0)
            ColorHarmony.MONOCHROMATIC -> listOf(0.0, 0.0, 0.0, 0.0)
        }
    if (harmony == ColorHarmony.MONOCHROMATIC) {
        return listOf(0.25, 0.45, 0.65, 0.85).map { hsl.withLightness(it).toRgb() }
    }
    return hues.map { hsl.rotateHue(it).toRgb() }
}

/** Tonal scale: same hue/saturation at fixed lightness stops. */
public fun tonalScale(
    seed: RgbColor,
    stops: List<Double> = listOf(0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9),
): List<RgbColor> {
    val hsl = seed.toHsl()
    return stops.map { hsl.withLightness(it).toRgb() }
}

/**
 * Adjusts [foreground] lightness until it reaches [targetRatio] against
 * [background], moving away from the background luminance. Returns the
 * closest passing color, or the extreme when the target is unreachable.
 */
public fun ensureContrast(
    foreground: RgbColor,
    background: RgbColor,
    targetRatio: Double,
): RgbColor {
    platformRequire(targetRatio in 1.0..21.0, "contrast.target", "target ratio must be 1..21")
    if (foreground.contrastRatio(background) >= targetRatio) return foreground
    val hsl = foreground.toHsl()
    val goDarker = background.relativeLuminance() > 0.35
    var best = foreground
    var step = 0.01
    while (step <= 1.0) {
        val lightness = if (goDarker) hsl.lightness - step else hsl.lightness + step
        if (lightness < 0.0 || lightness > 1.0) break
        val candidate = hsl.withLightness(lightness).toRgb()
        best = candidate
        if (candidate.contrastRatio(background) >= targetRatio) return candidate
        step += 0.01
    }
    return best
}

/** WCAG conformance level for a contrast ratio and text size. */
public enum class ContrastLevel { FAIL, AA_LARGE, AA, AAA }

public fun contrastLevel(
    ratio: Double,
    largeText: Boolean,
): ContrastLevel =
    when {
        ratio >= 7.0 -> ContrastLevel.AAA
        ratio >= 4.5 -> if (largeText) ContrastLevel.AAA else ContrastLevel.AA
        ratio >= 3.0 -> if (largeText) ContrastLevel.AA_LARGE else ContrastLevel.FAIL
        else -> ContrastLevel.FAIL
    }

/** Kind of design token. */
public enum class TokenKind { COLOR, DIMENSION, FONT_SIZE, FONT_WEIGHT, RADIUS, SPACING, DURATION, OPACITY, SHADOW }

/**
 * One design token. A token either holds a literal [value] or aliases
 * another token by id (`{color.primary}` style references in [value]).
 */
public data class DesignToken(
    public val id: String,
    public val kind: TokenKind,
    public val value: String,
    public val description: String = "",
) {
    init {
        platformRequire(
            id.isNotBlank() && id.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' },
            "token.id",
            "bad token id '$id'",
        )
        platformRequire(value.isNotBlank(), "token.value", "token '$id' needs a value")
    }

    public val isAlias: Boolean get() = value.startsWith("{") && value.endsWith("}")
    public val aliasTarget: String? get() = if (isAlias) value.drop(1).dropLast(1) else null
}

/** Resolved token set with alias chasing and cycle detection. */
public class TokenSet(
    tokens: List<DesignToken>,
) {
    private val byId: Map<String, DesignToken> = tokens.associateBy { it.id }
    public val tokens: List<DesignToken> = tokens.toList()

    init {
        platformRequire(byId.size == tokens.size, "token.duplicate", "duplicate token id")
    }

    public fun find(id: String): DesignToken? = byId[id]

    public fun ids(): Set<String> = byId.keys

    public fun byKind(kind: TokenKind): List<DesignToken> = tokens.filter { it.kind == kind }

    /** Resolves [id] through aliases to its literal value. */
    public fun resolve(id: String): String {
        var current = byId[id] ?: throw PlatformException("token.unknown", "unknown token '$id'")
        val visited = HashSet<String>()
        while (current.isAlias) {
            platformRequire(visited.add(current.id), "token.cycle", "alias cycle at '${current.id}'")
            val target = current.aliasTarget!!
            current = byId[target]
                ?: throw PlatformException("token.unknown_alias", "token '${current.id}' aliases unknown '$target'")
        }
        return current.value
    }

    /** Resolves a color token to [RgbColor]. */
    public fun resolveColor(id: String): RgbColor = RgbColor.parseHex(resolve(id))

    /** Resolves a dimension token like "16", "16dp", "1.5rem" to a double (dp units). */
    public fun resolveDimension(id: String): Double {
        val raw = resolve(id).trim()
        val numeric = raw.takeWhile { it.isDigit() || it == '.' || it == '-' }
        val unit = raw.drop(numeric.length).trim().lowercase()
        val value =
            numeric.toDoubleOrNull()
                ?: throw PlatformException("token.dimension", "token '$id' value '$raw' is not a dimension")
        return when (unit) {
            "", "dp", "px", "sp" -> value
            "rem", "em" -> value * 16.0
            else -> throw PlatformException("token.unit", "unknown dimension unit '$unit' in token '$id'")
        }
    }

    /** All tokens resolved to literal values. */
    public fun resolveAll(): Map<String, String> = ids().associateWith { resolve(it) }

    /** Problems in the set: dangling aliases, cycles, kind/value mismatches. */
    public fun validate(): List<String> {
        val problems = ArrayList<String>()
        for (token in tokens) {
            try {
                val resolved = resolve(token.id)
                when (token.kind) {
                    TokenKind.COLOR -> RgbColor.parseHex(resolved)
                    TokenKind.DIMENSION, TokenKind.FONT_SIZE, TokenKind.RADIUS, TokenKind.SPACING ->
                        resolveDimension(token.id)
                    TokenKind.OPACITY -> {
                        val value = resolved.toDoubleOrNull()
                        if (value == null || value !in 0.0..1.0) {
                            problems.add("token '${token.id}' opacity '$resolved' out of 0..1")
                        }
                    }
                    TokenKind.FONT_WEIGHT -> {
                        val value = resolved.toIntOrNull()
                        if (value == null || value !in 100..900) {
                            problems.add("token '${token.id}' font weight '$resolved' out of 100..900")
                        }
                    }
                    TokenKind.DURATION -> {
                        if (resolved.toLongOrNull() == null) {
                            problems.add("token '${token.id}' duration '$resolved' is not milliseconds")
                        }
                    }
                    TokenKind.SHADOW -> Unit
                }
            } catch (failure: PlatformException) {
                problems.add("token '${token.id}': ${failure.message}")
            }
        }
        return problems
    }

    /** New set with [overrides] replacing same-id tokens (theme variants). */
    public fun withOverrides(overrides: List<DesignToken>): TokenSet {
        val merged = LinkedHashMap(byId)
        for (token in overrides) merged[token.id] = token
        return TokenSet(merged.values.toList())
    }
}

/** Typography scale step. */
public data class TypeStep(
    public val name: String,
    public val sizeSp: Double,
    public val lineHeightSp: Double,
    public val weight: Int,
    public val letterSpacingSp: Double,
) {
    public val isLargeText: Boolean get() = sizeSp >= 18.0 || (sizeSp >= 14.0 && weight >= 700)
}

/** Modular type scale from a base size and ratio. */
public fun modularTypeScale(
    baseSp: Double,
    ratio: Double,
    steps: List<String>,
): List<TypeStep> {
    platformRequire(baseSp > 0 && ratio > 1.0, "type.scale", "base must be positive and ratio > 1")
    val center = steps.indexOf("body").takeIf { it >= 0 } ?: steps.size / 2
    return steps.mapIndexed { index, name ->
        val size = baseSp * ratio.pow((index - center).toDouble())
        TypeStep(
            name = name,
            sizeSp = (size * 2).roundToInt() / 2.0,
            lineHeightSp = (size * 1.4 * 2).roundToInt() / 2.0,
            weight =
                when {
                    name.startsWith("display") || name.startsWith("headline") -> 700
                    name.startsWith("title") -> 600
                    name.startsWith("label") -> 500
                    else -> 400
                },
            letterSpacingSp = if (size > 24) -0.25 else 0.0,
        )
    }
}

/** Spacing scale on a base unit (4dp grid by default). */
public fun spacingScale(
    baseDp: Double = 4.0,
    multipliers: List<Int> = listOf(0, 1, 2, 3, 4, 6, 8, 12, 16, 24, 32),
): List<Double> {
    platformRequire(baseDp > 0, "spacing.base", "base must be positive")
    return multipliers.map { it * baseDp }
}

/** Snaps [value] to the nearest multiple of [grid]. */
public fun snapToGrid(
    value: Double,
    grid: Double,
): Double {
    platformRequire(grid > 0, "grid.size", "grid must be positive")
    return (value / grid).roundToInt() * grid
}

/** One element of a scene/UI tree as the design checker sees it. */
public data class DesignElement(
    public val id: String,
    public val kind: String,
    public val x: Double,
    public val y: Double,
    public val width: Double,
    public val height: Double,
    public val foregroundHex: String?,
    public val backgroundHex: String?,
    public val fontSizeSp: Double?,
    public val fontWeight: Int?,
    public val text: String?,
    public val cornerRadiusDp: Double?,
    public val interactive: Boolean,
) {
    public val area: Double get() = width * height
    public val aspectRatio: Double get() = if (height == 0.0) 0.0 else width / height

    public fun overlaps(other: DesignElement): Boolean =
        x < other.x + other.width &&
            other.x < x + width &&
            y < other.y + other.height &&
            other.y < y + height

    public fun overlapArea(other: DesignElement): Double {
        val overlapWidth = min(x + width, other.x + other.width) - max(x, other.x)
        val overlapHeight = min(y + height, other.y + other.height) - max(y, other.y)
        return if (overlapWidth > 0 && overlapHeight > 0) overlapWidth * overlapHeight else 0.0
    }
}

/** Severity of a design-check finding. */
public enum class DesignSeverity { INFO, WARNING, ERROR }

/** One design-check finding with a concrete fix suggestion. */
public data class DesignFinding(
    public val ruleId: String,
    public val severity: DesignSeverity,
    public val elementId: String?,
    public val message: String,
    public val fix: String,
)

/** Design-check report with a 0..100 score. */
public data class DesignReport(
    public val findings: List<DesignFinding>,
    public val score: Int,
) {
    public val errors: List<DesignFinding> get() = findings.filter { it.severity == DesignSeverity.ERROR }
    public val warnings: List<DesignFinding> get() = findings.filter { it.severity == DesignSeverity.WARNING }
    public val passed: Boolean get() = errors.isEmpty()
}

/** Canvas the design check runs against (dp units). */
public data class DesignCanvas(
    public val widthDp: Double,
    public val heightDp: Double,
    public val backgroundHex: String,
    public val safeZones: SafeZones = SafeZones.SHORT_FORM,
) {
    init {
        platformRequire(widthDp > 0 && heightDp > 0, "canvas.size", "canvas must have positive size")
    }
}

/**
 * Runs the design-check rule catalog over [elements]. Rules are data
 * ([DesignRules]) with thresholds; this engine implements each rule kind.
 * The score deducts per finding, capped per rule so one repeated mistake
 * cannot zero an otherwise sound scene.
 */
public fun runDesignCheck(
    elements: List<DesignElement>,
    canvas: DesignCanvas,
    tokens: TokenSet? = null,
): DesignReport {
    val findings = ArrayList<DesignFinding>()

    fun add(
        rule: DesignRule,
        elementId: String?,
        message: String,
    ) {
        findings.add(DesignFinding(rule.id, rule.severity, elementId, message, rule.fix))
    }
    val background = RgbColor.parseHex(canvas.backgroundHex)
    for (rule in DesignRules.all) {
        when (rule.kind) {
            "contrast-text" -> for (element in elements) {
                val fg = element.foregroundHex?.let { RgbColor.parseHex(it) } ?: continue
                val bg = element.backgroundHex?.let { RgbColor.parseHex(it) } ?: background
                val ratio = fg.contrastRatio(bg)
                val large = (element.fontSizeSp ?: 16.0) >= 18.0
                val required = if (large) 3.0 else rule.threshold
                if (element.text != null && ratio < required) {
                    add(rule, element.id, "text contrast ${"%.2f".format(ratio)}:1 below $required:1")
                }
            }
            "min-font-size" -> for (element in elements) {
                val size = element.fontSizeSp ?: continue
                if (element.text != null && size < rule.threshold) {
                    add(rule, element.id, "font size ${size}sp below ${rule.threshold}sp minimum")
                }
            }
            "touch-target" -> for (element in elements) {
                if (element.interactive && (element.width < rule.threshold || element.height < rule.threshold)) {
                    add(rule, element.id, "interactive target ${element.width}x${element.height}dp below ${rule.threshold}dp")
                }
            }
            "safe-zone" -> for (element in elements) {
                val topLimit = canvas.heightDp * canvas.safeZones.topFraction
                val bottomLimit = canvas.heightDp * (1.0 - canvas.safeZones.bottomFraction)
                val rightLimit = canvas.widthDp * (1.0 - canvas.safeZones.rightFraction)
                if (element.text != null &&
                    (element.y < topLimit || element.y + element.height > bottomLimit || element.x + element.width > rightLimit)
                ) {
                    add(rule, element.id, "text intrudes into platform safe zones")
                }
            }
            "off-canvas" -> for (element in elements) {
                if (element.x < 0 ||
                    element.y < 0 ||
                    element.x + element.width > canvas.widthDp ||
                    element.y + element.height > canvas.heightDp
                ) {
                    add(rule, element.id, "element extends beyond the canvas")
                }
            }
            "overlap-text" -> {
                val texts = elements.filter { it.text != null }
                for (i in texts.indices) {
                    for (j in i + 1 until texts.size) {
                        if (texts[i].overlapArea(texts[j]) > rule.threshold) {
                            add(rule, texts[j].id, "text overlaps '${texts[i].id}'")
                        }
                    }
                }
            }
            "alignment-grid" -> for (element in elements) {
                val grid = rule.threshold
                if (abs(element.x - snapToGrid(element.x, grid)) > 0.01 ||
                    abs(element.y - snapToGrid(element.y, grid)) > 0.01
                ) {
                    add(rule, element.id, "position (${element.x}, ${element.y}) off the ${grid}dp grid")
                }
            }
            "max-text-length" -> for (element in elements) {
                val text = element.text ?: continue
                if (text.length > rule.threshold.toInt()) {
                    add(rule, element.id, "text is ${text.length} chars, over ${rule.threshold.toInt()} for one element")
                }
            }
            "radius-consistency" -> {
                val radii = elements.mapNotNull { it.cornerRadiusDp }.toSet()
                if (radii.size > rule.threshold.toInt()) {
                    add(rule, null, "${radii.size} distinct corner radii; keep to ${rule.threshold.toInt()} or fewer")
                }
            }
            "color-count" -> {
                val colors =
                    elements
                        .flatMap { listOfNotNull(it.foregroundHex, it.backgroundHex) }
                        .map { it.uppercase() }
                        .toSet()
                if (colors.size > rule.threshold.toInt()) {
                    add(rule, null, "${colors.size} distinct colors; palette discipline allows ${rule.threshold.toInt()}")
                }
            }
            "font-size-count" -> {
                val sizes = elements.mapNotNull { it.fontSizeSp }.toSet()
                if (sizes.size > rule.threshold.toInt()) {
                    add(rule, null, "${sizes.size} distinct font sizes; type scale allows ${rule.threshold.toInt()}")
                }
            }
            "primary-action-count" -> {
                val primaries = elements.count { it.kind == "button-primary" }
                if (primaries > rule.threshold.toInt()) {
                    add(rule, null, "$primaries primary actions on one surface; one primary per surface")
                }
            }
            "token-validity" -> {
                if (tokens != null) {
                    for (problem in tokens.validate()) {
                        add(rule, null, problem)
                    }
                }
            }
            "empty-text" -> for (element in elements) {
                if (element.text != null && element.text.isBlank()) {
                    add(rule, element.id, "text element is blank")
                }
            }
            "aspect-distortion" -> for (element in elements) {
                if (element.kind == "image" && (element.aspectRatio > rule.threshold || element.aspectRatio < 1.0 / rule.threshold)) {
                    add(rule, element.id, "image aspect ${"%.2f".format(element.aspectRatio)} looks distorted")
                }
            }
        }
    }
    var score = 100
    val perRule = findings.groupBy { it.ruleId }
    for ((_, ruleFindings) in perRule) {
        val severity = ruleFindings.first().severity
        val perFinding =
            when (severity) {
                DesignSeverity.ERROR -> 8
                DesignSeverity.WARNING -> 3
                DesignSeverity.INFO -> 1
            }
        score -= minOf(ruleFindings.size * perFinding, perFinding * 4)
    }
    return DesignReport(findings, score.coerceIn(0, 100))
}

/** One design-check rule: kind selects the engine check, threshold tunes it. */
public data class DesignRule(
    public val id: String,
    public val kind: String,
    public val severity: DesignSeverity,
    public val threshold: Double,
    public val description: String,
    public val fix: String,
)

/** Design-check rule catalog (own rules, idea 59). */
public object DesignRules {
    public val all: List<DesignRule> =
        listOf(
            DesignRule(
                id = "contrast-aa",
                kind = "contrast-text",
                severity = DesignSeverity.ERROR,
                threshold = 4.5,
                description = "text meets WCAG AA contrast",
                fix = "darken text or lighten background until 4.5:1 (3:1 large)",
            ),
            DesignRule(
                id = "min-font-12",
                kind = "min-font-size",
                severity = DesignSeverity.WARNING,
                threshold = 12.0,
                description = "no text below 12sp",
                fix = "raise to at least 12sp or remove the element",
            ),
            DesignRule(
                id = "touch-target-48",
                kind = "touch-target",
                severity = DesignSeverity.ERROR,
                threshold = 48.0,
                description = "interactive targets at least 48dp",
                fix = "grow the hit area to 48x48dp minimum",
            ),
            DesignRule(
                id = "safe-zones",
                kind = "safe-zone",
                severity = DesignSeverity.ERROR,
                threshold = 0.0,
                description = "text stays out of platform UI zones",
                fix = "move text inside the safe area",
            ),
            DesignRule(
                id = "off-canvas",
                kind = "off-canvas",
                severity = DesignSeverity.ERROR,
                threshold = 0.0,
                description = "nothing renders off-canvas unintentionally",
                fix = "bring the element inside the canvas",
            ),
            DesignRule(
                id = "text-overlap",
                kind = "overlap-text",
                severity = DesignSeverity.ERROR,
                threshold = 4.0,
                description = "text elements do not overlap",
                fix = "reflow so text blocks are disjoint",
            ),
            DesignRule(
                id = "grid-4dp",
                kind = "alignment-grid",
                severity = DesignSeverity.WARNING,
                threshold = 4.0,
                description = "positions snap to the 4dp grid",
                fix = "snap x/y to multiples of 4dp",
            ),
            DesignRule(
                id = "caption-length",
                kind = "max-text-length",
                severity = DesignSeverity.WARNING,
                threshold = 90.0,
                description = "one text element stays scannable",
                fix = "split long text across beats",
            ),
            DesignRule(
                id = "radius-discipline",
                kind = "radius-consistency",
                severity = DesignSeverity.WARNING,
                threshold = 3.0,
                description = "at most 3 corner radii",
                fix = "reuse radius tokens",
            ),
            DesignRule(
                id = "palette-discipline",
                kind = "color-count",
                severity = DesignSeverity.WARNING,
                threshold = 8.0,
                description = "at most 8 distinct colors",
                fix = "derive colors from the palette tokens",
            ),
            DesignRule(
                id = "type-scale-discipline",
                kind = "font-size-count",
                severity = DesignSeverity.WARNING,
                threshold = 6.0,
                description = "at most 6 font sizes",
                fix = "use the modular type scale",
            ),
            DesignRule(
                id = "one-primary",
                kind = "primary-action-count",
                severity = DesignSeverity.WARNING,
                threshold = 1.0,
                description = "one primary action per surface",
                fix = "demote extras to secondary/overflow",
            ),
            DesignRule(
                id = "tokens-valid",
                kind = "token-validity",
                severity = DesignSeverity.ERROR,
                threshold = 0.0,
                description = "token set resolves cleanly",
                fix = "fix dangling aliases/cycles",
            ),
            DesignRule(
                id = "no-blank-text",
                kind = "empty-text",
                severity = DesignSeverity.WARNING,
                threshold = 0.0,
                description = "no blank text elements",
                fix = "remove or fill the element",
            ),
            DesignRule(
                id = "image-aspect",
                kind = "aspect-distortion",
                severity = DesignSeverity.WARNING,
                threshold = 3.0,
                description = "images are not stretched",
                fix = "crop instead of stretching",
            ),
        )

    private val byId: Map<String, DesignRule> = all.associateBy { it.id }

    public fun find(id: String): DesignRule? = byId[id]

    public fun bySeverity(severity: DesignSeverity): List<DesignRule> = all.filter { it.severity == severity }
}

/** Default token set: dark neon-night-leaning factory theme, alias-based. */
public object DefaultDesignTokens {
    public val tokens: List<DesignToken> =
        listOf(
            DesignToken("color.brand.primary", TokenKind.COLOR, "#4CC9F0", "primary brand accent"),
            DesignToken("color.brand.secondary", TokenKind.COLOR, "#FFC300", "secondary brand accent"),
            DesignToken("color.surface.background", TokenKind.COLOR, "#0A1128", "app background"),
            DesignToken("color.surface.card", TokenKind.COLOR, "#131E3A", "card surface"),
            DesignToken("color.text.primary", TokenKind.COLOR, "#F5F7FA", "primary text on dark"),
            DesignToken("color.text.secondary", TokenKind.COLOR, "#B8C2D9", "secondary text on dark"),
            DesignToken("color.semantic.success", TokenKind.COLOR, "#2ECC71", "success"),
            DesignToken("color.semantic.warning", TokenKind.COLOR, "#F39C12", "warning"),
            DesignToken("color.semantic.error", TokenKind.COLOR, "#E74C3C", "error"),
            DesignToken("color.action.primary", TokenKind.COLOR, "{color.brand.primary}", "primary action"),
            DesignToken("color.action.on-primary", TokenKind.COLOR, "#06202E", "text on primary action"),
            DesignToken("spacing.xs", TokenKind.SPACING, "4dp"),
            DesignToken("spacing.sm", TokenKind.SPACING, "8dp"),
            DesignToken("spacing.md", TokenKind.SPACING, "16dp"),
            DesignToken("spacing.lg", TokenKind.SPACING, "24dp"),
            DesignToken("spacing.xl", TokenKind.SPACING, "32dp"),
            DesignToken("radius.sm", TokenKind.RADIUS, "8dp"),
            DesignToken("radius.md", TokenKind.RADIUS, "16dp"),
            DesignToken("radius.lg", TokenKind.RADIUS, "24dp"),
            DesignToken("font.size.caption", TokenKind.FONT_SIZE, "12sp"),
            DesignToken("font.size.body", TokenKind.FONT_SIZE, "16sp"),
            DesignToken("font.size.title", TokenKind.FONT_SIZE, "24sp"),
            DesignToken("font.size.display", TokenKind.FONT_SIZE, "40sp"),
            DesignToken("font.weight.regular", TokenKind.FONT_WEIGHT, "400"),
            DesignToken("font.weight.bold", TokenKind.FONT_WEIGHT, "700"),
            DesignToken("motion.duration.fast", TokenKind.DURATION, "150"),
            DesignToken("motion.duration.normal", TokenKind.DURATION, "300"),
            DesignToken("motion.duration.slow", TokenKind.DURATION, "600"),
            DesignToken("opacity.disabled", TokenKind.OPACITY, "0.38"),
            DesignToken("opacity.scrim", TokenKind.OPACITY, "0.6"),
        )

    public fun tokenSet(): TokenSet = TokenSet(tokens)

    /** Light variant via overrides; aliases follow automatically. */
    public fun lightTokenSet(): TokenSet =
        tokenSet().withOverrides(
            listOf(
                DesignToken("color.surface.background", TokenKind.COLOR, "#F7F9FC"),
                DesignToken("color.surface.card", TokenKind.COLOR, "#FFFFFF"),
                DesignToken("color.text.primary", TokenKind.COLOR, "#101828"),
                DesignToken("color.text.secondary", TokenKind.COLOR, "#475467"),
            ),
        )
}
