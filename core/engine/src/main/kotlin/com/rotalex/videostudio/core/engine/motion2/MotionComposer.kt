package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Scene composition layer for ideas 11-42: a deterministic timeline that
 * chains seek(t) clips with transitions (25-28), an SVG exporter for
 * previews/debugging, frame QA checks (bounds, flash, contrast), and a
 * contact-sheet builder. Pure functions of time; no wall clock.
 */

/** One clip on the timeline: a pure frame source plus its duration. */
data class SceneClip(
    val id: String,
    val durationSeconds: Double,
    val frameAt: (Double) -> MotionFrame,
) {
    init {
        require(durationSeconds > 0.0) { "clip duration must be positive" }
    }
}

/** Transition between consecutive clips. */
data class ClipTransition(
    val kind: TransitionKind = TransitionKind.WIPE_RIGHT,
    val durationSeconds: Double = 0.45,
)

/**
 * Sequential timeline: clips play back to back, overlapping by the
 * transition duration at each cut. Total duration is the sum of clips
 * minus the overlaps. frameAt(t) is a pure seek.
 */
class MotionTimeline(
    private val clips: List<SceneClip>,
    private val transitions: List<ClipTransition> = emptyList(),
    private val box: Rect2 = Rect2(0.0, 0.0, 270.0, 480.0),
    private val background: Rgba? = null,
) {
    init {
        require(clips.isNotEmpty()) { "timeline needs at least one clip" }
        require(transitions.size == clips.size - 1 || transitions.isEmpty()) {
            "transitions must be empty or clips-1"
        }
    }

    private fun transitionAt(index: Int): ClipTransition = transitions.getOrElse(index) { ClipTransition() }

    /** Start time of each clip on the timeline. */
    val clipStarts: List<Double> =
        run {
            val starts = ArrayList<Double>()
            var cursor = 0.0
            clips.forEachIndexed { i, clip ->
                starts.add(cursor)
                cursor += clip.durationSeconds
                if (i < clips.size - 1) cursor -= transitionAt(i).durationSeconds
            }
            starts
        }

    val totalDuration: Double =
        clipStarts.last() + clips.last().durationSeconds

    /** Index of the clip active at t (the incoming one during a cut). */
    fun clipIndexAt(t: Double): Int {
        var index = 0
        for (i in clips.indices) {
            if (t >= clipStarts[i]) index = i
        }
        return index
    }

    fun frameAt(t: Double): MotionFrame {
        val time = clamp(t, 0.0, totalDuration)
        val b = FrameBuilder()
        if (background != null) b.rect(box, Paint(background))
        val index = clipIndexAt(time)
        val local = time - clipStarts[index]
        if (index > 0) {
            val transition = transitionAt(index - 1)
            if (local < transition.durationSeconds) {
                val previous = clips[index - 1]
                val prevLocal = time - clipStarts[index - 1]
                b.addAll(previous.frameAt(min(prevLocal, previous.durationSeconds)).commands)
                val engine = TransitionEngine(box, transition.kind)
                val state = engine.stateAt(local / transition.durationSeconds)
                val incoming = clips[index].frameAt(local).commands
                if (state.clipPolygons.isEmpty()) {
                    if (state.incomingAlpha > 0.0) {
                        b.addAll(fadeCommands(incoming, state.incomingAlpha))
                    }
                } else {
                    for (polygon in state.clipPolygons) {
                        b.clip(polygon)
                        b.addAll(
                            if (state.incomingAlpha < 1.0) {
                                fadeCommands(incoming, state.incomingAlpha)
                            } else {
                                incoming
                            },
                        )
                        b.restore()
                    }
                }
                b.addAll(state.decoration)
                return b.build(time, "timeline:${clips[index].id}")
            }
        }
        b.addAll(clips[index].frameAt(min(local, clips[index].durationSeconds)).commands)
        return b.build(time, "timeline:${clips[index].id}")
    }

    /** Sampled frame hashes across the timeline (determinism/QA probe). */
    fun sampleHashes(fps: Double = 12.0): List<Long> {
        val count = max(1, (totalDuration * fps).roundToInt())
        return (0 until count).map { frameAt(it / fps).contentHash() }
    }
}

