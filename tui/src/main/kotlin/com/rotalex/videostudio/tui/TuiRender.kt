package com.rotalex.videostudio.tui

import com.github.ajalt.mordant.terminal.Terminal
import java.util.Locale

/**
 * The shared line rendering of a snapshot.
 *
 * Both the Mosaic screen and the plain fallback render exactly these
 * lines, so the two surfaces never diverge.
 */
fun tuiLines(snapshot: TuiSnapshot): List<String> = buildList {
    add("Video Studio — TUI")
    add("Workspace: ${snapshot.workspaceRoot}")
    add("")
    add("== Pipeline / Board ==")
    val board = snapshot.board
    if (board == null) {
        add("  (board unavailable)")
    } else {
        add(
            "Matrix: ${board.accounts} accounts · ${board.scripts} scripts · " +
                "${board.currentPackages} with current package",
        )
        if (board.withoutPackage.isNotEmpty()) {
            add("- Without package: ${board.withoutPackage.joinToString(", ")}")
        }
        for ((tool, fails) in board.protection.entries.sortedBy { it.key }) {
            add("Protection $tool: ${if (fails == 0) "OK" else "$fails FAIL"}")
        }
        if (board.findings.isEmpty()) {
            add("No open failures.")
        } else {
            for (finding in board.findings) {
                add("FAIL ${finding.rule} — ${finding.detail}")
            }
        }
    }
    snapshot.tanda?.let { tanda ->
        add("Tanda: ${tanda.upToDate} up to date · ${tanda.pending} pending")
        for (warning in tanda.warnings) {
            add("  WARNING: $warning")
        }
    }
    add("")
    add("== Jobs ==")
    if (snapshot.jobs.isEmpty()) {
        add("  (none)")
    } else {
        for (job in snapshot.jobs) {
            val session = job.session?.let { "  session=$it" } ?: ""
            add("  ${job.id}  ${job.state}  ${job.target}$session")
        }
    }
    add("")
    add("== Audio hardware ==")
    val hardware = snapshot.hardware
    if (hardware == null) {
        add("  (hardware unavailable)")
    } else {
        val ram = String.format(Locale.ROOT, "%.1f", hardware.ramGb)
        add("  ${hardware.os} ${hardware.arch} · ${hardware.cpuCores} cores · $ram GB RAM")
        if (hardware.devices.isEmpty()) {
            add("  Devices: (none listed)")
        } else {
            add("  Devices: ${hardware.devices.joinToString(", ")}")
        }
    }
    add("")
    add("== Gate alerts ==")
    if (snapshot.gateAlerts.isEmpty()) {
        add("  (none)")
    } else {
        for (alert in snapshot.gateAlerts) {
            add("  ALERT $alert")
        }
    }
    add("")
    add("== Accounts ==")
    if (snapshot.accounts.isEmpty()) {
        add("  (no accounts yet — create one with: account add ID)")
        add("  (import one with: account import FILE.zip)")
    } else {
        for (account in snapshot.accounts) {
            add("  ${account.id}  ${account.label}  [${account.status}]")
        }
    }
    add("")
    add("== Actions ==")
    for (action in snapshot.actions) {
        val marker = if (action.enabled) "[x]" else "[ ]"
        add("  $marker ${action.label} — ${action.detail}")
    }
    if (snapshot.errors.isNotEmpty()) {
        add("")
        add("== Errors ==")
        for (error in snapshot.errors) {
            add("  ERROR $error")
        }
    }
}

/** The plain-text rendering used by the Mordant fallback and by tests. */
fun renderTuiPlain(snapshot: TuiSnapshot): String = tuiLines(snapshot).joinToString("\n")

/** Prints the plain rendering through Mordant (`--no-tui` / non-TTY path). */
fun printTuiPlain(snapshot: TuiSnapshot, terminal: Terminal = Terminal()) {
    terminal.println(renderTuiPlain(snapshot))
}

/**
 * Interactive screen lines: header with section tabs, the
 * selected section rows with a cursor, status/detail, and a
 * key footer. A disconnected [connection] (or an open manual
 * edit) replaces the whole dashboard with the connection
 * placeholder — never a half screen. A null [connection] is
 * the explicit local-workspace mode (`tui --local`).
 */
