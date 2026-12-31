package com.rotalex.videostudio.core.engine.cli2

/**
 * TUI renderer: [TuiState] -> [CellBuffer] -> ANSI frame or plain text.
 * Frame diffing emits only changed runs, so a 1s refresh over SSH stays
 * cheap. Themes are data; mono theme emits no color at all.
 */
data class CellStyle(
    val fg: Int = -1,
    val bg: Int = -1,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val underline: Boolean = false,
) {
    fun ansi(): String {
        val codes = mutableListOf<String>()
        if (bold) codes.add("1")
        if (dim) codes.add("2")
        if (underline) codes.add("4")
        if (fg >= 0) codes.add("38;5;$fg")
        if (bg >= 0) codes.add("48;5;$bg")
        return if (codes.isEmpty()) {
            Ansi.RESET
        } else {
            "${Ansi.ESC}[${codes.joinToString(";")}m"
        }
    }

    companion object {
        val PLAIN = CellStyle()
    }
}

data class Cell(
    val char: String = " ",
    val style: CellStyle = CellStyle.PLAIN,
)

class CellBuffer(
    val width: Int,
    val height: Int,
) {
    private val cells = Array(height) { Array(width) { Cell() } }

    operator fun get(
        x: Int,
        y: Int,
    ): Cell = if (x in 0 until width && y in 0 until height) cells[y][x] else Cell()

    fun set(
        x: Int,
        y: Int,
        char: String,
        style: CellStyle = CellStyle.PLAIN,
    ) {
        if (x in 0 until width && y in 0 until height) {
            cells[y][x] = Cell(char, style)
        }
    }

    /** Write text starting at (x,y), clipped at [maxX]; returns next x. */
    fun text(
        x: Int,
        y: Int,
        text: String,
        style: CellStyle = CellStyle.PLAIN,
        maxX: Int = width,
    ): Int {
        var cx = x
        for (ch in text) {
            if (cx >= minOf(maxX, width)) break
            val w = TextUtil.charWidth(ch)
            if (w == 0) continue
            set(cx, y, ch.toString(), style)
            if (w == 2 && cx + 1 < width) set(cx + 1, y, "", style)
            cx += w
        }
        return cx
    }

    fun fill(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        char: String = " ",
        style: CellStyle = CellStyle.PLAIN,
    ) {
        for (row in y until minOf(y + h, height)) {
            for (col in x until minOf(x + w, width)) {
                set(col, row, char, style)
            }
        }
    }

    fun box(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        title: String = "",
        style: CellStyle = CellStyle.PLAIN,
        focused: Boolean = false,
    ) {
        if (w < 2 || h < 2) return
        val tl = if (focused) "┏" else "┌"
        val tr = if (focused) "┓" else "┐"
        val bl = if (focused) "┗" else "└"
        val br = if (focused) "┛" else "┘"
        val hz = if (focused) "━" else "─"
        val vt = if (focused) "┃" else "│"
        set(x, y, tl, style)
        set(x + w - 1, y, tr, style)
        set(x, y + h - 1, bl, style)
        set(x + w - 1, y + h - 1, br, style)
        for (col in x + 1 until x + w - 1) {
            set(col, y, hz, style)
            set(col, y + h - 1, hz, style)
        }
        for (row in y + 1 until y + h - 1) {
            set(x, row, vt, style)
            set(x + w - 1, row, vt, style)
        }
        if (title.isNotEmpty() && w > 6) {
            text(x + 2, y, " $title ", style.copy(bold = true), x + w - 2)
        }
    }

    fun toPlainText(): String =
        cells
            .joinToString("\n") { row ->
                row.joinToString("") { it.char }.trimEnd()
            }.trimEnd('\n')

    /** Full ANSI frame (home cursor + every row). */
    fun toAnsi(): String {
        val sb = StringBuilder()
        sb.append("${Ansi.ESC}[H")
        var current = CellStyle.PLAIN
        for (y in 0 until height) {
            var x = 0
            while (x < width) {
                val cell = cells[y][x]
                if (cell.style != current) {
                    sb.append(cell.style.ansi())
                    current = cell.style
                }
                sb.append(cell.char.ifEmpty { "" })
                x++
            }
            if (y < height - 1) sb.append("\r\n")
        }
        sb.append(Ansi.RESET)
        return sb.toString()
    }

    /**
     * Diff against [previous]: cursor moves + changed runs only.
     * Falls back to a full frame when sizes differ.
     */
    fun diffAnsi(previous: CellBuffer?): String {
        if (previous == null || previous.width != width || previous.height != height) {
            return toAnsi()
        }
        val sb = StringBuilder()
        var current = CellStyle.PLAIN
        for (y in 0 until height) {
            var x = 0
            while (x < width) {
                if (cells[y][x] == previous.cells[y][x]) {
                    x++
                    continue
                }
                sb.append("${Ansi.ESC}[${y + 1};${x + 1}H")
                while (x < width && cells[y][x] != previous.cells[y][x]) {
                    val cell = cells[y][x]
                    if (cell.style != current) {
                        sb.append(cell.style.ansi())
                        current = cell.style
                    }
                    sb.append(cell.char)
                    x++
                }
            }
        }
        if (sb.isNotEmpty()) sb.append(Ansi.RESET)
        return sb.toString()
    }

    fun changedCells(previous: CellBuffer): Int {
        if (previous.width != width || previous.height != height) {
            return width * height
        }
        var count = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (cells[y][x] != previous.cells[y][x]) count++
            }
        }
        return count
    }
}

