package com.rotalex.videostudio.core.engine.engine2.core

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Color science for the strict engine: sRGB <-> linear, HSL/HSV, OKLab,
 * WCAG contrast, and deterministic palette operations. All conversions are
 * pure functions with published constants; no platform color management is
 * involved, so results are identical everywhere (a CAS identity requirement).
 */

data class Rgba(
    val r: Double,
    val g: Double,
    val b: Double,
    val a: Double = 1.0,
) {
    init {
        require(r in 0.0..1.0 && g in 0.0..1.0 && b in 0.0..1.0 && a in 0.0..1.0) {
            "channel out of [0,1]: ($r,$g,$b,$a)"
        }
    }

    fun toHex(): String {
        fun byte(v: Double): String =
            (v * 255)
                .roundToInt()
                .coerceIn(0, 255)
                .toString(16)
                .padStart(2, '0')
                .uppercase()
        return "#" + byte(r) + byte(g) + byte(b) + if (a < 1.0) byte(a) else ""
    }

    fun withAlpha(alpha: Double): Rgba = copy(a = alpha)

    fun lerp(
        other: Rgba,
        t: Double,
    ): Rgba {
        require(t in 0.0..1.0)
        return Rgba(
            r + (other.r - r) * t,
            g + (other.g - g) * t,
            b + (other.b - b) * t,
            a + (other.a - a) * t,
        )
    }

    /** Lerp in linear light: the physically correct cross-fade. */
    fun lerpLinear(
        other: Rgba,
        t: Double,
    ): Rgba {
        val aLin = ColorScience.srgbToLinear(this)
        val bLin = ColorScience.srgbToLinear(other)
        return ColorScience.linearToSrgb(aLin.lerp(bLin, t).copy(a = a + (other.a - a) * t))
    }

    companion object {
        val BLACK = Rgba(0.0, 0.0, 0.0)
        val WHITE = Rgba(1.0, 1.0, 1.0)
        val TRANSPARENT = Rgba(0.0, 0.0, 0.0, 0.0)

        fun fromHex(hex: String): Rgba? {
            val text = hex.trim().removePrefix("#")
            if (text.length != 6 && text.length != 8) return null
            val value = text.toLongOrNull(16) ?: return null
            return if (text.length == 6) {
                Rgba(
                    ((value shr 16) and 0xFF) / 255.0,
                    ((value shr 8) and 0xFF) / 255.0,
                    (value and 0xFF) / 255.0,
                )
            } else {
                Rgba(
                    ((value shr 24) and 0xFF) / 255.0,
                    ((value shr 16) and 0xFF) / 255.0,
                    ((value shr 8) and 0xFF) / 255.0,
                    (value and 0xFF) / 255.0,
                )
            }
        }

        fun fromBytes(
            r: Int,
            g: Int,
            b: Int,
            a: Int = 255,
        ): Rgba = Rgba(r / 255.0, g / 255.0, b / 255.0, a / 255.0)
    }
}

data class Hsl(
    val h: Double,
    val s: Double,
    val l: Double,
    val a: Double = 1.0,
) {
    init {
        require(h in 0.0..360.0 && s in 0.0..1.0 && l in 0.0..1.0)
    }
}

data class OkLab(
    val l: Double,
    val a: Double,
    val b: Double,
)

object ColorScience {
    fun srgbChannelToLinear(c: Double): Double = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    fun linearChannelToSrgb(c: Double): Double = if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - 0.055

    fun srgbToLinear(color: Rgba): Rgba =
        Rgba(
            srgbChannelToLinear(color.r).coerceIn(0.0, 1.0),
            srgbChannelToLinear(color.g).coerceIn(0.0, 1.0),
            srgbChannelToLinear(color.b).coerceIn(0.0, 1.0),
            color.a,
        )

    fun linearToSrgb(color: Rgba): Rgba =
        Rgba(
            linearChannelToSrgb(color.r.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0),
            linearChannelToSrgb(color.g.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0),
            linearChannelToSrgb(color.b.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0),
            color.a,
        )

    /** Relative luminance (WCAG 2.x), from sRGB. */
    fun luminance(color: Rgba): Double {
        val lin = srgbToLinear(color)
        return 0.2126 * lin.r + 0.7152 * lin.g + 0.0722 * lin.b
    }

