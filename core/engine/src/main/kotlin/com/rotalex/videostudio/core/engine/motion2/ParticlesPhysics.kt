package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Particle and physics engines, ideas 20-24. Two strategies, both seek(t):
 * closed-form ballistic motion (confetti, orbits) evaluated directly at t,
 * and bounded deterministic re-simulation from t=0 with a fixed timestep
 * (boids, spring mesh, pile) so scrubbing backwards is exact.
 */

data class ParticleState(
    val position: Vec2,
    val velocity: Vec2,
    val rotation: Double,
    val scale: Double,
    val alpha: Double,
    val color: Rgba,
    val shape: ParticleShape,
    val size: Double,
)

enum class ParticleShape { RECT, CIRCLE, TRIANGLE, STAR, RING, LINE, ELLIPSE }

/**
 * Idea 20: closed-form confetti. Each piece has seeded launch velocity,
 * gravity, quadratic-ish drag approximated by exponential velocity decay,
 * flutter (sinusoidal sway + flip scaleX = cos) and spin. No integration:
 * position(t) is analytic, so any frame is O(1) per piece.
 */
class ConfettiEngine(
    private val origin: Vec2,
    private val count: Int = 140,
    private val seed: Long = 99L,
    private val palette: List<Rgba> = ChartStyle().palette,
    private val gravity: Double = 620.0,
    private val spreadRadians: Double = PI * 0.9,
    private val launchAngle: Double = -PI / 2.0,
    private val power: Double = 520.0,
    private val lifetime: Double = 2.6,
) {
    init {
        require(count in 0..2000) { "count 0..2000" }
    }

    private data class Piece(
        val vx: Double,
        val vy: Double,
        val drag: Double,
        val spin: Double,
        val flutterFreq: Double,
        val flutterPhase: Double,
        val swayAmp: Double,
        val size: Double,
        val color: Rgba,
        val shape: ParticleShape,
        val delay: Double,
        val wobble: Double,
    )

    private val pieces: List<Piece> =
        run {
            val rng = Rng(seed)
            List(count) {
                val angle = launchAngle + (rng.nextDouble() - 0.5) * spreadRadians
                val speed = power * (0.45 + rng.nextDouble() * 0.85)
                Piece(
                    vx = cos(angle) * speed,
                    vy = sin(angle) * speed,
                    drag = 0.55 + rng.nextDouble() * 0.9,
                    spin = (rng.nextDouble() - 0.5) * 14.0,
                    flutterFreq = 6.0 + rng.nextDouble() * 9.0,
                    flutterPhase = rng.nextDouble() * TAU,
                    swayAmp = 14.0 + rng.nextDouble() * 30.0,
                    size = 4.0 + rng.nextDouble() * 6.0,
                    color = palette[rng.rangeInt(0, palette.size)],
                    shape = ParticleShape.entries[rng.rangeInt(0, 4)],
                    delay = rng.nextDouble() * 0.12,
                    wobble = rng.nextDouble() * TAU,
                )
            }
        }

    fun particlesAt(t: Double): List<ParticleState> {
        val out = ArrayList<ParticleState>(count)
        for (p in pieces) {
            val local = t - p.delay
            if (local < 0.0 || local > lifetime) continue
            // Analytic solution of v' = -drag*v + g (per axis).
            val k = p.drag
            val decay = exp(-k * local)
            val x =
                origin.x + p.vx * (1.0 - decay) / k +
                    sin(p.flutterPhase + local * p.flutterFreq) * p.swayAmp * min(1.0, local)
            val terminalVy = gravity / k
            val y =
                origin.y + terminalVy * local +
                    (p.vy - terminalVy) * (1.0 - decay) / k
            val vx = p.vx * decay
            val vy = terminalVy + (p.vy - terminalVy) * decay
            val fade = envelope(local / lifetime, 0.04, 0.30)
            val flip = cos(p.wobble + local * p.flutterFreq * 0.9)
            out.add(
                ParticleState(
                    position = Vec2(x, y),
                    velocity = Vec2(vx, vy),
                    rotation = p.spin * local,
                    scale = max(0.12, abs(flip)),
                    alpha = fade,
                    color = p.color,
                    shape = p.shape,
                    size = p.size,
                ),
            )
        }
        return out
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (p in particlesAt(t)) drawParticle(b, p)
        return b.build(t, "confetti")
    }
}

fun drawParticle(
    b: FrameBuilder,
    p: ParticleState,
) {
    val paint = Paint(p.color.scaleAlpha(p.alpha))
    val s = p.size
    when (p.shape) {
        ParticleShape.CIRCLE -> b.circle(p.position, s * 0.5 * p.scale, paint)
        ParticleShape.RING ->
            b.circle(
                p.position,
                s * 0.55,
                Paint(p.color.scaleAlpha(p.alpha), strokeWidth = 1.8, filled = false),
            )
        ParticleShape.RECT -> {
            val w = s * p.scale
            val h = s * 0.62
            val corners =
                listOf(
                    Vec2(-w / 2, -h / 2),
                    Vec2(w / 2, -h / 2),
                    Vec2(w / 2, h / 2),
                    Vec2(-w / 2, h / 2),
                ).map { p.position + it.rotate(p.rotation) }
            b.polygon(corners, paint)
        }
        ParticleShape.TRIANGLE -> {
            val pts =
                (0 until 3).map {
                    p.position + Vec2.fromPolar(p.rotation + it * TAU / 3.0, s * 0.62 * p.scale)
                }
            b.polygon(pts, paint)
        }
        ParticleShape.STAR -> {
            val pts = PathMath.star(p.position, s * 0.7 * p.scale, s * 0.32, 5, p.rotation)
            b.polygon(pts, paint)
        }
        ParticleShape.ELLIPSE ->
            b.add(
                DrawCommand.Ellipse(
                    p.position,
                    s * 0.7 * p.scale,
                    s * 0.42 * p.scale,
                    p.rotation,
                    paint,
                ),
            )
        ParticleShape.LINE -> {
            val dir = Vec2.fromPolar(p.rotation, s * 0.8)
            b.line(
                p.position - dir,
                p.position + dir,
                Paint(p.color.scaleAlpha(p.alpha), strokeWidth = 2.2, filled = false),
            )
        }
    }
}

