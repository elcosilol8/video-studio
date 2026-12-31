package com.rotalex.videostudio.core.engine.color

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 3D LUTs and the .cube format (number 71, color/HDR/LUT).
 *
 * Parser for the Adobe/IRIDAS .cube format (TITLE, LUT_3D_SIZE,
 * LUT_1D_SIZE, DOMAIN_MIN/MAX, comments), writer back to .cube, and
 * application with tetrahedral interpolation (the quality default: no
 * hue shifts along the cube diagonal) or trilinear. LUTs can be baked
 * from a function, composed, resampled to another size and blended.
 * Data layout: red fastest, then green, then blue (the .cube order).
 */

/** Interpolation method for LUT application. */
public enum class LutInterpolation { TETRAHEDRAL, TRILINEAR, NEAREST }

/** A 3D LUT of [size]^3 RGB triplets over an input domain. */
public class Lut3d(
    public val size: Int,
    public val data: DoubleArray,
    public val domainMin: Vec3 = Vec3.ZERO,
    public val domainMax: Vec3 = Vec3.ONE,
    public val title: String = "",
) {
    init {
        require(size >= 2) { "LUT size must be >= 2" }
        require(data.size == size * size * size * 3) {
            "data size ${data.size} does not match size $size"
        }
    }

    /** Lattice value at integer indices ([r], [g], [b]). */
    public fun lattice(
        r: Int,
        g: Int,
        b: Int,
    ): Vec3 {
        val idx = ((b * size + g) * size + r) * 3
        return Vec3(data[idx], data[idx + 1], data[idx + 2])
    }

    private fun setLattice(
        r: Int,
        g: Int,
        b: Int,
        value: Vec3,
    ) {
        val idx = ((b * size + g) * size + r) * 3
        data[idx] = value.x
        data[idx + 1] = value.y
        data[idx + 2] = value.z
    }

    /** Applies the LUT to [rgb] with [interpolation]. */
    public fun apply(
        rgb: Vec3,
        interpolation: LutInterpolation = LutInterpolation.TETRAHEDRAL,
    ): Vec3 {
        val normalized =
            Vec3(
                normalize(rgb.x, domainMin.x, domainMax.x),
                normalize(rgb.y, domainMin.y, domainMax.y),
                normalize(rgb.z, domainMin.z, domainMax.z),
            ).clamped()
        val scaled = normalized * (size - 1).toDouble()
        return when (interpolation) {
            LutInterpolation.NEAREST ->
                lattice(
                    Math.round(scaled.x).toInt().coerceIn(0, size - 1),
                    Math.round(scaled.y).toInt().coerceIn(0, size - 1),
                    Math.round(scaled.z).toInt().coerceIn(0, size - 1),
                )
            LutInterpolation.TRILINEAR -> trilinear(scaled)
            LutInterpolation.TETRAHEDRAL -> tetrahedral(scaled)
        }
    }

    private fun normalize(
        v: Double,
        lo: Double,
        hi: Double,
    ): Double = if (hi == lo) 0.0 else (v - lo) / (hi - lo)

    private fun cell(scaled: Vec3): IntArray {
        val maxIndex = size - 2
        return intArrayOf(
            floor(scaled.x).toInt().coerceIn(0, maxIndex),
            floor(scaled.y).toInt().coerceIn(0, maxIndex),
            floor(scaled.z).toInt().coerceIn(0, maxIndex),
        )
    }

    private fun trilinear(scaled: Vec3): Vec3 {
        val (r0, g0, b0) = cell(scaled)
        val fr = (scaled.x - r0).coerceIn(0.0, 1.0)
        val fg = (scaled.y - g0).coerceIn(0.0, 1.0)
        val fb = (scaled.z - b0).coerceIn(0.0, 1.0)
        val c000 = lattice(r0, g0, b0)
        val c100 = lattice(r0 + 1, g0, b0)
        val c010 = lattice(r0, g0 + 1, b0)
        val c110 = lattice(r0 + 1, g0 + 1, b0)
        val c001 = lattice(r0, g0, b0 + 1)
        val c101 = lattice(r0 + 1, g0, b0 + 1)
        val c011 = lattice(r0, g0 + 1, b0 + 1)
        val c111 = lattice(r0 + 1, g0 + 1, b0 + 1)
        val c00 = c000 + (c100 - c000) * fr
        val c10 = c010 + (c110 - c010) * fr
        val c01 = c001 + (c101 - c001) * fr
        val c11 = c011 + (c111 - c011) * fr
        val c0 = c00 + (c10 - c00) * fg
        val c1 = c01 + (c11 - c01) * fg
        return c0 + (c1 - c0) * fb
    }

    private fun tetrahedral(scaled: Vec3): Vec3 {
        val (r0, g0, b0) = cell(scaled)
        val fr = (scaled.x - r0).coerceIn(0.0, 1.0)
        val fg = (scaled.y - g0).coerceIn(0.0, 1.0)
        val fb = (scaled.z - b0).coerceIn(0.0, 1.0)
        val c000 = lattice(r0, g0, b0)
        val c111 = lattice(r0 + 1, g0 + 1, b0 + 1)
        // Six tetrahedra around the main diagonal, chosen by ordering
        // of the fractional parts.
        return when {
            fr >= fg && fg >= fb -> {
                val c100 = lattice(r0 + 1, g0, b0)
                val c110 = lattice(r0 + 1, g0 + 1, b0)
                c000 + (c100 - c000) * fr +
                    (c110 - c100) * fg + (c111 - c110) * fb
            }
            fr >= fb && fb >= fg -> {
                val c100 = lattice(r0 + 1, g0, b0)
                val c101 = lattice(r0 + 1, g0, b0 + 1)
                c000 + (c100 - c000) * fr +
                    (c101 - c100) * fb + (c111 - c101) * fg
            }
            fg >= fr && fr >= fb -> {
                val c010 = lattice(r0, g0 + 1, b0)
                val c110 = lattice(r0 + 1, g0 + 1, b0)
                c000 + (c010 - c000) * fg +
                    (c110 - c010) * fr + (c111 - c110) * fb
            }
            fg >= fb && fb >= fr -> {
                val c010 = lattice(r0, g0 + 1, b0)
                val c011 = lattice(r0, g0 + 1, b0 + 1)
                c000 + (c010 - c000) * fg +
                    (c011 - c010) * fb + (c111 - c011) * fr
            }
            fb >= fr && fr >= fg -> {
                val c001 = lattice(r0, g0, b0 + 1)
                val c101 = lattice(r0 + 1, g0, b0 + 1)
                c000 + (c001 - c000) * fb +
                    (c101 - c001) * fr + (c111 - c101) * fg
            }
            else -> {
                val c001 = lattice(r0, g0, b0 + 1)
                val c011 = lattice(r0, g0 + 1, b0 + 1)
                c000 + (c001 - c000) * fb +
                    (c011 - c001) * fg + (c111 - c011) * fr
            }
        }
    }

    /** True when the LUT is (near-)identity within [epsilon]. */
    public fun isIdentity(epsilon: Double = 1e-6): Boolean {
        val identity = identity(size, domainMin, domainMax)
        return data.indices.all { abs(data[it] - identity.data[it]) <= epsilon }
    }

    /** Resamples to [newSize] by applying this LUT at new lattice points. */
    public fun resampled(
        newSize: Int,
        interpolation: LutInterpolation = LutInterpolation.TETRAHEDRAL,
    ): Lut3d =
        bake(newSize, domainMin, domainMax, title) { rgb ->
            apply(rgb, interpolation)
        }

    /**
     * Composition: apply this LUT first, then [next], baked at [size]
     * (defaults to this LUT's size).
     */
    public fun then(
        next: Lut3d,
        size: Int = this.size,
    ): Lut3d =
        bake(size, domainMin, domainMax, title) { rgb ->
            next.apply(apply(rgb))
        }

    /** Blends towards [other] by [t] (same size required). */
    public fun blend(
        other: Lut3d,
        t: Double,
    ): Lut3d {
        require(other.size == size) { "blend needs equal sizes" }
        val c = t.coerceIn(0.0, 1.0)
        val blended =
            DoubleArray(data.size) { i ->
                data[i] + (other.data[i] - data[i]) * c
            }
        return Lut3d(size, blended, domainMin, domainMax, title)
    }

    /** Strength-scaled LUT: blend with identity by [strength] 0..1. */
    public fun withStrength(strength: Double): Lut3d = identity(size, domainMin, domainMax, title).blend(this, strength)

    /** Serializes to .cube text (6 decimal places, red fastest). */
    public fun toCubeText(): String {
        val sb = StringBuilder()
        if (title.isNotEmpty()) sb.appendLine("TITLE \"$title\"")
        sb.appendLine("LUT_3D_SIZE $size")
        if (domainMin != Vec3.ZERO) {
            sb.appendLine(
                "DOMAIN_MIN ${fmt(domainMin.x)} ${fmt(domainMin.y)} " +
                    fmt(domainMin.z),
            )
        }
        if (domainMax != Vec3.ONE) {
            sb.appendLine(
                "DOMAIN_MAX ${fmt(domainMax.x)} ${fmt(domainMax.y)} " +
                    fmt(domainMax.z),
            )
        }
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val v = lattice(r, g, b)
                    sb.appendLine("${fmt(v.x)} ${fmt(v.y)} ${fmt(v.z)}")
                }
            }
        }
        return sb.toString()
    }

    private fun fmt(v: Double): String = "%.6f".format(v)

    public companion object {
        /** Identity LUT. */
        public fun identity(
            size: Int,
            domainMin: Vec3 = Vec3.ZERO,
            domainMax: Vec3 = Vec3.ONE,
            title: String = "",
        ): Lut3d = bake(size, domainMin, domainMax, title) { it }

        /**
         * Bakes [function] into a LUT: lattice point (r,g,b) stores
         * function(domain-mapped input).
         */
        public fun bake(
            size: Int,
            domainMin: Vec3 = Vec3.ZERO,
            domainMax: Vec3 = Vec3.ONE,
            title: String = "",
            function: (Vec3) -> Vec3,
        ): Lut3d {
            require(size >= 2) { "LUT size must be >= 2" }
            val data = DoubleArray(size * size * size * 3)
            val lut = Lut3d(size, data, domainMin, domainMax, title)
            for (b in 0 until size) {
                for (g in 0 until size) {
                    for (r in 0 until size) {
                        val input =
                            Vec3(
                                domainMin.x + (domainMax.x - domainMin.x) *
                                    r / (size - 1),
                                domainMin.y + (domainMax.y - domainMin.y) *
                                    g / (size - 1),
                                domainMin.z + (domainMax.z - domainMin.z) *
                                    b / (size - 1),
                            )
                        lut.setLattice(r, g, b, function(input))
                    }
                }
            }
            return lut
        }
    }
}

