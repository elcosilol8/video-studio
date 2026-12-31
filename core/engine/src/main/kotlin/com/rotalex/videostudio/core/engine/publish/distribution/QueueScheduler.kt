package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.platforms.Platform

/**
 * Due-job selection for the publish worker. Many accounts and platforms share
 * one worker pool; selection must be fair (no account starves), polite
 * (per-platform rate limits and daily quotas), and deterministic (same queue
 * state, same pick order, so incidents replay).
 */

data class WorkerCapacity(
    val maxConcurrent: Int,
    val perPlatformConcurrent: Map<Platform, Int> = emptyMap(),
    val perAccountConcurrent: Int = 2,
) {
    init {
        require(maxConcurrent >= 1) { "maxConcurrent must be positive" }
        require(perAccountConcurrent >= 1) { "perAccountConcurrent must be positive" }
    }

    fun platformLimit(platform: Platform): Int = perPlatformConcurrent[platform] ?: maxConcurrent
}

data class SelectionResult(
    val selected: List<PublishJob>,
    val deferred: List<DeferredJob>,
)

data class DeferredJob(
    val job: PublishJob,
    val reason: String,
)

object QueueScheduler {
    /**
     * Picks the next batch to run. Ordering: overdue retries first (they are
     * already late), then earliest scheduled instant, with round-robin
     * fairness across accounts inside the same urgency class.
     */
    fun select(
        jobs: List<PublishJob>,
        nowEpochSecond: Long,
        capacity: WorkerCapacity,
        running: List<PublishJob> = emptyList(),
        quotas: Map<Platform, DailyQuota> = emptyMap(),
        buckets: Map<Platform, TokenBucket> = emptyMap(),
        dayKey: String = "",
    ): SelectionResult {
        val due = jobs.filter { isDue(it, nowEpochSecond) }
        val ordered = fairOrder(due)
        val selected = mutableListOf<PublishJob>()
        val deferred = mutableListOf<DeferredJob>()
        val runningByPlatform = running.groupingBy { it.target.platform }.eachCount().toMutableMap()
        val runningByAccount = running.groupingBy { it.target.accountId }.eachCount().toMutableMap()
        var runningTotal = running.size

        for (job in ordered) {
            val platform = job.target.platform
            val account = job.target.accountId
            val reason =
                when {
                    runningTotal >= capacity.maxConcurrent -> "worker capacity reached"
                    (runningByPlatform[platform] ?: 0) >= capacity.platformLimit(platform) ->
                        "platform concurrency limit for ${platform.id}"
                    (runningByAccount[account] ?: 0) >= capacity.perAccountConcurrent ->
                        "account concurrency limit for $account"
                    quotas[platform]?.let { quota ->
                        val rolled =
                            if (quota.dayKey != dayKey) {
                                quota.copy(usedToday = 0, dayKey = dayKey)
                            } else {
                                quota
                            }
                        rolled.exhausted
                    } == true -> "daily quota exhausted for ${platform.id}"
                    buckets[platform]?.let { it.availableTokens(nowEpochSecond) < 1.0 } == true ->
                        "rate limit for ${platform.id}"
                    else -> null
                }
            if (reason != null) {
                deferred += DeferredJob(job, reason)
                continue
            }
            buckets[platform]?.tryAcquire(nowEpochSecond)
            selected += job
            runningTotal++
            runningByPlatform[platform] = (runningByPlatform[platform] ?: 0) + 1
            runningByAccount[account] = (runningByAccount[account] ?: 0) + 1
        }
        // Not-yet-due jobs are reported too, so the queue view is complete.
        val notDue = jobs.filter { !isDue(it, nowEpochSecond) && !it.isTerminal }
        for (job in notDue) {
            deferred += DeferredJob(job, notDueReason(job, nowEpochSecond))
        }
        return SelectionResult(selected, deferred)
    }

    fun isDue(
        job: PublishJob,
        nowEpochSecond: Long,
    ): Boolean {
        val runnableState =
            job.state in
                setOf(
                    JobState.APPROVED,
                    JobState.SCHEDULED,
                    JobState.FAILED_RETRYABLE,
                )
        if (!runnableState) return false
        if (job.scheduledEpochSecond > nowEpochSecond) return false
        val nextAttempt = job.nextAttemptEpochSecond
        return nextAttempt == null || nextAttempt <= nowEpochSecond
    }

