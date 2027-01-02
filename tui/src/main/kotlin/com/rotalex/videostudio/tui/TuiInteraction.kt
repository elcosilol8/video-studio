package com.rotalex.videostudio.tui

/** Primary destinations of the interactive terminal UI. */
enum class TuiSection(
    val label: String,
) {
    Overview("Overview"),
    Projects("Projects"),
    Accounts("Accounts"),
    Jobs("Jobs"),
    Actions("Actions"),
}

/** Connection field being edited from the placeholder screen. */
enum class TuiEditField {
    Server,
    Token,
}

/** Project field being edited in the create-project form. */
enum class TuiProjectField {
    Name,
    Account,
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
    val creatingProject: TuiProjectField? = null,
    val projectNameDraft: String = "",
    val projectAccountDraft: String = "",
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

    /** Create one project on the connected server. */
    data class CreateProject(
        val name: String,
        val account: String,
    ) : TuiEffect
}

/** New state plus the effect requested by one key press. */
data class TuiKeyResult(
    val state: TuiUiState,
    val effect: TuiEffect = TuiEffect.None,
)

/**
 * One key press as reported by the terminal host. [key] uses
 * the Mosaic key names (`ArrowDown`, `Enter`, `Escape`,
 * `Tab`, single characters, ...); [ctrl] and [shift] are the
 * modifiers held during the press.
 */
data class TuiKeyEvent(
    val key: String,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
)

/** Selectable row count of [section] for [snapshot]. */
fun tuiRowCount(
    snapshot: TuiSnapshot,
    section: TuiSection,
): Int =
    when (section) {
        TuiSection.Overview -> 1
        TuiSection.Projects -> snapshot.projects.size
        TuiSection.Accounts -> snapshot.accounts.size
        TuiSection.Jobs -> snapshot.jobs.size
        TuiSection.Actions -> snapshot.actions.size
    }

/**
 * Applies one key to the TUI state. When [connected] is
 * false the dashboard is replaced by the full connection
 * placeholder: only quit, retry, help, and manual
 * server/token editing respond. [localMode] is the explicit
 * `--local` workspace dashboard: it counts as connected for
 * navigation, but server-backed actions such as creating a
 * project refuse instead of pretending to work offline.
 */
fun handleTuiKey(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    connected: Boolean,
    event: TuiKeyEvent,
    localMode: Boolean = false,
): TuiKeyResult =
    when {
        event.ctrl && (event.key == "c" || event.key == "C") -> {
            TuiKeyResult(state, TuiEffect.Quit)
        }

        state.editing != null -> {
            handleEditKey(state, event.key)
        }

        state.creatingProject != null -> {
            handleProjectFormKey(state, event.key)
        }

        state.showHelp -> {
            when (event.key) {
                "Escape", "?", "q" -> TuiKeyResult(state.copy(showHelp = false))
                else -> TuiKeyResult(state)
            }
        }

        !connected -> {
            handleDisconnectedKey(state, event.key)
        }

        else -> {
            handleDashboardKey(state, snapshot, event, localMode)
        }
    }

private fun handleDisconnectedKey(
    state: TuiUiState,
    key: String,
): TuiKeyResult =
    when (key) {
        "q", "Escape" -> {
            TuiKeyResult(state, TuiEffect.Quit)
        }

        "r" -> {
            TuiKeyResult(state.copy(status = "Retrying…"), TuiEffect.Refresh)
        }

        "c" -> {
            TuiKeyResult(
                state.copy(editing = TuiEditField.Server, status = null),
            )
        }

        "?" -> {
            TuiKeyResult(state.copy(showHelp = true))
        }

        else -> {
            TuiKeyResult(
                state.copy(status = "Not connected — r retry · c change server · q quit"),
            )
        }
    }

