package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** How overlapping subpaths determine the filled interior. */
enum class FillRule { NonZero, EvenOdd }

/** One verb of a vector path. Coordinates are user-space. */
sealed interface PathCommand {
    /** Starts a new subpath at [point]. */
    data class MoveTo(
        val point: Vec2,
    ) : PathCommand

    /** Straight segment to [point]. */
    data class LineTo(
        val point: Vec2,
    ) : PathCommand

    /** Quadratic Bezier with one control point. */
    data class QuadTo(
        val control: Vec2,
        val end: Vec2,
    ) : PathCommand

    /** Cubic Bezier with two control points. */
    data class CubicTo(
        val control1: Vec2,
        val control2: Vec2,
        val end: Vec2,
    ) : PathCommand

    /** Circular arc around [center]; angles in radians, sweep may be negative. */
    data class ArcTo(
        val center: Vec2,
        val radius: Double,
        val startAngle: Double,
        val sweepAngle: Double,
    ) : PathCommand

    /** Closes the current subpath back to its start. */
    data object Close : PathCommand
}

/**
 * Immutable vector path: an ordered list of [PathCommand]s.
 * Flattening (curves to polylines) is the bridge to the rasterizer.
 */
class Path(
    val commands: List<PathCommand>,
) {
    /** True when there are no commands. */
    fun isEmpty(): Boolean = commands.isEmpty()

    /** Conservative bounds including curve control points (never underestimates). */
    fun bounds(): Rect {
        var result = Rect.EMPTY
        var current = Vec2.ZERO
        var start = Vec2.ZERO

        fun include(p: Vec2) {
            result = result.union(Rect(p.x, p.y, p.x, p.y).inflate(0.0))
            if (result.width == 0.0 && result.height == 0.0) {
                result = Rect(p.x, p.y, p.x, p.y)
            }
        }
        // Rect.union treats zero-area as empty, so track extremes directly.
        var l = Double.POSITIVE_INFINITY
        var t = Double.POSITIVE_INFINITY
        var r = Double.NEGATIVE_INFINITY
        var b = Double.NEGATIVE_INFINITY
        var any = false

        fun track(p: Vec2) {
            any = true
            l = min(l, p.x)
            t = min(t, p.y)
            r = max(r, p.x)
            b = max(b, p.y)
        }
        for (cmd in commands) {
            when (cmd) {
                is PathCommand.MoveTo -> {
                    current = cmd.point
                    start = cmd.point
                    track(cmd.point)
                }
                is PathCommand.LineTo -> {
                    current = cmd.point
                    track(cmd.point)
                }
                is PathCommand.QuadTo -> {
                    track(cmd.control)
                    track(cmd.end)
                    current = cmd.end
                }
                is PathCommand.CubicTo -> {
                    track(cmd.control1)
                    track(cmd.control2)
                    track(cmd.end)
                    current = cmd.end
                }
                is PathCommand.ArcTo -> {
                    track(cmd.center - Vec2(cmd.radius, cmd.radius))
                    track(cmd.center + Vec2(cmd.radius, cmd.radius))
                    current = arcPoint(cmd, cmd.startAngle + cmd.sweepAngle)
                }
                PathCommand.Close -> current = start
            }
        }
        include(current)
        return if (!any) Rect.EMPTY else Rect(l, t, r, b)
    }

    /** This path with every coordinate mapped by [transform]. */
    fun transformed(transform: Transform): Path {
        if (transform.isIdentity()) return this
        val mapped =
            commands.map { cmd ->
                when (cmd) {
                    is PathCommand.MoveTo -> PathCommand.MoveTo(transform.map(cmd.point))
                    is PathCommand.LineTo -> PathCommand.LineTo(transform.map(cmd.point))
                    is PathCommand.QuadTo ->
                        PathCommand.QuadTo(
                            transform.map(cmd.control),
                            transform.map(cmd.end),
                        )
                    is PathCommand.CubicTo ->
                        PathCommand.CubicTo(
                            transform.map(cmd.control1),
                            transform.map(cmd.control2),
                            transform.map(cmd.end),
                        )
                    is PathCommand.ArcTo -> {
                        // Arcs only survive similarity transforms exactly; otherwise flatten first.
                        val sx = transform.scaleX()
                        val sy = transform.scaleY()
                        if (abs(sx - sy) < 1e-9) {
                            PathCommand.ArcTo(
                                transform.map(cmd.center),
                                cmd.radius * sx,
                                cmd.startAngle + transform.rotation(),
                                cmd.sweepAngle,
                            )
                        } else {
                            // Degenerate fallback: replace by its end point line; callers that
                            // need exactness flatten before transforming (rasterizer does).
                            PathCommand.LineTo(
                                transform.map(arcPoint(cmd, cmd.startAngle + cmd.sweepAngle)),
                            )
                        }
                    }
                    PathCommand.Close -> PathCommand.Close
                }
            }
        return Path(mapped)
    }

    /**
     * Flattens curves into polylines, one list per subpath. [tolerance] is the
     * maximum allowed deviation in user units. Closed subpaths repeat no point;
     * the closing segment is implied by [closedSubpaths] flags in [FlattenedPath].
     */
    fun flatten(tolerance: Double = 0.25): FlattenedPath {
        require(tolerance > 0.0) { "tolerance must be positive" }
        val subpaths = mutableListOf<List<Vec2>>()
        val closed = mutableListOf<Boolean>()
        var current = mutableListOf<Vec2>()
        var cursor = Vec2.ZERO
        var start = Vec2.ZERO

        fun finish(isClosed: Boolean) {
            if (current.isNotEmpty()) {
                subpaths.add(current.toList())
                closed.add(isClosed)
                current = mutableListOf()
            }
        }
        for (cmd in commands) {
            when (cmd) {
                is PathCommand.MoveTo -> {
                    finish(false)
                    cursor = cmd.point
                    start = cmd.point
                    current.add(cmd.point)
                }
                is PathCommand.LineTo -> {
                    if (current.isEmpty()) {
                        current.add(cursor)
                        start = cursor
                    }
                    current.add(cmd.point)
                    cursor = cmd.point
                }
                is PathCommand.QuadTo -> {
                    if (current.isEmpty()) {
                        current.add(cursor)
                        start = cursor
                    }
                    flattenQuad(cursor, cmd.control, cmd.end, tolerance, current, 0)
                    cursor = cmd.end
                }
                is PathCommand.CubicTo -> {
                    if (current.isEmpty()) {
                        current.add(cursor)
                        start = cursor
                    }
                    flattenCubic(cursor, cmd.control1, cmd.control2, cmd.end, tolerance, current, 0)
                    cursor = cmd.end
                }
                is PathCommand.ArcTo -> {
                    val arcStart = arcPoint(cmd, cmd.startAngle)
                    if (current.isEmpty()) {
                        current.add(arcStart)
                        start = arcStart
                    } else if (cursor.distanceTo(arcStart) > 1e-9) {
                        current.add(arcStart)
                    }
                    val steps = arcSteps(cmd.radius, cmd.sweepAngle, tolerance)
                    for (i in 1..steps) {
                        val angle = cmd.startAngle + cmd.sweepAngle * i / steps
                        current.add(arcPoint(cmd, angle))
                    }
                    cursor = arcPoint(cmd, cmd.startAngle + cmd.sweepAngle)
                }
                PathCommand.Close -> {
                    finish(true)
                    cursor = start
                }
            }
        }
        finish(false)
        return FlattenedPath(subpaths, closed)
    }

    /** Total flattened length at [tolerance]. */
    fun length(tolerance: Double = 0.25): Double {
        val flat = flatten(tolerance)
        var total = 0.0
        for (i in flat.subpaths.indices) {
            total += polylineLength(flat.subpaths[i], flat.closed[i])
        }
        return total
    }

    /**
     * Point at arc-length [distance] from the start (clamped to the path end),
     * walking subpaths in order. Returns the first point for an empty path.
     */
    fun pointAtDistance(
        distance: Double,
        tolerance: Double = 0.25,
    ): Vec2 {
        val flat = flatten(tolerance)
        var remaining = max(0.0, distance)
        var last = Vec2.ZERO
        for (i in flat.subpaths.indices) {
            val pts = flat.subpaths[i]
            if (pts.isEmpty()) continue
            last = pts.last()
            val segments = if (flat.closed[i]) pts.size else pts.size - 1
            for (s in 0 until segments) {
                val a = pts[s]
                val b = pts[(s + 1) % pts.size]
                val len = a.distanceTo(b)
                if (remaining <= len) {
                    val t = if (len == 0.0) 0.0 else remaining / len
                    return a.lerp(b, t)
                }
                remaining -= len
            }
        }
        return last
    }

    /** True when [point] is inside the filled region under [rule]. */
    fun contains(
        point: Vec2,
        rule: FillRule = FillRule.NonZero,
        tolerance: Double = 0.25,
    ): Boolean {
        val flat = flatten(tolerance)
        var winding = 0
        var crossings = 0
        for (pts in flat.subpaths) {
            if (pts.size < 2) continue
            for (i in pts.indices) {
                val a = pts[i]
                val b = pts[(i + 1) % pts.size]
                if (a.y <= point.y) {
                    if (b.y > point.y && isLeft(a, b, point) > 0.0) winding++
                } else {
                    if (b.y <= point.y && isLeft(a, b, point) < 0.0) winding--
                }
                if ((a.y > point.y) != (b.y > point.y)) {
                    val xAtY = a.x + (point.y - a.y) / (b.y - a.y) * (b.x - a.x)
                    if (xAtY > point.x) crossings++
                }
            }
        }
        return when (rule) {
            FillRule.NonZero -> winding != 0
            FillRule.EvenOdd -> crossings % 2 == 1
        }
    }

    /** Concatenation: this path followed by [other]'s commands. */
    operator fun plus(other: Path): Path = Path(commands + other.commands)

    /** Number of subpaths (MoveTo count, at least 1 for a non-empty path without one). */
    fun subpathCount(): Int {
        if (commands.isEmpty()) return 0
        val moves = commands.count { it is PathCommand.MoveTo }
        return max(1, moves)
    }

    override fun equals(other: Any?): Boolean = other is Path && commands == other.commands

    override fun hashCode(): Int = commands.hashCode()

    override fun toString(): String = "Path(${commands.size} commands)"

    companion object {
        val EMPTY = Path(emptyList())

        /** Axis-aligned rectangle path (clockwise). */
        fun rect(rect: Rect): Path =
            PathBuilder()
                .moveTo(rect.left, rect.top)
                .lineTo(rect.right, rect.top)
                .lineTo(rect.right, rect.bottom)
                .lineTo(rect.left, rect.bottom)
                .close()
                .build()

        /** Rounded rectangle with per-corner radii clamped to half size. */
        fun roundedRect(
            rect: Rect,
            radiusX: Double,
            radiusY: Double,
        ): Path {
            val rx = min(radiusX, rect.width / 2.0).coerceAtLeast(0.0)
            val ry = min(radiusY, rect.height / 2.0).coerceAtLeast(0.0)
            if (rx == 0.0 || ry == 0.0) return rect(rect)
            val b = PathBuilder()
            b.moveTo(rect.left + rx, rect.top)
            b.lineTo(rect.right - rx, rect.top)
            b.quadTo(rect.right, rect.top, rect.right, rect.top + ry)
            b.lineTo(rect.right, rect.bottom - ry)
            b.quadTo(rect.right, rect.bottom, rect.right - rx, rect.bottom)
            b.lineTo(rect.left + rx, rect.bottom)
            b.quadTo(rect.left, rect.bottom, rect.left, rect.bottom - ry)
            b.lineTo(rect.left, rect.top + ry)
            b.quadTo(rect.left, rect.top, rect.left + rx, rect.top)
            b.close()
            return b.build()
        }

        /** Circle as four cubic segments (kappa approximation). */
        fun circle(
            center: Vec2,
            radius: Double,
        ): Path = ellipse(center, radius, radius)

        /** Ellipse as four cubic segments. */
        fun ellipse(
            center: Vec2,
            radiusX: Double,
            radiusY: Double,
        ): Path {
            val k = 0.5522847498307936
            val cx = center.x
            val cy = center.y
            val b = PathBuilder()
            b.moveTo(cx + radiusX, cy)
            b.cubicTo(cx + radiusX, cy + k * radiusY, cx + k * radiusX, cy + radiusY, cx, cy + radiusY)
            b.cubicTo(cx - k * radiusX, cy + radiusY, cx - radiusX, cy + k * radiusY, cx - radiusX, cy)
            b.cubicTo(cx - radiusX, cy - k * radiusY, cx - k * radiusX, cy - radiusY, cx, cy - radiusY)
            b.cubicTo(cx + k * radiusX, cy - radiusY, cx + radiusX, cy - k * radiusY, cx + radiusX, cy)
            b.close()
            return b.build()
        }

        /** Open straight segment. */
        fun line(
            from: Vec2,
            to: Vec2,
        ): Path = PathBuilder().moveTo(from.x, from.y).lineTo(to.x, to.y).build()

        /** Closed polygon through [points]. */
        fun polygon(points: List<Vec2>): Path {
            if (points.isEmpty()) return EMPTY
            val b = PathBuilder()
            b.moveTo(points[0].x, points[0].y)
            for (i in 1 until points.size) b.lineTo(points[i].x, points[i].y)
            b.close()
            return b.build()
        }

        /** Regular polygon with [sides] vertices, first vertex at [rotation]. */
        fun regularPolygon(
            center: Vec2,
            radius: Double,
            sides: Int,
            rotation: Double = -kotlin.math.PI / 2.0,
        ): Path {
            require(sides >= 3) { "polygon needs at least 3 sides" }
            val points =
                (0 until sides).map { i ->
                    val angle = rotation + 2.0 * kotlin.math.PI * i / sides
                    center + Vec2(cos(angle), sin(angle)) * radius
                }
            return polygon(points)
        }

        /** Star with [points] spikes alternating outer/inner radius. */
        fun star(
            center: Vec2,
            outerRadius: Double,
            innerRadius: Double,
            points: Int,
            rotation: Double = -kotlin.math.PI / 2.0,
        ): Path {
            require(points >= 2) { "star needs at least 2 points" }
            val vertices = mutableListOf<Vec2>()
            for (i in 0 until points * 2) {
                val radius = if (i % 2 == 0) outerRadius else innerRadius
                val angle = rotation + kotlin.math.PI * i / points
                vertices.add(center + Vec2(cos(angle), sin(angle)) * radius)
            }
            return polygon(vertices)
        }
    }
}

