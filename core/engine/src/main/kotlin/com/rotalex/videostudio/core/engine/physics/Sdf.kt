package com.rotalex.videostudio.core.engine.physics

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Signed distance functions: negative inside, zero on the surface,
 * positive outside, magnitude = distance to the surface. Used for
 * collision shapes, metaball fields and raymarched backgrounds.
 */
public fun interface Sdf2 {
    /** Signed distance at [point]. */
    public fun distance(point: Vec2): Double
}

/** 3D signed distance function. */
public fun interface Sdf3 {
    /** Signed distance at [point]. */
    public fun distance(point: Vec3): Double
}

/** 2D SDF primitives and combinators. */
public object Sdf2D {
    /** Circle SDF. */
    public fun circle(
        center: Vec2,
        radius: Double,
    ): Sdf2 = Sdf2 { point -> (point - center).length - radius }

    /** Axis-aligned box SDF. */
    public fun box(
        center: Vec2,
        halfExtents: Vec2,
    ): Sdf2 =
        Sdf2 { point ->
            val d = Vec2(abs(point.x - center.x), abs(point.y - center.y)) - halfExtents
            Vec2(max(d.x, 0.0), max(d.y, 0.0)).length + min(max(d.x, d.y), 0.0)
        }

    /** Rounded box SDF. */
    public fun roundedBox(
        center: Vec2,
        halfExtents: Vec2,
        cornerRadius: Double,
    ): Sdf2 =
        Sdf2 { point ->
            box(center, halfExtents - Vec2(cornerRadius, cornerRadius)).distance(point) - cornerRadius
        }

    /** Capsule (segment with radius) SDF. */
    public fun segment(
        a: Vec2,
        b: Vec2,
        radius: Double,
    ): Sdf2 =
        Sdf2 { point ->
            val pa = point - a
            val ba = b - a
            val h = (pa.dot(ba) / ba.lengthSquared).coerceIn(0.0, 1.0)
            (pa - ba * h).length - radius
        }

    /** Ring (annulus outline) SDF. */
    public fun ring(
        center: Vec2,
        radius: Double,
        thickness: Double,
    ): Sdf2 = Sdf2 { point -> abs((point - center).length - radius) - thickness }

    /** Half-plane SDF; negative on the side opposite [normal]. */
    public fun halfPlane(
        normal: Vec2,
        offset: Double,
    ): Sdf2 = Sdf2 { point -> point.dot(normal.normalized()) - offset }

    /** Ellipse SDF (iq approximation, exact on axes). */
    public fun ellipse(
        center: Vec2,
        radii: Vec2,
    ): Sdf2 =
        Sdf2 { point ->
            val p = point - center
            val k0 = Vec2(p.x / radii.x, p.y / radii.y).length
            val k1 = Vec2(p.x / (radii.x * radii.x), p.y / (radii.y * radii.y)).length
            if (k1 == 0.0) -min(radii.x, radii.y) else k0 * (k0 - 1.0) / k1
        }

    /** Triangle SDF. */
    public fun triangle(
        a: Vec2,
        b: Vec2,
        c: Vec2,
    ): Sdf2 = Sdf2 { point -> triangleDistance(point, a, b, c) }

    /** Regular polygon SDF. */
    public fun regularPolygon(
        center: Vec2,
        radius: Double,
        sides: Int,
    ): Sdf2 = Sdf2 { point -> polygonDistance(point - center, radius, sides) }

    /** Star SDF. */
    public fun star(
        center: Vec2,
        radius: Double,
        points: Int,
        innerRatio: Double,
    ): Sdf2 = Sdf2 { point -> starDistance(point - center, radius, points, innerRatio) }

    /** Cross (plus sign) SDF. */
    public fun cross(
        center: Vec2,
        armLength: Double,
        armThickness: Double,
    ): Sdf2 =
        union(
            box(center, Vec2(armLength, armThickness)),
            box(center, Vec2(armThickness, armLength)),
        )

    /** Moon (circle minus offset circle) SDF. */
    public fun moon(
        center: Vec2,
        radius: Double,
        cutOffset: Double,
        cutRadius: Double,
    ): Sdf2 = subtract(circle(center, radius), circle(center + Vec2(cutOffset, 0.0), cutRadius))

