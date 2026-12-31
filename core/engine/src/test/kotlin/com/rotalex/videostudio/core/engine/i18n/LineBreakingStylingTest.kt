package com.rotalex.videostudio.core.engine.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LineBreakingTest {
    @Test
    fun `short text stays one line`() {
        assertEquals(listOf("Hola mundo"), LineBreaker.breakLines("Hola mundo", 42))
        assertEquals(emptyList<String>(), LineBreaker.breakLines("  ", 42))
    }

    @Test
    fun `balanced two lines`() {
        val text = "Este es un subtítulo bastante largo que necesita dos líneas"
        val lines = LineBreaker.breakLines(text, maxLineChars = 42, maxLines = 2)
        assertEquals(2, lines.size)
        assertTrue(lines.all { TextMetrics.graphemeCount(it) <= 42 }, lines.toString())
        assertEquals(text, lines.joinToString(" "))
        // Balanced: neither line is a widow.
        assertTrue(lines.all { TextMetrics.graphemeCount(it) >= 15 }, lines.toString())
    }

    @Test
    fun `hard breaks are honoured`() {
        val lines = LineBreaker.breakLines("Primera línea\nSegunda línea", 42)
        assertEquals(listOf("Primera línea", "Segunda línea"), lines)
    }

    @Test
    fun `breaks at punctuation when possible`() {
        val text = "Primero hacemos esto, y después hacemos aquello"
        val lines = LineBreaker.breakLines(text, maxLineChars = 30, maxLines = 2)
        assertEquals(2, lines.size)
        assertTrue(lines[0].endsWith(","), lines.toString())
    }

    @Test
    fun `does not leave article at line end when avoidable`() {
        val text = "Vamos a ver el video completo de la semana"
        val lines = LineBreaker.breakLines(text, maxLineChars = 24, maxLines = 2)
        assertEquals(2, lines.size)
        val weakEndings = setOf("el", "la", "de", "a")
        assertFalse(
            lines[0].split(' ').last().lowercase() in weakEndings,
            lines.toString(),
        )
    }

    @Test
    fun `japanese breaks without spaces and kinsoku`() {
        val text = "これはテストのための長い字幕テキストです。よろしくお願いします。"
        val lines = LineBreaker.breakLines(text, maxLineChars = 16, maxLines = 2)
        assertEquals(2, lines.size)
        assertEquals(text, lines.joinToString(""))
        // Closing punctuation must not start the second line.
        assertFalse(LineBreaker.startsWithForbidden(lines[1]), lines.toString())
    }

    @Test
    fun `overflow stays visible instead of truncating`() {
        val text = "una palabraextremadamentelargaquenoentra y otra más"
        val lines = LineBreaker.breakLines(text, maxLineChars = 10, maxLines = 2)
        assertEquals(2, lines.size)
        assertTrue(lines.joinToString(" ").contains("palabraextremadamentelargaquenoentra"))
    }

    @Test
    fun `greedy baseline`() {
        val lines = LineBreaker.greedyWrap("uno dos tres cuatro cinco", 9)
        assertTrue(lines.all { it.length <= 9 }, lines.toString())
        assertEquals("uno dos tres cuatro cinco", lines.joinToString(" "))
    }

    @Test
    fun `rebreak track to profile`() {
        val profile = LocaleProfiles.resolve(Locales.ES_AR)
        val track =
            SubtitleTrack(
                Locales.ES_AR,
                listOf(
                    SubtitleCue(
                        0,
                        4000,
                        "Este es un subtítulo bastante largo que necesita dos líneas sí o sí",
                    ),
                ),
            )
        val rebroken = LineBreaker.rebreakTrack(track, profile)
        assertEquals(2, rebroken.cues[0].lines.size)
    }
}

class ReadingSpeedQaTest {
    private val rules =
        SubtitleRules(
            maxCps = 20.0,
            maxLineChars = 42,
            maxLines = 2,
            minCueMs = 833,
            maxCueMs = 7000,
            minGapMs = 80,
        )

    @Test
    fun `required duration math`() {
        // 40 chars at 20 CPS = 2 seconds.
        assertEquals(2000, ReadingSpeed.requiredMs("a".repeat(40), 20.0))
        assertEquals(0, ReadingSpeed.requiredMs("", 20.0))
        assertEquals(20.0, ReadingSpeed.cps("a".repeat(40), 2000))
        val suggested = ReadingSpeed.suggestedDurationMs("Hola", rules)
        assertEquals(rules.minCueMs, suggested)
        val capped =
            ReadingSpeed.suggestedDurationMs(
                "a".repeat(400),
                rules,
                availableMs = 3000,
            )
        assertEquals(3000, capped)
    }

    @Test
    fun `clean track passes`() {
        val track =
            SubtitleTrack(
                Locales.ES_AR,
                listOf(
                    SubtitleCue(0, 2000, "Hola mundo."),
                    SubtitleCue(2200, 4200, "Esto es una prueba."),
                ),
            )
        val report = ReadingSpeed.checkTrack(track, rules)
        assertTrue(report.isClean, report.issues.toString())
        assertTrue(report.passes)
    }

