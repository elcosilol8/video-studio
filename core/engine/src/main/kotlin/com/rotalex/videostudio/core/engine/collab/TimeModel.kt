package com.rotalex.videostudio.core.engine.collab

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Frame-accurate time model. Comments anchor to frames, never to floating
 * seconds, so a 29.97 timeline and a 25 timeline cannot drift apart.
 */

/** Rational frame rate, e.g. 30000/1001 for 29.97. Stored reduced. */
data class FrameRate(
    val numerator: Int,
    val denominator: Int,
) {
    init {
        require(numerator > 0 && denominator > 0) { "frame rate must be positive" }
        require(numerator <= 1_000_000 && denominator <= 1_000_000) { "frame rate terms too large" }
    }

    val fps: Double get() = numerator.toDouble() / denominator.toDouble()
    val frameDurationMicros: Double get() = 1_000_000.0 * denominator / numerator

    fun framesToMicros(frames: Long): Long = (frames.toDouble() * denominator * 1_000_000.0 / numerator).roundToLong()

    fun microsToFrames(micros: Long): Long = (micros.toDouble() * numerator / (denominator * 1_000_000.0)).roundToLong()

    /** Floor variant: the frame actually on screen at [micros]. */
    fun microsToFrameFloor(micros: Long): Long {
        if (micros <= 0) return 0
        return micros * numerator / (denominator * 1_000_000L)
    }

    /** Nominal integer fps used by non-drop timecode (29.97 -> 30). */
    val nominalFps: Int get() =
        kotlin.math
            .round(fps)
            .toInt()
            .coerceAtLeast(1)

    fun reduced(): FrameRate {
        val g = gcd(numerator, denominator)
        return FrameRate(numerator / g, denominator / g)
    }

    /** Non-drop timecode `HH:MM:SS:FF` for a frame index. */
    fun timecode(frame: Long): String {
        require(frame >= 0) { "frame must not be negative" }
        val fpsInt = nominalFps.toLong()
        val ff = frame % fpsInt
        val totalSeconds = frame / fpsInt
        val ss = totalSeconds % 60
        val mm = (totalSeconds / 60) % 60
        val hh = totalSeconds / 3600
        return listOf(hh, mm, ss, ff).joinToString(":") { it.toString().padStart(2, '0') }
    }

    /** Parses `HH:MM:SS:FF` (or `MM:SS:FF`); null on malformed input. */
    fun parseTimecode(text: String): Long? {
        val parts = text.trim().split(":")
        if (parts.size !in 3..4) return null
        val nums = parts.map { it.toLongOrNull() ?: return null }
        if (nums.any { it < 0 }) return null
        val (hh, mm, ss, ff) = if (nums.size == 4) nums else listOf(0L) + nums
        if (mm >= 60 || ss >= 60 || ff >= nominalFps) return null
        return ((hh * 60 + mm) * 60 + ss) * nominalFps + ff
    }

    /** Converts a frame index from this rate to [target], preserving time. */
    fun convertFrame(
        frame: Long,
        target: FrameRate,
    ): Long = target.microsToFrames(framesToMicros(frame))

    companion object {
        val FPS_24 = FrameRate(24, 1)
        val FPS_25 = FrameRate(25, 1)
        val FPS_30 = FrameRate(30, 1)
        val FPS_50 = FrameRate(50, 1)
        val FPS_60 = FrameRate(60, 1)
        val FPS_23_976 = FrameRate(24000, 1001)
        val FPS_29_97 = FrameRate(30000, 1001)
        val FPS_59_94 = FrameRate(60000, 1001)

        fun ofFps(fps: Double): FrameRate {
            require(fps > 0) { "fps must be positive" }
            // Snap to broadcast rates within tolerance, else rationalise /1001.
            val known = listOf(FPS_23_976, FPS_24, FPS_25, FPS_29_97, FPS_30, FPS_50, FPS_59_94, FPS_60)
            known.firstOrNull { abs(it.fps - fps) < 0.01 }?.let { return it }
            val scaled = (fps * 1001).roundToLong()
            return FrameRate(scaled.toInt(), 1001).reduced()
        }

        private fun gcd(
            a: Int,
            b: Int,
        ): Int {
            var x = abs(a)
            var y = abs(b)
            while (y != 0) {
                val t = x % y
                x = y
                y = t
            }
            return if (x == 0) 1 else x
        }
    }
}

