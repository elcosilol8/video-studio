package com.rotalex.videostudio.core.engine.layers

import com.rotalex.videostudio.core.engine.raster.ArgbColor
import com.rotalex.videostudio.core.engine.raster.BackdropEffectKind
import com.rotalex.videostudio.core.engine.raster.BitmapFont
import com.rotalex.videostudio.core.engine.raster.BlendMode
import com.rotalex.videostudio.core.engine.raster.Brush
import com.rotalex.videostudio.core.engine.raster.DisplayList
import com.rotalex.videostudio.core.engine.raster.DisplayListBuilder
import com.rotalex.videostudio.core.engine.raster.DrawOp
import com.rotalex.videostudio.core.engine.raster.FontWeight
import com.rotalex.videostudio.core.engine.raster.Paint
import com.rotalex.videostudio.core.engine.raster.PaintStyle
import com.rotalex.videostudio.core.engine.raster.Path
import com.rotalex.videostudio.core.engine.raster.PathBuilder
import com.rotalex.videostudio.core.engine.raster.PixelBuffer
import com.rotalex.videostudio.core.engine.raster.Rect
import com.rotalex.videostudio.core.engine.raster.Shadow
import com.rotalex.videostudio.core.engine.raster.StrokeCap
import com.rotalex.videostudio.core.engine.raster.StrokeStyle
import com.rotalex.videostudio.core.engine.raster.TextAlign
import com.rotalex.videostudio.core.engine.raster.TextLayout
import com.rotalex.videostudio.core.engine.raster.TextStyle
import com.rotalex.videostudio.core.engine.raster.Transform
import com.rotalex.videostudio.core.engine.raster.Vec2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Resolves image/video source ids to pixels; null renders a placeholder. */
fun interface ImageResolver {
    /** Pixels for [sourceId], or null when unavailable. */
    fun resolve(sourceId: String): PixelBuffer?
}

/** Composition switches. */
data class ComposeOptions(
    val includeGuides: Boolean = false,
    val showMaskLayers: Boolean = false,
    val placeholderImages: Boolean = true,
)

/**
 * Scene composition (numbers 56/82): lowers a layer tree at a frame into a
 * typed [DisplayList] in canonical order (bottom-to-top; per layer:
 * transform, mask clip, content, children). Layer effects other than drop
 * shadow and track mattes need offscreen passes; [LayerCompositor] handles
 * those by composing subtrees separately. Adjustment layers lower to
 * backdrop-effect ops.
 */
object SceneComposer {
    /** Composes the whole scene at [frame]. */
    fun compose(
        scene: Scene,
        frame: Int,
        resolver: ImageResolver = ImageResolver { null },
        options: ComposeOptions = ComposeOptions(),
    ): DisplayList {
        val builder = DisplayListBuilder()
        if (!scene.background.isTransparent()) {
            builder.drawColor(scene.background)
        }
        for (layer in scene.layers) {
            composeLayer(builder, layer, frame, resolver, options)
        }
        return builder.build()
    }

    /** Composes one layer subtree (used by the compositor for offscreen passes). */
    fun composeSubtree(
        layer: Layer,
        frame: Int,
        resolver: ImageResolver = ImageResolver { null },
        options: ComposeOptions = ComposeOptions(),
    ): DisplayList {
        val builder = DisplayListBuilder()
        composeLayer(builder, layer, frame, resolver, options)
        return builder.build()
    }

    private fun composeLayer(
        builder: DisplayListBuilder,
        layer: Layer,
        frame: Int,
        resolver: ImageResolver,
        options: ComposeOptions,
    ) {
        if (!layer.isRenderableAt(frame)) return
        if (layer.kind == LayerKind.Guide && !options.includeGuides) return
        if (layer.kind == LayerKind.MaskLayer && !options.showMaskLayers) return
        if (layer.kind == LayerKind.Spacer || layer.kind == LayerKind.Camera) return
        val needsAlphaLayer = layer.opacity < 1.0 || layer.blendMode != BlendMode.Normal
        builder.withSave {
            concat(layer.transform)
            for (mask in layer.masks) {
                // Mask modes beyond Add are approximated by clip intersection
                // here; exact mask algebra runs in LayerCompositor.
                if (mask.mode == MaskMode.Add || mask.mode == MaskMode.Intersect) {
                    clipPath(mask.path)
                }
            }
            if (needsAlphaLayer) {
                alphaLayer(layer.opacity, layer.blendMode) {
                    composeContent(this, layer, frame, resolver, options)
                }
            } else {
                composeContent(this, layer, frame, resolver, options)
            }
        }
    }

