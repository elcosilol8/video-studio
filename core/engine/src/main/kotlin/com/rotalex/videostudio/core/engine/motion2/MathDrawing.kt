package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Idea 41: mathematical drawing. Geometry is computed in Kotlin; the
 * renderer only joins points. Modules: Fourier epicycles, SDF fields with
 * smooth-min + marching squares, superformula/parametric curves, Voronoi,
 * L-systems, image-to-points/contours (stippling, marching squares on a
 * grayscale grid), vectorization helpers. Style is parameterized over the
 * same geometry.
 */

/** One Fourier term: rotating vector of [amplitude] at [frequency] cycles. */
data class FourierTerm(
    val frequency: Int,
    val amplitude: Double,
    val phase: Double,
) {
    fun vectorAt(u: Double): Vec2 = Vec2.fromPolar(TAU * frequency * u + phase, amplitude)
}

class FourierDrawing(
    private val terms: List<FourierTerm>,
    private val center: Vec2,
    private val scale: Double = 1.0,
) {
    val termCount: Int get() = terms.size

    /** Epicycle chain centers at parameter u in [0,1): joints + final tip. */
    fun chainAt(
        u: Double,
        maxTerms: Int = terms.size,
    ): List<Vec2> {
        val joints = ArrayList<Vec2>()
        var pos = center
        joints.add(pos)
        val count = min(maxTerms, terms.size)
        for (i in 0 until count) {
            pos += terms[i].vectorAt(u) * scale
            joints.add(pos)
        }
        return joints
    }

    fun tipAt(
        u: Double,
        maxTerms: Int = terms.size,
    ): Vec2 = chainAt(u, maxTerms).last()

    /** Reconstructed outline sampled over one full period. */
    fun outline(
        samples: Int = 360,
        maxTerms: Int = terms.size,
    ): List<Vec2> = (0 until samples).map { tipAt(it.toDouble() / samples, maxTerms) }

    /**
     * Frame: faint full outline, epicycle circles + arms, bright traced
     * prefix up to u. [revealTerms] animates adding harmonics.
     */
    fun frameAt(
        t: Double,
        u: Double,
        revealTerms: Int = terms.size,
        color: Rgba = Rgba.fromHex("#4CC9F0"),
        showCircles: Boolean = true,
    ): MotionFrame {
        val b = FrameBuilder()
        val count = min(revealTerms, terms.size)
        b.polyline(
            outline(300, count),
            Paint(color.scaleAlpha(0.16), 1.4, false),
            closed = true,
        )
        val traced =
            (0..160).map { i ->
                tipAt(u * i / 160.0, count)
            }
        if (u > 0.0) {
            b.polyline(traced, Paint(color, 2.8, false))
        }
        val chain = chainAt(u, count)
        if (showCircles) {
            for (i in 0 until count) {
                val radius = terms[i].amplitude * scale
                if (radius < 1.2) continue
                b.circle(
                    chain[i],
                    radius,
                    Paint(Rgba(1.0, 1.0, 1.0, 0.20), strokeWidth = 1.0, filled = false),
                )
                b.line(chain[i], chain[i + 1], Paint(Rgba.WHITE.scaleAlpha(0.65), 1.3, false))
                b.circle(chain[i], 2.0, Paint(Rgba.WHITE.scaleAlpha(0.8)))
            }
        }
        b.circle(chain.last(), 8.0, Paint(color.scaleAlpha(0.35)))
        b.circle(chain.last(), 3.6, Paint(Rgba.WHITE))
        return b.build(t, "fourier-epicycles")
    }

    companion object {
        /**
         * DFT of a closed outline (resampled uniformly by arc length).
         * Terms sorted by amplitude descending, DC term first as center
         * offset baked into [FourierDrawing.center] by the caller.
         */
        fun fromOutline(
            points: List<Vec2>,
            center: Vec2,
            scale: Double = 1.0,
            maxTerms: Int = 64,
        ): FourierDrawing {
            require(points.size >= 8) { "outline needs 8+ points" }
            val n = 512
            val resampled = PathMath.resample(points, n, closed = true)
            val centroid = PathMath.polygonCentroid(resampled)
            val relative = resampled.map { (it - centroid) / scale }
            val terms = ArrayList<FourierTerm>()
            for (k in -(n / 2) until n / 2) {
                var re = 0.0
                var im = 0.0
                for (i in 0 until n) {
                    val angle = -TAU * k * i / n
                    val c = cos(angle)
                    val s = sin(angle)
                    // (x + i y) * (c + i s), y down matches screen rotation.
                    re += relative[i].x * c - relative[i].y * s
                    im += relative[i].x * s + relative[i].y * c
                }
                re /= n
                im /= n
                val amplitude = sqrt(re * re + im * im)
                if (amplitude > 1e-9 && k != 0) {
                    terms.add(FourierTerm(k, amplitude, atan2(im, re)))
                }
            }
            terms.sortByDescending { it.amplitude }
            return FourierDrawing(terms.take(maxTerms), center, scale)
        }

        /** Built-in outlines: heart, star, letter-ish blob, infinity. */
        fun heartOutline(
            center: Vec2,
            size: Double,
            samples: Int = 220,
        ): List<Vec2> =
            (0 until samples).map { i ->
                val t = i.toDouble() / samples * TAU
                val x = 16.0 * sin(t).pow(3)
                val y = 13.0 * cos(t) - 5.0 * cos(2 * t) - 2.0 * cos(3 * t) - cos(4 * t)
                center + Vec2(x * size / 17.0, -y * size / 17.0)
            }

        fun infinityOutline(
            center: Vec2,
            size: Double,
            samples: Int = 220,
        ): List<Vec2> =
            (0 until samples).map { i ->
                val t = i.toDouble() / samples * TAU
                val denom = 1.0 + sin(t) * sin(t)
                center +
                    Vec2(
                        size * cos(t) / denom,
                        size * sin(t) * cos(t) / denom,
                    )
            }
    }
}

