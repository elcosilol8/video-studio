package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class TimelineModelTest {
    @ParameterizedTest
    @CsvSource(
        "0,30,00:00:00:00",
        "30,30,00:00:01:00",
        "45,30,00:00:01:15",
        "90061,30,00:50:02:01",
        "108000,30,01:00:00:00",
        "24,24,00:00:01:00",
    )
    fun timecodeFormatting(
        frames: Long,
        fps: Int,
        expected: String,
    ) {
        assertEquals(expected, Timecode.fromFrames(frames, fps).toString())
        assertEquals(frames, Timecode.parse(expected, fps))
    }

    @Test fun timecodeParsingVariants() {
        assertEquals(90, Timecode.parse("00:03:00", 30))
        assertEquals(45, Timecode.parse("01:15", 30))
        assertNull(Timecode.parse("00:00:60:00", 30))
        assertNull(Timecode.parse("banana", 30))
        assertNull(Timecode.parse("00:00:00:30", 30))
        assertEquals("1:05.50", Timecode.formatMs(65_500))
        assertEquals("1:01:01.00", Timecode.formatMs(3661_000))
    }

    @Test fun frameMath() {
        assertEquals(30, FrameMath.msToFrames(1000, 30))
        assertEquals(1000, FrameMath.framesToMs(30, 30))
        assertEquals(45, FrameMath.secondsToFrames(1.5, 30))
        assertEquals(1.5, FrameMath.framesToSeconds(45, 30), 0.001)
        assertEquals(90, FrameMath.snap(88, listOf(0, 90, 180), 5))
        assertEquals(80, FrameMath.snap(80, listOf(0, 90), 5))
        assertTrue(FrameMath.rulerStepFrames(0.1, 30) >= 30)
        assertEquals(1, FrameMath.rulerStepFrames(100.0, 30))
    }

    @Test fun easingCurves() {
        for (easing in Easing.entries) {
            assertEquals(0.0, easing.apply(0.0), 0.02, easing.name)
            assertEquals(1.0, easing.apply(1.0), 0.02, easing.name)
        }
        assertEquals(0.5, Easing.LINEAR.apply(0.5), 0.001)
        assertTrue(Easing.EASE_IN.apply(0.5) < 0.5)
        assertTrue(Easing.EASE_OUT.apply(0.5) > 0.5)
        assertEquals(0.0, Easing.HOLD.apply(0.99), 0.001)
        assertEquals(Easing.EASE_IN_OUT, Easing.parse("ease_in_out"))
    }

    @Test fun animatedPropertyInterpolation() {
        val prop =
            AnimatedProperty(
                "opacity",
                listOf(
                    Keyframe(0, 0.0),
                    Keyframe(30, 1.0),
                    Keyframe(60, 0.5),
                ),
                staticValue = 0.8,
            )
        assertEquals(0.0, prop.valueAt(0), 0.001)
        assertEquals(0.5, prop.valueAt(15), 0.001)
        assertEquals(1.0, prop.valueAt(30), 0.001)
        assertEquals(0.75, prop.valueAt(45), 0.001)
        assertEquals(0.5, prop.valueAt(999), 0.001)
        assertEquals(0.8, AnimatedProperty("x", staticValue = 0.8).valueAt(10), 0.001)
        val edited = prop.withKeyframe(Keyframe(30, 0.2))
        assertEquals(0.2, edited.valueAt(30), 0.001)
        assertEquals(3, edited.keyframes.size)
        assertEquals(2, prop.withoutKeyframe(30).keyframes.size)
        assertEquals(45, prop.moveKeyframe(30, 45).keyframes[1].frame)
    }

    @Test fun documentQueries() {
        val doc = sampleDocument()
        assertEquals(330, doc.durationFrames)
        assertEquals(11000, doc.durationMs)
        assertEquals(
            listOf("clip_a", "clip_music", "clip_title"),
            doc.clipsAt(30).map { it.id }.sorted(),
        )
        assertEquals(3, doc.clipsOn("trk_video").size)
        assertTrue(doc.gapsOn("trk_video").isEmpty())
        assertTrue(doc.overlaps().isEmpty())
        assertTrue(doc.validate().isEmpty(), doc.validate().joinToString())
        assertTrue(90 in doc.snapCandidates())
        val muted =
            doc.copy(
                tracks =
                    doc.tracks.map {
                        if (it.id == "trk_audio") it.copy(muted = true) else it
                    },
            )
        assertTrue(muted.audibleClipsAt(30).none { it.id == "clip_music" })
        val solo =
            doc.copy(
                tracks =
                    doc.tracks.map {
                        if (it.id == "trk_video") it.copy(solo = true) else it
                    },
            )
        assertTrue(solo.audibleClipsAt(30).all { it.trackId == "trk_video" })
    }

    @Test fun documentJsonRoundTrip() {
        val doc = sampleDocument().copy(inFrame = 10, outFrame = 300)
        val restored = TimelineDocument.fromJson(doc.toJson())
        assertEquals(doc.fps, restored.fps)
        assertEquals(doc.clips.size, restored.clips.size)
        assertEquals(doc.clips[0], restored.clips[0])
        assertEquals(doc.markers, restored.markers)
        assertEquals(10, restored.inFrame)
        assertEquals(doc.durationMs, doc.toJson().long("durationMs"))
    }

    @Test fun validationCatchesProblems() {
        val doc =
            sampleDocument().copy(
                clips =
                    sampleDocument().clips +
                        listOf(
                            Clip("bad", "trk_missing", "Bad", -5, 0),
                            Clip("overlap", "trk_video", "Overlap", 10, 50),
                        ),
            )
        val issues = doc.validate()
        assertTrue(issues.any { it.contains("unknown track") })
        assertTrue(issues.any { it.contains("overlap") })
        assertTrue(issues.any { it.contains("before 0") })
    }

    @Test fun clipOpacityFades() {
        val clip =
            Clip(
                "c",
                "t",
                "C",
                100,
                100,
                opacity = 1.0,
                fadeInFrames = 20,
                fadeOutFrames = 20,
            )
        assertEquals(0.0, clip.opacityAt(100), 0.001)
        assertEquals(0.5, clip.opacityAt(110), 0.001)
        assertEquals(1.0, clip.opacityAt(150), 0.001)
        assertEquals(0.5, clip.opacityAt(190), 0.001)
    }
}

