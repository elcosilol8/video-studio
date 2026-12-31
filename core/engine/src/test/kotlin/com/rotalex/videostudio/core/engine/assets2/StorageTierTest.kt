package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StorageTierTest {
    private fun placement(
        asset: AssetRecord,
        tier: StorageTier = StorageTier.HOT,
        sinceDaysAgo: Long = 100,
    ) = TierPlacement(asset.id, tier, Fixtures.NOW - sinceDaysAgo * Fixtures.DAY)

    @Test
    fun `tier cost ordering`() {
        val gib = 1024L * 1024 * 1024
        assertTrue(
            StorageTier.HOT.monthlyCostCents(gib) >
                StorageTier.WARM.monthlyCostCents(gib),
        )
        assertTrue(
            StorageTier.COLD.monthlyCostCents(gib) >
                StorageTier.ARCHIVE.monthlyCostCents(gib),
        )
        assertTrue(StorageTier.ARCHIVE.isColderThan(StorageTier.HOT))
        assertTrue(StorageTier.HOT.isHotterThan(StorageTier.COLD))
        assertEquals(StorageTier.WARM, StorageTier.fromId("warm"))
        assertNull(StorageTier.fromId("glacier"))
        val p = TierPlacement(AssetId("a"), StorageTier.COLD, Fixtures.NOW - 10 * Fixtures.DAY)
        assertEquals(10, p.daysInTier(Fixtures.NOW))
        assertEquals(80, p.earlyExitDays(Fixtures.NOW))
    }

    @Test
    fun `lifecycle moves idle assets to colder tiers`() {
        val idleOriginal =
            Fixtures.asset(
                id = "old",
                lastAccessedAtMs = Fixtures.NOW - 100 * Fixtures.DAY,
                createdAtMs = Fixtures.NOW - 200 * Fixtures.DAY,
            )
        val fresh =
            Fixtures.asset(
                id = "fresh",
                name = "nuevo.mp4",
                hashSeed = 2,
                lastAccessedAtMs = Fixtures.NOW - Fixtures.DAY,
            )
        val idleProxy =
            Fixtures.asset(
                id = "proxy",
                name = "proxy.mp4",
                hashSeed = 3,
                role = AssetRole.PROXY,
                parentId = idleOriginal.id,
                lastAccessedAtMs = Fixtures.NOW - 120 * Fixtures.DAY,
                createdAtMs = Fixtures.NOW - 200 * Fixtures.DAY,
            )
        val decisions =
            LifecycleEngine.evaluate(
                assets = listOf(idleOriginal, fresh, idleProxy),
                placements =
                    mapOf(
                        idleOriginal.id to placement(idleOriginal),
                        fresh.id to placement(fresh),
                        idleProxy.id to placement(idleProxy),
                    ),
                rules = LifecycleEngine.defaultRules(),
                retention = RetentionPolicy(),
                nowMs = Fixtures.NOW,
            )
        val byAsset = decisions.associateBy { it.assetId.value }
        assertEquals(StorageTier.WARM, byAsset["old"]?.toTier)
        assertEquals(StorageTier.COLD, byAsset["proxy"]?.toTier)
        assertNull(byAsset["fresh"])
        assertTrue(LifecycleEngine.totalMonthlySavingCents(decisions) > 0)
    }

    @Test
    fun `lifecycle respects pin hold and retention`() {
        val pinned =
            Fixtures.asset(
                id = "pinned",
                pinned = true,
                lastAccessedAtMs = Fixtures.NOW - 800 * Fixtures.DAY,
                createdAtMs = Fixtures.NOW - 900 * Fixtures.DAY,
            )
        val held =
            Fixtures.asset(
                id = "held",
                name = "held.mp4",
                hashSeed = 2,
                legalHold = true,
                status = AssetStatus.TRASHED,
                lastAccessedAtMs = Fixtures.NOW - 100 * Fixtures.DAY,
                createdAtMs = Fixtures.NOW - 900 * Fixtures.DAY,
            )
        val youngTrash =
            Fixtures.asset(
                id = "young",
                name = "young.mp4",
                hashSeed = 3,
                status = AssetStatus.TRASHED,
                lastAccessedAtMs = Fixtures.NOW - 40 * Fixtures.DAY,
                createdAtMs = Fixtures.NOW - 45 * Fixtures.DAY,
            )
        val decisions =
            LifecycleEngine.evaluate(
                assets = listOf(pinned, held, youngTrash),
                placements = emptyMap(),
                rules = LifecycleEngine.defaultRules(),
                retention = RetentionPolicy(),
                nowMs = Fixtures.NOW,
            )
        // Pinned: rules require unpinned. Held: purge vetoed.
        // Young original in trash: originalMinKeepDays vetoes purge.
        assertTrue(decisions.isEmpty(), "decisions: $decisions")
    }

    @Test
    fun `lifecycle purges old trash and notifies quarantine`() {
        val oldTrash =
            Fixtures.asset(
                id = "trash",
                status = AssetStatus.TRASHED,
                role = AssetRole.TRANSCODE,
                parentId = AssetId("root"),
                lastAccessedAtMs = Fixtures.NOW - 60 * Fixtures.DAY,
                createdAtMs = Fixtures.NOW - 400 * Fixtures.DAY,
            )
        val quarantined =
            Fixtures.asset(
                id = "quar",
                name = "q.mp4",
                hashSeed = 2,
                status = AssetStatus.QUARANTINED,
                createdAtMs = Fixtures.NOW - 20 * Fixtures.DAY,
                lastAccessedAtMs = Fixtures.NOW - 20 * Fixtures.DAY,
            )
        val decisions =
            LifecycleEngine.evaluate(
                listOf(oldTrash, quarantined),
                emptyMap(),
                LifecycleEngine.defaultRules(),
                RetentionPolicy(),
                Fixtures.NOW,
            )
        val byAsset = decisions.associateBy { it.assetId.value }
        assertEquals(LifecycleAction.PURGE, byAsset["trash"]?.action)
        assertEquals(LifecycleAction.NOTIFY, byAsset["quar"]?.action)
    }

    @Test
    fun `rule matching conditions`() {
        val rule =
            LifecycleRule(
                id = "big-videos",
                action = LifecycleAction.MOVE_TO_TIER,
                targetTier = StorageTier.COLD,
                kinds = setOf(MediaKind.VIDEO),
                minSizeBytes = 1_000_000_000,
                tagsNone = setOf("keep"),
            )
        val big = Fixtures.asset(sizeBytes = 2_000_000_000)
        assertTrue(rule.matches(big, Fixtures.NOW))
        assertFalse(rule.matches(big.copy(tags = setOf("keep")), Fixtures.NOW))
        assertFalse(rule.matches(Fixtures.asset(sizeBytes = 10), Fixtures.NOW))
        assertTrue(rule.validate().isClean)
        val invalid = LifecycleRule(id = "x", action = LifecycleAction.MOVE_TO_TIER)
        assertTrue(invalid.validate().hasErrors)
    }

    @Test
    fun `quota checks`() {
        val quota = StorageQuota("acc-1", limitBytes = 1000)
        assertEquals(0.5, quota.usageRatio(500), 0.001)
        assertEquals(500, quota.remainingBytes(500))
        assertFalse(quota.isOverSoftLimit(500))
        assertTrue(quota.isOverSoftLimit(950))
        assertTrue(quota.isOverHardLimit(1001))
        assertTrue(quota.checkAddition(500, 400).isOk)
        val over = quota.checkAddition(500, 600)
        assertTrue(over.isErr)
        assertEquals(AssetErrorCode.QUOTA_EXCEEDED, over.errorOrNull()?.code)
    }

    @Test
    fun `usage report breakdown`() {
        val a1 = Fixtures.asset(id = "a1", sizeBytes = 1000)
        val a2 =
            Fixtures.asset(
                id = "a2",
                name = "b.jpg",
                kind = MediaKind.IMAGE,
                mime = "image/jpeg",
                hashSeed = 2,
                sizeBytes = 500,
                durationMs = null,
            )
        val a3 = Fixtures.asset(id = "a3", name = "c.mp4", hashSeed = 1, sizeBytes = 1000)
        val report =
            UsageAccounting.report(
                "acc-1",
                listOf(a1, a2, a3),
                mapOf(a2.id to TierPlacement(a2.id, StorageTier.COLD, Fixtures.NOW)),
            )
        assertEquals(3, report.assetCount)
        assertEquals(2500, report.totalBytes)
        assertEquals(2000L, report.bytesByTier[StorageTier.HOT])
        assertEquals(500L, report.bytesByTier[StorageTier.COLD])
        assertEquals(2000L, report.bytesByKind[MediaKind.VIDEO])
        // a1 and a3 share content: deduplicated storage is 1500.
        assertEquals(1500, report.deduplicatedBytes)
        assertTrue(report.monthlyCostCents > 0)
        assertTrue(report.summaryLine().contains("acc-1"))
    }

    @Test
    fun `growth forecast and quota exhaustion`() {
        val samples =
            listOf(
                Fixtures.NOW - 30 * Fixtures.DAY to 1_000_000L,
                Fixtures.NOW - 15 * Fixtures.DAY to 1_500_000L,
                Fixtures.NOW to 2_000_000L,
            )
        val forecast =
            UsageAccounting.forecastBytes(
                samples,
                Fixtures.NOW + 30 * Fixtures.DAY,
            )
        assertNotNull(forecast)
        assertTrue(forecast!! in 2_900_000..3_100_000, "forecast $forecast")
        val days = UsageAccounting.daysUntilQuota(samples, 4_000_000, Fixtures.NOW)
        assertNotNull(days)
        assertTrue(days!! in 55..65, "days $days")
        assertNull(UsageAccounting.forecastBytes(listOf(samples.first()), Fixtures.NOW))
        val flat =
            listOf(
                Fixtures.NOW - 10 * Fixtures.DAY to 1000L,
                Fixtures.NOW to 1000L,
            )
        assertNull(UsageAccounting.daysUntilQuota(flat, 2000, Fixtures.NOW))
        assertEquals(
            1210L,
            UsageAccounting.compoundProjection(1000, 0.10, 2),
        )
    }

    @Test
    fun `eviction planner prefers large idle derived`() {
        val original =
            Fixtures.asset(
                id = "orig",
                sizeBytes = 5_000_000_000,
                lastAccessedAtMs = Fixtures.NOW - Fixtures.DAY,
                accessCount = 100,
            )
        val proxy =
            Fixtures.asset(
                id = "proxy",
                name = "proxy.mp4",
                hashSeed = 2,
                role = AssetRole.PROXY,
                parentId = original.id,
                sizeBytes = 500_000_000,
                lastAccessedAtMs = Fixtures.NOW - 300 * Fixtures.DAY,
                accessCount = 0,
            )
        val pinned =
            Fixtures.asset(
                id = "pinned",
                name = "p.mp4",
                hashSeed = 3,
                pinned = true,
                sizeBytes = 9_000_000_000,
            )
        assertTrue(
            EvictionPlanner.score(proxy, Fixtures.NOW) >
                EvictionPlanner.score(original, Fixtures.NOW),
        )
        assertEquals(
            Double.NEGATIVE_INFINITY,
            EvictionPlanner.score(pinned, Fixtures.NOW),
        )
        val plan =
            EvictionPlanner.planEviction(
                listOf(original, proxy, pinned),
                400_000_000,
                Fixtures.NOW,
            )
        assertEquals(listOf("proxy"), plan.map { it.id.value })
        // Originals excluded unless allowed.
        val planAll =
            EvictionPlanner.planEviction(
                listOf(original, proxy),
                6_000_000_000,
                Fixtures.NOW,
                allowOriginals = true,
            )
        assertEquals(2, planAll.size)
        assertTrue(
            EvictionPlanner.planEviction(listOf(proxy), 0, Fixtures.NOW).isEmpty(),
        )
    }

    @Test
    fun `restore estimates`() {
        val asset = Fixtures.asset(sizeBytes = 10L * 1024 * 1024 * 1024)
        val hot = RestorePlanner.estimate(asset, null)
        assertEquals(0.0, hot.retrievalCostCents, 0.001)
        val cold =
            RestorePlanner.estimate(
                asset,
                TierPlacement(asset.id, StorageTier.COLD, Fixtures.NOW),
            )
        assertTrue(cold.retrievalCostCents > 0)
        assertTrue(cold.waitMs > hot.waitMs)
        val blocking =
            RestorePlanner.blockingRestores(
                listOf(asset),
                mapOf(asset.id to TierPlacement(asset.id, StorageTier.ARCHIVE, Fixtures.NOW)),
            )
        assertEquals(1, blocking.size)
        assertTrue(
            RestorePlanner.blockingRestores(listOf(asset), emptyMap()).isEmpty(),
        )
    }
}
