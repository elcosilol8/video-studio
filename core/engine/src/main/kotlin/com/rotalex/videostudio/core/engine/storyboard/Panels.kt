package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Storyboard panel model and deterministic page layout.
 *
 * A panel wraps one shot with a caption block and a placeholder drawing:
 * a list of vector primitives (rects, circles, lines, labels) computed
 * purely from the shot's size/angle/movement/subjects, so a renderer can
 * draw a meaningful thumbnail without any image assets and golden tests
 * can compare the primitive list exactly. Coordinates are normalized
 * 0..1 inside the panel frame; layout places panels on pages in reading
 * order with fixed gutters — same input, same geometry, always.
 */

/** Vector primitive inside a panel frame, normalized coordinates. */
sealed interface DrawPrimitive {
    data class Rect(
        val x: Double,
        val y: Double,
        val w: Double,
        val h: Double,
        val fill: String,
        val stroke: String = "",
    ) : DrawPrimitive

    data class Circle(
        val cx: Double,
        val cy: Double,
        val r: Double,
        val fill: String,
        val stroke: String = "",
    ) : DrawPrimitive

    data class Line(
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
        val stroke: String,
        val width: Double = 1.0,
    ) : DrawPrimitive

    data class Arrow(
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
        val stroke: String,
    ) : DrawPrimitive

    data class Label(
        val x: Double,
        val y: Double,
        val text: String,
        val size: Double = 0.045,
        val anchor: String = "middle",
    ) : DrawPrimitive
}

/** One storyboard panel: shot reference, caption and drawing. */
data class Panel(
    val id: String,
    val shotId: String,
    val sceneNumber: Int,
    val caption: String,
    val dialogueExcerpt: String,
    val durationSeconds: Double,
    val aspect: AspectRatio,
    val drawing: List<DrawPrimitive>,
) {
    init {
        StoryboardIds.requireValid(id, "panel id")
    }
}

/** Page geometry for panel layout. Units are abstract points. */
data class PageSpec(
    val pageWidth: Double = 1190.0, // A4 landscape-ish points
    val pageHeight: Double = 842.0,
    val margin: Double = 36.0,
    val gutterX: Double = 18.0,
    val gutterY: Double = 18.0,
    val columns: Int = 3,
    val captionHeight: Double = 54.0,
    val headerHeight: Double = 30.0,
) {
    init {
        require(pageWidth > 0 && pageHeight > 0) { "page size must be > 0" }
        require(columns >= 1) { "columns must be >= 1" }
        require(margin >= 0 && gutterX >= 0 && gutterY >= 0) {
            "margins/gutters must be >= 0"
        }
    }

    val contentWidth: Double get() = pageWidth - 2 * margin
    val contentHeight: Double get() = pageHeight - 2 * margin - headerHeight

    fun cellWidth(): Double = (contentWidth - gutterX * (columns - 1)) / columns

    /** Rows that fit for panels of [aspect] plus caption blocks. */
    fun rowsPerPage(aspect: AspectRatio): Int {
        val frameHeight = cellWidth() / aspect.ratio
        val cellHeight = frameHeight + captionHeight
        val rows =
            ((contentHeight + gutterY) / (cellHeight + gutterY))
                .toInt()
        return max(1, rows)
    }

    fun panelsPerPage(aspect: AspectRatio): Int = columns * rowsPerPage(aspect)
}

/** A panel placed on a page: frame rect + caption rect. */
data class PlacedPanel(
    val panel: Panel,
    val page: Int,
    val row: Int,
    val column: Int,
    val x: Double,
    val y: Double,
    val frameWidth: Double,
    val frameHeight: Double,
    val captionY: Double,
    val captionHeight: Double,
) {
    val right: Double get() = x + frameWidth
    val bottom: Double get() = captionY + captionHeight
}

