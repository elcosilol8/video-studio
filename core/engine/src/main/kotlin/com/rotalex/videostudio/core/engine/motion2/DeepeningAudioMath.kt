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
 * Deepening for ideas 37/39/40/41/42: modulation dynamics + granular audio,
 * Delaunay/hull/truchet/maze/cellular math drawing, extra stick actions,
 * lathe/globe 3D, and codec bit-packing helpers.
 */

// ---------------------------------------------------------------------------
// Idea 40 deepening: modulation effects, dynamics, granular, WSOLA.
// ---------------------------------------------------------------------------

/** Chorus: modulated short delay mixed back (ensemble thickening). */
fun chorus(
    samples: DoubleArray,
    rateHz: Double = 0.8,
    depthMs: Double = 3.5,
    baseMs: Double = 14.0,
    mix: Double = 0.4,
    sampleRate: Int = 44100,
): DoubleArray {
    val out = DoubleArray(samples.size)
    for (i in samples.indices) {
        val t = i.toDouble() / sampleRate
        val delayMs = baseMs + depthMs * sin(TAU * rateHz * t)
        val delaySamples = delayMs / 1000.0 * sampleRate
        val delayed = sampleAt(samples, i - delaySamples)
        out[i] = samples[i] * (1.0 - mix * 0.5) + delayed * mix
    }
    return softClip(out)
}

/** Flanger: shorter modulated delay with feedback (jet sweep). */
fun flanger(
    samples: DoubleArray,
    rateHz: Double = 0.25,
    depthMs: Double = 1.6,
    baseMs: Double = 2.2,
    feedback: Double = 0.55,
    mix: Double = 0.5,
    sampleRate: Int = 44100,
): DoubleArray {
    val buffer = DoubleArray(samples.size)
    val out = DoubleArray(samples.size)
    for (i in samples.indices) {
        val t = i.toDouble() / sampleRate
        val delayMs = baseMs + depthMs * (0.5 + 0.5 * sin(TAU * rateHz * t))
        val delaySamples = delayMs / 1000.0 * sampleRate
        val delayed = sampleAt(buffer, i - delaySamples)
        buffer[i] = samples[i] + delayed * feedback
        out[i] = samples[i] * (1.0 - mix * 0.5) + delayed * mix
    }
    return softClip(out)
}

/** Phaser: cascade of allpass sections with swept coefficients. */
fun phaser(
    samples: DoubleArray,
    rateHz: Double = 0.4,
    stages: Int = 4,
    mix: Double = 0.55,
    sampleRate: Int = 44100,
): DoubleArray {
    val xHistory = DoubleArray(stages)
    val yHistory = DoubleArray(stages)
    val out = DoubleArray(samples.size)
    for (i in samples.indices) {
        val t = i.toDouble() / sampleRate
        val sweep = 0.5 + 0.5 * sin(TAU * rateHz * t)
        val freq = 220.0 * (18.0).pow(sweep)
        val tan = kotlin.math.tan(PI * freq / sampleRate)
        val coeff = (tan - 1.0) / (tan + 1.0)
        var value = samples[i]
        for (s in 0 until stages) {
            val y = coeff * value + xHistory[s] - coeff * yHistory[s]
            xHistory[s] = value
            yHistory[s] = y
            value = y
        }
        out[i] = samples[i] * (1.0 - mix * 0.5) + value * mix
    }
    return softClip(out)
}

private fun sampleAt(
    samples: DoubleArray,
    position: Double,
): Double {
    if (position < 0.0 || samples.isEmpty()) return 0.0
    val index = floor(position).toInt()
    if (index >= samples.size - 1) return samples.lastOrNull() ?: 0.0
    val frac = position - index
    return samples[index] * (1.0 - frac) + samples[index + 1] * frac
}

/** Feed-forward compressor with attack/release envelope follower. */
fun compressor(
    samples: DoubleArray,
    thresholdDb: Double = -18.0,
    ratio: Double = 4.0,
    attackSeconds: Double = 0.008,
    releaseSeconds: Double = 0.18,
    makeupDb: Double = 0.0,
    sampleRate: Int = 44100,
): DoubleArray {
    val attackCoeff = exp(-1.0 / (attackSeconds * sampleRate))
    val releaseCoeff = exp(-1.0 / (releaseSeconds * sampleRate))
    val makeup = 10.0.pow(makeupDb / 20.0)
    var envelope = 0.0
    val out = DoubleArray(samples.size)
    for (i in samples.indices) {
        val level = abs(samples[i])
        val coeff = if (level > envelope) attackCoeff else releaseCoeff
        envelope = coeff * envelope + (1.0 - coeff) * level
        val envDb = 20.0 * kotlin.math.log10(max(1e-9, envelope))
        val gainDb =
            if (envDb > thresholdDb) {
                (thresholdDb - envDb) * (1.0 - 1.0 / ratio)
            } else {
                0.0
            }
        out[i] = samples[i] * 10.0.pow(gainDb / 20.0) * makeup
    }
    return out
}

