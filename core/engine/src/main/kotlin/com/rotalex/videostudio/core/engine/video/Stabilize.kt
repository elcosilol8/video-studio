package com.rotalex.videostudio.core.engine.video

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Trajectory-based stabilization (number 70, VideoLayer).
 *
 * Feature tracks (points followed across frames) are reduced to a camera
 * path: per-frame similarity transforms (translation + rotation + uniform
 * scale) estimated by least squares with outlier rejection, accumulated
 * into a trajectory, smoothed, and turned into per-frame correction
 * transforms. The crop margin needed to hide empty borders is computed
 * from the corrections, so the layer can trade field of view for
 * stability explicitly. Everything is a pure function of the tracks:
 * same input, same path, on every machine.
 */

/** 2D point in pixel coordinates. */
public data class Point2(
    public val x: Double,
    public val y: Double,
) {
    /** Euclidean distance to [other]. */
    public fun distanceTo(other: Point2): Double {
        val dx = x - other.x
        val dy = y - other.y
        return sqrt(dx * dx + dy * dy)
    }

    public operator fun plus(other: Point2): Point2 = Point2(x + other.x, y + other.y)

    public operator fun minus(other: Point2): Point2 = Point2(x - other.x, y - other.y)

    public operator fun times(scale: Double): Point2 = Point2(x * scale, y * scale)
}

/**
 * Similarity transform: p' = scale * R(rotation) * p + translation.
 * Stored as (a, b, tx, ty) with x' = a*x - b*y + tx, y' = b*x + a*y + ty.
 */
