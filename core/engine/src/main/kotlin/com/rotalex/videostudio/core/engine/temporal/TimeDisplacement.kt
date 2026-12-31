package com.rotalex.videostudio.core.engine.temporal

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** How out-of-range displaced times are handled. */
enum class TimeEdgeMode { CLAMP, LOOP, PING_PONG, HOLD_TRANSPARENT }

/**
 * Time displacement and time remapping.
 *
 * A displacement map assigns each pixel a time offset (from a gradient,
 * luma, or authored map), so different parts of the frame show different
 * moments: slit-scan, rolling shutter, wave-through-time. Remapping is
 * the global version: one curve from output time to source time, with
 * speed derived analytically. Both are pure functions of time, keeping
 * random access and determinism intact.
 */
object TimeDisplacement {
    /**
     * Source time for a pixel whose displacement value is [mapValue] in
     * 0..1, at output time [outputMs], displacing up to [maxDisplacementMs]
     * into the past (positive) or future (negative).
     */
    fun displacedTimeMs(
        outputMs: Long,
        mapValue: Double,
        maxDisplacementMs: Long,
    ): Long {
        val value = mapValue.coerceIn(0.0, 1.0)
        return outputMs - (value * maxDisplacementMs).toLong()
    }

    /** Applies [edgeMode] to a source time within [0, durationMs]. */
    fun applyEdgeMode(
        timeMs: Long,
        durationMs: Long,
        mode: TimeEdgeMode,
    ): Long? {
        require(durationMs >= 0L) { "duration must be >= 0" }
        if (durationMs == 0L) return 0L
        return when (mode) {
            TimeEdgeMode.CLAMP -> timeMs.coerceIn(0L, durationMs)
            TimeEdgeMode.HOLD_TRANSPARENT -> if (timeMs in 0..durationMs) timeMs else null
            TimeEdgeMode.LOOP -> ((timeMs % (durationMs + 1)) + durationMs + 1) % (durationMs + 1)
            TimeEdgeMode.PING_PONG -> {
                val period = durationMs * 2
                val phase = ((timeMs % period) + period) % period
                if (phase <= durationMs) phase else period - phase
            }
        }
    }

    /**
     * Builds a displacement map from luma values: bright areas lag more
     * (or less, with [invert]). Output values are 0..1.
     */
    fun mapFromLuma(
        luma: FloatArray,
        invert: Boolean = false,
        gamma: Double = 1.0,
    ): FloatArray {
        require(gamma > 0.0) { "gamma must be positive" }
        return FloatArray(luma.size) { i ->
            val value = Math.pow(luma[i].toDouble().coerceIn(0.0, 1.0), gamma)
            (if (invert) 1.0 - value else value).toFloat()
        }
    }

    /** Linear gradient displacement map across the frame. */
    fun gradientMap(
        width: Int,
        height: Int,
        horizontal: Boolean = true,
        reverse: Boolean = false,
    ): FloatArray {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        val out = FloatArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val t =
                    if (horizontal) {
                        if (width == 1) 0.0 else x.toDouble() / (width - 1)
                    } else {
                        if (height == 1) 0.0 else y.toDouble() / (height - 1)
                    }
                out[y * width + x] = (if (reverse) 1.0 - t else t).toFloat()
            }
        }
        return out
    }

    /** Radial displacement map: centre 0, corners 1. */
    fun radialMap(
        width: Int,
        height: Int,
        centerX: Double = 0.5,
        centerY: Double = 0.5,
    ): FloatArray {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        val cx = centerX * (width - 1)
        val cy = centerY * (height - 1)
        val maxDist =
            max(
                max(kotlin.math.hypot(cx, cy), kotlin.math.hypot(width - 1 - cx, cy)),
                max(kotlin.math.hypot(cx, height - 1 - cy), kotlin.math.hypot(width - 1 - cx, height - 1 - cy)),
            )
        val out = FloatArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                out[y * width + x] =
                    if (maxDist == 0.0) {
                        0f
                    } else {
                        (kotlin.math.hypot(x - cx, y - cy) / maxDist).toFloat()
                    }
            }
        }
        return out
    }

    /**
     * Distinct source frames a displaced render at [outputFrame] needs,
     * given the map's value range. The scheduler uses this to prefetch.
     */
    fun requiredSourceFrames(
        outputFrame: Int,
        map: FloatArray,
        maxDisplacementFrames: Int,
    ): IntRange {
        if (map.isEmpty()) return outputFrame..outputFrame
        val minValue = map.min()
        val maxValue = map.max()
        val latest = outputFrame - floor(minValue * maxDisplacementFrames).toInt()
        val earliest = outputFrame - floor(maxValue * maxDisplacementFrames).toInt()
        return min(earliest, latest)..max(earliest, latest)
    }
}

/** One keyframe of a time-remap curve: output time -> source time. */
data class RemapKeyframe(
    val outputMs: Long,
    val sourceMs: Long,
)

/**
 * Piecewise-linear time remap (speed ramping). Speed between keyframes is
 * constant; [speedAt] reports it so audio pitch/tempo can follow.
 * Freeze frames are segments with equal source times.
 */
