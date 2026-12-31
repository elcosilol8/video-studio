package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.CasCorrupt
import com.rotalex.videostudio.core.engine.engine2.core.CasMiss
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.core.UnknownEntity

/**
 * Content-addressed store keyed by [CasKeyV2].
 *
 * The store is identity-aware: bytes are stored under the full v2 identity
 * (account + density included), and integrity is verified against the
 * content digest recorded at put time. A hit therefore proves both "these
 * are the bytes" and "these bytes belong to this account/density identity".
 *
 * Reference counting, pins and leases are explicit so the garbage collector
 * can prove reachability instead of guessing from timestamps.
 */

data class CasEntryMeta(
    val key: CasKeyV2,
    val contentDigest: String,
    val sizeBytes: Long,
    val createdAt: LogicalTime,
    val lastAccessAt: LogicalTime,
    val accessCount: Long,
    val refCount: Int,
    val pinCount: Int,
    val tags: Set<String>,
) {
    val isPinned: Boolean get() = pinCount > 0
    val isReferenced: Boolean get() = refCount > 0

    fun ageMillis(now: LogicalTime): Long = now - createdAt

    fun idleMillis(now: LogicalTime): Long = now - lastAccessAt
}

data class CasPutResult(
    val meta: CasEntryMeta,
    val deduplicated: Boolean,
)

data class CasStats(
    val entries: Int,
    val totalBytes: Long,
    val byAccount: Map<String, Long>,
    val byDensityBucket: Map<String, Long>,
    val byKind: Map<String, Long>,
    val pinnedEntries: Int,
    val referencedEntries: Int,
)

interface CasStore {
    fun put(
        key: CasKeyV2,
        bytes: ByteArray,
        now: LogicalTime,
        tags: Set<String> = emptySet(),
    ): Outcome<CasPutResult>

    fun get(
        key: CasKeyV2,
        now: LogicalTime,
    ): Outcome<ByteArray>

    fun peekMeta(key: CasKeyV2): CasEntryMeta?

    fun contains(key: CasKeyV2): Boolean

    fun acquire(key: CasKeyV2): Outcome<CasEntryMeta>

    fun release(key: CasKeyV2): Outcome<CasEntryMeta>

    fun pin(key: CasKeyV2): Outcome<CasEntryMeta>

    fun unpin(key: CasKeyV2): Outcome<CasEntryMeta>

    fun remove(key: CasKeyV2): Outcome<CasEntryMeta>

    fun list(): List<CasEntryMeta>

    fun stats(): CasStats
}

/**
 * In-memory store. Also serves as the reference implementation whose
 * semantics the file store mirrors, and as the fake in higher-level tests.
 * Single-threaded by contract: the scheduler serializes store access, which
 * keeps behavior deterministic.
 */
