package com.rotalex.videostudio.core.engine.color

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Color difference (number 71, color/HDR/LUT).
 *
 * CIE Lab/LCh conversions (D65 default, D50 supported), Delta E CIE76,
 * CIE94, CIEDE2000 and CMC(l:c), OKLab/OKLCh, and WCAG contrast.
 * CIEDE2000 follows the Sharma/Wu/Dalal formulation and is verified in
 * tests against their published reference pairs.
 */

/** CIE L*a*b* color. */
public data class Lab(
    public val l: Double,
    public val a: Double,
    public val b: Double,
) {
    /** Chroma C*ab. */
    public val chroma: Double get() = sqrt(a * a + b * b)

    /** Hue angle h_ab in degrees 0..360. */
    public val hueDeg: Double
        get() {
            val deg = atan2(b, a) * 180.0 / Math.PI
            return if (deg < 0) deg + 360.0 else deg
        }

    /** Converts to LCh(ab). */
    public fun toLch(): Lch = Lch(l, chroma, hueDeg)
}

/** CIE LCh(ab) color: lightness, chroma, hue degrees. */
public data class Lch(
    public val l: Double,
    public val c: Double,
    public val hDeg: Double,
) {
    /** Converts to Lab. */
    public fun toLab(): Lab {
        val rad = hDeg * Math.PI / 180.0
        return Lab(l, c * cos(rad), c * sin(rad))
    }
}

/** OKLab color. */
public data class OkLab(
    public val l: Double,
    public val a: Double,
    public val b: Double,
) {
    /** OKLCh chroma. */
    public val chroma: Double get() = sqrt(a * a + b * b)

    /** OKLCh hue in degrees 0..360. */
    public val hueDeg: Double
        get() {
            val deg = atan2(b, a) * 180.0 / Math.PI
            return if (deg < 0) deg + 360.0 else deg
        }
}

/** Lab/XYZ conversions and Delta E formulas. Stateless. */
public object DeltaE {
    private fun fLab(t: Double): Double {
        val delta = 6.0 / 29.0
        return if (t > delta * delta * delta) {
            cbrt(t)
        } else {
            t / (3 * delta * delta) + 4.0 / 29.0
        }
    }

    private fun fLabInverse(t: Double): Double {
        val delta = 6.0 / 29.0
        return if (t > delta) {
            t * t * t
        } else {
            3 * delta * delta * (t - 4.0 / 29.0)
        }
    }

    /** XYZ (white Y=1) -> Lab relative to [white]. */
    public fun xyzToLab(
        xyz: Vec3,
        white: Chromaticity = WhitePoint.D65,
    ): Lab {
        val w = white.toXyz()
        val fx = fLab(xyz.x / w.x)
        val fy = fLab(xyz.y / w.y)
        val fz = fLab(xyz.z / w.z)
        return Lab(
            l = 116.0 * fy - 16.0,
            a = 500.0 * (fx - fy),
            b = 200.0 * (fy - fz),
        )
    }

    /** Lab -> XYZ relative to [white]. */
    public fun labToXyz(
        lab: Lab,
        white: Chromaticity = WhitePoint.D65,
    ): Vec3 {
        val w = white.toXyz()
        val fy = (lab.l + 16.0) / 116.0
        val fx = fy + lab.a / 500.0
        val fz = fy - lab.b / 200.0
        return Vec3(
            w.x * fLabInverse(fx),
            w.y * fLabInverse(fy),
            w.z * fLabInverse(fz),
        )
    }

    /** Linear RGB in [space] -> Lab (space white point). */
    public fun linearRgbToLab(
        linear: Vec3,
        space: RgbColorSpace = RgbColorSpace.SRGB,
    ): Lab = xyzToLab(space.toXyz(linear), space.white)

    /** Lab -> linear RGB in [space]. */
    public fun labToLinearRgb(
        lab: Lab,
        space: RgbColorSpace = RgbColorSpace.SRGB,
    ): Vec3 = space.fromXyz(labToXyz(lab, space.white))

    /** sRGB signal (0..1) -> Lab D65. */
    public fun srgbToLab(signal: Vec3): Lab = linearRgbToLab(SrgbTransfer.decodeRgb(signal))

    /** Lab D65 -> sRGB signal (may leave gamut). */
    public fun labToSrgb(lab: Lab): Vec3 = SrgbTransfer.encodeRgb(labToLinearRgb(lab))

    /** CIE76 Delta E (Euclidean in Lab). */
    public fun cie76(
        a: Lab,
        b: Lab,
    ): Double {
        val dl = a.l - b.l
        val da = a.a - b.a
        val db = a.b - b.b
        return sqrt(dl * dl + da * da + db * db)
    }

