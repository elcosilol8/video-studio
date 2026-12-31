package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Idea 40 deepening: offline audio analysis for the lab — pitch tracking
 * (autocorrelation with parabolic interpolation), onset detection by
 * spectral flux, spectrogram/chromagram frames as seek(t) draw commands,
 * loudness measurement and normalization, silence trimming, and tempo
 * estimation from the onset envelope. All deterministic, no I/O.
 */

/** One pitch estimate: frequency, confidence (0..1), RMS level. */
data class PitchEstimate(
    val frequencyHz: Double,
    val confidence: Double,
    val rms: Double,
) {
    val midiNote: Double get() = if (frequencyHz > 0.0) freqToMidi(frequencyHz) else 0.0
    val noteName: String
        get() = if (frequencyHz > 0.0) noteName(midiNote.roundToInt()) else "-"
    val centsOff: Double
        get() = if (frequencyHz > 0.0) (midiNote - midiNote.roundToInt()) * 100.0 else 0.0
}

object PitchTracker {
    /**
     * Autocorrelation pitch estimate for one frame. Searches lags for
     * [minHz]..[maxHz], picks the first strong peak (avoids octave-up
     * errors), refines with parabolic interpolation.
     */
    fun estimate(
        frame: DoubleArray,
        sampleRate: Int = 44100,
        minHz: Double = 55.0,
        maxHz: Double = 1200.0,
    ): PitchEstimate {
        val rms = rmsAmplitude(frame)
        if (frame.size < 64 || rms < 1e-5) return PitchEstimate(0.0, 0.0, rms)
        val minLag = max(2, (sampleRate / maxHz).toInt())
        val maxLag = min(frame.size - 2, (sampleRate / minHz).toInt())
        if (maxLag <= minLag) return PitchEstimate(0.0, 0.0, rms)
        val correlation = DoubleArray(maxLag + 2)
        var energy = 0.0
        for (sample in frame) energy += sample * sample
        for (lag in minLag..maxLag + 1) {
            var sum = 0.0
            var normA = 0.0
            var normB = 0.0
            val limit = frame.size - lag
            for (i in 0 until limit) {
                sum += frame[i] * frame[i + lag]
                normA += frame[i] * frame[i]
                normB += frame[i + lag] * frame[i + lag]
            }
            val denom = sqrt(normA * normB)
            correlation[lag] = if (denom > 1e-12) sum / denom else 0.0
        }
        var bestLag = minLag
        var bestValue = correlation[minLag]
        for (lag in minLag + 1..maxLag) {
            if (correlation[lag] > bestValue) {
                bestValue = correlation[lag]
                bestLag = lag
            }
        }
        // Period-multiple guard: autocorrelation also peaks at multiples
        // of the true period, so take the first strong local peak.
        var lag = bestLag
        for (candidate in minLag + 1 until bestLag) {
            val isPeak =
                correlation[candidate] >= correlation[candidate - 1] &&
                    correlation[candidate] >= correlation[candidate + 1]
            if (isPeak &&
                correlation[candidate] > bestValue * 0.90 &&
                correlation[candidate] > 0.75
            ) {
                lag = candidate
                break
            }
        }
        val alpha = correlation[max(minLag, lag - 1)]
        val beta = correlation[lag]
        val gamma = correlation[min(maxLag + 1, lag + 1)]
        val denom = alpha - 2.0 * beta + gamma
        val shift = if (abs(denom) < 1e-12) 0.0 else 0.5 * (alpha - gamma) / denom
        val refinedLag = lag + clamp(shift, -1.0, 1.0)
        val confidence = clamp01(beta)
        return PitchEstimate(
            frequencyHz = if (confidence > 0.35) sampleRate / refinedLag else 0.0,
            confidence = confidence,
            rms = rms,
        )
    }

    /** Pitch contour over a buffer: one estimate per hop. */
    fun contour(
        samples: DoubleArray,
        sampleRate: Int = 44100,
        frameSize: Int = 2048,
        hop: Int = 512,
    ): List<PitchEstimate> {
        if (samples.size < frameSize) {
            return listOf(estimate(samples, sampleRate))
        }
        val out = ArrayList<PitchEstimate>()
        var start = 0
        while (start + frameSize <= samples.size) {
            out.add(estimate(samples.copyOfRange(start, start + frameSize), sampleRate))
            start += hop
        }
        return out
    }

    /** Median voiced pitch (robust summary for tuning checks). */
    fun medianPitch(
        samples: DoubleArray,
        sampleRate: Int = 44100,
    ): Double {
        val voiced =
            contour(samples, sampleRate)
                .filter { it.frequencyHz > 0.0 && it.confidence > 0.6 }
                .map { it.frequencyHz }
                .sorted()
        if (voiced.isEmpty()) return 0.0
        return voiced[voiced.size / 2]
    }
}

