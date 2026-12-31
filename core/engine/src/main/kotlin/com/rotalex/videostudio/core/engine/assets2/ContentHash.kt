package com.rotalex.videostudio.core.engine.assets2

import java.security.MessageDigest
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Content hashing, chunked (Merkle) hashing, deduplication bookkeeping and
 * perceptual near-duplicate detection.
 *
 * SHA-256 comes from `java.security.MessageDigest` (JDK standard library);
 * no external crypto dependency is needed or wanted for a content address.
 */
object Hashing {
    fun sha256(bytes: ByteArray): ContentHash = ContentHash.fromBytes(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256Hex(bytes: ByteArray): String = sha256(bytes).hex

    /** Streaming hash over chunks, without materializing the whole file. */
    fun sha256(chunks: Iterable<ByteArray>): ContentHash {
        val digest = MessageDigest.getInstance("SHA-256")
        for (chunk in chunks) digest.update(chunk)
        return ContentHash.fromBytes(digest.digest())
    }

    fun sha256OfText(text: String): ContentHash = sha256(text.toByteArray(Charsets.UTF_8))

    /**
     * Constant-time comparison of two hashes, for integrity checks where a
     * timing side channel would matter.
     */
    fun hashesEqual(
        a: ContentHash,
        b: ContentHash,
    ): Boolean = MessageDigest.isEqual(a.toBytes(), b.toBytes())

    /** Verifies [bytes] against an expected hash. */
    fun verify(
        bytes: ByteArray,
        expected: ContentHash,
    ): Boolean = hashesEqual(sha256(bytes), expected)

    /** Short deterministic fingerprint of a string list (order matters). */
    fun fingerprint(parts: List<String>): String = sha256OfText(parts.joinToString("\u0000")).short(16)

    /** Order-independent fingerprint (sorted parts). */
    fun fingerprintUnordered(parts: Collection<String>): String = fingerprint(parts.sorted())
}

/** One fixed-size chunk of a chunked file. */
data class ChunkRef(
    val index: Int,
    val offset: Long,
    val sizeBytes: Int,
    val hash: ContentHash,
)

/**
 * Chunked representation of a file: fixed-size chunks plus a Merkle root.
 * Enables resumable upload verification and delta sync between versions.
 */
data class ChunkManifest(
    val totalBytes: Long,
    val chunkSize: Int,
    val chunks: List<ChunkRef>,
    val merkleRoot: ContentHash,
    val wholeHash: ContentHash,
) {
    val chunkCount: Int get() = chunks.size

    fun chunk(index: Int): ChunkRef? = chunks.getOrNull(index)

    /** Indexes whose hash differs from [other] (delta sync upload set). */
    fun changedChunks(other: ChunkManifest): List<Int> {
        val max = maxOf(chunks.size, other.chunks.size)
        val changed = ArrayList<Int>()
        for (i in 0 until max) {
            val a = chunks.getOrNull(i)?.hash
            val b = other.chunks.getOrNull(i)?.hash
            if (a != b) changed.add(i)
        }
        return changed
    }

    /** Bytes that would need uploading to turn [other] into this version. */
    fun deltaBytesFrom(other: ChunkManifest): Long = changedChunks(other).sumOf { chunks.getOrNull(it)?.sizeBytes?.toLong() ?: 0L }

    /** Fraction of chunks shared with [other], 0..1. */
    fun similarityTo(other: ChunkManifest): Double {
        if (chunks.isEmpty() && other.chunks.isEmpty()) return 1.0
        val max = maxOf(chunks.size, other.chunks.size)
        if (max == 0) return 1.0
        val shared =
            (0 until max).count {
                chunks.getOrNull(it)?.hash == other.chunks.getOrNull(it)?.hash &&
                    chunks.getOrNull(it) != null
            }
        return shared.toDouble() / max
    }

    fun toJson(): Map<String, Any?> =
        linkedMapOf(
            "totalBytes" to totalBytes,
            "chunkSize" to chunkSize,
            "merkleRoot" to merkleRoot.hex,
            "wholeHash" to wholeHash.hex,
            "chunks" to
                chunks.map {
                    linkedMapOf<String, Any?>(
                        "index" to it.index,
                        "offset" to it.offset,
                        "sizeBytes" to it.sizeBytes,
                        "hash" to it.hash.hex,
                    )
                },
        )

    companion object {
        fun fromJson(json: Map<String, Any?>): AssetResult<ChunkManifest> {
            val totalBytes =
                json.jsonLong("totalBytes")
                    ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "totalBytes missing")
            val chunkSize =
                json.jsonLong("chunkSize")?.toInt()
                    ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "chunkSize missing")
            val root =
                json.jsonString("merkleRoot")?.takeIf { ContentHash.isValid(it) }
                    ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "merkleRoot invalid")
            val whole =
                json.jsonString("wholeHash")?.takeIf { ContentHash.isValid(it) }
                    ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "wholeHash invalid")
            val chunks = ArrayList<ChunkRef>()
            for (chunkJson in json.jsonObjectList("chunks")) {
                val hash =
                    chunkJson.jsonString("hash")?.takeIf { ContentHash.isValid(it) }
                        ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "chunk hash invalid")
                chunks.add(
                    ChunkRef(
                        index = chunkJson.jsonLong("index")?.toInt() ?: chunks.size,
                        offset = chunkJson.jsonLong("offset") ?: 0L,
                        sizeBytes = chunkJson.jsonLong("sizeBytes")?.toInt() ?: 0,
                        hash = ContentHash(hash),
                    ),
                )
            }
            return AssetResult.ok(
                ChunkManifest(
                    totalBytes,
                    chunkSize,
                    chunks.sortedBy { it.index },
                    ContentHash(root),
                    ContentHash(whole),
                ),
            )
        }
    }
}

