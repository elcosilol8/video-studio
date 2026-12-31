package com.rotalex.videostudio.core.engine.storyboard

/**
 * Scene graph: scenes as nodes, narrative dependencies and transitions as
 * edges. Supports linear scripts (implicit chain), branching/interactive
 * structures (explicit choices), and production dependency planning
 * (a scene that needs a prop/character introduced earlier).
 *
 * Validation: unknown endpoints, self loops, cycles in dependency edges,
 * unreachable scenes from the entry, dead ends that are not marked as
 * endings, duplicate edges, and choice nodes with a single option.
 * Algorithms are iterative and deterministic (sorted adjacency).
 */

/** Kind of edge between scenes. */
enum class EdgeKind {
    /** Normal sequential flow. */
    SEQUENCE,

    /** Viewer/character choice branch. */
    CHOICE,

    /** Hard dependency: target needs something from source. */
    DEPENDENCY,

    /** Flashback / flash-forward jump. */
    TIME_JUMP,

    /** Loop back to an earlier scene (interactive replay). */
    LOOP,
}

/** Directed edge between scene numbers. */
data class SceneEdge(
    val from: Int,
    val to: Int,
    val kind: EdgeKind = EdgeKind.SEQUENCE,
    val label: String = "",
) {
    init {
        require(from >= 1 && to >= 1) { "edge endpoints must be >= 1" }
    }
}

/** Immutable scene graph. */
data class SceneGraph(
    val sceneNumbers: List<Int>,
    val edges: List<SceneEdge>,
    val entryScene: Int = sceneNumbers.firstOrNull() ?: 1,
    val endingScenes: Set<Int> = emptySet(),
) {
    init {
        require(sceneNumbers.distinct().size == sceneNumbers.size) {
            "duplicate scene numbers in graph"
        }
    }

    private val nodeSet: Set<Int> get() = sceneNumbers.toSet()

    fun contains(sceneNumber: Int): Boolean = sceneNumber in nodeSet

    /** Outgoing edges of a scene, sorted by target then kind. */
    fun outgoing(sceneNumber: Int): List<SceneEdge> =
        edges
            .filter { it.from == sceneNumber }
            .sortedWith(compareBy({ it.to }, { it.kind.name }, { it.label }))

    /** Incoming edges of a scene, sorted by source then kind. */
    fun incoming(sceneNumber: Int): List<SceneEdge> =
        edges
            .filter { it.to == sceneNumber }
            .sortedWith(compareBy({ it.from }, { it.kind.name }, { it.label }))

    fun successors(sceneNumber: Int): List<Int> = outgoing(sceneNumber).map { it.to }.distinct()

    fun predecessors(sceneNumber: Int): List<Int> = incoming(sceneNumber).map { it.from }.distinct()

    val isLinear: Boolean
        get() =
            edges.all { it.kind == EdgeKind.SEQUENCE } &&
                sceneNumbers.all { successors(it).size <= 1 }

    /** Branch points: scenes with 2+ distinct successors. */
    fun branchPoints(): List<Int> = sceneNumbers.filter { successors(it).size >= 2 }.sorted()

    /** Merge points: scenes with 2+ distinct predecessors. */
    fun mergePoints(): List<Int> = sceneNumbers.filter { predecessors(it).size >= 2 }.sorted()

    companion object {
        /** Implicit chain 1 -> 2 -> ... -> n for a linear script. */
        fun linear(script: Script): SceneGraph {
            val numbers = script.scenes.map { it.number }
            val edges =
                numbers.zipWithNext { a, b ->
                    SceneEdge(a, b, EdgeKind.SEQUENCE)
                }
            return SceneGraph(
                sceneNumbers = numbers,
                edges = edges,
                entryScene = numbers.firstOrNull() ?: 1,
                endingScenes = setOfNotNull(numbers.lastOrNull()),
            )
        }

        /**
         * Linear chain plus dependency edges inferred from props:
         * introduction scene -> each later usage scene.
         */
        fun withPropDependencies(
            script: Script,
            data: ContinuityData,
        ): SceneGraph {
            val base = linear(script)
            val deps = mutableListOf<SceneEdge>()
            for (prop in data.props) {
                val usage =
                    data.propUsage[prop.key]
                        ?: ContinuityChecker.scenesMentioning(script, prop.name)
                for (sceneNumber in usage) {
                    if (sceneNumber > prop.introducedInScene) {
                        deps.add(
                            SceneEdge(
                                prop.introducedInScene,
                                sceneNumber,
                                EdgeKind.DEPENDENCY,
                                prop.name,
                            ),
                        )
                    }
                }
            }
            return base.copy(edges = base.edges + deps)
        }
    }
}

