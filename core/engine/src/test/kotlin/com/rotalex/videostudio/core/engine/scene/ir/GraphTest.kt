package com.rotalex.videostudio.core.engine.scene.ir

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GraphTest {
    private fun registry(): NodeKindRegistry =
        NodeKindRegistry(
            listOf(
                NodeKind("src", outputs = listOf(PortDef(PortName.OUT, PortType.IMAGE))),
                NodeKind(
                    "fx",
                    inputs = listOf(PortDef(PortName.IN, PortType.IMAGE)),
                    outputs = listOf(PortDef(PortName.OUT, PortType.IMAGE)),
                    params =
                        listOf(
                            ParamDef("radius", PortType.SCALAR, default = Value.Scalar(0.0), min = 0.0, max = 100.0),
                            ParamDef("mode", PortType.TEXT, allowedValues = setOf("a", "b")),
                        ),
                    properties = listOf(PropertyDef("opacity", PortType.SCALAR, Value.Scalar(1.0))),
                ),
                NodeKind(
                    "mix",
                    inputs =
                        listOf(
                            PortDef(PortName.BASE, PortType.IMAGE),
                            PortDef(PortName.OVER, PortType.IMAGE),
                            PortDef(PortName.MATTE, PortType.MASK, required = false),
                        ),
                    outputs = listOf(PortDef(PortName.OUT, PortType.IMAGE)),
                ),
                NodeKind("maskSrc", outputs = listOf(PortDef(PortName.OUT, PortType.MASK))),
                NodeKind("audioSrc", outputs = listOf(PortDef(PortName.OUT, PortType.AUDIO))),
                NodeKind(
                    "scalarIn",
                    inputs = listOf(PortDef(PortName.IN, PortType.SCALAR)),
                    outputs = listOf(PortDef(PortName.OUT, PortType.SCALAR)),
                ),
            ),
        )

    private fun node(
        id: String,
        kind: String,
        vararg inputs: Pair<String, String>,
    ) = IrNode(
        NodeId(id),
        kind,
        inputs.associate { PortName(it.first) to Connection(NodeId(it.second)) },
    )

    @Test fun `grafo valido sin diagnosticos`() {
        val g = Graph(listOf(node("a", "src"), node("b", "fx", "in" to "a")))
        val bag = g.validate(registry(), NodeId("b"))
        assertTrue(bag.isEmpty, bag.render())
    }

    @Test fun `tipo incompatible detectado`() {
        val g = Graph(listOf(node("a", "audioSrc"), node("b", "fx", "in" to "a")))
        val bag = g.validate(registry())
        assertTrue(bag.has(DiagnosticCode.TYPE_MISMATCH), bag.render())
    }

    @Test fun `coercion mask a image permitida, escalar a vec2 tambien`() {
        assertTrue(PortType.MASK.coercibleTo(PortType.IMAGE))
        assertTrue(PortType.SCALAR.coercibleTo(PortType.VEC2))
        assertFalse(PortType.IMAGE.coercibleTo(PortType.MASK))
        assertFalse(PortType.AUDIO.coercibleTo(PortType.IMAGE))
        val g = Graph(listOf(node("m", "maskSrc"), node("b", "fx", "in" to "m")))
        assertFalse(g.validate(registry()).has(DiagnosticCode.TYPE_MISMATCH))
    }

    @Test fun `entrada requerida ausente`() {
        val g = Graph(listOf(node("b", "fx")))
        assertTrue(g.validate(registry()).has(DiagnosticCode.MISSING_REQUIRED_INPUT))
    }

    @Test fun `puerto desconocido y nodo desconocido y kind desconocido`() {
        val g =
            Graph(
                listOf(
                    node("a", "src"),
                    node("b", "fx", "inventado" to "a", "in" to "fantasma"),
                    node("c", "kindQueNoExiste"),
                ),
            )
        val bag = g.validate(registry())
        assertTrue(bag.has(DiagnosticCode.UNKNOWN_PORT), bag.render())
        assertTrue(bag.has(DiagnosticCode.UNKNOWN_NODE), bag.render())
        assertTrue(bag.has(DiagnosticCode.UNKNOWN_KIND), bag.render())
    }

    @Test fun `ciclo detectado con camino`() {
        val g =
            Graph(
                listOf(
                    node("a", "fx", "in" to "c"),
                    node("b", "fx", "in" to "a"),
                    node("c", "fx", "in" to "b"),
                ),
            )
        val cycle = g.findCycle()
        assertNotNull(cycle)
        assertEquals(cycle!!.first(), cycle.last(), "el camino cierra el ciclo")
        assertTrue(g.validate(registry()).has(DiagnosticCode.CYCLE))
        assertThrows(IllegalArgumentException::class.java) { g.topoOrder() }
    }

    @Test fun `auto bucle`() {
        val g = Graph(listOf(node("a", "fx", "in" to "a")))
        val bag = g.validate(registry())
        assertTrue(bag.has(DiagnosticCode.SELF_LOOP), bag.render())
    }

    @Test fun `topo determinista respeta dependencias`() {
        val g =
            Graph(
                listOf(
                    node("out", "mix", "base" to "a", "over" to "b"),
                    node("b", "fx", "in" to "a"),
                    node("a", "src"),
                    node("z", "src"),
                ),
            )
        val topo = g.topoOrder().map { it.value }
        assertTrue(topo.indexOf("a") < topo.indexOf("b"))
        assertTrue(topo.indexOf("b") < topo.indexOf("out"))
        assertEquals(topo, g.topoOrder().map { it.value }, "determinista entre llamadas")
    }

    @Test fun `niveles de paralelismo`() {
        val g =
            Graph(
                listOf(
                    node("a", "src"),
                    node("b", "src"),
                    node("c", "fx", "in" to "a"),
                    node("out", "mix", "base" to "c", "over" to "b"),
                ),
            )
        val levels = g.levels().map { lvl -> lvl.map { it.value } }
        assertEquals(listOf("a", "b"), levels[0])
        assertEquals(listOf("c"), levels[1])
        assertEquals(listOf("out"), levels[2])
        assertEquals(3, g.criticalPathLength(NodeId("out")))
    }

    @Test fun `ancestros descendientes alcanzables`() {
        val g =
            Graph(
                listOf(
                    node("a", "src"),
                    node("b", "fx", "in" to "a"),
                    node("c", "fx", "in" to "b"),
                    node("suelto", "src"),
                ),
            )
        assertEquals(setOf(NodeId("a"), NodeId("b")), g.ancestors(NodeId("c")))
        assertEquals(setOf(NodeId("b"), NodeId("c")), g.descendants(NodeId("a")))
        assertEquals(
            setOf(NodeId("a"), NodeId("b"), NodeId("c")),
            g.reachableFrom(NodeId("c")),
        )
        assertEquals(listOf(NodeId("c"), NodeId("suelto")), g.sinks())
    }

    @Test fun `inalcanzable es warning, salida ausente es error`() {
        val g = Graph(listOf(node("a", "src"), node("suelto", "src")))
        val bag = g.validate(registry(), NodeId("a"))
        assertTrue(bag.has(DiagnosticCode.UNREACHABLE_NODE))
        assertFalse(bag.hasErrors)
        val bag2 = g.validate(registry(), NodeId("nope"))
        assertTrue(bag2.has(DiagnosticCode.OUTPUT_MISSING))
        assertTrue(bag2.hasErrors)
    }

    @Test fun `parametros validados contra esquema`() {
        val bad =
            IrNode(
                NodeId("b"),
                "fx",
                inputs = mapOf(PortName.IN to Connection(NodeId("a"))),
                params =
                    mapOf(
                        "radius" to Value.Scalar(500.0),
                        "mode" to Value.Text("z"),
                        "inventado" to Value.Scalar(1.0),
                    ),
            )
        val g = Graph(listOf(node("a", "src"), bad))
        val bag = g.validate(registry())
        assertTrue(bag.has(DiagnosticCode.PARAM_OUT_OF_RANGE), bag.render())
        assertTrue(bag.has(DiagnosticCode.UNKNOWN_PARAM), bag.render())
        assertEquals(2, bag.errors.count { it.code == DiagnosticCode.PARAM_OUT_OF_RANGE })
    }

    @Test fun `propiedad desconocida detectada`() {
        val n =
            IrNode(
                NodeId("b"),
                "fx",
                inputs = mapOf(PortName.IN to Connection(NodeId("a"))),
                properties =
                    mapOf(
                        "inventada" to Property.Constant(Value.Scalar(1.0) as Value) { it.canonical() },
                    ),
            )
        val g = Graph(listOf(node("a", "src"), n))
        assertTrue(g.validate(registry()).has(DiagnosticCode.UNKNOWN_PROPERTY))
    }

    @Test fun `builder detecta duplicados y doble driver`() {
        val b = GraphBuilder()
        b.node("a", "src").node("a", "src").node("c", "fx")
        b.connect(NodeId("c"), PortName.IN, NodeId("a"))
        b.connect(NodeId("c"), PortName.IN, NodeId("a"))
        b.connect(NodeId("fantasma"), PortName.IN, NodeId("a"))
        assertTrue(b.diagnostics.has(DiagnosticCode.DUPLICATE_NODE))
        assertTrue(b.diagnostics.has(DiagnosticCode.MULTIPLE_DRIVERS))
        assertTrue(b.diagnostics.has(DiagnosticCode.UNKNOWN_NODE))
        assertEquals(2, b.build().size)
    }

    @Test fun `grafo rechaza nodos duplicados al construir`() {
        assertThrows(IllegalArgumentException::class.java) {
            Graph(listOf(node("a", "src"), node("a", "src")))
        }
    }

    @Test fun `registro rechaza kinds duplicados`() {
        val r = registry()
        assertThrows(IllegalArgumentException::class.java) {
            r.register(NodeKind("src"))
        }
        assertTrue(r.contains("fx"))
        assertNull(r.get("nope"))
    }
}
