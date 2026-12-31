package com.rotalex.videostudio.core.engine.distributed

/**
 * Logical clocks for distributed rendering (idea 75): Lamport timestamps
 * for total-order tie-breaking, vector clocks for causality, and a hybrid
 * logical clock (HLC) that stays close to wall time without trusting it.
 * Wall clocks on render workers are never used for correctness.
 */

/** Lamport timestamp: counter + node id tie-breaker. */
public data class LamportTimestamp(
    public val counter: Long,
    public val nodeId: String,
) : Comparable<LamportTimestamp> {
    init {
        require(counter >= 0L) { "counter must not be negative" }
        require(nodeId.isNotBlank()) { "nodeId required" }
    }

    override fun compareTo(other: LamportTimestamp): Int {
        val byCounter = counter.compareTo(other.counter)
        return if (byCounter != 0) byCounter else nodeId.compareTo(other.nodeId)
    }

    /** Canonical text `counter@node`. */
    public val text: String get() = counter.toString() + "@" + nodeId

    public companion object {
        /** Parses [text] form; null on malformed input. */
        public fun parse(text: String): LamportTimestamp? {
            val at = text.lastIndexOf('@')
            if (at <= 0 || at == text.lastIndex) return null
            val counter = text.substring(0, at).toLongOrNull() ?: return null
            if (counter < 0L) return null
            return LamportTimestamp(counter, text.substring(at + 1))
        }
    }
}

/** Mutable Lamport clock for one node. Not thread-safe; confine or lock. */
public class LamportClock(
    public val nodeId: String,
) {
    init {
        require(nodeId.isNotBlank()) { "nodeId required" }
    }

    private var counter: Long = 0L

    /** Current timestamp without advancing. */
    public fun now(): LamportTimestamp = LamportTimestamp(counter, nodeId)

    /** Advances and returns the new timestamp (local event / send). */
    public fun tick(): LamportTimestamp {
        counter += 1L
        return now()
    }

    /** Merges a received timestamp and advances (receive event). */
    public fun observe(remote: LamportTimestamp): LamportTimestamp {
        counter = maxOf(counter, remote.counter) + 1L
        return now()
    }
}

/** Causal relation between two vector clocks. */
public enum class CausalRelation { EQUAL, BEFORE, AFTER, CONCURRENT }

/** Immutable vector clock over node counters. */
public data class VectorClock(
    public val counters: Map<String, Long>,
) {
    init {
        require(counters.values.all { it >= 0L }) { "counters must not be negative" }
        require(counters.keys.all { it.isNotBlank() }) { "node ids required" }
    }

    /** Counter for [nodeId], 0 when absent. */
    public fun counterOf(nodeId: String): Long = counters[nodeId] ?: 0L

    /** Clock after a local event on [nodeId]. */
    public fun tick(nodeId: String): VectorClock {
        require(nodeId.isNotBlank()) { "nodeId required" }
        return VectorClock(counters + (nodeId to counterOf(nodeId) + 1L))
    }

    /** Least upper bound: element-wise maximum. */
    public fun merge(other: VectorClock): VectorClock {
        val merged = counters.toMutableMap()
        for ((node, value) in other.counters) merged[node] = maxOf(merged[node] ?: 0L, value)
        return VectorClock(merged)
    }

    /** Causal relation of this clock to [other]. */
    public fun relationTo(other: VectorClock): CausalRelation {
        val nodes = counters.keys + other.counters.keys
        var less = false
        var greater = false
        for (node in nodes) {
            val a = counterOf(node)
            val b = other.counterOf(node)
            if (a < b) less = true
            if (a > b) greater = true
        }
        return when {
            less && greater -> CausalRelation.CONCURRENT
            less -> CausalRelation.BEFORE
            greater -> CausalRelation.AFTER
            else -> CausalRelation.EQUAL
        }
    }

    /** True when this clock causally precedes or equals [other]. */
    public fun happensBeforeOrEqual(other: VectorClock): Boolean =
        relationTo(other) == CausalRelation.BEFORE || relationTo(other) == CausalRelation.EQUAL

    /** Canonical text `node:counter,...` sorted by node. */
    public val text: String
        get() = counters.toSortedMap().entries.joinToString(",") { it.key + ":" + it.value }

    public companion object {
        /** Empty clock. */
        public val EMPTY: VectorClock = VectorClock(emptyMap())

        /** Parses [text] form; null on malformed input. */
        public fun parse(text: String): VectorClock? {
            if (text.isEmpty()) return EMPTY
            val map = mutableMapOf<String, Long>()
            for (part in text.split(',')) {
                val sep = part.lastIndexOf(':')
                if (sep <= 0) return null
                val value = part.substring(sep + 1).toLongOrNull() ?: return null
                if (value < 0L) return null
                map[part.substring(0, sep)] = value
            }
            return VectorClock(map)
        }
    }
}

/** Hybrid logical clock timestamp: physical millis + logical counter + node. */
public data class HlcTimestamp(
    public val physicalMillis: Long,
    public val logical: Int,
    public val nodeId: String,
) : Comparable<HlcTimestamp> {
    init {
        require(physicalMillis >= 0L) { "physicalMillis must not be negative" }
        require(logical >= 0) { "logical must not be negative" }
        require(nodeId.isNotBlank()) { "nodeId required" }
    }

    override fun compareTo(other: HlcTimestamp): Int {
        val byPhysical = physicalMillis.compareTo(other.physicalMillis)
        if (byPhysical != 0) return byPhysical
        val byLogical = logical.compareTo(other.logical)
        return if (byLogical != 0) byLogical else nodeId.compareTo(other.nodeId)
    }
}

/**
 * Hybrid logical clock. [wallMillis] is injected so tests are deterministic
 * and production can supply a monotonic-adjusted wall clock.
 */
public class HybridLogicalClock(
    public val nodeId: String,
    private val wallMillis: () -> Long,
    public val maxDriftMillis: Long = 60_000L,
) {
    init {
        require(nodeId.isNotBlank()) { "nodeId required" }
        require(maxDriftMillis > 0L) { "maxDriftMillis must be positive" }
    }

    private var lastPhysical: Long = 0L
    private var lastLogical: Int = 0

    /** Timestamp for a local/send event. Never goes backwards. */
    public fun now(): HlcTimestamp {
        val wall = wallMillis()
        if (wall > lastPhysical) {
            lastPhysical = wall
            lastLogical = 0
        } else {
            lastLogical += 1
        }
        return HlcTimestamp(lastPhysical, lastLogical, nodeId)
    }

    /**
     * Merges a remote timestamp. Returns null when the remote clock is
     * beyond [maxDriftMillis] ahead: that worker's clock is not trusted
     * and the message must be rejected, not silently absorbed.
     */
    public fun observe(remote: HlcTimestamp): HlcTimestamp? {
        val wall = wallMillis()
        if (remote.physicalMillis - wall > maxDriftMillis) return null
        val physical = maxOf(wall, lastPhysical, remote.physicalMillis)
        val logical =
            when {
                physical == lastPhysical && physical == remote.physicalMillis ->
                    maxOf(lastLogical, remote.logical) + 1
                physical == lastPhysical -> lastLogical + 1
                physical == remote.physicalMillis -> remote.logical + 1
                else -> 0
            }
        lastPhysical = physical
        lastLogical = logical
        return HlcTimestamp(lastPhysical, lastLogical, nodeId)
    }
}
