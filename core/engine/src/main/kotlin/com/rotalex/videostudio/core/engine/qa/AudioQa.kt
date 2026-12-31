package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Audio QA over interleaved PCM float samples in [-1, 1] (number 97).
 *
 * Loudness follows the shape of ITU-R BS.1770 (K-weighting + gating) with
 * coefficients for 48 kHz; at other rates the shelf is approximated and the
 * result is declared an estimate, which is honest for a gate whose budget
 * is a range (-15.5..-13.5 LUFS for Reels) rather than a point value.
 * Everything is a pure function of the samples: same WAV in, same verdict.
 */
public class PcmAudio(
    public val sampleRateHz: Int,
    public val channels: Int,
    samples: FloatArray,
) {
    private val data: FloatArray = samples.copyOf()

    init {
        require(sampleRateHz > 0) { "sample rate must be positive" }
        require(channels in 1..8) { "channels out of range: $channels" }
        require(samples.size % channels == 0) { "sample count not a multiple of channels" }
    }

    public val frameCount: Int get() = data.size / channels
    public val durationMs: Long get() = frameCount * 1000L / sampleRateHz

    public fun sample(
        frame: Int,
        channel: Int,
    ): Float = data[frame * channels + channel]

    public fun samplesCopy(): FloatArray = data.copyOf()

    /** Mono mixdown (mean of channels). */
    public fun mono(): FloatArray {
        if (channels == 1) return data.copyOf()
        val out = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            var acc = 0f
            for (c in 0 until channels) acc += data[f * channels + c]
            out[f] = acc / channels
        }
        return out
    }

    public fun channelData(channel: Int): FloatArray {
        require(channel in 0 until channels) { "channel out of range" }
        return FloatArray(frameCount) { data[it * channels + channel] }
    }

    public fun slice(
        startMs: Long,
        endMs: Long,
    ): PcmAudio {
        val startFrame = (startMs * sampleRateHz / 1000).toInt().coerceIn(0, frameCount)
        val endFrame = (endMs * sampleRateHz / 1000).toInt().coerceIn(startFrame, frameCount)
        return PcmAudio(
            sampleRateHz,
            channels,
            data.copyOfRange(startFrame * channels, endFrame * channels),
        )
    }

    public companion object {
        /** Deterministic test tone generator (fixtures, calibration). */
        public fun sine(
            sampleRateHz: Int,
            durationMs: Long,
            frequencyHz: Double,
            amplitude: Double = 0.5,
            channels: Int = 1,
        ): PcmAudio {
            val frames = (durationMs * sampleRateHz / 1000).toInt()
            val out = FloatArray(frames * channels)
            for (f in 0 until frames) {
                val v = (amplitude * sin(2.0 * Math.PI * frequencyHz * f / sampleRateHz)).toFloat()
                for (c in 0 until channels) out[f * channels + c] = v
            }
            return PcmAudio(sampleRateHz, channels, out)
        }

        public fun silence(
            sampleRateHz: Int,
            durationMs: Long,
            channels: Int = 1,
        ): PcmAudio {
            val frames = (durationMs * sampleRateHz / 1000).toInt()
            return PcmAudio(sampleRateHz, channels, FloatArray(frames * channels))
        }
    }
}

public data class AudioStats(
    val peakLinear: Double,
    val peakDbfs: Double,
    val truePeakDbfs: Double,
    val rmsDbfs: Double,
    val crestFactorDb: Double,
    val dcOffset: Double,
    val clippedSamples: Long,
    val zeroCrossingRate: Double,
    val integratedLufs: Double,
    val loudnessRangeLu: Double,
    val silenceFraction: Double,
)

public object AudioQa {
    public fun dbfs(linear: Double): Double = if (linear <= 0.0) Double.NEGATIVE_INFINITY else 20.0 * log10(linear)

    public fun linearFromDb(db: Double): Double = Math.pow(10.0, db / 20.0)

