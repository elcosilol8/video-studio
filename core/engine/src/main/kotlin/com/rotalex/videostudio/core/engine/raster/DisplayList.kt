package com.rotalex.videostudio.core.engine.raster

/**
 * Typed display list (number 55): the complete, backend-independent contract
 * between scene composition and any rasterizer. Ops execute in order against
 * a state stack (transform + clip). Coordinates are user-space; the current
 * transform maps them to device pixels.
 */

/** How a clip op combines with the current clip. */
enum class ClipOp { Intersect, Difference, Replace }

/** Backdrop effect kinds an adjustment layer can request. */
enum class BackdropEffectKind { Blur, Sharpen, ColorMatrix, BrightnessContrast, Saturation, Vignette }

/** One drawing/state operation. Sealed: rasterizers must handle every case. */
sealed interface DrawOp {
    /** Conservative user-space bounds, or null for state ops / unbounded. */
    fun bounds(): Rect?

    /** Short stable name for diagnostics, hashing and cost tables. */
    fun opName(): String

    /** Pushes transform+clip state. */
    data object Save : DrawOp {
        override fun bounds(): Rect? = null

        override fun opName(): String = "save"
    }

    /** Pops state pushed by [Save]. */
    data object Restore : DrawOp {
        override fun bounds(): Rect? = null

        override fun opName(): String = "restore"
    }

    /** Replaces the current transform. */
    data class SetTransform(
        val transform: Transform,
    ) : DrawOp {
        override fun bounds(): Rect? = null

        override fun opName(): String = "setTransform"
    }

    /** Concatenates: current = current * [transform]. */
    data class ConcatTransform(
        val transform: Transform,
    ) : DrawOp {
        override fun bounds(): Rect? = null

        override fun opName(): String = "concatTransform"
    }

    /** Clips to a rect. */
    data class ClipRect(
        val rect: Rect,
        val op: ClipOp = ClipOp.Intersect,
    ) : DrawOp {
        override fun bounds(): Rect = rect

        override fun opName(): String = "clipRect"
    }

    /** Clips to a rounded rect. */
    data class ClipRRect(
        val rect: Rect,
        val radiusX: Double,
        val radiusY: Double,
        val op: ClipOp = ClipOp.Intersect,
    ) : DrawOp {
        override fun bounds(): Rect = rect

        override fun opName(): String = "clipRRect"
    }

    /** Clips to a path under [rule]. */
    data class ClipPath(
        val path: Path,
        val rule: FillRule = FillRule.NonZero,
        val op: ClipOp = ClipOp.Intersect,
    ) : DrawOp {
        override fun bounds(): Rect = path.bounds()

        override fun opName(): String = "clipPath"
    }

    /** Fills a path. [shadow] is drawn first, behind the fill. */
    data class FillPath(
        val path: Path,
        val paint: Paint,
        val rule: FillRule = FillRule.NonZero,
        val shadow: Shadow? = null,
    ) : DrawOp {
        override fun bounds(): Rect = inflateForShadow(path.bounds(), shadow)

        override fun opName(): String = "fillPath"
    }

    /** Strokes a path. */
    data class StrokePath(
        val path: Path,
        val paint: Paint,
    ) : DrawOp {
        override fun bounds(): Rect = path.bounds().inflate(paint.stroke.width)

        override fun opName(): String = "strokePath"
    }

    /** Fills a rect. */
    data class FillRect(
        val rect: Rect,
        val paint: Paint,
        val shadow: Shadow? = null,
    ) : DrawOp {
        override fun bounds(): Rect = inflateForShadow(rect, shadow)

        override fun opName(): String = "fillRect"
    }

    /** Strokes a rect. */
    data class StrokeRect(
        val rect: Rect,
        val paint: Paint,
    ) : DrawOp {
        override fun bounds(): Rect = rect.inflate(paint.stroke.width)

        override fun opName(): String = "strokeRect"
    }

    /** Fills a rounded rect (card body). */
    data class FillRRect(
        val rect: Rect,
        val radiusX: Double,
        val radiusY: Double,
        val paint: Paint,
        val shadow: Shadow? = null,
    ) : DrawOp {
        override fun bounds(): Rect = inflateForShadow(rect, shadow)

        override fun opName(): String = "fillRRect"
    }

