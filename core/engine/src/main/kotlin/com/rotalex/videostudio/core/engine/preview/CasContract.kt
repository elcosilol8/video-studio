package com.rotalex.videostudio.core.engine.preview

/**
 * Content address of a stored blob: a 128-bit digest rendered as hex.
 * Identical bytes always map to the same address, which is the whole point
 * of the CAS layer under the preview cache: exact stills survive process
 * restarts and are shared between compositions that render identically.
 */
public data class ContentAddress(
    val hex: String,
) {
    init {
        require(hex.length == 32 && hex.all { it in '0'..'9' || it in 'a'..'f' }) {
            "content address must be 32 lowercase hex chars"
        }
    }

    /** Two-char shard prefix for directory fan-out. */
    public val shard: String get() = hex.substring(0, 2)

    /** Relative storage path `shard/rest`. */
    public fun relativePath(): String = "$shard/${hex.substring(2)}"

    public companion object {
        /** Computes the address of [bytes]. */
        public fun of(bytes: ByteArray): ContentAddress {
            val a = fnv(bytes, -3750763034362895579L, 1099511628211L)
            val b = fnv(bytes, -3750763034362895579L xor bytes.size.toLong(), 14029467366897019727uL.toLong())
            return ContentAddress(toHex(a) + toHex(b))
        }

        /** Address of a frame's pixels plus its geometry/quality header. */
        public fun ofFrame(frame: PreviewFrame): ContentAddress {
            val header =
                "${frame.size.width}x${frame.size.height}:${frame.quality.name}:"
                    .encodeToByteArray()
            val all = ByteArray(header.size + frame.pixels.size)
            header.copyInto(all)
            frame.pixels.copyInto(all, header.size)
            return of(all)
        }

        /** Parses a hex address, or null when malformed. */
        public fun parse(text: String): ContentAddress? =
            try {
                ContentAddress(text.lowercase())
            } catch (_: IllegalArgumentException) {
                null
            }

        private fun fnv(
            bytes: ByteArray,
            seed: Long,
            prime: Long,
        ): Long {
            var h = seed
            for (byte in bytes) {
                h = (h xor (byte.toLong() and 0xFFL)) * prime
                h = h xor (h ushr 29)
            }
            return h
        }

        private fun toHex(value: Long): String {
            val digits = "0123456789abcdef"
            val out = CharArray(16)
            var v = value
            for (i in 15 downTo 0) {
                out[i] = digits[(v and 0xFL).toInt()]
                v = v ushr 4
            }
            return out.concatToString()
        }
    }
}

/** Metadata stored beside a CAS blob. */
public data class CasEntryMeta(
    val address: ContentAddress,
    val byteSize: Long,
    val storedAtNanos: Long,
    val lastAccessNanos: Long,
    val referenceCount: Int,
)

/**
 * Contract for the content-addressed store backing exact stills.
 *
 * Implementations may be in-memory (tests), on disk, or remote; the preview
 * layer only relies on these semantics:
 * - [put] is idempotent: storing the same bytes twice yields one entry.
 * - [get] verifies integrity and returns null (never corrupt bytes) when
 *   the stored blob does not hash to its address.
 * - Entries with a positive reference count are never evicted by [gc].
 */
public interface CasStore {
    /** Stores [bytes], returning their address. Idempotent. */
    public fun put(
        bytes: ByteArray,
        nowNanos: Long,
    ): ContentAddress

    /** Returns a copy of the blob at [address], or null when absent/corrupt. */
    public fun get(
        address: ContentAddress,
        nowNanos: Long,
    ): ByteArray?

    /** True when a blob exists at [address] (without reading it). */
    public fun contains(address: ContentAddress): Boolean

    /** Metadata for [address], or null. */
    public fun meta(address: ContentAddress): CasEntryMeta?

    /** Increments the reference count; false when absent. */
    public fun retain(address: ContentAddress): Boolean

    /** Decrements the reference count (floor 0); false when absent. */
    public fun release(address: ContentAddress): Boolean

    /**
     * Evicts unreferenced entries, oldest-access first, until at most
     * [maxBytes] remain. Returns bytes freed.
     */
    public fun gc(maxBytes: Long): Long

    /** Total bytes stored. */
    public fun totalBytes(): Long

    /** Number of entries stored. */
    public fun entryCount(): Int
}

/**
 * In-memory [CasStore] with integrity verification and LRU garbage
 * collection. Also serves as the reference implementation of the contract:
 * the disk implementation must match its observable behavior.
 */
public class InMemoryCasStore : CasStore {
    private class Entry(
        val bytes: ByteArray,
        val storedAtNanos: Long,
        var lastAccessNanos: Long,
        var refs: Int,
    )

    private val entries = HashMap<ContentAddress, Entry>()
    private var total: Long = 0L

    /** Blobs rejected by integrity verification on read. */
    public var corruptReads: Long = 0L
        private set

    /** Duplicate puts absorbed by idempotency. */
    public var duplicatePuts: Long = 0L
        private set

    override fun put(
        bytes: ByteArray,
        nowNanos: Long,
    ): ContentAddress {
        val address = ContentAddress.of(bytes)
        val existing = entries[address]
        if (existing != null) {
            duplicatePuts++
            existing.lastAccessNanos = nowNanos
            return address
        }
        entries[address] = Entry(bytes.copyOf(), nowNanos, nowNanos, 0)
        total += bytes.size.toLong()
        return address
    }

