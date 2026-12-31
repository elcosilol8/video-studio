package com.rotalex.videostudio.core.engine.platform

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Number 102 — scene composition: layout regions for vertical video,
 * visual hierarchy scoring and element placement helpers.
 *
 * A 9:16 scene is divided into named regions (hook title, character,
 * content, captions, action). Placement is constraint-checked against
 * safe zones and overlap rules before rendering, so presets fail in the
 * design check instead of on a viewer's phone.
 */

/** Axis-aligned rectangle in normalized frame coordinates (0..1). */
public data class RectF(
    public val x: Double,
    public val y: Double,
    public val width: Double,
    public val height: Double,
) {
    init {
        platformRequire(width >= 0 && height >= 0, "rect.size", "rect size must not be negative")
    }

    public val right: Double get() = x + width
    public val bottom: Double get() = y + height
    public val centerX: Double get() = x + width / 2
    public val centerY: Double get() = y + height / 2
    public val area: Double get() = width * height

    public fun contains(
        pointX: Double,
        pointY: Double,
    ): Boolean = pointX in x..right && pointY in y..bottom

    public fun overlaps(other: RectF): Boolean = x < other.right && other.x < right && y < other.bottom && other.y < bottom

    public fun overlapArea(other: RectF): Double {
        val overlapWidth = min(right, other.right) - max(x, other.x)
        val overlapHeight = min(bottom, other.bottom) - max(y, other.y)
        return if (overlapWidth > 0 && overlapHeight > 0) overlapWidth * overlapHeight else 0.0
    }

    public fun intersection(other: RectF): RectF? {
        val left = max(x, other.x)
        val top = max(y, other.y)
        val width = min(right, other.right) - left
        val height = min(bottom, other.bottom) - top
        return if (width > 0 && height > 0) RectF(left, top, width, height) else null
    }

    public fun inset(
        horizontal: Double,
        vertical: Double,
    ): RectF = RectF(x + horizontal, y + vertical, max(0.0, width - 2 * horizontal), max(0.0, height - 2 * vertical))

    public fun translated(
        dx: Double,
        dy: Double,
    ): RectF = RectF(x + dx, y + dy, width, height)

    /** Scales around the center by [factor]. */
    public fun scaled(factor: Double): RectF {
        platformRequire(factor > 0, "rect.scale", "scale must be positive")
        val newWidth = width * factor
        val newHeight = height * factor
        return RectF(centerX - newWidth / 2, centerY - newHeight / 2, newWidth, newHeight)
    }

    /** Clamps the rect inside the unit frame, preserving size when possible. */
    public fun clampedToFrame(): RectF =
        RectF(
            x.coerceIn(0.0, max(0.0, 1.0 - width)),
            y.coerceIn(0.0, max(0.0, 1.0 - height)),
            min(width, 1.0),
            min(height, 1.0),
        )
}

/** Named scene region with its purpose and stacking order. */
public data class SceneRegion(
    public val id: String,
    public val rect: RectF,
    public val zOrder: Int,
    public val purpose: String,
    public val allowsText: Boolean,
)

/** Layout template: regions for one scene archetype. */
public data class SceneLayout(
    public val id: String,
    public val label: String,
    public val regions: List<SceneRegion>,
    public val description: String,
) {
    public fun region(id: String): SceneRegion =
        regions.firstOrNull { it.id == id }
            ?: throw PlatformException("layout.region", "layout '${this.id}' has no region '$id'")

    public fun textRegions(): List<SceneRegion> = regions.filter { it.allowsText }
}

/** An element placed into a region, with hierarchy weight. */
public data class PlacedElement(
    public val id: String,
    public val regionId: String,
    public val rect: RectF,
    public val importance: Double,
    public val isText: Boolean,
) {
    init {
        platformRequire(importance in 0.0..1.0, "placed.importance", "importance must be 0..1")
    }
}

/** Composition problems found in a placed scene. */
public data class CompositionReport(
    public val problems: List<String>,
    public val hierarchyScore: Int,
    public val balanceScore: Int,
) {
    public val ok: Boolean get() = problems.isEmpty()
}

