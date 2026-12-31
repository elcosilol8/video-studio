package com.rotalex.videostudio.core.engine.design

/**
 * Declared rules D-01..D-09 plus the declared half of D-14. These run on
 * the recipe before any frame exists: the prohibitions are checked at
 * authoring time, when fixing them is still cheap. Every function is pure
 * and returns findings only; aggregation, waivers and exit codes live in
 * the engine.
 */

/** Runs every declared rule and returns findings grouped by rule. */
public fun runDeclaredRules(
    design: VideoDesign,
    context: AccountContext,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): Map<RuleId, List<Finding>> =
    linkedMapOf(
        RuleId.D01 to checkOneIdeaPerScene(design),
        RuleId.D02 to checkOneAccent(design, context, thresholds),
        RuleId.D03 to checkGradients(design, context),
        RuleId.D04 to checkContainers(design, context, thresholds),
        RuleId.D05 to checkDecorativeText(design, context),
        RuleId.D06 to checkDisplayTypeface(design, context),
        RuleId.D07 to checkMonoUsage(design),
        RuleId.D08 to checkMotion(design, context, thresholds),
        RuleId.D09 to checkTypeBudget(design, thresholds),
        RuleId.D14 to checkBackgroundGridDeclared(design, context),
    )

/**
 * D-01: each scene declares one idea and the beat that proves it. A missing
 * or placeholder declaration fails; an idea that smuggles in a second idea
 * ("and also", a semicolon list) warns, because the scene will try to say
 * two things and land neither.
 */
public fun checkOneIdeaPerScene(design: VideoDesign): List<Finding> {
    val findings = mutableListOf<Finding>()
    for (scene in design.scenes) {
        val idea = scene.idea?.trim().orEmpty()
        val beat = scene.proofBeat?.trim().orEmpty()
        if (idea.isEmpty()) {
            findings +=
                Finding(
                    rule = RuleId.D01,
                    status = FindingStatus.FAIL,
                    severity = Severity.P0,
                    sceneId = scene.id,
                    detail = "scene declares no idea; shape the scene before designing it",
                    measured = "idea missing",
                    threshold = "one declared idea",
                )
        } else if (idea.length < 8) {
            findings +=
                Finding(
                    rule = RuleId.D01,
                    status = FindingStatus.WARN,
                    severity = Severity.P2,
                    sceneId = scene.id,
                    detail = "declared idea '$idea' is too short to steer a scene",
                    measured = "${idea.length} chars",
                    threshold = ">= 8 chars",
                )
        }
        if (beat.isEmpty()) {
            findings +=
                Finding(
                    rule = RuleId.D01,
                    status = FindingStatus.FAIL,
                    severity = Severity.P0,
                    sceneId = scene.id,
                    detail = "scene declares no proof beat; an idea without a visible beat is a caption, not a scene",
                    measured = "proof beat missing",
                    threshold = "one declared proof beat",
                )
        }
        val secondIdeaMarkers =
            listOf(
                " and also ",
                " además ",
                " ademas ",
                " también ",
                " tambien ",
                " plus ",
                "; ",
                " + ",
            )
        val marker = secondIdeaMarkers.firstOrNull { idea.lowercase().contains(it) }
        if (marker != null) {
            findings +=
                Finding(
                    rule = RuleId.D01,
                    status = FindingStatus.WARN,
                    severity = Severity.P2,
                    sceneId = scene.id,
                    detail = "idea contains '${marker.trim()}', which usually means two ideas in one scene",
                    measured = idea,
                    threshold = "single idea",
                )
        }
        if (idea.isNotEmpty() && beat.isNotEmpty() && idea.equals(beat, ignoreCase = true)) {
            findings +=
                Finding(
                    rule = RuleId.D01,
                    status = FindingStatus.WARN,
                    severity = Severity.P3,
                    sceneId = scene.id,
                    detail = "proof beat repeats the idea verbatim; name what changes on screen instead",
                    measured = beat,
                    threshold = "beat distinct from idea",
                )
        }
    }
    return findings
}

