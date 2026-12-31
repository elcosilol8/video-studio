package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Idea 40: mathematical audio laboratory. Everything is PCM synthesized
 * from formulas: formant voice, physical instruments, synthesized drums,
 * generative music, procedural Foley, convolution reverb with generated
 * impulse, binaural placement, data sonification, DTMF/morse and a spread
 * spectrum watermark. Deterministic (seeded), zero dependencies.
 * Honest limit: the formant voice is robotic by construction; it is an
 * effect/placeholder voice, not a replacement for a real TTS.
 */

const val DEFAULT_SAMPLE_RATE: Int = 44100

fun secondsToSamples(
    seconds: Double,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
): Int = max(0, (seconds * sampleRate).roundToInt())

/** ADSR envelope value at time t (seconds since note on, gate = note length). */
data class Adsr(
    val attack: Double = 0.01,
    val decay: Double = 0.12,
    val sustain: Double = 0.65,
    val release: Double = 0.18,
) {
    fun valueAt(
        t: Double,
        gateSeconds: Double,
    ): Double {
        if (t < 0.0) return 0.0
        return when {
            t < attack -> if (attack <= 0.0) 1.0 else t / attack
            t < attack + decay -> {
                val f = (t - attack) / max(1e-9, decay)
                1.0 - (1.0 - sustain) * f
            }
            t < gateSeconds -> sustain
            t < gateSeconds + release -> {
                val f = (t - gateSeconds) / max(1e-9, release)
                sustain * (1.0 - f)
            }
            else -> 0.0
        }
    }

    fun totalSeconds(gateSeconds: Double): Double = gateSeconds + release
}

enum class Waveform { SINE, TRIANGLE, SAW, SQUARE, PULSE }

fun oscillatorSample(
    wave: Waveform,
    phase: Double,
    pulseWidth: Double = 0.5,
): Double {
    val p = wrap01(phase)
    return when (wave) {
        Waveform.SINE -> sin(p * TAU)
        Waveform.TRIANGLE -> if (p < 0.5) p * 4.0 - 1.0 else 3.0 - p * 4.0
        Waveform.SAW -> p * 2.0 - 1.0
        Waveform.SQUARE -> if (p < 0.5) 1.0 else -1.0
        Waveform.PULSE -> if (p < pulseWidth) 1.0 else -1.0
    }
}

/** PolyBLEP anti-aliased saw/square for cleaner synth tones. */
fun polyBlepSaw(
    phase: Double,
    phaseInc: Double,
): Double {
    var value = 2.0 * wrap01(phase) - 1.0
    value -= polyBlep(wrap01(phase), phaseInc)
    return value
}

fun polyBlepSquare(
    phase: Double,
    phaseInc: Double,
): Double {
    val p = wrap01(phase)
    var value = if (p < 0.5) 1.0 else -1.0
    value += polyBlep(p, phaseInc)
    value -= polyBlep(wrap01(p + 0.5), phaseInc)
    return value
}

private fun polyBlep(
    t: Double,
    dt: Double,
): Double {
    if (dt <= 0.0) return 0.0
    return when {
        t < dt -> {
            val x = t / dt
            2.0 * x - x * x - 1.0
        }
        t > 1.0 - dt -> {
            val x = (t - 1.0) / dt
            x * x + 2.0 * x + 1.0
        }
        else -> 0.0
    }
}

/** RBJ biquad filter (lowpass/highpass/bandpass/peaking/resonator). */
class Biquad(
    private var b0: Double,
    private var b1: Double,
    private var b2: Double,
    private var a1: Double,
    private var a2: Double,
) {
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun process(input: Double): Double {
        val out = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = input
        y2 = y1
        y1 = out
        return out
    }

    fun processAll(samples: DoubleArray): DoubleArray = DoubleArray(samples.size) { process(samples[it]) }

    fun reset() {
        x1 = 0.0
        x2 = 0.0
        y1 = 0.0
        y2 = 0.0
    }

    companion object {
        private fun coeffs(
            type: Int,
            frequency: Double,
            q: Double,
            sampleRate: Int,
            gainDb: Double = 0.0,
        ): Biquad {
            val w = TAU * clamp(frequency, 10.0, sampleRate * 0.49) / sampleRate
            val alpha = sin(w) / (2.0 * max(0.05, q))
            val cosW = cos(w)
            val a = 10.0.pow(gainDb / 40.0)
            val coeffsList =
                when (type) {
                    0 ->
                        listOf( // lowpass
                            (1.0 - cosW) / 2.0,
                            1.0 - cosW,
                            (1.0 - cosW) / 2.0,
                            1.0 + alpha,
                            -2.0 * cosW,
                            1.0 - alpha,
                        )
                    1 ->
                        listOf( // highpass
                            (1.0 + cosW) / 2.0,
                            -(1.0 + cosW),
                            (1.0 + cosW) / 2.0,
                            1.0 + alpha,
                            -2.0 * cosW,
                            1.0 - alpha,
                        )
                    2 ->
                        listOf( // bandpass (constant 0 dB peak)
                            alpha,
                            0.0,
                            -alpha,
                            1.0 + alpha,
                            -2.0 * cosW,
                            1.0 - alpha,
                        )
                    else ->
                        listOf( // peaking
                            1.0 + alpha * a,
                            -2.0 * cosW,
                            1.0 - alpha * a,
                            1.0 + alpha / a,
                            -2.0 * cosW,
                            1.0 - alpha / a,
                        )
                }
            val a0 = coeffsList[3]
            return Biquad(
                coeffsList[0] / a0,
                coeffsList[1] / a0,
                coeffsList[2] / a0,
                coeffsList[4] / a0,
                coeffsList[5] / a0,
            )
        }

        fun lowpass(
            frequency: Double,
            q: Double = 0.707,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
        ): Biquad = coeffs(0, frequency, q, sampleRate)

        fun highpass(
            frequency: Double,
            q: Double = 0.707,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
        ): Biquad = coeffs(1, frequency, q, sampleRate)

        fun bandpass(
            frequency: Double,
            q: Double = 1.0,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
        ): Biquad = coeffs(2, frequency, q, sampleRate)

        fun peaking(
            frequency: Double,
            q: Double = 1.0,
            gainDb: Double = 6.0,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
        ): Biquad = coeffs(3, frequency, q, sampleRate, gainDb)

        /** Narrow resonator for formant synthesis (high Q bandpass, gain-compensated). */
        fun resonator(
            frequency: Double,
            bandwidth: Double,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
        ): Biquad {
            val q = frequency / max(20.0, bandwidth)
            val filter = coeffs(2, frequency, q, sampleRate)
            // Compensate peak gain so formants sum predictably.
            val gain = bandwidth / max(1.0, frequency) * 2.4
            return Biquad(
                filter.b0 * gain,
                filter.b1 * gain,
                filter.b2 * gain,
                filter.a1,
                filter.a2,
            )
        }
    }
}

fun onePoleLowpass(
    samples: DoubleArray,
    cutoffHz: Double,
    sampleRate: Int,
): DoubleArray {
    val alpha = 1.0 - exp(-TAU * cutoffHz / sampleRate)
    val out = DoubleArray(samples.size)
    var state = 0.0
    for (i in samples.indices) {
        state += alpha * (samples[i] - state)
        out[i] = state
    }
    return out
}

fun dcBlock(
    samples: DoubleArray,
    coefficient: Double = 0.995,
): DoubleArray {
    val out = DoubleArray(samples.size)
    var prevIn = 0.0
    var prevOut = 0.0
    for (i in samples.indices) {
        val y = samples[i] - prevIn + coefficient * prevOut
        out[i] = y
        prevIn = samples[i]
        prevOut = y
    }
    return out
}

fun softClip(
    samples: DoubleArray,
    drive: Double = 1.4,
): DoubleArray = DoubleArray(samples.size) { tanh(samples[it] * drive) / tanh(drive) }

fun normalize(
    samples: DoubleArray,
    targetPeak: Double = 0.92,
): DoubleArray {
    val peak = peakAmplitude(samples)
    if (peak < 1e-12) return samples.copyOf()
    val gain = targetPeak / peak
    return DoubleArray(samples.size) { samples[it] * gain }
}

fun mixInto(
    target: DoubleArray,
    source: DoubleArray,
    offsetSamples: Int,
    gain: Double = 1.0,
) {
    for (i in source.indices) {
        val pos = offsetSamples + i
        if (pos in target.indices) target[pos] += source[i] * gain
    }
}

fun fadeInOut(
    samples: DoubleArray,
    fadeSeconds: Double,
    sampleRate: Int,
): DoubleArray {
    val fade = secondsToSamples(fadeSeconds, sampleRate)
    if (fade <= 0) return samples.copyOf()
    return DoubleArray(samples.size) { i ->
        val inGain = clamp01(i.toDouble() / fade)
        val outGain = clamp01((samples.size - i).toDouble() / fade)
        samples[i] * min(inGain, outGain)
    }
}

