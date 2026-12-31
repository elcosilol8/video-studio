package com.rotalex.videostudio.core.engine.character

import kotlin.math.*

/** IK: analítica 2 huesos, FABRIK con límites de flexión y CCD. */

data class Ik2Result(
    /** Ángulos locales (hombro, codo) relativos al padre del hombro / al hombro. */
    val shoulder: Double,
    val elbow: Double,
    val reached: Boolean,
    /** Target efectivamente alcanzado (recortado al alcance de la cadena). */
    val clampedTarget: Vec2,
)

/**
 * IK analítica de 2 huesos. [target] relativo al origen del hombro.
 * [bend] = +1/-1 elige el lado de flexión del codo.
 * Fuera de alcance: estira hacia el target (reached=false); demasiado cerca:
 * pliega al mínimo |l1-l2|. Nunca devuelve NaN, ni con target en el origen.
 */
fun ik2(
    l1: Double,
    l2: Double,
    target: Vec2,
    bend: Double = 1.0,
): Ik2Result {
    require(l1 > 0 && l2 > 0) { "longitudes deben ser positivas: $l1, $l2" }
    val sign = if (bend < 0) -1.0 else 1.0
    val dist = target.len
    val maxReach = l1 + l2
    val minReach = abs(l1 - l2)
    val d = dist.coerceIn(minReach + 1e-9, maxReach - 1e-9)
    val dir = if (dist == 0.0) Vec2(1.0, 0.0) else target / dist
    val cosElbow = ((d * d - l1 * l1 - l2 * l2) / (2 * l1 * l2)).coerceIn(-1.0, 1.0)
    val elbow = sign * acos(cosElbow)
    val shoulder = atan2(dir.y, dir.x) - atan2(l2 * sin(elbow), l1 + l2 * cos(elbow))
    return Ik2Result(
        shoulder = shoulder,
        elbow = elbow,
        reached = dist in minReach..maxReach,
        clampedTarget = dir * d,
    )
}

/** IK2 con polo: el codo apunta hacia [pole] (relativo al hombro). */
fun ik2WithPole(
    l1: Double,
    l2: Double,
    target: Vec2,
    pole: Vec2,
): Ik2Result {
    val bend = if (target.cross(pole) >= 0) 1.0 else -1.0
    return ik2(l1, l2, target, bend)
}

/**
 * Aplica IK2 a dos huesos del rig dentro de una pose: resuelve en mundo
 * (target absoluto) y convierte a ángulos locales respetando el padre.
 */
fun Rig.ik2Pose(
    pose: Pose,
    shoulderBone: String,
    elbowBone: String,
    targetWorld: Vec2,
    bend: Double = 1.0,
    applyLimits: Boolean = true,
): Pose {
    val joints = fk(pose)
    val sh = joints.getValue(shoulderBone)
    val parentAngle =
        bone(shoulderBone).parent?.let { joints.getValue(it).worldAngle }
            ?: pose.rootAngle
    val local = (targetWorld - sh.start).rotate(-parentAngle)
    val r = ik2(bone(shoulderBone).length, bone(elbowBone).length, local, bend)
    var out = pose.withAngles(mapOf(shoulderBone to r.shoulder, elbowBone to r.elbow))
    if (applyLimits) out = clampPose(out)
    return out
}

data class FabrikResult(
    val points: List<Vec2>,
    val iterationsUsed: Int,
    val reached: Boolean,
    val error: Double,
)

/**
 * FABRIK: cadena de puntos con longitudes fijas, raíz fija.
 * [maxBend] (radianes, por articulación interior) limita cuánto se dobla
 * respecto del segmento anterior; null = sin límite. Con límite el target
 * puede quedar inalcanzable: reached=false y error>0, sin romper longitudes.
 */
