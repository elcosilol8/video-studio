package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Mutable ARGB pixel buffer, row-major, straight alpha.
 * This is the rasterizer's output surface and the image source type.
 */
class PixelBuffer(
    val width: Int,
    val height: Int,
    val pixels: IntArray = IntArray(width * height),
) {
    init {
        require(width > 0 && height > 0) { "buffer size must be positive: ${width}x$height" }
        require(pixels.size == width * height) {
            "pixel array size ${pixels.size} != ${width * height}"
        }
    }

    /** Total pixel count. */
    val pixelCount: Int get() = width * height

    /** Bounds rect in pixel coordinates. */
    fun bounds(): Rect = Rect(0.0, 0.0, width.toDouble(), height.toDouble())

    /** True when (x, y) is inside. */
    fun inBounds(
        x: Int,
        y: Int,
    ): Boolean = x in 0 until width && y in 0 until height

    /** Pixel at (x, y); throws outside. */
    operator fun get(
        x: Int,
        y: Int,
    ): ArgbColor {
        require(inBounds(x, y)) { "pixel out of bounds: ($x, $y) in ${width}x$height" }
        return ArgbColor(pixels[y * width + x])
    }

    /** Pixel at (x, y), or [fallback] outside. */
    fun getOr(
        x: Int,
        y: Int,
        fallback: ArgbColor = ArgbColor.TRANSPARENT,
    ): ArgbColor = if (inBounds(x, y)) ArgbColor(pixels[y * width + x]) else fallback

    /** Sets a pixel; silently ignores out-of-bounds writes (clip-friendly). */
    operator fun set(
        x: Int,
        y: Int,
        color: ArgbColor,
    ) {
        if (inBounds(x, y)) pixels[y * width + x] = color.argb
    }

    /** Fills the whole buffer. */
    fun fill(color: ArgbColor) {
        pixels.fill(color.argb)
    }

    /** Fills an axis-aligned rect, clipped to the buffer. */
    fun fillRect(
        rect: Rect,
        color: ArgbColor,
    ) {
        val x0 = max(0, kotlin.math.floor(rect.left).toInt())
        val y0 = max(0, kotlin.math.floor(rect.top).toInt())
        val x1 = min(width, kotlin.math.ceil(rect.right).toInt())
        val y1 = min(height, kotlin.math.ceil(rect.bottom).toInt())
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                pixels[y * width + x] = color.argb
            }
        }
    }

    /** Deep copy. */
    fun copy(): PixelBuffer = PixelBuffer(width, height, pixels.copyOf())

    /** Sub-buffer copy; [rect] is clipped, result may be smaller. Null when disjoint. */
    fun subBuffer(rect: Rect): PixelBuffer? {
        val clipped = rect.intersection(bounds())
        if (clipped.isEmpty()) return null
        val x0 = clipped.left.toInt()
        val y0 = clipped.top.toInt()
        val w = clipped.width.toInt()
        val h = clipped.height.toInt()
        if (w <= 0 || h <= 0) return null
        val out = PixelBuffer(w, h)
        for (y in 0 until h) {
            System.arraycopy(pixels, (y0 + y) * width + x0, out.pixels, y * w, w)
        }
        return out
    }

    /**
     * Blits [source] at ([dx], [dy]) compositing with [mode] and [opacity].
     * With [BlendMode.Src] this is a plain copy of the overlap.
     */
    fun blit(
        source: PixelBuffer,
        dx: Int,
        dy: Int,
        mode: BlendMode = BlendMode.Normal,
        opacity: Double = 1.0,
    ) {
        for (sy in 0 until source.height) {
            val ty = dy + sy
            if (ty !in 0 until height) continue
            for (sx in 0 until source.width) {
                val tx = dx + sx
                if (tx !in 0 until width) continue
                val src = ArgbColor(source.pixels[sy * source.width + sx])
                if (src.isTransparent() && mode == BlendMode.Normal) continue
                val index = ty * width + tx
                pixels[index] = BlendMath.compositePacked(mode, src, pixels[index], opacity)
            }
        }
    }

    /** Horizontally flipped copy. */
    fun flippedHorizontally(): PixelBuffer {
        val out = PixelBuffer(width, height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                out.pixels[y * width + (width - 1 - x)] = pixels[y * width + x]
            }
        }
        return out
    }

    /** Vertically flipped copy. */
    fun flippedVertically(): PixelBuffer {
        val out = PixelBuffer(width, height)
        for (y in 0 until height) {
            System.arraycopy(pixels, y * width, out.pixels, (height - 1 - y) * width, width)
        }
        return out
    }

    /** Copy rotated 90 degrees clockwise; dimensions swap. */
    fun rotated90Clockwise(): PixelBuffer {
        val out = PixelBuffer(height, width)
        for (y in 0 until height) {
            for (x in 0 until width) {
                out.pixels[x * height + (height - 1 - y)] = pixels[y * width + x]
            }
        }
        return out
    }

    /** Nearest-neighbor scale to a new size. */
    fun scaledNearest(
        newWidth: Int,
        newHeight: Int,
    ): PixelBuffer {
        require(newWidth > 0 && newHeight > 0) { "invalid scale target" }
        val out = PixelBuffer(newWidth, newHeight)
        for (y in 0 until newHeight) {
            val sy = (y.toDouble() / newHeight * height).toInt().coerceIn(0, height - 1)
            for (x in 0 until newWidth) {
                val sx = (x.toDouble() / newWidth * width).toInt().coerceIn(0, width - 1)
                out.pixels[y * newWidth + x] = pixels[sy * width + sx]
            }
        }
        return out
    }

    /** Bilinear scale (premultiplied interpolation, no dark fringes). */
    fun scaledBilinear(
        newWidth: Int,
        newHeight: Int,
    ): PixelBuffer {
        require(newWidth > 0 && newHeight > 0) { "invalid scale target" }
        val out = PixelBuffer(newWidth, newHeight)
        for (y in 0 until newHeight) {
            val srcY = (y + 0.5) / newHeight * height - 0.5
            for (x in 0 until newWidth) {
                val srcX = (x + 0.5) / newWidth * width - 0.5
                out.pixels[y * newWidth + x] =
                    ImageSampler.sampleBilinear(this, srcX, srcY, TileMode.Clamp).argb
            }
        }
        return out
    }

    /** Box downsample by an integer [factor] (supersampling resolve). */
    fun downsampled(factor: Int): PixelBuffer {
        require(factor >= 1) { "factor must be >= 1" }
        if (factor == 1) return copy()
        val outW = max(1, width / factor)
        val outH = max(1, height / factor)
        val out = PixelBuffer(outW, outH)
        val n = factor * factor
        for (y in 0 until outH) {
            for (x in 0 until outW) {
                var a = 0.0
                var r = 0.0
                var g = 0.0
                var b = 0.0
                var samples = 0
                for (dy in 0 until factor) {
                    for (dx in 0 until factor) {
                        val sx = x * factor + dx
                        val sy = y * factor + dy
                        if (sx >= width || sy >= height) continue
                        samples++
                        val c = ArgbColor(pixels[sy * width + sx])
                        val af = c.alphaF()
                        a += af
                        r += c.redF() * af
                        g += c.greenF() * af
                        b += c.blueF() * af
                    }
                }
                val divisor = if (samples == 0) n.toDouble() else samples.toDouble()
                a /= divisor
                r /= divisor
                g /= divisor
                b /= divisor
                out.pixels[y * outW + x] =
                    if (a <= 0.0) {
                        0
                    } else {
                        ArgbColor.fromFloats(r / a, g / a, b / a, a).argb
                    }
            }
        }
        return out
    }

    /** FNV-1a 64-bit checksum over dimensions and pixels. */
    fun checksum(): Long {
        var hash = -3750763034362895579L // FNV offset basis

        fun mix(value: Int) {
            for (shift in 0..24 step 8) {
                hash = hash xor ((value ushr shift) and 0xFF).toLong()
                hash *= 1099511628211L // FNV prime
            }
        }
        mix(width)
        mix(height)
        for (p in pixels) mix(p)
        return hash
    }

    /** True when size and every pixel match. */
    fun contentEquals(other: PixelBuffer): Boolean = width == other.width && height == other.height && pixels.contentEquals(other.pixels)

    /** Average color in premultiplied space, returned straight. */
    fun averageColor(): ArgbColor {
        var a = 0.0
        var r = 0.0
        var g = 0.0
        var b = 0.0
        for (p in pixels) {
            val c = ArgbColor(p)
            val af = c.alphaF()
            a += af
            r += c.redF() * af
            g += c.greenF() * af
            b += c.blueF() * af
        }
        val n = pixelCount.toDouble()
        a /= n
        r /= n
        g /= n
        b /= n
        if (a <= 0.0) return ArgbColor.TRANSPARENT
        return ArgbColor.fromFloats(r / a, g / a, b / a, a)
    }

    /** Bounds of pixels with alpha > [alphaThreshold], or null when none. */
    fun contentBounds(alphaThreshold: Int = 0): Rect? {
        var l = width
        var t = height
        var r = -1
        var b = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (((pixels[y * width + x] ushr 24) and 0xFF) > alphaThreshold) {
                    l = min(l, x)
                    t = min(t, y)
                    r = max(r, x)
                    b = max(b, y)
                }
            }
        }
        if (r < 0) return null
        return Rect(l.toDouble(), t.toDouble(), (r + 1).toDouble(), (b + 1).toDouble())
    }

    /** Copy cropped to content bounds; null when fully transparent. */
    fun croppedToContent(alphaThreshold: Int = 0): PixelBuffer? {
        val bounds = contentBounds(alphaThreshold) ?: return null
        return subBuffer(bounds)
    }

    /** Histogram of one channel (0=A, 1=R, 2=G, 3=B), 256 bins. */
    fun histogram(channel: Int): IntArray {
        require(channel in 0..3) { "channel must be 0..3" }
        val shift = 24 - channel * 8
        val bins = IntArray(256)
        for (p in pixels) bins[(p ushr shift) and 0xFF]++
        return bins
    }

    /** Fraction of pixels with alpha above [threshold]. */
    fun coverage(threshold: Int = 0): Double {
        var count = 0
        for (p in pixels) if (((p ushr 24) and 0xFF) > threshold) count++
        return count.toDouble() / pixelCount
    }

    /** New buffer with every alpha multiplied by [factor]. */
    fun withAlphaFactor(factor: Double): PixelBuffer {
        val out = PixelBuffer(width, height)
        for (i in pixels.indices) {
            out.pixels[i] = ArgbColor(pixels[i]).withAlphaFactor(factor).argb
        }
        return out
    }

    /** New buffer with RGB premultiplied into the packed ints (alpha kept). */
    fun premultiplied(): PixelBuffer {
        val out = PixelBuffer(width, height)
        for (i in pixels.indices) out.pixels[i] = ArgbColor(pixels[i]).toPremultipliedInt()
        return out
    }

    /** Difference statistics against [other] (same size required). */
    fun diff(other: PixelBuffer): BufferDiff {
        require(width == other.width && height == other.height) {
            "diff needs same size: ${width}x$height vs ${other.width}x${other.height}"
        }
        var differing = 0
        var maxDelta = 0
        var sumAbs = 0L
        var sumSq = 0.0
        for (i in pixels.indices) {
            val a = pixels[i]
            val b = other.pixels[i]
            if (a != b) differing++
            for (shift in 0..24 step 8) {
                val d = abs(((a ushr shift) and 0xFF) - ((b ushr shift) and 0xFF))
                maxDelta = max(maxDelta, d)
                sumAbs += d
                sumSq += d.toDouble() * d
            }
        }
        val channelCount = pixelCount.toDouble() * 4.0
        val mse = sumSq / channelCount
        val psnr = if (mse == 0.0) Double.POSITIVE_INFINITY else 10.0 * log10(255.0 * 255.0 / mse)
        return BufferDiff(
            differingPixels = differing,
            totalPixels = pixelCount,
            maxChannelDelta = maxDelta,
            meanAbsoluteError = sumAbs / channelCount,
            meanSquaredError = mse,
            psnrDb = psnr,
        )
    }

    override fun toString(): String = "PixelBuffer(${width}x$height)"

    companion object {
        /** Buffer filled with [color]. */
        fun filled(
            width: Int,
            height: Int,
            color: ArgbColor,
        ): PixelBuffer {
            val buffer = PixelBuffer(width, height)
            buffer.fill(color)
            return buffer
        }

        /** Checkerboard, useful as image placeholder and in tests. */
        fun checkerboard(
            width: Int,
            height: Int,
            cell: Int,
            colorA: ArgbColor,
            colorB: ArgbColor,
        ): PixelBuffer {
            require(cell > 0) { "cell must be positive" }
            val out = PixelBuffer(width, height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val even = (x / cell + y / cell) % 2 == 0
                    out.pixels[y * width + x] = (if (even) colorA else colorB).argb
                }
            }
            return out
        }

        /** Horizontal two-color gradient buffer. */
        fun horizontalGradient(
            width: Int,
            height: Int,
            from: ArgbColor,
            to: ArgbColor,
        ): PixelBuffer {
            val out = PixelBuffer(width, height)
            for (x in 0 until width) {
                val t = if (width == 1) 0.0 else x.toDouble() / (width - 1)
                val color = from.lerpPremultiplied(to, t).argb
                for (y in 0 until height) out.pixels[y * width + x] = color
            }
            return out
        }
    }
}