    /** Strokes a rounded rect. */
    data class StrokeRRect(
        val rect: Rect,
        val radiusX: Double,
        val radiusY: Double,
        val paint: Paint,
    ) : DrawOp {
        override fun bounds(): Rect = rect.inflate(paint.stroke.width)

        override fun opName(): String = "strokeRRect"
    }

    /** Fills a circle. */
    data class FillCircle(
        val center: Vec2,
        val radius: Double,
        val paint: Paint,
        val shadow: Shadow? = null,
    ) : DrawOp {
        override fun bounds(): Rect =
            inflateForShadow(
                Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius),
                shadow,
            )

        override fun opName(): String = "fillCircle"
    }

    /** Strokes a circle. */
    data class StrokeCircle(
        val center: Vec2,
        val radius: Double,
        val paint: Paint,
    ) : DrawOp {
        override fun bounds(): Rect =
            Rect(
                center.x - radius,
                center.y - radius,
                center.x + radius,
                center.y + radius,
            ).inflate(paint.stroke.width)

        override fun opName(): String = "strokeCircle"
    }

    /** Strokes an ellipse. */
    data class StrokeEllipse(
        val center: Vec2,
        val radiusX: Double,
        val radiusY: Double,
        val paint: Paint,
    ) : DrawOp {
        override fun bounds(): Rect =
            Rect(
                center.x - radiusX,
                center.y - radiusY,
                center.x + radiusX,
                center.y + radiusY,
            ).inflate(paint.stroke.width)

        override fun opName(): String = "strokeEllipse"
    }

    /** Fills an ellipse. */
    data class FillEllipse(
        val center: Vec2,
        val radiusX: Double,
        val radiusY: Double,
        val paint: Paint,
        val shadow: Shadow? = null,
    ) : DrawOp {
        override fun bounds(): Rect =
            inflateForShadow(
                Rect(center.x - radiusX, center.y - radiusY, center.x + radiusX, center.y + radiusY),
                shadow,
            )

        override fun opName(): String = "fillEllipse"
    }

    /** Draws a straight segment with stroke paint. */
    data class DrawLine(
        val from: Vec2,
        val to: Vec2,
        val paint: Paint,
    ) : DrawOp {
        override fun bounds(): Rect = Rect.bounding(listOf(from, to)).inflate(paint.stroke.width)

        override fun opName(): String = "drawLine"
    }

    /** Draws connected segments (polyline), optionally closed. */
    data class DrawPolyline(
        val points: List<Vec2>,
        val paint: Paint,
        val closed: Boolean = false,
    ) : DrawOp {
        override fun bounds(): Rect = Rect.bounding(points).inflate(paint.stroke.width)

        override fun opName(): String = "drawPolyline"
    }

    /**
     * Draws [image] into [destRect]; [srcRect] selects a sub-rectangle of the
     * image in pixel coordinates (null = whole image).
     */
    class DrawImage(
        val image: PixelBuffer,
        val destRect: Rect,
        val srcRect: Rect? = null,
        val alpha: Double = 1.0,
        val blendMode: BlendMode = BlendMode.Normal,
        val filterQuality: FilterQuality = FilterQuality.Low,
        val shadow: Shadow? = null,
    ) : DrawOp {
        override fun bounds(): Rect = inflateForShadow(destRect, shadow)

        override fun opName(): String = "drawImage"

        override fun equals(other: Any?): Boolean =
            other is DrawImage &&
                image.contentEquals(other.image) &&
                destRect == other.destRect &&
                srcRect == other.srcRect &&
                alpha == other.alpha &&
                blendMode == other.blendMode &&
                filterQuality == other.filterQuality &&
                shadow == other.shadow

        override fun hashCode(): Int {
            var result = image.checksum().hashCode()
            result = 31 * result + destRect.hashCode()
            result = 31 * result + (srcRect?.hashCode() ?: 0)
            result = 31 * result + alpha.hashCode()
            result = 31 * result + blendMode.hashCode()
            return result
        }
    }

    /**
     * Draws [text] with its baseline start at [origin]. Multi-line text is
     * split on '\n' by the rasterizer using [style] line height. [maxWidth]
     * (when set) wraps words and ellipsizes overflow per [maxLines].
     */
    data class DrawText(
        val text: String,
        val origin: Vec2,
        val style: TextStyle,
        val paint: Paint,
        val maxWidth: Double? = null,
        val maxLines: Int = Int.MAX_VALUE,
    ) : DrawOp {
        override fun bounds(): Rect {
            val layout = TextLayout.layout(text, style, maxWidth, maxLines)
            val width = maxWidth ?: layout.width
            val left =
                when (style.align) {
                    TextAlign.Left, TextAlign.Justify -> origin.x
                    TextAlign.Center -> origin.x - width / 2.0
                    TextAlign.Right -> origin.x - width
                }
            return Rect(
                left,
                origin.y - style.fontSize,
                left + width,
                origin.y - style.fontSize + layout.height,
            )
        }

        override fun opName(): String = "drawText"
    }

    /** Fills the current clip with a color (backgrounds, flashes). */
    data class DrawColor(
        val color: ArgbColor,
        val blendMode: BlendMode = BlendMode.Normal,
    ) : DrawOp {
        override fun bounds(): Rect? = null

        override fun opName(): String = "drawColor"
    }

    /**
     * Begins an offscreen layer: subsequent ops render into a transparent
     * buffer; [EndAlphaLayer] composites it with [alpha] and [blendMode].
     * [bounds] hints the needed size (null = full canvas).
     */
    data class BeginAlphaLayer(
        val bounds: Rect? = null,
        val alpha: Double = 1.0,
        val blendMode: BlendMode = BlendMode.Normal,
    ) : DrawOp {
        override fun bounds(): Rect? = bounds

        override fun opName(): String = "beginAlphaLayer"
    }

    /** Ends the innermost [BeginAlphaLayer]. */
    data object EndAlphaLayer : DrawOp {
        override fun bounds(): Rect? = null

        override fun opName(): String = "endAlphaLayer"
    }

    /**
     * Applies an effect to the backdrop already drawn, inside the current
     * clip intersected with [bounds] (null = clip). Adjustment layers lower
     * to this op; it is the only op that reads the destination.
     */
    data class ApplyBackdropEffect(
        val kind: BackdropEffectKind,
        val amount: Double,
        val bounds: Rect? = null,
        val colorMatrix: ColorMatrix? = null,
    ) : DrawOp {
        override fun bounds(): Rect? = bounds

        override fun opName(): String = "applyBackdropEffect"

        override fun equals(other: Any?): Boolean =
            other is ApplyBackdropEffect &&
                kind == other.kind &&
                amount == other.amount &&
                bounds == other.bounds &&
                colorMatrix == other.colorMatrix

        override fun hashCode(): Int {
            var result = kind.hashCode()
            result = 31 * result + amount.hashCode()
            result = 31 * result + (bounds?.hashCode() ?: 0)
            return result
        }
    }
}