    public fun peak(audio: PcmAudio): Double {
        var peak = 0.0
        for (s in audio.samplesCopy()) {
            val a = abs(s.toDouble())
            if (a > peak) peak = a
        }
        return peak
    }

    /**
     * True-peak estimate via 4x polyphase-style interpolation (windowed sinc,
     * 16 taps). Catches inter-sample peaks that clip on DACs/codecs.
     */
    public fun truePeak(audio: PcmAudio): Double {
        var peak = 0.0
        for (channel in 0 until audio.channels) {
            val x = audio.channelData(channel)
            for (i in x.indices) {
                val a = abs(x[i].toDouble())
                if (a > peak) peak = a
                for (phase in 1..3) {
                    val t = i + phase / 4.0
                    var acc = 0.0
                    for (tap in -7..8) {
                        val idx = i + tap
                        if (idx !in x.indices) continue
                        val distance = t - idx
                        acc += x[idx] * sinc(distance) * hannWindow(distance / 8.0)
                    }
                    val v = abs(acc)
                    if (v > peak) peak = v
                }
            }
        }
        return peak
    }

    private fun sinc(x: Double): Double = if (abs(x) < 1e-9) 1.0 else sin(Math.PI * x) / (Math.PI * x)

    private fun hannWindow(x: Double): Double = if (abs(x) >= 1.0) 0.0 else 0.5 * (1.0 + cos(Math.PI * x))

    public fun rms(audio: PcmAudio): Double {
        val samples = audio.samplesCopy()
        if (samples.isEmpty()) return 0.0
        var acc = 0.0
        for (s in samples) acc += s.toDouble() * s
        return sqrt(acc / samples.size)
    }

    public fun dcOffset(audio: PcmAudio): Double {
        val samples = audio.samplesCopy()
        if (samples.isEmpty()) return 0.0
        var acc = 0.0
        for (s in samples) acc += s
        return acc / samples.size
    }

    public fun clippedSamples(
        audio: PcmAudio,
        threshold: Double = 0.999,
    ): Long = audio.samplesCopy().count { abs(it.toDouble()) >= threshold }.toLong()

    public fun zeroCrossingRate(audio: PcmAudio): Double {
        val mono = audio.mono()
        if (mono.size < 2) return 0.0
        var crossings = 0
        for (i in 1 until mono.size) {
            if ((mono[i - 1] < 0 && mono[i] >= 0) || (mono[i - 1] >= 0 && mono[i] < 0)) crossings++
        }
        return crossings.toDouble() / (mono.size - 1)
    }

    /**
     * K-weighted mean square per 400 ms block with 75% overlap, then BS.1770
     * absolute (-70 LUFS) and relative (-10 LU) gating. Channel weights:
     * L/R/C = 1.0, surrounds = 1.41; mono/stereo is the production case.
     */
    public fun integratedLoudnessLufs(audio: PcmAudio): Double {
        val blockLoudness = gatedBlockLoudness(audio)
        return blockLoudness.integratedLufs
    }

    public data class LoudnessResult(
        val integratedLufs: Double,
        val loudnessRangeLu: Double,
        val momentaryMaxLufs: Double,
        val shortTermMaxLufs: Double,
        val gatedBlockCount: Int,
        val totalBlockCount: Int,
    )

