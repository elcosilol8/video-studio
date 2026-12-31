package com.rotalex.videostudio.core.engine.lottie

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One flattened polyline point with its cumulative arc length. */
public data class FlatPoint(
    public val x: Double,
    public val y: Double,
    public val distance: Double,
)

/**
 * Flattens a bezier path into a polyline by adaptive subdivision: a segment
 * is split until both control points sit within [tolerance] of the chord.
 * Deterministic — same path and tolerance always yield the same points.
 */
public fun flattenPath(
    path: BezierPath,
    tolerance: Double = 0.25,
): List<FlatPoint> {
    require(tolerance > 0.0) { "tolerance must be positive" }
    if (path.vertices.isEmpty()) return emptyList()
    val points = ArrayList<Pair<Double, Double>>()
    points.add(path.vertices.first())
    for (segment in 0 until path.segmentCount) {
        val p0 = path.vertices[segment]
        val next = (segment + 1) % path.vertices.size
        val p3 = path.vertices[next]
        val p1 =
            (p0.first + path.outTangents[segment].first) to
                (p0.second + path.outTangents[segment].second)
        val p2 =
            (p3.first + path.inTangents[next].first) to
                (p3.second + path.inTangents[next].second)
        subdivide(p0, p1, p2, p3, tolerance, 0, points)
    }
    if (path.closed && points.size > 1 && points.last() != points.first()) {
        points.add(points.first())
    }
    val result = ArrayList<FlatPoint>(points.size)
    var distance = 0.0
    for (i in points.indices) {
        if (i > 0) {
            val dx = points[i].first - points[i - 1].first
            val dy = points[i].second - points[i - 1].second
            distance += sqrt(dx * dx + dy * dy)
        }
        result.add(FlatPoint(points[i].first, points[i].second, distance))
    }
    return result
}

private fun subdivide(
    p0: Pair<Double, Double>,
    p1: Pair<Double, Double>,
    p2: Pair<Double, Double>,
    p3: Pair<Double, Double>,
    tolerance: Double,
    depth: Int,
    out: MutableList<Pair<Double, Double>>,
) {
    if (depth >= 24 || isFlat(p0, p1, p2, p3, tolerance)) {
        out.add(p3)
        return
    }
    val p01 = midpoint(p0, p1)
    val p12 = midpoint(p1, p2)
    val p23 = midpoint(p2, p3)
    val p012 = midpoint(p01, p12)
    val p123 = midpoint(p12, p23)
    val mid = midpoint(p012, p123)
    subdivide(p0, p01, p012, mid, tolerance, depth + 1, out)
    subdivide(mid, p123, p23, p3, tolerance, depth + 1, out)
}

private fun midpoint(
    a: Pair<Double, Double>,
    b: Pair<Double, Double>,
): Pair<Double, Double> = ((a.first + b.first) / 2.0) to ((a.second + b.second) / 2.0)

private fun isFlat(
    p0: Pair<Double, Double>,
    p1: Pair<Double, Double>,
    p2: Pair<Double, Double>,
    p3: Pair<Double, Double>,
    tolerance: Double,
): Boolean {
    val dx = p3.first - p0.first
    val dy = p3.second - p0.second
    val chord = sqrt(dx * dx + dy * dy)
    if (chord < 1e-12) {
        return distance(p0, p1) <= tolerance && distance(p0, p2) <= tolerance
    }

    fun deviation(p: Pair<Double, Double>): Double = abs(dy * p.first - dx * p.second + p3.first * p0.second - p3.second * p0.first) / chord
    return deviation(p1) <= tolerance && deviation(p2) <= tolerance
}

private fun distance(
    a: Pair<Double, Double>,
    b: Pair<Double, Double>,
): Double {
    val dx = a.first - b.first
    val dy = a.second - b.second
    return sqrt(dx * dx + dy * dy)
}

/** Approximate arc length of [path] via flattening. */
public fun pathLength(
    path: BezierPath,
    tolerance: Double = 0.25,
): Double = flattenPath(path, tolerance).lastOrNull()?.distance ?: 0.0

/** Point at normalised arc-length position [t] (0..1) along [path]. */
public fun pointAtLengthFraction(
    path: BezierPath,
    t: Double,
): Pair<Double, Double> {
    val flat = flattenPath(path)
    if (flat.isEmpty()) return 0.0 to 0.0
    val total = flat.last().distance
    if (total <= 0.0) return flat.first().x to flat.first().y
    val target = t.coerceIn(0.0, 1.0) * total
    var index = 1
    while (index < flat.size - 1 && flat[index].distance < target) index++
    val a = flat[index - 1]
    val b = flat[index]
    val span = b.distance - a.distance
    val local = if (span <= 0.0) 0.0 else (target - a.distance) / span
    return (a.x + (b.x - a.x) * local) to (a.y + (b.y - a.y) * local)
}

