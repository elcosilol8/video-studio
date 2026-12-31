package com.rotalex.videostudio.core.engine.audio.dsp

import kotlin.math.*

/** Idea 68 v2 — compresor, gate/expander, limiter con lookahead, de-esser simple. */

enum class Detector { PEAK, RMS }

data class CompressorParams(
    val thresholdDb: Double = -18.0,
    val ratio: Double = 4.0,
    val attackMs: Double = 10.0,
    val releaseMs: Double = 120.0,
    val kneeDb: Double = 6.0,
    val makeupDb: Double = 0.0,
    val detector: Detector = Detector.PEAK,
    val lookaheadMs: Double = 0.0,
) {
    init {
        require(ratio >= 1.0 && attackMs >= 0 && releaseMs >= 0 && kneeDb >= 0 && lookaheadMs >= 0)
    }
}

/** Ganancia de reducción estática (dB, ≤0) para un nivel de entrada, con knee suave. */
fun staticGainReductionDb(
    levelDb: Double,
    p: CompressorParams,
): Double {
    val over = levelDb - p.thresholdDb
    val slope = 1.0 - 1.0 / p.ratio
    return when {
        p.kneeDb == 0.0 -> if (over > 0) -slope * over else 0.0
        over <= -p.kneeDb / 2 -> 0.0
        over >= p.kneeDb / 2 -> -slope * over
        else -> -slope * (over + p.kneeDb / 2).pow(2) / (2 * p.kneeDb)
    }
}

data class DynamicsResult(
    val samples: DoubleArray,
    val gainReductionDb: DoubleArray,
) {
    val maxReductionDb: Double get() = gainReductionDb.minOrNull() ?: 0.0
    val meanReductionDb: Double get() = if (gainReductionDb.isEmpty()) 0.0 else gainReductionDb.average()
}

/**
 * Compresor feed-forward. El detector ve la señal sin delay; con lookahead la
 * señal se retrasa y la ganancia llega antes que el transitorio.
 */
fun compress(
    input: DoubleArray,
    p: CompressorParams,
    sr: Double = 48000.0,
): DynamicsResult {
    val look = (p.lookaheadMs / 1000 * sr).roundToInt()
    val delayed = delay(input, look)
    val atk = onePoleCoeff(p.attackMs, sr)
    val rel = onePoleCoeff(p.releaseMs, sr)
    val rmsCoeff = onePoleCoeff(10.0, sr)
    var env = 0.0
    var grSmooth = 0.0
    var ms = 0.0
    val out = DoubleArray(input.size)
    val grTrace = DoubleArray(input.size)
    for (i in input.indices) {
        val level =
            when (p.detector) {
                Detector.PEAK -> abs(input[i])
                Detector.RMS -> {
                    ms += rmsCoeff * (input[i] * input[i] - ms)
                    sqrt(maxOf(ms, 0.0))
                }
            }
        // envolvente con attack/release sobre el nivel
        val c = if (level > env) atk else rel
        env += c * (level - env)
        val targetGr = staticGainReductionDb(linToDb(maxOf(env, 1e-12)), p)
        // suavizado de GR: atacar rápido (más reducción), soltar lento
        val gc = if (targetGr < grSmooth) atk else rel
        grSmooth += gc * (targetGr - grSmooth)
        grTrace[i] = grSmooth
        out[i] = delayed[i] * dbToLin(grSmooth + p.makeupDb)
    }
    return DynamicsResult(out, grTrace)
}

data class GateParams(
    val thresholdDb: Double = -40.0,
    val ratio: Double = 4.0, // expander bajo el umbral
    val attackMs: Double = 2.0,
    val releaseMs: Double = 80.0,
    val floorDb: Double = -60.0,
)

/** Gate/expander: bajo el umbral atenúa con pendiente (ratio-1), piso en floorDb. */
fun gate(
    input: DoubleArray,
    p: GateParams,
    sr: Double = 48000.0,
): DynamicsResult {
    val atk = onePoleCoeff(p.attackMs, sr)
    val rel = onePoleCoeff(p.releaseMs, sr)
    var env = 0.0
    var gr = 0.0
    val out = DoubleArray(input.size)
    val trace = DoubleArray(input.size)
    for (i in input.indices) {
        val level = abs(input[i])
        env += (if (level > env) atk else rel) * (level - env)
        val levelDb = linToDb(maxOf(env, 1e-12))
        val target =
            if (levelDb >= p.thresholdDb) {
                0.0
            } else {
                maxOf(p.floorDb, (levelDb - p.thresholdDb) * (p.ratio - 1.0))
            }
        gr += (if (target > gr) atk else rel) * (target - gr)
        trace[i] = gr
        out[i] = input[i] * dbToLin(gr)
    }
    return DynamicsResult(out, trace)
}

