package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*

/**
 * Compilador documento -> grafo IR (idea 79 sobre la 80).
 *
 * Lowering:
 *  - Cada layer habilitado se vuelve un nodo con su id; sus inputs
 *    explícitos conectan a la salida (con compuerta) del layer fuente.
 *  - Todo layer visual/audio pasa por una compuerta temporal (`gate` /
 *    `audioGate`) con su rango: fuera de rango produce transparente/silencio.
 *    El rango queda así dentro del IR y del hash, no en metadatos sueltos.
 *  - Los layers visuales no consumidos explícitamente se encadenan en
 *    orden z con nodos `composite`; los de audio con `audioMix`.
 *  - Los tracks se ligan como Property<Value> del nodo destino; varios
 *    tracks de keyframes disjuntos sobre la misma propiedad se fusionan.
 *  - Cards/precomps son caja negra: un nodo opaco, sin bajar a su interior.
 *
 * Nunca lanza por errores del documento: acumula diagnósticos y devuelve
 * [CompileResult.compiled] = null si hubo errores.
 */

data class CompiledScene(
    val doc: SceneDoc,
    val graph: Graph,
    val videoOutput: NodeId,
    val audioOutput: NodeId?,
    val topoOrder: List<NodeId>,
    val levels: List<List<NodeId>>,
    val nodeHashes: Map<NodeId, String>,
    val compositionHash: String,
    val timeDependence: Map<NodeId, Boolean>,
    val schedule: Schedule,
    val cueIndex: CueIndex,
    /** Layer -> nodo que lo representa tras la compuerta (o el propio nodo). */
    val layerOutputs: Map<LayerId, NodeId>,
) {
    fun nodeHash(id: NodeId): String = nodeHashes.getValue(id)

    /** Clave CAS de un nodo en un frame (estática si no depende del tiempo). */
    fun frameKey(
        id: NodeId,
        frame: Frame,
    ): String = CanonicalHash.frameKey(nodeHash(id), frame, timeDependence[id] == true)

    /**
     * Nodos que hace falta evaluar para un frame, en orden topológico:
     * excluye subárboles exclusivos de layers inactivos (su compuerta sí se
     * evalúa: produce transparente/silencio sin tocar la fuente).
     */
    fun nodesNeededAt(frame: Frame): List<NodeId> {
        val needed = graph.reachableFrom(videoOutput).toMutableSet()
        audioOutput?.let { needed += graph.reachableFrom(it) }
        val activeIds = schedule.activeLayerIds(frame).toSet()
        val inactiveLayerNodes =
            schedule.layers
                .filter { it.id !in activeIds }
                .map { NodeId(it.id.value) }
                .filter { it in graph.nodes }
        if (inactiveLayerNodes.isEmpty()) {
            return topoOrder.filter { it in needed }
        }
        // Lo que sigue haciendo falta: ancestros de layers activos + salidas
        // y cadena de composites/compuertas (nodos que no son de layer).
        val layerNodeIds = schedule.layers.map { NodeId(it.id.value) }.toSet()
        val keep = HashSet<NodeId>()
        for (layer in schedule.layers) {
            if (layer.id in activeIds) {
                val nid = NodeId(layer.id.value)
                keep += nid
                keep += graph.ancestors(nid)
            }
        }
        keep += needed.filter { it !in layerNodeIds }
        val removable = HashSet<NodeId>()
        for (nid in inactiveLayerNodes) {
            removable += nid
            removable += graph.ancestors(nid)
        }
        removable -= keep
        return topoOrder.filter { it in needed && it !in removable }
    }

    /** Valor de una propiedad de un layer en un frame (default del kind si no hay track). */
    fun propertyAt(
        layer: LayerId,
        property: String,
        frame: Frame,
        registry: NodeKindRegistry,
    ): Value? {
        val node = graph.node(NodeId(layer.value)) ?: return null
        val kind = registry.get(node.kind) ?: return null
        val def = kind.property(property) ?: return null
        return node.propertyAt(property, frame, def)
    }
}

data class CompileResult(
    val compiled: CompiledScene?,
    val diagnostics: DiagnosticBag,
) {
    val isSuccess: Boolean get() = compiled != null && !diagnostics.hasErrors

    fun requireCompiled(): CompiledScene =
        compiled ?: throw IllegalStateException(
            "compilación fallida:\n" + diagnostics.render(),
        )
}

