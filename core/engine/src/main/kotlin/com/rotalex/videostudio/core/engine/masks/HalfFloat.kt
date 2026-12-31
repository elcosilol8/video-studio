package com.rotalex.videostudio.core.engine.masks

import kotlin.math.abs

/**
 * IEEE 754 binary16 (half float, F16) conversion and arithmetic.
 *
 * HDR pipelines store mattes and adjustment intermediates as F16: values
 * above 1.0 survive (unlike 8-bit), at half the bandwidth of F32. This
 * object implements exact round-to-nearest-even conversion both ways,
 * including subnormals, infinities and NaN, plus the small set of
 * operations mask math needs. Arithmetic is done by widening to Float,
 * which is exact for +, -, * of halves at mask precision and matches how
 * GPU F16 ALUs behave for these ops.
 */
object HalfFloat {
    /** Largest finite half value, 65504. */
    const val MAX_VALUE: Float = 65504.0f

    /** Smallest positive normal half, 2^-14. */
    const val MIN_NORMAL: Float = 6.1035156e-5f

    /** Smallest positive subnormal half, 2^-24. */
    const val MIN_SUBNORMAL: Float = 5.9604645e-8f

    /** Machine epsilon for half, 2^-10. */
    const val EPSILON: Float = 0.0009765625f

    /** Bit pattern of +0. */
    const val ZERO_BITS: Int = 0x0000

    /** Bit pattern of +1. */
    const val ONE_BITS: Int = 0x3C00

    /** Bit pattern of +infinity. */
    const val INFINITY_BITS: Int = 0x7C00

    /** Bit pattern of a quiet NaN. */
    const val NAN_BITS: Int = 0x7E00

    /** Converts a Float to half bits with round-to-nearest-even. */
    fun toBits(value: Float): Int {
        val bits = value.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        val exponent = ((bits ushr 23) and 0xFF) - 127
        val mantissa = bits and 0x7FFFFF
        if (exponent == 128) { // Inf or NaN in float
            return sign or if (mantissa != 0) NAN_BITS else INFINITY_BITS
        }
        if (exponent > 15) return sign or INFINITY_BITS // overflow
        if (exponent >= -14) {
            // Normal half: round mantissa from 23 to 10 bits, ties to even.
            var halfExponent = exponent + 15
            var halfMantissa = mantissa ushr 13
            val remainder = mantissa and 0x1FFF
            if (remainder > 0x1000 || (remainder == 0x1000 && (halfMantissa and 1) == 1)) {
                halfMantissa++
                if (halfMantissa == 0x400) {
                    halfMantissa = 0
                    halfExponent++
                    if (halfExponent >= 31) return sign or INFINITY_BITS
                }
            }
            return sign or (halfExponent shl 10) or halfMantissa
        }
        if (exponent < -24) return sign // underflows to signed zero
        // Subnormal half: implicit leading 1 becomes explicit.
        val fullMantissa = mantissa or 0x800000
        val shift = -14 - exponent
        var halfMantissa = fullMantissa ushr (shift + 13)
        val remainderMask = (1 shl (shift + 13)) - 1
        val remainder = fullMantissa and remainderMask
        val halfway = 1 shl (shift + 12)
        if (remainder > halfway || (remainder == halfway && (halfMantissa and 1) == 1)) {
            halfMantissa++
        }
        return sign or halfMantissa
    }

    /** Converts half bits back to Float, exactly. */
    fun fromBits(half: Int): Float {
        val sign = (half and 0x8000) shl 16
        val exponent = (half ushr 10) and 0x1F
        val mantissa = half and 0x3FF
        val floatBits =
            when {
                exponent == 0 -> {
                    if (mantissa == 0) {
                        sign
                    } else {
                        // Normalise subnormal.
                        var e = -14
                        var m = mantissa
                        while ((m and 0x400) == 0) {
                            m = m shl 1
                            e--
                        }
                        m = m and 0x3FF
                        sign or ((e + 127) shl 23) or (m shl 13)
                    }
                }
                exponent == 31 -> sign or 0x7F800000 or (mantissa shl 13)
                else -> sign or ((exponent - 15 + 127) shl 23) or (mantissa shl 13)
            }
        return Float.fromBits(floatBits)
    }

    /** True when the half bit pattern is NaN. */
    fun isNaN(half: Int): Boolean = ((half ushr 10) and 0x1F) == 31 && (half and 0x3FF) != 0

    /** True when the half bit pattern is infinite. */
    fun isInfinite(half: Int): Boolean = ((half ushr 10) and 0x1F) == 31 && (half and 0x3FF) == 0

    /** True when the half bit pattern is finite. */
    fun isFinite(half: Int): Boolean = ((half ushr 10) and 0x1F) != 31

    /** True when the half bit pattern is subnormal (or zero). */
    fun isSubnormalOrZero(half: Int): Boolean = ((half ushr 10) and 0x1F) == 0

