package com.rotalex.videostudio.core.engine.design

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Adjustment commands as pure transformations over the declared model: the
 * shared vocabulary (bolder, quieter, distill, typeset, layout, animate,
 * polish, harden, adapt) that authoring, the CLI and later MCP all speak.
 * Each command returns the new design plus the list of changes it made, so
 * nothing is silently rewritten and every command can be re-checked with
 * the same rules it claims to satisfy.
 */

/** The nine adjustment verbs. Names are stable: recipes and prompts cite them. */
public enum class AdjustVerb {
    BOLDER,
    QUIETER,
    DISTILL,
    TYPESET,
    LAYOUT,
    ANIMATE,
    POLISH,
    HARDEN,
    ADAPT,
    ;

    public companion object {
        public fun parseOrNull(text: String): AdjustVerb? = entries.firstOrNull { it.name.equals(text.trim(), ignoreCase = true) }
    }
}

/** One adjustment request; [targetCanvas] only applies to [AdjustVerb.ADAPT]. */
public data class AdjustCommand(
    public val verb: AdjustVerb,
    public val sceneId: String? = null,
    public val targetCanvas: CanvasSpec? = null,
    public val strength: Double = 1.0,
) {
    init {
        require(strength in 0.25..2.0) { "adjust strength out of range: $strength" }
    }
}

/**
 * Result of an adjustment: the transformed design, every change in words,
 * and warnings for things the command deliberately did not touch (missing
 * ideas, unfixable contrast) so a human still owns those decisions.
 */
public data class AdjustResult(
    public val design: VideoDesign,
    public val verb: AdjustVerb,
    public val changes: List<String>,
    public val warnings: List<String>,
) {
    public val changed: Boolean get() = changes.isNotEmpty()
}

/**
 * Applies [command] to [design] under [context]. Pure: the input design is
 * never mutated. A [AdjustCommand.sceneId] scopes scene-level changes to
 * one scene; palette and typography changes then apply to that scene's
 * overrides instead of the video globals.
 */
public fun applyAdjust(
    design: VideoDesign,
    context: AccountContext,
    command: AdjustCommand,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): AdjustResult {
    val effectiveThresholds = context.thresholds(thresholds)
    return when (command.verb) {
        AdjustVerb.BOLDER -> adjustBolder(design, command)
        AdjustVerb.QUIETER -> adjustQuieter(design, command, effectiveThresholds)
        AdjustVerb.DISTILL -> adjustDistill(design, command)
        AdjustVerb.TYPESET -> adjustTypeset(design, context, command)
        AdjustVerb.LAYOUT -> adjustLayout(design, command, effectiveThresholds)
        AdjustVerb.ANIMATE -> adjustAnimate(design, command, effectiveThresholds)
        AdjustVerb.POLISH -> adjustPolish(design, command, effectiveThresholds)
        AdjustVerb.HARDEN -> adjustHarden(design, context, command, effectiveThresholds)
        AdjustVerb.ADAPT -> adjustAdapt(design, command)
    }
}

/** Applies a sequence of verbs left to right, concatenating change lists. */
public fun applyAdjustSequence(
    design: VideoDesign,
    context: AccountContext,
    verbs: List<AdjustVerb>,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): AdjustResult {
    var current = design
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    for (verb in verbs) {
        val result = applyAdjust(current, context, AdjustCommand(verb), thresholds)
        current = result.design
        changes += result.changes.map { "${verb.name.lowercase()}: $it" }
        warnings += result.warnings.map { "${verb.name.lowercase()}: $it" }
    }
    return AdjustResult(
        design = current,
        verb = verbs.lastOrNull() ?: AdjustVerb.POLISH,
        changes = changes,
        warnings = warnings,
    )
}

private fun scopedScenes(
    design: VideoDesign,
    command: AdjustCommand,
): List<Scene> =
    if (command.sceneId == null) {
        design.scenes
    } else {
        design.scenes.filter { it.id == command.sceneId }
    }

private fun mapScoped(
    design: VideoDesign,
    command: AdjustCommand,
    transform: (Scene) -> Scene,
): VideoDesign =
    design.mapScenes { scene ->
        if (command.sceneId == null || scene.id == command.sceneId) transform(scene) else scene
    }

private fun scalePx(
    value: Int,
    factor: Double,
    minimum: Int = 8,
): Int = max(minimum, (value * factor).roundToInt())