private fun inflateForShadow(
    rect: Rect,
    shadow: Shadow?,
): Rect {
    if (shadow == null || rect.isEmpty()) return rect
    val shadowRect = rect.offset(shadow.offset).inflate(shadow.spread())
    return rect.union(shadowRect)
}

/** A validation problem in a display list, located by op index. */
data class DisplayListError(
    val opIndex: Int,
    val message: String,
)

/**
 * Immutable ordered op list. The unit of caching, hashing, benching and
 * tile partitioning; two lists with equal canonical form render identically
 * on any conforming rasterizer.
 */
class DisplayList(
    val ops: List<DrawOp>,
) {
    /** Number of ops. */
    val size: Int get() = ops.size

    /** True when there are no ops. */
    fun isEmpty(): Boolean = ops.isEmpty()

    /** Op counts by [DrawOp.opName]. */
    fun opCounts(): Map<String, Int> = ops.groupingBy { it.opName() }.eachCount()

    /** Union of all op bounds (state ops ignored); EMPTY when unbounded/empty. */
    fun bounds(): Rect {
        var result = Rect.EMPTY
        var any = false
        for (op in ops) {
            val b = op.bounds() ?: continue
            if (b.isEmpty()) continue
            result = if (any) result.union(b) else b
            any = true
        }
        return result
    }

    /** True when any op reads the backdrop (adjustment effect). */
    fun readsBackdrop(): Boolean = ops.any { it is DrawOp.ApplyBackdropEffect }

    /** Maximum Save/alpha-layer nesting depth. */
    fun maxNestingDepth(): Int {
        var depth = 0
        var maxDepth = 0
        for (op in ops) {
            when (op) {
                DrawOp.Save, is DrawOp.BeginAlphaLayer -> {
                    depth++
                    if (depth > maxDepth) maxDepth = depth
                }
                DrawOp.Restore, DrawOp.EndAlphaLayer -> depth--
                else -> Unit
            }
        }
        return maxDepth
    }

    /**
     * Structural validation: balanced Save/Restore and alpha layers, finite
     * coordinates, valid paints/brushes, positive radii/sizes, text limits.
     */
    fun validate(): List<DisplayListError> {
        val errors = mutableListOf<DisplayListError>()
        var saveDepth = 0
        var layerDepth = 0
        ops.forEachIndexed { index, op ->
            fun err(message: String) {
                errors.add(DisplayListError(index, message))
            }
            when (op) {
                DrawOp.Save -> saveDepth++
                DrawOp.Restore -> {
                    saveDepth--
                    if (saveDepth < 0) err("restore without matching save")
                }
                is DrawOp.BeginAlphaLayer -> {
                    layerDepth++
                    if (op.alpha !in 0.0..1.0) err("alpha layer alpha out of range: ${op.alpha}")
                }
                DrawOp.EndAlphaLayer -> {
                    layerDepth--
                    if (layerDepth < 0) err("endAlphaLayer without beginAlphaLayer")
                }
                is DrawOp.FillPath -> {
                    if (!op.path.hasFiniteCoordinates()) err("fillPath has non-finite coordinates")
                    op.paint.validate().forEach { err("fillPath paint: $it") }
                }
                is DrawOp.StrokePath -> {
                    if (!op.path.hasFiniteCoordinates()) err("strokePath has non-finite coordinates")
                    op.paint.validate().forEach { err("strokePath paint: $it") }
                }
                is DrawOp.ClipPath -> {
                    if (!op.path.hasFiniteCoordinates()) err("clipPath has non-finite coordinates")
                    if (op.path.isEmpty()) err("clipPath is empty; everything will be clipped away")
                }
                is DrawOp.FillCircle -> if (op.radius < 0.0) err("fillCircle radius < 0")
                is DrawOp.StrokeCircle -> if (op.radius < 0.0) err("strokeCircle radius < 0")
                is DrawOp.FillEllipse -> {
                    if (op.radiusX < 0.0 || op.radiusY < 0.0) err("fillEllipse radius < 0")
                }
                is DrawOp.StrokeEllipse -> {
                    if (op.radiusX < 0.0 || op.radiusY < 0.0) err("strokeEllipse radius < 0")
                }
                is DrawOp.FillRRect -> {
                    if (op.radiusX < 0.0 || op.radiusY < 0.0) err("fillRRect radius < 0")
                    op.paint.validate().forEach { err("fillRRect paint: $it") }
                }
                is DrawOp.DrawImage -> {
                    if (op.destRect.isEmpty()) err("drawImage destRect is empty")
                    if (op.alpha !in 0.0..1.0) err("drawImage alpha out of range")
                    val src = op.srcRect
                    if (src != null &&
                        (
                            src.left < 0.0 ||
                                src.top < 0.0 ||
                                src.right > op.image.width ||
                                src.bottom > op.image.height
                        )
                    ) {
                        err("drawImage srcRect outside image")
                    }
                }
                is DrawOp.DrawText -> {
                    if (op.maxWidth != null && op.maxWidth <= 0.0) err("drawText maxWidth <= 0")
                    if (op.maxLines <= 0) err("drawText maxLines <= 0")
                    op.paint.validate().forEach { err("drawText paint: $it") }
                }
                is DrawOp.DrawPolyline -> {
                    if (op.points.size < 2) err("drawPolyline needs at least 2 points")
                    if (op.points.any { !it.isFinite() }) err("drawPolyline has non-finite points")
                }
                is DrawOp.ApplyBackdropEffect -> {
                    if (op.kind == BackdropEffectKind.ColorMatrix && op.colorMatrix == null) {
                        err("backdrop colorMatrix effect without a matrix")
                    }
                    if (!op.amount.isFinite()) err("backdrop effect amount is not finite")
                }
                else -> Unit
            }
        }
        if (saveDepth != 0) {
            errors.add(DisplayListError(ops.size, "unbalanced save/restore: depth $saveDepth"))
        }
        if (layerDepth != 0) {
            errors.add(DisplayListError(ops.size, "unbalanced alpha layers: depth $layerDepth"))
        }
        return errors
    }

    /** True when [validate] finds nothing. */
    fun isValid(): Boolean = validate().isEmpty()

    /**
     * Canonical text form: one op per line, numbers at fixed precision.
     * Used for hashing and golden-file tests; not a storage format.
     */
    fun canonicalForm(): String {
        val sb = StringBuilder()
        for (op in ops) {
            sb.append(op.opName())
            sb.append(' ')
            sb.append(describeOp(op))
            sb.append('\n')
        }
        return sb.toString()
    }

    /** Stable FNV-1a hash of the canonical form. */
    fun stableHash(): Long {
        var hash = -3750763034362895579L
        for (ch in canonicalForm()) {
            hash = hash xor ch.code.toLong()
            hash *= 1099511628211L
        }
        return hash
    }

    /**
     * Semantics-preserving cleanup for a [viewport] in user space:
     * drops drawing ops fully outside (accounting for the transform stack is
     * the caller's job; this uses op bounds as-is), removes empty
     * save/restore pairs and zero-alpha layers' contents are kept (they may
     * matter for backdrop reads, so only state pairs collapse).
     */
    fun optimized(viewport: Rect? = null): DisplayList {
        val kept = mutableListOf<DrawOp>()
        for (op in ops) {
            val b = op.bounds()
            val isDrawing =
                op !is DrawOp.Save &&
                    op !is DrawOp.Restore &&
                    op !is DrawOp.SetTransform &&
                    op !is DrawOp.ConcatTransform &&
                    op !is DrawOp.ClipRect &&
                    op !is DrawOp.ClipRRect &&
                    op !is DrawOp.ClipPath &&
                    op !is DrawOp.BeginAlphaLayer &&
                    op !is DrawOp.EndAlphaLayer &&
                    op !is DrawOp.DrawColor &&
                    op !is DrawOp.ApplyBackdropEffect
            if (viewport != null && isDrawing && b != null && !b.intersects(viewport)) {
                continue
            }
            kept.add(op)
        }
        // Collapse adjacent empty save/restore and identity concats.
        val collapsed = mutableListOf<DrawOp>()
        for (op in kept) {
            if (op is DrawOp.ConcatTransform && op.transform.isIdentity()) continue
            if (op == DrawOp.Restore && collapsed.lastOrNull() == DrawOp.Save) {
                collapsed.removeAt(collapsed.size - 1)
                continue
            }
            collapsed.add(op)
        }
        return DisplayList(collapsed)
    }

    /** This list followed by [other]. */
    operator fun plus(other: DisplayList): DisplayList = DisplayList(ops + other.ops)

    override fun equals(other: Any?): Boolean = other is DisplayList && ops == other.ops

    override fun hashCode(): Int = ops.hashCode()

    override fun toString(): String = "DisplayList(${ops.size} ops)"

    companion object {
        val EMPTY = DisplayList(emptyList())

        /** Builds a list with the DSL builder. */
        fun build(block: DisplayListBuilder.() -> Unit): DisplayList {
            val builder = DisplayListBuilder()
            builder.block()
            return builder.build()
        }
    }
}

