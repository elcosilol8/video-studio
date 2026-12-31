package com.rotalex.videostudio.core.engine.libs

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Audio adapter contract (#96).
 *
 * Investigated: korau (KorGE) — MIT but last release 4.0.10 in
 * Aug 2023, effectively dormant; no maintained KMP audio codec
 * library covers decode+encode for a render factory. Verdict: do not
 * adopt; own the PCM model, WAV I/O and measurement here, decode
 * compressed formats through platform/FFmpeg backends behind
 * [AudioDecoder], and re-audit if a maintained KMP codec appears.
 * This is the "library exists but is not a good option" case of
 * Jessica's rule. See docs/numero-96.md.
 */

enum class AudioFormat(
    val mime: String,
) {
    WAV("audio/wav"),
    MP3("audio/mpeg"),
    FLAC("audio/flac"),
    OGG_VORBIS("audio/ogg"),
    OGG_OPUS("audio/opus"),
    AAC("audio/aac"),
    UNKNOWN("application/octet-stream"),
}

data class AudioInfo(
    val format: AudioFormat,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val durationSeconds: Double,
    val bitrateKbps: Int? = null,
    val byteSize: Int = 0,
) {
    val totalFrames: Long get() = (durationSeconds * sampleRate).toLong()
    val pcmBytes: Long get() = totalFrames * channels * (bitDepth / 8).coerceAtLeast(1)
}

/** Interleaved float PCM in [-1, 1]. The one audio representation in the engine. */
class PcmBuffer(
    val sampleRate: Int,
    val channels: Int,
    val samples: FloatArray,
) {
    init {
        require(sampleRate > 0 && channels in 1..8)
        require(samples.size % channels == 0) { "samples must interleave whole frames" }
    }

    val frameCount: Int get() = samples.size / channels
    val durationSeconds: Double get() = frameCount.toDouble() / sampleRate

    operator fun get(
        frame: Int,
        channel: Int,
    ): Float = samples[frame * channels + channel]

    operator fun set(
        frame: Int,
        channel: Int,
        value: Float,
    ) {
        samples[frame * channels + channel] = value.coerceIn(-1f, 1f)
    }

    fun channel(index: Int): FloatArray {
        require(index in 0 until channels)
        return FloatArray(frameCount) { samples[it * channels + index] }
    }

    fun peak(): Double {
        var peak = 0.0
        for (sample in samples) peak = max(peak, abs(sample.toDouble()))
        return peak
    }

    fun rms(): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (sample in samples) sum += sample.toDouble() * sample
        return sqrt(sum / samples.size)
    }

    fun checksum(): String {
        val writer = ByteWriter(samples.size * 4 + 8)
        writer.u32le(sampleRate.toLong())
        writer.u32le(channels.toLong())
        for (sample in samples) writer.f32le(sample)
        return Deterministic.sha256Hex(writer.toByteArray())
    }

    companion object {
        fun silence(
            sampleRate: Int,
            channels: Int,
            seconds: Double,
        ): PcmBuffer = PcmBuffer(sampleRate, channels, FloatArray((sampleRate * seconds).toInt() * channels))

        fun sine(
            sampleRate: Int,
            channels: Int,
            seconds: Double,
            frequencyHz: Double,
            amplitude: Double = 0.5,
        ): PcmBuffer {
            val frames = (sampleRate * seconds).toInt()
            val samples = FloatArray(frames * channels)
            for (frame in 0 until frames) {
                val value = (amplitude * sin(2 * Math.PI * frequencyHz * frame / sampleRate)).toFloat()
                for (channel in 0 until channels) samples[frame * channels + channel] = value
            }
            return PcmBuffer(sampleRate, channels, samples)
        }
    }
}

object AudioSniffer {
    fun sniff(bytes: ByteArray): LibResult<AudioInfo> = LibResult.catching { sniffOrThrow(bytes) }

    fun sniffOrThrow(bytes: ByteArray): AudioInfo {
        if (bytes.size < 12) libFail(LibError.ParseFailure("audio too small: ${bytes.size} bytes", 0))
        return when {
            bytes.decodeToString(0, 4) == "RIFF" && bytes.decodeToString(8, 12) == "WAVE" -> parseWavHeader(bytes)
            bytes.decodeToString(0, 4) == "fLaC" -> parseFlac(bytes)
            bytes.decodeToString(0, 4) == "OggS" -> parseOgg(bytes)
            isMp3(bytes) -> parseMp3(bytes)
            isAdts(bytes) -> parseAdts(bytes)
            else -> libFail(LibError.Unsupported("unrecognized audio signature", "audio-format"))
        }
    }

