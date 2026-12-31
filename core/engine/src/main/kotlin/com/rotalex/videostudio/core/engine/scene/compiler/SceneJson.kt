package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*

/**
 * Serialización del documento de escena a JSON propio, con versiones.
 *
 * Versiones del esquema:
 *  - v1 (legado): fps numérico, width/height sueltos, layers con
 *    name/start/end y params como strings sin tipo ("0.5", "#0A1128").
 *  - v2: fps racional, size, rangos [start,end), params tipados
 *    ({t,v}), cues. Sin tracks ni variables.
 *  - v3 (actual): + variables, tracks (keyframes/expresión/constante),
 *    inputs explícitos, propiedades constantes, cue kind/payload,
 *    enabled por layer.
 *
 * Lectura: detecta versión, migra paso a paso (v1->v2->v3) registrando
 * diagnóstico INFO por migración, y recién entonces construye el
 * [SceneDoc] validando tipos de campo. Escritura: siempre v3 canónico
 * (claves ordenadas) para diffs y hash de documento estables.
 */
object SceneJson {
    const val CURRENT_VERSION = 3
    const val MIN_SUPPORTED_VERSION = 1

    data class ReadResult(
        val doc: SceneDoc?,
        val diagnostics: DiagnosticBag,
    ) {
        val isSuccess: Boolean get() = doc != null && !diagnostics.hasErrors
    }

    // ---------------- Escritura (v3) ----------------

    fun write(
        doc: SceneDoc,
        pretty: Boolean = false,
    ): String = JsonWriter.write(toJson(doc), canonical = true, indent = if (pretty) "  " else null)

    fun toJson(doc: SceneDoc): JsonValue.Obj =
        JsonValue.obj(
            "version" to JsonValue.num(CURRENT_VERSION),
            "name" to JsonValue.str(doc.name),
            "fps" to
                JsonValue.obj(
                    "num" to JsonValue.num(doc.fps.numerator),
                    "den" to JsonValue.num(doc.fps.denominator),
                ),
            "size" to
                JsonValue.obj(
                    "width" to JsonValue.num(doc.size.width),
                    "height" to JsonValue.num(doc.size.height),
                ),
            "durationFrames" to JsonValue.num(doc.durationFrames),
            "variables" to
                JsonValue.Obj(
                    doc.variables.mapValues { JsonValue.num(it.value) },
                ),
            "layers" to JsonValue.arr(doc.layers.map(::layerToJson)),
            "tracks" to JsonValue.arr(doc.tracks.map(::trackToJson)),
            "cues" to JsonValue.arr(doc.cues.map(::cueToJson)),
        )

    private fun layerToJson(layer: LayerDoc): JsonValue.Obj =
        JsonValue.obj(
            "id" to JsonValue.str(layer.id.value),
            "kind" to JsonValue.str(layer.kind),
            "range" to
                JsonValue.arr(
                    listOf(
                        JsonValue.num(layer.range.start.index),
                        JsonValue.num(layer.range.endExclusive.index),
                    ),
                ),
            "enabled" to JsonValue.bool(layer.enabled),
            "params" to JsonValue.Obj(layer.params.mapValues { valueToJson(it.value) }),
            "inputs" to
                JsonValue.Obj(
                    layer.inputs
                        .mapKeys { it.key.value }
                        .mapValues { JsonValue.str(it.value.value) },
                ),
            "properties" to
                JsonValue.Obj(
                    layer.properties.mapValues { valueToJson(it.value) },
                ),
        )

    private fun trackToJson(track: TrackDoc): JsonValue.Obj {
        val fields =
            linkedMapOf<String, JsonValue>(
                "id" to JsonValue.str(track.id.value),
                "layer" to JsonValue.str(track.layer.value),
                "property" to JsonValue.str(track.property),
                "source" to sourceToJson(track.source),
            )
        track.range?.let {
            fields["range"] =
                JsonValue.arr(
                    listOf(JsonValue.num(it.start.index), JsonValue.num(it.endExclusive.index)),
                )
        }
        return JsonValue.Obj(fields)
    }

    private fun <T> keysToJson(
        keys: List<Keyframe<T>>,
        encode: (T) -> JsonValue,
    ): JsonValue.Arr =
        JsonValue.arr(
            keys.map { k ->
                val items =
                    mutableListOf<JsonValue>(
                        JsonValue.num(k.frame.index),
                        encode(k.value),
                        JsonValue.str(k.easingToNext.canonicalName),
                    )
                if (k.interpolation == Interpolation.HOLD) items += JsonValue.str("hold")
                JsonValue.arr(items)
            },
        )

