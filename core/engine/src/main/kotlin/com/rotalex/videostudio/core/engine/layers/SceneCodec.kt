package com.rotalex.videostudio.core.engine.layers

import com.rotalex.videostudio.core.engine.raster.ArgbColor
import com.rotalex.videostudio.core.engine.raster.BlendMode
import com.rotalex.videostudio.core.engine.raster.Path
import com.rotalex.videostudio.core.engine.raster.PathCommand
import com.rotalex.videostudio.core.engine.raster.Rect
import com.rotalex.videostudio.core.engine.raster.Transform
import com.rotalex.videostudio.core.engine.raster.Vec2

/**
 * Canonical text codec for scenes: one record per line, indentation by tree
 * depth, sorted props. Round-trips exactly; diff-friendly in git; the hash
 * of the encoding equals scene identity for caching. Not JSON: no external
 * dependency, and the format is versioned by the header line.
 */
object SceneCodec {
    /** Format version written in the header. */
    const val VERSION: Int = 1

    /** Encodes [scene] to canonical text. */
    fun encode(scene: Scene): String {
        val sb = StringBuilder()
        sb.append("videostudio-scene v").append(VERSION).append('\n')
        sb
            .append("scene id=")
            .append(escape(scene.id))
            .append(" name=")
            .append(escape(scene.name))
            .append(" width=")
            .append(scene.width)
            .append(" height=")
            .append(scene.height)
            .append(" fps=")
            .append(scene.fps)
            .append(" duration=")
            .append(scene.durationFrames)
            .append(" background=")
            .append(scene.background.toHexString())
            .append('\n')
        for (marker in scene.markers) {
            sb
                .append("marker frame=")
                .append(marker.frame)
                .append(" label=")
                .append(escape(marker.label))
                .append(" color=")
                .append(marker.color.toHexString())
                .append('\n')
        }
        for (layer in scene.layers) encodeLayer(sb, layer, 0)
        return sb.toString()
    }

    private fun encodeLayer(
        sb: StringBuilder,
        layer: Layer,
        depth: Int,
    ) {
        val indent = "  ".repeat(depth)
        val t = layer.transform
        sb
            .append(indent)
            .append("layer id=")
            .append(escape(layer.id.value))
            .append(" kind=")
            .append(layer.kind.name)
            .append(" name=")
            .append(escape(layer.name))
            .append(" transform=")
            .append(
                listOf(t.a, t.b, t.c, t.d, t.e, t.f).joinToString(","),
            ).append(" opacity=")
            .append(layer.opacity)
            .append(" blend=")
            .append(layer.blendMode.name)
            .append(" visible=")
            .append(layer.visible)
            .append(" locked=")
            .append(layer.locked)
            .append(" timing=")
            .append(
                "${layer.timing.startFrame},${layer.timing.endFrame}," +
                    "${layer.timing.inPoint},${layer.timing.stretch}",
            )
        if (layer.tags.isNotEmpty()) {
            sb.append(" tags=").append(layer.tags.sorted().joinToString(",") { escape(it) })
        }
        sb.append('\n')
        for ((key, value) in layer.props.toSortedMap()) {
            sb
                .append(indent)
                .append("  prop ")
                .append(key)
                .append(' ')
                .append(encodeValue(value))
                .append('\n')
        }
        for (effect in layer.effects) {
            sb
                .append(indent)
                .append("  effect id=")
                .append(escape(effect.id))
                .append(" kind=")
                .append(effect.kind.name)
                .append(" enabled=")
                .append(effect.enabled)
            if (effect.params.isNotEmpty()) {
                sb.append(" params=").append(
                    effect.params
                        .toSortedMap()
                        .entries
                        .joinToString(",") { "${it.key}:${it.value}" },
                )
            }
            sb.append('\n')
        }
        for (mask in layer.masks) {
            sb
                .append(indent)
                .append("  mask mode=")
                .append(mask.mode.name)
                .append(" feather=")
                .append(mask.feather)
                .append(" inverted=")
                .append(mask.inverted)
                .append(" opacity=")
                .append(mask.opacity)
                .append(" path=")
                .append(encodePath(mask.path))
                .append('\n')
        }
        layer.matte?.let { matte ->
            sb
                .append(indent)
                .append("  matte source=")
                .append(escape(matte.sourceLayerId.value))
                .append(" type=")
                .append(matte.type.name)
                .append('\n')
        }
        for (child in layer.children) encodeLayer(sb, child, depth + 1)
    }

