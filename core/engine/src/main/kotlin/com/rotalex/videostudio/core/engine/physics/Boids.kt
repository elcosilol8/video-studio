package com.rotalex.videostudio.core.engine.physics

import kotlin.math.max
import kotlin.math.min

/**
 * Uniform spatial hash for neighbor queries. Buckets are returned sorted
 * by index so downstream force accumulation order is deterministic
 * regardless of hash iteration order.
 */
public class SpatialHash(
    public val cellSize: Double,
) {
    init {
        require(cellSize > 0.0) { "cellSize must be positive" }
    }

    private val buckets = HashMap<Long, MutableList<Int>>()
    private var points: List<Vec2> = emptyList()

    /** Rebuilds the hash from [points]. */
    public fun rebuild(points: List<Vec2>) {
        this.points = points
        buckets.clear()
        for ((index, point) in points.withIndex()) {
            buckets.getOrPut(key(cellOf(point.x), cellOf(point.y))) { ArrayList() }.add(index)
        }
    }

    /** Indices within [radius] of [center], sorted ascending. */
    public fun queryRadius(
        center: Vec2,
        radius: Double,
    ): List<Int> {
        val result = ArrayList<Int>()
        val minCx = cellOf(center.x - radius)
        val maxCx = cellOf(center.x + radius)
        val minCy = cellOf(center.y - radius)
        val maxCy = cellOf(center.y + radius)
        val radiusSq = radius * radius
        for (cx in minCx..maxCx) {
            for (cy in minCy..maxCy) {
                val bucket = buckets[key(cx, cy)] ?: continue
                for (index in bucket) {
                    if (points[index].distanceSquaredTo(center) <= radiusSq) {
                        result.add(index)
                    }
                }
            }
        }
        result.sort()
        return result
    }

    /** Nearest index to [center] within [maxRadius], excluding [exclude]. */
    public fun nearest(
        center: Vec2,
        maxRadius: Double,
        exclude: Int = -1,
    ): Int? {
        var best: Int? = null
        var bestDistSq = maxRadius * maxRadius
        for (index in queryRadius(center, maxRadius)) {
            if (index == exclude) continue
            val distSq = points[index].distanceSquaredTo(center)
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                best = index
            }
        }
        return best
    }

    /** Number of indexed points. */
    public val size: Int get() = points.size

    private fun cellOf(value: Double): Int = kotlin.math.floor(value / cellSize).toInt()

    private fun key(
        cx: Int,
        cy: Int,
    ): Long = SeededRng.hash2(cx, cy)
}

/** Weights and radii for the classic three boid rules plus extras. */
public data class BoidParams(
    val perceptionRadius: Double = 50.0,
    val separationRadius: Double = 20.0,
    val separationWeight: Double = 1.5,
    val alignmentWeight: Double = 1.0,
    val cohesionWeight: Double = 1.0,
    val maxSpeed: Double = 120.0,
    val minSpeed: Double = 40.0,
    val maxForce: Double = 300.0,
    val boundsWeight: Double = 2.0,
) {
    init {
        require(perceptionRadius > 0.0) { "perceptionRadius must be positive" }
        require(separationRadius > 0.0) { "separationRadius must be positive" }
        require(maxSpeed >= minSpeed && minSpeed >= 0.0) { "bad speed range" }
        require(maxForce > 0.0) { "maxForce must be positive" }
    }
}

/**
 * Deterministic boids flock: separation, alignment, cohesion, optional
 * goal seeking, obstacle avoidance via SDF, and soft bounds. Neighbor
 * search uses [SpatialHash]; force accumulation is index-ordered.
 */
