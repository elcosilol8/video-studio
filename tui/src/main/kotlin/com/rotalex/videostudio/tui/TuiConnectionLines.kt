package com.rotalex.videostudio.tui

internal fun placeholderLines(
    state: TuiUiState,
    connection: TuiConnection,
): List<String> =
    buildList {
        add("Video Studio — TUI")
        add("")
        add("Not connected")
        add("")
        add("Server: ${connection.serverUrl}")
        add(connection.message)
        add("")
        add("Start the server on this machine:  video-studio serve")
        add("On your Wi-Fi network:             video-studio serve --lan")
        add("Through a Cloudflare tunnel:       video-studio serve --tunnel quick")
        if (state.showHelp) {
            add("")
            addAll(helpLines())
        }
        state.status?.let { status ->
            add("")
            add(status)
        }
        add("")
        add("r retry · c change server and token · ? help · q quit")
    }

internal fun editLines(state: TuiUiState): List<String> {
    val serverCursor = if (state.editing == TuiEditField.Server) ">" else " "
    val tokenCursor = if (state.editing == TuiEditField.Token) ">" else " "
    return buildList {
        add("Video Studio — TUI")
        add("")
        add("Connect to server")
        add("")
        add("$serverCursor Server: ${state.serverDraft}")
        add("$tokenCursor Token:  ${"•".repeat(state.tokenDraft.length)}")
        state.status?.let { status ->
            add("")
            add(status)
        }
        add("")
        add("Type to edit · Enter next/connect · Tab switch field · Esc cancel")
    }
}