/** Onset envelope + peak picking (spectral flux). */
object OnsetDetector {
    fun envelope(
        samples: DoubleArray,
        sampleRate: Int = 44100,
        frameSize: Int = 1024,
        hop: Int = 256,
    ): DoubleArray {
        if (samples.size < frameSize) return DoubleArray(0)
        val frames = (samples.size - frameSize) / hop + 1
        val out = DoubleArray(frames)
        var previous: DoubleArray? = null
        for (f in 0 until frames) {
            val frame = samples.copyOfRange(f * hop, f * hop + frameSize)
            val magnitudes = Fft.magnitudes(frame)
            val prev = previous
            if (prev != null) {
                var flux = 0.0
                for (k in magnitudes.indices) {
                    val delta = magnitudes[k] - prev[k]
                    if (delta > 0.0) flux += delta
                }
                out[f] = flux
            }
            previous = magnitudes
        }
        val peak = out.maxOrNull() ?: 0.0
        if (peak > 1e-12) {
            for (i in out.indices) out[i] /= peak
        }
        return out
    }

    /** Onset times in seconds: local maxima above an adaptive threshold. */
    fun onsets(
        samples: DoubleArray,
        sampleRate: Int = 44100,
        hop: Int = 256,
        threshold: Double = 0.32,
        minSeparationSeconds: Double = 0.09,
    ): List<Double> {
        val env = envelope(samples, sampleRate, hop = hop)
        if (env.size < 3) return emptyList()
        val times = ArrayList<Double>()
        var lastTime = -1.0
        for (i in 1 until env.size - 1) {
            val isPeak = env[i] >= env[i - 1] && env[i] > env[i + 1]
            // Adaptive: compare against local mean in a +-12 frame window.
            val from = max(0, i - 12)
            val to = min(env.size - 1, i + 12)
            var mean = 0.0
            for (j in from..to) mean += env[j]
            mean /= (to - from + 1)
            if (isPeak && env[i] > threshold && env[i] > mean * 1.7) {
                val time = i * hop.toDouble() / sampleRate
                if (time - lastTime >= minSeparationSeconds) {
                    times.add(time)
                    lastTime = time
                }
            }
        }
        return times
    }

    /**
     * Tempo estimate: autocorrelation of the onset envelope over the
     * 50..190 BPM lag range. Returns 0 when no periodicity is found.
     */
    fun estimateTempoBpm(
        samples: DoubleArray,
        sampleRate: Int = 44100,
        hop: Int = 256,
    ): Double {
        val env = envelope(samples, sampleRate, hop = hop)
        if (env.size < 40) return 0.0
        val framesPerSecond = sampleRate.toDouble() / hop
        val minLag = max(2, (framesPerSecond * 60.0 / 190.0).toInt())
        val maxLag = min(env.size - 2, (framesPerSecond * 60.0 / 50.0).toInt())
        if (maxLag <= minLag) return 0.0
        var bestLag = minLag
        var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            var score = 0.0
            var norm = 0.0
            for (i in 0 until env.size - lag) {
                score += env[i] * env[i + lag]
                norm += env[i] * env[i]
            }
            val normalized = if (norm > 1e-12) score / norm else 0.0
            // Mild preference for the middle of the range (octave guard).
            val bpm = 60.0 * framesPerSecond / lag
            val prior = exp(-((ln(bpm / 105.0)).pow(2)) / (2.0 * 0.55 * 0.55))
            val weighted = normalized * (0.72 + 0.28 * prior)
            if (weighted > bestScore) {
                bestScore = weighted
                bestLag = lag
            }
        }
        if (bestScore < 0.08) return 0.0
        return 60.0 * framesPerSecond / bestLag
    }
}

