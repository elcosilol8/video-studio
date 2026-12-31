package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LifecycleRestoreTest {
    private fun appState(): AppState {
        var nav = Fixtures.navSignedIn()
        nav =
            (
                nav.navigate(Destination.ProjectDetail(Fixtures.projectId))
                    as NavResult.Applied
            ).state
        return AppState(
            nav = nav,
            session = Fixtures.signedInState(),
            onboardingDone = true,
        )
    }

    @Test
    fun `saved state codec round trips`() {
        val saved =
            captureSavedState(
                app = appState(),
                editor =
                    EditorSessionState(
                        projectId = Fixtures.projectId,
                        videoId = Fixtures.videoId,
                        playheadMs = 12_000,
                        selection = TimelineSelection(setOf("clip-1"), "clip-1"),
                        panel = EditorPanel.TEXT,
                    ),
                projectListQuery = "launch",
                projectListScrollIndex = 7,
                nowMs = Fixtures.NOW,
            )
        val decoded = SavedStateCodec.decode(SavedStateCodec.encode(saved))
        assertEquals(saved, decoded)
    }

    @Test
    fun `restore after process death returns to same screen`() {
        val saved = captureSavedState(appState(), null, "", 0, Fixtures.NOW)
        val outcome =
            restoreSavedState(
                SavedStateCodec.encode(saved),
                Fixtures.NOW + 60_000,
                Fixtures.signedInState(),
                onboardingDone = true,
            )
        assertTrue(outcome is RestoreOutcome.Restored)
        val restored = outcome as RestoreOutcome.Restored
        assertTrue(restored.nav.current is Destination.ProjectDetail)
    }

    @Test
    fun `stale or corrupt saved state starts fresh`() {
        val saved = captureSavedState(appState(), null, "", 0, Fixtures.NOW)
        val stale =
            restoreSavedState(
                SavedStateCodec.encode(saved),
                Fixtures.NOW + 48L * 3600 * 1000,
                Fixtures.signedInState(),
                onboardingDone = true,
            )
        assertTrue(stale is RestoreOutcome.FreshStart)
        assertTrue(
            restoreSavedState("garbage", Fixtures.NOW, Fixtures.signedInState(), true)
                is RestoreOutcome.FreshStart,
        )
        assertTrue(
            restoreSavedState(null, Fixtures.NOW, Fixtures.signedInState(), true)
                is RestoreOutcome.FreshStart,
        )
    }

    @Test
    fun `signed out restore never lands on account screens`() {
        val saved = captureSavedState(appState(), null, "", 0, Fixtures.NOW)
        val outcome =
            restoreSavedState(
                SavedStateCodec.encode(saved),
                Fixtures.NOW + 1_000,
                SessionState.SignedOut,
                onboardingDone = true,
            ) as RestoreOutcome.Restored
        assertTrue(outcome.nav.current is Destination.SignIn)
        assertFalse(outcome.nav.containsRoute("project"))
    }

    @Test
    fun `saved state trimming drops selection before navigation`() {
        val huge =
            SavedAppState(
                navEncoded = "x".repeat(1_000),
                editorSelection = List(5_000) { "clip-$it-with-a-long-identifier" },
                projectListQuery = "q".repeat(5_000),
            )
        assertFalse(huge.fitsSavedStateLimit(limitBytes = 10_000))
        val trimmed = huge.trimmedToFit(limitBytes = 10_000)
        assertTrue(trimmed.editorSelection.isEmpty())
        assertTrue(trimmed.fitsSavedStateLimit(limitBytes = 10_000))
        assertEquals(huge.navEncoded, trimmed.navEncoded)
    }

    @Test
    fun `lifecycle actions table`() {
        val resumed =
            lifecycleActions(
                AppLifecyclePhase.STARTED,
                AppLifecyclePhase.RESUMED,
                editorDirty = false,
                previewPlaying = false,
            )
        assertTrue(resumed.contains(LifecycleAction.CheckTokenExpiry))
        assertTrue(resumed.contains(LifecycleAction.StartSyncIfNeeded))

        val paused =
            lifecycleActions(
                AppLifecyclePhase.RESUMED,
                AppLifecyclePhase.PAUSED,
                editorDirty = true,
                previewPlaying = true,
            )
        assertTrue(paused.contains(LifecycleAction.PausePreview))
        assertTrue(paused.contains(LifecycleAction.FlushAutosave))

        val stopped =
            lifecycleActions(
                AppLifecyclePhase.PAUSED,
                AppLifecyclePhase.STOPPED,
                editorDirty = false,
                previewPlaying = false,
            )
        assertTrue(stopped.contains(LifecycleAction.CaptureSavedState))
    }

    @Test
    fun `cold start routing`() {
        assertEquals(
            ColdStartRoute.Onboarding,
            coldStartRoute(false, SessionState.SignedOut, null, Fixtures.NOW),
        )
        assertEquals(
            ColdStartRoute.SignIn,
            coldStartRoute(true, SessionState.SignedOut, null, Fixtures.NOW),
        )
        assertEquals(
            ColdStartRoute.Home,
            coldStartRoute(true, Fixtures.signedInState(), null, Fixtures.NOW),
        )
        val saved = captureSavedState(appState(), null, "", 0, Fixtures.NOW)
        val restored =
            coldStartRoute(
                true,
                Fixtures.signedInState(),
                SavedStateCodec.encode(saved),
                Fixtures.NOW,
            )
        assertTrue(restored is ColdStartRoute.RestoredScreen)
    }
}

