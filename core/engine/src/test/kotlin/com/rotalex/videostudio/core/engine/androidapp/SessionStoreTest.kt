package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionTest {
    @Test
    fun `token validity with clock skew`() {
        val tokens = Fixtures.tokens(accessLifetimeMs = 60_000)
        assertTrue(tokens.accessValidAt(Fixtures.NOW))
        assertTrue(tokens.accessValidAt(Fixtures.NOW + 29_000))
        assertFalse(tokens.accessValidAt(Fixtures.NOW + 31_000))
        assertTrue(tokens.refreshValidAt(Fixtures.NOW + 86_400_000))
        assertTrue(tokens.hasScope("render"))
    }

    @Test
    fun `proactive refresh at eighty percent of lifetime`() {
        val tokens = Fixtures.tokens(accessLifetimeMs = 100_000)
        assertEquals(Fixtures.NOW + 80_000, refreshAtMs(tokens))
        assertFalse(tokens.shouldRefreshAt(Fixtures.NOW + 50_000))
        assertTrue(tokens.shouldRefreshAt(Fixtures.NOW + 85_000))
    }

    @Test
    fun `sign in flow emits navigate home and schedules refresh`() {
        var transition =
            reduceSession(
                SessionState.SignedOut,
                SessionEvent.SignInStarted(Fixtures.NOW),
            )
        assertTrue(transition.state is SessionState.SigningIn)
        transition =
            reduceSession(
                transition.state,
                SessionEvent.SignInSucceeded(Fixtures.account(), Fixtures.tokens(), Fixtures.NOW),
            )
        assertTrue(transition.state is SessionState.SignedIn)
        assertTrue(transition.effects.contains(SessionEffect.NavigateHome))
        assertTrue(transition.effects.any { it is SessionEffect.ScheduleRefreshAt })
    }

    @Test
    fun `refresh failure offline goes to grace, unauthorized expires`() {
        val signedIn = Fixtures.signedInState()
        val refreshing =
            reduceSession(
                signedIn,
                SessionEvent.AccessTokenExpiring(Fixtures.NOW),
            ).state
        assertTrue(refreshing is SessionState.Refreshing)

        val offline =
            reduceSession(
                refreshing,
                SessionEvent.RefreshFailed(AppError.Offline(queued = false), Fixtures.NOW),
            )
        assertTrue(offline.state is SessionState.OfflineGrace)
        assertTrue(offline.state.canShowAccountData)
        assertTrue(offline.state.canQueueMutations)

        val expired =
            reduceSession(
                refreshing,
                SessionEvent.RefreshFailed(AppError.Unauthorized("revoked"), Fixtures.NOW),
            )
        assertTrue(expired.state is SessionState.Expired)
        assertTrue(expired.effects.contains(SessionEffect.NavigateToSignIn))
        assertFalse(expired.state.canShowAccountData)
    }

    @Test
    fun `coming back online triggers refresh from grace`() {
        val grace =
            SessionState.OfflineGrace(
                Fixtures.account(),
                Fixtures.tokens(),
                Fixtures.NOW,
            )
        val transition = reduceSession(grace, SessionEvent.CameOnline(Fixtures.NOW + 1_000))
        assertTrue(transition.state is SessionState.Refreshing)
        assertTrue(transition.effects.contains(SessionEffect.StartTokenRefresh))
    }

    @Test
    fun `sign out clears data and cancels work`() {
        val transition =
            reduceSession(
                Fixtures.signedInState(),
                SessionEvent.SignedOutByUser,
            )
        assertEquals(SessionState.SignedOut, transition.state)
        assertTrue(transition.effects.contains(SessionEffect.ClearLocalAccountData))
        assertTrue(transition.effects.contains(SessionEffect.CancelAccountWork))
    }

    @Test
    fun `illegal transitions are ignored`() {
        val transition =
            reduceSession(
                SessionState.SignedOut,
                SessionEvent.RefreshSucceeded(Fixtures.tokens(), Fixtures.NOW),
            )
        assertEquals(SessionState.SignedOut, transition.state)
    }

    @Test
    fun `account roster upsert remove activate`() {
        var roster = AccountRoster()
        roster = roster.upsert(Fixtures.account())
        assertEquals(Fixtures.accountId, roster.activeId)
        roster = roster.upsert(Fixtures.account(id = Fixtures.otherAccountId))
        assertEquals(2, roster.accounts.size)
        roster = roster.activate(Fixtures.otherAccountId).valueOrNull()!!
        assertEquals(Fixtures.otherAccountId, roster.activeId)
        roster = roster.remove(Fixtures.otherAccountId)
        assertEquals(Fixtures.accountId, roster.activeId)
        assertTrue(roster.activate(AccountId("acc-9")).isErr)
    }

    @Test
    fun `quota checks and near limit warnings`() {
        val quota =
            QuotaSnapshot(
                plan = PlanTier.FREE,
                projectCount = 3,
                renderMinutesUsed = 28,
                storageUsedBytes = 1 * Bytes.GB,
                memberCount = 1,
                periodEndsAtMs = Fixtures.NOW,
            )
        assertTrue(quota.canCreateProject().isErr)
        assertTrue(quota.canRender(estimatedMinutes = 1, heightPx = 720).isOk)
        assertTrue(quota.canRender(estimatedMinutes = 10, heightPx = 720).isErr)
        assertTrue(quota.canRender(estimatedMinutes = 1, heightPx = 1080).isErr)
        assertTrue(quota.nearLimit().contains(QuotaKind.PROJECTS))
        assertTrue(quota.nearLimit().contains(QuotaKind.RENDER_MINUTES))
    }

    @Test
    fun `gate combines role plan and session`() {
        val viewer =
            SessionState.SignedIn(
                Fixtures.account(role = AccountRole.VIEWER),
                Fixtures.tokens(),
                Fixtures.NOW,
            )
        assertTrue(gate(viewer, GatedAction.EDIT_PROJECT, null) is GateDecision.Denied)
        assertTrue(gate(viewer, GatedAction.CREATE_PROJECT, null) is GateDecision.Denied)

        val freeOwner =
            SessionState.SignedIn(
                Fixtures.account(plan = PlanTier.FREE),
                Fixtures.tokens(),
                Fixtures.NOW,
            )
        val watermark = gate(freeOwner, GatedAction.REMOVE_WATERMARK, null)
        assertTrue(watermark is GateDecision.Denied)
        assertTrue((watermark as GateDecision.Denied).upgradeHint)
        assertEquals(
            GateDecision.Allowed,
            gate(Fixtures.signedInState(), GatedAction.EXPORT_4K, null),
        )
        assertEquals(
            GateDecision.NeedsSignIn,
            gate(SessionState.SignedOut, GatedAction.RENDER, null),
        )
    }

    @Test
    fun `role hierarchy`() {
        assertTrue(AccountRole.OWNER.atLeast(AccountRole.ADMIN))
        assertFalse(AccountRole.EDITOR.atLeast(AccountRole.ADMIN))
        assertFalse(AccountRole.VIEWER.canEdit())
        assertTrue(AccountRole.EDITOR.canPublish())
    }
}

