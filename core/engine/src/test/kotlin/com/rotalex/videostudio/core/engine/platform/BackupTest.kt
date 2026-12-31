package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BackupTest {
    private val now = 1_700_000_000_000L

    private fun manifest(
        id: String,
        files: Map<String, String>,
        kind: BackupKind = BackupKind.FULL,
        parent: String? = null,
        createdAt: Long = now,
    ) = buildBackupManifest(
        backupId = id,
        accountId = "acc-1",
        kind = kind,
        createdAtMs = createdAt,
        parentBackupId = parent,
        schemaVersion = 20,
        appVersion = "1.0.0",
        files = files.map { (path, content) -> backupFileEntry(path, content.encodeToByteArray(), 8) },
    )

    @Test
    fun manifestHashAndTreeRoot() {
        val backup = manifest("b1", mapOf("a.txt" to "hola mundo", "dir/b.txt" to "otro contenido"))
        assertTrue(backup.hashMatches())
        assertEquals(2, backup.fileCount)
        assertEquals(64, backup.treeRootHex().length)
        val tampered = backup.copy(appVersion = "9.9.9")
        assertFalse(tampered.hashMatches())
    }

    @Test
    fun chunkingAndDedup() {
        val content = ByteArray(100) { 65 }
        val chunks = chunkContent(content, 30)
        assertEquals(4, chunks.size)
        assertEquals(100, chunks.sumOf { it.sizeBytes })
        val backup = manifest("b1", mapOf("a.bin" to "A".repeat(64), "b.bin" to "A".repeat(64)))
        assertTrue(backup.dedupRatio() > 0.4)
        assertTrue(backup.uniqueChunkBytes() < backup.totalBytes)
    }

    @Test
    fun contentDefinedChunkingStableUnderInsert() {
        val content = SeededRandom(5).nextBytes(20_000)
        val lengths = contentDefinedChunkLengths(content, 256, 1024, 4096)
        assertEquals(content.size, lengths.sum())
        assertTrue(lengths.all { it in 1..4096 })
        val shifted = byteArrayOf(1, 2, 3) + content
        val shiftedLengths = contentDefinedChunkLengths(shifted, 256, 1024, 4096)
        assertEquals(shifted.size, shiftedLengths.sum())
    }

    @Test
    fun diffDetectsChanges() {
        val base = manifest("b1", mapOf("a.txt" to "uno", "b.txt" to "dos", "c.txt" to "tres"))
        val next = manifest("b2", mapOf("a.txt" to "uno", "b.txt" to "DOS!", "d.txt" to "cuatro"))
        val diff = diffBackups(base, next)
        assertEquals(listOf("d.txt"), diff.addedPaths)
        assertEquals(listOf("c.txt"), diff.removedPaths)
        assertEquals(listOf("b.txt"), diff.changedPaths)
        assertEquals(listOf("a.txt"), diff.unchangedPaths)
        assertTrue(diff.newChunkBytes > 0)
        assertFalse(diff.isEmpty)
        assertTrue(diffBackups(base, base).isEmpty)
    }

    @Test
    fun verifyAndReassemble() {
        val files = mapOf("a.txt" to "contenido de prueba largo", "b.txt" to "segundo archivo")
        val backup = manifest("b1", files)
        val store = HashMap<String, ByteArray>()
        for ((path, content) in files) {
            val entry = backup.files.first { it.path == path }
            var offset = 0
            val bytes = content.encodeToByteArray()
            for (chunk in entry.chunks) {
                store[chunk.hashHex] = bytes.copyOfRange(offset, offset + chunk.sizeBytes.toInt())
                offset += chunk.sizeBytes.toInt()
            }
        }
        assertTrue(verifyBackup(backup, store).ok)
        val entry = backup.files.first { it.path == "a.txt" }
        assertEquals(files["a.txt"], reassembleFile(entry, store).decodeToString())
        val missingStore = store - store.keys.first()
        val verification = verifyBackup(backup, missingStore)
        assertFalse(verification.ok)
        assertEquals(1, verification.missingChunkHashes.size)
    }

    @Test
    fun restorePlanGuards() {
        val backup = manifest("b1", mapOf("a.txt" to "hola"))
        val chunks = backup.uniqueChunkHashes()
        assertTrue(planRestore(backup, "acc-1", chunks, appSchemaVersion = 20).ready)
        assertFalse(planRestore(backup, "acc-2", chunks, appSchemaVersion = 20).ready)
        assertFalse(planRestore(backup, "acc-1", emptySet(), appSchemaVersion = 20).ready)
        assertFalse(planRestore(backup, "acc-1", chunks, appSchemaVersion = 19).ready)
        assertTrue(planRestore(backup, "acc-1", chunks, appSchemaVersion = 19, allowSchemaDowngrade = true).ready)
    }

    @Test
    fun retentionKeepsParentsAndMinKeep() {
        val day = 24L * 3600 * 1000
        val backups =
            (0 until 40).map { i ->
                manifest(
                    id = "b$i",
                    files = mapOf("a.txt" to "v$i"),
                    kind = if (i % 7 == 0) BackupKind.FULL else BackupKind.INCREMENTAL,
                    parent = if (i % 7 == 0) null else "b${i - 1}",
                    createdAt = now - (40 - i) * day,
                )
            }
        val policy = RetentionPolicy(keepDaily = 7, keepWeekly = 4, keepMonthly = 6, keepYearly = 2, minKeep = 3, maxAgeDays = null)
        val decision = applyRetention(backups, policy, now)
        assertTrue(decision.keep.size < backups.size)
        assertTrue(decision.keep.size >= 3)
        val keptIds = decision.keep.map { it.backupId }.toSet()
        for (kept in decision.keep) {
            if (kept.parentBackupId != null) assertTrue(kept.parentBackupId in keptIds)
        }
        assertTrue(decision.keepReasons.isNotEmpty())
    }

    @Test
    fun garbageCollectionAndEstimate() {
        val base = manifest("b1", mapOf("a.txt" to "uno dos tres"))
        val next = manifest("b2", mapOf("a.txt" to "uno dos CUATRO"))
        val stored = base.uniqueChunkHashes() + next.uniqueChunkHashes()
        val garbage = garbageCollectableChunks(stored, listOf(next))
        assertTrue(garbage.isNotEmpty())
        assertTrue(garbage.intersect(next.uniqueChunkHashes()).isEmpty())
        val estimate = estimateBackup(next, base.uniqueChunkHashes())
        assertTrue(estimate.uploadBytes in 1 until next.totalBytes + 1)
        assertTrue(estimate.newChunkCount >= 1)
    }

    @Test
    fun backupHealthWarnings() {
        val empty = backupHealth(emptyList(), now, maxNewestAgeMs = 1000)
        assertTrue(empty.warnings.isNotEmpty())
        val fresh = backupHealth(listOf(manifest("b1", mapOf("a" to "x"))), now, maxNewestAgeMs = 1000)
        assertTrue(fresh.hasFullBackup)
        assertTrue(fresh.warnings.isEmpty())
        val stale =
            backupHealth(
                listOf(manifest("b1", mapOf("a" to "x"), createdAt = now - 10_000)),
                now,
                maxNewestAgeMs = 1000,
            )
        assertTrue(stale.warnings.any { it.contains("old") })
    }

    @Test
    fun unsafePathsRejectedInManifest() {
        assertThrows(PlatformException::class.java) {
            backupFileEntry("../escape.txt", "x".encodeToByteArray(), 8)
        }
        assertThrows(PlatformException::class.java) {
            backupFileEntry("/abs.txt", "x".encodeToByteArray(), 8)
        }
    }
}
