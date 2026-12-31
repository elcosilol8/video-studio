package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.AlphaMode
import com.rotalex.videostudio.core.engine.engine2.cas.Canvas
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyComponents
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyV2
import com.rotalex.videostudio.core.engine.engine2.cas.ChunkKind
import com.rotalex.videostudio.core.engine.engine2.cas.ColorSpace
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.cas.GarbageCollector
import com.rotalex.videostudio.core.engine.engine2.cas.GcPolicy
import com.rotalex.videostudio.core.engine.engine2.cas.InMemoryCasStore
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.cas.UsageAccounting
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Scenario: two accounts render the same preset at different densities.
 * Identity includes account and density, so neither sees the other's
 * chunks; GC under account quota pressure evicts only the over-quota
 * account's unreferenced chunks.
 */
class MultiAccountScenarioTest {
    private fun key(
        account: String,
        density: Density,
        start: Long,
    ): CasKeyV2 =
        CasKeyV2(
            CasKeyComponents(
                AccountId(account),
                ProjectId("reel-1"),
                ChunkKind.FRAMES,
                density,
                Canvas.VERTICAL_1080,
                start,
                start + 120,
                FrameRate.FPS_30,
                ColorSpace.SRGB,
                AlphaMode.OPAQUE,
                "preset-x",
                3,
                Hashing.sha256Hex("params"),
                Hashing.sha256Hex("assets"),
                "2.0.0",
                "h264-reel-v1",
            ),
        )

    @Test
    fun samePresetDifferentAccountAndDensityNeverCollide() {
        val store = InMemoryCasStore()
        val a1 = key("cuenta-a", Density.X1, 0)
        val a2 = key("cuenta-a", Density.X2, 0)
        val b1 = key("cuenta-b", Density.X1, 0)
        assertTrue(a1.digest != a2.digest)
        assertTrue(a1.digest != b1.digest)
        store.put(a1, ByteArray(1000), LogicalTime(0))
        store.put(a2, ByteArray(4000), LogicalTime(0))
        store.put(b1, ByteArray(1000), LogicalTime(0))
        val stats = store.stats()
        assertEquals(3, stats.entries)
        assertEquals(5000L, stats.byAccount["cuenta-a"])
        assertEquals(1000L, stats.byAccount["cuenta-b"])
        // Density buckets are distinct.
        assertEquals(2, stats.byDensityBucket.size)
    }

    @Test
    fun accountQuotaGcSparesOtherAccount() {
        val store = InMemoryCasStore()
        val now = LogicalTime(1000)
        // cuenta-a: 5 unreferenced chunks of 1000 bytes, old.
        val aKeys = (0 until 5).map { key("cuenta-a", Density.X1, it * 120L) }
        aKeys.forEach { store.put(it, ByteArray(1000), LogicalTime(0)) }
        // cuenta-b: 1 unreferenced chunk.
        val bKey = key("cuenta-b", Density.X1, 0)
        store.put(bKey, ByteArray(1000), LogicalTime(0))

        val policy =
            GcPolicy(
                graceMillis = 10_000,
                byteBudget = 1_000_000,
                perAccountByteBudget = mapOf("cuenta-a" to 2000L),
            )
        val collector = GarbageCollector(policy)
        val plan = collector.plan(store.list(), roots = emptyList(), now = now)
        val evictedRefs = plan.evictions.map { it.shortRef }.toSet()
        assertEquals(3, plan.evictions.size)
        assertTrue(bKey.shortRef() !in evictedRefs)
        val report = collector.execute(store, plan, dryRun = false)
        assertEquals(3000L, report.bytesReclaimed)
        assertTrue(store.contains(bKey))
        assertEquals(2000L, store.stats().byAccount["cuenta-a"])
    }

    @Test
    fun usageAccountingPerAccount() {
        val store = InMemoryCasStore()
        store.put(key("cuenta-a", Density.X1, 0), ByteArray(2000), LogicalTime(0))
        store.put(key("cuenta-b", Density.X1, 0), ByteArray(500), LogicalTime(0))
        val usage = UsageAccounting.perAccount(store.list())
        assertEquals(2000L, usage.first { it.account == "cuenta-a" }.storageBytes)
        assertEquals(500L, usage.first { it.account == "cuenta-b" }.storageBytes)
    }
}
