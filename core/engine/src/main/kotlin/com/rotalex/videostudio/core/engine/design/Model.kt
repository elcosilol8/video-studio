package com.rotalex.videostudio.core.engine.design

/**
 * Declared scene model for design checking. This is the recipe-level
 * description of a video *before* rendering: what each scene claims to say,
 * which palette and type it uses, how containers nest, how it moves and
 * where captions sit. Rules D-01..D-09 and the declared half of D-14 read
 * only this model; measured rules read [FrameMeasurements] instead.
 *
 * The model is immutable and every adjustment command is a pure
 * transformation over it, so a design can be checked, adjusted and
 * re-checked without touching the renderer.
 */

/** Axis-aligned rectangle in canvas pixels, origin at the top-left. */
public data class Rect(
    public val x: Int,
    public val y: Int,
    public val width: Int,
    public val height: Int,
) {
    init {
        require(width >= 0) { "rect width must be >= 0: $width" }
        require(height >= 0) { "rect height must be >= 0: $height" }
    }

    public val right: Int get() = x + width
    public val bottom: Int get() = y + height
    public val centerX: Int get() = x + width / 2
    public val centerY: Int get() = y + height / 2

    /** True when this rect lies fully inside [other], edges inclusive. */
    public fun isInside(other: Rect): Boolean = x >= other.x && y >= other.y && right <= other.right && bottom <= other.bottom

    /** Intersection area in square pixels; zero when the rects do not overlap. */
    public fun overlapArea(other: Rect): Int {
        val overlapWidth = minOf(right, other.right) - maxOf(x, other.x)
        val overlapHeight = minOf(bottom, other.bottom) - maxOf(y, other.y)
        return if (overlapWidth <= 0 || overlapHeight <= 0) 0 else overlapWidth * overlapHeight
    }

    /** Moves the rect the minimum amount so it fits inside [bounds] when it can. */
    public fun clampedInside(bounds: Rect): Rect {
        val newX =
            when {
                width >= bounds.width -> bounds.x
                x < bounds.x -> bounds.x
                right > bounds.right -> bounds.right - width
                else -> x
            }
        val newY =
            when {
                height >= bounds.height -> bounds.y
                y < bounds.y -> bounds.y
                bottom > bounds.bottom -> bounds.bottom - height
                else -> y
            }
        return copy(x = newX, y = newY)
    }

    /** Scales position and size by independent axis factors, rounding to pixels. */
    public fun scaled(
        scaleX: Double,
        scaleY: Double,
    ): Rect =
        Rect(
            x = (x * scaleX).toInt(),
            y = (y * scaleY).toInt(),
            width = (width * scaleX).toInt(),
            height = (height * scaleY).toInt(),
        )
}

/**
 * Canvas geometry plus platform safe zones. Defaults are the vertical
 * 1080x1920 reel canvas with the top 220px and bottom 420px reserved for
 * platform chrome (rule D-11); other formats declare their own zones.
 */
public data class CanvasSpec(
    public val width: Int = 1080,
    public val height: Int = 1920,
    public val safeTopPx: Int = 220,
    public val safeBottomPx: Int = 420,
    public val safeLeftPx: Int = 48,
    public val safeRightPx: Int = 48,
) {
    init {
        require(width > 0 && height > 0) { "canvas must be positive: ${width}x$height" }
        require(safeTopPx >= 0 && safeBottomPx >= 0) { "safe zones must be >= 0" }
        require(safeTopPx + safeBottomPx < height) { "vertical safe zones swallow the canvas" }
        require(safeLeftPx + safeRightPx < width) { "horizontal safe zones swallow the canvas" }
    }

    /** The rectangle content may occupy without colliding with platform UI. */
    public fun safeRect(): Rect =
        Rect(
            x = safeLeftPx,
            y = safeTopPx,
            width = width - safeLeftPx - safeRightPx,
            height = height - safeTopPx - safeBottomPx,
        )

    public companion object {
        public val VERTICAL_9_16: CanvasSpec = CanvasSpec()
        public val SQUARE_1_1: CanvasSpec =
            CanvasSpec(width = 1080, height = 1080, safeTopPx = 120, safeBottomPx = 160)
        public val HORIZONTAL_16_9: CanvasSpec =
            CanvasSpec(width = 1920, height = 1080, safeTopPx = 72, safeBottomPx = 96)
    }
}

