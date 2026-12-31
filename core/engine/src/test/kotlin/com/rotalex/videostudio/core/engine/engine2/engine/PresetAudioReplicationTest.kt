package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.AlphaMode
import com.rotalex.videostudio.core.engine.engine2.cas.Canvas
import com.rotalex.videostudio.core.engine.engine2.cas.CasEntryMeta
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyComponents
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyV2
import com.rotalex.videostudio.core.engine.engine2.cas.ChunkKind
import com.rotalex.videostudio.core.engine.engine2.cas.ColorSpace
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.cas.NodeInventory
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.cas.QueueEta
import com.rotalex.videostudio.core.engine.engine2.cas.ReplicationPlanner
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.encode.AudioPlanner
import com.rotalex.videostudio.core.engine.engine2.encode.AudioTrackPlan
import com.rotalex.videostudio.core.engine.engine2.encode.TrackRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PresetContractTest {
    private val contract =
        PresetContract(
            presetId = "titulo-grande",
            version = 1,
            params =
                listOf(
                    ParamSpec("titulo", ParamType.STRING, required = true, maxLength = 60),
                    ParamSpec("color", ParamType.COLOR, defaultValue = "#ffc300"),
                    ParamSpec("escala", ParamType.DOUBLE, defaultValue = "1.0", minValue = 0.5, maxValue = 3.0),
                    ParamSpec("estilo", ParamType.ENUM, defaultValue = "neon", allowedValues = listOf("neon", "poster")),
                    ParamSpec("repeticiones", ParamType.INT, defaultValue = "1", minValue = 1.0, maxValue = 10.0),
                ),
        )

    @Test
    fun validateFillsDefaultsAndDigests() {
        val validated = contract.validate(mapOf("titulo" to "Hola")).valueOrNull()!!
        assertEquals("#FFC300", validated.values["color"])
        assertEquals("1", validated.values["escala"])
        assertTrue("color" in validated.appliedDefaults)
        // Same effective params, different spelling: same digest.
        val other =
            contract
                .validate(
                    mapOf("titulo" to "Hola", "escala" to "1.00", "color" to "#FFC300"),
                ).valueOrNull()!!
        assertEquals(validated.digest, other.digest)
    }

    @Test
    fun unknownAndInvalidRejected() {
        assertFalse(contract.validate(mapOf("titulo" to "x", "inventado" to "1")).isOk)
        assertFalse(contract.validate(emptyMap()).isOk) // missing required
        assertFalse(contract.validate(mapOf("titulo" to "x", "escala" to "99")).isOk)
        assertFalse(contract.validate(mapOf("titulo" to "x", "estilo" to "brillo")).isOk)
        assertFalse(contract.validate(mapOf("titulo" to "x", "color" to "rojo")).isOk)
        assertFalse(contract.validate(mapOf("titulo" to "x".repeat(61))).isOk)
    }

    @Test
    fun compatibilityChecks() {
        val v2Compatible =
            contract.copy(
                version = 2,
                params = contract.params + ParamSpec("subtitulo", ParamType.STRING, defaultValue = ""),
            )
        assertTrue(contract.compatibilityWith(v2Compatible).isEmpty())
        val v2Breaking =
            contract.copy(
                version = 2,
                params = contract.params.filter { it.name != "estilo" },
            )
        assertTrue(contract.compatibilityWith(v2Breaking).isNotEmpty())
        val registry = PresetRegistry()
        registry.register(contract)
        registry.register(v2Compatible)
        assertEquals(2, registry.latest("titulo-grande")?.version)
    }
}

class AudioPlanTest {
    @Test
    fun duckingEnvelopeShape() {
        val music = AudioTrackPlan("music", TrackRole.MUSIC, 0, 60_000, -20.0, -3.0)
        val envelope =
            AudioPlanner.duckingEnvelope(
                music,
                listOf(10_000L..20_000L, 30_000L..40_000L),
            )
        assertEquals(0.0, AudioPlanner.gainAt(envelope, 0), 1e-9)
        assertEquals(-12.0, AudioPlanner.gainAt(envelope, 15_000), 1e-9)
        assertEquals(0.0, AudioPlanner.gainAt(envelope, 25_000), 1e-9)
        assertEquals(-12.0, AudioPlanner.gainAt(envelope, 35_000), 1e-9)
        assertEquals(0.0, AudioPlanner.gainAt(envelope, 60_000), 1e-9)
    }

