package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*

/**
 * DSL Kotlin de escena: la forma ergonómica de autoría para humanos y para
 * código generado. Produce un [SceneDoc] inmutable; no valida semántica
 * (eso es del compilador, con diagnósticos acumulados, no excepciones).
 *
 * ```kotlin
 * val doc = scene("intro") {
 *     fps = Fps.FPS_30
 *     size = Size.VERTICAL_1080x1920
 *     durationFrames = 90
 *     variable("beat", 15.0)
 *     solid("bg", color = 0x0A1128)
 *     card("title", preset = "kinetic-title") { range(0, 90) }
 *     track("title", "opacity") {
 *         key(0, 0.0, Easing.EASE_OUT)
 *         key(15, 1.0)
 *     }
 *     cue("hit", frame = 15, label = "entra título", kind = CueKind.AUDIO_HIT)
 * }
 * ```
 */

@DslMarker
annotation class SceneDsl

@SceneDsl
class LayerBuilder internal constructor(
    val id: LayerId,
    val kind: String,
    private val sceneDuration: () -> Int,
) {
    private var range: FrameRange? = null
    private val params = LinkedHashMap<String, Value>()
    private val inputs = LinkedHashMap<PortName, LayerId>()
    private val properties = LinkedHashMap<String, Value>()
    var enabled: Boolean = true

    /** Rango activo [start, endExclusive) en frames. */
    fun range(
        start: Int,
        endExclusive: Int,
    ) {
        range = FrameRange(Frame(start), Frame(endExclusive))
    }

    fun range(range: FrameRange) {
        this.range = range
    }

    /** Activo desde [start] durante [length] frames. */
    fun from(
        start: Int,
        length: Int,
    ) {
        range = FrameRange.of(start, length)
    }

    fun param(
        name: String,
        value: Value,
    ) {
        params[name] = value
    }

    fun param(
        name: String,
        value: Double,
    ) {
        params[name] = Value.Scalar(value)
    }

    fun param(
        name: String,
        value: Int,
    ) {
        params[name] = Value.Scalar(value.toDouble())
    }

    fun param(
        name: String,
        value: String,
    ) {
        params[name] = Value.Text(value)
    }

    fun param(
        name: String,
        value: Boolean,
    ) {
        params[name] = Value.Bool(value)
    }

    fun param(
        name: String,
        value: Value.Color,
    ) {
        params[name] = value
    }

    fun param(
        name: String,
        value: Value.Vec2,
    ) {
        params[name] = value
    }

    /** Conecta un puerto de entrada a otro layer (explícito, pisa la cadena z). */
    fun input(
        port: String,
        fromLayer: String,
    ) {
        inputs[PortName(port)] = LayerId(fromLayer)
    }

    fun from(layer: String) = input("in", layer)

    fun matte(layer: String) = input("matte", layer)

    fun base(layer: String) = input("base", layer)

    fun over(layer: String) = input("over", layer)

    /** Propiedad constante inicial (un track sobre ella la pisa). */
    fun property(
        name: String,
        value: Value,
    ) {
        properties[name] = value
    }

    fun property(
        name: String,
        value: Double,
    ) {
        properties[name] = Value.Scalar(value)
    }

    fun property(
        name: String,
        value: Value.Vec2,
    ) {
        properties[name] = value
    }

    fun property(
        name: String,
        value: Value.Color,
    ) {
        properties[name] = value
    }

    fun opacity(value: Double) = property("opacity", value)

    fun position(
        x: Double,
        y: Double,
    ) = property("position", Value.Vec2(x, y))

    fun scale(value: Double) = property("scale", value)

    fun rotation(degrees: Double) = property("rotation", degrees * Math.PI / 180.0)

    fun gain(value: Double) = property("gain", value)

    internal fun build(): LayerDoc =
        LayerDoc(
            id = id,
            kind = kind,
            range = range ?: FrameRange.of(0, sceneDuration().coerceAtLeast(1)),
            params = params.toMap(),
            inputs = inputs.toMap(),
            properties = properties.toMap(),
            enabled = enabled,
        )
}

@SceneDsl
class ScalarTrackBuilder internal constructor() {
    private val keys = mutableListOf<Keyframe<Double>>()
    var extrapolation: Extrapolation = Extrapolation.CLAMP

    fun key(
        frame: Int,
        value: Double,
        easingToNext: Easing = Easing.Linear,
    ) {
        keys += Keyframe(Frame(frame), value, easingToNext)
    }

    fun hold(
        frame: Int,
        value: Double,
    ) {
        keys += Keyframe(Frame(frame), value, Easing.Hold, Interpolation.HOLD)
    }