class TimelineOpsTest {
    private val doc = sampleDocument()

    @Test fun addAndRemove() {
        val added =
            TimelineOps.addClip(
                doc,
                Clip("clip_new", "trk_text", "Sub", 100, 30, text = "hola"),
            )
        assertTrue(added.applied)
        assertEquals(6, added.document.clips.size)
        val overlap =
            TimelineOps.addClip(
                doc,
                Clip("clip_x", "trk_video", "X", 10, 30),
            )
        assertFalse(overlap.applied)
        assertEquals(doc, overlap.document)
        val overwrite =
            TimelineOps.addClip(
                doc,
                Clip("clip_x", "trk_video", "X", 10, 30),
                overwrite = true,
            )
        assertTrue(overwrite.applied)
        assertNull(overwrite.document.clip("clip_a"))
        val removed = TimelineOps.removeClips(doc, setOf("clip_b"))
        assertTrue(removed.applied)
        assertEquals(270, removed.document.clip("clip_c")!!.startFrame)
        val rippled = TimelineOps.removeClips(doc, setOf("clip_b"), ripple = true)
        assertEquals(90, rippled.document.clip("clip_c")!!.startFrame)
        assertEquals(150, rippled.document.clip("clip_c")!!.endFrame)
        assertEquals(330, rippled.document.durationFrames) // music track untouched
    }

    @Test fun moveWithSnapAndGroup() {
        val moved = TimelineOps.moveClip(doc, "clip_title", 200)
        assertTrue(moved.applied)
        assertEquals(200, moved.document.clip("clip_title")!!.startFrame)
        val snapped =
            TimelineOps.moveClip(
                doc,
                "clip_title",
                87,
                snapThreshold = 5,
                playheadFrame = 90,
            )
        assertEquals(90, snapped.document.clip("clip_title")!!.startFrame)
        val blocked = TimelineOps.moveClip(doc, "clip_a", 100)
        assertFalse(blocked.applied)
        val wrongKind = TimelineOps.moveClip(doc, "clip_a", 400, newTrackId = "trk_audio")
        assertFalse(wrongKind.applied)
        val grouped = TimelineOps.groupClips(doc, setOf("clip_a", "clip_title"), "grp_1")
        assertTrue(grouped.applied)
        val groupMoved = TimelineOps.moveClip(grouped.document, "clip_title", 400)
        assertTrue(groupMoved.applied, groupMoved.reason)
        assertEquals(385, groupMoved.document.clip("clip_a")!!.startFrame)
        val ungrouped = TimelineOps.ungroup(grouped.document, "grp_1")
        assertTrue(ungrouped.document.clips.all { it.groupId == null })
    }

