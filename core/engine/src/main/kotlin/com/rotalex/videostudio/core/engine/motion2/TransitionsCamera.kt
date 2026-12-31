package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Transitions and fake camera, ideas 25-28. A transition is geometry: the
 * clip polygon (or alpha field) of the incoming scene as a pure function of
 * progress, plus edge decoration. Backends clip scene B with the polygon
 * over scene A; continuity comes from progress being cue-global.
 */

enum class TransitionKind {
    WIPE_LEFT,
    WIPE_RIGHT,
    WIPE_UP,
    WIPE_DOWN,
    WIPE_DIAGONAL,
    IRIS_CIRCLE,
    IRIS_DIAMOND,
    CURTAIN_OPEN,
    CURTAIN_CLOSE,
    SPLIT_HORIZONTAL,
    SPLIT_VERTICAL,
    BLINDS,
    CHECKER,
    CLOCK_WIPE,
    STAR_WIPE,
    PIXEL_DISSOLVE,
    WAVE_WIPE,
}

data class TransitionState(
    val kind: TransitionKind,
    val progress: Double,
    /** Clip polygons for the incoming scene (union semantics). */
    val clipPolygons: List<List<Vec2>>,
    /** Alpha of incoming scene where polygon clip is not enough (dissolve). */
    val incomingAlpha: Double,
    /** Decoration commands drawn above both scenes (edge glow etc.). */
    val decoration: List<DrawCommand>,
)