private fun fmt(value: Double): String {
    val scaled = kotlin.math.round(value * 10000.0) / 10000.0
    return scaled.toString()
}

private fun fmtRect(rect: Rect): String = "[${fmt(rect.left)},${fmt(rect.top)},${fmt(rect.right)},${fmt(rect.bottom)}]"

private fun fmtVec(v: Vec2): String = "(${fmt(v.x)},${fmt(v.y)})"

private fun fmtBrush(brush: Brush): String =
    when (brush) {
        is Brush.Solid -> "solid${brush.color.toHexString()}"
        is Brush.LinearGradient ->
            "linear${fmtVec(brush.start)}->${fmtVec(brush.end)}" +
                brush.stops.joinToString(",", "[", "]") { "${fmt(it.offset)}:${it.color.toHexString()}" } +
                brush.tileMode.name
        is Brush.RadialGradient ->
            "radial${fmtVec(brush.center)}r=${fmt(brush.radius)}" +
                brush.stops.joinToString(",", "[", "]") { "${fmt(it.offset)}:${it.color.toHexString()}" } +
                brush.tileMode.name
        is Brush.SweepGradient ->
            "sweep${fmtVec(brush.center)}a=${fmt(brush.startAngle)}" +
                brush.stops.joinToString(",", "[", "]") { "${fmt(it.offset)}:${it.color.toHexString()}" }
        is Brush.Pattern -> "pattern${brush.image.width}x${brush.image.height}#${brush.image.checksum()}"
        is Brush.AlphaBrush -> "alpha(${fmt(brush.factor)},${fmtBrush(brush.inner)})"
        is Brush.TransformedBrush -> "xform(${fmtTransform(brush.transform)},${fmtBrush(brush.inner)})"
    }

