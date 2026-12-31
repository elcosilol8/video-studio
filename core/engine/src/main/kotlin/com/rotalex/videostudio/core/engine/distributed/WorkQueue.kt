package com.rotalex.videostudio.core.engine.distributed

import com.rotalex.videostudio.core.engine.segments.CasKey
import com.rotalex.videostudio.core.engine.segments.FrameRange

/**
 * Distributed work queue with leases and fencing (idea 75).
 *
 * A segment task is leased to one worker for a bounded logical duration.
 * Every lease carries a monotonically increasing fencing token; completion
 * is accepted only from the current token holder. A slow or partitioned
 * worker that wakes up after its lease expired therefore cannot overwrite
 * a newer result: its token is stale and the queue rejects it.
 */

/** Lifecycle of one queued segment task. */
public enum class TaskState { QUEUED, LEASED, COMPLETED, FAILED, DEAD }

/** One unit of distributed work: encode one GOP-aligned segment. */
public data class SegmentTask(
    public val taskId: String,
    public val segmentIndex: Int,
    public val range: FrameRange,
    public val expectedKey: CasKey,
    public val priority: Int = 0,
    public val estimatedCostMillis: Long = 0L,
) {
    init {
        require(taskId.isNotBlank()) { "taskId required" }
        require(segmentIndex >= 0) { "segmentIndex must not be negative" }
        require(estimatedCostMillis >= 0L) { "estimatedCostMillis must not be negative" }
    }
}

/** A granted lease. [fencingToken] increases on every (re)lease of the task. */
public data class Lease(
    public val taskId: String,
    public val workerId: String,
    public val fencingToken: Long,
    public val grantedAt: LamportTimestamp,
    public val expiresAtCounter: Long,
) {
    init {
        require(taskId.isNotBlank() && workerId.isNotBlank()) { "taskId/workerId required" }
        require(fencingToken > 0L) { "fencingToken must be positive" }
    }

    /** True when [counter] is past expiry. */
    public fun isExpiredAt(counter: Long): Boolean = counter > expiresAtCounter
}

/** Outcome of a completion attempt. */
public sealed interface CompletionResult {
    /** Accepted; result key recorded. */
    public data class Accepted(
        public val taskId: String,
        public val resultKey: CasKey,
    ) : CompletionResult

    /** Rejected: caller's fencing token is stale. */
    public data class StaleFencingToken(
        public val taskId: String,
        public val presented: Long,
        public val current: Long,
    ) : CompletionResult

    /** Rejected: task already completed (idempotent duplicate). */
    public data class AlreadyCompleted(
        public val taskId: String,
        public val resultKey: CasKey,
    ) : CompletionResult

    /** Rejected: unknown task. */
    public data class UnknownTask(
        public val taskId: String,
    ) : CompletionResult

    /** Rejected: result key differs from the expected segment key. */
    public data class WrongResultKey(
        public val taskId: String,
        public val expected: CasKey,
        public val actual: CasKey,
    ) : CompletionResult
}

/** Queue snapshot counters for scheduling decisions. */
public data class QueueStats(
    public val queued: Int,
    public val leased: Int,
    public val completed: Int,
    public val failed: Int,
    public val dead: Int,
) {
    /** Total tasks known. */
    public val total: Int get() = queued + leased + completed + failed + dead

    /** Completion fraction in [0,1]. */
    public val completionFraction: Double get() = if (total == 0) 1.0 else completed.toDouble() / total
}

/**
 * In-memory reference queue implementing the lease/fencing contract.
 * Production transports (HTTP, message broker) must preserve these
 * semantics; this class is the executable specification and test double.
 * Time is logical: callers pass the current Lamport counter.
 */
