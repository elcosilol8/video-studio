package com.rotalex.videostudio.core.engine.preview

/**
 * Latest-wins gate for preview requests.
 *
 * Every new user intent (scrub move, settle, still) opens a new generation.
 * Only work stamped with the current generation may publish its result;
 * anything older is dropped at the publish boundary even if it finished
 * rendering. This is what makes fast scrubbing safe: renders may complete
 * out of order, but the screen only ever moves forward to the newest ask.
 *
 * The gate is deliberately single-threaded in contract: callers serialize
 * access (the UI/coordinator thread), renderers only read their token.
 */
public class GenerationGate {
    private var current: Long = 0L
    private var token: CancellationToken = CancellationToken()
    private var published: Long = -1L
    private var droppedStale: Long = 0L
    private var opened: Long = 0L

    /** The current (newest) generation number; starts at 0. */
    public val currentGeneration: Long get() = current

    /** Cancellation token of the current generation. */
    public val currentToken: CancellationToken get() = token

    /** Newest generation whose result was accepted for display, or -1. */
    public val lastPublishedGeneration: Long get() = published

    /** How many stale results were dropped at the publish boundary. */
    public val droppedStaleCount: Long get() = droppedStale

    /** How many generations have been opened. */
    public val openedCount: Long get() = opened

    /**
     * Opens a new generation, cancelling the previous generation's token so
     * in-flight renders can stop early. Returns the new generation number.
     */
    public fun advance(reason: CancellationReason = CancellationReason.USER_GESTURE_ENDED): Long {
        token.cancel(reason)
        current++
        opened++
        token = CancellationToken()
        return current
    }

    /** True when [generation] is the current generation. */
    public fun isCurrent(generation: Long): Boolean = generation == current

    /** True when [generation] has been superseded by a newer one. */
    public fun isStale(generation: Long): Boolean = generation < current

    /**
     * Attempts to publish a result produced for [generation].
     * Returns true exactly when it is current; re-publishing the same
     * generation is allowed so a proxy can be upgraded to its exact still.
     * Stale attempts are counted and rejected.
     */
    public fun tryPublish(generation: Long): Boolean {
        if (generation != current || generation < published) {
            droppedStale++
            return false
        }
        published = generation
        return true
    }

    /**
     * Publishes [value] if [generation] is current, running [sink] with it.
     * Returns true when the sink ran.
     */
    public fun <T> publishIfCurrent(
        generation: Long,
        value: T,
        sink: (T) -> Unit,
    ): Boolean {
        if (!tryPublish(generation)) return false
        sink(value)
        return true
    }

    /** Cancels the current generation without opening a new one. */
    public fun cancelCurrent(reason: CancellationReason) {
        token.cancel(reason)
    }

    /** Resets to the initial state (composition switch). */
    public fun reset() {
        token.cancel(CancellationReason.COMPOSITION_CLOSED)
        current = 0L
        published = -1L
        droppedStale = 0L
        opened = 0L
        token = CancellationToken()
    }
}

/**
 * Tracks in-flight preview work per generation so superseded renders can be
 * cancelled in bulk and completion can be awaited deterministically in
 * tests. Work is registered with a token; [cancelOlderThan] cancels every
 * token whose generation is older than the given one.
 */
public class InFlightRegistry {
    private class Entry(
        val generation: Long,
        val token: CancellationToken,
        val label: String,
    )

    private val entries = ArrayList<Entry>()
    private var completed: Long = 0L
    private var cancelled: Long = 0L

    /** Number of registered, not yet finished units of work. */
    public val inFlightCount: Int get() = entries.size

    /** Total units finished normally. */
    public val completedCount: Long get() = completed

    /** Total units cancelled through this registry. */
    public val cancelledCount: Long get() = cancelled

    /** Registers work; returns its token. */
    public fun register(
        generation: Long,
        label: String,
    ): CancellationToken {
        val token = CancellationToken()
        entries.add(Entry(generation, token, label))
        return token
    }

    /** Marks the work owning [token] finished; unknown tokens are ignored. */
    public fun finish(token: CancellationToken) {
        val index = entries.indexOfFirst { it.token === token }
        if (index >= 0) {
            entries.removeAt(index)
            if (token.isCancelled) cancelled++ else completed++
        }
    }