/** Cannon variant: two side cannons firing inward (celebration staple). */
fun confettiCannonsFrame(
    box: Rect2,
    t: Double,
    seed: Long = 5L,
    countPerCannon: Int = 90,
): MotionFrame {
    val left =
        ConfettiEngine(
            origin = Vec2(box.left + 6.0, box.bottom - 10.0),
            count = countPerCannon,
            seed = seed,
            launchAngle = -PI / 3.2,
            spreadRadians = PI * 0.42,
        )
    val right =
        ConfettiEngine(
            origin = Vec2(box.right - 6.0, box.bottom - 10.0),
            count = countPerCannon,
            seed = seed + 1,
            launchAngle = -PI + PI / 3.2,
            spreadRadians = PI * 0.42,
        )
    val b = FrameBuilder()
    b.addAll(left.frameAt(t).commands)
    b.addAll(right.frameAt(t).commands)
    return b.build(t, "confetti-cannons")
}

/** Rain/snow ambient fall: closed-form wrap-around columns. */
class PrecipitationEngine(
    private val box: Rect2,
    private val count: Int = 160,
    private val seed: Long = 21L,
    private val kind: Kind = Kind.SNOW,
    private val wind: Double = 18.0,
) {
    enum class Kind { SNOW, RAIN, EMBERS, PETALS }

    private data class Drop(
        val x0: Double,
        val phase: Double,
        val speed: Double,
        val size: Double,
        val swayPhase: Double,
        val swayAmp: Double,
    )

    private val drops: List<Drop> =
        run {
            val rng = Rng(seed)
            List(count) {
                Drop(
                    x0 = rng.nextDouble(),
                    phase = rng.nextDouble(),
                    speed = 0.55 + rng.nextDouble() * 0.9,
                    size = 1.4 + rng.nextDouble() * 3.2,
                    swayPhase = rng.nextDouble() * TAU,
                    swayAmp = 4.0 + rng.nextDouble() * 16.0,
                )
            }
        }

    fun particlesAt(t: Double): List<ParticleState> {
        val baseSpeed =
            when (kind) {
                Kind.SNOW -> 46.0
                Kind.RAIN -> 460.0
                Kind.EMBERS -> -38.0
                Kind.PETALS -> 34.0
            }
        return drops.map { d ->
            val travel = (d.phase + t * baseSpeed * d.speed / max(1.0, box.height))
            val yFrac = wrap01(travel)
            val y = box.top + yFrac * box.height
            val sway =
                when (kind) {
                    Kind.RAIN -> 0.0
                    else -> sin(d.swayPhase + t * (0.9 + d.speed)) * d.swayAmp
                }
            val x = box.left + wrap01(d.x0 + t * wind / max(1.0, box.width)) * box.width + sway
            val (color, shape, alpha) =
                when (kind) {
                    Kind.SNOW -> Triple(Rgba.WHITE, ParticleShape.CIRCLE, 0.85)
                    Kind.RAIN -> Triple(Rgba.fromHex("#9AD1F5"), ParticleShape.LINE, 0.5)
                    Kind.EMBERS ->
                        Triple(
                            Rgba.fromHex("#FF9E3D"),
                            ParticleShape.CIRCLE,
                            0.55 + 0.45 * sin(t * 7.0 + d.swayPhase * 3.0),
                        )
                    Kind.PETALS -> Triple(Rgba.fromHex("#FFB7C5"), ParticleShape.ELLIPSE, 0.9)
                }
            ParticleState(
                position = Vec2(x, y),
                velocity = Vec2(wind, baseSpeed * d.speed),
                rotation =
                    when (kind) {
                        Kind.RAIN -> PI / 2.0 + wind / 900.0
                        Kind.PETALS -> d.swayPhase + t * d.speed * 1.6
                        else -> 0.0
                    },
                scale = 1.0,
                alpha = alpha * envelope(yFrac, 0.03, 0.03),
                color = color,
                shape = shape,
                size = if (kind == Kind.RAIN) d.size * 4.2 else d.size * 2.0,
            )
        }
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (p in particlesAt(t)) drawParticle(b, p)
        return b.build(t, "precipitation")
    }
}

/**
 * Idea 21: falling objects with bounce + squash, stacking into a pile.
 * Analytic bounce series: impact times from energy loss, squash from
 * impact proximity. Objects land on a seeded pile profile.
 */
