package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * End-to-end flows across subsystems, driven through the root store the
 * same way the Android shell will drive it.
 */
class IntegrationFlowTest {
    private fun signedInStore(): Store<AppState, AppIntent, AppEffect> {
        val initial =
            AppState(
                nav = NavState.initial(signedIn = false, onboardingDone = true),
                onboardingDone = true,
            )
        val store = createAppStore(initial, nowMs = { Fixtures.NOW })
        store.dispatch(
            AppIntent.SessionChanged(
                SessionEvent.SignInSucceeded(
                    Fixtures.account(),
                    Fixtures.tokens(),
                    Fixtures.NOW,
                ),
            ),
        )
        store.drainEffects()
        return store
    }

    @Test
    fun `offline edit queues then syncs on reconnect`() {
        val store = signedInStore()
        // Go offline and edit: mutation queues, banner shows.
        store.dispatch(
            AppIntent.ConnectivityChanged(
                ConnectivityState.Offline(Fixtures.NOW),
                Fixtures.NOW,
            ),
        )
        store.dispatch(
            AppIntent.SyncIntent(SyncIntent.Enqueue(Fixtures.mutation())),
        )
        assertEquals(1, store.state.pendingSyncCount)
        assertTrue(store.state.isOffline)
        assertEquals(
            "Offline · 1 change(s) waiting",
            syncStatusLabel(store.state.sync, store.state.connectivity),
        )

        // Reconnect: push starts automatically.
        store.dispatch(
            AppIntent.ConnectivityChanged(
                ConnectivityState.Online(Transport.WIFI, metered = false),
                Fixtures.NOW + 60_000,
            ),
        )
        assertEquals(SyncPhase.PUSHING, store.state.sync.phase)
        val pushEffect =
            store
                .drainEffects()
                .filterIsInstance<AppEffect.SyncEffectOut>()
                .map { it.effect }
                .filterIsInstance<SyncEffect.PushBatch>()
                .first()
        assertEquals(1, pushEffect.mutations.size)

        // Server acks, pull completes: fully synced.
        store.dispatch(
            AppIntent.SyncIntent(
                SyncIntent.PushVerdicts(
                    listOf(PushVerdict.Acked(OperationId("op-1"), 4)),
                    Fixtures.NOW + 61_000,
                ),
            ),
        )
        store.dispatch(
            AppIntent.SyncIntent(
                SyncIntent.PullCompleted("cursor-1", Fixtures.NOW + 62_000),
            ),
        )
        assertEquals(SyncPhase.IDLE, store.state.sync.phase)
        assertEquals(0, store.state.pendingSyncCount)
        assertEquals(0, store.state.badgeFor(Tab.PROJECTS))
    }

    @Test
    fun `deep link to editor while signed out resumes after sign in`() {
        val initial =
            AppState(
                nav = NavState.initial(signedIn = false, onboardingDone = true),
                onboardingDone = true,
            )
        val store = createAppStore(initial, nowMs = { Fixtures.NOW })
        store.dispatch(
            AppIntent.DeepLinkReceived(
                "https://videostudio.app/p/prj-1/v/vid-1/edit?t=8000",
            ),
        )
        assertTrue(store.state.nav.current is Destination.SignIn)
        store.dispatch(
            AppIntent.SessionChanged(
                SessionEvent.SignInSucceeded(
                    Fixtures.account(),
                    Fixtures.tokens(),
                    Fixtures.NOW,
                ),
            ),
        )
        val current = store.state.nav.current
        assertTrue(current is Destination.Editor)
        assertEquals(8_000, (current as Destination.Editor).startMs)
    }

