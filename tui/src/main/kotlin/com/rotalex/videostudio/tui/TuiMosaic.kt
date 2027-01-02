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
 * [onRefresh] reloads the snapshot, [onActivate] executes a
 * catalog action, and [onReconnect] probes edited server
 * coordinates. A null [initialConnection] is the explicit
 * local-workspace mode; otherwise a disconnected connection
 * shows only the placeholder until a probe succeeds.
 */
fun runTuiMosaic(
    initialSnapshot: TuiSnapshot,
    initialConnection: TuiConnection?,
    onRefresh: () -> TuiSnapshot,
    onActivate: (actionId: String, jobId: String?) -> TuiActionResult,
    onReconnect: (serverUrl: String, token: String?) -> TuiConnection,
) {
    runMosaicMain {
        LaunchedEffect(Unit) { awaitCancellation() }
        TuiMosaicHost(
            initialSnapshot = initialSnapshot,
            initialConnection = initialConnection,
            onRefresh = onRefresh,
            onActivate = onActivate,
            onReconnect = onReconnect,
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
) {
    var snapshot by remember { mutableStateOf(initialSnapshot) }
    var connection by remember { mutableStateOf(initialConnection) }
    var state by remember {
        mutableStateOf(
            TuiUiState(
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
                )
            val applied =
                applyTuiEffect(
                    host = TuiHostState(snapshot, connection, result.state),
                    effect = result.effect,
                    onRefresh = onRefresh,
                    onActivate = onActivate,
                    onReconnect = onReconnect,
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
            host.copy(
                snapshot = onRefresh(),
                connection = probed,
                state =
                    host.state.copy(
                        status =
                            probed?.takeIf { !it.connected }?.message ?: "Refreshed",
                    ),
            )
        }

        is TuiEffect.Activate -> {
            val outcome = onActivate(effect.actionId, effect.jobId)
            host.copy(
                snapshot = onRefresh(),
                state =
                    host.state.copy(
                        status = outcome.message,
                        detail = outcome.detail.takeIf { it.isNotBlank() },
                    ),
            )
        }

        is TuiEffect.Reconnect -> {
            val probed = onReconnect(effect.serverUrl, effect.token)
            host.copy(
                snapshot = if (probed.connected) onRefresh() else host.snapshot,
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
