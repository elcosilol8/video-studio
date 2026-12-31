package com.rotalex.videostudio.core.engine.audio.dsp

import kotlin.math.*
import kotlin.random.Random

/** Idea 68 v2 — primitivas de señal. Todo Double, sample-rate explícito, determinista. */

fun dbToLin(db: Double): Double = 10.0.pow(db / 20.0)

fun linToDb(lin: Double): Double = if (lin <= 0.0) Double.NEGATIVE_INFINITY else 20.0 * log10(lin)

fun powerDbToLin(db: Double): Double = 10.0.pow(db / 10.0)

/** Pan law constante-potencia: pan -1..1 -> (L,R). En centro cada canal = sqrt(1/2). */
fun panGains(pan: Double): Pair<Double, Double> {
    val p = pan.coerceIn(-1.0, 1.0)
    val angle = (p + 1.0) * PI / 4.0
    return cos(angle) to sin(angle)
}

fun sine(
    freq: Double,
    seconds: Double,
    sr: Int = 48000,
    amp: Double = 0.5,
    phase: Double = 0.0,
): DoubleArray {
    require(freq >= 0 && seconds >= 0 && sr > 0)
    return DoubleArray((seconds * sr).roundToInt()) { amp * sin(2 * PI * freq * it / sr + phase) }
}

fun chirp(
    f0: Double,
    f1: Double,
    seconds: Double,
    sr: Int = 48000,
    amp: Double = 0.5,
): DoubleArray {
    val n = (seconds * sr).roundToInt()
    if (n == 0) return DoubleArray(0)
    var phase = 0.0
    return DoubleArray(n) { i ->
        val t = i.toDouble() / n
        val f = f0 * (f1 / f0).pow(t) // barrido exponencial
        val v = amp * sin(phase)
        phase += 2 * PI * f / sr
        v
    }
}

/** Ruido blanco con semilla: mismo seed = misma señal, byte a byte. */
fun whiteNoise(
    seconds: Double,
    sr: Int = 48000,
    amp: Double = 0.5,
    seed: Long = 42,
): DoubleArray {
    val r = Random(seed)
    return DoubleArray((seconds * sr).roundToInt()) { amp * (r.nextDouble() * 2 - 1) }
}

/** Ruido rosa aprox. (filtro Paul Kellet), semilla determinista. */
fun pinkNoise(
    seconds: Double,
    sr: Int = 48000,
    amp: Double = 0.5,
    seed: Long = 42,
): DoubleArray {
    val r = Random(seed)
    var b0 = 0.0
    var b1 = 0.0
    var b2 = 0.0
    return DoubleArray((seconds * sr).roundToInt()) {
        val w = r.nextDouble() * 2 - 1
        b0 = 0.99765 * b0 + w * 0.0990460
        b1 = 0.96300 * b1 + w * 0.2965164
        b2 = 0.57000 * b2 + w * 1.0526913
        amp * (b0 + b1 + b2 + w * 0.1848) * 0.25
    }
}

data class Adsr(
    val attackSec: Double,
    val decaySec: Double,
    val sustain: Double,
    val releaseSec: Double,
) {
    init {
        require(attackSec >= 0 && decaySec >= 0 && releaseSec >= 0 && sustain in 0.0..1.0)
    }

    /** Envolvente para una nota de [seconds]; release ocupa el tramo final. */
    fun render(
        seconds: Double,
        sr: Int = 48000,
    ): DoubleArray {
        val n = (seconds * sr).roundToInt()
        val a = (attackSec * sr).roundToInt()
        val d = (decaySec * sr).roundToInt()
        val rel = (releaseSec * sr).roundToInt()
        return DoubleArray(n) { i ->
            when {
                i < a -> if (a == 0) 1.0 else i.toDouble() / a
                i < a + d -> 1.0 - (1 - sustain) * (if (d == 0) 1.0 else (i - a).toDouble() / d)
                i >= n - rel -> sustain * (if (rel == 0) 0.0 else (n - i).toDouble() / rel)
                else -> sustain
            }
        }
    }
}

enum class FadeCurve { LINEAR, EQUAL_POWER, SMOOTHSTEP }

fun fadeGain(
    t: Double,
    curve: FadeCurve,
): Double {
    val x = t.coerceIn(0.0, 1.0)
    return when (curve) {
        FadeCurve.LINEAR -> x
        FadeCurve.EQUAL_POWER -> sin(x * PI / 2)
        FadeCurve.SMOOTHSTEP -> x * x * (3 - 2 * x)
    }
}

