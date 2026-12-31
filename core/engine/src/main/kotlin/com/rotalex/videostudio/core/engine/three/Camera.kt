package com.rotalex.videostudio.core.engine.three

import kotlin.math.abs
import kotlin.math.tan

/** Projection kind for a [Camera3D]. */
public enum class ProjectionType { PERSPECTIVE, ORTHOGRAPHIC }

/**
 * Pinhole camera for layered 3D scenes. Position/rotation define the view;
 * field of view (or ortho height) plus near/far define the projection.
 * Screen space is pixels with origin top-left, y down — the same space
 * 2D layers composite in, so a 3D layer drops into the stack directly.
 */
public data class Camera3D(
    public val position: Vec3 = Vec3(0.0, 0.0, 10.0),
    public val rotation: Quaternion = Quaternion.IDENTITY,
    public val projection: ProjectionType = ProjectionType.PERSPECTIVE,
    public val fovYRadians: Double = Math.toRadians(50.0),
    public val orthoHeight: Double = 10.0,
    public val near: Double = 0.1,
    public val far: Double = 1000.0,
) {
    init {
        require(fovYRadians > 0.0 && fovYRadians < Math.PI) { "fov must be in (0, pi)" }
        require(orthoHeight > 0.0) { "ortho height must be positive" }
        require(near > 0.0 && far > near) { "need 0 < near < far" }
    }

    public val forward: Vec3 get() = rotation.rotate(Vec3(0.0, 0.0, -1.0))
    public val right: Vec3 get() = rotation.rotate(Vec3.UNIT_X)
    public val up: Vec3 get() = rotation.rotate(Vec3.UNIT_Y)

    public fun viewMatrix(): Mat4 {
        val inverseRotation = rotation.inverse().toMat4()
        return inverseRotation * Mat4.translation(-position)
    }

    public fun projectionMatrix(aspect: Double): Mat4 =
        when (projection) {
            ProjectionType.PERSPECTIVE -> Mat4.perspective(fovYRadians, aspect, near, far)
            ProjectionType.ORTHOGRAPHIC -> {
                val halfHeight = orthoHeight / 2.0
                val halfWidth = halfHeight * aspect
                Mat4.orthographic(-halfWidth, halfWidth, -halfHeight, halfHeight, near, far)
            }
        }

    public fun viewProjectionMatrix(aspect: Double): Mat4 = projectionMatrix(aspect) * viewMatrix()

    /** Camera aimed at [target] from the current position. */
    public fun lookingAt(
        target: Vec3,
        worldUp: Vec3 = Vec3.UNIT_Y,
    ): Camera3D = copy(rotation = Quaternion.lookRotation(target - position, worldUp))

    /** Horizontal field of view for a given aspect ratio. */
    public fun fovXRadians(aspect: Double): Double = 2.0 * kotlin.math.atan(tan(fovYRadians / 2.0) * aspect)

    /**
     * Projects a world point to screen pixels. Returns null when the point
     * is behind the camera or outside the near/far range. The returned z
     * is NDC depth in [-1, 1] (smaller = closer).
     */
    public fun projectToScreen(
        world: Vec3,
        viewportWidth: Int,
        viewportHeight: Int,
    ): Vec3? {
        require(viewportWidth > 0 && viewportHeight > 0) { "viewport must be positive" }
        val aspect = viewportWidth.toDouble() / viewportHeight.toDouble()
        val clip = viewProjectionMatrix(aspect) * world.toVec4(1.0)
        if (clip.w <= 1e-12) return null
        val ndc = clip.perspectiveDivide() ?: return null
        if (ndc.z < -1.0 || ndc.z > 1.0) return null
        return Vec3(
            (ndc.x * 0.5 + 0.5) * viewportWidth,
            (0.5 - ndc.y * 0.5) * viewportHeight,
            ndc.z,
        )
    }

    /**
     * World-space ray through a screen pixel (pixel centres), for picking
     * and for placing 2D layers on a depth plane.
     */
    public fun screenPointToRay(
        screenX: Double,
        screenY: Double,
        viewportWidth: Int,
        viewportHeight: Int,
    ): Ray3 {
        val aspect = viewportWidth.toDouble() / viewportHeight.toDouble()
        val ndcX = (screenX / viewportWidth) * 2.0 - 1.0
        val ndcY = 1.0 - (screenY / viewportHeight) * 2.0
        return when (projection) {
            ProjectionType.PERSPECTIVE -> {
                val tanHalf = tan(fovYRadians / 2.0)
                val directionCamera = Vec3(ndcX * aspect * tanHalf, ndcY * tanHalf, -1.0)
                Ray3(position, rotation.rotate(directionCamera).normalized())
            }
            ProjectionType.ORTHOGRAPHIC -> {
                val halfHeight = orthoHeight / 2.0
                val offset = right * (ndcX * halfHeight * aspect) + up * (ndcY * halfHeight)
                Ray3(position + offset, forward)
            }
        }
    }

    /** Visible height at [distance] in front of the camera. */
    public fun visibleHeightAt(distance: Double): Double =
        when (projection) {
            ProjectionType.PERSPECTIVE -> 2.0 * distance * tan(fovYRadians / 2.0)
            ProjectionType.ORTHOGRAPHIC -> orthoHeight
        }

    public fun visibleWidthAt(
        distance: Double,
        aspect: Double,
    ): Double = visibleHeightAt(distance) * aspect

    /**
     * Distance at which an object of [height] exactly fills the viewport
     * height — the standard "frame this layer" calculation.
     */
    public fun distanceToFitHeight(height: Double): Double =
        when (projection) {
            ProjectionType.PERSPECTIVE -> (height / 2.0) / tan(fovYRadians / 2.0)
            ProjectionType.ORTHOGRAPHIC -> 0.0
        }

    /** Six frustum planes in world space (left, right, bottom, top, near, far). */
    public fun frustumPlanes(aspect: Double): List<Plane3> {
        val m = viewProjectionMatrix(aspect)

        fun row(index: Int): DoubleArray = doubleArrayOf(m[index, 0], m[index, 1], m[index, 2], m[index, 3])
        val r0 = row(0)
        val r1 = row(1)
        val r2 = row(2)
        val r3 = row(3)

        fun plane(combine: (DoubleArray, DoubleArray) -> DoubleArray): Plane3 {
            val p = combine(r3, r0)
            val normal = Vec3(p[0], p[1], p[2])
            val length = normal.length()
            return Plane3(normal / length, -p[3] / length)
        }

        fun add(
            a: DoubleArray,
            b: DoubleArray,
        ) = DoubleArray(4) { a[it] + b[it] }

        fun sub(
            a: DoubleArray,
            b: DoubleArray,
        ) = DoubleArray(4) { a[it] - b[it] }
        return listOf(
            plane { a, _ -> add(a, r0) },
            plane { a, _ -> sub(a, r0) },
            plane { a, _ -> add(a, r1) },
            plane { a, _ -> sub(a, r1) },
            plane { a, _ -> add(a, r2) },
            plane { a, _ -> sub(a, r2) },
        )
    }

    /** Conservative frustum test for a bounding sphere. */
    public fun isVisible(
        sphere: Sphere3,
        aspect: Double,
    ): Boolean = frustumPlanes(aspect).all { it.signedDistance(sphere.center) >= -sphere.radius }

    /** Conservative frustum test for an AABB (p-vertex method). */
    public fun isVisible(
        box: Aabb3,
        aspect: Double,
    ): Boolean {
        for (plane in frustumPlanes(aspect)) {
            val pVertex =
                Vec3(
                    if (plane.normal.x >= 0) box.max.x else box.min.x,
                    if (plane.normal.y >= 0) box.max.y else box.min.y,
                    if (plane.normal.z >= 0) box.max.z else box.min.z,
                )
            if (plane.signedDistance(pVertex) < 0.0) return false
        }
        return true
    }

    /** Depth of a world point along the view axis; positive in front. */
    public fun viewDepth(world: Vec3): Double = (world - position).dot(forward)

    public companion object {
        /** Camera framing a [width]x[height] plane at z=0 from [distance]. */
        public fun framingPlane(
            width: Double,
            height: Double,
            fovYRadians: Double = Math.toRadians(50.0),
        ): Camera3D {
            val distance = (height / 2.0) / tan(fovYRadians / 2.0)
            val aspectDistance = (width / 2.0) / (tan(fovYRadians / 2.0) * (width / height))
            return Camera3D(
                position = Vec3(0.0, 0.0, maxOf(distance, aspectDistance)),
                fovYRadians = fovYRadians,
            )
        }
    }
}

