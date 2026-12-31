package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*

/**
 * Documento de escena (idea 79): la autoría. Layers/tracks/cues declarativos
 * que el compilador baja a grafo IR tipado (idea 80).
 *
 * El documento es inmutable y serializable (ver SceneJson): es lo que emite
 * un director IA o la UI, y lo que se versiona/migra. El grafo compilado es
 * derivado: nunca se edita a mano ni se guarda como fuente de verdad.
 */

/** Fuente de valores de un track: keyframes, constante o expresión. */
sealed interface TrackSource {
    /** Tipo de puerto que produce; debe coincidir con la propiedad destino. */
    val valueType: PortType

    fun canonical(): String

    /** Materializa como Property<Value> lista para ligar al nodo. */
    fun toProperty(context: () -> ExprEnv): Property<Value>

    data class Constant(
        val value: Value,
    ) : TrackSource {
        override val valueType: PortType get() = value.type

        override fun canonical(): String = "const(${value.canonical()})"

        override fun toProperty(context: () -> ExprEnv): Property<Value> = Property.Constant(value) { it.canonical() }
    }

    data class ScalarKeys(
        val keys: List<Keyframe<Double>>,
        val extrapolation: Extrapolation = Extrapolation.CLAMP,
    ) : TrackSource {
        override val valueType: PortType = PortType.SCALAR

        override fun canonical(): String = Property.scalarKeys(keys, extrapolation).canonical()

        override fun toProperty(context: () -> ExprEnv): Property<Value> =
            Property.valueKeys(
                keys.map { Keyframe(it.frame, Value.Scalar(it.value), it.easingToNext, it.interpolation) },
                extrapolation,
            )
    }

    data class Vec2Keys(
        val keys: List<Keyframe<Value.Vec2>>,
        val extrapolation: Extrapolation = Extrapolation.CLAMP,
    ) : TrackSource {
        override val valueType: PortType = PortType.VEC2

        override fun canonical(): String = Property.vec2Keys(keys, extrapolation).canonical()

        override fun toProperty(context: () -> ExprEnv): Property<Value> =
            Property.valueKeys(
                keys.map { Keyframe(it.frame, it.value as Value, it.easingToNext, it.interpolation) },
                extrapolation,
            )
    }

    data class ColorKeys(
        val keys: List<Keyframe<Value.Color>>,
        val extrapolation: Extrapolation = Extrapolation.CLAMP,
    ) : TrackSource {
        override val valueType: PortType = PortType.COLOR

        override fun canonical(): String = Property.colorKeys(keys, extrapolation).canonical()

        override fun toProperty(context: () -> ExprEnv): Property<Value> =
            Property.valueKeys(
                keys.map { Keyframe(it.frame, it.value as Value, it.easingToNext, it.interpolation) },
                extrapolation,
            )
    }

    data class TextKeys(
        val keys: List<Keyframe<String>>,
    ) : TrackSource {
        override val valueType: PortType = PortType.TEXT

        override fun canonical(): String = Property.textKeys(keys).canonical()

        override fun toProperty(context: () -> ExprEnv): Property<Value> =
            Property.valueKeys(
                keys.map {
                    Keyframe(it.frame, Value.Text(it.value) as Value, it.easingToNext, Interpolation.HOLD)
                },
            )
    }

    data class BoolKeys(
        val keys: List<Keyframe<Boolean>>,
    ) : TrackSource {
        override val valueType: PortType = PortType.BOOL

        override fun canonical(): String = Property.boolKeys(keys).canonical()

        override fun toProperty(context: () -> ExprEnv): Property<Value> =
            Property.valueKeys(
                keys.map {
                    Keyframe(it.frame, Value.Bool(it.value) as Value, it.easingToNext, Interpolation.HOLD)
                },
            )
    }

    /** Expresión escalar; se parsea/valida en compilación, no antes. */
    data class Expression(
        val source: String,
    ) : TrackSource {
        override val valueType: PortType = PortType.SCALAR

        override fun canonical(): String =
            try {
                "expr(${ExprParser.parse(source).canonical()})"
            } catch (e: ExprException) {
                "expr-invalid(${Value.escape(source)})"
            }

        override fun toProperty(context: () -> ExprEnv): Property<Value> {
            val expr = ExprParser.parse(source)
            val driven = Property.ExpressionDriven(expr, context)
            return Property.Derived(
                { f -> Value.Scalar(driven.at(f)) },
                driven.canonical(),
                driven.isAnimated,
            )
        }
    }
}