object Chunking {
    const val DEFAULT_CHUNK_SIZE: Int = 4 * 1024 * 1024
    const val MIN_CHUNK_SIZE: Int = 64 * 1024
    const val MAX_CHUNK_SIZE: Int = 64 * 1024 * 1024

    /** Picks a chunk size so the manifest stays near [targetChunks] entries. */
    fun chunkSizeFor(
        totalBytes: Long,
        targetChunks: Int = 1024,
    ): Int {
        if (totalBytes <= 0) return MIN_CHUNK_SIZE
        var size = MIN_CHUNK_SIZE
        while (size < MAX_CHUNK_SIZE && totalBytes / size > targetChunks) size *= 2
        return size
    }

    fun manifest(
        bytes: ByteArray,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
    ): ChunkManifest {
        require(chunkSize > 0) { "chunk size must be positive" }
        val chunks = ArrayList<ChunkRef>()
        var offset = 0
        var index = 0
        while (offset < bytes.size) {
            val end = minOf(bytes.size, offset + chunkSize)
            val slice = bytes.copyOfRange(offset, end)
            chunks.add(ChunkRef(index, offset.toLong(), slice.size, Hashing.sha256(slice)))
            offset = end
            index++
        }
        if (bytes.isEmpty()) {
            chunks.add(ChunkRef(0, 0, 0, Hashing.sha256(ByteArray(0))))
        }
        return ChunkManifest(
            totalBytes = bytes.size.toLong(),
            chunkSize = chunkSize,
            chunks = chunks,
            merkleRoot = merkleRoot(chunks.map { it.hash }),
            wholeHash = Hashing.sha256(bytes),
        )
    }

    /** Merkle root over leaf hashes; odd nodes are promoted unchanged. */
    fun merkleRoot(leaves: List<ContentHash>): ContentHash {
        if (leaves.isEmpty()) return Hashing.sha256(ByteArray(0))
        var level = leaves
        while (level.size > 1) {
            val next = ArrayList<ContentHash>((level.size + 1) / 2)
            var i = 0
            while (i < level.size) {
                if (i + 1 < level.size) {
                    val combined = level[i].toBytes() + level[i + 1].toBytes()
                    next.add(Hashing.sha256(combined))
                } else {
                    next.add(level[i])
                }
                i += 2
            }
            level = next
        }
        return level.first()
    }

