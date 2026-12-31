package com.rotalex.videostudio.core.engine.layers

import com.rotalex.videostudio.core.engine.raster.ArgbColor
import com.rotalex.videostudio.core.engine.raster.BlendMode
import com.rotalex.videostudio.core.engine.raster.Path
import com.rotalex.videostudio.core.engine.raster.Rect
import com.rotalex.videostudio.core.engine.raster.Transform
import com.rotalex.videostudio.core.engine.raster.Vec2

/**
 * Scene/layer model (number 56). A [Scene] is a tree of [Layer]s; a card is
 * just one layer kind among many, not a special engine concept. Layers are
 * immutable values; edits produce new scenes (see SceneGraph/History).
 */

/** Stable layer identity; unique within a scene. */
data class LayerId(
    val value: String,
) {
    init {
        require(value.isNotBlank()) { "layer id must not be blank" }
    }

    override fun toString(): String = value
}

/** Typed property value stored on a layer; schema lives in LayerTaxonomy. */
sealed interface LayerValue {
    /** Numeric value (sizes, counts, factors). */
    data class Num(
        val value: Double,
    ) : LayerValue

    /** String value (text, source ids, names). */
    data class Str(
        val value: String,
    ) : LayerValue

    /** Boolean flag. */
    data class Bool(
        val value: Boolean,
    ) : LayerValue

    /** Color value. */
    data class Col(
        val value: ArgbColor,
    ) : LayerValue

    /** 2D vector value. */
    data class Vec(
        val value: Vec2,
    ) : LayerValue

    /** Rectangle value. */
    data class RectVal(
        val value: Rect,
    ) : LayerValue

    /** List of numbers (chart data, dash patterns, gradient offsets). */
    data class NumList(
        val value: List<Double>,
    ) : LayerValue

    /** List of colors (gradient stops). */
    data class ColList(
        val value: List<ArgbColor>,
    ) : LayerValue

    /** List of strings (labels, tags). */
    data class StrList(
        val value: List<String>,
    ) : LayerValue

    /** Short type name for diagnostics/codec. */
    fun typeName(): String =
        when (this) {
            is Num -> "num"
            is Str -> "str"
            is Bool -> "bool"
            is Col -> "color"
            is Vec -> "vec"
            is RectVal -> "rect"
            is NumList -> "numList"
            is ColList -> "colorList"
            is StrList -> "strList"
        }
}

/** When a layer is visible on the timeline, in scene frames. */
data class LayerTiming(
    val startFrame: Int = 0,
    val endFrame: Int = Int.MAX_VALUE,
    val inPoint: Int = 0,
    val stretch: Double = 1.0,
) {
    init {
        require(endFrame >= startFrame) { "endFrame before startFrame" }
        require(stretch > 0.0) { "stretch must be positive" }
    }

    /** True when [frame] is inside [startFrame, endFrame). */
    fun isActiveAt(frame: Int): Boolean = frame in startFrame until endFrame

    /** Duration in frames, capped for open-ended layers. */
    fun durationFrames(sceneDuration: Int): Int = (minOf(endFrame, sceneDuration) - startFrame).coerceAtLeast(0)

    /** Layer-local frame for a scene frame (in-point + stretch applied). */
    fun localFrame(frame: Int): Double = inPoint + (frame - startFrame) / stretch

    /** Progress 0..1 through the layer's span within [sceneDuration]. */
    fun progressAt(
        frame: Int,
        sceneDuration: Int,
    ): Double {
        val duration = durationFrames(sceneDuration)
        if (duration <= 0) return 0.0
        return ((frame - startFrame).toDouble() / duration).coerceIn(0.0, 1.0)
    }

    /** Shifted copy. */
    fun shifted(frames: Int): LayerTiming =
        copy(startFrame = startFrame + frames, endFrame = if (endFrame == Int.MAX_VALUE) endFrame else endFrame + frames)
}

/** Mask shape attached to a layer. */
enum class MaskMode { Add, Subtract, Intersect, Difference }