/** Role a palette color plays; rule D-02 counts [ACCENT] entries. */
public enum class ColorRole { BACKGROUND, INK, ACCENT, NEUTRAL, EXTRA }

/** One named palette entry. Names are what tokens and reports cite. */
public data class PaletteColor(
    public val name: String,
    public val color: RgbColor,
    public val role: ColorRole,
) {
    init {
        require(name.isNotBlank()) { "palette color name must not be blank" }
    }
}

/**
 * A scene or video palette: background + ink + one accent, plus neutrals
 * derived from those. Extra saturated colors are representable on purpose;
 * rule D-02 is what judges them, the model does not hide the defect.
 */
public data class Palette(
    public val colors: List<PaletteColor>,
) {
    public fun byRole(role: ColorRole): List<PaletteColor> = colors.filter { it.role == role }

    public fun background(): PaletteColor? = byRole(ColorRole.BACKGROUND).firstOrNull()

    public fun ink(): PaletteColor? = byRole(ColorRole.INK).firstOrNull()

    public fun accents(): List<PaletteColor> = byRole(ColorRole.ACCENT)

    public fun neutrals(): List<PaletteColor> = byRole(ColorRole.NEUTRAL)

    public fun extras(): List<PaletteColor> = byRole(ColorRole.EXTRA)

    /** Saturated colors that are neither background nor ink: accent candidates. */
    public fun saturatedNonGround(): List<PaletteColor> =
        colors.filter {
            it.role != ColorRole.BACKGROUND && it.role != ColorRole.INK && !it.color.isNeutral()
        }

    public fun colorNamed(name: String): PaletteColor? = colors.firstOrNull { it.name.equals(name, ignoreCase = true) }

    public fun withColor(replacement: PaletteColor): Palette =
        Palette(
            colors.map { if (it.name.equals(replacement.name, ignoreCase = true)) replacement else it },
        )

    public companion object {
        /** Builds the canonical background/ink/accent palette with derived neutrals. */
        public fun of(
            background: RgbColor,
            ink: RgbColor,
            accent: RgbColor,
            neutralSteps: Int = 3,
        ): Palette {
            val neutrals =
                (1..neutralSteps).map { step ->
                    val fraction = step.toDouble() / (neutralSteps + 1)
                    PaletteColor("neutral-$step", background.blend(ink, fraction).asNeutral(), ColorRole.NEUTRAL)
                }
            return Palette(
                listOf(
                    PaletteColor("background", background, ColorRole.BACKGROUND),
                    PaletteColor("ink", ink, ColorRole.INK),
                    PaletteColor("accent", accent, ColorRole.ACCENT),
                ) + neutrals,
            )
        }
    }
}

/**
 * Typography declaration for a video or scene. Sizes are canvas pixels at
 * the declared canvas, so caption and display thresholds compare directly.
 */
public data class Typography(
    public val displayFont: String,
    public val bodyFont: String,
    public val monoFont: String,
    public val displaySizePx: Int,
    public val supportSizePx: Int,
    public val captionSizePx: Int,
    public val lineHeightRatio: Double = 1.12,
    public val displayTrackingEm: Double = -0.01,
    public val displayWeight: Int = 700,
    public val bodyWeight: Int = 400,
) {
    init {
        require(displayFont.isNotBlank() && bodyFont.isNotBlank() && monoFont.isNotBlank()) {
            "font family names must not be blank"
        }
        require(displaySizePx > 0 && supportSizePx > 0 && captionSizePx > 0) {
            "type sizes must be positive"
        }
        require(lineHeightRatio in 0.8..2.0) { "line height ratio out of range: $lineHeightRatio" }
        require(displayWeight in 100..900 && bodyWeight in 100..900) { "weights are 100..900" }
    }

    /** True when display text counts as WCAG large text at this size/weight. */
    public fun displayIsLargeText(largeTextMinPx: Int): Boolean = displaySizePx >= largeTextMinPx
}

