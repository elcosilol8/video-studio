package com.rotalex.videostudio.core.engine.video

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Crop/reframe with simple saliency (number 70, VideoLayer).
 *
 * Saliency is computed from luma gradients, local contrast and a mild
 * center prior on a downscaled grid; an integral image makes every
 * candidate crop window O(1) to score. The best window for a target
 * aspect is found by exhaustive scan at grid resolution, then refined.
 * For video, per-frame windows are temporally smoothed with a bounded
 * velocity so the crop pans instead of jumping, and the whole path is a
 * pure function of the saliency sequence (deterministic, seek-safe).
 */

/** Axis-aligned rectangle in source pixel coordinates. */
public data class CropRect(
    public val x: Int,
    public val y: Int,
    public val width: Int,
    public val height: Int,
) {
    init {
        require(width > 0 && height > 0) { "crop must be non-empty" }
    }

    /** Right edge (exclusive). */
    public val right: Int get() = x + width

    /** Bottom edge (exclusive). */
    public val bottom: Int get() = y + height

    /** Center x in pixels. */
    public val centerX: Double get() = x + width / 2.0

    /** Center y in pixels. */
    public val centerY: Double get() = y + height / 2.0

    /** Aspect ratio width/height. */
    public val aspect: Double get() = width.toDouble() / height

    /** Area in pixels. */
    public val area: Long get() = width.toLong() * height

    /** True when the rect lies fully inside a [frameW]x[frameH] frame. */
    public fun inside(
        frameW: Int,
        frameH: Int,
    ): Boolean = x >= 0 && y >= 0 && right <= frameW && bottom <= frameH

    /** Clamps the rect inside a frame, shrinking only if larger. */
    public fun clampedTo(
        frameW: Int,
        frameH: Int,
    ): CropRect {
        val w = min(width, frameW)
        val h = min(height, frameH)
        return CropRect(
            x = x.coerceIn(0, frameW - w),
            y = y.coerceIn(0, frameH - h),
            width = w,
            height = h,
        )
    }

    /** Intersection-over-union with [other], 0..1. */
    public fun iou(other: CropRect): Double {
        val ix = max(0, min(right, other.right) - max(x, other.x))
        val iy = max(0, min(bottom, other.bottom) - max(y, other.y))
        val intersection = ix.toLong() * iy
        val union = area + other.area - intersection
        return if (union <= 0) 0.0 else intersection.toDouble() / union
    }

    /** Linear interpolation towards [other] by [t] (0..1), rounded. */
    public fun lerp(
        other: CropRect,
        t: Double,
    ): CropRect {
        val c = t.coerceIn(0.0, 1.0)

        fun mix(
            a: Int,
            b: Int,
        ): Int = Math.round(a + (b - a) * c).toInt()
        return CropRect(
            mix(x, other.x),
            mix(y, other.y),
            mix(width, other.width),
            mix(height, other.height),
        )
    }
}

/** Target aspect ratios for reframing. */
public data class AspectRatio(
    public val widthUnits: Int,
    public val heightUnits: Int,
) {
    init {
        require(widthUnits > 0 && heightUnits > 0) {
            "aspect units must be positive"
        }
    }

    /** Width/height as Double. */
    public val value: Double get() = widthUnits.toDouble() / heightUnits

    /** True for portrait (taller than wide). */
    public val isPortrait: Boolean get() = heightUnits > widthUnits

    /** Reduced form, e.g. 1920x1080 -> 16:9. */
    public fun reduced(): AspectRatio {
        val g = gcd(widthUnits, heightUnits)
        return AspectRatio(widthUnits / g, heightUnits / g)
    }

    override fun toString(): String {
        val r = reduced()
        return "${r.widthUnits}:${r.heightUnits}"
    }

    public companion object {
        /** 16:9 landscape. */
        public val LANDSCAPE_16_9: AspectRatio = AspectRatio(16, 9)

        /** 9:16 vertical (Reels/Shorts/TikTok). */
        public val VERTICAL_9_16: AspectRatio = AspectRatio(9, 16)

        /** 1:1 square. */
        public val SQUARE: AspectRatio = AspectRatio(1, 1)

        /** 4:5 portrait feed. */
        public val PORTRAIT_4_5: AspectRatio = AspectRatio(4, 5)

        /** 4:3 classic. */
        public val CLASSIC_4_3: AspectRatio = AspectRatio(4, 3)

        /** 21:9 ultrawide. */
        public val ULTRAWIDE_21_9: AspectRatio = AspectRatio(21, 9)

        private fun gcd(
            a: Int,
            b: Int,
        ): Int {
            var x = a
            var y = b
            while (y != 0) {
                val t = x % y
                x = y
                y = t
            }
            return x
        }
    }
}