/** MIDI note to frequency; A4 = 69 = 440 Hz. */
fun midiToFreq(midi: Double): Double = 440.0 * 2.0.pow((midi - 69.0) / 12.0)

fun freqToMidi(freq: Double): Double = 69.0 + 12.0 * (kotlin.math.ln(freq / 440.0) / kotlin.math.ln(2.0))

val NOTE_NAMES = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

fun noteName(midi: Int): String = NOTE_NAMES[((midi % 12) + 12) % 12] + (midi / 12 - 1)

enum class ScaleType(
    val intervals: IntArray,
) {
    MAJOR(intArrayOf(0, 2, 4, 5, 7, 9, 11)),
    MINOR(intArrayOf(0, 2, 3, 5, 7, 8, 10)),
    DORIAN(intArrayOf(0, 2, 3, 5, 7, 9, 10)),
    MIXOLYDIAN(intArrayOf(0, 2, 4, 5, 7, 9, 10)),
    PENTATONIC_MAJOR(intArrayOf(0, 2, 4, 7, 9)),
    PENTATONIC_MINOR(intArrayOf(0, 3, 5, 7, 10)),
    BLUES(intArrayOf(0, 3, 5, 6, 7, 10)),
    WHOLE_TONE(intArrayOf(0, 2, 4, 6, 8, 10)),
    CHROMATIC(intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)),
}

fun scaleNote(
    rootMidi: Int,
    scale: ScaleType,
    degree: Int,
): Int {
    val size = scale.intervals.size
    val octave = floor(degree.toDouble() / size).toInt()
    val index = ((degree % size) + size) % size
    return rootMidi + octave * 12 + scale.intervals[index]
}

/** Chord as scale degrees (triad/seventh) over a root. */
fun chordNotes(
    rootMidi: Int,
    scale: ScaleType,
    degree: Int,
    seventh: Boolean = false,
): List<Int> {
    val base = listOf(0, 2, 4) + if (seventh) listOf(6) else emptyList()
    return base.map { scaleNote(rootMidi, scale, degree + it) }
}

/**
 * Formant voice: glottal pulse train (or noise for whisper/fricatives)
 * through parallel resonators at vowel formant frequencies. Phoneme table
 * covers Spanish vowels and common consonants; text is mapped grapheme by
 * grapheme with simple rules (a teaching-grade G2P, declared as such).
 */
data class FormantSet(
    val f1: Double,
    val f2: Double,
    val f3: Double,
    val bandwidth: Double = 90.0,
)

object Phonemes {
    val VOWELS: Map<Char, FormantSet> =
        mapOf(
            'a' to FormantSet(730.0, 1090.0, 2440.0),
            'e' to FormantSet(530.0, 1840.0, 2480.0),
            'i' to FormantSet(270.0, 2290.0, 3010.0),
            'o' to FormantSet(570.0, 840.0, 2410.0),
            'u' to FormantSet(300.0, 870.0, 2240.0),
        )

    // Nasals/liquids: lower, narrower formants.
    val SONORANTS: Map<Char, FormantSet> =
        mapOf(
            'm' to FormantSet(250.0, 1000.0, 2200.0, 70.0),
            'n' to FormantSet(250.0, 1400.0, 2400.0, 70.0),
            'l' to FormantSet(360.0, 1300.0, 2600.0, 80.0),
            'r' to FormantSet(420.0, 1250.0, 2400.0, 90.0),
            'y' to FormantSet(280.0, 2100.0, 2900.0, 80.0),
            'w' to FormantSet(300.0, 700.0, 2200.0, 80.0),
        )
    val FRICATIVE_CENTER: Map<Char, Double> =
        mapOf(
            's' to 6200.0,
            'f' to 5200.0,
            'j' to 1800.0,
            'x' to 1800.0,
            'z' to 5600.0,
            'v' to 4200.0,
        )
    val PLOSIVES = setOf('p', 't', 'k', 'b', 'd', 'g')
    val VOICED_PLOSIVES = setOf('b', 'd', 'g')
}

data class VoiceParams(
    val basePitchHz: Double = 118.0,
    val pitchRange: Double = 0.22,
    val formantShift: Double = 1.0,
    val breathiness: Double = 0.12,
    val speed: Double = 1.0,
    val whisper: Boolean = false,
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
) {
    companion object {
        val NARRATOR = VoiceParams(112.0, 0.18, 0.97, 0.08)
        val BRIGHT = VoiceParams(196.0, 0.28, 1.14, 0.14)
        val DEEP = VoiceParams(84.0, 0.14, 0.86, 0.05)
        val ROBOT = VoiceParams(132.0, 0.02, 1.0, 0.0)
        val CHILD = VoiceParams(262.0, 0.34, 1.32, 0.18)
        val WHISPER = VoiceParams(150.0, 0.1, 1.05, 1.0, whisper = true)
    }
}

