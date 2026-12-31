package com.rotalex.videostudio.core.engine.plugins

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** ARGB color packed in an Int, as emitted by L2 plugins. */
@JvmInline
public value class ArgbColor(
    public val argb: Int,
) {
    /** Alpha channel 0..255. */
    public val alpha: Int get() = (argb ushr 24) and 0xFF

    /** Red channel 0..255. */
    public val red: Int get() = (argb ushr 16) and 0xFF

    /** Green channel 0..255. */
    public val green: Int get() = (argb ushr 8) and 0xFF

    /** Blue channel 0..255. */
    public val blue: Int get() = argb and 0xFF

    /** True when fully opaque. */
    public val isOpaque: Boolean get() = alpha == 0xFF

    /** True when fully transparent (paints nothing). */
    public val isTransparent: Boolean get() = alpha == 0

    /** Same color with a different alpha. */
    public fun withAlpha(alpha: Int): ArgbColor {
        require(alpha in 0..255) { "alpha out of range" }
        return ArgbColor((alpha shl 24) or (argb and 0x00FFFFFF))
    }

    /** Linear interpolation toward [other] by [t] in [0, 1]. */
    public fun lerp(
        other: ArgbColor,
        t: Double,
    ): ArgbColor {
        val k = t.coerceIn(0.0, 1.0)

        fun mix(
            a: Int,
            b: Int,
        ): Int = (a + (b - a) * k).toInt().coerceIn(0, 255)
        return ArgbColor(
            (mix(alpha, other.alpha) shl 24) or (mix(red, other.red) shl 16) or
                (mix(green, other.green) shl 8) or mix(blue, other.blue),
        )
    }

    /** `#AARRGGBB` text form. */
    public fun toHexString(): String =
        "#" +
            (argb.toLong() and 0xFFFFFFFFL)
                .toString(16)
                .padStart(8, '0')
                .uppercase()

    public companion object {
        /** Builds a color from channels. */
        public fun of(
            alpha: Int,
            red: Int,
            green: Int,
            blue: Int,
        ): ArgbColor {
            require(alpha in 0..255 && red in 0..255 && green in 0..255 && blue in 0..255) {
                "channels must be in 0..255"
            }
            return ArgbColor((alpha shl 24) or (red shl 16) or (green shl 8) or blue)
        }

        /** Opaque black. */
        public val BLACK: ArgbColor = ArgbColor(0xFF000000.toInt())

        /** Opaque white. */
        public val WHITE: ArgbColor = ArgbColor(0xFFFFFFFF.toInt())

        /** Fully transparent. */
        public val TRANSPARENT: ArgbColor = ArgbColor(0)
    }
}

/** Axis-aligned float rectangle in composition coordinates. */
public data class RectF(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    /** Width (right - left). */
    public val width: Float get() = right - left

    /** Height (bottom - top). */
    public val height: Float get() = bottom - top

    /** True when width/height are positive and finite. */
    public val isValid: Boolean
        get() =
            left.isFinite() &&
                top.isFinite() &&
                right.isFinite() &&
                bottom.isFinite() &&
                width > 0f &&
                height > 0f

    /** Area, or 0 when invalid. */
    public val area: Float get() = if (isValid) width * height else 0f

    /** Smallest rect containing both. */
    public fun union(other: RectF): RectF =
        RectF(
            min(left, other.left),
            min(top, other.top),
            max(right, other.right),
            max(bottom, other.bottom),
        )

    /** Intersection, or null when disjoint. */
    public fun intersect(other: RectF): RectF? {
        val r =
            RectF(
                max(left, other.left),
                max(top, other.top),
                min(right, other.right),
                min(bottom, other.bottom),
            )
        return if (r.isValid) r else null
    }

    /** True when the point is inside (inclusive). */
    public fun contains(
        x: Float,
        y: Float,
    ): Boolean = x >= left && x <= right && y >= top && y <= bottom

    /** Grows the rect by [amount] on every side. */
    public fun inflate(amount: Float): RectF = RectF(left - amount, top - amount, right + amount, bottom + amount)

    /** Translates the rect. */
    public fun translate(
        dx: Float,
        dy: Float,
    ): RectF = RectF(left + dx, top + dy, right + dx, bottom + dy)

    public companion object {
        /** Rect from origin and size. */
        public fun fromSize(
            x: Float,
            y: Float,
            width: Float,
            height: Float,
        ): RectF = RectF(x, y, x + width, y + height)

        /** Rect centered at (cx, cy) with the given radii. */
        public fun fromCenter(
            cx: Float,
            cy: Float,
            radiusX: Float,
            radiusY: Float,
        ): RectF = RectF(cx - radiusX, cy - radiusY, cx + radiusX, cy + radiusY)
    }
}