private fun fmtTransform(t: Transform): String = "(${fmt(t.a)},${fmt(t.b)},${fmt(t.c)},${fmt(t.d)},${fmt(t.e)},${fmt(t.f)})"

private fun fmtPaint(paint: Paint): String =
    "${fmtBrush(paint.brush)} style=${paint.style} alpha=${fmt(paint.alpha)} " +
        "blend=${paint.blendMode} strokeW=${fmt(paint.stroke.width)} " +
        "cap=${paint.stroke.cap} join=${paint.stroke.join} " +
        "dash=${paint.stroke.dashPattern.joinToString(",") { fmt(it) }}"

private fun fmtPath(path: Path): String =
    path.commands.joinToString(";") { cmd ->
        when (cmd) {
            is PathCommand.MoveTo -> "M${fmtVec(cmd.point)}"
            is PathCommand.LineTo -> "L${fmtVec(cmd.point)}"
            is PathCommand.QuadTo -> "Q${fmtVec(cmd.control)}${fmtVec(cmd.end)}"
            is PathCommand.CubicTo -> "C${fmtVec(cmd.control1)}${fmtVec(cmd.control2)}${fmtVec(cmd.end)}"
            is PathCommand.ArcTo ->
                "A${fmtVec(cmd.center)}r=${fmt(cmd.radius)}a=${fmt(cmd.startAngle)}s=${fmt(cmd.sweepAngle)}"
            PathCommand.Close -> "Z"
        }
    }

