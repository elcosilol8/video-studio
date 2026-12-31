package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.CanonicalReader
import com.rotalex.videostudio.core.engine.engine2.core.CanonicalWriter
import com.rotalex.videostudio.core.engine.engine2.core.CasCorrupt
import com.rotalex.videostudio.core.engine.engine2.core.CasMiss
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.core.UnknownEntity
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Filesystem CAS. Layout mirrors the key: `cas2/<account>/<density>/<shard>/<digest>`
 * with a `.meta` sidecar holding the canonical identity, content digest and
 * bookkeeping. Writes are atomic (temp file + rename) so a crash can leave
 * an orphan temp file but never a torn entry under a valid name.
 *
 * Corrupt entries are quarantined (renamed to `.corrupt`) rather than
 * deleted, so an operator can inspect what failed integrity.
 */
class FileCasStore(
    private val root: File,
) : CasStore {
    init {
        root.mkdirs()
        require(root.isDirectory) { "CAS root is not a directory: ${root.path}" }
    }

    private fun entryFile(key: CasKeyV2): File = File(root, key.storagePath() + ".bin")

    private fun metaFile(key: CasKeyV2): File = File(root, key.storagePath() + ".meta")

    override fun put(
        key: CasKeyV2,
        bytes: ByteArray,
        now: LogicalTime,
        tags: Set<String>,
    ): Outcome<CasPutResult> {
        val digest = Hashing.sha256Hex(bytes)
        val existing = readMeta(key)
        if (existing != null) {
            if (existing.contentDigest != digest) {
                return Outcome.err(CasCorrupt(key.shortRef(), existing.contentDigest, digest))
            }
            val updated =
                existing.copy(
                    lastAccessAt = now,
                    accessCount = existing.accessCount + 1,
                    tags = existing.tags + tags,
                )
            writeMeta(updated)
            return Outcome.ok(CasPutResult(updated, deduplicated = true))
        }
        val target = entryFile(key)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp-" + digest.substring(0, 8))
        tmp.writeBytes(bytes)
        moveAtomic(tmp, target)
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
        writeMeta(meta)
        return Outcome.ok(CasPutResult(meta, deduplicated = false))
    }

    override fun get(
        key: CasKeyV2,
        now: LogicalTime,
    ): Outcome<ByteArray> {
        val meta = readMeta(key) ?: return Outcome.err(CasMiss(key.shortRef()))
        val file = entryFile(key)
        if (!file.isFile) return Outcome.err(CasMiss(key.shortRef()))
        val bytes = file.readBytes()
        val actual = Hashing.sha256Hex(bytes)
        if (actual != meta.contentDigest || bytes.size.toLong() != meta.sizeBytes) {
            quarantine(key)
            return Outcome.err(CasCorrupt(key.shortRef(), meta.contentDigest, actual))
        }
        writeMeta(meta.copy(lastAccessAt = now, accessCount = meta.accessCount + 1))
        return Outcome.ok(bytes)
    }

    override fun peekMeta(key: CasKeyV2): CasEntryMeta? = readMeta(key)

    override fun contains(key: CasKeyV2): Boolean = metaFile(key).isFile && entryFile(key).isFile

    override fun acquire(key: CasKeyV2): Outcome<CasEntryMeta> = mutate(key) { it.copy(refCount = it.refCount + 1) }

    override fun pin(key: CasKeyV2): Outcome<CasEntryMeta> = mutate(key) { it.copy(pinCount = it.pinCount + 1) }

    override fun release(key: CasKeyV2): Outcome<CasEntryMeta> {
        val meta = readMeta(key) ?: return Outcome.err(UnknownEntity("cas_entry", key.shortRef()))
        if (meta.refCount <= 0) return Outcome.err(StateConflict(key.shortRef(), "refCount>0", "refCount=0"))
        val updated = meta.copy(refCount = meta.refCount - 1)
        writeMeta(updated)
        return Outcome.ok(updated)
    }

    override fun unpin(key: CasKeyV2): Outcome<CasEntryMeta> {
        val meta = readMeta(key) ?: return Outcome.err(UnknownEntity("cas_entry", key.shortRef()))
        if (meta.pinCount <= 0) return Outcome.err(StateConflict(key.shortRef(), "pinCount>0", "pinCount=0"))
        val updated = meta.copy(pinCount = meta.pinCount - 1)
        writeMeta(updated)
        return Outcome.ok(updated)
    }

    override fun remove(key: CasKeyV2): Outcome<CasEntryMeta> {
        val meta = readMeta(key) ?: return Outcome.err(UnknownEntity("cas_entry", key.shortRef()))
        if (meta.isPinned) return Outcome.err(StateConflict(key.shortRef(), "unpinned", "pinned x${meta.pinCount}"))
        if (meta.isReferenced) return Outcome.err(StateConflict(key.shortRef(), "unreferenced", "refCount=${meta.refCount}"))
        entryFile(key).delete()
        metaFile(key).delete()
        pruneEmptyParents(entryFile(key).parentFile)
        return Outcome.ok(meta)
    }

    override fun list(): List<CasEntryMeta> {
        val metas = mutableListOf<CasEntryMeta>()
        root.walkTopDown().filter { it.isFile && it.name.endsWith(".meta") }.forEach { file ->
            parseMeta(file.readText(Charsets.UTF_8))?.let { metas += it }
        }
        return metas.sortedBy { it.key.digest }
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

    /** Files that do not belong to a complete entry: orphan temps, stray bins. */
    fun auditOrphans(): List<String> {
        val orphans = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile }.forEach { file ->
            val rel = file.relativeTo(root).path
            when {
                file.name.contains(".tmp-") -> orphans += rel
                file.name.endsWith(".bin") -> {
                    val meta = File(file.parentFile, file.name.removeSuffix(".bin") + ".meta")
                    if (!meta.isFile) orphans += rel
                }
                file.name.endsWith(".meta") -> {
                    val bin = File(file.parentFile, file.name.removeSuffix(".meta") + ".bin")
                    if (!bin.isFile) orphans += rel
                }
            }
        }
        return orphans.sorted()
    }

    /** Remove orphan temp files only; never touches complete entries. */
    fun sweepOrphanTemps(): Int {
        var removed = 0
        root.walkTopDown().filter { it.isFile && it.name.contains(".tmp-") }.forEach {
            if (it.delete()) removed++
        }
        return removed
    }

    fun quarantined(): List<String> =
        root
            .walkTopDown()
            .filter { it.isFile && it.name.endsWith(".corrupt") }
            .map { it.relativeTo(root).path }
            .sorted()
            .toList()

    private fun quarantine(key: CasKeyV2) {
        val bin = entryFile(key)
        if (bin.isFile) {
            val target = File(bin.parentFile, bin.name + ".corrupt")
            runCatching { Files.move(bin.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        }
        metaFile(key).delete()
    }

    private fun mutate(
        key: CasKeyV2,
        change: (CasEntryMeta) -> CasEntryMeta,
    ): Outcome<CasEntryMeta> {
        val meta = readMeta(key) ?: return Outcome.err(UnknownEntity("cas_entry", key.shortRef()))
        val updated = change(meta)
        writeMeta(updated)
        return Outcome.ok(updated)
    }

    private fun readMeta(key: CasKeyV2): CasEntryMeta? {
        val file = metaFile(key)
        if (!file.isFile) return null
        val meta = parseMeta(file.readText(Charsets.UTF_8)) ?: return null
        // The sidecar must agree with the path identity; otherwise it is not
        // evidence for this key (guards against hand-copied directories).
        return if (meta.key.digest == key.digest) meta else null
    }

    private fun writeMeta(meta: CasEntryMeta) {
        val file = metaFile(meta.key)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(renderMeta(meta), Charsets.UTF_8)
        moveAtomic(tmp, file)
    }

    private fun renderMeta(meta: CasEntryMeta): String =
        CanonicalWriter()
            .field("key", meta.key.toTransportString())
            .field("content", meta.contentDigest)
            .field("size", meta.sizeBytes)
            .field("created", meta.createdAt.millis)
            .field("accessed", meta.lastAccessAt.millis)
            .field("accesses", meta.accessCount)
            .field("refs", meta.refCount)
            .field("pins", meta.pinCount)
            .list("tag", meta.tags.sorted())
            .build()

    private fun parseMeta(text: String): CasEntryMeta? {
        val parsed = CanonicalReader.parse(text.trim()) ?: return null
        val f = parsed.fields
        val key = f["key"]?.let { CasKeyV2.parse(it).valueOrNull() } ?: return null
        val content = f["content"]?.takeIf { Hashing.isHex(it, 64) } ?: return null
        val size = f["size"]?.toLongOrNull() ?: return null
        val created = f["created"]?.toLongOrNull() ?: return null
        val accessed = f["accessed"]?.toLongOrNull() ?: return null
        val accesses = f["accesses"]?.toLongOrNull() ?: return null
        val refs = f["refs"]?.toIntOrNull() ?: return null
        val pins = f["pins"]?.toIntOrNull() ?: return null
        val tagCount = f["tag_n"]?.toIntOrNull() ?: 0
        val tags = (0 until tagCount).mapNotNull { f["tag_$it"] }.toSet()
        if (refs < 0 || pins < 0 || size < 0) return null
        return CasEntryMeta(
            key,
            content,
            size,
            LogicalTime(created),
            LogicalTime(accessed),
            accesses,
            refs,
            pins,
            tags,
        )
    }

    private fun moveAtomic(
        from: File,
        to: File,
    ) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun pruneEmptyParents(dir: File?) {
        var current = dir
        while (current != null && current != root && current.isDirectory) {
            val children = current.listFiles()
            if (children == null || children.isNotEmpty()) return
            if (!current.delete()) return
            current = current.parentFile
        }
    }
}
