package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Idea 39: text audio codec ("card + sound in one editable text file").
 * Sparse MDCT coefficients serialized as XML-like tags, in the spirit of
 * the Qwen-SVG experiment: <cosine>/<band> are invented tags, not SVG.
 * Encoder keeps the largest coefficients per frame plus per-band residual
 * energy; decoder overlap-adds and refills discarded bins with seeded
 * band noise. Deterministic, zero dependencies. It does not synthesize
 * speech from text and does not replace a real TTS/Opus pipeline; its
 * value is diffable, embeddable SFX at roughly tens of kbit/s.
 */

data class CodecConfig(
    val sampleRate: Int = 22050,
    val frameSize: Int = 512, // MDCT length; window is 2*frameSize, hop = frameSize
    val keepPerFrame: Int = 42,
    val quantStep: Double = 0.012,
    val bandCount: Int = 10,
    val noiseFill: Boolean = true,
    val channels: Int = 1,
) {
    init {
        require(sampleRate > 0) { "sampleRate > 0" }
        require(frameSize in 64..4096) { "frameSize 64..4096" }
        require(keepPerFrame in 1..frameSize) { "keepPerFrame in range" }
        require(quantStep > 0.0) { "quantStep > 0" }
        require(bandCount in 1..32) { "bandCount 1..32" }
        require(channels in 1..2) { "channels 1..2" }
    }

    val hop: Int get() = frameSize
    val windowSize: Int get() = frameSize * 2
    val framesPerSecond: Double get() = sampleRate.toDouble() / frameSize
}

data class SparseCoeff(
    val bin: Int,
    val quantized: Int,
)

data class BandEnergy(
    val band: Int,
    val energy: Double,
)

data class CodecFrame(
    val index: Int,
    val channel: Int,
    val coeffs: List<SparseCoeff>,
    val bands: List<BandEnergy>,
)

data class EncodedSound(
    val config: CodecConfig,
    val totalSamplesPerChannel: Int,
    val frames: List<CodecFrame>,
    val seed: Long = 1234L,
) {
    val durationSeconds: Double
        get() = totalSamplesPerChannel.toDouble() / config.sampleRate
    val coeffCount: Int get() = frames.sumOf { it.coeffs.size }
}

/** MDCT/IMDCT pair with sine window; perfect reconstruction when lossless. */
object Mdct {
    fun window(size: Int): DoubleArray {
        val n = size / 2
        return DoubleArray(size) { i -> sin(PI * (i + 0.5) / (2.0 * n)) }
    }

    /** [frame] length 2N -> N coefficients. */
    fun forward(frame: DoubleArray): DoubleArray {
        val n = frame.size / 2
        require(frame.size % 2 == 0 && n >= 2) { "frame even length" }
        val w = window(frame.size)
        val out = DoubleArray(n)
        for (k in 0 until n) {
            var sum = 0.0
            val freq = PI / n * (k + 0.5)
            for (i in frame.indices) {
                sum += frame[i] * w[i] * cos(freq * (i + 0.5 + n / 2.0))
            }
            out[k] = sum
        }
        return out
    }

    /** N coefficients -> 2N windowed samples ready for overlap-add. */
    fun inverse(coeffs: DoubleArray): DoubleArray {
        val n = coeffs.size
        val w = window(n * 2)
        val out = DoubleArray(n * 2)
        for (i in 0 until n * 2) {
            var sum = 0.0
            for (k in 0 until n) {
                sum += coeffs[k] * cos(PI / n * (i + 0.5 + n / 2.0) * (k + 0.5))
            }
            out[i] = sum * (2.0 / n) * w[i]
        }
        return out
    }

    /** Frequency (Hz) of MDCT bin [k]. */
    fun binFrequency(
        k: Int,
        frameSize: Int,
        sampleRate: Int,
    ): Double = (k + 0.5) * sampleRate / (2.0 * frameSize)
}

