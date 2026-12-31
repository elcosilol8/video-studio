package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Surface effects, ideas 33-36: glitch, spotlight/magnifier/reflection,
 * shimmer/skeleton, split-flap mechanical counter. Effects transform a
 * scene's command list (or emit overlays) as pure functions of t, so they
 * compose with every other engine in the package.
 */

/**
 * Idea 33: RGB-split glitch. The scene is duplicated with red/cyan offsets,
 * horizontal slice displacement seeded per slice+time-step, scanlines and
 * occasional block corruption. Intensity envelope is caller-controlled.
 */
class GlitchEngine(
    private val box: Rect2,
    private val seed: Long = 37L,
    private val sliceCount: Int = 18,
) {
    data class Slice(
        val rect: Rect2,
        val offsetX: Double,
        val active: Boolean,
    )

    /** Glitch intensity over time: bursts at seeded moments. */
    fun intensityAt(t: Double): Double {
        val step = floor(t * 9.0)
        val burst = hash01(seed, step.toLong())
        if (burst < 0.62) return 0.0
        val within = wrap01(t * 9.0)
        return sin(within * PI) * (0.45 + burst * 0.55)
    }

    fun slicesAt(
        t: Double,
        intensity: Double,
    ): List<Slice> {
        val step = floor(t * 24.0).toLong()
        val sliceH = box.height / sliceCount
        return (0 until sliceCount).map { i ->
            val active = hash01(seed, i.toLong(), step) < intensity * 0.85
            val offset =
                if (active) {
                    hashSigned(seed + 1, i.toLong() * 1000 + step) * 26.0 * intensity
                } else {
                    0.0
                }
            Slice(
                rect = Rect2(box.left, box.top + i * sliceH, box.width, sliceH),
                offsetX = offset,
                active = active,
            )
        }
    }

    /**
     * Applies glitch to [scene]: RGB duplicates first, then the scene in
     * displaced horizontal slices (clip + shift), then scanlines/blocks.
     */
    fun apply(
        scene: List<DrawCommand>,
        t: Double,
        intensity: Double? = null,
    ): List<DrawCommand> {
        val level = clamp01(intensity ?: intensityAt(t))
        if (level <= 0.01) return scene
        val out = ArrayList<DrawCommand>()
        val split = 7.0 * level
        // Chromatic aberration duplicates (tinted via alpha overlays are the
        // backend's job; here geometry offsets carry the effect).
        out.addAll(shiftCommands(scene, Vec2(-split, 0.0)))
        out.addAll(shiftCommands(scene, Vec2(split, 0.0)))
        for (slice in slicesAt(t, level)) {
            out.add(DrawCommand.Clip(slice.rect.corners()))
            out.addAll(shiftCommands(scene, Vec2(slice.offsetX, 0.0)))
            out.add(DrawCommand.Restore)
        }
        // Corruption blocks.
        val step = floor(t * 24.0).toLong()
        val rng = Rng(seed + step * 7919L)
        repeat((level * 9).toInt()) {
            val w = 18.0 + rng.nextDouble() * 90.0
            val h = 3.0 + rng.nextDouble() * 13.0
            val x = box.left + rng.nextDouble() * (box.width - w)
            val y = box.top + rng.nextDouble() * (box.height - h)
            val color =
                if (rng.boolean()) {
                    Rgba.fromHex("#FF2E63")
                } else {
                    Rgba.fromHex("#08D9D6")
                }
            out.add(
                DrawCommand.RectCmd(
                    Rect2(x, y, w, h),
                    0.0,
                    Paint(color.scaleAlpha(0.28 * level)),
                ),
            )
        }
        out.addAll(scanlines(box, t, alpha = 0.10 * level))
        return out
    }

    fun frameAt(
        scene: MotionFrame,
        t: Double,
        intensity: Double? = null,
    ): MotionFrame = MotionFrame(t, apply(scene.commands, t, intensity), "glitch")
}

