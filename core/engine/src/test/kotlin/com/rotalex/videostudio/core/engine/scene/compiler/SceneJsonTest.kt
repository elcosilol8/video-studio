package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SceneJsonTest {
    private fun richScene(): SceneDoc =
        scene("rica") {
            fps = Fps.FPS_29_97
            size = Size(1080, 1920)
            durationFrames = 120
            variable("beat", 15.0)
            variable("intensidad", 0.75)
            solid("bg", 0x0A1128)
            card("title", preset = "kinetic") {
                range(0, 120)
                param("seed", 42)
                opacity(0.9)
                position(540.0, 960.0)
            }
            text("sub", "hola \"mundo\"\né", fontSize = 48.0) { range(30, 120) }
            image("foto", asset = "foto.png") {
                range(0, 60)
                enabled = false
            }
            audio("musica", asset = "tema.mp3") { gain(0.8) }
            track("title", "opacity") {
                key(0, 0.0, Easing.EASE_OUT)
                key(15, 1.0, Easing.CubicBezier(0.34, 1.56, 0.64, 1.0))
                hold(90, 1.0)
                key(110, 0.0)
            }
            vec2Track("title", "position") {
                key(0, 540.0, 1200.0, Easing.EASE_OUT)
                key(20, 540.0, 960.0)
            }
            expressionTrack("sub", "opacity", "clamp((frame - 30) / beat, 0, 1)")
            cue(
                "hit",
                frame = 15,
                label = "golpe",
                kind = CueKind.AUDIO_HIT,
                payload = mapOf("sfx" to "whoosh"),
            )
            cue("fin", frame = 110, label = "cierre")
        }

    @Test fun `round trip completo v3`() {
        val doc = richScene()
        val json = SceneJson.write(doc)
        val result = SceneJson.read(json)
        assertTrue(result.isSuccess, result.diagnostics.render())
        assertEquals(doc, result.doc)
    }

    @Test fun `escritura canonica estable`() {
        val doc = richScene()
        val a = SceneJson.write(doc)
        val b = SceneJson.write(SceneJson.read(a).doc!!)
        assertEquals(a, b, "write(read(write(doc))) == write(doc)")
        assertTrue(a.startsWith("{\"cues\""), "claves ordenadas: $a")
    }

    @Test fun `pretty tambien se lee`() {
        val doc = richScene()
        val pretty = SceneJson.write(doc, pretty = true)
        assertTrue(pretty.contains("\n"))
        assertEquals(doc, SceneJson.read(pretty).doc)
    }

    @Test fun `compila igual tras round trip`() {
        val doc = richScene()
        val restored = SceneJson.read(SceneJson.write(doc)).doc!!
        val a = SceneCompiler.compile(doc).requireCompiled()
        val b = SceneCompiler.compile(restored).requireCompiled()
        assertEquals(a.compositionHash, b.compositionHash)
    }

    @Test fun `migracion v1 completa`() {
        val v1 =
            """
            {
              "version": 1,
              "name": "legado",
              "fps": 29.97,
              "width": 1080,
              "height": 1920,
              "duration": 90,
              "layers": [
                {"name": "bg", "kind": "solid", "start": 0, "end": 90,
                 "params": {"color": "#0A1128"}},
                {"name": "title", "kind": "card", "start": 0, "end": 90,
                 "params": {"preset": "kinetic", "seed": "7"}}
              ]
            }
            """.trimIndent()
        val result = SceneJson.read(v1)
        assertTrue(result.isSuccess, result.diagnostics.render())
        val doc = result.doc!!
        assertEquals("legado", doc.name)
        assertEquals(Fps.FPS_29_97, doc.fps)
        assertEquals(Size(1080, 1920), doc.size)
        assertEquals(90, doc.durationFrames)
        assertEquals(2, doc.layers.size)
        val bg = doc.layer(LayerId("bg"))!!
        val color = bg.params["color"] as Value.Color
        assertEquals(Value.Color.fromSrgbHex(0x0A1128), color)
        val title = doc.layer(LayerId("title"))!!
        assertEquals(Value.Text("kinetic"), title.params["preset"])
        assertEquals(Value.Scalar(7.0), title.params["seed"])
        // dos migraciones registradas
        assertEquals(
            2,
            result.diagnostics.all.count { it.code == DiagnosticCode.MIGRATION_APPLIED },
        )
        // y compila
        assertTrue(SceneCompiler.compile(doc).isSuccess)
    }

    @Test fun `migracion v2 a v3`() {
        val v2 =
            """
            {
              "version": 2, "name": "v2",
              "fps": {"num": 30, "den": 1},
              "size": {"width": 1080, "height": 1080},
              "durationFrames": 60,
              "layers": [
                {"id": "bg", "kind": "solid", "range": [0, 60],
                 "params": {"color": {"t": "color", "v": [0, 0, 0, 1]}}}
              ],
              "cues": [{"id": "c1", "frame": 10, "label": "marca"}]
            }
            """.trimIndent()
        val result = SceneJson.read(v2)
        assertTrue(result.isSuccess, result.diagnostics.render())
        val doc = result.doc!!
        assertTrue(doc.tracks.isEmpty())
        assertTrue(doc.variables.isEmpty())
        assertTrue(doc.layers[0].enabled)
        assertEquals(CueKind.MARKER, doc.cues[0].kind)
        assertEquals(
            1,
            result.diagnostics.all.count { it.code == DiagnosticCode.MIGRATION_APPLIED },
        )
    }

    @Test fun `sin version se asume v1 con aviso`() {
        val result =
            SceneJson.read(
                """{"name":"x","fps":30,"width":100,"height":100,"duration":10,"layers":[]}""",
            )
        assertTrue(result.diagnostics.has(DiagnosticCode.SCHEMA_VERSION_UNKNOWN))
    }

    @Test fun `version futura rechazada`() {
        val result = SceneJson.read("""{"version": 99, "name": "futuro"}""")
        assertFalse(result.isSuccess)
        assertTrue(result.diagnostics.has(DiagnosticCode.SCHEMA_VERSION_UNKNOWN))
    }

    @Test fun `json roto y campos mal tipados`() {
        assertTrue(SceneJson.read("{roto").diagnostics.has(DiagnosticCode.JSON_PARSE))
        val bad =
            SceneJson.read(
                """{"version":3,"name":123,"fps":{"num":"treinta","den":1},
                "size":{"width":1080,"height":1920},"durationFrames":90,
                "layers":[],"tracks":[],"cues":[],"variables":{}}""",
            )
        assertFalse(bad.isSuccess)
        assertTrue(
            bad.diagnostics.has(DiagnosticCode.SCHEMA_FIELD_TYPE),
            bad.diagnostics.render(),
        )
    }

    @Test fun `easing desconocido en track serializado`() {
        val doc = richScene()
        val json = SceneJson.write(doc).replace("ease-out-cubic", "ease-inventado")
        val result = SceneJson.read(json)
        assertFalse(result.isSuccess)
        assertTrue(
            result.diagnostics.has(DiagnosticCode.EASING_UNKNOWN),
            result.diagnostics.render(),
        )
    }

    @Test fun `valores tipados round trip`() {
        val bag = DiagnosticBag()
        val values =
            listOf<Value>(
                Value.Scalar(1.5),
                Value.Vec2(1.0, 2.0),
                Value.Vec3(1.0, 2.0, 3.0),
                Value.Color(0.1, 0.2, 0.3, 0.4),
                Value.Transform(1.0, 0.0, 0.0, 1.0, 5.0, 6.0),
                Value.Text("hola"),
                Value.Bool(true),
                Value.ImageRef("a.png", Size(100, 200)),
                Value.MaskRef("m.png", Size(100, 200)),
                Value.AudioRef("a.mp3", 48000, 2),
                Value.Pose(listOf("codo", "hombro"), doubleArrayOf(0.5, -0.25)),
            )
        for (v in values) {
            val json = SceneJson.valueToJson(v)
            val back =
                SceneJson.valueFromJson(
                    JsonParser.parse(JsonWriter.write(json, canonical = true)),
                    bag,
                )
            assertEquals(v, back, "round-trip de $v")
        }
        assertTrue(bag.isEmpty, bag.render())
    }

    @Test fun `tipo de valor desconocido diagnosticado`() {
        val bag = DiagnosticBag()
        val v =
            SceneJson.valueFromJson(
                JsonParser.parse("""{"t":"inventado","v":1}"""),
                bag,
            )
        assertNull(v)
        assertTrue(bag.has(DiagnosticCode.SCHEMA_FIELD_TYPE))
    }

    @Test fun `tracks de color texto bool round trip`() {
        val valid =
            SceneDoc(
                name = "tracks",
                durationFrames = 60,
                layers =
                    listOf(
                        LayerDoc(
                            LayerId("t"),
                            "text",
                            FrameRange.of(0, 60),
                            params = mapOf("text" to Value.Text("x")),
                        ),
                        LayerDoc(LayerId("s"), "solid", FrameRange.of(0, 60)),
                    ),
                tracks =
                    listOf(
                        TrackDoc(
                            TrackId("c1"),
                            LayerId("s"),
                            "opacity",
                            TrackSource.ColorKeys(listOf(Keyframe(Frame(0), Value.Color.BLACK))),
                        ),
                        TrackDoc(
                            TrackId("t1"),
                            LayerId("t"),
                            "opacity",
                            TrackSource.TextKeys(listOf(Keyframe(Frame(0), "a"), Keyframe(Frame(10), "b"))),
                        ),
                        TrackDoc(
                            TrackId("b1"),
                            LayerId("t"),
                            "scale",
                            TrackSource.BoolKeys(listOf(Keyframe(Frame(0), true))),
                        ),
                        TrackDoc(
                            TrackId("k1"),
                            LayerId("t"),
                            "rotation",
                            TrackSource.Constant(Value.Scalar(1.5)),
                        ),
                    ),
            )
        val restored = SceneJson.read(SceneJson.write(valid))
        assertTrue(restored.isSuccess, restored.diagnostics.render())
        assertEquals(valid, restored.doc)
    }
}
