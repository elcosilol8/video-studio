package com.rotalex.videostudio.core.engine.scene.ir

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs

class TypesHashTest {
    // ---- Tiempo / ids ----

    @Test fun `fps racional convierte sin deriva`() {
        assertEquals(1.0, Fps.FPS_30.frameToSeconds(Frame(30)), 1e-12)
        assertEquals(Frame(30), Fps.FPS_30.secondsToFrame(1.0))
        assertEquals(Frame(15), Fps.FPS_30.secondsToFrame(0.5))
        // 29.97: 30000 frames = 1001 segundos exactos
        assertEquals(1001.0, Fps.FPS_29_97.frameToSeconds(Frame(30000)), 1e-9)
    }

    @Test fun `frame a muestra de audio exacta`() {
        // 30 fps, 48 kHz: cada frame = 1600 muestras exactas
        assertEquals(1600L, Fps.FPS_30.frameToSample(Frame(1), 48000))
        assertEquals(48000L, Fps.FPS_30.frameToSample(Frame(30), 48000))
        // 29.97 a 48k: frame 1001 cae en 1001*48000*1001/30000 = 1603201.6 -> 1603202
        assertEquals(1603202L, Fps.FPS_29_97.frameToSample(Frame(1001), 48000))
        assertEquals(0L, Fps.FPS_30.frameToSample(Frame(0), 48000))
    }

    @Test fun `rango de frames`() {
        val r = FrameRange.of(10, 5)
        assertEquals(5, r.length)
        assertTrue(Frame(10) in r)
        assertTrue(Frame(14) in r)
        assertFalse(Frame(15) in r)
        assertEquals(Frame(14), r.last)
        assertTrue(r.overlaps(FrameRange.of(14, 10)))
        assertFalse(r.overlaps(FrameRange.of(15, 10)))
        assertEquals(FrameRange.of(12, 3), r.intersect(FrameRange.of(12, 10)))
        assertNull(r.intersect(FrameRange.of(100, 5)))
        assertEquals(listOf(10, 11, 12, 13, 14), r.frames().map { it.index }.toList())
        assertEquals(Frame(14), r.clamp(Frame(99)))
    }

    @Test fun `ids validan`() {
        assertThrows(IllegalArgumentException::class.java) { NodeId("") }
        assertThrows(IllegalArgumentException::class.java) { PortName("1in") }
        assertThrows(IllegalArgumentException::class.java) { PortName("con espacio") }
        assertEquals("in", PortName.IN.value)
    }

    // ---- Valores ----

    @Test fun `color srgb a lineal`() {
        val white = Value.Color.fromSrgbHex(0xFFFFFF)
        assertEquals(1.0, white.r, 1e-12)
        val black = Value.Color.fromSrgbHex(0x000000)
        assertEquals(0.0, black.r, 0.0)
        // 0x80 sRGB ≈ 0.2158 lineal
        val gray = Value.Color.fromSrgbHex(0x808080)
        assertEquals(0.2158, gray.r, 1e-3)
        assertTrue(abs(white.luminance() - 1.0) < 1e-9)
    }

    @Test fun `transform compone e invierte`() {
        val t = Value.Transform.trs(10.0, 20.0, 0.0, 2.0, 2.0)
        assertEquals(Value.Vec2(12.0, 24.0), t.apply(Value.Vec2(1.0, 2.0)))
        val inv = t.inverse()!!
        val back = inv.apply(t.apply(Value.Vec2(3.0, -4.0)))
        assertEquals(3.0, back.x, 1e-9)
        assertEquals(-4.0, back.y, 1e-9)
        assertNull(Value.Transform.scale(0.0).inverse())
        // rotación 90°
        val rot = Value.Transform.rotate(Math.PI / 2)
        val p = rot.apply(Value.Vec2(1.0, 0.0))
        assertEquals(0.0, p.x, 1e-12)
        assertEquals(1.0, p.y, 1e-12)
    }

    @Test fun `lerpValue por tipo`() {
        assertEquals(
            Value.Scalar(5.0),
            lerpValue(Value.Scalar(0.0), Value.Scalar(10.0), 0.5),
        )
        assertNull(lerpValue(Value.Text("a"), Value.Text("b"), 0.5))
        assertNull(lerpValue(Value.Scalar(1.0), Value.Text("b"), 0.5))
        val pose =
            lerpValue(
                Value.Pose(listOf("codo"), doubleArrayOf(0.0)),
                Value.Pose(listOf("codo"), doubleArrayOf(1.0)),
                0.25,
            ) as Value.Pose
        assertEquals(0.25, pose.angle("codo")!!, 1e-12)
    }

    @Test fun `formato numerico canonico`() {
        assertEquals("0", Value.fmt(0.0))
        assertEquals("0", Value.fmt(-0.0))
        assertEquals("1.5", Value.fmt(1.5))
        assertEquals("NaN", Value.fmt(Double.NaN))
        // round-trip exacto
        for (x in listOf(0.1, 1.0 / 3.0, 123456.789, 1e-7, -42.25)) {
            assertEquals(x, Value.fmt(x).toDouble(), 0.0, "round-trip $x")
        }
    }

