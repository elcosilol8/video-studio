package com.rotalex.videostudio.core.engine.raster

/**
 * Built-in 5x7 bitmap font and text layout for the software rasterizer.
 * Lowercase letters render as small caps (uppercase glyph, reduced height);
 * Spanish accents (á é í ó ú ñ ü ¡ ¿) map to base glyph plus a mark.
 * A platform rasterizer replaces this with real font shaping; the layout
 * contract (measure, wrap, align, ellipsize) stays the same.
 */
object BitmapFont {
    /** Glyph cell width in font units. */
    const val CELL_WIDTH: Int = 5

    /** Glyph cell height in font units. */
    const val CELL_HEIGHT: Int = 7

    /** Advance per character in font units, including tracking. */
    const val ADVANCE: Int = 6

    private val GLYPHS: Map<Char, List<String>> =
        mapOf(
            ' ' to listOf(".....", ".....", ".....", ".....", ".....", ".....", "....."),
            '!' to listOf("..#..", "..#..", "..#..", "..#..", "..#..", ".....", "..#.."),
            '"' to listOf(".#.#.", ".#.#.", ".#.#.", ".....", ".....", ".....", "....."),
            '#' to listOf(".#.#.", ".#.#.", "#####", ".#.#.", "#####", ".#.#.", ".#.#."),
            '$' to listOf("..#..", ".####", "#.#..", ".###.", "..#.#", "####.", "..#.."),
            '%' to listOf("##..#", "##.#.", "....#", "...#.", "..#..", ".#.##", "#..##"),
            '&' to listOf(".#...", "#.#..", "#.#..", ".#...", "#.#.#", "#..#.", ".##.#"),
            '\'' to listOf("..#..", "..#..", ".#...", ".....", ".....", ".....", "....."),
            '(' to listOf("...#.", "..#..", ".#...", ".#...", ".#...", "..#..", "...#."),
            ')' to listOf(".#...", "..#..", "...#.", "...#.", "...#.", "..#..", ".#..."),
            '*' to listOf(".....", "#.#.#", ".###.", "#####", ".###.", "#.#.#", "....."),
            '+' to listOf(".....", "..#..", "..#..", "#####", "..#..", "..#..", "....."),
            ',' to listOf(".....", ".....", ".....", ".....", ".##..", ".##..", ".#..."),
            '-' to listOf(".....", ".....", ".....", "#####", ".....", ".....", "....."),
            '.' to listOf(".....", ".....", ".....", ".....", ".....", ".##..", ".##.."),
            '/' to listOf("....#", "....#", "...#.", "..#..", ".#...", "#....", "#...."),
            '0' to listOf(".###.", "#..##", "#.#.#", "##..#", "#...#", "#...#", ".###."),
            '1' to listOf("..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###."),
            '2' to listOf(".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"),
            '3' to listOf("#####", "...#.", "..#..", "...#.", "....#", "#...#", ".###."),
            '4' to listOf("...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."),
            '5' to listOf("#####", "#....", "####.", "....#", "....#", "#...#", ".###."),
            '6' to listOf(".###.", "#....", "#....", "####.", "#...#", "#...#", ".###."),
            '7' to listOf("#####", "....#", "...#.", "..#..", "..#..", "..#..", "..#.."),
            '8' to listOf(".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."),
            '9' to listOf(".###.", "#...#", "#...#", ".####", "....#", "....#", ".###."),
            ':' to listOf(".....", ".##..", ".##..", ".....", ".##..", ".##..", "....."),
            ';' to listOf(".....", ".##..", ".##..", ".....", ".##..", ".##..", ".#..."),
            '<' to listOf("...#.", "..#..", ".#...", "#....", ".#...", "..#..", "...#."),
            '=' to listOf(".....", ".....", "#####", ".....", "#####", ".....", "....."),
            '>' to listOf(".#...", "..#..", "...#.", "....#", "..#..", "..#..", ".#..."),
            '?' to listOf(".###.", "#...#", "....#", "...#.", "..#..", ".....", "..#.."),
            '@' to listOf(".###.", "#...#", "#.###", "#.#.#", "#.###", "#....", ".###."),
            'A' to listOf(".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"),
            'B' to listOf("####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."),
            'C' to listOf(".####", "#....", "#....", "#....", "#....", "#....", ".####"),
            'D' to listOf("###..", "#..#.", "#...#", "#...#", "#...#", "#..#.", "###.."),
            'E' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#####"),
            'F' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#...."),
            'G' to listOf(".####", "#....", "#....", "#.###", "#...#", "#...#", ".###."),
            'H' to listOf("#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"),
            'I' to listOf(".###.", "..#..", "..#..", "..#..", "..#..", "..#..", ".###."),
            'J' to listOf("..###", "...#.", "...#.", "...#.", "...#.", "#..#.", ".##.."),
            'K' to listOf("#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#"),
            'L' to listOf("#....", "#....", "#....", "#....", "#....", "#....", "#####"),
            'M' to listOf("#...#", "##.##", "#.#.#", "#.#.#", "#...#", "#...#", "#...#"),
            'N' to listOf("#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#", "#...#"),
            'O' to listOf(".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."),
            'P' to listOf("####.", "#...#", "#...#", "####.", "#....", "#....", "#...."),
            'Q' to listOf(".###.", "#...#", "#...#", "#...#", "#.#.#", "#..#.", ".##.#"),
            'R' to listOf("####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#"),
            'S' to listOf(".####", "#....", "#....", ".###.", "....#", "....#", "####."),
            'T' to listOf("#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."),
            'U' to listOf("#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."),
            'V' to listOf("#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#.."),
            'W' to listOf("#...#", "#...#", "#...#", "#.#.#", "#.#.#", "##.##", "#...#"),
            'X' to listOf("#...#", ".#.#.", "..#..", "..#..", "..#..", ".#.#.", "#...#"),
            'Y' to listOf("#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#.."),
            'Z' to listOf("#####", "....#", "...#.", "..#..", ".#...", "#....", "#####"),
            '[' to listOf(".###.", ".#...", ".#...", ".#...", ".#...", ".#...", ".###."),
            '\\' to listOf("#....", "#....", ".#...", "..#..", "...#.", "....#", "....#"),
            ']' to listOf(".###.", "...#.", "...#.", "...#.", "...#.", "...#.", ".###."),
            '^' to listOf("..#..", ".#.#.", ".....", ".....", ".....", ".....", "....."),
            '_' to listOf(".....", ".....", ".....", ".....", ".....", ".....", "#####"),
            '`' to listOf("..#..", "..#..", "...#.", ".....", ".....", ".....", "....."),
            '{' to listOf("...##", "..#..", "..#..", ".#...", "..#..", "..#..", "...##"),
            '|' to listOf("..#..", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."),
            '}' to listOf("##...", "..#..", "..#..", "...#.", "..#..", "..#..", "##..."),
            '~' to listOf(".....", ".....", ".##.#", "#.##.", ".....", ".....", "....."),
        )

    /** Base glyph rows for [char] (uppercase fallback, '?' for unknown). */
    fun glyphRows(char: Char): List<String> {
        val base = baseChar(char)
        return GLYPHS[base] ?: GLYPHS.getValue('?')
    }

    /** True when [char] has a dedicated glyph (not the '?' fallback). */
    fun hasGlyph(char: Char): Boolean = GLYPHS.containsKey(baseChar(char))

    /** Characters with dedicated glyphs, sorted. */
    fun supportedChars(): List<Char> = GLYPHS.keys.sorted()

    private fun baseChar(char: Char): Char =
        when (char) {
            'á', 'Á' -> 'A'
            'é', 'É' -> 'E'
            'í', 'Í' -> 'I'
            'ó', 'Ó' -> 'O'
            'ú', 'Ú', 'ü', 'Ü' -> 'U'
            'ñ', 'Ñ' -> 'N'
            '¡' -> '!'
            '¿' -> '?'
            '—', '–' -> '-'
            '“', '”' -> '"'
            '‘', '’' -> '\''
            '…' -> '.'
            else -> char.uppercaseChar()
        }

    /** Accent mark kind for [char], or null. */
    fun accentOf(char: Char): Accent? =
        when (char) {
            'á', 'Á', 'é', 'É', 'í', 'Í', 'ó', 'Ó', 'ú', 'Ú' -> Accent.Acute
            'ñ', 'Ñ', 'ü', 'Ü' -> Accent.TildeOrDiaeresis
            else -> null
        }

    /** Accent marks drawn above a glyph. */
    enum class Accent { Acute, TildeOrDiaeresis }

    /** Scale factor: user units per font unit for [fontSize] (cap height = fontSize). */
    fun scaleFor(fontSize: Double): Double = fontSize / CELL_HEIGHT

    /** Advance width of one character at [style]. */
    fun charAdvance(style: TextStyle): Double = ADVANCE * scaleFor(style.fontSize) + style.letterSpacing

    /** Width of a single line (no wrapping) at [style]. */
    fun measureLine(
        text: String,
        style: TextStyle,
    ): Double {
        if (text.isEmpty()) return 0.0
        val scale = scaleFor(style.fontSize)
        val glyphsWidth =
            text.length * ADVANCE * scale +
                (text.length - 1) * style.letterSpacing
        // Last character needs no trailing tracking cell.
        return glyphsWidth - scale
    }

    /**
     * Filled rectangles (merged horizontal runs) for [text] drawn with its
     * baseline at [origin].y and left edge at [origin].x. Bold weights dilate
     * runs horizontally; italic shears x by height.
     */
    fun glyphRects(
        text: String,
        origin: Vec2,
        style: TextStyle,
    ): List<Rect> {
        val scale = scaleFor(style.fontSize)
        val rects = mutableListOf<Rect>()
        var cursorX = origin.x
        val top = origin.y - style.fontSize
        for (char in text) {
            if (char == '\n') {
                cursorX = origin.x
                continue
            }
            val rows = glyphRows(char)
            val smallCap = char.isLowerCase()
            val heightScale = if (smallCap) 0.72 else 1.0
            val glyphTop = top + style.fontSize * (1.0 - heightScale)
            val boldExtra =
                when (style.weight) {
                    FontWeight.Light, FontWeight.Regular -> 0.0
                    FontWeight.Medium -> scale * 0.35
                    FontWeight.Bold -> scale * 0.7
                    FontWeight.Black -> scale * 1.1
                }
            for (row in rows.indices) {
                val line = rows[row]
                var col = 0
                while (col < line.length) {
                    if (line[col] == '#') {
                        var end = col
                        while (end + 1 < line.length && line[end + 1] == '#') end++
                        val shear =
                            if (style.italic) {
                                (CELL_HEIGHT - row) * scale * 0.18
                            } else {
                                0.0
                            }
                        val x0 = cursorX + col * scale + shear
                        val x1 = cursorX + (end + 1) * scale + boldExtra + shear
                        val y0 = glyphTop + row * scale * heightScale
                        val y1 = glyphTop + (row + 1) * scale * heightScale
                        rects.add(Rect(x0, y0, x1, y1))
                        col = end + 1
                    } else {
                        col++
                    }
                }
            }
            when (accentOf(char)) {
                Accent.Acute ->
                    rects.add(
                        Rect(
                            cursorX + 2.4 * scale,
                            top - 1.1 * scale,
                            cursorX + 3.6 * scale,
                            top - 0.55 * scale,
                        ),
                    )
                Accent.TildeOrDiaeresis -> {
                    rects.add(
                        Rect(
                            cursorX + 0.8 * scale,
                            top - 1.0 * scale,
                            cursorX + 1.9 * scale,
                            top - 0.5 * scale,
                        ),
                    )
                    rects.add(
                        Rect(
                            cursorX + 3.1 * scale,
                            top - 1.0 * scale,
                            cursorX + 4.2 * scale,
                            top - 0.5 * scale,
                        ),
                    )
                }
                null -> Unit
            }
            cursorX += charAdvance(style)
        }
        return rects
    }
}

/** One laid-out line: text plus its measured width. */
data class TextLine(
    val text: String,
    val width: Double,
)

/** Result of laying out text: lines, block width/height, truncation flag. */
data class TextLayoutResult(
    val lines: List<TextLine>,
    val width: Double,
    val height: Double,
    val truncated: Boolean,
)

/**
 * Word wrapping, alignment offsets and ellipsizing on top of [BitmapFont]
 * metrics. Pure functions; the rasterizer and bounds code share them.
 */
object TextLayout {
    /**
     * Lays out [text]: explicit newlines first, then word wrap to [maxWidth]
     * when set, then truncation to [maxLines] with an ellipsis on the last
     * kept line when content was dropped.
     */
    fun layout(
        text: String,
        style: TextStyle,
        maxWidth: Double? = null,
        maxLines: Int = Int.MAX_VALUE,
    ): TextLayoutResult {
        require(maxLines > 0) { "maxLines must be positive" }
        val rawLines = text.split("\n")
        val wrapped = mutableListOf<String>()
        for (raw in rawLines) {
            if (maxWidth == null) {
                wrapped.add(raw)
            } else {
                wrapped.addAll(wrapLine(raw, style, maxWidth))
            }
        }
        var truncated = false
        var kept = wrapped
        if (wrapped.size > maxLines) {
            truncated = true
            kept = wrapped.take(maxLines).toMutableList()
            val lastIndex = kept.size - 1
            kept[lastIndex] = ellipsize(kept[lastIndex], style, maxWidth)
        }
        val lines = kept.map { TextLine(it, BitmapFont.measureLine(it, style)) }
        val width = lines.maxOfOrNull { it.width } ?: 0.0
        val height =
            if (lines.isEmpty()) {
                0.0
            } else {
                style.fontSize + (lines.size - 1) * style.lineHeightPx()
            }
        return TextLayoutResult(lines, width, height, truncated)
    }