/** CRT scanlines + rolling band, subtle by default. */
fun scanlines(
    box: Rect2,
    t: Double,
    spacing: Double = 4.0,
    alpha: Double = 0.08,
    rollingBand: Boolean = true,
): List<DrawCommand> {
    val out = ArrayList<DrawCommand>()
    var y = box.top
    while (y < box.bottom) {
        out.add(
            DrawCommand.Line(
                Vec2(box.left, y),
                Vec2(box.right, y),
                Paint(Rgba.BLACK.scaleAlpha(alpha), strokeWidth = 1.0, filled = false),
            ),
        )
        y += spacing
    }
    if (rollingBand) {
        val bandY = box.top + wrap01(t * 0.14) * (box.height + 90.0) - 45.0
        out.add(
            DrawCommand.RectCmd(
                Rect2(box.left, bandY, box.width, 64.0),
                0.0,
                Paint(Rgba.WHITE.scaleAlpha(0.045)),
            ),
        )
    }
    return out
}

/** Vignette: darkened corners via concentric translucent rings. */
fun vignette(
    box: Rect2,
    strength: Double = 0.42,
    rings: Int = 14,
): List<DrawCommand> {
    val out = ArrayList<DrawCommand>()
    val maxR = kotlin.math.sqrt(box.width * box.width + box.height * box.height) / 2.0
    for (i in 0 until rings) {
        val f = i.toDouble() / rings
        val r = maxR * (0.52 + f * 0.62)
        val alpha = strength * f * f / rings * 2.6
        out.add(
            DrawCommand.Circle(
                box.center,
                r,
                Paint(Rgba.BLACK.scaleAlpha(alpha), strokeWidth = maxR * 0.09, filled = false),
            ),
        )
    }
    return out
}

/** Film grain: seeded speckle field, new pattern per frame step. */
fun filmGrain(
    box: Rect2,
    t: Double,
    density: Int = 420,
    alpha: Double = 0.10,
    seed: Long = 43L,
    fps: Double = 24.0,
): List<DrawCommand> {
    val step = floor(t * fps).toLong()
    val rng = Rng(seed + step * 104729L)
    val out = ArrayList<DrawCommand>(density)
    repeat(density) {
        val x = box.left + rng.nextDouble() * box.width
        val y = box.top + rng.nextDouble() * box.height
        val bright = rng.boolean()
        val color = if (bright) Rgba.WHITE else Rgba.BLACK
        out.add(
            DrawCommand.Circle(
                Vec2(x, y),
                0.55 + rng.nextDouble() * 0.8,
                Paint(color.scaleAlpha(alpha * (0.4 + rng.nextDouble() * 0.6))),
            ),
        )
    }
    return out
}

/**
 * Idea 34a: spotlight. Scene darkened except a soft circular window that
 * follows a target path; ring + light cone decoration.
 */
class SpotlightEngine(
    private val box: Rect2,
    private val radius: Double = 86.0,
    private val darkness: Double = 0.78,
) {
    fun apply(
        scene: List<DrawCommand>,
        center: Vec2,
        t: Double,
    ): List<DrawCommand> {
        val out = ArrayList<DrawCommand>()
        out.addAll(scene)
        // Darkness as 4 rects around the circle bbox + ring gradient strokes.
        val left = center.x - radius
        val right = center.x + radius
        val top = center.y - radius
        val bottom = center.y + radius
        val dark = Paint(Rgba.BLACK.scaleAlpha(darkness))
        out.add(DrawCommand.RectCmd(Rect2(box.left, box.top, box.width, max(0.0, top - box.top)), 0.0, dark))
        out.add(DrawCommand.RectCmd(Rect2(box.left, bottom, box.width, max(0.0, box.bottom - bottom)), 0.0, dark))
        out.add(DrawCommand.RectCmd(Rect2(box.left, top, max(0.0, left - box.left), radius * 2.0), 0.0, dark))
        out.add(DrawCommand.RectCmd(Rect2(right, top, max(0.0, box.right - right), radius * 2.0), 0.0, dark))
        // Soft edge: concentric dark rings of decreasing alpha inward.
        for (i in 0 until 9) {
            val f = i / 9.0
            val r = radius * (1.0 - f * 0.30)
            out.add(
                DrawCommand.Circle(
                    center,
                    r,
                    Paint(
                        Rgba.BLACK.scaleAlpha(darkness * (1.0 - f) * 0.16),
                        strokeWidth = radius * 0.075,
                        filled = false,
                    ),
                ),
            )
        }
        // Warm tint + rim inside the spot.
        out.add(
            DrawCommand.Circle(
                center,
                radius * 0.98,
                Paint(Rgba.fromHex("#FFE9B8").scaleAlpha(0.10)),
            ),
        )
        out.add(
            DrawCommand.Circle(
                center,
                radius,
                Paint(Rgba.fromHex("#FFC300").scaleAlpha(0.55), strokeWidth = 2.0, filled = false),
            ),
        )
        return out
    }

    /** Spotlight center sweeping between targets with ease + dwell. */
    fun centerAt(
        targets: List<Vec2>,
        t: Double,
        moveSeconds: Double = 0.9,
        dwellSeconds: Double = 1.1,
    ): Vec2 {
        require(targets.isNotEmpty()) { "targets empty" }
        if (targets.size == 1) return targets[0]
        val cycle = moveSeconds + dwellSeconds
        val total = cycle * (targets.size - 1)
        val tt = clamp(t, 0.0, total)
        val index = min(targets.size - 2, floor(tt / cycle).toInt())
        val local = tt - index * cycle
        val f = Easing.IN_OUT_CUBIC.apply(windowProgress(local, dwellSeconds, moveSeconds))
        val from = targets[index]
        val to = targets[index + 1]
        val mid = from.lerpTo(to, 0.5) + Vec2(0.0, -26.0)
        // Quadratic bezier hop between targets.
        val a = from.lerpTo(mid, f)
        val b = mid.lerpTo(to, f)
        return a.lerpTo(b, f)
    }
}

