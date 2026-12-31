package com.rotalex.videostudio.core.engine.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A detected onset/beat. */
data class Beat(
    val timeMs: Long,
    val strength: Double,
    val confidence: Double,
)

/** Tempo estimate with the beat grid it implies. */
data class TempoEstimate(
    val bpm: Double,
    val firstBeatMs: Long,
    val confidence: Double,
    val beatIntervalMs: Double,
) {
    /** Beat times covering [durationMs] from the first beat. */
    fun beatGrid(durationMs: Long): List<Long> {
        if (beatIntervalMs <= 0.0) return emptyList()
        val beats = mutableListOf<Long>()
        var time = firstBeatMs.toDouble()
        while (time <= durationMs) {
            beats += time.toLong()
            time += beatIntervalMs
        }
        return beats
    }

    /** Phase 0..1 within the current beat at [timeMs]. */
    fun phaseAt(timeMs: Long): Double {
        if (beatIntervalMs <= 0.0) return 0.0
        val elapsed = (timeMs - firstBeatMs).toDouble()
        val phase = (elapsed / beatIntervalMs) % 1.0
        return if (phase < 0) phase + 1.0 else phase
    }
}

/**
 * Audio analysis for reactive animation: RMS/peak envelopes, onset
 * detection from an energy/flux curve, tempo estimation by autocorrelation
 * of the onset envelope, and beat-grid quantisation. Everything operates
 * on plain sample arrays so it is testable with synthetic signals.
 */
object AudioReactive {
    /** RMS level of [samples] in 0..1 for full-scale input. */
    fun rms(samples: DoubleArray): Double {
        if (samples.isEmpty()) return 0.0
        return sqrt(samples.sumOf { it * it } / samples.size)
    }

    /** Peak absolute level. */
    fun peak(samples: DoubleArray): Double = samples.maxOfOrNull { abs(it) } ?: 0.0

    /** Crest factor (peak/RMS); high means transient, low means dense. */
    fun crestFactor(samples: DoubleArray): Double {
        val level = rms(samples)
        return if (level == 0.0) 0.0 else peak(samples) / level
    }

    /**
     * Frame-wise RMS envelope: one value per hop of [hopSamples], each
     * computed over [windowSamples]. Times are hop centres.
     */
    fun rmsEnvelope(
        samples: DoubleArray,
        sampleRateHz: Int,
        windowSamples: Int = 1024,
        hopSamples: Int = 512,
    ): DataSeries {
        require(sampleRateHz > 0 && windowSamples > 0 && hopSamples > 0) { "bad envelope parameters" }
        val points = mutableListOf<DataPoint>()
        var start = 0
        while (start < samples.size) {
            val end = min(samples.size, start + windowSamples)
            var sum = 0.0
            for (i in start until end) sum += samples[i] * samples[i]
            val level = sqrt(sum / max(1, end - start))
            val centerMs = ((start + end) / 2.0 * 1000.0 / sampleRateHz).toLong()
            points += DataPoint(centerMs, level)
            start += hopSamples
        }
        return DataSeries(points, "rms")
    }

    /**
     * Spectral-flux onset envelope from raw audio: FFT per hop, flux
     * between consecutive magnitude spectra.
     */
    fun fluxEnvelope(
        samples: DoubleArray,
        sampleRateHz: Int,
        fftSize: Int = 2048,
        hopSamples: Int = 512,
    ): DataSeries {
        require(Fft.isPowerOfTwo(fftSize)) { "fftSize must be a power of two" }
        val points = mutableListOf<DataPoint>()
        var previous: DoubleArray? = null
        var start = 0
        while (start + fftSize <= samples.size) {
            val frame = samples.copyOfRange(start, start + fftSize)
            val spectrum = Fft.magnitudeSpectrum(frame, WindowFunction.HANN)
            val flux = previous?.let { Fft.spectralFlux(it, spectrum) } ?: 0.0
            val timeMs = ((start + fftSize / 2).toDouble() * 1000.0 / sampleRateHz).toLong()
            points += DataPoint(timeMs, flux)
            previous = spectrum
            start += hopSamples
        }
        return DataSeries(points, "flux")
    }

    /**
     * Picks onsets from an envelope: local maxima above an adaptive
     * threshold (median + [thresholdFactor] * local mean), separated by
     * at least [minSeparationMs]. Deterministic; no randomness.
     */
    fun detectOnsets(
        envelope: DataSeries,
        thresholdFactor: Double = 1.5,
        minSeparationMs: Long = 120L,
    ): List<Beat> {
        val points = envelope.points
        if (points.size < 3) return emptyList()
        val values = points.map { it.value }
        val sorted = values.sorted()
        val median = sorted[sorted.size / 2]
        val beats = mutableListOf<Beat>()
        var lastBeatMs = Long.MIN_VALUE / 2
        for (i in 1 until points.lastIndex) {
            val value = points[i].value
            val isPeak = value >= points[i - 1].value && value >= points[i + 1].value
            if (!isPeak) continue
            val windowFrom = max(0, i - 10)
            val windowTo = min(points.lastIndex, i + 10)
            val localMean = (windowFrom..windowTo).map { points[it].value }.average()
            val threshold = max(median * thresholdFactor, localMean * thresholdFactor)
            if (value < threshold || value <= 0.0) continue
            if (points[i].timeMs - lastBeatMs < minSeparationMs) {
                // Keep the stronger of two close peaks.
                val previous = beats.lastOrNull()
                if (previous != null && value > previous.strength) {
                    beats[beats.lastIndex] = Beat(points[i].timeMs, value, confidence(value, threshold))
                    lastBeatMs = points[i].timeMs
                }
                continue
            }
            beats += Beat(points[i].timeMs, value, confidence(value, threshold))
            lastBeatMs = points[i].timeMs
        }
        return beats
    }

