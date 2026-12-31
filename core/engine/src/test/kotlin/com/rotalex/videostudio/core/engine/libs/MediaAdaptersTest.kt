package com.rotalex.videostudio.core.engine.libs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/** Builds a minimal but valid sfnt font in-memory for parser tests. */
internal object TestFontBuilder {
    fun build(
        family: String = "Test Sans",
        weight: Int = 700,
        italic: Boolean = false,
        advances: Map<Int, Int> = mapOf(0x41 to 700, 0x42 to 650, 0x20 to 250, 0xE9 to 550),
    ): ByteArray {
        val unitsPerEm = 1000
        val numGlyphs = 8
        // cmap format 4 covering the given code points (BMP only).
        val sortedCodes = advances.keys.sorted()
        val cmap = buildCmap4(sortedCodes)
        val head =
            ByteWriter()
                .apply {
                    u32be(0x00010000)
                    u32be(0x00010000)
                    u32be(0)
                    u32be(0x5F0F3CF5)
                    u16be(0)
                    u16be(unitsPerEm)
                    repeat(16) { u8(0) } // created/modified
                    u16be(0)
                    u16be((-200).toShort().toInt())
                    u16be(1000)
                    u16be(900) // bbox
                    u16be((if (weight >= 700) 0x01 else 0) or (if (italic) 0x02 else 0))
                    u16be(8)
                    u16be(2)
                    u16be(0)
                    u16be(0)
                }.toByteArray()
        val maxp =
            ByteWriter()
                .apply {
                    u32be(0x00010000)
                    u16be(numGlyphs)
                    repeat(13) { u16be(0) }
                }.toByteArray()
        val hhea =
            ByteWriter()
                .apply {
                    u32be(0x00010000)
                    u16be(800)
                    u16be((-200).toShort().toInt())
                    u16be(100)
                    repeat(12) { u16be(0) }
                    u16be(numGlyphs)
                }.toByteArray()
        val hmtx =
            ByteWriter()
                .apply {
                    // glyph 0 (.notdef) then one glyph per code point, rest default
                    u16be(600)
                    u16be(0)
                    for (code in sortedCodes) {
                        u16be(advances.getValue(code))
                        u16be(10)
                    }
                    repeat(numGlyphs - 1 - sortedCodes.size) {
                        u16be(500)
                        u16be(0)
                    }
                }.toByteArray()
        val os2 =
            ByteWriter()
                .apply {
                    u16be(4) // version
                    u16be(500) // avg char width
                    u16be(weight)
                    u16be(5) // width class
                    repeat(28) { u16be(0) }
                    u16be(if (italic) 0x01 else 0x40) // fsSelection
                    repeat(5) { u16be(0) }
                    u16be(500) // xHeight
                    u16be(700) // capHeight
                }.toByteArray()
        val post =
            ByteWriter()
                .apply {
                    u32be(0x00030000)
                    u32be(if (italic) (-12 shl 16).toLong() and 0xFFFFFFFFL else 0)
                    u16be(0)
                    u16be(0)
                    u32be(0)
                    repeat(4) { u32be(0) }
                }.toByteArray()
        val name = buildNameTable(family, weight, italic)

        val tables =
            listOf(
                "OS/2" to os2,
                "cmap" to cmap,
                "head" to head,
                "hhea" to hhea,
                "hmtx" to hmtx,
                "maxp" to maxp,
                "name" to name,
                "post" to post,
            ).sortedBy { it.first }

        val headerSize = 12 + tables.size * 16
        var offset = headerSize
        val offsets =
            tables.map { (_, data) ->
                val current = offset
                offset += (data.size + 3) / 4 * 4
                current
            }
        val writer = ByteWriter(offset)
        writer.u32be(0x00010000)
        writer.u16be(tables.size)
        writer.u16be(0)
        writer.u16be(0)
        writer.u16be(0)
        tables.forEachIndexed { index, (tag, data) ->
            writer.ascii(tag)
            writer.u32be(SfntParser.tableChecksum(data, 0, data.size))
            writer.u32be(offsets[index].toLong())
            writer.u32be(data.size.toLong())
        }
        tables.forEach { (_, data) ->
            writer.bytes(data)
            repeat((4 - data.size % 4) % 4) { writer.u8(0) }
        }
        return writer.toByteArray()
    }