data class TuiTheme(
    val name: String,
    val header: CellStyle,
    val sidebar: CellStyle,
    val sidebarActive: CellStyle,
    val border: CellStyle,
    val borderFocused: CellStyle,
    val selected: CellStyle,
    val muted: CellStyle,
    val accent: CellStyle,
    val success: CellStyle,
    val warning: CellStyle,
    val error: CellStyle,
    val statusBar: CellStyle,
) {
    companion object {
        val DARK =
            TuiTheme(
                "dark",
                header = CellStyle(fg = 231, bg = 24, bold = true),
                sidebar = CellStyle(fg = 250),
                sidebarActive = CellStyle(fg = 231, bg = 61, bold = true),
                border = CellStyle(fg = 240),
                borderFocused = CellStyle(fg = 141, bold = true),
                selected = CellStyle(fg = 231, bg = 61),
                muted = CellStyle(fg = 245, dim = true),
                accent = CellStyle(fg = 141, bold = true),
                success = CellStyle(fg = 42),
                warning = CellStyle(fg = 214),
                error = CellStyle(fg = 196, bold = true),
                statusBar = CellStyle(fg = 250, bg = 236),
            )
        val LIGHT =
            TuiTheme(
                "light",
                header = CellStyle(fg = 231, bg = 25, bold = true),
                sidebar = CellStyle(fg = 236),
                sidebarActive = CellStyle(fg = 231, bg = 25, bold = true),
                border = CellStyle(fg = 250),
                borderFocused = CellStyle(fg = 25, bold = true),
                selected = CellStyle(fg = 231, bg = 68),
                muted = CellStyle(fg = 243),
                accent = CellStyle(fg = 25, bold = true),
                success = CellStyle(fg = 28),
                warning = CellStyle(fg = 130),
                error = CellStyle(fg = 160, bold = true),
                statusBar = CellStyle(fg = 236, bg = 254),
            )
        val MONO =
            TuiTheme(
                "mono",
                header = CellStyle(bold = true),
                sidebar = CellStyle.PLAIN,
                sidebarActive = CellStyle(bold = true, underline = true),
                border = CellStyle.PLAIN,
                borderFocused = CellStyle(bold = true),
                selected = CellStyle(bold = true, underline = true),
                muted = CellStyle(dim = true),
                accent = CellStyle(bold = true),
                success = CellStyle.PLAIN,
                warning = CellStyle(bold = true),
                error = CellStyle(bold = true, underline = true),
                statusBar = CellStyle(dim = true),
            )

        fun byName(name: String): TuiTheme =
            when (name.lowercase()) {
                "light" -> LIGHT
                "mono" -> MONO
                else -> DARK
            }
    }
}

