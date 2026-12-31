package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

class CasStoreGcTest {
    private fun key(
        account: String = "cuenta-a",
        start: Long = 0,
        density: Density = Density.X1,
    ): CasKeyV2 =
        CasKeyV2(
            CasKeyComponents(
                account = AccountId(account),
                project = ProjectId("proyecto-1"),
                kind = ChunkKind.FRAMES,
                density = density,
                canvas = Canvas.VERTICAL_1080,
                frameStart = start,
                frameEndExclusive = start + 60,
                frameRate = FrameRate.FPS_30,
                colorSpace = ColorSpace.SRGB,
                alpha = AlphaMode.OPAQUE,
                presetId = "preset-x",
                presetVersion = 1,
                paramsDigest = Hashing.sha256Hex("params"),
                assetsDigest = Hashing.sha256Hex("assets"),
                engineVersion = "2.0.0",
                encoderProfile = "h264-reel-v1",
            ),
        )

    @Test
    fun putGetDedupAndIntegrity() {
        val store = InMemoryCasStore()
        val k = key()
        val bytes = "chunk-bytes".toByteArray()
        val first = store.put(k, bytes, LogicalTime(1000))
        assertTrue(first.isOk)
        assertFalse(first.valueOrNull()!!.deduplicated)
        val second = store.put(k, bytes, LogicalTime(2000))
        assertTrue(second.valueOrNull()!!.deduplicated)
        assertTrue(bytes.contentEquals(store.get(k, LogicalTime(3000)).valueOrNull()!!))
        // Same identity, different bytes: non-deterministic producer, refused.
        val conflict = store.put(k, "other-bytes".toByteArray(), LogicalTime(4000))
        assertFalse(conflict.isOk)
        assertEquals("cas_corrupt", conflict.errorOrNull()?.code)
    }

    @Test
    fun accountAndDensityIsolation() {
        val store = InMemoryCasStore()
        val a = key(account = "cuenta-a")
        val b = key(account = "cuenta-b")
        val a2x = key(account = "cuenta-a", density = Density.X2)
        store.put(a, "a".toByteArray(), LogicalTime(0))
        assertFalse(store.contains(b))
        assertFalse(store.contains(a2x))
        assertFalse(store.get(b, LogicalTime(0)).isOk)
        assertFalse(store.get(a2x, LogicalTime(0)).isOk)
    }

    @Test
    fun refcountAndPinProtectFromRemoval() {
        val store = InMemoryCasStore()
        val k = key()
        store.put(k, "x".toByteArray(), LogicalTime(0))
        store.acquire(k)
        assertFalse(store.remove(k).isOk)
        store.release(k)
        store.pin(k)
        assertFalse(store.remove(k).isOk)
        store.unpin(k)
        assertTrue(store.remove(k).isOk)
        assertFalse(store.contains(k))
        assertFalse(store.release(k).isOk)
    }

    @Test
    fun corruptionDetectedOnGet() {
        val store = InMemoryCasStore()
        val k = key()
        store.put(k, "important".toByteArray(), LogicalTime(0))
        store.corruptForTest(k)
        val result = store.get(k, LogicalTime(1))
        assertFalse(result.isOk)
        assertEquals("cas_corrupt", result.errorOrNull()?.code)
    }

    @Test
    fun capacityEnforced() {
        val store = InMemoryCasStore(maxBytes = 10)
        assertTrue(store.put(key(start = 0), ByteArray(8), LogicalTime(0)).isOk)
        assertFalse(store.put(key(start = 60), ByteArray(8), LogicalTime(0)).isOk)
    }

    @Test
    fun indexAndCoverage() {
        val store = InMemoryCasStore()
        store.put(key(start = 0), "a".toByteArray(), LogicalTime(0))
        store.put(key(start = 60), "b".toByteArray(), LogicalTime(0))
        store.put(key(start = 180), "c".toByteArray(), LogicalTime(0))
        val index = CasIndex(store.list())
        val template = key(start = 0).components
        val coverage = index.frameCoverage(template, 0, 240)
        assertEquals(180L, coverage.coveredFrames)
        assertEquals(listOf(FrameRange(120, 180)), coverage.missing)
        assertFalse(coverage.isComplete)
        // Different density template: no coverage from x1 entries.
        val x2Coverage = index.frameCoverage(template.copy(density = Density.X2), 0, 240)
        assertEquals(0L, x2Coverage.coveredFrames)
    }

