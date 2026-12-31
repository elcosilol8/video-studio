package com.rotalex.videostudio.core.engine.cli2

/**
 * TUI state model: screens, focus, modes, keybindings, command palette,
 * forms, dialogs, toasts and layout breakpoints. Pure and deterministic —
 * the terminal adapter feeds [KeyEvent]s and ticks, the renderer paints
 * [TuiState]. Nothing here reads a clock or a terminal.
 */
enum class TuiScreen(
    val label: String,
    val shortcut: Char,
) {
    DASHBOARD("Dashboard", '1'),
    PROJECTS("Projects", '2'),
    VIDEOS("Videos", '3'),
    RENDERS("Renders", '4'),
    PRESETS("Presets", '5'),
    SCHEDULE("Schedule", '6'),
    ANALYTICS("Analytics", '7'),
    SETTINGS("Settings", '8'),
    HELP("Help", '?'),
    ;

    companion object {
        fun parse(raw: String): TuiScreen? = entries.firstOrNull { it.name.equals(raw, true) }
    }
}

enum class TuiMode { NORMAL, SEARCH, COMMAND, FORM, DIALOG }

enum class TuiPane { SIDEBAR, MAIN, DETAIL }

data class Toast(
    val message: String,
    val severity: Severity = Severity.INFO,
    val expiresAtTick: Long = Long.MAX_VALUE,
)

data class TuiRow(
    val id: String,
    val cells: List<String>,
    val status: String = "",
    val detail: Map<String, String> = emptyMap(),
)

data class FormField(
    val name: String,
    val label: String,
    val value: String = "",
    val required: Boolean = false,
    val choices: List<String> = emptyList(),
    val error: String? = null,
)

data class DialogState(
    val title: String,
    val body: String,
    val confirmLabel: String = "Confirm",
    val cancelLabel: String = "Cancel",
    val destructive: Boolean = false,
    val actionId: String = "",
)

sealed class TuiAction {
    object None : TuiAction()

    object Quit : TuiAction()

    data class Navigate(
        val screen: TuiScreen,
    ) : TuiAction()

    data class OpenRow(
        val screen: TuiScreen,
        val rowId: String,
    ) : TuiAction()

    data class RunCommand(
        val argv: List<String>,
    ) : TuiAction()

    data class ConfirmDialog(
        val actionId: String,
    ) : TuiAction()

    object Refresh : TuiAction()

    data class SubmitForm(
        val screen: TuiScreen,
        val values: Map<String, String>,
    ) : TuiAction()
}

