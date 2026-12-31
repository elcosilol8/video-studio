package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs

class DirectorDesignTest {
    @Test
    fun planShotsFromBeats() {
        val beats =
            listOf(
                ScriptBeat("hook", BeatKind.HOOK, "Esto cambia todo", 0.0, 2.0, 0.9, false),
                ScriptBeat("problem", BeatKind.PROBLEM, "El problema es este", 2.0, 4.0, 0.4, false),
                ScriptBeat("explain", BeatKind.EXPLANATION, "Funciona asi paso a paso con calma", 6.0, 8.0, 0.5, true),
                ScriptBeat("payoff", BeatKind.PAYOFF, "Y listo", 14.0, 2.0, 0.85, false),
                ScriptBeat("cta", BeatKind.CALL_TO_ACTION, "Probalo hoy", 16.0, 2.0, 0.7, false),
            )
        val shotList = planShots(beats)
        assertTrue(shotList.shots.size >= 5)
        assertEquals(18.0, shotList.totalDurationSeconds, 1e-9)
        assertTrue(shotList.shots.all { it.durationSeconds <= 4.0 + 1e-9 })
        assertNotNull(shotList.shotAt(1.0))
        assertEquals("grab-attention", shotList.shots.first().characterIntent)
        val pacing = analyzePacing(shotList, beats)
        assertTrue(pacing.score >= 50)
    }

    @Test
    fun pacingWarnings() {
        val beats =
            listOf(
                ScriptBeat("slow", BeatKind.EXPLANATION, "una sola palabra", 0.0, 20.0, 0.3, false),
            )
        val shotList = planShots(beats, DirectorStyle(maxShotSeconds = 20.0))
        val pacing = analyzePacing(shotList, beats)
        assertTrue(pacing.warnings.any { it.contains("HOOK") })
        assertTrue(pacing.score < 80)
    }

    @Test
    fun cameraMovesArePure() {
        val shot =
            Shot(
                "shot-1",
                "beat-1",
                "hook-close-push",
                ShotScale.CLOSE_UP,
                CameraMove.PUSH_IN,
                Framing(0.5, 0.45, 0.62, 0.08, 0.12),
                0.0,
                2.0,
                "grab-attention",
                "none",
            )
        assertEquals(1.0, cameraStateAt(shot, 0.0).zoom, 1e-9)
        assertTrue(cameraStateAt(shot, 2.0).zoom > 1.1)
        assertEquals(cameraStateAt(shot, 1.0), cameraStateAt(shot, 1.0))
        val handheld = shot.copy(move = CameraMove.HANDHELD)
        assertEquals(cameraStateAt(handheld, 1.0, seed = 5), cameraStateAt(handheld, 1.0, seed = 5))
    }

    @Test
    fun continuityChecks() {
        val framing = Framing(0.5, 0.45, 0.7, 0.08, 0.12)
        val shots =
            listOf(
                Shot("s1", "b1", "x", ShotScale.MEDIUM, CameraMove.STATIC, framing, 0.0, 2.0, "explain", "none"),
                Shot("s2", "b2", "x", ShotScale.MEDIUM, CameraMove.STATIC, framing, 3.0, 2.0, "explain", "cut"),
            )
        val problems = continuityProblems(ShotList(shots, 5.0))
        assertTrue(problems.any { it.contains("repeat") })
        assertTrue(problems.any { it.contains("gap") })
    }

    @Test
    fun colorScience() {
        assertEquals(21.0, RgbColor.BLACK.contrastRatio(RgbColor.WHITE), 0.1)
        assertEquals(1.0, RgbColor.WHITE.contrastRatio(RgbColor.WHITE), 1e-9)
        assertEquals("#FFC300", RgbColor.parseHex("#FFC300").toHex())
        assertEquals("#FF0000", RgbColor.parseHex("#F00").toHex())
        val hsl = RgbColor.parseHex("#4CC9F0").toHsl()
        val roundTrip = hsl.toRgb()
        assertTrue(abs(roundTrip.red - 0x4C) <= 1)
        assertTrue(abs(roundTrip.green - 0xC9) <= 1)
        assertTrue(abs(roundTrip.blue - 0xF0) <= 1)
    }

    @Test
    fun contrastEnsuring() {
        val fixed = ensureContrast(RgbColor.parseHex("#777777"), RgbColor.WHITE, 4.5)
        assertTrue(fixed.contrastRatio(RgbColor.WHITE) >= 4.5)
        assertEquals(ContrastLevel.AAA, contrastLevel(8.0, largeText = false))
        assertEquals(ContrastLevel.FAIL, contrastLevel(2.0, largeText = false))
        assertEquals(ContrastLevel.AA_LARGE, contrastLevel(3.5, largeText = true))
    }

    @Test
    fun harmonyAndTonal() {
        val seed = RgbColor.parseHex("#4CC9F0")
        assertEquals(2, harmonyPalette(seed, ColorHarmony.COMPLEMENTARY).size)
        assertEquals(3, harmonyPalette(seed, ColorHarmony.TRIADIC).size)
        assertEquals(9, tonalScale(seed).size)
        val tones = tonalScale(seed)
        assertTrue(tones.first().relativeLuminance() < tones.last().relativeLuminance())
    }

