package com.rotalex.videostudio.core.engine.engine2.kernel

import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic procedural noise: value noise, gradient (Perlin) noise,
 * fBm, Voronoi and domain warping. All hash-based on integer lattice
 * coordinates with a fixed seed, so a background rendered today is
 * bit-identical next year — a CAS identity requirement for generative
 * pattern backgrounds.
 */
object NoiseFields {
    /** Integer lattice hash to [0,1). Stable across platforms. */
    fun hash2(
        ix: Long,
        iy: Long,
        seed: Long,
    ): Double {
        var h = seed
        h = h xor (ix * -7046029254386353131L)
        h = h xor (iy * -4658895280553007687L)
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = (h xor (h ushr 27)) * -7723592293110705685L
        h = h xor (h ushr 31)
        return (h ushr 11).toDouble() / (1L shl 53)
    }

    private fun fade(t: Double): Double = t * t * t * (t * (t * 6 - 15) + 10)

    fun valueNoise(
        x: Double,
        y: Double,
        seed: Long,
    ): Double {
        val ix = floor(x).toLong()
        val iy = floor(y).toLong()
        val fx = x - ix
        val fy = y - iy
        val a = hash2(ix, iy, seed)
        val b = hash2(ix + 1, iy, seed)
        val c = hash2(ix, iy + 1, seed)
        val d = hash2(ix + 1, iy + 1, seed)
        val ux = fade(fx)
        val uy = fade(fy)
        return a + (b - a) * ux + (c - a) * uy + (a - b - c + d) * ux * uy
    }

    private fun gradient(
        ix: Long,
        iy: Long,
        seed: Long,
    ): Pair<Double, Double> {
        val angle = hash2(ix, iy, seed xor 0x5DEECE66DL) * 2 * Math.PI
        return cos(angle) to sin(angle)
    }

    /** Perlin gradient noise, roughly in [-1,1]. */
    fun perlin(
        x: Double,
        y: Double,
        seed: Long,
    ): Double {
        val ix = floor(x).toLong()
        val iy = floor(y).toLong()
        val fx = x - ix
        val fy = y - iy

        fun dot(
            cx: Long,
            cy: Long,
            dx: Double,
            dy: Double,
        ): Double {
            val (gx, gy) = gradient(cx, cy, seed)
            return gx * dx + gy * dy
        }
        val n00 = dot(ix, iy, fx, fy)
        val n10 = dot(ix + 1, iy, fx - 1, fy)
        val n01 = dot(ix, iy + 1, fx, fy - 1)
        val n11 = dot(ix + 1, iy + 1, fx - 1, fy - 1)
        val ux = fade(fx)
        val uy = fade(fy)
        val top = n00 + (n10 - n00) * ux
        val bottom = n01 + (n11 - n01) * ux
        return (top + (bottom - top) * uy) * 1.4142
    }

    /** Fractal Brownian motion over value noise, output in [0,1]. */
    fun fbm(
        x: Double,
        y: Double,
        seed: Long,
        octaves: Int = 5,
        lacunarity: Double = 2.0,
        gain: Double = 0.5,
    ): Double {
        require(octaves >= 1)
        var amplitude = 1.0
        var frequency = 1.0
        var sum = 0.0
        var normalization = 0.0
        for (octave in 0 until octaves) {
            sum += amplitude * valueNoise(x * frequency, y * frequency, seed + octave * 101L)
            normalization += amplitude
            amplitude *= gain
            frequency *= lacunarity
        }
        return sum / normalization
    }

    /** Ridged fBm for mountain/vein patterns, output in [0,1]. */
    fun ridged(
        x: Double,
        y: Double,
        seed: Long,
        octaves: Int = 5,
    ): Double {
        var amplitude = 1.0
        var frequency = 1.0
        var sum = 0.0
        var normalization = 0.0
        for (octave in 0 until octaves) {
            val n = 1.0 - abs(perlin(x * frequency, y * frequency, seed + octave * 77L))
            sum += amplitude * n * n
            normalization += amplitude
            amplitude *= 0.5
            frequency *= 2.0
        }
        return (sum / normalization).coerceIn(0.0, 1.0)
    }

    data class VoronoiResult(
        val f1: Double,
        val f2: Double,
        val cellId: Long,
    ) {
        val edgeDistance: Double get() = f2 - f1
    }

    /** Voronoi F1/F2 distances and nearest cell id. */
    fun voronoi(
        x: Double,
        y: Double,
        seed: Long,
    ): VoronoiResult {
        val ix = floor(x).toLong()
        val iy = floor(y).toLong()
        var f1 = Double.MAX_VALUE
        var f2 = Double.MAX_VALUE
        var cellId = 0L
        for (dy in -1..1) {
            for (dx in -1..1) {
                val cx = ix + dx
                val cy = iy + dy
                val px = cx + hash2(cx, cy, seed)
                val py = cy + hash2(cx, cy, seed xor 0x123456789L)
                val dist = sqrt((x - px) * (x - px) + (y - py) * (y - py))
                if (dist < f1) {
                    f2 = f1
                    f1 = dist
                    cellId = cx * 73856093L xor cy * 19349663L
                } else if (dist < f2) {
                    f2 = dist
                }
            }
        }
        return VoronoiResult(f1, f2, cellId)
    }

    /** Domain-warped fBm: organic marble/cloud patterns. */
    fun warpedFbm(
        x: Double,
        y: Double,
        seed: Long,
        warpStrength: Double = 4.0,
    ): Double {
        val qx = fbm(x, y, seed, octaves = 4)
        val qy = fbm(x + 5.2, y + 1.3, seed xor 0xABCDEFL, octaves = 4)
        return fbm(
            x + warpStrength * qx,
            y + warpStrength * qy,
            seed xor 0x13579BDFL,
            octaves = 5,
        )
    }

    /** Render a noise field into a grayscale image. */
    fun renderField(
        width: Int,
        height: Int,
        scale: Double,
        field: (Double, Double) -> Double,
    ): RgbaImage {
        require(width > 0 && height > 0 && scale > 0.0)
        val image = RgbaImage(width, height, FloatArray(width * height * 4))
        for (y in 0 until height) {
            for (x in 0 until width) {
                val value = field(x * scale, y * scale).coerceIn(0.0, 1.0).toFloat()
                image.set(x, y, value, value, value, 1f)
            }
        }
        return image
    }

    /** Stable seed from a string (preset + params), for pattern identity. */
    fun seedFrom(text: String): Long = Hashing.fnv1a64(text)
}