class BouncePileEngine(
    private val box: Rect2,
    private val count: Int = 26,
    private val seed: Long = 31L,
    private val gravity: Double = 980.0,
    private val palette: List<Rgba> = ChartStyle().palette,
) {
    data class Ball(
        val center: Vec2,
        val radius: Double,
        val squashX: Double,
        val squashY: Double,
        val color: Rgba,
        val rotation: Double,
        val label: String?,
        val settled: Boolean,
    )

    private data class Spec(
        val x: Double,
        val radius: Double,
        val dropHeight: Double,
        val delay: Double,
        val restitution: Double,
        val color: Rgba,
        val restY: Double,
        val spin: Double,
    )

    private val specs: List<Spec> =
        run {
            val rng = Rng(seed)
            val columns = 7
            val columnHeights = DoubleArray(columns)
            List(count) { i ->
                val radius = 13.0 + rng.nextDouble() * 15.0
                val col = i % columns
                val colW = box.width / columns
                val x = box.left + colW * (col + 0.5) + (rng.nextDouble() - 0.5) * colW * 0.34
                val restY = box.bottom - columnHeights[col] - radius
                columnHeights[col] += radius * 1.62
                Spec(
                    x = x,
                    radius = radius,
                    dropHeight = box.height * (0.55 + rng.nextDouble() * 0.5),
                    delay = i * 0.09 + rng.nextDouble() * 0.05,
                    restitution = 0.42 + rng.nextDouble() * 0.22,
                    color = palette[rng.rangeInt(0, palette.size)],
                    restY = restY,
                    spin = (rng.nextDouble() - 0.5) * 3.0,
                )
            }
        }

    /**
     * Height above rest position at local time, from the bounce series:
     * fall h, rebound h*e^2, h*e^4, ... each leg parabolic.
     */
    fun heightAt(
        specIndex: Int,
        localT: Double,
    ): Pair<Double, Boolean> {
        val s = specs[specIndex]
        if (localT < 0.0) return s.dropHeight to false
        var h = s.dropHeight
        var t = localT
        var guard = 0
        while (guard < 40) {
            val fallTime = sqrt(2.0 * h / gravity)
            if (guard == 0) {
                if (t < fallTime) {
                    val y = h - 0.5 * gravity * t * t
                    return max(0.0, y) to false
                }
                t -= fallTime
            } else {
                val legTime = 2.0 * fallTime
                if (t < legTime) {
                    val v0 = sqrt(2.0 * gravity * h)
                    val y = v0 * t - 0.5 * gravity * t * t
                    return max(0.0, y) to false
                }
                t -= legTime
            }
            h *= s.restitution * s.restitution
            if (h < 0.6) return 0.0 to true
            guard++
        }
        return 0.0 to true
    }

    fun ballsAt(t: Double): List<Ball> =
        specs.mapIndexed { i, s ->
            val local = t - s.delay
            val (height, settled) = heightAt(i, local)
            // Squash near ground contact, stretch while moving fast.
            val contact = if (settled) 0.0 else exp(-height / (s.radius * 0.55))
            val squashY = 1.0 - 0.34 * contact
            val squashX = 1.0 + 0.26 * contact
            Ball(
                center = Vec2(s.x, s.restY - height),
                radius = s.radius,
                squashX = squashX,
                squashY = squashY,
                color = s.color,
                rotation = s.spin * max(0.0, local),
                label = null,
                settled = settled,
            )
        }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        b.line(
            Vec2(box.left, box.bottom),
            Vec2(box.right, box.bottom),
            Paint(Rgba(1.0, 1.0, 1.0, 0.4), strokeWidth = 2.0, filled = false),
        )
        for (ball in ballsAt(t)) {
            // Soft shadow scales with height above rest.
            b.add(
                DrawCommand.Ellipse(
                    Vec2(ball.center.x, box.bottom - 2.0),
                    ball.radius * 0.9,
                    ball.radius * 0.18,
                    0.0,
                    Paint(Rgba(0.0, 0.0, 0.0, 0.25)),
                ),
            )
            b.add(
                DrawCommand.Ellipse(
                    ball.center,
                    ball.radius * ball.squashX,
                    ball.radius * ball.squashY,
                    0.0,
                    Paint(ball.color),
                ),
            )
            val shine = ball.center + Vec2(-ball.radius * 0.34, -ball.radius * 0.38)
            b.circle(shine, ball.radius * 0.20, Paint(Rgba.WHITE.scaleAlpha(0.55)))
        }
        return b.build(t, "bounce-pile")
    }
}

/** Single bouncing ball with squash-stretch and motion trail (logo sting). */
fun bouncingBallFrame(
    center: Vec2,
    radius: Double,
    floorY: Double,
    t: Double,
    color: Rgba,
    period: Double = 0.9,
): MotionFrame {
    val phase = wrap01(t / period)
    // Parabola height, squash at phase 0/1 contact.
    val height = 4.0 * phase * (1.0 - phase)
    val drop = (floorY - radius - center.y)
    val y = center.y + drop * (1.0 - height)
    val contact = exp(-height * 7.0)
    val b = FrameBuilder()
    for (i in 1..5) {
        val pastPhase = wrap01((t - i * 0.03) / period)
        val pastH = 4.0 * pastPhase * (1.0 - pastPhase)
        val pastY = center.y + drop * (1.0 - pastH)
        b.circle(
            Vec2(center.x, pastY),
            radius * (1.0 - i * 0.12),
            Paint(color.scaleAlpha(0.16 - i * 0.024)),
        )
    }
    b.add(
        DrawCommand.Ellipse(
            Vec2(center.x, floorY),
            radius * (1.15 - height * 0.5),
            radius * 0.16,
            0.0,
            Paint(Rgba(0.0, 0.0, 0.0, 0.30 - height * 0.16)),
        ),
    )
    b.add(
        DrawCommand.Ellipse(
            Vec2(center.x, y),
            radius * (1.0 + 0.30 * contact),
            radius * (1.0 - 0.36 * contact),
            0.0,
            Paint(color),
        ),
    )
    return b.build(t, "bouncing-ball")
}

/**
 * Idea 22: Lissajous / parametric trails with a bright head, and fake-3D
 * elliptical orbits with depth-scaled planets.
 */
