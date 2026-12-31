package com.rotalex.videostudio.core.engine.web

/** Command layer (#91): shortcut ids from [ShortcutCatalog] resolve to
 *  commands; commands check enablement against editor state and produce
 *  reducer actions/effects. Playback transport itself lives in the preview
 *  model; transport commands emit [EditorEffect.PreviewSeek]/announcements
 *  for the shell to apply to its player. */
data class CommandResult(
    val state: EditorState,
    val effects: List<EditorEffect>,
    val handled: Boolean,
    val message: String? = null,
)

object EditorCommands {
    val SELECTION_COMMANDS =
        setOf(
            "edit.cut",
            "edit.copy",
            "edit.delete",
            "edit.rippleDelete",
            "edit.duplicate",
            "edit.split",
            "edit.group",
            "edit.ungroup",
            "edit.lock",
            "edit.nudge.left",
            "edit.nudge.right",
            "edit.nudge.left10",
            "edit.nudge.right10",
            "edit.trim.start.left",
            "edit.trim.start.right",
            "edit.trim.end.left",
            "edit.trim.end.right",
            "audio.volume.up",
            "audio.volume.down",
            "audio.muteClip",
            "keyframe.add",
        )

    fun isEnabled(
        commandId: String,
        state: EditorState,
        undo: UndoStack,
    ): Boolean =
        when {
            commandId in SELECTION_COMMANDS -> state.selection.clipIds.isNotEmpty()
            commandId == "edit.undo" -> undo.canUndo
            commandId == "edit.redo" || commandId == "edit.redo.alt" -> undo.canRedo
            commandId == "edit.paste" -> state.clipboard != null
            commandId == "file.save" -> state.saveState != SaveState.SAVED
            else -> true
        }

    fun disabledReason(
        commandId: String,
        state: EditorState,
        undo: UndoStack,
        locale: String = "es",
    ): String? {
        if (isEnabled(commandId, state, undo)) return null
        val es = locale.startsWith("es")
        return when {
            commandId in SELECTION_COMMANDS ->
                if (es) "Seleccioná un clip primero" else "Select a clip first"
            commandId == "edit.paste" ->
                if (es) "El portapapeles está vacío" else "Clipboard is empty"
            commandId == "edit.undo" ->
                if (es) "Nada para deshacer" else "Nothing to undo"
            commandId.startsWith("edit.redo") ->
                if (es) "Nada para rehacer" else "Nothing to redo"
            commandId == "file.save" ->
                if (es) "No hay cambios sin guardar" else "No unsaved changes"
            else -> null
        }
    }