/**
 * Idea 34b: magnifier. Scene commands inside the lens are re-emitted scaled
 * about the lens center and clipped to the lens circle; rim + handle drawn.
 */
class MagnifierEngine(
    private val lensRadius: Double = 74.0,
    private val magnification: Double = 1.9,
) {
    fun apply(
        scene: List<DrawCommand>,
        center: Vec2,
    ): List<DrawCommand> {
        val out = ArrayList<DrawCommand>()
        out.addAll(scene)
        val lens = PathMath.circlePoints(center, lensRadius, 64)
        out.add(DrawCommand.Clip(lens))
        out.add(
            DrawCommand.Circle(center, lensRadius, Paint(Rgba.WHITE.scaleAlpha(0.96))),
        )
        out.addAll(scaleCommands(scene, center, magnification))
        // Glass glare.
        out.add(
            DrawCommand.Ellipse(
                center + Vec2(-lensRadius * 0.36, -lensRadius * 0.42),
                lensRadius * 0.42,
                lensRadius * 0.20,
                -0.6,
                Paint(Rgba.WHITE.scaleAlpha(0.20)),
            ),
        )
        out.add(DrawCommand.Restore)
        out.add(
            DrawCommand.Circle(
                center,
                lensRadius,
                Paint(Rgba.fromHex("#2B2D42"), strokeWidth = 6.0, filled = false),
            ),
        )
        val handleDir = Vec2.fromPolar(PI / 4.0, 1.0)
        out.add(
            DrawCommand.Line(
                center + handleDir * lensRadius * 0.96,
                center + handleDir * (lensRadius + 52.0),
                Paint(Rgba.fromHex("#2B2D42"), strokeWidth = 13.0, filled = false),
            ),
        )
        return out
    }

    /** Lens center scanning a rect in a boustrophedon path. */
    fun scanCenter(
        box: Rect2,
        t: Double,
        periodSeconds: Double = 6.0,
    ): Vec2 {
        val f = wrap01(t / periodSeconds)
        val rows = 3
        val rowFloat = f * rows
        val row = min(rows - 1, floor(rowFloat).toInt())
        val rowF = rowFloat - row
        val xFrac = if (row % 2 == 0) rowF else 1.0 - rowF
        return Vec2(
            box.left + box.width * (0.18 + 0.64 * xFrac),
            box.top + box.height * (0.22 + 0.56 * row / max(1, rows - 1)),
        )
    }
}

/**
 * Idea 34c: floor reflection. Scene mirrored below a baseline with fading
 * alpha steps and slight ripple distortion.
 */
