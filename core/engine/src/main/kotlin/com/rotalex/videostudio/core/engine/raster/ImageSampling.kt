package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Image sampling: nearest, bilinear and Catmull-Rom bicubic, all in
 * premultiplied space so transparent edges do not bleed dark.
 * Coordinates are continuous pixel coordinates where pixel centers sit at
 * integer values (so sampling at (x, y) integers returns that pixel).
 */
object ImageSampler {
    /** Samples with the filter implied by [quality]. */
    fun sample(
        image: PixelBuffer,
        x: Double,
        y: Double,
        quality: FilterQuality,
        tileMode: TileMode = TileMode.Clamp,
    ): ArgbColor =
        when (quality) {
            FilterQuality.None -> sampleNearest(image, x, y, tileMode)
            FilterQuality.Low -> sampleBilinear(image, x, y, tileMode)
            FilterQuality.Medium, FilterQuality.High -> sampleBicubic(image, x, y, tileMode)
        }

    /** Nearest-neighbor sample. */
    fun sampleNearest(
        image: PixelBuffer,
        x: Double,
        y: Double,
        tileMode: TileMode = TileMode.Clamp,
    ): ArgbColor {
        val ix = mapIndex(floor(x + 0.5).toInt(), image.width, tileMode) ?: return ArgbColor.TRANSPARENT
        val iy = mapIndex(floor(y + 0.5).toInt(), image.height, tileMode) ?: return ArgbColor.TRANSPARENT
        return ArgbColor(image.pixels[iy * image.width + ix])
    }

    /** Bilinear sample. */
    fun sampleBilinear(
        image: PixelBuffer,
        x: Double,
        y: Double,
        tileMode: TileMode = TileMode.Clamp,
    ): ArgbColor {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val c00 = pixelAt(image, x0, y0, tileMode)
        val c10 = pixelAt(image, x0 + 1, y0, tileMode)
        val c01 = pixelAt(image, x0, y0 + 1, tileMode)
        val c11 = pixelAt(image, x0 + 1, y0 + 1, tileMode)
        val top = lerpPremul(c00, c10, fx)
        val bottom = lerpPremul(c01, c11, fx)
        return lerpPremul(top, bottom, fy)
    }

    /** Bicubic (Catmull-Rom) sample; may overshoot, clamped at the end. */
    fun sampleBicubic(
        image: PixelBuffer,
        x: Double,
        y: Double,
        tileMode: TileMode = TileMode.Clamp,
    ): ArgbColor {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        // Premultiplied accumulation.
        var a = 0.0
        var r = 0.0
        var g = 0.0
        var b = 0.0
        for (j in -1..2) {
            val wy = catmullRomWeight(fy - j)
            for (i in -1..2) {
                val w = catmullRomWeight(fx - i) * wy
                if (w == 0.0) continue
                val c = pixelAt(image, x0 + i, y0 + j, tileMode)
                val af = c.alphaF()
                a += af * w
                r += c.redF() * af * w
                g += c.greenF() * af * w
                b += c.blueF() * af * w
            }
        }
        if (a <= 0.0) return ArgbColor.TRANSPARENT
        return ArgbColor.fromFloats(r / a, g / a, b / a, a)
    }

    /** Catmull-Rom kernel weight at distance [t]. */
    fun catmullRomWeight(t: Double): Double {
        val x = abs(t)
        return when {
            x < 1.0 -> 1.5 * x * x * x - 2.5 * x * x + 1.0
            x < 2.0 -> -0.5 * x * x * x + 2.5 * x * x - 4.0 * x + 2.0
            else -> 0.0
        }
    }

    private fun pixelAt(
        image: PixelBuffer,
        x: Int,
        y: Int,
        tileMode: TileMode,
    ): ArgbColor {
        val ix = mapIndex(x, image.width, tileMode) ?: return ArgbColor.TRANSPARENT
        val iy = mapIndex(y, image.height, tileMode) ?: return ArgbColor.TRANSPARENT
        return ArgbColor(image.pixels[iy * image.width + ix])
    }

    private fun mapIndex(
        index: Int,
        size: Int,
        tileMode: TileMode,
    ): Int? =
        when (tileMode) {
            TileMode.Clamp -> index.coerceIn(0, size - 1)
            TileMode.Repeat -> ((index % size) + size) % size
            TileMode.Mirror -> {
                if (size == 1) {
                    0
                } else {
                    val period = 2 * size - 2
                    var m = ((index % period) + period) % period
                    if (m >= size) m = period - m
                    m
                }
            }
            TileMode.Decal -> if (index in 0 until size) index else null
        }

    private fun lerpPremul(
        a: ArgbColor,
        b: ArgbColor,
        t: Double,
    ): ArgbColor = a.lerpPremultiplied(b, t)
}

