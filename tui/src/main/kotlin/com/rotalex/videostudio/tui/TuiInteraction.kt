package com.rotalex.videostudio.tui

/** Primary destinations of the interactive terminal UI. */
enum class TuiSection(
    val label: String,
) {
    Overview("Overview"),
    Accounts("Accounts"),
    Jobs("Jobs"),
    Actions("Actions"),
}

/** Connection field being edited from the placeholder screen. */
enum class TuiEditField {
    Server,
    Token,
}

/**
 * Immutable interaction state of the interactive TUI: current
 * section, row cursor, help overlay, last status/detail, and
 * the manual connection edit drafts. Every key press produces
 * a new state through [handleTuiKey]; rendering is a pure
 * function of state plus snapshot.
 */
data class TuiUiState(
    val section: TuiSection = TuiSection.Overview,
    val selected: Int = 0,
    val showHelp: Boolean = false,
    val status: String? = null,
    val detail: String? = null,
    val editing: TuiEditField? = null,
    val serverDraft: String = "",
    val tokenDraft: String = "",
)

/** Side effect the terminal host must perform after a key. */
sealed interface TuiEffect {
    /** No side effect; only the state changed. */
    data object None : TuiEffect

    /** Leave the TUI and restore the terminal. */
    data object Quit : TuiEffect

    /** Reload the snapshot (and re-probe the server). */
    data object Refresh : TuiEffect

    /** Execute one catalog action, optionally for a job. */
    data class Activate(
        val actionId: String,
        val jobId: String? = null,
    ) : TuiEffect

    /** Probe the manually edited server coordinates. */
    data class Reconnect(
        val serverUrl: String,
        val token: String?,
    ) : TuiEffect
}

/** New state plus the effect requested by one key press. */
data class TuiKeyResult(
    val state: TuiUiState,
    val effect: TuiEffect = TuiEffect.None,
)

/** Selectable row count of [section] for [snapshot]. */
fun tuiRowCount(
    snapshot: TuiSnapshot,
    section: TuiSection,
): Int =
    when (section) {
        TuiSection.Overview -> 1
        TuiSection.Accounts -> snapshot.accounts.size
        TuiSection.Jobs -> snapshot.jobs.size
        TuiSection.Actions -> snapshot.actions.size
    }

/**
 * Applies one key to the TUI state. [key] uses the Mosaic key
 * names (`ArrowDown`, `Enter`, `Escape`, `Tab`, single
 * characters, ...). When [connected] is false the dashboard
 * is replaced by the full connection placeholder: only quit,
 * retry, help, and manual server/token editing respond.
 */
fun handleTuiKey(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    connected: Boolean,
    key: String,
    ctrl: Boolean = false,
    shift: Boolean = false,
): TuiKeyResult {
    if (ctrl && (key == "c" || key == "C")) {
        return TuiKeyResult(state, TuiEffect.Quit)
    }
    if (state.editing != null) {
        return handleEditKey(state, key)
    }
    if (state.showHelp) {
        return when (key) {
            "Escape", "?", "q" -> TuiKeyResult(state.copy(showHelp = false))
            else -> TuiKeyResult(state)
        }
    }
    if (!connected) {
        return when (key) {
            "q", "Escape" -> TuiKeyResult(state, TuiEffect.Quit)
            "r" -> TuiKeyResult(state.copy(status = "Retrying…"), TuiEffect.Refresh)
            "c" ->
                TuiKeyResult(
                    state.copy(editing = TuiEditField.Server, status = null),
                )
            "?" -> TuiKeyResult(state.copy(showHelp = true))
            else ->
                TuiKeyResult(
                    state.copy(status = "Not connected — r retry · c change server · q quit"),
                )
        }
    }
    return handleDashboardKey(state, snapshot, key, shift)
}

private fun handleEditKey(
    state: TuiUiState,
    key: String,
): TuiKeyResult =
    when (key) {
        "Escape" -> TuiKeyResult(state.copy(editing = null, status = "Edit cancelled"))
        "Tab" ->
            TuiKeyResult(
                state.copy(
                    editing =
                        if (state.editing == TuiEditField.Server) {
                            TuiEditField.Token
                        } else {
                            TuiEditField.Server
                        },
                ),
            )
        "Enter" ->
            if (state.editing == TuiEditField.Server) {
                if (state.serverDraft.isBlank()) {
                    TuiKeyResult(state.copy(status = "Server address is required"))
                } else {
                    TuiKeyResult(state.copy(editing = TuiEditField.Token, status = null))
                }
            } else {
                TuiKeyResult(
                    state.copy(editing = null, status = "Connecting…"),
                    TuiEffect.Reconnect(
                        serverUrl = state.serverDraft.trim().trimEnd('/'),
                        token = state.tokenDraft.trim().takeIf { it.isNotEmpty() },
                    ),
                )
            }
        "Backspace", "Delete" ->
            TuiKeyResult(
                if (state.editing == TuiEditField.Server) {
                    state.copy(serverDraft = state.serverDraft.dropLast(1))
                } else {
                    state.copy(tokenDraft = state.tokenDraft.dropLast(1))
                },
            )
        else ->
            if (key.length == 1) {
                TuiKeyResult(
                    if (state.editing == TuiEditField.Server) {
                        state.copy(serverDraft = state.serverDraft + key)
                    } else {
                        state.copy(tokenDraft = state.tokenDraft + key)
                    },
                )
            } else {
                TuiKeyResult(state)
            }
    }

