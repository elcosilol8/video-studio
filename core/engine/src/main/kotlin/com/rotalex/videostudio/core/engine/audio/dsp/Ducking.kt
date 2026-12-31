package com.rotalex.videostudio.core.engine.audio.dsp

import kotlin.math.*

/** Idea 68 v2 — ducking: por guion (intervalos) y por sidechain (envolvente de la voz). */

data class Interval(
    val startSample: Int,
    val endSample: Int,
) { // [start, end)
    init {
        require(startSample >= 0 && endSample >= startSample)
    }

    val length get() = endSample - startSample

    fun overlaps(other: Interval) = startSample < other.endSample && other.startSample < endSample
}

fun mergeIntervals(
    intervals: List<Interval>,
    gapSamples: Int = 0,
): List<Interval> {
    if (intervals.isEmpty()) return emptyList()
    val sorted = intervals.sortedBy { it.startSample }
    val out = mutableListOf<Interval>()
    var cur = sorted.first()
    for (iv in sorted.drop(1)) {
        if (iv.startSample <= cur.endSample + gapSamples) {
            cur = Interval(cur.startSample, maxOf(cur.endSample, iv.endSample))
        } else {
            out += cur
            cur = iv
        }
    }
    out += cur
    return out
}

data class DuckParams(
    val floorDb: Double = -12.0,
    val lookaheadMs: Double = 120.0,
    val attackMs: Double = 30.0,
    val releaseMs: Double = 250.0,
    val holdMs: Double = 80.0,
)

/**
 * Ganancia de ducking desde intervalos de voz conocidos (guion): baja con
 * anticipación [lookaheadMs] antes de cada entrada, sostiene en [floorDb]
 * durante voz+hold, y vuelve con release suave (smoothstep). Determinista.
 */
fun duckGainFromIntervals(
    totalSamples: Int,
    voice: List<Interval>,
    p: DuckParams = DuckParams(),
    sr: Double = 48000.0,
): DoubleArray {
    val floor = dbToLin(p.floorDb)
    val look = (p.lookaheadMs / 1000 * sr).roundToInt()
    val atk = maxOf(1, (p.attackMs / 1000 * sr).roundToInt())
    val rel = maxOf(1, (p.releaseMs / 1000 * sr).roundToInt())
    val hold = (p.holdMs / 1000 * sr).roundToInt()
    val g = DoubleArray(totalSamples) { 1.0 }
    for (iv in mergeIntervals(voice, hold)) {
        val duckStart = iv.startSample - look
        val fullStart = iv.startSample - look + atk // llega al piso antes de la voz si atk<look
        val fullEnd = iv.endSample + hold
        for (i in maxOf(0, duckStart) until minOf(totalSamples, fullEnd + rel)) {
            val target =
                when {
                    i < fullStart -> {
                        val t = if (atk == 0) 1.0 else (i - duckStart).toDouble() / atk
                        1.0 - (1 - floor) * fadeGain(t, FadeCurve.SMOOTHSTEP)
                    }
                    i < fullEnd -> floor
                    else -> floor + (1 - floor) * fadeGain((i - fullEnd).toDouble() / rel, FadeCurve.SMOOTHSTEP)
                }
            if (target < g[i]) g[i] = target
        }
    }
    return g
}

/** Compat v1: ducking desde máscara booleana por muestra. */
fun duckGain(
    voiceActive: BooleanArray,
    lookahead: Int,
    release: Int,
    floorDb: Double = -12.0,
): DoubleArray {
    val intervals = mutableListOf<Interval>()
    var start = -1
    for (i in voiceActive.indices) {
        if (voiceActive[i] && start < 0) start = i
        if (!voiceActive[i] && start >= 0) {
            intervals += Interval(start, i)
            start = -1
        }
    }
    if (start >= 0) intervals += Interval(start, voiceActive.size)
    // sr ficticio 1000 => ms == muestras
    return duckGainFromIntervals(
        voiceActive.size,
        intervals,
        DuckParams(floorDb, lookahead.toDouble(), lookahead.toDouble(), release.toDouble(), 0.0),
        sr = 1000.0,
    )
}

/** Detecta actividad de voz por envolvente + umbral con hangover. */
fun voiceActivity(
    voice: DoubleArray,
    thresholdDb: Double = -35.0,
    hangoverMs: Double = 120.0,
    sr: Double = 48000.0,
): List<Interval> {
    val thr = dbToLin(thresholdDb)
    val hang = (hangoverMs / 1000 * sr).roundToInt()
    val atk = onePoleCoeff(5.0, sr)
    val rel = onePoleCoeff(50.0, sr)
    var env = 0.0
    val active = BooleanArray(voice.size)
    for (i in voice.indices) {
        val l = abs(voice[i])
        env += (if (l > env) atk else rel) * (l - env)
        active[i] = env > thr
    }
    val intervals = mutableListOf<Interval>()
    var start = -1
    var lastActive = -1
    for (i in active.indices) {
        if (active[i]) {
            if (start < 0) start = i
            lastActive = i
        } else if (start >= 0 && i - lastActive > hang) {
            intervals += Interval(start, lastActive + 1)
            start = -1
        }
    }
    if (start >= 0) intervals += Interval(start, lastActive + 1)
    return intervals
}

/**
 * Ducking sidechain en vivo: la envolvente de la voz (adelantada [lookaheadMs]
 * respecto a la música, que se retrasa) controla la ganancia. Devuelve música
 * procesada ya alineada en el tiempo (con el delay aplicado) y la curva.
 */
fun duckSidechain(
    music: DoubleArray,
    voice: DoubleArray,
    p: DuckParams = DuckParams(),
    thresholdDb: Double = -30.0,
    sr: Double = 48000.0,
): DynamicsResult {
    val look = (p.lookaheadMs / 1000 * sr).roundToInt()
    val delayedMusic = delay(music, look)
    val atk = onePoleCoeff(p.attackMs, sr)
    val rel = onePoleCoeff(p.releaseMs, sr)
    val envAtk = onePoleCoeff(5.0, sr)
    val envRel = onePoleCoeff(60.0, sr)
    val thr = dbToLin(thresholdDb)
    val floor = dbToLin(p.floorDb)
    var env = 0.0
    var gain = 1.0
    var holdLeft = 0
    val hold = (p.holdMs / 1000 * sr).roundToInt()
    val out = DoubleArray(music.size)
    val trace = DoubleArray(music.size)
    for (i in music.indices) {
        val v = if (i < voice.size) abs(voice[i]) else 0.0
        env += (if (v > env) envAtk else envRel) * (v - env)
        if (env > thr) holdLeft = hold
        val target = if (env > thr || holdLeft > 0) floor else 1.0
        if (holdLeft > 0) holdLeft--
        gain += (if (target < gain) atk else rel) * (target - gain)
        out[i] = delayedMusic[i] * gain
        trace[i] = linToDb(gain)
    }
    return DynamicsResult(out, trace)
}

fun applyGainCurve(
    samples: DoubleArray,
    gain: DoubleArray,
): DoubleArray = DoubleArray(samples.size) { samples[it] * (if (it < gain.size) gain[it] else 1.0) }