    /** Adds two halves, returning half bits. */
    fun add(
        a: Int,
        b: Int,
    ): Int = toBits(fromBits(a) + fromBits(b))

    /** Subtracts two halves, returning half bits. */
    fun subtract(
        a: Int,
        b: Int,
    ): Int = toBits(fromBits(a) - fromBits(b))

    /** Multiplies two halves, returning half bits. */
    fun multiply(
        a: Int,
        b: Int,
    ): Int = toBits(fromBits(a) * fromBits(b))

    /** Divides two halves, returning half bits. */
    fun divide(
        a: Int,
        b: Int,
    ): Int = toBits(fromBits(a) / fromBits(b))

    /** Negates a half. */
    fun negate(a: Int): Int = a xor 0x8000

    /** Absolute value of a half. */
    fun abs(a: Int): Int = a and 0x7FFF

    /** Linear interpolation between halves, in half precision. */
    fun lerp(
        a: Int,
        b: Int,
        t: Float,
    ): Int {
        val fa = fromBits(a)
        return toBits(fa + (fromBits(b) - fa) * t)
    }

    /** Clamps a half to [minBits, maxBits] (assumes min <= max, no NaN). */
    fun clamp(
        value: Int,
        minBits: Int,
        maxBits: Int,
    ): Int {
        val v = fromBits(value)
        return when {
            v < fromBits(minBits) -> minBits
            v > fromBits(maxBits) -> maxBits
            else -> value
        }
    }

    /** Saturates a half to the 0..1 matte range. */
    fun saturate(value: Int): Int = clamp(value, ZERO_BITS, ONE_BITS)

    /**
     * Quantisation error introduced by storing [value] as half:
     * |value - half(value)|. Zero for exactly representable values.
     */
    fun quantizationError(value: Float): Float = abs(value - fromBits(toBits(value)))

    /** True when [value] is exactly representable as half. */
    fun isExact(value: Float): Boolean = fromBits(toBits(value)) == value

    /** Next representable half above [half] (toward +infinity). */
    fun nextUp(half: Int): Int =
        when {
            isNaN(half) -> half
            half == INFINITY_BITS -> half
            half == 0x8000 -> 0x0001 // -0 -> smallest positive subnormal
            (half and 0x8000) != 0 -> half - 1
            else -> half + 1
        }

    /** Next representable half below [half] (toward -infinity). */
    fun nextDown(half: Int): Int = negate(nextUp(negate(half)))

    /** Packs two halves into one 32-bit word (low = first), as GPUs do. */
    fun pack2(
        a: Int,
        b: Int,
    ): Int = (a and 0xFFFF) or ((b and 0xFFFF) shl 16)

    /** Unpacks the low half of a packed pair. */
    fun unpackLow(packed: Int): Int = packed and 0xFFFF

    /** Unpacks the high half of a packed pair. */
    fun unpackHigh(packed: Int): Int = (packed ushr 16) and 0xFFFF

    /** Converts a whole buffer to half bits. */
    fun convertAll(values: FloatArray): IntArray = IntArray(values.size) { toBits(values[it]) }

    /** Converts a whole buffer of half bits back to floats. */
    fun expandAll(halves: IntArray): FloatArray = FloatArray(halves.size) { fromBits(halves[it]) }

    /**
     * Storage comparison for a matte of [pixels] samples: bytes as F16 vs
     * F32 vs U8, and whether F16 keeps HDR headroom (values > 1).
     */
    fun storageBytes(pixels: Int): Map<String, Long> =
        mapOf(
            "u8" to pixels.toLong(),
            "f16" to pixels * 2L,
            "f32" to pixels * 4L,
        )
}

/** A matte stored as half-float samples, row-major. */
class HalfMatte(
    val width: Int,
    val height: Int,
    val samples: IntArray,
) {
    init {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        require(samples.size == width * height) { "sample count mismatch" }
    }

    /** Sample as Float at ([x], [y]). */
    fun get(
        x: Int,
        y: Int,
    ): Float = HalfFloat.fromBits(samples[y * width + x])

    /** Sets sample at ([x], [y]) from Float, quantising to half. */
    fun set(
        x: Int,
        y: Int,
        value: Float,
    ) {
        samples[y * width + x] = HalfFloat.toBits(value)
    }

    /** Widens the whole matte to FloatArray. */
    fun toFloatArray(): FloatArray = HalfFloat.expandAll(samples)

    /** True when any sample exceeds 1.0 (HDR headroom in use). */
    fun hasHdrValues(): Boolean = samples.any { HalfFloat.fromBits(it) > 1.0f }

    companion object {
        /** Builds a half matte from float samples. */
        fun fromFloats(
            width: Int,
            height: Int,
            values: FloatArray,
        ): HalfMatte = HalfMatte(width, height, HalfFloat.convertAll(values))

        /** Uniform half matte. */
        fun uniform(
            width: Int,
            height: Int,
            value: Float,
        ): HalfMatte = HalfMatte(width, height, IntArray(width * height) { HalfFloat.toBits(value) })
    }
}