    @Test fun lockedClipsAndTracks() {
        val locked =
            doc.copy(
                clips =
                    doc.clips.map {
                        if (it.id == "clip_a") it.copy(locked = true) else it
                    },
            )
        assertFalse(TimelineOps.moveClip(locked, "clip_a", 400).applied)
        assertFalse(TimelineOps.removeClips(locked, setOf("clip_a")).applied)
        assertFalse(TimelineOps.splitClip(locked, "clip_a", 45, "clip_a2").applied)
        val lockedTrack =
            doc.copy(
                tracks =
                    doc.tracks.map {
                        if (it.id == "trk_video") it.copy(locked = true) else it
                    },
            )
        assertFalse(
            TimelineOps
                .addClip(
                    lockedTrack,
                    Clip("n", "trk_video", "N", 400, 30),
                ).applied,
        )
    }

    @Test fun trimNormal() {
        val trimmedEnd = TimelineOps.trimClip(doc, "clip_c", TimelineOps.Edge.END, 300)
        assertTrue(trimmedEnd.applied)
        assertEquals(30, trimmedEnd.document.clip("clip_c")!!.durationFrames)
        val trimmedStart =
            TimelineOps.trimClip(
                doc,
                "clip_title",
                TimelineOps.Edge.START,
                30,
            )
        assertTrue(trimmedStart.applied)
        val clip = trimmedStart.document.clip("clip_title")!!
        assertEquals(30, clip.startFrame)
        assertEquals(45, clip.durationFrames)
        assertEquals(15, clip.sourceInFrame)
        val tooShort = TimelineOps.trimClip(doc, "clip_c", TimelineOps.Edge.END, 270)
        assertFalse(tooShort.applied)
        val intoNeighbor = TimelineOps.trimClip(doc, "clip_a", TimelineOps.Edge.END, 120)
        assertFalse(intoNeighbor.applied)
    }

    @Test fun trimRippleRollSlipSlide() {
        val ripple =
            TimelineOps.trimClip(
                doc,
                "clip_a",
                TimelineOps.Edge.END,
                60,
                TrimMode.RIPPLE,
            )
        assertTrue(ripple.applied, ripple.reason)
        assertEquals(60, ripple.document.clip("clip_b")!!.startFrame)
        assertEquals(240, ripple.document.clip("clip_c")!!.startFrame)
        val rollDoc =
            doc.copy(
                clips =
                    doc.clips.map {
                        if (it.id == "clip_a") it.copy(sourceDurationFrames = 300) else it
                    },
            )
        val roll =
            TimelineOps.trimClip(
                rollDoc,
                "clip_a",
                TimelineOps.Edge.END,
                120,
                TrimMode.ROLL,
            )
        assertTrue(roll.applied, roll.reason)
        assertEquals(120, roll.document.clip("clip_a")!!.durationFrames)
        assertEquals(120, roll.document.clip("clip_b")!!.startFrame)
        assertEquals(150, roll.document.clip("clip_b")!!.durationFrames)
        assertEquals(30, roll.document.clip("clip_b")!!.sourceInFrame)
        val withSource =
            doc.copy(
                clips =
                    doc.clips.map {
                        if (it.id == "clip_b") {
                            it.copy(
                                sourceInFrame = 30,
                                sourceDurationFrames = 300,
                            )
                        } else {
                            it
                        }
                    },
            )
        val slip =
            TimelineOps.trimClip(
                withSource,
                "clip_b",
                TimelineOps.Edge.START,
                100,
                TrimMode.SLIP,
            )
        assertTrue(slip.applied, slip.reason)
        assertEquals(90, slip.document.clip("clip_b")!!.startFrame)
        assertEquals(40, slip.document.clip("clip_b")!!.sourceInFrame)
        val slideDoc =
            TimelineDocument(
                30,
                1080,
                1920,
                listOf(Track("t", TrackKind.VIDEO, "V")),
                listOf(
                    Clip("a", "t", "A", 0, 60, sourceDurationFrames = 600),
                    Clip("b", "t", "B", 60, 60, sourceInFrame = 60, sourceDurationFrames = 600),
                    Clip("c", "t", "C", 120, 60, sourceInFrame = 120, sourceDurationFrames = 600),
                ),
            )
        val slide =
            TimelineOps.trimClip(
                slideDoc,
                "b",
                TimelineOps.Edge.START,
                75,
                TrimMode.SLIDE,
            )
        assertTrue(slide.applied, slide.reason)
        assertEquals(75, slide.document.clip("b")!!.startFrame)
        assertEquals(75, slide.document.clip("a")!!.durationFrames)
        assertEquals(135, slide.document.clip("c")!!.startFrame)
        assertEquals(45, slide.document.clip("c")!!.durationFrames)
    }