/** RMS reconstruction error of a Fourier drawing vs source outline. */
fun fourierError(
    drawing: FourierDrawing,
    source: List<Vec2>,
    samples: Int = 180,
): Double {
    val outline = drawing.outline(samples)
    val sourceResampled = PathMath.resample(source, samples, closed = true)
    // Align by centroid; phase alignment is inherent to the DFT input order.
    val oc = PathMath.polygonCentroid(outline)
    val sc = PathMath.polygonCentroid(sourceResampled)
    var sum = 0.0
    for (i in 0 until samples) {
        val d = (outline[i] - oc).distanceTo(sourceResampled[i] - sc)
        sum += d * d
    }
    return sqrt(sum / samples)
}

/**
 * Signed distance fields: primitives + smooth-min blending, rendered via
 * marching squares contours or direct field shading (dot grid).
 */
sealed interface Sdf {
    fun distance(p: Vec2): Double

    data class Circle(
        val center: Vec2,
        val radius: Double,
    ) : Sdf {
        override fun distance(p: Vec2): Double = p.distanceTo(center) - radius
    }

    data class Box(
        val center: Vec2,
        val halfSize: Vec2,
        val cornerRadius: Double = 0.0,
    ) : Sdf {
        override fun distance(p: Vec2): Double {
            val d =
                Vec2(abs(p.x - center.x), abs(p.y - center.y)) -
                    (halfSize - Vec2(cornerRadius, cornerRadius))
            val outside = Vec2(max(d.x, 0.0), max(d.y, 0.0)).length()
            val inside = min(max(d.x, d.y), 0.0)
            return outside + inside - cornerRadius
        }
    }

    data class Segment(
        val a: Vec2,
        val b: Vec2,
        val radius: Double,
    ) : Sdf {
        override fun distance(p: Vec2): Double {
            val pa = p - a
            val ba = b - a
            val h = clamp01(pa.dot(ba) / max(1e-12, ba.dot(ba)))
            return (pa - ba * h).length() - radius
        }
    }

    data class Ring(
        val center: Vec2,
        val radius: Double,
        val thickness: Double,
    ) : Sdf {
        override fun distance(p: Vec2): Double = abs(p.distanceTo(center) - radius) - thickness / 2.0
    }

    data class Union(
        val a: Sdf,
        val b: Sdf,
    ) : Sdf {
        override fun distance(p: Vec2): Double = min(a.distance(p), b.distance(p))
    }

    data class Intersection(
        val a: Sdf,
        val b: Sdf,
    ) : Sdf {
        override fun distance(p: Vec2): Double = max(a.distance(p), b.distance(p))
    }

    data class Subtract(
        val a: Sdf,
        val b: Sdf,
    ) : Sdf {
        override fun distance(p: Vec2): Double = max(a.distance(p), -b.distance(p))
    }

    /** Polynomial smooth-min (Inigo Quilez): metaball-style blending. */
    data class SmoothUnion(
        val a: Sdf,
        val b: Sdf,
        val k: Double,
    ) : Sdf {
        override fun distance(p: Vec2): Double {
            val da = a.distance(p)
            val db = b.distance(p)
            val h = clamp01(0.5 + 0.5 * (db - da) / max(1e-9, k))
            return lerp(db, da, h) - k * h * (1.0 - h)
        }
    }

    data class Translate(
        val inner: Sdf,
        val offset: Vec2,
    ) : Sdf {
        override fun distance(p: Vec2): Double = inner.distance(p - offset)
    }

    data class Rotate(
        val inner: Sdf,
        val center: Vec2,
        val angle: Double,
    ) : Sdf {
        override fun distance(p: Vec2): Double = inner.distance(center + (p - center).rotate(-angle))
    }

    data class Repeat(
        val inner: Sdf,
        val period: Vec2,
    ) : Sdf {
        override fun distance(p: Vec2): Double {
            val q =
                Vec2(
                    ((p.x % period.x) + period.x) % period.x - period.x / 2.0,
                    ((p.y % period.y) + period.y) % period.y - period.y / 2.0,
                )
            return inner.distance(q)
        }
    }
}

/** Marching squares: iso-contour segments of a scalar field over a rect. */
object MarchingSquares {
    fun contourSegments(
        field: (Vec2) -> Double,
        box: Rect2,
        cols: Int,
        rows: Int,
        iso: Double = 0.0,
    ): List<Pair<Vec2, Vec2>> {
        require(cols >= 1 && rows >= 1) { "grid >= 1" }
        val values =
            Array(rows + 1) { r ->
                DoubleArray(cols + 1) { c ->
                    field(
                        Vec2(
                            box.left + box.width * c / cols,
                            box.top + box.height * r / rows,
                        ),
                    )
                }
            }
        return contourSegmentsFromGrid(values, box, iso)
    }