public data class SimilarityTransform(
    public val a: Double,
    public val b: Double,
    public val tx: Double,
    public val ty: Double,
) {
    /** Uniform scale factor. */
    public val scale: Double get() = sqrt(a * a + b * b)

    /** Rotation in radians. */
    public val rotationRad: Double get() = atan2(b, a)

    /** Rotation in degrees. */
    public val rotationDeg: Double
        get() = rotationRad * 180.0 / Math.PI

    /** Applies the transform to [p]. */
    public fun apply(p: Point2): Point2 =
        Point2(
            a * p.x - b * p.y + tx,
            b * p.x + a * p.y + ty,
        )

    /** Composition: this ∘ [other] (apply [other] first). */
    public fun compose(other: SimilarityTransform): SimilarityTransform =
        SimilarityTransform(
            a = a * other.a - b * other.b,
            b = b * other.a + a * other.b,
            tx = a * other.tx - b * other.ty + tx,
            ty = b * other.tx + a * other.ty + ty,
        )

    /** Inverse transform. */
    public fun inverse(): SimilarityTransform {
        val det = a * a + b * b
        require(det > 1e-12) { "singular transform" }
        val ia = a / det
        val ib = -b / det
        return SimilarityTransform(
            a = ia,
            b = ib,
            tx = -(ia * tx - ib * ty),
            ty = -(ib * tx + ia * ty),
        )
    }

    /** Linear interpolation towards [other] (angle-aware via a/b lerp). */
    public fun lerp(
        other: SimilarityTransform,
        t: Double,
    ): SimilarityTransform {
        val c = t.coerceIn(0.0, 1.0)
        return SimilarityTransform(
            a + (other.a - a) * c,
            b + (other.b - b) * c,
            tx + (other.tx - tx) * c,
            ty + (other.ty - ty) * c,
        )
    }

    /** True when close to identity within [epsilon]. */
    public fun isIdentity(epsilon: Double = 1e-9): Boolean =
        abs(a - 1.0) < epsilon &&
            abs(b) < epsilon &&
            abs(tx) < epsilon &&
            abs(ty) < epsilon

    public companion object {
        /** Identity transform. */
        public val IDENTITY: SimilarityTransform =
            SimilarityTransform(1.0, 0.0, 0.0, 0.0)

        /** Pure translation. */
        public fun translation(
            dx: Double,
            dy: Double,
        ): SimilarityTransform = SimilarityTransform(1.0, 0.0, dx, dy)

        /** Rotation about the origin by [degrees]. */
        public fun rotation(degrees: Double): SimilarityTransform {
            val rad = degrees * Math.PI / 180.0
            return SimilarityTransform(cos(rad), sin(rad), 0.0, 0.0)
        }

        /** Rotation about [center] by [degrees]. */
        public fun rotationAbout(
            center: Point2,
            degrees: Double,
        ): SimilarityTransform {
            val r = rotation(degrees)
            val rotated = r.apply(center)
            return SimilarityTransform(
                r.a,
                r.b,
                center.x - rotated.x,
                center.y - rotated.y,
            )
        }

        /** Uniform scale about [center]. */
        public fun scaleAbout(
            center: Point2,
            scale: Double,
        ): SimilarityTransform =
            SimilarityTransform(
                scale,
                0.0,
                center.x * (1.0 - scale),
                center.y * (1.0 - scale),
            )

        /**
         * Least-squares similarity mapping [from] points onto [to]
         * points (Umeyama without reflection). Needs at least 2 pairs;
         * with 1 pair it degrades to translation.
         */
        public fun estimate(
            from: List<Point2>,
            to: List<Point2>,
        ): SimilarityTransform {
            require(from.size == to.size) { "point lists must match" }
            require(from.isNotEmpty()) { "need at least one point pair" }
            if (from.size == 1) {
                return translation(to[0].x - from[0].x, to[0].y - from[0].y)
            }
            val n = from.size.toDouble()
            val meanFrom =
                Point2(
                    from.sumOf { it.x } / n,
                    from.sumOf { it.y } / n,
                )
            val meanTo = Point2(to.sumOf { it.x } / n, to.sumOf { it.y } / n)
            var sxx = 0.0
            var sxy = 0.0
            var variance = 0.0
            for (i in from.indices) {
                val fx = from[i].x - meanFrom.x
                val fy = from[i].y - meanFrom.y
                val tx = to[i].x - meanTo.x
                val ty = to[i].y - meanTo.y
                sxx += fx * tx + fy * ty
                sxy += fx * ty - fy * tx
                variance += fx * fx + fy * fy
            }
            if (variance < 1e-12) {
                return translation(
                    meanTo.x - meanFrom.x,
                    meanTo.y - meanFrom.y,
                )
            }
            val a = sxx / variance
            val b = sxy / variance
            return SimilarityTransform(
                a = a,
                b = b,
                tx = meanTo.x - (a * meanFrom.x - b * meanFrom.y),
                ty = meanTo.y - (b * meanFrom.x + a * meanFrom.y),
            )
        }

        /**
         * Robust estimate by deterministic RANSAC: every pair of point
         * pairs (stride-sampled when there are many) seeds a similarity
         * hypothesis; the hypothesis with the most inliers within
         * [maxResidualPx] wins (ties broken by residual sum, then by
         * seed order, so results are reproducible), then least squares
         * refines over its inliers for [iterations] rounds. Returns
         * transform to inlier count.
         */
        public fun estimateRobust(
            from: List<Point2>,
            to: List<Point2>,
            maxResidualPx: Double = 3.0,
            iterations: Int = 3,
        ): Pair<SimilarityTransform, Int> {
            require(from.size == to.size && from.isNotEmpty()) {
                "need matching non-empty point lists"
            }
            if (from.size < 3) {
                return estimate(from, to) to from.size
            }

            fun inliersOf(transform: SimilarityTransform): List<Int> =
                from.indices.filter { i ->
                    transform.apply(from[i]).distanceTo(to[i]) <=
                        maxResidualPx
                }

            fun residualSum(
                transform: SimilarityTransform,
                inliers: List<Int>,
            ): Double =
                inliers.sumOf { i ->
                    transform.apply(from[i]).distanceTo(to[i])
                }

            // Seed pairs: all combinations, stride-sampled past ~4000.
            val seeds = ArrayList<Pair<Int, Int>>()
            for (i in from.indices) {
                for (j in i + 1 until from.size) seeds += i to j
            }
            val stride = max(1, seeds.size / 4000)
            var bestTransform = estimate(from, to)
            var bestInliers = inliersOf(bestTransform)
            var bestResidual = residualSum(bestTransform, bestInliers)
            var s = 0
            while (s < seeds.size) {
                val (i, j) = seeds[s]
                if (from[i].distanceTo(from[j]) > 1e-9) {
                    val hypothesis =
                        estimate(
                            listOf(from[i], from[j]),
                            listOf(to[i], to[j]),
                        )
                    val inliers = inliersOf(hypothesis)
                    val residual = residualSum(hypothesis, inliers)
                    if (inliers.size > bestInliers.size ||
                        inliers.size == bestInliers.size &&
                        residual < bestResidual
                    ) {
                        bestTransform = hypothesis
                        bestInliers = inliers
                        bestResidual = residual
                    }
                }
                s += stride
            }
            var transform = bestTransform
            var inliers = bestInliers
            repeat(iterations) {
                if (inliers.size < 2) return transform to inliers.size
                val refined =
                    estimate(
                        inliers.map { from[it] },
                        inliers.map { to[it] },
                    )
                val refinedInliers = inliersOf(refined)
                transform = refined
                if (refinedInliers == inliers) return transform to inliers.size
                inliers = refinedInliers
            }
            return transform to inliers.size
        }
    }
}