/** Inclusive frame range on a timeline. `start <= endInclusive` always. */
data class FrameRange(
    val start: Long,
    val endInclusive: Long,
) {
    init {
        require(start >= 0) { "range start must not be negative" }
        require(endInclusive >= start) { "range end $endInclusive before start $start" }
    }

    val lengthFrames: Long get() = endInclusive - start + 1
    val isSingleFrame: Boolean get() = start == endInclusive
    val centerFrame: Long get() = start + lengthFrames / 2

    operator fun contains(frame: Long): Boolean = frame in start..endInclusive

    fun contains(other: FrameRange): Boolean = other.start >= start && other.endInclusive <= endInclusive

    fun overlaps(other: FrameRange): Boolean = start <= other.endInclusive && other.start <= endInclusive

    fun isAdjacentTo(other: FrameRange): Boolean = endInclusive + 1 == other.start || other.endInclusive + 1 == start

    fun intersect(other: FrameRange): FrameRange? {
        val s = maxOf(start, other.start)
        val e = minOf(endInclusive, other.endInclusive)
        return if (s <= e) FrameRange(s, e) else null
    }

    /** Union only when overlapping/adjacent; otherwise the span would lie. */
    fun union(other: FrameRange): FrameRange? =
        if (overlaps(other) || isAdjacentTo(other)) {
            FrameRange(minOf(start, other.start), maxOf(endInclusive, other.endInclusive))
        } else {
            null
        }

    fun span(other: FrameRange): FrameRange = FrameRange(minOf(start, other.start), maxOf(endInclusive, other.endInclusive))

    fun shift(delta: Long): FrameRange {
        val s = start + delta
        require(s >= 0) { "shift would move range before frame 0" }
        return FrameRange(s, endInclusive + delta)
    }

    fun shiftClamped(delta: Long): FrameRange {
        val applied = if (start + delta < 0) -start else delta
        return FrameRange(start + applied, endInclusive + applied)
    }

    fun clampTo(bounds: FrameRange): FrameRange? = intersect(bounds)

    fun expand(
        before: Long,
        after: Long,
    ): FrameRange {
        require(before >= 0 && after >= 0) { "expand amounts must not be negative" }
        return FrameRange(maxOf(0, start - before), endInclusive + after)
    }

    /** Splits at [frame]; left is `[start, frame-1]`, right `[frame, end]`. */
    fun splitAt(frame: Long): Pair<FrameRange?, FrameRange?> =
        when {
            frame <= start -> null to this
            frame > endInclusive -> this to null
            else -> FrameRange(start, frame - 1) to FrameRange(frame, endInclusive)
        }

    /** Removes [hole], returning 0, 1 or 2 surviving ranges in order. */
    fun subtract(hole: FrameRange): List<FrameRange> {
        if (!overlaps(hole)) return listOf(this)
        val result = mutableListOf<FrameRange>()
        if (hole.start > start) result.add(FrameRange(start, hole.start - 1))
        if (hole.endInclusive < endInclusive) result.add(FrameRange(hole.endInclusive + 1, endInclusive))
        return result
    }

    fun distanceTo(frame: Long): Long =
        when {
            frame < start -> start - frame
            frame > endInclusive -> frame - endInclusive
            else -> 0
        }

    fun nearestFrame(frame: Long): Long = frame.coerceIn(start, endInclusive)

    /** Overlap as a fraction of this range, in permille (0..1000). */
    fun overlapPermille(other: FrameRange): Int {
        val inter = intersect(other) ?: return 0
        return (inter.lengthFrames * 1000 / lengthFrames).toInt()
    }

    fun describe(rate: FrameRate): String =
        if (isSingleFrame) {
            rate.timecode(start)
        } else {
            "${rate.timecode(start)}-${rate.timecode(endInclusive)}"
        }

    companion object {
        fun single(frame: Long): FrameRange = FrameRange(frame, frame)

        fun ofLength(
            start: Long,
            lengthFrames: Long,
        ): FrameRange {
            require(lengthFrames > 0) { "length must be positive" }
            return FrameRange(start, start + lengthFrames - 1)
        }

        /** Merges overlapping/adjacent ranges into a minimal sorted list. */
        fun mergeAll(ranges: List<FrameRange>): List<FrameRange> {
            if (ranges.isEmpty()) return emptyList()
            val sorted = ranges.sortedWith(compareBy({ it.start }, { it.endInclusive }))
            val merged = mutableListOf(sorted.first())
            for (range in sorted.drop(1)) {
                val last = merged.last()
                val union = last.union(range)
                if (union != null) merged[merged.lastIndex] = union else merged.add(range)
            }
            return merged
        }

        /** Total covered frames, counting overlaps once. */
        fun coveredFrames(ranges: List<FrameRange>): Long = mergeAll(ranges).sumOf { it.lengthFrames }
    }
}