    /** Wraps one paragraph to [maxWidth], breaking over-long words by character. */
    fun wrapLine(
        text: String,
        style: TextStyle,
        maxWidth: Double,
    ): List<String> {
        require(maxWidth > 0.0) { "maxWidth must be positive" }
        if (text.isEmpty()) return listOf("")
        val words = text.split(" ")
        val lines = mutableListOf<String>()
        var current = StringBuilder()

        fun flush() {
            if (current.isNotEmpty()) {
                lines.add(current.toString())
                current = StringBuilder()
            }
        }
        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (BitmapFont.measureLine(candidate, style) <= maxWidth) {
                current = StringBuilder(candidate)
                continue
            }
            flush()
            if (BitmapFont.measureLine(word, style) <= maxWidth) {
                current = StringBuilder(word)
            } else {
                // Break the long word character by character.
                var chunk = StringBuilder()
                for (char in word) {
                    val next = chunk.toString() + char
                    if (BitmapFont.measureLine(next, style) > maxWidth && chunk.isNotEmpty()) {
                        lines.add(chunk.toString())
                        chunk = StringBuilder().append(char)
                    } else {
                        chunk.append(char)
                    }
                }
                current = chunk
            }
        }
        flush()
        return if (lines.isEmpty()) listOf("") else lines
    }

