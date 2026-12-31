package com.rotalex.videostudio.core.engine.scene.ir

/**
 * Diagnósticos estructurados del compilador y del validador del IR.
 *
 * Nunca se lanzan excepciones por errores del documento: se acumulan
 * diagnósticos con código estable (para tests y para la UI), severidad,
 * ubicación (nodo/puerto/layer/track/cue) y mensaje humano en español.
 * Los códigos son API: no se renumeran, solo se agregan.
 */
enum class Severity { ERROR, WARNING, INFO }

enum class DiagnosticCode(
    val description: String,
) {
    // Documento / DSL (1xxx)
    DUPLICATE_LAYER("layer duplicado"),
    DUPLICATE_TRACK("track duplicado"),
    DUPLICATE_CUE("cue duplicado"),
    DUPLICATE_NODE("nodo duplicado"),
    UNKNOWN_LAYER("referencia a layer inexistente"),
    UNKNOWN_NODE("referencia a nodo inexistente"),
    UNKNOWN_KIND("tipo de nodo/layer desconocido"),
    UNKNOWN_PORT("puerto inexistente en el tipo de nodo"),
    UNKNOWN_PARAM("parámetro no declarado en el tipo de nodo"),
    UNKNOWN_PROPERTY("propiedad animable no declarada"),
    UNKNOWN_VARIABLE("variable de expresión no declarada"),
    INVALID_RANGE("rango de frames inválido"),
    RANGE_OUTSIDE_DURATION("rango fuera de la duración de la escena"),
    CUE_OUTSIDE_DURATION("cue fuera de la duración de la escena"),
    TRACK_OVERLAP("dos tracks escriben la misma propiedad en frames solapados"),
    TRACK_TARGET_MISSING("track apunta a layer/propiedad inexistente"),
    TRACK_TYPE_MISMATCH("tipo del track incompatible con la propiedad"),
    EMPTY_SCENE("escena sin layers"),
    INVALID_FPS("fps inválido"),
    INVALID_SIZE("tamaño inválido"),
    INVALID_DURATION("duración inválida"),

    // Grafo / tipos (2xxx)
    TYPE_MISMATCH("tipo de puerto incompatible"),
    MISSING_REQUIRED_INPUT("entrada requerida sin conectar"),
    MULTIPLE_DRIVERS("puerto de entrada con más de una conexión"),
    CYCLE("ciclo en el grafo"),
    SELF_LOOP("nodo conectado a sí mismo"),
    UNREACHABLE_NODE("nodo no alcanzable desde la salida"),
    OUTPUT_MISSING("nodo de salida inexistente"),
    PARAM_TYPE_MISMATCH("tipo de parámetro incompatible"),
    PARAM_OUT_OF_RANGE("parámetro fuera de rango"),
    PARAM_MISSING("parámetro requerido ausente"),

    // Expresiones / keyframes (3xxx)
    EXPRESSION_PARSE("error de sintaxis en expresión"),
    EXPRESSION_EVAL("error al evaluar expresión"),
    KEYFRAME_DUPLICATE("keyframes duplicados en el mismo frame"),
    KEYFRAME_TYPE_MIX("keyframes de tipos mezclados"),
    EASING_UNKNOWN("easing desconocido"),

    // Serialización / migración (4xxx)
    JSON_PARSE("JSON inválido"),
    SCHEMA_VERSION_UNKNOWN("versión de esquema desconocida"),
    SCHEMA_FIELD_MISSING("campo requerido ausente en el documento"),
    SCHEMA_FIELD_TYPE("tipo de campo incorrecto en el documento"),
    MIGRATION_FAILED("migración de versión fallida"),
    MIGRATION_APPLIED("migración de versión aplicada"),
}

data class Diagnostic(
    val severity: Severity,
    val code: DiagnosticCode,
    val message: String,
    val nodeId: NodeId? = null,
    val port: PortName? = null,
    val layerId: LayerId? = null,
    val trackId: TrackId? = null,
    val cueId: CueId? = null,
    /** Posición en el texto fuente (expresión/JSON), si aplica. */
    val position: Int = -1,
) {
    val isError: Boolean get() = severity == Severity.ERROR

    fun location(): String =
        buildString {
            nodeId?.let { append(it.value) }
            port?.let {
                if (isNotEmpty()) append('.')
                append(it.value)
            }
            layerId?.let {
                if (isNotEmpty()) append(' ')
                append("layer:").append(it.value)
            }
            trackId?.let {
                if (isNotEmpty()) append(' ')
                append("track:").append(it.value)
            }
            cueId?.let {
                if (isNotEmpty()) append(' ')
                append("cue:").append(it.value)
            }
            if (position >= 0) {
                if (isNotEmpty()) append(' ')
                append('@').append(position)
            }
        }

    override fun toString(): String {
        val loc = location()
        return "[${severity.name} ${code.name}]" +
            (if (loc.isNotEmpty()) " $loc:" else "") + " $message"
    }

    companion object {
        fun error(
            code: DiagnosticCode,
            message: String,
            nodeId: NodeId? = null,
            port: PortName? = null,
        ) = Diagnostic(Severity.ERROR, code, message, nodeId = nodeId, port = port)

        fun warning(
            code: DiagnosticCode,
            message: String,
            nodeId: NodeId? = null,
            port: PortName? = null,
        ) = Diagnostic(Severity.WARNING, code, message, nodeId = nodeId, port = port)
    }
}

/** Acumulador ordenado y deduplicado de diagnósticos. */
class DiagnosticBag {
    private val items = mutableListOf<Diagnostic>()
    private val seen = mutableSetOf<Diagnostic>()

    fun add(d: Diagnostic) {
        if (seen.add(d)) items += d
    }

    fun addAll(ds: Iterable<Diagnostic>) = ds.forEach(::add)

    fun error(
        code: DiagnosticCode,
        message: String,
        nodeId: NodeId? = null,
        port: PortName? = null,
        layerId: LayerId? = null,
        trackId: TrackId? = null,
        cueId: CueId? = null,
        position: Int = -1,
    ) = add(Diagnostic(Severity.ERROR, code, message, nodeId, port, layerId, trackId, cueId, position))

    fun warning(
        code: DiagnosticCode,
        message: String,
        nodeId: NodeId? = null,
        port: PortName? = null,
        layerId: LayerId? = null,
        trackId: TrackId? = null,
        cueId: CueId? = null,
        position: Int = -1,
    ) = add(Diagnostic(Severity.WARNING, code, message, nodeId, port, layerId, trackId, cueId, position))

    fun info(
        code: DiagnosticCode,
        message: String,
    ) = add(Diagnostic(Severity.INFO, code, message))

    val all: List<Diagnostic> get() = items.toList()
    val errors: List<Diagnostic> get() = items.filter { it.isError }
    val warnings: List<Diagnostic> get() = items.filter { it.severity == Severity.WARNING }
    val hasErrors: Boolean get() = items.any { it.isError }
    val isEmpty: Boolean get() = items.isEmpty()

    fun codes(): List<DiagnosticCode> = items.map { it.code }

    fun has(code: DiagnosticCode): Boolean = items.any { it.code == code }

    /** Orden estable para reportes: severidad, código, ubicación, mensaje. */
    fun sorted(): List<Diagnostic> =
        items.sortedWith(
            compareBy<Diagnostic> { it.severity.ordinal }
                .thenBy { it.code.name }
                .thenBy { it.location() }
                .thenBy { it.message },
        )

    fun render(): String = sorted().joinToString("\n") { it.toString() }
}
