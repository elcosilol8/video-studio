package com.rotalex.videostudio.core.engine.layers

import com.rotalex.videostudio.core.engine.raster.ArgbColor

/**
 * Complete layer taxonomy (number 82): every layer kind, its category,
 * capabilities and typed property schema. Composition, validation, the
 * codec and the complexity cap all read this single catalog.
 */
enum class LayerCategory { Background, Container, Content, Adjustment, Mask, Utility }

/** Render-order class: where a kind belongs in the canonical stack. */
enum class RenderOrderClass(
    val rank: Int,
) {
    Background(0),
    Content(1),
    Overlay(2),
    Adjustment(3),
    Utility(4),
}

/** Every layer kind the engine knows. */
enum class LayerKind(
    val category: LayerCategory,
    val canHaveChildren: Boolean,
    val rendersPixels: Boolean,
    val requiresSource: Boolean,
    val description: String,
) {
    Group(LayerCategory.Container, true, false, false, "Organizes child layers; renders through its children"),
    Precomp(LayerCategory.Container, true, true, true, "Nested scene rendered as one layer"),
    Card(LayerCategory.Content, true, true, false, "Rounded panel with optional title/body children"),
    Text(LayerCategory.Content, false, true, false, "Text block with wrapping and alignment"),
    Caption(LayerCategory.Content, false, true, false, "Subtitle/caption band with background"),
    Image(LayerCategory.Content, false, true, true, "Bitmap image from a source id"),
    Video(LayerCategory.Content, false, true, true, "Video clip placeholder resolved by the host"),
    Shape(LayerCategory.Content, false, true, false, "Vector shape: rect/ellipse/polygon/star/line"),
    Solid(LayerCategory.Background, false, true, false, "Solid color rectangle, usually full canvas"),
    Gradient(LayerCategory.Background, false, true, false, "Linear/radial/sweep gradient rectangle"),
    Pattern(LayerCategory.Background, false, true, false, "Procedural pattern: dots/grid/diagonal/checker"),
    Particle(LayerCategory.Content, false, true, false, "Deterministic seeded particle field"),
    Shader(LayerCategory.Content, false, true, false, "Procedural shader/pattern program by name"),
    Chart(LayerCategory.Content, false, true, false, "Bar/line chart from numeric data"),
    Icon(LayerCategory.Content, false, true, false, "Named vector icon from the built-in set"),
    Divider(LayerCategory.Content, false, true, false, "Horizontal/vertical rule"),
    ProgressBar(LayerCategory.Content, false, true, false, "Progress track with fill fraction"),
    Adjustment(LayerCategory.Adjustment, false, false, false, "Applies effects to everything below it"),
    MaskLayer(LayerCategory.Mask, false, false, false, "Standalone mask source for layers below/above"),
    NullObject(LayerCategory.Utility, true, false, false, "Transform parent; renders nothing itself"),
    Camera(LayerCategory.Utility, false, false, false, "2.5D camera: position/zoom for parallax groups"),
    Light(LayerCategory.Utility, false, true, false, "Radial light/glow overlay"),
    Guide(LayerCategory.Utility, false, false, false, "Editor guide; never renders in export"),
    AudioVisualizer(LayerCategory.Content, false, true, true, "Bars/waveform from an audio source"),
    LowerThird(LayerCategory.Content, true, true, false, "Name/title band with accent bar and children"),
    Badge(LayerCategory.Content, false, true, false, "Pill badge with short text"),
    Spacer(LayerCategory.Utility, false, false, false, "Layout spacer inside auto-layout groups"),
    ;

    /** Canonical render-order class of this kind. */
    fun orderClass(): RenderOrderClass =
        when (category) {
            LayerCategory.Background -> RenderOrderClass.Background
            LayerCategory.Content, LayerCategory.Container -> RenderOrderClass.Content
            LayerCategory.Mask -> RenderOrderClass.Overlay
            LayerCategory.Adjustment -> RenderOrderClass.Adjustment
            LayerCategory.Utility -> RenderOrderClass.Utility
        }
}

/** Property value type in a schema. */
enum class PropertyType { Num, Str, Bool, Color, Vec, Rect, NumList, ColorList, StrList }

/** One property in a kind's schema. */
data class PropertySpec(
    val name: String,
    val type: PropertyType,
    val required: Boolean,
    val defaultDescription: String,
    val min: Double? = null,
    val max: Double? = null,
    val description: String = "",
)

