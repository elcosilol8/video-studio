package com.rotalex.videostudio.core.engine.libs

import kotlin.math.max
import kotlin.math.min

/**
 * Font adapter contract (#96).
 *
 * Investigated: harfbuzz-kmp (Enaium, and MohamedRejeb's bindings) —
 * real HarfBuzz shaping for KMP, but very young (first seen Dec 2026,
 * single maintainer, Kotlin-version-locked klibs). Verdict: adopt
 * behind this interface as an optional shaping backend, do not make
 * the render path depend on it until it survives a few releases;
 * Skia/Skiko text (already in the Compose stack) remains the default
 * shaper on JVM/Android, and this package owns font parsing,
 * fallback chains and metrics so behavior is identical either way.
 * See docs/numero-96.md.
 *
 * Owned here: sfnt parsing (head/hhea/maxp/name/OS-2/cmap 4+12/hmtx/
 * fvar), coverage checks, fallback resolution, a deterministic fake
 * shaper (advances from hmtx, no ligatures — declared), and variable
 * font axis handling.
 */

// ---------------------------------------------------------------------------
// sfnt parsing
// ---------------------------------------------------------------------------

data class FontTableRecord(
    val tag: String,
    val offset: Int,
    val length: Int,
    val checksum: Long,
)

data class FontNameRecord(
    val platformId: Int,
    val encodingId: Int,
    val languageId: Int,
    val nameId: Int,
    val text: String,
)

data class VariableAxis(
    val tag: String,
    val minValue: Double,
    val defaultValue: Double,
    val maxValue: Double,
    val nameId: Int,
    val hidden: Boolean,
) {
    fun clamp(value: Double): Double = Numeric.clamp(value, minValue, maxValue)

    fun normalize(value: Double): Double {
        val v = clamp(value)
        return when {
            v < defaultValue -> if (defaultValue == minValue) 0.0 else -(defaultValue - v) / (defaultValue - minValue)
            v > defaultValue -> if (maxValue == defaultValue) 0.0 else (v - defaultValue) / (maxValue - defaultValue)
            else -> 0.0
        }
    }
}

data class FontFace(
    val familyName: String,
    val subfamilyName: String,
    val fullName: String,
    val postScriptName: String,
    val unitsPerEm: Int,
    val numGlyphs: Int,
    val ascender: Int,
    val descender: Int,
    val lineGap: Int,
    val capHeight: Int?,
    val xHeight: Int?,
    val weightClass: Int,
    val widthClass: Int,
    val italicAngle: Double,
    val isBold: Boolean,
    val isItalic: Boolean,
    val isMonospace: Boolean,
    val tables: List<FontTableRecord>,
    val axes: List<VariableAxis>,
    val cmap: Map<Int, Int>,
    val advances: List<Int>,
    val leftSideBearings: List<Int>,
    val flavor: String,
    val byteSize: Int,
) {
    val isVariable: Boolean get() = axes.isNotEmpty()
    val lineHeightUnits: Int get() = ascender - descender + lineGap

    fun glyphId(codePoint: Int): Int = cmap[codePoint] ?: 0

    fun hasGlyph(codePoint: Int): Boolean = cmap.containsKey(codePoint)

    fun coverage(codePoints: Collection<Int>): Double {
        if (codePoints.isEmpty()) return 1.0
        return codePoints.count { hasGlyph(it) }.toDouble() / codePoints.size
    }

    fun advanceUnits(glyphId: Int): Int = advances.getOrNull(glyphId) ?: advances.lastOrNull() ?: unitsPerEm / 2

    fun advanceEm(codePoint: Int): Double = advanceUnits(glyphId(codePoint)).toDouble() / unitsPerEm

    fun table(tag: String): FontTableRecord? = tables.firstOrNull { it.tag == tag }

    fun axis(tag: String): VariableAxis? = axes.firstOrNull { it.tag == tag }

    /** CSS-style weight matching distance (100..900). */
    fun weightDistance(requested: Int): Int = kotlin.math.abs(weightClass - requested)
}

object SfntParser {
    fun parse(bytes: ByteArray): LibResult<FontFace> = LibResult.catching { parseOrThrow(bytes) }