/** Full laid-out storyboard: pages of placed panels. */
data class StoryboardLayout(
    val pages: List<List<PlacedPanel>>,
    val spec: PageSpec,
    val aspect: AspectRatio,
) {
    val pageCount: Int get() = pages.size
    val panelCount: Int get() = pages.sumOf { it.size }

    fun allPlaced(): List<PlacedPanel> = pages.flatten()

    /** Reading-order index of a panel id, or -1. */
    fun indexOf(panelId: String): Int = allPlaced().indexOfFirst { it.panel.id == panelId }
}

object StoryboardPanels {
    /** Palette for placeholder drawings (hex, renderer-agnostic). */
    object Palette {
        const val SKY = "#BFE3F2"
        const val INTERIOR = "#E8E0D0"
        const val GROUND = "#8A9A5B"
        const val FLOOR = "#C9B18C"
        const val FIGURE = "#24304A"
        const val FIGURE_ALT = "#7A2E2E"
        const val ACCENT = "#FFC300"
        const val INK = "#101418"
        const val PAPER = "#FFFFFF"
    }

    /**
     * Builds panels from a shot list. Caption format:
     * `sc001-s02 · MCU · 35mm · 3.4s — summary`.
     */
    fun panelsFromShots(
        shots: List<Shot>,
        aspect: AspectRatio = AspectRatio.VERTICAL_9_16,
        maxDialogueChars: Int = 110,
    ): List<Panel> =
        shots.mapIndexed { i, shot ->
            Panel(
                id = StoryboardIds.panelId(i + 1),
                shotId = shot.id,
                sceneNumber = shot.sceneNumber,
                caption = captionFor(shot),
                dialogueExcerpt = excerpt(shot.dialogueText, maxDialogueChars),
                durationSeconds = shot.durationSeconds,
                aspect = aspect,
                drawing = drawingFor(shot, aspect),
            )
        }

    fun captionFor(shot: Shot): String {
        val sb = StringBuilder()
        sb.append(shot.id)
        sb.append(" · ").append(shot.size.label)
        sb.append(" · ").append(shot.lensMm).append("mm")
        sb.append(" · ").append(StoryboardMath.formatTimecode(shot.durationSeconds))
        if (shot.movement != CameraMovement.STATIC) {
            sb.append(" · ").append(shot.movement.label)
        }
        if (shot.description.isNotBlank()) {
            sb.append(" — ").append(shot.description)
        }
        return sb.toString()
    }

