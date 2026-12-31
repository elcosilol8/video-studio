package com.rotalex.videostudio.core.engine.masks

import kotlin.math.max
import kotlin.math.min

/** Which channel of a layer drives a track matte. */
enum class MatteSource { ALPHA, LUMA, RED, GREEN, BLUE }

/** Track-matte mode as editors expose it. */
enum class TrackMatteMode { NONE, ALPHA, ALPHA_INVERTED, LUMA, LUMA_INVERTED }

/**
 * Matte algebra: combining coverage mattes and applying track mattes.
 *
 * Two families live here. Set algebra (union/intersect/difference/xor)
 * treats coverage as fuzzy membership and uses product t-norms so soft
 * edges stay soft. Porter-Duff-flavoured ops (over/in/out/atop) treat
 * coverage as alpha. Both are element-wise over equal-size mattes; the
 * caller owns resolution matching, this object refuses mismatched sizes
 * instead of silently resampling.
 */
object MatteAlgebra {
    private fun requireSameSize(
        a: FloatArray,
        b: FloatArray,
    ) {
        require(a.size == b.size) { "matte sizes differ: ${a.size} vs ${b.size}" }
    }

    /** Fuzzy union: max(a, b). */
    fun union(
        a: FloatArray,
        b: FloatArray,
    ): FloatArray {
        requireSameSize(a, b)
        return FloatArray(a.size) { max(a[it], b[it]) }
    }

    /** Fuzzy intersection: min(a, b). */
    fun intersect(
        a: FloatArray,
        b: FloatArray,
    ): FloatArray {
        requireSameSize(a, b)
        return FloatArray(a.size) { min(a[it], b[it]) }
    }

    /** Product intersection: a*b (softer than min at partial edges). */
    fun multiply(
        a: FloatArray,
        b: FloatArray,
    ): FloatArray {
        requireSameSize(a, b)
        return FloatArray(a.size) { a[it] * b[it] }
    }

    /** Screen union: a + b - a*b. */
    fun screen(
        a: FloatArray,
        b: FloatArray,
    ): FloatArray {
        requireSameSize(a, b)
        return FloatArray(a.size) { a[it] + b[it] - a[it] * b[it] }
    }

    /** Difference: a cut by b, a*(1-b). */
    fun subtract(
        a: FloatArray,
        b: FloatArray,
    ): FloatArray {
        requireSameSize(a, b)
        return FloatArray(a.size) { a[it] * (1f - b[it]) }
    }

    /** Symmetric difference: a + b - 2ab. */
    fun xor(
        a: FloatArray,
        b: FloatArray,
    ): FloatArray {
        requireSameSize(a, b)
        return FloatArray(a.size) { a[it] + b[it] - 2f * a[it] * b[it] }
    }

    /** Absolute difference |a-b|. */
    fun difference(
        a: FloatArray,
        b: FloatArray,
    ): FloatArray {
        requireSameSize(a, b)
        return FloatArray(a.size) { kotlin.math.abs(a[it] - b[it]) }
    }

    /** Adds mattes, clamped to 1. */
    fun addClamped(
        a: FloatArray,
        b: FloatArray,
    ): FloatArray {
        requireSameSize(a, b)
        return FloatArray(a.size) { min(1f, a[it] + b[it]) }
    }

    /** Weighted average matte: a*(1-t) + b*t. */
    fun mix(
        a: FloatArray,
        b: FloatArray,
        t: Float,
    ): FloatArray {
        requireSameSize(a, b)
        val w = t.coerceIn(0f, 1f)
        return FloatArray(a.size) { a[it] * (1f - w) + b[it] * w }
    }

    /** Folds a list of mattes with union. Empty list yields empty matte. */
    fun unionAll(mattes: List<FloatArray>): FloatArray {
        if (mattes.isEmpty()) return FloatArray(0)
        return mattes.reduce { acc, next -> union(acc, next) }
    }

    /** Folds a list of mattes with product intersection. */
    fun intersectAll(mattes: List<FloatArray>): FloatArray {
        if (mattes.isEmpty()) return FloatArray(0)
        return mattes.reduce { acc, next -> multiply(acc, next) }
    }

    /** Extracts a matte channel from straight RGBA pixels. */
    fun extract(
        pixels: Array<Rgba>,
        source: MatteSource,
    ): FloatArray =
        FloatArray(pixels.size) { i ->
            val pixel = pixels[i]
            when (source) {
                MatteSource.ALPHA -> pixel.a
                MatteSource.LUMA -> pixel.luma * pixel.a
                MatteSource.RED -> pixel.r * pixel.a
                MatteSource.GREEN -> pixel.g * pixel.a
                MatteSource.BLUE -> pixel.b * pixel.a
            }.coerceIn(0f, 1f)
        }

