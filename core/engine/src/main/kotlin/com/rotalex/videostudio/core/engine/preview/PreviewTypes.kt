package com.rotalex.videostudio.core.engine.preview

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Quality tier a preview frame was (or will be) rendered at.
 *
 * [PROXY] frames are reduced-resolution stand-ins used while scrubbing fast;
 * [FULL] frames are exact stills at the composition resolution. A proxy may
 * be shown transiently but must never be presented as the exact still: see
 * [PreviewFrame.isExactStill].
 */
public enum class PreviewQuality {
    PROXY,
    HALF,
    FULL,
    ;

    /** Linear scale factor relative to full resolution. */
    public val scale: Double
        get() =
            when (this) {
                PROXY -> 0.25
                HALF -> 0.5
                FULL -> 1.0
            }

    /** True when this tier can satisfy a request for [other] without re-render. */
    public fun satisfies(other: PreviewQuality): Boolean = ordinal >= other.ordinal

    /** The next higher tier, or null when already [FULL]. */
    public fun upgraded(): PreviewQuality? = entries.getOrNull(ordinal + 1)

    /** The next lower tier, or null when already [PROXY]. */
    public fun downgraded(): PreviewQuality? = entries.getOrNull(ordinal - 1)

    public companion object {
        /** Picks the cheapest tier whose scale is at least [minScale]. */
        public fun forMinScale(minScale: Double): PreviewQuality {
            require(minScale > 0.0) { "minScale must be positive" }
            return entries.firstOrNull { it.scale >= minScale } ?: FULL
        }
    }
}

/** Why a preview frame was requested; drives scheduling priority. */
public enum class PreviewIntent {
    /** Pointer is down and moving; latency matters more than exactness. */
    SCRUB,

    /** Pointer released or paused; the exact still is wanted. */
    SETTLE,

    /** Background prefetch of a predicted future position. */
    PREFETCH,

    /** Explicit still/export thumbnail request; exactness is mandatory. */
    STILL,
}

/**
 * Identity of one previewable frame: which composition, at which frame,
 * rendered from which revision of the document.
 *
 * Two requests with the same key are interchangeable; a document edit bumps
 * [revision] and therefore invalidates every older key without needing to
 * walk the cache.
 */
public data class FrameKey(
    val compositionId: String,
    val frameIndex: Long,
    val revision: Long,
) {
    init {
        require(compositionId.isNotBlank()) { "compositionId must not be blank" }
        require(frameIndex >= 0L) { "frameIndex must be >= 0, was $frameIndex" }
        require(revision >= 0L) { "revision must be >= 0, was $revision" }
    }

    /** Same composition/revision at a shifted frame index, clamped at zero. */
    public fun shifted(deltaFrames: Long): FrameKey = copy(frameIndex = max(0L, frameIndex + deltaFrames))

    /** Stable 64-bit mix used for cache bucketing and CAS addressing. */
    public fun stableHash(): Long {
        var h = FNV_OFFSET
        h = mix(h, compositionId.hashCode().toLong())
        h = mix(h, frameIndex)
        h = mix(h, revision)
        return h
    }

    /** Canonical text form, safe to embed in file names and CAS keys. */
    public fun canonical(): String = "$compositionId@$frameIndex#r$revision"

    public companion object {
        private const val FNV_OFFSET: Long = -3750763034362895579L
        private const val FNV_PRIME: Long = 1099511628211L

        private fun mix(
            h: Long,
            value: Long,
        ): Long {
            var x = h
            var v = value
            repeat(8) {
                x = (x xor (v and 0xFFL)) * FNV_PRIME
                v = v ushr 8
            }
            return x
        }

        /** Parses [canonical] output; returns null on malformed input. */
        public fun parse(text: String): FrameKey? {
            val at = text.lastIndexOf('@')
            val hash = text.lastIndexOf("#r")
            if (at <= 0 || hash <= at) return null
            val frame = text.substring(at + 1, hash).toLongOrNull() ?: return null
            val revision = text.substring(hash + 2).toLongOrNull() ?: return null
            if (frame < 0L || revision < 0L) return null
            return FrameKey(text.substring(0, at), frame, revision)
        }
    }
}

/** Pixel dimensions of a rendered preview frame. */
public data class FrameSize(
    val width: Int,
    val height: Int,
) {
    init {
        require(width > 0 && height > 0) { "frame size must be positive: ${width}x$height" }
    }

    /** Number of pixels. */
    public val pixels: Long get() = width.toLong() * height.toLong()

    /** Bytes for an RGBA8 buffer of this size. */
    public val rgbaBytes: Long get() = pixels * 4L

    /** Aspect ratio width/height. */
    public val aspect: Double get() = width.toDouble() / height.toDouble()

    /** This size scaled by [factor], each dimension at least one pixel. */
    public fun scaled(factor: Double): FrameSize {
        require(factor > 0.0) { "factor must be positive" }
        return FrameSize(
            max(1, (width * factor).roundToLong().toInt()),
            max(1, (height * factor).roundToLong().toInt()),
        )
    }

    /** Size at [quality] relative to this (full) size. */
    public fun atQuality(quality: PreviewQuality): FrameSize = scaled(quality.scale)

    /** True when this size fits inside [other] on both axes. */
    public fun fitsIn(other: FrameSize): Boolean = width <= other.width && height <= other.height

    public companion object {
        /** Common vertical-video full size. */
        public val VERTICAL_1080: FrameSize = FrameSize(1080, 1920)
    }
}