/** Aplica fade-in/out in-place sobre una copia. */
fun applyFades(
    samples: DoubleArray,
    fadeIn: Int,
    fadeOut: Int,
    curve: FadeCurve = FadeCurve.EQUAL_POWER,
): DoubleArray {
    val out = samples.copyOf()
    for (i in out.indices) {
        var g = 1.0
        if (fadeIn > 0 && i < fadeIn) g *= fadeGain(i.toDouble() / fadeIn, curve)
        if (fadeOut > 0 && i >= out.size - fadeOut) g *= fadeGain((out.size - 1 - i).toDouble() / fadeOut, curve)
        out[i] *= g
    }
    return out
}

fun peak(samples: DoubleArray): Double = samples.maxOfOrNull { abs(it) } ?: 0.0

fun rms(samples: DoubleArray): Double = if (samples.isEmpty()) 0.0 else sqrt(samples.sumOf { it * it } / samples.size)

fun crestDb(samples: DoubleArray): Double = linToDb(peak(samples)) - linToDb(rms(samples))

fun dcOffset(samples: DoubleArray): Double = if (samples.isEmpty()) 0.0 else samples.average()

fun removeDc(samples: DoubleArray): DoubleArray {
    val m = dcOffset(samples)
    return DoubleArray(samples.size) { samples[it] - m }
}

fun zeroCrossingRate(
    samples: DoubleArray,
    sr: Int,
): Double {
    if (samples.size < 2) return 0.0
    var c = 0
    for (i in 1 until samples.size) if ((samples[i - 1] < 0) != (samples[i] < 0)) c++
    return c.toDouble() / samples.size * sr / 2.0 // ≈ frecuencia fundamental en seno puro
}

/** Magnitud en una frecuencia exacta (Goertzel). Normalizada: seno amp A en freq -> ≈A. */
fun goertzel(
    samples: DoubleArray,
    freq: Double,
    sr: Int,
): Double {
    if (samples.isEmpty()) return 0.0
    val w = 2 * PI * freq / sr
    val coeff = 2 * cos(w)
    var s1 = 0.0
    var s2 = 0.0
    for (x in samples) {
        val s0 = x + coeff * s1 - s2
        s2 = s1
        s1 = s0
    }
    val power = s1 * s1 + s2 * s2 - coeff * s1 * s2
    return 2.0 * sqrt(maxOf(power, 0.0)) / samples.size
}

/** Espectro por bandas logarítmicas (Goertzel en centros), para verificar EQ sin FFT. */
fun bandMagnitudes(
    samples: DoubleArray,
    sr: Int,
    centers: List<Double>,
): List<Double> = centers.map { goertzel(samples, it, sr) }

/** Remuestreo lineal (calidad prototipo; documentado, no polifase). */
fun resampleLinear(
    samples: DoubleArray,
    fromSr: Int,
    toSr: Int,
): DoubleArray {
    require(fromSr > 0 && toSr > 0)
    if (samples.isEmpty() || fromSr == toSr) return samples.copyOf()
    val n = (samples.size.toDouble() * toSr / fromSr).roundToInt()
    return DoubleArray(n) { i ->
        val pos = i.toDouble() * fromSr / toSr
        val j = pos.toInt().coerceAtMost(samples.lastIndex)
        val frac = pos - j
        if (j >= samples.lastIndex) samples.last() else samples[j] * (1 - frac) + samples[j + 1] * frac
    }
}

/** Delay puro con lookahead: desplaza la señal [samples] a la derecha (ceros al inicio). */
fun delay(
    samples: DoubleArray,
    delaySamples: Int,
): DoubleArray {
    require(delaySamples >= 0)
    if (delaySamples == 0) return samples.copyOf()
    return DoubleArray(samples.size) { if (it < delaySamples) 0.0 else samples[it - delaySamples] }
}

fun mixInto(
    dst: DoubleArray,
    src: DoubleArray,
    atSample: Int,
    gain: Double = 1.0,
) {
    for (i in src.indices) {
        val j = atSample + i
        if (j in dst.indices) dst[j] += src[i] * gain
    }
}

/** Soft-clip tanh con drive en dB; salida acotada a (-1,1). */
fun softClip(
    x: Double,
    driveDb: Double = 0.0,
): Double = tanh(x * dbToLin(driveDb)).coerceIn(-0.9999999, 0.9999999)

fun softClipBlock(
    samples: DoubleArray,
    driveDb: Double = 0.0,
): DoubleArray = DoubleArray(samples.size) { softClip(samples[it], driveDb) }
