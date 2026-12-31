package com.rotalex.videostudio.core.engine.scene.pull

import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Idea 81 — evaluación pull completa.
 *
 * Pull: solo se calcula lo que la salida pedida necesita, en la ROI pedida,
 * recursivamente. La clave CAS de un nodo se arma DESPUÉS de obtener sus
 * inputs, con el hash de contenido de cada input: si un ancestro se
 * recalcula pero produce píxeles idénticos, la clave del descendiente no
 * cambia y el CAS responde sin ejecutar su función — eso es el early cutoff,
 * y acá no es un contador decorativo: [PullStats.cutoffHits] cuenta hits
 * donde al menos un input directo se recalculó en esta misma sesión.
 */

@JvmInline
value class NodeId(
    val v: String,
) {
    init {
        require(v.isNotBlank()) { "NodeId vacío" }
    }

    override fun toString(): String = v
}

/** Qué ROI se le pide a un input respecto de la ROI de salida del nodo. */
sealed interface RoiPolicy {
    /** Misma ROI (color, opacidad, composite alineado). */
    data object Same : RoiPolicy

    /** ROI expandida por halo (blur, sombra, deformación): lee de más, escribe el núcleo. */
    data class Expand(
        val margin: Int,
    ) : RoiPolicy {
        init {
            require(margin >= 0) { "margen negativo: $margin" }
        }
    }

    /** Canvas completo (normalizar, fondo global): ignora la ROI pedida. */
    data object FullCanvas : RoiPolicy

    fun roiFor(
        outputRoi: Roi,
        canvas: Roi,
    ): Roi =
        when (this) {
            Same -> outputRoi
            is Expand -> outputRoi.expand(margin).clampTo(canvas)
            FullCanvas -> canvas
        }
}

data class NodeDef(
    val id: NodeId,
    val kind: String,
    /** puerto -> nodo fuente */
    val inputs: Map<String, NodeId> = emptyMap(),
    val params: Map<String, String> = emptyMap(),
    /** Subir cuando cambia la implementación del kind: invalida claves viejas. */
    val version: Int = 1,
    val inputPolicies: Map<String, RoiPolicy> = emptyMap(),
) {
    init {
        require(kind.isNotBlank()) { "kind vacío en $id" }
        require(version >= 1) { "version debe ser >= 1 en $id" }
    }

    fun policyFor(port: String): RoiPolicy = inputPolicies[port] ?: RoiPolicy.Same
}

class Graph(
    nodes: List<NodeDef>,
) {
    val nodes: Map<NodeId, NodeDef>

    init {
        val dup = nodes.groupBy { it.id }.filterValues { it.size > 1 }.keys
        require(dup.isEmpty()) { "nodos duplicados: $dup" }
        this.nodes = nodes.associateBy { it.id }
        for (n in nodes) {
            for ((port, src) in n.inputs) {
                require(src in this.nodes) { "${n.id}.$port -> nodo inexistente $src" }
            }
        }
        val cycle = findCycle()
        require(cycle == null) { "ciclo en el grafo: ${cycle?.joinToString(" -> ")}" }
    }

    fun node(id: NodeId): NodeDef = nodes[id] ?: throw IllegalArgumentException("nodo inexistente: $id")

    /** Ancestros de [id] incluyéndolo, en orden topológico determinista. */
    fun reachableTopo(id: NodeId): List<NodeId> {
        val seen = LinkedHashSet<NodeId>()

        fun visit(n: NodeId) {
            if (!seen.add(n)) return
            // Puertos ordenados: el recorrido no depende del orden de inserción.
            for ((_, src) in node(n).inputs.toSortedMap()) visit(src)
        }
        visit(id)
        // seen quedó en preorden; el orden de cálculo es el inverso topológico
        // de un DFS postorden:
        val out = ArrayList<NodeId>()
        val done = HashSet<NodeId>()

        fun post(n: NodeId) {
            if (!done.add(n)) return
            for ((_, src) in node(n).inputs.toSortedMap()) post(src)
            out += n
        }
        post(id)
        return out
    }

    private fun findCycle(): List<NodeId>? {
        val color = HashMap<NodeId, Int>() // 1=en pila, 2=terminado
        val stack = ArrayList<NodeId>()

        fun dfs(id: NodeId): List<NodeId>? {
            color[id] = 1
            stack += id
            for (src in node(id).inputs.values) {
                when (color[src]) {
                    1 -> return stack.subList(stack.indexOf(src), stack.size) + src
                    null -> dfs(src)?.let { return it }
                }
            }
            stack.removeAt(stack.lastIndex)
            color[id] = 2
            return null
        }
        for (id in nodes.keys.sortedBy { it.v }) {
            if (color[id] == null) dfs(id)?.let { return it }
        }
        return null
    }
}

