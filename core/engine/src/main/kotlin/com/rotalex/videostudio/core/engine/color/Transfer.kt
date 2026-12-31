package com.rotalex.videostudio.core.engine.color

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Transfer functions (number 71, color/HDR/LUT).
 *
 * Encode = linear light -> signal, decode = signal -> linear light.
 * PQ (SMPTE ST 2084) is absolute: 1.0 signal = 10,000 cd/m2, and the
 * linear domain here is normalized so 1.0 = 10,000 cd/m2 unless a
 * function says otherwise. HLG (ARIB STD-B67) is scene-referred with
 * the OOTF handled separately. Negative linear values (out of gamut)
 * use signed extensions so round-trips stay exact.
 */

/** A transfer function pair. */
public interface TransferFunction {
    /** Display name. */
    public val name: String

    /** Linear light -> signal. */
    public fun encode(linear: Double): Double

    /** Signal -> linear light. */
    public fun decode(signal: Double): Double

    /** Per-component encode of an RGB triplet. */
    public fun encodeRgb(linear: Vec3): Vec3 =
        Vec3(
            encode(linear.x),
            encode(linear.y),
            encode(linear.z),
        )

    /** Per-component decode of an RGB triplet. */
    public fun decodeRgb(signal: Vec3): Vec3 =
        Vec3(
            decode(signal.x),
            decode(signal.y),
            decode(signal.z),
        )
}

/** Identity (linear light passes through). */
public object LinearTransfer : TransferFunction {
    override val name: String = "linear"

    override fun encode(linear: Double): Double = linear

    override fun decode(signal: Double): Double = signal
}

/** Pure power-law gamma. */
public class GammaTransfer(
    public val gamma: Double,
) : TransferFunction {
    init {
        require(gamma > 0.0) { "gamma must be positive" }
    }

    override val name: String = "gamma $gamma"

    override fun encode(linear: Double): Double = signedPow(linear, 1.0 / gamma)

    override fun decode(signal: Double): Double = signedPow(signal, gamma)
}

/** sRGB piecewise transfer (IEC 61966-2-1). */
public object SrgbTransfer : TransferFunction {
    override val name: String = "sRGB"

    override fun encode(linear: Double): Double {
        val sign = if (linear < 0) -1.0 else 1.0
        val v = abs(linear)
        val encoded =
            if (v <= 0.0031308) {
                12.92 * v
            } else {
                1.055 * v.pow(1.0 / 2.4) - 0.055
            }
        return sign * encoded
    }

    override fun decode(signal: Double): Double {
        val sign = if (signal < 0) -1.0 else 1.0
        val v = abs(signal)
        val linear =
            if (v <= 0.04045) {
                v / 12.92
            } else {
                ((v + 0.055) / 1.055).pow(2.4)
            }
        return sign * linear
    }
}

/**
 * Rec.709 OETF (camera encode) with BT.1886 EOTF (display decode).
 * They are intentionally not exact inverses, matching broadcast practice.
 */
public object Rec709Transfer : TransferFunction {
    override val name: String = "Rec.709/BT.1886"

    /** BT.1886 display gamma. */
    public const val DISPLAY_GAMMA: Double = 2.4

    override fun encode(linear: Double): Double {
        val sign = if (linear < 0) -1.0 else 1.0
        val v = abs(linear)
        val encoded =
            if (v < 0.018) {
                4.5 * v
            } else {
                1.099 * v.pow(0.45) - 0.099
            }
        return sign * encoded
    }

    override fun decode(signal: Double): Double = signedPow(signal, DISPLAY_GAMMA)

    /** Exact inverse of the 709 OETF (for round-trip work). */
    public fun decodeOetfInverse(signal: Double): Double {
        val sign = if (signal < 0) -1.0 else 1.0
        val v = abs(signal)
        val linear =
            if (v < 0.081) {
                v / 4.5
            } else {
                ((v + 0.099) / 1.099).pow(1.0 / 0.45)
            }
        return sign * linear
    }
}

/** Rec.2020 transfer: 10-bit uses the 709 curve, 12-bit refines alpha. */
public object Rec2020Transfer : TransferFunction {
    override val name: String = "Rec.2020"

    override fun encode(linear: Double): Double = Rec709Transfer.encode(linear)