    fun parseOrThrow(
        bytes: ByteArray,
        faceIndex: Int = 0,
    ): FontFace {
        if (bytes.size < 12) libFail(LibError.ParseFailure("font too small: ${bytes.size} bytes", 0))
        val reader = ByteReader(bytes)
        val flavorTag = reader.ascii(4)
        var offset = 0
        val flavor: String
        when (flavorTag) {
            "ttcf" -> {
                // TrueType Collection: pick face by index.
                reader.skip(4) // version
                val count = reader.u32be().toInt()
                if (faceIndex !in 0 until count) {
                    libFail(LibError.InvalidInput("TTC face index $faceIndex out of $count"))
                }
                var faceOffset = 0
                repeat(count) { index ->
                    val value = reader.u32be().toInt()
                    if (index == faceIndex) faceOffset = value
                }
                offset = faceOffset
                flavor = "ttcf"
            }
            "OTTO" -> flavor = "cff"
            "true", "typ1" -> flavor = "truetype"
            else -> {
                // 0x00010000 is the common TrueType flavor.
                val firstFour = ByteReader(bytes).u32be()
                if (firstFour != 0x00010000L) {
                    libFail(LibError.Unsupported("font flavor '$flavorTag'", "sfnt"))
                }
                flavor = "truetype"
            }
        }

        val header = ByteReader(bytes, offset)
        header.skip(4) // flavor
        val numTables = header.u16be()
        header.skip(6) // searchRange, entrySelector, rangeShift
        val tables = mutableListOf<FontTableRecord>()
        repeat(numTables) {
            val tag = header.ascii(4)
            val checksum = header.u32be()
            val tableOffset = header.u32be().toInt()
            val length = header.u32be().toInt()
            if (tableOffset < 0 || length < 0 || tableOffset + length > bytes.size) {
                libFail(LibError.ParseFailure("table $tag out of bounds: $tableOffset+$length/${bytes.size}", tableOffset))
            }
            tables += FontTableRecord(tag, tableOffset, length, checksum)
        }

        fun tableReader(tag: String): ByteReader? = tables.firstOrNull { it.tag == tag }?.let { ByteReader(bytes, it.offset) }

        // head
        var unitsPerEm = 1000
        var macStyle = 0
        tableReader("head")?.let { head ->
            head.skip(18)
            unitsPerEm = head.u16be()
            head.skip(24) // created/modified + bounding box
            macStyle = head.u16be()
        }
        if (unitsPerEm <= 0) libFail(LibError.ParseFailure("unitsPerEm $unitsPerEm", 0))

        // maxp
        var numGlyphs = 0
        tableReader("maxp")?.let { maxp ->
            maxp.skip(4)
            numGlyphs = maxp.u16be()
        }

        // hhea
        var ascender = unitsPerEm
        var descender = 0
        var lineGap = 0
        var numberOfHMetrics = 0
        tableReader("hhea")?.let { hhea ->
            hhea.skip(4)
            ascender = hhea.i16be()
            descender = hhea.i16be()
            lineGap = hhea.i16be()
            hhea.skip(24)
            numberOfHMetrics = hhea.u16be()
        }

        // OS/2
        var weightClass = 400
        var widthClass = 5
        var capHeight: Int? = null
        var xHeight: Int? = null
        var fsSelection = 0
        tableReader("OS/2")?.let { os2 ->
            val version = os2.u16be()
            os2.skip(2) // xAvgCharWidth
            weightClass = os2.u16be()
            widthClass = os2.u16be()
            os2.skip(56)
            fsSelection = os2.u16be()
            if (version >= 2 && os2.remaining >= 12) {
                os2.skip(10)
                xHeight = os2.i16be()
                capHeight = os2.i16be()
            }
        }

        // post (italic angle, monospace)
        var italicAngle = 0.0
        var isMonospace = false
        tableReader("post")?.let { post ->
            post.skip(4)
            val fixed = post.u32be()
            italicAngle = (fixed.toInt() shr 16).toDouble() + (fixed and 0xFFFF).toDouble() / 65536.0
            post.skip(4)
            isMonospace = post.u32be() != 0L
        }

        val names = tableReader("name")?.let { parseNameTable(it, bytes) } ?: emptyList()

        fun name(id: Int): String =
            names
                .filter { it.nameId == id }
                .sortedWith(compareByDescending<FontNameRecord> { it.platformId == 3 }.thenByDescending { it.languageId == 0x409 })
                .firstOrNull()
                ?.text ?: ""

        val cmap = tableReader("cmap")?.let { parseCmap(it, bytes) } ?: emptyMap()
        val (advances, bearings) = parseHmtx(bytes, tables, numberOfHMetrics, numGlyphs)
        val axes = tableReader("fvar")?.let { parseFvar(it) } ?: emptyList()

        return FontFace(
            familyName = name(16).ifEmpty { name(1) },
            subfamilyName = name(17).ifEmpty { name(2) },
            fullName = name(4),
            postScriptName = name(6),
            unitsPerEm = unitsPerEm,
            numGlyphs = numGlyphs,
            ascender = ascender,
            descender = descender,
            lineGap = lineGap,
            capHeight = capHeight,
            xHeight = xHeight,
            weightClass = weightClass,
            widthClass = widthClass,
            italicAngle = italicAngle,
            isBold = macStyle and 0x01 != 0 || fsSelection and 0x20 != 0 || weightClass >= 700,
            isItalic = macStyle and 0x02 != 0 || fsSelection and 0x01 != 0 || italicAngle != 0.0,
            isMonospace = isMonospace,
            tables = tables,
            axes = axes,
            cmap = cmap,
            advances = advances,
            leftSideBearings = bearings,
            flavor = flavor,
            byteSize = bytes.size,
        )
    }

