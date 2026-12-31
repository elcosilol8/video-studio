package com.rotalex.videostudio.core.engine.color

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Color spaces and matrices (number 71, color/HDR/LUT).
 *
 * RGB spaces are defined by primaries + white point; RGB<->XYZ matrices
 * are derived from those chromaticities (not hard-coded), so sRGB,
 * Rec.709, Rec.2020, Display P3 and custom spaces all go through the
 * same code path. Chromatic adaptation uses Bradford. All math is
 * Double, deterministic, and allocation-light.
 */

/** CIE xy chromaticity. */
public data class Chromaticity(
    public val x: Double,
    public val y: Double,
) {
    init {
        require(y != 0.0) { "chromaticity y must not be zero" }
    }

    /** XYZ tristimulus with Y = 1. */
    public fun toXyz(): Vec3 = Vec3(x / y, 1.0, (1.0 - x - y) / y)
}

/** 3-component vector (RGB, XYZ, Lab...). */
public data class Vec3(
    public val x: Double,
    public val y: Double,
    public val z: Double,
) {
    public operator fun plus(o: Vec3): Vec3 = Vec3(x + o.x, y + o.y, z + o.z)

    public operator fun minus(o: Vec3): Vec3 = Vec3(x - o.x, y - o.y, z - o.z)

    public operator fun times(s: Double): Vec3 = Vec3(x * s, y * s, z * s)

    public operator fun div(s: Double): Vec3 = Vec3(x / s, y / s, z / s)

    /** Dot product. */
    public fun dot(o: Vec3): Double = x * o.x + y * o.y + z * o.z

    /** Euclidean length. */
    public fun length(): Double = sqrt(dot(this))

    /** Component-wise clamp into [lo]..[hi]. */
    public fun clamped(
        lo: Double = 0.0,
        hi: Double = 1.0,
    ): Vec3 =
        Vec3(
            x.coerceIn(lo, hi),
            y.coerceIn(lo, hi),
            z.coerceIn(lo, hi),
        )

    /** True when every component is within [lo]..[hi] (with epsilon). */
    public fun inRange(
        lo: Double = 0.0,
        hi: Double = 1.0,
        eps: Double = 1e-9,
    ): Boolean =
        x >= lo - eps &&
            x <= hi + eps &&
            y >= lo - eps &&
            y <= hi + eps &&
            z >= lo - eps &&
            z <= hi + eps

    /** Largest component. */
    public fun maxComponent(): Double = max(x, max(y, z))

    /** Smallest component. */
    public fun minComponent(): Double = min(x, min(y, z))

    public companion object {
        /** Zero vector. */
        public val ZERO: Vec3 = Vec3(0.0, 0.0, 0.0)

        /** White (1,1,1). */
        public val ONE: Vec3 = Vec3(1.0, 1.0, 1.0)
    }
}

