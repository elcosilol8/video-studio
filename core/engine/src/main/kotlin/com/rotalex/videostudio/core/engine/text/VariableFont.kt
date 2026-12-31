package com.rotalex.videostudio.core.engine.text

import kotlin.math.abs
import kotlin.math.round

/**
 * Variable font axes with quantization (number 69, advanced text).
 *
 * Axis values are continuous in a variable font, but the render cache
 * cannot key on raw doubles: animated weight would produce a new glyph
 * atlas every frame. Every axis therefore declares a quantization step;
 * requested values snap to the step grid (clamped to the axis range), and
 * the snapped tuple is the cache key / fingerprint. Interpolation between
 * masters (advances, kerning) runs on the quantized coordinates so a
 * cached instance is exactly reproducible.
 */

/** One variation axis, e.g. wght 100..900 default 400 step 25. */
public data class VariationAxis(
    public val tag: String,
    public val minValue: Double,
    public val defaultValue: Double,
    public val maxValue: Double,
    public val quantizationStep: Double,
    public val name: String = tag,
) {
    init {
        require(tag.length == 4) { "axis tag must be 4 characters: $tag" }
        require(minValue <= defaultValue && defaultValue <= maxValue) {
            "axis $tag default outside range"
        }
        require(quantizationStep > 0.0) { "axis $tag step must be positive" }
    }

    /** True for registered OpenType axes (lowercase tags). */
    public val isRegistered: Boolean get() = tag.all { it.isLowerCase() }

    /** Clamps [value] into the axis range. */
    public fun clamp(value: Double): Double = value.coerceIn(minValue, maxValue)

    /**
     * Snaps [value] to the quantization grid anchored at [minValue],
     * clamped to the range. The default value is always on-grid when the
     * step divides (default - min); factories below guarantee that.
     */
    public fun quantize(value: Double): Double {
        val clamped = clamp(value)
        val steps = round((clamped - minValue) / quantizationStep)
        return clamp(minValue + steps * quantizationStep)
    }

    /** Number of distinct quantized positions on this axis. */
    public val quantizedPositions: Int
        get() =
            (round((maxValue - minValue) / quantizationStep) + 1)
                .toInt()
                .coerceAtLeast(1)

    /** Normalized coordinate -1..0..1 (OpenType normalized space). */
    public fun normalize(value: Double): Double {
        val v = clamp(value)
        return when {
            v < defaultValue ->
                if (defaultValue == minValue) {
                    0.0
                } else {
                    (v - defaultValue) / (defaultValue - minValue)
                }
            v > defaultValue ->
                if (maxValue == defaultValue) {
                    0.0
                } else {
                    (v - defaultValue) / (maxValue - defaultValue)
                }
            else -> 0.0
        }
    }

    /** Inverse of [normalize]. */
    public fun denormalize(normalized: Double): Double {
        val n = normalized.coerceIn(-1.0, 1.0)
        return when {
            n < 0.0 -> defaultValue + n * (defaultValue - minValue)
            n > 0.0 -> defaultValue + n * (maxValue - defaultValue)
            else -> defaultValue
        }
    }

    public companion object {
        /** Weight axis, step 25 (100, 125, ..., 900). */
        public fun weight(step: Double = 25.0): VariationAxis = VariationAxis("wght", 100.0, 400.0, 900.0, step, "Weight")

        /** Width axis (percent), step 2.5. */
        public fun width(step: Double = 2.5): VariationAxis = VariationAxis("wdth", 50.0, 100.0, 200.0, step, "Width")

        /** Optical size axis (points), step 1. */
        public fun opticalSize(
            min: Double = 6.0,
            max: Double = 144.0,
            step: Double = 1.0,
        ): VariationAxis = VariationAxis("opsz", min, 14.0.coerceIn(min, max), max, step, "Optical size")

        /** Slant axis (degrees, negative = oblique forward), step 1. */
        public fun slant(step: Double = 1.0): VariationAxis = VariationAxis("slnt", -12.0, 0.0, 0.0, step, "Slant")

        /** Italic axis 0..1, step 1 (discrete in practice). */
        public fun italic(): VariationAxis = VariationAxis("ital", 0.0, 0.0, 1.0, 1.0, "Italic")

        /** Grade axis, step 10. */
        public fun grade(step: Double = 10.0): VariationAxis = VariationAxis("GRAD", -200.0, 0.0, 150.0, step, "Grade")
    }
}

/** A named instance: a point in variation space, e.g. "Bold". */
public data class NamedInstance(
    public val name: String,
    public val coordinates: Map<String, Double>,
)

