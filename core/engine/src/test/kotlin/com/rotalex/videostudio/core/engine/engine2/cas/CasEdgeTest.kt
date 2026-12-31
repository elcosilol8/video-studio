package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CasEdgeTest {
    private fun key(
        account: String = "cuenta-a",
        project: String = "proyecto-1",
        start: Long = 0,
        kind: ChunkKind = ChunkKind.FRAMES,
        density: Density = Density.X1,
        tags: Set<String> = emptySet(),
    ): CasKeyV2 =
        CasKeyV2(
            CasKeyComponents(
                AccountId(account),
                ProjectId(project),
                kind,
                density,
                Canvas.VERTICAL_1080,
                start,
                start + 60,
                FrameRate.FPS_30,
                ColorSpace.SRGB,
                AlphaMode.OPAQUE,
                "preset-x",
                1,
                Hashing.sha256Hex("params"),
                Hashing.sha256Hex("assets"),
                "2.0.0",
                "h264-reel-v1",
            ),
        )

    @Test
    fun indexQueries() {
        val store = InMemoryCasStore()
        store.put(key(start = 0), ByteArray(100), LogicalTime(0), setOf("final"))
        store.put(key(start = 60), ByteArray(200), LogicalTime(1000), setOf("draft"))
        store.put(key(account = "cuenta-b", start = 0), ByteArray(50), LogicalTime(0), setOf("final"))
        store.put(key(kind = ChunkKind.AUDIO, start = 0), ByteArray(30), LogicalTime(0))
        val index = CasIndex(store.list())
        assertEquals(3, index.forAccount(AccountId("cuenta-a")).size)
        assertEquals(2, index.forTag("final").size)
        assertEquals(1, index.forKind(ChunkKind.AUDIO).size)
        val queried =
            index.query(
                CasIndex.Query(
                    account = AccountId("cuenta-a"),
                    minSizeBytes = 150,
                ),
            )
        assertEquals(1, queried.size)
        val idle =
            index.query(
                CasIndex.Query(idleAtLeastMillis = 5000, now = LogicalTime(10_000)),
            )
        assertEquals(4, idle.size)
        val overlapping =
            index.overlappingFrames(
                AccountId("cuenta-a"),
                ProjectId("proyecto-1"),
                ChunkKind.FRAMES,
                30,
                90,
            )
        assertEquals(2, overlapping.size)
    }

    @Test
    fun statsBreakdowns() {
        val store = InMemoryCasStore()
        store.put(key(start = 0), ByteArray(100), LogicalTime(0))
        store.put(key(start = 60, density = Density.X2), ByteArray(400), LogicalTime(0))
        store.pin(key(start = 0))
        val stats = store.stats()
        assertEquals(2, stats.entries)
        assertEquals(500L, stats.totalBytes)
        assertEquals(100L, stats.byDensityBucket["d1_1"])
        assertEquals(400L, stats.byDensityBucket["d2_1"])
        assertEquals(1, stats.pinnedEntries)
    }

    @Test
    fun gcPlanDeterministicAndRendered() {
        val store = InMemoryCasStore()
        repeat(5) { store.put(key(start = it * 60L), ByteArray(100), LogicalTime(it * 100L)) }
        val gc = GarbageCollector(GcPolicy(graceMillis = 0, byteBudget = 200))
        val planA = gc.plan(store.list(), emptyList(), LogicalTime(100_000))
        val planB = gc.plan(store.list(), emptyList(), LogicalTime(100_000))
        assertEquals(planA.evictions.map { it.digest }, planB.evictions.map { it.digest })
        assertEquals(200L, planA.totalBytesAfter)
        assertTrue(planA.render().contains("evict"))
        assertEquals(300L, planA.bytesReclaimed)
    }

    @Test
    fun gcStillOverBudgetWhenRootsProtected() {
        val store = InMemoryCasStore()
        val k = key()
        store.put(k, ByteArray(1000), LogicalTime(0))
        store.pin(k)
        val gc = GarbageCollector(GcPolicy(graceMillis = 0, byteBudget = 100))
        val plan = gc.plan(store.list(), emptyList(), LogicalTime(100_000))
        assertEquals(900L, plan.stillOverBudgetBy)
        assertTrue(plan.evictions.isEmpty())
        assertTrue(plan.render().contains("WARNING"))
    }

    @Test
    fun densityBucketLayoutSeparation() {
        val x1 = key(density = Density.X1)
        val x2 = key(density = Density.X2)
        val half = key(density = Density.of(1, 2))
        val paths = setOf(x1.storagePath(), x2.storagePath(), half.storagePath())
        assertEquals(3, paths.size)
        assertTrue(paths.all { it.startsWith("cas2/cuenta-a/") })
    }

    @Test
    fun everyIdentityFieldMatters() {
        val base = key().components
        val variants =
            listOf(
                base.copy(account = AccountId("otra")),
                base.copy(project = ProjectId("otro")),
                base.copy(kind = ChunkKind.AUDIO),
                base.copy(density = Density.X2),
                base.copy(canvas = Canvas.SQUARE_1080),
                base.copy(frameStart = 60, frameEndExclusive = 120),
                base.copy(frameRate = FrameRate.FPS_60),
                base.copy(colorSpace = ColorSpace.DISPLAY_P3),
                base.copy(alpha = AlphaMode.STRAIGHT),
                base.copy(presetId = "preset-y"),
                base.copy(presetVersion = 2),
                base.copy(paramsDigest = Hashing.sha256Hex("otros-params")),
                base.copy(assetsDigest = Hashing.sha256Hex("otros-assets")),
                base.copy(engineVersion = "2.0.1"),
                base.copy(encoderProfile = "vp9-web-v1"),
            )
        val digests = variants.map { CasKeyV2(it).digest }.toSet()
        assertEquals(variants.size, digests.size)
        assertFalse(CasKeyV2(base).digest in digests)
    }
}