    private fun composeContent(
        builder: DisplayListBuilder,
        layer: Layer,
        frame: Int,
        resolver: ImageResolver,
        options: ComposeOptions,
    ) {
        when (layer.kind) {
            LayerKind.Group, LayerKind.NullObject, LayerKind.Precomp -> {
                for (child in layer.children) composeLayer(builder, child, frame, resolver, options)
            }
            LayerKind.Card -> {
                val rect = Rect(0.0, 0.0, layer.propNum("width", 320.0), layer.propNum("height", 200.0))
                val radius = layer.propNum("cornerRadius", 16.0)
                builder.fillRRect(
                    rect,
                    radius,
                    Paint.fill(layer.propColor("fill", ArgbColor.rgb(24, 34, 64))),
                    shadow = dropShadowOf(layer),
                )
                val strokeWidth = layer.propNum("strokeWidth", 0.0)
                if (strokeWidth > 0.0) {
                    builder.strokeRRect(
                        rect,
                        radius,
                        Paint.stroke(layer.propColor("strokeColor", ArgbColor.WHITE), strokeWidth),
                    )
                }
                val padding = layer.propNum("padding", 20.0)
                builder.withSave {
                    translate(padding, padding)
                    for (child in layer.children) composeLayer(this, child, frame, resolver, options)
                }
            }
            LayerKind.LowerThird -> {
                val rect = Rect(0.0, 0.0, layer.propNum("width", 760.0), layer.propNum("height", 140.0))
                builder.fillRRect(
                    rect,
                    layer.propNum("cornerRadius", 12.0),
                    Paint.fill(layer.propColor("fill", ArgbColor.rgba(10, 17, 40, 221))),
                    shadow = dropShadowOf(layer),
                )
                builder.fillRect(
                    Rect(0.0, 0.0, 10.0, rect.height),
                    Paint.fill(layer.propColor("accent", ArgbColor.rgb(255, 195, 0))),
                )
                for (child in layer.children) composeLayer(builder, child, frame, resolver, options)
            }
            LayerKind.Text -> composeText(builder, layer)
            LayerKind.Caption -> {
                val width = layer.propNum("width", 900.0)
                val fontSize = layer.propNum("fontSize", 36.0)
                val padding = layer.propNum("padding", 16.0)
                val style = TextStyle(fontSize = fontSize, align = TextAlign.Center)
                val layout =
                    TextLayout.layout(
                        layer.propStr("text"),
                        style,
                        width - padding * 2,
                    )
                val height = layout.height + padding * 2
                builder.fillRRect(
                    Rect(0.0, 0.0, width, height),
                    14.0,
                    Paint.fill(layer.propColor("background", ArgbColor.rgba(0, 0, 0, 170))),
                )
                builder.text(
                    layout.lines.joinToString("\n") { it.text },
                    Vec2(width / 2.0, padding + fontSize),
                    style,
                    Paint.fill(layer.propColor("color", ArgbColor.WHITE)),
                )
            }
            LayerKind.Badge -> {
                val fontSize = layer.propNum("fontSize", 28.0)
                val padding = layer.propNum("padding", 18.0)
                val style = TextStyle(fontSize = fontSize, weight = FontWeight.Bold)
                val textWidth = BitmapFont.measureLine(layer.propStr("text"), style)
                val width = textWidth + padding * 2
                val height = fontSize + padding
                builder.fillRRect(
                    Rect(0.0, 0.0, width, height),
                    height / 2.0,
                    Paint.fill(layer.propColor("background", ArgbColor.rgb(255, 195, 0))),
                )
                builder.text(
                    layer.propStr("text"),
                    Vec2(padding, padding / 2.0 + fontSize * 0.92),
                    style,
                    Paint.fill(layer.propColor("color", ArgbColor.rgb(10, 17, 40))),
                )
            }
            LayerKind.Image, LayerKind.Video -> composeImage(builder, layer, resolver, options)
            LayerKind.Shape -> composeShape(builder, layer)
            LayerKind.Solid ->
                builder.fillRect(
                    Rect(0.0, 0.0, layer.propNum("width", 1080.0), layer.propNum("height", 1920.0)),
                    Paint.fill(layer.propColor("color", ArgbColor.BLACK)),
                )
            LayerKind.Gradient -> {
                val rect = Rect(0.0, 0.0, layer.propNum("width", 1080.0), layer.propNum("height", 1920.0))
                val colors =
                    layer
                        .propColorList("colors")
                        .ifEmpty { listOf(ArgbColor.BLACK, ArgbColor.WHITE) }
                val brush =
                    when (layer.propStr("gradientKind", "linear")) {
                        "radial" -> Brush.radialIn(rect, colors)
                        "sweep" ->
                            Brush.SweepGradient(
                                rect.center(),
                                0.0,
                                com.rotalex.videostudio.core.engine.raster
                                    .evenStops(colors),
                            )
                        else -> {
                            val angle = Math.toRadians(layer.propNum("angle", 90.0))
                            val center = rect.center()
                            val extent = max(rect.width, rect.height) / 2.0
                            Brush.LinearGradient(
                                center - Vec2(cos(angle), sin(angle)) * extent,
                                center + Vec2(cos(angle), sin(angle)) * extent,
                                com.rotalex.videostudio.core.engine.raster
                                    .evenStops(colors),
                            )
                        }
                    }
                builder.fillRect(rect, Paint.fill(brush))
            }
            LayerKind.Pattern -> composePattern(builder, layer)
            LayerKind.Particle -> composeParticles(builder, layer, frame)
            LayerKind.Shader -> composeShader(builder, layer, frame)
            LayerKind.Chart -> composeChart(builder, layer)
            LayerKind.Icon -> composeIcon(builder, layer)
            LayerKind.Divider -> {
                val length = layer.propNum("length", 400.0)
                val thickness = layer.propNum("thickness", 2.0)
                val rect =
                    if (layer.propBool("vertical")) {
                        Rect(0.0, 0.0, thickness, length)
                    } else {
                        Rect(0.0, 0.0, length, thickness)
                    }
                builder.fillRect(rect, Paint.fill(layer.propColor("color", ArgbColor.GRAY)))
            }
            LayerKind.ProgressBar -> {
                val width = layer.propNum("width", 600.0)
                val height = layer.propNum("height", 16.0)
                val radius = layer.propNum("cornerRadius", 8.0)
                builder.fillRRect(
                    Rect(0.0, 0.0, width, height),
                    radius,
                    Paint.fill(layer.propColor("trackColor", ArgbColor.rgb(51, 51, 51))),
                )
                val fraction = layer.propNum("fraction", 0.5).coerceIn(0.0, 1.0)
                if (fraction > 0.0) {
                    builder.fillRRect(
                        Rect(0.0, 0.0, width * fraction, height),
                        radius,
                        Paint.fill(layer.propColor("fillColor", ArgbColor.rgb(255, 195, 0))),
                    )
                }
            }
            LayerKind.Adjustment -> {
                for (effect in layer.activeEffects()) {
                    val op = backdropOpFor(effect) ?: continue
                    builder.op(op)
                }
            }
            LayerKind.MaskLayer ->
                builder.fillRRect(
                    Rect(0.0, 0.0, layer.propNum("width", 400.0), layer.propNum("height", 400.0)),
                    layer.propNum("cornerRadius", 0.0),
                    Paint.fill(ArgbColor.rgba(255, 0, 255, 120)),
                )
            LayerKind.Light -> {
                val radius = layer.propNum("radius", 400.0)
                val color =
                    layer
                        .propColor("color", ArgbColor.rgb(255, 233, 168))
                        .withAlphaFactor(layer.propNum("intensity", 0.6))
                builder.fillCircle(
                    Vec2.ZERO,
                    radius,
                    Paint(
                        Brush.RadialGradient(
                            Vec2.ZERO,
                            radius,
                            listOf(
                                com.rotalex.videostudio.core.engine.raster
                                    .GradientStop(0.0, color),
                                com.rotalex.videostudio.core.engine.raster.GradientStop(
                                    1.0,
                                    color.withAlpha(0),
                                ),
                            ),
                        ),
                        blendMode = BlendMode.Screen,
                    ),
                )
            }
            LayerKind.AudioVisualizer -> composeVisualizer(builder, layer, frame)
            LayerKind.Guide ->
                builder.strokeRRect(
                    Rect(0.0, 0.0, layer.propNum("width", 1080.0), layer.propNum("height", 1920.0)),
                    0.0,
                    Paint.stroke(ArgbColor.MAGENTA, 2.0),
                )
            LayerKind.Camera, LayerKind.Spacer -> Unit
        }
    }

