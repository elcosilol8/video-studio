package com.rotalex.videostudio.core.engine.character

import kotlin.math.*

/**
 * Deformación 2.5D: skinning lineal (LBS) sobre huesos FK, keyforms
 * (blend shapes / morph targets), warp FFD por lattice bilineal, squash &
 * stretch con conservación de área y parallax por z.
 *
 * Un vértice vive en espacio de reposo (bind pose = FK de Pose.REST).
 * LBS: cada influencia transforma el vértice del espacio del hueso en reposo
 * al espacio del hueso en la pose actual, ponderado por peso normalizado.
 */

data class Influence(
    val bone: String,
    val weight: Double,
) {
    init {
        require(weight >= 0) { "peso de skinning negativo: $weight" }
    }
}

data class Vertex(
    val rest: Vec2,
    val influences: List<Influence>,
    val z: Double = 0.0,
) {
    init {
        require(influences.isNotEmpty()) { "vértice sin influencias" }
    }
}

class Mesh(
    val vertices: List<Vertex>,
    val triangles: List<IntArray> = emptyList(),
) {
    init {
        for (t in triangles) {
            require(t.size == 3 && t.all { it in vertices.indices }) { "triángulo inválido" }
        }
    }
}

/** Transformación rígida 2D: rotación + traslación. */
data class Rigid(
    val angle: Double,
    val offset: Vec2,
) {
    fun apply(p: Vec2): Vec2 = p.rotate(angle) + offset

    companion object {
        val IDENTITY = Rigid(0.0, Vec2.ZERO)
    }
}

/**
 * Matrices de skinning por hueso: lleva del bind pose a la pose dada.
 * T_bone = M_pose * M_bind^-1, con M = (rotación worldAngle, traslación start).
 */
fun Rig.skinTransforms(pose: Pose): Map<String, Rigid> {
    val bind = fk(Pose.REST)
    val cur = fk(pose)
    return bones.associate { b ->
        val bj = bind.getValue(b.name)
        val cj = cur.getValue(b.name)
        val dAngle = cj.worldAngle - bj.worldAngle
        // p' = R(d) * (p - bindStart) + curStart
        val offset = cj.start - bj.start.rotate(dAngle)
        b.name to Rigid(dAngle, offset)
    }
}

/** Deforma la malla con LBS. Pesos se normalizan por vértice. */
fun Rig.skin(
    mesh: Mesh,
    pose: Pose,
): List<Vec2> {
    val transforms = skinTransforms(pose)
    return mesh.vertices.map { v ->
        val total = v.influences.sumOf { it.weight }
        require(total > 0) { "vértice con pesos que suman 0" }
        var acc = Vec2.ZERO
        for (inf in v.influences) {
            val t =
                transforms[inf.bone]
                    ?: throw IllegalArgumentException("influencia a hueso inexistente: ${inf.bone}")
            acc += t.apply(v.rest) * (inf.weight / total)
        }
        acc
    }
}

/**
 * Keyform (blend shape): deltas por vértice respecto del reposo.
 * Se aplica ANTES del skinning (en espacio de reposo) o sobre puntos ya
 * deformados con [applyKeyformsToPoints].
 */
data class Keyform(
    val name: String,
    val deltas: List<Vec2>,
)

fun applyKeyforms(
    restPoints: List<Vec2>,
    keyforms: List<Keyform>,
    weights: Map<String, Double>,
): List<Vec2> {
    for (k in keyforms) {
        require(k.deltas.size == restPoints.size) {
            "keyform ${k.name}: ${k.deltas.size} deltas para ${restPoints.size} vértices"
        }
    }
    return restPoints.mapIndexed { i, p ->
        var acc = p
        for (k in keyforms) {
            val w = weights[k.name] ?: 0.0
            if (w != 0.0) acc += k.deltas[i] * w // peso puede exceder 1 (exagerar) o ser negativo
        }
        acc
    }
}

/** Pipeline completo: keyforms en reposo -> LBS a la pose. */
fun Rig.deform(
    mesh: Mesh,
    pose: Pose,
    keyforms: List<Keyform> = emptyList(),
    keyformWeights: Map<String, Double> = emptyMap(),
): List<Vec2> {
    val shaped = applyKeyforms(mesh.vertices.map { it.rest }, keyforms, keyformWeights)
    val shapedMesh =
        Mesh(
            mesh.vertices.mapIndexed { i, v -> v.copy(rest = shaped[i]) },
            mesh.triangles,
        )
    return skin(shapedMesh, pose)
}

/**
 * Warp FFD: lattice de puntos de control sobre una caja; cada punto se
 * desplaza por interpolación bilineal de los desplazamientos de control.
 * Fuera de la caja el desplazamiento se extrapola con el borde (clamp de uv).
 */
class FfdLattice(
    val origin: Vec2,
    val size: Vec2,
    val cols: Int,
    val rows: Int,
    /** Desplazamientos de control, fila mayor, (rows x cols). */
    val displacements: List<Vec2>,
) {
    init {
        require(cols >= 2 && rows >= 2) { "lattice mínimo 2x2" }
        require(size.x > 0 && size.y > 0) { "caja FFD degenerada" }
        require(displacements.size == cols * rows) {
            "displacements=${displacements.size} != $cols*$rows"
        }
    }

    fun warp(p: Vec2): Vec2 {
        val u = ((p.x - origin.x) / size.x).coerceIn(0.0, 1.0) * (cols - 1)
        val v = ((p.y - origin.y) / size.y).coerceIn(0.0, 1.0) * (rows - 1)
        val c0 = floor(u).toInt().coerceAtMost(cols - 2)
        val r0 = floor(v).toInt().coerceAtMost(rows - 2)
        val fu = u - c0
        val fv = v - r0

        fun d(
            c: Int,
            r: Int,
        ) = displacements[r * cols + c]
        val top = d(c0, r0).lerp(d(c0 + 1, r0), fu)
        val bottom = d(c0, r0 + 1).lerp(d(c0 + 1, r0 + 1), fu)
        return p + top.lerp(bottom, fv)
    }

    fun warpAll(points: List<Vec2>): List<Vec2> = points.map(::warp)
}

/**
 * Squash & stretch alrededor de un ancla, conservando área:
 * sx = amount, sy = 1/amount. amount>1 estira en X y aplasta en Y.
 */
fun squashStretch(
    points: List<Vec2>,
    anchor: Vec2,
    amount: Double,
    angle: Double = 0.0,
): List<Vec2> {
    require(amount > 0) { "amount debe ser positivo: $amount" }
    return points.map { p ->
        val local = (p - anchor).rotate(-angle)
        val scaled = Vec2(local.x * amount, local.y / amount)
        anchor + scaled.rotate(angle)
    }
}

/**
 * Parallax 2.5D: desplaza un punto según su z y el movimiento de cámara.
 * z=0 plano focal (sin desplazamiento), z>0 cerca (se mueve más, en contra).
 */
fun parallax(
    p: Vec2,
    z: Double,
    cameraDelta: Vec2,
    focal: Double = 10.0,
): Vec2 {
    require(focal > 0) { "focal debe ser positivo" }
    val factor = z / (focal + z)
    return p - cameraDelta * factor
}

/** Orden de dibujo 2.5D: z ascendente (lejos primero). Estable. */
fun <T> drawOrder(
    items: List<T>,
    zOf: (T) -> Double,
): List<T> = items.sortedBy(zOf)