/**
 * Bolder: bigger display type, heavier weight, tighter tracking, a more
 * saturated accent and display text promoted to bold. Support and caption
 * sizes stay put; boldness is hierarchy, not uniform inflation.
 */
private fun adjustBolder(
    design: VideoDesign,
    command: AdjustCommand,
): AdjustResult {
    val changes = mutableListOf<String>()
    val sizeFactor = 1.0 + 0.14 * command.strength

    fun embolden(
        typography: Typography,
        where: String,
    ): Typography {
        val newSize = scalePx(typography.displaySizePx, sizeFactor)
        val newWeight = min(900, typography.displayWeight + (100 * command.strength).roundToInt())
        val newTracking = max(-0.04, typography.displayTrackingEm - 0.01 * command.strength)
        if (newSize != typography.displaySizePx) {
            changes += "$where display size ${typography.displaySizePx}px -> ${newSize}px"
        }
        if (newWeight != typography.displayWeight) {
            changes += "$where display weight ${typography.displayWeight} -> $newWeight"
        }
        return typography.copy(
            displaySizePx = newSize,
            displayWeight = newWeight,
            displayTrackingEm = newTracking,
        )
    }

    fun saturate(
        palette: Palette,
        where: String,
    ): Palette {
        val accent = palette.accents().firstOrNull() ?: return palette
        val boosted = accent.color.withSaturationFactor(1.0 + 0.25 * command.strength)
        if (boosted == accent.color) return palette
        changes += "$where accent ${accent.color.toHex()} -> ${boosted.toHex()} (saturation up)"
        return palette.withColor(accent.copy(color = boosted))
    }

    var result = design
    if (command.sceneId == null) {
        result =
            result.copy(
                typography = embolden(result.typography, "video"),
                palette = saturate(result.palette, "video"),
            )
    }
    result =
        mapScoped(result, command) { scene ->
            var next = scene
            if (command.sceneId != null || scene.typography != null) {
                next = next.copy(typography = embolden(next.effectiveTypography(design), "scene ${scene.id}"))
            }
            if (command.sceneId != null || scene.palette != null) {
                next = next.copy(palette = saturate(next.effectivePalette(design), "scene ${scene.id}"))
            }
            val displaySize = next.effectiveTypography(result).displaySizePx
            next =
                next.copy(
                    texts =
                        next.texts.map { text ->
                            if (text.role == TextRole.DISPLAY) {
                                if (!text.bold || text.sizePx < displaySize) {
                                    changes += "scene ${scene.id} display '${text.id}' bold at ${displaySize}px"
                                }
                                text.copy(bold = true, sizePx = max(text.sizePx, displaySize))
                            } else {
                                text
                            }
                        },
                )
            next
        }
    return AdjustResult(result, command.verb, changes, emptyList())
}

/**
 * Quieter: the inverse pressure. Accent desaturates toward a derived
 * neutral, display size and weight step down, tracking opens up, and
 * support text softens toward the background without ever dropping below
 * the contrast floor.
 */