/** One feature track: positions per frame, null when not visible. */
public data class FeatureTrack(
    public val id: Int,
    public val positions: List<Point2?>,
) {
    /** Frames where the feature is visible. */
    public val visibleFrames: Int get() = positions.count { it != null }

    /** Position at [frame], or null. */
    public fun at(frame: Int): Point2? = positions.getOrNull(frame)

    /** Total path length in pixels over consecutive visible frames. */
    public fun pathLength(): Double {
        var total = 0.0
        for (i in 1 until positions.size) {
            val a = positions[i - 1]
            val b = positions[i]
            if (a != null && b != null) total += a.distanceTo(b)
        }
        return total
    }
}

/** Stabilization parameters. */
public data class StabilizeOptions(
    /** Smoothing window radius in frames for the camera path. */
    public val smoothingRadius: Int = 15,
    /** 0 = no stabilization, 1 = full smoothing of the path. */
    public val strength: Double = 1.0,
    /** Max residual (px) for a feature pair to count as inlier. */
    public val maxResidualPx: Double = 3.0,
    /** Minimum inlier pairs to trust a frame-to-frame estimate. */
    public val minInliers: Int = 6,
    /** Extra zoom applied on top of the computed crop margin. */
    public val extraZoom: Double = 1.0,
) {
    init {
        require(smoothingRadius >= 0) { "radius must be >= 0" }
        require(strength in 0.0..1.0) { "strength must be in 0..1" }
        require(extraZoom >= 1.0) { "extraZoom must be >= 1" }
    }
}

/** Result of stabilization: per-frame corrections plus crop geometry. */
public data class StabilizationResult(
    /** Correction transform to apply to each frame. */
    public val corrections: List<SimilarityTransform>,
    /** Original accumulated camera path. */
    public val cameraPath: List<SimilarityTransform>,
    /** Smoothed camera path the corrections aim for. */
    public val smoothedPath: List<SimilarityTransform>,
    /** Zoom factor (>= 1) hiding empty borders after correction. */
    public val requiredZoom: Double,
    /** Inlier counts per frame transition (diagnostics). */
    public val inliersPerTransition: List<Int>,
) {
    /** Largest correction translation magnitude in pixels. */
    public fun maxCorrectionPx(): Double =
        corrections.maxOfOrNull { sqrt(it.tx * it.tx + it.ty * it.ty) }
            ?: 0.0

    /** Mean correction translation magnitude in pixels. */
    public fun meanCorrectionPx(): Double =
        if (corrections.isEmpty()) {
            0.0
        } else {
            corrections.sumOf { sqrt(it.tx * it.tx + it.ty * it.ty) } /
                corrections.size
        }
}