/** Backend de caché de imágenes: memoria o disco, misma interfaz. */
interface ImageCache {
    fun get(key: String): ImageBuffer?

    fun put(
        key: String,
        img: ImageBuffer,
    ): PutResult
}

class MemoryImageCache(
    val store: CasStore<ImageBuffer>,
) : ImageCache {
    override fun get(key: String): ImageBuffer? = store.get(key)

    override fun put(
        key: String,
        img: ImageBuffer,
    ): PutResult = store.put(key, img)
}

class DiskImageCache(
    val disk: DiskCas,
) : ImageCache {
    override fun get(key: String): ImageBuffer? = disk.get(key)

    override fun put(
        key: String,
        img: ImageBuffer,
    ): PutResult = disk.put(key, img)
}

/**
 * Función de nodo: recibe inputs ya evaluados en la ROI que pidió su política
 * y debe devolver exactamente [roi] (w×h). Pura: mismos inputs+params+frame
 * => mismos píxeles, o el CAS miente.
 */
typealias NodeFn = (
    node: NodeDef,
    inputs: Map<String, ImageBuffer>,
    frame: Int,
    roi: Roi,
    ctx: EvalContext,
) -> ImageBuffer

data class PullStats(
    val computed: Int = 0,
    val casHits: Int = 0,
    /** Hits donde un input directo se recalculó igual: el cutoff ahorró el resto. */
    val cutoffHits: Int = 0,
    val computedByNode: Map<NodeId, Int> = emptyMap(),
)