private fun adjustQuieter(
    design: VideoDesign,
    command: AdjustCommand,
    thresholds: DesignThresholds,
): AdjustResult {
    val changes = mutableListOf<String>()
    val sizeFactor = 1.0 - 0.10 * command.strength

    fun soften(
        typography: Typography,
        where: String,
    ): Typography {
        val newSize = scalePx(typography.displaySizePx, sizeFactor, minimum = thresholds.largeTextMinPx)
        val newWeight = max(400, typography.displayWeight - (100 * command.strength).roundToInt())
        if (newSize != typography.displaySizePx) {
            changes += "$where display size ${typography.displaySizePx}px -> ${newSize}px"
        }
        if (newWeight != typography.displayWeight) {
            changes += "$where display weight ${typography.displayWeight} -> $newWeight"
        }
        return typography.copy(
            displaySizePx = newSize,
            displayWeight = newWeight,
            displayTrackingEm = min(0.02, typography.displayTrackingEm + 0.01 * command.strength),
            lineHeightRatio = min(1.35, typography.lineHeightRatio + 0.04 * command.strength),
        )
    }

    fun desaturate(
        palette: Palette,
        where: String,
    ): Palette {
        val accent = palette.accents().firstOrNull() ?: return palette
        val quiet = accent.color.withSaturationFactor(1.0 - 0.35 * command.strength)
        if (quiet == accent.color) return palette
        changes += "$where accent ${accent.color.toHex()} -> ${quiet.toHex()} (saturation down)"
        return palette.withColor(accent.copy(color = quiet))
    }

    var result = design
    if (command.sceneId == null) {
        result =
            result.copy(
                typography = soften(result.typography, "video"),
                palette = desaturate(result.palette, "video"),
            )
    }
    result =
        mapScoped(result, command) { scene ->
            var next = scene
            if (command.sceneId != null || scene.typography != null) {
                next = next.copy(typography = soften(next.effectiveTypography(design), "scene ${scene.id}"))
            }
            if (command.sceneId != null || scene.palette != null) {
                next = next.copy(palette = desaturate(next.effectivePalette(design), "scene ${scene.id}"))
            }
            val background = next.effectivePalette(result).background()?.color
            if (background != null) {
                next =
                    next.copy(
                        texts =
                            next.texts.map { text ->
                                if (text.role != TextRole.SUPPORT) {
                                    text
                                } else {
                                    val softened = text.color.blend(background, 0.18 * command.strength)
                                    val legal =
                                        adjustForContrast(softened, background, thresholds.contrastNormal)
                                            ?: text.color
                                    if (legal != text.color) {
                                        changes += "scene ${scene.id} support '${text.id}' softened to ${legal.toHex()} " +
                                            "(contrast ${formatRatio(legal.contrastRatio(background))})"
                                        text.copy(color = legal)
                                    } else {
                                        text
                                    }
                                }
                            },
                    )
            }
            next
        }
    return AdjustResult(result, command.verb, changes, emptyList())
}

/**
 * Distill: remove everything that is not the idea. Kickers and decorative
 * numbers go, gradient text becomes solid ink, extra accents become derived
 * neutrals, nested cards flatten, decorative grids clear, and support lines
 * beyond the first are dropped with a warning naming what was cut.
 */
private fun adjustDistill(
    design: VideoDesign,
    command: AdjustCommand,
): AdjustResult {
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()

    fun distillPalette(
        palette: Palette,
        where: String,
    ): Palette {
        val background = palette.background()?.color ?: return palette
        val ink = palette.ink()?.color ?: return palette
        var next = palette
        val accents = palette.accents()
        for (extraAccent in accents.drop(1)) {
            val neutral = background.blend(ink, 0.55)
            changes += "$where accent '${extraAccent.name}' ${extraAccent.color.toHex()} -> " +
                "neutral ${neutral.toHex()}"
            next =
                Palette(
                    next.colors.map { entry ->
                        if (entry.name == extraAccent.name) {
                            extraAccent.copy(
                                color = neutral,
                                role = ColorRole.NEUTRAL,
                                name = "neutral-${extraAccent.name}",
                            )
                        } else {
                            entry
                        }
                    },
                )
        }
        for (extra in palette.extras()) {
            if (!extra.color.isNeutral()) {
                val neutral = background.blend(ink, 0.4)
                changes += "$where extra '${extra.name}' ${extra.color.toHex()} -> neutral ${neutral.toHex()}"
                next = next.withColor(extra.copy(color = neutral, role = ColorRole.NEUTRAL))
            }
        }
        return next
    }

    var result = design
    if (command.sceneId == null) {
        result = result.copy(palette = distillPalette(result.palette, "video"))
    }
    result =
        mapScoped(result, command) { scene ->
            var next = scene
            if (command.sceneId != null || scene.palette != null) {
                next = next.copy(palette = distillPalette(next.effectivePalette(design), "scene ${scene.id}"))
            }
            val ink = next.effectivePalette(result).ink()?.color ?: RgbColor.WHITE
            val keptTexts = mutableListOf<TextElement>()
            var supportKept = 0
            var displayKept = 0
            for (text in next.texts) {
                when (text.role) {
                    TextRole.KICKER, TextRole.DECORATIVE_NUMBER -> {
                        changes += "scene ${scene.id} removed ${text.role.name.lowercase()} '${text.id}'"
                    }
                    TextRole.SUPPORT -> {
                        supportKept++
                        if (supportKept <= 1) {
                            keptTexts += text
                        } else {
                            warnings += "scene ${scene.id} support '${text.id}' cut; narration must carry it"
                            changes += "scene ${scene.id} removed extra support '${text.id}'"
                        }
                    }
                    TextRole.DISPLAY -> {
                        displayKept++
                        if (displayKept <= 1) {
                            keptTexts += text
                        } else {
                            warnings += "scene ${scene.id} display '${text.id}' cut; split the scene if it matters"
                            changes += "scene ${scene.id} removed extra display '${text.id}'"
                        }
                    }
                    else -> keptTexts += text
                }
            }
            next =
                next.copy(
                    texts =
                        keptTexts.map { text ->
                            if (text.gradient != null) {
                                changes += "scene ${scene.id} text '${text.id}' gradient fill -> solid ${ink.toHex()}"
                                text.copy(gradient = null, color = ink)
                            } else {
                                text
                            }
                        },
                )
            if (next.containers.maxCardDepth() > 1) {
                next = next.copy(containers = flattenCards(next.containers))
                changes += "scene ${scene.id} nested cards flattened to one surface"
            }
            if (next.background.kind == BackgroundKind.GRID_DECORATIVE) {
                next = next.copy(background = BackgroundSpec(kind = BackgroundKind.SOLID))
                changes += "scene ${scene.id} decorative grid removed"
            }
            if (next.background.kind == BackgroundKind.GRADIENT &&
                next.background.gradient?.isVioletBlue() == true
            ) {
                val solid = next.effectivePalette(result).background()?.color ?: RgbColor.BLACK
                next = next.copy(background = BackgroundSpec(kind = BackgroundKind.SOLID))
                changes += "scene ${scene.id} violet-blue gradient background -> solid ${solid.toHex()}"
            }
            next
        }
    return AdjustResult(result, command.verb, changes, warnings)
}