class FormantVoice(
    private val params: VoiceParams = VoiceParams(),
) {
    data class Segment(
        val phoneme: Char,
        val startSeconds: Double,
        val durationSeconds: Double,
        val pitchHz: Double,
    )

    /** Grapheme-to-segment plan with declination + question rise intonation. */
    fun plan(text: String): List<Segment> {
        val segments = ArrayList<Segment>()
        var cursor = 0.0
        val words = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val totalChars = max(1, words.sumOf { it.length })
        var charIndex = 0
        val question = text.trim().endsWith("?")
        words.forEachIndexed { wi, word ->
            for (ch in word) {
                val progress = charIndex.toDouble() / totalChars
                var pitch =
                    params.basePitchHz *
                        (1.0 + params.pitchRange * (0.5 - progress))
                if (question && progress > 0.78) {
                    pitch *= 1.0 + (progress - 0.78) * 1.5
                }
                // Stress: first vowel of each word gets pitch + length bump.
                val isVowel = ch in Phonemes.VOWELS
                val duration =
                    when {
                        isVowel -> 0.115
                        ch in Phonemes.SONORANTS -> 0.075
                        ch in Phonemes.FRICATIVE_CENTER -> 0.095
                        ch in Phonemes.PLOSIVES -> 0.070
                        ch in ".,;:!?¡¿" -> 0.16
                        else -> 0.055
                    } / params.speed
                if (ch.isLetter() || ch in ".,;:!?") {
                    segments.add(Segment(ch, cursor, duration, pitch))
                    cursor += duration
                }
                charIndex++
            }
            if (wi < words.size - 1) cursor += 0.055 / params.speed
        }
        return segments
    }

    fun totalDuration(text: String): Double = plan(text).maxOfOrNull { it.startSeconds + it.durationSeconds } ?: 0.0

    fun synthesize(
        text: String,
        seed: Long = 5L,
    ): DoubleArray {
        val segments = plan(text)
        val total = (segments.maxOfOrNull { it.startSeconds + it.durationSeconds } ?: 0.0) + 0.08
        val out = DoubleArray(secondsToSamples(total, params.sampleRate))
        val rng = Rng(seed)
        var currentFormants = FormantSet(500.0, 1500.0, 2500.0)
        // Resonator bank rebuilt per segment; state carries via short crossfade
        // of excitation amplitude instead (declared simplification).
        for (segment in segments) {
            renderSegment(out, segment, rng) { formants ->
                currentFormants = formants
            }
        }
        return normalize(dcBlock(out), 0.88)
    }

    private fun renderSegment(
        out: DoubleArray,
        segment: Segment,
        rng: Rng,
        onFormants: (FormantSet) -> Unit,
    ) {
        val sr = params.sampleRate
        val start = secondsToSamples(segment.startSeconds, sr)
        val count = secondsToSamples(segment.durationSeconds, sr)
        val ch = segment.phoneme
        val fade = max(1, secondsToSamples(0.012, sr))

        fun envelope(i: Int): Double {
            val attack = clamp01(i.toDouble() / fade)
            val release = clamp01((count - i).toDouble() / fade)
            return min(attack, release)
        }
        when {
            ch in Phonemes.VOWELS || ch in Phonemes.SONORANTS -> {
                val base = Phonemes.VOWELS[ch] ?: Phonemes.SONORANTS.getValue(ch)
                val formants =
                    FormantSet(
                        base.f1 * params.formantShift,
                        base.f2 * params.formantShift,
                        base.f3 * params.formantShift,
                        base.bandwidth,
                    )
                onFormants(formants)
                val resonators =
                    listOf(
                        Biquad.resonator(formants.f1, formants.bandwidth, sr),
                        Biquad.resonator(formants.f2, formants.bandwidth * 1.3, sr),
                        Biquad.resonator(formants.f3, formants.bandwidth * 1.7, sr),
                    )
                val gains = doubleArrayOf(1.0, 0.55, 0.28)
                var phase = 0.0
                for (i in 0 until count) {
                    val pos = start + i
                    if (pos !in out.indices) break
                    val t = i.toDouble() / sr
                    val vibrato = 1.0 + 0.006 * sin(TAU * 5.2 * (segment.startSeconds + t))
                    val f0 = segment.pitchHz * vibrato
                    phase += f0 / sr
                    val excitation =
                        if (params.whisper) {
                            (rng.nextDouble() * 2.0 - 1.0) * 0.8
                        } else {
                            glottalPulse(wrap01(phase)) +
                                (rng.nextDouble() * 2.0 - 1.0) * params.breathiness * 0.35
                        }
                    var sample = 0.0
                    for (r in resonators.indices) {
                        sample += resonators[r].process(excitation) * gains[r]
                    }
                    out[pos] += sample * envelope(i) * 0.85
                }
            }
            ch in Phonemes.FRICATIVE_CENTER -> {
                val center = Phonemes.FRICATIVE_CENTER.getValue(ch)
                val filter = Biquad.bandpass(center, 0.9, sr)
                val high = Biquad.highpass(center * 0.55, 0.707, sr)
                for (i in 0 until count) {
                    val pos = start + i
                    if (pos !in out.indices) break
                    val noise = rng.nextDouble() * 2.0 - 1.0
                    out[pos] += high.process(filter.process(noise)) * envelope(i) * 0.55
                }
            }
            ch in Phonemes.PLOSIVES -> {
                // Closure silence then burst; voiced plosives add a voicing bar.
                val burstAt = (count * 0.62).toInt()
                val filter =
                    Biquad.bandpass(
                        when (ch) {
                            'p', 'b' -> 900.0
                            't', 'd' -> 3200.0
                            else -> 2100.0
                        },
                        1.1,
                        sr,
                    )
                var phase = 0.0
                for (i in 0 until count) {
                    val pos = start + i
                    if (pos !in out.indices) break
                    var sample = 0.0
                    if (ch in Phonemes.VOICED_PLOSIVES && i < burstAt) {
                        phase += segment.pitchHz / sr
                        sample += glottalPulse(wrap01(phase)) * 0.16
                    }
                    if (i >= burstAt) {
                        val burstEnv = exp(-(i - burstAt).toDouble() / (sr * 0.012))
                        sample += filter.process(rng.nextDouble() * 2.0 - 1.0) * burstEnv * 0.9
                    }
                    out[pos] += sample * envelope(i)
                }
            }
            else -> Unit // punctuation = pause
        }
    }

    /** Rosenberg-style glottal pulse, one period in phase 0..1. */
    fun glottalPulse(phase: Double): Double =
        when {
            phase < 0.42 -> {
                val x = phase / 0.42
                sin(PI * x) * 0.9
            }
            phase < 0.62 -> {
                val x = (phase - 0.42) / 0.20
                (1.0 - x) * (1.0 - x) * 0.9 - x * 0.25
            }
            else -> -0.04 * sin((phase - 0.62) / 0.38 * PI)
        }

    /** Singing vowel: sustained formants with vibrato + pitch glide. */
    fun singVowel(
        vowel: Char,
        fromHz: Double,
        toHz: Double,
        durationSeconds: Double,
        seed: Long = 9L,
    ): DoubleArray {
        val sr = params.sampleRate
        val count = secondsToSamples(durationSeconds, sr)
        val out = DoubleArray(count)
        val base = Phonemes.VOWELS[vowel.lowercaseChar()] ?: Phonemes.VOWELS.getValue('a')
        val formants =
            FormantSet(
                base.f1 * params.formantShift,
                base.f2 * params.formantShift,
                base.f3 * params.formantShift,
                base.bandwidth,
            )
        val resonators =
            listOf(
                Biquad.resonator(formants.f1, formants.bandwidth, sr),
                Biquad.resonator(formants.f2, formants.bandwidth * 1.3, sr),
                Biquad.resonator(formants.f3, formants.bandwidth * 1.7, sr),
            )
        val gains = doubleArrayOf(1.0, 0.55, 0.28)
        val adsr = Adsr(0.06, 0.15, 0.85, 0.22)
        val rng = Rng(seed)
        var phase = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sr
            val f = clamp01(t / durationSeconds)
            val glide = exp(lerp(kotlin.math.ln(fromHz), kotlin.math.ln(toHz), f))
            val vibratoDepth = clamp01((t - 0.25) / 0.4) * 0.008
            val f0 = glide * (1.0 + vibratoDepth * sin(TAU * 5.4 * t))
            phase += f0 / sr
            val excitation =
                glottalPulse(wrap01(phase)) +
                    (rng.nextDouble() * 2.0 - 1.0) * params.breathiness * 0.2
            var sample = 0.0
            for (r in resonators.indices) {
                sample += resonators[r].process(excitation) * gains[r]
            }
            out[i] = sample * adsr.valueAt(t, durationSeconds - 0.22) * 0.85
        }
        return normalize(dcBlock(out), 0.88)
    }

    /** Choir: detuned formant voices stacked on a chord. */
    fun choir(
        vowel: Char,
        midiNotes: List<Int>,
        durationSeconds: Double,
        seed: Long = 15L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, params.sampleRate)
        val out = DoubleArray(count)
        midiNotes.forEachIndexed { i, midi ->
            val detune = 1.0 + (hashSigned(seed, i.toLong())) * 0.004
            val freq = midiToFreq(midi.toDouble()) * detune
            val voice = singVowel(vowel, freq, freq, durationSeconds, seed + i * 31L)
            mixInto(out, voice, 0, 1.0 / max(1, midiNotes.size))
        }
        return normalize(out, 0.9)
    }
}

/** Vocoder: modulator band energies drive carrier band gains (robot voice). */
fun vocoder(
    modulator: DoubleArray,
    carrierFreqHz: Double = 110.0,
    bands: Int = 12,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
    seed: Long = 3L,
): DoubleArray {
    val out = DoubleArray(modulator.size)
    val edges =
        (0..bands).map { b ->
            160.0 * Math.pow(5200.0 / 160.0, b.toDouble() / bands)
        }
    val rng = Rng(seed)
    var phase = 0.0
    // Precompute modulator envelopes per band with one-pole followers.
    val envelopes = Array(bands) { DoubleArray(modulator.size) }
    for (band in 0 until bands) {
        val center = sqrt(edges[band] * edges[band + 1])
        val filter = Biquad.bandpass(center, 1.6, sampleRate)
        var env = 0.0
        val attack = 1.0 - exp(-1.0 / (0.004 * sampleRate))
        val release = 1.0 - exp(-1.0 / (0.045 * sampleRate))
        for (i in modulator.indices) {
            val rectified = abs(filter.process(modulator[i]))
            env += (if (rectified > env) attack else release) * (rectified - env)
            envelopes[band][i] = env
        }
    }
    val carrierFilters =
        (0 until bands).map { band ->
            Biquad.bandpass(sqrt(edges[band] * edges[band + 1]), 1.6, sampleRate)
        }
    for (i in modulator.indices) {
        phase += carrierFreqHz / sampleRate
        val carrier =
            polyBlepSaw(phase, carrierFreqHz / sampleRate) * 0.8 +
                (rng.nextDouble() * 2.0 - 1.0) * 0.12
        var sample = 0.0
        for (band in 0 until bands) {
            sample += carrierFilters[band].process(carrier) * envelopes[band][i] * 2.6
        }
        out[i] = sample
    }
    return normalize(dcBlock(out), 0.9)
}

/**
 * Physical-model instruments: Karplus-Strong string, waveguide tube,
 * membrane modes, additive bell, FM bass, additive pad.
 */
object Instruments {
    fun karplusStrong(
        frequencyHz: Double,
        durationSeconds: Double,
        damping: Double = 0.996,
        brightness: Double = 0.5,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 21L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val period = max(2, (sampleRate / frequencyHz).roundToInt())
        val rng = Rng(seed)
        val delay =
            DoubleArray(period) { i ->
                (rng.nextDouble() * 2.0 - 1.0) * 0.8 +
                    0.45 * sin(TAU * i / period)
            }
        // Brightness: pre-filter the excitation burst.
        if (brightness < 0.99) {
            var prev = 0.0
            for (i in delay.indices) {
                val filtered = delay[i] * brightness + prev * (1.0 - brightness)
                prev = delay[i]
                delay[i] = filtered
            }
        }
        val out = DoubleArray(count)
        var index = 0
        for (i in 0 until count) {
            val current = delay[index]
            val next = delay[(index + 1) % period]
            out[i] = current
            delay[index] = damping * 0.5 * (current + next)
            index = (index + 1) % period
        }
        return fadeInOut(normalize(dcBlock(out), 0.9), 0.004, sampleRate)
    }