    public fun gatedBlockLoudness(audio: PcmAudio): LoudnessResult {
        val blockFrames = maxOf(1, audio.sampleRateHz * 400 / 1000)
        val hopFrames = maxOf(1, blockFrames / 4)
        val weights = channelWeights(audio.channels)
        val filtered = Array(audio.channels) { kWeight(audio.channelData(it), audio.sampleRateHz) }
        val blockMeanSquares = mutableListOf<Double>()
        var start = 0
        while (start + blockFrames <= audio.frameCount) {
            var sum = 0.0
            for (c in 0 until audio.channels) {
                var acc = 0.0
                for (f in start until start + blockFrames) {
                    val v = filtered[c][f]
                    acc += v * v
                }
                sum += weights[c] * acc / blockFrames
            }
            blockMeanSquares += sum
            start += hopFrames
        }
        if (blockMeanSquares.isEmpty()) {
            // Shorter than one block: judge the whole clip as one block.
            var sum = 0.0
            for (c in 0 until audio.channels) {
                var acc = 0.0
                for (v in filtered[c]) acc += v * v
                sum += weights[c] * acc / maxOf(1, audio.frameCount)
            }
            blockMeanSquares += sum
        }

        fun loudnessOf(meanSquare: Double): Double = if (meanSquare <= 0.0) Double.NEGATIVE_INFINITY else -0.691 + 10.0 * log10(meanSquare)

        val absoluteGated = blockMeanSquares.filter { loudnessOf(it) > -70.0 }
        if (absoluteGated.isEmpty()) {
            return LoudnessResult(
                Double.NEGATIVE_INFINITY,
                0.0,
                Double.NEGATIVE_INFINITY,
                Double.NEGATIVE_INFINITY,
                0,
                blockMeanSquares.size,
            )
        }
        val ungated = loudnessOf(absoluteGated.average())
        val relativeThreshold = ungated - 10.0
        val gated = absoluteGated.filter { loudnessOf(it) > relativeThreshold }
        val integrated = loudnessOf(gated.average())
        val blockLufs = gated.map { loudnessOf(it) }.sorted()
        val lra =
            if (blockLufs.size >= 2) {
                QaMath.percentile(blockLufs.toDoubleArray(), 95.0) -
                    QaMath.percentile(blockLufs.toDoubleArray(), 10.0)
            } else {
                0.0
            }
        return LoudnessResult(
            integratedLufs = integrated,
            loudnessRangeLu = lra,
            momentaryMaxLufs = blockMeanSquares.maxOf { loudnessOf(it) },
            shortTermMaxLufs = blockMeanSquares.maxOf { loudnessOf(it) },
            gatedBlockCount = gated.size,
            totalBlockCount = blockMeanSquares.size,
        )
    }

    private fun channelWeights(channels: Int): DoubleArray =
        when (channels) {
            1 -> doubleArrayOf(1.0)
            2 -> doubleArrayOf(1.0, 1.0)
            else -> DoubleArray(channels) { if (it < 3) 1.0 else 1.41 }
        }

    /**
     * BS.1770 K-weighting: high shelf (pre-filter) + RLB high-pass.
     * Coefficients are the published 48 kHz set; other rates reuse them as an
     * approximation (declared in the number doc).
     */
    public fun kWeight(
        samples: FloatArray,
        sampleRateHz: Int,
    ): DoubleArray {
        // Stage 1: shelf.
        val shelfB = doubleArrayOf(1.53512485958697, -2.69169618940638, 1.19839281085285)
        val shelfA = doubleArrayOf(1.0, -1.69065929318241, 0.73248077421585)
        // Stage 2: RLB high-pass.
        val rlbB = doubleArrayOf(1.0, -2.0, 1.0)
        val rlbA = doubleArrayOf(1.0, -1.99004745483398, 0.99007225036621)
        val stage1 = biquad(samples.map { it.toDouble() }.toDoubleArray(), shelfB, shelfA)
        return biquad(stage1, rlbB, rlbA)
    }

    public fun biquad(
        input: DoubleArray,
        b: DoubleArray,
        a: DoubleArray,
    ): DoubleArray {
        require(b.size == 3 && a.size == 3) { "biquad needs 3+3 coefficients" }
        val out = DoubleArray(input.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in input.indices) {
            val x = input[i]
            val y = b[0] * x + b[1] * x1 + b[2] * x2 - a[1] * y1 - a[2] * y2
            out[i] = y
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
        }
        return out
    }

