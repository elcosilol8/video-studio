package com.rotalex.videostudio.core.engine.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VariableFontTest {
    private val font = VariableFont.captionDefault("Inter")

    @Test
    fun `axis quantization snaps to grid`() {
        val wght = VariationAxis.weight() // 100..900 step 25
        assertEquals(400.0, wght.quantize(400.0), 1e-9)
        assertEquals(425.0, wght.quantize(413.0), 1e-9)
        assertEquals(400.0, wght.quantize(412.0), 1e-9)
        assertEquals(100.0, wght.quantize(50.0), 1e-9) // clamp low
        assertEquals(900.0, wght.quantize(2000.0), 1e-9) // clamp high
        assertEquals(33, wght.quantizedPositions)
    }

    @Test
    fun `axis normalization round trips`() {
        val wght = VariationAxis.weight()
        assertEquals(0.0, wght.normalize(400.0), 1e-9)
        assertEquals(-1.0, wght.normalize(100.0), 1e-9)
        assertEquals(1.0, wght.normalize(900.0), 1e-9)
        assertEquals(0.6, wght.normalize(700.0), 1e-9)
        for (value in listOf(100.0, 250.0, 400.0, 625.0, 900.0)) {
            assertEquals(
                value,
                wght.denormalize(wght.normalize(value)),
                1e-9,
            )
        }
    }

    @Test
    fun `registered axes detected`() {
        assertTrue(VariationAxis.weight().isRegistered)
        assertFalse(VariationAxis.grade().isRegistered)
    }

    @Test
    fun `font quantize fills defaults and drops unknown`() {
        val coords = font.quantize(mapOf("wght" to 713.0, "XXXX" to 1.0))
        assertEquals(725.0, coords["wght"]!!, 1e-9)
        assertEquals(100.0, coords["wdth"]!!, 1e-9)
        assertEquals(14.0, coords["opsz"]!!, 1e-9)
        assertFalse(coords.containsKey("XXXX"))
        assertEquals(3, coords.size)
    }

    @Test
    fun `fingerprint is stable and sorted`() {
        val a = font.fingerprint(mapOf("wght" to 700.0, "wdth" to 100.0))
        val b = font.fingerprint(mapOf("wdth" to 100.0, "wght" to 712.0))
        // 712 quantizes to 700, so fingerprints match.
        assertEquals(a, b)
        assertTrue(a.startsWith("Inter|"))
        assertTrue(a.contains("wght=700"))
        val different = font.fingerprint(mapOf("wght" to 800.0))
        assertFalse(a == different)
    }

    @Test
    fun `quantized instance count is product of positions`() {
        val small =
            VariableFont(
                "Test",
                listOf(
                    VariationAxis("wght", 100.0, 400.0, 900.0, 100.0),
                    VariationAxis("wdth", 50.0, 100.0, 200.0, 50.0),
                ),
            )
        // wght: 9 positions, wdth: 4 positions
        assertEquals(36L, small.quantizedInstanceCount())
    }

    @Test
    fun `named instances lookup and nearest`() {
        assertNotNull(font.namedInstance("bold"))
        assertNotNull(font.namedInstance("BOLD"))
        assertNull(font.namedInstance("nope"))
        val nearest = font.nearestNamedInstance(mapOf("wght" to 690.0))
        assertEquals("Bold", nearest?.name)
        val regular = font.nearestNamedInstance(mapOf("wght" to 410.0))
        assertEquals("Regular", regular?.name)
    }

    @Test
    fun `coordinate interpolation quantizes`() {
        val from = mapOf("wght" to 400.0)
        val to = mapOf("wght" to 900.0)
        assertEquals(
            400.0,
            font.interpolateCoordinates(from, to, 0.0)["wght"]!!,
            1e-9,
        )
        assertEquals(
            650.0,
            font.interpolateCoordinates(from, to, 0.5)["wght"]!!,
            1e-9,
        )
        assertEquals(
            900.0,
            font.interpolateCoordinates(from, to, 1.0)["wght"]!!,
            1e-9,
        )
        // t clamps
        assertEquals(
            900.0,
            font.interpolateCoordinates(from, to, 2.0)["wght"]!!,
            1e-9,
        )
    }

    @Test
    fun `animation keyframes deduplicate quantized steps`() {
        val frames =
            font.animationKeyframes(
                mapOf("wght" to 400.0),
                mapOf("wght" to 500.0),
                frames = 60,
            )
        // Step 25 over range 100 => at most 5 distinct instances.
        assertTrue(frames.size <= 5)
        assertEquals(400.0, frames.first()["wght"]!!, 1e-9)
        assertEquals(500.0, frames.last()["wght"]!!, 1e-9)
        // No consecutive duplicates.
        for (i in 1 until frames.size) {
            assertFalse(frames[i] == frames[i - 1])
        }
    }

    @Test
    fun `interpolated metrics blend masters`() {
        val light =
            object : GlyphMetrics {
                override fun advanceEm(codePoint: Int): Double = 0.50

                override fun kernEm(
                    left: Int,
                    right: Int,
                ): Double = -0.02
            }
        val bold =
            object : GlyphMetrics {
                override fun advanceEm(codePoint: Int): Double = 0.60

                override fun kernEm(
                    left: Int,
                    right: Int,
                ): Double = -0.04
            }
        val atMin =
            InterpolatedMetrics(
                font,
                "wght",
                light,
                bold,
                mapOf("wght" to 100.0),
            )
        assertEquals(0.0, atMin.blend, 1e-9)
        assertEquals(0.50, atMin.advanceEm('a'.code), 1e-9)
        val atMax =
            InterpolatedMetrics(
                font,
                "wght",
                light,
                bold,
                mapOf("wght" to 900.0),
            )
        assertEquals(1.0, atMax.blend, 1e-9)
        assertEquals(0.60, atMax.advanceEm('a'.code), 1e-9)
        val mid =
            InterpolatedMetrics(
                font,
                "wght",
                light,
                bold,
                mapOf("wght" to 500.0),
            )
        assertEquals(0.5, mid.blend, 1e-9)
        assertEquals(0.55, mid.advanceEm('a'.code), 1e-9)
        assertEquals(-0.03, mid.kernEm('A'.code, 'V'.code), 1e-9)
    }

    @Test
    fun `synthetic metrics respond to width and weight`() {
        val regular = SyntheticVariableMetrics(font, mapOf("wght" to 400.0))
        val condensed =
            SyntheticVariableMetrics(
                font,
                mapOf("wght" to 400.0, "wdth" to 50.0),
            )
        val bold = SyntheticVariableMetrics(font, mapOf("wght" to 900.0))
        val a = 'a'.code
        assertTrue(condensed.advanceEm(a) < regular.advanceEm(a))
        assertTrue(bold.advanceEm(a) > regular.advanceEm(a))
        // Zero-advance stays zero.
        assertEquals(0.0, regular.advanceEm(0x01), 1e-9)
        assertTrue(regular.fingerprint().contains("wght=400"))
    }

    @Test
    fun `same quantized instance and axis delta`() {
        assertTrue(
            sameQuantizedInstance(
                font,
                mapOf("wght" to 700.0),
                mapOf("wght" to 710.0),
            ),
        )
        assertFalse(
            sameQuantizedInstance(
                font,
                mapOf("wght" to 700.0),
                mapOf("wght" to 800.0),
            ),
        )
        assertEquals(
            100.0,
            maxAxisDelta(mapOf("wght" to 400.0), mapOf("wght" to 500.0)),
            1e-9,
        )
        assertEquals(0.0, maxAxisDelta(emptyMap(), emptyMap()), 1e-9)
    }

    @Test
    fun `axis value formatting`() {
        assertEquals("700", VariableFont.formatAxisValue(700.0))
        assertEquals("72.5", VariableFont.formatAxisValue(72.5))
        assertEquals("-12", VariableFont.formatAxisValue(-12.0))
    }

    @Test
    fun `optical size and slant factories`() {
        val opsz = VariationAxis.opticalSize()
        assertEquals(14.0, opsz.defaultValue, 1e-9)
        val slnt = VariationAxis.slant()
        assertEquals(-12.0, slnt.quantize(-20.0), 1e-9)
        assertEquals(0.0, slnt.quantize(5.0), 1e-9)
        val ital = VariationAxis.italic()
        assertEquals(2, ital.quantizedPositions)
    }
}
