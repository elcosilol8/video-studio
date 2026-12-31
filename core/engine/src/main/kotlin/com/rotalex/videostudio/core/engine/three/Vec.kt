package com.rotalex.videostudio.core.engine.three

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Immutable 2D vector in double precision. The whole 3D layer works in
 * Double so frame evaluation is reproducible across chunk boundaries;
 * conversion to float happens only at rasterisation.
 */
public data class Vec2(
    public val x: Double,
    public val y: Double,
) {
    public operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)

    public operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)

    public operator fun times(scalar: Double): Vec2 = Vec2(x * scalar, y * scalar)

    public operator fun div(scalar: Double): Vec2 = Vec2(x / scalar, y / scalar)

    public operator fun unaryMinus(): Vec2 = Vec2(-x, -y)

    public fun dot(other: Vec2): Double = x * other.x + y * other.y

    /** Z component of the 3D cross product; sign gives turn direction. */
    public fun cross(other: Vec2): Double = x * other.y - y * other.x

    public fun lengthSquared(): Double = x * x + y * y

    public fun length(): Double = sqrt(lengthSquared())

    public fun normalized(): Vec2 {
        val len = length()
        return if (len < 1e-15) ZERO else this / len
    }

    public fun distanceTo(other: Vec2): Double = (this - other).length()

    public fun lerp(
        other: Vec2,
        t: Double,
    ): Vec2 = Vec2(x + (other.x - x) * t, y + (other.y - y) * t)

    /** Perpendicular rotated 90 degrees counter-clockwise. */
    public fun perpendicular(): Vec2 = Vec2(-y, x)

    public fun rotated(radians: Double): Vec2 {
        val c = kotlin.math.cos(radians)
        val s = kotlin.math.sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    public fun angle(): Double = kotlin.math.atan2(y, x)

    public fun angleTo(other: Vec2): Double = kotlin.math.atan2(cross(other), dot(other))

    public fun componentMin(other: Vec2): Vec2 = Vec2(min(x, other.x), min(y, other.y))

    public fun componentMax(other: Vec2): Vec2 = Vec2(max(x, other.x), max(y, other.y))

    public fun clamped(
        minimum: Vec2,
        maximum: Vec2,
    ): Vec2 =
        Vec2(
            x.coerceIn(minimum.x, maximum.x),
            y.coerceIn(minimum.y, maximum.y),
        )

    public fun isFinite(): Boolean = x.isFinite() && y.isFinite()

    public fun toVec3(z: Double = 0.0): Vec3 = Vec3(x, y, z)

    public companion object {
        public val ZERO: Vec2 = Vec2(0.0, 0.0)
        public val ONE: Vec2 = Vec2(1.0, 1.0)
        public val UNIT_X: Vec2 = Vec2(1.0, 0.0)
        public val UNIT_Y: Vec2 = Vec2(0.0, 1.0)
    }
}

public operator fun Double.times(vector: Vec2): Vec2 = vector * this