    /** Matte for a track-matte mode from the matte layer's pixels. */
    fun trackMatte(
        pixels: Array<Rgba>,
        mode: TrackMatteMode,
    ): FloatArray? =
        when (mode) {
            TrackMatteMode.NONE -> null
            TrackMatteMode.ALPHA -> extract(pixels, MatteSource.ALPHA)
            TrackMatteMode.ALPHA_INVERTED -> Feather.invert(extract(pixels, MatteSource.ALPHA))
            TrackMatteMode.LUMA -> extract(pixels, MatteSource.LUMA)
            TrackMatteMode.LUMA_INVERTED -> Feather.invert(extract(pixels, MatteSource.LUMA))
        }

    /**
     * Applies coverage to pixels: alpha multiplied by matte, colour kept
     * straight. This is what a track matte does to the layer below it.
     */
    fun applyToPixels(
        pixels: Array<Rgba>,
        matte: FloatArray,
    ): Array<Rgba> {
        require(pixels.size == matte.size) { "pixel/matte size mismatch" }
        return Array(pixels.size) { i ->
            pixels[i].copy(a = (pixels[i].a * matte[i]).coerceIn(0f, 1f))
        }
    }

    /**
     * Stencil test summary: how many pixels pass a coverage threshold.
     * Used by QA to assert a matte actually reveals/hides what it should.
     */
    fun passRatio(
        matte: FloatArray,
        threshold: Float = 0.5f,
    ): Double {
        if (matte.isEmpty()) return 0.0
        return matte.count { it >= threshold }.toDouble() / matte.size
    }

    /**
     * Thresholds a matte into a binary stencil with optional soft band:
     * values below [low] become 0, above [high] become 1, linear between.
     */
    fun threshold(
        matte: FloatArray,
        low: Float,
        high: Float,
    ): FloatArray {
        require(high > low) { "high must exceed low" }
        return FloatArray(matte.size) { i ->
            ((matte[i] - low) / (high - low)).coerceIn(0f, 1f)
        }
    }

    /**
     * Levels remap: input black/white points and gamma, like a levels
     * effect applied to a matte (the classic way to clean a key).
     */
    fun levels(
        matte: FloatArray,
        inputBlack: Float,
        inputWhite: Float,
        gamma: Double = 1.0,
    ): FloatArray {
        require(inputWhite > inputBlack) { "inputWhite must exceed inputBlack" }
        require(gamma > 0.0) { "gamma must be positive" }
        return FloatArray(matte.size) { i ->
            val normalized = ((matte[i] - inputBlack) / (inputWhite - inputBlack)).coerceIn(0f, 1f)
            Math.pow(normalized.toDouble(), 1.0 / gamma).toFloat()
        }
    }

    /**
     * Temporal matte smoothing: exponential moving average across frames to
     * kill matte chatter. [alpha] is the weight of the newest frame.
     */
    fun temporalSmooth(
        frames: List<FloatArray>,
        alpha: Float,
    ): List<FloatArray> {
        require(alpha in 0f..1f) { "alpha must be in 0..1" }
        if (frames.isEmpty()) return emptyList()
        val out = mutableListOf<FloatArray>()
        var state = frames.first().copyOf()
        out += state.copyOf()
        for (frame in frames.drop(1)) {
            requireSameSize(state, frame)
            state = FloatArray(frame.size) { i -> state[i] * (1f - alpha) + frame[i] * alpha }
            out += state.copyOf()
        }
        return out
    }

    /**
     * Matte dilation/erosion by [radius] pixels (max/min filter, separable
     * via two 1D passes). Positive radius grows the matte, negative shrinks.
     */
    fun morph(
        matte: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
    ): FloatArray {
        require(matte.size == width * height) { "matte size mismatch" }
        if (radius == 0) return matte.copyOf()
        val grow = radius > 0
        val r = kotlin.math.abs(radius)
        val tmp = FloatArray(matte.size)
        val out = FloatArray(matte.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var best = if (grow) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY
                for (dx in -r..r) {
                    val sx = (x + dx).coerceIn(0, width - 1)
                    val value = matte[y * width + sx]
                    best = if (grow) max(best, value) else min(best, value)
                }
                tmp[y * width + x] = best
            }
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                var best = if (grow) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY
                for (dy in -r..r) {
                    val sy = (y + dy).coerceIn(0, height - 1)
                    val value = tmp[sy * width + x]
                    best = if (grow) max(best, value) else min(best, value)
                }
                out[y * width + x] = best
            }
        }
        return out
    }
}