object SceneCompiler {
    fun compile(
        doc: SceneDoc,
        registry: NodeKindRegistry = BuiltinKinds.registry(),
    ): CompileResult {
        val bag = DiagnosticBag()
        bag.addAll(doc.validateStructure().all)

        val enabled = doc.layers.filter { it.enabled }
        val kinds = HashMap<LayerId, NodeKind>()
        for (layer in enabled) {
            val kind = registry.get(layer.kind)
            if (kind == null) {
                bag.error(
                    DiagnosticCode.UNKNOWN_KIND,
                    "layer '${layer.id}': tipo desconocido '${layer.kind}'",
                    layerId = layer.id,
                )
            } else {
                kinds[layer.id] = kind
            }
        }

        validateLayerInputs(doc, enabled, kinds, bag)
        validateLayerProperties(enabled, kinds, bag)
        val boundTracks = bindTracks(doc, enabled, kinds, bag)

        val visualLayers = enabled.filter { kinds[it.id]?.let(BuiltinKinds::isVisual) == true }
        if (visualLayers.isEmpty() && enabled.isNotEmpty()) {
            bag.error(
                DiagnosticCode.EMPTY_SCENE,
                "la escena no tiene layers visuales (salida de imagen imposible)",
            )
        }
        if (bag.hasErrors) return CompileResult(null, bag)

        // ---- Lowering ----
        val builder = GraphBuilder()
        val layerOutputs = LinkedHashMap<LayerId, NodeId>()

        for (layer in enabled) {
            val kind = kinds.getValue(layer.id)
            val inputs =
                layer.inputs.mapValues { (_, ref) ->
                    Connection(gatedId(ref, kinds), PortName.OUT)
                }
            val properties = LinkedHashMap<String, Property<Value>>()
            for ((name, value) in layer.properties) {
                properties[name] = Property.Constant(value) { it.canonical() }
            }
            for ((name, source) in boundTracks[layer.id] ?: emptyMap()) {
                properties[name] = source.toProperty { doc.exprEnv() }
            }
            builder.add(
                IrNode(
                    id = NodeId(layer.id.value),
                    kind = layer.kind,
                    inputs = inputs,
                    params = layer.params,
                    properties = properties,
                ),
            )
            when {
                BuiltinKinds.isVisual(kind) -> {
                    val gateId = NodeId(layer.id.value + "#gate")
                    builder.add(
                        IrNode(
                            id = gateId,
                            kind = "gate",
                            inputs = mapOf(PortName.IN to Connection(NodeId(layer.id.value))),
                            params =
                                mapOf(
                                    "start" to
                                        Value.Scalar(
                                            layer.range.start.index
                                                .toDouble(),
                                        ),
                                    "end" to
                                        Value.Scalar(
                                            layer.range.endExclusive.index
                                                .toDouble(),
                                        ),
                                ),
                        ),
                    )
                    layerOutputs[layer.id] = gateId
                }
                BuiltinKinds.isAudio(kind) -> {
                    val gateId = NodeId(layer.id.value + "#agate")
                    builder.add(
                        IrNode(
                            id = gateId,
                            kind = "audioGate",
                            inputs = mapOf(PortName.IN to Connection(NodeId(layer.id.value))),
                            params =
                                mapOf(
                                    "start" to
                                        Value.Scalar(
                                            layer.range.start.index
                                                .toDouble(),
                                        ),
                                    "end" to
                                        Value.Scalar(
                                            layer.range.endExclusive.index
                                                .toDouble(),
                                        ),
                                ),
                        ),
                    )
                    layerOutputs[layer.id] = gateId
                }
                else -> layerOutputs[layer.id] = NodeId(layer.id.value)
            }
        }

        val consumed = enabled.flatMap { it.inputs.values }.toSet()
        val videoOutput = chainVisual(enabled, kinds, consumed, layerOutputs, builder)
        val audioOutput = chainAudio(enabled, kinds, consumed, layerOutputs, builder)

        bag.addAll(builder.diagnostics.all)
        val graph = builder.build()
        if (videoOutput != null) {
            val audioReachable = audioOutput?.let { graph.reachableFrom(it) } ?: emptySet()
            // Los nodos de audio no son inalcanzables: cuelgan de la salida de audio.
            bag.addAll(
                graph.validate(registry, videoOutput).all.filterNot {
                    it.code == DiagnosticCode.UNREACHABLE_NODE && it.nodeId in audioReachable
                },
            )
        }
        if (bag.hasErrors || videoOutput == null) return CompileResult(null, bag)

        val composition =
            Composition(
                id = CompId(doc.name.ifBlank { "scene" }),
                graph = graph,
                output = videoOutput,
                fps = doc.fps,
                size = doc.size,
                durationFrames = doc.durationFrames,
            )
        val schedule =
            Schedule(
                doc = doc,
                layers = enabled,
                cues = doc.cues.sortedWith(compareBy({ it.frame }, { it.id.value })),
            )
        val compiled =
            CompiledScene(
                doc = doc,
                graph = graph,
                videoOutput = videoOutput,
                audioOutput = audioOutput,
                topoOrder = graph.topoOrder(),
                levels = graph.levels(),
                nodeHashes = CanonicalHash.nodeHashes(graph),
                compositionHash = CanonicalHash.compositionHash(composition),
                timeDependence = CanonicalHash.timeDependence(graph, registry),
                schedule = schedule,
                cueIndex = CueIndex(doc.cues),
                layerOutputs = layerOutputs,
            )
        return CompileResult(compiled, bag)
    }