/**
 * Trim-paths operator: keeps the arc-length window [start, end] (fractions,
 * rotated by [offset] turns). Returns an open polyline-as-path; wrap-around
 * windows (start > end after offset) produce the union as one path with a
 * jump, matching how players render a single trimmed stroke.
 */
public fun trimPath(
    path: BezierPath,
    start: Double,
    end: Double,
    offset: Double = 0.0,
): BezierPath {
    val flat = flattenPath(path, 0.1)
    if (flat.size < 2) return path
    val total = flat.last().distance
    if (total <= 0.0) return BezierPath.EMPTY
    var windowStart = (start + offset) % 1.0
    var windowEnd = (end + offset) % 1.0
    if (windowStart < 0) windowStart += 1.0
    if (windowEnd < 0) windowEnd += 1.0
    if (abs(end - start) >= 1.0) return path
    val kept = ArrayList<Pair<Double, Double>>()

    fun collect(
        fromFraction: Double,
        toFraction: Double,
    ) {
        val from = fromFraction * total
        val to = toFraction * total
        kept.add(pointAtDistance(flat, from))
        for (point in flat) {
            if (point.distance > from && point.distance < to) kept.add(point.x to point.y)
        }
        kept.add(pointAtDistance(flat, to))
    }
    if (windowStart <= windowEnd) {
        collect(windowStart, windowEnd)
    } else {
        collect(windowStart, 1.0)
        collect(0.0, windowEnd)
    }
    if (kept.size < 2) return BezierPath.EMPTY
    val zero = 0.0 to 0.0
    return BezierPath(kept, List(kept.size) { zero }, List(kept.size) { zero }, false)
}

private fun pointAtDistance(
    flat: List<FlatPoint>,
    target: Double,
): Pair<Double, Double> {
    if (target <= 0.0) return flat.first().x to flat.first().y
    if (target >= flat.last().distance) return flat.last().x to flat.last().y
    var low = 0
    var high = flat.size - 1
    while (low < high) {
        val mid = (low + high) ushr 1
        if (flat[mid].distance < target) low = mid + 1 else high = mid
    }
    val b = flat[low]
    val a = flat[max(0, low - 1)]
    val span = b.distance - a.distance
    val local = if (span <= 0.0) 0.0 else (target - a.distance) / span
    return (a.x + (b.x - a.x) * local) to (a.y + (b.y - a.y) * local)
}

/**
 * Rounded-corners operator: replaces each sharp vertex of a polygonal path
 * with a quadratic arc of the given [radius], clamped to half the shorter
 * adjacent edge. Curved vertices (non-zero tangents) pass through.
 */
public fun roundCorners(
    path: BezierPath,
    radius: Double,
): BezierPath {
    if (radius <= 0.0 || path.vertices.size < 3) return path
    val count = path.vertices.size
    val vertices = ArrayList<Pair<Double, Double>>()
    val inTangents = ArrayList<Pair<Double, Double>>()
    val outTangents = ArrayList<Pair<Double, Double>>()
    val zero = 0.0 to 0.0
    for (i in 0 until count) {
        val vertex = path.vertices[i]
        val curved = path.inTangents[i] != zero || path.outTangents[i] != zero
        if (curved || (!path.closed && (i == 0 || i == count - 1))) {
            vertices.add(vertex)
            inTangents.add(path.inTangents[i])
            outTangents.add(path.outTangents[i])
            continue
        }
        val prev = path.vertices[(i - 1 + count) % count]
        val next = path.vertices[(i + 1) % count]
        val toPrev = (prev.first - vertex.first) to (prev.second - vertex.second)
        val toNext = (next.first - vertex.first) to (next.second - vertex.second)
        val lenPrev = sqrt(toPrev.first * toPrev.first + toPrev.second * toPrev.second)
        val lenNext = sqrt(toNext.first * toNext.first + toNext.second * toNext.second)
        if (lenPrev < 1e-9 || lenNext < 1e-9) {
            vertices.add(vertex)
            inTangents.add(zero)
            outTangents.add(zero)
            continue
        }
        val cut = min(radius, min(lenPrev, lenNext) / 2.0)
        val start =
            (vertex.first + toPrev.first / lenPrev * cut) to
                (vertex.second + toPrev.second / lenPrev * cut)
        val end =
            (vertex.first + toNext.first / lenNext * cut) to
                (vertex.second + toNext.second / lenNext * cut)
        // Quadratic arc start->vertex->end expressed as cubic (2/3 rule).
        vertices.add(start)
        inTangents.add(zero)
        outTangents.add(((vertex.first - start.first) * 2.0 / 3.0) to ((vertex.second - start.second) * 2.0 / 3.0))
        vertices.add(end)
        inTangents.add(((vertex.first - end.first) * 2.0 / 3.0) to ((vertex.second - end.second) * 2.0 / 3.0))
        outTangents.add(zero)
    }
    return BezierPath(vertices, inTangents, outTangents, path.closed)
}