    /**
     * Cancels every in-flight unit older than [generation].
     * Returns how many were newly cancelled.
     */
    public fun cancelOlderThan(
        generation: Long,
        reason: CancellationReason = CancellationReason.USER_GESTURE_ENDED,
    ): Int {
        var count = 0
        for (entry in entries) {
            if (entry.generation < generation && entry.token.cancel(reason)) count++
        }
        return count
    }

    /** Cancels everything in flight; returns how many were newly cancelled. */
    public fun cancelAll(reason: CancellationReason): Int {
        var count = 0
        for (entry in entries) {
            if (entry.token.cancel(reason)) count++
        }
        return count
    }

    /** Labels of in-flight work for [generation], in registration order. */
    public fun labelsFor(generation: Long): List<String> = entries.filter { it.generation == generation }.map { it.label }

    /** Oldest in-flight generation, or null when idle. */
    public fun oldestGeneration(): Long? = entries.minOfOrNull { it.generation }

    /** True when nothing is in flight. */
    public fun isIdle(): Boolean = entries.isEmpty()
}

/**
 * Coalesces a burst of scrub positions into at most one pending request:
 * while a render is busy, newer positions replace the pending one instead
 * of queueing behind it. The classic "latest wins" mailbox.
 */
public class LatestWinsMailbox<T> {
    private var pending: T? = null
    private var offered: Long = 0L
    private var replaced: Long = 0L
    private var taken: Long = 0L

    /** True when a value is waiting to be taken. */
    public val hasPending: Boolean get() = pending != null

    /** Total values offered. */
    public val offeredCount: Long get() = offered

    /** Values overwritten before being taken. */
    public val replacedCount: Long get() = replaced

    /** Values actually taken by the consumer. */
    public val takenCount: Long get() = taken

    /**
     * Offers [value], replacing any pending value.
     * Returns the replaced value, or null when the mailbox was empty.
     */
    public fun offer(value: T): T? {
        offered++
        val old = pending
        if (old != null) replaced++
        pending = value
        return old
    }

    /** Takes the pending value, or null when empty. */
    public fun take(): T? {
        val value = pending
        pending = null
        if (value != null) taken++
        return value
    }

    /** Peeks without taking. */
    public fun peek(): T? = pending

    /** Drops the pending value without counting it as taken. */
    public fun clear(): T? {
        val value = pending
        pending = null
        return value
    }
}

/**
 * Debounces settle requests: a still is only due once the scrub position
 * has been stable for [quietNanos]. Time is injected by the caller so the
 * behavior is deterministic under test.
 */
public class SettleDebouncer(
    public val quietNanos: Long,
) {
    init {
        require(quietNanos >= 0L) { "quietNanos must be >= 0" }
    }

    private var lastMoveNanos: Long = Long.MIN_VALUE
    private var lastFrame: Long = -1L
    private var settledFrame: Long = -1L

    /** Records a scrub move to [frame] at [nowNanos]. */
    public fun onMove(
        frame: Long,
        nowNanos: Long,
    ) {
        lastFrame = frame
        lastMoveNanos = nowNanos
    }

    /** True when the position has been quiet long enough to settle. */
    public fun isSettleDue(nowNanos: Long): Boolean {
        if (lastFrame < 0L || lastFrame == settledFrame) return false
        return nowNanos - lastMoveNanos >= quietNanos
    }

    /** Frame awaiting settle, or null. */
    public fun pendingFrame(): Long? = if (lastFrame >= 0L && lastFrame != settledFrame) lastFrame else null

    /** Marks [frame] settled so it is not requested again. */
    public fun markSettled(frame: Long) {
        settledFrame = frame
    }

    /** Nanoseconds until settle is due at [nowNanos]; 0 when due/none. */
    public fun nanosUntilDue(nowNanos: Long): Long {
        if (pendingFrame() == null) return 0L
        val remaining = quietNanos - (nowNanos - lastMoveNanos)
        return if (remaining > 0L) remaining else 0L
    }

    /** Forgets all state. */
    public fun reset() {
        lastMoveNanos = Long.MIN_VALUE
        lastFrame = -1L
        settledFrame = -1L
    }
}