/**
 * One display-list command. L2 plugins emit these; the host validates the
 * whole list (finite geometry, stack balance, budgets) before painting, so
 * a hostile or buggy plugin can at worst produce a rejected list.
 */
public sealed interface DisplayCommand {
    /** Conservative paint bounds, or null for state-only commands. */
    public fun bounds(): RectF?

    /** True when all numeric fields are finite and sizes non-negative. */
    public fun isWellFormed(): Boolean

    /** Canonical one-line serialization. */
    public fun serialize(): String
}

/** Display command: FillRect. */
public data class FillRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromSize(x, y, width, height)

    override fun isWellFormed(): Boolean =
        x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() && (width >= 0f && height >= 0f)

    override fun serialize(): String = "FillRect $x $y $width $height ${color.toHexString()}"
}

/** Display command: StrokeRect. */
public data class StrokeRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val strokeWidth: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromSize(x, y, width, height).inflate(strokeWidth / 2f)

    override fun isWellFormed(): Boolean =
        x.isFinite() &&
            y.isFinite() &&
            width.isFinite() &&
            height.isFinite() &&
            strokeWidth.isFinite() &&
            (width >= 0f && height >= 0f && strokeWidth >= 0f)

    override fun serialize(): String = "StrokeRect $x $y $width $height $strokeWidth ${color.toHexString()}"
}

/** Display command: FillRoundedRect. */
public data class FillRoundedRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val cornerRadius: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromSize(x, y, width, height)

    override fun isWellFormed(): Boolean =
        x.isFinite() &&
            y.isFinite() &&
            width.isFinite() &&
            height.isFinite() &&
            cornerRadius.isFinite() &&
            (width >= 0f && height >= 0f && cornerRadius >= 0f)

    override fun serialize(): String = "FillRoundedRect $x $y $width $height $cornerRadius ${color.toHexString()}"
}

/** Display command: FillCircle. */
public data class FillCircle(
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromCenter(cx, cy, radius, radius)

    override fun isWellFormed(): Boolean = cx.isFinite() && cy.isFinite() && radius.isFinite() && (radius >= 0f)

    override fun serialize(): String = "FillCircle $cx $cy $radius ${color.toHexString()}"
}

/** Display command: StrokeCircle. */
public data class StrokeCircle(
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val strokeWidth: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromCenter(cx, cy, radius + strokeWidth / 2f, radius + strokeWidth / 2f)

    override fun isWellFormed(): Boolean =
        cx.isFinite() && cy.isFinite() && radius.isFinite() && strokeWidth.isFinite() && (radius >= 0f && strokeWidth >= 0f)

    override fun serialize(): String = "StrokeCircle $cx $cy $radius $strokeWidth ${color.toHexString()}"
}

/** Display command: FillEllipse. */
public data class FillEllipse(
    val cx: Float,
    val cy: Float,
    val radiusX: Float,
    val radiusY: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromCenter(cx, cy, radiusX, radiusY)

    override fun isWellFormed(): Boolean =
        cx.isFinite() && cy.isFinite() && radiusX.isFinite() && radiusY.isFinite() && (radiusX >= 0f && radiusY >= 0f)

    override fun serialize(): String = "FillEllipse $cx $cy $radiusX $radiusY ${color.toHexString()}"
}

