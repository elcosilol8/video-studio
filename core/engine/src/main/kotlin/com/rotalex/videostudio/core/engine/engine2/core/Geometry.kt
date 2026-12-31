package com.rotalex.videostudio.core.engine.engine2.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 2D geometry for layout, masks and motion paths. Pure double math with
 * explicit epsilon handling; used by scene layout above the strict engine
 * but kept here because deterministic geometry is part of render identity.
 */

data class Vec2(
    val x: Double,
    val y: Double,
) {
    operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)

    operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)

    operator fun times(scale: Double): Vec2 = Vec2(x * scale, y * scale)

    operator fun div(scale: Double): Vec2 = Vec2(x / scale, y / scale)

    operator fun unaryMinus(): Vec2 = Vec2(-x, -y)

    fun dot(other: Vec2): Double = x * other.x + y * other.y

    fun cross(other: Vec2): Double = x * other.y - y * other.x

    fun length(): Double = sqrt(x * x + y * y)

    fun lengthSquared(): Double = x * x + y * y

    fun normalized(): Vec2 {
        val len = length()
        return if (len == 0.0) ZERO else this / len
    }

    fun distanceTo(other: Vec2): Double = (this - other).length()

    fun angle(): Double = atan2(y, x)

    fun rotated(radians: Double): Vec2 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    fun perpendicular(): Vec2 = Vec2(-y, x)

    fun lerp(
        other: Vec2,
        t: Double,
    ): Vec2 = this + (other - this) * t

    companion object {
        val ZERO = Vec2(0.0, 0.0)

        fun fromPolar(
            angleRadians: Double,
            length: Double,
        ): Vec2 = Vec2(cos(angleRadians) * length, sin(angleRadians) * length)
    }
}

data class Rect(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
) {
    init {
        require(width >= 0.0 && height >= 0.0)
    }

    val left: Double get() = x
    val top: Double get() = y
    val right: Double get() = x + width
    val bottom: Double get() = y + height
    val center: Vec2 get() = Vec2(x + width / 2, y + height / 2)
    val area: Double get() = width * height
    val aspect: Double get() = if (height == 0.0) 0.0 else width / height
    val isEmpty: Boolean get() = width == 0.0 || height == 0.0

    operator fun contains(point: Vec2): Boolean = point.x >= left && point.x < right && point.y >= top && point.y < bottom

    fun intersects(other: Rect): Boolean = left < other.right && other.left < right && top < other.bottom && other.top < bottom

    fun intersection(other: Rect): Rect? {
        val nx = max(left, other.left)
        val ny = max(top, other.top)
        val nr = min(right, other.right)
        val nb = min(bottom, other.bottom)
        return if (nr > nx && nb > ny) Rect(nx, ny, nr - nx, nb - ny) else null
    }

    fun union(other: Rect): Rect {
        val nx = min(left, other.left)
        val ny = min(top, other.top)
        val nr = max(right, other.right)
        val nb = max(bottom, other.bottom)
        return Rect(nx, ny, nr - nx, nb - ny)
    }

    fun inset(amount: Double): Rect = Rect(x + amount, y + amount, max(0.0, width - 2 * amount), max(0.0, height - 2 * amount))

    fun offset(
        dx: Double,
        dy: Double,
    ): Rect = Rect(x + dx, y + dy, width, height)

    /** Scale to fit inside [bounds] preserving aspect, centered. */
    fun fitInside(bounds: Rect): Rect {
        if (isEmpty || bounds.isEmpty) return bounds
        val scale = min(bounds.width / width, bounds.height / height)
        val w = width * scale
        val h = height * scale
        return Rect(bounds.x + (bounds.width - w) / 2, bounds.y + (bounds.height - h) / 2, w, h)
    }

    /** Scale to cover [bounds] preserving aspect, centered (crop). */
    fun cover(bounds: Rect): Rect {
        if (isEmpty || bounds.isEmpty) return bounds
        val scale = max(bounds.width / width, bounds.height / height)
        val w = width * scale
        val h = height * scale
        return Rect(bounds.x + (bounds.width - w) / 2, bounds.y + (bounds.height - h) / 2, w, h)
    }

    companion object {
        fun fromCorners(
            a: Vec2,
            b: Vec2,
        ): Rect =
            Rect(
                min(a.x, b.x),
                min(a.y, b.y),
                abs(a.x - b.x),
                abs(a.y - b.y),
            )

        fun centered(
            center: Vec2,
            width: Double,
            height: Double,
        ): Rect = Rect(center.x - width / 2, center.y - height / 2, width, height)
    }
}

/** 2D affine transform: [a b tx; c d ty]. */
data class Affine(
    val a: Double,
    val b: Double,
    val tx: Double,
    val c: Double,
    val d: Double,
    val ty: Double,
) {
    fun apply(point: Vec2): Vec2 =
        Vec2(
            a * point.x + b * point.y + tx,
            c * point.x + d * point.y + ty,
        )

    /** this ∘ other (other applied first). */
    operator fun times(other: Affine): Affine =
        Affine(
            a = a * other.a + b * other.c,
            b = a * other.b + b * other.d,
            tx = a * other.tx + b * other.ty + tx,
            c = c * other.a + d * other.c,
            d = c * other.b + d * other.d,
            ty = c * other.tx + d * other.ty + ty,
        )

    fun determinant(): Double = a * d - b * c

    fun inverse(): Affine? {
        val det = determinant()
        if (abs(det) < 1e-12) return null
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        return Affine(
            ia,
            ib,
            -(ia * tx + ib * ty),
            ic,
            id,
            -(ic * tx + id * ty),
        )
    }

    fun applyToRect(rect: Rect): Rect {
        val corners =
            listOf(
                apply(Vec2(rect.left, rect.top)),
                apply(Vec2(rect.right, rect.top)),
                apply(Vec2(rect.left, rect.bottom)),
                apply(Vec2(rect.right, rect.bottom)),
            )
        val minX = corners.minOf { it.x }
        val maxX = corners.maxOf { it.x }
        val minY = corners.minOf { it.y }
        val maxY = corners.maxOf { it.y }
        return Rect(minX, minY, maxX - minX, maxY - minY)
    }

    companion object {
        val IDENTITY = Affine(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)

        fun translation(
            dx: Double,
            dy: Double,
        ): Affine = Affine(1.0, 0.0, dx, 0.0, 1.0, dy)

        fun scaling(
            sx: Double,
            sy: Double,
        ): Affine = Affine(sx, 0.0, 0.0, 0.0, sy, 0.0)

        fun rotation(radians: Double): Affine {
            val cos = cos(radians)
            val sin = sin(radians)
            return Affine(cos, -sin, 0.0, sin, cos, 0.0)
        }

        fun rotationAbout(
            radians: Double,
            center: Vec2,
        ): Affine = translation(center.x, center.y) * rotation(radians) * translation(-center.x, -center.y)
    }
}