    /** Union (minimum). */
    public fun union(
        a: Sdf2,
        b: Sdf2,
    ): Sdf2 = Sdf2 { p -> min(a.distance(p), b.distance(p)) }

    /** Intersection (maximum). */
    public fun intersect(
        a: Sdf2,
        b: Sdf2,
    ): Sdf2 = Sdf2 { p -> max(a.distance(p), b.distance(p)) }

    /** Subtraction a - b. */
    public fun subtract(
        a: Sdf2,
        b: Sdf2,
    ): Sdf2 = Sdf2 { p -> max(a.distance(p), -b.distance(p)) }

    /** Smooth union with blend radius [k] (metaballs). */
    public fun smoothUnion(
        a: Sdf2,
        b: Sdf2,
        k: Double,
    ): Sdf2 =
        Sdf2 { p ->
            val da = a.distance(p)
            val db = b.distance(p)
            val h = (0.5 + 0.5 * (db - da) / k).coerceIn(0.0, 1.0)
            db * (1.0 - h) + da * h - k * h * (1.0 - h)
        }

    /** Smooth subtraction with blend radius [k]. */
    public fun smoothSubtract(
        a: Sdf2,
        b: Sdf2,
        k: Double,
    ): Sdf2 =
        Sdf2 { p ->
            val da = a.distance(p)
            val db = b.distance(p)
            val h = (0.5 - 0.5 * (db + da) / k).coerceIn(0.0, 1.0)
            da * (1.0 - h) + (-db) * h + k * h * (1.0 - h)
        }

    /** Expands (positive) or shrinks the shape by [amount]. */
    public fun offset(
        shape: Sdf2,
        amount: Double,
    ): Sdf2 = Sdf2 { p -> shape.distance(p) - amount }

    /** Hollow shell of [thickness] around the surface. */
    public fun shell(
        shape: Sdf2,
        thickness: Double,
    ): Sdf2 = Sdf2 { p -> abs(shape.distance(p)) - thickness }

    /** Translates the shape by [delta]. */
    public fun translate(
        shape: Sdf2,
        delta: Vec2,
    ): Sdf2 = Sdf2 { p -> shape.distance(p - delta) }

    /** Rotates the shape by [radians] around the origin. */
    public fun rotate(
        shape: Sdf2,
        radians: Double,
    ): Sdf2 = Sdf2 { p -> shape.distance(p.rotated(-radians)) }

    /** Uniformly scales the shape. */
    public fun scale(
        shape: Sdf2,
        factor: Double,
    ): Sdf2 {
        require(factor > 0.0) { "factor must be positive" }
        return Sdf2 { p -> shape.distance(p / factor) * factor }
    }

    /** Repeats the shape on an infinite grid of [period]. */
    public fun repeat(
        shape: Sdf2,
        period: Vec2,
    ): Sdf2 =
        Sdf2 { p ->
            val q =
                Vec2(
                    mod(p.x + period.x / 2.0, period.x) - period.x / 2.0,
                    mod(p.y + period.y / 2.0, period.y) - period.y / 2.0,
                )
            shape.distance(q)
        }

    /** Surface normal via central differences. */
    public fun normal(
        shape: Sdf2,
        point: Vec2,
        epsilon: Double = 1e-4,
    ): Vec2 {
        val dx =
            shape.distance(point + Vec2(epsilon, 0.0)) -
                shape.distance(point - Vec2(epsilon, 0.0))
        val dy =
            shape.distance(point + Vec2(0.0, epsilon)) -
                shape.distance(point - Vec2(0.0, epsilon))
        return Vec2(dx, dy).normalized()
    }

    /**
     * Sphere-traces a ray; returns hit distance or null. The SDF bounds
     * the safe step, so this converges in few iterations.
     */
    public fun raymarch(
        shape: Sdf2,
        origin: Vec2,
        direction: Vec2,
        maxDistance: Double = 100.0,
        maxSteps: Int = 128,
        hitEpsilon: Double = 1e-4,
    ): Double? {
        val dir = direction.normalized()
        var travelled = 0.0
        repeat(maxSteps) {
            val d = shape.distance(origin + dir * travelled)
            if (d < hitEpsilon) return travelled
            travelled += d
            if (travelled > maxDistance) return null
        }
        return null
    }