    /** Id del nodo compuerta de un layer (o el propio si no lleva compuerta). */
    private fun gatedId(
        ref: LayerId,
        kinds: Map<LayerId, NodeKind>,
    ): NodeId {
        val kind = kinds[ref] ?: return NodeId(ref.value)
        return when {
            BuiltinKinds.isVisual(kind) -> NodeId(ref.value + "#gate")
            BuiltinKinds.isAudio(kind) -> NodeId(ref.value + "#agate")
            else -> NodeId(ref.value)
        }
    }

    private fun chainVisual(
        enabled: List<LayerDoc>,
        kinds: Map<LayerId, NodeKind>,
        consumed: Set<LayerId>,
        layerOutputs: Map<LayerId, NodeId>,
        builder: GraphBuilder,
    ): NodeId? {
        val chain =
            enabled.filter {
                val k = kinds[it.id]
                k != null && BuiltinKinds.isVisual(k) && it.id !in consumed
            }
        if (chain.isEmpty()) return null
        var acc = layerOutputs.getValue(chain.first().id)
        for (layer in chain.drop(1)) {
            val compId = NodeId(layer.id.value + "#comp")
            builder.add(
                IrNode(
                    id = compId,
                    kind = "composite",
                    inputs =
                        mapOf(
                            PortName.BASE to Connection(acc),
                            PortName.OVER to Connection(layerOutputs.getValue(layer.id)),
                        ),
                ),
            )
            acc = compId
        }
        return acc
    }

    private fun chainAudio(
        enabled: List<LayerDoc>,
        kinds: Map<LayerId, NodeKind>,
        consumed: Set<LayerId>,
        layerOutputs: Map<LayerId, NodeId>,
        builder: GraphBuilder,
    ): NodeId? {
        val chain =
            enabled.filter {
                val k = kinds[it.id]
                k != null && BuiltinKinds.isAudio(k) && it.id !in consumed
            }
        if (chain.isEmpty()) return null
        var acc = layerOutputs.getValue(chain.first().id)
        for (layer in chain.drop(1)) {
            val mixId = NodeId(layer.id.value + "#mix")
            builder.add(
                IrNode(
                    id = mixId,
                    kind = "audioMix",
                    inputs =
                        mapOf(
                            PortName("a") to Connection(acc),
                            PortName("b") to Connection(layerOutputs.getValue(layer.id)),
                        ),
                ),
            )
            acc = mixId
        }
        return acc
    }

