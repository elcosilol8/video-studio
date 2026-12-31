package com.rotalex.videostudio.core.engine.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BidiTest {
    // Hebrew letters: alef bet gimel
    private val hebrew = "\u05D0\u05D1\u05D2"

    // Arabic: beh teh theh
    private val arabic = "\u0628\u062A\u062B"

    @Test
    fun `pure latin is level zero left to right`() {
        val result = Bidi.resolve("hello")
        assertEquals(0, result.paragraphLevel)
        assertTrue(result.levels.all { it == 0 })
        assertEquals("hello", result.visualString())
        assertFalse(result.isRtlParagraph)
    }

    @Test
    fun `pure hebrew is level one and reversed visually`() {
        val result = Bidi.resolve(hebrew)
        assertEquals(1, result.paragraphLevel)
        assertTrue(result.levels.all { it == 1 })
        assertEquals(hebrew.reversed(), result.visualString())
        assertTrue(result.isRtlParagraph)
    }

    @Test
    fun `pure arabic resolves rtl`() {
        val result = Bidi.resolve(arabic)
        assertEquals(1, result.paragraphLevel)
        assertEquals(arabic.reversed(), result.visualString())
    }

    @Test
    fun `paragraph level from first strong character`() {
        assertEquals(0, Bidi.paragraphLevel("123 abc", BaseDirection.AUTO))
        assertEquals(1, Bidi.paragraphLevel("123 $hebrew", BaseDirection.AUTO))
        assertEquals(0, Bidi.paragraphLevel("123", BaseDirection.AUTO))
        assertEquals(1, Bidi.paragraphLevel("abc", BaseDirection.RTL))
        assertEquals(0, Bidi.paragraphLevel(hebrew, BaseDirection.LTR))
    }

    @Test
    fun `embedded hebrew in latin paragraph`() {
        val result = Bidi.resolve("abc $hebrew def")
        assertEquals(0, result.paragraphLevel)
        // Hebrew run reversed in place, latin order preserved.
        assertEquals("abc ${hebrew.reversed()} def", result.visualString())
    }

    @Test
    fun `embedded latin in hebrew paragraph`() {
        val result = Bidi.resolve("$hebrew abc $hebrew")
        assertEquals(1, result.paragraphLevel)
        val visual = result.visualString()
        // Latin word reads left-to-right inside the RTL line.
        assertTrue(visual.contains("abc"))
        assertEquals(result.codePoints.size, visual.codePointCount(0, visual.length))
    }

    @Test
    fun `european numbers in rtl paragraph stay ltr`() {
        val result = Bidi.resolve("$hebrew 123 $hebrew")
        assertTrue(result.visualString().contains("123"))
        // EN in RTL paragraph gets level 2.
        val digitLevels =
            result.levels.filterIndexed { i, _ ->
                result.classes[i] == BidiClass.EN
            }
        assertTrue(digitLevels.all { it == 2 })
    }

    @Test
    fun `arabic indic digits are AN`() {
        assertEquals(BidiClass.AN, Bidi.classOf(0x0661))
        val result = Bidi.resolve("$arabic \u0661\u0662\u0663")
        assertEquals(1, result.paragraphLevel)
        assertTrue(result.visualString().contains("\u0661\u0662\u0663"))
    }

    @Test
    fun `number with decimal separator stays together`() {
        val result = Bidi.resolve("price 3.14 USD")
        assertTrue(result.visualString().contains("3.14"))
        assertTrue(result.levels.all { it == 0 })
    }

    @Test
    fun `currency terminator joins number`() {
        val result = Bidi.resolve("$hebrew $5 $hebrew")
        assertTrue(
            result.visualString().contains("$5") ||
                result.visualString().contains("5$"),
        )
    }

    @Test
    fun `neutrals between same direction take that direction`() {
        // "abc - def": hyphen between L and L stays level 0.
        val result = Bidi.resolve("abc - def")
        assertTrue(result.levels.all { it == 0 })
        // Hebrew, space, hyphen, space, hebrew: neutrals take R.
        val rtl = Bidi.resolve("$hebrew - $hebrew")
        val hyphenIndex = rtl.codePoints.indexOf('-'.code)
        assertEquals(1, rtl.levels[hyphenIndex])
    }

    @Test
    fun `trailing whitespace resets to paragraph level`() {
        val result = Bidi.resolve("$hebrew   ", BaseDirection.LTR)
        assertEquals(0, result.levels.last())
        val rtl = Bidi.resolve("abc   ", BaseDirection.RTL)
        assertEquals(1, rtl.levels.last())
    }

    @Test
    fun `brackets mirror at odd level`() {
        val result = Bidi.resolve("$hebrew (abc) $hebrew")
        val visual = result.visualString()
        // Parentheses appear mirrored so they enclose visually.
        assertTrue(visual.contains("(abc)") || visual.contains(")abc("))
        assertEquals(')'.code, Bidi.mirrorOf('('.code))
        assertEquals('('.code, Bidi.mirrorOf(')'.code))
        assertEquals('a'.code, Bidi.mirrorOf('a'.code))
    }

    @Test
    fun `bracket pairs are matched by stack`() {
        val cps = "(a[b]c)".codePoints().toArray()
        val pairs = Bidi.bracketPairs(cps)
        assertEquals(2, pairs.size)
        assertTrue(pairs.contains(0 to 6))
        assertTrue(pairs.contains(2 to 4))
        // Unmatched brackets produce no pair.
        assertTrue(Bidi.bracketPairs(")a(".codePoints().toArray()).isEmpty())
    }

    @Test
    fun `classOf spot checks`() {
        assertEquals(BidiClass.L, Bidi.classOf('a'.code))
        assertEquals(BidiClass.R, Bidi.classOf(0x05D0))
        assertEquals(BidiClass.AL, Bidi.classOf(0x0628))
        assertEquals(BidiClass.EN, Bidi.classOf('5'.code))
        assertEquals(BidiClass.ES, Bidi.classOf('+'.code))
        assertEquals(BidiClass.ET, Bidi.classOf('$'.code))
        assertEquals(BidiClass.CS, Bidi.classOf(','.code))
        assertEquals(BidiClass.WS, Bidi.classOf(' '.code))
        assertEquals(BidiClass.ON, Bidi.classOf('('.code))
        assertEquals(BidiClass.NSM, Bidi.classOf(0x0301))
        assertEquals(BidiClass.BN, Bidi.classOf(0x200D))
    }

    @Test
    fun `visual order rule L2`() {
        // Levels 0 1 1 0: middle pair reverses.
        assertEquals(
            listOf(0, 2, 1, 3),
            Bidi.visualOrder(intArrayOf(0, 1, 1, 0)).toList(),
        )
        // Levels 1 2 2 1: digits keep order inside RTL.
        assertEquals(
            listOf(3, 1, 2, 0),
            Bidi.visualOrder(intArrayOf(1, 2, 2, 1)).toList(),
        )
        assertEquals(
            listOf(0, 1, 2),
            Bidi.visualOrder(intArrayOf(0, 0, 0)).toList(),
        )
        assertTrue(Bidi.visualOrder(IntArray(0)).isEmpty())
    }

    @Test
    fun `logical runs split by level`() {
        val runs = Bidi.logicalRuns("abc $hebrew def")
        assertEquals(3, runs.size)
        assertFalse(runs[0].isRtl)
        assertTrue(runs[1].isRtl)
        assertEquals(hebrew, runs[1].text.trim())
        assertFalse(runs[2].isRtl)
    }

    @Test
    fun `contains rtl and mixed direction`() {
        assertTrue(Bidi.containsRtl("abc $hebrew"))
        assertFalse(Bidi.containsRtl("abc 123"))
        assertTrue(Bidi.isMixedDirection("abc $arabic"))
        assertFalse(Bidi.isMixedDirection(hebrew))
        assertFalse(Bidi.isMixedDirection("abc"))
    }

    @Test
    fun `empty paragraph`() {
        val result = Bidi.resolve("")
        assertEquals(0, result.levels.size)
        assertEquals("", result.visualString())
        assertEquals(0, result.maxLevel)
    }

    @Test
    fun `visual runs group equal levels`() {
        val result = Bidi.resolve("abc $hebrew def")
        val runs = result.visualRuns()
        assertTrue(runs.size >= 3)
        assertEquals(
            result.codePoints.size,
            runs.sumOf { it.second.size },
        )
    }

    @Test
    fun `nsm takes previous type`() {
        // Hebrew + combining point stays RTL level.
        val result = Bidi.resolve("\u05D0\u05B8\u05D1")
        assertTrue(result.levels.all { it == 1 })
    }
}
