package com.rotalex.videostudio.core.engine.engine2.encode

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.core.BackoffPolicy
import com.rotalex.videostudio.core.engine.engine2.core.BackpressureRejected
import com.rotalex.videostudio.core.engine.engine2.core.Ids
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.core.UnknownEntity

/**
 * Encode worker pool (phase-4 deviation fix).
 *
 * Phase 4 encoded inline on the scheduler thread: one slow encode stalled
 * dispatch for every account, and there was no bound on concurrent encoder
 * processes (memory!). This pool is the bounded, explicit replacement:
 *
 *  - fixed worker count, each worker runs at most one segment at a time;
 *  - bounded queue with backpressure rejection (typed, never silent drop);
 *  - per-account in-flight cap so one account cannot occupy every worker;
 *  - deterministic assignment: least-loaded eligible worker, index tie-break;
 *  - retries with seeded backoff, drain/shutdown states, full metrics.
 *
 * The pool is a model: actual encoder processes are driven by the caller
 * through [EncodeExecutor] in the repo integration; here assignment,
 * accounting and lifecycle are pure and testable.
 */

enum class WorkerState { IDLE, BUSY, DRAINING, STOPPED }

enum class PoolState { RUNNING, DRAINING, STOPPED }

enum class EncodeTaskState { QUEUED, RUNNING, RETRY_WAIT, DONE, FAILED, CANCELLED }

data class EncodeWorker(
    val id: String,
    val index: Int,
    val state: WorkerState,
    val currentTaskId: String?,
    val completedTasks: Long,
    val failedTasks: Long,
    val busyMillisTotal: Long,
    val lastAssignedAt: LogicalTime?,
)

data class EncodeTask(
    val id: String,
    val account: AccountId,
    val segment: EncodeSegment,
    val sequence: Long,
    val submittedAt: LogicalTime,
    val state: EncodeTaskState,
    val attempts: Int,
    val workerId: String?,
    val startedAt: LogicalTime?,
    val nextAttemptAt: LogicalTime?,
    val lastError: String?,
    val outputBytes: Long?,
)

data class EncodePoolConfig(
    val workers: Int,
    val maxQueued: Int,
    val maxInFlightPerAccount: Int,
    val maxAttempts: Int = 3,
    val backoff: BackoffPolicy = BackoffPolicy(500, 30_000, seed = 7),
) {
    init {
        require(workers in 1..256)
        require(maxQueued > 0)
        require(maxInFlightPerAccount in 1..workers)
        require(maxAttempts >= 1)
    }

    companion object {
        val DEFAULT = EncodePoolConfig(workers = 4, maxQueued = 512, maxInFlightPerAccount = 2)
    }
}

data class EncodeAssignment(
    val task: EncodeTask,
    val worker: EncodeWorker,
)

