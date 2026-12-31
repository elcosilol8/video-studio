package com.rotalex.videostudio.core.engine.preview

/**
 * Byte-bounded LRU cache of preview frames held in RAM.
 *
 * Eviction is by least-recently-used order with two refinements that matter
 * for scrubbing:
 * - pinned entries (the frame currently on screen) are never evicted;
 * - a lower-quality entry for a key is replaced, not duplicated, when a
 *   higher-quality frame for the same key arrives, and a late proxy never
 *   downgrades a cached exact still.
 *
 * Keys include the document revision, so edits naturally orphan old entries;
 * [invalidateRevision] drops them eagerly when memory is tight.
 */
public class RamLruCache(
    public val capacityBytes: Long,
) {
    init {
        require(capacityBytes > 0L) { "capacityBytes must be positive" }
    }

    private class Node(
        val frame: PreviewFrame,
    ) {
        var prev: Node? = null
        var next: Node? = null
        var pinned: Boolean = false
    }

    private val map = HashMap<FrameKey, Node>()
    private var head: Node? = null // most recently used
    private var tail: Node? = null // least recently used
    private var bytes: Long = 0L

    /** Bytes currently held. */
    public val sizeBytes: Long get() = bytes

    /** Number of cached frames. */
    public val entryCount: Int get() = map.size

    /** Cache hits since creation. */
    public var hits: Long = 0L
        private set

    /** Cache misses since creation. */
    public var misses: Long = 0L
        private set

    /** Entries evicted to make room. */
    public var evictions: Long = 0L
        private set

    /** Entries refused because they alone exceed capacity. */
    public var refusals: Long = 0L
        private set

    /** Hit ratio in [0, 1], or 0 before any lookup. */
    public val hitRatio: Double
        get() {
            val total = hits + misses
            return if (total == 0L) 0.0 else hits.toDouble() / total.toDouble()
        }

    /**
     * Returns the cached frame for [key] when it satisfies [quality],
     * marking it most-recently-used. A cached proxy does not satisfy a
     * [PreviewQuality.FULL] lookup: exact stills are never faked.
     */
    public fun get(
        key: FrameKey,
        quality: PreviewQuality,
    ): PreviewFrame? {
        val node = map[key]
        if (node == null || !node.frame.satisfies(quality)) {
            misses++
            return null
        }
        hits++
        moveToHead(node)
        return node.frame
    }

    /** Like [get] but without touching recency or statistics. */
    public fun peek(
        key: FrameKey,
        quality: PreviewQuality,
    ): PreviewFrame? {
        val node = map[key] ?: return null
        return if (node.frame.satisfies(quality)) node.frame else null
    }

    /** True when any quality is cached for [key]. */
    public fun contains(key: FrameKey): Boolean = map.containsKey(key)

    /** Quality cached for [key], or null. */
    public fun cachedQuality(key: FrameKey): PreviewQuality? = map[key]?.frame?.quality

    /**
     * Inserts [frame], evicting LRU entries until it fits.
     * Returns false when the frame alone exceeds capacity, or when an
     * equal-or-better frame for the same key is already cached (the cached
     * one is kept and refreshed in recency).
     */
    public fun put(frame: PreviewFrame): Boolean {
        if (frame.byteSize > capacityBytes) {
            refusals++
            return false
        }
        val existing = map[frame.key]
        if (existing != null) {
            if (existing.frame.quality.satisfies(frame.quality)) {
                moveToHead(existing)
                return false
            }
            removeNode(existing)
        }
        while (bytes + frame.byteSize > capacityBytes) {
            val victim =
                findEvictable() ?: run {
                    refusals++
                    return false
                }
            removeNode(victim)
            evictions++
        }
        val node = Node(frame)
        map[frame.key] = node
        linkHead(node)
        bytes += frame.byteSize
        return true
    }

    /** Pins [key] so it cannot be evicted (e.g. the on-screen frame). */
    public fun pin(key: FrameKey): Boolean {
        val node = map[key] ?: return false
        node.pinned = true
        return true
    }

    /** Removes the pin from [key]. */
    public fun unpin(key: FrameKey): Boolean {
        val node = map[key] ?: return false
        node.pinned = false
        return true
    }

    /** True when [key] is cached and pinned. */
    public fun isPinned(key: FrameKey): Boolean = map[key]?.pinned == true

    /** Removes one entry; returns the removed frame or null. */
    public fun remove(key: FrameKey): PreviewFrame? {
        val node = map[key] ?: return null
        removeNode(node)
        return node.frame
    }

    /**
     * Drops every entry whose revision differs from [currentRevision] for
     * [compositionId]; returns how many were dropped.
     */
    public fun invalidateRevision(
        compositionId: String,
        currentRevision: Long,
    ): Int {
        val stale =
            map.keys.filter {
                it.compositionId == compositionId && it.revision != currentRevision
            }
        for (key in stale) map[key]?.let { removeNode(it) }
        return stale.size
    }

    /** Drops every entry for [compositionId]; returns the count. */
    public fun invalidateComposition(compositionId: String): Int {
        val keys = map.keys.filter { it.compositionId == compositionId }
        for (key in keys) map[key]?.let { removeNode(it) }
        return keys.size
    }

    /**
     * Evicts LRU entries until at most [targetBytes] remain (memory
     * pressure hook). Pinned entries survive; returns evicted count.
     */
    public fun trimTo(targetBytes: Long): Int {
        var evicted = 0
        while (bytes > targetBytes) {
            val victim = findEvictable() ?: break
            removeNode(victim)
            evictions++
            evicted++
        }
        return evicted
    }

    /** Removes everything, including pinned entries. */
    public fun clear() {
        map.clear()
        head = null
        tail = null
        bytes = 0L
    }

    /** Keys from most to least recently used. */
    public fun keysByRecency(): List<FrameKey> {
        val out = ArrayList<FrameKey>(map.size)
        var node = head
        while (node != null) {
            out.add(node.frame.key)
            node = node.next
        }
        return out
    }

    /** Snapshot of statistics for diagnostics. */
    public fun stats(): CacheStats =
        CacheStats(
            entryCount = entryCount,
            sizeBytes = bytes,
            capacityBytes = capacityBytes,
            hits = hits,
            misses = misses,
            evictions = evictions,
            refusals = refusals,
        )

    private fun findEvictable(): Node? {
        var node = tail
        while (node != null && node.pinned) node = node.prev
        return node
    }

    private fun linkHead(node: Node) {
        node.prev = null
        node.next = head
        head?.prev = node
        head = node
        if (tail == null) tail = node
    }

    private fun unlink(node: Node) {
        val p = node.prev
        val n = node.next
        if (p != null) p.next = n else head = n
        if (n != null) n.prev = p else tail = p
        node.prev = null
        node.next = null
    }

    private fun moveToHead(node: Node) {
        if (node === head) return
        unlink(node)
        linkHead(node)
    }

    private fun removeNode(node: Node) {
        unlink(node)
        map.remove(node.frame.key)
        bytes -= node.frame.byteSize
    }
}

/** Point-in-time cache statistics. */
public data class CacheStats(
    val entryCount: Int,
    val sizeBytes: Long,
    val capacityBytes: Long,
    val hits: Long,
    val misses: Long,
    val evictions: Long,
    val refusals: Long,
) {
    /** Fraction of capacity in use, in [0, 1]. */
    public val utilization: Double
        get() = if (capacityBytes == 0L) 0.0 else sizeBytes.toDouble() / capacityBytes.toDouble()

    /** Hit ratio in [0, 1]. */
    public val hitRatio: Double
        get() {
            val total = hits + misses
            return if (total == 0L) 0.0 else hits.toDouble() / total.toDouble()
        }
}
