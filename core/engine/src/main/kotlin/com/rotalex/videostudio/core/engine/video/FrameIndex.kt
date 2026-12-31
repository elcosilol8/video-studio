package com.rotalex.videostudio.core.engine.video

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Deterministic video frame index (number 70, VideoLayer).
 *
 * All times are exact rationals (numerator/denominator seconds) so frame
 * selection never depends on floating point rounding: the same timestamp
 * always selects the same frame on every machine. The index stores
 * presentation timestamps, keyframe flags and GOP structure, and answers
 * seek plans (nearest keyframe + decode-forward count) and CFR conversion
 * (which source frame feeds each output tick, with drop/duplicate marks).
 */

/** Exact rational number, normalized, denominator positive. */
public data class Rational(
    public val numerator: Long,
    public val denominator: Long,
) : Comparable<Rational> {
    init {
        require(denominator != 0L) { "denominator must not be zero" }
    }

    /** Reduced form with positive denominator. */
    public fun normalized(): Rational {
        if (numerator == 0L) return ZERO
        val g = gcd(abs(numerator), abs(denominator))
        val sign = if (denominator < 0) -1L else 1L
        return Rational(sign * numerator / g, abs(denominator) / g)
    }

    /** Value as Double (display/measurement only, never for selection). */
    public fun toDouble(): Double = numerator.toDouble() / denominator

    /** Value in milliseconds, rounded half-up. */
    public fun toMillisRounded(): Long = Math.round(numerator.toDouble() * 1000.0 / denominator)

    /** Value in microseconds, rounded half-up. */
    public fun toMicrosRounded(): Long = Math.round(numerator.toDouble() * 1_000_000.0 / denominator)

    public operator fun plus(other: Rational): Rational =
        Rational(
            numerator * other.denominator + other.numerator * denominator,
            denominator * other.denominator,
        ).normalized()

    public operator fun minus(other: Rational): Rational =
        Rational(
            numerator * other.denominator - other.numerator * denominator,
            denominator * other.denominator,
        ).normalized()

    public operator fun times(other: Rational): Rational =
        Rational(
            numerator * other.numerator,
            denominator * other.denominator,
        ).normalized()

    public operator fun times(factor: Long): Rational = Rational(numerator * factor, denominator).normalized()

    public operator fun div(other: Rational): Rational {
        require(other.numerator != 0L) { "division by zero rational" }
        return Rational(
            numerator * other.denominator,
            denominator * other.numerator,
        ).normalized()
    }

    public operator fun unaryMinus(): Rational = Rational(-numerator, denominator)

    override fun compareTo(other: Rational): Int {
        val left = numerator * other.denominator
        val right = other.numerator * denominator
        return left.compareTo(right)
    }

    /** Floor of the value as a Long. */
    public fun floorToLong(): Long = Math.floorDiv(numerator, denominator)

    /** Ceiling of the value as a Long. */
    public fun ceilToLong(): Long = -Math.floorDiv(-numerator, denominator)

    override fun toString(): String {
        val n = normalized()
        return if (n.denominator == 1L) {
            n.numerator.toString()
        } else {
            "${n.numerator}/${n.denominator}"
        }
    }

    public companion object {
        /** Zero. */
        public val ZERO: Rational = Rational(0, 1)

        /** One. */
        public val ONE: Rational = Rational(1, 1)

        /** Rational from a whole number. */
        public fun of(value: Long): Rational = Rational(value, 1)

        /** Rational seconds from milliseconds. */
        public fun fromMillis(ms: Long): Rational = Rational(ms, 1000).normalized()

        /** Parses "num/den" or a plain integer/decimal like "29.97". */
        public fun parse(text: String): Rational {
            val trimmed = text.trim()
            if ('/' in trimmed) {
                val parts = trimmed.split('/')
                require(parts.size == 2) { "bad rational: $text" }
                return Rational(
                    parts[0].trim().toLong(),
                    parts[1].trim().toLong(),
                ).normalized()
            }
            if ('.' in trimmed) {
                val negative = trimmed.startsWith("-")
                val body = trimmed.removePrefix("-").removePrefix("+")
                val (whole, frac) = body.split('.', limit = 2)
                val scale = pow10(frac.length)
                val value = whole.toLong() * scale + frac.toLong()
                return Rational(if (negative) -value else value, scale)
                    .normalized()
            }
            return Rational(trimmed.toLong(), 1)
        }

        private fun pow10(n: Int): Long {
            var result = 1L
            repeat(n) { result *= 10 }
            return result
        }

        internal fun gcd(
            a: Long,
            b: Long,
        ): Long {
            var x = a
            var y = b
            while (y != 0L) {
                val t = x % y
                x = y
                y = t
            }
            return if (x == 0L) 1 else x
        }
    }
}

