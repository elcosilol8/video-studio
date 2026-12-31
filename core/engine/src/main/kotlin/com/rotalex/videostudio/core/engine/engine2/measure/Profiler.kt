package com.rotalex.videostudio.core.engine.engine2.measure

import com.rotalex.videostudio.core.engine.engine2.core.Stats

/**
 * Sampling profiler model: aggregates stack samples into a call tree with
 * self/total time, renders folded stacks (flamegraph input) and top-N
 * hotspots. Samples are supplied by the caller (async-profiler/JFR in the
 * repo integration); aggregation here is pure and deterministic, which is
 * what the kernel gate's profiling evidence is built from.
 */

data class StackSample(
    val frames: List<String>,
    val weightNanos: Long = 1,
) {
    init {
        require(frames.isNotEmpty())
        require(weightNanos > 0)
    }
    // frames[0] is the root (entry), last is the leaf.
}

class CallTreeNode(
    val name: String,
) {
    var selfNanos: Long = 0
    var totalNanos: Long = 0
    val children: MutableMap<String, CallTreeNode> = LinkedHashMap()

    fun child(name: String): CallTreeNode = children.getOrPut(name) { CallTreeNode(name) }

    fun render(
        indent: Int = 0,
        minFraction: Double = 0.01,
        rootTotal: Long = totalNanos,
    ): String =
        buildString {
            val fraction = if (rootTotal == 0L) 0.0 else totalNanos.toDouble() / rootTotal
            if (indent > 0 && fraction < minFraction) return@buildString
            append("  ".repeat(indent))
            appendLine(
                "$name total=${"%.1f".format(fraction * 100)}% " +
                    "self=${"%.1f".format(if (rootTotal == 0L) 0.0 else selfNanos.toDouble() / rootTotal * 100)}%",
            )
            children.values
                .sortedByDescending { it.totalNanos }
                .forEach { append(it.render(indent + 1, minFraction, rootTotal)) }
        }
}

class Profiler {
    private val root = CallTreeNode("root")
    private var sampleCount: Long = 0
    private val selfByFunction = mutableMapOf<String, Long>()
    private val totalByFunction = mutableMapOf<String, Long>()

    fun add(sample: StackSample) {
        sampleCount++
        var node = root
        node.totalNanos += sample.weightNanos
        val seenInStack = mutableSetOf<String>()
        for (frame in sample.frames) {
            node = node.child(frame)
            node.totalNanos += sample.weightNanos
            if (seenInStack.add(frame)) {
                totalByFunction[frame] = (totalByFunction[frame] ?: 0) + sample.weightNanos
            }
        }
        node.selfNanos += sample.weightNanos
        val leaf = sample.frames.last()
        selfByFunction[leaf] = (selfByFunction[leaf] ?: 0) + sample.weightNanos
    }

    fun addAll(samples: List<StackSample>) = samples.forEach { add(it) }

    fun totalNanos(): Long = root.totalNanos

    fun samples(): Long = sampleCount

    fun tree(): CallTreeNode = root

    data class Hotspot(
        val function: String,
        val selfNanos: Long,
        val totalNanos: Long,
        val selfFraction: Double,
    )

    fun hotspots(topN: Int = 10): List<Hotspot> {
        val total = totalNanos().coerceAtLeast(1)
        return selfByFunction.entries
            .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .take(topN)
            .map { (function, self) ->
                Hotspot(function, self, totalByFunction[function] ?: self, self.toDouble() / total)
            }
    }

    /** Folded stacks format: "root;child;leaf count" per line, sorted. */
    fun foldedStacks(): String {
        val lines = mutableListOf<String>()

        fun walk(
            node: CallTreeNode,
            prefix: List<String>,
        ) {
            if (node.selfNanos > 0 && prefix.isNotEmpty()) {
                lines += prefix.joinToString(";") + " " + node.selfNanos
            }
            for (child in node.children.values) walk(child, prefix + child.name)
        }
        walk(root, emptyList())
        return lines.sorted().joinToString("\n")
    }

    fun render(topN: Int = 10): String =
        buildString {
            appendLine("profile samples=$sampleCount totalNanos=${totalNanos()}")
            appendLine("hotspots:")
            for (hotspot in hotspots(topN)) {
                appendLine(
                    "  ${hotspot.function} self=${"%.1f".format(hotspot.selfFraction * 100)}% " +
                        "total=${hotspot.totalNanos}",
                )
            }
            append(root.render())
        }
}

/**
 * Memory profiler model: allocation sites with bytes and counts, retained
 * size estimation, and leak suspects (sites whose retained bytes grow
 * monotonically across snapshots).
 */
data class AllocationSite(
    val site: String,
    val bytes: Long,
    val allocations: Long,
) {
    val meanBytes: Double get() = if (allocations == 0L) 0.0 else bytes.toDouble() / allocations
}

data class MemorySnapshot(
    val atMillis: Long,
    val heapUsedBytes: Long,
    val sites: List<AllocationSite>,
)

object MemoryAnalyzer {
    fun topSites(
        snapshot: MemorySnapshot,
        topN: Int = 10,
    ): List<AllocationSite> =
        snapshot.sites
            .sortedWith(compareByDescending<AllocationSite> { it.bytes }.thenBy { it.site })
            .take(topN)

    data class GrowthSuspect(
        val site: String,
        val growthBytesPerSnapshot: Double,
        val snapshots: Int,
    )

    /**
     * Sites growing in (almost) every snapshot with a positive linear
     * trend are leak suspects. Requires at least 3 snapshots.
     */
    fun leakSuspects(
        snapshots: List<MemorySnapshot>,
        minGrowthBytes: Long = 1024 * 1024,
    ): List<GrowthSuspect> {
        if (snapshots.size < 3) return emptyList()
        val ordered = snapshots.sortedBy { it.atMillis }
        val sites = ordered.flatMap { it.sites.map { s -> s.site } }.distinct()
        val suspects = mutableListOf<GrowthSuspect>()
        for (site in sites) {
            val series =
                ordered.map { snapshot ->
                    snapshot.sites.firstOrNull { it.site == site }?.bytes ?: 0L
                }
            val growthSteps = series.zipWithNext().count { (a, b) -> b > a }
            val totalGrowth = series.last() - series.first()
            if (growthSteps >= series.size - 2 && totalGrowth >= minGrowthBytes) {
                suspects +=
                    GrowthSuspect(
                        site = site,
                        growthBytesPerSnapshot = totalGrowth.toDouble() / (series.size - 1),
                        snapshots = series.size,
                    )
            }
        }
        return suspects.sortedByDescending { it.growthBytesPerSnapshot }
    }

    fun heapTrendMillis(snapshots: List<MemorySnapshot>): Double {
        if (snapshots.size < 2) return 0.0
        val ordered = snapshots.sortedBy { it.atMillis }
        val xs = ordered.map { it.atMillis.toDouble() }
        val ys = ordered.map { it.heapUsedBytes.toDouble() }
        // Least squares slope bytes/ms.
        val meanX = Stats.mean(xs)
        val meanY = Stats.mean(ys)
        var numerator = 0.0
        var denominator = 0.0
        for (i in xs.indices) {
            numerator += (xs[i] - meanX) * (ys[i] - meanY)
            denominator += (xs[i] - meanX) * (xs[i] - meanX)
        }
        return if (denominator == 0.0) 0.0 else numerator / denominator
    }
}