/** Flattens card nesting: inner cards become groups, keeping their children. */
public fun flattenCards(root: ContainerNode): ContainerNode {
    fun walk(
        node: ContainerNode,
        insideCard: Boolean,
    ): ContainerNode {
        val demoted =
            if (node.kind == ContainerKind.CARD && insideCard) {
                node.copy(kind = ContainerKind.GROUP, cornerRadiusPx = 0)
            } else {
                node
            }
        val nowInside = insideCard || demoted.kind == ContainerKind.CARD
        return demoted.copy(children = demoted.children.map { walk(it, nowInside) })
    }
    return walk(root, insideCard = false)
}

/**
 * Typeset: impose the account's declared faces and a coherent scale.
 * Display, support and caption sizes snap to a 1.25 modular scale anchored
 * at the caption floor; mono misuse is reassigned to the body face; text
 * elements adopt the face their role dictates.
 */
private fun adjustTypeset(
    design: VideoDesign,
    context: AccountContext,
    command: AdjustCommand,
): AdjustResult {
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()

    fun typeset(
        typography: Typography,
        where: String,
    ): Typography {
        var next = typography
        context.design.displayFont?.let { declared ->
            if (normalizeFontName(declared) != normalizeFontName(next.displayFont)) {
                changes += "$where display font '${next.displayFont}' -> '$declared' (DESIGN.md)"
                next = next.copy(displayFont = declared)
            }
        }
        context.design.bodyFont?.let { declared ->
            if (normalizeFontName(declared) != normalizeFontName(next.bodyFont)) {
                changes += "$where body font '${next.bodyFont}' -> '$declared' (DESIGN.md)"
                next = next.copy(bodyFont = declared)
            }
        }
        context.design.monoFont?.let { declared ->
            if (normalizeFontName(declared) != normalizeFontName(next.monoFont)) {
                changes += "$where mono font '${next.monoFont}' -> '$declared' (DESIGN.md)"
                next = next.copy(monoFont = declared)
            }
        }
        if (isDefaultLookingFont(next.displayFont) && context.design.defaultFontReason.isNullOrBlank()) {
            warnings += "$where display font '${next.displayFont}' still default-looking; " +
                "declare a face or a reason in DESIGN.md"
        }
        val scale = typeScale(next.captionSizePx)
        val snappedDisplay = nearestInScale(next.displaySizePx, scale)
        val snappedSupport = nearestInScale(next.supportSizePx, scale)
        if (snappedDisplay != next.displaySizePx) {
            changes += "$where display size ${next.displaySizePx}px -> ${snappedDisplay}px (modular scale)"
        }
        if (snappedSupport != next.supportSizePx) {
            changes += "$where support size ${next.supportSizePx}px -> ${snappedSupport}px (modular scale)"
        }
        return next.copy(
            displaySizePx = snappedDisplay,
            supportSizePx = snappedSupport,
            lineHeightRatio = next.lineHeightRatio.coerceIn(1.05, 1.3),
        )
    }

    var result = design
    if (command.sceneId == null) {
        result = result.copy(typography = typeset(result.typography, "video"))
    }
    result =
        mapScoped(result, command) { scene ->
            var next = scene
            if (command.sceneId != null || scene.typography != null) {
                next = next.copy(typography = typeset(next.effectiveTypography(design), "scene ${scene.id}"))
            }
            val typography = next.effectiveTypography(result)
            next =
                next.copy(
                    texts =
                        next.texts.map { text ->
                            val face =
                                when (text.role) {
                                    TextRole.DISPLAY -> typography.displayFont
                                    TextRole.CODE, TextRole.DATA -> typography.monoFont
                                    else -> typography.bodyFont
                                }
                            val size =
                                when (text.role) {
                                    TextRole.DISPLAY -> typography.displaySizePx
                                    TextRole.SUPPORT -> typography.supportSizePx
                                    TextRole.CAPTION -> typography.captionSizePx
                                    else -> text.sizePx
                                }
                            if (face != text.fontFamily || size != text.sizePx) {
                                changes += "scene ${scene.id} text '${text.id}' -> $face ${size}px"
                                text.copy(fontFamily = face, sizePx = size)
                            } else {
                                text
                            }
                        },
                )
            next
        }
    return AdjustResult(result, command.verb, changes, warnings)
}

