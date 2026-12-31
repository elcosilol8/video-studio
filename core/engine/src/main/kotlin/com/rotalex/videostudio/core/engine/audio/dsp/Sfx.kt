package com.rotalex.videostudio.core.engine.audio.dsp

import kotlin.math.*
import kotlin.random.Random

/** Idea 68 v2 — SFX por evento semántico: síntesis determinista + scheduling exacto. */

enum class SfxKind { CLICK, POP, BLIP, WHOOSH, RISER, HIT, SWEEP_DOWN, NOISE_BURST, DING, THUMP }

data class SfxEvent(
    val kind: SfxKind,
    val atSample: Int,
    val gainDb: Double = -6.0,
    val pan: Double = 0.0,
    val seed: Long = 1,
    val pitch: Double = 1.0,
    val tag: String = "",
) {
    init {
        require(atSample >= 0 && pitch > 0)
    }
}

/** Sintetiza un SFX mono. Mismo (kind, seed, pitch) = misma señal exacta. */
fun synthSfx(
    kind: SfxKind,
    sr: Int = 48000,
    seed: Long = 1,
    pitch: Double = 1.0,
): DoubleArray {
    val r = Random(seed)

    fun n(sec: Double) = (sec * sr).roundToInt()
    return when (kind) {
        SfxKind.CLICK ->
            DoubleArray(n(0.03)) { i ->
                val t = i.toDouble() / sr
                exp(-t * 300) * sin(2 * PI * 2000 * pitch * t)
            }
        SfxKind.POP ->
            DoubleArray(n(0.12)) { i ->
                val t = i.toDouble() / sr
                val f = 600 * pitch * exp(-t * 25) + 120
                exp(-t * 30) * sin(2 * PI * f * t)
            }
        SfxKind.BLIP -> applyFades(sine(880 * pitch, 0.09, sr, 0.8), n(0.005), n(0.03))
        SfxKind.DING ->
            DoubleArray(n(0.6)) { i ->
                val t = i.toDouble() / sr
                exp(-t * 6) * (0.7 * sin(2 * PI * 1568 * pitch * t) + 0.3 * sin(2 * PI * 2637 * pitch * t))
            }
        SfxKind.THUMP ->
            DoubleArray(n(0.25)) { i ->
                val t = i.toDouble() / sr
                val f = 120 * pitch * exp(-t * 18) + 45
                exp(-t * 16) * sin(2 * PI * f * t)
            }
        SfxKind.HIT -> {
            val noise = whiteNoise(0.2, sr, 0.6, seed)
            val body = synthSfx(SfxKind.THUMP, sr, seed, pitch)
            DoubleArray(n(0.25)) { i ->
                val t = i.toDouble() / sr
                (if (i < noise.size) noise[i] * exp(-t * 60) else 0.0) + (if (i < body.size) body[i] * 0.9 else 0.0)
            }
        }
        SfxKind.WHOOSH -> {
            val noise = whiteNoise(0.5, sr, 0.9, seed)
            // barrido de banda: one-pole LP con cutoff que sube y baja (aprox. con coeff variable)
            var y = 0.0
            DoubleArray(noise.size) { i ->
                val t = i.toDouble() / noise.size
                val coeff = 0.02 + 0.5 * sin(PI * t).pow(2)
                y += coeff * (noise[i] - y)
                y * sin(PI * t) * 1.6
            }
        }
        SfxKind.RISER -> {
            val tone = chirp(300 * pitch, 2400 * pitch, 0.8, sr, 0.5)
            DoubleArray(tone.size) { i -> tone[i] * (i.toDouble() / tone.size).pow(1.5) }
        }
        SfxKind.SWEEP_DOWN -> {
            val tone = chirp(1800 * pitch, 200 * pitch, 0.4, sr, 0.6)
            applyFades(tone, n(0.01), n(0.1))
        }
        SfxKind.NOISE_BURST -> {
            val noise = whiteNoise(0.15, sr, 0.8, seed)
            DoubleArray(noise.size) { i -> noise[i] * exp(-i.toDouble() / sr * 25) }
        }
    }
}

fun sfxDurationSamples(
    kind: SfxKind,
    sr: Int = 48000,
): Int = synthSfx(kind, sr).size

data class SfxPlacementReport(
    val placed: Int,
    val droppedByDensity: Int,
    val clippedSamples: Int,
)

/**
 * Coloca eventos en un mix estéreo (L,R) en muestra exacta. Política de
 * densidad: máximo [maxPerSecond] eventos en cualquier ventana de 1 s; el
 * exceso se descarta determinísticamente (orden de entrada) y se reporta.
 */
fun placeSfxEvents(
    left: DoubleArray,
    right: DoubleArray,
    events: List<SfxEvent>,
    sr: Int = 48000,
    maxPerSecond: Int = Int.MAX_VALUE,
): SfxPlacementReport {
    require(left.size == right.size)
    val accepted = mutableListOf<SfxEvent>()
    var dropped = 0
    for (e in events.sortedBy { it.atSample }) {
        val inWindow = accepted.count { e.atSample - it.atSample in 0 until sr }
        if (inWindow >= maxPerSecond) dropped++ else accepted += e
    }
    var clipped = 0
    for (e in accepted) {
        val sfx = synthSfx(e.kind, sr, e.seed, e.pitch)
        val g = dbToLin(e.gainDb)
        val (gl, gr) = panGains(e.pan)
        for (i in sfx.indices) {
            val j = e.atSample + i
            if (j in left.indices) {
                left[j] += sfx[i] * g * gl * sqrt(2.0)
                right[j] += sfx[i] * g * gr * sqrt(2.0)
            } else {
                clipped++
            }
        }
    }
    return SfxPlacementReport(accepted.size, dropped, clipped)
}

/** Compat v1 mono. */
fun placeSfx(
    mix: DoubleArray,
    sfx: DoubleArray,
    atSample: Int,
    gain: Double = 1.0,
) = mixInto(mix, sfx, atSample, gain)