/** Log-spaced band edges over MDCT bins (perceptual-ish grouping). */
fun bandEdges(
    frameSize: Int,
    bandCount: Int,
): IntArray {
    val edges = IntArray(bandCount + 1)
    edges[0] = 0
    edges[bandCount] = frameSize
    for (b in 1 until bandCount) {
        val f = b.toDouble() / bandCount
        // Exponential spacing: more bands at low frequencies.
        val edge = (Math.pow(frameSize.toDouble(), f)).roundToInt()
        edges[b] =
            clamp(edge.toDouble(), (edges[b - 1] + 1).toDouble(), frameSize.toDouble())
                .toInt()
    }
    return edges
}

fun bandOfBin(
    bin: Int,
    edges: IntArray,
): Int {
    for (b in 0 until edges.size - 1) {
        if (bin >= edges[b] && bin < edges[b + 1]) return b
    }
    return edges.size - 2
}

class TextCodecEncoder(
    private val config: CodecConfig = CodecConfig(),
) {
    /**
     * Encodes mono PCM in [-1,1]. Stereo: pass interleaved samples with
     * config.channels = 2; channels are coded independently.
     */
    fun encode(
        samples: DoubleArray,
        seed: Long = 1234L,
    ): EncodedSound {
        val channels = config.channels
        val perChannel = samples.size / channels
        val frames = ArrayList<CodecFrame>()
        val edges = bandEdges(config.frameSize, config.bandCount)
        for (ch in 0 until channels) {
            val mono = DoubleArray(perChannel) { i -> samples[i * channels + ch] }
            frames.addAll(encodeChannel(mono, ch, edges))
        }
        return EncodedSound(config, perChannel, frames, seed)
    }

    private fun encodeChannel(
        mono: DoubleArray,
        channel: Int,
        edges: IntArray,
    ): List<CodecFrame> {
        val n = config.frameSize
        val windowSize = config.windowSize
        // Pad with one hop of silence on both sides for TDAC edges.
        val padded = DoubleArray(mono.size + windowSize * 2)
        mono.copyInto(padded, windowSize)
        val frameCount = (padded.size - windowSize) / n + 1
        val out = ArrayList<CodecFrame>(frameCount)
        for (f in 0 until frameCount) {
            val frame = padded.copyOfRange(f * n, f * n + windowSize)
            val coeffs = Mdct.forward(frame)
            out.add(sparsify(f, channel, coeffs, edges))
        }
        return out
    }

    private fun sparsify(
        index: Int,
        channel: Int,
        coeffs: DoubleArray,
        edges: IntArray,
    ): CodecFrame {
        // Keep the largest-magnitude coefficients; quantize them.
        val ranked = coeffs.indices.sortedByDescending { abs(coeffs[it]) }
        val kept = ranked.take(config.keepPerFrame).toSet()
        val sparse = ArrayList<SparseCoeff>()
        val bandResidual = DoubleArray(config.bandCount)
        for (k in coeffs.indices) {
            if (k in kept) {
                val q = (coeffs[k] / config.quantStep).roundToInt()
                if (q != 0) sparse.add(SparseCoeff(k, q))
                val residual = coeffs[k] - q * config.quantStep
                bandResidual[bandOfBin(k, edges)] += residual * residual
            } else {
                bandResidual[bandOfBin(k, edges)] += coeffs[k] * coeffs[k]
            }
        }
        sparse.sortBy { it.bin }
        val bands =
            bandResidual
                .mapIndexed { band, energy ->
                    BandEnergy(band, sqrt(energy))
                }.filter { it.energy > 1e-6 }
        return CodecFrame(index, channel, sparse, bands)
    }

    /**
     * Rate/distortion sweep helper: encode at several keep-counts and
     * report (keep, approx kbit/s as text, SNR dB) for tuning.
     */
    fun sweep(
        samples: DoubleArray,
        keeps: List<Int>,
    ): List<Triple<Int, Double, Double>> {
        val decoder = TextCodecDecoder()
        return keeps.map { keep ->
            val cfg = config.copy(keepPerFrame = keep)
            val encoded = TextCodecEncoder(cfg).encode(samples)
            val text = TextCodecFormat.serialize(encoded)
            val decoded = decoder.decode(encoded)
            val snr = signalToNoiseDb(samples, decoded)
            val seconds = samples.size.toDouble() / config.sampleRate / config.channels
            val kbit = if (seconds > 0) text.length * 8.0 / seconds / 1000.0 else 0.0
            Triple(keep, kbit, snr)
        }
    }
}