object TuiRenderer {
    fun render(
        state: TuiState,
        theme: TuiTheme = TuiTheme.DARK,
    ): CellBuffer {
        val buffer = CellBuffer(state.width, state.height)
        val layout = state.layout()
        renderHeader(buffer, state, theme)
        var x = 0
        if (layout.sidebarWidth > 0) {
            renderSidebar(buffer, state, theme, x, layout.sidebarWidth)
            x += layout.sidebarWidth
        }
        renderMain(buffer, state, theme, x, layout.mainWidth)
        x += layout.mainWidth
        if (layout.detailWidth > 0) {
            renderDetail(buffer, state, theme, x, layout.detailWidth)
        }
        renderFooter(buffer, state, theme)
        state.dialog?.let { renderDialog(buffer, state, theme, it) }
        if (state.mode == TuiMode.COMMAND) renderPalette(buffer, state, theme)
        if (state.mode == TuiMode.FORM) renderForm(buffer, state, theme)
        renderToasts(buffer, state, theme)
        return buffer
    }

    private fun renderHeader(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
    ) {
        buffer.fill(0, 0, buffer.width, 1, " ", theme.header)
        val title =
            " vs · video-studio factory" +
                if (state.accountSlug.isNotEmpty()) " · ${state.accountSlug}" else ""
        buffer.text(0, 0, title, theme.header)
        val right = "${state.screen.label} "
        buffer.text(buffer.width - right.length, 0, right, theme.header)
    }

    private fun renderSidebar(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
        x: Int,
        w: Int,
    ) {
        val h = state.layout().bodyHeight
        buffer.box(
            x,
            1,
            w,
            h,
            "Screens",
            theme.border,
            focused = state.pane == TuiPane.SIDEBAR,
        )
        TuiScreen.entries.forEachIndexed { idx, screen ->
            val y = 2 + idx
            if (y >= 1 + h - 1) return@forEachIndexed
            val active = screen == state.screen
            val style = if (active) theme.sidebarActive else theme.sidebar
            if (active) buffer.fill(x + 1, y, w - 2, 1, " ", style)
            buffer.text(
                x + 2,
                y,
                "${screen.shortcut} ${screen.label}",
                style,
                x + w - 1,
            )
        }
        val hintY = 1 + h - 3
        if (hintY > 2 + TuiScreen.entries.size) {
            buffer.text(x + 2, hintY, "/ search", theme.muted, x + w - 1)
            buffer.text(x + 2, hintY + 1, ": command", theme.muted, x + w - 1)
        }
    }

    private fun renderMain(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
        x: Int,
        w: Int,
    ) {
        val h = state.layout().bodyHeight
        val title =
            state.screen.label +
                state
                    .sortLabel(TuiData.columns(state.screen))
                    .let { if (it.isEmpty()) "" else " · $it" } +
                if (state.mode == TuiMode.SEARCH) " · /${state.search.text}" else ""
        buffer.box(
            x,
            1,
            w,
            h,
            title,
            theme.border,
            focused = state.pane == TuiPane.MAIN,
        )
        val columns = TuiData.columns(state.screen)
        val rows = state.rows()
        val innerWidth = w - 2
        val colWidths = columnWidths(columns, rows, innerWidth)
        // Column header
        var cx = x + 1
        columns.forEachIndexed { idx, column ->
            buffer.text(
                cx,
                2,
                TextUtil.truncate(column, colWidths[idx]),
                theme.muted.copy(bold = true),
                cx + colWidths[idx],
            )
            cx += colWidths[idx] + 1
        }
        val visibleRows = maxOf(0, h - 4)
        val start = scrollOffset(state.selection, visibleRows, rows.size)
        for (offset in 0 until visibleRows) {
            val rowIndex = start + offset
            if (rowIndex >= rows.size) break
            val row = rows[rowIndex]
            val y = 3 + offset
            val selected = rowIndex == state.selection
            if (selected) buffer.fill(x + 1, y, innerWidth, 1, " ", theme.selected)
            cx = x + 1
            row.cells.forEachIndexed { idx, cell ->
                if (idx >= colWidths.size) return@forEachIndexed
                val style =
                    when {
                        selected -> theme.selected
                        cell.lowercase() in setOf("done", "ready", "published", "active") ->
                            theme.success
                        cell.lowercase() in setOf("failed", "error") -> theme.error
                        cell.lowercase() in
                            setOf(
                                "running",
                                "queued",
                                "rendering",
                                "scheduled",
                                "draft",
                            )
                        -> theme.warning
                        else -> CellStyle.PLAIN
                    }
                buffer.text(
                    cx,
                    y,
                    TextUtil.truncate(cell, colWidths[idx]),
                    style,
                    cx + colWidths[idx],
                )
                cx += colWidths[idx] + 1
            }
        }
        if (rows.isEmpty()) {
            buffer.text(x + 2, 3, "(nothing here yet)", theme.muted, x + w - 1)
        }
        if (rows.size > visibleRows && visibleRows > 0) {
            val label = "${state.selection + 1}/${rows.size}"
            buffer.text(x + w - label.length - 2, 1 + h - 1, label, theme.muted)
        }
    }