/** A 1D LUT (per-channel curve, same curve for R/G/B unless split). */
public class Lut1d(
    public val size: Int,
    public val data: DoubleArray,
    public val domainMin: Double = 0.0,
    public val domainMax: Double = 1.0,
) {
    init {
        require(size >= 2) { "LUT size must be >= 2" }
        require(data.size == size * 3) { "data size must be size*3" }
    }

    /** Applies the curve to one channel value [v] (channel 0/1/2). */
    public fun applyChannel(
        v: Double,
        channel: Int,
    ): Double {
        val normalized =
            if (domainMax == domainMin) {
                0.0
            } else {
                ((v - domainMin) / (domainMax - domainMin)).coerceIn(0.0, 1.0)
            }
        val scaled = normalized * (size - 1)
        val i0 = floor(scaled).toInt().coerceIn(0, size - 2)
        val frac = (scaled - i0).coerceIn(0.0, 1.0)
        val a = data[i0 * 3 + channel]
        val b = data[(i0 + 1) * 3 + channel]
        return a + (b - a) * frac
    }

    /** Applies per-channel curves to an RGB triplet. */
    public fun apply(rgb: Vec3): Vec3 =
        Vec3(
            applyChannel(rgb.x, 0),
            applyChannel(rgb.y, 1),
            applyChannel(rgb.z, 2),
        )

    public companion object {
        /** Bakes per-channel functions into a 1D LUT. */
        public fun bake(
            size: Int,
            domainMin: Double = 0.0,
            domainMax: Double = 1.0,
            function: (Vec3) -> Vec3,
        ): Lut1d {
            val data = DoubleArray(size * 3)
            for (i in 0 until size) {
                val v = domainMin + (domainMax - domainMin) * i / (size - 1)
                val out = function(Vec3(v, v, v))
                data[i * 3] = out.x
                data[i * 3 + 1] = out.y
                data[i * 3 + 2] = out.z
            }
            return Lut1d(size, data, domainMin, domainMax)
        }

        /** Identity 1D LUT. */
        public fun identity(size: Int): Lut1d = bake(size) { it }
    }
}

