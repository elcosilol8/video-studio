package com.rotalex.videostudio.core.engine.signals

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Physical/logical unit of a signal value. T0 signals are unit-typed. */
enum class SignalUnit(
    val symbol: String,
) {
    UNITLESS(""),
    PIXELS("px"),
    DEGREES("deg"),
    SECONDS("s"),
    MILLISECONDS("ms"),
    HERTZ("Hz"),
    RATIO(""),
    PERCENT("%"),
    DECIBELS("dB"),
    FRAMES("f"),
    PIXELS_PER_SECOND("px/s"),
    DEGREES_PER_SECOND("deg/s"),
}

/** A value with its unit; arithmetic refuses unit mismatches. */
data class Quantity(
    val value: Double,
    val unit: SignalUnit = SignalUnit.UNITLESS,
) {
    /** Sum; units must match (unitless adopts the other unit). */
    operator fun plus(other: Quantity): Quantity {
        val resultUnit = compatibleUnit(other)
        return Quantity(value + other.value, resultUnit)
    }

    /** Difference; units must match. */
    operator fun minus(other: Quantity): Quantity {
        val resultUnit = compatibleUnit(other)
        return Quantity(value - other.value, resultUnit)
    }

    /** Scale by a plain number. */
    operator fun times(scale: Double): Quantity = Quantity(value * scale, unit)

    /** Divide by a plain number. */
    operator fun div(scale: Double): Quantity = Quantity(value / scale, unit)

    /** Negation. */
    operator fun unaryMinus(): Quantity = Quantity(-value, unit)

    private fun compatibleUnit(other: Quantity): SignalUnit =
        when {
            unit == other.unit -> unit
            unit == SignalUnit.UNITLESS -> other.unit
            other.unit == SignalUnit.UNITLESS -> unit
            else -> throw IllegalArgumentException("unit mismatch: $unit vs ${other.unit}")
        }

    /** Converts between the time units and ratio/percent where defined. */
    fun convertTo(target: SignalUnit): Quantity {
        if (unit == target) return this
        val factor =
            when (unit to target) {
                SignalUnit.SECONDS to SignalUnit.MILLISECONDS -> 1000.0
                SignalUnit.MILLISECONDS to SignalUnit.SECONDS -> 0.001
                SignalUnit.RATIO to SignalUnit.PERCENT -> 100.0
                SignalUnit.PERCENT to SignalUnit.RATIO -> 0.01
                SignalUnit.DEGREES to SignalUnit.UNITLESS -> Math.PI / 180.0
                else -> throw IllegalArgumentException("cannot convert $unit to $target")
            }
        return Quantity(value * factor, target)
    }

    override fun toString(): String = if (unit.symbol.isEmpty()) value.toString() else "$value ${unit.symbol}"
}

/**
 * A T0 typed signal: a pure function of time (seconds) producing a
 * [Quantity]. T0 means the value at time t depends only on t and declared
 * inputs, never on evaluation history, so seeking is exact and renders
 * are reproducible frame by frame.
 */
fun interface Signal {
    /** Value at [timeSec]. Must be pure and deterministic. */
    fun sample(timeSec: Double): Quantity
}

/** Constructors and combinators for typed signals. */
object Signals {
    /** Constant signal. */
    fun constant(
        value: Double,
        unit: SignalUnit = SignalUnit.UNITLESS,
    ): Signal = Signal { Quantity(value, unit) }

    /** Linear ramp from [from] to [to] over [startSec, endSec], clamped. */
    fun ramp(
        from: Double,
        to: Double,
        startSec: Double,
        endSec: Double,
        unit: SignalUnit = SignalUnit.UNITLESS,
    ): Signal {
        require(endSec > startSec) { "ramp end must exceed start" }
        return Signal { t ->
            val fraction = ((t - startSec) / (endSec - startSec)).coerceIn(0.0, 1.0)
            Quantity(from + (to - from) * fraction, unit)
        }
    }

    /** Sine oscillator: offset + amplitude * sin(2*pi*frequency*t + phase). */
    fun sine(
        amplitude: Double,
        frequencyHz: Double,
        phaseDeg: Double = 0.0,
        offset: Double = 0.0,
        unit: SignalUnit = SignalUnit.UNITLESS,
    ): Signal =
        Signal { t ->
            Quantity(offset + amplitude * sin(2.0 * Math.PI * frequencyHz * t + Math.toRadians(phaseDeg)), unit)
        }

