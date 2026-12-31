package com.rotalex.videostudio.core.engine.layers

import com.rotalex.videostudio.core.engine.raster.ArgbColor
import com.rotalex.videostudio.core.engine.raster.Transform
import com.rotalex.videostudio.core.engine.raster.Vec2
import com.rotalex.videostudio.core.engine.raster.clamp01
import com.rotalex.videostudio.core.engine.raster.lerpAngle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Easing curves for keyframe interpolation; input clamped to 0..1. */
enum class Easing {
    Linear,
    EaseInQuad,
    EaseOutQuad,
    EaseInOutQuad,
    EaseInCubic,
    EaseOutCubic,
    EaseInOutCubic,
    EaseInQuart,
    EaseOutQuart,
    EaseInOutQuart,
    EaseInSine,
    EaseOutSine,
    EaseInOutSine,
    EaseInExpo,
    EaseOutExpo,
    EaseInCirc,
    EaseOutCirc,
    EaseInBack,
    EaseOutBack,
    EaseInElastic,
    EaseOutElastic,
    EaseOutBounce,
    EaseInBounce,
    Smoothstep,
    Smootherstep,
    Step,
    StepMid,
    ;

    /** Eased value for [t] in 0..1 (back/elastic may overshoot). */
    fun apply(t: Double): Double {
        val x = clamp01(t)
        return when (this) {
            Linear -> x
            EaseInQuad -> x * x
            EaseOutQuad -> 1 - (1 - x) * (1 - x)
            EaseInOutQuad -> if (x < 0.5) 2 * x * x else 1 - ((-2 * x + 2) * (-2 * x + 2)) / 2
            EaseInCubic -> x * x * x
            EaseOutCubic -> 1 - (1 - x) * (1 - x) * (1 - x)
            EaseInOutCubic -> if (x < 0.5) 4 * x * x * x else 1 - ((-2 * x + 2) * (-2 * x + 2) * (-2 * x + 2)) / 2
            EaseInQuart -> x * x * x * x
            EaseOutQuart -> 1 - (1 - x) * (1 - x) * (1 - x) * (1 - x)
            EaseInOutQuart -> if (x < 0.5) 8 * x * x * x * x else 1 - ((-2 * x + 2) * (-2 * x + 2) * (-2 * x + 2) * (-2 * x + 2)) / 2
            EaseInSine -> 1 - cos(x * PI / 2)
            EaseOutSine -> sin(x * PI / 2)
            EaseInOutSine -> -(cos(PI * x) - 1) / 2
            EaseInExpo -> if (x == 0.0) 0.0 else 2.0.pow(10 * x - 10)
            EaseOutExpo -> if (x == 1.0) 1.0 else 1 - 2.0.pow(-10 * x)
            EaseInCirc -> 1 - sqrt(1 - x * x)
            EaseOutCirc -> sqrt(1 - (x - 1) * (x - 1))
            EaseInBack -> 2.70158 * x * x * x - 1.70158 * x * x
            EaseOutBack -> 1 + 2.70158 * (x - 1) * (x - 1) * (x - 1) + 1.70158 * (x - 1) * (x - 1)
            EaseInElastic -> if (x == 0.0 || x == 1.0) x else -2.0.pow(10 * x - 10) * sin((x * 10 - 10.75) * (2 * PI / 3))
            EaseOutElastic -> if (x == 0.0 || x == 1.0) x else 2.0.pow(-10 * x) * sin((x * 10 - 0.75) * (2 * PI / 3)) + 1
            EaseOutBounce -> bounce(x)
            EaseInBounce -> 1 - bounce(1 - x)
            Smoothstep -> x * x * (3 - 2 * x)
            Smootherstep -> x * x * x * (x * (x * 6 - 15) + 10)
            Step -> if (x < 1.0) 0.0 else 1.0
            StepMid -> if (x < 0.5) 0.0 else 1.0
        }
    }

    /** True when the curve can overshoot outside 0..1. */
    fun overshoots(): Boolean =
        this == EaseInBack ||
            this == EaseOutBack ||
            this == EaseInElastic ||
            this == EaseOutElastic
}