    override fun decode(signal: Double): Double = Rec709Transfer.decode(signal)

    /** 12-bit alpha/beta variant encode. */
    public fun encode12Bit(linear: Double): Double {
        val alpha = 1.0993
        val beta = 0.0181
        val sign = if (linear < 0) -1.0 else 1.0
        val v = abs(linear)
        val encoded =
            if (v < beta) {
                4.5 * v
            } else {
                alpha * v.pow(0.45) - (alpha - 1.0)
            }
        return sign * encoded
    }
}

/**
 * PQ transfer (SMPTE ST 2084). Linear domain normalized: 1.0 = 10,000
 * cd/m2. Use [encodeNits]/[decodeToNits] for absolute luminance.
 */
public object PqTransfer : TransferFunction {
    override val name: String = "PQ (ST 2084)"

    /** Peak luminance PQ can represent, cd/m2. */
    public const val MAX_NITS: Double = 10000.0

    private const val M1 = 2610.0 / 16384.0
    private const val M2 = 2523.0 / 4096.0 * 128.0
    private const val C1 = 3424.0 / 4096.0
    private const val C2 = 2413.0 / 4096.0 * 32.0
    private const val C3 = 2392.0 / 4096.0 * 32.0

    override fun encode(linear: Double): Double {
        if (linear == 0.0) return 0.0 // exact black (formula gives ~7e-7)
        val sign = if (linear < 0) -1.0 else 1.0
        val y = min(abs(linear), 1.0)
        val ym1 = y.pow(M1)
        val numerator = C1 + C2 * ym1
        val denominator = 1.0 + C3 * ym1
        return sign * (numerator / denominator).pow(M2)
    }

    override fun decode(signal: Double): Double {
        val sign = if (signal < 0) -1.0 else 1.0
        val v = min(abs(signal), 1.0)
        val vm2 = v.pow(1.0 / M2)
        val numerator = max(vm2 - C1, 0.0)
        val denominator = C2 - C3 * vm2
        return sign * (numerator / denominator).pow(1.0 / M1)
    }

    /** Encodes absolute luminance in cd/m2 to a PQ signal 0..1. */
    public fun encodeNits(nits: Double): Double = encode(nits / MAX_NITS)

    /** Decodes a PQ signal to absolute luminance in cd/m2. */
    public fun decodeToNits(signal: Double): Double = decode(signal) * MAX_NITS

    /** Signal value for SDR reference white (203 cd/m2, BT.2408). */
    public fun sdrReferenceWhiteSignal(): Double = encodeNits(203.0)
}

/**
 * HLG transfer (ARIB STD-B67). Scene-linear domain: 1.0 = peak scene
 * luminance. The display OOTF is [hlgOotf].
 */
public object HlgTransfer : TransferFunction {
    override val name: String = "HLG (ARIB STD-B67)"

    private const val A = 0.17883277
    private const val B = 1.0 - 4.0 * A

    // c = 0.5 - a * ln(4a); ln(4a) is negative, so c > 0.5.
    private val cValue: Double = 0.5 - A * ln(4.0 * A)

    override fun encode(linear: Double): Double {
        val sign = if (linear < 0) -1.0 else 1.0
        val e = abs(linear)
        val encoded =
            if (e <= 1.0 / 12.0) {
                sqrt(3.0 * e)
            } else {
                A * ln(12.0 * e - B) + cValue
            }
        return sign * encoded
    }

    override fun decode(signal: Double): Double {
        val sign = if (signal < 0) -1.0 else 1.0
        val v = abs(signal)
        val linear =
            if (v <= 0.5) {
                v * v / 3.0
            } else {
                (kotlin.math.exp((v - cValue) / A) + B) / 12.0
            }
        return sign * linear
    }

    /**
     * HLG OOTF: scene linear RGB -> display linear, scaling by
     * Ys^(gamma-1) where gamma depends on display peak luminance.
     */
    public fun hlgOotf(
        sceneLinear: Vec3,
        displayPeakNits: Double = 1000.0,
    ): Vec3 {
        val gamma = hlgGamma(displayPeakNits)
        val ys =
            0.2627 * sceneLinear.x + 0.6780 * sceneLinear.y +
                0.0593 * sceneLinear.z
        if (ys <= 0.0) return sceneLinear
        val scale = displayPeakNits * ys.pow(gamma - 1.0)
        return sceneLinear * scale
    }