    private fun buildCmap4(codes: List<Int>): ByteArray {
        // One segment per code point + terminator segment.
        val segCount = codes.size + 1
        val writer = ByteWriter()
        writer.u16be(0) // version
        writer.u16be(1) // numTables
        writer.u16be(3) // platform
        writer.u16be(1) // encoding
        writer.u32be(12) // offset
        // format 4 subtable
        val length = 16 + segCount * 8
        writer.u16be(4)
        writer.u16be(length)
        writer.u16be(0) // language
        writer.u16be(segCount * 2)
        writer.u16be(0)
        writer.u16be(0)
        writer.u16be(0) // search params
        for (code in codes) writer.u16be(code)
        writer.u16be(0xFFFF)
        writer.u16be(0) // reservedPad
        for (code in codes) writer.u16be(code)
        writer.u16be(0xFFFF)
        // idDelta: glyph = code + delta; choose glyph ids 1..n
        codes.forEachIndexed { index, code -> writer.u16be((index + 1 - code) and 0xFFFF) }
        writer.u16be(1) // terminator delta
        repeat(segCount) { writer.u16be(0) } // idRangeOffsets
        return writer.toByteArray()
    }

    private fun buildNameTable(
        family: String,
        weight: Int,
        italic: Boolean,
    ): ByteArray {
        val style =
            when {
                weight >= 700 && italic -> "Bold Italic"
                weight >= 700 -> "Bold"
                italic -> "Italic"
                else -> "Regular"
            }
        val records =
            listOf(
                1 to family,
                2 to style,
                4 to "$family $style",
                6 to "${family.replace(" ", "")}-$style".replace(" ", ""),
            )
        val storage = ByteWriter()
        val offsets =
            records.map { (_, text) ->
                val current = storage.size
                for (c in text) storage.u16be(c.code)
                current to text.length * 2
            }
        val writer = ByteWriter()
        writer.u16be(0)
        writer.u16be(records.size)
        writer.u16be(6 + records.size * 12)
        records.forEachIndexed { index, (nameId, _) ->
            writer.u16be(3)
            writer.u16be(1)
            writer.u16be(0x409)
            writer.u16be(nameId)
            writer.u16be(offsets[index].second)
            writer.u16be(offsets[index].first)
        }
        writer.bytes(storage.toByteArray())
        return writer.toByteArray()
    }
}

class FontAdapterTest {
    @Test
    fun `parse synthetic sfnt`() {
        val bytes = TestFontBuilder.build()
        val face = (SfntParser.parse(bytes) as LibResult.Ok).value
        assertEquals("Test Sans", face.familyName)
        assertEquals("Bold", face.subfamilyName)
        assertEquals(1000, face.unitsPerEm)
        assertEquals(8, face.numGlyphs)
        assertEquals(800, face.ascender)
        assertEquals(-200, face.descender)
        assertEquals(700, face.weightClass)
        assertTrue(face.isBold)
        assertFalse(face.isItalic)
        assertEquals(700, face.capHeight)
        assertTrue(face.hasGlyph(0x41))
        assertTrue(face.hasGlyph(0xE9))
        assertFalse(face.hasGlyph(0x4E2D))
        assertEquals(0.7, face.advanceEm(0x41), 1e-9)
        assertTrue(SfntParser.verifyChecksums(bytes, face).isEmpty())
    }

    @Test
    fun `parse rejects garbage`() {
        assertTrue(SfntParser.parse(ByteArray(4)) is LibResult.Err)
        assertTrue(SfntParser.parse("not a font at all.....".encodeToByteArray()) is LibResult.Err)
    }

    @Test
    fun `registry matching and fallback`() {
        val bold = (SfntParser.parse(TestFontBuilder.build(weight = 700)) as LibResult.Ok).value
        val regular =
            (
                SfntParser.parse(
                    TestFontBuilder.build(weight = 400, advances = mapOf(0x41 to 600, 0x4E2D to 1000, 0x20 to 250)),
                ) as LibResult.Ok
            ).value
        val registry = FontRegistry().register(bold).register(regular)
        val match = registry.match(FontRequest(listOf("Test Sans"), weight = 700))!!
        assertEquals(700, match.face.weightClass)
        assertFalse(match.syntheticBold)
        val italicMatch = registry.match(FontRequest(listOf("Test Sans"), weight = 400, italic = true))!!
        assertTrue(italicMatch.syntheticItalic)
        val chain = registry.fallbackChain(FontRequest(listOf("Test Sans"), weight = 700), "A中")
        assertEquals(2, chain.size)
        assertTrue(registry.missingCodePoints(FontRequest(listOf("Test Sans")), "A中").isEmpty())
        assertEquals(listOf(0x1F600), registry.missingCodePoints(FontRequest(listOf("Test Sans")), "A😀"))
    }