data class LimiterParams(
    val ceilingDb: Double = -1.0,
    val lookaheadMs: Double = 5.0,
    val releaseMs: Double = 60.0,
)

/**
 * Limiter brickwall con lookahead: la ganancia en la salida i es el mínimo de
 * la ganancia requerida por las muestras de entrada [i-look, i] (la señal se
 * retrasa `look`, así la ganancia ya bajó cuando el pico sale), con release
 * suavizado que nunca supera ese mínimo. Garantiza |out| <= techo sin clipping.
 */
fun limitLookahead(
    input: DoubleArray,
    p: LimiterParams = LimiterParams(),
    sr: Double = 48000.0,
): DynamicsResult {
    val ceiling = dbToLin(p.ceilingDb)
    val look = maxOf(1, (p.lookaheadMs / 1000 * sr).roundToInt())
    val n = input.size
    val required =
        DoubleArray(n) {
            val a = abs(input[it])
            if (a > ceiling) ceiling / a else 1.0
        }
    // minimo deslizante de required sobre [i-look, i] con deque monotona O(n)
    val windowMin = DoubleArray(n)
    val deque = ArrayDeque<Int>()
    for (i in 0 until n) {
        while (deque.isNotEmpty() && required[deque.last()] >= required[i]) deque.removeLast()
        deque.addLast(i)
        while (deque.isNotEmpty() && deque.first() < i - look) deque.removeFirst()
        windowMin[i] = required[deque.first()]
    }
    val rel = onePoleCoeff(p.releaseMs, sr)
    var gain = 1.0
    val out = DoubleArray(n)
    val trace = DoubleArray(n)
    for (i in 0 until n) {
        // ataque instantaneo hasta windowMin (hubo lookahead), release suave sin pasarlo
        gain = if (windowMin[i] < gain) windowMin[i] else minOf(windowMin[i], gain + rel * (1.0 - gain))
        val delayedSample = if (i >= look) input[i - look] else 0.0
        out[i] = delayedSample * gain
        trace[i] = linToDb(gain)
    }
    return DynamicsResult(out, trace)
}

/** Limiter simple sin delay (compat v1): escala global si el pico supera el techo. */
fun limit(
    samples: DoubleArray,
    ceilingDb: Double = -1.0,
): DoubleArray {
    val ceiling = dbToLin(ceilingDb)
    val pk = peak(samples)
    if (pk <= ceiling || pk == 0.0) return samples.copyOf()
    val g = ceiling / pk
    return DoubleArray(samples.size) { samples[it] * g }
}

/**
 * De-esser banda ancha simple: detecta energía 5-9 kHz vs total; si domina,
 * reduce ganancia global en ese instante. Aproximación documentada.
 */
fun deEss(
    input: DoubleArray,
    sr: Double = 48000.0,
    thresholdRatio: Double = 0.5,
    maxReductionDb: Double = 6.0,
): DynamicsResult {
    val bp = Biquad.of(BiquadType.BANDPASS, 6500.0, 0.8, sr)
    val atk = onePoleCoeff(1.0, sr)
    val rel = onePoleCoeff(40.0, sr)
    var envBand = 0.0
    var envTotal = 0.0
    var gr = 0.0
    val out = DoubleArray(input.size)
    val trace = DoubleArray(input.size)
    for (i in input.indices) {
        val band = abs(bp.process(input[i]))
        val total = abs(input[i])
        envBand += (if (band > envBand) atk else rel) * (band - envBand)
        envTotal += (if (total > envTotal) atk else rel) * (total - envTotal)
        val ratio = if (envTotal > 1e-9) envBand / envTotal else 0.0
        val target =
            if (ratio > thresholdRatio) {
                -maxReductionDb * ((ratio - thresholdRatio) / (1 - thresholdRatio)).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
        gr += (if (target < gr) atk else rel) * (target - gr)
        trace[i] = gr
        out[i] = input[i] * dbToLin(gr)
    }
    return DynamicsResult(out, trace)
}
