package com.rotalex.videostudio.core.engine.three

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit quaternion (x, y, z, w) for rotation. Multiplication composes so
 * that `a * b` applies `b` first, matching [Mat4] order. All factory
 * methods return normalised quaternions; [normalized] repairs drift.
 */
public data class Quaternion(
    public val x: Double,
    public val y: Double,
    public val z: Double,
    public val w: Double,
) {
    public operator fun plus(other: Quaternion): Quaternion = Quaternion(x + other.x, y + other.y, z + other.z, w + other.w)

    public operator fun minus(other: Quaternion): Quaternion = Quaternion(x - other.x, y - other.y, z - other.z, w - other.w)

    public operator fun times(scalar: Double): Quaternion = Quaternion(x * scalar, y * scalar, z * scalar, w * scalar)

    public operator fun unaryMinus(): Quaternion = Quaternion(-x, -y, -z, -w)

    /** Hamilton product: applies [other] first, then this rotation. */
    public operator fun times(other: Quaternion): Quaternion =
        Quaternion(
            x = w * other.x + x * other.w + y * other.z - z * other.y,
            y = w * other.y - x * other.z + y * other.w + z * other.x,
            z = w * other.z + x * other.y - y * other.x + z * other.w,
            w = w * other.w - x * other.x - y * other.y - z * other.z,
        )

    public fun dot(other: Quaternion): Double = x * other.x + y * other.y + z * other.z + w * other.w

    public fun lengthSquared(): Double = dot(this)

    public fun length(): Double = sqrt(lengthSquared())

    public fun normalized(): Quaternion {
        val len = length()
        return if (len < 1e-15) IDENTITY else Quaternion(x / len, y / len, z / len, w / len)
    }

    public fun conjugate(): Quaternion = Quaternion(-x, -y, -z, w)

    public fun inverse(): Quaternion {
        val lenSq = lengthSquared()
        return if (lenSq < 1e-15) IDENTITY else conjugate() * (1.0 / lenSq)
    }

    /** Rotates [vector] by this quaternion (assumes unit length). */
    public fun rotate(vector: Vec3): Vec3 {
        val q = Vec3(x, y, z)
        val t = q.cross(vector) * 2.0
        return vector + t * w + q.cross(t)
    }

    public fun toMat4(): Mat4 {
        val q = normalized()
        val xx = q.x * q.x
        val yy = q.y * q.y
        val zz = q.z * q.z
        val xy = q.x * q.y
        val xz = q.x * q.z
        val yz = q.y * q.z
        val wx = q.w * q.x
        val wy = q.w * q.y
        val wz = q.w * q.z
        return Mat4(
            doubleArrayOf(
                1.0 - 2.0 * (yy + zz),
                2.0 * (xy - wz),
                2.0 * (xz + wy),
                0.0,
                2.0 * (xy + wz),
                1.0 - 2.0 * (xx + zz),
                2.0 * (yz - wx),
                0.0,
                2.0 * (xz - wy),
                2.0 * (yz + wx),
                1.0 - 2.0 * (xx + yy),
                0.0,
                0.0,
                0.0,
                0.0,
                1.0,
            ),
        )
    }

    public fun toMat3(): Mat3 {
        val m = toMat4()
        return m.upper3x3()
    }

    /** Axis (unit) and angle in radians, angle in [0, pi]. */
    public fun toAxisAngle(): Pair<Vec3, Double> {
        var q = normalized()
        if (q.w < 0.0) q = -q
        val angle = 2.0 * acos(q.w.coerceIn(-1.0, 1.0))
        val s = sqrt(maxOf(0.0, 1.0 - q.w * q.w))
        val axis = if (s < 1e-9) Vec3.UNIT_X else Vec3(q.x / s, q.y / s, q.z / s)
        return axis to angle
    }

    /** Euler angles (x, y, z) for intrinsic XYZ order, radians. */
    public fun toEulerXYZ(): Vec3 {
        val q = normalized()
        val sinX = 2.0 * (q.w * q.x + q.y * q.z)
        val cosX = 1.0 - 2.0 * (q.x * q.x + q.y * q.y)
        val xAngle = atan2(sinX, cosX)
        val sinY = (2.0 * (q.w * q.y - q.z * q.x)).coerceIn(-1.0, 1.0)
        val yAngle = kotlin.math.asin(sinY)
        val sinZ = 2.0 * (q.w * q.z + q.x * q.y)
        val cosZ = 1.0 - 2.0 * (q.y * q.y + q.z * q.z)
        val zAngle = atan2(sinZ, cosZ)
        return Vec3(xAngle, yAngle, zAngle)
    }

    /**
     * Spherical linear interpolation along the shortest arc.
     * [t] may extrapolate outside 0..1.
     */
    public fun slerp(
        other: Quaternion,
        t: Double,
    ): Quaternion {
        val a = normalized()
        var b = other.normalized()
        var cosTheta = a.dot(b)
        if (cosTheta < 0.0) {
            b = -b
            cosTheta = -cosTheta
        }
        if (cosTheta > 0.9995) {
            return (a + (b - a) * t).normalized()
        }
        val theta = acos(cosTheta.coerceIn(-1.0, 1.0))
        val sinTheta = sin(theta)
        val wa = sin((1.0 - t) * theta) / sinTheta
        val wb = sin(t * theta) / sinTheta
        return a * wa + b * wb
    }

    /** Normalised linear interpolation (cheaper, slight speed variation). */
    public fun nlerp(
        other: Quaternion,
        t: Double,
    ): Quaternion {
        val a = normalized()
        var b = other.normalized()
        if (a.dot(b) < 0.0) b = -b
        return (a + (b - a) * t).normalized()
    }

    /** Smallest angle between the two rotations, radians in [0, pi]. */
    public fun angleTo(other: Quaternion): Double {
        val dot = abs(normalized().dot(other.normalized())).coerceIn(0.0, 1.0)
        return 2.0 * acos(dot)
    }

    /** This rotation raised to [power] (fraction of its angle). */
    public fun pow(power: Double): Quaternion {
        val (axis, angle) = toAxisAngle()
        return fromAxisAngle(axis, angle * power)
    }

    public fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()

    public companion object {
        public val IDENTITY: Quaternion = Quaternion(0.0, 0.0, 0.0, 1.0)

        public fun fromAxisAngle(
            axis: Vec3,
            radians: Double,
        ): Quaternion {
            val unit = axis.normalized()
            val half = radians / 2.0
            val s = sin(half)
            return Quaternion(unit.x * s, unit.y * s, unit.z * s, cos(half)).normalized()
        }

        /** Intrinsic XYZ Euler angles, radians. */
        public fun fromEulerXYZ(
            xRadians: Double,
            yRadians: Double,
            zRadians: Double,
        ): Quaternion {
            val qx = fromAxisAngle(Vec3.UNIT_X, xRadians)
            val qy = fromAxisAngle(Vec3.UNIT_Y, yRadians)
            val qz = fromAxisAngle(Vec3.UNIT_Z, zRadians)
            return (qx * qy * qz).normalized()
        }

        /** Shortest-arc rotation taking unit [from] to unit [to]. */
        public fun fromToRotation(
            from: Vec3,
            to: Vec3,
        ): Quaternion {
            val a = from.normalized()
            val b = to.normalized()
            val dot = a.dot(b)
            if (dot > 0.999999) return IDENTITY
            if (dot < -0.999999) {
                return fromAxisAngle(a.anyPerpendicular(), Math.PI)
            }
            val axis = a.cross(b)
            return Quaternion(axis.x, axis.y, axis.z, 1.0 + dot).normalized()
        }

        /** Rotation with orthonormal basis columns [right], [up], [back]. */
        public fun fromBasis(
            right: Vec3,
            up: Vec3,
            back: Vec3,
        ): Quaternion = fromMat3(Mat3.fromColumns(right, up, back))

        /** Look rotation: -Z toward [forward], +Y as close to [up] as possible. */
        public fun lookRotation(
            forward: Vec3,
            up: Vec3 = Vec3.UNIT_Y,
        ): Quaternion {
            val back = (-forward).normalizedOr(Vec3.UNIT_Z)
            var right = up.cross(back)
            if (right.lengthSquared() < 1e-12) right = Vec3.UNIT_X.cross(back)
            right = right.normalized()
            val trueUp = back.cross(right)
            return fromBasis(right, trueUp, back)
        }

        /** Extracts a quaternion from a pure-rotation matrix (Shepperd's method). */
        public fun fromMat3(matrix: Mat3): Quaternion {
            val m00 = matrix[0, 0]
            val m11 = matrix[1, 1]
            val m22 = matrix[2, 2]
            val trace = m00 + m11 + m22
            val result =
                when {
                    trace > 0.0 -> {
                        val s = sqrt(trace + 1.0) * 2.0
                        Quaternion(
                            (matrix[2, 1] - matrix[1, 2]) / s,
                            (matrix[0, 2] - matrix[2, 0]) / s,
                            (matrix[1, 0] - matrix[0, 1]) / s,
                            0.25 * s,
                        )
                    }
                    m00 > m11 && m00 > m22 -> {
                        val s = sqrt(1.0 + m00 - m11 - m22) * 2.0
                        Quaternion(
                            0.25 * s,
                            (matrix[0, 1] + matrix[1, 0]) / s,
                            (matrix[0, 2] + matrix[2, 0]) / s,
                            (matrix[2, 1] - matrix[1, 2]) / s,
                        )
                    }
                    m11 > m22 -> {
                        val s = sqrt(1.0 + m11 - m00 - m22) * 2.0
                        Quaternion(
                            (matrix[0, 1] + matrix[1, 0]) / s,
                            0.25 * s,
                            (matrix[1, 2] + matrix[2, 1]) / s,
                            (matrix[0, 2] - matrix[2, 0]) / s,
                        )
                    }
                    else -> {
                        val s = sqrt(1.0 + m22 - m00 - m11) * 2.0
                        Quaternion(
                            (matrix[0, 2] + matrix[2, 0]) / s,
                            (matrix[1, 2] + matrix[2, 1]) / s,
                            0.25 * s,
                            (matrix[1, 0] - matrix[0, 1]) / s,
                        )
                    }
                }
            return result.normalized()
        }

        public fun fromMat4(matrix: Mat4): Quaternion = fromMat3(matrix.upper3x3())
    }
}

/**
 * Damped rotation toward [target]: exponential approach with rate
 * [lambda] per second, frame-rate independent for a given [dtSeconds].
 */
public fun Quaternion.dampedTowards(
    target: Quaternion,
    lambda: Double,
    dtSeconds: Double,
): Quaternion {
    val t = 1.0 - kotlin.math.exp(-lambda * dtSeconds)
    return slerp(target, t.coerceIn(0.0, 1.0))
}

/** Angular velocity (axis * rad/s) taking [from] to [to] in [dtSeconds]. */
public fun angularVelocity(
    from: Quaternion,
    to: Quaternion,
    dtSeconds: Double,
): Vec3 {
    require(dtSeconds > 0.0) { "dt must be positive" }
    val delta = to * from.inverse()
    val (axis, angle) = delta.toAxisAngle()
    return axis * (angle / dtSeconds)
}
