package com.rotalex.videostudio.core.engine.temporal

import com.rotalex.videostudio.core.engine.masks.Point2
import com.rotalex.videostudio.core.engine.masks.Rgba
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** 3D vector; camera space uses x right, y down, z away from viewer. */
data class Vec3(
    val x: Double,
    val y: Double,
    val z: Double,
) {
    /** Vector sum. */
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)

    /** Vector difference. */
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)

    /** Scalar scale. */
    operator fun times(scale: Double): Vec3 = Vec3(x * scale, y * scale, z * scale)

    /** Dot product. */
    fun dot(other: Vec3): Double = x * other.x + y * other.y + z * other.z

    /** Cross product. */
    fun cross(other: Vec3): Vec3 =
        Vec3(
            y * other.z - z * other.y,
            z * other.x - x * other.z,
            x * other.y - y * other.x,
        )

    /** Euclidean length. */
    val length: Double get() = sqrt(dot(this))

    /** Unit vector; zero stays zero. */
    fun normalized(): Vec3 {
        val len = length
        return if (len == 0.0) Vec3(0.0, 0.0, 0.0) else Vec3(x / len, y / len, z / len)
    }

    /** Linear interpolation toward [other]. */
    fun lerp(
        other: Vec3,
        t: Double,
    ): Vec3 =
        Vec3(
            x + (other.x - x) * t,
            y + (other.y - y) * t,
            z + (other.z - z) * t,
        )

    companion object {
        /** Origin. */
        val ZERO: Vec3 = Vec3(0.0, 0.0, 0.0)
    }
}

/** A flat layer placed in 2.5D space: position, depth, size, rotation. */
data class Layer25D(
    val id: String,
    val center: Vec3,
    val widthPx: Double,
    val heightPx: Double,
    val rotationXDeg: Double = 0.0,
    val rotationYDeg: Double = 0.0,
    val rotationZDeg: Double = 0.0,
    val opacity: Double = 1.0,
    val castsShadow: Boolean = false,
    val receivesShadow: Boolean = false,
) {
    init {
        require(id.isNotBlank()) { "id must not be blank" }
        require(widthPx > 0 && heightPx > 0) { "layer size must be positive" }
        require(opacity in 0.0..1.0) { "opacity out of range" }
    }
}

