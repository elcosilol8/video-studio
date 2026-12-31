package com.rotalex.videostudio.core.engine.signals

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** 2D transform of a rig element. Rotation in degrees, scale unitless. */
data class Transform2D(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val rotationDeg: Double = 0.0,
    val scaleX: Double = 1.0,
    val scaleY: Double = 1.0,
    val opacity: Double = 1.0,
) {
    /** Composes this transform after [parent] (parent applied first). */
    fun after(parent: Transform2D): Transform2D {
        val rad = Math.toRadians(parent.rotationDeg)
        val localX = x * parent.scaleX
        val localY = y * parent.scaleY
        return Transform2D(
            x = parent.x + localX * cos(rad) - localY * sin(rad),
            y = parent.y + localX * sin(rad) + localY * cos(rad),
            rotationDeg = parent.rotationDeg + rotationDeg,
            scaleX = parent.scaleX * scaleX,
            scaleY = parent.scaleY * scaleY,
            opacity = parent.opacity * opacity,
        )
    }

    /** Interpolates toward [other]; rotation takes the shortest arc. */
    fun lerp(
        other: Transform2D,
        t: Double,
    ): Transform2D {
        val w = t.coerceIn(0.0, 1.0)
        return Transform2D(
            x = x + (other.x - x) * w,
            y = y + (other.y - y) * w,
            rotationDeg = rotationDeg + shortestArcDeg(rotationDeg, other.rotationDeg) * w,
            scaleX = scaleX + (other.scaleX - scaleX) * w,
            scaleY = scaleY + (other.scaleY - scaleY) * w,
            opacity = opacity + (other.opacity - opacity) * w,
        )
    }

    companion object {
        /** Identity transform. */
        val IDENTITY: Transform2D = Transform2D()

        /** Signed shortest rotation from [fromDeg] to [toDeg], -180..180. */
        fun shortestArcDeg(
            fromDeg: Double,
            toDeg: Double,
        ): Double {
            var delta = (toDeg - fromDeg) % 360.0
            if (delta > 180.0) delta -= 360.0
            if (delta < -180.0) delta += 360.0
            return delta
        }

        /** Normalises an angle to -180..180. */
        fun normalizeDeg(degrees: Double): Double {
            var result = degrees % 360.0
            if (result > 180.0) result -= 360.0
            if (result < -180.0) result += 360.0
            return result
        }
    }
}

/** Constraint kinds a rig can declare between elements. */
sealed interface RigConstraint {
    /** Element whose transform is driven. */
    val targetId: String

    /** Elements read by the constraint. */
    val sourceIds: List<String>

    /** Priority: higher applies later (wins conflicts). */
    val priority: Int
}

/** Target copies source position plus offset (parenting without rotation). */
data class PositionConstraint(
    override val targetId: String,
    val sourceId: String,
    val offsetX: Double = 0.0,
    val offsetY: Double = 0.0,
    val weight: Double = 1.0,
    override val priority: Int = 0,
) : RigConstraint {
    override val sourceIds: List<String> get() = listOf(sourceId)
}

/** Target copies source rotation plus offset. */
data class RotationConstraint(
    override val targetId: String,
    val sourceId: String,
    val offsetDeg: Double = 0.0,
    val weight: Double = 1.0,
    override val priority: Int = 0,
) : RigConstraint {
    override val sourceIds: List<String> get() = listOf(sourceId)
}

/** Target copies source scale, optionally preserving aspect. */
data class ScaleConstraint(
    override val targetId: String,
    val sourceId: String,
    val uniform: Boolean = false,
    val weight: Double = 1.0,
    override val priority: Int = 0,
) : RigConstraint {
    override val sourceIds: List<String> get() = listOf(sourceId)
}

/** Target looks at a point (another element or fixed coordinates). */
data class LookAtConstraint(
    override val targetId: String,
    val sourceId: String?,
    val fixedX: Double = 0.0,
    val fixedY: Double = 0.0,
    val angleOffsetDeg: Double = 0.0,
    val weight: Double = 1.0,
    override val priority: Int = 0,
) : RigConstraint {
    override val sourceIds: List<String> get() = listOfNotNull(sourceId)
}

/** Target stays at a fixed distance from source (rope / IK-ish link). */
data class DistanceConstraint(
    override val targetId: String,
    val sourceId: String,
    val distancePx: Double,
    val weight: Double = 1.0,
    override val priority: Int = 0,
) : RigConstraint {
    init {
        require(distancePx >= 0.0) { "distance must be >= 0" }
    }

    override val sourceIds: List<String> get() = listOf(sourceId)
}

/** Target position is clamped inside a rectangle. */
data class BoundsConstraint(
    override val targetId: String,
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double,
    override val priority: Int = 10,
) : RigConstraint {
    override val sourceIds: List<String> get() = emptyList()

    init {
        require(maxX >= minX && maxY >= minY) { "inverted bounds" }
    }
}

