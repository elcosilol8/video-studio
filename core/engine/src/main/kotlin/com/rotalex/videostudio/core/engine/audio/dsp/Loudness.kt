package com.rotalex.videostudio.core.engine.audio.dsp

import kotlin.math.*

/**
 * Idea 68 v2 — loudness BS.1770: K-weighting (shelf + RLB), gating absoluto
 * (-70 LUFS) y relativo (-10 LU), momentary/short-term, LRA, true-peak 4x
 * con interpolación sinc ventana da. Coeficientes exactos a 48 kHz (tabla
 * BS.1770); a otros sr se recalculan por transformada bilineal del prototipo.
 */

private fun kWeightingCoeffs(sr: Double): Pair<BiquadCoeffs, BiquadCoeffs> {
    if (sr == 48000.0) {
        // Etapa 1: shelf de pre-énfasis; etapa 2: RLB high-pass (valores normativos 48k)
        val shelf = BiquadCoeffs(1.53512485958697, -2.69169618940638, 1.19839281085285, -1.69065929318241, 0.73248077421585)
        val rlb = BiquadCoeffs(1.0, -2.0, 1.0, -1.99004745483398, 0.99007225036621)
        return shelf to rlb
    }
    // Aproximación para otros sr: shelf +6dB ~1680Hz y HP ~38Hz (documentado, no normativo)
    val shelf = rbjCoeffs(BiquadType.HIGHSHELF, 1680.0, 0.7071, sr, 4.0)
    val rlb = rbjCoeffs(BiquadType.HIGHPASS, 38.0, 0.5, sr)
    return shelf to rlb
}

fun kWeighted(
    samples: DoubleArray,
    sr: Double = 48000.0,
): DoubleArray {
    val (shelf, rlb) = kWeightingCoeffs(sr)
    val f1 = Biquad(shelf)
    val f2 = Biquad(rlb)
    return DoubleArray(samples.size) { f2.process(f1.process(samples[it])) }
}

private fun blockLoudness(meanSquareSum: Double): Double =
    if (meanSquareSum <= 0) Double.NEGATIVE_INFINITY else -0.691 + 10 * log10(meanSquareSum)

/**
 * Loudness integrada con gating BS.1770 sobre canales (mono = 1, estéreo = 2,
 * pesos 1.0 por canal frontal). Bloques 400 ms, solape 75%.
 */
fun integratedLufs(
    channels: List<DoubleArray>,
    sr: Double = 48000.0,
): Double {
    require(channels.isNotEmpty())
    val weighted = channels.map { kWeighted(it, sr) }
    val n = weighted.minOf { it.size }
    val block = (0.400 * sr).roundToInt()
    val hop = (0.100 * sr).roundToInt()
    if (n == 0) return Double.NEGATIVE_INFINITY
    val blockEnergies = mutableListOf<Double>() // suma de mean-squares por canal
    if (n < block) {
        blockEnergies += weighted.sumOf { ch -> ch.sumOf { it * it } / n }
    } else {
        var start = 0
        while (start + block <= n) {
            var e = 0.0
            for (ch in weighted) {
                var s = 0.0
                for (i in start until start + block) s += ch[i] * ch[i]
                e += s / block
            }
            blockEnergies += e
            start += hop
        }
    }
    // Gate absoluto -70 LUFS
    val absGated = blockEnergies.filter { blockLoudness(it) > -70.0 }
    if (absGated.isEmpty()) return Double.NEGATIVE_INFINITY
    val ungated = blockLoudness(absGated.average())
    // Gate relativo -10 LU bajo el promedio sin gate relativo
    val relGated = absGated.filter { blockLoudness(it) > ungated - 10.0 }
    if (relGated.isEmpty()) return ungated
    return blockLoudness(relGated.average())
}

fun integratedLufsMono(
    samples: DoubleArray,
    sr: Double = 48000.0,
): Double = integratedLufs(listOf(samples), sr)

/** Aproximación v1 (RMS sin K ni gating), conservada para comparar. */
fun integratedLufsApprox(samples: DoubleArray): Double {
    if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
    val ms = samples.sumOf { it * it } / samples.size
    return if (ms <= 0) Double.NEGATIVE_INFINITY else -0.691 + 10 * log10(ms)
}

/** Serie momentary (400 ms) o short-term (3 s), hop 100 ms, sin gating. */
fun loudnessSeries(
    channels: List<DoubleArray>,
    windowSec: Double,
    sr: Double = 48000.0,
): DoubleArray {
    val weighted = channels.map { kWeighted(it, sr) }
    val n = weighted.minOf { it.size }
    val win = maxOf(1, (windowSec * sr).roundToInt())
    val hop = maxOf(1, (0.1 * sr).roundToInt())
    if (n < win) return doubleArrayOf(blockLoudness(weighted.sumOf { ch -> ch.sumOf { it * it } / maxOf(n, 1) }))
    val out = mutableListOf<Double>()
    var start = 0
    // sumas prefijas por canal para O(n)
    val prefix = weighted.map { ch -> DoubleArray(ch.size + 1).also { p -> for (i in ch.indices) p[i + 1] = p[i] + ch[i] * ch[i] } }
    while (start + win <= n) {
        var e = 0.0
        for (p in prefix) e += (p[start + win] - p[start]) / win
        out += blockLoudness(e)
        start += hop
    }
    return out.toDoubleArray()
}