/**
 * A rendered preview frame. [pixels] is an opaque RGBA8 buffer owned by the
 * frame; callers must not mutate it because cache entries share instances.
 */
public class PreviewFrame(
    public val key: FrameKey,
    public val quality: PreviewQuality,
    public val size: FrameSize,
    public val pixels: ByteArray,
    public val renderedAtNanos: Long,
    public val renderCostNanos: Long,
) {
    init {
        require(pixels.size.toLong() == size.rgbaBytes) {
            "pixel buffer ${pixels.size} does not match ${size.width}x${size.height} RGBA"
        }
        require(renderCostNanos >= 0L) { "renderCostNanos must be >= 0" }
    }

    /** Bytes this frame occupies in a cache. */
    public val byteSize: Long get() = pixels.size.toLong()

    /**
     * True only for a full-resolution frame. This is the guard that keeps a
     * proxy from ever being reported as the exact still.
     */
    public val isExactStill: Boolean get() = quality == PreviewQuality.FULL

    /** True when this frame can answer a request for [wanted] quality. */
    public fun satisfies(wanted: PreviewQuality): Boolean = quality.satisfies(wanted)

    /** Content checksum (FNV-1a over the pixel buffer). */
    public fun checksum(): Long {
        var h = -3750763034362895579L
        for (b in pixels) {
            h = (h xor (b.toLong() and 0xFFL)) * 1099511628211L
        }
        return h
    }

    /** Defensive copy with an independent pixel buffer. */
    public fun copyPixels(): PreviewFrame =
        PreviewFrame(
            key,
            quality,
            size,
            pixels.copyOf(),
            renderedAtNanos,
            renderCostNanos,
        )

    override fun toString(): String = "PreviewFrame(${key.canonical()}, $quality, ${size.width}x${size.height})"
}

/** A request to render (or fetch) one preview frame. */
public data class PreviewRequest(
    val key: FrameKey,
    val quality: PreviewQuality,
    val intent: PreviewIntent,
    val generation: Long,
    val deadlineNanos: Long = Long.MAX_VALUE,
) {
    init {
        require(generation >= 0L) { "generation must be >= 0" }
    }

    /** Scheduling priority; lower runs first. Intent dominates, then quality. */
    public val priority: Int
        get() =
            when (intent) {
                PreviewIntent.STILL -> 0
                PreviewIntent.SETTLE -> 10
                PreviewIntent.SCRUB -> 20
                PreviewIntent.PREFETCH -> 40
            } + (PreviewQuality.FULL.ordinal - quality.ordinal)

    /** True when [nowNanos] is past the deadline. */
    public fun isExpired(nowNanos: Long): Boolean = nowNanos > deadlineNanos

    /** Same request upgraded to an exact still. */
    public fun asStill(): PreviewRequest = copy(quality = PreviewQuality.FULL, intent = PreviewIntent.STILL)
}

/** Outcome of trying to serve a [PreviewRequest]. */
public sealed interface PreviewOutcome {
    /** The request this outcome answers. */
    public val request: PreviewRequest

    /** A frame is available. [fromCache] distinguishes reuse from a render. */
    public data class Ready(
        override val request: PreviewRequest,
        val frame: PreviewFrame,
        val fromCache: Boolean,
    ) : PreviewOutcome {
        /** True when the delivered frame is the exact still. */
        public val exact: Boolean get() = frame.isExactStill
    }

    /** A newer generation superseded this request before it completed. */
    public data class Superseded(
        override val request: PreviewRequest,
        val supersededByGeneration: Long,
    ) : PreviewOutcome

    /** The request was explicitly cancelled. */
    public data class Cancelled(
        override val request: PreviewRequest,
        val reason: CancellationReason,
    ) : PreviewOutcome

    /** Rendering failed; [message] is diagnostic only. */
    public data class Failed(
        override val request: PreviewRequest,
        val message: String,
    ) : PreviewOutcome
}

/** Why a preview request was cancelled. */
public enum class CancellationReason {
    USER_GESTURE_ENDED,
    DOCUMENT_EDITED,
    COMPOSITION_CLOSED,
    DEADLINE_EXCEEDED,
    SHUTDOWN,
}

/**
 * Cooperative cancellation flag shared between a requester and a renderer.
 * Renderers poll [isCancelled] at tile/row boundaries; cancelling is
 * idempotent and the first reason wins.
 */
public class CancellationToken {
    private var reason: CancellationReason? = null

    /** True after [cancel] was called. */
    public val isCancelled: Boolean get() = reason != null

    /** The reason passed to the first [cancel], if any. */
    public val cancellationReason: CancellationReason? get() = reason

    /** Cancels with [reason]; later calls are ignored. Returns true if this call cancelled. */
    public fun cancel(reason: CancellationReason): Boolean {
        if (this.reason != null) return false
        this.reason = reason
        return true
    }