/** Lookahead-free peak limiter: fast compressor at high ratio + ceiling. */
fun limiter(
    samples: DoubleArray,
    ceilingDb: Double = -1.0,
    sampleRate: Int = 44100,
): DoubleArray {
    val ceiling = 10.0.pow(ceilingDb / 20.0)
    val compressed =
        compressor(
            samples,
            thresholdDb = ceilingDb,
            ratio = 20.0,
            attackSeconds = 0.001,
            releaseSeconds = 0.08,
            sampleRate = sampleRate,
        )
    return DoubleArray(compressed.size) { clamp(compressed[it], -ceiling, ceiling) }
}

/** Simple pitch shift by resampling + overlap-add grains (duration kept). */
fun pitchShift(
    samples: DoubleArray,
    semitones: Double,
    sampleRate: Int = 44100,
): DoubleArray {
    if (samples.isEmpty() || abs(semitones) < 1e-9) return samples.copyOf()
    val factor = 2.0.pow(semitones / 12.0)
    val grain = 2048
    val hop = grain / 2
    val out = DoubleArray(samples.size)
    val windowSum = DoubleArray(samples.size)
    var readPos = 0.0
    var writePos = 0
    while (writePos < samples.size) {
        for (i in 0 until grain) {
            val sourceIndex = readPos + i * factor
            val target = writePos + i
            if (target >= samples.size) break
            val window = 0.5 - 0.5 * cos(TAU * i / grain)
            out[target] += sampleAt(samples, sourceIndex) * window
            windowSum[target] += window
        }
        readPos += hop
        writePos += hop
    }
    for (i in out.indices) {
        if (windowSum[i] > 1e-6) out[i] /= windowSum[i]
    }
    return out
}

/** WSOLA-ish time stretch: overlap-add with correlation search. */
fun timeStretch(
    samples: DoubleArray,
    factor: Double,
    sampleRate: Int = 44100,
): DoubleArray {
    require(factor > 0.25) { "factor too small" }
    if (samples.isEmpty() || abs(factor - 1.0) < 1e-9) return samples.copyOf()
    val grain = 1024
    val synthHop = grain / 2
    val analysisHop = synthHop / factor
    val outLength = (samples.size * factor).toInt()
    val out = DoubleArray(outLength + grain)
    val windowSum = DoubleArray(out.size)
    var analysisPos = 0.0
    var synthPos = 0
    var previousTail: DoubleArray? = null
    while (synthPos < outLength && analysisPos < samples.size - grain) {
        var start = analysisPos.toInt()
        val tail = previousTail
        if (tail != null) {
            // Search +-128 samples for best correlation with previous tail.
            var bestScore = Double.NEGATIVE_INFINITY
            var bestStart = start
            val searchFrom = max(0, start - 128)
            val searchTo = min(samples.size - grain, start + 128)
            var candidate = searchFrom
            while (candidate <= searchTo) {
                var score = 0.0
                var step = 0
                while (step < synthHop) {
                    score += samples[candidate + step] * tail[step]
                    step += 4
                }
                if (score > bestScore) {
                    bestScore = score
                    bestStart = candidate
                }
                candidate += 4
            }
            start = bestStart
        }
        for (i in 0 until grain) {
            val window = 0.5 - 0.5 * cos(TAU * i / grain)
            out[synthPos + i] += samples[start + i] * window
            windowSum[synthPos + i] += window
        }
        previousTail = DoubleArray(synthHop) { samples[start + synthHop + it] }
        analysisPos += analysisHop
        synthPos += synthHop
    }
    val result = DoubleArray(outLength)
    for (i in 0 until outLength) {
        result[i] = if (windowSum[i] > 1e-6) out[i] / windowSum[i] else 0.0
    }
    return result
}

/** Granular cloud: seeded grains scattered from a source buffer. */
fun granularCloud(
    source: DoubleArray,
    durationSeconds: Double,
    grainMs: Double = 70.0,
    densityPerSecond: Double = 26.0,
    pitchSpreadSemitones: Double = 5.0,
    seed: Long = 43L,
    sampleRate: Int = 44100,
): DoubleArray {
    if (source.isEmpty()) return DoubleArray((durationSeconds * sampleRate).toInt())
    val out = DoubleArray(kotlin.math.round(durationSeconds * sampleRate).toInt())
    val rng = Rng(seed)
    val grainSamples = max(64, (grainMs / 1000.0 * sampleRate).toInt())
    val grainCount = (durationSeconds * densityPerSecond).toInt()
    repeat(grainCount) {
        val startOut = (rng.nextDouble() * max(1, out.size - grainSamples)).toInt()
        val startIn = rng.nextDouble() * max(1.0, (source.size - grainSamples).toDouble())
        val pitch = 2.0.pow((rng.nextDouble() * 2.0 - 1.0) * pitchSpreadSemitones / 12.0)
        val gain = 0.25 + rng.nextDouble() * 0.5
        for (i in 0 until grainSamples) {
            val window = sin(PI * i / grainSamples)
            out[startOut + i] += sampleAt(source, startIn + i * pitch) * window * gain
        }
    }
    return softClip(normalize(out, 0.85))
}

