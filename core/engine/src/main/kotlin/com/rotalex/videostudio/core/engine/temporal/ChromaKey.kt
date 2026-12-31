package com.rotalex.videostudio.core.engine.temporal

import com.rotalex.videostudio.core.engine.masks.Rgba
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Chroma-key parameters. Distances are in normalised chroma space. */
data class ChromaKeyParams(
    val keyColor: Rgba,
    val similarity: Double = 0.35,
    val smoothness: Double = 0.12,
    val spillSuppression: Double = 0.7,
    val clipBlack: Double = 0.0,
    val clipWhite: Double = 1.0,
) {
    init {
        require(similarity in 0.0..1.0) { "similarity out of range" }
        require(smoothness in 0.0..1.0) { "smoothness out of range" }
        require(spillSuppression in 0.0..1.0) { "spillSuppression out of range" }
        require(clipWhite > clipBlack) { "clipWhite must exceed clipBlack" }
    }
}

/** Result of keying one pixel: foreground colour and matte alpha. */
data class KeyedPixel(
    val color: Rgba,
    val alpha: Double,
)

/** Key quality summary over a frame. */
data class KeyReport(
    val transparentRatio: Double,
    val opaqueRatio: Double,
    val partialRatio: Double,
    val meanSpillRemoved: Double,
)

/**
 * Chroma keying in CbCr chroma space (the classic broadcast approach):
 * alpha comes from chroma distance to the key colour, which makes the
 * key robust to luminance variation and shadows on the screen. Spill
 * suppression despills the dominant key channel toward the average of
 * the other two, preserving luminance.
 */
object ChromaKey {
    /** Cb/Cr chroma of a colour (BT.601, centred at 0.5). */
    fun chroma(color: Rgba): Pair<Double, Double> {
        val cb = 0.5 - 0.168736 * color.r - 0.331264 * color.g + 0.5 * color.b
        val cr = 0.5 + 0.5 * color.r - 0.418688 * color.g - 0.081312 * color.b
        return cb to cr
    }

    /** Luma (BT.601) of a colour. */
    fun luma601(color: Rgba): Double = 0.299 * color.r + 0.587 * color.g + 0.114 * color.b

    /** Chroma distance between two colours, 0..~0.71. */
    fun chromaDistance(
        a: Rgba,
        b: Rgba,
    ): Double {
        val (cbA, crA) = chroma(a)
        val (cbB, crB) = chroma(b)
        return sqrt((cbA - cbB) * (cbA - cbB) + (crA - crB) * (crA - crB))
    }

    /**
     * Matte alpha for [color]: 0 at/inside similarity, 1 beyond
     * similarity+smoothness, smoothstep between, then levels-clipped.
     */
    fun alpha(
        color: Rgba,
        params: ChromaKeyParams,
    ): Double {
        val distance = chromaDistance(color, params.keyColor)
        val raw =
            when {
                params.smoothness <= 0.0 -> if (distance <= params.similarity) 0.0 else 1.0
                else -> {
                    val t = ((distance - params.similarity) / params.smoothness).coerceIn(0.0, 1.0)
                    t * t * (3.0 - 2.0 * t)
                }
            }
        val clipped =
            ((raw - params.clipBlack) / (params.clipWhite - params.clipBlack))
                .coerceIn(0.0, 1.0)
        return clipped * color.a
    }

    /** Which channel dominates the key colour (the spill channel). */
    fun dominantChannel(keyColor: Rgba): Int {
        val channels = listOf(keyColor.r, keyColor.g, keyColor.b)
        return channels.indices.maxByOrNull { channels[it] } ?: 1
    }

    /**
     * Despills [color]: pulls the key's dominant channel down toward the
     * mean of the other two, by [amount] scaled by how much spill exists.
     * Only reduces, never boosts, and never below the other channels' mean
     * at full suppression.
     */
    fun despill(
        color: Rgba,
        params: ChromaKeyParams,
        amount: Double = params.spillSuppression,
    ): Rgba {
        val dominant = dominantChannel(params.keyColor)
        val channels = doubleArrayOf(color.r.toDouble(), color.g.toDouble(), color.b.toDouble())
        val others = channels.indices.filter { it != dominant }
        val meanOthers = others.sumOf { channels[it] } / others.size
        val spill = channels[dominant] - meanOthers
        if (spill <= 0.0 || amount <= 0.0) return color
        channels[dominant] -= spill * amount.coerceIn(0.0, 1.0)
        return Rgba(
            channels[0].toFloat(),
            channels[1].toFloat(),
            channels[2].toFloat(),
            color.a,
        )
    }

