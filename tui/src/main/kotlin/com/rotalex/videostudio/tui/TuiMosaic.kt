package com.rotalex.videostudio.tui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.jakewharton.mosaic.LocalTerminalState
import com.jakewharton.mosaic.layout.onKeyEvent
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.Text
import com.jakewharton.mosaic.ui.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val HEADER_LINES = 2
private const val MIN_BODY_LINES = 5
private const val MAX_DETAIL_LINES = 2
private const val BOARD_HEIGHT_PERCENT = 55
private const val PERCENT = 100

/** Static preview of one snapshot, kept for hosts without a live source. */
@Composable
@Suppress("FunctionNaming")
fun TuiScreen(snapshot: TuiSnapshot) {
    TuiDashboard(TuiState(snapshot = snapshot))
}

/**
 * The interactive application: owns the [TuiState], decodes terminal
 * keys through [tuiKeyFor] and [TuiReducer], performs the reducer's
 * effects off the UI thread, and refreshes itself every
 * [TuiAppConfig.refreshIntervalMs].
 */
@Composable
@Suppress("FunctionNaming")
fun TuiApp(config: TuiAppConfig) {
    var state by remember {
        mutableStateOf(TuiState(snapshot = config.initial.snapshot, mode = config.initial.mode))
    }
    val scope = rememberCoroutineScope()

    fun refreshNow() {
        scope.launch {
            val loaded =
                withContext(Dispatchers.IO) {
                    runCatching { config.snapshotProvider() }
                }
            state =
                loaded.fold(
                    onSuccess = { source -> TuiReducer.onSnapshot(state, source) },
                    onFailure = { error ->
                        TuiReducer.onRefreshFailed(state, error.message ?: error.toString())
                    },
                )
        }
    }

    fun executeNow(effect: TuiEffect.Execute) {
        scope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching { config.actionExecutor(effect.actionId, effect.jobId) }
                        .getOrElse { error ->
                            TuiActionResult(
                                actionId = effect.actionId,
                                ok = false,
                                message = error.message ?: error.toString(),
                            )
                        }
                }
            state = TuiReducer.onActionResult(state, result)
            refreshNow()
        }
    }

    fun dispatch(key: TuiKey) {
        val transition = TuiReducer.reduce(state, key)
        state = transition.state
        when (val effect = transition.effect) {
            TuiEffect.None -> Unit
            TuiEffect.Quit -> config.onExit()
            TuiEffect.Refresh -> refreshNow()
            is TuiEffect.Execute -> executeNow(effect)
        }
    }

    LaunchedEffect(config.refreshIntervalMs) {
        while (true) {
            delay(config.refreshIntervalMs)
            dispatch(TuiKey.AutoRefresh)
        }
    }

    Column(
        modifier =
            Modifier.onKeyEvent { event ->
                dispatch(tuiKeyFor(event.key, shift = event.shift, ctrl = event.ctrl))
                true
            },
    ) {
        TuiDashboard(state)
    }
}

