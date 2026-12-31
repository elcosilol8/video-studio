package com.rotalex.videostudio.core.engine.androidapp

/**
 * Render queue model: job lifecycle, priority scheduling, progress,
 * pause/resume/cancel, chunk checkpoints and completion handling.
 *
 * Execution itself (frames, encode) belongs to the engine; this model is
 * the queue the Android app shows and the policy the foreground service /
 * WorkManager adapter follows. All transitions are pure.
 */
public enum class RenderPriority(
    public val weight: Int,
) {
    BACKGROUND(0),
    NORMAL(1),
    HIGH(2),
    URGENT(3),
}

public enum class RenderTarget {
    LOCAL_DEVICE,
    CLOUD,
}

public data class RenderSpec(
    public val widthPx: Int,
    public val heightPx: Int,
    public val fps: Int,
    public val durationMs: Long,
    public val codec: String = "h264",
    public val bitrateKbps: Int? = null,
    public val includeAudio: Boolean = true,
    public val watermark: Boolean = false,
) {
    init {
        require(widthPx in 16..7680) { "width out of range" }
        require(heightPx in 16..4320) { "height out of range" }
        require(fps in 1..120) { "fps out of range" }
        require(durationMs > 0) { "duration must be positive" }
        require(widthPx % 2 == 0 && heightPx % 2 == 0) { "dimensions must be even for codecs" }
    }

    public val totalFrames: Long get() = durationMs * fps / 1_000
    public val megapixels: Double get() = widthPx.toDouble() * heightPx / 1_000_000.0
    public val isVertical: Boolean get() = heightPx > widthPx

    /** Rough output size when no explicit bitrate is set. */
    public val estimatedOutputBytes: Long
        get() {
            val kbps = bitrateKbps ?: defaultBitrateKbps()
            return Bytes.forBitrate(kbps * 1_000L, durationMs / 1_000.0)
        }

    public fun defaultBitrateKbps(): Int {
        val base =
            when {
                heightPx <= 480 -> 1_200
                heightPx <= 720 -> 2_500
                heightPx <= 1080 -> 5_000
                heightPx <= 1440 -> 9_000
                else -> 16_000
            }
        val fpsFactor = if (fps > 30) 1.5 else 1.0
        return (base * fpsFactor).toInt()
    }

    /** Relative cost units for scheduling/thermal budgeting. */
    public val costUnits: Double
        get() = totalFrames * megapixels * if (codec == "h265" || codec == "av1") 1.8 else 1.0

    public fun label(): String = "$widthPx×$heightPx · ${fps}fps"
}