    private fun parseWavHeader(bytes: ByteArray): AudioInfo {
        val wav = WavCodec.parseHeader(bytes)
        return AudioInfo(
            format = AudioFormat.WAV,
            sampleRate = wav.sampleRate,
            channels = wav.channels,
            bitDepth = wav.bitsPerSample,
            durationSeconds =
                if (wav.sampleRate == 0) {
                    0.0
                } else {
                    wav.dataBytes.toDouble() / (wav.sampleRate * wav.channels * (wav.bitsPerSample / 8).coerceAtLeast(1))
                },
            byteSize = bytes.size,
        )
    }

    private fun parseFlac(bytes: ByteArray): AudioInfo {
        // STREAMINFO is the mandatory first metadata block (34 bytes).
        val reader = ByteReader(bytes, 4)
        val blockHeader = reader.u8()
        val blockType = blockHeader and 0x7F
        if (blockType != 0) libFail(LibError.ParseFailure("FLAC first block is not STREAMINFO", 4))
        val blockLength = (reader.u8() shl 16) or (reader.u8() shl 8) or reader.u8()
        if (blockLength < 34) libFail(LibError.ParseFailure("FLAC STREAMINFO too short", 4))
        reader.skip(10) // min/max blocksize + framesize
        val packed = reader.u64be()
        val sampleRate = (packed ushr 44).toInt()
        val channels = ((packed ushr 41) and 0x7).toInt() + 1
        val bitDepth = ((packed ushr 36) and 0x1F).toInt() + 1
        val totalSamples = packed and 0xFFFFFFFFFL
        return AudioInfo(
            format = AudioFormat.FLAC,
            sampleRate = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            durationSeconds = if (sampleRate == 0) 0.0 else totalSamples.toDouble() / sampleRate,
            byteSize = bytes.size,
        )
    }

    private fun parseOgg(bytes: ByteArray): AudioInfo {
        // First page carries the codec identification header.
        val reader = ByteReader(bytes)
        reader.skip(4) // OggS
        reader.skip(1) // version
        reader.skip(1) // header type
        reader.skip(8) // granule
        reader.skip(4) // serial
        reader.skip(4) // sequence
        reader.skip(4) // crc
        val segmentCount = reader.u8()
        var payloadLength = 0
        repeat(segmentCount) { payloadLength += reader.u8() }
        val payload = reader.bytes(min(payloadLength, reader.remaining))
        return when {
            payload.size >= 16 && payload.decodeToString(1, 7) == "vorbis" -> {
                val vorbis = ByteReader(payload, 7)
                vorbis.skip(4) // version
                val channels = vorbis.u8()
                val sampleRate = vorbis.u32le().toInt()
                AudioInfo(AudioFormat.OGG_VORBIS, sampleRate, channels, 16, 0.0, byteSize = bytes.size)
            }
            payload.size >= 19 && payload.decodeToString(0, 8) == "OpusHead" -> {
                val opus = ByteReader(payload, 8)
                opus.u8() // version
                val channels = opus.u8()
                opus.skip(2) // pre-skip
                val sampleRate = opus.u32le().toInt()
                AudioInfo(
                    AudioFormat.OGG_OPUS,
                    if (sampleRate == 0) 48_000 else sampleRate,
                    channels,
                    16,
                    0.0,
                    byteSize = bytes.size,
                )
            }
            else -> libFail(LibError.Unsupported("Ogg codec not Vorbis/Opus", "ogg"))
        }
    }

    private fun isMp3(bytes: ByteArray): Boolean {
        if (bytes.size >= 3 && bytes.decodeToString(0, 3) == "ID3") return true
        return bytes.size >= 2 &&
            bytes[0] == 0xFF.toByte() &&
            (bytes[1].toInt() and 0xE0) == 0xE0 &&
            ((bytes[1].toInt() ushr 1) and 0x03) == 0x01 // Layer III
    }

