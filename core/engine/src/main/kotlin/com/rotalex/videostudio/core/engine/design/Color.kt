package com.rotalex.videostudio.core.engine.design

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * An sRGB color with 8-bit channels. All design rules that measure color
 * (contrast, neutrality, gradient hue) go through this type so the math is
 * defined exactly once and is testable without any rendering backend.
 */
public data class RgbColor(
    public val red: Int,
    public val green: Int,
    public val blue: Int,
) {
    init {
        require(red in 0..255) { "red channel out of range: $red" }
        require(green in 0..255) { "green channel out of range: $green" }
        require(blue in 0..255) { "blue channel out of range: $blue" }
    }

    /** Uppercase `#RRGGBB` form, the canonical spelling in recipes and reports. */
    public fun toHex(): String = "#%02X%02X%02X".format(red, green, blue)

    /** WCAG 2.x relative luminance in `0.0..1.0`. */
    public fun relativeLuminance(): Double {
        fun linearize(channel: Int): Double {
            val srgb = channel / 255.0
            return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(red) + 0.7152 * linearize(green) + 0.0722 * linearize(blue)
    }

    /** WCAG contrast ratio against [other], in `1.0..21.0`, order independent. */
    public fun contrastRatio(other: RgbColor): Double {
        val mine = relativeLuminance()
        val theirs = other.relativeLuminance()
        val lighter = max(mine, theirs)
        val darker = min(mine, theirs)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** HSL decomposition; hue in degrees `0.0..<360.0`, saturation/lightness in `0.0..1.0`. */
    public fun toHsl(): Hsl {
        val r = red / 255.0
        val g = green / 255.0
        val b = blue / 255.0
        val maxChannel = max(r, max(g, b))
        val minChannel = min(r, min(g, b))
        val lightness = (maxChannel + minChannel) / 2.0
        val delta = maxChannel - minChannel
        if (delta == 0.0) return Hsl(hueDegrees = 0.0, saturation = 0.0, lightness = lightness)
        val saturation =
            if (lightness > 0.5) delta / (2.0 - maxChannel - minChannel) else delta / (maxChannel + minChannel)
        val hue =
            when (maxChannel) {
                r -> 60.0 * (((g - b) / delta) % 6.0)
                g -> 60.0 * (((b - r) / delta) + 2.0)
                else -> 60.0 * (((r - g) / delta) + 4.0)
            }
        return Hsl(hueDegrees = (hue + 360.0) % 360.0, saturation = saturation, lightness = lightness)
    }

    /** True when saturation is at or below [maxSaturation]; grays and near-grays are neutrals. */
    public fun isNeutral(maxSaturation: Double = DEFAULT_NEUTRAL_SATURATION): Boolean = toHsl().saturation <= maxSaturation

    /** Linear blend toward [other]; [fraction] `0.0` keeps this color, `1.0` yields [other]. */
    public fun blend(
        other: RgbColor,
        fraction: Double,
    ): RgbColor {
        require(fraction in 0.0..1.0) { "blend fraction out of range: $fraction" }

        fun mix(
            a: Int,
            b: Int,
        ): Int = (a + (b - a) * fraction).roundToInt().coerceIn(0, 255)
        return RgbColor(mix(red, other.red), mix(green, other.green), mix(blue, other.blue))
    }

    /** Moves lightness toward white by [fraction] of the remaining distance. */
    public fun lighten(fraction: Double): RgbColor = blend(WHITE, fraction)

    /** Moves lightness toward black by [fraction] of the remaining distance. */
    public fun darken(fraction: Double): RgbColor = blend(BLACK, fraction)

    /** Scales HSL saturation by [factor], clamped to the representable range. */
    public fun withSaturationFactor(factor: Double): RgbColor {
        require(factor >= 0.0) { "saturation factor must be >= 0: $factor" }
        val hsl = toHsl()
        return fromHsl(hsl.copy(saturation = (hsl.saturation * factor).coerceIn(0.0, 1.0)))
    }

    /**
     * Returns this color with saturation capped at [maxSaturation], keeping
     * hue and lightness. Derived neutrals go through here so a blend of a
     * saturated ground toward ink still counts as neutral under D-02.
     */
    public fun asNeutral(maxSaturation: Double = 0.08): RgbColor {
        val hsl = toHsl()
        return if (hsl.saturation <= maxSaturation) {
            this
        } else {
            fromHsl(hsl.copy(saturation = maxSaturation))
        }
    }

    /** Euclidean distance in RGB space, `0.0..441.67`; used for near-duplicate token merging. */
    public fun distanceTo(other: RgbColor): Double {
        val dr = (red - other.red).toDouble()
        val dg = (green - other.green).toDouble()
        val db = (blue - other.blue).toDouble()
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
    }

    /** Smallest angular distance between hues, `0.0..180.0` degrees. */
    public fun hueDistanceTo(other: RgbColor): Double {
        val diff = abs(toHsl().hueDegrees - other.toHsl().hueDegrees) % 360.0
        return min(diff, 360.0 - diff)
    }

    public companion object {
        public val BLACK: RgbColor = RgbColor(0, 0, 0)
        public val WHITE: RgbColor = RgbColor(255, 255, 255)

        /** Saturation ceiling below which a color counts as a derived neutral (rule D-02). */
        public const val DEFAULT_NEUTRAL_SATURATION: Double = 0.12

        /**
         * Parses `#RGB`, `#RRGGBB` and the same without `#`. Returns null instead of
         * throwing so parsers can report the offending token with its line number.
         */
        public fun parseOrNull(text: String): RgbColor? {
            val hex = text.trim().removePrefix("#")
            if (hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
            return when (hex.length) {
                3 ->
                    RgbColor(
                        red = hex[0].toString().repeat(2).toInt(16),
                        green = hex[1].toString().repeat(2).toInt(16),
                        blue = hex[2].toString().repeat(2).toInt(16),
                    )
                6 ->
                    RgbColor(
                        red = hex.substring(0, 2).toInt(16),
                        green = hex.substring(2, 4).toInt(16),
                        blue = hex.substring(4, 6).toInt(16),
                    )
                else -> null
            }
        }

        /** Parses or throws [IllegalArgumentException] naming the bad token. */
        public fun parse(text: String): RgbColor = parseOrNull(text) ?: throw IllegalArgumentException("not a hex color: '$text'")

        /** Builds a color from HSL; hue wraps, saturation/lightness are clamped. */
        public fun fromHsl(hsl: Hsl): RgbColor {
            val hue = ((hsl.hueDegrees % 360.0) + 360.0) % 360.0
            val saturation = hsl.saturation.coerceIn(0.0, 1.0)
            val lightness = hsl.lightness.coerceIn(0.0, 1.0)
            val chroma = (1.0 - abs(2.0 * lightness - 1.0)) * saturation
            val x = chroma * (1.0 - abs((hue / 60.0) % 2.0 - 1.0))
            val m = lightness - chroma / 2.0
            val (r, g, b) =
                when {
                    hue < 60.0 -> Triple(chroma, x, 0.0)
                    hue < 120.0 -> Triple(x, chroma, 0.0)
                    hue < 180.0 -> Triple(0.0, chroma, x)
                    hue < 240.0 -> Triple(0.0, x, chroma)
                    hue < 300.0 -> Triple(x, 0.0, chroma)
                    else -> Triple(chroma, 0.0, x)
                }

            fun channel(value: Double): Int = ((value + m) * 255.0).roundToInt().coerceIn(0, 255)
            return RgbColor(channel(r), channel(g), channel(b))
        }
    }
}

/** HSL triple; see [RgbColor.toHsl]. */
public data class Hsl(
    public val hueDegrees: Double,
    public val saturation: Double,
    public val lightness: Double,
)

/**
 * A linear gradient declaration. Only the stops matter for design rules:
 * gradient text is banned outright (D-03) and a violet-to-blue background
 * gradient is banned by hue, whatever the angle.
 */
public data class GradientSpec(
    public val stops: List<RgbColor>,
    public val angleDegrees: Double = 135.0,
) {
    init {
        require(stops.size >= 2) { "a gradient needs at least two stops, got ${stops.size}" }
    }

    /**
     * True when every saturated stop sits in the violet-blue hue band
     * (roughly 230-300 degrees) and at least one stop is clearly saturated.
     * Neutral stops do not rescue the gradient; they are not the signal.
     */
    public fun isVioletBlue(): Boolean {
        val saturated = stops.filter { !it.isNeutral() }
        if (saturated.isEmpty()) return false
        return saturated.all { stop ->
            val hue = stop.toHsl().hueDegrees
            hue in VIOLET_BLUE_MIN_HUE..VIOLET_BLUE_MAX_HUE
        }
    }

    /** Mean stop color; used when a gradient must be flattened to a solid (distill). */
    public fun averageColor(): RgbColor {
        val r = stops.sumOf { it.red } / stops.size
        val g = stops.sumOf { it.green } / stops.size
        val b = stops.sumOf { it.blue } / stops.size
        return RgbColor(r, g, b)
    }

    public companion object {
        public const val VIOLET_BLUE_MIN_HUE: Double = 215.0
        public const val VIOLET_BLUE_MAX_HUE: Double = 305.0
    }
}

/**
 * Finds the smallest blend of [foreground] toward black or white that reaches
 * [targetRatio] against [background], preferring the direction that needs the
 * smaller move. Returns the original color when it already passes, and null
 * when even pure black/white cannot reach the target (mid-luminance ground).
 * Used by the harden/quiet adjustments so fixes are minimal, not resets.
 */
public fun adjustForContrast(
    foreground: RgbColor,
    background: RgbColor,
    targetRatio: Double,
): RgbColor? {
    if (foreground.contrastRatio(background) >= targetRatio) return foreground
    var best: RgbColor? = null
    var bestFraction = Double.MAX_VALUE
    for (pole in listOf(RgbColor.BLACK, RgbColor.WHITE)) {
        if (pole.contrastRatio(background) < targetRatio) continue
        var low = 0.0
        var high = 1.0
        repeat(24) {
            val mid = (low + high) / 2.0
            if (foreground.blend(pole, mid).contrastRatio(background) >= targetRatio) {
                high = mid
            } else {
                low = mid
            }
        }
        if (high < bestFraction) {
            bestFraction = high
            best = foreground.blend(pole, high)
        }
    }
    return best
}

/** Formats a ratio the way reports show it, e.g. `4.53:1`. Locale independent. */
public fun formatRatio(ratio: Double): String {
    val rounded = (ratio * 100.0).roundToInt() / 100.0
    val whole = rounded.toInt()
    val hundredths = ((rounded - whole) * 100.0).roundToInt()
    return "$whole.${hundredths.toString().padStart(2, '0')}:1"
}