/** Spectrogram + chromagram as seek(t) frames for cards. */
class SpectrogramEngine(
    private val samples: DoubleArray,
    private val box: Rect2,
    private val sampleRate: Int = 44100,
    private val frameSize: Int = 1024,
    private val hop: Int = 256,
) {
    private val columns: List<DoubleArray> =
        run {
            if (samples.size < frameSize) {
                listOf(Fft.magnitudes(samples.copyOf(frameSize)))
            } else {
                val count = (samples.size - frameSize) / hop + 1
                (0 until count).map { f ->
                    Fft.magnitudes(samples.copyOfRange(f * hop, f * hop + frameSize))
                }
            }
        }
    val durationSeconds: Double = samples.size.toDouble() / sampleRate

    private fun bandEnergy(
        magnitudes: DoubleArray,
        band: Int,
        bands: Int,
    ): Double {
        // Log-frequency bands from 60 Hz to Nyquist.
        val minHz = 60.0
        val maxHz = sampleRate / 2.0
        val lo = minHz * (maxHz / minHz).pow(band.toDouble() / bands)
        val hi = minHz * (maxHz / minHz).pow((band + 1).toDouble() / bands)
        val binHz = sampleRate.toDouble() / (magnitudes.size * 2)
        val from = max(1, (lo / binHz).toInt())
        val to = min(magnitudes.size - 1, max(from, (hi / binHz).toInt()))
        var peak = 0.0
        for (k in from..to) peak = max(peak, magnitudes[k])
        return peak
    }

    fun frameAt(
        t: Double,
        bands: Int = 36,
    ): MotionFrame {
        val b = FrameBuilder()
        val ramp = ColorRamp.heat()
        val visibleColumns =
            max(
                1,
                (clamp01(t / max(0.01, durationSeconds)) * columns.size).toInt(),
            )
        val cellW = box.width / max(1, columns.size)
        val cellH = box.height / bands
        for (c in 0 until min(visibleColumns, columns.size)) {
            val magnitudes = columns[c]
            for (band in 0 until bands) {
                val energy = bandEnergy(magnitudes, band, bands)
                val level = clamp01((20.0 * log10(max(1e-6, energy)) + 72.0) / 72.0)
                if (level < 0.04) continue
                b.rect(
                    Rect2(
                        box.left + c * cellW,
                        box.bottom - (band + 1) * cellH,
                        cellW + 0.5,
                        cellH + 0.5,
                    ),
                    Paint(ramp.colorAt(level).scaleAlpha(0.25 + 0.75 * level)),
                )
            }
        }
        // Playhead.
        val playX = box.left + clamp01(t / max(0.01, durationSeconds)) * box.width
        b.line(
            Vec2(playX, box.top),
            Vec2(playX, box.bottom),
            Paint(Rgba.WHITE.scaleAlpha(0.85), 2.0, false),
        )
        return b.build(t, "spectrogram")
    }

    /** 12-bin chroma vector at time t (pitch-class energy). */
    fun chromaAt(t: Double): DoubleArray {
        val index =
            clamp(
                (t / max(0.01, durationSeconds) * columns.size).toInt().toDouble(),
                0.0,
                (columns.size - 1).toDouble(),
            ).toInt()
        val magnitudes = columns[index]
        val chroma = DoubleArray(12)
        val binHz = sampleRate.toDouble() / (magnitudes.size * 2)
        for (k in 1 until magnitudes.size) {
            val freq = k * binHz
            if (freq < 55.0 || freq > 4200.0) continue
            val midi = freqToMidi(freq).roundToInt()
            chroma[((midi % 12) + 12) % 12] += magnitudes[k]
        }
        val total = chroma.sum()
        if (total > 1e-12) {
            for (i in chroma.indices) chroma[i] /= total
        }
        return chroma
    }

    fun chromagramFrameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        val chroma = chromaAt(t)
        val names = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        val barW = box.width / 12.0
        val peak = max(1e-9, chroma.max())
        for (i in 0 until 12) {
            val level = chroma[i] / peak
            val barH = level * (box.height - 34.0)
            val color = Rgba.fromHsv(i / 12.0, 0.72, 0.95)
            b.rect(
                Rect2(
                    box.left + i * barW + 3.0,
                    box.bottom - 26.0 - barH,
                    barW - 6.0,
                    barH,
                ),
                Paint(color.scaleAlpha(0.35 + 0.65 * level)),
                cornerRadius = 4.0,
            )
            b.text(
                names[i],
                Vec2(box.left + i * barW + barW / 2.0 - 7.0, box.bottom - 8.0),
                13.0,
                Paint(Rgba.WHITE.scaleAlpha(0.85)),
                bold = true,
            )
        }
        return b.build(t, "chromagram")
    }
}

/** Loudness measurement (K-weighted-ish) and normalization helpers. */
object Loudness {
    /** Integrated loudness in LUFS approximation (mono/stereo mean). */
    fun integratedLufs(
        channels: Array<DoubleArray>,
        sampleRate: Int = 44100,
    ): Double {
        if (channels.isEmpty() || channels[0].isEmpty()) return -70.0
        var totalPower = 0.0
        for (channel in channels) {
            // K-weighting approximation: highpass shelf emphasis.
            val weighted = Biquad.highpass(90.0, 0.707, sampleRate).processAll(channel)
            var power = 0.0
            for (sample in weighted) power += sample * sample
            totalPower += power / max(1, weighted.size)
        }
        val meanPower = totalPower / channels.size
        if (meanPower <= 1e-14) return -70.0
        return -0.691 + 10.0 * log10(meanPower)
    }