/** Renders one [state] full-screen, sized from the live terminal. */
@Composable
@Suppress("FunctionNaming")
fun TuiDashboard(state: TuiState) {
    val size = LocalTerminalState.current.size
    val columns = size.columns.coerceAtLeast(1)
    val detailCount = state.detailLines.size.coerceAtMost(MAX_DETAIL_LINES)
    val footerLines = detailCount + 2
    val bodyHeight = (size.rows - HEADER_LINES - footerLines).coerceAtLeast(MIN_BODY_LINES)
    Column {
        TuiHeader(state, columns)
        TuiBody(state, columns, size.rows, bodyHeight)
        TuiFooter(state, columns)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun TuiHeader(
    state: TuiState,
    columns: Int,
) {
    val badge =
        when (val mode = state.mode) {
            TuiMode.Live -> "[LIVE]"
            is TuiMode.Placeholder -> "[PLACEHOLDER — example data: ${mode.reason}]"
        }
    val refresh =
        if (state.refreshing) {
            "refreshing…"
        } else {
            "refresh #${state.refreshCount}"
        }
    Text(
        value =
            padToWidth(
                "Video Studio — TUI  $badge  ${state.snapshot.workspaceRoot}  ($refresh)",
                columns,
            ),
        color = if (state.isPlaceholder) Color.Yellow else Color.Cyan,
        textStyle = TextStyle.Bold,
    )
    val tabs =
        TuiPanel.entries.joinToString("  ") { panel ->
            val marker = if (panel == state.panel) "▸" else " "
            "$marker${panel.ordinal + 1} ${panel.title}"
        }
    Text(value = padToWidth(tabs, columns), textStyle = TextStyle.Dim)
}

@Composable
@Suppress("FunctionNaming")
private fun TuiBody(
    state: TuiState,
    columns: Int,
    rows: Int,
    height: Int,
) {
    val pending = state.pendingConfirmation
    when {
        pending != null ->
            TuiOverlayBox(
                title = "Confirm",
                lines =
                    listOf(
                        pending.prompt,
                        "",
                        "Press y or Enter to execute, n or Esc to abort.",
                        "Nothing has been executed yet.",
                    ),
                columns = columns,
                height = height,
                color = Color.Yellow,
            )
        state.showHelp ->
            TuiOverlayBox(
                title = "Help — keyboard",
                lines = helpLines(),
                columns = columns,
                height = height,
                color = Color.Cyan,
            )
        tuiLayoutMode(columns, rows) == TuiLayoutMode.Compact ->
            TuiPanelBox(state, state.panel, columns, height)
        else -> TuiPanelGrid(state, columns, height)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun TuiPanelGrid(
    state: TuiState,
    columns: Int,
    height: Int,
) {
    val leftWidth = columns / 2
    val rightWidth = columns - leftWidth
    val boardHeight = (height * BOARD_HEIGHT_PERCENT / PERCENT).coerceAtLeast(MIN_BODY_LINES)
    val alertsHeight = (height - boardHeight).coerceAtLeast(1)
    val jobsHeight = (height / TuiPanel.entries.size * 2).coerceAtLeast(MIN_BODY_LINES)
    val accountsHeight = ((height - jobsHeight) / 2).coerceAtLeast(1)
    val actionsHeight = (height - jobsHeight - accountsHeight).coerceAtLeast(1)
    Row {
        Column {
            TuiPanelBox(state, TuiPanel.Board, leftWidth, boardHeight)
            TuiPanelBox(state, TuiPanel.Alerts, leftWidth, alertsHeight)
        }
        Column {
            TuiPanelBox(state, TuiPanel.Jobs, rightWidth, jobsHeight)
            TuiPanelBox(state, TuiPanel.Accounts, rightWidth, accountsHeight)
            TuiPanelBox(state, TuiPanel.Actions, rightWidth, actionsHeight)
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun TuiPanelBox(
    state: TuiState,
    panel: TuiPanel,
    width: Int,
    height: Int,
) {
    val rows = panelRows(panel, state.snapshot)
    val focused = panel == state.panel
    val selected = state.selectedIndex(panel)
    val capacity = (height - 2).coerceAtLeast(0)
    val window = visibleWindow(rows.size, selected, capacity)
    Column {
        Text(
            value = panelBorderLine(panel, width, focused, top = true, windowLabel(window, rows.size)),
            color = if (focused) Color.Cyan else Color.Unspecified,
            textStyle = if (focused) TextStyle.Bold else TextStyle.Dim,
        )
        for (index in window) {
            TuiPanelRow(rows[index], index == selected, focused, width)
        }
        repeat((capacity - window.count()).coerceAtLeast(0)) {
            Text(value = padToWidth("│", width), textStyle = TextStyle.Dim)
        }
        Text(
            value = panelBorderLine(panel, width, focused, top = false),
            color = if (focused) Color.Cyan else Color.Unspecified,
            textStyle = if (focused) TextStyle.Bold else TextStyle.Dim,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun TuiPanelRow(
    row: TuiRow,
    selected: Boolean,
    focused: Boolean,
    width: Int,
) {
    val marker = if (selected) "▸ " else "  "
    val innerWidth = (width - 2).coerceAtLeast(0)
    Text(
        value = "│" + padToWidth(marker + row.text, innerWidth) + "│",
        color = rowColor(row.kind),
        textStyle =
            when {
                selected && focused -> TextStyle.Invert + TextStyle.Bold
                selected -> TextStyle.Invert
                row.kind == TuiRowKind.Header -> TextStyle.Bold
                row.kind == TuiRowKind.Disabled || row.kind == TuiRowKind.Muted -> TextStyle.Dim
                else -> TextStyle.Empty
            },
    )
}

@Composable
@Suppress("FunctionNaming")
private fun TuiOverlayBox(
    title: String,
    lines: List<String>,
    columns: Int,
    height: Int,
    color: Color,
) {
    val capacity = (height - 2).coerceAtLeast(0)
    val label = " $title "
    val topFill = "━".repeat((columns - label.length - 2).coerceAtLeast(0))
    Column {
        Text(
            value = truncateToWidth("┏━$label$topFill┓", columns),
            color = color,
            textStyle = TextStyle.Bold,
        )
        for (line in lines.take(capacity)) {
            Text(value = "┃" + padToWidth(" $line", (columns - 2).coerceAtLeast(0)) + "┃")
        }
        repeat((capacity - lines.size).coerceAtLeast(0)) {
            Text(value = padToWidth("┃", columns))
        }
        Text(value = "┗" + "━".repeat((columns - 2).coerceAtLeast(0)) + "┛", color = color)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun TuiFooter(
    state: TuiState,
    columns: Int,
) {
    val status =
        state.status.ifBlank {
            if (state.isPlaceholder) {
                "Placeholder dashboard — navigation works, actions are disabled with their reason."
            } else {
                "Ready."
            }
        }
    Text(
        value = padToWidth(status, columns),
        color = if (state.statusIsError) Color.Red else Color.Green,
        textStyle = TextStyle.Bold,
    )
    for (line in state.detailLines.take(MAX_DETAIL_LINES)) {
        Text(value = padToWidth("  $line", columns), textStyle = TextStyle.Dim)
    }
    Text(
        value =
            padToWidth(
                "Tab panel · ↑↓/jk move · Enter action · c cancel job · r refresh · ? help · q quit",
                columns,
            ),
        textStyle = TextStyle.Dim,
    )
}
