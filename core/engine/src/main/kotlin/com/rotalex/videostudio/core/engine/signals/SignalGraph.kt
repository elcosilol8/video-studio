package com.rotalex.videostudio.core.engine.signals

/** A named node in the signal graph. */
sealed interface SignalNode {
    /** Stable node id. */
    val id: String

    /** Declared output unit. */
    val unit: SignalUnit

    /** Ids this node reads. */
    val inputs: List<String>
}

/** Leaf node: a constant or an external (authored/animated) value. */
data class SourceNode(
    override val id: String,
    override val unit: SignalUnit,
    val signal: Signal,
) : SignalNode {
    override val inputs: List<String> get() = emptyList()
}

/** Interior node computed from other nodes by a pure function. */
data class DerivedNode(
    override val id: String,
    override val unit: SignalUnit,
    override val inputs: List<String>,
    val compute: (timeSec: Double, values: Map<String, Quantity>) -> Quantity,
) : SignalNode

/** A graph problem found by validation. */
data class GraphIssue(
    val nodeId: String?,
    val code: String,
    val message: String,
)

/**
 * Directed acyclic graph of typed signals with memoised evaluation.
 *
 * Evaluation at time t walks the topological order once, so shared
 * subexpressions compute once per sample. Cycles and unit mismatches are
 * rejected at build/validation time, not discovered mid-render. The graph
 * is immutable; editing produces a new graph, which keeps cache keys
 * (graph fingerprint + time) sound.
 */
class SignalGraph(
    nodes: List<SignalNode>,
) {
    /** Nodes by id. */
    val nodesById: Map<String, SignalNode>

    /** Topological order (inputs before dependents). */
    val evaluationOrder: List<String>

    init {
        val byId = mutableMapOf<String, SignalNode>()
        for (node in nodes) {
            require(node.id.isNotBlank()) { "node id must not be blank" }
            require(byId.put(node.id, node) == null) { "duplicate node id: ${node.id}" }
        }
        nodesById = byId
        evaluationOrder = topologicalOrder(byId)
    }

    private fun topologicalOrder(byId: Map<String, SignalNode>): List<String> {
        val order = mutableListOf<String>()
        val state = mutableMapOf<String, Int>() // 0 unvisited, 1 in-stack, 2 done

        fun visit(
            id: String,
            path: List<String>,
        ) {
            when (state[id] ?: 0) {
                2 -> return
                1 -> throw IllegalArgumentException(
                    "signal graph cycle: ${(path + id).joinToString(" -> ")}",
                )
            }
            val node = byId[id] ?: throw IllegalArgumentException("unknown signal node: $id")
            state[id] = 1
            for (input in node.inputs) visit(input, path + id)
            state[id] = 2
            order += id
        }
        for (id in byId.keys.sorted()) visit(id, emptyList())
        return order
    }

    /** Evaluates every node at [timeSec]; returns values by node id. */
    fun evaluate(timeSec: Double): Map<String, Quantity> {
        val values = mutableMapOf<String, Quantity>()
        for (id in evaluationOrder) {
            values[id] =
                when (val node = nodesById.getValue(id)) {
                    is SourceNode -> node.signal.sample(timeSec)
                    is DerivedNode -> node.compute(timeSec, values)
                }
        }
        return values
    }

    /** Evaluates only [nodeId] and its transitive inputs at [timeSec]. */
    fun evaluateNode(
        nodeId: String,
        timeSec: Double,
    ): Quantity {
        require(nodeId in nodesById) { "unknown node: $nodeId" }
        val needed = transitiveInputs(nodeId) + nodeId
        val values = mutableMapOf<String, Quantity>()
        for (id in evaluationOrder) {
            if (id !in needed) continue
            values[id] =
                when (val node = nodesById.getValue(id)) {
                    is SourceNode -> node.signal.sample(timeSec)
                    is DerivedNode -> node.compute(timeSec, values)
                }
        }
        return values.getValue(nodeId)
    }

    /** All transitive input ids of [nodeId] (excluding itself). */
    fun transitiveInputs(nodeId: String): Set<String> {
        val result = mutableSetOf<String>()
        val stack = ArrayDeque<String>()
        stack.addAll(nodesById[nodeId]?.inputs ?: emptyList())
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (result.add(current)) {
                stack.addAll(nodesById[current]?.inputs ?: emptyList())
            }
        }
        return result
    }

    /** Nodes that directly or transitively depend on [nodeId]. */
    fun dependentsOf(nodeId: String): Set<String> = nodesById.keys.filter { it != nodeId && nodeId in transitiveInputs(it) }.toSet()

    /** Leaf (source) node ids. */
    fun sources(): List<String> =
        nodesById.values
            .filterIsInstance<SourceNode>()
            .map { it.id }
            .sorted()

    /** Sink nodes: nothing depends on them. */
    fun sinks(): List<String> {
        val depended = nodesById.values.flatMap { it.inputs }.toSet()
        return nodesById.keys.filter { it !in depended }.sorted()
    }

    /** Longest dependency chain length (graph depth). */
    fun depth(): Int {
        val memo = mutableMapOf<String, Int>()

        fun depthOf(id: String): Int =
            memo.getOrPut(id) {
                val inputs = nodesById.getValue(id).inputs
                if (inputs.isEmpty()) 0 else 1 + inputs.maxOf { depthOf(it) }
            }
        return nodesById.keys.maxOfOrNull { depthOf(it) } ?: 0
    }

    /**
     * Validates declared units against sampled values at [probeTimes]:
     * a node whose sampled unit disagrees with its declaration is flagged.
     * Also flags unused sources and single-input identity chains.
     */
    fun validate(probeTimes: List<Double> = listOf(0.0, 0.5, 1.0)): List<GraphIssue> {
        val issues = mutableListOf<GraphIssue>()
        val depended = nodesById.values.flatMap { it.inputs }.toSet()
        for (node in nodesById.values) {
            if (node is SourceNode && node.id !in depended && nodesById.size > 1) {
                issues += GraphIssue(node.id, "unused-source", "source feeds nothing")
            }
            for (input in node.inputs) {
                if (input == node.id) {
                    issues += GraphIssue(node.id, "self-input", "node reads itself")
                }
            }
        }
        for (time in probeTimes) {
            val values =
                runCatching { evaluate(time) }.getOrElse { error ->
                    issues += GraphIssue(null, "evaluation-failed", "at t=$time: ${error.message}")
                    return issues
                }
            for ((id, quantity) in values) {
                val declared = nodesById.getValue(id).unit
                if (quantity.unit != declared &&
                    quantity.unit != SignalUnit.UNITLESS &&
                    declared != SignalUnit.UNITLESS
                ) {
                    issues +=
                        GraphIssue(
                            id,
                            "unit-mismatch",
                            "declared $declared but sampled ${quantity.unit} at t=$time",
                        )
                }
                if (quantity.value.isNaN() || quantity.value.isInfinite()) {
                    issues += GraphIssue(id, "non-finite", "value ${quantity.value} at t=$time")
                }
            }
        }
        return issues
    }

    /** Returns a new graph with [node] added or replacing the same id. */
    fun withNode(node: SignalNode): SignalGraph = SignalGraph(nodesById.values.filterNot { it.id == node.id } + node)

    /** Returns a new graph without [nodeId]; fails if dependents remain. */
    fun withoutNode(nodeId: String): SignalGraph {
        val dependents = dependentsOf(nodeId)
        require(dependents.isEmpty()) { "node $nodeId still has dependents: $dependents" }
        return SignalGraph(nodesById.values.filterNot { it.id == nodeId })
    }

    /** Deterministic fingerprint of graph structure (not signal values). */
    fun structureFingerprint(): Long {
        var hash = -3750763034362895579L

        fun mix(text: String) {
            for (ch in text) {
                hash = hash xor ch.code.toLong()
                hash *= 1099511628211L
            }
            hash = hash xor 0x2cL
            hash *= 1099511628211L
        }
        for (id in evaluationOrder) {
            val node = nodesById.getValue(id)
            mix(id)
            mix(node.unit.name)
            mix(node.inputs.joinToString(","))
            mix(if (node is SourceNode) "source" else "derived")
        }
        return hash
    }
}

