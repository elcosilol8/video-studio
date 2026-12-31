package com.rotalex.videostudio.core.engine.engine2.kernel

import com.rotalex.videostudio.core.engine.engine2.core.Vec2
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Signed-distance-field shapes: the math behind resolution-independent
 * masks, rounded rectangles, rings and metaball-style blends (without
 * touching idea 9's in-progress implementation). SDFs compose with
 * min/max and smooth-min, and render at any density from the same
 * definition — which is why density belongs in the CAS key.
 */

fun interface Sdf {
    /** Signed distance: negative inside, positive outside, 0 on boundary. */
    fun distance(point: Vec2): Double
}

object SdfShapes {
    fun circle(
        center: Vec2,
        radius: Double,
    ): Sdf {
        require(radius > 0.0)
        return Sdf { point -> point.distanceTo(center) - radius }
    }

    fun box(
        center: Vec2,
        halfWidth: Double,
        halfHeight: Double,
    ): Sdf {
        require(halfWidth > 0.0 && halfHeight > 0.0)
        return Sdf { point ->
            val dx = abs(point.x - center.x) - halfWidth
            val dy = abs(point.y - center.y) - halfHeight
            val outside = sqrt(max(dx, 0.0) * max(dx, 0.0) + max(dy, 0.0) * max(dy, 0.0))
            val inside = min(max(dx, dy), 0.0)
            outside + inside
        }
    }

    fun roundedBox(
        center: Vec2,
        halfWidth: Double,
        halfHeight: Double,
        cornerRadius: Double,
    ): Sdf {
        require(cornerRadius >= 0.0 && cornerRadius <= min(halfWidth, halfHeight))
        val inner = box(center, halfWidth - cornerRadius, halfHeight - cornerRadius)
        return Sdf { point -> inner.distance(point) - cornerRadius }
    }

    fun ring(
        center: Vec2,
        radius: Double,
        thickness: Double,
    ): Sdf {
        require(radius > 0.0 && thickness > 0.0)
        return Sdf { point -> abs(point.distanceTo(center) - radius) - thickness / 2 }
    }

    fun segment(
        a: Vec2,
        b: Vec2,
        thickness: Double,
    ): Sdf {
        require(thickness > 0.0)
        return Sdf { point ->
            val pa = point - a
            val ba = b - a
            val h = (pa.dot(ba) / ba.lengthSquared()).coerceIn(0.0, 1.0)
            (pa - ba * h).length() - thickness / 2
        }
    }

    fun ellipse(
        center: Vec2,
        radiusX: Double,
        radiusY: Double,
    ): Sdf {
        require(radiusX > 0.0 && radiusY > 0.0)
        return Sdf { point ->
            // Approximate SDF (iq): good enough for masks, exact on axes.
            val p = Vec2(abs(point.x - center.x), abs(point.y - center.y))
            val k0 = Vec2(p.x / radiusX, p.y / radiusY).length()
            val k1 = Vec2(p.x / (radiusX * radiusX), p.y / (radiusY * radiusY)).length()
            if (k1 == 0.0) -min(radiusX, radiusY) else k0 * (k0 - 1.0) / k1
        }
    }

    fun union(
        a: Sdf,
        b: Sdf,
    ): Sdf = Sdf { point -> min(a.distance(point), b.distance(point)) }

    fun intersect(
        a: Sdf,
        b: Sdf,
    ): Sdf = Sdf { point -> max(a.distance(point), b.distance(point)) }

    fun subtract(
        a: Sdf,
        b: Sdf,
    ): Sdf = Sdf { point -> max(a.distance(point), -b.distance(point)) }

    /** Polynomial smooth-min: organic blend between shapes. */
    fun smoothUnion(
        a: Sdf,
        b: Sdf,
        smoothness: Double,
    ): Sdf {
        require(smoothness > 0.0)
        return Sdf { point ->
            val da = a.distance(point)
            val db = b.distance(point)
            val h = (0.5 + 0.5 * (db - da) / smoothness).coerceIn(0.0, 1.0)
            (db * (1 - h) + da * h) - smoothness * h * (1 - h)
        }
    }

    fun translate(
        shape: Sdf,
        offset: Vec2,
    ): Sdf = Sdf { point -> shape.distance(point - offset) }

    fun scale(
        shape: Sdf,
        factor: Double,
    ): Sdf {
        require(factor > 0.0)
        return Sdf { point -> shape.distance(point / factor) * factor }
    }

    fun rotate(
        shape: Sdf,
        radians: Double,
    ): Sdf = Sdf { point -> shape.distance(point.rotated(-radians)) }

    fun outline(
        shape: Sdf,
        thickness: Double,
    ): Sdf = Sdf { point -> abs(shape.distance(point)) - thickness / 2 }

    fun repeat(
        shape: Sdf,
        periodX: Double,
        periodY: Double,
    ): Sdf {
        require(periodX > 0.0 && periodY > 0.0)
        return Sdf { point ->
            val q =
                Vec2(
                    ((point.x % periodX) + periodX) % periodX - periodX / 2,
                    ((point.y % periodY) + periodY) % periodY - periodY / 2,
                )
            shape.distance(q)
        }
    }

    /**
     * Rasterize an SDF into an alpha mask with analytic anti-aliasing:
     * coverage = clamp(0.5 - distance / pixelSize).
     */
    fun rasterizeMask(
        shape: Sdf,
        width: Int,
        height: Int,
        worldPerPixel: Double = 1.0,
        origin: Vec2 = Vec2.ZERO,
    ): FloatArray {
        require(width > 0 && height > 0 && worldPerPixel > 0.0)
        val mask = FloatArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val point = Vec2(origin.x + (x + 0.5) * worldPerPixel, origin.y + (y + 0.5) * worldPerPixel)
                val distance = shape.distance(point)
                mask[y * width + x] = (0.5 - distance / worldPerPixel).coerceIn(0.0, 1.0).toFloat()
            }
        }
        return mask
    }

    /** Apply a mask to an image's alpha channel. */
    fun applyMask(
        image: RgbaImage,
        mask: FloatArray,
    ): RgbaImage {
        require(mask.size == image.width * image.height)
        val out = image.copy()
        for (i in mask.indices) {
            out.pixels[i * 4 + 3] *= mask[i]
        }
        return out
    }

    /** Coverage fraction of a shape over a region, by supersampling. */
    fun coverage(
        shape: Sdf,
        regionWidth: Double,
        regionHeight: Double,
        samplesPerAxis: Int = 64,
    ): Double {
        require(samplesPerAxis >= 1)
        var inside = 0
        for (iy in 0 until samplesPerAxis) {
            for (ix in 0 until samplesPerAxis) {
                val point =
                    Vec2(
                        (ix + 0.5) / samplesPerAxis * regionWidth,
                        (iy + 0.5) / samplesPerAxis * regionHeight,
                    )
                if (shape.distance(point) <= 0.0) inside++
            }
        }
        return inside.toDouble() / (samplesPerAxis * samplesPerAxis)
    }
}
