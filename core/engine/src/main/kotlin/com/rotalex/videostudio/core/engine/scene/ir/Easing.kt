package com.rotalex.videostudio.core.engine.scene.ir

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Curvas de easing: funciones puras t∈[0,1] -> progreso.
 *
 * Contrato: `apply(0)=0`, `apply(1)=1` (salvo [Steps] con jump-start, que
 * documenta su excepción), deterministas, sin estado. Cada easing tiene
 * nombre canónico para serialización/hash; las lambdas arbitrarias NO son
 * serializables y por eso no existen en el IR: solo curvas nombradas o
 * bézier cúbica con puntos de control explícitos.
 */
sealed interface Easing {
    fun apply(t: Double): Double

    val canonicalName: String

    /** Derivada numérica (diferencias centrales); útil para velocidad/blur. */
    fun derivative(t: Double): Double {
        val h = 1e-6
        val t0 = (t - h).coerceAtLeast(0.0)
        val t1 = (t + h).coerceAtMost(1.0)
        if (t1 == t0) return 0.0
        return (apply(t1) - apply(t0)) / (t1 - t0)
    }

    /** ¿Monótona no decreciente en [0,1]? Muestreo denso determinista. */
    fun isMonotonic(samples: Int = 256): Boolean {
        var prev = apply(0.0)
        for (i in 1..samples) {
            val v = apply(i.toDouble() / samples)
            if (v < prev - 1e-9) return false
            prev = v
        }
        return true
    }

    data object Linear : Easing {
        override fun apply(t: Double): Double = t.coerceIn(0.0, 1.0)

        override val canonicalName: String = "linear"
    }

    /** Mantiene el valor inicial hasta el final del segmento (keyframe duro). */
    data object Hold : Easing {
        override fun apply(t: Double): Double = if (t >= 1.0) 1.0 else 0.0

        override val canonicalName: String = "hold"
    }

    data object SmoothStep : Easing {
        override fun apply(t: Double): Double {
            val x = t.coerceIn(0.0, 1.0)
            return x * x * (3.0 - 2.0 * x)
        }

        override val canonicalName: String = "smoothstep"
    }

    data object SmootherStep : Easing {
        override fun apply(t: Double): Double {
            val x = t.coerceIn(0.0, 1.0)
            return x * x * x * (x * (x * 6.0 - 15.0) + 10.0)
        }

        override val canonicalName: String = "smootherstep"
    }

    enum class Family { SINE, QUAD, CUBIC, QUART, QUINT, EXPO, CIRC, BACK, ELASTIC, BOUNCE }

    enum class Direction { IN, OUT, IN_OUT }

    /** Familia estándar (easings.net) con dirección; [overshoot] solo BACK. */
    data class Standard(
        val family: Family,
        val direction: Direction,
        val overshoot: Double = 1.70158,
    ) : Easing {
        override val canonicalName: String =
            "ease-${direction.name.lowercase().replace('_', '-')}-${family.name.lowercase()}" +
                if (family == Family.BACK && overshoot != 1.70158) "(${Value.fmt(overshoot)})" else ""

        override fun apply(t: Double): Double {
            val x = t.coerceIn(0.0, 1.0)
            if (x == 0.0 || x == 1.0) return x
            return when (direction) {
                Direction.IN -> easeIn(x)
                Direction.OUT -> 1.0 - easeIn(1.0 - x)
                Direction.IN_OUT ->
                    if (x < 0.5) {
                        easeIn(2.0 * x) / 2.0
                    } else {
                        1.0 - easeIn(2.0 - 2.0 * x) / 2.0
                    }
            }
        }

        private fun easeIn(x: Double): Double =
            when (family) {
                Family.SINE -> 1.0 - cos(x * PI / 2.0)
                Family.QUAD -> x * x
                Family.CUBIC -> x * x * x
                Family.QUART -> x * x * x * x
                Family.QUINT -> x * x * x * x * x
                Family.EXPO -> 2.0.pow(10.0 * x - 10.0)
                Family.CIRC -> 1.0 - sqrt(1.0 - x * x)
                Family.BACK -> (overshoot + 1.0) * x * x * x - overshoot * x * x
                Family.ELASTIC -> {
                    val c4 = 2.0 * PI / 3.0
                    -(2.0.pow(10.0 * x - 10.0)) * sin((x * 10.0 - 10.75) * c4)
                }
                Family.BOUNCE -> 1.0 - bounceOut(1.0 - x)
            }

        private fun bounceOut(x: Double): Double {
            val n1 = 7.5625
            val d1 = 2.75
            return when {
                x < 1.0 / d1 -> n1 * x * x
                x < 2.0 / d1 -> n1 * (x - 1.5 / d1).let { it * it } + 0.75
                x < 2.5 / d1 -> n1 * (x - 2.25 / d1).let { it * it } + 0.9375
                else -> n1 * (x - 2.625 / d1).let { it * it } + 0.984375
            }
        }
    }