class InMemoryCasStore(
    private val maxBytes: Long = Long.MAX_VALUE,
) : CasStore {
    private class Slot(
        var meta: CasEntryMeta,
        val bytes: ByteArray,
    )

    private val slots = LinkedHashMap<String, Slot>()

    override fun put(
        key: CasKeyV2,
        bytes: ByteArray,
        now: LogicalTime,
        tags: Set<String>,
    ): Outcome<CasPutResult> {
        val digest = Hashing.sha256Hex(bytes)
        val existing = slots[key.digest]
        if (existing != null) {
            if (existing.meta.contentDigest != digest) {
                // Same identity, different bytes: a producer is non-deterministic.
                // Refuse to overwrite; this is exactly the bug class CAS exists to catch.
                return Outcome.err(CasCorrupt(key.shortRef(), existing.meta.contentDigest, digest))
            }
            existing.meta =
                existing.meta.copy(
                    lastAccessAt = now,
                    accessCount = existing.meta.accessCount + 1,
                    tags = existing.meta.tags + tags,
                )
            return Outcome.ok(CasPutResult(existing.meta, deduplicated = true))
        }
        val projected = totalBytes() + bytes.size
        if (projected > maxBytes) {
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.CapacityExceeded(
                    "cas_bytes",
                    projected,
                    maxBytes,
                ),
            )
        }
        val meta =
            CasEntryMeta(
                key = key,
                contentDigest = digest,
                sizeBytes = bytes.size.toLong(),
                createdAt = now,
                lastAccessAt = now,
                accessCount = 0,
                refCount = 0,
                pinCount = 0,
                tags = tags,
            )
        slots[key.digest] = Slot(meta, bytes.copyOf())
        return Outcome.ok(CasPutResult(meta, deduplicated = false))
    }

    override fun get(
        key: CasKeyV2,
        now: LogicalTime,
    ): Outcome<ByteArray> {
        val slot = slots[key.digest] ?: return Outcome.err(CasMiss(key.shortRef()))
        val actual = Hashing.sha256Hex(slot.bytes)
        if (actual != slot.meta.contentDigest) {
            return Outcome.err(CasCorrupt(key.shortRef(), slot.meta.contentDigest, actual))
        }
        slot.meta = slot.meta.copy(lastAccessAt = now, accessCount = slot.meta.accessCount + 1)
        return Outcome.ok(slot.bytes.copyOf())
    }

    override fun peekMeta(key: CasKeyV2): CasEntryMeta? = slots[key.digest]?.meta

    override fun contains(key: CasKeyV2): Boolean = slots.containsKey(key.digest)

    override fun acquire(key: CasKeyV2): Outcome<CasEntryMeta> =
        mutate(key) {
            it.copy(refCount = it.refCount + 1)
        }

    override fun release(key: CasKeyV2): Outcome<CasEntryMeta> {
        val slot = slots[key.digest] ?: return Outcome.err(UnknownEntity("cas_entry", key.shortRef()))
        if (slot.meta.refCount <= 0) {
            return Outcome.err(StateConflict(key.shortRef(), "refCount>0", "refCount=0"))
        }
        slot.meta = slot.meta.copy(refCount = slot.meta.refCount - 1)
        return Outcome.ok(slot.meta)
    }

    override fun pin(key: CasKeyV2): Outcome<CasEntryMeta> =
        mutate(key) {
            it.copy(pinCount = it.pinCount + 1)
        }

    override fun unpin(key: CasKeyV2): Outcome<CasEntryMeta> {
        val slot = slots[key.digest] ?: return Outcome.err(UnknownEntity("cas_entry", key.shortRef()))
        if (slot.meta.pinCount <= 0) {
            return Outcome.err(StateConflict(key.shortRef(), "pinCount>0", "pinCount=0"))
        }
        slot.meta = slot.meta.copy(pinCount = slot.meta.pinCount - 1)
        return Outcome.ok(slot.meta)
    }

    override fun remove(key: CasKeyV2): Outcome<CasEntryMeta> {
        val slot = slots[key.digest] ?: return Outcome.err(UnknownEntity("cas_entry", key.shortRef()))
        if (slot.meta.isPinned) {
            return Outcome.err(StateConflict(key.shortRef(), "unpinned", "pinned x${slot.meta.pinCount}"))
        }
        if (slot.meta.isReferenced) {
            return Outcome.err(StateConflict(key.shortRef(), "unreferenced", "refCount=${slot.meta.refCount}"))
        }
        slots.remove(key.digest)
        return Outcome.ok(slot.meta)
    }

    override fun list(): List<CasEntryMeta> = slots.values.map { it.meta }.sortedBy { it.key.digest }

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

    fun totalBytes(): Long = slots.values.sumOf { it.meta.sizeBytes }

    /** Test/diagnostic hook: simulate bit-rot so integrity paths are exercised. */
    fun corruptForTest(key: CasKeyV2) {
        val slot = slots[key.digest] ?: return
        if (slot.bytes.isNotEmpty()) slot.bytes[0] = (slot.bytes[0].toInt() xor 0xFF).toByte()
    }

    private fun mutate(
        key: CasKeyV2,
        change: (CasEntryMeta) -> CasEntryMeta,
    ): Outcome<CasEntryMeta> {
        val slot = slots[key.digest] ?: return Outcome.err(UnknownEntity("cas_entry", key.shortRef()))
        slot.meta = change(slot.meta)
        return Outcome.ok(slot.meta)
    }
}

/**
 * Secondary index over entry metadata: by account, project, kind, density
 * and tag. Rebuilt from a snapshot; queries are deterministic (sorted by
 * digest) so reports and GC plans are reproducible.
 */