    private fun sourceToJson(source: TrackSource): JsonValue.Obj =
        when (source) {
            is TrackSource.Constant ->
                JsonValue.obj(
                    "kind" to JsonValue.str("constant"),
                    "value" to valueToJson(source.value),
                )
            is TrackSource.Expression ->
                JsonValue.obj(
                    "kind" to JsonValue.str("expression"),
                    "source" to JsonValue.str(source.source),
                )
            is TrackSource.ScalarKeys ->
                JsonValue.obj(
                    "kind" to JsonValue.str("scalarKeys"),
                    "extrapolation" to JsonValue.str(source.extrapolation.name.lowercase()),
                    "keys" to keysToJson(source.keys) { JsonValue.num(it) },
                )
            is TrackSource.Vec2Keys ->
                JsonValue.obj(
                    "kind" to JsonValue.str("vec2Keys"),
                    "extrapolation" to JsonValue.str(source.extrapolation.name.lowercase()),
                    "keys" to
                        keysToJson(source.keys) {
                            JsonValue.arr(listOf(JsonValue.num(it.x), JsonValue.num(it.y)))
                        },
                )
            is TrackSource.ColorKeys ->
                JsonValue.obj(
                    "kind" to JsonValue.str("colorKeys"),
                    "extrapolation" to JsonValue.str(source.extrapolation.name.lowercase()),
                    "keys" to
                        keysToJson(source.keys) {
                            JsonValue.arr(
                                listOf(
                                    JsonValue.num(it.r),
                                    JsonValue.num(it.g),
                                    JsonValue.num(it.b),
                                    JsonValue.num(it.a),
                                ),
                            )
                        },
                )
            is TrackSource.TextKeys ->
                JsonValue.obj(
                    "kind" to JsonValue.str("textKeys"),
                    "keys" to keysToJson(source.keys) { JsonValue.str(it) },
                )
            is TrackSource.BoolKeys ->
                JsonValue.obj(
                    "kind" to JsonValue.str("boolKeys"),
                    "keys" to keysToJson(source.keys) { JsonValue.bool(it) },
                )
        }

    private fun cueToJson(cue: CueDoc): JsonValue.Obj =
        JsonValue.obj(
            "id" to JsonValue.str(cue.id.value),
            "frame" to JsonValue.num(cue.frame.index),
            "label" to JsonValue.str(cue.label),
            "kind" to JsonValue.str(cue.kind.name.lowercase()),
            "payload" to JsonValue.Obj(cue.payload.mapValues { JsonValue.str(it.value) }),
        )

    /** Codificación tipada de [Value]: {"t": tipo, "v": datos}. */
    fun valueToJson(value: Value): JsonValue.Obj {
        val v: JsonValue =
            when (value) {
                is Value.Scalar -> JsonValue.num(value.x)
                is Value.Vec2 -> JsonValue.arr(listOf(JsonValue.num(value.x), JsonValue.num(value.y)))
                is Value.Vec3 ->
                    JsonValue.arr(
                        listOf(JsonValue.num(value.x), JsonValue.num(value.y), JsonValue.num(value.z)),
                    )
                is Value.Color ->
                    JsonValue.arr(
                        listOf(
                            JsonValue.num(value.r),
                            JsonValue.num(value.g),
                            JsonValue.num(value.b),
                            JsonValue.num(value.a),
                        ),
                    )
                is Value.Transform ->
                    JsonValue.arr(
                        listOf(value.a, value.b, value.c, value.d, value.tx, value.ty)
                            .map { JsonValue.num(it) },
                    )
                is Value.Text -> JsonValue.str(value.s)
                is Value.Bool -> JsonValue.bool(value.b)
                is Value.ImageRef ->
                    JsonValue.obj(
                        "asset" to JsonValue.str(value.assetId),
                        "width" to JsonValue.num(value.size.width),
                        "height" to JsonValue.num(value.size.height),
                    )
                is Value.MaskRef ->
                    JsonValue.obj(
                        "asset" to JsonValue.str(value.assetId),
                        "width" to JsonValue.num(value.size.width),
                        "height" to JsonValue.num(value.size.height),
                    )
                is Value.AudioRef ->
                    JsonValue.obj(
                        "asset" to JsonValue.str(value.assetId),
                        "sampleRate" to JsonValue.num(value.sampleRate),
                        "channels" to JsonValue.num(value.channels),
                    )
                is Value.Pose ->
                    JsonValue.obj(
                        "bones" to JsonValue.arr(value.boneNames.map { JsonValue.str(it) }),
                        "angles" to JsonValue.arr(value.angles.map { JsonValue.num(it) }),
                    )
            }
        return JsonValue.obj(
            "t" to JsonValue.str(value.type.canonical),
            "v" to v,
        )
    }

