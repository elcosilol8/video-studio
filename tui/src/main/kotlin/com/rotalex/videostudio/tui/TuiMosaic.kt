package com.rotalex.videostudio.tui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.jakewharton.mosaic.layout.onKeyEvent
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.runMosaicMain
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Text
import kotlinx.coroutines.awaitCancellation
import kotlin.system.exitProcess

/** The Mosaic main screen: the shared snapshot lines, one per row. */
@Composable
fun TuiScreen(snapshot: TuiSnapshot) {
    Column {
        for (line in tuiLines(snapshot)) {
            Text(line)
        }
    }
}

/**
 * Interactive Mosaic screen: section tabs, a movable cursor,
 * help, status/detail, the full connection placeholder when
 * disconnected, and manual server/token editing. Rendering
 * is [tuiInteractiveLines]; every key goes through
 * [handleTuiKey] and its effect is performed by the host
 * callbacks passed to [runTuiMosaic].
 */
@Composable
fun TuiInteractiveScreen(
    snapshot: TuiSnapshot,
    state: TuiUiState,
    connection: TuiConnection?,
    onKey: (event: TuiKeyEvent) -> Unit,
) {
    Column(
        modifier =
            Modifier.onKeyEvent { event ->
                onKey(TuiKeyEvent(event.key, event.ctrl, event.shift))
                true
            },
    ) {
        for (line in tuiInteractiveLines(snapshot, state, connection)) {
            Text(line)
        }
    }
}

/**
 * Runs the interactive TUI against the current terminal.
 * [onRefresh] reloads the local snapshot, [onActivate]
 * executes a catalog action, and [onReconnect] probes edited
 * server coordinates. Projects are server state: while
 * connected they are listed through [onListProjects] and
 * created through [onCreateProject], both defaulting to the
 * real studio API. A null [initialConnection] is the explicit
 * local-workspace mode; otherwise a disconnected connection
 * shows only the placeholder until a probe succeeds.
 */
fun runTuiMosaic(
    initialSnapshot: TuiSnapshot,
    initialConnection: TuiConnection?,
    onRefresh: () -> TuiSnapshot,
    onActivate: (actionId: String, jobId: String?) -> TuiActionResult,
    onReconnect: (serverUrl: String, token: String?) -> TuiConnection,
    onListProjects: (connection: TuiConnection) -> List<TuiProject> =
        { connection -> fetchTuiProjects(connection) },
    onCreateProject: (
        connection: TuiConnection,
        name: String,
        account: String,
    ) -> TuiProjectCreateOutcome =
        { connection, name, account -> createTuiProject(connection, name, account) },
) {
    runMosaicMain {
        LaunchedEffect(Unit) { awaitCancellation() }
        TuiMosaicHost(
            initialSnapshot = initialSnapshot,
            initialConnection = initialConnection,
            onRefresh = onRefresh,
            onActivate = onActivate,
            onReconnect = onReconnect,
            onListProjects = onListProjects,
            onCreateProject = onCreateProject,
        )
    }
}

@Composable
private fun TuiMosaicHost(
    initialSnapshot: TuiSnapshot,
    initialConnection: TuiConnection?,
    onRefresh: () -> TuiSnapshot,
    onActivate: (actionId: String, jobId: String?) -> TuiActionResult,
    onReconnect: (serverUrl: String, token: String?) -> TuiConnection,
    onListProjects: (connection: TuiConnection) -> List<TuiProject>,
    onCreateProject: (
        connection: TuiConnection,
        name: String,
        account: String,
    ) -> TuiProjectCreateOutcome,
) {
    val initial by remember {
        mutableStateOf(initialSnapshot.withProjects(initialConnection, onListProjects))
    }
    var snapshot by remember { mutableStateOf(initial.first) }
    var connection by remember { mutableStateOf(initialConnection) }
    var state by remember {
        mutableStateOf(
            TuiUiState(
                status = initial.second?.let { error -> "projects: $error" },
                serverDraft = initialConnection?.serverUrl.orEmpty(),
                tokenDraft = initialConnection?.token.orEmpty(),
            ),
        )
    }
    TuiInteractiveScreen(
        snapshot = snapshot,
        state = state,
        connection = connection,
        onKey = { event ->
            val result =
                handleTuiKey(
                    state = state,
                    snapshot = snapshot,
                    connected = connection?.connected ?: true,
                    event = event,
                    localMode = connection == null,
                )
            val applied =
                applyTuiEffect(
                    host = TuiHostState(snapshot, connection, result.state),
                    effect = result.effect,
                    onRefresh = onRefresh,
                    onActivate = onActivate,
                    onReconnect = onReconnect,
                    onListProjects = onListProjects,
                    onCreateProject = onCreateProject,
                )
            snapshot = applied.snapshot
            connection = applied.connection
            state = applied.state
        },
    )
}

/** Host-held values an effect can replace after a key press. */
internal data class TuiHostState(
    val snapshot: TuiSnapshot,
    val connection: TuiConnection?,
    val state: TuiUiState,
)

