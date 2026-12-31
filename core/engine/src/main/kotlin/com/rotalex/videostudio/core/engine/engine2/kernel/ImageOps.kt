package com.rotalex.videostudio.core.engine.engine2.kernel

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Additional pure-Kotlin image operations: histogram/equalization,
 * morphology, thresholding, flood fill, distance transform. Reference
 * implementations for analysis passes (cover scoring, mask cleanup).
 */
object ImageOps {
    /** 256-bin histogram of one channel. */
    fun histogram(
        image: RgbaImage,
        channel: Int = 0,
    ): IntArray {
        require(channel in 0..3)
        val bins = IntArray(256)
        var i = channel
        while (i < image.pixels.size) {
            val bin = (image.pixels[i] * 255f).toInt().coerceIn(0, 255)
            bins[bin]++
            i += 4
        }
        return bins
    }

    fun lumaHistogram(image: RgbaImage): IntArray {
        val bins = IntArray(256)
        var i = 0
        while (i < image.pixels.size) {
            val luma = 0.2126f * image.pixels[i] + 0.7152f * image.pixels[i + 1] + 0.0722f * image.pixels[i + 2]
            bins[(luma * 255f).toInt().coerceIn(0, 255)]++
            i += 4
        }
        return bins
    }

    /** Histogram equalization per RGB channel (alpha untouched). */
    fun equalize(image: RgbaImage): RgbaImage {
        val out = image.copy()
        val total = image.width * image.height
        for (channel in 0..2) {
            val bins = histogram(image, channel)
            val cdf = IntArray(256)
            var running = 0
            for (i in 0 until 256) {
                running += bins[i]
                cdf[i] = running
            }
            val cdfMin = cdf.firstOrNull { it > 0 } ?: 0
            val denominator = max(1, total - cdfMin)
            var i = channel
            while (i < out.pixels.size) {
                val bin = (image.pixels[i] * 255f).toInt().coerceIn(0, 255)
                out.pixels[i] = ((cdf[bin] - cdfMin).toFloat() / denominator).coerceIn(0f, 1f)
                i += 4
            }
        }
        return out
    }

    /** Otsu threshold on luma, in [0,1]. */
    fun otsuThreshold(image: RgbaImage): Double {
        val bins = lumaHistogram(image)
        val total = bins.sum().toDouble()
        var sum = 0.0
        for (i in 0 until 256) sum += i * bins[i]
        var sumBackground = 0.0
        var weightBackground = 0.0
        var maxVariance = -1.0
        var threshold = 0
        for (i in 0 until 256) {
            weightBackground += bins[i]
            if (weightBackground == 0.0) continue
            val weightForeground = total - weightBackground
            if (weightForeground == 0.0) break
            sumBackground += i * bins[i]
            val meanBackground = sumBackground / weightBackground
            val meanForeground = (sum - sumBackground) / weightForeground
            val variance =
                weightBackground * weightForeground *
                    (meanBackground - meanForeground) * (meanBackground - meanForeground)
            if (variance > maxVariance) {
                maxVariance = variance
                threshold = i
            }
        }
        return threshold / 255.0
    }

    fun threshold(
        image: RgbaImage,
        level: Double,
        invert: Boolean = false,
    ): RgbaImage {
        val out = RgbaImage(image.width, image.height, FloatArray(image.pixels.size))
        var i = 0
        while (i < image.pixels.size) {
            val luma = 0.2126f * image.pixels[i] + 0.7152f * image.pixels[i + 1] + 0.0722f * image.pixels[i + 2]
            var value = if (luma >= level) 1f else 0f
            if (invert) value = 1f - value
            out.pixels[i] = value
            out.pixels[i + 1] = value
            out.pixels[i + 2] = value
            out.pixels[i + 3] = image.pixels[i + 3]
            i += 4
        }
        return out
    }

    /** Grayscale dilation/erosion on luma with square structuring element. */
    fun dilate(
        image: RgbaImage,
        radius: Int,
    ): RgbaImage = morphology(image, radius, dilate = true)

    fun erode(
        image: RgbaImage,
        radius: Int,
    ): RgbaImage = morphology(image, radius, dilate = false)

