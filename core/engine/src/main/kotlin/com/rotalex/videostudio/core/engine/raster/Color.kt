package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Straight (non-premultiplied) 32-bit ARGB color packed as 0xAARRGGBB.
 * The rasterizer composites in premultiplied space; convert at the edges.
 */
data class ArgbColor(
    val argb: Int,
) {
    /** Alpha channel 0..255. */
    val alpha: Int get() = (argb ushr 24) and 0xFF

    /** Red channel 0..255. */
    val red: Int get() = (argb ushr 16) and 0xFF

    /** Green channel 0..255. */
    val green: Int get() = (argb ushr 8) and 0xFF

    /** Blue channel 0..255. */
    val blue: Int get() = argb and 0xFF

    /** Alpha as 0.0..1.0. */
    fun alphaF(): Double = alpha / 255.0

    /** Red as 0.0..1.0 (straight). */
    fun redF(): Double = red / 255.0

    /** Green as 0.0..1.0 (straight). */
    fun greenF(): Double = green / 255.0

    /** Blue as 0.0..1.0 (straight). */
    fun blueF(): Double = blue / 255.0

    /** True when fully opaque. */
    fun isOpaque(): Boolean = alpha == 255

    /** True when fully transparent (RGB is then meaningless). */
    fun isTransparent(): Boolean = alpha == 0

    /** Copy with a new alpha channel (0..255, clamped). */
    fun withAlpha(newAlpha: Int): ArgbColor = ArgbColor((newAlpha.coerceIn(0, 255) shl 24) or (argb and 0x00FFFFFF))

    /** Copy with alpha scaled by [factor] (0..1, clamped). */
    fun withAlphaFactor(factor: Double): ArgbColor = withAlpha((alpha * clamp01(factor)).roundToInt())

    /** Copy with new RGB, keeping alpha. */
    fun withRgb(
        r: Int,
        g: Int,
        b: Int,
    ): ArgbColor = rgba(r, g, b, alpha)

    /** Premultiplied packed int: each RGB channel scaled by alpha. */
    fun toPremultipliedInt(): Int {
        val a = alpha
        if (a == 255) return argb
        if (a == 0) return 0
        val r = (red * a + 127) / 255
        val g = (green * a + 127) / 255
        val b = (blue * a + 127) / 255
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Relative luminance (Rec. 709 coefficients on gamma-encoded values). */
    fun luminance(): Double = 0.2126 * redF() + 0.7152 * greenF() + 0.0722 * blueF()

    /** Perceived lightness approximation, sqrt of luminance. */
    fun lightness(): Double = kotlin.math.sqrt(luminance())

    /** WCAG contrast ratio against [other], 1.0..21.0. */
    fun contrastRatio(other: ArgbColor): Double {
        fun linear(c: Double): Double = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

        fun lum(color: ArgbColor): Double =
            0.2126 * linear(color.redF()) +
                0.7152 * linear(color.greenF()) +
                0.0722 * linear(color.blueF())
        val l1 = lum(this)
        val l2 = lum(other)
        val hi = max(l1, l2)
        val lo = min(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    /** Linear interpolation in straight space; use [lerpPremultiplied] for compositing fades. */
    fun lerp(
        other: ArgbColor,
        t: Double,
    ): ArgbColor {
        val k = clamp01(t)
        return rgba(
            lerpDouble(red.toDouble(), other.red.toDouble(), k).roundToInt(),
            lerpDouble(green.toDouble(), other.green.toDouble(), k).roundToInt(),
            lerpDouble(blue.toDouble(), other.blue.toDouble(), k).roundToInt(),
            lerpDouble(alpha.toDouble(), other.alpha.toDouble(), k).roundToInt(),
        )
    }

    /** Interpolation in premultiplied space; avoids dark fringes through transparency. */
    fun lerpPremultiplied(
        other: ArgbColor,
        t: Double,
    ): ArgbColor {
        val k = clamp01(t)
        val a = lerpDouble(alphaF(), other.alphaF(), k)
        if (a <= 0.0) return TRANSPARENT
        val r = lerpDouble(redF() * alphaF(), other.redF() * other.alphaF(), k) / a
        val g = lerpDouble(greenF() * alphaF(), other.greenF() * other.alphaF(), k) / a
        val b = lerpDouble(blueF() * alphaF(), other.blueF() * other.alphaF(), k) / a
        return fromFloats(r, g, b, a)
    }

    /** Inverted RGB, alpha kept. */
    fun inverted(): ArgbColor = rgba(255 - red, 255 - green, 255 - blue, alpha)

    /** Grayscale version using luminance. */
    fun grayscale(): ArgbColor {
        val v = (luminance() * 255.0).roundToInt()
        return rgba(v, v, v, alpha)
    }

    /** Channel-wise multiply (modulate), alpha multiplied too. */
    fun modulate(other: ArgbColor): ArgbColor =
        rgba(
            red * other.red / 255,
            green * other.green / 255,
            blue * other.blue / 255,
            alpha * other.alpha / 255,
        )

    /** Lightened toward white by [amount] (0..1). */
    fun lighten(amount: Double): ArgbColor = lerp(WHITE.withAlpha(alpha), amount)

    /** Darkened toward black by [amount] (0..1). */
    fun darken(amount: Double): ArgbColor = lerp(BLACK.withAlpha(alpha), amount)

    /** HSL representation: hue 0..360, saturation/lightness 0..1. */
    fun toHsl(): Hsl {
        val r = redF()
        val g = greenF()
        val b = blueF()
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2.0
        if (mx == mn) return Hsl(0.0, 0.0, l, alphaF())
        val d = mx - mn
        val s = if (l > 0.5) d / (2.0 - mx - mn) else d / (mx + mn)
        return Hsl(hueOf(r, g, b, mx, d), s, l, alphaF())
    }

    /** HSV representation: hue 0..360, saturation/value 0..1. */
    fun toHsv(): Hsv {
        val r = redF()
        val g = greenF()
        val b = blueF()
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        val s = if (mx == 0.0) 0.0 else d / mx
        val h = if (d == 0.0) 0.0 else hueOf(r, g, b, mx, d)
        return Hsv(h, s, mx, alphaF())
    }

    /** "#AARRGGBB" uppercase hex. */
    fun toHexString(): String {
        val digits = "0123456789ABCDEF"
        val sb = StringBuilder(9)
        sb.append('#')
        for (shift in 28 downTo 0 step 4) {
            sb.append(digits[(argb ushr shift) and 0xF])
        }
        return sb.toString()
    }

    companion object {
        val TRANSPARENT = ArgbColor(0)
        val BLACK = ArgbColor(0xFF000000.toInt())
        val WHITE = ArgbColor(0xFFFFFFFF.toInt())
        val RED = ArgbColor(0xFFFF0000.toInt())
        val GREEN = ArgbColor(0xFF00FF00.toInt())
        val BLUE = ArgbColor(0xFF0000FF.toInt())
        val YELLOW = ArgbColor(0xFFFFFF00.toInt())
        val CYAN = ArgbColor(0xFF00FFFF.toInt())
        val MAGENTA = ArgbColor(0xFFFF00FF.toInt())
        val GRAY = ArgbColor(0xFF808080.toInt())
        val LIGHT_GRAY = ArgbColor(0xFFD3D3D3.toInt())
        val DARK_GRAY = ArgbColor(0xFF404040.toInt())
        val ORANGE = ArgbColor(0xFFFFA500.toInt())
        val PURPLE = ArgbColor(0xFF800080.toInt())
        val PINK = ArgbColor(0xFFFFC0CB.toInt())
        val BROWN = ArgbColor(0xFFA52A2A.toInt())
        val NAVY = ArgbColor(0xFF000080.toInt())
        val TEAL = ArgbColor(0xFF008080.toInt())
        val LIME = ArgbColor(0xFF00FF00.toInt())
        val GOLD = ArgbColor(0xFFFFD700.toInt())
        val SILVER = ArgbColor(0xFFC0C0C0.toInt())

        /** Opaque color from 0..255 channels (clamped). */
        fun rgb(
            r: Int,
            g: Int,
            b: Int,
        ): ArgbColor = rgba(r, g, b, 255)

        /** Color from 0..255 channels (clamped). */
        fun rgba(
            r: Int,
            g: Int,
            b: Int,
            a: Int,
        ): ArgbColor =
            ArgbColor(
                (a.coerceIn(0, 255) shl 24) or
                    (r.coerceIn(0, 255) shl 16) or
                    (g.coerceIn(0, 255) shl 8) or
                    b.coerceIn(0, 255),
            )

        /** Color from 0.0..1.0 float channels (clamped). */
        fun fromFloats(
            r: Double,
            g: Double,
            b: Double,
            a: Double,
        ): ArgbColor =
            rgba(
                (clamp01(r) * 255.0).roundToInt(),
                (clamp01(g) * 255.0).roundToInt(),
                (clamp01(b) * 255.0).roundToInt(),
                (clamp01(a) * 255.0).roundToInt(),
            )

        /** Straight color from a premultiplied packed int. */
        fun fromPremultipliedInt(packed: Int): ArgbColor {
            val a = (packed ushr 24) and 0xFF
            if (a == 0) return TRANSPARENT
            if (a == 255) return ArgbColor(packed)

            fun un(c: Int): Int = min(255, (c * 255 + a / 2) / a)
            return rgba(
                un((packed ushr 16) and 0xFF),
                un((packed ushr 8) and 0xFF),
                un(packed and 0xFF),
                a,
            )
        }

        /** Parses "#RGB", "#RRGGBB" or "#AARRGGBB"; throws on malformed input. */
        fun parseHex(text: String): ArgbColor {
            val s = text.trim().removePrefix("#")

            fun digit(ch: Char): Int {
                val v = ch.digitToIntOrNull(16)
                require(v != null) { "invalid hex color: $text" }
                return v
            }
            return when (s.length) {
                3 -> rgb(digit(s[0]) * 17, digit(s[1]) * 17, digit(s[2]) * 17)
                6 -> {
                    var v = 0
                    for (ch in s) v = v * 16 + digit(ch)
                    ArgbColor(0xFF000000.toInt() or v)
                }
                8 -> {
                    var v = 0L
                    for (ch in s) v = v * 16 + digit(ch)
                    ArgbColor(v.toInt())
                }
                else -> throw IllegalArgumentException("invalid hex color: $text")
            }
        }

        /** Color from HSL (hue degrees, saturation/lightness/alpha 0..1). */
        fun fromHsl(hsl: Hsl): ArgbColor {
            val h = ((hsl.hue % 360.0) + 360.0) % 360.0
            val s = clamp01(hsl.saturation)
            val l = clamp01(hsl.lightness)
            val c = (1.0 - abs(2.0 * l - 1.0)) * s
            val x = c * (1.0 - abs((h / 60.0) % 2.0 - 1.0))
            val m = l - c / 2.0
            val (r, g, b) = hueSector(h, c, x)
            return fromFloats(r + m, g + m, b + m, hsl.alpha)
        }

        /** Color from HSV (hue degrees, saturation/value/alpha 0..1). */
        fun fromHsv(hsv: Hsv): ArgbColor {
            val h = ((hsv.hue % 360.0) + 360.0) % 360.0
            val s = clamp01(hsv.saturation)
            val v = clamp01(hsv.value)
            val c = v * s
            val x = c * (1.0 - abs((h / 60.0) % 2.0 - 1.0))
            val m = v - c
            val (r, g, b) = hueSector(h, c, x)
            return fromFloats(r + m, g + m, b + m, hsv.alpha)
        }
    }
}

private fun hueOf(
    r: Double,
    g: Double,
    b: Double,
    mx: Double,
    d: Double,
): Double {
    val h =
        when (mx) {
            r -> 60.0 * (((g - b) / d) % 6.0)
            g -> 60.0 * ((b - r) / d + 2.0)
            else -> 60.0 * ((r - g) / d + 4.0)
        }
    return if (h < 0.0) h + 360.0 else h
}

private fun hueSector(
    h: Double,
    c: Double,
    x: Double,
): Triple<Double, Double, Double> =
    when {
        h < 60.0 -> Triple(c, x, 0.0)
        h < 120.0 -> Triple(x, c, 0.0)
        h < 180.0 -> Triple(0.0, c, x)
        h < 240.0 -> Triple(0.0, x, c)
        h < 300.0 -> Triple(x, 0.0, c)
        else -> Triple(c, 0.0, x)
    }

/** HSL color: hue degrees 0..360, saturation/lightness/alpha 0..1. */
data class Hsl(
    val hue: Double,
    val saturation: Double,
    val lightness: Double,
    val alpha: Double = 1.0,
) {
    /** Converts to ARGB. */
    fun toArgb(): ArgbColor = ArgbColor.fromHsl(this)

    /** Hue rotated by [degrees]. */
    fun rotateHue(degrees: Double): Hsl = copy(hue = hue + degrees)

    /** Complementary color (hue + 180). */
    fun complement(): Hsl = rotateHue(180.0)
}

/** HSV color: hue degrees 0..360, saturation/value/alpha 0..1. */
data class Hsv(
    val hue: Double,
    val saturation: Double,
    val value: Double,
    val alpha: Double = 1.0,
) {
    /** Converts to ARGB. */
    fun toArgb(): ArgbColor = ArgbColor.fromHsv(this)
}

/** One gradient stop; [offset] is 0..1 along the gradient. */
data class GradientStop(
    val offset: Double,
    val color: ArgbColor,
) {
    init {
        require(offset in 0.0..1.0) { "gradient stop offset out of range: $offset" }
    }
}

/**
 * Samples a stop list at [t] (clamped). Stops need not be sorted on input;
 * sampling sorts a copy. Interpolation is premultiplied.
 */
fun sampleGradientStops(
    stops: List<GradientStop>,
    t: Double,
): ArgbColor {
    require(stops.isNotEmpty()) { "gradient needs at least one stop" }
    if (stops.size == 1) return stops[0].color
    val sorted = stops.sortedBy { it.offset }
    val k = clamp01(t)
    if (k <= sorted.first().offset) return sorted.first().color
    if (k >= sorted.last().offset) return sorted.last().color
    for (i in 0 until sorted.size - 1) {
        val a = sorted[i]
        val b = sorted[i + 1]
        if (k in a.offset..b.offset) {
            val span = b.offset - a.offset
            val local = if (span == 0.0) 0.0 else (k - a.offset) / span
            return a.color.lerpPremultiplied(b.color, local)
        }
    }
    return sorted.last().color
}

/** Validates a stop list, returning human-readable problems (empty when valid). */
fun validateGradientStops(stops: List<GradientStop>): List<String> {
    val problems = mutableListOf<String>()
    if (stops.isEmpty()) problems.add("gradient has no stops")
    if (stops.size == 1) problems.add("gradient has a single stop; use a solid brush")
    val offsets = stops.map { it.offset }
    if (offsets.distinct().size != offsets.size) {
        problems.add("gradient has duplicate stop offsets (hard edge); allowed but check intent")
    }
    if (offsets != offsets.sorted()) problems.add("gradient stops are not sorted by offset")
    return problems
}

/** Evenly spaced stops from [colors]. */
fun evenStops(colors: List<ArgbColor>): List<GradientStop> {
    require(colors.isNotEmpty()) { "no colors" }
    if (colors.size == 1) return listOf(GradientStop(0.0, colors[0]))
    return colors.mapIndexed { i, c -> GradientStop(i.toDouble() / (colors.size - 1), c) }
}