internal fun applyTuiEffect(
    host: TuiHostState,
    effect: TuiEffect,
    onRefresh: () -> TuiSnapshot,
    onActivate: (actionId: String, jobId: String?) -> TuiActionResult,
    onReconnect: (serverUrl: String, token: String?) -> TuiConnection,
    onListProjects: (connection: TuiConnection) -> List<TuiProject> =
        { connection -> fetchTuiProjects(connection) },
    onCreateProject: (
        connection: TuiConnection,
        name: String,
        account: String,
    ) -> TuiProjectCreateOutcome =
        { connection, name, account -> createTuiProject(connection, name, account) },
): TuiHostState =
    when (effect) {
        TuiEffect.None -> {
            host
        }

        TuiEffect.Quit -> {
            exitProcess(0)
        }

        TuiEffect.Refresh -> {
            val probed =
                host.connection?.let { current ->
                    onReconnect(current.serverUrl, current.token)
                }
            host.refreshed(
                connection = probed,
                status =
                    probed?.takeIf { !it.connected }?.message ?: "Refreshed",
                onRefresh = onRefresh,
                onListProjects = onListProjects,
            )
        }

        is TuiEffect.Activate -> {
            val outcome = onActivate(effect.actionId, effect.jobId)
            host.refreshed(
                connection = host.connection,
                status = outcome.message,
                detail = outcome.detail.takeIf { it.isNotBlank() },
                onRefresh = onRefresh,
                onListProjects = onListProjects,
            )
        }

        is TuiEffect.Reconnect -> {
            val probed = onReconnect(effect.serverUrl, effect.token)
            if (probed.connected) {
                host.refreshed(
                    connection = probed,
                    status = probed.message,
                    serverDraft = probed.serverUrl,
                    tokenDraft = probed.token.orEmpty(),
                    onRefresh = onRefresh,
                    onListProjects = onListProjects,
                )
            } else {
                host.copy(
                    connection = probed,
                    state =
                        host.state.copy(
                            status = probed.message,
                            serverDraft = probed.serverUrl,
                            tokenDraft = probed.token.orEmpty(),
                        ),
                )
            }
        }

        is TuiEffect.CreateProject -> {
            host.createProject(effect, onRefresh, onListProjects, onCreateProject)
        }
    }

private fun TuiHostState.createProject(
    effect: TuiEffect.CreateProject,
    onRefresh: () -> TuiSnapshot,
    onListProjects: (connection: TuiConnection) -> List<TuiProject>,
    onCreateProject: (
        connection: TuiConnection,
        name: String,
        account: String,
    ) -> TuiProjectCreateOutcome,
): TuiHostState {
    val current = connection
    if (current == null || !current.connected) {
        return copy(
            state =
                state.copy(
                    status = "Not connected — projects are created on the server",
                ),
        )
    }
    val outcome =
        runCatching { onCreateProject(current, effect.name, effect.account) }
            .getOrElse { error ->
                TuiProjectCreateOutcome(
                    result =
                        TuiActionResult(
                            actionId = "create-project",
                            ok = false,
                            message = error.message ?: "Could not create project",
                        ),
                )
            }
    if (!outcome.result.ok) {
        return copy(
            state =
                state.copy(
                    creatingProject = TuiProjectField.Name,
                    projectNameDraft = effect.name,
                    projectAccountDraft = effect.account,
                    status = outcome.result.message,
                ),
        )
    }
    val refreshed =
        refreshed(
            connection = current,
            status = outcome.result.message,
            detail = outcome.result.detail.takeIf { it.isNotBlank() },
            onRefresh = onRefresh,
            onListProjects = onListProjects,
        )
    val index =
        refreshed.snapshot.projects.indexOfFirst { it.id == outcome.projectId }
    return if (index >= 0) {
        refreshed.copy(
            state =
                refreshed.state.copy(
                    section = TuiSection.Projects,
                    selected = index,
                ),
        )
    } else {
        refreshed
    }
}

private fun TuiHostState.refreshed(
    connection: TuiConnection?,
    status: String,
    detail: String? = state.detail,
    serverDraft: String = state.serverDraft,
    tokenDraft: String = state.tokenDraft,
    onRefresh: () -> TuiSnapshot,
    onListProjects: (connection: TuiConnection) -> List<TuiProject>,
): TuiHostState {
    val (nextSnapshot, projectsError) =
        onRefresh().withProjects(connection, onListProjects, snapshot.projects)
    val nextState =
        state.copy(
            status =
                if (projectsError == null) {
                    status
                } else {
                    "$status · projects: $projectsError"
                },
            detail = detail,
            serverDraft = serverDraft,
            tokenDraft = tokenDraft,
        )
    return copy(
        snapshot = nextSnapshot,
        connection = connection,
        state = nextState.clampedTo(nextSnapshot),
    )
}

private fun TuiSnapshot.withProjects(
    connection: TuiConnection?,
    onListProjects: (connection: TuiConnection) -> List<TuiProject>,
    fallback: List<TuiProject> = projects,
): Pair<TuiSnapshot, String?> {
    if (connection == null || !connection.connected) {
        return copy(projects = emptyList()) to null
    }
    return runCatching { onListProjects(connection) }.fold(
        onSuccess = { listed -> copy(projects = listed) to null },
        onFailure = { error ->
            copy(projects = fallback) to (error.message ?: "list failed")
        },
    )
}

private fun TuiUiState.clampedTo(snapshot: TuiSnapshot): TuiUiState {
    val rows = tuiRowCount(snapshot, section)
    val clamped = if (rows == 0) 0 else selected.coerceIn(0, rows - 1)
    return if (clamped == selected) this else copy(selected = clamped)
}

/** Runs the interactive TUI in local-workspace mode. */
fun runTuiMosaic(snapshot: TuiSnapshot) {
    runTuiMosaic(
        initialSnapshot = snapshot,
        initialConnection = null,
        onRefresh = { snapshot },
        onActivate = { actionId, _ ->
            TuiActionResult(
                actionId = actionId,
                ok = false,
                message = "Actions need the full CLI wiring: video-studio tui",
            )
        },
        onReconnect = { serverUrl, token -> probeTuiConnection(serverUrl, token) },
    )
}