fun reflectionCommands(
    scene: List<DrawCommand>,
    baselineY: Double,
    t: Double,
    fadeSteps: Int = 7,
    ripple: Double = 2.2,
): List<DrawCommand> {
    val out = ArrayList<DrawCommand>()

    fun mirror(
        p: Vec2,
        alphaScale: Double,
    ): Vec2 {
        val depth = max(0.0, baselineY - p.y)
        val rippleX = sin(p.y * 0.11 + t * 2.6) * ripple * clamp01(depth / 130.0)
        return Vec2(p.x + rippleX, baselineY + depth * 0.92)
    }
    // Alpha fade by horizontal bands: clip each band, draw mirrored scene.
    val bandHeight = 26.0
    for (band in 0 until fadeSteps) {
        val alpha = 0.34 * (1.0 - band.toDouble() / fadeSteps)
        if (alpha <= 0.01) continue
        val clip = Rect2(-10000.0, baselineY + band * bandHeight, 20000.0, bandHeight + 1.0)
        out.add(DrawCommand.Clip(clip.corners()))
        for (c in scene) {
            out.add(mirrorCommand(c, ::mirror, alpha))
        }
        out.add(DrawCommand.Restore)
    }
    out.add(
        DrawCommand.Line(
            Vec2(-10000.0, baselineY),
            Vec2(10000.0, baselineY),
            Paint(Rgba.WHITE.scaleAlpha(0.22), strokeWidth = 1.4, filled = false),
        ),
    )
    return out
}

private fun mirrorCommand(
    c: DrawCommand,
    mirror: (Vec2, Double) -> Vec2,
    alpha: Double,
): DrawCommand {
    fun m(p: Vec2): Vec2 = mirror(p, alpha)

    fun paint(p: Paint): Paint = p.copy(color = p.color.scaleAlpha(alpha))
    return when (c) {
        is DrawCommand.Line -> c.copy(from = m(c.from), to = m(c.to), paint = paint(c.paint))
        is DrawCommand.Polyline -> c.copy(points = c.points.map(::m), paint = paint(c.paint))
        is DrawCommand.Polygon -> c.copy(points = c.points.map(::m), paint = paint(c.paint))
        is DrawCommand.Circle -> c.copy(center = m(c.center), paint = paint(c.paint))
        is DrawCommand.Ellipse -> c.copy(center = m(c.center), paint = paint(c.paint))
        is DrawCommand.Arc -> c.copy(center = m(c.center), paint = paint(c.paint))
        is DrawCommand.RectCmd -> {
            val tl = m(Vec2(c.rect.left, c.rect.top))
            val br = m(Vec2(c.rect.right, c.rect.bottom))
            c.copy(
                rect =
                    Rect2(
                        min(tl.x, br.x),
                        min(tl.y, br.y),
                        abs(br.x - tl.x),
                        abs(br.y - tl.y),
                    ),
                paint = paint(c.paint),
            )
        }
        is DrawCommand.Text -> c.copy(origin = m(c.origin), paint = paint(c.paint))
        is DrawCommand.Clip -> c.copy(polygon = c.polygon.map(::m))
        DrawCommand.Restore -> c
    }
}

/**
 * Idea 35: shimmer / skeleton. Placeholder blocks with a traveling shine
 * band; gradient stops computed as data for backends with Brush support.
 */
data class ShimmerStops(
    val positions: List<Double>,
    val colors: List<Rgba>,
)

fun shimmerStops(
    progress: Double,
    base: Rgba,
    highlight: Rgba,
    bandWidth: Double = 0.32,
): ShimmerStops {
    val center = lerp(-bandWidth, 1.0 + bandWidth, wrap01(progress))
    val positions =
        listOf(
            clamp01(center - bandWidth),
            clamp01(center),
            clamp01(center + bandWidth),
        )
    return ShimmerStops(positions, listOf(base, highlight, base))
}

