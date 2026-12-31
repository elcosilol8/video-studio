package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.CasMiss
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome

/**
 * Tiered CAS: a fast hot tier (memory/SSD) in front of a cold tier
 * (bulk disk/object storage). Reads promote, writes go to hot and spill
 * to cold when hot is full. Identity and integrity semantics are exactly
 * the underlying stores'; tiering only changes where bytes live.
 *
 * Promotion/demotion decisions are deterministic functions of access
 * recency and size, so behavior replays in tests.
 */

data class TierPolicy(
    val hotMaxBytes: Long,
    val promoteOnRead: Boolean = true,
    val minPromoteSizeBytes: Long = 0,
    val maxPromoteSizeBytes: Long = Long.MAX_VALUE,
) {
    init {
        require(hotMaxBytes > 0)
        require(minPromoteSizeBytes >= 0 && maxPromoteSizeBytes >= minPromoteSizeBytes)
    }
}

data class TierStats(
    val hotEntries: Int,
    val hotBytes: Long,
    val coldEntries: Int,
    val coldBytes: Long,
    val promotions: Long,
    val demotions: Long,
    val hotHits: Long,
    val coldHits: Long,
    val misses: Long,
) {
    val hitRate: Double
        get() {
            val total = hotHits + coldHits + misses
            return if (total == 0L) 0.0 else (hotHits + coldHits).toDouble() / total
        }
}

class TieredCasStore(
    private val hot: CasStore,
    private val cold: CasStore,
    private val policy: TierPolicy,
) : CasStore {
    private var promotions: Long = 0
    private var demotions: Long = 0
    private var hotHits: Long = 0
    private var coldHits: Long = 0
    private var misses: Long = 0

    override fun put(
        key: CasKeyV2,
        bytes: ByteArray,
        now: LogicalTime,
        tags: Set<String>,
    ): Outcome<CasPutResult> {
        // Always write cold first: cold is the durable record. Hot is a cache.
        val coldResult = cold.put(key, bytes, now, tags)
        if (coldResult is Outcome.Err) return coldResult
        if (bytes.size <= policy.hotMaxBytes) {
            makeRoom(bytes.size.toLong(), now)
            hot.put(key, bytes, now, tags)
        }
        return coldResult
    }

    override fun get(
        key: CasKeyV2,
        now: LogicalTime,
    ): Outcome<ByteArray> {
        val hotResult = hot.get(key, now)
        if (hotResult is Outcome.Ok) {
            hotHits++
            return hotResult
        }
        val coldResult = cold.get(key, now)
        if (coldResult is Outcome.Ok) {
            coldHits++
            val bytes = coldResult.value
            if (policy.promoteOnRead &&
                bytes.size >= policy.minPromoteSizeBytes &&
                bytes.size <= policy.maxPromoteSizeBytes &&
                bytes.size <= policy.hotMaxBytes
            ) {
                val meta = cold.peekMeta(key)
                makeRoom(bytes.size.toLong(), now)
                if (hot.put(key, bytes, now, meta?.tags ?: emptySet()).isOk) promotions++
            }
            return coldResult
        }
        misses++
        return Outcome.err(CasMiss(key.shortRef()))
    }

    override fun peekMeta(key: CasKeyV2): CasEntryMeta? = hot.peekMeta(key) ?: cold.peekMeta(key)

    override fun contains(key: CasKeyV2): Boolean = hot.contains(key) || cold.contains(key)

    override fun acquire(key: CasKeyV2): Outcome<CasEntryMeta> = if (hot.contains(key)) hot.acquire(key) else cold.acquire(key)

    override fun release(key: CasKeyV2): Outcome<CasEntryMeta> =
        if (hot.peekMeta(key)?.isReferenced == true) hot.release(key) else cold.release(key)

    override fun pin(key: CasKeyV2): Outcome<CasEntryMeta> {
        // Pin in both tiers so GC in either tier respects it.
        val coldResult = cold.pin(key)
        if (hot.contains(key)) hot.pin(key)
        return coldResult
    }

    override fun unpin(key: CasKeyV2): Outcome<CasEntryMeta> {
        if (hot.contains(key) && hot.peekMeta(key)?.isPinned == true) hot.unpin(key)
        return cold.unpin(key)
    }

    override fun remove(key: CasKeyV2): Outcome<CasEntryMeta> {
        if (hot.contains(key)) hot.remove(key)
        return cold.remove(key)
    }

    override fun list(): List<CasEntryMeta> {
        val byDigest = LinkedHashMap<String, CasEntryMeta>()
        cold.list().forEach { byDigest[it.key.digest] = it }
        hot.list().forEach { byDigest[it.key.digest] = it }
        return byDigest.values.sortedBy { it.key.digest }
    }

    override fun stats(): CasStats {
        val metas = list()
        return CasStats(
            entries = metas.size,
            totalBytes = metas.sumOf { it.sizeBytes },
            byAccount =
                metas
                    .groupBy { it.key.components.account.value }
                    .mapValues { (_, v) -> v.sumOf { it.sizeBytes } }
                    .toSortedMap(),
            byDensityBucket =
                metas
                    .groupBy {
                        it.key.components.density
                            .bucket()
                    }.mapValues { (_, v) -> v.sumOf { it.sizeBytes } }
                    .toSortedMap(),
            byKind =
                metas
                    .groupBy { it.key.components.kind.code }
                    .mapValues { (_, v) -> v.sumOf { it.sizeBytes } }
                    .toSortedMap(),
            pinnedEntries = metas.count { it.isPinned },
            referencedEntries = metas.count { it.isReferenced },
        )
    }

    fun tierStats(): TierStats {
        val hotStats = hot.stats()
        val coldStats = cold.stats()
        return TierStats(
            hotEntries = hotStats.entries,
            hotBytes = hotStats.totalBytes,
            coldEntries = coldStats.entries,
            coldBytes = coldStats.totalBytes,
            promotions = promotions,
            demotions = demotions,
            hotHits = hotHits,
            coldHits = coldHits,
            misses = misses,
        )
    }

    /**
     * Evict least-recently-used unpinned/unreferenced hot entries until
     * [neededBytes] fits. Cold copies remain; demotion never loses data.
     */
    private fun makeRoom(
        neededBytes: Long,
        now: LogicalTime,
    ) {
        var hotBytes = hot.stats().totalBytes
        if (hotBytes + neededBytes <= policy.hotMaxBytes) return
        val candidates =
            hot
                .list()
                .filter { !it.isPinned && !it.isReferenced }
                .sortedWith(compareBy({ it.lastAccessAt.millis }, { it.key.digest }))
        for (candidate in candidates) {
            if (hotBytes + neededBytes <= policy.hotMaxBytes) break
            if (hot.remove(candidate.key).isOk) {
                hotBytes -= candidate.sizeBytes
                demotions++
            }
        }
    }

    fun render(): String {
        val s = tierStats()
        return "tiered cas hot=${s.hotEntries} entries/${s.hotBytes}B cold=${s.coldEntries}/${s.coldBytes}B " +
            "promotions=${s.promotions} demotions=${s.demotions} " +
            "hits hot=${s.hotHits} cold=${s.coldHits} miss=${s.misses} hitRate=${"%.3f".format(s.hitRate)}"
    }
}