    /**
     * CIE94 Delta E. [graphicArts] selects kL=1, K1=0.045, K2=0.015;
     * textiles use kL=2, K1=0.048, K2=0.014.
     */
    public fun cie94(
        a: Lab,
        b: Lab,
        graphicArts: Boolean = true,
    ): Double {
        val kL = if (graphicArts) 1.0 else 2.0
        val k1 = if (graphicArts) 0.045 else 0.048
        val k2 = if (graphicArts) 0.015 else 0.014
        val dl = a.l - b.l
        val c1 = a.chroma
        val c2 = b.chroma
        val dc = c1 - c2
        val da = a.a - b.a
        val db = a.b - b.b
        val dh2 = max(0.0, da * da + db * db - dc * dc)
        val sl = 1.0
        val sc = 1.0 + k1 * c1
        val sh = 1.0 + k2 * c1
        val termL = dl / (kL * sl)
        val termC = dc / sc
        val termH = sqrt(dh2) / sh
        return sqrt(termL * termL + termC * termC + termH * termH)
    }

    /** CIEDE2000 Delta E (kL=kC=kH=1). */
    public fun ciede2000(
        a: Lab,
        b: Lab,
    ): Double = ciede2000(a, b, 1.0, 1.0, 1.0)

    /** CIEDE2000 with parametric factors. */
    public fun ciede2000(
        a: Lab,
        b: Lab,
        kL: Double,
        kC: Double,
        kH: Double,
    ): Double {
        val c1 = a.chroma
        val c2 = b.chroma
        val cBar = (c1 + c2) / 2.0
        val cBar7 = cBar.pow(7)
        val g = 0.5 * (1.0 - sqrt(cBar7 / (cBar7 + 25.0.pow(7))))
        val a1p = a.a * (1.0 + g)
        val a2p = b.a * (1.0 + g)
        val c1p = sqrt(a1p * a1p + a.b * a.b)
        val c2p = sqrt(a2p * a2p + b.b * b.b)

        fun hue(
            ap: Double,
            bb: Double,
        ): Double {
            if (ap == 0.0 && bb == 0.0) return 0.0
            val deg = atan2(bb, ap) * 180.0 / Math.PI
            return if (deg < 0) deg + 360.0 else deg
        }
        val h1p = hue(a1p, a.b)
        val h2p = hue(a2p, b.b)
        val dLp = b.l - a.l
        val dCp = c2p - c1p
        val dhp =
            when {
                c1p * c2p == 0.0 -> 0.0
                abs(h2p - h1p) <= 180.0 -> h2p - h1p
                h2p - h1p > 180.0 -> h2p - h1p - 360.0
                else -> h2p - h1p + 360.0
            }
        val dHp =
            2.0 * sqrt(c1p * c2p) *
                sin(dhp * Math.PI / 360.0)
        val lBar = (a.l + b.l) / 2.0
        val cBarP = (c1p + c2p) / 2.0
        val hBarP =
            when {
                c1p * c2p == 0.0 -> h1p + h2p
                abs(h1p - h2p) <= 180.0 -> (h1p + h2p) / 2.0
                h1p + h2p < 360.0 -> (h1p + h2p + 360.0) / 2.0
                else -> (h1p + h2p - 360.0) / 2.0
            }
        val t =
            1.0 -
                0.17 * cos((hBarP - 30.0) * Math.PI / 180.0) +
                0.24 * cos(2.0 * hBarP * Math.PI / 180.0) +
                0.32 * cos((3.0 * hBarP + 6.0) * Math.PI / 180.0) -
                0.20 * cos((4.0 * hBarP - 63.0) * Math.PI / 180.0)
        val dTheta =
            30.0 *
                exp(-((hBarP - 275.0) / 25.0).pow(2))
        val cBarP7 = cBarP.pow(7)
        val rC = 2.0 * sqrt(cBarP7 / (cBarP7 + 25.0.pow(7)))
        val sL =
            1.0 + 0.015 * (lBar - 50.0).pow(2) /
                sqrt(20.0 + (lBar - 50.0).pow(2))
        val sC = 1.0 + 0.045 * cBarP
        val sH = 1.0 + 0.015 * cBarP * t
        val rT = -sin(2.0 * dTheta * Math.PI / 180.0) * rC
        val termL = dLp / (kL * sL)
        val termC = dCp / (kC * sC)
        val termH = dHp / (kH * sH)
        return sqrt(
            termL * termL + termC * termC + termH * termH +
                rT * termC * termH,
        )
    }

    private fun exp(x: Double): Double = kotlin.math.exp(x)

    /**
     * CMC(l:c) Delta E. Common ratios: 2:1 (acceptability) and 1:1
     * (perceptibility). Not symmetric: [reference] is the standard.
     */
    public fun cmc(
        reference: Lab,
        sample: Lab,
        l: Double = 2.0,
        c: Double = 1.0,
    ): Double {
        val c1 = reference.chroma
        val c2 = sample.chroma
        val dl = reference.l - sample.l
        val dc = c1 - c2
        val da = reference.a - sample.a
        val db = reference.b - sample.b
        val dh2 = max(0.0, da * da + db * db - dc * dc)
        val sL =
            if (reference.l < 16.0) {
                0.511
            } else {
                0.0638 * reference.l / (1.0 + 0.0131 * reference.l) + 0.0638
            }
        val sC = 0.0638 * c1 / (1.0 + 0.0131 * c1) + 0.638
        val h1 = reference.hueDeg
        val f = sqrt(c1.pow(4) / (c1.pow(4) + 1900.0))
        val t = 0.56 + abs(0.2 * cos((h1 + 168.0) * Math.PI / 180.0))
        val sH = sC * (f * t + 1.0 - f)
        val termL = dl / (l * sL)
        val termC = dc / (c * sC)
        val termH = sqrt(dh2) / sH
        return sqrt(termL * termL + termC * termC + termH * termH)
    }