    private fun dropShadowOf(layer: Layer): Shadow? {
        val effect =
            layer.activeEffects().firstOrNull { it.kind == EffectKind.DropShadow }
                ?: return null
        return Shadow(
            offset = Vec2(effect.param("offsetX", 0.0), effect.param("offsetY", 6.0)),
            blurRadius = effect.param("blur", 12.0),
            color = ArgbColor.BLACK.withAlphaFactor(effect.param("alpha", 0.35)),
        )
    }

    /** Maps an adjustment effect to a backdrop op, null when unsupported there. */
    fun backdropOpFor(effect: EffectInstance): DrawOp.ApplyBackdropEffect? =
        when (effect.kind) {
            EffectKind.Blur ->
                DrawOp.ApplyBackdropEffect(
                    BackdropEffectKind.Blur,
                    effect.param("radius", 8.0),
                )
            EffectKind.Sharpen ->
                DrawOp.ApplyBackdropEffect(
                    BackdropEffectKind.Sharpen,
                    effect.param("amount", 1.0),
                )
            EffectKind.Saturation ->
                DrawOp.ApplyBackdropEffect(
                    BackdropEffectKind.Saturation,
                    effect.param("amount", 1.0),
                )
            EffectKind.BrightnessContrast ->
                DrawOp.ApplyBackdropEffect(
                    BackdropEffectKind.BrightnessContrast,
                    effect.param("brightness", 0.0),
                )
            EffectKind.Vignette ->
                DrawOp.ApplyBackdropEffect(
                    BackdropEffectKind.Vignette,
                    effect.param("strength", 0.5),
                )
            else -> null
        }