/** Frame rate as an exact rational (e.g. 30000/1001 for 29.97). */
public data class FrameRate(
    public val numerator: Long,
    public val denominator: Long,
) {
    init {
        require(numerator > 0 && denominator > 0) {
            "frame rate must be positive"
        }
    }

    /** Frames per second as Double. */
    public val fps: Double get() = numerator.toDouble() / denominator

    /** Duration of one frame in seconds (exact). */
    public val frameDuration: Rational
        get() = Rational(denominator, numerator).normalized()

    /** Presentation time of frame [index] (exact seconds). */
    public fun timeOfFrame(index: Long): Rational = Rational(index * denominator, numerator).normalized()

    /** Frame index containing time [seconds] (floor). */
    public fun frameAtTime(seconds: Rational): Long = (seconds * Rational(numerator, denominator)).floorToLong()

    /** True for NTSC-family rates (denominator 1001). */
    public val isNtsc: Boolean get() = denominator == 1001L

    /** Drop-frame timecode applies to 30000/1001 and 60000/1001. */
    public val usesDropFrame: Boolean
        get() =
            numerator == 30000L &&
                denominator == 1001L ||
                numerator == 60000L &&
                denominator == 1001L

    override fun toString(): String = "$numerator/$denominator"

    public companion object {
        /** 24 fps film. */
        public val FPS_24: FrameRate = FrameRate(24, 1)

        /** 24000/1001 = 23.976. */
        public val FPS_23_976: FrameRate = FrameRate(24000, 1001)

        /** 25 fps PAL. */
        public val FPS_25: FrameRate = FrameRate(25, 1)

        /** 30000/1001 = 29.97. */
        public val FPS_29_97: FrameRate = FrameRate(30000, 1001)

        /** 30 fps. */
        public val FPS_30: FrameRate = FrameRate(30, 1)

        /** 50 fps. */
        public val FPS_50: FrameRate = FrameRate(50, 1)

        /** 60000/1001 = 59.94. */
        public val FPS_59_94: FrameRate = FrameRate(60000, 1001)

        /** 60 fps. */
        public val FPS_60: FrameRate = FrameRate(60, 1)

        /** Nearest standard rate to [fps] within [tolerance], or null. */
        public fun nearestStandard(
            fps: Double,
            tolerance: Double = 0.02,
        ): FrameRate? {
            val standards =
                listOf(
                    FPS_23_976,
                    FPS_24,
                    FPS_25,
                    FPS_29_97,
                    FPS_30,
                    FrameRate(48, 1),
                    FPS_50,
                    FPS_59_94,
                    FPS_60,
                    FrameRate(120, 1),
                    FrameRate(240, 1),
                )
            return standards
                .filter { abs(it.fps - fps) <= tolerance }
                .minByOrNull { abs(it.fps - fps) }
        }

        /** Rational approximation of a decimal fps (continued fractions). */
        public fun approximate(
            fps: Double,
            maxDenominator: Long = 1001,
        ): FrameRate {
            require(fps > 0.0) { "fps must be positive" }
            nearestStandard(fps, 0.005)?.let { return it }
            var bestNum = fps.roundToLong().coerceAtLeast(1)
            var bestDen = 1L
            var bestError = abs(fps - bestNum.toDouble())
            for (den in 1..maxDenominator) {
                val num = (fps * den).roundToLong().coerceAtLeast(1)
                val error = abs(fps - num.toDouble() / den)
                if (error < bestError) {
                    bestError = error
                    bestNum = num
                    bestDen = den
                }
            }
            val g = Rational.gcd(bestNum, bestDen)
            return FrameRate(bestNum / g, bestDen / g)
        }
    }
}