    private fun validateLayerInputs(
        doc: SceneDoc,
        enabled: List<LayerDoc>,
        kinds: Map<LayerId, NodeKind>,
        bag: DiagnosticBag,
    ) {
        val enabledIds = enabled.map { it.id }.toSet()
        for (layer in enabled) {
            val kind = kinds[layer.id] ?: continue
            for ((port, ref) in layer.inputs) {
                val portDef = kind.input(port)
                if (portDef == null) {
                    bag.error(
                        DiagnosticCode.UNKNOWN_PORT,
                        "layer '${layer.id}' (${layer.kind}) no tiene puerto de entrada '$port'",
                        layerId = layer.id,
                        port = port,
                    )
                    continue
                }
                if (doc.layer(ref) != null && ref !in enabledIds) {
                    bag.error(
                        DiagnosticCode.UNKNOWN_LAYER,
                        "layer '${layer.id}'.$port referencia layer deshabilitado '$ref'",
                        layerId = layer.id,
                        port = port,
                    )
                    continue
                }
                val sourceKind = kinds[ref] ?: continue
                val outType = sourceKind.primaryOutput.type
                if (!outType.coercibleTo(portDef.type)) {
                    bag.error(
                        DiagnosticCode.TYPE_MISMATCH,
                        "layer '${layer.id}'.$port espera ${portDef.type}, " +
                            "'$ref' produce $outType",
                        layerId = layer.id,
                        port = port,
                    )
                }
            }
            for (portDef in kind.inputs) {
                if (portDef.required && portDef.name !in layer.inputs) {
                    bag.error(
                        DiagnosticCode.MISSING_REQUIRED_INPUT,
                        "layer '${layer.id}' (${layer.kind}): entrada requerida " +
                            "'${portDef.name}' sin conectar",
                        layerId = layer.id,
                        port = portDef.name,
                    )
                }
            }
        }

        // Ciclos entre layers (antes del lowering: el grafo IR los heredaría).
        val byId = enabled.associateBy { it.id }
        val color = HashMap<LayerId, Int>()
        val stack = mutableListOf<LayerId>()

        fun dfs(id: LayerId): List<LayerId>? {
            color[id] = 1
            stack += id
            for (ref in byId[id]?.inputs?.values ?: emptyList()) {
                if (ref !in byId) continue
                when (color[ref]) {
                    1 -> return stack.subList(stack.indexOf(ref), stack.size).toList() + ref
                    null -> dfs(ref)?.let { return it }
                }
            }
            stack.removeAt(stack.size - 1)
            color[id] = 2
            return null
        }
        for (layer in enabled) {
            if (color[layer.id] == null) {
                dfs(layer.id)?.let { cycle ->
                    bag.error(
                        DiagnosticCode.CYCLE,
                        "ciclo entre layers: " + cycle.joinToString(" -> ") { it.value },
                        layerId = cycle.firstOrNull(),
                    )
                }
            }
        }
    }

    private fun validateLayerProperties(
        enabled: List<LayerDoc>,
        kinds: Map<LayerId, NodeKind>,
        bag: DiagnosticBag,
    ) {
        for (layer in enabled) {
            val kind = kinds[layer.id] ?: continue
            for ((name, value) in layer.properties) {
                val def = kind.property(name)
                if (def == null) {
                    bag.error(
                        DiagnosticCode.UNKNOWN_PROPERTY,
                        "layer '${layer.id}' (${layer.kind}) no declara propiedad '$name'",
                        layerId = layer.id,
                    )
                } else if (value.type != def.type) {
                    bag.error(
                        DiagnosticCode.TRACK_TYPE_MISMATCH,
                        "propiedad '${layer.id}.$name' espera ${def.type}, recibió ${value.type}",
                        layerId = layer.id,
                    )
                }
            }
        }
    }

