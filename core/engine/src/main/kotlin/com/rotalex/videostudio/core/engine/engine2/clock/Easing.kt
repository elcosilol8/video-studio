package com.rotalex.videostudio.core.engine.engine2.clock

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Easing and interpolation math for seek(t) motion.
 *
 * Every function is pure and defined on t in [0,1] with exact endpoints
 * (f(0)=0, f(1)=1 within floating error), so a scene evaluated at a frame
 * is identical regardless of playback history — the determinism contract.
 */

fun interface Easing {
    fun apply(t: Double): Double
}

object Easings {
    private fun clampT(t: Double): Double = t.coerceIn(0.0, 1.0)

    val LINEAR = Easing { clampT(it) }
    val EASE_IN_QUAD =
        Easing {
            val t = clampT(it)
            t * t
        }
    val EASE_OUT_QUAD =
        Easing {
            val t = clampT(it)
            1 - (1 - t) * (1 - t)
        }
    val EASE_IN_OUT_QUAD =
        Easing {
            val t = clampT(it)
            if (t < 0.5) 2 * t * t else 1 - (-2 * t + 2).pow(2) / 2
        }
    val EASE_IN_CUBIC =
        Easing {
            val t = clampT(it)
            t * t * t
        }
    val EASE_OUT_CUBIC =
        Easing {
            val t = clampT(it)
            1 - (1 - t).pow(3)
        }
    val EASE_IN_OUT_CUBIC =
        Easing {
            val t = clampT(it)
            if (t < 0.5) 4 * t * t * t else 1 - (-2 * t + 2).pow(3) / 2
        }
    val EASE_IN_QUART =
        Easing {
            val t = clampT(it)
            t.pow(4)
        }
    val EASE_OUT_QUART =
        Easing {
            val t = clampT(it)
            1 - (1 - t).pow(4)
        }
    val EASE_IN_OUT_QUART =
        Easing {
            val t = clampT(it)
            if (t < 0.5) 8 * t.pow(4) else 1 - (-2 * t + 2).pow(4) / 2
        }
    val EASE_IN_EXPO =
        Easing {
            val t = clampT(it)
            if (t == 0.0) 0.0 else 2.0.pow(10 * t - 10)
        }
    val EASE_OUT_EXPO =
        Easing {
            val t = clampT(it)
            if (t == 1.0) 1.0 else 1 - 2.0.pow(-10 * t)
        }
    val EASE_IN_SINE =
        Easing {
            val t = clampT(it)
            1 - cos(t * PI / 2)
        }
    val EASE_OUT_SINE =
        Easing {
            val t = clampT(it)
            sin(t * PI / 2)
        }
    val EASE_IN_OUT_SINE =
        Easing {
            val t = clampT(it)
            -(cos(PI * t) - 1) / 2
        }
    val EASE_OUT_BACK =
        Easing {
            val t = clampT(it)
            val c = 1.70158
            1 + (c + 1) * (t - 1).pow(3) + c * (t - 1).pow(2)
        }
    val EASE_IN_BACK =
        Easing {
            val t = clampT(it)
            val c = 1.70158
            (c + 1) * t * t * t - c * t * t
        }
    val EASE_OUT_ELASTIC =
        Easing { raw ->
            val t = clampT(raw)
            when {
                t == 0.0 -> 0.0
                t == 1.0 -> 1.0
                else -> {
                    val c = 2 * PI / 3
                    2.0.pow(-10 * t) * sin((t * 10 - 0.75) * c) + 1
                }
            }
        }
    val EASE_OUT_BOUNCE =
        Easing { raw ->
            var t = clampT(raw)
            val n = 7.5625
            val d = 2.75
            when {
                t < 1 / d -> n * t * t
                t < 2 / d -> {
                    t -= 1.5 / d
                    n * t * t + 0.75
                }
                t < 2.5 / d -> {
                    t -= 2.25 / d
                    n * t * t + 0.9375
                }
                else -> {
                    t -= 2.625 / d
                    n * t * t + 0.984375
                }
            }
        }