/**
 * D-02: a scene palette is background + ink + one accent, plus neutrals
 * derived from those. A second saturated accent is an advisory that needs a
 * waiver with a reason; a "neutral" that is actually saturated is the same
 * defect wearing a label, and an account ban on second accents upgrades
 * the advisory to a failure.
 */
public fun checkOneAccent(
    design: VideoDesign,
    context: AccountContext,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    val banned = context.design.bans(DesignBan.SECOND_ACCENT)
    for (scene in design.scenes) {
        val palette = scene.effectivePalette(design)
        val accents = palette.accents()
        if (accents.isEmpty()) {
            findings +=
                Finding(
                    rule = RuleId.D02,
                    status = FindingStatus.WARN,
                    severity = Severity.P3,
                    sceneId = scene.id,
                    detail = "palette declares no accent; nothing in the scene can carry emphasis",
                    measured = "0 accents",
                    threshold = "1 accent",
                )
        }
        if (accents.size > thresholds.maxAccentsPerScene) {
            findings +=
                Finding(
                    rule = RuleId.D02,
                    status = if (banned) FindingStatus.FAIL else FindingStatus.WARN,
                    severity = if (banned) Severity.P1 else Severity.P2,
                    sceneId = scene.id,
                    detail =
                        "palette declares ${accents.size} accents (${accents.joinToString(", ") { it.name }}); " +
                            "keep one and derive the rest as neutrals, or waive with a reason",
                    measured = "${accents.size} accents",
                    threshold = "<= ${thresholds.maxAccentsPerScene} accent",
                )
        }
        for (extra in palette.extras()) {
            if (!extra.color.isNeutral(thresholds.neutralSaturationMax)) {
                findings +=
                    Finding(
                        rule = RuleId.D02,
                        status = if (banned) FindingStatus.FAIL else FindingStatus.WARN,
                        severity = Severity.P2,
                        sceneId = scene.id,
                        elementId = extra.name,
                        detail =
                            "extra color '${extra.name}' ${extra.color.toHex()} is saturated " +
                                "(s=${formatDecimal(extra.color.toHsl().saturation)}), so it acts as a second accent",
                        measured = "saturation ${formatDecimal(extra.color.toHsl().saturation)}",
                        threshold = "<= ${formatDecimal(thresholds.neutralSaturationMax)} for non-accents",
                    )
            }
        }
        for (neutral in palette.neutrals()) {
            if (!neutral.color.isNeutral(thresholds.neutralSaturationMax)) {
                findings +=
                    Finding(
                        rule = RuleId.D02,
                        status = FindingStatus.WARN,
                        severity = Severity.P2,
                        sceneId = scene.id,
                        elementId = neutral.name,
                        detail =
                            "neutral '${neutral.name}' ${neutral.color.toHex()} is not neutral " +
                                "(s=${formatDecimal(neutral.color.toHsl().saturation)}); derive neutrals from background and ink",
                        measured = "saturation ${formatDecimal(neutral.color.toHsl().saturation)}",
                        threshold = "<= ${formatDecimal(thresholds.neutralSaturationMax)}",
                    )
            }
        }
        for (entry in palette.colors) {
            if (context.design.bansColor(entry.color)) {
                findings +=
                    Finding(
                        rule = RuleId.D02,
                        status = FindingStatus.FAIL,
                        severity = Severity.P1,
                        sceneId = scene.id,
                        elementId = entry.name,
                        detail = "palette color '${entry.name}' ${entry.color.toHex()} is banned in DESIGN.md",
                        measured = entry.color.toHex(),
                        threshold = "not in DESIGN.md bans",
                    )
            }
        }
        val declaredAccent = context.design.accent
        val sceneAccent = accents.firstOrNull()
        if (declaredAccent != null &&
            sceneAccent != null &&
            sceneAccent.color.distanceTo(declaredAccent) > 24.0
        ) {
            findings +=
                Finding(
                    rule = RuleId.D02,
                    status = FindingStatus.WARN,
                    severity = Severity.P3,
                    sceneId = scene.id,
                    elementId = sceneAccent.name,
                    detail =
                        "accent ${sceneAccent.color.toHex()} drifts from the DESIGN.md accent " +
                            "${declaredAccent.toHex()}",
                    measured = "distance ${formatDecimal(sceneAccent.color.distanceTo(declaredAccent))}",
                    threshold = "<= 24.0 from declared accent",
                )
        }
    }
    return findings
}