/** Modular type scale (ratio 1.25) anchored at [basePx], eight steps up. */
public fun typeScale(basePx: Int): List<Int> {
    val steps = mutableListOf<Int>()
    var value = basePx.toDouble()
    repeat(9) {
        steps += value.roundToInt()
        value *= 1.25
    }
    return steps.distinct()
}

private fun nearestInScale(
    sizePx: Int,
    scale: List<Int>,
): Int = scale.minByOrNull { kotlin.math.abs(it - sizePx) } ?: sizePx

/**
 * Layout: geometry repairs. Caption bands move inside the safe zone,
 * caption size rises to the floor, text bounds clamp into the safe rect,
 * nested cards flatten and icon tiles above titles become plain groups.
 */
private fun adjustLayout(
    design: VideoDesign,
    command: AdjustCommand,
    thresholds: DesignThresholds,
): AdjustResult {
    val changes = mutableListOf<String>()
    val safe = design.canvas.safeRect()
    val result =
        mapScoped(design, command) { scene ->
            var next = scene
            next.captions?.let { captions ->
                var fixed = captions
                if (fixed.sizePx < thresholds.captionMinPx) {
                    changes += "scene ${scene.id} caption size ${fixed.sizePx}px -> ${thresholds.captionMinPx}px"
                    fixed = fixed.copy(sizePx = thresholds.captionMinPx)
                }
                if (!fixed.band.isInside(safe)) {
                    val clamped = fixed.band.clampedInside(safe)
                    changes += "scene ${scene.id} caption band y=${fixed.band.y}..${fixed.band.bottom} " +
                        "-> y=${clamped.y}..${clamped.bottom} (safe zone)"
                    fixed = fixed.copy(band = clamped)
                }
                if (fixed.maxLines > 2) {
                    changes += "scene ${scene.id} caption max lines ${fixed.maxLines} -> 2"
                    fixed = fixed.copy(maxLines = 2)
                }
                next = next.copy(captions = fixed)
            }
            next =
                next.copy(
                    texts =
                        next.texts.map { text ->
                            val bounds = text.bounds
                            if (bounds != null && !bounds.isInside(safe)) {
                                val clamped = bounds.clampedInside(safe)
                                changes += "scene ${scene.id} text '${text.id}' bounds clamped into safe zone"
                                text.copy(bounds = clamped)
                            } else {
                                text
                            }
                        },
                )
            if (next.containers.maxCardDepth() > thresholds.maxCardDepth) {
                next = next.copy(containers = flattenCards(next.containers))
                changes += "scene ${scene.id} card depth reduced to ${thresholds.maxCardDepth}"
            }
            val demotedTiles = next.containers.flatten().count { it.iconTileAboveTitle }
            if (demotedTiles > 0) {
                next =
                    next.copy(
                        containers =
                            next.containers.mapNodes { node ->
                                if (node.iconTileAboveTitle) {
                                    node.copy(
                                        kind = ContainerKind.GROUP,
                                        iconTileAboveTitle = false,
                                        cornerRadiusPx = 0,
                                    )
                                } else {
                                    node
                                }
                            },
                    )
                changes += "scene ${scene.id} $demotedTiles icon tile(s) above title demoted to inline group"
            }
            next
        }
    return AdjustResult(result, command.verb, changes, emptyList())
}