private fun fmtShadow(shadow: Shadow?): String =
    if (shadow == null) "" else " shadow=${fmtVec(shadow.offset)} blur=${fmt(shadow.blurRadius)} ${shadow.color.toHexString()}"

private fun describeOp(op: DrawOp): String =
    when (op) {
        DrawOp.Save -> ""
        DrawOp.Restore -> ""
        DrawOp.EndAlphaLayer -> ""
        is DrawOp.SetTransform -> fmtTransform(op.transform)
        is DrawOp.ConcatTransform -> fmtTransform(op.transform)
        is DrawOp.ClipRect -> "${fmtRect(op.rect)} ${op.op}"
        is DrawOp.ClipRRect -> "${fmtRect(op.rect)} r=(${fmt(op.radiusX)},${fmt(op.radiusY)}) ${op.op}"
        is DrawOp.ClipPath -> "${fmtPath(op.path)} ${op.rule} ${op.op}"
        is DrawOp.FillPath -> "${fmtPath(op.path)} ${op.rule} ${fmtPaint(op.paint)}${fmtShadow(op.shadow)}"
        is DrawOp.StrokePath -> "${fmtPath(op.path)} ${fmtPaint(op.paint)}"
        is DrawOp.FillRect -> "${fmtRect(op.rect)} ${fmtPaint(op.paint)}${fmtShadow(op.shadow)}"
        is DrawOp.StrokeRect -> "${fmtRect(op.rect)} ${fmtPaint(op.paint)}"
        is DrawOp.FillRRect ->
            "${fmtRect(op.rect)} r=(${fmt(op.radiusX)},${fmt(op.radiusY)}) ${fmtPaint(op.paint)}${fmtShadow(op.shadow)}"
        is DrawOp.StrokeRRect ->
            "${fmtRect(op.rect)} r=(${fmt(op.radiusX)},${fmt(op.radiusY)}) ${fmtPaint(op.paint)}"
        is DrawOp.FillCircle ->
            "${fmtVec(op.center)} r=${fmt(op.radius)} ${fmtPaint(op.paint)}${fmtShadow(op.shadow)}"
        is DrawOp.StrokeCircle -> "${fmtVec(op.center)} r=${fmt(op.radius)} ${fmtPaint(op.paint)}"
        is DrawOp.FillEllipse ->
            "${fmtVec(op.center)} r=(${fmt(op.radiusX)},${fmt(op.radiusY)}) ${fmtPaint(op.paint)}${fmtShadow(op.shadow)}"
        is DrawOp.StrokeEllipse ->
            "${fmtVec(op.center)} r=(${fmt(op.radiusX)},${fmt(op.radiusY)}) ${fmtPaint(op.paint)}"
        is DrawOp.DrawLine -> "${fmtVec(op.from)}->${fmtVec(op.to)} ${fmtPaint(op.paint)}"
        is DrawOp.DrawPolyline ->
            op.points.joinToString(",") { fmtVec(it) } + " closed=${op.closed} " + fmtPaint(op.paint)
        is DrawOp.DrawImage ->
            "img${op.image.width}x${op.image.height}#${op.image.checksum()} dst=${fmtRect(op.destRect)} " +
                "src=${op.srcRect?.let { fmtRect(it) } ?: "all"} alpha=${fmt(op.alpha)} " +
                "blend=${op.blendMode} filter=${op.filterQuality}${fmtShadow(op.shadow)}"
        is DrawOp.DrawText ->
            "\"${op.text.replace("\n", "\\n")}\" at=${fmtVec(op.origin)} size=${fmt(op.style.fontSize)} " +
                "family=${op.style.fontFamily} weight=${op.style.weight} align=${op.style.align} " +
                "maxW=${op.maxWidth?.let { fmt(it) } ?: "-"} maxLines=${op.maxLines} ${fmtPaint(op.paint)}"
        is DrawOp.DrawColor -> "${op.color.toHexString()} ${op.blendMode}"
        is DrawOp.BeginAlphaLayer ->
            "bounds=${op.bounds?.let { fmtRect(it) } ?: "full"} alpha=${fmt(op.alpha)} blend=${op.blendMode}"
        is DrawOp.ApplyBackdropEffect ->
            "${op.kind} amount=${fmt(op.amount)} bounds=${op.bounds?.let { fmtRect(it) } ?: "clip"}"
    }