    fun contourSegmentsFromGrid(
        values: Array<DoubleArray>,
        box: Rect2,
        iso: Double = 0.0,
    ): List<Pair<Vec2, Vec2>> {
        val rows = values.size - 1
        val cols = if (rows >= 0) values[0].size - 1 else 0
        if (rows < 1 || cols < 1) return emptyList()
        val segments = ArrayList<Pair<Vec2, Vec2>>()

        fun point(
            c: Int,
            r: Int,
        ): Vec2 =
            Vec2(
                box.left + box.width * c / cols,
                box.top + box.height * r / rows,
            )

        fun interp(
            p1: Vec2,
            v1: Double,
            p2: Vec2,
            v2: Double,
        ): Vec2 {
            val f = if (abs(v2 - v1) < 1e-12) 0.5 else (iso - v1) / (v2 - v1)
            return p1.lerpTo(p2, clamp01(f))
        }
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val tl = values[r][c]
                val tr = values[r][c + 1]
                val br = values[r + 1][c + 1]
                val bl = values[r + 1][c]
                var caseIndex = 0
                if (tl < iso) caseIndex = caseIndex or 8
                if (tr < iso) caseIndex = caseIndex or 4
                if (br < iso) caseIndex = caseIndex or 2
                if (bl < iso) caseIndex = caseIndex or 1
                if (caseIndex == 0 || caseIndex == 15) continue
                val top = interp(point(c, r), tl, point(c + 1, r), tr)
                val right = interp(point(c + 1, r), tr, point(c + 1, r + 1), br)
                val bottom = interp(point(c, r + 1), bl, point(c + 1, r + 1), br)
                val left = interp(point(c, r), tl, point(c, r + 1), bl)
                when (caseIndex) {
                    1, 14 -> segments.add(left to bottom)
                    2, 13 -> segments.add(bottom to right)
                    3, 12 -> segments.add(left to right)
                    4, 11 -> segments.add(top to right)
                    5 -> {
                        segments.add(left to top)
                        segments.add(bottom to right)
                    }
                    6, 9 -> segments.add(top to bottom)
                    7, 8 -> segments.add(left to top)
                    10 -> {
                        segments.add(left to bottom)
                        segments.add(top to right)
                    }
                }
            }
        }
        return segments
    }

    /** Joins segments into polylines by endpoint proximity (for stroking). */
    fun joinSegments(
        segments: List<Pair<Vec2, Vec2>>,
        epsilon: Double = 0.6,
    ): List<List<Vec2>> {
        val remaining = segments.toMutableList()
        val polylines = ArrayList<List<Vec2>>()
        while (remaining.isNotEmpty()) {
            val first = remaining.removeAt(remaining.size - 1)
            val line = ArrayList<Vec2>()
            line.add(first.first)
            line.add(first.second)
            var grew = true
            while (grew) {
                grew = false
                val iterator = remaining.iterator()
                while (iterator.hasNext()) {
                    val seg = iterator.next()
                    when {
                        seg.first.distanceTo(line.last()) <= epsilon -> {
                            line.add(seg.second)
                            iterator.remove()
                            grew = true
                        }
                        seg.second.distanceTo(line.last()) <= epsilon -> {
                            line.add(seg.first)
                            iterator.remove()
                            grew = true
                        }
                        seg.second.distanceTo(line.first()) <= epsilon -> {
                            line.add(0, seg.first)
                            iterator.remove()
                            grew = true
                        }
                        seg.first.distanceTo(line.first()) <= epsilon -> {
                            line.add(0, seg.second)
                            iterator.remove()
                            grew = true
                        }
                    }
                }
            }
            polylines.add(line)
        }
        return polylines
    }
}

class SdfSceneEngine(
    private val box: Rect2,
    private val gridCols: Int = 72,
    private val gridRows: Int = 96,
) {
    /** Animated gooey blobs (smooth-union) orbiting a center. */
    fun blobsAt(
        t: Double,
        count: Int = 5,
        seed: Long = 7L,
    ): Sdf {
        var sdf: Sdf? = null
        for (i in 0 until count) {
            val angle = t * (0.35 + i * 0.07) + i * TAU / count
            val orbitR = min(box.width, box.height) * (0.16 + 0.10 * sin(t * 0.6 + i * 1.7))
            val center = box.center + Vec2(cos(angle) * orbitR, sin(angle * 1.3) * orbitR * 0.8)
            val radius = 26.0 + 15.0 * (0.5 + 0.5 * sin(t * 0.9 + i * 2.3))
            val blob = Sdf.Circle(center, radius)
            sdf = if (sdf == null) blob else Sdf.SmoothUnion(sdf, blob, 34.0)
        }
        return sdf ?: Sdf.Circle(box.center, 10.0)
    }

    fun frameAt(
        t: Double,
        sdf: Sdf,
        fillColor: Rgba = Rgba.fromHex("#4361EE"),
        contourColor: Rgba = Rgba.fromHex("#4CC9F0"),
        showFieldDots: Boolean = false,
    ): MotionFrame {
        val b = FrameBuilder()
        if (showFieldDots) {
            val stepX = box.width / 34.0
            val stepY = box.height / 46.0
            var y = box.top + stepY / 2.0
            while (y < box.bottom) {
                var x = box.left + stepX / 2.0
                while (x < box.right) {
                    val d = sdf.distance(Vec2(x, y))
                    val radius = clamp(3.4 - abs(d) * 0.045, 0.5, 3.4)
                    val color = if (d < 0) fillColor else contourColor
                    b.circle(Vec2(x, y), radius, Paint(color.scaleAlpha(0.5)))
                    x += stepX
                }
                y += stepY
            }
        }
        // Filled interior via coarse cell classification + contour stroke.
        val cellW = box.width / gridCols
        val cellH = box.height / gridRows
        for (r in 0 until gridRows) {
            for (c in 0 until gridCols) {
                val center =
                    Vec2(
                        box.left + (c + 0.5) * cellW,
                        box.top + (r + 0.5) * cellH,
                    )
                if (sdf.distance(center) < 0.0) {
                    b.rect(
                        Rect2(box.left + c * cellW, box.top + r * cellH, cellW + 0.6, cellH + 0.6),
                        Paint(fillColor.scaleAlpha(0.88)),
                    )
                }
            }
        }
        val segments =
            MarchingSquares.contourSegments(
                { p -> sdf.distance(p) },
                box,
                gridCols,
                gridRows,
                iso = 0.0,
            )
        for ((a, bb) in segments) {
            b.line(a, bb, Paint(contourColor, strokeWidth = 2.4, filled = false))
        }
        // Inner iso-lines for depth.
        for (iso in listOf(-16.0, -32.0)) {
            val inner =
                MarchingSquares.contourSegments(
                    { p -> sdf.distance(p) },
                    box,
                    gridCols / 2,
                    gridRows / 2,
                    iso = iso,
                )
            for ((a, bb) in inner) {
                b.line(a, bb, Paint(Rgba.WHITE.scaleAlpha(0.18), strokeWidth = 1.2, filled = false))
            }
        }
        return b.build(t, "sdf-scene")
    }
}

