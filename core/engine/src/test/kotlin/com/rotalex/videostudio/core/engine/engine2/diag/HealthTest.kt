package com.rotalex.videostudio.core.engine.engine2.diag

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.AlphaMode
import com.rotalex.videostudio.core.engine.engine2.cas.Canvas
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyComponents
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyV2
import com.rotalex.videostudio.core.engine.engine2.cas.ChunkKind
import com.rotalex.videostudio.core.engine.engine2.cas.ColorSpace
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.cas.InMemoryCasStore
import com.rotalex.videostudio.core.engine.engine2.cas.LegacyGate
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.encode.EncodePool
import com.rotalex.videostudio.core.engine.engine2.encode.EncodePoolConfig
import com.rotalex.videostudio.core.engine.engine2.kernel.KernelRegistry
import com.rotalex.videostudio.core.engine.engine2.kernel.KernelSpec
import com.rotalex.videostudio.core.engine.engine2.scheduler.FairnessTracker
import com.rotalex.videostudio.core.engine.engine2.scheduler.ReservationLedger
import com.rotalex.videostudio.core.engine.engine2.scheduler.ResourceVector
import com.rotalex.videostudio.core.engine.engine2.scheduler.Scheduler
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HealthTest {
    private fun key(): CasKeyV2 =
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

    @Test
    fun healthyEngineReport() {
        val store = InMemoryCasStore()
        store.put(key(), ByteArray(100), LogicalTime(0))
        val ledger = ReservationLedger(ResourceVector(4, 8_000_000_000, 2))
        val scheduler = Scheduler(ledger, FairnessTracker())
        val pool = EncodePool(EncodePoolConfig.DEFAULT)
        val gate = LegacyGate()
        val kernels = KernelRegistry()
        kernels.register(KernelSpec("blur", 1, "blur", 100, 100, 1800))
        val report =
            EngineDiagnostics.check(
                now = LogicalTime(1000),
                casStats = store.stats(),
                casByteBudget = 1_000_000,
                scheduler = scheduler,
                ledger = ledger,
                encodePool = pool,
                legacyGate = gate,
                kernelRegistry = kernels,
            )
        assertTrue(report.healthy, report.render())
        assertTrue(report.render().contains("cas_within_budget"))
    }

    @Test
    fun unhealthyWhenLegacyAttemptedOrOverBudget() {
        val store = InMemoryCasStore()
        store.put(key(), ByteArray(100), LogicalTime(0))
        val ledger = ReservationLedger(ResourceVector(4, 8_000_000_000, 2))
        val gate = LegacyGate()
        gate.admit("cas1:viejo", "producer-x", LogicalTime(0))
        val report =
            EngineDiagnostics.check(
                now = LogicalTime(1000),
                casStats = store.stats(),
                casByteBudget = 50,
                scheduler = Scheduler(ledger, FairnessTracker()),
                ledger = ledger,
                encodePool = EncodePool(EncodePoolConfig.DEFAULT),
                legacyGate = gate,
                kernelRegistry = KernelRegistry(),
            )
        assertFalse(report.healthy)
        val failed = report.invariants.filter { !it.ok }.map { it.name }
        assertTrue("cas_within_budget" in failed)
        assertTrue("no_legacy_keys" in failed)
    }
}