    /** Keys one pixel: despilled foreground plus matte alpha. */
    fun key(
        color: Rgba,
        params: ChromaKeyParams,
    ): KeyedPixel {
        val a = alpha(color, params)
        // Despilling fully transparent pixels is pointless; scale effort
        // by alpha so edges keep some natural colour.
        val despilled = despill(color, params, params.spillSuppression * (0.35 + 0.65 * a))
        return KeyedPixel(despilled.copy(a = a.toFloat()), a)
    }

    /** Keys a whole frame, returning straight RGBA with keyed alpha. */
    fun keyFrame(
        pixels: Array<Rgba>,
        params: ChromaKeyParams,
    ): Array<Rgba> = Array(pixels.size) { key(pixels[it], params).color }

    /** Matte only, for feeding matte algebra / refinement. */
    fun matte(
        pixels: Array<Rgba>,
        params: ChromaKeyParams,
    ): FloatArray = FloatArray(pixels.size) { alpha(pixels[it], params).toFloat() }

    /** Quality report for a keyed frame against its source. */
    fun report(
        source: Array<Rgba>,
        params: ChromaKeyParams,
    ): KeyReport {
        if (source.isEmpty()) return KeyReport(0.0, 0.0, 0.0, 0.0)
        var transparent = 0
        var opaque = 0
        var partial = 0
        var spillRemoved = 0.0
        val dominant = dominantChannel(params.keyColor)
        for (pixel in source) {
            val keyed = key(pixel, params)
            when {
                keyed.alpha <= 0.001 -> transparent++
                keyed.alpha >= 0.999 -> opaque++
                else -> partial++
            }
            val before = listOf(pixel.r, pixel.g, pixel.b)[dominant]
            val after = listOf(keyed.color.r, keyed.color.g, keyed.color.b)[dominant]
            spillRemoved += abs(before - after)
        }
        val n = source.size.toDouble()
        return KeyReport(transparent / n, opaque / n, partial / n, spillRemoved / n)
    }

    /**
     * Suggests key parameters from sampled screen pixels: key colour is
     * the median, similarity covers the observed chroma spread.
     */
    fun suggestParams(screenSamples: List<Rgba>): ChromaKeyParams {
        require(screenSamples.isNotEmpty()) { "need screen samples" }

        fun median(values: List<Float>): Float = values.sorted()[values.size / 2]
        val keyColor =
            Rgba(
                median(screenSamples.map { it.r }),
                median(screenSamples.map { it.g }),
                median(screenSamples.map { it.b }),
                1f,
            )
        val distances = screenSamples.map { chromaDistance(it, keyColor) }.sorted()
        val p90 = distances[min(distances.lastIndex, (distances.size * 0.9).toInt())]
        return ChromaKeyParams(
            keyColor = keyColor,
            similarity = (p90 * 1.6).coerceIn(0.05, 0.8),
            smoothness = max(0.04, p90).coerceIn(0.04, 0.4),
        )
    }

    /**
     * Luma key: alpha from brightness, for black/white backgrounds.
     * [invert] keys bright areas out instead of dark ones.
     */
    fun lumaAlpha(
        color: Rgba,
        threshold: Double,
        smoothness: Double,
        invert: Boolean = false,
    ): Double {
        val luma = luma601(color)
        val value = if (invert) 1.0 - luma else luma
        val t =
            if (smoothness <= 0.0) {
                if (value <= threshold) 0.0 else 1.0
            } else {
                ((value - threshold) / smoothness).coerceIn(0.0, 1.0)
            }
        val smooth = t * t * (3.0 - 2.0 * t)
        return smooth * color.a
    }

    /**
     * Difference matte: alpha from how much a pixel differs from a clean
     * plate of the same background. The poor-man's key when no screen
     * exists; sensitive to camera movement, honest about it.
     */
    fun differenceAlpha(
        color: Rgba,
        cleanPlate: Rgba,
        sensitivity: Double = 0.12,
    ): Double {
        require(sensitivity > 0.0) { "sensitivity must be positive" }
        val dr = abs(color.r - cleanPlate.r).toDouble()
        val dg = abs(color.g - cleanPlate.g).toDouble()
        val db = abs(color.b - cleanPlate.b).toDouble()
        val distance = sqrt(dr * dr + dg * dg + db * db) / sqrt(3.0)
        val t = (distance / sensitivity).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t) * color.a
    }

    /** Garbage-matte helper: zeroes alpha outside a normalised rect. */
    fun garbageMatte(
        matte: FloatArray,
        width: Int,
        height: Int,
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
    ): FloatArray {
        require(matte.size == width * height) { "matte size mismatch" }
        val out = matte.copyOf()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val nx = if (width == 1) 0.5 else x.toDouble() / (width - 1)
                val ny = if (height == 1) 0.5 else y.toDouble() / (height - 1)
                if (nx < left || nx > right || ny < top || ny > bottom) {
                    out[y * width + x] = 0f
                }
            }
        }
        return out
    }
}