    /** Inclusion proof: sibling hashes from leaf to root. */
    fun merkleProof(
        leaves: List<ContentHash>,
        leafIndex: Int,
    ): List<ContentHash> {
        require(leafIndex in leaves.indices) { "leaf index out of range" }
        val proof = ArrayList<ContentHash>()
        var level = leaves
        var index = leafIndex
        while (level.size > 1) {
            val sibling = if (index % 2 == 0) index + 1 else index - 1
            if (sibling in level.indices) proof.add(level[sibling])
            val next = ArrayList<ContentHash>((level.size + 1) / 2)
            var i = 0
            while (i < level.size) {
                if (i + 1 < level.size) {
                    next.add(Hashing.sha256(level[i].toBytes() + level[i + 1].toBytes()))
                } else {
                    next.add(level[i])
                }
                i += 2
            }
            index /= 2
            level = next
        }
        return proof
    }

    /** Verifies an inclusion proof produced by [merkleProof]. */
    fun verifyMerkleProof(
        leaf: ContentHash,
        leafIndex: Int,
        proof: List<ContentHash>,
        root: ContentHash,
        leafCount: Int,
    ): Boolean {
        var current = leaf
        var index = leafIndex
        var levelSize = leafCount
        var proofIndex = 0
        while (levelSize > 1) {
            val hasSibling = if (index % 2 == 0) index + 1 < levelSize else true
            if (hasSibling) {
                if (proofIndex >= proof.size) return false
                val sibling = proof[proofIndex++]
                current =
                    if (index % 2 == 0) {
                        Hashing.sha256(current.toBytes() + sibling.toBytes())
                    } else {
                        Hashing.sha256(sibling.toBytes() + current.toBytes())
                    }
            }
            index /= 2
            levelSize = (levelSize + 1) / 2
        }
        return proofIndex == proof.size && Hashing.hashesEqual(current, root)
    }

    /**
     * Content-defined chunk boundaries via a gear rolling hash. Inserting
     * bytes only disturbs nearby chunks, unlike fixed-size chunking.
     */
    fun contentDefinedBoundaries(
        bytes: ByteArray,
        minSize: Int = 16 * 1024,
        maxSize: Int = 256 * 1024,
        maskBits: Int = 16,
    ): List<Int> {
        require(minSize > 0 && maxSize >= minSize) { "invalid chunk bounds" }
        val gear = gearTable()
        val mask = (1L shl maskBits) - 1
        val boundaries = ArrayList<Int>()
        var hash = 0L
        var chunkStart = 0
        for (i in bytes.indices) {
            hash = (hash shl 1) + gear[bytes[i].toInt() and 0xFF]
            val length = i - chunkStart + 1
            if (length >= maxSize || (length >= minSize && (hash and mask) == 0L)) {
                boundaries.add(i + 1)
                chunkStart = i + 1
                hash = 0L
            }
        }
        if (chunkStart < bytes.size) boundaries.add(bytes.size)
        return boundaries
    }

    private fun gearTable(): LongArray {
        // Deterministic table from SplitMix64 with a fixed seed.
        val random = SeededRandom(0x9E3779B97F4A7C15uL.toLong())
        return LongArray(256) { random.nextLong() }
    }
}

/** One group of catalog entries that share identical content. */
data class DuplicateGroup(
    val hash: ContentHash,
    val assetIds: List<AssetId>,
    val sizeBytesEach: Long,
) {
    val wastedBytes: Long get() = sizeBytesEach * (assetIds.size - 1)
    val totalBytes: Long get() = sizeBytesEach * assetIds.size
}

/**
 * Reference-counted index from content hash to catalog entries. The first
 * registered entry is canonical; storage is reclaimed only when the last
 * reference disappears.
 */
class DedupIndex {
    private val byHash = LinkedHashMap<ContentHash, LinkedHashSet<AssetId>>()
    private val sizeByHash = HashMap<ContentHash, Long>()
    private val hashByAsset = HashMap<AssetId, ContentHash>()

    /** Registers an asset; returns true when the content is new. */
    fun register(
        assetId: AssetId,
        hash: ContentHash,
        sizeBytes: Long,
    ): Boolean {
        val previous = hashByAsset[assetId]
        if (previous != null && previous != hash) unregister(assetId)
        val set = byHash.getOrPut(hash) { LinkedHashSet() }
        val isNewContent = set.isEmpty()
        set.add(assetId)
        sizeByHash[hash] = sizeBytes
        hashByAsset[assetId] = hash
        return isNewContent
    }