class AppStoreTest {
    private fun initialState(): AppState =
        AppState(
            nav = Fixtures.navSignedIn(),
            session = Fixtures.signedInState(),
            onboardingDone = true,
        )

    @Test
    fun `store dispatch collects effects and notifies listeners`() {
        val store = createAppStore(initialState(), nowMs = { Fixtures.NOW })
        var notifications = 0
        val unsubscribe = store.subscribe { notifications++ }
        store.dispatch(AppIntent.SelectTab(Tab.RENDERS))
        assertEquals(Tab.RENDERS, store.state.nav.selectedTab)
        assertEquals(1, notifications)
        unsubscribe()
        store.dispatch(AppIntent.SelectTab(Tab.HOME))
        assertEquals(1, notifications)
    }

    @Test
    fun `throttle middleware drops rapid tab taps`() {
        var now = Fixtures.NOW
        val store = createAppStore(initialState(), nowMs = { now })
        store.dispatch(AppIntent.SelectTab(Tab.RENDERS))
        store.dispatch(AppIntent.SelectTab(Tab.LIBRARY)) // same key? no: per-tab key
        now += 100
        store.dispatch(AppIntent.SelectTab(Tab.RENDERS)) // throttled: 100ms < 300ms
        assertEquals(Tab.LIBRARY, store.state.nav.selectedTab)
        assertEquals(1, store.swallowedCount)
        now += 500
        store.dispatch(AppIntent.SelectTab(Tab.RENDERS))
        assertEquals(Tab.RENDERS, store.state.nav.selectedTab)
    }

