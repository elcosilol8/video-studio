package com.rotalex.videostudio.core.engine.libs

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Image adapter contract (#96).
 *
 * Chosen library: Coil 3 (io.coil-kt.coil3), Apache-2.0, KMP
 * (Android/JVM/iOS/macOS/JS/Wasm), for loading/caching in UI surfaces.
 * For the render factory itself, decoding must be deterministic and
 * frame-exact, so the engine owns header parsing, orientation,
 * resize planning and pixel math here, and treats any decoder
 * (Coil/Skia/platform) as a replaceable backend behind [ImageDecoder].
 * Glide/Picasso rejected: Android-only. See docs/numero-96.md.
 */

enum class ImageFormat(
    val mime: String,
    val extensions: List<String>,
) {
    PNG("image/png", listOf("png")),
    JPEG("image/jpeg", listOf("jpg", "jpeg")),
    GIF("image/gif", listOf("gif")),
    WEBP("image/webp", listOf("webp")),
    BMP("image/bmp", listOf("bmp")),
    AVIF("image/avif", listOf("avif")),
    HEIC("image/heic", listOf("heic", "heif")),
    SVG("image/svg+xml", listOf("svg")),
    UNKNOWN("application/octet-stream", emptyList()),
    ;

    companion object {
        fun fromExtension(name: String): ImageFormat {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { ext in it.extensions } ?: UNKNOWN
        }
    }
}

enum class ExifOrientation(
    val code: Int,
    val swapAxes: Boolean,
    val flipHorizontal: Boolean,
    val flipVertical: Boolean,
    val rotateDegrees: Int,
) {
    NORMAL(1, false, false, false, 0),
    FLIP_HORIZONTAL(2, false, true, false, 0),
    ROTATE_180(3, false, false, false, 180),
    FLIP_VERTICAL(4, false, false, true, 0),
    TRANSPOSE(5, true, true, false, 270),
    ROTATE_90(6, true, false, false, 90),
    TRANSVERSE(7, true, false, true, 90),
    ROTATE_270(8, true, false, false, 270),
    ;

    companion object {
        fun fromCode(code: Int): ExifOrientation = entries.firstOrNull { it.code == code } ?: NORMAL
    }
}

data class ImageInfo(
    val format: ImageFormat,
    val width: Int,
    val height: Int,
    val bitDepth: Int = 8,
    val channels: Int = 4,
    val hasAlpha: Boolean = true,
    val orientation: ExifOrientation = ExifOrientation.NORMAL,
    val frameCount: Int = 1,
    val colorSpace: String = "sRGB",
    val byteSize: Int = 0,
) {
    val displayWidth: Int get() = if (orientation.swapAxes) height else width
    val displayHeight: Int get() = if (orientation.swapAxes) width else height
    val aspectRatio: Double get() = if (displayHeight == 0) 0.0 else displayWidth.toDouble() / displayHeight
    val decodedBytes: Long get() = width.toLong() * height * channels * (bitDepth / 8).coerceAtLeast(1)
    val isAnimated: Boolean get() = frameCount > 1
    val megapixels: Double get() = width.toDouble() * height / 1_000_000.0
}

object ImageSniffer {
    fun sniff(bytes: ByteArray): LibResult<ImageInfo> = LibResult.catching { sniffOrThrow(bytes) }

    fun sniffOrThrow(bytes: ByteArray): ImageInfo {
        if (bytes.size < 12) libFail(LibError.ParseFailure("image too small: ${bytes.size} bytes", 0))
        return when {
            isPng(bytes) -> parsePng(bytes)
            isJpeg(bytes) -> parseJpeg(bytes)
            isGif(bytes) -> parseGif(bytes)
            isWebP(bytes) -> parseWebP(bytes)
            isBmp(bytes) -> parseBmp(bytes)
            isAvifOrHeic(bytes) -> parseIsobmff(bytes)
            isSvg(bytes) -> parseSvg(bytes)
            else -> libFail(LibError.Unsupported("unrecognized image signature", "image-format"))
        }
    }

    fun isPng(b: ByteArray): Boolean =
        b.size >= 8 &&
            b[0] == 0x89.toByte() &&
            b[1] == 0x50.toByte() &&
            b[2] == 0x4E.toByte() &&
            b[3] == 0x47.toByte() &&
            b[4] == 0x0D.toByte() &&
            b[5] == 0x0A.toByte() &&
            b[6] == 0x1A.toByte() &&
            b[7] == 0x0A.toByte()

    fun isJpeg(b: ByteArray): Boolean = b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()

    fun isGif(b: ByteArray): Boolean = b.size >= 6 && b.decodeToString(0, 6) in setOf("GIF87a", "GIF89a")

    fun isWebP(b: ByteArray): Boolean = b.size >= 12 && b.decodeToString(0, 4) == "RIFF" && b.decodeToString(8, 12) == "WEBP"

    fun isBmp(b: ByteArray): Boolean = b.size >= 2 && b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte()

    fun isAvifOrHeic(b: ByteArray): Boolean {
        if (b.size < 12 || b.decodeToString(4, 8) != "ftyp") return false
        val brand = b.decodeToString(8, 12)
        return brand in setOf("avif", "avis", "heic", "heix", "hevc", "mif1", "mif2", "msf1")
    }

    fun isSvg(b: ByteArray): Boolean {
        val head = b.decodeToString(0, min(b.size, 1024)).trimStart()
        return head.startsWith("<svg") || (head.startsWith("<?xml") && head.contains("<svg"))
    }

    private fun parsePng(bytes: ByteArray): ImageInfo {
        val reader = ByteReader(bytes, 8)
        var width = 0
        var height = 0
        var bitDepth = 8
        var colorType = 6
        var frameCount = 1
        var gamma: Double? = null
        while (!reader.exhausted && reader.remaining >= 8) {
            val length = reader.u32be().toInt()
            if (length < 0 || length > reader.remaining) {
                libFail(LibError.ParseFailure("PNG chunk length $length out of bounds", reader.pos))
            }
            val type = reader.ascii(4)
            val dataStart = reader.pos
            when (type) {
                "IHDR" -> {
                    width = reader.u32be().toInt()
                    height = reader.u32be().toInt()
                    bitDepth = reader.u8()
                    colorType = reader.u8()
                }
                "acTL" -> {
                    frameCount = reader.u32be().toInt()
                }
                "gAMA" -> gamma = reader.u32be() / 100000.0
                "IEND" -> break
            }
            reader.pos = dataStart + length
            val recordedCrc = reader.u32be()
            val computed = Deterministic.crc32(bytes, dataStart - 4, length + 4).toLong() and 0xFFFFFFFFL
            if (computed != recordedCrc) {
                libFail(LibError.ParseFailure("PNG $type CRC mismatch", dataStart))
            }
        }
        if (width <= 0 || height <= 0) libFail(LibError.ParseFailure("PNG missing IHDR dimensions", 8))
        val channels =
            when (colorType) {
                0 -> 1
                2 -> 3
                3 -> 1
                4 -> 2
                6 -> 4
                else -> libFail(LibError.Unsupported("PNG color type $colorType", "png"))
            }
        return ImageInfo(
            format = ImageFormat.PNG,
            width = width,
            height = height,
            bitDepth = bitDepth,
            channels = channels,
            hasAlpha = colorType == 4 || colorType == 6 || colorType == 3,
            frameCount = frameCount,
            colorSpace = if (gamma != null && abs(gamma - 0.45455) < 0.01) "sRGB" else "unknown",
            byteSize = bytes.size,
        )
    }

    private fun parseJpeg(bytes: ByteArray): ImageInfo {
        val reader = ByteReader(bytes, 2)
        var width = 0
        var height = 0
        var bitDepth = 8
        var components = 3
        var orientation = ExifOrientation.NORMAL
        while (!reader.exhausted) {
            // Find marker prefix, skipping fill bytes.
            var marker = reader.u8()
            if (marker != 0xFF) continue
            while (!reader.exhausted && reader.peekU8() == 0xFF) reader.u8()
            if (reader.exhausted) break
            marker = reader.u8()
            when (marker) {
                0xD8 -> Unit
                0xD9, 0xDA -> break // EOI / SOS: header data ends
                in 0xD0..0xD7, 0x01 -> Unit // standalone markers
                else -> {
                    val length = reader.u16be()
                    if (length < 2 || length - 2 > reader.remaining) {
                        libFail(LibError.ParseFailure("JPEG segment length $length out of bounds", reader.pos))
                    }
                    val segmentStart = reader.pos
                    when (marker) {
                        0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> {
                            bitDepth = reader.u8()
                            height = reader.u16be()
                            width = reader.u16be()
                            components = reader.u8()
                        }
                        0xE1 -> {
                            val segment = bytes.copyOfRange(segmentStart, segmentStart + length - 2)
                            if (segment.size > 6 && segment.decodeToString(0, 6) == "Exif\u0000\u0000") {
                                orientation = parseExifOrientation(segment.copyOfRange(6, segment.size))
                            }
                        }
                    }
                    reader.pos = segmentStart + length - 2
                }
            }
            if (width > 0 && height > 0 && orientation != ExifOrientation.NORMAL) break
        }
        if (width <= 0 || height <= 0) libFail(LibError.ParseFailure("JPEG missing SOF dimensions", 2))
        return ImageInfo(
            format = ImageFormat.JPEG,
            width = width,
            height = height,
            bitDepth = bitDepth,
            channels = components,
            hasAlpha = false,
            orientation = orientation,
            byteSize = bytes.size,
        )
    }

    /** Minimal TIFF/EXIF walk for the Orientation tag (0x0112). */
    fun parseExifOrientation(tiff: ByteArray): ExifOrientation {
        if (tiff.size < 8) return ExifOrientation.NORMAL
        val littleEndian =
            when (tiff.decodeToString(0, 2)) {
                "II" -> true
                "MM" -> false
                else -> return ExifOrientation.NORMAL
            }

        fun u16(offset: Int): Int {
            if (offset + 2 > tiff.size) return 0
            val a = tiff[offset].toInt() and 0xFF
            val b = tiff[offset + 1].toInt() and 0xFF
            return if (littleEndian) a or (b shl 8) else (a shl 8) or b
        }

        fun u32(offset: Int): Long {
            if (offset + 4 > tiff.size) return 0
            var value = 0L
            if (littleEndian) {
                for (i in 3 downTo 0) value = (value shl 8) or (tiff[offset + i].toLong() and 0xFF)
            } else {
                for (i in 0 until 4) value = (value shl 8) or (tiff[offset + i].toLong() and 0xFF)
            }
            return value
        }
        if (u16(2) != 42) return ExifOrientation.NORMAL
        val ifdOffset = u32(4).toInt()
        if (ifdOffset + 2 > tiff.size) return ExifOrientation.NORMAL
        val entryCount = u16(ifdOffset)
        for (i in 0 until entryCount) {
            val entry = ifdOffset + 2 + i * 12
            if (entry + 12 > tiff.size) break
            if (u16(entry) == 0x0112) {
                return ExifOrientation.fromCode(u16(entry + 8))
            }
        }
        return ExifOrientation.NORMAL
    }

    private fun parseGif(bytes: ByteArray): ImageInfo {
        val reader = ByteReader(bytes, 6)
        val width = reader.u16le()
        val height = reader.u16le()
        val packed = reader.u8()
        val hasGlobalColorTable = packed and 0x80 != 0
        val colorTableSize = if (hasGlobalColorTable) 3 * (1 shl ((packed and 0x07) + 1)) else 0
        reader.skip(2) // background, aspect
        reader.skip(colorTableSize)
        var frames = 0
        var hasTransparency = false
        while (!reader.exhausted) {
            when (reader.u8()) {
                0x3B -> break // trailer
                0x21 -> { // extension
                    val label = reader.u8()
                    if (label == 0xF9) {
                        val blockSize = reader.u8()
                        val gcePacked = reader.peekU8()
                        if (gcePacked and 0x01 != 0) hasTransparency = true
                        reader.skip(blockSize)
                        reader.u8() // terminator
                    } else {
                        skipSubBlocks(reader)
                    }
                }
                0x2C -> { // image descriptor
                    frames++
                    reader.skip(8)
                    val imagePacked = reader.u8()
                    if (imagePacked and 0x80 != 0) {
                        reader.skip(3 * (1 shl ((imagePacked and 0x07) + 1)))
                    }
                    reader.u8() // LZW minimum code size
                    skipSubBlocks(reader)
                }
                else -> break
            }
        }
        return ImageInfo(
            format = ImageFormat.GIF,
            width = width,
            height = height,
            bitDepth = 8,
            channels = if (hasTransparency) 4 else 3,
            hasAlpha = hasTransparency,
            frameCount = max(1, frames),
            byteSize = bytes.size,
        )
    }

    private fun skipSubBlocks(reader: ByteReader) {
        while (!reader.exhausted) {
            val size = reader.u8()
            if (size == 0) return
            reader.skip(size)
        }
    }

    private fun parseWebP(bytes: ByteArray): ImageInfo {
        val reader = ByteReader(bytes, 12)
        var width = 0
        var height = 0
        var hasAlpha = false
        var frames = 1
        while (!reader.exhausted && reader.remaining >= 8) {
            val chunkType = reader.ascii(4)
            val chunkSize = reader.u32le().toInt()
            if (chunkSize < 0 || chunkSize > reader.remaining) break
            val dataStart = reader.pos
            when (chunkType) {
                "VP8X" -> {
                    val flags = reader.u8()
                    hasAlpha = flags and 0x10 != 0
                    val animated = flags and 0x02 != 0
                    if (animated) frames = 2 // exact count needs ANMF walk; declared as >1
                    reader.skip(3)
                    width = reader.u24le() + 1
                    height = reader.u24le() + 1
                }
                "VP8 " -> {
                    reader.skip(3) // frame tag
                    reader.skip(3) // start code
                    width = reader.u16le() and 0x3FFF
                    height = reader.u16le() and 0x3FFF
                }
                "VP8L" -> {
                    val signature = reader.u8()
                    if (signature != 0x2F) libFail(LibError.ParseFailure("bad VP8L signature", dataStart))
                    val bits = reader.u32le()
                    width = (bits and 0x3FFF).toInt() + 1
                    height = ((bits ushr 14) and 0x3FFF).toInt() + 1
                    hasAlpha = (bits ushr 28) and 1L != 0L
                }
                "ANMF" -> frames = max(frames, 2)
                "ALPH" -> hasAlpha = true
            }
            reader.pos = dataStart + chunkSize + (chunkSize % 2)
        }
        if (width <= 0 || height <= 0) libFail(LibError.ParseFailure("WebP missing dimensions", 12))
        return ImageInfo(
            format = ImageFormat.WEBP,
            width = width,
            height = height,
            channels = if (hasAlpha) 4 else 3,
            hasAlpha = hasAlpha,
            frameCount = frames,
            byteSize = bytes.size,
        )
    }

    private fun parseBmp(bytes: ByteArray): ImageInfo {
        val reader = ByteReader(bytes, 14)
        val headerSize = reader.u32le().toInt()
        val width: Int
        val height: Int
        val bitCount: Int
        if (headerSize == 12) {
            width = reader.u16le()
            height = reader.u16le()
            reader.u16le()
            bitCount = reader.u16le()
        } else {
            width = reader.i32le()
            height = abs(reader.i32le())
            reader.u16le()
            bitCount = reader.u16le()
        }
        return ImageInfo(
            format = ImageFormat.BMP,
            width = abs(width),
            height = height,
            bitDepth = if (bitCount >= 24) 8 else bitCount,
            channels =
                when (bitCount) {
                    32 -> 4
                    24 -> 3
                    else -> 1
                },
            hasAlpha = bitCount == 32,
            byteSize = bytes.size,
        )
    }

    private fun parseIsobmff(bytes: ByteArray): ImageInfo {
        val brand = bytes.decodeToString(8, 12)
        val format = if (brand.startsWith("avif") || brand == "avis") ImageFormat.AVIF else ImageFormat.HEIC
        // Walk boxes looking for ispe (image spatial extents) inside meta/iprp/ipco.
        var width = 0
        var height = 0

        fun walk(
            start: Int,
            end: Int,
            depth: Int,
        ) {
            if (depth > 6) return
            var pos = start
            while (pos + 8 <= end && pos + 8 <= bytes.size) {
                val reader = ByteReader(bytes, pos)
                var size = reader.u32be()
                val type = reader.ascii(4)
                var headerSize = 8
                if (size == 1L) {
                    size = reader.u64be()
                    headerSize = 16
                } else if (size == 0L) {
                    size = (end - pos).toLong()
                }
                if (size < headerSize || pos + size > bytes.size) return
                val contentStart = pos + headerSize
                val contentEnd = (pos + size).toInt()
                when (type) {
                    "ispe" -> {
                        val ispe = ByteReader(bytes, contentStart + 4) // version/flags
                        width = ispe.u32be().toInt()
                        height = ispe.u32be().toInt()
                    }
                    "meta" -> walk(contentStart + 4, contentEnd, depth + 1)
                    "iprp", "ipco", "moov", "trak", "mdia", "minf", "stbl" ->
                        walk(contentStart, contentEnd, depth + 1)
                }
                pos = contentEnd
            }
        }
        walk(0, bytes.size, 0)
        if (width <= 0 || height <= 0) {
            libFail(LibError.ParseFailure("ISOBMFF missing ispe dimensions", 0))
        }
        return ImageInfo(format = format, width = width, height = height, byteSize = bytes.size)
    }

    private fun parseSvg(bytes: ByteArray): ImageInfo {
        val text = bytes.decodeToString(0, min(bytes.size, 8192))
        val svgTag =
            Regex("""<svg[^>]*>""").find(text)?.value
                ?: libFail(LibError.ParseFailure("SVG missing <svg> tag", 0))

        fun attr(name: String): String? = Regex("""$name\s*=\s*"([^"]*)"""").find(svgTag)?.groupValues?.get(1)
        val viewBox = attr("viewBox")?.split(Regex("[\\s,]+"))?.mapNotNull { it.toDoubleOrNull() }
        val width =
            attr("width")?.filter { it.isDigit() || it == '.' }?.toDoubleOrNull()
                ?: viewBox?.getOrNull(2) ?: 300.0
        val height =
            attr("height")?.filter { it.isDigit() || it == '.' }?.toDoubleOrNull()
                ?: viewBox?.getOrNull(3) ?: 150.0
        return ImageInfo(
            format = ImageFormat.SVG,
            width = width.roundToInt().coerceAtLeast(1),
            height = height.roundToInt().coerceAtLeast(1),
            channels = 4,
            hasAlpha = true,
            byteSize = bytes.size,
        )
    }
}

// ---------------------------------------------------------------------------
// Resize planning / decode requests
// ---------------------------------------------------------------------------

enum class ResizeMode { FIT, FILL_CROP, STRETCH, FIT_WIDTH, FIT_HEIGHT }

data class ResizePlan(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    val scaledWidth: Int,
    val scaledHeight: Int,
    val cropX: Int,
    val cropY: Int,
    val sampleSize: Int,
    val mode: ResizeMode,
) {
    val scale: Double get() = if (sourceWidth == 0) 0.0 else scaledWidth.toDouble() / sourceWidth
    val decodedBytes: Long get() = scaledWidth.toLong() * scaledHeight * 4
    val outputBytes: Long get() = targetWidth.toLong() * targetHeight * 4
}

object ImagePlanner {
    /**
     * Plans decode + scale + crop. sampleSize is the power-of-two
     * subsample a decoder (BitmapFactory/Skia) can apply before the
     * exact scale, which is where the memory saving lives.
     */
    fun plan(
        info: ImageInfo,
        targetWidth: Int,
        targetHeight: Int,
        mode: ResizeMode = ResizeMode.FILL_CROP,
        allowUpscale: Boolean = false,
    ): ResizePlan {
        require(targetWidth > 0 && targetHeight > 0)
        val sourceWidth = info.displayWidth
        val sourceHeight = info.displayHeight
        val scaleX = targetWidth.toDouble() / sourceWidth
        val scaleY = targetHeight.toDouble() / sourceHeight
        var scale =
            when (mode) {
                ResizeMode.FIT -> min(scaleX, scaleY)
                ResizeMode.FILL_CROP -> max(scaleX, scaleY)
                ResizeMode.STRETCH -> 1.0
                ResizeMode.FIT_WIDTH -> scaleX
                ResizeMode.FIT_HEIGHT -> scaleY
            }
        if (!allowUpscale) scale = min(scale, 1.0)
        val scaledWidth: Int
        val scaledHeight: Int
        val outWidth: Int
        val outHeight: Int
        if (mode == ResizeMode.STRETCH) {
            scaledWidth = targetWidth
            scaledHeight = targetHeight
            outWidth = targetWidth
            outHeight = targetHeight
        } else {
            scaledWidth = max(1, (sourceWidth * scale).roundToInt())
            scaledHeight = max(1, (sourceHeight * scale).roundToInt())
            if (mode == ResizeMode.FILL_CROP) {
                outWidth = targetWidth
                outHeight = targetHeight
            } else {
                outWidth = scaledWidth
                outHeight = scaledHeight
            }
        }
        val cropX = max(0, (scaledWidth - outWidth) / 2)
        val cropY = max(0, (scaledHeight - outHeight) / 2)
        var sampleSize = 1
        while (sourceWidth / (sampleSize * 2) >= scaledWidth && sourceHeight / (sampleSize * 2) >= scaledHeight) {
            sampleSize *= 2
        }
        return ResizePlan(
            sourceWidth,
            sourceHeight,
            outWidth,
            outHeight,
            scaledWidth,
            scaledHeight,
            cropX,
            cropY,
            sampleSize,
            mode,
        )
    }

    /** Cache key: content + geometry + orientation + format version. */
    fun cacheKey(
        contentHash: String,
        plan: ResizePlan,
        orientation: ExifOrientation,
    ): String =
        Deterministic.sha256Hex(
            "img|$contentHash|${plan.targetWidth}x${plan.targetHeight}|${plan.mode}|${orientation.code}|v1",
        )

    fun contentHash(bytes: ByteArray): String = Deterministic.sha256Hex(bytes)

    /** Rejects decompression bombs before any decoder runs. */
    fun validate(
        info: ImageInfo,
        maxPixels: Long = 100_000_000,
        maxDimension: Int = 16_384,
    ): List<String> {
        val problems = mutableListOf<String>()
        if (info.width > maxDimension || info.height > maxDimension) {
            problems += "dimension ${info.width}x${info.height} exceeds $maxDimension"
        }
        val pixels = info.width.toLong() * info.height
        if (pixels > maxPixels) problems += "$pixels pixels exceeds limit $maxPixels"
        if (info.byteSize > 0 && pixels > 25_000_000) {
            // Ratio alone is weak evidence (a solid-color PNG compresses
            // past 1000:1 legitimately); only flag it at bomb scale.
            val ratio = pixels.toDouble() / info.byteSize
            if (ratio > 1000) problems += "suspicious compression ratio ${ratio.toInt()}:1"
        }
        return problems
    }
}

// ---------------------------------------------------------------------------
// Pixel buffer + deterministic image ops (fake decoder output)
// ---------------------------------------------------------------------------

/** RGBA8888 pixel buffer, row-major, straight alpha. */
class PixelBuffer(
    val width: Int,
    val height: Int,
    val pixels: IntArray = IntArray(width * height),
) {
    init {
        require(width > 0 && height > 0)
        require(pixels.size == width * height)
    }

    operator fun get(
        x: Int,
        y: Int,
    ): Int = pixels[y * width + x]

    operator fun set(
        x: Int,
        y: Int,
        argb: Int,
    ) {
        pixels[y * width + x] = argb
    }

    fun fill(argb: Int): PixelBuffer = apply { pixels.fill(argb) }

    fun checksum(): String {
        val writer = ByteWriter(pixels.size * 4 + 8)
        writer.u32le(width.toLong())
        writer.u32le(height.toLong())
        for (pixel in pixels) writer.u32le(pixel.toLong() and 0xFFFFFFFFL)
        return Deterministic.sha256Hex(writer.toByteArray())
    }

    fun averageColor(): Rgba {
        var r = 0L
        var g = 0L
        var b = 0L
        var a = 0L
        for (pixel in pixels) {
            a += (pixel ushr 24) and 0xFF
            r += (pixel ushr 16) and 0xFF
            g += (pixel ushr 8) and 0xFF
            b += pixel and 0xFF
        }
        val n = pixels.size.toDouble()
        return Rgba(r / n / 255, g / n / 255, b / n / 255, a / n / 255)
    }

    companion object {
        fun argb(
            a: Int,
            r: Int,
            g: Int,
            b: Int,
        ): Int = ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

        fun checkerboard(
            width: Int,
            height: Int,
            cell: Int,
            colorA: Int,
            colorB: Int,
        ): PixelBuffer {
            val buffer = PixelBuffer(width, height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    buffer[x, y] = if ((x / cell + y / cell) % 2 == 0) colorA else colorB
                }
            }
            return buffer
        }

        fun gradient(
            width: Int,
            height: Int,
            from: Rgba,
            to: Rgba,
        ): PixelBuffer {
            val buffer = PixelBuffer(width, height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val t = if (width == 1) 0.0 else x.toDouble() / (width - 1)
                    buffer[x, y] = from.lerp(to, t).toArgbInt()
                }
            }
            return buffer
        }
    }
}