class TimeRemap(
    keyframes: List<RemapKeyframe>,
) {
    /** Keyframes sorted by output time. */
    val keyframes: List<RemapKeyframe> = keyframes.sortedBy { it.outputMs }

    init {
        require(this.keyframes.isNotEmpty()) { "at least one keyframe required" }
        require(this.keyframes.zipWithNext().all { (a, b) -> b.outputMs > a.outputMs }) {
            "keyframe output times must strictly increase"
        }
    }

    /** Source time shown at [outputMs]; clamps outside the keyframe range. */
    fun sourceTimeAt(outputMs: Long): Long {
        if (outputMs <= keyframes.first().outputMs) return keyframes.first().sourceMs
        if (outputMs >= keyframes.last().outputMs) return keyframes.last().sourceMs
        val segment = segmentAt(outputMs)
        val a = keyframes[segment]
        val b = keyframes[segment + 1]
        val t = (outputMs - a.outputMs).toDouble() / (b.outputMs - a.outputMs)
        return a.sourceMs + ((b.sourceMs - a.sourceMs) * t).toLong()
    }

    /** Playback speed (source ms per output ms) at [outputMs]. */
    fun speedAt(outputMs: Long): Double {
        if (keyframes.size < 2) return 1.0
        val clamped = outputMs.coerceIn(keyframes.first().outputMs, keyframes.last().outputMs - 1)
        val segment = segmentAt(clamped)
        val a = keyframes[segment]
        val b = keyframes[segment + 1]
        return (b.sourceMs - a.sourceMs).toDouble() / (b.outputMs - a.outputMs)
    }

    /** True when [outputMs] falls in a freeze segment. */
    fun isFrozenAt(outputMs: Long): Boolean = abs(speedAt(outputMs)) < 1e-9

    /** True when any segment plays backwards. */
    val hasReverse: Boolean get() = keyframes.zipWithNext().any { (a, b) -> b.sourceMs < a.sourceMs }

    /** Total output duration covered by the curve. */
    val outputDurationMs: Long get() = keyframes.last().outputMs - keyframes.first().outputMs

    /** Source range covered (min to max source time). */
    val sourceRangeMs: LongRange get() =
        keyframes.minOf { it.sourceMs }..keyframes.maxOf { it.sourceMs }

    /**
     * Inverse mapping: first output time showing [sourceMs], or null when
     * the source moment is never shown (skipped by a jump cut).
     */
    fun outputTimeFor(sourceMs: Long): Long? {
        for ((a, b) in keyframes.zipWithNext()) {
            val low = min(a.sourceMs, b.sourceMs)
            val high = max(a.sourceMs, b.sourceMs)
            if (sourceMs in low..high) {
                if (a.sourceMs == b.sourceMs) return a.outputMs
                val t = (sourceMs - a.sourceMs).toDouble() / (b.sourceMs - a.sourceMs)
                return a.outputMs + ((b.outputMs - a.outputMs) * t).toLong()
            }
        }
        return null
    }

    private fun segmentAt(outputMs: Long): Int {
        var low = 0
        var high = keyframes.size - 2
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (keyframes[mid].outputMs <= outputMs) low = mid else high = mid - 1
        }
        return low
    }

    companion object {
        /** Constant-speed remap. */
        fun constantSpeed(
            speed: Double,
            outputDurationMs: Long,
            sourceStartMs: Long = 0L,
        ): TimeRemap =
            TimeRemap(
                listOf(
                    RemapKeyframe(0L, sourceStartMs),
                    RemapKeyframe(outputDurationMs, sourceStartMs + (outputDurationMs * speed).toLong()),
                ),
            )

        /** Freeze frame held for [holdMs] then normal speed. */
        fun freezeThenPlay(
            freezeSourceMs: Long,
            holdMs: Long,
            playMs: Long,
        ): TimeRemap =
            TimeRemap(
                listOf(
                    RemapKeyframe(0L, freezeSourceMs),
                    RemapKeyframe(holdMs, freezeSourceMs),
                    RemapKeyframe(holdMs + playMs, freezeSourceMs + playMs),
                ),
            )
    }
}

/**
 * Rolling-shutter simulation: each row is exposed [rowDelayMs] after the
 * previous, so fast motion skews. Returns per-row source times.
 */
object RollingShutter {
    /** Source time for row [y] of [height] at output time [outputMs]. */
    fun rowTimeMs(
        outputMs: Long,
        y: Int,
        height: Int,
        readoutMs: Long,
    ): Long {
        require(height > 0 && y in 0 until height) { "row out of range" }
        val fraction = if (height == 1) 0.0 else y.toDouble() / (height - 1)
        return outputMs + (fraction * readoutMs).toLong()
    }

    /** Horizontal skew in pixels for an object moving at [velocityPxPerSec]. */
    fun skewPx(
        velocityPxPerSec: Double,
        readoutMs: Long,
    ): Double = velocityPxPerSec * readoutMs / 1000.0
}
