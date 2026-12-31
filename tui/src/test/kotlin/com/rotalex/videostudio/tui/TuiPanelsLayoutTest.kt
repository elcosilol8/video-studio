package com.rotalex.videostudio.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TuiPanelsLayoutTest {
    @Test
    fun `every panel has rows for live empty and placeholder snapshots`() {
        val empty = TuiSnapshot(workspaceRoot = "/ws", generatedAtEpochMs = 1L, accounts = emptyList())
        for (panel in TuiPanel.entries) {
            assertTrue(panelRows(panel, empty).isNotEmpty(), panel.name)
            assertTrue(panelRows(panel, placeholderSnapshot("no workspace")).isNotEmpty(), panel.name)
        }
        assertEquals("(no jobs recorded)", jobRows(empty).single().text)
        assertEquals("(no gate alerts)", alertRows(empty).single().text)
        assertTrue(accountRows(empty).any { it.text.contains("account add ID") })
        assertTrue(boardRows(empty).single().text.contains("board unavailable"))
    }

    @Test
    fun `placeholder is complete labelled example data with disabled actions`() {
        val source = placeholderSource(reason = "workspace not found: /nope", workspaceRoot = "/nope")
        val snapshot = source.snapshot
        assertTrue(source.mode is TuiMode.Placeholder)
        assertTrue(snapshot.accounts.all { it.id.startsWith("example") })
        assertTrue(snapshot.accounts.all { it.label.contains("(example)") })
        assertTrue(snapshot.jobs.all { it.id.startsWith("example") })
        assertTrue(snapshot.gateAlerts.single().contains("(example)"))
        assertEquals(
            listOf("pipeline-daily", "board", "open-job", "cancel-job", "open-studio"),
            snapshot.actions.map { it.id },
        )
        assertTrue(snapshot.actions.none { it.enabled })
        assertTrue(snapshot.actions.all { it.detail.contains("workspace not found") })
        val plain = renderTuiPlain(snapshot, source.mode)
        assertTrue(plain.contains("PLACEHOLDER — example data"), plain)
        assertTrue(plain.contains("example-account"), plain)
        assertTrue(plain.contains("example-job"), plain)
        val livePlain = renderTuiPlain(snapshot)
        assertTrue(!livePlain.contains("PLACEHOLDER"), livePlain)
    }

    @Test
    fun `row kinds reflect job account action and alert severity`() {
        val snapshot =
            TuiSnapshot(
                workspaceRoot = "/ws",
                generatedAtEpochMs = 1L,
                accounts = listOf(TuiAccount("a", "A", "paused")),
                jobs =
                    listOf(
                        TuiJob("j1", "done", "local"),
                        TuiJob("j2", "failed", "local"),
                        TuiJob("j3", "running", "local"),
                    ),
                gateAlerts = listOf("gate broken"),
                errors = listOf("board: boom"),
                actions =
                    listOf(
                        TuiAction("board", "View board", enabled = true, detail = "board"),
                        TuiAction("cancel-job", "Cancel job", enabled = false, detail = "no active job"),
                    ),
            )
        assertEquals(
            listOf(TuiRowKind.Ok, TuiRowKind.Error, TuiRowKind.Normal),
            jobRows(snapshot).map { it.kind },
        )
        assertEquals(TuiRowKind.Warning, accountRows(snapshot).single().kind)
        assertEquals(
            listOf(TuiRowKind.Error, TuiRowKind.Error),
            alertRows(snapshot).map { it.kind },
        )
        assertEquals(
            listOf(TuiRowKind.Normal, TuiRowKind.Disabled),
            actionRows(snapshot).map { it.kind },
        )
        assertTrue(isTerminalJobState("Cancelled"))
        assertTrue(!isTerminalJobState("running"))
    }

    @Test
    fun `layout mode follows terminal size`() {
        assertEquals(TuiLayoutMode.Wide, tuiLayoutMode(160, 40))
        assertEquals(TuiLayoutMode.Wide, tuiLayoutMode(120, 28))
        assertEquals(TuiLayoutMode.Medium, tuiLayoutMode(100, 30))
        assertEquals(TuiLayoutMode.Medium, tuiLayoutMode(84, 22))
        assertEquals(TuiLayoutMode.Compact, tuiLayoutMode(80, 24))
        assertEquals(TuiLayoutMode.Compact, tuiLayoutMode(160, 20))
        assertEquals(TuiLayoutMode.Compact, tuiLayoutMode(40, 10))
    }

    @Test
    fun `visible window always contains the selection`() {
        assertEquals(0..4, visibleWindow(rowCount = 20, selected = 0, capacity = 5))
        assertEquals(0..4, visibleWindow(rowCount = 20, selected = 4, capacity = 5))
        assertEquals(1..5, visibleWindow(rowCount = 20, selected = 5, capacity = 5))
        assertEquals(15..19, visibleWindow(rowCount = 20, selected = 19, capacity = 5))
        assertEquals(0..2, visibleWindow(rowCount = 3, selected = 2, capacity = 5))
        assertTrue(visibleWindow(rowCount = 0, selected = 0, capacity = 5).isEmpty())
        assertTrue(visibleWindow(rowCount = 3, selected = 0, capacity = 0).isEmpty())
    }

    @Test
    fun `truncate pad and borders are exact width`() {
        assertEquals("abc", truncateToWidth("abcdef", 3).replace("…", "c"))
        assertEquals("ab…", truncateToWidth("abcdef", 3))
        assertEquals("…", truncateToWidth("abcdef", 1))
        assertEquals("", truncateToWidth("abcdef", 0))
        assertEquals("ab   ", padToWidth("ab", 5))
        assertEquals(5, padToWidth("abcdefgh", 5).length)
        val top = panelBorderLine(TuiPanel.Jobs, width = 30, focused = true, top = true, windowLabel(2..6, 12))
        assertEquals(30, top.length)
        assertTrue(top.startsWith("┏"), top)
        assertTrue(top.contains("2 Jobs"), top)
        assertTrue(top.contains("3-7/12"), top)
        val bottom = panelBorderLine(TuiPanel.Jobs, width = 30, focused = false, top = false)
        assertEquals(30, bottom.length)
        assertTrue(bottom.startsWith("╰") && bottom.endsWith("╯"), bottom)
        val narrow = panelBorderLine(TuiPanel.Accounts, width = 8, focused = false, top = true)
        assertEquals(8, narrow.length)
    }

    @Test
    fun `help documents every key`() {
        val help = helpLines().joinToString("\n")
        for (token in listOf("Tab", "Enter", "cancel", "refresh", "help", "quit", "placeholder")) {
            assertTrue(help.contains(token), token)
        }
    }
}
