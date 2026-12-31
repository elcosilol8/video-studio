package com.rotalex.videostudio.core.engine.character

import kotlin.math.*

/**
 * Idea 64 (expandida) — rig 2D/2.5D de personaje.
 * Convención: ángulos en radianes, 0 = +X, positivo antihorario, Y hacia arriba.
 * Todo es puro y determinista: misma pose/tiempo => mismo resultado.
 */

data class Vec2(
    val x: Double,
    val y: Double,
) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)

    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)

    operator fun times(s: Double) = Vec2(x * s, y * s)

    operator fun div(s: Double) = Vec2(x / s, y / s)

    operator fun unaryMinus() = Vec2(-x, -y)

    val len: Double get() = hypot(x, y)
    val lenSq: Double get() = x * x + y * y

    fun norm(): Vec2 = if (len == 0.0) Vec2(1.0, 0.0) else this / len

    fun dot(o: Vec2): Double = x * o.x + y * o.y

    fun cross(o: Vec2): Double = x * o.y - y * o.x

    fun rotate(a: Double): Vec2 {
        val c = cos(a)
        val s = sin(a)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    fun angle(): Double = atan2(y, x)

    fun dist(o: Vec2): Double = (this - o).len

    fun lerp(
        o: Vec2,
        t: Double,
    ): Vec2 = this + (o - this) * t

    fun clampLen(max: Double): Vec2 = if (len <= max) this else norm() * max

    companion object {
        val ZERO = Vec2(0.0, 0.0)

        fun fromAngle(
            a: Double,
            len: Double = 1.0,
        ) = Vec2(cos(a) * len, sin(a) * len)
    }
}

/** Envuelve a (-PI, PI]. */
fun wrapPi(a: Double): Double {
    var r = a % (2 * PI)
    if (r <= -PI) r += 2 * PI
    if (r > PI) r -= 2 * PI
    return r
}

/** Interpola ángulos por el arco corto (350° -> 10° pasa por 0°, no por 180°). */
fun lerpAngle(
    a: Double,
    b: Double,
    t: Double,
): Double = a + wrapPi(b - a) * t

fun clamp(
    v: Double,
    lo: Double,
    hi: Double,
): Double = v.coerceIn(lo, hi)

fun lerp(
    a: Double,
    b: Double,
    t: Double,
): Double = a + (b - a) * t

fun smoothstep(t: Double): Double {
    val c = t.coerceIn(0.0, 1.0)
    return c * c * (3 - 2 * c)
}

enum class Easing {
    LINEAR,
    SMOOTH,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    ;

    fun apply(t: Double): Double {
        val c = t.coerceIn(0.0, 1.0)
        return when (this) {
            LINEAR -> c
            SMOOTH -> smoothstep(c)
            EASE_IN -> c * c
            EASE_OUT -> 1 - (1 - c) * (1 - c)
            EASE_IN_OUT -> if (c < 0.5) 2 * c * c else 1 - ((-2 * c + 2).pow(2)) / 2
        }
    }
}

/**
 * Hueso: [restAngle] es el ángulo local de reposo; [minAngle]/[maxAngle]
 * limitan el ángulo local (relativo al padre), no el de mundo.
 */
data class Bone(
    val name: String,
    val parent: String?,
    val length: Double,
    val restAngle: Double = 0.0,
    val minAngle: Double = -PI,
    val maxAngle: Double = PI,
    /** Profundidad 2.5D para parallax/orden de dibujo (mayor = más cerca). */
    val z: Double = 0.0,
) {
    init {
        require(name.isNotBlank()) { "hueso sin nombre" }
        require(length > 0) { "hueso $name con longitud $length" }
        require(minAngle <= maxAngle) { "límites invertidos en $name" }
    }
}

/** Pose: ángulos locales por hueso + raíz (posición y rotación global). */
data class Pose(
    val angles: Map<String, Double> = emptyMap(),
    val root: Vec2 = Vec2.ZERO,
    val rootAngle: Double = 0.0,
) {
    fun withAngle(
        bone: String,
        angle: Double,
    ): Pose = copy(angles = angles + (bone to angle))

    fun withAngles(m: Map<String, Double>): Pose = copy(angles = angles + m)

    fun angle(
        bone: String,
        rest: Double = 0.0,
    ): Double = angles[bone] ?: rest

    companion object {
        val REST = Pose()
    }
}

/** Resultado FK de un hueso: segmento mundo start->end. */
data class Joint(
    val name: String,
    val start: Vec2,
    val end: Vec2,
    val worldAngle: Double,
    val length: Double,
    val z: Double,
)

