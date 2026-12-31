package com.rotalex.videostudio.core.engine.segments

/**
 * Local CAS layout and eviction policy (idea 54). Objects live under a
 * two-level shard by digest; eviction is size-bounded LRU that never
 * evicts objects pinned by an in-flight manifest or the latest complete
 * render. Policy is pure data + decisions; filesystem work stays above.
 */

/** One stored object as the eviction policy sees it. */
public data class CasEntryInfo(
    public val key: CasKey,
    public val byteSize: Long,
    public val lastAccessCounter: Long,
    public val pinned: Boolean = false,
) {
    init {
        require(byteSize >= 0L) { "byteSize must not be negative" }
        require(lastAccessCounter >= 0L) { "lastAccessCounter must not be negative" }
    }
}

/** Eviction configuration. */
public data class CasEvictionPolicy(
    public val maxBytes: Long,
    public val targetFraction: Double = 0.85,
    public val minFreeBytes: Long = 0L,
) {
    init {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        require(targetFraction in 0.1..1.0) { "targetFraction must be in [0.1,1]" }
        require(minFreeBytes >= 0L) { "minFreeBytes must not be negative" }
    }

    /** Byte target after an eviction pass. */
    public val targetBytes: Long get() = (maxBytes * targetFraction).toLong()
}

/** Layout + eviction decisions. */
public object LocalCasLayout {
    /** Relative path of an object under the CAS root. */
    public fun objectPath(
        key: CasKey,
        extension: String = "mp4",
    ): String = key.kind.prefix + "/" + key.shardPath(extension)

    /** Temporary upload path; renamed atomically into place when verified. */
    public fun tempPath(
        key: CasKey,
        workerId: String,
    ): String {
        require(workerId.isNotBlank()) { "workerId required" }
        return "tmp/" + workerId + "-" + key.digestHex + ".part"
    }

    /** True when [path] looks like a CAS object path for [kind]. */
    public fun isObjectPath(
        path: String,
        kind: CasObjectKind,
    ): Boolean {
        val parts = path.split('/')
        if (parts.size != 4 || parts[0] != kind.prefix) return false
        if (parts[1].length != 2 || parts[2].length != 2) return false
        val stem = parts[3].substringBefore('.')
        return Sha256.isDigestHex(stem) && stem.startsWith(parts[1] + parts[2])
    }

    /**
     * Chooses eviction victims: least-recently-used unpinned objects until
     * total size fits the policy target and [freeBytes] reaches the floor.
     * Returns keys in eviction order; empty when already within budget.
     */
    public fun evictionVictims(
        entries: List<CasEntryInfo>,
        policy: CasEvictionPolicy,
        freeBytes: Long,
    ): List<CasKey> {
        require(freeBytes >= 0L) { "freeBytes must not be negative" }
        var total = entries.sumOf { it.byteSize }
        var free = freeBytes
        if (total <= policy.maxBytes && free >= policy.minFreeBytes) return emptyList()
        val victims = mutableListOf<CasKey>()
        val candidates =
            entries
                .filter { !it.pinned }
                .sortedWith(compareBy<CasEntryInfo> { it.lastAccessCounter }.thenByDescending { it.byteSize })
        for (candidate in candidates) {
            if (total <= policy.targetBytes && free >= policy.minFreeBytes) break
            victims.add(candidate.key)
            total -= candidate.byteSize
            free += candidate.byteSize
        }
        return victims
    }

    /** Pinned byte total: the floor eviction can never go below. */
    public fun pinnedBytes(entries: List<CasEntryInfo>): Long = entries.filter { it.pinned }.sumOf { it.byteSize }

    /** True when pinned content alone exceeds the budget: operator action needed. */
    public fun isOverPinned(
        entries: List<CasEntryInfo>,
        policy: CasEvictionPolicy,
    ): Boolean = pinnedBytes(entries) > policy.maxBytes
}