    private fun composeText(
        builder: DisplayListBuilder,
        layer: Layer,
    ) {
        val maxWidth = layer.propNum("maxWidth", 0.0).takeIf { it > 0.0 }
        val maxLines = layer.propNum("maxLines", 0.0).toInt().takeIf { it > 0 } ?: Int.MAX_VALUE
        val align =
            when (layer.propStr("align", "left")) {
                "center" -> TextAlign.Center
                "right" -> TextAlign.Right
                "justify" -> TextAlign.Justify
                else -> TextAlign.Left
            }
        val weight =
            when (layer.propStr("weight", "regular")) {
                "light" -> FontWeight.Light
                "medium" -> FontWeight.Medium
                "bold" -> FontWeight.Bold
                "black" -> FontWeight.Black
                else -> FontWeight.Regular
            }
        val style =
            TextStyle(
                fontSize = layer.propNum("fontSize", 32.0),
                fontFamily = layer.propStr("fontFamily", "sans-serif"),
                weight = weight,
                align = align,
            )
        val originX =
            when (align) {
                TextAlign.Center -> (maxWidth ?: 0.0) / 2.0
                TextAlign.Right -> maxWidth ?: 0.0
                else -> 0.0
            }
        builder.op(
            DrawOp.DrawText(
                text = layer.propStr("text"),
                origin = Vec2(originX, 0.0),
                style = style,
                paint = Paint.fill(layer.propColor("color", ArgbColor.WHITE)),
                maxWidth = maxWidth,
                maxLines = maxLines,
            ),
        )
    }

    private fun composeImage(
        builder: DisplayListBuilder,
        layer: Layer,
        resolver: ImageResolver,
        options: ComposeOptions,
    ) {
        val width = layer.propNum("width", 320.0)
        val height = layer.propNum("height", 240.0)
        val dest = Rect(0.0, 0.0, width, height)
        val radius = layer.propNum("cornerRadius", 0.0)
        val image = resolver.resolve(layer.propStr("sourceId"))
        builder.withSave {
            if (radius > 0.0) clipPath(Path.roundedRect(dest, radius, radius))
            if (image != null) {
                val fit = layer.propStr("fit", "cover")
                val (drawDest, srcRect) = fitRects(image, dest, fit)
                op(
                    DrawOp.DrawImage(
                        image,
                        drawDest,
                        srcRect,
                        shadow = dropShadowOf(layer),
                    ),
                )
            } else if (options.placeholderImages) {
                val placeholder =
                    PixelBuffer.checkerboard(
                        64,
                        64,
                        8,
                        ArgbColor.rgb(40, 48, 72),
                        ArgbColor.rgb(24, 34, 64),
                    )
                op(DrawOp.DrawImage(placeholder, dest))
                strokeRRect(dest, radius, Paint.stroke(ArgbColor.rgb(76, 201, 240), 2.0))
                text(
                    layer.propStr("sourceId").ifEmpty { layer.kind.name },
                    Vec2(12.0, 30.0),
                    TextStyle(fontSize = 20.0),
                    Paint.fill(ArgbColor.WHITE),
                )
            }
            if (layer.kind == LayerKind.Video) {
                val center = dest.center()
                val size = min(width, height) * 0.18
                fillPath(
                    Path.polygon(
                        listOf(
                            center + Vec2(-size * 0.6, -size),
                            center + Vec2(-size * 0.6, size),
                            center + Vec2(size, 0.0),
                        ),
                    ),
                    Paint.fill(ArgbColor.rgba(255, 255, 255, 220)),
                )
            }
        }
    }

    /** Dest/src rects for cover/contain/fill fitting. */
    fun fitRects(
        image: PixelBuffer,
        dest: Rect,
        fit: String,
    ): Pair<Rect, Rect?> {
        val imageSize =
            com.rotalex.videostudio.core.engine.raster.Size2(
                image.width.toDouble(),
                image.height.toDouble(),
            )
        return when (fit) {
            "contain" -> {
                val fitted = imageSize.fittedInto(dest.size())
                Rect.centered(dest.center(), fitted) to null
            }
            "fill" -> dest to null
            else -> { // cover: crop source
                val scale = max(dest.width / image.width, dest.height / image.height)
                val srcW = dest.width / scale
                val srcH = dest.height / scale
                val srcX = (image.width - srcW) / 2.0
                val srcY = (image.height - srcH) / 2.0
                dest to Rect(srcX, srcY, srcX + srcW, srcY + srcH)
            }
        }
    }

    private fun composeShape(
        builder: DisplayListBuilder,
        layer: Layer,
    ) {
        val width = layer.propNum("width", 200.0)
        val height = layer.propNum("height", 200.0)
        val rect = Rect(0.0, 0.0, width, height)
        val sides = layer.propNum("sides", 5.0).toInt().coerceAtLeast(3)
        val path =
            when (layer.propStr("shape", "rect")) {
                "ellipse", "circle" -> Path.ellipse(rect.center(), width / 2.0, height / 2.0)
                "polygon" -> Path.regularPolygon(rect.center(), min(width, height) / 2.0, sides)
                "star" ->
                    Path.star(
                        rect.center(),
                        min(width, height) / 2.0,
                        min(width, height) / 4.0,
                        sides,
                    )
                "triangle" -> Path.regularPolygon(rect.center(), min(width, height) / 2.0, 3)
                "line" -> Path.line(Vec2(0.0, height / 2.0), Vec2(width, height / 2.0))
                "rounded" -> Path.roundedRect(rect, layer.propNum("cornerRadius", 16.0), layer.propNum("cornerRadius", 16.0))
                else -> Path.rect(rect)
            }
        val fill = layer.propColor("fill", ArgbColor.WHITE)
        if (!fill.isTransparent() && layer.propStr("shape", "rect") != "line") {
            builder.fillPath(path, Paint.fill(fill), shadow = dropShadowOf(layer))
        }
        val strokeWidth = layer.propNum("strokeWidth", 0.0)
        if (strokeWidth > 0.0) {
            builder.strokePath(
                path,
                Paint.stroke(layer.propColor("strokeColor", ArgbColor.BLACK), strokeWidth),
            )
        }
    }

