package com.rotalex.videostudio.core.engine.web

import kotlin.math.max
import kotlin.math.min

/** Editor UI state (#91): selection, viewport, panels, undo, clipboard, save state.
 *  A reducer-style model: [EditorState.reduce] takes an [EditorAction] and returns
 *  the next state plus effects for the shell (autosave, announce, render preview). */

data class Selection(
    val clipIds: Set<String> = emptySet(),
    val trackId: String? = null,
    val markerId: String? = null,
    val anchorClipId: String? = null,
) {
    val isEmpty get() = clipIds.isEmpty() && markerId == null

    fun single(): String? = clipIds.singleOrNull()
}

data class Viewport(
    val pxPerFrame: Double = 2.0,
    val scrollFrame: Long = 0,
    val widthPx: Int = 1200,
    val trackScrollPx: Int = 0,
) {
    val visibleFrames: Long get() = (widthPx / pxPerFrame).toLong().coerceAtLeast(1)
    val endFrame: Long get() = scrollFrame + visibleFrames

    fun frameToPx(frame: Long): Double = (frame - scrollFrame) * pxPerFrame

    fun pxToFrame(px: Double): Long = scrollFrame + (px / pxPerFrame).toLong()

    fun zoom(
        factor: Double,
        anchorFrame: Long,
        minPx: Double = 0.02,
        maxPx: Double = 40.0,
    ): Viewport {
        val newPx = (pxPerFrame * factor).coerceIn(minPx, maxPx)
        // Keep the anchor frame at the same pixel.
        val anchorPx = frameToPx(anchorFrame)
        val newScroll = anchorFrame - (anchorPx / newPx).toLong()
        return copy(pxPerFrame = newPx, scrollFrame = max(0, newScroll))
    }

    fun zoomToFit(
        durationFrames: Long,
        paddingPx: Int = 48,
    ): Viewport {
        if (durationFrames <= 0) return copy(pxPerFrame = 2.0, scrollFrame = 0)
        val px = ((widthPx - paddingPx).coerceAtLeast(100)).toDouble() / durationFrames
        return copy(pxPerFrame = px.coerceIn(0.02, 40.0), scrollFrame = 0)
    }

    fun ensureVisible(
        frame: Long,
        marginFrames: Long = 30,
    ): Viewport =
        when {
            frame < scrollFrame + marginFrames ->
                copy(scrollFrame = max(0, frame - marginFrames))
            frame > endFrame - marginFrames ->
                copy(scrollFrame = max(0, frame - visibleFrames + marginFrames))
            else -> this
        }

    fun followPlayhead(
        frame: Long,
        playing: Boolean,
    ): Viewport {
        if (!playing) return this
        // Page-flip follow: jump only when the playhead leaves the view.
        return if (frame >= endFrame || frame < scrollFrame) {
            copy(scrollFrame = max(0, frame - visibleFrames / 10))
        } else {
            this
        }
    }
}

enum class PanelId { ASSETS, INSPECTOR, EFFECTS, TEXT, AUDIO, CAPTIONS, RENDER, HISTORY, COMMENTS }

enum class DockSide { LEFT, RIGHT, BOTTOM, FLOATING }

data class PanelState(
    val id: PanelId,
    val side: DockSide,
    val sizePx: Int,
    val visible: Boolean = true,
    val collapsed: Boolean = false,
    val tabGroup: String? = null,
    val order: Int = 0,
)