    @Test
    fun gcKeepsPinnedReferencedManifestAndGrace() {
        val store = InMemoryCasStore()
        val pinned = key(start = 0)
        val referenced = key(start = 60)
        val manifestKey = key(start = 120)
        val garbage = key(start = 180)
        val young = key(start = 240)
        val old = LogicalTime(0)
        listOf(pinned, referenced, manifestKey, garbage).forEach {
            store.put(it, ByteArray(100), old)
        }
        store.put(young, ByteArray(100), LogicalTime(90_000))
        store.pin(pinned)
        store.acquire(referenced)
        val gc = GarbageCollector(GcPolicy(graceMillis = 10_000, byteBudget = 400))
        val report =
            gc.run(
                store,
                listOf(GcRoot("manifest:m1", setOf(manifestKey.digest))),
                LogicalTime(100_000),
                dryRun = false,
            )
        assertEquals(listOf(garbage.digest), report.removedDigests)
        assertTrue(store.contains(pinned))
        assertTrue(store.contains(referenced))
        assertTrue(store.contains(manifestKey))
        assertTrue(store.contains(young))
        assertFalse(store.contains(garbage))
    }

    @Test
    fun gcDryRunRemovesNothing() {
        val store = InMemoryCasStore()
        val k = key()
        store.put(k, ByteArray(10), LogicalTime(0))
        val gc = GarbageCollector(GcPolicy(graceMillis = 0, byteBudget = 0))
        val report = gc.run(store, emptyList(), LogicalTime(1000), dryRun = true)
        assertEquals(1, report.plan.evictions.size)
        assertTrue(store.contains(k))
    }

    @Test
    fun gcQuotaEvictsLruButNeverPinned() {
        val store = InMemoryCasStore()
        val keys = (0..4).map { key(start = it * 60L) }
        keys.forEachIndexed { i, k -> store.put(k, ByteArray(100), LogicalTime(i * 1000L)) }
        store.pin(keys[0]) // oldest but pinned
        // Touch keys[1] so it is most recently used.
        store.get(keys[1], LogicalTime(100_000))
        val gc = GarbageCollector(GcPolicy(graceMillis = Long.MAX_VALUE, byteBudget = 300))
        val report = gc.run(store, emptyList(), LogicalTime(100_000), dryRun = false)
        assertTrue(store.contains(keys[0]), "pinned must survive quota")
        assertTrue(store.contains(keys[1]), "recently used must survive")
        assertEquals(300L, store.stats().totalBytes)
        assertEquals(2, report.removedDigests.size)
    }

    @Test
    fun gcPerAccountQuota() {
        val store = InMemoryCasStore()
        val a1 = key(account = "cuenta-a", start = 0)
        val a2 = key(account = "cuenta-a", start = 60)
        val b1 = key(account = "cuenta-b", start = 0)
        store.put(a1, ByteArray(100), LogicalTime(0))
        store.put(a2, ByteArray(100), LogicalTime(1000))
        store.put(b1, ByteArray(100), LogicalTime(0))
        val gc =
            GarbageCollector(
                GcPolicy(
                    graceMillis = Long.MAX_VALUE,
                    byteBudget = Long.MAX_VALUE,
                    perAccountByteBudget = mapOf("cuenta-a" to 100L),
                ),
            )
        gc.run(store, emptyList(), LogicalTime(10_000), dryRun = false)
        assertEquals(100L, store.stats().byAccount["cuenta-a"])
        assertEquals(100L, store.stats().byAccount["cuenta-b"])
    }