    @Test fun splitClips() {
        val split = TimelineOps.splitClip(doc, "clip_b", 180, "clip_b2")
        assertTrue(split.applied)
        assertEquals(90, split.document.clip("clip_b")!!.durationFrames)
        val right = split.document.clip("clip_b2")!!
        assertEquals(180, right.startFrame)
        assertEquals(90, right.durationFrames)
        assertEquals(90, right.sourceInFrame)
        assertFalse(TimelineOps.splitClip(doc, "clip_b", 90, "x").applied)
        assertFalse(TimelineOps.splitClip(doc, "clip_b", 270, "x").applied)
        val atPlayhead = TimelineOps.splitAtPlayhead(doc, 100, { it.id + "_r" })
        assertTrue(atPlayhead.applied)
        assertNotNull(atPlayhead.document.clip("clip_b_r"))
        assertNotNull(atPlayhead.document.clip("clip_music_r"))
        assertFalse(TimelineOps.splitAtPlayhead(doc, 0, { it.id + "_r" }).applied)
    }

    @Test fun duplicateAndSpeed() {
        val duplicated =
            TimelineOps.duplicateClips(doc, setOf("clip_title"), 200) {
                it.id + "_copy"
            }
        assertTrue(duplicated.applied)
        assertEquals(215, duplicated.document.clip("clip_title_copy")!!.startFrame)
        val faster = TimelineOps.setSpeed(doc, "clip_title", 2.0)
        assertTrue(faster.applied)
        assertEquals(30, faster.document.clip("clip_title")!!.durationFrames)
        val slowerRipple = TimelineOps.setSpeed(doc, "clip_a", 0.5, ripple = true)
        assertTrue(slowerRipple.applied, slowerRipple.reason)
        assertEquals(180, slowerRipple.document.clip("clip_a")!!.durationFrames)
        assertEquals(180, slowerRipple.document.clip("clip_b")!!.startFrame)
        assertFalse(TimelineOps.setSpeed(doc, "clip_a", 100.0).applied)
    }

    @Test fun trackOperations() {
        val added = TimelineOps.addTrack(doc, Track("trk_fx", TrackKind.EFFECT, "FX"), 0)
        assertTrue(added.applied)
        assertEquals(
            "trk_fx",
            added.document.tracks
                .first()
                .id,
        )
        val removed = TimelineOps.removeTrack(doc, "trk_text")
        assertFalse(removed.applied) // has clips
        val moved =
            TimelineOps.removeTrack(
                TimelineOps.addTrack(doc, Track("trk_text2", TrackKind.TEXT, "Text 2")).document,
                "trk_text",
                moveClipsTo = "trk_text2",
            )
        assertTrue(moved.applied, moved.reason)
        assertEquals("trk_text2", moved.document.clip("clip_title")!!.trackId)
        val reordered = TimelineOps.reorderTrack(doc, "trk_audio", 0)
        assertEquals(
            "trk_audio",
            reordered.document.tracks
                .first()
                .id,
        )
    }