    override fun get(
        address: ContentAddress,
        nowNanos: Long,
    ): ByteArray? {
        val entry = entries[address] ?: return null
        if (ContentAddress.of(entry.bytes) != address) {
            corruptReads++
            entries.remove(address)
            total -= entry.bytes.size.toLong()
            return null
        }
        entry.lastAccessNanos = nowNanos
        return entry.bytes.copyOf()
    }

    override fun contains(address: ContentAddress): Boolean = entries.containsKey(address)

    override fun meta(address: ContentAddress): CasEntryMeta? {
        val entry = entries[address] ?: return null
        return CasEntryMeta(
            address = address,
            byteSize = entry.bytes.size.toLong(),
            storedAtNanos = entry.storedAtNanos,
            lastAccessNanos = entry.lastAccessNanos,
            referenceCount = entry.refs,
        )
    }

    override fun retain(address: ContentAddress): Boolean {
        val entry = entries[address] ?: return false
        entry.refs++
        return true
    }

    override fun release(address: ContentAddress): Boolean {
        val entry = entries[address] ?: return false
        if (entry.refs > 0) entry.refs--
        return true
    }

    override fun gc(maxBytes: Long): Long {
        require(maxBytes >= 0L) { "maxBytes must be >= 0" }
        if (total <= maxBytes) return 0L
        val candidates =
            entries.entries
                .filter { it.value.refs == 0 }
                .sortedBy { it.value.lastAccessNanos }
        var freed = 0L
        for ((address, entry) in candidates) {
            if (total <= maxBytes) break
            entries.remove(address)
            total -= entry.bytes.size.toLong()
            freed += entry.bytes.size.toLong()
        }
        return freed
    }

    override fun totalBytes(): Long = total

    override fun entryCount(): Int = entries.size

    /** All addresses, sorted for deterministic diagnostics. */
    public fun addresses(): List<ContentAddress> = entries.keys.sortedBy { it.hex }

    /** Test hook: corrupts a stored blob in place to exercise verification. */
    public fun corruptForTest(address: ContentAddress): Boolean {
        val entry = entries[address] ?: return false
        if (entry.bytes.isEmpty()) return false
        entry.bytes[0] = (entry.bytes[0].toInt() xor 0xFF).toByte()
        return true
    }
}

/**
 * Index from [FrameKey] to the CAS address of its exact still, so a still
 * rendered once can be reloaded after restart without re-rendering. Only
 * full-quality frames are indexed; proxies are cheap and ephemeral.
 */
public class StillIndex(
    private val store: CasStore,
) {
    private val index = HashMap<FrameKey, ContentAddress>()

    /** Number of indexed stills. */
    public val size: Int get() = index.size

    /**
     * Stores [frame] in the CAS and indexes it. Returns the address, or
     * null when [frame] is not an exact still (proxies are refused).
     */
    public fun storeStill(
        frame: PreviewFrame,
        nowNanos: Long,
    ): ContentAddress? {
        if (!frame.isExactStill) return null
        val address = store.put(frame.pixels, nowNanos)
        val previous = index.put(frame.key, address)
        if (previous != null && previous != address) store.release(previous)
        store.retain(address)
        return address
    }

    /** Address indexed for [key], or null. */
    public fun addressFor(key: FrameKey): ContentAddress? = index[key]

    /**
     * Loads the exact still for [key] at [fullSize], or null when not
     * indexed, evicted, or corrupt. The returned frame is always FULL.
     */
    public fun loadStill(
        key: FrameKey,
        fullSize: FrameSize,
        nowNanos: Long,
    ): PreviewFrame? {
        val address = index[key] ?: return null
        val bytes =
            store.get(address, nowNanos) ?: run {
                index.remove(key)
                return null
            }
        if (bytes.size.toLong() != fullSize.rgbaBytes) return null
        return PreviewFrame(key, PreviewQuality.FULL, fullSize, bytes, nowNanos, 0L)
    }

    /** Removes the index entry for [key], releasing its CAS reference. */
    public fun forget(key: FrameKey): Boolean {
        val address = index.remove(key) ?: return false
        store.release(address)
        return true
    }

    /** Drops index entries for other revisions of [compositionId]. */
    public fun invalidateRevision(
        compositionId: String,
        currentRevision: Long,
    ): Int {
        val stale =
            index.keys.filter {
                it.compositionId == compositionId && it.revision != currentRevision
            }
        for (key in stale) forget(key)
        return stale.size
    }

    /** Serializes the index as `canonicalKey=hex` lines, sorted. */
    public fun serialize(): String =
        index.entries
            .sortedBy { it.key.canonical() }
            .joinToString("\n") { "${it.key.canonical()}=${it.value.hex}" }

    /** Restores entries from [serialize] output; returns restored count. */
    public fun deserialize(text: String): Int {
        var restored = 0
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val eq = line.lastIndexOf('=')
            if (eq <= 0) continue
            val key = FrameKey.parse(line.substring(0, eq)) ?: continue
            val address = ContentAddress.parse(line.substring(eq + 1)) ?: continue
            index[key] = address
            store.retain(address)
            restored++
        }
        return restored
    }
}
