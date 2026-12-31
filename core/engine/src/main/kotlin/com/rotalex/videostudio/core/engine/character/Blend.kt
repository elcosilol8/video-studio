package com.rotalex.videostudio.core.engine.character

/**
 * Blend de poses con máscaras, capas override/aditivas, clips con keyframes
 * y máquina de estados con crossfade. Ángulos siempre por arco corto.
 */

/**
 * Mezcla A->B: [weight] global 0..1 y [mask] por hueso 0..1 (peso efectivo
 * = weight * mask). Hueso sin máscara usa [defaultMask]. Raíz y rootAngle
 * también se mezclan (con weight, sin máscara).
 */
fun blendPose(
    a: Pose,
    b: Pose,
    weight: Double,
    mask: Map<String, Double> = emptyMap(),
    defaultMask: Double = 1.0,
): Pose {
    val w = weight.coerceIn(0.0, 1.0)
    val keys = a.angles.keys + b.angles.keys
    val angles =
        keys.associateWith { k ->
            val m = (mask[k] ?: defaultMask).coerceIn(0.0, 1.0)
            lerpAngle(a.angles[k] ?: 0.0, b.angles[k] ?: 0.0, w * m)
        }
    return Pose(
        angles = angles,
        root = a.root.lerp(b.root, w),
        rootAngle = lerpAngle(a.rootAngle, b.rootAngle, w),
    )
}

/** Suma un delta (pose aditiva: respiración, recoil) escalado por peso/máscara. */
fun additivePose(
    base: Pose,
    delta: Pose,
    weight: Double = 1.0,
    mask: Map<String, Double> = emptyMap(),
    defaultMask: Double = 1.0,
): Pose {
    val w = weight.coerceIn(0.0, 1.0)
    val angles = HashMap(base.angles)
    for ((k, v) in delta.angles) {
        val m = (mask[k] ?: defaultMask).coerceIn(0.0, 1.0)
        angles[k] = (angles[k] ?: 0.0) + v * w * m
    }
    return base.copy(
        angles = angles,
        root = base.root + delta.root * w,
        rootAngle = base.rootAngle + delta.rootAngle * w,
    )
}

enum class LayerMode { OVERRIDE, ADDITIVE }

data class PoseLayer(
    val pose: Pose,
    val weight: Double = 1.0,
    val mask: Map<String, Double> = emptyMap(),
    val defaultMask: Double = 1.0,
    val mode: LayerMode = LayerMode.OVERRIDE,
)

/** Aplica capas en orden sobre [base]: override mezcla, additive suma. */
fun applyLayers(
    base: Pose,
    layers: List<PoseLayer>,
): Pose =
    layers.fold(base) { acc, layer ->
        when (layer.mode) {
            LayerMode.OVERRIDE -> blendPose(acc, layer.pose, layer.weight, layer.mask, layer.defaultMask)
            LayerMode.ADDITIVE -> additivePose(acc, layer.pose, layer.weight, layer.mask, layer.defaultMask)
        }
    }

/** Máscara 1 en el subárbol de [rootBone], 0 fuera (p. ej. "solo brazo izquierdo"). */
fun Rig.subtreeMask(
    rootBone: String,
    inside: Double = 1.0,
    outside: Double = 0.0,
): Map<String, Double> {
    val sub = subtree(rootBone)
    return bones.associate { it.name to if (it.name in sub) inside else outside }
}

/** Máscara con caída por distancia jerárquica desde [rootBone] (suave en el hombro). */
fun Rig.falloffMask(
    rootBone: String,
    falloffPerLevel: Double,
): Map<String, Double> {
    require(falloffPerLevel in 0.0..1.0) { "falloff fuera de 0..1: $falloffPerLevel" }
    val out = HashMap<String, Double>()

    fun visit(
        name: String,
        value: Double,
    ) {
        out[name] = value.coerceIn(0.0, 1.0)
        childrenOf(name).forEach { visit(it, value - falloffPerLevel) }
    }
    visit(rootBone, 1.0)
    // Ancestros del root también reciben algo decreciente (el torso acompaña).
    var cur = bone(rootBone).parent
    var v = 1.0 - falloffPerLevel
    while (cur != null && v > 0) {
        out[cur] = v
        v -= falloffPerLevel
        cur = bone(cur).parent
    }
    return out
}

// ---------------------------------------------------------------- clips

enum class LoopMode { ONCE, LOOP, PING_PONG }