    private val byName: Map<String, Easing> =
        mapOf(
            "linear" to LINEAR,
            "easeInQuad" to EASE_IN_QUAD,
            "easeOutQuad" to EASE_OUT_QUAD,
            "easeInOutQuad" to EASE_IN_OUT_QUAD,
            "easeInCubic" to EASE_IN_CUBIC,
            "easeOutCubic" to EASE_OUT_CUBIC,
            "easeInOutCubic" to EASE_IN_OUT_CUBIC,
            "easeInQuart" to EASE_IN_QUART,
            "easeOutQuart" to EASE_OUT_QUART,
            "easeInOutQuart" to EASE_IN_OUT_QUART,
            "easeInExpo" to EASE_IN_EXPO,
            "easeOutExpo" to EASE_OUT_EXPO,
            "easeInSine" to EASE_IN_SINE,
            "easeOutSine" to EASE_OUT_SINE,
            "easeInOutSine" to EASE_IN_OUT_SINE,
            "easeInBack" to EASE_IN_BACK,
            "easeOutBack" to EASE_OUT_BACK,
            "easeOutElastic" to EASE_OUT_ELASTIC,
            "easeOutBounce" to EASE_OUT_BOUNCE,
        )

    fun byName(name: String): Easing? = byName[name]

    fun names(): List<String> = byName.keys.sorted()

    /** CSS cubic-bezier(x1,y1,x2,y2) evaluated by Newton/bisection solve. */
    fun cubicBezier(
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
    ): Easing {
        require(x1 in 0.0..1.0 && x2 in 0.0..1.0) { "bezier x controls must be in [0,1]" }

        fun sampleX(u: Double): Double {
            val inv = 1 - u
            return 3 * inv * inv * u * x1 + 3 * inv * u * u * x2 + u * u * u
        }

        fun sampleY(u: Double): Double {
            val inv = 1 - u
            return 3 * inv * inv * u * y1 + 3 * inv * u * u * y2 + u * u * u
        }

        fun sampleDerivativeX(u: Double): Double {
            val inv = 1 - u
            return 3 * inv * inv * x1 + 6 * inv * u * (x2 - x1) + 3 * u * u * (1 - x2)
        }
        return Easing { raw ->
            val t = clampT(raw)
            if (t == 0.0 || t == 1.0) return@Easing t
            var u = t
            repeat(8) {
                val error = sampleX(u) - t
                if (abs(error) < 1e-7) return@Easing sampleY(u)
                val derivative = sampleDerivativeX(u)
                if (abs(derivative) < 1e-7) return@repeat
                u -= error / derivative
            }
            // Bisection fallback: guaranteed convergence.
            var lo = 0.0
            var hi = 1.0
            u = t
            repeat(40) {
                val x = sampleX(u)
                if (abs(x - t) < 1e-7) return@repeat
                if (x < t) lo = u else hi = u
                u = (lo + hi) / 2
            }
            sampleY(u)
        }
    }

    /** Spring easing: damped harmonic oscillator step response, normalized. */
    fun spring(
        stiffness: Double,
        dampingRatio: Double,
    ): Easing {
        require(stiffness > 0.0 && dampingRatio > 0.0)
        val omega = sqrt(stiffness)
        return Easing { raw ->
            val t = clampT(raw)
            if (t == 0.0) return@Easing 0.0
            if (t == 1.0) return@Easing 1.0
            // Evaluate at scaled time so the spring mostly settles by t=1.
            val time = t * 4.0 / omega * PI / 2
            val zeta = dampingRatio
            val value =
                if (zeta < 1.0) {
                    val damped = omega * sqrt(1 - zeta * zeta)
                    1 - kotlin.math.exp(-zeta * omega * time) *
                        (cos(damped * time) + zeta * omega / damped * sin(damped * time))
                } else {
                    1 - kotlin.math.exp(-omega * time) * (1 + omega * time)
                }
            value
        }
    }

