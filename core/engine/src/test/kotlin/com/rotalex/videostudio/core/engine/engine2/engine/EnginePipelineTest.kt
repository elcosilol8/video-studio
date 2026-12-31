package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.InMemoryCasStore
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.encode.EncodeProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EnginePipelineTest {
    private fun pipeline(): Pair<EnginePipeline, InMemoryCasStore> {
        val store = InMemoryCasStore()
        val config = EngineConfig.default("2.0.0", cpuCores = 4, ramBytes = 8L * 1024 * 1024 * 1024)
        return EnginePipeline(config, store) to store
    }

    private fun request(
        account: String = "cuenta-a",
        density: Density = Density.X1,
        frames: Long = 600,
    ): RenderRequest {
        val template =
            EnginePipeline
                .template(
                    account = AccountId(account),
                    project = ProjectId("proyecto-1"),
                    density = density,
                    presetId = "preset-x",
                    presetVersion = 1,
                    paramsDigest = Hashing.sha256Hex("params"),
                    assetsDigest = Hashing.sha256Hex("assets"),
                    engineVersion = "2.0.0",
                    profile = EncodeProfile.H264_REEL,
                ).valueOrNull()!!
        return RenderRequest(
            account = AccountId(account),
            project = ProjectId("proyecto-1"),
            template = template,
            range = FrameRange(0, frames),
            label = "reel-1",
        )
    }

    @Test
    fun configDefaultsAreValid() {
        val config = EngineConfig.default("2.0.0", 8, 16L * 1024 * 1024 * 1024)
        assertEquals(emptyList<String>(), config.validate())
        assertTrue(config.splitPolicy.maxChunks > 1)
        assertTrue(EngineConfig.ci("2.0.0").validate().isEmpty())
    }

    @Test
    fun planReusesCachedChunks() {
        val (pipeline, _) = pipeline()
        val req = request()
        val firstPlan = pipeline.plan(req)
        assertEquals(0L, firstPlan.framesReused)
        assertEquals(600L, firstPlan.framesToRender)
        // Store half the chunks.
        pipeline.storeChunk(req, FrameRange(0, 60), ByteArray(100), LogicalTime(0))
        pipeline.storeChunk(req, FrameRange(60, 120), ByteArray(100), LogicalTime(0))
        pipeline.storeChunk(req, FrameRange(120, 180), ByteArray(100), LogicalTime(0))
        pipeline.storeChunk(req, FrameRange(180, 240), ByteArray(100), LogicalTime(0))
        pipeline.storeChunk(req, FrameRange(240, 300), ByteArray(100), LogicalTime(0))
        val secondPlan = pipeline.plan(req)
        assertEquals(300L, secondPlan.framesReused)
        assertEquals(300L, secondPlan.framesToRender)
        assertEquals(0.5, secondPlan.reuseFraction, 1e-9)
        assertFalse(secondPlan.fullyCached)
    }

    @Test
    fun noReuseAcrossAccountOrDensity() {
        val (pipeline, _) = pipeline()
        val reqA = request(account = "cuenta-a")
        pipeline.storeChunk(reqA, FrameRange(0, 600), ByteArray(100), LogicalTime(0))
        assertTrue(pipeline.plan(reqA).fullyCached)
        val reqB = request(account = "cuenta-b")
        assertEquals(0L, pipeline.plan(reqB).framesReused)
        val req2x = request(account = "cuenta-a", density = Density.X2)
        assertEquals(0L, pipeline.plan(req2x).framesReused)
    }

    @Test
    fun submitAndDriveToCompletion() {
        val (pipeline, _) = pipeline()
        val req = request(frames = 300)
        val plan = pipeline.plan(req)
        val jobIds = pipeline.submit(plan, LogicalTime(0)).valueOrNull()!!
        assertEquals(1, jobIds.size)
        var now = LogicalTime(0)
        var guard = 0
        while ((pipeline.jobProgress(jobIds.first()) ?: 0.0) < 1.0 && guard++ < 50) {
            val dispatched = pipeline.tick(now, maxDispatch = 4)
            assertTrue(dispatched.isNotEmpty())
            dispatched.forEach { pipeline.completeTask(it, now) }
            now += 1000
        }
        assertEquals(1.0, pipeline.jobProgress(jobIds.first())!!, 1e-9)
    }

    @Test
    fun manifestProtectsChunksFromGc() {
        val (pipeline, store) = pipeline()
        val req = request(frames = 120)
        pipeline.storeChunk(req, FrameRange(0, 60), ByteArray(100), LogicalTime(0))
        pipeline.storeChunk(req, FrameRange(60, 120), ByteArray(100), LogicalTime(0))
        val manifest =
            pipeline.registerManifest(
                "m1",
                req,
                listOf(FrameRange(0, 60), FrameRange(60, 120)),
                LogicalTime(0),
            )
        assertTrue(manifest.isOk)
        val report = pipeline.maybeCollectGarbage(LogicalTime(10_000_000), dryRun = false, force = true)
        assertEquals(0, report?.removedDigests?.size)
        assertEquals(2, store.stats().entries)
    }

    @Test
    fun legacyKeyAdmissionRejected() {
        val (pipeline, _) = pipeline()
        val result = pipeline.admitExternalKey("cas1:old-key", "producer-x", LogicalTime(0))
        assertFalse(result.isOk)
        assertEquals("legacy_key_rejected", result.errorOrNull()?.code)
        assertTrue(pipeline.renderStatus(LogicalTime(0)).contains("legacy"))
    }

    @Test
    fun checkpointResumeLifecycle() {
        val templateDigest = Hashing.sha256Hex("template")
        var checkpoint =
            Checkpoint(
                jobLabel = "reel-1",
                account = AccountId("cuenta-a"),
                project = ProjectId("proyecto-1"),
                templateDigest = templateDigest,
                totalRange = FrameRange(0, 600),
                completedChunks = emptyMap(),
                createdAt = LogicalTime(0),
                updatedAt = LogicalTime(0),
            )
        checkpoint = checkpoint.withChunk(Hashing.sha256Hex("c1"), FrameRange(0, 300), LogicalTime(1000))
        val encoded = checkpoint.encode()
        val decoded = Checkpoint.decode(encoded)
        assertEquals(checkpoint, decoded)
        val plan = ResumePlanner.plan(encoded, templateDigest, FrameRange(0, 600))
        assertEquals(ResumeDecision.RESUME, plan.decision)
        assertEquals(listOf(FrameRange(300, 600)), plan.remainingRanges)
        assertEquals(300L, plan.reusedFrames)
        // Identity change: no reuse.
        val changed = ResumePlanner.plan(encoded, Hashing.sha256Hex("other"), FrameRange(0, 600))
        assertEquals(ResumeDecision.REJECT_IDENTITY_CHANGED, changed.decision)
        // Corruption: no reuse.
        val corrupt = ResumePlanner.plan(encoded.replace("reel-1", "reel-2"), templateDigest, FrameRange(0, 600))
        assertEquals(ResumeDecision.REJECT_CORRUPT, corrupt.decision)
        // No checkpoint: fresh.
        assertEquals(
            ResumeDecision.START_FRESH_NO_CHECKPOINT,
            ResumePlanner.plan(null, templateDigest, FrameRange(0, 600)).decision,
        )
    }

    @Test
    fun renderGraphCriticalPathAndSimulation() {
        val graph = RenderGraph.reelGraph(frames = 1800, paramsDigest = Hashing.sha256Hex("p"))
        val (path, cost) = graph.criticalPath()
        assertTrue(path.contains("composite"))
        assertTrue(path.contains("encode"))
        assertTrue(cost > 0)
        val single = graph.simulate(workers = 1)
        val parallel = graph.simulate(workers = 4)
        assertTrue(parallel.makespan <= single.makespan)
        assertEquals(graph.nodes().size, parallel.assignments.size)
        assertFalse(graph.addEdge("mux", "decode").isOk)
    }

    @Test
    fun sceneEvalSeekDeterministic() {
        val layer = LayerSpec.fadeInOut("title", FrameRange(0, 300), fadeFrames = 30)
        assertEquals(0.0, layer.stateAt(0).opacity, 1e-9)
        assertEquals(1.0, layer.stateAt(150).opacity, 1e-9)
        assertTrue(layer.isVisibleAt(150))
        assertFalse(layer.isVisibleAt(400))
        val scene = SceneSpec("s1", FrameRange(0, 300), listOf(layer))
        assertEquals(1, scene.visibleLayersAt(150).size)
        val particles =
            ParticleSystem(
                seed = 42,
                count = 100,
                originX = 540.0,
                originY = 960.0,
                spread = 5.0,
                gravityPerFrame = 0.1,
                lifeFrames = 90,
                startFrame = 0,
            )
        val atFrame50a = particles.particlesAt(50)
        val atFrame50b = particles.particlesAt(50)
        assertEquals(atFrame50a, atFrame50b)
        assertTrue(atFrame50a.isNotEmpty())
        assertTrue(atFrame50a.all { it.alpha in 0.0..1.0 })
    }

    @Test
    fun eventLogSequences() {
        val log = EventLog(maxEvents = 3)
        repeat(5) { log.append(LogicalTime(it.toLong()), "kind", "subject-$it") }
        assertEquals(3, log.all().size)
        assertEquals(2L, log.droppedCount())
        assertEquals(5L, log.lastSequence())
        assertEquals(1, log.bySubject("subject-4").size)
    }
}