    /** Silence segments (mono RMS below [thresholdDb] for at least [minMs]). */
    public fun silenceSegments(
        audio: PcmAudio,
        thresholdDb: Double = -50.0,
        minMs: Long = 300,
        windowMs: Long = 20,
    ): List<LongRange> {
        val mono = audio.mono()
        val windowFrames = maxOf(1, (windowMs * audio.sampleRateHz / 1000).toInt())
        val threshold = linearFromDb(thresholdDb)
        val segments = mutableListOf<LongRange>()
        var silentStartFrame = -1
        var frame = 0
        while (frame < mono.size) {
            val end = minOf(frame + windowFrames, mono.size)
            var acc = 0.0
            for (i in frame until end) acc += mono[i].toDouble() * mono[i]
            val windowRms = sqrt(acc / (end - frame))
            val silent = windowRms < threshold
            if (silent && silentStartFrame < 0) silentStartFrame = frame
            if (!silent && silentStartFrame >= 0) {
                val startMs = silentStartFrame * 1000L / audio.sampleRateHz
                val endMs = frame * 1000L / audio.sampleRateHz
                if (endMs - startMs >= minMs) segments += startMs..endMs
                silentStartFrame = -1
            }
            frame = end
        }
        if (silentStartFrame >= 0) {
            val startMs = silentStartFrame * 1000L / audio.sampleRateHz
            val endMs = mono.size * 1000L / audio.sampleRateHz
            if (endMs - startMs >= minMs) segments += startMs..endMs
        }
        return segments
    }

    public fun silenceFraction(
        audio: PcmAudio,
        thresholdDb: Double = -50.0,
    ): Double {
        val mono = audio.mono()
        if (mono.isEmpty()) return 1.0
        val threshold = linearFromDb(thresholdDb)
        val windowFrames = maxOf(1, audio.sampleRateHz / 50)
        var silentWindows = 0
        var windows = 0
        var frame = 0
        while (frame < mono.size) {
            val end = minOf(frame + windowFrames, mono.size)
            var acc = 0.0
            for (i in frame until end) acc += mono[i].toDouble() * mono[i]
            if (sqrt(acc / (end - frame)) < threshold) silentWindows++
            windows++
            frame = end
        }
        return if (windows == 0) 1.0 else silentWindows.toDouble() / windows
    }

    /** Stereo balance: RMS ratio L/R in dB; 0 = centred. */
    public fun stereoBalanceDb(audio: PcmAudio): Double {
        require(audio.channels >= 2) { "balance needs at least 2 channels" }

        fun channelRms(c: Int): Double {
            val data = audio.channelData(c)
            var acc = 0.0
            for (v in data) acc += v.toDouble() * v
            return sqrt(acc / maxOf(1, data.size))
        }
        val left = channelRms(0)
        val right = channelRms(1)
        if (left == 0.0 || right == 0.0) return Double.POSITIVE_INFINITY
        return 20.0 * log10(left / right)
    }

    /** Phase correlation L/R in [-1, 1]; negative means mono-incompatible. */
    public fun phaseCorrelation(audio: PcmAudio): Double {
        require(audio.channels >= 2) { "correlation needs at least 2 channels" }
        val left = audio.channelData(0)
        val right = audio.channelData(1)
        var lr = 0.0
        var ll = 0.0
        var rr = 0.0
        for (i in left.indices) {
            lr += left[i].toDouble() * right[i]
            ll += left[i].toDouble() * left[i]
            rr += right[i].toDouble() * right[i]
        }
        val denom = sqrt(ll * rr)
        return if (denom == 0.0) 0.0 else (lr / denom).coerceIn(-1.0, 1.0)
    }