    /** Removes an asset; returns true when its content became unreferenced. */
    fun unregister(assetId: AssetId): Boolean {
        val hash = hashByAsset.remove(assetId) ?: return false
        val set = byHash[hash] ?: return false
        set.remove(assetId)
        if (set.isEmpty()) {
            byHash.remove(hash)
            sizeByHash.remove(hash)
            return true
        }
        return false
    }

    fun canonicalOf(hash: ContentHash): AssetId? = byHash[hash]?.firstOrNull()

    fun referencesOf(hash: ContentHash): List<AssetId> = byHash[hash]?.toList() ?: emptyList()

    fun referenceCount(hash: ContentHash): Int = byHash[hash]?.size ?: 0

    fun hashOf(assetId: AssetId): ContentHash? = hashByAsset[assetId]

    fun isDuplicate(assetId: AssetId): Boolean {
        val hash = hashByAsset[assetId] ?: return false
        return canonicalOf(hash) != assetId
    }

    val uniqueContents: Int get() = byHash.size
    val totalReferences: Int get() = hashByAsset.size

    /** Bytes actually stored once deduplication is applied. */
    fun storedBytes(): Long = sizeByHash.values.sum()

    /** Bytes referenced by catalog entries before deduplication. */
    fun referencedBytes(): Long = byHash.entries.sumOf { (hash, ids) -> (sizeByHash[hash] ?: 0L) * ids.size }

    fun savedBytes(): Long = referencedBytes() - storedBytes()

    fun duplicateGroups(minGroupSize: Int = 2): List<DuplicateGroup> =
        byHash.entries
            .filter { it.value.size >= minGroupSize }
            .map { (hash, ids) -> DuplicateGroup(hash, ids.toList(), sizeByHash[hash] ?: 0L) }
            .sortedByDescending { it.wastedBytes }

    /** Contents with no references left after a sweep of [liveAssetIds]. */
    fun orphans(liveAssetIds: Set<AssetId>): List<ContentHash> =
        byHash.entries.filter { (_, ids) -> ids.none { it in liveAssetIds } }.map { it.key }

    companion object {
        fun fromCatalog(catalog: AssetCatalog): DedupIndex {
            val index = DedupIndex()
            for (asset in catalog.all().sortedBy { it.createdAtMs }) {
                if (asset.status != AssetStatus.PURGED) {
                    index.register(asset.id, asset.hash, asset.sizeBytes)
                }
            }
            return index
        }
    }
}

/** 64-bit perceptual hash of an image, for near-duplicate detection. */
data class PerceptualHash(
    val bits: Long,
) {
    fun hammingDistance(other: PerceptualHash): Int = java.lang.Long.bitCount(bits xor other.bits)

    /** Similarity in 0..1; 1 means identical hash. */
    fun similarity(other: PerceptualHash): Double = 1.0 - hammingDistance(other) / 64.0

    fun isNearDuplicate(
        other: PerceptualHash,
        maxDistance: Int = 10,
    ): Boolean = hammingDistance(other) <= maxDistance

    fun toHex(): String = bits.toULong().toString(16).padStart(16, '0')

    companion object {
        fun fromHex(hex: String): PerceptualHash? = hex.toULongOrNull(16)?.let { PerceptualHash(it.toLong()) }
    }
}

/**
 * Perceptual hashing over caller-supplied grayscale pixels (row-major,
 * values 0..255). Decoding images is an adapter concern; the math is here.
 */
object PerceptualHashing {
    /** Average hash: 8x8 downscale, bit set when brighter than the mean. */
    fun averageHash(
        gray: IntArray,
        width: Int,
        height: Int,
    ): PerceptualHash {
        val small = resize(gray, width, height, 8, 8)
        val mean = small.average()
        var bits = 0L
        for (i in small.indices) {
            if (small[i] > mean) bits = bits or (1L shl i)
        }
        return PerceptualHash(bits)
    }