    fun integratedLufsMono(
        samples: DoubleArray,
        sampleRate: Int = 44100,
    ): Double = integratedLufs(arrayOf(samples), sampleRate)

    /** Gain in dB needed to reach [targetLufs], clamped for safety. */
    fun gainDbForTarget(
        samples: DoubleArray,
        targetLufs: Double = -14.0,
        sampleRate: Int = 44100,
    ): Double {
        val current = integratedLufsMono(samples, sampleRate)
        if (current <= -69.0) return 0.0
        return clamp(targetLufs - current, -24.0, 24.0)
    }

    /** Normalize to a loudness target with a true-peak ceiling guard. */
    fun normalizeToLufs(
        samples: DoubleArray,
        targetLufs: Double = -14.0,
        ceilingDb: Double = -1.0,
        sampleRate: Int = 44100,
    ): DoubleArray {
        val gainDb = gainDbForTarget(samples, targetLufs, sampleRate)
        val gain = 10.0.pow(gainDb / 20.0)
        val ceiling = 10.0.pow(ceilingDb / 20.0)
        val peak = peakAmplitude(samples)
        val limitedGain =
            if (peak * gain > ceiling && peak > 1e-9) {
                ceiling / peak
            } else {
                gain
            }
        return DoubleArray(samples.size) { samples[it] * limitedGain }
    }

    /** Momentary loudness curve (400 ms windows, 100 ms hop), in LUFS. */
    fun momentaryCurve(
        samples: DoubleArray,
        sampleRate: Int = 44100,
    ): DoubleArray {
        val window = (0.4 * sampleRate).toInt()
        val hop = (0.1 * sampleRate).toInt()
        if (samples.size < window) {
            return doubleArrayOf(integratedLufsMono(samples, sampleRate))
        }
        val count = (samples.size - window) / hop + 1
        return DoubleArray(count) { i ->
            integratedLufsMono(
                samples.copyOfRange(i * hop, i * hop + window),
                sampleRate,
            )
        }
    }
}

/** Silence detection/trimming and fade shaping for voice takes. */
object SilenceTrim {
    fun bounds(
        samples: DoubleArray,
        thresholdDb: Double = -42.0,
        sampleRate: Int = 44100,
        padSeconds: Double = 0.04,
    ): IntRange {
        if (samples.isEmpty()) return 0..0
        val threshold = 10.0.pow(thresholdDb / 20.0)
        val frame = max(64, sampleRate / 100)
        var first = -1
        var last = -1
        var start = 0
        while (start < samples.size) {
            val end = min(samples.size, start + frame)
            var peak = 0.0
            for (i in start until end) peak = max(peak, abs(samples[i]))
            if (peak > threshold) {
                if (first < 0) first = start
                last = end - 1
            }
            start += frame
        }
        if (first < 0) return 0..0
        val pad = (padSeconds * sampleRate).toInt()
        return max(0, first - pad)..min(samples.size - 1, last + pad)
    }

    fun trim(
        samples: DoubleArray,
        thresholdDb: Double = -42.0,
        sampleRate: Int = 44100,
    ): DoubleArray {
        val range = bounds(samples, thresholdDb, sampleRate)
        if (range.first == 0 && range.last == 0 && samples.isNotEmpty()) {
            return DoubleArray(0)
        }
        return samples.copyOfRange(range.first, range.last + 1)
    }