/** Simple 3-band EQ built from biquads (low shelf-ish, peak, high). */
fun threeBandEq(
    samples: DoubleArray,
    lowDb: Double,
    midDb: Double,
    highDb: Double,
    sampleRate: Int = 44100,
): DoubleArray {
    fun gain(db: Double): Double = 10.0.pow(db / 20.0)
    val low = Biquad.lowpass(220.0, 0.707, sampleRate).processAll(samples)
    val high = Biquad.highpass(3800.0, 0.707, sampleRate).processAll(samples)
    val midSource = DoubleArray(samples.size) { samples[it] - low[it] - high[it] }
    val out =
        DoubleArray(samples.size) {
            low[it] * gain(lowDb) + midSource[it] * gain(midDb) + high[it] * gain(highDb)
        }
    return softClip(out)
}

// ---------------------------------------------------------------------------
// Idea 41 deepening: Delaunay, hull, truchet, maze, cellular automaton.
// ---------------------------------------------------------------------------

/** Convex hull by monotone chain. */
fun convexHull(points: List<Vec2>): List<Vec2> {
    if (points.size <= 1) return points
    val sorted = points.distinct().sortedWith(compareBy({ it.x }, { it.y }))
    if (sorted.size <= 2) return sorted

    fun cross(
        o: Vec2,
        a: Vec2,
        b: Vec2,
    ): Double = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
    val lower = ArrayList<Vec2>()
    for (p in sorted) {
        while (lower.size >= 2 &&
            cross(lower[lower.size - 2], lower.last(), p) <= 0.0
        ) {
            lower.removeAt(lower.size - 1)
        }
        lower.add(p)
    }
    val upper = ArrayList<Vec2>()
    for (p in sorted.reversed()) {
        while (upper.size >= 2 &&
            cross(upper[upper.size - 2], upper.last(), p) <= 0.0
        ) {
            upper.removeAt(upper.size - 1)
        }
        upper.add(p)
    }
    lower.removeAt(lower.size - 1)
    upper.removeAt(upper.size - 1)
    return lower + upper
}

data class DelaunayTriangle(
    val a: Int,
    val b: Int,
    val c: Int,
)

/** Delaunay triangulation by Bowyer-Watson. */
object Delaunay {
    private data class Tri(
        val a: Vec2,
        val b: Vec2,
        val c: Vec2,
    )

    private fun circumcircleContains(
        tri: Tri,
        p: Vec2,
    ): Boolean {
        val ax = tri.a.x - p.x
        val ay = tri.a.y - p.y
        val bx = tri.b.x - p.x
        val by = tri.b.y - p.y
        val cx = tri.c.x - p.x
        val cy = tri.c.y - p.y
        val det =
            (ax * ax + ay * ay) * (bx * cy - cx * by) -
                (bx * bx + by * by) * (ax * cy - cx * ay) +
                (cx * cx + cy * cy) * (ax * by - bx * ay)
        val orientation =
            (tri.b.x - tri.a.x) * (tri.c.y - tri.a.y) -
                (tri.b.y - tri.a.y) * (tri.c.x - tri.a.x)
        return if (orientation > 0.0) det > 0.0 else det < 0.0
    }

    fun triangulate(points: List<Vec2>): List<DelaunayTriangle> {
        if (points.size < 3) return emptyList()
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val span = max(maxX - minX, maxY - minY) * 20.0 + 100.0
        val mid = Vec2((minX + maxX) / 2.0, (minY + maxY) / 2.0)
        val superTri =
            Tri(
                Vec2(mid.x - span, mid.y - span),
                Vec2(mid.x + span, mid.y - span),
                Vec2(mid.x, mid.y + span),
            )
        var triangles = listOf(superTri)
        for (point in points) {
            val bad = triangles.filter { circumcircleContains(it, point) }
            if (bad.isEmpty()) continue
            // Boundary edges: edges used once among bad triangles.
            val edgeCounts = HashMap<Pair<Vec2, Vec2>, Int>()
            val directed = HashMap<Pair<Vec2, Vec2>, Pair<Vec2, Vec2>>()
            for (tri in bad) {
                for (edge in listOf(tri.a to tri.b, tri.b to tri.c, tri.c to tri.a)) {
                    val key =
                        if (edge.first.x < edge.second.x ||
                            (edge.first.x == edge.second.x && edge.first.y < edge.second.y)
                        ) {
                            edge
                        } else {
                            edge.second to edge.first
                        }
                    edgeCounts[key] = (edgeCounts[key] ?: 0) + 1
                    directed[key] = edge
                }
            }
            val boundary =
                edgeCounts.entries
                    .filter { it.value == 1 }
                    .map { directed.getValue(it.key) }
            triangles = triangles.filter { it !in bad } +
                boundary.map { Tri(it.first, it.second, point) }
        }
        val index = points.withIndex().associate { it.value to it.index }
        return triangles
            .filter { it.a in index && it.b in index && it.c in index }
            .map { DelaunayTriangle(index.getValue(it.a), index.getValue(it.b), index.getValue(it.c)) }
    }

