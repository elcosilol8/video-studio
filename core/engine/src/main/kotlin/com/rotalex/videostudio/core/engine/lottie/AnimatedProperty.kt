package com.rotalex.videostudio.core.engine.lottie

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Cubic-bezier easing as stored in Lottie keyframes: control points
 * (x1,y1) outgoing from the start keyframe and (x2,y2) incoming to the end
 * keyframe, with fixed endpoints (0,0) and (1,1).
 *
 * [evaluate] inverts x(t) with Newton-Raphson and a bisection fallback, the
 * same approach browsers use for CSS timing functions, so exported easing
 * reproduces the authoring tool's curve to ~1e-6.
 */
public data class CubicBezierEasing(
    public val x1: Double,
    public val y1: Double,
    public val x2: Double,
    public val y2: Double,
) {
    init {
        require(x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite()) {
            "easing control points must be finite"
        }
    }

    /** Eased progress for linear progress [x] in [0,1]; y may overshoot. */
    public fun evaluate(x: Double): Double {
        if (x <= 0.0) return 0.0
        if (x >= 1.0) return 1.0
        if (x1 == y1 && x2 == y2) return x
        val t = solveForT(x)
        return sampleY(t)
    }

    private fun sampleX(t: Double): Double {
        val u = 1.0 - t
        return 3.0 * u * u * t * x1 + 3.0 * u * t * t * x2 + t * t * t
    }

    private fun sampleY(t: Double): Double {
        val u = 1.0 - t
        return 3.0 * u * u * t * y1 + 3.0 * u * t * t * y2 + t * t * t
    }

    private fun sampleDerivativeX(t: Double): Double {
        val u = 1.0 - t
        return 3.0 * u * u * x1 + 6.0 * u * t * (x2 - x1) + 3.0 * t * t * (1.0 - x2)
    }

    private fun solveForT(x: Double): Double {
        var t = x
        repeat(8) {
            val error = sampleX(t) - x
            if (abs(error) < 1e-7) return t
            val derivative = sampleDerivativeX(t)
            if (abs(derivative) < 1e-7) return@repeat
            t -= error / derivative
            if (t < 0.0 || t > 1.0) return bisect(x)
        }
        return if (abs(sampleX(t) - x) < 1e-6) t else bisect(x)
    }

    private fun bisect(x: Double): Double {
        var low = 0.0
        var high = 1.0
        var t = x
        repeat(40) {
            val value = sampleX(t)
            if (abs(value - x) < 1e-7) return t
            if (value < x) low = t else high = t
            t = (low + high) * 0.5
        }
        return t
    }

    public companion object {
        public val LINEAR: CubicBezierEasing = CubicBezierEasing(0.0, 0.0, 1.0, 1.0)
        public val EASE: CubicBezierEasing = CubicBezierEasing(0.25, 0.1, 0.25, 1.0)
        public val EASE_IN: CubicBezierEasing = CubicBezierEasing(0.42, 0.0, 1.0, 1.0)
        public val EASE_OUT: CubicBezierEasing = CubicBezierEasing(0.0, 0.0, 0.58, 1.0)
        public val EASE_IN_OUT: CubicBezierEasing = CubicBezierEasing(0.42, 0.0, 0.58, 1.0)
    }
}

/**
 * One Lottie keyframe. [startValue] is the value at [time] (in composition
 * frames); interpolation runs toward the next keyframe's start value (or
 * [endValue] when the exporter wrote one explicitly). [hold] freezes the
 * value until the next keyframe. Spatial tangents ([spatialOut],
 * [spatialIn]) turn position interpolation into a cubic bezier path.
 */
public data class Keyframe(
    public val time: Double,
    public val startValue: List<Double>,
    public val endValue: List<Double>? = null,
    public val easingOut: CubicBezierEasing = CubicBezierEasing.LINEAR,
    public val easingIn: CubicBezierEasing = CubicBezierEasing.LINEAR,
    public val hold: Boolean = false,
    public val spatialOut: List<Double>? = null,
    public val spatialIn: List<Double>? = null,
) {
    init {
        require(time.isFinite()) { "keyframe time must be finite" }
        require(startValue.isNotEmpty() && startValue.all { it.isFinite() }) {
            "keyframe value must be non-empty and finite"
        }
        require(endValue == null || endValue.size == startValue.size) {
            "keyframe end value dimension must match start value"
        }
    }
}

