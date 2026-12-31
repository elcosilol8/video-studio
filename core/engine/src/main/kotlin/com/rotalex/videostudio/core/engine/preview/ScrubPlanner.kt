package com.rotalex.videostudio.core.engine.preview

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Easing curves used to animate scrub catch-up and proxy-to-still crossfades.
 * Input is clamped to [0, 1]; every curve maps 0 to 0 and 1 to 1.
 */
public object Easings {
    /** linear easing. */
    public fun linear(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t
    }

    /** quadIn easing. */
    public fun quadIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t * t
    }

    /** quadOut easing. */
    public fun quadOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return 1.0 - (1.0 - t) * (1.0 - t)
    }

    /** quadInOut easing. */
    public fun quadInOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t < 0.5) 2.0 * t * t else 1.0 - (-2.0 * t + 2.0).pow(2) / 2.0
    }

    /** cubicIn easing. */
    public fun cubicIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t * t * t
    }

    /** cubicOut easing. */
    public fun cubicOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return 1.0 - (1.0 - t).pow(3)
    }

    /** cubicInOut easing. */
    public fun cubicInOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t < 0.5) 4.0 * t * t * t else 1.0 - (-2.0 * t + 2.0).pow(3) / 2.0
    }

    /** quartIn easing. */
    public fun quartIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t.pow(4)
    }

    /** quartOut easing. */
    public fun quartOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return 1.0 - (1.0 - t).pow(4)
    }

    /** quartInOut easing. */
    public fun quartInOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t < 0.5) 8.0 * t.pow(4) else 1.0 - (-2.0 * t + 2.0).pow(4) / 2.0
    }

    /** quintIn easing. */
    public fun quintIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t.pow(5)
    }

    /** quintOut easing. */
    public fun quintOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return 1.0 - (1.0 - t).pow(5)
    }

    /** quintInOut easing. */
    public fun quintInOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t < 0.5) 16.0 * t.pow(5) else 1.0 - (-2.0 * t + 2.0).pow(5) / 2.0
    }

    /** sineIn easing. */
    public fun sineIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return 1.0 - cos(t * PI / 2.0)
    }

    /** sineOut easing. */
    public fun sineOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return sin(t * PI / 2.0)
    }

    /** sineInOut easing. */
    public fun sineInOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return -(cos(PI * t) - 1.0) / 2.0
    }

    /** expoIn easing. */
    public fun expoIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t == 0.0) 0.0 else 2.0.pow(10.0 * t - 10.0)
    }

    /** expoOut easing. */
    public fun expoOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t == 1.0) 1.0 else 1.0 - 2.0.pow(-10.0 * t)
    }

    /** expoInOut easing. */
    public fun expoInOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return when {
            t == 0.0 -> 0.0
            t == 1.0 -> 1.0
            t < 0.5 -> 2.0.pow(20.0 * t - 10.0) / 2.0
            else ->
                (2.0 - 2.0.pow(-20.0 * t + 10.0)) /
                    2.0
        }
    }

    /** circIn easing. */
    public fun circIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return 1.0 - sqrt(1.0 - t * t)
    }

    /** circOut easing. */
    public fun circOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return sqrt(1.0 - (t - 1.0) * (t - 1.0))
    }

    /** circInOut easing. */
    public fun circInOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t < 0.5) (1.0 - sqrt(1.0 - (2.0 * t).pow(2))) / 2.0 else (sqrt(1.0 - (-2.0 * t + 2.0).pow(2)) + 1.0) / 2.0
    }

    /** backIn easing. */
    public fun backIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return 2.70158 * t * t * t - 1.70158 * t * t
    }

    /** backOut easing. */
    public fun backOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return 1.0 + 2.70158 * (t - 1.0).pow(3) + 1.70158 * (t - 1.0).pow(2)
    }

    /** backInOut easing. */
    public fun backInOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t <
            0.5
        ) {
            ((2.0 * t).pow(2) * (3.59491 * 2.0 * t - 2.59491)) / 2.0
        } else {
            (
                (2.0 * t - 2.0).pow(2) *
                    (3.59491 * (t * 2.0 - 2.0) + 2.59491) +
                    2.0
            ) /
                2.0
        }
    }

    /** elasticOut easing. */
    public fun elasticOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t == 0.0 || t == 1.0) t else 2.0.pow(-10.0 * t) * sin((t * 10.0 - 0.75) * (2.0 * PI / 3.0)) + 1.0
    }

    /** elasticIn easing. */
    public fun elasticIn(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t == 0.0 || t == 1.0) t else -2.0.pow(10.0 * t - 10.0) * sin((t * 10.0 - 10.75) * (2.0 * PI / 3.0))
    }

    /** smoothStep easing. */
    public fun smoothStep(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    /** smootherStep easing. */
    public fun smootherStep(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0)
    }

    /** Bounce-out easing (piecewise parabolas). */
    public fun bounceOut(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        val n1 = 7.5625
        val d1 = 2.75
        return when {
            t < 1.0 / d1 -> n1 * t * t
            t < 2.0 / d1 -> n1 * (t - 1.5 / d1).pow(2) + 0.75
            t < 2.5 / d1 -> n1 * (t - 2.25 / d1).pow(2) + 0.9375
            else -> n1 * (t - 2.625 / d1).pow(2) + 0.984375
        }
    }

    /** Bounce-in easing. */
    public fun bounceIn(x: Double): Double = 1.0 - bounceOut(1.0 - x.coerceIn(0.0, 1.0))

    /** All curve names, for UI pickers and tests. */
    public val names: List<String> =
        listOf(
            "linear",
            "quadIn",
            "quadOut",
            "quadInOut",
            "cubicIn",
            "cubicOut",
            "cubicInOut",
            "quartIn",
            "quartOut",
            "quartInOut",
            "quintIn",
            "quintOut",
            "quintInOut",
            "sineIn",
            "sineOut",
            "sineInOut",
            "expoIn",
            "expoOut",
            "expoInOut",
            "circIn",
            "circOut",
            "circInOut",
            "backIn",
            "backOut",
            "backInOut",
            "elasticOut",
            "elasticIn",
            "smoothStep",
            "smootherStep",
            "bounceOut",
            "bounceIn",
        )

    /** Evaluates a curve by [name]; null when unknown. */
    public fun byName(
        name: String,
        x: Double,
    ): Double? =
        when (name) {
            "linear" -> linear(x)
            "quadIn" -> quadIn(x)
            "quadOut" -> quadOut(x)
            "quadInOut" -> quadInOut(x)
            "cubicIn" -> cubicIn(x)
            "cubicOut" -> cubicOut(x)
            "cubicInOut" -> cubicInOut(x)
            "quartIn" -> quartIn(x)
            "quartOut" -> quartOut(x)
            "quartInOut" -> quartInOut(x)
            "quintIn" -> quintIn(x)
            "quintOut" -> quintOut(x)
            "quintInOut" -> quintInOut(x)
            "sineIn" -> sineIn(x)
            "sineOut" -> sineOut(x)
            "sineInOut" -> sineInOut(x)
            "expoIn" -> expoIn(x)
            "expoOut" -> expoOut(x)
            "expoInOut" -> expoInOut(x)
            "circIn" -> circIn(x)
            "circOut" -> circOut(x)
            "circInOut" -> circInOut(x)
            "backIn" -> backIn(x)
            "backOut" -> backOut(x)
            "backInOut" -> backInOut(x)
            "elasticOut" -> elasticOut(x)
            "elasticIn" -> elasticIn(x)
            "smoothStep" -> smoothStep(x)
            "smootherStep" -> smootherStep(x)
            "bounceOut" -> bounceOut(x)
            "bounceIn" -> bounceIn(x)
            else -> null
        }
}