/** Catalog entry: kind plus its full property schema. */
data class LayerKindSpec(
    val kind: LayerKind,
    val properties: List<PropertySpec>,
) {
    /** Required properties. */
    fun requiredProperties(): List<PropertySpec> = properties.filter { it.required }

    /** Property by name, or null. */
    fun property(name: String): PropertySpec? = properties.firstOrNull { it.name == name }
}

/** The taxonomy catalog and schema validation. */
object LayerTaxonomy {
    private fun spec(
        name: String,
        type: PropertyType,
        required: Boolean,
        default: String,
        min: Double?,
        max: Double?,
        description: String,
    ): PropertySpec = PropertySpec(name, type, required, default, min, max, description)

    /** Full catalog, one entry per kind, in enum order. */
    fun catalog(): List<LayerKindSpec> = LayerKind.entries.map { specFor(it) }

    /** Kinds in one category. */
    fun kindsByCategory(category: LayerCategory): List<LayerKind> = LayerKind.entries.filter { it.category == category }

    /** True when [kind] may contain children. */
    fun isContainer(kind: LayerKind): Boolean = kind.canHaveChildren

    /** True when [kind] draws pixels itself (not only via children/effects). */
    fun rendersPixels(kind: LayerKind): Boolean = kind.rendersPixels

    /** Schema for [kind]. */
    fun specFor(kind: LayerKind): LayerKindSpec = LayerKindSpec(kind, propertiesFor(kind))