    @Test
    fun `fake shaper measures with fallback and rtl`() {
        val face = (SfntParser.parse(TestFontBuilder.build()) as LibResult.Ok).value
        val shaper = FakeTextShaper()
        val run = (shaper.shape(ShapeRequest("AB A", listOf(face), sizePx = 100.0)) as LibResult.Ok).value
        // A .7 + B .65 + space .25 + A .7 = 2.3em
        assertEquals(2.3, run.widthEm, 1e-9)
        assertEquals(230.0, run.widthPx(100.0), 1e-9)
        assertEquals(0, run.missingGlyphs)
        val missing = (shaper.shape(ShapeRequest("A中", listOf(face))) as LibResult.Ok).value
        assertEquals(1, missing.missingGlyphs)
        assertEquals(UnicodeText.Script.LATIN, run.script)
    }

    @Test
    fun `unicode helpers`() {
        assertEquals(listOf(0x41, 0x1F600, 0xE9), UnicodeText.codePoints("A😀é"))
        assertEquals("A😀é", UnicodeText.fromCodePoints(listOf(0x41, 0x1F600, 0xE9)))
        assertEquals(UnicodeText.Script.ARABIC, UnicodeText.dominantScript("مرحبا"))
        assertEquals(UnicodeText.Script.HAN, UnicodeText.dominantScript("你好世界"))
        assertTrue(UnicodeText.isRtlScript(UnicodeText.Script.HEBREW))
        val clusters = UnicodeText.clusters("éa🇦🇷x")
        assertEquals(4, clusters.size)
        assertEquals("é", clusters[0])
    }

    @Test
    fun `text layout wrap ellipsize fit`() {
        val measure = { text: String -> text.length * 10.0 }
        val lines = TextLayout.wrap("hello world from video studio", 110.0, measure)
        assertTrue(lines.all { it.widthPx <= 110.0 })
        assertEquals("hello world", lines[0].text)
        val longWord = TextLayout.wrap("supercalifragilistic", 50.0, measure)
        assertTrue(longWord.size > 1)
        assertTrue(longWord.all { it.widthPx <= 50.0 })
        assertEquals("hello…", TextLayout.ellipsize("hello world", 60.0, measure))
        assertEquals("hi", TextLayout.ellipsize("hi", 60.0, measure))
        val size = TextLayout.fitSize("hello", 100.0, 10.0, 40.0) { text, sizePx -> text.length * sizePx * 0.5 }
        assertEquals(40.0, size, 0.1)
    }

    @Test
    fun `variation settings parse clamp normalize`() {
        val axis = VariableAxis("wght", 100.0, 400.0, 900.0, 256, false)
        assertEquals(900.0, axis.clamp(1200.0), 1e-9)
        assertEquals(0.0, axis.normalize(400.0), 1e-9)
        assertEquals(1.0, axis.normalize(900.0), 1e-9)
        assertEquals(-1.0, axis.normalize(100.0), 1e-9)
        val parsed = TextLayout.parseVariationSettings("\"wght\" 700, \"wdth\" 80.5")
        assertEquals(mapOf("wght" to 700.0, "wdth" to 80.5), parsed)
        assertEquals("\"wdth\" 80.5, \"wght\" 700", TextLayout.variationSettingsCss(parsed))
    }
}

class ImageAdapterTest {
    private fun pngBytes(
        width: Int,
        height: Int,
        colorType: Int = 6,
    ): ByteArray {
        val writer = ByteWriter()
        writer.bytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        fun chunk(
            type: String,
            data: ByteArray,
        ) {
            writer.u32be(data.size.toLong())
            val crcStart = writer.size
            writer.ascii(type)
            writer.bytes(data)
            val bytes = writer.toByteArray()
            val crc = Deterministic.crc32(bytes, crcStart, 4 + data.size)
            writer.u32be(crc.toLong() and 0xFFFFFFFFL)
        }
        val ihdr = ByteWriter()
        ihdr.u32be(width.toLong())
        ihdr.u32be(height.toLong())
        ihdr.u8(8)
        ihdr.u8(colorType)
        ihdr.u8(0)
        ihdr.u8(0)
        ihdr.u8(0)
        chunk("IHDR", ihdr.toByteArray())
        chunk("IEND", ByteArray(0))
        return writer.toByteArray()
    }