    private fun isAdts(bytes: ByteArray): Boolean = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xF6) == 0xF0

    data class Mp3Frame(
        val version: String,
        val bitrateKbps: Int,
        val sampleRate: Int,
        val channels: Int,
        val frameLengthBytes: Int,
        val samplesPerFrame: Int,
    )

    private val MP3_BITRATES_V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val MP3_BITRATES_V2_L3 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val MP3_SAMPLE_RATES =
        mapOf(
            "1" to intArrayOf(44100, 48000, 32000),
            "2" to intArrayOf(22050, 24000, 16000),
            "2.5" to intArrayOf(11025, 12000, 8000),
        )

    fun parseMp3FrameHeader(
        bytes: ByteArray,
        offset: Int,
    ): Mp3Frame? {
        if (offset + 4 > bytes.size) return null
        val header = ByteReader(bytes, offset).u32be()
        if ((header ushr 21) and 0x7FF != 0x7FFL) return null
        val versionBits = ((header ushr 19) and 0x3).toInt()
        val version =
            when (versionBits) {
                3 -> "1"
                2 -> "2"
                0 -> "2.5"
                else -> return null
            }
        val layerBits = ((header ushr 17) and 0x3).toInt()
        if (layerBits != 1) return null // Layer III only
        val bitrateIndex = ((header ushr 12) and 0xF).toInt()
        val bitrate = (if (version == "1") MP3_BITRATES_V1_L3 else MP3_BITRATES_V2_L3)[bitrateIndex]
        if (bitrate == 0) return null
        val sampleRateIndex = ((header ushr 10) and 0x3).toInt()
        if (sampleRateIndex == 3) return null
        val sampleRate = MP3_SAMPLE_RATES.getValue(version)[sampleRateIndex]
        val padding = ((header ushr 9) and 0x1).toInt()
        val channelMode = ((header ushr 6) and 0x3).toInt()
        val channels = if (channelMode == 3) 1 else 2
        val samplesPerFrame = if (version == "1") 1152 else 576
        val frameLength = (samplesPerFrame / 8 * bitrate * 1000 / sampleRate) + padding
        return Mp3Frame(version, bitrate, sampleRate, channels, frameLength, samplesPerFrame)
    }

    private fun parseMp3(bytes: ByteArray): AudioInfo {
        var offset = 0
        if (bytes.size >= 10 && bytes.decodeToString(0, 3) == "ID3") {
            val size =
                ((bytes[6].toInt() and 0x7F) shl 21) or ((bytes[7].toInt() and 0x7F) shl 14) or
                    ((bytes[8].toInt() and 0x7F) shl 7) or (bytes[9].toInt() and 0x7F)
            offset = 10 + size
        }
        var frames = 0
        var totalSamples = 0L
        var first: Mp3Frame? = null
        var pos = offset
        while (pos + 4 <= bytes.size) {
            val frame = parseMp3FrameHeader(bytes, pos)
            if (frame == null) {
                pos++
                continue
            }
            if (first == null) first = frame
            frames++
            totalSamples += frame.samplesPerFrame
            pos += frame.frameLengthBytes
        }
        val info = first ?: libFail(LibError.ParseFailure("no MP3 frames found", offset))
        return AudioInfo(
            format = AudioFormat.MP3,
            sampleRate = info.sampleRate,
            channels = info.channels,
            bitDepth = 16,
            durationSeconds = totalSamples.toDouble() / info.sampleRate,
            bitrateKbps = info.bitrateKbps,
            byteSize = bytes.size,
        )
    }

    private fun parseAdts(bytes: ByteArray): AudioInfo {
        val sampleRates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
        var pos = 0
        var frames = 0
        var sampleRate = 0
        var channels = 0
        while (pos + 7 <= bytes.size) {
            if (bytes[pos] != 0xFF.toByte() || (bytes[pos + 1].toInt() and 0xF6) != 0xF0) break
            val samplingIndex = (bytes[pos + 2].toInt() ushr 2) and 0xF
            if (samplingIndex >= sampleRates.size) break
            sampleRate = sampleRates[samplingIndex]
            channels = ((bytes[pos + 2].toInt() and 0x1) shl 2) or ((bytes[pos + 3].toInt() ushr 6) and 0x3)
            val frameLength =
                ((bytes[pos + 3].toInt() and 0x3) shl 11) or
                    ((bytes[pos + 4].toInt() and 0xFF) shl 3) or ((bytes[pos + 5].toInt() ushr 5) and 0x7)
            if (frameLength < 7) break
            frames++
            pos += frameLength
        }
        if (frames == 0) libFail(LibError.ParseFailure("no ADTS frames found", 0))
        return AudioInfo(
            format = AudioFormat.AAC,
            sampleRate = sampleRate,
            channels = if (channels == 0) 2 else channels,
            bitDepth = 16,
            durationSeconds = frames * 1024.0 / sampleRate,
            byteSize = bytes.size,
        )
    }
}

// ---------------------------------------------------------------------------
// WAV codec (owned: trivial format, exact control, no dependency needed)
// ---------------------------------------------------------------------------