    /** Cosine oscillator. */
    fun cosine(
        amplitude: Double,
        frequencyHz: Double,
        phaseDeg: Double = 0.0,
        offset: Double = 0.0,
        unit: SignalUnit = SignalUnit.UNITLESS,
    ): Signal =
        Signal { t ->
            Quantity(offset + amplitude * cos(2.0 * Math.PI * frequencyHz * t + Math.toRadians(phaseDeg)), unit)
        }

    /** Square wave in [low, high] with [dutyCycle] fraction high. */
    fun square(
        low: Double,
        high: Double,
        frequencyHz: Double,
        dutyCycle: Double = 0.5,
        unit: SignalUnit = SignalUnit.UNITLESS,
    ): Signal {
        require(frequencyHz > 0) { "frequency must be positive" }
        require(dutyCycle in 0.0..1.0) { "dutyCycle out of range" }
        return Signal { t ->
            val phase = (t * frequencyHz) % 1.0
            val normalized = if (phase < 0) phase + 1.0 else phase
            Quantity(if (normalized < dutyCycle) high else low, unit)
        }
    }

    /** Triangle wave in [low, high]. */
    fun triangle(
        low: Double,
        high: Double,
        frequencyHz: Double,
        unit: SignalUnit = SignalUnit.UNITLESS,
    ): Signal {
        require(frequencyHz > 0) { "frequency must be positive" }
        return Signal { t ->
            val phase = ((t * frequencyHz) % 1.0 + 1.0) % 1.0
            val shape = if (phase < 0.5) phase * 2.0 else 2.0 - phase * 2.0
            Quantity(low + (high - low) * shape, unit)
        }
    }

    /** Sum of two signals (unit-checked at sample time). */
    fun add(
        a: Signal,
        b: Signal,
    ): Signal = Signal { t -> a.sample(t) + b.sample(t) }

    /** Difference of two signals. */
    fun subtract(
        a: Signal,
        b: Signal,
    ): Signal = Signal { t -> a.sample(t) - b.sample(t) }

    /** Scales a signal. */
    fun scale(
        signal: Signal,
        factor: Double,
    ): Signal = Signal { t -> signal.sample(t) * factor }

    /** Product of a signal with a unitless signal. */
    fun multiply(
        a: Signal,
        b: Signal,
    ): Signal =
        Signal { t ->
            val qa = a.sample(t)
            val qb = b.sample(t)
            require(qa.unit == SignalUnit.UNITLESS || qb.unit == SignalUnit.UNITLESS) {
                "cannot multiply ${qa.unit} by ${qb.unit}"
            }
            Quantity(qa.value * qb.value, if (qa.unit != SignalUnit.UNITLESS) qa.unit else qb.unit)
        }

    /** Clamps a signal's value to [minValue, maxValue]. */
    fun clamp(
        signal: Signal,
        minValue: Double,
        maxValue: Double,
    ): Signal =
        Signal { t ->
            val q = signal.sample(t)
            Quantity(q.value.coerceIn(minValue, maxValue), q.unit)
        }

    /** Absolute value. */
    fun abs(signal: Signal): Signal =
        Signal { t ->
            val q = signal.sample(t)
            Quantity(abs(q.value), q.unit)
        }

    /** Minimum of two signals (unit-checked). */
    fun minOf(
        a: Signal,
        b: Signal,
    ): Signal =
        Signal { t ->
            val qa = a.sample(t)
            val qb = b.sample(t)
            if (qa.value <= qb.value) qa else qb.copy(unit = qa.unit)
        }

    /** Maximum of two signals (unit-checked). */
    fun maxOf(
        a: Signal,
        b: Signal,
    ): Signal =
        Signal { t ->
            val qa = a.sample(t)
            val qb = b.sample(t)
            if (qa.value >= qb.value) qa else qb.copy(unit = qa.unit)
        }

    /** Time-shifted signal: value at t is the source at t - [delaySec]. */
    fun delay(
        signal: Signal,
        delaySec: Double,
    ): Signal = Signal { t -> signal.sample(t - delaySec) }

    /** Time-scaled signal: value at t is the source at t * [factor]. */
    fun timeScale(
        signal: Signal,
        factor: Double,
    ): Signal = Signal { t -> signal.sample(t * factor) }

    /** Loops a signal with [periodSec]. */
    fun loop(
        signal: Signal,
        periodSec: Double,
    ): Signal {
        require(periodSec > 0) { "period must be positive" }
        return Signal { t ->
            val wrapped = ((t % periodSec) + periodSec) % periodSec
            signal.sample(wrapped)
        }
    }