/**
 * An animatable Lottie property: either a static value or a keyframe track.
 * Evaluation is a pure function of frame time — no wall clock, no state —
 * which is what makes frame-accurate deterministic rendering possible.
 */
public sealed interface AnimatedProperty {
    public val dimension: Int

    public fun valueAt(frame: Double): List<Double>

    public fun isAnimated(): Boolean

    /** Static (non-animated) property, Lottie `"a": 0`. */
    public data class Static(
        public val value: List<Double>,
    ) : AnimatedProperty {
        init {
            require(value.isNotEmpty() && value.all { it.isFinite() }) { "static value must be finite" }
        }

        override val dimension: Int get() = value.size

        override fun valueAt(frame: Double): List<Double> = value

        override fun isAnimated(): Boolean = false
    }

    /** Keyframed property, Lottie `"a": 1`. Keyframes are sorted by time. */
    public class Keyframed(
        keyframes: List<Keyframe>,
    ) : AnimatedProperty {
        public val keyframes: List<Keyframe> = keyframes.sortedBy { it.time }

        init {
            require(this.keyframes.isNotEmpty()) { "keyframed property needs at least one keyframe" }
            val dim =
                this.keyframes
                    .first()
                    .startValue.size
            require(this.keyframes.all { it.startValue.size == dim }) {
                "all keyframes must share one dimension"
            }
            for (i in 1 until this.keyframes.size) {
                require(this.keyframes[i].time > this.keyframes[i - 1].time) {
                    "keyframe times must be strictly increasing"
                }
            }
        }

        override val dimension: Int get() = keyframes.first().startValue.size

        override fun isAnimated(): Boolean = keyframes.size > 1

        public val firstTime: Double get() = keyframes.first().time
        public val lastTime: Double get() = keyframes.last().time

        override fun valueAt(frame: Double): List<Double> {
            val frames = keyframes
            if (frame <= frames.first().time) return frames.first().startValue
            if (frame >= frames.last().time) return frames.last().startValue
            val index = segmentIndex(frame)
            val from = frames[index]
            val to = frames[index + 1]
            if (from.hold) return from.startValue
            val span = to.time - from.time
            val linear = (frame - from.time) / span
            val easing =
                CubicBezierEasing(
                    from.easingOut.x1,
                    from.easingOut.y1,
                    to.easingIn.x2,
                    to.easingIn.y2,
                )
            val progress = easing.evaluate(linear)
            val target = from.endValue ?: to.startValue
            val outTangent = from.spatialOut
            val inTangent = to.spatialIn
            if (outTangent != null &&
                inTangent != null &&
                outTangent.size == dimension &&
                inTangent.size == dimension
            ) {
                return spatialBezier(from.startValue, outTangent, inTangent, target, progress)
            }
            return List(dimension) { i ->
                from.startValue[i] + (target[i] - from.startValue[i]) * progress
            }
        }

        /** Index of the keyframe starting the segment that contains [frame]. */
        public fun segmentIndex(frame: Double): Int {
            var low = 0
            var high = keyframes.size - 1
            while (low < high) {
                val mid = (low + high + 1) ushr 1
                if (keyframes[mid].time <= frame) low = mid else high = mid - 1
            }
            return min(low, keyframes.size - 2).coerceAtLeast(0)
        }

        private fun spatialBezier(
            p0: List<Double>,
            outTangent: List<Double>,
            inTangent: List<Double>,
            p3: List<Double>,
            t: Double,
        ): List<Double> {
            // Lottie spatial tangents are relative to their keyframe value.
            val u = 1.0 - t
            val a = u * u * u
            val b = 3.0 * u * u * t
            val c = 3.0 * u * t * t
            val d = t * t * t
            return List(dimension) { i ->
                val p1 = p0[i] + outTangent[i]
                val p2 = p3[i] + inTangent[i]
                a * p0[i] + b * p1 + c * p2 + d * p3[i]
            }
        }
    }