/** Row-major 3x3 matrix. */
public data class Mat3(
    public val m00: Double,
    public val m01: Double,
    public val m02: Double,
    public val m10: Double,
    public val m11: Double,
    public val m12: Double,
    public val m20: Double,
    public val m21: Double,
    public val m22: Double,
) {
    /** Applies the matrix to [v]. */
    public fun apply(v: Vec3): Vec3 =
        Vec3(
            m00 * v.x + m01 * v.y + m02 * v.z,
            m10 * v.x + m11 * v.y + m12 * v.z,
            m20 * v.x + m21 * v.y + m22 * v.z,
        )

    /** Matrix product this * [o] (apply [o] first). */
    public fun times(o: Mat3): Mat3 =
        Mat3(
            m00 * o.m00 + m01 * o.m10 + m02 * o.m20,
            m00 * o.m01 + m01 * o.m11 + m02 * o.m21,
            m00 * o.m02 + m01 * o.m12 + m02 * o.m22,
            m10 * o.m00 + m11 * o.m10 + m12 * o.m20,
            m10 * o.m01 + m11 * o.m11 + m12 * o.m21,
            m10 * o.m02 + m11 * o.m12 + m12 * o.m22,
            m20 * o.m00 + m21 * o.m10 + m22 * o.m20,
            m20 * o.m01 + m21 * o.m11 + m22 * o.m21,
            m20 * o.m02 + m21 * o.m12 + m22 * o.m22,
        )

    /** Determinant. */
    public fun determinant(): Double =
        m00 * (m11 * m22 - m12 * m21) -
            m01 * (m10 * m22 - m12 * m20) +
            m02 * (m10 * m21 - m11 * m20)

    /** Inverse matrix. */
    public fun inverse(): Mat3 {
        val det = determinant()
        require(abs(det) > 1e-15) { "singular matrix" }
        val inv = 1.0 / det
        return Mat3(
            (m11 * m22 - m12 * m21) * inv,
            (m02 * m21 - m01 * m22) * inv,
            (m01 * m12 - m02 * m11) * inv,
            (m12 * m20 - m10 * m22) * inv,
            (m00 * m22 - m02 * m20) * inv,
            (m02 * m10 - m00 * m12) * inv,
            (m10 * m21 - m11 * m20) * inv,
            (m01 * m20 - m00 * m21) * inv,
            (m00 * m11 - m01 * m10) * inv,
        )
    }

    /** Transpose. */
    public fun transposed(): Mat3 =
        Mat3(
            m00,
            m10,
            m20,
            m01,
            m11,
            m21,
            m02,
            m12,
            m22,
        )

    public companion object {
        /** Identity matrix. */
        public val IDENTITY: Mat3 =
            Mat3(
                1.0,
                0.0,
                0.0,
                0.0,
                1.0,
                0.0,
                0.0,
                0.0,
                1.0,
            )

        /** Diagonal matrix. */
        public fun diagonal(
            x: Double,
            y: Double,
            z: Double,
        ): Mat3 =
            Mat3(
                x,
                0.0,
                0.0,
                0.0,
                y,
                0.0,
                0.0,
                0.0,
                z,
            )

        /** Matrix with columns [c0], [c1], [c2]. */
        public fun fromColumns(
            c0: Vec3,
            c1: Vec3,
            c2: Vec3,
        ): Mat3 =
            Mat3(
                c0.x,
                c1.x,
                c2.x,
                c0.y,
                c1.y,
                c2.y,
                c0.z,
                c1.z,
                c2.z,
            )
    }
}

/** Standard white points. */
public object WhitePoint {
    /** D65 (sRGB, Rec.709, Rec.2020, P3-D65). */
    public val D65: Chromaticity = Chromaticity(0.3127, 0.3290)

    /** D50 (print / ICC profile connection space). */
    public val D50: Chromaticity = Chromaticity(0.3457, 0.3585)

    /** D60 (ACES). */
    public val D60: Chromaticity = Chromaticity(0.32168, 0.33767)

    /** Illuminant E (equal energy). */
    public val E: Chromaticity = Chromaticity(1.0 / 3.0, 1.0 / 3.0)
}

/**
 * An RGB color space defined by primaries and white point. Matrices are
 * derived once at construction.
 */