/**
 * D-03: no gradient-filled text and no violet-blue gradient background.
 * Both are the most recognizable generated-design tells; a gradient of any
 * other hue as background is allowed but noted when the account banned
 * gradients outright.
 */
public fun checkGradients(
    design: VideoDesign,
    context: AccountContext,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    for (scene in design.scenes) {
        for (text in scene.texts) {
            val gradient = text.gradient ?: continue
            findings +=
                Finding(
                    rule = RuleId.D03,
                    status = FindingStatus.FAIL,
                    severity = Severity.P1,
                    sceneId = scene.id,
                    elementId = text.id,
                    detail =
                        "text '${text.id}' is filled with a gradient " +
                            "(${gradient.stops.joinToString(" -> ") { it.toHex() }}); use a solid ink or accent",
                    measured = "gradient text",
                    threshold = "solid text fill",
                )
        }
        val background = scene.background
        if (background.kind == BackgroundKind.GRADIENT && background.gradient != null) {
            val gradient = background.gradient
            when {
                gradient.isVioletBlue() ->
                    findings +=
                        Finding(
                            rule = RuleId.D03,
                            status = FindingStatus.FAIL,
                            severity = Severity.P1,
                            sceneId = scene.id,
                            detail =
                                "violet-blue gradient background " +
                                    "(${gradient.stops.joinToString(" -> ") { it.toHex() }}); pick a solid ground",
                            measured = "hues ${gradient.stops.joinToString(", ") { formatDecimal(it.toHsl().hueDegrees) }}",
                            threshold = "no violet-blue gradient",
                        )
                context.design.bans(DesignBan.VIOLET_BLUE_GRADIENT) ||
                    context.design.bans(DesignBan.GRADIENT_TEXT) ->
                    findings +=
                        Finding(
                            rule = RuleId.D03,
                            status = FindingStatus.WARN,
                            severity = Severity.P3,
                            sceneId = scene.id,
                            detail = "gradient background in an account that bans gradient tells; confirm it is intentional",
                            measured = "gradient background",
                            threshold = "solid background preferred",
                        )
            }
        }
    }
    return findings
}

/**
 * D-04: container depth at most one card, and no rounded icon tile parked
 * above a title. Nested cards are the layout equivalent of mumbling: every
 * level of boxing dilutes the one idea the scene exists for.
 */
public fun checkContainers(
    design: VideoDesign,
    context: AccountContext,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    for (scene in design.scenes) {
        val depth = scene.containers.maxCardDepth()
        if (depth > thresholds.maxCardDepth) {
            findings +=
                Finding(
                    rule = RuleId.D04,
                    status = FindingStatus.FAIL,
                    severity = Severity.P1,
                    sceneId = scene.id,
                    detail = "cards nest $depth levels deep; flatten to one card or use spacing and type hierarchy",
                    measured = "card depth $depth",
                    threshold = "<= ${thresholds.maxCardDepth}",
                )
        }
        for (node in scene.containers.flatten()) {
            if (node.iconTileAboveTitle) {
                findings +=
                    Finding(
                        rule = RuleId.D04,
                        status = FindingStatus.FAIL,
                        severity = Severity.P1,
                        sceneId = scene.id,
                        elementId = node.id,
                        detail =
                            "rounded icon tile above the title in '${node.id}'; " +
                                "put the icon inline with the title or drop it",
                        measured = "icon tile above title",
                        threshold = "no icon tile above title",
                    )
            }
            if (node.kind == ContainerKind.ICON_TILE && node.cornerRadiusPx >= 16 && node.titleId != null) {
                findings +=
                    Finding(
                        rule = RuleId.D04,
                        status = FindingStatus.WARN,
                        severity = Severity.P2,
                        sceneId = scene.id,
                        elementId = node.id,
                        detail =
                            "icon tile '${node.id}' with ${node.cornerRadiusPx}px radius presents title " +
                                "'${node.titleId}'; check it is not the tile-above-title pattern",
                        measured = "radius ${node.cornerRadiusPx}px",
                        threshold = "icon inline or unboxed",
                    )
            }
            if (node.kind == ContainerKind.CARD && node.children.any { it.kind == ContainerKind.CARD }) {
                findings +=
                    Finding(
                        rule = RuleId.D04,
                        status = FindingStatus.FAIL,
                        severity = Severity.P1,
                        sceneId = scene.id,
                        elementId = node.id,
                        detail = "card '${node.id}' directly contains another card; merge them into one surface",
                        measured = "card in card",
                        threshold = "single card surface",
                    )
            }
        }
        if (context.design.bans(DesignBan.NESTED_CARDS) && depth > 1) {
            // Already a failure above; the ban is cited so the author sees the account rule too.
            findings +=
                Finding(
                    rule = RuleId.D04,
                    status = FindingStatus.WARN,
                    severity = Severity.P3,
                    sceneId = scene.id,
                    detail = "DESIGN.md bans nested cards for this account",
                    measured = "card depth $depth",
                    threshold = "account ban",
                )
        }
    }
    return findings
}