/**
 * Tracks scrub velocity from timestamped positions so the planner can
 * predict where the playhead will be when a render finishes and prefetch
 * in the direction of travel. Velocity is an EWMA over instantaneous
 * samples; a direction reversal resets it to avoid predicting backwards.
 */
public class ScrubVelocityTracker(
    private val alpha: Double = 0.4,
) {
    init {
        require(alpha > 0.0 && alpha <= 1.0) { "alpha must be in (0, 1]" }
    }

    private var lastFrame: Long = -1L
    private var lastNanos: Long = 0L
    private var velocity: Double = 0.0
    private var samples: Int = 0

    /** Current velocity in frames per second (signed). */
    public val framesPerSecond: Double get() = velocity

    /** Direction of travel: -1, 0 or +1. */
    public val direction: Int
        get() =
            when {
                velocity > 0.5 -> 1
                velocity < -0.5 -> -1
                else -> 0
            }

    /** True when scrubbing faster than [thresholdFps]. */
    public fun isFast(thresholdFps: Double = 120.0): Boolean = abs(velocity) > thresholdFps

    /** Records the playhead at [frame] at time [nowNanos]. */
    public fun onPosition(
        frame: Long,
        nowNanos: Long,
    ) {
        if (lastFrame >= 0L && nowNanos > lastNanos) {
            val dt = (nowNanos - lastNanos) / 1_000_000_000.0
            val instant = (frame - lastFrame) / dt
            velocity =
                if (samples == 0 || (instant > 0) != (velocity > 0)) {
                    instant
                } else {
                    velocity + alpha * (instant - velocity)
                }
            samples++
        }
        lastFrame = frame
        lastNanos = nowNanos
    }

    /**
     * Predicted frame after [horizonNanos], clamped to [0, lastFrame].
     * With no samples this is simply [currentFrame].
     */
    public fun predict(
        currentFrame: Long,
        horizonNanos: Long,
        lastFrame: Long,
    ): Long {
        if (samples == 0) return clampFrame(currentFrame, lastFrame)
        val delta = velocity * (horizonNanos / 1_000_000_000.0)
        return clampFrame(currentFrame + delta.roundToLong(), lastFrame)
    }

    /** Forgets velocity and position. */
    public fun reset() {
        lastFrame = -1L
        velocity = 0.0
        samples = 0
    }
}

