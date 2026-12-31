package com.rotalex.videostudio.core.engine.androidapp

/**
 * Root application state and reducer: composition of every subsystem
 * model over the pure store in StoreCore.kt.
 */

/**
 * Root application state: the composition of every subsystem model.
 * Screens read slices; only reducers write.
 */
public data class AppState(
    public val nav: NavState,
    public val session: SessionState = SessionState.SignedOut,
    public val roster: AccountRoster = AccountRoster(),
    public val connectivity: ConnectivityState = ConnectivityState.Unknown,
    public val sync: SyncState = SyncState(),
    public val renderQueue: RenderQueueState = RenderQueueState(),
    public val notifications: NotificationState = NotificationState(),
    public val settings: AppSettings = AppSettings(),
    public val quota: QuotaSnapshot? = null,
    public val banners: List<Banner> = emptyList(),
    public val onboardingDone: Boolean = false,
) {
    public val activeAccount: AccountSummary? get() = session.accountOrNull
    public val isOffline: Boolean get() = connectivity is ConnectivityState.Offline
    public val pendingSyncCount: Int get() = sync.outbox.pendingCount
    public val activeRenderCount: Int get() = renderQueue.activeJobs.size

    /** Badge counts for the bottom bar, derived — never stored separately. */
    public fun badgeFor(tab: Tab): Int =
        when (tab) {
            Tab.RENDERS -> renderQueue.activeJobs.size
            Tab.HOME -> notifications.unreadCount
            Tab.PROJECTS -> sync.outbox.pendingCount
            else -> 0
        }
}

public data class Banner(
    public val id: String,
    public val kind: BannerKind,
    public val message: String,
    public val actionLabel: String? = null,
    public val dismissible: Boolean = true,
    public val createdAtMs: EpochMs = 0,
)

public enum class BannerKind { INFO, OFFLINE, WARNING, ERROR, SUCCESS }

public sealed interface AppIntent {
    public data class Navigate(
        public val destination: Destination,
        public val mode: LaunchMode = LaunchMode.STANDARD,
    ) : AppIntent

    public data class SelectTab(
        public val tab: Tab,
    ) : AppIntent

    public data object Back : AppIntent

    public data class DeepLinkReceived(
        public val url: String,
    ) : AppIntent

    public data class SessionChanged(
        public val event: SessionEvent,
    ) : AppIntent

    public data class ConnectivityChanged(
        public val state: ConnectivityState,
        public val atMs: EpochMs,
    ) : AppIntent

    public data class SyncIntent(
        public val intent: com.rotalex.videostudio.core.engine.androidapp.SyncIntent,
    ) : AppIntent

    public data class RenderIntent(
        public val intent: com.rotalex.videostudio.core.engine.androidapp.RenderIntent,
    ) : AppIntent

    public data class NotificationIntent(
        public val intent: com.rotalex.videostudio.core.engine.androidapp.NotificationIntent,
    ) : AppIntent

    public data class SettingsChanged(
        public val settings: AppSettings,
    ) : AppIntent

    public data class QuotaUpdated(
        public val quota: QuotaSnapshot,
    ) : AppIntent

    public data class ShowBanner(
        public val banner: Banner,
    ) : AppIntent

    public data class DismissBanner(
        public val id: String,
    ) : AppIntent

    public data object OnboardingCompleted : AppIntent
}

public sealed interface AppEffect {
    public data object ExitApp : AppEffect

    public data class SessionEffectOut(
        public val effect: SessionEffect,
    ) : AppEffect

    public data class SyncEffectOut(
        public val effect: SyncEffect,
    ) : AppEffect

    public data class RenderEffectOut(
        public val effect: RenderEffect,
    ) : AppEffect

    public data class NotificationEffectOut(
        public val effect: NotificationEffect,
    ) : AppEffect

    public data class OpenExternal(
        public val url: String,
    ) : AppEffect

    public data class Toast(
        public val message: String,
    ) : AppEffect
}

/**
 * Root reducer: routes intents to subsystem reducers and keeps cross-cutting
 * invariants (offline banner, sign-in navigation, badge sources) in one
 * place instead of scattered through screens.
 */