    fun steps(
        count: Int,
        jumpAtStart: Boolean = false,
    ): Easing {
        require(count >= 1)
        return Easing { raw ->
            val t = clampT(raw)
            if (t >= 1.0) {
                1.0
            } else {
                val step = kotlin.math.floor(t * count)
                if (jumpAtStart) minOf(1.0, (step + 1) / count) else step / count
            }
        }
    }
}

/** Keyframe track: values at normalized times, eased between keyframes. */
class KeyframeTrack<T>(
    private val keyframes: List<Keyframe<T>>,
    private val interpolate: (T, T, Double) -> T,
) {
    data class Keyframe<T>(
        val at: Double,
        val value: T,
        val easingToNext: Easing = Easings.LINEAR,
    )

    init {
        require(keyframes.isNotEmpty())
        require(keyframes.all { it.at in 0.0..1.0 })
        require(keyframes.zipWithNext().all { (a, b) -> b.at > a.at }) { "keyframes must be strictly increasing" }
    }

    fun valueAt(t: Double): T {
        val clamped = t.coerceIn(0.0, 1.0)
        if (clamped <= keyframes.first().at) return keyframes.first().value
        if (clamped >= keyframes.last().at) return keyframes.last().value
        val segment = keyframes.zipWithNext().first { (a, b) -> clamped in a.at..b.at }
        val (a, b) = segment
        val local = (clamped - a.at) / (b.at - a.at)
        return interpolate(a.value, b.value, a.easingToNext.apply(local))
    }

    companion object {
        fun doubles(keyframes: List<Keyframe<Double>>): KeyframeTrack<Double> = KeyframeTrack(keyframes) { a, b, t -> a + (b - a) * t }
    }
}

object Interpolation {
    fun lerp(
        a: Double,
        b: Double,
        t: Double,
    ): Double = a + (b - a) * t

    fun inverseLerp(
        a: Double,
        b: Double,
        value: Double,
    ): Double = if (a == b) 0.0 else ((value - a) / (b - a)).coerceIn(0.0, 1.0)

    fun remap(
        value: Double,
        fromMin: Double,
        fromMax: Double,
        toMin: Double,
        toMax: Double,
    ): Double = lerp(toMin, toMax, inverseLerp(fromMin, fromMax, value))

    fun smoothstep(
        edge0: Double,
        edge1: Double,
        x: Double,
    ): Double {
        val t = inverseLerp(edge0, edge1, x)
        return t * t * (3 - 2 * t)
    }

    fun smootherstep(
        edge0: Double,
        edge1: Double,
        x: Double,
    ): Double {
        val t = inverseLerp(edge0, edge1, x)
        return t * t * t * (t * (t * 6 - 15) + 10)
    }

    /** Catmull-Rom spline through points p1..p2 with neighbors p0,p3. */
    fun catmullRom(
        p0: Double,
        p1: Double,
        p2: Double,
        p3: Double,
        t: Double,
    ): Double {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5 * (
            2 * p1 +
                (-p0 + p2) * t +
                (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 +
                (-p0 + 3 * p1 - 3 * p2 + p3) * t3
        )
    }

    /** Cubic Bezier point. */
    fun cubicBezier(
        p0: Double,
        p1: Double,
        p2: Double,
        p3: Double,
        t: Double,
    ): Double {
        val inv = 1 - t
        return inv * inv * inv * p0 + 3 * inv * inv * t * p1 + 3 * inv * t * t * p2 + t * t * t * p3
    }

    fun damp(
        current: Double,
        target: Double,
        lambda: Double,
        deltaSeconds: Double,
    ): Double = lerp(current, target, 1 - kotlin.math.exp(-lambda * deltaSeconds))
}