class AdaptiveLayoutTest {
    @Test
    fun `window size classes`() {
        assertEquals(WidthClass.COMPACT, WindowMetrics(400, 800).widthClass)
        assertEquals(WidthClass.MEDIUM, WindowMetrics(700, 1000).widthClass)
        assertEquals(WidthClass.EXPANDED, WindowMetrics(1200, 800).widthClass)
        assertEquals(HeightClass.COMPACT, WindowMetrics(800, 400).heightClass)
        assertTrue(WindowMetrics(800, 400).isLandscape)
    }

    @Test
    fun `navigation chrome by width`() {
        assertEquals(
            NavigationChrome.BOTTOM_BAR,
            navigationChromeFor(WindowMetrics(400, 800)),
        )
        assertEquals(
            NavigationChrome.NAVIGATION_RAIL,
            navigationChromeFor(WindowMetrics(700, 1000)),
        )
        assertEquals(
            NavigationChrome.NAVIGATION_DRAWER,
            navigationChromeFor(WindowMetrics(1200, 800)),
        )
    }

    @Test
    fun `pane layouts including tabletop`() {
        val phone = WindowMetrics(400, 800)
        val tablet = WindowMetrics(1200, 800)
        val flat = FoldInfo()
        val tabletop = FoldInfo(posture = FoldPosture.HALF_OPENED_HORIZONTAL)
        assertEquals(
            PaneLayout.SINGLE,
            paneLayoutFor(phone, flat, Destination.ProjectList(Fixtures.accountId)),
        )
        assertEquals(
            PaneLayout.LIST_DETAIL,
            paneLayoutFor(tablet, flat, Destination.ProjectList(Fixtures.accountId)),
        )
        assertEquals(
            PaneLayout.SUPPORTING_PANE,
            paneLayoutFor(
                tablet,
                flat,
                Destination.Editor(Fixtures.projectId, Fixtures.videoId),
            ),
        )
        assertEquals(
            PaneLayout.TABLETOP,
            paneLayoutFor(
                phone,
                tabletop,
                Destination.Editor(Fixtures.projectId, Fixtures.videoId),
            ),
        )
    }

    @Test
    fun `grid columns grow with width`() {
        assertEquals(2, gridColumnsFor(WindowMetrics(400, 800)))
        assertTrue(gridColumnsFor(WindowMetrics(1200, 800)) >= 4)
    }

    @Test
    fun `editor layout inspector only on expanded`() {
        assertTrue(editorLayoutFor(WindowMetrics(1200, 800), FoldInfo()).inspectorVisible)
        assertFalse(editorLayoutFor(WindowMetrics(400, 800), FoldInfo()).inspectorVisible)
        assertTrue(
            editorLayoutFor(
                WindowMetrics(400, 800),
                FoldInfo(posture = FoldPosture.HALF_OPENED_HORIZONTAL),
            ).toolbarCompact,
        )
    }

    @Test
    fun `accessibility settings scale targets and motion`() {
        val settings = AccessibilitySettings(fontScale = 1.5f, reduceMotion = true)
        assertTrue(settings.largeText)
        assertTrue(settings.minTouchTargetDp > 48)
        assertEquals(0, settings.animationDurationMs(300))
        assertFalse(settings.allowDecorativeAnimation)
        assertEquals(48, AccessibilitySettings().minTouchTargetDp)
    }