    private fun parseNameTable(
        reader: ByteReader,
        bytes: ByteArray,
    ): List<FontNameRecord> {
        val start = reader.pos
        reader.u16be() // format
        val count = reader.u16be()
        val storageOffset = reader.u16be()
        val records = mutableListOf<FontNameRecord>()
        repeat(count) {
            val platformId = reader.u16be()
            val encodingId = reader.u16be()
            val languageId = reader.u16be()
            val nameId = reader.u16be()
            val length = reader.u16be()
            val offset = reader.u16be()
            val textStart = start + storageOffset + offset
            if (textStart + length > bytes.size) return@repeat
            val raw = bytes.copyOfRange(textStart, textStart + length)
            val text =
                when (platformId) {
                    3, 0 -> decodeUtf16Be(raw)
                    1 -> raw.decodeToString()
                    else -> decodeUtf16Be(raw)
                }
            records += FontNameRecord(platformId, encodingId, languageId, nameId, text.trim('\u0000'))
        }
        return records
    }

    private fun decodeUtf16Be(raw: ByteArray): String {
        val chars = CharArray(raw.size / 2)
        for (i in chars.indices) {
            chars[i] = (((raw[i * 2].toInt() and 0xFF) shl 8) or (raw[i * 2 + 1].toInt() and 0xFF)).toChar()
        }
        return String(chars)
    }

    private fun parseCmap(
        reader: ByteReader,
        bytes: ByteArray,
    ): Map<Int, Int> {
        val cmapStart = reader.pos
        reader.u16be() // version
        val numTables = reader.u16be()

        data class Subtable(
            val platformId: Int,
            val encodingId: Int,
            val offset: Int,
        )
        val subtables = mutableListOf<Subtable>()
        repeat(numTables) {
            val platformId = reader.u16be()
            val encodingId = reader.u16be()
            val offset = reader.u32be().toInt()
            subtables += Subtable(platformId, encodingId, offset)
        }
        // Prefer full Unicode (3,10) / (0,4|6), then BMP (3,1) / (0,3).
        val ranked =
            subtables.sortedByDescending { sub ->
                when {
                    sub.platformId == 3 && sub.encodingId == 10 -> 100
                    sub.platformId == 0 && sub.encodingId >= 4 -> 90
                    sub.platformId == 3 && sub.encodingId == 1 -> 80
                    sub.platformId == 0 -> 70
                    else -> 0
                }
            }
        for (sub in ranked) {
            val absolute = cmapStart + sub.offset
            if (absolute + 2 > bytes.size) continue
            val format = ByteReader(bytes, absolute).u16be()
            val parsed =
                when (format) {
                    4 -> parseCmapFormat4(ByteReader(bytes, absolute))
                    12 -> parseCmapFormat12(ByteReader(bytes, absolute))
                    6 -> parseCmapFormat6(ByteReader(bytes, absolute))
                    else -> null
                }
            if (parsed != null && parsed.isNotEmpty()) return parsed
        }
        return emptyMap()
    }

