package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RenderQueueTest {
    private fun queueWith(vararg jobs: RenderJob): RenderQueueState {
        var state = RenderQueueState()
        for (job in jobs) {
            state = RenderReducer.reduce(state, RenderIntent.Enqueue(job)).state
        }
        return state
    }

    private val goodConditions =
        DeviceConditions(
            batteryPercent = 90,
            charging = true,
            freeStorageBytes = 10 * Bytes.GB,
            connectivity = ConnectivityState.Online(Transport.WIFI, metered = false),
        )

    @Test
    fun `spec math frames bitrate and size`() {
        val spec = Fixtures.spec(durationMs = 60_000)
        assertEquals(1_800, spec.totalFrames)
        assertTrue(spec.isVertical)
        assertTrue(spec.estimatedOutputBytes > 0)
        assertEquals("1080×1920 · 30fps", spec.label())
        val uhd = RenderSpec(3840, 2160, 60, 10_000)
        assertTrue(uhd.defaultBitrateKbps() > spec.defaultBitrateKbps())
    }

    @Test
    fun `scheduling order is priority then age`() {
        val state =
            queueWith(
                Fixtures.job(RenderJobId("job-low"), priority = RenderPriority.BACKGROUND),
                Fixtures.job(
                    RenderJobId("job-urgent"),
                    priority = RenderPriority.URGENT,
                    createdAtMs = Fixtures.NOW + 5_000,
                ),
                Fixtures.job(
                    RenderJobId("job-normal-old"),
                    createdAtMs = Fixtures.NOW - 5_000,
                ),
            )
        assertEquals(
            listOf("job-urgent", "job-normal-old", "job-low"),
            state.schedulingOrder().map { it.id.value },
        )
    }

    @Test
    fun `concurrency limits gate startable jobs`() {
        val state =
            queueWith(
                Fixtures.job(RenderJobId("job-1")),
                Fixtures.job(RenderJobId("job-2")),
                Fixtures.job(
                    RenderJobId("job-cloud"),
                    target = RenderTarget.CLOUD,
                ),
            )
        val startable = state.startableJobs(RenderConstraints(goodConditions))
        // One local slot + cloud slot.
        assertEquals(2, startable.size)
        assertTrue(startable.any { it.target == RenderTarget.CLOUD })
    }

    @Test
    fun `job lifecycle progress pause resume complete`() {
        var state = queueWith(Fixtures.job())
        var reduction =
            RenderReducer.reduce(
                state,
                RenderIntent.StartJob(Fixtures.jobId, Fixtures.NOW),
            )
        state = reduction.state
        assertTrue(reduction.effects.any { it is RenderEffect.StartWorker })
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.PhaseChanged(
                        Fixtures.jobId,
                        RenderPhase.RENDERING_FRAMES,
                        Fixtures.NOW,
                    ),
                ).state
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.FramesProgress(Fixtures.jobId, framesDone = 900, checkpointFrame = 900),
                ).state
        val halfway = state.job(Fixtures.jobId)!!
        assertEquals(0.5, halfway.frameFraction, 0.001)
        assertTrue(halfway.progress.percent in 40..50)

        // Out-of-order progress never rewinds.
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.FramesProgress(Fixtures.jobId, framesDone = 100, checkpointFrame = 100),
                ).state
        assertEquals(900, state.job(Fixtures.jobId)!!.framesDone)

        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.PauseJob(Fixtures.jobId, byUser = true),
                ).state
        assertEquals(RenderPhase.PAUSED, state.job(Fixtures.jobId)!!.phase)
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.ResumeJob(Fixtures.jobId, Fixtures.NOW),
                ).state
        assertEquals(RenderPhase.QUEUED, state.job(Fixtures.jobId)!!.phase)

        reduction =
            RenderReducer.reduce(
                state,
                RenderIntent.JobCompleted(
                    Fixtures.jobId,
                    "file:///out.mp4",
                    12 * Bytes.MB,
                    Fixtures.NOW + 60_000,
                ),
            )
        state = reduction.state
        assertEquals(RenderPhase.COMPLETED, state.job(Fixtures.jobId)!!.phase)
        assertTrue(reduction.effects.any { it is RenderEffect.NotifyCompleted })
        assertEquals(100, state.job(Fixtures.jobId)!!.progress.percent)
    }

    @Test
    fun `invalid phase transitions are ignored`() {
        assertFalse(
            RenderReducer.isValidPhaseTransition(
                RenderPhase.QUEUED,
                RenderPhase.COMPLETED,
            ),
        )
        assertTrue(
            RenderReducer.isValidPhaseTransition(
                RenderPhase.ENCODING,
                RenderPhase.COMPLETED,
            ),
        )
        var state = queueWith(Fixtures.job())
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.PhaseChanged(Fixtures.jobId, RenderPhase.COMPLETED, Fixtures.NOW),
                ).state
        assertEquals(RenderPhase.QUEUED, state.job(Fixtures.jobId)!!.phase)
    }

    @Test
    fun `retryable failure requeues from checkpoint`() {
        var state = queueWith(Fixtures.job())
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.StartJob(Fixtures.jobId, Fixtures.NOW),
                ).state
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.PhaseChanged(
                        Fixtures.jobId,
                        RenderPhase.RENDERING_FRAMES,
                        Fixtures.NOW,
                    ),
                ).state
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.FramesProgress(Fixtures.jobId, 1_200, 1_000),
                ).state
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.JobFailed(
                        Fixtures.jobId,
                        AppError.Internal("encoder died"),
                        Fixtures.NOW,
                    ),
                ).state
        val job = state.job(Fixtures.jobId)!!
        assertEquals(RenderPhase.QUEUED, job.phase)
        assertEquals(1_000, job.framesDone) // checkpoint, not zero, not 1200
    }

    @Test
    fun `permanent failure notifies and retry resets attempts`() {
        var state = queueWith(Fixtures.job())
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.StartJob(Fixtures.jobId, Fixtures.NOW),
                ).state
        val reduction =
            RenderReducer.reduce(
                state,
                RenderIntent.JobFailed(
                    Fixtures.jobId,
                    AppError.Validation("spec", "bad codec"),
                    Fixtures.NOW,
                ),
            )
        state = reduction.state
        assertEquals(RenderPhase.FAILED, state.job(Fixtures.jobId)!!.phase)
        assertTrue(reduction.effects.any { it is RenderEffect.NotifyFailed })
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.RetryJob(Fixtures.jobId, Fixtures.NOW),
                ).state
        assertEquals(RenderPhase.QUEUED, state.job(Fixtures.jobId)!!.phase)
        assertEquals(0, state.job(Fixtures.jobId)!!.attempts)
    }

    @Test
    fun `process recovery requeues running but keeps user pause`() {
        var state =
            queueWith(
                Fixtures.job(RenderJobId("job-run")),
                Fixtures.job(RenderJobId("job-paused")),
            )
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.StartJob(RenderJobId("job-run"), Fixtures.NOW),
                ).state
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.PhaseChanged(
                        RenderJobId("job-run"),
                        RenderPhase.RENDERING_FRAMES,
                        Fixtures.NOW,
                    ),
                ).state
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.FramesProgress(RenderJobId("job-run"), 500, 450),
                ).state
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.PauseJob(RenderJobId("job-paused"), byUser = true),
                ).state

        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.ProcessRecovered(Fixtures.NOW + 10_000),
                ).state
        assertEquals(RenderPhase.QUEUED, state.job(RenderJobId("job-run"))!!.phase)
        assertEquals(450, state.job(RenderJobId("job-run"))!!.framesDone)
        assertEquals(RenderPhase.PAUSED, state.job(RenderJobId("job-paused"))!!.phase)
    }

    @Test
    fun `eta from observed frame rate`() {
        val job =
            Fixtures.job().copy(
                phase = RenderPhase.RENDERING_FRAMES,
                framesDone = 900,
                startedAtMs = Fixtures.NOW,
            )
        // 900 frames in 30s -> remaining 900 frames = another 30s.
        assertEquals(30_000, job.etaMs(Fixtures.NOW + 30_000))
        assertEquals(null, Fixtures.job().etaMs(Fixtures.NOW))
    }

    @Test
    fun `chunk planning covers range from checkpoint`() {
        val chunks = planChunks(totalFrames = 1_000, framesPerChunk = 300)
        assertEquals(4, chunks.size)
        assertEquals(1_000, chunks.sumOf { it.frameCount })
        val resumed = planChunks(1_000, 300, resumeFromFrame = 600)
        assertEquals(600, resumed.first().startFrame)
        assertEquals(400, resumed.sumOf { it.frameCount })
        assertTrue(planChunks(0, 300).isEmpty())
        assertEquals(150, framesPerChunkFor(0.0))
        assertTrue(framesPerChunkFor(30.0) in 30..1_800)
    }

    @Test
    fun `summary headline and overall progress`() {
        var state = queueWith(Fixtures.job())
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.StartJob(Fixtures.jobId, Fixtures.NOW),
                ).state
        val summary = renderSummary(state)
        assertEquals(1, summary.runningCount)
        assertTrue(summary.headline.contains("Launch teaser"))
        assertEquals("No renders", renderSummary(RenderQueueState()).headline)
    }

    @Test
    fun `clear finished keeps latest`() {
        var state = RenderQueueState()
        repeat(5) { index ->
            val id = RenderJobId("job-$index")
            state = RenderReducer.reduce(state, RenderIntent.Enqueue(Fixtures.job(id))).state
            state =
                RenderReducer
                    .reduce(
                        state,
                        RenderIntent.JobCompleted(id, "file:///o.mp4", 1_000, Fixtures.NOW + index),
                    ).state
        }
        state =
            RenderReducer
                .reduce(
                    state,
                    RenderIntent.ClearFinished(keepLatest = 2),
                ).state
        assertEquals(2, state.jobs.size)
    }
}