/**
 * GOP (group-of-pictures) alignment helpers: checkpoint/keyframe frames sit
 * every [gopSize] frames, and reaching an arbitrary frame costs a decode
 * from the previous keyframe. The planner uses this to prefer prefetch
 * targets that share a GOP with the current position.
 */
public class GopLayout(
    public val gopSize: Long,
) {
    init {
        require(gopSize > 0L) { "gopSize must be positive" }
    }

    /** Index of the GOP containing [frame]. */
    public fun gopIndex(frame: Long): Long = frame / gopSize

    /** First (key) frame of the GOP containing [frame]. */
    public fun keyframeFor(frame: Long): Long = gopIndex(frame) * gopSize

    /** Frames that must be decoded from the keyframe to reach [frame]. */
    public fun decodeDistance(frame: Long): Long = frame - keyframeFor(frame)

    /** True when [frame] is itself a keyframe. */
    public fun isKeyframe(frame: Long): Boolean = frame % gopSize == 0L

    /** Next keyframe strictly after [frame]. */
    public fun nextKeyframe(frame: Long): Long = keyframeFor(frame) + gopSize

    /** True when both frames share a GOP. */
    public fun sameGop(
        a: Long,
        b: Long,
    ): Boolean = gopIndex(a) == gopIndex(b)

    /** Keyframes inside [fromFrame, toFrame], ascending. */
    public fun keyframesIn(
        fromFrame: Long,
        toFrame: Long,
    ): List<Long> {
        if (toFrame < fromFrame) return emptyList()
        val out = ArrayList<Long>()
        var k = if (isKeyframe(fromFrame)) fromFrame else nextKeyframe(fromFrame)
        while (k <= toFrame) {
            out.add(k)
            k += gopSize
        }
        return out
    }
}

/** One planned unit of preview work. */
public data class PlannedWork(
    val key: FrameKey,
    val quality: PreviewQuality,
    val intent: PreviewIntent,
    val priority: Int,
    val reason: String,
)

/**
 * Turns scrub state into an ordered work plan.
 *
 * Policy:
 * - While moving fast, ask for a proxy of the predicted landing frame
 *   first; exactness would arrive too late to be seen.
 * - While moving slowly or settled, ask for the exact still directly when
 *   the cost model says it fits the budget, otherwise proxy then full.
 * - Prefetch a small window ahead in the direction of travel at proxy
 *   quality, skipping frames already cached (the caller supplies the set).
 */