private fun handleDashboardKey(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    key: String,
    shift: Boolean,
): TuiKeyResult {
    sectionTarget(state.section, key, shift)?.let { target ->
        return TuiKeyResult(state.copy(section = target, selected = 0, detail = null))
    }
    val rows = tuiRowCount(snapshot, state.section)
    fun move(delta: Int): TuiKeyResult {
        val target =
            if (rows == 0) {
                0
            } else {
                (state.selected + delta).coerceIn(0, rows - 1)
            }
        return TuiKeyResult(state.copy(selected = target, detail = null))
    }
    return when (key) {
        "q" -> TuiKeyResult(state, TuiEffect.Quit)
        "r" -> TuiKeyResult(state.copy(status = "Refreshing…"), TuiEffect.Refresh)
        "?" -> TuiKeyResult(state.copy(showHelp = true))
        "Escape" -> TuiKeyResult(state.copy(detail = null, status = null))
        "c" -> TuiKeyResult(state.copy(editing = TuiEditField.Server, status = null))
        "ArrowDown", "j" -> move(1)
        "ArrowUp", "k" -> move(-1)
        "PageDown" -> move(PAGE_STEP)
        "PageUp" -> move(-PAGE_STEP)
        "Home", "g" -> move(-rows)
        "End", "G" -> move(rows)
        "Enter" -> activate(state, snapshot)
        else -> TuiKeyResult(state)
    }
}

private fun sectionTarget(
    current: TuiSection,
    key: String,
    shift: Boolean,
): TuiSection? {
    val sections = TuiSection.entries
    val index = sections.indexOf(current)
    return when (key) {
        "Tab" ->
            sections[(index + if (shift) sections.size - 1 else 1) % sections.size]
        "ArrowRight", "l" -> sections[(index + 1) % sections.size]
        "ArrowLeft", "h" -> sections[(index + sections.size - 1) % sections.size]
        "1", "2", "3", "4" -> sections[key.toInt() - 1]
        else -> null
    }
}

private fun activate(
    state: TuiUiState,
    snapshot: TuiSnapshot,
): TuiKeyResult =
    when (state.section) {
        TuiSection.Actions -> {
            val action = snapshot.actions.getOrNull(state.selected)
            when {
                action == null ->
                    TuiKeyResult(state.copy(status = "No action selected"))
                !action.enabled ->
                    TuiKeyResult(
                        state.copy(status = "${action.label} is unavailable: ${action.detail}"),
                    )
                else ->
                    TuiKeyResult(
                        state.copy(status = "Running ${action.label}…"),
                        TuiEffect.Activate(
                            actionId = action.id,
                            jobId =
                                if (action.id == "open-job" || action.id == "cancel-job") {
                                    snapshot.jobs.firstOrNull {
                                        it.state.lowercase() !in TERMINAL_JOB_STATES
                                    }?.id ?: snapshot.jobs.firstOrNull()?.id
                                } else {
                                    null
                                },
                        ),
                    )
            }
        }
        TuiSection.Jobs -> {
            val job = snapshot.jobs.getOrNull(state.selected)
            if (job == null) {
                TuiKeyResult(state.copy(status = "No job selected"))
            } else {
                TuiKeyResult(
                    state.copy(status = "Opening job ${job.id}…"),
                    TuiEffect.Activate(actionId = "open-job", jobId = job.id),
                )
            }
        }
        TuiSection.Accounts -> {
            val account = snapshot.accounts.getOrNull(state.selected)
            if (account == null) {
                TuiKeyResult(state.copy(status = "No account selected"))
            } else {
                TuiKeyResult(
                    state.copy(
                        detail = "${account.id} · ${account.label} · ${account.status}",
                    ),
                )
            }
        }
        TuiSection.Overview ->
            TuiKeyResult(
                state.copy(
                    detail =
                        "${snapshot.accounts.size} accounts · " +
                            "${snapshot.jobs.size} jobs · " +
                            "${snapshot.gateAlerts.size} gate alerts",
                ),
            )
    }

private val TERMINAL_JOB_STATES = setOf("done", "failed", "cancelled", "canceled")
private const val PAGE_STEP: Int = 5
