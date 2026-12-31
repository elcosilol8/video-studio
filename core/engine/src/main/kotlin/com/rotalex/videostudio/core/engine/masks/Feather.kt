package com.rotalex.videostudio.core.engine.masks

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Feather falloff profile across a mask edge. */
enum class FeatherProfile { LINEAR, SMOOTH, GAUSSIAN, COSINE }

/**
 * Mask feathering: turning signed distance (or a hard matte) into soft
 * coverage, and blurring mattes separably.
 *
 * Analytic feather from SDF is preferred (exact, resolution independent).
 * Raster feather uses a separable box blur iterated to approximate a
 * Gaussian, which is O(w*h) regardless of radius thanks to prefix sums.
 */
object Feather {
    /**
     * Coverage for a point at signed [distancePx] from the edge
     * (negative inside) with feather width [featherPx]. The feather is
     * centred on the edge: half inside, half outside.
     */
    fun coverageFromDistance(
        distancePx: Double,
        featherPx: Double,
        profile: FeatherProfile = FeatherProfile.SMOOTH,
    ): Double {
        if (featherPx <= 0.0) return if (distancePx <= 0.0) 1.0 else 0.0
        val t = (0.5 - distancePx / featherPx).coerceIn(0.0, 1.0)
        return when (profile) {
            FeatherProfile.LINEAR -> t
            FeatherProfile.SMOOTH -> t * t * (3.0 - 2.0 * t)
            FeatherProfile.COSINE -> 0.5 - 0.5 * kotlin.math.cos(Math.PI * t)
            FeatherProfile.GAUSSIAN -> {
                // Error-function approximation via tanh shape, matched so
                // t=0 -> ~0.02 and t=1 -> ~0.98 before clamping ends.
                val x = (t - 0.5) * 3.0
                (0.5 + 0.5 * tanhApprox(x)).coerceIn(0.0, 1.0)
            }
        }
    }

    private fun tanhApprox(x: Double): Double {
        val e = exp(2.0 * x.coerceIn(-8.0, 8.0))
        return (e - 1.0) / (e + 1.0)
    }

    /** 1D Gaussian kernel of [radius] (sigma = radius/2), normalised. */
    fun gaussianKernel(radius: Int): DoubleArray {
        require(radius >= 0) { "radius must be >= 0" }
        if (radius == 0) return doubleArrayOf(1.0)
        val sigma = radius / 2.0
        val kernel = DoubleArray(radius * 2 + 1)
        var sum = 0.0
        for (i in kernel.indices) {
            val x = (i - radius).toDouble()
            kernel[i] = exp(-(x * x) / (2.0 * sigma * sigma))
            sum += kernel[i]
        }
        for (i in kernel.indices) kernel[i] /= sum
        return kernel
    }

    /**
     * Separable box blur of a matte, [passes] times. Three passes of box
     * radius r approximate a Gaussian of sigma ~ r. Edge handling clamps
     * coordinates (replicate), so uniform mattes stay uniform.
     */
    fun boxBlur(
        matte: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        passes: Int = 3,
    ): FloatArray {
        require(matte.size == width * height) { "matte size mismatch" }
        require(radius >= 0 && passes >= 1) { "bad blur parameters" }
        if (radius == 0) return matte.copyOf()
        var current = matte.copyOf()
        repeat(passes) {
            current = boxBlurHorizontal(current, width, height, radius)
            current = boxBlurVertical(current, width, height, radius)
        }
        return current
    }

    private fun boxBlurHorizontal(
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
    ): FloatArray {
        val out = FloatArray(src.size)
        val window = radius * 2 + 1
        for (y in 0 until height) {
            val row = y * width
            var sum = 0.0
            for (x in -radius..radius) sum += src[row + x.coerceIn(0, width - 1)]
            for (x in 0 until width) {
                out[row + x] = (sum / window).toFloat()
                val leaving = src[row + (x - radius).coerceIn(0, width - 1)]
                val entering = src[row + (x + radius + 1).coerceIn(0, width - 1)]
                sum += entering - leaving
            }
        }
        return out
    }