    fun frameAt(
        points: List<Vec2>,
        t: Double,
        fill: Boolean = true,
        palette: List<Rgba> = ChartStyle().palette,
    ): MotionFrame {
        val b = FrameBuilder()
        val triangles = triangulate(points)
        triangles.forEachIndexed { i, tri ->
            val local = Easing.OUT_CUBIC.apply(windowProgress(t, i * 0.012, 0.45))
            if (local <= 0.0) return@forEachIndexed
            val centroid = (points[tri.a] + points[tri.b] + points[tri.c]) / 3.0
            val scaled =
                listOf(tri.a, tri.b, tri.c).map {
                    centroid.lerpTo(points[it], local)
                }
            if (fill) {
                b.polygon(scaled, Paint(palette[i % palette.size].scaleAlpha(0.55)))
            }
            b.polyline(
                scaled,
                Paint(Rgba.WHITE.scaleAlpha(0.75), 1.4, false),
                closed = true,
            )
        }
        for (p in points) {
            b.circle(p, 3.2, Paint(Rgba.WHITE))
        }
        return b.build(t, "delaunay")
    }
}

/** Truchet tiles: seeded quarter-arc labyrinth that redraws by seed. */
object Truchet {
    fun frameAt(
        box: Rect2,
        cols: Int,
        rows: Int,
        t: Double,
        seed: Long = 47L,
        color: Rgba = Rgba.WHITE,
        accent: Rgba = Rgba.fromHex("#4CC9F0"),
    ): MotionFrame {
        val b = FrameBuilder()
        val tileW = box.width / cols
        val tileH = box.height / rows
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val index = (row * cols + col).toLong()
                val flipped = hash01(seed, index) < 0.5
                val delay = (row + col) * 0.028
                val local = Easing.OUT_CUBIC.apply(windowProgress(t, delay, 0.4))
                if (local <= 0.0) continue
                val x = box.left + col * tileW
                val y = box.top + row * tileH
                val paint =
                    Paint(
                        (if ((row + col) % 5 == 0) accent else color).scaleAlpha(0.92),
                        strokeWidth = min(tileW, tileH) * 0.16,
                        filled = false,
                    )
                val radius = tileW / 2.0 * local
                if (!flipped) {
                    b.add(
                        DrawCommand.Arc(
                            Vec2(x, y),
                            radius,
                            0.0,
                            PI / 2.0,
                            paint,
                        ),
                    )
                    b.add(
                        DrawCommand.Arc(
                            Vec2(x + tileW, y + tileH),
                            radius,
                            PI,
                            PI / 2.0,
                            paint,
                        ),
                    )
                } else {
                    b.add(
                        DrawCommand.Arc(
                            Vec2(x + tileW, y),
                            radius,
                            PI / 2.0,
                            PI / 2.0,
                            paint,
                        ),
                    )
                    b.add(
                        DrawCommand.Arc(
                            Vec2(x, y + tileH),
                            radius,
                            -PI / 2.0,
                            PI / 2.0,
                            paint,
                        ),
                    )
                }
            }
        }
        return b.build(t, "truchet")
    }
}

/** Perfect maze by recursive backtracker, solution path drawn on. */
class Maze(
    val cols: Int,
    val rows: Int,
    seed: Long = 53L,
) {
    // walls[cell] = [north, east, south, west]
    val walls: Array<BooleanArray> = Array(cols * rows) { BooleanArray(4) { true } }
    val solution: List<Int>

    init {
        val rng = Rng(seed)
        val visited = BooleanArray(cols * rows)
        val stack = ArrayList<Int>()
        var current = 0
        visited[current] = true
        val parent = IntArray(cols * rows) { -1 }
        while (true) {
            val neighbors = neighborsOf(current).filter { !visited[it.second] }
            if (neighbors.isEmpty()) {
                if (stack.isEmpty()) break
                current = stack.removeAt(stack.size - 1)
                continue
            }
            val (direction, next) = neighbors[rng.rangeInt(0, neighbors.size)]
            walls[current][direction] = false
            walls[next][(direction + 2) % 4] = false
            visited[next] = true
            parent[next] = current
            stack.add(current)
            current = next
        }
        val path = ArrayList<Int>()
        var node = cols * rows - 1
        while (node >= 0) {
            path.add(node)
            if (node == 0) break
            node = parent[node]
        }
        solution = path.reversed()
    }

    private fun neighborsOf(cell: Int): List<Pair<Int, Int>> {
        val col = cell % cols
        val row = cell / cols
        val out = ArrayList<Pair<Int, Int>>()
        if (row > 0) out.add(0 to cell - cols)
        if (col < cols - 1) out.add(1 to cell + 1)
        if (row < rows - 1) out.add(2 to cell + cols)
        if (col > 0) out.add(3 to cell - 1)
        return out
    }

    fun frameAt(
        box: Rect2,
        t: Double,
        wallColor: Rgba = Rgba.WHITE,
        pathColor: Rgba = Rgba.fromHex("#FFC300"),
    ): MotionFrame {
        val b = FrameBuilder()
        val cellW = box.width / cols
        val cellH = box.height / rows
        val build = windowProgress(t, 0.0, 1.1)
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val cell = row * cols + col
                if ((cell.toDouble() / (cols * rows)) > build) continue
                val x = box.left + col * cellW
                val y = box.top + row * cellH
                val paint = Paint(wallColor.scaleAlpha(0.92), 3.0, false)
                if (walls[cell][0]) b.line(Vec2(x, y), Vec2(x + cellW, y), paint)
                if (walls[cell][1]) {
                    b.line(Vec2(x + cellW, y), Vec2(x + cellW, y + cellH), paint)
                }
                if (walls[cell][2]) {
                    b.line(Vec2(x, y + cellH), Vec2(x + cellW, y + cellH), paint)
                }
                if (walls[cell][3]) b.line(Vec2(x, y), Vec2(x, y + cellH), paint)
            }
        }
        val solve = Easing.IN_OUT_CUBIC.apply(windowProgress(t, 1.15, 1.3))
        if (solve > 0.0 && solution.size >= 2) {
            val points =
                solution.map { cell ->
                    Vec2(
                        box.left + (cell % cols + 0.5) * cellW,
                        box.top + (cell / cols + 0.5) * cellH,
                    )
                }
            b.polyline(
                PathMath.prefix(points, solve),
                Paint(pathColor, 4.4, false),
            )
            val head = PathMath.pointAt(points, PathMath.length(points) * solve)
            b.circle(head, 6.0, Paint(pathColor))
        }
        return b.build(t, "maze")
    }
}

