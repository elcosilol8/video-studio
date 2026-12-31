package com.rotalex.videostudio.core.engine.layers
import com.rotalex.videostudio.core.engine.raster.ArgbColor
import com.rotalex.videostudio.core.engine.raster.Rect
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SceneGraphInvalidationTest {
    private fun sample(): Scene =
        Scene.reel("s", "S").copy(
            layers =
                listOf(
                    Layers.solid("bg", "BG", 1080.0, 1920.0, ArgbColor.BLACK),
                    Layers.group(
                        "g",
                        "Group",
                        listOf(
                            Layers.text("t1", "T1", "Uno", 0.0, 0.0),
                            Layers.text("t2", "T2", "Dos", 0.0, 50.0),
                        ),
                    ),
                    Layers.card("card", "Card", 90.0, 400.0, 900.0, 500.0),
                ),
        )

    @Test fun flattenFindPath() {
        val scene = sample()
        assertEquals(5, SceneGraph.count(scene))
        assertEquals(1, SceneGraph.maxDepth(scene))
        assertNotNull(SceneGraph.find(scene, LayerId("t1")))
        assertNull(SceneGraph.find(scene, LayerId("nope")))
        assertEquals(LayerId("g"), SceneGraph.parentOf(scene, LayerId("t1")))
        assertEquals(listOf(LayerId("g"), LayerId("t1")), SceneGraph.pathTo(scene, LayerId("t1")))
        assertEquals(setOf(LayerId("t1"), LayerId("t2")), SceneGraph.descendants(scene, LayerId("g")))
        assertEquals(2, SceneGraph.findByKind(scene, LayerKind.Text).size)
        assertEquals(4, SceneGraph.leaves(scene).size)
    }

    @Test fun addRemoveUpdate() {
        val scene = sample()
        val added =
            SceneGraph.addLayer(
                scene,
                LayerId("g"),
                Layers.badge("b", "NEW", 0.0, 0.0),
            )
        assertEquals(6, SceneGraph.count(added))
        assertEquals(5, SceneGraph.count(scene)) // immutable
        assertThrows(IllegalArgumentException::class.java) {
            SceneGraph.addLayer(scene, null, Layers.solid("bg", "Dup", 10.0, 10.0, ArgbColor.RED))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SceneGraph.addLayer(scene, LayerId("t1"), Layers.badge("b2", "X", 0.0, 0.0))
        }
        val removed = SceneGraph.removeLayer(added, LayerId("g"))
        assertEquals(2, SceneGraph.count(removed))
        val renamed = SceneGraph.rename(scene, LayerId("t1"), "Renamed")
        assertEquals("Renamed", SceneGraph.find(renamed, LayerId("t1"))!!.name)
        val hidden = SceneGraph.setVisible(scene, LayerId("t1"), false)
        assertFalse(SceneGraph.find(hidden, LayerId("t1"))!!.visible)
    }

    @Test fun moveAndReorder() {
        val scene = sample()
        val moved = SceneGraph.moveLayer(scene, LayerId("t1"), null)
        assertNull(SceneGraph.parentOf(moved, LayerId("t1")))
        assertThrows(IllegalArgumentException::class.java) {
            SceneGraph.moveLayer(scene, LayerId("g"), LayerId("g"))
        }
        val nested =
            SceneGraph.addLayer(
                scene,
                LayerId("g"),
                Layers.group("inner", "Inner", emptyList()),
            )
        assertThrows(IllegalArgumentException::class.java) {
            SceneGraph.moveLayer(nested, LayerId("g"), LayerId("inner"))
        }
        val forward = SceneGraph.bringForward(scene, LayerId("bg"))
        assertEquals(LayerId("g"), forward.layers[0].id)
        val back = SceneGraph.sendBackward(scene, LayerId("card"))
        assertEquals(LayerId("card"), back.layers[1].id)
        val noop = SceneGraph.bringForward(scene, LayerId("card"))
        assertEquals(scene.layers.map { it.id }, noop.layers.map { it.id })
    }

    @Test fun duplicate() {
        val scene = sample()
        val dup = SceneGraph.duplicateLayer(scene, LayerId("g"))
        assertEquals(8, SceneGraph.count(dup))
        assertNotNull(SceneGraph.find(dup, LayerId("g-copy")))
        assertNotNull(SceneGraph.find(dup, LayerId("t1-copy")))
        val dup2 = SceneGraph.duplicateLayer(dup, LayerId("g"))
        assertNotNull(SceneGraph.find(dup2, LayerId("g-copy2")))
    }

    @Test fun diffAndHashes() {
        val scene = sample()
        assertTrue(SceneGraph.diff(scene, scene).isEmpty())
        val changed = SceneGraph.setOpacity(scene, LayerId("t1"), 0.5)
        val diff = SceneGraph.diff(scene, changed)
        assertTrue(LayerId("t1") in diff.changed)
        assertTrue(LayerId("g") in diff.changed) // ancestor hash propagates
        assertTrue(LayerId("bg") in diff.unchanged)
        val added = SceneGraph.addLayer(scene, null, Layers.badge("b", "X", 0.0, 0.0))
        assertEquals(setOf(LayerId("b")), SceneGraph.diff(scene, added).added)
        assertEquals(Invalidation.sceneHash(scene), Invalidation.sceneHash(sample()))
        assertNotEquals(Invalidation.sceneHash(scene), Invalidation.sceneHash(changed))
        // Name does not affect pixel hash.
        val renamed = SceneGraph.rename(scene, LayerId("t1"), "Other")
        assertEquals(Invalidation.sceneHash(scene), Invalidation.sceneHash(renamed))
    }

    @Test fun invalidationEngine() {
        val scene = sample()
        val clean = InvalidationEngine.compute(scene, scene, 0)
        assertTrue(clean.isClean())
        val changed = SceneGraph.updateLayer(scene, LayerId("card")) { it.movedBy(20.0, 0.0) }
        val result = InvalidationEngine.compute(scene, changed, 0)
        assertFalse(result.fullRedraw)
        assertTrue(LayerId("card") in result.changedLayerIds)
        assertTrue(result.dirtyRects.isNotEmpty())
        assertTrue(result.dirtyFraction(1080, 1920) < 1.0)
        val resized = scene.copy(width = 720)
        assertTrue(InvalidationEngine.compute(scene, resized, 0).fullRedraw)
        val withAdjustment =
            SceneGraph.addLayer(
                scene,
                null,
                Layers.adjustment("adj", "Adj", listOf(EffectInstance.saturation("s", 1.2))),
            )
        assertTrue(InvalidationEngine.compute(scene, withAdjustment, 0).fullRedraw)
    }

    @Test fun dirtyTrackerAndCache() {
        val scene = sample()
        val tracker = DirtyTracker()
        assertFalse(tracker.isDirty())
        tracker.markDirty(LayerId("t1"), Rect(0.0, 0.0, 100.0, 40.0))
        tracker.propagateToAncestors(scene)
        assertTrue(LayerId("g") in tracker.dirtyLayerIds())
        val rects = tracker.consume()
        assertEquals(1, rects!!.size)
        assertFalse(tracker.isDirty())
        tracker.markFullRedraw()
        assertNull(tracker.consume())
        val cache = LayerRenderCache<String>(capacity = 2)
        val key = Invalidation.cacheKey(scene, SceneGraph.find(scene, LayerId("card"))!!, 0)
        var computes = 0
        assertEquals(
            "v",
            cache.getOrPut(key) {
                computes++
                "v"
            },
        )
        assertEquals(
            "v",
            cache.getOrPut(key) {
                computes++
                "other"
            },
        )
        assertEquals(1, computes)
        assertEquals(1, cache.hits)
        assertEquals(1, cache.misses)
        cache.invalidateLayer(LayerId("card"))
        assertEquals(0, cache.size())
    }
}