/**
 * Checks a placed scene: elements inside their regions, text out of safe
 * zones, no unintended overlaps, and a clear visual hierarchy (one dominant
 * element, importance decreasing with size/position).
 */
public fun checkComposition(
    layout: SceneLayout,
    elements: List<PlacedElement>,
    safeZones: SafeZones = SafeZones.SHORT_FORM,
): CompositionReport {
    val problems = ArrayList<String>()
    val regionsById = layout.regions.associateBy { it.id }
    for (element in elements) {
        val region = regionsById[element.regionId]
        if (region == null) {
            problems.add("element '${element.id}' placed in unknown region '${element.regionId}'")
            continue
        }
        if (element.rect.x < region.rect.x - 0.001 ||
            element.rect.y < region.rect.y - 0.001 ||
            element.rect.right > region.rect.right + 0.001 ||
            element.rect.bottom > region.rect.bottom + 0.001
        ) {
            problems.add("element '${element.id}' escapes region '${region.id}'")
        }
        if (element.isText && !region.allowsText) {
            problems.add("text element '${element.id}' in region '${region.id}' which forbids text")
        }
        if (element.isText) {
            if (element.rect.y < safeZones.topFraction) {
                problems.add("text '${element.id}' under the top platform UI")
            }
            if (element.rect.bottom > 1.0 - safeZones.bottomFraction) {
                problems.add("text '${element.id}' under the bottom platform UI")
            }
            if (element.rect.right > 1.0 - safeZones.rightFraction) {
                problems.add("text '${element.id}' under the right action rail")
            }
        }
    }
    for (i in elements.indices) {
        for (j in i + 1 until elements.size) {
            val overlap = elements[i].rect.overlapArea(elements[j].rect)
            if (overlap > 0.002 && elements[i].isText && elements[j].isText) {
                problems.add("text elements '${elements[i].id}' and '${elements[j].id}' overlap")
            }
        }
    }
    val hierarchyScore = hierarchyScore(elements)
    val balanceScore = balanceScore(elements)
    if (elements.size >= 3 && hierarchyScore < 50) {
        problems.add("visual hierarchy is flat; make one element clearly dominant")
    }
    return CompositionReport(problems, hierarchyScore, balanceScore)
}

/**
 * Hierarchy score: the most important element should also be among the
 * largest and highest; importance should spread, not cluster.
 */
public fun hierarchyScore(elements: List<PlacedElement>): Int {
    if (elements.isEmpty()) return 0
    if (elements.size == 1) return 100
    val byImportance = elements.sortedByDescending { it.importance }
    val dominant = byImportance.first()
    val largestArea = elements.maxOf { it.rect.area }
    var score = 0
    if (dominant.rect.area >= largestArea * 0.8) score += 40
    val spread = byImportance.first().importance - byImportance.last().importance
    score += (spread * 40).toInt().coerceIn(0, 40)
    val distinctLevels = elements.map { (it.importance * 10).toInt() }.toSet().size
    score += min(20, distinctLevels * 5)
    return score.coerceIn(0, 100)
}

/** Balance score: visual weight (area x importance) left vs right, top vs bottom. */
public fun balanceScore(elements: List<PlacedElement>): Int {
    if (elements.isEmpty()) return 0
    var leftWeight = 0.0
    var rightWeight = 0.0
    var topWeight = 0.0
    var bottomWeight = 0.0
    for (element in elements) {
        val weight = element.rect.area * (0.3 + element.importance)
        if (element.rect.centerX < 0.5) leftWeight += weight else rightWeight += weight
        if (element.rect.centerY < 0.5) topWeight += weight else bottomWeight += weight
    }

    fun balance(
        a: Double,
        b: Double,
    ): Double {
        val total = a + b
        return if (total <= 0.0) 1.0 else 1.0 - abs(a - b) / total
    }
    val horizontal = balance(leftWeight, rightWeight)
    val vertical = balance(topWeight, bottomWeight)
    return ((horizontal * 0.6 + vertical * 0.4) * 100).toInt().coerceIn(0, 100)
}

