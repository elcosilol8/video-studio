package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class EditorCommandsTest {
    private var counter = 0

    private fun newId(): String = "id_${counter++}"

    private fun stateWithSelection(): Pair<EditorState, UndoStack> {
        val state =
            EditorState(
                sampleDocument(),
                selection = Selection(setOf("clip_a")),
                playheadFrame = 30,
            )
        return state to UndoStack()
    }

    @Test fun enablement() {
        val (state, undo) = stateWithSelection()
        assertTrue(EditorCommands.isEnabled("edit.delete", state, undo))
        val noSelection = state.copy(selection = Selection())
        assertFalse(EditorCommands.isEnabled("edit.delete", noSelection, undo))
        assertTrue(
            EditorCommands
                .disabledReason("edit.delete", noSelection, undo)!!
                .contains("Seleccioná"),
        )
        assertFalse(EditorCommands.isEnabled("edit.undo", state, undo))
        assertFalse(EditorCommands.isEnabled("edit.paste", state, undo))
        assertFalse(EditorCommands.isEnabled("file.save", state, undo))
    }

    @Test fun deleteAndUndo() {
        val (state, undo) = stateWithSelection()
        val result = EditorCommands.execute("edit.delete", state, undo, 0) { newId() }
        assertTrue(result.handled)
        assertNull(result.state.document.clip("clip_a"))
        val undone = EditorCommands.execute("edit.undo", result.state, undo, 1) { newId() }
        assertNotNull(undone.state.document.clip("clip_a"))
    }

    @Test fun splitAtPlayhead() {
        val (state, undo) = stateWithSelection()
        val clip = state.document.clip("clip_a")!!
        val atPlayhead = state.copy(playheadFrame = clip.startFrame + 10)
        val result = EditorCommands.execute("edit.split", atPlayhead, undo, 0) { newId() }
        assertTrue(result.handled)
        assertEquals(state.document.clips.size + 1, result.state.document.clips.size)
        val outside =
            EditorCommands.execute(
                "edit.split",
                state.copy(playheadFrame = 0),
                undo,
                0,
            ) { newId() }
        assertEquals(state.document.clips.size, outside.state.document.clips.size)
    }

    @Test fun playbackAndView() {
        val (state, undo) = stateWithSelection()
        val forward = EditorCommands.execute("play.frame.forward", state, undo, 0) { newId() }
        assertEquals(31, forward.state.playheadFrame)
        val zoomed = EditorCommands.execute("view.zoomIn", state, undo, 0) { newId() }
        assertTrue(zoomed.state.viewport.pxPerFrame > state.viewport.pxPerFrame)
        val snap = EditorCommands.execute("view.snap", state, undo, 0) { newId() }
        assertEquals(!state.snapEnabled, snap.state.snapEnabled)
        val panel = EditorCommands.execute("panel.captions", state, undo, 0) { newId() }
        assertTrue(panel.effects.any { it is EditorEffect.PersistLayout })
        val tool = EditorCommands.execute("tool.blade", state, undo, 0) { newId() }
        assertEquals(Tool.BLADE, tool.state.tool)
    }

    @Test fun markerAndTrackCommands() {
        val (state, undo) = stateWithSelection()
        val marked = EditorCommands.execute("edit.marker.add", state, undo, 0) { newId() }
        assertEquals(state.document.markers.size + 1, marked.state.document.markers.size)
        val tracked =
            EditorCommands.execute(
                "timeline.track.addAudio",
                state,
                undo,
                0,
            ) { newId() }
        assertEquals(state.document.tracks.size + 1, tracked.state.document.tracks.size)
        assertEquals(
            TrackKind.AUDIO,
            tracked.state.document.tracks
                .last()
                .kind,
        )
    }

    @Test fun volumeAndMute() {
        val (state, undo) = stateWithSelection()
        val louder = EditorCommands.execute("audio.volume.up", state, undo, 0) { newId() }
        assertEquals(
            state.document.clip("clip_a")!!.volumeDb + 1.0,
            louder.state.document
                .clip("clip_a")!!
                .volumeDb,
            0.001,
        )
        val muted = EditorCommands.execute("audio.muteClip", state, undo, 0) { newId() }
        assertTrue(
            muted.state.document
                .clip("clip_a")!!
                .muted,
        )
    }

    @Test fun keyResolutionAndMenu() {
        val keymap = Keymap()
        assertEquals(
            "play.toggle",
            EditorCommands.commandForKey(
                keymap,
                Chord(key = "Space"),
                ShortcutScope.GLOBAL,
                typingInInput = false,
            ),
        )
        assertNull(
            EditorCommands.commandForKey(
                keymap,
                Chord(key = "Space"),
                ShortcutScope.GLOBAL,
                typingInInput = true,
            ),
        )
        val (state, undo) = stateWithSelection()
        val menu = EditorCommands.menuModel(state, undo)
        assertTrue(menu.isNotEmpty())
        assertEquals(ShortcutCatalog.ALL.size, menu.sumOf { it.second.size })
        val unknown = EditorCommands.execute("app.help", state, undo, 0) { newId() }
        assertFalse(unknown.handled)
    }
}