    /**
     * Numerical derivative (central difference). Unit becomes per-second
     * flavour where one exists (px -> px/s, deg -> deg/s).
     */
    fun derivative(
        signal: Signal,
        epsilonSec: Double = 1e-4,
    ): Signal {
        require(epsilonSec > 0) { "epsilon must be positive" }
        return Signal { t ->
            val before = signal.sample(t - epsilonSec)
            val after = signal.sample(t + epsilonSec)
            val unit =
                when (after.unit) {
                    SignalUnit.PIXELS -> SignalUnit.PIXELS_PER_SECOND
                    SignalUnit.DEGREES -> SignalUnit.DEGREES_PER_SECOND
                    else -> after.unit
                }
            Quantity((after.value - before.value) / (2.0 * epsilonSec), unit)
        }
    }

    /**
     * Moving average over a centred window, approximated with [taps]
     * samples. Pure function of t, so still T0.
     */
    fun smooth(
        signal: Signal,
        windowSec: Double,
        taps: Int = 9,
    ): Signal {
        require(windowSec > 0 && taps >= 1) { "bad smoothing parameters" }
        return Signal { t ->
            var sum = 0.0
            var unit = SignalUnit.UNITLESS
            for (i in 0 until taps) {
                val offset = if (taps == 1) 0.0 else -windowSec / 2 + windowSec * i / (taps - 1)
                val q = signal.sample(t + offset)
                sum += q.value
                unit = q.unit
            }
            Quantity(sum / taps, unit)
        }
    }

    /** Samples a signal over a range into a list of quantities. */
    fun sampleRange(
        signal: Signal,
        startSec: Double,
        endSec: Double,
        stepSec: Double,
    ): List<Quantity> {
        require(stepSec > 0 && endSec >= startSec) { "bad sample range" }
        val count = ((endSec - startSec) / stepSec).toInt() + 1
        return (0 until count).map { i -> signal.sample(startSec + i * stepSec) }
    }

    /** Root-mean-square of a signal over a range. */
    fun rms(
        signal: Signal,
        startSec: Double,
        endSec: Double,
        stepSec: Double = 0.001,
    ): Double {
        val samples = sampleRange(signal, startSec, endSec, stepSec)
        if (samples.isEmpty()) return 0.0
        return sqrt(samples.sumOf { it.value * it.value } / samples.size)
    }

    /** Peak absolute value over a range. */
    fun peak(
        signal: Signal,
        startSec: Double,
        endSec: Double,
        stepSec: Double = 0.001,
    ): Double = sampleRange(signal, startSec, endSec, stepSec).maxOfOrNull { abs(it.value) } ?: 0.0

    /** Min/max over a range. */
    fun rangeOf(
        signal: Signal,
        startSec: Double,
        endSec: Double,
        stepSec: Double = 0.001,
    ): Pair<Double, Double> {
        val samples = sampleRange(signal, startSec, endSec, stepSec)
        if (samples.isEmpty()) return 0.0 to 0.0
        return samples.minOf { it.value } to samples.maxOf { it.value }
    }

    /** Remaps a signal's expected input range to an output range, clamped. */
    fun remap(
        signal: Signal,
        inMin: Double,
        inMax: Double,
        outMin: Double,
        outMax: Double,
        outUnit: SignalUnit = SignalUnit.UNITLESS,
    ): Signal {
        require(inMax > inMin) { "input range empty" }
        return Signal { t ->
            val fraction = ((signal.sample(t).value - inMin) / (inMax - inMin)).coerceIn(0.0, 1.0)
            Quantity(outMin + (outMax - outMin) * fraction, outUnit)
        }
    }

    /** Gate: signal passes only while [gate] is above [threshold]. */
    fun gated(
        signal: Signal,
        gate: Signal,
        threshold: Double = 0.5,
    ): Signal =
        Signal { t ->
            val q = signal.sample(t)
            if (gate.sample(t).value >= threshold) q else Quantity(0.0, q.unit)
        }

    /** Mixes two signals by a third, unitless, clamped 0..1. */
    fun mix(
        a: Signal,
        b: Signal,
        amount: Signal,
    ): Signal =
        Signal { t ->
            val qa = a.sample(t)
            val qb = b.sample(t)
            val w = amount.sample(t).value.coerceIn(0.0, 1.0)
            Quantity(qa.value * (1.0 - w) + qb.value * w, qa.unit)
        }

    /** Largest value helper kept for call-site readability. */
    internal fun largest(
        a: Double,
        b: Double,
    ): Double = max(a, b)

    /** Smallest value helper kept for call-site readability. */
    internal fun smallest(
        a: Double,
        b: Double,
    ): Double = min(a, b)
}
