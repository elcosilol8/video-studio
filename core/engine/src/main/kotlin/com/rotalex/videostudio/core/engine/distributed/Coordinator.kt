package com.rotalex.videostudio.core.engine.distributed

import com.rotalex.videostudio.core.engine.segments.CasKey
import com.rotalex.videostudio.core.engine.segments.SegmentManifest
import com.rotalex.videostudio.core.engine.segments.SegmentObjectState

/**
 * Render coordinator (idea 75): owns the manifest + queue pair for one
 * distributed render and folds worker completions into manifest state.
 * A segment becomes READY in the manifest only when the queue accepted
 * the completion (fencing) AND the CAS holds the verified object.
 */

/** Coordinator view of render progress. */
public data class CoordinatorProgress(
    public val totalSegments: Int,
    public val readySegments: Int,
    public val leasedSegments: Int,
    public val queuedSegments: Int,
    public val deadSegments: Int,
) {
    /** True when the render can concat. */
    public val isComplete: Boolean get() = totalSegments > 0 && readySegments == totalSegments

    /** Ready fraction in [0,1]. */
    public val readyFraction: Double
        get() = if (totalSegments == 0) 1.0 else readySegments.toDouble() / totalSegments
}

/**
 * Stateful coordinator. Not thread-safe: the transport layer serializes
 * calls (single-threaded event loop or a lock), keeping this logic pure
 * of concurrency primitives.
 */
public class RenderCoordinator(
    initialManifest: SegmentManifest,
    private val cas: RemoteCas,
    maxAttempts: Int = 3,
    leaseDurationCounters: Long = 100L,
) {
    private var manifest: SegmentManifest = initialManifest
    private val queue: WorkQueue = WorkQueue(maxAttempts, leaseDurationCounters)
    private val clock: LamportClock = LamportClock("coordinator")

    init {
        val tasks =
            manifest.entries.filter { !it.isUsable }.map { entry ->
                SegmentTask(
                    taskId = taskIdFor(entry.segmentIndex),
                    segmentIndex = entry.segmentIndex,
                    range = entry.range,
                    expectedKey = entry.key,
                    priority = entry.range.frameCount.toInt(),
                    estimatedCostMillis = entry.range.frameCount * 10L,
                )
            }
        queue.enqueueAll(tasks)
    }

    /** Current manifest snapshot. */
    public fun manifest(): SegmentManifest = manifest

    /** Current logical time. */
    public fun now(): LamportTimestamp = clock.now()

    /** Leases next work to a worker; null when nothing is available. */
    public fun leaseNext(workerId: String): Pair<SegmentTask, Lease>? {
        val timestamp = clock.tick()
        return queue.lease(workerId, timestamp)
    }

    /** Heartbeat from a worker holding a lease. */
    public fun heartbeat(
        taskId: String,
        fencingToken: Long,
    ): Boolean = queue.heartbeat(taskId, fencingToken, clock.tick())

    /**
     * Folds a worker completion into the manifest. The CAS check happens
     * before queue completion so a worker cannot complete a segment whose
     * bytes never arrived.
     */
    public fun complete(
        taskId: String,
        fencingToken: Long,
        resultKey: CasKey,
        contentDigestHex: String,
        byteSize: Long,
        encodeMillis: Long,
    ): CompletionResult {
        val metadata = cas.metadata(resultKey)
        if (metadata == null || metadata.contentDigestHex != contentDigestHex || metadata.byteSize != byteSize) {
            return CompletionResult.WrongResultKey(taskId, resultKey, resultKey)
        }
        val result = queue.complete(taskId, fencingToken, resultKey)
        if (result is CompletionResult.Accepted) {
            val index = segmentIndexOf(taskId)
            val entry = manifest.entries[index]
            manifest =
                manifest.withEntry(
                    entry.copy(
                        state = SegmentObjectState.READY,
                        byteSize = byteSize,
                        contentDigestHex = contentDigestHex,
                        encodeMillis = encodeMillis,
                    ),
                )
        }
        clock.tick()
        return result
    }

    /** Records a worker failure; returns the task's new state. */
    public fun fail(
        taskId: String,
        fencingToken: Long,
        error: String,
    ): TaskState? {
        clock.tick()
        return queue.fail(taskId, fencingToken, error)
    }

    /** Reclaims expired leases; returns reclaimed task ids. */
    public fun reclaimExpired(): List<String> = queue.reclaimExpired(clock.tick().counter)

    /** Progress snapshot. */
    public fun progress(): CoordinatorProgress {
        val stats = queue.stats()
        val ready = manifest.entries.count { it.isUsable }
        return CoordinatorProgress(
            totalSegments = manifest.entries.size,
            readySegments = ready,
            leasedSegments = stats.leased,
            queuedSegments = stats.queued,
            deadSegments = stats.dead,
        )
    }

    /** Dead tasks needing operator intervention or a policy change. */
    public fun deadTasks(): List<SegmentTask> = queue.deadTasks()

    public companion object {
        /** Canonical task id for a segment index. */
        public fun taskIdFor(segmentIndex: Int): String {
            require(segmentIndex >= 0) { "segmentIndex must not be negative" }
            return "segment-" + segmentIndex
        }

        /** Segment index parsed from a canonical task id. */
        public fun segmentIndexOf(taskId: String): Int {
            require(taskId.startsWith("segment-")) { "bad task id: $taskId" }
            return taskId.removePrefix("segment-").toIntOrNull()
                ?: throw IllegalArgumentException("bad task id: $taskId")
        }
    }
}