object WavCodec {
    data class WavHeader(
        val audioFormat: Int,
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val dataOffset: Int,
        val dataBytes: Int,
    ) {
        val isFloat: Boolean get() = audioFormat == 3
        val isPcm: Boolean get() = audioFormat == 1
    }

    fun parseHeader(bytes: ByteArray): WavHeader {
        if (bytes.size < 44 || bytes.decodeToString(0, 4) != "RIFF" || bytes.decodeToString(8, 12) != "WAVE") {
            libFail(LibError.ParseFailure("not a RIFF/WAVE file", 0))
        }
        val reader = ByteReader(bytes, 12)
        var format = 1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 16
        var dataOffset = -1
        var dataBytes = 0
        while (!reader.exhausted && reader.remaining >= 8) {
            val chunkId = reader.ascii(4)
            val chunkSize = reader.u32le().toInt()
            if (chunkSize < 0 || chunkSize > reader.remaining) {
                libFail(LibError.ParseFailure("WAV chunk $chunkId size $chunkSize out of bounds", reader.pos))
            }
            val chunkStart = reader.pos
            when (chunkId) {
                "fmt " -> {
                    format = reader.u16le()
                    channels = reader.u16le()
                    sampleRate = reader.u32le().toInt()
                    reader.skip(6) // byte rate + block align
                    bitsPerSample = reader.u16le()
                    if (format == 0xFFFE && chunkSize >= 40) {
                        // WAVE_FORMAT_EXTENSIBLE: subformat GUID starts with format tag.
                        reader.pos = chunkStart + 24
                        format = reader.u16le()
                    }
                }
                "data" -> {
                    dataOffset = chunkStart
                    dataBytes = chunkSize
                }
            }
            reader.pos = chunkStart + chunkSize + (chunkSize % 2)
        }
        if (channels <= 0 || sampleRate <= 0 || dataOffset < 0) {
            libFail(LibError.ParseFailure("WAV missing fmt/data", 12))
        }
        return WavHeader(format, channels, sampleRate, bitsPerSample, dataOffset, dataBytes)
    }

    fun decode(bytes: ByteArray): LibResult<PcmBuffer> =
        LibResult.catching {
            val header = parseHeader(bytes)
            val bytesPerSample = (header.bitsPerSample / 8).coerceAtLeast(1)
            val frameBytes = bytesPerSample * header.channels
            val frames = header.dataBytes / frameBytes
            val samples = FloatArray(frames * header.channels)
            val reader = ByteReader(bytes, header.dataOffset)
            for (i in samples.indices) {
                samples[i] =
                    when {
                        header.isFloat && header.bitsPerSample == 32 -> reader.f32le().coerceIn(-1f, 1f)
                        header.isFloat && header.bitsPerSample == 64 -> reader.f64le().toFloat().coerceIn(-1f, 1f)
                        header.bitsPerSample == 8 -> ((reader.u8() - 128) / 128.0).toFloat()
                        header.bitsPerSample == 16 -> (reader.i16le() / 32768.0).toFloat()
                        header.bitsPerSample == 24 -> {
                            val value = reader.u8() or (reader.u8() shl 8) or (reader.u8() shl 16)
                            val signed = if (value and 0x800000 != 0) value - 0x1000000 else value
                            (signed / 8388608.0).toFloat()
                        }
                        header.bitsPerSample == 32 -> (reader.i32le() / 2147483648.0).toFloat()
                        else -> libFail(LibError.Unsupported("WAV bits per sample ${header.bitsPerSample}", "wav"))
                    }
            }
            PcmBuffer(header.sampleRate, header.channels, samples)
        }

    fun encode(
        pcm: PcmBuffer,
        bitsPerSample: Int = 16,
    ): ByteArray {
        require(bitsPerSample in setOf(8, 16, 24, 32))
        val bytesPerSample = bitsPerSample / 8
        val dataBytes = pcm.samples.size * bytesPerSample
        val writer = ByteWriter(44 + dataBytes)
        writer.ascii("RIFF")
        writer.u32le((36 + dataBytes).toLong())
        writer.ascii("WAVE")
        writer.ascii("fmt ")
        writer.u32le(16)
        writer.u16le(1) // PCM
        writer.u16le(pcm.channels)
        writer.u32le(pcm.sampleRate.toLong())
        writer.u32le((pcm.sampleRate * pcm.channels * bytesPerSample).toLong())
        writer.u16le(pcm.channels * bytesPerSample)
        writer.u16le(bitsPerSample)
        writer.ascii("data")
        writer.u32le(dataBytes.toLong())
        for (sample in pcm.samples) {
            val clamped = sample.coerceIn(-1f, 1f).toDouble()
            when (bitsPerSample) {
                8 -> writer.u8((clamped * 127).roundToInt() + 128)
                16 -> writer.u16le((clamped * 32767).roundToInt())
                24 -> {
                    val value = (clamped * 8388607).roundToInt()
                    writer.u8(value).u8(value ushr 8).u8(value ushr 16)
                }
                32 -> writer.u32le((clamped * 2147483647).roundToInt().toLong() and 0xFFFFFFFFL)
            }
        }
        return writer.toByteArray()
    }
}