class LissajousEngine(
    private val center: Vec2,
    private val radiusX: Double,
    private val radiusY: Double,
    private val freqX: Double = 3.0,
    private val freqY: Double = 2.0,
    private val phaseShift: Double = PI / 2.0,
    private val color: Rgba = Rgba.fromHex("#4CC9F0"),
    private val trailFraction: Double = 0.42,
) {
    fun pointAt(u: Double): Vec2 =
        center +
            Vec2(
                sin(freqX * u + phaseShift) * radiusX,
                sin(freqY * u) * radiusY,
            )

    fun frameAt(
        t: Double,
        speed: Double = 0.55,
    ): MotionFrame {
        val b = FrameBuilder()
        val head = t * speed * TAU
        val trail = trailFraction * TAU
        val segments = 90
        var prev: Vec2? = null
        for (i in 0..segments) {
            val f = i.toDouble() / segments
            val u = head - trail * (1.0 - f)
            val p = pointAt(u)
            if (prev != null) {
                b.line(
                    prev,
                    p,
                    Paint(color.scaleAlpha(0.05 + 0.95 * f * f), strokeWidth = 1.0 + 2.6 * f, filled = false),
                )
            }
            prev = p
        }
        val hp = pointAt(head)
        b.circle(hp, 10.0, Paint(color.scaleAlpha(0.30)))
        b.circle(hp, 4.6, Paint(Rgba.WHITE))
        // Faint full curve ghost.
        val ghost = (0..140).map { pointAt(it / 140.0 * TAU) }
        b.polyline(ghost, Paint(color.scaleAlpha(0.10), 1.2, false), closed = true)
        return b.build(t, "lissajous")
    }
}

data class OrbitBody(
    val radius: Double,
    val periodSeconds: Double,
    val size: Double,
    val color: Rgba,
    val phase: Double = 0.0,
    val ring: Boolean = false,
)

class OrbitEngine(
    private val center: Vec2,
    private val bodies: List<OrbitBody>,
    private val tilt: Double = 0.38, // y squash for fake 3D
    private val sunColor: Rgba = Rgba.fromHex("#FFC300"),
    private val sunRadius: Double = 17.0,
) {
    data class BodyState(
        val body: OrbitBody,
        val position: Vec2,
        val depth: Double,
        val scale: Double,
    )

    fun statesAt(t: Double): List<BodyState> =
        bodies.map { body ->
            val angle = body.phase + t / body.periodSeconds * TAU
            val x = cos(angle) * body.radius
            val y = sin(angle) * body.radius * tilt
            val depth = sin(angle) // -1 back, +1 front
            BodyState(
                body = body,
                position = center + Vec2(x, y),
                depth = depth,
                scale = 0.78 + 0.30 * (depth * 0.5 + 0.5),
            )
        }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (body in bodies) {
            val pts =
                (0..72).map { i ->
                    val a = i / 72.0 * TAU
                    center + Vec2(cos(a) * body.radius, sin(a) * body.radius * tilt)
                }
            b.polyline(pts, Paint(Rgba(1.0, 1.0, 1.0, 0.16), 1.1, false), closed = true)
        }
        val states = statesAt(t).sortedBy { it.depth }

        // Back bodies first, then sun, then front bodies.
        fun drawBody(s: BodyState) {
            if (s.body.ring) {
                b.add(
                    DrawCommand.Ellipse(
                        s.position,
                        s.body.size * 1.9 * s.scale,
                        s.body.size * 0.55 * s.scale,
                        -0.32,
                        Paint(s.body.color.scaleAlpha(0.65), strokeWidth = 2.4, filled = false),
                    ),
                )
            }
            b.circle(s.position, s.body.size * s.scale, Paint(s.body.color))
            b.circle(
                s.position + Vec2(-s.body.size * 0.3, -s.body.size * 0.3) * s.scale,
                s.body.size * 0.30 * s.scale,
                Paint(Rgba.WHITE.scaleAlpha(0.5)),
            )
        }
        states.filter { it.depth < 0.0 }.forEach(::drawBody)
        b.circle(center, sunRadius * 1.9, Paint(sunColor.scaleAlpha(0.18)))
        b.circle(center, sunRadius, Paint(sunColor))
        states.filter { it.depth >= 0.0 }.forEach(::drawBody)
        return b.build(t, "orbits")
    }
}

/** Spirograph (hypotrochoid) draw-on with rotating gear ghost. */
class SpirographEngine(
    private val center: Vec2,
    private val outerR: Double,
    private val innerR: Double,
    private val penOffset: Double,
    private val color: Rgba = Rgba.fromHex("#F72585"),
) {
    fun pointAt(theta: Double): Vec2 {
        val r = outerR - innerR
        val ratio = r / innerR
        return center +
            Vec2(
                r * cos(theta) + penOffset * cos(ratio * theta),
                r * sin(theta) - penOffset * sin(ratio * theta),
            )
    }

    /** Theta needed to close the curve (lcm-ish bound, capped). */
    fun closingTheta(): Double {
        fun gcd(
            a: Int,
            b: Int,
        ): Int = if (b == 0) a else gcd(b, a % b)
        val ro = outerR.toInt().coerceAtLeast(1)
        val ri = innerR.toInt().coerceAtLeast(1)
        val turns = ri / gcd(ro, ri)
        return min(TAU * turns, TAU * 24.0)
    }

    fun frameAt(
        phase: Double,
        t: Double,
    ): MotionFrame {
        val total = closingTheta()
        val drawn = total * clamp01(phase)
        val samples = max(8, (drawn / TAU * 160).toInt())
        val pts = (0..samples).map { pointAt(drawn * it / samples) }
        val b = FrameBuilder()
        b.polyline(pts, Paint(color, 2.2, false))
        if (phase < 1.0 && pts.isNotEmpty()) {
            b.circle(pts.last(), 4.2, Paint(Rgba.WHITE))
            val gearCenter = center + Vec2.fromPolar(drawn, outerR - innerR)
            b.circle(gearCenter, innerR, Paint(Rgba(1.0, 1.0, 1.0, 0.22), 1.2, false))
            b.line(gearCenter, pts.last(), Paint(Rgba(1.0, 1.0, 1.0, 0.35), 1.2, false))
        }
        return b.build(t, "spirograph")
    }
}