class EncodePool(
    private val config: EncodePoolConfig,
) {
    private val workers = LinkedHashMap<String, EncodeWorker>()
    private val tasks = LinkedHashMap<String, EncodeTask>()
    private var sequence: Long = 0
    private var poolState: PoolState = PoolState.RUNNING

    init {
        for (i in 0 until config.workers) {
            val id = Ids.sequential("enc", i.toLong(), 3)
            workers[id] = EncodeWorker(id, i, WorkerState.IDLE, null, 0, 0, 0, null)
        }
    }

    fun state(): PoolState = poolState

    fun workers(): List<EncodeWorker> = workers.values.sortedBy { it.index }

    fun task(id: String): EncodeTask? = tasks[id]

    fun allTasks(): List<EncodeTask> = tasks.values.sortedBy { it.sequence }

    fun submit(
        account: AccountId,
        segment: EncodeSegment,
        now: LogicalTime,
    ): Outcome<EncodeTask> {
        if (poolState != PoolState.RUNNING) {
            return Outcome.err(StateConflict("encode_pool", "running", poolState.name.lowercase()))
        }
        val queued =
            tasks.values.count {
                it.state == EncodeTaskState.QUEUED || it.state == EncodeTaskState.RETRY_WAIT
            }
        if (queued >= config.maxQueued) {
            return Outcome.err(BackpressureRejected("encode_pool", queued, config.maxQueued))
        }
        sequence++
        val task =
            EncodeTask(
                id = Ids.sequential("enctask", sequence),
                account = account,
                segment = segment,
                sequence = sequence,
                submittedAt = now,
                state = EncodeTaskState.QUEUED,
                attempts = 0,
                workerId = null,
                startedAt = null,
                nextAttemptAt = null,
                lastError = null,
                outputBytes = null,
            )
        tasks[task.id] = task
        return Outcome.ok(task)
    }

    /**
     * Assign queued tasks to idle workers. Fairness: tasks are considered
     * in submission order but an account at its in-flight cap is skipped
     * (not blocking other accounts). Worker choice: fewest completed tasks,
     * then lowest index — deterministic and load-spreading.
     */
    fun assign(now: LogicalTime): List<EncodeAssignment> {
        promoteRetries(now)
        val assignments = mutableListOf<EncodeAssignment>()
        val queued =
            tasks.values
                .filter { it.state == EncodeTaskState.QUEUED }
                .sortedBy { it.sequence }
        for (task in queued) {
            val inFlight =
                tasks.values.count {
                    it.account == task.account && it.state == EncodeTaskState.RUNNING
                }
            if (inFlight >= config.maxInFlightPerAccount) continue
            val worker =
                workers.values
                    .filter { it.state == WorkerState.IDLE }
                    .minWithOrNull(compareBy<EncodeWorker> { it.completedTasks + it.failedTasks }.thenBy { it.index })
                    ?: break
            val runningTask =
                task.copy(
                    state = EncodeTaskState.RUNNING,
                    attempts = task.attempts + 1,
                    workerId = worker.id,
                    startedAt = now,
                    nextAttemptAt = null,
                )
            val busyWorker =
                worker.copy(
                    state = WorkerState.BUSY,
                    currentTaskId = task.id,
                    lastAssignedAt = now,
                )
            tasks[task.id] = runningTask
            workers[worker.id] = busyWorker
            assignments += EncodeAssignment(runningTask, busyWorker)
        }
        return assignments
    }

    fun complete(
        taskId: String,
        outputBytes: Long,
        now: LogicalTime,
    ): Outcome<EncodeTask> {
        require(outputBytes >= 0)
        val task = tasks[taskId] ?: return Outcome.err(UnknownEntity("encode_task", taskId))
        if (task.state != EncodeTaskState.RUNNING) {
            return Outcome.err(StateConflict(taskId, "running", task.state.name.lowercase()))
        }
        releaseWorker(task, now, success = true)
        val done = task.copy(state = EncodeTaskState.DONE, workerId = null, outputBytes = outputBytes)
        tasks[taskId] = done
        return Outcome.ok(done)
    }

    fun fail(
        taskId: String,
        error: String,
        now: LogicalTime,
    ): Outcome<EncodeTask> {
        val task = tasks[taskId] ?: return Outcome.err(UnknownEntity("encode_task", taskId))
        if (task.state != EncodeTaskState.RUNNING) {
            return Outcome.err(StateConflict(taskId, "running", task.state.name.lowercase()))
        }
        releaseWorker(task, now, success = false)
        val updated =
            if (task.attempts < config.maxAttempts) {
                task.copy(
                    state = EncodeTaskState.RETRY_WAIT,
                    workerId = null,
                    lastError = error,
                    nextAttemptAt = now + config.backoff.delayForAttempt(task.attempts - 1, task.id),
                )
            } else {
                task.copy(state = EncodeTaskState.FAILED, workerId = null, lastError = error)
            }
        tasks[taskId] = updated
        return Outcome.ok(updated)
    }

    fun cancel(
        taskId: String,
        now: LogicalTime,
    ): Outcome<EncodeTask> {
        val task = tasks[taskId] ?: return Outcome.err(UnknownEntity("encode_task", taskId))
        if (task.state == EncodeTaskState.DONE || task.state == EncodeTaskState.FAILED) {
            return Outcome.err(StateConflict(taskId, "active", task.state.name.lowercase()))
        }
        if (task.state == EncodeTaskState.RUNNING) releaseWorker(task, now, success = false)
        val cancelled = task.copy(state = EncodeTaskState.CANCELLED, workerId = null)
        tasks[taskId] = cancelled
        return Outcome.ok(cancelled)
    }

    /** Begin drain: no new submissions, queued work still runs to completion. */
    fun drain() {
        if (poolState == PoolState.RUNNING) poolState = PoolState.DRAINING
    }

    /** Stop: only legal once nothing is running or queued. */
    fun stop(now: LogicalTime): Outcome<Unit> {
        val active =
            tasks.values.count {
                it.state == EncodeTaskState.RUNNING ||
                    it.state == EncodeTaskState.QUEUED ||
                    it.state == EncodeTaskState.RETRY_WAIT
            }
        if (active > 0) {
            return Outcome.err(StateConflict("encode_pool", "idle", "active=$active"))
        }
        poolState = PoolState.STOPPED
        workers.replaceAll { _, w -> w.copy(state = WorkerState.STOPPED, currentTaskId = null) }
        return Outcome.ok(Unit)
    }

    fun isIdle(): Boolean =
        tasks.values.none {
            it.state == EncodeTaskState.RUNNING ||
                it.state == EncodeTaskState.QUEUED ||
                it.state == EncodeTaskState.RETRY_WAIT
        }

    private fun releaseWorker(
        task: EncodeTask,
        now: LogicalTime,
        success: Boolean,
    ) {
        val workerId = task.workerId ?: return
        val worker = workers[workerId] ?: return
        val busyMillis = task.startedAt?.let { maxOf(0L, now - it) } ?: 0L
        workers[workerId] =
            worker.copy(
                state = if (poolState == PoolState.STOPPED) WorkerState.STOPPED else WorkerState.IDLE,
                currentTaskId = null,
                completedTasks = worker.completedTasks + if (success) 1 else 0,
                failedTasks = worker.failedTasks + if (success) 0 else 1,
                busyMillisTotal = worker.busyMillisTotal + busyMillis,
            )
    }

    private fun promoteRetries(now: LogicalTime) {
        for (task in tasks.values.filter { it.state == EncodeTaskState.RETRY_WAIT }) {
            val at = task.nextAttemptAt
            if (at != null && now >= at) {
                tasks[task.id] = task.copy(state = EncodeTaskState.QUEUED, nextAttemptAt = null)
            }
        }
    }

    data class PoolMetrics(
        val state: PoolState,
        val workersBusy: Int,
        val workersIdle: Int,
        val tasksByState: Map<String, Int>,
        val inFlightByAccount: Map<String, Int>,
        val totalOutputBytes: Long,
        val totalBusyMillis: Long,
    )

    fun metrics(): PoolMetrics =
        PoolMetrics(
            state = poolState,
            workersBusy = workers.values.count { it.state == WorkerState.BUSY },
            workersIdle = workers.values.count { it.state == WorkerState.IDLE },
            tasksByState =
                tasks.values
                    .groupingBy { it.state.name }
                    .eachCount()
                    .toSortedMap(),
            inFlightByAccount =
                tasks.values
                    .filter { it.state == EncodeTaskState.RUNNING }
                    .groupingBy { it.account.value }
                    .eachCount()
                    .toSortedMap(),
            totalOutputBytes = tasks.values.mapNotNull { it.outputBytes }.sum(),
            totalBusyMillis = workers.values.sumOf { it.busyMillisTotal },
        )

    fun render(): String =
        buildString {
            val m = metrics()
            appendLine("encode pool state=${m.state} busy=${m.workersBusy} idle=${m.workersIdle}")
            appendLine("tasks=${m.tasksByState} inFlight=${m.inFlightByAccount}")
            appendLine("outputBytes=${m.totalOutputBytes} busyMillis=${m.totalBusyMillis}")
            for (worker in workers()) {
                appendLine(
                    "  ${worker.id} ${worker.state} done=${worker.completedTasks} " +
                        "failed=${worker.failedTasks} busyMs=${worker.busyMillisTotal}" +
                        (worker.currentTaskId?.let { " task=$it" } ?: ""),
                )
            }
        }
}

/**
 * Executor seam for the repo integration: the real implementation spawns
 * the encoder process; tests use a deterministic fake. The pool never
 * calls this itself — assignment and execution stay separate so scheduling
 * decisions are replayable.
 */
fun interface EncodeExecutor {
    fun encode(segment: EncodeSegment): Outcome<Long> // output bytes
}

class FakeEncodeExecutor(
    private val failFirstAttempts: Map<Int, Int> = emptyMap(),
    private val bytesPerFrame: Long = 4096,
) : EncodeExecutor {
    private val attemptsBySegment = mutableMapOf<Int, Int>()

    override fun encode(segment: EncodeSegment): Outcome<Long> {
        val attempt = (attemptsBySegment[segment.index] ?: 0) + 1
        attemptsBySegment[segment.index] = attempt
        val failures = failFirstAttempts[segment.index] ?: 0
        return if (attempt <= failures) {
            Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.StateConflict(
                    "segment-${segment.index}",
                    "encode ok",
                    "simulated failure attempt $attempt",
                ),
            )
        } else {
            Outcome.ok(segment.frames * bytesPerFrame)
        }
    }
}
