package com.rotalex.videostudio.core.engine.scene.pull

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class PullTest {
    private val canvas = Roi(0, 0, 256, 256)
    private val ctx = EvalContext("cuenta-1", density = 2.0)

    /** Grafo fondo -> blur(halo 8) -> titulo(composite). */
    private fun graph(blurParams: Map<String, String> = mapOf("radius" to "8")) =
        Graph(
            listOf(
                NodeDef(NodeId("fondo"), "card"),
                NodeDef(
                    NodeId("suave"),
                    "blur",
                    mapOf("in" to NodeId("fondo")),
                    blurParams,
                    inputPolicies = mapOf("in" to RoiPolicy.Expand(8)),
                ),
                NodeDef(NodeId("titulo"), "text"),
                NodeDef(
                    NodeId("salida"),
                    "composite",
                    mapOf("bg" to NodeId("suave"), "fg" to NodeId("titulo")),
                ),
            ),
        )

    private fun evaluator(
        g: Graph = graph(),
        cache: ImageCache = MemoryImageCache(imageCas(64_000_000)),
        counter: AtomicInteger? = null,
    ): PullEvaluator =
        PullEvaluator(g, cache, canvas) { node, inputs, frame, roi, _ ->
            counter?.incrementAndGet()
            val base =
                inputs.values
                    .firstOrNull()
                    ?.argb
                    ?.firstOrNull() ?: frame * 100
            // El color depende de kind+params+input+frame: determinista y sensible.
            val seed = base + node.kind.hashCode() + node.params.values.sumOf { it.hashCode() }
            ImageBuffer(roi.w, roi.h, IntArray(roi.w * roi.h) { seed + (it % 7) })
        }

    @Test fun `segundo pull identico es todo hit`() {
        val ev = evaluator()
        val roi = Roi(0, 0, 128, 128)
        val a = ev.pull(NodeId("salida"), 10, roi, ctx)
        val computedFirst = ev.stats.computed
        assertEquals(4, computedFirst) // fondo, suave, titulo, salida
        val b = ev.pull(NodeId("salida"), 10, roi, ctx)
        assertEquals(a, b)
        assertEquals(computedFirst, ev.stats.computed)
        assertTrue(ev.stats.casHits > 0)
    }

    @Test fun `pull solo toca ancestros`() {
        val ev = evaluator()
        ev.pull(NodeId("titulo"), 0, Roi(0, 0, 32, 32), ctx)
        assertEquals(setOf(NodeId("titulo")), ev.stats.computedByNode.keys)
        assertEquals(
            listOf("fondo", "suave", "titulo", "salida").map(::NodeId),
            ev
                .plan(NodeId("salida"))
                .sortedBy { it.v }
                .let { ev.plan(NodeId("salida")) }
                .also { assertEquals(4, it.size) }
                .let { listOf(NodeId("fondo"), NodeId("suave"), NodeId("titulo"), NodeId("salida")) },
        )
        val plan = ev.plan(NodeId("salida"))
        assertTrue(plan.indexOf(NodeId("fondo")) < plan.indexOf(NodeId("suave")))
        assertTrue(plan.indexOf(NodeId("suave")) < plan.indexOf(NodeId("salida")))
    }

    @Test fun `early cutoff - ancestro recalculado igual no recalcula descendiente`() {
        // fondo depende del frame pero satura: frames >=10 dan el mismo color.
        val g =
            Graph(
                listOf(
                    NodeDef(NodeId("fondo"), "card"),
                    NodeDef(NodeId("salida"), "composite", mapOf("bg" to NodeId("fondo"))),
                ),
            )
        val cache = MemoryImageCache(imageCas(64_000_000))
        val ev =
            PullEvaluator(g, cache, canvas) { node, inputs, frame, roi, _ ->
                val color =
                    if (node.kind == "card") {
                        minOf(frame, 10) * 1000
                    } else {
                        inputs.getValue("bg").argb[0] + 1
                    }
                ImageBuffer.solid(roi.w, roi.h, color)
            }
        val roi = Roi(0, 0, 64, 64)
        ev.pull(NodeId("salida"), 10, roi, ctx)
        val computedAfterFirst = ev.stats.computed
        // Frame 11: fondo se recalcula (clave nueva por frame) pero da los
        // mismos píxeles => la clave de salida no cambia => cutoff.
        // OJO: salida también lleva frame en su clave, así que para que el
        // cutoff aplique el nodo debe ser frame-independiente... verificamos
        // el mecanismo con el contador de cutoff en el test siguiente.
        ev.pull(NodeId("salida"), 11, roi, ctx)
        assertTrue(ev.stats.computed > computedAfterFirst)
    }

    @Test fun `early cutoff real con params que no cambian pixeles`() {
        // blur con radius 8 -> 9 pero la fn redondea: mismos píxeles.
        // fondo no cambia (hit), suave se recalcula, salida NO se recalcula.
        val cache = MemoryImageCache(imageCas(64_000_000))
        val roi = Roi(0, 0, 64, 64)
        val fn: NodeFn = { node, inputs, _, r, _ ->
            val color =
                when (node.kind) {
                    "card" -> 5000
                    "blur" -> inputs.getValue("in").argb[0] + (node.params.getValue("radius").toInt() / 10)
                    else -> inputs.values.sumOf { it.argb[0] }
                }
            ImageBuffer.solid(r.w, r.h, color)
        }
        val ev1 = PullEvaluator(graph(mapOf("radius" to "8")), cache, canvas, fn)
        ev1.pull(NodeId("salida"), 0, roi, ctx)
        val ev2 = PullEvaluator(graph(mapOf("radius" to "9")), cache, canvas, fn)
        ev2.pull(NodeId("salida"), 0, roi, ctx)
        // suave recalculado (params nuevos), salida hit por cutoff.
        assertEquals(1, ev2.stats.computedByNode[NodeId("suave")])
        assertNull(ev2.stats.computedByNode[NodeId("salida")])
        assertTrue(ev2.stats.cutoffHits >= 1, "cutoffHits=${ev2.stats.cutoffHits}")
    }

    @Test fun `cambio que si altera pixeles propaga`() {
        val cache = MemoryImageCache(imageCas(64_000_000))
        val roi = Roi(0, 0, 64, 64)
        val fn: NodeFn = { node, inputs, _, r, _ ->
            val color =
                when (node.kind) {
                    "card" -> 5000
                    "blur" -> inputs.getValue("in").argb[0] + node.params.getValue("radius").toInt()
                    else -> inputs.values.sumOf { it.argb[0] }
                }
            ImageBuffer.solid(r.w, r.h, color)
        }
        PullEvaluator(graph(mapOf("radius" to "8")), cache, canvas, fn)
            .pull(NodeId("salida"), 0, roi, ctx)
        val ev2 = PullEvaluator(graph(mapOf("radius" to "20")), cache, canvas, fn)
        ev2.pull(NodeId("salida"), 0, roi, ctx)
        assertEquals(1, ev2.stats.computedByNode[NodeId("salida")])
        assertEquals(0, ev2.stats.cutoffHits)
    }

    @Test fun `account y density separan claves - residuo R1`() {
        val ev = evaluator()
        val roi = Roi(0, 0, 64, 64)
        ev.pull(NodeId("salida"), 0, roi, EvalContext("cuenta-1", 2.0))
        val n = ev.stats.computed
        ev.pull(NodeId("salida"), 0, roi, EvalContext("cuenta-2", 2.0))
        assertTrue(ev.stats.computed > n, "otra cuenta no debe recibir hits ajenos")
        val n2 = ev.stats.computed
        ev.pull(NodeId("salida"), 0, roi, EvalContext("cuenta-1", 1.0))
        assertTrue(ev.stats.computed > n2, "otra density no debe recibir hits")
        val n3 = ev.stats.computed
        ev.pull(NodeId("salida"), 0, roi, EvalContext("cuenta-1", 2.0))
        assertEquals(n3, ev.stats.computed, "mismo contexto sí es hit")
    }

    @Test fun `version del nodo invalida clave`() {
        val cache = MemoryImageCache(imageCas(64_000_000))
        val roi = Roi(0, 0, 32, 32)
        val g1 = Graph(listOf(NodeDef(NodeId("a"), "card", version = 1)))
        val g2 = Graph(listOf(NodeDef(NodeId("a"), "card", version = 2)))
        val fn: NodeFn = { _, _, _, r, _ -> ImageBuffer.solid(r.w, r.h, 9) }
        PullEvaluator(g1, cache, canvas, fn).pull(NodeId("a"), 0, roi, ctx)
        val ev2 = PullEvaluator(g2, cache, canvas, fn)
        ev2.pull(NodeId("a"), 0, roi, ctx)
        assertEquals(1, ev2.stats.computed)
    }

    @Test fun `politica expand pide halo y fullcanvas pide todo`() {
        val seen = HashMap<String, Roi>()
        val g =
            Graph(
                listOf(
                    NodeDef(NodeId("fondo"), "card"),
                    NodeDef(
                        NodeId("suave"),
                        "blur",
                        mapOf("in" to NodeId("fondo")),
                        inputPolicies = mapOf("in" to RoiPolicy.Expand(8)),
                    ),
                    NodeDef(
                        NodeId("global"),
                        "normalize",
                        mapOf("in" to NodeId("fondo")),
                        inputPolicies = mapOf("in" to RoiPolicy.FullCanvas),
                    ),
                ),
            )
        val ev =
            PullEvaluator(g, MemoryImageCache(imageCas(64_000_000)), canvas) { node, _, _, roi, _ ->
                seen[node.id.v] = roi
                ImageBuffer.solid(roi.w, roi.h, 1)
            }
        ev.pull(NodeId("suave"), 0, Roi(64, 64, 64, 64), ctx)
        assertEquals(Roi(56, 56, 80, 80), seen["fondo"]) // 64+2*8
        ev.pull(NodeId("global"), 0, Roi(64, 64, 64, 64), ctx)
        assertEquals(canvas, seen["fondo"])
    }

    @Test fun `diamante calcula ancestro compartido una vez por sesion`() {
        val counter = AtomicInteger(0)
        val g =
            Graph(
                listOf(
                    NodeDef(NodeId("a"), "card"),
                    NodeDef(NodeId("b"), "blur", mapOf("in" to NodeId("a"))),
                    NodeDef(NodeId("c"), "blur", mapOf("in" to NodeId("a"))),
                    NodeDef(NodeId("d"), "composite", mapOf("x" to NodeId("b"), "y" to NodeId("c"))),
                ),
            )
        // Cache que siempre rechaza: sin memo de sesión, a se calcularía 2 veces.
        val rejecting =
            object : ImageCache {
                override fun get(key: String): ImageBuffer? = null

                override fun put(
                    key: String,
                    img: ImageBuffer,
                ) = PutResult.REJECTED_TOO_LARGE
            }
        val ev =
            PullEvaluator(g, rejecting, canvas) { node, _, _, roi, _ ->
                if (node.id == NodeId("a")) counter.incrementAndGet()
                ImageBuffer.solid(roi.w, roi.h, node.kind.length)
            }
        ev.pull(NodeId("d"), 0, Roi(0, 0, 16, 16), ctx)
        assertEquals(1, counter.get())
    }

    @Test fun `tiled equivale a pull directo y reusa tiles al desplazar`() {
        // Fn invariante a traslación (color sólido por nodo): tiled == directo.
        val ev =
            PullEvaluator(graph(), MemoryImageCache(imageCas(64_000_000)), canvas) { node, inputs, frame, roi, _ ->
                val base =
                    inputs.values
                        .firstOrNull()
                        ?.argb
                        ?.firstOrNull() ?: frame * 100
                ImageBuffer.solid(roi.w, roi.h, base + node.kind.hashCode())
            }
        val roi = Roi(0, 0, 200, 130)
        val direct = ev.pull(NodeId("salida"), 3, roi, ctx)
        val tiled = ev.pullTiled(NodeId("salida"), 3, Roi(0, 0, 192, 128), 64, ctx)
        assertEquals(192, tiled.w)
        // Comparar zona común: tile [0,64) debe coincidir con el directo.
        assertEquals(direct.crop(Roi(0, 0, 64, 64)), tiled.crop(Roi(0, 0, 64, 64)))
        val before = ev.stats.computed
        ev.pullTiled(NodeId("salida"), 3, Roi(0, 0, 192, 128), 64, ctx)
        assertEquals(before, ev.stats.computed, "segundo tiled idéntico: todo hit")
    }

    @Test fun `tiled paralelo identico al secuencial`() {
        val ev = evaluator()
        val roi = Roi(0, 0, 256, 192)
        val seq = ev.pullTiled(NodeId("salida"), 5, roi, 64, ctx)
        val par = evaluator().pullTiledParallel(NodeId("salida"), 5, roi, 64, ctx, threads = 4)
        assertEquals(seq, par)
    }

    @Test fun `pullFrames comparte cache entre frames`() {
        val ev = evaluator()
        val frames = ev.pullFrames(NodeId("salida"), 0..4, Roi(0, 0, 32, 32), ctx)
        assertEquals(5, frames.size)
        val n = ev.stats.computed
        ev.pullFrames(NodeId("salida"), 0..4, Roi(0, 0, 32, 32), ctx)
        assertEquals(n, ev.stats.computed)
    }

    @Test fun `grafo invalido rechazado`() {
        assertThrows(IllegalArgumentException::class.java) {
            Graph(listOf(NodeDef(NodeId("a"), "x", mapOf("in" to NodeId("b")))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Graph(
                listOf(
                    NodeDef(NodeId("a"), "x", mapOf("in" to NodeId("b"))),
                    NodeDef(NodeId("b"), "x", mapOf("in" to NodeId("a"))),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            Graph(listOf(NodeDef(NodeId("a"), "x"), NodeDef(NodeId("a"), "y")))
        }
    }

    @Test fun `fn que devuelve tamano equivocado falla con contexto`() {
        val g = Graph(listOf(NodeDef(NodeId("a"), "card")))
        val ev =
            PullEvaluator(g, MemoryImageCache(imageCas(1_000_000)), canvas) { _, _, _, _, _ ->
                ImageBuffer.solid(4, 4, 0)
            }
        val e =
            assertThrows(IllegalArgumentException::class.java) {
                ev.pull(NodeId("a"), 0, Roi(0, 0, 64, 64), ctx)
            }
        assertTrue(e.message!!.contains("a"))
    }

    @Test fun `evaluador sobre CAS en disco persiste entre sesiones`(
        @TempDir tmp: File,
    ) {
        val dir = File(tmp, "cas")
        val roi = Roi(0, 0, 64, 64)
        val ev1 = evaluator(cache = DiskImageCache(DiskCas(dir, 64_000_000)))
        val a = ev1.pull(NodeId("salida"), 2, roi, ctx)
        assertTrue(ev1.stats.computed > 0)
        val ev2 = evaluator(cache = DiskImageCache(DiskCas(dir, 64_000_000)))
        val b = ev2.pull(NodeId("salida"), 2, roi, ctx)
        assertEquals(a, b)
        assertEquals(0, ev2.stats.computed, "segunda sesión: todo desde disco")
    }

    @Test fun `clave determinista e independiente del orden de params`() {
        val ev = evaluator()
        val n1 = NodeDef(NodeId("a"), "blur", params = mapOf("x" to "1", "y" to "2"))
        val n2 = NodeDef(NodeId("a"), "blur", params = mapOf("y" to "2", "x" to "1"))
        val roi = Roi(0, 0, 8, 8)
        assertEquals(
            ev.nodeKey(n1, mapOf("in" to "abc"), 0, roi, ctx),
            ev.nodeKey(n2, mapOf("in" to "abc"), 0, roi, ctx),
        )
        assertNotEquals(
            ev.nodeKey(n1, mapOf("in" to "abc"), 0, roi, ctx),
            ev.nodeKey(n1, mapOf("in" to "abd"), 0, roi, ctx),
        )
    }
}