/** Elementary cellular automaton (rule 30/90/110...) as growing rows. */
object CellularAutomaton {
    fun generations(
        rule: Int,
        width: Int,
        count: Int,
        seed: Long = 59L,
    ): List<BooleanArray> {
        val rng = Rng(seed)
        var row = BooleanArray(width) { rng.nextDouble() < 0.32 }
        val out = ArrayList<BooleanArray>()
        repeat(count) {
            out.add(row.copyOf())
            val next = BooleanArray(width)
            for (i in 0 until width) {
                val left = row[(i - 1 + width) % width]
                val center = row[i]
                val right = row[(i + 1) % width]
                val index =
                    (if (left) 4 else 0) + (if (center) 2 else 0) +
                        (if (right) 1 else 0)
                next[i] = (rule shr index) and 1 == 1
            }
            row = next
        }
        return out
    }

    fun frameAt(
        box: Rect2,
        t: Double,
        rule: Int = 90,
        color: Rgba = Rgba.fromHex("#4CC9F0"),
    ): MotionFrame {
        val cols = 54
        val rows = 72
        val generations = generations(rule, cols, rows, seed = 59L)
        val cellW = box.width / cols
        val cellH = box.height / rows
        val visibleRows = (windowProgress(t, 0.0, 2.6) * rows).toInt()
        val b = FrameBuilder()
        for (r in 0 until min(rows, visibleRows + 1)) {
            for (c in 0 until cols) {
                if (!generations[r][c]) continue
                val age = 1.0 - r.toDouble() / rows
                b.rect(
                    Rect2(box.left + c * cellW, box.top + r * cellH, cellW - 0.6, cellH - 0.6),
                    Paint(color.scaleAlpha(0.35 + 0.65 * age)),
                )
            }
        }
        return b.build(t, "cellular-$rule")
    }
}

/** Escape-time fractal field (Julia) rendered as coarse alpha cells. */
object JuliaField {
    fun escapeIterations(
        z: Vec2,
        c: Vec2,
        maxIterations: Int,
    ): Int {
        var zx = z.x
        var zy = z.y
        var i = 0
        while (i < maxIterations && zx * zx + zy * zy < 4.0) {
            val nextX = zx * zx - zy * zy + c.x
            zy = 2.0 * zx * zy + c.y
            zx = nextX
            i++
        }
        return i
    }

    fun frameAt(
        box: Rect2,
        t: Double,
        cols: Int = 45,
        rows: Int = 72,
    ): MotionFrame {
        val angle = t * 0.22
        val c = Vec2(-0.745 + 0.16 * cos(angle), 0.113 + 0.16 * sin(angle))
        val cellW = box.width / cols
        val cellH = box.height / rows
        val ramp =
            ColorRamp(
                listOf(
                    0.0 to Rgba.fromHex("#0A1128"),
                    0.3 to Rgba.fromHex("#7209B7"),
                    0.55 to Rgba.fromHex("#F72585"),
                    0.8 to Rgba.fromHex("#FFC300"),
                    1.0 to Rgba.WHITE,
                ),
            )
        val b = FrameBuilder()
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val zx = lerp(-1.35, 1.35, col.toDouble() / (cols - 1))
                val zy = lerp(1.05, -1.05, row.toDouble() / (rows - 1))
                val iterations = escapeIterations(Vec2(zx, zy), c, 42)
                if (iterations >= 42) continue
                val f = iterations / 42.0
                b.rect(
                    Rect2(box.left + col * cellW, box.top + row * cellH, cellW + 0.4, cellH + 0.4),
                    Paint(ramp.colorAt(sqrt(f))),
                )
            }
        }
        return b.build(t, "julia")
    }
}