    @Test
    fun `qa catches timing and speed defects`() {
        val track =
            SubtitleTrack(
                Locales.ES_AR,
                listOf(
                    // Too short and far too fast.
                    SubtitleCue(0, 400, "Este texto es demasiado largo para tan poco tiempo"),
                    // Overlaps the previous? No: gap ok, but line too long.
                    SubtitleCue(
                        1000,
                        5000,
                        "Una línea que supera claramente los cuarenta y dos caracteres",
                    ),
                    // Overlap with previous and empty-ish.
                    SubtitleCue(4500, 6000, "Solapado"),
                    SubtitleCue(7000, 9000, "   "),
                ),
            )
        val report = ReadingSpeed.checkTrack(track, rules)
        val codes = report.issues.map { it.code }
        assertTrue("duration-too-short" in codes, codes.toString())
        assertTrue("reading-speed" in codes, codes.toString())
        assertTrue("line-too-long" in codes, codes.toString())
        assertTrue("overlap" in codes, codes.toString())
        assertTrue("empty-cue" in codes, codes.toString())
        assertFalse(report.passes)
        assertTrue(report.countsByCode().isNotEmpty())
    }

    @Test
    fun `qa warnings for style issues`() {
        val track =
            SubtitleTrack(
                Locales.ES_AR,
                listOf(
                    SubtitleCue(0, 3000, "Doble  espacio y puntos..."),
                    SubtitleCue(3050, 6000, "Gap chico"),
                ),
            )
        val report = ReadingSpeed.checkTrack(track, rules)
        val codes = report.warnings.map { it.code }
        assertTrue("double-space" in codes, codes.toString())
        assertTrue("three-dots" in codes, codes.toString())
        assertTrue("gap-too-small" in codes, codes.toString())
    }

    @Test
    fun `children rules are stricter`() {
        val profile = LocaleProfiles.resolve(Locales.ES_AR)
        val adult = SubtitleRules.fromProfile(profile)
        val children = SubtitleRules.children(profile)
        assertTrue(children.maxCps < adult.maxCps)
        assertTrue(children.minCueMs >= adult.minCueMs)
    }

    @Test
    fun `auto fix rebreaks extends and deoverlaps`() {
        val profile = LocaleProfiles.resolve(Locales.ES_AR)
        val track =
            SubtitleTrack(
                Locales.ES_AR,
                listOf(
                    SubtitleCue(
                        0,
                        1200,
                        "Este es un subtítulo bastante largo que necesita dos líneas",
                    ),
                    SubtitleCue(1100, 4000, "Segundo cue solapado"),
                ),
            )
        val (fixed, report) = ReadingSpeed.autoFix(track, profile)
        assertTrue(fixed.overlaps().isEmpty())
        assertEquals(2, fixed.cues[0].lines.size)
        assertFalse(report.issues.any { it.code == "overlap" })
        assertFalse(report.issues.any { it.code == "line-too-long" })
    }
}

class CaptionStylingTest {
    @Test
    fun `colour parsing and rendering`() {
        assertEquals(Rgba(255, 0, 0), Rgba.parse("#f00"))
        assertEquals(Rgba(255, 195, 0), Rgba.parse("#FFC300"))
        assertEquals(Rgba(255, 195, 0, 128), Rgba.parse("#FFC30080"))
        assertEquals(Rgba(10, 20, 30), Rgba.parse("rgb(10, 20, 30)"))
        assertEquals(Rgba(255, 255, 0), Rgba.parse("yellow"))
        assertNull(Rgba.parse("not-a-colour"))
        assertNull(Rgba.parse("#12345"))
        assertEquals("#FFC300", Rgba(255, 195, 0).toHex())
        assertEquals("&H0000C3FF", Rgba(255, 195, 0).toAss())
        assertEquals(Rgba(255, 195, 0), Rgba.parseAss("&H0000C3FF"))
    }

    @Test
    fun `contrast math`() {
        assertEquals(21.0, Rgba.WHITE.contrastAgainst(Rgba.BLACK), 0.01)
        assertEquals(1.0, Rgba.WHITE.contrastAgainst(Rgba.WHITE), 0.01)
        assertTrue(Rgba.WHITE.passesAaa(Rgba.BLACK))
        assertFalse(Rgba(128, 128, 128).passesAa(Rgba(140, 140, 140)))
        val rescued = Rgba(200, 200, 200).ensureContrast(Rgba.WHITE)
        assertTrue(rescued.contrastAgainst(Rgba.WHITE) >= 4.5)
        val already = Rgba.BLACK.ensureContrast(Rgba.WHITE)
        assertEquals(Rgba.BLACK, already)
    }