    @Test
    fun `offline banner appears and clears, sync starts on reconnect`() {
        val store = createAppStore(initialState(), nowMs = { Fixtures.NOW })
        store.dispatch(
            AppIntent.SyncIntent(SyncIntent.Enqueue(Fixtures.mutation())),
        )
        store.dispatch(
            AppIntent.ConnectivityChanged(
                ConnectivityState.Offline(Fixtures.NOW),
                Fixtures.NOW,
            ),
        )
        assertTrue(store.state.banners.any { it.kind == BannerKind.OFFLINE })
        assertFalse(
            store.state.banners
                .first { it.kind == BannerKind.OFFLINE }
                .dismissible,
        )
        store.drainEffects()
        store.dispatch(
            AppIntent.ConnectivityChanged(
                ConnectivityState.Online(Transport.WIFI, metered = false),
                Fixtures.NOW + 1_000,
            ),
        )
        assertTrue(store.state.banners.none { it.kind == BannerKind.OFFLINE })
        val effects = store.drainEffects()
        assertTrue(effects.any { it is AppEffect.SyncEffectOut })
        assertEquals(SyncPhase.PUSHING, store.state.sync.phase)
    }

    @Test
    fun `badges derive from subsystem state`() {
        val store = createAppStore(initialState(), nowMs = { Fixtures.NOW })
        store.dispatch(AppIntent.RenderIntent(RenderIntent.Enqueue(Fixtures.job())))
        store.dispatch(
            AppIntent.SyncIntent(SyncIntent.Enqueue(Fixtures.mutation())),
        )
        assertEquals(1, store.state.badgeFor(Tab.RENDERS))
        assertEquals(1, store.state.badgeFor(Tab.PROJECTS))
        assertEquals(0, store.state.badgeFor(Tab.ACCOUNT))
    }

    @Test
    fun `sign in intent resumes pending navigation`() {
        val initial =
            AppState(
                nav = NavState.initial(signedIn = false, onboardingDone = true),
                onboardingDone = true,
            )
        val store = createAppStore(initial, nowMs = { Fixtures.NOW })
        store.dispatch(
            AppIntent.Navigate(Destination.ProjectDetail(Fixtures.projectId)),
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
        assertTrue(store.state.nav.current is Destination.ProjectDetail)
        assertEquals(Fixtures.accountId, store.state.roster.activeId)
    }

    @Test
    fun `paging state loads pages and detects end`() {
        var paging = PagingState(pageSize = 10)
        assertTrue(paging.hasMore)
        paging = paging.onLoadMoreStarted()
        assertTrue(paging.loadingMore)
        paging = paging.onPageLoaded(received = 10, total = 25)
        assertEquals(10, paging.loadedCount)
        assertTrue(paging.shouldLoadMore(lastVisibleIndex = 8))
        paging = paging.onPageLoaded(received = 10, total = 25)
        paging = paging.onPageLoaded(received = 5, total = 25)
        assertTrue(paging.endReached)
        assertFalse(paging.hasMore)
    }

    @Test
    fun `load state mapping preserves failure`() {
        val content: LoadState<Int> = LoadState.Content(2)
        assertEquals(4, content.map { it * 2 }.valueOrNull())
        val failed: LoadState<Int> = LoadState.Failed(AppError.Offline(true))
        assertTrue(failed.map { it * 2 } is LoadState.Failed)
    }
}

class ConnectivityTest {
    private val wifi = ConnectivityState.Online(Transport.WIFI, metered = false)
    private val cellular = ConnectivityState.Online(Transport.CELLULAR, metered = true)
    private val prefs = NetworkPreferences()

    @Test
    fun `metered policy allows sync but defers bulk transfers`() {
        assertEquals(
            NetworkDecision.Allowed,
            networkDecision(cellular, prefs, NetworkWorkKind.API_CALL),
        )
        assertEquals(
            NetworkDecision.Allowed,
            networkDecision(cellular, prefs, NetworkWorkKind.SYNC_PUSH),
        )
        assertTrue(
            networkDecision(cellular, prefs, NetworkWorkKind.ASSET_UPLOAD)
                is NetworkDecision.Deferred,
        )
        assertEquals(
            NetworkDecision.Allowed,
            networkDecision(
                cellular,
                prefs.copy(uploadOnMetered = true),
                NetworkWorkKind.ASSET_UPLOAD,
            ),
        )
        assertEquals(
            NetworkDecision.Allowed,
            networkDecision(wifi, prefs, NetworkWorkKind.ASSET_UPLOAD),
        )
    }

