package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.core.BackoffPolicy
import com.rotalex.videostudio.core.engine.engine2.core.BackpressureRejected
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Ids
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.core.UnknownEntity

/**
 * The strict-engine scheduler: canonical chunks + reservations + fairness.
 *
 * A job is a frame range for one account/project. Submission splits it
 * canonically (always; no opt-in), enqueues chunk tasks, and dispatch
 * grants a reservation before a task may run. Completion releases the
 * reservation and charges fairness accounting. Failures retry with seeded
 * backoff up to a bound, then fail the job explicitly — never silently.
 *
 * Everything is driven by logical time supplied by the caller, so a whole
 * schedule replays deterministically in tests.
 */

enum class JobPriority(
    val rank: Int,
) {
    BACKGROUND(0),
    NORMAL(1),
    HIGH(2),
    INTERACTIVE(3),
    ;

    /** Priority after waiting: aging prevents background starvation. */
    fun aged(
        waitedMillis: Long,
        agingStepMillis: Long,
    ): JobPriority {
        if (agingStepMillis <= 0) return this
        val steps = (waitedMillis / agingStepMillis).toInt()
        val newRank = minOf(INTERACTIVE.rank, rank + steps)
        return entries.first { it.rank == newRank }
    }
}

enum class TaskState { QUEUED, RUNNING, RETRY_WAIT, DONE, FAILED, CANCELLED }