/** A mask: path in layer-local space plus feather/invert/opacity. */
data class MaskSpec(
    val path: Path,
    val mode: MaskMode = MaskMode.Add,
    val feather: Double = 0.0,
    val inverted: Boolean = false,
    val opacity: Double = 1.0,
) {
    init {
        require(feather >= 0.0) { "mask feather must be >= 0" }
        require(opacity in 0.0..1.0) { "mask opacity out of range" }
    }
}

/** Track-matte source kind. */
enum class MatteType { Alpha, AlphaInverted, Luma, LumaInverted }

/** Track matte: another layer's alpha/luma modulates this layer. */
data class MatteSpec(
    val sourceLayerId: LayerId,
    val type: MatteType = MatteType.Alpha,
)

/** Effect kinds a layer can carry; parameters are numeric by name. */
enum class EffectKind {
    DropShadow,
    Blur,
    Sharpen,
    Glow,
    Outline,
    ColorAdjust,
    Saturation,
    BrightnessContrast,
    Vignette,
    Posterize,
    Pixelate,
    Noise,
    HueRotate,
}

/** One effect instance on a layer, applied in list order. */
data class EffectInstance(
    val id: String,
    val kind: EffectKind,
    val params: Map<String, Double> = emptyMap(),
    val enabled: Boolean = true,
) {
    /** Parameter or [default]. */
    fun param(
        name: String,
        default: Double,
    ): Double = params[name] ?: default

    companion object {
        /** Drop shadow effect (offsetX, offsetY, blur, alpha). */
        fun dropShadow(
            id: String,
            offsetY: Double = 6.0,
            blur: Double = 12.0,
            alpha: Double = 0.35,
        ) = EffectInstance(id, EffectKind.DropShadow, mapOf("offsetX" to 0.0, "offsetY" to offsetY, "blur" to blur, "alpha" to alpha))

        /** Blur effect (radius). */
        fun blur(
            id: String,
            radius: Double,
        ) = EffectInstance(id, EffectKind.Blur, mapOf("radius" to radius))

        /** Saturation effect (amount: 0 gray, 1 identity). */
        fun saturation(
            id: String,
            amount: Double,
        ) = EffectInstance(id, EffectKind.Saturation, mapOf("amount" to amount))

        /** Glow effect (radius, strength). */
        fun glow(
            id: String,
            radius: Double,
            strength: Double,
        ) = EffectInstance(id, EffectKind.Glow, mapOf("radius" to radius, "strength" to strength))
    }
}

/**
 * One layer. [kind] determines rendering and the property schema; [props]
 * holds kind-specific values; [children] is non-empty only for containers.
 * Local space: the layer's content is authored around its own origin and
 * [transform] maps local to parent space.
 */
