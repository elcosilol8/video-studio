package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Buffer effects: convolution, blur, shadow synthesis, morphology and color
 * adjustments. All operate in premultiplied space and return new buffers
 * unless documented in-place.
 */
object BufferEffects {
    /**
     * Generic convolution with a square [kernel] (row-major, odd size).
     * Result = sum(kernel * premul) / [divisor] + [offset] per channel;
     * alpha is convolved too unless [preserveAlpha].
     */
    fun convolution(
        buffer: PixelBuffer,
        kernel: DoubleArray,
        divisor: Double = kernel.sum().takeIf { it != 0.0 } ?: 1.0,
        offset: Double = 0.0,
        preserveAlpha: Boolean = false,
    ): PixelBuffer {
        val size = sqrt(kernel.size.toDouble()).roundToInt()
        require(size * size == kernel.size && size % 2 == 1) {
            "kernel must be square with odd size"
        }
        val radius = size / 2
        val out = PixelBuffer(buffer.width, buffer.height)
        for (y in 0 until buffer.height) {
            for (x in 0 until buffer.width) {
                var a = 0.0
                var r = 0.0
                var g = 0.0
                var b = 0.0
                for (ky in -radius..radius) {
                    for (kx in -radius..radius) {
                        val sx = (x + kx).coerceIn(0, buffer.width - 1)
                        val sy = (y + ky).coerceIn(0, buffer.height - 1)
                        val c = ArgbColor(buffer.pixels[sy * buffer.width + sx])
                        val w = kernel[(ky + radius) * size + (kx + radius)]
                        val af = c.alphaF()
                        a += af * w
                        r += c.redF() * af * w
                        g += c.greenF() * af * w
                        b += c.blueF() * af * w
                    }
                }
                a = a / divisor + offset
                r = r / divisor + offset
                g = g / divisor + offset
                b = b / divisor + offset
                val srcAlpha = ArgbColor(buffer.pixels[y * buffer.width + x]).alphaF()
                val outAlpha = if (preserveAlpha) srcAlpha else clamp01(a)
                out.pixels[y * buffer.width + x] =
                    if (outAlpha <= 0.0) {
                        0
                    } else if (preserveAlpha) {
                        // r/g/b are premultiplied by convolved alpha; unpremultiply by it.
                        val denom = if (abs(a) < 1e-9) 1.0 else a
                        ArgbColor.fromFloats(r / denom, g / denom, b / denom, outAlpha).argb
                    } else {
                        ArgbColor.fromFloats(r / outAlpha, g / outAlpha, b / outAlpha, outAlpha).argb
                    }
            }
        }
        return out
    }

    /** Box blur, [passes] iterations (3 passes approximate a Gaussian). */
    fun boxBlur(
        buffer: PixelBuffer,
        radius: Int,
        passes: Int = 1,
    ): PixelBuffer {
        require(radius >= 0) { "radius must be >= 0" }
        if (radius == 0) return buffer.copy()
        var current = buffer
        repeat(passes) {
            current = boxBlurPass(current, radius, horizontal = true)
            current = boxBlurPass(current, radius, horizontal = false)
        }
        return current
    }

    private fun boxBlurPass(
        buffer: PixelBuffer,
        radius: Int,
        horizontal: Boolean,
    ): PixelBuffer {
        val out = PixelBuffer(buffer.width, buffer.height)
        val window = radius * 2 + 1
        // Premultiplied float scratch.
        val premul = FloatArray(buffer.pixelCount * 4)
        for (i in buffer.pixels.indices) {
            val c = ArgbColor(buffer.pixels[i])
            val af = c.alphaF().toFloat()
            premul[i * 4] = af
            premul[i * 4 + 1] = (c.redF() * af).toFloat()
            premul[i * 4 + 2] = (c.greenF() * af).toFloat()
            premul[i * 4 + 3] = (c.blueF() * af).toFloat()
        }
        for (y in 0 until buffer.height) {
            for (x in 0 until buffer.width) {
                var a = 0f
                var r = 0f
                var g = 0f
                var b = 0f
                for (k in -radius..radius) {
                    val sx = if (horizontal) (x + k).coerceIn(0, buffer.width - 1) else x
                    val sy = if (horizontal) y else (y + k).coerceIn(0, buffer.height - 1)
                    val idx = (sy * buffer.width + sx) * 4
                    a += premul[idx]
                    r += premul[idx + 1]
                    g += premul[idx + 2]
                    b += premul[idx + 3]
                }
                a /= window
                r /= window
                g /= window
                b /= window
                out.pixels[y * buffer.width + x] =
                    if (a <= 0f) {
                        0
                    } else {
                        ArgbColor
                            .fromFloats(
                                (r / a).toDouble(),
                                (g / a).toDouble(),
                                (b / a).toDouble(),
                                a.toDouble(),
                            ).argb
                    }
            }
        }
        return out
    }