    @Test
    fun `sniff png jpeg gif webp bmp svg`() {
        val png = (ImageSniffer.sniff(pngBytes(1920, 1080)) as LibResult.Ok).value
        assertEquals(ImageFormat.PNG, png.format)
        assertEquals(1920, png.width)
        assertEquals(4, png.channels)
        assertTrue(png.hasAlpha)

        // Minimal JPEG: SOI + APP0 + SOF0
        val jpeg =
            ByteWriter()
                .apply {
                    u8(0xFF)
                    u8(0xD8)
                    u8(0xFF)
                    u8(0xE0)
                    u16be(16)
                    ascii("JFIF\u0000")
                    repeat(9) { u8(0) }
                    u8(0xFF)
                    u8(0xC0)
                    u16be(17)
                    u8(8)
                    u16be(480)
                    u16be(640)
                    u8(3)
                    repeat(9) { u8(0) }
                    u8(0xFF)
                    u8(0xD9)
                }.toByteArray()
        val jpegInfo = (ImageSniffer.sniff(jpeg) as LibResult.Ok).value
        assertEquals(ImageFormat.JPEG, jpegInfo.format)
        assertEquals(640, jpegInfo.width)
        assertEquals(480, jpegInfo.height)
        assertFalse(jpegInfo.hasAlpha)

        val gif =
            ByteWriter()
                .apply {
                    ascii("GIF89a")
                    u16le(100)
                    u16le(50)
                    u8(0)
                    u8(0)
                    u8(0)
                    u8(0x2C)
                    repeat(8) { u8(0) }
                    u8(0)
                    u8(2)
                    u8(2)
                    u8(0x44)
                    u8(0x01)
                    u8(0)
                    u8(0x3B)
                }.toByteArray()
        val gifInfo = (ImageSniffer.sniff(gif) as LibResult.Ok).value
        assertEquals(ImageFormat.GIF, gifInfo.format)
        assertEquals(1, gifInfo.frameCount)

        val webp =
            ByteWriter()
                .apply {
                    ascii("RIFF")
                    u32le(22)
                    ascii("WEBP")
                    ascii("VP8L")
                    u32le(5)
                    u8(0x2F)
                    val bits = (299L) or (199L shl 14) or (1L shl 28)
                    u32le(bits)
                    u8(0)
                }.toByteArray()
        val webpInfo = (ImageSniffer.sniff(webp) as LibResult.Ok).value
        assertEquals(ImageFormat.WEBP, webpInfo.format)
        assertEquals(300, webpInfo.width)
        assertEquals(200, webpInfo.height)
        assertTrue(webpInfo.hasAlpha)

        val svg =
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 800 600\"></svg>"
                .encodeToByteArray()
        val svgInfo = (ImageSniffer.sniff(svg) as LibResult.Ok).value
        assertEquals(ImageFormat.SVG, svgInfo.format)
        assertEquals(800, svgInfo.width)

        assertTrue(ImageSniffer.sniff("garbage data here".encodeToByteArray()) is LibResult.Err)
    }

    @Test
    fun `exif orientation parsing`() {
        // Little-endian TIFF with one IFD entry: Orientation = 6
        val tiff =
            ByteWriter()
                .apply {
                    ascii("II")
                    u16le(42)
                    u32le(8)
                    u16le(1)
                    u16le(0x0112)
                    u16le(3)
                    u32le(1)
                    u16le(6)
                    u16le(0)
                    u32le(0)
                }.toByteArray()
        assertEquals(ExifOrientation.ROTATE_90, ImageSniffer.parseExifOrientation(tiff))
        assertTrue(ExifOrientation.ROTATE_90.swapAxes)
        assertEquals(ExifOrientation.NORMAL, ImageSniffer.parseExifOrientation(ByteArray(4)))
    }