/** What a text element is for; rules D-05, D-07 and D-09 key off this. */
public enum class TextRole {
    DISPLAY,
    SUPPORT,
    CAPTION,
    KICKER,
    CODE,
    DATA,
    LABEL,
    DECORATIVE_NUMBER,
}

/**
 * One declared text element. [gradient] non-null means the glyphs are filled
 * with a gradient (rule D-03). [bounds] is optional at authoring time; when
 * present, layout checks and the adapt command use it.
 */
public data class TextElement(
    public val id: String,
    public val role: TextRole,
    public val text: String,
    public val fontFamily: String,
    public val sizePx: Int,
    public val color: RgbColor,
    public val gradient: GradientSpec? = null,
    public val bold: Boolean = false,
    public val bounds: Rect? = null,
    public val uppercase: Boolean = false,
    public val letterSpacingEm: Double = 0.0,
) {
    init {
        require(id.isNotBlank()) { "text element id must not be blank" }
        require(sizePx > 0) { "text size must be positive: $sizePx" }
    }

    /** Word count of the visible text; the type budget rule uses phrases, not words. */
    public fun wordCount(): Int = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    /** Sentence-ending punctuation count, a cheap proxy for "more than one phrase". */
    public fun sentenceCount(): Int = text.count { it == '.' || it == '!' || it == '?' }
}

/** Container kinds; only [CARD] nesting is depth-limited by rule D-04. */
public enum class ContainerKind { SCENE_ROOT, CARD, PANEL, ICON_TILE, GROUP }

/**
 * Container tree of a scene. [titleId] names the text element this container
 * presents as its title, which is how the icon-tile-above-title pattern is
 * declared: an [ContainerKind.ICON_TILE] sibling rendered above the title.
 */
public data class ContainerNode(
    public val id: String,
    public val kind: ContainerKind,
    public val children: List<ContainerNode> = emptyList(),
    public val textIds: List<String> = emptyList(),
    public val titleId: String? = null,
    public val cornerRadiusPx: Int = 0,
    public val iconTileAboveTitle: Boolean = false,
) {
    init {
        require(id.isNotBlank()) { "container id must not be blank" }
        require(cornerRadiusPx >= 0) { "corner radius must be >= 0" }
    }

    /** Deepest card nesting below (and including) this node. Root alone is 0. */
    public fun maxCardDepth(): Int {
        val own = if (kind == ContainerKind.CARD) 1 else 0
        val below = children.maxOfOrNull { it.maxCardDepth() } ?: 0
        return own + below
    }

    /** All nodes in this subtree, depth-first, including this node. */
    public fun flatten(): List<ContainerNode> = listOf(this) + children.flatMap { it.flatten() }

    /** Nodes of the given kind anywhere in the subtree. */
    public fun findAll(kind: ContainerKind): List<ContainerNode> = flatten().filter { it.kind == kind }

    /** True when any card in the subtree contains another card at any depth. */
    public fun hasNestedCards(): Boolean = maxCardDepth() > 1

    /** Maps every node through [transform] bottom-up, preserving structure. */
    public fun mapNodes(transform: (ContainerNode) -> ContainerNode): ContainerNode {
        val mappedChildren = children.map { it.mapNodes(transform) }
        return transform(copy(children = mappedChildren))
    }
}

/** Easing families the motion rule distinguishes. */
public enum class EasingKind {
    EXPONENTIAL_OUT,
    CUBIC_OUT,
    QUARTIC_OUT,
    LINEAR,
    EASE_IN_OUT,
    BOUNCE,
    ELASTIC,
    BACK,
    SPRING,
    ;

    /** Overshooting easings are the ones D-08 requires to be declared. */
    public val isOvershooting: Boolean
        get() = this == BOUNCE || this == ELASTIC || this == BACK || this == SPRING

    public companion object {
        /** Parses recipe spellings such as `exponential-out`, `ease-out-expo`, `bounce`. */
        public fun parseOrNull(text: String): EasingKind? =
            when (text.trim().lowercase().replace('_', '-')) {
                "exponential-out", "ease-out-expo", "expo-out" -> EXPONENTIAL_OUT
                "cubic-out", "ease-out-cubic" -> CUBIC_OUT
                "quartic-out", "ease-out-quart" -> QUARTIC_OUT
                "linear" -> LINEAR
                "ease-in-out", "in-out" -> EASE_IN_OUT
                "bounce" -> BOUNCE
                "elastic" -> ELASTIC
                "back", "ease-out-back" -> BACK
                "spring" -> SPRING
                else -> null
            }
    }
}