/**
 * D-05: no decorative kicker/eyebrow and no decorative numbering. A kicker
 * that carries real information belongs in the support line; a number that
 * is not data is set dressing. Both warn, and fail when the account banned
 * them explicitly.
 */
public fun checkDecorativeText(
    design: VideoDesign,
    context: AccountContext,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    for (scene in design.scenes) {
        for (text in scene.texts) {
            when (text.role) {
                TextRole.KICKER ->
                    findings +=
                        Finding(
                            rule = RuleId.D05,
                            status =
                                if (context.design.bans(DesignBan.KICKER)) {
                                    FindingStatus.FAIL
                                } else {
                                    FindingStatus.WARN
                                },
                            severity = Severity.P2,
                            sceneId = scene.id,
                            elementId = text.id,
                            detail =
                                "kicker '${text.text}' decorates instead of informing; " +
                                    "fold it into the display phrase or the support line",
                            measured = "kicker present",
                            threshold = "no decorative kicker",
                        )
                TextRole.DECORATIVE_NUMBER ->
                    findings +=
                        Finding(
                            rule = RuleId.D05,
                            status =
                                if (context.design.bans(DesignBan.DECORATIVE_NUMBERING)) {
                                    FindingStatus.FAIL
                                } else {
                                    FindingStatus.WARN
                                },
                            severity = Severity.P2,
                            sceneId = scene.id,
                            elementId = text.id,
                            detail = "decorative number '${text.text}' is not data; remove it or make it carry the proof",
                            measured = "decorative numbering",
                            threshold = "numbers only as data",
                        )
                else -> Unit
            }
            if (text.role == TextRole.LABEL &&
                text.uppercase &&
                text.letterSpacingEm >= 0.12 &&
                text.wordCount() <= 3
            ) {
                findings +=
                    Finding(
                        rule = RuleId.D05,
                        status = FindingStatus.WARN,
                        severity = Severity.P3,
                        sceneId = scene.id,
                        elementId = text.id,
                        detail =
                            "label '${text.text}' is set like a kicker (uppercase, tracked out); " +
                                "declare it as support text or drop it",
                        measured = "tracking ${formatDecimal(text.letterSpacingEm)}em uppercase",
                        threshold = "no kicker styling",
                    )
            }
        }
    }
    return findings
}

/**
 * D-06: the display face is declared per account and has character. Inter,
 * Roboto and friends as the display face without a reason in DESIGN.md warn;
 * a banned font fails; drifting from the declared display font warns.
 */
