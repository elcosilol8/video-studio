package com.rotalex.videostudio.core.engine.preview

/**
 * Renders one preview frame. Implementations must poll [token] and abort
 * with [PreviewCancelledException] when it fires; returning a frame for a
 * cancelled token is allowed but the coordinator will drop it as stale.
 */
public fun interface PreviewRenderer {
    /** Renders [key] at [quality] with full size [fullSize]. */
    public fun render(
        key: FrameKey,
        quality: PreviewQuality,
        fullSize: FrameSize,
        token: CancellationToken,
        nowNanos: Long,
    ): PreviewFrame
}

/** Counters describing coordinator behavior, for diagnostics and tests. */
public data class PreviewMetrics(
    val requests: Long,
    val servedFromRam: Long,
    val servedFromCas: Long,
    val rendered: Long,
    val droppedStale: Long,
    val cancelled: Long,
    val failed: Long,
    val proxiesShown: Long,
    val exactStillsShown: Long,
)

/**
 * Coordinates preview serving for one composition: latest-wins generations,
 * RAM LRU, CAS-backed exact stills, scrub planning and cancellation.
 *
 * The model is pull-based and deterministic: callers submit intents and
 * then [pump] work; there are no hidden threads. A production host drives
 * [pump] from its render thread and feeds real timestamps; tests drive it
 * with synthetic time and a fake renderer.
 *
 * Display rule: [displayedFrame] only ever moves to a frame of the current
 * generation. A proxy may be displayed while scrubbing, but
 * [displayedIsExactStill] stays false until a full frame lands, so the UI
 * can badge proxies and never mistakes one for the exact still.
 */