    @Test
    fun `offline captive and roaming defer work`() {
        assertTrue(
            networkDecision(
                ConnectivityState.Offline(),
                prefs,
                NetworkWorkKind.API_CALL,
            ) is NetworkDecision.Deferred,
        )
        assertTrue(
            networkDecision(
                ConnectivityState.CaptivePortal(Transport.WIFI),
                prefs,
                NetworkWorkKind.API_CALL,
            ) is NetworkDecision.Deferred,
        )
        val roaming =
            ConnectivityState.Online(
                Transport.CELLULAR,
                metered = true,
                roaming = true,
            )
        assertTrue(
            networkDecision(roaming, prefs, NetworkWorkKind.SYNC_PUSH)
                is NetworkDecision.Deferred,
        )
        assertEquals(
            NetworkDecision.Allowed,
            networkDecision(roaming, prefs, NetworkWorkKind.API_CALL),
        )
    }

    @Test
    fun `data saver restricts to essential work`() {
        assertEquals(
            NetworkDecision.Allowed,
            networkDecision(wifi, prefs, NetworkWorkKind.SYNC_PUSH, dataSaverOn = true),
        )
        assertTrue(
            networkDecision(wifi, prefs, NetworkWorkKind.THUMBNAIL_FETCH, dataSaverOn = true)
                is NetworkDecision.Deferred,
        )
    }

    @Test
    fun `quality buckets and transfer estimates`() {
        assertEquals(NetworkQuality.OFFLINE, networkQuality(ConnectivityState.Offline()))
        assertEquals(
            NetworkQuality.POOR,
            networkQuality(
                ConnectivityState.Online(Transport.CELLULAR, true, downstreamKbps = 200),
            ),
        )
        assertEquals(
            NetworkQuality.EXCELLENT,
            networkQuality(
                ConnectivityState.Online(Transport.WIFI, false, downstreamKbps = 50_000),
            ),
        )
        val fast =
            ConnectivityState.Online(
                Transport.WIFI,
                false,
                downstreamKbps = 80_000,
                upstreamKbps = 40_000,
            )
        val estimate = estimateTransferMs(fast, 8 * Bytes.MB, upload = false)
        assertTrue(estimate != null && estimate in 900..1_100)
        assertEquals(null, estimateTransferMs(wifi, 1_000, upload = false))
    }

    @Test
    fun `debouncer requires online stability but offline is immediate`() {
        val debouncer = ConnectivityDebouncer(stableMs = 1_500)
        debouncer.observe(ConnectivityState.Offline(), 0)
        assertTrue(debouncer.effective is ConnectivityState.Offline)
        debouncer.observe(wifi, 1_000)
        assertTrue(debouncer.effective is ConnectivityState.Offline)
        debouncer.observe(wifi, 2_000)
        assertTrue(debouncer.effective is ConnectivityState.Offline)
        debouncer.observe(wifi, 2_600)
        assertTrue(debouncer.effective is ConnectivityState.Online)
        debouncer.observe(ConnectivityState.Offline(), 3_000)
        assertTrue(debouncer.effective is ConnectivityState.Offline)
    }

    @Test
    fun `history online fraction and flapping`() {
        var history = ConnectivityHistory()
        history = history.record(wifi, 0)
        history = history.record(ConnectivityState.Offline(), 50_000)
        history = history.record(wifi, 100_000)
        val fraction = history.onlineFraction(TimeWindow(0, 100_000))
        assertEquals(0.5, fraction, 0.001)
        assertEquals(3, history.flapCount(TimeWindow(0, 200_000)))
        assertFalse(history.isFlapping(TimeWindow(0, 200_000)))
    }

    @Test
    fun `retry after header combines with local backoff`() {
        assertEquals(30_000, retryAfterMs("30", Fixtures.NOW))
        assertEquals(null, retryAfterMs("garbage", Fixtures.NOW))
        val delay =
            effectiveRetryDelayMs(
                attempt = 1,
                policy = BackoffPolicy(baseMs = 1_000, jitterFraction = 0.0),
                rng = SeededRng(1),
                retryAfterHeader = "30",
                nowMs = Fixtures.NOW,
            )
        assertEquals(30_000, delay)
    }
}