/**
 * Saliency grid over a frame. Values are non-negative; higher = more
 * visually important. Grid coordinates map linearly to frame pixels.
 */
public class SaliencyMap(
    public val gridWidth: Int,
    public val gridHeight: Int,
    private val values: DoubleArray,
) {
    init {
        require(gridWidth > 0 && gridHeight > 0) { "grid must be non-empty" }
        require(values.size == gridWidth * gridHeight) {
            "values size must match grid"
        }
    }

    /** Saliency at grid cell ([gx], [gy]). */
    public fun at(
        gx: Int,
        gy: Int,
    ): Double =
        values[
            gy.coerceIn(0, gridHeight - 1) * gridWidth +
                gx.coerceIn(0, gridWidth - 1),
        ]

    /** Total saliency mass. */
    public fun total(): Double = values.sum()

    /** Peak cell as (gx, gy). */
    public fun peakCell(): Pair<Int, Int> {
        var best = 0
        for (i in values.indices) if (values[i] > values[best]) best = i
        return (best % gridWidth) to (best / gridWidth)
    }

    /** Saliency centroid in grid coordinates (cell centers). */
    public fun centroid(): Pair<Double, Double> {
        var mass = 0.0
        var cx = 0.0
        var cy = 0.0
        for (gy in 0 until gridHeight) {
            for (gx in 0 until gridWidth) {
                val v = values[gy * gridWidth + gx]
                mass += v
                cx += v * (gx + 0.5)
                cy += v * (gy + 0.5)
            }
        }
        if (mass <= 0.0) return gridWidth / 2.0 to gridHeight / 2.0
        return (cx / mass) to (cy / mass)
    }

    /** Integral image (summed-area table), (gridWidth+1)x(gridHeight+1). */
    public fun integralImage(): DoubleArray {
        val stride = gridWidth + 1
        val integral = DoubleArray(stride * (gridHeight + 1))
        for (gy in 0 until gridHeight) {
            var rowSum = 0.0
            for (gx in 0 until gridWidth) {
                rowSum += values[gy * gridWidth + gx]
                integral[(gy + 1) * stride + gx + 1] =
                    integral[gy * stride + gx + 1] + rowSum
            }
        }
        return integral
    }

    /** Copy with values scaled so the maximum is 1 (no-op if all zero). */
    public fun normalized(): SaliencyMap {
        val peak = values.maxOrNull() ?: 0.0
        if (peak <= 0.0) return this
        return SaliencyMap(
            gridWidth,
            gridHeight,
            DoubleArray(values.size) { values[it] / peak },
        )
    }

    /** Box-blurred copy (radius in cells), edge-clamped. */
    public fun blurred(radius: Int): SaliencyMap {
        require(radius >= 0) { "radius must be >= 0" }
        if (radius == 0) return this
        val out = DoubleArray(values.size)
        for (gy in 0 until gridHeight) {
            for (gx in 0 until gridWidth) {
                var sum = 0.0
                var count = 0
                for (dy in -radius..radius) {
                    for (dx in -radius..radius) {
                        val x = gx + dx
                        val y = gy + dy
                        if (x in 0 until gridWidth && y in 0 until gridHeight) {
                            sum += values[y * gridWidth + x]
                            count++
                        }
                    }
                }
                out[gy * gridWidth + gx] = sum / count
            }
        }
        return SaliencyMap(gridWidth, gridHeight, out)
    }

    public companion object {
        /**
         * Saliency from a luma plane: gradient magnitude (Sobel) plus
         * local deviation from the mean, times a mild center prior.
         * [luma] is row-major 0..1 with [width]x[height] samples; the
         * grid is the same resolution (callers downscale first).
         */
        public fun fromLuma(
            luma: DoubleArray,
            width: Int,
            height: Int,
            centerPriorStrength: Double = 0.35,
        ): SaliencyMap {
            require(luma.size == width * height) { "luma size mismatch" }
            val mean = if (luma.isEmpty()) 0.0 else luma.average()
            val out = DoubleArray(width * height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val xm = max(0, x - 1)
                    val xp = min(width - 1, x + 1)
                    val ym = max(0, y - 1)
                    val yp = min(height - 1, y + 1)
                    val gx = luma[y * width + xp] - luma[y * width + xm]
                    val gy = luma[yp * width + x] - luma[ym * width + x]
                    val gradient = sqrt(gx * gx + gy * gy)
                    val deviation = abs(luma[y * width + x] - mean)
                    val nx = (x + 0.5) / width - 0.5
                    val ny = (y + 0.5) / height - 0.5
                    val centerPrior =
                        1.0 + centerPriorStrength *
                            (1.0 - min(1.0, sqrt(nx * nx + ny * ny) * 2.0))
                    out[y * width + x] =
                        (gradient * 1.6 + deviation) * centerPrior
                }
            }
            return SaliencyMap(width, height, out)
        }

        /** Uniform saliency (no information): crops center themselves. */
        public fun uniform(
            gridWidth: Int,
            gridHeight: Int,
        ): SaliencyMap =
            SaliencyMap(
                gridWidth,
                gridHeight,
                DoubleArray(gridWidth * gridHeight) { 1.0 },
            )

        /** Gaussian blob saliency centered at normalized ([cx], [cy]). */
        public fun gaussian(
            gridWidth: Int,
            gridHeight: Int,
            cx: Double,
            cy: Double,
            sigma: Double = 0.18,
        ): SaliencyMap {
            val out = DoubleArray(gridWidth * gridHeight)
            for (gy in 0 until gridHeight) {
                for (gx in 0 until gridWidth) {
                    val nx = (gx + 0.5) / gridWidth - cx
                    val ny = (gy + 0.5) / gridHeight - cy
                    val d2 = nx * nx + ny * ny
                    out[gy * gridWidth + gx] =
                        kotlin.math.exp(-d2 / (2 * sigma * sigma))
                }
            }
            return SaliencyMap(gridWidth, gridHeight, out)
        }
    }
}