    /** Gaussian blur with standard deviation [sigma] (kernel radius = ceil(3*sigma)). */
    fun gaussianBlur(
        buffer: PixelBuffer,
        sigma: Double,
    ): PixelBuffer {
        require(sigma >= 0.0) { "sigma must be >= 0" }
        if (sigma < 0.01) return buffer.copy()
        val radius = max(1, ceil(sigma * 3.0).toInt())
        val weights = DoubleArray(radius * 2 + 1)
        var sum = 0.0
        for (i in weights.indices) {
            val d = (i - radius).toDouble()
            weights[i] = exp(-(d * d) / (2.0 * sigma * sigma))
            sum += weights[i]
        }
        for (i in weights.indices) weights[i] /= sum
        val horizontal = separablePass(buffer, weights, horizontal = true)
        return separablePass(horizontal, weights, horizontal = false)
    }

    private fun separablePass(
        buffer: PixelBuffer,
        weights: DoubleArray,
        horizontal: Boolean,
    ): PixelBuffer {
        val radius = weights.size / 2
        val out = PixelBuffer(buffer.width, buffer.height)
        for (y in 0 until buffer.height) {
            for (x in 0 until buffer.width) {
                var a = 0.0
                var r = 0.0
                var g = 0.0
                var b = 0.0
                for (k in -radius..radius) {
                    val sx = if (horizontal) (x + k).coerceIn(0, buffer.width - 1) else x
                    val sy = if (horizontal) y else (y + k).coerceIn(0, buffer.height - 1)
                    val c = ArgbColor(buffer.pixels[sy * buffer.width + sx])
                    val w = weights[k + radius]
                    val af = c.alphaF()
                    a += af * w
                    r += c.redF() * af * w
                    g += c.greenF() * af * w
                    b += c.blueF() * af * w
                }
                out.pixels[y * buffer.width + x] =
                    if (a <= 0.0) {
                        0
                    } else {
                        ArgbColor.fromFloats(r / a, g / a, b / a, a).argb
                    }
            }
        }
        return out
    }

    /** Unsharp-mask style sharpen; [amount] 0..2 typical. */
    fun sharpen(
        buffer: PixelBuffer,
        amount: Double = 1.0,
    ): PixelBuffer {
        val a = amount
        val kernel =
            doubleArrayOf(
                0.0,
                -a,
                0.0,
                -a,
                1.0 + 4.0 * a,
                -a,
                0.0,
                -a,
                0.0,
            )
        return convolution(buffer, kernel, divisor = 1.0, preserveAlpha = true)
    }

    /** Sobel edge magnitude as grayscale, alpha preserved. */
    fun edgeDetect(
        buffer: PixelBuffer,
        strength: Double = 1.0,
    ): PixelBuffer {
        val out = PixelBuffer(buffer.width, buffer.height)

        fun lumAt(
            x: Int,
            y: Int,
        ): Double {
            val sx = x.coerceIn(0, buffer.width - 1)
            val sy = y.coerceIn(0, buffer.height - 1)
            return ArgbColor(buffer.pixels[sy * buffer.width + sx]).luminance()
        }
        for (y in 0 until buffer.height) {
            for (x in 0 until buffer.width) {
                val gx =
                    -lumAt(x - 1, y - 1) - 2 * lumAt(x - 1, y) - lumAt(x - 1, y + 1) +
                        lumAt(x + 1, y - 1) + 2 * lumAt(x + 1, y) + lumAt(x + 1, y + 1)
                val gy =
                    -lumAt(x - 1, y - 1) - 2 * lumAt(x, y - 1) - lumAt(x + 1, y - 1) +
                        lumAt(x - 1, y + 1) + 2 * lumAt(x, y + 1) + lumAt(x + 1, y + 1)
                val magnitude = clamp01(sqrt(gx * gx + gy * gy) * strength)
                val alpha = ArgbColor(buffer.pixels[y * buffer.width + x]).alpha
                out.pixels[y * buffer.width + x] =
                    ArgbColor.fromFloats(magnitude, magnitude, magnitude, alpha / 255.0).argb
            }
        }
        return out
    }