    @Test
    fun tokenResolutionAndValidation() {
        val tokens = DefaultDesignTokens.tokenSet()
        assertEquals("#4CC9F0", tokens.resolve("color.action.primary"))
        assertEquals(16.0, tokens.resolveDimension("spacing.md"), 1e-9)
        assertTrue(tokens.validate().isEmpty())
        val light = DefaultDesignTokens.lightTokenSet()
        assertEquals("#F7F9FC", light.resolve("color.surface.background"))
        assertEquals("#4CC9F0", light.resolve("color.action.primary"))
        val cyclic =
            TokenSet(
                listOf(
                    DesignToken("a", TokenKind.COLOR, "{b}"),
                    DesignToken("b", TokenKind.COLOR, "{a}"),
                ),
            )
        assertTrue(cyclic.validate().isNotEmpty())
        assertThrows(PlatformException::class.java) { cyclic.resolve("a") }
    }

    @Test
    fun typeAndSpacingScales() {
        val scale = modularTypeScale(16.0, 1.25, listOf("caption", "body", "title", "display"))
        assertEquals(16.0, scale.first { it.name == "body" }.sizeSp, 0.1)
        assertTrue(scale.zipWithNext().all { (a, b) -> b.sizeSp > a.sizeSp })
        assertEquals(listOf(0.0, 4.0, 8.0, 12.0), spacingScale(4.0, listOf(0, 1, 2, 3)))
        assertEquals(16.0, snapToGrid(15.0, 4.0), 1e-9)
    }

    @Test
    fun designCheckFindsProblems() {
        val canvas = DesignCanvas(360.0, 640.0, "#0A1128")
        val bad =
            listOf(
                DesignElement("t1", "text", 16.0, 100.0, 200.0, 40.0, "#334155", "#0A1128", 10.0, 400, "texto ilegible", null, false),
                DesignElement("b1", "button-primary", 16.0, 200.0, 30.0, 30.0, "#FFFFFF", "#4CC9F0", 14.0, 600, "OK", 8.0, true),
                DesignElement("b2", "button-primary", 16.0, 260.0, 120.0, 48.0, "#FFFFFF", "#4CC9F0", 14.0, 600, "Otro", 8.0, true),
            )
        val report = runDesignCheck(bad, canvas, DefaultDesignTokens.tokenSet())
        assertFalse(report.passed)
        assertTrue(report.findings.any { it.ruleId == "contrast-aa" })
        assertTrue(report.findings.any { it.ruleId == "touch-target-48" })
        assertTrue(report.findings.any { it.ruleId == "one-primary" })
        assertTrue(report.score < 100)
    }

    @Test
    fun designCheckPassesCleanScene() {
        val canvas = DesignCanvas(360.0, 640.0, "#0A1128")
        val clean =
            listOf(
                DesignElement("title", "text", 16.0, 80.0, 280.0, 48.0, "#F5F7FA", "#0A1128", 32.0, 700, "Titulo claro", null, false),
                DesignElement("cta", "button-primary", 16.0, 400.0, 160.0, 52.0, "#06202E", "#4CC9F0", 16.0, 600, "Empezar", 16.0, true),
            )
        val report = runDesignCheck(clean, canvas, DefaultDesignTokens.tokenSet())
        assertTrue(report.passed, report.findings.toString())
        assertTrue(report.score >= 90)
    }

    @Test
    fun compositionChecks() {
        val layout = SceneLayouts.require("presenter-left")
        val elements =
            listOf(
                PlacedElement("title", "title", RectF(0.06, 0.10, 0.74, 0.12), 0.9, isText = true),
                PlacedElement("character", "character", RectF(0.02, 0.24, 0.42, 0.44), 0.7, isText = false),
                PlacedElement("content", "content", RectF(0.46, 0.24, 0.38, 0.40), 1.0, isText = true),
                PlacedElement("captions", "captions", RectF(0.06, 0.68, 0.74, 0.10), 0.6, isText = true),
            )
        val report = checkComposition(layout, elements)
        assertTrue(report.ok, report.problems.toString())
        assertTrue(report.hierarchyScore >= 50)
        val escaping = elements + PlacedElement("bad", "title", RectF(0.9, 0.1, 0.3, 0.1), 0.5, isText = true)
        assertFalse(checkComposition(layout, escaping).ok)
    }

    @Test
    fun rectAndLayoutHelpers() {
        val region = RectF(0.0, 0.0, 1.0, 0.5)
        val fitted = fitInside(region, contentAspect = 1.0)
        assertEquals(0.5, fitted.width, 1e-9)
        assertEquals(0.5, fitted.height, 1e-9)
        val filled = fillRegion(region, contentAspect = 1.0)
        assertEquals(1.0, filled.width, 1e-9)
        val rows = stackRows(RectF(0.0, 0.0, 1.0, 1.0), count = 4, gapFraction = 0.0)
        assertEquals(4, rows.size)
        assertEquals(0.25, rows[0].height, 1e-9)
        val columns = splitColumns(RectF(0.0, 0.0, 1.0, 1.0), count = 2, gapFraction = 0.1)
        assertEquals(0.45, columns[0].width, 1e-9)
    }
}
