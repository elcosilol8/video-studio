package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.InMemoryCasStore
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.encode.ConcatStrategy
import com.rotalex.videostudio.core.engine.engine2.encode.EncodeProfile
import com.rotalex.videostudio.core.engine.engine2.encode.SegmentOutput
import com.rotalex.videostudio.core.engine.engine2.scheduler.CostEstimator
import com.rotalex.videostudio.core.engine.engine2.scheduler.FrameAnalysis
import com.rotalex.videostudio.core.engine.engine2.scheduler.OpCosts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RenderSessionTest {
    private fun setup(): Pair<EnginePipeline, RenderSession> {
        val store = InMemoryCasStore()
        val config = EngineConfig.default("2.0.0", cpuCores = 4, ramBytes = 8L * 1024 * 1024 * 1024)
        val pipeline = EnginePipeline(config, store)
        val renderer =
            ChunkRenderer { _, range ->
                Outcome.ok("chunk-${range.start}-${range.endExclusive}".toByteArray())
            }
        val encoder =
            SegmentEncoder { segment, _ ->
                Outcome.ok(
                    SegmentOutput(
                        segment = segment,
                        actualBytes = segment.frames * 4096,
                        actualFrames = segment.frames,
                        startsWithKeyframe = true,
                        codecParametersDigest = "params-digest",
                    ),
                )
            }
        return pipeline to RenderSession(pipeline, renderer, encoder)
    }

    private fun request(frames: Long = 600): RenderRequest {
        val template =
            EnginePipeline
                .template(
                    account = AccountId("cuenta-a"),
                    project = ProjectId("proyecto-1"),
                    density = Density.X1,
                    presetId = "preset-x",
                    presetVersion = 1,
                    paramsDigest = Hashing.sha256Hex("params"),
                    assetsDigest = Hashing.sha256Hex("assets"),
                    engineVersion = "2.0.0",
                    profile = EncodeProfile.H264_REEL,
                ).valueOrNull()!!
        return RenderRequest(
            account = AccountId("cuenta-a"),
            project = ProjectId("proyecto-1"),
            template = template,
            range = FrameRange(0, frames),
            label = "reel-1",
        )
    }

    @Test
    fun fullRenderThenFullReuse() {
        val (_, session) = setup()
        val first = session.run(request(), "manifest-1", LogicalTime(0)).valueOrNull()!!
        assertTrue(first.succeeded, first.render())
        assertEquals(600L, first.framesRendered)
        assertEquals(0L, first.framesReused)
        assertEquals(ConcatStrategy.STREAM_COPY, first.concatPlan?.strategy)
        assertTrue(first.checkpoint.isComplete)
        // Second run: everything from CAS, nothing rendered.
        val second = session.run(request(), "manifest-2", LogicalTime(100_000)).valueOrNull()!!
        assertTrue(second.succeeded, second.render())
        assertEquals(0L, second.framesRendered)
        assertEquals(600L, second.framesReused)
        assertEquals(first.chunkKeys.map { it.digest }, second.chunkKeys.map { it.digest })
    }

    @Test
    fun failingRendererFailsSession() {
        val store = InMemoryCasStore()
        val config = EngineConfig.default("2.0.0", 4, 8L * 1024 * 1024 * 1024)
        val pipeline = EnginePipeline(config, store)
        val session =
            RenderSession(
                pipeline,
                ChunkRenderer { _, _ -> Outcome.err(StateConflict("render", "ok", "boom")) },
                SegmentEncoder { _, _ -> Outcome.err(StateConflict("encode", "ok", "never")) },
            )
        val result = session.run(request(frames = 120), "m-fail", LogicalTime(0))
        assertFalse(result.isOk)
    }

    @Test
    fun costEstimatorHotFrames() {
        val estimator =
            CostEstimator.uniform(
                FrameRange(0, 300),
                layers = 3,
                effects = 1,
                particles = 2000,
                glyphs = 50,
            )
        val base = estimator.costOf(10)
        assertTrue(base > 1.0)
        val withCuts =
            CostEstimator.withSceneCuts(
                FrameRange(0, 300),
                cuts = setOf(100L, 200L),
                base = FrameAnalysis(0, 3, 1, 2000, 50, false, false),
            )
        assertTrue(withCuts.costOf(100) > withCuts.costOf(101))
        val hot = withCuts.hotFrames(FrameRange(0, 300), topN = 2)
        assertEquals(setOf(100L, 200L), hot.map { it.first }.toSet())
        val calibrated =
            OpCosts.fromCalibration(
                mapOf("composite" to 2.0, "blur" to 10.0, "text" to 0.4),
            )
        assertEquals(5.0, calibrated.blurMultiplier, 1e-9)
    }
}
