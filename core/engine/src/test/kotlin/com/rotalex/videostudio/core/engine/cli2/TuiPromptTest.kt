package com.rotalex.videostudio.core.engine.cli2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TuiPromptTest {
    private fun key(c: Char) = KeyEvent.CharKey(c)

    private fun special(k: Key) = KeyEvent.Special(k)

    @Test fun keyDecoding() {
        val events = KeyEvent.decode("ab\u001B[A\u001B[B\r\u007F\u0003")
        assertEquals(7, events.size)
        assertEquals(KeyEvent.CharKey('a'), events[0])
        assertEquals(KeyEvent.Special(Key.UP), events[2])
        assertEquals(KeyEvent.Special(Key.DOWN), events[3])
        assertEquals(KeyEvent.Special(Key.ENTER), events[4])
        assertEquals(KeyEvent.Special(Key.BACKSPACE), events[5])
        assertEquals(KeyEvent.Special(Key.CTRL_C), events[6])
        assertEquals(
            listOf(KeyEvent.Special(Key.PAGE_DOWN)),
            KeyEvent.decode("\u001B[6~"),
        )
        assertEquals(
            listOf(KeyEvent.Special(Key.ESCAPE)),
            KeyEvent.decode("\u001B"),
        )
    }

    @Test fun lineEditorEditing() {
        val editor = LineEditor("hola mundo")
        editor.handle(special(Key.CTRL_W))
        assertEquals("hola ", editor.text)
        editor.handle(special(Key.HOME))
        editor.handle(key('X'))
        assertEquals("Xhola ", editor.text)
        editor.handle(special(Key.CTRL_U))
        assertEquals("hola ", editor.text)
        editor.handle(special(Key.END))
        editor.handle(special(Key.BACKSPACE))
        assertEquals("hola", editor.text)
    }

    @Test fun confirmPrompt() {
        val prompt = ConfirmPrompt("Delete?", default = false)
        prompt.handle(special(Key.ENTER))
        assertEquals(PromptStatus.DONE, prompt.status)
        assertEquals(false, prompt.answer)
        val yes = ConfirmPrompt("Delete?", default = false)
        yes.handle(key('y'))
        assertEquals(true, yes.answer)
        val cancelled = ConfirmPrompt("Delete?")
        cancelled.handle(special(Key.ESCAPE))
        assertEquals(PromptStatus.CANCELLED, cancelled.status)
        assertTrue(ConfirmPrompt("Sure?", true).render().contains("[Y/n]"))
    }

    @Test fun textPromptValidationAndCompletion() {
        val prompt =
            TextPrompt(
                "Slug",
                validator = { value ->
                    if (Validate.isSlug(value)) null else "must be a slug"
                },
                completions = listOf("story-arc", "stick-figure", "neon-night"),
            )
        "Not Slug".forEach { prompt.handle(key(it)) }
        prompt.handle(special(Key.ENTER))
        assertEquals(PromptStatus.EDITING, prompt.status)
        assertEquals("must be a slug", prompt.error)
        val completing =
            TextPrompt(
                "Preset",
                completions = listOf("story-arc", "stick-figure"),
            )
        completing.handle(key('s'))
        completing.handle(key('t'))
        val matches = completing.complete()
        assertEquals(2, matches.size)
        assertEquals("st", completing.editor.text) // common prefix already typed
        completing.handle(key('o'))
        completing.complete()
        assertEquals("story-arc", completing.editor.text)
        val password = TextPrompt("Token", password = true)
        "secret".forEach { password.handle(key(it)) }
        assertFalse(password.render().joinToString().contains("secret"))
        assertTrue(password.render().joinToString().contains("•••"))
    }

    @Test fun selectPromptNavigationAndFilter() {
        val items =
            listOf("story-arc", "neon-night", "data-bars", "poster-pop")
                .map { SelectItem(it, it) }
        val prompt = SelectPrompt("Preset", items)
        prompt.handle(special(Key.DOWN))
        assertEquals("neon-night", prompt.selected!!.value)
        prompt.handle(special(Key.UP))
        prompt.handle(special(Key.UP))
        assertEquals("poster-pop", prompt.selected!!.value) // wraps
        val filtered = SelectPrompt("Preset", items)
        "neon".forEach { filtered.handle(key(it)) }
        assertEquals(1, filtered.visible.size)
        filtered.handle(special(Key.ENTER))
        assertEquals(PromptStatus.DONE, filtered.status)
        assertEquals("neon-night", filtered.selected!!.value)
        assertTrue(filtered.render().any { it.contains("❯") })
    }

    @Test fun multiSelectPrompt() {
        val items =
            listOf("instagram", "threads", "tiktok")
                .map { SelectItem(it, it) }
        val prompt = MultiSelectPrompt("Platforms", items, minChecked = 1)
        prompt.handle(special(Key.ENTER))
        assertEquals(PromptStatus.EDITING, prompt.status)
        assertTrue(prompt.error!!.contains("at least"))
        prompt.handle(special(Key.SPACE))
        prompt.handle(special(Key.DOWN))
        prompt.handle(special(Key.SPACE))
        assertEquals(setOf("instagram", "threads"), prompt.checked)
        prompt.handle(special(Key.ENTER))
        assertEquals(PromptStatus.DONE, prompt.status)
        val all = MultiSelectPrompt("Platforms", items)
        all.handle(key('a'))
        assertEquals(3, all.checked.size)
        all.handle(key('a'))
        assertEquals(0, all.checked.size)
    }

    @Test fun numberPrompt() {
        val prompt = NumberPrompt("Workers", 2.0, min = 1.0, max = 16.0)
        prompt.handle(special(Key.UP))
        assertEquals(3.0, prompt.value)
        prompt.handle(special(Key.ENTER))
        assertEquals(PromptStatus.DONE, prompt.status)
        val bad = NumberPrompt("Workers", 99.0, min = 1.0, max = 16.0)
        bad.handle(special(Key.ENTER))
        assertEquals(PromptStatus.EDITING, bad.status)
        assertTrue(bad.error!!.contains("16"))
    }

    private fun demoState(): TuiState {
        val factory = InMemoryFactory(seed = 9)
        factory.seedDemo()
        val state = TuiState()
        state.resize(110, 30)
        TuiData.populate(state, factory, "hazlo-ahora", CliConfig())
        return state
    }

    @Test fun tuiNavigationAndScreens() {
        val state = demoState()
        assertEquals(TuiScreen.DASHBOARD, state.screen)
        assertTrue(state.rows().isNotEmpty())
        val action = state.handleKey(key('3'))
        assertTrue(action is TuiAction.Navigate)
        assertEquals(TuiScreen.VIDEOS, state.screen)
        assertEquals(6, state.rows().size)
        state.handleKey(special(Key.DOWN))
        assertEquals(1, state.selection)
        state.handleKey(special(Key.END))
        assertEquals(5, state.selection)
        state.handleKey(special(Key.HOME))
        assertEquals(0, state.selection)
        state.handleKey(special(Key.ESCAPE)) // back
        assertEquals(TuiScreen.DASHBOARD, state.screen)
        val quit = state.handleKey(key('q'))
        assertTrue(quit is TuiAction.Quit)
        assertFalse(state.running)
    }

    @Test fun tuiSearchAndPalette() {
        val state = demoState()
        state.handleKey(key('3'))
        state.handleKey(key('/'))
        assertEquals(TuiMode.SEARCH, state.mode)
        "dia-3".forEach { state.handleKey(key(it)) }
        assertEquals(1, state.rows().size)
        state.handleKey(special(Key.ESCAPE))
        assertEquals(TuiMode.NORMAL, state.mode)
        assertEquals(6, state.rows().size)

        val index = HelpRenderer.commandIndex(FactoryCommands.root())
        state.handleKey(key(':'))
        assertEquals(TuiMode.COMMAND, state.mode)
        "render enq".forEach { state.handleKey(key(it)) }
        val candidates = state.paletteCandidates(index)
        assertTrue(
            candidates.any { it.first.contains("render enqueue") },
            candidates.toString(),
        )
        val action = state.handleKey(special(Key.ENTER), index)
        assertTrue(action is TuiAction.RunCommand, "$action")
        assertEquals(
            listOf("render", "enqueue"),
            (action as TuiAction.RunCommand).argv,
        )
    }

    @Test fun tuiFormAndDialog() {
        val state = demoState()
        state.openForm(
            listOf(
                FormField("slug", "Slug", required = true),
                FormField("title", "Title"),
            ),
        )
        assertEquals(TuiMode.FORM, state.mode)
        state.handleKey(special(Key.ENTER)) // slug empty -> stays
        assertEquals(TuiMode.FORM, state.mode)
        "dia-7".forEach { state.handleKey(key(it)) }
        state.handleKey(special(Key.TAB))
        "Hola".forEach { state.handleKey(key(it)) }
        val submit = state.handleKey(special(Key.ENTER))
        assertTrue(submit is TuiAction.SubmitForm)
        assertEquals("dia-7", (submit as TuiAction.SubmitForm).values["slug"])
        assertEquals("Hola", submit.values["title"])

        state.openDialog(
            DialogState(
                "Delete?",
                "This cannot be undone",
                destructive = true,
                actionId = "delete:dia-7",
            ),
        )
        val confirmed = state.handleKey(key('y'))
        assertTrue(confirmed is TuiAction.ConfirmDialog)
        assertEquals(
            "delete:dia-7",
            (confirmed as TuiAction.ConfirmDialog).actionId,
        )
        state.openDialog(DialogState("Delete?", "sure", actionId = "x"))
        state.handleKey(key('n'))
        assertEquals(TuiMode.NORMAL, state.mode)
    }

    @Test fun tuiLayoutBreakpointsAndMouse() {
        val state = demoState()
        state.resize(160, 40)
        assertTrue(state.layout().detailWidth > 0)
        assertTrue(state.layout().sidebarWidth > 0)
        state.resize(70, 24)
        assertEquals(0, state.layout().detailWidth)
        assertTrue(state.layout().sidebarWidth > 0)
        state.resize(50, 20)
        assertEquals(0, state.layout().sidebarWidth)
        state.resize(110, 30)
        // Click on sidebar "Videos" (index 2 -> y=4) navigates.
        val action = state.handleClick(3, 4)
        assertTrue(action is TuiAction.Navigate)
        assertEquals(TuiScreen.VIDEOS, state.screen)
    }

    @Test fun tuiSortCycleAndToasts() {
        val state = demoState()
        state.handleKey(key('3'))
        val before = state.rows().map { it.cells[0] }
        state.cycleSort(5)
        assertTrue(
            state
                .sortLabel(TuiData.columns(TuiScreen.VIDEOS))
                .contains("slug"),
        )
        state.cycleSort(5) // descending
        val descending = state.rows().map { it.cells[0] }
        assertEquals(before.sortedDescending(), descending)
        state.toast("render done", Severity.INFO, ttlTicks = 5)
        assertEquals(1, state.toasts.size)
        repeat(6) { state.advanceTick() }
        assertEquals(0, state.toasts.size)
    }

    @Test fun tuiRenderSnapshot() {
        val state = demoState()
        state.handleKey(key('4')) // renders
        val buffer = TuiRenderer.render(state)
        val text = buffer.toPlainText()
        assertTrue(text.contains("video-studio factory"), text)
        assertTrue(text.contains("Renders"))
        assertTrue(text.contains("Dashboard"))
        assertTrue(text.contains("queued") || text.contains("running"))
        val lines = text.lines()
        assertTrue(lines.size <= 30)
        // Detail pane appears at this width.
        assertTrue(text.contains("Detail"))
    }

    @Test fun cellBufferDiff() {
        val a = CellBuffer(20, 5)
        a.text(0, 0, "hello")
        val b = CellBuffer(20, 5)
        b.text(0, 0, "hallo")
        assertEquals(1, b.changedCells(a))
        val diff = b.diffAnsi(a)
        assertTrue(diff.contains("a"))
        assertTrue(diff.length < b.toAnsi().length)
        // Identical buffers diff to nothing.
        assertEquals("", a.diffAnsi(a))
        // Box drawing.
        val boxed = CellBuffer(12, 4)
        boxed.box(0, 0, 12, 4, "Title")
        assertTrue(boxed.toPlainText().contains("Title"))
        assertTrue(boxed.toPlainText().contains("┌"))
    }

    @Test fun columnWidthsFit() {
        val columns = listOf("slug", "title", "status")
        val rows =
            listOf(
                TuiRow(
                    "1",
                    listOf(
                        "dia-1",
                        "a very long title that should shrink",
                        "ready",
                    ),
                ),
            )
        val widths = TuiRenderer.columnWidths(columns, rows, 40)
        assertTrue(widths.sum() + columns.size - 1 <= 40, widths.toString())
        assertTrue(widths.all { it >= 3 })
    }

    @Test fun themes() {
        assertEquals("dark", TuiTheme.byName("dark").name)
        assertEquals("light", TuiTheme.byName("light").name)
        assertEquals("mono", TuiTheme.byName("mono").name)
        assertEquals("dark", TuiTheme.byName("whatever").name)
        val state = demoState()
        val mono = TuiRenderer.render(state, TuiTheme.MONO).toAnsi()
        // Mono still emits cursor/style resets but no 256-color codes.
        assertFalse(mono.contains("38;5"))
    }
}