/** One easing use; [declaredInRecipe] is the explicit opt-in D-08 demands. */
public data class EasingUse(
    public val kind: EasingKind,
    public val targetId: String,
    public val declaredInRecipe: Boolean = false,
    public val durationMs: Int = 450,
) {
    init {
        require(durationMs > 0) { "easing duration must be positive: $durationMs" }
    }
}

/**
 * Motion declaration of a scene. [authoredMoments] counts deliberately
 * choreographed beats; D-08 allows one per scene before it reads as noise.
 */
public data class MotionSpec(
    public val easings: List<EasingUse> = emptyList(),
    public val authoredMoments: Int = 1,
    public val hasReducedMotionVariant: Boolean = false,
    public val ambientLoop: Boolean = false,
) {
    init {
        require(authoredMoments >= 0) { "authored moments must be >= 0" }
    }

    public fun overshooting(): List<EasingUse> = easings.filter { it.kind.isOvershooting }

    public fun undeclaredOvershooting(): List<EasingUse> = overshooting().filter { !it.declaredInRecipe }
}

/** Background treatments; grid kinds are judged by rule D-14. */
public enum class BackgroundKind {
    SOLID,
    GRADIENT,
    GRID_DECORATIVE,
    GRID_MEASUREMENT,
    PATTERN,
    IMAGE,
    CANVAS_PROCEDURAL,
}

/**
 * Scene background. A measurement grid (canvas rulers, chart axes, editor
 * grid) is legitimate when [gridDeclaredAsMeasurement] says the grid carries
 * information; a decorative grid behind text is the D-14 advisory.
 */
public data class BackgroundSpec(
    public val kind: BackgroundKind = BackgroundKind.SOLID,
    public val gradient: GradientSpec? = null,
    public val gridDeclaredAsMeasurement: Boolean = false,
    public val gridCellPx: Int = 0,
) {
    init {
        require(kind != BackgroundKind.GRADIENT || gradient != null) {
            "a gradient background must declare its stops"
        }
        require(gridCellPx >= 0) { "grid cell size must be >= 0" }
    }

    public val isGrid: Boolean
        get() = kind == BackgroundKind.GRID_DECORATIVE || kind == BackgroundKind.GRID_MEASUREMENT
}

/**
 * Caption declaration: size, band placement and karaoke flag. Rule D-11
 * checks size and that [band] stays inside the canvas safe zone.
 */
public data class CaptionSpec(
    public val sizePx: Int,
    public val band: Rect,
    public val maxLines: Int = 2,
    public val karaoke: Boolean = true,
    public val color: RgbColor = RgbColor.WHITE,
    public val backdropColor: RgbColor? = null,
) {
    init {
        require(sizePx > 0) { "caption size must be positive: $sizePx" }
        require(maxLines in 1..4) { "caption max lines out of range: $maxLines" }
    }
}

/**
 * One scene of the declared design. [idea] and [proofBeat] are the shape
 * declaration rule D-01 requires: the single idea and the beat that proves
 * it on screen. [hookText] is what frame 0 must already show (D-12).
 * Scene-level [palette]/[typography] override the video-level ones.
 */
public data class Scene(
    public val id: String,
    public val durationMs: Int,
    public val idea: String? = null,
    public val proofBeat: String? = null,
    public val hookText: String? = null,
    public val palette: Palette? = null,
    public val typography: Typography? = null,
    public val texts: List<TextElement> = emptyList(),
    public val containers: ContainerNode = ContainerNode(id = "root", kind = ContainerKind.SCENE_ROOT),
    public val motion: MotionSpec = MotionSpec(),
    public val background: BackgroundSpec = BackgroundSpec(),
    public val captions: CaptionSpec? = null,
) {
    init {
        require(id.isNotBlank()) { "scene id must not be blank" }
        require(durationMs > 0) { "scene duration must be positive: $durationMs" }
    }

    public fun textsByRole(role: TextRole): List<TextElement> = texts.filter { it.role == role }

    public fun textById(id: String): TextElement? = texts.firstOrNull { it.id == id }

    /** Effective palette: scene override wins over the video palette. */
    public fun effectivePalette(video: VideoDesign): Palette = palette ?: video.palette

    /** Effective typography: scene override wins over the video typography. */
    public fun effectiveTypography(video: VideoDesign): Typography = typography ?: video.typography
}