class SkeletonEngine(
    private val box: Rect2,
    private val baseColor: Rgba = Rgba(1.0, 1.0, 1.0, 0.14),
    private val highlightColor: Rgba = Rgba(1.0, 1.0, 1.0, 0.34),
) {
    data class Block(
        val rect: Rect2,
        val radius: Double,
    )

    /** Card skeleton: avatar circle, title lines, media block, button. */
    fun cardBlocks(): List<Block> {
        val x = box.left + 18.0
        val w = box.width - 36.0
        return listOf(
            Block(Rect2(x, box.top + 18.0, 46.0, 46.0), 23.0),
            Block(Rect2(x + 58.0, box.top + 24.0, w - 58.0, 15.0), 7.0),
            Block(Rect2(x + 58.0, box.top + 46.0, (w - 58.0) * 0.55, 12.0), 6.0),
            Block(Rect2(x, box.top + 82.0, w, box.height * 0.42), 12.0),
            Block(Rect2(x, box.top + 82.0 + box.height * 0.42 + 16.0, w * 0.92, 13.0), 6.0),
            Block(Rect2(x, box.top + 82.0 + box.height * 0.42 + 38.0, w * 0.74, 13.0), 6.0),
            Block(Rect2(x, box.bottom - 58.0, 118.0, 38.0), 19.0),
        )
    }

    fun frameAt(
        t: Double,
        revealContent: Double = 0.0,
    ): MotionFrame {
        val b = FrameBuilder()
        val shimmerPhase = wrap01(t / 1.5)
        val fade = 1.0 - clamp01(revealContent)
        if (fade <= 0.0) return b.build(t, "skeleton")
        for (block in cardBlocks()) {
            b.rect(block.rect, Paint(baseColor.scaleAlpha(fade)), block.radius)
            // Shine band clipped to the block.
            val bandX =
                lerp(
                    block.rect.left - block.rect.width * 0.4,
                    block.rect.right + block.rect.width * 0.4,
                    shimmerPhase,
                )
            val band = Rect2(bandX - 26.0, block.rect.top, 52.0, block.rect.height)
            b.clip(PathMath.roundedRect(block.rect, block.radius))
            b.rect(band, Paint(highlightColor.scaleAlpha(fade)))
            b.restore()
        }
        return b.build(t, "skeleton")
    }
}

/** Progress shimmer bar: fill + moving shine + percentage label. */
fun shimmerProgressFrame(
    box: Rect2,
    progress: Double,
    t: Double,
    color: Rgba = Rgba.fromHex("#4CC9F0"),
): MotionFrame {
    val b = FrameBuilder()
    val track = Rect2(box.left, box.center.y - 11.0, box.width, 22.0)
    b.rect(track, Paint(Rgba(1.0, 1.0, 1.0, 0.16)), cornerRadius = 11.0)
    val fillW = track.width * clamp01(progress)
    if (fillW > 4.0) {
        val fill = Rect2(track.left, track.top, fillW, track.height)
        b.rect(fill, Paint(color), cornerRadius = 11.0)
        b.addAll(lightSweep(fill, wrap01(t / 1.3), bandWidthFraction = 0.30))
        b.circle(
            Vec2(track.left + fillW, track.center.y),
            15.0,
            Paint(color.scaleAlpha(0.35)),
        )
        b.circle(Vec2(track.left + fillW, track.center.y), 8.0, Paint(Rgba.WHITE))
    }
    val label = "${(clamp01(progress) * 100).toInt()}%"
    b.text(
        label,
        Vec2(box.center.x - label.length * 7.0, track.top - 14.0),
        24.0,
        Paint(Rgba.WHITE),
        bold = true,
    )
    return b.build(t, "shimmer-progress")
}

/**
 * Idea 36: split-flap mechanical counter. Each digit flips through
 * intermediate glyphs with a two-half flap animation (top half falls,
 * bottom half rises), staggered right-to-left like airport boards.
 */