class CasIndex(
    metas: List<CasEntryMeta>,
) {
    private val all: List<CasEntryMeta> = metas.sortedBy { it.key.digest }
    private val byAccount: Map<String, List<CasEntryMeta>> = all.groupBy { it.key.components.account.value }
    private val byProject: Map<String, List<CasEntryMeta>> =
        all.groupBy { it.key.components.account.value + "/" + it.key.components.project.value }
    private val byKind: Map<String, List<CasEntryMeta>> = all.groupBy { it.key.components.kind.code }
    private val byDensity: Map<String, List<CasEntryMeta>> =
        all.groupBy {
            it.key.components.density
                .bucket()
        }
    private val byTag: Map<String, List<CasEntryMeta>> =
        buildMap {
            for (meta in all) {
                for (tag in meta.tags) {
                    val list = (this[tag] as? MutableList) ?: mutableListOf<CasEntryMeta>().also { this[tag] = it }
                    list += meta
                }
            }
        }

    fun forAccount(account: AccountId): List<CasEntryMeta> = byAccount[account.value] ?: emptyList()

    fun forProject(
        account: AccountId,
        project: ProjectId,
    ): List<CasEntryMeta> = byProject[account.value + "/" + project.value] ?: emptyList()

    fun forKind(kind: ChunkKind): List<CasEntryMeta> = byKind[kind.code] ?: emptyList()

    fun forDensity(density: Density): List<CasEntryMeta> = byDensity[density.bucket()] ?: emptyList()

    fun forTag(tag: String): List<CasEntryMeta> = byTag[tag] ?: emptyList()

    data class Query(
        val account: AccountId? = null,
        val project: ProjectId? = null,
        val kind: ChunkKind? = null,
        val density: Density? = null,
        val tag: String? = null,
        val minSizeBytes: Long? = null,
        val maxSizeBytes: Long? = null,
        val createdBefore: LogicalTime? = null,
        val idleAtLeastMillis: Long? = null,
        val now: LogicalTime = LogicalTime.ZERO,
    )

    fun query(q: Query): List<CasEntryMeta> =
        all.filter { meta ->
            val c = meta.key.components
            (q.account == null || c.account == q.account) &&
                (q.project == null || c.project == q.project) &&
                (q.kind == null || c.kind == q.kind) &&
                (q.density == null || c.density == q.density) &&
                (q.tag == null || q.tag in meta.tags) &&
                (q.minSizeBytes == null || meta.sizeBytes >= q.minSizeBytes) &&
                (q.maxSizeBytes == null || meta.sizeBytes <= q.maxSizeBytes) &&
                (q.createdBefore == null || meta.createdAt < q.createdBefore) &&
                (q.idleAtLeastMillis == null || meta.idleMillis(q.now) >= q.idleAtLeastMillis)
        }

    /** Entries whose frame ranges overlap [start,end) for one project/kind. */
    fun overlappingFrames(
        account: AccountId,
        project: ProjectId,
        kind: ChunkKind,
        start: Long,
        endExclusive: Long,
    ): List<CasEntryMeta> =
        forProject(account, project)
            .filter {
                it.key.components.kind == kind &&
                    it.key.components.frameStart < endExclusive &&
                    start < it.key.components.frameEndExclusive
            }.sortedWith(compareBy({ it.key.components.frameStart }, { it.key.digest }))

    /**
     * Coverage check: which frame intervals of [start,end) are already
     * rendered for this identity template. Used by the scheduler to skip
     * work that the CAS already proves done.
     */
    fun frameCoverage(
        template: CasKeyComponents,
        start: Long,
        endExclusive: Long,
    ): Coverage {
        val relevant =
            forProject(template.account, template.project).filter {
                val c = it.key.components
                c.kind == template.kind &&
                    c.density == template.density &&
                    c.canvas == template.canvas &&
                    c.frameRate == template.frameRate &&
                    c.colorSpace == template.colorSpace &&
                    c.alpha == template.alpha &&
                    c.presetId == template.presetId &&
                    c.presetVersion == template.presetVersion &&
                    c.paramsDigest == template.paramsDigest &&
                    c.assetsDigest == template.assetsDigest &&
                    c.engineVersion == template.engineVersion &&
                    c.encoderProfile == template.encoderProfile
            }
        val covered =
            com.rotalex.videostudio.core.engine.engine2.core.FrameRange.coalesce(
                relevant.mapNotNull {
                    com.rotalex.videostudio.core.engine.engine2.core
                        .FrameRange(
                            it.key.components.frameStart,
                            it.key.components.frameEndExclusive,
                        ).intersect(
                            com.rotalex.videostudio.core.engine.engine2.core
                                .FrameRange(start, endExclusive),
                        )
                },
            )
        val missing = mutableListOf<com.rotalex.videostudio.core.engine.engine2.core.FrameRange>()
        var cursor = start
        for (range in covered) {
            if (range.start > cursor) {
                missing +=
                    com.rotalex.videostudio.core.engine.engine2.core
                        .FrameRange(cursor, range.start)
            }
            cursor = maxOf(cursor, range.endExclusive)
        }
        if (cursor < endExclusive) {
            missing +=
                com.rotalex.videostudio.core.engine.engine2.core
                    .FrameRange(cursor, endExclusive)
        }
        return Coverage(covered, missing)
    }

    data class Coverage(
        val covered: List<com.rotalex.videostudio.core.engine.engine2.core.FrameRange>,
        val missing: List<com.rotalex.videostudio.core.engine.engine2.core.FrameRange>,
    ) {
        val coveredFrames: Long get() = covered.sumOf { it.length }
        val missingFrames: Long get() = missing.sumOf { it.length }
        val isComplete: Boolean get() = missing.isEmpty()
    }
}