    @Test
    fun normalizationToMinus14() {
        val tracks =
            listOf(
                AudioTrackPlan("voice", TrackRole.VOICE, 0, 60_000, -20.0, -8.0),
            )
        val plan = AudioPlanner.normalization(tracks)
        assertEquals(-20.0, plan.combinedLufs, 0.5)
        assertEquals(6.0, plan.masterGainDb, 0.5)
        assertFalse(plan.limitedByPeak)
        val hot = listOf(AudioTrackPlan("voice", TrackRole.VOICE, 0, 60_000, -20.0, -0.5))
        val hotPlan = AudioPlanner.normalization(hot)
        assertTrue(hotPlan.limitedByPeak)
        assertTrue(hotPlan.predictedPeakDb <= -1.0 + 1e-9)
    }

    @Test
    fun validateMixCatchesProblems() {
        val tracks =
            listOf(
                AudioTrackPlan("voice", TrackRole.VOICE, 0, 60_000, -16.0, -3.0),
                AudioTrackPlan("music", TrackRole.MUSIC, 0, 70_000, -15.0, -2.0),
            )
        val problems = AudioPlanner.validateMix(tracks, totalDurationMillis = 60_000)
        assertTrue(problems.any { it.contains("beyond duration") })
        assertTrue(problems.any { it.contains("voice only") })
    }
}

class ReplicationTest {
    private fun meta(
        account: String,
        start: Long,
        size: Long,
    ): CasEntryMeta {
        val key =
            CasKeyV2(
                CasKeyComponents(
                    AccountId(account),
                    ProjectId("p1"),
                    ChunkKind.FRAMES,
                    Density.X1,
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
        return CasEntryMeta(
            key,
            Hashing.sha256Hex("bytes-$start"),
            size,
            LogicalTime(0),
            LogicalTime(0),
            0,
            0,
            0,
            emptySet(),
        )
    }

    @Test
    fun planTransfersMissingOnly() {
        val metas = listOf(meta("cuenta-a", 0, 100), meta("cuenta-a", 60, 100), meta("cuenta-b", 0, 100))
        val source = NodeInventory("node-1", metas.map { it.key.digest }.toSet())
        val target = NodeInventory("node-2", setOf(metas[0].key.digest))
        val plan = ReplicationPlanner.plan(metas, source, target)
        assertEquals(2, plan.transfers.size)
        assertEquals(200L, plan.totalBytes)
        assertFalse(plan.alreadyConverged)
        val converged =
            ReplicationPlanner.plan(
                metas,
                source,
                NodeInventory("node-2", source.digests),
            )
        assertTrue(converged.alreadyConverged)
        assertTrue(ReplicationPlanner.converged(source, NodeInventory("n2", source.digests)))
    }

    @Test
    fun accountScopeAndBudget() {
        val metas = listOf(meta("cuenta-a", 0, 100), meta("cuenta-b", 0, 100))
        val source = NodeInventory("node-1", metas.map { it.key.digest }.toSet())
        val target = NodeInventory("node-2", emptySet(), allowedAccounts = setOf("cuenta-a"))
        val plan = ReplicationPlanner.plan(metas, source, target)
        assertEquals(1, plan.transfers.size)
        assertEquals(1, plan.skippedByAccountScope)
        val budgeted =
            ReplicationPlanner.plan(
                metas,
                source,
                NodeInventory("node-2", emptySet()),
                byteBudget = 150,
            )
        assertEquals(1, budgeted.transfers.size)
    }

    @Test
    fun inventoryRootStable() {
        val a = setOf("aaa", "bbb", "ccc")
        val b = setOf("ccc", "aaa", "bbb")
        assertEquals(ReplicationPlanner.inventoryRoot(a), ReplicationPlanner.inventoryRoot(b))
        assertFalse(
            ReplicationPlanner.inventoryRoot(a) == ReplicationPlanner.inventoryRoot(a + "ddd"),
        )
    }

    @Test
    fun queueEta() {
        val jobs =
            listOf(
                Triple("j1", "cuenta-a", 600L),
                Triple("j2", "cuenta-b", 600L),
                Triple("j3", "cuenta-a", 600L),
            )
        val etas = QueueEta.estimate(jobs, millisPerFrame = 10.0, workers = 2, now = LogicalTime(0))
        assertEquals(0L, etas[0].estimatedStartMillis)
        assertEquals(6000L, etas[0].estimatedFinishMillis)
        assertEquals(0L, etas[1].estimatedStartMillis)
        assertEquals(6000L, etas[2].estimatedStartMillis)
        assertEquals(12000L, etas[2].estimatedFinishMillis)
    }
}