/** Flattened path: polylines plus a closed flag per subpath. */
data class FlattenedPath(
    val subpaths: List<List<Vec2>>,
    val closed: List<Boolean>,
) {
    /** Total vertex count. */
    fun vertexCount(): Int = subpaths.sumOf { it.size }

    /** Bounds of all vertices. */
    fun bounds(): Rect = Rect.bounding(subpaths.flatten())
}

private fun arcPoint(
    arc: PathCommand.ArcTo,
    angle: Double,
): Vec2 = arc.center + Vec2(cos(angle), sin(angle)) * arc.radius

private fun arcSteps(
    radius: Double,
    sweep: Double,
    tolerance: Double,
): Int {
    if (radius <= 0.0) return 1
    // Chord error r(1-cos(theta/2)) <= tolerance  =>  theta <= 2*acos(1-tol/r)
    val ratio = (1.0 - tolerance / radius).coerceIn(-1.0, 1.0)
    val maxStep = 2.0 * kotlin.math.acos(ratio)
    if (maxStep <= 0.0) return 64
    return max(1, ceil(abs(sweep) / maxStep).toInt()).coerceAtMost(720)
}

private fun isLeft(
    a: Vec2,
    b: Vec2,
    p: Vec2,
): Double = (b.x - a.x) * (p.y - a.y) - (p.x - a.x) * (b.y - a.y)