data class Layer(
    val id: LayerId,
    val kind: LayerKind,
    val name: String,
    val transform: Transform = Transform.IDENTITY,
    val opacity: Double = 1.0,
    val blendMode: BlendMode = BlendMode.Normal,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val timing: LayerTiming = LayerTiming(),
    val props: Map<String, LayerValue> = emptyMap(),
    val children: List<Layer> = emptyList(),
    val effects: List<EffectInstance> = emptyList(),
    val masks: List<MaskSpec> = emptyList(),
    val matte: MatteSpec? = null,
    val tags: Set<String> = emptySet(),
) {
    init {
        require(opacity in 0.0..1.0) { "layer opacity out of range: $opacity" }
        require(name.isNotBlank()) { "layer name must not be blank" }
    }

    /** True when this layer can contain children per the taxonomy. */
    fun isContainer(): Boolean = LayerTaxonomy.isContainer(kind)

    /** Numeric prop or [default]. */
    fun propNum(
        name: String,
        default: Double,
    ): Double = (props[name] as? LayerValue.Num)?.value ?: default

    /** String prop or [default]. */
    fun propStr(
        name: String,
        default: String = "",
    ): String = (props[name] as? LayerValue.Str)?.value ?: default

    /** Boolean prop or [default]. */
    fun propBool(
        name: String,
        default: Boolean = false,
    ): Boolean = (props[name] as? LayerValue.Bool)?.value ?: default

    /** Color prop or [default]. */
    fun propColor(
        name: String,
        default: ArgbColor,
    ): ArgbColor = (props[name] as? LayerValue.Col)?.value ?: default

    /** Vec prop or [default]. */
    fun propVec(
        name: String,
        default: Vec2 = Vec2.ZERO,
    ): Vec2 = (props[name] as? LayerValue.Vec)?.value ?: default

    /** Rect prop or null. */
    fun propRect(name: String): Rect? = (props[name] as? LayerValue.RectVal)?.value

    /** Number-list prop or empty. */
    fun propNumList(name: String): List<Double> = (props[name] as? LayerValue.NumList)?.value ?: emptyList()

    /** Color-list prop or empty. */
    fun propColorList(name: String): List<ArgbColor> = (props[name] as? LayerValue.ColList)?.value ?: emptyList()

    /** String-list prop or empty. */
    fun propStrList(name: String): List<String> = (props[name] as? LayerValue.StrList)?.value ?: emptyList()

    /** Copy with one prop set. */
    fun withProp(
        name: String,
        value: LayerValue,
    ): Layer = copy(props = props + (name to value))

    /** Copy with props merged. */
    fun withProps(values: Map<String, LayerValue>): Layer = copy(props = props + values)

    /** Copy moved by ([dx], [dy]) in parent space. */
    fun movedBy(
        dx: Double,
        dy: Double,
    ): Layer = copy(transform = Transform.translate(dx, dy) * transform)

    /** Copy with opacity scaled. */
    fun withOpacityFactor(factor: Double): Layer = copy(opacity = (opacity * factor).coerceIn(0.0, 1.0))

    /** Enabled effects only, in order. */
    fun activeEffects(): List<EffectInstance> = effects.filter { it.enabled }

    /** True when visible and active at [frame]. */
    fun isRenderableAt(frame: Int): Boolean = visible && timing.isActiveAt(frame)
}

/** Timeline marker. */
data class SceneMarker(
    val frame: Int,
    val label: String,
    val color: ArgbColor = ArgbColor.GOLD,
)

/**
 * A scene: canvas, timing and the layer tree. [layers] are ordered
 * bottom-to-top (first = backmost), matching the canonical operation order.
 */
data class Scene(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val fps: Int = 30,
    val durationFrames: Int = 150,
    val background: ArgbColor = ArgbColor.TRANSPARENT,
    val layers: List<Layer> = emptyList(),
    val markers: List<SceneMarker> = emptyList(),
) {
    init {
        require(width > 0 && height > 0) { "scene size must be positive" }
        require(fps > 0) { "fps must be positive" }
        require(durationFrames > 0) { "duration must be positive" }
    }

    /** Canvas rect. */
    fun canvasRect(): Rect = Rect(0.0, 0.0, width.toDouble(), height.toDouble())

    /** Duration in seconds. */
    fun durationSeconds(): Double = durationFrames.toDouble() / fps

    /** Frame for a time in seconds, clamped to the scene. */
    fun frameAtSeconds(seconds: Double): Int = (seconds * fps).toInt().coerceIn(0, durationFrames - 1)

    /** Seconds for a frame. */
    fun secondsAtFrame(frame: Int): Double = frame.toDouble() / fps

    /** Aspect ratio width/height. */
    fun aspectRatio(): Double = width.toDouble() / height

    /** True for vertical (Reel) canvases. */
    fun isVertical(): Boolean = height > width

    companion object {
        /** 1080x1920 Reel scene. */
        fun reel(
            id: String,
            name: String,
            durationFrames: Int = 150,
            fps: Int = 30,
        ): Scene = Scene(id, name, 1080, 1920, fps, durationFrames)

        /** 1920x1080 landscape scene. */
        fun landscape(
            id: String,
            name: String,
            durationFrames: Int = 150,
            fps: Int = 30,
        ): Scene = Scene(id, name, 1920, 1080, fps, durationFrames)

        /** Square scene. */
        fun square(
            id: String,
            name: String,
            size: Int = 1080,
            durationFrames: Int = 150,
        ): Scene = Scene(id, name, size, size, 30, durationFrames)
    }
}