    /** Executes a command id. `nowMs`/`newId` injected for determinism. */
    fun execute(
        commandId: String,
        state: EditorState,
        undo: UndoStack,
        nowMs: Long,
        newId: () -> String,
    ): CommandResult {
        if (!isEnabled(commandId, state, undo)) {
            return CommandResult(
                state,
                emptyList(),
                handled = false,
                message = disabledReason(commandId, state, undo),
            )
        }

        fun reduce(action: EditorAction): CommandResult {
            val (next, effects) = state.reduce(action, undo, nowMs) { newId() }
            return CommandResult(next, effects, handled = true)
        }

        fun edit(
            label: String,
            result: EditResult,
        ): CommandResult = reduce(EditorAction.ApplyEdit(label, result))

        fun announce(message: String): CommandResult =
            CommandResult(
                state,
                listOf(EditorEffect.Announce(message)),
                handled = true,
            )
        val doc = state.document
        val selected = state.selection.clipIds
        return when (commandId) {
            "play.frame.forward" -> reduce(EditorAction.NudgePlayhead(1))
            "play.frame.back" -> reduce(EditorAction.NudgePlayhead(-1))
            "play.second.forward" -> reduce(EditorAction.NudgePlayhead(doc.fps.toLong()))
            "play.second.back" -> reduce(EditorAction.NudgePlayhead(-doc.fps.toLong()))
            "play.start" -> reduce(EditorAction.SetPlayhead(0))
            "play.end" -> reduce(EditorAction.SetPlayhead(doc.durationFrames))
            "play.in" -> reduce(EditorAction.SetInOut(state.playheadFrame, doc.outFrame))
            "play.out" -> reduce(EditorAction.SetInOut(doc.inFrame, state.playheadFrame))
            "play.clearInOut" -> reduce(EditorAction.SetInOut(null, null))
            "play.marker.next" -> {
                val next =
                    doc.markers
                        .filter { it.frame > state.playheadFrame }
                        .minByOrNull { it.frame }
                if (next == null) {
                    announce("no next marker")
                } else {
                    reduce(EditorAction.SetPlayhead(next.frame))
                }
            }
            "play.marker.prev" -> {
                val prev =
                    doc.markers
                        .filter { it.frame < state.playheadFrame }
                        .maxByOrNull { it.frame }
                if (prev == null) {
                    announce("no previous marker")
                } else {
                    reduce(EditorAction.SetPlayhead(prev.frame))
                }
            }
            "play.edit.next" -> {
                val next =
                    doc.clips
                        .map { it.startFrame }
                        .filter { it > state.playheadFrame }
                        .minOrNull()
                if (next == null) {
                    announce("no next edit")
                } else {
                    reduce(EditorAction.SetPlayhead(next))
                }
            }
            "play.edit.prev" -> {
                val prev =
                    doc.clips
                        .map { it.startFrame }
                        .filter { it < state.playheadFrame }
                        .maxOrNull()
                if (prev == null) {
                    announce("no previous edit")
                } else {
                    reduce(EditorAction.SetPlayhead(prev))
                }
            }
            "play.toggle", "play.reverse", "play.stop", "play.forward", "play.loop" ->
                announce(commandId) // shell applies to its player model
            "edit.undo" -> reduce(EditorAction.Undo)
            "edit.redo", "edit.redo.alt" -> reduce(EditorAction.Redo)
            "edit.cut" -> reduce(EditorAction.Cut)
            "edit.copy" -> reduce(EditorAction.Copy)
            "edit.paste" -> reduce(EditorAction.Paste)
            "edit.delete" -> reduce(EditorAction.DeleteSelection)
            "edit.rippleDelete" -> reduce(EditorAction.RippleDeleteSelection)
            "edit.duplicate" -> reduce(EditorAction.DuplicateSelection)
            "edit.selectAll" -> reduce(EditorAction.SelectAll)
            "edit.deselect" -> reduce(EditorAction.ClearSelection)
            "edit.split", "edit.splitAll" -> {
                val targets =
                    if (commandId == "edit.splitAll") {
                        doc.clips.map { it.id }.toSet()
                    } else {
                        selected
                    }
                var current = doc
                var applied = false
                for (clipId in targets) {
                    val clip = current.clip(clipId) ?: continue
                    if (state.playheadFrame in clip.startFrame + 1 until clip.endFrame) {
                        val result =
                            TimelineOps.splitClip(
                                current,
                                clipId,
                                state.playheadFrame,
                                newId(),
                            )
                        if (result.applied) {
                            current = result.document
                            applied = true
                        }
                    }
                }
                edit(
                    "Split at playhead",
                    if (applied) {
                        EditResult.ok(current)
                    } else {
                        EditResult.reject(doc, "playhead is not inside a clip")
                    },
                )
            }
            "edit.group" ->
                edit(
                    "Group clips",
                    TimelineOps.groupClips(doc, selected, newId()),
                )
            "edit.ungroup" ->
                edit(
                    "Ungroup clips",
                    EditResult.ok(
                        doc.copy(
                            clips =
                                doc.clips.map {
                                    if (it.id in selected) it.copy(groupId = null) else it
                                },
                        ),
                    ),
                )
            "edit.lock" ->
                edit(
                    "Toggle lock",
                    EditResult.ok(
                        doc.copy(
                            clips =
                                doc.clips.map {
                                    if (it.id in selected) it.copy(locked = !it.locked) else it
                                },
                        ),
                    ),
                )
            "edit.nudge.left" -> nudge(state, undo, nowMs, -1)
            "edit.nudge.right" -> nudge(state, undo, nowMs, 1)
            "edit.nudge.left10" -> nudge(state, undo, nowMs, -10)
            "edit.nudge.right10" -> nudge(state, undo, nowMs, 10)
            "edit.trim.start.left" -> trim(state, undo, nowMs, TimelineOps.Edge.START, -1)
            "edit.trim.start.right" -> trim(state, undo, nowMs, TimelineOps.Edge.START, 1)
            "edit.trim.end.left" -> trim(state, undo, nowMs, TimelineOps.Edge.END, -1)
            "edit.trim.end.right" -> trim(state, undo, nowMs, TimelineOps.Edge.END, 1)
            "edit.marker.add" ->
                reduce(
                    EditorAction.AddMarker(
                        Marker(newId(), state.playheadFrame, "Marcador"),
                    ),
                )
            "edit.marker.delete" -> {
                val marker =
                    doc.markers.minByOrNull {
                        kotlin.math.abs(it.frame - state.playheadFrame)
                    }
                if (marker == null) {
                    announce("no markers")
                } else {
                    reduce(EditorAction.RemoveMarker(marker.id))
                }
            }
            "tool.select" -> reduce(EditorAction.SetTool(Tool.SELECT))
            "tool.blade" -> reduce(EditorAction.SetTool(Tool.BLADE))
            "tool.hand" -> reduce(EditorAction.SetTool(Tool.HAND))
            "tool.text" -> reduce(EditorAction.SetTool(Tool.TEXT))
            "tool.zoom" -> reduce(EditorAction.SetTool(Tool.ZOOM))
            "tool.slip" -> reduce(EditorAction.SetTool(Tool.SLIP))
            "tool.ripple" -> reduce(EditorAction.SetTool(Tool.RIPPLE))
            "view.zoomIn" -> reduce(EditorAction.Zoom(1.25))
            "view.zoomOut" -> reduce(EditorAction.Zoom(0.8))
            "view.zoomFit" -> reduce(EditorAction.ZoomFit)
            "view.snap" ->
                CommandResult(
                    state.copy(snapEnabled = !state.snapEnabled),
                    emptyList(),
                    true,
                )
            "view.focusMode" -> reduce(EditorAction.ApplyLayoutPreset("focus"))
            "panel.assets" -> reduce(EditorAction.TogglePanel(PanelId.ASSETS))
            "panel.effects" -> reduce(EditorAction.TogglePanel(PanelId.EFFECTS))
            "panel.text" -> reduce(EditorAction.TogglePanel(PanelId.TEXT))
            "panel.audio" -> reduce(EditorAction.TogglePanel(PanelId.AUDIO))
            "panel.inspector" -> reduce(EditorAction.TogglePanel(PanelId.INSPECTOR))
            "panel.captions" -> reduce(EditorAction.TogglePanel(PanelId.CAPTIONS))
            "panel.render" -> reduce(EditorAction.TogglePanel(PanelId.RENDER))
            "panel.history" -> reduce(EditorAction.TogglePanel(PanelId.HISTORY))
            "file.save" ->
                CommandResult(
                    state.copy(saveState = SaveState.SAVING),
                    listOf(EditorEffect.Autosave),
                    handled = true,
                )
            "file.export", "file.render" ->
                CommandResult(
                    state,
                    listOf(EditorEffect.RequestRender),
                    handled = true,
                )
            "audio.muteClip" ->
                edit(
                    "Toggle mute",
                    EditResult.ok(
                        doc.copy(
                            clips =
                                doc.clips.map {
                                    if (it.id in selected) it.copy(muted = !it.muted) else it
                                },
                        ),
                    ),
                )
            "audio.volume.up" -> volume(state, undo, nowMs, 1.0)
            "audio.volume.down" -> volume(state, undo, nowMs, -1.0)
            "timeline.track.addVideo" -> addTrack(state, undo, nowMs, TrackKind.VIDEO, newId)
            "timeline.track.addAudio" -> addTrack(state, undo, nowMs, TrackKind.AUDIO, newId)
            "timeline.track.addText" -> addTrack(state, undo, nowMs, TrackKind.TEXT, newId)
            else ->
                CommandResult(
                    state,
                    emptyList(),
                    handled = false,
                    message = "command $commandId is handled by the shell",
                )
        }
    }