/**
 * Parallax helper for 2.5D layer stacks: given a layer at [depth]
 * (0 = focal plane, positive = farther), how far it shifts on screen when
 * the camera moves by [cameraOffset] pixels at the focal plane.
 */
public fun parallaxShift(
    depth: Double,
    cameraOffset: Vec2,
    focalDistance: Double,
): Vec2 {
    require(focalDistance > 0.0) { "focal distance must be positive" }
    val factor = depth / (focalDistance + depth)
    return cameraOffset * -factor
}

/** Scale factor that keeps a layer's apparent size constant at [depth]. */
public fun depthCompensationScale(
    depth: Double,
    focalDistance: Double,
): Double {
    require(focalDistance > 0.0) { "focal distance must be positive" }
    return (focalDistance + depth) / focalDistance
}

/**
 * Keyframed camera move evaluated as a pure function of normalised time:
 * position follows a cubic bezier through control points while the look
 * target lerps (or slerps rotation when no target is given).
 */
public data class CameraMove(
    public val from: Camera3D,
    public val to: Camera3D,
    public val controlA: Vec3? = null,
    public val controlB: Vec3? = null,
    public val lookTargetFrom: Vec3? = null,
    public val lookTargetTo: Vec3? = null,
) {
    public fun at(t: Double): Camera3D {
        val clamped = t.coerceIn(0.0, 1.0)
        val position =
            if (controlA != null && controlB != null) {
                cubicBezier(from.position, controlA, controlB, to.position, clamped)
            } else {
                from.position.lerp(to.position, clamped)
            }
        val base =
            from.copy(
                position = position,
                fovYRadians = from.fovYRadians + (to.fovYRadians - from.fovYRadians) * clamped,
                orthoHeight = from.orthoHeight + (to.orthoHeight - from.orthoHeight) * clamped,
            )
        return if (lookTargetFrom != null && lookTargetTo != null) {
            base.lookingAt(lookTargetFrom.lerp(lookTargetTo, clamped))
        } else {
            base.copy(rotation = from.rotation.slerp(to.rotation, clamped))
        }
    }

    private fun cubicBezier(
        p0: Vec3,
        p1: Vec3,
        p2: Vec3,
        p3: Vec3,
        t: Double,
    ): Vec3 {
        val u = 1.0 - t
        return p0 * (u * u * u) + p1 * (3.0 * u * u * t) +
            p2 * (3.0 * u * t * t) + p3 * (t * t * t)
    }
}