private fun flattenQuad(
    p0: Vec2,
    p1: Vec2,
    p2: Vec2,
    tolerance: Double,
    out: MutableList<Vec2>,
    depth: Int,
) {
    val flatness = distanceToSegment(p1, p0, p2)
    if (flatness <= tolerance || depth >= 16) {
        out.add(p2)
        return
    }
    val q0 = p0.lerp(p1, 0.5)
    val q1 = p1.lerp(p2, 0.5)
    val mid = q0.lerp(q1, 0.5)
    flattenQuad(p0, q0, mid, tolerance, out, depth + 1)
    flattenQuad(mid, q1, p2, tolerance, out, depth + 1)
}

private fun flattenCubic(
    p0: Vec2,
    p1: Vec2,
    p2: Vec2,
    p3: Vec2,
    tolerance: Double,
    out: MutableList<Vec2>,
    depth: Int,
) {
    val flatness = max(distanceToSegment(p1, p0, p3), distanceToSegment(p2, p0, p3))
    if (flatness <= tolerance || depth >= 16) {
        out.add(p3)
        return
    }
    val a = p0.lerp(p1, 0.5)
    val b = p1.lerp(p2, 0.5)
    val c = p2.lerp(p3, 0.5)
    val d = a.lerp(b, 0.5)
    val e = b.lerp(c, 0.5)
    val mid = d.lerp(e, 0.5)
    flattenCubic(p0, a, d, mid, tolerance, out, depth + 1)
    flattenCubic(mid, e, c, p3, tolerance, out, depth + 1)
}