    /** Distribute inner width across columns proportional to content. */
    fun columnWidths(
        columns: List<String>,
        rows: List<TuiRow>,
        innerWidth: Int,
    ): List<Int> {
        if (columns.isEmpty()) return emptyList()
        val natural =
            columns.mapIndexed { idx, column ->
                maxOf(
                    TextUtil.displayWidth(column),
                    rows.maxOfOrNull {
                        TextUtil.displayWidth(
                            it.cells.getOrElse(idx) { "" },
                        )
                    } ?: 0,
                ).coerceIn(3, 40)
            }
        val available = innerWidth - (columns.size - 1)
        if (natural.sum() <= available) {
            // Give slack to the widest column (usually the title).
            val widths = natural.toMutableList()
            val widest = widths.indices.maxByOrNull { widths[it] } ?: 0
            widths[widest] += available - natural.sum()
            return widths
        }
        val widths = natural.map { minOf(it, 28) }.toMutableList()
        while (widths.sum() > available) {
            val widest = widths.indices.maxByOrNull { widths[it] } ?: break
            if (widths[widest] <= 3) break
            widths[widest]--
        }
        return widths
    }

    fun scrollOffset(
        selection: Int,
        visible: Int,
        total: Int,
    ): Int {
        if (visible <= 0 || total <= visible) return 0
        return (selection - visible / 2).coerceIn(0, total - visible)
    }

    private fun renderDetail(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
        x: Int,
        w: Int,
    ) {
        val h = state.layout().bodyHeight
        buffer.box(
            x,
            1,
            w,
            h,
            "Detail",
            theme.border,
            focused = state.pane == TuiPane.DETAIL,
        )
        val row = state.selectedRow
        if (row == null) {
            buffer.text(x + 2, 2, "Select a row", theme.muted, x + w - 1)
            return
        }
        var y = 2
        buffer.text(
            x + 2,
            y,
            TextUtil.truncate(
                row.cells.firstOrNull() ?: row.id,
                w - 4,
            ),
            theme.accent,
            x + w - 1,
        )
        y += 2
        for ((key, value) in row.detail) {
            if (y >= 1 + h - 1) break
            buffer.text(x + 2, y, key, theme.muted, x + w - 1)
            y++
            for (line in TextUtil.wrap(value, w - 4)) {
                if (y >= 1 + h - 1) break
                buffer.text(x + 2, y, line, CellStyle.PLAIN, x + w - 1)
                y++
            }
        }
    }