/**
 * Idea 23: particles converge into a word/logo silhouette, hold, disperse.
 * Targets come from a built-in 5x7 bitmap font (deterministic, no rasterizer
 * needed); backends may supply sampled alpha-mask points instead.
 */
object BitmapFont5x7 {
    // Each glyph: 7 rows, 5 bits per row (MSB = leftmost pixel).
    private val GLYPHS: Map<Char, IntArray> =
        mapOf(
            'A' to intArrayOf(0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11),
            'B' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E),
            'C' to intArrayOf(0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E),
            'D' to intArrayOf(0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C),
            'E' to intArrayOf(0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F),
            'F' to intArrayOf(0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10),
            'G' to intArrayOf(0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F),
            'H' to intArrayOf(0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11),
            'I' to intArrayOf(0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E),
            'J' to intArrayOf(0x07, 0x02, 0x02, 0x02, 0x02, 0x12, 0x0C),
            'K' to intArrayOf(0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11),
            'L' to intArrayOf(0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F),
            'M' to intArrayOf(0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11),
            'N' to intArrayOf(0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11),
            'O' to intArrayOf(0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
            'P' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10),
            'Q' to intArrayOf(0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D),
            'R' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11),
            'S' to intArrayOf(0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E),
            'T' to intArrayOf(0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04),
            'U' to intArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
            'V' to intArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04),
            'W' to intArrayOf(0x11, 0x11, 0x11, 0x15, 0x15, 0x1B, 0x11),
            'X' to intArrayOf(0x11, 0x0A, 0x04, 0x04, 0x04, 0x0A, 0x11),
            'Y' to intArrayOf(0x11, 0x0A, 0x04, 0x04, 0x04, 0x04, 0x04),
            'Z' to intArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F),
            '0' to intArrayOf(0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E),
            '1' to intArrayOf(0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E),
            '2' to intArrayOf(0x0E, 0x11, 0x01, 0x06, 0x08, 0x10, 0x1F),
            '3' to intArrayOf(0x0E, 0x11, 0x01, 0x06, 0x01, 0x11, 0x0E),
            '4' to intArrayOf(0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02),
            '5' to intArrayOf(0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E),
            '6' to intArrayOf(0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E),
            '7' to intArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08),
            '8' to intArrayOf(0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E),
            '9' to intArrayOf(0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C),
            '!' to intArrayOf(0x04, 0x04, 0x04, 0x04, 0x04, 0x00, 0x04),
            '?' to intArrayOf(0x0E, 0x11, 0x01, 0x06, 0x04, 0x00, 0x04),
            '.' to intArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x04),
            '-' to intArrayOf(0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00),
            '+' to intArrayOf(0x00, 0x04, 0x04, 0x1F, 0x04, 0x04, 0x00),
            '♥' to intArrayOf(0x0A, 0x1F, 0x1F, 0x1F, 0x0E, 0x04, 0x00),
            '★' to intArrayOf(0x04, 0x04, 0x1F, 0x0E, 0x0A, 0x11, 0x00),
        )

    fun supports(ch: Char): Boolean = ch == ' ' || GLYPHS.containsKey(ch.uppercaseChar())

    /** Lit pixel centers for [text] laid out in [box], row-major. */
    fun samplePoints(
        text: String,
        box: Rect2,
    ): List<Vec2> {
        val upper = text.uppercase()
        val cols = max(1, upper.length * 6 - 1)
        val cell = min(box.width / cols, box.height / 7.0)
        val textW = cols * cell
        val textH = 7.0 * cell
        val ox = box.left + (box.width - textW) / 2.0
        val oy = box.top + (box.height - textH) / 2.0
        val out = ArrayList<Vec2>()
        upper.forEachIndexed { ci, ch ->
            val glyph = GLYPHS[ch] ?: return@forEachIndexed
            for (row in 0 until 7) {
                for (col in 0 until 5) {
                    if ((glyph[row] shr (4 - col)) and 1 == 1) {
                        out.add(
                            Vec2(
                                ox + (ci * 6 + col + 0.5) * cell,
                                oy + (row + 0.5) * cell,
                            ),
                        )
                    }
                }
            }
        }
        return out
    }

    fun cellSize(
        text: String,
        box: Rect2,
    ): Double {
        val cols = max(1, text.length * 6 - 1)
        return min(box.width / cols, box.height / 7.0)
    }
}