/** Superformula (Gielis) closed curve + parametric curve gallery. */
data class SuperformulaParams(
    val m: Double = 6.0,
    val n1: Double = 0.6,
    val n2: Double = 1.2,
    val n3: Double = 1.2,
    val a: Double = 1.0,
    val b: Double = 1.0,
) {
    fun radiusAt(theta: Double): Double {
        val term1 = abs(cos(m * theta / 4.0) / a).pow(n2)
        val term2 = abs(sin(m * theta / 4.0) / b).pow(n3)
        val sum = term1 + term2
        if (sum < 1e-12) return 0.0
        return sum.pow(-1.0 / n1)
    }

    fun points(
        center: Vec2,
        size: Double,
        samples: Int = 360,
    ): List<Vec2> =
        (0 until samples).map { i ->
            val theta = i.toDouble() / samples * TAU
            center + Vec2.fromPolar(theta, radiusAt(theta) * size)
        }
}

object ParametricCurves {
    fun rose(
        center: Vec2,
        size: Double,
        petals: Double,
        samples: Int = 420,
    ): List<Vec2> =
        (0 until samples).map { i ->
            val theta = i.toDouble() / samples * TAU * 2.0
            center + Vec2.fromPolar(theta, size * cos(petals * theta))
        }

    fun hypotrochoid(
        center: Vec2,
        bigR: Double,
        smallR: Double,
        pen: Double,
        samples: Int = 720,
    ): List<Vec2> =
        (0 until samples).map { i ->
            val t = i.toDouble() / samples * TAU * 6.0
            val ratio = (bigR - smallR) / smallR
            center +
                Vec2(
                    (bigR - smallR) * cos(t) + pen * cos(ratio * t),
                    (bigR - smallR) * sin(t) - pen * sin(ratio * t),
                )
        }

    fun butterfly(
        center: Vec2,
        size: Double,
        samples: Int = 720,
    ): List<Vec2> =
        (0 until samples).map { i ->
            val t = i.toDouble() / samples * TAU * 6.0
            val r = exp(cos(t)) - 2.0 * cos(4.0 * t) + sin(t / 12.0).pow(5)
            center + Vec2(sin(t) * r * size, -cos(t) * r * size)
        }

    fun spiral(
        center: Vec2,
        maxRadius: Double,
        turns: Double = 5.0,
        samples: Int = 480,
        logarithmic: Boolean = false,
    ): List<Vec2> =
        (0 until samples).map { i ->
            val f = i.toDouble() / (samples - 1)
            val angle = f * turns * TAU
            val radius =
                if (logarithmic) {
                    maxRadius * exp((f - 1.0) * 2.6)
                } else {
                    maxRadius * f
                }
            center + Vec2.fromPolar(angle, radius)
        }

    fun astroid(
        center: Vec2,
        size: Double,
        samples: Int = 240,
    ): List<Vec2> =
        (0 until samples).map { i ->
            val t = i.toDouble() / samples * TAU
            center +
                Vec2(
                    size * cos(t).pow(3),
                    size * sin(t).pow(3),
                )
        }

    fun cardioid(
        center: Vec2,
        size: Double,
        samples: Int = 240,
    ): List<Vec2> =
        (0 until samples).map { i ->
            val t = i.toDouble() / samples * TAU
            val r = size * (1.0 - cos(t))
            center + Vec2.fromPolar(t, r)
        }

    /** Draw-on frame for any parametric point list with gradient stroke. */
    fun drawOnFrame(
        points: List<Vec2>,
        phase: Double,
        t: Double,
        ramp: ColorRamp = ColorRamp.heat(),
        width: Double = 2.6,
    ): MotionFrame {
        val b = FrameBuilder()
        val visible = PathMath.prefix(points, clamp01(phase))
        if (visible.size >= 2) {
            val segments = 60
            for (i in 0 until segments) {
                val from = PathMath.pointAt(visible, PathMath.length(visible) * i / segments)
                val to = PathMath.pointAt(visible, PathMath.length(visible) * (i + 1) / segments)
                b.line(
                    from,
                    to,
                    Paint(ramp.colorAt(i.toDouble() / segments), width, filled = false),
                )
            }
            b.circle(visible.last(), 6.5, Paint(Rgba.WHITE.scaleAlpha(0.85)))
        }
        return b.build(t, "parametric")
    }
}

/** Voronoi cells by half-plane clipping (exact, small site counts). */
object Voronoi {
    data class Cell(
        val site: Vec2,
        val polygon: List<Vec2>,
        val index: Int,
    )

    fun cells(
        sites: List<Vec2>,
        box: Rect2,
    ): List<Cell> =
        sites.mapIndexed { i, site ->
            var polygon = box.corners()
            for (j in sites.indices) {
                if (i == j) continue
                val other = sites[j]
                val mid = site.lerpTo(other, 0.5)
                val dir = other - site
                polygon = clipHalfPlane(polygon, mid, dir)
                if (polygon.isEmpty()) break
            }
            Cell(site, polygon, i)
        }

