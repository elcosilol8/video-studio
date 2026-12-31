package com.rotalex.videostudio.core.engine.lottie

/**
 * Options controlling strictness of [LottieParser].
 *
 * Expressions (`"x": "..."` on any property) are JavaScript in the source
 * file. This engine never executes them: a deterministic renderer cannot
 * honour `Math.random()`, `time`, or host state. By default an expression
 * aborts the parse with its JSON path; with [rejectExpressions] off the
 * expression is dropped and the baked keyframes/static value are used, and
 * the path is reported in [LottieParseResult.droppedExpressions].
 */
public data class LottieParseOptions(
    public val rejectExpressions: Boolean = true,
    public val maxLayers: Int = 4096,
    public val maxShapesPerLayer: Int = 8192,
    public val maxKeyframesPerProperty: Int = 16384,
)

/** Result of a tolerant parse: composition plus what was dropped and why. */
public data class LottieParseResult(
    public val composition: LottieComposition,
    public val droppedExpressions: List<String>,
    public val warnings: List<String>,
)

/**
 * Lottie (Bodymovin) JSON parser producing [LottieComposition].
 *
 * Supported: all layer types as data, shape groups/paths/rect/ellipse/
 * polystar, fill/stroke/gradient fill+stroke, trim, repeater, rounded
 * corners, merge, masks, mattes, split position, spatial tangents, time
 * remap, precomp assets, image assets, markers, text documents.
 * Rejected: expressions (see [LottieParseOptions]) and structurally invalid
 * files (missing frame rate, non-positive size, dangling parent indices are
 * warnings because some exporters emit them for guide layers).
 */