/** A variable font: axes, named instances and master metrics. */
public class VariableFont(
    public val familyName: String,
    public val axes: List<VariationAxis>,
    public val namedInstances: List<NamedInstance> = emptyList(),
) {
    init {
        require(axes.map { it.tag }.distinct().size == axes.size) {
            "duplicate axis tags"
        }
    }

    private val byTag: Map<String, VariationAxis> = axes.associateBy { it.tag }

    /** Axis by tag, or null. */
    public fun axis(tag: String): VariationAxis? = byTag[tag]

    /** True when the font has axis [tag]. */
    public fun hasAxis(tag: String): Boolean = tag in byTag

    /** Default coordinates (every axis at its default). */
    public fun defaultCoordinates(): Map<String, Double> = axes.associate { it.tag to it.defaultValue }

    /**
     * Quantizes requested [coordinates]: unknown tags are dropped,
     * missing axes take defaults, values snap to their grids.
     */
    public fun quantize(coordinates: Map<String, Double>): Map<String, Double> =
        axes.associate { axis ->
            axis.tag to axis.quantize(coordinates[axis.tag] ?: axis.defaultValue)
        }

    /** Normalized (-1..1) coordinates for quantized [coordinates]. */
    public fun normalize(coordinates: Map<String, Double>): Map<String, Double> =
        axes.associate { axis ->
            axis.tag to axis.normalize(coordinates[axis.tag] ?: axis.defaultValue)
        }

    /**
     * Stable cache fingerprint of the quantized instance, e.g.
     * "Inter|opsz=14|wdth=100|wght=700". Axis order is sorted by tag so
     * map iteration order never changes the key.
     */
    public fun fingerprint(coordinates: Map<String, Double>): String {
        val q = quantize(coordinates)
        val parts =
            q.entries.sortedBy { it.key }.map { (tag, value) ->
                "$tag=${formatAxisValue(value)}"
            }
        return (listOf(familyName) + parts).joinToString("|")
    }

    /** Total distinct quantized instances (product of axis positions). */
    public fun quantizedInstanceCount(): Long = axes.fold(1L) { acc, axis -> acc * axis.quantizedPositions }

    /** Named instance by name (case-insensitive), or null. */
    public fun namedInstance(name: String): NamedInstance? = namedInstances.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /**
     * Nearest named instance to [coordinates] by normalized Euclidean
     * distance, or null when the font declares none.
     */
    public fun nearestNamedInstance(coordinates: Map<String, Double>): NamedInstance? {
        if (namedInstances.isEmpty()) return null
        val target = normalize(quantize(coordinates))
        return namedInstances.minByOrNull { instance ->
            val coords = normalize(quantize(instance.coordinates))
            axes.sumOf { axis ->
                val d = (target[axis.tag] ?: 0.0) - (coords[axis.tag] ?: 0.0)
                d * d
            }
        }
    }

    /**
     * Linearly interpolates [coordinates] towards [target] by [t]
     * (0..1), quantizing the result. Drives weight/width animation with
     * cache-friendly steps.
     */
    public fun interpolateCoordinates(
        from: Map<String, Double>,
        target: Map<String, Double>,
        t: Double,
    ): Map<String, Double> {
        val clamped = t.coerceIn(0.0, 1.0)
        val raw =
            axes.associate { axis ->
                val a = from[axis.tag] ?: axis.defaultValue
                val b = target[axis.tag] ?: axis.defaultValue
                axis.tag to a + (b - a) * clamped
            }
        return quantize(raw)
    }

    /**
     * Frame sequence animating [from] to [target] over [frames] steps,
     * deduplicated: consecutive frames with equal quantized coordinates
     * collapse, which is exactly the set of atlas rebuilds needed.
     */
    public fun animationKeyframes(
        from: Map<String, Double>,
        target: Map<String, Double>,
        frames: Int,
    ): List<Map<String, Double>> {
        require(frames >= 1) { "frames must be >= 1" }
        val out = ArrayList<Map<String, Double>>()
        for (i in 0 until frames) {
            val t = if (frames == 1) 1.0 else i.toDouble() / (frames - 1)
            val coords = interpolateCoordinates(from, target, t)
            if (out.lastOrNull() != coords) out += coords
        }
        return out
    }

    public companion object {
        /** Formats an axis value without trailing zeros. */
        public fun formatAxisValue(value: Double): String =
            if (value == round(value)) {
                round(value).toLong().toString()
            } else {
                value.toString().trimEnd('0').trimEnd('.')
            }

        /** A typical caption font: weight + width + optical size. */
        public fun captionDefault(familyName: String = "CaptionSans"): VariableFont =
            VariableFont(
                familyName = familyName,
                axes =
                    listOf(
                        VariationAxis.weight(),
                        VariationAxis.width(),
                        VariationAxis.opticalSize(),
                    ),
                namedInstances =
                    listOf(
                        NamedInstance("Regular", mapOf("wght" to 400.0)),
                        NamedInstance("Medium", mapOf("wght" to 500.0)),
                        NamedInstance("SemiBold", mapOf("wght" to 600.0)),
                        NamedInstance("Bold", mapOf("wght" to 700.0)),
                        NamedInstance("ExtraBold", mapOf("wght" to 800.0)),
                        NamedInstance("Black", mapOf("wght" to 900.0)),
                        NamedInstance(
                            "Condensed Bold",
                            mapOf("wght" to 700.0, "wdth" to 75.0),
                        ),
                    ),
            )
    }
}

