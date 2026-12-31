package com.rotalex.videostudio.core.engine.engine2.invalidate

import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.core.UnknownEntity

/**
 * Invalidation graph for incremental rendering.
 *
 * Nodes are render inputs/outputs (assets, layers, scenes, chunks). An edit
 * dirties a node over a frame range; dirtiness propagates to dependents,
 * intersected with each edge's frame mapping, and coalesces into minimal
 * ranges. The scheduler then re-renders exactly the dirty chunk ranges —
 * which, thanks to canonical splitting and CAS identity, reuse every chunk
 * that did not change.
 */

enum class NodeKind { ASSET, LAYER, SCENE, EFFECT, AUDIO, CHUNK, OUTPUT }

data class InvalidationNode(
    val id: String,
    val kind: NodeKind,
    val range: FrameRange,
) {
    init {
        require(id.isNotBlank())
    }
}

/**
 * Edge from dependency to dependent. [frameOffset] shifts dirty ranges
 * (a layer placed at frame 100 dirties its scene at +100); [timeScaleNum]/
 * [timeScaleDen] scale them (slow-motion layer: 1 output frame = 1/2
 * source frame, so source dirtiness spreads over 2x output frames).
 */
data class InvalidationEdge(
    val from: String,
    val to: String,
    val frameOffset: Long = 0,
    val timeScaleNum: Long = 1,
    val timeScaleDen: Long = 1,
) {
    init {
        require(timeScaleNum > 0 && timeScaleDen > 0)
    }

    fun mapRange(range: FrameRange): FrameRange {
        val start = range.start * timeScaleNum / timeScaleDen + frameOffset
        val end = (range.endExclusive * timeScaleNum + timeScaleDen - 1) / timeScaleDen + frameOffset
        return FrameRange(maxOf(0, start), maxOf(maxOf(0, start), end))
    }
}

data class DirtySet(
    val byNode: Map<String, List<FrameRange>>,
) {
    fun isClean(nodeId: String): Boolean = byNode[nodeId].isNullOrEmpty()

    fun rangesFor(nodeId: String): List<FrameRange> = byNode[nodeId] ?: emptyList()

    fun dirtyFrames(nodeId: String): Long = FrameRange.totalLength(rangesFor(nodeId))

    fun totalDirtyFrames(): Long = byNode.values.sumOf { FrameRange.totalLength(it) }

    fun dirtyNodes(): Set<String> = byNode.filterValues { it.isNotEmpty() }.keys

    fun render(): String =
        buildString {
            appendLine("dirty nodes=${dirtyNodes().size} frames=${totalDirtyFrames()}")
            for ((node, ranges) in byNode.entries.sortedBy { it.key }) {
                if (ranges.isEmpty()) continue
                appendLine("  $node: " + ranges.joinToString(" ") { "[${it.start},${it.endExclusive})" })
            }
        }
}

class InvalidationGraph {
    private val nodes = LinkedHashMap<String, InvalidationNode>()
    private val edges = mutableListOf<InvalidationEdge>()
    private val outgoing = mutableMapOf<String, MutableList<InvalidationEdge>>()

    fun addNode(node: InvalidationNode): Outcome<InvalidationNode> {
        val existing = nodes[node.id]
        if (existing != null && existing != node) {
            return Outcome.err(StateConflict(node.id, "identical node", "different node under same id"))
        }
        nodes[node.id] = node
        return Outcome.ok(node)
    }

    fun addEdge(edge: InvalidationEdge): Outcome<InvalidationEdge> {
        if (edge.from !in nodes) return Outcome.err(UnknownEntity("node", edge.from))
        if (edge.to !in nodes) return Outcome.err(UnknownEntity("node", edge.to))
        if (wouldCycle(edge)) {
            return Outcome.err(StateConflict("${edge.from}->${edge.to}", "acyclic", "would create cycle"))
        }
        edges += edge
        outgoing.getOrPut(edge.from) { mutableListOf() } += edge
        return Outcome.ok(edge)
    }