private fun bounce(t: Double): Double {
    val n1 = 7.5625
    val d1 = 2.75
    return when {
        t < 1.0 / d1 -> n1 * t * t
        t < 2.0 / d1 -> {
            val u = t - 1.5 / d1
            n1 * u * u + 0.75
        }
        t < 2.5 / d1 -> {
            val u = t - 2.25 / d1
            n1 * u * u + 0.9375
        }
        else -> {
            val u = t - 2.625 / d1
            n1 * u * u + 0.984375
        }
    }
}

/** How an animated property extrapolates outside its keyframe range. */
enum class Extrapolation { Clamp, Loop, PingPong, Extend }

/** One keyframe: value at [frame], easing toward the next keyframe. */
data class Keyframe(
    val frame: Int,
    val value: Double,
    val easingToNext: Easing = Easing.EaseInOutCubic,
)

/**
 * Animated scalar property: sorted keyframes evaluated at any frame.
 * Immutable; edits return new instances.
 */
class AnimatedFloat(
    keyframes: List<Keyframe>,
    val defaultValue: Double = 0.0,
    val extrapolation: Extrapolation = Extrapolation.Clamp,
) {
    /** Keyframes sorted by frame; later duplicates win. */
    val keyframes: List<Keyframe> =
        keyframes
            .groupBy { it.frame }
            .map { (_, v) -> v.last() }
            .sortedBy { it.frame }

    /** True when there are no keyframes (constant default). */
    fun isConstant(): Boolean = keyframes.size <= 1

    /** Value at [frame]. */
    fun evaluate(frame: Double): Double {
        if (keyframes.isEmpty()) return defaultValue
        if (keyframes.size == 1) return keyframes[0].value
        val first = keyframes.first()
        val last = keyframes.last()
        val span = (last.frame - first.frame).toDouble()
        var f = frame
        when (extrapolation) {
            Extrapolation.Clamp -> f = f.coerceIn(first.frame.toDouble(), last.frame.toDouble())
            Extrapolation.Loop ->
                if (span > 0) {
                    f = first.frame + ((f - first.frame) % span + span) % span
                }
            Extrapolation.PingPong ->
                if (span > 0) {
                    val cycle = ((f - first.frame) % (2 * span) + 2 * span) % (2 * span)
                    f = first.frame + if (cycle <= span) cycle else 2 * span - cycle
                }
            Extrapolation.Extend -> Unit
        }
        if (f <= first.frame) {
            if (extrapolation == Extrapolation.Extend && f < first.frame) {
                val next = keyframes[1]
                val slope = (next.value - first.value) / (next.frame - first.frame)
                return first.value + slope * (f - first.frame)
            }
            return first.value
        }
        if (f >= last.frame) {
            if (extrapolation == Extrapolation.Extend && f > last.frame) {
                val prev = keyframes[keyframes.size - 2]
                val slope = (last.value - prev.value) / (last.frame - prev.frame)
                return last.value + slope * (f - last.frame)
            }
            return last.value
        }
        for (i in 0 until keyframes.size - 1) {
            val a = keyframes[i]
            val b = keyframes[i + 1]
            if (f in a.frame.toDouble()..b.frame.toDouble()) {
                val t = (f - a.frame) / (b.frame - a.frame)
                return a.value + (b.value - a.value) * a.easingToNext.apply(t)
            }
        }
        return last.value
    }

    /** Copy with a keyframe inserted/replaced. */
    fun withKeyframe(keyframe: Keyframe): AnimatedFloat = AnimatedFloat(keyframes + keyframe, defaultValue, extrapolation)

    /** Copy without the keyframe at [frame]. */
    fun withoutKeyframe(frame: Int): AnimatedFloat = AnimatedFloat(keyframes.filter { it.frame != frame }, defaultValue, extrapolation)

    /** Copy with keyframes shifted by [frames]. */
    fun shifted(frames: Int): AnimatedFloat =
        AnimatedFloat(
            keyframes.map { it.copy(frame = it.frame + frames) },
            defaultValue,
            extrapolation,
        )

    /** Copy with values scaled/offset (e.g. opacity percent to factor). */
    fun mapped(
        scale: Double,
        offset: Double = 0.0,
    ): AnimatedFloat =
        AnimatedFloat(
            keyframes.map { it.copy(value = it.value * scale + offset) },
            defaultValue * scale + offset,
            extrapolation,
        )

    /** Bakes values for frames [from]..[to] inclusive. */
    fun bake(
        from: Int,
        to: Int,
    ): List<Double> = (from..to).map { evaluate(it.toDouble()) }

    /** Approximate derivative (units per frame) at [frame]. */
    fun derivative(
        frame: Double,
        epsilon: Double = 0.5,
    ): Double = (evaluate(frame + epsilon) - evaluate(frame - epsilon)) / (2 * epsilon)

    /** Min/max over the keyframed range (sampled). */
    fun valueRange(samples: Int = 64): Pair<Double, Double> {
        if (keyframes.isEmpty()) return defaultValue to defaultValue
        val from = keyframes.first().frame.toDouble()
        val to = keyframes.last().frame.toDouble()
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (i in 0..samples) {
            val v = evaluate(from + (to - from) * i / samples)
            lo = minOf(lo, v)
            hi = maxOf(hi, v)
        }
        return lo to hi
    }

    /**
     * Removes keyframes whose removal changes sampled values by less than
     * [tolerance] (collinear/redundant keys from baking).
     */
    fun simplified(tolerance: Double = 0.001): AnimatedFloat {
        if (keyframes.size <= 2) return this
        var current = keyframes
        var changed = true
        while (changed && current.size > 2) {
            changed = false
            for (i in 1 until current.size - 1) {
                val candidate =
                    AnimatedFloat(
                        current.filterIndexed { index, _ -> index != i },
                        defaultValue,
                        extrapolation,
                    )
                val original = AnimatedFloat(current, defaultValue, extrapolation)
                val frame = current[i].frame.toDouble()
                val before = current[i - 1].frame.toDouble()
                val after = current[i + 1].frame.toDouble()
                val maxError =
                    listOf(before, frame, after, (before + frame) / 2, (frame + after) / 2)
                        .maxOf { kotlin.math.abs(original.evaluate(it) - candidate.evaluate(it)) }
                if (maxError <= tolerance) {
                    current = candidate.keyframes
                    changed = true
                    break
                }
            }
        }
        return AnimatedFloat(current, defaultValue, extrapolation)
    }

    override fun equals(other: Any?): Boolean =
        other is AnimatedFloat &&
            keyframes == other.keyframes &&
            defaultValue == other.defaultValue &&
            extrapolation == other.extrapolation

    override fun hashCode(): Int = 31 * (31 * keyframes.hashCode() + defaultValue.hashCode()) + extrapolation.hashCode()

    companion object {
        /** Constant property. */
        fun constant(value: Double): AnimatedFloat = AnimatedFloat(emptyList(), value)

        /** Two-keyframe ramp. */
        fun ramp(
            fromFrame: Int,
            from: Double,
            toFrame: Int,
            to: Double,
            easing: Easing = Easing.EaseInOutCubic,
        ): AnimatedFloat = AnimatedFloat(listOf(Keyframe(fromFrame, from, easing), Keyframe(toFrame, to)))

        /** Fade in, hold, fade out (opacity envelope). */
        fun fadeInOut(
            start: Int,
            fadeIn: Int,
            end: Int,
            fadeOut: Int,
        ): AnimatedFloat =
            AnimatedFloat(
                listOf(
                    Keyframe(start, 0.0, Easing.EaseOutCubic),
                    Keyframe(start + fadeIn, 1.0, Easing.Linear),
                    Keyframe(end - fadeOut, 1.0, Easing.EaseInCubic),
                    Keyframe(end, 0.0),
                ),
            )
    }
}