// ---------------------------------------------------------------------------
// Idea 37 deepening: lathe meshes + wireframe globe.
// ---------------------------------------------------------------------------

/** Surface of revolution from a 2D profile (vases, bottles, chess pieces). */
fun latheMesh(
    profile: List<Vec2>,
    segments: Int = 28,
): Mesh {
    require(profile.size >= 2) { "profile needs 2+ points" }
    val vertices = ArrayList<Vec3>()
    for ((radius, y) in profile) {
        for (s in 0 until segments) {
            val angle = TAU * s / segments
            vertices.add(Vec3(radius * cos(angle), y, radius * sin(angle)))
        }
    }
    val triangles = ArrayList<Triangle>()
    for (p in 0 until profile.size - 1) {
        for (s in 0 until segments) {
            val next = (s + 1) % segments
            val a = p * segments + s
            val bIndex = p * segments + next
            val c = (p + 1) * segments + next
            val d = (p + 1) * segments + s
            triangles.add(Triangle(a, bIndex, c))
            triangles.add(Triangle(a, c, d))
        }
    }
    return Mesh(vertices, triangles, name = "lathe")
}

object LatheProfiles {
    val VASE: List<Vec2> =
        listOf(
            Vec2(0.001, -1.0),
            Vec2(0.55, -1.0),
            Vec2(0.78, -0.72),
            Vec2(0.86, -0.25),
            Vec2(0.66, 0.28),
            Vec2(0.40, 0.58),
            Vec2(0.38, 0.86),
            Vec2(0.52, 1.0),
            Vec2(0.001, 1.0),
        )
    val BOTTLE: List<Vec2> =
        listOf(
            Vec2(0.001, -1.0),
            Vec2(0.62, -1.0),
            Vec2(0.68, -0.4),
            Vec2(0.68, 0.25),
            Vec2(0.30, 0.72),
            Vec2(0.26, 1.05),
            Vec2(0.34, 1.12),
            Vec2(0.001, 1.12),
        )
    val PAWN: List<Vec2> =
        listOf(
            Vec2(0.001, -1.0),
            Vec2(0.72, -1.0),
            Vec2(0.72, -0.86),
            Vec2(0.42, -0.62),
            Vec2(0.36, -0.05),
            Vec2(0.58, 0.12),
            Vec2(0.58, 0.30),
            Vec2(0.30, 0.44),
            Vec2(0.001, 0.44),
        )
}

/** Rotating wireframe globe with latitude/longitude and city dots. */
fun wireframeGlobeFrame(
    center: Vec2,
    radius: Double,
    t: Double,
    color: Rgba = Rgba.fromHex("#4CC9F0"),
    accent: Rgba = Rgba.fromHex("#FFC300"),
): MotionFrame {
    val b = FrameBuilder()
    val spin = t * 0.45
    b.circle(center, radius, Paint(color.scaleAlpha(0.10)))
    b.circle(
        center,
        radius,
        Paint(color.scaleAlpha(0.9), strokeWidth = 2.2, filled = false),
    )
    // Latitudes.
    for (latDeg in listOf(-60, -30, 0, 30, 60)) {
        val lat = latDeg * PI / 180.0
        val ringRadius = radius * cos(lat)
        val y = center.y - radius * sin(lat)
        b.add(
            DrawCommand.Ellipse(
                Vec2(center.x, y),
                ringRadius,
                ringRadius * 0.28,
                0.0,
                Paint(color.scaleAlpha(0.5), strokeWidth = 1.4, filled = false),
            ),
        )
    }
    // Longitudes as projected ellipses rotating.
    for (k in 0 until 6) {
        val phase = spin + k * PI / 6.0
        val width = abs(cos(phase)) * radius
        val front = sin(phase) >= 0.0
        b.add(
            DrawCommand.Ellipse(
                center,
                max(1.0, width),
                radius,
                0.0,
                Paint(
                    color.scaleAlpha(if (front) 0.75 else 0.22),
                    strokeWidth = 1.4,
                    filled = false,
                ),
            ),
        )
    }
    // City dots at fixed lat/lon, visible on the front hemisphere.
    val cities =
        listOf(
            -34.6 to -58.4,
            40.4 to -3.7,
            19.4 to -99.1,
            -33.4 to -70.6,
            4.7 to -74.1,
            -12.0 to -77.0,
            51.5 to -0.1,
            35.7 to 139.7,
        )
    for ((latDeg, lonDeg) in cities) {
        val lat = latDeg * PI / 180.0
        val lon = lonDeg * PI / 180.0 + spin
        val x = cos(lat) * sin(lon)
        val z = cos(lat) * cos(lon)
        val y = sin(lat)
        if (z <= 0.02) continue
        val pos = Vec2(center.x + x * radius, center.y - y * radius)
        val pulse = 0.7 + 0.3 * sin(t * 4.0 + latDeg)
        b.circle(pos, 4.2 * pulse, Paint(accent))
        b.circle(pos, 8.5 * pulse, Paint(accent.scaleAlpha(0.28)))
    }
    return b.build(t, "globe")
}

