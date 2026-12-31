package com.rotalex.videostudio.core.engine.libs

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Lottie adapter contract (#96).
 *
 * Chosen library: Compottie (io.github.alexzhirkevich:compottie /
 * compottie-lite / compottie-dot), MIT, pure-Kotlin renderer since
 * v2.0, targets Android/iOS/JVM/macOS/JS/Wasm. See docs/numero-96.md
 * for the investigation and why Airbnb lottie-android / lottie-ios
 * (platform delegates, no shared JVM/desktop path) were rejected for a
 * deterministic cross-platform render factory.
 *
 * This file does NOT reimplement Compottie's renderer. It owns:
 *  - the parsed composition model needed to validate, audit features,
 *    plan frames and drive dynamic properties before/around rendering;
 *  - seek(t) sampling of keyframed properties (the engine is
 *    frame-clock driven; a renderer that only plays in real time does
 *    not fit, so sampling semantics are pinned here and the real
 *    adapter must match them);
 *  - a deterministic fake renderer emitting draw commands, used in
 *    tests, golden checks and offline previews without the library.
 */

// ---------------------------------------------------------------------------
// Geometry / color primitives (own types; no Compose/Skia leak)
// ---------------------------------------------------------------------------

data class Vec2(
    val x: Double,
    val y: Double,
) {
    operator fun plus(o: Vec2): Vec2 = Vec2(x + o.x, y + o.y)

    operator fun minus(o: Vec2): Vec2 = Vec2(x - o.x, y - o.y)

    operator fun times(s: Double): Vec2 = Vec2(x * s, y * s)

    fun lerp(
        o: Vec2,
        t: Double,
    ): Vec2 = Vec2(Numeric.lerp(x, o.x, t), Numeric.lerp(y, o.y, t))

    val length: Double get() = kotlin.math.sqrt(x * x + y * y)

    companion object {
        val ZERO = Vec2(0.0, 0.0)
    }
}

/** RGBA in 0..1, straight (non-premultiplied) alpha. */
data class Rgba(
    val r: Double,
    val g: Double,
    val b: Double,
    val a: Double = 1.0,
) {
    init {
        require(listOf(r, g, b, a).all { it in 0.0..1.0 }) { "channel out of 0..1: $r,$g,$b,$a" }
    }

    fun lerp(
        o: Rgba,
        t: Double,
    ): Rgba =
        Rgba(
            Numeric.lerp(r, o.r, t),
            Numeric.lerp(g, o.g, t),
            Numeric.lerp(b, o.b, t),
            Numeric.lerp(a, o.a, t),
        )

    fun withAlpha(alpha: Double): Rgba = copy(a = Numeric.clamp01(alpha))

    fun toArgbInt(): Int {
        fun ch(v: Double): Int = (Numeric.clamp01(v) * 255.0 + 0.5).toInt()
        return (ch(a) shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    fun toHex(): String =
        "#%02X%02X%02X".format(
            (r * 255 + 0.5).toInt(),
            (g * 255 + 0.5).toInt(),
            (b * 255 + 0.5).toInt(),
        )

    companion object {
        val TRANSPARENT = Rgba(0.0, 0.0, 0.0, 0.0)
        val BLACK = Rgba(0.0, 0.0, 0.0)
        val WHITE = Rgba(1.0, 1.0, 1.0)

        /** Lottie colors are [r,g,b] or [r,g,b,a] floats in 0..1. */
        fun fromLottie(values: List<Double>): Rgba? =
            when (values.size) {
                3 -> Rgba(clamp(values[0]), clamp(values[1]), clamp(values[2]))
                4 -> Rgba(clamp(values[0]), clamp(values[1]), clamp(values[2]), clamp(values[3]))
                else -> null
            }

        fun fromHex(hex: String): Rgba? {
            val t = hex.trim().removePrefix("#")
            val v = t.toLongOrNull(16) ?: return null
            return when (t.length) {
                6 -> Rgba(((v shr 16) and 0xFF) / 255.0, ((v shr 8) and 0xFF) / 255.0, (v and 0xFF) / 255.0)
                8 ->
                    Rgba(
                        ((v shr 16) and 0xFF) / 255.0,
                        ((v shr 8) and 0xFF) / 255.0,
                        (v and 0xFF) / 255.0,
                        ((v shr 24) and 0xFF) / 255.0,
                    )
                else -> null
            }
        }

        private fun clamp(v: Double): Double = Numeric.clamp01(v)
    }
}

/** 2D affine transform, column-vector convention: p' = M * p. */
data class Affine2D(
    val a: Double,
    val b: Double,
    val c: Double,
    val d: Double,
    val tx: Double,
    val ty: Double,
) {
    fun apply(p: Vec2): Vec2 = Vec2(a * p.x + c * p.y + tx, b * p.x + d * p.y + ty)

    /** this ∘ other (other applied first). */
    operator fun times(o: Affine2D): Affine2D =
        Affine2D(
            a * o.a + c * o.b,
            b * o.a + d * o.b,
            a * o.c + c * o.d,
            b * o.c + d * o.d,
            a * o.tx + c * o.ty + tx,
            b * o.tx + d * o.ty + ty,
        )

    val determinant: Double get() = a * d - b * c

    fun inverse(): Affine2D? {
        val det = determinant
        if (abs(det) < 1e-12) return null
        val inv = 1.0 / det
        return Affine2D(
            d * inv,
            -b * inv,
            -c * inv,
            a * inv,
            (c * ty - d * tx) * inv,
            (b * tx - a * ty) * inv,
        )
    }

    companion object {
        val IDENTITY = Affine2D(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        fun translate(
            x: Double,
            y: Double,
        ): Affine2D = Affine2D(1.0, 0.0, 0.0, 1.0, x, y)

        fun scale(
            x: Double,
            y: Double,
        ): Affine2D = Affine2D(x, 0.0, 0.0, y, 0.0, 0.0)

        fun rotateDegrees(degrees: Double): Affine2D {
            val rad = Math.toRadians(degrees)
            val cos = kotlin.math.cos(rad)
            val sin = kotlin.math.sin(rad)
            return Affine2D(cos, sin, -sin, cos, 0.0, 0.0)
        }

        /**
         * Lottie layer transform: translate(position) * rotate * scale *
         * translate(-anchor). Skew (sk/sa) is folded in when present.
         */
        fun fromLayerTransform(t: LayerTransformSample): Affine2D {
            var m = translate(t.position.x, t.position.y)
            m *= rotateDegrees(t.rotationDegrees)
            if (t.skewDegrees != 0.0) {
                val axis = Math.toRadians(t.skewAxisDegrees)
                val skew = kotlin.math.tan(Math.toRadians(t.skewDegrees))
                // Skew along an arbitrary axis: R(axis) * SkewX * R(-axis).
                m *= rotateDegrees(t.skewAxisDegrees)
                m *= Affine2D(1.0, 0.0, skew, 1.0, 0.0, 0.0)
                m *= rotateDegrees(-t.skewAxisDegrees)
                require(axis.isFinite())
            }
            m *= scale(t.scalePercent.x / 100.0, t.scalePercent.y / 100.0)
            m *= translate(-t.anchor.x, -t.anchor.y)
            return m
        }
    }
}

// ---------------------------------------------------------------------------
// Easing
// ---------------------------------------------------------------------------

/**
 * Cubic-bezier easing as in Lottie keyframes (`i`/`o` tangents).
 * Solving x(t)=progress uses Newton with a bisection fallback; the
 * result is deterministic and independent of any renderer.
 */
data class CubicBezierEasing(
    val x1: Double,
    val y1: Double,
    val x2: Double,
    val y2: Double,
) {
    fun evaluate(progress: Double): Double {
        val x = Numeric.clamp01(progress)
        if (x == 0.0 || x == 1.0) return x
        if (x1 == y1 && x2 == y2) return x // linear
        val t = solveT(x)
        return cubic(t, y1, y2)
    }

    private fun cubic(
        t: Double,
        p1: Double,
        p2: Double,
    ): Double {
        val u = 1.0 - t
        return 3 * u * u * t * p1 + 3 * u * t * t * p2 + t * t * t
    }

    private fun derivative(
        t: Double,
        p1: Double,
        p2: Double,
    ): Double {
        val u = 1.0 - t
        return 3 * u * u * p1 + 6 * u * t * (p2 - p1) + 3 * t * t * (1 - p2)
    }

    private fun solveT(x: Double): Double {
        var t = x
        repeat(8) {
            val err = cubic(t, x1, x2) - x
            if (abs(err) < 1e-9) return t
            val slope = derivative(t, x1, x2)
            if (abs(slope) < 1e-9) return@repeat
            t -= err / slope
            if (t !in 0.0..1.0) return bisection(x)
        }
        return if (abs(cubic(t, x1, x2) - x) < 1e-6) t else bisection(x)
    }

    private fun bisection(x: Double): Double {
        var lo = 0.0
        var hi = 1.0
        var t = x
        repeat(48) {
            t = (lo + hi) / 2
            val v = cubic(t, x1, x2)
            if (abs(v - x) < 1e-10) return t
            if (v < x) lo = t else hi = t
        }
        return t
    }

    companion object {
        val LINEAR = CubicBezierEasing(0.0, 0.0, 1.0, 1.0)
        val EASE = CubicBezierEasing(0.25, 0.1, 0.25, 1.0)
        val EASE_IN = CubicBezierEasing(0.42, 0.0, 1.0, 1.0)
        val EASE_OUT = CubicBezierEasing(0.0, 0.0, 0.58, 1.0)
        val EASE_IN_OUT = CubicBezierEasing(0.42, 0.0, 0.58, 1.0)
    }
}

// ---------------------------------------------------------------------------
// Keyframed properties
// ---------------------------------------------------------------------------

data class Keyframe(
    val timeFrames: Double,
    val startValues: List<Double>,
    val endValues: List<Double>? = null,
    val easingOut: CubicBezierEasing? = null,
    val easingIn: CubicBezierEasing? = null,
    val hold: Boolean = false,
    val spatialOut: Vec2? = null,
    val spatialIn: Vec2? = null,
)

/**
 * An animatable Lottie property (`{"a":1,"k":[...]}` or `{"a":0,"k":v}`).
 * Values are kept as double lists; typed views are derived.
 */
class AnimatableProperty(
    val staticValues: List<Double>?,
    val keyframes: List<Keyframe>,
    val expression: String? = null,
) {
    val isAnimated: Boolean get() = keyframes.isNotEmpty()
    val dimension: Int get() = staticValues?.size ?: keyframes.firstOrNull()?.startValues?.size ?: 0

    fun sample(frame: Double): List<Double> {
        if (keyframes.isEmpty()) return staticValues ?: emptyList()
        if (frame <= keyframes.first().timeFrames) return keyframes.first().startValues
        if (frame >= keyframes.last().timeFrames) {
            val last = keyframes.last()
            return last.endValues ?: last.startValues
        }
        var lo = 0
        var hi = keyframes.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (keyframes[mid].timeFrames <= frame) lo = mid else hi = mid - 1
        }
        val current = keyframes[lo]
        val next = keyframes.getOrNull(lo + 1) ?: return current.endValues ?: current.startValues
        if (current.hold) return current.startValues
        val span = next.timeFrames - current.timeFrames
        if (span <= 0.0) return next.startValues
        val rawT = (frame - current.timeFrames) / span
        // Lottie stores out-tangent on the current keyframe and in-tangent
        // on the next; combined they form one cubic-bezier.
        val easing =
            CubicBezierEasing(
                current.easingOut?.x1 ?: 0.0,
                current.easingOut?.y1 ?: 0.0,
                next.easingIn?.x2 ?: current.easingOut?.x2 ?: 1.0,
                next.easingIn?.y2 ?: current.easingOut?.y2 ?: 1.0,
            )
        val t = easing.evaluate(rawT)
        val from = current.startValues
        val to = current.endValues ?: next.startValues
        val size = max(from.size, to.size)
        // Spatial tangents turn a 2D position into a cubic bezier path.
        if (size >= 2 && (current.spatialOut != null || next.spatialIn != null)) {
            val p0 = Vec2(from[0], from[1])
            val p3 = Vec2(to[0], to[1])
            val p1 = p0 + (current.spatialOut ?: Vec2.ZERO)
            val p2 = p3 + (next.spatialIn ?: Vec2.ZERO)
            val u = 1.0 - t
            val point = p0 * (u * u * u) + p1 * (3 * u * u * t) + p2 * (3 * u * t * t) + p3 * (t * t * t)
            return listOf(point.x, point.y)
        }
        return List(size) { i ->
            val a = from.getOrElse(i) { 0.0 }
            val b = to.getOrElse(i) { a }
            Numeric.lerp(a, b, t)
        }
    }

    fun sampleScalar(
        frame: Double,
        default: Double = 0.0,
    ): Double = sample(frame).firstOrNull() ?: default

    fun sampleVec2(
        frame: Double,
        default: Vec2 = Vec2.ZERO,
    ): Vec2 {
        val v = sample(frame)
        return if (v.size >= 2) {
            Vec2(v[0], v[1])
        } else if (v.size == 1) {
            Vec2(v[0], v[0])
        } else {
            default
        }
    }

    companion object {
        fun static(vararg values: Double): AnimatableProperty = AnimatableProperty(values.toList(), emptyList())

        fun parse(node: JsonValue?): AnimatableProperty? {
            if (node == null) return null
            if (node is JsonValue.Num) return static(node.double)
            if (node is JsonValue.Arr) {
                val doubles = node.doubles() ?: return null
                return AnimatableProperty(doubles, emptyList())
            }
            val obj = node as? JsonValue.Obj ?: return null
            val expression = obj.str("x")
            val animated = (obj.int("a") ?: 0) == 1
            val k = obj["k"] ?: return AnimatableProperty(null, emptyList(), expression)
            if (!animated) {
                return when (k) {
                    is JsonValue.Num -> AnimatableProperty(listOf(k.double), emptyList(), expression)
                    is JsonValue.Arr -> AnimatableProperty(k.doubles() ?: emptyList(), emptyList(), expression)
                    else -> AnimatableProperty(null, emptyList(), expression)
                }
            }
            val frames = (k as? JsonValue.Arr)?.items ?: return AnimatableProperty(null, emptyList(), expression)
            val keyframes =
                frames
                    .mapNotNull { item ->
                        val kf = item as? JsonValue.Obj ?: return@mapNotNull null
                        val time = kf.num("t") ?: return@mapNotNull null
                        val start = valuesOf(kf["s"]) ?: return@mapNotNull null
                        Keyframe(
                            timeFrames = time,
                            startValues = start,
                            endValues = valuesOf(kf["e"]),
                            easingOut = easingOf(kf.obj("o")),
                            easingIn = easingOf(kf.obj("i")),
                            hold = (kf.int("h") ?: 0) == 1,
                            spatialOut = vecOf(kf["to"]),
                            spatialIn = vecOf(kf["ti"]),
                        )
                    }.sortedBy { it.timeFrames }
            return AnimatableProperty(null, keyframes, expression)
        }

        private fun valuesOf(node: JsonValue?): List<Double>? =
            when (node) {
                is JsonValue.Num -> listOf(node.double)
                is JsonValue.Arr -> node.doubles()
                else -> null
            }

        private fun vecOf(node: JsonValue?): Vec2? {
            val v = valuesOf(node) ?: return null
            return if (v.size >= 2) Vec2(v[0], v[1]) else null
        }

        private fun easingOf(obj: JsonValue.Obj?): CubicBezierEasing? {
            if (obj == null) return null

            fun first(key: String): Double? =
                when (val n = obj[key]) {
                    is JsonValue.Num -> n.double
                    is JsonValue.Arr -> (n.items.firstOrNull() as? JsonValue.Num)?.double
                    else -> null
                }
            val x = first("x") ?: return null
            val y = first("y") ?: return null
            // Stored as a half-tangent; keep it in both slots, sample()
            // picks the correct half from current/next keyframes.
            return CubicBezierEasing(x, y, x, y)
        }
    }
}

// ---------------------------------------------------------------------------
// Composition model
// ---------------------------------------------------------------------------

enum class LottieLayerType(
    val code: Int,
) {
    PRECOMP(0),
    SOLID(1),
    IMAGE(2),
    NULL(3),
    SHAPE(4),
    TEXT(5),
    AUDIO(6),
    VIDEO_PLACEHOLDER(7),
    IMAGE_SEQUENCE(8),
    UNKNOWN(-1),
    ;

    companion object {
        fun fromCode(code: Int): LottieLayerType = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

enum class BlendMode(
    val code: Int,
) {
    NORMAL(0),
    MULTIPLY(1),
    SCREEN(2),
    OVERLAY(3),
    DARKEN(4),
    LIGHTEN(5),
    COLOR_DODGE(6),
    COLOR_BURN(7),
    HARD_LIGHT(8),
    SOFT_LIGHT(9),
    DIFFERENCE(10),
    EXCLUSION(11),
    HUE(12),
    SATURATION(13),
    COLOR(14),
    LUMINOSITY(15),
    ADD(16),
    HARD_MIX(17),
    ;

    companion object {
        fun fromCode(code: Int): BlendMode = entries.firstOrNull { it.code == code } ?: NORMAL
    }
}

data class LayerTransform(
    val anchor: AnimatableProperty,
    val position: AnimatableProperty,
    val scalePercent: AnimatableProperty,
    val rotationDegrees: AnimatableProperty,
    val opacityPercent: AnimatableProperty,
    val skewDegrees: AnimatableProperty = AnimatableProperty.static(0.0),
    val skewAxisDegrees: AnimatableProperty = AnimatableProperty.static(0.0),
    val positionX: AnimatableProperty? = null,
    val positionY: AnimatableProperty? = null,
) {
    fun sample(frame: Double): LayerTransformSample {
        val pos =
            if (positionX != null && positionY != null) {
                Vec2(positionX.sampleScalar(frame), positionY.sampleScalar(frame))
            } else {
                position.sampleVec2(frame)
            }
        return LayerTransformSample(
            anchor = anchor.sampleVec2(frame),
            position = pos,
            scalePercent = scalePercent.sampleVec2(frame, Vec2(100.0, 100.0)),
            rotationDegrees = rotationDegrees.sampleScalar(frame),
            opacity = Numeric.clamp01(opacityPercent.sampleScalar(frame, 100.0) / 100.0),
            skewDegrees = skewDegrees.sampleScalar(frame),
            skewAxisDegrees = skewAxisDegrees.sampleScalar(frame),
        )
    }

    companion object {
        val IDENTITY =
            LayerTransform(
                AnimatableProperty.static(0.0, 0.0),
                AnimatableProperty.static(0.0, 0.0),
                AnimatableProperty.static(100.0, 100.0),
                AnimatableProperty.static(0.0),
                AnimatableProperty.static(100.0),
            )

        fun parse(ks: JsonValue.Obj?): LayerTransform {
            if (ks == null) return IDENTITY
            return LayerTransform(
                anchor = AnimatableProperty.parse(ks["a"]) ?: IDENTITY.anchor,
                position = AnimatableProperty.parse(ks["p"]) ?: IDENTITY.position,
                scalePercent = AnimatableProperty.parse(ks["s"]) ?: IDENTITY.scalePercent,
                rotationDegrees = AnimatableProperty.parse(ks["r"]) ?: IDENTITY.rotationDegrees,
                opacityPercent = AnimatableProperty.parse(ks["o"]) ?: IDENTITY.opacityPercent,
                skewDegrees = AnimatableProperty.parse(ks["sk"]) ?: AnimatableProperty.static(0.0),
                skewAxisDegrees = AnimatableProperty.parse(ks["sa"]) ?: AnimatableProperty.static(0.0),
                positionX = AnimatableProperty.parse(ks["px"]),
                positionY = AnimatableProperty.parse(ks["py"]),
            )
        }
    }
}

data class LayerTransformSample(
    val anchor: Vec2,
    val position: Vec2,
    val scalePercent: Vec2,
    val rotationDegrees: Double,
    val opacity: Double,
    val skewDegrees: Double = 0.0,
    val skewAxisDegrees: Double = 0.0,
) {
    fun matrix(): Affine2D = Affine2D.fromLayerTransform(this)
}

data class LottieMarker(
    val name: String,
    val startFrame: Double,
    val durationFrames: Double,
    val comment: String = "",
)

data class LottieAsset(
    val id: String,
    val width: Int?,
    val height: Int?,
    val fileName: String?,
    val directory: String?,
    val embeddedDataUri: String?,
    val isPrecomp: Boolean,
    val layers: List<LottieLayer> = emptyList(),
) {
    val isEmbedded: Boolean get() = embeddedDataUri?.startsWith("data:") == true
    val isExternalImage: Boolean get() = !isPrecomp && !isEmbedded && fileName != null
}

data class LottieLayer(
    val index: Int,
    val name: String,
    val type: LottieLayerType,
    val parentIndex: Int?,
    val refId: String?,
    val transform: LayerTransform,
    val inFrame: Double,
    val outFrame: Double,
    val startFrame: Double,
    val timeStretch: Double,
    val blendMode: BlendMode,
    val isMatte: Boolean,
    val matteType: Int?,
    val hidden: Boolean,
    val solidColor: Rgba?,
    val solidWidth: Int?,
    val solidHeight: Int?,
    val shapes: List<JsonValue.Obj>,
    val text: String?,
    val hasMask: Boolean,
    val hasEffects: Boolean,
    val raw: JsonValue.Obj,
) {
    fun isVisibleAt(frame: Double): Boolean = !hidden && frame >= inFrame && frame < outFrame

    /** Local frame inside this layer, honoring start time and time stretch. */
    fun localFrame(compositionFrame: Double): Double =
        startFrame + (compositionFrame - inFrame) * if (timeStretch == 0.0) 1.0 else 1.0 / timeStretch
}

data class LottieComposition(
    val version: String,
    val name: String,
    val frameRate: Double,
    val inFrame: Double,
    val outFrame: Double,
    val width: Int,
    val height: Int,
    val layers: List<LottieLayer>,
    val assets: List<LottieAsset>,
    val markers: List<LottieMarker>,
    val fonts: List<String>,
    val raw: JsonValue.Obj,
) {
    val durationFrames: Double get() = max(0.0, outFrame - inFrame)
    val durationSeconds: Double get() = if (frameRate > 0) durationFrames / frameRate else 0.0
    val aspectRatio: Double get() = if (height == 0) 0.0 else width.toDouble() / height

    fun frameAt(progress: Double): Double = inFrame + Numeric.clamp01(progress) * durationFrames

    fun progressAt(frame: Double): Double = if (durationFrames == 0.0) 0.0 else Numeric.clamp01((frame - inFrame) / durationFrames)

    fun frameAtSeconds(
        seconds: Double,
        loop: Boolean = false,
    ): Double {
        val raw = inFrame + seconds * frameRate
        if (!loop || durationFrames == 0.0) return raw.coerceIn(inFrame, outFrame)
        val wrapped = Numeric.floorMod(((raw - inFrame) * 1000).toLong(), (durationFrames * 1000).toLong())
        return inFrame + wrapped / 1000.0
    }

    fun layerByIndex(index: Int): LottieLayer? = layers.firstOrNull { it.index == index }

    fun assetById(id: String): LottieAsset? = assets.firstOrNull { it.id == id }

    fun marker(name: String): LottieMarker? = markers.firstOrNull { it.name == name }

    /** World matrix of a layer at [frame], walking the parent chain (cycle-safe). */
    fun worldMatrix(
        layer: LottieLayer,
        frame: Double,
    ): Affine2D {
        var matrix = layer.transform.sample(layer.localFrame(frame)).matrix()
        var parentIndex = layer.parentIndex
        val visited = mutableSetOf(layer.index)
        var depth = 0
        while (parentIndex != null && depth < 64) {
            if (!visited.add(parentIndex)) break
            val parent = layerByIndex(parentIndex) ?: break
            matrix = parent.transform.sample(parent.localFrame(frame)).matrix() * matrix
            parentIndex = parent.parentIndex
            depth++
        }
        return matrix
    }

    fun worldOpacity(
        layer: LottieLayer,
        frame: Double,
    ): Double {
        var opacity = layer.transform.sample(layer.localFrame(frame)).opacity
        var parentIndex = layer.parentIndex
        val visited = mutableSetOf(layer.index)
        var depth = 0
        while (parentIndex != null && depth < 64) {
            if (!visited.add(parentIndex)) break
            val parent = layerByIndex(parentIndex) ?: break
            opacity *= parent.transform.sample(parent.localFrame(frame)).opacity
            parentIndex = parent.parentIndex
            depth++
        }
        return Numeric.clamp01(opacity)
    }
}

object LottieParser {
    fun parse(json: String): LibResult<LottieComposition> =
        JsonParser.parse(json).flatMap { value ->
            val obj =
                value as? JsonValue.Obj
                    ?: return@flatMap LibResult.Err(LibError.InvalidInput("Lottie root must be a JSON object"))
            parseObject(obj)
        }

    fun parseObject(root: JsonValue.Obj): LibResult<LottieComposition> =
        LibResult.catching {
            val frameRate = root.num("fr") ?: libFail(LibError.InvalidInput("missing fr (frame rate)"))
            val inFrame = root.num("ip") ?: 0.0
            val outFrame = root.num("op") ?: libFail(LibError.InvalidInput("missing op (out frame)"))
            val width = root.int("w") ?: libFail(LibError.InvalidInput("missing w (width)"))
            val height = root.int("h") ?: libFail(LibError.InvalidInput("missing h (height)"))
            if (frameRate <= 0) libFail(LibError.InvalidInput("frame rate must be positive: $frameRate"))
            if (width <= 0 || height <= 0) libFail(LibError.InvalidInput("canvas must be positive: ${width}x$height"))
            if (outFrame < inFrame) libFail(LibError.InvalidInput("op < ip ($outFrame < $inFrame)"))

            val assets =
                (root.arr("assets")?.items ?: emptyList()).mapNotNull { item ->
                    val a = item as? JsonValue.Obj ?: return@mapNotNull null
                    val id = a.str("id") ?: return@mapNotNull null
                    val precompLayers =
                        (a.arr("layers")?.items ?: emptyList())
                            .mapNotNull { (it as? JsonValue.Obj)?.let { layer -> parseLayer(layer) } }
                    LottieAsset(
                        id = id,
                        width = a.int("w"),
                        height = a.int("h"),
                        fileName = a.str("p"),
                        directory = a.str("u"),
                        embeddedDataUri = a.str("p")?.takeIf { it.startsWith("data:") },
                        isPrecomp = a.has("layers"),
                        layers = precompLayers,
                    )
                }

            val layers =
                (root.arr("layers")?.items ?: emptyList())
                    .mapNotNull { (it as? JsonValue.Obj)?.let { layer -> parseLayer(layer) } }

            val markers =
                (root.arr("markers")?.items ?: emptyList()).mapNotNull { item ->
                    val m = item as? JsonValue.Obj ?: return@mapNotNull null
                    LottieMarker(
                        name = m.str("cm") ?: "",
                        startFrame = m.num("tm") ?: 0.0,
                        durationFrames = m.num("dr") ?: 0.0,
                    )
                }

            val fonts =
                (root.obj("fonts")?.arr("list")?.items ?: emptyList())
                    .mapNotNull { (it as? JsonValue.Obj)?.str("fFamily") }

            LottieComposition(
                version = root.str("v") ?: "",
                name = root.str("nm") ?: "",
                frameRate = frameRate,
                inFrame = inFrame,
                outFrame = outFrame,
                width = width,
                height = height,
                layers = layers,
                assets = assets,
                markers = markers,
                fonts = fonts,
                raw = root,
            )
        }

    private fun parseLayer(obj: JsonValue.Obj): LottieLayer {
        val type = LottieLayerType.fromCode(obj.int("ty") ?: -1)
        val shapes = (obj.arr("shapes")?.items ?: emptyList()).mapNotNull { it as? JsonValue.Obj }
        val text = extractText(obj)
        return LottieLayer(
            index = obj.int("ind") ?: -1,
            name = obj.str("nm") ?: "",
            type = type,
            parentIndex = obj.int("parent"),
            refId = obj.str("refId"),
            transform = LayerTransform.parse(obj.obj("ks")),
            inFrame = obj.num("ip") ?: 0.0,
            outFrame = obj.num("op") ?: Double.MAX_VALUE,
            startFrame = obj.num("st") ?: 0.0,
            timeStretch = obj.num("sr") ?: 1.0,
            blendMode = BlendMode.fromCode(obj.int("bm") ?: 0),
            isMatte = (obj.int("td") ?: 0) == 1,
            matteType = obj.int("tt"),
            hidden = obj.bool("hd") ?: false,
            solidColor = obj.str("sc")?.let { Rgba.fromHex(it) },
            solidWidth = obj.int("sw"),
            solidHeight = obj.int("sh"),
            shapes = shapes,
            text = text,
            hasMask = obj.has("masksProperties") || obj.has("hasMask"),
            hasEffects = obj.has("ef"),
            raw = obj,
        )
    }

    private fun extractText(layer: JsonValue.Obj): String? {
        val doc =
            layer
                .obj("t")
                ?.obj("d")
                ?.arr("k")
                ?.items
                ?.firstOrNull() as? JsonValue.Obj ?: return null
        return doc.obj("s")?.str("t")
    }
}

// ---------------------------------------------------------------------------
// Feature audit: what will Compottie (or any renderer) actually support?
// ---------------------------------------------------------------------------

enum class LottieFeature(
    val label: String,
) {
    EXPRESSIONS("expressions"),
    MASKS("masks"),
    MATTES("track mattes"),
    EFFECTS("effects"),
    TEXT_LAYER("text layer"),
    IMAGE_LAYER("image layer"),
    EXTERNAL_IMAGE("external image asset"),
    EMBEDDED_IMAGE("embedded image asset"),
    PRECOMP("precomposition"),
    SHAPE_GRADIENT("gradient fill/stroke"),
    SHAPE_TRIM_PATHS("trim paths"),
    SHAPE_REPEATER("repeater"),
    SHAPE_MERGE_PATHS("merge paths"),
    SHAPE_STAR("star/polystar"),
    BLEND_MODE("non-normal blend mode"),
    TIME_REMAP("time remapping"),
    THREE_D("3D layer"),
    AUDIO_LAYER("audio layer"),
    MARKERS("markers"),
    DASH_STROKE("dashed stroke"),
    ROUND_CORNERS("round corners"),
    PUCKER_BLOAT("pucker & bloat"),
    TWIST("twist"),
    ZIG_ZAG("zig zag"),
}

data class LottieAudit(
    val features: Set<LottieFeature>,
    val layerCount: Int,
    val shapeCount: Int,
    val keyframeCount: Int,
    val expressionCount: Int,
    val warnings: List<String>,
) {
    /** compottie-lite drops expressions; flag it before choosing the artifact. */
    fun requiresFullCompottie(): Boolean = LottieFeature.EXPRESSIONS in features

    fun recommendedArtifact(): String = if (requiresFullCompottie()) "compottie" else "compottie-lite"
}

object LottieAuditor {
    fun audit(comp: LottieComposition): LottieAudit {
        val features = mutableSetOf<LottieFeature>()
        val warnings = mutableListOf<String>()
        var shapeCount = 0
        var keyframes = 0
        var expressions = 0

        fun countProperty(p: AnimatableProperty) {
            keyframes += p.keyframes.size
            if (p.expression != null) expressions++
        }

        fun auditLayer(layer: LottieLayer) {
            when (layer.type) {
                LottieLayerType.TEXT -> features += LottieFeature.TEXT_LAYER
                LottieLayerType.IMAGE -> features += LottieFeature.IMAGE_LAYER
                LottieLayerType.PRECOMP -> features += LottieFeature.PRECOMP
                LottieLayerType.AUDIO -> features += LottieFeature.AUDIO_LAYER
                else -> Unit
            }
            if (layer.hasMask) features += LottieFeature.MASKS
            if (layer.hasEffects) features += LottieFeature.EFFECTS
            if (layer.isMatte || layer.matteType != null) features += LottieFeature.MATTES
            if (layer.blendMode != BlendMode.NORMAL) features += LottieFeature.BLEND_MODE
            if (layer.raw.has("tm")) features += LottieFeature.TIME_REMAP
            if ((layer.raw.int("ddd") ?: 0) == 1) features += LottieFeature.THREE_D
            listOf(
                layer.transform.anchor,
                layer.transform.position,
                layer.transform.scalePercent,
                layer.transform.rotationDegrees,
                layer.transform.opacityPercent,
            ).forEach { countProperty(it) }
            shapeCount += layer.shapes.size
            layer.shapes.forEach { auditShape(it, features) }
            // Expressions can hide anywhere: scan the raw subtree.
            expressions += countExpressions(layer.raw)
        }

        comp.layers.forEach { auditLayer(it) }
        comp.assets.forEach { asset ->
            if (asset.isEmbedded) features += LottieFeature.EMBEDDED_IMAGE
            if (asset.isExternalImage) {
                features += LottieFeature.EXTERNAL_IMAGE
                warnings += "external image asset '${asset.id}' (${asset.fileName}) needs an asset manager at render time"
            }
            asset.layers.forEach { auditLayer(it) }
        }
        if (comp.markers.isNotEmpty()) features += LottieFeature.MARKERS
        if (expressions > 0) {
            features += LottieFeature.EXPRESSIONS
            warnings += "$expressions expression(s): compottie-lite cannot evaluate them; use compottie"
        }
        if (LottieFeature.EFFECTS in features) {
            warnings += "effects present: verify against Compottie supported_features before promising parity"
        }
        if (comp.frameRate > 120) warnings += "frame rate ${comp.frameRate} is unusually high for a render factory"
        if (comp.width > 4096 || comp.height > 4096) warnings += "canvas ${comp.width}x${comp.height} exceeds 4096px"
        val duplicateIndices =
            comp.layers
                .groupBy { it.index }
                .filterValues { it.size > 1 }
                .keys
        if (duplicateIndices.isNotEmpty()) warnings += "duplicate layer indices: $duplicateIndices"

        return LottieAudit(features, comp.layers.size, shapeCount, keyframes, expressions, warnings)
    }

    private fun auditShape(
        shape: JsonValue.Obj,
        features: MutableSet<LottieFeature>,
    ) {
        when (shape.str("ty")) {
            "gf", "gs" -> features += LottieFeature.SHAPE_GRADIENT
            "tm" -> features += LottieFeature.SHAPE_TRIM_PATHS
            "rp" -> features += LottieFeature.SHAPE_REPEATER
            "mm" -> features += LottieFeature.SHAPE_MERGE_PATHS
            "sr" -> features += LottieFeature.SHAPE_STAR
            "rd" -> features += LottieFeature.ROUND_CORNERS
            "pb" -> features += LottieFeature.PUCKER_BLOAT
            "tw" -> features += LottieFeature.TWIST
            "zz" -> features += LottieFeature.ZIG_ZAG
            "st" -> {
                val dashes = shape.arr("d")
                if (dashes != null && dashes.items.isNotEmpty()) features += LottieFeature.DASH_STROKE
            }
            "gr" ->
                (shape.arr("it")?.items ?: emptyList())
                    .mapNotNull { it as? JsonValue.Obj }
                    .forEach { auditShape(it, features) }
        }
    }

    private fun countExpressions(node: JsonValue): Int =
        when (node) {
            is JsonValue.Obj ->
                node.entries.sumOf { (k, v) ->
                    (if (k == "x" && v is JsonValue.Str) 1 else 0) + countExpressions(v)
                }
            is JsonValue.Arr -> node.items.sumOf { countExpressions(it) }
            else -> 0
        }
}

// ---------------------------------------------------------------------------
// Dynamic properties (recolor / retext without re-exporting from AE)
// ---------------------------------------------------------------------------

sealed interface DynamicProperty {
    val layerNamePattern: String

    fun matches(layerName: String): Boolean =
        layerNamePattern == "*" ||
            layerNamePattern == layerName ||
            (layerNamePattern.endsWith("*") && layerName.startsWith(layerNamePattern.dropLast(1)))

    data class Recolor(
        override val layerNamePattern: String,
        val color: Rgba,
    ) : DynamicProperty

    data class SetOpacity(
        override val layerNamePattern: String,
        val opacity: Double,
    ) : DynamicProperty

    data class SetText(
        override val layerNamePattern: String,
        val text: String,
    ) : DynamicProperty

    data class SetProgress(
        override val layerNamePattern: String,
        val progress: Double,
    ) : DynamicProperty
}

// ---------------------------------------------------------------------------
// Renderer contract + deterministic fake
// ---------------------------------------------------------------------------

sealed interface DrawCommand {
    val layerIndex: Int
    val layerName: String

    data class Solid(
        override val layerIndex: Int,
        override val layerName: String,
        val matrix: Affine2D,
        val opacity: Double,
        val color: Rgba,
        val width: Int,
        val height: Int,
        val blendMode: BlendMode,
    ) : DrawCommand

    data class ShapeGroup(
        override val layerIndex: Int,
        override val layerName: String,
        val matrix: Affine2D,
        val opacity: Double,
        val shapeTypes: List<String>,
        val fillColors: List<Rgba>,
        val blendMode: BlendMode,
    ) : DrawCommand

    data class ImageRef(
        override val layerIndex: Int,
        override val layerName: String,
        val matrix: Affine2D,
        val opacity: Double,
        val assetId: String,
        val embedded: Boolean,
    ) : DrawCommand

    data class TextRun(
        override val layerIndex: Int,
        override val layerName: String,
        val matrix: Affine2D,
        val opacity: Double,
        val text: String,
    ) : DrawCommand

    data class PrecompRef(
        override val layerIndex: Int,
        override val layerName: String,
        val matrix: Affine2D,
        val opacity: Double,
        val assetId: String?,
        val childCommands: List<DrawCommand>,
    ) : DrawCommand
}

data class LottieRenderRequest(
    val composition: LottieComposition,
    val frame: Double,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val dynamicProperties: List<DynamicProperty> = emptyList(),
    val background: Rgba = Rgba.TRANSPARENT,
) {
    init {
        require(viewportWidth > 0 && viewportHeight > 0) { "viewport must be positive" }
    }

    /** Fit-inside scale + centering offset for the composition canvas. */
    fun fitTransform(): Affine2D {
        val scale =
            min(
                viewportWidth.toDouble() / composition.width,
                viewportHeight.toDouble() / composition.height,
            )
        val tx = (viewportWidth - composition.width * scale) / 2
        val ty = (viewportHeight - composition.height * scale) / 2
        return Affine2D(scale, 0.0, 0.0, scale, tx, ty)
    }
}

data class LottieRenderResult(
    val frame: Double,
    val progress: Double,
    val commands: List<DrawCommand>,
    val warnings: List<String> = emptyList(),
) {
    fun flattened(): List<DrawCommand> {
        val out = mutableListOf<DrawCommand>()

        fun walk(commands: List<DrawCommand>) {
            for (c in commands) {
                out += c
                if (c is DrawCommand.PrecompRef) walk(c.childCommands)
            }
        }
        walk(commands)
        return out
    }
}

/**
 * The interface the real Compottie adapter implements in the
 * integrating module. Rendering is seek-based: [render] is a pure
 * function of the request (same frame in, same pixels out), which is
 * what the frame clock / CAS cache require.
 */
interface LottieRenderer : LibraryAdapter {
    fun load(json: String): LibResult<LottieComposition>

    fun render(request: LottieRenderRequest): LibResult<LottieRenderResult>

    fun audit(composition: LottieComposition): LottieAudit = LottieAuditor.audit(composition)
}

/**
 * Deterministic fake: parses for real, samples transforms for real,
 * emits draw commands instead of pixels. It is the reference for
 * seek(t) semantics and lets the whole pipeline run in tests and CI
 * without the Compottie dependency.
 */
class FakeLottieRenderer : LottieRenderer {
    override val adapterId: String = "lottie-fake"
    private var closed = false
    var renderCount: Int = 0
        private set

    override fun health(): AdapterHealth =
        AdapterHealth(
            adapterId,
            if (closed) AdapterState.CLOSED else AdapterState.READY,
            libraryCoordinate = null,
            detail = "deterministic fake; no third-party renderer",
            capabilities = setOf("seek", "dynamic-properties", "audit"),
        )

    override fun close() {
        closed = true
    }

    override fun load(json: String): LibResult<LottieComposition> {
        if (closed) return LibResult.Err(LibError.NotAvailable("renderer closed"))
        return LottieParser.parse(json)
    }

    override fun render(request: LottieRenderRequest): LibResult<LottieRenderResult> {
        if (closed) return LibResult.Err(LibError.NotAvailable("renderer closed"))
        renderCount++
        val comp = request.composition
        val warnings = mutableListOf<String>()
        val fit = request.fitTransform()
        val commands = renderLayers(comp, comp.layers, request.frame, fit, 1.0, request, warnings, depth = 0)
        return LibResult.Ok(
            LottieRenderResult(request.frame, comp.progressAt(request.frame), commands, warnings),
        )
    }

    private fun renderLayers(
        comp: LottieComposition,
        layers: List<LottieLayer>,
        frame: Double,
        parentMatrix: Affine2D,
        parentOpacity: Double,
        request: LottieRenderRequest,
        warnings: MutableList<String>,
        depth: Int,
    ): List<DrawCommand> {
        if (depth > 16) {
            warnings += "precomp nesting deeper than 16; truncated"
            return emptyList()
        }
        val out = mutableListOf<DrawCommand>()
        // Lottie lists layers top-first; painters order is reverse.
        for (layer in layers.asReversed()) {
            if (!layer.isVisibleAt(frame)) continue
            val local = layer.localFrame(frame)
            val sample = layer.transform.sample(local)
            var opacity = parentOpacity * sample.opacity
            var recolor: Rgba? = null
            var textOverride: String? = null
            for (prop in request.dynamicProperties) {
                if (!prop.matches(layer.name)) continue
                when (prop) {
                    is DynamicProperty.Recolor -> recolor = prop.color
                    is DynamicProperty.SetOpacity -> opacity = Numeric.clamp01(prop.opacity)
                    is DynamicProperty.SetText -> textOverride = prop.text
                    is DynamicProperty.SetProgress -> Unit // handled by caller via frame
                }
            }
            if (opacity <= 0.0) continue
            val matrix = parentMatrix * sample.matrix()
            when (layer.type) {
                LottieLayerType.SOLID ->
                    out +=
                        DrawCommand.Solid(
                            layer.index,
                            layer.name,
                            matrix,
                            opacity,
                            recolor ?: layer.solidColor ?: Rgba.BLACK,
                            layer.solidWidth ?: comp.width,
                            layer.solidHeight ?: comp.height,
                            layer.blendMode,
                        )
                LottieLayerType.SHAPE ->
                    out +=
                        DrawCommand.ShapeGroup(
                            layer.index,
                            layer.name,
                            matrix,
                            opacity,
                            shapeTypes = collectShapeTypes(layer.shapes),
                            fillColors = collectFillColors(layer.shapes, recolor),
                            blendMode = layer.blendMode,
                        )
                LottieLayerType.IMAGE -> {
                    val asset = layer.refId?.let { comp.assetById(it) }
                    if (asset == null) warnings += "image layer '${layer.name}' references missing asset '${layer.refId}'"
                    out +=
                        DrawCommand.ImageRef(
                            layer.index,
                            layer.name,
                            matrix,
                            opacity,
                            assetId = layer.refId ?: "",
                            embedded = asset?.isEmbedded == true,
                        )
                }
                LottieLayerType.TEXT ->
                    out +=
                        DrawCommand.TextRun(
                            layer.index,
                            layer.name,
                            matrix,
                            opacity,
                            text = textOverride ?: layer.text ?: "",
                        )
                LottieLayerType.PRECOMP -> {
                    val asset = layer.refId?.let { comp.assetById(it) }
                    val children =
                        if (asset == null) {
                            warnings += "precomp layer '${layer.name}' references missing asset '${layer.refId}'"
                            emptyList()
                        } else {
                            renderLayers(comp, asset.layers, local, matrix, opacity, request, warnings, depth + 1)
                        }
                    out += DrawCommand.PrecompRef(layer.index, layer.name, matrix, opacity, layer.refId, children)
                }
                LottieLayerType.NULL, LottieLayerType.AUDIO,
                LottieLayerType.VIDEO_PLACEHOLDER, LottieLayerType.IMAGE_SEQUENCE,
                LottieLayerType.UNKNOWN,
                -> Unit
            }
        }
        return out
    }

    private fun collectShapeTypes(shapes: List<JsonValue.Obj>): List<String> {
        val out = mutableListOf<String>()

        fun walk(shape: JsonValue.Obj) {
            shape.str("ty")?.let { out += it }
            (shape.arr("it")?.items ?: emptyList()).mapNotNull { it as? JsonValue.Obj }.forEach { walk(it) }
        }
        shapes.forEach { walk(it) }
        return out
    }

    private fun collectFillColors(
        shapes: List<JsonValue.Obj>,
        recolor: Rgba?,
    ): List<Rgba> {
        if (recolor != null) return listOf(recolor)
        val out = mutableListOf<Rgba>()

        fun walk(shape: JsonValue.Obj) {
            if (shape.str("ty") == "fl" || shape.str("ty") == "st") {
                val colorProp = AnimatableProperty.parse(shape.obj("c"))
                val values = colorProp?.sample(0.0)
                if (values != null) Rgba.fromLottie(values)?.let { out += it }
            }
            (shape.arr("it")?.items ?: emptyList()).mapNotNull { it as? JsonValue.Obj }.forEach { walk(it) }
        }
        shapes.forEach { walk(it) }
        return out
    }
}

// ---------------------------------------------------------------------------
// dotLottie (.lottie zip: manifest.json + animations/*.json + images/)
// ---------------------------------------------------------------------------

data class DotLottieManifest(
    val version: String,
    val generator: String,
    val animations: List<DotLottieAnimation>,
    val author: String = "",
)

data class DotLottieAnimation(
    val id: String,
    val speed: Double = 1.0,
    val loop: Boolean = false,
    val autoplay: Boolean = false,
    val themeColor: String? = null,
)

object DotLottie {
    fun parseManifest(json: String): LibResult<DotLottieManifest> =
        JsonParser.parse(json).flatMap { value ->
            val obj =
                value as? JsonValue.Obj
                    ?: return@flatMap LibResult.Err(LibError.InvalidInput("manifest must be an object"))
            val animations =
                (obj.arr("animations")?.items ?: emptyList()).mapNotNull { item ->
                    val a = item as? JsonValue.Obj ?: return@mapNotNull null
                    val id = a.str("id") ?: return@mapNotNull null
                    DotLottieAnimation(
                        id = id,
                        speed = a.num("speed") ?: 1.0,
                        loop = a.bool("loop") ?: false,
                        autoplay = a.bool("autoplay") ?: false,
                        themeColor = a.str("themeColor"),
                    )
                }
            if (animations.isEmpty()) {
                LibResult.Err(LibError.InvalidInput("dotLottie manifest declares no animations"))
            } else {
                LibResult.Ok(
                    DotLottieManifest(
                        version = obj.str("version") ?: "",
                        generator = obj.str("generator") ?: "",
                        animations = animations,
                        author = obj.str("author") ?: "",
                    ),
                )
            }
        }

    /** Animation entry path inside the zip for a manifest animation id. */
    fun animationPath(id: String): String = "animations/$id.json"

    fun isDotLottieFileName(name: String): Boolean = name.lowercase().endsWith(".lottie")

    /**
     * Frame plan for rendering a composition into a video timeline:
     * exact rational mapping so a 29.97fps comp in a 30fps video does
     * not drift. Returns composition frame per output frame.
     */
    fun framePlan(
        comp: LottieComposition,
        outputFps: Double,
        outputFrames: Int,
        loop: Boolean,
    ): List<Double> {
        require(outputFps > 0 && outputFrames >= 0)
        return List(outputFrames) { i ->
            val seconds = i / outputFps
            comp.frameAtSeconds(seconds, loop)
        }
    }

    /** Progress values for a marker segment, e.g. intro -> loop -> outro. */
    fun markerSegment(
        comp: LottieComposition,
        markerName: String,
    ): ClosedFloatingPointRange<Double>? {
        val marker = comp.marker(markerName) ?: return null
        val start = comp.progressAt(marker.startFrame)
        val end = comp.progressAt(marker.startFrame + max(0.0, marker.durationFrames))
        return start..max(start, end)
    }

    /** Rough decoded-memory estimate for planning caches (RGBA canvas + assets). */
    fun estimateDecodedBytes(comp: LottieComposition): Long {
        var bytes = comp.width.toLong() * comp.height * 4
        for (asset in comp.assets) {
            val w = asset.width ?: continue
            val h = asset.height ?: continue
            bytes += w.toLong() * h * 4
        }
        return bytes
    }

    fun scaleForDensity(
        comp: LottieComposition,
        targetWidth: Int,
    ): Double {
        require(targetWidth > 0)
        return targetWidth.toDouble() / comp.width
    }

    /** Eased progress remap used by dynamic-property driven playback. */
    fun easedProgress(
        progress: Double,
        easing: CubicBezierEasing,
    ): Double = easing.evaluate(Numeric.clamp01(progress)).let { if (it.isNaN()) 0.0 else it }

    fun pingPongProgress(progress: Double): Double {
        val wrapped = Numeric.wrap01(progress)
        return if (wrapped < 0.5) wrapped * 2 else (1.0 - wrapped) * 2
    }

    fun repeatProgress(
        progress: Double,
        repeats: Double,
    ): Double {
        require(repeats > 0)
        val scaled = progress * repeats
        return if (progress >= 1.0) 1.0 else Numeric.wrap01(scaled)
    }

    /** Keyframe density: frames that actually change, for cache invalidation. */
    fun distinctSampleFrames(comp: LottieComposition): List<Double> {
        val frames = sortedSetOf(comp.inFrame, comp.outFrame)

        fun collect(layer: LottieLayer) {
            listOf(
                layer.transform.anchor,
                layer.transform.position,
                layer.transform.scalePercent,
                layer.transform.rotationDegrees,
                layer.transform.opacityPercent,
            ).forEach { prop -> prop.keyframes.forEach { frames += it.timeFrames } }
            frames += layer.inFrame
            frames += min(layer.outFrame, comp.outFrame)
        }
        comp.layers.forEach { collect(it) }
        comp.assets.forEach { asset -> asset.layers.forEach { collect(it) } }
        return frames.filter { it in comp.inFrame..comp.outFrame }
    }

    fun pow2Ceil(value: Int): Int {
        if (value <= 1) return 1
        var p = 1
        while (p < value) p = p shl 1
        return p
    }

    /** Texture-atlas friendly size for a composition rendered offscreen. */
    fun atlasSize(comp: LottieComposition): Pair<Int, Int> = pow2Ceil(comp.width) to pow2Ceil(comp.height)

    fun opacityCurve(
        comp: LottieComposition,
        layerName: String,
        samples: Int,
    ): List<Double> {
        require(samples > 1)
        val layer = comp.layers.firstOrNull { it.name == layerName } ?: return List(samples) { 0.0 }
        return List(samples) { i ->
            // outFrame is exclusive in Lottie; sample the last instant inside.
            val frame = minOf(comp.frameAt(i.toDouble() / (samples - 1)), comp.outFrame - 1e-6)
            if (layer.isVisibleAt(frame)) comp.worldOpacity(layer, frame) else 0.0
        }
    }

    /** Sanity: sampled values must stay finite across the whole timeline. */
    fun validateFinite(
        comp: LottieComposition,
        samples: Int = 33,
    ): List<String> {
        val problems = mutableListOf<String>()
        for (i in 0 until samples) {
            val frame = comp.frameAt(if (samples == 1) 0.0 else i.toDouble() / (samples - 1))
            for (layer in comp.layers) {
                val sample = layer.transform.sample(layer.localFrame(frame))
                val values =
                    listOf(
                        sample.position.x,
                        sample.position.y,
                        sample.scalePercent.x,
                        sample.scalePercent.y,
                        sample.rotationDegrees,
                        sample.opacity,
                    )
                if (values.any { !it.isFinite() }) {
                    problems += "layer '${layer.name}' produced non-finite transform at frame $frame"
                }
            }
        }
        return problems.distinct()
    }

    /** Content hash of the canonical JSON: cache key for parsed compositions. */
    fun contentHash(json: String): LibResult<String> =
        JsonParser.parse(json).map { value ->
            Deterministic.sha256Hex(JsonValue.canonicalValue(value).render())
        }

    fun speedAdjustedDurationSeconds(
        comp: LottieComposition,
        speed: Double,
    ): Double {
        require(speed > 0)
        return comp.durationSeconds / speed
    }

    fun frameForTimecode(
        comp: LottieComposition,
        hours: Int,
        minutes: Int,
        seconds: Int,
        frames: Int,
    ): Double {
        val totalSeconds = hours * 3600.0 + minutes * 60.0 + seconds + frames / comp.frameRate
        return comp.inFrame + totalSeconds * comp.frameRate
    }

    /** Trimmed composition bounds (markers or explicit range) as progress. */
    fun trimProgress(
        comp: LottieComposition,
        startFrame: Double,
        endFrame: Double,
    ): Pair<Double, Double> {
        val a = comp.progressAt(min(startFrame, endFrame))
        val b = comp.progressAt(max(startFrame, endFrame))
        return a to b
    }

    fun layerNames(comp: LottieComposition): List<String> = comp.layers.map { it.name }

    fun findLayer(
        comp: LottieComposition,
        name: String,
    ): LottieLayer? = comp.layers.firstOrNull { it.name == name }

    /** Interpolation exponent helper for scale/opacity ramps in presets. */
    fun ramp(
        progress: Double,
        exponent: Double,
    ): Double = Numeric.clamp01(progress).pow(exponent)
}