/** Display command: DrawLine. */
public data class DrawLine(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val strokeWidth: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2)).inflate(strokeWidth / 2f + 0.5f)

    override fun isWellFormed(): Boolean =
        x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite() && strokeWidth.isFinite() && (strokeWidth >= 0f)

    override fun serialize(): String = "DrawLine $x1 $y1 $x2 $y2 $strokeWidth ${color.toHexString()}"
}

/** Display command: DrawArc. */
public data class DrawArc(
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val startDegrees: Float,
    val sweepDegrees: Float,
    val strokeWidth: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromCenter(cx, cy, radius + strokeWidth / 2f, radius + strokeWidth / 2f)

    override fun isWellFormed(): Boolean =
        cx.isFinite() &&
            cy.isFinite() &&
            radius.isFinite() &&
            startDegrees.isFinite() &&
            sweepDegrees.isFinite() &&
            strokeWidth.isFinite() &&
            (radius >= 0f && strokeWidth >= 0f && abs(sweepDegrees) <= 360f)

    override fun serialize(): String = "DrawArc $cx $cy $radius $startDegrees $sweepDegrees $strokeWidth ${color.toHexString()}"
}

/** Display command: CubicBezier. */
public data class CubicBezier(
    val x1: Float,
    val y1: Float,
    val cx1: Float,
    val cy1: Float,
    val cx2: Float,
    val cy2: Float,
    val x2: Float,
    val y2: Float,
    val strokeWidth: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? =
        RectF(minOf(x1, cx1, cx2, x2), minOf(y1, cy1, cy2, y2), maxOf(x1, cx1, cx2, x2), maxOf(y1, cy1, cy2, y2)).inflate(
            strokeWidth / 2f + 0.5f,
        )

    override fun isWellFormed(): Boolean =
        x1.isFinite() &&
            y1.isFinite() &&
            cx1.isFinite() &&
            cy1.isFinite() &&
            cx2.isFinite() &&
            cy2.isFinite() &&
            x2.isFinite() &&
            y2.isFinite() &&
            strokeWidth.isFinite() &&
            (strokeWidth >= 0f)

    override fun serialize(): String = "CubicBezier $x1 $y1 $cx1 $cy1 $cx2 $cy2 $x2 $y2 $strokeWidth ${color.toHexString()}"
}

/** Display command: QuadraticBezier. */
public data class QuadraticBezier(
    val x1: Float,
    val y1: Float,
    val cx: Float,
    val cy: Float,
    val x2: Float,
    val y2: Float,
    val strokeWidth: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? =
        RectF(minOf(x1, cx, x2), minOf(y1, cy, y2), maxOf(x1, cx, x2), maxOf(y1, cy, y2)).inflate(
            strokeWidth / 2f + 0.5f,
        )

    override fun isWellFormed(): Boolean =
        x1.isFinite() &&
            y1.isFinite() &&
            cx.isFinite() &&
            cy.isFinite() &&
            x2.isFinite() &&
            y2.isFinite() &&
            strokeWidth.isFinite() &&
            (strokeWidth >= 0f)

    override fun serialize(): String = "QuadraticBezier $x1 $y1 $cx $cy $x2 $y2 $strokeWidth ${color.toHexString()}"
}

/** Display command: FillTriangle. */
public data class FillTriangle(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val x3: Float,
    val y3: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF(minOf(x1, x2, x3), minOf(y1, y2, y3), maxOf(x1, x2, x3), maxOf(y1, y2, y3))

    override fun isWellFormed(): Boolean =
        x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite() && x3.isFinite() && y3.isFinite() && (true)

    override fun serialize(): String = "FillTriangle $x1 $y1 $x2 $y2 $x3 $y3 ${color.toHexString()}"
}

/** Display command: GradientRect. */
public data class GradientRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val startColor: ArgbColor,
    val endColor: ArgbColor,
    val angleDegrees: Float,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromSize(x, y, width, height)

    override fun isWellFormed(): Boolean =
        x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() && angleDegrees.isFinite() && (width >= 0f && height >= 0f)

    override fun serialize(): String =
        "GradientRect $x $y $width $height ${startColor.toHexString()} ${endColor.toHexString()} $angleDegrees"
}

