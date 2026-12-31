package com.rotalex.videostudio.core.engine.physics

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A distance constraint between two particles (XPBD compliant). */
public data class DistanceConstraint(
    val a: Int,
    val b: Int,
    val restLength: Double,
    val compliance: Double = 0.0,
) {
    init {
        require(restLength >= 0.0) { "restLength must be >= 0" }
        require(compliance >= 0.0) { "compliance must be >= 0" }
    }
}

/** A bending constraint over a triple (a - center - b straightness). */
public data class BendConstraint(
    val a: Int,
    val center: Int,
    val b: Int,
    val compliance: Double = 0.0,
)

/** Static collision shape particles cannot penetrate. */
public sealed interface Collider {
    /** Pushes [position] out of penetration; returns corrected position. */
    public fun resolve(
        position: Vec2,
        radius: Double,
    ): Vec2

    /** Half-plane: keeps particles on the normal side. */
    public data class Plane(
        val normal: Vec2,
        val offset: Double,
    ) : Collider {
        override fun resolve(
            position: Vec2,
            radius: Double,
        ): Vec2 {
            val n = normal.normalized()
            val d = position.dot(n) - offset
            return if (d < radius) position + n * (radius - d) else position
        }
    }

    /** Solid circle obstacle. */
    public data class Circle(
        val center: Vec2,
        val radius: Double,
    ) : Collider {
        override fun resolve(
            position: Vec2,
            radius: Double,
        ): Vec2 {
            val delta = position - this.center
            val minDist = this.radius + radius
            val dist = delta.length
            return when {
                dist >= minDist -> position
                dist > 1e-12 -> this.center + delta * (minDist / dist)
                else -> this.center + Vec2(minDist, 0.0)
            }
        }
    }

    /** Axis-aligned box obstacle. */
    public data class Box(
        val center: Vec2,
        val halfExtents: Vec2,
    ) : Collider {
        override fun resolve(
            position: Vec2,
            radius: Double,
        ): Vec2 {
            val local = position - center
            val clamped =
                Vec2(
                    local.x.coerceIn(-halfExtents.x, halfExtents.x),
                    local.y.coerceIn(-halfExtents.y, halfExtents.y),
                )
            val delta = local - clamped
            val dist = delta.length
            return when {
                dist > radius -> position
                dist > 1e-12 -> center + clamped + delta * (radius / dist)
                else -> {
                    // Center inside the box: exit along the shallowest axis.
                    val pushX = halfExtents.x - kotlin.math.abs(local.x)
                    val pushY = halfExtents.y - kotlin.math.abs(local.y)
                    if (pushX < pushY) {
                        Vec2(center.x + (if (local.x >= 0) 1 else -1) * (halfExtents.x + radius), position.y)
                    } else {
                        Vec2(position.x, center.y + (if (local.y >= 0) 1 else -1) * (halfExtents.y + radius))
                    }
                }
            }
        }
    }

    /** Arbitrary SDF obstacle (solid where distance < 0). */
    public class SdfShape(
        public val sdf: Sdf2,
    ) : Collider {
        override fun resolve(
            position: Vec2,
            radius: Double,
        ): Vec2 {
            val d = sdf.distance(position)
            if (d >= radius) return position
            val normal = Sdf2D.normal(sdf, position)
            return position + normal * (radius - d)
        }
    }
}

/**
 * XPBD particle solver (Macklin et al.): substeps with compliance-scaled
 * constraint projection, so stiffness is independent of iteration count
 * and timestep. Deterministic: fixed iteration order, no hash-map
 * iteration in the hot path (spatial hash buckets are sorted by index).
 */