/**
 * Mipmap chain for minification: level 0 is the source, each next level is a
 * 2x2 box average. Sampling picks the level by [lod] and trilinear-blends.
 */
class MipChain(
    val levels: List<PixelBuffer>,
) {
    init {
        require(levels.isNotEmpty()) { "mip chain needs at least the base level" }
    }

    /** Number of levels. */
    val levelCount: Int get() = levels.size

    /** Base image. */
    val base: PixelBuffer get() = levels[0]

    /**
     * Trilinear sample at base-image coordinates with level of detail [lod]
     * (0 = base, 1 = half size, ...), clamped to the chain.
     */
    fun sample(
        x: Double,
        y: Double,
        lod: Double,
        tileMode: TileMode = TileMode.Clamp,
    ): ArgbColor {
        val clampedLod = lod.coerceIn(0.0, (levels.size - 1).toDouble())
        val level0 = floor(clampedLod).toInt()
        val level1 = min(level0 + 1, levels.size - 1)
        val frac = clampedLod - level0

        fun sampleLevel(level: Int): ArgbColor {
            val scale = 1.0 / (1 shl level)
            return ImageSampler.sampleBilinear(
                levels[level],
                (x + 0.5) * scale - 0.5,
                (y + 0.5) * scale - 0.5,
                tileMode,
            )
        }
        val c0 = sampleLevel(level0)
        if (frac == 0.0 || level0 == level1) return c0
        return c0.lerpPremultiplied(sampleLevel(level1), frac)
    }

    companion object {
        /** Builds a chain down to 1x1 (or [maxLevels]). */
        fun build(
            image: PixelBuffer,
            maxLevels: Int = 16,
        ): MipChain {
            val levels = mutableListOf(image)
            var current = image
            while (levels.size < maxLevels && (current.width > 1 || current.height > 1)) {
                val nextW = max(1, current.width / 2)
                val nextH = max(1, current.height / 2)
                val next = PixelBuffer(nextW, nextH)
                for (y in 0 until nextH) {
                    for (x in 0 until nextW) {
                        var a = 0.0
                        var r = 0.0
                        var g = 0.0
                        var b = 0.0
                        var count = 0
                        for (dy in 0..1) {
                            for (dx in 0..1) {
                                val sx = min(current.width - 1, x * 2 + dx)
                                val sy = min(current.height - 1, y * 2 + dy)
                                val c = ArgbColor(current.pixels[sy * current.width + sx])
                                val af = c.alphaF()
                                a += af
                                r += c.redF() * af
                                g += c.greenF() * af
                                b += c.blueF() * af
                                count++
                            }
                        }
                        a /= count
                        r /= count
                        g /= count
                        b /= count
                        next.pixels[y * nextW + x] =
                            if (a <= 0.0) {
                                0
                            } else {
                                ArgbColor.fromFloats(r / a, g / a, b / a, a).argb
                            }
                    }
                }
                levels.add(next)
                current = next
            }
            return MipChain(levels)
        }

        /** LOD for a minification factor (source pixels per destination pixel). */
        fun lodForScale(sourcePerDest: Double): Double {
            if (sourcePerDest <= 1.0) return 0.0
            return kotlin.math.ln(sourcePerDest) / kotlin.math.ln(2.0)
        }
    }
}

/**
 * 4x5 color matrix (row-major, last column is offset in 0..1 space):
 * out = M * [r, g, b, a, 1]. Applied in straight space, clamped.
 */