/** Trajectory estimation, smoothing and correction. Stateless. */
public object Stabilize {
    /**
     * Frame-to-frame transforms from feature tracks: entry i maps frame
     * i coordinates to frame i+1. Frames with too few inliers fall back
     * to identity (flagged by inlier count 0).
     */
    public fun frameToFrame(
        tracks: List<FeatureTrack>,
        frameCount: Int,
        options: StabilizeOptions = StabilizeOptions(),
    ): Pair<List<SimilarityTransform>, List<Int>> {
        require(frameCount >= 1) { "frameCount must be >= 1" }
        val transforms = ArrayList<SimilarityTransform>()
        val inliers = ArrayList<Int>()
        for (frame in 0 until frameCount - 1) {
            val from = ArrayList<Point2>()
            val to = ArrayList<Point2>()
            for (track in tracks) {
                val a = track.at(frame)
                val b = track.at(frame + 1)
                if (a != null && b != null) {
                    from += a
                    to += b
                }
            }
            if (from.size < 2) {
                transforms += SimilarityTransform.IDENTITY
                inliers += 0
            } else {
                val (transform, count) =
                    SimilarityTransform.estimateRobust(
                        from,
                        to,
                        options.maxResidualPx,
                    )
                if (count >= options.minInliers || from.size < options.minInliers) {
                    transforms += transform
                    inliers += count
                } else {
                    transforms += SimilarityTransform.IDENTITY
                    inliers += 0
                }
            }
        }
        return transforms to inliers
    }

    /** Accumulates frame-to-frame transforms into a camera path. */
    public fun accumulate(frameToFrame: List<SimilarityTransform>): List<SimilarityTransform> {
        val path = ArrayList<SimilarityTransform>(frameToFrame.size + 1)
        var current = SimilarityTransform.IDENTITY
        path += current
        for (step in frameToFrame) {
            current = step.compose(current)
            path += current
        }
        return path
    }

    /**
     * Smooths a camera path with a Gaussian-weighted moving average over
     * (tx, ty, a, b). [radius] is in frames; sigma = radius/2.
     */
    public fun smoothPath(
        path: List<SimilarityTransform>,
        radius: Int,
    ): List<SimilarityTransform> {
        require(radius >= 0) { "radius must be >= 0" }
        if (radius == 0 || path.size < 3) return path
        val sigma = max(1.0, radius / 2.0)
        val weights =
            DoubleArray(2 * radius + 1) { i ->
                val d = (i - radius).toDouble()
                kotlin.math.exp(-d * d / (2 * sigma * sigma))
            }
        return path.indices.map { i ->
            var wSum = 0.0
            var a = 0.0
            var b = 0.0
            var tx = 0.0
            var ty = 0.0
            for (k in -radius..radius) {
                val j = (i + k).coerceIn(0, path.lastIndex)
                val w = weights[k + radius]
                wSum += w
                a += w * path[j].a
                b += w * path[j].b
                tx += w * path[j].tx
                ty += w * path[j].ty
            }
            SimilarityTransform(a / wSum, b / wSum, tx / wSum, ty / wSum)
        }
    }

    /** Moving-average smoothing (box filter) of a scalar series. */
    public fun smoothSeries(
        values: DoubleArray,
        radius: Int,
    ): DoubleArray {
        require(radius >= 0) { "radius must be >= 0" }
        if (radius == 0 || values.isEmpty()) return values.copyOf()
        val prefix = DoubleArray(values.size + 1)
        for (i in values.indices) prefix[i + 1] = prefix[i] + values[i]
        return DoubleArray(values.size) { i ->
            val from = max(0, i - radius)
            val until = min(values.size, i + radius + 1)
            (prefix[until] - prefix[from]) / (until - from)
        }
    }

    /**
     * Full stabilization: tracks -> path -> smoothed path -> corrections
     * (smoothed ∘ inverse(original), blended by strength) + zoom.
     */
    public fun stabilize(
        tracks: List<FeatureTrack>,
        frameCount: Int,
        frameWidth: Int,
        frameHeight: Int,
        options: StabilizeOptions = StabilizeOptions(),
    ): StabilizationResult {
        val (steps, inliers) = frameToFrame(tracks, frameCount, options)
        val path = accumulate(steps)
        val smoothed = smoothPath(path, options.smoothingRadius)
        val corrections =
            path.indices.map { i ->
                val full = smoothed[i].compose(path[i].inverse())
                SimilarityTransform.IDENTITY.lerp(full, options.strength)
            }
        val zoom =
            requiredZoom(
                corrections,
                frameWidth,
                frameHeight,
            ) * options.extraZoom
        return StabilizationResult(
            corrections = corrections,
            cameraPath = path,
            smoothedPath = smoothed,
            requiredZoom = zoom,
            inliersPerTransition = inliers,
        )
    }

