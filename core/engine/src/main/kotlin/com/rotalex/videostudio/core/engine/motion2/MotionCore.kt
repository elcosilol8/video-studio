package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared deterministic foundation for the motion2 engines (ideas 11-42).
 *
 * Every engine in this package is a pure function of an explicit time
 * parameter (`seek(t)`): no wall clock, no unseeded randomness, no I/O.
 * Engines emit renderer-agnostic [DrawCommand]s in a normalized coordinate
 * space (origin top-left, x right, y down, units chosen by the caller,
 * typically dp in a 270x480 card) so Compose/Skia/HTML backends can replay
 * the same frame. Audio engines emit PCM sample arrays instead.
 */

const val TAU: Double = 2.0 * PI

fun clamp01(v: Double): Double =
    when {
        v.isNaN() -> 0.0
        v < 0.0 -> 0.0
        v > 1.0 -> 1.0
        else -> v
    }

fun clamp(
    v: Double,
    lo: Double,
    hi: Double,
): Double {
    require(lo <= hi) { "clamp lo > hi" }
    return when {
        v.isNaN() -> lo
        v < lo -> lo
        v > hi -> hi
        else -> v
    }
}

fun lerp(
    a: Double,
    b: Double,
    t: Double,
): Double = a + (b - a) * t

fun inverseLerp(
    a: Double,
    b: Double,
    v: Double,
): Double = if (abs(b - a) < 1e-12) 0.0 else (v - a) / (b - a)

fun remap(
    v: Double,
    inLo: Double,
    inHi: Double,
    outLo: Double,
    outHi: Double,
): Double = lerp(outLo, outHi, inverseLerp(inLo, inHi, v))

fun smoothstep(
    edge0: Double,
    edge1: Double,
    v: Double,
): Double {
    val t = clamp01(inverseLerp(edge0, edge1, v))
    return t * t * (3.0 - 2.0 * t)
}

fun smootherstep(
    edge0: Double,
    edge1: Double,
    v: Double,
): Double {
    val t = clamp01(inverseLerp(edge0, edge1, v))
    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0)
}

/** Local progress of [t] inside window [start, start+duration], clamped. */
fun windowProgress(
    t: Double,
    start: Double,
    duration: Double,
): Double {
    require(duration > 0.0) { "duration must be positive" }
    return clamp01((t - start) / duration)
}

/** Envelope: attack then sustain then release, all as fractions of duration. */
fun envelope(
    t: Double,
    attack: Double,
    release: Double,
): Double {
    val a = clamp01(attack)
    val r = clamp01(release)
    val x = clamp01(t)
    val up = if (a <= 0.0) 1.0 else clamp01(x / a)
    val down = if (r <= 0.0) 1.0 else clamp01((1.0 - x) / r)
    return min(up, down)
}

fun wrap01(v: Double): Double {
    val f = v - floor(v)
    return if (f >= 1.0) 0.0 else f
}

fun pingPong(v: Double): Double {
    val m = ((v % 2.0) + 2.0) % 2.0
    return if (m <= 1.0) m else 2.0 - m
}

/** Quantizes continuous time to a stepped frame rate (idea 8 style rhythm). */
fun quantizeTime(
    t: Double,
    fps: Double,
): Double {
    require(fps > 0.0) { "fps must be positive" }
    return floor(t * fps) / fps
}

fun quantizePhase(
    phase: Double,
    steps: Int,
): Double {
    require(steps >= 1) { "steps >= 1" }
    if (phase >= 1.0) return 1.0
    return floor(clamp01(phase) * steps) / steps
}

data class Vec2(
    val x: Double,
    val y: Double,
) {
    operator fun plus(o: Vec2): Vec2 = Vec2(x + o.x, y + o.y)

    operator fun minus(o: Vec2): Vec2 = Vec2(x - o.x, y - o.y)

    operator fun times(s: Double): Vec2 = Vec2(x * s, y * s)

    operator fun div(s: Double): Vec2 = Vec2(x / s, y / s)

    operator fun unaryMinus(): Vec2 = Vec2(-x, -y)

    fun dot(o: Vec2): Double = x * o.x + y * o.y

    fun cross(o: Vec2): Double = x * o.y - y * o.x

    fun length(): Double = hypot(x, y)

    fun lengthSquared(): Double = x * x + y * y

    fun distanceTo(o: Vec2): Double = hypot(x - o.x, y - o.y)

    fun normalized(): Vec2 {
        val l = length()
        return if (l < 1e-12) ZERO else Vec2(x / l, y / l)
    }

    fun perpendicular(): Vec2 = Vec2(-y, x)

    fun rotate(radians: Double): Vec2 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    fun rotateAround(
        center: Vec2,
        radians: Double,
    ): Vec2 = center + (this - center).rotate(radians)

    fun angle(): Double = atan2(y, x)

    fun lerpTo(
        o: Vec2,
        t: Double,
    ): Vec2 = Vec2(lerp(x, o.x, t), lerp(y, o.y, t))

    fun clampLength(maxLen: Double): Vec2 {
        val l = length()
        return if (l <= maxLen || l < 1e-12) this else this * (maxLen / l)
    }

    companion object {
        val ZERO = Vec2(0.0, 0.0)
        val RIGHT = Vec2(1.0, 0.0)
        val DOWN = Vec2(0.0, 1.0)

        fun fromPolar(
            angle: Double,
            radius: Double,
        ): Vec2 = Vec2(cos(angle) * radius, sin(angle) * radius)
    }
}

data class Rect2(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
) {
    val right: Double get() = left + width
    val bottom: Double get() = top + height
    val center: Vec2 get() = Vec2(left + width / 2.0, top + height / 2.0)

    fun contains(p: Vec2): Boolean = p.x >= left && p.x <= right && p.y >= top && p.y <= bottom

    fun inset(
        dx: Double,
        dy: Double,
    ): Rect2 = Rect2(left + dx, top + dy, max(0.0, width - 2 * dx), max(0.0, height - 2 * dy))

    fun lerpTo(
        o: Rect2,
        t: Double,
    ): Rect2 =
        Rect2(
            lerp(left, o.left, t),
            lerp(top, o.top, t),
            lerp(width, o.width, t),
            lerp(height, o.height, t),
        )

    fun corners(): List<Vec2> =
        listOf(
            Vec2(left, top),
            Vec2(right, top),
            Vec2(right, bottom),
            Vec2(left, bottom),
        )

    fun intersection(o: Rect2): Rect2? {
        val l = max(left, o.left)
        val t = max(top, o.top)
        val r = min(right, o.right)
        val b = min(bottom, o.bottom)
        return if (r <= l || b <= t) null else Rect2(l, t, r - l, b - t)
    }

    fun union(o: Rect2): Rect2 {
        val l = min(left, o.left)
        val t = min(top, o.top)
        return Rect2(l, t, max(right, o.right) - l, max(bottom, o.bottom) - t)
    }
}

