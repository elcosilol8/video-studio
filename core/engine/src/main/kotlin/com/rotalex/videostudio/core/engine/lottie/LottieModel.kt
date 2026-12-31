package com.rotalex.videostudio.core.engine.lottie

/** Layer kinds defined by the Lottie (Bodymovin) format, by `ty` code. */
public enum class LottieLayerType(
    public val code: Int,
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
    VIDEO(9),
    IMAGE_PLACEHOLDER(10),
    GUIDE(11),
    ADJUSTMENT(12),
    CAMERA(13),
    LIGHT(14),
    DATA(15),
    UNKNOWN(-1),
    ;

    public companion object {
        public fun fromCode(code: Int): LottieLayerType = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** Matte mode (`tt`): how this layer is masked by the layer above it. */
public enum class MatteType(
    public val code: Int,
) {
    NONE(0),
    ALPHA(1),
    ALPHA_INVERTED(2),
    LUMA(3),
    LUMA_INVERTED(4),
    ;

    public companion object {
        public fun fromCode(code: Int): MatteType = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/** Mask mode (`mode` on a mask path). */
public enum class MaskMode(
    public val code: String,
) {
    NONE("n"),
    ADD("a"),
    SUBTRACT("s"),
    INTERSECT("i"),
    LIGHTEN("l"),
    DARKEN("d"),
    DIFFERENCE("f"),
    ;

    public companion object {
        public fun fromCode(code: String): MaskMode = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/** Blend mode (`bm`) shared by layers and shape groups. */
public enum class LottieBlendMode(
    public val code: Int,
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

    public companion object {
        public fun fromCode(code: Int): LottieBlendMode = entries.firstOrNull { it.code == code } ?: NORMAL
    }
}

/**
 * Layer/shape transform (`ks`). Position may be split into [positionX] /
 * [positionY] when the exporter used separate dimensions (`s: true`).
 * Scale and opacity are percentages (100 = identity), rotation is degrees,
 * matching the file format; conversion happens at evaluation time.
 */
public data class LottieTransform(
    public val anchor: AnimatedProperty = AnimatedProperty.static(0.0, 0.0),
    public val position: AnimatedProperty = AnimatedProperty.static(0.0, 0.0),
    public val positionX: AnimatedProperty? = null,
    public val positionY: AnimatedProperty? = null,
    public val scale: AnimatedProperty = AnimatedProperty.static(100.0, 100.0),
    public val rotation: AnimatedProperty = AnimatedProperty.scalar(0.0),
    public val opacity: AnimatedProperty = AnimatedProperty.scalar(100.0),
    public val skew: AnimatedProperty = AnimatedProperty.scalar(0.0),
    public val skewAxis: AnimatedProperty = AnimatedProperty.scalar(0.0),
) {
    public val hasSplitPosition: Boolean get() = positionX != null && positionY != null

    public fun isAnimated(): Boolean =
        listOfNotNull(anchor, position, positionX, positionY, scale, rotation, opacity, skew)
            .any { it.isAnimated() }
}

/** One mask path attached to a layer. */
public data class LottieMask(
    public val name: String,
    public val mode: MaskMode,
    public val inverted: Boolean,
    public val opacity: AnimatedProperty,
    public val expansion: AnimatedProperty,
    public val path: AnimatedPath,
)

/** Animated bezier path property (`sh`): vertices plus in/out tangents. */
public sealed interface AnimatedPath {
    public fun pathAt(frame: Double): BezierPath

    public data class Static(
        public val path: BezierPath,
    ) : AnimatedPath {
        override fun pathAt(frame: Double): BezierPath = path
    }

    public class Keyframed(
        public val keyframes: List<PathKeyframe>,
    ) : AnimatedPath {
        init {
            require(keyframes.isNotEmpty()) { "path track needs keyframes" }
            require(keyframes.zipWithNext().all { (a, b) -> b.time > a.time }) {
                "path keyframe times must increase"
            }
        }

        override fun pathAt(frame: Double): BezierPath {
            if (frame <= keyframes.first().time) return keyframes.first().path
            if (frame >= keyframes.last().time) return keyframes.last().path
            var index = 0
            while (index < keyframes.size - 2 && keyframes[index + 1].time <= frame) index++
            val from = keyframes[index]
            val to = keyframes[index + 1]
            if (from.hold) return from.path
            val linear = (frame - from.time) / (to.time - from.time)
            val easing =
                CubicBezierEasing(
                    from.easingOut.x1,
                    from.easingOut.y1,
                    to.easingIn.x2,
                    to.easingIn.y2,
                )
            return from.path.lerp(to.path, easing.evaluate(linear))
        }
    }
}

/** One keyframe of an [AnimatedPath]. */
public data class PathKeyframe(
    public val time: Double,
    public val path: BezierPath,
    public val easingOut: CubicBezierEasing = CubicBezierEasing.LINEAR,
    public val easingIn: CubicBezierEasing = CubicBezierEasing.LINEAR,
    public val hold: Boolean = false,
)

/**
 * Cubic bezier path: [vertices] with relative [inTangents] / [outTangents]
 * per vertex, exactly as Lottie stores them (`v`, `i`, `o`, `c`).
 */
public data class BezierPath(
    public val vertices: List<Pair<Double, Double>>,
    public val inTangents: List<Pair<Double, Double>>,
    public val outTangents: List<Pair<Double, Double>>,
    public val closed: Boolean,
) {
    init {
        require(vertices.size == inTangents.size && vertices.size == outTangents.size) {
            "path vertices and tangents must have equal length"
        }
    }

    public val isEmpty: Boolean get() = vertices.isEmpty()

    /** Segment count: closed paths wrap from the last vertex to the first. */
    public val segmentCount: Int
        get() =
            if (vertices.size < 2) {
                0
            } else if (closed) {
                vertices.size
            } else {
                vertices.size - 1
            }

    /** Point on segment [segment] at parameter [t] in 0..1. */
    public fun pointOnSegment(
        segment: Int,
        t: Double,
    ): Pair<Double, Double> {
        require(segment in 0 until segmentCount) { "segment $segment out of range" }
        val p0 = vertices[segment]
        val p3 = vertices[(segment + 1) % vertices.size]
        val p1 = (p0.first + outTangents[segment].first) to (p0.second + outTangents[segment].second)
        val next = (segment + 1) % vertices.size
        val p2 = (p3.first + inTangents[next].first) to (p3.second + inTangents[next].second)
        val u = 1.0 - t
        val a = u * u * u
        val b = 3.0 * u * u * t
        val c = 3.0 * u * t * t
        val d = t * t * t
        return (a * p0.first + b * p1.first + c * p2.first + d * p3.first) to
            (a * p0.second + b * p1.second + c * p2.second + d * p3.second)
    }

    /** Tangent direction (not normalised) on segment [segment] at [t]. */
    public fun tangentOnSegment(
        segment: Int,
        t: Double,
    ): Pair<Double, Double> {
        require(segment in 0 until segmentCount) { "segment $segment out of range" }
        val p0 = vertices[segment]
        val next = (segment + 1) % vertices.size
        val p3 = vertices[next]
        val p1 = (p0.first + outTangents[segment].first) to (p0.second + outTangents[segment].second)
        val p2 = (p3.first + inTangents[next].first) to (p3.second + inTangents[next].second)
        val u = 1.0 - t
        val a = 3.0 * u * u
        val b = 6.0 * u * t
        val c = 3.0 * t * t
        return (a * (p1.first - p0.first) + b * (p2.first - p1.first) + c * (p3.first - p2.first)) to
            (a * (p1.second - p0.second) + b * (p2.second - p1.second) + c * (p3.second - p2.second))
    }

    /** Vertex-wise interpolation; mismatched vertex counts snap at t >= 0.5. */
    public fun lerp(
        other: BezierPath,
        t: Double,
    ): BezierPath {
        if (vertices.size != other.vertices.size) return if (t < 0.5) this else other

        fun mix(
            a: List<Pair<Double, Double>>,
            b: List<Pair<Double, Double>>,
        ) = a.zip(b).map { (p, q) -> (p.first + (q.first - p.first) * t) to (p.second + (q.second - p.second) * t) }
        return BezierPath(
            mix(vertices, other.vertices),
            mix(inTangents, other.inTangents),
            mix(outTangents, other.outTangents),
            closed || other.closed,
        )
    }

    /** Axis-aligned bounds of vertices and control points (conservative). */
    public fun bounds(): DoubleArray {
        if (vertices.isEmpty()) return doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE

        fun include(
            x: Double,
            y: Double,
        ) {
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }
        vertices.forEachIndexed { i, v ->
            include(v.first, v.second)
            include(v.first + inTangents[i].first, v.second + inTangents[i].second)
            include(v.first + outTangents[i].first, v.second + outTangents[i].second)
        }
        return doubleArrayOf(minX, minY, maxX, maxY)
    }

    public companion object {
        public val EMPTY: BezierPath = BezierPath(emptyList(), emptyList(), emptyList(), false)

        /** Axis-aligned rectangle path centred at (cx, cy). */
        public fun rectangle(
            cx: Double,
            cy: Double,
            width: Double,
            height: Double,
        ): BezierPath {
            val hw = width / 2.0
            val hh = height / 2.0
            val zero = 0.0 to 0.0
            return BezierPath(
                listOf(cx - hw to cy - hh, cx + hw to cy - hh, cx + hw to cy + hh, cx - hw to cy + hh),
                listOf(zero, zero, zero, zero),
                listOf(zero, zero, zero, zero),
                true,
            )
        }

        /** Ellipse path approximated with four cubic segments (kappa constant). */
        public fun ellipse(
            cx: Double,
            cy: Double,
            width: Double,
            height: Double,
        ): BezierPath {
            val rx = width / 2.0
            val ry = height / 2.0
            val k = 0.5522847498307936
            val vertices = listOf(cx to cy - ry, cx + rx to cy, cx to cy + ry, cx - rx to cy)
            val out = listOf(k * rx to 0.0, 0.0 to k * ry, -k * rx to 0.0, 0.0 to -k * ry)
            val inn = listOf(-k * rx to 0.0, 0.0 to -k * ry, k * rx to 0.0, 0.0 to k * ry)
            return BezierPath(vertices, inn, out, true)
        }
    }
}

/** Shape element kinds inside a shape layer (`ty` on shape items). */
public enum class ShapeType(
    public val code: String,
) {
    GROUP("gr"),
    PATH("sh"),
    RECT("rc"),
    ELLIPSE("el"),
    POLYSTAR("sr"),
    FILL("fl"),
    STROKE("st"),
    GRADIENT_FILL("gf"),
    GRADIENT_STROKE("gs"),
    TRIM("tm"),
    REPEATER("rp"),
    ROUNDED_CORNERS("rd"),
    MERGE("mm"),
    TRANSFORM("tr"),
    UNKNOWN(""),
    ;

    public companion object {
        public fun fromCode(code: String): ShapeType = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** One gradient colour stop: offset 0..1 plus colour. */
public data class GradientStop(
    public val offset: Double,
    public val color: LottieColor,
)

/** Gradient definition (`g`): type 1 = linear, 2 = radial. */
public data class LottieGradient(
    public val type: Int,
    public val stops: List<GradientStop>,
    public val startPoint: AnimatedProperty,
    public val endPoint: AnimatedProperty,
    public val highlightLength: AnimatedProperty? = null,
    public val highlightAngle: AnimatedProperty? = null,
) {
    /** Colour at gradient position [t] (clamped), interpolating stops. */
    public fun colorAt(t: Double): LottieColor {
        if (stops.isEmpty()) return LottieColor.TRANSPARENT
        val sorted = stops.sortedBy { it.offset }
        if (t <= sorted.first().offset) return sorted.first().color
        if (t >= sorted.last().offset) return sorted.last().color
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (t in a.offset..b.offset) {
                val span = b.offset - a.offset
                return a.color.lerp(b.color, if (span <= 0.0) 0.0 else (t - a.offset) / span)
            }
        }
        return sorted.last().color
    }
}

/** Dash pattern entry for strokes (`d`): kind `d` dash, `g` gap, `o` offset. */
public data class DashEntry(
    public val kind: String,
    public val value: AnimatedProperty,
)

/**
 * A shape item. One flat record with optional fields per [type] keeps the
 * parser honest about what the file contained instead of inventing a class
 * per exporter quirk; the evaluator interprets by type.
 */
public data class LottieShape(
    public val type: ShapeType,
    public val name: String = "",
    public val hidden: Boolean = false,
    public val children: List<LottieShape> = emptyList(),
    public val path: AnimatedPath? = null,
    public val size: AnimatedProperty? = null,
    public val position: AnimatedProperty? = null,
    public val roundness: AnimatedProperty? = null,
    public val color: AnimatedProperty? = null,
    public val opacity: AnimatedProperty? = null,
    public val width: AnimatedProperty? = null,
    public val gradient: LottieGradient? = null,
    public val lineCap: Int = 1,
    public val lineJoin: Int = 1,
    public val miterLimit: Double = 4.0,
    public val dashes: List<DashEntry> = emptyList(),
    public val trimStart: AnimatedProperty? = null,
    public val trimEnd: AnimatedProperty? = null,
    public val trimOffset: AnimatedProperty? = null,
    public val trimMode: Int = 1,
    public val transform: LottieTransform? = null,
    public val blendMode: LottieBlendMode = LottieBlendMode.NORMAL,
    public val polystarType: Int = 1,
    public val points: AnimatedProperty? = null,
    public val innerRadius: AnimatedProperty? = null,
    public val outerRadius: AnimatedProperty? = null,
    public val innerRoundness: AnimatedProperty? = null,
    public val outerRoundness: AnimatedProperty? = null,
    public val rotation: AnimatedProperty? = null,
    public val repeaterCopies: AnimatedProperty? = null,
    public val repeaterOffset: AnimatedProperty? = null,
    public val repeaterTransform: LottieTransform? = null,
    public val mergeMode: Int = 1,
    public val fillRule: Int = 1,
) {
    /** Depth-first walk including this shape. */
    public fun walk(visitor: (LottieShape) -> Unit) {
        visitor(this)
        children.forEach { it.walk(visitor) }
    }

    public fun countByType(type: ShapeType): Int {
        var count = 0
        walk { if (it.type == type) count++ }
        return count
    }
}

/** External asset: image (`u`/`p`), precomp layer list, or font placeholder. */
public data class LottieAsset(
    public val id: String,
    public val width: Int = 0,
    public val height: Int = 0,
    public val directory: String = "",
    public val fileName: String = "",
    public val embedded: Boolean = false,
    public val layers: List<LottieLayer> = emptyList(),
    public val frameRate: Double? = null,
) {
    public val isPrecomp: Boolean get() = layers.isNotEmpty()
    public val isImage: Boolean get() = fileName.isNotEmpty()

    /** Data URI payload when the image is embedded, else null. */
    public fun embeddedDataUri(): String? = if (embedded && fileName.startsWith("data:")) fileName else null
}

/** Text layer document data (`t.d.k[0].s`), kept for layout, not rasterised here. */
public data class LottieTextData(
    public val text: String,
    public val fontFamily: String,
    public val fontSize: Double,
    public val lineHeight: Double,
    public val fillColor: LottieColor?,
    public val justification: Int,
    public val tracking: Double,
)

/**
 * One layer. [index] (`ind`) is the identity other layers reference via
 * [parentIndex]; [inFrame]/[outFrame] bound visibility, [startTime] shifts
 * the layer's local clock, [stretch] scales it, [timeRemap] overrides it.
 */
public data class LottieLayer(
    public val index: Int,
    public val name: String,
    public val type: LottieLayerType,
    public val parentIndex: Int? = null,
    public val inFrame: Double = 0.0,
    public val outFrame: Double = 0.0,
    public val startTime: Double = 0.0,
    public val stretch: Double = 1.0,
    public val transform: LottieTransform = LottieTransform(),
    public val shapes: List<LottieShape> = emptyList(),
    public val masks: List<LottieMask> = emptyList(),
    public val matteType: MatteType = MatteType.NONE,
    public val matteTargetIndex: Int? = null,
    public val blendMode: LottieBlendMode = LottieBlendMode.NORMAL,
    public val hidden: Boolean = false,
    public val assetId: String? = null,
    public val solidColor: LottieColor? = null,
    public val solidWidth: Int = 0,
    public val solidHeight: Int = 0,
    public val timeRemap: AnimatedProperty? = null,
    public val autoOrient: Boolean = false,
    public val text: LottieTextData? = null,
    public val hasMask: Boolean = false,
) {
    /** Local frame for a composition frame, before time remapping. */
    public fun localFrame(compFrame: Double): Double = (compFrame - startTime) / if (stretch == 0.0) 1.0 else stretch

    public fun isVisibleAt(compFrame: Double): Boolean = !hidden && compFrame >= inFrame && compFrame < outFrame
}

/** Named frame range marker (`markers`). */
public data class LottieMarker(
    public val name: String,
    public val startFrame: Double,
    public val durationFrames: Double,
) {
    public val endFrame: Double get() = startFrame + durationFrames

    public fun contains(frame: Double): Boolean = frame >= startFrame && frame < endFrame
}

/**
 * A parsed Lottie composition. [frameRate] is frames per second; the
 * playable range is [inFrame] until [outFrame] (exclusive).
 */
public data class LottieComposition(
    public val name: String,
    public val version: String,
    public val frameRate: Double,
    public val inFrame: Double,
    public val outFrame: Double,
    public val width: Int,
    public val height: Int,
    public val layers: List<LottieLayer>,
    public val assets: Map<String, LottieAsset> = emptyMap(),
    public val markers: List<LottieMarker> = emptyList(),
) {
    init {
        require(frameRate > 0.0 && frameRate.isFinite()) { "frame rate must be positive" }
        require(outFrame > inFrame) { "out frame must exceed in frame" }
        require(width > 0 && height > 0) { "composition size must be positive" }
    }

    public val durationFrames: Double get() = outFrame - inFrame
    public val durationSeconds: Double get() = durationFrames / frameRate

    public fun frameAtSeconds(seconds: Double): Double = inFrame + seconds * frameRate

    public fun secondsAtFrame(frame: Double): Double = (frame - inFrame) / frameRate

    /** Wraps [frame] into the playable range for looping playback. */
    public fun wrapFrame(frame: Double): Double {
        val span = durationFrames
        var local = (frame - inFrame) % span
        if (local < 0.0) local += span
        return inFrame + local
    }

    public fun layerByIndex(index: Int): LottieLayer? = layers.firstOrNull { it.index == index }

    public fun marker(name: String): LottieMarker? = markers.firstOrNull { it.name == name }

    public fun layersOfType(type: LottieLayerType): List<LottieLayer> = layers.filter { it.type == type }
}
