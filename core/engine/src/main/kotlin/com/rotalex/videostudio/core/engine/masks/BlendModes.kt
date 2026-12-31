package com.rotalex.videostudio.core.engine.masks

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** RGBA colour in linear-ish working space; components may exceed 0..1 in HDR. */
data class Rgba(
    val r: Float,
    val g: Float,
    val b: Float,
    val a: Float = 1f,
) {
    /** Premultiplied form (colour scaled by alpha). */
    fun premultiplied(): Rgba = Rgba(r * a, g * a, b * a, a)

    /** Straight (unpremultiplied) form; black when alpha is zero. */
    fun straight(): Rgba = if (a == 0f) Rgba(0f, 0f, 0f, 0f) else Rgba(r / a, g / a, b / a, a)

    /** Clamps colour components to 0..1, alpha unchanged. */
    fun clamped(): Rgba = Rgba(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), a.coerceIn(0f, 1f))

    /** Rec. 709 luma. */
    val luma: Float get() = 0.2126f * r + 0.7152f * g + 0.0722f * b

    companion object {
        /** Transparent black. */
        val TRANSPARENT: Rgba = Rgba(0f, 0f, 0f, 0f)

        /** Opaque black. */
        val BLACK: Rgba = Rgba(0f, 0f, 0f, 1f)

        /** Opaque white. */
        val WHITE: Rgba = Rgba(1f, 1f, 1f, 1f)
    }
}

/** Separable blend modes (per-channel), following the W3C compositing spec. */
enum class BlendMode {
    NORMAL,
    MULTIPLY,
    SCREEN,
    OVERLAY,
    DARKEN,
    LIGHTEN,
    COLOR_DODGE,
    COLOR_BURN,
    HARD_LIGHT,
    SOFT_LIGHT,
    DIFFERENCE,
    EXCLUSION,
    LINEAR_DODGE,
    LINEAR_BURN,
    VIVID_LIGHT,
    LINEAR_LIGHT,
    PIN_LIGHT,
    HARD_MIX,
    SUBTRACT,
    DIVIDE,
}

/** Non-separable blend modes (operate on hue/saturation/luminosity). */
enum class HslBlendMode { HUE, SATURATION, COLOR, LUMINOSITY }

/**
 * Blend-mode mathematics and Porter-Duff compositing.
 *
 * Separable modes follow the W3C Compositing and Blending specification
 * formulas exactly, so results match browsers and design tools. All
 * functions take straight (non-premultiplied) colours and a coverage
 * (mask) value, and return straight colour; [composite] performs the full
 * blend-then-source-over pipeline used by adjustment and matte layers.
 */