    // ---- Hash ----

    private fun graphWith(
        paramValue: Double,
        nodePrefix: String = "",
    ): Graph =
        Graph(
            listOf(
                IrNode(
                    NodeId(nodePrefix + "a"),
                    "solid",
                    params = mapOf("color" to Value.Color.BLACK),
                ),
                IrNode(
                    NodeId(nodePrefix + "b"),
                    "blur",
                    inputs = mapOf(PortName.IN to Connection(NodeId(nodePrefix + "a"))),
                    params = mapOf("radius" to Value.Scalar(paramValue)),
                ),
            ),
        )

    @Test fun `hash estable e independiente de ids`() {
        val h1 = CanonicalHash.nodeHashes(graphWith(5.0))
        val h2 = CanonicalHash.nodeHashes(graphWith(5.0, nodePrefix = "x-"))
        assertEquals(h1[NodeId("a")], h2[NodeId("x-a")], "ids no entran en el hash")
        assertEquals(h1[NodeId("b")], h2[NodeId("x-b")])
        assertEquals(64, h1.getValue(NodeId("b")).length, "SHA-256 hex")
    }

    @Test fun `cambiar un ancestro cambia descendientes`() {
        val base = CanonicalHash.nodeHashes(graphWith(5.0))
        val changed = CanonicalHash.nodeHashes(graphWith(6.0))
        assertEquals(base[NodeId("a")], changed[NodeId("a")], "la fuente no cambia")
        assertNotEquals(base[NodeId("b")], changed[NodeId("b")])
    }

    @Test fun `hash sensible a keyframes y easing`() {
        fun g(easing: Easing) =
            Graph(
                listOf(
                    IrNode(
                        NodeId("a"),
                        "card",
                        properties =
                            mapOf(
                                "opacity" to
                                    Property.valueKeys(
                                        listOf(
                                            Keyframe(Frame(0), Value.Scalar(0.0) as Value, easing),
                                            Keyframe(Frame(10), Value.Scalar(1.0) as Value),
                                        ),
                                    ),
                            ),
                    ),
                ),
            )
        assertNotEquals(
            CanonicalHash.nodeHash(g(Easing.Linear), NodeId("a")),
            CanonicalHash.nodeHash(g(Easing.EASE_IN), NodeId("a")),
        )
    }

    @Test fun `hash de composicion incluye fps y tamano`() {
        val g = graphWith(5.0)
        val c1 = Composition(CompId("s"), g, NodeId("b"), Fps.FPS_30, Size.VERTICAL_1080x1920, 90)
        val c2 = Composition(CompId("otra"), g, NodeId("b"), Fps.FPS_30, Size.VERTICAL_1080x1920, 90)
        val c3 = Composition(CompId("s"), g, NodeId("b"), Fps.FPS_60, Size.VERTICAL_1080x1920, 90)
        assertEquals(
            CanonicalHash.compositionHash(c1),
            CanonicalHash.compositionHash(c2),
            "el nombre no afecta píxeles",
        )
        assertNotEquals(CanonicalHash.compositionHash(c1), CanonicalHash.compositionHash(c3))
    }

    @Test fun `clave de frame estatica vs temporal`() {
        assertEquals("abc@static", CanonicalHash.frameKey("abc", Frame(50), false))
        assertEquals("abc@50", CanonicalHash.frameKey("abc", Frame(50), true))
    }

    @Test fun `dependencia temporal transitiva`() {
        val registry =
            NodeKindRegistry(
                listOf(
                    NodeKind("solid"),
                    NodeKind("blur", inputs = listOf(PortDef(PortName.IN, PortType.IMAGE))),
                    NodeKind("card", timeDependent = true),
                ),
            )
        val g =
            Graph(
                listOf(
                    IrNode(NodeId("a"), "solid"),
                    IrNode(
                        NodeId("b"),
                        "blur",
                        inputs = mapOf(PortName.IN to Connection(NodeId("a"))),
                    ),
                    IrNode(NodeId("c"), "card"),
                    IrNode(
                        NodeId("d"),
                        "blur",
                        inputs = mapOf(PortName.IN to Connection(NodeId("c"))),
                    ),
                ),
            )
        val dep = CanonicalHash.timeDependence(g, registry)
        assertEquals(false, dep[NodeId("a")])
        assertEquals(false, dep[NodeId("b")])
        assertEquals(true, dep[NodeId("c")])
        assertEquals(true, dep[NodeId("d")], "hereda de la fuente temporal")
    }

    @Test fun `precomp mapea frames`() {
        val inst = CompInstance(CompId("x"), timeOffset = Frame(10), timeScale = 2.0)
        assertEquals(Frame(0), inst.localFrame(Frame(10)))
        assertEquals(Frame(20), inst.localFrame(Frame(20)))
        assertThrows(IllegalArgumentException::class.java) {
            CompInstance(CompId("x"), timeScale = 0.0)
        }
    }
}