object ImageOps {
    fun resizeBilinear(
        source: PixelBuffer,
        targetWidth: Int,
        targetHeight: Int,
    ): PixelBuffer {
        require(targetWidth > 0 && targetHeight > 0)
        val out = PixelBuffer(targetWidth, targetHeight)
        val xRatio = source.width.toDouble() / targetWidth
        val yRatio = source.height.toDouble() / targetHeight
        for (y in 0 until targetHeight) {
            val sourceY = (y + 0.5) * yRatio - 0.5
            val y0 =
                kotlin.math
                    .floor(sourceY)
                    .toInt()
                    .coerceIn(0, source.height - 1)
            val y1 = min(y0 + 1, source.height - 1)
            val fy = Numeric.clamp01(sourceY - kotlin.math.floor(sourceY))
            for (x in 0 until targetWidth) {
                val sourceX = (x + 0.5) * xRatio - 0.5
                val x0 =
                    kotlin.math
                        .floor(sourceX)
                        .toInt()
                        .coerceIn(0, source.width - 1)
                val x1 = min(x0 + 1, source.width - 1)
                val fx = Numeric.clamp01(sourceX - kotlin.math.floor(sourceX))
                out[x, y] =
                    bilinear(
                        source[x0, y0],
                        source[x1, y0],
                        source[x0, y1],
                        source[x1, y1],
                        fx,
                        fy,
                    )
            }
        }
        return out
    }