/** One indexed frame. */
public data class FrameEntry(
    public val index: Long,
    public val pts: Rational,
    public val dts: Rational,
    public val keyFrame: Boolean,
    public val byteOffset: Long = -1L,
    public val byteSize: Long = -1L,
) {
    init {
        require(index >= 0) { "frame index must be >= 0" }
    }
}

/** How to reach a target frame: seek here, decode forward this many. */
public data class SeekPlan(
    public val targetIndex: Long,
    public val keyFrameIndex: Long,
    public val decodeForwardFrames: Long,
    public val targetPts: Rational,
) {
    /** True when the target is itself a keyframe (no decode-forward). */
    public val isDirect: Boolean get() = decodeForwardFrames == 0L
}

/** One output tick of a CFR conversion. */
public data class CfrTick(
    public val outputIndex: Long,
    public val outputPts: Rational,
    public val sourceIndex: Long,
    public val duplicated: Boolean,
    public val droppedBefore: Long,
)

/**
 * Immutable frame index over one video stream. Entries must be in
 * presentation order with non-decreasing PTS.
 */
public class FrameIndex(
    public val entries: List<FrameEntry>,
    public val rate: FrameRate,
) {
    init {
        for (i in 1 until entries.size) {
            require(entries[i].pts >= entries[i - 1].pts) {
                "entries must be sorted by PTS"
            }
            require(entries[i].index > entries[i - 1].index) {
                "entries must be sorted by index"
            }
        }
    }

    /** Number of frames. */
    public val frameCount: Long get() = entries.size.toLong()

    /** First presentation time, or zero when empty. */
    public val startPts: Rational
        get() = entries.firstOrNull()?.pts ?: Rational.ZERO

    /** End time (last PTS + one frame duration). */
    public val endPts: Rational
        get() =
            if (entries.isEmpty()) {
                Rational.ZERO
            } else {
                entries.last().pts + rate.frameDuration
            }

    /** Total duration in seconds (exact). */
    public val duration: Rational get() = endPts - startPts

    /** Keyframe indices in order. */
    public fun keyFrameIndices(): List<Long> = entries.filter { it.keyFrame }.map { it.index }

    /** GOP sizes (frames between keyframes, last GOP included). */
    public fun gopSizes(): List<Int> {
        val keys = entries.indices.filter { entries[it].keyFrame }
        if (keys.isEmpty()) return listOf(entries.size)
        val out = ArrayList<Int>()
        for (i in keys.indices) {
            val end = if (i + 1 < keys.size) keys[i + 1] else entries.size
            out += end - keys[i]
        }
        return out
    }

    /** Entry by frame index, or null. */
    public fun entryAt(index: Long): FrameEntry? {
        var lo = 0
        var hi = entries.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                entries[mid].index < index -> lo = mid + 1
                entries[mid].index > index -> hi = mid - 1
                else -> return entries[mid]
            }
        }
        return null
    }

    /**
     * Frame displayed at time [pts]: the last frame with PTS <= [pts],
     * clamped to the first/last frame outside the range. Null if empty.
     */
    public fun frameAtTime(pts: Rational): FrameEntry? {
        if (entries.isEmpty()) return null
        if (pts <= entries.first().pts) return entries.first()
        var lo = 0
        var hi = entries.size - 1
        var result = entries.first()
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (entries[mid].pts <= pts) {
                result = entries[mid]
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return result
    }

    /** Frame nearest to [pts] by absolute PTS distance. */
    public fun nearestFrame(pts: Rational): FrameEntry? {
        if (entries.isEmpty()) return null
        val floorFrame = frameAtTime(pts) ?: return null
        val pos = entries.indexOf(floorFrame)
        val next = entries.getOrNull(pos + 1) ?: return floorFrame
        val dFloor = (pts - floorFrame.pts).toDouble()
        val dNext = (next.pts - pts).toDouble()
        return if (dNext < dFloor) next else floorFrame
    }

    /** Seek plan for frame [index]: previous keyframe + decode count. */
    public fun seekPlan(index: Long): SeekPlan? {
        val target = entryAt(index) ?: return null
        var key = entries.first()
        for (entry in entries) {
            if (entry.index > index) break
            if (entry.keyFrame) key = entry
        }
        return SeekPlan(
            targetIndex = index,
            keyFrameIndex = key.index,
            decodeForwardFrames = index - key.index,
            targetPts = target.pts,
        )
    }

    /** Seek plan for the frame displayed at [pts]. */
    public fun seekPlanAtTime(pts: Rational): SeekPlan? = frameAtTime(pts)?.let { seekPlan(it.index) }

    /** Worst-case decode-forward distance over all frames. */
    public fun maxDecodeForward(): Long {
        var lastKey = entries.firstOrNull()?.index ?: return 0
        var worst = 0L
        for (entry in entries) {
            if (entry.keyFrame) lastKey = entry.index
            worst = max(worst, entry.index - lastKey)
        }
        return worst
    }

    /** Frames whose PTS lies in [from, until). */
    public fun framesInRange(
        from: Rational,
        until: Rational,
    ): List<FrameEntry> = entries.filter { it.pts >= from && it.pts < until }

    /**
     * CFR conversion plan: for each output tick at [outputRate] covering
     * the index duration, which source frame is shown. Deterministic:
     * output tick t shows the last source frame with PTS <= t.
     */
    public fun cfrPlan(outputRate: FrameRate): List<CfrTick> {
        if (entries.isEmpty()) return emptyList()
        val totalTicks =
            (
                duration *
                    Rational(
                        outputRate.numerator,
                        outputRate.denominator,
                    )
            ).ceilToLong().coerceAtLeast(1)
        val out = ArrayList<CfrTick>()
        var previousSource = -1L
        var dropped = 0L
        for (tick in 0 until totalTicks) {
            val pts = startPts + outputRate.timeOfFrame(tick)
            val source = frameAtTime(pts) ?: entries.first()
            if (previousSource >= 0 && source.index > previousSource + 1) {
                dropped += source.index - previousSource - 1
            }
            out +=
                CfrTick(
                    outputIndex = tick,
                    outputPts = pts,
                    sourceIndex = source.index,
                    duplicated = source.index == previousSource,
                    droppedBefore = dropped,
                )
            previousSource = source.index
        }
        return out
    }

    /** Validation problems (empty when the index is well-formed). */
    public fun validate(): List<String> {
        val problems = ArrayList<String>()
        if (entries.isEmpty()) {
            problems += "index is empty"
            return problems
        }
        if (!entries.first().keyFrame) {
            problems += "first frame is not a keyframe"
        }
        for (i in 1 until entries.size) {
            val gap = entries[i].pts - entries[i - 1].pts
            if (gap > rate.frameDuration * 2L) {
                problems += "PTS gap before frame ${entries[i].index}: $gap s"
            }
            if (entries[i].dts < entries[i - 1].dts) {
                problems += "DTS goes backwards at frame ${entries[i].index}"
            }
        }
        return problems
    }

    /** True when PTS spacing matches the declared rate exactly. */
    public fun isConstantFrameRate(): Boolean {
        if (entries.size < 2) return true
        val expected = rate.frameDuration
        for (i in 1 until entries.size) {
            if (entries[i].pts - entries[i - 1].pts != expected) return false
        }
        return true
    }

    /** Mean frame rate over the index, as Double. */
    public fun meanFps(): Double {
        if (entries.size < 2) return rate.fps
        val span = (entries.last().pts - entries.first().pts).toDouble()
        return if (span <= 0.0) rate.fps else (entries.size - 1) / span
    }

    public companion object {
        /**
         * Builds a CFR index: [frameCount] frames at [rate], keyframe
         * every [gopSize] frames, starting at [startPts].
         */
        public fun constantRate(
            frameCount: Long,
            rate: FrameRate,
            gopSize: Long = 250,
            startPts: Rational = Rational.ZERO,
        ): FrameIndex {
            require(frameCount >= 0) { "frameCount must be >= 0" }
            require(gopSize >= 1) { "gopSize must be >= 1" }
            val entries =
                (0 until frameCount).map { i ->
                    val pts = startPts + rate.timeOfFrame(i)
                    FrameEntry(
                        index = i,
                        pts = pts,
                        dts = pts,
                        keyFrame = i % gopSize == 0L,
                    )
                }
            return FrameIndex(entries, rate)
        }

        /** Builds an index from raw PTS values (seconds, exact). */
        public fun fromPts(
            ptsList: List<Rational>,
            rate: FrameRate,
            keyFrames: Set<Long> = setOf(0L),
        ): FrameIndex {
            val sorted = ptsList.sorted()
            val entries =
                sorted.mapIndexed { i, pts ->
                    FrameEntry(
                        index = i.toLong(),
                        pts = pts,
                        dts = pts,
                        keyFrame = i.toLong() in keyFrames,
                    )
                }
            return FrameIndex(entries, rate)
        }
    }
}