    public companion object {
        public fun static(vararg values: Double): Static = Static(values.toList())

        public fun scalar(value: Double): Static = Static(listOf(value))
    }
}

/** Scalar view of a property; missing dimensions read as [default]. */
public fun AnimatedProperty.scalarAt(
    frame: Double,
    default: Double = 0.0,
): Double = valueAt(frame).firstOrNull() ?: default

/** 2D view of a property (x, y); missing dimensions read as 0. */
public fun AnimatedProperty.vec2At(frame: Double): Pair<Double, Double> {
    val v = valueAt(frame)
    return (v.getOrNull(0) ?: 0.0) to (v.getOrNull(1) ?: 0.0)
}

/** Colour view of a property: Lottie stores r,g,b[,a] in 0..1. */
public fun AnimatedProperty.colorAt(frame: Double): LottieColor {
    val v = valueAt(frame)
    return LottieColor(
        r = (v.getOrNull(0) ?: 0.0).coerceIn(0.0, 1.0),
        g = (v.getOrNull(1) ?: 0.0).coerceIn(0.0, 1.0),
        b = (v.getOrNull(2) ?: 0.0).coerceIn(0.0, 1.0),
        a = (v.getOrNull(3) ?: 1.0).coerceIn(0.0, 1.0),
    )
}

/** RGBA colour with components in 0..1. */
public data class LottieColor(
    public val r: Double,
    public val g: Double,
    public val b: Double,
    public val a: Double = 1.0,
) {
    init {
        require(listOf(r, g, b, a).all { it.isFinite() }) { "colour components must be finite" }
    }

    public fun withAlpha(alpha: Double): LottieColor = copy(a = alpha.coerceIn(0.0, 1.0))

    public fun scaled(factor: Double): LottieColor =
        LottieColor(
            (r * factor).coerceIn(0.0, 1.0),
            (g * factor).coerceIn(0.0, 1.0),
            (b * factor).coerceIn(0.0, 1.0),
            a,
        )

    /** Packs to 0xAARRGGBB. */
    public fun toArgb(): Int {
        fun channel(v: Double): Int = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
        return (channel(a) shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    /** Linear interpolation in sRGB space, matching Lottie player behaviour. */
    public fun lerp(
        other: LottieColor,
        t: Double,
    ): LottieColor =
        LottieColor(
            r + (other.r - r) * t,
            g + (other.g - g) * t,
            b + (other.b - b) * t,
            a + (other.a - a) * t,
        )

    public companion object {
        public val BLACK: LottieColor = LottieColor(0.0, 0.0, 0.0)
        public val WHITE: LottieColor = LottieColor(1.0, 1.0, 1.0)
        public val TRANSPARENT: LottieColor = LottieColor(0.0, 0.0, 0.0, 0.0)

        public fun fromArgb(argb: Int): LottieColor =
            LottieColor(
                ((argb shr 16) and 0xFF) / 255.0,
                ((argb shr 8) and 0xFF) / 255.0,
                (argb and 0xFF) / 255.0,
                ((argb ushr 24) and 0xFF) / 255.0,
            )
    }
}

/** Clamps a Lottie percentage (0..100) to a 0..1 factor. */
public fun percentToFactor(percent: Double): Double = (percent / 100.0).coerceIn(0.0, 1.0)

/** Normalised progress of [frame] inside [start, end], clamped to 0..1. */
public fun frameProgress(
    frame: Double,
    start: Double,
    end: Double,
): Double {
    if (end <= start) return if (frame >= end) 1.0 else 0.0
    return ((frame - start) / (end - start)).coerceIn(0.0, 1.0)
}

internal fun clampDouble(
    value: Double,
    low: Double,
    high: Double,
): Double = max(low, min(high, value))
