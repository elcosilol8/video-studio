package com.rotalex.videostudio.core.engine.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GraphemeTest {

    private fun clusters(text: String): List<String> =
        GraphemeSegmenter.clusterTexts(text)

    @Test
    fun `ascii splits per letter`() {
        assertEquals(listOf("h", "o", "l", "a"), clusters("hola"))
    }

    @Test
    fun `empty string has no clusters`() {
        assertEquals(emptyList<String>(), clusters(""))
        assertEquals(0, GraphemeSegmenter.count(""))
        assertEquals(intArrayOf(0).toList(), GraphemeSegmenter.boundaryOffsets("").toList())
    }

    @Test
    fun `combining accent stays with base`() {
        // e + combining acute = one cluster
        assertEquals(listOf("e\u0301", "x"), clusters("e\u0301x"))
        assertEquals(1, GraphemeSegmenter.count("a\u0300\u0301"))
    }

    @Test
    fun `precomposed accented letter is one cluster`() {
        assertEquals(1, GraphemeSegmenter.count("ñ"))
        assertEquals(4, GraphemeSegmenter.count("niño"))
    }

    @Test
    fun `crlf is one cluster and breaks around it`() {
        assertEquals(listOf("a", "\r\n", "b"), clusters("a\r\nb"))
        assertEquals(listOf("a", "\n", "b"), clusters("a\nb"))
        assertEquals(listOf("a", "\r", "b"), clusters("a\rb"))
    }

    @Test
    fun `regional indicators pair into flags`() {
        val flagAr = "\uD83C\uDDE6\uD83C\uDDF7" // AR
        val flagEs = "\uD83C\uDDEA\uD83C\uDDF8" // ES
        assertEquals(listOf(flagAr), clusters(flagAr))
        assertEquals(listOf(flagAr, flagEs), clusters(flagAr + flagEs))
        // Odd count: pair + single
        assertEquals(2, GraphemeSegmenter.count(flagAr + "\uD83C\uDDE6"))
    }

    @Test
    fun `emoji zwj sequence is one cluster`() {
        val family = "👨‍👩‍👧‍👦"
        assertEquals(1, GraphemeSegmenter.count(family))
        val technologist = "👩🏽‍💻"
        assertEquals(1, GraphemeSegmenter.count(technologist))
    }

    @Test
    fun `emoji skin tone modifier joins`() {
        assertEquals(1, GraphemeSegmenter.count("👍🏽"))
        assertEquals(listOf("👍🏽", "!"), clusters("👍🏽!"))
    }

    @Test
    fun `keycap sequence is one cluster`() {
        assertEquals(1, GraphemeSegmenter.count("1️⃣"))
        assertEquals(1, GraphemeSegmenter.count("#️⃣"))
    }

    @Test
    fun `variation selector joins`() {
        assertEquals(1, GraphemeSegmenter.count("❤️"))
        assertEquals(1, GraphemeSegmenter.count("✈️"))
    }

    @Test
    fun `hangul jamo compose into one cluster`() {
        // L + V + T
        assertEquals(1, GraphemeSegmenter.count("\u1100\u1161\u11A8"))
        // LV syllable + T
        assertEquals(1, GraphemeSegmenter.count("\uAC00\u11A8"))
        // Two syllables
        assertEquals(2, GraphemeSegmenter.count("한글"))
    }

    @Test
    fun `devanagari conjunct stays together`() {
        // ka + virama + ta = kta conjunct
        assertEquals(1, GraphemeSegmenter.count("\u0915\u094D\u0924"))
        // ka + vowel sign i (spacing mark reorders visually, one cluster)
        assertEquals(1, GraphemeSegmenter.count("\u0915\u093F"))
        // namaste: na ma ste(3 clusters)
        assertEquals(3, GraphemeSegmenter.count("नमस्ते"))
    }

    @Test
    fun `thai combining marks join`() {
        assertEquals(1, GraphemeSegmenter.count("ก\u0E34"))
        assertEquals(2, GraphemeSegmenter.count("กข"))
    }

    @Test
    fun `hebrew points join base letter`() {
        assertEquals(1, GraphemeSegmenter.count("\u05D0\u05B8"))
    }

    @Test
    fun `arabic marks join base letter`() {
        assertEquals(1, GraphemeSegmenter.count("\u0628\u064E"))
    }

    @Test
    fun `zwj alone and zwnj behavior`() {
        // ZWNJ is Extend: joins previous
        assertEquals(1, GraphemeSegmenter.count("a\u200C"))
        // a + ZWJ + b: GB9 joins ZWJ to a, but b breaks (not pictographic)
        assertEquals(listOf("a\u200D", "b"), clusters("a\u200Db"))
    }

    @Test
    fun `control characters break`() {
        assertEquals(listOf("a", "\u0001", "b"), clusters("a\u0001b"))
    }

    @Test
    fun `cluster offsets are utf16 based`() {
        val text = "a👍🏽b"
        val parts = GraphemeSegmenter.segment(text)
        assertEquals(3, parts.size)
        assertEquals(0, parts[0].start)
        assertEquals(1, parts[1].start)
        assertEquals(1 + "👍🏽".length, parts[1].endExclusive)
        assertEquals(text.length, parts[2].endExclusive)
        assertEquals(2, parts[1].codePointCount)
    }

    @Test
    fun `snap and boundary navigation never land inside cluster`() {
        val text = "a👍🏽b"
        assertTrue(GraphemeSegmenter.isBoundary(text, 0))
        assertTrue(GraphemeSegmenter.isBoundary(text, 1))
        assertFalse(GraphemeSegmenter.isBoundary(text, 2))
        assertTrue(GraphemeSegmenter.isBoundary(text, text.length))
        assertEquals(1, GraphemeSegmenter.snapToBoundary(text, 3))
        assertEquals(1 + "👍🏽".length, GraphemeSegmenter.nextBoundary(text, 1))
        assertEquals(1, GraphemeSegmenter.previousBoundary(text, text.length - 1))
    }

    @Test
    fun `take and drop clusters`() {
        val text = "a👍🏽bc"
        assertEquals("a👍🏽", GraphemeSegmenter.takeClusters(text, 2))
        assertEquals("", GraphemeSegmenter.takeClusters(text, 0))
        assertEquals(text, GraphemeSegmenter.takeClusters(text, 99))
        assertEquals("bc", GraphemeSegmenter.dropClusters(text, 2))
        assertEquals("", GraphemeSegmenter.dropClusters(text, 99))
    }

    @Test
    fun `reversed clusters keep clusters intact`() {
        assertEquals("b👍🏽a", GraphemeSegmenter.reversedClusters("a👍🏽b"))
        assertEquals("e\u0301a", GraphemeSegmenter.reversedClusters("ae\u0301"))
    }

    @Test
    fun `classOf spot checks`() {
        assertEquals(GcbClass.CR, GraphemeSegmenter.classOf(0x0D))
        assertEquals(GcbClass.LF, GraphemeSegmenter.classOf(0x0A))
        assertEquals(GcbClass.ZWJ, GraphemeSegmenter.classOf(0x200D))
        assertEquals(
            GcbClass.REGIONAL_INDICATOR,
            GraphemeSegmenter.classOf(0x1F1E6),
        )
        assertEquals(GcbClass.EXTEND, GraphemeSegmenter.classOf(0x0301))
        assertEquals(GcbClass.OTHER, GraphemeSegmenter.classOf('a'.code))
        assertEquals(
            GcbClass.EXTENDED_PICTOGRAPHIC,
            GraphemeSegmenter.classOf(0x1F600),
        )
    }

    @Test
    fun `indic class spot checks`() {
        assertEquals(
            InCbClass.CONSONANT,
            GraphemeSegmenter.indicClassOf(0x0915),
        )
        assertEquals(
            InCbClass.LINKER,
            GraphemeSegmenter.indicClassOf(0x094D),
        )
        assertEquals(InCbClass.NONE, GraphemeSegmenter.indicClassOf('a'.code))
    }

    @Test
    fun `cluster properties`() {
        val parts = GraphemeSegmenter.segment("a \n")
        assertTrue(parts[0].isAsciiAlphanumeric)
        assertTrue(parts[1].isWhitespace)
        assertTrue(parts[2].isHardBreak)
        assertEquals('a'.code, parts[0].firstCodePoint)
    }
}