class TuiState(
    var accountSlug: String = "",
    val vimKeys: Boolean = false,
) {
    var screen: TuiScreen = TuiScreen.DASHBOARD
    var mode: TuiMode = TuiMode.NORMAL
    var pane: TuiPane = TuiPane.MAIN
    var width: Int = 100
    var height: Int = 30
    var tick: Long = 0
    var running: Boolean = true

    private val rowsByScreen = mutableMapOf<TuiScreen, List<TuiRow>>()
    private val selectionByScreen = mutableMapOf<TuiScreen, Int>()
    private val sortByScreen = mutableMapOf<TuiScreen, Pair<Int, Boolean>>()
    val search = LineEditor()
    val commandLine = LineEditor()
    var formFields: List<FormField> = emptyList()
    var formIndex: Int = 0
    val formEditor = LineEditor()
    var dialog: DialogState? = null
    val toasts = mutableListOf<Toast>()
    private val backStack = mutableListOf<TuiScreen>()
    private val forwardStack = mutableListOf<TuiScreen>()
    var statusMessage: String = ""
    var paletteIndex: Int = 0

    fun setRows(
        screen: TuiScreen,
        rows: List<TuiRow>,
    ) {
        rowsByScreen[screen] = rows
        val current = selectionByScreen[screen] ?: 0
        selectionByScreen[screen] = current.coerceIn(0, maxOf(0, rows.size - 1))
    }

    fun rows(screen: TuiScreen = this.screen): List<TuiRow> {
        val all = rowsByScreen[screen] ?: emptyList()
        val filtered =
            if (mode == TuiMode.SEARCH && search.text.isNotEmpty()) {
                all.filter { row ->
                    row.cells.any {
                        it.contains(search.text, true)
                    }
                }
            } else {
                all
            }
        val (column, descending) = sortByScreen[screen] ?: return filtered
        val sorted = filtered.sortedBy { it.cells.getOrElse(column) { "" }.lowercase() }
        return if (descending) sorted.reversed() else sorted
    }

    val selection: Int get() = selectionByScreen[screen] ?: 0
    val selectedRow: TuiRow? get() = rows().getOrNull(selection)

    fun toast(
        message: String,
        severity: Severity = Severity.INFO,
        ttlTicks: Long = 50,
    ) {
        toasts.add(Toast(message, severity, tick + ttlTicks))
    }

    fun advanceTick() {
        tick++
        toasts.removeAll { it.expiresAtTick <= tick }
    }

    fun resize(
        width: Int,
        height: Int,
    ) {
        this.width = width.coerceAtLeast(20)
        this.height = height.coerceAtLeast(5)
    }

    /** Layout breakpoints: sidebar collapses first, then the detail pane. */
    fun layout(): Layout {
        val sidebar =
            when {
                width >= 110 -> 22
                width >= 80 -> 18
                width >= 60 -> 14
                else -> 0
            }
        val detail =
            when {
                width >= 130 -> 36
                width >= 110 -> 30
                else -> 0
            }
        val main = maxOf(20, width - sidebar - detail)
        return Layout(sidebar, main, detail, height)
    }

    data class Layout(
        val sidebarWidth: Int,
        val mainWidth: Int,
        val detailWidth: Int,
        val height: Int,
    ) {
        val bodyHeight: Int get() = maxOf(1, height - 3) // header, status, footer
    }

    fun navigate(to: TuiScreen): TuiAction {
        if (to == screen) return TuiAction.None
        backStack.add(screen)
        forwardStack.clear()
        screen = to
        mode = TuiMode.NORMAL
        pane = TuiPane.MAIN
        return TuiAction.Navigate(to)
    }

    fun back(): TuiAction {
        val previous = backStack.removeLastOrNull() ?: return TuiAction.None
        forwardStack.add(screen)
        screen = previous
        return TuiAction.Navigate(previous)
    }

    fun forward(): TuiAction {
        val next = forwardStack.removeLastOrNull() ?: return TuiAction.None
        backStack.add(screen)
        screen = next
        return TuiAction.Navigate(next)
    }

    fun moveSelection(delta: Int) {
        val size = rows().size
        if (size == 0) return
        selectionByScreen[screen] =
            ((selection + delta) % size + size) % size
    }

    fun pageSelection(pages: Int) {
        val size = rows().size
        if (size == 0) return
        val page = maxOf(1, layout().bodyHeight - 2)
        selectionByScreen[screen] =
            (selection + pages * page).coerceIn(0, size - 1)
    }

    fun selectFirst() {
        selectionByScreen[screen] = 0
    }

    fun selectLast() {
        selectionByScreen[screen] = maxOf(0, rows().size - 1)
    }

    fun cycleSort(columnCount: Int) {
        val (column, descending) = sortByScreen[screen] ?: (-1 to false)
        sortByScreen[screen] =
            when {
                column < 0 -> 0 to false
                !descending -> column to true
                column + 1 < columnCount -> (column + 1) to false
                else -> -1 to false
            }
        selectFirst()
    }

    fun sortLabel(columns: List<String>): String {
        val (column, descending) = sortByScreen[screen] ?: return ""
        if (column < 0 || column >= columns.size) return ""
        return "sort: ${columns[column]} ${if (descending) "↓" else "↑"}"
    }

    fun openForm(fields: List<FormField>) {
        formFields = fields
        formIndex = 0
        mode = TuiMode.FORM
        formEditor.set(fields.firstOrNull()?.value ?: "")
    }

    fun openDialog(dialog: DialogState) {
        this.dialog = dialog
        mode = TuiMode.DIALOG
    }

    /** Command palette candidates: fuzzy over the whole command index. */
    fun paletteCandidates(index: List<Pair<String, String>>): List<Pair<String, String>> {
        val query = commandLine.text.trim()
        if (query.isEmpty()) return index.take(12)
        return index
            .mapNotNull { entry ->
                TextUtil.fuzzyScore(query, entry.first)?.let { entry to it }
            }.sortedByDescending { it.second }
            .take(12)
            .map { it.first }
    }

    fun handleKey(
        event: KeyEvent,
        commandIndex: List<Pair<String, String>> = emptyList(),
    ): TuiAction =
        when (mode) {
            TuiMode.DIALOG -> handleDialogKey(event)
            TuiMode.SEARCH -> handleSearchKey(event)
            TuiMode.COMMAND -> handleCommandKey(event, commandIndex)
            TuiMode.FORM -> handleFormKey(event)
            TuiMode.NORMAL -> handleNormalKey(event)
        }

    private fun handleDialogKey(event: KeyEvent): TuiAction {
        val current =
            dialog ?: run {
                mode = TuiMode.NORMAL
                return TuiAction.None
            }
        return when {
            event is KeyEvent.Special && event.key == Key.ENTER -> {
                dialog = null
                mode = TuiMode.NORMAL
                TuiAction.ConfirmDialog(current.actionId)
            }
            event is KeyEvent.CharKey && event.char.lowercaseChar() == 'y' -> {
                dialog = null
                mode = TuiMode.NORMAL
                TuiAction.ConfirmDialog(current.actionId)
            }
            event is KeyEvent.Special &&
                (event.key == Key.ESCAPE || event.key == Key.CTRL_C) -> {
                dialog = null
                mode = TuiMode.NORMAL
                TuiAction.None
            }
            event is KeyEvent.CharKey && event.char.lowercaseChar() == 'n' -> {
                dialog = null
                mode = TuiMode.NORMAL
                TuiAction.None
            }
            else -> TuiAction.None
        }
    }

    private fun handleSearchKey(event: KeyEvent): TuiAction =
        when {
            event is KeyEvent.Special && event.key == Key.ENTER -> {
                mode = TuiMode.NORMAL
                TuiAction.None
            }
            event is KeyEvent.Special &&
                (event.key == Key.ESCAPE || event.key == Key.CTRL_C) -> {
                search.clear()
                mode = TuiMode.NORMAL
                selectFirst()
                TuiAction.None
            }
            event is KeyEvent.Special && event.key == Key.DOWN -> {
                moveSelection(1)
                TuiAction.None
            }
            event is KeyEvent.Special && event.key == Key.UP -> {
                moveSelection(-1)
                TuiAction.None
            }
            else -> {
                search.handle(event)
                selectFirst()
                TuiAction.None
            }
        }

    private fun handleCommandKey(
        event: KeyEvent,
        index: List<Pair<String, String>>,
    ): TuiAction {
        val candidates = paletteCandidates(index)
        return when {
            event is KeyEvent.Special && event.key == Key.ESCAPE -> {
                commandLine.clear()
                mode = TuiMode.NORMAL
                TuiAction.None
            }
            event is KeyEvent.Special && event.key == Key.DOWN -> {
                paletteIndex =
                    minOf(
                        paletteIndex + 1,
                        maxOf(0, candidates.size - 1),
                    )
                ; TuiAction.None
            }
            event is KeyEvent.Special && event.key == Key.UP -> {
                paletteIndex = maxOf(0, paletteIndex - 1)
                TuiAction.None
            }
            event is KeyEvent.Special && event.key == Key.TAB -> {
                candidates.getOrNull(paletteIndex)?.let {
                    commandLine.set(it.first.removePrefix("vs ").trim() + " ")
                }
                TuiAction.None
            }
            event is KeyEvent.Special && event.key == Key.ENTER -> {
                val typed = commandLine.text.trim()
                val candidate = candidates.getOrNull(paletteIndex)?.first
                val candidatePath = candidate?.removePrefix("vs ")?.trim()
                val chosen =
                    when {
                        candidate == null -> typed
                        typed.isEmpty() -> candidate
                        candidatePath != null &&
                            (
                                typed == candidatePath ||
                                    typed.startsWith("$candidatePath ")
                            ) -> typed
                        else -> candidate
                    }
                commandLine.clear()
                mode = TuiMode.NORMAL
                paletteIndex = 0
                if (chosen.isNullOrBlank()) {
                    TuiAction.None
                } else {
                    TuiAction.RunCommand(
                        ShellLexer.argv(chosen.removePrefix("vs ").trim()),
                    )
                }
            }
            else -> {
                commandLine.handle(event)
                paletteIndex = 0
                TuiAction.None
            }
        }
    }

    private fun handleFormKey(event: KeyEvent): TuiAction {
        fun commitCurrent() {
            if (formIndex in formFields.indices) {
                formFields =
                    formFields.mapIndexed { idx, field ->
                        if (idx == formIndex) {
                            field.copy(
                                value = formEditor.text,
                                error =
                                    if (field.required && formEditor.text.isBlank()) {
                                        "required"
                                    } else {
                                        null
                                    },
                            )
                        } else {
                            field
                        }
                    }
            }
        }
        return when {
            event is KeyEvent.Special && event.key == Key.ESCAPE -> {
                mode = TuiMode.NORMAL
                TuiAction.None
            }
            event is KeyEvent.Special &&
                (event.key == Key.TAB || event.key == Key.DOWN) -> {
                commitCurrent()
                formIndex = minOf(formIndex + 1, maxOf(0, formFields.size - 1))
                formEditor.set(formFields.getOrNull(formIndex)?.value ?: "")
                TuiAction.None
            }
            event is KeyEvent.Special &&
                (event.key == Key.SHIFT_TAB || event.key == Key.UP) -> {
                commitCurrent()
                formIndex = maxOf(0, formIndex - 1)
                formEditor.set(formFields.getOrNull(formIndex)?.value ?: "")
                TuiAction.None
            }
            event is KeyEvent.Special && event.key == Key.ENTER -> {
                commitCurrent()
                if (formFields.any { it.error != null }) {
                    formIndex = formFields.indexOfFirst { it.error != null }
                    formEditor.set(formFields[formIndex].value)
                    TuiAction.None
                } else {
                    mode = TuiMode.NORMAL
                    TuiAction.SubmitForm(
                        screen,
                        formFields.associate { it.name to it.value },
                    )
                }
            }
            else -> {
                formEditor.handle(event)
                TuiAction.None
            }
        }
    }

    private fun handleNormalKey(event: KeyEvent): TuiAction {
        if (event is KeyEvent.Special) {
            return when (event.key) {
                Key.UP -> {
                    moveSelection(-1)
                    TuiAction.None
                }
                Key.DOWN -> {
                    moveSelection(1)
                    TuiAction.None
                }
                Key.PAGE_UP -> {
                    pageSelection(-1)
                    TuiAction.None
                }
                Key.PAGE_DOWN -> {
                    pageSelection(1)
                    TuiAction.None
                }
                Key.HOME -> {
                    selectFirst()
                    TuiAction.None
                }
                Key.END -> {
                    selectLast()
                    TuiAction.None
                }
                Key.TAB -> {
                    pane =
                        when (pane) {
                            TuiPane.SIDEBAR -> TuiPane.MAIN
                            TuiPane.MAIN ->
                                if (layout().detailWidth > 0) {
                                    TuiPane.DETAIL
                                } else {
                                    TuiPane.SIDEBAR
                                }
                            TuiPane.DETAIL -> TuiPane.SIDEBAR
                        }
                    TuiAction.None
                }
                Key.ENTER ->
                    selectedRow?.let {
                        TuiAction.OpenRow(screen, it.id)
                    } ?: TuiAction.None
                Key.CTRL_C -> {
                    running = false
                    TuiAction.Quit
                }
                Key.ESCAPE -> back()
                else -> TuiAction.None
            }
        }
        if (event !is KeyEvent.CharKey) return TuiAction.None
        val c = event.char
        // Screen shortcuts 1-8 and ? work in both key modes.
        TuiScreen.entries.firstOrNull { it.shortcut == c }?.let {
            return navigate(it)
        }
        return when (c) {
            'q' -> {
                running = false
                TuiAction.Quit
            }
            '/' -> {
                mode = TuiMode.SEARCH
                search.clear()
                TuiAction.None
            }
            ':' -> {
                mode = TuiMode.COMMAND
                commandLine.clear()
                paletteIndex = 0
                TuiAction.None
            }
            'r' -> TuiAction.Refresh
            's' -> {
                cycleSort(selectedRow?.cells?.size ?: 4)
                TuiAction.None
            }
            'j' ->
                if (vimKeys) {
                    moveSelection(1)
                    TuiAction.None
                } else {
                    TuiAction.None
                }
            'k' ->
                if (vimKeys) {
                    moveSelection(-1)
                    TuiAction.None
                } else {
                    TuiAction.None
                }
            'g' ->
                if (vimKeys) {
                    selectFirst()
                    TuiAction.None
                } else {
                    TuiAction.None
                }
            'G' ->
                if (vimKeys) {
                    selectLast()
                    TuiAction.None
                } else {
                    TuiAction.None
                }
            'h' -> if (vimKeys) back() else TuiAction.None
            'l' -> if (vimKeys) forward() else TuiAction.None
            else -> TuiAction.None
        }
    }

    /** Mouse click model: adapter reports cell coordinates, we map to intent. */
    fun handleClick(
        x: Int,
        y: Int,
    ): TuiAction {
        val layout = layout()
        if (y == 0 || y >= height - 1) return TuiAction.None
        if (layout.sidebarWidth > 0 && x < layout.sidebarWidth) {
            val index = y - 2 // header + sidebar title
            val target = TuiScreen.entries.getOrNull(index)
            return if (target != null) navigate(target) else TuiAction.None
        }
        val rowIndex = y - 3 // header + panel title + column header
        if (rowIndex in rows().indices) {
            val wasSelected = selection == rowIndex
            selectionByScreen[screen] = rowIndex
            pane = TuiPane.MAIN
            if (wasSelected) return TuiAction.OpenRow(screen, rows()[rowIndex].id)
        }
        return TuiAction.None
    }

    fun keyHelp(): List<Pair<String, String>> =
        listOf(
            "1-8 / ?" to "switch screen",
            "↑ ↓" to "move selection",
            "PgUp PgDn" to "page",
            "Enter" to "open",
            "/" to "search",
            ":" to "command palette",
            "s" to "cycle sort",
            "Tab" to "cycle pane",
            "r" to "refresh",
            "Esc" to "back",
            "q" to "quit",
        ) + if (vimKeys) listOf("j k g G h l" to "vim navigation") else emptyList()
}