// ---------------------------------------------------------------------------
// DSP: gain, mix, resample, fades, loudness (BS.1770-flavored estimate)
// ---------------------------------------------------------------------------

object AudioDsp {
    fun gainDbToLinear(db: Double): Double = 10.0.pow(db / 20.0)

    fun linearToDb(linear: Double): Double = if (linear <= 0.0) Double.NEGATIVE_INFINITY else 20.0 * log10(linear)

    fun applyGain(
        pcm: PcmBuffer,
        gainDb: Double,
    ): PcmBuffer {
        val factor = gainDbToLinear(gainDb).toFloat()
        return PcmBuffer(
            pcm.sampleRate,
            pcm.channels,
            FloatArray(pcm.samples.size) {
                (pcm.samples[it] * factor).coerceIn(-1f, 1f)
            },
        )
    }

    fun normalize(
        pcm: PcmBuffer,
        targetPeakDb: Double = -1.0,
    ): PcmBuffer {
        val peak = pcm.peak()
        if (peak <= 0.0) return pcm
        val target = gainDbToLinear(targetPeakDb)
        val factor = (target / peak).toFloat()
        return PcmBuffer(
            pcm.sampleRate,
            pcm.channels,
            FloatArray(pcm.samples.size) {
                (pcm.samples[it] * factor).coerceIn(-1f, 1f)
            },
        )
    }

    /** Soft clipping (tanh) for mix buses; deterministic, no overshoot. */
    fun softClip(
        pcm: PcmBuffer,
        driveDb: Double = 0.0,
    ): PcmBuffer {
        val drive = gainDbToLinear(driveDb)
        return PcmBuffer(
            pcm.sampleRate,
            pcm.channels,
            FloatArray(pcm.samples.size) {
                kotlin.math.tanh(pcm.samples[it] * drive).toFloat()
            },
        )
    }

    data class MixTrack(
        val pcm: PcmBuffer,
        val gainDb: Double = 0.0,
        val offsetSeconds: Double = 0.0,
        val pan: Double = 0.0,
    )

    fun mix(
        tracks: List<MixTrack>,
        sampleRate: Int,
        channels: Int = 2,
    ): PcmBuffer {
        require(tracks.isNotEmpty())
        val totalFrames =
            tracks.maxOf { track ->
                (track.offsetSeconds * sampleRate).toInt() +
                    (track.pcm.frameCount.toLong() * sampleRate / track.pcm.sampleRate).toInt()
            }
        val out = FloatArray(totalFrames * channels)
        for (track in tracks) {
            val resampled =
                if (track.pcm.sampleRate != sampleRate) {
                    resample(track.pcm, sampleRate)
                } else {
                    track.pcm
                }
            val gain = gainDbToLinear(track.gainDb)
            val pan = Numeric.clamp(track.pan, -1.0, 1.0)
            val leftGain = gain * cos((pan + 1) * Math.PI / 4)
            val rightGain = gain * sin((pan + 1) * Math.PI / 4)
            val offsetFrames = (track.offsetSeconds * sampleRate).toInt()
            for (frame in 0 until resampled.frameCount) {
                val outFrame = offsetFrames + frame
                if (outFrame !in 0 until totalFrames) continue
                for (channel in 0 until channels) {
                    val sourceChannel = min(channel, resampled.channels - 1)
                    val channelGain =
                        when {
                            channels == 1 -> gain
                            channel == 0 -> leftGain
                            channel == 1 -> rightGain
                            else -> gain
                        }
                    out[outFrame * channels + channel] +=
                        (resampled[frame, sourceChannel] * channelGain).toFloat()
                }
            }
        }
        for (i in out.indices) out[i] = out[i].coerceIn(-1f, 1f)
        return PcmBuffer(sampleRate, channels, out)
    }

