package com.rotalex.videostudio.core.engine.factory

enum class DependencyKind {
    VIDEO_USES_TEMPLATE,
    VIDEO_USES_ASSET,
    PROJECT_CONTAINS_VIDEO,
    TEMPLATE_FORKED_FROM,
    COLLECTION_CONTAINS_VIDEO,
    VIDEO_DERIVED_FROM,
    TEMPLATE_USES_ASSET,
    PROJECT_USES_TEMPLATE,
}

data class CatalogDependency(
    val fromKind: String,
    val fromId: String,
    val toKind: String,
    val toId: String,
    val kind: DependencyKind,
) {
    fun fromKey(): String = "$fromKind:$fromId"

    fun toKey(): String = "$toKind:$toId"
}

/**
 * Dependency graph over catalog resources. Answers the two questions that
 * matter before deleting or changing anything: "what breaks if this goes
 * away" (dependents) and "what does this need" (dependencies), with cycle
 * detection for fork/derive chains.
 */
class DependencyGraph(
    edges: List<CatalogDependency>,
) {
    private val edges: List<CatalogDependency> = edges.distinct()
    private val outgoing: Map<String, List<CatalogDependency>> =
        this.edges.groupBy { it.fromKey() }
    private val incoming: Map<String, List<CatalogDependency>> =
        this.edges.groupBy { it.toKey() }

    fun directDependencies(
        kind: String,
        id: String,
    ): List<CatalogDependency> = outgoing["$kind:$id"] ?: emptyList()

    fun directDependents(
        kind: String,
        id: String,
    ): List<CatalogDependency> = incoming["$kind:$id"] ?: emptyList()

    private fun reachable(
        startKey: String,
        next: (String) -> List<String>,
    ): Set<String> {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.addAll(next(startKey))
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (visited.add(current)) {
                queue.addAll(next(current))
            }
        }
        return visited - startKey
    }

    fun allDependencies(
        kind: String,
        id: String,
    ): Set<String> =
        reachable("$kind:$id") { key ->
            (outgoing[key] ?: emptyList()).map { it.toKey() }
        }

    fun allDependents(
        kind: String,
        id: String,
    ): Set<String> =
        reachable("$kind:$id") { key ->
            (incoming[key] ?: emptyList()).map { it.fromKey() }
        }

    data class ImpactReport(
        val resourceKey: String,
        val directDependents: List<String>,
        val transitiveDependents: Set<String>,
        val blockingKinds: Set<DependencyKind>,
    ) {
        val isSafeToDelete: Boolean get() = transitiveDependents.isEmpty()

        fun describe(): String =
            if (isSafeToDelete) {
                "$resourceKey has no dependents"
            } else {
                "$resourceKey is used by ${transitiveDependents.size} resources " +
                    "(${directDependents.size} direct)"
            }
    }

    fun impactOf(
        kind: String,
        id: String,
    ): ImpactReport {
        val direct = directDependents(kind, id)
        return ImpactReport(
            resourceKey = "$kind:$id",
            directDependents = direct.map { it.fromKey() },
            transitiveDependents = allDependents(kind, id),
            blockingKinds = direct.map { it.kind }.toSet(),
        )
    }

    /** Topological order (dependencies first); throws on cycles. */
    fun topologicalOrder(): List<String> {
        val nodes = (edges.map { it.fromKey() } + edges.map { it.toKey() }).toSet()
        val indegree = nodes.associateWith { 0 }.toMutableMap()
        for (edge in edges) {
            indegree[edge.fromKey()] = (indegree[edge.fromKey()] ?: 0) + 1
        }
        val ready = ArrayDeque<String>()
        ready.addAll(nodes.filter { indegree[it] == 0 }.sorted())
        val order = mutableListOf<String>()
        while (ready.isNotEmpty()) {
            val node = ready.removeFirst()
            order += node
            for (edge in incoming[node] ?: emptyList()) {
                val dependent = edge.fromKey()
                indegree[dependent] = (indegree[dependent] ?: 0) - 1
                if (indegree[dependent] == 0) ready.addLast(dependent)
            }
        }
        if (order.size != nodes.size) {
            val cyclic = nodes - order.toSet()
            throw FactoryException(
                FactoryErrorCode.CYCLE_DETECTED,
                "dependency cycle involving ${cyclic.sorted()}",
            )
        }
        return order
    }

    fun findCycle(): List<String>? {
        val state = mutableMapOf<String, Int>() // 0 unvisited, 1 in stack, 2 done
        val stack = mutableListOf<String>()
        var cycle: List<String>? = null

        fun visit(node: String) {
            if (cycle != null) return
            state[node] = 1
            stack += node
            for (edge in outgoing[node] ?: emptyList()) {
                val next = edge.toKey()
                when (state[next] ?: 0) {
                    1 -> {
                        val start = stack.indexOf(next)
                        cycle = stack.drop(start) + next
                        return
                    }
                    0 -> visit(next)
                }
                if (cycle != null) return
            }
            stack.removeLast()
            state[node] = 2
        }
        val nodes = (edges.map { it.fromKey() } + edges.map { it.toKey() }).toSet()
        for (node in nodes.sorted()) {
            if ((state[node] ?: 0) == 0) visit(node)
            if (cycle != null) break
        }
        return cycle
    }

    fun orphans(allResourceKeys: Set<String>): Set<String> {
        val referenced =
            edges.map { it.toKey() }.toSet() +
                edges.map { it.fromKey() }.toSet()
        return allResourceKeys - referenced
    }
}