    /** Closed-open tube (clarinet-ish): odd harmonics from a delay loop. */
    fun tube(
        frequencyHz: Double,
        durationSeconds: Double,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 23L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val period = max(4, (sampleRate / frequencyHz).roundToInt())
        val rng = Rng(seed)
        val delay = DoubleArray(period) { (rng.nextDouble() * 2.0 - 1.0) * 0.4 }
        val out = DoubleArray(count)
        var index = 0
        val adsr = Adsr(0.03, 0.1, 0.8, 0.14)
        for (i in 0 until count) {
            val current = delay[index]
            val next = delay[(index + 1) % period]
            val t = i.toDouble() / sampleRate
            val breath = adsr.valueAt(t, durationSeconds - 0.14)
            out[i] = current * breath
            // Inverting reflection at the open end -> odd harmonics.
            delay[index] = -0.996 * (0.5 * (current + next)) +
                (rng.nextDouble() * 2.0 - 1.0) * 0.012 * breath
            index = (index + 1) % period
        }
        return normalize(dcBlock(out), 0.88)
    }

    /** Circular membrane: Bessel-zero mode ratios, exponential decays. */
    fun membrane(
        fundamentalHz: Double = 98.0,
        durationSeconds: Double = 1.1,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 27L,
    ): DoubleArray {
        val ratios = doubleArrayOf(1.0, 1.594, 2.136, 2.295, 2.653, 2.918, 3.500, 3.598)
        val gains = doubleArrayOf(1.0, 0.72, 0.55, 0.48, 0.36, 0.30, 0.22, 0.18)
        val count = secondsToSamples(durationSeconds, sampleRate)
        val out = DoubleArray(count)
        val rng = Rng(seed)
        val phases = DoubleArray(ratios.size) { rng.nextDouble() * TAU }
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            var sample = 0.0
            for (m in ratios.indices) {
                val decay = exp(-t * (2.6 + ratios[m] * 1.9))
                sample += sin(TAU * fundamentalHz * ratios[m] * t + phases[m]) *
                    gains[m] * decay
            }
            // Stick noise transient.
            if (t < 0.018) {
                sample += (rng.nextDouble() * 2.0 - 1.0) * exp(-t * 260.0) * 0.5
            }
            out[i] = sample
        }
        return normalize(out, 0.92)
    }

    /** Additive bell with inharmonic partials. */
    fun bell(
        fundamentalHz: Double = 523.25,
        durationSeconds: Double = 2.4,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): DoubleArray {
        val partials =
            listOf(
                0.5 to 0.55,
                1.0 to 1.0,
                1.19 to 0.62,
                1.56 to 0.48,
                2.01 to 0.40,
                2.66 to 0.28,
                3.36 to 0.18,
                4.07 to 0.11,
            )
        val count = secondsToSamples(durationSeconds, sampleRate)
        val out = DoubleArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            var sample = 0.0
            for ((ratio, gain) in partials) {
                val decay = exp(-t * (0.9 + ratio * 0.85))
                sample += sin(TAU * fundamentalHz * ratio * t) * gain * decay
            }
            out[i] = sample * clamp01(t / 0.003)
        }
        return normalize(out, 0.9)
    }

    /** FM bass: modulator index decays, classic DX-style pluck. */
    fun fmBass(
        frequencyHz: Double,
        durationSeconds: Double = 0.7,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val out = DoubleArray(count)
        val adsr = Adsr(0.004, 0.22, 0.42, 0.16)
        var carrierPhase = 0.0
        var modPhase = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val index = 3.6 * exp(-t * 6.5) + 0.35
            modPhase += frequencyHz * 1.0 / sampleRate
            carrierPhase += frequencyHz / sampleRate
            val mod = sin(modPhase * TAU) * index
            val sample = sin(carrierPhase * TAU + mod)
            out[i] = sample * adsr.valueAt(t, durationSeconds - 0.16)
        }
        return normalize(softClip(out, 1.25), 0.92)
    }

    /** Additive pad: detuned saws through a slow lowpass sweep. */
    fun pad(
        midiNotes: List<Int>,
        durationSeconds: Double = 3.0,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 33L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val out = DoubleArray(count)
        val adsr = Adsr(0.55, 0.4, 0.82, 0.8)
        midiNotes.forEachIndexed { ni, midi ->
            val baseFreq = midiToFreq(midi.toDouble())
            for (detuneCents in listOf(-7.0, 0.0, 7.0)) {
                val freq = baseFreq * 2.0.pow(detuneCents / 1200.0)
                var phase = hash01(seed, ni.toLong(), detuneCents.toLong())
                for (i in 0 until count) {
                    phase += freq / sampleRate
                    out[i] += polyBlepSaw(phase, freq / sampleRate) *
                        0.16 / max(1, midiNotes.size)
                }
            }
        }
        // Slow filter sweep via time-varying one-pole.
        val filtered = DoubleArray(count)
        var state = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val cutoff = 620.0 + 520.0 * (0.5 + 0.5 * sin(TAU * 0.11 * t))
            val alpha = 1.0 - exp(-TAU * cutoff / sampleRate)
            state += alpha * (out[i] - state)
            filtered[i] = state * adsr.valueAt(t, durationSeconds - 0.8)
        }
        return normalize(dcBlock(filtered), 0.88)
    }

    /** Plucked synth lead (saw + resonant filter envelope). */
    fun synthPluck(
        frequencyHz: Double,
        durationSeconds: Double = 0.55,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val raw = DoubleArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            phase += frequencyHz / sampleRate
            raw[i] = polyBlepSaw(phase, frequencyHz / sampleRate)
        }
        val out = DoubleArray(count)
        var state = 0.0
        var state2 = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val cutoff = 380.0 + 3400.0 * exp(-t * 9.0)
            val alpha = 1.0 - exp(-TAU * cutoff / sampleRate)
            state += alpha * (raw[i] - state)
            state2 += alpha * (state - state2)
            out[i] = state2 * exp(-t * 3.4) * clamp01(t / 0.003)
        }
        return normalize(dcBlock(out), 0.9)
    }
}

/** Synthesized drum kit: kick, snare, hats, clap, tom, shaker. */
object Drums {
    fun kick(
        durationSeconds: Double = 0.42,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        punch: Double = 1.0,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val out = DoubleArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val freq = 44.0 + 118.0 * punch * exp(-t * 32.0)
            phase += freq / sampleRate
            val amp = exp(-t * 8.5)
            val click = if (t < 0.006) (1.0 - t / 0.006) * 0.5 else 0.0
            out[i] = sin(phase * TAU) * amp + click * sin(TAU * 1900.0 * t)
        }
        return normalize(softClip(out, 1.6), 0.95)
    }

    fun snare(
        durationSeconds: Double = 0.30,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 41L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val band = Biquad.bandpass(1850.0, 0.8, sampleRate).processAll(noise)
        val high = Biquad.highpass(1400.0, 0.707, sampleRate).processAll(noise)
        val out = DoubleArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val body = sin(TAU * 186.0 * t) * exp(-t * 34.0) * 0.85
            val snap = (band[i] * 0.9 + high[i] * 0.55) * exp(-t * 17.0)
            out[i] = body + snap
        }
        return normalize(out, 0.92)
    }

    fun hat(
        open: Boolean = false,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 43L,
    ): DoubleArray {
        val duration = if (open) 0.55 else 0.07
        val count = secondsToSamples(duration, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val high = Biquad.highpass(7800.0, 0.707, sampleRate).processAll(noise)
        val decayRate = if (open) 8.0 else 52.0
        val out =
            DoubleArray(count) { i ->
                val t = i.toDouble() / sampleRate
                high[i] * exp(-t * decayRate) * clamp01(t / 0.0015)
            }
        return normalize(out, 0.72)
    }

    fun clap(
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 47L,
    ): DoubleArray {
        val duration = 0.38
        val count = secondsToSamples(duration, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val band = Biquad.bandpass(1150.0, 1.7, sampleRate).processAll(noise)
        val out = DoubleArray(count)
        val bursts = doubleArrayOf(0.0, 0.011, 0.023, 0.036)
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            var env = exp(-max(0.0, t - 0.036) * 13.0) * if (t >= 0.036) 1.0 else 0.0
            for (burst in bursts) {
                if (t >= burst) env += exp(-(t - burst) * 190.0) * 0.85
            }
            out[i] = band[i] * min(1.3, env)
        }
        return normalize(out, 0.9)
    }

    fun tom(
        frequencyHz: Double = 132.0,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): DoubleArray {
        val duration = 0.55
        val count = secondsToSamples(duration, sampleRate)
        val out = DoubleArray(count)
        var phase = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val freq = frequencyHz * (1.0 + 0.42 * exp(-t * 26.0))
            phase += freq / sampleRate
            out[i] = sin(phase * TAU) * exp(-t * 7.2) +
                sin(phase * TAU * 1.5) * exp(-t * 13.0) * 0.32
        }
        return normalize(out, 0.9)
    }

    fun shaker(
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 53L,
    ): DoubleArray {
        val duration = 0.24
        val count = secondsToSamples(duration, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val band = Biquad.bandpass(6200.0, 1.1, sampleRate).processAll(noise)
        val out =
            DoubleArray(count) { i ->
                val t = i.toDouble() / sampleRate
                val env = sin(PI * clamp01(t / duration)).pow(1.6)
                band[i] * env
            }
        return normalize(out, 0.66)
    }
}