object BlendModes {
    private fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)

    /** Blends one channel: [backdrop] under [source] with [mode]. */
    fun blendChannel(
        mode: BlendMode,
        backdrop: Float,
        source: Float,
    ): Float {
        val cb = backdrop
        val cs = source
        return when (mode) {
            BlendMode.NORMAL -> cs
            BlendMode.MULTIPLY -> cb * cs
            BlendMode.SCREEN -> cb + cs - cb * cs
            BlendMode.OVERLAY -> if (cb <= 0.5f) 2f * cb * cs else 1f - 2f * (1f - cb) * (1f - cs)
            BlendMode.DARKEN -> min(cb, cs)
            BlendMode.LIGHTEN -> max(cb, cs)
            BlendMode.COLOR_DODGE ->
                when {
                    cb == 0f -> 0f
                    cs >= 1f -> 1f
                    else -> min(1f, cb / (1f - cs))
                }
            BlendMode.COLOR_BURN ->
                when {
                    cb >= 1f -> 1f
                    cs <= 0f -> 0f
                    else -> 1f - min(1f, (1f - cb) / cs)
                }
            BlendMode.HARD_LIGHT -> if (cs <= 0.5f) 2f * cb * cs else 1f - 2f * (1f - cb) * (1f - cs)
            BlendMode.SOFT_LIGHT -> softLight(cb, cs)
            BlendMode.DIFFERENCE -> abs(cb - cs)
            BlendMode.EXCLUSION -> cb + cs - 2f * cb * cs
            BlendMode.LINEAR_DODGE -> min(1f, cb + cs)
            BlendMode.LINEAR_BURN -> max(0f, cb + cs - 1f)
            BlendMode.VIVID_LIGHT ->
                if (cs <= 0.5f) {
                    blendChannel(BlendMode.COLOR_BURN, cb, 2f * cs)
                } else {
                    blendChannel(BlendMode.COLOR_DODGE, cb, 2f * (cs - 0.5f))
                }
            BlendMode.LINEAR_LIGHT ->
                if (cs <= 0.5f) {
                    blendChannel(BlendMode.LINEAR_BURN, cb, 2f * cs)
                } else {
                    blendChannel(BlendMode.LINEAR_DODGE, cb, 2f * (cs - 0.5f))
                }
            BlendMode.PIN_LIGHT ->
                if (cs <= 0.5f) {
                    blendChannel(BlendMode.DARKEN, cb, 2f * cs)
                } else {
                    blendChannel(BlendMode.LIGHTEN, cb, 2f * (cs - 0.5f))
                }
            BlendMode.HARD_MIX -> if (blendChannel(BlendMode.VIVID_LIGHT, cb, cs) < 0.5f) 0f else 1f
            BlendMode.SUBTRACT -> max(0f, cb - cs)
            BlendMode.DIVIDE -> if (cs <= 0f) 1f else min(1f, cb / cs)
        }
    }

    private fun softLight(
        cb: Float,
        cs: Float,
    ): Float {
        fun d(x: Float): Float = if (x <= 0.25f) ((16f * x - 12f) * x + 4f) * x else sqrt(x)
        return if (cs <= 0.5f) {
            cb - (1f - 2f * cs) * cb * (1f - cb)
        } else {
            cb + (2f * cs - 1f) * (d(cb) - cb)
        }
    }

    /** Blends colours channel-wise; alpha comes from the source. */
    fun blend(
        mode: BlendMode,
        backdrop: Rgba,
        source: Rgba,
    ): Rgba =
        Rgba(
            blendChannel(mode, backdrop.r, source.r),
            blendChannel(mode, backdrop.g, source.g),
            blendChannel(mode, backdrop.b, source.b),
            source.a,
        )

    /** W3C luminosity (0.3/0.59/0.11 weights, distinct from Rec.709 luma). */
    fun luminosity(color: Rgba): Float = 0.3f * color.r + 0.59f * color.g + 0.11f * color.b

    /** W3C saturation: max - min component. */
    fun saturation(color: Rgba): Float = max(color.r, max(color.g, color.b)) - min(color.r, min(color.g, color.b))

    private fun clipColor(color: Rgba): Rgba {
        val lum = luminosity(color)
        val n = min(color.r, min(color.g, color.b))
        val x = max(color.r, max(color.g, color.b))
        var r = color.r
        var g = color.g
        var b = color.b
        if (n < 0f) {
            val f = lum / (lum - n)
            r = lum + (r - lum) * f
            g = lum + (g - lum) * f
            b = lum + (b - lum) * f
        }
        if (x > 1f) {
            val f = (1f - lum) / (x - lum)
            r = lum + (r - lum) * f
            g = lum + (g - lum) * f
            b = lum + (b - lum) * f
        }
        return Rgba(r, g, b, color.a)
    }

    private fun setLuminosity(
        color: Rgba,
        lum: Float,
    ): Rgba {
        val delta = lum - luminosity(color)
        return clipColor(Rgba(color.r + delta, color.g + delta, color.b + delta, color.a))
    }

    private fun setSaturation(
        color: Rgba,
        sat: Float,
    ): Rgba {
        val channels =
            listOf(
                0 to color.r,
                1 to color.g,
                2 to color.b,
            ).sortedBy { it.second }
        val minC = channels[0]
        val midC = channels[1]
        val maxC = channels[2]
        val out = FloatArray(3)
        if (maxC.second > minC.second) {
            out[midC.first] = (midC.second - minC.second) * sat / (maxC.second - minC.second)
            out[maxC.first] = sat
        } else {
            out[midC.first] = 0f
            out[maxC.first] = 0f
        }
        out[minC.first] = 0f
        return Rgba(out[0], out[1], out[2], color.a)
    }

    /** Non-separable HSL blend, W3C formulas. */
    fun blendHsl(
        mode: HslBlendMode,
        backdrop: Rgba,
        source: Rgba,
    ): Rgba =
        when (mode) {
            HslBlendMode.HUE -> setLuminosity(setSaturation(source, saturation(backdrop)), luminosity(backdrop))
            HslBlendMode.SATURATION -> setLuminosity(setSaturation(backdrop, saturation(source)), luminosity(backdrop))
            HslBlendMode.COLOR -> setLuminosity(source, luminosity(backdrop))
            HslBlendMode.LUMINOSITY -> setLuminosity(backdrop, luminosity(source))
        }.copy(a = source.a)

    /** Porter-Duff source-over with straight colours. */
    fun sourceOver(
        backdrop: Rgba,
        source: Rgba,
    ): Rgba {
        val outA = source.a + backdrop.a * (1f - source.a)
        if (outA == 0f) return Rgba.TRANSPARENT

        fun channel(
            cb: Float,
            cs: Float,
        ): Float = (cs * source.a + cb * backdrop.a * (1f - source.a)) / outA
        return Rgba(
            channel(backdrop.r, source.r),
            channel(backdrop.g, source.g),
            channel(backdrop.b, source.b),
            outA,
        )
    }

    /**
     * Full layer composite: blend [source] with [backdrop] using [mode],
     * then composite with effective alpha = source alpha * [opacity] *
     * [coverage] (mask value). This is the one function adjustment layers,
     * track mattes and masked effects all funnel through.
     */
    fun composite(
        backdrop: Rgba,
        source: Rgba,
        mode: BlendMode = BlendMode.NORMAL,
        opacity: Float = 1f,
        coverage: Float = 1f,
    ): Rgba {
        val effectiveAlpha = clamp01(source.a * opacity * coverage)
        if (effectiveAlpha == 0f) return backdrop
        val blended = if (mode == BlendMode.NORMAL) source else blend(mode, backdrop, source)
        // W3C: co = as*(1-ab)*Cs + as*ab*B(Cb,Cs) + (1-as)*ab*Cb, premultiplied.
        val ab = backdrop.a
        val outA = effectiveAlpha + ab * (1f - effectiveAlpha)
        if (outA == 0f) return Rgba.TRANSPARENT

        fun channel(
            cb: Float,
            cs: Float,
            blendedChannel: Float,
        ): Float {
            val premultiplied =
                effectiveAlpha * (1f - ab) * cs +
                    effectiveAlpha * ab * blendedChannel +
                    (1f - effectiveAlpha) * ab * cb
            return premultiplied / outA
        }
        return Rgba(
            channel(backdrop.r, source.r, blended.r),
            channel(backdrop.g, source.g, blended.g),
            channel(backdrop.b, source.b, blended.b),
            outA,
        )
    }

    /** True when [mode] is symmetric: blend(a,b) == blend(b,a) per channel. */
    fun isCommutative(mode: BlendMode): Boolean =
        mode in
            setOf(
                BlendMode.MULTIPLY,
                BlendMode.SCREEN,
                BlendMode.DARKEN,
                BlendMode.LIGHTEN,
                BlendMode.DIFFERENCE,
                BlendMode.EXCLUSION,
                BlendMode.LINEAR_DODGE,
                BlendMode.HARD_MIX,
            )

    /** Identity source value for [mode], if one exists (blending is a no-op). */
    fun identitySource(mode: BlendMode): Float? =
        when (mode) {
            BlendMode.MULTIPLY, BlendMode.DIVIDE, BlendMode.LINEAR_BURN -> 1f
            BlendMode.SCREEN, BlendMode.DIFFERENCE, BlendMode.EXCLUSION,
            BlendMode.SUBTRACT, BlendMode.COLOR_DODGE,
            BlendMode.LINEAR_DODGE,
            -> 0f
            BlendMode.OVERLAY, BlendMode.HARD_LIGHT, BlendMode.SOFT_LIGHT,
            BlendMode.VIVID_LIGHT, BlendMode.LINEAR_LIGHT, BlendMode.PIN_LIGHT,
            -> 0.5f
            else -> null
        }
}