class Rig(
    bones: List<Bone>,
) {
    /** Huesos en orden topológico (padre antes que hijo), sea cual sea el orden de entrada. */
    val bones: List<Bone>
    private val byName: Map<String, Bone>
    private val children: Map<String, List<String>>

    init {
        require(bones.isNotEmpty()) { "rig sin huesos" }
        val dup = bones.groupBy { it.name }.filterValues { it.size > 1 }.keys
        require(dup.isEmpty()) { "huesos duplicados: $dup" }
        byName = bones.associateBy { it.name }
        for (b in bones) {
            if (b.parent != null) {
                require(b.parent in byName) {
                    "hueso ${b.name}: padre inexistente ${b.parent}"
                }
            }
        }
        children =
            bones
                .filter { it.parent != null }
                .groupBy({ it.parent!! }, { it.name })
        // Topo determinista (Kahn con desempate alfabético); detecta ciclos.
        val indeg = bones.associate { it.name to if (it.parent == null) 0 else 1 }.toMutableMap()
        val ready = java.util.PriorityQueue<String>()
        indeg.filterValues { it == 0 }.keys.forEach(ready::add)
        val order = ArrayList<Bone>()
        while (ready.isNotEmpty()) {
            val n = ready.poll()
            order += byName.getValue(n)
            for (c in children[n].orEmpty()) {
                indeg[c] = indeg.getValue(c) - 1
                if (indeg[c] == 0) ready.add(c)
            }
        }
        require(order.size == bones.size) { "ciclo en la jerarquía del rig" }
        this.bones = order
    }

    fun bone(name: String): Bone = byName[name] ?: throw IllegalArgumentException("hueso inexistente: $name")

    fun contains(name: String): Boolean = name in byName

    fun childrenOf(name: String): List<String> = children[name].orEmpty()

    fun roots(): List<String> = bones.filter { it.parent == null }.map { it.name }

    /** Cadena raíz -> hueso (inclusive). */
    fun chain(name: String): List<String> {
        val out = ArrayList<String>()
        var cur: String? = bone(name).name
        while (cur != null) {
            out += cur
            cur = byName.getValue(cur).parent
        }
        return out.reversed()
    }

    /** Subárbol de [name] incluyéndolo (para máscaras de blend). */
    fun subtree(name: String): Set<String> {
        bone(name)
        val out = LinkedHashSet<String>()

        fun visit(n: String) {
            out += n
            childrenOf(n).forEach(::visit)
        }
        visit(name)
        return out
    }

    /** Recorta cada ángulo local a los límites de su hueso. */
    fun clampPose(pose: Pose): Pose =
        pose.copy(
            angles =
                pose.angles.mapValues { (name, a) ->
                    val b = byName[name] ?: return@mapValues a
                    clamp(a, b.minAngle, b.maxAngle)
                },
        )

    /**
     * FK puro: ángulos locales -> segmentos mundo. Hueso sin ángulo en la pose
     * usa su restAngle. Con [applyLimits] recorta antes de evaluar.
     */
    fun fk(
        pose: Pose = Pose.REST,
        applyLimits: Boolean = false,
    ): Map<String, Joint> {
        val p = if (applyLimits) clampPose(pose) else pose
        val out = LinkedHashMap<String, Joint>()
        for (b in bones) {
            val parentJoint = b.parent?.let { out.getValue(it) }
            val parentAngle = parentJoint?.worldAngle ?: p.rootAngle
            val start = parentJoint?.end ?: p.root
            val world = parentAngle + (p.angles[b.name] ?: b.restAngle)
            out[b.name] =
                Joint(
                    name = b.name,
                    start = start,
                    end = start + Vec2.fromAngle(world, b.length),
                    worldAngle = world,
                    length = b.length,
                    z = b.z,
                )
        }
        return out
    }

    /** Posición mundo del extremo de un hueso. */
    fun endOf(
        pose: Pose,
        name: String,
    ): Vec2 = fk(pose).getValue(name).end

    companion object {
        /**
         * Humanoide 2.5D de ejemplo (unidades arbitrarias, Y arriba, mira a +X
         * de perfil suave): cadera->columna->pecho->cuello->cabeza, brazos y
         * piernas con z para parallax (lado lejano z<0, cercano z>0).
         */
        fun humanoid(): Rig {
            val d = PI / 180.0
            return Rig(
                listOf(
                    Bone("hips", null, 0.30, 90 * d, z = 0.0),
                    Bone("spine", "hips", 0.35, 0.0),
                    Bone("chest", "spine", 0.35, 0.0),
                    Bone("neck", "chest", 0.18, 0.0),
                    Bone("head", "neck", 0.42, 0.0, minAngle = -70 * d, maxAngle = 70 * d),
                    Bone("upperArmL", "chest", 0.55, -160 * d, minAngle = -180 * d, maxAngle = 60 * d, z = 1.0),
                    Bone("foreArmL", "upperArmL", 0.50, -15 * d, minAngle = -150 * d, maxAngle = 0.0, z = 1.0),
                    Bone("handL", "foreArmL", 0.22, 0.0, minAngle = -70 * d, maxAngle = 70 * d, z = 1.0),
                    Bone("upperArmR", "chest", 0.55, -160 * d, minAngle = -180 * d, maxAngle = 60 * d, z = -1.0),
                    Bone("foreArmR", "upperArmR", 0.50, -15 * d, minAngle = -150 * d, maxAngle = 0.0, z = -1.0),
                    Bone("handR", "foreArmR", 0.22, 0.0, minAngle = -70 * d, maxAngle = 70 * d, z = -1.0),
                    Bone("thighL", "hips", 0.80, -175 * d, minAngle = -180 * d, maxAngle = 30 * d, z = 0.5),
                    Bone("shinL", "thighL", 0.80, 5 * d, minAngle = 0.0, maxAngle = 150 * d, z = 0.5),
                    Bone("footL", "shinL", 0.30, -80 * d, minAngle = -60 * d, maxAngle = 60 * d, z = 0.5),
                    Bone("thighR", "hips", 0.80, -175 * d, minAngle = -180 * d, maxAngle = 30 * d, z = -0.5),
                    Bone("shinR", "thighR", 0.80, 5 * d, minAngle = 0.0, maxAngle = 150 * d, z = -0.5),
                    Bone("footR", "shinR", 0.30, -80 * d, minAngle = -60 * d, maxAngle = 60 * d, z = -0.5),
                ),
            )
        }
    }
}
