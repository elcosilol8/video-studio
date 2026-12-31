package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class ColorTest {
    @Test
    public fun `parses long and short hex with or without hash`() {
        assertEquals(RgbColor(10, 17, 40), RgbColor.parse("#0A1128"))
        assertEquals(RgbColor(255, 195, 0), RgbColor.parse("FFC300"))
        assertEquals(RgbColor(255, 170, 0), RgbColor.parse("#fa0"))
        assertEquals("#0A1128", RgbColor(10, 17, 40).toHex())
    }

    @Test
    public fun `rejects malformed hex instead of guessing`() {
        assertNull(RgbColor.parseOrNull("#12"))
        assertNull(RgbColor.parseOrNull("#GGGGGG"))
        assertNull(RgbColor.parseOrNull(""))
        assertNull(RgbColor.parseOrNull("red"))
        assertThrows(IllegalArgumentException::class.java) { RgbColor.parse("#12345") }
    }

    @Test
    public fun `channels are range checked`() {
        assertThrows(IllegalArgumentException::class.java) { RgbColor(256, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { RgbColor(0, -1, 0) }
    }

    @Test
    public fun `wcag contrast black on white is 21 to 1`() {
        assertEquals(21.0, RgbColor.BLACK.contrastRatio(RgbColor.WHITE), 0.01)
        assertEquals(21.0, RgbColor.WHITE.contrastRatio(RgbColor.BLACK), 0.01)
        assertEquals(1.0, RgbColor.WHITE.contrastRatio(RgbColor.WHITE), 0.001)
    }

    @Test
    public fun `known mid gray contrast matches wcag reference`() {
        // #767676 on white is the classic 4.54:1 boundary gray.
        val ratio = RgbColor.parse("#767676").contrastRatio(RgbColor.WHITE)
        assertEquals(4.54, ratio, 0.02)
        assertTrue(RgbColor.parse("#777777").contrastRatio(RgbColor.WHITE) < 4.5)
    }

    @Test
    public fun `luminance is monotonic with lightness`() {
        val dark = RgbColor.parse("#0A1128").relativeLuminance()
        val mid = RgbColor.parse("#5A6B8C").relativeLuminance()
        val light = RgbColor.parse("#DCE6F5").relativeLuminance()
        assertTrue(dark < mid && mid < light)
        assertEquals(0.0, RgbColor.BLACK.relativeLuminance(), 0.0001)
        assertEquals(1.0, RgbColor.WHITE.relativeLuminance(), 0.0001)
    }

    @Test
    public fun `hsl round trip preserves color`() {
        for (hex in listOf("#FFC300", "#0A1128", "#4CC9F0", "#808080", "#FF0000")) {
            val color = RgbColor.parse(hex)
            val back = RgbColor.fromHsl(color.toHsl())
            assertTrue(color.distanceTo(back) <= 2.0, "$hex round-tripped to ${back.toHex()}")
        }
    }

    @Test
    public fun `hue of primaries and violet blue band`() {
        assertEquals(0.0, RgbColor.parse("#FF0000").toHsl().hueDegrees, 0.5)
        assertEquals(120.0, RgbColor.parse("#00FF00").toHsl().hueDegrees, 0.5)
        assertEquals(240.0, RgbColor.parse("#0000FF").toHsl().hueDegrees, 0.5)
        val violet = RgbColor.parse("#7C3AED").toHsl().hueDegrees
        assertTrue(violet in GradientSpec.VIOLET_BLUE_MIN_HUE..GradientSpec.VIOLET_BLUE_MAX_HUE)
    }

    @Test
    public fun `neutral detection separates grays from accents`() {
        assertTrue(RgbColor.parse("#8A8A8A").isNeutral())
        assertTrue(RgbColor.parse("#33363D").isNeutral())
        assertFalse(RgbColor.parse("#FFC300").isNeutral())
        assertFalse(RgbColor.parse("#4CC9F0").isNeutral())
    }

    @Test
    public fun `asNeutral caps saturation keeping lightness`() {
        val capped = RgbColor.parse("#0A1128").blend(RgbColor.WHITE, 0.25).asNeutral()
        assertTrue(capped.isNeutral())
        assertTrue(capped.toHsl().saturation <= 0.081)
    }

    @Test
    public fun `blend endpoints and midpoint`() {
        assertEquals(RgbColor.BLACK, RgbColor.BLACK.blend(RgbColor.WHITE, 0.0))
        assertEquals(RgbColor.WHITE, RgbColor.BLACK.blend(RgbColor.WHITE, 1.0))
        assertEquals(RgbColor(128, 128, 128), RgbColor.BLACK.blend(RgbColor.WHITE, 0.5))
        assertThrows(IllegalArgumentException::class.java) {
            RgbColor.BLACK.blend(RgbColor.WHITE, 1.5)
        }
    }

    @Test
    public fun `saturation factor moves toward and away from gray`() {
        val accent = RgbColor.parse("#FFC300")
        val quieter = accent.withSaturationFactor(0.4)
        assertTrue(quieter.toHsl().saturation < accent.toHsl().saturation)
        val gray = accent.withSaturationFactor(0.0)
        assertTrue(gray.isNeutral())
        assertEquals(accent.toHsl().lightness, gray.toHsl().lightness, 0.02)
    }

    @Test
    public fun `hue distance wraps around zero`() {
        val red = RgbColor.parse("#FF0000")
        val orangeRed = RgbColor.fromHsl(Hsl(350.0, 1.0, 0.5))
        assertEquals(10.0, red.hueDistanceTo(orangeRed), 1.0)
        assertEquals(180.0, red.hueDistanceTo(RgbColor.parse("#00FFFF")), 1.0)
    }

    @Test
    public fun `violet blue gradient detection`() {
        val slop =
            GradientSpec(
                listOf(RgbColor.parse("#7C3AED"), RgbColor.parse("#2563EB")),
            )
        assertTrue(slop.isVioletBlue())
        val warm =
            GradientSpec(
                listOf(RgbColor.parse("#FFC300"), RgbColor.parse("#FF6B35")),
            )
        assertFalse(warm.isVioletBlue())
        val grayRamp = GradientSpec(listOf(RgbColor.parse("#222222"), RgbColor.parse("#888888")))
        assertFalse(grayRamp.isVioletBlue())
        val violetToGray =
            GradientSpec(
                listOf(RgbColor.parse("#7C3AED"), RgbColor.parse("#888888")),
            )
        assertTrue(violetToGray.isVioletBlue())
    }

    @Test
    public fun `gradient needs two stops and averages`() {
        assertThrows(IllegalArgumentException::class.java) {
            GradientSpec(listOf(RgbColor.BLACK))
        }
        val gradient = GradientSpec(listOf(RgbColor.BLACK, RgbColor.WHITE))
        assertEquals(RgbColor(127, 127, 127), gradient.averageColor())
    }

    @Test
    public fun `adjustForContrast leaves passing colors alone`() {
        val ink = RgbColor.WHITE
        val background = RgbColor.parse("#0A1128")
        assertEquals(ink, adjustForContrast(ink, background, 4.5))
    }

    @Test
    public fun `adjustForContrast fixes failing color minimally`() {
        val background = RgbColor.WHITE
        val failing = RgbColor.parse("#AAAAAA")
        assertTrue(failing.contrastRatio(background) < 4.5)
        val fixed = adjustForContrast(failing, background, 4.5)
        assertNotNull(fixed)
        assertTrue(fixed!!.contrastRatio(background) >= 4.5)
        // Minimal: one step back toward the original should fail again.
        val steppedBack = fixed.blend(failing, 0.08)
        assertTrue(steppedBack.contrastRatio(background) < 4.6)
    }

    @Test
    public fun `adjustForContrast returns null when impossible`() {
        val midGround = RgbColor.parse("#808080")
        assertNull(adjustForContrast(RgbColor.parse("#7F7F7F"), midGround, 21.0))
    }

    @Test
    public fun `adjustForContrast can lighten against dark ground`() {
        val background = RgbColor.parse("#0A1128")
        val dim = RgbColor.parse("#33415E")
        val fixed = adjustForContrast(dim, background, 4.5)
        assertNotNull(fixed)
        assertTrue(fixed!!.contrastRatio(background) >= 4.5)
        assertTrue(fixed.relativeLuminance() > dim.relativeLuminance())
    }

    @Test
    public fun `ratio formatting is stable`() {
        assertEquals("21.00:1", formatRatio(21.0))
        assertEquals("4.50:1", formatRatio(4.5))
        assertEquals("3.07:1", formatRatio(3.0712))
    }
}
