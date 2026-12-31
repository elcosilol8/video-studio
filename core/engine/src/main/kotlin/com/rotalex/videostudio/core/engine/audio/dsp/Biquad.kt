package com.rotalex.videostudio.core.engine.audio.dsp

import kotlin.math.*

/** Idea 68 v2 — biquads RBJ completos + EQ paramétrico en cascada. */

enum class BiquadType { LOWPASS, HIGHPASS, BANDPASS, NOTCH, PEAKING, LOWSHELF, HIGHSHELF, ALLPASS }

data class BiquadCoeffs(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    /** |H(e^jw)| en dB a [freq] Hz. */
    fun magnitudeDb(
        freq: Double,
        sr: Double,
    ): Double {
        val w = 2 * PI * freq / sr
        val cw = cos(w)
        val cw2 = cos(2 * w)
        val sw = sin(w)
        val sw2 = sin(2 * w)
        val numR = b0 + b1 * cw + b2 * cw2
        val numI = -(b1 * sw + b2 * sw2)
        val denR = 1 + a1 * cw + a2 * cw2
        val denI = -(a1 * sw + a2 * sw2)
        val mag = sqrt(numR * numR + numI * numI) / sqrt(denR * denR + denI * denI)
        return linToDb(mag)
    }

    /** Estabilidad: polos dentro del círculo unidad (criterio triangular). */
    val stable: Boolean get() = abs(a2) < 1.0 && abs(a1) < 1.0 + a2
}