class ParticleTextEngine(
    private val text: String,
    private val box: Rect2,
    private val seed: Long = 77L,
    private val color: Rgba = Rgba.fromHex("#4CC9F0"),
    private val assembleSeconds: Double = 1.5,
    private val holdSeconds: Double = 1.2,
    private val disperseSeconds: Double = 1.1,
    private val extraScatter: Int = 0,
) {
    private data class Agent(
        val target: Vec2,
        val start: Vec2,
        val end: Vec2,
        val delay: Double,
        val size: Double,
        val swirl: Double,
        val color: Rgba,
    )

    private val agents: List<Agent> =
        run {
            val targets = BitmapFont5x7.samplePoints(text, box)
            val rng = Rng(seed)
            val palette = listOf(color, color.lighten(0.25), Rgba.WHITE)
            targets.map { target ->
                val angle = rng.nextDouble() * TAU
                val dist = max(box.width, box.height) * (0.55 + rng.nextDouble() * 0.7)
                val start = box.center + Vec2.fromPolar(angle, dist)
                val endAngle = rng.nextDouble() * TAU
                Agent(
                    target = target,
                    start = start,
                    end = target + Vec2.fromPolar(endAngle, dist * 0.8) + Vec2(0.0, -40.0),
                    delay = rng.nextDouble() * 0.35,
                    size = 2.2 + rng.nextDouble() * 2.6,
                    swirl = (rng.nextDouble() - 0.5) * 2.4,
                    color = palette[rng.rangeInt(0, palette.size)],
                )
            }
        }
    val particleCount: Int get() = agents.size
    val totalDuration: Double get() = assembleSeconds + holdSeconds + disperseSeconds

    fun particlesAt(t: Double): List<ParticleState> =
        agents.map { a ->
            val assemble =
                Easing.OUT_CUBIC.apply(
                    windowProgress(t, a.delay, assembleSeconds),
                )
            val disperseStart = a.delay + assembleSeconds + holdSeconds
            val disperse =
                Easing.IN_CUBIC.apply(
                    windowProgress(t, disperseStart, disperseSeconds),
                )
            var pos = a.start.lerpTo(a.target, assemble)
            // Spiral approach: rotate the remaining offset while assembling.
            if (assemble in 0.001..0.999) {
                val offset = pos - a.target
                pos = a.target + offset.rotate(a.swirl * (1.0 - assemble))
            }
            if (disperse > 0.0) {
                pos = pos.lerpTo(a.end, disperse)
            }
            // Idle shimmer while formed.
            val formed = assemble >= 1.0 && disperse <= 0.0
            if (formed) {
                pos +=
                    Vec2(
                        sin(t * 2.1 + a.target.x * 0.05) * 0.7,
                        cos(t * 1.7 + a.target.y * 0.05) * 0.7,
                    )
            }
            ParticleState(
                position = pos,
                velocity = Vec2.ZERO,
                rotation = 0.0,
                scale = 1.0,
                alpha = envelope(t / totalDuration, 0.05, 0.18),
                color = a.color,
                shape = ParticleShape.CIRCLE,
                size = a.size * 2.0,
            )
        }

    /** Fraction of particles within [epsilon] of their target at time t. */
    fun formedFractionAt(
        t: Double,
        epsilon: Double = 3.0,
    ): Double {
        if (agents.isEmpty()) return 0.0
        val ps = particlesAt(t)
        val near = ps.indices.count { ps[it].position.distanceTo(agents[it].target) <= epsilon }
        return near.toDouble() / agents.size
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (p in particlesAt(t)) drawParticle(b, p)
        return b.build(t, "particle-text")
    }
}

/**
 * Idea 24a: boids flocking by deterministic re-simulation. seek(t) replays
 * fixed steps from the seeded initial state; results are cached per step
 * index inside the engine instance (cache never changes results).
 */
class BoidsEngine(
    private val box: Rect2,
    private val count: Int = 70,
    private val seed: Long = 13L,
    private val color: Rgba = Rgba.fromHex("#4CC9F0"),
    private val maxSpeed: Double = 130.0,
    private val perception: Double = 46.0,
) {
    init {
        require(count in 1..400) { "count 1..400" }
    }

    private val dt = 1.0 / 60.0
    private var cachedStep = -1
    private var cachedPos: List<Vec2> = emptyList()
    private var cachedVel: List<Vec2> = emptyList()

    private fun initial(): Pair<List<Vec2>, List<Vec2>> {
        val rng = Rng(seed)
        val pos = List(count) { rng.pointInRect(box.inset(20.0, 20.0)) }
        val vel =
            List(count) {
                Vec2.fromPolar(rng.nextDouble() * TAU, maxSpeed * (0.5 + rng.nextDouble() * 0.5))
            }
        return pos to vel
    }

    fun stateAt(t: Double): Pair<List<Vec2>, List<Vec2>> {
        val targetStep = max(0, floor(max(0.0, t) / dt).toInt())
        var pos: List<Vec2>
        var vel: List<Vec2>
        var step: Int
        if (cachedStep in 0..targetStep) {
            pos = cachedPos
            vel = cachedVel
            step = cachedStep
        } else {
            val init = initial()
            pos = init.first
            vel = init.second
            step = 0
        }
        while (step < targetStep) {
            val next = stepOnce(pos, vel, step * dt)
            pos = next.first
            vel = next.second
            step++
        }
        cachedStep = targetStep
        cachedPos = pos
        cachedVel = vel
        return pos to vel
    }

    private fun stepOnce(
        pos: List<Vec2>,
        vel: List<Vec2>,
        time: Double,
    ): Pair<List<Vec2>, List<Vec2>> {
        // Attractor wanders on a Lissajous path: flock follows a moving goal.
        val attractor =
            box.center +
                Vec2(
                    sin(time * 0.37) * box.width * 0.30,
                    sin(time * 0.53 + 1.3) * box.height * 0.30,
                )
        val newVel = ArrayList<Vec2>(count)
        val newPos = ArrayList<Vec2>(count)
        for (i in 0 until count) {
            var cohesion = Vec2.ZERO
            var alignment = Vec2.ZERO
            var separation = Vec2.ZERO
            var neighbors = 0
            for (j in 0 until count) {
                if (i == j) continue
                val d = pos[i].distanceTo(pos[j])
                if (d < perception) {
                    cohesion += pos[j]
                    alignment += vel[j]
                    if (d < perception * 0.42 && d > 1e-6) {
                        separation += (pos[i] - pos[j]) / (d * d) * 900.0
                    }
                    neighbors++
                }
            }
            var acc = Vec2.ZERO
            if (neighbors > 0) {
                cohesion = (cohesion / neighbors.toDouble() - pos[i]) * 0.55
                alignment = (alignment / neighbors.toDouble() - vel[i]) * 0.85
                acc += cohesion + alignment + separation * 2.4
            }
            acc += (attractor - pos[i]).normalized() * 68.0
            // Soft walls.
            val margin = 34.0
            if (pos[i].x < box.left + margin) acc += Vec2(260.0, 0.0)
            if (pos[i].x > box.right - margin) acc += Vec2(-260.0, 0.0)
            if (pos[i].y < box.top + margin) acc += Vec2(0.0, 260.0)
            if (pos[i].y > box.bottom - margin) acc += Vec2(0.0, -260.0)
            var v = vel[i] + acc * dt
            val speed = v.length()
            val minSpeed = maxSpeed * 0.45
            v =
                when {
                    speed > maxSpeed -> v * (maxSpeed / speed)
                    speed < minSpeed && speed > 1e-9 -> v * (minSpeed / speed)
                    else -> v
                }
            newVel.add(v)
            newPos.add(pos[i] + v * dt)
        }
        return newPos to newVel
    }

    fun frameAt(t: Double): MotionFrame {
        val (pos, vel) = stateAt(t)
        val b = FrameBuilder()
        for (i in pos.indices) {
            val dir = vel[i].normalized()
            val tip = pos[i] + dir * 8.0
            val left = pos[i] - dir * 5.0 + dir.perpendicular() * 3.6
            val right = pos[i] - dir * 5.0 - dir.perpendicular() * 3.6
            // Wing flap from speed phase.
            val flap = sin(t * 14.0 + i * 1.7) * 1.8
            b.polygon(
                listOf(tip, left + Vec2(0.0, flap), pos[i] - dir * 2.0, right + Vec2(0.0, flap)),
                Paint(color.scaleAlpha(0.92)),
            )
        }
        return b.build(t, "boids")
    }
}