enum class JobState { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class JobSpec(
    val account: AccountId,
    val project: ProjectId,
    val range: FrameRange,
    val priority: JobPriority = JobPriority.NORMAL,
    val resourcesPerChunk: ResourceVector = ResourceVector(cpuSlots = 1, memoryBytes = 256L * 1024 * 1024),
    val leaseMillis: Long = 120_000,
    val maxAttempts: Int = 3,
    val label: String = "",
) {
    init {
        require(!range.isEmpty) { "job range must be non-empty" }
        require(leaseMillis > 0)
        require(maxAttempts >= 1)
    }
}

data class ChunkTask(
    val id: String,
    val jobId: String,
    val account: AccountId,
    val chunk: Chunk,
    val priority: JobPriority,
    val sequence: Long,
    val submittedAt: LogicalTime,
    val state: TaskState,
    val attempts: Int,
    val reservationId: String?,
    val nextAttemptAt: LogicalTime?,
    val lastError: String?,
) {
    fun waitedMillis(now: LogicalTime): Long = maxOf(0L, now - submittedAt)
}

data class Job(
    val id: String,
    val spec: JobSpec,
    val submittedAt: LogicalTime,
    val taskIds: List<String>,
    val state: JobState,
    val finishedAt: LogicalTime?,
) {
    fun progress(tasks: List<ChunkTask>): Double {
        if (tasks.isEmpty()) return 1.0
        val doneFrames = tasks.filter { it.state == TaskState.DONE }.sumOf { it.chunk.frames }
        val total = tasks.sumOf { it.chunk.frames }
        return if (total == 0L) 1.0 else doneFrames.toDouble() / total.toDouble()
    }
}

data class Dispatch(
    val task: ChunkTask,
    val reservation: Reservation,
)

data class SchedulerConfig(
    val maxQueuedTasks: Int = 10_000,
    val agingStepMillis: Long = 60_000,
    val splitPolicy: SplitPolicy = SplitPolicy.DEFAULT,
    val backoff: BackoffPolicy = BackoffPolicy(baseMillis = 1_000, maxMillis = 60_000, seed = 42),
) {
    init {
        require(maxQueuedTasks > 0)
        require(agingStepMillis >= 0)
    }
}

class Scheduler(
    private val ledger: ReservationLedger,
    private val fairness: FairnessTracker = FairnessTracker(),
    private val config: SchedulerConfig = SchedulerConfig(),
) {
    private val jobs = LinkedHashMap<String, Job>()
    private val tasks = LinkedHashMap<String, ChunkTask>()
    private var jobSequence: Long = 0
    private var taskSequence: Long = 0

    fun submit(
        spec: JobSpec,
        now: LogicalTime,
        cost: FrameCostModel = FrameCostModel.UNIFORM,
    ): Outcome<Job> {
        val plan = CanonicalSplitter.split(spec.range, config.splitPolicy, cost)
        val queued = tasks.values.count { it.state == TaskState.QUEUED || it.state == TaskState.RETRY_WAIT }
        if (queued + plan.chunks.size > config.maxQueuedTasks) {
            return Outcome.err(BackpressureRejected("scheduler", queued, config.maxQueuedTasks))
        }
        jobSequence++
        val jobId = Ids.sequential("job", jobSequence)
        val taskIds = mutableListOf<String>()
        for (chunk in plan.chunks) {
            taskSequence++
            val taskId = Ids.sequential("task", taskSequence)
            tasks[taskId] =
                ChunkTask(
                    id = taskId,
                    jobId = jobId,
                    account = spec.account,
                    chunk = chunk,
                    priority = spec.priority,
                    sequence = taskSequence,
                    submittedAt = now,
                    state = TaskState.QUEUED,
                    attempts = 0,
                    reservationId = null,
                    nextAttemptAt = null,
                    lastError = null,
                )
            taskIds += taskId
        }
        val job = Job(jobId, spec, now, taskIds, JobState.QUEUED, null)
        jobs[jobId] = job
        return Outcome.ok(job)
    }

    /**
     * Dispatch up to [maxDispatch] runnable tasks. Order: aged priority
     * first, then fairness virtual finish, then submission sequence.
     * A task is only dispatched with a granted reservation; tasks that
     * cannot reserve stay queued (head-of-line blocking is avoided by
     * trying later tasks that may fit).
     */
    fun dispatch(
        maxDispatch: Int,
        now: LogicalTime,
    ): List<Dispatch> {
        require(maxDispatch >= 0)
        promoteRetries(now)
        val runnable = tasks.values.filter { it.state == TaskState.QUEUED }
        val ordered = orderTasks(runnable, now)
        val dispatched = mutableListOf<Dispatch>()
        for (task in ordered) {
            if (dispatched.size >= maxDispatch) break
            val job = jobs[task.jobId] ?: continue
            if (job.state == JobState.CANCELLED || job.state == JobState.FAILED) continue
            val request =
                ReservationRequest(
                    account = task.account,
                    owner = task.id,
                    resources = job.spec.resourcesPerChunk,
                    leaseMillis = job.spec.leaseMillis,
                )
            when (val outcome = ledger.tryReserve(request, now)) {
                is ReserveOutcome.Granted -> {
                    val running =
                        task.copy(
                            state = TaskState.RUNNING,
                            attempts = task.attempts + 1,
                            reservationId = outcome.reservation.id,
                            nextAttemptAt = null,
                        )
                    tasks[task.id] = running
                    if (job.state == JobState.QUEUED) {
                        jobs[job.id] = job.copy(state = JobState.RUNNING)
                    }
                    dispatched += Dispatch(running, outcome.reservation)
                }
                is ReserveOutcome.Deferred -> continue // try a later, smaller task
                is ReserveOutcome.Rejected -> {
                    // Can never run (exceeds capacity/quota): fail loudly now
                    // instead of queueing forever.
                    tasks[task.id] =
                        task.copy(
                            state = TaskState.FAILED,
                            lastError = outcome.error.toString(),
                        )
                    refreshJobState(task.jobId, now)
                }
            }
        }
        return dispatched
    }

    private fun orderTasks(
        runnable: List<ChunkTask>,
        now: LogicalTime,
    ): List<ChunkTask> {
        val byPriority = runnable.groupBy { it.priority.aged(it.waitedMillis(now), config.agingStepMillis) }
        val ordered = mutableListOf<ChunkTask>()
        for (priority in JobPriority.entries.sortedByDescending { it.rank }) {
            val group = byPriority[priority] ?: continue
            ordered +=
                fairness.orderFairly(
                    items = group,
                    accountOf = { it.account },
                    workOf = { it.chunk.estimatedCost },
                    sequenceOf = { it.sequence },
                )
        }
        return ordered
    }

    fun completeTask(
        taskId: String,
        now: LogicalTime,
    ): Outcome<ChunkTask> {
        val task = tasks[taskId] ?: return Outcome.err(UnknownEntity("task", taskId))
        if (task.state != TaskState.RUNNING) {
            return Outcome.err(StateConflict(taskId, "running", task.state.name.lowercase()))
        }
        task.reservationId?.let { ledger.release(it, now) }
        val done = task.copy(state = TaskState.DONE, reservationId = null, lastError = null)
        tasks[taskId] = done
        fairness.recordWork(task.account, task.chunk.estimatedCost)
        refreshJobState(task.jobId, now)
        return Outcome.ok(done)
    }

    fun failTask(
        taskId: String,
        error: String,
        now: LogicalTime,
    ): Outcome<ChunkTask> {
        val task = tasks[taskId] ?: return Outcome.err(UnknownEntity("task", taskId))
        if (task.state != TaskState.RUNNING) {
            return Outcome.err(StateConflict(taskId, "running", task.state.name.lowercase()))
        }
        task.reservationId?.let { ledger.release(it, now) }
        val job = jobs[task.jobId]
        val maxAttempts = job?.spec?.maxAttempts ?: 1
        val updated =
            if (task.attempts < maxAttempts) {
                val delay = config.backoff.delayForAttempt(task.attempts - 1, task.id)
                task.copy(
                    state = TaskState.RETRY_WAIT,
                    reservationId = null,
                    nextAttemptAt = now + delay,
                    lastError = error,
                )
            } else {
                task.copy(state = TaskState.FAILED, reservationId = null, lastError = error)
            }
        tasks[taskId] = updated
        refreshJobState(task.jobId, now)
        return Outcome.ok(updated)
    }

    fun cancelJob(
        jobId: String,
        now: LogicalTime,
    ): Outcome<Job> {
        val job = jobs[jobId] ?: return Outcome.err(UnknownEntity("job", jobId))
        if (job.state == JobState.DONE || job.state == JobState.FAILED) {
            return Outcome.err(StateConflict(jobId, "active", job.state.name.lowercase()))
        }
        for (taskId in job.taskIds) {
            val task = tasks[taskId] ?: continue
            if (task.state == TaskState.DONE || task.state == TaskState.FAILED) continue
            task.reservationId?.let { ledger.release(it, now) }
            tasks[taskId] = task.copy(state = TaskState.CANCELLED, reservationId = null)
        }
        val cancelled = job.copy(state = JobState.CANCELLED, finishedAt = now)
        jobs[jobId] = cancelled
        return Outcome.ok(cancelled)
    }

    /**
     * Requeue running tasks whose reservation lease expired (worker died).
     * The attempt counts; exceeding maxAttempts fails the task.
     */
    fun reapExpiredLeases(now: LogicalTime): List<ChunkTask> {
        val reaped = mutableListOf<ChunkTask>()
        for (task in tasks.values.filter { it.state == TaskState.RUNNING }) {
            val reservation = task.reservationId?.let { ledger.get(it, now) }
            val expired = reservation == null || reservation.state != ReservationState.ACTIVE
            if (!expired) continue
            val job = jobs[task.jobId]
            val maxAttempts = job?.spec?.maxAttempts ?: 1
            val updated =
                if (task.attempts < maxAttempts) {
                    task.copy(
                        state = TaskState.RETRY_WAIT,
                        reservationId = null,
                        nextAttemptAt = now + config.backoff.delayForAttempt(task.attempts - 1, task.id),
                        lastError = "reservation lease expired",
                    )
                } else {
                    task.copy(state = TaskState.FAILED, reservationId = null, lastError = "reservation lease expired")
                }
            tasks[task.id] = updated
            reaped += updated
            refreshJobState(task.jobId, now)
        }
        return reaped
    }

    private fun promoteRetries(now: LogicalTime) {
        for (task in tasks.values.filter { it.state == TaskState.RETRY_WAIT }) {
            val at = task.nextAttemptAt
            if (at != null && now >= at) {
                tasks[task.id] = task.copy(state = TaskState.QUEUED, nextAttemptAt = null)
            }
        }
    }

    private fun refreshJobState(
        jobId: String,
        now: LogicalTime,
    ) {
        val job = jobs[jobId] ?: return
        if (job.state == JobState.CANCELLED) return
        val jobTasks = job.taskIds.mapNotNull { tasks[it] }
        val newState =
            when {
                jobTasks.all { it.state == TaskState.DONE } -> JobState.DONE
                jobTasks.any { it.state == TaskState.FAILED } &&
                    jobTasks.none {
                        it.state == TaskState.QUEUED ||
                            it.state == TaskState.RUNNING ||
                            it.state == TaskState.RETRY_WAIT
                    } -> JobState.FAILED
                jobTasks.any { it.state == TaskState.RUNNING } -> JobState.RUNNING
                else -> job.state
            }
        if (newState != job.state) {
            jobs[jobId] =
                job.copy(
                    state = newState,
                    finishedAt = if (newState == JobState.DONE || newState == JobState.FAILED) now else job.finishedAt,
                )
        }
    }

    fun job(jobId: String): Job? = jobs[jobId]

    fun task(taskId: String): ChunkTask? = tasks[taskId]

    fun tasksOf(jobId: String): List<ChunkTask> = jobs[jobId]?.taskIds?.mapNotNull { tasks[it] } ?: emptyList()

    fun allJobs(): List<Job> = jobs.values.sortedBy { it.id }

    data class SchedulerStats(
        val jobsByState: Map<String, Int>,
        val tasksByState: Map<String, Int>,
        val queuedFrames: Long,
        val runningFrames: Long,
        val doneFrames: Long,
    )

    fun stats(): SchedulerStats =
        SchedulerStats(
            jobsByState =
                jobs.values
                    .groupingBy { it.state.name }
                    .eachCount()
                    .toSortedMap(),
            tasksByState =
                tasks.values
                    .groupingBy { it.state.name }
                    .eachCount()
                    .toSortedMap(),
            queuedFrames = tasks.values.filter { it.state == TaskState.QUEUED }.sumOf { it.chunk.frames },
            runningFrames = tasks.values.filter { it.state == TaskState.RUNNING }.sumOf { it.chunk.frames },
            doneFrames = tasks.values.filter { it.state == TaskState.DONE }.sumOf { it.chunk.frames },
        )

    fun render(now: LogicalTime): String =
        buildString {
            val s = stats()
            appendLine("scheduler jobs=${s.jobsByState} tasks=${s.tasksByState}")
            appendLine("frames queued=${s.queuedFrames} running=${s.runningFrames} done=${s.doneFrames}")
            append(ledger.render(now))
            append(fairness.render())
        }
}