/** Display command: ShadowRect. */
public data class ShadowRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val blurRadius: Float,
    val offsetX: Float,
    val offsetY: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromSize(x + offsetX, y + offsetY, width, height).inflate(blurRadius)

    override fun isWellFormed(): Boolean =
        x.isFinite() &&
            y.isFinite() &&
            width.isFinite() &&
            height.isFinite() &&
            blurRadius.isFinite() &&
            offsetX.isFinite() &&
            offsetY.isFinite() &&
            (width >= 0f && height >= 0f && blurRadius >= 0f)

    override fun serialize(): String = "ShadowRect $x $y $width $height $blurRadius $offsetX $offsetY ${color.toHexString()}"
}

/** Display command: BlurRect. */
public data class BlurRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val blurRadius: Float,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromSize(x, y, width, height).inflate(blurRadius)

    override fun isWellFormed(): Boolean =
        x.isFinite() &&
            y.isFinite() &&
            width.isFinite() &&
            height.isFinite() &&
            blurRadius.isFinite() &&
            (width >= 0f && height >= 0f && blurRadius >= 0f)

    override fun serialize(): String = "BlurRect $x $y $width $height $blurRadius"
}

/** Display command: ImageRef. */
public data class ImageRef(
    val assetId: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val opacity: Float,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF.fromSize(x, y, width, height)

    override fun isWellFormed(): Boolean =
        x.isFinite() &&
            y.isFinite() &&
            width.isFinite() &&
            height.isFinite() &&
            opacity.isFinite() &&
            (assetId.isNotBlank() && width >= 0f && height >= 0f && opacity in 0f..1f)

    override fun serialize(): String = "ImageRef ${assetId.replace(" ", "_")} $x $y $width $height $opacity"
}

/** Display command: DrawText. */
public data class DrawText(
    val text: String,
    val x: Float,
    val y: Float,
    val fontSize: Float,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? = RectF(x, y - fontSize, x + text.length * fontSize * 0.6f, y)

    override fun isWellFormed(): Boolean = x.isFinite() && y.isFinite() && fontSize.isFinite() && (fontSize > 0f && text.length <= 4096)

    override fun serialize(): String = "DrawText ${text.replace(" ", "_")} $x $y $fontSize ${color.toHexString()}"
}

/** Display command: PushClip. */
public data class PushClip(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) : DisplayCommand {
    override fun bounds(): RectF? = null

    override fun isWellFormed(): Boolean =
        x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() && (width >= 0f && height >= 0f)

    override fun serialize(): String = "PushClip $x $y $width $height"
}

/** Display command: PushTransform. */
public data class PushTransform(
    val translateX: Float,
    val translateY: Float,
    val scaleX: Float,
    val scaleY: Float,
    val rotationDegrees: Float,
) : DisplayCommand {
    override fun bounds(): RectF? = null

    override fun isWellFormed(): Boolean =
        translateX.isFinite() &&
            translateY.isFinite() &&
            scaleX.isFinite() &&
            scaleY.isFinite() &&
            rotationDegrees.isFinite() &&
            (scaleX != 0f && scaleY != 0f)

    override fun serialize(): String = "PushTransform $translateX $translateY $scaleX $scaleY $rotationDegrees"
}

/** Display command: SetOpacity. */
public data class SetOpacity(
    val opacity: Float,
) : DisplayCommand {
    override fun bounds(): RectF? = null

    override fun isWellFormed(): Boolean = opacity.isFinite() && (opacity in 0f..1f)

    override fun serialize(): String = "SetOpacity $opacity"
}

/** Display command: SetBlendMode. */
public data class SetBlendMode(
    val mode: BlendMode,
) : DisplayCommand {
    override fun bounds(): RectF? = null

    override fun isWellFormed(): Boolean = true && (true)

    override fun serialize(): String = "SetBlendMode $mode"
}

/** Pops the most recent clip. */
public data object PopClip : DisplayCommand {
    override fun bounds(): RectF? = null

    override fun isWellFormed(): Boolean = true

    override fun serialize(): String = "PopClip"
}

