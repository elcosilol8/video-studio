package com.rotalex.videostudio.core.engine.data

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Complex number for FFT work. */
data class Complex(
    val re: Double,
    val im: Double,
) {
    /** Sum. */
    operator fun plus(other: Complex): Complex = Complex(re + other.re, im + other.im)

    /** Difference. */
    operator fun minus(other: Complex): Complex = Complex(re - other.re, im - other.im)

    /** Product. */
    operator fun times(other: Complex): Complex = Complex(re * other.re - im * other.im, re * other.im + im * other.re)

    /** Scale. */
    operator fun times(scale: Double): Complex = Complex(re * scale, im * scale)

    /** Magnitude. */
    val magnitude: Double get() = sqrt(re * re + im * im)

    /** Squared magnitude (cheaper). */
    val magnitudeSq: Double get() = re * re + im * im

    /** Phase in radians, -pi..pi. */
    val phase: Double get() = kotlin.math.atan2(im, re)

    /** Complex conjugate. */
    fun conjugate(): Complex = Complex(re, -im)

    companion object {
        /** Zero. */
        val ZERO: Complex = Complex(0.0, 0.0)

        /** e^(i*angle). */
        fun exp(angleRad: Double): Complex = Complex(cos(angleRad), sin(angleRad))
    }
}

/** Window functions for spectral analysis. */
enum class WindowFunction { RECTANGULAR, HANN, HAMMING, BLACKMAN, BARTLETT }

/**
 * Own FFT implementation (iterative Cooley-Tukey radix-2, decimation in
 * time) plus the spectral helpers audio-reactive animation needs:
 * magnitude spectrum, log-frequency bands, spectral centroid/flux and
 * peak picking. No external DSP dependency; sizes are powers of two,
 * non-power inputs are zero-padded by [magnitudeSpectrum].
 */
object Fft {
    /** True when [n] is a power of two. */
    fun isPowerOfTwo(n: Int): Boolean = n > 0 && (n and (n - 1)) == 0

    /** Next power of two >= [n]. */
    fun nextPowerOfTwo(n: Int): Int {
        require(n > 0) { "n must be positive" }
        var result = 1
        while (result < n) result = result shl 1
        return result
    }