/** Parsed .cube file: optional 1D shaper plus optional 3D LUT. */
public data class CubeFile(
    public val title: String,
    public val lut1d: Lut1d?,
    public val lut3d: Lut3d?,
    public val domainMin: Vec3,
    public val domainMax: Vec3,
) {
    /** Applies 1D shaper (if any) then 3D LUT (if any). */
    public fun apply(
        rgb: Vec3,
        interpolation: LutInterpolation = LutInterpolation.TETRAHEDRAL,
    ): Vec3 {
        var value = rgb
        lut1d?.let { value = it.apply(value) }
        lut3d?.let { value = it.apply(value, interpolation) }
        return value
    }
}

/** .cube parser. Strict about counts, lenient about whitespace/comments. */
public object CubeParser {
    /**
     * Parses .cube [text]. Throws IllegalArgumentException with the line
     * number on malformed input.
     */
    public fun parse(text: String): CubeFile {
        var title = ""
        var size3d = -1
        var size1d = -1
        var domainMin = Vec3.ZERO
        var domainMax = Vec3.ONE
        val values = ArrayList<Double>()
        var dataStarted = false

        val lines = text.lineSequence().toList()
        for ((index, rawLine) in lines.withIndex()) {
            val lineNo = index + 1
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val firstToken = line.split(Regex("\\s+"))[0].uppercase()
            when {
                !dataStarted && firstToken == "TITLE" -> {
                    title =
                        line
                            .substringAfter("TITLE")
                            .trim()
                            .removeSurrounding("\"")
                }
                !dataStarted && firstToken == "LUT_3D_SIZE" -> {
                    size3d = parseIntArg(line, lineNo)
                }
                !dataStarted && firstToken == "LUT_1D_SIZE" -> {
                    size1d = parseIntArg(line, lineNo)
                }
                !dataStarted && firstToken == "DOMAIN_MIN" -> {
                    domainMin = parseVec3Arg(line, lineNo)
                }
                !dataStarted && firstToken == "DOMAIN_MAX" -> {
                    domainMax = parseVec3Arg(line, lineNo)
                }
                !dataStarted && firstToken == "LUT_3D_INPUT_RANGE" -> {
                    val parts = line.split(Regex("\\s+"))
                    require(parts.size == 3) {
                        "line $lineNo: LUT_3D_INPUT_RANGE needs 2 values"
                    }
                    val lo =
                        parts[1].toDoubleOrNull()
                            ?: throw IllegalArgumentException(
                                "line $lineNo: bad number ${parts[1]}",
                            )
                    val hi =
                        parts[2].toDoubleOrNull()
                            ?: throw IllegalArgumentException(
                                "line $lineNo: bad number ${parts[2]}",
                            )
                    domainMin = Vec3(lo, lo, lo)
                    domainMax = Vec3(hi, hi, hi)
                }
                firstToken[0].isLetter() && !dataStarted -> {
                    // Unknown keyword: ignore for forward compatibility.
                    continue
                }
                else -> {
                    dataStarted = true
                    val parts =
                        line
                            .split(Regex("\\s+"))
                            .filter { it.isNotEmpty() }
                    require(parts.size == 3) {
                        "line $lineNo: expected 3 values, got ${parts.size}"
                    }
                    for (part in parts) {
                        values += part.toDoubleOrNull()
                            ?: throw IllegalArgumentException(
                                "line $lineNo: bad number $part",
                            )
                    }
                }
            }
        }

        require(size3d > 0 || size1d > 0) {
            "no LUT_3D_SIZE or LUT_1D_SIZE declared"
        }
        var offset = 0
        var lut1d: Lut1d? = null
        var lut3d: Lut3d? = null
        if (size1d > 0) {
            val count = size1d * 3
            require(values.size >= offset + count) {
                "expected $count 1D values, got ${values.size - offset}"
            }
            lut1d =
                Lut1d(
                    size1d,
                    DoubleArray(count) { values[offset + it] },
                    domainMin.x,
                    domainMax.x,
                )
            offset += count
        }
        if (size3d > 0) {
            val count = size3d * size3d * size3d * 3
            require(values.size >= offset + count) {
                "expected $count 3D values, got ${values.size - offset}"
            }
            lut3d =
                Lut3d(
                    size3d,
                    DoubleArray(count) { values[offset + it] },
                    domainMin,
                    domainMax,
                    title,
                )
            offset += count
        }
        require(offset == values.size) {
            "trailing values: ${values.size - offset} extra numbers"
        }
        return CubeFile(title, lut1d, lut3d, domainMin, domainMax)
    }

