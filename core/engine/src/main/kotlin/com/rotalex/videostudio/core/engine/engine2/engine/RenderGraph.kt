package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Ids
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.core.UnknownEntity

/**
 * Render graph: the DAG of operations that turns a project into a video
 * (decode -> transform -> composite -> grade -> encode...), with cost
 * estimation, critical path, and a deterministic execution simulator used
 * for capacity planning before real workers are involved.
 */

enum class NodeOp {
    DECODE,
    TRANSFORM,
    COMPOSITE,
    COLOR_GRADE,
    BLUR,
    TEXT_RENDER,
    AUDIO_MIX,
    ENCODE,
    MUX,
    THUMBNAIL,
    ANALYZE,
}

data class GraphNode(
    val id: String,
    val op: NodeOp,
    val range: FrameRange,
    val costPerFrame: Double,
    val memoryBytes: Long,
    val paramsDigest: String,
) {
    val totalCost: Double get() = costPerFrame * range.length
}

data class GraphEdge(
    val from: String,
    val to: String,
)

class RenderGraph {
    private val nodes = LinkedHashMap<String, GraphNode>()
    private val edges = mutableListOf<GraphEdge>()
    private val incoming = mutableMapOf<String, MutableSet<String>>()
    private val outgoing = mutableMapOf<String, MutableSet<String>>()

    fun addNode(node: GraphNode): Outcome<GraphNode> {
        val existing = nodes[node.id]
        if (existing != null && existing != node) {
            return Outcome.err(StateConflict(node.id, "identical node", "different node under same id"))
        }
        nodes[node.id] = node
        incoming.getOrPut(node.id) { mutableSetOf() }
        outgoing.getOrPut(node.id) { mutableSetOf() }
        return Outcome.ok(node)
    }

    fun addEdge(
        from: String,
        to: String,
    ): Outcome<GraphEdge> {
        if (from !in nodes) return Outcome.err(UnknownEntity("graph_node", from))
        if (to !in nodes) return Outcome.err(UnknownEntity("graph_node", to))
        if (from == to) return Outcome.err(StateConflict(from, "no self edge", "self edge"))
        if (reachable(to, from)) {
            return Outcome.err(StateConflict("$from->$to", "acyclic", "would create cycle"))
        }
        val edge = GraphEdge(from, to)
        if (edge !in edges) {
            edges += edge
            incoming.getValue(to) += from
            outgoing.getValue(from) += to
        }
        return Outcome.ok(edge)
    }