/**
 * Metrics interpolated between two masters along one axis: advances and
 * kerning lerp by the normalized axis coordinate. This models how a real
 * variable font's HVAR/kern deltas behave, deterministically.
 */
public class InterpolatedMetrics(
    public val font: VariableFont,
    public val axisTag: String,
    public val lightMaster: GlyphMetrics,
    public val boldMaster: GlyphMetrics,
    coordinates: Map<String, Double>,
) : GlyphMetrics {
    /** Quantized coordinates this instance was built for. */
    public val coordinates: Map<String, Double> = font.quantize(coordinates)

    private val axis: VariationAxis =
        font.axis(axisTag) ?: throw IllegalArgumentException("no axis $axisTag")

    /** Blend factor 0 (light master) .. 1 (bold master). */
    public val blend: Double =
        run {
            val value = this.coordinates[axisTag] ?: axis.defaultValue
            val span = axis.maxValue - axis.minValue
            if (span == 0.0) 0.0 else (value - axis.minValue) / span
        }

    override fun advanceEm(codePoint: Int): Double {
        val a = lightMaster.advanceEm(codePoint)
        val b = boldMaster.advanceEm(codePoint)
        return a + (b - a) * blend
    }

    override fun kernEm(
        left: Int,
        right: Int,
    ): Double {
        val a = lightMaster.kernEm(left, right)
        val b = boldMaster.kernEm(left, right)
        return a + (b - a) * blend
    }

    override fun hasGlyph(codePoint: Int): Boolean = lightMaster.hasGlyph(codePoint) && boldMaster.hasGlyph(codePoint)

    /** Cache fingerprint of this metrics instance. */
    public fun fingerprint(): String = font.fingerprint(coordinates)
}

/**
 * Width/weight-aware synthetic metrics over [TableMetrics]: width axis
 * scales advances, weight axis widens slightly, optical size tightens
 * spacing at display sizes. Deterministic stand-in for a real VF backend.
 */
public class SyntheticVariableMetrics(
    public val font: VariableFont,
    coordinates: Map<String, Double>,
    private val base: GlyphMetrics = TableMetrics,
) : GlyphMetrics {
    /** Quantized coordinates. */
    public val coordinates: Map<String, Double> = font.quantize(coordinates)

    private val widthScale: Double =
        (coordinates["wdth"] ?: 100.0) / 100.0

    private val weightScale: Double =
        run {
            val wght = coordinates["wght"] ?: 400.0
            1.0 + (wght - 400.0) / 500.0 * 0.045
        }

    private val opticalTrackingEm: Double =
        run {
            val opsz = coordinates["opsz"] ?: 14.0
            when {
                opsz <= 12.0 -> 0.012
                opsz <= 20.0 -> 0.0
                opsz <= 48.0 -> -0.008
                else -> -0.016
            }
        }

    override fun advanceEm(codePoint: Int): Double {
        val baseAdvance = base.advanceEm(codePoint)
        if (baseAdvance == 0.0) return 0.0
        return baseAdvance * widthScale * weightScale + opticalTrackingEm
    }

    override fun kernEm(
        left: Int,
        right: Int,
    ): Double = base.kernEm(left, right) * widthScale

    override fun hasGlyph(codePoint: Int): Boolean = base.hasGlyph(codePoint)

    /** Cache fingerprint of this metrics instance. */
    public fun fingerprint(): String = font.fingerprint(coordinates)
}

/** True when two coordinate maps quantize to the same instance. */
public fun sameQuantizedInstance(
    font: VariableFont,
    a: Map<String, Double>,
    b: Map<String, Double>,
): Boolean = font.quantize(a) == font.quantize(b)

/** Largest absolute axis delta between two coordinate maps. */
public fun maxAxisDelta(
    a: Map<String, Double>,
    b: Map<String, Double>,
): Double {
    val tags = a.keys + b.keys
    return tags.maxOfOrNull { abs((a[it] ?: 0.0) - (b[it] ?: 0.0)) } ?: 0.0
}
