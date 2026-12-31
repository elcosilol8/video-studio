package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * Deadline-aware scheduling and work stealing models.
 *
 * The base scheduler orders by priority + fairness. This module adds the
 * two policies a factory needs on top: earliest-deadline-first admission
 * checks (can this job finish in time at all?) and deterministic work
 * stealing (idle workers pull from the busiest queue, stealing the
 * largest chunk first to balance makespan).
 */

data class DeadlineJob(
    val id: String,
    val account: AccountId,
    val estimatedWorkUnits: Double,
    val submittedAt: LogicalTime,
    val deadlineAt: LogicalTime,
    val priority: JobPriority,
) {
    fun slackMillis(
        now: LogicalTime,
        throughputUnitsPerMillis: Double,
    ): Double {
        val remainingWorkMillis =
            if (throughputUnitsPerMillis > 0) {
                estimatedWorkUnits / throughputUnitsPerMillis
            } else {
                Double.POSITIVE_INFINITY
            }
        return (deadlineAt - now) - remainingWorkMillis
    }

    fun isFeasible(
        now: LogicalTime,
        throughputUnitsPerMillis: Double,
    ): Boolean = slackMillis(now, throughputUnitsPerMillis) >= 0
}

object DeadlinePolicy {
    /** Earliest deadline first, priority and submission as tie-breaks. */
    fun order(jobs: List<DeadlineJob>): List<DeadlineJob> =
        jobs.sortedWith(
            compareBy<DeadlineJob> { it.deadlineAt.millis }
                .thenByDescending { it.priority.rank }
                .thenBy { it.submittedAt.millis }
                .thenBy { it.id },
        )

    data class AdmissionReport(
        val admitted: List<DeadlineJob>,
        val infeasible: List<DeadlineJob>,
        val projectedFinishMillis: Map<String, Long>,
    )

    /**
     * Simulate EDF execution on [workers] identical workers at
     * [throughputPerWorker] work-units/ms; report which jobs miss their
     * deadline. Deterministic list scheduling.
     */
    fun admit(
        jobs: List<DeadlineJob>,
        workers: Int,
        throughputPerWorker: Double,
        now: LogicalTime,
    ): AdmissionReport {
        require(workers >= 1 && throughputPerWorker > 0.0)
        val ordered = order(jobs)
        val workerFreeAt = LongArray(workers) { now.millis }
        val admitted = mutableListOf<DeadlineJob>()
        val infeasible = mutableListOf<DeadlineJob>()
        val finish = mutableMapOf<String, Long>()
        for (job in ordered) {
            var best = 0
            for (w in 1 until workers) if (workerFreeAt[w] < workerFreeAt[best]) best = w
            val start = maxOf(workerFreeAt[best], job.submittedAt.millis)
            val duration = kotlin.math.ceil(job.estimatedWorkUnits / throughputPerWorker).toLong()
            val finishAt = start + duration
            finish[job.id] = finishAt
            workerFreeAt[best] = finishAt
            if (finishAt <= job.deadlineAt.millis) admitted += job else infeasible += job
        }
        return AdmissionReport(admitted, infeasible, finish)
    }

    /** Laxity-based urgency: least slack first (more dynamic than EDF). */
    fun orderByLaxity(
        jobs: List<DeadlineJob>,
        now: LogicalTime,
        throughputUnitsPerMillis: Double,
    ): List<DeadlineJob> =
        jobs.sortedWith(
            compareBy<DeadlineJob> { it.slackMillis(now, throughputUnitsPerMillis) }
                .thenBy { it.id },
        )
}

/**
 * Work-stealing queues, one per worker. Stealing takes from the tail
 * (largest chunks are enqueued last by canonical assignment, so the tail
 * holds the work that most reduces makespan imbalance).
 */
