package com.rotalex.videostudio.core.engine.character2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic seeded RNG (SplitMix64 + xoshiro-style output). Procedural
 * face motion must be identical on every render of the same frame, in any
 * chunk order — so randomness comes from hashing (seed, index), never
 * from a shared mutable generator.
 */
public class SeededRandom(
    public val seed: Long,
) {
    /** Hash of (seed, index) to a uniform double in [0, 1). */
    public fun unitAt(index: Long): Double {
        var z = seed + index * -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        z = z xor (z ushr 31)
        return (z ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    /** Uniform double in [min, max) for (seed, index). */
    public fun rangeAt(
        index: Long,
        min: Double,
        max: Double,
    ): Double = min + unitAt(index) * (max - min)

    /** Approximately normal sample (sum of uniforms) for (seed, index). */
    public fun gaussianAt(index: Long): Double {
        var sum = 0.0
        for (i in 0 until 4) sum += unitAt(index * 4 + i)
        return (sum - 2.0) / 2.0 // mean 0, roughly unit spread
    }

    /** Smooth value noise: interpolated hashed lattice points. */
    public fun noise1D(
        time: Double,
        frequency: Double = 1.0,
    ): Double {
        val scaled = time * frequency
        val base = kotlin.math.floor(scaled).toLong()
        val fraction = scaled - base
        val smooth = fraction * fraction * (3.0 - 2.0 * fraction)
        val a = unitAt(base) * 2.0 - 1.0
        val b = unitAt(base + 1) * 2.0 - 1.0
        return a + (b - a) * smooth
    }

    /** Fractal noise, [octaves] layers of [noise1D]. */
    public fun fbm1D(
        time: Double,
        octaves: Int = 3,
        frequency: Double = 1.0,
    ): Double {
        var sum = 0.0
        var amplitude = 1.0
        var totalAmplitude = 0.0
        var currentFrequency = frequency
        repeat(octaves) {
            sum += noise1D(time, currentFrequency) * amplitude
            totalAmplitude += amplitude
            amplitude *= 0.5
            currentFrequency *= 2.0
        }
        return if (totalAmplitude > 0) sum / totalAmplitude else 0.0
    }
}

/** Blink behaviour parameters. */
public data class BlinkSettings(
    public val meanIntervalSeconds: Double = 3.4,
    public val intervalJitterSeconds: Double = 1.6,
    public val closeDurationSeconds: Double = 0.07,
    public val holdDurationSeconds: Double = 0.03,
    public val openDurationSeconds: Double = 0.11,
    public val doubleBlinkChance: Double = 0.12,
    public val seed: Long = 1L,
) {
    init {
        require(meanIntervalSeconds > 0.5) { "blink interval too short" }
        require(closeDurationSeconds > 0 && openDurationSeconds > 0) {
            "blink durations must be positive"
        }
    }

    public val totalDuration: Double
        get() = closeDurationSeconds + holdDurationSeconds + openDurationSeconds
}

/**
 * Procedural blink schedule: blink start times are generated from the
 * seed by cumulative intervals, so [closureAt] is a pure function of
 * time (seekable, chunk-safe). Closure 0 = open, 1 = fully closed.
 */
public class BlinkTrack(
    private val settings: BlinkSettings = BlinkSettings(),
) {
    private val random = SeededRandom(settings.seed * 31L + 7L)
    private val cachedStarts = ArrayList<Double>()
    private var nextIndex = 0L
    private var nextStart = firstStart()

    private fun firstStart(): Double = settings.meanIntervalSeconds * (0.4 + random.unitAt(0) * 0.8)

    private fun intervalFor(index: Long): Double {
        val jitter =
            (random.unitAt(index * 2 + 1) * 2.0 - 1.0) *
                settings.intervalJitterSeconds
        return maxOf(0.6, settings.meanIntervalSeconds + jitter)
    }

    /** Blink start times up to [timeSeconds] (generated lazily, cached). */
    public fun startsUpTo(timeSeconds: Double): List<Double> {
        while (nextStart <= timeSeconds + settings.totalDuration) {
            cachedStarts.add(nextStart)
            // Occasional double blink: a second blink shortly after.
            if (random.unitAt(nextIndex * 2 + 2) < settings.doubleBlinkChance) {
                cachedStarts.add(nextStart + settings.totalDuration + 0.12)
            }
            nextStart += intervalFor(nextIndex)
            nextIndex++
        }
        return cachedStarts.filter { it <= timeSeconds + settings.totalDuration }
    }

    /** Eyelid closure 0..1 at [timeSeconds]. */
    public fun closureAt(timeSeconds: Double): Double {
        var closure = 0.0
        for (start in startsUpTo(timeSeconds)) {
            val local = timeSeconds - start
            if (local < 0.0 || local > settings.totalDuration) continue
            val value = blinkCurve(local, settings)
            if (value > closure) closure = value
        }
        return closure
    }

    /** Forces a blink at [timeSeconds] in a derived track (event blink). */
    public fun withForcedBlink(timeSeconds: Double): ForcedBlinkTrack = ForcedBlinkTrack(this, listOf(timeSeconds), settings)

    public companion object {
        /** Closure curve for one blink at local time [local]. */
        public fun blinkCurve(
            local: Double,
            settings: BlinkSettings,
        ): Double {
            val close = settings.closeDurationSeconds
            val holdEnd = close + settings.holdDurationSeconds
            val total = settings.totalDuration
            return when {
                local < 0.0 || local > total -> 0.0
                local < close -> easeOutQuad(local / close)
                local < holdEnd -> 1.0
                else -> 1.0 - easeInOutQuad((local - holdEnd) / settings.openDurationSeconds)
            }
        }

        private fun easeOutQuad(t: Double): Double = 1.0 - (1.0 - t) * (1.0 - t)

        private fun easeInOutQuad(t: Double): Double = if (t < 0.5) 2.0 * t * t else 1.0 - ((-2.0 * t + 2.0).let { it * it }) / 2.0
    }
}

/** Blink track with extra event-driven blinks (surprise, emphasis). */
public class ForcedBlinkTrack(
    private val base: BlinkTrack,
    private val forcedStarts: List<Double>,
    private val settings: BlinkSettings,
) {
    public fun closureAt(timeSeconds: Double): Double {
        var closure = base.closureAt(timeSeconds)
        for (start in forcedStarts) {
            val value = BlinkTrack.blinkCurve(timeSeconds - start, settings)
            if (value > closure) closure = value
        }
        return closure
    }
}

/** Gaze target: direction in character space plus attention weight. */
public data class GazeTarget(
    public val direction: Point2,
    public val weight: Double = 1.0,
)

/**
 * Procedural gaze: saccades between attention targets with smooth pursuit
 * and micro-jitter. Like blinking, the schedule derives from the seed so
 * evaluation is a pure function of time. Output is a normalised direction
 * (-1..1 on both axes) the eye renderer offsets pupils by.
 */
public class GazeTrack(
    private val settings: GazeSettings = GazeSettings(),
) {
    private val random = SeededRandom(settings.seed * 17L + 3L)

    /** Gaze direction at [timeSeconds], optionally biased to [focus]. */
    public fun directionAt(
        timeSeconds: Double,
        focus: Point2? = null,
    ): Point2 {
        val saccade = saccadeDirection(timeSeconds)
        val jitter =
            Point2(
                random.noise1D(timeSeconds, settings.jitterFrequency) * settings.jitterAmount,
                random.noise1D(timeSeconds + 100.0, settings.jitterFrequency) *
                    settings.jitterAmount,
            )
        var result = saccade + jitter
        if (focus != null) {
            result = result.lerp(focus, settings.focusWeight)
        }
        return Point2(
            result.x.coerceIn(-1.0, 1.0),
            result.y.coerceIn(-1.0, 1.0),
        )
    }

    private fun saccadeDirection(timeSeconds: Double): Point2 {
        val interval = settings.meanSaccadeIntervalSeconds
        val slot = kotlin.math.floor(timeSeconds / interval).toLong()
        val slotStart = slot * interval
        val local = timeSeconds - slotStart
        val from = targetForSlot(slot - 1)
        val to = targetForSlot(slot)
        val moveDuration = settings.saccadeDurationSeconds
        if (local >= moveDuration) return to
        // Saccades are fast with a slight overshoot settle.
        val t = (local / moveDuration).coerceIn(0.0, 1.0)
        val eased = 1.0 - exp(-6.0 * t) * cos(t * PI * 0.5)
        return from.lerp(to, eased.coerceIn(0.0, 1.0))
    }

    private fun targetForSlot(slot: Long): Point2 {
        // Most saccades return near centre; occasional glances go wide.
        val wide = random.unitAt(slot * 3) < settings.wideGlanceChance
        val range = if (wide) 0.9 else 0.45
        return Point2(
            (random.unitAt(slot * 3 + 1) * 2.0 - 1.0) * range,
            (random.unitAt(slot * 3 + 2) * 2.0 - 1.0) * range * 0.6,
        )
    }
}

/** Gaze behaviour parameters. */
public data class GazeSettings(
    public val meanSaccadeIntervalSeconds: Double = 1.8,
    public val saccadeDurationSeconds: Double = 0.06,
    public val wideGlanceChance: Double = 0.18,
    public val jitterAmount: Double = 0.015,
    public val jitterFrequency: Double = 2.5,
    public val focusWeight: Double = 0.75,
    public val seed: Long = 1L,
)

/** Breathing parameters: rate varies with exertion/emotion. */
public data class BreathingSettings(
    public val breathsPerMinute: Double = 14.0,
    public val depth: Double = 1.0,
    public val seed: Long = 1L,
) {
    init {
        require(breathsPerMinute in 4.0..60.0) { "breath rate out of range" }
    }
}

/**
 * Procedural breathing: chest rise 0..1 from a shaped sine with slight
 * rate/depth noise. Phase is integrated analytically via the noise
 * integral approximation (phase modulation), keeping it seekable.
 */
public class BreathingTrack(
    private val settings: BreathingSettings = BreathingSettings(),
) {
    private val random = SeededRandom(settings.seed * 13L + 5L)

    /** Chest rise 0..1 (0 = exhaled, 1 = full inhale) at [timeSeconds]. */
    public fun riseAt(timeSeconds: Double): Double {
        val baseFrequency = settings.breathsPerMinute / 60.0
        val phaseModulation = random.noise1D(timeSeconds, 0.05) * 0.35
        val phase = 2.0 * PI * baseFrequency * timeSeconds + phaseModulation
        // Inhale faster than exhale: warp the sine.
        val sine = sin(phase)
        val shaped =
            if (sine > 0) {
                sin(phase * 0.5).let { it * it }
            } else {
                -sin(-phase * 0.35).let { it * it } * 0.4
            }
        val depthNoise = 1.0 + random.noise1D(timeSeconds + 50.0, 0.08) * 0.18
        return ((shaped * 0.5 + 0.5) * settings.depth * depthNoise).coerceIn(0.0, 1.0)
    }

    /** Shoulder/head bob offset in design pixels for [amplitude]. */
    public fun bobOffsetAt(
        timeSeconds: Double,
        amplitude: Double = 3.0,
    ): Double = -riseAt(timeSeconds) * amplitude

    /** Breath phase name for animation state decisions. */
    public fun isInhaling(timeSeconds: Double): Boolean {
        val epsilon = 0.02
        return riseAt(timeSeconds + epsilon) > riseAt(timeSeconds - epsilon)
    }
}

/** Brow/eyelid expression offsets driven by emotion values. */
public data class BrowState(
    public val raise: Double = 0.0, // -1 lowered (angry) .. 1 raised (surprise)
    public val innerAngle: Double = 0.0, // -1 sad slope .. 1 angry slope
    public val eyelidOpenness: Double = 1.0,
) {
    public fun lerp(
        other: BrowState,
        t: Double,
    ): BrowState =
        BrowState(
            raise + (other.raise - raise) * t,
            innerAngle + (other.innerAngle - innerAngle) * t,
            eyelidOpenness + (other.eyelidOpenness - eyelidOpenness) * t,
        )

    public companion object {
        public val NEUTRAL: BrowState = BrowState()
        public val SURPRISED: BrowState = BrowState(1.0, 0.0, 1.15)
        public val ANGRY: BrowState = BrowState(-0.8, 1.0, 0.8)
        public val SAD: BrowState = BrowState(0.35, -1.0, 0.75)
        public val HAPPY: BrowState = BrowState(0.25, 0.0, 0.9)
        public val FOCUSED: BrowState = BrowState(-0.35, 0.4, 0.9)
    }
}

/**
 * Full procedural face state at one instant: blink, gaze, breathing and
 * brow combined. The renderer consumes this plus the lip-sync mouth.
 */
public data class ProceduralFaceState(
    public val blinkClosure: Double,
    public val gazeDirection: Point2,
    public val breathRise: Double,
    public val brow: BrowState,
    public val headTiltDegrees: Double,
    public val headBobPixels: Double,
)

/** Combines the procedural tracks into one seekable face evaluator. */
public class ProceduralFace(
    blinkSettings: BlinkSettings = BlinkSettings(),
    gazeSettings: GazeSettings = GazeSettings(),
    breathingSettings: BreathingSettings = BreathingSettings(),
    private val idleSeed: Long = 1L,
) {
    private val blink = BlinkTrack(blinkSettings)
    private val gaze = GazeTrack(gazeSettings)
    private val breathing = BreathingTrack(breathingSettings)
    private val idleRandom = SeededRandom(idleSeed * 7L + 11L)

    /** Face state at [timeSeconds]; [brow] and [gazeFocus] come from acting. */
    public fun stateAt(
        timeSeconds: Double,
        brow: BrowState = BrowState.NEUTRAL,
        gazeFocus: Point2? = null,
        energy: Double = 1.0,
    ): ProceduralFaceState {
        val breath = breathing.riseAt(timeSeconds)
        val headTilt = idleRandom.fbm1D(timeSeconds, 2, 0.12) * 2.2 * energy
        val headBob =
            breathing.bobOffsetAt(timeSeconds, 2.5 * energy) +
                idleRandom.noise1D(timeSeconds + 200.0, 0.3) * 0.8 * energy
        return ProceduralFaceState(
            blinkClosure = blink.closureAt(timeSeconds),
            gazeDirection = gaze.directionAt(timeSeconds, gazeFocus),
            breathRise = breath,
            brow = brow,
            headTiltDegrees = headTilt,
            headBobPixels = headBob,
        )
    }

    /** Eyelid openness combining blink and brow state. */
    public fun eyelidOpennessAt(
        timeSeconds: Double,
        brow: BrowState,
    ): Double = ((1.0 - blink.closureAt(timeSeconds)) * brow.eyelidOpenness).coerceIn(0.0, 1.2)

    public fun blinkTrack(): BlinkTrack = blink

    public fun gazeTrack(): GazeTrack = gaze

    public fun breathingTrack(): BreathingTrack = breathing
}

/** Distance-based blink suppression: people blink less while speaking fast. */
public fun blinkIntervalScale(
    speechRate: Double,
    excitement: Double,
): Double {
    val speechFactor = 1.0 + speechRate.coerceIn(0.0, 1.0) * 0.6
    val excitementFactor = 1.0 - excitement.coerceIn(0.0, 1.0) * 0.35
    return speechFactor * excitementFactor
}

/** Pupil dilation 0..1 from light level and arousal (subtle life cue). */
public fun pupilDilation(
    lightLevel: Double,
    arousal: Double,
): Double {
    val base = 0.55 - lightLevel.coerceIn(0.0, 1.0) * 0.3
    return (base + arousal.coerceIn(0.0, 1.0) * 0.25).coerceIn(0.15, 0.95)
}

/** Checks a face state stays in sane ranges (test/diagnostic helper). */
public fun ProceduralFaceState.isSane(): Boolean =
    blinkClosure in 0.0..1.0 &&
        abs(gazeDirection.x) <= 1.0 &&
        abs(gazeDirection.y) <= 1.0 &&
        breathRise in 0.0..1.0 &&
        headTiltDegrees.isFinite() &&
        headBobPixels.isFinite() &&
        sqrt(headBobPixels * headBobPixels) < 100.0