    @Test
    fun `render lifecycle with constraints notifications and badge`() {
        val store = signedInStore()
        store.dispatch(
            AppIntent.NotificationIntent(
                NotificationIntent.PermissionChanged(NotificationPermission.GRANTED),
            ),
        )
        // Queue a render; badge shows it.
        store.dispatch(AppIntent.RenderIntent(RenderIntent.Enqueue(Fixtures.job())))
        assertEquals(1, store.state.badgeFor(Tab.RENDERS))

        // Constraints allow it on Wi-Fi + charging.
        val conditions =
            DeviceConditions(
                batteryPercent = 80,
                charging = true,
                freeStorageBytes = 20 * Bytes.GB,
                connectivity = ConnectivityState.Online(Transport.WIFI, metered = false),
            )
        val startable =
            store.state.renderQueue.startableJobs(
                RenderConstraints(conditions),
            )
        assertEquals(listOf(Fixtures.jobId), startable.map { it.id })

        // Run it to completion through the store.
        store.dispatch(
            AppIntent.RenderIntent(RenderIntent.StartJob(Fixtures.jobId, Fixtures.NOW)),
        )
        store.dispatch(
            AppIntent.RenderIntent(
                RenderIntent.PhaseChanged(
                    Fixtures.jobId,
                    RenderPhase.RENDERING_FRAMES,
                    Fixtures.NOW,
                ),
            ),
        )
        store.dispatch(
            AppIntent.RenderIntent(
                RenderIntent.FramesProgress(Fixtures.jobId, 1_800, 1_800),
            ),
        )
        val completionEffects =
            run {
                store.drainEffects()
                store.dispatch(
                    AppIntent.RenderIntent(
                        RenderIntent.JobCompleted(
                            Fixtures.jobId,
                            "file:///out.mp4",
                            40 * Bytes.MB,
                            Fixtures.NOW + 90_000,
                        ),
                    ),
                )
                store.drainEffects()
            }
        assertEquals(0, store.state.badgeFor(Tab.RENDERS))
        val notify =
            completionEffects
                .filterIsInstance<AppEffect.RenderEffectOut>()
                .map { it.effect }
                .filterIsInstance<RenderEffect.NotifyCompleted>()
                .first()
        // The shell turns that into a notification through the policy.
        val spec = NotificationFactory.renderCompleted(notify.job, Fixtures.NOW)
        store.dispatch(
            AppIntent.NotificationIntent(
                NotificationIntent.Post(
                    spec,
                    minuteOfDay = 12 * 60,
                    appInForeground = false,
                    nowMs = Fixtures.NOW + 91_000,
                    accountId = Fixtures.accountId,
                ),
            ),
        )
        assertEquals(1, store.state.badgeFor(Tab.HOME))
        assertEquals(1, store.state.notifications.unreadCount)
    }

    @Test
    fun `session expiry mid work keeps local queue and asks sign in`() {
        val store = signedInStore()
        store.dispatch(
            AppIntent.SyncIntent(SyncIntent.Enqueue(Fixtures.mutation())),
        )
        store.dispatch(
            AppIntent.SessionChanged(
                SessionEvent.AccessTokenExpiring(Fixtures.NOW + 3600_000),
            ),
        )
        store.dispatch(
            AppIntent.SessionChanged(
                SessionEvent.RefreshFailed(
                    AppError.Unauthorized("refresh revoked"),
                    Fixtures.NOW + 3600_000,
                ),
            ),
        )
        assertTrue(store.state.session is SessionState.Expired)
        assertTrue(store.state.nav.current is Destination.SignIn)
        // Local work is not thrown away by expiry.
        assertEquals(1, store.state.pendingSyncCount)
    }