class RenderConstraintsTest {
    private fun constraints(
        conditions: DeviceConditions,
        policy: RenderPolicy = RenderPolicy(),
    ): RenderConstraints = RenderConstraints(conditions, policy)

    @Test
    fun `battery and charging gates`() {
        val job = Fixtures.job()
        val lowBattery =
            DeviceConditions(
                batteryPercent = 10,
                charging = false,
                freeStorageBytes = 10 * Bytes.GB,
            )
        val decision = constraints(lowBattery).allowLocalRender(job)
        assertFalse(decision.allowed)
        assertTrue(decision.reasons.contains("battery_below_floor"))

        val charging = lowBattery.copy(charging = true)
        assertTrue(constraints(charging).allowLocalRender(job).allowed)

        val requireCharging = RenderPolicy(requireCharging = true)
        val onBattery =
            DeviceConditions(
                batteryPercent = 90,
                charging = false,
                freeStorageBytes = 10 * Bytes.GB,
            )
        assertFalse(constraints(onBattery, requireCharging).allowLocalRender(job).allowed)
    }

    @Test
    fun `thermal gates pause heavy work`() {
        val job = Fixtures.job()
        val hot =
            DeviceConditions(
                batteryPercent = 90,
                charging = true,
                thermal = ThermalState.SEVERE,
                freeStorageBytes = 10 * Bytes.GB,
            )
        assertFalse(constraints(hot).allowLocalRender(job).allowed)
        val critical = hot.copy(thermal = ThermalState.CRITICAL)
        assertFalse(constraints(critical).shouldPauseRunning(job).allowed)
        assertEquals(
            ThermalState.SEVERE,
            ThermalState.fromAndroidStatus(3),
        )
        assertEquals(ThermalState.MODERATE, ThermalState.fromAndroidStatus(99))
    }

