package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class ModelTest {
    @Test
    public fun `rect geometry and clamping`() {
        val safe = CanvasSpec.VERTICAL_9_16.safeRect()
        assertEquals(Rect(48, 220, 984, 1280), safe)
        assertTrue(Rect(80, 1320, 920, 180).isInside(safe))
        assertFalse(Rect(80, 1600, 920, 180).isInside(safe))
        val clamped = Rect(80, 1600, 920, 180).clampedInside(safe)
        assertEquals(1320, clamped.y)
        assertTrue(clamped.isInside(safe))
        assertEquals(100 * 100, Rect(0, 0, 200, 200).overlapArea(Rect(100, 100, 200, 200)))
        assertEquals(0, Rect(0, 0, 10, 10).overlapArea(Rect(50, 50, 10, 10)))
        assertEquals(Rect(40, 660, 460, 90), Rect(80, 1320, 920, 180).scaled(0.5, 0.5))
    }

    @Test
    public fun `canvas presets carry their safe zones`() {
        assertEquals(220, CanvasSpec.VERTICAL_9_16.safeTopPx)
        assertEquals(420, CanvasSpec.VERTICAL_9_16.safeBottomPx)
        assertEquals(1080, CanvasSpec.SQUARE_1_1.height)
        assertEquals(1920, CanvasSpec.HORIZONTAL_16_9.width)
        assertThrows(IllegalArgumentException::class.java) {
            CanvasSpec(width = 100, height = 100, safeTopPx = 60, safeBottomPx = 60)
        }
    }

    @Test
    public fun `palette of derives background ink accent and neutrals`() {
        val palette = Fixtures.palette()
        assertEquals(Fixtures.background, palette.background()!!.color)
        assertEquals(Fixtures.ink, palette.ink()!!.color)
        assertEquals(1, palette.accents().size)
        assertEquals(3, palette.neutrals().size)
        assertTrue(palette.neutrals().all { it.color.isNeutral() })
        assertEquals("accent", palette.colorNamed("ACCENT")!!.name)
        assertNull(palette.colorNamed("missing"))
    }

    @Test
    public fun `container depth and flatten`() {
        val root =
            ContainerNode(
                id = "root",
                kind = ContainerKind.SCENE_ROOT,
                children =
                    listOf(
                        ContainerNode(
                            id = "card",
                            kind = ContainerKind.CARD,
                            children =
                                listOf(
                                    ContainerNode(
                                        id = "group",
                                        kind = ContainerKind.GROUP,
                                        children =
                                            listOf(
                                                ContainerNode(id = "inner", kind = ContainerKind.CARD),
                                            ),
                                    ),
                                ),
                        ),
                    ),
            )
        assertEquals(2, root.maxCardDepth())
        assertTrue(root.hasNestedCards())
        assertEquals(4, root.flatten().size)
        assertEquals(2, root.findAll(ContainerKind.CARD).size)
        val flattened = flattenCards(root)
        assertEquals(1, flattened.maxCardDepth())
        assertEquals(4, flattened.flatten().size)
    }

    @Test
    public fun `easing names parse from recipe spellings`() {
        assertEquals(EasingKind.EXPONENTIAL_OUT, EasingKind.parseOrNull("exponential-out"))
        assertEquals(EasingKind.EXPONENTIAL_OUT, EasingKind.parseOrNull("ease-out-expo"))
        assertEquals(EasingKind.BOUNCE, EasingKind.parseOrNull("bounce"))
        assertEquals(EasingKind.BACK, EasingKind.parseOrNull("ease-out-back"))
        assertNull(EasingKind.parseOrNull("wobble"))
        assertTrue(EasingKind.BOUNCE.isOvershooting)
        assertFalse(EasingKind.EXPONENTIAL_OUT.isOvershooting)
    }

    @Test
    public fun `model invariants reject nonsense`() {
        assertThrows(IllegalArgumentException::class.java) {
            Fixtures.scene(durationMs = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Typography("A", "B", "C", displaySizePx = 0, supportSizePx = 40, captionSizePx = 52)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackgroundSpec(kind = BackgroundKind.GRADIENT, gradient = null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CaptionSpec(sizePx = 52, band = Rect(0, 0, 10, 10), maxLines = 9)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrameSnapshot(timeMs = 0, sceneId = "s1", meanLuma = 1.5)
        }
    }

    @Test
    public fun `validate design catches dangling references`() {
        val containers =
            ContainerNode(
                id = "root",
                kind = ContainerKind.SCENE_ROOT,
                children =
                    listOf(
                        ContainerNode(
                            id = "card",
                            kind = ContainerKind.CARD,
                            textIds = listOf("ghost"),
                            titleId = "also-ghost",
                        ),
                    ),
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(containers = containers)))
        val problems = validateDesign(design)
        assertTrue(problems.any { it.contains("unknown text 'ghost'") })
        assertTrue(problems.any { it.contains("unknown title 'also-ghost'") })
        assertTrue(validateDesign(Fixtures.design()).isEmpty())
    }

    @Test
    public fun `scene overrides win over video globals`() {
        val scenePalette = Palette.of(RgbColor.BLACK, RgbColor.WHITE, RgbColor.parse("#00E676"))
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(palette = scenePalette)))
        val scene = design.scenes.single()
        assertEquals(scenePalette, scene.effectivePalette(design))
        assertEquals(design.typography, scene.effectiveTypography(design))
    }

    @Test
    public fun `text metrics count words and sentences`() {
        val text = Fixtures.displayText(text = "Una idea. Otra idea más!")
        assertEquals(5, text.wordCount())
        assertEquals(2, text.sentenceCount())
        assertEquals(0, Fixtures.displayText(text = "   ").wordCount())
    }

    @Test
    public fun `rule catalog is complete and stable`() {
        assertEquals(14, RuleId.entries.size)
        assertEquals("D-01", RuleId.D01.code)
        assertEquals("D-14", RuleId.D14.code)
        assertEquals(RuleId.D07, RuleId.fromCode("d-07"))
        assertNull(RuleId.fromCode("D-15"))
        assertEquals(10, RuleId.DECLARED.size)
        assertEquals(4, RuleId.MEASURED.size)
    }

    @Test
    public fun `default looking fonts are recognized`() {
        assertTrue(isDefaultLookingFont("Inter"))
        assertTrue(isDefaultLookingFont(" roboto "))
        assertFalse(isDefaultLookingFont("Archivo"))
        assertFalse(isDefaultLookingFont("Fraunces"))
    }

    @Test
    public fun `aggregate precedence fail over warn over waived over pass`() {
        val warn = Finding(RuleId.D02, FindingStatus.WARN, Severity.P2, "w")
        val fail = Finding(RuleId.D02, FindingStatus.FAIL, Severity.P1, "f")
        val waived = Finding(RuleId.D02, FindingStatus.WAIVED, Severity.P2, "x", waiverReason = "r")
        assertEquals(FindingStatus.FAIL, aggregateRule(RuleId.D02, listOf(warn, fail)).status)
        assertEquals(FindingStatus.WARN, aggregateRule(RuleId.D02, listOf(waived, warn)).status)
        assertEquals(FindingStatus.WAIVED, aggregateRule(RuleId.D02, listOf(waived)).status)
        assertEquals(FindingStatus.PASS, aggregateRule(RuleId.D02, emptyList()).status)
        assertEquals(
            FindingStatus.SKIP,
            aggregateRule(RuleId.D02, emptyList(), skipped = true).status,
        )
    }
}