    private fun clipHalfPlane(
        polygon: List<Vec2>,
        mid: Vec2,
        dir: Vec2,
    ): List<Vec2> {
        if (polygon.isEmpty()) return polygon
        val out = ArrayList<Vec2>()
        var prev = polygon.last()
        var prevValue = (prev - mid).dot(dir)
        var prevIn = prevValue <= 0.0
        for (cur in polygon) {
            val curValue = (cur - mid).dot(dir)
            val curIn = curValue <= 0.0
            if (curIn != prevIn) {
                val f = prevValue / (prevValue - curValue)
                out.add(prev.lerpTo(cur, f))
            }
            if (curIn) out.add(cur)
            prev = cur
            prevValue = curValue
            prevIn = curIn
        }
        return out
    }

    /** Lloyd relaxation step: move sites to cell centroids (stippling). */
    fun relax(
        sites: List<Vec2>,
        box: Rect2,
        iterations: Int,
    ): List<Vec2> {
        var current = sites
        repeat(iterations) {
            current =
                cells(current, box).map { cell ->
                    if (cell.polygon.isEmpty()) {
                        cell.site
                    } else {
                        PathMath.polygonCentroid(cell.polygon)
                    }
                }
        }
        return current
    }

    fun frameAt(
        sites: List<Vec2>,
        box: Rect2,
        t: Double,
        palette: List<Rgba> = ChartStyle().palette,
        showSites: Boolean = true,
    ): MotionFrame {
        val b = FrameBuilder()
        for (cell in cells(sites, box)) {
            if (cell.polygon.size < 3) continue
            val color = palette[cell.index % palette.size]
            b.polygon(cell.polygon, Paint(color.scaleAlpha(0.30)))
            b.polyline(cell.polygon, Paint(color.scaleAlpha(0.85), 1.6, false), closed = true)
            if (showSites) b.circle(cell.site, 3.0, Paint(Rgba.WHITE))
        }
        return b.build(t, "voronoi")
    }

    /** Animated sites drifting on seeded Lissajous paths. */
    fun animatedSites(
        box: Rect2,
        count: Int,
        t: Double,
        seed: Long = 13L,
    ): List<Vec2> {
        val rng = Rng(seed)
        return List(count) { i ->
            val baseX = 0.12 + rng.nextDouble() * 0.76
            val baseY = 0.12 + rng.nextDouble() * 0.76
            val phaseX = rng.nextDouble() * TAU
            val phaseY = rng.nextDouble() * TAU
            val speed = 0.24 + rng.nextDouble() * 0.4
            Vec2(
                box.left + box.width * (baseX + sin(t * speed + phaseX) * 0.055),
                box.top + box.height * (baseY + cos(t * speed * 1.31 + phaseY) * 0.055),
            )
        }
    }
}

/** L-systems: string rewriting + turtle interpretation. */
class LSystem(
    private val axiom: String,
    private val rules: Map<Char, String>,
    private val angleDegrees: Double = 25.0,
) {
    fun expand(
        iterations: Int,
        maxLength: Int = 120000,
    ): String {
        var current = axiom
        repeat(iterations) {
            val sb = StringBuilder()
            for (ch in current) {
                sb.append(rules[ch] ?: ch.toString())
                if (sb.length > maxLength) break
            }
            current = sb.toString()
            if (current.length > maxLength) {
                current = current.substring(0, maxLength)
                return current
            }
        }
        return current
    }

    data class TurtleResult(
        val segments: List<Pair<Vec2, Vec2>>,
        val bounds: Rect2?,
    )

    /**
     * Turtle: F draw, f move, + - turn, [ ] push/pop, | reverse.
     * Segment length shrinks by [lengthScale] per bracket depth.
     */
    fun turtle(
        expanded: String,
        start: Vec2,
        stepLength: Double,
        startAngle: Double = -PI / 2.0,
        lengthScale: Double = 0.82,
    ): TurtleResult {
        val segments = ArrayList<Pair<Vec2, Vec2>>()

        data class State(
            val pos: Vec2,
            val angle: Double,
            val depth: Int,
        )
        val stack = ArrayList<State>()
        var pos = start
        var angle = startAngle
        var depth = 0
        val angleRad = angleDegrees * PI / 180.0
        for (ch in expanded) {
            when (ch) {
                'F', 'G' -> {
                    val length = stepLength * lengthScale.pow(depth.toDouble())
                    val next = pos + Vec2.fromPolar(angle, length)
                    segments.add(pos to next)
                    pos = next
                }
                'f' -> {
                    val length = stepLength * lengthScale.pow(depth.toDouble())
                    pos += Vec2.fromPolar(angle, length)
                }
                '+' -> angle += angleRad
                '-' -> angle -= angleRad
                '|' -> angle += PI
                '[' -> {
                    stack.add(State(pos, angle, depth))
                    depth++
                }
                ']' -> {
                    if (stack.isNotEmpty()) {
                        val state = stack.removeAt(stack.size - 1)
                        pos = state.pos
                        angle = state.angle
                        depth = state.depth
                    }
                }
            }
        }
        val bounds = PathMath.bounds(segments.flatMap { listOf(it.first, it.second) })
        return TurtleResult(segments, bounds)
    }

    /** Fits the turtle drawing into [box] and draws prefix by [phase]. */
    fun frameAt(
        box: Rect2,
        iterations: Int,
        phase: Double,
        t: Double,
        color: Rgba = Rgba.fromHex("#06D6A0"),
        trunkColor: Rgba = Rgba.fromHex("#8B5E34"),
    ): MotionFrame {
        val expanded = expand(iterations)
        val raw = turtle(expanded, Vec2.ZERO, 10.0)
        val bounds = raw.bounds ?: return MotionFrame(t, emptyList(), "l-system")
        val scale =
            min(
                box.width / max(1.0, bounds.width),
                box.height / max(1.0, bounds.height),
            ) * 0.94

        fun map(p: Vec2): Vec2 =
            Vec2(
                box.center.x + (p.x - bounds.center.x) * scale,
                box.center.y + (p.y - bounds.center.y) * scale,
            )
        val b = FrameBuilder()
        val visibleCount = (raw.segments.size * clamp01(phase)).toInt()
        raw.segments.take(visibleCount).forEachIndexed { i, (a, bb) ->
            val depthFrac = i.toDouble() / max(1, raw.segments.size)
            val segmentColor = trunkColor.lerpTo(color, clamp01(depthFrac * 1.4))
            val width = max(0.8, 3.4 * (1.0 - depthFrac * 0.75))
            b.line(map(a), map(bb), Paint(segmentColor, width, filled = false))
        }
        return b.build(t, "l-system")
    }

    companion object {
        val PLANT =
            LSystem(
                axiom = "X",
                rules = mapOf('X' to "F+[[X]-X]-F[-FX]+X", 'F' to "FF"),
                angleDegrees = 25.0,
            )
        val TREE =
            LSystem(
                axiom = "F",
                rules = mapOf('F' to "FF+[+F-F-F]-[-F+F+F]"),
                angleDegrees = 22.5,
            )
        val KOCH =
            LSystem(
                axiom = "F",
                rules = mapOf('F' to "F+F-F-F+F"),
                angleDegrees = 90.0,
            )
        val SIERPINSKI =
            LSystem(
                axiom = "F-G-G",
                rules = mapOf('F' to "F-G+F+G-F", 'G' to "GG"),
                angleDegrees = 120.0,
            )
        val DRAGON =
            LSystem(
                axiom = "FX",
                rules = mapOf('X' to "X+YF+", 'Y' to "-FX-Y"),
                angleDegrees = 90.0,
            )
        val FERN =
            LSystem(
                axiom = "F",
                rules = mapOf('F' to "F[+F]F[-F]F"),
                angleDegrees = 25.7,
            )
    }
}

