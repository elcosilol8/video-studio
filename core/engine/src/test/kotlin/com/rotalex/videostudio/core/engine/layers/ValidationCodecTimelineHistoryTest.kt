package com.rotalex.videostudio.core.engine.layers
import com.rotalex.videostudio.core.engine.raster.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ValidationCodecTimelineHistoryTest {
    @Test fun validationFindsProblems() {
        val bad =
            Scene.reel("s", "S").copy(
                layers =
                    listOf(
                        Layers.text("t", "Empty", "", 0.0, 0.0),
                        Layers.image("i", "Img", "", 0.0, 0.0, 100.0, 100.0),
                        Layers.group("g", "Empty group", emptyList()),
                        Layers.solid("dup", "A", 10.0, 10.0, ArgbColor.RED),
                        Layers.solid("dup", "B", 10.0, 10.0, ArgbColor.BLUE),
                    ),
            )
        val diagnostics = SceneValidator.validate(bad, budget = null)
        val codes = diagnostics.map { it.code }.toSet()
        assertTrue("text-empty" in codes)
        assertTrue("source-missing" in codes)
        assertTrue("container-empty" in codes)
        assertTrue("duplicate-layer-id" in codes)
        assertFalse(SceneValidator.isValid(bad, budget = null))
        assertTrue(SceneValidator.summarize(diagnostics)[Severity.Error]!! >= 2)
        val good = ScenePresets.titleCard("T", "B", "N")
        assertTrue(SceneValidator.isValid(good))
    }

    @Test fun codecRoundTrip() {
        val scene =
            ScenePresets
                .titleCard("Titulo: prueba, con; signos", "Cuerpo\nsegunda linea", "NUEVO")
                .copy(markers = listOf(SceneMarker(30, "mitad", ArgbColor.GOLD)))
        val encoded = SceneCodec.encode(scene)
        assertTrue(encoded.startsWith("videostudio-scene v1"))
        val decoded = SceneCodec.decode(encoded)
        assertEquals(scene.id, decoded.id)
        assertEquals(scene.width, decoded.width)
        assertEquals(SceneGraph.count(scene), SceneGraph.count(decoded))
        assertEquals(Invalidation.sceneHash(scene), Invalidation.sceneHash(decoded))
        assertEquals(encoded, SceneCodec.encode(decoded))
        assertEquals(1, decoded.markers.size)
        assertEquals("mitad", decoded.markers[0].label)
    }

    @Test fun codecMaskMatteEffects() {
        val layer =
            Layers
                .shape("s", "Shape", "rect", 10.0, 20.0, 100.0, 80.0)
                .copy(
                    masks = listOf(MaskSpec(Path.circle(Vec2(50.0, 40.0), 30.0), feather = 4.0)),
                    matte = MatteSpec(LayerId("m"), MatteType.LumaInverted),
                    effects = listOf(EffectInstance.glow("g", 12.0, 0.5)),
                    tags = setOf("hero", "main"),
                )
        val scene = Scene.square("s", "S", 200).copy(layers = listOf(layer))
        val decoded = SceneCodec.decode(SceneCodec.encode(scene))
        val restored = SceneGraph.find(decoded, LayerId("s"))!!
        assertEquals(1, restored.masks.size)
        assertEquals(4.0, restored.masks[0].feather, 1e-9)
        assertEquals(MatteType.LumaInverted, restored.matte!!.type)
        assertEquals(EffectKind.Glow, restored.effects[0].kind)
        assertEquals(setOf("hero", "main"), restored.tags)
        assertThrows(IllegalArgumentException::class.java) { SceneCodec.decode("garbage") }
        assertEquals("a b:c", SceneCodec.unescape(SceneCodec.escape("a b:c")))
    }

    @Test fun timelineEdits() {
        var scene =
            Scene.reel("s", "S", 150).copy(
                layers =
                    listOf(
                        Layers
                            .text("t", "T", "Hola", 0.0, 0.0)
                            .copy(timing = LayerTiming(0, 100)),
                    ),
            )
        scene = Timeline.trim(scene, LayerId("t"), 10, 80)
        assertEquals(10, SceneGraph.find(scene, LayerId("t"))!!.timing.startFrame)
        scene = Timeline.slip(scene, LayerId("t"), 5)
        assertEquals(15, SceneGraph.find(scene, LayerId("t"))!!.timing.startFrame)
        scene = Timeline.stretch(scene, LayerId("t"), 2.0)
        assertEquals(2.0, SceneGraph.find(scene, LayerId("t"))!!.timing.stretch, 1e-9)
        val split = Timeline.splitLayerAt(scene, LayerId("t"), 50)
        assertNotNull(SceneGraph.find(split, LayerId("t-b")))
        assertEquals(50, SceneGraph.find(split, LayerId("t"))!!.timing.endFrame)
        assertEquals(scene, Timeline.splitLayerAt(scene, LayerId("t"), 500))
        assertEquals(1, Timeline.activeLayers(scene, 20).size)
        assertEquals(0, Timeline.activeLayers(scene, 5).size)
    }

    @Test fun timecodeAndSnap() {
        assertEquals("00:01:02:15", Timeline.frameToTimecode(30 * 62 + 15, 30))
        assertEquals(30 * 62 + 15, Timeline.timecodeToFrame("00:01:02:15", 30))
        assertEquals(62 * 30 + 15, Timeline.timecodeToFrame("01:02:15", 30))
        assertThrows(IllegalArgumentException::class.java) {
            Timeline.timecodeToFrame("00:00:00:30", 30)
        }
        val scene =
            Scene.reel("s", "S", 150).copy(
                markers = listOf(SceneMarker(75, "mid")),
                layers = listOf(Layers.solid("bg", "BG", 10.0, 10.0, ArgbColor.RED)),
            )
        assertEquals(75, Timeline.snapFrame(scene, 73))
        assertEquals(40, Timeline.snapFrame(scene, 40))
        assertEquals("mid", Timeline.nearestMarker(scene, 70)!!.label)
        assertEquals(1, Timeline.markersInRange(scene, 0, 100).size)
        val withMarker = Timeline.addMarker(scene, SceneMarker(10, "start"))
        assertEquals(10, withMarker.markers[0].frame)
        assertEquals(1, Timeline.removeMarkersAt(withMarker, 10).markers.size)
    }

    @Test fun overlapsGapsRetime() {
        val scene =
            Scene.reel("s", "S", 100).copy(
                layers =
                    listOf(
                        Layers
                            .solid("a", "A", 10.0, 10.0, ArgbColor.RED)
                            .copy(timing = LayerTiming(0, 50)),
                        Layers
                            .solid("b", "B", 10.0, 10.0, ArgbColor.BLUE)
                            .copy(timing = LayerTiming(40, 80)),
                    ),
            )
        assertEquals(1, Timeline.overlappingPairs(scene).size)
        assertEquals(listOf(80 until 100), Timeline.gaps(scene))
        val retimed = Timeline.retime(scene, 2.0)
        assertEquals(200, retimed.durationFrames)
        assertEquals(80, SceneGraph.find(retimed, LayerId("b"))!!.timing.startFrame)
    }

    @Test fun historyUndoRedo() {
        val initial = ScenePresets.titleCard("A", "B", "N")
        val history = SceneHistory(initial)
        assertFalse(history.canUndo())
        val (added, label) =
            SceneCommands.addLayer(
                initial,
                null,
                Layers.badge("extra", "X", 0.0, 0.0),
            )
        SceneCommands.execute(history, added to label)
        assertTrue(history.canUndo())
        assertEquals(label, history.undoLabel())
        history.undo()
        assertEquals(initial, history.current)
        assertTrue(history.canRedo())
        history.redo()
        assertEquals(added, history.current)
        history.undo()
        history.execute(SceneGraph.rename(initial, LayerId("card"), "New"), "Rename")
        assertFalse(history.canRedo())
    }

    @Test fun historyTransactions() {
        val initial = ScenePresets.titleCard("A", "B", "N")
        val history = SceneHistory(initial)
        history.beginTransaction("Drag card")
        repeat(5) { i ->
            history.execute(
                SceneGraph.updateLayer(history.current, LayerId("card")) { it.movedBy(1.0, 0.0) },
                "drag $i",
            )
        }
        history.commitTransaction()
        assertEquals(1, history.undoDepth())
        history.undo()
        assertEquals(initial, history.current)
        history.beginTransaction("Cancel me")
        history.execute(SceneGraph.rename(history.current, LayerId("card"), "X"), "x")
        history.rollbackTransaction()
        assertEquals(initial, history.current)
    }

    @Test fun selection() {
        val scene = ScenePresets.titleCard("A", "B", "N")
        var selection = Selection().select(LayerId("card"))
        assertTrue(selection.contains(LayerId("card")))
        selection = selection.toggle(LayerId("card"))
        assertTrue(selection.isEmpty())
        val texts = Selection().selectByKind(scene, LayerKind.Text)
        assertEquals(2, texts.size())
        val all = Selection().selectAll(scene)
        assertEquals(SceneGraph.count(scene), all.size())
        assertTrue(all.invert(scene).isEmpty())
        val range = Selection().selectRange(scene, LayerId("bg"), LayerId("card"))
        assertTrue(range.size() >= 3)
        assertTrue(Selection(setOf(LayerId("ghost"))).pruned(scene).isEmpty())
        assertEquals(2, texts.layers(scene).size)
    }
}