    /** Emboss relief. */
    fun emboss(buffer: PixelBuffer): PixelBuffer {
        val kernel =
            doubleArrayOf(
                -2.0,
                -1.0,
                0.0,
                -1.0,
                1.0,
                1.0,
                0.0,
                1.0,
                2.0,
            )
        return convolution(buffer, kernel, divisor = 1.0, offset = 0.5, preserveAlpha = true)
    }

    /**
     * Drop shadow of [buffer]'s alpha silhouette: a new buffer grown by the
     * blur spread, shadow color at [shadow] offset, blurred. The source
     * content is NOT included; composite source over the result.
     */
    fun dropShadow(
        buffer: PixelBuffer,
        shadow: Shadow,
    ): PixelBuffer {
        val spread = ceil(shadow.spread()).toInt()
        val outW = buffer.width + spread * 2
        val outH = buffer.height + spread * 2
        val silhouette = PixelBuffer(outW, outH)
        val dx = spread + shadow.offset.x.roundToInt()
        val dy = spread + shadow.offset.y.roundToInt()
        for (y in 0 until buffer.height) {
            for (x in 0 until buffer.width) {
                val srcAlpha = ArgbColor(buffer.pixels[y * buffer.width + x]).alphaF()
                if (srcAlpha == 0.0) continue
                silhouette[dx + x, dy + y] =
                    shadow.color.withAlphaFactor(srcAlpha)
            }
        }
        return if (shadow.blurRadius > 0.0) {
            gaussianBlur(silhouette, shadow.blurRadius / 2.0)
        } else {
            silhouette
        }
    }

    /** Dilates alpha by [radius] (max filter on alpha, color from the max pixel). */
    fun dilateAlpha(
        buffer: PixelBuffer,
        radius: Int,
    ): PixelBuffer = morphAlpha(buffer, radius, dilate = true)

    /** Erodes alpha by [radius] (min filter on alpha). */
    fun erodeAlpha(
        buffer: PixelBuffer,
        radius: Int,
    ): PixelBuffer = morphAlpha(buffer, radius, dilate = false)

    private fun morphAlpha(
        buffer: PixelBuffer,
        radius: Int,
        dilate: Boolean,
    ): PixelBuffer {
        require(radius >= 0) { "radius must be >= 0" }
        if (radius == 0) return buffer.copy()
        val out = PixelBuffer(buffer.width, buffer.height)
        for (y in 0 until buffer.height) {
            for (x in 0 until buffer.width) {
                var bestAlpha = if (dilate) -1 else 256
                var bestPixel = 0
                for (dy in -radius..radius) {
                    for (dx in -radius..radius) {
                        val sx = x + dx
                        val sy = y + dy
                        if (sx !in 0 until buffer.width || sy !in 0 until buffer.height) continue
                        val pixel = buffer.pixels[sy * buffer.width + sx]
                        val alpha = (pixel ushr 24) and 0xFF
                        val better = if (dilate) alpha > bestAlpha else alpha < bestAlpha
                        if (better) {
                            bestAlpha = alpha
                            bestPixel = pixel
                        }
                    }
                }
                out.pixels[y * buffer.width + x] =
                    if (dilate) {
                        bestPixel
                    } else {
                        ArgbColor(buffer.pixels[y * buffer.width + x])
                            .withAlpha(max(0, bestAlpha))
                            .argb
                    }
            }
        }
        return out
    }