/**
 * Image-to-geometry: grayscale grid in (0 black .. 1 white), stipple
 * points / contours / halftone out. The backend supplies pixels; this
 * package never decodes image files.
 */
class GrayscaleGrid(
    val width: Int,
    val height: Int,
    private val values: DoubleArray,
) {
    init {
        require(values.size == width * height) { "grid size mismatch" }
    }

    operator fun get(
        x: Int,
        y: Int,
    ): Double {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        return values[cy * width + cx]
    }

    fun sampleBilinear(
        u: Double,
        v: Double,
    ): Double {
        val x = clamp01(u) * (width - 1)
        val y = clamp01(v) * (height - 1)
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val top = lerp(get(x0, y0), get(x0 + 1, y0), fx)
        val bottom = lerp(get(x0, y0 + 1), get(x0 + 1, y0 + 1), fx)
        return lerp(top, bottom, fy)
    }

    /** Darkness 0..1 (ink amount) at normalized coords. */
    fun darknessAt(
        u: Double,
        v: Double,
    ): Double = 1.0 - clamp01(sampleBilinear(u, v))

    fun downsample(factor: Int): GrayscaleGrid {
        require(factor >= 1) { "factor >= 1" }
        val newW = max(1, width / factor)
        val newH = max(1, height / factor)
        val out = DoubleArray(newW * newH)
        for (y in 0 until newH) {
            for (x in 0 until newW) {
                var sum = 0.0
                var count = 0
                for (dy in 0 until factor) {
                    for (dx in 0 until factor) {
                        sum += get(x * factor + dx, y * factor + dy)
                        count++
                    }
                }
                out[y * newW + x] = sum / count
            }
        }
        return GrayscaleGrid(newW, newH, out)
    }

    companion object {
        fun fromFunction(
            width: Int,
            height: Int,
            f: (Double, Double) -> Double,
        ): GrayscaleGrid {
            val values =
                DoubleArray(width * height) { i ->
                    val x = i % width
                    val y = i / width
                    clamp01(f(x.toDouble() / max(1, width - 1), y.toDouble() / max(1, height - 1)))
                }
            return GrayscaleGrid(width, height, values)
        }

        /** Synthetic test image: radial gradient + shapes (no assets needed). */
        fun demoPortrait(
            width: Int = 96,
            height: Int = 128,
        ): GrayscaleGrid =
            fromFunction(width, height) { u, v ->
                val dx = u - 0.5
                val dy = v - 0.42
                val head = sqrt(dx * dx + dy * dy * 1.25)
                var value = 0.92
                if (head < 0.21) value = 0.42
                if (head < 0.21 && v < 0.30) value = 0.16 // hair
                val eyeL = sqrt((u - 0.43).pow(2) + (v - 0.42).pow(2))
                val eyeR = sqrt((u - 0.57).pow(2) + (v - 0.42).pow(2))
                if (eyeL < 0.022 || eyeR < 0.022) value = 0.05
                if (v > 0.68 && abs(u - 0.5) < 0.30 - (v - 0.68) * 0.35) value = 0.30
                value
            }
    }
}

object Stippling {
    /**
     * Weighted stipple: rejection sampling by darkness, then Lloyd
     * relaxation weighted toward dark areas (approximate centroidal).
     */
    fun stipple(
        grid: GrayscaleGrid,
        box: Rect2,
        count: Int,
        seed: Long = 17L,
        relaxIterations: Int = 3,
    ): List<Vec2> {
        val rng = Rng(seed)
        val points = ArrayList<Vec2>()
        var guard = 0
        while (points.size < count && guard < count * 60) {
            guard++
            val u = rng.nextDouble()
            val v = rng.nextDouble()
            val darkness = grid.darknessAt(u, v)
            if (rng.nextDouble() < darkness.pow(1.35)) {
                points.add(Vec2(box.left + u * box.width, box.top + v * box.height))
            }
        }
        var current: List<Vec2> = points
        repeat(relaxIterations) {
            current = weightedRelax(current, grid, box)
        }
        return current
    }