fun fabrik(
    points: List<Vec2>,
    lengths: List<Double>,
    target: Vec2,
    iterations: Int = 32,
    tolerance: Double = 1e-6,
    maxBend: Double? = null,
): FabrikResult {
    require(points.size >= 2) { "FABRIK necesita al menos 2 puntos" }
    require(lengths.size == points.size - 1) { "lengths=${lengths.size} != puntos-1" }
    require(lengths.all { it > 0 }) { "longitudes deben ser positivas" }
    require(iterations >= 1) { "iterations debe ser >= 1" }
    val root = points.first()
    val total = lengths.sum()
    val p = points.toMutableList()

    if (root.dist(target) > total) {
        // Inalcanzable: estirar en línea hacia el target, sin iterar.
        val dir = (target - root).norm()
        var acc = root
        for (i in 1..p.lastIndex) {
            acc += dir * lengths[i - 1]
            p[i] = acc
        }
        return FabrikResult(p.toList(), 0, false, p.last().dist(target))
    }

    fun clampBend(
        prevDir: Vec2,
        dir: Vec2,
    ): Vec2 {
        if (maxBend == null) return dir
        val a = wrapPi(dir.angle() - prevDir.angle())
        val c = a.coerceIn(-maxBend, maxBend)
        return Vec2.fromAngle(prevDir.angle() + c)
    }

    var used = 0
    for (iter in 1..iterations) {
        used = iter
        // Backward: efector al target, arrastrando hacia la raíz.
        p[p.lastIndex] = target
        for (i in p.lastIndex - 1 downTo 0) {
            p[i] = p[i + 1] + (p[i] - p[i + 1]).norm() * lengths[i]
        }
        // Forward: raíz fija, repropagar (con límite de flexión si hay).
        p[0] = root
        var prevDir: Vec2? = null
        for (i in 1..p.lastIndex) {
            var dir = (p[i] - p[i - 1]).norm()
            prevDir?.let { dir = clampBend(it, dir) }
            p[i] = p[i - 1] + dir * lengths[i - 1]
            prevDir = dir
        }
        if (p.last().dist(target) <= tolerance) break
    }
    val err = p.last().dist(target)
    return FabrikResult(p.toList(), used, err <= max(tolerance, 1e-4), err)
}

/** FABRIK sobre una cadena del rig: devuelve la pose con los ángulos resueltos. */
fun Rig.fabrikPose(
    pose: Pose,
    chainBones: List<String>,
    targetWorld: Vec2,
    iterations: Int = 32,
    respectLimits: Boolean = true,
): Pose {
    require(chainBones.size >= 2) { "cadena FABRIK necesita al menos 2 huesos" }
    val joints = fk(pose)
    val points = ArrayList<Vec2>()
    points += joints.getValue(chainBones.first()).start
    for (b in chainBones) points += joints.getValue(b).end
    val lengths = chainBones.map { bone(it).length }
    val r = fabrik(points, lengths, targetWorld, iterations)
    val angles = HashMap(pose.angles)
    var parentWorld =
        bone(chainBones.first())
            .parent
            ?.let { joints.getValue(it).worldAngle } ?: pose.rootAngle
    for (i in chainBones.indices) {
        val world = (r.points[i + 1] - r.points[i]).angle()
        angles[chainBones[i]] = wrapPi(world - parentWorld)
        parentWorld = world
    }
    val out = pose.copy(angles = angles)
    return if (respectLimits) clampPose(out) else out
}

/**
 * CCD (cyclic coordinate descent): rota cada articulación, de la punta a la
 * raíz, para apuntar el efector al target. Útil con límites por articulación
 * ([maxStep] por iteración). Devuelve puntos nuevos, raíz fija.
 */
fun ccd(
    points: List<Vec2>,
    lengths: List<Double>,
    target: Vec2,
    iterations: Int = 64,
    tolerance: Double = 1e-6,
): FabrikResult {
    require(points.size >= 2 && lengths.size == points.size - 1) { "cadena CCD inválida" }
    val p = points.toMutableList()
    var used = 0
    for (iter in 1..iterations) {
        used = iter
        if (p.last().dist(target) <= tolerance) break
        for (i in p.lastIndex - 1 downTo 0) {
            val toEnd = p.last() - p[i]
            val toTarget = target - p[i]
            if (toEnd.lenSq == 0.0 || toTarget.lenSq == 0.0) continue
            val delta = wrapPi(toTarget.angle() - toEnd.angle())
            for (j in i + 1..p.lastIndex) {
                p[j] = p[i] + (p[j] - p[i]).rotate(delta)
            }
        }
    }
    val err = p.last().dist(target)
    return FabrikResult(p.toList(), used, err <= max(tolerance, 1e-4), err)
}
