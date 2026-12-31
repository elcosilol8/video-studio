package com.rotalex.videostudio.core.engine.lottie

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * 2D affine matrix in column-vector convention:
 * x' = a*x + c*y + tx, y' = b*x + d*y + ty.
 * [times] composes so that `outer * inner` applies `inner` first.
 */
public data class Affine2D(
    public val a: Double,
    public val b: Double,
    public val c: Double,
    public val d: Double,
    public val tx: Double,
    public val ty: Double,
) {
    public operator fun times(other: Affine2D): Affine2D =
        Affine2D(
            a = a * other.a + c * other.b,
            b = b * other.a + d * other.b,
            c = a * other.c + c * other.d,
            d = b * other.c + d * other.d,
            tx = a * other.tx + c * other.ty + tx,
            ty = b * other.tx + d * other.ty + ty,
        )

    public fun transformPoint(
        x: Double,
        y: Double,
    ): Pair<Double, Double> = (a * x + c * y + tx) to (b * x + d * y + ty)

    public fun transformVector(
        x: Double,
        y: Double,
    ): Pair<Double, Double> = (a * x + c * y) to (b * x + d * y)

    public val determinant: Double get() = a * d - b * c

    public fun inverse(): Affine2D? {
        val det = determinant
        if (det == 0.0 || !det.isFinite()) return null
        val invA = d / det
        val invB = -b / det
        val invC = -c / det
        val invD = a / det
        return Affine2D(
            invA,
            invB,
            invC,
            invD,
            -(invA * tx + invC * ty),
            -(invB * tx + invD * ty),
        )
    }

    /** Uniform scale factor implied by the matrix (geometric mean of axes). */
    public fun scaleFactor(): Double {
        val sx = kotlin.math.sqrt(a * a + b * b)
        val sy = kotlin.math.sqrt(c * c + d * d)
        return kotlin.math.sqrt(sx * sy)
    }

    public fun isIdentity(epsilon: Double = 1e-9): Boolean =
        kotlin.math.abs(a - 1) < epsilon &&
            kotlin.math.abs(d - 1) < epsilon &&
            kotlin.math.abs(b) < epsilon &&
            kotlin.math.abs(c) < epsilon &&
            kotlin.math.abs(tx) < epsilon &&
            kotlin.math.abs(ty) < epsilon

    public companion object {
        public val IDENTITY: Affine2D = Affine2D(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        public fun translation(
            x: Double,
            y: Double,
        ): Affine2D = Affine2D(1.0, 0.0, 0.0, 1.0, x, y)

        public fun scaling(
            x: Double,
            y: Double,
        ): Affine2D = Affine2D(x, 0.0, 0.0, y, 0.0, 0.0)

        public fun rotationDegrees(degrees: Double): Affine2D {
            val rad = Math.toRadians(degrees)
            val cos = cos(rad)
            val sin = sin(rad)
            return Affine2D(cos, sin, -sin, cos, 0.0, 0.0)
        }

        public fun skewDegrees(
            skew: Double,
            axisDegrees: Double,
        ): Affine2D {
            if (skew == 0.0) return IDENTITY
            val axis = Math.toRadians(axisDegrees)
            val shear = tan(Math.toRadians(skew))
            val rotate = Affine2D(cos(axis), sin(axis), -sin(axis), cos(axis), 0.0, 0.0)
            val shearMatrix = Affine2D(1.0, 0.0, shear, 1.0, 0.0, 0.0)
            return rotate * shearMatrix * rotate.inverse()!!
        }
    }
}

/** Evaluated transform of one layer/shape at one frame. */
public data class EvaluatedTransform(
    public val matrix: Affine2D,
    public val opacity: Double,
    public val position: Pair<Double, Double>,
    public val anchor: Pair<Double, Double>,
    public val scalePercent: Pair<Double, Double>,
    public val rotationDegrees: Double,
)

/** Evaluates a [LottieTransform] at [frame] into a matrix plus opacity. */
public fun LottieTransform.evaluate(frame: Double): EvaluatedTransform {
    val anchor = anchor.vec2At(frame)
    val position =
        if (hasSplitPosition) {
            positionX!!.scalarAt(frame) to positionY!!.scalarAt(frame)
        } else {
            position.vec2At(frame)
        }
    val scale = scale.vec2At(frame)
    val rotation = rotation.scalarAt(frame)
    val matrix =
        Affine2D.translation(position.first, position.second) *
            Affine2D.rotationDegrees(rotation) *
            Affine2D.skewDegrees(skew.scalarAt(frame), skewAxis.scalarAt(frame)) *
            Affine2D.scaling(scale.first / 100.0, scale.second / 100.0) *
            Affine2D.translation(-anchor.first, -anchor.second)
    return EvaluatedTransform(
        matrix = matrix,
        opacity = percentToFactor(opacity.scalarAt(frame, 100.0)),
        position = position,
        anchor = anchor,
        scalePercent = scale,
        rotationDegrees = rotation,
    )
}

/** One drawable produced by evaluating a shape group at a frame. */
public sealed interface LottieDrawCommand {
    public val matrix: Affine2D
    public val opacity: Double
    public val blendMode: LottieBlendMode

    /** Filled path (solid or gradient). */
    public data class FillPath(
        override val matrix: Affine2D,
        override val opacity: Double,
        override val blendMode: LottieBlendMode,
        public val path: BezierPath,
        public val color: LottieColor?,
        public val gradient: LottieGradient?,
        public val gradientStart: Pair<Double, Double>,
        public val gradientEnd: Pair<Double, Double>,
        public val fillRule: Int,
    ) : LottieDrawCommand

    /** Stroked path with dash pattern already resolved to lengths. */
    public data class StrokePath(
        override val matrix: Affine2D,
        override val opacity: Double,
        override val blendMode: LottieBlendMode,
        public val path: BezierPath,
        public val color: LottieColor?,
        public val gradient: LottieGradient?,
        public val gradientStart: Pair<Double, Double>,
        public val gradientEnd: Pair<Double, Double>,
        public val width: Double,
        public val lineCap: Int,
        public val lineJoin: Int,
        public val miterLimit: Double,
        public val dashPattern: List<Double>,
        public val dashOffset: Double,
    ) : LottieDrawCommand
}

/** Evaluated mask at a frame. */
public data class EvaluatedMask(
    public val mode: MaskMode,
    public val inverted: Boolean,
    public val opacity: Double,
    public val expansion: Double,
    public val path: BezierPath,
)

/** One visible layer resolved at a frame, parents and mattes applied. */
public data class EvaluatedLayer(
    public val layer: LottieLayer,
    public val localFrame: Double,
    public val worldMatrix: Affine2D,
    public val worldOpacity: Double,
    public val drawCommands: List<LottieDrawCommand>,
    public val masks: List<EvaluatedMask>,
    public val matteType: MatteType,
    public val matteLayerIndex: Int?,
)

/** Whole composition resolved at one frame, back-to-front draw order. */
public data class EvaluatedFrame(
    public val frame: Double,
    public val width: Int,
    public val height: Int,
    public val layers: List<EvaluatedLayer>,
) {
    public val drawCommandCount: Int get() = layers.sumOf { it.drawCommands.size }
}

/**
 * Deterministic frame evaluator: composition + frame number in, draw
 * commands out. No clock, no randomness, no retained state between calls,
 * so rendering frame N twice (or out of order, or in parallel chunks)
 * yields identical output — the property the render scheduler relies on.
 */
public class LottieEvaluator(
    private val composition: LottieComposition,
) {
    /** Evaluates [frame] (composition frames; fractional frames allowed). */
    public fun evaluate(frame: Double): EvaluatedFrame {
        val byIndex = composition.layers.associateBy { it.index }
        val resolved = ArrayList<EvaluatedLayer>()
        // Lottie layers are listed front-to-back; draw back-to-front.
        for (layer in composition.layers.asReversed()) {
            if (!layer.isVisibleAt(frame)) continue
            resolved.add(evaluateLayer(layer, frame, byIndex, depth = 0))
        }
        return EvaluatedFrame(frame, composition.width, composition.height, resolved)
    }

    /** Evaluates at [seconds] using the composition frame rate. */
    public fun evaluateAtSeconds(seconds: Double): EvaluatedFrame = evaluate(composition.frameAtSeconds(seconds))

    private fun evaluateLayer(
        layer: LottieLayer,
        compFrame: Double,
        byIndex: Map<Int, LottieLayer>,
        depth: Int,
    ): EvaluatedLayer {
        require(depth <= 64) { "layer parent chain too deep at layer ${layer.index}" }
        val localFrame = layerFrame(layer, compFrame)
        var matrix = layer.transform.evaluate(localFrame).matrix
        var opacity = layer.transform.evaluate(localFrame).opacity
        if (layer.autoOrient) {
            matrix = matrix * autoOrientRotation(layer, localFrame)
        }
        val parent = layer.parentIndex?.let { byIndex[it] }
        if (parent != null) {
            val parentEval = evaluateLayer(parent, compFrame, byIndex, depth + 1)
            matrix = parentEval.worldMatrix * matrix
            opacity *= parentEval.worldOpacity
        }
        val commands = ArrayList<LottieDrawCommand>()
        when (layer.type) {
            LottieLayerType.SHAPE -> {
                for (shape in layer.shapes) {
                    evaluateShape(shape, localFrame, matrix, opacity, commands)
                }
            }
            LottieLayerType.SOLID -> {
                val color = layer.solidColor ?: LottieColor.BLACK
                commands.add(
                    LottieDrawCommand.FillPath(
                        matrix = matrix,
                        opacity = opacity,
                        blendMode = layer.blendMode,
                        path =
                            BezierPath.rectangle(
                                layer.solidWidth / 2.0,
                                layer.solidHeight / 2.0,
                                layer.solidWidth.toDouble(),
                                layer.solidHeight.toDouble(),
                            ),
                        color = color,
                        gradient = null,
                        gradientStart = 0.0 to 0.0,
                        gradientEnd = 0.0 to 0.0,
                        fillRule = 1,
                    ),
                )
            }
            LottieLayerType.PRECOMP -> {
                val asset = layer.assetId?.let { composition.assets[it] }
                if (asset != null) {
                    val assetByIndex = asset.layers.associateBy { it.index }
                    for (child in asset.layers.asReversed()) {
                        if (!child.isVisibleAt(localFrame)) continue
                        val childEval = evaluateLayer(child, localFrame, assetByIndex, depth + 1)
                        for (command in childEval.drawCommands) {
                            commands.add(command.withMatrix(matrix * command.matrix, opacity))
                        }
                    }
                }
            }
            else -> Unit // image/text/null/camera: resolved by other lanes
        }
        val masks =
            layer.masks.map { mask ->
                EvaluatedMask(
                    mode = mask.mode,
                    inverted = mask.inverted,
                    opacity = percentToFactor(mask.opacity.scalarAt(localFrame, 100.0)),
                    expansion = mask.expansion.scalarAt(localFrame),
                    path = mask.path.pathAt(localFrame),
                )
            }
        return EvaluatedLayer(
            layer = layer,
            localFrame = localFrame,
            worldMatrix = matrix,
            worldOpacity = opacity,
            drawCommands = commands,
            masks = masks,
            matteType = layer.matteType,
            matteLayerIndex =
                layer.matteTargetIndex
                    ?: if (layer.matteType != MatteType.NONE) {
                        composition.layers.getOrNull(composition.layers.indexOf(layer) - 1)?.index
                    } else {
                        null
                    },
        )
    }

    /** Local frame honouring stretch and time remap (`tm`, in seconds). */
    public fun layerFrame(
        layer: LottieLayer,
        compFrame: Double,
    ): Double {
        val remap = layer.timeRemap
        if (remap != null) {
            return remap.scalarAt(compFrame) * composition.frameRate
        }
        return layer.localFrame(compFrame)
    }

    private fun autoOrientRotation(
        layer: LottieLayer,
        frame: Double,
    ): Affine2D {
        val epsilon = 0.01
        val before = layer.transform.position.vec2At(frame - epsilon)
        val after = layer.transform.position.vec2At(frame + epsilon)
        val dx = after.first - before.first
        val dy = after.second - before.second
        if (dx == 0.0 && dy == 0.0) return Affine2D.IDENTITY
        return Affine2D.rotationDegrees(Math.toDegrees(kotlin.math.atan2(dy, dx)))
    }

    private fun LottieDrawCommand.withMatrix(
        newMatrix: Affine2D,
        opacityScale: Double,
    ): LottieDrawCommand =
        when (this) {
            is LottieDrawCommand.FillPath ->
                copy(matrix = newMatrix, opacity = opacity * opacityScale)
            is LottieDrawCommand.StrokePath ->
                copy(matrix = newMatrix, opacity = opacity * opacityScale)
        }

    private fun evaluateShape(
        shape: LottieShape,
        frame: Double,
        parentMatrix: Affine2D,
        parentOpacity: Double,
        out: MutableList<LottieDrawCommand>,
    ) {
        if (shape.hidden) return
        when (shape.type) {
            ShapeType.GROUP -> evaluateGroup(shape, frame, parentMatrix, parentOpacity, out)
            else ->
                evaluateGroup(
                    LottieShape(ShapeType.GROUP, children = listOf(shape)),
                    frame,
                    parentMatrix,
                    parentOpacity,
                    out,
                )
        }
    }

    private fun evaluateGroup(
        group: LottieShape,
        frame: Double,
        parentMatrix: Affine2D,
        parentOpacity: Double,
        out: MutableList<LottieDrawCommand>,
    ) {
        var matrix = parentMatrix
        var opacity = parentOpacity
        val transformShape = group.children.firstOrNull { it.type == ShapeType.TRANSFORM }
        val groupTransform = group.transform ?: transformShape?.transform
        if (groupTransform != null) {
            val evaluated = groupTransform.evaluate(frame)
            matrix = parentMatrix * evaluated.matrix
            opacity *= evaluated.opacity
        }
        val paths = ArrayList<BezierPath>()
        val styles = ArrayList<LottieShape>()
        var trim: LottieShape? = null
        var repeater: LottieShape? = null
        var rounded: LottieShape? = null
        for (child in group.children) {
            if (child.hidden) continue
            when (child.type) {
                ShapeType.GROUP -> evaluateGroup(child, frame, matrix, opacity, out)
                ShapeType.PATH -> child.path?.let { paths.add(it.pathAt(frame)) }
                ShapeType.RECT -> paths.add(rectPath(child, frame))
                ShapeType.ELLIPSE -> paths.add(ellipsePath(child, frame))
                ShapeType.POLYSTAR -> paths.add(polystarPath(child, frame))
                ShapeType.FILL, ShapeType.STROKE,
                ShapeType.GRADIENT_FILL, ShapeType.GRADIENT_STROKE,
                -> styles.add(child)
                ShapeType.TRIM -> trim = child
                ShapeType.REPEATER -> repeater = child
                ShapeType.ROUNDED_CORNERS -> rounded = child
                else -> Unit
            }
        }
        var effectivePaths: List<BezierPath> = paths
        rounded?.let { shape ->
            val radius = shape.roundness?.scalarAt(frame) ?: 0.0
            if (radius > 0.0) effectivePaths = effectivePaths.map { roundCorners(it, radius) }
        }
        trim?.let { shape ->
            val start = percentToFactor(shape.trimStart?.scalarAt(frame) ?: 0.0)
            val end = percentToFactor(shape.trimEnd?.scalarAt(frame, 100.0) ?: 100.0)
            val offset = (shape.trimOffset?.scalarAt(frame) ?: 0.0) / 360.0
            effectivePaths = effectivePaths.map { trimPath(it, start, end, offset) }
        }
        val copies =
            repeater
                ?.repeaterCopies
                ?.scalarAt(frame)
                ?.toInt()
                ?.coerceIn(1, 512) ?: 1
        val copyOffset = repeater?.repeaterOffset?.scalarAt(frame) ?: 0.0
        for (copyIndex in 0 until copies) {
            var copyMatrix = matrix
            var copyOpacity = opacity
            if (repeater != null && copyIndex > 0) {
                val step = repeater.repeaterTransform?.evaluate(frame)
                if (step != null) {
                    repeat(copyIndex) {
                        copyMatrix = copyMatrix * step.matrix
                        copyOpacity *= step.opacity
                    }
                }
                if (copyOffset != 0.0) {
                    copyMatrix = copyMatrix *
                        Affine2D.translation(copyOffset * copyIndex, 0.0)
                }
            }
            for (style in styles) {
                val styleOpacity =
                    copyOpacity *
                        percentToFactor(style.opacity?.scalarAt(frame, 100.0) ?: 100.0)
                for (path in effectivePaths) {
                    out.add(styleCommand(style, frame, copyMatrix, styleOpacity, path))
                }
            }
        }
    }

    private fun styleCommand(
        style: LottieShape,
        frame: Double,
        matrix: Affine2D,
        opacity: Double,
        path: BezierPath,
    ): LottieDrawCommand {
        val gradient = style.gradient
        val gradientStart = gradient?.startPoint?.vec2At(frame) ?: (0.0 to 0.0)
        val gradientEnd = gradient?.endPoint?.vec2At(frame) ?: (0.0 to 0.0)
        return when (style.type) {
            ShapeType.STROKE, ShapeType.GRADIENT_STROKE -> {
                var dashPattern = emptyList<Double>()
                var dashOffset = 0.0
                if (style.dashes.isNotEmpty()) {
                    val lengths = ArrayList<Double>()
                    for (dash in style.dashes) {
                        val value = dash.value.scalarAt(frame)
                        when (dash.kind) {
                            "d", "g" -> lengths.add(value)
                            "o" -> dashOffset = value
                        }
                    }
                    dashPattern = lengths
                }
                LottieDrawCommand.StrokePath(
                    matrix = matrix,
                    opacity = opacity,
                    blendMode = style.blendMode,
                    path = path,
                    color = style.color?.colorAt(frame),
                    gradient = gradient,
                    gradientStart = gradientStart,
                    gradientEnd = gradientEnd,
                    width = style.width?.scalarAt(frame) ?: 1.0,
                    lineCap = style.lineCap,
                    lineJoin = style.lineJoin,
                    miterLimit = style.miterLimit,
                    dashPattern = dashPattern,
                    dashOffset = dashOffset,
                )
            }
            else ->
                LottieDrawCommand.FillPath(
                    matrix = matrix,
                    opacity = opacity,
                    blendMode = style.blendMode,
                    path = path,
                    color = style.color?.colorAt(frame),
                    gradient = gradient,
                    gradientStart = gradientStart,
                    gradientEnd = gradientEnd,
                    fillRule = style.fillRule,
                )
        }
    }

    private fun rectPath(
        shape: LottieShape,
        frame: Double,
    ): BezierPath {
        val size = shape.size?.vec2At(frame) ?: (0.0 to 0.0)
        val position = shape.position?.vec2At(frame) ?: (0.0 to 0.0)
        val radius = shape.roundness?.scalarAt(frame) ?: 0.0
        val base = BezierPath.rectangle(position.first, position.second, size.first, size.second)
        return if (radius > 0.0) roundCorners(base, radius) else base
    }

    private fun ellipsePath(
        shape: LottieShape,
        frame: Double,
    ): BezierPath {
        val size = shape.size?.vec2At(frame) ?: (0.0 to 0.0)
        val position = shape.position?.vec2At(frame) ?: (0.0 to 0.0)
        return BezierPath.ellipse(position.first, position.second, size.first, size.second)
    }

    private fun polystarPath(
        shape: LottieShape,
        frame: Double,
    ): BezierPath {
        val points = (shape.points?.scalarAt(frame) ?: 5.0).toInt().coerceIn(3, 128)
        val outer = shape.outerRadius?.scalarAt(frame) ?: 0.0
        val inner = shape.innerRadius?.scalarAt(frame) ?: outer
        val position = shape.position?.vec2At(frame) ?: (0.0 to 0.0)
        val rotation = Math.toRadians(shape.rotation?.scalarAt(frame) ?: 0.0) - Math.PI / 2.0
        val isStar = shape.polystarType == 1
        val vertexCount = if (isStar) points * 2 else points
        val vertices = ArrayList<Pair<Double, Double>>(vertexCount)
        for (i in 0 until vertexCount) {
            val radius = if (isStar && i % 2 == 1) inner else outer
            val angle = rotation + i * 2.0 * Math.PI / vertexCount
            vertices.add(
                (position.first + radius * cos(angle)) to
                    (position.second + radius * sin(angle)),
            )
        }
        val zero = 0.0 to 0.0
        return BezierPath(vertices, List(vertexCount) { zero }, List(vertexCount) { zero }, true)
    }
}