data class LayoutState(
    val panels: List<PanelState> = defaultPanels(),
    val timelineHeightPx: Int = 320,
    val previewRatio: Double = 0.55,
    val focusMode: Boolean = false,
) {
    fun panel(id: PanelId) = panels.firstOrNull { it.id == id }

    fun toggle(id: PanelId): LayoutState =
        copy(
            panels =
                panels.map {
                    if (it.id == id) it.copy(visible = !it.visible) else it
                },
        )

    fun resize(
        id: PanelId,
        sizePx: Int,
    ): LayoutState =
        copy(
            panels =
                panels.map {
                    if (it.id == id) it.copy(sizePx = sizePx.coerceIn(180, 720)) else it
                },
        )

    fun move(
        id: PanelId,
        side: DockSide,
    ): LayoutState =
        copy(
            panels =
                panels.map {
                    if (it.id == id) it.copy(side = side, visible = true) else it
                },
        )

    fun visibleOn(side: DockSide) =
        panels
            .filter { it.visible && it.side == side && !focusMode }
            .sortedBy { it.order }

    fun toJson() =
        jsonObj {
            "timelineHeightPx" to timelineHeightPx
            "previewRatio" to previewRatio
            "focusMode" to focusMode
            "panels" to
                jsonArr(
                    panels.map { p ->
                        jsonObj {
                            "id" to p.id.name.lowercase()
                            "side" to p.side.name.lowercase()
                            "sizePx" to p.sizePx
                            "visible" to p.visible
                            "collapsed" to p.collapsed
                            putIf("tabGroup", p.tabGroup?.let { JsonString(it) })
                            "order" to p.order
                        }
                    },
                )
        }

    companion object {
        fun defaultPanels() =
            listOf(
                PanelState(PanelId.ASSETS, DockSide.LEFT, 300, order = 0),
                PanelState(PanelId.EFFECTS, DockSide.LEFT, 300, visible = false, order = 1),
                PanelState(PanelId.TEXT, DockSide.LEFT, 300, visible = false, order = 2),
                PanelState(PanelId.AUDIO, DockSide.LEFT, 300, visible = false, order = 3),
                PanelState(PanelId.INSPECTOR, DockSide.RIGHT, 320, order = 0),
                PanelState(PanelId.CAPTIONS, DockSide.RIGHT, 320, visible = false, order = 1),
                PanelState(PanelId.RENDER, DockSide.RIGHT, 320, visible = false, order = 2),
                PanelState(PanelId.HISTORY, DockSide.BOTTOM, 220, visible = false, order = 0),
                PanelState(PanelId.COMMENTS, DockSide.RIGHT, 320, visible = false, order = 3),
            )

        fun fromJson(o: JsonObject): LayoutState {
            val panels =
                (o.arr("panels")?.items ?: emptyList()).mapNotNull { item ->
                    val p = item.asObject() ?: return@mapNotNull null
                    val id =
                        PanelId.entries.firstOrNull { it.name.equals(p.string("id"), true) }
                            ?: return@mapNotNull null
                    PanelState(
                        id,
                        DockSide.entries.firstOrNull { it.name.equals(p.string("side"), true) }
                            ?: DockSide.LEFT,
                        p.int("sizePx") ?: 300,
                        p.bool("visible") ?: true,
                        p.bool("collapsed") ?: false,
                        p.string("tabGroup"),
                        p.int("order") ?: 0,
                    )
                }
            val merged = defaultPanels().map { d -> panels.firstOrNull { it.id == d.id } ?: d }
            return LayoutState(
                merged,
                o.int("timelineHeightPx") ?: 320,
                o.double("previewRatio") ?: 0.55,
                o.bool("focusMode") ?: false,
            )
        }

        val PRESETS: Map<String, LayoutState> =
            mapOf(
                "edit" to LayoutState(),
                "captions" to
                    LayoutState(
                        defaultPanels().map {
                            it.copy(visible = it.id in setOf(PanelId.CAPTIONS, PanelId.INSPECTOR))
                        },
                    ),
                "audio" to
                    LayoutState(
                        defaultPanels().map {
                            it.copy(visible = it.id in setOf(PanelId.AUDIO, PanelId.INSPECTOR))
                        },
                        timelineHeightPx = 420,
                    ),
                "focus" to LayoutState(focusMode = true),
                "render" to
                    LayoutState(
                        defaultPanels().map {
                            it.copy(visible = it.id in setOf(PanelId.RENDER, PanelId.HISTORY))
                        },
                    ),
            )
    }
}

data class HistoryEntry(
    val label: String,
    val document: TimelineDocument,
    val atMs: Long,
    val coalesceKey: String? = null,
)

class UndoStack(
    val capacity: Int = 200,
) {
    private val undo = ArrayDeque<HistoryEntry>()
    private val redo = ArrayDeque<HistoryEntry>()

    fun push(entry: HistoryEntry) {
        val top = undo.lastOrNull()
        if (entry.coalesceKey != null &&
            top?.coalesceKey == entry.coalesceKey &&
            entry.atMs - top.atMs < 800
        ) {
            undo.removeLast()
        }
        undo.addLast(entry)
        while (undo.size > capacity) undo.removeFirst()
        redo.clear()
    }

    fun undo(
        current: TimelineDocument,
        nowMs: Long,
    ): TimelineDocument? {
        val entry = undo.removeLastOrNull() ?: return null
        redo.addLast(HistoryEntry(entry.label, current, nowMs))
        return entry.document
    }

    fun redo(
        current: TimelineDocument,
        nowMs: Long,
    ): TimelineDocument? {
        val entry = redo.removeLastOrNull() ?: return null
        undo.addLast(HistoryEntry(entry.label, current, nowMs))
        return entry.document
    }

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun undoLabel(): String? = undo.lastOrNull()?.label

    fun redoLabel(): String? = redo.lastOrNull()?.label

    fun labels(): List<String> = undo.map { it.label }

    fun clear() {
        undo.clear()
        redo.clear()
    }

    val depth get() = undo.size
}

