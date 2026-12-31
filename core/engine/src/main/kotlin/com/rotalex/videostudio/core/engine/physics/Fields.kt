package com.rotalex.videostudio.core.engine.physics

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic gradient (Perlin-style) noise with fbm octaves. Pure
 * function of position and seed: no permutation table state, so fields
 * are identical across runs and checkpoint restores.
 */
public class GradientNoise(
    public val seed: Long = 0L,
) {
    /** Noise in roughly [-1, 1] at (x, y). */
    public fun noise2(
        x: Double,
        y: Double,
    ): Double {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        val xf = x - xi
        val yf = y - yi
        val u = fade(xf)
        val v = fade(yf)
        val n00 = gradient2(xi, yi, xf, yf)
        val n10 = gradient2(xi + 1, yi, xf - 1.0, yf)
        val n01 = gradient2(xi, yi + 1, xf, yf - 1.0)
        val n11 = gradient2(xi + 1, yi + 1, xf - 1.0, yf - 1.0)
        return lerp(lerp(n00, n10, u), lerp(n01, n11, u), v) * SQRT2
    }

    /** Noise in roughly [-1, 1] at (x, y, z). */
    public fun noise3(
        x: Double,
        y: Double,
        z: Double,
    ): Double {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        val zi = floor(z).toInt()
        val xf = x - xi
        val yf = y - yi
        val zf = z - zi
        val u = fade(xf)
        val v = fade(yf)
        val w = fade(zf)

        fun corner(
            dx: Int,
            dy: Int,
            dz: Int,
        ): Double = gradient3(xi + dx, yi + dy, zi + dz, xf - dx, yf - dy, zf - dz)
        val x00 = lerp(corner(0, 0, 0), corner(1, 0, 0), u)
        val x10 = lerp(corner(0, 1, 0), corner(1, 1, 0), u)
        val x01 = lerp(corner(0, 0, 1), corner(1, 0, 1), u)
        val x11 = lerp(corner(0, 1, 1), corner(1, 1, 1), u)
        return lerp(lerp(x00, x10, v), lerp(x01, x11, v), w)
    }

    /** Fractal Brownian motion in 2D, normalized to roughly [-1, 1]. */
    public fun fbm2(
        x: Double,
        y: Double,
        octaves: Int = 4,
        lacunarity: Double = 2.0,
        gain: Double = 0.5,
    ): Double {
        require(octaves >= 1) { "octaves must be >= 1" }
        var sum = 0.0
        var amplitude = 1.0
        var frequency = 1.0
        var norm = 0.0
        repeat(octaves) {
            sum += amplitude * noise2(x * frequency, y * frequency)
            norm += amplitude
            amplitude *= gain
            frequency *= lacunarity
        }
        return sum / norm
    }

    /** Fractal Brownian motion in 3D. */
    public fun fbm3(
        x: Double,
        y: Double,
        z: Double,
        octaves: Int = 4,
        lacunarity: Double = 2.0,
        gain: Double = 0.5,
    ): Double {
        require(octaves >= 1) { "octaves must be >= 1" }
        var sum = 0.0
        var amplitude = 1.0
        var frequency = 1.0
        var norm = 0.0
        repeat(octaves) {
            sum += amplitude * noise3(x * frequency, y * frequency, z * frequency)
            norm += amplitude
            amplitude *= gain
            frequency *= lacunarity
        }
        return sum / norm
    }

    /** Ridged fbm (1 - |noise|), good for filaments. */
    public fun ridged2(
        x: Double,
        y: Double,
        octaves: Int = 4,
    ): Double {
        var sum = 0.0
        var amplitude = 1.0
        var frequency = 1.0
        var norm = 0.0
        repeat(octaves) {
            val n = 1.0 - kotlin.math.abs(noise2(x * frequency, y * frequency))
            sum += amplitude * n * n
            norm += amplitude
            amplitude *= 0.5
            frequency *= 2.0
        }
        return sum / norm
    }

    private fun gradient2(
        xi: Int,
        yi: Int,
        dx: Double,
        dy: Double,
    ): Double {
        val hash = SeededRng.hash2(xi, yi) xor seed
        // 8 gradient directions.
        return when ((hash and 7L).toInt()) {
            0 -> dx + dy
            1 -> dx - dy
            2 -> -dx + dy
            3 -> -dx - dy
            4 -> dx
            5 -> -dx
            6 -> dy
            else -> -dy
        }
    }

    private fun gradient3(
        xi: Int,
        yi: Int,
        zi: Int,
        dx: Double,
        dy: Double,
        dz: Double,
    ): Double {
        val hash = SeededRng.hash3(xi, yi, zi) xor seed
        return when ((hash % 12L).toInt().let { if (it < 0) it + 12 else it }) {
            0 -> dx + dy
            1 -> -dx + dy
            2 -> dx - dy
            3 -> -dx - dy
            4 -> dx + dz
            5 -> -dx + dz
            6 -> dx - dz
            7 -> -dx - dz
            8 -> dy + dz
            9 -> -dy + dz
            10 -> dy - dz
            else -> -dy - dz
        }
    }

    private fun fade(t: Double): Double = t * t * t * (t * (t * 6.0 - 15.0) + 10.0)

    private fun lerp(
        a: Double,
        b: Double,
        t: Double,
    ): Double = a + t * (b - a)

    private companion object {
        val SQRT2: Double = sqrt(2.0)
    }
}