public enum class RenderPhase {
    QUEUED,
    PREPARING,
    RENDERING_FRAMES,
    ENCODING,
    MUXING_AUDIO,
    UPLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

public data class RenderJob(
    public val id: RenderJobId,
    public val accountId: AccountId,
    public val projectId: ProjectId,
    public val videoId: VideoId,
    public val title: String,
    public val spec: RenderSpec,
    public val target: RenderTarget = RenderTarget.LOCAL_DEVICE,
    public val priority: RenderPriority = RenderPriority.NORMAL,
    public val phase: RenderPhase = RenderPhase.QUEUED,
    public val framesDone: Long = 0,
    public val createdAtMs: EpochMs = 0,
    public val startedAtMs: EpochMs? = null,
    public val finishedAtMs: EpochMs? = null,
    public val attempts: Int = 0,
    public val lastError: String? = null,
    public val outputUri: String? = null,
    public val outputBytes: Long? = null,
    /** Frame index of the last durable checkpoint, for resume. */
    public val checkpointFrame: Long = 0,
    public val pausedByUser: Boolean = false,
    public val notifyOnComplete: Boolean = true,
) {
    public val isActive: Boolean
        get() = phase in ACTIVE_PHASES
    public val isTerminal: Boolean
        get() =
            phase == RenderPhase.COMPLETED ||
                phase == RenderPhase.FAILED ||
                phase == RenderPhase.CANCELLED
    public val isRunning: Boolean
        get() =
            phase == RenderPhase.PREPARING ||
                phase == RenderPhase.RENDERING_FRAMES ||
                phase == RenderPhase.ENCODING ||
                phase == RenderPhase.MUXING_AUDIO ||
                phase == RenderPhase.UPLOADING

    public val progress: Progress
        get() =
            when (phase) {
                RenderPhase.QUEUED -> Progress.ZERO
                RenderPhase.PREPARING -> Progress(0.02)
                RenderPhase.RENDERING_FRAMES ->
                    Progress(0.02 + 0.83 * frameFraction)
                RenderPhase.ENCODING -> Progress(0.85 + 0.10 * frameFraction)
                RenderPhase.MUXING_AUDIO -> Progress(0.96)
                RenderPhase.UPLOADING -> Progress(0.98)
                RenderPhase.PAUSED -> Progress(0.02 + 0.83 * frameFraction)
                RenderPhase.COMPLETED -> Progress.DONE
                RenderPhase.FAILED, RenderPhase.CANCELLED ->
                    Progress(0.02 + 0.83 * frameFraction)
            }

    public val frameFraction: Double
        get() =
            if (spec.totalFrames <= 0) {
                0.0
            } else {
                (framesDone.toDouble() / spec.totalFrames).coerceIn(0.0, 1.0)
            }

    /** Estimated remaining time from observed frame rate; null if unknown. */
    public fun etaMs(nowMs: EpochMs): Long? {
        val started = startedAtMs ?: return null
        if (framesDone <= 0 || !isRunning) return null
        val elapsed = nowMs - started
        if (elapsed <= 0) return null
        val framesPerMs = framesDone.toDouble() / elapsed
        val remaining = spec.totalFrames - framesDone
        if (remaining <= 0) return 0
        return (remaining / framesPerMs).toLong()
    }

    public fun elapsedMs(nowMs: EpochMs): Long {
        val started = startedAtMs ?: return 0
        val end = finishedAtMs ?: nowMs
        return (end - started).coerceAtLeast(0)
    }

    public companion object {
        public val ACTIVE_PHASES: Set<RenderPhase> =
            setOf(
                RenderPhase.QUEUED,
                RenderPhase.PREPARING,
                RenderPhase.RENDERING_FRAMES,
                RenderPhase.ENCODING,
                RenderPhase.MUXING_AUDIO,
                RenderPhase.UPLOADING,
                RenderPhase.PAUSED,
            )
    }
}

public data class RenderQueueState(
    public val jobs: List<RenderJob> = emptyList(),
    public val maxConcurrentLocal: Int = 1,
    public val maxConcurrentCloud: Int = 3,
    public val pausedAll: Boolean = false,
) {
    public val activeJobs: List<RenderJob> get() = jobs.filter { it.isActive }
    public val runningJobs: List<RenderJob> get() = jobs.filter { it.isRunning }
    public val queuedJobs: List<RenderJob>
        get() = jobs.filter { it.phase == RenderPhase.QUEUED }
    public val completedJobs: List<RenderJob>
        get() =
            jobs
                .filter { it.phase == RenderPhase.COMPLETED }
                .sortedByDescending { it.finishedAtMs ?: 0 }
    public val failedJobs: List<RenderJob>
        get() = jobs.filter { it.phase == RenderPhase.FAILED }

    public fun job(id: RenderJobId): RenderJob? = jobs.firstOrNull { it.id == id }

    public fun jobsForVideo(videoId: VideoId): List<RenderJob> =
        jobs
            .filter { it.videoId == videoId }
            .sortedByDescending { it.createdAtMs }

    public fun latestForVideo(videoId: VideoId): RenderJob? = jobsForVideo(videoId).firstOrNull()

    /**
     * Scheduling order: priority first, then oldest first. URGENT jobs jump
     * the queue but never preempt a running job (checkpoint cost).
     */
    public fun schedulingOrder(): List<RenderJob> =
        queuedJobs.sortedWith(
            compareByDescending<RenderJob> { it.priority.weight }
                .thenBy { it.createdAtMs }
                .thenBy { it.id.value },
        )

    /** Jobs that may start now given concurrency limits and global pause. */
    public fun startableJobs(constraints: RenderConstraints): List<RenderJob> {
        if (pausedAll) return emptyList()
        val runningLocal = runningJobs.count { it.target == RenderTarget.LOCAL_DEVICE }
        val runningCloud = runningJobs.count { it.target == RenderTarget.CLOUD }
        var localSlots = (maxConcurrentLocal - runningLocal).coerceAtLeast(0)
        var cloudSlots = (maxConcurrentCloud - runningCloud).coerceAtLeast(0)
        val startable = ArrayList<RenderJob>()
        for (job in schedulingOrder()) {
            when (job.target) {
                RenderTarget.LOCAL_DEVICE -> {
                    if (localSlots <= 0) continue
                    if (!constraints.allowLocalRender(job).allowed) continue
                    localSlots--
                    startable += job
                }
                RenderTarget.CLOUD -> {
                    if (cloudSlots <= 0) continue
                    if (!constraints.allowCloudSubmit(job).allowed) continue
                    cloudSlots--
                    startable += job
                }
            }
        }
        return startable
    }

    public fun totalQueuedCostUnits(): Double = queuedJobs.sumOf { it.spec.costUnits }

    public fun estimatedQueuedOutputBytes(): Long = activeJobs.sumOf { it.spec.estimatedOutputBytes }

    internal fun replace(job: RenderJob): RenderQueueState = copy(jobs = jobs.map { if (it.id == job.id) job else it })

    internal fun add(job: RenderJob): RenderQueueState = copy(jobs = jobs + job)

    internal fun remove(id: RenderJobId): RenderQueueState = copy(jobs = jobs.filterNot { it.id == id })
}

public sealed interface RenderIntent {
    public data class Enqueue(
        public val job: RenderJob,
    ) : RenderIntent