    private fun encodeValue(value: LayerValue): String =
        when (value) {
            is LayerValue.Num -> "num:${value.value}"
            is LayerValue.Str -> "str:${escape(value.value)}"
            is LayerValue.Bool -> "bool:${value.value}"
            is LayerValue.Col -> "color:${value.value.toHexString()}"
            is LayerValue.Vec -> "vec:${value.value.x},${value.value.y}"
            is LayerValue.RectVal ->
                "rect:${value.value.left},${value.value.top}," +
                    "${value.value.right},${value.value.bottom}"
            is LayerValue.NumList -> "numList:${value.value.joinToString(",")}"
            is LayerValue.ColList ->
                "colorList:" +
                    value.value.joinToString(",") { it.toHexString() }
            is LayerValue.StrList ->
                "strList:" +
                    value.value.joinToString(",") { escape(it) }
        }

    private fun encodePath(path: Path): String =
        path.commands.joinToString(";") { cmd ->
            when (cmd) {
                is PathCommand.MoveTo -> "M${cmd.point.x},${cmd.point.y}"
                is PathCommand.LineTo -> "L${cmd.point.x},${cmd.point.y}"
                is PathCommand.QuadTo ->
                    "Q${cmd.control.x},${cmd.control.y},${cmd.end.x},${cmd.end.y}"
                is PathCommand.CubicTo ->
                    "C${cmd.control1.x},${cmd.control1.y},${cmd.control2.x},${cmd.control2.y}," +
                        "${cmd.end.x},${cmd.end.y}"
                is PathCommand.ArcTo ->
                    "A${cmd.center.x},${cmd.center.y},${cmd.radius},${cmd.startAngle},${cmd.sweepAngle}"
                PathCommand.Close -> "Z"
            }
        }