    fun contrastRatio(
        a: Rgba,
        b: Rgba,
    ): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val lighter = max(la, lb)
        val darker = min(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun meetsWcagAa(
        foreground: Rgba,
        background: Rgba,
        largeText: Boolean = false,
    ): Boolean = contrastRatio(foreground, background) >= if (largeText) 3.0 else 4.5

    /** Pick black or white text for a background by contrast. */
    fun readableTextOn(background: Rgba): Rgba =
        if (contrastRatio(Rgba.BLACK, background) >= contrastRatio(Rgba.WHITE, background)) {
            Rgba.BLACK
        } else {
            Rgba.WHITE
        }

    fun toHsl(color: Rgba): Hsl {
        val maxC = max(color.r, max(color.g, color.b))
        val minC = min(color.r, min(color.g, color.b))
        val l = (maxC + minC) / 2.0
        if (maxC == minC) return Hsl(0.0, 0.0, l, color.a)
        val d = maxC - minC
        val s = if (l > 0.5) d / (2.0 - maxC - minC) else d / (maxC + minC)
        val h =
            when (maxC) {
                color.r -> 60.0 * (((color.g - color.b) / d) % 6.0)
                color.g -> 60.0 * ((color.b - color.r) / d + 2.0)
                else -> 60.0 * ((color.r - color.g) / d + 4.0)
            }
        return Hsl(if (h < 0) h + 360.0 else h, s, l, color.a)
    }

    fun fromHsl(hsl: Hsl): Rgba {
        val c = (1.0 - abs(2.0 * hsl.l - 1.0)) * hsl.s
        val x = c * (1.0 - abs((hsl.h / 60.0) % 2.0 - 1.0))
        val m = hsl.l - c / 2.0
        val (r, g, b) =
            when {
                hsl.h < 60 -> Triple(c, x, 0.0)
                hsl.h < 120 -> Triple(x, c, 0.0)
                hsl.h < 180 -> Triple(0.0, c, x)
                hsl.h < 240 -> Triple(0.0, x, c)
                hsl.h < 300 -> Triple(x, 0.0, c)
                else -> Triple(c, 0.0, x)
            }
        return Rgba(
            (r + m).coerceIn(0.0, 1.0),
            (g + m).coerceIn(0.0, 1.0),
            (b + m).coerceIn(0.0, 1.0),
            hsl.a,
        )
    }

    /** sRGB -> OKLab (Björn Ottosson matrices). */
    fun toOkLab(color: Rgba): OkLab {
        val lin = srgbToLinear(color)
        val l = 0.4122214708 * lin.r + 0.5363325363 * lin.g + 0.0514459929 * lin.b
        val m = 0.2119034982 * lin.r + 0.6806995451 * lin.g + 0.1073969566 * lin.b
        val s = 0.0883024619 * lin.r + 0.2817188376 * lin.g + 0.6299787005 * lin.b
        val lRoot = cbrt(l)
        val mRoot = cbrt(m)
        val sRoot = cbrt(s)
        return OkLab(
            0.2104542553 * lRoot + 0.7936177850 * mRoot - 0.0040720468 * sRoot,
            1.9779984951 * lRoot - 2.4285922050 * mRoot + 0.4505937099 * sRoot,
            0.0259040371 * lRoot + 0.7827717662 * mRoot - 0.8086757660 * sRoot,
        )
    }

    fun fromOkLab(
        lab: OkLab,
        alpha: Double = 1.0,
    ): Rgba {
        val lRoot = lab.l + 0.3963377774 * lab.a + 0.2158037573 * lab.b
        val mRoot = lab.l - 0.1055613458 * lab.a - 0.0638541728 * lab.b
        val sRoot = lab.l - 0.0894841775 * lab.a - 1.2914855480 * lab.b
        val l = lRoot * lRoot * lRoot
        val m = mRoot * mRoot * mRoot
        val s = sRoot * sRoot * sRoot
        val lin =
            Rgba(
                (+4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s).coerceIn(0.0, 1.0),
                (-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s).coerceIn(0.0, 1.0),
                (-0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s).coerceIn(0.0, 1.0),
                alpha,
            )
        return linearToSrgb(lin)
    }

    /** Perceptual distance in OKLab (Delta E OK). */
    fun deltaE(
        a: Rgba,
        b: Rgba,
    ): Double {
        val la = toOkLab(a)
        val lb = toOkLab(b)
        val dl = la.l - lb.l
        val da = la.a - lb.a
        val db = la.b - lb.b
        return kotlin.math.sqrt(dl * dl + da * da + db * db)
    }

    /** Interpolate in OKLab: perceptually uniform gradient steps. */
    fun lerpOkLab(
        a: Rgba,
        b: Rgba,
        t: Double,
    ): Rgba {
        require(t in 0.0..1.0)
        val la = toOkLab(a)
        val lb = toOkLab(b)
        return fromOkLab(
            OkLab(
                la.l + (lb.l - la.l) * t,
                la.a + (lb.a - la.a) * t,
                la.b + (lb.b - la.b) * t,
            ),
            a.a + (b.a - a.a) * t,
        )
    }

    fun gradient(
        stops: List<Pair<Double, Rgba>>,
        steps: Int,
    ): List<Rgba> {
        require(stops.size >= 2 && steps >= 2)
        val sorted = stops.sortedBy { it.first }
        return (0 until steps).map { i ->
            val t = i.toDouble() / (steps - 1)
            val segment =
                sorted.zipWithNext().firstOrNull { (a, b) -> t in a.first..b.first }
                    ?: sorted.zipWithNext().last()
            val (a, b) = segment
            val local = if (b.first == a.first) 0.0 else (t - a.first) / (b.first - a.first)
            lerpOkLab(a.second, b.second, local.coerceIn(0.0, 1.0))
        }
    }

    /** Deterministic palette from a seed color: hue rotations in HSL. */
    fun palette(
        seed: Rgba,
        count: Int,
        hueStepDegrees: Double = 137.508,
    ): List<Rgba> {
        require(count >= 1)
        val base = toHsl(seed)
        return (0 until count).map { i ->
            if (i == 0) {
                seed
            } else {
                fromHsl(
                    base.copy(
                        h = (base.h + hueStepDegrees * i) % 360.0,
                        l = (0.35 + 0.1 * (i % 4)).coerceIn(0.0, 1.0),
                    ),
                )
            }
        }
    }

    fun quantize(
        color: Rgba,
        levels: Int,
    ): Rgba {
        require(levels >= 2)

        fun q(v: Double): Double = (v * (levels - 1)).roundToInt() / (levels - 1).toDouble()
        return Rgba(q(color.r), q(color.g), q(color.b), color.a)
    }
}