fun tuiInteractiveLines(
    snapshot: TuiSnapshot,
    state: TuiUiState,
    connection: TuiConnection?,
): List<String> =
    when {
        state.editing != null -> editLines(state)
        connection != null && !connection.connected ->
            placeholderLines(state, connection)
        else -> dashboardLines(snapshot, state, connection)
    }

private fun dashboardLines(
    snapshot: TuiSnapshot,
    state: TuiUiState,
    connection: TuiConnection?,
): List<String> =
    buildList {
        add("Video Studio — TUI")
        add(
            if (connection == null) {
                "Local workspace: ${snapshot.workspaceRoot}"
            } else {
                "Server: ${connection.serverUrl} · Connected"
            },
        )
        add(
            TuiSection.entries.joinToString("  ") { section ->
                if (section == state.section) "[${section.label}]" else section.label
            },
        )
        add("")
        if (state.showHelp) {
            addAll(helpLines())
        } else {
            addAll(sectionLines(snapshot, state))
        }
        state.detail?.let { detail ->
            add("")
            for (line in detail.lineSequence()) {
                add("  $line")
            }
        }
        state.status?.let { status ->
            add("")
            add(status)
        }
        add("")
        add("↑/↓ move · Tab section · Enter open/run · r refresh · c server · ? help · q quit")
    }

private fun placeholderLines(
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

private fun editLines(state: TuiUiState): List<String> {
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

private fun helpLines(): List<String> =
    listOf(
        "Keys",
        "  ↑/k, ↓/j     move the cursor",
        "  Tab, ←/h, →/l  switch section (1-4 jump directly)",
        "  Enter        open the selected job/account, run the selected action",
        "  r            refresh snapshot and connection",
        "  c            change server and token manually",
        "  ?            toggle this help",
        "  Esc          close help/detail, or cancel editing",
        "  q, Ctrl-C    quit",
    )

private fun sectionLines(
    snapshot: TuiSnapshot,
    state: TuiUiState,
): List<String> =
    when (state.section) {
        TuiSection.Overview -> overviewLines(snapshot)
        TuiSection.Accounts ->
            if (snapshot.accounts.isEmpty()) {
                listOf("  (no accounts yet — create one with: account add ID)")
            } else {
                snapshot.accounts.mapIndexed { index, account ->
                    "${cursor(index, state)}${account.id}  ${account.label}  [${account.status}]"
                }
            }
        TuiSection.Jobs ->
            if (snapshot.jobs.isEmpty()) {
                listOf("  (no jobs recorded)")
            } else {
                snapshot.jobs.mapIndexed { index, job ->
                    val session = job.session?.let { "  session=$it" } ?: ""
                    "${cursor(index, state)}${job.id}  ${job.state}  ${job.target}$session"
                }
            }
        TuiSection.Actions ->
            snapshot.actions.mapIndexed { index, action ->
                val marker = if (action.enabled) "[x]" else "[ ]"
                "${cursor(index, state)}$marker ${action.label} — ${action.detail}"
            }
    }

private fun overviewLines(snapshot: TuiSnapshot): List<String> =
    buildList {
        val board = snapshot.board
        if (board == null) {
            add("  Board: unavailable")
        } else {
            add(
                "  Board: ${board.accounts} accounts · ${board.scripts} scripts · " +
                    "${board.currentPackages} with current package",
            )
            if (board.findings.isEmpty()) {
                add("  No open failures.")
            } else {
                for (finding in board.findings) {
                    add("  FAIL ${finding.rule} — ${finding.detail}")
                }
            }
        }
        snapshot.tanda?.let { tanda ->
            add("  Tanda: ${tanda.upToDate} up to date · ${tanda.pending} pending")
        }
        add("  Jobs: ${snapshot.jobs.size}")
        add("  Accounts: ${snapshot.accounts.size}")
        if (snapshot.gateAlerts.isEmpty()) {
            add("  Gate alerts: none")
        } else {
            for (alert in snapshot.gateAlerts) {
                add("  ALERT $alert")
            }
        }
        snapshot.hardware?.let { hardware ->
            val ram = String.format(Locale.ROOT, "%.1f", hardware.ramGb)
            add("  ${hardware.os} ${hardware.arch} · ${hardware.cpuCores} cores · $ram GB RAM")
        }
        for (error in snapshot.errors) {
            add("  ERROR $error")
        }
    }

private fun cursor(
    index: Int,
    state: TuiUiState,
): String = if (index == state.selected) "> " else "  "