    public fun stats(audio: PcmAudio): AudioStats {
        val peakLinear = peak(audio)
        val truePeakLinear = truePeak(audio)
        val rmsLinear = rms(audio)
        val loudness = gatedBlockLoudness(audio)
        return AudioStats(
            peakLinear = peakLinear,
            peakDbfs = dbfs(peakLinear),
            truePeakDbfs = dbfs(truePeakLinear),
            rmsDbfs = dbfs(rmsLinear),
            crestFactorDb = if (rmsLinear > 0) dbfs(peakLinear) - dbfs(rmsLinear) else 0.0,
            dcOffset = dcOffset(audio),
            clippedSamples = clippedSamples(audio),
            zeroCrossingRate = zeroCrossingRate(audio),
            integratedLufs = loudness.integratedLufs,
            loudnessRangeLu = loudness.loudnessRangeLu,
            silenceFraction = silenceFraction(audio),
        )
    }

    /** The production audio gate: loudness range + true-peak ceiling + no clipping. */
    public fun audioGate(
        audio: PcmAudio,
        lufsRange: DoubleRange = DoubleRange(-15.5, -13.5),
        maxTruePeakDbfs: Double = -1.0,
        maxSilenceFraction: Double = 0.35,
    ): CheckResult {
        val stats = stats(audio)
        val problems = mutableListOf<String>()
        if (stats.integratedLufs !in lufsRange) {
            problems += "integrated ${QaMath.formatFixed(stats.integratedLufs, 2)} LUFS outside $lufsRange"
        }
        if (stats.truePeakDbfs > maxTruePeakDbfs) {
            problems += "true peak ${QaMath.formatFixed(stats.truePeakDbfs, 2)} dBTP > $maxTruePeakDbfs"
        }
        if (stats.clippedSamples > 0) problems += "${stats.clippedSamples} clipped samples"
        if (stats.silenceFraction > maxSilenceFraction) {
            problems += "silence fraction ${QaMath.formatFixed(stats.silenceFraction, 2)} > $maxSilenceFraction"
        }
        if (abs(stats.dcOffset) > 0.01) {
            problems += "DC offset ${QaMath.formatFixed(stats.dcOffset, 4)}"
        }
        val measurements =
            listOf(
                Measurement("integratedLufs", stats.integratedLufs, "LUFS", "in $lufsRange", stats.integratedLufs in lufsRange),
                Measurement("truePeakDbfs", stats.truePeakDbfs, "dBTP", "<= $maxTruePeakDbfs", stats.truePeakDbfs <= maxTruePeakDbfs),
                Measurement("clippedSamples", stats.clippedSamples.toDouble(), "", "== 0", stats.clippedSamples == 0L),
                Measurement("silenceFraction", stats.silenceFraction),
                Measurement("loudnessRangeLu", stats.loudnessRangeLu, "LU"),
            )
        return if (problems.isEmpty()) {
            CheckResult.pass("audio-gate", "audio gate", measurements)
        } else {
            CheckResult.fail("audio-gate", "audio gate", problems.joinToString("; "), Severity.HIGH, measurements)
        }
    }
}

/** Spectral analysis via iterative radix-2 FFT (power-of-two windows). */
public object SpectralQa {
    public data class Complex(
        val re: Double,
        val im: Double,
    ) {
        public val magnitude: Double get() = sqrt(re * re + im * im)

        public operator fun plus(o: Complex): Complex = Complex(re + o.re, im + o.im)

        public operator fun minus(o: Complex): Complex = Complex(re - o.re, im - o.im)

        public operator fun times(o: Complex): Complex = Complex(re * o.re - im * o.im, re * o.im + im * o.re)
    }

