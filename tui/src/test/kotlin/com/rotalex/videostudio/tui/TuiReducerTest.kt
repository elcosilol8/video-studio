package com.rotalex.videostudio.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TuiReducerTest {
    private fun snapshot(
        jobs: List<TuiJob> =
            listOf(
                TuiJob(id = "job-1", state = "running", target = "colab", session = "s1"),
                TuiJob(id = "job-2", state = "done", target = "local"),
                TuiJob(id = "job-3", state = "queued", target = "local"),
            ),
    ): TuiSnapshot =
        TuiSnapshot(
            workspaceRoot = "/ws",
            generatedAtEpochMs = 42L,
            accounts = listOf(TuiAccount(id = "acc-a", label = "Label A", status = "active")),
            board =
                TuiBoard(
                    accounts = 1,
                    scripts = 2,
                    currentPackages = 1,
                    withoutPackage = emptyList(),
                    protection = mapOf("tool-x" to 0),
                    findings = emptyList(),
                ),
            jobs = jobs,
            gateAlerts = listOf("gate-x — broken"),
            actions =
                listOf(
                    TuiAction(id = "pipeline-daily", label = "Start pipeline daily", enabled = true, detail = "plan"),
                    TuiAction(id = "board", label = "View board", enabled = true, detail = "board"),
                    TuiAction(id = "open-job", label = "Open job", enabled = true, detail = "job-1"),
                    TuiAction(id = "cancel-job", label = "Cancel job", enabled = true, detail = "job-1"),
                    TuiAction(id = "open-studio", label = "Open studio", enabled = false, detail = "server stopped"),
                ),
        )

    private fun state(panel: TuiPanel = TuiPanel.Board): TuiState = TuiState(snapshot = snapshot(), panel = panel)

    private fun press(
        state: TuiState,
        vararg keys: TuiKey,
    ): TuiTransition {
        var transition = TuiTransition(state)
        for (key in keys) {
            transition = TuiReducer.reduce(transition.state, key)
        }
        return transition
    }

    @Test
    fun `tab shift-tab arrows and digits cycle panels with wraparound`() {
        assertEquals(TuiPanel.Jobs, press(state(), TuiKey.Tab).state.panel)
        assertEquals(TuiPanel.Alerts, press(state(), TuiKey.BackTab).state.panel)
        assertEquals(TuiPanel.Alerts, press(state(), TuiKey.Left).state.panel)
        assertEquals(TuiPanel.Jobs, press(state(), TuiKey.Right).state.panel)
        assertEquals(TuiPanel.Actions, press(state(), TuiKey.PanelJump(3)).state.panel)
        val wrapped = press(state(TuiPanel.Alerts), TuiKey.Tab)
        assertEquals(TuiPanel.Board, wrapped.state.panel)
    }

    @Test
    fun `movement clamps per panel and selections survive tabbing away`() {
        val moved = press(state(TuiPanel.Jobs), TuiKey.Down, TuiKey.Down, TuiKey.Down).state
        assertEquals(2, moved.selectedIndex())
        assertEquals("job-3", moved.selectedRow().refId)
        val back = press(moved, TuiKey.Up).state
        assertEquals(1, back.selectedIndex())
        val roundTrip = press(back, TuiKey.Tab, TuiKey.Tab, TuiKey.BackTab, TuiKey.BackTab).state
        assertEquals(TuiPanel.Jobs, roundTrip.panel)
        assertEquals(1, roundTrip.selectedIndex())
        assertEquals(0, press(back, TuiKey.Home).state.selectedIndex())
        assertEquals(2, press(back, TuiKey.End).state.selectedIndex())
        assertEquals(2, press(back, TuiKey.PageDown).state.selectedIndex())
        assertEquals(0, press(back, TuiKey.PageUp).state.selectedIndex())
    }

    @Test
    fun `quit refresh and help keys produce their effects`() {
        assertEquals(TuiEffect.Quit, press(state(), TuiKey.Quit).effect)
        val refreshing = press(state(), TuiKey.Refresh)
        assertEquals(TuiEffect.Refresh, refreshing.effect)
        assertTrue(refreshing.state.refreshing)
        assertEquals(TuiEffect.None, press(refreshing.state, TuiKey.Refresh).effect)
        val auto = press(state().copy(status = "job cancelled"), TuiKey.AutoRefresh)
        assertEquals(TuiEffect.Refresh, auto.effect)
        assertEquals("job cancelled", auto.state.status)
        val help = press(state(), TuiKey.Help).state
        assertTrue(help.showHelp)
        assertFalse(press(help, TuiKey.Quit).state.showHelp)
        assertEquals(TuiEffect.None, press(help, TuiKey.Quit).effect)
        assertFalse(press(help, TuiKey.Escape).state.showHelp)
        assertTrue(press(help, TuiKey.Down).state.showHelp)
    }

    @Test
    fun `enter executes per panel and disabled actions explain themselves`() {
        assertEquals(
            TuiEffect.Execute("board", null),
            press(state(TuiPanel.Board), TuiKey.Enter).effect,
        )
        assertEquals(
            TuiEffect.Execute("open-job", "job-2"),
            press(state(TuiPanel.Jobs), TuiKey.Down, TuiKey.Enter).effect,
        )
        assertEquals(
            TuiEffect.Execute("pipeline-daily", null),
            press(state(TuiPanel.Actions), TuiKey.Enter).effect,
        )
        val disabled = press(state(TuiPanel.Actions), TuiKey.End, TuiKey.Enter)
        assertEquals(TuiEffect.None, disabled.effect)
        assertTrue(disabled.state.statusIsError)
        assertTrue(disabled.state.status.contains("server stopped"), disabled.state.status)
        val account = press(state(TuiPanel.Accounts), TuiKey.Enter)
        assertEquals(TuiEffect.None, account.effect)
        assertTrue(account.state.status.contains("acc-a"), account.state.status)
        val alert = press(state(TuiPanel.Alerts), TuiKey.Enter)
        assertTrue(alert.state.statusIsError)
        assertTrue(alert.state.status.contains("gate-x"), alert.state.status)
    }

    @Test
    fun `cancel-job always confirms first and abort executes nothing`() {
        val asked = press(state(TuiPanel.Jobs), TuiKey.CancelJob)
        assertEquals(TuiEffect.None, asked.effect)
        assertEquals("job-1", asked.state.pendingConfirmation?.jobId)
        assertTrue(
            asked.state.pendingConfirmation
                ?.prompt
                ?.contains("job-1") == true,
        )
        val aborted = press(asked.state, TuiKey.Escape)
        assertNull(aborted.state.pendingConfirmation)
        assertEquals(TuiEffect.None, aborted.effect)
        assertTrue(aborted.state.status.contains("nothing was executed"))
        val confirmed = press(asked.state, TuiKey.Confirm)
        assertEquals(TuiEffect.Execute("cancel-job", "job-1"), confirmed.effect)
        assertNull(confirmed.state.pendingConfirmation)
        val viaActions = press(state(TuiPanel.Actions), TuiKey.Down, TuiKey.Down, TuiKey.Down, TuiKey.Enter)
        assertEquals(TuiEffect.None, viaActions.effect)
        assertEquals("job-1", viaActions.state.pendingConfirmation?.jobId)
        val terminal = press(state(TuiPanel.Jobs), TuiKey.Down, TuiKey.CancelJob)
        assertNull(terminal.state.pendingConfirmation)
        assertTrue(terminal.state.status.contains("already done"), terminal.state.status)
        val noJobs = TuiState(snapshot = snapshot(jobs = emptyList()), panel = TuiPanel.Jobs)
        assertTrue(press(noJobs, TuiKey.Enter).state.status.contains("No job selected"))
        assertTrue(press(noJobs, TuiKey.CancelJob).state.status.contains("No active job"))
    }

    @Test
    fun `placeholder navigates fully but every execution is refused with the reason`() {
        val source = placeholderSource(reason = "workspace not found: /nope")
        var current = TuiState(snapshot = source.snapshot, mode = source.mode)
        current = press(current, TuiKey.Tab, TuiKey.Down, TuiKey.Help).state
        assertTrue(current.showHelp)
        current = press(current, TuiKey.Escape, TuiKey.PanelJump(3)).state
        assertEquals(TuiPanel.Actions, current.panel)
        val enter = press(current, TuiKey.Enter)
        assertEquals(TuiEffect.None, enter.effect)
        assertTrue(enter.state.statusIsError)
        assertTrue(enter.state.status.contains("placeholder"), enter.state.status)
        assertTrue(enter.state.status.contains("workspace not found"), enter.state.status)
        val cancel = press(current.copy(panel = TuiPanel.Jobs), TuiKey.CancelJob)
        assertEquals(TuiEffect.None, cancel.effect)
        assertNull(cancel.state.pendingConfirmation)
        assertEquals(TuiEffect.Refresh, press(current, TuiKey.Refresh).effect)
        assertEquals(TuiEffect.Quit, press(current, TuiKey.Quit).effect)
    }

    @Test
    fun `snapshot and result folding clamp selections and keep status`() {
        val before =
            press(state(TuiPanel.Jobs), TuiKey.End).state.copy(
                refreshing = true,
                status = "job job-3: cancelled",
            )
        val shrunk =
            TuiReducer.onSnapshot(
                before,
                TuiSource(snapshot(jobs = listOf(TuiJob(id = "only", state = "done", target = "local"))), TuiMode.Live),
            )
        assertEquals(0, shrunk.selectedIndex())
        assertFalse(shrunk.refreshing)
        assertEquals(1, shrunk.refreshCount)
        assertEquals("job job-3: cancelled", shrunk.status)
        val failed = TuiReducer.onRefreshFailed(before, "disk gone")
        assertTrue(failed.statusIsError)
        assertTrue(failed.status.contains("disk gone"))
        assertEquals(before.snapshot, failed.snapshot)
        val result =
            TuiReducer.onActionResult(
                before,
                TuiActionResult("open-job", ok = true, message = "job-1 running", detail = "line1\n\nline2"),
            )
        assertEquals("job-1 running", result.status)
        assertFalse(result.statusIsError)
        assertEquals(listOf("line1", "line2"), result.detailLines)
        val placeholder =
            TuiState(
                snapshot = placeholderSnapshot("no workspace"),
                mode = TuiMode.Placeholder("no workspace"),
            )
        val becameLive = TuiReducer.onSnapshot(placeholder, TuiSource(snapshot(), TuiMode.Live))
        assertFalse(becameLive.isPlaceholder)
        assertTrue(becameLive.status.contains("live data"), becameLive.status)
    }

    @Test
    fun `terminal key names decode to intents`() {
        assertEquals(TuiKey.Tab, tuiKeyFor("Tab"))
        assertEquals(TuiKey.BackTab, tuiKeyFor("Tab", shift = true))
        assertEquals(TuiKey.Enter, tuiKeyFor("Enter"))
        assertEquals(TuiKey.Escape, tuiKeyFor("Escape"))
        assertEquals(TuiKey.Up, tuiKeyFor("ArrowUp"))
        assertEquals(TuiKey.Up, tuiKeyFor("k"))
        assertEquals(TuiKey.Down, tuiKeyFor("j"))
        assertEquals(TuiKey.Left, tuiKeyFor("h"))
        assertEquals(TuiKey.Right, tuiKeyFor("ArrowRight"))
        assertEquals(TuiKey.Quit, tuiKeyFor("q"))
        assertEquals(TuiKey.Refresh, tuiKeyFor("r"))
        assertEquals(TuiKey.Help, tuiKeyFor("?"))
        assertEquals(TuiKey.Confirm, tuiKeyFor("y"))
        assertEquals(TuiKey.Escape, tuiKeyFor("n"))
        assertEquals(TuiKey.CancelJob, tuiKeyFor("c"))
        assertEquals(TuiKey.Home, tuiKeyFor("g"))
        assertEquals(TuiKey.End, tuiKeyFor("G", shift = true))
        assertEquals(TuiKey.PageUp, tuiKeyFor("PageUp"))
        assertEquals(TuiKey.PageDown, tuiKeyFor("PageDown"))
        assertEquals(TuiKey.PanelJump(4), tuiKeyFor("5"))
        assertEquals(TuiKey.Other, tuiKeyFor("c", ctrl = true))
        assertEquals(TuiKey.Other, tuiKeyFor("F1"))
    }
}
