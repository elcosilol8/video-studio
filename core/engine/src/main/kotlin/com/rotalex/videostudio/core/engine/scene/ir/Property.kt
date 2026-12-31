package com.rotalex.videostudio.core.engine.scene.ir

import kotlin.math.abs
import kotlin.math.floor

/**
 * Property<T> animable: la unidad de animación del IR.
 *
 * Una propiedad es una función pura frame -> valor, de una de tres formas:
 *  - [Constant]: valor fijo.
 *  - [Keyframed]: keyframes ordenados con easing por segmento y modo de
 *    extrapolación fuera del rango.
 *  - [ExpressionDriven]: expresión escalar (ver Expression.kt) evaluada con
 *    variables de contexto (frame, time, vars de la escena). Solo escalar.
 *
 * Pureza: evaluar dos veces el mismo frame da el mismo valor, sin estado
 * mutable observable. Eso habilita caché CAS por (hash, frame) y seek O(log n).
 */

enum class Extrapolation {
    /** Fuera del rango devuelve el keyframe extremo. */
    CLAMP,

    /** Repite el rango [first,last] en bucle. */
    LOOP,

    /** Va y vuelve (espejo) fuera del rango. */
    PING_PONG,

    /** Extiende la pendiente del segmento extremo (solo interpolables). */
    LINEAR,
}

enum class Interpolation {
    /** Interpola con el easing del keyframe de inicio del segmento. */
    EASED,

    /** Sin interpolación: vale el keyframe de inicio hasta el siguiente. */
    HOLD,
}

/**
 * Keyframe: en [frame] vale [value]; [easingToNext] gobierna el segmento
 * que empieza aquí. El easing del último keyframe se ignora al evaluar
 * (pero forma parte del hash: cambiarlo invalida caché, conservador).
 */
data class Keyframe<T>(
    val frame: Frame,
    val value: T,
    val easingToNext: Easing = Easing.Linear,
    val interpolation: Interpolation = Interpolation.EASED,
)

sealed interface Property<T> {
    fun at(frame: Frame): T

    fun canonical(): String

    /** ¿El valor depende del frame? (constante -> no invalida por frame) */
    val isAnimated: Boolean

    /** Rango de frames con keyframes; null si constante/expresión. */
    val keyframeRange: FrameRange? get() = null

    data class Constant<T>(
        val value: T,
        private val canon: (T) -> String,
    ) : Property<T> {
        override fun at(frame: Frame): T = value

        override fun canonical(): String = "const(${canon(value)})"

        override val isAnimated: Boolean = false
    }