/** Build TUI rows from service data; kept here so screens stay declarative. */
object TuiData {
    fun columns(screen: TuiScreen): List<String> =
        when (screen) {
            TuiScreen.DASHBOARD -> listOf("metric", "value")
            TuiScreen.PROJECTS -> listOf("slug", "name", "status", "tags")
            TuiScreen.VIDEOS -> listOf("slug", "title", "status", "preset", "duration")
            TuiScreen.RENDERS -> listOf("id", "video", "status", "progress", "priority")
            TuiScreen.PRESETS -> listOf("slug", "family", "name")
            TuiScreen.SCHEDULE -> listOf("date", "time", "platform", "video", "status")
            TuiScreen.ANALYTICS -> listOf("date", "platform", "views", "likes", "engagement")
            TuiScreen.SETTINGS -> listOf("key", "value", "source")
            TuiScreen.HELP -> listOf("key", "action")
        }

    fun populate(
        state: TuiState,
        service: FactoryService,
        accountRef: String,
        config: CliConfig? = null,
    ) {
        state.accountSlug = accountRef
        service.listProjects(accountRef).valueOrNull()?.let { projects ->
            state.setRows(
                TuiScreen.PROJECTS,
                projects.map { p ->
                    TuiRow(
                        p.id,
                        listOf(
                            p.slug,
                            p.name,
                            p.status.name.lowercase(),
                            p.tags.joinToString(","),
                        ),
                        p.status.name.lowercase(),
                        mapOf(
                            "description" to p.description,
                            "default preset" to (p.defaultPreset ?: "-"),
                            "created" to p.createdAtMs.toString(),
                        ),
                    )
                },
            )
        }
        service.listVideos(accountRef = accountRef).valueOrNull()?.let { videos ->
            state.setRows(
                TuiScreen.VIDEOS,
                videos.map { v ->
                    TuiRow(
                        v.id,
                        listOf(
                            v.slug,
                            v.title,
                            v.status.name.lowercase(),
                            v.preset ?: "-",
                            Validate.formatDurationMs(v.durationMs),
                        ),
                        v.status.name.lowercase(),
                        mapOf(
                            "resolution" to v.resolution.toString(),
                            "fps" to v.fps.toString(),
                            "version" to v.version.toString(),
                            "caption" to v.caption,
                        ),
                    )
                },
            )
        }
        service.listRenders(accountRef).valueOrNull()?.let { renders ->
            state.setRows(
                TuiScreen.RENDERS,
                renders.map { r ->
                    TuiRow(
                        r.id,
                        listOf(
                            r.id,
                            r.videoId,
                            r.status.name.lowercase(),
                            Progress.bar(r.fraction, 12),
                            r.priority.name.lowercase(),
                        ),
                        r.status.name.lowercase(),
                        mapOf(
                            "frames" to "${r.progressFrames}/${r.totalFrames}",
                            "attempt" to r.attempt.toString(),
                            "workers" to r.workers.toString(),
                        ),
                    )
                },
            )
        }
        service.listPresets().valueOrNull()?.let { presets ->
            state.setRows(
                TuiScreen.PRESETS,
                presets.map { p ->
                    TuiRow(
                        p.id,
                        listOf(p.slug, p.family, p.name),
                        if (p.builtin) "builtin" else "custom",
                        mapOf(
                            "description" to p.description,
                            "duration" to Validate.formatDurationMs(p.durationMs),
                        ),
                    )
                },
            )
        }
        service.listSchedule(accountRef).valueOrNull()?.let { entries ->
            state.setRows(
                TuiScreen.SCHEDULE,
                entries.map { e ->
                    TuiRow(
                        e.id,
                        listOf(
                            e.date,
                            Validate.formatTimeOfDay(e.timeMinutes),
                            e.platform,
                            e.videoId,
                            e.status.name.lowercase(),
                        ),
                        e.status.name.lowercase(),
                        mapOf("caption" to e.caption),
                    )
                },
            )
        }
        service.listMetrics(accountRef).valueOrNull()?.let { points ->
            state.setRows(
                TuiScreen.ANALYTICS,
                points.map { m ->
                    TuiRow(
                        m.videoId + m.date,
                        listOf(
                            m.date,
                            m.platform,
                            m.views.toString(),
                            m.likes.toString(),
                            "%.1f%%".format(m.engagementRate * 100),
                        ),
                        "",
                        mapOf("interactions" to m.interactions.toString()),
                    )
                },
            )
        }
        val quota = service.quota(accountRef).valueOrNull()
        val dashboard = mutableListOf<TuiRow>()
        quota?.let { q ->
            for ((label, fraction, text) in q.rows()) {
                dashboard.add(
                    TuiRow(
                        label,
                        listOf(label, Progress.bar(fraction, 16) + " " + text),
                    ),
                )
            }
        }
        val renders = service.listRenders(accountRef).valueOrNull() ?: emptyList()
        dashboard.add(
            TuiRow(
                "queue",
                listOf(
                    "renders queued",
                    renders.count { it.status == RenderStatus.QUEUED }.toString(),
                ),
            ),
        )
        dashboard.add(
            TuiRow(
                "running",
                listOf(
                    "renders running",
                    renders.count { it.status == RenderStatus.RUNNING }.toString(),
                ),
            ),
        )
        dashboard.add(
            TuiRow(
                "failed",
                listOf(
                    "renders failed",
                    renders.count { it.status == RenderStatus.FAILED }.toString(),
                ),
            ),
        )
        state.setRows(TuiScreen.DASHBOARD, dashboard)
        if (config != null) {
            state.setRows(
                TuiScreen.SETTINGS,
                config.entries().map { e ->
                    TuiRow(
                        e.key,
                        listOf(
                            e.key,
                            if (CliConfig.isSecretKey(e.key)) "***" else e.value,
                            e.source.name.lowercase(),
                        ),
                    )
                },
            )
        }
        state.setRows(
            TuiScreen.HELP,
            state.keyHelp().map { (key, action) ->
                TuiRow(key, listOf(key, action))
            },
        )
    }
}