public class ScrubPlanner(
    public val gop: GopLayout = GopLayout(30L),
    public val costModel: RenderCostModel = RenderCostModel(),
    public val prefetchWindow: Int = 6,
    public val frameBudgetNanos: Long = 16_666_667L,
) {
    init {
        require(prefetchWindow >= 0) { "prefetchWindow must be >= 0" }
        require(frameBudgetNanos > 0L) { "frameBudgetNanos must be positive" }
    }

    /**
     * Plans work for a scrub at [currentFrame] moving with [tracker]
     * velocity. [cached] holds keys already available at any quality;
     * [exactCached] those available as exact stills.
     */
    public fun planScrub(
        compositionId: String,
        revision: Long,
        currentFrame: Long,
        lastFrame: Long,
        tracker: ScrubVelocityTracker,
        cached: Set<FrameKey> = emptySet(),
        exactCached: Set<FrameKey> = emptySet(),
    ): List<PlannedWork> {
        val out = ArrayList<PlannedWork>()
        val currentKey = FrameKey(compositionId, clampFrame(currentFrame, lastFrame), revision)
        val fast = tracker.isFast()
        val landing = tracker.predict(currentFrame, frameBudgetNanos * 2, lastFrame)
        val landingKey = FrameKey(compositionId, landing, revision)

        if (fast) {
            if (landingKey !in cached) {
                out.add(PlannedWork(landingKey, PreviewQuality.PROXY, PreviewIntent.SCRUB, 20, "predicted landing proxy"))
            }
            if (currentKey !in cached && currentKey != landingKey) {
                out.add(PlannedWork(currentKey, PreviewQuality.PROXY, PreviewIntent.SCRUB, 21, "current proxy"))
            }
        } else {
            val affordable = costModel.affordableQuality(frameBudgetNanos)
            if (currentKey !in exactCached) {
                if (affordable == PreviewQuality.FULL) {
                    out.add(PlannedWork(currentKey, PreviewQuality.FULL, PreviewIntent.SETTLE, 10, "exact still fits budget"))
                } else {
                    if (currentKey !in cached) {
                        out.add(PlannedWork(currentKey, PreviewQuality.PROXY, PreviewIntent.SCRUB, 20, "proxy first"))
                    }
                    out.add(PlannedWork(currentKey, PreviewQuality.FULL, PreviewIntent.SETTLE, 11, "exact still after proxy"))
                }
            }
        }

        val dir = tracker.direction
        if (dir != 0 && prefetchWindow > 0) {
            var step = 1
            var added = 0
            while (added < prefetchWindow && step <= prefetchWindow * 4) {
                val frame = currentFrame + dir.toLong() * step * PREFETCH_STRIDE
                if (frame < 0L || frame > lastFrame) break
                val key = FrameKey(compositionId, frame, revision)
                if (key !in cached) {
                    val gopBonus = if (gop.sameGop(currentFrame, frame)) 0 else 2
                    out.add(
                        PlannedWork(
                            key,
                            PreviewQuality.PROXY,
                            PreviewIntent.PREFETCH,
                            40 + added + gopBonus,
                            "prefetch ahead",
                        ),
                    )
                    added++
                }
                step++
            }
        }
        return out.sortedBy { it.priority }
    }

    /** Plans an explicit exact-still request (never a proxy substitute). */
    public fun planStill(
        compositionId: String,
        revision: Long,
        frame: Long,
        exactCached: Boolean,
    ): List<PlannedWork> {
        if (exactCached) return emptyList()
        val key = FrameKey(compositionId, max(0L, frame), revision)
        return listOf(PlannedWork(key, PreviewQuality.FULL, PreviewIntent.STILL, 0, "explicit still"))
    }

    /**
     * Quality to render first for [intent] given the budget: stills and
     * settles go full when affordable, scrubs go proxy when fast.
     */
    public fun firstQuality(
        intent: PreviewIntent,
        fast: Boolean,
    ): PreviewQuality =
        when (intent) {
            PreviewIntent.STILL -> PreviewQuality.FULL
            PreviewIntent.SETTLE -> costModel.affordableQuality(frameBudgetNanos)
            PreviewIntent.SCRUB -> if (fast) PreviewQuality.PROXY else costModel.affordableQuality(frameBudgetNanos)
            PreviewIntent.PREFETCH -> PreviewQuality.PROXY
        }

    public companion object {
        /** Frames between prefetch targets. */
        public const val PREFETCH_STRIDE: Long = 3L
    }
}