data class PoseKey(
    val time: Double,
    val pose: Pose,
    val easing: Easing = Easing.SMOOTH,
)

/**
 * Clip de poses con keyframes. [sample] es puro: loop/ping-pong se resuelven
 * aritméticamente, sin estado. Entre claves mezcla con la easing de la clave
 * de destino.
 */
class PoseClip(
    val name: String,
    keys: List<PoseKey>,
    val loop: LoopMode = LoopMode.LOOP,
) {
    val keys: List<PoseKey> = keys.sortedBy { it.time }
    val duration: Double

    init {
        require(this.keys.isNotEmpty()) { "clip $name sin claves" }
        require(this.keys.zipWithNext().all { it.first.time < it.second.time }) {
            "clip $name con tiempos duplicados"
        }
        duration = this.keys.last().time - this.keys.first().time
        require(loop == LoopMode.ONCE || duration > 0 || this.keys.size == 1) { "clip $name en loop con duración 0" }
    }

    private fun localTime(t: Double): Double {
        val start = keys.first().time
        if (duration == 0.0) return start
        val rel = t - start
        return start +
            when (loop) {
                LoopMode.ONCE -> rel.coerceIn(0.0, duration)
                LoopMode.LOOP -> ((rel % duration) + duration) % duration
                LoopMode.PING_PONG -> {
                    val period = 2 * duration
                    val m = ((rel % period) + period) % period
                    if (m <= duration) m else period - m
                }
            }
    }

    fun sample(t: Double): Pose {
        if (keys.size == 1) return keys[0].pose
        val lt = localTime(t)
        if (lt <= keys.first().time) return keys.first().pose
        if (lt >= keys.last().time) return keys.last().pose
        val i = keys.indexOfLast { it.time <= lt }
        val a = keys[i]
        val b = keys[i + 1]
        val f = (lt - a.time) / (b.time - a.time)
        return blendPose(a.pose, b.pose, b.easing.apply(f))
    }

    /** ¿Terminó? Solo tiene sentido en ONCE. */
    fun isFinished(t: Double): Boolean = loop == LoopMode.ONCE && t - keys.first().time >= duration
}

// ------------------------------------------------- máquina de estados

/**
 * Estado del animator: un clip + velocidad. La máquina hace crossfade entre
 * estados en tiempo de muestreo puro: [sample] recibe el tiempo absoluto y
 * resuelve qué transición (si alguna) está activa según el historial de
 * [goTo] registrado con su instante. Determinista para una misma secuencia
 * de goTo/sample.
 */
class AnimatorStateMachine(
    states: Map<String, PoseClip>,
    initial: String,
    private val speeds: Map<String, Double> = emptyMap(),
) {
    private val states: Map<String, PoseClip> = states.toMap()

    init {
        require(initial in this.states) { "estado inicial inexistente: $initial" }
        require(this.states.isNotEmpty()) { "máquina sin estados" }
    }

    var current: String = initial
        private set
    private var currentSince: Double = 0.0
    private var previous: String? = null
    private var previousSince: Double = 0.0
    private var transitionStart: Double = 0.0
    private var transitionDuration: Double = 0.0

    /** Cambia de estado en el instante [at] con crossfade de [fade] segundos. */
    fun goTo(
        state: String,
        at: Double,
        fade: Double = 0.25,
    ) {
        require(state in states) { "estado inexistente: $state" }
        require(fade >= 0) { "fade negativo: $fade" }
        if (state == current && previous == null) return
        previous = current
        previousSince = currentSince
        current = state
        currentSince = at
        transitionStart = at
        transitionDuration = fade
    }

    fun isTransitioning(t: Double): Boolean = previous != null && transitionDuration > 0 && t < transitionStart + transitionDuration

    private fun sampleState(
        state: String,
        since: Double,
        t: Double,
    ): Pose {
        val speed = speeds[state] ?: 1.0
        return states.getValue(state).sample((t - since) * speed)
    }

    fun sample(t: Double): Pose {
        val cur = sampleState(current, currentSince, t)
        val prev = previous ?: return cur
        if (transitionDuration <= 0 || t >= transitionStart + transitionDuration) {
            return cur
        }
        if (t <= transitionStart) return sampleState(prev, previousSince, t)
        val f = smoothstep((t - transitionStart) / transitionDuration)
        return blendPose(sampleState(prev, previousSince, t), cur, f)
    }
}