public fun checkDisplayTypeface(
    design: VideoDesign,
    context: AccountContext,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    val declaredDisplay = context.design.displayFont
    val reason = context.design.defaultFontReason
    val checkedScenes = design.scenes.ifEmpty { listOf(null) }
    for (scene in checkedScenes) {
        val typography = scene?.effectiveTypography(design) ?: design.typography
        val sceneId = scene?.id
        if (context.design.bansFont(typography.displayFont)) {
            findings +=
                Finding(
                    rule = RuleId.D06,
                    status = FindingStatus.FAIL,
                    severity = Severity.P1,
                    sceneId = sceneId,
                    detail = "display font '${typography.displayFont}' is banned in DESIGN.md",
                    measured = typography.displayFont,
                    threshold = "not in DESIGN.md bans",
                )
        }
        if (isDefaultLookingFont(typography.displayFont) && reason.isNullOrBlank()) {
            findings +=
                Finding(
                    rule = RuleId.D06,
                    status =
                        if (context.design.bans(DesignBan.DEFAULT_FONTS)) {
                            FindingStatus.FAIL
                        } else {
                            FindingStatus.WARN
                        },
                    severity = Severity.P2,
                    sceneId = sceneId,
                    detail =
                        "display font '${typography.displayFont}' is a default-looking face with no reason " +
                            "declared in DESIGN.md; choose a face with character or record why this one is right",
                    measured = typography.displayFont,
                    threshold = "declared display face or recorded reason",
                )
        }
        if (declaredDisplay != null &&
            normalizeFontName(declaredDisplay) != normalizeFontName(typography.displayFont)
        ) {
            findings +=
                Finding(
                    rule = RuleId.D06,
                    status = FindingStatus.WARN,
                    severity = Severity.P2,
                    sceneId = sceneId,
                    detail = "display font '${typography.displayFont}' differs from DESIGN.md '$declaredDisplay'",
                    measured = typography.displayFont,
                    threshold = declaredDisplay,
                )
        }
        if (normalizeFontName(typography.displayFont) == normalizeFontName(typography.bodyFont) &&
            typography.displayWeight <= typography.bodyWeight
        ) {
            findings +=
                Finding(
                    rule = RuleId.D06,
                    status = FindingStatus.WARN,
                    severity = Severity.P3,
                    sceneId = sceneId,
                    detail =
                        "display and body share '${typography.displayFont}' at similar weight; " +
                            "hierarchy must then come from size alone",
                    measured = "display weight ${typography.displayWeight}, body ${typography.bodyWeight}",
                    threshold = "distinct display voice",
                )
        }
    }
    return findings.distinctBy { Triple(it.sceneId, it.detail, it.status) }
}

/**
 * D-07: mono type is for code and data only. A display or support element
 * set in the mono face fails; a label in mono warns, because labels drift
 * into decoration fastest.
 */
public fun checkMonoUsage(design: VideoDesign): List<Finding> {
    val findings = mutableListOf<Finding>()
    for (scene in design.scenes) {
        val typography = scene.effectiveTypography(design)
        val mono = normalizeFontName(typography.monoFont)
        for (text in scene.texts) {
            if (normalizeFontName(text.fontFamily) != mono) continue
            when (text.role) {
                TextRole.CODE, TextRole.DATA -> Unit
                TextRole.DISPLAY, TextRole.SUPPORT, TextRole.CAPTION ->
                    findings +=
                        Finding(
                            rule = RuleId.D07,
                            status = FindingStatus.FAIL,
                            severity = Severity.P2,
                            sceneId = scene.id,
                            elementId = text.id,
                            detail =
                                "${text.role.name.lowercase()} text '${text.id}' is set in mono " +
                                    "'${text.fontFamily}'; mono is reserved for code and data",
                            measured = text.fontFamily,
                            threshold = "mono only for code/data",
                        )
                TextRole.KICKER, TextRole.LABEL, TextRole.DECORATIVE_NUMBER ->
                    findings +=
                        Finding(
                            rule = RuleId.D07,
                            status = FindingStatus.WARN,
                            severity = Severity.P3,
                            sceneId = scene.id,
                            elementId = text.id,
                            detail = "${text.role.name.lowercase()} '${text.id}' in mono reads as terminal decoration",
                            measured = text.fontFamily,
                            threshold = "mono only for code/data",
                        )
            }
        }
    }
    return findings
}

/**
 * D-08: exponential ease-out is the default motion; bounce and elastic are
 * allowed only when declared in the recipe, and each scene gets one
 * authored moment. Undeclared overshoot fails, extra moments warn, and a
 * scene with no easing at all warns because stillness must be a decision.
 */
