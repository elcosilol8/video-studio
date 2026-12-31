package com.rotalex.videostudio.core.engine.androidapp

/**
 * Lifecycle and process-death restore model: what is saved, where, and how
 * the app reconstructs itself after the system kills it in the background.
 *
 * Android gives three tiers: in-memory state (lost), saved instance state
 * (small, survives process death, ~1 MB Binder limit), and persistent
 * storage (Room/DataStore). This file assigns every piece of app state to
 * a tier and implements the saved-state codec with a size guard.
 */
public enum class StateTier {
    /** ViewModel/store memory only. */
    MEMORY,

    /** SavedStateHandle / onSaveInstanceState bundle. Small and fast. */
    SAVED_STATE,

    /** Room / DataStore / files. Survives everything short of uninstall. */
    PERSISTENT,
}

public data class StateAssignment(
    public val name: String,
    public val tier: StateTier,
    public val rationale: String,
)

public val STATE_ASSIGNMENTS: List<StateAssignment> =
    listOf(
        StateAssignment("navigation stacks", StateTier.SAVED_STATE, "restore exact screen"),
        StateAssignment("editor playhead/selection", StateTier.SAVED_STATE, "resume editing"),
        StateAssignment("editor document", StateTier.PERSISTENT, "autosaved to Room"),
        StateAssignment("undo stack", StateTier.MEMORY, "acceptable to lose on death"),
        StateAssignment("outbox mutations", StateTier.PERSISTENT, "offline work must survive"),
        StateAssignment("render queue", StateTier.PERSISTENT, "WorkManager also persists"),
        StateAssignment("settings", StateTier.PERSISTENT, "DataStore"),
        StateAssignment("session tokens", StateTier.PERSISTENT, "Keystore-backed storage"),
        StateAssignment("scroll positions", StateTier.SAVED_STATE, "list state"),
        StateAssignment("search query", StateTier.SAVED_STATE, "half-typed search"),
        StateAssignment("preview playback", StateTier.MEMORY, "recreates from playhead"),
        StateAssignment("banners", StateTier.MEMORY, "transient"),
        StateAssignment("inbox", StateTier.PERSISTENT, "notifications history"),
        StateAssignment("cache index", StateTier.PERSISTENT, "eviction bookkeeping"),
    )

/** The saved-state bundle content, before Android Bundle conversion. */
public data class SavedAppState(
    public val navEncoded: String,
    public val editorProjectId: String? = null,
    public val editorVideoId: String? = null,
    public val editorPlayheadMs: Long = 0,
    public val editorSelection: List<String> = emptyList(),
    public val editorPanel: String? = null,
    public val projectListQuery: String = "",
    public val projectListScrollIndex: Int = 0,
    public val savedAtMs: EpochMs = 0,
) {
    /** Rough serialised size; the Binder transaction limit is ~1 MB total. */
    public fun estimatedBytes(): Int {
        var bytes = navEncoded.encodeToByteArray().size + 256
        bytes += editorSelection.sumOf { it.encodeToByteArray().size + 8 }
        bytes += projectListQuery.encodeToByteArray().size
        return bytes
    }

    public fun fitsSavedStateLimit(limitBytes: Int = MAX_SAVED_STATE_BYTES): Boolean = estimatedBytes() <= limitBytes

    /**
     * Trims the least valuable parts until the bundle fits: selection first,
     * then search query. Navigation is never trimmed.
     */
    public fun trimmedToFit(limitBytes: Int = MAX_SAVED_STATE_BYTES): SavedAppState {
        var current = this
        if (current.fitsSavedStateLimit(limitBytes)) return current
        current = current.copy(editorSelection = emptyList())
        if (current.fitsSavedStateLimit(limitBytes)) return current
        current = current.copy(projectListQuery = "")
        return current
    }

    public companion object {
        /** Conservative: leave room for the rest of the activity state. */
        public const val MAX_SAVED_STATE_BYTES: Int = 100_000
    }
}