    /** Difference hash: horizontal gradients of a 9x8 downscale. */
    fun differenceHash(
        gray: IntArray,
        width: Int,
        height: Int,
    ): PerceptualHash {
        val small = resize(gray, width, height, 9, 8)
        var bits = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (small[y * 9 + x] > small[y * 9 + x + 1]) {
                    bits = bits or (1L shl bit)
                }
                bit++
            }
        }
        return PerceptualHash(bits)
    }

    /**
     * DCT perceptual hash: 32x32 downscale, 2D DCT-II, low-frequency 8x8
     * block compared against its median (DC term excluded from the median).
     */
    fun dctHash(
        gray: IntArray,
        width: Int,
        height: Int,
    ): PerceptualHash {
        val small = resize(gray, width, height, 32, 32)
        val dct = dct2d(small, 32)
        val low = DoubleArray(64)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                low[y * 8 + x] = dct[y * 32 + x]
            }
        }
        val sorted = low.drop(1).sorted()
        val median = sorted[sorted.size / 2]
        var bits = 0L
        for (i in low.indices) {
            if (low[i] > median) bits = bits or (1L shl i)
        }
        return PerceptualHash(bits)
    }

    /** Box-average resize of a grayscale raster. */
    fun resize(
        gray: IntArray,
        width: Int,
        height: Int,
        targetW: Int,
        targetH: Int,
    ): DoubleArray {
        require(width > 0 && height > 0 && gray.size >= width * height) { "invalid raster" }
        require(targetW > 0 && targetH > 0) { "invalid target" }
        val out = DoubleArray(targetW * targetH)
        for (ty in 0 until targetH) {
            val y0 = ty * height / targetH
            val y1 = maxOf(y0 + 1, (ty + 1) * height / targetH)
            for (tx in 0 until targetW) {
                val x0 = tx * width / targetW
                val x1 = maxOf(x0 + 1, (tx + 1) * width / targetW)
                var sum = 0L
                var count = 0
                for (y in y0 until minOf(y1, height)) {
                    for (x in x0 until minOf(x1, width)) {
                        sum += gray[y * width + x].coerceIn(0, 255)
                        count++
                    }
                }
                out[ty * targetW + tx] = if (count == 0) 0.0 else sum.toDouble() / count
            }
        }
        return out
    }

    private fun dct2d(
        input: DoubleArray,
        size: Int,
    ): DoubleArray {
        // Separable DCT-II: rows then columns.
        val tmp = DoubleArray(size * size)
        val out = DoubleArray(size * size)
        for (y in 0 until size) {
            for (u in 0 until size) {
                var sum = 0.0
                for (x in 0 until size) {
                    sum += input[y * size + x] *
                        cos((2.0 * x + 1) * u * Math.PI / (2.0 * size))
                }
                tmp[y * size + u] = sum
            }
        }
        for (x in 0 until size) {
            for (v in 0 until size) {
                var sum = 0.0
                for (y in 0 until size) {
                    sum += tmp[y * size + x] *
                        cos((2.0 * y + 1) * v * Math.PI / (2.0 * size))
                }
                out[v * size + x] = sum
            }
        }
        return out
    }

    /** Converts packed RGB pixels to grayscale (BT.601 luma). */
    fun rgbToGray(rgb: IntArray): IntArray {
        val out = IntArray(rgb.size)
        for (i in rgb.indices) {
            val pixel = rgb[i]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            out[i] = (0.299 * r + 0.587 * g + 0.114 * b).toInt().coerceIn(0, 255)
        }
        return out
    }
}

/** Cluster of near-duplicate assets found by perceptual similarity. */
data class NearDuplicateCluster(
    val assetIds: List<AssetId>,
    val maxPairDistance: Int,
)

