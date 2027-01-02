package com.rotalex.videostudio.tui

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TuiInteractionTest {
    private fun snapshot(): TuiSnapshot =
        TuiSnapshot(
            workspaceRoot = "/ws",
            generatedAtEpochMs = 0,
            accounts =
                listOf(
                    TuiAccount("a1", "Alpha", "active"),
                    TuiAccount("a2", "Beta", "paused"),
                ),
            board =
                TuiBoard(
                    accounts = 2,
                    scripts = 3,
                    currentPackages = 1,
                    withoutPackage = listOf("a2"),
                    protection = mapOf("gate" to 0),
                    findings = listOf(TuiFinding("FAIL", "T-x", "broken")),
                ),
            tanda = TuiTanda(upToDate = 1, pending = 2, warnings = emptyList()),
            jobs =
                listOf(
                    TuiJob("job-1", "running", "local", "s1"),
                    TuiJob("job-2", "done", "colab"),
                ),
            hardware = TuiHardware("Linux", "x86_64", 8, 16.0, listOf("mic")),
            gateAlerts = listOf("T-x — broken"),
            actions =
                listOf(
                    TuiAction("board", "View board", true, "video-studio board"),
                    TuiAction(
                        "cancel-job",
                        "Cancel selected job",
                        true,
                        "job selected in Jobs · asks to confirm",
                    ),
                    TuiAction("open-job", "Open selected job", false, "no jobs recorded"),
                ),
        )

    private fun key(
        state: TuiUiState,
        key: String,
        connected: Boolean = true,
        ctrl: Boolean = false,
        shift: Boolean = false,
    ): TuiKeyResult = handleTuiKey(state, snapshot(), connected, TuiKeyEvent(key, ctrl, shift))

    @Test
    fun `arrows and vim keys move a clamped cursor`() {
        var state = TuiUiState(section = TuiSection.Accounts)
        state = key(state, "ArrowDown").state
        assertEquals(1, state.selected)
        state = key(state, "j").state
        assertEquals(1, state.selected)
        state = key(state, "k").state
        assertEquals(0, state.selected)
        state = key(state, "End").state
        assertEquals(1, state.selected)
        state = key(state, "g").state
        assertEquals(0, state.selected)
        state = key(state, "PageDown").state
        assertEquals(1, state.selected)
        state = key(state, "PageUp").state
        assertEquals(0, state.selected)
        state = key(state, "ArrowUp").state
        assertEquals(0, state.selected)
    }

    @Test
    fun `tab arrows and digits switch sections and reset cursor`() {
        var state = TuiUiState(section = TuiSection.Accounts, selected = 1)
        state = key(state, "Tab").state
        assertEquals(TuiSection.Jobs, state.section)
        assertEquals(0, state.selected)
        state = key(state, "Tab", shift = true).state
        assertEquals(TuiSection.Accounts, state.section)
        state = key(state, "l").state
        assertEquals(TuiSection.Jobs, state.section)
        state = key(state, "h").state
        assertEquals(TuiSection.Accounts, state.section)
        state = key(state, "ArrowRight").state
        assertEquals(TuiSection.Jobs, state.section)
        state = key(state, "ArrowLeft").state
        assertEquals(TuiSection.Accounts, state.section)
        state = key(state, "5").state
        assertEquals(TuiSection.Actions, state.section)
        state = key(state, "1").state
        assertEquals(TuiSection.Overview, state.section)
    }

    @Test
    fun `quit refresh and help keys`() {
        val state = TuiUiState()
        assertEquals(TuiEffect.Quit, key(state, "q").effect)
        assertEquals(TuiEffect.Quit, key(state, "c", ctrl = true).effect)
        assertEquals(TuiEffect.Refresh, key(state, "r").effect)
        val help = key(state, "?").state
        assertTrue(help.showHelp)
        assertFalse(key(help, "Escape").state.showHelp)
        assertTrue(key(help, "x").state.showHelp)
        assertEquals(TuiEffect.None, key(state, "z").effect)
    }

    @Test
    fun `enter activates actions jobs accounts and overview`() {
        val board =
            key(TuiUiState(section = TuiSection.Actions, selected = 0), "Enter")
        assertEquals(TuiEffect.Activate("board", null), board.effect)
        val cancel =
            key(
                TuiUiState(
                    section = TuiSection.Actions,
                    selected = 1,
                    selectedJobId = "job-1",
                ),
                "Enter",
            )
        assertEquals(TuiEffect.None, cancel.effect)
        assertEquals("job-1", cancel.state.pendingCancelJobId)
        val confirmed = key(cancel.state, "y")
        assertEquals(TuiEffect.Activate("cancel-job", "job-1"), confirmed.effect)
        val disabled =
            key(TuiUiState(section = TuiSection.Actions, selected = 2), "Enter")
        assertEquals(TuiEffect.None, disabled.effect)
        assertTrue(disabled.state.status!!.contains("unavailable"))
        val job = key(TuiUiState(section = TuiSection.Jobs, selected = 1), "Enter")
        assertEquals(TuiEffect.Activate("open-job", "job-2"), job.effect)
        val account =
            key(TuiUiState(section = TuiSection.Accounts, selected = 1), "Enter")
        assertEquals("a2 · Beta · paused", account.state.detail)
        val overview = key(TuiUiState(), "Enter")
        assertTrue(overview.state.detail!!.contains("2 accounts"))
    }

    @Test
    fun `disconnected placeholder only allows retry edit help quit`() {
        val state = TuiUiState()
        assertEquals(TuiEffect.Refresh, key(state, "r", connected = false).effect)
        assertEquals(TuiEffect.Quit, key(state, "q", connected = false).effect)
        assertEquals(
            TuiEditField.Server,
            key(state, "c", connected = false).state.editing,
        )
        assertTrue(key(state, "?", connected = false).state.showHelp)
        val ignored = key(state, "ArrowDown", connected = false)
        assertEquals(TuiEffect.None, ignored.effect)
        assertEquals(0, ignored.state.selected)
        assertTrue(ignored.state.status!!.contains("Not connected"))
    }

    @Test
    fun `manual edit types masks backspaces and reconnects`() {
        var state =
            TuiUiState(
                editing = TuiEditField.Server,
                serverDraft = "http://127.0.0.1:808",
            )
        state = key(state, "0", connected = false).state
        assertEquals("http://127.0.0.1:8080", state.serverDraft)
        state = key(state, "Backspace", connected = false).state
        assertEquals("http://127.0.0.1:808", state.serverDraft)
        state = key(state, "0", connected = false).state
        state = key(state, "Enter", connected = false).state
        assertEquals(TuiEditField.Token, state.editing)
        for (char in "tok") {
            state = key(state, char.toString(), connected = false).state
        }
        val lines = tuiInteractiveLines(snapshot(), state, null)
        assertTrue(lines.any { it.contains("Token:  •••") }, lines.toString())
        assertFalse(lines.any { it.contains("tok") }, lines.toString())
        val done = key(state, "Enter", connected = false)
        assertEquals(
            TuiEffect.Reconnect("http://127.0.0.1:8080", "tok"),
            done.effect,
        )
        val cancelled =
            key(state.copy(editing = TuiEditField.Token), "Escape", connected = false)
        assertEquals(null, cancelled.state.editing)
        val blank =
            key(TuiUiState(editing = TuiEditField.Server), "Enter", connected = false)
        assertEquals(TuiEditField.Server, blank.state.editing)
        val tabbed = key(state, "Tab", connected = false)
        assertEquals(TuiEditField.Server, tabbed.state.editing)
    }

    @Test
    fun `interactive lines show tabs cursor footer and sections`() {
        val state = TuiUiState(section = TuiSection.Jobs, selected = 1)
        val lines = tuiInteractiveLines(snapshot(), state, null)
        assertTrue(lines.any { it.contains("[Jobs]") }, lines.toString())
        assertTrue(lines.any { it.startsWith("> job-2") }, lines.toString())
        assertTrue(lines.any { it.contains("q quit") }, lines.toString())
        val overview =
            tuiInteractiveLines(snapshot(), TuiUiState(), null)
        assertTrue(overview.any { it.contains("FAIL T-x") }, overview.toString())
        assertTrue(overview.any { it.contains("ALERT") }, overview.toString())
        val help =
            tuiInteractiveLines(snapshot(), TuiUiState(showHelp = true), null)
        assertTrue(help.any { it.contains("move the cursor") }, help.toString())
        val accounts =
            tuiInteractiveLines(
                snapshot(),
                TuiUiState(section = TuiSection.Accounts),
                null,
            )
        assertTrue(accounts.any { it.startsWith("> a1") }, accounts.toString())
        val actions =
            tuiInteractiveLines(
                snapshot(),
                TuiUiState(section = TuiSection.Actions, selected = 2),
                null,
            )
        assertTrue(actions.any { it.contains("[ ] Open selected job") }, actions.toString())
    }

    @Test
    fun `disconnected lines are a full placeholder without dashboard data`() {
        val connection =
            TuiConnection(
                serverUrl = "http://127.0.0.1:8080",
                token = "secret",
                connected = false,
                message = "Server unreachable. Start it with: video-studio serve",
            )
        val lines = tuiInteractiveLines(snapshot(), TuiUiState(), connection)
        val text = lines.joinToString("\n")
        assertTrue(text.contains("Not connected"), text)
        assertTrue(text.contains("serve --lan"), text)
        assertTrue(text.contains("serve --tunnel quick"), text)
        assertFalse(text.contains("job-1"), text)
        assertFalse(text.contains("secret"), text)
        assertFalse(text.contains("[Overview]"), text)
    }

    @Test
    fun `probe distinguishes connected wrong token and unreachable`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/health") { exchange ->
            val body = "{}".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/api/projects") { exchange ->
            val ok = exchange.requestHeaders.getFirst("X-Studio-Token") == "tok"
            val body = "[]".toByteArray()
            exchange.sendResponseHeaders(if (ok) 200 else 401, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            assertTrue(probeTuiConnection(base, "tok").connected)
            val wrong = probeTuiConnection(base, "nope")
            assertFalse(wrong.connected)
            assertTrue(wrong.message.contains("Token rejected"), wrong.message)
        } finally {
            server.stop(0)
        }
        val unreachable = probeTuiConnection("http://127.0.0.1:1", null, timeoutMs = 300)
        assertFalse(unreachable.connected)
        assertTrue(unreachable.message.contains("unreachable"), unreachable.message)
        val invalid = probeTuiConnection("127.0.0.1:8080", null)
        assertFalse(invalid.connected)
        assertTrue(invalid.message.contains("http://"), invalid.message)
    }
}