class TransitionEngine(
    private val box: Rect2,
    private val kind: TransitionKind,
    private val easing: Easing = Easing.IN_OUT_CUBIC,
    private val seed: Long = 19L,
    private val edgeColor: Rgba = Rgba.fromHex("#FFC300"),
) {
    fun stateAt(rawProgress: Double): TransitionState {
        val p = easing.apply(clamp01(rawProgress))
        if (p <= 0.0) return TransitionState(kind, 0.0, emptyList(), 0.0, emptyList())
        if (p >= 1.0) {
            return TransitionState(kind, 1.0, listOf(box.corners()), 1.0, emptyList())
        }
        return when (kind) {
            TransitionKind.WIPE_LEFT -> wipe(p, Vec2(-1.0, 0.0))
            TransitionKind.WIPE_RIGHT -> wipe(p, Vec2(1.0, 0.0))
            TransitionKind.WIPE_UP -> wipe(p, Vec2(0.0, -1.0))
            TransitionKind.WIPE_DOWN -> wipe(p, Vec2(0.0, 1.0))
            TransitionKind.WIPE_DIAGONAL -> wipe(p, Vec2(1.0, 0.65).normalized())
            TransitionKind.IRIS_CIRCLE -> iris(p, diamond = false)
            TransitionKind.IRIS_DIAMOND -> iris(p, diamond = true)
            TransitionKind.CURTAIN_OPEN -> curtain(p, opening = true)
            TransitionKind.CURTAIN_CLOSE -> curtain(p, opening = false)
            TransitionKind.SPLIT_HORIZONTAL -> split(p, horizontal = true)
            TransitionKind.SPLIT_VERTICAL -> split(p, horizontal = false)
            TransitionKind.BLINDS -> blinds(p)
            TransitionKind.CHECKER -> checker(p)
            TransitionKind.CLOCK_WIPE -> clockWipe(p)
            TransitionKind.STAR_WIPE -> starWipe(p)
            TransitionKind.PIXEL_DISSOLVE -> dissolve(p)
            TransitionKind.WAVE_WIPE -> waveWipe(p)
        }
    }

    private fun wipe(
        p: Double,
        dir: Vec2,
    ): TransitionState {
        // Half-plane whose boundary sweeps along dir across the box diagonal.
        val corners = box.corners()
        val projections = corners.map { it.dot(dir) }
        val minP = projections.min()
        val maxP = projections.max()
        val threshold = lerp(minP, maxP, p)
        val poly = clipHalfPlane(corners, dir, threshold)
        val edgeCenter = box.center + dir * (threshold - box.center.dot(dir))
        val perp = dir.perpendicular()
        val diag = sqrt(box.width * box.width + box.height * box.height)
        val decoration =
            listOf(
                DrawCommand.Line(
                    edgeCenter - perp * diag / 2.0,
                    edgeCenter + perp * diag / 2.0,
                    Paint(edgeColor.scaleAlpha(0.9), strokeWidth = 3.0, filled = false),
                ),
            )
        return TransitionState(kind, p, listOf(poly), 1.0, decoration)
    }

    private fun clipHalfPlane(
        poly: List<Vec2>,
        dir: Vec2,
        threshold: Double,
    ): List<Vec2> {
        if (poly.isEmpty()) return poly
        val out = ArrayList<Vec2>()
        var prev = poly.last()
        var prevIn = prev.dot(dir) <= threshold
        for (cur in poly) {
            val curIn = cur.dot(dir) <= threshold
            if (curIn != prevIn) {
                val f = (threshold - prev.dot(dir)) / (cur.dot(dir) - prev.dot(dir))
                out.add(prev.lerpTo(cur, f))
            }
            if (curIn) out.add(cur)
            prev = cur
            prevIn = curIn
        }
        return out
    }

    private fun iris(
        p: Double,
        diamond: Boolean,
    ): TransitionState {
        val maxR = sqrt(box.width * box.width + box.height * box.height) / 2.0
        val r = maxR * p
        val poly =
            if (diamond) {
                listOf(
                    box.center + Vec2(0.0, -r * 1.25),
                    box.center + Vec2(r, 0.0),
                    box.center + Vec2(0.0, r * 1.25),
                    box.center + Vec2(-r, 0.0),
                )
            } else {
                PathMath.circlePoints(box.center, r, 72)
            }
        val decoration =
            listOf(
                DrawCommand.Polyline(
                    poly,
                    true,
                    Paint(edgeColor.scaleAlpha(0.85), strokeWidth = 3.0, filled = false),
                ),
            )
        return TransitionState(kind, p, listOf(poly), 1.0, decoration)
    }

    private fun curtain(
        p: Double,
        opening: Boolean,
    ): TransitionState {
        // Incoming scene revealed from center (open) or edges (close).
        val halfW = box.width / 2.0
        val polys =
            if (opening) {
                val w = halfW * p
                listOf(
                    Rect2(box.center.x - w, box.top, w * 2.0, box.height).corners(),
                )
            } else {
                val w = halfW * p
                listOf(
                    Rect2(box.left, box.top, w, box.height).corners(),
                    Rect2(box.right - w, box.top, w, box.height).corners(),
                )
            }
        val decoration = ArrayList<DrawCommand>()
        for (poly in polys) {
            decoration.add(
                DrawCommand.Polyline(
                    poly,
                    true,
                    Paint(edgeColor.scaleAlpha(0.7), strokeWidth = 2.4, filled = false),
                ),
            )
        }
        return TransitionState(kind, p, polys, 1.0, decoration)
    }

    private fun split(
        p: Double,
        horizontal: Boolean,
    ): TransitionState {
        // Before/after split: divider travels, incoming takes one side.
        val polys =
            if (horizontal) {
                val y = box.top + box.height * p
                listOf(Rect2(box.left, box.top, box.width, y - box.top).corners())
            } else {
                val x = box.left + box.width * p
                listOf(Rect2(box.left, box.top, x - box.left, box.height).corners())
            }
        val decoration =
            if (horizontal) {
                val y = box.top + box.height * p
                listOf(
                    DrawCommand.Line(
                        Vec2(box.left, y),
                        Vec2(box.right, y),
                        Paint(edgeColor, strokeWidth = 3.0, filled = false),
                    ),
                    DrawCommand.Circle(Vec2(box.center.x, y), 13.0, Paint(edgeColor)),
                )
            } else {
                val x = box.left + box.width * p
                listOf(
                    DrawCommand.Line(
                        Vec2(x, box.top),
                        Vec2(x, box.bottom),
                        Paint(edgeColor, strokeWidth = 3.0, filled = false),
                    ),
                    DrawCommand.Circle(Vec2(x, box.center.y), 13.0, Paint(edgeColor)),
                )
            }
        return TransitionState(kind, p, polys, 1.0, decoration)
    }

    private fun blinds(
        p: Double,
        slats: Int = 9,
    ): TransitionState {
        val polys = ArrayList<List<Vec2>>()
        val slatH = box.height / slats
        for (i in 0 until slats) {
            val local = windowProgress(p, i * 0.045, 0.62)
            if (local <= 0.0) continue
            val h = slatH * Easing.OUT_CUBIC.apply(local)
            polys.add(Rect2(box.left, box.top + i * slatH, box.width, h).corners())
        }
        return TransitionState(kind, p, polys, 1.0, emptyList())
    }

    private fun checker(
        p: Double,
        cols: Int = 6,
        rows: Int = 10,
    ): TransitionState {
        val polys = ArrayList<List<Vec2>>()
        val cw = box.width / cols
        val ch = box.height / rows
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val delay = ((r + c) % 2) * 0.34 + (r * cols + c) * 0.004
                val local = windowProgress(p, delay, 0.55)
                if (local <= 0.0) continue
                val s = Easing.OUT_BACK.apply(local)
                val cx = box.left + (c + 0.5) * cw
                val cy = box.top + (r + 0.5) * ch
                polys.add(
                    Rect2(cx - cw * s / 2.0, cy - ch * s / 2.0, cw * s, ch * s).corners(),
                )
            }
        }
        return TransitionState(kind, p, polys, 1.0, emptyList())
    }

    private fun clockWipe(p: Double): TransitionState {
        val sweep = p * TAU
        val maxR = sqrt(box.width * box.width + box.height * box.height)
        val pts = ArrayList<Vec2>()
        pts.add(box.center)
        val steps = max(2, (sweep / TAU * 72).toInt())
        for (i in 0..steps) {
            val a = -PI / 2.0 + sweep * i / steps
            pts.add(box.center + Vec2.fromPolar(a, maxR))
        }
        val edgeAngle = -PI / 2.0 + sweep
        val decoration =
            listOf(
                DrawCommand.Line(
                    box.center,
                    box.center + Vec2.fromPolar(edgeAngle, maxR / 2.0),
                    Paint(edgeColor.scaleAlpha(0.9), strokeWidth = 3.0, filled = false),
                ),
            )
        return TransitionState(kind, p, listOf(pts), 1.0, decoration)
    }

    private fun starWipe(p: Double): TransitionState {
        val maxR = sqrt(box.width * box.width + box.height * box.height) / 2.0
        val rotation = (1.0 - p) * 0.7
        val poly =
            PathMath.star(
                box.center,
                maxR * p * 1.15,
                maxR * p * 0.52,
                5,
                rotation = -PI / 2.0 + rotation,
            )
        return TransitionState(
            kind,
            p,
            listOf(poly),
            1.0,
            listOf(
                DrawCommand.Polyline(
                    poly,
                    true,
                    Paint(edgeColor.scaleAlpha(0.8), strokeWidth = 2.6, filled = false),
                ),
            ),
        )
    }

    private fun dissolve(
        p: Double,
        cols: Int = 18,
        rows: Int = 30,
    ): TransitionState {
        val polys = ArrayList<List<Vec2>>()
        val cw = box.width / cols
        val ch = box.height / rows
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val threshold = hash01(seed, (r * cols + c).toLong())
                if (p > threshold) {
                    polys.add(
                        Rect2(box.left + c * cw, box.top + r * ch, cw + 0.5, ch + 0.5).corners(),
                    )
                }
            }
        }
        return TransitionState(kind, p, polys, 1.0, emptyList())
    }

    private fun waveWipe(p: Double): TransitionState {
        val baseX = box.left + box.width * p
        val pts = ArrayList<Vec2>()
        pts.add(Vec2(box.left, box.top))
        val samples = 42
        for (i in 0..samples) {
            val f = i.toDouble() / samples
            val y = box.top + box.height * f
            val x = baseX + sin(f * TAU * 2.2 + p * 9.0) * 16.0 * sin(p * PI)
            pts.add(Vec2(x, y))
        }
        pts.add(Vec2(box.left, box.bottom))
        val edge = pts.subList(1, pts.size - 1)
        return TransitionState(
            kind,
            p,
            listOf(pts),
            1.0,
            listOf(
                DrawCommand.Polyline(
                    edge,
                    false,
                    Paint(edgeColor.scaleAlpha(0.85), strokeWidth = 3.0, filled = false),
                ),
            ),
        )
    }

    /** Covered fraction estimate by grid sampling (QA / tests). */
    fun coverageAt(
        rawProgress: Double,
        samplesPerAxis: Int = 40,
    ): Double {
        val state = stateAt(rawProgress)
        if (state.clipPolygons.isEmpty()) return 0.0
        var inside = 0
        val total = samplesPerAxis * samplesPerAxis
        for (iy in 0 until samplesPerAxis) {
            for (ix in 0 until samplesPerAxis) {
                val p =
                    Vec2(
                        box.left + box.width * (ix + 0.5) / samplesPerAxis,
                        box.top + box.height * (iy + 0.5) / samplesPerAxis,
                    )
                if (state.clipPolygons.any { PathMath.pointInPolygon(p, it) }) inside++
            }
        }
        return inside.toDouble() / total
    }
}