/** Reframe options. */
public data class ReframeOptions(
    public val target: AspectRatio = AspectRatio.VERTICAL_9_16,
    /** Fraction of frame kept as safety margin on each side (0..0.25). */
    public val safeMarginFraction: Double = 0.0,
    /** Prefer windows covering the saliency peak even at lower mass. */
    public val peakBonus: Double = 0.15,
    /** Penalty per unit distance from frame center (tie-breaker). */
    public val centerPenalty: Double = 0.02,
    /** Even crop dimensions (chroma requirement). */
    public val evenDimensions: Boolean = true,
) {
    init {
        require(safeMarginFraction in 0.0..0.25) {
            "safe margin must be in 0..0.25"
        }
    }
}

/** Crop search and temporal smoothing. Stateless. */
public object Reframe {
    /**
     * Largest rect of [target] aspect fitting a [frameW]x[frameH] frame.
     */
    public fun maxCropSize(
        frameW: Int,
        frameH: Int,
        target: AspectRatio,
    ): Pair<Int, Int> {
        val frameAspect = frameW.toDouble() / frameH
        return if (target.value <= frameAspect) {
            val h = frameH
            val w = (h * target.value).toInt().coerceAtLeast(1)
            w to h
        } else {
            val w = frameW
            val h = (w / target.value).toInt().coerceAtLeast(1)
            w to h
        }
    }

    /** Centered crop of [target] aspect. */
    public fun centerCrop(
        frameW: Int,
        frameH: Int,
        target: AspectRatio,
        evenDimensions: Boolean = true,
    ): CropRect {
        var (w, h) = maxCropSize(frameW, frameH, target)
        if (evenDimensions) {
            if (w % 2 != 0 && w > 2) w--
            if (h % 2 != 0 && h > 2) h--
        }
        return CropRect((frameW - w) / 2, (frameH - h) / 2, w, h)
    }