    /** Throws [PreviewCancelledException] when cancelled. */
    public fun throwIfCancelled() {
        reason?.let { throw PreviewCancelledException(it) }
    }

    /** Runs [block] only when not cancelled; returns its result or null. */
    public fun <T> ifActive(block: () -> T): T? = if (isCancelled) null else block()
}

/** Thrown by renderers that observe a cancelled [CancellationToken]. */
public class PreviewCancelledException(
    public val reason: CancellationReason,
) : RuntimeException("preview cancelled: $reason")

/** Frame-rate aware conversion between seconds and frame indices. */
public class FrameClock(
    public val framesPerSecond: Double,
) {
    init {
        require(framesPerSecond > 0.0 && framesPerSecond.isFinite()) {
            "framesPerSecond must be positive and finite"
        }
    }

    /** Duration of one frame in nanoseconds. */
    public val frameDurationNanos: Long
        get() = (1_000_000_000.0 / framesPerSecond).roundToLong()

    /** Frame index containing [seconds], clamped at zero. */
    public fun frameAt(seconds: Double): Long = max(0L, kotlin.math.floor(seconds * framesPerSecond).toLong())

    /** Start time of [frame] in seconds. */
    public fun secondsAt(frame: Long): Double = frame / framesPerSecond

    /** Start time of [frame] in nanoseconds. */
    public fun nanosAt(frame: Long): Long = frame * frameDurationNanos

    /** Number of whole frames in [durationSeconds]. */
    public fun frameCount(durationSeconds: Double): Long = max(0L, (durationSeconds * framesPerSecond).roundToLong())

    /** Snaps [seconds] to the nearest frame boundary, in seconds. */
    public fun snap(seconds: Double): Double = secondsAt(frameAt(seconds))

    /** True when [a] and [b] fall in the same frame. */
    public fun sameFrame(
        a: Double,
        b: Double,
    ): Boolean = frameAt(a) == frameAt(b)

    public companion object {
        /** 30 fps clock. */
        public val FPS_30: FrameClock = FrameClock(30.0)

        /** 60 fps clock. */
        public val FPS_60: FrameClock = FrameClock(60.0)
    }
}

/**
 * Estimates render cost from observed samples so the planner can decide
 * whether a full still fits in the frame budget or a proxy must go first.
 * Exponentially weighted moving average per quality tier.
 */
public class RenderCostModel(
    private val alpha: Double = 0.25,
) {
    init {
        require(alpha > 0.0 && alpha <= 1.0) { "alpha must be in (0, 1]" }
    }

    private val estimates = DoubleArray(PreviewQuality.entries.size) { Double.NaN }
    private val samples = IntArray(PreviewQuality.entries.size)

    /** Records one observed render of [quality] taking [costNanos]. */
    public fun observe(
        quality: PreviewQuality,
        costNanos: Long,
    ) {
        require(costNanos >= 0L) { "costNanos must be >= 0" }
        val i = quality.ordinal
        estimates[i] =
            if (samples[i] == 0) {
                costNanos.toDouble()
            } else {
                estimates[i] + alpha * (costNanos - estimates[i])
            }
        samples[i]++
    }

    /** Estimated cost for [quality], or null before any sample. */
    public fun estimateNanos(quality: PreviewQuality): Long? {
        val i = quality.ordinal
        if (samples[i] == 0) {
            // Fall back to scaling a known tier by pixel area.
            for (q in PreviewQuality.entries) {
                if (samples[q.ordinal] > 0) {
                    val ratio = (quality.scale * quality.scale) / (q.scale * q.scale)
                    return (estimates[q.ordinal] * ratio).roundToLong()
                }
            }
            return null
        }
        return estimates[i].roundToLong()
    }

    /** Number of samples recorded for [quality]. */
    public fun sampleCount(quality: PreviewQuality): Int = samples[quality.ordinal]

    /**
     * Highest quality whose estimated cost fits [budgetNanos]; [PreviewQuality.PROXY]
     * when nothing fits or nothing is known yet and [assumeProxyFirst] holds.
     */
    public fun affordableQuality(
        budgetNanos: Long,
        assumeProxyFirst: Boolean = true,
    ): PreviewQuality {
        for (q in PreviewQuality.entries.reversed()) {
            val est = estimateNanos(q) ?: continue
            if (est <= budgetNanos) return q
        }
        return if (assumeProxyFirst) PreviewQuality.PROXY else PreviewQuality.FULL
    }

    /** Forgets all samples (e.g. after a document structure change). */
    public fun reset() {
        estimates.fill(Double.NaN)
        samples.fill(0)
    }
}

/** Clamps [value] into the frame range [0, lastFrame]. */
public fun clampFrame(
    value: Long,
    lastFrame: Long,
): Long = min(max(0L, value), max(0L, lastFrame))

/** Absolute frame distance between two keys of the same composition. */
public fun frameDistance(
    a: FrameKey,
    b: FrameKey,
): Long {
    require(a.compositionId == b.compositionId) { "different compositions" }
    return abs(a.frameIndex - b.frameIndex)
}