    private fun mod(
        value: Double,
        period: Double,
    ): Double = value - period * floor(value / period)

    private fun triangleDistance(
        p: Vec2,
        a: Vec2,
        b: Vec2,
        c: Vec2,
    ): Double {
        fun edge(
            a: Vec2,
            b: Vec2,
        ): Pair<Double, Double> {
            val pa = p - a
            val ba = b - a
            val h = (pa.dot(ba) / ba.lengthSquared).coerceIn(0.0, 1.0)
            val d = pa - ba * h
            val sign = if (ba.x * pa.y - ba.y * pa.x < 0.0) -1.0 else 1.0
            return d.lengthSquared to sign
        }
        val (d1, s1) = edge(a, b)
        val (d2, s2) = edge(b, c)
        val (d3, s3) = edge(c, a)
        val dist = sqrt(min(d1, min(d2, d3)))
        val inside =
            (s1 < 0.0 && s2 < 0.0 && s3 < 0.0) ||
                (s1 > 0.0 && s2 > 0.0 && s3 > 0.0)
        return if (inside) -dist else dist
    }

    private fun polygonDistance(
        p: Vec2,
        radius: Double,
        sides: Int,
    ): Double {
        require(sides >= 3) { "polygon needs at least 3 sides" }
        val angle = kotlin.math.PI / sides
        val sector = 2.0 * angle
        val a = mod(atan2(p.y, p.x), sector) - angle
        val local = Vec2(cos(a), sin(a)) * p.length
        val edgePoint = Vec2(radius * cos(angle), radius * sin(angle))
        val q = local - edgePoint
        val clampedY = q.y.coerceIn(-2.0 * radius * sin(angle), 0.0)
        val d = Vec2(q.x, q.y - clampedY).length
        return if (local.x < radius * cos(angle)) -d else d
    }

    private fun starDistance(
        p: Vec2,
        radius: Double,
        points: Int,
        innerRatio: Double,
    ): Double {
        require(points >= 3) { "star needs at least 3 points" }
        val sector = kotlin.math.PI / points
        var a = mod(atan2(p.y, p.x), 2.0 * sector)
        if (a > sector) a = 2.0 * sector - a
        val local = Vec2(cos(a), sin(a)) * p.length
        val outer = Vec2(radius, 0.0)
        val inner = Vec2(radius * innerRatio * cos(sector), radius * innerRatio * sin(sector))
        val edge = inner - outer
        val h = ((local - outer).dot(edge) / edge.lengthSquared).coerceIn(0.0, 1.0)
        val d = (local - outer - edge * h).length
        val cross = edge.x * (local.y - outer.y) - edge.y * (local.x - outer.x)
        return if (cross > 0.0) -d else d
    }
}

/** 3D SDF primitives and combinators. */
public object Sdf3D {
    /** Sphere SDF. */
    public fun sphere(
        center: Vec3,
        radius: Double,
    ): Sdf3 = Sdf3 { point -> (point - center).length - radius }

    /** Axis-aligned box SDF. */
    public fun box(
        center: Vec3,
        halfExtents: Vec3,
    ): Sdf3 =
        Sdf3 { point ->
            val d = (point - center).abs() - halfExtents
            Vec3(max(d.x, 0.0), max(d.y, 0.0), max(d.z, 0.0)).length +
                min(max(d.x, max(d.y, d.z)), 0.0)
        }

    /** Rounded box SDF. */
    public fun roundedBox(
        center: Vec3,
        halfExtents: Vec3,
        cornerRadius: Double,
    ): Sdf3 =
        Sdf3 { point ->
            box(
                center,
                halfExtents - Vec3(cornerRadius, cornerRadius, cornerRadius),
            ).distance(point) - cornerRadius
        }

    /** Torus SDF (axis = Y). */
    public fun torus(
        center: Vec3,
        majorRadius: Double,
        minorRadius: Double,
    ): Sdf3 =
        Sdf3 { point ->
            val p = point - center
            val q = Vec2(sqrt(p.x * p.x + p.z * p.z) - majorRadius, p.y)
            q.length - minorRadius
        }

    /** Capsule SDF. */
    public fun capsule(
        a: Vec3,
        b: Vec3,
        radius: Double,
    ): Sdf3 =
        Sdf3 { point ->
            val pa = point - a
            val ba = b - a
            val h = (pa.dot(ba) / ba.lengthSquared).coerceIn(0.0, 1.0)
            (pa - ba * h).length - radius
        }