    private fun composePattern(
        builder: DisplayListBuilder,
        layer: Layer,
    ) {
        val width = layer.propNum("width", 1080.0)
        val height = layer.propNum("height", 1920.0)
        val cell = max(4.0, layer.propNum("cellSize", 48.0))
        val colorA = layer.propColor("colorA", ArgbColor.rgb(10, 17, 40))
        val colorB = layer.propColor("colorB", ArgbColor.rgb(76, 201, 240))
        builder.fillRect(Rect(0.0, 0.0, width, height), Paint.fill(colorA))
        val maxMarks = 4000
        var marks = 0
        when (layer.propStr("pattern", "dots")) {
            "grid" -> {
                var x = 0.0
                while (x <= width && marks < maxMarks) {
                    builder.line(Vec2(x, 0.0), Vec2(x, height), Paint.stroke(colorB, 1.5))
                    x += cell
                    marks++
                }
                var y = 0.0
                while (y <= height && marks < maxMarks) {
                    builder.line(Vec2(0.0, y), Vec2(width, y), Paint.stroke(colorB, 1.5))
                    y += cell
                    marks++
                }
            }
            "checker" -> {
                var row = 0
                var y = 0.0
                while (y < height && marks < maxMarks) {
                    var col = 0
                    var x = 0.0
                    while (x < width && marks < maxMarks) {
                        if ((row + col) % 2 == 0) {
                            builder.fillRect(Rect(x, y, x + cell, y + cell), Paint.fill(colorB))
                            marks++
                        }
                        x += cell
                        col++
                    }
                    y += cell
                    row++
                }
            }
            "diagonal" -> {
                var offset = -height
                while (offset < width && marks < maxMarks) {
                    builder.line(
                        Vec2(offset, height),
                        Vec2(offset + height, 0.0),
                        Paint.stroke(colorB, 2.0),
                    )
                    offset += cell
                    marks++
                }
            }
            else -> { // dots
                var y = cell / 2.0
                while (y < height && marks < maxMarks) {
                    var x = cell / 2.0
                    while (x < width && marks < maxMarks) {
                        builder.fillCircle(Vec2(x, y), cell * 0.12, Paint.fill(colorB))
                        x += cell
                        marks++
                    }
                    y += cell
                }
            }
        }
    }

    /** Deterministic xorshift RNG for particles/visualizer/shader placeholders. */
    class SeededRandom(
        seed: Long,
    ) {
        private var state: Long = if (seed == 0L) 0x2545F4914F6CDD1DL else seed

        /** Next double in 0..1. */
        fun nextDouble(): Double {
            state = state xor (state shl 13)
            state = state xor (state ushr 7)
            state = state xor (state shl 17)
            return ((state ushr 11) and 0x1FFFFFFFFFFFFFL).toDouble() / 0x20000000000000L.toDouble()
        }

        /** Next double in [from, to). */
        fun nextRange(
            from: Double,
            to: Double,
        ): Double = from + nextDouble() * (to - from)
    }

    private fun composeParticles(
        builder: DisplayListBuilder,
        layer: Layer,
        frame: Int,
    ) {
        val count = layer.propNum("count", 60.0).toInt().coerceIn(0, 2000)
        val width = layer.propNum("width", 1080.0)
        val height = layer.propNum("height", 1920.0)
        val size = layer.propNum("size", 6.0)
        val speed = layer.propNum("speed", 1.0)
        val color = layer.propColor("color", ArgbColor.WHITE)
        val random = SeededRandom(layer.propNum("seed", 42.0).toLong())
        repeat(count) {
            val baseX = random.nextDouble() * width
            val baseY = random.nextDouble() * height
            val radius = size * random.nextRange(0.4, 1.4)
            val alpha = random.nextRange(0.25, 1.0)
            val drift = (frame * speed * (0.3 + radius / max(1.0, size))) % max(1.0, height)
            val y = (baseY - drift + height) % height
            val x = baseX + sin((frame + baseY) * 0.02) * 8.0
            builder.fillCircle(
                Vec2(x, y),
                radius,
                Paint.fill(color.withAlphaFactor(alpha)),
            )
        }
    }