/** DSL builder mirroring the op set; tracks nesting for early errors. */
class DisplayListBuilder {
    private val ops = mutableListOf<DrawOp>()

    /** Appends a raw op. */
    fun op(op: DrawOp): DisplayListBuilder = apply { ops.add(op) }

    /** Save state. */
    fun save(): DisplayListBuilder = op(DrawOp.Save)

    /** Restore state. */
    fun restore(): DisplayListBuilder = op(DrawOp.Restore)

    /** Runs [block] inside save/restore. */
    fun withSave(block: DisplayListBuilder.() -> Unit): DisplayListBuilder =
        apply {
            save()
            block()
            restore()
        }

    /** Sets the transform. */
    fun setTransform(transform: Transform): DisplayListBuilder = op(DrawOp.SetTransform(transform))

    /** Concatenates a transform. */
    fun concat(transform: Transform): DisplayListBuilder = op(DrawOp.ConcatTransform(transform))

    /** Translates. */
    fun translate(
        dx: Double,
        dy: Double,
    ): DisplayListBuilder = concat(Transform.translate(dx, dy))

    /** Scales. */
    fun scale(
        sx: Double,
        sy: Double,
    ): DisplayListBuilder = concat(Transform.scale(sx, sy))

    /** Rotates (radians). */
    fun rotate(radians: Double): DisplayListBuilder = concat(Transform.rotate(radians))