public class BoidFlock(
    public val params: BoidParams = BoidParams(),
    seed: Long = 0L,
) {
    private val positions = ArrayList<Vec2>()
    private val velocities = ArrayList<Vec2>()
    private val rng = SeededRng(seed)
    private val hash = SpatialHash(max(params.perceptionRadius, 1.0))

    /** Number of boids. */
    public val count: Int get() = positions.size

    /** Adds a boid; returns its index. */
    public fun add(
        position: Vec2,
        velocity: Vec2,
    ): Int {
        positions.add(position)
        velocities.add(velocity)
        return positions.size - 1
    }

    /** Spawns [count] boids in a box with random headings in speed range. */
    public fun spawn(
        count: Int,
        min: Vec2,
        max: Vec2,
    ) {
        repeat(count) {
            val position = rng.nextInBox(min, max)
            val speed = rng.nextDouble(params.minSpeed, params.maxSpeed)
            add(position, rng.nextUnitVec2() * speed)
        }
    }

    /** Position of boid [index]. */
    public fun position(index: Int): Vec2 = positions[index]

    /** Velocity of boid [index]. */
    public fun velocity(index: Int): Vec2 = velocities[index]

    /** All positions (copy). */
    public fun positionsSnapshot(): List<Vec2> = positions.toList()

    /** Flock centroid. */
    public fun centroid(): Vec2 {
        if (positions.isEmpty()) return Vec2.ZERO
        var sum = Vec2.ZERO
        for (p in positions) sum += p
        return sum / positions.size.toDouble()
    }

    /** Mean velocity (polarization when normalized by mean speed). */
    public fun meanVelocity(): Vec2 {
        if (velocities.isEmpty()) return Vec2.ZERO
        var sum = Vec2.ZERO
        for (v in velocities) sum += v
        return sum / velocities.size.toDouble()
    }

    /** Mean speed. */
    public fun meanSpeed(): Double =
        if (velocities.isEmpty()) {
            0.0
        } else {
            velocities.sumOf { it.length } / velocities.size
        }

    /** Polarization in [0, 1]: 1 = perfectly aligned flock. */
    public fun polarization(): Double {
        val speed = meanSpeed()
        return if (speed == 0.0) 0.0 else meanVelocity().length / speed
    }

    /**
     * Advances the flock. [goal] adds seek steering, [obstacle] repels
     * from an SDF surface, [bounds] softly contains the flock, and
     * [field] adds an external acceleration (curl wind).
     */
    public fun step(
        dt: Double,
        goal: Vec2? = null,
        goalWeight: Double = 1.0,
        obstacle: Sdf2? = null,
        obstacleMargin: Double = 30.0,
        boundsMin: Vec2? = null,
        boundsMax: Vec2? = null,
        field: Vec2Field? = null,
        timeSeconds: Double = 0.0,
    ) {
        require(dt > 0.0) { "dt must be positive" }
        hash.rebuild(positions)
        val accelerations = ArrayList<Vec2>(positions.size)
        for (i in positions.indices) {
            accelerations.add(
                steering(
                    i,
                    goal,
                    goalWeight,
                    obstacle,
                    obstacleMargin,
                    boundsMin,
                    boundsMax,
                    field,
                    timeSeconds,
                ),
            )
        }
        for (i in positions.indices) {
            var velocity = velocities[i] + accelerations[i] * dt
            val speed = velocity.length
            velocity =
                when {
                    speed > params.maxSpeed -> velocity * (params.maxSpeed / speed)
                    speed < params.minSpeed && speed > 1e-9 ->
                        velocity * (params.minSpeed / speed)
                    speed <= 1e-9 -> rng.nextUnitVec2() * params.minSpeed
                    else -> velocity
                }
            velocities[i] = velocity
            positions[i] += velocity * dt
        }
    }

    private fun steering(
        index: Int,
        goal: Vec2?,
        goalWeight: Double,
        obstacle: Sdf2?,
        obstacleMargin: Double,
        boundsMin: Vec2?,
        boundsMax: Vec2?,
        field: Vec2Field?,
        timeSeconds: Double,
    ): Vec2 {
        val position = positions[index]
        val velocity = velocities[index]
        val neighbors =
            hash
                .queryRadius(position, params.perceptionRadius)
                .filter { it != index }

        var separation = Vec2.ZERO
        var alignmentSum = Vec2.ZERO
        var cohesionSum = Vec2.ZERO
        var counted = 0
        for (other in neighbors) {
            val delta = position - positions[other]
            val dist = delta.length
            if (dist < params.separationRadius && dist > 1e-9) {
                separation += delta / (dist * dist)
            }
            alignmentSum += velocities[other]
            cohesionSum += positions[other]
            counted++
        }

        var force = Vec2.ZERO
        if (counted > 0) {
            val alignment =
                (alignmentSum / counted.toDouble())
                    .normalized() * params.maxSpeed - velocity
            val cohesionCenter = cohesionSum / counted.toDouble()
            val cohesion =
                (cohesionCenter - position)
                    .normalized() * params.maxSpeed - velocity
            force += separation.normalized() * params.maxForce * params.separationWeight
            force += alignment.clampLength(params.maxForce) * params.alignmentWeight
            force += cohesion.clampLength(params.maxForce) * params.cohesionWeight
        }
        if (goal != null) {
            val seek = (goal - position).normalized() * params.maxSpeed - velocity
            force += seek.clampLength(params.maxForce) * goalWeight
        }
        if (obstacle != null) {
            val d = obstacle.distance(position)
            if (d < obstacleMargin) {
                val normal = Sdf2D.normal(obstacle, position)
                val strength = (1.0 - max(d, 0.0) / obstacleMargin) * params.maxForce * 3.0
                force += normal * strength
            }
        }
        if (boundsMin != null && boundsMax != null) {
            force += boundsForce(position, boundsMin, boundsMax)
        }
        if (field != null) {
            force += field.sample(position, timeSeconds)
        }
        return force.clampLength(params.maxForce * 4.0)
    }

    private fun boundsForce(
        position: Vec2,
        minBound: Vec2,
        maxBound: Vec2,
    ): Vec2 {
        val margin = params.perceptionRadius
        var force = Vec2.ZERO
        if (position.x < minBound.x + margin) {
            force += Vec2((minBound.x + margin - position.x) / margin, 0.0)
        }
        if (position.x > maxBound.x - margin) {
            force -= Vec2((position.x - (maxBound.x - margin)) / margin, 0.0)
        }
        if (position.y < minBound.y + margin) {
            force += Vec2(0.0, (minBound.y + margin - position.y) / margin)
        }
        if (position.y > maxBound.y - margin) {
            force -= Vec2(0.0, (position.y - (maxBound.y - margin)) / margin)
        }
        return force * (params.maxForce * params.boundsWeight)
    }

    /** Snapshot for checkpoints. */
    public fun snapshot(): Pair<List<Vec2>, List<Vec2>> = positions.toList() to velocities.toList()

    /** Restores a snapshot (count must match). */
    public fun restore(snapshot: Pair<List<Vec2>, List<Vec2>>) {
        require(snapshot.first.size == positions.size) { "snapshot size mismatch" }
        for (i in positions.indices) {
            positions[i] = snapshot.first[i]
            velocities[i] = snapshot.second[i]
        }
    }
}

/** Minimum pairwise distance in a point set (O(n^2), diagnostics). */
public fun minPairwiseDistance(points: List<Vec2>): Double {
    var best = Double.MAX_VALUE
    for (i in points.indices) {
        for (j in i + 1 until points.size) {
            best = min(best, points[i].distanceTo(points[j]))
        }
    }
    return if (best == Double.MAX_VALUE) 0.0 else best
}