    private fun confidence(
        value: Double,
        threshold: Double,
    ): Double = if (threshold <= 0.0) 1.0 else (value / (threshold * 2.0)).coerceIn(0.0, 1.0)

    /**
     * Estimates tempo by autocorrelating the onset envelope over lags
     * corresponding to [minBpm]..[maxBpm]. Octave errors are damped by
     * preferring lags whose double also correlates (tempo prior).
     */
    fun estimateTempo(
        envelope: DataSeries,
        minBpm: Double = 60.0,
        maxBpm: Double = 180.0,
    ): TempoEstimate? {
        val points = envelope.points
        if (points.size < 8) return null
        val stepMs = medianStep(points)
        if (stepMs <= 0.0) return null
        val values = points.map { it.value }
        val mean = values.average()
        val centered = values.map { it - mean }
        val minLag = max(1, (60_000.0 / maxBpm / stepMs).toInt())
        val maxLag = min(points.size / 2, (60_000.0 / minBpm / stepMs).toInt())
        if (maxLag <= minLag) return null
        var bestLag = minLag
        var bestScore = Double.NEGATIVE_INFINITY
        val scores = mutableMapOf<Int, Double>()
        for (lag in minLag..maxLag) {
            var sum = 0.0
            var count = 0
            for (i in 0 until centered.size - lag) {
                sum += centered[i] * centered[i + lag]
                count++
            }
            val score = if (count == 0) 0.0 else sum / count
            scores[lag] = score
        }
        val maxScore = scores.values.maxOrNull() ?: return null
        // Periodic signals correlate equally at multiples of the true lag;
        // prefer the shortest lag scoring within 95% of the best so the
        // fundamental tempo wins over its half-tempo octave.
        val adjustedScores = scores
        val bestAdjusted = adjustedScores.values.maxOrNull() ?: return null
        bestLag =
            adjustedScores.entries
                .filter { it.value >= bestAdjusted * 0.95 }
                .minOf { it.key }
        bestScore = adjustedScores.getValue(bestLag)
        val intervalMs = bestLag * stepMs
        val bpm = 60_000.0 / intervalMs
        val onsets = detectOnsets(envelope)
        val firstBeat = onsets.firstOrNull()?.timeMs ?: points.first().timeMs
        val confidence =
            if (maxScore <= 0.0) {
                0.0
            } else {
                ((scores[bestLag] ?: 0.0) / maxScore).coerceIn(0.0, 1.0)
            }
        return TempoEstimate(bpm, firstBeat, confidence, intervalMs)
    }

    private fun medianStep(points: List<DataPoint>): Double {
        if (points.size < 2) return 0.0
        val steps = points.zipWithNext().map { (a, b) -> (b.timeMs - a.timeMs).toDouble() }.sorted()
        return steps[steps.size / 2]
    }

    /**
     * Snaps event times to the nearest beat of [tempo] when within
     * [toleranceMs]; events farther away keep their time (sync honesty).
     */
    fun quantizeToBeats(
        timesMs: List<Long>,
        tempo: TempoEstimate,
        toleranceMs: Long = 90L,
    ): List<Long> {
        if (tempo.beatIntervalMs <= 0.0) return timesMs
        return timesMs.map { time ->
            val beatsFromFirst = (time - tempo.firstBeatMs) / tempo.beatIntervalMs
            val nearestBeat = tempo.firstBeatMs + kotlin.math.round(beatsFromFirst) * tempo.beatIntervalMs
            if (abs(nearestBeat - time) <= toleranceMs) nearestBeat.toLong() else time
        }
    }

    /**
     * Attack/release envelope follower over a level series: fast attack,
     * exponential release. The standard way to turn audio level into a
     * smooth animation parameter without jitter.
     */
    fun followEnvelope(
        levels: DataSeries,
        attackMs: Double = 10.0,
        releaseMs: Double = 180.0,
    ): DataSeries {
        require(attackMs > 0 && releaseMs > 0) { "time constants must be positive" }
        if (levels.points.isEmpty()) return levels
        val out = mutableListOf<DataPoint>()
        var state = levels.points.first().value
        var previousMs = levels.points.first().timeMs
        for (point in levels.points) {
            val dt = max(0L, point.timeMs - previousMs).toDouble()
            previousMs = point.timeMs
            val tau = if (point.value > state) attackMs else releaseMs
            val coefficient = if (dt == 0.0) 0.0 else 1.0 - kotlin.math.exp(-dt / tau)
            state += (point.value - state) * coefficient
            out += DataPoint(point.timeMs, state)
        }
        return DataSeries(out, levels.name)
    }

    /** Normalises a level series to 0..1 with a noise floor and ceiling. */
    fun normalizeLevels(
        levels: DataSeries,
        floorDb: Double = -48.0,
        ceilingDb: Double = -3.0,
    ): DataSeries {
        require(ceilingDb > floorDb) { "ceiling must exceed floor" }
        return DataSeries(
            levels.points.map { point ->
                val db = Fft.toDecibels(point.value, floorDb)
                val normalized = ((db - floorDb) / (ceilingDb - floorDb)).coerceIn(0.0, 1.0)
                DataPoint(point.timeMs, normalized)
            },
            levels.name,
        )
    }

    /** Zero-crossing rate: rough noisiness/brightness indicator. */
    fun zeroCrossingRate(samples: DoubleArray): Double {
        if (samples.size < 2) return 0.0
        var crossings = 0
        for (i in 1 until samples.size) {
            if ((samples[i - 1] >= 0 && samples[i] < 0) || (samples[i - 1] < 0 && samples[i] >= 0)) {
                crossings++
            }
        }
        return crossings.toDouble() / (samples.size - 1)
    }
}