/** sRGB color with components in 0..1. */
data class Rgba(
    val r: Double,
    val g: Double,
    val b: Double,
    val a: Double = 1.0,
) {
    fun withAlpha(alpha: Double): Rgba = copy(a = clamp01(alpha))

    fun scaleAlpha(f: Double): Rgba = copy(a = clamp01(a * f))

    fun lerpTo(
        o: Rgba,
        t: Double,
    ): Rgba =
        Rgba(
            lerp(r, o.r, t),
            lerp(g, o.g, t),
            lerp(b, o.b, t),
            lerp(a, o.a, t),
        )

    /** Relative luminance (WCAG, linearized sRGB). */
    fun luminance(): Double {
        fun lin(c: Double): Double = if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    }

    fun contrastRatio(o: Rgba): Double {
        val l1 = max(luminance(), o.luminance())
        val l2 = min(luminance(), o.luminance())
        return (l1 + 0.05) / (l2 + 0.05)
    }

    fun toArgbInt(): Int {
        fun ch(c: Double): Int = (clamp01(c) * 255.0).roundToInt()
        return (ch(a) shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    fun mix(
        o: Rgba,
        t: Double,
    ): Rgba = lerpTo(o, clamp01(t))

    fun darken(f: Double): Rgba {
        val k = clamp01(1.0 - f)
        return Rgba(r * k, g * k, b * k, a)
    }

    fun lighten(f: Double): Rgba {
        val k = clamp01(f)
        return Rgba(lerp(r, 1.0, k), lerp(g, 1.0, k), lerp(b, 1.0, k), a)
    }

    companion object {
        val BLACK = Rgba(0.0, 0.0, 0.0)
        val WHITE = Rgba(1.0, 1.0, 1.0)
        val TRANSPARENT = Rgba(0.0, 0.0, 0.0, 0.0)

        fun fromArgb(argb: Long): Rgba =
            Rgba(
                ((argb shr 16) and 0xFF) / 255.0,
                ((argb shr 8) and 0xFF) / 255.0,
                (argb and 0xFF) / 255.0,
                ((argb shr 24) and 0xFF) / 255.0,
            )

        fun fromHex(hex: String): Rgba {
            val s = hex.trim().removePrefix("#")
            require(s.length == 6 || s.length == 8) { "hex color must be RRGGBB or AARRGGBB" }
            val v = s.toLong(16)
            return if (s.length == 6) fromArgb(v or 0xFF000000L) else fromArgb(v)
        }

        fun fromHsv(
            h: Double,
            s: Double,
            v: Double,
            a: Double = 1.0,
        ): Rgba {
            val hue = wrap01(h) * 6.0
            val i = floor(hue).toInt() % 6
            val f = hue - floor(hue)
            val p = v * (1.0 - s)
            val q = v * (1.0 - f * s)
            val t = v * (1.0 - (1.0 - f) * s)
            return when (i) {
                0 -> Rgba(v, t, p, a)
                1 -> Rgba(q, v, p, a)
                2 -> Rgba(p, v, t, a)
                3 -> Rgba(p, q, v, a)
                4 -> Rgba(t, p, v, a)
                else -> Rgba(v, p, q, a)
            }
        }
    }
}

fun Rgba.toHsv(): Triple<Double, Double, Double> {
    val mx = max(r, max(g, b))
    val mn = min(r, min(g, b))
    val d = mx - mn
    val h =
        when {
            d < 1e-12 -> 0.0
            mx == r -> wrap01(((g - b) / d) / 6.0)
            mx == g -> ((b - r) / d + 2.0) / 6.0
            else -> ((r - g) / d + 4.0) / 6.0
        }
    val s = if (mx < 1e-12) 0.0 else d / mx
    return Triple(h, s, mx)
}

/** Interpolates hue along the shortest arc (theme morphs, idea 28). */
fun lerpHsv(
    a: Rgba,
    b: Rgba,
    t: Double,
): Rgba {
    val (h1, s1, v1) = a.toHsv()
    val (h2, s2, v2) = b.toHsv()
    var dh = h2 - h1
    if (dh > 0.5) dh -= 1.0
    if (dh < -0.5) dh += 1.0
    return Rgba.fromHsv(h1 + dh * t, lerp(s1, s2, t), lerp(v1, v2, t), lerp(a.a, b.a, t))
}

data class Paint(
    val color: Rgba,
    val strokeWidth: Double = 1.0,
    val filled: Boolean = true,
    val dashOn: Double = 0.0,
    val dashOff: Double = 0.0,
    val dashPhase: Double = 0.0,
    val roundCap: Boolean = true,
) {
    fun alpha(f: Double): Paint = copy(color = color.scaleAlpha(f))

    fun stroke(width: Double): Paint = copy(strokeWidth = width, filled = false)
}

/** Renderer-agnostic drawing primitive emitted by every visual engine. */
sealed interface DrawCommand {
    val paint: Paint

    data class Line(
        val from: Vec2,
        val to: Vec2,
        override val paint: Paint,
    ) : DrawCommand

    data class Polyline(
        val points: List<Vec2>,
        val closed: Boolean,
        override val paint: Paint,
    ) : DrawCommand

    data class Polygon(
        val points: List<Vec2>,
        override val paint: Paint,
    ) : DrawCommand

    data class Circle(
        val center: Vec2,
        val radius: Double,
        override val paint: Paint,
    ) : DrawCommand

    data class Ellipse(
        val center: Vec2,
        val radiusX: Double,
        val radiusY: Double,
        val rotation: Double,
        override val paint: Paint,
    ) : DrawCommand

    data class Arc(
        val center: Vec2,
        val radius: Double,
        val startAngle: Double,
        val sweepAngle: Double,
        override val paint: Paint,
    ) : DrawCommand

    data class RectCmd(
        val rect: Rect2,
        val cornerRadius: Double,
        override val paint: Paint,
    ) : DrawCommand

    data class Text(
        val text: String,
        val origin: Vec2,
        val fontSize: Double,
        val rotation: Double,
        val scaleX: Double,
        val scaleY: Double,
        val monospace: Boolean,
        val bold: Boolean,
        override val paint: Paint,
    ) : DrawCommand

    /** Clip subsequent commands to [polygon] until [Restore]. */
    data class Clip(
        val polygon: List<Vec2>,
    ) : DrawCommand {
        override val paint: Paint get() = Paint(Rgba.TRANSPARENT)
    }

    data object Restore : DrawCommand {
        override val paint: Paint get() = Paint(Rgba.TRANSPARENT)
    }
}

/** One seek(t) frame: an ordered command list plus engine metadata. */
data class MotionFrame(
    val timeSeconds: Double,
    val commands: List<DrawCommand>,
    val label: String = "",
) {
    fun bounds(): Rect2? {
        var acc: Rect2? = null

        fun grow(p: Vec2) {
            val r = Rect2(p.x, p.y, 0.0, 0.0)
            acc = acc?.union(r) ?: r
        }
        for (c in commands) {
            when (c) {
                is DrawCommand.Line -> {
                    grow(c.from)
                    grow(c.to)
                }
                is DrawCommand.Polyline -> c.points.forEach(::grow)
                is DrawCommand.Polygon -> c.points.forEach(::grow)
                is DrawCommand.Circle -> {
                    grow(c.center - Vec2(c.radius, c.radius))
                    grow(c.center + Vec2(c.radius, c.radius))
                }
                is DrawCommand.Ellipse -> {
                    grow(c.center - Vec2(c.radiusX, c.radiusY))
                    grow(c.center + Vec2(c.radiusX, c.radiusY))
                }
                is DrawCommand.Arc -> {
                    grow(c.center - Vec2(c.radius, c.radius))
                    grow(c.center + Vec2(c.radius, c.radius))
                }
                is DrawCommand.RectCmd -> {
                    grow(Vec2(c.rect.left, c.rect.top))
                    grow(Vec2(c.rect.right, c.rect.bottom))
                }
                is DrawCommand.Text -> grow(c.origin)
                is DrawCommand.Clip -> c.polygon.forEach(::grow)
                DrawCommand.Restore -> Unit
            }
        }
        return acc
    }

    /** Stable content hash: same seek(t) must always produce the same hash. */
    fun contentHash(): Long {
        var h = 1469598103934665603L

        fun mix(v: Long) {
            h = h xor v
            h *= 1099511628211L
        }

        fun mixD(d: Double) = mix((d * 1e6).roundToInt().toLong())
        mix(commands.size.toLong())
        for (c in commands) {
            mix(
                c.javaClass.name
                    .hashCode()
                    .toLong(),
            )
            when (c) {
                is DrawCommand.Line -> {
                    mixD(c.from.x)
                    mixD(c.from.y)
                    mixD(c.to.x)
                    mixD(c.to.y)
                }
                is DrawCommand.Polyline ->
                    c.points.forEach {
                        mixD(it.x)
                        mixD(it.y)
                    }
                is DrawCommand.Polygon ->
                    c.points.forEach {
                        mixD(it.x)
                        mixD(it.y)
                    }
                is DrawCommand.Circle -> {
                    mixD(c.center.x)
                    mixD(c.center.y)
                    mixD(c.radius)
                }
                is DrawCommand.Ellipse -> {
                    mixD(c.center.x)
                    mixD(c.radiusX)
                    mixD(c.radiusY)
                }
                is DrawCommand.Arc -> {
                    mixD(c.center.x)
                    mixD(c.radius)
                    mixD(c.sweepAngle)
                }
                is DrawCommand.RectCmd -> {
                    mixD(c.rect.left)
                    mixD(c.rect.top)
                    mixD(c.rect.width)
                }
                is DrawCommand.Text -> {
                    mix(c.text.hashCode().toLong())
                    mixD(c.origin.x)
                }
                is DrawCommand.Clip ->
                    c.polygon.forEach {
                        mixD(it.x)
                        mixD(it.y)
                    }
                DrawCommand.Restore -> mix(7L)
            }
            mix(
                c.paint.color
                    .toArgbInt()
                    .toLong(),
            )
        }
        return h
    }
}

class FrameBuilder {
    private val out = ArrayList<DrawCommand>()

    fun add(c: DrawCommand): FrameBuilder {
        out.add(c)
        return this
    }

    fun addAll(cs: Iterable<DrawCommand>): FrameBuilder {
        out.addAll(cs)
        return this
    }

    fun line(
        from: Vec2,
        to: Vec2,
        paint: Paint,
    ): FrameBuilder = add(DrawCommand.Line(from, to, paint))

    fun polyline(
        points: List<Vec2>,
        paint: Paint,
        closed: Boolean = false,
    ): FrameBuilder {
        if (points.size >= 2) add(DrawCommand.Polyline(points, closed, paint))
        return this
    }

    fun polygon(
        points: List<Vec2>,
        paint: Paint,
    ): FrameBuilder {
        if (points.size >= 3) add(DrawCommand.Polygon(points, paint))
        return this
    }

    fun circle(
        center: Vec2,
        radius: Double,
        paint: Paint,
    ): FrameBuilder {
        if (radius > 0.0) add(DrawCommand.Circle(center, radius, paint))
        return this
    }

    fun rect(
        rect: Rect2,
        paint: Paint,
        cornerRadius: Double = 0.0,
    ): FrameBuilder {
        if (rect.width > 0.0 && rect.height > 0.0) {
            add(DrawCommand.RectCmd(rect, cornerRadius, paint))
        }
        return this
    }

    fun text(
        text: String,
        origin: Vec2,
        fontSize: Double,
        paint: Paint,
        rotation: Double = 0.0,
        scaleX: Double = 1.0,
        scaleY: Double = 1.0,
        monospace: Boolean = false,
        bold: Boolean = false,
    ): FrameBuilder {
        if (text.isNotEmpty() && fontSize > 0.0) {
            add(
                DrawCommand.Text(
                    text,
                    origin,
                    fontSize,
                    rotation,
                    scaleX,
                    scaleY,
                    monospace,
                    bold,
                    paint,
                ),
            )
        }
        return this
    }

    fun clip(polygon: List<Vec2>): FrameBuilder = add(DrawCommand.Clip(polygon))

    fun restore(): FrameBuilder = add(DrawCommand.Restore)

    fun build(
        timeSeconds: Double,
        label: String = "",
    ): MotionFrame = MotionFrame(timeSeconds, out.toList(), label)

    val size: Int get() = out.size
}

/** Easing library: pure functions on clamped progress, endpoints exact. */
enum class Easing {
    LINEAR,
    IN_QUAD,
    OUT_QUAD,
    IN_OUT_QUAD,
    IN_CUBIC,
    OUT_CUBIC,
    IN_OUT_CUBIC,
    IN_QUART,
    OUT_QUART,
    IN_OUT_QUART,
    IN_QUINT,
    OUT_QUINT,
    IN_OUT_QUINT,
    IN_SINE,
    OUT_SINE,
    IN_OUT_SINE,
    IN_EXPO,
    OUT_EXPO,
    IN_OUT_EXPO,
    IN_CIRC,
    OUT_CIRC,
    IN_OUT_CIRC,
    IN_BACK,
    OUT_BACK,
    IN_OUT_BACK,
    IN_ELASTIC,
    OUT_ELASTIC,
    IN_OUT_ELASTIC,
    IN_BOUNCE,
    OUT_BOUNCE,
    IN_OUT_BOUNCE,
    OUT_OVERSHOOT_SOFT,
    SETTLE,
    ANTICIPATE,
    SNAP,
    ;

    fun apply(tRaw: Double): Double {
        val t = clamp01(tRaw)
        if (t == 0.0 || t == 1.0) {
            // Anticipate/settle style curves keep exact endpoints too.
            return t
        }
        return when (this) {
            LINEAR -> t
            IN_QUAD -> t * t
            OUT_QUAD -> 1.0 - (1.0 - t) * (1.0 - t)
            IN_OUT_QUAD -> if (t < 0.5) 2.0 * t * t else 1.0 - (-2.0 * t + 2.0).pow(2) / 2.0
            IN_CUBIC -> t * t * t
            OUT_CUBIC -> 1.0 - (1.0 - t).pow(3)
            IN_OUT_CUBIC -> if (t < 0.5) 4.0 * t * t * t else 1.0 - (-2.0 * t + 2.0).pow(3) / 2.0
            IN_QUART -> t.pow(4)
            OUT_QUART -> 1.0 - (1.0 - t).pow(4)
            IN_OUT_QUART -> if (t < 0.5) 8.0 * t.pow(4) else 1.0 - (-2.0 * t + 2.0).pow(4) / 2.0
            IN_QUINT -> t.pow(5)
            OUT_QUINT -> 1.0 - (1.0 - t).pow(5)
            IN_OUT_QUINT -> if (t < 0.5) 16.0 * t.pow(5) else 1.0 - (-2.0 * t + 2.0).pow(5) / 2.0
            IN_SINE -> 1.0 - cos(t * PI / 2.0)
            OUT_SINE -> sin(t * PI / 2.0)
            IN_OUT_SINE -> -(cos(PI * t) - 1.0) / 2.0
            IN_EXPO -> 2.0.pow(10.0 * t - 10.0)
            OUT_EXPO -> 1.0 - 2.0.pow(-10.0 * t)
            IN_OUT_EXPO ->
                if (t < 0.5) {
                    2.0.pow(20.0 * t - 10.0) / 2.0
                } else {
                    (2.0 - 2.0.pow(-20.0 * t + 10.0)) / 2.0
                }
            IN_CIRC -> 1.0 - sqrt(1.0 - t * t)
            OUT_CIRC -> sqrt(1.0 - (t - 1.0) * (t - 1.0))
            IN_OUT_CIRC ->
                if (t < 0.5) {
                    (1.0 - sqrt(1.0 - (2.0 * t).pow(2))) / 2.0
                } else {
                    (sqrt(1.0 - (-2.0 * t + 2.0).pow(2)) + 1.0) / 2.0
                }
            IN_BACK -> {
                val c1 = 1.70158
                val c3 = c1 + 1.0
                c3 * t * t * t - c1 * t * t
            }
            OUT_BACK -> {
                val c1 = 1.70158
                val c3 = c1 + 1.0
                1.0 + c3 * (t - 1.0).pow(3) + c1 * (t - 1.0).pow(2)
            }
            IN_OUT_BACK -> {
                val c1 = 1.70158
                val c2 = c1 * 1.525
                if (t < 0.5) {
                    ((2.0 * t).pow(2) * ((c2 + 1.0) * 2.0 * t - c2)) / 2.0
                } else {
                    ((2.0 * t - 2.0).pow(2) * ((c2 + 1.0) * (t * 2.0 - 2.0) + c2) + 2.0) / 2.0
                }
            }
            IN_ELASTIC -> {
                val c4 = TAU / 3.0
                -(2.0.pow(10.0 * t - 10.0)) * sin((t * 10.0 - 10.75) * c4)
            }
            OUT_ELASTIC -> {
                val c4 = TAU / 3.0
                2.0.pow(-10.0 * t) * sin((t * 10.0 - 0.75) * c4) + 1.0
            }
            IN_OUT_ELASTIC -> {
                val c5 = TAU / 4.5
                if (t < 0.5) {
                    -(2.0.pow(20.0 * t - 10.0) * sin((20.0 * t - 11.125) * c5)) / 2.0
                } else {
                    (2.0.pow(-20.0 * t + 10.0) * sin((20.0 * t - 11.125) * c5)) / 2.0 + 1.0
                }
            }
            OUT_BOUNCE -> bounceOut(t)
            IN_BOUNCE -> 1.0 - bounceOut(1.0 - t)
            IN_OUT_BOUNCE ->
                if (t < 0.5) {
                    (1.0 - bounceOut(1.0 - 2.0 * t)) / 2.0
                } else {
                    (1.0 + bounceOut(2.0 * t - 1.0)) / 2.0
                }
            OUT_OVERSHOOT_SOFT -> {
                val c1 = 1.2
                val c3 = c1 + 1.0
                1.0 + c3 * (t - 1.0).pow(3) + c1 * (t - 1.0).pow(2)
            }
            SETTLE -> {
                // Fast approach with one small undershoot ring, then rest.
                val decay = exp(-6.0 * t)
                1.0 - decay * cos(t * PI * 2.2)
            }
            ANTICIPATE -> {
                // Pull back first (negative), then accelerate to target.
                if (t < 0.3) {
                    val u = t / 0.3
                    -0.12 * sin(u * PI / 2.0)
                } else {
                    val u = (t - 0.3) / 0.7
                    -0.12 + 1.12 * (1.0 - (1.0 - u).pow(3))
                }
            }
            SNAP -> {
                val u = clamp01((t - 0.08) / 0.84)
                1.0 - (1.0 - u).pow(4)
            }
        }
    }

    private fun bounceOut(t: Double): Double {
        val n1 = 7.5625
        val d1 = 2.75
        return when {
            t < 1.0 / d1 -> n1 * t * t
            t < 2.0 / d1 -> {
                val u = t - 1.5 / d1
                n1 * u * u + 0.75
            }
            t < 2.5 / d1 -> {
                val u = t - 2.25 / d1
                n1 * u * u + 0.9375
            }
            else -> {
                val u = t - 2.625 / d1
                n1 * u * u + 0.984375
            }
        }
    }
}

/**
 * Closed-form damped spring step response: value at time [t] for a spring
 * released from [from] toward [to] with zero initial velocity.
 * [stiffness] k, [dampingRatio] zeta (1 = critically damped).
 */
data class SpringSpec(
    val stiffness: Double = 170.0,
    val dampingRatio: Double = 0.72,
    val mass: Double = 1.0,
) {
    init {
        require(stiffness > 0.0 && mass > 0.0 && dampingRatio >= 0.0) { "bad spring" }
    }

    val omega: Double get() = sqrt(stiffness / mass)

    fun valueAt(
        t: Double,
        from: Double,
        to: Double,
    ): Double {
        if (t <= 0.0) return from
        val w = omega
        val z = dampingRatio
        val d = from - to
        return when {
            z < 1.0 -> {
                val wd = w * sqrt(1.0 - z * z)
                val env = exp(-z * w * t)
                to + d * env * (cos(wd * t) + (z * w / wd) * sin(wd * t))
            }
            z == 1.0 -> to + d * (1.0 + w * t) * exp(-w * t)
            else -> {
                val s = sqrt(z * z - 1.0)
                val r1 = -w * (z - s)
                val r2 = -w * (z + s)
                val a = d * r2 / (r2 - r1)
                val b = d - a
                to + a * exp(r1 * t) + b * exp(r2 * t)
            }
        }
    }

    fun velocityAt(
        t: Double,
        from: Double,
        to: Double,
    ): Double {
        if (t <= 0.0) return 0.0
        val h = 1e-4
        return (valueAt(t + h, from, to) - valueAt(max(0.0, t - h), from, to)) /
            (min(h, t) + h)
    }

    /** Time after which |value-to| stays below [eps] of the initial distance. */
    fun settleTime(eps: Double = 0.001): Double {
        val w = omega
        val z = max(dampingRatio, 0.02)
        return -ln(eps) / (z * w)
    }

    /** Peak overshoot fraction (0 for zeta >= 1). */
    fun overshoot(): Double {
        if (dampingRatio >= 1.0) return 0.0
        val z = dampingRatio
        return exp(-PI * z / sqrt(1.0 - z * z))
    }

    companion object {
        val GENTLE = SpringSpec(90.0, 0.85)
        val SNAPPY = SpringSpec(320.0, 0.78)
        val BOUNCY = SpringSpec(180.0, 0.42)
        val STIFF = SpringSpec(520.0, 0.95)
        val WOBBLY = SpringSpec(120.0, 0.28)
    }
}

/** Deterministic SplitMix64 RNG; same seed -> same stream on every platform. */
class Rng(
    seed: Long,
) {
    private var state: Long = seed
    private var spareGaussian: Double? = null

    fun nextLong(): Long {
        state += -7046029254386353131L // 0x9E3779B97F4A7C15
        var z = state
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    fun nextFloat(): Float = nextDouble().toFloat()

    fun range(
        lo: Double,
        hi: Double,
    ): Double = lo + nextDouble() * (hi - lo)

    fun rangeInt(
        lo: Int,
        hiExclusive: Int,
    ): Int {
        require(hiExclusive > lo) { "empty int range" }
        return lo + (nextDouble() * (hiExclusive - lo)).toInt().coerceAtMost(hiExclusive - lo - 1)
    }

    fun boolean(probability: Double = 0.5): Boolean = nextDouble() < probability

    fun sign(): Double = if (boolean()) 1.0 else -1.0

    fun gaussian(
        mean: Double = 0.0,
        stdDev: Double = 1.0,
    ): Double {
        spareGaussian?.let {
            spareGaussian = null
            return mean + it * stdDev
        }
        var u: Double
        var v: Double
        var s: Double
        do {
            u = nextDouble() * 2.0 - 1.0
            v = nextDouble() * 2.0 - 1.0
            s = u * u + v * v
        } while (s >= 1.0 || s < 1e-12)
        val mul = sqrt(-2.0 * ln(s) / s)
        spareGaussian = v * mul
        return mean + u * mul * stdDev
    }

    fun <T> choice(items: List<T>): T {
        require(items.isNotEmpty()) { "choice of empty" }
        return items[rangeInt(0, items.size)]
    }

    fun <T> shuffled(items: List<T>): List<T> {
        val copy = items.toMutableList()
        for (i in copy.size - 1 downTo 1) {
            val j = rangeInt(0, i + 1)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        return copy
    }

    /** Independent child stream, stable regardless of draws on this stream. */
    fun fork(streamId: Long): Rng = Rng(state xor (streamId * -7046029254386353131L))

    fun pointInRect(rect: Rect2): Vec2 = Vec2(range(rect.left, rect.right), range(rect.top, rect.bottom))

    fun pointInDisc(
        center: Vec2,
        radius: Double,
    ): Vec2 {
        val r = radius * sqrt(nextDouble())
        return center + Vec2.fromPolar(nextDouble() * TAU, r)
    }
}

/** Stateless seeded hash -> [0,1); order-independent per-index randomness. */
fun hash01(
    seed: Long,
    index: Long,
): Double {
    var z = seed + index * -7046029254386353131L
    z = (z xor (z ushr 30)) * -4658895280553007687L
    z = (z xor (z ushr 27)) * -7723592293110705685L
    z = z xor (z ushr 31)
    return (z ushr 11).toDouble() / (1L shl 53).toDouble()
}

fun hash01(
    seed: Long,
    a: Long,
    b: Long,
): Double = hash01(seed, a * 1000003L xor b)

fun hashSigned(
    seed: Long,
    index: Long,
): Double = hash01(seed, index) * 2.0 - 1.0

/** Value noise + fBm + 2D simplex, all seeded and pure (idea 6 substrate). */
class Noise2D(
    private val seed: Long,
) {
    private fun lattice(
        ix: Int,
        iy: Int,
    ): Double = hash01(seed, ix.toLong() * 374761393L + iy.toLong() * 668265263L) * 2.0 - 1.0

    fun value(
        x: Double,
        y: Double,
    ): Double {
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        val fx = x - ix
        val fy = y - iy
        val ux = fx * fx * (3.0 - 2.0 * fx)
        val uy = fy * fy * (3.0 - 2.0 * fy)
        val a = lattice(ix, iy)
        val b = lattice(ix + 1, iy)
        val c = lattice(ix, iy + 1)
        val d = lattice(ix + 1, iy + 1)
        return lerp(lerp(a, b, ux), lerp(c, d, ux), uy)
    }

    fun fbm(
        x: Double,
        y: Double,
        octaves: Int = 4,
        lacunarity: Double = 2.0,
        gain: Double = 0.5,
    ): Double {
        require(octaves in 1..10) { "octaves 1..10" }
        var amp = 1.0
        var freq = 1.0
        var sum = 0.0
        var norm = 0.0
        repeat(octaves) {
            sum += amp * value(x * freq, y * freq)
            norm += amp
            amp *= gain
            freq *= lacunarity
        }
        return sum / norm
    }

    fun ridged(
        x: Double,
        y: Double,
        octaves: Int = 4,
    ): Double = 1.0 - abs(fbm(x, y, octaves))

    /** Curl of the fBm potential: divergence-free flow direction. */
    fun curl(
        x: Double,
        y: Double,
        eps: Double = 0.01,
    ): Vec2 {
        val dx = (fbm(x + eps, y, 3) - fbm(x - eps, y, 3)) / (2.0 * eps)
        val dy = (fbm(x, y + eps, 3) - fbm(x, y - eps, 3)) / (2.0 * eps)
        return Vec2(dy, -dx)
    }

    fun simplex(
        xIn: Double,
        yIn: Double,
    ): Double {
        val f2 = 0.5 * (sqrt(3.0) - 1.0)
        val g2 = (3.0 - sqrt(3.0)) / 6.0
        val grads =
            arrayOf(
                1.0 to 1.0,
                -1.0 to 1.0,
                1.0 to -1.0,
                -1.0 to -1.0,
                1.0 to 0.0,
                -1.0 to 0.0,
                0.0 to 1.0,
                0.0 to -1.0,
            )
        val s = (xIn + yIn) * f2
        val i = floor(xIn + s).toInt()
        val j = floor(yIn + s).toInt()
        val t = (i + j) * g2
        val x0 = xIn - (i - t)
        val y0 = yIn - (j - t)
        val i1 = if (x0 > y0) 1 else 0
        val j1 = if (x0 > y0) 0 else 1
        val x1 = x0 - i1 + g2
        val y1 = y0 - j1 + g2
        val x2 = x0 - 1.0 + 2.0 * g2
        val y2 = y0 - 1.0 + 2.0 * g2

        fun corner(
            ii: Int,
            jj: Int,
            x: Double,
            y: Double,
        ): Double {
            var tt = 0.5 - x * x - y * y
            if (tt < 0.0) return 0.0
            val g = grads[(hash01(seed, ii.toLong(), jj.toLong()) * 8).toInt() % 8]
            tt *= tt
            return tt * tt * (g.first * x + g.second * y)
        }
        val n =
            corner(i, j, x0, y0) + corner(i + i1, j + j1, x1, y1) +
                corner(i + 1, j + 1, x2, y2)
        return 70.0 * n // ~[-1,1]
    }

    fun simplexFbm(
        x: Double,
        y: Double,
        octaves: Int = 4,
    ): Double {
        var amp = 1.0
        var freq = 1.0
        var sum = 0.0
        var norm = 0.0
        repeat(octaves) {
            sum += amp * simplex(x * freq, y * freq)
            norm += amp
            amp *= 0.5
            freq *= 2.0
        }
        return sum / norm
    }
}

fun noise1D(
    seed: Long,
    x: Double,
): Double = Noise2D(seed).value(x, 0.0)

/** Smooth organic wiggle around zero, amplitude 1 (hand-drawn boil etc.). */
fun wiggle(
    seed: Long,
    t: Double,
    frequency: Double = 1.0,
): Double = Noise2D(seed).fbm(t * frequency, seed.toDouble() * 0.001, 3)

/** Cubic Bezier segment with arc-length parameterization. */
data class CubicBezier(
    val p0: Vec2,
    val p1: Vec2,
    val p2: Vec2,
    val p3: Vec2,
) {
    fun point(t: Double): Vec2 {
        val u = 1.0 - t
        val a = u * u * u
        val b = 3.0 * u * u * t
        val c = 3.0 * u * t * t
        val d = t * t * t
        return Vec2(
            a * p0.x + b * p1.x + c * p2.x + d * p3.x,
            a * p0.y + b * p1.y + c * p2.y + d * p3.y,
        )
    }

    fun derivative(t: Double): Vec2 {
        val u = 1.0 - t
        return (p1 - p0) * (3.0 * u * u) + (p2 - p1) * (6.0 * u * t) +
            (p3 - p2) * (3.0 * t * t)
    }

    fun tangent(t: Double): Vec2 = derivative(t).normalized()

    fun normal(t: Double): Vec2 = tangent(t).perpendicular()

    fun length(samples: Int = 64): Double {
        var sum = 0.0
        var prev = point(0.0)
        for (i in 1..samples) {
            val p = point(i.toDouble() / samples)
            sum += prev.distanceTo(p)
            prev = p
        }
        return sum
    }

    /** Parameter t at arc distance [dist] from p0 (bisection on samples). */
    fun tAtDistance(
        dist: Double,
        samples: Int = 128,
    ): Double {
        val table = arcTable(samples)
        val total = table.last()
        if (dist <= 0.0) return 0.0
        if (dist >= total) return 1.0
        var lo = 0
        var hi = samples
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (table[mid] < dist) lo = mid + 1 else hi = mid
        }
        val i = max(1, lo)
        val segLen = table[i] - table[i - 1]
        val frac = if (segLen < 1e-12) 0.0 else (dist - table[i - 1]) / segLen
        return (i - 1 + frac) / samples
    }

    fun arcTable(samples: Int = 128): DoubleArray {
        val table = DoubleArray(samples + 1)
        var prev = point(0.0)
        for (i in 1..samples) {
            val p = point(i.toDouble() / samples)
            table[i] = table[i - 1] + prev.distanceTo(p)
            prev = p
        }
        return table
    }

    fun split(t: Double): Pair<CubicBezier, CubicBezier> {
        val a = p0.lerpTo(p1, t)
        val b = p1.lerpTo(p2, t)
        val c = p2.lerpTo(p3, t)
        val d = a.lerpTo(b, t)
        val e = b.lerpTo(c, t)
        val f = d.lerpTo(e, t)
        return CubicBezier(p0, a, d, f) to CubicBezier(f, e, c, p3)
    }

    fun sample(count: Int): List<Vec2> {
        require(count >= 2) { "count >= 2" }
        return (0 until count).map { point(it.toDouble() / (count - 1)) }
    }

    fun sampleByArcLength(count: Int): List<Vec2> {
        require(count >= 2) { "count >= 2" }
        val total = length(128)
        return (0 until count).map {
            point(tAtDistance(total * it / (count - 1)))
        }
    }

    companion object {
        fun line(
            a: Vec2,
            b: Vec2,
        ): CubicBezier = CubicBezier(a, a.lerpTo(b, 1.0 / 3.0), a.lerpTo(b, 2.0 / 3.0), b)

        fun arc(
            center: Vec2,
            radius: Double,
            start: Double,
            sweep: Double,
        ): CubicBezier {
            val k = 4.0 / 3.0 * kotlin.math.tan(sweep / 4.0)
            val p0 = center + Vec2.fromPolar(start, radius)
            val p3 = center + Vec2.fromPolar(start + sweep, radius)
            val t0 = Vec2.fromPolar(start + PI / 2.0, radius * k)
            val t1 = Vec2.fromPolar(start + sweep + PI / 2.0, radius * k)
            return CubicBezier(p0, p0 + t0, p3 - t1, p3)
        }
    }
}

/** Catmull-Rom spline through points, converted to cubic segments. */
fun catmullRom(
    points: List<Vec2>,
    tension: Double = 0.5,
    closed: Boolean = false,
): List<CubicBezier> {
    if (points.size < 2) return emptyList()

    fun at(i: Int): Vec2 =
        when {
            closed -> points[((i % points.size) + points.size) % points.size]
            i < 0 -> points.first()
            i >= points.size -> points.last()
            else -> points[i]
        }
    val segments = if (closed) points.size else points.size - 1
    return (0 until segments).map { i ->
        val p0 = at(i - 1)
        val p1 = at(i)
        val p2 = at(i + 1)
        val p3 = at(i + 2)
        CubicBezier(
            p1,
            p1 + (p2 - p0) * (tension / 3.0),
            p2 - (p3 - p1) * (tension / 3.0),
            p2,
        )
    }
}

/** Polyline arc-length utilities used by draw-on, text-on-path, morphs. */
object PathMath {
    fun length(
        points: List<Vec2>,
        closed: Boolean = false,
    ): Double {
        if (points.size < 2) return 0.0
        var sum = 0.0
        for (i in 1 until points.size) sum += points[i - 1].distanceTo(points[i])
        if (closed) sum += points.last().distanceTo(points.first())
        return sum
    }

    fun cumulative(
        points: List<Vec2>,
        closed: Boolean = false,
    ): DoubleArray {
        val n = if (closed && points.isNotEmpty()) points.size + 1 else points.size
        val table = DoubleArray(max(0, n))
        for (i in 1 until n) {
            table[i] = table[i - 1] +
                points[(i - 1) % points.size].distanceTo(points[i % points.size])
        }
        return table
    }

    fun pointAt(
        points: List<Vec2>,
        dist: Double,
        closed: Boolean = false,
    ): Vec2 {
        if (points.isEmpty()) return Vec2.ZERO
        if (points.size == 1) return points[0]
        val table = cumulative(points, closed)
        val total = table.last()
        if (total < 1e-12) return points[0]
        var d = dist
        if (closed) {
            d = ((d % total) + total) % total
        } else {
            d = clamp(d, 0.0, total)
        }
        var i = 1
        while (i < table.size - 1 && table[i] < d) i++
        val seg = table[i] - table[i - 1]
        val frac = if (seg < 1e-12) 0.0 else (d - table[i - 1]) / seg
        val a = points[(i - 1) % points.size]
        val b = points[i % points.size]
        return a.lerpTo(b, frac)
    }

    fun tangentAt(
        points: List<Vec2>,
        dist: Double,
        closed: Boolean = false,
    ): Vec2 {
        val e = 0.01
        val a = pointAt(points, dist - e, closed)
        val b = pointAt(points, dist + e, closed)
        return (b - a).normalized()
    }

    /** Evenly spaced resample to exactly [count] points. */
    fun resample(
        points: List<Vec2>,
        count: Int,
        closed: Boolean = false,
    ): List<Vec2> {
        require(count >= 2) { "count >= 2" }
        if (points.size < 2) return List(count) { points.firstOrNull() ?: Vec2.ZERO }
        val total = length(points, closed)
        return (0 until count).map { i ->
            val f = if (closed) i.toDouble() / count else i.toDouble() / (count - 1)
            pointAt(points, total * f, closed)
        }
    }

    /** Prefix of the polyline covering [fraction] of its length (draw-on). */
    fun prefix(
        points: List<Vec2>,
        fraction: Double,
        closed: Boolean = false,
    ): List<Vec2> {
        if (points.size < 2) return points
        val total = length(points, closed)
        val target = total * clamp01(fraction)
        if (target <= 0.0) return listOf(points[0])
        val out = ArrayList<Vec2>()
        out.add(points[0])
        var acc = 0.0
        val n = if (closed) points.size else points.size - 1
        for (i in 0 until n) {
            val a = points[i % points.size]
            val b = points[(i + 1) % points.size]
            val seg = a.distanceTo(b)
            if (acc + seg >= target) {
                val frac = if (seg < 1e-12) 0.0 else (target - acc) / seg
                out.add(a.lerpTo(b, frac))
                return out
            }
            acc += seg
            out.add(b)
        }
        return out
    }

    /** Sub-polyline between length fractions (dash windows, trails). */
    fun slice(
        points: List<Vec2>,
        fromFrac: Double,
        toFrac: Double,
        closed: Boolean = false,
    ): List<Vec2> {
        val total = length(points, closed)
        val from = total * clamp01(fromFrac)
        val to = total * clamp01(toFrac)
        if (to <= from || points.size < 2) return emptyList()
        val out = ArrayList<Vec2>()
        out.add(pointAt(points, from, closed))
        val table = cumulative(points, closed)
        for (i in points.indices) {
            if (table[i] > from && table[i] < to) out.add(points[i])
        }
        out.add(pointAt(points, to, closed))
        return out
    }

    fun polygonArea(points: List<Vec2>): Double {
        var sum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x * b.y - b.x * a.y
        }
        return sum / 2.0
    }

    fun polygonCentroid(points: List<Vec2>): Vec2 {
        val area = polygonArea(points)
        if (abs(area) < 1e-12 || points.isEmpty()) {
            if (points.isEmpty()) return Vec2.ZERO
            return points.fold(Vec2.ZERO) { acc, p -> acc + p } / points.size.toDouble()
        }
        var cx = 0.0
        var cy = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            val f = a.x * b.y - b.x * a.y
            cx += (a.x + b.x) * f
            cy += (a.y + b.y) * f
        }
        return Vec2(cx / (6.0 * area), cy / (6.0 * area))
    }

    fun pointInPolygon(
        p: Vec2,
        polygon: List<Vec2>,
    ): Boolean {
        var inside = false
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[j]
            if ((a.y > p.y) != (b.y > p.y)) {
                val xInt = a.x + (p.y - a.y) / (b.y - a.y) * (b.x - a.x)
                if (p.x < xInt) inside = !inside
            }
            j = i
        }
        return inside
    }

    /** Sutherland-Hodgman clip of a polygon against a rect. */
    fun clipToRect(
        polygon: List<Vec2>,
        rect: Rect2,
    ): List<Vec2> {
        var poly = polygon

        fun clipEdge(
            inside: (Vec2) -> Boolean,
            intersect: (Vec2, Vec2) -> Vec2,
        ): List<Vec2> {
            if (poly.isEmpty()) return poly
            val out = ArrayList<Vec2>()
            var prev = poly.last()
            var prevIn = inside(prev)
            for (cur in poly) {
                val curIn = inside(cur)
                if (curIn) {
                    if (!prevIn) out.add(intersect(prev, cur))
                    out.add(cur)
                } else if (prevIn) {
                    out.add(intersect(prev, cur))
                }
                prev = cur
                prevIn = curIn
            }
            return out
        }

        fun lerpAt(
            a: Vec2,
            b: Vec2,
            t: Double,
        ): Vec2 = a.lerpTo(b, t)
        poly =
            clipEdge({ it.x >= rect.left }) { a, b ->
                lerpAt(a, b, (rect.left - a.x) / (b.x - a.x))
            }
        poly =
            clipEdge({ it.x <= rect.right }) { a, b ->
                lerpAt(a, b, (rect.right - a.x) / (b.x - a.x))
            }
        poly =
            clipEdge({ it.y >= rect.top }) { a, b ->
                lerpAt(a, b, (rect.top - a.y) / (b.y - a.y))
            }
        poly =
            clipEdge({ it.y <= rect.bottom }) { a, b ->
                lerpAt(a, b, (rect.bottom - a.y) / (b.y - a.y))
            }
        return poly
    }

    fun bounds(points: List<Vec2>): Rect2? {
        if (points.isEmpty()) return null
        var l = points[0].x
        var t = points[0].y
        var r = l
        var b = t
        for (p in points) {
            l = min(l, p.x)
            t = min(t, p.y)
            r = max(r, p.x)
            b = max(b, p.y)
        }
        return Rect2(l, t, r - l, b - t)
    }

    /** Douglas-Peucker simplification. */
    fun simplify(
        points: List<Vec2>,
        epsilon: Double,
    ): List<Vec2> {
        if (points.size <= 2) return points

        fun perpDist(
            p: Vec2,
            a: Vec2,
            b: Vec2,
        ): Double {
            val ab = b - a
            val len = ab.length()
            if (len < 1e-12) return p.distanceTo(a)
            return abs(ab.cross(p - a)) / len
        }

        fun recurse(pts: List<Vec2>): List<Vec2> {
            if (pts.size <= 2) return pts
            var maxD = 0.0
            var idx = 0
            for (i in 1 until pts.size - 1) {
                val d = perpDist(pts[i], pts.first(), pts.last())
                if (d > maxD) {
                    maxD = d
                    idx = i
                }
            }
            if (maxD <= epsilon) return listOf(pts.first(), pts.last())
            val left = recurse(pts.subList(0, idx + 1))
            val right = recurse(pts.subList(idx, pts.size))
            return left.dropLast(1) + right
        }
        return recurse(points)
    }

    /** Chaikin corner cutting; [iterations] rounds of smoothing. */
    fun chaikin(
        points: List<Vec2>,
        iterations: Int,
        closed: Boolean = false,
    ): List<Vec2> {
        var pts = points
        repeat(iterations) {
            if (pts.size < 3) return pts
            val out = ArrayList<Vec2>()
            if (!closed) out.add(pts.first())
            val n = if (closed) pts.size else pts.size - 1
            for (i in 0 until n) {
                val a = pts[i % pts.size]
                val b = pts[(i + 1) % pts.size]
                out.add(a.lerpTo(b, 0.25))
                out.add(a.lerpTo(b, 0.75))
            }
            if (!closed) out.add(pts.last())
            pts = out
        }
        return pts
    }

    fun regularPolygon(
        center: Vec2,
        radius: Double,
        sides: Int,
        rotation: Double = 0.0,
    ): List<Vec2> {
        require(sides >= 3) { "sides >= 3" }
        return (0 until sides).map {
            center + Vec2.fromPolar(rotation + it * TAU / sides, radius)
        }
    }

    fun star(
        center: Vec2,
        outerR: Double,
        innerR: Double,
        points: Int,
        rotation: Double = 0.0,
    ): List<Vec2> {
        require(points >= 3) { "points >= 3" }
        return (0 until points * 2).map { i ->
            val r = if (i % 2 == 0) outerR else innerR
            center + Vec2.fromPolar(rotation + i * PI / points, r)
        }
    }

    fun roundedRect(
        rect: Rect2,
        radius: Double,
        cornerSamples: Int = 6,
    ): List<Vec2> {
        val r = min(radius, min(rect.width, rect.height) / 2.0)
        if (r <= 0.0) return rect.corners()
        val centers =
            listOf(
                Vec2(rect.right - r, rect.top + r) to -PI / 2.0,
                Vec2(rect.right - r, rect.bottom - r) to 0.0,
                Vec2(rect.left + r, rect.bottom - r) to PI / 2.0,
                Vec2(rect.left + r, rect.top + r) to PI,
            )
        val out = ArrayList<Vec2>()
        for ((c, start) in centers) {
            for (i in 0..cornerSamples) {
                val a = start + (i.toDouble() / cornerSamples) * PI / 2.0
                out.add(c + Vec2.fromPolar(a, r))
            }
        }
        return out
    }

    fun circlePoints(
        center: Vec2,
        radius: Double,
        count: Int,
        start: Double = 0.0,
    ): List<Vec2> =
        (0 until count).map {
            center + Vec2.fromPolar(start + it * TAU / count, radius)
        }
}

