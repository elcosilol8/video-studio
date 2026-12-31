package com.rotalex.videostudio.core.engine.engine2.kernel

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin audio DSP reference kernels: biquad filters, dynamics,
 * loudness estimation, resampling and mixing. Same role as the image
 * reference kernels — canonical fallback and gate parity target — and the
 * math behind the -14 LUFS delivery gate.
 */

object AudioKernels {
    /** RBJ biquad, direct form I, stateful per channel instance. */
    class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double,
    ) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun process(input: Double): Double {
            val output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = input
            y2 = y1
            y1 = output
            return output
        }

        fun processBlock(samples: DoubleArray): DoubleArray = DoubleArray(samples.size) { process(samples[it]) }

        fun reset() {
            x1 = 0.0
            x2 = 0.0
            y1 = 0.0
            y2 = 0.0
        }

        companion object {
            fun lowPass(
                sampleRate: Int,
                frequency: Double,
                q: Double = 0.7071,
            ): Biquad {
                val w = 2 * PI * frequency / sampleRate
                val alpha = sin(w) / (2 * q)
                val cosW = cos(w)
                val a0 = 1 + alpha
                return Biquad(
                    (1 - cosW) / 2 / a0,
                    (1 - cosW) / a0,
                    (1 - cosW) / 2 / a0,
                    -2 * cosW / a0,
                    (1 - alpha) / a0,
                )
            }

            fun highPass(
                sampleRate: Int,
                frequency: Double,
                q: Double = 0.7071,
            ): Biquad {
                val w = 2 * PI * frequency / sampleRate
                val alpha = sin(w) / (2 * q)
                val cosW = cos(w)
                val a0 = 1 + alpha
                return Biquad(
                    (1 + cosW) / 2 / a0,
                    -(1 + cosW) / a0,
                    (1 + cosW) / 2 / a0,
                    -2 * cosW / a0,
                    (1 - alpha) / a0,
                )
            }

            fun peaking(
                sampleRate: Int,
                frequency: Double,
                q: Double,
                gainDb: Double,
            ): Biquad {
                val a = 10.0.pow(gainDb / 40.0)
                val w = 2 * PI * frequency / sampleRate
                val alpha = sin(w) / (2 * q)
                val cosW = cos(w)
                val a0 = 1 + alpha / a
                return Biquad(
                    (1 + alpha * a) / a0,
                    -2 * cosW / a0,
                    (1 - alpha * a) / a0,
                    -2 * cosW / a0,
                    (1 - alpha / a) / a0,
                )
            }
        }
    }

    fun gainDb(
        samples: DoubleArray,
        db: Double,
    ): DoubleArray {
        val factor = 10.0.pow(db / 20.0)
        return DoubleArray(samples.size) { samples[it] * factor }
    }

    fun peak(samples: DoubleArray): Double = samples.maxOfOrNull { abs(it) } ?: 0.0

    fun rms(samples: DoubleArray): Double {
        if (samples.isEmpty()) return 0.0
        return sqrt(samples.sumOf { it * it } / samples.size)
    }

    fun dbfs(amplitude: Double): Double = if (amplitude <= 0.0) Double.NEGATIVE_INFINITY else 20 * log10(amplitude)

    /**
     * Integrated loudness approximation (K-weighted, gated simplified):
     * shelf + high-pass pre-filter, mean square, -0.691 offset. Close
     * enough for planning; delivery verification uses the probe value.
     */
    fun integratedLufs(
        samples: DoubleArray,
        sampleRate: Int,
    ): Double {
        if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
        val shelf = Biquad.peaking(sampleRate, 1681.0, 0.7071, 4.0)
        val highPass = Biquad.highPass(sampleRate, 38.0, 0.5)
        var sumSquares = 0.0
        for (sample in samples) {
            val filtered = highPass.process(shelf.process(sample))
            sumSquares += filtered * filtered
        }
        val meanSquare = sumSquares / samples.size
        if (meanSquare <= 0.0) return Double.NEGATIVE_INFINITY
        return -0.691 + 10 * log10(meanSquare)
    }

    /** Gain needed to hit a loudness target, capped to avoid clipping. */
    fun normalizationGainDb(
        samples: DoubleArray,
        sampleRate: Int,
        targetLufs: Double = -14.0,
        maxTruePeakDb: Double = -1.0,
    ): Double {
        val current = integratedLufs(samples, sampleRate)
        if (current == Double.NEGATIVE_INFINITY) return 0.0
        val wanted = targetLufs - current
        val peakDb = dbfs(peak(samples))
        val headroom = maxTruePeakDb - peakDb
        return min(wanted, headroom)
    }

    /** Feed-forward compressor with attack/release envelope. */
    class Compressor(
        private val sampleRate: Int,
        private val thresholdDb: Double,
        private val ratio: Double,
        attackMillis: Double = 10.0,
        releaseMillis: Double = 100.0,
        private val makeupDb: Double = 0.0,
    ) {
        init {
            require(ratio >= 1.0)
        }

        private val attackCoeff = kotlin.math.exp(-1.0 / (attackMillis / 1000.0 * sampleRate))
        private val releaseCoeff = kotlin.math.exp(-1.0 / (releaseMillis / 1000.0 * sampleRate))
        private var envelope = 0.0

        fun process(input: Double): Double {
            val level = abs(input)
            val coeff = if (level > envelope) attackCoeff else releaseCoeff
            envelope = coeff * envelope + (1 - coeff) * level
            val envelopeDb = dbfs(max(envelope, 1e-9))
            val overDb = envelopeDb - thresholdDb
            val gainReductionDb = if (overDb > 0) overDb * (1.0 - 1.0 / ratio) else 0.0
            val gain = 10.0.pow((makeupDb - gainReductionDb) / 20.0)
            return input * gain
        }

        fun processBlock(samples: DoubleArray): DoubleArray = DoubleArray(samples.size) { process(samples[it]) }
    }

    /** Soft-clip limiter: tanh saturation approaching the ceiling. */
    fun softLimit(
        samples: DoubleArray,
        ceilingDb: Double = -1.0,
    ): DoubleArray {
        val ceiling = 10.0.pow(ceilingDb / 20.0)
        return DoubleArray(samples.size) { ceiling * tanh(samples[it] / ceiling) }
    }

    /** Linear-interpolation resampler (planning/preview quality). */
    fun resample(
        samples: DoubleArray,
        fromRate: Int,
        toRate: Int,
    ): DoubleArray {
        require(fromRate > 0 && toRate > 0)
        if (fromRate == toRate) return samples.copyOf()
        val outLength = (samples.size.toLong() * toRate / fromRate).toInt()
        val out = DoubleArray(outLength)
        val ratio = fromRate.toDouble() / toRate
        for (i in out.indices) {
            val position = i * ratio
            val index = position.toInt()
            val fraction = position - index
            val a = samples[min(index, samples.lastIndex)]
            val b = samples[min(index + 1, samples.lastIndex)]
            out[i] = a + (b - a) * fraction
        }
        return out
    }

    /** Windowed-sinc resampler (delivery quality), deterministic. */
    fun resampleSinc(
        samples: DoubleArray,
        fromRate: Int,
        toRate: Int,
        halfWidth: Int = 16,
    ): DoubleArray {
        require(fromRate > 0 && toRate > 0 && halfWidth >= 2)
        if (fromRate == toRate) return samples.copyOf()
        val ratio = fromRate.toDouble() / toRate
        val cutoff = min(1.0, 1.0 / ratio)
        val outLength = (samples.size.toLong() * toRate / fromRate).toInt()
        val out = DoubleArray(outLength)
        for (i in out.indices) {
            val center = i * ratio
            var sum = 0.0
            var weightSum = 0.0
            val start = max(0, (center - halfWidth).toInt())
            val end = min(samples.lastIndex, (center + halfWidth).toInt())
            for (j in start..end) {
                val x = (j - center) * cutoff
                val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
                val window = 0.5 + 0.5 * cos(PI * (j - center) / halfWidth)
                val weight = sinc * window
                sum += samples[j] * weight
                weightSum += weight
            }
            out[i] = if (weightSum == 0.0) 0.0 else sum / weightSum
        }
        return out
    }

    /** Mix tracks with per-track gain and offset (in samples). */
    data class Track(
        val samples: DoubleArray,
        val gainDb: Double = 0.0,
        val offsetSamples: Int = 0,
    )

    fun mix(tracks: List<Track>): DoubleArray {
        if (tracks.isEmpty()) return DoubleArray(0)
        val length = tracks.maxOf { it.offsetSamples + it.samples.size }
        val out = DoubleArray(length)
        for (track in tracks) {
            val factor = 10.0.pow(track.gainDb / 20.0)
            for (i in track.samples.indices) {
                out[track.offsetSamples + i] += track.samples[i] * factor
            }
        }
        return out
    }

    /** Fade in/out with raised-cosine curves. */
    fun fade(
        samples: DoubleArray,
        fadeInSamples: Int,
        fadeOutSamples: Int,
    ): DoubleArray {
        val out = samples.copyOf()
        for (i in 0 until min(fadeInSamples, out.size)) {
            val t = i.toDouble() / fadeInSamples
            out[i] *= 0.5 - 0.5 * cos(PI * t)
        }
        for (i in 0 until min(fadeOutSamples, out.size)) {
            val index = out.lastIndex - i
            val t = i.toDouble() / fadeOutSamples
            out[index] *= 0.5 - 0.5 * cos(PI * t)
        }
        return out
    }

    /** Silence detection: regions below threshold longer than minDuration. */
    fun silenceRegions(
        samples: DoubleArray,
        sampleRate: Int,
        thresholdDb: Double = -50.0,
        minDurationMillis: Long = 200,
    ): List<LongRange> {
        val threshold = 10.0.pow(thresholdDb / 20.0)
        val minSamples = minDurationMillis * sampleRate / 1000
        val regions = mutableListOf<LongRange>()
        var start = -1
        for (i in samples.indices) {
            if (abs(samples[i]) < threshold) {
                if (start < 0) start = i
            } else {
                if (start >= 0 && i - start >= minSamples) {
                    regions += start.toLong() until i.toLong()
                }
                start = -1
            }
        }
        if (start >= 0 && samples.size - start >= minSamples) {
            regions += start.toLong() until samples.size.toLong()
        }
        return regions
    }
}