fun momentaryLufs(
    channels: List<DoubleArray>,
    sr: Double = 48000.0,
) = loudnessSeries(channels, 0.4, sr)

fun shortTermLufs(
    channels: List<DoubleArray>,
    sr: Double = 48000.0,
) = loudnessSeries(channels, 3.0, sr)

/** Loudness Range (EBU R128): percentiles 10-95 de short-term con gates -70 / relativo -20. */
fun loudnessRange(
    channels: List<DoubleArray>,
    sr: Double = 48000.0,
): Double {
    val st = shortTermLufs(channels, sr).filter { it > -70.0 }
    if (st.size < 2) return 0.0
    val integrated = integratedLufs(channels, sr)
    val gated = st.filter { it > integrated - 20.0 }.sorted()
    if (gated.size < 2) return 0.0

    fun pct(p: Double): Double {
        val idx = p * (gated.size - 1)
        val lo = idx.toInt()
        val hi = minOf(lo + 1, gated.lastIndex)
        return gated[lo] + (gated[hi] - gated[lo]) * (idx - lo)
    }
    return pct(0.95) - pct(0.10)
}

/**
 * True-peak con sobremuestreo 4x por sinc ventaneado (Blackman, 16 taps por
 * fase). Devuelve dBTP. Detecta picos entre muestras que el sample-peak pierde.
 */
fun truePeakDb(
    samples: DoubleArray,
    oversample: Int = 4,
): Double {
    if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
    var pk = peak(samples)
    val taps = 16
    for (phase in 1 until oversample) {
        val frac = phase.toDouble() / oversample
        // coeficientes de interpolación para esta fase
        val coeffs =
            DoubleArray(2 * taps) { k ->
                val x = (k - taps + 1) - frac // distancia al punto interpolado
                val sinc = if (abs(x) < 1e-12) 1.0 else sin(PI * x) / (PI * x)
                val w = 0.42 - 0.5 * cos(2 * PI * k / (2 * taps - 1)) + 0.08 * cos(4 * PI * k / (2 * taps - 1))
                sinc * w
            }
        for (i in samples.indices) {
            var acc = 0.0
            var norm = 0.0
            for (k in coeffs.indices) {
                val j = i + k - taps + 1
                if (j in samples.indices) {
                    acc += samples[j] * coeffs[k]
                    norm += coeffs[k]
                }
            }
            if (norm != 0.0) pk = maxOf(pk, abs(acc / norm))
        }
    }
    return linToDb(pk)
}

data class LoudnessReport(
    val integratedLufs: Double,
    val momentaryMaxLufs: Double,
    val shortTermMaxLufs: Double,
    val loudnessRangeLu: Double,
    val samplePeakDb: Double,
    val truePeakDbtp: Double,
    val crestDb: Double,
)

fun analyzeLoudness(
    channels: List<DoubleArray>,
    sr: Double = 48000.0,
): LoudnessReport {
    val all = channels.flatMap { it.asIterable() }.toDoubleArray()
    return LoudnessReport(
        integratedLufs = integratedLufs(channels, sr),
        momentaryMaxLufs = momentaryLufs(channels, sr).maxOrNull() ?: Double.NEGATIVE_INFINITY,
        shortTermMaxLufs = shortTermLufs(channels, sr).maxOrNull() ?: Double.NEGATIVE_INFINITY,
        loudnessRangeLu = loudnessRange(channels, sr),
        samplePeakDb = linToDb(channels.maxOf { peak(it) }),
        truePeakDbtp = channels.maxOf { truePeakDb(it) },
        crestDb = crestDb(all),
    )
}

/**
 * Normaliza a [targetLufs] sin pasar [ceilingDbtp]: ganancia = min(la que pide
 * loudness, la que permite el true-peak). Devuelve canales nuevos + ganancia dB.
 */
fun normalizeLoudness(
    channels: List<DoubleArray>,
    targetLufs: Double = -14.0,
    ceilingDbtp: Double = -1.0,
    sr: Double = 48000.0,
): Pair<List<DoubleArray>, Double> {
    val current = integratedLufs(channels, sr)
    if (current == Double.NEGATIVE_INFINITY) return channels.map { it.copyOf() } to 0.0
    val tp = channels.maxOf { truePeakDb(it) }
    val gainDb = minOf(targetLufs - current, ceilingDbtp - tp)
    val g = dbToLin(gainDb)
    return channels.map { ch -> DoubleArray(ch.size) { ch[it] * g } } to gainDb
}