    /** Linear sRGB -> OKLab. */
    public fun linearSrgbToOkLab(linear: Vec3): OkLab {
        val l =
            0.4122214708 * linear.x + 0.5363325363 * linear.y +
                0.0514459929 * linear.z
        val m =
            0.2119034982 * linear.x + 0.6806995451 * linear.y +
                0.1073969566 * linear.z
        val s =
            0.0883024619 * linear.x + 0.2817188376 * linear.y +
                0.6299787005 * linear.z
        val lRoot = cbrt(l)
        val mRoot = cbrt(m)
        val sRoot = cbrt(s)
        return OkLab(
            l =
                0.2104542553 * lRoot + 0.7936177850 * mRoot -
                    0.0040720468 * sRoot,
            a =
                1.9779984951 * lRoot - 2.4285922050 * mRoot +
                    0.4505937099 * sRoot,
            b =
                0.0259040371 * lRoot + 0.7827717662 * mRoot -
                    0.8086757660 * sRoot,
        )
    }

    /** OKLab -> linear sRGB. */
    public fun okLabToLinearSrgb(ok: OkLab): Vec3 {
        val lRoot = ok.l + 0.3963377774 * ok.a + 0.2158037573 * ok.b
        val mRoot = ok.l - 0.1055613458 * ok.a - 0.0638541728 * ok.b
        val sRoot = ok.l - 0.0894841775 * ok.a - 1.2914855480 * ok.b
        val l = lRoot * lRoot * lRoot
        val m = mRoot * mRoot * mRoot
        val s = sRoot * sRoot * sRoot
        return Vec3(
            x = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            y = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            z = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
        )
    }

    /** Euclidean distance in OKLab (Delta E OK, ~0.02 = 1 JND-ish). */
    public fun deltaEOk(
        a: OkLab,
        b: OkLab,
    ): Double {
        val dl = a.l - b.l
        val da = a.a - b.a
        val db = a.b - b.b
        return sqrt(dl * dl + da * da + db * db)
    }

    /** WCAG relative luminance of an sRGB signal color. */
    public fun relativeLuminance(srgbSignal: Vec3): Double {
        val linear = SrgbTransfer.decodeRgb(srgbSignal)
        return 0.2126 * linear.x + 0.7152 * linear.y + 0.0722 * linear.z
    }

    /** WCAG contrast ratio between two sRGB signal colors (1..21). */
    public fun contrastRatio(
        a: Vec3,
        b: Vec3,
    ): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val lighter = max(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** True when contrast meets WCAG AA for normal text (4.5:1). */
    public fun meetsWcagAa(
        a: Vec3,
        b: Vec3,
        largeText: Boolean = false,
    ): Boolean = contrastRatio(a, b) >= if (largeText) 3.0 else 4.5

    /** True when contrast meets WCAG AAA for normal text (7:1). */
    public fun meetsWcagAaa(
        a: Vec3,
        b: Vec3,
        largeText: Boolean = false,
    ): Boolean = contrastRatio(a, b) >= if (largeText) 4.5 else 7.0

    /**
     * Perceptual interpretation of a CIEDE2000 value, for reports.
     */
    public fun interpretCiede2000(deltaE: Double): String =
        when {
            deltaE < 0.0 -> "invalid"
            deltaE < 1.0 -> "imperceptible"
            deltaE < 2.0 -> "perceptible through close observation"
            deltaE < 3.5 -> "perceptible at a glance"
            deltaE < 5.0 -> "clearly different"
            else -> "different colors"
        }

    /** Mean CIEDE2000 between paired sample lists (e.g. LUT validation). */
    public fun meanCiede2000(pairs: List<Pair<Lab, Lab>>): Double {
        if (pairs.isEmpty()) return 0.0
        return pairs.sumOf { ciede2000(it.first, it.second) } / pairs.size
    }

    /** Max CIEDE2000 between paired sample lists. */
    public fun maxCiede2000(pairs: List<Pair<Lab, Lab>>): Double = pairs.maxOfOrNull { ciede2000(it.first, it.second) } ?: 0.0

    /**
     * Nearest color in [palette] (Lab) to [target] by CIEDE2000.
     * Returns index to distance.
     */
    public fun nearestInPalette(
        target: Lab,
        palette: List<Lab>,
    ): Pair<Int, Double>? {
        if (palette.isEmpty()) return null
        var bestIndex = 0
        var bestDistance = Double.MAX_VALUE
        palette.forEachIndexed { i, candidate ->
            val d = ciede2000(target, candidate)
            if (d < bestDistance) {
                bestDistance = d
                bestIndex = i
            }
        }
        return bestIndex to bestDistance
    }
}