    /** Decodes canonical text; throws IllegalArgumentException on malformed input. */
    fun decode(text: String): Scene {
        val lines = text.lines().filter { it.isNotBlank() }
        require(lines.isNotEmpty()) { "empty scene encoding" }
        require(lines[0].startsWith("videostudio-scene v")) { "missing scene header" }
        val version = lines[0].removePrefix("videostudio-scene v").trim().toIntOrNull()
        require(version == VERSION) { "unsupported scene version: $version" }
        var sceneFields: Map<String, String>? = null
        val markers = mutableListOf<SceneMarker>()
        val roots = mutableListOf<MutableLayer>()
        val stack = mutableListOf<Pair<Int, MutableLayer>>()
        for (line in lines.drop(1)) {
            val depth = line.takeWhile { it == ' ' }.length / 2
            val content = line.trim()
            val parts = content.split(" ")
            when (parts[0]) {
                "scene" -> sceneFields = parseFields(parts.drop(1))
                "marker" -> {
                    val fields = parseFields(parts.drop(1))
                    markers.add(
                        SceneMarker(
                            frame = fields.getValue("frame").toInt(),
                            label = unescape(fields["label"] ?: ""),
                            color =
                                fields["color"]?.let { ArgbColor.parseHex(it) }
                                    ?: ArgbColor.GOLD,
                        ),
                    )
                }
                "layer" -> {
                    val fields = parseFields(parts.drop(1))
                    val mutable = MutableLayer(fields)
                    while (stack.isNotEmpty() && stack.last().first >= depth) {
                        stack.removeLast()
                    }
                    if (stack.isEmpty()) {
                        roots.add(mutable)
                    } else {
                        stack
                            .last()
                            .second.children
                            .add(mutable)
                    }
                    stack.add(depth to mutable)
                }
                "prop" -> {
                    val owner =
                        stack.lastOrNull()?.second
                            ?: throw IllegalArgumentException("prop outside layer: $line")
                    require(parts.size >= 3) { "malformed prop line: $line" }
                    owner.props[parts[1]] = decodeValue(parts.drop(2).joinToString(" "))
                }
                "effect" -> {
                    val owner =
                        stack.lastOrNull()?.second
                            ?: throw IllegalArgumentException("effect outside layer: $line")
                    val fields = parseFields(parts.drop(1))
                    val params =
                        fields["params"]
                            ?.split(",")
                            ?.filter { it.isNotEmpty() }
                            ?.associate {
                                val kv = it.split(":")
                                kv[0] to kv[1].toDouble()
                            } ?: emptyMap()
                    owner.effects.add(
                        EffectInstance(
                            id = unescape(fields.getValue("id")),
                            kind = EffectKind.valueOf(fields.getValue("kind")),
                            params = params,
                            enabled = fields["enabled"]?.toBoolean() ?: true,
                        ),
                    )
                }
                "mask" -> {
                    val owner =
                        stack.lastOrNull()?.second
                            ?: throw IllegalArgumentException("mask outside layer: $line")
                    val fields = parseFields(parts.drop(1))
                    owner.masks.add(
                        MaskSpec(
                            path = decodePath(fields["path"] ?: ""),
                            mode = MaskMode.valueOf(fields["mode"] ?: "Add"),
                            feather = fields["feather"]?.toDouble() ?: 0.0,
                            inverted = fields["inverted"]?.toBoolean() ?: false,
                            opacity = fields["opacity"]?.toDouble() ?: 1.0,
                        ),
                    )
                }
                "matte" -> {
                    val owner =
                        stack.lastOrNull()?.second
                            ?: throw IllegalArgumentException("matte outside layer: $line")
                    val fields = parseFields(parts.drop(1))
                    owner.matte =
                        MatteSpec(
                            LayerId(unescape(fields.getValue("source"))),
                            MatteType.valueOf(fields["type"] ?: "Alpha"),
                        )
                }
                else -> throw IllegalArgumentException("unknown record: ${parts[0]}")
            }
        }
        val fields = sceneFields ?: throw IllegalArgumentException("missing scene record")
        return Scene(
            id = unescape(fields.getValue("id")),
            name = unescape(fields["name"] ?: ""),
            width = fields.getValue("width").toInt(),
            height = fields.getValue("height").toInt(),
            fps = fields["fps"]?.toInt() ?: 30,
            durationFrames = fields["duration"]?.toInt() ?: 150,
            background =
                fields["background"]?.let { ArgbColor.parseHex(it) }
                    ?: ArgbColor.TRANSPARENT,
            layers = roots.map { it.build() },
            markers = markers,
        )
    }

    private class MutableLayer(
        private val fields: Map<String, String>,
    ) {
        val props = mutableMapOf<String, LayerValue>()
        val effects = mutableListOf<EffectInstance>()
        val masks = mutableListOf<MaskSpec>()
        var matte: MatteSpec? = null
        val children = mutableListOf<MutableLayer>()

        fun build(): Layer {
            val t = (fields["transform"] ?: "1,0,0,1,0,0").split(",").map { it.toDouble() }
            require(t.size == 6) { "transform needs 6 components" }
            val timingParts =
                (fields["timing"] ?: "0,${Int.MAX_VALUE},0,1.0")
                    .split(",")
            return Layer(
                id = LayerId(unescape(fields.getValue("id"))),
                kind = LayerKind.valueOf(fields.getValue("kind")),
                name = unescape(fields["name"] ?: fields.getValue("kind")),
                transform = Transform(t[0], t[1], t[2], t[3], t[4], t[5]),
                opacity = fields["opacity"]?.toDouble() ?: 1.0,
                blendMode = BlendMode.valueOf(fields["blend"] ?: "Normal"),
                visible = fields["visible"]?.toBoolean() ?: true,
                locked = fields["locked"]?.toBoolean() ?: false,
                timing =
                    LayerTiming(
                        startFrame = timingParts[0].toInt(),
                        endFrame = timingParts[1].toInt(),
                        inPoint = timingParts.getOrNull(2)?.toInt() ?: 0,
                        stretch = timingParts.getOrNull(3)?.toDouble() ?: 1.0,
                    ),
                props = props.toMap(),
                children = children.map { it.build() },
                effects = effects.toList(),
                masks = masks.toList(),
                matte = matte,
                tags =
                    fields["tags"]
                        ?.split(",")
                        ?.filter { it.isNotEmpty() }
                        ?.map { unescape(it) }
                        ?.toSet() ?: emptySet(),
            )
        }
    }