class SplitFlapEngine(
    private val center: Vec2,
    private val digitWidth: Double = 44.0,
    private val digitHeight: Double = 64.0,
    private val cardColor: Rgba = Rgba.fromHex("#1C1E2A"),
    private val textColor: Rgba = Rgba.WHITE,
) {
    data class DigitState(
        val char: Char,
        val nextChar: Char?,
        val flip: Double, // 0..1 within current flip
        val index: Int,
    )

    /**
     * Digit states while counting from [from] to [to] over [duration]:
     * each position cycles through the glyphs between its start/end digit.
     */
    fun statesAt(
        from: Long,
        to: Long,
        t: Double,
        duration: Double = 1.6,
    ): List<DigitState> {
        val width = max(from.toString().length, to.toString().length)
        val fromStr = from.toString().padStart(width, '0')
        val toStr = to.toString().padStart(width, '0')
        return (0 until width).map { i ->
            val startDigit = fromStr[i] - '0'
            val endDigit = toStr[i] - '0'
            val steps = ((endDigit - startDigit) + 10) % 10
            if (steps == 0) {
                return@map DigitState(toStr[i], null, 0.0, i)
            }
            // Rightmost digits start first.
            val delay = (width - 1 - i) * 0.10
            val local = windowProgress(t, delay, max(0.1, duration - delay))
            val eased = Easing.OUT_CUBIC.apply(local)
            val position = eased * steps
            val whole = floor(position).toInt()
            val frac = position - whole
            val current = (startDigit + whole) % 10
            val next = (startDigit + whole + 1) % 10
            if (local >= 1.0) {
                DigitState(toStr[i], null, 0.0, i)
            } else {
                DigitState(
                    char = '0' + current,
                    nextChar = '0' + next,
                    flip = frac,
                    index = i,
                )
            }
        }
    }

    /** Word split-flap: letters cycle through alphabet to target word. */
    fun wordStatesAt(
        from: String,
        to: String,
        t: Double,
        duration: Double = 1.8,
    ): List<DigitState> {
        val width = max(from.length, to.length)
        val fromPad = from.uppercase().padEnd(width, ' ')
        val toPad = to.uppercase().padEnd(width, ' ')
        val alphabet = " ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        return (0 until width).map { i ->
            val startIdx = max(0, alphabet.indexOf(fromPad[i]))
            val endIdx = max(0, alphabet.indexOf(toPad[i]))
            val steps = ((endIdx - startIdx) + alphabet.length) % alphabet.length
            if (steps == 0) return@map DigitState(toPad[i], null, 0.0, i)
            val delay = i * 0.06
            val local = windowProgress(t, delay, max(0.1, duration - delay))
            val eased = Easing.OUT_QUART.apply(local)
            val position = eased * steps
            val whole = floor(position).toInt()
            val frac = position - whole
            if (local >= 1.0) {
                DigitState(toPad[i], null, 0.0, i)
            } else {
                DigitState(
                    char = alphabet[(startIdx + whole) % alphabet.length],
                    nextChar = alphabet[(startIdx + whole + 1) % alphabet.length],
                    flip = frac,
                    index = i,
                )
            }
        }
    }

    fun frameAt(
        states: List<DigitState>,
        t: Double,
    ): MotionFrame {
        val b = FrameBuilder()
        val gap = 7.0
        val totalW = states.size * digitWidth + (states.size - 1) * gap
        var x = center.x - totalW / 2.0
        for (state in states) {
            val rect = Rect2(x, center.y - digitHeight / 2.0, digitWidth, digitHeight)
            drawDigit(b, rect, state)
            x += digitWidth + gap
        }
        return b.build(t, "split-flap")
    }

    private fun drawDigit(
        b: FrameBuilder,
        rect: Rect2,
        state: DigitState,
    ) {
        val fontSize = digitHeight * 0.72
        val baseline = rect.center.y + fontSize * 0.36

        fun glyph(
            ch: Char,
            clip: Rect2,
            scaleY: Double,
            shade: Double,
        ) {
            b.clip(clip.corners())
            b.text(
                ch.toString(),
                Vec2(rect.center.x - fontSize * 0.30, baseline),
                fontSize,
                Paint(textColor.scaleAlpha(shade)),
                scaleY = scaleY,
                bold = true,
                monospace = true,
            )
            b.restore()
        }
        val topHalf = Rect2(rect.left, rect.top, rect.width, rect.height / 2.0)
        val bottomHalf = Rect2(rect.left, rect.center.y, rect.width, rect.height / 2.0)
        b.rect(rect, Paint(cardColor), cornerRadius = 7.0)
        val next = state.nextChar
        if (next == null || state.flip <= 0.0) {
            glyph(state.char, rect, 1.0, 1.0)
        } else if (state.flip < 0.5) {
            // Top half of current digit falls (scaleY 1 -> 0), revealing next top.
            val f = state.flip / 0.5
            glyph(next, topHalf, 1.0, 0.92)
            glyph(state.char, bottomHalf, 1.0, 1.0)
            val flapScale = cos(f * PI / 2.0)
            b.clip(topHalf.corners())
            b.rect(
                Rect2(
                    rect.left,
                    rect.center.y - rect.height / 2.0 * flapScale,
                    rect.width,
                    rect.height / 2.0 * flapScale,
                ),
                Paint(cardColor.lighten(0.10)),
            )
            b.restore()
            glyph(state.char, topHalf, max(0.02, flapScale), 1.0 - f * 0.35)
        } else {
            // Bottom half of next digit rises into place.
            val f = (state.flip - 0.5) / 0.5
            glyph(next, topHalf, 1.0, 1.0)
            glyph(state.char, bottomHalf, 1.0, 0.85)
            val flapScale = sin(f * PI / 2.0)
            b.clip(bottomHalf.corners())
            b.rect(
                Rect2(rect.left, rect.center.y, rect.width, rect.height / 2.0 * flapScale),
                Paint(cardColor.lighten(0.06)),
            )
            b.restore()
            glyph(next, bottomHalf, max(0.02, flapScale), 0.75 + f * 0.25)
        }
        // Center seam + side notches.
        b.line(
            Vec2(rect.left + 2.0, rect.center.y),
            Vec2(rect.right - 2.0, rect.center.y),
            Paint(Rgba.BLACK.scaleAlpha(0.55), strokeWidth = 2.0, filled = false),
        )
        b.circle(Vec2(rect.left + 1.0, rect.center.y), 2.6, Paint(Rgba.BLACK.scaleAlpha(0.6)))
        b.circle(Vec2(rect.right - 1.0, rect.center.y), 2.6, Paint(Rgba.BLACK.scaleAlpha(0.6)))
        b.polyline(
            PathMath.roundedRect(rect, 7.0),
            Paint(Rgba.WHITE.scaleAlpha(0.16), 1.2, false),
            closed = true,
        )
    }

    fun counterFrame(
        from: Long,
        to: Long,
        t: Double,
        duration: Double = 1.6,
    ): MotionFrame = frameAt(statesAt(from, to, t, duration), t)

    fun wordFrame(
        from: String,
        to: String,
        t: Double,
        duration: Double = 1.8,
    ): MotionFrame = frameAt(wordStatesAt(from, to, t, duration), t)
}