    /** Outline: dilated silhouette in [color] behind the source. */
    fun outline(
        buffer: PixelBuffer,
        radius: Int,
        color: ArgbColor,
    ): PixelBuffer {
        val dilated = dilateAlpha(buffer, radius)
        val out = PixelBuffer(buffer.width, buffer.height)
        for (i in out.pixels.indices) {
            val alpha = ArgbColor(dilated.pixels[i]).alphaF()
            out.pixels[i] = color.withAlphaFactor(alpha).argb
        }
        out.blit(buffer, 0, 0)
        return out
    }

    /** Darkens edges radially; [strength] 0..1, [radius] fraction of half-diagonal. */
    fun vignette(
        buffer: PixelBuffer,
        strength: Double,
        radius: Double = 0.75,
    ): PixelBuffer {
        val out = buffer.copy()
        val cx = buffer.width / 2.0
        val cy = buffer.height / 2.0
        val maxDistance = sqrt(cx * cx + cy * cy)
        for (y in 0 until buffer.height) {
            for (x in 0 until buffer.width) {
                val distance = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / maxDistance
                val factor =
                    1.0 - clamp01(strength) *
                        smoothstep((distance - radius) / max(0.0001, 1.0 - radius))
                val c = ArgbColor(out.pixels[y * buffer.width + x])
                out.pixels[y * buffer.width + x] =
                    ArgbColor
                        .fromFloats(
                            c.redF() * factor,
                            c.greenF() * factor,
                            c.blueF() * factor,
                            c.alphaF(),
                        ).argb
            }
        }
        return out
    }

    /** Posterizes each RGB channel to [levels] steps. */
    fun posterize(
        buffer: PixelBuffer,
        levels: Int,
    ): PixelBuffer {
        require(levels >= 2) { "levels must be >= 2" }
        val out = PixelBuffer(buffer.width, buffer.height)

        fun quantize(v: Double): Double = (v * (levels - 1)).roundToInt().toDouble() / (levels - 1)
        for (i in buffer.pixels.indices) {
            val c = ArgbColor(buffer.pixels[i])
            out.pixels[i] =
                ArgbColor
                    .fromFloats(
                        quantize(c.redF()),
                        quantize(c.greenF()),
                        quantize(c.blueF()),
                        c.alphaF(),
                    ).argb
        }
        return out
    }

    /** Thresholds luminance to black/white at [level] (0..1), alpha kept. */
    fun threshold(
        buffer: PixelBuffer,
        level: Double = 0.5,
    ): PixelBuffer {
        val out = PixelBuffer(buffer.width, buffer.height)
        for (i in buffer.pixels.indices) {
            val c = ArgbColor(buffer.pixels[i])
            val v = if (c.luminance() >= level) 1.0 else 0.0
            out.pixels[i] = ArgbColor.fromFloats(v, v, v, c.alphaF()).argb
        }
        return out
    }

    /** Deterministic monochrome noise blended by [amount], seeded. */
    fun noise(
        buffer: PixelBuffer,
        amount: Double,
        seed: Long = 42L,
    ): PixelBuffer {
        val out = buffer.copy()
        var state = if (seed == 0L) 1L else seed

        fun nextRandom(): Double {
            // xorshift64
            state = state xor (state shl 13)
            state = state xor (state ushr 7)
            state = state xor (state shl 17)
            return ((state ushr 11) and 0x1FFFFFFFFFFFFFL).toDouble() /
                0x20000000000000L.toDouble()
        }
        val k = clamp01(amount)
        for (i in out.pixels.indices) {
            val c = ArgbColor(out.pixels[i])
            val n = nextRandom()
            out.pixels[i] =
                ArgbColor
                    .fromFloats(
                        lerpDouble(c.redF(), n, k),
                        lerpDouble(c.greenF(), n, k),
                        lerpDouble(c.blueF(), n, k),
                        c.alphaF(),
                    ).argb
        }
        return out
    }

    /** Applies a color matrix, returning a new buffer. */
    fun colorMatrix(
        buffer: PixelBuffer,
        matrix: ColorMatrix,
    ): PixelBuffer {
        val out = buffer.copy()
        matrix.applyInPlace(out)
        return out
    }

    /** Brightness/contrast adjustment. */
    fun brightnessContrast(
        buffer: PixelBuffer,
        brightness: Double,
        contrast: Double,
    ): PixelBuffer = colorMatrix(buffer, ColorMatrix.brightnessContrast(brightness, contrast))