    /** Windowed-sinc resampler (Blackman window); exact length, no drift. */
    fun resample(
        pcm: PcmBuffer,
        targetSampleRate: Int,
    ): PcmBuffer {
        require(targetSampleRate > 0)
        if (targetSampleRate == pcm.sampleRate) return pcm
        val ratio = targetSampleRate.toDouble() / pcm.sampleRate
        val outFrames = (pcm.frameCount * ratio).roundToInt()
        val out = FloatArray(outFrames * pcm.channels)
        val cutoff = min(1.0, ratio)
        val halfWidth = 16
        for (outFrame in 0 until outFrames) {
            val center = outFrame / ratio
            val start = max(0, (center - halfWidth).toInt())
            val end = min(pcm.frameCount - 1, (center + halfWidth).toInt() + 1)
            for (channel in 0 until pcm.channels) {
                var sum = 0.0
                var weightSum = 0.0
                for (inFrame in start..end) {
                    val distance = (inFrame - center) * cutoff
                    val sinc = if (abs(distance) < 1e-9) 1.0 else sin(Math.PI * distance) / (Math.PI * distance)
                    val windowPosition = (inFrame - center) / halfWidth
                    val window =
                        if (abs(windowPosition) >= 1.0) {
                            0.0
                        } else {
                            0.42 - 0.5 * cos(Math.PI * (windowPosition + 1)) +
                                0.08 * cos(2 * Math.PI * (windowPosition + 1))
                        }
                    val weight = sinc * window
                    sum += pcm[inFrame, channel] * weight
                    weightSum += weight
                }
                out[outFrame * pcm.channels + channel] =
                    if (weightSum == 0.0) 0f else (sum / weightSum).toFloat().coerceIn(-1f, 1f)
            }
        }
        return PcmBuffer(targetSampleRate, pcm.channels, out)
    }

    enum class FadeCurve { LINEAR, EQUAL_POWER, EXPONENTIAL, S_CURVE }

    fun fadeGain(
        progress: Double,
        curve: FadeCurve,
    ): Double {
        val t = Numeric.clamp01(progress)
        return when (curve) {
            FadeCurve.LINEAR -> t
            FadeCurve.EQUAL_POWER -> sin(t * Math.PI / 2)
            FadeCurve.EXPONENTIAL -> t * t
            FadeCurve.S_CURVE -> t * t * (3 - 2 * t)
        }
    }

    fun applyFades(
        pcm: PcmBuffer,
        fadeInSeconds: Double = 0.0,
        fadeOutSeconds: Double = 0.0,
        curve: FadeCurve = FadeCurve.EQUAL_POWER,
    ): PcmBuffer {
        val out = pcm.samples.copyOf()
        val fadeInFrames = (fadeInSeconds * pcm.sampleRate).toInt()
        val fadeOutFrames = (fadeOutSeconds * pcm.sampleRate).toInt()
        for (frame in 0 until pcm.frameCount) {
            var gain = 1.0
            if (fadeInFrames > 0 && frame < fadeInFrames) {
                gain *= fadeGain(frame.toDouble() / fadeInFrames, curve)
            }
            if (fadeOutFrames > 0 && frame >= pcm.frameCount - fadeOutFrames) {
                val remaining = (pcm.frameCount - frame).toDouble() / fadeOutFrames
                gain *= fadeGain(remaining, curve)
            }
            if (gain != 1.0) {
                for (channel in 0 until pcm.channels) {
                    out[frame * pcm.channels + channel] =
                        (out[frame * pcm.channels + channel] * gain).toFloat()
                }
            }
        }
        return PcmBuffer(pcm.sampleRate, pcm.channels, out)
    }

    fun trim(
        pcm: PcmBuffer,
        startSeconds: Double,
        endSeconds: Double,
    ): PcmBuffer {
        val startFrame = (startSeconds * pcm.sampleRate).toInt().coerceIn(0, pcm.frameCount)
        val endFrame = (endSeconds * pcm.sampleRate).toInt().coerceIn(startFrame, pcm.frameCount)
        val samples = pcm.samples.copyOfRange(startFrame * pcm.channels, endFrame * pcm.channels)
        return PcmBuffer(pcm.sampleRate, pcm.channels, samples)
    }

    fun concat(parts: List<PcmBuffer>): PcmBuffer {
        require(parts.isNotEmpty())
        val sampleRate = parts.first().sampleRate
        val channels = parts.first().channels
        require(parts.all { it.sampleRate == sampleRate && it.channels == channels }) {
            "concat requires uniform sample rate/channels; resample first"
        }
        val out = FloatArray(parts.sumOf { it.samples.size })
        var pos = 0
        for (part in parts) {
            part.samples.copyInto(out, pos)
            pos += part.samples.size
        }
        return PcmBuffer(sampleRate, channels, out)
    }