    /**
     * Valida tracks y los agrupa por layer/propiedad, fusionando fuentes de
     * keyframes disjuntas del mismo tipo. Devuelve layer -> (prop -> fuente).
     */
    private fun bindTracks(
        doc: SceneDoc,
        enabled: List<LayerDoc>,
        kinds: Map<LayerId, NodeKind>,
        bag: DiagnosticBag,
    ): Map<LayerId, Map<String, TrackSource>> {
        val enabledIds = enabled.map { it.id }.toSet()
        val grouped = LinkedHashMap<Pair<LayerId, String>, MutableList<TrackDoc>>()

        for (track in doc.tracks) {
            if (track.layer !in enabledIds) {
                if (doc.layer(track.layer) != null) {
                    bag.warning(
                        DiagnosticCode.TRACK_TARGET_MISSING,
                        "track '${track.id}' apunta a layer deshabilitado '${track.layer}'; se ignora",
                        trackId = track.id,
                        layerId = track.layer,
                    )
                }
                continue
            }
            val kind = kinds[track.layer] ?: continue
            val def = kind.property(track.property)
            if (def == null) {
                bag.error(
                    DiagnosticCode.UNKNOWN_PROPERTY,
                    "track '${track.id}': '${track.layer}' (${kind.name}) no declara " +
                        "propiedad '${track.property}'",
                    trackId = track.id,
                    layerId = track.layer,
                )
                continue
            }
            if (track.source.valueType != def.type) {
                bag.error(
                    DiagnosticCode.TRACK_TYPE_MISMATCH,
                    "track '${track.id}' produce ${track.source.valueType}, " +
                        "'${track.layer}.${track.property}' espera ${def.type}",
                    trackId = track.id,
                    layerId = track.layer,
                )
                continue
            }
            if (track.source is TrackSource.Expression) {
                validateExpression(doc, track, bag)
            }
            grouped.getOrPut(track.layer to track.property) { mutableListOf() } += track
        }

        val result = LinkedHashMap<LayerId, MutableMap<String, TrackSource>>()
        for ((target, group) in grouped) {
            val merged = mergeSources(group, bag) ?: continue
            result.getOrPut(target.first) { LinkedHashMap() }[target.second] = merged
        }
        return result
    }

    private fun validateExpression(
        doc: SceneDoc,
        track: TrackDoc,
        bag: DiagnosticBag,
    ) {
        val source = (track.source as TrackSource.Expression).source
        try {
            val expr = ExprParser.parse(source)
            val unknown = expr.freeVars() - doc.variables.keys - ExprEnv.BUILTIN_VARS
            if (unknown.isNotEmpty()) {
                bag.error(
                    DiagnosticCode.UNKNOWN_VARIABLE,
                    "track '${track.id}': variables no declaradas: " +
                        unknown.sorted().joinToString(", "),
                    trackId = track.id,
                    layerId = track.layer,
                )
            }
        } catch (e: ExprException) {
            bag.error(
                DiagnosticCode.EXPRESSION_PARSE,
                "track '${track.id}': ${e.message}",
                trackId = track.id,
                layerId = track.layer,
                position = e.position,
            )
        }
    }

    /** Fusiona fuentes del mismo tipo keyframed; null + diagnóstico si no se puede. */
    private fun mergeSources(
        group: List<TrackDoc>,
        bag: DiagnosticBag,
    ): TrackSource? {
        if (group.size == 1) return group.first().source
        val sources = group.map { it.source }

        fun fail(): TrackSource? {
            bag.error(
                DiagnosticCode.TRACK_OVERLAP,
                "tracks ${group.joinToString(", ") { "'${it.id}'" }} sobre la misma " +
                    "propiedad no se pueden fusionar (mezcla de tipos de fuente)",
                trackId = group.last().id,
                layerId = group.first().layer,
            )
            return null
        }
        return when {
            sources.all { it is TrackSource.ScalarKeys } ->
                TrackSource.ScalarKeys(
                    sources
                        .filterIsInstance<TrackSource.ScalarKeys>()
                        .flatMap { it.keys }
                        .sortedBy { it.frame },
                    (sources.first() as TrackSource.ScalarKeys).extrapolation,
                )
            sources.all { it is TrackSource.Vec2Keys } ->
                TrackSource.Vec2Keys(
                    sources
                        .filterIsInstance<TrackSource.Vec2Keys>()
                        .flatMap { it.keys }
                        .sortedBy { it.frame },
                    (sources.first() as TrackSource.Vec2Keys).extrapolation,
                )
            sources.all { it is TrackSource.ColorKeys } ->
                TrackSource.ColorKeys(
                    sources
                        .filterIsInstance<TrackSource.ColorKeys>()
                        .flatMap { it.keys }
                        .sortedBy { it.frame },
                    (sources.first() as TrackSource.ColorKeys).extrapolation,
                )
            sources.all { it is TrackSource.TextKeys } ->
                TrackSource.TextKeys(
                    sources
                        .filterIsInstance<TrackSource.TextKeys>()
                        .flatMap { it.keys }
                        .sortedBy { it.frame },
                )
            sources.all { it is TrackSource.BoolKeys } ->
                TrackSource.BoolKeys(
                    sources
                        .filterIsInstance<TrackSource.BoolKeys>()
                        .flatMap { it.keys }
                        .sortedBy { it.frame },
                )
            else -> fail()
        }
    }
}