class TextCodecDecoder {
    fun decode(encoded: EncodedSound): DoubleArray {
        val config = encoded.config
        val channels = config.channels
        val perChannel = encoded.totalSamplesPerChannel
        val out = DoubleArray(perChannel * channels)
        for (ch in 0 until channels) {
            val mono = decodeChannel(encoded, ch)
            for (i in 0 until min(perChannel, mono.size)) {
                out[i * channels + ch] = mono[i]
            }
        }
        return out
    }

    private fun decodeChannel(
        encoded: EncodedSound,
        channel: Int,
    ): DoubleArray {
        val config = encoded.config
        val n = config.frameSize
        val windowSize = config.windowSize
        val frames = encoded.frames.filter { it.channel == channel }.sortedBy { it.index }
        val paddedLength = encoded.totalSamplesPerChannel + windowSize * 2
        val buffer = DoubleArray(paddedLength + windowSize)
        val edges = bandEdges(n, config.bandCount)
        for (frame in frames) {
            val coeffs = DoubleArray(n)
            val keptBins = HashSet<Int>()
            for (c in frame.coeffs) {
                if (c.bin in 0 until n) {
                    coeffs[c.bin] = c.quantized * config.quantStep
                    keptBins.add(c.bin)
                }
            }
            if (config.noiseFill) {
                fillBandNoise(coeffs, keptBins, frame, edges, encoded.seed)
            }
            val samples = Mdct.inverse(coeffs)
            val offset = frame.index * n
            for (i in samples.indices) {
                val pos = offset + i
                if (pos in buffer.indices) buffer[pos] += samples[i]
            }
        }
        // Strip the padding hops added by the encoder.
        val start = windowSize
        val end = min(buffer.size, start + encoded.totalSamplesPerChannel)
        return buffer.copyOfRange(start, max(start, end))
    }

    /**
     * Refills discarded bins with seeded noise scaled so each band's total
     * energy matches the encoder's residual energy (percussion/fricatives
     * survive sparsification as shaped noise).
     */
    private fun fillBandNoise(
        coeffs: DoubleArray,
        keptBins: Set<Int>,
        frame: CodecFrame,
        edges: IntArray,
        seed: Long,
    ) {
        for (band in frame.bands) {
            val lo = edges.getOrElse(band.band) { 0 }
            val hi = edges.getOrElse(band.band + 1) { coeffs.size }
            val freeBins = (lo until hi).filter { it !in keptBins }
            if (freeBins.isEmpty() || band.energy <= 0.0) continue
            // Random unit-energy vector over free bins, then scale.
            val raw =
                DoubleArray(freeBins.size) { i ->
                    hashSigned(
                        seed,
                        frame.index.toLong() * 100003L + freeBins[i] * 131L +
                            frame.channel * 17L,
                    )
                }
            val norm = sqrt(raw.sumOf { it * it })
            if (norm < 1e-12) continue
            val scale = band.energy / norm
            freeBins.forEachIndexed { i, bin ->
                coeffs[bin] += raw[i] * scale
            }
        }
    }
}

fun signalToNoiseDb(
    reference: DoubleArray,
    decoded: DoubleArray,
): Double {
    val n = min(reference.size, decoded.size)
    if (n == 0) return 0.0
    var signal = 0.0
    var noise = 0.0
    for (i in 0 until n) {
        signal += reference[i] * reference[i]
        val d = reference[i] - decoded[i]
        noise += d * d
    }
    if (noise < 1e-15) return 120.0
    if (signal < 1e-15) return -120.0
    return 10.0 * log10(signal / noise)
}

