package com.rotalex.videostudio.tui

private const val PAGE_STEP = 10

/** A destructive action waiting for an explicit yes before it runs. */
data class TuiPendingConfirmation(
    val actionId: String,
    val jobId: String?,
    val prompt: String,
)

/**
 * The complete interactive state of the dashboard.
 *
 * Pure data: [TuiReducer] turns keys into a new state plus at most one
 * [TuiEffect], so every keyboard behavior is unit-testable without a
 * terminal. Selections are kept per panel, so tabbing away and back
 * restores the exact row.
 */
data class TuiState(
    val snapshot: TuiSnapshot,
    val mode: TuiMode = TuiMode.Live,
    val panel: TuiPanel = TuiPanel.Board,
    val selections: Map<TuiPanel, Int> = emptyMap(),
    val showHelp: Boolean = false,
    val pendingConfirmation: TuiPendingConfirmation? = null,
    val status: String = "",
    val statusIsError: Boolean = false,
    val detailLines: List<String> = emptyList(),
    val refreshing: Boolean = false,
    val refreshCount: Int = 0,
) {
    /** The selected row index inside [target], clamped to its row count. */
    fun selectedIndex(target: TuiPanel = panel): Int {
        val rows = panelRows(target, snapshot)
        return (selections[target] ?: 0).coerceIn(0, rows.lastIndex.coerceAtLeast(0))
    }

    /** The currently selected row of the focused panel. */
    fun selectedRow(): TuiRow = panelRows(panel, snapshot)[selectedIndex()]

    /** The job id selected in the Jobs panel, if a real job row is selected. */
    fun selectedJobId(): String? = panelRows(TuiPanel.Jobs, snapshot).getOrNull(selectedIndex(TuiPanel.Jobs))?.refId

    /** True while example data is shown and actions must stay disabled. */
    val isPlaceholder: Boolean get() = mode is TuiMode.Placeholder
}

/** One keyboard intent, already decoded from the terminal key event. */
sealed interface TuiKey {
    data object Up : TuiKey

    data object Down : TuiKey

    data object Left : TuiKey

    data object Right : TuiKey

    data object Tab : TuiKey

    data object BackTab : TuiKey

    data object Enter : TuiKey

    data object Escape : TuiKey

    data object Quit : TuiKey

    data object Refresh : TuiKey

    data object AutoRefresh : TuiKey

    data object Help : TuiKey

    data object Confirm : TuiKey

    data object CancelJob : TuiKey

    data object Home : TuiKey

    data object End : TuiKey

    data object PageUp : TuiKey

    data object PageDown : TuiKey

    data class PanelJump(
        val index: Int,
    ) : TuiKey

    data object Other : TuiKey
}

/** A side effect the UI layer must perform after a transition. */
sealed interface TuiEffect {
    data object None : TuiEffect

    data object Quit : TuiEffect

    data object Refresh : TuiEffect

    data class Execute(
        val actionId: String,
        val jobId: String?,
    ) : TuiEffect
}

/** The result of reducing one key: the next state and its effect. */
data class TuiTransition(
    val state: TuiState,
    val effect: TuiEffect = TuiEffect.None,
)

private val NAMED_KEYS: Map<String, TuiKey> =
    mapOf(
        "Enter" to TuiKey.Enter,
        "Escape" to TuiKey.Escape,
        "ArrowUp" to TuiKey.Up,
        "k" to TuiKey.Up,
        "ArrowDown" to TuiKey.Down,
        "j" to TuiKey.Down,
        "ArrowLeft" to TuiKey.Left,
        "h" to TuiKey.Left,
        "ArrowRight" to TuiKey.Right,
        "l" to TuiKey.Right,
        "PageUp" to TuiKey.PageUp,
        "PageDown" to TuiKey.PageDown,
        "Home" to TuiKey.Home,
        "g" to TuiKey.Home,
        "End" to TuiKey.End,
        "G" to TuiKey.End,
        "q" to TuiKey.Quit,
        "r" to TuiKey.Refresh,
        "?" to TuiKey.Help,
        "y" to TuiKey.Confirm,
        "n" to TuiKey.Escape,
        "c" to TuiKey.CancelJob,
    )

/**
 * Decodes one Mosaic key event (`KeyEvent.key` plus modifiers) into a
 * [TuiKey]. Mosaic reports named keys as `Tab`, `Enter`, `Escape`,
 * `ArrowUp` and friends, and printable keys as the character itself.
 */
fun tuiKeyFor(
    key: String,
    shift: Boolean = false,
    ctrl: Boolean = false,
): TuiKey =
    when {
        ctrl -> TuiKey.Other
        key == "Tab" -> if (shift) TuiKey.BackTab else TuiKey.Tab
        key.length == 1 && key[0] in '1'..'5' -> TuiKey.PanelJump(key[0] - '1')
        else -> NAMED_KEYS[key] ?: TuiKey.Other
    }

/**
 * The pure keyboard reducer of the dashboard.
 *
 * Modal layers win first: a pending confirmation only accepts confirm or
 * abort, the help overlay only accepts close keys, and `q` never quits
 * from inside a modal. Placeholder mode keeps navigation, help and
 * refresh fully working while every execution is refused with its reason.
 */