    @Test fun gapsAndLift() {
        val gapped = TimelineOps.removeClips(doc, setOf("clip_b")).document
        assertEquals(listOf(90L to 270L), gapped.gapsOn("trk_video"))
        val closed = TimelineOps.closeGaps(gapped, "trk_video")
        assertEquals(90, closed.document.clip("clip_c")!!.startFrame)
        val inserted = TimelineOps.insertGap(doc, 90, 30, setOf("trk_video"))
        assertEquals(120, inserted.document.clip("clip_b")!!.startFrame)
        assertEquals(0, inserted.document.clip("clip_a")!!.startFrame)
        val lifted = TimelineOps.liftRange(doc, 90, 270, ripple = false) { it.id + "_s" }
        assertTrue(lifted.applied, lifted.reason)
        assertNull(lifted.document.clip("clip_b"))
        assertNotNull(lifted.document.clip("clip_a"))
        assertNotNull(lifted.document.clip("clip_c"))
        val rippleLift = TimelineOps.liftRange(doc, 90, 270, ripple = true) { it.id + "_s" }
        assertTrue(rippleLift.applied, rippleLift.reason)
    }

    @Test fun propertyEditing() {
        val prop = AnimatedProperty("opacity", listOf(Keyframe(0, 0.0), Keyframe(30, 1.0)))
        val edited = TimelineOps.setProperty(doc, "clip_a", prop)
        assertTrue(edited.applied)
        assertEquals(
            0.5,
            edited.document
                .clip("clip_a")!!
                .property("opacity")!!
                .valueAt(15),
            0.001,
        )
    }
}

class EditorStateTest {
    @Test fun viewportZoomAndVisibility() {
        val viewport = Viewport(pxPerFrame = 2.0, scrollFrame = 0, widthPx = 1000)
        assertEquals(500, viewport.visibleFrames)
        assertEquals(200.0, viewport.frameToPx(100), 0.001)
        assertEquals(100, viewport.pxToFrame(200.0))
        val zoomed = viewport.zoom(2.0, anchorFrame = 100)
        assertEquals(4.0, zoomed.pxPerFrame, 0.001)
        assertEquals(200.0, zoomed.frameToPx(100), 1.0)
        val fit = viewport.zoomToFit(10000)
        assertTrue(fit.visibleFrames >= 10000)
        val ensured = viewport.ensureVisible(900)
        assertTrue(900 in ensured.scrollFrame..ensured.endFrame)
        val followed = viewport.followPlayhead(600, playing = true)
        assertTrue(followed.scrollFrame > 0)
        assertEquals(viewport, viewport.followPlayhead(600, playing = false))
    }

    @Test fun layoutPanelsAndPresets() {
        var layout = LayoutState()
        assertTrue(layout.panel(PanelId.ASSETS)!!.visible)
        layout = layout.toggle(PanelId.ASSETS)
        assertFalse(layout.panel(PanelId.ASSETS)!!.visible)
        layout = layout.resize(PanelId.INSPECTOR, 9999)
        assertEquals(720, layout.panel(PanelId.INSPECTOR)!!.sizePx)
        layout = layout.move(PanelId.RENDER, DockSide.BOTTOM)
        assertEquals(DockSide.BOTTOM, layout.panel(PanelId.RENDER)!!.side)
        assertTrue(layout.panel(PanelId.RENDER)!!.visible)
        val restored = LayoutState.fromJson(layout.toJson())
        assertEquals(layout.panels.size, restored.panels.size)
        assertEquals(DockSide.BOTTOM, restored.panel(PanelId.RENDER)!!.side)
        assertTrue(LayoutState.PRESETS["focus"]!!.focusMode)
        assertTrue(LayoutState.PRESETS["captions"]!!.panel(PanelId.CAPTIONS)!!.visible)
    }