/** Result of [PixelBuffer.diff]. */
data class BufferDiff(
    val differingPixels: Int,
    val totalPixels: Int,
    val maxChannelDelta: Int,
    val meanAbsoluteError: Double,
    val meanSquaredError: Double,
    val psnrDb: Double,
) {
    /** Fraction of pixels that differ at all. */
    fun differingFraction(): Double = if (totalPixels == 0) 0.0 else differingPixels.toDouble() / totalPixels

    /** True when buffers are pixel-identical. */
    fun isIdentical(): Boolean = differingPixels == 0

    /** True when every channel is within [tolerance]. */
    fun withinTolerance(tolerance: Int): Boolean = maxChannelDelta <= tolerance
}

/** Alpha-only mask, values 0.0..1.0, row-major. */
class AlphaMask(
    val width: Int,
    val height: Int,
    val values: FloatArray = FloatArray(width * height),
) {
    init {
        require(width > 0 && height > 0) { "mask size must be positive" }
        require(values.size == width * height) { "mask array size mismatch" }
    }

    /** Mask value at (x, y), 0 outside. */
    operator fun get(
        x: Int,
        y: Int,
    ): Double = if (x in 0 until width && y in 0 until height) values[y * width + x].toDouble() else 0.0

    /** Sets a mask value (clamped), ignoring out-of-bounds. */
    operator fun set(
        x: Int,
        y: Int,
        value: Double,
    ) {
        if (x in 0 until width && y in 0 until height) {
            values[y * width + x] = clamp01(value).toFloat()
        }
    }

    /** Fills the mask with one value. */
    fun fill(value: Double) {
        values.fill(clamp01(value).toFloat())
    }

    /** Deep copy. */
    fun copy(): AlphaMask = AlphaMask(width, height, values.copyOf())

    /** Intersect: this = min(this, other) per pixel. Sizes must match. */
    fun intersectWith(other: AlphaMask) {
        require(width == other.width && height == other.height) { "mask size mismatch" }
        for (i in values.indices) values[i] = min(values[i], other.values[i])
    }

    /** Difference: this = this * (1 - other). */
    fun subtract(other: AlphaMask) {
        require(width == other.width && height == other.height) { "mask size mismatch" }
        for (i in values.indices) values[i] = values[i] * (1.0f - other.values[i])
    }

    /** Inverted copy (1 - value). */
    fun inverted(): AlphaMask {
        val out = AlphaMask(width, height)
        for (i in values.indices) out.values[i] = 1.0f - values[i]
        return out
    }

    /** Mean mask value. */
    fun mean(): Double = values.sumOf { it.toDouble() } / values.size

    companion object {
        /** Mask extracted from a buffer's alpha channel. */
        fun fromBuffer(buffer: PixelBuffer): AlphaMask {
            val mask = AlphaMask(buffer.width, buffer.height)
            for (i in buffer.pixels.indices) {
                mask.values[i] = ((buffer.pixels[i] ushr 24) and 0xFF) / 255.0f
            }
            return mask
        }

        /** Mask from luminance (luma matte). */
        fun fromLuminance(buffer: PixelBuffer): AlphaMask {
            val mask = AlphaMask(buffer.width, buffer.height)
            for (i in buffer.pixels.indices) {
                val c = ArgbColor(buffer.pixels[i])
                mask.values[i] = (c.luminance() * c.alphaF()).toFloat()
            }
            return mask
        }
    }
}

/** Rounds a channel float to the nearest 0..255 int. */
internal fun channelToInt(value: Double): Int = (clamp01(value) * 255.0).roundToInt()