    /** Fade lineal entre dos frames (dos keyframes). */
    fun fade(
        fromFrame: Int,
        toFrame: Int,
        from: Double,
        to: Double,
        easing: Easing = Easing.Linear,
    ) {
        key(fromFrame, from, easing)
        key(toFrame, to)
    }

    /** Pulso: sube y baja (tres keyframes). */
    fun pulse(
        atFrame: Int,
        widthFrames: Int,
        base: Double,
        peak: Double,
        easing: Easing = Easing.EASE_IN_OUT,
    ) {
        key(atFrame, base, easing)
        key(atFrame + widthFrames / 2, peak, easing)
        key(atFrame + widthFrames, base)
    }

    internal fun build(): TrackSource = TrackSource.ScalarKeys(keys.toList(), extrapolation)
}

@SceneDsl
class Vec2TrackBuilder internal constructor() {
    private val keys = mutableListOf<Keyframe<Value.Vec2>>()
    var extrapolation: Extrapolation = Extrapolation.CLAMP

    fun key(
        frame: Int,
        x: Double,
        y: Double,
        easingToNext: Easing = Easing.Linear,
    ) {
        keys += Keyframe(Frame(frame), Value.Vec2(x, y), easingToNext)
    }

    fun key(
        frame: Int,
        value: Value.Vec2,
        easingToNext: Easing = Easing.Linear,
    ) {
        keys += Keyframe(Frame(frame), value, easingToNext)
    }

    internal fun build(): TrackSource = TrackSource.Vec2Keys(keys.toList(), extrapolation)
}

@SceneDsl
class ColorTrackBuilder internal constructor() {
    private val keys = mutableListOf<Keyframe<Value.Color>>()
    var extrapolation: Extrapolation = Extrapolation.CLAMP

    fun key(
        frame: Int,
        color: Value.Color,
        easingToNext: Easing = Easing.Linear,
    ) {
        keys += Keyframe(Frame(frame), color, easingToNext)
    }

    fun keySrgb(
        frame: Int,
        hex: Int,
        easingToNext: Easing = Easing.Linear,
    ) {
        keys += Keyframe(Frame(frame), Value.Color.fromSrgbHex(hex), easingToNext)
    }

    internal fun build(): TrackSource = TrackSource.ColorKeys(keys.toList(), extrapolation)
}

@SceneDsl
class TextTrackBuilder internal constructor() {
    private val keys = mutableListOf<Keyframe<String>>()

    fun key(
        frame: Int,
        text: String,
    ) {
        keys += Keyframe(Frame(frame), text)
    }

    internal fun build(): TrackSource = TrackSource.TextKeys(keys.toList())
}