/** Mutable builder for [Path]; not thread-safe, single use by convention. */
class PathBuilder {
    private val commands = mutableListOf<PathCommand>()

    /** Starts a subpath. */
    fun moveTo(
        x: Double,
        y: Double,
    ): PathBuilder =
        apply {
            commands.add(PathCommand.MoveTo(Vec2(x, y)))
        }

    /** Line to a point. */
    fun lineTo(
        x: Double,
        y: Double,
    ): PathBuilder =
        apply {
            commands.add(PathCommand.LineTo(Vec2(x, y)))
        }

    /** Quadratic Bezier. */
    fun quadTo(
        cx: Double,
        cy: Double,
        x: Double,
        y: Double,
    ): PathBuilder =
        apply {
            commands.add(PathCommand.QuadTo(Vec2(cx, cy), Vec2(x, y)))
        }

    /** Cubic Bezier. */
    fun cubicTo(
        c1x: Double,
        c1y: Double,
        c2x: Double,
        c2y: Double,
        x: Double,
        y: Double,
    ): PathBuilder = apply { commands.add(PathCommand.CubicTo(Vec2(c1x, c1y), Vec2(c2x, c2y), Vec2(x, y))) }

    /** Circular arc. */
    fun arcTo(
        center: Vec2,
        radius: Double,
        startAngle: Double,
        sweepAngle: Double,
    ): PathBuilder = apply { commands.add(PathCommand.ArcTo(center, radius, startAngle, sweepAngle)) }