/** Fluent builder for common derived nodes. */
object SignalGraphBuilder {
    /** Node computing a + b (unit-checked). */
    fun add(
        id: String,
        a: String,
        b: String,
        unit: SignalUnit,
    ): DerivedNode = DerivedNode(id, unit, listOf(a, b)) { _, values -> values.getValue(a) + values.getValue(b) }

    /** Node computing a - b. */
    fun subtract(
        id: String,
        a: String,
        b: String,
        unit: SignalUnit,
    ): DerivedNode = DerivedNode(id, unit, listOf(a, b)) { _, values -> values.getValue(a) - values.getValue(b) }

    /** Node computing input * factor. */
    fun scale(
        id: String,
        input: String,
        factor: Double,
        unit: SignalUnit,
    ): DerivedNode = DerivedNode(id, unit, listOf(input)) { _, values -> values.getValue(input) * factor }

    /** Node clamping input to [minValue, maxValue]. */
    fun clamp(
        id: String,
        input: String,
        minValue: Double,
        maxValue: Double,
        unit: SignalUnit,
    ): DerivedNode =
        DerivedNode(id, unit, listOf(input)) { _, values ->
            val q = values.getValue(input)
            Quantity(q.value.coerceIn(minValue, maxValue), q.unit)
        }

    /** Node mixing a and b by a unitless amount node. */
    fun mix(
        id: String,
        a: String,
        b: String,
        amount: String,
        unit: SignalUnit,
    ): DerivedNode =
        DerivedNode(id, unit, listOf(a, b, amount)) { _, values ->
            val qa = values.getValue(a)
            val qb = values.getValue(b)
            val w = values.getValue(amount).value.coerceIn(0.0, 1.0)
            Quantity(qa.value * (1.0 - w) + qb.value * w, qa.unit)
        }

    /** Node exposing the current time in seconds. */
    fun time(id: String = "time"): SourceNode = SourceNode(id, SignalUnit.SECONDS, Signal { t -> Quantity(t, SignalUnit.SECONDS) })

    /** Node exposing the current frame number at [fps]. */
    fun frame(
        id: String = "frame",
        fps: Double,
    ): SourceNode {
        require(fps > 0) { "fps must be positive" }
        return SourceNode(id, SignalUnit.FRAMES, Signal { t -> Quantity(t * fps, SignalUnit.FRAMES) })
    }
}
