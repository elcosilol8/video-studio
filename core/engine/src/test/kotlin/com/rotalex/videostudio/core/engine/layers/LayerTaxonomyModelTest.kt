package com.rotalex.videostudio.core.engine.layers
import com.rotalex.videostudio.core.engine.raster.ArgbColor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LayerTaxonomyModelTest {
    @Test fun catalogComplete() {
        val catalog = LayerTaxonomy.catalog()
        assertEquals(LayerKind.entries.size, catalog.size)
        assertTrue(catalog.size >= 25)
        for (spec in catalog) {
            assertTrue(spec.kind.description.isNotBlank(), spec.kind.name)
        }
        assertTrue(LayerTaxonomy.isContainer(LayerKind.Card))
        assertTrue(LayerTaxonomy.isContainer(LayerKind.Group))
        assertFalse(LayerTaxonomy.isContainer(LayerKind.Text))
        assertTrue(LayerTaxonomy.rendersPixels(LayerKind.Card))
        assertFalse(LayerTaxonomy.rendersPixels(LayerKind.Adjustment))
        assertEquals(LayerKind.Card, LayerTaxonomy.parseKind("card"))
        assertNull(LayerTaxonomy.parseKind("nope"))
        assertTrue(
            LayerTaxonomy
                .kindsByCategory(LayerCategory.Background)
                .contains(LayerKind.Gradient),
        )
        assertTrue(LayerTaxonomy.describe(LayerKind.Text).contains("Text"))
    }

    @Test fun schemaValidation() {
        val good = Layers.text("t", "Title", "Hola", 0.0, 0.0)
        assertTrue(
            LayerTaxonomy.validateProps(good).isEmpty(),
            LayerTaxonomy.validateProps(good).toString(),
        )
        val bad = good.withProp("fontSize", LayerValue.Str("big"))
        assertTrue(LayerTaxonomy.validateProps(bad).isNotEmpty())
        val unknown = good.withProp("bogus", LayerValue.Num(1.0))
        assertTrue(LayerTaxonomy.validateProps(unknown).any { it.contains("unknown") })
        val outOfRange =
            Layers
                .progressBar("p", 0.0, 0.0, 100.0, 0.5)
                .withProp("fraction", LayerValue.Num(2.0))
        assertTrue(LayerTaxonomy.validateProps(outOfRange).isNotEmpty())
        val missing = Layer(LayerId("x"), LayerKind.Image, "Img")
        assertTrue(LayerTaxonomy.validateProps(missing).isNotEmpty())
    }

    @Test fun defaultsFromSchema() {
        val card = LayerTaxonomy.createDefault(LayerKind.Card, LayerId("c"))
        assertEquals(320.0, card.propNum("width", 0.0), 1e-9)
        assertTrue(card.propColor("fill", ArgbColor.BLACK) != ArgbColor.BLACK)
        val text = LayerTaxonomy.createDefault(LayerKind.Text, LayerId("t"))
        assertEquals(32.0, text.propNum("fontSize", 0.0), 1e-9)
    }

    @Test fun factoriesProduceValidLayers() {
        val layers =
            listOf(
                Layers.card("a", "Card", 0.0, 0.0, 300.0, 200.0),
                Layers.text("b", "Text", "Hola", 0.0, 0.0),
                Layers.caption("c", "Caption", 0.0, 0.0, 800.0),
                Layers.image("d", "Image", "img-1", 0.0, 0.0, 300.0, 200.0),
                Layers.shape("e", "Shape", "star", 0.0, 0.0, 100.0, 100.0),
                Layers.solid("f", "Solid", 100.0, 100.0, ArgbColor.RED),
                Layers.gradient("g", "Grad", 100.0, 100.0, listOf(ArgbColor.RED, ArgbColor.BLUE)),
                Layers.pattern("h", "Pattern", 100.0, 100.0),
                Layers.particles("i", "Particles", 100.0, 100.0),
                Layers.chart("j", "Chart", listOf(1.0, 2.0), 0.0, 0.0),
                Layers.icon("k", "check", 0.0, 0.0),
                Layers.divider("l", 0.0, 0.0, 200.0),
                Layers.progressBar("m", 0.0, 0.0, 200.0, 0.5),
                Layers.badge("n", "NEW", 0.0, 0.0),
                Layers.lowerThird("o", 0.0, 0.0),
                Layers.light("p", 0.0, 0.0, 200.0),
                Layers.adjustment("q", "Adj", listOf(EffectInstance.saturation("s", 1.2))),
                Layers.video("r", "Video", "vid-1", 1080.0, 1920.0),
                Layers.shader("s", "waves", 1080.0, 1920.0),
                Layers.audioVisualizer("t", "audio-1", 0.0, 0.0),
                Layers.maskLayer("u", 0.0, 0.0, 100.0, 100.0),
                Layers.camera("v"),
                Layers.guide("w", 1080.0, 1920.0),
                Layers.spacer("x"),
                Layers.group("y", "Group", emptyList()),
                Layers.nullObject("z", "Null"),
                Layers.precomp("aa", "Pre", "scene-1"),
            )
        assertEquals(LayerKind.entries.size, layers.map { it.kind }.distinct().size)
        for (layer in layers) {
            val problems = LayerTaxonomy.validateProps(layer)
            assertTrue(problems.isEmpty(), "${layer.kind}: $problems")
        }
    }

    @Test fun timingModel() {
        val timing = LayerTiming(startFrame = 10, endFrame = 40, inPoint = 5, stretch = 2.0)
        assertFalse(timing.isActiveAt(9))
        assertTrue(timing.isActiveAt(10))
        assertTrue(timing.isActiveAt(39))
        assertFalse(timing.isActiveAt(40))
        assertEquals(30, timing.durationFrames(150))
        assertEquals(20.0, timing.localFrame(40), 1e-9)
        assertEquals(0.5, timing.progressAt(25, 150), 1e-9)
        assertEquals(15, timing.shifted(5).startFrame)
    }

    @Test fun scenePresetsValid() {
        val scene = ScenePresets.titleCard("Titulo", "Cuerpo del texto", "NUEVO")
        assertEquals(1080, scene.width)
        assertTrue(scene.isVertical())
        assertTrue(
            SceneValidator.isValid(scene),
            SceneValidator.validate(scene).toString(),
        )
        val chart = ScenePresets.chartScene(listOf(3.0, 7.0, 5.0), listOf("A", "B", "C"), "Datos")
        assertTrue(SceneValidator.isValid(chart), SceneValidator.validate(chart).toString())
        val lower = ScenePresets.lowerThirdScene("Nombre", "Rol")
        assertEquals(1920, lower.width)
        assertEquals(5.0, Scene.reel("r", "R", 150, 30).durationSeconds(), 1e-9)
        assertEquals(30, Scene.reel("r", "R").frameAtSeconds(1.0))
    }

    @Test fun layerValueAccessors() {
        val layer = Layers.card("c", "Card", 10.0, 20.0, 300.0, 200.0)
        assertEquals(300.0, layer.propNum("width", 0.0), 1e-9)
        assertEquals(0.0, layer.propNum("missing", 0.0), 1e-9)
        assertEquals("", layer.propStr("missing"))
        val moved = layer.movedBy(5.0, 5.0)
        assertEquals(15.0, moved.transform.e, 1e-9)
        assertEquals(0.5, layer.withOpacityFactor(0.5).opacity, 1e-9)
        assertThrows(IllegalArgumentException::class.java) {
            layer.copy(opacity = 2.0)
        }
    }
}