/**
 * Idea 24b: elastic spring mesh reacting to a traveling pulse. Nodes are
 * analytic: rest grid + pulse displacement + damped ripple, no integration.
 */
class SpringMeshEngine(
    private val box: Rect2,
    private val cols: Int = 14,
    private val rows: Int = 20,
    private val color: Rgba = Rgba.fromHex("#4361EE"),
    private val pulsePeriod: Double = 2.8,
    private val seed: Long = 3L,
) {
    init {
        require(cols in 2..40 && rows in 2..60) { "mesh size" }
    }

    fun nodeAt(
        col: Int,
        row: Int,
        t: Double,
    ): Vec2 {
        val rest =
            Vec2(
                box.left + box.width * col / (cols - 1),
                box.top + box.height * row / (rows - 1),
            )
        val pulsePhase = wrap01(t / pulsePeriod)
        val pulseCenter =
            box.center +
                Vec2(
                    sin(t * 0.6) * box.width * 0.22,
                    cos(t * 0.43) * box.height * 0.22,
                )
        val dist = rest.distanceTo(pulseCenter)
        val wavefront = pulsePhase * max(box.width, box.height) * 0.85
        val ring = exp(-((dist - wavefront) * (dist - wavefront)) / 900.0)
        val dir = (rest - pulseCenter).normalized()
        val ripple = sin(dist * 0.09 - t * 5.2) * 2.4 * exp(-dist / 260.0)
        val idle =
            Vec2(
                wiggle(seed + col * 131L + row, t, 0.35) * 1.6,
                wiggle(seed + row * 197L + col, t, 0.35) * 1.6,
            )
        return rest + dir * (ring * 17.0 + ripple) + idle
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        val nodes = Array(rows) { r -> Array(cols) { c -> nodeAt(c, r, t) } }
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (c + 1 < cols) {
                    b.line(nodes[r][c], nodes[r][c + 1], Paint(color.scaleAlpha(0.38), 1.1, false))
                }
                if (r + 1 < rows) {
                    b.line(nodes[r][c], nodes[r + 1][c], Paint(color.scaleAlpha(0.38), 1.1, false))
                }
                b.circle(nodes[r][c], 1.9, Paint(color.scaleAlpha(0.85)))
            }
        }
        return b.build(t, "spring-mesh")
    }
}

