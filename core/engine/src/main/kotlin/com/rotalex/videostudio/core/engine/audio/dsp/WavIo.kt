package com.rotalex.videostudio.core.engine.audio.dsp

import java.io.File
import kotlin.math.*

/** Idea 68 v2 — WAV IO: PCM 16/24/32 y float32, mono/estéreo, chunks RIFF reales. */

enum class WavFormat { PCM16, PCM24, PCM32, FLOAT32 }

data class WavData(
    val channels: List<DoubleArray>,
    val sr: Int,
    val format: WavFormat,
) {
    val frames: Int get() = channels.firstOrNull()?.size ?: 0
    val durationSeconds: Double get() = if (sr == 0) 0.0 else frames.toDouble() / sr
}

class WavException(
    msg: String,
) : Exception(msg)

private fun putU32LE(
    out: MutableList<Byte>,
    v: Long,
) {
    for (i in 0..3) out += ((v shr (8 * i)) and 0xFF).toByte()
}

private fun putU16LE(
    out: MutableList<Byte>,
    v: Int,
) {
    for (i in 0..1) out += ((v shr (8 * i)) and 0xFF).toByte()
}

private fun putTag(
    out: MutableList<Byte>,
    tag: String,
) {
    for (c in tag) out += c.code.toByte()
}

fun encodeWav(
    channels: List<DoubleArray>,
    sr: Int,
    format: WavFormat = WavFormat.PCM16,
): ByteArray {
    require(channels.isNotEmpty() && sr > 0)
    val frames = channels.minOf { it.size }
    val bytesPerSample =
        when (format) {
            WavFormat.PCM16 -> 2
            WavFormat.PCM24 -> 3
            WavFormat.PCM32, WavFormat.FLOAT32 -> 4
        }
    val blockAlign = channels.size * bytesPerSample
    val dataSize = frames * blockAlign
    val out = mutableListOf<Byte>()
    putTag(out, "RIFF")
    putU32LE(out, (36 + dataSize).toLong())
    putTag(out, "WAVE")
    putTag(out, "fmt ")
    putU32LE(out, 16)
    putU16LE(out, if (format == WavFormat.FLOAT32) 3 else 1)
    putU16LE(out, channels.size)
    putU32LE(out, sr.toLong())
    putU32LE(out, (sr * blockAlign).toLong())
    putU16LE(out, blockAlign)
    putU16LE(out, bytesPerSample * 8)
    putTag(out, "data")
    putU32LE(out, dataSize.toLong())
    for (i in 0 until frames) {
        for (ch in channels) {
            val x = ch[i].coerceIn(-1.0, 1.0)
            when (format) {
                WavFormat.PCM16 -> putU16LE(out, (x * 32767).roundToInt() and 0xFFFF)
                WavFormat.PCM24 -> {
                    val v = (x * 8388607).roundToInt()
                    for (k in 0..2) out += ((v shr (8 * k)) and 0xFF).toByte()
                }
                WavFormat.PCM32 -> putU32LE(out, (x * 2147483647.0).roundToLong() and 0xFFFFFFFFL)
                WavFormat.FLOAT32 -> putU32LE(out, x.toFloat().toBits().toLong() and 0xFFFFFFFFL)
            }
        }
    }
    return ByteArray(out.size) { out[it] }
}

fun decodeWav(bytes: ByteArray): WavData {
    if (bytes.size < 44) throw WavException("archivo demasiado corto: ${bytes.size} bytes")

    fun tag(off: Int) = String(bytes, off, 4, Charsets.US_ASCII)

    fun u32(off: Int): Long = (0..3).sumOf { (bytes[off + it].toLong() and 0xFF) shl (8 * it) }

    fun u16(off: Int): Int = (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)
    if (tag(0) != "RIFF" || tag(8) != "WAVE") throw WavException("no es RIFF/WAVE")
    var audioFormat = -1
    var numCh = 0
    var sr = 0
    var bits = 0
    var dataOff = -1
    var dataSize = 0L
    var off = 12
    while (off + 8 <= bytes.size) {
        val id = tag(off)
        val size = u32(off + 4)
        when (id) {
            "fmt " -> {
                audioFormat = u16(off + 8)
                numCh = u16(off + 10)
                sr = u32(off + 12).toInt()
                bits = u16(off + 22)
            }
            "data" -> {
                dataOff = off + 8
                dataSize = minOf(size, (bytes.size - dataOff).toLong())
            }
        }
        if (dataOff >= 0 && audioFormat >= 0) break
        off += 8 + size.toInt() + (size.toInt() % 2) // chunks alineados a par
    }
    if (audioFormat < 0) throw WavException("falta chunk fmt")
    if (dataOff < 0) throw WavException("falta chunk data")
    if (numCh <= 0 || sr <= 0) throw WavException("fmt inválido: canales=$numCh sr=$sr")
    val format =
        when {
            audioFormat == 3 && bits == 32 -> WavFormat.FLOAT32
            audioFormat == 1 && bits == 16 -> WavFormat.PCM16
            audioFormat == 1 && bits == 24 -> WavFormat.PCM24
            audioFormat == 1 && bits == 32 -> WavFormat.PCM32
            else -> throw WavException("formato no soportado: audioFormat=$audioFormat bits=$bits")
        }
    val bytesPerSample = bits / 8
    val frames = (dataSize / (numCh * bytesPerSample)).toInt()
    val channels = List(numCh) { DoubleArray(frames) }
    for (i in 0 until frames) {
        for (c in 0 until numCh) {
            val o = dataOff + (i * numCh + c) * bytesPerSample
            channels[c][i] =
                when (format) {
                    WavFormat.PCM16 -> {
                        var v = u16(o)
                        if (v >= 32768) v -= 65536
                        v / 32768.0
                    }
                    WavFormat.PCM24 -> {
                        var v =
                            (bytes[o].toInt() and 0xFF) or ((bytes[o + 1].toInt() and 0xFF) shl 8) or
                                ((bytes[o + 2].toInt() and 0xFF) shl 16)
                        if (v >= 8388608) v -= 16777216
                        v / 8388608.0
                    }
                    WavFormat.PCM32 -> {
                        val v = u32(o).toInt()
                        v / 2147483648.0
                    }
                    WavFormat.FLOAT32 -> Float.fromBits(u32(o).toInt()).toDouble()
                }
        }
    }
    return WavData(channels, sr, format)
}

fun writeWav(
    file: File,
    channels: List<DoubleArray>,
    sr: Int,
    format: WavFormat = WavFormat.PCM16,
) {
    file.parentFile?.mkdirs()
    file.writeBytes(encodeWav(channels, sr, format))
}

fun readWav(file: File): WavData = decodeWav(file.readBytes())