/**
 * Idea 26: fake 2.5D card flip/tilt. Rotation about Y approximated by
 * scaleX = cos(theta) with perspective skew and lambert-ish shading;
 * back face shows after 90 degrees. Light sweep crosses during the flip.
 */
data class FlipState(
    val theta: Double,
    val scaleX: Double,
    val showingBack: Boolean,
    val shade: Double, // 0 dark .. 1 bright multiplier
    val corners: List<Vec2>,
    val sweepX: Double, // 0..1 across card, -1 when absent
)

class CardFlipEngine(
    private val card: Rect2,
    private val perspective: Double = 0.22,
) {
    fun stateAt(
        progress: Double,
        turns: Int = 1,
    ): FlipState {
        val p = clamp01(progress)
        val theta = p * PI * turns
        return stateForTheta(theta)
    }

    fun stateForTheta(theta: Double): FlipState {
        val c = cos(theta)
        val s = sin(theta)
        val scaleX = abs(c)
        val showingBack = c < 0.0
        // Perspective: edge nearer viewer grows vertically.
        val nearBoost = 1.0 + perspective * abs(s)
        val cx = card.center.x
        val cy = card.center.y
        val halfW = card.width / 2.0 * scaleX
        val halfH = card.height / 2.0
        val skew = s * card.height * 0.045
        val corners =
            listOf(
                Vec2(cx - halfW, cy - halfH * (1.0 + (nearBoost - 1.0) * signOf(s)) + skew),
                Vec2(cx + halfW, cy - halfH * (1.0 - (nearBoost - 1.0) * signOf(s)) - skew),
                Vec2(cx + halfW, cy + halfH * (1.0 - (nearBoost - 1.0) * signOf(s)) - skew),
                Vec2(cx - halfW, cy + halfH * (1.0 + (nearBoost - 1.0) * signOf(s)) + skew),
            )
        val shade = 0.55 + 0.45 * abs(c)
        val sweep =
            if (abs(s) > 0.15) {
                clamp01(0.5 + s * 0.85)
            } else {
                -1.0
            }
        return FlipState(theta, scaleX, showingBack, shade, corners, sweep)
    }

    private fun signOf(v: Double): Double =
        when {
            v > 0.0 -> 1.0
            v < 0.0 -> -1.0
            else -> 0.0
        }

    /** Idle tilt following a virtual pointer orbit (hover feel, seekable). */
    fun tiltAt(
        t: Double,
        amplitude: Double = 0.16,
    ): FlipState {
        val thetaY = sin(t * 0.9) * amplitude
        val base = stateForTheta(thetaY)
        val tiltX = cos(t * 0.7) * amplitude * 0.6
        val shifted =
            base.corners.mapIndexed { i, p ->
                val dy = if (i < 2) -tiltX * card.height * 0.18 else tiltX * card.height * 0.18
                p + Vec2(0.0, dy * if (i % 2 == 0) 1.0 else 0.82)
            }
        return base.copy(corners = shifted)
    }

    fun frameAt(
        t: Double,
        progress: Double,
        frontColor: Rgba,
        backColor: Rgba,
        frontLabel: String = "",
        backLabel: String = "",
    ): MotionFrame {
        val state = stateAt(progress)
        val b = FrameBuilder()
        // Shadow under card narrows as card turns edge-on.
        b.add(
            DrawCommand.Ellipse(
                Vec2(card.center.x, card.bottom + 16.0),
                card.width * 0.42 * (0.35 + 0.65 * state.scaleX),
                11.0,
                0.0,
                Paint(Rgba(0.0, 0.0, 0.0, 0.30)),
            ),
        )
        val face = if (state.showingBack) backColor else frontColor
        val shaded =
            Rgba(
                face.r * state.shade,
                face.g * state.shade,
                face.b * state.shade,
                face.a,
            )
        b.polygon(state.corners, Paint(shaded))
        b.polyline(
            state.corners,
            Paint(Rgba.WHITE.scaleAlpha(0.35), 1.6, false),
            closed = true,
        )
        if (state.sweepX >= 0.0 && state.scaleX > 0.08) {
            val sx =
                lerp(
                    state.corners[0].x,
                    state.corners[1].x,
                    state.sweepX,
                )
            val sweepPoly =
                listOf(
                    Vec2(sx - 16.0 * state.scaleX, card.top),
                    Vec2(sx + 16.0 * state.scaleX, card.top),
                    Vec2(sx + 30.0 * state.scaleX, card.bottom),
                    Vec2(sx - 2.0 * state.scaleX, card.bottom),
                )
            b.clip(state.corners)
            b.polygon(sweepPoly, Paint(Rgba.WHITE.scaleAlpha(0.20)))
            b.restore()
        }
        val label = if (state.showingBack) backLabel else frontLabel
        if (label.isNotEmpty() && state.scaleX > 0.25) {
            b.text(
                label,
                Vec2(card.center.x - label.length * 8.0 * state.scaleX, card.center.y + 8.0),
                28.0,
                Paint(Rgba.WHITE.scaleAlpha(clamp01(state.scaleX * 1.6))),
                scaleX = state.scaleX,
                bold = true,
            )
        }
        return b.build(t, "card-flip")
    }
}

