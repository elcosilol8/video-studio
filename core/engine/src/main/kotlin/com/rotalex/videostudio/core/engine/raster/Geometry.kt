package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Immutable 2D point/vector in user (scene) coordinates, y growing downward. */
data class Vec2(
    val x: Double,
    val y: Double,
) {
    operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)

    operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)

    operator fun times(scale: Double): Vec2 = Vec2(x * scale, y * scale)

    operator fun div(scale: Double): Vec2 {
        require(scale != 0.0) { "division by zero" }
        return Vec2(x / scale, y / scale)
    }

    operator fun unaryMinus(): Vec2 = Vec2(-x, -y)

    /** Dot product. */
    fun dot(other: Vec2): Double = x * other.x + y * other.y

    /** Z component of the 3D cross product; positive when [other] is clockwise from this. */
    fun cross(other: Vec2): Double = x * other.y - y * other.x

    /** Euclidean length. */
    fun length(): Double = hypot(x, y)

    /** Squared length, avoiding the square root for comparisons. */
    fun lengthSquared(): Double = x * x + y * y

    /** Unit vector in the same direction; the zero vector normalizes to itself. */
    fun normalized(): Vec2 {
        val len = length()
        return if (len == 0.0) ZERO else Vec2(x / len, y / len)
    }

    /** Distance to [other]. */
    fun distanceTo(other: Vec2): Double = (this - other).length()

    /** Linear interpolation toward [other]; [t] is not clamped. */
    fun lerp(
        other: Vec2,
        t: Double,
    ): Vec2 = Vec2(x + (other.x - x) * t, y + (other.y - y) * t)

    /** This vector rotated by [radians] clockwise (screen coordinates, y down). */
    fun rotate(radians: Double): Vec2 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    /** Perpendicular vector, 90 degrees clockwise. */
    fun perpendicular(): Vec2 = Vec2(-y, x)

    /** Angle of this vector in radians, atan2 convention. */
    fun angle(): Double = atan2(y, x)

    /** Component-wise minimum. */
    fun min(other: Vec2): Vec2 = Vec2(min(x, other.x), min(y, other.y))

    /** Component-wise maximum. */
    fun max(other: Vec2): Vec2 = Vec2(max(x, other.x), max(y, other.y))

    /** True when both components are finite. */
    fun isFinite(): Boolean = x.isFinite() && y.isFinite()

    companion object {
        val ZERO = Vec2(0.0, 0.0)
        val ONE = Vec2(1.0, 1.0)

        /** Unit vector at [radians]. */
        fun fromAngle(radians: Double): Vec2 = Vec2(cos(radians), sin(radians))
    }
}

/** Width/height pair. */
data class Size2(
    val width: Double,
    val height: Double,
) {
    init {
        require(width >= 0.0 && height >= 0.0) { "negative size: $width x $height" }
    }

    /** Area in square units. */
    fun area(): Double = width * height

    /** width / height, or 0 for a zero height. */
    fun aspectRatio(): Double = if (height == 0.0) 0.0 else width / height

    /** True when either dimension is zero. */
    fun isEmpty(): Boolean = width == 0.0 || height == 0.0

    /** Uniform scale that fits this size inside [bounds] without cropping. */
    fun fitScale(bounds: Size2): Double {
        if (isEmpty()) return 0.0
        return min(bounds.width / width, bounds.height / height)
    }

    /** Uniform scale that covers [bounds], cropping the overflow. */
    fun fillScale(bounds: Size2): Double {
        if (isEmpty()) return 0.0
        return max(bounds.width / width, bounds.height / height)
    }

    /** This size scaled so it fits inside [bounds]. */
    fun fittedInto(bounds: Size2): Size2 {
        val s = fitScale(bounds)
        return Size2(width * s, height * s)
    }

    /** This size scaled so it covers [bounds]. */
    fun filledInto(bounds: Size2): Size2 {
        val s = fillScale(bounds)
        return Size2(width * s, height * s)
    }

    /** Scaled copy. */
    fun scaled(factor: Double): Size2 = Size2(width * factor, height * factor)
}

/** Edge insets, e.g. padding inside a card. */
data class Insets(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    /** Total horizontal inset. */
    fun horizontal(): Double = left + right

    /** Total vertical inset. */
    fun vertical(): Double = top + bottom

    companion object {
        val ZERO = Insets(0.0, 0.0, 0.0, 0.0)

        /** Same inset on every side. */
        fun all(value: Double): Insets = Insets(value, value, value, value)

        /** Symmetric insets. */
        fun symmetric(
            horizontal: Double,
            vertical: Double,
        ): Insets = Insets(horizontal, vertical, horizontal, vertical)
    }
}