object TuiReducer {
    /** Reduces one [key] against [state]. */
    fun reduce(
        state: TuiState,
        key: TuiKey,
    ): TuiTransition {
        val pending = state.pendingConfirmation
        return when {
            pending != null -> reduceConfirmation(state, pending, key)
            state.showHelp -> reduceHelp(state, key)
            else -> reduceMain(state, key)
        }
    }

    /** Folds a freshly loaded [source] in, keeping panel and selections. */
    fun onSnapshot(
        state: TuiState,
        source: TuiSource,
    ): TuiState {
        val clamped =
            TuiPanel.entries.associateWith { target ->
                val last = panelRows(target, source.snapshot).lastIndex.coerceAtLeast(0)
                (state.selections[target] ?: 0).coerceIn(0, last)
            }
        val becameLive = state.isPlaceholder && source.mode is TuiMode.Live
        return state.copy(
            snapshot = source.snapshot,
            mode = source.mode,
            selections = clamped,
            refreshing = false,
            refreshCount = state.refreshCount + 1,
            status = if (becameLive) "Workspace connected — live data." else state.status,
            statusIsError = if (becameLive) false else state.statusIsError,
        )
    }

    /** Folds one executed action result into the status and detail lines. */
    fun onActionResult(
        state: TuiState,
        result: TuiActionResult,
    ): TuiState =
        state.copy(
            status = result.message,
            statusIsError = !result.ok,
            detailLines =
                result.detail
                    .lineSequence()
                    .filter { it.isNotBlank() }
                    .toList(),
        )

    /** Records a failed refresh without losing the last good snapshot. */
    fun onRefreshFailed(
        state: TuiState,
        message: String,
    ): TuiState =
        state.copy(
            refreshing = false,
            status = "Refresh failed: $message",
            statusIsError = true,
        )

    private fun reduceConfirmation(
        state: TuiState,
        pending: TuiPendingConfirmation,
        key: TuiKey,
    ): TuiTransition =
        when (key) {
            TuiKey.Confirm, TuiKey.Enter ->
                TuiTransition(
                    state.copy(pendingConfirmation = null, status = "Working…", statusIsError = false),
                    TuiEffect.Execute(pending.actionId, pending.jobId),
                )
            TuiKey.Escape, TuiKey.Quit ->
                TuiTransition(
                    state.copy(
                        pendingConfirmation = null,
                        status = "Cancelled — nothing was executed.",
                        statusIsError = false,
                    ),
                )
            else -> TuiTransition(state)
        }

    private fun reduceHelp(
        state: TuiState,
        key: TuiKey,
    ): TuiTransition =
        when (key) {
            TuiKey.Help, TuiKey.Escape, TuiKey.Quit, TuiKey.Enter ->
                TuiTransition(state.copy(showHelp = false))
            else -> TuiTransition(state)
        }

    private fun reduceMain(
        state: TuiState,
        key: TuiKey,
    ): TuiTransition =
        when (key) {
            TuiKey.Quit -> TuiTransition(state, TuiEffect.Quit)
            TuiKey.Help -> TuiTransition(state.copy(showHelp = true))
            TuiKey.Refresh -> refresh(state, announce = true)
            TuiKey.AutoRefresh -> refresh(state, announce = false)
            TuiKey.Enter -> TuiActivation.activate(state)
            TuiKey.CancelJob -> TuiActivation.requestCancelJob(state)
            TuiKey.Escape -> TuiTransition(state.copy(status = "", detailLines = emptyList()))
            TuiKey.Confirm, TuiKey.Other -> TuiTransition(state)
            else -> reduceNavigation(state, key)
        }

    private fun reduceNavigation(
        state: TuiState,
        key: TuiKey,
    ): TuiTransition =
        when (key) {
            TuiKey.Tab, TuiKey.Right -> TuiNavigation.focus(state, state.panel.next())
            TuiKey.BackTab, TuiKey.Left -> TuiNavigation.focus(state, state.panel.previous())
            is TuiKey.PanelJump -> TuiNavigation.focus(state, TuiPanel.entries[key.index])
            TuiKey.Up -> TuiNavigation.move(state, -1)
            TuiKey.Down -> TuiNavigation.move(state, 1)
            TuiKey.PageUp -> TuiNavigation.move(state, -PAGE_STEP)
            TuiKey.PageDown -> TuiNavigation.move(state, PAGE_STEP)
            TuiKey.Home -> TuiNavigation.moveTo(state, 0)
            TuiKey.End -> TuiNavigation.moveTo(state, Int.MAX_VALUE)
            else -> TuiTransition(state)
        }

    private fun refresh(
        state: TuiState,
        announce: Boolean,
    ): TuiTransition =
        if (state.refreshing) {
            TuiTransition(state)
        } else {
            val next =
                if (announce) {
                    state.copy(refreshing = true, status = "Refreshing…", statusIsError = false)
                } else {
                    state.copy(refreshing = true)
                }
            TuiTransition(next, TuiEffect.Refresh)
        }
}