enum class StaggerOrder { FROM_START, FROM_END, FROM_CENTER, FROM_EDGES, RANDOM_SEEDED }

/** Per-item start delays for staggered entrances (ideas 13/16/20...). */
fun staggerDelays(
    count: Int,
    step: Double,
    order: StaggerOrder = StaggerOrder.FROM_START,
    seed: Long = 0L,
): List<Double> {
    if (count <= 0) return emptyList()
    val ranks: List<Double> =
        when (order) {
            StaggerOrder.FROM_START -> (0 until count).map { it.toDouble() }
            StaggerOrder.FROM_END -> (0 until count).map { (count - 1 - it).toDouble() }
            StaggerOrder.FROM_CENTER -> {
                val mid = (count - 1) / 2.0
                (0 until count).map { abs(it - mid) }
            }
            StaggerOrder.FROM_EDGES -> {
                val mid = (count - 1) / 2.0
                (0 until count).map { mid - abs(it - mid) }
            }
            StaggerOrder.RANDOM_SEEDED -> {
                val rng = Rng(seed)
                val perm = rng.shuffled((0 until count).toList())
                val rank = DoubleArray(count)
                perm.forEachIndexed { r, idx -> rank[idx] = r.toDouble() }
                rank.toList()
            }
        }
    return ranks.map { it * step }
}