/** Multiply every command's alpha (crossfade helper). */
fun fadeCommands(
    commands: List<DrawCommand>,
    alpha: Double,
): List<DrawCommand> {
    val f = clamp01(alpha)
    if (f >= 1.0) return commands
    return commands.map { command ->
        when (command) {
            is DrawCommand.Line -> command.copy(paint = command.paint.alpha(f))
            is DrawCommand.Polyline -> command.copy(paint = command.paint.alpha(f))
            is DrawCommand.Polygon -> command.copy(paint = command.paint.alpha(f))
            is DrawCommand.Circle -> command.copy(paint = command.paint.alpha(f))
            is DrawCommand.Ellipse -> command.copy(paint = command.paint.alpha(f))
            is DrawCommand.Arc -> command.copy(paint = command.paint.alpha(f))
            is DrawCommand.RectCmd -> command.copy(paint = command.paint.alpha(f))
            is DrawCommand.Text -> command.copy(paint = command.paint.alpha(f))
            is DrawCommand.Clip -> command
            DrawCommand.Restore -> command
        }
    }
}

/** Layered composition: several frame sources stacked with alpha/offset. */
data class FrameLayer(
    val frameAt: (Double) -> MotionFrame,
    val alpha: Double = 1.0,
    val offset: Vec2 = Vec2.ZERO,
    val scale: Double = 1.0,
    val center: Vec2 = Vec2(135.0, 240.0),
)

fun composeLayers(
    layers: List<FrameLayer>,
    t: Double,
    label: String = "layers",
): MotionFrame {
    val b = FrameBuilder()
    for (layer in layers) {
        var commands = layer.frameAt(t).commands
        if (layer.scale != 1.0) commands = scaleCommands(commands, layer.center, layer.scale)
        if (layer.offset != Vec2.ZERO) commands = shiftCommands(commands, layer.offset)
        if (layer.alpha < 1.0) commands = fadeCommands(commands, layer.alpha)
        b.addAll(commands)
    }
    return b.build(t, label)
}

/**
 * Contact sheet: frames sampled across a duration, scaled into a grid.
 * Used for preset thumbnails and visual QA without a renderer.
 */
fun contactSheet(
    frameAt: (Double) -> MotionFrame,
    durationSeconds: Double,
    box: Rect2,
    cols: Int = 4,
    rows: Int = 3,
    sourceBox: Rect2 = Rect2(0.0, 0.0, 270.0, 480.0),
    background: Rgba = Rgba.fromHex("#0A1128"),
): MotionFrame {
    val b = FrameBuilder()
    b.rect(box, Paint(background))
    val cellW = box.width / cols
    val cellH = box.height / rows
    val scale = min(cellW / sourceBox.width, cellH / sourceBox.height) * 0.94
    val total = cols * rows
    for (i in 0 until total) {
        val t = if (total == 1) 0.0 else durationSeconds * i / (total - 1)
        val cell =
            Rect2(
                box.left + (i % cols) * cellW,
                box.top + (i / cols) * cellH,
                cellW,
                cellH,
            )
        val scaled = scaleCommands(frameAt(t).commands, sourceBox.center, scale)
        val moved = shiftCommands(scaled, cell.center - sourceBox.center)
        b.clip(cell.corners())
        b.addAll(moved)
        b.restore()
        b.polyline(
            cell.inset(1.0, 1.0).corners(),
            Paint(Rgba.WHITE.scaleAlpha(0.22), 1.0, false),
            closed = true,
        )
    }
    return b.build(durationSeconds, "contact-sheet")
}

// ---------------------------------------------------------------------------
// SVG export (previews, debugging, docs). Not a production renderer.
// ---------------------------------------------------------------------------

