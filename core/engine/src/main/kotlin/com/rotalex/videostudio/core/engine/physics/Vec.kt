package com.rotalex.videostudio.core.engine.physics

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Immutable 2D vector in double precision; the physics core type. */
public data class Vec2(
    val x: Double,
    val y: Double,
) {
    public operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)

    public operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)

    public operator fun times(scale: Double): Vec2 = Vec2(x * scale, y * scale)

    public operator fun div(scale: Double): Vec2 = Vec2(x / scale, y / scale)

    public operator fun unaryMinus(): Vec2 = Vec2(-x, -y)

    /** Dot product. */
    public fun dot(other: Vec2): Double = x * other.x + y * other.y

    /** Z component of the 3D cross product (signed area). */
    public fun cross(other: Vec2): Double = x * other.y - y * other.x

    /** Squared length (cheap; prefer for comparisons). */
    public val lengthSquared: Double get() = x * x + y * y

    /** Length. */
    public val length: Double get() = sqrt(lengthSquared)

    /** Unit vector, or [ZERO] when length is near zero. */
    public fun normalized(epsilon: Double = 1e-12): Vec2 {
        val len = length
        return if (len <= epsilon) ZERO else this / len
    }

    /** Perpendicular vector rotated +90 degrees. */
    public fun perpendicular(): Vec2 = Vec2(-y, x)

    /** Rotated by [radians]. */
    public fun rotated(radians: Double): Vec2 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    /** Angle in radians, atan2 convention. */
    public val angle: Double get() = atan2(y, x)

    /** Distance to [other]. */
    public fun distanceTo(other: Vec2): Double = (this - other).length

    /** Squared distance to [other]. */
    public fun distanceSquaredTo(other: Vec2): Double = (this - other).lengthSquared

    /** Linear interpolation toward [other]. */
    public fun lerp(
        other: Vec2,
        t: Double,
    ): Vec2 = this + (other - this) * t

    /** Component-wise minimum. */
    public fun min(other: Vec2): Vec2 = Vec2(min(x, other.x), min(y, other.y))

    /** Component-wise maximum. */
    public fun max(other: Vec2): Vec2 = Vec2(max(x, other.x), max(y, other.y))

    /** Component-wise clamp into [low, high]. */
    public fun clamp(
        low: Vec2,
        high: Vec2,
    ): Vec2 = Vec2(x.coerceIn(low.x, high.x), y.coerceIn(low.y, high.y))

    /** Length clamped to at most [maxLength]. */
    public fun clampLength(maxLength: Double): Vec2 {
        val len = length
        return if (len <= maxLength || len == 0.0) this else this * (maxLength / len)
    }

    /** Reflection across a unit [normal]. */
    public fun reflect(normal: Vec2): Vec2 = this - normal * (2.0 * dot(normal))

    /** Projection onto [other]. */
    public fun projectOnto(other: Vec2): Vec2 {
        val denom = other.lengthSquared
        return if (denom == 0.0) ZERO else other * (dot(other) / denom)
    }

    /** True when both components are finite. */
    public val isFinite: Boolean get() = x.isFinite() && y.isFinite()

    public companion object {
        /** Zero vector. */
        public val ZERO: Vec2 = Vec2(0.0, 0.0)

        /** Unit X. */
        public val UNIT_X: Vec2 = Vec2(1.0, 0.0)

        /** Unit Y. */
        public val UNIT_Y: Vec2 = Vec2(0.0, 1.0)

        /** Unit vector at [radians]. */
        public fun fromAngle(radians: Double): Vec2 = Vec2(cos(radians), sin(radians))

        /** Polar construction. */
        public fun fromPolar(
            length: Double,
            radians: Double,
        ): Vec2 = fromAngle(radians) * length
    }
}

/** Scalar-times-vector convenience. */
public operator fun Double.times(vector: Vec2): Vec2 = vector * this

/** Immutable 3D vector for SDF/curl fields. */
public data class Vec3(
    val x: Double,
    val y: Double,
    val z: Double,
) {
    public operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)

    public operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)

    public operator fun times(scale: Double): Vec3 = Vec3(x * scale, y * scale, z * scale)

    public operator fun div(scale: Double): Vec3 = Vec3(x / scale, y / scale, z / scale)

    public operator fun unaryMinus(): Vec3 = Vec3(-x, -y, -z)

    /** Dot product. */
    public fun dot(other: Vec3): Double = x * other.x + y * other.y + z * other.z

    /** Cross product. */
    public fun cross(other: Vec3): Vec3 =
        Vec3(
            y * other.z - z * other.y,
            z * other.x - x * other.z,
            x * other.y - y * other.x,
        )

    /** Squared length. */
    public val lengthSquared: Double get() = x * x + y * y + z * z

    /** Length. */
    public val length: Double get() = sqrt(lengthSquared)

    /** Unit vector, or [ZERO] when near zero. */
    public fun normalized(epsilon: Double = 1e-12): Vec3 {
        val len = length
        return if (len <= epsilon) ZERO else this / len
    }

    /** Component-wise absolute value. */
    public fun abs(): Vec3 = Vec3(abs(x), abs(y), abs(z))

    /** Component-wise minimum. */
    public fun min(other: Vec3): Vec3 = Vec3(min(x, other.x), min(y, other.y), min(z, other.z))

    /** Component-wise maximum. */
    public fun max(other: Vec3): Vec3 = Vec3(max(x, other.x), max(y, other.y), max(z, other.z))

    /** Linear interpolation toward [other]. */
    public fun lerp(
        other: Vec3,
        t: Double,
    ): Vec3 = this + (other - this) * t

    /** Distance to [other]. */
    public fun distanceTo(other: Vec3): Double = (this - other).length

    /** True when all components are finite. */
    public val isFinite: Boolean get() = x.isFinite() && y.isFinite() && z.isFinite()

    public companion object {
        /** Zero vector. */
        public val ZERO: Vec3 = Vec3(0.0, 0.0, 0.0)

        /** Unit X. */
        public val UNIT_X: Vec3 = Vec3(1.0, 0.0, 0.0)

        /** Unit Y. */
        public val UNIT_Y: Vec3 = Vec3(0.0, 1.0, 0.0)

        /** Unit Z. */
        public val UNIT_Z: Vec3 = Vec3(0.0, 0.0, 1.0)
    }
}

/** Scalar-times-vector convenience. */
public operator fun Double.times(vector: Vec3): Vec3 = vector * this