fun peakAmplitude(samples: DoubleArray): Double = samples.maxOfOrNull { abs(it) } ?: 0.0

fun rmsAmplitude(samples: DoubleArray): Double {
    if (samples.isEmpty()) return 0.0
    return sqrt(samples.sumOf { it * it } / samples.size)
}

/**
 * XML-like text serialization. One <frame> per hop; coefficients as
 * <c k="bin" q="quantized"/>, band residuals as <band b="i" e="rms"/>.
 * Compact mode packs coefficients as "bin:q,bin:q" for smaller files.
 */
object TextCodecFormat {
    fun serialize(
        encoded: EncodedSound,
        compact: Boolean = false,
    ): String {
        val c = encoded.config
        val sb = StringBuilder()
        sb
            .append("<sound version=\"1\" sampleRate=\"")
            .append(c.sampleRate)
            .append("\" frameSize=\"")
            .append(c.frameSize)
            .append("\" keep=\"")
            .append(c.keepPerFrame)
            .append("\" quant=\"")
            .append(c.quantStep)
            .append("\" bands=\"")
            .append(c.bandCount)
            .append("\" channels=\"")
            .append(c.channels)
            .append("\" samples=\"")
            .append(encoded.totalSamplesPerChannel)
            .append("\" seed=\"")
            .append(encoded.seed)
            .append("\">\n")
        val sorted = encoded.frames.sortedWith(compareBy({ it.channel }, { it.index }))
        for (frame in sorted) {
            sb
                .append("<frame i=\"")
                .append(frame.index)
                .append("\" ch=\"")
                .append(frame.channel)
                .append("\">")
            if (compact) {
                sb.append("<c>")
                sb.append(frame.coeffs.joinToString(",") { "${it.bin}:${it.quantized}" })
                sb.append("</c>")
                if (frame.bands.isNotEmpty()) {
                    sb.append("<b>")
                    sb.append(
                        frame.bands.joinToString(",") {
                            "${it.band}:${formatEnergy(it.energy)}"
                        },
                    )
                    sb.append("</b>")
                }
            } else {
                for (coeff in frame.coeffs) {
                    sb
                        .append("<cosine k=\"")
                        .append(coeff.bin)
                        .append("\" q=\"")
                        .append(coeff.quantized)
                        .append("\"/>")
                }
                for (band in frame.bands) {
                    sb
                        .append("<band b=\"")
                        .append(band.band)
                        .append("\" e=\"")
                        .append(formatEnergy(band.energy))
                        .append("\"/>")
                }
            }
            sb.append("</frame>\n")
        }
        sb.append("</sound>\n")
        return sb.toString()
    }

    private fun formatEnergy(e: Double): String {
        // 4 significant decimals, locale-independent.
        val scaled = (e * 10000.0).roundToInt()
        val intPart = scaled / 10000
        val frac = (scaled % 10000).toString().padStart(4, '0').trimEnd('0')
        return if (frac.isEmpty()) intPart.toString() else "$intPart.$frac"
    }