object SvgExporter {
    fun export(
        frame: MotionFrame,
        box: Rect2 = Rect2(0.0, 0.0, 270.0, 480.0),
        background: Rgba? = Rgba.fromHex("#0A1128"),
    ): String {
        val sb = StringBuilder()
        sb.append(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" " +
                "viewBox=\"${fmt(box.left)} ${fmt(box.top)} " +
                "${fmt(box.width)} ${fmt(box.height)}\" " +
                "width=\"${box.width.roundToInt()}\" " +
                "height=\"${box.height.roundToInt()}\">\n",
        )
        if (background != null) {
            sb.append(
                "  <rect x=\"${fmt(box.left)}\" y=\"${fmt(box.top)}\" " +
                    "width=\"${fmt(box.width)}\" height=\"${fmt(box.height)}\" " +
                    "fill=\"${hex(background)}\"/>\n",
            )
        }
        var clipIndex = 0
        val clipStack = ArrayList<Int>()
        for (command in frame.commands) {
            when (command) {
                is DrawCommand.Clip -> {
                    clipIndex++
                    clipStack.add(clipIndex)
                    sb.append(
                        "  <clipPath id=\"clip$clipIndex\"><polygon points=\"" +
                            pointsAttr(command.polygon) + "\"/></clipPath>\n",
                    )
                    sb.append("  <g clip-path=\"url(#clip$clipIndex)\">\n")
                }
                DrawCommand.Restore -> {
                    if (clipStack.isNotEmpty()) {
                        clipStack.removeAt(clipStack.size - 1)
                        sb.append("  </g>\n")
                    }
                }
                else -> sb.append("  ").append(commandSvg(command)).append("\n")
            }
        }
        repeat(clipStack.size) { sb.append("  </g>\n") }
        sb.append("</svg>\n")
        return sb.toString()
    }

    private fun commandSvg(command: DrawCommand): String =
        when (command) {
            is DrawCommand.Line ->
                "<line x1=\"${fmt(command.from.x)}\" y1=\"${fmt(command.from.y)}\" " +
                    "x2=\"${fmt(command.to.x)}\" y2=\"${fmt(command.to.y)}\" " +
                    paintAttrs(command.paint, forceStroke = true) + "/>"
            is DrawCommand.Polyline ->
                "<polyline points=\"${pointsAttr(command.points)}\" " +
                    paintAttrs(command.paint, forceStroke = true) + "/>"
            is DrawCommand.Polygon ->
                "<polygon points=\"${pointsAttr(command.points)}\" " +
                    paintAttrs(command.paint) + "/>"
            is DrawCommand.Circle ->
                "<circle cx=\"${fmt(command.center.x)}\" cy=\"${fmt(command.center.y)}\" " +
                    "r=\"${fmt(command.radius)}\" " + paintAttrs(command.paint) + "/>"
            is DrawCommand.Ellipse -> {
                val degrees = command.rotation * 180.0 / PI
                "<ellipse cx=\"${fmt(command.center.x)}\" cy=\"${fmt(command.center.y)}\" " +
                    "rx=\"${fmt(command.radiusX)}\" ry=\"${fmt(command.radiusY)}\" " +
                    "transform=\"rotate(${fmt(degrees)} ${fmt(command.center.x)} " +
                    "${fmt(command.center.y)})\" " + paintAttrs(command.paint) + "/>"
            }
            is DrawCommand.Arc -> {
                val start =
                    Vec2(
                        command.center.x + cos(command.startAngle) * command.radius,
                        command.center.y + sin(command.startAngle) * command.radius,
                    )
                val endAngle = command.startAngle + command.sweepAngle
                val end =
                    Vec2(
                        command.center.x + cos(endAngle) * command.radius,
                        command.center.y + sin(endAngle) * command.radius,
                    )
                val largeArc = if (abs(command.sweepAngle) > PI) 1 else 0
                val sweep = if (command.sweepAngle >= 0.0) 1 else 0
                "<path d=\"M ${fmt(start.x)} ${fmt(start.y)} " +
                    "A ${fmt(command.radius)} ${fmt(command.radius)} 0 $largeArc $sweep " +
                    "${fmt(end.x)} ${fmt(end.y)}\" " +
                    paintAttrs(command.paint, forceStroke = true) + "/>"
            }
            is DrawCommand.RectCmd ->
                "<rect x=\"${fmt(command.rect.left)}\" y=\"${fmt(command.rect.top)}\" " +
                    "width=\"${fmt(command.rect.width)}\" " +
                    "height=\"${fmt(command.rect.height)}\" " +
                    "rx=\"${fmt(command.cornerRadius)}\" " +
                    paintAttrs(command.paint) + "/>"
            is DrawCommand.Text -> {
                val degrees = command.rotation * 180.0 / PI
                val weight = if (command.bold) "700" else "400"
                val family = if (command.monospace) "monospace" else "sans-serif"
                "<text x=\"${fmt(command.origin.x)}\" y=\"${fmt(command.origin.y)}\" " +
                    "font-size=\"${fmt(command.fontSize)}\" font-weight=\"$weight\" " +
                    "font-family=\"$family\" fill=\"${hex(command.paint.color)}\" " +
                    "fill-opacity=\"${fmt(command.paint.color.a)}\" " +
                    "transform=\"translate(${fmt(command.origin.x)} " +
                    "${fmt(command.origin.y)}) rotate(${fmt(degrees)}) " +
                    "scale(${fmt(command.scaleX)} ${fmt(command.scaleY)}) " +
                    "translate(${fmt(-command.origin.x)} ${fmt(-command.origin.y)})\">" +
                    escapeXml(command.text) + "</text>"
            }
            is DrawCommand.Clip -> ""
            DrawCommand.Restore -> ""
        }