    /**
     * Bézier cúbica CSS: puntos de control (x1,y1),(x2,y2), extremos (0,0),(1,1).
     * Inversión x(u)=t por Newton con fallback a bisección (determinista,
     * tolerancia fija: mismo resultado en toda JVM IEEE-754).
     */
    data class CubicBezier(
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
    ) : Easing {
        init {
            require(x1 in 0.0..1.0 && x2 in 0.0..1.0) {
                "cubic-bezier: x1/x2 fuera de [0,1]: $x1,$x2"
            }
        }

        override val canonicalName: String =
            "cubic-bezier(${Value.fmt(x1)},${Value.fmt(y1)},${Value.fmt(x2)},${Value.fmt(y2)})"

        override fun apply(t: Double): Double {
            val x = t.coerceIn(0.0, 1.0)
            if (x == 0.0 || x == 1.0) return x
            return sampleY(solveU(x))
        }

        private fun sampleX(u: Double): Double {
            val v = 1.0 - u
            return 3.0 * v * v * u * x1 + 3.0 * v * u * u * x2 + u * u * u
        }

        private fun sampleY(u: Double): Double {
            val v = 1.0 - u
            return 3.0 * v * v * u * y1 + 3.0 * v * u * u * y2 + u * u * u
        }

        private fun sampleDerivativeX(u: Double): Double {
            val v = 1.0 - u
            return 3.0 * v * v * x1 + 6.0 * v * u * (x2 - x1) + 3.0 * u * u * (1.0 - x2)
        }

        private fun solveU(x: Double): Double {
            var u = x
            repeat(8) {
                val err = sampleX(u) - x
                if (abs(err) < 1e-9) return u
                val d = sampleDerivativeX(u)
                if (abs(d) < 1e-9) return@repeat
                u -= err / d
                if (u !in 0.0..1.0) return bisect(x)
            }
            if (abs(sampleX(u) - x) < 1e-7) return u
            return bisect(x)
        }

        private fun bisect(x: Double): Double {
            var lo = 0.0
            var hi = 1.0
            var mid = x
            repeat(40) {
                mid = (lo + hi) / 2.0
                val v = sampleX(mid)
                if (abs(v - x) < 1e-10) return mid
                if (v < x) lo = mid else hi = mid
            }
            return mid
        }

        companion object {
            val CSS_EASE = CubicBezier(0.25, 0.1, 0.25, 1.0)
            val CSS_EASE_IN = CubicBezier(0.42, 0.0, 1.0, 1.0)
            val CSS_EASE_OUT = CubicBezier(0.0, 0.0, 0.58, 1.0)
            val CSS_EASE_IN_OUT = CubicBezier(0.42, 0.0, 0.58, 1.0)
        }
    }

    enum class Jump { END, START, NONE, BOTH }

    /** steps() de CSS: cuantiza el progreso en [count] escalones. */
    data class Steps(
        val count: Int,
        val jump: Jump = Jump.END,
    ) : Easing {
        init {
            require(count >= 1) { "steps: count < 1" }
            require(jump != Jump.NONE || count >= 2) { "steps(none) exige count >= 2" }
        }

        override val canonicalName: String =
            "steps($count,${jump.name.lowercase()})"

        override fun apply(t: Double): Double {
            val x = t.coerceIn(0.0, 1.0)
            if (x >= 1.0) return 1.0
            val step = kotlin.math.floor(x * count)
            return when (jump) {
                Jump.END -> step / count
                Jump.START -> ((step + 1.0) / count).coerceAtMost(1.0)
                Jump.NONE -> step / (count - 1)
                Jump.BOTH -> (step + 1.0) / (count + 1)
            }.coerceIn(0.0, 1.0)
        }
    }

    companion object {
        val EASE_IN = Standard(Family.CUBIC, Direction.IN)
        val EASE_OUT = Standard(Family.CUBIC, Direction.OUT)
        val EASE_IN_OUT = Standard(Family.CUBIC, Direction.IN_OUT)

        private val NAMED: Map<String, Easing> =
            buildMap {
                put("linear", Linear)
                put("hold", Hold)
                put("smoothstep", SmoothStep)
                put("smootherstep", SmootherStep)
                for (f in Family.entries) {
                    for (d in Direction.entries) {
                        val e = Standard(f, d)
                        put(e.canonicalName, e)
                    }
                }
            }

        /**
         * Parsea el nombre canónico (inverso exacto de [canonicalName]).
         * Devuelve null si no se reconoce: el caller emite diagnóstico.
         */
        fun parse(name: String): Easing? {
            val s = name.trim().lowercase()
            NAMED[s]?.let { return it }
            BEZIER_REGEX.matchEntire(s)?.let { m ->
                val (a, b, c, d) = m.destructured
                val x1 = a.toDoubleOrNull() ?: return null
                val y1 = b.toDoubleOrNull() ?: return null
                val x2 = c.toDoubleOrNull() ?: return null
                val y2 = d.toDoubleOrNull() ?: return null
                if (x1 !in 0.0..1.0 || x2 !in 0.0..1.0) return null
                return CubicBezier(x1, y1, x2, y2)
            }
            STEPS_REGEX.matchEntire(s)?.let { m ->
                val n = m.groupValues[1].toIntOrNull() ?: return null
                val jump =
                    when (m.groupValues[2]) {
                        "", "end" -> Jump.END
                        "start" -> Jump.START
                        "none" -> Jump.NONE
                        "both" -> Jump.BOTH
                        else -> return null
                    }
                if (n < 1 || (jump == Jump.NONE && n < 2)) return null
                return Steps(n, jump)
            }
            BACK_REGEX.matchEntire(s)?.let { m ->
                val dir =
                    when (m.groupValues[1]) {
                        "in" -> Direction.IN
                        "out" -> Direction.OUT
                        "in-out" -> Direction.IN_OUT
                        else -> return null
                    }
                val over = m.groupValues[2].toDoubleOrNull() ?: return null
                return Standard(Family.BACK, dir, over)
            }
            return null
        }

        private val NUM = """(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)"""
        private val BEZIER_REGEX = Regex("""cubic-bezier\($NUM,$NUM,$NUM,$NUM\)""")
        private val STEPS_REGEX = Regex("""steps\((\d+)(?:,([a-z]+))?\)""")
        private val BACK_REGEX = Regex("""ease-(in-out|in|out)-back\($NUM\)""")
    }
}