    fun parse(text: String): EncodedSound {
        fun attr(
            tag: String,
            name: String,
        ): String? {
            val regex = Regex("$name\\s*=\\s*\"([^\"]*)\"")
            return regex.find(tag)?.groupValues?.get(1)
        }
        val soundTag =
            Regex("<sound[^>]*>").find(text)?.value
                ?: throw IllegalArgumentException("missing <sound> header")
        val config =
            CodecConfig(
                sampleRate = attr(soundTag, "sampleRate")?.toIntOrNull() ?: 22050,
                frameSize = attr(soundTag, "frameSize")?.toIntOrNull() ?: 512,
                keepPerFrame = attr(soundTag, "keep")?.toIntOrNull() ?: 42,
                quantStep = attr(soundTag, "quant")?.toDoubleOrNull() ?: 0.012,
                bandCount = attr(soundTag, "bands")?.toIntOrNull() ?: 10,
                channels = attr(soundTag, "channels")?.toIntOrNull() ?: 1,
            )
        val samples = attr(soundTag, "samples")?.toIntOrNull() ?: 0
        val seed = attr(soundTag, "seed")?.toLongOrNull() ?: 1234L
        val frames = ArrayList<CodecFrame>()
        val frameRegex = Regex("<frame\\s+([^>]*)>(.*?)</frame>", RegexOption.DOT_MATCHES_ALL)
        for (match in frameRegex.findAll(text)) {
            val attrs = match.groupValues[1]
            val body = match.groupValues[2]
            val index = attr(attrs, "i")?.toIntOrNull() ?: frames.size
            val channel = attr(attrs, "ch")?.toIntOrNull() ?: 0
            val coeffs = ArrayList<SparseCoeff>()
            val bands = ArrayList<BandEnergy>()
            // Verbose tags.
            for (m in Regex("<cosine\\s+([^>]*)/>").findAll(body)) {
                val k = attr(m.groupValues[1], "k")?.toIntOrNull()
                val q = attr(m.groupValues[1], "q")?.toIntOrNull()
                if (k != null && q != null) coeffs.add(SparseCoeff(k, q))
            }
            for (m in Regex("<band\\s+([^>]*)/>").findAll(body)) {
                val b = attr(m.groupValues[1], "b")?.toIntOrNull()
                val e = attr(m.groupValues[1], "e")?.toDoubleOrNull()
                if (b != null && e != null) bands.add(BandEnergy(b, e))
            }
            // Compact packed form.
            Regex("<c>([^<]*)</c>").find(body)?.groupValues?.get(1)?.let { packed ->
                if (packed.isNotBlank()) {
                    for (pair in packed.split(',')) {
                        val parts = pair.split(':')
                        if (parts.size == 2) {
                            val k = parts[0].trim().toIntOrNull()
                            val q = parts[1].trim().toIntOrNull()
                            if (k != null && q != null) coeffs.add(SparseCoeff(k, q))
                        }
                    }
                }
            }
            Regex("<b>([^<]*)</b>").find(body)?.groupValues?.get(1)?.let { packed ->
                if (packed.isNotBlank()) {
                    for (pair in packed.split(',')) {
                        val parts = pair.split(':')
                        if (parts.size == 2) {
                            val b = parts[0].trim().toIntOrNull()
                            val e = parts[1].trim().toDoubleOrNull()
                            if (b != null && e != null) bands.add(BandEnergy(b, e))
                        }
                    }
                }
            }
            frames.add(CodecFrame(index, channel, coeffs, bands))
        }
        return EncodedSound(config, samples, frames, seed)
    }

    /** Estimated text bitrate for a serialized sound. */
    fun bitrateKbps(
        text: String,
        durationSeconds: Double,
    ): Double = if (durationSeconds <= 0.0) 0.0 else text.length * 8.0 / durationSeconds / 1000.0
}