    private fun paintAttrs(
        paint: Paint,
        forceStroke: Boolean = false,
    ): String {
        val color = hex(paint.color)
        val alpha = fmt(paint.color.a)
        val dash =
            if (paint.dashOn > 0.0) {
                " stroke-dasharray=\"${fmt(paint.dashOn)} ${fmt(paint.dashOff)}\"" +
                    " stroke-dashoffset=\"${fmt(paint.dashPhase)}\""
            } else {
                ""
            }
        val cap = if (paint.roundCap) " stroke-linecap=\"round\"" else ""
        return if (paint.filled && !forceStroke) {
            "fill=\"$color\" fill-opacity=\"$alpha\" stroke=\"none\""
        } else {
            "fill=\"none\" stroke=\"$color\" stroke-opacity=\"$alpha\" " +
                "stroke-width=\"${fmt(paint.strokeWidth)}\"$dash$cap"
        }
    }

    private fun pointsAttr(points: List<Vec2>): String = points.joinToString(" ") { "${fmt(it.x)},${fmt(it.y)}" }

    private fun hex(color: Rgba): String {
        fun channel(c: Double): String = (clamp01(c) * 255.0).roundToInt().toString(16).padStart(2, '0')
        return "#" + channel(color.r) + channel(color.g) + channel(color.b)
    }

    private fun fmt(value: Double): String {
        val rounded = (value * 100.0).roundToInt() / 100.0
        return if (rounded == rounded.roundToInt().toDouble()) {
            rounded.roundToInt().toString()
        } else {
            rounded.toString()
        }
    }

    private fun escapeXml(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
}

// ---------------------------------------------------------------------------
// Frame QA: bounds overflow, flash detection, contrast, frozen frames.
// ---------------------------------------------------------------------------

data class QaIssue(
    val code: String,
    val detail: String,
)

object MotionQa {
    /** Commands whose bounds escape the canvas by more than [tolerance]. */
    fun boundsIssues(
        frame: MotionFrame,
        box: Rect2,
        tolerance: Double = 24.0,
    ): List<QaIssue> {
        val bounds = frame.bounds() ?: return listOf(QaIssue("empty", "frame has no commands"))
        val issues = ArrayList<QaIssue>()
        if (bounds.left < box.left - tolerance ||
            bounds.top < box.top - tolerance ||
            bounds.right > box.right + tolerance ||
            bounds.bottom > box.bottom + tolerance
        ) {
            issues.add(
                QaIssue(
                    "bounds",
                    "content $bounds escapes canvas $box (tolerance $tolerance)",
                ),
            )
        }
        return issues
    }

