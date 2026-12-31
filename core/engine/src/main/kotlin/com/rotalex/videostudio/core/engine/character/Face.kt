package com.rotalex.videostudio.core.engine.character

import kotlin.math.*

/**
 * Cara: visemas + coarticulación, expresiones, parpadeo, mirada (gaze con
 * sacadas), respiración/idle. Todo funciones puras de t (segundos) con
 * semilla explícita donde hay pseudo-aleatoriedad: reproducible frame a frame.
 */

// --------------------------------------------------------------- visemas

/** Forma de boca paramétrica, todo en 0..1. */
data class MouthShape(
    val open: Double,
    val wide: Double,
    val round: Double,
    val teeth: Double = 0.0,
    val tongue: Double = 0.0,
    val jaw: Double = 0.0,
) {
    fun lerpTo(
        o: MouthShape,
        t: Double,
    ): MouthShape =
        MouthShape(
            lerp(open, o.open, t),
            lerp(wide, o.wide, t),
            lerp(round, o.round, t),
            lerp(teeth, o.teeth, t),
            lerp(tongue, o.tongue, t),
            lerp(jaw, o.jaw, t),
        )

    fun clamped(): MouthShape =
        MouthShape(
            open.coerceIn(0.0, 1.0),
            wide.coerceIn(0.0, 1.0),
            round.coerceIn(0.0, 1.0),
            teeth.coerceIn(0.0, 1.0),
            tongue.coerceIn(0.0, 1.0),
            jaw.coerceIn(0.0, 1.0),
        )
}

/**
 * Visemas (Preston Blair extendido). [dominance]: cuánto impone su forma en
 * la coarticulación — el cierre bilabial MBP domina (los labios DEBEN tocarse
 * en la /m/ aunque las vocales vecinas abran).
 */
enum class Viseme(
    val shape: MouthShape,
    val dominance: Double = 1.0,
) {
    REST(MouthShape(0.05, 0.50, 0.0)),
    MBP(MouthShape(0.0, 0.60, 0.0, jaw = 0.0), dominance = 3.0),
    A(MouthShape(0.90, 0.70, 0.10, jaw = 0.9)),
    E(MouthShape(0.40, 0.95, 0.0, teeth = 0.6, jaw = 0.4)),
    I(MouthShape(0.25, 1.0, 0.0, teeth = 0.8, jaw = 0.25)),
    O(MouthShape(0.60, 0.35, 0.90, jaw = 0.6)),
    U(MouthShape(0.30, 0.20, 1.0, jaw = 0.3)),
    FV(MouthShape(0.15, 0.80, 0.0, teeth = 1.0), dominance = 2.0),
    L(MouthShape(0.35, 0.60, 0.0, tongue = 1.0, jaw = 0.35)),
    TDN(MouthShape(0.30, 0.65, 0.0, tongue = 0.7, teeth = 0.4), dominance = 1.4),
    KG(MouthShape(0.40, 0.55, 0.10, jaw = 0.4)),
    SZ(MouthShape(0.18, 0.90, 0.0, teeth = 0.9), dominance = 1.6),
    CH_SH(MouthShape(0.30, 0.40, 0.60)),
    R(MouthShape(0.40, 0.45, 0.50, tongue = 0.5)),
    WQ(MouthShape(0.25, 0.25, 0.95), dominance = 1.8),
}

/** Fonema (español, notación simple) -> visema. Desconocido = REST. */
fun visemeForPhoneme(ph: String): Viseme =
    when (ph.lowercase()) {
        "p", "b", "m", "mbp" -> Viseme.MBP
        "f", "v" -> Viseme.FV
        "a" -> Viseme.A
        "e" -> Viseme.E
        "i", "y" -> Viseme.I
        "o" -> Viseme.O
        "u", "w" -> Viseme.WQ
        "l" -> Viseme.L
        "t", "d", "n", "ñ" -> Viseme.TDN
        "k", "g", "j", "x" -> Viseme.KG
        "s", "z", "c" -> Viseme.SZ
        "ch", "sh", "ll" -> Viseme.CH_SH
        "r", "rr" -> Viseme.R
        else -> Viseme.REST
    }