/** Pinhole camera for 2.5D scenes. */
data class Camera25D(
    val position: Vec3 = Vec3(0.0, 0.0, 0.0),
    val focalLengthPx: Double = 1000.0,
    val viewportWidthPx: Double = 1080.0,
    val viewportHeightPx: Double = 1920.0,
    val yawDeg: Double = 0.0,
    val pitchDeg: Double = 0.0,
    val rollDeg: Double = 0.0,
) {
    init {
        require(focalLengthPx > 0) { "focal length must be positive" }
        require(viewportWidthPx > 0 && viewportHeightPx > 0) { "viewport must be positive" }
    }

    /** Vertical field of view in degrees. */
    val verticalFovDeg: Double
        get() = Math.toDegrees(2.0 * kotlin.math.atan(viewportHeightPx / 2.0 / focalLengthPx))

    /** Horizontal field of view in degrees. */
    val horizontalFovDeg: Double
        get() = Math.toDegrees(2.0 * kotlin.math.atan(viewportWidthPx / 2.0 / focalLengthPx))

    /** Focal length that yields [fovDeg] vertical FOV on this viewport. */
    fun focalForVerticalFov(fovDeg: Double): Double {
        require(fovDeg in 1.0..179.0) { "fov out of range" }
        return viewportHeightPx / 2.0 / tan(Math.toRadians(fovDeg) / 2.0)
    }

    /**
     * Projects a world point to screen pixels. Returns null when the point
     * is behind the camera. Screen origin is top-left, y down.
     */
    fun project(point: Vec3): ProjectedPoint? {
        val relative = point - position
        val rotated = rotate(relative, -yawDeg, -pitchDeg, -rollDeg)
        if (rotated.z <= 1e-9) return null
        val scale = focalLengthPx / rotated.z
        return ProjectedPoint(
            screen =
                Point2(
                    viewportWidthPx / 2.0 + rotated.x * scale,
                    viewportHeightPx / 2.0 + rotated.y * scale,
                ),
            depth = rotated.z,
            scale = scale,
        )
    }

    /** Parallax factor of a depth: how much screen motion per camera unit. */
    fun parallaxFactor(depthZ: Double): Double {
        val relative = depthZ - position.z
        return if (relative <= 0.0) 0.0 else focalLengthPx / relative / focalLengthPx * 1000.0 / 1000.0 * (1000.0 / relative)
    }

    /** Screen displacement of a point at [depthZ] when camera moves by [delta]. */
    fun parallaxShift(
        depthZ: Double,
        delta: Point2,
    ): Point2 {
        val relative = depthZ - position.z
        if (relative <= 0.0) return Point2.ZERO
        val scale = focalLengthPx / relative
        return Point2(-delta.x * scale, -delta.y * scale)
    }

    companion object {
        /** Rotates [v] by yaw (Y), pitch (X), roll (Z), degrees, y-down. */
        fun rotate(
            v: Vec3,
            yawDeg: Double,
            pitchDeg: Double,
            rollDeg: Double,
        ): Vec3 {
            var result = v
            if (yawDeg != 0.0) {
                val rad = Math.toRadians(yawDeg)
                val c = cos(rad)
                val s = sin(rad)
                result = Vec3(result.x * c + result.z * s, result.y, -result.x * s + result.z * c)
            }
            if (pitchDeg != 0.0) {
                val rad = Math.toRadians(pitchDeg)
                val c = cos(rad)
                val s = sin(rad)
                result = Vec3(result.x, result.y * c - result.z * s, result.y * s + result.z * c)
            }
            if (rollDeg != 0.0) {
                val rad = Math.toRadians(rollDeg)
                val c = cos(rad)
                val s = sin(rad)
                result = Vec3(result.x * c - result.y * s, result.x * s + result.y * c, result.z)
            }
            return result
        }
    }
}

/** A projected point with depth and perspective scale. */
data class ProjectedPoint(
    val screen: Point2,
    val depth: Double,
    val scale: Double,
)

/** A layer after projection: screen quad corners and painter order key. */
data class ProjectedLayer(
    val layer: Layer25D,
    val corners: List<ProjectedPoint>,
    val centerDepth: Double,
    val screenScale: Double,
    val facingCamera: Boolean,
) {
    /** Screen-space bounding box of the quad, or null if any corner clipped. */
    fun screenBounds(): com.rotalex.videostudio.core.engine.masks.Rect2? {
        if (corners.isEmpty()) return null
        return com.rotalex.videostudio.core.engine.masks.Rect2(
            corners.minOf { it.screen.x },
            corners.minOf { it.screen.y },
            corners.maxOf { it.screen.x },
            corners.maxOf { it.screen.y },
        )
    }
}

/**
 * 2.5D scene evaluation: project flat layers through a pinhole camera,
 * sort back-to-front, and answer visibility/parallax questions. This is
 * the math behind parallax cards, multiplane scenes and fake-3D titles;
 * rasterisation stays with the renderer.
 */
object Scene25D {
    /** World-space corners of [layer] (TL, TR, BR, BL before rotation). */
    fun layerCorners(layer: Layer25D): List<Vec3> {
        val halfW = layer.widthPx / 2.0
        val halfH = layer.heightPx / 2.0
        val local =
            listOf(
                Vec3(-halfW, -halfH, 0.0),
                Vec3(halfW, -halfH, 0.0),
                Vec3(halfW, halfH, 0.0),
                Vec3(-halfW, halfH, 0.0),
            )
        return local.map { corner ->
            val rotated =
                Camera25D.rotate(
                    corner,
                    layer.rotationYDeg,
                    layer.rotationXDeg,
                    layer.rotationZDeg,
                )
            layer.center + rotated
        }
    }

