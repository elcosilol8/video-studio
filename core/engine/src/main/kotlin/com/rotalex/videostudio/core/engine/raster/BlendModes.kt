package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Blend modes (number 82): W3C Compositing & Blending separable and
 * non-separable modes plus the Porter-Duff operators. [Normal] is SrcOver
 * with the identity blend function.
 */
enum class BlendMode {
    Normal,
    Multiply,
    Screen,
    Overlay,
    Darken,
    Lighten,
    ColorDodge,
    ColorBurn,
    HardLight,
    SoftLight,
    Difference,
    Exclusion,
    Hue,
    Saturation,
    Color,
    Luminosity,
    Plus,
    Modulate,
    Src,
    Dst,
    SrcOver,
    DstOver,
    SrcIn,
    DstIn,
    SrcOut,
    DstOut,
    SrcAtop,
    DstAtop,
    Xor,
    Clear,
    ;

    /** True for per-channel blend functions. */
    fun isSeparable(): Boolean = this in SEPARABLE

    /** True for HSL-based blend functions. */
    fun isNonSeparable(): Boolean = this == Hue || this == Saturation || this == Color || this == Luminosity

    /** True for pure Porter-Duff alpha operators (no blend function). */
    fun isPorterDuff(): Boolean = this in PORTER_DUFF

    /** True when the result can lighten the backdrop (used by cost/analysis code). */
    fun canLighten(): Boolean =
        when (this) {
            Screen, Lighten, ColorDodge, Plus, Overlay, HardLight, SoftLight -> true
            else -> false
        }

    /** True when the result can darken the backdrop. */
    fun canDarken(): Boolean =
        when (this) {
            Multiply, Darken, ColorBurn, Overlay, HardLight, SoftLight -> true
            else -> false
        }

    companion object {
        private val SEPARABLE =
            setOf(
                Normal,
                Multiply,
                Screen,
                Overlay,
                Darken,
                Lighten,
                ColorDodge,
                ColorBurn,
                HardLight,
                SoftLight,
                Difference,
                Exclusion,
                Plus,
                Modulate,
            )
        private val PORTER_DUFF =
            setOf(
                Src,
                Dst,
                SrcOver,
                DstOver,
                SrcIn,
                DstIn,
                SrcOut,
                DstOut,
                SrcAtop,
                DstAtop,
                Xor,
                Clear,
            )

        /** Parses a mode by name, case-insensitive, ignoring '-'/'_'/' '. */
        fun parse(name: String): BlendMode? {
            val normalized =
                name
                    .lowercase()
                    .replace("-", "")
                    .replace("_", "")
                    .replace(" ", "")
            return entries.firstOrNull { it.name.lowercase() == normalized }
        }
    }
}

/**
 * Blend mathematics on straight float channels in [0, 1].
 * Composite follows W3C: co = as*(1-ab)*Cs + as*ab*B(cb,cs) + (1-as)*ab*Cb,
 * ao = as + ab - as*ab, for blend modes; Porter-Duff uses its Fa/Fb factors.
 */
object BlendMath {
    /**
     * Separable blend function B(backdrop, source) for one channel.
     * Non-separable and Porter-Duff modes return [source] (identity).
     */
    fun blendChannel(
        mode: BlendMode,
        backdrop: Double,
        source: Double,
    ): Double {
        val cb = clamp01(backdrop)
        val cs = clamp01(source)
        return when (mode) {
            BlendMode.Normal, BlendMode.SrcOver -> cs
            BlendMode.Multiply -> cb * cs
            BlendMode.Screen -> cb + cs - cb * cs
            BlendMode.Overlay ->
                if (cb <= 0.5) {
                    2.0 * cb * cs
                } else {
                    1.0 - 2.0 * (1.0 - cb) * (1.0 - cs)
                }
            BlendMode.Darken -> min(cb, cs)
            BlendMode.Lighten -> max(cb, cs)
            BlendMode.ColorDodge ->
                when {
                    cb == 0.0 -> 0.0
                    cs >= 1.0 -> 1.0
                    else -> min(1.0, cb / (1.0 - cs))
                }
            BlendMode.ColorBurn ->
                when {
                    cb >= 1.0 -> 1.0
                    cs <= 0.0 -> 0.0
                    else -> 1.0 - min(1.0, (1.0 - cb) / cs)
                }
            BlendMode.HardLight ->
                if (cs <= 0.5) {
                    2.0 * cb * cs
                } else {
                    1.0 - 2.0 * (1.0 - cb) * (1.0 - cs)
                }
            BlendMode.SoftLight -> softLight(cb, cs)
            BlendMode.Difference -> abs(cb - cs)
            BlendMode.Exclusion -> cb + cs - 2.0 * cb * cs
            BlendMode.Plus -> min(1.0, cb + cs)
            BlendMode.Modulate -> cb * cs
            else -> cs
        }
    }

