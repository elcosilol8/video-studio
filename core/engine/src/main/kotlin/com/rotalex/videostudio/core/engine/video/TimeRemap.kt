package com.rotalex.videostudio.core.engine.video

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Time remapping (number 70, VideoLayer).
 *
 * A remap is a piecewise curve from output time to source time built from
 * keyframes with easing between them. It supports speed ramps, freeze
 * frames (flat segment), reverse playback (decreasing segment) and
 * holds, and produces a deterministic frame sampling plan: for every
 * output frame, the exact source frame (and sub-frame fraction for
 * optical-flow / frame-blending backends). Source times are exact
 * rationals at keyframes; interpolation is done in Double and rounded
 * deterministically (half-up) to the source frame grid.
 */

/** Easing between two remap keyframes. */
public enum class RemapEasing {
    LINEAR,
    HOLD,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    EASE_IN_CUBIC,
    EASE_OUT_CUBIC,
    EASE_IN_OUT_CUBIC,
    SMOOTHSTEP,
}

/** Applies [easing] to segment-local progress [t] (0..1). */
public fun applyRemapEasing(
    easing: RemapEasing,
    t: Double,
): Double {
    val x = t.coerceIn(0.0, 1.0)
    return when (easing) {
        RemapEasing.LINEAR -> x
        RemapEasing.HOLD -> 0.0
        RemapEasing.EASE_IN -> x * x
        RemapEasing.EASE_OUT -> 1.0 - (1.0 - x) * (1.0 - x)
        RemapEasing.EASE_IN_OUT ->
            if (x < 0.5) {
                2.0 * x * x
            } else {
                1.0 - (-2.0 * x + 2.0).pow(2) / 2.0
            }
        RemapEasing.EASE_IN_CUBIC -> x * x * x
        RemapEasing.EASE_OUT_CUBIC -> 1.0 - (1.0 - x).pow(3)
        RemapEasing.EASE_IN_OUT_CUBIC ->
            if (x < 0.5) {
                4.0 * x * x * x
            } else {
                1.0 - (-2.0 * x + 2.0).pow(3) / 2.0
            }
        RemapEasing.SMOOTHSTEP -> x * x * (3.0 - 2.0 * x)
    }
}

/** Derivative of [applyRemapEasing] at [t] (for instantaneous speed). */
public fun remapEasingDerivative(
    easing: RemapEasing,
    t: Double,
): Double {
    val x = t.coerceIn(0.0, 1.0)
    return when (easing) {
        RemapEasing.LINEAR -> 1.0
        RemapEasing.HOLD -> 0.0
        RemapEasing.EASE_IN -> 2.0 * x
        RemapEasing.EASE_OUT -> 2.0 * (1.0 - x)
        RemapEasing.EASE_IN_OUT ->
            if (x < 0.5) 4.0 * x else 4.0 * (1.0 - x)
        RemapEasing.EASE_IN_CUBIC -> 3.0 * x * x
        RemapEasing.EASE_OUT_CUBIC -> 3.0 * (1.0 - x) * (1.0 - x)
        RemapEasing.EASE_IN_OUT_CUBIC ->
            if (x < 0.5) 12.0 * x * x else 12.0 * (1.0 - x) * (1.0 - x)
        RemapEasing.SMOOTHSTEP -> 6.0 * x * (1.0 - x)
    }
}

/** One remap keyframe: at [outputTime] show [sourceTime]. */
public data class RemapKeyframe(
    public val outputTime: Rational,
    public val sourceTime: Rational,
    public val easingToNext: RemapEasing = RemapEasing.LINEAR,
)

/** One sampled output frame of a remap plan. */
public data class RemapSample(
    public val outputIndex: Long,
    public val outputTime: Rational,
    public val sourceTimeSeconds: Double,
    /** Nearest source frame index (clamped to the source range). */
    public val sourceFrame: Long,
    /** Sub-frame fraction -0.5..0.5 relative to [sourceFrame]. */
    public val subFrameFraction: Double,
    /** Instantaneous speed (source seconds per output second). */
    public val speed: Double,
) {
    /** True for a freeze (speed ~ 0). */
    public val isFreeze: Boolean get() = abs(speed) < 1e-6

    /** True when playing backwards at this sample. */
    public val isReverse: Boolean get() = speed < 0.0
}