data class VisemeEvent(
    val time: Double,
    val viseme: Viseme,
    val weight: Double = 1.0,
)

/**
 * Coarticulación Cohen–Massaro simplificada: cada visema aporta con ventana
 * gaussiana asimétrica (anticipación [sigmaLead] antes de su instante,
 * arrastre [sigmaLag] después) escalada por su dominancia. Fuera del alcance
 * de todo evento devuelve REST (no una boca congelada en el último visema).
 */
class VisemeTrack(
    events: List<VisemeEvent>,
) {
    val events: List<VisemeEvent> = events.sortedBy { it.time }

    fun mouthAt(
        t: Double,
        sigmaLead: Double = 0.07,
        sigmaLag: Double = 0.05,
    ): MouthShape {
        require(sigmaLead > 0 && sigmaLag > 0) { "sigma debe ser positivo" }
        var sum = 0.0
        var acc = MouthShape(0.0, 0.0, 0.0)
        var maxW = 0.0
        for (e in events) {
            val dt = t - e.time
            val sigma = if (dt < 0) sigmaLead else sigmaLag
            val g = exp(-(dt * dt) / (2 * sigma * sigma)) * e.viseme.dominance * e.weight
            if (g < 1e-9) continue
            maxW = max(maxW, g)
            sum += g
            val s = e.viseme.shape
            acc =
                MouthShape(
                    acc.open + s.open * g,
                    acc.wide + s.wide * g,
                    acc.round + s.round * g,
                    acc.teeth + s.teeth * g,
                    acc.tongue + s.tongue * g,
                    acc.jaw + s.jaw * g,
                )
        }
        if (sum == 0.0 || maxW < 0.02) return Viseme.REST.shape
        // Mezcla hacia REST cuando la influencia total es débil (bordes del habla).
        val strength = (maxW / 0.35).coerceIn(0.0, 1.0)
        val blended =
            MouthShape(
                acc.open / sum,
                acc.wide / sum,
                acc.round / sum,
                acc.teeth / sum,
                acc.tongue / sum,
                acc.jaw / sum,
            )
        return Viseme.REST.shape
            .lerpTo(blended, strength)
            .clamped()
    }

    companion object {
        fun fromPhonemes(timed: List<Pair<Double, String>>): VisemeTrack =
            VisemeTrack(timed.map { (t, ph) -> VisemeEvent(t, visemeForPhoneme(ph)) })
    }
}

// ------------------------------------------------------------ expresiones

/** Parámetros de expresión, 0..1 salvo mouthSmile/headTilt (-1..1 / radianes). */
data class ExpressionParams(
    val browRaise: Double = 0.0,
    val browFurrow: Double = 0.0,
    val cheekRaise: Double = 0.0,
    val eyeOpen: Double = 1.0,
    val mouthSmile: Double = 0.0,
    val noseWrinkle: Double = 0.0,
    val headTilt: Double = 0.0,
) {
    fun lerpTo(
        o: ExpressionParams,
        t: Double,
    ): ExpressionParams =
        ExpressionParams(
            lerp(browRaise, o.browRaise, t),
            lerp(browFurrow, o.browFurrow, t),
            lerp(cheekRaise, o.cheekRaise, t),
            lerp(eyeOpen, o.eyeOpen, t),
            lerp(mouthSmile, o.mouthSmile, t),
            lerp(noseWrinkle, o.noseWrinkle, t),
            lerpAngle(headTilt, o.headTilt, t),
        )
}

enum class Expression(
    val params: ExpressionParams,
) {
    NEUTRAL(ExpressionParams()),
    HAPPY(ExpressionParams(browRaise = 0.2, cheekRaise = 0.8, eyeOpen = 0.75, mouthSmile = 0.9, headTilt = 0.06)),
    SAD(ExpressionParams(browRaise = 0.5, browFurrow = 0.4, eyeOpen = 0.7, mouthSmile = -0.7, headTilt = -0.08)),
    ANGRY(ExpressionParams(browFurrow = 1.0, eyeOpen = 0.65, mouthSmile = -0.5, noseWrinkle = 0.4)),
    SURPRISED(ExpressionParams(browRaise = 1.0, eyeOpen = 1.0, mouthSmile = 0.1)),
    FEAR(ExpressionParams(browRaise = 0.8, browFurrow = 0.6, eyeOpen = 1.0, mouthSmile = -0.3)),
    DISGUST(ExpressionParams(browFurrow = 0.5, cheekRaise = 0.4, eyeOpen = 0.6, mouthSmile = -0.6, noseWrinkle = 1.0)),
    THINKING(ExpressionParams(browFurrow = 0.35, eyeOpen = 0.8, mouthSmile = -0.1, headTilt = 0.14)),
}