    private fun composeShader(
        builder: DisplayListBuilder,
        layer: Layer,
        frame: Int,
    ) {
        val width = layer.propNum("width", 1080.0)
        val height = layer.propNum("height", 1920.0)
        val rect = Rect(0.0, 0.0, width, height)
        val navy = ArgbColor.rgb(10, 17, 40)
        val cyan = ArgbColor.rgb(76, 201, 240)
        val amber = ArgbColor.rgb(255, 195, 0)
        builder.fillRect(rect, Paint.fill(Brush.diagonal(rect, listOf(navy, ArgbColor.rgb(24, 34, 64)))))
        when (layer.propStr("program")) {
            "waves" -> {
                for (band in 0 until 5) {
                    val path = PathBuilder()
                    val baseY = height * (0.25 + band * 0.13)
                    path.moveTo(0.0, baseY)
                    var x = 0.0
                    while (x <= width) {
                        val y = baseY + sin(x * 0.01 + frame * 0.08 + band) * 36.0
                        path.lineTo(x, y)
                        x += 24.0
                    }
                    builder.strokePath(
                        path.build(),
                        Paint(
                            Brush.Solid(if (band % 2 == 0) cyan else amber),
                            PaintStyle.Stroke,
                            StrokeStyle(3.0, StrokeCap.Round),
                        ),
                    )
                }
            }
            "rings" -> {
                val center = rect.center()
                for (i in 1..6) {
                    val radius =
                        min(width, height) * 0.08 * i +
                            sin(frame * 0.05 + i) * 6.0
                    builder.op(
                        DrawOp.StrokeCircle(
                            center,
                            radius,
                            Paint.stroke(cyan.withAlphaFactor(1.0 - i * 0.12), 3.0),
                        ),
                    )
                }
            }
            else -> {
                val random = SeededRandom(layer.propNum("seed", 0.0).toLong() + 7)
                repeat(24) {
                    builder.fillCircle(
                        Vec2(random.nextDouble() * width, random.nextDouble() * height),
                        random.nextRange(20.0, 120.0),
                        Paint.fill(cyan.withAlphaFactor(0.10)),
                    )
                }
            }
        }
    }

    private fun composeChart(
        builder: DisplayListBuilder,
        layer: Layer,
    ) {
        val values = layer.propNumList("values")
        val labels = layer.propStrList("labels")
        val width = layer.propNum("width", 800.0)
        val height = layer.propNum("height", 480.0)
        val color = layer.propColor("color", ArgbColor.rgb(76, 201, 240))
        if (values.isEmpty()) return
        val maxValue = max(1.0, values.maxOf { abs(it) })
        val baseline = height - 44.0
        val chartHeight = baseline - 30.0
        builder.line(Vec2(0.0, baseline), Vec2(width, baseline), Paint.stroke(ArgbColor.GRAY, 2.0))
        if (layer.propStr("chartKind", "bar") == "line") {
            val points =
                values.mapIndexed { index, value ->
                    val x = if (values.size == 1) width / 2.0 else width * index / (values.size - 1)
                    Vec2(x, baseline - (value / maxValue) * chartHeight)
                }
            builder.op(DrawOp.DrawPolyline(points, Paint.stroke(color, 4.0)))
            for (point in points) {
                builder.fillCircle(point, 7.0, Paint.fill(color))
            }
        } else {
            val slot = width / values.size
            val barWidth = slot * 0.62
            values.forEachIndexed { index, value ->
                val barHeight = (value / maxValue) * chartHeight
                val x = index * slot + (slot - barWidth) / 2.0
                builder.fillRRect(
                    Rect(x, baseline - barHeight, x + barWidth, baseline),
                    8.0,
                    Paint.fill(color),
                )
                if (layer.propBool("showValues", true)) {
                    builder.text(
                        formatValue(value),
                        Vec2(x + barWidth / 2.0, baseline - barHeight - 12.0),
                        TextStyle(fontSize = 28.0, align = TextAlign.Center, weight = FontWeight.Bold),
                        Paint.fill(ArgbColor.WHITE),
                    )
                }
                val label = labels.getOrNull(index)
                if (label != null) {
                    builder.text(
                        label,
                        Vec2(x + barWidth / 2.0, baseline + 36.0),
                        TextStyle(fontSize = 26.0, align = TextAlign.Center),
                        Paint.fill(ArgbColor.LIGHT_GRAY),
                    )
                }
            }
        }
    }

    private fun formatValue(value: Double): String =
        if (value == value.toLong().toDouble()) {
            value.toLong().toString()
        } else {
            (kotlin.math.round(value * 10.0) / 10.0).toString()
        }