/** Immutable 3D vector; right-handed coordinates, Y up, camera looks down -Z. */
public data class Vec3(
    public val x: Double,
    public val y: Double,
    public val z: Double,
) {
    public operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)

    public operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)

    public operator fun times(scalar: Double): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)

    public operator fun div(scalar: Double): Vec3 = Vec3(x / scalar, y / scalar, z / scalar)

    public operator fun unaryMinus(): Vec3 = Vec3(-x, -y, -z)

    public operator fun get(index: Int): Double =
        when (index) {
            0 -> x
            1 -> y
            2 -> z
            else -> throw IndexOutOfBoundsException("Vec3 index $index")
        }

    /** Component-wise (Hadamard) product, used for colour modulation. */
    public fun componentTimes(other: Vec3): Vec3 = Vec3(x * other.x, y * other.y, z * other.z)

    public fun dot(other: Vec3): Double = x * other.x + y * other.y + z * other.z

    public fun cross(other: Vec3): Vec3 =
        Vec3(
            y * other.z - z * other.y,
            z * other.x - x * other.z,
            x * other.y - y * other.x,
        )

    public fun lengthSquared(): Double = x * x + y * y + z * z

    public fun length(): Double = sqrt(lengthSquared())

    public fun normalized(): Vec3 {
        val len = length()
        return if (len < 1e-15) ZERO else this / len
    }

    /** Normalises, returning [fallback] for near-zero vectors. */
    public fun normalizedOr(fallback: Vec3): Vec3 {
        val len = length()
        return if (len < 1e-15) fallback else this / len
    }

    public fun distanceTo(other: Vec3): Double = (this - other).length()

    public fun distanceSquaredTo(other: Vec3): Double = (this - other).lengthSquared()

    public fun lerp(
        other: Vec3,
        t: Double,
    ): Vec3 =
        Vec3(
            x + (other.x - x) * t,
            y + (other.y - y) * t,
            z + (other.z - z) * t,
        )

    /** Spherical interpolation between directions (magnitudes ignored). */
    public fun slerpDirection(
        other: Vec3,
        t: Double,
    ): Vec3 {
        val a = normalized()
        val b = other.normalized()
        val cosAngle = a.dot(b).coerceIn(-1.0, 1.0)
        if (cosAngle > 0.9995) return a.lerp(b, t).normalized()
        val angle = acos(cosAngle)
        val sinAngle = kotlin.math.sin(angle)
        val wa = kotlin.math.sin((1.0 - t) * angle) / sinAngle
        val wb = kotlin.math.sin(t * angle) / sinAngle
        return a * wa + b * wb
    }

    /** Reflects this vector about a unit [normal]. */
    public fun reflected(normal: Vec3): Vec3 = this - normal * (2.0 * dot(normal))

    /** Refracts through a surface; null on total internal reflection. */
    public fun refracted(
        normal: Vec3,
        eta: Double,
    ): Vec3? {
        val cosTheta = min((-this).dot(normal), 1.0)
        val perpendicular = (this + normal * cosTheta) * eta
        val parallelSquared = 1.0 - perpendicular.lengthSquared()
        if (parallelSquared < 0.0) return null
        return perpendicular - normal * sqrt(parallelSquared)
    }

    /** Projection of this vector onto [other]. */
    public fun projectOnto(other: Vec3): Vec3 {
        val denom = other.lengthSquared()
        return if (denom < 1e-15) ZERO else other * (dot(other) / denom)
    }

    /** Component of this vector perpendicular to [other]. */
    public fun rejectFrom(other: Vec3): Vec3 = this - projectOnto(other)

    public fun angleTo(other: Vec3): Double {
        val denom = length() * other.length()
        if (denom < 1e-15) return 0.0
        return acos((dot(other) / denom).coerceIn(-1.0, 1.0))
    }

    public fun componentMin(other: Vec3): Vec3 = Vec3(min(x, other.x), min(y, other.y), min(z, other.z))

    public fun componentMax(other: Vec3): Vec3 = Vec3(max(x, other.x), max(y, other.y), max(z, other.z))

    public fun clamped(
        minimum: Double,
        maximum: Double,
    ): Vec3 =
        Vec3(
            x.coerceIn(minimum, maximum),
            y.coerceIn(minimum, maximum),
            z.coerceIn(minimum, maximum),
        )

    public fun abs(): Vec3 = Vec3(abs(x), abs(y), abs(z))

    public fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    public fun xy(): Vec2 = Vec2(x, y)

    public fun toVec4(w: Double = 1.0): Vec4 = Vec4(x, y, z, w)

    /** Any unit vector perpendicular to this one (stable branch selection). */
    public fun anyPerpendicular(): Vec3 {
        val axis = if (abs(x) < 0.9) UNIT_X else UNIT_Y
        return cross(axis).normalized()
    }

    public companion object {
        public val ZERO: Vec3 = Vec3(0.0, 0.0, 0.0)
        public val ONE: Vec3 = Vec3(1.0, 1.0, 1.0)
        public val UNIT_X: Vec3 = Vec3(1.0, 0.0, 0.0)
        public val UNIT_Y: Vec3 = Vec3(0.0, 1.0, 0.0)
        public val UNIT_Z: Vec3 = Vec3(0.0, 0.0, 1.0)
    }
}

public operator fun Double.times(vector: Vec3): Vec3 = vector * this

/** Homogeneous 4D vector. */
public data class Vec4(
    public val x: Double,
    public val y: Double,
    public val z: Double,
    public val w: Double,
) {
    public operator fun plus(other: Vec4): Vec4 = Vec4(x + other.x, y + other.y, z + other.z, w + other.w)

    public operator fun minus(other: Vec4): Vec4 = Vec4(x - other.x, y - other.y, z - other.z, w - other.w)

    public operator fun times(scalar: Double): Vec4 = Vec4(x * scalar, y * scalar, z * scalar, w * scalar)

    public fun dot(other: Vec4): Double = x * other.x + y * other.y + z * other.z + w * other.w

    public fun length(): Double = sqrt(dot(this))

    /** Perspective divide; null when w is (near) zero. */
    public fun perspectiveDivide(): Vec3? = if (abs(w) < 1e-15) null else Vec3(x / w, y / w, z / w)

    public fun xyz(): Vec3 = Vec3(x, y, z)

    public fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()

    public companion object {
        public val ZERO: Vec4 = Vec4(0.0, 0.0, 0.0, 0.0)
    }
}