/** A keyframed scalar track; seek(t) with per-segment easing. */
class KeyframeTrack(
    private val times: DoubleArray,
    private val values: DoubleArray,
    private val easings: List<Easing> = List(max(0, times.size - 1)) { Easing.LINEAR },
) {
    init {
        require(times.isNotEmpty() && times.size == values.size) { "keyframe sizes" }
        require((1 until times.size).all { times[it] > times[it - 1] }) { "times increasing" }
    }

    val duration: Double get() = times.last() - times.first()

    fun valueAt(t: Double): Double {
        if (t <= times.first()) return values.first()
        if (t >= times.last()) return values.last()
        var i = 0
        while (i < times.size - 2 && times[i + 1] < t) i++
        val f = (t - times[i]) / (times[i + 1] - times[i])
        val e = easings.getOrElse(i) { Easing.LINEAR }
        return lerp(values[i], values[i + 1], e.apply(f))
    }

    fun derivativeAt(t: Double): Double {
        val h = 1e-4
        return (valueAt(t + h) - valueAt(t - h)) / (2.0 * h)
    }

    companion object {
        fun of(
            vararg keys: Pair<Double, Double>,
            easing: Easing = Easing.IN_OUT_CUBIC,
        ): KeyframeTrack {
            val sorted = keys.sortedBy { it.first }
            return KeyframeTrack(
                sorted.map { it.first }.toDoubleArray(),
                sorted.map { it.second }.toDoubleArray(),
                List(max(0, sorted.size - 1)) { easing },
            )
        }
    }
}