    private fun parseCmapFormat4(reader: ByteReader): Map<Int, Int> {
        reader.u16be() // format
        val length = reader.u16be()
        reader.u16be() // language
        val segCountX2 = reader.u16be()
        val segCount = segCountX2 / 2
        reader.skip(6) // searchRange etc.
        val endCodes = IntArray(segCount) { reader.u16be() }
        reader.u16be() // reservedPad
        val startCodes = IntArray(segCount) { reader.u16be() }
        val idDeltas = IntArray(segCount) { reader.i16be() }
        val idRangeOffsetsPos = reader.pos
        val idRangeOffsets = IntArray(segCount) { reader.u16be() }
        val glyphArrayStart = reader.pos
        val result = mutableMapOf<Int, Int>()
        val tableEnd = min(reader.bytes.size, glyphArrayStart + max(0, length))
        for (seg in 0 until segCount) {
            val start = startCodes[seg]
            val end = endCodes[seg]
            if (start == 0xFFFF && end == 0xFFFF) continue
            for (code in start..end) {
                val glyphId =
                    if (idRangeOffsets[seg] == 0) {
                        (code + idDeltas[seg]) and 0xFFFF
                    } else {
                        val glyphIndexAddress = idRangeOffsetsPos + seg * 2 + idRangeOffsets[seg] + (code - start) * 2
                        if (glyphIndexAddress + 2 > tableEnd) continue
                        val rawGlyph = ByteReader(reader.bytes, glyphIndexAddress).u16be()
                        if (rawGlyph == 0) 0 else (rawGlyph + idDeltas[seg]) and 0xFFFF
                    }
                if (glyphId != 0) result[code] = glyphId
            }
        }
        return result
    }

    private fun parseCmapFormat12(reader: ByteReader): Map<Int, Int> {
        reader.u16be() // format
        reader.u16be() // reserved
        reader.u32be() // length
        reader.u32be() // language
        val groupCount = reader.u32be().toInt()
        if (groupCount < 0 || groupCount > 1_000_000) {
            libFail(LibError.ParseFailure("cmap12 group count $groupCount", reader.pos))
        }
        val result = mutableMapOf<Int, Int>()
        repeat(groupCount) {
            val start = reader.u32be().toInt()
            val end = reader.u32be().toInt()
            val startGlyph = reader.u32be().toInt()
            if (end - start > 200_000) return@repeat // sanity bound
            for (code in start..end) {
                result[code] = startGlyph + (code - start)
            }
        }
        return result
    }

    private fun parseCmapFormat6(reader: ByteReader): Map<Int, Int> {
        reader.u16be() // format
        reader.u16be() // length
        reader.u16be() // language
        val firstCode = reader.u16be()
        val entryCount = reader.u16be()
        val result = mutableMapOf<Int, Int>()
        repeat(entryCount) { i ->
            val glyphId = reader.u16be()
            if (glyphId != 0) result[firstCode + i] = glyphId
        }
        return result
    }

    private fun parseHmtx(
        bytes: ByteArray,
        tables: List<FontTableRecord>,
        numberOfHMetrics: Int,
        numGlyphs: Int,
    ): Pair<List<Int>, List<Int>> {
        val table = tables.firstOrNull { it.tag == "hmtx" } ?: return emptyList<Int>() to emptyList()
        val reader = ByteReader(bytes, table.offset)
        val advances = mutableListOf<Int>()
        val bearings = mutableListOf<Int>()
        val metrics = min(numberOfHMetrics, numGlyphs)
        repeat(metrics) {
            advances += reader.u16be()
            bearings += reader.i16be()
        }
        val lastAdvance = advances.lastOrNull() ?: 0
        repeat(max(0, numGlyphs - metrics)) {
            advances += lastAdvance
            bearings += if (reader.remaining >= 2) reader.i16be() else 0
        }
        return advances to bearings
    }

    private fun parseFvar(reader: ByteReader): List<VariableAxis> {
        reader.skip(4) // version
        val axesArrayOffset = reader.u16be()
        reader.u16be() // reserved
        val axisCount = reader.u16be()
        val axisSize = reader.u16be()
        val start = reader.pos - 12
        reader.pos = start + axesArrayOffset
        val axes = mutableListOf<VariableAxis>()
        repeat(axisCount) {
            val axisStart = reader.pos
            val tag = reader.ascii(4)
            val minValue = reader.u32be().toInt() / 65536.0
            val defaultValue = reader.u32be().toInt() / 65536.0
            val maxValue = reader.u32be().toInt() / 65536.0
            val flags = reader.u16be()
            val nameId = reader.u16be()
            axes += VariableAxis(tag, minValue, defaultValue, maxValue, nameId, hidden = flags and 0x01 != 0)
            reader.pos = axisStart + axisSize
        }
        return axes
    }

    /** Table checksum verification (whole-font checksum must be 0xB1B0AFBA). */
    fun verifyChecksums(
        bytes: ByteArray,
        face: FontFace,
    ): List<String> {
        val problems = mutableListOf<String>()
        for (table in face.tables) {
            if (table.tag == "head") continue // checkSumAdjustment makes head special
            val computed = tableChecksum(bytes, table.offset, table.length)
            if (computed != table.checksum) {
                problems += "table ${table.tag} checksum ${computed.toString(16)} != recorded ${table.checksum.toString(16)}"
            }
        }
        return problems
    }