/** Scope a waiver applies to: whole video, one scene, or one element. */
public sealed interface WaiverScope {
    public data object Video : WaiverScope

    public data class SceneScope(
        public val sceneId: String,
    ) : WaiverScope

    public data class ElementScope(
        public val sceneId: String,
        public val elementId: String,
    ) : WaiverScope
}

/**
 * A declared exception to one rule. [reason] is mandatory in spirit: an
 * empty reason is representable so the checker can fail it loudly instead
 * of the parser silently dropping the waiver.
 */
public data class Waiver(
    public val ruleId: String,
    public val scope: WaiverScope = WaiverScope.Video,
    public val reason: String = "",
) {
    public val hasReason: Boolean get() = reason.isNotBlank()
}

/**
 * The whole declared design of one video: canvas, account, global palette
 * and typography, scenes in order, and waivers. This is the unit the
 * checker, the gate, the score and the adjustment commands operate on.
 */
public data class VideoDesign(
    public val id: String,
    public val accountId: String,
    public val canvas: CanvasSpec = CanvasSpec.VERTICAL_9_16,
    public val palette: Palette,
    public val typography: Typography,
    public val scenes: List<Scene>,
    public val waivers: List<Waiver> = emptyList(),
) {
    init {
        require(id.isNotBlank()) { "video id must not be blank" }
        require(accountId.isNotBlank()) { "account id must not be blank" }
    }

    public val totalDurationMs: Int get() = scenes.sumOf { it.durationMs }

    public fun sceneById(id: String): Scene? = scenes.firstOrNull { it.id == id }

    /** Replaces one scene by id; unknown ids return the design unchanged. */
    public fun withScene(replacement: Scene): VideoDesign = copy(scenes = scenes.map { if (it.id == replacement.id) replacement else it })

    /** Maps every scene, preserving order and identity fields. */
    public fun mapScenes(transform: (Scene) -> Scene): VideoDesign = copy(scenes = scenes.map(transform))
}

/**
 * Structural problems that make a design un-checkable (exit code 2), as
 * opposed to design findings (exit code 1). Returns human-readable problems;
 * an empty list means the checker can run every declared rule.
 */
public fun validateDesign(design: VideoDesign): List<String> {
    val problems = mutableListOf<String>()
    if (design.scenes.isEmpty()) problems += "design declares no scenes"
    val sceneIds = design.scenes.map { it.id }
    val duplicateScenes =
        sceneIds
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
    if (duplicateScenes.isNotEmpty()) {
        problems += "duplicate scene ids: ${duplicateScenes.sorted().joinToString(", ")}"
    }
    for (scene in design.scenes) {
        val textIds = scene.texts.map { it.id }
        val duplicateTexts =
            textIds
                .groupingBy { it }
                .eachCount()
                .filterValues { it > 1 }
                .keys
        if (duplicateTexts.isNotEmpty()) {
            problems += "scene '${scene.id}' has duplicate text ids: ${duplicateTexts.sorted().joinToString(", ")}"
        }
        val palette = scene.effectivePalette(design)
        if (palette.background() == null) problems += "scene '${scene.id}' palette has no background color"
        if (palette.ink() == null) problems += "scene '${scene.id}' palette has no ink color"
        for (node in scene.containers.flatten()) {
            for (textId in node.textIds) {
                if (scene.textById(textId) == null) {
                    problems += "scene '${scene.id}' container '${node.id}' references unknown text '$textId'"
                }
            }
            if (node.titleId != null && scene.textById(node.titleId) == null) {
                problems += "scene '${scene.id}' container '${node.id}' references unknown title '${node.titleId}'"
            }
        }
    }
    if (design.palette.background() == null) problems += "video palette has no background color"
    if (design.palette.ink() == null) problems += "video palette has no ink color"
    return problems
}