/**
 * Animate: motion discipline. Undeclared bounce/elastic become exponential
 * ease-out, long linear entrances become cubic ease-out, authored moments
 * cap at one, a scene with no motion gains a single declared entrance, and
 * every scene gains a reduced-motion variant.
 */
private fun adjustAnimate(
    design: VideoDesign,
    command: AdjustCommand,
    thresholds: DesignThresholds,
): AdjustResult {
    val changes = mutableListOf<String>()
    val result =
        mapScoped(design, command) { scene ->
            val motion = scene.motion
            var easings =
                motion.easings.map { use ->
                    when {
                        use.kind.isOvershooting && !use.declaredInRecipe -> {
                            changes += "scene ${scene.id} '${use.targetId}' ${use.kind.name.lowercase()} " +
                                "-> exponential ease-out (was undeclared)"
                            use.copy(kind = EasingKind.EXPONENTIAL_OUT)
                        }
                        use.kind == EasingKind.LINEAR && use.durationMs > 300 -> {
                            changes += "scene ${scene.id} '${use.targetId}' linear ${use.durationMs}ms -> cubic ease-out"
                            use.copy(kind = EasingKind.CUBIC_OUT)
                        }
                        else -> use
                    }
                }
            if (easings.isEmpty()) {
                val target = scene.textsByRole(TextRole.DISPLAY).firstOrNull()?.id ?: "scene"
                easings =
                    listOf(
                        EasingUse(
                            kind = EasingKind.EXPONENTIAL_OUT,
                            targetId = target,
                            declaredInRecipe = true,
                            durationMs = 450,
                        ),
                    )
                changes += "scene ${scene.id} gained one declared exponential ease-out entrance on '$target'"
            }
            var moments = motion.authoredMoments
            if (moments > thresholds.maxAuthoredMomentsPerScene) {
                changes += "scene ${scene.id} authored moments $moments -> ${thresholds.maxAuthoredMomentsPerScene}"
                moments = thresholds.maxAuthoredMomentsPerScene
            }
            if (moments == 0) {
                moments = 1
                changes += "scene ${scene.id} authored moments 0 -> 1"
            }
            var reduced = motion.hasReducedMotionVariant
            if (!reduced) {
                reduced = true
                changes += "scene ${scene.id} reduced-motion variant declared"
            }
            scene.copy(
                motion =
                    motion.copy(
                        easings = easings,
                        authoredMoments = moments,
                        hasReducedMotionVariant = reduced,
                    ),
            )
        }
    return AdjustResult(result, command.verb, changes, emptyList())
}

/**
 * Polish: consistency pass. Neutrals re-derive from background and ink,
 * corner radii snap to the token set, caption size meets the floor, type
 * sizes snap to the modular scale and tracking/leading land in range.
 * Polish never changes content or hierarchy, only finish.
 */