    fun tableChecksum(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Long {
        var sum = 0L
        val paddedLength = (length + 3) / 4 * 4
        var i = 0
        while (i < paddedLength) {
            var word = 0L
            for (k in 0 until 4) {
                val index = offset + i + k
                val byte = if (index < offset + length && index < bytes.size) bytes[index].toLong() and 0xFF else 0
                word = (word shl 8) or byte
            }
            sum = (sum + word) and 0xFFFFFFFFL
            i += 4
        }
        return sum
    }
}

// ---------------------------------------------------------------------------
// Unicode helpers (code points, scripts, bidi classes for fallback)
// ---------------------------------------------------------------------------

object UnicodeText {
    /** Decodes UTF-16 into code points, rejecting lone surrogates as U+FFFD. */
    fun codePoints(text: String): List<Int> {
        val out = mutableListOf<Int>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                    out += 0x10000 + ((c.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
                    i += 2
                }
                c.isHighSurrogate() || c.isLowSurrogate() -> {
                    out += 0xFFFD
                    i++
                }
                else -> {
                    out += c.code
                    i++
                }
            }
        }
        return out
    }

    fun fromCodePoints(codePoints: List<Int>): String {
        val sb = StringBuilder()
        for (cp in codePoints) {
            when {
                cp in 0..0xFFFF -> sb.append(cp.toChar())
                cp in 0x10000..0x10FFFF -> {
                    val v = cp - 0x10000
                    sb.append((0xD800 + (v shr 10)).toChar())
                    sb.append((0xDC00 + (v and 0x3FF)).toChar())
                }
                else -> sb.append('�')
            }
        }
        return sb.toString()
    }

    enum class Script { LATIN, GREEK, CYRILLIC, HEBREW, ARABIC, DEVANAGARI, HAN, HIRAGANA, KATAKANA, HANGUL, THAI, COMMON, UNKNOWN }

    fun scriptOf(codePoint: Int): Script =
        when (codePoint) {
            in 0x0041..0x005A, in 0x0061..0x007A, in 0x00C0..0x024F, in 0x1E00..0x1EFF -> Script.LATIN
            in 0x0370..0x03FF, in 0x1F00..0x1FFF -> Script.GREEK
            in 0x0400..0x04FF, in 0x0500..0x052F -> Script.CYRILLIC
            in 0x0590..0x05FF -> Script.HEBREW
            in 0x0600..0x06FF, in 0x0750..0x077F, in 0x08A0..0x08FF, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> Script.ARABIC
            in 0x0900..0x097F -> Script.DEVANAGARI
            in 0x4E00..0x9FFF, in 0x3400..0x4DBF, in 0x20000..0x2A6DF -> Script.HAN
            in 0x3040..0x309F -> Script.HIRAGANA
            in 0x30A0..0x30FF, in 0x31F0..0x31FF -> Script.KATAKANA
            in 0xAC00..0xD7AF, in 0x1100..0x11FF -> Script.HANGUL
            in 0x0E00..0x0E7F -> Script.THAI
            in 0x0000..0x0040, in 0x005B..0x0060, in 0x007B..0x00BF, in 0x2000..0x2BFF -> Script.COMMON
            else -> Script.UNKNOWN
        }

    fun isRtlScript(script: Script): Boolean = script == Script.HEBREW || script == Script.ARABIC

    fun dominantScript(text: String): Script {
        val counts =
            codePoints(text)
                .map { scriptOf(it) }
                .filter { it != Script.COMMON && it != Script.UNKNOWN }
                .groupingBy { it }
                .eachCount()
        return counts.maxByOrNull { it.value }?.key ?: Script.COMMON
    }

    fun isCombiningMark(codePoint: Int): Boolean =
        codePoint in 0x0300..0x036F ||
            codePoint in 0x1AB0..0x1AFF ||
            codePoint in 0x1DC0..0x1DFF ||
            codePoint in 0x20D0..0x20FF ||
            codePoint in 0xFE20..0xFE2F

    fun isEmoji(codePoint: Int): Boolean = codePoint in 0x1F300..0x1FAFF || codePoint in 0x2600..0x27BF || codePoint == 0x2764