    /** Property schema for [kind]. */
    fun propertiesFor(kind: LayerKind): List<PropertySpec> =
        when (kind) {
            LayerKind.Group -> emptyList()
            LayerKind.Precomp ->
                listOf(
                    spec("sceneId", PropertyType.Str, true, "", null, null, "referenced scene"),
                    spec("timeOffset", PropertyType.Num, false, "0", null, null, "frame offset"),
                )
            LayerKind.Card ->
                listOf(
                    spec("width", PropertyType.Num, true, "320", 0.0, null, "card width"),
                    spec("height", PropertyType.Num, true, "200", 0.0, null, "card height"),
                    spec("cornerRadius", PropertyType.Num, false, "16", 0.0, null, "corner radius"),
                    spec("fill", PropertyType.Color, false, "#FF182240", null, null, "fill color"),
                    spec("strokeWidth", PropertyType.Num, false, "0", 0.0, null, "border width"),
                    spec("strokeColor", PropertyType.Color, false, "#FFFFFFFF", null, null, "border color"),
                    spec("padding", PropertyType.Num, false, "20", 0.0, null, "inner padding"),
                )
            LayerKind.Text ->
                listOf(
                    spec("text", PropertyType.Str, true, "", null, null, "content"),
                    spec("fontSize", PropertyType.Num, false, "32", 1.0, null, "font size"),
                    spec("color", PropertyType.Color, false, "#FFFFFFFF", null, null, "text color"),
                    spec("maxWidth", PropertyType.Num, false, "0", 0.0, null, "wrap width, 0 = none"),
                    spec("maxLines", PropertyType.Num, false, "0", 0.0, null, "line cap, 0 = none"),
                    spec("align", PropertyType.Str, false, "left", null, null, "left/center/right"),
                    spec("weight", PropertyType.Str, false, "regular", null, null, "font weight"),
                    spec("fontFamily", PropertyType.Str, false, "sans-serif", null, null, "font family"),
                )
            LayerKind.Caption ->
                listOf(
                    spec("text", PropertyType.Str, true, "", null, null, "content"),
                    spec("fontSize", PropertyType.Num, false, "36", 1.0, null, "font size"),
                    spec("color", PropertyType.Color, false, "#FFFFFFFF", null, null, "text color"),
                    spec("background", PropertyType.Color, false, "#AA000000", null, null, "band color"),
                    spec("width", PropertyType.Num, true, "900", 0.0, null, "band width"),
                    spec("padding", PropertyType.Num, false, "16", 0.0, null, "padding"),
                )
            LayerKind.Image ->
                listOf(
                    spec("sourceId", PropertyType.Str, true, "", null, null, "image source"),
                    spec("width", PropertyType.Num, true, "320", 0.0, null, "display width"),
                    spec("height", PropertyType.Num, true, "240", 0.0, null, "display height"),
                    spec("fit", PropertyType.Str, false, "cover", null, null, "cover/contain/fill"),
                    spec("cornerRadius", PropertyType.Num, false, "0", 0.0, null, "corner radius"),
                )
            LayerKind.Video ->
                listOf(
                    spec("sourceId", PropertyType.Str, true, "", null, null, "video source"),
                    spec("width", PropertyType.Num, true, "1080", 0.0, null, "display width"),
                    spec("height", PropertyType.Num, true, "1920", 0.0, null, "display height"),
                    spec("fit", PropertyType.Str, false, "cover", null, null, "cover/contain/fill"),
                    spec("volume", PropertyType.Num, false, "1", 0.0, 1.0, "audio volume"),
                )
            LayerKind.Shape ->
                listOf(
                    spec("shape", PropertyType.Str, true, "rect", null, null, "shape name"),
                    spec("width", PropertyType.Num, true, "200", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "200", 0.0, null, "height"),
                    spec("fill", PropertyType.Color, false, "#FFFFFFFF", null, null, "fill color"),
                    spec("strokeWidth", PropertyType.Num, false, "0", 0.0, null, "stroke width"),
                    spec("strokeColor", PropertyType.Color, false, "#FF000000", null, null, "stroke color"),
                    spec("cornerRadius", PropertyType.Num, false, "0", 0.0, null, "rect radius"),
                    spec("sides", PropertyType.Num, false, "5", 3.0, 64.0, "polygon/star points"),
                )
            LayerKind.Solid ->
                listOf(
                    spec("width", PropertyType.Num, true, "1080", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "1920", 0.0, null, "height"),
                    spec("color", PropertyType.Color, true, "#FF000000", null, null, "color"),
                )
            LayerKind.Gradient ->
                listOf(
                    spec("width", PropertyType.Num, true, "1080", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "1920", 0.0, null, "height"),
                    spec("gradientKind", PropertyType.Str, false, "linear", null, null, "linear/radial/sweep"),
                    spec("colors", PropertyType.ColorList, true, "", null, null, "stop colors"),
                    spec("angle", PropertyType.Num, false, "90", null, null, "linear angle degrees"),
                )
            LayerKind.Pattern ->
                listOf(
                    spec("width", PropertyType.Num, true, "1080", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "1920", 0.0, null, "height"),
                    spec("pattern", PropertyType.Str, false, "dots", null, null, "pattern name"),
                    spec("cellSize", PropertyType.Num, false, "48", 1.0, null, "cell size"),
                    spec("colorA", PropertyType.Color, false, "#FF0A1128", null, null, "base color"),
                    spec("colorB", PropertyType.Color, false, "#FF4CC9F0", null, null, "mark color"),
                )
            LayerKind.Particle ->
                listOf(
                    spec("count", PropertyType.Num, false, "60", 0.0, 2000.0, "particle count"),
                    spec("seed", PropertyType.Num, false, "42", null, null, "random seed"),
                    spec("width", PropertyType.Num, true, "1080", 0.0, null, "field width"),
                    spec("height", PropertyType.Num, true, "1920", 0.0, null, "field height"),
                    spec("size", PropertyType.Num, false, "6", 0.0, null, "particle size"),
                    spec("color", PropertyType.Color, false, "#FFFFFFFF", null, null, "particle color"),
                    spec("speed", PropertyType.Num, false, "1", 0.0, null, "drift speed"),
                )
            LayerKind.Shader ->
                listOf(
                    spec("program", PropertyType.Str, true, "", null, null, "program name"),
                    spec("width", PropertyType.Num, true, "1080", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "1920", 0.0, null, "height"),
                    spec("seed", PropertyType.Num, false, "0", null, null, "seed"),
                )
            LayerKind.Chart ->
                listOf(
                    spec("values", PropertyType.NumList, true, "", null, null, "data values"),
                    spec("labels", PropertyType.StrList, false, "", null, null, "labels"),
                    spec("width", PropertyType.Num, true, "800", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "480", 0.0, null, "height"),
                    spec("chartKind", PropertyType.Str, false, "bar", null, null, "bar/line"),
                    spec("color", PropertyType.Color, false, "#FF4CC9F0", null, null, "series color"),
                    spec("showValues", PropertyType.Bool, false, "true", null, null, "value labels"),
                )
            LayerKind.Icon ->
                listOf(
                    spec("icon", PropertyType.Str, true, "star", null, null, "icon name"),
                    spec("size", PropertyType.Num, false, "64", 1.0, null, "icon size"),
                    spec("color", PropertyType.Color, false, "#FFFFFFFF", null, null, "icon color"),
                )
            LayerKind.Divider ->
                listOf(
                    spec("length", PropertyType.Num, true, "400", 0.0, null, "length"),
                    spec("thickness", PropertyType.Num, false, "2", 0.0, null, "thickness"),
                    spec("color", PropertyType.Color, false, "#FF888888", null, null, "color"),
                    spec("vertical", PropertyType.Bool, false, "false", null, null, "orientation"),
                )
            LayerKind.ProgressBar ->
                listOf(
                    spec("width", PropertyType.Num, true, "600", 0.0, null, "width"),
                    spec("height", PropertyType.Num, false, "16", 0.0, null, "height"),
                    spec("fraction", PropertyType.Num, false, "0.5", 0.0, 1.0, "fill fraction"),
                    spec("trackColor", PropertyType.Color, false, "#FF333333", null, null, "track color"),
                    spec("fillColor", PropertyType.Color, false, "#FFFFC300", null, null, "fill color"),
                    spec("cornerRadius", PropertyType.Num, false, "8", 0.0, null, "radius"),
                )
            LayerKind.Adjustment -> emptyList()
            LayerKind.MaskLayer ->
                listOf(
                    spec("width", PropertyType.Num, true, "400", 0.0, null, "mask width"),
                    spec("height", PropertyType.Num, true, "400", 0.0, null, "mask height"),
                    spec("cornerRadius", PropertyType.Num, false, "0", 0.0, null, "radius"),
                    spec("feather", PropertyType.Num, false, "0", 0.0, null, "feather"),
                )
            LayerKind.NullObject -> emptyList()
            LayerKind.Camera ->
                listOf(
                    spec("zoom", PropertyType.Num, false, "1", 0.01, null, "zoom"),
                    spec("focalLength", PropertyType.Num, false, "1000", 1.0, null, "focal length"),
                )
            LayerKind.Light ->
                listOf(
                    spec("radius", PropertyType.Num, true, "400", 0.0, null, "radius"),
                    spec("color", PropertyType.Color, false, "#FFFFE9A8", null, null, "light color"),
                    spec("intensity", PropertyType.Num, false, "0.6", 0.0, 1.0, "intensity"),
                )
            LayerKind.Guide ->
                listOf(
                    spec("width", PropertyType.Num, true, "1080", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "1920", 0.0, null, "height"),
                )
            LayerKind.AudioVisualizer ->
                listOf(
                    spec("sourceId", PropertyType.Str, true, "", null, null, "audio source"),
                    spec("width", PropertyType.Num, true, "900", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "240", 0.0, null, "height"),
                    spec("bars", PropertyType.Num, false, "32", 1.0, 256.0, "bar count"),
                    spec("color", PropertyType.Color, false, "#FF4CC9F0", null, null, "bar color"),
                )
            LayerKind.LowerThird ->
                listOf(
                    spec("width", PropertyType.Num, true, "760", 0.0, null, "width"),
                    spec("height", PropertyType.Num, true, "140", 0.0, null, "height"),
                    spec("fill", PropertyType.Color, false, "#DD0A1128", null, null, "band color"),
                    spec("accent", PropertyType.Color, false, "#FFFFC300", null, null, "accent color"),
                    spec("cornerRadius", PropertyType.Num, false, "12", 0.0, null, "radius"),
                )
            LayerKind.Badge ->
                listOf(
                    spec("text", PropertyType.Str, true, "", null, null, "label"),
                    spec("fontSize", PropertyType.Num, false, "28", 1.0, null, "font size"),
                    spec("color", PropertyType.Color, false, "#FF0A1128", null, null, "text color"),
                    spec("background", PropertyType.Color, false, "#FFFFC300", null, null, "pill color"),
                    spec("padding", PropertyType.Num, false, "18", 0.0, null, "padding"),
                )
            LayerKind.Spacer ->
                listOf(
                    spec("width", PropertyType.Num, false, "0", 0.0, null, "width"),
                    spec("height", PropertyType.Num, false, "24", 0.0, null, "height"),
                )
        }