@SceneDsl
class SceneBuilder internal constructor(
    private val name: String,
) {
    var fps: Fps = Fps.FPS_30
    var size: Size = Size.VERTICAL_1080x1920
    var durationFrames: Int = 0

    private val layers = mutableListOf<LayerDoc>()
    private val tracks = mutableListOf<TrackDoc>()
    private val cues = mutableListOf<CueDoc>()
    private val variables = LinkedHashMap<String, Double>()
    private var autoTrackSeq = 0

    /** Duración en segundos (convierte con el fps vigente al llamar). */
    fun durationSeconds(seconds: Double) {
        durationFrames = fps.secondsToFrame(seconds).index
    }

    fun variable(
        name: String,
        value: Double,
    ) {
        variables[name] = value
    }

    // ---- Layers genéricos y atajos por kind ----

    fun layer(
        id: String,
        kind: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId {
        val builder = LayerBuilder(LayerId(id), kind) { durationFrames }
        builder.block()
        layers += builder.build()
        return LayerId(id)
    }

    fun card(
        id: String,
        preset: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "card") {
            param("preset", preset)
            block()
        }

    fun text(
        id: String,
        text: String,
        fontSize: Double = 64.0,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "text") {
            param("text", text)
            param("fontSize", fontSize)
            block()
        }

    fun image(
        id: String,
        asset: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "image") {
            param("asset", asset)
            block()
        }

    fun solid(
        id: String,
        color: Value.Color,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "solid") {
            param("color", color)
            block()
        }

    fun solid(
        id: String,
        srgbHex: Int,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId = solid(id, Value.Color.fromSrgbHex(srgbHex), block)

    fun gradient(
        id: String,
        from: Value.Color,
        to: Value.Color,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "gradient") {
            param("from", from)
            param("to", to)
            block()
        }

    fun shape(
        id: String,
        shape: String = "rect",
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "shape") {
            param("shape", shape)
            block()
        }

    fun character(
        id: String,
        rig: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "character") {
            param("rig", rig)
            block()
        }

    fun blur(
        id: String,
        fromLayer: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "blur") {
            from(fromLayer)
            block()
        }

    fun colorGrade(
        id: String,
        fromLayer: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "colorGrade") {
            from(fromLayer)
            block()
        }

    fun matte(
        id: String,
        fromLayer: String,
        matteLayer: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "matte") {
            from(fromLayer)
            matte(matteLayer)
            block()
        }

    fun composite(
        id: String,
        base: String,
        over: String,
        blend: String = "normal",
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "composite") {
            base(base)
            over(over)
            param("blend", blend)
            block()
        }

    fun audio(
        id: String,
        asset: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "audio") {
            param("asset", asset)
            block()
        }

    fun precomp(
        id: String,
        comp: String,
        block: LayerBuilder.() -> Unit = {},
    ): LayerId =
        layer(id, "precomp") {
            param("comp", comp)
            block()
        }

    // ---- Tracks ----

    /** Track escalar con keyframes; id automático determinista si no se da. */
    fun track(
        layer: String,
        property: String,
        id: String? = null,
        range: FrameRange? = null,
        block: ScalarTrackBuilder.() -> Unit,
    ): TrackId {
        val trackId = TrackId(id ?: "track-${autoTrackSeq++}-$layer-$property")
        tracks +=
            TrackDoc(
                trackId,
                LayerId(layer),
                property,
                ScalarTrackBuilder().apply(block).build(),
                range,
            )
        return trackId
    }

    fun vec2Track(
        layer: String,
        property: String,
        id: String? = null,
        range: FrameRange? = null,
        block: Vec2TrackBuilder.() -> Unit,
    ): TrackId {
        val trackId = TrackId(id ?: "track-${autoTrackSeq++}-$layer-$property")
        tracks +=
            TrackDoc(
                trackId,
                LayerId(layer),
                property,
                Vec2TrackBuilder().apply(block).build(),
                range,
            )
        return trackId
    }

    fun colorTrack(
        layer: String,
        property: String,
        id: String? = null,
        range: FrameRange? = null,
        block: ColorTrackBuilder.() -> Unit,
    ): TrackId {
        val trackId = TrackId(id ?: "track-${autoTrackSeq++}-$layer-$property")
        tracks +=
            TrackDoc(
                trackId,
                LayerId(layer),
                property,
                ColorTrackBuilder().apply(block).build(),
                range,
            )
        return trackId
    }

    fun textTrack(
        layer: String,
        property: String,
        id: String? = null,
        range: FrameRange? = null,
        block: TextTrackBuilder.() -> Unit,
    ): TrackId {
        val trackId = TrackId(id ?: "track-${autoTrackSeq++}-$layer-$property")
        tracks +=
            TrackDoc(
                trackId,
                LayerId(layer),
                property,
                TextTrackBuilder().apply(block).build(),
                range,
            )
        return trackId
    }

    /** Track gobernado por expresión escalar (frame/time/variables). */
    fun expressionTrack(
        layer: String,
        property: String,
        source: String,
        id: String? = null,
        range: FrameRange? = null,
    ): TrackId {
        val trackId = TrackId(id ?: "track-${autoTrackSeq++}-$layer-$property")
        tracks +=
            TrackDoc(
                trackId,
                LayerId(layer),
                property,
                TrackSource.Expression(source),
                range,
            )
        return trackId
    }

    fun constantTrack(
        layer: String,
        property: String,
        value: Value,
        id: String? = null,
    ): TrackId {
        val trackId = TrackId(id ?: "track-${autoTrackSeq++}-$layer-$property")
        tracks += TrackDoc(trackId, LayerId(layer), property, TrackSource.Constant(value))
        return trackId
    }

    // ---- Cues ----

    fun cue(
        id: String,
        frame: Int,
        label: String,
        kind: CueKind = CueKind.MARKER,
        payload: Map<String, String> = emptyMap(),
    ): CueId {
        cues += CueDoc(CueId(id), Frame(frame), label, kind, payload)
        return CueId(id)
    }

    /** Cue en segundos (convierte con el fps vigente). */
    fun cueAtSeconds(
        id: String,
        seconds: Double,
        label: String,
        kind: CueKind = CueKind.MARKER,
    ): CueId = cue(id, fps.secondsToFrame(seconds).index, label, kind)

    internal fun build(): SceneDoc =
        SceneDoc(
            name = name,
            fps = fps,
            size = size,
            durationFrames = durationFrames,
            layers = layers.toList(),
            tracks = tracks.toList(),
            cues = cues.toList(),
            variables = variables.toMap(),
        )
}

/** Punto de entrada del DSL. */
fun scene(
    name: String,
    block: SceneBuilder.() -> Unit,
): SceneDoc = SceneBuilder(name).apply(block).build()