    /** Capped cylinder SDF (axis = Y). */
    public fun cylinder(
        center: Vec3,
        radius: Double,
        halfHeight: Double,
    ): Sdf3 =
        Sdf3 { point ->
            val p = point - center
            val d = Vec2(sqrt(p.x * p.x + p.z * p.z) - radius, abs(p.y) - halfHeight)
            min(max(d.x, d.y), 0.0) + Vec2(max(d.x, 0.0), max(d.y, 0.0)).length
        }

    /** Plane SDF. */
    public fun plane(
        normal: Vec3,
        offset: Double,
    ): Sdf3 = Sdf3 { point -> point.dot(normal.normalized()) - offset }

    /** Ellipsoid SDF (approximation, exact on axes). */
    public fun ellipsoid(
        center: Vec3,
        radii: Vec3,
    ): Sdf3 =
        Sdf3 { point ->
            val p = point - center
            val k0 = Vec3(p.x / radii.x, p.y / radii.y, p.z / radii.z).length
            val k1 =
                Vec3(
                    p.x / (radii.x * radii.x),
                    p.y / (radii.y * radii.y),
                    p.z / (radii.z * radii.z),
                ).length
            if (k1 == 0.0) -min(radii.x, min(radii.y, radii.z)) else k0 * (k0 - 1.0) / k1
        }

    /** Union (minimum). */
    public fun union(
        a: Sdf3,
        b: Sdf3,
    ): Sdf3 = Sdf3 { p -> min(a.distance(p), b.distance(p)) }

    /** Intersection (maximum). */
    public fun intersect(
        a: Sdf3,
        b: Sdf3,
    ): Sdf3 = Sdf3 { p -> max(a.distance(p), b.distance(p)) }

    /** Subtraction a - b. */
    public fun subtract(
        a: Sdf3,
        b: Sdf3,
    ): Sdf3 = Sdf3 { p -> max(a.distance(p), -b.distance(p)) }

    /** Smooth union with blend radius [k]. */
    public fun smoothUnion(
        a: Sdf3,
        b: Sdf3,
        k: Double,
    ): Sdf3 =
        Sdf3 { p ->
            val da = a.distance(p)
            val db = b.distance(p)
            val h = (0.5 + 0.5 * (db - da) / k).coerceIn(0.0, 1.0)
            db * (1.0 - h) + da * h - k * h * (1.0 - h)
        }

    /** Expands (positive) or shrinks the shape. */
    public fun offset(
        shape: Sdf3,
        amount: Double,
    ): Sdf3 = Sdf3 { p -> shape.distance(p) - amount }

    /** Translates the shape. */
    public fun translate(
        shape: Sdf3,
        delta: Vec3,
    ): Sdf3 = Sdf3 { p -> shape.distance(p - delta) }

    /** Surface normal via central differences. */
    public fun normal(
        shape: Sdf3,
        point: Vec3,
        epsilon: Double = 1e-4,
    ): Vec3 {
        val dx =
            shape.distance(point + Vec3(epsilon, 0.0, 0.0)) -
                shape.distance(point - Vec3(epsilon, 0.0, 0.0))
        val dy =
            shape.distance(point + Vec3(0.0, epsilon, 0.0)) -
                shape.distance(point - Vec3(0.0, epsilon, 0.0))
        val dz =
            shape.distance(point + Vec3(0.0, 0.0, epsilon)) -
                shape.distance(point - Vec3(0.0, 0.0, epsilon))
        return Vec3(dx, dy, dz).normalized()
    }

    /** Sphere-traces a ray; returns hit distance or null. */
    public fun raymarch(
        shape: Sdf3,
        origin: Vec3,
        direction: Vec3,
        maxDistance: Double = 100.0,
        maxSteps: Int = 256,
        hitEpsilon: Double = 1e-4,
    ): Double? {
        val dir = direction.normalized()
        var travelled = 0.0
        repeat(maxSteps) {
            val d = shape.distance(origin + dir * travelled)
            if (d < hitEpsilon) return travelled
            travelled += d
            if (travelled > maxDistance) return null
        }
        return null
    }
}
