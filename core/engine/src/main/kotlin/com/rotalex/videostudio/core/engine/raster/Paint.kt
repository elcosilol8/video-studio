package com.rotalex.videostudio.core.engine.raster

/** Whether a paint fills, strokes, or both. */
enum class PaintStyle { Fill, Stroke, FillAndStroke }

/** Stroke end cap. */
enum class StrokeCap { Butt, Round, Square }

/** Stroke corner join. */
enum class StrokeJoin { Miter, Round, Bevel }

/**
 * Stroke geometry parameters. [dashPattern] alternates on/off lengths in user
 * units starting with "on"; empty means solid. [dashPhase] shifts the pattern.
 */
data class StrokeStyle(
    val width: Double = 1.0,
    val cap: StrokeCap = StrokeCap.Butt,
    val join: StrokeJoin = StrokeJoin.Miter,
    val miterLimit: Double = 4.0,
    val dashPattern: List<Double> = emptyList(),
    val dashPhase: Double = 0.0,
) {
    init {
        require(width >= 0.0) { "stroke width must be >= 0" }
        require(miterLimit >= 1.0) { "miter limit must be >= 1" }
    }

    /** True when the stroke is dashed. */
    fun isDashed(): Boolean = dashPattern.isNotEmpty() && dashPattern.any { it > 0.0 }

    /** Half width, the outline offset distance. */
    fun halfWidth(): Double = width / 2.0

    /** Validates dash pattern entries. */
    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        if (width == 0.0) problems.add("stroke width is 0 (hairline semantics not supported)")
        if (dashPattern.any { it < 0.0 }) problems.add("dash pattern has negative lengths")
        if (dashPattern.isNotEmpty() && dashPattern.all { it == 0.0 }) {
            problems.add("dash pattern is all zeros")
        }
        if (dashPattern.size % 2 == 1) {
            problems.add("dash pattern has odd length; it will repeat doubled (SVG behavior)")
        }
        return problems
    }

    companion object {
        /** Plain solid stroke. */
        fun solid(width: Double): StrokeStyle = StrokeStyle(width)

        /** Dashed stroke with equal on/off. */
        fun dashed(
            width: Double,
            on: Double,
            off: Double,
        ): StrokeStyle = StrokeStyle(width, dashPattern = listOf(on, off))

        /** Dotted stroke (round caps, zero-length on segments). */
        fun dotted(
            width: Double,
            gap: Double,
        ): StrokeStyle =
            StrokeStyle(
                width,
                cap = StrokeCap.Round,
                dashPattern = listOf(0.01, gap),
            )
    }
}

/** Drop shadow parameters: offset, blur radius (sigma-ish), color. */
data class Shadow(
    val offset: Vec2,
    val blurRadius: Double,
    val color: ArgbColor,
) {
    init {
        require(blurRadius >= 0.0) { "shadow blur must be >= 0" }
    }

    /** Bounds inflation needed to contain the blurred shadow. */
    fun spread(): Double = blurRadius * 3.0

    companion object {
        /** Soft card shadow used by card layers. */
        fun card(elevation: Double): Shadow =
            Shadow(
                offset = Vec2(0.0, elevation * 0.5),
                blurRadius = elevation,
                color = ArgbColor.rgba(0, 0, 0, 90),
            )

        /** Hard offset shadow (no blur). */
        fun hard(
            offset: Vec2,
            color: ArgbColor,
        ): Shadow = Shadow(offset, 0.0, color)
    }
}

/**
 * How a shape is painted: brush, fill/stroke style, stroke geometry, overall
 * alpha multiplier, blend mode and antialiasing flag.
 */
data class Paint(
    val brush: Brush,
    val style: PaintStyle = PaintStyle.Fill,
    val stroke: StrokeStyle = StrokeStyle(),
    val alpha: Double = 1.0,
    val blendMode: BlendMode = BlendMode.Normal,
    val antiAlias: Boolean = true,
) {
    init {
        require(alpha in 0.0..1.0) { "paint alpha out of range: $alpha" }
    }

    /** True when this paint fills. */
    fun fills(): Boolean = style == PaintStyle.Fill || style == PaintStyle.FillAndStroke

    /** True when this paint strokes. */
    fun strokes(): Boolean = style == PaintStyle.Stroke || style == PaintStyle.FillAndStroke

    /** Copy with a different alpha multiplier. */
    fun withAlpha(newAlpha: Double): Paint = copy(alpha = clamp01(newAlpha))

    /** Copy with alpha scaled. */
    fun withAlphaFactor(factor: Double): Paint = copy(alpha = clamp01(alpha * factor))

    /** Copy as a stroke paint with [width]. */
    fun asStroke(width: Double): Paint = copy(style = PaintStyle.Stroke, stroke = stroke.copy(width = width))

    /** Validates paint + brush + stroke, returning all problems. */
    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        problems.addAll(brush.validate())
        if (strokes()) problems.addAll(stroke.validate())
        if (alpha == 0.0) problems.add("paint alpha is 0; the op draws nothing")
        return problems
    }

    companion object {
        /** Solid fill. */
        fun fill(color: ArgbColor): Paint = Paint(Brush.Solid(color))

        /** Brush fill. */
        fun fill(brush: Brush): Paint = Paint(brush)

        /** Solid stroke. */
        fun stroke(
            color: ArgbColor,
            width: Double,
        ): Paint =
            Paint(
                Brush.Solid(color),
                PaintStyle.Stroke,
                StrokeStyle(width),
            )

        /** Brush stroke. */
        fun stroke(
            brush: Brush,
            stroke: StrokeStyle,
        ): Paint = Paint(brush, PaintStyle.Stroke, stroke)
    }
}

/** Image resampling quality hint. */
enum class FilterQuality {
    /** Nearest neighbor. */
    None,

    /** Bilinear. */
    Low,

    /** Bicubic (Catmull-Rom). */
    Medium,

    /** Bicubic with mipmaps when downscaling. */
    High,
}

/** Text alignment within a line box. */
enum class TextAlign { Left, Center, Right, Justify }

/** Font weight buckets the bitmap font can fake by dilation. */
enum class FontWeight { Light, Regular, Medium, Bold, Black }

/**
 * Text style for [DrawOp.DrawText]. The software rasterizer renders with the
 * built-in bitmap font scaled to [fontSize]; a platform rasterizer maps these
 * fields onto real fonts. [fontFamily] is an opaque name carried for that.
 */
data class TextStyle(
    val fontSize: Double = 16.0,
    val fontFamily: String = "sans-serif",
    val weight: FontWeight = FontWeight.Regular,
    val letterSpacing: Double = 0.0,
    val lineHeight: Double = 1.2,
    val align: TextAlign = TextAlign.Left,
    val italic: Boolean = false,
) {
    init {
        require(fontSize > 0.0) { "font size must be positive" }
        require(lineHeight > 0.0) { "line height must be positive" }
    }

    /** Line height in user units. */
    fun lineHeightPx(): Double = fontSize * lineHeight

    /** Copy scaled by [factor] (font size and letter spacing). */
    fun scaled(factor: Double): TextStyle =
        copy(
            fontSize = fontSize * factor,
            letterSpacing = letterSpacing * factor,
        )
}