/** Odometer: digit wheels roll continuously (casino counter). */
class OdometerEngine(
    private val center: Vec2,
    private val digitWidth: Double = 40.0,
    private val digitHeight: Double = 58.0,
) {
    fun frameAt(
        value: Double,
        digits: Int = 5,
        decimals: Int = 0,
        t: Double = 0.0,
    ): MotionFrame {
        val b = FrameBuilder()
        val scaled = value * Math.pow(10.0, decimals.toDouble())
        val totalSlots = digits + decimals
        val gap = 5.0
        val totalW =
            totalSlots * digitWidth + (totalSlots - 1) * gap +
                if (decimals > 0) 14.0 else 0.0
        var x = center.x - totalW / 2.0
        for (slot in 0 until totalSlots) {
            if (decimals > 0 && slot == digits) {
                b.text(
                    ".",
                    Vec2(x, center.y + digitHeight * 0.34),
                    digitHeight * 0.7,
                    Paint(Rgba.WHITE),
                    bold = true,
                )
                x += 14.0
            }
            val power = totalSlots - 1 - slot
            val place = Math.pow(10.0, power.toDouble())
            val digitFloat = (scaled / place) % 10.0
            val rect = Rect2(x, center.y - digitHeight / 2.0, digitWidth, digitHeight)
            b.rect(rect, Paint(Rgba.fromHex("#1C1E2A")), cornerRadius = 6.0)
            b.clip(rect.corners())
            val baseDigit = floor(digitFloat).toInt()
            val frac = digitFloat - baseDigit
            for (offset in -1..1) {
                val d = ((baseDigit + offset) % 10 + 10) % 10
                val y =
                    rect.center.y + digitHeight * 0.34 +
                        (offset - frac) * digitHeight * 0.92
                val alpha = 1.0 - abs(offset - frac) * 0.55
                b.text(
                    d.toString(),
                    Vec2(rect.center.x - digitHeight * 0.21, y),
                    digitHeight * 0.72,
                    Paint(Rgba.WHITE.scaleAlpha(clamp01(alpha))),
                    bold = true,
                    monospace = true,
                )
            }
            // Cylinder shading.
            b.rect(
                Rect2(rect.left, rect.top, rect.width, rect.height * 0.24),
                Paint(Rgba.BLACK.scaleAlpha(0.38)),
            )
            b.rect(
                Rect2(rect.left, rect.bottom - rect.height * 0.24, rect.width, rect.height * 0.24),
                Paint(Rgba.BLACK.scaleAlpha(0.38)),
            )
            b.restore()
            x += digitWidth + gap
        }
        return b.build(t, "odometer")
    }
}