public object SavedStateCodec {
    private const val VERSION = "1"

    public fun encode(state: SavedAppState): String {
        val map = LinkedHashMap<String, String>()
        map["version"] = VERSION
        map["nav"] = state.navEncoded
        state.editorProjectId?.let { map["editor.projectId"] = it }
        state.editorVideoId?.let { map["editor.videoId"] = it }
        map["editor.playheadMs"] = state.editorPlayheadMs.toString()
        if (state.editorSelection.isNotEmpty()) {
            map["editor.selection"] = state.editorSelection.joinToString(",")
        }
        state.editorPanel?.let { map["editor.panel"] = it }
        if (state.projectListQuery.isNotEmpty()) {
            map["projects.query"] = state.projectListQuery
        }
        map["projects.scrollIndex"] = state.projectListScrollIndex.toString()
        map["savedAtMs"] = state.savedAtMs.toString()
        return LineCodec.encodeMap(map)
    }

    public fun decode(text: String): SavedAppState? {
        val map = LineCodec.decodeMap(text) ?: return null
        if (map["version"] != VERSION) return null
        val nav = map["nav"] ?: return null
        return SavedAppState(
            navEncoded = nav,
            editorProjectId = map["editor.projectId"],
            editorVideoId = map["editor.videoId"],
            editorPlayheadMs = map["editor.playheadMs"]?.toLongOrNull() ?: 0,
            editorSelection =
                map["editor.selection"]
                    ?.split(',')
                    ?.filter { it.isNotEmpty() } ?: emptyList(),
            editorPanel = map["editor.panel"],
            projectListQuery = map["projects.query"] ?: "",
            projectListScrollIndex = map["projects.scrollIndex"]?.toIntOrNull() ?: 0,
            savedAtMs = map["savedAtMs"]?.toLongOrNull() ?: 0,
        )
    }
}

/** Builds the saved state from live app state (called on backgrounding). */
public fun captureSavedState(
    app: AppState,
    editor: EditorSessionState?,
    projectListQuery: String,
    projectListScrollIndex: Int,
    nowMs: EpochMs,
): SavedAppState =
    SavedAppState(
        navEncoded = NavStateCodec.encode(app.nav),
        editorProjectId = editor?.projectId?.value,
        editorVideoId = editor?.videoId?.value,
        editorPlayheadMs = editor?.playheadMs ?: 0,
        editorSelection = editor?.selection?.clipIds?.toList() ?: emptyList(),
        editorPanel = editor?.panel?.name,
        projectListQuery = projectListQuery,
        projectListScrollIndex = projectListScrollIndex,
        savedAtMs = nowMs,
    ).trimmedToFit()

public sealed interface RestoreOutcome {
    /** Fresh start: no saved state, or it was too old/corrupt. */
    public data class FreshStart(
        public val reason: String,
    ) : RestoreOutcome

    public data class Restored(
        public val nav: NavState,
        public val editorProjectId: ProjectId?,
        public val editorVideoId: VideoId?,
        public val editorPlayheadMs: Long,
        public val editorSelection: List<String>,
        public val projectListQuery: String,
    ) : RestoreOutcome
}

/**
 * Restores after process death. Saved state older than [maxAgeMs] is
 * discarded (the user has moved on; landing mid-editor from yesterday is
 * worse than landing home), and a signed-out session never restores into
 * account screens.
 */