/** Light sweep band across any rect (shine pass, idea 26/35 kin). */
fun lightSweep(
    rect: Rect2,
    progress: Double,
    color: Rgba = Rgba.WHITE,
    bandWidthFraction: Double = 0.22,
    angle: Double = 0.42,
): List<DrawCommand> {
    val p = clamp01(progress)
    if (p <= 0.0 || p >= 1.0) return emptyList()
    val cx = lerp(rect.left - rect.width * 0.2, rect.right + rect.width * 0.2, p)
    val halfBand = rect.width * bandWidthFraction / 2.0
    val skew = tan(angle) * rect.height / 2.0
    val poly =
        listOf(
            Vec2(cx - halfBand + skew, rect.top),
            Vec2(cx + halfBand + skew, rect.top),
            Vec2(cx + halfBand - skew, rect.bottom),
            Vec2(cx - halfBand - skew, rect.bottom),
        )
    val alpha = sin(p * PI) * 0.28
    return listOf(
        DrawCommand.Clip(rect.corners()),
        DrawCommand.Polygon(poly, Paint(color.scaleAlpha(alpha))),
        DrawCommand.Restore,
    )
}

/**
 * Idea 27: ring tunnel / warp. Rings spawn far, accelerate toward camera
 * with perspective scale; rotation and hue drift with depth.
 */