/** Axis-aligned rectangle; [left]/[top] inclusive, [right]/[bottom] exclusive for pixels. */
data class Rect(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    /** Width; negative only for deliberately inverted rects. */
    val width: Double get() = right - left

    /** Height. */
    val height: Double get() = bottom - top

    /** True when width or height is not positive. */
    fun isEmpty(): Boolean = width <= 0.0 || height <= 0.0

    /** Area, 0 when empty. */
    fun area(): Double = if (isEmpty()) 0.0 else width * height

    /** Center point. */
    fun center(): Vec2 = Vec2((left + right) / 2.0, (top + bottom) / 2.0)

    /** Size of this rect. */
    fun size(): Size2 = Size2(max(0.0, width), max(0.0, height))

    /** True when [point] is inside, edges inclusive. */
    fun contains(point: Vec2): Boolean = point.x >= left && point.x <= right && point.y >= top && point.y <= bottom

    /** True when [other] is fully inside this rect. */
    fun contains(other: Rect): Boolean = other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

    /** True when the interiors overlap with positive area. */
    fun intersects(other: Rect): Boolean = other.left < right && other.right > left && other.top < bottom && other.bottom > top

    /** Smallest rect containing both; empty rects are identity elements. */
    fun union(other: Rect): Rect {
        if (isEmpty()) return other
        if (other.isEmpty()) return this
        return Rect(
            min(left, other.left),
            min(top, other.top),
            max(right, other.right),
            max(bottom, other.bottom),
        )
    }

    /** Overlap of both rects, [EMPTY] when disjoint. */
    fun intersection(other: Rect): Rect {
        val r =
            Rect(
                max(left, other.left),
                max(top, other.top),
                min(right, other.right),
                min(bottom, other.bottom),
            )
        return if (r.isEmpty()) EMPTY else r
    }

    /** Grown (or shrunk, for negative [amount]) on every side. */
    fun inflate(amount: Double): Rect = Rect(left - amount, top - amount, right + amount, bottom + amount)

    /** Grown by per-side [insets]. */
    fun inflate(insets: Insets): Rect =
        Rect(
            left - insets.left,
            top - insets.top,
            right + insets.right,
            bottom + insets.bottom,
        )

    /** Shrunk by [insets]; may become empty. */
    fun deflate(insets: Insets): Rect =
        Rect(
            left + insets.left,
            top + insets.top,
            right - insets.right,
            bottom - insets.bottom,
        )

    /** Moved by ([dx], [dy]). */
    fun offset(
        dx: Double,
        dy: Double,
    ): Rect = Rect(left + dx, top + dy, right + dx, bottom + dy)

    /** Moved by [delta]. */
    fun offset(delta: Vec2): Rect = offset(delta.x, delta.y)

    /** Corners in clockwise order starting top-left. */
    fun corners(): List<Vec2> =
        listOf(
            Vec2(left, top),
            Vec2(right, top),
            Vec2(right, bottom),
            Vec2(left, bottom),
        )

    /** Closest point of this rect to [point] (the point itself when inside). */
    fun clampPoint(point: Vec2): Vec2 =
        Vec2(
            point.x.coerceIn(min(left, right), max(left, right)),
            point.y.coerceIn(min(top, bottom), max(top, bottom)),
        )

    /** Rect with edges rounded outward to whole pixels, for dirty-region work. */
    fun roundedOut(): Rect =
        Rect(
            kotlin.math.floor(left),
            kotlin.math.floor(top),
            kotlin.math.ceil(right),
            kotlin.math.ceil(bottom),
        )

    /** Linear interpolation of every edge. */
    fun lerp(
        other: Rect,
        t: Double,
    ): Rect =
        Rect(
            left + (other.left - left) * t,
            top + (other.top - top) * t,
            right + (other.right - right) * t,
            bottom + (other.bottom - bottom) * t,
        )

    companion object {
        val EMPTY = Rect(0.0, 0.0, 0.0, 0.0)

        /** Rect from origin and size. */
        fun fromSize(
            origin: Vec2,
            size: Size2,
        ): Rect = Rect(origin.x, origin.y, origin.x + size.width, origin.y + size.height)

        /** Rect centered at [center] with [size]. */
        fun centered(
            center: Vec2,
            size: Size2,
        ): Rect =
            Rect(
                center.x - size.width / 2.0,
                center.y - size.height / 2.0,
                center.x + size.width / 2.0,
                center.y + size.height / 2.0,
            )

        /** Bounding rect of [points], [EMPTY] for an empty list. */
        fun bounding(points: List<Vec2>): Rect {
            if (points.isEmpty()) return EMPTY
            var l = points[0].x
            var t = points[0].y
            var r = points[0].x
            var b = points[0].y
            for (p in points) {
                l = min(l, p.x)
                t = min(t, p.y)
                r = max(r, p.x)
                b = max(b, p.y)
            }
            return Rect(l, t, r, b)
        }

        /** Union of [rects], [EMPTY] for an empty list. */
        fun unionAll(rects: List<Rect>): Rect = rects.fold(EMPTY) { acc, r -> acc.union(r) }
    }
}