/** Fits [contentAspect] (w/h) inside [region], letterboxed and centered. */
public fun fitInside(
    region: RectF,
    contentAspect: Double,
): RectF {
    platformRequire(contentAspect > 0, "fit.aspect", "aspect must be positive")
    val regionAspect = if (region.height == 0.0) 0.0 else region.width / region.height
    return if (contentAspect > regionAspect) {
        val height = region.width / contentAspect
        RectF(region.x, region.centerY - height / 2, region.width, height)
    } else {
        val width = region.height * contentAspect
        RectF(region.centerX - width / 2, region.y, width, region.height)
    }
}

/** Fills [region] with [contentAspect], cropping overflow (center crop). */
public fun fillRegion(
    region: RectF,
    contentAspect: Double,
): RectF {
    platformRequire(contentAspect > 0, "fit.aspect", "aspect must be positive")
    val regionAspect = if (region.height == 0.0) 0.0 else region.width / region.height
    return if (contentAspect > regionAspect) {
        val width = region.height * contentAspect
        RectF(region.centerX - width / 2, region.y, width, region.height)
    } else {
        val height = region.width / contentAspect
        RectF(region.x, region.centerY - height / 2, region.width, height)
    }
}

/** Stacks [count] rows inside [region] with [gapFraction] between them. */
public fun stackRows(
    region: RectF,
    count: Int,
    gapFraction: Double,
): List<RectF> {
    platformRequire(count > 0, "stack.count", "count must be positive")
    platformRequire(gapFraction >= 0, "stack.gap", "gap must not be negative")
    val totalGap = gapFraction * (count - 1)
    val rowHeight = (region.height - totalGap) / count
    platformRequire(rowHeight > 0, "stack.fit", "rows do not fit in region")
    return (0 until count).map { index ->
        RectF(region.x, region.y + index * (rowHeight + gapFraction), region.width, rowHeight)
    }
}

/** Splits [region] into [count] columns with [gapFraction] between them. */
public fun splitColumns(
    region: RectF,
    count: Int,
    gapFraction: Double,
): List<RectF> {
    platformRequire(count > 0, "stack.count", "count must be positive")
    platformRequire(gapFraction >= 0, "stack.gap", "gap must not be negative")
    val totalGap = gapFraction * (count - 1)
    val columnWidth = (region.width - totalGap) / count
    platformRequire(columnWidth > 0, "stack.fit", "columns do not fit in region")
    return (0 until count).map { index ->
        RectF(region.x + index * (columnWidth + gapFraction), region.y, columnWidth, region.height)
    }
}