    private fun nudge(
        state: EditorState,
        undo: UndoStack,
        nowMs: Long,
        delta: Long,
    ): CommandResult {
        var current = state.document
        var applied = false
        for (clipId in state.selection.clipIds) {
            val clip = current.clip(clipId) ?: continue
            val result =
                TimelineOps.moveClip(
                    current,
                    clipId,
                    clip.startFrame + delta,
                    snapThreshold = 0,
                )
            if (result.applied) {
                current = result.document
                applied = true
            }
        }
        val (next, effects) =
            state.reduce(
                EditorAction.ApplyEdit(
                    "Nudge",
                    if (applied) {
                        EditResult.ok(current)
                    } else {
                        EditResult.reject(state.document, "nudge blocked")
                    },
                ),
                undo,
                nowMs,
            )
        return CommandResult(next, effects, handled = true)
    }

    private fun trim(
        state: EditorState,
        undo: UndoStack,
        nowMs: Long,
        edge: TimelineOps.Edge,
        delta: Long,
    ): CommandResult {
        var current = state.document
        var applied = false
        for (clipId in state.selection.clipIds) {
            val clip = current.clip(clipId) ?: continue
            val target =
                if (edge == TimelineOps.Edge.START) {
                    clip.startFrame + delta
                } else {
                    clip.endFrame + delta
                }
            val result = TimelineOps.trimClip(current, clipId, edge, target)
            if (result.applied) {
                current = result.document
                applied = true
            }
        }
        val (next, effects) =
            state.reduce(
                EditorAction.ApplyEdit(
                    "Trim",
                    if (applied) {
                        EditResult.ok(current)
                    } else {
                        EditResult.reject(state.document, "trim blocked")
                    },
                ),
                undo,
                nowMs,
            )
        return CommandResult(next, effects, handled = true)
    }