public class PreviewCoordinator(
    public val compositionId: String,
    public val fullSize: FrameSize,
    private val renderer: PreviewRenderer,
    public val ramCache: RamLruCache = RamLruCache(64L * 1024 * 1024),
    casStore: CasStore = InMemoryCasStore(),
    public val planner: ScrubPlanner = ScrubPlanner(),
) {
    /** CAS still index backing exact frames across restarts. */
    public val stillIndex: StillIndex = StillIndex(casStore)

    /** Latest-wins generation gate. */
    public val gate: GenerationGate = GenerationGate()

    /** In-flight work registry. */
    public val inFlight: InFlightRegistry = InFlightRegistry()

    /** Pending work queue. */
    public val queue: PreviewWorkQueue = PreviewWorkQueue()

    /** Scrub velocity tracker feeding the planner. */
    public val velocity: ScrubVelocityTracker = ScrubVelocityTracker()

    private var revision: Long = 0L
    private var displayed: PreviewFrame? = null
    private var displayedGeneration: Long = -1L
    private val outcomes = ArrayList<PreviewOutcome>()

    private var requests: Long = 0L
    private var servedFromRam: Long = 0L
    private var servedFromCas: Long = 0L
    private var rendered: Long = 0L
    private var droppedStale: Long = 0L
    private var cancelled: Long = 0L
    private var failed: Long = 0L
    private var proxiesShown: Long = 0L
    private var exactStillsShown: Long = 0L

    /** Current document revision; edits bump it via [onDocumentEdited]. */
    public val currentRevision: Long get() = revision

    /** Frame currently on screen, or null before the first publish. */
    public val displayedFrame: PreviewFrame? get() = displayed

    /** Generation that produced [displayedFrame]. */
    public val displayedFrameGeneration: Long get() = displayedGeneration

    /** True only when the on-screen frame is the exact still. */
    public val displayedIsExactStill: Boolean get() = displayed?.isExactStill == true

    /** Outcomes produced since the last [drainOutcomes]. */
    public fun drainOutcomes(): List<PreviewOutcome> {
        val out = outcomes.toList()
        outcomes.clear()
        return out
    }

    /** Current metrics snapshot. */
    public fun metrics(): PreviewMetrics =
        PreviewMetrics(
            requests,
            servedFromRam,
            servedFromCas,
            rendered,
            droppedStale,
            cancelled,
            failed,
            proxiesShown,
            exactStillsShown,
        )

    /**
     * Handles a scrub move to [frame]: opens a new generation (cancelling
     * older work), plans proxy/prefetch work and queues it. Returns the
     * generation number for this move.
     */
    public fun onScrub(
        frame: Long,
        lastFrame: Long,
        nowNanos: Long,
    ): Long {
        velocity.onPosition(frame, nowNanos)
        val generation = gate.advance()
        inFlight.cancelOlderThan(generation)
        queue.purgeOlderThan(generation)
        val plan =
            planner.planScrub(
                compositionId,
                revision,
                frame,
                lastFrame,
                velocity,
                cached = ramCache.keysByRecency().toSet(),
                exactCached = exactCachedKeys(frame),
            )
        for (work in plan) {
            requests++
            queue.offer(PreviewRequest(work.key, work.quality, work.intent, generation))
        }
        return generation
    }

    /**
     * Handles settle (pointer up / pause) at [frame]: exact still wanted.
     * Opens a new generation and queues proxy-then-full or full directly,
     * per the cost model. Returns the generation.
     */
    public fun onSettle(
        frame: Long,
        lastFrame: Long,
        nowNanos: Long,
    ): Long {
        val generation = gate.advance()
        inFlight.cancelOlderThan(generation)
        queue.purgeOlderThan(generation)
        val key = FrameKey(compositionId, clampFrame(frame, lastFrame), revision)
        if (ramCache.peek(key, PreviewQuality.FULL) != null ||
            stillIndex.addressFor(key) != null
        ) {
            requests++
            queue.offer(PreviewRequest(key, PreviewQuality.FULL, PreviewIntent.SETTLE, generation))
            return generation
        }
        val first = planner.firstQuality(PreviewIntent.SETTLE, fast = false)
        if (first != PreviewQuality.FULL && ramCache.peek(key, PreviewQuality.PROXY) == null) {
            requests++
            queue.offer(PreviewRequest(key, PreviewQuality.PROXY, PreviewIntent.SCRUB, generation))
        }
        requests++
        queue.offer(PreviewRequest(key, PreviewQuality.FULL, PreviewIntent.SETTLE, generation))
        return generation
    }

    /**
     * Explicit exact-still request. Never satisfied by a proxy: the queued
     * request is FULL/STILL and [pump] will render if no exact copy exists
     * in RAM or CAS. Returns the generation.
     */
    public fun requestStill(frame: Long): Long {
        val generation = gate.advance()
        inFlight.cancelOlderThan(generation)
        queue.purgeOlderThan(generation)
        val key = FrameKey(compositionId, maxOf(0L, frame), revision)
        requests++
        queue.offer(PreviewRequest(key, PreviewQuality.FULL, PreviewIntent.STILL, generation))
        return generation
    }

    /**
     * Document edited: bumps the revision, cancels in-flight work, purges
     * the queue and drops now-orphaned cache/index entries.
     */
    public fun onDocumentEdited() {
        revision++
        val generation = gate.advance(CancellationReason.DOCUMENT_EDITED)
        inFlight.cancelOlderThan(generation, CancellationReason.DOCUMENT_EDITED)
        queue.purgeOlderThan(generation)
        ramCache.invalidateRevision(compositionId, revision)
        stillIndex.invalidateRevision(compositionId, revision)
    }

    /** Cancels everything and clears the display (composition closed). */
    public fun close() {
        gate.cancelCurrent(CancellationReason.COMPOSITION_CLOSED)
        inFlight.cancelAll(CancellationReason.COMPOSITION_CLOSED)
        queue.clear()
        displayed?.let { ramCache.unpin(it.key) }
        displayed = null
        displayedGeneration = -1L
    }

    /**
     * Processes up to [maxItems] queued requests at time [nowNanos],
     * publishing results that are still current. Returns how many queued
     * items were processed.
     */
    public fun pump(
        nowNanos: Long,
        maxItems: Int = Int.MAX_VALUE,
    ): Int {
        var processed = 0
        while (processed < maxItems) {
            val request = queue.poll() ?: break
            processed++
            process(request, nowNanos)
        }
        return processed
    }

    /** Processes until the queue is empty; returns processed count. */
    public fun pumpAll(nowNanos: Long): Int = pump(nowNanos, Int.MAX_VALUE)

    private fun exactCachedKeys(aroundFrame: Long): Set<FrameKey> {
        val out = HashSet<FrameKey>()
        for (key in ramCache.keysByRecency()) {
            if (ramCache.peek(key, PreviewQuality.FULL) != null) out.add(key)
        }
        val current = FrameKey(compositionId, maxOf(0L, aroundFrame), revision)
        if (stillIndex.addressFor(current) != null) out.add(current)
        return out
    }

    private fun process(
        request: PreviewRequest,
        nowNanos: Long,
    ) {
        if (gate.isStale(request.generation)) {
            droppedStale++
            outcomes.add(PreviewOutcome.Superseded(request, gate.currentGeneration))
            return
        }
        if (request.isExpired(nowNanos)) {
            cancelled++
            outcomes.add(PreviewOutcome.Cancelled(request, CancellationReason.DEADLINE_EXCEEDED))
            return
        }
        val fromRam = ramCache.get(request.key, request.quality)
        if (fromRam != null) {
            servedFromRam++
            publish(request, fromRam, fromCache = true)
            return
        }
        if (request.quality == PreviewQuality.FULL) {
            val fromCas = stillIndex.loadStill(request.key, fullSize, nowNanos)
            if (fromCas != null) {
                ramCache.put(fromCas)
                servedFromCas++
                publish(request, fromCas, fromCache = true)
                return
            }
        }
        val token = inFlight.register(request.generation, request.key.canonical())
        try {
            val frame = renderer.render(request.key, request.quality, fullSize, token, nowNanos)
            rendered++
            planner.costModel.observe(request.quality, frame.renderCostNanos)
            ramCache.put(frame)
            if (frame.isExactStill) {
                stillIndex.storeStill(frame, nowNanos)
            }
            publish(request, frame, fromCache = false)
        } catch (e: PreviewCancelledException) {
            cancelled++
            outcomes.add(PreviewOutcome.Cancelled(request, e.reason))
        } catch (e: RuntimeException) {
            failed++
            outcomes.add(PreviewOutcome.Failed(request, e.message ?: e::class.simpleName ?: "error"))
        } finally {
            inFlight.finish(token)
        }
    }

    private fun publish(
        request: PreviewRequest,
        frame: PreviewFrame,
        fromCache: Boolean,
    ) {
        val isDisplayIntent = request.intent != PreviewIntent.PREFETCH
        if (isDisplayIntent) {
            if (!gate.tryPublish(request.generation)) {
                droppedStale++
                outcomes.add(PreviewOutcome.Superseded(request, gate.currentGeneration))
                return
            }
            // A proxy of the same generation may be replaced by its still;
            // tryPublish above already advanced the published marker, so a
            // same-generation upgrade is handled by direct display update.
            displayed?.let { if (it.key != frame.key) ramCache.unpin(it.key) }
            displayed = frame
            displayedGeneration = request.generation
            ramCache.pin(frame.key)
            if (frame.isExactStill) exactStillsShown++ else proxiesShown++
        }
        outcomes.add(PreviewOutcome.Ready(request, frame, fromCache))
    }

    /**
     * Same-generation upgrade path: after a proxy was displayed for the
     * current generation, its exact still arrives with the same generation
     * number. [pump] routes through [process]; this helper lets hosts that
     * render out-of-band offer the upgrade directly.
     */
    public fun offerUpgrade(
        frame: PreviewFrame,
        generation: Long,
    ): Boolean {
        if (!gate.isCurrent(generation)) {
            droppedStale++
            return false
        }
        val current = displayed
        if (current != null && current.key == frame.key && current.isExactStill && !frame.isExactStill) {
            return false // never downgrade an exact still to a proxy
        }
        ramCache.put(frame)
        displayed = frame
        displayedGeneration = generation
        ramCache.pin(frame.key)
        if (frame.isExactStill) exactStillsShown++ else proxiesShown++
        return true
    }
}
