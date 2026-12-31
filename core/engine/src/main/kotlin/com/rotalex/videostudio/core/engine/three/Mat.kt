package com.rotalex.videostudio.core.engine.three

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * 3x3 matrix, row-major storage, column-vector convention (v' = M * v).
 * Used for normal transforms and 2D-in-3D work.
 */
public class Mat3(
    public val elements: DoubleArray,
) {
    init {
        require(elements.size == 9) { "Mat3 needs 9 elements" }
    }

    public operator fun get(
        row: Int,
        col: Int,
    ): Double = elements[row * 3 + col]

    public operator fun times(other: Mat3): Mat3 {
        val result = DoubleArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                result[row * 3 + col] =
                    this[row, 0] * other[0, col] +
                    this[row, 1] * other[1, col] +
                    this[row, 2] * other[2, col]
            }
        }
        return Mat3(result)
    }

    public operator fun times(vector: Vec3): Vec3 =
        Vec3(
            this[0, 0] * vector.x + this[0, 1] * vector.y + this[0, 2] * vector.z,
            this[1, 0] * vector.x + this[1, 1] * vector.y + this[1, 2] * vector.z,
            this[2, 0] * vector.x + this[2, 1] * vector.y + this[2, 2] * vector.z,
        )

    public fun transposed(): Mat3 =
        Mat3(
            doubleArrayOf(
                this[0, 0],
                this[1, 0],
                this[2, 0],
                this[0, 1],
                this[1, 1],
                this[2, 1],
                this[0, 2],
                this[1, 2],
                this[2, 2],
            ),
        )

    public fun determinant(): Double =
        this[0, 0] * (this[1, 1] * this[2, 2] - this[1, 2] * this[2, 1]) -
            this[0, 1] * (this[1, 0] * this[2, 2] - this[1, 2] * this[2, 0]) +
            this[0, 2] * (this[1, 0] * this[2, 1] - this[1, 1] * this[2, 0])

    public fun inverse(): Mat3? {
        val det = determinant()
        if (abs(det) < 1e-15) return null
        val inv = 1.0 / det
        return Mat3(
            doubleArrayOf(
                (this[1, 1] * this[2, 2] - this[1, 2] * this[2, 1]) * inv,
                (this[0, 2] * this[2, 1] - this[0, 1] * this[2, 2]) * inv,
                (this[0, 1] * this[1, 2] - this[0, 2] * this[1, 1]) * inv,
                (this[1, 2] * this[2, 0] - this[1, 0] * this[2, 2]) * inv,
                (this[0, 0] * this[2, 2] - this[0, 2] * this[2, 0]) * inv,
                (this[0, 2] * this[1, 0] - this[0, 0] * this[1, 2]) * inv,
                (this[1, 0] * this[2, 1] - this[1, 1] * this[2, 0]) * inv,
                (this[0, 1] * this[2, 0] - this[0, 0] * this[2, 1]) * inv,
                (this[0, 0] * this[1, 1] - this[0, 1] * this[1, 0]) * inv,
            ),
        )
    }

    public fun toMat4(): Mat4 =
        Mat4(
            doubleArrayOf(
                this[0, 0],
                this[0, 1],
                this[0, 2],
                0.0,
                this[1, 0],
                this[1, 1],
                this[1, 2],
                0.0,
                this[2, 0],
                this[2, 1],
                this[2, 2],
                0.0,
                0.0,
                0.0,
                0.0,
                1.0,
            ),
        )

    override fun equals(other: Any?): Boolean = other is Mat3 && elements.contentEquals(other.elements)

    override fun hashCode(): Int = elements.contentHashCode()

    override fun toString(): String =
        (0..2).joinToString(prefix = "Mat3[", postfix = "]") { row ->
            (0..2).joinToString(", ") { col -> "%.4f".format(this[row, col]) }
        }

    public companion object {
        public val IDENTITY: Mat3 =
            Mat3(
                doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0),
            )

        public fun fromRows(
            r0: Vec3,
            r1: Vec3,
            r2: Vec3,
        ): Mat3 =
            Mat3(
                doubleArrayOf(r0.x, r0.y, r0.z, r1.x, r1.y, r1.z, r2.x, r2.y, r2.z),
            )

        public fun fromColumns(
            c0: Vec3,
            c1: Vec3,
            c2: Vec3,
        ): Mat3 =
            Mat3(
                doubleArrayOf(c0.x, c1.x, c2.x, c0.y, c1.y, c2.y, c0.z, c1.z, c2.z),
            )

        public fun scaling(scale: Vec3): Mat3 =
            Mat3(
                doubleArrayOf(scale.x, 0.0, 0.0, 0.0, scale.y, 0.0, 0.0, 0.0, scale.z),
            )
    }
}