public fun restoreSavedState(
    encoded: String?,
    nowMs: EpochMs,
    session: SessionState,
    onboardingDone: Boolean,
    maxAgeMs: Long = 24L * 3600 * 1000,
): RestoreOutcome {
    if (encoded.isNullOrBlank()) return RestoreOutcome.FreshStart("no saved state")
    val saved =
        SavedStateCodec.decode(encoded)
            ?: return RestoreOutcome.FreshStart("corrupt saved state")
    if (nowMs - saved.savedAtMs > maxAgeMs) {
        return RestoreOutcome.FreshStart("saved state too old")
    }
    val nav =
        NavStateCodec.decode(saved.navEncoded)
            ?: return RestoreOutcome.FreshStart("corrupt navigation state")

    val signedIn = session.canShowAccountData
    val safeNav =
        when {
            !onboardingDone -> NavState.initial(signedIn = signedIn, onboardingDone = false)
            !signedIn && nav.current.requiresAuth -> nav.onSignedOut()
            else -> nav.copy(signedIn = signedIn)
        }
    return RestoreOutcome.Restored(
        nav = safeNav,
        editorProjectId = projectIdOrNull(saved.editorProjectId),
        editorVideoId = videoIdOrNull(saved.editorVideoId),
        editorPlayheadMs = saved.editorPlayheadMs.coerceAtLeast(0),
        editorSelection = saved.editorSelection,
        projectListQuery = saved.projectListQuery,
    )
}

/** App lifecycle phases the model reacts to (mirrors AndroidX Lifecycle). */
public enum class AppLifecyclePhase {
    CREATED,
    STARTED,
    RESUMED,
    PAUSED,
    STOPPED,
    DESTROYED,
}

public sealed interface LifecycleAction {
    public data object CaptureSavedState : LifecycleAction

    public data object FlushAutosave : LifecycleAction

    public data object PausePreview : LifecycleAction

    public data object RefreshConnectivity : LifecycleAction

    public data object CheckTokenExpiry : LifecycleAction

    public data object StartSyncIfNeeded : LifecycleAction

    public data object ReleasePlayer : LifecycleAction

    public data object UpdateWidget : LifecycleAction
}

/** What the app does on each lifecycle transition. Pure policy table. */
public fun lifecycleActions(
    from: AppLifecyclePhase,
    to: AppLifecyclePhase,
    editorDirty: Boolean,
    previewPlaying: Boolean,
): List<LifecycleAction> {
    val actions = ArrayList<LifecycleAction>()
    when (to) {
        AppLifecyclePhase.RESUMED -> {
            actions += LifecycleAction.RefreshConnectivity
            actions += LifecycleAction.CheckTokenExpiry
            actions += LifecycleAction.StartSyncIfNeeded
        }
        AppLifecyclePhase.PAUSED -> {
            if (previewPlaying) actions += LifecycleAction.PausePreview
            if (editorDirty) actions += LifecycleAction.FlushAutosave
        }
        AppLifecyclePhase.STOPPED -> {
            actions += LifecycleAction.CaptureSavedState
            if (editorDirty) actions += LifecycleAction.FlushAutosave
            actions += LifecycleAction.UpdateWidget
        }
        AppLifecyclePhase.DESTROYED -> {
            actions += LifecycleAction.ReleasePlayer
        }
        else -> Unit
    }
    return actions
}

/**
 * Cold-start routing: where the first frame lands given everything known
 * before the UI composes. Splash is a window background, not a screen the
 * user waits on — this decides the first real destination.
 */
public sealed interface ColdStartRoute {
    public data object Onboarding : ColdStartRoute

    public data object SignIn : ColdStartRoute

    public data class RestoredScreen(
        public val nav: NavState,
    ) : ColdStartRoute

    public data object Home : ColdStartRoute
}

public fun coldStartRoute(
    onboardingDone: Boolean,
    session: SessionState,
    savedStateEncoded: String?,
    nowMs: EpochMs,
): ColdStartRoute {
    if (!onboardingDone) return ColdStartRoute.Onboarding
    val restored = restoreSavedState(savedStateEncoded, nowMs, session, onboardingDone)
    if (restored is RestoreOutcome.Restored) {
        return ColdStartRoute.RestoredScreen(restored.nav)
    }
    return if (session.canShowAccountData) ColdStartRoute.Home else ColdStartRoute.SignIn
}
