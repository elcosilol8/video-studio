package com.rotalex.videostudio.core.engine.scene.ir

/**
 * Grafo IR tipado (idea 80): nodos con puertos declarados por su tipo
 * ([NodeKind]), conexiones puerto->puerto, parámetros validados contra
 * esquema y propiedades animables por nodo.
 *
 * El grafo es inmutable tras construirse con [GraphBuilder]; la validación
 * es una pasada separada que devuelve diagnósticos, no excepciones.
 */

/** Definición de un puerto en un [NodeKind]. */
data class PortDef(
    val name: PortName,
    val type: PortType,
    val required: Boolean = true,
    /** Valor por defecto si no se conecta (solo entradas opcionales). */
    val default: Value? = null,
) {
    init {
        require(default == null || default.type.coercibleTo(type)) {
            "default de $name (${default?.type}) no coercible a $type"
        }
        require(!required || default == null) { "puerto requerido $name con default" }
    }
}

/** Esquema de un parámetro estático de nodo. */
data class ParamDef(
    val name: String,
    val type: PortType,
    val required: Boolean = false,
    val default: Value? = null,
    /** Rango válido para SCALAR (inclusive); null = sin límite. */
    val min: Double? = null,
    val max: Double? = null,
    /** Valores permitidos para TEXT (enum textual); null = libre. */
    val allowedValues: Set<String>? = null,
) {
    init {
        require(name.isNotBlank()) { "param sin nombre" }
        require(default == null || default.type == type) { "default de $name con tipo distinto" }
        require(min == null || max == null || min <= max) { "rango de $name invertido" }
    }

    /** Diagnósticos de un valor concreto contra este esquema. */
    fun validate(
        value: Value,
        nodeId: NodeId,
        bag: DiagnosticBag,
    ) {
        if (value.type != type) {
            bag.error(
                DiagnosticCode.PARAM_TYPE_MISMATCH,
                "parámetro '$name' espera $type, recibió ${value.type}",
                nodeId = nodeId,
            )
            return
        }
        if (value is Value.Scalar) {
            if (!value.x.isFinite()) {
                bag.error(
                    DiagnosticCode.PARAM_OUT_OF_RANGE,
                    "parámetro '$name' no finito: ${value.x}",
                    nodeId = nodeId,
                )
            }
            if (min != null && value.x < min) {
                bag.error(
                    DiagnosticCode.PARAM_OUT_OF_RANGE,
                    "parámetro '$name'=${Value.fmt(value.x)} < mínimo ${Value.fmt(min)}",
                    nodeId = nodeId,
                )
            }
            if (max != null && value.x > max) {
                bag.error(
                    DiagnosticCode.PARAM_OUT_OF_RANGE,
                    "parámetro '$name'=${Value.fmt(value.x)} > máximo ${Value.fmt(max)}",
                    nodeId = nodeId,
                )
            }
        }
        if (value is Value.Text && allowedValues != null && value.s !in allowedValues) {
            bag.error(
                DiagnosticCode.PARAM_OUT_OF_RANGE,
                "parámetro '$name'='${value.s}' no está en ${allowedValues.sorted()}",
                nodeId = nodeId,
            )
        }
    }
}

/** Esquema de una propiedad animable de nodo (la escriben los tracks). */
data class PropertyDef(
    val name: String,
    val type: PortType,
    val default: Value,
) {
    init {
        require(name.isNotBlank()) { "propiedad sin nombre" }
        require(default.type == type) { "default de propiedad '$name' con tipo distinto" }
    }
}

/**
 * Tipo de nodo: puertos, parámetros y propiedades animables declarados.
 * Es el contrato que el compilador usa para validar sin conocer el render.
 */