    /** Appends a rectangle subpath. */
    fun rect(rect: Rect): PathBuilder = apply { commands.addAll(Path.rect(rect).commands) }

    /** Appends a rounded rectangle subpath. */
    fun roundedRect(
        rect: Rect,
        radius: Double,
    ): PathBuilder =
        apply {
            commands.addAll(Path.roundedRect(rect, radius, radius).commands)
        }

    /** Appends a circle subpath. */
    fun circle(
        center: Vec2,
        radius: Double,
    ): PathBuilder =
        apply {
            commands.addAll(Path.circle(center, radius).commands)
        }

    /** Closes the current subpath. */
    fun close(): PathBuilder = apply { commands.add(PathCommand.Close) }

    /** Number of commands so far. */
    fun commandCount(): Int = commands.size

    /** Builds the immutable path; the builder may keep being used afterwards. */
    fun build(): Path = Path(commands.toList())
}

/**
 * Splits a flattened path into dash segments: [pattern] alternates on/off
 * lengths starting with "on", [phase] shifts into the pattern. Returns open
 * subpaths as one path. An empty or all-zero pattern returns the input.
 */
fun Path.dashed(
    pattern: List<Double>,
    phase: Double = 0.0,
    tolerance: Double = 0.25,
): Path {
    if (pattern.isEmpty() || pattern.all { it <= 0.0 }) return this
    val flat = flatten(tolerance)
    val builder = PathBuilder()
    val cycle = pattern.sum()
    for (i in flat.subpaths.indices) {
        val pts = flat.subpaths[i]
        if (pts.size < 2) continue
        var patternIndex = 0
        var remainingInSegment = pattern[0]
        var on = true
        var phaseLeft = ((phase % cycle) + cycle) % cycle
        while (phaseLeft > 0.0) {
            val step = min(phaseLeft, remainingInSegment)
            remainingInSegment -= step
            phaseLeft -= step
            if (remainingInSegment <= 0.0) {
                patternIndex = (patternIndex + 1) % pattern.size
                remainingInSegment = pattern[patternIndex]
                on = patternIndex % 2 == 0
            }
        }
        val segments = if (flat.closed[i]) pts.size else pts.size - 1
        var penDown = false
        for (s in 0 until segments) {
            var a = pts[s]
            val b = pts[(s + 1) % pts.size]
            var segmentLeft = a.distanceTo(b)
            while (segmentLeft > 1e-9) {
                val step = min(segmentLeft, remainingInSegment)
                val t = if (a.distanceTo(b) == 0.0) 0.0 else step / a.distanceTo(b)
                val next = a.lerp(b, t)
                if (on) {
                    if (!penDown) {
                        builder.moveTo(a.x, a.y)
                        penDown = true
                    }
                    builder.lineTo(next.x, next.y)
                } else {
                    penDown = false
                }
                a = next
                segmentLeft -= step
                remainingInSegment -= step
                if (remainingInSegment <= 1e-9) {
                    patternIndex = (patternIndex + 1) % pattern.size
                    remainingInSegment = pattern[patternIndex]
                    on = patternIndex % 2 == 0
                    if (!on) penDown = false
                }
            }
        }
    }
    return builder.build()
}

