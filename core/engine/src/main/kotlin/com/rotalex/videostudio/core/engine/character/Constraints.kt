package com.rotalex.videostudio.core.engine.character

import kotlin.math.*

/**
 * Constraints y look-at: se aplican DESPUÉS del blend/clip, en orden, sobre
 * la pose. Cada constraint es una función Pose -> Pose que lee la FK actual.
 */

sealed interface Constraint {
    fun apply(
        rig: Rig,
        pose: Pose,
    ): Pose
}

/** Limita el ángulo local de un hueso (tope anatómico duro). */
data class AngleLimit(
    val bone: String,
    val min: Double,
    val max: Double,
) : Constraint {
    init {
        require(min <= max) { "límites invertidos en $bone" }
    }

    override fun apply(
        rig: Rig,
        pose: Pose,
    ): Pose {
        val rest = rig.bone(bone).restAngle
        return pose.withAngle(bone, clamp(pose.angle(bone, rest), min, max))
    }
}

/**
 * Aim: el hueso apunta su eje +X local hacia [target] mundo, con peso.
 * [offset] rota el apunte (p. ej. el hueso mira de costado).
 */
data class AimConstraint(
    val bone: String,
    val target: Vec2,
    val weight: Double = 1.0,
    val offset: Double = 0.0,
) : Constraint {
    override fun apply(
        rig: Rig,
        pose: Pose,
    ): Pose {
        val joints = rig.fk(pose)
        val j = joints.getValue(bone)
        val parentAngle =
            rig.bone(bone).parent?.let { joints.getValue(it).worldAngle }
                ?: pose.rootAngle
        val desiredWorld = (target - j.start).angle() + offset
        val desiredLocal = wrapPi(desiredWorld - parentAngle)
        val current = pose.angle(bone, rig.bone(bone).restAngle)
        return pose.withAngle(bone, lerpAngle(current, desiredLocal, weight.coerceIn(0.0, 1.0)))
    }
}

/** Copia rotación de otro hueso (local) con peso — párpados, accesorios. */
data class CopyRotation(
    val bone: String,
    val source: String,
    val weight: Double = 1.0,
) : Constraint {
    override fun apply(
        rig: Rig,
        pose: Pose,
    ): Pose {
        val cur = pose.angle(bone, rig.bone(bone).restAngle)
        val src = pose.angle(source, rig.bone(source).restAngle)
        return pose.withAngle(bone, lerpAngle(cur, src, weight.coerceIn(0.0, 1.0)))
    }
}

/**
 * Distancia: mantiene el extremo de [bone] a [distance] del target moviendo
 * la raíz de la pose (pies plantados / mano apoyada sin IK completa).
 */
data class RootDistanceConstraint(
    val bone: String,
    val target: Vec2,
    val distance: Double,
    val weight: Double = 1.0,
) : Constraint {
    override fun apply(
        rig: Rig,
        pose: Pose,
    ): Pose {
        val end = rig.fk(pose).getValue(bone).end
        val delta = end - target
        val d = delta.len
        if (d == 0.0) return pose
        val correction = delta.norm() * (distance - d) * weight.coerceIn(0.0, 1.0)
        return pose.copy(root = pose.root + correction)
    }
}

/** Aplica constraints en orden y recorta a límites del rig al final. */
fun Rig.applyConstraints(
    pose: Pose,
    constraints: List<Constraint>,
    clampToRigLimits: Boolean = true,
): Pose {
    var out = pose
    for (c in constraints) out = c.apply(this, out)
    return if (clampToRigLimits) clampPose(out) else out
}

/**
 * Look-at completo: ojos (gaze) + cabeza/cuello repartiendo el giro, con
 * límites por hueso y peso global. El target es un punto mundo; el reparto
 * típico: cuello 35%, cabeza 65% del yaw restante tras los ojos.
 */
data class LookAtResult(
    val pose: Pose,
    val eyeYaw: Double,
    val eyePitch: Double,
    val headYaw: Double,
)

fun Rig.lookAt(
    pose: Pose,
    target: Vec2,
    headBone: String = "head",
    neckBone: String? = "neck",
    weight: Double = 1.0,
    maxEyeYaw: Double = 0.6,
    maxHeadYaw: Double = 1.1,
): LookAtResult {
    val w = weight.coerceIn(0.0, 1.0)
    val joints = fk(pose)
    val head = joints.getValue(headBone)
    // Dirección deseada de la cara: el hueso cabeza apunta +X local tras FK;
    // su "frente" es su ángulo mundo. Error = cuánto falta girar.
    val desired = (target - head.start).angle()
    val error = wrapPi(desired - head.worldAngle) * w

    val eyeYaw = clamp(error, -maxEyeYaw, maxEyeYaw)
    val remaining = clamp(error - eyeYaw * 0.5, -maxHeadYaw, maxHeadYaw)

    var out = pose
    if (neckBone != null && contains(neckBone)) {
        val cur = out.angle(neckBone, bone(neckBone).restAngle)
        out = out.withAngle(neckBone, cur + remaining * 0.35)
    }
    val headCur = out.angle(headBone, bone(headBone).restAngle)
    val headShare = if (neckBone != null && contains(neckBone)) 0.65 else 1.0
    out = out.withAngle(headBone, headCur + remaining * headShare)
    out = clampPose(out)
    // Pitch de ojos: componente vertical normalizada de la dirección.
    val dir = (target - head.start).norm()
    val eyePitch = clamp(asin(dir.y.coerceIn(-1.0, 1.0)) * w, -0.45, 0.45)
    return LookAtResult(out, eyeYaw, eyePitch, remaining)
}