    class Keyframed<T>(
        rawKeyframes: List<Keyframe<T>>,
        val extrapolation: Extrapolation = Extrapolation.CLAMP,
        private val lerp: (T, T, Double) -> T,
        private val canon: (T) -> String,
    ) : Property<T> {
        /** Keyframes ordenados por frame, sin duplicados (validado). */
        val keyframes: List<Keyframe<T>>

        init {
            require(rawKeyframes.isNotEmpty()) { "Property sin keyframes" }
            val sorted = rawKeyframes.sortedBy { it.frame }
            for (i in 1 until sorted.size) {
                require(sorted[i].frame > sorted[i - 1].frame) {
                    "keyframes duplicados en ${sorted[i].frame}"
                }
            }
            this.keyframes = sorted
        }

        override val isAnimated: Boolean = keyframes.size > 1
        override val keyframeRange: FrameRange =
            FrameRange(keyframes.first().frame, keyframes.last().frame + 1)

        override fun at(frame: Frame): T {
            if (keyframes.size == 1) return keyframes[0].value
            val f = remap(frame)
            val first = keyframes.first()
            val last = keyframes.last()
            if (f <= first.frame) {
                if (extrapolation == Extrapolation.LINEAR && f < first.frame) {
                    return extrapolateLinear(keyframes[0], keyframes[1], f)
                }
                return first.value
            }
            if (f >= last.frame) {
                if (extrapolation == Extrapolation.LINEAR && f > last.frame) {
                    return extrapolateLinear(keyframes[keyframes.size - 2], last, f)
                }
                return last.value
            }
            val i = segmentIndex(f)
            val k0 = keyframes[i]
            val k1 = keyframes[i + 1]
            if (k0.interpolation == Interpolation.HOLD) return k0.value
            val span = (k1.frame - k0.frame).toDouble()
            val t = (f - k0.frame).toDouble() / span
            val eased = k0.easingToNext.apply(t)
            return lerp(k0.value, k1.value, eased)
        }

        /** Índice del segmento [i, i+1] que contiene a [f] (búsqueda binaria). */
        private fun segmentIndex(f: Frame): Int {
            var lo = 0
            var hi = keyframes.size - 1
            // Invariante: keyframes[lo].frame <= f < keyframes[hi].frame... salvo bordes.
            while (hi - lo > 1) {
                val mid = (lo + hi) ushr 1
                if (keyframes[mid].frame <= f) lo = mid else hi = mid
            }
            return lo
        }

        private fun extrapolateLinear(
            k0: Keyframe<T>,
            k1: Keyframe<T>,
            f: Frame,
        ): T {
            val span = (k1.frame - k0.frame).toDouble()
            if (span == 0.0) return k0.value
            val t = (f - k0.frame).toDouble() / span
            return lerp(k0.value, k1.value, t)
        }

        /** Aplica LOOP/PING_PONG mapeando el frame dentro de [first,last]. */
        private fun remap(frame: Frame): Frame {
            val first = keyframes.first().frame.index
            val last = keyframes.last().frame.index
            val span = last - first
            if (span <= 0) return frame
            return when (extrapolation) {
                Extrapolation.CLAMP, Extrapolation.LINEAR -> frame
                Extrapolation.LOOP ->
                    // Período = span: el frame `last` equivale a `first`.
                    Frame(first + Math.floorMod(frame.index - first, span))
                Extrapolation.PING_PONG -> {
                    if (frame.index in first..last) {
                        frame
                    } else {
                        val cycle = 2 * span
                        val m = Math.floorMod(frame.index - first, cycle)
                        Frame(first + if (m <= span) m else cycle - m)
                    }
                }
            }
        }

        override fun canonical(): String =
            buildString {
                append("keys[")
                append(extrapolation.name.lowercase())
                append("](")
                keyframes.joinTo(this, ";") { k ->
                    "${k.frame.index}=${canon(k.value)}~${k.easingToNext.canonicalName}" +
                        if (k.interpolation == Interpolation.HOLD) "!hold" else ""
                }
                append(")")
            }

        override fun equals(other: Any?): Boolean =
            other is Keyframed<*> &&
                keyframes == other.keyframes &&
                extrapolation == other.extrapolation

        override fun hashCode(): Int = 31 * keyframes.hashCode() + extrapolation.hashCode()

        override fun toString(): String = canonical()
    }

    /** Propiedad escalar gobernada por expresión; ver [Expr]. */
    class ExpressionDriven(
        val expr: Expr,
        val context: () -> ExprEnv = { ExprEnv.EMPTY },
    ) : Property<Double> {
        override fun at(frame: Frame): Double = expr.eval(context().withFrame(frame))

        override fun canonical(): String = "expr(${expr.canonical()})"

        override val isAnimated: Boolean = expr.dependsOnFrameOrTime

        override fun toString(): String = canonical()
    }

    /** Propiedad derivada de otras (combine/map/shift/scale): pura por construcción. */
    class Derived<T>(
        private val fn: (Frame) -> T,
        private val canon: String,
        override val isAnimated: Boolean,
        override val keyframeRange: FrameRange? = null,
    ) : Property<T> {
        override fun at(frame: Frame): T = fn(frame)

        override fun canonical(): String = canon

        override fun toString(): String = canon
    }

