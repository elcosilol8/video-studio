package com.rotalex.videostudio.core.engine.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShapingTest {
    private val metrics = TableMetrics

    @Test
    fun `plain shaping is one glyph per code point`() {
        val run = Shaper.shape("hola", metrics, options = ShapingOptions.PLAIN)
        assertEquals(4, run.glyphs.size)
        assertEquals(
            listOf('h', 'o', 'l', 'a').map { it.code },
            run.glyphs.map { it.codePoint },
        )
        assertFalse(run.rtl)
    }

    @Test
    fun `latin ligatures collapse`() {
        val run = Shaper.shape("office", metrics)
        // o + ffi + c + e
        assertEquals(4, run.glyphs.size)
        assertEquals(0xFB03, run.glyphs[1].codePoint)
        assertTrue(run.glyphs[1].isLigature)
        assertEquals(3, run.glyphs[1].sourceCodePoints)

        val fi = Shaper.shape("fi", metrics)
        assertEquals(1, fi.glyphs.size)
        assertEquals(0xFB01, fi.glyphs[0].codePoint)

        val fl = Shaper.shape("fl", metrics)
        assertEquals(0xFB02, fl.glyphs[0].codePoint)
    }

    @Test
    fun `ligatures can be disabled`() {
        val run =
            Shaper.shape(
                "office",
                metrics,
                options = ShapingOptions(latinLigatures = false),
            )
        assertEquals(6, run.glyphs.size)
    }

    @Test
    fun `kerning tightens AV pair`() {
        val kerned = Shaper.shape("AV", metrics)
        val plain =
            Shaper.shape(
                "AV",
                metrics,
                options = ShapingOptions(kerning = false),
            )
        assertTrue(kerned.advanceEm < plain.advanceEm)
        assertEquals(-0.07, metrics.kernEm('A'.code, 'V'.code), 1e-9)
        assertEquals(0.0, metrics.kernEm('A'.code, 'B'.code), 1e-9)
    }

    @Test
    fun `combining marks have zero advance`() {
        val run = Shaper.shape("e\u0301", metrics)
        assertEquals(2, run.glyphs.size)
        assertEquals(0.0, run.glyphs[1].advanceEm, 1e-9)
        assertEquals(run.glyphs[0].advanceEm, run.advanceEm, 1e-9)
    }

    @Test
    fun `arabic letters take positional forms`() {
        // beh beh beh: initial medial final
        val beh = 0x0628
        val cps = intArrayOf(beh, beh, beh)
        assertEquals(GlyphForm.INITIAL, Shaper.arabicForm(cps, 0))
        assertEquals(GlyphForm.MEDIAL, Shaper.arabicForm(cps, 1))
        assertEquals(GlyphForm.FINAL, Shaper.arabicForm(cps, 2))
        assertEquals(GlyphForm.ISOLATED, Shaper.arabicForm(intArrayOf(beh), 0))
    }

    @Test
    fun `right joining letter breaks the chain`() {
        // beh alef beh: beh initial, alef final, beh isolated
        val cps = intArrayOf(0x0628, 0x0627, 0x0628)
        assertEquals(GlyphForm.INITIAL, Shaper.arabicForm(cps, 0))
        assertEquals(GlyphForm.FINAL, Shaper.arabicForm(cps, 1))
        assertEquals(GlyphForm.ISOLATED, Shaper.arabicForm(cps, 2))
    }

    @Test
    fun `arabic shaping maps to presentation forms`() {
        val run = Shaper.shape("\u0628\u0628", metrics)
        assertEquals(2, run.glyphs.size)
        assertEquals(0xFE91, run.glyphs[0].codePoint) // beh initial
        assertEquals(0xFE90, run.glyphs[1].codePoint) // beh final
        assertTrue(run.rtl)
        // Visual order reverses logical order for RTL.
        assertEquals(
            listOf(0xFE90, 0xFE91),
            run.visualGlyphs().map { it.codePoint },
        )
    }

    @Test
    fun `lam alef ligature collapses`() {
        val run = Shaper.shape("\u0644\u0627", metrics)
        assertEquals(1, run.glyphs.size)
        assertEquals(0xFEFB, run.glyphs[0].codePoint) // lam-alef isolated
        assertTrue(run.glyphs[0].isLigature)
        // After a joining letter the final form is used.
        val joined = Shaper.shape("\u0628\u0644\u0627", metrics)
        assertEquals(0xFEFC, joined.glyphs.last().codePoint)
    }

    @Test
    fun `joining types`() {
        assertEquals(JoiningType.DUAL_JOINING, Shaper.joiningType(0x0628))
        assertEquals(JoiningType.RIGHT_JOINING, Shaper.joiningType(0x0627))
        assertEquals(JoiningType.JOIN_CAUSING, Shaper.joiningType(0x200D))
        assertEquals(JoiningType.JOIN_CAUSING, Shaper.joiningType(0x0640))
        assertEquals(JoiningType.TRANSPARENT, Shaper.joiningType(0x064E))
        assertEquals(JoiningType.NON_JOINING, Shaper.joiningType('a'.code))
    }

    @Test
    fun `presentation form fallback`() {
        assertEquals(0xFE8F, Shaper.presentationForm(0x0628, GlyphForm.ISOLATED))
        // Alef has no initial form: falls back to isolated.
        assertEquals(0xFE8D, Shaper.presentationForm(0x0627, GlyphForm.INITIAL))
        // Non-Arabic passes through.
        assertEquals('a'.code, Shaper.presentationForm('a'.code, GlyphForm.FINAL))
    }

    @Test
    fun `cluster indices survive shaping`() {
        val run = Shaper.shape("a👍🏽b", metrics)
        val clusterIndices = run.glyphs.map { it.clusterIndex }.distinct()
        assertEquals(listOf(0, 1, 2), clusterIndices)
    }

    @Test
    fun `origins are cumulative`() {
        val run = Shaper.shape("abc", metrics, options = ShapingOptions.PLAIN)
        val origins = run.originsEm()
        assertEquals(0.0, origins[0], 1e-9)
        assertEquals(run.glyphs[0].advanceEm, origins[1], 1e-9)
        assertTrue(origins[2] > origins[1])
    }

    @Test
    fun `measure is positive and additive-ish`() {
        val a = Shaper.measureEm("hola", metrics)
        val b = Shaper.measureEm("hola mundo", metrics)
        assertTrue(a > 0)
        assertTrue(b > a)
        assertEquals(0.0, Shaper.measureEm("", metrics), 1e-9)
    }

    @Test
    fun `shape paragraph splits directional runs`() {
        val runs = Shaper.shapeParagraph("abc \u05D0\u05D1 def", metrics)
        assertTrue(runs.size >= 3)
        assertTrue(runs.any { it.rtl })
        assertTrue(runs.any { !it.rtl })
    }

    @Test
    fun `table metrics advances by script`() {
        assertEquals(0.25, metrics.advanceEm(' '.code), 1e-9)
        assertEquals(0.556, metrics.advanceEm('7'.code), 1e-9)
        assertEquals(1.0, metrics.advanceEm(0x4E2D), 1e-9) // CJK
        assertEquals(1.0, metrics.advanceEm(0xAC00), 1e-9) // Hangul
        assertTrue(metrics.advanceEm('W'.code) > metrics.advanceEm('i'.code))
        assertFalse(metrics.hasGlyph(0xE000)) // private use
        assertTrue(metrics.hasGlyph('a'.code))
    }

    @Test
    fun `zwj dropped by default kept on request`() {
        val dropped = Shaper.shape("a\u200Db", metrics)
        assertEquals(2, dropped.glyphs.size)
        val kept =
            Shaper.shape(
                "a\u200Db",
                metrics,
                options = ShapingOptions(keepZwj = true),
            )
        assertEquals(3, kept.glyphs.size)
    }
}