/** A 2D force/velocity field sampled at a position and time. */
public fun interface Vec2Field {
    /** Field value at [position], [timeSeconds]. */
    public fun sample(
        position: Vec2,
        timeSeconds: Double,
    ): Vec2
}

/** Field combinators and common analytic fields. */
public object Fields {
    /** Constant field. */
    public fun uniform(value: Vec2): Vec2Field = Vec2Field { _, _ -> value }

    /** Gravity-like constant downward field. */
    public fun gravity(strength: Double = 9.81): Vec2Field = uniform(Vec2(0.0, strength))

    /** Sum of two fields. */
    public fun sum(
        a: Vec2Field,
        b: Vec2Field,
    ): Vec2Field = Vec2Field { p, t -> a.sample(p, t) + b.sample(p, t) }

    /** Field scaled by a constant. */
    public fun scaled(
        field: Vec2Field,
        factor: Double,
    ): Vec2Field = Vec2Field { p, t -> field.sample(p, t) * factor }

    /** Vortex around [center]; positive strength is counter-clockwise. */
    public fun vortex(
        center: Vec2,
        strength: Double,
        falloffRadius: Double = 0.0,
    ): Vec2Field =
        Vec2Field { p, _ ->
            val delta = p - center
            val distSq = delta.lengthSquared
            if (distSq < 1e-12) {
                Vec2.ZERO
            } else {
                val falloff =
                    if (falloffRadius > 0.0) {
                        exp(-distSq / (falloffRadius * falloffRadius))
                    } else {
                        1.0 / sqrt(distSq)
                    }
                delta.perpendicular().normalized() * (strength * falloff)
            }
        }

    /** Attractor (positive strength) or repeller (negative) at [center]. */
    public fun attractor(
        center: Vec2,
        strength: Double,
        softening: Double = 1.0,
    ): Vec2Field =
        Vec2Field { p, _ ->
            val delta = center - p
            val distSq = delta.lengthSquared + softening * softening
            delta * (strength / (distSq * sqrt(distSq)))
        }

    /** Radial outflow from [center]. */
    public fun radial(
        center: Vec2,
        strength: Double,
    ): Vec2Field = Vec2Field { p, _ -> (p - center).normalized() * strength }

    /** Sinusoidal wave field. */
    public fun wave(
        amplitude: Double,
        frequency: Double,
        speed: Double,
    ): Vec2Field =
        Vec2Field { p, t ->
            Vec2(
                amplitude * sin(frequency * p.y + speed * t),
                amplitude * cos(frequency * p.x + speed * t),
            )
        }

    /**
     * Divergence-free curl field from an fbm potential: particles swirl
     * without clumping, the standard trick for smoke/flow looks.
     */
    public fun curl(
        noise: GradientNoise,
        scale: Double = 1.0,
        strength: Double = 1.0,
        octaves: Int = 4,
        timeScale: Double = 0.1,
    ): Vec2Field =
        Vec2Field { p, t ->
            val eps = 0.01
            val x = p.x * scale
            val y = p.y * scale
            val z = t * timeScale
            val dPsiDy =
                (
                    noise.fbm3(x, y + eps, z, octaves) -
                        noise.fbm3(x, y - eps, z, octaves)
                ) / (2.0 * eps)
            val dPsiDx =
                (
                    noise.fbm3(x + eps, y, z, octaves) -
                        noise.fbm3(x - eps, y, z, octaves)
                ) / (2.0 * eps)
            Vec2(dPsiDy, -dPsiDx) * (strength * scale)
        }

    /** Curl field advected by time offset in the potential. */
    public fun curlAnimated(
        noise: GradientNoise,
        scale: Double,
        strength: Double,
        drift: Vec2,
    ): Vec2Field {
        val base = curl(noise, scale, strength, octaves = 3, timeScale = 0.0)
        return Vec2Field { p, t -> base.sample(p + drift * t, 0.0) }
    }
}

/** 3D curl of a vector potential built from three noise channels. */
public class CurlField3(
    private val noise: GradientNoise,
    public val scale: Double = 1.0,
    public val strength: Double = 1.0,
) {
    /** Curl at [position]; divergence-free by construction. */
    public fun sample(
        position: Vec3,
        timeSeconds: Double = 0.0,
    ): Vec3 {
        val eps = 0.01
        val p = position * scale
        val t = timeSeconds * 0.1

        fun potential(q: Vec3): Vec3 =
            Vec3(
                noise.noise3(q.x, q.y, q.z + t),
                noise.noise3(q.x + 31.7, q.y, q.z + t),
                noise.noise3(q.x, q.y + 47.3, q.z + t),
            )
        val dx = potential(p + Vec3(eps, 0.0, 0.0)) - potential(p - Vec3(eps, 0.0, 0.0))
        val dy = potential(p + Vec3(0.0, eps, 0.0)) - potential(p - Vec3(0.0, eps, 0.0))
        val dz = potential(p + Vec3(0.0, 0.0, eps)) - potential(p - Vec3(0.0, 0.0, eps))
        val inv = 1.0 / (2.0 * eps)
        return Vec3(
            (dy.z - dz.y) * inv,
            (dz.x - dx.z) * inv,
            (dx.y - dy.x) * inv,
        ) * (strength * scale)
    }
}