// ---------------------------------------------------------------------------
// Idea 42 deepening: dance, push-up, climb, throw.
// ---------------------------------------------------------------------------

object StickActions {
    /** Dance loop: side steps, arm waves, head bob (8-count at bpm). */
    fun dancePose(
        engine: StickFigureEngine,
        t: Double,
        centerX: Double,
        groundY: Double,
        bpm: Double = 112.0,
        height: Double = 180.0,
    ): StickSkeleton {
        val beat = t * bpm / 60.0
        val bounce = abs(sin(beat * PI)) * 10.0
        val sway = sin(beat * PI) * 16.0
        val base = engine.poseAt(t, centerX + sway * 0.4, groundY - bounce, Locomotion.IDLE)
        val armSwing = sin(beat * TAU) * 0.9
        val handL =
            base.shoulderL +
                Vec2(
                    -height * 0.30 + cos(armSwing) * height * 0.10,
                    -height * 0.34 + sin(armSwing) * height * 0.16,
                )
        val handR =
            base.shoulderR +
                Vec2(
                    height * 0.30 - cos(armSwing) * height * 0.10,
                    -height * 0.34 - sin(armSwing) * height * 0.16,
                )
        val elbowL =
            twoBoneIk(
                base.shoulderL,
                handL,
                height * 0.17,
                height * 0.16,
                bendSign = -1.0,
            )
        val elbowR =
            twoBoneIk(
                base.shoulderR,
                handR,
                height * 0.17,
                height * 0.16,
                bendSign = 1.0,
            )
        return base.copy(elbowL = elbowL, handL = handL, elbowR = elbowR, handR = handR)
    }

    fun danceFrame(
        engine: StickFigureEngine,
        t: Double,
        centerX: Double,
        groundY: Double,
    ): MotionFrame {
        val b = FrameBuilder()
        b.line(
            Vec2(centerX - 110.0, groundY),
            Vec2(centerX + 110.0, groundY),
            Paint(Rgba.WHITE.scaleAlpha(0.5), 3.0, false),
        )
        b.addAll(engine.renderPose(dancePose(engine, t, centerX, groundY), t).commands)
        // Music notes floating.
        for (i in 0 until 4) {
            val life = wrap01(t * 0.32 + i * 0.25)
            val x = centerX + (if (i % 2 == 0) -1.0 else 1.0) * (54.0 + life * 34.0)
            val y = groundY - 180.0 * 0.92 - life * 74.0
            b.text(
                "♪",
                Vec2(x, y),
                24.0 + life * 8.0,
                Paint(Rgba.fromHex("#FFC300").scaleAlpha(1.0 - life)),
            )
        }
        return b.build(t, "stick-dance")
    }

    /** Push-up cycle: body plank rotating around toes. */
    fun pushupPose(
        engine: StickFigureEngine,
        t: Double,
        centerX: Double,
        groundY: Double,
        height: Double = 180.0,
    ): StickSkeleton {
        val cycle = 0.5 + 0.5 * sin(t * TAU / 1.7 - PI / 2.0)
        val toeX = centerX + height * 0.52
        val handX = centerX - height * 0.34
        val shoulderY = groundY - lerp(height * 0.20, height * 0.42, cycle)
        val hipY = groundY - lerp(height * 0.16, height * 0.34, cycle)
        val shoulder = Vec2(handX + height * 0.06, shoulderY)
        val hip = Vec2(centerX + height * 0.10, hipY)
        val head = shoulder + Vec2(-height * 0.13, -height * 0.05)
        val hand = Vec2(handX, groundY)
        val elbow =
            Vec2(
                handX + height * 0.10 * (1.0 - cycle) + height * 0.02,
                (shoulderY + groundY) / 2.0,
            )
        val knee = hip.lerpTo(Vec2(toeX, groundY), 0.52) + Vec2(0.0, -height * 0.015)
        return StickSkeleton(
            headCenter = head,
            headRadius = height * 0.115,
            neck = shoulder + Vec2(-height * 0.03, 0.0),
            hip = hip,
            shoulderL = shoulder,
            shoulderR = shoulder + Vec2(6.0, 3.0),
            elbowL = elbow,
            elbowR = elbow + Vec2(8.0, 2.0),
            handL = hand,
            handR = hand + Vec2(14.0, 0.0),
            kneeL = knee,
            kneeR = knee + Vec2(8.0, 2.0),
            footL = Vec2(toeX, groundY),
            footR = Vec2(toeX + 12.0, groundY),
        )
    }