/**
 * 2D affine transform: x' = a*x + c*y + e, y' = b*x + d*y + f.
 * Composition `t1 * t2` applies [t2] first, then [t1] (column-vector convention).
 */
data class Transform(
    val a: Double,
    val b: Double,
    val c: Double,
    val d: Double,
    val e: Double,
    val f: Double,
) {
    /** Maps a point. */
    fun map(point: Vec2): Vec2 =
        Vec2(
            a * point.x + c * point.y + e,
            b * point.x + d * point.y + f,
        )

    /** Maps a direction vector, ignoring translation. */
    fun mapVector(vector: Vec2): Vec2 =
        Vec2(
            a * vector.x + c * vector.y,
            b * vector.x + d * vector.y,
        )

    /** Axis-aligned bounds of the mapped rect (exact for affine maps). */
    fun mapRect(rect: Rect): Rect = Rect.bounding(rect.corners().map { map(it) })

    /** Composition: result applies [other] first, then this. */
    operator fun times(other: Transform): Transform =
        Transform(
            a = a * other.a + c * other.b,
            b = b * other.a + d * other.b,
            c = a * other.c + c * other.d,
            d = b * other.c + d * other.d,
            e = a * other.e + c * other.f + e,
            f = b * other.e + d * other.f + f,
        )

    /** Determinant of the linear part; 0 means non-invertible. */
    fun determinant(): Double = a * d - b * c

    /** Inverse transform, or null when singular (|det| below epsilon). */
    fun inverseOrNull(): Transform? {
        val det = determinant()
        if (abs(det) < 1e-12) return null
        val inv = 1.0 / det
        return Transform(
            a = d * inv,
            b = -b * inv,
            c = -c * inv,
            d = a * inv,
            e = (c * f - d * e) * inv,
            f = (b * e - a * f) * inv,
        )
    }

    /** Inverse transform; throws when singular. */
    fun inverse(): Transform = inverseOrNull() ?: throw IllegalStateException("singular transform: $this")

    /** True when this is (within epsilon) the identity. */
    fun isIdentity(epsilon: Double = 1e-9): Boolean =
        abs(a - 1.0) < epsilon &&
            abs(d - 1.0) < epsilon &&
            abs(b) < epsilon &&
            abs(c) < epsilon &&
            abs(e) < epsilon &&
            abs(f) < epsilon

    /** True when the linear part is a pure translation. */
    fun isTranslationOnly(epsilon: Double = 1e-9): Boolean =
        abs(a - 1.0) < epsilon &&
            abs(d - 1.0) < epsilon &&
            abs(b) < epsilon &&
            abs(c) < epsilon

    /** Translation component. */
    fun translation(): Vec2 = Vec2(e, f)

    /** Length of the mapped X axis; the horizontal scale for rotation-free transforms. */
    fun scaleX(): Double = hypot(a, b)

    /** Length of the mapped Y axis. */
    fun scaleY(): Double = hypot(c, d)

    /** Rotation of the mapped X axis in radians. */
    fun rotation(): Double = atan2(b, a)

    /** Mean absolute scale, used to convert stroke widths and tolerances. */
    fun averageScale(): Double = (scaleX() + scaleY()) / 2.0

    /** Component-wise interpolation; only meaningful for similar transforms. */
    fun lerp(
        other: Transform,
        t: Double,
    ): Transform =
        Transform(
            a + (other.a - a) * t,
            b + (other.b - b) * t,
            c + (other.c - c) * t,
            d + (other.d - d) * t,
            e + (other.e - e) * t,
            f + (other.f - f) * t,
        )

    /** This transform with translation replaced. */
    fun withTranslation(translation: Vec2): Transform = copy(e = translation.x, f = translation.y)

    companion object {
        val IDENTITY = Transform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        /** Translation by ([dx], [dy]). */
        fun translate(
            dx: Double,
            dy: Double,
        ): Transform = Transform(1.0, 0.0, 0.0, 1.0, dx, dy)

        /** Translation by [delta]. */
        fun translate(delta: Vec2): Transform = translate(delta.x, delta.y)

        /** Scale about the origin. */
        fun scale(
            sx: Double,
            sy: Double,
        ): Transform = Transform(sx, 0.0, 0.0, sy, 0.0, 0.0)

        /** Uniform scale about the origin. */
        fun scale(factor: Double): Transform = scale(factor, factor)

        /** Scale about [pivot]. */
        fun scaleAbout(
            factor: Double,
            pivot: Vec2,
        ): Transform = translate(pivot) * scale(factor) * translate(-pivot)

        /** Rotation about the origin, clockwise for positive angles (y down). */
        fun rotate(radians: Double): Transform {
            val c = cos(radians)
            val s = sin(radians)
            return Transform(c, s, -s, c, 0.0, 0.0)
        }

        /** Rotation about [pivot]. */
        fun rotateAbout(
            radians: Double,
            pivot: Vec2,
        ): Transform = translate(pivot) * rotate(radians) * translate(-pivot)

        /** Skew: x' = x + tanX*y, y' = tanY*x + y. */
        fun skew(
            tanX: Double,
            tanY: Double,
        ): Transform = Transform(1.0, tanY, tanX, 1.0, 0.0, 0.0)

        /**
         * TRS composition used by layers: translate(position) * rotate * scale,
         * with [anchor] as the local origin that lands on [position].
         */
        fun trs(
            position: Vec2,
            rotationRadians: Double,
            scale: Vec2,
            anchor: Vec2 = Vec2.ZERO,
        ): Transform =
            translate(position) * rotate(rotationRadians) *
                Transform.scale(scale.x, scale.y) * translate(-anchor)

        /** Transform mapping [src] rect onto [dst] rect (axis-aligned). */
        fun rectToRect(
            src: Rect,
            dst: Rect,
        ): Transform {
            require(!src.isEmpty()) { "empty source rect" }
            val sx = dst.width / src.width
            val sy = dst.height / src.height
            return Transform(
                sx,
                0.0,
                0.0,
                sy,
                dst.left - src.left * sx,
                dst.top - src.top * sy,
            )
        }
    }
}