/** Mezcla ponderada de expresiones (pesos se normalizan; suma 0 = NEUTRAL). */
fun blendExpressions(weighted: List<Pair<Expression, Double>>): ExpressionParams {
    val total = weighted.sumOf { it.second.coerceAtLeast(0.0) }
    if (total == 0.0) return Expression.NEUTRAL.params
    var acc = ExpressionParams(eyeOpen = 0.0)
    for ((e, wRaw) in weighted) {
        val w = wRaw.coerceAtLeast(0.0) / total
        val p = e.params
        acc =
            ExpressionParams(
                acc.browRaise + p.browRaise * w,
                acc.browFurrow + p.browFurrow * w,
                acc.cheekRaise + p.cheekRaise * w,
                acc.eyeOpen + p.eyeOpen * w,
                acc.mouthSmile + p.mouthSmile * w,
                acc.noseWrinkle + p.noseWrinkle * w,
                acc.headTilt + p.headTilt * w,
            )
    }
    return acc
}

data class ExpressionKey(
    val time: Double,
    val expression: Expression,
    val easing: Easing = Easing.SMOOTH,
)

/** Pista de expresiones con crossfade entre claves; fuera de rango sostiene extremos. */
class ExpressionTrack(
    keys: List<ExpressionKey>,
) {
    private val keys = keys.sortedBy { it.time }

    init {
        require(this.keys.isNotEmpty()) { "pista de expresiones vacía" }
    }

    fun at(t: Double): ExpressionParams {
        if (keys.size == 1 || t <= keys.first().time) return keys.first().expression.params
        if (t >= keys.last().time) return keys.last().expression.params
        val i = keys.indexOfLast { it.time <= t }
        val a = keys[i]
        val b = keys[i + 1]
        val f = b.easing.apply((t - a.time) / (b.time - a.time))
        return a.expression.params.lerpTo(b.expression.params, f)
    }
}

// ------------------------------------------------- parpadeo / gaze / idle

/** Hash determinista [0,1) para pseudo-aleatoriedad reproducible. */
fun hash01(
    seed: Long,
    index: Long,
): Double {
    var h = seed * -7046029254386353131L + index * -4658895280553007687L
    h = h xor (h ushr 33)
    h *= -49064778989728563L
    h = h xor (h ushr 33)
    return (h ushr 11).toDouble() / (1L shl 53).toDouble()
}

data class BlinkConfig(
    val minInterval: Double = 2.2,
    val maxInterval: Double = 5.5,
    val duration: Double = 0.16,
    val doubleBlinkChance: Double = 0.12,
    val seed: Long = 42L,
) {
    init {
        require(minInterval > 0 && maxInterval >= minInterval) { "intervalo de parpadeo inválido" }
        require(duration in 0.05..0.6) { "duración de parpadeo irreal: $duration" }
    }
}

/**
 * Apertura del ojo por parpadeo en t: 1 abierto, 0 cerrado.
 * Horario pseudo-aleatorio pero puro: el parpadeo n empieza tras sumar
 * intervalos hasheados, así sample(t) no depende de frames anteriores.
 * Cierre rápido (40% del ciclo) y apertura más lenta, como el real.
 */
fun blinkOpenAt(
    t: Double,
    cfg: BlinkConfig = BlinkConfig(),
): Double {
    if (t < 0) return 1.0
    var start = 0.0
    var n = 0L
    while (true) {
        val interval =
            cfg.minInterval +
                hash01(cfg.seed, n) * (cfg.maxInterval - cfg.minInterval)
        val blinkStart = start + interval
        // Parpadeo principal y posible doble (0.28 s después).
        for (offset in listOf(0.0, 0.28)) {
            if (offset > 0 && hash01(cfg.seed, 10_000 + n) >= cfg.doubleBlinkChance) continue
            val local = t - (blinkStart + offset)
            if (local in 0.0..cfg.duration) {
                val f = local / cfg.duration
                return if (f < 0.4) {
                    1.0 - smoothstep(f / 0.4)
                } else {
                    smoothstep((f - 0.4) / 0.6)
                }
            }
        }
        if (blinkStart > t) return 1.0
        start = blinkStart
        n++
        if (n > 1_000_000) return 1.0 // t absurdo: no colgar
    }
}