    /** Grapheme-ish clusters: base + combining marks + ZWJ sequences + RI pairs. */
    fun clusters(text: String): List<String> {
        val cps = codePoints(text)
        val clusters = mutableListOf<MutableList<Int>>()
        var i = 0
        while (i < cps.size) {
            val cluster = mutableListOf(cps[i])
            // Regional indicator pair (flags).
            if (cps[i] in 0x1F1E6..0x1F1FF && i + 1 < cps.size && cps[i + 1] in 0x1F1E6..0x1F1FF) {
                cluster += cps[i + 1]
                i++
            }
            i++
            while (i < cps.size) {
                when {
                    isCombiningMark(cps[i]) || cps[i] in 0xFE00..0xFE0F || cps[i] in 0x1F3FB..0x1F3FF -> {
                        cluster += cps[i]
                        i++
                    }
                    cps[i] == 0x200D && i + 1 < cps.size -> {
                        cluster += cps[i]
                        cluster += cps[i + 1]
                        i += 2
                    }
                    else -> break
                }
            }
            clusters += cluster
        }
        return clusters.map { fromCodePoints(it) }
    }
}

// ---------------------------------------------------------------------------
// Font matching / fallback
// ---------------------------------------------------------------------------

data class FontRequest(
    val families: List<String>,
    val weight: Int = 400,
    val italic: Boolean = false,
    val widthClass: Int = 5,
    val sizePx: Double = 16.0,
) {
    init {
        require(families.isNotEmpty()) { "at least one family required" }
        require(weight in 100..1000)
        require(sizePx > 0)
    }
}

data class FontMatch(
    val face: FontFace,
    val score: Double,
    val syntheticBold: Boolean,
    val syntheticItalic: Boolean,
)

class FontRegistry {
    private val faces = mutableListOf<FontFace>()

    fun register(face: FontFace): FontRegistry = apply { faces += face }

    fun registerAll(newFaces: List<FontFace>): FontRegistry = apply { faces += newFaces }

    fun all(): List<FontFace> = faces.toList()

    fun families(): List<String> = faces.map { it.familyName }.distinct().sorted()

    fun match(request: FontRequest): FontMatch? {
        if (faces.isEmpty()) return null
        val scored =
            faces
                .map { face -> face to score(face, request) }
                .sortedWith(compareByDescending<Pair<FontFace, Double>> { it.second }.thenBy { it.first.postScriptName })
        val (face, score) = scored.first()
        return FontMatch(
            face = face,
            score = score,
            syntheticBold = request.weight >= 700 && face.weightClass < 600,
            syntheticItalic = request.italic && !face.isItalic,
        )
    }

    private fun score(
        face: FontFace,
        request: FontRequest,
    ): Double {
        var score = 0.0
        val familyIndex =
            request.families.indexOfFirst {
                it.equals(face.familyName, ignoreCase = true) || it.equals(face.fullName, ignoreCase = true)
            }
        score += if (familyIndex >= 0) 100.0 - familyIndex * 10 else -50.0
        // CSS Fonts 4 weight matching, simplified to distance with direction bias.
        val weightDiff = face.weightClass - request.weight
        score -= kotlin.math.abs(weightDiff) / 10.0
        if (request.weight >= 600 && weightDiff < 0) score -= 5.0
        if (request.italic == face.isItalic) score += 15.0 else score -= 15.0
        score -= kotlin.math.abs(face.widthClass - request.widthClass) * 2.0
        return score
    }

    /**
     * Fallback chain for [text]: primary match first, then faces that
     * cover the code points the earlier ones miss, in coverage order.
     */
    fun fallbackChain(
        request: FontRequest,
        text: String,
    ): List<FontFace> {
        val codePoints = UnicodeText.codePoints(text).filter { it > 0x20 }
        val chain = mutableListOf<FontFace>()
        match(request)?.let { chain += it.face }
        var uncovered = codePoints.filter { cp -> chain.none { it.hasGlyph(cp) } }.toSet()
        while (uncovered.isNotEmpty()) {
            val candidate =
                faces
                    .filter { it !in chain }
                    .maxByOrNull { face -> uncovered.count { face.hasGlyph(it) } }
            if (candidate == null || uncovered.none { candidate.hasGlyph(it) }) break
            chain += candidate
            uncovered = uncovered.filter { cp -> chain.none { it.hasGlyph(cp) } }.toSet()
        }
        return chain
    }

    fun missingCodePoints(
        request: FontRequest,
        text: String,
    ): List<Int> {
        val chain = fallbackChain(request, text)
        return UnicodeText
            .codePoints(text)
            .filter { it > 0x20 && chain.none { face -> face.hasGlyph(it) } }
            .distinct()
    }
}

// ---------------------------------------------------------------------------
// Shaping contract + fake shaper
// ---------------------------------------------------------------------------