/** Target mirrors source across a vertical/horizontal axis. */
data class MirrorConstraint(
    override val targetId: String,
    val sourceId: String,
    val axisX: Double? = null,
    val axisY: Double? = null,
    override val priority: Int = 0,
) : RigConstraint {
    override val sourceIds: List<String> get() = listOf(sourceId)

    init {
        require(axisX != null || axisY != null) { "mirror needs an axis" }
    }
}

/** Result of solving a rig: final transforms plus diagnostics. */
data class RigSolution(
    val transforms: Map<String, Transform2D>,
    val iterations: Int,
    val converged: Boolean,
    val maxResidualPx: Double,
    val conflicts: List<String>,
)

/**
 * Constraint solver for 2D rigs.
 *
 * Constraints form a dependency graph; acyclic parts resolve in
 * topological order in one pass. Cyclic or mutually-influencing
 * constraints (distance links, look-at pairs) iterate Gauss-Seidel style
 * until the largest movement in a pass falls below epsilon or the
 * iteration budget runs out, in which case non-convergence is reported
 * with the residual instead of silently returning jitter.
 */
object ConstraintSolver {
    /**
     * Solves [constraints] over initial [transforms]. Elements without
     * constraints keep their initial transform.
     */
    fun solve(
        transforms: Map<String, Transform2D>,
        constraints: List<RigConstraint>,
        maxIterations: Int = 64,
        epsilonPx: Double = 1e-6,
    ): RigSolution {
        require(maxIterations >= 1) { "maxIterations must be >= 1" }
        val state = transforms.toMutableMap()
        for (constraint in constraints) {
            require(constraint.targetId in state) { "unknown target: ${constraint.targetId}" }
            for (source in constraint.sourceIds) {
                require(source in state) { "unknown source: $source" }
            }
        }
        val ordered =
            constraints.sortedWith(
                compareBy({ it.priority }, { dependencyDepth(it, constraints) }, { it.targetId }),
            )
        val conflicts = detectConflicts(constraints)
        var iterations = 0
        var residual = Double.POSITIVE_INFINITY
        while (iterations < maxIterations) {
            iterations++
            var maxMovement = 0.0
            for (constraint in ordered) {
                val before = state.getValue(constraint.targetId)
                val after = apply(constraint, state)
                maxMovement =
                    max(
                        maxMovement,
                        max(abs(after.x - before.x), abs(after.y - before.y)),
                    )
                state[constraint.targetId] = after
            }
            residual = maxMovement
            if (maxMovement <= epsilonPx) break
        }
        return RigSolution(
            transforms = state.toMap(),
            iterations = iterations,
            converged = residual <= epsilonPx,
            maxResidualPx = if (residual.isInfinite()) 0.0 else residual,
            conflicts = conflicts,
        )
    }

    private fun dependencyDepth(
        constraint: RigConstraint,
        all: List<RigConstraint>,
    ): Int {
        val targets = all.map { it.targetId }.toSet()
        var depth = 0
        var frontier = constraint.sourceIds.toSet()
        val seen = mutableSetOf<String>()
        while (frontier.isNotEmpty() && depth < 64) {
            val next = mutableSetOf<String>()
            for (id in frontier) {
                if (!seen.add(id)) continue
                if (id in targets) {
                    depth++
                    next += all.filter { it.targetId == id }.flatMap { it.sourceIds }
                }
            }
            frontier = next
        }
        return depth
    }

    private fun detectConflicts(constraints: List<RigConstraint>): List<String> {
        val conflicts = mutableListOf<String>()
        val byTarget = constraints.groupBy { it.targetId }
        for ((target, list) in byTarget) {
            val positionWriters = list.filterIsInstance<PositionConstraint>()
            if (positionWriters.size > 1 && positionWriters.all { it.weight >= 1.0 }) {
                conflicts += "$target has ${positionWriters.size} full-weight position constraints"
            }
            val rotationWriters =
                list.filter {
                    it is RotationConstraint || it is LookAtConstraint
                }
            if (rotationWriters.size > 1) {
                conflicts += "$target has ${rotationWriters.size} rotation constraints"
            }
        }
        return conflicts
    }

