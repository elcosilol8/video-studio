package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.core.Ids
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.core.UnknownEntity
import com.rotalex.videostudio.core.engine.engine2.scheduler.ResourceVector

/**
 * Worker protocol model: registration, heartbeat, capability advertisement
 * and task lease acknowledgement between the scheduler and render workers
 * (local processes today, remote nodes later). State machine only —
 * transport belongs to the integration layer — so liveness decisions are
 * deterministic and testable.
 */

data class WorkerCapabilities(
    val cpuSlots: Int,
    val memoryBytes: Long,
    val encodeSlots: Int,
    val gpuSlots: Int = 0,
    val backends: Set<String> = setOf("pure-kotlin"),
    val maxDensity: String = "2",
) {
    fun toResourceVector(): ResourceVector =
        ResourceVector(
            cpuSlots = cpuSlots,
            memoryBytes = memoryBytes,
            encodeSlots = encodeSlots,
            gpuSlots = gpuSlots,
        )
}

enum class WorkerStatus { REGISTERED, READY, BUSY, DRAINING, DEAD }

data class WorkerNode(
    val id: String,
    val capabilities: WorkerCapabilities,
    val registeredAt: LogicalTime,
    val lastHeartbeatAt: LogicalTime,
    val status: WorkerStatus,
    val currentTaskId: String?,
    val completedTasks: Long,
    val failedTasks: Long,
    val engineVersion: String,
)

class WorkerRegistry(
    private val heartbeatTimeoutMillis: Long,
    private val expectedEngineVersion: String,
) {
    init {
        require(heartbeatTimeoutMillis > 0)
    }

    private val workers = LinkedHashMap<String, WorkerNode>()
    private var sequence: Long = 0

    fun register(
        capabilities: WorkerCapabilities,
        engineVersion: String,
        now: LogicalTime,
    ): Outcome<WorkerNode> {
        if (engineVersion != expectedEngineVersion) {
            return Outcome.err(
                StateConflict(
                    "worker",
                    "engine $expectedEngineVersion",
                    "engine $engineVersion (version skew breaks CAS identity)",
                ),
            )
        }
        sequence++
        val worker =
            WorkerNode(
                id = Ids.sequential("worker", sequence, 4),
                capabilities = capabilities,
                registeredAt = now,
                lastHeartbeatAt = now,
                status = WorkerStatus.READY,
                currentTaskId = null,
                completedTasks = 0,
                failedTasks = 0,
                engineVersion = engineVersion,
            )
        workers[worker.id] = worker
        return Outcome.ok(worker)
    }

    fun heartbeat(
        workerId: String,
        now: LogicalTime,
    ): Outcome<WorkerNode> {
        val worker = workers[workerId] ?: return Outcome.err(UnknownEntity("worker", workerId))
        if (worker.status == WorkerStatus.DEAD) {
            return Outcome.err(StateConflict(workerId, "alive", "dead; re-register"))
        }
        val updated = worker.copy(lastHeartbeatAt = now)
        workers[workerId] = updated
        return Outcome.ok(updated)
    }

    fun assignTask(
        workerId: String,
        taskId: String,
        now: LogicalTime,
    ): Outcome<WorkerNode> {
        val worker = workers[workerId] ?: return Outcome.err(UnknownEntity("worker", workerId))
        if (worker.status != WorkerStatus.READY) {
            return Outcome.err(StateConflict(workerId, "ready", worker.status.name.lowercase()))
        }
        val updated =
            worker.copy(
                status = WorkerStatus.BUSY,
                currentTaskId = taskId,
                lastHeartbeatAt = now,
            )
        workers[workerId] = updated
        return Outcome.ok(updated)
    }

    fun completeTask(
        workerId: String,
        success: Boolean,
        now: LogicalTime,
    ): Outcome<WorkerNode> {
        val worker = workers[workerId] ?: return Outcome.err(UnknownEntity("worker", workerId))
        if (worker.status != WorkerStatus.BUSY) {
            return Outcome.err(StateConflict(workerId, "busy", worker.status.name.lowercase()))
        }
        val updated =
            worker.copy(
                status = WorkerStatus.READY,
                currentTaskId = null,
                lastHeartbeatAt = now,
                completedTasks = worker.completedTasks + if (success) 1 else 0,
                failedTasks = worker.failedTasks + if (success) 0 else 1,
            )
        workers[workerId] = updated
        return Outcome.ok(updated)
    }

    fun drain(workerId: String): Outcome<WorkerNode> {
        val worker = workers[workerId] ?: return Outcome.err(UnknownEntity("worker", workerId))
        val updated = worker.copy(status = WorkerStatus.DRAINING)
        workers[workerId] = updated
        return Outcome.ok(updated)
    }

    /**
     * Mark workers whose heartbeat expired as DEAD; returns them so the
     * scheduler can requeue their tasks (lease expiry handles capacity).
     */
    fun reapDead(now: LogicalTime): List<WorkerNode> {
        val dead = mutableListOf<WorkerNode>()
        for ((id, worker) in workers) {
            if (worker.status != WorkerStatus.DEAD &&
                now - worker.lastHeartbeatAt > heartbeatTimeoutMillis
            ) {
                val updated = worker.copy(status = WorkerStatus.DEAD)
                workers[id] = updated
                dead += updated
            }
        }
        return dead
    }

    fun readyWorkers(): List<WorkerNode> = workers.values.filter { it.status == WorkerStatus.READY }.sortedBy { it.id }

    fun worker(id: String): WorkerNode? = workers[id]

    fun all(): List<WorkerNode> = workers.values.sortedBy { it.id }

    /** Aggregate capacity of live workers. */
    fun totalCapacity(): ResourceVector =
        workers.values
            .filter { it.status != WorkerStatus.DEAD }
            .fold(ResourceVector.ZERO) { acc, worker -> acc + worker.capabilities.toResourceVector() }

    fun render(now: LogicalTime): String =
        buildString {
            appendLine("workers total=${workers.size} ready=${readyWorkers().size}")
            for (worker in all()) {
                appendLine(
                    "  ${worker.id} ${worker.status} cpu=${worker.capabilities.cpuSlots} " +
                        "encode=${worker.capabilities.encodeSlots} gpu=${worker.capabilities.gpuSlots} " +
                        "done=${worker.completedTasks} failed=${worker.failedTasks} " +
                        "heartbeatAge=${now - worker.lastHeartbeatAt}ms" +
                        (worker.currentTaskId?.let { " task=$it" } ?: ""),
                )
            }
        }
}
