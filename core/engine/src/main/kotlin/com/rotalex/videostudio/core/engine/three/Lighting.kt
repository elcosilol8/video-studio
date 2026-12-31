package com.rotalex.videostudio.core.engine.three

import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/** Linear-space RGB colour for shading math (components may exceed 1). */
public data class Color3(
    public val r: Double,
    public val g: Double,
    public val b: Double,
) {
    public operator fun plus(other: Color3): Color3 = Color3(r + other.r, g + other.g, b + other.b)

    public operator fun times(scalar: Double): Color3 = Color3(r * scalar, g * scalar, b * scalar)

    public operator fun times(other: Color3): Color3 = Color3(r * other.r, g * other.g, b * other.b)

    public fun lerp(
        other: Color3,
        t: Double,
    ): Color3 = Color3(r + (other.r - r) * t, g + (other.g - g) * t, b + (other.b - b) * t)

    public fun clamped01(): Color3 =
        Color3(
            r.coerceIn(0.0, 1.0),
            g.coerceIn(0.0, 1.0),
            b.coerceIn(0.0, 1.0),
        )

    public fun luminance(): Double = 0.2126 * r + 0.7152 * g + 0.0722 * b

    /** sRGB electro-optical transfer (linear -> display). */
    public fun toSrgb(): Color3 =
        Color3(
            linearToSrgb(r),
            linearToSrgb(g),
            linearToSrgb(b),
        )

    public fun toLinear(): Color3 =
        Color3(
            srgbToLinear(r),
            srgbToLinear(g),
            srgbToLinear(b),
        )

    /** Packs to 0xRRGGBB after clamping (no gamma conversion). */
    public fun toRgbInt(): Int {
        fun channel(v: Double): Int = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
        return (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    public fun toVec3(): Vec3 = Vec3(r, g, b)

    public companion object {
        public val BLACK: Color3 = Color3(0.0, 0.0, 0.0)
        public val WHITE: Color3 = Color3(1.0, 1.0, 1.0)

        public fun fromRgbInt(rgb: Int): Color3 =
            Color3(
                ((rgb shr 16) and 0xFF) / 255.0,
                ((rgb shr 8) and 0xFF) / 255.0,
                (rgb and 0xFF) / 255.0,
            )

        public fun fromVec3(v: Vec3): Color3 = Color3(v.x, v.y, v.z)

        public fun grey(value: Double): Color3 = Color3(value, value, value)
    }
}

public fun linearToSrgb(value: Double): Double {
    val v = value.coerceAtLeast(0.0)
    return if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1.0 / 2.4) - 0.055
}

public fun srgbToLinear(value: Double): Double {
    val v = value.coerceAtLeast(0.0)
    return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
}

/**
 * Surface material: Blinn-Phong parameters plus a metalness/roughness pair
 * mapped onto the same model, so glTF PBR materials degrade gracefully in
 * the software rasteriser instead of needing a second shading path.
 */
public data class Material3(
    public val albedo: Color3 = Color3.WHITE,
    public val opacity: Double = 1.0,
    public val emissive: Color3 = Color3.BLACK,
    public val specularColor: Color3 = Color3.WHITE,
    public val shininess: Double = 32.0,
    public val roughness: Double = 0.8,
    public val metalness: Double = 0.0,
    public val doubleSided: Boolean = false,
    public val unlit: Boolean = false,
    public val alphaCutoff: Double = 0.0,
) {
    init {
        require(opacity in 0.0..1.0) { "opacity must be in 0..1" }
        require(shininess >= 0.0) { "shininess must be non-negative" }
        require(roughness in 0.0..1.0 && metalness in 0.0..1.0) {
            "roughness/metalness must be in 0..1"
        }
    }

    public val isTransparent: Boolean get() = opacity < 1.0

    /** Effective specular tint: dielectrics reflect white, metals tint. */
    public fun effectiveSpecular(): Color3 = specularColor.lerp(albedo, metalness) * (0.04 + 0.96 * metalness)

    /** Shininess derived from roughness when the author only set roughness. */
    public fun effectiveShininess(): Double = if (shininess != 32.0) shininess else (1.0 - roughness).pow(2.0) * 256.0 + 1.0

    public companion object {
        public val MATTE_WHITE: Material3 = Material3()

        public fun unlit(
            color: Color3,
            opacity: Double = 1.0,
        ): Material3 = Material3(albedo = color, opacity = opacity, unlit = true)
    }
}

/** Light sources understood by the software shading model. */
public sealed interface Light3 {
    public val color: Color3
    public val intensity: Double

    /** Ambient term, added once per fragment. */
    public data class Ambient(
        override val color: Color3 = Color3.WHITE,
        override val intensity: Double = 0.2,
    ) : Light3

    /** Directional light; [direction] points from the scene toward the light. */
    public data class Directional(
        public val direction: Vec3,
        override val color: Color3 = Color3.WHITE,
        override val intensity: Double = 1.0,
    ) : Light3

    /** Point light with physical-ish inverse-square falloff. */
    public data class Point(
        public val position: Vec3,
        override val color: Color3 = Color3.WHITE,
        override val intensity: Double = 1.0,
        public val range: Double = 0.0,
    ) : Light3

    /** Spot light: cone around [direction] from [position]. */
    public data class Spot(
        public val position: Vec3,
        public val direction: Vec3,
        public val innerAngleRadians: Double,
        public val outerAngleRadians: Double,
        override val color: Color3 = Color3.WHITE,
        override val intensity: Double = 1.0,
        public val range: Double = 0.0,
    ) : Light3 {
        init {
            require(innerAngleRadians in 0.0..outerAngleRadians) {
                "inner angle must not exceed outer angle"
            }
        }
    }

    /** Hemisphere ambient: sky colour above, ground colour below. */
    public data class Hemisphere(
        public val skyColor: Color3,
        public val groundColor: Color3,
        override val intensity: Double = 0.5,
    ) : Light3 {
        override val color: Color3 get() = skyColor
    }
}

/** Distance attenuation shared by point/spot lights. */
public fun distanceAttenuation(
    distance: Double,
    range: Double,
): Double {
    val physical = 1.0 / max(1e-6, distance * distance)
    if (range <= 0.0) return physical
    val window = (1.0 - (distance / range).pow(4.0)).coerceIn(0.0, 1.0)
    return physical * window * window
}

/**
 * Blinn-Phong shading of one fragment. [normal] and [viewDirection] (from
 * surface toward camera) must be unit length. Returns linear RGB.
 */
public fun shadeFragment(
    material: Material3,
    worldPosition: Vec3,
    normal: Vec3,
    viewDirection: Vec3,
    lights: List<Light3>,
    albedoOverride: Color3? = null,
): Color3 {
    val albedo = albedoOverride ?: material.albedo
    if (material.unlit) return albedo + material.emissive
    var result = material.emissive
    val shininess = material.effectiveShininess()
    val specularTint = material.effectiveSpecular()
    for (light in lights) {
        when (light) {
            is Light3.Ambient ->
                result += albedo * light.color * light.intensity
            is Light3.Hemisphere -> {
                val mix = normal.y * 0.5 + 0.5
                val ambient = light.groundColor.lerp(light.skyColor, mix)
                result += albedo * ambient * light.intensity
            }
            is Light3.Directional -> {
                result +=
                    directLight(
                        albedo,
                        specularTint,
                        shininess,
                        normal,
                        viewDirection,
                        light.direction.normalized(),
                        light.color * light.intensity,
                    )
            }
            is Light3.Point -> {
                val toLight = light.position - worldPosition
                val distance = toLight.length()
                if (distance < 1e-9) continue
                val attenuation = distanceAttenuation(distance, light.range)
                result +=
                    directLight(
                        albedo,
                        specularTint,
                        shininess,
                        normal,
                        viewDirection,
                        toLight / distance,
                        light.color * (light.intensity * attenuation),
                    )
            }
            is Light3.Spot -> {
                val toLight = light.position - worldPosition
                val distance = toLight.length()
                if (distance < 1e-9) continue
                val lightDirection = toLight / distance
                val cosAngle = (-lightDirection).dot(light.direction.normalized())
                val cosInner = kotlin.math.cos(light.innerAngleRadians)
                val cosOuter = kotlin.math.cos(light.outerAngleRadians)
                if (cosAngle <= cosOuter) continue
                val coneFactor =
                    if (cosInner == cosOuter) {
                        1.0
                    } else {
                        ((cosAngle - cosOuter) / (cosInner - cosOuter)).coerceIn(0.0, 1.0)
                    }
                val attenuation = distanceAttenuation(distance, light.range) * coneFactor
                result +=
                    directLight(
                        albedo,
                        specularTint,
                        shininess,
                        normal,
                        viewDirection,
                        lightDirection,
                        light.color * (light.intensity * attenuation),
                    )
            }
        }
    }
    return result
}

private fun directLight(
    albedo: Color3,
    specularTint: Color3,
    shininess: Double,
    normal: Vec3,
    viewDirection: Vec3,
    lightDirection: Vec3,
    radiance: Color3,
): Color3 {
    val diffuseFactor = max(0.0, normal.dot(lightDirection))
    if (diffuseFactor <= 0.0) return Color3.BLACK
    val diffuse = albedo * radiance * diffuseFactor
    val halfVector = (lightDirection + viewDirection).normalized()
    val specularFactor = max(0.0, normal.dot(halfVector)).pow(shininess)
    // Fresnel (Schlick) with F0 from the specular tint luminance.
    val f0 = specularTint.luminance().coerceIn(0.0, 1.0)
    val cosTheta = max(0.0, viewDirection.dot(halfVector))
    val fresnel = f0 + (1.0 - f0) * (1.0 - cosTheta).pow(5.0)
    val specular = specularTint * radiance * (specularFactor * fresnel)
    return diffuse + specular
}

/** Exponential-squared fog factor in 0..1 (0 = clear, 1 = fully fogged). */
public fun fogFactor(
    distance: Double,
    density: Double,
): Double {
    val exponent = density * distance
    return (1.0 - kotlin.math.exp(-exponent * exponent)).coerceIn(0.0, 1.0)
}

/** Linear fog factor between [near] and [far]. */
public fun linearFogFactor(
    distance: Double,
    near: Double,
    far: Double,
): Double {
    require(far > near) { "fog far must exceed near" }
    return ((distance - near) / (far - near)).coerceIn(0.0, 1.0)
}

/** Applies fog colour blending to a shaded fragment. */
public fun applyFog(
    color: Color3,
    fogColor: Color3,
    factor: Double,
): Color3 = color.lerp(fogColor, factor.coerceIn(0.0, 1.0))

/**
 * ACES filmic tone mapping approximation (Narkowicz), for HDR-ish light
 * intensities coming from glTF emissive/point lights.
 */
public fun toneMapAces(color: Color3): Color3 {
    fun curve(v: Double): Double {
        val numerator = v * (2.51 * v + 0.03)
        val denominator = v * (2.43 * v + 0.59) + 0.14
        return (numerator / denominator).coerceIn(0.0, 1.0)
    }
    return Color3(curve(color.r), curve(color.g), curve(color.b))
}

/** Reinhard tone mapping. */
public fun toneMapReinhard(color: Color3): Color3 =
    Color3(
        color.r / (1.0 + color.r),
        color.g / (1.0 + color.g),
        color.b / (1.0 + color.b),
    )

/** Normal from a tangent-space normal map sample (rgb in 0..1). */
public fun unpackTangentNormal(sample: Color3): Vec3 = Vec3(sample.r * 2.0 - 1.0, sample.g * 2.0 - 1.0, sample.b * 2.0 - 1.0).normalized()

/**
 * Builds a tangent frame from a normal and UV derivatives (cotangent
 * method), for normal mapping without authored tangents.
 */
public fun cotangentFrame(
    normal: Vec3,
    edge1: Vec3,
    edge2: Vec3,
    deltaUv1: Vec2,
    deltaUv2: Vec2,
): Triple<Vec3, Vec3, Vec3> {
    val determinant = deltaUv1.x * deltaUv2.y - deltaUv2.x * deltaUv1.y
    if (kotlin.math.abs(determinant) < 1e-12) {
        val tangent = normal.anyPerpendicular()
        return Triple(tangent, normal.cross(tangent), normal)
    }
    val inv = 1.0 / determinant
    var tangent = (edge1 * deltaUv2.y - edge2 * deltaUv1.y) * inv
    tangent = (tangent - normal * normal.dot(tangent)).normalized()
    val bitangent = normal.cross(tangent)
    return Triple(tangent, bitangent, normal)
}

/** Checks the sqrt domain used by shading helpers stays finite. */
public fun safeSqrt(value: Double): Double = sqrt(max(0.0, value))
