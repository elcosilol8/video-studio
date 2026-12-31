package com.rotalex.videostudio.core.engine.distributed

/**
 * Failure recovery planning (idea 75): when workers die, leases expire or
 * a whole availability zone drops, the coordinator computes a recovery
 * plan from queue/manifest state: what to requeue, what is already safe
 * in the CAS, and whether the render can still meet its deadline.
 */

/** Health of one worker as the coordinator sees it. */
public enum class WorkerHealth { HEALTHY, SUSPECT, DEAD }

/** Worker liveness record. */
public data class WorkerLiveness(
    public val workerId: String,
    public val health: WorkerHealth,
    public val lastHeartbeatCounter: Long,
    public val completedTasks: Int,
    public val failedTasks: Int,
) {
    init {
        require(workerId.isNotBlank()) { "workerId required" }
        require(lastHeartbeatCounter >= 0L) { "counter must not be negative" }
        require(completedTasks >= 0 && failedTasks >= 0) { "task counts must not be negative" }
    }

    /** Failure rate in [0,1]; 0 when no task finished. */
    public val failureRate: Double
        get() {
            val total = completedTasks + failedTasks
            return if (total == 0) 0.0 else failedTasks.toDouble() / total
        }

    /** True when this worker should stop receiving new leases. */
    public val shouldDrain: Boolean
        get() = health == WorkerHealth.DEAD || (health == WorkerHealth.SUSPECT && failureRate > 0.5)
}

/** Recovery actions computed from current state. */
public data class RecoveryPlan(
    public val requeueTaskIds: List<String>,
    public val deadTaskIds: List<String>,
    public val safeCompletedSegments: Int,
    public val remainingSegments: Int,
    public val healthyWorkers: Int,
    public val canFinish: Boolean,
    public val reason: String,
)

/** Pure recovery planning over queue statistics and worker liveness. */
public object FailureRecovery {
    /** Classifies worker health from heartbeat age in logical counters. */
    public fun classifyHealth(
        lastHeartbeatCounter: Long,
        nowCounter: Long,
        suspectAfter: Long,
        deadAfter: Long,
    ): WorkerHealth {
        require(suspectAfter > 0L && deadAfter > suspectAfter) { "bad heartbeat thresholds" }
        val age = nowCounter - lastHeartbeatCounter
        return when {
            age <= suspectAfter -> WorkerHealth.HEALTHY
            age <= deadAfter -> WorkerHealth.SUSPECT
            else -> WorkerHealth.DEAD
        }
    }

    /**
     * Builds a recovery plan. [expiredLeaseTaskIds] come from the queue's
     * reclaim step; dead tasks need a policy decision, not silent retries.
     */
    public fun plan(
        stats: QueueStats,
        workers: List<WorkerLiveness>,
        expiredLeaseTaskIds: List<String>,
        deadTaskIds: List<String>,
    ): RecoveryPlan {
        val healthy = workers.count { it.health == WorkerHealth.HEALTHY && !it.shouldDrain }
        val remaining = stats.queued + stats.leased
        val canFinish = deadTaskIds.isEmpty() && (remaining == 0 || healthy > 0)
        val reason =
            when {
                deadTaskIds.isNotEmpty() -> "dead tasks need intervention: $deadTaskIds"
                remaining > 0 && healthy == 0 -> "work remains but no healthy worker"
                remaining == 0 && stats.completed == stats.total -> "render complete"
                else -> "requeue expired leases and continue"
            }
        return RecoveryPlan(
            requeueTaskIds = expiredLeaseTaskIds.sorted(),
            deadTaskIds = deadTaskIds.sorted(),
            safeCompletedSegments = stats.completed,
            remainingSegments = remaining,
            healthyWorkers = healthy,
            canFinish = canFinish,
            reason = reason,
        )
    }

    /**
     * Deadline feasibility: remaining estimated work spread over healthy
     * workers versus the deadline budget, with a safety factor.
     */
    public fun canMeetDeadline(
        remainingCostMillis: Long,
        healthyWorkers: Int,
        deadlineMillis: Long,
        safetyFactor: Double = 1.5,
    ): Boolean {
        require(remainingCostMillis >= 0L && deadlineMillis >= 0L) { "times must not be negative" }
        require(safetyFactor >= 1.0) { "safetyFactor must be at least 1" }
        if (remainingCostMillis == 0L) return true
        if (healthyWorkers <= 0) return false
        val projected = remainingCostMillis.toDouble() / healthyWorkers * safetyFactor
        return projected <= deadlineMillis
    }

    /** Workers to drain before the next lease round. */
    public fun workersToDrain(workers: List<WorkerLiveness>): List<String> = workers.filter { it.shouldDrain }.map { it.workerId }.sorted()
}