/** SMPTE timecode for a frame index at a given rate. */
public data class Timecode(
    public val hours: Int,
    public val minutes: Int,
    public val seconds: Int,
    public val frames: Int,
    public val dropFrame: Boolean,
) {
    override fun toString(): String {
        val sep = if (dropFrame) ";" else ":"
        return "%02d:%02d:%02d%s%02d".format(
            hours,
            minutes,
            seconds,
            sep,
            frames,
        )
    }

    public companion object {
        /** Timecode of frame [index] at [rate] (drop-frame when NTSC). */
        public fun ofFrame(
            index: Long,
            rate: FrameRate,
        ): Timecode {
            require(index >= 0) { "frame index must be >= 0" }
            val nominalFps = floor(rate.fps + 0.5).toInt().coerceAtLeast(1)
            var frameNumber = index
            if (rate.usesDropFrame) {
                val dropFrames = if (nominalFps == 30) 2 else 4
                val framesPer10Min = nominalFps * 600L - dropFrames * 9L
                val framesPerMin = nominalFps * 60L - dropFrames
                val d = frameNumber / framesPer10Min
                val m = frameNumber % framesPer10Min
                frameNumber += dropFrames * 9 * d +
                    if (m >= dropFrames) {
                        dropFrames * ((m - dropFrames) / framesPerMin)
                    } else {
                        0
                    }
            }
            val totalSeconds = frameNumber / nominalFps
            val frames = (frameNumber % nominalFps).toInt()
            val seconds = (totalSeconds % 60).toInt()
            val minutes = ((totalSeconds / 60) % 60).toInt()
            val hours = (totalSeconds / 3600).toInt()
            return Timecode(hours, minutes, seconds, frames, rate.usesDropFrame)
        }

        /** Frame index of a timecode at [rate] (inverse of [ofFrame]). */
        public fun toFrame(
            tc: Timecode,
            rate: FrameRate,
        ): Long {
            val nominalFps = floor(rate.fps + 0.5).toInt().coerceAtLeast(1)
            var totalMinutes = tc.hours * 60L + tc.minutes
            var frameNumber =
                (
                    (tc.hours * 3600L + tc.minutes * 60L + tc.seconds) *
                        nominalFps
                ) + tc.frames
            if (rate.usesDropFrame) {
                val dropFrames = if (nominalFps == 30) 2 else 4
                frameNumber -= dropFrames *
                    (totalMinutes - totalMinutes / 10)
            }
            totalMinutes = totalMinutes // keep linters quiet about reuse
            return frameNumber
        }

        /** Parses "HH:MM:SS:FF" or drop-frame "HH:MM:SS;FF". */
        public fun parse(text: String): Timecode {
            val drop = ';' in text
            val parts = text.split(':', ';')
            require(parts.size == 4) { "bad timecode: $text" }
            val values = parts.map { it.trim().toInt() }
            require(values.all { it >= 0 }) { "negative timecode field" }
            return Timecode(values[0], values[1], values[2], values[3], drop)
        }
    }
}

/** Clamps [value] into [min]..[max] for frame indices. */
public fun clampFrameIndex(
    value: Long,
    frameCount: Long,
): Long = min(max(value, 0L), max(0L, frameCount - 1))
