package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CompilerTest {
    private fun basicScene(): SceneDoc =
        scene("intro") {
            fps = Fps.FPS_30
            durationFrames = 90
            solid("bg", 0x0A1128)
            card("title", preset = "kinetic-title") { range(0, 90) }
            track("title", "opacity") {
                key(0, 0.0, Easing.EASE_OUT)
                key(15, 1.0)
            }
            cue("hit", frame = 15, label = "entra título", kind = CueKind.AUDIO_HIT)
        }

    @Test fun `escena basica compila con cadena z y compuertas`() {
        val result = SceneCompiler.compile(basicScene())
        assertTrue(result.isSuccess, result.diagnostics.render())
        val c = result.requireCompiled()
        // bg, bg#gate, title, title#gate, title#comp
        assertEquals(5, c.graph.size)
        assertEquals(NodeId("title#comp"), c.videoOutput)
        assertNull(c.audioOutput)
        assertEquals(NodeId("title#gate"), c.layerOutputs[LayerId("title")])
        // topo: fuentes antes que consumidores
        val topo = c.topoOrder.map { it.value }
        assertTrue(topo.indexOf("bg") < topo.indexOf("bg#gate"))
        assertTrue(topo.indexOf("title#gate") < topo.indexOf("title#comp"))
    }

    @Test fun `propiedad animada evaluable tras compilar`() {
        val c = SceneCompiler.compile(basicScene()).requireCompiled()
        val registry = BuiltinKinds.registry()
        val at0 = c.propertyAt(LayerId("title"), "opacity", Frame(0), registry) as Value.Scalar
        val at15 = c.propertyAt(LayerId("title"), "opacity", Frame(15), registry) as Value.Scalar
        val at7 = c.propertyAt(LayerId("title"), "opacity", Frame(7), registry) as Value.Scalar
        assertEquals(0.0, at0.x, 1e-12)
        assertEquals(1.0, at15.x, 1e-12)
        assertTrue(at7.x > 0.5, "ease-out: a mitad de camino ya pasó la mitad")
        // default sin track
        val scale = c.propertyAt(LayerId("title"), "scale", Frame(0), registry) as Value.Scalar
        assertEquals(1.0, scale.x, 0.0)
    }

    @Test fun `hash determinista entre compilaciones`() {
        val a = SceneCompiler.compile(basicScene()).requireCompiled()
        val b = SceneCompiler.compile(basicScene()).requireCompiled()
        assertEquals(a.compositionHash, b.compositionHash)
        assertEquals(a.nodeHashes, b.nodeHashes)
    }

    @Test fun `cambiar un keyframe cambia el hash de composicion`() {
        val changed =
            scene("intro") {
                durationFrames = 90
                solid("bg", 0x0A1128)
                card("title", preset = "kinetic-title")
                track("title", "opacity") {
                    key(0, 0.0)
                    key(20, 1.0)
                }
            }
        val a = SceneCompiler.compile(basicScene()).requireCompiled()
        val b = SceneCompiler.compile(changed).requireCompiled()
        assertNotEquals(a.compositionHash, b.compositionHash)
        // el fondo no cambió: su hash se comparte (CAS)
        assertEquals(a.nodeHash(NodeId("bg")), b.nodeHash(NodeId("bg")))
    }

    @Test fun `layer consumido explicitamente no entra en cadena z`() {
        val doc =
            scene("fx") {
                durationFrames = 60
                image("foto", asset = "foto.png")
                blur("fotoBlur", fromLayer = "foto") { property("radius", 8.0) }
            }
        val c = SceneCompiler.compile(doc).requireCompiled()
        // foto, foto#gate, fotoBlur, fotoBlur#gate; sin composite
        assertEquals(4, c.graph.size)
        assertEquals(NodeId("fotoBlur#gate"), c.videoOutput)
        val blurNode = c.graph.node(NodeId("fotoBlur"))!!
        assertEquals(NodeId("foto#gate"), blurNode.inputs[PortName.IN]?.source)
    }

    @Test fun `audio se mezcla aparte`() {
        val doc =
            scene("conAudio") {
                durationFrames = 90
                solid("bg", 0x000000)
                audio("musica", asset = "tema.mp3")
                audio("voz", asset = "voz.wav") { range(10, 80) }
            }
        val result = SceneCompiler.compile(doc)
        assertTrue(result.isSuccess, result.diagnostics.render())
        assertFalse(
            result.diagnostics.has(DiagnosticCode.UNREACHABLE_NODE),
            "el audio cuelga de su salida, no es inalcanzable",
        )
        val c = result.requireCompiled()
        assertEquals(NodeId("voz#mix"), c.audioOutput)
        assertEquals(NodeId("bg#gate"), c.videoOutput)
    }

    @Test fun `errores acumulados no lanzan`() {
        val doc =
            scene("roto") {
                durationFrames = 90
                layer("x", "kindInventado")
                card("title", preset = "p")
                card("title", preset = "p") // duplicado
                track("fantasma", "opacity") { key(0, 0.0) }
                track("title", "propiedadInventada") { key(0, 0.0) }
                cue("tarde", frame = 500, label = "fuera")
            }
        val result = SceneCompiler.compile(doc)
        assertFalse(result.isSuccess)
        assertNull(result.compiled)
        val bag = result.diagnostics
        assertTrue(bag.has(DiagnosticCode.UNKNOWN_KIND), bag.render())
        assertTrue(bag.has(DiagnosticCode.DUPLICATE_LAYER), bag.render())
        assertTrue(bag.has(DiagnosticCode.TRACK_TARGET_MISSING), bag.render())
        assertTrue(bag.has(DiagnosticCode.UNKNOWN_PROPERTY), bag.render())
        assertTrue(bag.has(DiagnosticCode.CUE_OUTSIDE_DURATION), bag.render())
    }

    @Test fun `tipo de track incompatible`() {
        val doc =
            scene("tipos") {
                durationFrames = 30
                card("c", preset = "p")
                vec2Track("c", "opacity") { key(0, 0.0, 0.0) } // opacity es escalar
            }
        val result = SceneCompiler.compile(doc)
        assertTrue(
            result.diagnostics.has(DiagnosticCode.TRACK_TYPE_MISMATCH),
            result.diagnostics.render(),
        )
    }

    @Test fun `expresion con variable desconocida y sintaxis rota`() {
        val doc =
            scene("expr") {
                durationFrames = 30
                variable("beat", 15.0)
                card("c", preset = "p")
                expressionTrack("c", "opacity", "frame / beat")
                expressionTrack("c", "scale", "frame / otra")
                expressionTrack("c", "rotation", "frame +")
            }
        val result = SceneCompiler.compile(doc)
        assertTrue(
            result.diagnostics.has(DiagnosticCode.UNKNOWN_VARIABLE),
            result.diagnostics.render(),
        )
        assertTrue(
            result.diagnostics.has(DiagnosticCode.EXPRESSION_PARSE),
            result.diagnostics.render(),
        )
    }

    @Test fun `expresion valida evalua con variables de escena`() {
        val doc =
            scene("expr2") {
                durationFrames = 90
                variable("beat", 15.0)
                card("c", preset = "p")
                expressionTrack("c", "opacity", "clamp(frame / beat, 0, 1)")
            }
        val c = SceneCompiler.compile(doc).requireCompiled()
        val registry = BuiltinKinds.registry()
        val v = c.propertyAt(LayerId("c"), "opacity", Frame(30), registry) as Value.Scalar
        assertEquals(1.0, v.x, 1e-12)
        val v2 = c.propertyAt(LayerId("c"), "opacity", Frame(7), registry) as Value.Scalar
        assertEquals(7.0 / 15.0, v2.x, 1e-12)
    }

    @Test fun `tracks disjuntos se fusionan, solapados no`() {
        val ok =
            scene("fusion") {
                durationFrames = 90
                card("c", preset = "p")
                track("c", "opacity", range = FrameRange.of(0, 30)) {
                    key(0, 0.0)
                    key(15, 1.0)
                }
                track("c", "opacity", range = FrameRange.of(60, 30)) {
                    key(60, 1.0)
                    key(75, 0.0)
                }
            }
        val c = SceneCompiler.compile(ok)
        assertTrue(c.isSuccess, c.diagnostics.render())
        val registry = BuiltinKinds.registry()
        val compiled = c.requireCompiled()
        val mid = compiled.propertyAt(LayerId("c"), "opacity", Frame(45), registry) as Value.Scalar
        assertEquals(1.0, mid.x, 1e-12, "entre tracks vale el último keyframe")

        val bad =
            scene("solape") {
                durationFrames = 90
                card("c", preset = "p")
                track("c", "opacity") { key(0, 0.0) }
                track("c", "opacity") { key(10, 1.0) }
            }
        val result = SceneCompiler.compile(bad)
        assertTrue(
            result.diagnostics.has(DiagnosticCode.TRACK_OVERLAP),
            result.diagnostics.render(),
        )
    }

    @Test fun `entrada requerida y tipo de puerto en layers`() {
        val doc =
            scene("puertos") {
                durationFrames = 30
                solid("bg", 0x000000)
                layer("b", "blur") // sin input
                audio("a", asset = "x.mp3")
                layer("m", "matte") {
                    from("bg")
                    matte("a")
                } // audio como máscara
            }
        val result = SceneCompiler.compile(doc)
        assertTrue(
            result.diagnostics.has(DiagnosticCode.MISSING_REQUIRED_INPUT),
            result.diagnostics.render(),
        )
        assertTrue(
            result.diagnostics.has(DiagnosticCode.TYPE_MISMATCH),
            result.diagnostics.render(),
        )
    }

    @Test fun `parametro fuera de rango y enum invalido`() {
        val doc =
            scene("params") {
                durationFrames = 30
                text("t", "hola", fontSize = 5000.0) { param("align", "diagonal") }
            }
        val result = SceneCompiler.compile(doc)
        assertTrue(
            result.diagnostics.has(DiagnosticCode.PARAM_OUT_OF_RANGE),
            result.diagnostics.render(),
        )
    }

    @Test fun `escena vacia y sin visuales`() {
        val empty = scene("vacia") { durationFrames = 30 }
        assertTrue(SceneCompiler.compile(empty).diagnostics.has(DiagnosticCode.EMPTY_SCENE))
        val onlyAudio =
            scene("soloAudio") {
                durationFrames = 30
                audio("a", asset = "x.mp3")
            }
        assertTrue(SceneCompiler.compile(onlyAudio).diagnostics.has(DiagnosticCode.EMPTY_SCENE))
    }

    @Test fun `layer deshabilitado se excluye y track avisa`() {
        val doc =
            scene("disabled") {
                durationFrames = 30
                solid("bg", 0x000000)
                card("off", preset = "p") { enabled = false }
                track("off", "opacity") { key(0, 0.0) }
            }
        val result = SceneCompiler.compile(doc)
        assertTrue(result.isSuccess, result.diagnostics.render())
        assertTrue(result.diagnostics.has(DiagnosticCode.TRACK_TARGET_MISSING))
        assertNull(result.requireCompiled().graph.node(NodeId("off")))
    }

    @Test fun `nodos necesarios por frame excluyen inactivos`() {
        val doc =
            scene("rangos") {
                durationFrames = 90
                solid("bg", 0x000000)
                card("tarde", preset = "p") { range(60, 90) }
            }
        val c = SceneCompiler.compile(doc).requireCompiled()
        val early = c.nodesNeededAt(Frame(0)).map { it.value }
        assertFalse("tarde" in early, "el subárbol inactivo no se evalúa: $early")
        assertTrue("tarde#gate" in early, "la compuerta sí (transparente)")
        assertTrue("bg" in early)
        val late = c.nodesNeededAt(Frame(70)).map { it.value }
        assertTrue("tarde" in late)
    }

    @Test fun `clave de frame segun dependencia temporal`() {
        val c = SceneCompiler.compile(basicScene()).requireCompiled()
        // bg sólido estático: misma clave en todo frame
        assertEquals(c.frameKey(NodeId("bg"), Frame(0)), c.frameKey(NodeId("bg"), Frame(50)))
        // title es card temporal + opacity animada
        assertNotEquals(c.frameKey(NodeId("title"), Frame(0)), c.frameKey(NodeId("title"), Frame(50)))
        // el composite hereda dependencia
        assertNotEquals(
            c.frameKey(NodeId("title#comp"), Frame(0)),
            c.frameKey(NodeId("title#comp"), Frame(50)),
        )
    }

    @Test fun `matte con mascara de alfa`() {
        val doc =
            scene("matte") {
                durationFrames = 30
                solid("bg", 0x111111)
                image("foto", asset = "f.png")
                layer("mascara", "maskFromAlpha") { from("foto") }
                matte("recorte", fromLayer = "foto", matteLayer = "mascara")
            }
        val result = SceneCompiler.compile(doc)
        assertTrue(result.isSuccess, result.diagnostics.render())
    }

    @Test fun `ciclo entre layers detectado`() {
        val doc =
            scene("ciclo") {
                durationFrames = 30
                layer("a", "blur") { from("b") }
                layer("b", "blur") { from("a") }
            }
        val result = SceneCompiler.compile(doc)
        assertFalse(result.isSuccess)
        assertTrue(
            result.diagnostics.has(DiagnosticCode.CYCLE) ||
                result.diagnostics.has(DiagnosticCode.EMPTY_SCENE),
            result.diagnostics.render(),
        )
    }
}