    private fun parseIntArg(
        line: String,
        lineNo: Int,
    ): Int {
        val parts = line.split(Regex("\\s+"))
        require(parts.size == 2) { "line $lineNo: expected one argument" }
        return parts[1].toIntOrNull()
            ?: throw IllegalArgumentException(
                "line $lineNo: bad integer ${parts[1]}",
            )
    }

    private fun parseVec3Arg(
        line: String,
        lineNo: Int,
    ): Vec3 {
        val parts = line.split(Regex("\\s+"))
        require(parts.size == 4) { "line $lineNo: expected 3 values" }
        val numbers =
            parts.drop(1).map {
                it.toDoubleOrNull()
                    ?: throw IllegalArgumentException(
                        "line $lineNo: bad number $it",
                    )
            }
        return Vec3(numbers[0], numbers[1], numbers[2])
    }
}

/** Max absolute error between two LUTs sampled on a grid. */
public fun lutMaxError(
    a: Lut3d,
    b: Lut3d,
    samplesPerAxis: Int = 17,
    interpolation: LutInterpolation = LutInterpolation.TETRAHEDRAL,
): Double {
    require(samplesPerAxis >= 2) { "need at least 2 samples" }
    var worst = 0.0
    for (bi in 0 until samplesPerAxis) {
        for (gi in 0 until samplesPerAxis) {
            for (ri in 0 until samplesPerAxis) {
                val input =
                    Vec3(
                        ri.toDouble() / (samplesPerAxis - 1),
                        gi.toDouble() / (samplesPerAxis - 1),
                        bi.toDouble() / (samplesPerAxis - 1),
                    )
                val va = a.apply(input, interpolation)
                val vb = b.apply(input, interpolation)
                worst =
                    max(
                        worst,
                        max(
                            abs(va.x - vb.x),
                            max(abs(va.y - vb.y), abs(va.z - vb.z)),
                        ),
                    )
            }
        }
    }
    return min(worst, Double.MAX_VALUE)
}