data class ShapedGlyph(
    val glyphId: Int,
    val cluster: Int,
    val advanceEm: Double,
    val xOffsetEm: Double = 0.0,
    val yOffsetEm: Double = 0.0,
    val faceIndex: Int = 0,
)

data class ShapedRun(
    val glyphs: List<ShapedGlyph>,
    val widthEm: Double,
    val script: UnicodeText.Script,
    val rtl: Boolean,
    val missingGlyphs: Int,
) {
    fun widthPx(sizePx: Double): Double = widthEm * sizePx
}

data class ShapeRequest(
    val text: String,
    val faces: List<FontFace>,
    val sizePx: Double = 16.0,
    val features: Map<String, Boolean> = emptyMap(),
    val variationSettings: Map<String, Double> = emptyMap(),
    val letterSpacingEm: Double = 0.0,
)

interface TextShaper : LibraryAdapter {
    fun shape(request: ShapeRequest): LibResult<ShapedRun>

    fun measure(
        text: String,
        faces: List<FontFace>,
        sizePx: Double,
    ): LibResult<Double> = shape(ShapeRequest(text, faces, sizePx)).map { it.widthPx(sizePx) }
}

/**
 * Deterministic fake: hmtx advances, per-code-point fallback, RTL run
 * reversal, combining marks at zero advance. No ligatures, no kerning
 * pairs, no complex-script reordering — declared in health detail so
 * nobody mistakes it for HarfBuzz.
 */
class FakeTextShaper : TextShaper {
    override val adapterId: String = "font-fake"
    private var closed = false

    override fun health(): AdapterHealth =
        AdapterHealth(
            adapterId,
            if (closed) AdapterState.CLOSED else AdapterState.DEGRADED,
            libraryCoordinate = null,
            detail = "deterministic fake shaper (hmtx advances, no ligatures/kerning); real backend: Skia/HarfBuzz",
            capabilities = setOf("shape", "fallback", "rtl-reversal"),
        )

    override fun close() {
        closed = true
    }

    override fun shape(request: ShapeRequest): LibResult<ShapedRun> {
        if (closed) return LibResult.Err(LibError.NotAvailable("shaper closed"))
        if (request.faces.isEmpty()) return LibResult.Err(LibError.InvalidInput("no faces to shape with"))
        val codePoints = UnicodeText.codePoints(request.text)
        val script = UnicodeText.dominantScript(request.text)
        val rtl = UnicodeText.isRtlScript(script)
        val glyphs = mutableListOf<ShapedGlyph>()
        var missing = 0
        var cluster = 0
        for (cp in codePoints) {
            val faceIndex = request.faces.indexOfFirst { it.hasGlyph(cp) }
            val face = if (faceIndex >= 0) request.faces[faceIndex] else request.faces.first()
            val glyphId = face.glyphId(cp)
            if (faceIndex < 0 && cp > 0x20) missing++
            val advance =
                when {
                    cp == 0x20 -> face.advanceEm(0x20).let { if (it == 0.0) 0.25 else it }
                    UnicodeText.isCombiningMark(cp) -> 0.0
                    cp == 0x200D || cp in 0xFE00..0xFE0F -> 0.0
                    else -> face.advanceEm(cp)
                }
            glyphs +=
                ShapedGlyph(
                    glyphId = glyphId,
                    cluster = cluster,
                    advanceEm = advance + if (cp > 0x20) request.letterSpacingEm else 0.0,
                    faceIndex = max(0, faceIndex),
                )
            cluster += if (cp > 0xFFFF) 2 else 1
        }
        val ordered = if (rtl) glyphs.reversed() else glyphs
        return LibResult.Ok(
            ShapedRun(
                glyphs = ordered,
                widthEm = glyphs.sumOf { it.advanceEm },
                script = script,
                rtl = rtl,
                missingGlyphs = missing,
            ),
        )
    }
}

// ---------------------------------------------------------------------------
// Line breaking / layout helpers built on the shaper contract
// ---------------------------------------------------------------------------

object TextLayout {
    data class Line(
        val text: String,
        val widthPx: Double,
        val startIndex: Int,
    )