class Vec2Track(
    private val x: KeyframeTrack,
    private val y: KeyframeTrack,
) {
    fun valueAt(t: Double): Vec2 = Vec2(x.valueAt(t), y.valueAt(t))

    companion object {
        fun of(
            vararg keys: Pair<Double, Vec2>,
            easing: Easing = Easing.IN_OUT_CUBIC,
        ): Vec2Track {
            val sorted = keys.sortedBy { it.first }
            return Vec2Track(
                KeyframeTrack.of(*sorted.map { it.first to it.second.x }.toTypedArray(), easing = easing),
                KeyframeTrack.of(*sorted.map { it.first to it.second.y }.toTypedArray(), easing = easing),
            )
        }
    }
}

/** Beat grid: musical time helpers shared by kinetic type and audio lab. */
data class BeatGrid(
    val bpm: Double,
    val beatsPerBar: Int = 4,
    val offsetSeconds: Double = 0.0,
) {
    init {
        require(bpm > 0.0 && beatsPerBar >= 1) { "bad beat grid" }
    }

    val secondsPerBeat: Double get() = 60.0 / bpm

    fun beatAt(t: Double): Double = (t - offsetSeconds) / secondsPerBeat

    fun timeOfBeat(beat: Double): Double = offsetSeconds + beat * secondsPerBeat

    fun phaseInBeat(t: Double): Double = wrap01(beatAt(t))

    fun phaseInBar(t: Double): Double = wrap01(beatAt(t) / beatsPerBar)

    fun nearestBeatTime(t: Double): Double = timeOfBeat(kotlin.math.round(beatAt(t)))

    /** 1 on the beat decaying to 0: pulse envelope for accents. */
    fun pulse(
        t: Double,
        decay: Double = 6.0,
    ): Double = exp(-decay * phaseInBeat(t))

    fun isOnBeat(
        t: Double,
        toleranceSeconds: Double = 0.03,
    ): Boolean = abs(t - nearestBeatTime(t)) <= toleranceSeconds
}

