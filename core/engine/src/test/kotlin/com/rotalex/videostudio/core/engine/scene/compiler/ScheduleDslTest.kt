package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ScheduleDslTest {
    private fun doc(): SceneDoc =
        scene("plan") {
            durationFrames = 90
            solid("bg", 0x000000) // 0..90
            card("a", preset = "p") { range(0, 30) } // 0..30
            card("b", preset = "p") { range(30, 90) } // 30..90
            text("c", "hola") { range(15, 45) } // 15..45
            cue("c1", frame = 15, label = "uno")
            cue("c2", frame = 30, label = "dos")
            cue("c3", frame = 30, label = "dos bis")
        }

    private fun schedule(): Schedule = SceneCompiler.compile(doc()).requireCompiled().schedule

    @Test fun `layers activos por frame en orden z`() {
        val s = schedule()
        assertEquals(listOf("bg", "a"), s.activeLayerIds(Frame(0)).map { it.value })
        assertEquals(listOf("bg", "a", "c"), s.activeLayerIds(Frame(20)).map { it.value })
        assertEquals(listOf("bg", "b", "c"), s.activeLayerIds(Frame(35)).map { it.value })
        assertEquals(listOf("bg", "b"), s.activeLayerIds(Frame(89)).map { it.value })
        assertTrue(s.isActive(LayerId("a"), Frame(29)))
        assertFalse(s.isActive(LayerId("a"), Frame(30)))
    }

    @Test fun `segmentos de conjunto activo constante`() {
        val segments = schedule().segments()
        assertEquals(
            listOf(0 to 15, 15 to 30, 30 to 45, 45 to 90),
            segments.map { it.range.start.index to it.range.endExclusive.index },
        )
        assertEquals(listOf("bg", "a"), segments[0].activeLayers.map { it.value })
        assertEquals(listOf("bg", "b"), segments[3].activeLayers.map { it.value })
        // cubren toda la duración sin huecos
        assertEquals(90, segments.sumOf { it.length })
    }

    @Test fun `chunks no cruzan segmentos`() {
        val chunks = schedule().chunks(maxChunkFrames = 20)
        assertEquals(90, chunks.sumOf { it.length })
        assertTrue(chunks.all { it.length <= 20 })
        // ningún chunk cruza un corte de segmento
        val cuts = schedule().cutPoints().map { it.index }.toSet()
        for (chunk in chunks) {
            assertFalse(
                cuts.any { it > chunk.start.index && it < chunk.endExclusive.index },
                "chunk $chunk cruza un corte",
            )
        }
    }

    @Test fun `cues ordenados y consultables`() {
        val s = schedule()
        assertEquals(listOf("c2", "c3"), s.cuesAt(Frame(30)).map { it.id.value })
        assertEquals(
            listOf("c1", "c2", "c3"),
            s.cuesBetween(Frame(0), Frame(90)).map { it.id.value },
        )
        assertEquals("c2", s.nextCueAfter(Frame(15))?.id?.value)
        assertEquals("c3", s.previousCueAtOrBefore(Frame(30))?.id?.value)
        assertNull(s.nextCueAfter(Frame(89)))
    }

    @Test fun `indice de cues`() {
        val index = CueIndex(doc().cues)
        assertEquals(3, index.size)
        assertEquals(listOf(Frame(15), Frame(30)), index.frames())
        assertEquals(2, index.at(Frame(30)).size)
        assertTrue(index.at(Frame(31)).isEmpty())
        assertEquals(3, index.between(Frame(0), Frame(90)).size)
    }

    @Test fun `cobertura`() {
        val s = schedule()
        assertEquals(1.0, s.coverage(setOf(LayerId("bg"))), 1e-12)
        assertEquals(30.0 / 90.0, s.coverage(setOf(LayerId("a"))), 1e-12)
    }

    // ---- DSL ----

    @Test fun `dsl atajos y defaults`() {
        val d =
            scene("dsl") {
                fps = Fps.FPS_60
                durationSeconds(2.0)
                solid("bg", 0x112233)
                text("t", "hola", fontSize = 72.0) {
                    from(10, 50)
                    opacity(0.5)
                    position(100.0, 200.0)
                    rotation(90.0)
                }
                cueAtSeconds("medio", 1.0, "mitad")
            }
        assertEquals(120, d.durationFrames)
        val t = d.layer(LayerId("t"))!!
        assertEquals(FrameRange.of(10, 50), t.range)
        assertEquals(Value.Scalar(0.5), t.properties["opacity"])
        assertEquals(Value.Vec2(100.0, 200.0), t.properties["position"])
        val rot = t.properties["rotation"] as Value.Scalar
        assertEquals(Math.PI / 2, rot.x, 1e-12, "rotation del DSL es en grados")
        assertEquals(Frame(60), d.cues[0].frame)
        // bg sin rango = toda la duración
        assertEquals(FrameRange.of(0, 120), d.layer(LayerId("bg"))!!.range)
    }

    @Test fun `dsl ids de track automaticos deterministicos`() {
        val build = {
            scene("x") {
                durationFrames = 30
                card("c", preset = "p")
                track("c", "opacity") { key(0, 0.0) }
                track("c", "scale") { key(0, 1.0) }
            }
        }
        assertEquals(build().tracks.map { it.id }, build().tracks.map { it.id })
        assertEquals(
            2,
            build()
                .tracks
                .map { it.id }
                .distinct()
                .size,
        )
    }

    @Test fun `dsl fade y pulso`() {
        val d =
            scene("x") {
                durationFrames = 90
                card("c", preset = "p")
                track("c", "opacity") { fade(0, 15, 0.0, 1.0, Easing.EASE_OUT) }
                track("c", "scale") { pulse(30, 20, 1.0, 1.2) }
            }
        val c = SceneCompiler.compile(d).requireCompiled()
        val registry = BuiltinKinds.registry()
        val scale40 = c.propertyAt(LayerId("c"), "scale", Frame(40), registry) as Value.Scalar
        assertEquals(1.2, scale40.x, 1e-9)
        val scale50 = c.propertyAt(LayerId("c"), "scale", Frame(50), registry) as Value.Scalar
        assertEquals(1.0, scale50.x, 1e-9)
    }

    @Test fun `validacion estructural del documento`() {
        val d =
            SceneDoc(
                name = "x",
                durationFrames = 30,
                layers =
                    listOf(
                        LayerDoc(LayerId("a"), "solid", FrameRange.of(0, 30)),
                        LayerDoc(LayerId("a"), "solid", FrameRange.of(0, 30)),
                        LayerDoc(LayerId("fuera"), "solid", FrameRange.of(100, 10)),
                    ),
                cues = listOf(CueDoc(CueId("c"), Frame(99), "tarde")),
            )
        val bag = d.validateStructure()
        assertTrue(bag.has(DiagnosticCode.DUPLICATE_LAYER), bag.render())
        assertTrue(bag.has(DiagnosticCode.RANGE_OUTSIDE_DURATION), bag.render())
        assertTrue(bag.has(DiagnosticCode.CUE_OUTSIDE_DURATION), bag.render())
    }

    @Test fun `catalogo builtin completo y coherente`() {
        val registry = BuiltinKinds.registry()
        assertEquals(BuiltinKinds.ALL.size, registry.names().size)
        for (kind in BuiltinKinds.ALL) {
            assertTrue(kind.outputs.isNotEmpty(), kind.name)
            // toda propiedad tiene default del tipo declarado (init lo valida)
            for (prop in kind.properties) {
                assertEquals(prop.type, prop.default.type, "${kind.name}.${prop.name}")
            }
        }
        assertTrue(BuiltinKinds.CARD.opaque, "card es caja negra")
        assertTrue(BuiltinKinds.isVisual(BuiltinKinds.TEXT))
        assertTrue(BuiltinKinds.isAudio(BuiltinKinds.AUDIO))
        assertFalse(BuiltinKinds.isVisual(BuiltinKinds.MASK_FROM_ALPHA))
    }
}