/** Fireworks: burst shells with gravity trails, seeded launch schedule. */
class FireworksEngine(
    private val box: Rect2,
    private val seed: Long = 55L,
    private val bursts: Int = 7,
    private val sparksPerBurst: Int = 64,
) {
    private data class Burst(
        val launchAt: Double,
        val originX: Double,
        val apexY: Double,
        val color: Rgba,
        val seed: Long,
    )

    private val schedule: List<Burst> =
        run {
            val rng = Rng(seed)
            val palette = ChartStyle().palette
            List(bursts) { i ->
                Burst(
                    launchAt = i * 0.85 + rng.nextDouble() * 0.4,
                    originX = box.left + box.width * (0.15 + rng.nextDouble() * 0.7),
                    apexY = box.top + box.height * (0.16 + rng.nextDouble() * 0.34),
                    color = palette[rng.rangeInt(0, palette.size)],
                    seed = seed + i * 101L,
                )
            }
        }
    val totalDuration: Double get() = (schedule.maxOfOrNull { it.launchAt } ?: 0.0) + 2.4

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (burst in schedule) {
            val local = t - burst.launchAt
            val riseTime = 0.75
            if (local < 0.0) continue
            if (local < riseTime) {
                // Rocket rising with spark trail.
                val f = Easing.OUT_QUAD.apply(local / riseTime)
                val y = lerp(box.bottom, burst.apexY, f)
                val x = burst.originX + sin(local * 22.0) * 2.0
                b.circle(Vec2(x, y), 3.2, Paint(Rgba.WHITE))
                for (i in 1..8) {
                    val tf = clamp01(local / riseTime - i * 0.018)
                    val ty = lerp(box.bottom, burst.apexY, Easing.OUT_QUAD.apply(tf))
                    b.circle(
                        Vec2(x + hashSigned(burst.seed, i.toLong()) * 3.0, ty + i * 2.0),
                        2.0 - i * 0.16,
                        Paint(burst.color.scaleAlpha(0.55 - i * 0.055)),
                    )
                }
                continue
            }
            val age = local - riseTime
            if (age > 2.2) continue
            val rng = Rng(burst.seed)
            val center = Vec2(burst.originX, burst.apexY)
            repeat(sparksPerBurst) { i ->
                val angle =
                    (i.toDouble() / sparksPerBurst) * TAU +
                        (rng.nextDouble() - 0.5) * 0.14
                val speed = 88.0 + rng.nextDouble() * 130.0
                val drag = 0.85
                val decay = exp(-drag * age)
                val dist = speed * (1.0 - decay) / drag
                val gravityDrop = 150.0 * age * age * 0.5
                val pos = center + Vec2.fromPolar(angle, dist) + Vec2(0.0, gravityDrop)
                val twinkle = 0.65 + 0.35 * sin(age * 18.0 + i * 2.3)
                val alpha = clamp01(1.0 - age / 2.2) * twinkle
                // Trail: previous position a step earlier.
                val prevAge = max(0.0, age - 0.045)
                val prevDecay = exp(-drag * prevAge)
                val prevDist = speed * (1.0 - prevDecay) / drag
                val prev =
                    center + Vec2.fromPolar(angle, prevDist) +
                        Vec2(0.0, 150.0 * prevAge * prevAge * 0.5)
                b.line(prev, pos, Paint(burst.color.scaleAlpha(alpha), 2.0, false))
                b.circle(pos, 1.9, Paint(Rgba.WHITE.scaleAlpha(alpha * 0.9)))
            }
        }
        return b.build(t, "fireworks")
    }
}

/** Bubble rise with wobble and pop ring at the surface (ambient loop). */
class BubblesEngine(
    private val box: Rect2,
    private val count: Int = 42,
    private val seed: Long = 17L,
    private val color: Rgba = Rgba.fromHex("#9AD1F5"),
) {
    private data class Bubble(
        val x0: Double,
        val phase: Double,
        val radius: Double,
        val speed: Double,
        val wobblePhase: Double,
    )

    private val bubbles: List<Bubble> =
        run {
            val rng = Rng(seed)
            List(count) {
                Bubble(
                    x0 = rng.nextDouble(),
                    phase = rng.nextDouble(),
                    radius = 3.0 + rng.nextDouble() * 13.0,
                    speed = 0.5 + rng.nextDouble() * 0.9,
                    wobblePhase = rng.nextDouble() * TAU,
                )
            }
        }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (bubble in bubbles) {
            val cycle = wrap01(bubble.phase + t * 0.055 * bubble.speed)
            val y = box.bottom - cycle * box.height
            val x =
                box.left + bubble.x0 * box.width +
                    sin(bubble.wobblePhase + t * (1.1 + bubble.speed)) * 7.0
            val grow = 0.75 + cycle * 0.45
            val r = bubble.radius * grow
            val alpha = envelope(cycle, 0.06, 0.10) * 0.75
            b.circle(
                Vec2(x, y),
                r,
                Paint(color.scaleAlpha(alpha * 0.35), strokeWidth = 1.6, filled = false),
            )
            b.circle(
                Vec2(x - r * 0.34, y - r * 0.36),
                r * 0.20,
                Paint(Rgba.WHITE.scaleAlpha(alpha)),
            )
        }
        return b.build(t, "bubbles")
    }
}

/** Gravity well: particles orbit a center with trails (analytic spirals). */
class GravityWellEngine(
    private val center: Vec2,
    private val count: Int = 90,
    private val seed: Long = 29L,
    private val color: Rgba = Rgba.fromHex("#B388FF"),
) {
    private data class Orbiter(
        val radius: Double,
        val angularSpeed: Double,
        val phase: Double,
        val size: Double,
        val eccentricity: Double,
    )

    private val orbiters: List<Orbiter> =
        run {
            val rng = Rng(seed)
            List(count) {
                val radius = 26.0 + rng.nextDouble().pow(1.4) * 150.0
                Orbiter(
                    radius = radius,
                    // Kepler-ish: inner orbits faster.
                    angularSpeed = 26.0 / radius.pow(0.72),
                    phase = rng.nextDouble() * TAU,
                    size = 1.4 + rng.nextDouble() * 2.8,
                    eccentricity = rng.nextDouble() * 0.22,
                )
            }
        }

    fun positionOf(
        index: Int,
        t: Double,
    ): Vec2 {
        val o = orbiters[index]
        val angle = o.phase + t * o.angularSpeed
        val r = o.radius * (1.0 + o.eccentricity * sin(angle + o.phase))
        return center + Vec2(cos(angle) * r, sin(angle) * r * 0.82)
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        b.circle(center, 30.0, Paint(color.scaleAlpha(0.16)))
        b.circle(center, 13.0, Paint(color.scaleAlpha(0.85)))
        b.circle(center, 6.0, Paint(Rgba.WHITE))
        orbiters.indices.forEach { i ->
            val pos = positionOf(i, t)
            val prev = positionOf(i, t - 0.09)
            val prev2 = positionOf(i, t - 0.18)
            b.line(prev2, prev, Paint(color.scaleAlpha(0.16), 1.4, false))
            b.line(prev, pos, Paint(color.scaleAlpha(0.42), 1.8, false))
            b.circle(pos, orbiters[i].size, Paint(color.scaleAlpha(0.95)))
        }
        return b.build(t, "gravity-well")
    }
}
