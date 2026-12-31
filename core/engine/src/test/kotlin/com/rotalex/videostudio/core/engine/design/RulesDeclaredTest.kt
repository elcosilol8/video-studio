package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class RulesDeclaredTest {
    private fun findings(
        rule: RuleId,
        design: VideoDesign,
        context: AccountContext = Fixtures.context(),
    ): List<Finding> = Fixtures.findingsFor(rule, design, context, measurements = null)

    @Test
    public fun `clean design passes every declared rule`() {
        val report = Fixtures.check(measurements = null)
        for (rule in RuleId.DECLARED) {
            val result = report.resultFor(rule)!!
            assertEquals(FindingStatus.PASS, result.status, "${rule.code}: ${result.detailSummary()}")
        }
        assertEquals(0, report.exitCode)
    }

    // D-01 -----------------------------------------------------------------

    @Test
    public fun `d01 missing idea fails`() {
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(idea = null)))
        val findings = findings(RuleId.D01, design)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.detail.contains("no idea") })
    }

    @Test
    public fun `d01 missing proof beat fails`() {
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(proofBeat = "  ")))
        val findings = findings(RuleId.D01, design)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.detail.contains("proof beat") })
    }

    @Test
    public fun `d01 two ideas in one scene warns`() {
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(idea = "Empezar hoy y también planificar la semana")),
            )
        val findings = findings(RuleId.D01, design)
        assertTrue(findings.any { it.status == FindingStatus.WARN })
        assertTrue(findings.none { it.status == FindingStatus.FAIL })
    }

    @Test
    public fun `d01 each scene is judged on its own declaration`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(id = "s1"),
                        Fixtures.scene(id = "s2", idea = null, proofBeat = null),
                    ),
            )
        val findings = findings(RuleId.D01, design)
        assertEquals(2, findings.count { it.status == FindingStatus.FAIL })
        assertTrue(findings.all { it.sceneId == "s2" })
    }

    // D-02 -----------------------------------------------------------------

    @Test
    public fun `d02 second accent warns with names`() {
        val palette =
            Palette(
                Fixtures.palette().colors +
                    PaletteColor(
                        "accent-2",
                        RgbColor.parse("#4CC9F0"),
                        ColorRole.ACCENT,
                    ),
            )
        val design = Fixtures.design(palette = palette)
        val findings = findings(RuleId.D02, design)
        assertTrue(
            findings.any {
                it.status == FindingStatus.WARN && it.measured == "2 accents"
            },
        )
    }

    @Test
    public fun `d02 second accent fails when account bans it`() {
        val context =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = null,
                designMarkdown = "## Bans\n- second-accent",
            )
        val palette =
            Palette(
                Fixtures.palette().colors +
                    PaletteColor(
                        "accent-2",
                        RgbColor.parse("#4CC9F0"),
                        ColorRole.ACCENT,
                    ),
            )
        val findings = findings(RuleId.D02, Fixtures.design(palette = palette), context)
        assertTrue(findings.any { it.status == FindingStatus.FAIL })
    }

    @Test
    public fun `d02 saturated extra color counts as second accent`() {
        val palette =
            Palette(
                Fixtures.palette().colors +
                    PaletteColor(
                        "highlight",
                        RgbColor.parse("#FF3D81"),
                        ColorRole.EXTRA,
                    ),
            )
        val findings = findings(RuleId.D02, Fixtures.design(palette = palette))
        assertTrue(findings.any { it.elementId == "highlight" && it.status == FindingStatus.WARN })
    }

    @Test
    public fun `d02 saturated neutral is called out`() {
        val palette =
            Palette(
                listOf(
                    PaletteColor("background", Fixtures.background, ColorRole.BACKGROUND),
                    PaletteColor("ink", Fixtures.ink, ColorRole.INK),
                    PaletteColor("accent", Fixtures.accent, ColorRole.ACCENT),
                    PaletteColor("neutral-1", RgbColor.parse("#3D5AFE"), ColorRole.NEUTRAL),
                ),
            )
        val findings = findings(RuleId.D02, Fixtures.design(palette = palette))
        assertTrue(findings.any { it.elementId == "neutral-1" })
    }

    @Test
    public fun `d02 banned palette color fails`() {
        val context =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = null,
                designMarkdown = "## Bans\n- color: #FFC300",
            )
        val findings = findings(RuleId.D02, Fixtures.design(), context)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.elementId == "accent" })
    }

    @Test
    public fun `d02 accent drift from design md warns`() {
        val palette = Palette.of(Fixtures.background, Fixtures.ink, RgbColor.parse("#00E676"))
        val findings = findings(RuleId.D02, Fixtures.design(palette = palette))
        assertTrue(findings.any { it.detail.contains("drifts") })
    }

    // D-03 -----------------------------------------------------------------

    @Test
    public fun `d03 gradient text fails`() {
        val gradientText =
            Fixtures.displayText(
                gradient =
                    GradientSpec(
                        listOf(RgbColor.parse("#FFC300"), RgbColor.parse("#FF6B35")),
                    ),
            )
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(texts = listOf(gradientText, Fixtures.supportText()))),
            )
        val findings = findings(RuleId.D03, design)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.elementId == "title" })
    }

    @Test
    public fun `d03 violet blue background gradient fails`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            background =
                                BackgroundSpec(
                                    kind = BackgroundKind.GRADIENT,
                                    gradient =
                                        GradientSpec(
                                            listOf(RgbColor.parse("#7C3AED"), RgbColor.parse("#2563EB")),
                                        ),
                                ),
                        ),
                    ),
            )
        val findings = findings(RuleId.D03, design)
        assertTrue(findings.any { it.status == FindingStatus.FAIL })
    }

    @Test
    public fun `d03 warm gradient background passes without ban`() {
        val context = AccountContext.defaults("hazlo-ahora")
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            background =
                                BackgroundSpec(
                                    kind = BackgroundKind.GRADIENT,
                                    gradient =
                                        GradientSpec(
                                            listOf(RgbColor.parse("#1A0F0A"), RgbColor.parse("#3A1F10")),
                                        ),
                                ),
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D03, design, context).isEmpty())
    }

    // D-04 -----------------------------------------------------------------

    @Test
    public fun `d04 nested cards fail with depth`() {
        val containers =
            ContainerNode(
                id = "root",
                kind = ContainerKind.SCENE_ROOT,
                children =
                    listOf(
                        ContainerNode(
                            id = "outer",
                            kind = ContainerKind.CARD,
                            children =
                                listOf(
                                    ContainerNode(id = "inner", kind = ContainerKind.CARD),
                                ),
                        ),
                    ),
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(containers = containers)))
        val findings = findings(RuleId.D04, design)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.measured == "card depth 2" })
        assertTrue(findings.any { it.elementId == "outer" })
    }

    @Test
    public fun `d04 icon tile above title fails`() {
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
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(containers = containers)))
        val findings = findings(RuleId.D04, design)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.elementId == "tile" })
    }

    @Test
    public fun `d04 single card with group inside passes`() {
        val containers =
            ContainerNode(
                id = "root",
                kind = ContainerKind.SCENE_ROOT,
                children =
                    listOf(
                        ContainerNode(
                            id = "card",
                            kind = ContainerKind.CARD,
                            children = listOf(ContainerNode(id = "group", kind = ContainerKind.GROUP)),
                        ),
                    ),
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(containers = containers)))
        assertTrue(findings(RuleId.D04, design).isEmpty())
    }

    // D-05 -----------------------------------------------------------------

    @Test
    public fun `d05 kicker fails under account ban and warns without`() {
        val kicker =
            TextElement(
                id = "kicker",
                role = TextRole.KICKER,
                text = "PRODUCTIVIDAD",
                fontFamily = "Archivo",
                sizePx = 28,
                color = Fixtures.accent,
                uppercase = true,
                letterSpacingEm = 0.18,
            )
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(texts = listOf(kicker, Fixtures.displayText(), Fixtures.supportText())),
                    ),
            )
        assertTrue(findings(RuleId.D05, design).any { it.status == FindingStatus.FAIL })
        val noBan = AccountContext.defaults("hazlo-ahora")
        assertTrue(findings(RuleId.D05, design, noBan).any { it.status == FindingStatus.WARN })
    }

    @Test
    public fun `d05 decorative number warns`() {
        val number =
            TextElement(
                id = "num",
                role = TextRole.DECORATIVE_NUMBER,
                text = "01",
                fontFamily = "Archivo",
                sizePx = 64,
                color = Fixtures.supportInk,
            )
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(texts = listOf(number, Fixtures.displayText(), Fixtures.supportText())),
                    ),
            )
        assertTrue(findings(RuleId.D05, design).any { it.elementId == "num" })
    }

    @Test
    public fun `d05 kicker styled label warns`() {
        val label =
            TextElement(
                id = "label",
                role = TextRole.LABEL,
                text = "PASO UNO",
                fontFamily = "Archivo",
                sizePx = 26,
                color = Fixtures.accent,
                uppercase = true,
                letterSpacingEm = 0.2,
            )
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(texts = listOf(label, Fixtures.displayText(), Fixtures.supportText())),
                    ),
            )
        assertTrue(findings(RuleId.D05, design).any { it.detail.contains("kicker") })
    }

    // D-06 -----------------------------------------------------------------

    @Test
    public fun `d06 default display font without reason warns`() {
        val typography = Fixtures.typography().copy(displayFont = "Inter", bodyFont = "Archivo")
        val context = AccountContext.defaults("hazlo-ahora")
        val findings = findings(RuleId.D06, Fixtures.design(typography = typography), context)
        assertTrue(findings.any { it.status == FindingStatus.WARN && it.measured == "Inter" })
    }

    @Test
    public fun `d06 default display font with recorded reason passes`() {
        val typography = Fixtures.typography().copy(displayFont = "Inter", bodyFont = "Archivo")
        val context =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = null,
                designMarkdown =
                    """
                    ## Typography
                    - display: Inter
                    - default-font-reason: data-dense scenes need tabular figures
                    """.trimIndent(),
            )
        assertTrue(findings(RuleId.D06, Fixtures.design(typography = typography), context).isEmpty())
    }

    @Test
    public fun `d06 banned display font fails`() {
        val context =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = null,
                designMarkdown = "## Bans\n- font: Archivo",
            )
        val findings = findings(RuleId.D06, Fixtures.design(), context)
        assertTrue(findings.any { it.status == FindingStatus.FAIL })
    }

    @Test
    public fun `d06 drift from declared display font warns`() {
        val typography = Fixtures.typography().copy(displayFont = "Fraunces")
        val findings = findings(RuleId.D06, Fixtures.design(typography = typography))
        assertTrue(findings.any { it.detail.contains("differs from DESIGN.md") })
    }

    // D-07 -----------------------------------------------------------------

    @Test
    public fun `d07 mono display text fails`() {
        val monoTitle = Fixtures.displayText(fontFamily = "JetBrains Mono")
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(texts = listOf(monoTitle, Fixtures.supportText()))),
            )
        val findings = findings(RuleId.D07, design)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.elementId == "title" })
    }

    @Test
    public fun `d07 mono code and data pass`() {
        val code =
            TextElement(
                id = "code",
                role = TextRole.CODE,
                text = "val x = 3",
                fontFamily = "JetBrains Mono",
                sizePx = 36,
                color = Fixtures.supportInk,
            )
        val data =
            TextElement(
                id = "data",
                role = TextRole.DATA,
                text = "03:00",
                fontFamily = "JetBrains Mono",
                sizePx = 48,
                color = Fixtures.accent,
            )
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(texts = listOf(Fixtures.displayText(), code, data)),
                    ),
            )
        assertTrue(findings(RuleId.D07, design).isEmpty())
    }

    @Test
    public fun `d07 mono label warns as terminal decoration`() {
        val label =
            TextElement(
                id = "label",
                role = TextRole.LABEL,
                text = "SYS.READY",
                fontFamily = "JetBrains Mono",
                sizePx = 26,
                color = Fixtures.supportInk,
            )
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(texts = listOf(label, Fixtures.displayText(), Fixtures.supportText())),
                    ),
            )
        assertTrue(findings(RuleId.D07, design).any { it.status == FindingStatus.WARN })
    }

    // D-08 -----------------------------------------------------------------

    @Test
    public fun `d08 undeclared bounce fails`() {
        val motion =
            MotionSpec(
                easings = listOf(EasingUse(EasingKind.BOUNCE, targetId = "title")),
                authoredMoments = 1,
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(motion = motion)))
        val findings = findings(RuleId.D08, design)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.elementId == "title" })
    }

    @Test
    public fun `d08 declared elastic passes`() {
        val motion =
            MotionSpec(
                easings =
                    listOf(
                        EasingUse(EasingKind.ELASTIC, targetId = "counter", declaredInRecipe = true),
                    ),
                authoredMoments = 1,
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(motion = motion)))
        assertTrue(findings(RuleId.D08, design).isEmpty())
    }

    @Test
    public fun `d08 banned bounce fails even when declared`() {
        val context =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = null,
                designMarkdown = "## Bans\n- bounce",
            )
        val motion =
            MotionSpec(
                easings =
                    listOf(
                        EasingUse(EasingKind.BOUNCE, targetId = "title", declaredInRecipe = true),
                    ),
                authoredMoments = 1,
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(motion = motion)))
        assertTrue(findings(RuleId.D08, design, context).any { it.status == FindingStatus.FAIL })
    }

    @Test
    public fun `d08 extra authored moments warn`() {
        val motion =
            MotionSpec(
                easings = listOf(EasingUse(EasingKind.EXPONENTIAL_OUT, targetId = "title", declaredInRecipe = true)),
                authoredMoments = 3,
            )
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(motion = motion)))
        assertTrue(findings(RuleId.D08, design).any { it.measured == "3 moments" })
    }

    @Test
    public fun `d08 long linear entrance warns and still scene warns`() {
        val linear =
            MotionSpec(
                easings = listOf(EasingUse(EasingKind.LINEAR, targetId = "title", durationMs = 900)),
                authoredMoments = 1,
            )
        val linearDesign = Fixtures.design(scenes = listOf(Fixtures.scene(motion = linear)))
        assertTrue(findings(RuleId.D08, linearDesign).any { it.detail.contains("linear") })

        val still = MotionSpec(easings = emptyList(), authoredMoments = 0)
        val stillDesign = Fixtures.design(scenes = listOf(Fixtures.scene(motion = still)))
        assertTrue(findings(RuleId.D08, stillDesign).any { it.detail.contains("no declared motion") })
    }

    // D-09 -----------------------------------------------------------------

    @Test
    public fun `d09 second display phrase and support line warn`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            texts =
                                listOf(
                                    Fixtures.displayText(),
                                    Fixtures.displayText(id = "title-2", text = "Y después descansá"),
                                    Fixtures.supportText(),
                                    Fixtures.supportText(id = "support-2", text = "Sin culpa y sin apuro"),
                                ),
                        ),
                    ),
            )
        val findings = findings(RuleId.D09, design)
        assertTrue(findings.any { it.measured == "2 display phrases" })
        assertTrue(findings.any { it.measured == "2 support lines" })
    }

    @Test
    public fun `d09 long display phrase warns`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            texts =
                                listOf(
                                    Fixtures.displayText(
                                        text = "Una frase larguísima que ya no funciona como titular de escena",
                                    ),
                                    Fixtures.supportText(),
                                ),
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D09, design).any { it.detail.contains("words") })
    }

    @Test
    public fun `d09 scene without display or hook warns`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            hookText = null,
                            texts = listOf(Fixtures.supportText()),
                            containers = ContainerNode(id = "root", kind = ContainerKind.SCENE_ROOT),
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D09, design).any { it.detail.contains("nowhere to land") })
    }

    // D-14 declared --------------------------------------------------------

    @Test
    public fun `d14 decorative grid warns`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            background = BackgroundSpec(kind = BackgroundKind.GRID_DECORATIVE, gridCellPx = 48),
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D14, design).any { it.status == FindingStatus.WARN })
    }

    @Test
    public fun `d14 declared measurement grid passes`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            background =
                                BackgroundSpec(
                                    kind = BackgroundKind.GRID_MEASUREMENT,
                                    gridDeclaredAsMeasurement = true,
                                    gridCellPx = 48,
                                ),
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D14, design).isEmpty())
    }

    @Test
    public fun `d14 measurement claim without cell size still warns`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            background =
                                BackgroundSpec(
                                    kind = BackgroundKind.GRID_MEASUREMENT,
                                    gridDeclaredAsMeasurement = true,
                                    gridCellPx = 0,
                                ),
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D14, design).any { it.status == FindingStatus.WARN })
    }

    @Test
    public fun `d14 decorative grid fails under account ban`() {
        val context =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = null,
                designMarkdown = "## Bans\n- decorative-grid",
            )
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            background = BackgroundSpec(kind = BackgroundKind.GRID_DECORATIVE, gridCellPx = 48),
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D14, design, context).any { it.status == FindingStatus.FAIL })
    }
}