class RingTunnelEngine(
    private val center: Vec2,
    private val maxRadius: Double,
    private val ringCount: Int = 16,
    private val speed: Double = 0.32,
    private val ramp: ColorRamp = ColorRamp.heat(),
    private val shape: Shape = Shape.CIRCLE,
) {
    enum class Shape { CIRCLE, SQUARE, HEXAGON, TRIANGLE }

    data class Ring(
        val radius: Double,
        val depth: Double,
        val rotation: Double,
        val color: Rgba,
        val alpha: Double,
    )

    fun ringsAt(t: Double): List<Ring> =
        (0 until ringCount)
            .map { i ->
                val depth = wrap01(i.toDouble() / ringCount + t * speed)
                // Perspective: radius grows exponentially as depth -> 1.
                val radius = maxRadius * (0.03 + 0.97 * depth * depth * depth)
                Ring(
                    radius = radius,
                    depth = depth,
                    rotation = t * 0.24 + i * 0.18,
                    color = ramp.colorAt(depth),
                    alpha = envelope(depth, 0.10, 0.16),
                )
            }.sortedBy { it.depth }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (ring in ringsAt(t)) {
            val width = 1.2 + ring.depth * 5.0
            val paint = Paint(ring.color.scaleAlpha(ring.alpha * 0.95), width, filled = false)
            when (shape) {
                Shape.CIRCLE -> b.circle(center, ring.radius, paint)
                Shape.SQUARE ->
                    b.polyline(
                        PathMath.regularPolygon(center, ring.radius, 4, ring.rotation + PI / 4.0),
                        paint,
                        closed = true,
                    )
                Shape.HEXAGON ->
                    b.polyline(
                        PathMath.regularPolygon(center, ring.radius, 6, ring.rotation),
                        paint,
                        closed = true,
                    )
                Shape.TRIANGLE ->
                    b.polyline(
                        PathMath.regularPolygon(center, ring.radius, 3, ring.rotation - PI / 2.0),
                        paint,
                        closed = true,
                    )
            }
        }
        b.circle(center, 4.0, Paint(Rgba.WHITE.scaleAlpha(0.9)))
        return b.build(t, "ring-tunnel")
    }
}