    private fun renderFooter(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
    ) {
        val y = buffer.height - 2
        buffer.fill(0, y, buffer.width, 1, " ", theme.statusBar)
        val left =
            when (state.mode) {
                TuiMode.SEARCH -> " /${state.search.text}▌  (enter keep, esc clear)"
                TuiMode.COMMAND -> " :${state.commandLine.text}▌"
                TuiMode.FORM -> " form: tab next field, enter submit, esc cancel"
                TuiMode.DIALOG -> " dialog: enter/y confirm, esc/n cancel"
                TuiMode.NORMAL -> " ${state.statusMessage.ifEmpty {
                    "1-8 screens · / search · : command · q quit"
                }}"
            }
        buffer.text(
            0,
            y,
            TextUtil.truncate(left, buffer.width - 12),
            theme.statusBar,
        )
        val right = "${state.rows().size} rows "
        buffer.text(buffer.width - right.length, y, right, theme.statusBar)
        buffer.text(
            0,
            buffer.height - 1,
            " vs ${FactoryCommands.VERSION} · ${state.screen.label.lowercase()}",
            theme.muted,
        )
    }

    private fun renderDialog(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
        dialog: DialogState,
    ) {
        val w = minOf(buffer.width - 8, 60).coerceAtLeast(24)
        val lines = TextUtil.wrap(dialog.body, w - 4)
        val h = lines.size + 5
        val x = (buffer.width - w) / 2
        val y = maxOf(1, (buffer.height - h) / 2)
        buffer.fill(x, y, w, h, " ", CellStyle.PLAIN)
        buffer.box(
            x,
            y,
            w,
            h,
            dialog.title,
            if (dialog.destructive) theme.error else theme.borderFocused,
            focused = true,
        )
        lines.forEachIndexed { idx, line ->
            buffer.text(x + 2, y + 2 + idx, line, CellStyle.PLAIN, x + w - 2)
        }
        val buttons = "[ ${dialog.confirmLabel} ]  [ ${dialog.cancelLabel} ]"
        buffer.text(
            x + 2,
            y + h - 2,
            buttons,
            if (dialog.destructive) theme.error else theme.accent,
            x + w - 2,
        )
    }

    private fun renderPalette(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
    ) {
        val index = HelpRenderer.commandIndex(FactoryCommands.root())
        val candidates = state.paletteCandidates(index)
        val w = minOf(buffer.width - 8, 72).coerceAtLeast(30)
        val h = minOf(candidates.size + 2, buffer.height - 6).coerceAtLeast(3)
        val x = (buffer.width - w) / 2
        val y = 2
        buffer.fill(x, y, w, h, " ", CellStyle.PLAIN)
        buffer.box(x, y, w, h, "Command", theme.borderFocused, focused = true)
        candidates.take(h - 2).forEachIndexed { idx, (command, help) ->
            val style =
                if (idx == state.paletteIndex) {
                    theme.selected
                } else {
                    CellStyle.PLAIN
                }
            if (idx == state.paletteIndex) {
                buffer.fill(x + 1, y + 1 + idx, w - 2, 1, " ", style)
            }
            buffer.text(
                x + 2,
                y + 1 + idx,
                TextUtil.truncate("$command  $help", w - 4),
                style,
                x + w - 2,
            )
        }
    }

    private fun renderForm(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
    ) {
        val w = minOf(buffer.width - 8, 64).coerceAtLeast(30)
        val h = state.formFields.size * 2 + 4
        val x = (buffer.width - w) / 2
        val y = maxOf(1, (buffer.height - h) / 2)
        buffer.fill(x, y, w, h, " ", CellStyle.PLAIN)
        buffer.box(x, y, w, h, "Form", theme.borderFocused, focused = true)
        state.formFields.forEachIndexed { idx, field ->
            val fy = y + 2 + idx * 2
            val active = idx == state.formIndex
            val value = if (active) state.formEditor.text + "▌" else field.value
            buffer.text(
                x + 2,
                fy,
                TextUtil.truncate("${field.label}: $value", w - 4),
                if (active) theme.accent else CellStyle.PLAIN,
                x + w - 2,
            )
            field.error?.let {
                buffer.text(x + 2, fy + 1, "! $it", theme.error, x + w - 2)
            }
        }
    }

    private fun renderToasts(
        buffer: CellBuffer,
        state: TuiState,
        theme: TuiTheme,
    ) {
        var y = 1
        for (toast in state.toasts.takeLast(3)) {
            val style =
                when (toast.severity) {
                    Severity.ERROR -> theme.error
                    Severity.WARN -> theme.warning
                    else -> theme.success
                }
            val text = " ${toast.message} "
            val x = maxOf(0, buffer.width - TextUtil.displayWidth(text) - 1)
            buffer.fill(x, y, TextUtil.displayWidth(text), 1, " ", style)
            buffer.text(x, y, text, style)
            y++
        }
    }
}