object NearDuplicates {
    /**
     * Clusters assets whose perceptual hashes are within [maxDistance]
     * (union-find over all pairs; intended for catalog-scale batches).
     */
    fun cluster(
        hashes: Map<AssetId, PerceptualHash>,
        maxDistance: Int = 10,
    ): List<NearDuplicateCluster> {
        val ids = hashes.keys.toList()
        val parent = HashMap<AssetId, AssetId>()

        fun find(id: AssetId): AssetId {
            var root = id
            while (parent[root] != null && parent[root] != root) root = parent[root]!!
            var cursor = id
            while (parent[cursor] != null && parent[cursor] != root) {
                val next = parent[cursor]!!
                parent[cursor] = root
                cursor = next
            }
            return root
        }

        fun union(
            a: AssetId,
            b: AssetId,
        ) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }
        for (id in ids) parent[id] = id
        for (i in ids.indices) {
            for (j in i + 1 until ids.size) {
                val distance = hashes[ids[i]]!!.hammingDistance(hashes[ids[j]]!!)
                if (distance <= maxDistance) union(ids[i], ids[j])
            }
        }
        val groups = ids.groupBy { find(it) }.values.filter { it.size > 1 }
        return groups
            .map { group ->
                var maxDistanceSeen = 0
                for (i in group.indices) {
                    for (j in i + 1 until group.size) {
                        val d = hashes[group[i]]!!.hammingDistance(hashes[group[j]]!!)
                        if (d > maxDistanceSeen) maxDistanceSeen = d
                    }
                }
                NearDuplicateCluster(group.sortedBy { it.value }, maxDistanceSeen)
            }.sortedByDescending { it.assetIds.size }
    }

    /** Nearest neighbours of one hash inside a set, closest first. */
    fun nearest(
        target: PerceptualHash,
        candidates: Map<AssetId, PerceptualHash>,
        limit: Int = 10,
        maxDistance: Int = 64,
    ): List<Pair<AssetId, Int>> =
        candidates.entries
            .map { it.key to target.hammingDistance(it.value) }
            .filter { it.second <= maxDistance }
            .sortedWith(compareBy({ it.second }, { it.first.value }))
            .take(limit)
}

/** BK-tree over perceptual hashes for sub-linear near-duplicate lookup. */
class PerceptualIndex {
    private class Node(
        val id: AssetId,
        val hash: PerceptualHash,
    ) {
        val children = HashMap<Int, Node>()
    }

    private var root: Node? = null
    var size: Int = 0
        private set

    fun add(
        id: AssetId,
        hash: PerceptualHash,
    ) {
        val current = root
        if (current == null) {
            root = Node(id, hash)
            size++
            return
        }
        var node: Node = current
        while (true) {
            val distance = hash.hammingDistance(node.hash)
            if (distance == 0 && node.id == id) return
            val child = node.children[distance]
            if (child == null) {
                node.children[distance] = Node(id, hash)
                size++
                return
            }
            node = child
        }
    }

    /** All entries within [maxDistance] of [target], closest first. */
    fun search(
        target: PerceptualHash,
        maxDistance: Int,
    ): List<Pair<AssetId, Int>> {
        val results = ArrayList<Pair<AssetId, Int>>()
        val stack = ArrayDeque<Node>()
        root?.let { stack.add(it) }
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            val distance = target.hammingDistance(node.hash)
            if (distance <= maxDistance) results.add(node.id to distance)
            for ((edge, child) in node.children) {
                if (edge in (distance - maxDistance)..(distance + maxDistance)) {
                    stack.add(child)
                }
            }
        }
        return results.sortedWith(compareBy({ it.second }, { it.first.value }))
    }
}

/** Byte histogram helpers used by import sniffing and entropy checks. */
object ByteAnalysis {
    fun histogram(bytes: ByteArray): LongArray {
        val hist = LongArray(256)
        for (b in bytes) hist[b.toInt() and 0xFF]++
        return hist
    }

    fun entropy(bytes: ByteArray): Double = shannonEntropy(histogram(bytes))

    /** Fraction of zero bytes; high values suggest sparse/padded content. */
    fun zeroRatio(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        return bytes.count { it == 0.toByte() }.toDouble() / bytes.size
    }

    /** True when the bytes look like UTF-8 text without control characters. */
    fun looksLikeText(
        bytes: ByteArray,
        sampleSize: Int = 4096,
    ): Boolean {
        val sample = if (bytes.size > sampleSize) bytes.copyOf(sampleSize) else bytes
        var control = 0
        for (b in sample) {
            val v = b.toInt() and 0xFF
            if (v == 0) return false
            if (v < 0x09 || (v in 0x0E..0x1F)) control++
        }
        return control <= sample.size / 100
    }

    /** Standard deviation of byte values; near zero means flat content. */
    fun byteStdDev(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        val mean = bytes.sumOf { it.toInt() and 0xFF }.toDouble() / bytes.size
        var variance = 0.0
        for (b in bytes) {
            val diff = (b.toInt() and 0xFF) - mean
            variance += diff * diff
        }
        return sqrt(variance / bytes.size)
    }
}