    /** Creates a layer of [kind] with schema defaults filled in. */
    fun createDefault(
        kind: LayerKind,
        id: LayerId,
        name: String = kind.name,
    ): Layer {
        val props = mutableMapOf<String, LayerValue>()
        for (property in propertiesFor(kind)) {
            defaultValue(property)?.let { props[property.name] = it }
        }
        return Layer(id = id, kind = kind, name = name, props = props)
    }

    /** Default value for a schema property, parsed from its description. */
    fun defaultValue(property: PropertySpec): LayerValue? {
        val raw = property.defaultDescription
        if (raw.isEmpty()) {
            return when (property.type) {
                PropertyType.NumList -> LayerValue.NumList(emptyList())
                PropertyType.ColorList -> LayerValue.ColList(emptyList())
                PropertyType.StrList -> LayerValue.StrList(emptyList())
                PropertyType.Str -> LayerValue.Str("")
                else -> null
            }
        }
        return when (property.type) {
            PropertyType.Num -> raw.toDoubleOrNull()?.let { LayerValue.Num(it) }
            PropertyType.Str -> LayerValue.Str(raw)
            PropertyType.Bool -> LayerValue.Bool(raw == "true")
            PropertyType.Color ->
                runCatching { ArgbColor.parseHex(raw) }
                    .getOrNull()
                    ?.let { LayerValue.Col(it) }
            else -> null
        }
    }

