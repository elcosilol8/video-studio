package com.rotalex.videostudio.core.engine.design

/**
 * Shared fixtures: one clean design that passes every declared rule, plus
 * small builders so each test injects exactly one defect and asserts the
 * exact rule that must catch it.
 */
public object Fixtures {
    public val background: RgbColor = RgbColor.parse("#0A1128")
    public val ink: RgbColor = RgbColor.parse("#FFFFFF")
    public val accent: RgbColor = RgbColor.parse("#FFC300")
    public val supportInk: RgbColor = RgbColor.parse("#DCE6F5")

    public fun palette(): Palette = Palette.of(background, ink, accent)

    public fun typography(): Typography =
        Typography(
            displayFont = "Archivo",
            bodyFont = "Archivo",
            monoFont = "JetBrains Mono",
            displaySizePx = 100,
            supportSizePx = 40,
            captionSizePx = 52,
            displayWeight = 800,
            bodyWeight = 400,
        )

    public fun displayText(
        id: String = "title",
        text: String = "Hacé esto hoy",
        color: RgbColor = ink,
        sizePx: Int = 100,
        fontFamily: String = "Archivo",
        gradient: GradientSpec? = null,
    ): TextElement =
        TextElement(
            id = id,
            role = TextRole.DISPLAY,
            text = text,
            fontFamily = fontFamily,
            sizePx = sizePx,
            color = color,
            gradient = gradient,
            bold = true,
            bounds = Rect(80, 640, 920, 240),
        )

    public fun supportText(
        id: String = "support",
        text: String = "Tres minutos alcanzan",
        color: RgbColor = supportInk,
        fontFamily: String = "Archivo",
    ): TextElement =
        TextElement(
            id = id,
            role = TextRole.SUPPORT,
            text = text,
            fontFamily = fontFamily,
            sizePx = 40,
            color = color,
            bounds = Rect(80, 920, 920, 80),
        )

    public fun captions(
        sizePx: Int = 52,
        band: Rect = Rect(80, 1320, 920, 180),
    ): CaptionSpec =
        CaptionSpec(
            sizePx = sizePx,
            band = band,
            maxLines = 2,
            karaoke = true,
            color = ink,
            backdropColor = background,
        )

    public fun scene(
        id: String = "s1",
        idea: String? = "Empezar cuesta menos que seguir postergando",
        proofBeat: String? = "El contador pasa de cero a tres minutos",
        hookText: String? = "Hacé esto hoy",
        texts: List<TextElement> = listOf(displayText(), supportText()),
        containers: ContainerNode =
            ContainerNode(
                id = "root",
                kind = ContainerKind.SCENE_ROOT,
                children =
                    listOf(
                        ContainerNode(
                            id = "card-1",
                            kind = ContainerKind.CARD,
                            textIds = listOf("title", "support"),
                            titleId = "title",
                            cornerRadiusPx = 24,
                        ),
                    ),
            ),
        motion: MotionSpec =
            MotionSpec(
                easings =
                    listOf(
                        EasingUse(EasingKind.EXPONENTIAL_OUT, targetId = "title", declaredInRecipe = true),
                    ),
                authoredMoments = 1,
                hasReducedMotionVariant = true,
            ),
        background: BackgroundSpec = BackgroundSpec(kind = BackgroundKind.SOLID),
        captions: CaptionSpec? = captions(),
        palette: Palette? = null,
        typography: Typography? = null,
        durationMs: Int = 4500,
    ): Scene =
        Scene(
            id = id,
            durationMs = durationMs,
            idea = idea,
            proofBeat = proofBeat,
            hookText = hookText,
            palette = palette,
            typography = typography,
            texts = texts,
            containers = containers,
            motion = motion,
            background = background,
            captions = captions,
        )

    public fun design(
        scenes: List<Scene> = listOf(scene()),
        palette: Palette = palette(),
        typography: Typography = typography(),
        waivers: List<Waiver> = emptyList(),
        canvas: CanvasSpec = CanvasSpec.VERTICAL_9_16,
    ): VideoDesign =
        VideoDesign(
            id = "hazlo-d01",
            accountId = "hazlo-ahora",
            canvas = canvas,
            palette = palette,
            typography = typography,
            scenes = scenes,
            waivers = waivers,
        )

    public fun context(): AccountContext =
        parseAccountContext(
            accountId = "hazlo-ahora",
            productMarkdown =
                """
                # PRODUCT hazlo-ahora
                account: hazlo-ahora
                platform: vertical short-form
                language: es

                ## Audience
                Personas que postergan tareas cortas

                ## Job
                Convertir intención en una micro-acción hoy

                ## Constraints
                - Sin cara en cámara
                - Un solo acento por escena

                ## Tone
                directo, cálido, sin culpa
                """.trimIndent(),
            designMarkdown =
                """
                # DESIGN hazlo-ahora

                ## Palette
                - background: #0A1128
                - ink: #FFFFFF
                - accent: #FFC300

                ## Typography
                - display: Archivo
                - body: Archivo
                - mono: JetBrains Mono

                ## Bans
                - gradient-text
                - nested-cards
                - kicker

                ## Tone
                Noche neón, un acento cálido
                """.trimIndent(),
        )

    /** Clean measurements matching the clean design: hook up, contrast high. */
    public fun measurements(): FrameMeasurements {
        val snapshots =
            listOf(
                FrameSnapshot(
                    timeMs = 0,
                    sceneId = "s1",
                    meanLuma = 0.08,
                    textRegions =
                        listOf(
                            TextRegionSample("title", "s1", ink, background, sizePx = 100, bold = true),
                            TextRegionSample("support", "s1", supportInk, background, sizePx = 40),
                        ),
                    hookVisible = true,
                    hookAlpha = 1.0,
                    hookContrast = ink.contrastRatio(background),
                    captionBand = Rect(80, 1320, 920, 180),
                    captionSizePx = 52,
                    backgroundGridScore = 0.05,
                ),
                FrameSnapshot(timeMs = 1500, sceneId = "s1", meanLuma = 0.22),
                FrameSnapshot(timeMs = 3000, sceneId = "s1", meanLuma = 0.31),
                FrameSnapshot(timeMs = 4400, sceneId = "s1", meanLuma = 0.18),
            )
        val luma =
            (0..44).map { step ->
                LumaPoint(timeMs = step * 100, meanLuma = 0.10 + 0.004 * step)
            }
        return FrameMeasurements(snapshots = snapshots, lumaSeries = luma)
    }

    public fun check(
        design: VideoDesign = design(),
        context: AccountContext = context(),
        measurements: FrameMeasurements? = measurements(),
        config: CheckerConfig = CheckerConfig(),
    ): DesignReport = DesignChecker(config).check(design, context, measurements)

    /** Findings of one rule from a full check, for defect-injection asserts. */
    public fun findingsFor(
        rule: RuleId,
        design: VideoDesign,
        context: AccountContext = context(),
        measurements: FrameMeasurements? = measurements(),
    ): List<Finding> = check(design, context, measurements).resultFor(rule)?.findings.orEmpty()
}