    @Test
    fun gcTriggerDecisions() {
        val trigger = GcTrigger(intervalMillis = 1000, byteThreshold = 500, entryThreshold = 10)
        assertEquals(GcTrigger.Reason.FIRST_RUN, trigger.shouldRun(LogicalTime(0), 0, 0))
        trigger.recordRun(LogicalTime(0))
        assertEquals(null, trigger.shouldRun(LogicalTime(500), 0, 0))
        assertEquals(GcTrigger.Reason.BYTE_THRESHOLD, trigger.shouldRun(LogicalTime(500), 600, 0))
        assertEquals(GcTrigger.Reason.ENTRY_THRESHOLD, trigger.shouldRun(LogicalTime(500), 0, 10))
        assertEquals(GcTrigger.Reason.INTERVAL, trigger.shouldRun(LogicalTime(1500), 0, 0))
        assertEquals(GcTrigger.Reason.MANUAL, trigger.shouldRun(LogicalTime(500), 0, 0, manual = true))
    }

    @Test
    fun fileStoreRoundTripAndQuarantine() {
        val dir = Files.createTempDirectory("cas-test").toFile()
        try {
            val store = FileCasStore(dir)
            val k = key()
            val bytes = "file-bytes".toByteArray()
            assertTrue(store.put(k, bytes, LogicalTime(0), setOf("render:x")).isOk)
            assertTrue(store.contains(k))
            assertTrue(bytes.contentEquals(store.get(k, LogicalTime(1)).valueOrNull()!!))
            assertEquals(setOf("render:x"), store.peekMeta(k)?.tags)
            // Corrupt the stored file: get must fail and quarantine.
            val bin = File(dir, k.storagePath() + ".bin")
            bin.writeBytes("tampered!!".toByteArray())
            val result = store.get(k, LogicalTime(2))
            assertFalse(result.isOk)
            assertEquals(1, store.quarantined().size)
            assertFalse(store.contains(k))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fileStoreOrphanAudit() {
        val dir = Files.createTempDirectory("cas-orphan").toFile()
        try {
            val store = FileCasStore(dir)
            store.put(key(), "x".toByteArray(), LogicalTime(0))
            File(dir, "cas2/cuenta-a/d1_1/ab/stray.bin").apply {
                parentFile.mkdirs()
                writeText("stray")
            }
            val orphans = store.auditOrphans()
            assertTrue(orphans.any { it.contains("stray") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tieredStorePromotesAndDemotes() {
        val hot = InMemoryCasStore()
        val cold = InMemoryCasStore()
        val tiered = TieredCasStore(hot, cold, TierPolicy(hotMaxBytes = 250))
        val k1 = key(start = 0)
        val k2 = key(start = 60)
        val k3 = key(start = 120)
        tiered.put(k1, ByteArray(100), LogicalTime(0))
        tiered.put(k2, ByteArray(100), LogicalTime(1000))
        tiered.put(k3, ByteArray(100), LogicalTime(2000))
        // Hot holds at most 250 bytes: oldest demoted, cold keeps everything.
        assertTrue(hot.stats().totalBytes <= 250)
        assertEquals(3, cold.stats().entries)
        assertTrue(tiered.get(k1, LogicalTime(3000)).isOk)
        val stats = tiered.tierStats()
        assertTrue(stats.demotions >= 1)
        assertTrue(stats.hitRate > 0.0)
    }

    @Test
    fun scrubberFindsCorruption() {
        val store = InMemoryCasStore()
        val good = key(start = 0)
        val bad = key(start = 60)
        store.put(good, "good".toByteArray(), LogicalTime(0))
        store.put(bad, "bad!".toByteArray(), LogicalTime(0))
        store.corruptForTest(bad)
        val report = CasScrubber(store).scrub(LogicalTime(1000))
        assertFalse(report.healthy)
        assertEquals(1, report.okCount)
        assertEquals(1, report.corrupt.size)
    }

    @Test
    fun manifestCodecRoundTripAndTamper() {
        val manifest =
            RenderManifest.fromKeys(
                "m1",
                listOf(key(start = 0), key(start = 60)),
                LogicalTime(1234),
            )
        val encoded = ManifestCodec.encode(manifest)
        assertEquals(manifest, ManifestCodec.decode(encoded))
        val tampered = encoded.replace("m1", "m2")
        assertEquals(null, ManifestCodec.decode(tampered))
    }
}

class LegacyCutoverTest {
    @Test
    fun gateRejectsLegacyAndCounts() {
        val gate = LegacyGate()
        val valid =
            CasKeyV2(
                CasKeyComponents(
                    AccountId("cuenta-a"),
                    ProjectId("p1"),
                    ChunkKind.FRAMES,
                    Density.X1,
                    Canvas.VERTICAL_1080,
                    0,
                    60,
                    FrameRate.FPS_30,
                    ColorSpace.SRGB,
                    AlphaMode.OPAQUE,
                    "preset-x",
                    1,
                    Hashing.sha256Hex("p"),
                    Hashing.sha256Hex("a"),
                    "2.0.0",
                    "h264-reel-v1",
                ),
            )
        assertTrue(gate.admit(valid.toTransportString(), "producer-1", LogicalTime(0)).isOk)
        assertFalse(gate.admit("cas1:old", "producer-2", LogicalTime(1000)).isOk)
        assertFalse(gate.admit(Hashing.sha256Hex("bare"), "producer-2", LogicalTime(2000)).isOk)
        assertEquals(2L, gate.totalLegacyAttempts())
        assertEquals(1L, gate.acceptedV2Count())
        assertEquals(2L, gate.attemptsByProducer()["producer-2"])
        assertFalse(gate.isCleanWindow(LogicalTime(3000), 10_000))
        assertTrue(gate.isCleanWindow(LogicalTime(20_000), 10_000))
    }

    @Test
    fun scannerClassifies() {
        val report =
            LegacyScanner.scan(
                listOf("cas1:old", Hashing.sha256Hex("x"), "garbage", "preset/params/0-60"),
            )
        assertEquals(3, report.legacy)
        assertEquals(1, report.malformed)
        assertFalse(report.isClean)
        val paths = LegacyScanner.scanStoragePaths(listOf("cas2/a/d1_1/ab/x", "cache/old"))
        assertEquals(1, paths.v2Ok)
        assertEquals(1, paths.legacy)
    }

    @Test
    fun cutoverChecklistOrderAndGate() {
        val checklist = CutoverChecklist(cleanWindowMillis = 10_000)
        // Out of order is rejected.
        assertFalse(checklist.complete(CutoverStep.FALLBACK_REMOVED, LogicalTime(0)).isOk)
        assertTrue(checklist.complete(CutoverStep.INVENTORY_SCANNED, LogicalTime(0)).isOk)
        assertTrue(checklist.complete(CutoverStep.PRODUCERS_MIGRATED, LogicalTime(1)).isOk)
        assertTrue(checklist.complete(CutoverStep.FALLBACK_REMOVED, LogicalTime(2)).isOk)
        val gate = LegacyGate()
        gate.admit("cas1:old", "p", LogicalTime(5000))
        assertFalse(checklist.completeCleanWindow(gate, LogicalTime(6000)).isOk)
        assertTrue(checklist.completeCleanWindow(gate, LogicalTime(20_000)).isOk)
        assertTrue(checklist.complete(CutoverStep.LEGACY_DATA_PURGED, LogicalTime(21_000)).isOk)
        assertTrue(checklist.complete(CutoverStep.DECLARED, LogicalTime(22_000)).isOk)
        assertTrue(checklist.isComplete())
    }

    @Test
    fun migrationPlannerBlocksUnknownIdentity() {
        val plan =
            MigrationPlanner.plan(
                legacyEntries = listOf("cas1:a" to 100L, "cas1:b" to 200L),
                identityFor = { null },
                purgeUnreferenced = false,
            )
        assertEquals(2, plan.blockedCount)
        assertEquals(300L, plan.totalLegacyBytes)
        val purgePlan =
            MigrationPlanner.plan(
                legacyEntries = listOf("cas1:a" to 100L),
                identityFor = { null },
                purgeUnreferenced = true,
            )
        assertEquals(1, purgePlan.purgeCount)
    }
}