public fun checkMotion(
    design: VideoDesign,
    context: AccountContext,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    for (scene in design.scenes) {
        val motion = scene.motion
        for (use in motion.undeclaredOvershooting()) {
            findings +=
                Finding(
                    rule = RuleId.D08,
                    status = FindingStatus.FAIL,
                    severity = Severity.P1,
                    sceneId = scene.id,
                    elementId = use.targetId,
                    detail =
                        "${use.kind.name.lowercase()} easing on '${use.targetId}' is not declared in the recipe; " +
                            "declare it deliberately or use exponential ease-out",
                    measured = use.kind.name,
                    threshold = "declared overshoot or exponential ease-out",
                )
        }
        for (use in motion.easings) {
            val banned =
                (use.kind == EasingKind.BOUNCE && context.design.bans(DesignBan.BOUNCE_EASING)) ||
                    (use.kind == EasingKind.ELASTIC && context.design.bans(DesignBan.ELASTIC_EASING))
            if (banned) {
                findings +=
                    Finding(
                        rule = RuleId.D08,
                        status = FindingStatus.FAIL,
                        severity = Severity.P1,
                        sceneId = scene.id,
                        elementId = use.targetId,
                        detail = "${use.kind.name.lowercase()} easing on '${use.targetId}' is banned in DESIGN.md",
                        measured = use.kind.name,
                        threshold = "account ban",
                    )
            }
            if (use.kind == EasingKind.LINEAR && use.durationMs > 300) {
                findings +=
                    Finding(
                        rule = RuleId.D08,
                        status = FindingStatus.WARN,
                        severity = Severity.P3,
                        sceneId = scene.id,
                        elementId = use.targetId,
                        detail =
                            "linear easing for ${use.durationMs}ms on '${use.targetId}' reads mechanical; " +
                                "linear is for loops and progress, not entrances",
                        measured = "${use.durationMs}ms linear",
                        threshold = "<= 300ms linear",
                    )
            }
        }
        if (motion.authoredMoments > thresholds.maxAuthoredMomentsPerScene) {
            findings +=
                Finding(
                    rule = RuleId.D08,
                    status = FindingStatus.WARN,
                    severity = Severity.P2,
                    sceneId = scene.id,
                    detail =
                        "scene authors ${motion.authoredMoments} motion moments; one moment lands, " +
                            "the rest compete with it",
                    measured = "${motion.authoredMoments} moments",
                    threshold = "<= ${thresholds.maxAuthoredMomentsPerScene}",
                )
        }
        if (motion.easings.isEmpty() && scene.durationMs > 1500) {
            findings +=
                Finding(
                    rule = RuleId.D08,
                    status = FindingStatus.WARN,
                    severity = Severity.P3,
                    sceneId = scene.id,
                    detail =
                        "scene runs ${scene.durationMs}ms with no declared motion; " +
                            "stillness is allowed, but declare it",
                    measured = "no easings",
                    threshold = "declared motion or declared stillness",
                )
        }
    }
    return findings
}

/**
 * D-09: type budget per scene is one display phrase plus one support line;
 * narration carries the rest. Extra phrases warn rather than fail, because
 * a data scene can legitimately need a second line, but it must be a
 * decision the waiver records.
 */
