package com.rotalex.videostudio.core.engine.engine2.kernel

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin reference kernels.
 *
 * These are the canonical implementations the SkSL/JNI gate compares
 * against (idea 60): a native kernel is only adopted if it matches these
 * within tolerance and beats them by the gate margin. They operate on
 * RGBA float buffers in [0,1], are deterministic (fixed iteration order,
 * no parallelism), and double as the fallback on any platform without a
 * proven native path.
 */

class RgbaImage(
    val width: Int,
    val height: Int,
    val pixels: FloatArray,
) {
    init {
        require(width > 0 && height > 0)
        require(pixels.size == width * height * 4) { "pixel buffer size mismatch" }
    }

    fun index(
        x: Int,
        y: Int,
    ): Int = (y * width + x) * 4

    fun get(
        x: Int,
        y: Int,
        channel: Int,
    ): Float = pixels[index(x.coerceIn(0, width - 1), y.coerceIn(0, height - 1)) + channel]

    fun set(
        x: Int,
        y: Int,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
    ) {
        val i = index(x, y)
        pixels[i] = r
        pixels[i + 1] = g
        pixels[i + 2] = b
        pixels[i + 3] = a
    }

    fun copy(): RgbaImage = RgbaImage(width, height, pixels.copyOf())

    companion object {
        fun solid(
            width: Int,
            height: Int,
            r: Float,
            g: Float,
            b: Float,
            a: Float = 1f,
        ): RgbaImage {
            val pixels = FloatArray(width * height * 4)
            var i = 0
            while (i < pixels.size) {
                pixels[i] = r
                pixels[i + 1] = g
                pixels[i + 2] = b
                pixels[i + 3] = a
                i += 4
            }
            return RgbaImage(width, height, pixels)
        }

        fun gradient(
            width: Int,
            height: Int,
        ): RgbaImage {
            val image = RgbaImage(width, height, FloatArray(width * height * 4))
            for (y in 0 until height) {
                for (x in 0 until width) {
                    image.set(
                        x,
                        y,
                        x.toFloat() / max(1, width - 1),
                        y.toFloat() / max(1, height - 1),
                        0.5f,
                        1f,
                    )
                }
            }
            return image
        }
    }
}