class ColorMatrix(
    val values: DoubleArray,
) {
    init {
        require(values.size == 20) { "color matrix needs 20 values, got ${values.size}" }
    }

    /** Applies the matrix to one color. */
    fun apply(color: ArgbColor): ArgbColor {
        val r = color.redF()
        val g = color.greenF()
        val b = color.blueF()
        val a = color.alphaF()

        fun row(i: Int): Double =
            values[i * 5] * r + values[i * 5 + 1] * g + values[i * 5 + 2] * b +
                values[i * 5 + 3] * a + values[i * 5 + 4]
        return ArgbColor.fromFloats(row(0), row(1), row(2), row(3))
    }

    /** Applies the matrix to every pixel of [buffer], in place. */
    fun applyInPlace(buffer: PixelBuffer) {
        for (i in buffer.pixels.indices) {
            buffer.pixels[i] = apply(ArgbColor(buffer.pixels[i])).argb
        }
    }

    /** Composition: result applies this first, then [other]. */
    operator fun times(other: ColorMatrix): ColorMatrix {
        val out = DoubleArray(20)
        for (row in 0 until 4) {
            for (col in 0 until 4) {
                var sum = 0.0
                for (k in 0 until 4) {
                    sum += other.values[row * 5 + k] * values[k * 5 + col]
                }
                out[row * 5 + col] = sum
            }
            var offset = other.values[row * 5 + 4]
            for (k in 0 until 4) offset += other.values[row * 5 + k] * values[k * 5 + 4]
            out[row * 5 + 4] = offset
        }
        return ColorMatrix(out)
    }

    /** True when this is (within epsilon) the identity. */
    fun isIdentity(epsilon: Double = 1e-9): Boolean {
        val identity = identity()
        return values.indices.all { abs(values[it] - identity.values[it]) < epsilon }
    }

    override fun equals(other: Any?): Boolean = other is ColorMatrix && values.contentEquals(other.values)

    override fun hashCode(): Int = values.contentHashCode()

    companion object {
        /** Identity matrix. */
        fun identity(): ColorMatrix =
            ColorMatrix(
                doubleArrayOf(
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                ),
            )

        /** Saturation scale: 0 = grayscale, 1 = identity, >1 oversaturates. */
        fun saturation(amount: Double): ColorMatrix {
            val inv = 1.0 - amount
            val r = 0.2126 * inv
            val g = 0.7152 * inv
            val b = 0.0722 * inv
            return ColorMatrix(
                doubleArrayOf(
                    r + amount,
                    g,
                    b,
                    0.0,
                    0.0,
                    r,
                    g + amount,
                    b,
                    0.0,
                    0.0,
                    r,
                    g,
                    b + amount,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                ),
            )
        }

        /** Grayscale (Rec. 709). */
        fun grayscale(): ColorMatrix = saturation(0.0)

        /** Sepia tone. */
        fun sepia(): ColorMatrix =
            ColorMatrix(
                doubleArrayOf(
                    0.393,
                    0.769,
                    0.189,
                    0.0,
                    0.0,
                    0.349,
                    0.686,
                    0.168,
                    0.0,
                    0.0,
                    0.272,
                    0.534,
                    0.131,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                ),
            )

        /** RGB inversion, alpha kept. */
        fun invert(): ColorMatrix =
            ColorMatrix(
                doubleArrayOf(
                    -1.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    -1.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    -1.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                ),
            )

        /** Brightness offset (-1..1) and contrast scale around 0.5. */
        fun brightnessContrast(
            brightness: Double,
            contrast: Double,
        ): ColorMatrix {
            val offset = brightness + 0.5 * (1.0 - contrast)
            return ColorMatrix(
                doubleArrayOf(
                    contrast,
                    0.0,
                    0.0,
                    0.0,
                    offset,
                    0.0,
                    contrast,
                    0.0,
                    0.0,
                    offset,
                    0.0,
                    0.0,
                    contrast,
                    0.0,
                    offset,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                ),
            )
        }

        /** Hue rotation by [degrees] (YIQ-space approximation matrix). */
        fun hueRotate(degrees: Double): ColorMatrix {
            val radians = degreesToRadians(degrees)
            val cosA = cos(radians)
            val sinA = sin(radians)
            return ColorMatrix(
                doubleArrayOf(
                    0.213 + cosA * 0.787 - sinA * 0.213,
                    0.715 - cosA * 0.715 - sinA * 0.715,
                    0.072 - cosA * 0.072 + sinA * 0.928,
                    0.0,
                    0.0,
                    0.213 - cosA * 0.213 + sinA * 0.143,
                    0.715 + cosA * 0.285 + sinA * 0.140,
                    0.072 - cosA * 0.072 - sinA * 0.283,
                    0.0,
                    0.0,
                    0.213 - cosA * 0.213 - sinA * 0.787,
                    0.715 - cosA * 0.715 + sinA * 0.715,
                    0.072 + cosA * 0.928 + sinA * 0.072,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                ),
            )
        }

        /** Alpha scale. */
        fun alphaScale(factor: Double): ColorMatrix =
            ColorMatrix(
                doubleArrayOf(
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    factor,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )

        /** Channel swap helper: builds a permutation matrix from channel indices. */
        fun channelPermutation(
            r: Int,
            g: Int,
            b: Int,
        ): ColorMatrix {
            val values = DoubleArray(20)
            val sources = intArrayOf(r, g, b)
            for (row in 0 until 3) {
                require(sources[row] in 0..2) { "channel index out of range" }
                values[row * 5 + sources[row]] = 1.0
            }
            values[3 * 5 + 3] = 1.0
            return ColorMatrix(values)
        }
    }
}

/** Rounds a premultiplied float channel sum to a packed int channel. */
internal fun premulChannel(value: Double): Int = (clamp01(value) * 255.0).roundToInt()