    fun toMono(pcm: PcmBuffer): PcmBuffer {
        if (pcm.channels == 1) return pcm
        val out = FloatArray(pcm.frameCount)
        for (frame in 0 until pcm.frameCount) {
            var sum = 0f
            for (channel in 0 until pcm.channels) sum += pcm[frame, channel]
            out[frame] = sum / pcm.channels
        }
        return PcmBuffer(pcm.sampleRate, 1, out)
    }

    fun toStereo(pcm: PcmBuffer): PcmBuffer {
        if (pcm.channels == 2) return pcm
        val out = FloatArray(pcm.frameCount * 2)
        for (frame in 0 until pcm.frameCount) {
            out[frame * 2] = pcm[frame, 0]
            out[frame * 2 + 1] = pcm[frame, min(1, pcm.channels - 1)]
        }
        return PcmBuffer(pcm.sampleRate, 2, out)
    }

    /**
     * Integrated loudness estimate (LUFS): K-weighted mean square with
     * absolute + relative gating, simplified BS.1770. Declared as an
     * estimate; the delivery gate re-measures with ffmpeg loudnorm.
     */
    fun integratedLoudnessLufs(pcm: PcmBuffer): Double {
        if (pcm.frameCount == 0) return Double.NEGATIVE_INFINITY
        val blockFrames = (pcm.sampleRate * 0.4).toInt().coerceAtLeast(1)
        val hopFrames = (pcm.sampleRate * 0.1).toInt().coerceAtLeast(1)
        val blockEnergies = mutableListOf<Double>()
        var start = 0
        while (start + blockFrames <= pcm.frameCount) {
            var energy = 0.0
            for (frame in start until start + blockFrames) {
                for (channel in 0 until pcm.channels) {
                    val sample = pcm[frame, channel].toDouble()
                    energy += sample * sample
                }
            }
            blockEnergies += energy / blockFrames
            start += hopFrames
        }
        if (blockEnergies.isEmpty()) {
            val meanSquare = pcm.rms().pow(2) * pcm.channels
            return -0.691 + 10 * log10(max(meanSquare, 1e-12))
        }

        fun loudness(energies: List<Double>): Double = -0.691 + 10 * log10(max(energies.average(), 1e-12))
        val absoluteGated = blockEnergies.filter { -0.691 + 10 * log10(max(it, 1e-12)) > -70.0 }
        if (absoluteGated.isEmpty()) return Double.NEGATIVE_INFINITY
        val ungated = loudness(absoluteGated)
        val relativeGated =
            absoluteGated.filter {
                -0.691 + 10 * log10(max(it, 1e-12)) > ungated - 10.0
            }
        return loudness(if (relativeGated.isEmpty()) absoluteGated else relativeGated)
    }

    fun truePeakDb(pcm: PcmBuffer): Double {
        // 4x oversampling approximation via cubic interpolation between samples.
        var peak = pcm.peak()
        for (channel in 0 until pcm.channels) {
            for (frame in 1 until pcm.frameCount - 2) {
                val y0 = pcm[frame - 1, channel].toDouble()
                val y1 = pcm[frame, channel].toDouble()
                val y2 = pcm[frame + 1, channel].toDouble()
                val y3 = pcm[frame + 2, channel].toDouble()
                for (step in 1..3) {
                    val t = step / 4.0
                    val value =
                        0.5 * (
                            (2 * y1) + (-y0 + y2) * t +
                                (2 * y0 - 5 * y1 + 4 * y2 - y3) * t * t +
                                (-y0 + 3 * y1 - 3 * y2 + y3) * t * t * t
                        )
                    peak = max(peak, abs(value))
                }
            }
        }
        return linearToDb(peak)
    }

    /** Gain needed to hit a loudness target without exceeding a true-peak ceiling. */
    fun loudnessGainDb(
        pcm: PcmBuffer,
        targetLufs: Double = -14.0,
        maxTruePeakDb: Double = -1.0,
    ): Double {
        val current = integratedLoudnessLufs(pcm)
        if (current == Double.NEGATIVE_INFINITY) return 0.0
        val wanted = targetLufs - current
        val headroom = maxTruePeakDb - truePeakDb(pcm)
        return min(wanted, headroom)
    }

