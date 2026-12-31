package com.rotalex.videostudio.core.engine.masks

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 2D point in canvas coordinates (pixels, y down). */
data class Point2(
    val x: Double,
    val y: Double,
) {
    /** Vector sum. */
    operator fun plus(other: Point2): Point2 = Point2(x + other.x, y + other.y)

    /** Vector difference. */
    operator fun minus(other: Point2): Point2 = Point2(x - other.x, y - other.y)

    /** Scalar scale. */
    operator fun times(scale: Double): Point2 = Point2(x * scale, y * scale)

    /** Euclidean length. */
    val length: Double get() = sqrt(x * x + y * y)

    /** Distance to [other]. */
    fun distanceTo(other: Point2): Double = (this - other).length

    /** Dot product. */
    fun dot(other: Point2): Double = x * other.x + y * other.y

    /** Z of the cross product (signed area scale). */
    fun cross(other: Point2): Double = x * other.y - y * other.x

    /** Unit vector, or zero vector when length is zero. */
    fun normalized(): Point2 {
        val len = length
        return if (len == 0.0) Point2(0.0, 0.0) else Point2(x / len, y / len)
    }

    /** Linear interpolation toward [other]. */
    fun lerp(
        other: Point2,
        t: Double,
    ): Point2 = Point2(x + (other.x - x) * t, y + (other.y - y) * t)

    /** Rotation around [center] by [degrees] (clockwise in y-down space). */
    fun rotatedAround(
        center: Point2,
        degrees: Double,
    ): Point2 {
        val rad = Math.toRadians(degrees)
        val dx = x - center.x
        val dy = y - center.y
        return Point2(
            center.x + dx * cos(rad) - dy * sin(rad),
            center.y + dx * sin(rad) + dy * cos(rad),
        )
    }

    companion object {
        /** Origin. */
        val ZERO: Point2 = Point2(0.0, 0.0)
    }
}

