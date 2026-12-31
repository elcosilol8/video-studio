package com.rotalex.videostudio.core.engine.distributed

import com.rotalex.videostudio.core.engine.segments.CasKey
import com.rotalex.videostudio.core.engine.segments.Sha256

/**
 * Remote CAS contract (idea 75): workers upload encoded segments by key,
 * the coordinator verifies content digests before accepting completion.
 * Uploads are chunked and resumable; an object becomes visible only when
 * complete and digest-verified, so a crashed upload never poisons the CAS.
 */

/** Metadata stored beside every CAS object. */
public data class CasObjectMetadata(
    public val key: CasKey,
    public val byteSize: Long,
    public val contentDigestHex: String,
    public val uploadedBy: String,
    public val fencingToken: Long,
) {
    init {
        require(byteSize > 0L) { "byteSize must be positive" }
        require(Sha256.isDigestHex(contentDigestHex)) { "bad content digest" }
        require(uploadedBy.isNotBlank()) { "uploadedBy required" }
        require(fencingToken > 0L) { "fencingToken must be positive" }
    }
}

/** One chunk of a resumable upload. */
public data class UploadChunk(
    public val key: CasKey,
    public val offset: Long,
    public val bytes: ByteArray,
    public val totalSize: Long,
) {
    init {
        require(offset >= 0L) { "offset must not be negative" }
        require(totalSize > 0L) { "totalSize must be positive" }
        require(offset + bytes.size <= totalSize) { "chunk exceeds total size" }
    }

    /** True when this chunk ends exactly at the object end. */
    public val isFinal: Boolean get() = offset + bytes.size == totalSize

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UploadChunk) return false
        return key == other.key && offset == other.offset && totalSize == other.totalSize && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + offset.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + totalSize.hashCode()
        return result
    }
}

/** Result of a CAS put/finalize operation. */
public sealed interface CasPutResult {
    /** Object stored and verified. */
    public data class Stored(
        public val metadata: CasObjectMetadata,
    ) : CasPutResult

    /** Object already existed with identical digest: idempotent success. */
    public data class AlreadyPresent(
        public val metadata: CasObjectMetadata,
    ) : CasPutResult

    /** Digest mismatch: bytes rejected, nothing stored. */
    public data class DigestMismatch(
        public val expectedHex: String,
        public val actualHex: String,
    ) : CasPutResult

    /** A different object already occupies the key: integrity alarm. */
    public data class KeyConflict(
        public val key: CasKey,
        public val existingDigestHex: String,
        public val presentedDigestHex: String,
    ) : CasPutResult
}

/**
 * Remote CAS operations. Implementations may be HTTP/object-storage; the
 * contract is: put is idempotent for identical bytes, conflicting bytes
 * under one key are an error, get returns only verified objects.
 */
public interface RemoteCas {
    /** True when a verified object exists under [key]. */
    public fun contains(key: CasKey): Boolean

    /** Metadata for [key], null when absent. */
    public fun metadata(key: CasKey): CasObjectMetadata?

    /** Stores [bytes] under [key] after digest verification. */
    public fun put(
        key: CasKey,
        bytes: ByteArray,
        expectedDigestHex: String,
        uploadedBy: String,
        fencingToken: Long,
    ): CasPutResult

    /** Verified bytes for [key], null when absent. */
    public fun get(key: CasKey): ByteArray?

    /** Keys present from [keys], for pre-flight CAS lookup batches. */
    public fun presentKeys(keys: List<CasKey>): Set<CasKey>
}

/**
 * In-memory reference implementation: executable contract, test double,
 * and the local-cache tier of a real deployment.
 */
public class InMemoryRemoteCas : RemoteCas {
    private class Stored(
        val metadata: CasObjectMetadata,
        val bytes: ByteArray,
    )

    private val objects = mutableMapOf<CasKey, Stored>()

    override fun contains(key: CasKey): Boolean = objects.containsKey(key)

    override fun metadata(key: CasKey): CasObjectMetadata? = objects[key]?.metadata

    override fun put(
        key: CasKey,
        bytes: ByteArray,
        expectedDigestHex: String,
        uploadedBy: String,
        fencingToken: Long,
    ): CasPutResult {
        require(bytes.isNotEmpty()) { "cannot store empty object" }
        require(Sha256.isDigestHex(expectedDigestHex)) { "bad expected digest" }
        val actualHex = Sha256.hex(bytes)
        if (actualHex != expectedDigestHex.lowercase()) {
            return CasPutResult.DigestMismatch(expectedDigestHex.lowercase(), actualHex)
        }
        val existing = objects[key]
        if (existing != null) {
            return if (existing.metadata.contentDigestHex == actualHex) {
                CasPutResult.AlreadyPresent(existing.metadata)
            } else {
                CasPutResult.KeyConflict(key, existing.metadata.contentDigestHex, actualHex)
            }
        }
        val metadata = CasObjectMetadata(key, bytes.size.toLong(), actualHex, uploadedBy, fencingToken)
        objects[key] = Stored(metadata, bytes.copyOf())
        return CasPutResult.Stored(metadata)
    }

    override fun get(key: CasKey): ByteArray? = objects[key]?.bytes?.copyOf()

    override fun presentKeys(keys: List<CasKey>): Set<CasKey> = keys.filter { contains(it) }.toSet()

    /** Number of stored objects. */
    public fun size(): Int = objects.size

    /** Total stored bytes. */
    public fun totalBytes(): Long = objects.values.sumOf { it.metadata.byteSize }
}

/** Chunk planning for resumable uploads. */
public object UploadPlanner {
    /** Default chunk size: 4 MiB. */
    public const val DEFAULT_CHUNK_BYTES: Int = 4 * 1024 * 1024

    /** Splits [totalSize] into (offset, length) chunk ranges. */
    public fun chunkRanges(
        totalSize: Long,
        chunkBytes: Int = DEFAULT_CHUNK_BYTES,
    ): List<Pair<Long, Long>> {
        require(totalSize > 0L) { "totalSize must be positive" }
        require(chunkBytes > 0) { "chunkBytes must be positive" }
        val ranges = mutableListOf<Pair<Long, Long>>()
        var offset = 0L
        while (offset < totalSize) {
            val length = minOf(chunkBytes.toLong(), totalSize - offset)
            ranges.add(offset to length)
            offset += length
        }
        return ranges
    }

    /**
     * Missing ranges given already-received [received] (offset to length)
     * intervals: the resume plan after an interrupted upload.
     */
    public fun missingRanges(
        totalSize: Long,
        received: List<Pair<Long, Long>>,
    ): List<Pair<Long, Long>> {
        require(totalSize > 0L) { "totalSize must be positive" }
        val sorted = received.filter { it.second > 0L }.sortedBy { it.first }
        val missing = mutableListOf<Pair<Long, Long>>()
        var cursor = 0L
        for ((offset, length) in sorted) {
            if (offset > cursor) missing.add(cursor to minOf(offset, totalSize) - cursor)
            cursor = maxOf(cursor, offset + length)
            if (cursor >= totalSize) break
        }
        if (cursor < totalSize) missing.add(cursor to totalSize - cursor)
        return missing.filter { it.second > 0L }
    }

    /** True when [received] intervals cover [0, totalSize) completely. */
    public fun isComplete(
        totalSize: Long,
        received: List<Pair<Long, Long>>,
    ): Boolean = missingRanges(totalSize, received).isEmpty()
}