/** Step sequencer pattern: rows of instruments, 16th-note grid. */
data class DrumPattern(
    val bpm: Double,
    val stepsPerBar: Int = 16,
    val kick: Set<Int> = setOf(0, 8),
    val snare: Set<Int> = setOf(4, 12),
    val hat: Set<Int> = setOf(0, 2, 4, 6, 8, 10, 12, 14),
    val openHat: Set<Int> = setOf(14),
    val clap: Set<Int> = emptySet(),
    val swing: Double = 0.0,
) {
    companion object {
        val FOUR_ON_FLOOR =
            DrumPattern(
                bpm = 124.0,
                kick = setOf(0, 4, 8, 12),
                snare = setOf(4, 12),
                hat = setOf(2, 6, 10, 14),
                openHat = setOf(14),
            )
        val BOOM_BAP =
            DrumPattern(
                bpm = 88.0,
                kick = setOf(0, 7, 10),
                snare = setOf(4, 12),
                hat = (0 until 16 step 2).toSet(),
                openHat = emptySet(),
                swing = 0.16,
            )
        val REGGAETON =
            DrumPattern(
                bpm = 94.0,
                kick = setOf(0, 8),
                snare = setOf(3, 6, 11, 14),
                hat = (0 until 16 step 2).toSet(),
                openHat = emptySet(),
            )
        val HALF_TIME =
            DrumPattern(
                bpm = 140.0,
                kick = setOf(0, 10),
                snare = setOf(8),
                hat = setOf(0, 3, 6, 8, 11, 14),
                openHat = setOf(14),
            )
    }
}

fun renderDrumPattern(
    pattern: DrumPattern,
    bars: Int = 2,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
    seed: Long = 59L,
): DoubleArray {
    val secondsPerStep = 60.0 / pattern.bpm / 4.0
    val totalSteps = pattern.stepsPerBar * bars
    val totalSeconds = totalSteps * secondsPerStep + 0.6
    val out = DoubleArray(secondsToSamples(totalSeconds, sampleRate))
    val kick = Drums.kick(sampleRate = sampleRate)
    val snare = Drums.snare(sampleRate = sampleRate, seed = seed)
    val hat = Drums.hat(sampleRate = sampleRate, seed = seed + 1)
    val openHat = Drums.hat(open = true, sampleRate = sampleRate, seed = seed + 2)
    val clap = Drums.clap(sampleRate = sampleRate, seed = seed + 3)
    for (step in 0 until totalSteps) {
        val inBar = step % pattern.stepsPerBar
        val swingDelay = if (step % 2 == 1) pattern.swing * secondsPerStep else 0.0
        val offset = secondsToSamples(step * secondsPerStep + swingDelay, sampleRate)
        if (inBar in pattern.kick) mixInto(out, kick, offset, 0.95)
        if (inBar in pattern.snare) mixInto(out, snare, offset, 0.85)
        if (inBar in pattern.hat) {
            val accent = if (inBar % 4 == 0) 0.62 else 0.42
            mixInto(out, hat, offset, accent)
        }
        if (inBar in pattern.openHat) mixInto(out, openHat, offset, 0.5)
        if (inBar in pattern.clap) mixInto(out, clap, offset, 0.8)
    }
    return normalize(softClip(out, 1.25), 0.94)
}

/**
 * Generative music: seeded chord progression + arpeggio + bass + pad,
 * all quantized to the beat grid so visuals can sync by construction.
 */
data class GenerativeConfig(
    val rootMidi: Int = 57, // A3
    val scale: ScaleType = ScaleType.MINOR,
    val bpm: Double = 96.0,
    val bars: Int = 4,
    val seed: Long = 67L,
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
)

fun generativeProgression(config: GenerativeConfig): List<Int> {
    // Degrees chosen from a seeded Markov-ish walk favoring i-iv-VI-VII shapes.
    val rng = Rng(config.seed)
    val choices = listOf(0, 3, 5, 6, 2, 4)
    val progression = ArrayList<Int>()
    var current = 0
    repeat(config.bars) {
        progression.add(current)
        val next = choices.filter { it != current }
        current = next[(rng.nextDouble() * next.size).toInt().coerceAtMost(next.size - 1)]
    }
    return progression
}

fun renderGenerativeMusic(config: GenerativeConfig = GenerativeConfig()): DoubleArray {
    val sr = config.sampleRate
    val secondsPerBar = 60.0 / config.bpm * 4.0
    val totalSeconds = secondsPerBar * config.bars + 1.2
    val out = DoubleArray(secondsToSamples(totalSeconds, sr))
    val progression = generativeProgression(config)
    val rng = Rng(config.seed + 1000)
    progression.forEachIndexed { bar, degree ->
        val barStart = bar * secondsPerBar
        val chord = chordNotes(config.rootMidi, config.scale, degree, seventh = true)
        // Pad chord.
        val pad = Instruments.pad(chord, secondsPerBar + 0.9, sr, config.seed + bar)
        mixInto(out, pad, secondsToSamples(barStart, sr), 0.55)
        // Bass on beats 1 and 3.5.
        val bassNote = scaleNote(config.rootMidi - 12, config.scale, degree)
        for (beat in listOf(0.0, 2.5)) {
            val bass = Instruments.fmBass(midiToFreq(bassNote.toDouble()), 0.85, sr)
            mixInto(
                out,
                bass,
                secondsToSamples(barStart + beat * 60.0 / config.bpm, sr),
                0.72,
            )
        }
        // Arpeggio 8ths with seeded pattern, plucked.
        val arpNotes = chord + chord.map { it + 12 }
        val pattern = List(8) { rng.rangeInt(0, arpNotes.size) }
        pattern.forEachIndexed { step, noteIndex ->
            if (rng.nextDouble() < 0.14) return@forEachIndexed // rests
            val freq = midiToFreq(arpNotes[noteIndex].toDouble() + 12.0)
            val pluck = Instruments.karplusStrong(freq, 0.65, sampleRate = sr, seed = config.seed + bar * 97L + step)
            mixInto(
                out,
                pluck,
                secondsToSamples(barStart + step * secondsPerBar / 8.0, sr),
                0.42,
            )
        }
    }
    // Light drums underneath.
    val drums =
        renderDrumPattern(
            DrumPattern(bpm = config.bpm, swing = 0.08),
            bars = config.bars,
            sampleRate = sr,
            seed = config.seed,
        )
    mixInto(out, drums, 0, 0.34)
    return normalize(softClip(out, 1.18), 0.92)
}