/**
 * Piecewise time remap curve. Keyframes must be sorted by output time
 * with strictly increasing output times; source times may go any way.
 */
public class TimeRemap(
    public val keyframes: List<RemapKeyframe>,
) {
    init {
        require(keyframes.isNotEmpty()) { "need at least one keyframe" }
        for (i in 1 until keyframes.size) {
            require(keyframes[i].outputTime > keyframes[i - 1].outputTime) {
                "keyframe output times must strictly increase"
            }
        }
    }

    /** Output duration covered by the curve. */
    public val outputDuration: Rational
        get() = keyframes.last().outputTime - keyframes.first().outputTime

    /** Source time range touched (min to max). */
    public val sourceRange: Pair<Rational, Rational>
        get() {
            val times = keyframes.map { it.sourceTime }
            return (times.minOrNull() ?: Rational.ZERO) to
                (times.maxOrNull() ?: Rational.ZERO)
        }

    /** True when source time never decreases (no reverse segments). */
    public val isMonotonicForward: Boolean
        get() =
            keyframes.zipWithNext().all {
                it.second.sourceTime >= it.first.sourceTime
            }

    /** True when any segment is a freeze (equal source times). */
    public val hasFreeze: Boolean
        get() =
            keyframes.zipWithNext().any {
                it.second.sourceTime == it.first.sourceTime
            }

    /** True when any segment plays backwards. */
    public val hasReverse: Boolean
        get() =
            keyframes.zipWithNext().any {
                it.second.sourceTime < it.first.sourceTime
            }

    private fun segmentAt(outputSeconds: Double): Int {
        if (keyframes.size == 1) return 0
        val first = keyframes.first().outputTime.toDouble()
        if (outputSeconds <= first) return 0
        for (i in 0 until keyframes.lastIndex) {
            val end = keyframes[i + 1].outputTime.toDouble()
            if (outputSeconds < end) return i
        }
        return keyframes.lastIndex - 1
    }

    /**
     * Source time (seconds) shown at output time [outputSeconds].
     * Outside the keyframe range the curve extrapolates flat (holds the
     * first/last source time), which is the safe caption behaviour.
     */
    public fun sourceTimeAt(outputSeconds: Double): Double {
        if (keyframes.size == 1) return keyframes[0].sourceTime.toDouble()
        val firstOut = keyframes.first().outputTime.toDouble()
        val lastOut = keyframes.last().outputTime.toDouble()
        if (outputSeconds <= firstOut) {
            return keyframes.first().sourceTime.toDouble()
        }
        if (outputSeconds >= lastOut) {
            return keyframes.last().sourceTime.toDouble()
        }
        val i = segmentAt(outputSeconds)
        val a = keyframes[i]
        val b = keyframes[i + 1]
        val span = b.outputTime.toDouble() - a.outputTime.toDouble()
        val t = (outputSeconds - a.outputTime.toDouble()) / span
        val eased = applyRemapEasing(a.easingToNext, t)
        val srcA = a.sourceTime.toDouble()
        val srcB = b.sourceTime.toDouble()
        return srcA + (srcB - srcA) * eased
    }

    /** Instantaneous speed at output time [outputSeconds]. */
    public fun speedAt(outputSeconds: Double): Double {
        if (keyframes.size == 1) return 0.0
        val firstOut = keyframes.first().outputTime.toDouble()
        val lastOut = keyframes.last().outputTime.toDouble()
        if (outputSeconds < firstOut || outputSeconds > lastOut) return 0.0
        val i = segmentAt(outputSeconds)
        val a = keyframes[i]
        val b = keyframes[i + 1]
        val outSpan = b.outputTime.toDouble() - a.outputTime.toDouble()
        val srcSpan = b.sourceTime.toDouble() - a.sourceTime.toDouble()
        if (outSpan <= 0.0) return 0.0
        val t = (outputSeconds - a.outputTime.toDouble()) / outSpan
        return srcSpan / outSpan *
            remapEasingDerivative(a.easingToNext, t)
    }

    /** Average speed over the whole curve. */
    public fun averageSpeed(): Double {
        val out = outputDuration.toDouble()
        if (out <= 0.0) return 0.0
        val src =
            keyframes.last().sourceTime.toDouble() -
                keyframes.first().sourceTime.toDouble()
        return src / out
    }

    /**
     * Deterministic sampling plan: one sample per output frame at
     * [outputRate], mapping into source frames at [sourceRate] with
     * [sourceFrameCount] available frames.
     */
    public fun samplePlan(
        outputRate: FrameRate,
        sourceRate: FrameRate,
        sourceFrameCount: Long,
    ): List<RemapSample> {
        require(sourceFrameCount >= 1) { "source must have frames" }
        val startOut = keyframes.first().outputTime
        val frameTotal =
            (
                outputDuration *
                    Rational(
                        outputRate.numerator,
                        outputRate.denominator,
                    )
            ).ceilToLong().coerceAtLeast(1)
        val out = ArrayList<RemapSample>()
        for (index in 0 until frameTotal) {
            val outputTime = startOut + outputRate.timeOfFrame(index)
            val sourceSeconds = sourceTimeAt(outputTime.toDouble())
            val exactFrame = sourceSeconds * sourceRate.fps
            val nearest =
                Math
                    .round(exactFrame)
                    .coerceIn(0, sourceFrameCount - 1)
            out +=
                RemapSample(
                    outputIndex = index,
                    outputTime = outputTime,
                    sourceTimeSeconds = sourceSeconds,
                    sourceFrame = nearest,
                    subFrameFraction =
                        (exactFrame - nearest)
                            .coerceIn(-0.5, 0.5),
                    speed = speedAt(outputTime.toDouble()),
                )
        }
        return out
    }

    /** Source frames never shown by [plan] (skipped by fast segments). */
    public fun skippedFrames(
        plan: List<RemapSample>,
        sourceFrameCount: Long,
    ): List<Long> {
        val shown = plan.map { it.sourceFrame }.toSet()
        return (0 until sourceFrameCount).filter { it !in shown }
    }

    /** Frames shown more than once by [plan], with repeat counts. */
    public fun repeatedFrames(plan: List<RemapSample>): Map<Long, Int> =
        plan
            .groupingBy { it.sourceFrame }
            .eachCount()
            .filterValues { it > 1 }

    /**
     * Inverse lookup: output times at which source time [sourceSeconds]
     * is shown (one per segment crossing it). Empty when never shown.
     */
    public fun outputTimesForSource(sourceSeconds: Double): List<Double> {
        val out = ArrayList<Double>()
        for (i in 0 until keyframes.lastIndex) {
            val a = keyframes[i]
            val b = keyframes[i + 1]
            val srcA = a.sourceTime.toDouble()
            val srcB = b.sourceTime.toDouble()
            val lo = min(srcA, srcB)
            val hi = max(srcA, srcB)
            if (sourceSeconds < lo || sourceSeconds > hi) continue
            if (abs(srcB - srcA) < 1e-12) {
                out += a.outputTime.toDouble()
                continue
            }
            // Bisection on the eased segment (monotonic in t).
            var tLo = 0.0
            var tHi = 1.0
            repeat(60) {
                val tMid = (tLo + tHi) / 2.0
                val value =
                    srcA + (srcB - srcA) *
                        applyRemapEasing(a.easingToNext, tMid)
                if ((srcB > srcA) == (value < sourceSeconds)) {
                    tLo = tMid
                } else {
                    tHi = tMid
                }
            }
            val t = (tLo + tHi) / 2.0
            out += a.outputTime.toDouble() +
                t * (b.outputTime.toDouble() - a.outputTime.toDouble())
        }
        return out
    }

    /** Copy with all output times shifted by [offset]. */
    public fun shifted(offset: Rational): TimeRemap =
        TimeRemap(
            keyframes.map { it.copy(outputTime = it.outputTime + offset) },
        )

    /** Copy scaled in output time by [factor] around the first keyframe. */
    public fun scaledOutput(factor: Double): TimeRemap {
        require(factor > 0.0) { "factor must be positive" }
        val anchor = keyframes.first().outputTime.toDouble()
        return TimeRemap(
            keyframes.map { kf ->
                val scaled =
                    anchor +
                        (kf.outputTime.toDouble() - anchor) * factor
                kf.copy(
                    outputTime =
                        Rational.fromMillis(
                            Math.round(scaled * 1000.0),
                        ),
                )
            },
        )
    }

    /** Validation problems (empty when well-formed for a source). */
    public fun validate(sourceDuration: Rational? = null): List<String> {
        val problems = ArrayList<String>()
        if (keyframes.size == 1) {
            problems += "single keyframe: output is a freeze frame"
        }
        if (sourceDuration != null) {
            for (kf in keyframes) {
                if (kf.sourceTime < Rational.ZERO ||
                    kf.sourceTime > sourceDuration
                ) {
                    problems += "source time ${kf.sourceTime} outside " +
                        "source duration $sourceDuration"
                }
            }
        }
        for (i in 0 until keyframes.lastIndex) {
            val speed =
                speedAt(
                    (
                        keyframes[i].outputTime.toDouble() +
                            keyframes[i + 1].outputTime.toDouble()
                    ) / 2.0,
                )
            if (abs(speed) > 100.0) {
                problems += "segment $i speed $speed exceeds 100x"
            }
        }
        return problems
    }

    public companion object {
        /** Identity remap over [duration] (normal speed). */
        public fun identity(duration: Rational): TimeRemap =
            TimeRemap(
                listOf(
                    RemapKeyframe(Rational.ZERO, Rational.ZERO),
                    RemapKeyframe(duration, duration),
                ),
            )

        /** Constant speed: [speed]x over [sourceDuration] of source. */
        public fun constantSpeed(
            speed: Double,
            sourceDuration: Rational,
        ): TimeRemap {
            require(speed != 0.0) { "speed must not be zero" }
            val outSeconds = sourceDuration.toDouble() / abs(speed)
            val outDuration =
                Rational.fromMillis(
                    Math.round(outSeconds * 1000.0),
                )
            return if (speed > 0) {
                TimeRemap(
                    listOf(
                        RemapKeyframe(Rational.ZERO, Rational.ZERO),
                        RemapKeyframe(outDuration, sourceDuration),
                    ),
                )
            } else {
                TimeRemap(
                    listOf(
                        RemapKeyframe(Rational.ZERO, sourceDuration),
                        RemapKeyframe(outDuration, Rational.ZERO),
                    ),
                )
            }
        }

        /** Freeze frame: hold source time [at] for [duration]. */
        public fun freeze(
            at: Rational,
            duration: Rational,
        ): TimeRemap =
            TimeRemap(
                listOf(
                    RemapKeyframe(Rational.ZERO, at, RemapEasing.HOLD),
                    RemapKeyframe(duration, at),
                ),
            )

        /**
         * Speed ramp: normal -> [slowSpeed] between [rampStart] and
         * [rampEnd] (source times), then back to normal, eased.
         */
        public fun speedRamp(
            sourceDuration: Rational,
            rampStart: Rational,
            rampEnd: Rational,
            slowSpeed: Double,
            easing: RemapEasing = RemapEasing.EASE_IN_OUT,
        ): TimeRemap {
            require(slowSpeed > 0.0) { "slowSpeed must be positive" }
            require(rampEnd > rampStart) { "ramp end must follow start" }
            val rampSource = (rampEnd - rampStart).toDouble()
            val rampOutput = rampSource / slowSpeed
            val outRampEnd = rampStart.toDouble() + rampOutput
            val tailSource = sourceDuration.toDouble() - rampEnd.toDouble()
            val outEnd = outRampEnd + tailSource

            fun seconds(value: Double): Rational = Rational.fromMillis(Math.round(value * 1000.0))
            return TimeRemap(
                listOf(
                    RemapKeyframe(Rational.ZERO, Rational.ZERO, easing),
                    RemapKeyframe(rampStart, rampStart, easing),
                    RemapKeyframe(seconds(outRampEnd), rampEnd, easing),
                    RemapKeyframe(seconds(outEnd), sourceDuration),
                ),
            )
        }

        /** Boomerang: forward then reverse over [sourceDuration]. */
        public fun boomerang(
            sourceDuration: Rational,
            easing: RemapEasing = RemapEasing.EASE_IN_OUT,
        ): TimeRemap =
            TimeRemap(
                listOf(
                    RemapKeyframe(Rational.ZERO, Rational.ZERO, easing),
                    RemapKeyframe(sourceDuration, sourceDuration, easing),
                    RemapKeyframe(
                        sourceDuration * 2L,
                        Rational.ZERO,
                    ),
                ),
            )
    }
}