    @Test
    fun `process death restore keeps navigation and requeues work`() {
        val store = signedInStore()
        store.dispatch(
            AppIntent.Navigate(Destination.ProjectDetail(Fixtures.projectId)),
        )
        store.dispatch(AppIntent.RenderIntent(RenderIntent.Enqueue(Fixtures.job())))
        store.dispatch(
            AppIntent.RenderIntent(RenderIntent.StartJob(Fixtures.jobId, Fixtures.NOW)),
        )
        store.dispatch(
            AppIntent.SyncIntent(SyncIntent.Enqueue(Fixtures.mutation())),
        )

        // Capture saved state, then simulate a fresh process.
        val saved = captureSavedState(store.state, null, "", 0, Fixtures.NOW)
        val outcome =
            restoreSavedState(
                SavedStateCodec.encode(saved),
                Fixtures.NOW + 5_000,
                Fixtures.signedInState(),
                onboardingDone = true,
            ) as RestoreOutcome.Restored
        assertTrue(outcome.nav.current is Destination.ProjectDetail)

        // Render + sync recovery intents requeue interrupted work.
        var renderQueue = store.state.renderQueue
        renderQueue =
            RenderReducer
                .reduce(
                    renderQueue,
                    RenderIntent.ProcessRecovered(Fixtures.NOW + 5_000),
                ).state
        assertEquals(RenderPhase.QUEUED, renderQueue.job(Fixtures.jobId)!!.phase)

        var sync = store.state.sync
        sync =
            SyncReducer
                .reduce(
                    sync,
                    SyncIntent.ProcessRecovered(Fixtures.NOW + 5_000),
                ).state
        assertEquals(1, sync.outbox.pendingCount)
    }

    @Test
    fun `publish flow validates then schedules`() {
        val draft =
            PublishDraft(
                videoId = Fixtures.videoId,
                platform = PublishPlatform.INSTAGRAM_REELS,
                caption = "Nuevo video #kotlin",
                hashtags = listOf("android"),
                scheduledAtMs = Fixtures.NOW + 3_600_000,
            )
        val validation =
            validatePublishDraft(
                draft,
                Fixtures.video(),
                Fixtures.NOW,
                AccountRole.OWNER,
            )
        assertTrue(validation.canPublish)
        val post = ScheduledPost("post-1", draft)
        assertTrue(dueScheduledPosts(listOf(post), Fixtures.NOW).isEmpty())
        assertEquals(
            listOf(post),
            dueScheduledPosts(listOf(post), Fixtures.NOW + 3_600_000),
        )
        // WorkManager spec for the scheduled publish carries the delay.
        val spec =
            WorkRequestSpec(
                uniqueName = "publish-post-1",
                workerKind = WorkerKind.ASSET_UPLOAD,
                input = mapOf("postId" to "post-1"),
                requiresNetwork = NetworkRequirement.CONNECTED,
                initialDelayMs = 3_600_000,
            )
        val scheduler = FakeWorkScheduler()
        scheduler.enqueueUnique(spec, UniqueWorkPolicy.KEEP)
        assertTrue(scheduler.scheduledNames().contains("publish-post-1"))
    }

    @Test
    fun `editor autosave then render then share`() {
        val reducer = EditorReducer(autosaveEnabled = true)
        var editor =
            EditorSessionState(
                projectId = Fixtures.projectId,
                videoId = Fixtures.videoId,
                durationMs = 45_000,
            )
        editor =
            reducer
                .reduce(
                    editor,
                    EditorIntent.DocumentChanged(1, 45_000, Fixtures.NOW),
                ).state
        assertTrue(editor.isDirty)
        editor = reducer.reduce(editor, EditorIntent.SaveStarted).state
        editor = reducer.reduce(editor, EditorIntent.SaveSucceeded(1)).state
        assertFalse(editor.isDirty)

        val share =
            SharePayload(
                videoId = Fixtures.videoId,
                title = "Launch teaser",
                fileUri = "content://media/render-1",
                linkUrl = DeepLinks.build(Destination.VideoPlayer(Fixtures.videoId)),
            )
        assertTrue(share.availableTargets().contains(ShareTarget.SYSTEM_SHARE))
        assertTrue(share.availableTargets().contains(ShareTarget.COPY_LINK))
        assertTrue(share.linkUrl!!.startsWith("https://videostudio.app/v/"))
    }
}
