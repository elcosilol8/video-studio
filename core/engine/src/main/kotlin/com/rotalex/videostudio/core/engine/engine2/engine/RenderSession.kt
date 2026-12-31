package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyV2
import com.rotalex.videostudio.core.engine.engine2.cas.RenderManifest
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.encode.ConcatPlan
import com.rotalex.videostudio.core.engine.engine2.encode.ConcatPlanner
import com.rotalex.videostudio.core.engine.engine2.encode.EncodeSegment
import com.rotalex.videostudio.core.engine.engine2.encode.SegmentOutput
import com.rotalex.videostudio.core.engine.engine2.scheduler.TaskState

/**
 * End-to-end render session: drives a [RenderRequest] through plan ->
 * schedule -> execute (via caller-supplied chunk renderer) -> CAS store
 * -> encode segments -> concat plan -> manifest, with checkpointing.
 *
 * This is the integration seam the repo wiring implements with real
 * render/encode processes; here the executor is a function, so the whole
 * flow is testable deterministically.
 */

fun interface ChunkRenderer {
    /** Render one chunk range; returns encoded chunk bytes. */
    fun render(
        request: RenderRequest,
        range: FrameRange,
    ): Outcome<ByteArray>
}

fun interface SegmentEncoder {
    fun encode(
        segment: EncodeSegment,
        chunkKeys: List<CasKeyV2>,
    ): Outcome<SegmentOutput>
}

data class SessionResult(
    val request: RenderRequest,
    val plan: RenderPlan,
    val chunkKeys: List<CasKeyV2>,
    val concatPlan: ConcatPlan?,
    val manifest: RenderManifest?,
    val framesRendered: Long,
    val framesReused: Long,
    val checkpoint: Checkpoint,
) {
    val succeeded: Boolean get() = manifest != null && concatPlan != null

    fun render(): String =
        buildString {
            append(plan.render())
            appendLine(
                "session rendered=$framesRendered reused=$framesReused chunks=${chunkKeys.size} " +
                    "manifest=${manifest?.id} concat=${concatPlan?.strategy}",
            )
        }
}

class RenderSession(
    private val pipeline: EnginePipeline,
    private val chunkRenderer: ChunkRenderer,
    private val segmentEncoder: SegmentEncoder,
) {
    /**
     * Run a render to completion (synchronous model). [now] advances by
     * [tickMillis] per scheduler round; all time is logical.
     */
    fun run(
        request: RenderRequest,
        manifestId: String,
        startAt: LogicalTime,
        tickMillis: Long = 1000,
        maxRounds: Int = 10_000,
    ): Outcome<SessionResult> {
        val plan = pipeline.plan(request)
        val templateDigest = Hashing.sha256Hex(request.template.canonical())
        var checkpoint =
            Checkpoint(
                jobLabel = request.label,
                account = request.account,
                project = request.project,
                templateDigest = templateDigest,
                totalRange = request.range,
                completedChunks = emptyMap(),
                createdAt = startAt,
                updatedAt = startAt,
            )
        // Already-cached ranges count as completed from the start.
        for (range in plan.coveredRanges) {
            val key = pipeline.chunkKey(request, range)
            checkpoint = checkpoint.withChunk(key.digest, range, startAt)
        }

        val jobIds =
            when (val submitted = pipeline.submit(plan, startAt)) {
                is Outcome.Ok -> submitted.value
                is Outcome.Err -> return Outcome.err(submitted.error)
            }

        var now = startAt
        var framesRendered = 0L
        var rounds = 0
        val renderedRanges = mutableListOf<FrameRange>()
        while (rounds++ < maxRounds) {
            val allDone = jobIds.all { (pipeline.jobProgress(it) ?: 0.0) >= 1.0 }
            if (allDone) break
            val dispatched = pipeline.tick(now, maxDispatch = 64)
            if (dispatched.isEmpty()) {
                now += tickMillis
                continue
            }
            for (taskId in dispatched) {
                val task = pipeline.scheduler.task(taskId) ?: continue
                if (task.state != TaskState.RUNNING) continue
                when (val rendered = chunkRenderer.render(request, task.chunk.range)) {
                    is Outcome.Ok -> {
                        val stored = pipeline.storeChunk(request, task.chunk.range, rendered.value, now)
                        if (stored is Outcome.Err) return Outcome.err(stored.error)
                        val key = stored.valueOrNull()!!
                        checkpoint = checkpoint.withChunk(key.digest, task.chunk.range, now)
                        renderedRanges += task.chunk.range
                        framesRendered += task.chunk.frames
                        pipeline.completeTask(taskId, now)
                    }
                    is Outcome.Err -> {
                        pipeline.failTask(taskId, rendered.error.toString(), now)
                    }
                }
            }
            now += tickMillis
        }
        val failedJobs =
            jobIds.filter {
                pipeline.scheduler.job(it)?.state ==
                    com.rotalex.videostudio.core.engine.engine2.scheduler.JobState.FAILED
            }
        if (failedJobs.isNotEmpty()) {
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.StateConflict(
                    "render_session",
                    "jobs done",
                    "failed jobs $failedJobs",
                ),
            )
        }

        // Collect every chunk key covering the range: rendered + reused,
        // with exact stored ranges from the CAS index.
        val chunkRanges = pipeline.storedChunkRanges(request)
        val chunkKeys = chunkRanges.map { pipeline.chunkKey(request, it) }

        // Encode segments and plan concatenation.
        val segmentOutputs = mutableListOf<SegmentOutput>()
        for (segment in plan.segments) {
            when (val encoded = segmentEncoder.encode(segment, chunkKeys)) {
                is Outcome.Ok -> segmentOutputs += encoded.value
                is Outcome.Err -> return Outcome.err(encoded.error)
            }
        }
        val concatPlan =
            when (val planned = ConcatPlanner.plan(segmentOutputs, request.range)) {
                is Outcome.Ok -> planned.value
                is Outcome.Err -> return Outcome.err(planned.error)
            }
        val manifest =
            when (
                val registered = pipeline.registerManifest(manifestId, request, chunkRanges, now)
            ) {
                is Outcome.Ok -> registered.value
                is Outcome.Err -> return Outcome.err(registered.error)
            }
        return Outcome.ok(
            SessionResult(
                request = request,
                plan = plan,
                chunkKeys = chunkKeys,
                concatPlan = concatPlan,
                manifest = manifest,
                framesRendered = framesRendered,
                framesReused = plan.framesReused,
                checkpoint = checkpoint,
            ),
        )
    }
}