enum class AnchorKind { FRAME, RANGE, CLIP, TRACK, ELEMENT, SCENE, GLOBAL }

/**
 * Where a comment lives. Anchors carry enough identity (clip/element id plus
 * a frame range) to survive timeline edits via [AnchorRemapper].
 */
sealed interface Anchor {
    val kind: AnchorKind

    /** Frame range if this anchor is time-bound, else null. */
    val range: FrameRange?

    fun describe(rate: FrameRate): String

    data class FrameAnchor(
        val frame: Long,
    ) : Anchor {
        init {
            require(frame >= 0) { "frame must not be negative" }
        }

        override val kind = AnchorKind.FRAME
        override val range: FrameRange get() = FrameRange.single(frame)

        override fun describe(rate: FrameRate): String = rate.timecode(frame)
    }

    data class RangeAnchor(
        override val range: FrameRange,
        val trackId: String? = null,
    ) : Anchor {
        override val kind = AnchorKind.RANGE

        override fun describe(rate: FrameRate): String = range.describe(rate) + (trackId?.let { " @$it" } ?: "")
    }

    data class ClipAnchor(
        val clipId: String,
        override val range: FrameRange,
        /** Offset of the commented moment inside the clip's source media. */
        val sourceOffsetFrames: Long = 0L,
    ) : Anchor {
        init {
            require(clipId.isNotBlank()) { "clipId must not be blank" }
            require(sourceOffsetFrames >= 0) { "source offset must not be negative" }
        }

        override val kind = AnchorKind.CLIP

        override fun describe(rate: FrameRate): String = "clip $clipId ${range.describe(rate)}"
    }

    data class TrackAnchor(
        val trackId: String,
        override val range: FrameRange? = null,
    ) : Anchor {
        init {
            require(trackId.isNotBlank()) { "trackId must not be blank" }
        }

        override val kind = AnchorKind.TRACK

        override fun describe(rate: FrameRate): String = "track $trackId" + (range?.let { " ${it.describe(rate)}" } ?: "")
    }

    data class ElementAnchor(
        val elementId: String,
        override val range: FrameRange? = null,
        /** Normalised position inside the element, permille 0..1000. */
        val xPermille: Int? = null,
        val yPermille: Int? = null,
    ) : Anchor {
        init {
            require(elementId.isNotBlank()) { "elementId must not be blank" }
            require(xPermille == null || xPermille in 0..1000) { "xPermille outside 0..1000" }
            require(yPermille == null || yPermille in 0..1000) { "yPermille outside 0..1000" }
        }

        override val kind = AnchorKind.ELEMENT

        override fun describe(rate: FrameRate): String = "element $elementId" + (range?.let { " ${it.describe(rate)}" } ?: "")
    }

    data class SceneAnchor(
        val sceneId: String,
        override val range: FrameRange? = null,
    ) : Anchor {
        init {
            require(sceneId.isNotBlank()) { "sceneId must not be blank" }
        }

        override val kind = AnchorKind.SCENE

        override fun describe(rate: FrameRate): String = "scene $sceneId" + (range?.let { " ${it.describe(rate)}" } ?: "")
    }

    data object GlobalAnchor : Anchor {
        override val kind = AnchorKind.GLOBAL
        override val range: FrameRange? = null

        override fun describe(rate: FrameRate): String = "whole video"
    }
}

/** Ordering for timeline display: timed anchors by frame, global last. */
object AnchorOrdering : Comparator<Anchor> {
    override fun compare(
        a: Anchor,
        b: Anchor,
    ): Int {
        val ra = a.range
        val rb = b.range
        return when {
            ra == null && rb == null -> a.kind.ordinal.compareTo(b.kind.ordinal)
            ra == null -> 1
            rb == null -> -1
            ra.start != rb.start -> ra.start.compareTo(rb.start)
            ra.endInclusive != rb.endInclusive -> ra.endInclusive.compareTo(rb.endInclusive)
            else -> a.kind.ordinal.compareTo(b.kind.ordinal)
        }
    }
}