data class GazeTarget(
    val time: Double,
    val yaw: Double,
    val pitch: Double,
)

/**
 * Mirada: sacadas rápidas (90 ms) entre fijaciones, micro-temblor determinista
 * y límites anatómicos. Devuelve (yaw, pitch) en radianes.
 */
class GazeTrack(
    targets: List<GazeTarget>,
    val maxYaw: Double = 0.65,
    val maxPitch: Double = 0.45,
    val saccadeTime: Double = 0.09,
    val jitter: Double = 0.004,
    val seed: Long = 7L,
) {
    private val targets = targets.sortedBy { it.time }

    init {
        require(this.targets.isNotEmpty()) { "gaze sin targets" }
    }

    private fun clampGaze(
        yaw: Double,
        pitch: Double,
    ): Pair<Double, Double> = yaw.coerceIn(-maxYaw, maxYaw) to pitch.coerceIn(-maxPitch, maxPitch)

    fun at(t: Double): Pair<Double, Double> {
        val idx = targets.indexOfLast { it.time <= t }
        val (yaw, pitch) =
            when {
                idx < 0 -> targets.first().yaw to targets.first().pitch
                idx == 0 -> targets[0].yaw to targets[0].pitch
                else -> {
                    val prev = targets[idx - 1]
                    val cur = targets[idx]
                    val f = ((t - cur.time) / saccadeTime).coerceIn(0.0, 1.0)
                    val e = smoothstep(f)
                    lerp(prev.yaw, cur.yaw, e) to lerp(prev.pitch, cur.pitch, e)
                }
            }
        val jx = (hash01(seed, (t * 24).toLong()) - 0.5) * 2 * jitter
        val jy = (hash01(seed + 1, (t * 24).toLong()) - 0.5) * 2 * jitter
        return clampGaze(yaw + jx, pitch + jy)
    }

    /**
     * La cabeza sigue a la mirada con fracción [follow] y retardo [lag]
     * (muestreando el pasado: puro, sin integrador con estado).
     */
    fun headAt(
        t: Double,
        follow: Double = 0.45,
        lag: Double = 0.12,
    ): Pair<Double, Double> {
        val (yaw, pitch) = at(max(0.0, t - lag))
        return yaw * follow.coerceIn(0.0, 1.0) to pitch * follow.coerceIn(0.0, 1.0)
    }
}

data class IdleMotion(
    /** Escala de pecho 1±depth. */
    val chestScale: Double,
    val shoulderLift: Double,
    val headBob: Double,
    val swayX: Double,
    val swayAngle: Double,
)

/**
 * Respiración + idle: inhalación más corta que la exhalación (40/60),
 * balanceo lento desfasado. Puro en t.
 */
fun idleAt(
    t: Double,
    breathsPerMinute: Double = 13.0,
    depth: Double = 0.02,
    phase: Double = 0.0,
): IdleMotion {
    require(breathsPerMinute > 0) { "ritmo respiratorio debe ser positivo" }
    val cycle = ((t * breathsPerMinute / 60.0 + phase) % 1.0 + 1.0) % 1.0
    val breath =
        if (cycle < 0.4) {
            smoothstep(cycle / 0.4)
        } else {
            1.0 - smoothstep((cycle - 0.4) / 0.6)
        }
    val sway = sin(2 * PI * t / 7.3 + phase * 2 * PI)
    return IdleMotion(
        chestScale = 1.0 + depth * breath,
        shoulderLift = depth * 0.6 * breath,
        headBob = depth * 0.35 * breath,
        swayX = 0.01 * sway,
        swayAngle = 0.008 * sin(2 * PI * t / 9.1 + 1.3),
    )
}