    private fun bilinear(
        tl: Int,
        tr: Int,
        bl: Int,
        br: Int,
        fx: Double,
        fy: Double,
    ): Int {
        fun channel(shift: Int): Int {
            val top = Numeric.lerp(((tl ushr shift) and 0xFF).toDouble(), ((tr ushr shift) and 0xFF).toDouble(), fx)
            val bottom = Numeric.lerp(((bl ushr shift) and 0xFF).toDouble(), ((br ushr shift) and 0xFF).toDouble(), fx)
            return Numeric.lerp(top, bottom, fy).roundToInt().coerceIn(0, 255)
        }
        return PixelBuffer.argb(channel(24), channel(16), channel(8), channel(0))
    }

    fun crop(
        source: PixelBuffer,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ): PixelBuffer {
        require(x >= 0 && y >= 0 && x + width <= source.width && y + height <= source.height)
        val out = PixelBuffer(width, height)
        for (row in 0 until height) {
            source.pixels.copyInto(out.pixels, row * width, (y + row) * source.width + x, (y + row) * source.width + x + width)
        }
        return out
    }

    fun applyOrientation(
        source: PixelBuffer,
        orientation: ExifOrientation,
    ): PixelBuffer {
        if (orientation == ExifOrientation.NORMAL) return source
        val outWidth = if (orientation.swapAxes) source.height else source.width
        val outHeight = if (orientation.swapAxes) source.width else source.height
        val out = PixelBuffer(outWidth, outHeight)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                val (dx, dy) =
                    when (orientation) {
                        ExifOrientation.NORMAL -> x to y
                        ExifOrientation.FLIP_HORIZONTAL -> (source.width - 1 - x) to y
                        ExifOrientation.ROTATE_180 -> (source.width - 1 - x) to (source.height - 1 - y)
                        ExifOrientation.FLIP_VERTICAL -> x to (source.height - 1 - y)
                        ExifOrientation.TRANSPOSE -> y to x
                        ExifOrientation.ROTATE_90 -> (source.height - 1 - y) to x
                        ExifOrientation.TRANSVERSE -> (source.height - 1 - y) to (source.width - 1 - x)
                        ExifOrientation.ROTATE_270 -> y to (source.width - 1 - x)
                    }
                out[dx, dy] = source[x, y]
            }
        }
        return out
    }

    fun grayscale(source: PixelBuffer): PixelBuffer {
        val out = PixelBuffer(source.width, source.height)
        for (i in source.pixels.indices) {
            val pixel = source.pixels[i]
            val a = (pixel ushr 24) and 0xFF
            val r = (pixel ushr 16) and 0xFF
            val g = (pixel ushr 8) and 0xFF
            val b = pixel and 0xFF
            val gray = (0.299 * r + 0.587 * g + 0.114 * b).roundToInt().coerceIn(0, 255)
            out.pixels[i] = PixelBuffer.argb(a, gray, gray, gray)
        }
        return out
    }

    /** Box blur with edge clamping; radius in pixels. */
    fun boxBlur(
        source: PixelBuffer,
        radius: Int,
    ): PixelBuffer {
        require(radius >= 0)
        if (radius == 0) return PixelBuffer(source.width, source.height, source.pixels.copyOf())
        val horizontal = PixelBuffer(source.width, source.height)
        val out = PixelBuffer(source.width, source.height)

        fun blurPass(
            input: PixelBuffer,
            output: PixelBuffer,
            horizontalPass: Boolean,
        ) {
            val window = radius * 2 + 1
            for (y in 0 until input.height) {
                for (x in 0 until input.width) {
                    var a = 0
                    var r = 0
                    var g = 0
                    var b = 0
                    for (k in -radius..radius) {
                        val sx = if (horizontalPass) (x + k).coerceIn(0, input.width - 1) else x
                        val sy = if (horizontalPass) y else (y + k).coerceIn(0, input.height - 1)
                        val pixel = input[sx, sy]
                        a += (pixel ushr 24) and 0xFF
                        r += (pixel ushr 16) and 0xFF
                        g += (pixel ushr 8) and 0xFF
                        b += pixel and 0xFF
                    }
                    output[x, y] = PixelBuffer.argb(a / window, r / window, g / window, b / window)
                }
            }
        }
        blurPass(source, horizontal, true)
        blurPass(horizontal, out, false)
        return out
    }

    fun compositeOver(
        background: PixelBuffer,
        foreground: PixelBuffer,
        offsetX: Int,
        offsetY: Int,
        opacity: Double = 1.0,
    ): PixelBuffer {
        val out = PixelBuffer(background.width, background.height, background.pixels.copyOf())
        for (y in 0 until foreground.height) {
            val dy = y + offsetY
            if (dy !in 0 until out.height) continue
            for (x in 0 until foreground.width) {
                val dx = x + offsetX
                if (dx !in 0 until out.width) continue
                val fg = foreground[x, y]
                val bg = out[dx, dy]
                val fgAlpha = ((fg ushr 24) and 0xFF) / 255.0 * Numeric.clamp01(opacity)
                if (fgAlpha <= 0.0) continue

                fun blend(shift: Int): Int {
                    val f = (fg ushr shift) and 0xFF
                    val b = (bg ushr shift) and 0xFF
                    return (f * fgAlpha + b * (1 - fgAlpha)).roundToInt().coerceIn(0, 255)
                }
                val outAlpha = (fgAlpha + ((bg ushr 24) and 0xFF) / 255.0 * (1 - fgAlpha)) * 255
                out[dx, dy] = PixelBuffer.argb(outAlpha.roundToInt().coerceIn(0, 255), blend(16), blend(8), blend(0))
            }
        }
        return out
    }

    /** sRGB <-> linear conversions for correct blending/resizing. */
    fun srgbToLinear(value: Double): Double {
        val v = Numeric.clamp01(value)
        return if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
    }

    fun linearToSrgb(value: Double): Double {
        val v = Numeric.clamp01(value)
        return if (v <= 0.0031308) v * 12.92 else 1.055 * Math.pow(v, 1.0 / 2.4) - 0.055
    }

    fun luminance(argb: Int): Double {
        val r = srgbToLinear(((argb ushr 16) and 0xFF) / 255.0)
        val g = srgbToLinear(((argb ushr 8) and 0xFF) / 255.0)
        val b = srgbToLinear((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun contrastRatio(
        a: Int,
        b: Int,
    ): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val lighter = max(la, lb)
        val darker = min(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }
}

// ---------------------------------------------------------------------------
// Decoder contract + fake
// ---------------------------------------------------------------------------

data class ImageDecodeRequest(
    val bytes: ByteArray,
    val targetWidth: Int? = null,
    val targetHeight: Int? = null,
    val mode: ResizeMode = ResizeMode.FILL_CROP,
    val applyOrientation: Boolean = true,
) {
    override fun equals(other: Any?): Boolean =
        other is ImageDecodeRequest &&
            bytes.contentEquals(other.bytes) &&
            targetWidth == other.targetWidth &&
            targetHeight == other.targetHeight &&
            mode == other.mode

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + (targetWidth ?: 0)
}

data class DecodedImage(
    val info: ImageInfo,
    val pixels: PixelBuffer,
    val plan: ResizePlan?,
)

interface ImageDecoder : LibraryAdapter {
    fun probe(bytes: ByteArray): LibResult<ImageInfo>

    fun decode(request: ImageDecodeRequest): LibResult<DecodedImage>
}

/**
 * Deterministic fake: probes for real, then synthesizes pixels from
 * the content hash (checkerboard seeded by hash) at the planned size.
 * Pixel content is declared synthetic; geometry is real.
 */
class FakeImageDecoder : ImageDecoder {
    override val adapterId: String = "image-fake"
    private var closed = false

    override fun health(): AdapterHealth =
        AdapterHealth(
            adapterId,
            if (closed) AdapterState.CLOSED else AdapterState.DEGRADED,
            libraryCoordinate = null,
            detail = "deterministic fake decoder (synthetic pixels, real geometry); real backend: Coil 3 / Skia",
            capabilities = setOf("probe", "resize-plan", "orientation"),
        )

    override fun close() {
        closed = true
    }

    override fun probe(bytes: ByteArray): LibResult<ImageInfo> {
        if (closed) return LibResult.Err(LibError.NotAvailable("decoder closed"))
        return ImageSniffer.sniff(bytes)
    }

    override fun decode(request: ImageDecodeRequest): LibResult<DecodedImage> {
        if (closed) return LibResult.Err(LibError.NotAvailable("decoder closed"))
        return probe(request.bytes).flatMap { info ->
            val problems = ImagePlanner.validate(info)
            if (problems.isNotEmpty()) {
                return@flatMap LibResult.Err(
                    LibError.ResourceLimit("image", 0, 0).let {
                        LibError.InvalidInput(problems.joinToString("; "))
                    },
                )
            }
            val plan =
                if (request.targetWidth != null && request.targetHeight != null) {
                    ImagePlanner.plan(info, request.targetWidth, request.targetHeight, request.mode, allowUpscale = true)
                } else {
                    null
                }
            val width = plan?.scaledWidth ?: info.displayWidth
            val height = plan?.scaledHeight ?: info.displayHeight
            if (width.toLong() * height > 64_000_000) {
                return@flatMap LibResult.Err(
                    LibError.ResourceLimit("decoded pixels", 64_000_000, width.toLong() * height),
                )
            }
            val hash = Deterministic.sha256(request.bytes)
            val colorA = PixelBuffer.argb(255, hash[0].toInt() and 0xFF, hash[1].toInt() and 0xFF, hash[2].toInt() and 0xFF)
            val colorB = PixelBuffer.argb(255, hash[3].toInt() and 0xFF, hash[4].toInt() and 0xFF, hash[5].toInt() and 0xFF)
            var pixels = PixelBuffer.checkerboard(width, height, max(1, min(width, height) / 8), colorA, colorB)
            if (plan != null && (plan.cropX > 0 || plan.cropY > 0)) {
                pixels = ImageOps.crop(pixels, plan.cropX, plan.cropY, plan.targetWidth, plan.targetHeight)
            }
            LibResult.Ok(DecodedImage(info, pixels, plan))
        }
    }
}

/** LRU memory cache with byte budget, deterministic eviction order. */
class ImageMemoryCache(
    private val maxBytes: Long,
) {
    init {
        require(maxBytes > 0)
    }

    private val entries = LinkedHashMap<String, DecodedImage>(16, 0.75f, true)
    private var currentBytes: Long = 0
    var hits: Int = 0
        private set
    var misses: Int = 0
        private set
    var evictions: Int = 0
        private set

    private fun sizeOf(image: DecodedImage): Long = image.pixels.width.toLong() * image.pixels.height * 4

    fun get(key: String): DecodedImage? {
        val value = entries[key]
        if (value == null) misses++ else hits++
        return value
    }

    fun put(
        key: String,
        image: DecodedImage,
    ) {
        val size = sizeOf(image)
        if (size > maxBytes) return
        entries.remove(key)?.let { currentBytes -= sizeOf(it) }
        while (currentBytes + size > maxBytes && entries.isNotEmpty()) {
            val eldest = entries.entries.first()
            currentBytes -= sizeOf(eldest.value)
            entries.remove(eldest.key)
            evictions++
        }
        entries[key] = image
        currentBytes += size
    }

    fun clear() {
        entries.clear()
        currentBytes = 0
    }

    val size: Int get() = entries.size
    val bytesUsed: Long get() = currentBytes
    val hitRate: Double get() = if (hits + misses == 0) 0.0 else hits.toDouble() / (hits + misses)
}