/** Evaluates a cubic Bezier at [t]. */
fun cubicAt(
    p0: Vec2,
    p1: Vec2,
    p2: Vec2,
    p3: Vec2,
    t: Double,
): Vec2 {
    val u = 1.0 - t
    return p0 * (u * u * u) + p1 * (3.0 * u * u * t) +
        p2 * (3.0 * u * t * t) + p3 * (t * t * t)
}

/** Evaluates a quadratic Bezier at [t]. */
fun quadAt(
    p0: Vec2,
    p1: Vec2,
    p2: Vec2,
    t: Double,
): Vec2 {
    val u = 1.0 - t
    return p0 * (u * u) + p1 * (2.0 * u * t) + p2 * (t * t)
}

/** Approximate arc length of a cubic Bezier by sampling. */
fun cubicLength(
    p0: Vec2,
    p1: Vec2,
    p2: Vec2,
    p3: Vec2,
    samples: Int = 32,
): Double {
    var total = 0.0
    var prev = p0
    for (i in 1..samples) {
        val p = cubicAt(p0, p1, p2, p3, i.toDouble() / samples)
        total += prev.distanceTo(p)
        prev = p
    }
    return total
}

/** True when [value] is finite and the path has no NaN coordinates. */
fun Path.hasFiniteCoordinates(): Boolean {
    for (cmd in commands) {
        val points =
            when (cmd) {
                is PathCommand.MoveTo -> listOf(cmd.point)
                is PathCommand.LineTo -> listOf(cmd.point)
                is PathCommand.QuadTo -> listOf(cmd.control, cmd.end)
                is PathCommand.CubicTo -> listOf(cmd.control1, cmd.control2, cmd.end)
                is PathCommand.ArcTo -> listOf(cmd.center)
                PathCommand.Close -> emptyList()
            }
        if (points.any { !it.isFinite() }) return false
        if (cmd is PathCommand.ArcTo && (!cmd.radius.isFinite() || cmd.radius < 0.0)) return false
    }
    return true
}

/** Bounding box of the flattened geometry (tighter than [Path.bounds]). */
fun Path.tightBounds(tolerance: Double = 0.1): Rect = flatten(tolerance).bounds()

/** Distance from [point] to the nearest flattened segment. */
fun Path.distanceToPoint(
    point: Vec2,
    tolerance: Double = 0.25,
): Double {
    val flat = flatten(tolerance)
    var best = Double.POSITIVE_INFINITY
    for (i in flat.subpaths.indices) {
        val pts = flat.subpaths[i]
        if (pts.isEmpty()) continue
        if (pts.size == 1) {
            best = min(best, point.distanceTo(pts[0]))
            continue
        }
        val segments = if (flat.closed[i]) pts.size else pts.size - 1
        for (s in 0 until segments) {
            best = min(best, distanceToSegment(point, pts[s], pts[(s + 1) % pts.size]))
        }
    }
    return if (best == Double.POSITIVE_INFINITY) 0.0 else best
}

/** sqrt-based helper kept for stroke math callers. */
internal fun hypot2(
    x: Double,
    y: Double,
): Double = sqrt(x * x + y * y)