    private fun weightedRelax(
        points: List<Vec2>,
        grid: GrayscaleGrid,
        box: Rect2,
    ): List<Vec2> {
        if (points.isEmpty()) return points
        val cells = Voronoi.cells(points, box)
        return cells.map { cell ->
            if (cell.polygon.size < 3) return@map cell.site
            // Sample the cell on a coarse grid, centroid weighted by darkness.
            val bounds = PathMath.bounds(cell.polygon) ?: return@map cell.site
            var sumX = 0.0
            var sumY = 0.0
            var sumW = 0.0
            val steps = 7
            for (iy in 0 until steps) {
                for (ix in 0 until steps) {
                    val p =
                        Vec2(
                            bounds.left + bounds.width * (ix + 0.5) / steps,
                            bounds.top + bounds.height * (iy + 0.5) / steps,
                        )
                    if (!PathMath.pointInPolygon(p, cell.polygon)) continue
                    val u = (p.x - box.left) / box.width
                    val v = (p.y - box.top) / box.height
                    val w = 0.06 + grid.darknessAt(u, v)
                    sumX += p.x * w
                    sumY += p.y * w
                    sumW += w
                }
            }
            if (sumW < 1e-12) cell.site else Vec2(sumX / sumW, sumY / sumW)
        }
    }

    fun frameAt(
        grid: GrayscaleGrid,
        box: Rect2,
        t: Double,
        phase: Double,
        count: Int = 900,
        seed: Long = 17L,
        color: Rgba = Rgba.WHITE,
    ): MotionFrame {
        val points = stipple(grid, box, count, seed, relaxIterations = 2)
        val b = FrameBuilder()
        val visible = (points.size * clamp01(phase)).toInt()
        // Deterministic reveal order: darkest first.
        val ordered =
            points.sortedByDescending { p ->
                grid.darknessAt((p.x - box.left) / box.width, (p.y - box.top) / box.height)
            }
        ordered.take(visible).forEach { p ->
            val darkness =
                grid.darknessAt(
                    (p.x - box.left) / box.width,
                    (p.y - box.top) / box.height,
                )
            b.circle(p, 0.9 + darkness * 2.0, Paint(color.scaleAlpha(0.35 + darkness * 0.65)))
        }
        return b.build(t, "stipple")
    }
}

object ImageContours {
    /** Iso-contours of a grayscale grid at several thresholds. */
    fun contours(
        grid: GrayscaleGrid,
        box: Rect2,
        thresholds: List<Double> = listOf(0.25, 0.45, 0.65, 0.85),
    ): List<List<Vec2>> {
        val values =
            Array(grid.height) { y ->
                DoubleArray(grid.width) { x -> grid[x, y] }
            }
        val out = ArrayList<List<Vec2>>()
        for (threshold in thresholds) {
            val segments = MarchingSquares.contourSegmentsFromGrid(values, box, threshold)
            out.addAll(MarchingSquares.joinSegments(segments, epsilon = 1.2))
        }
        return out
    }

    fun frameAt(
        grid: GrayscaleGrid,
        box: Rect2,
        t: Double,
        phase: Double,
        color: Rgba = Rgba.fromHex("#4CC9F0"),
    ): MotionFrame {
        val b = FrameBuilder()
        val lines = contours(grid, box)
        lines.forEachIndexed { i, line ->
            val local = windowProgress(phase, i * 0.012, 0.75)
            if (local <= 0.0 || line.size < 2) return@forEachIndexed
            val visible = PathMath.prefix(line, Easing.OUT_CUBIC.apply(local))
            b.polyline(visible, Paint(color.scaleAlpha(0.85), 1.7, false))
        }
        return b.build(t, "image-contours")
    }

    /** Halftone dots sized by darkness on a rotated grid. */
    fun halftoneFrame(
        grid: GrayscaleGrid,
        box: Rect2,
        t: Double,
        phase: Double,
        spacing: Double = 13.0,
        color: Rgba = Rgba.WHITE,
    ): MotionFrame {
        val b = FrameBuilder()
        val angle = 0.26
        val diag = max(box.width, box.height) * 1.45
        var row = 0
        var v = -diag / 2.0
        while (v <= diag / 2.0) {
            var u = -diag / 2.0 + if (row % 2 == 0) 0.0 else spacing / 2.0
            while (u <= diag / 2.0) {
                val p = box.center + Vec2(u, v).rotate(angle)
                if (box.contains(p)) {
                    val darkness =
                        grid.darknessAt(
                            (p.x - box.left) / box.width,
                            (p.y - box.top) / box.height,
                        )
                    val reveal = clamp01(phase * 1.25 - darkness * 0.25)
                    val radius = spacing * 0.52 * darkness * reveal
                    if (radius > 0.35) {
                        b.circle(p, radius, Paint(color.scaleAlpha(0.92)))
                    }
                }
                u += spacing
            }
            v += spacing * 0.87
            row++
        }
        return b.build(t, "halftone-image")
    }
}

/**
 * Vectorization: trace a binary mask boundary (Moore neighborhood) into a
 * polygon, then simplify. Input mask is row-major booleans.
 */