/** Axis-aligned rectangle. */
data class Rect2(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    init {
        require(right >= left && bottom >= top) { "inverted rectangle" }
    }

    /** Width. */
    val width: Double get() = right - left

    /** Height. */
    val height: Double get() = bottom - top

    /** Area. */
    val area: Double get() = width * height

    /** Center point. */
    val center: Point2 get() = Point2((left + right) / 2, (top + bottom) / 2)

    /** True when [point] is inside (inclusive). */
    fun contains(point: Point2): Boolean = point.x in left..right && point.y in top..bottom

    /** Intersection, or null when disjoint. */
    fun intersect(other: Rect2): Rect2? {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return if (r >= l && b >= t) Rect2(l, t, r, b) else null
    }

    /** Smallest rectangle covering both. */
    fun union(other: Rect2): Rect2 = Rect2(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

    /** This rectangle grown by [pad] on all sides. */
    fun inflated(pad: Double): Rect2 = Rect2(left - pad, top - pad, right + pad, bottom + pad)
}

/**
 * A mask shape defined by a signed distance function: negative inside,
 * zero on the edge, positive outside, in pixels. SDF masks feather,
 * expand/contract and combine analytically, which is why the engine
 * prefers them over rasterised paths wherever a shape allows it.
 */
sealed interface MaskShape {
    /** Signed distance from [point] to the shape edge, in pixels. */
    fun signedDistance(point: Point2): Double

    /** Conservative bounding box. */
    fun bounds(): Rect2

    /** Hard-edged coverage: 1 inside, 0 outside. */
    fun coverage(point: Point2): Double = if (signedDistance(point) <= 0.0) 1.0 else 0.0
}

/** Circle mask. */
data class CircleMask(
    val center: Point2,
    val radius: Double,
) : MaskShape {
    init {
        require(radius >= 0.0) { "radius must be >= 0" }
    }

    override fun signedDistance(point: Point2): Double = point.distanceTo(center) - radius

    override fun bounds(): Rect2 = Rect2(center.x - radius, center.y - radius, center.x + radius, center.y + radius)
}

/** Ellipse mask (approximate SDF, exact on the axes). */
data class EllipseMask(
    val center: Point2,
    val radiusX: Double,
    val radiusY: Double,
) : MaskShape {
    init {
        require(radiusX > 0 && radiusY > 0) { "radii must be positive" }
    }

    override fun signedDistance(point: Point2): Double {
        val px = abs(point.x - center.x)
        val py = abs(point.y - center.y)
        // Standard ellipse SDF approximation (iq).
        val k0 = sqrt((px / radiusX) * (px / radiusX) + (py / radiusY) * (py / radiusY))
        val k1 =
            sqrt(
                (px / (radiusX * radiusX)) * (px / (radiusX * radiusX)) +
                    (py / (radiusY * radiusY)) * (py / (radiusY * radiusY)),
            )
        return if (k1 == 0.0) -min(radiusX, radiusY) else k0 * (k0 - 1.0) / k1
    }

    override fun bounds(): Rect2 = Rect2(center.x - radiusX, center.y - radiusY, center.x + radiusX, center.y + radiusY)
}

/** Rounded-rectangle mask, optionally rotated. */
data class RoundedRectMask(
    val rect: Rect2,
    val cornerRadius: Double,
    val rotationDeg: Double = 0.0,
) : MaskShape {
    init {
        require(cornerRadius >= 0.0) { "cornerRadius must be >= 0" }
    }

    override fun signedDistance(point: Point2): Double {
        val local = if (rotationDeg == 0.0) point else point.rotatedAround(rect.center, -rotationDeg)
        val halfW = rect.width / 2
        val halfH = rect.height / 2
        val r = min(cornerRadius, min(halfW, halfH))
        val qx = abs(local.x - rect.center.x) - (halfW - r)
        val qy = abs(local.y - rect.center.y) - (halfH - r)
        val outside = sqrt(max(qx, 0.0) * max(qx, 0.0) + max(qy, 0.0) * max(qy, 0.0))
        val inside = min(max(qx, qy), 0.0)
        return outside + inside - r
    }

    override fun bounds(): Rect2 {
        if (rotationDeg == 0.0) return rect
        val corners =
            listOf(
                Point2(rect.left, rect.top),
                Point2(rect.right, rect.top),
                Point2(rect.right, rect.bottom),
                Point2(rect.left, rect.bottom),
            ).map { it.rotatedAround(rect.center, rotationDeg) }
        return Rect2(
            corners.minOf { it.x },
            corners.minOf { it.y },
            corners.maxOf { it.x },
            corners.maxOf { it.y },
        )
    }
}

/** Polygon mask (simple polygon, either winding). Exact SDF. */
class PolygonMask(
    val vertices: List<Point2>,
) : MaskShape {
    init {
        require(vertices.size >= 3) { "polygon needs at least 3 vertices" }
    }

    override fun signedDistance(point: Point2): Double {
        var minDistSq = Double.POSITIVE_INFINITY
        var inside = false
        var j = vertices.lastIndex
        for (i in vertices.indices) {
            val a = vertices[i]
            val b = vertices[j]
            minDistSq = min(minDistSq, distanceToSegmentSq(point, a, b))
            // Ray casting for the sign.
            if ((a.y > point.y) != (b.y > point.y)) {
                val xCross = a.x + (point.y - a.y) / (b.y - a.y) * (b.x - a.x)
                if (point.x < xCross) inside = !inside
            }
            j = i
        }
        val dist = sqrt(minDistSq)
        return if (inside) -dist else dist
    }

    override fun bounds(): Rect2 =
        Rect2(
            vertices.minOf { it.x },
            vertices.minOf { it.y },
            vertices.maxOf { it.x },
            vertices.maxOf { it.y },
        )

    /** Signed area; sign reveals winding (positive = clockwise in y-down). */
    fun signedArea(): Double {
        var sum = 0.0
        for (i in vertices.indices) {
            val a = vertices[i]
            val b = vertices[(i + 1) % vertices.size]
            sum += a.x * b.y - b.x * a.y
        }
        return sum / 2.0
    }

    /** Area (absolute). */
    fun area(): Double = abs(signedArea())

    /** Centroid of the polygon area. */
    fun centroid(): Point2 {
        var cx = 0.0
        var cy = 0.0
        var crossSum = 0.0
        for (i in vertices.indices) {
            val a = vertices[i]
            val b = vertices[(i + 1) % vertices.size]
            val cross = a.x * b.y - b.x * a.y
            crossSum += cross
            cx += (a.x + b.x) * cross
            cy += (a.y + b.y) * cross
        }
        val area2 = crossSum
        if (area2 == 0.0) return vertices.first()
        return Point2(cx / (3.0 * area2), cy / (3.0 * area2))
    }

    companion object {
        /** Squared distance from [p] to segment [a]-[b]. */
        fun distanceToSegmentSq(
            p: Point2,
            a: Point2,
            b: Point2,
        ): Double {
            val ab = b - a
            val lengthSq = ab.dot(ab)
            val t = if (lengthSq == 0.0) 0.0 else ((p - a).dot(ab) / lengthSq).coerceIn(0.0, 1.0)
            val closest = a + ab * t
            val d = p - closest
            return d.dot(d)
        }
    }
}

/** How multiple masks combine (CSG over signed distance fields). */
enum class MaskCombine { ADD, SUBTRACT, INTERSECT, XOR }

/** A mask shape with combine mode, opacity, feather and expansion applied. */
data class MaskLayer(
    val shape: MaskShape,
    val combine: MaskCombine = MaskCombine.ADD,
    val opacity: Double = 1.0,
    val featherPx: Double = 0.0,
    val expansionPx: Double = 0.0,
    val inverted: Boolean = false,
) {
    init {
        require(opacity in 0.0..1.0) { "opacity must be in 0..1" }
        require(featherPx >= 0.0) { "feather must be >= 0" }
    }

    /** Feathered coverage of this layer alone at [point], 0..1. */
    fun coverage(point: Point2): Double {
        val distance = shape.signedDistance(point) - expansionPx
        val base = Feather.coverageFromDistance(distance, featherPx)
        val oriented = if (inverted) 1.0 - base else base
        return oriented * opacity
    }
}

/**
 * Evaluates stacks of [MaskLayer]s. Combine modes operate on coverage:
 * ADD = union (max), SUBTRACT = cut out, INTERSECT = keep overlap,
 * XOR = symmetric difference. Order matters, exactly as in editors.
 */
object MaskStack {
    /** Combined coverage of [layers] at [point]. Empty stack = 0. */
    fun coverage(
        layers: List<MaskLayer>,
        point: Point2,
    ): Double {
        var result = 0.0
        var started = false
        for (layer in layers) {
            val value = layer.coverage(point)
            result =
                if (!started) {
                    started = true
                    // A leading SUBTRACT/INTERSECT starts from full coverage.
                    when (layer.combine) {
                        MaskCombine.ADD, MaskCombine.XOR -> value
                        MaskCombine.SUBTRACT -> 1.0 - value
                        MaskCombine.INTERSECT -> value
                    }
                } else {
                    when (layer.combine) {
                        MaskCombine.ADD -> max(result, value)
                        MaskCombine.SUBTRACT -> result * (1.0 - value)
                        MaskCombine.INTERSECT -> min(result, value)
                        MaskCombine.XOR -> result + value - 2.0 * result * value
                    }
                }
        }
        return result.coerceIn(0.0, 1.0)
    }

    /** Rasterises the stack into a row-major FloatArray matte. */
    fun rasterize(
        layers: List<MaskLayer>,
        width: Int,
        height: Int,
    ): FloatArray {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        val out = FloatArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                out[y * width + x] = coverage(layers, Point2(x + 0.5, y + 0.5)).toFloat()
            }
        }
        return out
    }

    /** Angle of [point] around [center] in degrees, -180..180. */
    fun angleDeg(
        center: Point2,
        point: Point2,
    ): Double = Math.toDegrees(atan2(point.y - center.y, point.x - center.x))
}