/**
 * Binary-heap priority queue for preview requests: lowest priority value
 * first, ties broken by newest generation first (latest wins), then by
 * insertion order. Stale generations can be purged in one pass.
 */
public class PreviewWorkQueue {
    private class Item(
        val request: PreviewRequest,
        val sequence: Long,
    )

    private val heap = ArrayList<Item>()
    private var sequence: Long = 0L

    /** Number of queued requests. */
    public val size: Int get() = heap.size

    /** True when empty. */
    public fun isEmpty(): Boolean = heap.isEmpty()

    /** Enqueues [request]. */
    public fun offer(request: PreviewRequest) {
        heap.add(Item(request, sequence++))
        siftUp(heap.size - 1)
    }

    /** Removes and returns the next request, or null. */
    public fun poll(): PreviewRequest? {
        if (heap.isEmpty()) return null
        val top = heap[0]
        val last = heap.removeAt(heap.size - 1)
        if (heap.isNotEmpty()) {
            heap[0] = last
            siftDown(0)
        }
        return top.request
    }

    /** Next request without removing it, or null. */
    public fun peek(): PreviewRequest? = heap.firstOrNull()?.request

    /**
     * Drops every queued request older than [generation].
     * Returns how many were dropped.
     */
    public fun purgeOlderThan(generation: Long): Int {
        val before = heap.size
        heap.removeAll { it.request.generation < generation }
        // Rebuild heap order after bulk removal.
        for (i in heap.size / 2 - 1 downTo 0) siftDown(i)
        return before - heap.size
    }

    /** Drops queued requests for [compositionId]; returns the count. */
    public fun purgeComposition(compositionId: String): Int {
        val before = heap.size
        heap.removeAll { it.request.key.compositionId == compositionId }
        for (i in heap.size / 2 - 1 downTo 0) siftDown(i)
        return before - heap.size
    }

    /** Removes everything. */
    public fun clear() {
        heap.clear()
    }

    /** Queued requests in the order they would be polled (snapshot). */
    public fun drainOrder(): List<PreviewRequest> = heap.sortedWith { a, b -> compare(a, b) }.map { it.request }

    private fun compare(
        a: Item,
        b: Item,
    ): Int {
        if (a.request.priority != b.request.priority) {
            return a.request.priority.compareTo(b.request.priority)
        }
        if (a.request.generation != b.request.generation) {
            return b.request.generation.compareTo(a.request.generation)
        }
        return a.sequence.compareTo(b.sequence)
    }

    private fun siftUp(start: Int) {
        var i = start
        while (i > 0) {
            val parent = (i - 1) / 2
            if (compare(heap[i], heap[parent]) >= 0) break
            swap(i, parent)
            i = parent
        }
    }

    private fun siftDown(start: Int) {
        var i = start
        while (true) {
            val left = i * 2 + 1
            val right = left + 1
            var smallest = i
            if (left < heap.size && compare(heap[left], heap[smallest]) < 0) smallest = left
            if (right < heap.size && compare(heap[right], heap[smallest]) < 0) smallest = right
            if (smallest == i) break
            swap(i, smallest)
            i = smallest
        }
    }

    private fun swap(
        a: Int,
        b: Int,
    ) {
        val tmp = heap[a]
        heap[a] = heap[b]
        heap[b] = tmp
    }
}

/** Interpolates between two frame indices with an easing curve. */
public fun easedFrame(
    from: Long,
    to: Long,
    t: Double,
    easing: (Double) -> Double,
): Long {
    val e = easing(t.coerceIn(0.0, 1.0))
    return from + ((to - from) * e).roundToLong()
}

/** Smallest frame distance covering [frames] around [center], capped. */
public fun windowRadius(
    frames: Collection<Long>,
    center: Long,
    cap: Long,
): Long {
    var radius = 0L
    for (frame in frames) {
        radius = max(radius, min(cap, abs(frame - center)))
    }
    return radius
}