    private fun parseFields(parts: List<String>): Map<String, String> =
        parts
            .mapNotNull { part ->
                val index = part.indexOf('=')
                if (index < 0) null else part.substring(0, index) to part.substring(index + 1)
            }.toMap()

    private fun decodeValue(text: String): LayerValue {
        val type = text.substringBefore(":")
        val raw = text.substringAfter(":", "")
        return when (type) {
            "num" -> LayerValue.Num(raw.toDouble())
            "str" -> LayerValue.Str(unescape(raw))
            "bool" -> LayerValue.Bool(raw.toBoolean())
            "color" -> LayerValue.Col(ArgbColor.parseHex(raw))
            "vec" -> {
                val p = raw.split(",").map { it.toDouble() }
                LayerValue.Vec(Vec2(p[0], p[1]))
            }
            "rect" -> {
                val p = raw.split(",").map { it.toDouble() }
                LayerValue.RectVal(Rect(p[0], p[1], p[2], p[3]))
            }
            "numList" ->
                LayerValue.NumList(
                    if (raw.isEmpty()) emptyList() else raw.split(",").map { it.toDouble() },
                )
            "colorList" ->
                LayerValue.ColList(
                    if (raw.isEmpty()) emptyList() else raw.split(",").map { ArgbColor.parseHex(it) },
                )
            "strList" ->
                LayerValue.StrList(
                    if (raw.isEmpty()) emptyList() else raw.split(",").map { unescape(it) },
                )
            else -> throw IllegalArgumentException("unknown prop type: $type")
        }
    }

    private fun decodePath(text: String): Path {
        if (text.isEmpty()) return Path.EMPTY
        val commands = mutableListOf<PathCommand>()
        for (part in text.split(";")) {
            if (part.isEmpty()) continue
            val verb = part[0]
            val numbers =
                part
                    .substring(1)
                    .split(",")
                    .filter { it.isNotEmpty() }
                    .map { it.toDouble() }
            when (verb) {
                'M' -> commands.add(PathCommand.MoveTo(Vec2(numbers[0], numbers[1])))
                'L' -> commands.add(PathCommand.LineTo(Vec2(numbers[0], numbers[1])))
                'Q' ->
                    commands.add(
                        PathCommand.QuadTo(
                            Vec2(numbers[0], numbers[1]),
                            Vec2(numbers[2], numbers[3]),
                        ),
                    )
                'C' ->
                    commands.add(
                        PathCommand.CubicTo(
                            Vec2(numbers[0], numbers[1]),
                            Vec2(numbers[2], numbers[3]),
                            Vec2(numbers[4], numbers[5]),
                        ),
                    )
                'A' ->
                    commands.add(
                        PathCommand.ArcTo(
                            Vec2(numbers[0], numbers[1]),
                            numbers[2],
                            numbers[3],
                            numbers[4],
                        ),
                    )
                'Z' -> commands.add(PathCommand.Close)
                else -> throw IllegalArgumentException("unknown path verb: $verb")
            }
        }
        return Path(commands)
    }

    /** Percent-escapes separators so values stay one token. */
    fun escape(text: String): String {
        val sb = StringBuilder()
        for (ch in text) {
            when (ch) {
                '%', ' ', '=', ',', ';', ':', '\n', '\r', '\t' -> {
                    sb.append('%')
                    sb.append(
                        ch.code
                            .toString(16)
                            .uppercase()
                            .padStart(2, '0'),
                    )
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** Inverse of [escape]. */
    fun unescape(text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (text[i] == '%' && i + 2 < text.length + 1 && i + 2 <= text.length - 1) {
                val hex = text.substring(i + 1, i + 3)
                val code = hex.toIntOrNull(16)
                if (code != null) {
                    sb.append(code.toChar())
                    i += 3
                    continue
                }
            }
            sb.append(text[i])
            i++
        }
        return sb.toString()
    }
}