/** Pops the most recent transform. */
public data object PopTransform : DisplayCommand {
    override fun bounds(): RectF? = null

    override fun isWellFormed(): Boolean = true

    override fun serialize(): String = "PopTransform"
}

/** Blend modes an L2 plugin may request. */
public enum class BlendMode {
    NORMAL,
    MULTIPLY,
    SCREEN,
    OVERLAY,
    DARKEN,
    LIGHTEN,
    ADD,
}

/** Stroked polyline through [points] as flat x,y pairs. */
public data class DrawPolyline(
    val points: List<Float>,
    val strokeWidth: Float,
    val color: ArgbColor,
    val closed: Boolean,
) : DisplayCommand {
    override fun bounds(): RectF? {
        if (points.size < 4) return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < points.size) {
            minX = min(minX, points[i])
            maxX = max(maxX, points[i])
            minY = min(minY, points[i + 1])
            maxY = max(maxY, points[i + 1])
            i += 2
        }
        return RectF(minX, minY, maxX, maxY).inflate(strokeWidth / 2f + 0.5f)
    }

    override fun isWellFormed(): Boolean =
        points.size >= 4 &&
            points.size % 2 == 0 &&
            points.size <= 8192 &&
            strokeWidth >= 0f &&
            strokeWidth.isFinite() &&
            points.all { it.isFinite() }

    override fun serialize(): String = "DrawPolyline ${points.size / 2}pts $strokeWidth ${color.toHexString()} closed=$closed"
}

/** Filled polygon through [points] as flat x,y pairs. */
public data class FillPolygon(
    val points: List<Float>,
    val color: ArgbColor,
) : DisplayCommand {
    override fun bounds(): RectF? {
        if (points.size < 6) return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < points.size) {
            minX = min(minX, points[i])
            maxX = max(maxX, points[i])
            minY = min(minY, points[i + 1])
            maxY = max(maxY, points[i + 1])
            i += 2
        }
        return RectF(minX, minY, maxX, maxY)
    }

    override fun isWellFormed(): Boolean =
        points.size >= 6 &&
            points.size % 2 == 0 &&
            points.size <= 8192 &&
            points.all { it.isFinite() }

    override fun serialize(): String = "FillPolygon ${points.size / 2}pts ${color.toHexString()}"
}

/** One validation problem in a display list. */
public data class DisplayListProblem(
    val commandIndex: Int,
    val message: String,
)

/**
 * An immutable, validated display list emitted by an L2 plugin.
 * Construction does not validate; call [validate] (the builder does).
 */
public class DisplayList(
    public val commands: List<DisplayCommand>,
) {
    /** Number of commands. */
    public val size: Int get() = commands.size

    /** Union of all paint bounds, or null when nothing paints. */
    public fun paintBounds(): RectF? {
        var acc: RectF? = null
        for (command in commands) {
            val b = command.bounds() ?: continue
            acc = acc?.union(b) ?: b
        }
        return acc
    }

    /** Commands that actually paint (have bounds). */
    public fun paintingCommands(): List<DisplayCommand> = commands.filter { it.bounds() != null }

    /**
     * Validates geometry, clip/transform stack balance and the command
     * budget. Returns every problem found; empty means paintable.
     */
    public fun validate(maxCommands: Int): List<DisplayListProblem> {
        val problems = ArrayList<DisplayListProblem>()
        if (commands.size > maxCommands) {
            problems.add(DisplayListProblem(-1, "too many commands: ${commands.size} > $maxCommands"))
        }
        var clipDepth = 0
        var transformDepth = 0
        for ((index, command) in commands.withIndex()) {
            if (!command.isWellFormed()) {
                problems.add(DisplayListProblem(index, "malformed ${command.serialize().substringBefore(' ')}"))
            }
            when (command) {
                is PushClip -> clipDepth++
                is PopClip -> {
                    clipDepth--
                    if (clipDepth < 0) {
                        problems.add(DisplayListProblem(index, "PopClip without PushClip"))
                        clipDepth = 0
                    }
                }
                is PushTransform -> transformDepth++
                is PopTransform -> {
                    transformDepth--
                    if (transformDepth < 0) {
                        problems.add(DisplayListProblem(index, "PopTransform without PushTransform"))
                        transformDepth = 0
                    }
                }
                else -> Unit
            }
            if (clipDepth > MAX_STACK_DEPTH || transformDepth > MAX_STACK_DEPTH) {
                problems.add(DisplayListProblem(index, "stack depth exceeds $MAX_STACK_DEPTH"))
                break
            }
        }
        if (clipDepth != 0) {
            problems.add(DisplayListProblem(commands.size, "unclosed clip stack: depth $clipDepth"))
        }
        if (transformDepth != 0) {
            problems.add(DisplayListProblem(commands.size, "unclosed transform stack: depth $transformDepth"))
        }
        return problems
    }

    /** True when [validate] finds no problems. */
    public fun isValid(maxCommands: Int): Boolean = validate(maxCommands).isEmpty()

    /** Canonical serialization, one command per line. */
    public fun serialize(): String = commands.joinToString("\n") { it.serialize() }

    /** SHA-256 of the canonical serialization (cache/dedup key). */
    public fun contentHash(): String = Sha256.hex(serialize().encodeToByteArray())

    public companion object {
        /** Maximum clip/transform nesting. */
        public const val MAX_STACK_DEPTH: Int = 32

        /** The empty list. */
        public val EMPTY: DisplayList = DisplayList(emptyList())
    }
}