/**
 * Layer del documento. El orden en [SceneDoc.layers] es el orden z
 * (primero = fondo). [inputs] conecta puertos explícitos a otros layers;
 * sin inputs explícitos, el compilador encadena composites por z.
 */
data class LayerDoc(
    val id: LayerId,
    val kind: String,
    val range: FrameRange,
    val params: Map<String, Value> = emptyMap(),
    val inputs: Map<PortName, LayerId> = emptyMap(),
    /** Propiedades constantes iniciales (los tracks las pisan si apuntan ahí). */
    val properties: Map<String, Value> = emptyMap(),
    val enabled: Boolean = true,
)

/** Track: escribe una propiedad animable de un layer en el tiempo. */
data class TrackDoc(
    val id: TrackId,
    val layer: LayerId,
    val property: String,
    val source: TrackSource,
    /** Rango donde el track manda; null = todo el rango del layer. */
    val range: FrameRange? = null,
)

enum class CueKind { MARKER, AUDIO_HIT, TEXT_REVEAL, CAMERA, CUSTOM }

/** Cue: evento puntual en un frame (golpe de audio, reveal, marcador). */
data class CueDoc(
    val id: CueId,
    val frame: Frame,
    val label: String,
    val kind: CueKind = CueKind.MARKER,
    val payload: Map<String, String> = emptyMap(),
)