/** Clamps [value] into [0, 1]. */
fun clamp01(value: Double): Double = value.coerceIn(0.0, 1.0)

/** Linear interpolation between [from] and [to]. */
fun lerpDouble(
    from: Double,
    to: Double,
    t: Double,
): Double = from + (to - from) * t

/** Smoothstep easing on [0, 1], clamped outside. */
fun smoothstep(t: Double): Double {
    val x = clamp01(t)
    return x * x * (3.0 - 2.0 * x)
}

/** Degrees to radians. */
fun degreesToRadians(degrees: Double): Double = degrees * kotlin.math.PI / 180.0

/** Radians to degrees. */
fun radiansToDegrees(radians: Double): Double = radians * 180.0 / kotlin.math.PI

/** Shortest signed angular difference from [from] to [to], in (-PI, PI]. */
fun angleDelta(
    from: Double,
    to: Double,
): Double {
    var diff = (to - from) % (2.0 * kotlin.math.PI)
    if (diff > kotlin.math.PI) diff -= 2.0 * kotlin.math.PI
    if (diff <= -kotlin.math.PI) diff += 2.0 * kotlin.math.PI
    return diff
}

/** Interpolates angles along the shortest arc. */
fun lerpAngle(
    from: Double,
    to: Double,
    t: Double,
): Double = from + angleDelta(from, to) * t

/** Distance from [point] to the segment [a]-[b]. */
fun distanceToSegment(
    point: Vec2,
    a: Vec2,
    b: Vec2,
): Double {
    val ab = b - a
    val lenSq = ab.lengthSquared()
    if (lenSq == 0.0) return point.distanceTo(a)
    val t = ((point - a).dot(ab) / lenSq).coerceIn(0.0, 1.0)
    return point.distanceTo(a + ab * t)
}

/** Signed area of a polygon; positive for clockwise winding in y-down coordinates. */
fun polygonSignedArea(points: List<Vec2>): Double {
    var sum = 0.0
    for (i in points.indices) {
        val p = points[i]
        val q = points[(i + 1) % points.size]
        sum += p.x * q.y - q.x * p.y
    }
    return sum / 2.0
}

/** Perimeter of a polyline; closes the loop when [closed]. */
fun polylineLength(
    points: List<Vec2>,
    closed: Boolean,
): Double {
    if (points.size < 2) return 0.0
    var total = 0.0
    for (i in 0 until points.size - 1) total += points[i].distanceTo(points[i + 1])
    if (closed) total += points.last().distanceTo(points.first())
    return total
}

/** Square root guarded against tiny negative values from floating point error. */
fun sqrtClamped(value: Double): Double = sqrt(max(0.0, value))