    private fun boxBlurVertical(
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
    ): FloatArray {
        val out = FloatArray(src.size)
        val window = radius * 2 + 1
        for (x in 0 until width) {
            var sum = 0.0
            for (y in -radius..radius) sum += src[y.coerceIn(0, height - 1) * width + x]
            for (y in 0 until height) {
                out[y * width + x] = (sum / window).toFloat()
                val leaving = src[(y - radius).coerceIn(0, height - 1) * width + x]
                val entering = src[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                sum += entering - leaving
            }
        }
        return out
    }

    /** True separable Gaussian blur for small radii / reference checks. */
    fun gaussianBlur(
        matte: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
    ): FloatArray {
        require(matte.size == width * height) { "matte size mismatch" }
        if (radius == 0) return matte.copyOf()
        val kernel = gaussianKernel(radius)
        val tmp = FloatArray(matte.size)
        val out = FloatArray(matte.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var sum = 0.0
                for (k in kernel.indices) {
                    val sx = (x + k - radius).coerceIn(0, width - 1)
                    sum += matte[y * width + sx] * kernel[k]
                }
                tmp[y * width + x] = sum.toFloat()
            }
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                var sum = 0.0
                for (k in kernel.indices) {
                    val sy = (y + k - radius).coerceIn(0, height - 1)
                    sum += tmp[sy * width + x] * kernel[k]
                }
                out[y * width + x] = sum.toFloat()
            }
        }
        return out
    }

    /**
     * Choke/spread: remaps coverage so the edge moves inward (positive
     * [choke]) or outward (negative), preserving softness shape.
     * Implemented as a smoothstep remap of alpha.
     */
    fun choke(
        matte: FloatArray,
        choke: Float,
    ): FloatArray {
        val c = choke.coerceIn(-0.9f, 0.9f)
        return FloatArray(matte.size) { i ->
            val a = matte[i]
            when {
                c > 0f -> ((a - c) / (1f - c)).coerceIn(0f, 1f)
                c < 0f -> (a / (1f + c)).coerceIn(0f, 1f)
                else -> a
            }
        }
    }

    /** Gamma-corrects matte falloff (edge contrast control). */
    fun gamma(
        matte: FloatArray,
        gamma: Double,
    ): FloatArray {
        require(gamma > 0.0) { "gamma must be positive" }
        return FloatArray(matte.size) { i ->
            Math.pow(matte[i].toDouble().coerceIn(0.0, 1.0), gamma).toFloat()
        }
    }

    /** Inverts a matte. */
    fun invert(matte: FloatArray): FloatArray = FloatArray(matte.size) { 1f - matte[it] }

    /** Scales matte opacity. */
    fun scale(
        matte: FloatArray,
        factor: Float,
    ): FloatArray = FloatArray(matte.size) { (matte[it] * factor).coerceIn(0f, 1f) }

    /** Coverage statistics: mean, min, max, fraction fully opaque/transparent. */
    fun stats(matte: FloatArray): MatteStats {
        if (matte.isEmpty()) return MatteStats(0.0, 0f, 0f, 0.0, 0.0, 0.0)
        var sum = 0.0
        var minV = Float.POSITIVE_INFINITY
        var maxV = Float.NEGATIVE_INFINITY
        var opaque = 0
        var transparent = 0
        var partial = 0
        for (value in matte) {
            sum += value
            minV = min(minV, value)
            maxV = max(maxV, value)
            when {
                value >= 0.999f -> opaque++
                value <= 0.001f -> transparent++
                else -> partial++
            }
        }
        val n = matte.size.toDouble()
        return MatteStats(sum / n, minV, maxV, opaque / n, transparent / n, partial / n)
    }

    /** Root-mean-square difference between two mattes (regression metric). */
    fun rmsDifference(
        a: FloatArray,
        b: FloatArray,
    ): Double {
        require(a.size == b.size) { "matte sizes differ" }
        if (a.isEmpty()) return 0.0
        var sum = 0.0
        for (i in a.indices) {
            val d = (a[i] - b[i]).toDouble()
            sum += d * d
        }
        return sqrt(sum / a.size)
    }
}

/** Summary statistics of a matte. */
data class MatteStats(
    val mean: Double,
    val min: Float,
    val max: Float,
    val opaqueRatio: Double,
    val transparentRatio: Double,
    val partialRatio: Double,
)