    private fun volume(
        state: EditorState,
        undo: UndoStack,
        nowMs: Long,
        deltaDb: Double,
    ): CommandResult {
        val doc = state.document
        val updated =
            doc.copy(
                clips =
                    doc.clips.map {
                        if (it.id in state.selection.clipIds) {
                            it.copy(volumeDb = (it.volumeDb + deltaDb).coerceIn(-60.0, 12.0))
                        } else {
                            it
                        }
                    },
            )
        val (next, effects) =
            state.reduce(
                EditorAction.ApplyEdit(
                    "Volume",
                    EditResult.ok(updated),
                    coalesceKey = "volume",
                ),
                undo,
                nowMs,
            )
        return CommandResult(next, effects, handled = true)
    }

    private fun addTrack(
        state: EditorState,
        undo: UndoStack,
        nowMs: Long,
        kind: TrackKind,
        newId: () -> String,
    ): CommandResult {
        val result =
            TimelineOps.addTrack(
                state.document,
                Track(newId(), kind, kind.name.lowercase().replaceFirstChar { it.uppercase() }),
            )
        val (next, effects) =
            state.reduce(
                EditorAction.ApplyEdit("Add track", result),
                undo,
                nowMs,
            )
        return CommandResult(next, effects, handled = true)
    }

    /** Key event -> command id, honoring scope and text-input focus. */
    fun commandForKey(
        keymap: Keymap,
        chord: Chord,
        scope: ShortcutScope,
        typingInInput: Boolean,
    ): String? {
        if (typingInInput) return null
        return keymap.resolve(chord, scope)?.id
    }

    fun menuModel(
        state: EditorState,
        undo: UndoStack,
        locale: String = "es",
    ): List<Pair<String, List<Triple<String, String, Boolean>>>> {
        val menus = linkedMapOf<String, MutableList<Triple<String, String, Boolean>>>()
        for (shortcut in ShortcutCatalog.ALL) {
            menus.getOrPut(shortcut.category) { mutableListOf() } +=
                Triple(
                    shortcut.id,
                    shortcut.label(locale),
                    isEnabled(shortcut.id, state, undo),
                )
        }
        return menus.entries.map { it.key to it.value.toList() }
    }
}