    private fun morphology(
        image: RgbaImage,
        radius: Int,
        dilate: Boolean,
    ): RgbaImage {
        require(radius >= 0)
        if (radius == 0) return image.copy()
        val out = RgbaImage(image.width, image.height, FloatArray(image.pixels.size))
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                var bestR = if (dilate) 0f else 1f
                var bestG = bestR
                var bestB = bestR
                for (dy in -radius..radius) {
                    for (dx in -radius..radius) {
                        val i =
                            image.index(
                                (x + dx).coerceIn(0, image.width - 1),
                                (y + dy).coerceIn(0, image.height - 1),
                            )
                        if (dilate) {
                            bestR = max(bestR, image.pixels[i])
                            bestG = max(bestG, image.pixels[i + 1])
                            bestB = max(bestB, image.pixels[i + 2])
                        } else {
                            bestR = min(bestR, image.pixels[i])
                            bestG = min(bestG, image.pixels[i + 1])
                            bestB = min(bestB, image.pixels[i + 2])
                        }
                    }
                }
                out.set(x, y, bestR, bestG, bestB, image.get(x, y, 3))
            }
        }
        return out
    }

    fun opening(
        image: RgbaImage,
        radius: Int,
    ): RgbaImage = dilate(erode(image, radius), radius)

    fun closing(
        image: RgbaImage,
        radius: Int,
    ): RgbaImage = erode(dilate(image, radius), radius)

    /**
     * Flood fill mask from a seed pixel: connected region within color
     * tolerance. Iterative scanline fill, deterministic.
     */
    fun floodFillMask(
        image: RgbaImage,
        seedX: Int,
        seedY: Int,
        tolerance: Float,
    ): BooleanArray {
        require(seedX in 0 until image.width && seedY in 0 until image.height)
        val mask = BooleanArray(image.width * image.height)
        val seedIndex = image.index(seedX, seedY)
        val seedR = image.pixels[seedIndex]
        val seedG = image.pixels[seedIndex + 1]
        val seedB = image.pixels[seedIndex + 2]

        fun matches(
            x: Int,
            y: Int,
        ): Boolean {
            val i = image.index(x, y)
            return abs(image.pixels[i] - seedR) <= tolerance &&
                abs(image.pixels[i + 1] - seedG) <= tolerance &&
                abs(image.pixels[i + 2] - seedB) <= tolerance
        }
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(seedX to seedY)
        while (stack.isNotEmpty()) {
            val (x, y) = stack.removeLast()
            if (x !in 0 until image.width || y !in 0 until image.height) continue
            if (mask[y * image.width + x]) continue
            if (!matches(x, y)) continue
            mask[y * image.width + x] = true
            stack.addLast(x + 1 to y)
            stack.addLast(x - 1 to y)
            stack.addLast(x to y + 1)
            stack.addLast(x to y - 1)
        }
        return mask
    }

    /**
     * Chamfer distance transform of a binary mask: distance to nearest
     * false pixel, two-pass. Used for mask feathering and outline width.
     */
    fun distanceTransform(
        mask: BooleanArray,
        width: Int,
        height: Int,
    ): FloatArray {
        require(mask.size == width * height)
        val inf = 1e9f
        val dist = FloatArray(mask.size) { if (mask[it]) inf else 0f }
        val d1 = 1f
        val d2 = sqrt(2.0).toFloat()
        // Forward pass
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                if (dist[i] == 0f) continue
                var best = dist[i]
                if (x > 0) best = min(best, dist[i - 1] + d1)
                if (y > 0) {
                    best = min(best, dist[i - width] + d1)
                    if (x > 0) best = min(best, dist[i - width - 1] + d2)
                    if (x < width - 1) best = min(best, dist[i - width + 1] + d2)
                }
                dist[i] = best
            }
        }
        // Backward pass
        for (y in height - 1 downTo 0) {
            for (x in width - 1 downTo 0) {
                val i = y * width + x
                if (dist[i] == 0f) continue
                var best = dist[i]
                if (x < width - 1) best = min(best, dist[i + 1] + d1)
                if (y < height - 1) {
                    best = min(best, dist[i + width] + d1)
                    if (x < width - 1) best = min(best, dist[i + width + 1] + d2)
                    if (x > 0) best = min(best, dist[i + width - 1] + d2)
                }
                dist[i] = best
            }
        }
        return dist
    }

    /** Feather a mask by distance: alpha ramps over [featherPixels]. */
    fun featherMask(
        mask: BooleanArray,
        width: Int,
        height: Int,
        featherPixels: Float,
    ): FloatArray {
        require(featherPixels > 0f)
        val inside = distanceTransform(mask, width, height)
        val outside = distanceTransform(BooleanArray(mask.size) { !mask[it] }, width, height)
        return FloatArray(mask.size) { i ->
            val signed = if (mask[i]) inside[i] else -outside[i]
            (0.5f + signed / (2 * featherPixels)).coerceIn(0f, 1f)
        }
    }

    /** Mean color and luma statistics for cover scoring. */
    data class ImageStats(
        val meanR: Double,
        val meanG: Double,
        val meanB: Double,
        val meanLuma: Double,
        val lumaVariance: Double,
        val sharpness: Double,
    )

    fun stats(image: RgbaImage): ImageStats {
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var sumLuma = 0.0
        var sumLumaSq = 0.0
        var gradientSum = 0.0
        var gradientCount = 0
        val count = image.width * image.height
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val i = image.index(x, y)
                sumR += image.pixels[i]
                sumG += image.pixels[i + 1]
                sumB += image.pixels[i + 2]
                val luma = 0.2126 * image.pixels[i] + 0.7152 * image.pixels[i + 1] + 0.0722 * image.pixels[i + 2]
                sumLuma += luma
                sumLumaSq += luma * luma
                if (x + 1 < image.width) {
                    val right = image.index(x + 1, y)
                    val rightLuma =
                        0.2126 * image.pixels[right] + 0.7152 * image.pixels[right + 1] +
                            0.0722 * image.pixels[right + 2]
                    gradientSum += abs(rightLuma - luma)
                    gradientCount++
                }
            }
        }
        val meanLuma = sumLuma / count
        return ImageStats(
            meanR = sumR / count,
            meanG = sumG / count,
            meanB = sumB / count,
            meanLuma = meanLuma,
            lumaVariance = sumLumaSq / count - meanLuma * meanLuma,
            sharpness = if (gradientCount == 0) 0.0 else gradientSum / gradientCount * 4.0,
        )
    }
}
