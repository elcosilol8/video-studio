package com.rotalex.videostudio.core.engine.androidapp

/**
 * Cache and storage model: LRU/TTL cache policy, storage accounting by
 * category, eviction planning and the storage-manager screen state.
 * Coil owns image caching on Android; this policy governs the app's own
 * caches (thumbnails, proxies, render outputs, downloaded assets).
 */
public enum class CacheCategory {
    THUMBNAILS,
    PROXIES,
    RENDER_OUTPUTS,
    DOWNLOADED_ASSETS,
    WAVEFORMS,
    PREVIEW_FRAMES,
    NETWORK_RESPONSES,
    OTHER,
}

public data class CacheEntry(
    public val key: String,
    public val category: CacheCategory,
    public val sizeBytes: Long,
    public val createdAtMs: EpochMs,
    public val lastAccessAtMs: EpochMs,
    public val accessCount: Int = 0,
    /** Pinned entries (open project media) are never evicted. */
    public val pinned: Boolean = false,
    public val accountId: AccountId? = null,
) {
    public fun ageMs(nowMs: EpochMs): Long = nowMs - createdAtMs

    public fun idleMs(nowMs: EpochMs): Long = nowMs - lastAccessAtMs
}

public data class CachePolicy(
    public val maxBytes: Long = 1 * Bytes.GB,
    public val categoryCaps: Map<CacheCategory, Long> = emptyMap(),
    public val ttlMs: Map<CacheCategory, Long> = DEFAULT_TTLS,
) {
    public fun capFor(category: CacheCategory): Long = categoryCaps[category] ?: maxBytes

    public fun ttlFor(category: CacheCategory): Long? = ttlMs[category]

    public companion object {
        public val DEFAULT_TTLS: Map<CacheCategory, Long> =
            mapOf(
                CacheCategory.PREVIEW_FRAMES to 1L * 24 * 3600 * 1000,
                CacheCategory.NETWORK_RESPONSES to 1L * 3600 * 1000,
                CacheCategory.WAVEFORMS to 30L * 24 * 3600 * 1000,
                CacheCategory.THUMBNAILS to 90L * 24 * 3600 * 1000,
            )
    }
}

/**
 * In-memory model of the cache index (the shell persists it). Eviction is
 * LRU with a frequency bonus: score = idle time discounted by access count,
 * so hot thumbnails survive cold proxies of the same age.
 */
public class CacheIndex(
    private val policy: CachePolicy = CachePolicy(),
) {
    private val entries = LinkedHashMap<String, CacheEntry>()

    public val size: Int get() = entries.size
    public val totalBytes: Long get() = entries.values.sumOf { it.sizeBytes }

    public fun bytesFor(category: CacheCategory): Long = entries.values.filter { it.category == category }.sumOf { it.sizeBytes }

    public fun get(
        key: String,
        nowMs: EpochMs,
    ): CacheEntry? {
        val entry = entries[key] ?: return null
        val ttl = policy.ttlFor(entry.category)
        if (ttl != null && entry.ageMs(nowMs) > ttl && !entry.pinned) {
            entries.remove(key)
            return null
        }
        val touched =
            entry.copy(
                lastAccessAtMs = nowMs,
                accessCount = entry.accessCount + 1,
            )
        entries[key] = touched
        return touched
    }

    public fun contains(key: String): Boolean = entries.containsKey(key)

    /**
     * Inserts an entry, evicting as needed. Returns evicted keys, or null
     * when the entry itself can never fit (larger than its category cap).
     */
    public fun put(
        entry: CacheEntry,
        nowMs: EpochMs,
    ): List<String>? {
        if (entry.sizeBytes > policy.capFor(entry.category)) return null
        entries[entry.key] = entry
        return evictToFit(nowMs, protectKey = entry.key)
    }

    public fun remove(key: String): CacheEntry? = entries.remove(key)

    public fun pin(
        key: String,
        pinned: Boolean,
    ) {
        entries[key]?.let { entries[key] = it.copy(pinned = pinned) }
    }

    public fun clearCategory(category: CacheCategory): Long {
        val victims = entries.values.filter { it.category == category && !it.pinned }
        victims.forEach { entries.remove(it.key) }
        return victims.sumOf { it.sizeBytes }
    }

    public fun clearAccount(accountId: AccountId): Long {
        val victims = entries.values.filter { it.accountId == accountId }
        victims.forEach { entries.remove(it.key) }
        return victims.sumOf { it.sizeBytes }
    }

    /** Removes expired entries; returns freed bytes. */
    public fun purgeExpired(nowMs: EpochMs): Long {
        val victims =
            entries.values.filter { entry ->
                val ttl = policy.ttlFor(entry.category)
                ttl != null && entry.ageMs(nowMs) > ttl && !entry.pinned
            }
        victims.forEach { entries.remove(it.key) }
        return victims.sumOf { it.sizeBytes }
    }

    private fun evictionScore(
        entry: CacheEntry,
        nowMs: EpochMs,
    ): Double {
        // Higher score = evict sooner. Idle time dominates; each access
        // halves the effective idle time, capped so ancient hot entries go.
        val idle = entry.idleMs(nowMs).toDouble()
        val discount = 1.0 + minOf(entry.accessCount, 10) * 0.5
        val sizeBonus = 1.0 + (entry.sizeBytes.toDouble() / Bytes.MB).coerceAtMost(10.0) * 0.1
        return idle / discount * sizeBonus
    }

    public fun evictToFit(
        nowMs: EpochMs,
        protectKey: String? = null,
    ): List<String> {
        val evicted = ArrayList<String>()
        // Category caps first, then the global cap.
        for (category in CacheCategory.entries) {
            while (bytesFor(category) > policy.capFor(category)) {
                val victim = evictionCandidate(nowMs, category, protectKey) ?: break
                entries.remove(victim.key)
                evicted += victim.key
            }
        }
        while (totalBytes > policy.maxBytes) {
            val victim = evictionCandidate(nowMs, null, protectKey) ?: break
            entries.remove(victim.key)
            evicted += victim.key
        }
        return evicted
    }

    private fun evictionCandidate(
        nowMs: EpochMs,
        category: CacheCategory?,
        protectKey: String?,
    ): CacheEntry? =
        entries.values
            .filter { !it.pinned && it.key != protectKey }
            .filter { category == null || it.category == category }
            .maxByOrNull { evictionScore(it, nowMs) }

    public fun snapshot(): List<CacheEntry> = entries.values.toList()

    public fun restore(saved: List<CacheEntry>) {
        entries.clear()
        saved.forEach { entries[it.key] = it }
    }
}