public class RgbColorSpace(
    public val name: String,
    public val red: Chromaticity,
    public val green: Chromaticity,
    public val blue: Chromaticity,
    public val white: Chromaticity,
) {
    /** Linear RGB -> CIE XYZ (white Y = 1). */
    public val rgbToXyz: Mat3 = deriveRgbToXyz()

    /** CIE XYZ -> linear RGB. */
    public val xyzToRgb: Mat3 = rgbToXyz.inverse()

    private fun deriveRgbToXyz(): Mat3 {
        val r = red.toXyz()
        val g = green.toXyz()
        val b = blue.toXyz()
        val w = white.toXyz()
        val primaries = Mat3.fromColumns(r, g, b)
        val scales = primaries.inverse().apply(w)
        return Mat3.fromColumns(
            r * scales.x,
            g * scales.y,
            b * scales.z,
        )
    }

    /** Luminance coefficients (Y row of RGB->XYZ): Kr, Kg, Kb. */
    public fun lumaCoefficients(): Vec3 = Vec3(rgbToXyz.m10, rgbToXyz.m11, rgbToXyz.m12)

    /** Linear RGB to XYZ. */
    public fun toXyz(linearRgb: Vec3): Vec3 = rgbToXyz.apply(linearRgb)

    /** XYZ to linear RGB (may leave gamut; check with [Vec3.inRange]). */
    public fun fromXyz(xyz: Vec3): Vec3 = xyzToRgb.apply(xyz)

    /** True when linear RGB is inside this space's gamut. */
    public fun inGamut(linearRgb: Vec3): Boolean = linearRgb.inRange()

    /** Converts linear RGB from this space to [target] via XYZ. */
    public fun convertTo(
        linearRgb: Vec3,
        target: RgbColorSpace,
    ): Vec3 {
        if (this === target) return linearRgb
        var xyz = toXyz(linearRgb)
        if (white != target.white) {
            xyz = ChromaticAdaptation.bradford(xyz, white, target.white)
        }
        return target.fromXyz(xyz)
    }

    /** Gamut volume relative to Rec.2020 (triangle area in xy). */
    public fun gamutAreaXy(): Double {
        val area =
            abs(
                red.x * (green.y - blue.y) +
                    green.x * (blue.y - red.y) +
                    blue.x * (red.y - green.y),
            ) / 2.0
        return area
    }

    override fun toString(): String = name

    public companion object {
        /** sRGB primaries (same as Rec.709), D65. */
        public val SRGB: RgbColorSpace =
            RgbColorSpace(
                "sRGB",
                Chromaticity(0.64, 0.33),
                Chromaticity(0.30, 0.60),
                Chromaticity(0.15, 0.06),
                WhitePoint.D65,
            )

        /** Rec.709 (same primaries as sRGB, different transfer). */
        public val REC709: RgbColorSpace =
            RgbColorSpace(
                "Rec.709",
                Chromaticity(0.64, 0.33),
                Chromaticity(0.30, 0.60),
                Chromaticity(0.15, 0.06),
                WhitePoint.D65,
            )

        /** Rec.2020 wide gamut, D65. */
        public val REC2020: RgbColorSpace =
            RgbColorSpace(
                "Rec.2020",
                Chromaticity(0.708, 0.292),
                Chromaticity(0.170, 0.797),
                Chromaticity(0.131, 0.046),
                WhitePoint.D65,
            )

        /** Display P3, D65. */
        public val DISPLAY_P3: RgbColorSpace =
            RgbColorSpace(
                "Display P3",
                Chromaticity(0.680, 0.320),
                Chromaticity(0.265, 0.690),
                Chromaticity(0.150, 0.060),
                WhitePoint.D65,
            )

        /** DCI-P3 theatrical, DCI white. */
        public val DCI_P3: RgbColorSpace =
            RgbColorSpace(
                "DCI-P3",
                Chromaticity(0.680, 0.320),
                Chromaticity(0.265, 0.690),
                Chromaticity(0.150, 0.060),
                Chromaticity(0.314, 0.351),
            )

        /** Adobe RGB (1998), D65. */
        public val ADOBE_RGB: RgbColorSpace =
            RgbColorSpace(
                "Adobe RGB",
                Chromaticity(0.64, 0.33),
                Chromaticity(0.21, 0.71),
                Chromaticity(0.15, 0.06),
                WhitePoint.D65,
            )

        /** ProPhoto RGB, D50. */
        public val PROPHOTO: RgbColorSpace =
            RgbColorSpace(
                "ProPhoto",
                Chromaticity(0.7347, 0.2653),
                Chromaticity(0.1596, 0.8404),
                Chromaticity(0.0366, 0.0001),
                WhitePoint.D50,
            )

        /** ACES AP0, D60. */
        public val ACES_AP0: RgbColorSpace =
            RgbColorSpace(
                "ACES AP0",
                Chromaticity(0.7347, 0.2653),
                Chromaticity(0.0000, 1.0000),
                Chromaticity(0.0001, -0.0770),
                WhitePoint.D60,
            )

        /** ACES AP1 (ACEScg), D60. */
        public val ACES_AP1: RgbColorSpace =
            RgbColorSpace(
                "ACES AP1",
                Chromaticity(0.713, 0.293),
                Chromaticity(0.165, 0.830),
                Chromaticity(0.128, 0.044),
                WhitePoint.D60,
            )

        /** All built-in spaces. */
        public fun all(): List<RgbColorSpace> =
            listOf(
                SRGB,
                REC709,
                REC2020,
                DISPLAY_P3,
                DCI_P3,
                ADOBE_RGB,
                PROPHOTO,
                ACES_AP0,
                ACES_AP1,
            )

        /** Built-in space by name (case-insensitive), or null. */
        public fun byName(name: String): RgbColorSpace? = all().firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

/** Chromatic adaptation transforms. */
public object ChromaticAdaptation {
    private val BRADFORD =
        Mat3(
            0.8951,
            0.2664,
            -0.1614,
            -0.7502,
            1.7135,
            0.0367,
            0.0389,
            -0.0685,
            1.0296,
        )

    private val VON_KRIES =
        Mat3(
            0.40024,
            0.70760,
            -0.08081,
            -0.22630,
            1.16532,
            0.04570,
            0.0,
            0.0,
            0.91822,
        )

    private fun adapt(
        xyz: Vec3,
        fromWhite: Chromaticity,
        toWhite: Chromaticity,
        matrix: Mat3,
    ): Vec3 {
        if (fromWhite == toWhite) return xyz
        val srcCone = matrix.apply(fromWhite.toXyz())
        val dstCone = matrix.apply(toWhite.toXyz())
        val scale =
            Mat3.diagonal(
                dstCone.x / srcCone.x,
                dstCone.y / srcCone.y,
                dstCone.z / srcCone.z,
            )
        val transform = matrix.inverse().times(scale).times(matrix)
        return transform.apply(xyz)
    }

    /** Bradford adaptation of XYZ between white points. */
    public fun bradford(
        xyz: Vec3,
        fromWhite: Chromaticity,
        toWhite: Chromaticity,
    ): Vec3 = adapt(xyz, fromWhite, toWhite, BRADFORD)

    /** Von Kries adaptation of XYZ between white points. */
    public fun vonKries(
        xyz: Vec3,
        fromWhite: Chromaticity,
        toWhite: Chromaticity,
    ): Vec3 = adapt(xyz, fromWhite, toWhite, VON_KRIES)

    /** Bradford adaptation matrix between white points. */
    public fun bradfordMatrix(
        fromWhite: Chromaticity,
        toWhite: Chromaticity,
    ): Mat3 {
        val srcCone = BRADFORD.apply(fromWhite.toXyz())
        val dstCone = BRADFORD.apply(toWhite.toXyz())
        val scale =
            Mat3.diagonal(
                dstCone.x / srcCone.x,
                dstCone.y / srcCone.y,
                dstCone.z / srcCone.z,
            )
        return BRADFORD.inverse().times(scale).times(BRADFORD)
    }
}

/** YCbCr conversion with explicit coefficients and range handling. */
public object YCbCr {
    /** Signal range. */
    public enum class Range { LIMITED, FULL }

    /**
     * Linear (or gamma-encoded, caller's choice) RGB -> YCbCr using the
     * luma coefficients of [space]. Output Y in 0..1, Cb/Cr centered 0.
     */
    public fun fromRgb(
        rgb: Vec3,
        space: RgbColorSpace,
    ): Vec3 {
        val k = space.lumaCoefficients()
        val y = k.x * rgb.x + k.y * rgb.y + k.z * rgb.z
        val cb = (rgb.z - y) / (2.0 * (1.0 - k.z))
        val cr = (rgb.x - y) / (2.0 * (1.0 - k.x))
        return Vec3(y, cb, cr)
    }

    /** YCbCr (Y 0..1, Cb/Cr centered 0) -> RGB. */
    public fun toRgb(
        ycbcr: Vec3,
        space: RgbColorSpace,
    ): Vec3 {
        val k = space.lumaCoefficients()
        val y = ycbcr.x
        val r = y + 2.0 * (1.0 - k.x) * ycbcr.z
        val b = y + 2.0 * (1.0 - k.z) * ycbcr.y
        val g = (y - k.x * r - k.z * b) / k.y
        return Vec3(r, g, b)
    }

    /**
     * Quantizes YCbCr to code values at [bitDepth]. Limited range maps
     * Y to 16..235 (8-bit scale), chroma to 16..240 centered 128.
     */
    public fun quantize(
        ycbcr: Vec3,
        bitDepth: Int,
        range: Range,
    ): IntArray {
        require(bitDepth in 8..16) { "bitDepth must be 8..16" }
        val scale = (1 shl (bitDepth - 8)).toDouble()
        val maxCode = (1 shl bitDepth) - 1

        fun clampCode(v: Double): Int = Math.round(v).toInt().coerceIn(0, maxCode)
        return when (range) {
            Range.LIMITED ->
                intArrayOf(
                    clampCode((16.0 + 219.0 * ycbcr.x) * scale),
                    clampCode((128.0 + 224.0 * ycbcr.y) * scale),
                    clampCode((128.0 + 224.0 * ycbcr.z) * scale),
                )
            Range.FULL ->
                intArrayOf(
                    clampCode(ycbcr.x * maxCode),
                    clampCode((ycbcr.y + 0.5) * maxCode),
                    clampCode((ycbcr.z + 0.5) * maxCode),
                )
        }
    }

    /** Inverse of [quantize]. */
    public fun dequantize(
        codes: IntArray,
        bitDepth: Int,
        range: Range,
    ): Vec3 {
        require(codes.size == 3) { "need 3 codes" }
        require(bitDepth in 8..16) { "bitDepth must be 8..16" }
        val scale = (1 shl (bitDepth - 8)).toDouble()
        val maxCode = ((1 shl bitDepth) - 1).toDouble()
        return when (range) {
            Range.LIMITED ->
                Vec3(
                    (codes[0] / scale - 16.0) / 219.0,
                    (codes[1] / scale - 128.0) / 224.0,
                    (codes[2] / scale - 128.0) / 224.0,
                )
            Range.FULL ->
                Vec3(
                    codes[0] / maxCode,
                    codes[1] / maxCode - 0.5,
                    codes[2] / maxCode - 0.5,
                )
        }
    }

    /** Constant-intensity (ICtCp-style) check helper: luma of [rgb]. */
    public fun luma(
        rgb: Vec3,
        space: RgbColorSpace,
    ): Double {
        val k = space.lumaCoefficients()
        return k.x * rgb.x + k.y * rgb.y + k.z * rgb.z
    }
}

/** HSV/HSL helpers over gamma-encoded RGB triplets (0..1). */
public object HsvHsl {
    /** RGB (0..1) -> HSV (h degrees 0..360, s/v 0..1). */
    public fun rgbToHsv(rgb: Vec3): Vec3 {
        val maxC = rgb.maxComponent()
        val minC = rgb.minComponent()
        val delta = maxC - minC
        val hue = hueOf(rgb, maxC, delta)
        val sat = if (maxC == 0.0) 0.0 else delta / maxC
        return Vec3(hue, sat, maxC)
    }

    /** HSV -> RGB (0..1). */
    public fun hsvToRgb(hsv: Vec3): Vec3 {
        val h = ((hsv.x % 360.0) + 360.0) % 360.0
        val c = hsv.z * hsv.y
        val x = c * (1.0 - abs(h / 60.0 % 2.0 - 1.0))
        val m = hsv.z - c
        val base =
            when {
                h < 60 -> Vec3(c, x, 0.0)
                h < 120 -> Vec3(x, c, 0.0)
                h < 180 -> Vec3(0.0, c, x)
                h < 240 -> Vec3(0.0, x, c)
                h < 300 -> Vec3(x, 0.0, c)
                else -> Vec3(c, 0.0, x)
            }
        return base + Vec3(m, m, m)
    }

    /** RGB (0..1) -> HSL (h degrees, s/l 0..1). */
    public fun rgbToHsl(rgb: Vec3): Vec3 {
        val maxC = rgb.maxComponent()
        val minC = rgb.minComponent()
        val delta = maxC - minC
        val lightness = (maxC + minC) / 2.0
        val sat =
            when {
                delta == 0.0 -> 0.0
                lightness > 0.5 -> delta / (2.0 - maxC - minC)
                else -> delta / (maxC + minC)
            }
        return Vec3(hueOf(rgb, maxC, delta), sat, lightness)
    }

    /** HSL -> RGB (0..1). */
    public fun hslToRgb(hsl: Vec3): Vec3 {
        val h = ((hsl.x % 360.0) + 360.0) % 360.0
        val c = (1.0 - abs(2.0 * hsl.z - 1.0)) * hsl.y
        val x = c * (1.0 - abs(h / 60.0 % 2.0 - 1.0))
        val m = hsl.z - c / 2.0
        val base =
            when {
                h < 60 -> Vec3(c, x, 0.0)
                h < 120 -> Vec3(x, c, 0.0)
                h < 180 -> Vec3(0.0, c, x)
                h < 240 -> Vec3(0.0, x, c)
                h < 300 -> Vec3(x, 0.0, c)
                else -> Vec3(c, 0.0, x)
            }
        return base + Vec3(m, m, m)
    }

    private fun hueOf(
        rgb: Vec3,
        maxC: Double,
        delta: Double,
    ): Double {
        if (delta == 0.0) return 0.0
        val hue =
            when (maxC) {
                rgb.x -> 60.0 * (((rgb.y - rgb.z) / delta) % 6.0)
                rgb.y -> 60.0 * ((rgb.z - rgb.x) / delta + 2.0)
                else -> 60.0 * ((rgb.x - rgb.y) / delta + 4.0)
            }
        return ((hue % 360.0) + 360.0) % 360.0
    }
}

/** Signed power: sign(x) * |x|^exp, safe for negative linear values. */
public fun signedPow(
    x: Double,
    exp: Double,
): Double = if (x < 0.0) -abs(x).pow(exp) else x.pow(exp)