    /**
     * Best crop of the target aspect for [saliency] over a
     * [frameW]x[frameH] frame: exhaustive window scan on the saliency
     * grid via integral image, scored by captured mass plus peak bonus
     * minus center distance penalty.
     */
    public fun bestCrop(
        saliency: SaliencyMap,
        frameW: Int,
        frameH: Int,
        options: ReframeOptions = ReframeOptions(),
    ): CropRect {
        var (cropW, cropH) = maxCropSize(frameW, frameH, options.target)
        if (options.evenDimensions) {
            if (cropW % 2 != 0 && cropW > 2) cropW--
            if (cropH % 2 != 0 && cropH > 2) cropH--
        }
        val marginX = (frameW * options.safeMarginFraction).toInt()
        val marginY = (frameH * options.safeMarginFraction).toInt()
        val minX = min(marginX, max(0, frameW - cropW))
        val maxX = max(minX, frameW - cropW - marginX)
        val minY = min(marginY, max(0, frameH - cropH))
        val maxY = max(minY, frameH - cropH - marginY)

        val integral = saliency.integralImage()

        fun windowMass(
            x: Int,
            y: Int,
        ): Double {
            val gx0 = x.toDouble() / frameW * saliency.gridWidth
            val gy0 = y.toDouble() / frameH * saliency.gridHeight
            val gx1 = (x + cropW).toDouble() / frameW * saliency.gridWidth
            val gy1 = (y + cropH).toDouble() / frameH * saliency.gridHeight
            return fractionalMass(saliency, integral, gx0, gy0, gx1, gy1)
        }
        val totalMass = saliency.total().coerceAtLeast(1e-12)
        val (peakGx, peakGy) = saliency.peakCell()
        // Peak bonus only when the peak stands out from the mean;
        // otherwise (flat saliency) it would drag the crop to a corner.
        val meanCell =
            totalMass /
                (saliency.gridWidth * saliency.gridHeight)
        val peakStandsOut = saliency.at(peakGx, peakGy) > meanCell * 1.5
        val peakX = (peakGx + 0.5) / saliency.gridWidth * frameW
        val peakY = (peakGy + 0.5) / saliency.gridHeight * frameH

        // Scan step: fine enough to land on the peak, coarse enough to
        // stay cheap at 4K (<= ~200x200 candidates).
        val stepX = max(1, (maxX - minX) / 160)
        val stepY = max(1, (maxY - minY) / 160)
        var bestX = (minX + maxX) / 2
        var bestY = (minY + maxY) / 2
        var bestScore = Double.NEGATIVE_INFINITY
        var y = minY
        while (y <= maxY) {
            var x = minX
            while (x <= maxX) {
                val massFraction = windowMass(x, y) / totalMass
                val coversPeak =
                    peakStandsOut &&
                        peakX >= x &&
                        peakX < x + cropW &&
                        peakY >= y &&
                        peakY < y + cropH
                val centerDx =
                    abs(x + cropW / 2.0 - frameW / 2.0) / frameW
                val centerDy =
                    abs(y + cropH / 2.0 - frameH / 2.0) / frameH
                val score =
                    massFraction +
                        (if (coversPeak) options.peakBonus else 0.0) -
                        options.centerPenalty * (centerDx + centerDy)
                if (score > bestScore) {
                    bestScore = score
                    bestX = x
                    bestY = y
                }
                if (x == maxX) break
                x = min(maxX, x + stepX)
            }
            if (y == maxY) break
            y = min(maxY, y + stepY)
        }
        return CropRect(bestX, bestY, cropW, cropH)
            .clampedTo(frameW, frameH)
    }

    /**
     * Saliency mass inside a fractional grid rectangle, by bilinear
     * interpolation of the integral image. Fractional boundaries keep
     * the score smooth as the window slides (no cell-alignment noise).
     */
    internal fun fractionalMass(
        saliency: SaliencyMap,
        integral: DoubleArray,
        gx0: Double,
        gy0: Double,
        gx1: Double,
        gy1: Double,
    ): Double {
        val stride = saliency.gridWidth + 1

        fun sample(
            gx: Double,
            gy: Double,
        ): Double {
            val cx = gx.coerceIn(0.0, saliency.gridWidth.toDouble())
            val cy = gy.coerceIn(0.0, saliency.gridHeight.toDouble())
            val x0 = floor(cx).toInt().coerceIn(0, saliency.gridWidth - 1)
            val y0 = floor(cy).toInt().coerceIn(0, saliency.gridHeight - 1)
            val fx = (cx - x0).coerceIn(0.0, 1.0)
            val fy = (cy - y0).coerceIn(0.0, 1.0)
            val i00 = integral[y0 * stride + x0]
            val i10 = integral[y0 * stride + x0 + 1]
            val i01 = integral[(y0 + 1) * stride + x0]
            val i11 = integral[(y0 + 1) * stride + x0 + 1]
            return i00 * (1 - fx) * (1 - fy) + i10 * fx * (1 - fy) +
                i01 * (1 - fx) * fy + i11 * fx * fy
        }
        return sample(gx1, gy1) - sample(gx0, gy1) -
            sample(gx1, gy0) + sample(gx0, gy0)
    }