    /** Throw: wind-up, release, ball follows projectile physics. */
    fun throwFrame(
        engine: StickFigureEngine,
        t: Double,
        centerX: Double,
        groundY: Double,
    ): MotionFrame {
        val b = FrameBuilder()
        b.line(
            Vec2(centerX - 120.0, groundY),
            Vec2(centerX + 150.0, groundY),
            Paint(Rgba.WHITE.scaleAlpha(0.5), 3.0, false),
        )
        val cycle = wrap01(t / 2.6)
        val windup = windowProgress(cycle, 0.0, 0.34)
        val release = windowProgress(cycle, 0.34, 0.10)
        val base = engine.poseAt(t, centerX, groundY, Locomotion.IDLE)
        val height = 180.0
        val handTarget =
            when {
                release > 0.0 ->
                    base.shoulderR +
                        Vec2(
                            height * 0.42,
                            -height * 0.30 + release * height * 0.22,
                        )
                else ->
                    base.shoulderR +
                        Vec2(
                            lerp(height * 0.20, -height * 0.26, Easing.IN_OUT_CUBIC.apply(windup)),
                            lerp(height * 0.30, -height * 0.38, Easing.IN_OUT_CUBIC.apply(windup)),
                        )
            }
        val elbowR =
            twoBoneIk(
                base.shoulderR,
                handTarget,
                height * 0.17,
                height * 0.16,
                bendSign = 1.0,
            )
        val pose = base.copy(elbowR = elbowR, handR = handTarget)
        b.addAll(engine.renderPose(pose, t).commands)
        // Ball: in hand before release, projectile after.
        if (cycle < 0.44) {
            b.circle(handTarget, 11.0, Paint(Rgba.fromHex("#F72585")))
        } else {
            val flight = (cycle - 0.44) * 2.6
            val start = base.shoulderR + Vec2(height * 0.42, -height * 0.34)
            val vx = 165.0
            val vy = -235.0
            val gravity = 430.0
            val pos =
                Vec2(
                    start.x + vx * flight,
                    start.y + vy * flight + 0.5 * gravity * flight * flight,
                )
            if (pos.y < groundY) {
                for (ghost in 1..4) {
                    val ghostTime = max(0.0, flight - ghost * 0.045)
                    val ghostPos =
                        Vec2(
                            start.x + vx * ghostTime,
                            start.y + vy * ghostTime + 0.5 * gravity * ghostTime * ghostTime,
                        )
                    b.circle(
                        ghostPos,
                        11.0 - ghost * 1.6,
                        Paint(Rgba.fromHex("#F72585").scaleAlpha(0.30 - ghost * 0.055)),
                    )
                }
                b.circle(pos, 11.0, Paint(Rgba.fromHex("#F72585")))
            } else {
                // Bounce roll-out.
                val rollTime = flight - 1.25
                val rollX = start.x + vx * 1.25 + rollTime * 60.0
                b.circle(Vec2(rollX, groundY - 11.0), 11.0, Paint(Rgba.fromHex("#F72585")))
            }
        }
        return b.build(t, "stick-throw")
    }
}

// ---------------------------------------------------------------------------
// Idea 39 deepening: varint + RLE packing for the compact text form.
// ---------------------------------------------------------------------------

/** Unsigned LEB128 varint encode/decode. */
object Varint {
    fun encode(value: Long): ByteArray {
        require(value >= 0) { "unsigned only" }
        val out = ArrayList<Byte>()
        var remaining = value
        do {
            var byte = (remaining and 0x7F).toInt()
            remaining = remaining ushr 7
            if (remaining > 0) byte = byte or 0x80
            out.add(byte.toByte())
        } while (remaining > 0)
        return ByteArray(out.size) { out[it] }
    }

    fun decode(
        bytes: ByteArray,
        offset: Int = 0,
    ): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var index = offset
        while (index < bytes.size) {
            val byte = bytes[index].toInt() and 0xFF
            result = result or ((byte and 0x7F).toLong() shl shift)
            index++
            if (byte and 0x80 == 0) return result to index
            shift += 7
            require(shift < 64) { "varint too long" }
        }
        throw IllegalArgumentException("truncated varint")
    }

    fun zigzag(value: Int): Long = if (value >= 0) value.toLong() * 2 else -value.toLong() * 2 - 1

    fun unzigzag(value: Long): Int = if (value % 2L == 0L) (value / 2).toInt() else (-(value + 1) / 2).toInt()
}

/** Run-length encoding for quantized coefficient index streams. */
object Rle {
    fun encode(values: IntArray): IntArray {
        if (values.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>()
        var runValue = values[0]
        var runLength = 1
        for (i in 1 until values.size) {
            if (values[i] == runValue && runLength < 255) {
                runLength++
            } else {
                out.add(runLength)
                out.add(runValue)
                runValue = values[i]
                runLength = 1
            }
        }
        out.add(runLength)
        out.add(runValue)
        return out.toIntArray()
    }

    fun decode(encoded: IntArray): IntArray {
        require(encoded.size % 2 == 0) { "RLE stream must be pairs" }
        val out = ArrayList<Int>()
        var i = 0
        while (i < encoded.size) {
            repeat(encoded[i]) { out.add(encoded[i + 1]) }
            i += 2
        }
        return out.toIntArray()
    }
}