/** Storage accounting shown in Settings > Storage. */
public data class StorageReport(
    public val totalDeviceBytes: Long,
    public val freeDeviceBytes: Long,
    public val appBytesByCategory: Map<CacheCategory, Long>,
    public val projectDataBytes: Long,
    public val databaseBytes: Long,
) {
    public val appTotalBytes: Long
        get() = appBytesByCategory.values.sum() + projectDataBytes + databaseBytes
    public val cacheBytes: Long get() = appBytesByCategory.values.sum()
    public val freeFraction: Double
        get() =
            if (totalDeviceBytes <= 0) {
                0.0
            } else {
                freeDeviceBytes.toDouble() / totalDeviceBytes
            }

    public val isLowStorage: Boolean
        get() = freeDeviceBytes < 1 * Bytes.GB || freeFraction < 0.05

    public fun largestCategory(): CacheCategory? = appBytesByCategory.maxByOrNull { it.value }?.key

    /** Bytes the user can reclaim by clearing caches (not project data). */
    public val reclaimableBytes: Long get() = cacheBytes
}

public enum class StorageWarning { NONE, LOW, CRITICAL }

public fun storageWarning(report: StorageReport): StorageWarning =
    when {
        report.freeDeviceBytes < 300 * Bytes.MB -> StorageWarning.CRITICAL
        report.isLowStorage -> StorageWarning.LOW
        else -> StorageWarning.NONE
    }

/**
 * Pre-flight storage check before a render/import: needs the output plus
 * working space plus headroom, and suggests what to clear when short.
 */
public data class StorageCheck(
    public val ok: Boolean,
    public val neededBytes: Long,
    public val freeBytes: Long,
    public val shortfallBytes: Long,
    public val suggestion: String?,
)

public fun checkStorageFor(
    neededOutputBytes: Long,
    report: StorageReport,
    headroomBytes: Long = 500 * Bytes.MB,
): StorageCheck {
    val needed = neededOutputBytes + headroomBytes
    val shortfall = (needed - report.freeDeviceBytes).coerceAtLeast(0)
    val suggestion =
        when {
            shortfall == 0L -> null
            report.reclaimableBytes >= shortfall ->
                "Clear ${Bytes.format(report.reclaimableBytes)} of cache to make room"
            report.reclaimableBytes > 0 ->
                "Clear cache and free ${Bytes.format(shortfall - report.reclaimableBytes)} more"
            else -> "Free ${Bytes.format(shortfall)} on the device"
        }
    return StorageCheck(
        ok = shortfall == 0L,
        neededBytes = needed,
        freeBytes = report.freeDeviceBytes,
        shortfallBytes = shortfall,
        suggestion = suggestion,
    )
}

/** Cache keys: namespaced, versioned, content-addressed where possible. */
public object CacheKeys {
    public fun thumbnail(
        assetId: AssetId,
        widthPx: Int,
    ): String = "thumb:v1:${assetId.value}:$widthPx"

    public fun proxy(assetId: AssetId): String = "proxy:v1:${assetId.value}"

    public fun waveform(assetId: AssetId): String = "wave:v1:${assetId.value}"

    public fun previewFrame(
        videoId: VideoId,
        atMs: Long,
        widthPx: Int,
    ): String = "frame:v1:${videoId.value}:$atMs:$widthPx"

    public fun networkResponse(
        url: String,
        accountId: AccountId?,
    ): String = "net:v1:${accountId?.value ?: "anon"}:${stableHashHex(url)}"

    public fun renderOutput(jobId: RenderJobId): String = "render:v1:${jobId.value}"
}