    @Test fun undoRedoCoalescing() {
        val undo = UndoStack(capacity = 3)
        val doc = sampleDocument()
        undo.push(HistoryEntry("a", doc, 0))
        undo.push(HistoryEntry("b", doc, 100))
        assertTrue(undo.canUndo)
        assertEquals("b", undo.undoLabel())
        assertNotNull(undo.undo(doc, 200))
        assertTrue(undo.canRedo)
        assertNotNull(undo.redo(doc, 300))
        // coalescing: rapid same-key pushes collapse
        val coalescing = UndoStack()
        coalescing.push(HistoryEntry("drag", doc, 0, coalesceKey = "drag:clip_a"))
        coalescing.push(HistoryEntry("drag", doc, 100, coalesceKey = "drag:clip_a"))
        coalescing.push(HistoryEntry("drag", doc, 200, coalesceKey = "drag:clip_a"))
        assertEquals(1, coalescing.depth)
        coalescing.push(HistoryEntry("drag", doc, 5000, coalesceKey = "drag:clip_a"))
        assertEquals(2, coalescing.depth)
    }

    @Test fun reducerSelectionAndEdits() {
        val undo = UndoStack()
        var state = EditorState(sampleDocument())
        state = state.reduce(EditorAction.Select(setOf("clip_a")), undo, 0).first
        assertEquals(setOf("clip_a"), state.selection.clipIds)
        state = state.reduce(EditorAction.Select(setOf("clip_b"), additive = true), undo, 0).first
        assertEquals(setOf("clip_a", "clip_b"), state.selection.clipIds)
        state = state.reduce(EditorAction.Select(setOf("clip_a"), additive = true), undo, 0).first
        assertEquals(setOf("clip_b"), state.selection.clipIds)
        state = state.reduce(EditorAction.SelectRange(0, 100), undo, 0).first
        assertTrue("clip_a" in state.selection.clipIds)
        assertTrue("clip_music" in state.selection.clipIds)
        val (edited, effects) =
            state.reduce(
                EditorAction.ApplyEdit(
                    "split",
                    TimelineOps.splitClip(state.document, "clip_b", 180, "clip_b2"),
                ),
                undo,
                0,
            )
        assertEquals(SaveState.DIRTY, edited.saveState)
        assertTrue(effects.contains(EditorEffect.Autosave))
        val (undone, _) = edited.reduce(EditorAction.Undo, undo, 100)
        assertNull(undone.document.clip("clip_b2"))
        val (rejected, rejectEffects) =
            state.reduce(
                EditorAction.ApplyEdit(
                    "bad",
                    TimelineOps.moveClip(state.document, "clip_a", 100),
                ),
                undo,
                0,
            )
        assertEquals(state.document, rejected.document)
        assertTrue(rejectEffects.any { it is EditorEffect.Announce })
    }

    @Test fun reducerClipboard() {
        val undo = UndoStack()
        var state = EditorState(sampleDocument(), playheadFrame = 400)
        state = state.reduce(EditorAction.Select(setOf("clip_title")), undo, 0).first
        state = state.reduce(EditorAction.Copy, undo, 0).first
        assertNotNull(state.clipboard)
        var counter = 0
        val (pasted, _) = state.reduce(EditorAction.Paste, undo, 0) { "clip_pasted_${counter++}" }
        assertNotNull(pasted.document.clip("clip_pasted_0"))
        assertEquals(400, pasted.document.clip("clip_pasted_0")!!.startFrame)
        val (cut, _) = state.reduce(EditorAction.Cut, undo, 0)
        assertNull(cut.document.clip("clip_title"))
        assertNotNull(cut.clipboard)
    }

    @Test fun reducerPlayheadMarkersInOut() {
        val undo = UndoStack()
        var state = EditorState(sampleDocument())
        val (moved, effects) = state.reduce(EditorAction.SetPlayhead(120), undo, 0)
        assertEquals(120, moved.playheadFrame)
        assertTrue(effects.contains(EditorEffect.PreviewSeek(120)))
        state = moved
        assertEquals(90, state.previousMarkerFrame())
        assertNull(state.nextMarkerFrame())
        assertEquals(270, state.nextEditFrame())
        val (inOut, _) = state.reduce(EditorAction.SetInOut(30, 300), undo, 0)
        assertEquals(30, inOut.document.inFrame)
        val (badInOut, _) = state.reduce(EditorAction.SetInOut(300, 30), undo, 0)
        assertNotNull(badInOut.lastError)
        val (withMarker, _) =
            state.reduce(
                EditorAction.AddMarker(Marker("m2", 200, "beat")),
                undo,
                0,
            )
        assertEquals(200, withMarker.nextMarkerFrame())
    }
}