data class NodeKind(
    val name: String,
    val inputs: List<PortDef> = emptyList(),
    val outputs: List<PortDef> = listOf(PortDef(PortName.OUT, PortType.IMAGE)),
    val params: List<ParamDef> = emptyList(),
    val properties: List<PropertyDef> = emptyList(),
    /** ¿Su salida depende del frame aunque no tenga propiedades animadas? */
    val timeDependent: Boolean = false,
    /** ¿Es caja negra (card/preset)? El compilador no entra en su interior. */
    val opaque: Boolean = false,
) {
    init {
        require(name.isNotBlank()) { "kind sin nombre" }
        require(inputs.map { it.name }.distinct().size == inputs.size) { "$name: entradas duplicadas" }
        require(outputs.map { it.name }.distinct().size == outputs.size) { "$name: salidas duplicadas" }
        require(params.map { it.name }.distinct().size == params.size) { "$name: params duplicados" }
        require(properties.map { it.name }.distinct().size == properties.size) {
            "$name: propiedades duplicadas"
        }
    }

    fun input(name: PortName): PortDef? = inputs.firstOrNull { it.name == name }

    fun output(name: PortName): PortDef? = outputs.firstOrNull { it.name == name }

    fun param(name: String): ParamDef? = params.firstOrNull { it.name == name }

    fun property(name: String): PropertyDef? = properties.firstOrNull { it.name == name }

    val primaryOutput: PortDef get() = outputs.first()
}

/** Registro de tipos de nodo conocidos por el compilador. */
class NodeKindRegistry(
    kinds: Collection<NodeKind> = emptyList(),
) {
    private val byName = LinkedHashMap<String, NodeKind>()

    init {
        kinds.forEach(::register)
    }

    fun register(kind: NodeKind): NodeKindRegistry {
        require(kind.name !in byName) { "kind duplicado: ${kind.name}" }
        byName[kind.name] = kind
        return this
    }

    fun get(name: String): NodeKind? = byName[name]

    fun contains(name: String): Boolean = name in byName

    fun names(): Set<String> = byName.keys.toSet()

    fun all(): List<NodeKind> = byName.values.toList()

    fun copy(): NodeKindRegistry = NodeKindRegistry(byName.values)
}

/** Conexión: puerto de entrada alimentado por (nodo, puerto de salida). */
data class Connection(
    val source: NodeId,
    val sourcePort: PortName = PortName.OUT,
) {
    override fun toString(): String = "$source.$sourcePort"
}

/**
 * Nodo del IR. [properties] guarda propiedades animables ya ligadas
 * (nombre -> Property<Value>); las no ligadas usan el default del kind.
 */
data class IrNode(
    val id: NodeId,
    val kind: String,
    val inputs: Map<PortName, Connection> = emptyMap(),
    val params: Map<String, Value> = emptyMap(),
    val properties: Map<String, Property<Value>> = emptyMap(),
) {
    fun paramOrDefault(def: ParamDef): Value? = params[def.name] ?: def.default

    fun propertyAt(
        name: String,
        frame: Frame,
        def: PropertyDef,
    ): Value = properties[name]?.at(frame) ?: def.default

    /** ¿Alguna propiedad ligada está animada? */
    val hasAnimatedProperties: Boolean get() = properties.values.any { it.isAnimated }
}

/** Composición: grafo con salida declarada + metadatos de tiempo/tamaño. */
data class Composition(
    val id: CompId,
    val graph: Graph,
    val output: NodeId,
    val fps: Fps = Fps.FPS_30,
    val size: Size = Size.VERTICAL_1080x1920,
    val durationFrames: Int = 0,
)

/**
 * Instancia de una composición dentro de otra (precomp): offset temporal,
 * reescala de tiempo y parámetros expuestos. Composición != instancia.
 */
data class CompInstance(
    val comp: CompId,
    val timeOffset: Frame = Frame.ZERO,
    val timeScale: Double = 1.0,
    val exposedParams: Map<String, Value> = emptyMap(),
) {
    init {
        require(timeScale > 0.0 && timeScale.isFinite()) { "timeScale inválido: $timeScale" }
    }

    /** Frame local de la precomp para un frame del padre. */
    fun localFrame(parentFrame: Frame): Frame = Frame(kotlin.math.floor((parentFrame - timeOffset) * timeScale + 0.5).toInt())
}

/**
 * Grafo inmutable. Las consultas (topo, niveles, ancestros) son puras y
 * deterministas: desempates siempre por [NodeId].
 */