/** Starfield warp: stars streak radially outward (speed lines). */
class StarfieldEngine(
    private val box: Rect2,
    private val count: Int = 130,
    private val seed: Long = 41L,
    private val speed: Double = 0.55,
) {
    private data class Star(
        val angle: Double,
        val phase: Double,
        val size: Double,
        val hue: Double,
    )

    private val stars: List<Star> =
        run {
            val rng = Rng(seed)
            List(count) {
                Star(
                    angle = rng.nextDouble() * TAU,
                    phase = rng.nextDouble(),
                    size = 0.8 + rng.nextDouble() * 2.0,
                    hue = rng.nextDouble(),
                )
            }
        }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        val center = box.center
        val maxR = sqrt(box.width * box.width + box.height * box.height) / 2.0
        for (star in stars) {
            val depth = wrap01(star.phase + t * speed)
            val r = maxR * depth * depth
            val pos = center + Vec2.fromPolar(star.angle, r)
            if (!box.inset(-8.0, -8.0).contains(pos)) continue
            val trailR = maxR * max(0.0, depth - 0.055).pow2()
            val prev = center + Vec2.fromPolar(star.angle, trailR)
            val color = Rgba.fromHsv(0.55 + star.hue * 0.14, 0.35, 1.0)
            val alpha = envelope(depth, 0.08, 0.05)
            b.line(prev, pos, Paint(color.scaleAlpha(alpha), star.size, false))
            b.circle(pos, star.size * 0.75, Paint(Rgba.WHITE.scaleAlpha(alpha)))
        }
        return b.build(t, "starfield")
    }

    private fun Double.pow2(): Double = this * this
}

/**
 * Dolly-zoom fake: subject stays framed while background scale breathes
 * opposite; returns the two scales for a given progress.
 */
data class DollyZoomState(
    val subjectScale: Double,
    val backgroundScale: Double,
    val backgroundBlurAlpha: Double,
    val vignette: Double,
)

fun dollyZoomAt(
    progress: Double,
    intensity: Double = 0.55,
): DollyZoomState {
    val p = Easing.IN_OUT_CUBIC.apply(clamp01(progress))
    val wave = sin(p * PI) // out and back
    return DollyZoomState(
        subjectScale = 1.0 + wave * 0.10 * intensity,
        backgroundScale = 1.0 + wave * intensity,
        backgroundBlurAlpha = wave * 0.35,
        vignette = 0.22 + wave * 0.30,
    )
}

/** Camera pan/zoom over a virtual scene: transform helpers for layers. */
data class Camera2D(
    val center: Vec2,
    val zoom: Double = 1.0,
    val rotation: Double = 0.0,
) {
    fun applyTo(
        point: Vec2,
        viewport: Rect2,
    ): Vec2 {
        val rotated = (point - center).rotate(rotation)
        return viewport.center + rotated * zoom
    }

    fun scaleLength(length: Double): Double = length * zoom

    fun lerpTo(
        other: Camera2D,
        t: Double,
    ): Camera2D {
        val eased = Easing.IN_OUT_CUBIC.apply(clamp01(t))
        return Camera2D(
            center = center.lerpTo(other.center, eased),
            // Geometric zoom interpolation feels uniform.
            zoom = exp(lerp(lnOf(zoom), lnOf(other.zoom), eased)),
            rotation = lerp(rotation, other.rotation, eased),
        )
    }

    private fun lnOf(v: Double): Double = kotlin.math.ln(max(1e-9, v))

    private fun exp(v: Double): Double = kotlin.math.exp(v)

    companion object {
        /** Ken Burns drift between two framings over [duration]. */
        fun kenBurns(
            from: Camera2D,
            to: Camera2D,
            t: Double,
            duration: Double,
        ): Camera2D = from.lerpTo(to, windowProgress(t, 0.0, duration))

        /** Handheld shake: seeded noise offsets, amplitude in units. */
        fun handheld(
            base: Camera2D,
            t: Double,
            amplitude: Double = 3.0,
            seed: Long = 8L,
        ): Camera2D {
            val nx = Noise2D(seed).fbm(t * 1.7, 0.0, 3)
            val ny = Noise2D(seed + 1).fbm(t * 1.9, 40.0, 3)
            val nr = Noise2D(seed + 2).fbm(t * 1.3, 80.0, 2) * 0.006
            return base.copy(
                center = base.center + Vec2(nx * amplitude, ny * amplitude),
                rotation = base.rotation + nr,
            )
        }

        /** Impact shake decaying after an event at [eventTime]. */
        fun impactShake(
            base: Camera2D,
            t: Double,
            eventTime: Double,
            strength: Double = 14.0,
            seed: Long = 9L,
        ): Camera2D {
            val local = t - eventTime
            if (local < 0.0) return base
            val decay = exp(-local * 7.0)
            val amp = strength * decay
            val nx = hashSigned(seed, (t * 47.0).toLong())
            val ny = hashSigned(seed + 3, (t * 53.0).toLong())
            return base.copy(center = base.center + Vec2(nx * amp, ny * amp * 0.7))
        }
    }
}