class PullEvaluator(
    private val graph: Graph,
    private val cache: ImageCache,
    private val canvas: Roi,
    private val fn: NodeFn,
) {
    init {
        require(!canvas.isEmpty) { "canvas vacío" }
    }

    var stats: PullStats = PullStats()
        private set

    fun resetStats() {
        stats = PullStats()
    }

    /**
     * Clave CAS completa: contexto (account/density/…), kind+versión, params
     * ordenados, frame, ROI de salida y hash de contenido de cada input en
     * orden de puerto. Nada que pueda cambiar el resultado queda afuera.
     */
    fun nodeKey(
        node: NodeDef,
        inputHashes: Map<String, String>,
        frame: Int,
        roi: Roi,
        ctx: EvalContext,
    ): String {
        val h = HashBuilder().string("node-v1")
        ctx.writeTo(h)
        h.string(node.kind).int(node.version).stringMap(node.params)
        h.int(frame).roi(roi)
        h.int(inputHashes.size)
        for ((port, hash) in inputHashes.toSortedMap()) {
            h.string(port)
            h.string(hash)
        }
        return h.build()
    }

    private data class MemoKey(
        val id: NodeId,
        val frame: Int,
        val roi: Roi,
        val ctx: EvalContext,
    )

    private class Session {
        val memo = HashMap<MemoKey, ImageBuffer>()
        val recomputed = HashSet<MemoKey>() // nodos cuya fn corrió en esta sesión
    }

    /** Evalúa [id] en [frame]/[roi]; solo toca ancestros de [id]. */
    fun pull(
        id: NodeId,
        frame: Int,
        roi: Roi,
        ctx: EvalContext,
    ): ImageBuffer {
        require(roi.w > 0 && roi.h > 0) { "ROI de salida vacía: $roi" }
        return pullIn(Session(), id, frame, roi, ctx)
    }

    private fun pullIn(
        s: Session,
        id: NodeId,
        frame: Int,
        roi: Roi,
        ctx: EvalContext,
    ): ImageBuffer {
        val memoKey = MemoKey(id, frame, roi, ctx)
        s.memo[memoKey]?.let { return it } // diamante: ancestro compartido, una sola vez

        val node = graph.node(id)
        val inputs = LinkedHashMap<String, ImageBuffer>()
        var inputRecomputed = false
        for ((port, src) in node.inputs.toSortedMap()) {
            val inRoi = node.policyFor(port).roiFor(roi, canvas)
            inputs[port] = pullIn(s, src, frame, inRoi, ctx)
            if (MemoKey(src, frame, inRoi, ctx) in s.recomputed) inputRecomputed = true
        }

        val key = nodeKey(node, inputs.mapValues { hashImage(it.value) }, frame, roi, ctx)
        cache.get(key)?.let { hit ->
            stats =
                stats.copy(
                    casHits = stats.casHits + 1,
                    cutoffHits = stats.cutoffHits + if (inputRecomputed) 1 else 0,
                )
            s.memo[memoKey] = hit
            return hit
        }

        val out =
            try {
                fn(node, inputs, frame, roi, ctx)
            } catch (e: Exception) {
                throw IllegalStateException("fn falló en nodo $id (${node.kind}) frame=$frame roi=$roi", e)
            }
        require(out.w == roi.w && out.h == roi.h) {
            "nodo $id (${node.kind}) devolvió ${out.w}x${out.h}, se pidió ${roi.w}x${roi.h}"
        }
        s.recomputed += memoKey
        stats =
            stats.copy(
                computed = stats.computed + 1,
                computedByNode = stats.computedByNode + (id to (stats.computedByNode[id] ?: 0) + 1),
            )
        cache.put(key, out) // si el CAS rechaza por cuota/pins, el resultado igual vale
        s.memo[memoKey] = out
        return out
    }

    /**
     * Evalúa por tiles alineados a grilla global y ensambla. Cada tile es una
     * entrada CAS propia: mover la ROI unos píxeles reusa los tiles interiores.
     */
    fun pullTiled(
        id: NodeId,
        frame: Int,
        roi: Roi,
        tile: Int,
        ctx: EvalContext,
    ): ImageBuffer {
        val tiles = roi.tilesAligned(tile)
        if (tiles.size == 1 && tiles[0] == roi) return pull(id, frame, roi, ctx)
        val session = Session()
        val parts = tiles.associateWith { pullIn(session, id, frame, it, ctx) }
        return ImageBuffer.assemble(roi, parts)
    }

    /**
     * Tiles en paralelo con pool acotado. El resultado ensamblado es idéntico
     * al secuencial (cada tile es puro y el ensamble es por ROI, no por orden
     * de llegada). Ojo: [fn] y el cache deben tolerar concurrencia — CasStore
     * y DiskCas sincronizan; la fn del llamador es su responsabilidad.
     */
    fun pullTiledParallel(
        id: NodeId,
        frame: Int,
        roi: Roi,
        tile: Int,
        ctx: EvalContext,
        threads: Int,
    ): ImageBuffer {
        require(threads >= 1) { "threads debe ser >= 1" }
        val tiles = roi.tilesAligned(tile)
        if (threads == 1 || tiles.size <= 1) return pullTiled(id, frame, roi, tile, ctx)
        val pool = Executors.newFixedThreadPool(minOf(threads, tiles.size))
        try {
            val futures: List<Pair<Roi, Future<ImageBuffer>>> =
                tiles.map { t ->
                    t to pool.submit<ImageBuffer> { pull(id, frame, t, ctx) }
                }
            val parts = futures.associate { (t, f) -> t to f.get() }
            return ImageBuffer.assemble(roi, parts)
        } finally {
            pool.shutdown()
        }
    }

    /** Varios frames de la misma salida (preview/scrub): comparte el CAS entre frames. */
    fun pullFrames(
        id: NodeId,
        frames: IntRange,
        roi: Roi,
        ctx: EvalContext,
    ): Map<Int, ImageBuffer> = frames.associateWith { pull(id, it, roi, ctx) }

    /** Plan sin ejecutar: ancestros en orden de cálculo. */
    fun plan(id: NodeId): List<NodeId> = graph.reachableTopo(id)
}