    @Test
    fun `resize planning modes and sample size`() {
        val info = ImageInfo(ImageFormat.JPEG, 4000, 3000, channels = 3, hasAlpha = false)
        val fill = ImagePlanner.plan(info, 1080, 1920, ResizeMode.FILL_CROP)
        assertEquals(1080, fill.targetWidth)
        assertEquals(1920, fill.targetHeight)
        assertTrue(fill.scaledWidth >= 1080 && fill.scaledHeight >= 1920)
        assertTrue(fill.cropX > 0)
        val fit = ImagePlanner.plan(info, 1080, 1920, ResizeMode.FIT)
        assertEquals(1080, fit.targetWidth)
        assertEquals(810, fit.targetHeight)
        val thumb = ImagePlanner.plan(info, 100, 100, ResizeMode.FIT)
        assertTrue(thumb.sampleSize >= 16, "sample ${thumb.sampleSize}")
        val noUpscale =
            ImagePlanner.plan(
                ImageInfo(ImageFormat.PNG, 100, 100),
                1000,
                1000,
                ResizeMode.FIT,
                allowUpscale = false,
            )
        assertEquals(100, noUpscale.targetWidth)
    }

    @Test
    fun `pixel ops resize crop orient blur composite`() {
        val gradient = PixelBuffer.gradient(4, 2, Rgba.BLACK, Rgba.WHITE)
        val resized = ImageOps.resizeBilinear(gradient, 8, 4)
        assertEquals(8, resized.width)
        assertTrue((resized[0, 0] and 0xFF) < (resized[7, 0] and 0xFF))

        val checker = PixelBuffer.checkerboard(4, 4, 2, PixelBuffer.argb(255, 255, 0, 0), PixelBuffer.argb(255, 0, 0, 255))
        val cropped = ImageOps.crop(checker, 0, 0, 2, 2)
        assertEquals(PixelBuffer.argb(255, 255, 0, 0), cropped[0, 0])

        val rotated =
            ImageOps.applyOrientation(
                PixelBuffer(2, 3).fill(PixelBuffer.argb(255, 1, 2, 3)),
                ExifOrientation.ROTATE_90,
            )
        assertEquals(3, rotated.width)
        assertEquals(2, rotated.height)

        val blurred = ImageOps.boxBlur(checker, 1)
        assertEquals(4, blurred.width)
        val gray = ImageOps.grayscale(checker)
        val pixel = gray[0, 0]
        assertEquals((pixel ushr 16) and 0xFF, (pixel ushr 8) and 0xFF)

        val bg = PixelBuffer(4, 4).fill(PixelBuffer.argb(255, 0, 0, 0))
        val fg = PixelBuffer(2, 2).fill(PixelBuffer.argb(128, 255, 255, 255))
        val composited = ImageOps.compositeOver(bg, fg, 1, 1)
        val center = composited[1, 1] and 0xFF
        assertTrue(center in 120..135, "blended $center")
        assertEquals(0, composited[0, 0] and 0xFF)
    }

    @Test
    fun `color science helpers`() {
        assertEquals(0.0, ImageOps.srgbToLinear(0.0), 1e-12)
        assertEquals(1.0, ImageOps.srgbToLinear(1.0), 1e-12)
        for (v in listOf(0.1, 0.25, 0.5, 0.75, 0.9)) {
            assertEquals(v, ImageOps.linearToSrgb(ImageOps.srgbToLinear(v)), 1e-9)
        }
        val ratio = ImageOps.contrastRatio(0xFF000000.toInt(), 0xFFFFFFFF.toInt())
        assertEquals(21.0, ratio, 0.1)
    }

    @Test
    fun `fake decoder and memory cache`() {
        val decoder = FakeImageDecoder()
        val bytes = pngBytes(400, 300)
        val decoded = decoder.decode(ImageDecodeRequest(bytes, 100, 100)) as LibResult.Ok
        assertEquals(100, decoded.value.pixels.width)
        assertEquals(100, decoded.value.pixels.height)
        val again = decoder.decode(ImageDecodeRequest(bytes, 100, 100)) as LibResult.Ok
        assertEquals(decoded.value.pixels.checksum(), again.value.pixels.checksum())

        val cache = ImageMemoryCache(maxBytes = 100 * 100 * 4 * 2)
        cache.put("a", decoded.value)
        cache.put("b", decoded.value)
        assertEquals(2, cache.size)
        cache.put("c", decoded.value)
        assertEquals(2, cache.size)
        assertEquals(1, cache.evictions)
        assertTrue(cache.get("c") != null)
        assertTrue(cache.get("a") == null)
        assertTrue(cache.hitRate > 0.0)
    }