object ReferenceKernels {
    /** Separable box blur, edge-clamped. Radius 0 returns a copy. */
    fun boxBlur(
        src: RgbaImage,
        radius: Int,
    ): RgbaImage {
        require(radius >= 0)
        if (radius == 0) return src.copy()
        val horizontal = RgbaImage(src.width, src.height, FloatArray(src.pixels.size))
        val window = (radius * 2 + 1).toFloat()
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                var r = 0f
                var g = 0f
                var b = 0f
                var a = 0f
                for (dx in -radius..radius) {
                    val i = src.index((x + dx).coerceIn(0, src.width - 1), y)
                    r += src.pixels[i]
                    g += src.pixels[i + 1]
                    b += src.pixels[i + 2]
                    a += src.pixels[i + 3]
                }
                horizontal.set(x, y, r / window, g / window, b / window, a / window)
            }
        }
        val out = RgbaImage(src.width, src.height, FloatArray(src.pixels.size))
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                var r = 0f
                var g = 0f
                var b = 0f
                var a = 0f
                for (dy in -radius..radius) {
                    val i = horizontal.index(x, (y + dy).coerceIn(0, src.height - 1))
                    r += horizontal.pixels[i]
                    g += horizontal.pixels[i + 1]
                    b += horizontal.pixels[i + 2]
                    a += horizontal.pixels[i + 3]
                }
                out.set(x, y, r / window, g / window, b / window, a / window)
            }
        }
        return out
    }

    /** Gaussian blur via three box passes (standard approximation). */
    fun gaussianBlur(
        src: RgbaImage,
        sigma: Double,
    ): RgbaImage {
        require(sigma > 0.0)
        val radius = max(1, (sigma * 1.5).toInt())
        var current = src
        repeat(3) { current = boxBlur(current, radius) }
        return current
    }

    /** Exact separable Gaussian with kernel weights, for parity checks. */
    fun gaussianBlurExact(
        src: RgbaImage,
        sigma: Double,
    ): RgbaImage {
        require(sigma > 0.0)
        val radius = max(1, (sigma * 3).toInt())
        val weights =
            DoubleArray(radius * 2 + 1) { i ->
                val d = (i - radius).toDouble()
                exp(-(d * d) / (2 * sigma * sigma))
            }
        val weightSum = weights.sum()
        for (i in weights.indices) weights[i] /= weightSum

        fun pass(
            input: RgbaImage,
            horizontalPass: Boolean,
        ): RgbaImage {
            val out = RgbaImage(input.width, input.height, FloatArray(input.pixels.size))
            for (y in 0 until input.height) {
                for (x in 0 until input.width) {
                    var r = 0.0
                    var g = 0.0
                    var b = 0.0
                    var a = 0.0
                    for (k in -radius..radius) {
                        val sx = if (horizontalPass) (x + k).coerceIn(0, input.width - 1) else x
                        val sy = if (horizontalPass) y else (y + k).coerceIn(0, input.height - 1)
                        val i = input.index(sx, sy)
                        val w = weights[k + radius]
                        r += input.pixels[i] * w
                        g += input.pixels[i + 1] * w
                        b += input.pixels[i + 2] * w
                        a += input.pixels[i + 3] * w
                    }
                    out.set(x, y, r.toFloat(), g.toFloat(), b.toFloat(), a.toFloat())
                }
            }
            return out
        }
        return pass(pass(src, true), false)
    }

    enum class BlendMode { NORMAL, MULTIPLY, SCREEN, OVERLAY, ADD, DIFFERENCE, SOFT_LIGHT }

    /** Porter-Duff source-over with a blend mode, premultiplied math. */
    fun composite(
        dst: RgbaImage,
        src: RgbaImage,
        opacity: Float,
        mode: BlendMode,
    ): RgbaImage {
        require(dst.width == src.width && dst.height == src.height)
        require(opacity in 0f..1f)
        val out = RgbaImage(dst.width, dst.height, FloatArray(dst.pixels.size))
        var i = 0
        while (i < dst.pixels.size) {
            val sa = src.pixels[i + 3] * opacity
            val da = dst.pixels[i + 3]
            for (c in 0 until 3) {
                val s = src.pixels[i + c]
                val d = dst.pixels[i + c]
                val blended =
                    when (mode) {
                        BlendMode.NORMAL -> s
                        BlendMode.MULTIPLY -> s * d
                        BlendMode.SCREEN -> 1f - (1f - s) * (1f - d)
                        BlendMode.OVERLAY -> if (d < 0.5f) 2f * s * d else 1f - 2f * (1f - s) * (1f - d)
                        BlendMode.ADD -> min(1f, s + d)
                        BlendMode.DIFFERENCE -> abs(s - d)
                        BlendMode.SOFT_LIGHT -> {
                            val d2 = if (d <= 0.25f) ((16f * d - 12f) * d + 4f) * d else sqrt(d.toDouble()).toFloat()
                            if (s <= 0.5f) {
                                d - (1f - 2f * s) * d * (1f - d)
                            } else {
                                d + (2f * s - 1f) * (d2 - d)
                            }
                        }
                    }
                // Blend then source-over with effective alpha.
                out.pixels[i + c] = blended * sa + d * (1f - sa)
            }
            out.pixels[i + 3] = sa + da * (1f - sa)
            i += 4
        }
        return out
    }

    data class ColorGrade(
        val exposureEv: Double = 0.0,
        val contrast: Double = 1.0,
        val saturation: Double = 1.0,
        val temperature: Double = 0.0, // -1 cool .. +1 warm
        val tint: Double = 0.0,
        val lift: Double = 0.0,
        val gamma: Double = 1.0,
        val gain: Double = 1.0,
    )

    fun colorGrade(
        src: RgbaImage,
        grade: ColorGrade,
    ): RgbaImage {
        val out = RgbaImage(src.width, src.height, FloatArray(src.pixels.size))
        val exposure = 2.0.pow(grade.exposureEv)
        var i = 0
        while (i < src.pixels.size) {
            var r = src.pixels[i].toDouble()
            var g = src.pixels[i + 1].toDouble()
            var b = src.pixels[i + 2].toDouble()
            // Lift/gamma/gain
            r = grade.gain * (r + grade.lift * (1.0 - r))
            g = grade.gain * (g + grade.lift * (1.0 - g))
            b = grade.gain * (b + grade.lift * (1.0 - b))
            if (grade.gamma != 1.0) {
                val inv = 1.0 / grade.gamma
                r = r.coerceAtLeast(0.0).pow(inv)
                g = g.coerceAtLeast(0.0).pow(inv)
                b = b.coerceAtLeast(0.0).pow(inv)
            }
            r *= exposure
            g *= exposure
            b *= exposure
            // White balance approximation
            r *= 1.0 + grade.temperature * 0.15
            b *= 1.0 - grade.temperature * 0.15
            g *= 1.0 + grade.tint * 0.1
            // Contrast around mid-grey
            r = (r - 0.5) * grade.contrast + 0.5
            g = (g - 0.5) * grade.contrast + 0.5
            b = (b - 0.5) * grade.contrast + 0.5
            // Saturation around Rec.709 luma
            val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
            r = luma + (r - luma) * grade.saturation
            g = luma + (g - luma) * grade.saturation
            b = luma + (b - luma) * grade.saturation
            out.pixels[i] = r.coerceIn(0.0, 1.0).toFloat()
            out.pixels[i + 1] = g.coerceIn(0.0, 1.0).toFloat()
            out.pixels[i + 2] = b.coerceIn(0.0, 1.0).toFloat()
            out.pixels[i + 3] = src.pixels[i + 3]
            i += 4
        }
        return out
    }

    /** 3x3 convolution with edge clamp; kernel row-major. */
    fun convolve3x3(
        src: RgbaImage,
        kernel: FloatArray,
        divisor: Float = 1f,
        bias: Float = 0f,
    ): RgbaImage {
        require(kernel.size == 9 && divisor != 0f)
        val out = RgbaImage(src.width, src.height, FloatArray(src.pixels.size))
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                var r = 0f
                var g = 0f
                var b = 0f
                var k = 0
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val i =
                            src.index(
                                (x + dx).coerceIn(0, src.width - 1),
                                (y + dy).coerceIn(0, src.height - 1),
                            )
                        val w = kernel[k++]
                        r += src.pixels[i] * w
                        g += src.pixels[i + 1] * w
                        b += src.pixels[i + 2] * w
                    }
                }
                out.set(
                    x,
                    y,
                    (r / divisor + bias).coerceIn(0f, 1f),
                    (g / divisor + bias).coerceIn(0f, 1f),
                    (b / divisor + bias).coerceIn(0f, 1f),
                    src.get(x, y, 3),
                )
            }
        }
        return out
    }

    fun sharpen(
        src: RgbaImage,
        amount: Float = 1f,
    ): RgbaImage =
        convolve3x3(
            src,
            floatArrayOf(0f, -amount, 0f, -amount, 1f + 4f * amount, -amount, 0f, -amount, 0f),
        )

    fun edgeDetect(src: RgbaImage): RgbaImage =
        convolve3x3(
            src,
            floatArrayOf(-1f, -1f, -1f, -1f, 8f, -1f, -1f, -1f, -1f),
        )

    fun emboss(src: RgbaImage): RgbaImage =
        convolve3x3(
            src,
            floatArrayOf(-2f, -1f, 0f, -1f, 1f, 1f, 0f, 1f, 2f),
            bias = 0.5f,
        )

    /** Bilinear resize; align-corners=false (pixel-center convention). */
    fun resizeBilinear(
        src: RgbaImage,
        dstWidth: Int,
        dstHeight: Int,
    ): RgbaImage {
        require(dstWidth > 0 && dstHeight > 0)
        val out = RgbaImage(dstWidth, dstHeight, FloatArray(dstWidth * dstHeight * 4))
        val scaleX = src.width.toDouble() / dstWidth
        val scaleY = src.height.toDouble() / dstHeight
        for (y in 0 until dstHeight) {
            val srcY = (y + 0.5) * scaleY - 0.5
            val y0 = kotlin.math.floor(srcY).toInt()
            val fy = (srcY - y0).toFloat()
            for (x in 0 until dstWidth) {
                val srcX = (x + 0.5) * scaleX - 0.5
                val x0 = kotlin.math.floor(srcX).toInt()
                val fx = (srcX - x0).toFloat()
                for (c in 0 until 4) {
                    val p00 = src.get(x0, y0, c)
                    val p10 = src.get(x0 + 1, y0, c)
                    val p01 = src.get(x0, y0 + 1, c)
                    val p11 = src.get(x0 + 1, y0 + 1, c)
                    val top = p00 + (p10 - p00) * fx
                    val bottom = p01 + (p11 - p01) * fx
                    out.pixels[out.index(x, y) + c] = top + (bottom - top) * fy
                }
            }
        }
        return out
    }

    /** Affine transform with bilinear sampling; inverse mapping. */
    fun affine(
        src: RgbaImage,
        dstWidth: Int,
        dstHeight: Int,
        a: Double,
        b: Double,
        c: Double,
        d: Double,
        e: Double,
        f: Double,
    ): RgbaImage {
        // Forward matrix maps source -> dest; invert for sampling.
        val det = a * e - b * d
        require(abs(det) > 1e-12) { "singular affine matrix" }
        val ia = e / det
        val ib = -b / det
        val id = -d / det
        val ie = a / det
        val ic = -(ia * c + ib * f)
        val iff = -(id * c + ie * f)
        val out = RgbaImage(dstWidth, dstHeight, FloatArray(dstWidth * dstHeight * 4))
        for (y in 0 until dstHeight) {
            for (x in 0 until dstWidth) {
                val sx = ia * x + ib * y + ic
                val sy = id * x + ie * y + iff
                if (sx < -0.5 || sy < -0.5 || sx > src.width - 0.5 || sy > src.height - 0.5) continue
                val x0 = kotlin.math.floor(sx).toInt()
                val y0 = kotlin.math.floor(sy).toInt()
                val fx = (sx - x0).toFloat()
                val fy = (sy - y0).toFloat()
                for (ch in 0 until 4) {
                    val p00 = src.get(x0, y0, ch)
                    val p10 = src.get(x0 + 1, y0, ch)
                    val p01 = src.get(x0, y0 + 1, ch)
                    val p11 = src.get(x0 + 1, y0 + 1, ch)
                    val top = p00 + (p10 - p00) * fx
                    val bottom = p01 + (p11 - p01) * fx
                    out.pixels[out.index(x, y) + ch] = top + (bottom - top) * fy
                }
            }
        }
        return out
    }

    fun rotate(
        src: RgbaImage,
        degrees: Double,
    ): RgbaImage {
        val rad = Math.toRadians(degrees)
        val cos = cos(rad)
        val sin = sin(rad)
        val cx = src.width / 2.0
        val cy = src.height / 2.0
        // Rotate about center: dest = R*(src-c)+c
        val a = cos
        val b = -sin
        val d = sin
        val e = cos
        val c = cx - (a * cx + b * cy)
        val f = cy - (d * cx + e * cy)
        return affine(src, src.width, src.height, a, b, c, d, e, f)
    }

    /** Vignette: radial darkening with smooth falloff. */
    fun vignette(
        src: RgbaImage,
        strength: Float,
        radius: Float = 0.75f,
    ): RgbaImage {
        require(strength in 0f..1f && radius > 0f)
        val out = src.copy()
        val cx = src.width / 2f
        val cy = src.height / 2f
        val maxDist = sqrt((cx * cx + cy * cy).toDouble()).toFloat()
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val dx = x - cx
                val dy = y - cy
                val dist = sqrt((dx * dx + dy * dy).toDouble()).toFloat() / maxDist
                val t = ((dist - radius) / (1f - radius)).coerceIn(0f, 1f)
                val factor = 1f - strength * t * t * (3f - 2f * t)
                val i = out.index(x, y)
                out.pixels[i] *= factor
                out.pixels[i + 1] *= factor
                out.pixels[i + 2] *= factor
            }
        }
        return out
    }

    /** Chroma key: alpha from distance to key color with spill suppression. */
    fun chromaKey(
        src: RgbaImage,
        keyR: Float,
        keyG: Float,
        keyB: Float,
        threshold: Float,
        softness: Float,
    ): RgbaImage {
        require(threshold >= 0f && softness > 0f)
        val out = src.copy()
        var i = 0
        while (i < src.pixels.size) {
            val dr = src.pixels[i] - keyR
            val dg = src.pixels[i + 1] - keyG
            val db = src.pixels[i + 2] - keyB
            val dist = sqrt((dr * dr + dg * dg + db * db).toDouble()).toFloat()
            val alpha = ((dist - threshold) / softness).coerceIn(0f, 1f)
            out.pixels[i + 3] = src.pixels[i + 3] * alpha
            // Spill suppression: pull the dominant key channel toward luma.
            if (alpha < 1f) {
                val luma = 0.2126f * out.pixels[i] + 0.7152f * out.pixels[i + 1] + 0.0722f * out.pixels[i + 2]
                val spill = (1f - alpha) * 0.5f
                out.pixels[i] += (luma - out.pixels[i]) * spill
                out.pixels[i + 1] += (luma - out.pixels[i + 1]) * spill
                out.pixels[i + 2] += (luma - out.pixels[i + 2]) * spill
            }
            i += 4
        }
        return out
    }
}