    private fun reachable(
        start: String,
        target: String,
    ): Boolean {
        val visited = mutableSetOf<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(start)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current == target) return true
            if (!visited.add(current)) continue
            outgoing[current]?.forEach { stack.addLast(it) }
        }
        return false
    }

    fun node(id: String): GraphNode? = nodes[id]

    fun nodes(): List<GraphNode> = nodes.values.sortedBy { it.id }

    fun edges(): List<GraphEdge> = edges.toList()

    fun dependencies(id: String): Set<String> = incoming[id]?.toSet() ?: emptySet()

    fun dependents(id: String): Set<String> = outgoing[id]?.toSet() ?: emptySet()

    fun sources(): List<String> = nodes.keys.filter { incoming[it].isNullOrEmpty() }.sorted()

    fun sinks(): List<String> = nodes.keys.filter { outgoing[it].isNullOrEmpty() }.sorted()

    fun topologicalOrder(): List<String> {
        val inDegree = nodes.keys.associateWith { incoming[it]?.size ?: 0 }.toMutableMap()
        val ready = ArrayDeque(sources())
        val order = mutableListOf<String>()
        while (ready.isNotEmpty()) {
            val current = ready.removeFirst()
            order += current
            for (next in dependents(current).sorted()) {
                inDegree[next] = (inDegree[next] ?: 0) - 1
                if (inDegree[next] == 0) {
                    val pos = ready.indexOfFirst { it > next }
                    if (pos < 0) ready.addLast(next) else ready.add(pos, next)
                }
            }
        }
        return order
    }

    /** Longest cost path through the graph (lower bound on makespan). */
    fun criticalPath(): Pair<List<String>, Double> {
        val order = topologicalOrder()
        val best = mutableMapOf<String, Double>()
        val predecessor = mutableMapOf<String, String?>()
        for (id in order) {
            val node = nodes.getValue(id)
            val deps = dependencies(id)
            if (deps.isEmpty()) {
                best[id] = node.totalCost
                predecessor[id] = null
            } else {
                val chosen = deps.maxWithOrNull(compareBy<String> { best[it] ?: 0.0 }.thenBy { it })!!
                best[id] = (best[chosen] ?: 0.0) + node.totalCost
                predecessor[id] = chosen
            }
        }
        val sink =
            best.entries.maxWithOrNull(compareBy<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
                ?: return emptyList<String>() to 0.0
        val path = mutableListOf<String>()
        var current: String? = sink.key
        while (current != null) {
            path += current
            current = predecessor[current]
        }
        return path.reversed() to sink.value
    }

    fun totalCost(): Double = nodes.values.sumOf { it.totalCost }

    fun peakMemoryLowerBound(): Long = nodes.values.maxOfOrNull { it.memoryBytes } ?: 0

    /**
     * Deterministic list-scheduling simulation on [workers] workers:
     * ready nodes by critical-path priority. Returns makespan in cost
     * units and the schedule. Used for capacity planning and to prove
     * splitting/parallelism actually helps before running anything.
     */
    fun simulate(workers: Int): Simulation {
        require(workers >= 1)
        val critical = criticalPathLengths()
        val completed = mutableSetOf<String>()
        val running = mutableListOf<Triple<String, Int, Double>>() // node, worker, finishCost
        val workerFreeAt = DoubleArray(workers)
        val assignments = mutableListOf<Assignment>()
        var now = 0.0
        while (completed.size < nodes.size) {
            val ready =
                nodes.keys
                    .filter { id ->
                        id !in completed &&
                            running.none { it.first == id } &&
                            dependencies(id).all { it in completed }
                    }.sortedWith(compareByDescending<String> { critical[it] ?: 0.0 }.thenBy { it })
            var assignedAny = false
            for (id in ready) {
                val worker =
                    (0 until workers).firstOrNull { w -> running.none { it.second == w } }
                        ?: break
                val node = nodes.getValue(id)
                val start = maxOf(now, workerFreeAt[worker])
                val finish = start + node.totalCost
                running += Triple(id, worker, finish)
                workerFreeAt[worker] = finish
                assignments += Assignment(id, worker, start, finish)
                assignedAny = true
            }
            if (running.isEmpty()) break
            if (!assignedAny || running.size >= workers || ready.isEmpty()) {
                val nextFinish = running.minOf { it.third }
                now = maxOf(now, nextFinish)
                val finishing = running.filter { it.third <= now + 1e-9 }
                finishing.forEach { completed += it.first }
                running.removeAll(finishing)
            }
        }
        return Simulation(
            makespan = assignments.maxOfOrNull { it.finish } ?: 0.0,
            assignments = assignments.sortedWith(compareBy({ it.start }, { it.nodeId })),
            workers = workers,
        )
    }

    private fun criticalPathLengths(): Map<String, Double> {
        val memo = mutableMapOf<String, Double>()

        fun length(id: String): Double {
            memo[id]?.let { return it }
            val downstream = dependents(id).maxOfOrNull { length(it) } ?: 0.0
            val total = nodes.getValue(id).totalCost + downstream
            memo[id] = total
            return total
        }
        return nodes.keys.associateWith { length(it) }
    }

    data class Assignment(
        val nodeId: String,
        val worker: Int,
        val start: Double,
        val finish: Double,
    )

    data class Simulation(
        val makespan: Double,
        val assignments: List<Assignment>,
        val workers: Int,
    ) {
        fun render(): String =
            buildString {
                appendLine("simulation workers=$workers makespan=${"%.1f".format(makespan)}")
                for (assignment in assignments) {
                    appendLine(
                        "  ${assignment.nodeId} worker=${assignment.worker} " +
                            "[${"%.1f".format(assignment.start)}, ${"%.1f".format(assignment.finish)})",
                    )
                }
            }
    }

    fun render(): String =
        buildString {
            appendLine("render graph nodes=${nodes.size} edges=${edges.size} totalCost=${"%.1f".format(totalCost())}")
            val (path, cost) = criticalPath()
            appendLine("critical path cost=${"%.1f".format(cost)}: ${path.joinToString(" -> ")}")
            for (node in nodes()) {
                appendLine(
                    "  ${node.id} ${node.op} frames=${node.range.length} " +
                        "cost=${"%.1f".format(node.totalCost)} deps=${dependencies(node.id).sorted()}",
                )
            }
        }

    companion object {
        /** Canonical reel graph: decode -> composite -> grade -> encode -> mux. */
        fun reelGraph(
            frames: Long,
            paramsDigest: String,
        ): RenderGraph {
            val graph = RenderGraph()
            val range = FrameRange(0, frames)

            fun node(
                id: String,
                op: NodeOp,
                cost: Double,
                memory: Long,
            ) = GraphNode(id, op, range, cost, memory, paramsDigest)
            graph.addNode(node("decode", NodeOp.DECODE, 0.4, 256L * 1024 * 1024))
            graph.addNode(node("text", NodeOp.TEXT_RENDER, 0.2, 128L * 1024 * 1024))
            graph.addNode(node("composite", NodeOp.COMPOSITE, 1.0, 512L * 1024 * 1024))
            graph.addNode(node("grade", NodeOp.COLOR_GRADE, 0.3, 256L * 1024 * 1024))
            graph.addNode(node("audio", NodeOp.AUDIO_MIX, 0.05, 64L * 1024 * 1024))
            graph.addNode(node("encode", NodeOp.ENCODE, 0.8, 512L * 1024 * 1024))
            graph.addNode(node("mux", NodeOp.MUX, 0.02, 64L * 1024 * 1024))
            graph.addEdge("decode", "composite")
            graph.addEdge("text", "composite")
            graph.addEdge("composite", "grade")
            graph.addEdge("grade", "encode")
            graph.addEdge("encode", "mux")
            graph.addEdge("audio", "mux")
            return graph
        }
    }
}

/** Execution record of one graph run, for audit and cost calibration. */
data class GraphRun(
    val id: String,
    val startedAt: LogicalTime,
    val finishedAt: LogicalTime?,
    val nodeDurationsMillis: Map<String, Long>,
    val failedNode: String?,
) {
    val durationMillis: Long? get() = finishedAt?.let { it - startedAt }
    val succeeded: Boolean get() = finishedAt != null && failedNode == null

    companion object {
        fun newId(sequence: Long): String = Ids.sequential("run", sequence)
    }
}