/** Procedural Foley: rain, wind, fire, engine, ocean, thunder, typing. */
object Foley {
    fun rain(
        durationSeconds: Double = 4.0,
        intensity: Double = 0.7,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 71L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val body = Biquad.lowpass(2400.0, 0.6, sampleRate).processAll(noise)
        val patter = Biquad.highpass(3600.0, 0.707, sampleRate).processAll(noise)
        val out = DoubleArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val swell = 0.82 + 0.18 * sin(TAU * 0.13 * t + 1.2)
            out[i] = (body[i] * 0.75 + patter[i] * 0.38 * intensity) * swell
        }
        // Individual droplet ticks.
        val drops = (durationSeconds * 46 * intensity).toInt()
        repeat(drops) {
            val at = rng.rangeInt(0, max(1, count - 400))
            val freq = 1400.0 + rng.nextDouble() * 2600.0
            val len = secondsToSamples(0.02, sampleRate)
            for (j in 0 until len) {
                val t = j.toDouble() / sampleRate
                out[at + j] += sin(TAU * freq * t) * exp(-t * 190.0) * 0.16
            }
        }
        return fadeInOut(normalize(out, 0.8), 0.25, sampleRate)
    }

    fun wind(
        durationSeconds: Double = 4.0,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 73L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val noiseCtl = Noise2D(seed)
        val out = DoubleArray(count)
        var state = 0.0
        var state2 = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val gust = 0.5 + 0.5 * noiseCtl.fbm(t * 0.24, 3.0, 3)
            val cutoff = 240.0 + gust * 1250.0
            val alpha = 1.0 - exp(-TAU * cutoff / sampleRate)
            state += alpha * (noise[i] - state)
            state2 += alpha * (state - state2)
            out[i] = state2 * (0.35 + gust * 0.95)
        }
        return fadeInOut(normalize(dcBlock(out), 0.85), 0.4, sampleRate)
    }

    fun fire(
        durationSeconds: Double = 4.0,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 79L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val rumble = Biquad.lowpass(420.0, 0.7, sampleRate).processAll(noise)
        val out = DoubleArray(count) { rumble[it] * 0.85 }
        // Crackles: short filtered noise bursts, Poisson-ish placement.
        var t = 0.0
        while (t < durationSeconds) {
            t += -kotlin.math.ln(1.0 - rng.nextDouble()) / 13.0
            val at = secondsToSamples(t, sampleRate)
            if (at >= count) break
            val len = secondsToSamples(0.008 + rng.nextDouble() * 0.03, sampleRate)
            val amp = 0.25 + rng.nextDouble() * 0.75
            val filter = Biquad.bandpass(900.0 + rng.nextDouble() * 3400.0, 1.4, sampleRate)
            for (j in 0 until len) {
                if (at + j >= count) break
                val env = exp(-j.toDouble() / (len * 0.34))
                out[at + j] += filter.process(rng.nextDouble() * 2.0 - 1.0) * env * amp
            }
        }
        return fadeInOut(normalize(dcBlock(out), 0.88), 0.3, sampleRate)
    }

    fun engine(
        durationSeconds: Double = 3.0,
        rpmStart: Double = 900.0,
        rpmEnd: Double = 3400.0,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 83L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val rng = Rng(seed)
        val out = DoubleArray(count)
        var phase = 0.0
        var lowState = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val f = clamp01(t / durationSeconds)
            val rpm =
                lerp(rpmStart, rpmEnd, Easing.IN_OUT_CUBIC.apply(f)) +
                    sin(TAU * 7.0 * t) * 26.0
            val firingHz = rpm / 60.0 * 2.0 // 4-cylinder 4-stroke
            phase += firingHz / sampleRate
            val pulse = polyBlepSaw(phase, firingHz / sampleRate)
            val sub = sin(phase * TAU) * 0.7
            val noise = (rng.nextDouble() * 2.0 - 1.0) * 0.10
            val raw = pulse * 0.62 + sub + noise
            val cutoff = 480.0 + rpm * 0.55
            val alpha = 1.0 - exp(-TAU * cutoff / sampleRate)
            lowState += alpha * (raw - lowState)
            out[i] = lowState
        }
        return fadeInOut(normalize(softClip(out, 1.7), 0.92), 0.08, sampleRate)
    }

    fun ocean(
        durationSeconds: Double = 6.0,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 89L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val out = DoubleArray(count)
        var state = 0.0
        var state2 = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val wave = 0.5 + 0.5 * sin(TAU * t / 5.4 - PI / 2.0)
            val shaped = wave.pow(1.7)
            val cutoff = 320.0 + shaped * 2100.0
            val alpha = 1.0 - exp(-TAU * cutoff / sampleRate)
            state += alpha * (noise[i] - state)
            state2 += alpha * (state - state2)
            out[i] = state2 * (0.22 + shaped * 1.05)
        }
        return fadeInOut(normalize(dcBlock(out), 0.88), 0.5, sampleRate)
    }

    fun thunder(
        durationSeconds: Double = 3.2,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 97L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val rng = Rng(seed)
        val noise = DoubleArray(count) { rng.nextDouble() * 2.0 - 1.0 }
        val out = DoubleArray(count)
        var state = 0.0
        var state2 = 0.0
        var state3 = 0.0
        val ctl = Noise2D(seed)
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val crack = exp(-t * 22.0) * 1.4
            val rumbleEnv = clamp01(t / 0.24) * exp(-max(0.0, t - 0.24) * 0.85)
            val modulation = 0.72 + 0.5 * ctl.fbm(t * 1.9, 8.0, 3)
            val cutoff = 90.0 + 620.0 * exp(-t * 1.7)
            val alpha = 1.0 - exp(-TAU * cutoff / sampleRate)
            state += alpha * (noise[i] - state)
            state2 += alpha * (state - state2)
            state3 += alpha * (state2 - state3)
            out[i] = state3 * (crack + rumbleEnv * modulation * 1.5)
        }
        return normalize(softClip(out, 1.5), 0.95)
    }

    fun typing(
        durationSeconds: Double = 2.4,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        seed: Long = 101L,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val out = DoubleArray(count)
        val rng = Rng(seed)
        var t = 0.05
        while (t < durationSeconds - 0.1) {
            val at = secondsToSamples(t, sampleRate)
            val isSpace = rng.nextDouble() < 0.16
            val freq = if (isSpace) 820.0 else 1500.0 + rng.nextDouble() * 1500.0
            val filter = Biquad.bandpass(freq, 2.6, sampleRate)
            val len = secondsToSamples(if (isSpace) 0.05 else 0.028, sampleRate)
            for (j in 0 until len) {
                if (at + j >= count) break
                val env = exp(-j.toDouble() / (len * 0.30))
                out[at + j] += filter.process(rng.nextDouble() * 2.0 - 1.0) * env * 0.8
            }
            t += 0.055 + rng.nextDouble() * 0.16 +
                if (rng.nextDouble() < 0.08) 0.38 else 0.0
        }
        return normalize(out, 0.82)
    }

    fun heartbeat(
        bpm: Double = 64.0,
        durationSeconds: Double = 4.0,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): DoubleArray {
        val count = secondsToSamples(durationSeconds, sampleRate)
        val out = DoubleArray(count)
        val period = 60.0 / bpm
        var beatTime = 0.0
        while (beatTime < durationSeconds) {
            for ((offset, amp, freq) in listOf(
                Triple(0.0, 1.0, 56.0),
                Triple(0.21, 0.62, 48.0),
            )) {
                val at = secondsToSamples(beatTime + offset, sampleRate)
                val len = secondsToSamples(0.24, sampleRate)
                var phase = 0.0
                for (j in 0 until len) {
                    if (at + j >= count) break
                    val t = j.toDouble() / sampleRate
                    val f = freq * (1.0 - 0.24 * clamp01(t / 0.24))
                    phase += f / sampleRate
                    out[at + j] += sin(phase * TAU) * exp(-t * 15.0) * amp
                }
            }
            beatTime += period
        }
        return normalize(out, 0.92)
    }
}

/** Generated stereo impulse response: exponentially decaying noise. */
fun generatedImpulse(
    durationSeconds: Double = 1.6,
    decay: Double = 3.2,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
    seed: Long = 103L,
    stereo: Boolean = true,
): Array<DoubleArray> {
    val count = secondsToSamples(durationSeconds, sampleRate)
    val channels = if (stereo) 2 else 1
    return Array(channels) { ch ->
        val rng = Rng(seed + ch * 1009L)
        val raw =
            DoubleArray(count) { i ->
                val t = i.toDouble() / sampleRate
                (rng.nextDouble() * 2.0 - 1.0) * exp(-t * decay)
            }
        // Early reflections: a few discrete taps.
        val taps = listOf(0.011 to 0.5, 0.019 to 0.38, 0.031 to 0.30, 0.047 to 0.22)
        for ((delay, gain) in taps) {
            val at = secondsToSamples(delay, sampleRate)
            if (at < count) raw[at] += gain
        }
        val damped = onePoleLowpass(raw, 5200.0, sampleRate)
        normalize(damped, 0.7)
    }
}

/** Direct convolution (declared O(n*m); use short impulses or FFT path). */
fun convolve(
    signal: DoubleArray,
    impulse: DoubleArray,
): DoubleArray {
    if (signal.isEmpty() || impulse.isEmpty()) return DoubleArray(0)
    val out = DoubleArray(signal.size + impulse.size - 1)
    for (i in signal.indices) {
        val s = signal[i]
        if (abs(s) < 1e-12) continue
        for (j in impulse.indices) {
            out[i + j] += s * impulse[j]
        }
    }
    return out
}

/** FFT overlap-add convolution for long impulses. */
fun convolveFft(
    signal: DoubleArray,
    impulse: DoubleArray,
    blockSize: Int = 4096,
): DoubleArray {
    if (signal.isEmpty() || impulse.isEmpty()) return DoubleArray(0)
    val out = DoubleArray(signal.size + impulse.size - 1)
    val fftSize = Fft.nextPowerOfTwo(blockSize + impulse.size)
    val impulseSpectrum =
        Fft.forward(
            DoubleArray(fftSize) { if (it < impulse.size) impulse[it] else 0.0 },
        )
    var offset = 0
    while (offset < signal.size) {
        val block = DoubleArray(fftSize)
        val take = min(blockSize, signal.size - offset)
        for (i in 0 until take) block[i] = signal[offset + i]
        val spectrum = Fft.forward(block)
        val product = Array(fftSize) { spectrum[it] * impulseSpectrum[it] }
        val convolved = Fft.inverse(product)
        for (i in convolved.indices) {
            val pos = offset + i
            if (pos in out.indices) out[pos] += convolved[i]
        }
        offset += blockSize
    }
    return out
}