    /** Layer normal after rotation (starts facing the viewer, -z). */
    fun layerNormal(layer: Layer25D): Vec3 =
        Camera25D
            .rotate(Vec3(0.0, 0.0, -1.0), layer.rotationYDeg, layer.rotationXDeg, layer.rotationZDeg)
            .normalized()

    /** Projects one layer; null when fully behind the camera. */
    fun projectLayer(
        camera: Camera25D,
        layer: Layer25D,
    ): ProjectedLayer? {
        val corners = layerCorners(layer).mapNotNull { camera.project(it) }
        if (corners.isEmpty()) return null
        val centerProjection = camera.project(layer.center)
        val normal = layerNormal(layer)
        val toCamera = (camera.position - layer.center).normalized()
        return ProjectedLayer(
            layer = layer,
            corners = corners,
            centerDepth = centerProjection?.depth ?: corners.map { it.depth }.average(),
            screenScale = centerProjection?.scale ?: corners.map { it.scale }.average(),
            facingCamera = normal.dot(toCamera) > 0.0,
        )
    }

    /** Projects and sorts layers back-to-front (painter's algorithm). */
    fun projectScene(
        camera: Camera25D,
        layers: List<Layer25D>,
    ): List<ProjectedLayer> =
        layers
            .mapNotNull { projectLayer(camera, it) }
            .sortedByDescending { it.centerDepth }

    /**
     * Depth-of-field blur radius (px) for a layer at [depth] when focus is
     * at [focusDepth] with aperture strength [aperture]. Simple thin-lens
     * approximation: blur grows with relative depth error.
     */
    fun defocusBlurPx(
        depth: Double,
        focusDepth: Double,
        aperture: Double,
        maxBlurPx: Double = 24.0,
    ): Double {
        require(focusDepth > 0 && depth > 0) { "depths must be positive" }
        val relative = abs(depth - focusDepth) / focusDepth
        return min(maxBlurPx, relative * aperture * 100.0)
    }

    /** Atmospheric haze factor 0..1 at [depth] between near/far planes. */
    fun fogFactor(
        depth: Double,
        near: Double,
        far: Double,
    ): Double {
        require(far > near) { "far must exceed near" }
        return ((depth - near) / (far - near)).coerceIn(0.0, 1.0)
    }

    /** Applies fog colour mixing to [color] by [factor]. */
    fun applyFog(
        color: Rgba,
        fogColor: Rgba,
        factor: Double,
    ): Rgba {
        val f = factor.coerceIn(0.0, 1.0).toFloat()
        return Rgba(
            color.r + (fogColor.r - color.r) * f,
            color.g + (fogColor.g - color.g) * f,
            color.b + (fogColor.b - color.b) * f,
            color.a,
        )
    }

    /**
     * Camera dolly that keeps a subject the same screen size while depth
     * changes (dolly-zoom / vertigo): focal scales with distance.
     */
    fun dollyZoomFocal(
        baseFocalPx: Double,
        baseDistance: Double,
        newDistance: Double,
    ): Double {
        require(baseDistance > 0 && newDistance > 0) { "distances must be positive" }
        return baseFocalPx * newDistance / baseDistance
    }
}

/** Light types for 2.5D shading. */
enum class LightKind { AMBIENT, POINT, SPOT, PARALLEL }

/** A light in the 2.5D scene. */
data class Light25D(
    val id: String,
    val kind: LightKind,
    val color: Rgba = Rgba.WHITE,
    val intensity: Double = 1.0,
    val position: Vec3 = Vec3.ZERO,
    val direction: Vec3 = Vec3(0.0, 0.0, 1.0),
    val coneAngleDeg: Double = 45.0,
    val falloff: Double = 1.0,
    val castsShadow: Boolean = false,
) {
    init {
        require(intensity >= 0.0) { "intensity must be >= 0" }
        require(coneAngleDeg in 0.0..180.0) { "cone angle out of range" }
    }
}