/** Maps absolute time to cue-local phase with loop/hold/quantize policies. */
data class SeekClock(
    val durationSeconds: Double,
    val loop: Boolean = false,
    val quantizeFps: Double = 0.0,
    val holdAtEnd: Boolean = true,
) {
    init {
        require(durationSeconds > 0.0) { "duration > 0" }
    }

    fun phaseAt(t: Double): Double {
        var tt = if (quantizeFps > 0.0) quantizeTime(t, quantizeFps) else t
        if (loop) {
            tt = ((tt % durationSeconds) + durationSeconds) % durationSeconds
            return tt / durationSeconds
        }
        val p = tt / durationSeconds
        return if (holdAtEnd) clamp01(p) else p
    }

    fun timeAtPhase(phase: Double): Double = phase * durationSeconds

    fun frameIndexAt(
        t: Double,
        fps: Double,
    ): Long = floor(t * fps).toLong()
}

/** Deterministic palette ramps (multi-stop gradient as data, not a Brush). */
class ColorRamp(
    private val stops: List<Pair<Double, Rgba>>,
) {
    init {
        require(stops.isNotEmpty()) { "ramp needs stops" }
    }

    private val sorted = stops.sortedBy { it.first }

    fun colorAt(t: Double): Rgba {
        val x = clamp01(t)
        if (x <= sorted.first().first) return sorted.first().second
        if (x >= sorted.last().first) return sorted.last().second
        for (i in 1 until sorted.size) {
            if (x <= sorted[i].first) {
                val (t0, c0) = sorted[i - 1]
                val (t1, c1) = sorted[i]
                return c0.lerpTo(c1, inverseLerp(t0, t1, x))
            }
        }
        return sorted.last().second
    }

    fun sample(count: Int): List<Rgba> {
        require(count >= 1) { "count >= 1" }
        if (count == 1) return listOf(colorAt(0.5))
        return (0 until count).map { colorAt(it.toDouble() / (count - 1)) }
    }

    companion object {
        fun two(
            a: Rgba,
            b: Rgba,
        ): ColorRamp = ColorRamp(listOf(0.0 to a, 1.0 to b))

        fun heat(): ColorRamp =
            ColorRamp(
                listOf(
                    0.0 to Rgba.fromHex("#0A1128"),
                    0.35 to Rgba.fromHex("#4361EE"),
                    0.65 to Rgba.fromHex("#4CC9F0"),
                    0.85 to Rgba.fromHex("#FFC300"),
                    1.0 to Rgba.fromHex("#FF5714"),
                ),
            )
    }
}