    /** Split into speech segments separated by long silences. */
    fun segments(
        samples: DoubleArray,
        thresholdDb: Double = -42.0,
        sampleRate: Int = 44100,
        minSilenceSeconds: Double = 0.45,
        minSegmentSeconds: Double = 0.18,
    ): List<IntRange> {
        if (samples.isEmpty()) return emptyList()
        val threshold = 10.0.pow(thresholdDb / 20.0)
        val frame = max(64, sampleRate / 100)
        val minSilenceFrames = max(1, (minSilenceSeconds * sampleRate / frame).toInt())
        val minSegmentFrames = max(1, (minSegmentSeconds * sampleRate / frame).toInt())
        val loud = ArrayList<Boolean>()
        var start = 0
        while (start < samples.size) {
            val end = min(samples.size, start + frame)
            var peak = 0.0
            for (i in start until end) peak = max(peak, abs(samples[i]))
            loud.add(peak > threshold)
            start += frame
        }
        val out = ArrayList<IntRange>()
        var segmentStart = -1
        var silenceRun = 0
        for (i in loud.indices) {
            if (loud[i]) {
                if (segmentStart < 0) segmentStart = i
                silenceRun = 0
            } else if (segmentStart >= 0) {
                silenceRun++
                if (silenceRun >= minSilenceFrames) {
                    val segmentEnd = i - silenceRun
                    if (segmentEnd - segmentStart + 1 >= minSegmentFrames) {
                        out.add(
                            segmentStart * frame..min(samples.size - 1, (segmentEnd + 1) * frame - 1),
                        )
                    }
                    segmentStart = -1
                    silenceRun = 0
                }
            }
        }
        if (segmentStart >= 0) {
            val segmentEnd = loud.size - 1 - silenceRun
            if (segmentEnd - segmentStart + 1 >= minSegmentFrames) {
                out.add(
                    segmentStart * frame..min(samples.size - 1, (segmentEnd + 1) * frame - 1),
                )
            }
        }
        return out
    }
}

/** Zero-crossing rate + spectral centroid: cheap timbre descriptors. */
object Timbre {
    fun zeroCrossingRate(samples: DoubleArray): Double {
        if (samples.size < 2) return 0.0
        var crossings = 0
        for (i in 1 until samples.size) {
            if ((samples[i - 1] < 0.0 && samples[i] >= 0.0) ||
                (samples[i - 1] >= 0.0 && samples[i] < 0.0)
            ) {
                crossings++
            }
        }
        return crossings.toDouble() / (samples.size - 1)
    }

    fun spectralCentroidHz(
        samples: DoubleArray,
        sampleRate: Int = 44100,
    ): Double {
        val magnitudes = Fft.magnitudes(samples)
        val binHz = sampleRate.toDouble() / (magnitudes.size * 2)
        var weighted = 0.0
        var total = 0.0
        for (k in magnitudes.indices) {
            weighted += k * binHz * magnitudes[k]
            total += magnitudes[k]
        }
        return if (total > 1e-12) weighted / total else 0.0
    }

    fun spectralRolloffHz(
        samples: DoubleArray,
        sampleRate: Int = 44100,
        fraction: Double = 0.85,
    ): Double {
        val magnitudes = Fft.magnitudes(samples)
        val binHz = sampleRate.toDouble() / (magnitudes.size * 2)
        val total = magnitudes.sum()
        if (total <= 1e-12) return 0.0
        var cumulative = 0.0
        for (k in magnitudes.indices) {
            cumulative += magnitudes[k]
            if (cumulative >= total * fraction) return k * binHz
        }
        return sampleRate / 2.0
    }

    /** Waveform overview peaks (min/max per column) for editors. */
    fun waveformPeaks(
        samples: DoubleArray,
        columns: Int,
    ): List<Pair<Double, Double>> {
        if (samples.isEmpty() || columns <= 0) return emptyList()
        val perColumn = max(1, samples.size / columns)
        return (0 until columns).map { c ->
            val from = c * perColumn
            val to = min(samples.size, from + perColumn)
            var lo = 0.0
            var hi = 0.0
            for (i in from until to) {
                lo = min(lo, samples[i])
                hi = max(hi, samples[i])
            }
            lo to hi
        }
    }

    fun waveformFrame(
        samples: DoubleArray,
        box: Rect2,
        t: Double,
        color: Rgba = Rgba.fromHex("#4CC9F0"),
        progressColor: Rgba = Rgba.fromHex("#FFC300"),
    ): MotionFrame {
        val b = FrameBuilder()
        val columns = 90
        val peaks = waveformPeaks(samples, columns)
        val duration = samples.size / 44100.0
        val progress = clamp01(t / max(0.01, duration))
        val columnW = box.width / columns
        peaks.forEachIndexed { i, (lo, hi) ->
            val x = box.left + i * columnW + columnW / 2.0
            val played = i.toDouble() / columns <= progress
            b.line(
                Vec2(x, box.center.y - hi * box.height * 0.46),
                Vec2(x, box.center.y - lo * box.height * 0.46),
                Paint(
                    (if (played) progressColor else color)
                        .scaleAlpha(if (played) 0.95 else 0.55),
                    strokeWidth = max(1.4, columnW * 0.55),
                    filled = false,
                ),
            )
        }
        val playX = box.left + progress * box.width
        b.line(
            Vec2(playX, box.top),
            Vec2(playX, box.bottom),
            Paint(Rgba.WHITE.scaleAlpha(0.9), 2.0, false),
        )
        return b.build(t, "waveform")
    }
}
