package com.rotalex.videostudio.core.engine.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LineLayoutTest {
    private val metrics = TableMetrics
    private val hyphenator = Hyphenator()

    @Test
    fun `hyphenator uses exception dictionary`() {
        assertEquals(listOf(2, 6, 7), hyphenator.breakPoints("hyphenation"))
        assertEquals(
            listOf("hy", "phen", "a", "tion"),
            hyphenator.fragments("hyphenation"),
        )
        assertTrue(hyphenator.breakPoints("through").isEmpty())
    }

    @Test
    fun `hyphenator respects min prefix and suffix`() {
        // Too short to hyphenate at all.
        assertTrue(hyphenator.breakPoints("cat").isEmpty())
        assertTrue(hyphenator.breakPoints("a").isEmpty())
        for (word in listOf("computer", "development", "information")) {
            for (point in hyphenator.breakPoints(word)) {
                assertTrue(point >= 2, "$word point $point < minPrefix")
                assertTrue(
                    word.length - point >= 3,
                    "$word point $point leaves short suffix",
                )
            }
        }
    }

    @Test
    fun `hyphenator finds points in long words`() {
        assertTrue(hyphenator.canHyphenate("deterministic"))
        assertTrue(hyphenator.breakPoints("deterministic").isNotEmpty())
        assertTrue(hyphenator.breakPoints("typography").isNotEmpty())
    }

    @Test
    fun `single short line fits`() {
        val layout =
            LineLayout.layoutParagraph(
                "hola mundo",
                metrics,
                LayoutOptions(maxWidthEm = 20.0),
            )
        assertEquals(1, layout.lines.size)
        assertEquals("hola mundo", layout.lines[0].text)
        assertFalse(layout.hasOverflow)
        assertTrue(layout.lines[0].isLastLine)
    }

    @Test
    fun `wrapping breaks at spaces within measure`() {
        val text = "the quick brown fox jumps over the lazy dog"
        val options = LayoutOptions(maxWidthEm = 8.0)
        val layout = LineLayout.layoutParagraph(text, metrics, options)
        assertTrue(layout.lines.size > 1)
        for (line in layout.lines) {
            assertTrue(
                line.widthEm <= options.maxWidthEm + 1e-9,
                "line '${line.text}' width ${line.widthEm} exceeds measure",
            )
        }
        // All words preserved in order (hyphens aside).
        val rejoined =
            layout.lines
                .joinToString(" ") { it.text }
                .replace("- ", "")
        assertEquals(text, rejoined)
    }

    @Test
    fun `greedy and optimal both fit, optimal not worse`() {
        val text =
            "deterministic rendering of captions for every frame " +
                "of the video timeline"
        val greedy =
            LineLayout.layoutParagraph(
                text,
                metrics,
                LayoutOptions(9.0, algorithm = BreakAlgorithm.GREEDY),
            )
        val optimal =
            LineLayout.layoutParagraph(
                text,
                metrics,
                LayoutOptions(9.0, algorithm = BreakAlgorithm.OPTIMAL),
            )
        assertFalse(greedy.hasOverflow)
        assertFalse(optimal.hasOverflow)
        assertTrue(optimal.totalCost <= greedy.totalCost + 1e-9)
    }

    @Test
    fun `hyphenation allows tighter measure`() {
        val text = "deterministic"
        val withHyphen =
            LineLayout.layoutParagraph(
                text,
                metrics,
                LayoutOptions(maxWidthEm = 3.0, hyphenate = true),
            )
        assertTrue(withHyphen.lines.size > 1)
        assertTrue(withHyphen.hyphenatedLines >= 1)
        assertTrue(
            withHyphen.lines
                .first()
                .text
                .endsWith("-"),
        )
        val without =
            LineLayout.layoutParagraph(
                text,
                metrics,
                LayoutOptions(maxWidthEm = 3.0, hyphenate = false),
            )
        assertEquals(1, without.lines.size)
        assertTrue(without.hasOverflow)
    }

    @Test
    fun `explicit hyphen is a break opportunity`() {
        val layout =
            LineLayout.layoutParagraph(
                "well-known fact",
                metrics,
                LayoutOptions(maxWidthEm = 3.2, hyphenate = false),
            )
        assertTrue(layout.lines.size >= 2)
        assertTrue(
            layout.lines[0].text.contains("well-") ||
                layout.lines[0].text == "well-",
        )
    }

    @Test
    fun `soft hyphen is a break opportunity and invisible`() {
        val layout =
            LineLayout.layoutParagraph(
                "deter\u00ADministic",
                metrics,
                LayoutOptions(maxWidthEm = 3.0, hyphenate = false),
            )
        assertTrue(layout.lines.size >= 2)
        assertFalse(layout.lines.any { it.text.contains('\u00AD') })
    }

    @Test
    fun `alignment offsets`() {
        val text = "hola"
        val width = LineLayout.measureEm(text, metrics)
        val options = LayoutOptions(maxWidthEm = width + 4.0)
        val start = LineLayout.layoutParagraph(text, metrics, options)
        assertEquals(0.0, start.lines[0].xOffsetEm, 1e-9)
        val center =
            LineLayout.layoutParagraph(
                text,
                metrics,
                options.copy(alignment = TextAlignment.CENTER),
            )
        assertEquals(2.0, center.lines[0].xOffsetEm, 1e-6)
        val end =
            LineLayout.layoutParagraph(
                text,
                metrics,
                options.copy(alignment = TextAlignment.END),
            )
        assertEquals(4.0, end.lines[0].xOffsetEm, 1e-6)
    }

    @Test
    fun `justification expands spaces except last line`() {
        val text = "the quick brown fox jumps over the lazy dog again"
        val layout =
            LineLayout.layoutParagraph(
                text,
                metrics,
                LayoutOptions(
                    maxWidthEm = 9.0,
                    alignment = TextAlignment.JUSTIFY,
                ),
            )
        assertTrue(layout.lines.size > 1)
        for (line in layout.lines.dropLast(1)) {
            assertTrue(line.spaceExpansionEm >= 0.0)
        }
        assertEquals(0.0, layout.lines.last().spaceExpansionEm, 1e-9)
    }

    @Test
    fun `rtl paragraph aligns start to the right`() {
        val hebrew = "\u05D0\u05D1\u05D2 \u05D3\u05D4\u05D5"
        val layout =
            LineLayout.layoutParagraph(
                hebrew,
                metrics,
                LayoutOptions(maxWidthEm = 20.0),
            )
        assertTrue(layout.rtl)
        assertTrue(layout.lines[0].xOffsetEm > 0.0)
        assertTrue(layout.lines[0].rtl)
    }

    @Test
    fun `layout text splits paragraphs`() {
        val layouts =
            LineLayout.layoutText(
                "hola\nmundo cruel",
                metrics,
                LayoutOptions(maxWidthEm = 20.0),
            )
        assertEquals(2, layouts.size)
        assertEquals("hola", layouts[0].lines[0].text)
    }

    @Test
    fun `empty paragraph has no lines`() {
        val layout =
            LineLayout.layoutParagraph(
                "",
                metrics,
                LayoutOptions(maxWidthEm = 10.0),
            )
        assertTrue(layout.lines.isEmpty())
        assertEquals(0.0, layout.widestLineEm, 1e-9)
    }

    @Test
    fun `kashida points and elongation`() {
        // beh beh beh: kashida after initial and medial forms.
        val word = "\u0628\u0628\u0628"
        val points = LineLayout.kashidaPoints(word)
        assertEquals(listOf(1, 2), points)
        val elongated = LineLayout.elongateArabic(word, 3)
        assertEquals(3, elongated.count { it == '\u0640' })
        assertEquals(word, LineLayout.elongateArabic(word, 0))
        // Latin word has no kashida points.
        assertEquals("abc", LineLayout.elongateArabic("abc", 5))
        assertTrue(LineLayout.kashidaPoints("abc").isEmpty())
    }

    @Test
    fun `ellipsize truncates on cluster boundary`() {
        val text = "hola mundo cruel"
        val full = LineLayout.measureEm(text, metrics)
        assertEquals(
            text,
            LineLayout.ellipsize(text, metrics, full + 1.0),
        )
        val cut = LineLayout.ellipsize(text, metrics, 3.0)
        assertTrue(cut.endsWith("…"))
        assertTrue(LineLayout.measureEm(cut, metrics) <= 3.0 + 1e-9)
        // Emoji never split.
        val emoji = LineLayout.ellipsize("a👍🏽bcdef", metrics, 1.6)
        assertFalse(emoji.contains('\uFFFD'))
    }

    @Test
    fun `min width is widest unbreakable unit`() {
        val minWidth =
            LineLayout.minWidthEm(
                "a deterministic word",
                metrics,
                LayoutOptions(maxWidthEm = 10.0, hyphenate = false),
            )
        assertEquals(
            LineLayout.measureEm("deterministic", metrics),
            minWidth,
            1e-9,
        )
    }

    @Test
    fun `balanced width estimate`() {
        val text = "the quick brown fox jumps over the lazy dog"
        val total = LineLayout.measureEm(text, metrics)
        val balanced = LineLayout.balancedWidthEm(text, metrics, 3)
        assertTrue(balanced < total)
        assertTrue(balanced > total / 4)
    }

    @Test
    fun `tabs advance by tab width`() {
        val layout =
            LineLayout.layoutParagraph(
                "a\tb",
                metrics,
                LayoutOptions(maxWidthEm = 20.0, tabWidthEm = 2.0),
            )
        assertEquals(1, layout.lines.size)
        assertTrue(layout.lines[0].widthEm >= 2.0)
    }
}