/** Cubic Bezier curve with arc-length parameterization. */
class CubicBezier(
    val p0: Vec2,
    val p1: Vec2,
    val p2: Vec2,
    val p3: Vec2,
) {
    fun pointAt(t: Double): Vec2 {
        val clamped = t.coerceIn(0.0, 1.0)
        val inv = 1 - clamped
        return p0 * (inv * inv * inv) + p1 * (3 * inv * inv * clamped) +
            p2 * (3 * inv * clamped * clamped) + p3 * (clamped * clamped * clamped)
    }

    fun derivativeAt(t: Double): Vec2 {
        val clamped = t.coerceIn(0.0, 1.0)
        val inv = 1 - clamped
        return (p1 - p0) * (3 * inv * inv) + (p2 - p1) * (6 * inv * clamped) +
            (p3 - p2) * (3 * clamped * clamped)
    }

    fun tangentAt(t: Double): Vec2 = derivativeAt(t).normalized()

    /** Arc length by Gauss-Legendre-ish fixed subdivision (deterministic). */
    fun length(segments: Int = 64): Double {
        require(segments >= 1)
        var total = 0.0
        var previous = pointAt(0.0)
        for (i in 1..segments) {
            val point = pointAt(i.toDouble() / segments)
            total += point.distanceTo(previous)
            previous = point
        }
        return total
    }

    /** Parameter t at a given arc-length fraction, by binary search. */
    fun tAtLengthFraction(
        fraction: Double,
        segments: Int = 64,
    ): Double {
        val target = length(segments) * fraction.coerceIn(0.0, 1.0)
        var lo = 0.0
        var hi = 1.0
        repeat(32) {
            val mid = (lo + hi) / 2
            // Length up to mid via subdivision proportional to mid.
            val partial = partialLength(mid, segments)
            if (partial < target) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    private fun partialLength(
        t: Double,
        segments: Int,
    ): Double {
        if (t <= 0.0) return 0.0
        var total = 0.0
        var previous = pointAt(0.0)
        for (i in 1..segments) {
            val point = pointAt(t * i / segments)
            total += point.distanceTo(previous)
            previous = point
        }
        return total
    }

    fun split(t: Double): Pair<CubicBezier, CubicBezier> {
        val clamped = t.coerceIn(0.0, 1.0)
        val a = p0.lerp(p1, clamped)
        val b = p1.lerp(p2, clamped)
        val c = p2.lerp(p3, clamped)
        val d = a.lerp(b, clamped)
        val e = b.lerp(c, clamped)
        val f = d.lerp(e, clamped)
        return CubicBezier(p0, a, d, f) to CubicBezier(f, e, c, p3)
    }

    fun bounds(): Rect {
        // Conservative: control-point hull (exact extrema need root solving;
        // hull is sufficient for culling).
        val xs = listOf(p0.x, p1.x, p2.x, p3.x)
        val ys = listOf(p0.y, p1.y, p2.y, p3.y)
        return Rect(xs.min(), ys.min(), xs.max() - xs.min(), ys.max() - ys.min())
    }
}

object Polygon {
    /** Signed area; positive for counter-clockwise winding. */
    fun signedArea(points: List<Vec2>): Double {
        var sum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x * b.y - b.x * a.y
        }
        return sum / 2.0
    }

    fun centroid(points: List<Vec2>): Vec2 {
        val area = signedArea(points)
        if (abs(area) < 1e-12) {
            return points.fold(Vec2.ZERO) { acc, p -> acc + p } / points.size.toDouble()
        }
        var cx = 0.0
        var cy = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            val cross = a.x * b.y - b.x * a.y
            cx += (a.x + b.x) * cross
            cy += (a.y + b.y) * cross
        }
        return Vec2(cx / (6 * area), cy / (6 * area))
    }

    fun contains(
        points: List<Vec2>,
        point: Vec2,
    ): Boolean {
        var inside = false
        var j = points.lastIndex
        for (i in points.indices) {
            val a = points[i]
            val b = points[j]
            if ((a.y > point.y) != (b.y > point.y)) {
                val xAtY = a.x + (point.y - a.y) / (b.y - a.y) * (b.x - a.x)
                if (point.x < xAtY) inside = !inside
            }
            j = i
        }
        return inside
    }

    fun bounds(points: List<Vec2>): Rect {
        require(points.isNotEmpty())
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        return Rect(minX, minY, maxX - minX, maxY - minY)
    }

    fun perimeter(points: List<Vec2>): Double {
        var total = 0.0
        for (i in points.indices) {
            total += points[i].distanceTo(points[(i + 1) % points.size])
        }
        return total
    }
}