fun reverb(
    signal: DoubleArray,
    wet: Double = 0.32,
    durationSeconds: Double = 1.6,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
    seed: Long = 103L,
): DoubleArray {
    val impulse = generatedImpulse(durationSeconds, sampleRate = sampleRate, seed = seed, stereo = false)[0]
    val wetSignal = convolveFft(signal, impulse)
    val out = DoubleArray(wetSignal.size)
    for (i in out.indices) {
        val dry = if (i < signal.size) signal[i] else 0.0
        out[i] = dry * (1.0 - wet * 0.55) + wetSignal[i] * wet
    }
    return normalize(out, 0.94)
}

/** Schroeder algorithmic reverb (comb + allpass network), cheaper than conv. */
class SchroederReverb(
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
) {
    private class Comb(
        private val delaySamples: Int,
        private val feedback: Double,
        private val damp: Double,
    ) {
        private val buffer = DoubleArray(delaySamples)
        private var index = 0
        private var filterState = 0.0

        fun process(input: Double): Double {
            val out = buffer[index]
            filterState = out * (1.0 - damp) + filterState * damp
            buffer[index] = input + filterState * feedback
            index = (index + 1) % delaySamples
            return out
        }
    }

    private class Allpass(
        private val delaySamples: Int,
        private val feedback: Double,
    ) {
        private val buffer = DoubleArray(delaySamples)
        private var index = 0

        fun process(input: Double): Double {
            val buffered = buffer[index]
            val out = -input + buffered
            buffer[index] = input + buffered * feedback
            index = (index + 1) % delaySamples
            return out
        }
    }

    fun process(
        signal: DoubleArray,
        wet: Double = 0.3,
        roomSize: Double = 0.72,
    ): DoubleArray {
        val scale = sampleRate / 44100.0
        val combDelays = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val combs =
            combDelays.map {
                Comb(max(1, (it * scale).toInt()), 0.70 + roomSize * 0.24, 0.28)
            }
        val allpasses =
            listOf(
                Allpass(max(1, (556 * scale).toInt()), 0.5),
                Allpass(max(1, (441 * scale).toInt()), 0.5),
                Allpass(max(1, (341 * scale).toInt()), 0.5),
                Allpass(max(1, (225 * scale).toInt()), 0.5),
            )
        val tail = secondsToSamples(1.4, sampleRate)
        val out = DoubleArray(signal.size + tail)
        for (i in out.indices) {
            val input = if (i < signal.size) signal[i] else 0.0
            var wetSignal = 0.0
            for (comb in combs) wetSignal += comb.process(input)
            wetSignal /= combs.size
            for (ap in allpasses) wetSignal = ap.process(wetSignal)
            out[i] = input * (1.0 - wet * 0.5) + wetSignal * wet * 1.6
        }
        return normalize(out, 0.94)
    }
}

/** Delay/echo with feedback and damping (dub echo). */
fun echo(
    signal: DoubleArray,
    delaySeconds: Double = 0.34,
    feedback: Double = 0.42,
    wet: Double = 0.34,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
): DoubleArray {
    val delay = max(1, secondsToSamples(delaySeconds, sampleRate))
    val tail = secondsToSamples(delaySeconds * 6.0, sampleRate)
    val out = DoubleArray(signal.size + tail)
    val buffer = DoubleArray(delay)
    var index = 0
    var dampState = 0.0
    for (i in out.indices) {
        val input = if (i < signal.size) signal[i] else 0.0
        val delayed = buffer[index]
        dampState = delayed * 0.72 + dampState * 0.28
        buffer[index] = input + dampState * feedback
        out[i] = input + delayed * wet
        index = (index + 1) % delay
    }
    return normalize(out, 0.94)
}

/**
 * Binaural placement: interaural time difference (delay) + level difference
 * + simple head-shadow lowpass on the far ear. Azimuth -90..90 degrees.
 */
fun binaural(
    mono: DoubleArray,
    azimuthDegrees: Double,
    elevationDegrees: Double = 0.0,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
): Array<DoubleArray> {
    val azimuth = clamp(azimuthDegrees, -90.0, 90.0) * PI / 180.0
    val maxItdSeconds = 0.00066
    val itd = maxItdSeconds * sin(azimuth)
    val delaySamples = (abs(itd) * sampleRate).roundToInt()
    val ild = sin(azimuth) // -1 left .. 1 right
    val leftGain = sqrt((1.0 - ild) / 2.0) * 1.25
    val rightGain = sqrt((1.0 + ild) / 2.0) * 1.25
    val left = DoubleArray(mono.size + delaySamples)
    val right = DoubleArray(mono.size + delaySamples)
    val leftDelay = if (itd > 0) delaySamples else 0
    val rightDelay = if (itd < 0) delaySamples else 0
    // Head shadow: far ear gets lowpassed copy.
    val shadowed = onePoleLowpass(mono, 1400.0, sampleRate)
    val elevationGain = 1.0 - abs(elevationDegrees) / 90.0 * 0.18
    for (i in mono.indices) {
        val leftSource = if (ild > 0.25) shadowed[i] else mono[i]
        val rightSource = if (ild < -0.25) shadowed[i] else mono[i]
        left[i + leftDelay] += leftSource * leftGain * elevationGain
        right[i + rightDelay] += rightSource * rightGain * elevationGain
    }
    return arrayOf(left, right)
}

/** Moving binaural source orbiting the listener. */
fun binauralOrbit(
    mono: DoubleArray,
    revolutions: Double = 1.0,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
): Array<DoubleArray> {
    val left = DoubleArray(mono.size)
    val right = DoubleArray(mono.size)
    val shadowed = onePoleLowpass(mono, 1500.0, sampleRate)
    for (i in mono.indices) {
        val f = i.toDouble() / max(1, mono.size)
        val azimuth = sin(f * revolutions * TAU) // -1..1 swing
        val leftGain = sqrt((1.0 - azimuth) / 2.0) * 1.25
        val rightGain = sqrt((1.0 + azimuth) / 2.0) * 1.25
        val leftSource = if (azimuth > 0.25) shadowed[i] else mono[i]
        val rightSource = if (azimuth < -0.25) shadowed[i] else mono[i]
        left[i] = leftSource * leftGain
        right[i] = rightSource * rightGain
    }
    return arrayOf(left, right)
}

/** Data sonification: values -> pitch contour (log) with note ticks. */
fun sonify(
    values: List<Double>,
    durationSeconds: Double = 3.0,
    minHz: Double = 196.0,
    maxHz: Double = 880.0,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
): DoubleArray {
    require(values.isNotEmpty()) { "values empty" }
    val count = secondsToSamples(durationSeconds, sampleRate)
    val out = DoubleArray(count)
    val lo = values.min()
    val hi = values.max()
    val span = max(1e-12, hi - lo)
    var phase = 0.0
    val perValue = durationSeconds / values.size
    for (i in 0 until count) {
        val t = i.toDouble() / sampleRate
        val pos = clamp(t / perValue, 0.0, values.size - 1.0)
        val index = min(values.size - 2, floor(pos).toInt())
        val frac = if (values.size == 1) 0.0 else pos - index
        val value =
            if (values.size == 1) {
                values[0]
            } else {
                lerp(values[index], values[index + 1], Easing.IN_OUT_CUBIC.apply(frac))
            }
        val f = (value - lo) / span
        val freq = exp(lerp(kotlin.math.ln(minHz), kotlin.math.ln(maxHz), f))
        phase += freq / sampleRate
        val tick = if (frac < 0.04 && values.size > 1) 0.55 else 1.0
        out[i] = (sin(phase * TAU) * 0.72 + sin(phase * TAU * 2.0) * 0.20) * tick
    }
    return fadeInOut(normalize(out, 0.85), 0.03, sampleRate)
}

/** DTMF tone pair for a keypad character. */
fun dtmfTone(
    key: Char,
    durationSeconds: Double = 0.22,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
): DoubleArray {
    val rows =
        mapOf(
            '1' to 697.0,
            '2' to 697.0,
            '3' to 697.0,
            'A' to 697.0,
            '4' to 770.0,
            '5' to 770.0,
            '6' to 770.0,
            'B' to 770.0,
            '7' to 852.0,
            '8' to 852.0,
            '9' to 852.0,
            'C' to 852.0,
            '*' to 941.0,
            '0' to 941.0,
            '#' to 941.0,
            'D' to 941.0,
        )
    val cols =
        mapOf(
            '1' to 1209.0,
            '4' to 1209.0,
            '7' to 1209.0,
            '*' to 1209.0,
            '2' to 1336.0,
            '5' to 1336.0,
            '8' to 1336.0,
            '0' to 1336.0,
            '3' to 1477.0,
            '6' to 1477.0,
            '9' to 1477.0,
            '#' to 1477.0,
            'A' to 1633.0,
            'B' to 1633.0,
            'C' to 1633.0,
            'D' to 1633.0,
        )
    val row = rows[key.uppercaseChar()] ?: throw IllegalArgumentException("bad DTMF key $key")
    val col = cols[key.uppercaseChar()] ?: throw IllegalArgumentException("bad DTMF key $key")
    val count = secondsToSamples(durationSeconds, sampleRate)
    val out =
        DoubleArray(count) { i ->
            val t = i.toDouble() / sampleRate
            (sin(TAU * row * t) + sin(TAU * col * t)) * 0.42
        }
    return fadeInOut(out, 0.008, sampleRate)
}