    /** Greedy word wrap using measured widths; long words are hard-broken. */
    fun wrap(
        text: String,
        maxWidthPx: Double,
        measure: (String) -> Double,
    ): List<Line> {
        require(maxWidthPx > 0)
        val lines = mutableListOf<Line>()
        var index = 0
        for (paragraph in text.split('\n')) {
            if (paragraph.isEmpty()) {
                lines += Line("", 0.0, index)
                index += 1
                continue
            }
            var current = StringBuilder()
            var lineStart = index
            for (word in paragraph.split(' ')) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                when {
                    measure(candidate) <= maxWidthPx -> {
                        if (current.isNotEmpty()) current.append(' ')
                        current.append(word)
                    }
                    current.isNotEmpty() -> {
                        lines += Line(current.toString(), measure(current.toString()), lineStart)
                        lineStart = index + (paragraph.indexOf(word, lineStart - index).coerceAtLeast(0))
                        current = StringBuilder(word)
                        // Hard-break a word wider than the line.
                        while (measure(current.toString()) > maxWidthPx && current.length > 1) {
                            var cut = current.length - 1
                            while (cut > 1 && measure(current.substring(0, cut)) > maxWidthPx) cut--
                            lines += Line(current.substring(0, cut), measure(current.substring(0, cut)), lineStart)
                            current = StringBuilder(current.substring(cut))
                        }
                    }
                    else -> {
                        current = StringBuilder(word)
                        while (measure(current.toString()) > maxWidthPx && current.length > 1) {
                            var cut = current.length - 1
                            while (cut > 1 && measure(current.substring(0, cut)) > maxWidthPx) cut--
                            lines += Line(current.substring(0, cut), measure(current.substring(0, cut)), lineStart)
                            current = StringBuilder(current.substring(cut))
                        }
                    }
                }
            }
            if (current.isNotEmpty()) {
                lines += Line(current.toString(), measure(current.toString()), lineStart)
            }
            index += paragraph.length + 1
        }
        return lines
    }

    /** Ellipsize to fit, measuring with the ellipsis included. */
    fun ellipsize(
        text: String,
        maxWidthPx: Double,
        measure: (String) -> Double,
    ): String {
        if (measure(text) <= maxWidthPx) return text
        val ellipsis = "…"
        if (measure(ellipsis) > maxWidthPx) return ""
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (measure(text.substring(0, mid).trimEnd() + ellipsis) <= maxWidthPx) lo = mid else hi = mid - 1
        }
        return text.substring(0, lo).trimEnd() + ellipsis
    }

    /** Largest size in [minSize, maxSize] whose measured width fits. */
    fun fitSize(
        text: String,
        maxWidthPx: Double,
        minSizePx: Double,
        maxSizePx: Double,
        measureAtSize: (String, Double) -> Double,
    ): Double {
        if (measureAtSize(text, maxSizePx) <= maxWidthPx) return maxSizePx
        if (measureAtSize(text, minSizePx) > maxWidthPx) return minSizePx
        var lo = minSizePx
        var hi = maxSizePx
        repeat(24) {
            val mid = (lo + hi) / 2
            if (measureAtSize(text, mid) <= maxWidthPx) lo = mid else hi = mid
        }
        return lo
    }

    fun lineHeightPx(
        face: FontFace,
        sizePx: Double,
        lineHeightFactor: Double = 1.0,
    ): Double = face.lineHeightUnits.toDouble() / face.unitsPerEm * sizePx * lineHeightFactor

    fun baselineOffsetPx(
        face: FontFace,
        sizePx: Double,
    ): Double = face.ascender.toDouble() / face.unitsPerEm * sizePx

    /** Variation settings string as CSS / Skia expects: `"wght" 700, "wdth" 80`. */
    fun variationSettingsCss(settings: Map<String, Double>): String =
        settings.entries
            .sortedBy { it.key }
            .joinToString(", ") { (tag, value) -> "\"$tag\" ${JsonValue.Num.formatDouble(value)}" }

    fun parseVariationSettings(css: String): Map<String, Double> {
        val result = linkedMapOf<String, Double>()
        val pattern = Regex("""["']([A-Za-z0-9]{4})["']\s+(-?\d+(?:\.\d+)?)""")
        for (match in pattern.findAll(css)) {
            result[match.groupValues[1]] = match.groupValues[2].toDouble()
        }
        return result
    }

    /** Clamps requested variation values to the face's axis ranges. */
    fun clampVariations(
        face: FontFace,
        settings: Map<String, Double>,
    ): Map<String, Double> =
        settings
            .mapValues { (tag, value) -> face.axis(tag)?.clamp(value) ?: value }
            .filterKeys { face.axis(it) != null }

    fun normalizedVariations(
        face: FontFace,
        settings: Map<String, Double>,
    ): Map<String, Double> =
        clampVariations(face, settings).mapValues { (tag, value) ->
            face.axis(tag)?.normalize(value) ?: 0.0
        }
}