/**
 * Builder that enforces the sandbox capability and budget on every command,
 * so an L2 plugin cannot emit past its grant even by constructing commands
 * directly. [build] validates and throws on problems.
 */
public class DisplayListBuilder(
    private val sandbox: CapabilitySandbox,
) {
    private val commands = ArrayList<DisplayCommand>()

    /** Commands added so far. */
    public val size: Int get() = commands.size

    /** Adds [command] under the EMIT_DISPLAY_LIST capability and budget. */
    public fun add(command: DisplayCommand): DisplayListBuilder {
        sandbox.accountDisplayCommand()
        commands.add(command)
        return this
    }

    /** Adds all [items]. */
    public fun addAll(items: Iterable<DisplayCommand>): DisplayListBuilder {
        for (item in items) add(item)
        return this
    }

    /** Convenience: filled rect. */
    public fun rect(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        color: ArgbColor,
    ): DisplayListBuilder = add(FillRect(x, y, width, height, color))

    /** Convenience: filled circle. */
    public fun circle(
        cx: Float,
        cy: Float,
        radius: Float,
        color: ArgbColor,
    ): DisplayListBuilder = add(FillCircle(cx, cy, radius, color))

    /** Convenience: text. */
    public fun text(
        text: String,
        x: Float,
        y: Float,
        fontSize: Float,
        color: ArgbColor,
    ): DisplayListBuilder = add(DrawText(text, x, y, fontSize, color))

    /** Runs [block] inside a clip, guaranteeing the pop. */
    public fun clipped(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        block: DisplayListBuilder.() -> Unit,
    ): DisplayListBuilder {
        add(PushClip(x, y, width, height))
        try {
            block()
        } finally {
            add(PopClip)
        }
        return this
    }

    /** Runs [block] inside a transform, guaranteeing the pop. */
    public fun transformed(
        translateX: Float,
        translateY: Float,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        rotationDegrees: Float = 0f,
        block: DisplayListBuilder.() -> Unit,
    ): DisplayListBuilder {
        add(PushTransform(translateX, translateY, scaleX, scaleY, rotationDegrees))
        try {
            block()
        } finally {
            add(PopTransform)
        }
        return this
    }

    /**
     * Builds the list, validating against the sandbox budget.
     * Throws [IllegalStateException] listing every problem.
     */
    public fun build(): DisplayList {
        val list = DisplayList(commands.toList())
        val problems = list.validate(sandbox.limits.maxDisplayCommands)
        check(problems.isEmpty()) {
            "invalid display list: " + problems.joinToString("; ") { "#${it.commandIndex} ${it.message}" }
        }
        return list
    }
}
