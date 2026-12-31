package com.rotalex.videostudio.core.engine.masks

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** A colour adjustment that can live on an adjustment layer. */
sealed interface Adjustment {
    /** Applies the adjustment to one straight colour. */
    fun apply(color: Rgba): Rgba

    /** Short stable name for manifests and cache keys. */
    val name: String
}

/** Exposure in stops (EV): multiplies linear colour by 2^stops. */
data class ExposureAdjustment(
    val stops: Double,
) : Adjustment {
    override val name: String get() = "exposure"

    override fun apply(color: Rgba): Rgba {
        val factor = 2.0.pow(stops).toFloat()
        return Rgba(color.r * factor, color.g * factor, color.b * factor, color.a)
    }
}

/** Brightness/contrast around mid-grey. */
data class BrightnessContrast(
    val brightness: Float,
    val contrast: Float,
) : Adjustment {
    override val name: String get() = "brightness-contrast"

    override fun apply(color: Rgba): Rgba {
        fun channel(v: Float): Float = ((v - 0.5f) * (1f + contrast) + 0.5f + brightness)
        return Rgba(channel(color.r), channel(color.g), channel(color.b), color.a)
    }
}

/** Saturation scale around luma; 0 = greyscale, 1 = unchanged. */
data class SaturationAdjustment(
    val amount: Float,
) : Adjustment {
    override val name: String get() = "saturation"

    override fun apply(color: Rgba): Rgba {
        val luma = color.luma

        fun channel(v: Float): Float = luma + (v - luma) * amount
        return Rgba(channel(color.r), channel(color.g), channel(color.b), color.a)
    }
}

/** Hue rotation in degrees (YIQ-space rotation, broadcast standard). */
data class HueRotate(
    val degrees: Double,
) : Adjustment {
    override val name: String get() = "hue-rotate"

    override fun apply(color: Rgba): Rgba {
        val rad = Math.toRadians(degrees)
        val cosA = kotlin.math.cos(rad).toFloat()
        val sinA = kotlin.math.sin(rad).toFloat()
        val matrix =
            arrayOf(
                floatArrayOf(
                    0.299f + 0.701f * cosA + 0.168f * sinA,
                    0.587f - 0.587f * cosA + 0.330f * sinA,
                    0.114f - 0.114f * cosA - 0.500f * sinA,
                ),
                floatArrayOf(
                    0.299f - 0.299f * cosA - 0.328f * sinA,
                    0.587f + 0.413f * cosA + 0.035f * sinA,
                    0.114f - 0.114f * cosA + 0.292f * sinA,
                ),
                floatArrayOf(
                    0.299f - 0.300f * cosA + 1.250f * sinA,
                    0.587f - 0.588f * cosA - 1.050f * sinA,
                    0.114f + 0.886f * cosA - 0.203f * sinA,
                ),
            )
        return Rgba(
            matrix[0][0] * color.r + matrix[0][1] * color.g + matrix[0][2] * color.b,
            matrix[1][0] * color.r + matrix[1][1] * color.g + matrix[1][2] * color.b,
            matrix[2][0] * color.r + matrix[2][1] * color.g + matrix[2][2] * color.b,
            color.a,
        )
    }
}

/** Levels: input black/white, gamma, output black/white. */
data class LevelsAdjustment(
    val inputBlack: Float = 0f,
    val inputWhite: Float = 1f,
    val gamma: Double = 1.0,
    val outputBlack: Float = 0f,
    val outputWhite: Float = 1f,
) : Adjustment {
    override val name: String get() = "levels"

    override fun apply(color: Rgba): Rgba {
        fun channel(v: Float): Float {
            val normalized = ((v - inputBlack) / (inputWhite - inputBlack)).coerceIn(0f, 1f)
            val corrected = normalized.toDouble().pow(1.0 / gamma).toFloat()
            return outputBlack + corrected * (outputWhite - outputBlack)
        }
        return Rgba(channel(color.r), channel(color.g), channel(color.b), color.a)
    }
}

/** Per-channel gain (white balance / tint). */
data class ChannelGain(
    val red: Float,
    val green: Float,
    val blue: Float,
) : Adjustment {
    override val name: String get() = "channel-gain"

    override fun apply(color: Rgba): Rgba = Rgba(color.r * red, color.g * green, color.b * blue, color.a)
}

/** Invert colours (alpha untouched). */
object InvertAdjustment : Adjustment {
    override val name: String get() = "invert"

    override fun apply(color: Rgba): Rgba = Rgba(1f - color.r, 1f - color.g, 1f - color.b, color.a)
}

/** Posterize to [levels] steps per channel. */
data class PosterizeAdjustment(
    val levels: Int,
) : Adjustment {
    init {
        require(levels >= 2) { "levels must be >= 2" }
    }

    override val name: String get() = "posterize"

    override fun apply(color: Rgba): Rgba {
        fun channel(v: Float): Float {
            val steps = (levels - 1).toFloat()
            return (kotlin.math.round(v.coerceIn(0f, 1f) * steps) / steps)
        }
        return Rgba(channel(color.r), channel(color.g), channel(color.b), color.a)
    }
}