/** Streaming encoder: push PCM chunks, pull frames as hops complete. */
class StreamingTextEncoder(
    private val config: CodecConfig = CodecConfig(),
) {
    private val buffer = ArrayList<Double>()
    private var nextFrameIndex = 0
    private var totalSamples = 0
    private val edges = bandEdges(config.frameSize, config.bandCount)
    private val encoder = TextCodecEncoder(config)

    init {
        // Leading padding hop, mirroring the batch encoder.
        repeat(config.windowSize) { buffer.add(0.0) }
    }

    fun push(samples: DoubleArray): List<CodecFrame> {
        for (s in samples) buffer.add(s)
        totalSamples += samples.size
        return drain(final = false)
    }

    fun finish(): Pair<List<CodecFrame>, Int> {
        repeat(config.windowSize) { buffer.add(0.0) }
        val frames = drain(final = true)
        return frames to totalSamples
    }

    private fun drain(final: Boolean): List<CodecFrame> {
        val out = ArrayList<CodecFrame>()
        while (buffer.size >= config.windowSize) {
            if (!final && buffer.size < config.windowSize + config.hop) break
            val frameSamples = DoubleArray(config.windowSize) { buffer[it] }
            val coeffs = Mdct.forward(frameSamples)
            // Reuse batch sparsification through a one-frame encode trick is
            // wasteful; duplicate the small ranking step here via reflection
            // free path: construct frame directly.
            out.add(sparsifyStreaming(nextFrameIndex, coeffs))
            nextFrameIndex++
            repeat(config.hop) { if (buffer.isNotEmpty()) buffer.removeAt(0) }
        }
        return out
    }

    private fun sparsifyStreaming(
        index: Int,
        coeffs: DoubleArray,
    ): CodecFrame {
        val ranked = coeffs.indices.sortedByDescending { abs(coeffs[it]) }
        val kept = ranked.take(config.keepPerFrame).toSet()
        val sparse = ArrayList<SparseCoeff>()
        val bandResidual = DoubleArray(config.bandCount)
        for (k in coeffs.indices) {
            if (k in kept) {
                val q = (coeffs[k] / config.quantStep).roundToInt()
                if (q != 0) sparse.add(SparseCoeff(k, q))
                val residual = coeffs[k] - q * config.quantStep
                bandResidual[bandOfBin(k, edges)] += residual * residual
            } else {
                bandResidual[bandOfBin(k, edges)] += coeffs[k] * coeffs[k]
            }
        }
        sparse.sortBy { it.bin }
        val bands =
            bandResidual
                .mapIndexed { band, energy ->
                    BandEnergy(band, sqrt(energy))
                }.filter { it.energy > 1e-6 }
        return CodecFrame(index, 0, sparse, bands)
    }
}

/** Radix-2 FFT for analysis (spectrum display, codec diagnostics). */
object Fft {
    data class Complex(
        val re: Double,
        val im: Double,
    ) {
        operator fun plus(o: Complex): Complex = Complex(re + o.re, im + o.im)

        operator fun minus(o: Complex): Complex = Complex(re - o.re, im - o.im)

        operator fun times(o: Complex): Complex = Complex(re * o.re - im * o.im, re * o.im + im * o.re)

        fun magnitude(): Double = sqrt(re * re + im * im)

        fun phase(): Double = kotlin.math.atan2(im, re)
    }

    fun forward(input: DoubleArray): Array<Complex> {
        val n = nextPowerOfTwo(input.size)
        val data =
            Array(n) { i ->
                Complex(if (i < input.size) input[i] else 0.0, 0.0)
            }
        fft(data, inverse = false)
        return data
    }

    fun inverse(input: Array<Complex>): DoubleArray {
        val data = input.copyOf()
        fft(data, inverse = true)
        return DoubleArray(data.size) { data[it].re / data.size }
    }

    fun magnitudes(
        input: DoubleArray,
        window: Boolean = true,
    ): DoubleArray {
        val windowed =
            if (window) {
                DoubleArray(input.size) { i ->
                    val w = 0.5 - 0.5 * cos(TAU * i / max(1, input.size - 1))
                    input[i] * w
                }
            } else {
                input
            }
        val spectrum = forward(windowed)
        val half = spectrum.size / 2
        return DoubleArray(half) { spectrum[it].magnitude() * 2.0 / input.size }
    }

    /** Peak frequency estimate with parabolic interpolation. */
    fun dominantFrequency(
        samples: DoubleArray,
        sampleRate: Int,
    ): Double {
        if (samples.size < 8) return 0.0
        val mags = magnitudes(samples)
        var peak = 1
        for (i in 2 until mags.size) {
            if (mags[i] > mags[peak]) peak = i
        }
        val alpha = mags.getOrElse(peak - 1) { 0.0 }
        val beta = mags[peak]
        val gamma = mags.getOrElse(peak + 1) { 0.0 }
        val denom = alpha - 2.0 * beta + gamma
        val shift = if (abs(denom) < 1e-15) 0.0 else 0.5 * (alpha - gamma) / denom
        val fftSize = nextPowerOfTwo(samples.size)
        return (peak + shift) * sampleRate / fftSize
    }

