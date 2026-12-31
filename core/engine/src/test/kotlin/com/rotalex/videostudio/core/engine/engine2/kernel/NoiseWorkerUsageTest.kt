package com.rotalex.videostudio.core.engine.engine2.kernel

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.ActivityLedger
import com.rotalex.videostudio.core.engine.engine2.cas.AlphaMode
import com.rotalex.videostudio.core.engine.engine2.cas.Canvas
import com.rotalex.videostudio.core.engine.engine2.cas.CasEntryMeta
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyComponents
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyV2
import com.rotalex.videostudio.core.engine.engine2.cas.ChunkKind
import com.rotalex.videostudio.core.engine.engine2.cas.ColorSpace
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.cas.RenderActivity
import com.rotalex.videostudio.core.engine.engine2.cas.UsageAccounting
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.engine.WorkerCapabilities
import com.rotalex.videostudio.core.engine.engine2.engine.WorkerRegistry
import com.rotalex.videostudio.core.engine.engine2.engine.WorkerStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class NoiseWorkerUsageTest {
    @Test
    fun noiseDeterministicAndBounded() {
        val seed = NoiseFields.seedFrom("fondo-neon")
        repeat(100) { i ->
            val x = i * 0.37
            val y = i * 0.91
            assertEquals(NoiseFields.fbm(x, y, seed), NoiseFields.fbm(x, y, seed), 0.0)
            assertTrue(NoiseFields.fbm(x, y, seed) in 0.0..1.0)
            assertTrue(abs(NoiseFields.perlin(x, y, seed)) <= 1.5)
            assertTrue(NoiseFields.ridged(x, y, seed) in 0.0..1.0)
            assertTrue(NoiseFields.warpedFbm(x, y, seed) in 0.0..1.0)
        }
        // Different seed, different field.
        assertFalse(
            NoiseFields.fbm(1.5, 2.5, seed) == NoiseFields.fbm(1.5, 2.5, seed + 1),
        )
    }

    @Test
    fun noiseContinuity() {
        val seed = 42L
        var previous = NoiseFields.valueNoise(0.0, 0.0, seed)
        for (i in 1..100) {
            val value = NoiseFields.valueNoise(i * 0.01, 0.0, seed)
            assertTrue(abs(value - previous) < 0.1, "discontinuity at $i")
            previous = value
        }
    }

    @Test
    fun voronoiCells() {
        val result = NoiseFields.voronoi(3.3, 4.7, 7L)
        assertTrue(result.f1 <= result.f2)
        assertTrue(result.f1 >= 0.0)
        val again = NoiseFields.voronoi(3.3, 4.7, 7L)
        assertEquals(result.cellId, again.cellId)
        val image = NoiseFields.renderField(32, 32, 0.1) { x, y -> NoiseFields.fbm(x, y, 1L) }
        assertEquals(32, image.width)
    }

    @Test
    fun workerLifecycleAndReaping() {
        val registry = WorkerRegistry(heartbeatTimeoutMillis = 5000, expectedEngineVersion = "2.0.0")
        val caps = WorkerCapabilities(cpuSlots = 4, memoryBytes = 8_000_000_000, encodeSlots = 2)
        assertFalse(registry.register(caps, "1.0.0", LogicalTime(0)).isOk) // version skew
        val worker = registry.register(caps, "2.0.0", LogicalTime(0)).valueOrNull()!!
        assertEquals(WorkerStatus.READY, worker.status)
        assertEquals(4, registry.totalCapacity().cpuSlots)
        assertTrue(registry.assignTask(worker.id, "task-1", LogicalTime(100)).isOk)
        assertFalse(registry.assignTask(worker.id, "task-2", LogicalTime(100)).isOk)
        assertTrue(registry.completeTask(worker.id, success = true, LogicalTime(2000)).isOk)
        assertEquals(1L, registry.worker(worker.id)?.completedTasks)
        // Heartbeat expiry reaps.
        val dead = registry.reapDead(LogicalTime(20_000))
        assertEquals(1, dead.size)
        assertEquals(WorkerStatus.DEAD, registry.worker(worker.id)?.status)
        assertFalse(registry.heartbeat(worker.id, LogicalTime(21_000)).isOk)
        assertEquals(0, registry.totalCapacity().cpuSlots)
    }

    private fun meta(
        account: String,
        start: Long,
        size: Long,
        density: Density = Density.X1,
    ): CasEntryMeta {
        val key =
            CasKeyV2(
                CasKeyComponents(
                    AccountId(account),
                    ProjectId("p1"),
                    ChunkKind.FRAMES,
                    density,
                    Canvas.VERTICAL_1080,
                    start,
                    start + 60,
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
        return CasEntryMeta(key, Hashing.sha256Hex("b$start"), size, LogicalTime(0), LogicalTime(0), 0, 0, 0, emptySet())
    }

    @Test
    fun usageAccountingPerAccount() {
        val metas =
            listOf(
                meta("cuenta-a", 0, 100),
                meta("cuenta-a", 60, 200, Density.X2),
                meta("cuenta-b", 0, 50),
            )
        val usage = UsageAccounting.perAccount(metas)
        assertEquals(2, usage.size)
        val a = usage.first { it.account == "cuenta-a" }
        assertEquals(300L, a.storageBytes)
        assertEquals(100L, a.bytesByDensity["d1_1"])
        assertEquals(200L, a.bytesByDensity["d2_1"])
        assertEquals(120L, a.framesStored)
        val growth = UsageAccounting.growth(metas.take(1), metas)
        assertEquals(200L, growth["cuenta-a"])
        assertEquals(50L, growth["cuenta-b"])
    }

    @Test
    fun activityLedgerHitRate() {
        val ledger = ActivityLedger()
        val account = AccountId("cuenta-a")
        ledger.record(RenderActivity(account, LogicalTime(1000), 300, 300, 5000, 1_000_000))
        ledger.record(RenderActivity(account, LogicalTime(2000), 100, 500, 2000, 1_000_000))
        ledger.record(RenderActivity(AccountId("otra"), LogicalTime(2000), 999, 0, 1, 1))
        val summary = ledger.summarize(account, LogicalTime(0), LogicalTime(10_000))
        assertEquals(2, summary.renders)
        assertEquals(400L, summary.framesRendered)
        assertEquals(800L, summary.framesReused)
        assertEquals(800.0 / 1200.0, summary.cacheHitRate, 1e-9)
        assertEquals(7.0, summary.encodeSeconds, 1e-9)
    }
}