private fun handleEditKey(
    state: TuiUiState,
    key: String,
): TuiKeyResult =
    when (key) {
        "Escape" -> {
            TuiKeyResult(state.copy(editing = null, status = "Edit cancelled"))
        }

        "Tab" -> {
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
        }

        "Enter" -> {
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
        }

        "Backspace", "Delete" -> {
            TuiKeyResult(
                if (state.editing == TuiEditField.Server) {
                    state.copy(serverDraft = state.serverDraft.dropLast(1))
                } else {
                    state.copy(tokenDraft = state.tokenDraft.dropLast(1))
                },
            )
        }

        else -> {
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
    }

private fun handleProjectFormKey(
    state: TuiUiState,
    key: String,
): TuiKeyResult =
    when (key) {
        "Escape" -> {
            TuiKeyResult(
                state.copy(creatingProject = null, status = "Create project cancelled"),
            )
        }

        "Tab" -> {
            TuiKeyResult(
                state.copy(
                    creatingProject =
                        if (state.creatingProject == TuiProjectField.Name) {
                            TuiProjectField.Account
                        } else {
                            TuiProjectField.Name
                        },
                ),
            )
        }

        "Enter" -> {
            submitProjectForm(state)
        }

        "Backspace", "Delete" -> {
            TuiKeyResult(
                if (state.creatingProject == TuiProjectField.Name) {
                    state.copy(projectNameDraft = state.projectNameDraft.dropLast(1))
                } else {
                    state.copy(projectAccountDraft = state.projectAccountDraft.dropLast(1))
                },
            )
        }

        else -> {
            if (key.length == 1) {
                TuiKeyResult(
                    if (state.creatingProject == TuiProjectField.Name) {
                        state.copy(projectNameDraft = state.projectNameDraft + key)
                    } else {
                        state.copy(projectAccountDraft = state.projectAccountDraft + key)
                    },
                )
            } else {
                TuiKeyResult(state)
            }
        }
    }

private fun submitProjectForm(state: TuiUiState): TuiKeyResult =
    when {
        state.projectNameDraft.isBlank() -> {
            TuiKeyResult(
                state.copy(
                    creatingProject = TuiProjectField.Name,
                    status = "Project name is required",
                ),
            )
        }

        state.creatingProject == TuiProjectField.Name -> {
            TuiKeyResult(
                state.copy(creatingProject = TuiProjectField.Account, status = null),
            )
        }

        state.projectAccountDraft.isBlank() -> {
            TuiKeyResult(state.copy(status = "Account is required"))
        }

        else -> {
            TuiKeyResult(
                state.copy(
                    creatingProject = null,
                    status = "Creating project…",
                ),
                TuiEffect.CreateProject(
                    name = state.projectNameDraft.trim(),
                    account = state.projectAccountDraft.trim(),
                ),
            )
        }
    }

private fun handleDashboardKey(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    event: TuiKeyEvent,
    localMode: Boolean,
): TuiKeyResult {
    sectionTarget(state.section, event.key, event.shift)?.let { target ->
        return TuiKeyResult(state.copy(section = target, selected = 0, detail = null))
    }
    return movementResult(state, snapshot, event.key)
        ?: commandResult(state, snapshot, event.key, localMode)
}

private fun movementResult(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    key: String,
): TuiKeyResult? {
    val rows = tuiRowCount(snapshot, state.section)
    val delta =
        when (key) {
            "ArrowDown", "j" -> 1
            "ArrowUp", "k" -> -1
            "PageDown" -> PAGE_STEP
            "PageUp" -> -PAGE_STEP
            "Home", "g" -> -rows
            "End", "G" -> rows
            else -> return null
        }
    val target =
        if (rows == 0) {
            0
        } else {
            (state.selected + delta).coerceIn(0, rows - 1)
        }
    return TuiKeyResult(state.copy(selected = target, detail = null))
}

private fun commandResult(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    key: String,
    localMode: Boolean,
): TuiKeyResult =
    when (key) {
        "q" -> TuiKeyResult(state, TuiEffect.Quit)
        "r" -> TuiKeyResult(state.copy(status = "Refreshing…"), TuiEffect.Refresh)
        "?" -> TuiKeyResult(state.copy(showHelp = true))
        "Escape" -> TuiKeyResult(state.copy(detail = null, status = null))
        "c" -> TuiKeyResult(state.copy(editing = TuiEditField.Server, status = null))
        "n" -> openProjectForm(state, snapshot, localMode)
        "Enter" -> activate(state, snapshot)
        else -> TuiKeyResult(state)
    }

private fun openProjectForm(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    localMode: Boolean,
): TuiKeyResult =
    when {
        state.section != TuiSection.Projects -> {
            TuiKeyResult(state)
        }

        localMode -> {
            TuiKeyResult(
                state.copy(
                    status =
                        "Projects live on the server — restart without --local " +
                            "to create one",
                ),
            )
        }

        else -> {
            TuiKeyResult(
                state.copy(
                    creatingProject = TuiProjectField.Name,
                    projectNameDraft = "",
                    projectAccountDraft = snapshot.accounts.firstOrNull()?.id.orEmpty(),
                    status = null,
                    detail = null,
                ),
            )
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
        "Tab" -> {
            sections[(index + if (shift) sections.size - 1 else 1) % sections.size]
        }

        "ArrowRight", "l" -> {
            sections[(index + 1) % sections.size]
        }

        "ArrowLeft", "h" -> {
            sections[(index + sections.size - 1) % sections.size]
        }

        "1", "2", "3", "4", "5" -> {
            sections[key.toInt() - 1]
        }

        else -> {
            null
        }
    }
}

private fun activate(
    state: TuiUiState,
    snapshot: TuiSnapshot,
): TuiKeyResult =
    when (state.section) {
        TuiSection.Actions -> {
            activateAction(state, snapshot)
        }

        TuiSection.Jobs -> {
            activateJob(state, snapshot)
        }

        TuiSection.Projects -> {
            val project = snapshot.projects.getOrNull(state.selected)
            if (project == null) {
                TuiKeyResult(state.copy(status = "No project selected — n creates one"))
            } else {
                TuiKeyResult(
                    state.copy(
                        detail =
                            "${project.id} · ${project.name} · " +
                                "account ${project.account} · ${project.cueCount} cues",
                    ),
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

        TuiSection.Overview -> {
            TuiKeyResult(
                state.copy(
                    detail =
                        "${snapshot.projects.size} projects · " +
                            "${snapshot.accounts.size} accounts · " +
                            "${snapshot.jobs.size} jobs · " +
                            "${snapshot.gateAlerts.size} gate alerts",
                ),
            )
        }
    }

private const val PAGE_STEP: Int = 5