private fun adjustPolish(
    design: VideoDesign,
    command: AdjustCommand,
    thresholds: DesignThresholds,
): AdjustResult {
    val changes = mutableListOf<String>()
    val radiusTokens = listOf(0, 8, 16, 24, 32, 48)

    fun polishPalette(
        palette: Palette,
        where: String,
    ): Palette {
        val background = palette.background()?.color ?: return palette
        val ink = palette.ink()?.color ?: return palette
        val neutrals = palette.neutrals()
        if (neutrals.isEmpty()) return palette
        var next = palette
        neutrals.forEachIndexed { index, neutral ->
            val fraction = (index + 1).toDouble() / (neutrals.size + 1)
            val derived = background.blend(ink, fraction).asNeutral()
            if (derived.distanceTo(neutral.color) > 6.0) {
                changes += "$where neutral '${neutral.name}' ${neutral.color.toHex()} -> " +
                    "derived ${derived.toHex()}"
                next = next.withColor(neutral.copy(color = derived))
            }
        }
        return next
    }

    var result = design
    if (command.sceneId == null) {
        result = result.copy(palette = polishPalette(result.palette, "video"))
    }
    result =
        mapScoped(result, command) { scene ->
            var next = scene
            if (command.sceneId != null || scene.palette != null) {
                next = next.copy(palette = polishPalette(next.effectivePalette(design), "scene ${scene.id}"))
            }
            val snappedRadii = next.containers.flatten().count { it.cornerRadiusPx !in radiusTokens }
            if (snappedRadii > 0) {
                next =
                    next.copy(
                        containers =
                            next.containers.mapNodes { node ->
                                val snapped =
                                    radiusTokens.minByOrNull { kotlin.math.abs(it - node.cornerRadiusPx) }
                                        ?: node.cornerRadiusPx
                                node.copy(cornerRadiusPx = snapped)
                            },
                    )
                changes += "scene ${scene.id} $snappedRadii corner radius value(s) snapped to tokens"
            }
            next.captions?.let { captions ->
                if (captions.sizePx < thresholds.captionMinPx) {
                    changes += "scene ${scene.id} caption size ${captions.sizePx}px -> ${thresholds.captionMinPx}px"
                    next = next.copy(captions = captions.copy(sizePx = thresholds.captionMinPx))
                }
            }
            next
        }
    return AdjustResult(result, command.verb, changes, emptyList())
}

/**
 * Harden: make the design survive the measured rules. Text colors adjust
 * the minimum amount to reach contrast against their scene background,
 * captions enter the safe zone at legal size, the first scene gains a hook
 * from its display phrase when missing, and unfixable cases (no idea, no
 * proof beat, impossible contrast) are warnings for a human, never faked.
 */
private fun adjustHarden(
    design: VideoDesign,
    context: AccountContext,
    command: AdjustCommand,
    thresholds: DesignThresholds,
): AdjustResult {
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    val safe = design.canvas.safeRect()
    val firstSceneId = design.scenes.firstOrNull()?.id
    val result =
        mapScoped(design, command) { scene ->
            var next = scene
            if (scene.idea.isNullOrBlank()) {
                warnings += "scene ${scene.id} has no declared idea; harden cannot invent one"
            }
            if (scene.proofBeat.isNullOrBlank()) {
                warnings += "scene ${scene.id} has no proof beat; harden cannot invent one"
            }
            val background = next.effectivePalette(design).background()?.color
            if (background != null) {
                next =
                    next.copy(
                        texts =
                            next.texts.map { text ->
                                if (text.gradient != null) {
                                    changes += "scene ${scene.id} text '${text.id}' gradient fill removed for legibility"
                                    return@map text.copy(gradient = null)
                                }
                                val required =
                                    if (text.sizePx >= thresholds.largeTextMinPx) {
                                        thresholds.contrastLarge
                                    } else {
                                        thresholds.contrastNormal
                                    }
                                if (text.color.contrastRatio(background) >= required) {
                                    text
                                } else {
                                    val fixed = adjustForContrast(text.color, background, required)
                                    if (fixed == null) {
                                        warnings += "scene ${scene.id} text '${text.id}' cannot reach " +
                                            "${formatRatio(required)} on ${background.toHex()} by lightness alone"
                                        text
                                    } else {
                                        changes += "scene ${scene.id} text '${text.id}' ${text.color.toHex()} -> " +
                                            "${fixed.toHex()} (contrast ${formatRatio(fixed.contrastRatio(background))})"
                                        text.copy(color = fixed)
                                    }
                                }
                            },
                    )
            }
            next.captions?.let { captions ->
                var fixed = captions
                if (fixed.sizePx < thresholds.captionMinPx) {
                    changes += "scene ${scene.id} caption size ${fixed.sizePx}px -> ${thresholds.captionMinPx}px"
                    fixed = fixed.copy(sizePx = thresholds.captionMinPx)
                }
                if (!fixed.band.isInside(safe)) {
                    val clamped = fixed.band.clampedInside(safe)
                    changes += "scene ${scene.id} caption band moved into safe zone"
                    fixed = fixed.copy(band = clamped)
                }
                val captionGround = fixed.backdropColor ?: background
                if (captionGround != null &&
                    fixed.color.contrastRatio(captionGround) < thresholds.contrastNormal
                ) {
                    val legal = adjustForContrast(fixed.color, captionGround, thresholds.contrastNormal)
                    if (legal != null) {
                        changes += "scene ${scene.id} caption color ${fixed.color.toHex()} -> ${legal.toHex()}"
                        fixed = fixed.copy(color = legal)
                    }
                }
                next = next.copy(captions = fixed)
            }
            if (scene.id == firstSceneId && next.hookText.isNullOrBlank()) {
                val display = next.textsByRole(TextRole.DISPLAY).firstOrNull()
                if (display != null) {
                    changes += "scene ${scene.id} hook declared from display phrase '${display.id}'"
                    next = next.copy(hookText = display.text)
                } else {
                    warnings += "first scene has no hook and no display phrase to promote"
                }
            }
            if (context.design.bans(DesignBan.DECORATIVE_GRID) &&
                next.background.kind == BackgroundKind.GRID_DECORATIVE
            ) {
                next = next.copy(background = BackgroundSpec(kind = BackgroundKind.SOLID))
                changes += "scene ${scene.id} banned decorative grid removed"
            }
            next
        }
    return AdjustResult(result, command.verb, changes, warnings)
}