public class LottieParser(
    private val options: LottieParseOptions = LottieParseOptions(),
) {
    private val droppedExpressions = ArrayList<String>()
    private val warnings = ArrayList<String>()

    /** Parses [json] or throws [LottieParseException] with a JSON path. */
    public fun parse(json: String): LottieComposition = parseWithReport(json).composition

    /** Parses [json], returning dropped-expression paths and warnings too. */
    public fun parseWithReport(json: String): LottieParseResult {
        droppedExpressions.clear()
        warnings.clear()
        val root = JsonParser.parse(json).asObj("$")
        val composition = parseComposition(root, "$")
        return LottieParseResult(composition, droppedExpressions.toList(), warnings.toList())
    }

    private fun parseComposition(
        root: JsonValue.Obj,
        path: String,
    ): LottieComposition {
        val frameRate = root.double("fr") ?: throw LottieParseException("$path.fr: missing frame rate")
        if (frameRate <= 0.0 || !frameRate.isFinite()) {
            throw LottieParseException("$path.fr: frame rate must be positive, got $frameRate")
        }
        val inFrame = root.double("ip") ?: 0.0
        val outFrame = root.double("op") ?: throw LottieParseException("$path.op: missing out frame")
        if (outFrame <= inFrame) throw LottieParseException("$path.op: out frame must exceed in frame")
        val width = root.int("w") ?: throw LottieParseException("$path.w: missing width")
        val height = root.int("h") ?: throw LottieParseException("$path.h: missing height")
        if (width <= 0 || height <= 0) throw LottieParseException("$path: size must be positive")
        val layerValues = root.array("layers") ?: throw LottieParseException("$path.layers: missing layers")
        if (layerValues.size > options.maxLayers) {
            throw LottieParseException("$path.layers: ${layerValues.size} layers exceeds limit")
        }
        val layers = layerValues.mapIndexed { i, value -> parseLayer(value.asObj("$path.layers[$i]"), "$path.layers[$i]") }
        val assets = LinkedHashMap<String, LottieAsset>()
        root.array("assets")?.forEachIndexed { i, value ->
            val asset = parseAsset(value.asObj("$path.assets[$i]"), "$path.assets[$i]")
            assets[asset.id] = asset
        }
        val markers =
            root.array("markers")?.mapIndexed { i, value ->
                val obj = value.asObj("$path.markers[$i]")
                LottieMarker(
                    name = obj.string("cm") ?: "",
                    startFrame = obj.double("tm") ?: 0.0,
                    durationFrames = obj.double("dr") ?: 0.0,
                )
            } ?: emptyList()
        val indices = layers.map { it.index }.toSet()
        for (layer in layers) {
            val parent = layer.parentIndex
            if (parent != null && parent !in indices) {
                warnings.add("layer ${layer.index} (${layer.name}): parent $parent not found")
            }
            val assetId = layer.assetId
            if (assetId != null &&
                assetId !in assets &&
                (layer.type == LottieLayerType.PRECOMP || layer.type == LottieLayerType.IMAGE)
            ) {
                warnings.add("layer ${layer.index} (${layer.name}): asset '$assetId' not found")
            }
        }
        return LottieComposition(
            name = root.string("nm") ?: "",
            version = root.string("v") ?: "",
            frameRate = frameRate,
            inFrame = inFrame,
            outFrame = outFrame,
            width = width,
            height = height,
            layers = layers,
            assets = assets,
            markers = markers,
        )
    }

    private fun parseAsset(
        obj: JsonValue.Obj,
        path: String,
    ): LottieAsset {
        val id = obj.string("id") ?: throw LottieParseException("$path.id: missing asset id")
        val layers =
            obj.array("layers")?.mapIndexed { i, value ->
                parseLayer(value.asObj("$path.layers[$i]"), "$path.layers[$i]")
            } ?: emptyList()
        return LottieAsset(
            id = id,
            width = obj.int("w") ?: 0,
            height = obj.int("h") ?: 0,
            directory = obj.string("u") ?: "",
            fileName = obj.string("p") ?: "",
            embedded = (obj.int("e") ?: 0) == 1,
            layers = layers,
            frameRate = obj.double("fr"),
        )
    }

    private fun parseLayer(
        obj: JsonValue.Obj,
        path: String,
    ): LottieLayer {
        val type = LottieLayerType.fromCode(obj.int("ty") ?: 4)
        val shapes =
            obj.array("shapes")?.mapIndexed { i, value ->
                parseShape(value.asObj("$path.shapes[$i]"), "$path.shapes[$i]", 0)
            } ?: emptyList()
        val shapeCount =
            shapes.sumOf { shape ->
                var n = 0
                shape.walk { n++ }
                n
            }
        if (shapeCount > options.maxShapesPerLayer) {
            throw LottieParseException("$path.shapes: $shapeCount shapes exceeds limit")
        }
        val masks =
            obj.array("masksProperties")?.mapIndexed { i, value ->
                parseMask(value.asObj("$path.masksProperties[$i]"), "$path.masksProperties[$i]")
            } ?: emptyList()
        val solidHex = obj.string("sc")
        return LottieLayer(
            index = obj.int("ind") ?: 0,
            name = obj.string("nm") ?: "",
            type = type,
            parentIndex = obj.int("parent"),
            inFrame = obj.double("ip") ?: 0.0,
            outFrame = obj.double("op") ?: 0.0,
            startTime = obj.double("st") ?: 0.0,
            stretch = obj.double("sr") ?: 1.0,
            transform = obj.obj("ks")?.let { parseTransform(it, "$path.ks") } ?: LottieTransform(),
            shapes = shapes,
            masks = masks,
            matteType = MatteType.fromCode(obj.int("tt") ?: 0),
            matteTargetIndex = obj.int("tp"),
            blendMode = LottieBlendMode.fromCode(obj.int("bm") ?: 0),
            hidden = obj.bool("hd") ?: false,
            assetId = obj.string("refId"),
            solidColor = solidHex?.let { parseHexColor(it, "$path.sc") },
            solidWidth = obj.int("sw") ?: 0,
            solidHeight = obj.int("sh") ?: 0,
            timeRemap = obj.obj("tm")?.let { parseProperty(it, "$path.tm") },
            autoOrient = (obj.int("ao") ?: 0) == 1,
            text = if (type == LottieLayerType.TEXT) parseText(obj, path) else null,
            hasMask = obj.bool("hasMask") ?: masks.isNotEmpty(),
        )
    }

    private fun parseText(
        obj: JsonValue.Obj,
        path: String,
    ): LottieTextData? {
        val keyframes = obj.obj("t")?.obj("d")?.array("k") ?: return null
        val first = keyframes.firstOrNull()?.asObj("$path.t.d.k[0]") ?: return null
        val doc = first.obj("s") ?: return null
        val fill = doc.array("fc")?.map { it.asDouble("$path.t.d.k[0].s.fc") }
        return LottieTextData(
            text = doc.string("t") ?: "",
            fontFamily = doc.string("f") ?: "",
            fontSize = doc.double("s") ?: 0.0,
            lineHeight = doc.double("lh") ?: 0.0,
            fillColor =
                fill?.let {
                    LottieColor(it.getOrElse(0) { 0.0 }, it.getOrElse(1) { 0.0 }, it.getOrElse(2) { 0.0 })
                },
            justification = doc.int("j") ?: 0,
            tracking = doc.double("tr") ?: 0.0,
        )
    }

    private fun parseMask(
        obj: JsonValue.Obj,
        path: String,
    ): LottieMask {
        val pathObj = obj.obj("pt") ?: throw LottieParseException("$path.pt: mask missing path")
        return LottieMask(
            name = obj.string("nm") ?: "",
            mode = MaskMode.fromCode(obj.string("mode") ?: "n"),
            inverted = obj.bool("inv") ?: false,
            opacity =
                obj.obj("o")?.let { parseProperty(it, "$path.o") }
                    ?: AnimatedProperty.scalar(100.0),
            expansion =
                obj.obj("x")?.let { parseProperty(it, "$path.x") }
                    ?: AnimatedProperty.scalar(0.0),
            path = parseAnimatedPath(pathObj, "$path.pt"),
        )
    }

    private fun parseTransform(
        obj: JsonValue.Obj,
        path: String,
    ): LottieTransform {
        val positionObj = obj.obj("p")
        var position: AnimatedProperty = AnimatedProperty.static(0.0, 0.0)
        var positionX: AnimatedProperty? = null
        var positionY: AnimatedProperty? = null
        if (positionObj != null) {
            if (positionObj.bool("s") == true) {
                positionX = positionObj.obj("x")?.let { parseProperty(it, "$path.p.x") }
                positionY = positionObj.obj("y")?.let { parseProperty(it, "$path.p.y") }
                if (positionX == null || positionY == null) {
                    throw LottieParseException("$path.p: split position needs x and y")
                }
            } else {
                position = parseProperty(positionObj, "$path.p")
            }
        }
        return LottieTransform(
            anchor =
                obj.obj("a")?.let { parseProperty(it, "$path.a") }
                    ?: AnimatedProperty.static(0.0, 0.0),
            position = position,
            positionX = positionX,
            positionY = positionY,
            scale =
                obj.obj("s")?.let { parseProperty(it, "$path.s") }
                    ?: AnimatedProperty.static(100.0, 100.0),
            rotation =
                (obj.obj("r") ?: obj.obj("rz"))?.let { parseProperty(it, "$path.r") }
                    ?: AnimatedProperty.scalar(0.0),
            opacity =
                obj.obj("o")?.let { parseProperty(it, "$path.o") }
                    ?: AnimatedProperty.scalar(100.0),
            skew =
                obj.obj("sk")?.let { parseProperty(it, "$path.sk") }
                    ?: AnimatedProperty.scalar(0.0),
            skewAxis =
                obj.obj("sa")?.let { parseProperty(it, "$path.sa") }
                    ?: AnimatedProperty.scalar(0.0),
        )
    }

    private fun parseShape(
        obj: JsonValue.Obj,
        path: String,
        depth: Int,
    ): LottieShape {
        if (depth > 64) throw LottieParseException("$path: shape nesting too deep")
        val type = ShapeType.fromCode(obj.string("ty") ?: "")
        if (type == ShapeType.UNKNOWN) {
            warnings.add("$path: unknown shape type '${obj.string("ty")}' kept as opaque")
        }

        fun prop(key: String): AnimatedProperty? = obj.obj(key)?.let { parseProperty(it, "$path.$key") }
        val children =
            obj.array("it")?.mapIndexed { i, value ->
                parseShape(value.asObj("$path.it[$i]"), "$path.it[$i]", depth + 1)
            } ?: emptyList()
        val dashes =
            obj.array("d")?.mapIndexed { i, value ->
                val dashObj = value.asObj("$path.d[$i]")
                DashEntry(
                    kind = dashObj.string("n") ?: "d",
                    value =
                        dashObj.obj("v")?.let { parseProperty(it, "$path.d[$i].v") }
                            ?: AnimatedProperty.scalar(0.0),
                )
            } ?: emptyList()
        return LottieShape(
            type = type,
            name = obj.string("nm") ?: "",
            hidden = obj.bool("hd") ?: false,
            children = children,
            path =
                if (type == ShapeType.PATH) {
                    obj.obj("ks")?.let { parseAnimatedPath(it, "$path.ks") }
                } else {
                    null
                },
            size = prop("s"),
            position = prop("p"),
            roundness = prop("r"),
            color = prop("c"),
            opacity = prop("o"),
            width = prop("w"),
            gradient = obj.obj("g")?.let { parseGradient(it, "$path.g", obj) },
            lineCap = obj.int("lc") ?: 1,
            lineJoin = obj.int("lj") ?: 1,
            miterLimit = obj.double("ml") ?: 4.0,
            dashes = dashes,
            trimStart = if (type == ShapeType.TRIM) prop("s") else null,
            trimEnd = if (type == ShapeType.TRIM) prop("e") else null,
            trimOffset = if (type == ShapeType.TRIM) prop("o") else null,
            trimMode = obj.int("m") ?: 1,
            transform = if (type == ShapeType.TRANSFORM) parseShapeTransform(obj, path) else null,
            blendMode = LottieBlendMode.fromCode(obj.int("bm") ?: 0),
            polystarType = obj.int("sy") ?: 1,
            points = if (type == ShapeType.POLYSTAR) prop("pt") else null,
            innerRadius = prop("ir"),
            outerRadius = prop("or"),
            innerRoundness = prop("is"),
            outerRoundness = prop("os"),
            rotation = if (type == ShapeType.POLYSTAR) prop("r") else null,
            repeaterCopies = if (type == ShapeType.REPEATER) prop("c") else null,
            repeaterOffset = if (type == ShapeType.REPEATER) prop("o") else null,
            repeaterTransform = obj.obj("tr")?.let { parseShapeTransform(it, "$path.tr") },
            mergeMode = obj.int("mm") ?: 1,
            fillRule = obj.int("r")?.takeIf { type == ShapeType.FILL } ?: 1,
        )
    }

    private fun parseShapeTransform(
        obj: JsonValue.Obj,
        path: String,
    ): LottieTransform = parseTransform(obj, path)

    private fun parseGradient(
        obj: JsonValue.Obj,
        path: String,
        shape: JsonValue.Obj,
    ): LottieGradient {
        val count = obj.int("p") ?: 0
        val stopsProperty = obj.obj("k")?.let { parseProperty(it, "$path.k") }
        val raw = stopsProperty?.valueAt(0.0) ?: emptyList()
        val stops = ArrayList<GradientStop>()
        var i = 0
        while (i + 3 < raw.size && stops.size < count) {
            stops.add(GradientStop(raw[i], LottieColor(raw[i + 1], raw[i + 2], raw[i + 3])))
            i += 4
        }
        // Alpha stops follow the colour stops as (offset, alpha) pairs.
        val alphaPairs = ArrayList<Pair<Double, Double>>()
        while (i + 1 < raw.size) {
            alphaPairs.add(raw[i] to raw[i + 1])
            i += 2
        }
        val withAlpha =
            stops.map { stop ->
                val alpha =
                    alphaPairs
                        .minByOrNull { kotlin.math.abs(it.first - stop.offset) }
                        ?.takeIf { kotlin.math.abs(it.first - stop.offset) < 1e-6 }
                        ?.second ?: 1.0
                stop.copy(color = stop.color.withAlpha(alpha))
            }
        return LottieGradient(
            type = shape.int("t") ?: 1,
            stops = withAlpha,
            startPoint =
                shape.obj("s")?.let { parseProperty(it, "$path.s") }
                    ?: AnimatedProperty.static(0.0, 0.0),
            endPoint =
                shape.obj("e")?.let { parseProperty(it, "$path.e") }
                    ?: AnimatedProperty.static(0.0, 0.0),
            highlightLength = shape.obj("h")?.let { parseProperty(it, "$path.h") },
            highlightAngle = shape.obj("a")?.let { parseProperty(it, "$path.a") },
        )
    }

    /**
     * Parses an animatable property object. Expression handling lives here
     * because every property funnels through this method: an `"x"` string
     * is either a hard error or a recorded drop, never executed.
     */
    private fun parseProperty(
        obj: JsonValue.Obj,
        path: String,
    ): AnimatedProperty {
        val expression = obj["x"]
        if (expression != null && expression !is JsonValue.Null) {
            val text = (expression as? JsonValue.Str)?.value ?: expression.kind()
            if (options.rejectExpressions) {
                throw LottieParseException(
                    "$path.x: Lottie expressions are not supported " +
                        "(deterministic engine, no JS evaluation): ${text.take(80)}",
                )
            }
            droppedExpressions.add(path)
        }
        val animated = (obj.int("a") ?: 0) == 1
        val value = obj["k"] ?: throw LottieParseException("$path.k: missing property value")
        if (!animated) {
            return AnimatedProperty.Static(readNumericVector(value, "$path.k"))
        }
        val keyframeValues = value.asArr("$path.k")
        if (keyframeValues.isEmpty()) throw LottieParseException("$path.k: empty keyframe list")
        if (keyframeValues.size > options.maxKeyframesPerProperty) {
            throw LottieParseException("$path.k: too many keyframes")
        }
        val keyframes =
            keyframeValues.mapIndexed { i, item ->
                parseKeyframe(item.asObj("$path.k[$i]"), "$path.k[$i]")
            }
        // Exporters sometimes emit a trailing keyframe with only `t`; it
        // still carries the final value in `s` in every real file, but a
        // missing `s` means "hold previous" and is repaired here.
        val repaired =
            keyframes.mapIndexed { i, keyframe ->
                if (keyframe.startValue.isEmpty() && i > 0) {
                    keyframe.copy(startValue = keyframes[i - 1].endValue ?: keyframes[i - 1].startValue)
                } else {
                    keyframe
                }
            }
        return AnimatedProperty.Keyframed(repaired)
    }

    private fun parseKeyframe(
        obj: JsonValue.Obj,
        path: String,
    ): Keyframe {
        val time = obj.double("t") ?: throw LottieParseException("$path.t: keyframe missing time")
        val start = obj["s"]?.let { readNumericVector(it, "$path.s") } ?: emptyList()
        val end = obj["e"]?.let { readNumericVector(it, "$path.e") }
        return Keyframe(
            time = time,
            startValue = if (start.isEmpty()) listOf(0.0) else start,
            endValue = end?.takeIf { it.size == start.size },
            easingOut = readEasing(obj.obj("o"), isOut = true),
            easingIn = readEasing(obj.obj("i"), isOut = false),
            hold = (obj.int("h") ?: 0) == 1,
            spatialOut = obj["to"]?.let { readNumericVector(it, "$path.to") },
            spatialIn = obj["ti"]?.let { readNumericVector(it, "$path.ti") },
        )
    }

    private fun readEasing(
        obj: JsonValue.Obj?,
        isOut: Boolean,
    ): CubicBezierEasing {
        if (obj == null) return CubicBezierEasing.LINEAR

        fun first(key: String): Double = obj[key]?.let { readNumericVector(it, "easing.$key").firstOrNull() } ?: 0.0
        val x = first("x")
        val y = first("y")
        return if (isOut) {
            CubicBezierEasing(x, y, 1.0, 1.0)
        } else {
            CubicBezierEasing(0.0, 0.0, x, y)
        }
    }

    /** Reads a number or flat number array into a vector. */
    private fun readNumericVector(
        value: JsonValue,
        path: String,
    ): List<Double> =
        when (value) {
            is JsonValue.Num -> listOf(value.asDouble())
            is JsonValue.Arr ->
                value.items.mapIndexed { i, item ->
                    (item as? JsonValue.Num)?.asDouble()
                        ?: throw LottieParseException("$path[$i]: expected number, got ${item.kind()}")
                }
            else -> throw LottieParseException("$path: expected number or array, got ${value.kind()}")
        }

    private fun parseAnimatedPath(
        obj: JsonValue.Obj,
        path: String,
    ): AnimatedPath {
        val expression = obj["x"]
        if (expression != null && expression !is JsonValue.Null) {
            if (options.rejectExpressions) {
                throw LottieParseException("$path.x: Lottie expressions are not supported")
            }
            droppedExpressions.add(path)
        }
        val animated = (obj.int("a") ?: 0) == 1
        val value = obj["k"] ?: throw LottieParseException("$path.k: missing path value")
        if (!animated) return AnimatedPath.Static(parseBezierPath(value.asObj("$path.k"), "$path.k"))
        val frames =
            value.asArr("$path.k").mapIndexed { i, item ->
                val frameObj = item.asObj("$path.k[$i]")
                val start =
                    frameObj.array("s")?.firstOrNull()
                        ?: throw LottieParseException("$path.k[$i].s: path keyframe missing start")
                PathKeyframe(
                    time =
                        frameObj.double("t")
                            ?: throw LottieParseException("$path.k[$i].t: missing time"),
                    path = parseBezierPath(start.asObj("$path.k[$i].s[0]"), "$path.k[$i].s[0]"),
                    easingOut = readEasing(frameObj.obj("o"), isOut = true),
                    easingIn = readEasing(frameObj.obj("i"), isOut = false),
                    hold = (frameObj.int("h") ?: 0) == 1,
                )
            }
        if (frames.isEmpty()) throw LottieParseException("$path.k: empty path keyframes")
        return AnimatedPath.Keyframed(frames)
    }

    private fun parseBezierPath(
        obj: JsonValue.Obj,
        path: String,
    ): BezierPath {
        fun points(key: String): List<Pair<Double, Double>> {
            val arr = obj.array(key) ?: return emptyList()
            return arr.mapIndexed { i, item ->
                val pair = item.asArr("$path.$key[$i]")
                val x = pair.getOrNull(0)?.asDouble("$path.$key[$i][0]") ?: 0.0
                val y = pair.getOrNull(1)?.asDouble("$path.$key[$i][1]") ?: 0.0
                x to y
            }
        }
        val vertices = points("v")
        var inTangents = points("i")
        var outTangents = points("o")
        if (inTangents.size != vertices.size) inTangents = List(vertices.size) { 0.0 to 0.0 }
        if (outTangents.size != vertices.size) outTangents = List(vertices.size) { 0.0 to 0.0 }
        return BezierPath(vertices, inTangents, outTangents, obj.bool("c") ?: false)
    }

    private fun parseHexColor(
        hex: String,
        path: String,
    ): LottieColor {
        val cleaned = hex.trim().removePrefix("#")
        val value =
            cleaned.toLongOrNull(16)
                ?: throw LottieParseException("$path: invalid hex colour '$hex'")
        return when (cleaned.length) {
            6 ->
                LottieColor(
                    ((value shr 16) and 0xFF) / 255.0,
                    ((value shr 8) and 0xFF) / 255.0,
                    (value and 0xFF) / 255.0,
                )
            8 ->
                LottieColor(
                    ((value shr 16) and 0xFF) / 255.0,
                    ((value shr 8) and 0xFF) / 255.0,
                    (value and 0xFF) / 255.0,
                    ((value shr 24) and 0xFF) / 255.0,
                )
            else -> throw LottieParseException("$path: invalid hex colour '$hex'")
        }
    }
}

/** Scans raw JSON for expression fields without a full parse (preflight). */
public fun findLottieExpressions(json: String): List<String> {
    val root = JsonParser.parse(json)
    val found = ArrayList<String>()

    fun visit(
        value: JsonValue,
        path: String,
    ) {
        when (value) {
            is JsonValue.Obj -> {
                val expression = value["x"]
                if (expression is JsonValue.Str && value.has("a") && value.has("k")) {
                    found.add(path)
                }
                for ((key, child) in value.entries) visit(child, "$path.$key")
            }
            is JsonValue.Arr -> value.items.forEachIndexed { i, child -> visit(child, "$path[$i]") }
            else -> Unit
        }
    }
    visit(root, "$")
    return found
}