    private fun softLight(
        cb: Double,
        cs: Double,
    ): Double =
        if (cs <= 0.5) {
            cb - (1.0 - 2.0 * cs) * cb * (1.0 - cb)
        } else {
            val d =
                if (cb <= 0.25) {
                    ((16.0 * cb - 12.0) * cb + 4.0) * cb
                } else {
                    sqrt(cb)
                }
            cb + (2.0 * cs - 1.0) * (d - cb)
        }

    /** Luminosity per W3C: 0.3R + 0.59G + 0.11B. */
    fun lum(
        r: Double,
        g: Double,
        b: Double,
    ): Double = 0.3 * r + 0.59 * g + 0.11 * b

    /** Saturation per W3C: max - min. */
    fun sat(
        r: Double,
        g: Double,
        b: Double,
    ): Double = max(r, max(g, b)) - min(r, min(g, b))

    /** Clips a color back into gamut preserving luminosity (W3C ClipColor). */
    fun clipColor(
        r: Double,
        g: Double,
        b: Double,
    ): Triple<Double, Double, Double> {
        val l = lum(r, g, b)
        val n = min(r, min(g, b))
        val x = max(r, max(g, b))
        var rr = r
        var gg = g
        var bb = b
        if (n < 0.0) {
            val denom = l - n
            if (denom != 0.0) {
                rr = l + (rr - l) * l / denom
                gg = l + (gg - l) * l / denom
                bb = l + (bb - l) * l / denom
            }
        }
        if (x > 1.0) {
            val denom = x - l
            if (denom != 0.0) {
                rr = l + (rr - l) * (1.0 - l) / denom
                gg = l + (gg - l) * (1.0 - l) / denom
                bb = l + (bb - l) * (1.0 - l) / denom
            }
        }
        return Triple(rr, gg, bb)
    }

    /** Returns the color with luminosity set to [l] (W3C SetLum). */
    fun setLum(
        r: Double,
        g: Double,
        b: Double,
        l: Double,
    ): Triple<Double, Double, Double> {
        val d = l - lum(r, g, b)
        return clipColor(r + d, g + d, b + d)
    }

    /** Returns the color with saturation set to [s] (W3C SetSat). */
    fun setSat(
        r: Double,
        g: Double,
        b: Double,
        s: Double,
    ): Triple<Double, Double, Double> {
        val channels = doubleArrayOf(r, g, b)
        val order = intArrayOf(0, 1, 2).sortedBy { channels[it] }
        val minIdx = order[0]
        val midIdx = order[1]
        val maxIdx = order[2]
        val out = DoubleArray(3)
        if (channels[maxIdx] > channels[minIdx]) {
            out[midIdx] = (channels[midIdx] - channels[minIdx]) * s /
                (channels[maxIdx] - channels[minIdx])
            out[maxIdx] = s
        } else {
            out[midIdx] = 0.0
            out[maxIdx] = 0.0
        }
        out[minIdx] = 0.0
        return Triple(out[0], out[1], out[2])
    }

    /**
     * Blend function on whole colors (straight channels), alpha ignored:
     * result alpha is the source alpha. For final pixels use [composite].
     */
    fun blendColor(
        mode: BlendMode,
        source: ArgbColor,
        backdrop: ArgbColor,
    ): ArgbColor {
        val sr = source.redF()
        val sg = source.greenF()
        val sb = source.blueF()
        val br = backdrop.redF()
        val bg = backdrop.greenF()
        val bb = backdrop.blueF()
        val (r, g, b) =
            when (mode) {
                BlendMode.Hue -> {
                    val satSet = setSat(sr, sg, sb, sat(br, bg, bb))
                    setLum(satSet.first, satSet.second, satSet.third, lum(br, bg, bb))
                }
                BlendMode.Saturation -> {
                    val satSet = setSat(br, bg, bb, sat(sr, sg, sb))
                    setLum(satSet.first, satSet.second, satSet.third, lum(br, bg, bb))
                }
                BlendMode.Color -> setLum(sr, sg, sb, lum(br, bg, bb))
                BlendMode.Luminosity -> setLum(br, bg, bb, lum(sr, sg, sb))
                else ->
                    Triple(
                        blendChannel(mode, br, sr),
                        blendChannel(mode, bg, sg),
                        blendChannel(mode, bb, sb),
                    )
            }
        return ArgbColor.fromFloats(r, g, b, source.alphaF())
    }