    private fun wouldCycle(candidate: InvalidationEdge): Boolean {
        // Adding from->to cycles iff `from` is reachable from `to`.
        val visited = mutableSetOf<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(candidate.to)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current == candidate.from) return true
            if (!visited.add(current)) continue
            outgoing[current]?.forEach { stack.addLast(it.to) }
        }
        return false
    }

    fun node(id: String): InvalidationNode? = nodes[id]

    fun nodes(): List<InvalidationNode> = nodes.values.sortedBy { it.id }

    fun edges(): List<InvalidationEdge> = edges.toList()

    fun dependentsOf(id: String): Set<String> {
        val result = mutableSetOf<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(id)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            outgoing[current]?.forEach { edge ->
                if (result.add(edge.to)) stack.addLast(edge.to)
            }
        }
        return result
    }

    /**
     * Propagate dirtiness from [edits] (node -> edited ranges). Ranges are
     * clipped to each node's own range at every hop. Propagation iterates
     * to a fixed point so diamond dependencies coalesce correctly.
     */
    fun propagate(edits: Map<String, List<FrameRange>>): Outcome<DirtySet> {
        for (id in edits.keys) {
            if (id !in nodes) return Outcome.err(UnknownEntity("node", id))
        }
        val dirty = mutableMapOf<String, MutableList<FrameRange>>()

        fun addDirty(
            nodeId: String,
            ranges: List<FrameRange>,
        ): Boolean {
            val node = nodes[nodeId] ?: return false
            val clipped = ranges.mapNotNull { it.intersect(node.range) }
            if (clipped.isEmpty()) return false
            val current = dirty.getOrPut(nodeId) { mutableListOf() }
            val before = FrameRange.totalLength(current)
            current += clipped
            val coalesced = FrameRange.coalesce(current)
            dirty[nodeId] = coalesced.toMutableList()
            return FrameRange.totalLength(coalesced) > before
        }
        val queue = ArrayDeque<String>()
        for ((id, ranges) in edits) {
            if (addDirty(id, ranges)) queue.addLast(id)
        }
        val inQueue = queue.toMutableSet()
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            inQueue.remove(current)
            val currentDirty = dirty[current] ?: continue
            for (edge in outgoing[current].orEmpty()) {
                val mapped = currentDirty.map { edge.mapRange(it) }
                if (addDirty(edge.to, mapped) && inQueue.add(edge.to)) {
                    queue.addLast(edge.to)
                }
            }
        }
        return Outcome.ok(DirtySet(dirty.mapValues { FrameRange.coalesce(it.value) }))
    }

    /** Topological order (dependencies first), deterministic by node id. */
    fun topologicalOrder(): List<String> {
        val inDegree = nodes.keys.associateWith { 0 }.toMutableMap()
        for (edge in edges) inDegree[edge.to] = (inDegree[edge.to] ?: 0) + 1
        val ready = ArrayDeque(nodes.keys.filter { inDegree[it] == 0 }.sorted())
        val order = mutableListOf<String>()
        while (ready.isNotEmpty()) {
            val current = ready.removeFirst()
            order += current
            val next = outgoing[current].orEmpty().map { it.to }.sorted()
            for (to in next) {
                inDegree[to] = (inDegree[to] ?: 0) - 1
                if (inDegree[to] == 0) {
                    // Insert keeping ready sorted for determinism.
                    val pos = ready.indexOfFirst { it > to }
                    if (pos < 0) ready.addLast(to) else ready.add(pos, to)
                }
            }
        }
        return order
    }
}

/**
 * Maps dirty output ranges onto canonical chunk ranges: the exact set of
 * chunks to re-render, and the set safely reusable from CAS.
 */
object ChunkInvalidation {
    data class Plan(
        val rerender: List<FrameRange>,
        val reuse: List<FrameRange>,
    ) {
        val rerenderFrames: Long get() = rerender.sumOf { it.length }
        val reuseFrames: Long get() = reuse.sumOf { it.length }
        val reuseFraction: Double
            get() {
                val total = rerenderFrames + reuseFrames
                return if (total == 0L) 1.0 else reuseFrames.toDouble() / total.toDouble()
            }
    }

    fun plan(
        chunkRanges: List<FrameRange>,
        dirty: List<FrameRange>,
    ): Plan {
        val coalescedDirty = FrameRange.coalesce(dirty)
        val rerender = mutableListOf<FrameRange>()
        val reuse = mutableListOf<FrameRange>()
        for (chunk in chunkRanges.sortedBy { it.start }) {
            val hit = coalescedDirty.any { it.overlaps(chunk) }
            if (hit) rerender += chunk else reuse += chunk
        }
        return Plan(rerender, reuse)
    }
}