/**
 * Idea 28a: full theme morph. Background color crossfades in HSV while a
 * shape (circle/blob/rect) expands from an origin carrying the new theme;
 * foreground roles interpolate with staggered timing.
 */
class ThemeMorphEngine(
    private val box: Rect2,
    private val fromBg: Rgba,
    private val toBg: Rgba,
    private val origin: Vec2,
    private val shape: Shape = Shape.CIRCLE,
    private val seed: Long = 23L,
) {
    enum class Shape { CIRCLE, BLOB, ROUNDED_RECT, DIAGONAL }

    fun backgroundAt(progress: Double): Rgba = lerpHsv(fromBg, toBg, Easing.IN_OUT_CUBIC.apply(clamp01(progress)))

    fun expandingShapeAt(progress: Double): List<Vec2> {
        val p = Easing.IN_OUT_CUBIC.apply(clamp01(progress))
        val maxR = box.corners().maxOf { it.distanceTo(origin) }
        val r = maxR * p
        return when (shape) {
            Shape.CIRCLE -> PathMath.circlePoints(origin, r, 72)
            Shape.BLOB -> {
                val noise = Noise2D(seed)
                (0 until 72).map { i ->
                    val a = i / 72.0 * TAU
                    val wobble =
                        1.0 + noise.value(cos(a) * 1.6 + 4.0, sin(a) * 1.6) * 0.16 *
                            sin(p * PI)
                    origin + Vec2.fromPolar(a, r * wobble)
                }
            }
            Shape.ROUNDED_RECT -> {
                val w = box.width * p * 1.05
                val h = box.height * p * 1.05
                PathMath.roundedRect(
                    Rect2(origin.x - w / 2.0, origin.y - h / 2.0, w, h),
                    radius = 42.0 * (1.0 - p) + 4.0,
                )
            }
            Shape.DIAGONAL -> {
                val dir = Vec2(1.0, 0.6).normalized()
                val corners = box.corners()
                val projs = corners.map { it.dot(dir) }
                val threshold = lerp(projs.min(), projs.max(), p)
                // Reuse half-plane clip via TransitionEngine geometry.
                val engine = TransitionEngine(box, TransitionKind.WIPE_DIAGONAL, Easing.LINEAR)
                engine.stateAt(p).clipPolygons.firstOrNull() ?: corners
            }
        }
    }

    fun frameAt(
        t: Double,
        progress: Double,
    ): MotionFrame {
        val b = FrameBuilder()
        b.rect(box, Paint(fromBg))
        if (progress > 0.0) {
            b.clip(box.corners())
            b.polygon(expandingShapeAt(progress), Paint(toBg))
            b.restore()
        }
        return b.build(t, "theme-morph")
    }

    /** Role color during morph with per-role stagger. */
    fun roleColorAt(
        from: Rgba,
        to: Rgba,
        progress: Double,
        roleIndex: Int,
    ): Rgba {
        val local = windowProgress(progress, roleIndex * 0.07, 0.72)
        return lerpHsv(from, to, Easing.IN_OUT_CUBIC.apply(local))
    }
}

/**
 * Idea 28b: shape morph between silhouettes. Equal-topology morphs lerp
 * directly; arbitrary shapes are arc-length resampled and rotationally
 * aligned (best cyclic shift) before lerping.
 */
object ShapeMorph {
    fun morph(
        a: List<Vec2>,
        b: List<Vec2>,
        progress: Double,
        samples: Int = 96,
    ): List<Vec2> {
        require(a.size >= 3 && b.size >= 3) { "polygons need 3+ points" }
        val pa = PathMath.resample(a, samples, closed = true)
        val pbRaw = PathMath.resample(b, samples, closed = true)
        val shift = bestShift(pa, pbRaw)
        val pb = List(samples) { pbRaw[(it + shift) % samples] }
        val eased = Easing.IN_OUT_CUBIC.apply(clamp01(progress))
        return pa.indices.map { i ->
            val p = pa[i].lerpTo(pb[i], eased)
            // Slight arc lift mid-morph so vertices do not collapse linearly.
            val lift = sin(eased * PI) * 0.04
            val center = PathMath.polygonCentroid(pa).lerpTo(PathMath.polygonCentroid(pb), eased)
            center + (p - center) * (1.0 + lift)
        }
    }