    /** Clips to a rect. */
    fun clipRect(
        rect: Rect,
        op: ClipOp = ClipOp.Intersect,
    ): DisplayListBuilder = op(DrawOp.ClipRect(rect, op))

    /** Clips to a path. */
    fun clipPath(
        path: Path,
        rule: FillRule = FillRule.NonZero,
    ): DisplayListBuilder = op(DrawOp.ClipPath(path, rule))

    /** Fills a path. */
    fun fillPath(
        path: Path,
        paint: Paint,
        shadow: Shadow? = null,
    ): DisplayListBuilder = op(DrawOp.FillPath(path, paint, shadow = shadow))

    /** Strokes a path. */
    fun strokePath(
        path: Path,
        paint: Paint,
    ): DisplayListBuilder = op(DrawOp.StrokePath(path, paint))

    /** Fills a rect with a color. */
    fun fillRect(
        rect: Rect,
        color: ArgbColor,
    ): DisplayListBuilder = op(DrawOp.FillRect(rect, Paint.fill(color)))

    /** Fills a rect with a paint. */
    fun fillRect(
        rect: Rect,
        paint: Paint,
        shadow: Shadow? = null,
    ): DisplayListBuilder = op(DrawOp.FillRect(rect, paint, shadow))

    /** Fills a rounded rect. */
    fun fillRRect(
        rect: Rect,
        radius: Double,
        paint: Paint,
        shadow: Shadow? = null,
    ): DisplayListBuilder = op(DrawOp.FillRRect(rect, radius, radius, paint, shadow))

    /** Strokes a rounded rect. */
    fun strokeRRect(
        rect: Rect,
        radius: Double,
        paint: Paint,
    ): DisplayListBuilder = op(DrawOp.StrokeRRect(rect, radius, radius, paint))

    /** Fills a circle. */
    fun fillCircle(
        center: Vec2,
        radius: Double,
        paint: Paint,
    ): DisplayListBuilder = op(DrawOp.FillCircle(center, radius, paint))

    /** Draws a line. */
    fun line(
        from: Vec2,
        to: Vec2,
        paint: Paint,
    ): DisplayListBuilder = op(DrawOp.DrawLine(from, to, paint))

    /** Draws an image into [dest]. */
    fun image(
        image: PixelBuffer,
        dest: Rect,
        alpha: Double = 1.0,
    ): DisplayListBuilder = op(DrawOp.DrawImage(image, dest, alpha = alpha))

    /** Draws text at a baseline origin. */
    fun text(
        text: String,
        origin: Vec2,
        style: TextStyle,
        paint: Paint,
    ): DisplayListBuilder = op(DrawOp.DrawText(text, origin, style, paint))

    /** Fills the clip with a color. */
    fun drawColor(
        color: ArgbColor,
        blendMode: BlendMode = BlendMode.Normal,
    ): DisplayListBuilder = op(DrawOp.DrawColor(color, blendMode))

    /** Runs [block] inside an alpha layer. */
    fun alphaLayer(
        alpha: Double,
        blendMode: BlendMode = BlendMode.Normal,
        bounds: Rect? = null,
        block: DisplayListBuilder.() -> Unit,
    ): DisplayListBuilder =
        apply {
            op(DrawOp.BeginAlphaLayer(bounds, alpha, blendMode))
            block()
            op(DrawOp.EndAlphaLayer)
        }

    /** Number of ops so far. */
    fun opCount(): Int = ops.size

    /** Builds the immutable list. */
    fun build(): DisplayList = DisplayList(ops.toList())
}