    fun nextPowerOfTwo(v: Int): Int {
        var n = 1
        while (n < v) n = n shl 1
        return n
    }

    private fun fft(
        data: Array<Complex>,
        inverse: Boolean,
    ) {
        val n = data.size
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
                val tmp = data[i]
                data[i] = data[j]
                data[j] = tmp
            }
        }
        var length = 2
        while (length <= n) {
            val angle = (if (inverse) 1.0 else -1.0) * TAU / length
            val wLen = Complex(cos(angle), sin(angle))
            for (i in 0 until n step length) {
                var w = Complex(1.0, 0.0)
                for (k in 0 until length / 2) {
                    val u = data[i + k]
                    val v = data[i + k + length / 2] * w
                    data[i + k] = u + v
                    data[i + k + length / 2] = u - v
                    w *= wLen
                }
            }
            length = length shl 1
        }
    }
}

/** Waveform/spectrum mini-visualization commands for codec previews. */
fun waveformFrame(
    samples: DoubleArray,
    box: Rect2,
    t: Double,
    color: Rgba = Rgba.fromHex("#4CC9F0"),
    playhead: Double = -1.0,
): MotionFrame {
    val b = FrameBuilder()
    b.line(
        Vec2(box.left, box.center.y),
        Vec2(box.right, box.center.y),
        Paint(Rgba(1.0, 1.0, 1.0, 0.22), 1.0, false),
    )
    if (samples.isEmpty()) return b.build(t, "waveform")
    val columns = max(8, box.width.toInt())
    val perColumn = max(1, samples.size / columns)
    for (col in 0 until columns) {
        val start = col * perColumn
        if (start >= samples.size) break
        var peak = 0.0
        var trough = 0.0
        for (i in start until min(samples.size, start + perColumn)) {
            peak = max(peak, samples[i])
            trough = min(trough, samples[i])
        }
        val x = box.left + col.toDouble() / columns * box.width
        val yTop = box.center.y - peak * box.height * 0.48
        val yBottom = box.center.y - trough * box.height * 0.48
        val played = playhead >= 0.0 && col.toDouble() / columns <= playhead
        b.line(
            Vec2(x, yTop),
            Vec2(x, max(yTop + 1.0, yBottom)),
            Paint(color.scaleAlpha(if (played) 1.0 else 0.55), 1.6, false),
        )
    }
    if (playhead in 0.0..1.0) {
        val x = box.left + playhead * box.width
        b.line(
            Vec2(x, box.top),
            Vec2(x, box.bottom),
            Paint(Rgba.fromHex("#FFC300"), 2.0, false),
        )
    }
    return b.build(t, "waveform")
}

fun spectrumFrame(
    samples: DoubleArray,
    box: Rect2,
    t: Double,
    sampleRate: Int = 22050,
    color: Rgba = Rgba.fromHex("#F72585"),
): MotionFrame {
    val b = FrameBuilder()
    if (samples.size < 16) return b.build(t, "spectrum")
    val mags = Fft.magnitudes(samples.copyOfRange(0, min(samples.size, 4096)))
    val bars = 42
    val barW = box.width / bars
    for (bar in 0 until bars) {
        // Log frequency mapping.
        val f0 = Math.pow(mags.size.toDouble(), bar.toDouble() / bars).toInt()
        val f1 = max(f0 + 1, Math.pow(mags.size.toDouble(), (bar + 1).toDouble() / bars).toInt())
        var peak = 0.0
        for (i in f0 until min(mags.size, f1)) peak = max(peak, mags[i])
        val db = 20.0 * log10(max(1e-9, peak))
        val height = clamp01((db + 72.0) / 72.0) * box.height
        val ramp = ColorRamp.heat()
        b.rect(
            Rect2(box.left + bar * barW + 1.0, box.bottom - height, barW - 2.0, height),
            Paint(ramp.colorAt(bar.toDouble() / bars)),
            cornerRadius = 2.0,
        )
    }
    return b.build(t, "spectrum")
}