    @Test
    fun `storage gate accounts output plus headroom`() {
        val job = Fixtures.job()
        val tight =
            DeviceConditions(
                batteryPercent = 90,
                charging = true,
                freeStorageBytes = 100 * Bytes.MB,
            )
        val decision = constraints(tight).allowLocalRender(job)
        assertFalse(decision.allowed)
        assertTrue(decision.reasons.contains("insufficient_storage"))
    }

    @Test
    fun `cloud submit follows network policy`() {
        val job = Fixtures.job(target = RenderTarget.CLOUD)
        val offline =
            DeviceConditions(
                batteryPercent = 90,
                charging = true,
                connectivity = ConnectivityState.Offline(),
            )
        assertFalse(constraints(offline).allowCloudSubmit(job).allowed)
        val wifi =
            offline.copy(
                connectivity = ConnectivityState.Online(Transport.WIFI, metered = false),
            )
        assertTrue(constraints(wifi).allowCloudSubmit(job).allowed)
    }

    @Test
    fun `work specs carry unique names constraints and tags`() {
        val spec = renderWorkSpec(Fixtures.job(), RenderPolicy(requireCharging = true))
        assertEquals("render-job-1", spec.uniqueName)
        assertTrue(spec.requiresCharging)
        assertTrue(spec.tags.contains("render"))
        val urgent =
            renderWorkSpec(
                Fixtures.job(priority = RenderPriority.URGENT),
                RenderPolicy(),
            )
        assertTrue(urgent.expedited)
        val sync = syncWorkSpec(Fixtures.accountId, NetworkPreferences(syncOnMetered = false))
        assertEquals(NetworkRequirement.UNMETERED, sync.requiresNetwork)
    }

    @Test
    fun `execution mode chooses foreground service for long renders`() {
        val job = Fixtures.job()
        assertEquals(
            ExecutionMode.IN_PROCESS,
            executionModeFor(job, estimatedDurationMs = 5_000, appInForeground = true),
        )
        assertEquals(
            ExecutionMode.FOREGROUND_SERVICE,
            executionModeFor(job, estimatedDurationMs = 120_000, appInForeground = false),
        )
        assertEquals(
            ExecutionMode.WORK_MANAGER,
            executionModeFor(
                Fixtures.job(target = RenderTarget.CLOUD),
                estimatedDurationMs = 120_000,
                appInForeground = true,
            ),
        )
    }

    @Test
    fun `device profile suggests cloud when local impossible`() {
        val profile = DeviceProfile(maxEncodeHeightPx = 1080)
        assertFalse(profile.canRenderLocally(Fixtures.spec()).allowed)
        assertEquals(
            RenderTarget.CLOUD,
            profile.suggestTarget(
                Fixtures.spec(),
                DeviceConditions(batteryPercent = 90, charging = true),
            ),
        )
        val capable = DeviceProfile()
        assertEquals(
            RenderTarget.LOCAL_DEVICE,
            capable.suggestTarget(
                Fixtures.spec(),
                DeviceConditions(batteryPercent = 90, charging = true),
            ),
        )
        assertEquals(
            RenderTarget.CLOUD,
            capable.suggestTarget(
                Fixtures.spec(),
                DeviceConditions(batteryPercent = 15, charging = false),
            ),
        )
    }
}