/** Documento completo de una escena. */
data class SceneDoc(
    val name: String,
    val fps: Fps = Fps.FPS_30,
    val size: Size = Size.VERTICAL_1080x1920,
    val durationFrames: Int,
    val layers: List<LayerDoc> = emptyList(),
    val tracks: List<TrackDoc> = emptyList(),
    val cues: List<CueDoc> = emptyList(),
    /** Variables de escena disponibles en expresiones. */
    val variables: Map<String, Double> = emptyMap(),
) {
    val durationRange: FrameRange get() = FrameRange.of(0, durationFrames)
    val durationSeconds: Double get() = fps.durationSeconds(durationFrames)

    fun layer(id: LayerId): LayerDoc? = layers.firstOrNull { it.id == id }

    fun track(id: TrackId): TrackDoc? = tracks.firstOrNull { it.id == id }

    fun cue(id: CueId): CueDoc? = cues.firstOrNull { it.id == id }

    fun tracksFor(
        layer: LayerId,
        property: String,
    ): List<TrackDoc> = tracks.filter { it.layer == layer && it.property == property }

    /** Entorno de expresiones de la escena (sin frame; se inyecta al evaluar). */
    fun exprEnv(): ExprEnv =
        ExprEnv(
            vars = variables,
            fps = fps,
            durationFrames = durationFrames,
        )

    /**
     * Validación estructural del documento (sin registro de kinds):
     * duplicados, rangos, referencias, solapes de tracks, cues.
     * La validación semántica (kinds/puertos/tipos) es del compilador.
     */
    fun validateStructure(): DiagnosticBag {
        val bag = DiagnosticBag()
        if (name.isBlank()) {
            bag.warning(DiagnosticCode.EMPTY_SCENE, "escena sin nombre")
        }
        if (durationFrames <= 0) {
            bag.error(
                DiagnosticCode.INVALID_DURATION,
                "duración inválida: $durationFrames frames",
            )
        }
        if (layers.none { it.enabled }) {
            bag.error(DiagnosticCode.EMPTY_SCENE, "escena sin layers habilitados")
        }

        layers.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            bag.error(DiagnosticCode.DUPLICATE_LAYER, "layer duplicado: '$it'", layerId = it)
        }
        tracks.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            bag.error(DiagnosticCode.DUPLICATE_TRACK, "track duplicado: '$it'", trackId = it)
        }
        cues.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            bag.error(DiagnosticCode.DUPLICATE_CUE, "cue duplicado: '$it'", cueId = it)
        }

        val layerIds = layers.map { it.id }.toSet()
        for (layer in layers) {
            if (layer.range.isEmpty) {
                bag.error(
                    DiagnosticCode.INVALID_RANGE,
                    "layer '${layer.id}' con rango vacío ${layer.range}",
                    layerId = layer.id,
                )
            }
            if (durationFrames > 0 && layer.range.intersect(durationRange) == null) {
                bag.error(
                    DiagnosticCode.RANGE_OUTSIDE_DURATION,
                    "layer '${layer.id}' fuera de la duración [0,$durationFrames)",
                    layerId = layer.id,
                )
            } else if (durationFrames > 0 &&
                (layer.range.start < Frame.ZERO || layer.range.endExclusive > Frame(durationFrames))
            ) {
                bag.warning(
                    DiagnosticCode.RANGE_OUTSIDE_DURATION,
                    "layer '${layer.id}' se extiende fuera de la duración; se recorta al compilar",
                    layerId = layer.id,
                )
            }
            for ((port, ref) in layer.inputs) {
                if (ref !in layerIds) {
                    bag.error(
                        DiagnosticCode.UNKNOWN_LAYER,
                        "layer '${layer.id}'.$port referencia layer inexistente '$ref'",
                        layerId = layer.id,
                        port = port,
                    )
                }
                if (ref == layer.id) {
                    bag.error(
                        DiagnosticCode.SELF_LOOP,
                        "layer '${layer.id}' se referencia a sí mismo en '$port'",
                        layerId = layer.id,
                        port = port,
                    )
                }
            }
            for (varName in variables.keys) {
                if (varName in ExprEnv.BUILTIN_VARS) {
                    bag.error(
                        DiagnosticCode.UNKNOWN_VARIABLE,
                        "variable de escena '$varName' pisa una builtin",
                    )
                }
            }
        }

        for (track in tracks) {
            if (track.layer !in layerIds) {
                bag.error(
                    DiagnosticCode.TRACK_TARGET_MISSING,
                    "track '${track.id}' apunta a layer inexistente '${track.layer}'",
                    trackId = track.id,
                    layerId = track.layer,
                )
            }
            if (track.range != null && track.range.isEmpty) {
                bag.error(
                    DiagnosticCode.INVALID_RANGE,
                    "track '${track.id}' con rango vacío",
                    trackId = track.id,
                )
            }
            validateTrackKeys(track, bag)
        }
        // Solape: dos tracks sobre la misma propiedad con rangos que se cruzan.
        val byTarget = tracks.groupBy { it.layer to it.property }
        for ((target, group) in byTarget) {
            if (group.size < 2) continue
            val layerRange = layer(target.first)?.range
            val ranges = group.map { it to (it.range ?: layerRange) }
            for (i in ranges.indices) {
                for (j in i + 1 until ranges.size) {
                    val (a, ra) = ranges[i]
                    val (b, rb) = ranges[j]
                    if (ra != null && rb != null && ra.overlaps(rb)) {
                        bag.error(
                            DiagnosticCode.TRACK_OVERLAP,
                            "tracks '${a.id}' y '${b.id}' escriben '${target.first}.${target.second}' " +
                                "en frames solapados",
                            trackId = b.id,
                            layerId = target.first,
                        )
                    }
                }
            }
        }

        for (cue in cues) {
            if (cue.frame < Frame.ZERO || cue.frame >= Frame(durationFrames)) {
                bag.error(
                    DiagnosticCode.CUE_OUTSIDE_DURATION,
                    "cue '${cue.id}' en ${cue.frame} fuera de [0,$durationFrames)",
                    cueId = cue.id,
                )
            }
            if (cue.label.isBlank()) {
                bag.warning(
                    DiagnosticCode.CUE_OUTSIDE_DURATION,
                    "cue '${cue.id}' sin etiqueta",
                    cueId = cue.id,
                )
            }
        }
        return bag
    }

    private fun validateTrackKeys(
        track: TrackDoc,
        bag: DiagnosticBag,
    ) {
        fun <T> checkKeys(keys: List<Keyframe<T>>) {
            if (keys.isEmpty()) {
                bag.error(
                    DiagnosticCode.INVALID_RANGE,
                    "track '${track.id}' sin keyframes",
                    trackId = track.id,
                )
                return
            }
            val dup = keys.groupBy { it.frame }.filterValues { it.size > 1 }.keys
            for (f in dup) {
                bag.error(
                    DiagnosticCode.KEYFRAME_DUPLICATE,
                    "track '${track.id}': keyframes duplicados en $f",
                    trackId = track.id,
                )
            }
        }
        when (val s = track.source) {
            is TrackSource.ScalarKeys -> checkKeys(s.keys)
            is TrackSource.Vec2Keys -> checkKeys(s.keys)
            is TrackSource.ColorKeys -> checkKeys(s.keys)
            is TrackSource.TextKeys -> checkKeys(s.keys)
            is TrackSource.BoolKeys -> checkKeys(s.keys)
            is TrackSource.Constant, is TrackSource.Expression -> Unit
        }
    }
}