    /**
     * Validates a layer's props against its kind schema: missing required,
     * wrong types, numeric range violations and unknown properties.
     */
    fun validateProps(layer: Layer): List<String> {
        val problems = mutableListOf<String>()
        val schema = propertiesFor(layer.kind)
        val byName = schema.associateBy { it.name }
        for (property in schema) {
            val value = layer.props[property.name]
            if (value == null) {
                if (property.required) {
                    problems.add("${layer.kind} '${layer.name}' missing required prop '${property.name}'")
                }
                continue
            }
            if (!typeMatches(property.type, value)) {
                problems.add(
                    "${layer.kind} '${layer.name}' prop '${property.name}' is ${value.typeName()}, " +
                        "expected ${property.type}",
                )
                continue
            }
            if (value is LayerValue.Num) {
                if (property.min != null && value.value < property.min) {
                    problems.add("${layer.kind} '${layer.name}' prop '${property.name}'=${value.value} below min ${property.min}")
                }
                if (property.max != null && value.value > property.max) {
                    problems.add("${layer.kind} '${layer.name}' prop '${property.name}'=${value.value} above max ${property.max}")
                }
                if (!value.value.isFinite()) {
                    problems.add("${layer.kind} '${layer.name}' prop '${property.name}' is not finite")
                }
            }
        }
        for (name in layer.props.keys) {
            if (name !in byName) {
                problems.add("${layer.kind} '${layer.name}' has unknown prop '$name'")
            }
        }
        if (layer.children.isNotEmpty() && !layer.kind.canHaveChildren) {
            problems.add("${layer.kind} '${layer.name}' has children but is not a container")
        }
        return problems
    }

    private fun typeMatches(
        type: PropertyType,
        value: LayerValue,
    ): Boolean =
        when (type) {
            PropertyType.Num -> value is LayerValue.Num
            PropertyType.Str -> value is LayerValue.Str
            PropertyType.Bool -> value is LayerValue.Bool
            PropertyType.Color -> value is LayerValue.Col
            PropertyType.Vec -> value is LayerValue.Vec
            PropertyType.Rect -> value is LayerValue.RectVal
            PropertyType.NumList -> value is LayerValue.NumList
            PropertyType.ColorList -> value is LayerValue.ColList
            PropertyType.StrList -> value is LayerValue.StrList
        }

    /** Parses a kind by name, case-insensitive. */
    fun parseKind(name: String): LayerKind? = LayerKind.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** One-line catalog summary per kind, for docs/UI. */
    fun describe(kind: LayerKind): String {
        val spec = specFor(kind)
        val required = spec.requiredProperties().joinToString(",") { it.name }
        return "${kind.name} [${kind.category}] ${kind.description}" +
            if (required.isEmpty()) "" else " (requires: $required)"
    }
}