    /** Saturation adjustment (0 = gray, 1 = identity). */
    fun saturation(
        buffer: PixelBuffer,
        amount: Double,
    ): PixelBuffer = colorMatrix(buffer, ColorMatrix.saturation(amount))

    /** Inverts RGB. */
    fun invert(buffer: PixelBuffer): PixelBuffer = colorMatrix(buffer, ColorMatrix.invert())

    /** Blends two same-size buffers by [t] in premultiplied space. */
    fun blendBuffers(
        a: PixelBuffer,
        b: PixelBuffer,
        t: Double,
    ): PixelBuffer {
        require(a.width == b.width && a.height == b.height) { "buffer size mismatch" }
        val out = PixelBuffer(a.width, a.height)
        for (i in a.pixels.indices) {
            out.pixels[i] =
                ArgbColor(a.pixels[i])
                    .lerpPremultiplied(ArgbColor(b.pixels[i]), t)
                    .argb
        }
        return out
    }

    /** Alpha-multiplies a copy by a mask (mask may be smaller; outside = 0). */
    fun applyMask(
        buffer: PixelBuffer,
        mask: AlphaMask,
        invert: Boolean = false,
    ): PixelBuffer {
        val out = PixelBuffer(buffer.width, buffer.height)
        for (y in 0 until buffer.height) {
            for (x in 0 until buffer.width) {
                var m = mask[x, y]
                if (invert) m = 1.0 - m
                out.pixels[y * buffer.width + x] =
                    ArgbColor(buffer.pixels[y * buffer.width + x])
                        .withAlphaFactor(m)
                        .argb
            }
        }
        return out
    }

    /** Feathered mask: mask blurred by [radius] then applied. */
    fun applyFeatheredMask(
        buffer: PixelBuffer,
        mask: AlphaMask,
        radius: Double,
    ): PixelBuffer {
        if (radius <= 0.0) return applyMask(buffer, mask)
        val maskBuffer = PixelBuffer(mask.width, mask.height)
        for (i in mask.values.indices) {
            maskBuffer.pixels[i] =
                ArgbColor.WHITE.withAlpha((mask.values[i] * 255).roundToInt()).argb
        }
        val blurred = gaussianBlur(maskBuffer, radius / 2.0)
        return applyMask(buffer, AlphaMask.fromBuffer(blurred))
    }

    /** Glow: blurred bright pass composited under/over the source. */
    fun glow(
        buffer: PixelBuffer,
        radius: Double,
        strength: Double,
    ): PixelBuffer {
        val blurred = gaussianBlur(buffer, max(0.1, radius / 2.0))
        val out = blurred.withAlphaFactor(clamp01(strength))
        out.blit(buffer, 0, 0)
        return out
    }

    /** Pixelate: blocks of [blockSize] replaced by their average color. */
    fun pixelate(
        buffer: PixelBuffer,
        blockSize: Int,
    ): PixelBuffer {
        require(blockSize >= 1) { "blockSize must be >= 1" }
        if (blockSize == 1) return buffer.copy()
        val out = PixelBuffer(buffer.width, buffer.height)
        var by = 0
        while (by < buffer.height) {
            var bx = 0
            while (bx < buffer.width) {
                val w = min(blockSize, buffer.width - bx)
                val h = min(blockSize, buffer.height - by)
                var a = 0.0
                var r = 0.0
                var g = 0.0
                var b = 0.0
                for (y in by until by + h) {
                    for (x in bx until bx + w) {
                        val c = ArgbColor(buffer.pixels[y * buffer.width + x])
                        val af = c.alphaF()
                        a += af
                        r += c.redF() * af
                        g += c.greenF() * af
                        b += c.blueF() * af
                    }
                }
                val n = (w * h).toDouble()
                a /= n
                r /= n
                g /= n
                b /= n
                val color =
                    if (a <= 0.0) {
                        ArgbColor.TRANSPARENT
                    } else {
                        ArgbColor.fromFloats(r / a, g / a, b / a, a)
                    }
                for (y in by until by + h) {
                    for (x in bx until bx + w) {
                        out.pixels[y * buffer.width + x] = color.argb
                    }
                }
                bx += blockSize
            }
            by += blockSize
        }
        return out
    }
}
