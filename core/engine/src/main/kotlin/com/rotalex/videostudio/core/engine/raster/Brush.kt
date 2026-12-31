package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor

/** What happens outside a gradient/pattern's natural domain. */
enum class TileMode {
    /** Edge color extends forever. */
    Clamp,

    /** Pattern repeats. */
    Repeat,

    /** Pattern repeats mirrored. */
    Mirror,

    /** Outside is transparent. */
    Decal,
}

/** Maps a normalized coordinate [t] through [mode]; null means transparent (Decal outside). */
fun tileCoordinate(
    t: Double,
    mode: TileMode,
): Double? =
    when (mode) {
        TileMode.Clamp -> clamp01(t)
        TileMode.Repeat -> t - floor(t)
        TileMode.Mirror -> {
            val period = t - 2.0 * floor(t / 2.0)
            if (period <= 1.0) period else 2.0 - period
        }
        TileMode.Decal -> if (t in 0.0..1.0) t else null
    }

/**
 * A paint source sampled in user space: given a user-space point, produce a
 * straight ARGB color. Brushes are immutable and hashable by structure except
 * [Pattern], which holds a pixel buffer.
 */
sealed interface Brush {
    /** Color at user-space point ([x], [y]). */
    fun sample(
        x: Double,
        y: Double,
    ): ArgbColor

    /** True when the brush is a single opaque color (fast path hint). */
    fun isOpaqueSolid(): Boolean = false

    /** The single color when this is a solid brush, else null. */
    fun solidColorOrNull(): ArgbColor? = null

    /** This brush with alpha scaled by [factor]. */
    fun withAlphaFactor(factor: Double): Brush = if (factor >= 1.0) this else AlphaBrush(this, clamp01(factor))

    /** Uniform color. */
    data class Solid(
        val color: ArgbColor,
    ) : Brush {
        override fun sample(
            x: Double,
            y: Double,
        ): ArgbColor = color

        override fun isOpaqueSolid(): Boolean = color.isOpaque()

        override fun solidColorOrNull(): ArgbColor = color
    }

    /** Linear gradient from [start] to [end] in user space. */
    data class LinearGradient(
        val start: Vec2,
        val end: Vec2,
        val stops: List<GradientStop>,
        val tileMode: TileMode = TileMode.Clamp,
    ) : Brush {
        init {
            require(stops.isNotEmpty()) { "linear gradient needs stops" }
        }

        override fun sample(
            x: Double,
            y: Double,
        ): ArgbColor {
            val axis = end - start
            val lenSq = axis.lengthSquared()
            if (lenSq == 0.0) return stops.last().color
            val t = (Vec2(x, y) - start).dot(axis) / lenSq
            val mapped = tileCoordinate(t, tileMode) ?: return ArgbColor.TRANSPARENT
            return sampleGradientStops(stops, mapped)
        }
    }

    /**
     * Radial gradient centered at [center] with [radius]. When [focal] differs
     * from [center], the gradient behaves like a two-point conical approximation:
     * distance is measured from the focal point but scaled by the radius.
     */
    data class RadialGradient(
        val center: Vec2,
        val radius: Double,
        val stops: List<GradientStop>,
        val tileMode: TileMode = TileMode.Clamp,
        val focal: Vec2? = null,
    ) : Brush {
        init {
            require(stops.isNotEmpty()) { "radial gradient needs stops" }
            require(radius > 0.0) { "radial gradient radius must be positive" }
        }

        override fun sample(
            x: Double,
            y: Double,
        ): ArgbColor {
            val origin = focal ?: center
            val distance = Vec2(x, y).distanceTo(origin)
            val t = distance / radius
            val mapped = tileCoordinate(t, tileMode) ?: return ArgbColor.TRANSPARENT
            return sampleGradientStops(stops, mapped)
        }
    }

    /** Angular (conic) gradient around [center], starting at [startAngle] radians. */
    data class SweepGradient(
        val center: Vec2,
        val startAngle: Double,
        val stops: List<GradientStop>,
    ) : Brush {
        init {
            require(stops.isNotEmpty()) { "sweep gradient needs stops" }
        }

        override fun sample(
            x: Double,
            y: Double,
        ): ArgbColor {
            var angle = atan2(y - center.y, x - center.x) - startAngle
            val twoPi = 2.0 * kotlin.math.PI
            angle %= twoPi
            if (angle < 0.0) angle += twoPi
            return sampleGradientStops(stops, angle / twoPi)
        }
    }

    /**
     * Bitmap pattern: [image] mapped through [transform] (image pixel space to
     * user space), tiled per axis. Sampling is bilinear.
     */
    class Pattern(
        val image: PixelBuffer,
        val tileModeX: TileMode = TileMode.Repeat,
        val tileModeY: TileMode = TileMode.Repeat,
        val transform: Transform = Transform.IDENTITY,
    ) : Brush {
        override fun sample(
            x: Double,
            y: Double,
        ): ArgbColor {
            val inverse = transform.inverseOrNull() ?: return ArgbColor.TRANSPARENT
            val p = inverse.map(Vec2(x, y))
            val u = tileCoordinate(p.x / image.width, tileModeX) ?: return ArgbColor.TRANSPARENT
            val v = tileCoordinate(p.y / image.height, tileModeY) ?: return ArgbColor.TRANSPARENT
            return ImageSampler.sampleBilinear(
                image,
                u * image.width - 0.5,
                v * image.height - 0.5,
                TileMode.Clamp,
            )
        }

        override fun equals(other: Any?): Boolean =
            other is Pattern &&
                image.contentEquals(other.image) &&
                tileModeX == other.tileModeX &&
                tileModeY == other.tileModeY &&
                transform == other.transform

        override fun hashCode(): Int {
            var result = image.checksum().hashCode()
            result = 31 * result + tileModeX.hashCode()
            result = 31 * result + tileModeY.hashCode()
            result = 31 * result + transform.hashCode()
            return result
        }
    }

