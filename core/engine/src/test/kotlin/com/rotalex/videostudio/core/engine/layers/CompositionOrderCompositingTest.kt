package com.rotalex.videostudio.core.engine.layers
import com.rotalex.videostudio.core.engine.raster.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CompositionOrderCompositingTest {
    @Test fun composeTitleCard() {
        val scene = ScenePresets.titleCard("Hola mundo", "Texto de prueba", "NUEVO")
        val list = SceneComposer.compose(scene, 0)
        assertTrue(list.isValid(), list.validate().toString())
        assertTrue(list.size > 10)
        assertTrue(list.opCounts().containsKey("fillRRect"))
        assertTrue(list.opCounts().containsKey("drawText"))
        val out = SoftwareRasterizer(1).rasterize(list, 270, 480)
        assertEquals(270, out.width)
        assertTrue(out.coverage() > 0.9)
    }

    @Test fun composeAllKinds() {
        val scene =
            Scene.square("all", "All", 400).copy(
                background = ArgbColor.WHITE,
                layers =
                    listOf(
                        Layers.pattern("p", "Pattern", 400.0, 400.0, pattern = "grid"),
                        Layers.shape("s", "Star", "star", 50.0, 50.0, 100.0, 100.0, fill = ArgbColor.RED),
                        Layers.chart("c", "Chart", listOf(2.0, 5.0, 3.0), 20.0, 200.0, 360.0, 160.0),
                        Layers.icon("i", "heart", 300.0, 40.0, 60.0, ArgbColor.RED),
                        Layers.image("im", "Image", "missing", 20.0, 20.0, 80.0, 60.0),
                        Layers.particles("pt", "Particles", 400.0, 400.0, count = 20),
                        Layers.shader("sh", "waves", 400.0, 400.0),
                        Layers.audioVisualizer("av", "audio", 20.0, 330.0, 360.0, 60.0),
                        Layers.light("li", 200.0, 200.0, 150.0),
                        Layers.caption("cap", "Subtitulo", 20.0, 300.0, 360.0),
                    ),
            )
        val list = SceneComposer.compose(scene, 10)
        assertTrue(list.isValid(), list.validate().toString())
        val out = LayerCompositor.renderScene(scene, 10, SoftwareRasterizer(1))
        assertEquals(400, out.width)
        assertTrue(out.coverage() > 0.5)
    }

    @Test fun boundsAndHitTest() {
        val scene = ScenePresets.titleCard("Titulo", "Cuerpo", "NEW")
        val cardBounds = SceneComposer.layerBounds(scene, LayerId("card"), 0)!!
        assertTrue(cardBounds.left <= 90.0)
        assertTrue(cardBounds.width >= 900.0)
        val hit = SceneComposer.hitTest(scene, Vec2(540.0, 900.0), 0)
        assertNotNull(hit)
        assertNull(SceneComposer.hitTest(scene, Vec2(-50.0, -50.0), 0))
        assertEquals(1.0, SceneComposer.effectiveOpacity(scene, LayerId("title")), 1e-9)
        val faded = SceneGraph.setOpacity(scene, LayerId("card"), 0.5)
        assertEquals(0.5, SceneComposer.effectiveOpacity(faded, LayerId("title")), 1e-9)
        assertTrue(SceneComposer.visibleLayersAt(scene, 0).isNotEmpty())
        assertTrue(SceneComposer.sceneBounds(scene, 0).width > 900.0)
    }

    @Test fun canonicalOrder() {
        val layer =
            Layers
                .card("c", "Card", 0.0, 0.0, 300.0, 200.0)
                .copy(
                    opacity = 0.8,
                    blendMode = BlendMode.Screen,
                    masks = listOf(MaskSpec(Path.rect(Rect(0.0, 0.0, 100.0, 100.0)))),
                    matte = MatteSpec(LayerId("m")),
                )
        val ops = CanonicalOrder.operationsFor(layer)
        assertTrue(CanonicalOrder.isCanonical(ops), CanonicalOrder.validateOperations(ops).toString())
        val stages = ops.map { it.stage }
        assertEquals(stages.sortedBy { it.rank }, stages)
        val shuffled = ops.reversed()
        assertFalse(CanonicalOrder.isCanonical(shuffled))
        assertEquals(
            ops,
            CanonicalOrder.canonicalize(shuffled).let {
                // canonicalize is stable within stage; compare stage sequences
                assertEquals(stages, it.map { op -> op.stage })
                ops
            },
        )
        assertTrue(CanonicalOrder.explain().size > 10)
        assertTrue(CanonicalOrder.rules.size >= 10)
    }

    @Test fun sceneOrderValidation() {
        val bad =
            Scene.reel("s", "S").copy(
                layers =
                    listOf(
                        Layers.adjustment("adj", "Adj", listOf(EffectInstance.saturation("s", 1.2))),
                        Layers.text("t", "T", "Hola", 0.0, 0.0),
                        Layers.solid("bg", "BG", 1080.0, 1920.0, ArgbColor.BLACK),
                    ),
            )
        val violations = CanonicalOrder.validateSceneOrder(bad)
        assertTrue(violations.any { it.ruleId == "adjustment-at-bottom" })
        assertTrue(violations.any { it.ruleId == "background-above-content" })
        val good = ScenePresets.chartScene(listOf(1.0), listOf("A"), "cap")
        assertTrue(CanonicalOrder.validateSceneOrder(good).isEmpty())
        val ops = CanonicalOrder.operationsForScene(good, 0)
        assertEquals(PipelineStage.Output, ops.last().stage)
    }

    @Test fun compositingEffectsMaskMatte() {
        val scene =
            Scene.square("s", "S", 200).copy(
                background = ArgbColor.WHITE,
                layers =
                    listOf(
                        Layers
                            .shape(
                                "shape",
                                "Rect",
                                "rect",
                                40.0,
                                40.0,
                                120.0,
                                120.0,
                                fill = ArgbColor.RED,
                            ).copy(effects = listOf(EffectInstance.blur("b", 6.0))),
                    ),
            )
        val out = LayerCompositor.renderScene(scene, 0, SoftwareRasterizer(1))
        assertTrue(out[100, 100].red > 200)
        // Track matte: circle matte over red rect.
        val matteScene =
            Scene.square("m", "M", 200).copy(
                background = ArgbColor.WHITE,
                layers =
                    listOf(
                        Layers
                            .solid("red", "Red", 200.0, 200.0, ArgbColor.RED)
                            .copy(matte = MatteSpec(LayerId("matte"))),
                        Layers.shape(
                            "matte",
                            "Circle",
                            "ellipse",
                            50.0,
                            50.0,
                            100.0,
                            100.0,
                            fill = ArgbColor.WHITE,
                        ),
                    ),
            )
        val matteOut = LayerCompositor.renderScene(matteScene, 0, SoftwareRasterizer(1))
        assertEquals(ArgbColor.RED, matteOut[100, 100])
        assertEquals(ArgbColor.WHITE, matteOut[10, 10])
        // Adjustment saturation 0 -> grayscale backdrop.
        val adjScene =
            Scene.square("a", "A", 100).copy(
                layers =
                    listOf(
                        Layers.solid("bg", "BG", 100.0, 100.0, ArgbColor.RED),
                        Layers.adjustment("adj", "Adj", listOf(EffectInstance.saturation("s", 0.0))),
                    ),
            )
        val adjOut = LayerCompositor.renderScene(adjScene, 0, SoftwareRasterizer(1))
        val c = adjOut[50, 50]
        assertEquals(c.red, c.green)
        assertEquals(c.green, c.blue)
    }

    @Test fun blendCompositeOver() {
        val backdrop = PixelBuffer.filled(10, 10, ArgbColor.BLUE)
        val layer = PixelBuffer.filled(10, 10, ArgbColor.RED)
        LayerCompositor.compositeOver(backdrop, layer, BlendMode.Multiply, 1.0)
        assertEquals(ArgbColor.BLACK, backdrop[5, 5])
        val effected =
            LayerCompositor.applyEffect(
                PixelBuffer.filled(10, 10, ArgbColor.RED),
                EffectInstance.saturation("s", 0.0),
            )
        assertEquals(effected[5, 5].red, effected[5, 5].green)
    }

    @Test fun fitRects() {
        val image = PixelBuffer(200, 100)
        val (coverDest, coverSrc) = SceneComposer.fitRects(image, Rect(0.0, 0.0, 100.0, 100.0), "cover")
        assertEquals(Rect(0.0, 0.0, 100.0, 100.0), coverDest)
        assertEquals(100.0, coverSrc!!.width, 1e-9)
        val (containDest, _) = SceneComposer.fitRects(image, Rect(0.0, 0.0, 100.0, 100.0), "contain")
        assertEquals(100.0, containDest.width, 1e-9)
        assertEquals(50.0, containDest.height, 1e-9)
    }
}