/** Animated 2D vector (position/scale channels). */
class AnimatedVec2(
    val x: AnimatedFloat,
    val y: AnimatedFloat,
) {
    /** Value at [frame]. */
    fun evaluate(frame: Double): Vec2 = Vec2(x.evaluate(frame), y.evaluate(frame))

    companion object {
        /** Constant vector. */
        fun constant(value: Vec2): AnimatedVec2 = AnimatedVec2(AnimatedFloat.constant(value.x), AnimatedFloat.constant(value.y))

        /** Straight move between two points. */
        fun move(
            fromFrame: Int,
            from: Vec2,
            toFrame: Int,
            to: Vec2,
            easing: Easing = Easing.EaseInOutCubic,
        ): AnimatedVec2 =
            AnimatedVec2(
                AnimatedFloat.ramp(fromFrame, from.x, toFrame, to.x, easing),
                AnimatedFloat.ramp(fromFrame, from.y, toFrame, to.y, easing),
            )
    }
}

/** Animated color via per-channel keyframes of packed stops. */
class AnimatedColor(
    stops: List<Pair<Int, ArgbColor>>,
    val easing: Easing = Easing.EaseInOutCubic,
) {
    private val stops: List<Pair<Int, ArgbColor>> = stops.sortedBy { it.first }

    /** Color at [frame] (premultiplied interpolation). */
    fun evaluate(frame: Double): ArgbColor {
        if (stops.isEmpty()) return ArgbColor.TRANSPARENT
        if (frame <= stops.first().first) return stops.first().second
        if (frame >= stops.last().first) return stops.last().second
        for (i in 0 until stops.size - 1) {
            val (fa, ca) = stops[i]
            val (fb, cb) = stops[i + 1]
            if (frame in fa.toDouble()..fb.toDouble()) {
                val t = easing.apply((frame - fa) / (fb - fa))
                return ca.lerpPremultiplied(cb, t)
            }
        }
        return stops.last().second
    }
}