/** Axis-aligned bounding box in 3D. */
public data class Aabb3(
    public val min: Vec3,
    public val max: Vec3,
) {
    init {
        require(min.x <= max.x && min.y <= max.y && min.z <= max.z) {
            "AABB min must not exceed max"
        }
    }

    public val center: Vec3 get() = (min + max) * 0.5
    public val size: Vec3 get() = max - min
    public val extents: Vec3 get() = size * 0.5

    public fun contains(point: Vec3): Boolean = point.x in min.x..max.x && point.y in min.y..max.y && point.z in min.z..max.z

    public fun intersects(other: Aabb3): Boolean =
        min.x <= other.max.x &&
            max.x >= other.min.x &&
            min.y <= other.max.y &&
            max.y >= other.min.y &&
            min.z <= other.max.z &&
            max.z >= other.min.z

    public fun union(other: Aabb3): Aabb3 = Aabb3(min.componentMin(other.min), max.componentMax(other.max))

    public fun expanded(amount: Double): Aabb3 {
        val delta = Vec3(amount, amount, amount)
        return Aabb3(min - delta, max + delta)
    }

    public fun including(point: Vec3): Aabb3 = Aabb3(min.componentMin(point), max.componentMax(point))

    public fun corners(): List<Vec3> =
        listOf(
            Vec3(min.x, min.y, min.z),
            Vec3(max.x, min.y, min.z),
            Vec3(min.x, max.y, min.z),
            Vec3(max.x, max.y, min.z),
            Vec3(min.x, min.y, max.z),
            Vec3(max.x, min.y, max.z),
            Vec3(min.x, max.y, max.z),
            Vec3(max.x, max.y, max.z),
        )

    public fun surfaceArea(): Double {
        val s = size
        return 2.0 * (s.x * s.y + s.y * s.z + s.z * s.x)
    }

    public fun volume(): Double = size.x * size.y * size.z

    public fun closestPoint(point: Vec3): Vec3 =
        Vec3(
            point.x.coerceIn(min.x, max.x),
            point.y.coerceIn(min.y, max.y),
            point.z.coerceIn(min.z, max.z),
        )

    public companion object {
        /** Bounds of [points]; empty input yields a zero box at the origin. */
        public fun of(points: Iterable<Vec3>): Aabb3 {
            var result: Aabb3? = null
            for (point in points) {
                result = result?.including(point) ?: Aabb3(point, point)
            }
            return result ?: Aabb3(Vec3.ZERO, Vec3.ZERO)
        }
    }
}

/** Bounding sphere. */
public data class Sphere3(
    public val center: Vec3,
    public val radius: Double,
) {
    init {
        require(radius >= 0.0 && radius.isFinite()) { "radius must be non-negative" }
    }

    public fun contains(point: Vec3): Boolean = center.distanceTo(point) <= radius

    public fun intersects(other: Sphere3): Boolean = center.distanceTo(other.center) <= radius + other.radius

    public fun intersects(box: Aabb3): Boolean = box.closestPoint(center).distanceSquaredTo(center) <= radius * radius

    public fun toAabb(): Aabb3 {
        val delta = Vec3(radius, radius, radius)
        return Aabb3(center - delta, center + delta)
    }

    public companion object {
        /** Ritter-style bounding sphere of [points] (fast, near-minimal). */
        public fun of(points: List<Vec3>): Sphere3 {
            if (points.isEmpty()) return Sphere3(Vec3.ZERO, 0.0)
            var minX = points[0]
            var maxX = points[0]
            var minY = points[0]
            var maxY = points[0]
            var minZ = points[0]
            var maxZ = points[0]
            for (point in points) {
                if (point.x < minX.x) minX = point
                if (point.x > maxX.x) maxX = point
                if (point.y < minY.y) minY = point
                if (point.y > maxY.y) maxY = point
                if (point.z < minZ.z) minZ = point
                if (point.z > maxZ.z) maxZ = point
            }
            val candidates = listOf(minX to maxX, minY to maxY, minZ to maxZ)
            val (a, b) = candidates.maxByOrNull { it.first.distanceSquaredTo(it.second) }!!
            var center = (a + b) * 0.5
            var radius = a.distanceTo(b) * 0.5
            for (point in points) {
                val distance = center.distanceTo(point)
                if (distance > radius) {
                    val newRadius = (radius + distance) * 0.5
                    center += (point - center) * ((distance - radius) / (2.0 * distance))
                    radius = newRadius
                }
            }
            return Sphere3(center, radius)
        }
    }
}