/** One-dimensional LUT adjustment (per channel, same curve). */
class CurveAdjustment(
    val lut: FloatArray,
) : Adjustment {
    init {
        require(lut.size >= 2) { "lut needs at least 2 entries" }
    }

    override val name: String get() = "curve"

    override fun apply(color: Rgba): Rgba = Rgba(sample(color.r), sample(color.g), sample(color.b), color.a)

    private fun sample(v: Float): Float {
        val x = v.coerceIn(0f, 1f) * (lut.size - 1)
        val low = x.toInt().coerceIn(0, lut.size - 2)
        val fraction = x - low
        return lut[low] * (1f - fraction) + lut[low + 1] * fraction
    }

    companion object {
        /** Builds an S-curve LUT of [size] entries with [strength] -1..1. */
        fun sCurve(
            size: Int = 256,
            strength: Double = 0.35,
        ): CurveAdjustment {
            val lut =
                FloatArray(size) { i ->
                    val x = i.toDouble() / (size - 1)
                    val smooth = x * x * (3 - 2 * x)
                    (x + (smooth - x) * strength).toFloat()
                }
            return CurveAdjustment(lut)
        }
    }
}

/**
 * An adjustment layer: a stack of [Adjustment]s applied to everything
 * below it, modulated by opacity, blend mode and an optional mask matte.
 * Adjustment layers never own pixels; they transform the composite.
 */
data class AdjustmentLayer(
    val id: String,
    val adjustments: List<Adjustment>,
    val opacity: Float = 1f,
    val blendMode: BlendMode = BlendMode.NORMAL,
    val enabled: Boolean = true,
) {
    init {
        require(id.isNotBlank()) { "id must not be blank" }
        require(opacity in 0f..1f) { "opacity must be in 0..1" }
    }

    /** Adjusted version of one pixel (before opacity/mask blending). */
    fun adjust(color: Rgba): Rgba = adjustments.fold(color) { acc, adjustment -> adjustment.apply(acc) }

    /**
     * Applies this layer to a frame. [mask] (optional) is per-pixel
     * coverage; the effective strength per pixel is opacity * mask.
     * Pixels are straight RGBA, row-major, any size.
     */
    fun applyToFrame(
        pixels: Array<Rgba>,
        mask: FloatArray? = null,
    ): Array<Rgba> {
        if (!enabled || opacity == 0f) return pixels.copyOf()
        if (mask != null) require(mask.size == pixels.size) { "mask size mismatch" }
        return Array(pixels.size) { i ->
            val backdrop = pixels[i]
            val coverage = mask?.get(i) ?: 1f
            val strength = opacity * coverage
            if (strength <= 0f) {
                backdrop
            } else {
                val adjusted = adjust(backdrop)
                if (blendMode == BlendMode.NORMAL) {
                    Rgba(
                        backdrop.r + (adjusted.r - backdrop.r) * strength,
                        backdrop.g + (adjusted.g - backdrop.g) * strength,
                        backdrop.b + (adjusted.b - backdrop.b) * strength,
                        backdrop.a,
                    )
                } else {
                    BlendModes
                        .composite(backdrop, adjusted.copy(a = 1f), blendMode, strength, 1f)
                        .copy(a = backdrop.a)
                }
            }
        }
    }
}

/** A stack of adjustment layers applied bottom-to-top. */
object AdjustmentStack {
    /** Applies every enabled layer in order. */
    fun apply(
        pixels: Array<Rgba>,
        layers: List<AdjustmentLayer>,
        masks: Map<String, FloatArray> = emptyMap(),
    ): Array<Rgba> {
        var current = pixels
        for (layer in layers) {
            current = layer.applyToFrame(current, masks[layer.id])
        }
        return current
    }

    /**
     * Fuses consecutive NORMAL-mode layers into one when they share opacity
     * 1 and no mask: fewer passes over the frame, identical result.
     */
    fun fuse(
        layers: List<AdjustmentLayer>,
        maskedIds: Set<String> = emptySet(),
    ): List<AdjustmentLayer> {
        val out = mutableListOf<AdjustmentLayer>()
        for (layer in layers) {
            val previous = out.lastOrNull()
            val fusable =
                previous != null &&
                    previous.enabled &&
                    layer.enabled &&
                    previous.blendMode == BlendMode.NORMAL &&
                    layer.blendMode == BlendMode.NORMAL &&
                    previous.opacity == 1f &&
                    layer.opacity == 1f &&
                    previous.id !in maskedIds &&
                    layer.id !in maskedIds
            if (fusable) {
                out[out.lastIndex] = previous.copy(adjustments = previous.adjustments + layer.adjustments)
            } else {
                out += layer
            }
        }
        return out
    }

    /** Clamps a frame to display range, reporting how many pixels clipped. */
    fun clampWithReport(pixels: Array<Rgba>): Pair<Array<Rgba>, Int> {
        var clipped = 0
        val out =
            Array(pixels.size) { i ->
                val pixel = pixels[i]
                if (pixel.r !in 0f..1f || pixel.g !in 0f..1f || pixel.b !in 0f..1f) clipped++
                pixel.clamped()
            }
        return out to clipped
    }

    /** Mean luma of a frame (exposure QA). */
    fun meanLuma(pixels: Array<Rgba>): Double = if (pixels.isEmpty()) 0.0 else pixels.sumOf { it.luma.toDouble() } / pixels.size

    /** Histogram of luma into [bins] buckets, normalised to fractions. */
    fun lumaHistogram(
        pixels: Array<Rgba>,
        bins: Int = 32,
    ): DoubleArray {
        require(bins > 0) { "bins must be positive" }
        val counts = DoubleArray(bins)
        for (pixel in pixels) {
            val index = min(bins - 1, max(0, (pixel.luma.coerceIn(0f, 1f) * bins).toInt()))
            counts[index]++
        }
        if (pixels.isNotEmpty()) {
            for (i in counts.indices) counts[i] /= pixels.size
        }
        return counts
    }
}