    /** Porter-Duff factors (Fa, Fb) for [mode] given source/backdrop alpha. */
    fun porterDuffFactors(
        mode: BlendMode,
        sourceAlpha: Double,
        backdropAlpha: Double,
    ): Pair<Double, Double> {
        val sa = clamp01(sourceAlpha)
        val ba = clamp01(backdropAlpha)
        return when (mode) {
            BlendMode.Clear -> 0.0 to 0.0
            BlendMode.Src -> 1.0 to 0.0
            BlendMode.Dst -> 0.0 to 1.0
            BlendMode.SrcOver, BlendMode.Normal -> 1.0 to (1.0 - sa)
            BlendMode.DstOver -> (1.0 - ba) to 1.0
            BlendMode.SrcIn -> ba to 0.0
            BlendMode.DstIn -> 0.0 to sa
            BlendMode.SrcOut -> (1.0 - ba) to 0.0
            BlendMode.DstOut -> 0.0 to (1.0 - sa)
            BlendMode.SrcAtop -> ba to (1.0 - sa)
            BlendMode.DstAtop -> (1.0 - ba) to sa
            BlendMode.Xor -> (1.0 - ba) to (1.0 - sa)
            BlendMode.Plus -> 1.0 to 1.0
            else -> 1.0 to (1.0 - sa)
        }
    }

    /**
     * Full composite of [source] over [backdrop] under [mode].
     * [sourceAlphaScale] multiplies source alpha first (layer opacity/coverage).
     */
    fun composite(
        mode: BlendMode,
        source: ArgbColor,
        backdrop: ArgbColor,
        sourceAlphaScale: Double = 1.0,
    ): ArgbColor {
        val sa = clamp01(source.alphaF() * sourceAlphaScale)
        val ba = backdrop.alphaF()
        if (mode.isPorterDuff() || mode == BlendMode.Plus) {
            val (fa, fb) = porterDuffFactors(mode, sa, ba)
            val ao = sa * fa + ba * fb
            if (ao <= 0.0) return ArgbColor.TRANSPARENT

            fun channel(
                cs: Double,
                cb: Double,
            ): Double = (cs * sa * fa + cb * ba * fb) / ao
            return ArgbColor.fromFloats(
                channel(source.redF(), backdrop.redF()),
                channel(source.greenF(), backdrop.greenF()),
                channel(source.blueF(), backdrop.blueF()),
                ao,
            )
        }
        // W3C blend + SrcOver compositing.
        val blended = blendColor(mode, source, backdrop)
        val ao = sa + ba - sa * ba
        if (ao <= 0.0) return ArgbColor.TRANSPARENT

        fun channel(
            cs: Double,
            cb: Double,
            blendedChannel: Double,
        ): Double {
            val co = sa * (1.0 - ba) * cs + sa * ba * blendedChannel + (1.0 - sa) * ba * cb
            return co / ao
        }
        return ArgbColor.fromFloats(
            channel(source.redF(), backdrop.redF(), blended.redF()),
            channel(source.greenF(), backdrop.greenF(), blended.greenF()),
            channel(source.blueF(), backdrop.blueF(), blended.blueF()),
            ao,
        )
    }

    /**
     * Composites [source] over [backdrop] with fractional [coverage]
     * (antialiasing) and returns the new packed straight ARGB int.
     */
    fun compositePacked(
        mode: BlendMode,
        source: ArgbColor,
        backdropPacked: Int,
        coverage: Double,
    ): Int {
        if (coverage <= 0.0) return backdropPacked
        return composite(mode, source, ArgbColor(backdropPacked), coverage).argb
    }

    /** True when [mode] with an opaque source fully replaces the backdrop color. */
    fun replacesBackdropWhenOpaque(mode: BlendMode): Boolean =
        when (mode) {
            BlendMode.Normal, BlendMode.Src, BlendMode.SrcOver, BlendMode.SrcIn,
            BlendMode.SrcAtop, BlendMode.Clear,
            -> true
            else -> false
        }
}