class WorkStealingQueues<T>(
    private val workers: Int,
    private val costOf: (T) -> Double,
) {
    init {
        require(workers >= 1)
    }

    private val queues: List<ArrayDeque<T>> = List(workers) { ArrayDeque() }
    private var steals: Long = 0
    private var localPops: Long = 0

    fun enqueue(
        worker: Int,
        item: T,
    ) {
        require(worker in 0 until workers)
        queues[worker].addLast(item)
    }

    fun enqueueAll(assignment: List<List<T>>) {
        require(assignment.size <= workers)
        assignment.forEachIndexed { worker, items -> items.forEach { enqueue(worker, it) } }
    }

    fun loadOf(worker: Int): Double = queues[worker].sumOf { costOf(it) }

    fun sizeOf(worker: Int): Int = queues[worker].size

    fun totalSize(): Int = queues.sumOf { it.size }

    fun totalLoad(): Double = queues.sumOf { queue -> queue.sumOf { costOf(it) } }

    fun stealCount(): Long = steals

    fun localPopCount(): Long = localPops

    /**
     * Next item for [worker]: own queue head first; if empty, steal the
     * largest-cost item from the most loaded other queue.
     */
    fun next(worker: Int): T? {
        require(worker in 0 until workers)
        if (queues[worker].isNotEmpty()) {
            localPops++
            return queues[worker].removeFirst()
        }
        var victim = -1
        var victimLoad = 0.0
        for (w in 0 until workers) {
            if (w == worker || queues[w].isEmpty()) continue
            val load = loadOf(w)
            if (load > victimLoad) {
                victimLoad = load
                victim = w
            }
        }
        if (victim < 0) return null
        val queue = queues[victim]
        // Steal the largest item: best makespan reduction per steal.
        var bestIndex = 0
        var bestCost = Double.NEGATIVE_INFINITY
        queue.forEachIndexed { index, item ->
            val cost = costOf(item)
            if (cost > bestCost) {
                bestCost = cost
                bestIndex = index
            }
        }
        steals++
        return queue.removeAt(bestIndex)
    }

    /** Imbalance across queues: max load / mean load (1.0 = balanced). */
    fun imbalance(): Double {
        val loads = (0 until workers).map { loadOf(it) }
        val mean = loads.average()
        if (mean == 0.0) return 1.0
        return (loads.maxOrNull() ?: 0.0) / mean
    }

    fun render(): String =
        buildString {
            appendLine(
                "work stealing queues=$workers total=${totalSize()} steals=$steals localPops=$localPops imbalance=${"%.3f".format(
                    imbalance(),
                )}",
            )
            for (w in 0 until workers) {
                appendLine("  worker $w size=${sizeOf(w)} load=${"%.1f".format(loadOf(w))}")
            }
        }
}

/**
 * Dependency-aware job graph: a job runs only when its dependencies are
 * done (e.g. encode after render, publish after encode). Cycle-checked,
 * with critical-path length for scheduling priority.
 */
class JobGraph {
    data class Node(
        val id: String,
        val estimatedCost: Double,
    )

    private val nodes = LinkedHashMap<String, Node>()
    private val dependencies = mutableMapOf<String, MutableSet<String>>()
    private val dependents = mutableMapOf<String, MutableSet<String>>()

    fun addNode(
        id: String,
        estimatedCost: Double,
    ): Boolean {
        if (id in nodes) return false
        nodes[id] = Node(id, estimatedCost)
        dependencies[id] = mutableSetOf()
        dependents[id] = mutableSetOf()
        return true
    }

    /** [job] depends on [dependsOn]. Returns false if it would cycle. */
    fun addDependency(
        job: String,
        dependsOn: String,
    ): Boolean {
        if (job !in nodes || dependsOn !in nodes || job == dependsOn) return false
        if (dependsOn in dependencies.getValue(job)) return true
        // Cycle iff job is reachable from dependsOn via dependencies.
        val visited = mutableSetOf<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(dependsOn)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current == job) return false
            if (!visited.add(current)) continue
            dependencies[current]?.forEach { stack.addLast(it) }
        }
        dependencies.getValue(job) += dependsOn
        dependents.getValue(dependsOn) += job
        return true
    }

    fun ready(completed: Set<String>): List<String> =
        nodes.keys
            .filter { it !in completed && dependencies.getValue(it).all { dep -> dep in completed } }
            .sorted()

    fun blocked(completed: Set<String>): Map<String, Set<String>> =
        nodes.keys
            .filter { it !in completed }
            .associateWith { id -> dependencies.getValue(id).filter { it !in completed }.toSet() }
            .filterValues { it.isNotEmpty() }

    /** Longest path (by cost) from each node to a sink, inclusive. */
    fun criticalPathLengths(): Map<String, Double> {
        val memo = mutableMapOf<String, Double>()

        fun length(id: String): Double {
            memo[id]?.let { return it }
            val downstream = dependents[id].orEmpty().maxOfOrNull { length(it) } ?: 0.0
            val total = nodes.getValue(id).estimatedCost + downstream
            memo[id] = total
            return total
        }
        return nodes.keys.associateWith { length(it) }
    }

    /** Ready jobs ordered by critical path (longest first). */
    fun readyByCriticalPath(completed: Set<String>): List<String> {
        val lengths = criticalPathLengths()
        return ready(completed).sortedWith(
            compareByDescending<String> { lengths[it] ?: 0.0 }.thenBy { it },
        )
    }

    fun topologicalOrder(): List<String> {
        val completed = mutableSetOf<String>()
        val order = mutableListOf<String>()
        while (order.size < nodes.size) {
            val next = ready(completed)
            if (next.isEmpty()) break // cycle (should be impossible)
            order += next
            completed += next
        }
        return order
    }

    fun nodeCount(): Int = nodes.size
}