    companion object {
        fun <T> constant(
            value: T,
            canon: (T) -> String,
        ): Property<T> = Constant(value, canon)

        fun scalarConstant(x: Double): Property<Double> = Constant(x) { Value.fmt(it) }

        fun vec2Constant(v: Value.Vec2): Property<Value.Vec2> = Constant(v) { it.canonical() }

        fun colorConstant(c: Value.Color): Property<Value.Color> = Constant(c) { it.canonical() }

        fun textConstant(s: String): Property<String> = Constant(s) { "txt(${it.length}:${Value.escape(it)})" }

        fun boolConstant(b: Boolean): Property<Boolean> = Constant(b) { "b($it)" }

        fun scalarKeys(
            keys: List<Keyframe<Double>>,
            extrapolation: Extrapolation = Extrapolation.CLAMP,
        ): Property<Double> = Keyframed(keys, extrapolation, { a, b, t -> a + (b - a) * t }) { Value.fmt(it) }

        fun vec2Keys(
            keys: List<Keyframe<Value.Vec2>>,
            extrapolation: Extrapolation = Extrapolation.CLAMP,
        ): Property<Value.Vec2> =
            Keyframed(
                keys,
                extrapolation,
                { a, b, t -> Value.Vec2(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t) },
            ) { it.canonical() }

        fun colorKeys(
            keys: List<Keyframe<Value.Color>>,
            extrapolation: Extrapolation = Extrapolation.CLAMP,
        ): Property<Value.Color> =
            Keyframed(
                keys,
                extrapolation,
                { a, b, t ->
                    Value.Color(
                        a.r + (b.r - a.r) * t,
                        a.g + (b.g - a.g) * t,
                        a.b + (b.b - a.b) * t,
                        a.a + (b.a - a.a) * t,
                    )
                },
            ) { it.canonical() }

        fun transformKeys(
            keys: List<Keyframe<Value.Transform>>,
            extrapolation: Extrapolation = Extrapolation.CLAMP,
        ): Property<Value.Transform> =
            Keyframed(
                keys,
                extrapolation,
                { a, b, t ->
                    Value.Transform(
                        a.a + (b.a - a.a) * t,
                        a.b + (b.b - a.b) * t,
                        a.c + (b.c - a.c) * t,
                        a.d + (b.d - a.d) * t,
                        a.tx + (b.tx - a.tx) * t,
                        a.ty + (b.ty - a.ty) * t,
                    )
                },
            ) { it.canonical() }

        /** Texto: solo hold (no hay interpolación de strings). */
        fun textKeys(keys: List<Keyframe<String>>): Property<String> =
            Keyframed(
                keys.map { it.copy(interpolation = Interpolation.HOLD) },
                Extrapolation.CLAMP,
                { a, _, _ -> a },
            ) { "txt(${it.length}:${Value.escape(it)})" }

        fun boolKeys(keys: List<Keyframe<Boolean>>): Property<Boolean> =
            Keyframed(
                keys.map { it.copy(interpolation = Interpolation.HOLD) },
                Extrapolation.CLAMP,
                { a, _, _ -> a },
            ) { "b($it)" }

        /**
         * Property genérica sobre [Value] usando [lerpValue]; falla si el
         * tipo no interpola y el segmento no es HOLD.
         */
        fun valueKeys(
            keys: List<Keyframe<Value>>,
            extrapolation: Extrapolation = Extrapolation.CLAMP,
        ): Property<Value> {
            val types = keys.map { it.value.type }.toSet()
            require(types.size == 1) { "keyframes de tipos mezclados: $types" }
            return Keyframed(keys, extrapolation, { a, b, t ->
                lerpValue(a, b, t)
                    ?: throw IllegalStateException("tipo no interpolable: ${a.type}")
            }) { it.canonical() }
        }

        fun expression(
            source: String,
            context: () -> ExprEnv = { ExprEnv.EMPTY },
        ): Property<Double> = ExpressionDriven(ExprParser.parse(source), context)
    }
}

/** Azúcar: `0 to 0.0, 30 to 1.0` -> keyframes escalares con easing dado. */
fun scalarProperty(
    vararg keys: Pair<Int, Double>,
    easing: Easing = Easing.Linear,
    extrapolation: Extrapolation = Extrapolation.CLAMP,
): Property<Double> =
    Property.scalarKeys(
        keys.map { Keyframe(Frame(it.first), it.second, easing) },
        extrapolation,
    )