fun rbjCoeffs(
    type: BiquadType,
    freq: Double,
    q: Double,
    sr: Double,
    gainDb: Double = 0.0,
): BiquadCoeffs {
    require(freq > 0 && freq < sr / 2) { "freq fuera de (0, Nyquist): $freq sr=$sr" }
    require(q > 0 && sr > 0)
    val w = 2 * PI * freq / sr
    val alpha = sin(w) / (2 * q)
    val c = cos(w)
    val a = dbToLin(gainDb / 2) // A = sqrt(ganancia lineal) para peaking/shelves
    val (b0, b1, b2, a0, a1, a2) =
        when (type) {
            BiquadType.LOWPASS -> Sext((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
            BiquadType.HIGHPASS -> Sext((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
            BiquadType.BANDPASS -> Sext(alpha, 0.0, -alpha, 1 + alpha, -2 * c, 1 - alpha) // ganancia pico = Q
            BiquadType.NOTCH -> Sext(1.0, -2 * c, 1.0, 1 + alpha, -2 * c, 1 - alpha)
            BiquadType.ALLPASS -> Sext(1 - alpha, -2 * c, 1 + alpha, 1 + alpha, -2 * c, 1 - alpha)
            BiquadType.PEAKING -> Sext(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
            BiquadType.LOWSHELF -> {
                val s = 2 * sqrt(a) * alpha
                Sext(
                    a * ((a + 1) - (a - 1) * c + s),
                    2 * a * ((a - 1) - (a + 1) * c),
                    a * ((a + 1) - (a - 1) * c - s),
                    (a + 1) + (a - 1) * c + s,
                    -2 * ((a - 1) + (a + 1) * c),
                    (a + 1) + (a - 1) * c - s,
                )
            }
            BiquadType.HIGHSHELF -> {
                val s = 2 * sqrt(a) * alpha
                Sext(
                    a * ((a + 1) + (a - 1) * c + s),
                    -2 * a * ((a - 1) + (a + 1) * c),
                    a * ((a + 1) + (a - 1) * c - s),
                    (a + 1) - (a - 1) * c + s,
                    2 * ((a - 1) - (a + 1) * c),
                    (a + 1) - (a - 1) * c - s,
                )
            }
        }
    return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
}

private data class Sext(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a0: Double,
    val a1: Double,
    val a2: Double,
)

/** Biquad DF2T (transposed direct form II): estado explícito, sin asignaciones por muestra. */
class Biquad(
    val coeffs: BiquadCoeffs,
) {
    private var s1 = 0.0
    private var s2 = 0.0

    fun process(x: Double): Double {
        val y = coeffs.b0 * x + s1
        s1 = coeffs.b1 * x - coeffs.a1 * y + s2
        s2 = coeffs.b2 * x - coeffs.a2 * y
        return y
    }

    fun processBlock(input: DoubleArray): DoubleArray = DoubleArray(input.size) { process(input[it]) }

    fun reset() {
        s1 = 0.0
        s2 = 0.0
    }

    companion object {
        fun of(
            type: BiquadType,
            freq: Double,
            q: Double,
            sr: Double,
            gainDb: Double = 0.0,
        ) = Biquad(rbjCoeffs(type, freq, q, sr, gainDb))

        fun lowpass(
            freq: Double,
            q: Double = 0.7071,
            sr: Double = 48000.0,
        ) = of(BiquadType.LOWPASS, freq, q, sr)

        fun highpass(
            freq: Double,
            q: Double = 0.7071,
            sr: Double = 48000.0,
        ) = of(BiquadType.HIGHPASS, freq, q, sr)

        fun peaking(
            freq: Double,
            q: Double,
            gainDb: Double,
            sr: Double = 48000.0,
        ) = of(BiquadType.PEAKING, freq, q, sr, gainDb)
    }
}

data class EqBand(
    val type: BiquadType,
    val freq: Double,
    val q: Double = 1.0,
    val gainDb: Double = 0.0,
    val enabled: Boolean = true,
) {
    fun coeffs(sr: Double) = rbjCoeffs(type, freq, q, sr, gainDb)
}

/** EQ paramétrico: cascada de bandas, respuesta total = suma en dB. */
class ParametricEq(
    val bands: List<EqBand>,
    val sr: Double = 48000.0,
) {
    private val filters = bands.filter { it.enabled }.map { Biquad(it.coeffs(sr)) }

    fun process(x: Double): Double {
        var v = x
        for (f in filters) v = f.process(v)
        return v
    }

    fun processBlock(input: DoubleArray): DoubleArray = DoubleArray(input.size) { process(input[it]) }

    fun reset() = filters.forEach { it.reset() }

    fun responseDb(freq: Double): Double = bands.filter { it.enabled }.sumOf { it.coeffs(sr).magnitudeDb(freq, sr) }

    companion object {
        /** Preset voz: HP 80 Hz, corte caja 300, presencia +3 dB 3 kHz, aire shelf +2 dB 10 kHz. */
        fun voice(sr: Double = 48000.0) =
            ParametricEq(
                listOf(
                    EqBand(BiquadType.HIGHPASS, 80.0, 0.7071),
                    EqBand(BiquadType.PEAKING, 300.0, 1.0, -2.0),
                    EqBand(BiquadType.PEAKING, 3000.0, 1.0, 3.0),
                    EqBand(BiquadType.HIGHSHELF, 10000.0, 0.7071, 2.0),
                ),
                sr,
            )

        /** Preset música bajo voz: deja hueco en 1-4 kHz. */
        fun musicBed(sr: Double = 48000.0) =
            ParametricEq(
                listOf(
                    EqBand(BiquadType.HIGHPASS, 40.0, 0.7071),
                    EqBand(BiquadType.PEAKING, 2000.0, 0.8, -3.0),
                    EqBand(BiquadType.LOWSHELF, 120.0, 0.7071, 1.5),
                ),
                sr,
            )
    }
}

/** One-pole lowpass para envolventes: coeficiente desde constante de tiempo. */
fun onePoleCoeff(
    timeMs: Double,
    sr: Double,
): Double = if (timeMs <= 0) 1.0 else 1.0 - exp(-1.0 / (timeMs / 1000.0 * sr))

class OnePole(
    private val coeff: Double,
) {
    private var y = 0.0

    fun process(x: Double): Double {
        y += coeff * (x - y)
        return y
    }

    fun reset() {
        y = 0.0
    }

    val value get() = y
}