class Graph(
    nodes: Collection<IrNode>,
) {
    val nodes: Map<NodeId, IrNode>
    private val dependentsIndex: Map<NodeId, List<NodeId>>

    init {
        val map = LinkedHashMap<NodeId, IrNode>()
        for (n in nodes) {
            require(n.id !in map) { "nodo duplicado en el grafo: ${n.id}" }
            map[n.id] = n
        }
        this.nodes = map
        val dep = HashMap<NodeId, MutableList<NodeId>>()
        for (n in map.values) {
            for (conn in n.inputs.values) {
                dep.getOrPut(conn.source) { mutableListOf() } += n.id
            }
        }
        dependentsIndex = dep.mapValues { (_, v) -> v.distinct().sorted() }
    }

    val size: Int get() = nodes.size

    fun node(id: NodeId): IrNode? = nodes[id]

    operator fun contains(id: NodeId): Boolean = id in nodes

    /** Nodos que dependen directamente de [id] (consumidores). */
    fun dependents(id: NodeId): List<NodeId> = dependentsIndex[id] ?: emptyList()

    /** Fuentes directas de [id] que existen en el grafo. */
    fun sources(id: NodeId): List<NodeId> =
        nodes[id]
            ?.inputs
            ?.values
            ?.map { it.source }
            ?.filter { it in nodes }
            ?.distinct()
            ?.sorted() ?: emptyList()

    /** Todos los ancestros transitivos de [id] (sin incluirlo). */
    fun ancestors(id: NodeId): Set<NodeId> = closure(id) { sources(it) }

    /** Todos los descendientes transitivos de [id] (sin incluirlo). */
    fun descendants(id: NodeId): Set<NodeId> = closure(id) { dependents(it) }

    private fun closure(
        start: NodeId,
        next: (NodeId) -> List<NodeId>,
    ): Set<NodeId> {
        val seen = LinkedHashSet<NodeId>()
        val stack = ArrayDeque<NodeId>()
        stack.addAll(next(start))
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (seen.add(cur)) stack.addAll(next(cur))
        }
        seen.remove(start)
        return seen
    }

    /** Subgrafo necesario para producir [output] (él + ancestros). */
    fun reachableFrom(output: NodeId): Set<NodeId> = if (output in nodes) ancestors(output) + output else emptySet()

    /**
     * Detecta un ciclo y devuelve su camino (nodos en orden, el primero
     * repetido al final) o null si el grafo es acíclico. DFS iterativo con
     * colores; orden de visita determinista por id.
     */
    fun findCycle(): List<NodeId>? {
        val color = HashMap<NodeId, Int>() // 1=en pila, 2=terminado
        val stack = mutableListOf<NodeId>()

        fun dfs(id: NodeId): List<NodeId>? {
            color[id] = 1
            stack += id
            for (src in sources(id)) {
                when (color[src]) {
                    1 -> {
                        val from = stack.indexOf(src)
                        return stack.subList(from, stack.size).toList() + src
                    }
                    null -> dfs(src)?.let { return it }
                }
            }
            stack.removeAt(stack.size - 1)
            color[id] = 2
            return null
        }

        for (id in nodes.keys.sorted()) {
            if (color[id] == null) dfs(id)?.let { return it }
        }
        return null
    }

    val isAcyclic: Boolean get() = findCycle() == null

    /**
     * Orden topológico determinista (Kahn, desempate por id): toda fuente
     * aparece antes que sus consumidores. Lanza si hay ciclo; validar antes.
     */
    fun topoOrder(): List<NodeId> {
        val indeg = HashMap<NodeId, Int>()
        for (id in nodes.keys) indeg[id] = sources(id).size
        val ready = java.util.PriorityQueue<NodeId>()
        indeg.filterValues { it == 0 }.keys.forEach(ready::add)
        val out = ArrayList<NodeId>(nodes.size)
        while (ready.isNotEmpty()) {
            val id = ready.poll()
            out += id
            for (d in dependents(id)) {
                val v = indeg.getValue(d) - 1
                indeg[d] = v
                if (v == 0) ready.add(d)
            }
        }
        require(out.size == nodes.size) { "ciclo: orden topológico imposible" }
        return out
    }

    /**
     * Niveles de paralelismo: nivel 0 = sin fuentes; nivel n = 1+max(nivel
     * de fuentes). Los nodos de un nivel pueden evaluarse en paralelo.
     */
    fun levels(): List<List<NodeId>> {
        val level = HashMap<NodeId, Int>()
        for (id in topoOrder()) {
            val srcs = sources(id)
            level[id] = if (srcs.isEmpty()) 0 else 1 + srcs.maxOf { level.getValue(it) }
        }
        if (level.isEmpty()) return emptyList()
        val maxLevel = level.values.max()
        return (0..maxLevel).map { l ->
            level.filterValues { it == l }.keys.sorted()
        }
    }

    /** Longitud del camino crítico (en nodos) hasta [output]. */
    fun criticalPathLength(output: NodeId): Int {
        if (output !in nodes) return 0
        val depth = HashMap<NodeId, Int>()
        for (id in topoOrder()) {
            val srcs = sources(id)
            depth[id] = if (srcs.isEmpty()) 1 else 1 + srcs.maxOf { depth.getValue(it) }
        }
        return depth[output] ?: 0
    }

    /** Nodos sin consumidores (salidas potenciales / basura). */
    fun sinks(): List<NodeId> = nodes.keys.filter { dependents(it).isEmpty() }.sorted()

    /** Nodos sin fuentes (hojas generadoras). */
    fun sources(): List<NodeId> = nodes.keys.filter { sources(it).isEmpty() }.sorted()

    /**
     * Validación completa contra el registro de kinds. Acumula en [bag]:
     * kinds/puertos desconocidos, tipos, entradas requeridas, parámetros,
     * propiedades, auto-bucles, ciclos y (si se da [output]) inalcanzables.
     */
    fun validate(
        registry: NodeKindRegistry,
        output: NodeId? = null,
    ): DiagnosticBag {
        val bag = DiagnosticBag()
        for (node in nodes.values.sortedBy { it.id }) {
            val kind = registry.get(node.kind)
            if (kind == null) {
                bag.error(
                    DiagnosticCode.UNKNOWN_KIND,
                    "tipo de nodo desconocido: '${node.kind}'",
                    nodeId = node.id,
                )
                continue
            }
            validateInputs(node, kind, registry, bag)
            validateParams(node, kind, bag)
            validateProperties(node, kind, bag)
        }
        findCycle()?.let { cycle ->
            bag.error(
                DiagnosticCode.CYCLE,
                "ciclo en el grafo: " + cycle.joinToString(" -> ") { it.value },
                nodeId = cycle.firstOrNull(),
            )
        }
        if (output != null) {
            if (output !in nodes) {
                bag.error(
                    DiagnosticCode.OUTPUT_MISSING,
                    "nodo de salida inexistente: $output",
                    nodeId = output,
                )
            } else {
                val reachable = reachableFrom(output)
                for (id in nodes.keys.sorted()) {
                    if (id !in reachable) {
                        bag.warning(
                            DiagnosticCode.UNREACHABLE_NODE,
                            "nodo no alcanzable desde la salida '$output'",
                            nodeId = id,
                        )
                    }
                }
            }
        }
        return bag
    }

    private fun validateInputs(
        node: IrNode,
        kind: NodeKind,
        registry: NodeKindRegistry,
        bag: DiagnosticBag,
    ) {
        for ((port, conn) in node.inputs.entries.sortedBy { it.key }) {
            val portDef = kind.input(port)
            if (portDef == null) {
                bag.error(
                    DiagnosticCode.UNKNOWN_PORT,
                    "'${kind.name}' no tiene puerto de entrada '$port'",
                    nodeId = node.id,
                    port = port,
                )
                continue
            }
            if (conn.source == node.id) {
                bag.error(
                    DiagnosticCode.SELF_LOOP,
                    "nodo conectado a sí mismo en '$port'",
                    nodeId = node.id,
                    port = port,
                )
                continue
            }
            val sourceNode = nodes[conn.source]
            if (sourceNode == null) {
                bag.error(
                    DiagnosticCode.UNKNOWN_NODE,
                    "entrada '$port' conecta a nodo inexistente '${conn.source}'",
                    nodeId = node.id,
                    port = port,
                )
                continue
            }
            val sourceKind = registry.get(sourceNode.kind) ?: continue
            val outDef = sourceKind.output(conn.sourcePort)
            if (outDef == null) {
                bag.error(
                    DiagnosticCode.UNKNOWN_PORT,
                    "'${sourceNode.kind}' no tiene puerto de salida '${conn.sourcePort}'",
                    nodeId = conn.source,
                    port = conn.sourcePort,
                )
                continue
            }
            if (!outDef.type.coercibleTo(portDef.type)) {
                bag.error(
                    DiagnosticCode.TYPE_MISMATCH,
                    "'$port' espera ${portDef.type}, recibe ${outDef.type} de '${conn.source}.${conn.sourcePort}'",
                    nodeId = node.id,
                    port = port,
                )
            }
        }
        for (portDef in kind.inputs) {
            if (portDef.required && portDef.name !in node.inputs) {
                bag.error(
                    DiagnosticCode.MISSING_REQUIRED_INPUT,
                    "entrada requerida '${portDef.name}' (${portDef.type}) sin conectar",
                    nodeId = node.id,
                    port = portDef.name,
                )
            }
        }
    }

    private fun validateParams(
        node: IrNode,
        kind: NodeKind,
        bag: DiagnosticBag,
    ) {
        for ((name, value) in node.params.entries.sortedBy { it.key }) {
            val def = kind.param(name)
            if (def == null) {
                bag.error(
                    DiagnosticCode.UNKNOWN_PARAM,
                    "'${kind.name}' no declara parámetro '$name'",
                    nodeId = node.id,
                )
            } else {
                def.validate(value, node.id, bag)
            }
        }
        for (def in kind.params) {
            if (def.required && def.name !in node.params && def.default == null) {
                bag.error(
                    DiagnosticCode.PARAM_MISSING,
                    "parámetro requerido '${def.name}' ausente",
                    nodeId = node.id,
                )
            }
        }
    }

    private fun validateProperties(
        node: IrNode,
        kind: NodeKind,
        bag: DiagnosticBag,
    ) {
        for ((name, _) in node.properties.entries.sortedBy { it.key }) {
            if (kind.property(name) == null) {
                bag.error(
                    DiagnosticCode.UNKNOWN_PROPERTY,
                    "'${kind.name}' no declara propiedad animable '$name'",
                    nodeId = node.id,
                )
            }
        }
    }
}