fun dtmfSequence(
    keys: String,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
): DoubleArray {
    val toneSeconds = 0.20
    val gapSeconds = 0.09
    val total = keys.length * (toneSeconds + gapSeconds)
    val out = DoubleArray(secondsToSamples(total, sampleRate))
    keys.forEachIndexed { i, key ->
        if (key == ' ') return@forEachIndexed
        val tone = dtmfTone(key, toneSeconds, sampleRate)
        mixInto(out, tone, secondsToSamples(i * (toneSeconds + gapSeconds), sampleRate))
    }
    return out
}

val MORSE_TABLE: Map<Char, String> =
    mapOf(
        'A' to ".-",
        'B' to "-...",
        'C' to "-.-.",
        'D' to "-..",
        'E' to ".",
        'F' to "..-.",
        'G' to "--.",
        'H' to "....",
        'I' to "..",
        'J' to ".---",
        'K' to "-.-",
        'L' to ".-..",
        'M' to "--",
        'N' to "-.",
        'O' to "---",
        'P' to ".--.",
        'Q' to "--.-",
        'R' to ".-.",
        'S' to "...",
        'T' to "-",
        'U' to "..-",
        'V' to "...-",
        'W' to ".--",
        'X' to "-..-",
        'Y' to "-.--",
        'Z' to "--..",
        '0' to "-----",
        '1' to ".----",
        '2' to "..---",
        '3' to "...--",
        '4' to "....-",
        '5' to ".....",
        '6' to "-....",
        '7' to "--...",
        '8' to "---..",
        '9' to "----.",
        '.' to ".-.-.-",
        ',' to "--..--",
        '?' to "..--..",
        '!' to "-.-.--",
    )

fun morseEncode(text: String): String =
    text.uppercase().split(' ').joinToString(" / ") { word ->
        word.mapNotNull { MORSE_TABLE[it] }.joinToString(" ")
    }

fun morseAudio(
    text: String,
    wordsPerMinute: Double = 18.0,
    frequencyHz: Double = 620.0,
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
): DoubleArray {
    val unit = 1.2 / wordsPerMinute
    val events = ArrayList<Pair<Double, Double>>() // start, duration in units
    var cursor = 0.0
    for (word in text.uppercase().split(' ')) {
        for (ch in word) {
            val code = MORSE_TABLE[ch] ?: continue
            for (symbol in code) {
                val length = if (symbol == '-') 3.0 else 1.0
                events.add(cursor to length)
                cursor += length + 1.0
            }
            cursor += 2.0
        }
        cursor += 4.0
    }
    val totalSeconds = cursor * unit + 0.1
    val out = DoubleArray(secondsToSamples(totalSeconds, sampleRate))
    for ((startUnit, lengthUnit) in events) {
        val start = secondsToSamples(startUnit * unit, sampleRate)
        val count = secondsToSamples(lengthUnit * unit, sampleRate)
        for (i in 0 until count) {
            val pos = start + i
            if (pos !in out.indices) break
            val t = i.toDouble() / sampleRate
            val env = envelope(i.toDouble() / count, 0.08, 0.08)
            out[pos] += sin(TAU * frequencyHz * t) * env * 0.72
        }
    }
    return out
}

/**
 * Spread-spectrum watermark: seeded pseudo-noise at low amplitude, shaped
 * to the signal envelope; detector correlates against the same sequence.
 * Declared limits: survives mild gain changes, not re-encoding or cropping.
 */
object Watermark {
    fun embed(
        signal: DoubleArray,
        payloadBits: Long,
        strength: Double = 0.012,
        seed: Long = 777L,
    ): DoubleArray {
        val out = signal.copyOf()
        val chipLength = 512
        for (i in out.indices) {
            val chip = i / chipLength
            val bit = ((payloadBits shr (chip % 32)) and 1L).toInt()
            val sign = if (bit == 1) 1.0 else -1.0
            val noise = hashSigned(seed, i.toLong())
            val envelope = 0.35 + 0.65 * min(1.0, abs(signal[i]) * 3.0)
            out[i] += noise * sign * strength * envelope
        }
        return out
    }

    /** Returns (detected payload bits, mean correlation confidence 0..1). */
    fun detect(
        signal: DoubleArray,
        seed: Long = 777L,
    ): Pair<Long, Double> {
        val chipLength = 512
        val chips = signal.size / chipLength
        if (chips == 0) return 0L to 0.0
        val sums = DoubleArray(32)
        val counts = IntArray(32)
        for (chip in 0 until chips) {
            var corr = 0.0
            for (j in 0 until chipLength) {
                val i = chip * chipLength + j
                corr += signal[i] * hashSigned(seed, i.toLong())
            }
            sums[chip % 32] += corr
            counts[chip % 32]++
        }
        var payload = 0L
        var confidence = 0.0
        for (bit in 0 until 32) {
            if (counts[bit] == 0) continue
            if (sums[bit] > 0) payload = payload or (1L shl bit)
            confidence += min(1.0, abs(sums[bit]) / (counts[bit] * chipLength * 0.004))
        }
        return payload to confidence / 32.0
    }
}

/** 16-bit PCM WAV writer/reader (bytes in/out, no file I/O here). */
object Wav {
    fun write(
        channels: Array<DoubleArray>,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): ByteArray {
        require(channels.isNotEmpty()) { "channels empty" }
        val frames = channels.minOf { it.size }
        val channelCount = channels.size
        val dataSize = frames * channelCount * 2
        val out = ByteArray(44 + dataSize)

        fun putString(
            offset: Int,
            s: String,
        ) {
            for (i in s.indices) out[offset + i] = s[i].code.toByte()
        }

        fun putInt(
            offset: Int,
            value: Int,
        ) {
            out[offset] = (value and 0xFF).toByte()
            out[offset + 1] = ((value shr 8) and 0xFF).toByte()
            out[offset + 2] = ((value shr 16) and 0xFF).toByte()
            out[offset + 3] = ((value shr 24) and 0xFF).toByte()
        }

        fun putShort(
            offset: Int,
            value: Int,
        ) {
            out[offset] = (value and 0xFF).toByte()
            out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        putString(0, "RIFF")
        putInt(4, 36 + dataSize)
        putString(8, "WAVE")
        putString(12, "fmt ")
        putInt(16, 16)
        putShort(20, 1) // PCM
        putShort(22, channelCount)
        putInt(24, sampleRate)
        putInt(28, sampleRate * channelCount * 2)
        putShort(32, channelCount * 2)
        putShort(34, 16)
        putString(36, "data")
        putInt(40, dataSize)
        var pos = 44
        for (frame in 0 until frames) {
            for (ch in 0 until channelCount) {
                val sample = clamp(channels[ch][frame], -1.0, 1.0)
                val value = (sample * 32767.0).roundToInt()
                out[pos] = (value and 0xFF).toByte()
                out[pos + 1] = ((value shr 8) and 0xFF).toByte()
                pos += 2
            }
        }
        return out
    }

    data class Decoded(
        val channels: Array<DoubleArray>,
        val sampleRate: Int,
    )

    fun read(bytes: ByteArray): Decoded {
        require(bytes.size >= 44) { "wav too small" }

        fun getString(
            offset: Int,
            length: Int,
        ): String = String(bytes, offset, length, Charsets.US_ASCII)

        fun getInt(offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)

        fun getShort(offset: Int): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        require(getString(0, 4) == "RIFF" && getString(8, 4) == "WAVE") { "not a WAV" }
        val channelCount = getShort(22)
        val sampleRate = getInt(24)
        val bitsPerSample = getShort(34)
        require(bitsPerSample == 16) { "only 16-bit PCM supported" }
        // Locate data chunk (may not be at 36 with extra chunks).
        var offset = 12
        var dataStart = -1
        var dataSize = 0
        while (offset + 8 <= bytes.size) {
            val chunkId = getString(offset, 4)
            val chunkSize = getInt(offset + 4)
            if (chunkId == "data") {
                dataStart = offset + 8
                dataSize = min(chunkSize, bytes.size - dataStart)
                break
            }
            offset += 8 + chunkSize + (chunkSize % 2)
        }
        require(dataStart >= 0) { "no data chunk" }
        val frames = dataSize / (2 * channelCount)
        val channels = Array(channelCount) { DoubleArray(frames) }
        var pos = dataStart
        for (frame in 0 until frames) {
            for (ch in 0 until channelCount) {
                val value =
                    (bytes[pos].toInt() and 0xFF) or
                        (bytes[pos + 1].toInt() shl 8)
                channels[ch][frame] = value / 32768.0
                pos += 2
            }
        }
        return Decoded(channels, sampleRate)
    }
}