    @Test
    fun `contrast ratio wcag`() {
        val blackOnWhite = contrastRatio(0xFF000000, 0xFFFFFFFF)
        assertEquals(21.0, blackOnWhite, 0.1)
        assertTrue(meetsContrastAa(0xFF000000, 0xFFFFFFFF, largeText = false))
        assertFalse(meetsContrastAa(0xFFAAAAAA, 0xFFFFFFFF, largeText = false))
    }

    @Test
    fun `safe insets with keyboard`() {
        val insets = SafeInsets(topDp = 24, bottomDp = 16, imeBottomDp = 300)
        assertTrue(insets.keyboardVisible)
        assertEquals(300, insets.effectiveBottomDp)
        assertEquals(800 - 24 - 300, insets.contentHeightDp(800))
    }
}

class FeatureFlagsUpdateTest {
    @Test
    fun `flag defaults explicit values and rollout bucketing`() {
        val empty = RemoteConfig()
        assertFalse(empty.isEnabled(Flags.CLOUD_RENDER, Fixtures.accountId))
        assertTrue(empty.isEnabled(Flags.PRESET_GALLERY_V2, Fixtures.accountId))

        val explicit = RemoteConfig(values = mapOf("cloud_render" to "true"))
        assertTrue(explicit.isEnabled(Flags.CLOUD_RENDER, Fixtures.accountId))

        val rolloutAll =
            RemoteConfig(
                values = mapOf("cloud_render.rollout" to "100"),
            )
        assertTrue(rolloutAll.isEnabled(Flags.CLOUD_RENDER, Fixtures.accountId))
        val rolloutNone =
            RemoteConfig(
                values = mapOf("cloud_render.rollout" to "0"),
            )
        assertFalse(rolloutNone.isEnabled(Flags.CLOUD_RENDER, Fixtures.accountId))

        // Bucketing is stable for the same account.
        val half = RemoteConfig(values = mapOf("cloud_render.rollout" to "50"))
        assertEquals(
            half.isEnabled(Flags.CLOUD_RENDER, Fixtures.accountId),
            half.isEnabled(Flags.CLOUD_RENDER, Fixtures.accountId),
        )
        assertTrue(empty.isStale(Fixtures.NOW))
        assertFalse(
            RemoteConfig(fetchedAtMs = Fixtures.NOW).isStale(Fixtures.NOW + 1_000),
        )
    }

    @Test
    fun `update decisions`() {
        val info = UpdateInfo(SemVer(2, 0, 0), SemVer(1, 5, 0))
        assertTrue(updateDecision(SemVer(1, 4, 0), info) is UpdateDecision.ForcedUpdate)
        assertTrue(updateDecision(SemVer(1, 9, 0), info) is UpdateDecision.OptionalUpdate)
        assertEquals(UpdateDecision.UpToDate, updateDecision(SemVer(2, 0, 0), info))
    }

    @Test
    fun `whats new gating`() {
        assertTrue(
            shouldShowWhatsNew(SemVer(1, 5, 0), "1.4.0", onboardingDone = true, editorOpen = false),
        )
        assertFalse(
            shouldShowWhatsNew(SemVer(1, 5, 0), "1.5.0", onboardingDone = true, editorOpen = false),
        )
        assertFalse(
            shouldShowWhatsNew(SemVer(1, 5, 0), "1.4.0", onboardingDone = true, editorOpen = true),
        )
        assertFalse(
            shouldShowWhatsNew(SemVer(2, 0, 0), "1.4.0", onboardingDone = true, editorOpen = false),
        )
    }

    @Test
    fun `shortcuts and widget state`() {
        val shortcuts = appShortcuts(Fixtures.accountId, Fixtures.projectId, activeRenderCount = 2)
        assertEquals(3, shortcuts.size)
        assertTrue(shortcuts.any { it.shortLabel.contains("2") })

        val widget =
            widgetState(
                projects = listOf(Fixtures.project()),
                renderQueue = RenderQueueState(jobs = listOf(Fixtures.job())),
                nowMs = Fixtures.NOW,
            )
        assertTrue(widget.headline.contains("Rendering"))
        val idle =
            widgetState(
                listOf(Fixtures.project()),
                RenderQueueState(),
                Fixtures.NOW,
            )
        assertTrue(idle.headline.contains("Continue"))
    }
}

