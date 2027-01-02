package com.rotalex.videostudio.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TuiRenderLinesTest {
    @Test
    fun `plain lines name every empty section of a bare snapshot`() {
        val bare =
            TuiSnapshot(
                workspaceRoot = "/empty",
                generatedAtEpochMs = 0,
                accounts = emptyList(),
            )

        val lines = tuiLines(bare)

        assertEquals("Video Studio — TUI", lines.first())
        assertTrue(lines.contains("Workspace: /empty"), lines.toString())
        assertTrue(lines.contains("  (board unavailable)"), lines.toString())
        assertTrue(lines.contains("  (none)"), lines.toString())
        assertTrue(lines.contains("  (hardware unavailable)"), lines.toString())
        assertTrue(
            lines.contains("  (no accounts yet — create one with: account add ID)"),
            lines.toString(),
        )
        assertTrue(
            lines.contains("  (import one with: account import FILE.zip)"),
            lines.toString(),
        )
        assertFalse(lines.any { it.startsWith("Tanda:") }, lines.toString())
        assertFalse(lines.contains("== Errors =="), lines.toString())
        assertEquals(lines.joinToString("\n"), renderTuiPlain(bare))
    }

    @Test
    fun `plain lines sort protection and show clean board and errors`() {
        val snapshot =
            tuiFixtureSnapshot().copy(
                board =
                    TuiBoard(
                        accounts = 2,
                        scripts = 3,
                        currentPackages = 2,
                        withoutPackage = emptyList(),
                        protection = mapOf("lint" to 2, "gate" to 0),
                        findings = emptyList(),
                    ),
                hardware = TuiHardware("Linux", "x86_64", 8, 15.96, emptyList()),
                errors = listOf("board: boom"),
            )

        val lines = tuiLines(snapshot)

        assertTrue(
            lines.contains("Matrix: 2 accounts · 3 scripts · 2 with current package"),
            lines.toString(),
        )
        assertFalse(lines.any { it.startsWith("- Without package") }, lines.toString())
        val gate = lines.indexOf("Protection gate: OK")
        val lint = lines.indexOf("Protection lint: 2 FAIL")
        assertTrue(gate >= 0 && lint > gate, lines.toString())
        assertTrue(lines.contains("No open failures."), lines.toString())
        assertTrue(lines.contains("  WARNING: stale"), lines.toString())
        assertTrue(lines.contains("  job-1  running  local  session=s1"), lines.toString())
        assertTrue(lines.contains("  job-2  done  colab"), lines.toString())
        assertTrue(
            lines.contains("  Linux x86_64 · 8 cores · 16.0 GB RAM"),
            lines.toString(),
        )
        assertTrue(lines.contains("  Devices: (none listed)"), lines.toString())
        assertTrue(lines.contains("  ALERT T-x — broken"), lines.toString())
        assertTrue(lines.contains("  a1  Alpha  [active]"), lines.toString())
        assertTrue(lines.contains("  [x] View board — video-studio board"), lines.toString())
        assertTrue(lines.contains("  [ ] Open selected job — no jobs recorded"), lines.toString())
        assertTrue(lines.contains("== Errors =="), lines.toString())
        assertTrue(lines.contains("  ERROR board: boom"), lines.toString())
    }

    @Test
    fun `plain fallback prints the shared lines without throwing`() {
        val snapshot = tuiFixtureSnapshot()

        printTuiPlain(snapshot)

        assertTrue(renderTuiPlain(snapshot).startsWith("Video Studio — TUI\nWorkspace: /ws"))
    }

    @Test
    fun `dashboard shows connected server detail status and tabs`() {
        val state =
            TuiUiState(
                section = TuiSection.Accounts,
                selected = 1,
                status = "Refreshed",
                detail = "a2 · Beta\nsecond line",
            )

        val lines =
            tuiInteractiveLines(
                tuiFixtureSnapshot(),
                state,
                tuiFixtureConnection(connected = true),
            )

        assertTrue(
            lines.contains("Server: http://127.0.0.1:8080 · Connected"),
            lines.toString(),
        )
        assertTrue(lines.contains("Overview  Projects  [Accounts]  Jobs  Actions"), lines.toString())
        assertTrue(lines.contains("  a1  Alpha  [active]"), lines.toString())
        assertTrue(lines.contains("> a2  Beta  [paused]"), lines.toString())
        assertTrue(lines.contains("  a2 · Beta"), lines.toString())
        assertTrue(lines.contains("  second line"), lines.toString())
        assertTrue(lines.contains("Refreshed"), lines.toString())
        assertFalse(lines.any { it.contains("secret-token") }, lines.toString())
        assertTrue(lines.last().contains("q quit"), lines.toString())
    }

    @Test
    fun `dashboard sections name empty accounts and empty jobs`() {
        val empty =
            tuiFixtureSnapshot().copy(accounts = emptyList(), jobs = emptyList())

        val accounts =
            tuiInteractiveLines(
                empty,
                TuiUiState(section = TuiSection.Accounts),
                connection = null,
            )
        assertTrue(accounts.contains("Local workspace: /ws"), accounts.toString())
        assertTrue(
            accounts.contains("  (no accounts yet — create one with: account add ID)"),
            accounts.toString(),
        )

        val jobs =
            tuiInteractiveLines(
                empty,
                TuiUiState(section = TuiSection.Jobs),
                connection = null,
            )
        assertTrue(jobs.contains("  (no jobs recorded)"), jobs.toString())

        val actions =
            tuiInteractiveLines(
                tuiFixtureSnapshot(),
                TuiUiState(section = TuiSection.Actions, selected = 0),
                connection = null,
            )
        assertTrue(
            actions.contains("> [x] View board — video-studio board"),
            actions.toString(),
        )
        assertTrue(
            actions.contains("  [ ] Open selected job — no jobs recorded"),
            actions.toString(),
        )
    }

    @Test
    fun `overview summarises missing board clean findings and errors`() {
        val snapshot =
            tuiFixtureSnapshot().copy(
                board = null,
                tanda = null,
                hardware = null,
                gateAlerts = emptyList(),
                errors = listOf("tanda: boom"),
            )

        val lines = tuiInteractiveLines(snapshot, TuiUiState(), connection = null)

        assertTrue(lines.contains("  Board: unavailable"), lines.toString())
        assertTrue(lines.contains("  Jobs: 2"), lines.toString())
        assertTrue(lines.contains("  Accounts: 2"), lines.toString())
        assertTrue(lines.contains("  Gate alerts: none"), lines.toString())
        assertTrue(lines.contains("  ERROR tanda: boom"), lines.toString())
        assertFalse(lines.any { it.startsWith("  Tanda:") }, lines.toString())

        val clean =
            tuiFixtureSnapshot().copy(
                board =
                    TuiBoard(
                        accounts = 2,
                        scripts = 3,
                        currentPackages = 2,
                        withoutPackage = emptyList(),
                        protection = emptyMap(),
                        findings = emptyList(),
                    ),
            )
        val cleanLines = tuiInteractiveLines(clean, TuiUiState(), connection = null)
        assertTrue(
            cleanLines.contains(
                "  Board: 2 accounts · 3 scripts · 2 with current package",
            ),
            cleanLines.toString(),
        )
        assertTrue(cleanLines.contains("  No open failures."), cleanLines.toString())
        assertTrue(
            cleanLines.contains("  Tanda: 1 up to date · 2 pending"),
            cleanLines.toString(),
        )
        assertTrue(
            cleanLines.contains("  Linux x86_64 · 8 cores · 16.0 GB RAM"),
            cleanLines.toString(),
        )
    }

    @Test
    fun `placeholder with help and status never leaks dashboard or token`() {
        val state = TuiUiState(showHelp = true, status = "Retrying…")

        val lines =
            tuiInteractiveLines(
                tuiFixtureSnapshot(),
                state,
                tuiFixtureConnection(connected = false),
            )
        val text = lines.joinToString("\n")

        assertTrue(text.contains("Not connected"), text)
        assertTrue(text.contains("Server: http://127.0.0.1:8080"), text)
        assertTrue(text.contains("Server unreachable"), text)
        assertTrue(text.contains("video-studio serve --lan"), text)
        assertTrue(text.contains("video-studio serve --tunnel quick"), text)
        assertTrue(text.contains("Keys"), text)
        assertTrue(text.contains("move the cursor"), text)
        assertTrue(text.contains("Retrying…"), text)
        assertEquals(
            "r retry · c change server and token · ? help · q quit",
            lines.last(),
        )
        assertFalse(text.contains("job-1"), text)
        assertFalse(text.contains("secret-token"), text)
        assertFalse(text.contains("[Overview]"), text)
    }

    @Test
    fun `edit lines mark the edited field mask the token and show status`() {
        val editingServer =
            TuiUiState(
                editing = TuiEditField.Server,
                serverDraft = "http://127.0.0.1:8080",
                tokenDraft = "tok",
                status = "Server address is required",
            )

        val serverLines =
            tuiInteractiveLines(tuiFixtureSnapshot(), editingServer, connection = null)
        assertTrue(serverLines.contains("Connect to server"), serverLines.toString())
        assertTrue(
            serverLines.contains("> Server: http://127.0.0.1:8080"),
            serverLines.toString(),
        )
        assertTrue(serverLines.contains("  Token:  •••"), serverLines.toString())
        assertTrue(
            serverLines.contains("Server address is required"),
            serverLines.toString(),
        )
        assertEquals(
            "Type to edit · Enter next/connect · Tab switch field · Esc cancel",
            serverLines.last(),
        )
        assertFalse(serverLines.any { it.contains("tok") }, serverLines.toString())

        val tokenLines =
            tuiInteractiveLines(
                tuiFixtureSnapshot(),
                editingServer.copy(editing = TuiEditField.Token, status = null),
                tuiFixtureConnection(connected = false),
            )
        assertTrue(
            tokenLines.contains("  Server: http://127.0.0.1:8080"),
            tokenLines.toString(),
        )
        assertTrue(tokenLines.contains("> Token:  •••"), tokenLines.toString())
        assertFalse(
            tokenLines.contains("Server address is required"),
            tokenLines.toString(),
        )
    }

    @Test
    fun `help lines document every key the handler accepts`() {
        val lines = helpLines()

        assertEquals("Keys", lines.first())
        assertTrue(lines.any { it.contains("↑/k, ↓/j") }, lines.toString())
        assertTrue(lines.any { it.contains("Tab, ←/h, →/l") }, lines.toString())
        assertTrue(lines.any { it.contains("Enter") }, lines.toString())
        assertTrue(lines.any { it.contains("change server and token") }, lines.toString())
        assertTrue(lines.any { it.contains("Esc") }, lines.toString())
        assertTrue(lines.any { it.contains("q, Ctrl-C") }, lines.toString())

        val dashboard =
            tuiInteractiveLines(
                tuiFixtureSnapshot(),
                TuiUiState(showHelp = true),
                connection = null,
            )
        assertTrue(dashboard.containsAll(lines), dashboard.toString())
        assertFalse(dashboard.any { it.contains("FAIL T-x") }, dashboard.toString())
    }

    @Test
    fun `actions name the selected job and pending cancel owns the footer`() {
        val actions =
            tuiInteractiveLines(
                tuiFixtureSnapshot(),
                TuiUiState(section = TuiSection.Actions, selectedJobId = "job-1"),
                connection = null,
            )
        assertTrue(
            actions.any {
                it.contains("Cancel selected job") && it.contains("selected: job-1")
            },
            actions.toString(),
        )

        val pending =
            tuiInteractiveLines(
                tuiFixtureSnapshot(),
                TuiUiState(
                    section = TuiSection.Actions,
                    selectedJobId = "job-1",
                    pendingCancelJobId = "job-1",
                    status = "Cancel job job-1 (running)? y confirm · n/Esc keep it",
                ),
                connection = null,
            )
        assertTrue(pending.any { it.contains("Cancel job job-1 (running)?") }, pending.toString())
        assertEquals("y confirm cancel · n/Esc keep job", pending.last())

        val help = helpLines()
        assertTrue(help.any { it.contains("x            cancel the job") }, help.toString())
        assertTrue(help.any { it.contains("confirm / abort a pending job cancel") }, help.toString())
    }
}