    @Test
    fun `decompression bomb validation`() {
        val huge = ImageInfo(ImageFormat.PNG, 20000, 20000, byteSize = 10_000)
        assertTrue(ImagePlanner.validate(huge).isNotEmpty())
        val normal = ImageInfo(ImageFormat.PNG, 1920, 1080, byteSize = 2_000_000)
        assertTrue(ImagePlanner.validate(normal).isEmpty())
    }
}

class AudioAdapterTest {
    @Test
    fun `wav encode decode round trip`() {
        val pcm = PcmBuffer.sine(44_100, 2, 0.5, 440.0, 0.5)
        val bytes = WavCodec.encode(pcm, bitsPerSample = 16)
        val info = (AudioSniffer.sniff(bytes) as LibResult.Ok).value
        assertEquals(AudioFormat.WAV, info.format)
        assertEquals(44_100, info.sampleRate)
        assertEquals(2, info.channels)
        assertEquals(0.5, info.durationSeconds, 0.01)
        val decoded = (WavCodec.decode(bytes) as LibResult.Ok).value
        assertEquals(pcm.frameCount, decoded.frameCount)
        var maxError = 0.0
        for (i in pcm.samples.indices) {
            maxError = maxOf(maxError, abs(pcm.samples[i] - decoded.samples[i]).toDouble())
        }
        assertTrue(maxError < 0.001, "quantization error $maxError")

        for (bits in listOf(8, 24, 32)) {
            val encoded = WavCodec.encode(pcm, bits)
            val roundTrip = (WavCodec.decode(encoded) as LibResult.Ok).value
            assertEquals(pcm.frameCount, roundTrip.frameCount)
        }
    }

    @Test
    fun `flac and mp3 and adts probing`() {
        // FLAC STREAMINFO: 44100 Hz, 2ch, 16bps, 44100 samples
        val flac =
            ByteWriter()
                .apply {
                    ascii("fLaC")
                    u8(0x80)
                    u8(0)
                    u8(0)
                    u8(34)
                    repeat(10) { u8(0) }
                    val packed = (44100L shl 44) or (1L shl 41) or (15L shl 36) or 44100L
                    u64be(packed)
                    repeat(16) { u8(0) }
                }.toByteArray()
        val flacInfo = (AudioSniffer.sniff(flac) as LibResult.Ok).value
        assertEquals(AudioFormat.FLAC, flacInfo.format)
        assertEquals(44_100, flacInfo.sampleRate)
        assertEquals(2, flacInfo.channels)
        assertEquals(16, flacInfo.bitDepth)
        assertEquals(1.0, flacInfo.durationSeconds, 1e-9)

        // MP3 frame header: MPEG1 Layer III 128kbps 44100 stereo
        val header = 0xFFFB9000L
        val frameLength = 1152 / 8 * 128_000 / 44_100
        val mp3 = ByteArray(frameLength * 10)
        for (frame in 0 until 10) {
            val offset = frame * frameLength
            mp3[offset] = (header ushr 24).toByte()
            mp3[offset + 1] = (header ushr 16).toByte()
            mp3[offset + 2] = (header ushr 8).toByte()
            mp3[offset + 3] = header.toByte()
        }
        val mp3Info = (AudioSniffer.sniff(mp3) as LibResult.Ok).value
        assertEquals(AudioFormat.MP3, mp3Info.format)
        assertEquals(44_100, mp3Info.sampleRate)
        assertEquals(128, mp3Info.bitrateKbps)
        assertEquals(10 * 1152.0 / 44_100, mp3Info.durationSeconds, 1e-6)
    }

    @Test
    fun `gain normalize mix pan`() {
        val quiet = PcmBuffer.sine(48_000, 2, 0.25, 440.0, 0.1)
        val normalized = AudioDsp.normalize(quiet, targetPeakDb = -1.0)
        assertEquals(AudioDsp.gainDbToLinear(-1.0), normalized.peak(), 0.01)
        val gained = AudioDsp.applyGain(quiet, 6.0)
        assertEquals(quiet.peak() * 2, gained.peak(), 0.01)

        val left =
            AudioDsp.mix(
                listOf(AudioDsp.MixTrack(PcmBuffer.sine(48_000, 1, 0.25, 440.0, 0.5), pan = -1.0)),
                sampleRate = 48_000,
                channels = 2,
            )
        assertTrue(left.channel(0).max() > 0.3f)
        assertTrue(left.channel(1).max() < 0.01f)
    }