/**
 * Animated layer transform: position, rotation (radians), scale and anchor
 * channels evaluated into a [Transform] per frame.
 */
class AnimatedTransform(
    val position: AnimatedVec2,
    val rotation: AnimatedFloat = AnimatedFloat.constant(0.0),
    val scale: AnimatedVec2 = AnimatedVec2.constant(Vec2.ONE),
    val anchor: Vec2 = Vec2.ZERO,
) {
    /** Transform at [frame]. */
    fun evaluate(frame: Double): Transform =
        Transform.trs(
            position.evaluate(frame),
            rotation.evaluate(frame),
            scale.evaluate(frame),
            anchor,
        )

    companion object {
        /** Entrance: slide from [offset] + fade handled separately by opacity. */
        fun slideIn(
            startFrame: Int,
            duration: Int,
            rest: Vec2,
            offset: Vec2,
        ): AnimatedTransform =
            AnimatedTransform(
                AnimatedVec2.move(
                    startFrame,
                    rest + offset,
                    startFrame + duration,
                    rest,
                    Easing.EaseOutCubic,
                ),
            )

        /** Pop-in scale with overshoot easing. */
        fun popIn(
            startFrame: Int,
            duration: Int,
            rest: Vec2,
        ): AnimatedTransform {
            val scaleChannel =
                AnimatedFloat(
                    listOf(
                        Keyframe(startFrame, 0.6, Easing.EaseOutBack),
                        Keyframe(startFrame + duration, 1.0),
                    ),
                    defaultValue = 1.0,
                )
            return AnimatedTransform(
                AnimatedVec2.constant(rest),
                scale = AnimatedVec2(scaleChannel, scaleChannel),
            )
        }

        /** Continuous slow zoom (Ken Burns) between two scales. */
        fun kenBurns(
            startFrame: Int,
            endFrame: Int,
            center: Vec2,
            fromScale: Double,
            toScale: Double,
        ): AnimatedTransform {
            val channel = AnimatedFloat.ramp(startFrame, fromScale, endFrame, toScale, Easing.Linear)
            return AnimatedTransform(
                AnimatedVec2.constant(center),
                scale = AnimatedVec2(channel, channel),
            )
        }
    }
}

/** Interpolates rotation keyframes along the shortest arc. */
fun evaluateRotation(
    keyframes: List<Keyframe>,
    frame: Double,
): Double {
    if (keyframes.isEmpty()) return 0.0
    val sorted = keyframes.sortedBy { it.frame }
    if (frame <= sorted.first().frame) return sorted.first().value
    if (frame >= sorted.last().frame) return sorted.last().value
    for (i in 0 until sorted.size - 1) {
        val a = sorted[i]
        val b = sorted[i + 1]
        if (frame in a.frame.toDouble()..b.frame.toDouble()) {
            val t = a.easingToNext.apply((frame - a.frame) / (b.frame - a.frame))
            return lerpAngle(a.value, b.value, t)
        }
    }
    return sorted.last().value
}