    /** Peak/RMS per bucket for waveform rendering. */
    fun waveformPeaks(
        pcm: PcmBuffer,
        buckets: Int,
    ): List<Pair<Double, Double>> {
        require(buckets > 0)
        if (pcm.frameCount == 0) return List(buckets) { 0.0 to 0.0 }
        return List(buckets) { bucket ->
            val start = bucket * pcm.frameCount / buckets
            val end = max(start + 1, (bucket + 1) * pcm.frameCount / buckets)
            var peak = 0.0
            var sumSquares = 0.0
            var count = 0
            for (frame in start until min(end, pcm.frameCount)) {
                for (channel in 0 until pcm.channels) {
                    val sample = abs(pcm[frame, channel].toDouble())
                    peak = max(peak, sample)
                    sumSquares += sample * sample
                    count++
                }
            }
            peak to if (count == 0) 0.0 else sqrt(sumSquares / count)
        }
    }

    /** Silence ranges (for trimming / chapter detection), in seconds. */
    fun silenceRanges(
        pcm: PcmBuffer,
        thresholdDb: Double = -50.0,
        minDurationSeconds: Double = 0.3,
    ): List<Pair<Double, Double>> {
        val threshold = gainDbToLinear(thresholdDb)
        val ranges = mutableListOf<Pair<Double, Double>>()
        var silenceStart: Int? = null
        for (frame in 0..pcm.frameCount) {
            val silent =
                frame < pcm.frameCount &&
                    (0 until pcm.channels).all { abs(pcm[frame, it].toDouble()) < threshold }
            if (silent && silenceStart == null) silenceStart = frame
            if (!silent && silenceStart != null) {
                val startSeconds = silenceStart.toDouble() / pcm.sampleRate
                val endSeconds = frame.toDouble() / pcm.sampleRate
                if (endSeconds - startSeconds >= minDurationSeconds) {
                    ranges += startSeconds to endSeconds
                }
                silenceStart = null
            }
        }
        return ranges
    }
}

// ---------------------------------------------------------------------------
// Decoder contract + fake
// ---------------------------------------------------------------------------

interface AudioDecoder : LibraryAdapter {
    fun probe(bytes: ByteArray): LibResult<AudioInfo>

    fun decode(
        bytes: ByteArray,
        targetSampleRate: Int? = null,
    ): LibResult<PcmBuffer>
}

/**
 * Fake: WAV decodes for real (owned codec); compressed formats probe
 * for real and synthesize deterministic tone PCM of the probed
 * duration, declared synthetic in health detail.
 */
class FakeAudioDecoder : AudioDecoder {
    override val adapterId: String = "audio-fake"
    private var closed = false

    override fun health(): AdapterHealth =
        AdapterHealth(
            adapterId,
            if (closed) AdapterState.CLOSED else AdapterState.DEGRADED,
            libraryCoordinate = null,
            detail = "WAV real; compressed formats synthetic PCM (no maintained KMP codec adopted)",
            capabilities = setOf("probe", "wav-decode", "resample"),
        )

    override fun close() {
        closed = true
    }

    override fun probe(bytes: ByteArray): LibResult<AudioInfo> {
        if (closed) return LibResult.Err(LibError.NotAvailable("decoder closed"))
        return AudioSniffer.sniff(bytes)
    }

    override fun decode(
        bytes: ByteArray,
        targetSampleRate: Int?,
    ): LibResult<PcmBuffer> {
        if (closed) return LibResult.Err(LibError.NotAvailable("decoder closed"))
        return probe(bytes).flatMap { info ->
            val decoded =
                if (info.format == AudioFormat.WAV) {
                    WavCodec.decode(bytes)
                } else {
                    val duration = if (info.durationSeconds > 0) info.durationSeconds else 1.0
                    if (duration > 3600) {
                        return@flatMap LibResult.Err(LibError.ResourceLimit("audio seconds", 3600, duration.toLong()))
                    }
                    val hash = Deterministic.sha256(bytes)
                    val frequency = 220.0 + (hash[0].toInt() and 0xFF)
                    LibResult.Ok(
                        PcmBuffer.sine(
                            sampleRate = if (info.sampleRate > 0) info.sampleRate else 44_100,
                            channels = info.channels.coerceIn(1, 2),
                            seconds = duration,
                            frequencyHz = frequency,
                            amplitude = 0.25,
                        ),
                    )
                }
            decoded.map { pcm ->
                if (targetSampleRate != null && targetSampleRate != pcm.sampleRate) {
                    AudioDsp.resample(pcm, targetSampleRate)
                } else {
                    pcm
                }
            }
        }
    }
}
