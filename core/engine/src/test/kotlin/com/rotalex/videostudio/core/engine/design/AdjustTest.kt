package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class AdjustTest {
    private fun adjust(
        verb: AdjustVerb,
        design: VideoDesign = Fixtures.design(),
        command: AdjustCommand = AdjustCommand(verb),
    ): AdjustResult = applyAdjust(design, Fixtures.context(), command)

    @Test
    public fun `bolder grows display weight size and accent saturation`() {
        val result = adjust(AdjustVerb.BOLDER)
        assertTrue(result.changed)
        assertTrue(result.design.typography.displaySizePx > Fixtures.typography().displaySizePx)
        assertTrue(result.design.typography.displayWeight > Fixtures.typography().displayWeight)
        val before =
            Fixtures
                .palette()
                .accents()
                .single()
                .color
                .toHsl()
                .saturation
        val after =
            result.design.palette
                .accents()
                .single()
                .color
                .toHsl()
                .saturation
        assertTrue(after >= before)
        val title =
            result.design.scenes
                .single()
                .textsByRole(TextRole.DISPLAY)
                .single()
        assertTrue(title.bold)
        assertEquals(result.design.typography.displaySizePx, title.sizePx)
    }

    @Test
    public fun `bolder does not mutate the input design`() {
        val design = Fixtures.design()
        adjust(AdjustVerb.BOLDER, design)
        assertEquals(100, design.typography.displaySizePx)
    }

    @Test
    public fun `quieter desaturates accent and keeps support contrast legal`() {
        val result = adjust(AdjustVerb.QUIETER)
        val before =
            Fixtures
                .palette()
                .accents()
                .single()
                .color
                .toHsl()
                .saturation
        val after =
            result.design.palette
                .accents()
                .single()
                .color
                .toHsl()
                .saturation
        assertTrue(after < before)
        assertTrue(result.design.typography.displaySizePx < Fixtures.typography().displaySizePx)
        val support =
            result.design.scenes
                .single()
                .textsByRole(TextRole.SUPPORT)
                .single()
        assertTrue(support.color.contrastRatio(Fixtures.background) >= 4.5)
    }

    @Test
    public fun `distill removes kicker gradient text extra accent and nested cards`() {
        val palette =
            Palette(
                Fixtures.palette().colors +
                    PaletteColor(
                        "accent-2",
                        RgbColor.parse("#4CC9F0"),
                        ColorRole.ACCENT,
                    ),
            )
        val kicker =
            TextElement(
                id = "kicker",
                role = TextRole.KICKER,
                text = "PRODUCTIVIDAD",
                fontFamily = "Archivo",
                sizePx = 28,
                color = Fixtures.accent,
            )
        val gradientTitle =
            Fixtures.displayText(
                gradient = GradientSpec(listOf(RgbColor.parse("#FFC300"), RgbColor.parse("#FF6B35"))),
            )
        val containers =
            ContainerNode(
                id = "root",
                kind = ContainerKind.SCENE_ROOT,
                children =
                    listOf(
                        ContainerNode(
                            id = "outer",
                            kind = ContainerKind.CARD,
                            children = listOf(ContainerNode(id = "inner", kind = ContainerKind.CARD)),
                        ),
                    ),
            )
        val design =
            Fixtures.design(
                palette = palette,
                scenes =
                    listOf(
                        Fixtures.scene(
                            texts = listOf(kicker, gradientTitle, Fixtures.supportText()),
                            containers = containers,
                            background = BackgroundSpec(kind = BackgroundKind.GRID_DECORATIVE, gridCellPx = 48),
                        ),
                    ),
            )
        val result = adjust(AdjustVerb.DISTILL, design)
        val scene = result.design.scenes.single()
        assertTrue(scene.texts.none { it.role == TextRole.KICKER })
        assertTrue(scene.texts.all { it.gradient == null })
        assertEquals(
            1,
            result.design.palette
                .accents()
                .size,
        )
        assertEquals(1, scene.containers.maxCardDepth())
        assertEquals(BackgroundKind.SOLID, scene.background.kind)
        // The distilled design passes the rules distill claims to fix.
        val report = Fixtures.check(result.design, measurements = null)
        for (rule in listOf(RuleId.D02, RuleId.D03, RuleId.D04, RuleId.D05, RuleId.D14)) {
            assertEquals(
                FindingStatus.PASS,
                report.resultFor(rule)!!.status,
                "${rule.code}: ${report.resultFor(rule)!!.detailSummary()}",
            )
        }
    }

    @Test
    public fun `distill warns about cut support lines`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            texts =
                                listOf(
                                    Fixtures.displayText(),
                                    Fixtures.supportText(),
                                    Fixtures.supportText(id = "support-2", text = "Otra línea más"),
                                ),
                        ),
                    ),
            )
        val result = adjust(AdjustVerb.DISTILL, design)
        assertEquals(
            1,
            result.design.scenes
                .single()
                .textsByRole(TextRole.SUPPORT)
                .size,
        )
        assertTrue(result.warnings.any { it.contains("support-2") })
    }

    @Test
    public fun `typeset imposes declared faces and modular scale`() {
        val typography =
            Typography(
                displayFont = "Inter",
                bodyFont = "Roboto",
                monoFont = "Courier",
                displaySizePx = 97,
                supportSizePx = 41,
                captionSizePx = 52,
            )
        val monoTitle = Fixtures.displayText(fontFamily = "Courier", sizePx = 97)
        val design =
            Fixtures.design(
                typography = typography,
                scenes = listOf(Fixtures.scene(texts = listOf(monoTitle, Fixtures.supportText()))),
            )
        val result = adjust(AdjustVerb.TYPESET, design)
        assertEquals("Archivo", result.design.typography.displayFont)
        assertEquals("JetBrains Mono", result.design.typography.monoFont)
        val title =
            result.design.scenes
                .single()
                .textsByRole(TextRole.DISPLAY)
                .single()
        assertEquals("Archivo", title.fontFamily)
        assertTrue(title.sizePx in typeScale(52))
        val report = Fixtures.check(result.design, measurements = null)
        assertEquals(FindingStatus.PASS, report.resultFor(RuleId.D06)!!.status)
        assertEquals(FindingStatus.PASS, report.resultFor(RuleId.D07)!!.status)
    }

    @Test
    public fun `type scale is a 1 point 25 modular scale`() {
        val scale = typeScale(52)
        assertEquals(52, scale.first())
        assertTrue(scale.zipWithNext().all { (a, b) -> b > a })
        assertTrue(102 in scale || 101 in scale)
    }

    @Test
    public fun `layout repairs caption geometry and icon tile`() {
        val containers =
            ContainerNode(
                id = "root",
                kind = ContainerKind.SCENE_ROOT,
                children =
                    listOf(
                        ContainerNode(
                            id = "tile",
                            kind = ContainerKind.ICON_TILE,
                            cornerRadiusPx = 20,
                            iconTileAboveTitle = true,
                            titleId = "title",
                        ),
                    ),
            )
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            containers = containers,
                            captions = Fixtures.captions(sizePx = 36, band = Rect(80, 1600, 920, 180)),
                        ),
                    ),
            )
        val result = adjust(AdjustVerb.LAYOUT, design)
        val scene = result.design.scenes.single()
        assertEquals(48, scene.captions!!.sizePx)
        assertTrue(scene.captions.band.isInside(design.canvas.safeRect()))
        assertTrue(scene.containers.flatten().none { it.iconTileAboveTitle })
        val report = Fixtures.check(result.design, measurements = null)
        assertEquals(FindingStatus.PASS, report.resultFor(RuleId.D04)!!.status)
        assertEquals(FindingStatus.PASS, report.resultFor(RuleId.D11)!!.status)
    }

    @Test
    public fun `animate replaces undeclared bounce and caps moments`() {
        val motion =
            MotionSpec(
                easings =
                    listOf(
                        EasingUse(EasingKind.BOUNCE, targetId = "title"),
                        EasingUse(EasingKind.LINEAR, targetId = "support", durationMs = 900),
                    ),
                authoredMoments = 3,
                hasReducedMotionVariant = false,
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(motion = motion)))
        val result = adjust(AdjustVerb.ANIMATE, design)
        val fixed =
            result.design.scenes
                .single()
                .motion
        assertEquals(EasingKind.EXPONENTIAL_OUT, fixed.easings[0].kind)
        assertEquals(EasingKind.CUBIC_OUT, fixed.easings[1].kind)
        assertEquals(1, fixed.authoredMoments)
        assertTrue(fixed.hasReducedMotionVariant)
        val report = Fixtures.check(result.design, measurements = null)
        assertEquals(FindingStatus.PASS, report.resultFor(RuleId.D08)!!.status)
    }

    @Test
    public fun `animate gives a still scene one declared entrance`() {
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(motion = MotionSpec(easings = emptyList(), authoredMoments = 0))),
            )
        val result = adjust(AdjustVerb.ANIMATE, design)
        val motion =
            result.design.scenes
                .single()
                .motion
        assertEquals(1, motion.easings.size)
        assertEquals(EasingKind.EXPONENTIAL_OUT, motion.easings.single().kind)
        assertTrue(motion.easings.single().declaredInRecipe)
    }

    @Test
    public fun `animate keeps declared elastic`() {
        val motion =
            MotionSpec(
                easings = listOf(EasingUse(EasingKind.ELASTIC, targetId = "counter", declaredInRecipe = true)),
                authoredMoments = 1,
                hasReducedMotionVariant = true,
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(motion = motion)))
        val result = adjust(AdjustVerb.ANIMATE, design)
        assertEquals(
            EasingKind.ELASTIC,
            result.design.scenes
                .single()
                .motion.easings
                .single()
                .kind,
        )
    }

    @Test
    public fun `polish rederives neutrals and snaps radii`() {
        val palette =
            Palette(
                listOf(
                    PaletteColor("background", Fixtures.background, ColorRole.BACKGROUND),
                    PaletteColor("ink", Fixtures.ink, ColorRole.INK),
                    PaletteColor("accent", Fixtures.accent, ColorRole.ACCENT),
                    PaletteColor("neutral-1", RgbColor.parse("#FF00FF"), ColorRole.NEUTRAL),
                ),
            )
        val containers =
            ContainerNode(
                id = "root",
                kind = ContainerKind.SCENE_ROOT,
                children =
                    listOf(
                        ContainerNode(id = "card", kind = ContainerKind.CARD, cornerRadiusPx = 19),
                    ),
            )
        val design =
            Fixtures.design(
                palette = palette,
                scenes = listOf(Fixtures.scene(containers = containers)),
            )
        val result = adjust(AdjustVerb.POLISH, design)
        val neutral =
            result.design.palette
                .neutrals()
                .single()
        assertTrue(neutral.color.isNeutral())
        val radius =
            result.design.scenes
                .single()
                .containers
                .flatten()
                .first { it.id == "card" }
                .cornerRadiusPx
        assertEquals(16, radius)
    }

    @Test
    public fun `harden fixes contrast captions and hook`() {
        val dimSupport = Fixtures.supportText(color = RgbColor.parse("#33415E"))
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            hookText = null,
                            texts = listOf(Fixtures.displayText(), dimSupport),
                            captions = Fixtures.captions(sizePx = 36, band = Rect(80, 1600, 920, 180)),
                        ),
                    ),
            )
        val result = adjust(AdjustVerb.HARDEN, design)
        val scene = result.design.scenes.single()
        val support = scene.textsByRole(TextRole.SUPPORT).single()
        assertTrue(support.color.contrastRatio(Fixtures.background) >= 4.5)
        assertEquals(48, scene.captions!!.sizePx)
        assertTrue(scene.captions.band.isInside(design.canvas.safeRect()))
        assertEquals("Hacé esto hoy", scene.hookText)
    }

    @Test
    public fun `harden warns instead of inventing idea or beat`() {
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(idea = null, proofBeat = null)),
            )
        val result = adjust(AdjustVerb.HARDEN, design)
        assertTrue(result.warnings.any { it.contains("no declared idea") })
        assertTrue(result.warnings.any { it.contains("no proof beat") })
        assertEquals(
            null,
            result.design.scenes
                .single()
                .idea,
        )
    }

    @Test
    public fun `adapt to square scales type and clamps captions`() {
        val result =
            applyAdjust(
                Fixtures.design(),
                Fixtures.context(),
                AdjustCommand(AdjustVerb.ADAPT, targetCanvas = CanvasSpec.SQUARE_1_1),
            )
        assertEquals(CanvasSpec.SQUARE_1_1, result.design.canvas)
        assertTrue(result.design.typography.displaySizePx < Fixtures.typography().displaySizePx)
        val scene = result.design.scenes.single()
        assertTrue(scene.captions!!.band.isInside(CanvasSpec.SQUARE_1_1.safeRect()))
        assertTrue(scene.texts.all { it.bounds == null || it.bounds.isInside(CanvasSpec.SQUARE_1_1.safeRect()) })
    }

    @Test
    public fun `adapt to same canvas is a no-op with warning`() {
        val result =
            applyAdjust(
                Fixtures.design(),
                Fixtures.context(),
                AdjustCommand(AdjustVerb.ADAPT, targetCanvas = CanvasSpec.VERTICAL_9_16),
            )
        assertTrue(result.changes.isEmpty())
        assertTrue(result.warnings.isNotEmpty())
    }

    @Test
    public fun `scene scoped adjust touches only that scene`() {
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(id = "s1"), Fixtures.scene(id = "s2")),
            )
        val motion =
            MotionSpec(
                easings = listOf(EasingUse(EasingKind.BOUNCE, targetId = "title")),
                authoredMoments = 1,
            )
        val broken =
            design.copy(
                scenes = design.scenes.map { it.copy(motion = motion) },
            )
        val result =
            applyAdjust(
                broken,
                Fixtures.context(),
                AdjustCommand(AdjustVerb.ANIMATE, sceneId = "s2"),
            )
        assertEquals(
            EasingKind.BOUNCE,
            result.design
                .sceneById("s1")!!
                .motion.easings
                .single()
                .kind,
        )
        assertEquals(
            EasingKind.EXPONENTIAL_OUT,
            result.design
                .sceneById("s2")!!
                .motion.easings
                .single()
                .kind,
        )
    }

    @Test
    public fun `adjust sequence composes verbs and prefixes changes`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            motion =
                                MotionSpec(
                                    easings = listOf(EasingUse(EasingKind.BOUNCE, targetId = "title")),
                                    authoredMoments = 2,
                                ),
                            captions = Fixtures.captions(sizePx = 36),
                        ),
                    ),
            )
        val result =
            applyAdjustSequence(
                design,
                Fixtures.context(),
                listOf(AdjustVerb.ANIMATE, AdjustVerb.LAYOUT, AdjustVerb.POLISH),
            )
        assertTrue(result.changes.any { it.startsWith("animate:") })
        assertTrue(result.changes.any { it.startsWith("layout:") })
        val report = Fixtures.check(result.design, measurements = null)
        assertEquals(FindingStatus.PASS, report.resultFor(RuleId.D08)!!.status)
        assertEquals(FindingStatus.PASS, report.resultFor(RuleId.D11)!!.status)
    }

    @Test
    public fun `every verb runs on the clean design without crashing`() {
        for (verb in AdjustVerb.entries) {
            val result =
                applyAdjust(
                    Fixtures.design(),
                    Fixtures.context(),
                    AdjustCommand(verb, targetCanvas = CanvasSpec.HORIZONTAL_16_9),
                )
            assertEquals(verb, result.verb)
            // Adjusted designs stay structurally valid.
            assertTrue(validateDesign(result.design).isEmpty(), "$verb broke the design")
        }
    }

    @Test
    public fun `verb names parse case insensitively`() {
        assertEquals(AdjustVerb.BOLDER, AdjustVerb.parseOrNull("bolder"))
        assertEquals(AdjustVerb.HARDEN, AdjustVerb.parseOrNull("HARDEN"))
        assertEquals(null, AdjustVerb.parseOrNull("sparkle"))
    }
}