    /**
     * Forward FFT. Input size must be a power of two. Returns a new array;
     * input is not mutated.
     */
    fun fft(input: Array<Complex>): Array<Complex> {
        val n = input.size
        require(isPowerOfTwo(n)) { "FFT size must be a power of two, got $n" }
        val out = input.copyOf()
        // Bit-reversal permutation.
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val tmp = out[i]
                out[i] = out[j]
                out[j] = tmp
            }
        }
        var length = 2
        while (length <= n) {
            val angle = -2.0 * PI / length
            val wLength = Complex.exp(angle)
            for (i in 0 until n step length) {
                var w = Complex(1.0, 0.0)
                val half = length / 2
                for (k in 0 until half) {
                    val even = out[i + k]
                    val odd = out[i + k + half] * w
                    out[i + k] = even + odd
                    out[i + k + half] = even - odd
                    w *= wLength
                }
            }
            length = length shl 1
        }
        return out
    }

    /** Inverse FFT via conjugate trick, scaled by 1/n. */
    fun ifft(input: Array<Complex>): Array<Complex> {
        val n = input.size
        require(isPowerOfTwo(n)) { "IFFT size must be a power of two, got $n" }
        val conjugated = Array(n) { input[it].conjugate() }
        val transformed = fft(conjugated)
        return Array(n) { transformed[it].conjugate() * (1.0 / n) }
    }

    /** Window coefficient at position [i] of [n]. */
    fun windowCoefficient(
        kind: WindowFunction,
        i: Int,
        n: Int,
    ): Double {
        if (n <= 1) return 1.0
        val phase = 2.0 * PI * i / (n - 1)
        return when (kind) {
            WindowFunction.RECTANGULAR -> 1.0
            WindowFunction.HANN -> 0.5 - 0.5 * cos(phase)
            WindowFunction.HAMMING -> 0.54 - 0.46 * cos(phase)
            WindowFunction.BLACKMAN -> 0.42 - 0.5 * cos(phase) + 0.08 * cos(2.0 * phase)
            WindowFunction.BARTLETT -> 1.0 - abs(2.0 * i / (n - 1) - 1.0)
        }
    }

    /** Applies a window to real samples. */
    fun applyWindow(
        samples: DoubleArray,
        kind: WindowFunction,
    ): DoubleArray = DoubleArray(samples.size) { i -> samples[i] * windowCoefficient(kind, i, samples.size) }

    /**
     * Magnitude spectrum (single-sided, n/2 bins) of real [samples],
     * windowed and zero-padded to a power of two. Magnitudes are
     * normalised so a full-scale sine peaks near its amplitude.
     */
    fun magnitudeSpectrum(
        samples: DoubleArray,
        window: WindowFunction = WindowFunction.HANN,
    ): DoubleArray {
        if (samples.isEmpty()) return DoubleArray(0)
        val windowed = applyWindow(samples, window)
        val size = nextPowerOfTwo(samples.size)
        val input =
            Array(size) { i ->
                if (i < windowed.size) Complex(windowed[i], 0.0) else Complex.ZERO
            }
        val spectrum = fft(input)
        val coherentGain =
            when (window) {
                WindowFunction.RECTANGULAR -> 1.0
                WindowFunction.HANN -> 0.5
                WindowFunction.HAMMING -> 0.54
                WindowFunction.BLACKMAN -> 0.42
                WindowFunction.BARTLETT -> 0.5
            }
        val scale = 2.0 / (samples.size * coherentGain)
        return DoubleArray(size / 2) { bin -> spectrum[bin].magnitude * scale }
    }

    /** Frequency in Hz of FFT [bin] for [fftSize] at [sampleRateHz]. */
    fun binFrequency(
        bin: Int,
        fftSize: Int,
        sampleRateHz: Double,
    ): Double = bin * sampleRateHz / fftSize

    /** Bin index nearest to [frequencyHz]. */
    fun frequencyBin(
        frequencyHz: Double,
        fftSize: Int,
        sampleRateHz: Double,
    ): Int = (frequencyHz * fftSize / sampleRateHz).toInt().coerceIn(0, fftSize / 2 - 1)

    /**
     * Aggregates a magnitude spectrum into [bandCount] logarithmically
     * spaced bands between [minHz] and [maxHz] (perceptual spacing for
     * visualisers). Band value is the max magnitude inside it.
     */
    fun logBands(
        spectrum: DoubleArray,
        fftSize: Int,
        sampleRateHz: Double,
        bandCount: Int,
        minHz: Double = 40.0,
        maxHz: Double = 16_000.0,
    ): DoubleArray {
        require(bandCount > 0) { "bandCount must be positive" }
        require(maxHz > minHz && minHz > 0) { "bad frequency range" }
        val bands = DoubleArray(bandCount)
        val logMin = kotlin.math.ln(minHz)
        val logMax = kotlin.math.ln(maxHz)
        for (band in 0 until bandCount) {
            val lowHz = kotlin.math.exp(logMin + (logMax - logMin) * band / bandCount)
            val highHz = kotlin.math.exp(logMin + (logMax - logMin) * (band + 1) / bandCount)
            val lowBin = max(0, frequencyBin(lowHz, fftSize, sampleRateHz))
            val highBin = min(spectrum.size - 1, max(lowBin, frequencyBin(highHz, fftSize, sampleRateHz)))
            var peak = 0.0
            for (bin in lowBin..highBin) {
                if (bin in spectrum.indices) peak = max(peak, spectrum[bin])
            }
            bands[band] = peak
        }
        return bands
    }

    /** Spectral centroid (brightness) in Hz. */
    fun spectralCentroid(
        spectrum: DoubleArray,
        fftSize: Int,
        sampleRateHz: Double,
    ): Double {
        var weighted = 0.0
        var total = 0.0
        for (bin in spectrum.indices) {
            weighted += binFrequency(bin, fftSize, sampleRateHz) * spectrum[bin]
            total += spectrum[bin]
        }
        return if (total == 0.0) 0.0 else weighted / total
    }

    /**
     * Spectral flux between consecutive spectra: sum of positive magnitude
     * increases. The onset-detection workhorse.
     */
    fun spectralFlux(
        previous: DoubleArray,
        current: DoubleArray,
    ): Double {
        val size = min(previous.size, current.size)
        var flux = 0.0
        for (i in 0 until size) {
            val delta = current[i] - previous[i]
            if (delta > 0) flux += delta
        }
        return flux
    }

    /** Dominant frequency (largest magnitude bin), ignoring DC by default. */
    fun dominantFrequency(
        spectrum: DoubleArray,
        fftSize: Int,
        sampleRateHz: Double,
        ignoreDc: Boolean = true,
    ): Double {
        if (spectrum.isEmpty()) return 0.0
        val start = if (ignoreDc && spectrum.size > 1) 1 else 0
        var bestBin = start
        for (bin in start until spectrum.size) {
            if (spectrum[bin] > spectrum[bestBin]) bestBin = bin
        }
        // Parabolic interpolation for sub-bin accuracy.
        if (bestBin in 1 until spectrum.lastIndex) {
            val alpha = spectrum[bestBin - 1]
            val beta = spectrum[bestBin]
            val gamma = spectrum[bestBin + 1]
            val denominator = alpha - 2.0 * beta + gamma
            if (denominator != 0.0) {
                val offset = 0.5 * (alpha - gamma) / denominator
                return binFrequency(bestBin, fftSize, sampleRateHz) +
                    offset * sampleRateHz / fftSize
            }
        }
        return binFrequency(bestBin, fftSize, sampleRateHz)
    }

    /** Converts linear magnitude to decibels (floor at [floorDb]). */
    fun toDecibels(
        magnitude: Double,
        floorDb: Double = -96.0,
    ): Double = if (magnitude <= 0.0) floorDb else max(floorDb, 20.0 * log10(magnitude))

    /** Converts decibels back to linear magnitude. */
    fun fromDecibels(db: Double): Double = Math.pow(10.0, db / 20.0)

    /** Energy in a frequency range as a fraction of total energy. */
    fun bandEnergyRatio(
        spectrum: DoubleArray,
        fftSize: Int,
        sampleRateHz: Double,
        lowHz: Double,
        highHz: Double,
    ): Double {
        var band = 0.0
        var total = 0.0
        for (bin in spectrum.indices) {
            val energy = spectrum[bin] * spectrum[bin]
            total += energy
            val frequency = binFrequency(bin, fftSize, sampleRateHz)
            if (frequency in lowHz..highHz) band += energy
        }
        return if (total == 0.0) 0.0 else band / total
    }
}