    /**
     * Minimum uniform zoom (>= 1) about the frame center so that every
     * corrected frame still covers the full output rectangle. Computed
     * by transforming the four corners with each correction inverse and
     * measuring the largest inward excursion.
     */
    public fun requiredZoom(
        corrections: List<SimilarityTransform>,
        frameWidth: Int,
        frameHeight: Int,
    ): Double {
        if (corrections.isEmpty()) return 1.0
        val center = Point2(frameWidth / 2.0, frameHeight / 2.0)
        var zoom = 1.0
        val corners =
            listOf(
                Point2(0.0, 0.0),
                Point2(frameWidth.toDouble(), 0.0),
                Point2(0.0, frameHeight.toDouble()),
                Point2(frameWidth.toDouble(), frameHeight.toDouble()),
            )
        for (correction in corrections) {
            // Source area sampled by the output corners after correction.
            val inverse = correction.inverse()
            for (corner in corners) {
                val sampled = inverse.apply(corner)
                val dx = abs(sampled.x - center.x)
                val dy = abs(sampled.y - center.y)
                if (dx > 0) zoom = max(zoom, dx / (frameWidth / 2.0))
                if (dy > 0) zoom = max(zoom, dy / (frameHeight / 2.0))
            }
        }
        return zoom
    }

    /** Crop rect after applying [zoom] about the center (even dims). */
    public fun zoomCrop(
        frameWidth: Int,
        frameHeight: Int,
        zoom: Double,
    ): CropRect {
        require(zoom >= 1.0) { "zoom must be >= 1" }
        var w = (frameWidth / zoom).toInt().coerceAtLeast(2)
        var h = (frameHeight / zoom).toInt().coerceAtLeast(2)
        if (w % 2 != 0) w--
        if (h % 2 != 0) h--
        return CropRect((frameWidth - w) / 2, (frameHeight - h) / 2, w, h)
    }

    /**
     * Rolling-shutter row correction: interpolate the correction between
     * this frame and the next by row fraction, giving one transform per
     * row band. [bands] bands cover the frame height.
     */
    public fun rollingShutterCorrections(
        current: SimilarityTransform,
        next: SimilarityTransform,
        bands: Int,
        readoutFraction: Double = 0.7,
    ): List<SimilarityTransform> {
        require(bands >= 1) { "bands must be >= 1" }
        require(readoutFraction in 0.0..1.0) {
            "readoutFraction must be in 0..1"
        }
        return (0 until bands).map { band ->
            val rowFraction = (band + 0.5) / bands
            current.lerp(next, rowFraction * readoutFraction)
        }
    }

    /**
     * Jitter metric: mean absolute second derivative of path translation
     * (px/frame^2). Lower = smoother; compare before/after.
     */
    public fun jitter(path: List<SimilarityTransform>): Double {
        if (path.size < 3) return 0.0
        var total = 0.0
        for (i in 1 until path.lastIndex) {
            val ax = path[i + 1].tx - 2 * path[i].tx + path[i - 1].tx
            val ay = path[i + 1].ty - 2 * path[i].ty + path[i - 1].ty
            total += sqrt(ax * ax + ay * ay)
        }
        return total / (path.size - 2)
    }

    /** Detects shot cuts: transitions with translation over [thresholdPx]. */
    public fun detectCuts(
        frameToFrame: List<SimilarityTransform>,
        thresholdPx: Double = 120.0,
    ): Set<Int> {
        val cuts = HashSet<Int>()
        frameToFrame.forEachIndexed { i, step ->
            val dist = sqrt(step.tx * step.tx + step.ty * step.ty)
            if (dist > thresholdPx) cuts += i + 1
        }
        return cuts
    }
}
