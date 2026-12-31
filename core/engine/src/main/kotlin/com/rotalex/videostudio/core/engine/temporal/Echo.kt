package com.rotalex.videostudio.core.engine.temporal

import com.rotalex.videostudio.core.engine.masks.Rgba
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** How echo copies are combined with the current frame. */
enum class EchoOperator { ADD, MAXIMUM, MINIMUM, SCREEN, AVERAGE, COMPOSITE_IN_FRONT, COMPOSITE_BEHIND }

/** Echo (motion trails / onion-skin) parameters. */
data class EchoParams(
    val echoCount: Int = 5,
    val spacingFrames: Int = 1,
    val decay: Double = 0.65,
    val operator: EchoOperator = EchoOperator.COMPOSITE_BEHIND,
    val startOpacity: Double = 1.0,
) {
    init {
        require(echoCount in 0..64) { "echoCount out of range" }
        require(spacingFrames >= 1) { "spacingFrames must be >= 1" }
        require(decay in 0.0..1.0) { "decay must be in 0..1" }
        require(startOpacity in 0.0..1.0) { "startOpacity must be in 0..1" }
    }

    /** Opacity weight of the k-th echo (0 = current frame). */
    fun weight(k: Int): Double = startOpacity * decay.pow(k)

    /** Total temporal span covered, in frames. */
    val spanFrames: Int get() = echoCount * spacingFrames
}

/**
 * Temporal echo: blends a frame with its own past (or future) copies.
 *
 * The engine is deterministic and random-access, so echo is expressed as a
 * pure function over a frame provider: given frame index t, it requests
 * t, t-spacing, t-2*spacing, ... and combines them. No state, no cache
 * invalidation surprises; the scheduler sees the full dependency set via
 * [dependencies].
 */
object Echo {
    /** Frame indices echo at [frame] depends on, current first. */
    fun dependencies(
        frame: Int,
        params: EchoParams,
        direction: Int = -1,
    ): List<Int> {
        require(direction == -1 || direction == 1) { "direction must be -1 or 1" }
        return (0..params.echoCount).map { k -> frame + direction * k * params.spacingFrames }
    }

    /**
     * Combines already-fetched frames. [frames] is current-first; missing
     * frames at timeline edges should simply be omitted by the caller.
     * All frames must have equal pixel counts.
     */
    fun combine(
        frames: List<Array<Rgba>>,
        params: EchoParams,
    ): Array<Rgba> {
        require(frames.isNotEmpty()) { "at least the current frame is required" }
        val size = frames.first().size
        require(frames.all { it.size == size }) { "frame sizes differ" }
        if (frames.size == 1 || params.echoCount == 0) return frames.first().copyOf()
        return Array(size) { pixel ->
            combinePixel(frames.map { it[pixel] }, params)
        }
    }

    /** Combines one pixel across echo copies, current first. */
    fun combinePixel(
        copies: List<Rgba>,
        params: EchoParams,
    ): Rgba {
        require(copies.isNotEmpty()) { "no copies" }
        return when (params.operator) {
            EchoOperator.ADD -> {
                var r = 0f
                var g = 0f
                var b = 0f
                var a = 0f
                for ((k, copy) in copies.withIndex()) {
                    val w = params.weight(k).toFloat()
                    r += copy.r * w
                    g += copy.g * w
                    b += copy.b * w
                    a += copy.a * w
                }
                Rgba(r, g, b, min(1f, a))
            }
            EchoOperator.MAXIMUM ->
                Rgba(
                    copies.maxOf { it.r },
                    copies.maxOf { it.g },
                    copies.maxOf { it.b },
                    copies.maxOf { it.a },
                )
            EchoOperator.MINIMUM ->
                Rgba(
                    copies.minOf { it.r },
                    copies.minOf { it.g },
                    copies.minOf { it.b },
                    copies.minOf { it.a },
                )
            EchoOperator.SCREEN -> {
                var r = 0f
                var g = 0f
                var b = 0f
                var a = 0f
                for ((k, copy) in copies.withIndex()) {
                    val w = params.weight(k).toFloat()
                    r = 1f - (1f - r) * (1f - copy.r * w)
                    g = 1f - (1f - g) * (1f - copy.g * w)
                    b = 1f - (1f - b) * (1f - copy.b * w)
                    a = 1f - (1f - a) * (1f - copy.a * w)
                }
                Rgba(r, g, b, a)
            }
            EchoOperator.AVERAGE -> {
                var totalWeight = 0.0
                var r = 0.0
                var g = 0.0
                var b = 0.0
                var a = 0.0
                for ((k, copy) in copies.withIndex()) {
                    val w = params.weight(k)
                    totalWeight += w
                    r += copy.r * w
                    g += copy.g * w
                    b += copy.b * w
                    a += copy.a * w
                }
                if (totalWeight == 0.0) {
                    copies.first()
                } else {
                    Rgba(
                        (r / totalWeight).toFloat(),
                        (g / totalWeight).toFloat(),
                        (b / totalWeight).toFloat(),
                        (a / totalWeight).toFloat(),
                    )
                }
            }
            EchoOperator.COMPOSITE_BEHIND, EchoOperator.COMPOSITE_IN_FRONT -> {
                // Composite oldest-to-newest (behind) or newest-to-oldest
                // (in front) with decayed alpha: classic motion trail.
                val order =
                    if (params.operator == EchoOperator.COMPOSITE_BEHIND) {
                        copies.indices.reversed()
                    } else {
                        copies.indices
                    }
                var result = Rgba.TRANSPARENT
                for (k in order) {
                    val copy = copies[k]
                    val alpha = (copy.a * params.weight(k)).toFloat().coerceIn(0f, 1f)
                    result = sourceOver(result, copy.copy(a = alpha))
                }
                result
            }
        }
    }