    @Test
    fun `alpha compositing and mixing`() {
        val half = Rgba(0, 0, 0, 128).over(Rgba.WHITE)
        assertTrue(half.red in 126..129)
        assertEquals(Rgba(128, 128, 128), Rgba.BLACK.mix(Rgba.WHITE, 0.5))
        assertEquals(Rgba(255, 255, 255), Rgba(200, 200, 200).scaled(2.0))
    }

    @Test
    fun `style presets and scaling`() {
        assertEquals(5, CaptionStyle.presets.size)
        assertNotNull(CaptionStyle.preset("karaoke"))
        assertNull(CaptionStyle.preset("bogus"))
        val style = CaptionStyle.BROADCAST
        assertEquals(48.0, style.fontSizeForHeight(1080))
        assertEquals(24.0, style.fontSizeForHeight(540))
        assertEquals(96.0, style.scaleForHeight(2160).fontSizePx)
        assertTrue(CaptionStyle.HIGH_CONTRAST.contrastRatio() > 7.0)
        val readable =
            CaptionStyle(
                name = "Bad",
                textColor = Rgba(210, 210, 210),
                backgroundColor = Rgba.WHITE,
            ).ensureReadable()
        assertTrue(readable.contrastRatio() >= 4.5)
    }

    @Test
    fun `style exports css and ass`() {
        val css = CaptionStyle.STREAMING.toVttCss()
        assertTrue(css.startsWith("::cue {"))
        assertTrue(css.contains("font-weight: bold"))
        assertTrue(css.contains("color: rgba(255, 255, 255, 1.000)"))
        val ass = CaptionStyle.BROADCAST.toAssStyleLine()
        assertTrue(ass.startsWith("Style: Broadcast,sans-serif,48,"))
        assertTrue(ass.contains(",2,")) // bottom-center alignment code
    }

    @Test
    fun `rtl mirroring`() {
        val style = CaptionStyle(name = "X", alignment = CaptionAlignment.BOTTOM_LEFT)
        assertEquals(
            CaptionAlignment.BOTTOM_RIGHT,
            style.forDirection(TextDirection.RTL).alignment,
        )
        assertEquals(
            CaptionAlignment.BOTTOM_LEFT,
            style.forDirection(TextDirection.LTR).alignment,
        )
        assertEquals(
            CaptionAlignment.BOTTOM_CENTER,
            CaptionAlignment.BOTTOM_CENTER.mirrored(),
        )
        assertEquals(
            CaptionAlignment.TOP_RIGHT,
            CaptionAlignment.fromAssCode(9),
        )
    }

    @Test
    fun `safe areas`() {
        val vertical = CaptionLayout.verticalSafeArea()
        assertEquals(1080, vertical.x + vertical.width + vertical.x)
        assertTrue(vertical.bottom < 1920)
        // Bottom reserve keeps captions above platform UI.
        assertTrue(1920 - vertical.bottom >= 300)
        val horizontal = CaptionLayout.horizontalSafeArea()
        assertTrue(horizontal.width > vertical.width)
        assertTrue(vertical.contains(PixelRect(vertical.x, vertical.y, 10, 10)))
        assertFalse(vertical.contains(PixelRect(0, 1900, 10, 10)))
    }

    @Test
    fun `text width estimation`() {
        val style = CaptionStyle.BROADCAST
        val short = CaptionLayout.estimateTextWidthPx("Hola", style, 1080)
        val long = CaptionLayout.estimateTextWidthPx("Hola mundo cruel", style, 1080)
        assertTrue(long > short)
        val cue = SubtitleCue(0, 2000, "Hola")
        assertTrue(CaptionLayout.cueFitsWidth(cue, style, 1080, 900))
        assertFalse(CaptionLayout.cueFitsWidth(cue, style, 1080, 50))
        assertEquals(60.0, CaptionLayout.cueHeightPx(cue, style, 1080), 0.01)
    }

    @Test
    fun `karaoke word timings`() {
        val cue = SubtitleCue(1000, 3000, "Hola mundo cruel")
        val words = Karaoke.wordTimings(cue)
        assertEquals(3, words.size)
        assertEquals(1000, words.first().startMs)
        assertEquals(3000, words.last().endMs)
        assertTrue(words.zipWithNext().all { (a, b) -> a.endMs <= b.startMs + 1 })
        val ass = Karaoke.assPayload(cue)
        assertTrue(ass.contains("{\\k"))
        assertTrue(ass.contains("Hola"))
        val vtt = Karaoke.vttPayload(cue)
        assertTrue(vtt.contains("Hola <00:00:"))
        assertNotNull(Karaoke.wordAt(cue, 1100))
        assertNull(Karaoke.wordAt(cue, 5000))
    }

    @Test
    fun `karaoke respects lines`() {
        val cue = SubtitleCue(0, 4000, "Primera línea\nSegunda línea")
        val words = Karaoke.wordTimings(cue)
        assertEquals(listOf(0, 0, 1, 1), words.map { it.lineIndex })
        assertTrue(Karaoke.assPayload(cue).contains("\\N"))
    }
}