/** Scene layout templates for vertical video. */
public object SceneLayouts {
    public val all: List<SceneLayout> =
        listOf(
            SceneLayout(
                id = "presenter-left",
                label = "Presenter left",
                regions =
                    listOf(
                        SceneRegion(
                            id = "title",
                            rect = RectF(0.06, 0.1, 0.88, 0.12),
                            zOrder = 3,
                            purpose = "hook title",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "character",
                            rect = RectF(0.02, 0.24, 0.42, 0.52),
                            zOrder = 2,
                            purpose = "presenter character",
                            allowsText = false,
                        ),
                        SceneRegion(
                            id = "content",
                            rect = RectF(0.46, 0.24, 0.48, 0.52),
                            zOrder = 1,
                            purpose = "main content/card",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "captions",
                            rect = RectF(0.06, 0.68, 0.8, 0.1),
                            zOrder = 4,
                            purpose = "karaoke captions",
                            allowsText = true,
                        ),
                    ),
                description = "character left, content right, captions bottom",
            ),
            SceneLayout(
                id = "presenter-center",
                label = "Presenter center",
                regions =
                    listOf(
                        SceneRegion(
                            id = "title",
                            rect = RectF(0.06, 0.1, 0.88, 0.12),
                            zOrder = 3,
                            purpose = "hook title",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "character",
                            rect = RectF(0.2, 0.24, 0.6, 0.52),
                            zOrder = 2,
                            purpose = "presenter character",
                            allowsText = false,
                        ),
                        SceneRegion(
                            id = "captions",
                            rect = RectF(0.06, 0.68, 0.8, 0.1),
                            zOrder = 4,
                            purpose = "karaoke captions",
                            allowsText = true,
                        ),
                    ),
                description = "character centered, title top, captions bottom",
            ),
            SceneLayout(
                id = "content-full",
                label = "Content full",
                regions =
                    listOf(
                        SceneRegion(
                            id = "title",
                            rect = RectF(0.06, 0.1, 0.88, 0.1),
                            zOrder = 3,
                            purpose = "hook title",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "content",
                            rect = RectF(0.04, 0.22, 0.92, 0.54),
                            zOrder = 1,
                            purpose = "full-bleed content",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "character",
                            rect = RectF(0.62, 0.52, 0.34, 0.26),
                            zOrder = 2,
                            purpose = "corner character",
                            allowsText = false,
                        ),
                        SceneRegion(
                            id = "captions",
                            rect = RectF(0.06, 0.68, 0.8, 0.1),
                            zOrder = 4,
                            purpose = "karaoke captions",
                            allowsText = true,
                        ),
                    ),
                description = "content dominates, character corner",
            ),
            SceneLayout(
                id = "split-compare",
                label = "Split compare",
                regions =
                    listOf(
                        SceneRegion(
                            id = "title",
                            rect = RectF(0.06, 0.1, 0.88, 0.12),
                            zOrder = 3,
                            purpose = "comparison title",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "left",
                            rect = RectF(0.04, 0.26, 0.44, 0.44),
                            zOrder = 1,
                            purpose = "option A",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "right",
                            rect = RectF(0.52, 0.26, 0.44, 0.44),
                            zOrder = 1,
                            purpose = "option B",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "captions",
                            rect = RectF(0.06, 0.72, 0.8, 0.1),
                            zOrder = 4,
                            purpose = "karaoke captions",
                            allowsText = true,
                        ),
                    ),
                description = "before/after or A/B comparison",
            ),
            SceneLayout(
                id = "list-stack",
                label = "List stack",
                regions =
                    listOf(
                        SceneRegion(
                            id = "title",
                            rect = RectF(0.06, 0.1, 0.88, 0.12),
                            zOrder = 3,
                            purpose = "list title",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "list",
                            rect = RectF(0.08, 0.26, 0.62, 0.48),
                            zOrder = 1,
                            purpose = "stacked items",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "character",
                            rect = RectF(0.7, 0.4, 0.28, 0.36),
                            zOrder = 2,
                            purpose = "side character",
                            allowsText = false,
                        ),
                        SceneRegion(
                            id = "captions",
                            rect = RectF(0.06, 0.76, 0.8, 0.08),
                            zOrder = 4,
                            purpose = "karaoke captions",
                            allowsText = true,
                        ),
                    ),
                description = "numbered list with character side",
            ),
            SceneLayout(
                id = "quote-focus",
                label = "Quote focus",
                regions =
                    listOf(
                        SceneRegion(
                            id = "quote",
                            rect = RectF(0.08, 0.28, 0.84, 0.34),
                            zOrder = 2,
                            purpose = "the quote",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "attribution",
                            rect = RectF(0.08, 0.64, 0.84, 0.06),
                            zOrder = 2,
                            purpose = "who said it",
                            allowsText = true,
                        ),
                        SceneRegion(
                            id = "character",
                            rect = RectF(0.36, 0.72, 0.28, 0.2),
                            zOrder = 1,
                            purpose = "small character",
                            allowsText = false,
                        ),
                    ),
                description = "big quote, small character",
            ),
        )

    private val byId: Map<String, SceneLayout> = all.associateBy { it.id }

    public fun find(id: String): SceneLayout? = byId[id]

    public fun require(id: String): SceneLayout = byId[id] ?: throw PlatformException("layout.unknown", "unknown layout '$id'")
}