    /** Truncates [text] with a trailing ellipsis to fit [maxWidth] (or just appends one). */
    fun ellipsize(
        text: String,
        style: TextStyle,
        maxWidth: Double?,
    ): String {
        val ellipsis = "…"
        if (maxWidth == null) return text.trimEnd() + ellipsis
        var result = text.trimEnd()
        while (result.isNotEmpty() &&
            BitmapFont.measureLine(result + ellipsis, style) > maxWidth
        ) {
            result = result.dropLast(1).trimEnd()
        }
        return result + ellipsis
    }

    /** X offset of a line of [lineWidth] inside a box of [boxWidth] per alignment. */
    fun alignOffset(
        align: TextAlign,
        lineWidth: Double,
        boxWidth: Double,
    ): Double =
        when (align) {
            TextAlign.Left, TextAlign.Justify -> 0.0
            TextAlign.Center -> maxOf(0.0, (boxWidth - lineWidth) / 2.0)
            TextAlign.Right -> maxOf(0.0, boxWidth - lineWidth)
        }

    /** Baseline y for line [index] when the first baseline is [firstBaseline]. */
    fun baselineFor(
        index: Int,
        firstBaseline: Double,
        style: TextStyle,
    ): Double = firstBaseline + index * style.lineHeightPx()

    /** Number of lines [text] needs at [maxWidth]. */
    fun lineCount(
        text: String,
        style: TextStyle,
        maxWidth: Double? = null,
    ): Int = layout(text, style, maxWidth).lines.size

    /** True when [text] fits one line of [maxWidth]. */
    fun fitsOneLine(
        text: String,
        style: TextStyle,
        maxWidth: Double,
    ): Boolean = !text.contains('\n') && BitmapFont.measureLine(text, style) <= maxWidth

    /**
     * Largest font size (searching down from [style]) at which [text] fits
     * [maxWidth] on one line; returns [minSize] when even that does not fit.
     */
    fun fitFontSize(
        text: String,
        style: TextStyle,
        maxWidth: Double,
        minSize: Double = 6.0,
    ): Double {
        if (fitsOneLine(text, style, maxWidth)) return style.fontSize
        var low = minSize
        var high = style.fontSize
        repeat(24) {
            val mid = (low + high) / 2.0
            if (fitsOneLine(text, style.copy(fontSize = mid), maxWidth)) {
                low = mid
            } else {
                high = mid
            }
        }
        return low
    }
}