object SceneGraphValidator {
    /** Full validation report for [graph]. */
    fun validate(graph: SceneGraph): CheckReport {
        val findings = mutableListOf<Finding>()
        findings += checkEndpoints(graph)
        findings += checkDuplicates(graph)
        findings += checkCycles(graph)
        findings += checkReachability(graph)
        findings += checkDeadEnds(graph)
        findings += checkChoices(graph)
        return CheckReport(findings).sorted()
    }

    fun checkEndpoints(graph: SceneGraph): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (edge in graph.edges) {
            if (!graph.contains(edge.from)) {
                findings.add(
                    Finding(
                        "edge-from-unknown-scene",
                        Severity.ERROR,
                        "Edge ${edge.from} -> ${edge.to} starts at a " +
                            "scene not in the graph",
                        edge.from,
                    ),
                )
            }
            if (!graph.contains(edge.to)) {
                findings.add(
                    Finding(
                        "edge-to-unknown-scene",
                        Severity.ERROR,
                        "Edge ${edge.from} -> ${edge.to} ends at a " +
                            "scene not in the graph",
                        edge.from,
                    ),
                )
            }
            if (edge.from == edge.to && edge.kind != EdgeKind.LOOP) {
                findings.add(
                    Finding(
                        "self-loop",
                        Severity.WARNING,
                        "Scene ${edge.from} has a self-loop edge of kind " +
                            edge.kind.name,
                        edge.from,
                    ),
                )
            }
        }
        if (graph.sceneNumbers.isNotEmpty() &&
            !graph.contains(graph.entryScene)
        ) {
            findings.add(
                Finding(
                    "entry-not-in-graph",
                    Severity.ERROR,
                    "Entry scene ${graph.entryScene} is not in the graph",
                    graph.entryScene,
                ),
            )
        }
        for (ending in graph.endingScenes.sorted()) {
            if (!graph.contains(ending)) {
                findings.add(
                    Finding(
                        "ending-not-in-graph",
                        Severity.ERROR,
                        "Ending scene $ending is not in the graph",
                        ending,
                    ),
                )
            }
        }
        return findings
    }

    fun checkDuplicates(graph: SceneGraph): List<Finding> {
        val counts =
            graph.edges
                .groupingBy { Triple(it.from, it.to, it.kind) }
                .eachCount()
        return counts
            .filterValues { it > 1 }
            .entries
            .sortedWith(compareBy({ it.key.first }, { it.key.second }))
            .map { (key, count) ->
                Finding(
                    "duplicate-edge",
                    Severity.WARNING,
                    "Edge ${key.first} -> ${key.second} (${key.third}) " +
                        "appears $count times",
                    key.first,
                )
            }
    }

    /**
     * Cycles are errors for DEPENDENCY edges (impossible to satisfy) and
     * warnings for flow edges unless marked LOOP.
     */
    fun checkCycles(graph: SceneGraph): List<Finding> {
        val findings = mutableListOf<Finding>()
        val dependencyGraph =
            graph.copy(
                edges = graph.edges.filter { it.kind == EdgeKind.DEPENDENCY },
            )
        for (cycle in findCycles(dependencyGraph)) {
            findings.add(
                Finding(
                    "dependency-cycle",
                    Severity.ERROR,
                    "Dependency cycle: " +
                        cycle.joinToString(" -> ") +
                        " -> ${cycle.first()}",
                    cycle.first(),
                ),
            )
        }
        val flowGraph =
            graph.copy(
                edges =
                    graph.edges.filter {
                        it.kind == EdgeKind.SEQUENCE || it.kind == EdgeKind.CHOICE
                    },
            )
        for (cycle in findCycles(flowGraph)) {
            findings.add(
                Finding(
                    "flow-cycle",
                    Severity.WARNING,
                    "Flow cycle without LOOP marker: " +
                        cycle.joinToString(" -> ") +
                        " -> ${cycle.first()}",
                    cycle.first(),
                ),
            )
        }
        return findings
    }

    /**
     * Finds elementary cycles via DFS back edges (one report per back
     * edge, deterministic order). Sufficient for validation reporting.
     */
    fun findCycles(graph: SceneGraph): List<List<Int>> {
        val cycles = mutableListOf<List<Int>>()
        val state = mutableMapOf<Int, Int>() // 0 unvisited, 1 in stack, 2 done
        val stack = mutableListOf<Int>()

        fun dfs(node: Int) {
            state[node] = 1
            stack.add(node)
            for (next in graph.successors(node).sorted()) {
                if (!graph.contains(next)) continue
                when (state[next] ?: 0) {
                    0 -> dfs(next)
                    1 -> {
                        val start = stack.indexOf(next)
                        if (start >= 0) {
                            cycles.add(stack.subList(start, stack.size).toList())
                        }
                    }
                    else -> Unit
                }
            }
            stack.removeAt(stack.lastIndex)
            state[node] = 2
        }
        for (node in graph.sceneNumbers.sorted()) {
            if ((state[node] ?: 0) == 0) dfs(node)
        }
        return cycles
    }

    /** Scenes reachable from the entry following flow edges. */
    fun reachableFromEntry(graph: SceneGraph): Set<Int> {
        if (!graph.contains(graph.entryScene)) return emptySet()
        val visited = LinkedHashSet<Int>()
        val queue = ArrayDeque<Int>()
        queue.add(graph.entryScene)
        visited.add(graph.entryScene)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            for (edge in graph.outgoing(node)) {
                if (edge.kind == EdgeKind.DEPENDENCY) continue
                if (graph.contains(edge.to) && visited.add(edge.to)) {
                    queue.add(edge.to)
                }
            }
        }
        return visited
    }

    fun checkReachability(graph: SceneGraph): List<Finding> {
        if (graph.sceneNumbers.isEmpty()) return emptyList()
        val reachable = reachableFromEntry(graph)
        return graph.sceneNumbers.filter { it !in reachable }.sorted().map {
            Finding(
                "unreachable-scene",
                Severity.WARNING,
                "Scene $it is not reachable from entry scene " +
                    graph.entryScene,
                it,
            )
        }
    }

    fun checkDeadEnds(graph: SceneGraph): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (sceneNumber in graph.sceneNumbers.sorted()) {
            val flowOut =
                graph.outgoing(sceneNumber).any {
                    it.kind != EdgeKind.DEPENDENCY
                }
            if (!flowOut && sceneNumber !in graph.endingScenes) {
                findings.add(
                    Finding(
                        "dead-end-scene",
                        Severity.WARNING,
                        "Scene $sceneNumber has no outgoing flow edge and " +
                            "is not marked as an ending",
                        sceneNumber,
                    ),
                )
            }
        }
        return findings
    }

    fun checkChoices(graph: SceneGraph): List<Finding> {
        val findings = mutableListOf<Finding>()
        val choiceEdges = graph.edges.filter { it.kind == EdgeKind.CHOICE }
        val byFrom = choiceEdges.groupBy { it.from }
        for ((from, edges) in byFrom.toSortedMap()) {
            if (edges.map { it.to }.distinct().size < 2) {
                findings.add(
                    Finding(
                        "single-option-choice",
                        Severity.WARNING,
                        "Scene $from has a CHOICE edge but only one " +
                            "distinct target",
                        from,
                    ),
                )
            }
            val unlabeled = edges.count { it.label.isBlank() }
            if (unlabeled > 0) {
                findings.add(
                    Finding(
                        "unlabeled-choice",
                        Severity.INFO,
                        "Scene $from has $unlabeled choice edge(s) " +
                            "without a label",
                        from,
                    ),
                )
            }
        }
        return findings
    }

    /**
     * Topological order over dependency + sequence edges (Kahn's
     * algorithm, smallest scene first for determinism). Null on cycle.
     */
    fun topologicalOrder(graph: SceneGraph): List<Int>? {
        val indegree = graph.sceneNumbers.associateWith { 0 }.toMutableMap()
        val adjacency = mutableMapOf<Int, MutableList<Int>>()
        for (edge in graph.edges) {
            if (edge.kind == EdgeKind.LOOP) continue
            if (!graph.contains(edge.from) || !graph.contains(edge.to)) {
                continue
            }
            if (edge.from == edge.to) continue
            adjacency.getOrPut(edge.from) { mutableListOf() }.add(edge.to)
            indegree[edge.to] = (indegree[edge.to] ?: 0) + 1
        }
        val ready = ArrayDeque<Int>()
        for (node in graph.sceneNumbers.sorted()) {
            if ((indegree[node] ?: 0) == 0) ready.add(node)
        }
        val order = mutableListOf<Int>()
        while (ready.isNotEmpty()) {
            val node = ready.removeFirst()
            order.add(node)
            val newlyReady = mutableListOf<Int>()
            for (next in (adjacency[node] ?: emptyList()).sorted()) {
                val d = (indegree[next] ?: 0) - 1
                indegree[next] = d
                if (d == 0) newlyReady.add(next)
            }
            // Keep the ready queue sorted for deterministic output.
            val merged = (ready.toList() + newlyReady).sorted()
            ready.clear()
            ready.addAll(merged)
        }
        return if (order.size == graph.sceneNumbers.size) order else null
    }

    /** Shortest path (fewest scenes) from [from] to [to], flow edges. */
    fun shortestPath(
        graph: SceneGraph,
        from: Int,
        to: Int,
    ): List<Int>? {
        if (!graph.contains(from) || !graph.contains(to)) return null
        if (from == to) return listOf(from)
        val parent = mutableMapOf<Int, Int>()
        val visited = mutableSetOf(from)
        val queue = ArrayDeque<Int>()
        queue.add(from)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            for (edge in graph.outgoing(node)) {
                if (edge.kind == EdgeKind.DEPENDENCY) continue
                val next = edge.to
                if (!graph.contains(next) || next in visited) continue
                visited.add(next)
                parent[next] = node
                if (next == to) {
                    val path = mutableListOf(to)
                    var cursor = to
                    while (cursor != from) {
                        cursor = parent[cursor] ?: return null
                        path.add(cursor)
                    }
                    return path.reversed()
                }
                queue.add(next)
            }
        }
        return null
    }

    /**
     * Critical path by scene duration: the longest dependency-respecting
     * chain. [durations] maps scene number -> seconds (missing = 0).
     * Returns path + total seconds. Requires an acyclic graph.
     */
    fun criticalPath(
        graph: SceneGraph,
        durations: Map<Int, Double>,
    ): Pair<List<Int>, Double>? {
        val order = topologicalOrder(graph) ?: return null
        if (order.isEmpty()) return emptyList<Int>() to 0.0
        val best = mutableMapOf<Int, Double>()
        val parent = mutableMapOf<Int, Int?>()
        for (node in order) {
            val preds =
                graph
                    .predecessors(node)
                    .filter { it in best }
            val bestPred = preds.maxByOrNull { best[it] ?: 0.0 }
            best[node] = (durations[node] ?: 0.0) +
                (bestPred?.let { best[it] } ?: 0.0)
            parent[node] = bestPred
        }
        val end = order.maxByOrNull { best[it] ?: 0.0 } ?: return null
        val path = mutableListOf<Int>()
        var cursor: Int? = end
        while (cursor != null) {
            path.add(cursor)
            cursor = parent[cursor]
        }
        return path.reversed() to StoryboardMath.seconds3(best[end] ?: 0.0)
    }

    /**
     * All root-to-ending paths, capped at [maxPaths] to stay bounded on
     * highly branching graphs. Deterministic DFS order.
     */
    fun allPaths(
        graph: SceneGraph,
        maxPaths: Int = 256,
    ): List<List<Int>> {
        require(maxPaths >= 1) { "maxPaths must be >= 1" }
        val paths = mutableListOf<List<Int>>()
        val stack = mutableListOf<Int>()
        val inStack = mutableSetOf<Int>()

        fun dfs(node: Int) {
            if (paths.size >= maxPaths) return
            stack.add(node)
            inStack.add(node)
            val nexts =
                graph
                    .outgoing(node)
                    .filter { it.kind != EdgeKind.DEPENDENCY }
                    .map { it.to }
                    .filter { graph.contains(it) && it !in inStack }
                    .distinct()
                    .sorted()
            if (nexts.isEmpty()) {
                if (node in graph.endingScenes ||
                    graph.endingScenes.isEmpty()
                ) {
                    paths.add(stack.toList())
                }
            } else {
                for (next in nexts) {
                    dfs(next)
                    if (paths.size >= maxPaths) break
                }
            }
            stack.removeAt(stack.lastIndex)
            inStack.remove(node)
        }
        if (graph.contains(graph.entryScene)) dfs(graph.entryScene)
        return paths
    }

    /** Duration range across all paths (min/max total seconds). */
    fun pathDurationRange(
        graph: SceneGraph,
        durations: Map<Int, Double>,
        maxPaths: Int = 256,
    ): Pair<Double, Double>? {
        val paths = allPaths(graph, maxPaths)
        if (paths.isEmpty()) return null
        val totals =
            paths.map { path ->
                path.sumOf { durations[it] ?: 0.0 }
            }
        return StoryboardMath.seconds3(totals.min()) to
            StoryboardMath.seconds3(totals.max())
    }

    /** Scenes that must be produced before [sceneNumber] (dependencies). */
    fun prerequisites(
        graph: SceneGraph,
        sceneNumber: Int,
    ): Set<Int> {
        val result = LinkedHashSet<Int>()
        val queue = ArrayDeque<Int>()
        queue.add(sceneNumber)
        val seen = mutableSetOf(sceneNumber)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            for (edge in graph.incoming(node)) {
                if (edge.kind != EdgeKind.DEPENDENCY) continue
                if (seen.add(edge.from)) {
                    result.add(edge.from)
                    queue.add(edge.from)
                }
            }
        }
        return result
    }

    /** Graph statistics for reports. */
    fun stats(graph: SceneGraph): GraphStats {
        val reachable = reachableFromEntry(graph)
        return GraphStats(
            sceneCount = graph.sceneNumbers.size,
            edgeCount = graph.edges.size,
            branchPoints = graph.branchPoints(),
            mergePoints = graph.mergePoints(),
            unreachableCount = graph.sceneNumbers.size - reachable.size,
            hasCycle = findCycles(graph).isNotEmpty(),
            isLinear = graph.isLinear,
        )
    }

    /** DOT (Graphviz) rendering, deterministic ordering. */
    fun toDot(
        graph: SceneGraph,
        title: String = "storyboard",
    ): String {
        val sb = StringBuilder()
        sb
            .append("digraph ")
            .append(StoryboardIds.slugify(title, "graph"))
            .append(" {\n")
        sb.append("  rankdir=LR;\n")
        for (node in graph.sceneNumbers.sorted()) {
            val shape =
                when {
                    node == graph.entryScene -> "doublecircle"
                    node in graph.endingScenes -> "box"
                    else -> "ellipse"
                }
            sb
                .append("  sc")
                .append(node)
                .append(" [label=\"")
                .append(node)
                .append("\", shape=")
                .append(shape)
                .append("];\n")
        }
        val sortedEdges =
            graph.edges.sortedWith(
                compareBy({ it.from }, { it.to }, { it.kind.name }, { it.label }),
            )
        for (edge in sortedEdges) {
            val style =
                when (edge.kind) {
                    EdgeKind.DEPENDENCY -> "dashed"
                    EdgeKind.CHOICE -> "bold"
                    EdgeKind.TIME_JUMP -> "dotted"
                    EdgeKind.LOOP -> "dashed"
                    EdgeKind.SEQUENCE -> "solid"
                }
            sb
                .append("  sc")
                .append(edge.from)
                .append(" -> sc")
                .append(edge.to)
                .append(" [style=")
                .append(style)
            if (edge.label.isNotEmpty()) {
                sb
                    .append(", label=\"")
                    .append(edge.label.replace("\"", "'"))
                    .append('"')
            }
            sb.append("];\n")
        }
        sb.append("}\n")
        return sb.toString()
    }
}

/** Aggregate scene-graph statistics. */
data class GraphStats(
    val sceneCount: Int,
    val edgeCount: Int,
    val branchPoints: List<Int>,
    val mergePoints: List<Int>,
    val unreachableCount: Int,
    val hasCycle: Boolean,
    val isLinear: Boolean,
)