    private fun composeIcon(
        builder: DisplayListBuilder,
        layer: Layer,
    ) {
        val size = layer.propNum("size", 64.0)
        val color = layer.propColor("color", ArgbColor.WHITE)
        val center = Vec2(size / 2.0, size / 2.0)
        val paint = Paint.fill(color)
        when (layer.propStr("icon", "star")) {
            "check" ->
                builder.strokePath(
                    PathBuilder()
                        .moveTo(size * 0.18, size * 0.55)
                        .lineTo(size * 0.42, size * 0.78)
                        .lineTo(size * 0.85, size * 0.25)
                        .build(),
                    Paint(color.let { Brush.Solid(it) }, PaintStyle.Stroke, StrokeStyle(size * 0.12, StrokeCap.Round)),
                )
            "play" ->
                builder.fillPath(
                    Path.polygon(
                        listOf(
                            Vec2(size * 0.3, size * 0.2),
                            Vec2(size * 0.3, size * 0.8),
                            Vec2(size * 0.82, size * 0.5),
                        ),
                    ),
                    paint,
                )
            "pause" -> {
                builder.fillRect(Rect(size * 0.25, size * 0.2, size * 0.42, size * 0.8), paint)
                builder.fillRect(Rect(size * 0.58, size * 0.2, size * 0.75, size * 0.8), paint)
            }
            "plus" -> {
                builder.fillRect(Rect(size * 0.42, size * 0.15, size * 0.58, size * 0.85), paint)
                builder.fillRect(Rect(size * 0.15, size * 0.42, size * 0.85, size * 0.58), paint)
            }
            "x", "close" -> {
                val stroke = Paint(Brush.Solid(color), PaintStyle.Stroke, StrokeStyle(size * 0.12, StrokeCap.Round))
                builder.line(Vec2(size * 0.2, size * 0.2), Vec2(size * 0.8, size * 0.8), stroke)
                builder.line(Vec2(size * 0.8, size * 0.2), Vec2(size * 0.2, size * 0.8), stroke)
            }
            "arrow-right" -> {
                val stroke = Paint(Brush.Solid(color), PaintStyle.Stroke, StrokeStyle(size * 0.12, StrokeCap.Round))
                builder.line(Vec2(size * 0.15, size * 0.5), Vec2(size * 0.85, size * 0.5), stroke)
                builder.line(Vec2(size * 0.55, size * 0.2), Vec2(size * 0.85, size * 0.5), stroke)
                builder.line(Vec2(size * 0.55, size * 0.8), Vec2(size * 0.85, size * 0.5), stroke)
            }
            "heart" -> {
                val path = PathBuilder()
                path.moveTo(center.x, size * 0.85)
                path.cubicTo(size * 0.05, size * 0.55, size * 0.12, size * 0.12, size * 0.36, size * 0.16)
                path.cubicTo(size * 0.46, size * 0.18, center.x, size * 0.28, center.x, size * 0.36)
                path.cubicTo(center.x, size * 0.28, size * 0.54, size * 0.18, size * 0.64, size * 0.16)
                path.cubicTo(size * 0.88, size * 0.12, size * 0.95, size * 0.55, center.x, size * 0.85)
                path.close()
                builder.fillPath(path.build(), paint)
            }
            "circle" -> builder.fillCircle(center, size / 2.0, paint)
            else -> builder.fillPath(Path.star(center, size / 2.0, size / 4.0, 5), paint)
        }
    }

    private fun composeVisualizer(
        builder: DisplayListBuilder,
        layer: Layer,
        frame: Int,
    ) {
        val width = layer.propNum("width", 900.0)
        val height = layer.propNum("height", 240.0)
        val bars = layer.propNum("bars", 32.0).toInt().coerceIn(1, 256)
        val color = layer.propColor("color", ArgbColor.rgb(76, 201, 240))
        val seed = StableHash.ofString(layer.propStr("sourceId"))
        val slot = width / bars
        for (i in 0 until bars) {
            val random = SeededRandom(seed + frame * 131L + i * 17L)
            val fraction = 0.15 + random.nextDouble() * 0.85
            val barHeight = height * fraction
            builder.fillRRect(
                Rect(i * slot + slot * 0.15, height - barHeight, (i + 1) * slot - slot * 0.15, height),
                slot * 0.2,
                Paint.fill(color),
            )
        }
    }