    /** Mean luminance proxy from filled command colors/areas. */
    fun meanLuminance(frame: MotionFrame): Double {
        var weighted = 0.0
        var totalWeight = 0.0
        for (command in frame.commands) {
            val area =
                when (command) {
                    is DrawCommand.RectCmd -> command.rect.width * command.rect.height
                    is DrawCommand.Circle -> PI * command.radius * command.radius
                    is DrawCommand.Polygon -> abs(PathMath.polygonArea(command.points))
                    is DrawCommand.Ellipse -> PI * command.radiusX * command.radiusY
                    else -> 0.0
                }
            if (area <= 0.0) continue
            val weight = area * command.paint.color.a
            weighted += command.paint.color.luminance() * weight
            totalWeight += weight
        }
        return if (totalWeight <= 0.0) 0.0 else weighted / totalWeight
    }

    /**
     * Flash check: large luminance swings between consecutive sampled
     * frames (photosensitivity guard, WCAG-style threshold proxy).
     */
    fun flashIssues(
        frameAt: (Double) -> MotionFrame,
        durationSeconds: Double,
        fps: Double = 30.0,
        maxDelta: Double = 0.35,
    ): List<QaIssue> {
        val issues = ArrayList<QaIssue>()
        val steps = max(1, (durationSeconds * fps).roundToInt())
        var previous = meanLuminance(frameAt(0.0))
        var flashes = 0
        for (i in 1..steps) {
            val current = meanLuminance(frameAt(i / fps))
            if (abs(current - previous) > maxDelta) flashes++
            previous = current
        }
        // More than 3 large swings per second is the danger zone.
        if (flashes > max(3.0, durationSeconds * 3.0)) {
            issues.add(QaIssue("flash", "$flashes large luminance swings"))
        }
        return issues
    }

    /** Frozen-frame check: identical hashes over a long stretch. */
    fun frozenIssues(
        frameAt: (Double) -> MotionFrame,
        durationSeconds: Double,
        fps: Double = 12.0,
        maxFrozenSeconds: Double = 1.6,
    ): List<QaIssue> {
        val steps = max(1, (durationSeconds * fps).roundToInt())
        var runLength = 1
        var previous = frameAt(0.0).contentHash()
        var worst = 1
        for (i in 1..steps) {
            val hash = frameAt(i / fps).contentHash()
            if (hash == previous) {
                runLength++
                worst = max(worst, runLength)
            } else {
                runLength = 1
            }
            previous = hash
        }
        val frozenSeconds = worst / fps
        return if (frozenSeconds > maxFrozenSeconds) {
            listOf(QaIssue("frozen", "identical frames for ${frozenSeconds}s"))
        } else {
            emptyList()
        }
    }

    /** Text contrast against a background color (WCAG ratio). */
    fun contrastIssues(
        frame: MotionFrame,
        background: Rgba,
        minRatio: Double = 3.0,
    ): List<QaIssue> {
        val issues = ArrayList<QaIssue>()
        for (command in frame.commands) {
            if (command !is DrawCommand.Text) continue
            if (command.fontSize < 12.0) continue
            val ratio = command.paint.color.contrastRatio(background)
            if (ratio < minRatio && command.paint.color.a > 0.85) {
                issues.add(
                    QaIssue(
                        "contrast",
                        "\"${command.text.take(24)}\" ratio " +
                            "${(ratio * 100).roundToInt() / 100.0} < $minRatio",
                    ),
                )
            }
        }
        return issues
    }

    /** Full QA sweep over a clip. */
    fun audit(
        frameAt: (Double) -> MotionFrame,
        durationSeconds: Double,
        box: Rect2 = Rect2(0.0, 0.0, 270.0, 480.0),
        background: Rgba = Rgba.fromHex("#0A1128"),
    ): List<QaIssue> {
        val issues = ArrayList<QaIssue>()
        issues.addAll(boundsIssues(frameAt(durationSeconds * 0.5), box))
        issues.addAll(flashIssues(frameAt, durationSeconds))
        issues.addAll(frozenIssues(frameAt, durationSeconds))
        issues.addAll(contrastIssues(frameAt(durationSeconds * 0.75), background))
        return issues
    }
}