    /** Wrapper scaling the alpha of [inner]. */
    data class AlphaBrush(
        val inner: Brush,
        val factor: Double,
    ) : Brush {
        override fun sample(
            x: Double,
            y: Double,
        ): ArgbColor = inner.sample(x, y).withAlphaFactor(factor)

        override fun withAlphaFactor(factor: Double): Brush = AlphaBrush(inner, clamp01(this.factor * factor))
    }

    /** Wrapper sampling [inner] in a transformed space (brush-local transform). */
    data class TransformedBrush(
        val inner: Brush,
        val transform: Transform,
    ) : Brush {
        override fun sample(
            x: Double,
            y: Double,
        ): ArgbColor {
            val inverse = transform.inverseOrNull() ?: return ArgbColor.TRANSPARENT
            val p = inverse.map(Vec2(x, y))
            return inner.sample(p.x, p.y)
        }
    }

    companion object {
        /** Solid brush shorthand. */
        fun solid(color: ArgbColor): Brush = Solid(color)

        /** Two-color linear gradient. */
        fun linear(
            start: Vec2,
            end: Vec2,
            from: ArgbColor,
            to: ArgbColor,
        ): Brush = LinearGradient(start, end, listOf(GradientStop(0.0, from), GradientStop(1.0, to)))

        /** Vertical gradient across [rect]. */
        fun vertical(
            rect: Rect,
            colors: List<ArgbColor>,
        ): Brush =
            LinearGradient(
                Vec2(rect.left, rect.top),
                Vec2(rect.left, rect.bottom),
                evenStops(colors),
            )

        /** Horizontal gradient across [rect]. */
        fun horizontal(
            rect: Rect,
            colors: List<ArgbColor>,
        ): Brush =
            LinearGradient(
                Vec2(rect.left, rect.top),
                Vec2(rect.right, rect.top),
                evenStops(colors),
            )

        /** Diagonal gradient across [rect], top-left to bottom-right. */
        fun diagonal(
            rect: Rect,
            colors: List<ArgbColor>,
        ): Brush =
            LinearGradient(
                Vec2(rect.left, rect.top),
                Vec2(rect.right, rect.bottom),
                evenStops(colors),
            )

        /** Radial gradient filling [rect] (radius = half diagonal). */
        fun radialIn(
            rect: Rect,
            colors: List<ArgbColor>,
        ): Brush {
            val center = rect.center()
            val radius = center.distanceTo(Vec2(rect.right, rect.bottom))
            return RadialGradient(center, maxOf(radius, 1.0), evenStops(colors))
        }
    }
}

/** Human-readable brush kind for diagnostics and cost estimation. */
fun Brush.kindName(): String =
    when (this) {
        is Brush.Solid -> "solid"
        is Brush.LinearGradient -> "linear-gradient"
        is Brush.RadialGradient -> "radial-gradient"
        is Brush.SweepGradient -> "sweep-gradient"
        is Brush.Pattern -> "pattern"
        is Brush.AlphaBrush -> "alpha(${inner.kindName()})"
        is Brush.TransformedBrush -> "transformed(${inner.kindName()})"
    }

/** Relative per-pixel sampling cost (solid = 1) for the bench/analysis gate. */
fun Brush.relativeCost(): Double =
    when (this) {
        is Brush.Solid -> 1.0
        is Brush.LinearGradient -> 2.5
        is Brush.RadialGradient -> 3.5
        is Brush.SweepGradient -> 4.0
        is Brush.Pattern -> 5.0
        is Brush.AlphaBrush -> inner.relativeCost() + 0.5
        is Brush.TransformedBrush -> inner.relativeCost() + 1.0
    }

/** True when sampling this brush can produce alpha below 255. */
fun Brush.mayBeTranslucent(): Boolean =
    when (this) {
        is Brush.Solid -> !color.isOpaque()
        is Brush.LinearGradient -> stops.any { !it.color.isOpaque() } || tileMode == TileMode.Decal
        is Brush.RadialGradient -> stops.any { !it.color.isOpaque() } || tileMode == TileMode.Decal
        is Brush.SweepGradient -> stops.any { !it.color.isOpaque() }
        is Brush.Pattern -> true
        is Brush.AlphaBrush -> factor < 1.0 || inner.mayBeTranslucent()
        is Brush.TransformedBrush -> inner.mayBeTranslucent()
    }

/** Validates brush parameters, returning problems (empty when valid). */
fun Brush.validate(): List<String> {
    val problems = mutableListOf<String>()
    when (this) {
        is Brush.Solid -> Unit
        is Brush.LinearGradient -> {
            if (start.distanceTo(end) < 1e-9) problems.add("linear gradient start == end")
            problems.addAll(validateGradientStops(stops))
        }
        is Brush.RadialGradient -> {
            if (radius <= 0.0) problems.add("radial gradient radius <= 0")
            if (focal != null && focal.distanceTo(center) >= radius) {
                problems.add("radial gradient focal point outside the circle")
            }
            problems.addAll(validateGradientStops(stops))
        }
        is Brush.SweepGradient -> problems.addAll(validateGradientStops(stops))
        is Brush.Pattern -> {
            if (abs(transform.determinant()) < 1e-12) problems.add("pattern transform is singular")
        }
        is Brush.AlphaBrush -> {
            if (factor !in 0.0..1.0) problems.add("alpha brush factor out of range: $factor")
            problems.addAll(inner.validate())
        }
        is Brush.TransformedBrush -> {
            if (abs(transform.determinant()) < 1e-12) problems.add("brush transform is singular")
            problems.addAll(inner.validate())
        }
    }
    return problems
}
