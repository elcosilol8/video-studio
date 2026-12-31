package com.rotalex.videostudio.core.engine.distributed

import com.rotalex.videostudio.core.engine.segments.CasKey
import com.rotalex.videostudio.core.engine.segments.SegmentPlan

/**
 * Partitioning a segment plan across workers (idea 75). Segments are the
 * unit of distribution because they are GOP-aligned and independently
 * encodable; partitioning never splits a segment. Strategies balance
 * estimated cost, not just segment count, and respect worker capacity.
 */

/** A worker that can take segment tasks. */
public data class WorkerCapacity(
    public val workerId: String,
    public val maxConcurrentTasks: Int,
    public val relativeSpeed: Double = 1.0,
    public val hardwareFingerprint: String = "",
) {
    init {
        require(workerId.isNotBlank()) { "workerId required" }
        require(maxConcurrentTasks > 0) { "maxConcurrentTasks must be positive" }
        require(relativeSpeed > 0.0) { "relativeSpeed must be positive" }
    }
}

/** Assignment of segment indexes to one worker. */
public data class WorkerAssignment(
    public val workerId: String,
    public val segmentIndexes: List<Int>,
    public val estimatedCostMillis: Long,
) {
    /** Number of assigned segments. */
    public val segmentCount: Int get() = segmentIndexes.size
}

/** Partitioning strategy. */
public enum class PartitionStrategy {
    /** Contiguous blocks: best CAS locality, worst balance under skew. */
    CONTIGUOUS_BLOCKS,

    /** Round-robin by segment: spreads scene-cost skew evenly. */
    ROUND_ROBIN,

    /** Longest-processing-time first: best makespan balance. */
    LONGEST_FIRST,
}

/** Pure partitioning. */
public object SegmentPartition {
    /**
     * Partitions [plan] across [workers]. [costMillisFor] estimates one
     * segment's encode cost; default is proportional to frame count.
     * Every segment is assigned exactly once.
     */
    public fun partition(
        plan: SegmentPlan,
        workers: List<WorkerCapacity>,
        strategy: PartitionStrategy = PartitionStrategy.LONGEST_FIRST,
        costMillisFor: (Int) -> Long = { index -> plan.segments[index].frameCount * 10L },
    ): List<WorkerAssignment> {
        require(workers.isNotEmpty()) { "at least one worker required" }
        require(workers.map { it.workerId }.toSet().size == workers.size) { "duplicate worker ids" }
        val costs = plan.segments.associate { it.index to costMillisFor(it.index).coerceAtLeast(1L) }
        val assigned = workers.associate { it.workerId to mutableListOf<Int>() }
        val loadMillis = workers.associate { it.workerId to 0L }.toMutableMap()

        fun assign(
            worker: WorkerCapacity,
            segmentIndex: Int,
        ) {
            assigned.getValue(worker.workerId).add(segmentIndex)
            loadMillis[worker.workerId] = loadMillis.getValue(worker.workerId) +
                (costs.getValue(segmentIndex) / worker.relativeSpeed).toLong()
        }
        when (strategy) {
            PartitionStrategy.CONTIGUOUS_BLOCKS -> {
                val perWorker = (plan.segments.size + workers.size - 1) / workers.size
                for ((position, segment) in plan.segments.withIndex()) {
                    val workerIndex = minOf(position / maxOf(1, perWorker), workers.lastIndex)
                    assign(workers[workerIndex], segment.index)
                }
            }
            PartitionStrategy.ROUND_ROBIN -> {
                for ((position, segment) in plan.segments.withIndex()) {
                    assign(workers[position % workers.size], segment.index)
                }
            }
            PartitionStrategy.LONGEST_FIRST -> {
                val ordered = plan.segments.sortedByDescending { costs.getValue(it.index) }
                for (segment in ordered) {
                    val leastLoaded = workers.minByOrNull { loadMillis.getValue(it.workerId) }!!
                    assign(leastLoaded, segment.index)
                }
            }
        }
        return workers.map { worker ->
            WorkerAssignment(
                workerId = worker.workerId,
                segmentIndexes = assigned.getValue(worker.workerId).sorted(),
                estimatedCostMillis = loadMillis.getValue(worker.workerId),
            )
        }
    }

    /** Makespan (slowest worker) of a partition, estimated millis. */
    public fun makespanMillis(assignments: List<WorkerAssignment>): Long = assignments.maxOfOrNull { it.estimatedCostMillis } ?: 0L

    /** Load imbalance: makespan / mean load, 1.0 is perfect. */
    public fun imbalance(assignments: List<WorkerAssignment>): Double {
        if (assignments.isEmpty()) return 1.0
        val mean = assignments.sumOf { it.estimatedCostMillis }.toDouble() / assignments.size
        return if (mean == 0.0) 1.0 else makespanMillis(assignments) / mean
    }

    /**
     * Builds queue tasks from a plan and its segment keys, priority ordered
     * so the longest segments start first (they bound the makespan).
     */
    public fun tasksFor(
        plan: SegmentPlan,
        keysByIndex: Map<Int, CasKey>,
        costMillisFor: (Int) -> Long = { index -> plan.segments[index].frameCount * 10L },
    ): List<SegmentTask> {
        val ordered = plan.segments.sortedByDescending { costMillisFor(it.index) }
        return ordered.mapIndexed { rank, segment ->
            val key =
                keysByIndex[segment.index]
                    ?: throw IllegalArgumentException("missing key for segment ${segment.index}")
            SegmentTask(
                taskId = "segment-" + segment.index,
                segmentIndex = segment.index,
                range = segment.range,
                expectedKey = key,
                priority = ordered.size - rank,
                estimatedCostMillis = costMillisFor(segment.index),
            )
        }
    }

    /**
     * Steal candidate: when a worker idles, which queued segment should it
     * take from the most loaded assignment? Returns the segment index.
     */
    public fun stealCandidate(
        assignments: List<WorkerAssignment>,
        idleWorkerId: String,
    ): Int? {
        val donor =
            assignments
                .filter { it.workerId != idleWorkerId && it.segmentCount > 1 }
                .maxByOrNull { it.estimatedCostMillis } ?: return null
        return donor.segmentIndexes.lastOrNull()
    }
}