/**
 * Adapt: re-target the design to another canvas (9:16, 1:1, 16:9 or a
 * declared custom canvas). Type sizes scale by the smaller axis ratio so
 * nothing overflows, bounds and caption bands scale per axis and clamp
 * into the new safe zone, and caption size never drops below the floor
 * scaled to the new height.
 */
private fun adjustAdapt(
    design: VideoDesign,
    command: AdjustCommand,
): AdjustResult {
    val target = command.targetCanvas ?: CanvasSpec.SQUARE_1_1
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    if (target == design.canvas) {
        return AdjustResult(design, command.verb, emptyList(), listOf("already on the target canvas"))
    }
    val scaleX = target.width.toDouble() / design.canvas.width
    val scaleY = target.height.toDouble() / design.canvas.height
    val typeScaleFactor = min(scaleX, scaleY)
    changes += "canvas ${design.canvas.width}x${design.canvas.height} -> ${target.width}x${target.height}"

    fun adaptTypography(
        typography: Typography,
        where: String,
    ): Typography {
        val adapted =
            typography.copy(
                displaySizePx = scalePx(typography.displaySizePx, typeScaleFactor, minimum = 32),
                supportSizePx = scalePx(typography.supportSizePx, typeScaleFactor, minimum = 20),
                captionSizePx = scalePx(typography.captionSizePx, typeScaleFactor, minimum = 24),
            )
        if (adapted != typography) {
            changes += "$where type sizes scaled by ${formatDecimal(typeScaleFactor)}"
        }
        return adapted
    }
    val safe = target.safeRect()
    var result =
        design.copy(
            canvas = target,
            typography = adaptTypography(design.typography, "video"),
        )
    result =
        result.mapScenes { scene ->
            var next = scene
            if (scene.typography != null) {
                next = next.copy(typography = adaptTypography(scene.typography, "scene ${scene.id}"))
            }
            next =
                next.copy(
                    texts =
                        next.texts.map { text ->
                            text.copy(
                                sizePx = scalePx(text.sizePx, typeScaleFactor, minimum = 16),
                                bounds = text.bounds?.scaled(scaleX, scaleY)?.clampedInside(safe),
                            )
                        },
                )
            next.captions?.let { captions ->
                val band = captions.band.scaled(scaleX, scaleY).clampedInside(safe)
                val size = scalePx(captions.sizePx, typeScaleFactor, minimum = 24)
                changes += "scene ${scene.id} caption band adapted to y=${band.y}..${band.bottom} at ${size}px"
                next = next.copy(captions = captions.copy(band = band, sizePx = size))
            }
            if (next.texts.any { it.bounds != null && !it.bounds.isInside(safe) }) {
                warnings += "scene ${scene.id} has text that cannot fit the new safe zone at declared sizes"
            }
            next
        }
    return AdjustResult(result, command.verb, changes, warnings)
}
