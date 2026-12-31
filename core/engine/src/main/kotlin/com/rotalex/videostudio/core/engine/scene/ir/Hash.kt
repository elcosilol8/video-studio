package com.rotalex.videostudio.core.engine.scene.ir

import java.security.MessageDigest

/**
 * Hash de contenido canónico del IR (base del CAS por nodo/segmento).
 *
 * Invariantes:
 *  - Determinista entre JVMs y ejecuciones: serialización canónica con
 *    claves ordenadas, números en formato exacto ([Value.fmt]), sin
 *    depender de hashCode() de objetos ni de orden de inserción de mapas.
 *  - El hash de un nodo incluye recursivamente el hash de sus fuentes:
 *    cambiar un ancestro cambia todos los descendientes (invalidación CAS
 *    correcta por construcción).
 *  - No incluye ids de nodo: dos subgrafos estructuralmente idénticos con
 *    ids distintos comparten hash (deduplicación real en el CAS). El id
 *    solo aparece en diagnósticos, nunca en la clave.
 *  - Incluye versión del esquema de hash: cambiar el formato invalida todo
 *    de forma explícita, no silenciosa.
 */
object CanonicalHash {
    /** Versión del formato canónico; subirla invalida el CAS completo. */
    const val HASH_SCHEMA_VERSION = 1

    fun sha256Hex(text: String): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Serialización canónica de un nodo dado el hash de cada fuente. */
    fun canonicalNode(
        node: IrNode,
        sourceHashes: Map<PortName, String>,
    ): String =
        buildString {
            append("node/v").append(HASH_SCHEMA_VERSION).append('(')
            append("kind=").append(node.kind)
            append(";params={")
            node.params.entries
                .sortedBy { it.key }
                .joinTo(this, ",") { "${it.key}=${it.value.canonical()}" }
            append("};props={")
            node.properties.entries
                .sortedBy { it.key }
                .joinTo(this, ",") { "${it.key}=${it.value.canonical()}" }
            append("};inputs={")
            node.inputs.entries
                .sortedBy { it.key }
                .joinTo(this, ",") { (port, conn) ->
                    "${port.value}=${sourceHashes[port] ?: "missing:${conn.source.value}"}" +
                        ".${conn.sourcePort.value}"
                }
            append("})")
        }

    /**
     * Hash por nodo para todo el grafo (memoizado, orden topológico).
     * Requiere grafo acíclico; las fuentes inexistentes hashean como
     * marcador explícito para que el error sea visible en la clave.
     */
    fun nodeHashes(graph: Graph): Map<NodeId, String> {
        val hashes = HashMap<NodeId, String>()
        for (id in graph.topoOrder()) {
            val node = graph.nodes.getValue(id)
            val sourceHashes =
                node.inputs.mapValues { (_, conn) ->
                    hashes[conn.source] ?: "missing:${conn.source.value}"
                }
            hashes[id] = sha256Hex(canonicalNode(node, sourceHashes))
        }
        return hashes
    }

    fun nodeHash(
        graph: Graph,
        id: NodeId,
    ): String =
        nodeHashes(graph)[id]
            ?: throw NoSuchElementException("nodo inexistente: $id")

    /**
     * Hash de la composición completa: hash del nodo de salida + metadatos
     * que afectan píxeles (fps, tamaño, duración). Dos escenas que producen
     * los mismos frames comparten hash aunque difieran en ids/nombres.
     */
    fun compositionHash(comp: Composition): String {
        val outHash = nodeHashes(comp.graph)[comp.output] ?: "missing:${comp.output.value}"
        return sha256Hex(
            "comp/v$HASH_SCHEMA_VERSION(out=$outHash" +
                ";fps=${comp.fps.numerator}/${comp.fps.denominator}" +
                ";size=${comp.size.width}x${comp.size.height}" +
                ";dur=${comp.durationFrames})",
        )
    }

    /**
     * Clave CAS de un frame concreto de un nodo: hash estructural + frame
     * (solo si el nodo es dependiente del tiempo; si no, frame fijo 0 para
     * compartir caché entre frames). [timeDependent] lo decide el caller
     * combinando kind.timeDependent y propiedades animadas transitivas.
     */
    fun frameKey(
        nodeHash: String,
        frame: Frame,
        timeDependent: Boolean,
    ): String = if (timeDependent) "$nodeHash@${frame.index}" else "$nodeHash@static"

    /** ¿El subgrafo de [id] depende del frame? (propiedades animadas o kind temporal). */
    fun isTimeDependent(
        graph: Graph,
        registry: NodeKindRegistry,
        id: NodeId,
    ): Boolean {
        val memo = HashMap<NodeId, Boolean>()

        fun visit(nid: NodeId): Boolean {
            memo[nid]?.let { return it }
            val node = graph.nodes[nid] ?: return false
            val kind = registry.get(node.kind)
            val own = node.hasAnimatedProperties || (kind?.timeDependent == true)
            val result = own || graph.sources(nid).any { visit(it) }
            memo[nid] = result
            return result
        }
        return visit(id)
    }

    /** Dependencia temporal de todos los nodos, en una pasada topológica. */
    fun timeDependence(
        graph: Graph,
        registry: NodeKindRegistry,
    ): Map<NodeId, Boolean> {
        val result = HashMap<NodeId, Boolean>()
        for (id in graph.topoOrder()) {
            val node = graph.nodes.getValue(id)
            val kind = registry.get(node.kind)
            val own = node.hasAnimatedProperties || (kind?.timeDependent == true)
            result[id] = own || graph.sources(id).any { result[it] == true }
        }
        return result
    }
}