    @Test
    fun `resample preserves duration and pitch content`() {
        val pcm = PcmBuffer.sine(44_100, 1, 1.0, 440.0, 0.5)
        val up = AudioDsp.resample(pcm, 48_000)
        assertEquals(48_000, up.frameCount)
        assertEquals(1.0, up.durationSeconds, 0.001)
        assertEquals(0.5, up.peak(), 0.02)
        val down = AudioDsp.resample(up, 22_050)
        assertEquals(22_050, down.frameCount)
        assertTrue(down.peak() in 0.4..0.55)
    }

    @Test
    fun `fades trim concat mono stereo`() {
        val pcm = PcmBuffer.sine(48_000, 2, 1.0, 440.0, 0.8)
        val faded = AudioDsp.applyFades(pcm, fadeInSeconds = 0.1, fadeOutSeconds = 0.1)
        assertTrue(abs(faded[0, 0]) < 0.01f)
        assertTrue(abs(faded[faded.frameCount - 1, 0]) < 0.05f)
        assertEquals(0.8, faded.peak(), 0.02)

        val trimmed = AudioDsp.trim(pcm, 0.25, 0.75)
        assertEquals(0.5, trimmed.durationSeconds, 0.001)
        val joined = AudioDsp.concat(listOf(trimmed, trimmed))
        assertEquals(1.0, joined.durationSeconds, 0.001)
        assertEquals(1, AudioDsp.toMono(pcm).channels)
        assertEquals(2, AudioDsp.toStereo(AudioDsp.toMono(pcm)).channels)
        assertEquals(
            0.5,
            AudioDsp.fadeGain(0.5, AudioDsp.FadeCurve.EQUAL_POWER).let {
                it * it
            },
            0.01,
        )
    }

    @Test
    fun `loudness and true peak estimates`() {
        val loud = PcmBuffer.sine(48_000, 2, 2.0, 1000.0, 0.9)
        val quiet = PcmBuffer.sine(48_000, 2, 2.0, 1000.0, 0.09)
        val loudLufs = AudioDsp.integratedLoudnessLufs(loud)
        val quietLufs = AudioDsp.integratedLoudnessLufs(quiet)
        assertTrue(loudLufs > quietLufs + 15, "$loudLufs vs $quietLufs")
        assertTrue(AudioDsp.truePeakDb(loud) in -2.0..0.5)
        val gain = AudioDsp.loudnessGainDb(quiet, targetLufs = -14.0, maxTruePeakDb = -1.0)
        assertTrue(gain > 0)
        val silence = PcmBuffer.silence(48_000, 2, 1.0)
        assertEquals(Double.NEGATIVE_INFINITY, AudioDsp.integratedLoudnessLufs(silence))
    }

    @Test
    fun `waveform peaks and silence detection`() {
        val tone = PcmBuffer.sine(48_000, 1, 0.5, 440.0, 0.5)
        val silence = PcmBuffer.silence(48_000, 1, 0.5)
        val joined = AudioDsp.concat(listOf(tone, silence, tone))
        val peaks = AudioDsp.waveformPeaks(joined, 30)
        assertEquals(30, peaks.size)
        assertTrue(peaks[0].first > 0.4)
        assertTrue(peaks[15].first < 0.01)
        val ranges = AudioDsp.silenceRanges(joined, minDurationSeconds = 0.2)
        assertEquals(1, ranges.size)
        assertEquals(0.5, ranges[0].first, 0.05)
        assertEquals(1.0, ranges[0].second, 0.05)
    }

    @Test
    fun `fake decoder wav real compressed synthetic`() {
        val decoder = FakeAudioDecoder()
        val wav = WavCodec.encode(PcmBuffer.sine(44_100, 2, 0.25, 440.0, 0.5))
        val decoded = decoder.decode(wav, targetSampleRate = 48_000) as LibResult.Ok
        assertEquals(48_000, decoded.value.sampleRate)
        assertEquals(0.25, decoded.value.durationSeconds, 0.01)
        assertTrue(decoder.probe("nope".encodeToByteArray()) is LibResult.Err)
    }
}