    /** Local-space bounds of a layer's own content (children included for containers). */
    fun localBounds(layer: Layer): Rect {
        fun sized(
            widthKey: String,
            heightKey: String,
            defaultW: Double,
            defaultH: Double,
        ): Rect = Rect(0.0, 0.0, layer.propNum(widthKey, defaultW), layer.propNum(heightKey, defaultH))
        return when (layer.kind) {
            LayerKind.Group, LayerKind.NullObject, LayerKind.Precomp -> {
                var result = Rect.EMPTY
                var any = false
                for (child in layer.children) {
                    val childBounds = child.transform.mapRect(localBounds(child))
                    if (!childBounds.isEmpty()) {
                        result = if (any) result.union(childBounds) else childBounds
                        any = true
                    }
                }
                result
            }
            LayerKind.Card, LayerKind.LowerThird -> sized("width", "height", 320.0, 200.0)
            LayerKind.Text -> {
                val style = TextStyle(fontSize = layer.propNum("fontSize", 32.0))
                val maxWidth = layer.propNum("maxWidth", 0.0).takeIf { it > 0.0 }
                val layout = TextLayout.layout(layer.propStr("text"), style, maxWidth)
                Rect(0.0, -style.fontSize, maxWidth ?: layout.width, layout.height - style.fontSize)
            }
            LayerKind.Caption -> {
                val width = layer.propNum("width", 900.0)
                val fontSize = layer.propNum("fontSize", 36.0)
                val padding = layer.propNum("padding", 16.0)
                val layout =
                    TextLayout.layout(
                        layer.propStr("text"),
                        TextStyle(fontSize = fontSize),
                        width - padding * 2,
                    )
                Rect(0.0, 0.0, width, layout.height + padding * 2)
            }
            LayerKind.Badge -> {
                val fontSize = layer.propNum("fontSize", 28.0)
                val padding = layer.propNum("padding", 18.0)
                val width =
                    BitmapFont.measureLine(
                        layer.propStr("text"),
                        TextStyle(fontSize = fontSize, weight = FontWeight.Bold),
                    ) + padding * 2
                Rect(0.0, 0.0, width, fontSize + padding)
            }
            LayerKind.Image -> sized("width", "height", 320.0, 240.0)
            LayerKind.Video, LayerKind.Solid, LayerKind.Gradient, LayerKind.Pattern,
            LayerKind.Particle, LayerKind.Shader, LayerKind.Guide,
            -> sized("width", "height", 1080.0, 1920.0)
            LayerKind.Shape -> sized("width", "height", 200.0, 200.0)
            LayerKind.Chart, LayerKind.AudioVisualizer -> sized("width", "height", 800.0, 480.0)
            LayerKind.Icon -> {
                val size = layer.propNum("size", 64.0)
                Rect(0.0, 0.0, size, size)
            }
            LayerKind.Divider -> {
                val length = layer.propNum("length", 400.0)
                val thickness = layer.propNum("thickness", 2.0)
                if (layer.propBool("vertical")) {
                    Rect(0.0, 0.0, thickness, length)
                } else {
                    Rect(0.0, 0.0, length, thickness)
                }
            }
            LayerKind.ProgressBar -> sized("width", "height", 600.0, 16.0)
            LayerKind.MaskLayer -> sized("width", "height", 400.0, 400.0)
            LayerKind.Light -> {
                val radius = layer.propNum("radius", 400.0)
                Rect(-radius, -radius, radius, radius)
            }
            LayerKind.Spacer -> sized("width", "height", 0.0, 24.0)
            LayerKind.Adjustment, LayerKind.Camera -> Rect.EMPTY
        }
    }

    /** World transform of a layer (ancestors composed), null when missing. */
    fun worldTransform(
        scene: Scene,
        id: LayerId,
    ): Transform? {
        val path = SceneGraph.pathTo(scene, id)
        if (path.isEmpty()) return null
        var result = Transform.IDENTITY
        for (ancestorId in path) {
            val layer = SceneGraph.find(scene, ancestorId) ?: return null
            result *= layer.transform
            if (layer.kind == LayerKind.Card && ancestorId != id) {
                val padding = layer.propNum("padding", 20.0)
                result *= Transform.translate(padding, padding)
            }
        }
        return result
    }

    /** Scene-space bounds of a layer at [frame], null when missing/inactive. */
    fun layerBounds(
        scene: Scene,
        id: LayerId,
        frame: Int,
    ): Rect? {
        val layer = SceneGraph.find(scene, id) ?: return null
        if (!layer.isRenderableAt(frame)) return null
        val transform = worldTransform(scene, id) ?: return null
        val local = localBounds(layer)
        if (local.isEmpty()) return null
        var bounds = transform.mapRect(local)
        val shadow = dropShadowOf(layer)
        if (shadow != null) {
            bounds = bounds.union(bounds.offset(shadow.offset).inflate(shadow.spread()))
        }
        return bounds
    }

    /** Union bounds of everything renderable at [frame]. */
    fun sceneBounds(
        scene: Scene,
        frame: Int,
    ): Rect {
        var result = Rect.EMPTY
        var any = false
        for (node in SceneGraph.flatten(scene)) {
            val bounds = layerBounds(scene, node.layer.id, frame) ?: continue
            result = if (any) result.union(bounds) else bounds
            any = true
        }
        return result
    }

    /** Effective opacity including ancestors. */
    fun effectiveOpacity(
        scene: Scene,
        id: LayerId,
    ): Double {
        var result = 1.0
        for (ancestorId in SceneGraph.pathTo(scene, id)) {
            val layer = SceneGraph.find(scene, ancestorId) ?: continue
            result *= layer.opacity
        }
        return result
    }

    /** Layers renderable at [frame], bottom-to-top. */
    fun visibleLayersAt(
        scene: Scene,
        frame: Int,
    ): List<Layer> = SceneGraph.flatten(scene).map { it.layer }.filter { it.isRenderableAt(frame) }

    /**
     * Topmost renderable layer whose bounds contain [point] at [frame].
     * Containers only hit through children unless they draw themselves
     * (card/lower-third). Adjustment/camera/guide/spacer never hit.
     */
    fun hitTest(
        scene: Scene,
        point: Vec2,
        frame: Int,
    ): LayerId? {
        val nodes = SceneGraph.flatten(scene).reversed()
        for (node in nodes) {
            val layer = node.layer
            if (!layer.isRenderableAt(frame) || layer.locked) continue
            when (layer.kind) {
                LayerKind.Adjustment, LayerKind.Camera, LayerKind.Guide,
                LayerKind.Spacer, LayerKind.Group, LayerKind.NullObject,
                LayerKind.Precomp, LayerKind.MaskLayer,
                -> continue
                else -> Unit
            }
            val bounds = layerBounds(scene, layer.id, frame) ?: continue
            if (bounds.contains(point)) return layer.id
        }
        return null
    }
}