data class Clipboard(
    val clips: List<Clip>,
    val copiedAtMs: Long,
    val originFrame: Long,
) {
    val spanFrames: Long get() =
        if (clips.isEmpty()) 0 else clips.maxOf { it.endFrame } - clips.minOf { it.startFrame }

    fun pasteAt(
        frame: Long,
        idFor: (Clip) -> String,
    ): List<Clip> {
        val base = clips.minOfOrNull { it.startFrame } ?: 0
        return clips.map {
            it.copy(
                id = idFor(it),
                startFrame = frame + (it.startFrame - base),
                groupId = null,
            )
        }
    }
}

enum class SaveState { SAVED, DIRTY, SAVING, ERROR, CONFLICT }

enum class Tool { SELECT, BLADE, HAND, TEXT, ZOOM, SLIP, RIPPLE }

sealed interface EditorEffect {
    data object Autosave : EditorEffect

    data class Announce(
        val message: String,
    ) : EditorEffect

    data class PreviewSeek(
        val frame: Long,
    ) : EditorEffect

    data object RequestRender : EditorEffect

    data class PersistLayout(
        val layout: LayoutState,
    ) : EditorEffect
}

sealed interface EditorAction {
    data class ApplyEdit(
        val label: String,
        val result: EditResult,
        val coalesceKey: String? = null,
    ) : EditorAction

    data class Select(
        val clipIds: Set<String>,
        val additive: Boolean = false,
    ) : EditorAction

    data class SelectRange(
        val fromFrame: Long,
        val toFrame: Long,
        val trackIds: Set<String>? = null,
    ) : EditorAction

    data object SelectAll : EditorAction

    data object ClearSelection : EditorAction

    data class SetPlayhead(
        val frame: Long,
    ) : EditorAction

    data class NudgePlayhead(
        val deltaFrames: Long,
    ) : EditorAction

    data class SetTool(
        val tool: Tool,
    ) : EditorAction

    data class Zoom(
        val factor: Double,
    ) : EditorAction

    data object ZoomFit : EditorAction

    data class Scroll(
        val deltaFrames: Long,
    ) : EditorAction

    data class TogglePanel(
        val panel: PanelId,
    ) : EditorAction

    data class ResizePanel(
        val panel: PanelId,
        val sizePx: Int,
    ) : EditorAction

    data class ApplyLayoutPreset(
        val name: String,
    ) : EditorAction

    data object Undo : EditorAction

    data object Redo : EditorAction

    data object Copy : EditorAction

    data object Cut : EditorAction

    data object Paste : EditorAction

    data object DeleteSelection : EditorAction

    data object RippleDeleteSelection : EditorAction

    data object DuplicateSelection : EditorAction

    data class SetInOut(
        val inFrame: Long?,
        val outFrame: Long?,
    ) : EditorAction

    data class AddMarker(
        val marker: Marker,
    ) : EditorAction

    data class RemoveMarker(
        val markerId: String,
    ) : EditorAction

    data class SaveStateChanged(
        val state: SaveState,
        val version: Long? = null,
    ) : EditorAction

    data class DocumentReplaced(
        val document: TimelineDocument,
        val version: Long,
    ) : EditorAction
}