/** Plane with unit [normal]; points satisfy normal·p = [distance]. */
public data class Plane3(
    public val normal: Vec3,
    public val distance: Double,
) {
    public fun signedDistance(point: Vec3): Double = normal.dot(point) - distance

    public fun classify(
        point: Vec3,
        epsilon: Double = 1e-9,
    ): Int {
        val d = signedDistance(point)
        return when {
            d > epsilon -> 1
            d < -epsilon -> -1
            else -> 0
        }
    }

    public fun project(point: Vec3): Vec3 = point - normal * signedDistance(point)

    public fun flipped(): Plane3 = Plane3(-normal, -distance)

    public companion object {
        public fun fromPointAndNormal(
            point: Vec3,
            normal: Vec3,
        ): Plane3 {
            val unit = normal.normalized()
            return Plane3(unit, unit.dot(point))
        }

        public fun fromTriangle(
            a: Vec3,
            b: Vec3,
            c: Vec3,
        ): Plane3 = fromPointAndNormal(a, (b - a).cross(c - a))
    }
}

/** Ray with unit [direction]. */
public data class Ray3(
    public val origin: Vec3,
    public val direction: Vec3,
) {
    public fun pointAt(t: Double): Vec3 = origin + direction * t

    /** Smallest positive t hitting [plane], or null. */
    public fun intersectPlane(plane: Plane3): Double? {
        val denom = plane.normal.dot(direction)
        if (abs(denom) < 1e-12) return null
        val t = (plane.distance - plane.normal.dot(origin)) / denom
        return if (t >= 0.0) t else null
    }

    /** Smallest positive t hitting [sphere], or null. */
    public fun intersectSphere(sphere: Sphere3): Double? {
        val oc = origin - sphere.center
        val b = oc.dot(direction)
        val c = oc.lengthSquared() - sphere.radius * sphere.radius
        val discriminant = b * b - c
        if (discriminant < 0.0) return null
        val root = sqrt(discriminant)
        val t1 = -b - root
        if (t1 >= 0.0) return t1
        val t2 = -b + root
        return if (t2 >= 0.0) t2 else null
    }

    /** Slab test against [box]; entry t or null. */
    public fun intersectAabb(box: Aabb3): Double? {
        var tMin = 0.0
        var tMax = Double.MAX_VALUE
        val origins = doubleArrayOf(origin.x, origin.y, origin.z)
        val directions = doubleArrayOf(direction.x, direction.y, direction.z)
        val mins = doubleArrayOf(box.min.x, box.min.y, box.min.z)
        val maxs = doubleArrayOf(box.max.x, box.max.y, box.max.z)
        for (axis in 0..2) {
            if (abs(directions[axis]) < 1e-15) {
                if (origins[axis] < mins[axis] || origins[axis] > maxs[axis]) return null
            } else {
                var t1 = (mins[axis] - origins[axis]) / directions[axis]
                var t2 = (maxs[axis] - origins[axis]) / directions[axis]
                if (t1 > t2) {
                    val swap = t1
                    t1 = t2
                    t2 = swap
                }
                tMin = max(tMin, t1)
                tMax = min(tMax, t2)
                if (tMin > tMax) return null
            }
        }
        return tMin
    }

    /**
     * Möller–Trumbore triangle intersection.
     * Returns (t, u, v) barycentric hit, or null.
     */
    public fun intersectTriangle(
        a: Vec3,
        b: Vec3,
        c: Vec3,
    ): Triple<Double, Double, Double>? {
        val edge1 = b - a
        val edge2 = c - a
        val p = direction.cross(edge2)
        val determinant = edge1.dot(p)
        if (abs(determinant) < 1e-12) return null
        val inv = 1.0 / determinant
        val s = origin - a
        val u = s.dot(p) * inv
        if (u < 0.0 || u > 1.0) return null
        val q = s.cross(edge1)
        val v = direction.dot(q) * inv
        if (v < 0.0 || u + v > 1.0) return null
        val t = edge2.dot(q) * inv
        return if (t >= 0.0) Triple(t, u, v) else null
    }
}