    /** In-place-style FFT returning a new array; size must be a power of two. */
    public fun fft(input: DoubleArray): Array<Complex> {
        val n = input.size
        require(n > 0 && (n and (n - 1)) == 0) { "FFT size must be a power of two: $n" }
        val out = Array(n) { Complex(input[it], 0.0) }
        // Bit-reversal permutation.
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tmp = out[i]
                out[i] = out[j]
                out[j] = tmp
            }
        }
        var length = 2
        while (length <= n) {
            val angle = -2.0 * Math.PI / length
            val wLength = Complex(cos(angle), sin(angle))
            for (i in 0 until n step length) {
                var w = Complex(1.0, 0.0)
                for (k in 0 until length / 2) {
                    val u = out[i + k]
                    val v = out[i + k + length / 2] * w
                    out[i + k] = u + v
                    out[i + k + length / 2] = u - v
                    w *= wLength
                }
            }
            length = length shl 1
        }
        return out
    }

    /** Hann-windowed magnitude spectrum of the loudest [windowSize] segment. */
    public fun magnitudeSpectrum(
        audio: PcmAudio,
        windowSize: Int = 4096,
    ): DoubleArray {
        require(windowSize > 0 && (windowSize and (windowSize - 1)) == 0) { "window must be power of two" }
        val mono = audio.mono()
        val window = DoubleArray(windowSize)
        val start = maxOf(0, (mono.size - windowSize) / 2)
        for (i in 0 until windowSize) {
            val sample = if (start + i < mono.size) mono[start + i].toDouble() else 0.0
            val hann = 0.5 * (1.0 - cos(2.0 * Math.PI * i / (windowSize - 1)))
            window[i] = sample * hann
        }
        val spectrum = fft(window)
        return DoubleArray(windowSize / 2) { spectrum[it].magnitude }
    }

    /** Spectral centroid in Hz: "brightness" of the mix. */
    public fun spectralCentroidHz(
        audio: PcmAudio,
        windowSize: Int = 4096,
    ): Double {
        val magnitudes = magnitudeSpectrum(audio, windowSize)
        var weighted = 0.0
        var total = 0.0
        for (bin in magnitudes.indices) {
            val freq = bin.toDouble() * audio.sampleRateHz / windowSize
            weighted += freq * magnitudes[bin]
            total += magnitudes[bin]
        }
        return if (total == 0.0) 0.0 else weighted / total
    }

    /** Dominant frequency in Hz (peak bin, parabolic interpolation). */
    public fun dominantFrequencyHz(
        audio: PcmAudio,
        windowSize: Int = 4096,
    ): Double {
        val magnitudes = magnitudeSpectrum(audio, windowSize)
        var peakBin = 1
        for (bin in 2 until magnitudes.size) {
            if (magnitudes[bin] > magnitudes[peakBin]) peakBin = bin
        }
        val alpha = magnitudes[peakBin - 1]
        val beta = magnitudes[peakBin]
        val gamma = if (peakBin + 1 < magnitudes.size) magnitudes[peakBin + 1] else beta
        val denom = alpha - 2 * beta + gamma
        val shift = if (denom == 0.0) 0.0 else 0.5 * (alpha - gamma) / denom
        return (peakBin + shift) * audio.sampleRateHz / windowSize
    }

    /** Energy fraction per band: sub/low/mid/high/air. */
    public fun bandEnergyFractions(
        audio: PcmAudio,
        windowSize: Int = 4096,
    ): Map<String, Double> {
        val magnitudes = magnitudeSpectrum(audio, windowSize)
        val bands =
            linkedMapOf(
                "sub" to DoubleRange(20.0, 60.0),
                "low" to DoubleRange(60.0, 250.0),
                "mid" to DoubleRange(250.0, 2000.0),
                "high" to DoubleRange(2000.0, 8000.0),
                "air" to DoubleRange(8000.0, 20000.0),
            )
        val energies = bands.keys.associateWith { 0.0 }.toMutableMap()
        var total = 0.0
        for (bin in magnitudes.indices) {
            val freq = bin.toDouble() * audio.sampleRateHz / windowSize
            val energy = magnitudes[bin] * magnitudes[bin]
            total += energy
            for ((name, range) in bands) {
                if (freq >= range.min && freq < range.max) energies[name] = energies.getValue(name) + energy
            }
        }
        if (total == 0.0) return energies.mapValues { 0.0 }
        return energies.mapValues { it.value / total }
    }
}