data class EditorState(
    val document: TimelineDocument,
    val selection: Selection = Selection(),
    val playheadFrame: Long = 0,
    val viewport: Viewport = Viewport(),
    val layout: LayoutState = LayoutState(),
    val tool: Tool = Tool.SELECT,
    val saveState: SaveState = SaveState.SAVED,
    val documentVersion: Long = 1,
    val clipboard: Clipboard? = null,
    val snapEnabled: Boolean = true,
    val snapThresholdPx: Int = 10,
    val lastError: String? = null,
) {
    val snapThresholdFrames: Long get() =
        if (!snapEnabled) 0 else max(1, (snapThresholdPx / viewport.pxPerFrame).toLong())
    val selectedClips: List<Clip> get() = document.clips.filter { it.id in selection.clipIds }

    fun reduce(
        action: EditorAction,
        undo: UndoStack,
        nowMs: Long,
        idFor: (Clip) -> String = { it.id + "_copy" },
    ): Pair<EditorState, List<EditorEffect>> {
        return when (action) {
            is EditorAction.ApplyEdit -> {
                if (!action.result.applied) {
                    copy(lastError = action.result.reason) to
                        listOf(EditorEffect.Announce(action.result.reason ?: "edit rejected"))
                } else {
                    undo.push(HistoryEntry(action.label, document, nowMs, action.coalesceKey))
                    val validSelection =
                        selection.copy(
                            clipIds =
                                selection.clipIds
                                    .filter {
                                        action.result.document.clip(it) != null
                                    }.toSet(),
                        )
                    copy(
                        document = action.result.document,
                        selection = validSelection,
                        saveState = SaveState.DIRTY,
                        lastError = null,
                    ) to
                        listOf(EditorEffect.Autosave)
                }
            }
            is EditorAction.Select -> {
                val ids =
                    if (action.additive) {
                        val toggled = selection.clipIds.toMutableSet()
                        action.clipIds.forEach { if (!toggled.add(it)) toggled.remove(it) }
                        toggled
                    } else {
                        action.clipIds
                    }
                copy(selection = Selection(ids, anchorClipId = ids.lastOrNull())) to emptyList()
            }
            is EditorAction.SelectRange -> {
                val from = min(action.fromFrame, action.toFrame)
                val to = max(action.fromFrame, action.toFrame)
                val ids =
                    document.clips
                        .filter { clip ->
                            clip.startFrame < to &&
                                clip.endFrame > from &&
                                (action.trackIds == null || clip.trackId in action.trackIds)
                        }.map { it.id }
                        .toSet()
                copy(selection = Selection(ids)) to emptyList()
            }
            EditorAction.SelectAll ->
                copy(
                    selection =
                        Selection(document.clips.map { it.id }.toSet()),
                ) to emptyList()
            EditorAction.ClearSelection -> copy(selection = Selection()) to emptyList()
            is EditorAction.SetPlayhead -> {
                val frame = action.frame.coerceIn(0, max(0, document.durationFrames))
                copy(
                    playheadFrame = frame,
                    viewport = viewport.ensureVisible(frame),
                ) to
                    listOf(EditorEffect.PreviewSeek(frame))
            }
            is EditorAction.NudgePlayhead ->
                reduce(
                    EditorAction.SetPlayhead(playheadFrame + action.deltaFrames),
                    undo,
                    nowMs,
                    idFor,
                )
            is EditorAction.SetTool -> copy(tool = action.tool) to emptyList()
            is EditorAction.Zoom ->
                copy(
                    viewport =
                        viewport.zoom(action.factor, playheadFrame),
                ) to emptyList()
            EditorAction.ZoomFit ->
                copy(
                    viewport =
                        viewport.zoomToFit(document.durationFrames),
                ) to emptyList()
            is EditorAction.Scroll ->
                copy(
                    viewport =
                        viewport.copy(
                            scrollFrame = max(0, viewport.scrollFrame + action.deltaFrames),
                        ),
                ) to emptyList()
            is EditorAction.TogglePanel -> {
                val layout = layout.toggle(action.panel)
                copy(layout = layout) to listOf(EditorEffect.PersistLayout(layout))
            }
            is EditorAction.ResizePanel -> {
                val layout = layout.resize(action.panel, action.sizePx)
                copy(layout = layout) to listOf(EditorEffect.PersistLayout(layout))
            }
            is EditorAction.ApplyLayoutPreset -> {
                val preset =
                    LayoutState.PRESETS[action.name]
                        ?: return copy(lastError = "unknown layout preset") to emptyList()
                copy(layout = preset) to listOf(EditorEffect.PersistLayout(preset))
            }
            EditorAction.Undo -> {
                val doc =
                    undo.undo(document, nowMs)
                        ?: return copy(lastError = "nothing to undo") to emptyList()
                copy(
                    document = doc,
                    saveState = SaveState.DIRTY,
                    selection = Selection(selection.clipIds.filter { doc.clip(it) != null }.toSet()),
                ) to
                    listOf(EditorEffect.Autosave, EditorEffect.Announce("undo"))
            }
            EditorAction.Redo -> {
                val doc =
                    undo.redo(document, nowMs)
                        ?: return copy(lastError = "nothing to redo") to emptyList()
                copy(document = doc, saveState = SaveState.DIRTY) to
                    listOf(EditorEffect.Autosave, EditorEffect.Announce("redo"))
            }
            EditorAction.Copy -> {
                if (selectedClips.isEmpty()) {
                    this to emptyList()
                } else {
                    copy(clipboard = Clipboard(selectedClips, nowMs, playheadFrame)) to
                        listOf(EditorEffect.Announce("copied ${selectedClips.size} clips"))
                }
            }
            EditorAction.Cut -> {
                val copied = reduce(EditorAction.Copy, undo, nowMs, idFor).first
                val removed = TimelineOps.removeClips(document, selection.clipIds)
                copied.reduce(EditorAction.ApplyEdit("cut", removed), undo, nowMs, idFor)
            }
            EditorAction.Paste -> {
                val clip = clipboard ?: return copy(lastError = "clipboard empty") to emptyList()
                var result = document
                val pastedIds = mutableListOf<String>()
                for (pasted in clip.pasteAt(playheadFrame, idFor)) {
                    val added = TimelineOps.addClip(result, pasted)
                    if (!added.applied) {
                        return copy(lastError = added.reason) to
                            listOf(EditorEffect.Announce(added.reason ?: "paste rejected"))
                    }
                    result = added.document
                    pastedIds += pasted.id
                }
                undo.push(HistoryEntry("paste", document, nowMs))
                copy(
                    document = result,
                    selection = Selection(pastedIds.toSet()),
                    saveState = SaveState.DIRTY,
                ) to listOf(EditorEffect.Autosave)
            }
            EditorAction.DeleteSelection ->
                reduce(
                    EditorAction.ApplyEdit(
                        "delete",
                        TimelineOps.removeClips(document, selection.clipIds),
                    ),
                    undo,
                    nowMs,
                    idFor,
                )
            EditorAction.RippleDeleteSelection ->
                reduce(
                    EditorAction.ApplyEdit(
                        "ripple delete",
                        TimelineOps.removeClips(document, selection.clipIds, ripple = true),
                    ),
                    undo,
                    nowMs,
                    idFor,
                )
            EditorAction.DuplicateSelection -> {
                val offset =
                    selectedClips.maxOfOrNull { it.endFrame }?.let {
                        it - (selectedClips.minOfOrNull { c -> c.startFrame } ?: 0)
                    } ?: 0
                reduce(
                    EditorAction.ApplyEdit(
                        "duplicate",
                        TimelineOps.duplicateClips(document, selection.clipIds, offset, idFor),
                    ),
                    undo,
                    nowMs,
                    idFor,
                )
            }
            is EditorAction.SetInOut -> {
                if (action.inFrame != null &&
                    action.outFrame != null &&
                    action.inFrame >= action.outFrame
                ) {
                    copy(lastError = "in point must be before out point") to emptyList()
                } else {
                    copy(
                        document =
                            document.copy(
                                inFrame = action.inFrame,
                                outFrame = action.outFrame,
                            ),
                        saveState = SaveState.DIRTY,
                    ) to
                        listOf(EditorEffect.Autosave)
                }
            }
            is EditorAction.AddMarker ->
                copy(
                    document =
                        document.copy(
                            markers = (document.markers + action.marker).sortedBy { it.frame },
                        ),
                    saveState = SaveState.DIRTY,
                ) to listOf(EditorEffect.Autosave)
            is EditorAction.RemoveMarker ->
                copy(
                    document =
                        document.copy(
                            markers = document.markers.filter { it.id != action.markerId },
                        ),
                    saveState = SaveState.DIRTY,
                ) to listOf(EditorEffect.Autosave)
            is EditorAction.SaveStateChanged ->
                copy(
                    saveState = action.state,
                    documentVersion = action.version ?: documentVersion,
                ) to emptyList()
            is EditorAction.DocumentReplaced ->
                copy(
                    document = action.document,
                    documentVersion = action.version,
                    saveState = SaveState.SAVED,
                    selection = Selection(),
                ) to emptyList()
        }
    }

    fun nextMarkerFrame(after: Long = playheadFrame): Long? =
        document.markers
            .map { it.frame }
            .filter { it > after }
            .minOrNull()

    fun previousMarkerFrame(before: Long = playheadFrame): Long? =
        document.markers
            .map { it.frame }
            .filter { it < before }
            .maxOrNull()

    fun nextEditFrame(after: Long = playheadFrame): Long? =
        document.clips
            .flatMap { listOf(it.startFrame, it.endFrame) }
            .filter { it > after }
            .minOrNull()

    fun previousEditFrame(before: Long = playheadFrame): Long? =
        document.clips
            .flatMap { listOf(it.startFrame, it.endFrame) }
            .filter { it < before }
            .maxOrNull()
}