/** Nice-number axis ticks (1/2/5 x 10^k), shared by data-viz engines. */
fun niceTicks(
    minV: Double,
    maxV: Double,
    targetCount: Int = 5,
): List<Double> {
    if (!minV.isFinite() || !maxV.isFinite() || maxV <= minV) return listOf(minV)
    val rawStep = (maxV - minV) / max(1, targetCount)
    val mag = 10.0.pow(floor(kotlin.math.log10(rawStep)))
    val norm = rawStep / mag
    val step =
        when {
            norm < 1.5 -> 1.0
            norm < 3.5 -> 2.0
            norm < 7.5 -> 5.0
            else -> 10.0
        } * mag
    val start = ceil(minV / step) * step
    val out = ArrayList<Double>()
    var v = start
    var guard = 0
    while (v <= maxV + step * 1e-9 && guard < 1000) {
        out.add(v)
        v += step
        guard++
    }
    return out
}

fun formatCompact(
    value: Double,
    decimals: Int = 1,
): String {
    val absV = abs(value)

    fun fmt(
        v: Double,
        suffix: String,
    ): String {
        val scaled = (v * 10.0.pow(decimals)).roundToInt() / 10.0.pow(decimals)
        val text =
            if (decimals == 0 || scaled == floor(scaled)) {
                scaled.toLong().toString()
            } else {
                scaled.toString()
            }
        return text + suffix
    }
    return when {
        absV >= 1e9 -> fmt(value / 1e9, "B")
        absV >= 1e6 -> fmt(value / 1e6, "M")
        absV >= 1e3 -> fmt(value / 1e3, "k")
        else -> fmt(value, "")
    }
}