object Vectorizer {
    fun traceBoundary(
        mask: BooleanArray,
        width: Int,
        height: Int,
        box: Rect2,
    ): List<Vec2> {
        require(mask.size == width * height) { "mask size" }

        fun at(
            x: Int,
            y: Int,
        ): Boolean = x in 0 until width && y in 0 until height && mask[y * width + x]
        // Find first foreground pixel scanning top-left.
        var startX = -1
        var startY = -1
        outer@ for (y in 0 until height) {
            for (x in 0 until width) {
                if (at(x, y)) {
                    startX = x
                    startY = y
                    break@outer
                }
            }
        }
        if (startX < 0) return emptyList()
        // Moore-Neighbor tracing with Jacob stopping criterion (simplified:
        // stop when back at start with same entry direction, or step cap).
        val dirs =
            listOf(
                1 to 0,
                1 to 1,
                0 to 1,
                -1 to 1,
                -1 to 0,
                -1 to -1,
                0 to -1,
                1 to -1,
            )
        val boundary = ArrayList<Vec2>()
        var x = startX
        var y = startY
        var dirIndex = 4 // came from west
        val maxSteps = width * height * 4
        var steps = 0
        do {
            boundary.add(
                Vec2(
                    box.left + (x + 0.5) / width * box.width,
                    box.top + (y + 0.5) / height * box.height,
                ),
            )
            var found = false
            for (k in 1..8) {
                val nextDir = (dirIndex + k) % 8
                val nx = x + dirs[nextDir].first
                val ny = y + dirs[nextDir].second
                if (at(nx, ny)) {
                    x = nx
                    y = ny
                    dirIndex = (nextDir + 4) % 8
                    found = true
                    break
                }
            }
            if (!found) break
            steps++
        } while (!(x == startX && y == startY) && steps < maxSteps)
        return boundary
    }

    fun vectorize(
        grid: GrayscaleGrid,
        box: Rect2,
        threshold: Double = 0.5,
        simplifyEpsilon: Double = 2.2,
    ): List<Vec2> {
        val mask =
            BooleanArray(grid.width * grid.height) { i ->
                grid[i % grid.width, i / grid.width] < threshold
            }
        val boundary = traceBoundary(mask, grid.width, grid.height, box)
        if (boundary.size < 4) return boundary
        val simplified = PathMath.simplify(boundary + boundary.first(), simplifyEpsilon)
        return PathMath.chaikin(simplified, 1, closed = true)
    }
}

/** Golden spiral + Fibonacci squares overlay (composition guide drawing). */
fun goldenSpiralFrame(
    box: Rect2,
    t: Double,
    phase: Double,
): MotionFrame {
    val b = FrameBuilder()
    val phi = (1.0 + sqrt(5.0)) / 2.0
    var rect = box
    val squares = ArrayList<Rect2>()
    var direction = 0
    repeat(7) {
        val side = min(rect.width, rect.height)
        val square =
            when (direction % 4) {
                0 -> Rect2(rect.left, rect.top, side, side)
                1 -> Rect2(rect.right - side, rect.top, side, side)
                2 -> Rect2(rect.right - side, rect.bottom - side, side, side)
                else -> Rect2(rect.left, rect.bottom - side, side, side)
            }
        squares.add(square)
        rect =
            when (direction % 4) {
                0 -> Rect2(rect.left + side, rect.top, rect.width - side, rect.height)
                1 -> Rect2(rect.left, rect.top + side, rect.width, rect.height - side)
                2 -> Rect2(rect.left, rect.top, rect.width - side, rect.height)
                else -> Rect2(rect.left, rect.top, rect.width, rect.height - side)
            }
        direction++
    }
    squares.forEachIndexed { i, square ->
        val local = windowProgress(phase, i * 0.07, 0.5)
        if (local <= 0.0) return@forEachIndexed
        b.polyline(
            square.corners(),
            Paint(Rgba(1.0, 1.0, 1.0, 0.28 * local), 1.2, false),
            closed = true,
        )
    }
    // Logarithmic spiral through the squares.
    val center = box.center + Vec2(box.width * 0.08, -box.height * 0.05)
    val spiralPoints =
        (0..300).map { i ->
            val theta = i / 300.0 * PI * 4.6
            val radius = 4.0 * phi.pow(theta / (PI / 2.0)) * 0.62
            center + Vec2.fromPolar(theta + 2.4, radius)
        }
    val visible = PathMath.prefix(spiralPoints, clamp01(phase))
    b.polyline(visible, Paint(Rgba.fromHex("#FFC300"), 2.6, false))
    if (visible.isNotEmpty()) b.circle(visible.last(), 4.0, Paint(Rgba.WHITE))
    return b.build(t, "golden-spiral")
}

/** Spirograph-meets-fourier style morph: superformula parameter animation. */
fun superformulaMorphFrame(
    center: Vec2,
    size: Double,
    t: Double,
    color: Rgba = Rgba.fromHex("#F72585"),
): MotionFrame {
    val b = FrameBuilder()
    val m = 3.0 + (sin(t * 0.31) * 0.5 + 0.5) * 7.0
    val params =
        SuperformulaParams(
            m = m,
            n1 = 0.45 + 0.4 * (0.5 + 0.5 * sin(t * 0.47 + 1.0)),
            n2 = 0.8 + 0.9 * (0.5 + 0.5 * cos(t * 0.39)),
            n3 = 0.8 + 0.9 * (0.5 + 0.5 * sin(t * 0.53 + 2.0)),
        )
    val points = params.points(center, size, 360)
    val ramp = ColorRamp.heat()
    val segments = 72
    for (i in 0 until segments) {
        val from = PathMath.pointAt(points, PathMath.length(points, true) * i / segments, true)
        val to = PathMath.pointAt(points, PathMath.length(points, true) * (i + 1) / segments, true)
        b.line(from, to, Paint(ramp.colorAt(i.toDouble() / segments), 2.6, false))
    }
    b.polygon(points, Paint(color.scaleAlpha(0.10)))
    return b.build(t, "superformula")
}