/**
 * Lambertian lighting for flat layers plus analytic shadow projection:
 * a layer's quad is projected along the light direction onto a receiver
 * plane, giving the shadow quad the renderer fills with soft edges.
 */
object Lighting25D {
    /**
     * Diffuse irradiance at [point] with surface [normal] from [lights].
     * Returns RGB multipliers (may exceed 1 with strong lights).
     */
    fun irradiance(
        point: Vec3,
        normal: Vec3,
        lights: List<Light25D>,
    ): Rgba {
        var r = 0.0
        var g = 0.0
        var b = 0.0
        val n = normal.normalized()
        for (light in lights) {
            val contribution =
                when (light.kind) {
                    LightKind.AMBIENT -> light.intensity
                    LightKind.PARALLEL -> {
                        val toLight = (light.direction * -1.0).normalized()
                        max(0.0, n.dot(toLight)) * light.intensity
                    }
                    LightKind.POINT, LightKind.SPOT -> {
                        val toLightVector = light.position - point
                        val distance = toLightVector.length
                        if (distance == 0.0) {
                            0.0
                        } else {
                            val toLight = toLightVector.normalized()
                            var value =
                                max(0.0, n.dot(toLight)) * light.intensity /
                                    (1.0 + light.falloff * distance * distance / 1_000_000.0)
                            if (light.kind == LightKind.SPOT) {
                                val spotDir = light.direction.normalized()
                                val cosAngle = (point - light.position).normalized().dot(spotDir)
                                val cosCone = cos(Math.toRadians(light.coneAngleDeg))
                                val spotFactor =
                                    if (cosAngle <= cosCone) {
                                        0.0
                                    } else {
                                        ((cosAngle - cosCone) / (1.0 - cosCone)).coerceIn(0.0, 1.0)
                                    }
                                value *= spotFactor * spotFactor
                            }
                            value
                        }
                    }
                }
            r += light.color.r * contribution
            g += light.color.g * contribution
            b += light.color.b * contribution
        }
        return Rgba(r.toFloat(), g.toFloat(), b.toFloat(), 1f)
    }

    /** Shades [base] colour by irradiance at a layer centre. */
    fun shade(
        base: Rgba,
        layer: Layer25D,
        lights: List<Light25D>,
    ): Rgba {
        val light = irradiance(layer.center, Scene25D.layerNormal(layer), lights)
        return Rgba(base.r * light.r, base.g * light.g, base.b * light.b, base.a)
    }

    /**
     * Projects [layer]'s corners along [light] direction onto the plane
     * z = [receiverZ]. Null when the light cannot cast onto that plane
     * (parallel light pointing away, or receiver behind the layer).
     */
    fun shadowQuad(
        layer: Layer25D,
        light: Light25D,
        receiverZ: Double,
    ): List<Vec3>? {
        val corners = Scene25D.layerCorners(layer)
        val projected = mutableListOf<Vec3>()
        for (corner in corners) {
            val direction =
                when (light.kind) {
                    LightKind.PARALLEL -> light.direction.normalized()
                    LightKind.POINT, LightKind.SPOT -> (corner - light.position).normalized()
                    LightKind.AMBIENT -> return null
                }
            if (abs(direction.z) < 1e-9) return null
            val t = (receiverZ - corner.z) / direction.z
            if (t < 0.0) return null
            projected += corner + direction * t
        }
        return projected
    }

    /**
     * Shadow softness radius (px) growing with caster-receiver distance,
     * the standard fake for area-light penumbra.
     */
    fun shadowBlurPx(
        casterZ: Double,
        receiverZ: Double,
        lightRadiusPx: Double = 40.0,
    ): Double {
        val distance = abs(receiverZ - casterZ)
        return min(64.0, distance / 1000.0 * lightRadiusPx)
    }

    /** Shadow opacity diluted by blur (energy conservation fake). */
    fun shadowOpacity(
        baseOpacity: Double,
        blurPx: Double,
    ): Double = (baseOpacity / (1.0 + blurPx / 24.0)).coerceIn(0.0, 1.0)
}
