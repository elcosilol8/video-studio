package com.rotalex.videostudio.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TuiInteractionBranchesTest {
    private fun key(
        state: TuiUiState,
        key: String,
        connected: Boolean = true,
        ctrl: Boolean = false,
        shift: Boolean = false,
        snapshot: TuiSnapshot = tuiFixtureSnapshot(),
    ): TuiKeyResult = handleTuiKey(state, snapshot, connected, TuiKeyEvent(key, ctrl, shift))

    @Test
    fun `row counts follow the section contents`() {
        val snapshot = tuiFixtureSnapshot()

        assertEquals(1, tuiRowCount(snapshot, TuiSection.Overview))
        assertEquals(2, tuiRowCount(snapshot, TuiSection.Accounts))
        assertEquals(2, tuiRowCount(snapshot, TuiSection.Jobs))
        assertEquals(3, tuiRowCount(snapshot, TuiSection.Actions))
        assertEquals(
            0,
            tuiRowCount(snapshot.copy(accounts = emptyList()), TuiSection.Accounts),
        )
    }

    @Test
    fun `ctrl c quits from every mode and other ctrl keys fall through`() {
        assertEquals(TuiEffect.Quit, key(TuiUiState(), "C", ctrl = true).effect)
        assertEquals(
            TuiEffect.Quit,
            key(TuiUiState(editing = TuiEditField.Token), "c", ctrl = true).effect,
        )
        assertEquals(
            TuiEffect.Quit,
            key(TuiUiState(showHelp = true), "c", ctrl = true).effect,
        )
        assertEquals(
            TuiEffect.Quit,
            key(TuiUiState(), "c", connected = false, ctrl = true).effect,
        )
        assertEquals(TuiEffect.Refresh, key(TuiUiState(), "r", ctrl = true).effect)
    }

    @Test
    fun `help closes with question mark escape or q without quitting`() {
        val help = TuiUiState(showHelp = true)

        for (closing in listOf("?", "Escape", "q")) {
            val result = key(help, closing)
            assertEquals(TuiEffect.None, result.effect, closing)
            assertFalse(result.state.showHelp, closing)
        }
        val ignored = key(help, "ArrowDown")
        assertTrue(ignored.state.showHelp)
        assertEquals(0, ignored.state.selected)
    }

    @Test
    fun `disconnected escape quits and retry names its status`() {
        val state = TuiUiState()

        assertEquals(TuiEffect.Quit, key(state, "Escape", connected = false).effect)
        val retry = key(state, "r", connected = false)
        assertEquals(TuiEffect.Refresh, retry.effect)
        assertEquals("Retrying…", retry.state.status)
        val edit = key(state.copy(status = "old"), "c", connected = false)
        assertEquals(TuiEditField.Server, edit.state.editing)
        assertNull(edit.state.status)
    }

    @Test
    fun `edit tab cycles both fields and delete edits the token`() {
        var state =
            TuiUiState(
                editing = TuiEditField.Server,
                serverDraft = "http://x",
                tokenDraft = "tok",
            )

        state = key(state, "Tab", connected = false).state
        assertEquals(TuiEditField.Token, state.editing)
        state = key(state, "Tab", connected = false).state
        assertEquals(TuiEditField.Server, state.editing)

        val deleting = state.copy(editing = TuiEditField.Token)
        state = key(deleting, "Delete", connected = false).state
        assertEquals("to", state.tokenDraft)
        state = key(state, "Backspace", connected = false).state
        assertEquals("t", state.tokenDraft)
        assertEquals("http://x", state.serverDraft)
    }

    @Test
    fun `edit ignores named keys and backspace on an empty draft is safe`() {
        val state = TuiUiState(editing = TuiEditField.Server)

        assertEquals(state, key(state, "ArrowDown", connected = false).state)
        assertEquals(state, key(state, "F1", connected = false).state)
        assertEquals("", key(state, "Backspace", connected = false).state.serverDraft)

        val typed = key(state.copy(editing = TuiEditField.Token), "x", connected = false)
        assertEquals("x", typed.state.tokenDraft)
        assertEquals("", typed.state.serverDraft)
    }

    @Test
    fun `edit enter trims coordinates and empty token reconnects without one`() {
        val state =
            TuiUiState(
                editing = TuiEditField.Token,
                serverDraft = " http://127.0.0.1:8080/ ",
                tokenDraft = "   ",
            )

        val result = key(state, "Enter", connected = false)

        assertEquals(
            TuiEffect.Reconnect("http://127.0.0.1:8080", null),
            result.effect,
        )
        assertNull(result.state.editing)
        assertEquals("Connecting…", result.state.status)

        val blankServer =
            key(
                TuiUiState(editing = TuiEditField.Server, serverDraft = "  "),
                "Enter",
                connected = false,
            )
        assertEquals(TuiEditField.Server, blankServer.state.editing)
        assertEquals("Server address is required", blankServer.state.status)
    }

    @Test
    fun `dashboard escape clears detail and status and c opens the editor`() {
        val state =
            TuiUiState(detail = "some detail", status = "some status")

        val escaped = key(state, "Escape")
        assertEquals(TuiEffect.None, escaped.effect)
        assertNull(escaped.state.detail)
        assertNull(escaped.state.status)

        val editing = key(state, "c")
        assertEquals(TuiEditField.Server, editing.state.editing)
        assertNull(editing.state.status)
        assertEquals("some detail", editing.state.detail)
    }

    @Test
    fun `movement on an empty section stays at zero and clears detail`() {
        val empty = tuiFixtureSnapshot().copy(accounts = emptyList())
        val state =
            TuiUiState(section = TuiSection.Accounts, selected = 3, detail = "old")

        for (movement in listOf("ArrowDown", "ArrowUp", "PageDown", "End", "g")) {
            val result = key(state, movement, snapshot = empty)
            assertEquals(0, result.state.selected, movement)
            assertNull(result.state.detail, movement)
        }
    }

    @Test
    fun `home and capital g jump to the ends of the list`() {
        val state = TuiUiState(section = TuiSection.Actions, selected = 1)

        assertEquals(2, key(state, "G").state.selected)
        assertEquals(0, key(state.copy(selected = 2), "Home").state.selected)
        assertEquals(2, key(state, "PageDown").state.selected)
        assertEquals(0, key(state.copy(selected = 2), "PageUp").state.selected)
    }

    @Test
    fun `section keys wrap around and digits jump directly`() {
        assertEquals(
            TuiSection.Overview,
            key(TuiUiState(section = TuiSection.Actions), "Tab").state.section,
        )
        assertEquals(
            TuiSection.Actions,
            key(TuiUiState(section = TuiSection.Overview), "Tab", shift = true)
                .state.section,
        )
        assertEquals(
            TuiSection.Actions,
            key(TuiUiState(section = TuiSection.Overview), "h").state.section,
        )
        assertEquals(
            TuiSection.Overview,
            key(TuiUiState(section = TuiSection.Actions), "l").state.section,
        )
        assertEquals(TuiSection.Accounts, key(TuiUiState(), "2").state.section)
        assertEquals(TuiSection.Jobs, key(TuiUiState(), "3").state.section)
        val jumped =
            key(TuiUiState(section = TuiSection.Jobs, selected = 1, detail = "old"), "2")
        assertEquals(0, jumped.state.selected)
        assertNull(jumped.state.detail)
    }

    @Test
    fun `enter on empty accounts and jobs reports the missing selection`() {
        val empty =
            tuiFixtureSnapshot().copy(accounts = emptyList(), jobs = emptyList())

        val account =
            key(TuiUiState(section = TuiSection.Accounts), "Enter", snapshot = empty)
        assertEquals(TuiEffect.None, account.effect)
        assertEquals("No account selected", account.state.status)

        val job = key(TuiUiState(section = TuiSection.Jobs), "Enter", snapshot = empty)
        assertEquals(TuiEffect.None, job.effect)
        assertEquals("No job selected", job.state.status)
    }

    @Test
    fun `unknown dashboard keys leave the state untouched`() {
        val state = TuiUiState(section = TuiSection.Jobs, selected = 1, status = "ok")

        val result = key(state, "z")

        assertEquals(TuiEffect.None, result.effect)
        assertEquals(state, result.state)
    }
}