    public data class StartJob(
        public val id: RenderJobId,
        public val atMs: EpochMs,
    ) : RenderIntent

    public data class PhaseChanged(
        public val id: RenderJobId,
        public val phase: RenderPhase,
        public val atMs: EpochMs,
    ) : RenderIntent

    public data class FramesProgress(
        public val id: RenderJobId,
        public val framesDone: Long,
        public val checkpointFrame: Long,
    ) : RenderIntent

    public data class PauseJob(
        public val id: RenderJobId,
        public val byUser: Boolean,
    ) : RenderIntent

    public data class ResumeJob(
        public val id: RenderJobId,
        public val atMs: EpochMs,
    ) : RenderIntent

    public data class CancelJob(
        public val id: RenderJobId,
        public val atMs: EpochMs,
    ) : RenderIntent

    public data class JobCompleted(
        public val id: RenderJobId,
        public val outputUri: String,
        public val outputBytes: Long,
        public val atMs: EpochMs,
    ) : RenderIntent

    public data class JobFailed(
        public val id: RenderJobId,
        public val error: AppError,
        public val atMs: EpochMs,
    ) : RenderIntent

    public data class RetryJob(
        public val id: RenderJobId,
        public val atMs: EpochMs,
    ) : RenderIntent

    public data class SetPriority(
        public val id: RenderJobId,
        public val priority: RenderPriority,
    ) : RenderIntent

    public data object PauseAll : RenderIntent

    public data object ResumeAll : RenderIntent

    public data class ClearFinished(
        public val keepLatest: Int = 20,
    ) : RenderIntent

    public data class RemoveJob(
        public val id: RenderJobId,
    ) : RenderIntent

    public data class ProcessRecovered(
        public val atMs: EpochMs,
    ) : RenderIntent
}

public sealed interface RenderEffect {
    public data class StartWorker(
        public val job: RenderJob,
    ) : RenderEffect

    public data class StopWorker(
        public val id: RenderJobId,
    ) : RenderEffect

    public data class PersistQueue(
        public val state: RenderQueueState,
    ) : RenderEffect

    public data class NotifyCompleted(
        public val job: RenderJob,
    ) : RenderEffect

    public data class NotifyFailed(
        public val job: RenderJob,
    ) : RenderEffect

    public data class UpdateForegroundNotification(
        public val summary: RenderSummary,
    ) : RenderEffect