    fun bestShift(
        a: List<Vec2>,
        b: List<Vec2>,
    ): Int {
        require(a.size == b.size) { "same sample count" }
        val n = a.size
        var best = 0
        var bestCost = Double.MAX_VALUE
        // Coarse-to-fine would be faster; n is small (<= 192) so exact is fine.
        for (shift in 0 until n) {
            var cost = 0.0
            for (i in 0 until n) {
                cost += a[i].distanceTo(b[(i + shift) % n])
                if (cost >= bestCost) break
            }
            if (cost < bestCost) {
                bestCost = cost
                best = shift
            }
        }
        return best
    }

    fun frameAt(
        t: Double,
        a: List<Vec2>,
        b: List<Vec2>,
        progress: Double,
        colorFrom: Rgba,
        colorTo: Rgba,
    ): MotionFrame {
        val builder = FrameBuilder()
        val shape = morph(a, b, progress)
        builder.polygon(shape, Paint(lerpHsv(colorFrom, colorTo, clamp01(progress))))
        return builder.build(t, "shape-morph")
    }

    /** Morph chain through several silhouettes with hold times. */
    fun chainAt(
        shapes: List<List<Vec2>>,
        t: Double,
        morphSeconds: Double,
        holdSeconds: Double,
    ): List<Vec2> {
        require(shapes.isNotEmpty()) { "shapes empty" }
        if (shapes.size == 1) return shapes[0]
        val cycle = morphSeconds + holdSeconds
        val total = cycle * (shapes.size - 1)
        val tt = clamp(t, 0.0, total)
        val index = min(shapes.size - 2, (tt / cycle).toInt())
        val local = tt - index * cycle
        val progress = windowProgress(local, holdSeconds, morphSeconds)
        return morph(shapes[index], shapes[index + 1], progress)
    }
}

/** Parallax layers: offsets per depth for a camera move (idea 10 kin, 27). */
data class ParallaxLayer(
    val depth: Double,
    val commands: List<DrawCommand>,
)

fun parallaxOffsets(
    cameraDelta: Vec2,
    depths: List<Double>,
): List<Vec2> = depths.map { d -> cameraDelta * (1.0 - clamp01(d)) * -1.0 }

fun shiftCommands(
    commands: List<DrawCommand>,
    delta: Vec2,
): List<DrawCommand> =
    commands.map { c ->
        when (c) {
            is DrawCommand.Line -> c.copy(from = c.from + delta, to = c.to + delta)
            is DrawCommand.Polyline -> c.copy(points = c.points.map { it + delta })
            is DrawCommand.Polygon -> c.copy(points = c.points.map { it + delta })
            is DrawCommand.Circle -> c.copy(center = c.center + delta)
            is DrawCommand.Ellipse -> c.copy(center = c.center + delta)
            is DrawCommand.Arc -> c.copy(center = c.center + delta)
            is DrawCommand.RectCmd ->
                c.copy(
                    rect = Rect2(c.rect.left + delta.x, c.rect.top + delta.y, c.rect.width, c.rect.height),
                )
            is DrawCommand.Text -> c.copy(origin = c.origin + delta)
            is DrawCommand.Clip -> c.copy(polygon = c.polygon.map { it + delta })
            DrawCommand.Restore -> c
        }
    }

fun scaleCommands(
    commands: List<DrawCommand>,
    center: Vec2,
    scale: Double,
): List<DrawCommand> {
    fun s(p: Vec2): Vec2 = center + (p - center) * scale
    return commands.map { c ->
        when (c) {
            is DrawCommand.Line -> c.copy(from = s(c.from), to = s(c.to))
            is DrawCommand.Polyline -> c.copy(points = c.points.map(::s))
            is DrawCommand.Polygon -> c.copy(points = c.points.map(::s))
            is DrawCommand.Circle -> c.copy(center = s(c.center), radius = c.radius * scale)
            is DrawCommand.Ellipse ->
                c.copy(
                    center = s(c.center),
                    radiusX = c.radiusX * scale,
                    radiusY = c.radiusY * scale,
                )
            is DrawCommand.Arc -> c.copy(center = s(c.center), radius = c.radius * scale)
            is DrawCommand.RectCmd -> {
                val tl = s(Vec2(c.rect.left, c.rect.top))
                c.copy(rect = Rect2(tl.x, tl.y, c.rect.width * scale, c.rect.height * scale))
            }
            is DrawCommand.Text ->
                c.copy(
                    origin = s(c.origin),
                    fontSize = c.fontSize * scale,
                )
            is DrawCommand.Clip -> c.copy(polygon = c.polygon.map(::s))
            DrawCommand.Restore -> c
        }
    }
}