/**
 * 4x4 homogeneous matrix, row-major storage, column-vector convention.
 * Composition `a * b` applies `b` first, then `a` — the order scene-graph
 * traversal needs (parent * child).
 */
public class Mat4(
    public val elements: DoubleArray,
) {
    init {
        require(elements.size == 16) { "Mat4 needs 16 elements" }
    }

    public operator fun get(
        row: Int,
        col: Int,
    ): Double = elements[row * 4 + col]

    public operator fun times(other: Mat4): Mat4 {
        val result = DoubleArray(16)
        for (row in 0..3) {
            for (col in 0..3) {
                result[row * 4 + col] =
                    this[row, 0] * other[0, col] +
                    this[row, 1] * other[1, col] +
                    this[row, 2] * other[2, col] +
                    this[row, 3] * other[3, col]
            }
        }
        return Mat4(result)
    }

    public operator fun times(vector: Vec4): Vec4 =
        Vec4(
            this[0, 0] * vector.x + this[0, 1] * vector.y + this[0, 2] * vector.z + this[0, 3] * vector.w,
            this[1, 0] * vector.x + this[1, 1] * vector.y + this[1, 2] * vector.z + this[1, 3] * vector.w,
            this[2, 0] * vector.x + this[2, 1] * vector.y + this[2, 2] * vector.z + this[2, 3] * vector.w,
            this[3, 0] * vector.x + this[3, 1] * vector.y + this[3, 2] * vector.z + this[3, 3] * vector.w,
        )

    /** Transforms a point (w=1, perspective divide applied). */
    public fun transformPoint(point: Vec3): Vec3 {
        val result = this * point.toVec4(1.0)
        return result.perspectiveDivide() ?: result.xyz()
    }

    /** Transforms a direction (w=0, no translation). */
    public fun transformDirection(direction: Vec3): Vec3 = (this * direction.toVec4(0.0)).xyz()

    /**
     * Normal matrix: inverse-transpose of the upper 3x3. Required whenever
     * scale is non-uniform, otherwise normals skew away from the surface.
     */
    public fun normalMatrix(): Mat3 {
        val upper = upper3x3()
        val inverse = upper.inverse() ?: return upper
        return inverse.transposed()
    }

    public fun transformNormal(normal: Vec3): Vec3 = (normalMatrix() * normal).normalized()

    public fun upper3x3(): Mat3 =
        Mat3(
            doubleArrayOf(
                this[0, 0],
                this[0, 1],
                this[0, 2],
                this[1, 0],
                this[1, 1],
                this[1, 2],
                this[2, 0],
                this[2, 1],
                this[2, 2],
            ),
        )

    public fun translationPart(): Vec3 = Vec3(this[0, 3], this[1, 3], this[2, 3])

    public fun transposed(): Mat4 {
        val result = DoubleArray(16)
        for (row in 0..3) for (col in 0..3) result[col * 4 + row] = this[row, col]
        return Mat4(result)
    }

    public fun determinant(): Double {
        // Laplace expansion along the first row with 3x3 minors.
        fun minor(skipCol: Int): Double {
            val cols = (0..3).filter { it != skipCol }
            val a = this[1, cols[0]]
            val b = this[1, cols[1]]
            val c = this[1, cols[2]]
            val d = this[2, cols[0]]
            val e = this[2, cols[1]]
            val f = this[2, cols[2]]
            val g = this[3, cols[0]]
            val h = this[3, cols[1]]
            val i = this[3, cols[2]]
            return a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        }
        return this[0, 0] * minor(0) - this[0, 1] * minor(1) +
            this[0, 2] * minor(2) - this[0, 3] * minor(3)
    }

    /** General inverse via Gauss-Jordan with partial pivoting; null if singular. */
    public fun inverse(): Mat4? {
        val augmented =
            Array(4) { row ->
                DoubleArray(8) { col ->
                    if (col < 4) {
                        this[row, col]
                    } else if (col - 4 == row) {
                        1.0
                    } else {
                        0.0
                    }
                }
            }
        for (col in 0..3) {
            var pivot = col
            for (row in col + 1..3) {
                if (abs(augmented[row][col]) > abs(augmented[pivot][col])) pivot = row
            }
            if (abs(augmented[pivot][col]) < 1e-15) return null
            if (pivot != col) {
                val swap = augmented[col]
                augmented[col] = augmented[pivot]
                augmented[pivot] = swap
            }
            val divisor = augmented[col][col]
            for (j in 0..7) augmented[col][j] /= divisor
            for (row in 0..3) {
                if (row == col) continue
                val factor = augmented[row][col]
                if (factor == 0.0) continue
                for (j in 0..7) augmented[row][j] -= factor * augmented[col][j]
            }
        }
        val result = DoubleArray(16)
        for (row in 0..3) for (col in 0..3) result[row * 4 + col] = augmented[row][col + 4]
        return Mat4(result)
    }

    /** Column-major copy, the layout glTF and most GPU APIs expect. */
    public fun toColumnMajor(): DoubleArray {
        val result = DoubleArray(16)
        for (row in 0..3) for (col in 0..3) result[col * 4 + row] = this[row, col]
        return result
    }

    public fun approxEquals(
        other: Mat4,
        epsilon: Double = 1e-9,
    ): Boolean = elements.indices.all { abs(elements[it] - other.elements[it]) <= epsilon }

    override fun equals(other: Any?): Boolean = other is Mat4 && elements.contentEquals(other.elements)

    override fun hashCode(): Int = elements.contentHashCode()

    override fun toString(): String =
        (0..3).joinToString(prefix = "Mat4[\n", postfix = "\n]") { row ->
            "  " + (0..3).joinToString(", ") { col -> "%8.4f".format(this[row, col]) }
        }

    public companion object {
        public val IDENTITY: Mat4 =
            Mat4(
                doubleArrayOf(
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )

        public fun translation(offset: Vec3): Mat4 =
            Mat4(
                doubleArrayOf(
                    1.0,
                    0.0,
                    0.0,
                    offset.x,
                    0.0,
                    1.0,
                    0.0,
                    offset.y,
                    0.0,
                    0.0,
                    1.0,
                    offset.z,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )

        public fun scaling(scale: Vec3): Mat4 =
            Mat4(
                doubleArrayOf(
                    scale.x,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    scale.y,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    scale.z,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )

        public fun rotationX(radians: Double): Mat4 {
            val c = cos(radians)
            val s = sin(radians)
            return Mat4(
                doubleArrayOf(
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    c,
                    -s,
                    0.0,
                    0.0,
                    s,
                    c,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        public fun rotationY(radians: Double): Mat4 {
            val c = cos(radians)
            val s = sin(radians)
            return Mat4(
                doubleArrayOf(
                    c,
                    0.0,
                    s,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    -s,
                    0.0,
                    c,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        public fun rotationZ(radians: Double): Mat4 {
            val c = cos(radians)
            val s = sin(radians)
            return Mat4(
                doubleArrayOf(
                    c,
                    -s,
                    0.0,
                    0.0,
                    s,
                    c,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        /** Rodrigues rotation about a unit [axis]. */
        public fun rotationAxisAngle(
            axis: Vec3,
            radians: Double,
        ): Mat4 {
            val a = axis.normalized()
            val c = cos(radians)
            val s = sin(radians)
            val t = 1.0 - c
            return Mat4(
                doubleArrayOf(
                    t * a.x * a.x + c,
                    t * a.x * a.y - s * a.z,
                    t * a.x * a.z + s * a.y,
                    0.0,
                    t * a.x * a.y + s * a.z,
                    t * a.y * a.y + c,
                    t * a.y * a.z - s * a.x,
                    0.0,
                    t * a.x * a.z - s * a.y,
                    t * a.y * a.z + s * a.x,
                    t * a.z * a.z + c,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        /** Euler angles applied Z then Y then X (intrinsic XYZ order). */
        public fun rotationEulerXYZ(
            xRadians: Double,
            yRadians: Double,
            zRadians: Double,
        ): Mat4 = rotationX(xRadians) * rotationY(yRadians) * rotationZ(zRadians)

        /** TRS composition: translation * rotation * scale. */
        public fun compose(
            translation: Vec3,
            rotation: Quaternion,
            scale: Vec3,
        ): Mat4 = Mat4.translation(translation) * rotation.toMat4() * Mat4.scaling(scale)

        public fun fromColumnMajor(values: DoubleArray): Mat4 {
            require(values.size == 16) { "column-major matrix needs 16 values" }
            val result = DoubleArray(16)
            for (row in 0..3) for (col in 0..3) result[row * 4 + col] = values[col * 4 + row]
            return Mat4(result)
        }

        /**
         * Right-handed perspective projection, NDC z in [-1, 1]
         * (OpenGL convention, matching glTF).
         */
        public fun perspective(
            fovYRadians: Double,
            aspect: Double,
            near: Double,
            far: Double,
        ): Mat4 {
            require(fovYRadians > 0.0 && fovYRadians < Math.PI) { "fov must be in (0, pi)" }
            require(aspect > 0.0) { "aspect must be positive" }
            require(near > 0.0 && far > near) { "need 0 < near < far" }
            val f = 1.0 / tan(fovYRadians / 2.0)
            return Mat4(
                doubleArrayOf(
                    f / aspect,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    f,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    (far + near) / (near - far),
                    2.0 * far * near / (near - far),
                    0.0,
                    0.0,
                    -1.0,
                    0.0,
                ),
            )
        }

        /** Right-handed orthographic projection, NDC z in [-1, 1]. */
        public fun orthographic(
            left: Double,
            right: Double,
            bottom: Double,
            top: Double,
            near: Double,
            far: Double,
        ): Mat4 {
            require(right != left && top != bottom && far != near) {
                "orthographic volume must be non-degenerate"
            }
            return Mat4(
                doubleArrayOf(
                    2.0 / (right - left),
                    0.0,
                    0.0,
                    -(right + left) / (right - left),
                    0.0,
                    2.0 / (top - bottom),
                    0.0,
                    -(top + bottom) / (top - bottom),
                    0.0,
                    0.0,
                    -2.0 / (far - near),
                    -(far + near) / (far - near),
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        /**
         * View matrix looking from [eye] toward [target] with [up] hint.
         * Camera space: right = +X, up = +Y, forward = -Z.
         */
        public fun lookAt(
            eye: Vec3,
            target: Vec3,
            up: Vec3,
        ): Mat4 {
            val forward = (target - eye).normalizedOr(Vec3(0.0, 0.0, -1.0))
            var right = forward.cross(up)
            if (right.lengthSquared() < 1e-12) {
                right = forward.cross(Vec3.UNIT_X)
            }
            right = right.normalized()
            val trueUp = right.cross(forward)
            return Mat4(
                doubleArrayOf(
                    right.x,
                    right.y,
                    right.z,
                    -right.dot(eye),
                    trueUp.x,
                    trueUp.y,
                    trueUp.z,
                    -trueUp.dot(eye),
                    -forward.x,
                    -forward.y,
                    -forward.z,
                    forward.dot(eye),
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }
    }
}

/** Decomposition of an affine matrix into translation/rotation/scale. */
public data class DecomposedTransform(
    public val translation: Vec3,
    public val rotation: Quaternion,
    public val scale: Vec3,
)

/**
 * Splits [matrix] into TRS. Assumes no shear; a negative determinant folds
 * the mirror into the X scale so rotation stays proper.
 */
public fun Mat4.decompose(): DecomposedTransform {
    val translation = translationPart()
    var scaleX = Vec3(this[0, 0], this[1, 0], this[2, 0]).length()
    val scaleY = Vec3(this[0, 1], this[1, 1], this[2, 1]).length()
    val scaleZ = Vec3(this[0, 2], this[1, 2], this[2, 2]).length()
    if (determinant() < 0.0) scaleX = -scaleX

    fun column(
        col: Int,
        scale: Double,
    ): Vec3 =
        if (abs(scale) < 1e-15) {
            Vec3.ZERO
        } else {
            Vec3(this[0, col] / scale, this[1, col] / scale, this[2, col] / scale)
        }
    val rotationMatrix =
        Mat3.fromColumns(
            column(0, scaleX),
            column(1, scaleY),
            column(2, scaleZ),
        )
    return DecomposedTransform(
        translation,
        Quaternion.fromMat3(rotationMatrix),
        Vec3(scaleX, scaleY, scaleZ),
    )
}