public class WorkQueue(
    public val maxAttempts: Int = 3,
    public val leaseDurationCounters: Long = 100L,
) {
    init {
        require(maxAttempts > 0) { "maxAttempts must be positive" }
        require(leaseDurationCounters > 0L) { "leaseDurationCounters must be positive" }
    }

    private class Record(
        val task: SegmentTask,
        var state: TaskState = TaskState.QUEUED,
        var attempts: Int = 0,
        var fencingToken: Long = 0L,
        var lease: Lease? = null,
        var resultKey: CasKey? = null,
        var lastError: String = "",
    )

    private val records = linkedMapOf<String, Record>()
    private var nextFencingToken: Long = 1L

    /** Enqueues a task; duplicate task ids are rejected. */
    public fun enqueue(task: SegmentTask): Boolean {
        if (records.containsKey(task.taskId)) return false
        records[task.taskId] = Record(task)
        return true
    }

    /** Enqueues many tasks; returns how many were newly added. */
    public fun enqueueAll(tasks: List<SegmentTask>): Int = tasks.count { enqueue(it) }

    /**
     * Leases the highest-priority queued (or expired-lease) task to
     * [workerId]. Expired leases are reclaimed first. Null when no work.
     */
    public fun lease(
        workerId: String,
        now: LamportTimestamp,
    ): Pair<SegmentTask, Lease>? {
        require(workerId.isNotBlank()) { "workerId required" }
        reclaimExpired(now.counter)
        val candidate =
            records.values
                .filter { it.state == TaskState.QUEUED }
                .sortedWith(
                    compareByDescending<Record> { it.task.priority }
                        .thenBy { it.task.segmentIndex }
                        .thenBy { it.task.taskId },
                ).firstOrNull() ?: return null
        candidate.attempts += 1
        candidate.fencingToken = nextFencingToken++
        val lease =
            Lease(
                taskId = candidate.task.taskId,
                workerId = workerId,
                fencingToken = candidate.fencingToken,
                grantedAt = now,
                expiresAtCounter = now.counter + leaseDurationCounters,
            )
        candidate.lease = lease
        candidate.state = TaskState.LEASED
        return candidate.task to lease
    }

    /** Extends a live lease; false when the token is stale or expired. */
    public fun heartbeat(
        taskId: String,
        fencingToken: Long,
        now: LamportTimestamp,
    ): Boolean {
        val record = records[taskId] ?: return false
        val lease = record.lease ?: return false
        if (record.state != TaskState.LEASED || lease.fencingToken != fencingToken) return false
        if (lease.isExpiredAt(now.counter)) return false
        record.lease = lease.copy(expiresAtCounter = now.counter + leaseDurationCounters)
        return true
    }

    /**
     * Completes a task. Fencing is checked before anything else: a stale
     * worker learns its token is stale even if its result happens to match.
     */
    public fun complete(
        taskId: String,
        fencingToken: Long,
        resultKey: CasKey,
    ): CompletionResult {
        val record = records[taskId] ?: return CompletionResult.UnknownTask(taskId)
        if (record.state == TaskState.COMPLETED) {
            val existing = record.resultKey!!
            return if (existing == resultKey) {
                CompletionResult.AlreadyCompleted(taskId, existing)
            } else {
                CompletionResult.WrongResultKey(taskId, existing, resultKey)
            }
        }
        if (fencingToken != record.fencingToken) {
            return CompletionResult.StaleFencingToken(taskId, fencingToken, record.fencingToken)
        }
        if (resultKey != record.task.expectedKey) {
            return CompletionResult.WrongResultKey(taskId, record.task.expectedKey, resultKey)
        }
        record.state = TaskState.COMPLETED
        record.resultKey = resultKey
        record.lease = null
        return CompletionResult.Accepted(taskId, resultKey)
    }

    /**
     * Fails a leased task: requeued while attempts remain, DEAD afterwards.
     * Stale-token failures are ignored (the task belongs to someone else).
     */
    public fun fail(
        taskId: String,
        fencingToken: Long,
        error: String,
    ): TaskState? {
        val record = records[taskId] ?: return null
        if (record.state != TaskState.LEASED || fencingToken != record.fencingToken) return record.state
        record.lastError = error
        record.lease = null
        record.state = if (record.attempts >= maxAttempts) TaskState.DEAD else TaskState.QUEUED
        return record.state
    }

    /** Reclaims expired leases back to QUEUED (or DEAD when attempts spent). */
    public fun reclaimExpired(nowCounter: Long): List<String> {
        val reclaimed = mutableListOf<String>()
        for (record in records.values) {
            val lease = record.lease ?: continue
            if (record.state == TaskState.LEASED && lease.isExpiredAt(nowCounter)) {
                record.lease = null
                record.state = if (record.attempts >= maxAttempts) TaskState.DEAD else TaskState.QUEUED
                reclaimed.add(record.task.taskId)
            }
        }
        return reclaimed
    }

    /** Current state of a task, null when unknown. */
    public fun stateOf(taskId: String): TaskState? = records[taskId]?.state

    /** Attempts spent on a task, null when unknown. */
    public fun attemptsOf(taskId: String): Int? = records[taskId]?.attempts

    /** Recorded result key of a completed task. */
    public fun resultOf(taskId: String): CasKey? = records[taskId]?.resultKey

    /** Snapshot counters. */
    public fun stats(): QueueStats =
        QueueStats(
            queued = records.values.count { it.state == TaskState.QUEUED },
            leased = records.values.count { it.state == TaskState.LEASED },
            completed = records.values.count { it.state == TaskState.COMPLETED },
            failed = records.values.count { it.state == TaskState.FAILED },
            dead = records.values.count { it.state == TaskState.DEAD },
        )

    /** True when every task completed. */
    public fun isDone(): Boolean = records.values.all { it.state == TaskState.COMPLETED }

    /** Tasks that will never complete without intervention. */
    public fun deadTasks(): List<SegmentTask> = records.values.filter { it.state == TaskState.DEAD }.map { it.task }
}