    public data class ShowError(
        public val error: AppError,
    ) : RenderEffect
}

/** Summary for the foreground-service notification. */
public data class RenderSummary(
    public val runningCount: Int,
    public val queuedCount: Int,
    public val overallProgress: Progress,
    public val headline: String,
)

public fun renderSummary(state: RenderQueueState): RenderSummary {
    val running = state.runningJobs
    val overall =
        if (running.isEmpty()) {
            Progress.ZERO
        } else {
            Progress(running.sumOf { it.progress.clamped } / running.size)
        }
    val headline =
        when {
            running.size == 1 -> "Rendering ${running.first().title} · ${running.first().progress.label()}"
            running.size > 1 -> "Rendering ${running.size} videos · ${overall.label()}"
            state.queuedJobs.isNotEmpty() -> "${state.queuedJobs.size} render(s) queued"
            else -> "No renders"
        }
    return RenderSummary(running.size, state.queuedJobs.size, overall, headline)
}

public object RenderReducer : Reducer<RenderQueueState, RenderIntent, RenderEffect> {
    override fun reduce(
        state: RenderQueueState,
        intent: RenderIntent,
    ): Reduction<RenderQueueState, RenderEffect> =
        when (intent) {
            is RenderIntent.Enqueue -> {
                if (state.job(intent.job.id) != null) {
                    Reduction(
                        state,
                        listOf(
                            RenderEffect.ShowError(
                                AppError.Conflict("duplicate render job"),
                            ),
                        ),
                    )
                } else {
                    val next = state.add(intent.job.copy(phase = RenderPhase.QUEUED))
                    Reduction(next, listOf(RenderEffect.PersistQueue(next)))
                }
            }

            is RenderIntent.StartJob -> {
                val job = state.job(intent.id)
                if (job == null || job.phase != RenderPhase.QUEUED) {
                    Reduction(state)
                } else {
                    val started =
                        job.copy(
                            phase = RenderPhase.PREPARING,
                            startedAtMs = intent.atMs,
                            attempts = job.attempts + 1,
                            lastError = null,
                        )
                    val next = state.replace(started)
                    Reduction(
                        next,
                        listOf(
                            RenderEffect.StartWorker(started),
                            RenderEffect.UpdateForegroundNotification(renderSummary(next)),
                            RenderEffect.PersistQueue(next),
                        ),
                    )
                }
            }

            is RenderIntent.PhaseChanged -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                if (!isValidPhaseTransition(job.phase, intent.phase)) {
                    Reduction(state)
                } else {
                    val next =
                        state.replace(
                            job.copy(
                                phase = intent.phase,
                                finishedAtMs =
                                    if (intent.phase == RenderPhase.COMPLETED ||
                                        intent.phase == RenderPhase.FAILED ||
                                        intent.phase == RenderPhase.CANCELLED
                                    ) {
                                        intent.atMs
                                    } else {
                                        job.finishedAtMs
                                    },
                            ),
                        )
                    Reduction(
                        next,
                        listOf(RenderEffect.UpdateForegroundNotification(renderSummary(next))),
                    )
                }
            }

            is RenderIntent.FramesProgress -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                if (!job.isRunning && job.phase != RenderPhase.PAUSED) {
                    Reduction(state)
                } else {
                    // Progress is monotonic: out-of-order worker reports never rewind.
                    val frames =
                        maxOf(job.framesDone, intent.framesDone)
                            .coerceAtMost(job.spec.totalFrames)
                    val checkpoint =
                        maxOf(job.checkpointFrame, intent.checkpointFrame)
                            .coerceAtMost(frames)
                    val next =
                        state.replace(
                            job.copy(framesDone = frames, checkpointFrame = checkpoint),
                        )
                    Reduction(
                        next,
                        listOf(RenderEffect.UpdateForegroundNotification(renderSummary(next))),
                    )
                }
            }