    // ---------------- Lectura + migración ----------------

    fun read(text: String): ReadResult {
        val bag = DiagnosticBag()
        val root = JsonParser.parseOrDiagnostic(text, bag) ?: return ReadResult(null, bag)
        val obj = root as? JsonValue.Obj
        if (obj == null) {
            bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "la raíz del documento debe ser un objeto")
            return ReadResult(null, bag)
        }
        val migrated = migrateToCurrent(obj, bag) ?: return ReadResult(null, bag)
        val doc = docFromJsonV3(migrated, bag)
        return ReadResult(if (bag.hasErrors) null else doc, bag)
    }

    /** Versión declarada; ausente = v1 legado (con aviso). */
    fun detectVersion(
        obj: JsonValue.Obj,
        bag: DiagnosticBag,
    ): Int? {
        val raw = obj["version"]
        if (raw == null) {
            bag.warning(
                DiagnosticCode.SCHEMA_VERSION_UNKNOWN,
                "documento sin campo 'version'; se asume v1 legado",
            )
            return 1
        }
        val version = (raw as? JsonValue.Num)?.asInt()
        if (version == null) {
            bag.error(
                DiagnosticCode.SCHEMA_FIELD_TYPE,
                "campo 'version' debe ser un entero",
            )
            return null
        }
        if (version < MIN_SUPPORTED_VERSION || version > CURRENT_VERSION) {
            bag.error(
                DiagnosticCode.SCHEMA_VERSION_UNKNOWN,
                "versión de esquema $version no soportada " +
                    "(soportadas: $MIN_SUPPORTED_VERSION..$CURRENT_VERSION)",
            )
            return null
        }
        return version
    }

    /** Migra un documento JSON a la versión actual, paso a paso. */
    fun migrateToCurrent(
        obj: JsonValue.Obj,
        bag: DiagnosticBag,
    ): JsonValue.Obj? {
        var version = detectVersion(obj, bag) ?: return null
        var current = obj
        while (version < CURRENT_VERSION) {
            current = when (version) {
                1 -> migrateV1ToV2(current, bag)
                2 -> migrateV2ToV3(current, bag)
                else -> {
                    bag.error(
                        DiagnosticCode.MIGRATION_FAILED,
                        "sin ruta de migración desde v$version",
                    )
                    return null
                }
            } ?: return null
            bag.info(
                DiagnosticCode.MIGRATION_APPLIED,
                "documento migrado de v$version a v${version + 1}",
            )
            version++
        }
        return current
    }

    /**
     * v1 -> v2: fps numérico a racional, width/height a size, layers
     * name/start/end a id/range, params string a valores tipados
     * (número -> scalar, "#RRGGBB" -> color sRGB, "true/false" -> bool,
     * resto -> text).
     */
    internal fun migrateV1ToV2(
        obj: JsonValue.Obj,
        bag: DiagnosticBag,
    ): JsonValue.Obj? {
        val fpsNum = (obj["fps"] as? JsonValue.Num)?.value ?: 30.0
        val fps = fpsFromDouble(fpsNum)
        val layers = (obj["layers"] as? JsonValue.Arr)?.items ?: emptyList()
        val migratedLayers =
            layers.map { item ->
                val layer = item as? JsonValue.Obj ?: JsonValue.Obj(emptyMap())
                val name =
                    (layer["name"] as? JsonValue.Str)?.value
                        ?: (layer["id"] as? JsonValue.Str)?.value ?: ""
                val start = (layer["start"] as? JsonValue.Num)?.asInt() ?: 0
                val end =
                    (layer["end"] as? JsonValue.Num)?.asInt()
                        ?: (obj["duration"] as? JsonValue.Num)?.asInt() ?: 0
                val params = (layer["params"] as? JsonValue.Obj)?.fields ?: emptyMap()
                JsonValue.obj(
                    "id" to JsonValue.str(name),
                    "kind" to JsonValue.str((layer["kind"] as? JsonValue.Str)?.value ?: ""),
                    "range" to JsonValue.arr(listOf(JsonValue.num(start), JsonValue.num(end))),
                    "params" to
                        JsonValue.Obj(
                            params.mapValues { (_, v) -> migrateV1Param(v) },
                        ),
                )
            }
        if (layers.isEmpty()) {
            bag.warning(DiagnosticCode.SCHEMA_FIELD_MISSING, "documento v1 sin layers")
        }
        return JsonValue.obj(
            "version" to JsonValue.num(2),
            "name" to JsonValue.str((obj["name"] as? JsonValue.Str)?.value ?: ""),
            "fps" to
                JsonValue.obj(
                    "num" to JsonValue.num(fps.numerator),
                    "den" to JsonValue.num(fps.denominator),
                ),
            "size" to
                JsonValue.obj(
                    "width" to JsonValue.num((obj["width"] as? JsonValue.Num)?.asInt() ?: 1080),
                    "height" to JsonValue.num((obj["height"] as? JsonValue.Num)?.asInt() ?: 1920),
                ),
            "durationFrames" to
                JsonValue.num(
                    (obj["duration"] as? JsonValue.Num)?.asInt()
                        ?: (obj["durationFrames"] as? JsonValue.Num)?.asInt() ?: 0,
                ),
            "layers" to JsonValue.arr(migratedLayers),
            "cues" to (obj["cues"] ?: JsonValue.arr(emptyList())),
        )
    }

    private fun migrateV1Param(v: JsonValue): JsonValue {
        if (v is JsonValue.Obj && v.has("t")) return v // ya tipado
        val s =
            (v as? JsonValue.Str)?.value
                ?: return when (v) {
                    is JsonValue.Num -> valueToJson(Value.Scalar(v.value))
                    is JsonValue.Bool -> valueToJson(Value.Bool(v.value))
                    else -> valueToJson(Value.Text(""))
                }
        val asNumber = s.toDoubleOrNull()
        return when {
            asNumber != null && asNumber.isFinite() -> valueToJson(Value.Scalar(asNumber))
            s == "true" || s == "false" -> valueToJson(Value.Bool(s == "true"))
            HEX_COLOR.matches(s) -> {
                val hex = s.removePrefix("#").toInt(16)
                valueToJson(Value.Color.fromSrgbHex(hex))
            }
            else -> valueToJson(Value.Text(s))
        }
    }

    private val HEX_COLOR = Regex("#[0-9a-fA-F]{6}")

    /** v2 -> v3: agrega variables/tracks vacíos, enabled/inputs/properties, cue kind/payload. */
    internal fun migrateV2ToV3(
        obj: JsonValue.Obj,
        bag: DiagnosticBag,
    ): JsonValue.Obj {
        val layers = (obj["layers"] as? JsonValue.Arr)?.items ?: emptyList()
        val migratedLayers =
            layers.map { item ->
                val layer = item as? JsonValue.Obj ?: JsonValue.Obj(emptyMap())
                val fields = LinkedHashMap(layer.fields)
                if (!fields.containsKey("enabled")) fields["enabled"] = JsonValue.bool(true)
                if (!fields.containsKey("inputs")) fields["inputs"] = JsonValue.Obj(emptyMap())
                if (!fields.containsKey("properties")) fields["properties"] = JsonValue.Obj(emptyMap())
                JsonValue.Obj(fields)
            }
        val cues = (obj["cues"] as? JsonValue.Arr)?.items ?: emptyList()
        val migratedCues =
            cues.map { item ->
                val cue = item as? JsonValue.Obj ?: JsonValue.Obj(emptyMap())
                val fields = LinkedHashMap(cue.fields)
                if (!fields.containsKey("kind")) fields["kind"] = JsonValue.str("marker")
                if (!fields.containsKey("payload")) fields["payload"] = JsonValue.Obj(emptyMap())
                JsonValue.Obj(fields)
            }
        val fields = LinkedHashMap(obj.fields)
        fields["version"] = JsonValue.num(3)
        fields["layers"] = JsonValue.arr(migratedLayers)
        fields["cues"] = JsonValue.arr(migratedCues)
        if (!fields.containsKey("variables")) fields["variables"] = JsonValue.Obj(emptyMap())
        if (!fields.containsKey("tracks")) fields["tracks"] = JsonValue.arr(emptyList())
        return JsonValue.Obj(fields)
    }

    private fun fpsFromDouble(fps: Double): Fps =
        when {
            fps <= 0.0 || !fps.isFinite() -> Fps.FPS_30
            kotlin.math.abs(fps - 23.976) < 0.01 -> Fps.FPS_23_976
            kotlin.math.abs(fps - 29.97) < 0.01 -> Fps.FPS_29_97
            kotlin.math.abs(fps - 59.94) < 0.01 -> Fps.FPS_59_94
            fps == kotlin.math.floor(fps) -> Fps(fps.toInt())
            else -> {
                // Racional por fracciones continuas con denominador acotado.
                var best =
                    Fps(
                        kotlin.math
                            .round(fps)
                            .toInt()
                            .coerceAtLeast(1),
                    )
                var bestErr = Double.MAX_VALUE
                for (den in 1..1001) {
                    val num = kotlin.math.round(fps * den).toInt()
                    if (num <= 0) continue
                    val err = kotlin.math.abs(num.toDouble() / den - fps)
                    if (err < bestErr) {
                        bestErr = err
                        best = Fps(num, den)
                    }
                }
                best
            }
        }

    // ---------------- Construcción v3 con validación de campos ----------------

    private class Reader(
        private val bag: DiagnosticBag,
    ) {
        fun obj(
            v: JsonValue?,
            field: String,
        ): JsonValue.Obj? {
            if (v == null) {
                bag.error(DiagnosticCode.SCHEMA_FIELD_MISSING, "campo requerido ausente: '$field'")
                return null
            }
            val o = v as? JsonValue.Obj
            if (o == null) {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "campo '$field' debe ser objeto")
            }
            return o
        }

        fun arr(
            v: JsonValue?,
            field: String,
        ): List<JsonValue> {
            if (v == null) return emptyList()
            val a = v as? JsonValue.Arr
            if (a == null) {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "campo '$field' debe ser arreglo")
                return emptyList()
            }
            return a.items
        }

        fun str(
            v: JsonValue?,
            field: String,
            default: String? = null,
        ): String? {
            if (v == null) {
                if (default == null) {
                    bag.error(DiagnosticCode.SCHEMA_FIELD_MISSING, "campo requerido ausente: '$field'")
                }
                return default
            }
            val s = (v as? JsonValue.Str)?.value
            if (s == null) {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "campo '$field' debe ser string")
            }
            return s ?: default
        }

        fun int(
            v: JsonValue?,
            field: String,
            default: Int? = null,
        ): Int? {
            if (v == null) {
                if (default == null) {
                    bag.error(DiagnosticCode.SCHEMA_FIELD_MISSING, "campo requerido ausente: '$field'")
                }
                return default
            }
            val n = (v as? JsonValue.Num)?.asInt()
            if (n == null) {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "campo '$field' debe ser entero")
            }
            return n ?: default
        }

        fun bool(
            v: JsonValue?,
            field: String,
            default: Boolean,
        ): Boolean {
            if (v == null) return default
            val b = (v as? JsonValue.Bool)?.value
            if (b == null) {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "campo '$field' debe ser bool")
            }
            return b ?: default
        }

        fun range(
            v: JsonValue?,
            field: String,
        ): FrameRange? {
            val items = arr(v, field)
            if (items.size != 2) {
                bag.error(
                    DiagnosticCode.SCHEMA_FIELD_TYPE,
                    "campo '$field' debe ser [start, endExclusive]",
                )
                return null
            }
            val start = int(items[0], "$field[0]") ?: return null
            val end = int(items[1], "$field[1]") ?: return null
            if (end < start) {
                bag.error(
                    DiagnosticCode.INVALID_RANGE,
                    "rango invertido en '$field': [$start, $end)",
                )
                return null
            }
            return FrameRange(Frame(start), Frame(end))
        }
    }

    private fun docFromJsonV3(
        obj: JsonValue.Obj,
        bag: DiagnosticBag,
    ): SceneDoc? {
        val r = Reader(bag)
        val name = r.str(obj["name"], "name", default = "") ?: ""
        val fpsObj = r.obj(obj["fps"], "fps")
        val fps =
            if (fpsObj != null) {
                val num = r.int(fpsObj["num"], "fps.num") ?: 30
                val den = r.int(fpsObj["den"], "fps.den", default = 1) ?: 1
                if (num <= 0 || den <= 0) {
                    bag.error(DiagnosticCode.INVALID_FPS, "fps inválido: $num/$den")
                    Fps.FPS_30
                } else {
                    Fps(num, den)
                }
            } else {
                Fps.FPS_30
            }
        val sizeObj = r.obj(obj["size"], "size")
        val size =
            if (sizeObj != null) {
                val w = r.int(sizeObj["width"], "size.width") ?: 1080
                val h = r.int(sizeObj["height"], "size.height") ?: 1920
                if (w <= 0 || h <= 0) {
                    bag.error(DiagnosticCode.INVALID_SIZE, "tamaño inválido: ${w}x$h")
                    Size.VERTICAL_1080x1920
                } else {
                    Size(w, h)
                }
            } else {
                Size.VERTICAL_1080x1920
            }
        val duration = r.int(obj["durationFrames"], "durationFrames") ?: 0

        val variables = LinkedHashMap<String, Double>()
        (obj["variables"] as? JsonValue.Obj)?.fields?.forEach { (k, v) ->
            val n = (v as? JsonValue.Num)?.value
            if (n == null) {
                bag.error(
                    DiagnosticCode.SCHEMA_FIELD_TYPE,
                    "variable '$k' debe ser número",
                )
            } else {
                variables[k] = n
            }
        }

        val layers = r.arr(obj["layers"], "layers").mapNotNull { layerFromJson(it, r, bag) }
        val tracks = r.arr(obj["tracks"], "tracks").mapNotNull { trackFromJson(it, r, bag) }
        val cues = r.arr(obj["cues"], "cues").mapNotNull { cueFromJson(it, r, bag) }

        if (bag.hasErrors) return null
        return SceneDoc(name, fps, size, duration, layers, tracks, cues, variables)
    }

    private fun layerFromJson(
        v: JsonValue,
        r: Reader,
        bag: DiagnosticBag,
    ): LayerDoc? {
        val o =
            v as? JsonValue.Obj ?: run {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "layer debe ser objeto")
                return null
            }
        val id = r.str(o["id"], "layer.id") ?: return null
        val kind = r.str(o["kind"], "layer.kind") ?: return null
        val range = r.range(o["range"], "layer.range") ?: return null
        val params = valueMap(o["params"], "layer.params", bag)
        val properties = valueMap(o["properties"], "layer.properties", bag)
        val inputs = LinkedHashMap<PortName, LayerId>()
        (o["inputs"] as? JsonValue.Obj)?.fields?.forEach { (port, ref) ->
            val refStr = (ref as? JsonValue.Str)?.value
            if (refStr == null || !PortName.PORT_NAME_REGEX.matches(port)) {
                bag.error(
                    DiagnosticCode.SCHEMA_FIELD_TYPE,
                    "input inválido en layer '$id': '$port'",
                    layerId = LayerId(id),
                )
            } else {
                inputs[PortName(port)] = LayerId(refStr)
            }
        }
        return LayerDoc(
            id = LayerId(id),
            kind = kind,
            range = range,
            params = params,
            inputs = inputs,
            properties = properties,
            enabled = r.bool(o["enabled"], "layer.enabled", default = true),
        )
    }

    private fun valueMap(
        v: JsonValue?,
        field: String,
        bag: DiagnosticBag,
    ): Map<String, Value> {
        if (v == null) return emptyMap()
        val o =
            v as? JsonValue.Obj ?: run {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "campo '$field' debe ser objeto")
                return emptyMap()
            }
        val out = LinkedHashMap<String, Value>()
        for ((k, raw) in o.fields) {
            valueFromJson(raw, bag)?.let { out[k] = it }
        }
        return out
    }

    /** Inverso de [valueToJson]; null + diagnóstico si el tipo no se conoce. */
    fun valueFromJson(
        v: JsonValue,
        bag: DiagnosticBag,
    ): Value? {
        val o =
            v as? JsonValue.Obj ?: run {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "valor tipado debe ser objeto {t,v}")
                return null
            }
        val type = (o["t"] as? JsonValue.Str)?.value
        val data = o["v"]

        fun nums(n: Int): List<Double>? {
            val items = (data as? JsonValue.Arr)?.items ?: return null
            if (items.size != n) return null
            val out = items.map { (it as? JsonValue.Num)?.value ?: return null }
            return out
        }
        val value: Value? =
            when (type) {
                "scalar" -> (data as? JsonValue.Num)?.let { Value.Scalar(it.value) }
                "vec2" -> nums(2)?.let { Value.Vec2(it[0], it[1]) }
                "vec3" -> nums(3)?.let { Value.Vec3(it[0], it[1], it[2]) }
                "color" -> nums(4)?.let { Value.Color(it[0], it[1], it[2], it[3]) }
                "transform" ->
                    nums(6)?.let {
                        Value.Transform(it[0], it[1], it[2], it[3], it[4], it[5])
                    }
                "text" -> (data as? JsonValue.Str)?.let { Value.Text(it.value) }
                "bool" -> (data as? JsonValue.Bool)?.let { Value.Bool(it.value) }
                "image" ->
                    refFromJson(data, bag)?.let { (asset, w, h) ->
                        Value.ImageRef(asset, Size(w, h))
                    }
                "mask" ->
                    refFromJson(data, bag)?.let { (asset, w, h) ->
                        Value.MaskRef(asset, Size(w, h))
                    }
                "audio" -> {
                    val d = data as? JsonValue.Obj
                    val asset = (d?.get("asset") as? JsonValue.Str)?.value
                    val sr = (d?.get("sampleRate") as? JsonValue.Num)?.asInt()
                    val ch = (d?.get("channels") as? JsonValue.Num)?.asInt() ?: 2
                    if (asset != null && sr != null) Value.AudioRef(asset, sr, ch) else null
                }
                "pose" -> {
                    val d = data as? JsonValue.Obj
                    val bones =
                        (d?.get("bones") as? JsonValue.Arr)
                            ?.items
                            ?.map { (it as? JsonValue.Str)?.value }
                    val angles =
                        (d?.get("angles") as? JsonValue.Arr)
                            ?.items
                            ?.map { (it as? JsonValue.Num)?.value }
                    if (bones != null &&
                        angles != null &&
                        bones.all { it != null } &&
                        angles.all { it != null } &&
                        bones.size == angles.size
                    ) {
                        Value.Pose(bones.filterNotNull(), angles.filterNotNull().toDoubleArray())
                    } else {
                        null
                    }
                }
                else -> null
            }
        if (value == null) {
            bag.error(
                DiagnosticCode.SCHEMA_FIELD_TYPE,
                "valor tipado inválido o tipo desconocido: '$type'",
            )
        }
        return value
    }

    private fun refFromJson(
        v: JsonValue?,
        bag: DiagnosticBag,
    ): Triple<String, Int, Int>? {
        val d = v as? JsonValue.Obj ?: return null
        val asset = (d["asset"] as? JsonValue.Str)?.value ?: return null
        val w = (d["width"] as? JsonValue.Num)?.asInt() ?: return null
        val h = (d["height"] as? JsonValue.Num)?.asInt() ?: return null
        if (w <= 0 || h <= 0) {
            bag.error(DiagnosticCode.INVALID_SIZE, "referencia con tamaño inválido: ${w}x$h")
            return null
        }
        return Triple(asset, w, h)
    }

    private fun trackFromJson(
        v: JsonValue,
        r: Reader,
        bag: DiagnosticBag,
    ): TrackDoc? {
        val o =
            v as? JsonValue.Obj ?: run {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "track debe ser objeto")
                return null
            }
        val id = r.str(o["id"], "track.id") ?: return null
        val layer = r.str(o["layer"], "track.layer") ?: return null
        val property = r.str(o["property"], "track.property") ?: return null
        val sourceObj = r.obj(o["source"], "track.source") ?: return null
        val source = sourceFromJson(sourceObj, bag) ?: return null
        val range = o["range"]?.let { r.range(it, "track.range") }
        return TrackDoc(TrackId(id), LayerId(layer), property, source, range)
    }

    private fun sourceFromJson(
        o: JsonValue.Obj,
        bag: DiagnosticBag,
    ): TrackSource? {
        val kind = (o["kind"] as? JsonValue.Str)?.value
        val extrapolation =
            when ((o["extrapolation"] as? JsonValue.Str)?.value) {
                null, "clamp" -> Extrapolation.CLAMP
                "loop" -> Extrapolation.LOOP
                "ping_pong" -> Extrapolation.PING_PONG
                "linear" -> Extrapolation.LINEAR
                else -> {
                    bag.error(
                        DiagnosticCode.SCHEMA_FIELD_TYPE,
                        "extrapolation desconocida: '${(o["extrapolation"] as? JsonValue.Str)?.value}'",
                    )
                    return null
                }
            }

        fun <T> parseKeys(decode: (JsonValue) -> T?): List<Keyframe<T>>? {
            val items =
                (o["keys"] as? JsonValue.Arr)?.items ?: run {
                    bag.error(DiagnosticCode.SCHEMA_FIELD_MISSING, "fuente de track sin 'keys'")
                    return null
                }
            val out = mutableListOf<Keyframe<T>>()
            for (item in items) {
                val parts = (item as? JsonValue.Arr)?.items
                if (parts == null || parts.size !in 2..4) {
                    bag.error(
                        DiagnosticCode.SCHEMA_FIELD_TYPE,
                        "keyframe debe ser [frame, valor, easing?, hold?]",
                    )
                    return null
                }
                val frame =
                    (parts[0] as? JsonValue.Num)?.asInt() ?: run {
                        bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "frame de keyframe no entero")
                        return null
                    }
                val value =
                    decode(parts[1]) ?: run {
                        bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "valor de keyframe inválido")
                        return null
                    }
                var easing: Easing = Easing.Linear
                var interpolation = Interpolation.EASED
                if (parts.size >= 3) {
                    val easingName = (parts[2] as? JsonValue.Str)?.value
                    easing = easingName?.let { Easing.parse(it) } ?: run {
                        bag.error(
                            DiagnosticCode.EASING_UNKNOWN,
                            "easing desconocido: '$easingName'",
                        )
                        return null
                    }
                }
                if (parts.size == 4) {
                    val flag = (parts[3] as? JsonValue.Str)?.value
                    if (flag == "hold") {
                        interpolation = Interpolation.HOLD
                    } else {
                        bag.error(
                            DiagnosticCode.SCHEMA_FIELD_TYPE,
                            "flag de keyframe desconocida: '$flag'",
                        )
                        return null
                    }
                }
                out += Keyframe(Frame(frame), value, easing, interpolation)
            }
            return out
        }

        return when (kind) {
            "constant" ->
                o["value"]
                    ?.let { valueFromJson(it, bag) }
                    ?.let { TrackSource.Constant(it) }
            "expression" ->
                (o["source"] as? JsonValue.Str)
                    ?.value
                    ?.let { TrackSource.Expression(it) }
                    ?: run {
                        bag.error(
                            DiagnosticCode.SCHEMA_FIELD_MISSING,
                            "track de expresión sin 'source'",
                        )
                        null
                    }
            "scalarKeys" ->
                parseKeys { (it as? JsonValue.Num)?.value }
                    ?.let { TrackSource.ScalarKeys(it, extrapolation) }
            "vec2Keys" ->
                parseKeys { v ->
                    val items = (v as? JsonValue.Arr)?.items
                    val x = (items?.getOrNull(0) as? JsonValue.Num)?.value
                    val y = (items?.getOrNull(1) as? JsonValue.Num)?.value
                    if (items?.size == 2 && x != null && y != null) Value.Vec2(x, y) else null
                }?.let { TrackSource.Vec2Keys(it, extrapolation) }
            "colorKeys" ->
                parseKeys { v ->
                    val items = (v as? JsonValue.Arr)?.items
                    val nums = items?.map { (it as? JsonValue.Num)?.value }
                    if (nums?.size == 4 && nums.all { it != null }) {
                        Value.Color(nums[0]!!, nums[1]!!, nums[2]!!, nums[3]!!)
                    } else {
                        null
                    }
                }?.let { TrackSource.ColorKeys(it, extrapolation) }
            "textKeys" ->
                parseKeys { (it as? JsonValue.Str)?.value }
                    ?.let { TrackSource.TextKeys(it) }
            "boolKeys" ->
                parseKeys { (it as? JsonValue.Bool)?.value }
                    ?.let { TrackSource.BoolKeys(it) }
            else -> {
                bag.error(
                    DiagnosticCode.SCHEMA_FIELD_TYPE,
                    "kind de fuente de track desconocido: '$kind'",
                )
                null
            }
        }
    }

    private fun cueFromJson(
        v: JsonValue,
        r: Reader,
        bag: DiagnosticBag,
    ): CueDoc? {
        val o =
            v as? JsonValue.Obj ?: run {
                bag.error(DiagnosticCode.SCHEMA_FIELD_TYPE, "cue debe ser objeto")
                return null
            }
        val id = r.str(o["id"], "cue.id") ?: return null
        val frame = r.int(o["frame"], "cue.frame") ?: return null
        val label = r.str(o["label"], "cue.label", default = "") ?: ""
        val kindName = (o["kind"] as? JsonValue.Str)?.value ?: "marker"
        val kind = CueKind.entries.firstOrNull { it.name.lowercase() == kindName }
        if (kind == null) {
            bag.error(
                DiagnosticCode.SCHEMA_FIELD_TYPE,
                "kind de cue desconocido: '$kindName'",
                cueId = CueId(id),
            )
            return null
        }
        val payload = LinkedHashMap<String, String>()
        (o["payload"] as? JsonValue.Obj)?.fields?.forEach { (k, raw) ->
            val s = (raw as? JsonValue.Str)?.value
            if (s == null) {
                bag.error(
                    DiagnosticCode.SCHEMA_FIELD_TYPE,
                    "payload de cue '$id' debe ser string->string",
                    cueId = CueId(id),
                )
            } else {
                payload[k] = s
            }
        }
        return CueDoc(CueId(id), Frame(frame), label, kind, payload)
    }
}