    /** HLG system gamma for a display peak luminance. */
    public fun hlgGamma(displayPeakNits: Double): Double = 1.2 + 0.42 * (ln(displayPeakNits / 1000.0) / ln(10.0))

    /** Inverse OOTF: display linear (nits-scaled) -> scene linear. */
    public fun hlgInverseOotf(
        displayLinear: Vec3,
        displayPeakNits: Double = 1000.0,
    ): Vec3 {
        val gamma = hlgGamma(displayPeakNits)
        val yd =
            (
                0.2627 * displayLinear.x + 0.6780 * displayLinear.y +
                    0.0593 * displayLinear.z
            ) / displayPeakNits
        if (yd <= 0.0) return displayLinear / displayPeakNits
        val scale = 1.0 / (displayPeakNits * yd.pow((gamma - 1.0) / gamma))
        return displayLinear * scale
    }
}

/** Log transfer (generic, e.g. camera log curves) with black/white points. */
public class LogTransfer(
    public val blackPoint: Double = 0.0,
    public val whitePoint: Double = 1.0,
    public val slope: Double = 0.25,
) : TransferFunction {
    override val name: String = "log"

    override fun encode(linear: Double): Double {
        val normalized = (linear - blackPoint) / (whitePoint - blackPoint)
        return slope * ln(max(normalized, 1e-9) + 1.0) / ln(2.0)
    }

    override fun decode(signal: Double): Double {
        val normalized = 2.0.pow(signal / slope) - 1.0
        return blackPoint + normalized * (whitePoint - blackPoint)
    }
}

/** Registry of built-in transfer functions by common names. */
public object TransferFunctions {
    /** All built-in transfer functions. */
    public fun all(): List<TransferFunction> =
        listOf(
            LinearTransfer,
            SrgbTransfer,
            Rec709Transfer,
            Rec2020Transfer,
            PqTransfer,
            HlgTransfer,
            GammaTransfer(2.2),
            GammaTransfer(2.4),
        )

    /** Lookup by name/alias (case-insensitive), or null. */
    public fun byName(name: String): TransferFunction? =
        when (name.trim().lowercase()) {
            "linear", "identity" -> LinearTransfer
            "srgb", "iec61966-2-1", "iec61966_2_1" -> SrgbTransfer
            "bt709", "rec709", "rec.709", "bt1886", "bt.1886" ->
                Rec709Transfer
            "bt2020", "rec2020", "rec.2020", "bt2020-10", "bt2020-12" ->
                Rec2020Transfer
            "pq", "smpte2084", "smpte st 2084", "st2084" -> PqTransfer
            "hlg", "arib-std-b67", "arib std-b67" -> HlgTransfer
            "gamma22", "gamma 2.2" -> GammaTransfer(2.2)
            "gamma24", "gamma 2.4" -> GammaTransfer(2.4)
            else -> null
        }

    /** True when [name] denotes an HDR transfer (PQ or HLG). */
    public fun isHdr(name: String): Boolean {
        val tf = byName(name)
        return tf === PqTransfer || tf === HlgTransfer
    }
}

/**
 * Full color pipeline conversion: decode signal in [fromSpace] with
 * [fromTransfer], convert primaries, encode with [toTransfer] into
 * [toSpace]. Gamut handling is the caller's choice (clamp or map).
 */
public fun convertSignal(
    signal: Vec3,
    fromSpace: RgbColorSpace,
    fromTransfer: TransferFunction,
    toSpace: RgbColorSpace,
    toTransfer: TransferFunction,
): Vec3 {
    val linear = fromTransfer.decodeRgb(signal)
    val converted = fromSpace.convertTo(linear, toSpace)
    return toTransfer.encodeRgb(converted)
}

/** Exposure adjustment in stops on linear RGB. */
public fun applyExposureStops(
    linear: Vec3,
    stops: Double,
): Vec3 = linear * 2.0.pow(stops)

/** Converts stops to a linear multiplier. */
public fun stopsToMultiplier(stops: Double): Double = 2.0.pow(stops)

/** Converts a linear multiplier to stops. */
public fun multiplierToStops(multiplier: Double): Double {
    require(multiplier > 0.0) { "multiplier must be positive" }
    return ln(multiplier) / ln(2.0)
}