    /** Truncates at a word boundary with an ellipsis. */
    fun excerpt(
        text: String,
        maxChars: Int,
    ): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        if (flat.length <= maxChars) return flat
        val cut = flat.lastIndexOf(' ', maxChars - 1)
        return flat.substring(0, if (cut > 20) cut else maxChars - 1) + "…"
    }

    /**
     * Deterministic placeholder drawing for a shot:
     * background split by interior/exterior hint in the description,
     * horizon by angle, figures sized/placed by shot scale and subject
     * count, movement arrow, direction arrow, size label.
     */
    fun drawingFor(
        shot: Shot,
        aspect: AspectRatio,
    ): List<DrawPrimitive> {
        val prims = mutableListOf<DrawPrimitive>()
        val exterior =
            shot.description.uppercase().contains("EXT.") ||
                shot.size == ShotSize.EXTREME_WIDE
        val horizon =
            when (shot.angle) {
                CameraAngle.HIGH, CameraAngle.OVERHEAD -> 0.30
                CameraAngle.LOW -> 0.72
                else -> 0.58
            }
        prims.add(
            DrawPrimitive.Rect(
                0.0,
                0.0,
                1.0,
                horizon,
                if (exterior) Palette.SKY else Palette.INTERIOR,
            ),
        )
        prims.add(
            DrawPrimitive.Rect(
                0.0,
                horizon,
                1.0,
                1.0 - horizon,
                if (exterior) Palette.GROUND else Palette.FLOOR,
            ),
        )
        if (exterior) {
            // Sun disc, position fixed for determinism.
            prims.add(DrawPrimitive.Circle(0.82, 0.16, 0.055, Palette.ACCENT))
        } else {
            // Window rectangle on the back wall.
            prims.add(
                DrawPrimitive.Rect(0.68, 0.10, 0.22, 0.34, Palette.SKY, Palette.INK),
            )
            prims.add(
                DrawPrimitive.Line(0.79, 0.10, 0.79, 0.44, Palette.INK, 1.0),
            )
        }

        val subjects =
            when {
                shot.characters.isNotEmpty() -> shot.characters
                shot.subject.isNotBlank() -> listOf(shot.subject)
                else -> emptyList()
            }.take(4)

        val figureHeight = figureHeightFor(shot.size)
        val baseY = min(0.97, horizon + (1.0 - horizon) * 0.82)
        if (subjects.isEmpty()) {
            // Empty frame: centered location label.
            prims.add(
                DrawPrimitive.Label(
                    0.5,
                    0.5,
                    shot.locationKey.ifBlank { shot.subject },
                    0.05,
                ),
            )
        } else {
            val positions = figurePositions(subjects.size, shot.angle)
            for ((i, name) in subjects.withIndex()) {
                val cx = positions[i]
                val h = figureHeight * if (i == 0) 1.0 else 0.92
                prims.addAll(
                    figurePrimitives(
                        cx = cx,
                        baseY = baseY,
                        height = h,
                        fill =
                            if (i % 2 == 0) {
                                Palette.FIGURE
                            } else {
                                Palette.FIGURE_ALT
                            },
                        label = name,
                        aspect = aspect,
                    ),
                )
            }
        }

        // Camera movement arrow along the bottom.
        when (shot.movement) {
            CameraMovement.PAN, CameraMovement.TRACK,
            CameraMovement.DOLLY, CameraMovement.WHIP_PAN,
            ->
                prims.add(
                    DrawPrimitive.Arrow(0.12, 0.94, 0.88, 0.94, Palette.ACCENT),
                )
            CameraMovement.PUSH_IN, CameraMovement.ZOOM ->
                prims.add(
                    DrawPrimitive.Arrow(0.5, 0.97, 0.5, 0.80, Palette.ACCENT),
                )
            CameraMovement.PULL_OUT ->
                prims.add(
                    DrawPrimitive.Arrow(0.5, 0.80, 0.5, 0.97, Palette.ACCENT),
                )
            CameraMovement.TILT, CameraMovement.CRANE ->
                prims.add(
                    DrawPrimitive.Arrow(0.08, 0.85, 0.08, 0.25, Palette.ACCENT),
                )
            CameraMovement.ORBIT -> {
                prims.add(
                    DrawPrimitive.Arrow(0.15, 0.90, 0.50, 0.97, Palette.ACCENT),
                )
                prims.add(
                    DrawPrimitive.Arrow(0.50, 0.97, 0.85, 0.90, Palette.ACCENT),
                )
            }
            CameraMovement.HANDHELD -> {
                prims.add(
                    DrawPrimitive.Line(0.42, 0.93, 0.50, 0.89, Palette.ACCENT, 1.5),
                )
                prims.add(
                    DrawPrimitive.Line(0.50, 0.89, 0.58, 0.93, Palette.ACCENT, 1.5),
                )
            }
            CameraMovement.STATIC -> Unit
        }

        // Screen-direction arrow at the top.
        when (shot.direction) {
            ScreenDirection.LEFT_TO_RIGHT ->
                prims.add(
                    DrawPrimitive.Arrow(0.30, 0.06, 0.70, 0.06, Palette.INK),
                )
            ScreenDirection.RIGHT_TO_LEFT ->
                prims.add(
                    DrawPrimitive.Arrow(0.70, 0.06, 0.30, 0.06, Palette.INK),
                )
            else -> Unit
        }

        prims.add(
            DrawPrimitive.Label(0.04, 0.96, shot.size.label, 0.04, "start"),
        )
        prims.add(
            DrawPrimitive.Label(
                0.96,
                0.96,
                shot.lensMm.toString() + "mm",
                0.04,
                "end",
            ),
        )
        return prims
    }

    /** Figure height as a fraction of frame height, by shot scale. */
    fun figureHeightFor(size: ShotSize): Double =
        when (size) {
            ShotSize.EXTREME_WIDE -> 0.16
            ShotSize.WIDE -> 0.30
            ShotSize.FULL -> 0.62
            ShotSize.MEDIUM_WIDE -> 0.72
            ShotSize.MEDIUM -> 0.80
            ShotSize.MEDIUM_CLOSE_UP -> 0.92
            ShotSize.CLOSE_UP -> 1.10
            ShotSize.EXTREME_CLOSE_UP -> 1.45
            ShotSize.INSERT -> 0.45
            ShotSize.CUTAWAY -> 0.85
        }

    /** Deterministic figure center-x positions for [count] subjects. */
    fun figurePositions(
        count: Int,
        angle: CameraAngle,
    ): List<Double> =
        when (count) {
            0 -> emptyList()
            1 ->
                listOf(
                    when (angle) {
                        CameraAngle.OVER_SHOULDER -> 0.62
                        CameraAngle.PROFILE -> 0.42
                        else -> 0.5
                    },
                )
            2 -> listOf(0.34, 0.66)
            3 -> listOf(0.24, 0.5, 0.76)
            else -> listOf(0.16, 0.39, 0.61, 0.84)
        }

    /**
     * Stick-figure primitives: head circle, torso, arms, legs, name label.
     * Width scales inversely with aspect so figures do not stretch.
     */
    fun figurePrimitives(
        cx: Double,
        baseY: Double,
        height: Double,
        fill: String,
        label: String,
        aspect: AspectRatio,
    ): List<DrawPrimitive> {
        val prims = mutableListOf<DrawPrimitive>()
        val headR = height * 0.11
        val headCy = baseY - height + headR
        val shoulderY = headCy + headR * 1.35
        val hipY = baseY - height * 0.42
        val armSpread = height * 0.20 / max(0.45, aspect.ratio)
        val legSpread = height * 0.13 / max(0.45, aspect.ratio)
        prims.add(DrawPrimitive.Circle(cx, headCy, headR, fill))
        prims.add(
            DrawPrimitive.Line(cx, shoulderY, cx, hipY, fill, 2.2),
        )
        prims.add(
            DrawPrimitive.Line(
                cx,
                shoulderY + height * 0.04,
                cx - armSpread,
                shoulderY + height * 0.26,
                fill,
                1.8,
            ),
        )
        prims.add(
            DrawPrimitive.Line(
                cx,
                shoulderY + height * 0.04,
                cx + armSpread,
                shoulderY + height * 0.26,
                fill,
                1.8,
            ),
        )
        prims.add(
            DrawPrimitive.Line(cx, hipY, cx - legSpread, baseY, fill, 1.8),
        )
        prims.add(
            DrawPrimitive.Line(cx, hipY, cx + legSpread, baseY, fill, 1.8),
        )
        if (label.isNotBlank()) {
            prims.add(
                DrawPrimitive.Label(
                    cx,
                    min(0.995, baseY + 0.035),
                    label.take(18),
                    0.036,
                ),
            )
        }
        return prims
    }

    /**
     * Lays panels out on pages in reading order. Scene breaks optionally
     * start a new page ([pageBreakPerScene]).
     */
    fun layout(
        panels: List<Panel>,
        spec: PageSpec = PageSpec(),
        pageBreakPerScene: Boolean = false,
    ): StoryboardLayout {
        if (panels.isEmpty()) {
            return StoryboardLayout(emptyList(), spec, AspectRatio.VERTICAL_9_16)
        }
        val aspect = panels.first().aspect
        val cellW = spec.cellWidth()
        val frameH = cellW / aspect.ratio
        val cellH = frameH + spec.captionHeight
        val rows = spec.rowsPerPage(aspect)
        val perPage = spec.columns * rows

        val pages = mutableListOf<MutableList<PlacedPanel>>()
        var current = mutableListOf<PlacedPanel>()
        var slot = 0
        var lastScene = panels.first().sceneNumber

        fun newPage() {
            if (current.isNotEmpty()) pages.add(current)
            current = mutableListOf()
            slot = 0
        }

        for (panel in panels) {
            if (pageBreakPerScene &&
                panel.sceneNumber != lastScene &&
                current.isNotEmpty()
            ) {
                newPage()
            }
            if (slot >= perPage) newPage()
            val row = slot / spec.columns
            val column = slot % spec.columns
            val x = spec.margin + column * (cellW + spec.gutterX)
            val y =
                spec.margin + spec.headerHeight +
                    row * (cellH + spec.gutterY)
            current.add(
                PlacedPanel(
                    panel = panel,
                    page = pages.size + 1,
                    row = row,
                    column = column,
                    x = StoryboardMath.roundTo(x, 2),
                    y = StoryboardMath.roundTo(y, 2),
                    frameWidth = StoryboardMath.roundTo(cellW, 2),
                    frameHeight = StoryboardMath.roundTo(frameH, 2),
                    captionY = StoryboardMath.roundTo(y + frameH, 2),
                    captionHeight = spec.captionHeight,
                ),
            )
            slot++
            lastScene = panel.sceneNumber
        }
        if (current.isNotEmpty()) pages.add(current)
        return StoryboardLayout(pages.map { it.toList() }, spec, aspect)
    }

    /** Pages needed for [panelCount] panels under [spec]/[aspect]. */
    fun pageCount(
        panelCount: Int,
        spec: PageSpec,
        aspect: AspectRatio,
    ): Int {
        if (panelCount <= 0) return 0
        val perPage = max(1, spec.panelsPerPage(aspect))
        return ceil(panelCount.toDouble() / perPage).toInt()
    }

    /**
     * Contact-sheet grid for a target panel count: chooses columns so the
     * sheet is as square as possible given the panel aspect.
     */
    fun contactSheetColumns(
        panelCount: Int,
        aspect: AspectRatio,
    ): Int {
        if (panelCount <= 1) return 1
        var best = 1
        var bestScore = Double.MAX_VALUE
        for (cols in 1..panelCount) {
            val rows = ceil(panelCount.toDouble() / cols)
            val sheetRatio = (cols * aspect.ratio) / rows
            val score = kotlin.math.abs(kotlin.math.ln(sheetRatio))
            if (score < bestScore) {
                bestScore = score
                best = cols
            }
        }
        return best
    }

    /** Validates a layout: overlaps, out-of-page panels, caption fit. */
    fun validateLayout(layout: StoryboardLayout): List<Finding> {
        val findings = mutableListOf<Finding>()
        val spec = layout.spec
        for ((pageIndex, page) in layout.pages.withIndex()) {
            for (placed in page) {
                if (placed.right > spec.pageWidth - spec.margin + 0.5 ||
                    placed.bottom > spec.pageHeight - spec.margin + 0.5
                ) {
                    findings.add(
                        Finding(
                            "panel-out-of-page",
                            Severity.ERROR,
                            "Panel ${placed.panel.id} on page " +
                                "${pageIndex + 1} exceeds the page area",
                            placed.panel.sceneNumber,
                        ),
                    )
                }
                if (placed.panel.caption.length > 140) {
                    findings.add(
                        Finding(
                            "caption-too-long",
                            Severity.INFO,
                            "Panel ${placed.panel.id} caption is " +
                                "${placed.panel.caption.length} chars; " +
                                "may overflow the caption block",
                            placed.panel.sceneNumber,
                        ),
                    )
                }
            }
            for (i in page.indices) {
                for (j in i + 1 until page.size) {
                    val a = page[i]
                    val b = page[j]
                    val overlapX = a.x < b.right && b.x < a.right
                    val overlapY = a.y < b.bottom && b.y < a.bottom
                    if (overlapX && overlapY) {
                        findings.add(
                            Finding(
                                "panel-overlap",
                                Severity.ERROR,
                                "Panels ${a.panel.id} and ${b.panel.id} " +
                                    "overlap on page ${pageIndex + 1}",
                                a.panel.sceneNumber,
                            ),
                        )
                    }
                }
            }
        }
        return findings
    }

    /**
     * Renders one panel drawing as a standalone SVG string.
     * Deterministic attribute order and number formatting (2 decimals).
     */
    fun panelSvg(
        panel: Panel,
        widthPx: Int = 360,
    ): String {
        val heightPx = panel.aspect.heightForWidth(widthPx)
        val sb = StringBuilder()
        sb
            .append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"")
            .append(widthPx)
            .append("\" height=\"")
            .append(heightPx)
            .append("\" viewBox=\"0 0 ")
            .append(widthPx)
            .append(' ')
            .append(heightPx)
            .append("\">\n")

        fun fx(v: Double): String = fmt(v * widthPx)

        fun fy(v: Double): String = fmt(v * heightPx)
        for (prim in panel.drawing) {
            when (prim) {
                is DrawPrimitive.Rect -> {
                    sb
                        .append("<rect x=\"")
                        .append(fx(prim.x))
                        .append("\" y=\"")
                        .append(fy(prim.y))
                        .append("\" width=\"")
                        .append(fx(prim.w))
                        .append("\" height=\"")
                        .append(fy(prim.h))
                        .append("\" fill=\"")
                        .append(prim.fill)
                        .append('"')
                    if (prim.stroke.isNotEmpty()) {
                        sb
                            .append(" stroke=\"")
                            .append(prim.stroke)
                            .append("\" stroke-width=\"1.5\"")
                    }
                    sb.append("/>\n")
                }
                is DrawPrimitive.Circle -> {
                    sb
                        .append("<circle cx=\"")
                        .append(fx(prim.cx))
                        .append("\" cy=\"")
                        .append(fy(prim.cy))
                        .append("\" r=\"")
                        .append(fmt(prim.r * widthPx))
                        .append("\" fill=\"")
                        .append(prim.fill)
                        .append('"')
                    if (prim.stroke.isNotEmpty()) {
                        sb
                            .append(" stroke=\"")
                            .append(prim.stroke)
                            .append("\" stroke-width=\"1.5\"")
                    }
                    sb.append("/>\n")
                }
                is DrawPrimitive.Line -> {
                    sb
                        .append("<line x1=\"")
                        .append(fx(prim.x1))
                        .append("\" y1=\"")
                        .append(fy(prim.y1))
                        .append("\" x2=\"")
                        .append(fx(prim.x2))
                        .append("\" y2=\"")
                        .append(fy(prim.y2))
                        .append("\" stroke=\"")
                        .append(prim.stroke)
                        .append("\" stroke-width=\"")
                        .append(fmt(prim.width))
                        .append("\" stroke-linecap=\"round\"/>\n")
                }
                is DrawPrimitive.Arrow -> {
                    sb
                        .append("<line x1=\"")
                        .append(fx(prim.x1))
                        .append("\" y1=\"")
                        .append(fy(prim.y1))
                        .append("\" x2=\"")
                        .append(fx(prim.x2))
                        .append("\" y2=\"")
                        .append(fy(prim.y2))
                        .append("\" stroke=\"")
                        .append(prim.stroke)
                        .append("\" stroke-width=\"2.5\"")
                        .append(" marker-end=\"url(#arrow)\"/>\n")
                }
                is DrawPrimitive.Label -> {
                    sb
                        .append("<text x=\"")
                        .append(fx(prim.x))
                        .append("\" y=\"")
                        .append(fy(prim.y))
                        .append("\" font-size=\"")
                        .append(fmt(prim.size * heightPx))
                        .append("\" text-anchor=\"")
                        .append(prim.anchor)
                        .append("\" fill=\"")
                        .append(Palette.INK)
                        .append("\" font-family=\"sans-serif\">")
                        .append(escapeXml(prim.text))
                        .append("</text>\n")
                }
            }
        }
        sb.append("</svg>\n")
        return sb.toString()
    }

    private fun fmt(v: Double): String {
        val r = StoryboardMath.roundTo(v, 2)
        return if (r == r.toLong().toDouble()) {
            r.toLong().toString()
        } else {
            r.toString()
        }
    }

    fun escapeXml(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
}