            is RenderIntent.PauseJob -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                if (!job.isRunning && job.phase != RenderPhase.QUEUED) {
                    Reduction(state)
                } else {
                    val next =
                        state.replace(
                            job.copy(phase = RenderPhase.PAUSED, pausedByUser = intent.byUser),
                        )
                    Reduction(
                        next,
                        listOf(
                            RenderEffect.StopWorker(intent.id),
                            RenderEffect.PersistQueue(next),
                        ),
                    )
                }
            }

            is RenderIntent.ResumeJob -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                if (job.phase != RenderPhase.PAUSED) {
                    Reduction(state)
                } else {
                    val next =
                        state.replace(
                            job.copy(phase = RenderPhase.QUEUED, pausedByUser = false),
                        )
                    Reduction(next, listOf(RenderEffect.PersistQueue(next)))
                }
            }

            is RenderIntent.CancelJob -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                if (job.isTerminal) {
                    Reduction(state)
                } else {
                    val next =
                        state.replace(
                            job.copy(phase = RenderPhase.CANCELLED, finishedAtMs = intent.atMs),
                        )
                    Reduction(
                        next,
                        listOf(
                            RenderEffect.StopWorker(intent.id),
                            RenderEffect.PersistQueue(next),
                            RenderEffect.UpdateForegroundNotification(renderSummary(next)),
                        ),
                    )
                }
            }

            is RenderIntent.JobCompleted -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                val completed =
                    job.copy(
                        phase = RenderPhase.COMPLETED,
                        framesDone = job.spec.totalFrames,
                        checkpointFrame = job.spec.totalFrames,
                        outputUri = intent.outputUri,
                        outputBytes = intent.outputBytes,
                        finishedAtMs = intent.atMs,
                        lastError = null,
                    )
                val next = state.replace(completed)
                val effects = ArrayList<RenderEffect>()
                effects += RenderEffect.PersistQueue(next)
                effects += RenderEffect.UpdateForegroundNotification(renderSummary(next))
                if (completed.notifyOnComplete) effects += RenderEffect.NotifyCompleted(completed)
                Reduction(next, effects)
            }

            is RenderIntent.JobFailed -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                val retryable = BackoffPolicy.RENDER.shouldRetry(job.attempts, intent.error)
                val failed =
                    job.copy(
                        phase = if (retryable) RenderPhase.QUEUED else RenderPhase.FAILED,
                        lastError = intent.error.code,
                        finishedAtMs = if (retryable) null else intent.atMs,
                        // Resume from checkpoint instead of frame zero.
                        framesDone = job.checkpointFrame,
                    )
                val next = state.replace(failed)
                val effects = ArrayList<RenderEffect>()
                effects += RenderEffect.PersistQueue(next)
                if (!retryable && failed.notifyOnComplete) {
                    effects += RenderEffect.NotifyFailed(failed)
                }
                Reduction(next, effects)
            }

            is RenderIntent.RetryJob -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                if (job.phase != RenderPhase.FAILED && job.phase != RenderPhase.CANCELLED) {
                    Reduction(state)
                } else {
                    val next =
                        state.replace(
                            job.copy(
                                phase = RenderPhase.QUEUED,
                                attempts = 0,
                                framesDone = job.checkpointFrame,
                                finishedAtMs = null,
                                lastError = null,
                            ),
                        )
                    Reduction(next, listOf(RenderEffect.PersistQueue(next)))
                }
            }

            is RenderIntent.SetPriority -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                if (job.isTerminal) {
                    Reduction(state)
                } else {
                    val next = state.replace(job.copy(priority = intent.priority))
                    Reduction(next, listOf(RenderEffect.PersistQueue(next)))
                }
            }

            RenderIntent.PauseAll -> {
                val next = state.copy(pausedAll = true)
                Reduction(
                    next,
                    state.runningJobs.map { RenderEffect.StopWorker(it.id) } +
                        RenderEffect.PersistQueue(next),
                )
            }

            RenderIntent.ResumeAll -> {
                val next = state.copy(pausedAll = false)
                Reduction(next, listOf(RenderEffect.PersistQueue(next)))
            }

            is RenderIntent.ClearFinished -> {
                val finished =
                    state.jobs
                        .filter { it.isTerminal }
                        .sortedByDescending { it.finishedAtMs ?: 0 }
                val keepIds = finished.take(intent.keepLatest).map { it.id }.toSet()
                val next =
                    state.copy(
                        jobs = state.jobs.filter { !it.isTerminal || it.id in keepIds },
                    )
                Reduction(next, listOf(RenderEffect.PersistQueue(next)))
            }

            is RenderIntent.RemoveJob -> {
                val job = state.job(intent.id) ?: return Reduction(state)
                if (job.isRunning) {
                    Reduction(
                        state,
                        listOf(
                            RenderEffect.ShowError(
                                AppError.Conflict("cancel the render before removing it"),
                            ),
                        ),
                    )
                } else {
                    val next = state.remove(intent.id)
                    Reduction(next, listOf(RenderEffect.PersistQueue(next)))
                }
            }

            is RenderIntent.ProcessRecovered -> {
                // Running jobs were interrupted by process death: requeue from
                // their checkpoint. User-paused jobs stay paused.
                var next = state
                for (job in state.jobs) {
                    if (job.isRunning) {
                        next =
                            next.replace(
                                job.copy(
                                    phase = RenderPhase.QUEUED,
                                    framesDone = job.checkpointFrame,
                                    startedAtMs = null,
                                ),
                            )
                    }
                }
                Reduction(next, listOf(RenderEffect.PersistQueue(next)))
            }
        }

    public fun isValidPhaseTransition(
        from: RenderPhase,
        to: RenderPhase,
    ): Boolean {
        if (from == to) return true
        return when (from) {
            RenderPhase.QUEUED ->
                to in
                    setOf(
                        RenderPhase.PREPARING,
                        RenderPhase.PAUSED,
                        RenderPhase.CANCELLED,
                    )
            RenderPhase.PREPARING ->
                to in
                    setOf(
                        RenderPhase.RENDERING_FRAMES,
                        RenderPhase.PAUSED,
                        RenderPhase.FAILED,
                        RenderPhase.CANCELLED,
                    )
            RenderPhase.RENDERING_FRAMES ->
                to in
                    setOf(
                        RenderPhase.ENCODING,
                        RenderPhase.PAUSED,
                        RenderPhase.FAILED,
                        RenderPhase.CANCELLED,
                    )
            RenderPhase.ENCODING ->
                to in
                    setOf(
                        RenderPhase.MUXING_AUDIO,
                        RenderPhase.UPLOADING,
                        RenderPhase.COMPLETED,
                        RenderPhase.PAUSED,
                        RenderPhase.FAILED,
                        RenderPhase.CANCELLED,
                    )
            RenderPhase.MUXING_AUDIO ->
                to in
                    setOf(
                        RenderPhase.UPLOADING,
                        RenderPhase.COMPLETED,
                        RenderPhase.FAILED,
                        RenderPhase.CANCELLED,
                    )
            RenderPhase.UPLOADING ->
                to in
                    setOf(
                        RenderPhase.COMPLETED,
                        RenderPhase.FAILED,
                        RenderPhase.CANCELLED,
                    )
            RenderPhase.PAUSED -> to in setOf(RenderPhase.QUEUED, RenderPhase.CANCELLED)
            RenderPhase.COMPLETED, RenderPhase.FAILED, RenderPhase.CANCELLED ->
                to == RenderPhase.QUEUED
        }
    }
}