public fun checkTypeBudget(
    design: VideoDesign,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    for (scene in design.scenes) {
        val display = scene.textsByRole(TextRole.DISPLAY)
        val support = scene.textsByRole(TextRole.SUPPORT)
        if (display.size > thresholds.maxDisplayPhrasesPerScene) {
            findings +=
                Finding(
                    rule = RuleId.D09,
                    status = FindingStatus.WARN,
                    severity = Severity.P2,
                    sceneId = scene.id,
                    detail =
                        "scene has ${display.size} display phrases " +
                            "(${display.joinToString(", ") { it.id }}); one phrase, one idea",
                    measured = "${display.size} display phrases",
                    threshold = "<= ${thresholds.maxDisplayPhrasesPerScene}",
                )
        }
        if (support.size > thresholds.maxSupportLinesPerScene) {
            findings +=
                Finding(
                    rule = RuleId.D09,
                    status = FindingStatus.WARN,
                    severity = Severity.P2,
                    sceneId = scene.id,
                    detail = "scene has ${support.size} support lines; narration should carry the overflow",
                    measured = "${support.size} support lines",
                    threshold = "<= ${thresholds.maxSupportLinesPerScene}",
                )
        }
        for (text in display) {
            if (text.wordCount() > thresholds.displayWordsAdvisory) {
                findings +=
                    Finding(
                        rule = RuleId.D09,
                        status = FindingStatus.WARN,
                        severity = Severity.P3,
                        sceneId = scene.id,
                        elementId = text.id,
                        detail = "display phrase runs ${text.wordCount()} words; at display size that is a paragraph",
                        measured = "${text.wordCount()} words",
                        threshold = "<= ${thresholds.displayWordsAdvisory} words",
                    )
            }
            if (text.sentenceCount() > 1) {
                findings +=
                    Finding(
                        rule = RuleId.D09,
                        status = FindingStatus.WARN,
                        severity = Severity.P3,
                        sceneId = scene.id,
                        elementId = text.id,
                        detail = "display text holds ${text.sentenceCount()} sentences; split scenes instead",
                        measured = "${text.sentenceCount()} sentences",
                        threshold = "1 sentence",
                    )
            }
        }
        for (text in support) {
            if (text.wordCount() > thresholds.supportWordsAdvisory) {
                findings +=
                    Finding(
                        rule = RuleId.D09,
                        status = FindingStatus.WARN,
                        severity = Severity.P3,
                        sceneId = scene.id,
                        elementId = text.id,
                        detail = "support line runs ${text.wordCount()} words; move the overflow to narration",
                        measured = "${text.wordCount()} words",
                        threshold = "<= ${thresholds.supportWordsAdvisory} words",
                    )
            }
        }
        if (display.isEmpty() && scene.hookText.isNullOrBlank()) {
            findings +=
                Finding(
                    rule = RuleId.D09,
                    status = FindingStatus.WARN,
                    severity = Severity.P3,
                    sceneId = scene.id,
                    detail = "scene has no display phrase and no hook; the eye has nowhere to land",
                    measured = "0 display phrases",
                    threshold = "1 display phrase",
                )
        }
    }
    return findings
}

/**
 * D-14 (declared half): a decorative background grid warns; a measurement
 * grid is allowed when declared as measurement, because there the grid is
 * the content (canvas rulers, chart axes, editor grid). Declaring a
 * decorative grid as measurement without a cell size is treated as the
 * decorative case it is.
 */
public fun checkBackgroundGridDeclared(
    design: VideoDesign,
    context: AccountContext,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    for (scene in design.scenes) {
        val background = scene.background
        if (!background.isGrid) continue
        val measurement =
            background.kind == BackgroundKind.GRID_MEASUREMENT &&
                background.gridDeclaredAsMeasurement &&
                background.gridCellPx > 0
        if (!measurement) {
            findings +=
                Finding(
                    rule = RuleId.D14,
                    status =
                        if (context.design.bans(DesignBan.DECORATIVE_GRID)) {
                            FindingStatus.FAIL
                        } else {
                            FindingStatus.WARN
                        },
                    severity = Severity.P2,
                    sceneId = scene.id,
                    detail =
                        "decorative background grid; if the grid measures something, declare it as a " +
                            "measurement grid with its cell size, otherwise remove it",
                    measured = background.kind.name,
                    threshold = "declared measurement grid or no grid",
                )
        }
    }
    return findings
}

/** Two-decimal formatting without locale surprises, for measured values. */
public fun formatDecimal(value: Double): String {
    val rounded = kotlin.math.round(value * 100.0) / 100.0
    val sign = if (rounded < 0) "-" else ""
    val absolute = kotlin.math.abs(rounded)
    val whole = absolute.toInt()
    val hundredths = kotlin.math.round((absolute - whole) * 100.0).toInt()
    return "$sign$whole.${hundredths.toString().padStart(2, '0')}"
}
