package com.rotalex.videostudio.core.engine.engine2.core

/**
 * Deterministic text layout model: word wrapping, line breaking
 * (greedy and Knuth-Plass-lite optimal), alignment and fitting.
 *
 * Glyph metrics come from a [FontMetrics] supplied by the caller (real
 * font in the repo integration, table fake in tests). Layout itself is
 * pure, so caption placement is reproducible and testable without a
 * rasterizer — and identical at every density, scaled.
 */

interface FontMetrics {
    /** Advance width of [text] at [fontSize], in the same units as size. */
    fun measure(
        text: String,
        fontSize: Double,
    ): Double

    fun lineHeight(fontSize: Double): Double

    fun ascent(fontSize: Double): Double
}

/** Proportional fake metrics for tests and planning. */
class TableFontMetrics(
    private val averageCharWidthRatio: Double = 0.52,
    private val spaceWidthRatio: Double = 0.28,
) : FontMetrics {
    override fun measure(
        text: String,
        fontSize: Double,
    ): Double {
        var width = 0.0
        for (char in text) {
            width += fontSize *
                when {
                    char == ' ' -> spaceWidthRatio
                    char in "iljtf.,:;!|'\"" -> averageCharWidthRatio * 0.45
                    char in "mwMW" -> averageCharWidthRatio * 1.7
                    char.isUpperCase() -> averageCharWidthRatio * 1.25
                    else -> averageCharWidthRatio
                }
        }
        return width
    }

    override fun lineHeight(fontSize: Double): Double = fontSize * 1.2

    override fun ascent(fontSize: Double): Double = fontSize * 0.8
}

enum class TextAlign { LEFT, CENTER, RIGHT, JUSTIFY }

data class LaidOutLine(
    val text: String,
    val width: Double,
    val xOffset: Double,
    val yOffset: Double,
)

data class TextLayoutResult(
    val lines: List<LaidOutLine>,
    val width: Double,
    val height: Double,
    val fontSize: Double,
    val overflow: Boolean,
)

object TextLayout {
    /** Greedy wrap: pack as many words per line as fit. */
    fun wrapGreedy(
        text: String,
        maxWidth: Double,
        fontSize: Double,
        metrics: FontMetrics,
    ): List<String> {
        require(maxWidth > 0.0 && fontSize > 0.0)
        val lines = mutableListOf<String>()
        for (paragraph in text.split('\n')) {
            val words = paragraph.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                lines += ""
                continue
            }
            var current = StringBuilder(words.first())
            for (word in words.drop(1)) {
                val candidate = "$current $word"
                if (metrics.measure(candidate, fontSize) <= maxWidth) {
                    current = StringBuilder(candidate)
                } else {
                    lines += current.toString()
                    current = StringBuilder(word)
                }
            }
            lines += current.toString()
        }
        return lines
    }

    /**
     * Optimal wrap (dynamic programming): minimize total raggedness
     * (sum of squared slack), last line free. Produces balanced caption
     * blocks instead of one full line plus a runt.
     */
    fun wrapOptimal(
        text: String,
        maxWidth: Double,
        fontSize: Double,
        metrics: FontMetrics,
    ): List<String> {
        require(maxWidth > 0.0 && fontSize > 0.0)
        val result = mutableListOf<String>()
        for (paragraph in text.split('\n')) {
            val words = paragraph.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                result += ""
                continue
            }
            val n = words.size
            val widths =
                Array(n) { i ->
                    DoubleArray(n) { j ->
                        if (j < i) 0.0 else metrics.measure(words.subList(i, j + 1).joinToString(" "), fontSize)
                    }
                }
            val cost = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
            val nextBreak = IntArray(n + 1) { n }
            cost[n] = 0.0
            for (i in n - 1 downTo 0) {
                for (j in i until n) {
                    val lineWidth = widths[i][j]
                    if (lineWidth > maxWidth && j > i) break
                    val slack = maxWidth - lineWidth
                    val lineCost =
                        when {
                            j == n - 1 -> 0.0 // last line free
                            slack < 0 -> 1e12 + slack * slack // single long word overflow
                            else -> slack * slack
                        }
                    val total = lineCost + cost[j + 1]
                    if (total < cost[i]) {
                        cost[i] = total
                        nextBreak[i] = j + 1
                    }
                }
            }
            var i = 0
            while (i < n) {
                val j = nextBreak[i]
                result += words.subList(i, j).joinToString(" ")
                i = j
            }
        }
        return result
    }

    fun layout(
        text: String,
        maxWidth: Double,
        fontSize: Double,
        metrics: FontMetrics,
        align: TextAlign = TextAlign.LEFT,
        optimal: Boolean = true,
        lineSpacing: Double = 1.0,
    ): TextLayoutResult {
        val rawLines =
            if (optimal) {
                wrapOptimal(text, maxWidth, fontSize, metrics)
            } else {
                wrapGreedy(text, maxWidth, fontSize, metrics)
            }
        val lineHeight = metrics.lineHeight(fontSize) * lineSpacing
        var overflow = false
        val lines =
            rawLines.mapIndexed { index, lineText ->
                val width = metrics.measure(lineText, fontSize)
                if (width > maxWidth) overflow = true
                val xOffset =
                    when (align) {
                        TextAlign.LEFT, TextAlign.JUSTIFY -> 0.0
                        TextAlign.CENTER -> (maxWidth - width) / 2
                        TextAlign.RIGHT -> maxWidth - width
                    }
                LaidOutLine(lineText, width, maxOf(0.0, xOffset), index * lineHeight)
            }
        return TextLayoutResult(
            lines = lines,
            width = lines.maxOfOrNull { it.width } ?: 0.0,
            height = lines.size * lineHeight,
            fontSize = fontSize,
            overflow = overflow,
        )
    }

    /**
     * Largest font size (binary search, 0.5 steps) at which [text] fits
     * [maxWidth] x [maxHeight]. Caption auto-fit.
     */
    fun fitFontSize(
        text: String,
        maxWidth: Double,
        maxHeight: Double,
        metrics: FontMetrics,
        minSize: Double = 8.0,
        maxSize: Double = 200.0,
    ): Double {
        require(minSize > 0.0 && maxSize >= minSize)

        fun fits(size: Double): Boolean {
            val result = layout(text, maxWidth, size, metrics)
            return !result.overflow && result.height <= maxHeight
        }
        if (!fits(minSize)) return minSize
        var lo = minSize
        var hi = maxSize
        repeat(24) {
            val mid = (lo + hi) / 2
            if (fits(mid)) lo = mid else hi = mid
        }
        // Round down to half points so the result provably fits.
        return kotlin.math.floor(lo * 2) / 2
    }

    /** Ellipsize a single line to fit [maxWidth]. */
    fun ellipsize(
        text: String,
        maxWidth: Double,
        fontSize: Double,
        metrics: FontMetrics,
    ): String {
        if (metrics.measure(text, fontSize) <= maxWidth) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 0 && metrics.measure(text.substring(0, end) + ellipsis, fontSize) > maxWidth) {
            end--
        }
        return text.substring(0, end).trimEnd() + ellipsis
    }
}