public object AppReducer : Reducer<AppState, AppIntent, AppEffect> {
    override fun reduce(
        state: AppState,
        intent: AppIntent,
    ): Reduction<AppState, AppEffect> =
        when (intent) {
            is AppIntent.Navigate ->
                when (val result = state.nav.navigate(intent.destination, intent.mode)) {
                    is NavResult.Applied -> Reduction(state.copy(nav = result.state))
                    is NavResult.RedirectedToSignIn -> Reduction(state.copy(nav = result.state))
                    is NavResult.Blocked ->
                        Reduction(
                            state,
                            listOf(AppEffect.Toast(result.reason)),
                        )
                    is NavResult.ExitApp -> Reduction(state, listOf(AppEffect.ExitApp))
                }

            is AppIntent.SelectTab ->
                Reduction(
                    state.copy(nav = state.nav.selectTab(intent.tab, state.activeAccount?.id)),
                )

            AppIntent.Back -> {
                val decision =
                    leaveDecision(
                        current = state.nav.current,
                        editorDirty = false,
                        autosaveEnabled = state.settings.autosaveEnabled,
                    )
                when (decision) {
                    LeaveDecision.ALLOW, LeaveDecision.SAVE_FIRST ->
                        when (val result = state.nav.goBack()) {
                            is NavResult.Applied -> Reduction(state.copy(nav = result.state))
                            is NavResult.ExitApp -> Reduction(state, listOf(AppEffect.ExitApp))
                            else -> Reduction(state)
                        }
                    LeaveDecision.ASK_DISCARD ->
                        Reduction(
                            state.copy(
                                nav =
                                    (
                                        state.nav.navigate(
                                            Destination.ConfirmDialog(
                                                dialogId = "discard-editor",
                                                title = "Discard changes?",
                                                destructive = true,
                                            ),
                                        ) as? NavResult.Applied
                                    )?.state ?: state.nav,
                            ),
                        )
                }
            }

            is AppIntent.DeepLinkReceived ->
                when (val outcome = applyDeepLink(state.nav, intent.url)) {
                    is DeepLinkOutcome.Navigated -> Reduction(state.copy(nav = outcome.state))
                    is DeepLinkOutcome.NeedsSignIn -> Reduction(state.copy(nav = outcome.state))
                    is DeepLinkOutcome.Ignored -> Reduction(state)
                    is DeepLinkOutcome.SideEffect ->
                        Reduction(
                            state,
                            listOf(AppEffect.Toast("Link received")),
                        )
                }

            is AppIntent.SessionChanged -> {
                val transition = reduceSession(state.session, intent.event)
                var nav = state.nav
                var roster = state.roster
                val effects = ArrayList<AppEffect>()
                for (effect in transition.effects) {
                    effects += AppEffect.SessionEffectOut(effect)
                    when (effect) {
                        SessionEffect.NavigateHome -> {
                            val account = transition.state.accountOrNull
                            if (account != null) {
                                nav = nav.onSignedIn(account.id)
                                roster = roster.upsert(account, makeActive = true)
                            }
                        }
                        SessionEffect.NavigateToSignIn -> nav = nav.onSignedOut()
                        else -> Unit
                    }
                }
                Reduction(
                    state.copy(session = transition.state, nav = nav, roster = roster),
                    effects,
                )
            }

            is AppIntent.ConnectivityChanged -> {
                val wasOffline = state.isOffline
                val nowOffline = intent.state is ConnectivityState.Offline
                var banners = state.banners
                val effects = ArrayList<AppEffect>()
                if (nowOffline && !wasOffline) {
                    banners = banners.filterNot { it.id == OFFLINE_BANNER_ID } +
                        Banner(
                            id = OFFLINE_BANNER_ID,
                            kind = BannerKind.OFFLINE,
                            message = "You're offline. Changes will sync later.",
                            dismissible = false,
                            createdAtMs = intent.atMs,
                        )
                }
                if (!nowOffline && wasOffline) {
                    banners = banners.filterNot { it.id == OFFLINE_BANNER_ID }
                    // Coming back online is the sync trigger.
                    val syncReduction =
                        SyncReducer.reduce(
                            state.sync,
                            SyncIntent.ConnectivityRestored(intent.atMs),
                        )
                    effects += syncReduction.effects.map { AppEffect.SyncEffectOut(it) }
                    Reduction(
                        state.copy(
                            connectivity = intent.state,
                            banners = banners,
                            sync = syncReduction.state,
                        ),
                        effects,
                    )
                } else {
                    Reduction(state.copy(connectivity = intent.state, banners = banners), effects)
                }
            }

            is AppIntent.SyncIntent -> {
                val reduction = SyncReducer.reduce(state.sync, intent.intent)
                Reduction(
                    state.copy(sync = reduction.state),
                    reduction.effects.map { AppEffect.SyncEffectOut(it) },
                )
            }

            is AppIntent.RenderIntent -> {
                val reduction = RenderReducer.reduce(state.renderQueue, intent.intent)
                Reduction(
                    state.copy(renderQueue = reduction.state),
                    reduction.effects.map { AppEffect.RenderEffectOut(it) },
                )
            }

            is AppIntent.NotificationIntent -> {
                val reduction =
                    NotificationReducer.reduce(
                        state.notifications,
                        intent.intent,
                    )
                Reduction(
                    state.copy(notifications = reduction.state),
                    reduction.effects.map { AppEffect.NotificationEffectOut(it) },
                )
            }

            is AppIntent.SettingsChanged -> Reduction(state.copy(settings = intent.settings))
            is AppIntent.QuotaUpdated -> Reduction(state.copy(quota = intent.quota))

            is AppIntent.ShowBanner ->
                Reduction(
                    state.copy(
                        banners =
                            state.banners.filterNot { it.id == intent.banner.id } +
                                intent.banner,
                    ),
                )

            is AppIntent.DismissBanner ->
                Reduction(
                    state.copy(banners = state.banners.filterNot { it.id == intent.id }),
                )

            AppIntent.OnboardingCompleted -> {
                val nav =
                    (state.nav.replaceTop(Destination.Home) as? NavResult.Applied)
                        ?.state ?: state.nav
                Reduction(state.copy(onboardingDone = true, nav = nav))
            }
        }