/**
 * Chunk planning for resumable renders: split frames into checkpointed
 * chunks sized so a crash loses at most ~[targetChunkMs] of work.
 */
public data class RenderChunk(
    public val index: Int,
    public val startFrame: Long,
    public val endFrameExclusive: Long,
) {
    public val frameCount: Long get() = endFrameExclusive - startFrame
}

public fun planChunks(
    totalFrames: Long,
    framesPerChunk: Long,
    resumeFromFrame: Long = 0,
): List<RenderChunk> {
    require(totalFrames >= 0) { "negative frames" }
    require(framesPerChunk > 0) { "chunk size must be positive" }
    val start = resumeFromFrame.coerceIn(0, totalFrames)
    val chunks = ArrayList<RenderChunk>()
    var cursor = start
    var index = if (framesPerChunk == 0L) 0 else (start / framesPerChunk).toInt()
    while (cursor < totalFrames) {
        val end = minOf(cursor + framesPerChunk, totalFrames)
        chunks += RenderChunk(index, cursor, end)
        cursor = end
        index++
    }
    return chunks
}

/** Chooses chunk size from measured throughput, bounded to sane limits. */
public fun framesPerChunkFor(
    measuredFramesPerSecond: Double,
    targetChunkMs: Long = 10_000,
): Long {
    if (measuredFramesPerSecond <= 0) return 150
    val frames = (measuredFramesPerSecond * targetChunkMs / 1_000).toLong()
    return frames.coerceIn(30, 1_800)
}