class LibraryAdaptersTest {
    @Test
    fun `fake work scheduler unique policies`() {
        val scheduler = FakeWorkScheduler()
        val spec = syncWorkSpec(Fixtures.accountId, NetworkPreferences())
        scheduler.enqueueUnique(spec, UniqueWorkPolicy.KEEP)
        scheduler.enqueueUnique(spec, UniqueWorkPolicy.KEEP)
        assertEquals(1, scheduler.scheduledNames().size)
        scheduler.complete(spec.uniqueName)
        scheduler.enqueueUnique(spec, UniqueWorkPolicy.KEEP)
        assertEquals(1, scheduler.scheduledNames().size)
        scheduler.enqueueUnique(spec, UniqueWorkPolicy.APPEND)
        assertEquals(2, scheduler.scheduledNames().size)
        scheduler.cancelByTag("sync")
        assertTrue(scheduler.scheduledNames().isEmpty())
    }

    @Test
    fun `api client injects auth and idempotency, refreshes once on 401`() {
        val http = FakeHttpClient()
        val tokenStore = InMemoryTokenStore()
        tokenStore.save(Fixtures.accountId, "old-token", "refresh-1")
        http.script(
            ok(HttpResponse(401, "expired")),
            ok(HttpResponse(200, "{}")),
        )
        var refreshes = 0
        val client =
            ApiClient(http, tokenStore, Fixtures.accountId) {
                refreshes++
                tokenStore.save(Fixtures.accountId, "new-token", "refresh-2")
                ok("new-token")
            }
        val response = client.post("/sync/push", "[]", idempotencyKey = "op-1")
        assertTrue(response.isOk)
        assertEquals(1, refreshes)
        assertEquals(2, http.requests.size)
        assertEquals(
            "Bearer old-token",
            http.requests[0].headers["Authorization"],
        )
        assertEquals(
            "Bearer new-token",
            http.requests[1].headers["Authorization"],
        )
        assertEquals("op-1", http.requests[0].headers["Idempotency-Key"])
    }

    @Test
    fun `api client push mutations maps verdicts`() {
        val http = FakeHttpClient()
        val tokenStore = InMemoryTokenStore()
        tokenStore.save(Fixtures.accountId, "token", "refresh")
        http.script(
            ok(
                HttpResponse(
                    200,
                    """[{"id":"op-1","status":"acked","serverVersion":3},""" +
                        """{"id":"op-2","status":"conflict","serverVersion":7}]""",
                ),
            ),
        )
        val client = ApiClient(http, tokenStore, Fixtures.accountId) { ok("token") }
        val verdicts =
            client
                .pushMutations(
                    listOf(
                        Fixtures.mutation(id = "op-1"),
                        Fixtures.mutation(id = "op-2", entityId = "prj-2"),
                        Fixtures.mutation(id = "op-3", entityId = "prj-3"),
                    ),
                ).valueOrNull()!!
        assertEquals(3, verdicts.size)
        assertTrue(verdicts[0] is PushVerdict.Acked)
        assertTrue(verdicts[1] is PushVerdict.Conflict)
        // Missing verdict becomes a retryable rejection, never silent loss.
        assertTrue(verdicts[2] is PushVerdict.Rejected)
    }

    @Test
    fun `repositories round trip through fakes`() {
        val outboxRepo = InMemoryOutboxRepository()
        val outbox = Outbox(listOf(Fixtures.mutation()))
        outboxRepo.save(outbox)
        assertEquals(outbox, outboxRepo.load())
        outboxRepo.clearAccount(Fixtures.accountId)
        assertTrue(outboxRepo.load().mutations.isEmpty())

        val settingsRepo = InMemorySettingsRepository()
        settingsRepo.save(AppSettings(theme = ThemeMode.DARK))
        assertEquals(ThemeMode.DARK, settingsRepo.load().theme)
    }

    @Test
    fun `fake player and notification poster`() {
        val player = FakePlayerController()
        player.load("file:///v.mp4", startMs = 1_000, autoplay = true)
        assertEquals(PlaybackState.PLAYING, player.state.playback)
        player.pause()
        assertEquals(PlaybackState.PAUSED, player.state.playback)
        player.release()
        assertTrue(player.released)

        val poster = FakeNotificationPoster()
        val spec = NotificationFactory.renderCompleted(Fixtures.job(), Fixtures.NOW)
        poster.post(spec, silent = false)
        poster.post(spec, silent = true) // same id replaces
        assertEquals(1, poster.posted.size)
        poster.cancel(spec.id)
        assertTrue(poster.posted.isEmpty())
    }

    @Test
    fun `http response error mapping`() {
        assertTrue(HttpResponse(401).toError() is AppError.Unauthorized)
        assertTrue(HttpResponse(409).toError() is AppError.Conflict)
        assertTrue(HttpResponse(500).toError().retryable)
        assertFalse(HttpResponse(404).toError().retryable)
    }
}