    public const val OFFLINE_BANNER_ID: String = "offline"
}

/** Convenience factory with the standard middleware stack. */
public fun createAppStore(
    initial: AppState,
    nowMs: () -> EpochMs,
    intentLog: IntentLogMiddleware<AppState, AppIntent, AppEffect>? = null,
): Store<AppState, AppIntent, AppEffect> {
    val middlewares = ArrayList<Middleware<AppState, AppIntent, AppEffect>>()
    if (intentLog != null) middlewares += intentLog
    middlewares +=
        ThrottleMiddleware(
            keyOf = { intent ->
                when (intent) {
                    is AppIntent.SelectTab -> "tab:${intent.tab}"
                    AppIntent.Back -> "back"
                    else -> null
                }
            },
            windowMs = 300,
            nowMs = nowMs,
        )
    return Store(initial, AppReducer, middlewares)
}

/** Screen-level loading state, shared by every list/detail screen. */
public sealed interface LoadState<out T> {
    public data object Loading : LoadState<Nothing>

    public data class Content<T>(
        public val value: T,
        public val fromCache: Boolean = false,
        public val refreshedAtMs: EpochMs = 0,
    ) : LoadState<T>

    public data class Empty(
        public val reason: String = "",
    ) : LoadState<Nothing>

    public data class Failed(
        public val error: AppError,
        public val cachedValueAvailable: Boolean = false,
    ) : LoadState<Nothing>

    public val isLoading: Boolean get() = this is Loading

    public fun valueOrNull(): T? = (this as? Content)?.value

    public fun <R> map(transform: (T) -> R): LoadState<R> =
        when (this) {
            is Content -> Content(transform(value), fromCache, refreshedAtMs)
            is Loading -> Loading
            is Empty -> this
            is Failed -> this
        }
}

/** Pull-to-refresh / pagination state for list screens. */
public data class PagingState(
    public val pageSize: Int = 30,
    public val loadedCount: Int = 0,
    public val totalCount: Int? = null,
    public val loadingMore: Boolean = false,
    public val endReached: Boolean = false,
    public val lastError: AppError? = null,
) {
    public val hasMore: Boolean
        get() = !endReached && (totalCount == null || loadedCount < totalCount)

    public fun onPageLoaded(
        received: Int,
        total: Int?,
    ): PagingState =
        copy(
            loadedCount = loadedCount + received,
            totalCount = total ?: totalCount,
            loadingMore = false,
            endReached =
                received < pageSize ||
                    (total != null && loadedCount + received >= total),
            lastError = null,
        )

    public fun onLoadMoreStarted(): PagingState = if (hasMore && !loadingMore) copy(loadingMore = true) else this

    public fun onLoadFailed(error: AppError): PagingState = copy(loadingMore = false, lastError = error)

    public fun reset(): PagingState = PagingState(pageSize = pageSize)

    /** Whether scrolling to [lastVisibleIndex] should trigger the next page. */
    public fun shouldLoadMore(
        lastVisibleIndex: Int,
        prefetchDistance: Int = 5,
    ): Boolean =
        hasMore &&
            !loadingMore &&
            loadedCount > 0 &&
            lastVisibleIndex >= loadedCount - prefetchDistance
}