    private fun sourceOver(
        backdrop: Rgba,
        source: Rgba,
    ): Rgba {
        val outA = source.a + backdrop.a * (1f - source.a)
        if (outA == 0f) return Rgba.TRANSPARENT

        fun channel(
            cb: Float,
            cs: Float,
        ): Float = (cs * source.a + cb * backdrop.a * (1f - source.a)) / outA
        return Rgba(channel(backdrop.r, source.r), channel(backdrop.g, source.g), channel(backdrop.b, source.b), outA)
    }

    /**
     * Motion-energy map: per-pixel max absolute luma difference between
     * consecutive copies. Used to mask echo to moving areas only.
     */
    fun motionEnergy(frames: List<Array<Rgba>>): FloatArray {
        require(frames.isNotEmpty()) { "no frames" }
        val size = frames.first().size
        val energy = FloatArray(size)
        for (f in 1 until frames.size) {
            require(frames[f].size == size) { "frame sizes differ" }
            for (i in 0 until size) {
                val delta = abs(frames[f][i].luma - frames[f - 1][i].luma)
                if (delta > energy[i]) energy[i] = delta
            }
        }
        return energy
    }

    /**
     * Strobe / time-slice selection: picks which source frame each output
     * frame shows when [holdFrames] > 1 (posterised motion), with phase.
     */
    fun strobeSourceFrame(
        frame: Int,
        holdFrames: Int,
        phase: Int = 0,
    ): Int {
        require(holdFrames >= 1) { "holdFrames must be >= 1" }
        val shifted = frame - phase
        return phase + (shifted / holdFrames) * holdFrames +
            if (shifted < 0 && shifted % holdFrames != 0) -holdFrames else 0
    }

    /**
     * Frame blending for slow motion: weights of the two source frames
     * bracketing fractional time [tFrames] with shutter [shutterAngleDeg]
     * (180 = half the interval exposed). Returns (indexA, weightA, indexB, weightB)
     * samples to accumulate for motion blur.
     */
    fun shutterSamples(
        tFrames: Double,
        shutterAngleDeg: Double,
        samples: Int,
    ): List<Pair<Double, Double>> {
        require(samples >= 1) { "samples must be >= 1" }
        require(shutterAngleDeg in 0.0..360.0) { "shutter angle out of range" }
        if (samples == 1 || shutterAngleDeg == 0.0) return listOf(tFrames to 1.0)
        val span = shutterAngleDeg / 360.0
        val start = tFrames - span / 2
        val weight = 1.0 / samples
        return (0 until samples).map { i ->
            val t = start + span * (i + 0.5) / samples
            t to weight
        }
    }

    /** Accumulates weighted frame samples (motion blur / frame blending). */
    fun accumulate(samples: List<Pair<Array<Rgba>, Double>>): Array<Rgba> {
        require(samples.isNotEmpty()) { "no samples" }
        val size = samples.first().first.size
        val totalWeight = samples.sumOf { it.second }
        require(totalWeight > 0.0) { "weights must sum positive" }
        return Array(size) { pixel ->
            var r = 0.0
            var g = 0.0
            var b = 0.0
            var a = 0.0
            for ((frame, weight) in samples) {
                val color = frame[pixel]
                r += color.r * weight
                g += color.g * weight
                b += color.b * weight
                a += color.a * weight
            }
            Rgba(
                (r / totalWeight).toFloat(),
                (g / totalWeight).toFloat(),
                (b / totalWeight).toFloat(),
                (a / totalWeight).toFloat(),
            )
        }
    }

    /** Peak trail brightness factor for ADD echo (for exposure planning). */
    fun peakGain(params: EchoParams): Double = (0..params.echoCount).sumOf { params.weight(it) }

    /** Echo count needed for the trail to decay below [threshold]. */
    fun echoesToDecay(
        decay: Double,
        threshold: Double = 0.01,
    ): Int {
        require(decay in 0.0..1.0 && threshold > 0.0) { "bad decay/threshold" }
        if (decay >= 1.0) return Int.MAX_VALUE
        if (decay == 0.0) return 1
        var k = 0
        var weight = 1.0
        while (weight > threshold && k < 10_000) {
            weight *= decay
            k++
        }
        return max(1, k)
    }
}