/** Constructor mutable con detección de duplicados y drivers múltiples. */
class GraphBuilder {
    private val nodes = LinkedHashMap<NodeId, IrNode>()
    val diagnostics = DiagnosticBag()

    fun add(node: IrNode): GraphBuilder {
        if (node.id in nodes) {
            diagnostics.error(
                DiagnosticCode.DUPLICATE_NODE,
                "nodo duplicado: '${node.id}'",
                nodeId = node.id,
            )
        } else {
            nodes[node.id] = node
        }
        return this
    }

    fun node(
        id: String,
        kind: String,
        inputs: Map<PortName, Connection> = emptyMap(),
        params: Map<String, Value> = emptyMap(),
        properties: Map<String, Property<Value>> = emptyMap(),
    ): GraphBuilder = add(IrNode(NodeId(id), kind, inputs, params, properties))

    /** Conecta [target].[port] desde [source].[sourcePort]; detecta doble driver. */
    fun connect(
        target: NodeId,
        port: PortName,
        source: NodeId,
        sourcePort: PortName = PortName.OUT,
    ): GraphBuilder {
        val node = nodes[target]
        if (node == null) {
            diagnostics.error(
                DiagnosticCode.UNKNOWN_NODE,
                "conexión a nodo inexistente '$target'",
                nodeId = target,
                port = port,
            )
            return this
        }
        if (port in node.inputs) {
            diagnostics.error(
                DiagnosticCode.MULTIPLE_DRIVERS,
                "puerto '$port' ya conectado desde '${node.inputs.getValue(port)}'",
                nodeId = target,
                port = port,
            )
            return this
        }
        nodes[target] = node.copy(inputs = node.inputs + (port to Connection(source, sourcePort)))
        return this
    }

    fun build(): Graph = Graph(nodes.values)

    fun ids(): Set<NodeId> = nodes.keys.toSet()
}