    /** Applies one constraint to the current state, returning new target. */
    fun apply(
        constraint: RigConstraint,
        state: Map<String, Transform2D>,
    ): Transform2D {
        val target = state.getValue(constraint.targetId)
        return when (constraint) {
            is PositionConstraint -> {
                val source = state.getValue(constraint.sourceId)
                val desiredX = source.x + constraint.offsetX
                val desiredY = source.y + constraint.offsetY
                val w = constraint.weight.coerceIn(0.0, 1.0)
                target.copy(
                    x = target.x + (desiredX - target.x) * w,
                    y = target.y + (desiredY - target.y) * w,
                )
            }
            is RotationConstraint -> {
                val source = state.getValue(constraint.sourceId)
                val desired = source.rotationDeg + constraint.offsetDeg
                val w = constraint.weight.coerceIn(0.0, 1.0)
                target.copy(
                    rotationDeg =
                        target.rotationDeg +
                            Transform2D.shortestArcDeg(target.rotationDeg, desired) * w,
                )
            }
            is ScaleConstraint -> {
                val source = state.getValue(constraint.sourceId)
                val w = constraint.weight.coerceIn(0.0, 1.0)
                if (constraint.uniform) {
                    val uniform = sqrt(abs(source.scaleX * source.scaleY))
                    target.copy(
                        scaleX = target.scaleX + (uniform - target.scaleX) * w,
                        scaleY = target.scaleY + (uniform - target.scaleY) * w,
                    )
                } else {
                    target.copy(
                        scaleX = target.scaleX + (source.scaleX - target.scaleX) * w,
                        scaleY = target.scaleY + (source.scaleY - target.scaleY) * w,
                    )
                }
            }
            is LookAtConstraint -> {
                val (lookX, lookY) =
                    if (constraint.sourceId != null) {
                        val source = state.getValue(constraint.sourceId)
                        source.x to source.y
                    } else {
                        constraint.fixedX to constraint.fixedY
                    }
                val angle =
                    Math.toDegrees(atan2(lookY - target.y, lookX - target.x)) +
                        constraint.angleOffsetDeg
                val w = constraint.weight.coerceIn(0.0, 1.0)
                target.copy(
                    rotationDeg =
                        target.rotationDeg +
                            Transform2D.shortestArcDeg(target.rotationDeg, angle) * w,
                )
            }
            is DistanceConstraint -> {
                val source = state.getValue(constraint.sourceId)
                val dx = target.x - source.x
                val dy = target.y - source.y
                val current = sqrt(dx * dx + dy * dy)
                val w = constraint.weight.coerceIn(0.0, 1.0)
                if (current < 1e-9) {
                    target.copy(x = source.x + constraint.distancePx * w)
                } else {
                    val desiredX = source.x + dx / current * constraint.distancePx
                    val desiredY = source.y + dy / current * constraint.distancePx
                    target.copy(
                        x = target.x + (desiredX - target.x) * w,
                        y = target.y + (desiredY - target.y) * w,
                    )
                }
            }
            is BoundsConstraint ->
                target.copy(
                    x = target.x.coerceIn(constraint.minX, constraint.maxX),
                    y = target.y.coerceIn(constraint.minY, constraint.maxY),
                )
            is MirrorConstraint -> {
                val source = state.getValue(constraint.sourceId)
                target.copy(
                    x = if (constraint.axisX != null) 2.0 * constraint.axisX - source.x else target.x,
                    y = if (constraint.axisY != null) 2.0 * constraint.axisY - source.y else target.y,
                    rotationDeg = if (constraint.axisX != null) -source.rotationDeg else source.rotationDeg,
                )
            }
        }
    }

    /**
     * Two-bone IK: joint position for a chain root->joint->end with bone
     * lengths [lengthA], [lengthB] reaching toward [target]. [bendSign]
     * chooses elbow side. Returns joint and clamped end positions.
     */
    fun twoBoneIk(
        rootX: Double,
        rootY: Double,
        targetX: Double,
        targetY: Double,
        lengthA: Double,
        lengthB: Double,
        bendSign: Double = 1.0,
    ): Pair<Pair<Double, Double>, Pair<Double, Double>> {
        require(lengthA > 0 && lengthB > 0) { "bone lengths must be positive" }
        val dx = targetX - rootX
        val dy = targetY - rootY
        val distance = sqrt(dx * dx + dy * dy)
        val maxReach = lengthA + lengthB
        val minReach = abs(lengthA - lengthB)
        val clampedDistance = distance.coerceIn(max(minReach, 1e-9), maxReach)
        val ux = if (distance < 1e-9) 1.0 else dx / distance
        val uy = if (distance < 1e-9) 0.0 else dy / distance
        val endX = rootX + ux * clampedDistance
        val endY = rootY + uy * clampedDistance
        val a =
            (lengthA * lengthA - lengthB * lengthB + clampedDistance * clampedDistance) /
                (2.0 * clampedDistance)
        val h = sqrt(max(0.0, lengthA * lengthA - a * a))
        val jointX = rootX + ux * a - uy * h * bendSign
        val jointY = rootY + uy * a + ux * h * bendSign
        return (jointX to jointY) to (endX to endY)
    }
}