/** Orbit rig: camera circling [target] at [radius], angles in radians. */
public data class OrbitRig(
    public val target: Vec3,
    public val radius: Double,
    public val azimuthRadians: Double,
    public val elevationRadians: Double,
    public val fovYRadians: Double = Math.toRadians(50.0),
) {
    init {
        require(radius > 0.0) { "orbit radius must be positive" }
    }

    public fun camera(): Camera3D {
        val elevation = elevationRadians.coerceIn(-Math.PI / 2 + 0.001, Math.PI / 2 - 0.001)
        val position =
            target +
                Vec3(
                    radius * kotlin.math.cos(elevation) * kotlin.math.sin(azimuthRadians),
                    radius * kotlin.math.sin(elevation),
                    radius * kotlin.math.cos(elevation) * kotlin.math.cos(azimuthRadians),
                )
        return Camera3D(position = position, fovYRadians = fovYRadians).lookingAt(target)
    }

    public fun rotatedBy(
        deltaAzimuth: Double,
        deltaElevation: Double,
    ): OrbitRig =
        copy(
            azimuthRadians = azimuthRadians + deltaAzimuth,
            elevationRadians = elevationRadians + deltaElevation,
        )

    public fun dolliedBy(factor: Double): OrbitRig = copy(radius = (radius * factor).coerceAtLeast(0.01))
}

/** Checks whether [value] is finite and inside the frustum depth range. */
public fun isDepthInRange(ndcZ: Double): Boolean = ndcZ.isFinite() && abs(ndcZ) <= 1.0