public class XpbdSolver(
    public val substeps: Int = 10,
    public val gravity: Vec2 = Vec2(0.0, 9.81),
    public val damping: Double = 0.0,
) {
    init {
        require(substeps >= 1) { "substeps must be >= 1" }
        require(damping in 0.0..1.0) { "damping must be in [0, 1]" }
    }

    private val positions = ArrayList<Vec2>()
    private val previous = ArrayList<Vec2>()
    private val velocities = ArrayList<Vec2>()
    private val inverseMasses = ArrayList<Double>()
    private val radii = ArrayList<Double>()
    private val distanceConstraints = ArrayList<DistanceConstraint>()
    private val bendConstraints = ArrayList<BendConstraint>()
    private val colliders = ArrayList<Collider>()
    private var lambdas = DoubleArray(0)
    private var bendLambdas = DoubleArray(0)

    /** Number of particles. */
    public val particleCount: Int get() = positions.size

    /** Adds a particle; returns its index. Mass <= 0 means pinned. */
    public fun addParticle(
        position: Vec2,
        velocity: Vec2 = Vec2.ZERO,
        mass: Double = 1.0,
        radius: Double = 0.0,
    ): Int {
        require(radius >= 0.0) { "radius must be >= 0" }
        positions.add(position)
        previous.add(position)
        velocities.add(velocity)
        inverseMasses.add(if (mass > 0.0) 1.0 / mass else 0.0)
        radii.add(radius)
        return positions.size - 1
    }

    /** Adds a distance constraint; rest length defaults to current distance. */
    public fun addDistance(
        a: Int,
        b: Int,
        restLength: Double = -1.0,
        compliance: Double = 0.0,
    ): Int {
        checkIndex(a)
        checkIndex(b)
        val rest = if (restLength >= 0.0) restLength else positions[a].distanceTo(positions[b])
        distanceConstraints.add(DistanceConstraint(a, b, rest, compliance))
        return distanceConstraints.size - 1
    }

    /** Adds a bending constraint over a triple. */
    public fun addBend(
        a: Int,
        center: Int,
        b: Int,
        compliance: Double = 0.0,
    ) {
        checkIndex(a)
        checkIndex(center)
        checkIndex(b)
        bendConstraints.add(BendConstraint(a, center, b, compliance))
    }

    /** Adds a static collider. */
    public fun addCollider(collider: Collider) {
        colliders.add(collider)
    }

    /** Pins/unpins a particle (inverse mass 0 = pinned). */
    public fun setPinned(
        index: Int,
        pinned: Boolean,
        mass: Double = 1.0,
    ) {
        checkIndex(index)
        inverseMasses[index] = if (pinned) 0.0 else 1.0 / mass
        if (pinned) velocities[index] = Vec2.ZERO
    }

    /** True when the particle is pinned. */
    public fun isPinned(index: Int): Boolean = inverseMasses[index] == 0.0

    /** Teleports a particle (and its previous position). */
    public fun setPosition(
        index: Int,
        position: Vec2,
    ) {
        checkIndex(index)
        positions[index] = position
        previous[index] = position
    }

    /** Sets a particle velocity. */
    public fun setVelocity(
        index: Int,
        velocity: Vec2,
    ) {
        checkIndex(index)
        velocities[index] = velocity
    }

    /** Current position. */
    public fun position(index: Int): Vec2 = positions[index]

    /** Current velocity. */
    public fun velocity(index: Int): Vec2 = velocities[index]

    /** All positions (copy). */
    public fun positionsSnapshot(): List<Vec2> = positions.toList()

    /** Total kinetic energy. */
    public fun kineticEnergy(): Double {
        var sum = 0.0
        for (i in positions.indices) {
            val w = inverseMasses[i]
            if (w > 0.0) sum += 0.5 / w * velocities[i].lengthSquared
        }
        return sum
    }

    /** Center of mass of unpinned particles. */
    public fun centerOfMass(): Vec2 {
        var sum = Vec2.ZERO
        var totalMass = 0.0
        for (i in positions.indices) {
            val w = inverseMasses[i]
            if (w > 0.0) {
                sum += positions[i] / w
                totalMass += 1.0 / w
            }
        }
        return if (totalMass == 0.0) Vec2.ZERO else sum / totalMass
    }

    /** Maximum distance-constraint error (stretch). */
    public fun maxConstraintError(): Double {
        var worst = 0.0
        for (c in distanceConstraints) {
            val error =
                kotlin.math.abs(
                    positions[c.a].distanceTo(positions[c.b]) - c.restLength,
                )
            worst = max(worst, error)
        }
        return worst
    }

    /**
     * Advances the simulation by [dt] seconds using [substeps] XPBD
     * substeps. External acceleration [externalField] is sampled per
     * particle per substep (curl fields, wind, ...).
     */
    public fun step(
        dt: Double,
        externalField: Vec2Field? = null,
        timeSeconds: Double = 0.0,
    ) {
        require(dt > 0.0) { "dt must be positive" }
        val h = dt / substeps
        if (lambdas.size != distanceConstraints.size) {
            lambdas = DoubleArray(distanceConstraints.size)
        }
        if (bendLambdas.size != bendConstraints.size) {
            bendLambdas = DoubleArray(bendConstraints.size)
        }
        repeat(substeps) { substepIndex ->
            val t = timeSeconds + h * substepIndex
            integrate(h, externalField, t)
            lambdas.fill(0.0)
            bendLambdas.fill(0.0)
            solveDistanceConstraints(h)
            solveBendConstraints(h)
            solveCollisions()
            updateVelocities(h)
        }
    }

    private fun integrate(
        h: Double,
        field: Vec2Field?,
        timeSeconds: Double,
    ) {
        val dampFactor = max(0.0, 1.0 - damping * h)
        for (i in positions.indices) {
            if (inverseMasses[i] == 0.0) continue
            var acceleration = gravity
            if (field != null) acceleration += field.sample(positions[i], timeSeconds)
            velocities[i] = (velocities[i] + acceleration * h) * dampFactor
            previous[i] = positions[i]
            positions[i] += velocities[i] * h
        }
    }

    private fun solveDistanceConstraints(h: Double) {
        val hSq = h * h
        for ((index, c) in distanceConstraints.withIndex()) {
            val wa = inverseMasses[c.a]
            val wb = inverseMasses[c.b]
            if (wa + wb == 0.0) continue
            val delta = positions[c.a] - positions[c.b]
            val dist = delta.length
            if (dist < 1e-12) continue
            val normal = delta / dist
            val constraint = dist - c.restLength
            val alphaTilde = c.compliance / hSq
            val deltaLambda =
                (-constraint - alphaTilde * lambdas[index]) /
                    (wa + wb + alphaTilde)
            lambdas[index] += deltaLambda
            positions[c.a] += normal * (wa * deltaLambda)
            positions[c.b] -= normal * (wb * deltaLambda)
        }
    }

    private fun solveBendConstraints(h: Double) {
        val hSq = h * h
        for ((index, c) in bendConstraints.withIndex()) {
            val wa = inverseMasses[c.a]
            val wc = inverseMasses[c.center]
            val wb = inverseMasses[c.b]
            val wSum = wa + wb + 4.0 * wc
            if (wSum == 0.0) continue
            // Constraint: midpoint of a,b coincides with center (straight).
            val midpoint = (positions[c.a] + positions[c.b]) * 0.5
            val delta = midpoint - positions[c.center]
            val alphaTilde = c.compliance / hSq
            val denom = wSum / 4.0 + alphaTilde
            val correction = delta / denom
            bendLambdas[index] += correction.length
            positions[c.a] -= correction * (wa * 0.5)
            positions[c.b] -= correction * (wb * 0.5)
            positions[c.center] += correction * wc
        }
    }

    private fun solveCollisions() {
        if (colliders.isEmpty()) return
        for (i in positions.indices) {
            if (inverseMasses[i] == 0.0) continue
            var p = positions[i]
            for (collider in colliders) {
                p = collider.resolve(p, radii[i])
            }
            positions[i] = p
        }
    }

    private fun updateVelocities(h: Double) {
        for (i in positions.indices) {
            if (inverseMasses[i] == 0.0) continue
            velocities[i] = (positions[i] - previous[i]) / h
        }
    }

    /**
     * Positional self-collision between particles with radius > 0 using a
     * spatial hash. Pairs are processed in index order for determinism.
     * Call after [step] or fold into a custom loop; returns pair count.
     */
    public fun solveSelfCollisions(restitution: Double = 0.0): Int {
        val maxRadius = radii.maxOrNull() ?: 0.0
        if (maxRadius <= 0.0) return 0
        val cell = maxRadius * 2.0
        val grid = HashMap<Long, MutableList<Int>>()
        for (i in positions.indices) {
            if (radii[i] <= 0.0) continue
            val key = cellKey(positions[i], cell)
            grid.getOrPut(key) { ArrayList() }.add(i)
        }
        var resolved = 0
        for (i in positions.indices) {
            if (radii[i] <= 0.0) continue
            val cx = floorDiv(positions[i].x, cell)
            val cy = floorDiv(positions[i].y, cell)
            for (gx in cx - 1..cx + 1) {
                for (gy in cy - 1..cy + 1) {
                    val bucket = grid[SeededRng.hash2(gx, gy)] ?: continue
                    for (j in bucket) {
                        if (j <= i) continue
                        if (resolvePair(i, j, restitution)) resolved++
                    }
                }
            }
        }
        return resolved
    }

    private fun resolvePair(
        i: Int,
        j: Int,
        restitution: Double,
    ): Boolean {
        val wi = inverseMasses[i]
        val wj = inverseMasses[j]
        if (wi + wj == 0.0) return false
        val delta = positions[j] - positions[i]
        val minDist = radii[i] + radii[j]
        val distSq = delta.lengthSquared
        if (distSq >= minDist * minDist || distSq < 1e-18) return false
        val dist = sqrt(distSq)
        val normal = delta / dist
        val penetration = minDist - dist
        val totalW = wi + wj
        positions[i] -= normal * (penetration * wi / totalW)
        positions[j] += normal * (penetration * wj / totalW)
        if (restitution > 0.0) {
            val relative = (velocities[j] - velocities[i]).dot(normal)
            if (relative < 0.0) {
                val impulse = -(1.0 + restitution) * relative / totalW
                velocities[i] -= normal * (impulse * wi)
                velocities[j] += normal * (impulse * wj)
            }
        }
        return true
    }

    /** Snapshot of positions+velocities for checkpoints. */
    public fun snapshot(): XpbdSnapshot =
        XpbdSnapshot(
            positions.toList(),
            velocities.toList(),
        )

    /** Restores a snapshot (particle count must match). */
    public fun restore(snapshot: XpbdSnapshot) {
        require(snapshot.positions.size == positions.size) { "snapshot size mismatch" }
        for (i in positions.indices) {
            positions[i] = snapshot.positions[i]
            previous[i] = snapshot.positions[i]
            velocities[i] = snapshot.velocities[i]
        }
    }

    private fun checkIndex(index: Int) {
        require(index in positions.indices) { "particle index $index out of range" }
    }

    private fun floorDiv(
        value: Double,
        cell: Double,
    ): Int = kotlin.math.floor(value / cell).toInt()

    private fun cellKey(
        position: Vec2,
        cell: Double,
    ): Long = SeededRng.hash2(floorDiv(position.x, cell), floorDiv(position.y, cell))

    /** Builds common structures: rope, cloth grid. */
    public companion object {
        /** Adds a rope of [segments]+1 particles from [start] along [direction]. */
        public fun rope(
            solver: XpbdSolver,
            start: Vec2,
            direction: Vec2,
            segmentLength: Double,
            segments: Int,
            mass: Double = 1.0,
            compliance: Double = 0.0,
            pinFirst: Boolean = true,
        ): List<Int> {
            val dir = direction.normalized()
            val indices = ArrayList<Int>()
            for (i in 0..segments) {
                val index =
                    solver.addParticle(
                        start + dir * (segmentLength * i),
                        mass = if (i == 0 && pinFirst) 0.0 else mass,
                    )
                if (i > 0) {
                    solver.addDistance(indices[i - 1], index, segmentLength, compliance)
                }
                indices.add(index)
            }
            return indices
        }

        /** Adds a cloth grid with structural + shear constraints. */
        public fun cloth(
            solver: XpbdSolver,
            origin: Vec2,
            columns: Int,
            rows: Int,
            spacing: Double,
            mass: Double = 1.0,
            compliance: Double = 0.0,
            pinTopRow: Boolean = true,
        ): List<List<Int>> {
            require(columns >= 2 && rows >= 2) { "cloth needs at least 2x2" }
            val grid = ArrayList<List<Int>>()
            for (row in 0 until rows) {
                val line = ArrayList<Int>()
                for (col in 0 until columns) {
                    val pinned = pinTopRow && row == 0
                    line.add(
                        solver.addParticle(
                            origin + Vec2(col * spacing, row * spacing),
                            mass = if (pinned) 0.0 else mass,
                        ),
                    )
                }
                grid.add(line)
            }
            for (row in 0 until rows) {
                for (col in 0 until columns) {
                    if (col + 1 < columns) {
                        solver.addDistance(grid[row][col], grid[row][col + 1], spacing, compliance)
                    }
                    if (row + 1 < rows) {
                        solver.addDistance(grid[row][col], grid[row + 1][col], spacing, compliance)
                    }
                    if (col + 1 < columns && row + 1 < rows) {
                        val diagonal = spacing * sqrt(2.0)
                        solver.addDistance(grid[row][col], grid[row + 1][col + 1], diagonal, compliance)
                        solver.addDistance(grid[row][col + 1], grid[row + 1][col], diagonal, compliance)
                    }
                }
            }
            return grid
        }
    }
}

/** Positions + velocities snapshot. */
public data class XpbdSnapshot(
    val positions: List<Vec2>,
    val velocities: List<Vec2>,
) {
    /** FNV hash of the state, for determinism checks. */
    public fun stateHash(): Long {
        var h = -3750763034362895579L

        fun mix(value: Double) {
            var bits = value.toRawBits()
            repeat(8) {
                h = (h xor (bits and 0xFFL)) * 1099511628211L
                bits = bits ushr 8
            }
        }
        for (p in positions) {
            mix(p.x)
            mix(p.y)
        }
        for (v in velocities) {
            mix(v.x)
            mix(v.y)
        }
        return h
    }
}

/** Clamps a timestep into a stable range for the solver. */
public fun stableDt(
    requested: Double,
    minDt: Double = 1.0 / 240.0,
    maxDt: Double = 1.0 / 30.0,
): Double = min(max(requested, minDt), maxDt)