    private fun notDueReason(
        job: PublishJob,
        nowEpochSecond: Long,
    ): String =
        when {
            job.state == JobState.PENDING_APPROVAL -> "awaiting approval"
            job.state == JobState.DRAFT -> "still a draft"
            job.scheduledEpochSecond > nowEpochSecond ->
                "scheduled in ${job.scheduledEpochSecond - nowEpochSecond}s"
            job.nextAttemptEpochSecond != null && job.nextAttemptEpochSecond > nowEpochSecond ->
                "retry backoff until ${job.nextAttemptEpochSecond}"
            else -> "not runnable in state ${job.state}"
        }

    /**
     * Round-robin across accounts within urgency classes: retries (attempts
     * > 0) before first attempts, each class ordered by scheduled instant,
     * accounts taking turns so one prolific account cannot monopolise.
     */
    fun fairOrder(jobs: List<PublishJob>): List<PublishJob> {
        val retries = jobs.filter { it.attempts > 0 }
        val fresh = jobs.filter { it.attempts == 0 }
        return roundRobinByAccount(retries) + roundRobinByAccount(fresh)
    }

    private fun roundRobinByAccount(jobs: List<PublishJob>): List<PublishJob> {
        val byAccount =
            jobs
                .groupBy { it.target.accountId }
                .mapValues { (_, accountJobs) ->
                    ArrayDeque(
                        accountJobs.sortedWith(
                            compareBy<PublishJob> { it.scheduledEpochSecond }.thenBy { it.id },
                        ),
                    )
                }
        val accountOrder = byAccount.keys.sorted()
        val result = mutableListOf<PublishJob>()
        var remaining = jobs.size
        while (remaining > 0) {
            for (account in accountOrder) {
                val queue = byAccount.getValue(account)
                if (queue.isNotEmpty()) {
                    result += queue.removeFirst()
                    remaining--
                }
            }
        }
        return result
    }

    /** Earliest instant at which any queued job becomes due, if any. */
    fun nextWakeEpoch(
        jobs: List<PublishJob>,
        nowEpochSecond: Long,
    ): Long? =
        jobs
            .filter { !it.isTerminal }
            .mapNotNull { job ->
                when (job.state) {
                    JobState.APPROVED, JobState.SCHEDULED ->
                        maxOf(job.scheduledEpochSecond, job.nextAttemptEpochSecond ?: 0)
                    JobState.FAILED_RETRYABLE -> job.nextAttemptEpochSecond
                    else -> null
                }
            }.filter { it > nowEpochSecond }
            .minOrNull()

    /** Queue health summary for dashboards and vigilance. */
    fun health(
        jobs: List<PublishJob>,
        nowEpochSecond: Long,
    ): QueueHealth {
        val overdue =
            jobs.filter {
                isDue(it, nowEpochSecond) && it.scheduledEpochSecond < nowEpochSecond - 3600
            }
        return QueueHealth(
            total = jobs.size,
            due = jobs.count { isDue(it, nowEpochSecond) },
            overdueOverOneHour = overdue.size,
            awaitingApproval = jobs.count { it.state == JobState.PENDING_APPROVAL },
            failedFinal = jobs.count { it.state == JobState.FAILED_FINAL },
            verified = jobs.count { it.state == JobState.VERIFIED },
            oldestDueAgeSeconds =
                jobs
                    .filter { isDue(it, nowEpochSecond) }
                    .maxOfOrNull { nowEpochSecond - it.scheduledEpochSecond } ?: 0,
        )
    }
}

data class QueueHealth(
    val total: Int,
    val due: Int,
    val overdueOverOneHour: Int,
    val awaitingApproval: Int,
    val failedFinal: Int,
    val verified: Int,
    val oldestDueAgeSeconds: Long,
) {
    val needsAttention: Boolean
        get() = overdueOverOneHour > 0 || failedFinal > 0
}