    /** Fraction of saliency mass captured by [crop] (0..1). */
    public fun capturedMass(
        saliency: SaliencyMap,
        crop: CropRect,
        frameW: Int,
        frameH: Int,
    ): Double {
        val integral = saliency.integralImage()
        val mass =
            fractionalMass(
                saliency,
                integral,
                crop.x.toDouble() / frameW * saliency.gridWidth,
                crop.y.toDouble() / frameH * saliency.gridHeight,
                crop.right.toDouble() / frameW * saliency.gridWidth,
                crop.bottom.toDouble() / frameH * saliency.gridHeight,
            )
        val total = saliency.total()
        return if (total <= 0.0) 1.0 else (mass / total).coerceIn(0.0, 1.0)
    }

    /**
     * Temporally smooths a crop path: exponential smoothing with a
     * maximum pan velocity (pixels/frame). Deterministic forward pass;
     * [alpha] 1 = follow instantly, lower = lazier camera.
     */
    public fun smoothPath(
        crops: List<CropRect>,
        alpha: Double = 0.12,
        maxVelocityPxPerFrame: Double = 24.0,
    ): List<CropRect> {
        require(alpha in 0.0..1.0) { "alpha must be in 0..1" }
        require(maxVelocityPxPerFrame >= 0.0) { "velocity must be >= 0" }
        if (crops.isEmpty()) return emptyList()
        val out = ArrayList<CropRect>(crops.size)
        var cx = crops[0].x.toDouble()
        var cy = crops[0].y.toDouble()
        out += crops[0]
        for (i in 1 until crops.size) {
            val targetX = crops[i].x.toDouble()
            val targetY = crops[i].y.toDouble()
            var dx = (targetX - cx) * alpha
            var dy = (targetY - cy) * alpha
            val dist = sqrt(dx * dx + dy * dy)
            if (dist > maxVelocityPxPerFrame && dist > 0.0) {
                val scale = maxVelocityPxPerFrame / dist
                dx *= scale
                dy *= scale
            }
            cx += dx
            cy += dy
            out +=
                CropRect(
                    Math.round(cx).toInt(),
                    Math.round(cy).toInt(),
                    crops[i].width,
                    crops[i].height,
                )
        }
        return out
    }

    /**
     * Shot-aware smoothing: resets the smoothed position at shot cuts
     * ([cutFrames] are indices where a new shot starts) so the crop
     * never pans across a cut.
     */
    public fun smoothPathWithCuts(
        crops: List<CropRect>,
        cutFrames: Set<Int>,
        alpha: Double = 0.12,
        maxVelocityPxPerFrame: Double = 24.0,
    ): List<CropRect> {
        if (crops.isEmpty()) return emptyList()
        val out = ArrayList<CropRect>(crops.size)
        var segmentStart = 0
        for (i in crops.indices) {
            if (i in cutFrames && i > segmentStart) {
                out +=
                    smoothPath(
                        crops.subList(segmentStart, i),
                        alpha,
                        maxVelocityPxPerFrame,
                    )
                segmentStart = i
            }
        }
        out +=
            smoothPath(
                crops.subList(segmentStart, crops.size),
                alpha,
                maxVelocityPxPerFrame,
            )
        return out
    }

    /** Full pipeline: saliency sequence -> smoothed crop path. */
    public fun reframeSequence(
        saliencyPerFrame: List<SaliencyMap>,
        frameW: Int,
        frameH: Int,
        options: ReframeOptions = ReframeOptions(),
        alpha: Double = 0.12,
        maxVelocityPxPerFrame: Double = 24.0,
        cutFrames: Set<Int> = emptySet(),
    ): List<CropRect> {
        val raw =
            saliencyPerFrame.map {
                bestCrop(it, frameW, frameH, options)
            }
        return smoothPathWithCuts(
            raw,
            cutFrames,
            alpha,
            maxVelocityPxPerFrame,
        ).map { it.clampedTo(frameW, frameH) }
    }

    /** Mean absolute pan velocity of a crop path, px/frame. */
    public fun meanVelocity(crops: List<CropRect>): Double {
        if (crops.size < 2) return 0.0
        var total = 0.0
        for (i in 1 until crops.size) {
            val dx = (crops[i].x - crops[i - 1].x).toDouble()
            val dy = (crops[i].y - crops[i - 1].y).toDouble()
            total += sqrt(dx * dx + dy * dy)
        }
        return total / (crops.size - 1)
    }

    /** Scale factor from crop to an output of [outW]x[outH]. */
    public fun outputScale(
        crop: CropRect,
        outW: Int,
        outH: Int,
    ): Double = max(outW.toDouble() / crop.width, outH.toDouble() / crop.height)
}