/** Signed area of the flattened path (positive = counter-clockwise in y-up). */
public fun pathSignedArea(path: BezierPath): Double {
    val flat = flattenPath(path, 0.5)
    var area = 0.0
    for (i in flat.indices) {
        val a = flat[i]
        val b = flat[(i + 1) % flat.size]
        area += a.x * b.y - b.x * a.y
    }
    return area / 2.0
}

/** Even-odd point-in-path test over the flattened outline. */
public fun pathContainsPoint(
    path: BezierPath,
    x: Double,
    y: Double,
): Boolean {
    val flat = flattenPath(path, 0.5)
    if (flat.size < 3) return false
    var inside = false
    var j = flat.size - 1
    for (i in flat.indices) {
        val a = flat[i]
        val b = flat[j]
        if ((a.y > y) != (b.y > y)) {
            val xAtY = a.x + (y - a.y) / (b.y - a.y) * (b.x - a.x)
            if (x < xAtY) inside = !inside
        }
        j = i
    }
    return inside
}

/** Transforms every vertex/tangent of [path] by [matrix]. */
public fun BezierPath.transformed(matrix: Affine2D): BezierPath =
    BezierPath(
        vertices = vertices.map { matrix.transformPoint(it.first, it.second) },
        inTangents = inTangents.map { matrix.transformVector(it.first, it.second) },
        outTangents = outTangents.map { matrix.transformVector(it.first, it.second) },
        closed = closed,
    )

/** Bounds of the flattened path: [minX, minY, maxX, maxY]. */
public fun pathFlatBounds(path: BezierPath): DoubleArray {
    val flat = flattenPath(path, 0.5)
    if (flat.isEmpty()) return doubleArrayOf(0.0, 0.0, 0.0, 0.0)
    var minX = flat[0].x
    var minY = flat[0].y
    var maxX = flat[0].x
    var maxY = flat[0].y
    for (point in flat) {
        minX = min(minX, point.x)
        minY = min(minY, point.y)
        maxX = max(maxX, point.x)
        maxY = max(maxY, point.y)
    }
    return doubleArrayOf(minX, minY, maxX, maxY)
}

/**
 * Dash segmentation: splits the flattened path into visible sub-polylines
 * for a repeating [pattern] (dash, gap, dash, gap...) shifted by [offset].
 * Odd-length patterns repeat with doubled period, per SVG rules.
 */
public fun dashSegments(
    path: BezierPath,
    pattern: List<Double>,
    offset: Double = 0.0,
): List<List<Pair<Double, Double>>> {
    val flat = flattenPath(path, 0.1)
    if (flat.size < 2) return emptyList()
    val cleaned = pattern.filter { it > 0.0 }
    if (cleaned.isEmpty()) return listOf(flat.map { it.x to it.y })
    val cycle = if (cleaned.size % 2 == 1) cleaned + cleaned else cleaned
    val period = cycle.sum()
    if (period <= 0.0) return listOf(flat.map { it.x to it.y })
    val segments = ArrayList<List<Pair<Double, Double>>>()
    var current = ArrayList<Pair<Double, Double>>()
    var position = ((offset % period) + period) % period
    var cycleIndex = 0
    while (position >= cycle[cycleIndex]) {
        position -= cycle[cycleIndex]
        cycleIndex = (cycleIndex + 1) % cycle.size
    }
    var remainingInRun = cycle[cycleIndex] - position
    var drawing = cycleIndex % 2 == 0
    var travelled = 0.0
    val total = flat.last().distance
    if (drawing) current.add(flat.first().x to flat.first().y)
    while (travelled < total) {
        val step = min(remainingInRun, total - travelled)
        travelled += step
        remainingInRun -= step
        val point = pointAtDistance(flat, travelled)
        if (drawing) current.add(point)
        if (remainingInRun <= 1e-9 && travelled < total) {
            if (drawing && current.size >= 2) segments.add(current)
            current = ArrayList()
            cycleIndex = (cycleIndex + 1) % cycle.size
            drawing = cycleIndex % 2 == 0
            remainingInRun = cycle[cycleIndex]
            if (drawing) current.add(point)
        }
    }
    if (drawing && current.size >= 2) segments.add(current)
    return segments
}