/** Builder DSL de keyframes escalares con easing por segmento. */
class ScalarKeysBuilder {
    private val keys = mutableListOf<Keyframe<Double>>()
    var extrapolation: Extrapolation = Extrapolation.CLAMP

    fun key(
        frame: Int,
        value: Double,
        easingToNext: Easing = Easing.Linear,
    ) {
        keys += Keyframe(Frame(frame), value, easingToNext)
    }

    fun hold(
        frame: Int,
        value: Double,
    ) {
        keys += Keyframe(Frame(frame), value, Easing.Hold, Interpolation.HOLD)
    }

    /** Rampa lineal entre dos frames muestreada cada [step] frames (bake). */
    fun ramp(
        fromFrame: Int,
        toFrame: Int,
        from: Double,
        to: Double,
        step: Int = 1,
    ) {
        require(step >= 1 && toFrame > fromFrame) { "rampa inválida" }
        var f = fromFrame
        while (f < toFrame) {
            val t = (f - fromFrame).toDouble() / (toFrame - fromFrame)
            key(f, from + (to - from) * t)
            f += step
        }
        key(toFrame, to)
    }

    fun build(): Property<Double> = Property.scalarKeys(keys.toList(), extrapolation)
}

fun scalarKeys(block: ScalarKeysBuilder.() -> Unit): Property<Double> = ScalarKeysBuilder().apply(block).build()

/** Muestrea una propiedad escalar en un rango (bake a lista, para tests/CSV). */
fun Property<Double>.sample(range: FrameRange): List<Double> = range.frames().map { at(it) }.toList()

/** Derivada por frame (velocidad) de una propiedad escalar, diferencias centrales. */
fun Property<Double>.velocityAt(frame: Frame): Double = (at(frame + 1) - at(frame - 1)) / 2.0

/** ¿La propiedad escalar es monótona no decreciente en el rango? */
fun Property<Double>.isMonotonicIn(range: FrameRange): Boolean {
    var prev = Double.NEGATIVE_INFINITY
    for (f in range.frames()) {
        val v = at(f)
        if (v < prev - 1e-12) return false
        prev = v
    }
    return true
}

/** Combina dos propiedades escalares punto a punto (sin materializar). */
fun Property<Double>.combine(
    other: Property<Double>,
    op: (Double, Double) -> Double,
): Property<Double> {
    val self = this
    return Property.Derived(
        { f -> op(self.at(f), other.at(f)) },
        "combine(${self.canonical()},${other.canonical()})",
        self.isAnimated || other.isAnimated,
    )
}

fun Property<Double>.mapScalar(
    f: (Double) -> Double,
    name: String,
): Property<Double> {
    val self = this
    return Property.Derived(
        { fr -> f(self.at(fr)) },
        "$name(${self.canonical()})",
        self.isAnimated,
    )
}

fun Property<Double>.clamped(
    min: Double,
    max: Double,
): Property<Double> = mapScalar({ it.coerceIn(min, max) }, "clamp[${Value.fmt(min)},${Value.fmt(max)}]")

/** Desplaza una propiedad en el tiempo (time remap / offset de precomp). */
fun <T> Property<T>.shifted(frames: Int): Property<T> {
    if (frames == 0) return this
    val self = this
    return Property.Derived(
        { f -> self.at(f - frames) },
        "shift($frames,${self.canonical()})",
        self.isAnimated,
        self.keyframeRange?.shift(frames),
    )
}

/** Reescala el tiempo: at(f) = base(f * factor) con redondeo al frame cercano. */
fun <T> Property<T>.timeScaled(factor: Double): Property<T> {
    require(factor > 0.0 && factor.isFinite()) { "factor de tiempo inválido: $factor" }
    val self = this
    return Property.Derived(
        { f -> self.at(Frame(floor(f.index * factor + 0.5).toInt())) },
        "tscale(${Value.fmt(factor)},${self.canonical()})",
        self.isAnimated,
    )
}

/** Igualdad aproximada de muestreo entre dos propiedades escalares. */
fun Property<Double>.approxEquals(
    other: Property<Double>,
    range: FrameRange,
    eps: Double = 1e-9,
): Boolean = range.frames().all { abs(at(it) - other.at(it)) <= eps }
