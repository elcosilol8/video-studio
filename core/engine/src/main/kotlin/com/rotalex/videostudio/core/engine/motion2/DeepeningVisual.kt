package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deepening engines inside ideas 11-36: treemap/sankey/scatter/candlestick
 * data views, mosaic + page-curl transitions, neon/CRT surface effects,
 * smoke/spark/ribbon particles, countdown and quote typography.
 * Same contract: pure seek(t), seeded, renderer-agnostic commands.
 */

/** Squarified treemap layout (Bruls/Huizing/van Wijk), animated reveal. */
object Treemap {
    data class Cell(
        val datum: Datum,
        val rect: Rect2,
        val index: Int,
    )

    fun layout(
        data: List<Datum>,
        box: Rect2,
    ): List<Cell> {
        val positive = data.withIndex().filter { it.value.value > 0.0 }
        if (positive.isEmpty()) return emptyList()
        val total = positive.sumOf { it.value.value }
        val sorted = positive.sortedByDescending { it.value.value }
        val cells = ArrayList<Cell>()
        var remaining = box
        var remainingValue = total
        var i = 0
        while (i < sorted.size) {
            // Build a row along the short side with improving aspect ratios.
            val row = ArrayList<IndexedValue<Datum>>()
            var rowValue = 0.0

            fun worstAspect(
                candidateValue: Double,
                candidate: List<IndexedValue<Datum>>,
            ): Double {
                if (candidate.isEmpty() || candidateValue <= 0.0) return Double.MAX_VALUE
                val side = min(remaining.width, remaining.height)
                val rowThickness =
                    candidateValue / remainingValue *
                        (remaining.width * remaining.height) / side
                var worst = 0.0
                for (item in candidate) {
                    val itemLength = item.value.value / candidateValue * side
                    val aspect = max(rowThickness / itemLength, itemLength / rowThickness)
                    worst = max(worst, aspect)
                }
                return worst
            }
            while (i < sorted.size) {
                val candidate = row + sorted[i]
                val candidateValue = rowValue + sorted[i].value.value
                if (row.isEmpty() ||
                    worstAspect(candidateValue, candidate) <= worstAspect(rowValue, row)
                ) {
                    row.add(sorted[i])
                    rowValue = candidateValue
                    i++
                } else {
                    break
                }
            }
            val horizontal = remaining.width >= remaining.height
            val rowFraction = rowValue / remainingValue
            if (horizontal) {
                val rowWidth = remaining.width * rowFraction
                var y = remaining.top
                for (item in row) {
                    val h = remaining.height * item.value.value / rowValue
                    cells.add(
                        Cell(item.value, Rect2(remaining.left, y, rowWidth, h), item.index),
                    )
                    y += h
                }
                remaining =
                    Rect2(
                        remaining.left + rowWidth,
                        remaining.top,
                        remaining.width - rowWidth,
                        remaining.height,
                    )
            } else {
                val rowHeight = remaining.height * rowFraction
                var x = remaining.left
                for (item in row) {
                    val w = remaining.width * item.value.value / rowValue
                    cells.add(
                        Cell(item.value, Rect2(x, remaining.top, w, rowHeight), item.index),
                    )
                    x += w
                }
                remaining =
                    Rect2(
                        remaining.left,
                        remaining.top + rowHeight,
                        remaining.width,
                        remaining.height - rowHeight,
                    )
            }
            remainingValue -= rowValue
            if (remainingValue <= 0.0) break
        }
        return cells
    }

    fun frameAt(
        data: List<Datum>,
        box: Rect2,
        t: Double,
        style: ChartStyle = ChartStyle(),
    ): MotionFrame {
        val b = FrameBuilder()
        val cells = layout(data, box)
        cells.forEachIndexed { order, cell ->
            val local = Easing.OUT_BACK.apply(windowProgress(t, order * 0.07, 0.55))
            if (local <= 0.0) return@forEachIndexed
            val rect =
                Rect2(
                    cell.rect.center.x - cell.rect.width * local / 2.0 + 1.5,
                    cell.rect.center.y - cell.rect.height * local / 2.0 + 1.5,
                    max(0.0, cell.rect.width * local - 3.0),
                    max(0.0, cell.rect.height * local - 3.0),
                )
            val color = style.colorFor(cell.index, cell.datum)
            b.rect(rect, Paint(color.scaleAlpha(0.88)), cornerRadius = 5.0)
            if (rect.width > 52.0 && rect.height > 34.0 && local > 0.75) {
                b.text(
                    cell.datum.label,
                    Vec2(rect.left + 8.0, rect.top + 20.0),
                    14.0,
                    Paint(Rgba.WHITE),
                    bold = true,
                )
                b.text(
                    formatCompact(cell.datum.value),
                    Vec2(rect.left + 8.0, rect.top + 38.0),
                    13.0,
                    Paint(Rgba.WHITE.scaleAlpha(0.85)),
                )
            }
        }
        return b.build(t, "treemap")
    }
}

/** Sankey flow: sources -> targets with bezier ribbons, animated flow dots. */
data class SankeyFlow(
    val from: String,
    val to: String,
    val value: Double,
)

class SankeyEngine(
    private val flows: List<SankeyFlow>,
    private val box: Rect2,
    private val style: ChartStyle = ChartStyle(),
) {
    private val sources: List<String> = flows.map { it.from }.distinct()
    private val targets: List<String> = flows.map { it.to }.distinct()

    private fun nodeRects(
        names: List<String>,
        totals: Map<String, Double>,
        x: Double,
        width: Double,
    ): Map<String, Rect2> {
        val total = max(1e-9, totals.values.sum())
        val gap = 12.0
        val available = box.height - gap * max(0, names.size - 1)
        var y = box.top
        val out = LinkedHashMap<String, Rect2>()
        for (name in names) {
            val h = available * (totals[name] ?: 0.0) / total
            out[name] = Rect2(x, y, width, max(8.0, h))
            y += h + gap
        }
        return out
    }

    fun frameAt(t: Double): MotionFrame {
        val sourceTotals =
            sources.associateWith { s ->
                flows.filter { it.from == s }.sumOf { it.value }
            }
        val targetTotals =
            targets.associateWith { s ->
                flows.filter { it.to == s }.sumOf { it.value }
            }
        val nodeW = 16.0
        val sourceRects = nodeRects(sources, sourceTotals, box.left + 56.0, nodeW)
        val targetRects = nodeRects(targets, targetTotals, box.right - 56.0 - nodeW, nodeW)
        val sourceCursor = sources.associateWith { sourceRects.getValue(it).top }.toMutableMap()
        val targetCursor = targets.associateWith { targetRects.getValue(it).top }.toMutableMap()
        val totalFlow = max(1e-9, flows.sumOf { it.value })
        val b = FrameBuilder()
        flows.forEachIndexed { index, flow ->
            val sourceRect = sourceRects.getValue(flow.from)
            val targetRect = targetRects.getValue(flow.to)
            val sourceH = sourceRect.height * flow.value / max(1e-9, sourceTotals.getValue(flow.from))
            val targetH = targetRect.height * flow.value / max(1e-9, targetTotals.getValue(flow.to))
            val y0 = sourceCursor.getValue(flow.from)
            val y1 = targetCursor.getValue(flow.to)
            sourceCursor[flow.from] = y0 + sourceH
            targetCursor[flow.to] = y1 + targetH
            val reveal = Easing.IN_OUT_CUBIC.apply(windowProgress(t, index * 0.10, 0.9))
            if (reveal <= 0.0) return@forEachIndexed
            val x0 = sourceRect.right
            val x1 = targetRect.left
            val midX = (x0 + x1) / 2.0
            val topCurve =
                CubicBezier(
                    Vec2(x0, y0),
                    Vec2(midX, y0),
                    Vec2(midX, y1),
                    Vec2(x1, y1),
                )
            val bottomCurve =
                CubicBezier(
                    Vec2(x1, y1 + targetH),
                    Vec2(midX, y1 + targetH),
                    Vec2(midX, y0 + sourceH),
                    Vec2(x0, y0 + sourceH),
                )
            val polygon = topCurve.sampleByArcLength(36) + bottomCurve.sampleByArcLength(36)
            val color = style.colorFor(sources.indexOf(flow.from))
            b.clip(Rect2(box.left, box.top, box.width * reveal, box.height).corners())
            b.polygon(polygon, Paint(color.scaleAlpha(0.42)))
            b.restore()
            // Flow dots traveling the ribbon centerline.
            val centerCurve =
                CubicBezier(
                    Vec2(x0, y0 + sourceH / 2.0),
                    Vec2(midX, y0 + sourceH / 2.0),
                    Vec2(midX, y1 + targetH / 2.0),
                    Vec2(x1, y1 + targetH / 2.0),
                )
            val dots = max(1, (flow.value / totalFlow * 14).toInt())
            for (d in 0 until dots) {
                val f = wrap01(t * 0.22 + d.toDouble() / dots + index * 0.13)
                if (f > reveal) continue
                val pos = centerCurve.point(f)
                b.circle(pos, 2.6, Paint(color.scaleAlpha(0.95)))
            }
        }
        for ((name, rect) in sourceRects) {
            b.rect(rect, Paint(style.colorFor(sources.indexOf(name))), cornerRadius = 3.0)
            b.text(
                name,
                Vec2(rect.left - name.length * 7.2 - 8.0, rect.center.y + 5.0),
                13.0,
                Paint(style.labelColor),
                bold = true,
            )
        }
        for ((name, rect) in targetRects) {
            b.rect(rect, Paint(Rgba(1.0, 1.0, 1.0, 0.75)), cornerRadius = 3.0)
            b.text(
                name,
                Vec2(rect.right + 8.0, rect.center.y + 5.0),
                13.0,
                Paint(style.labelColor),
                bold = true,
            )
        }
        return b.build(t, "sankey")
    }
}

/** Animated scatter/bubble chart with quadrant guides and trend line. */
data class ScatterPoint(
    val x: Double,
    val y: Double,
    val size: Double = 1.0,
    val label: String = "",
)

class ScatterEngine(
    private val points: List<ScatterPoint>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
) {
    private val xMin = points.minOfOrNull { it.x } ?: 0.0
    private val xMax = points.maxOfOrNull { it.x } ?: 1.0
    private val yMin = points.minOfOrNull { it.y } ?: 0.0
    private val yMax = points.maxOfOrNull { it.y } ?: 1.0

    fun toScreen(p: ScatterPoint): Vec2 =
        Vec2(
            plot.left + inverseLerp(xMin, xMax, p.x) * plot.width,
            plot.bottom - inverseLerp(yMin, yMax, p.y) * plot.height,
        )

    /** Least-squares trend (slope, intercept) in data space. */
    fun trend(): Pair<Double, Double> {
        if (points.size < 2) return 0.0 to (points.firstOrNull()?.y ?: 0.0)
        val meanX = points.map { it.x }.average()
        val meanY = points.map { it.y }.average()
        var num = 0.0
        var den = 0.0
        for (p in points) {
            num += (p.x - meanX) * (p.y - meanY)
            den += (p.x - meanX) * (p.x - meanX)
        }
        val slope = if (abs(den) < 1e-12) 0.0 else num / den
        return slope to (meanY - slope * meanX)
    }

    fun correlation(): Double {
        if (points.size < 2) return 0.0
        val meanX = points.map { it.x }.average()
        val meanY = points.map { it.y }.average()
        var num = 0.0
        var denX = 0.0
        var denY = 0.0
        for (p in points) {
            num += (p.x - meanX) * (p.y - meanY)
            denX += (p.x - meanX) * (p.x - meanX)
            denY += (p.y - meanY) * (p.y - meanY)
        }
        val den = sqrt(denX * denY)
        return if (den < 1e-12) 0.0 else clamp(num / den, -1.0, 1.0)
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (tick in niceTicks(xMin, xMax, 4)) {
            val x = plot.left + inverseLerp(xMin, xMax, tick) * plot.width
            b.line(Vec2(x, plot.top), Vec2(x, plot.bottom), Paint(style.gridColor, 1.0, false))
            b.text(
                formatCompact(tick),
                Vec2(x - 10.0, plot.bottom + 17.0),
                11.0,
                Paint(style.labelColor),
            )
        }
        for (tick in niceTicks(yMin, yMax, 4)) {
            val y = plot.bottom - inverseLerp(yMin, yMax, tick) * plot.height
            b.line(Vec2(plot.left, y), Vec2(plot.right, y), Paint(style.gridColor, 1.0, false))
            b.text(
                formatCompact(tick),
                Vec2(plot.left - 34.0, y + 4.0),
                11.0,
                Paint(style.labelColor),
            )
        }
        // Trend line draws on.
        val (slope, intercept) = trend()
        val trendReveal = Easing.IN_OUT_CUBIC.apply(windowProgress(t, 0.55, 0.8))
        if (trendReveal > 0.0) {
            val from = toScreen(ScatterPoint(xMin, slope * xMin + intercept))
            val to = toScreen(ScatterPoint(xMax, slope * xMax + intercept))
            b.clip(plot.corners())
            b.line(
                from,
                from.lerpTo(to, trendReveal),
                Paint(Rgba.fromHex("#FFC300").scaleAlpha(0.85), 2.4, false),
            )
            b.restore()
        }
        points.forEachIndexed { i, p ->
            val local = t - i * 0.045
            if (local < 0.0) return@forEachIndexed
            val pop = SpringSpec.BOUNCY.valueAt(local, 0.0, 1.0)
            val center = toScreen(p)
            val radius = (5.0 + p.size * 7.0) * pop
            val color = style.colorFor(i)
            b.circle(center, radius, Paint(color.scaleAlpha(0.55)))
            b.circle(
                center,
                radius,
                Paint(color, strokeWidth = 1.8, filled = false),
            )
            if (p.label.isNotEmpty() && pop > 0.85) {
                b.text(
                    p.label,
                    center + Vec2(radius + 4.0, 4.0),
                    12.0,
                    Paint(style.labelColor),
                )
            }
        }
        return b.build(t, "scatter")
    }
}

data class Candle(
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
)

/** Candlestick chart with moving average overlay. */
class CandlestickEngine(
    private val candles: List<Candle>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
    private val maWindow: Int = 4,
) {
    fun movingAverage(): List<Double?> =
        candles.indices.map { i ->
            if (i + 1 < maWindow) {
                null
            } else {
                candles.subList(i + 1 - maWindow, i + 1).map { it.close }.average()
            }
        }

    fun frameAt(t: Double): MotionFrame {
        if (candles.isEmpty()) return MotionFrame(t, emptyList(), "candles")
        val lo = candles.minOf { it.low }
        val hi = candles.maxOf { it.high }
        val pad = max(1e-9, (hi - lo) * 0.08)

        fun y(value: Double): Double = plot.bottom - inverseLerp(lo - pad, hi + pad, value) * plot.height
        val band =
            BandScale(
                candles.indices.map { it.toString() },
                plot.left,
                plot.right,
                paddingInner = 0.38,
                paddingOuter = 0.2,
            )
        val b = FrameBuilder()
        for (tick in niceTicks(lo, hi, 4)) {
            b.line(
                Vec2(plot.left, y(tick)),
                Vec2(plot.right, y(tick)),
                Paint(style.gridColor, 1.0, false),
            )
            b.text(
                formatCompact(tick),
                Vec2(plot.left - 38.0, y(tick) + 4.0),
                11.0,
                Paint(style.labelColor),
            )
        }
        candles.forEachIndexed { i, candle ->
            val local = Easing.OUT_CUBIC.apply(windowProgress(t, i * 0.06, 0.5))
            if (local <= 0.0) return@forEachIndexed
            val up = candle.close >= candle.open
            val color = if (up) Rgba.fromHex("#06D6A0") else Rgba.fromHex("#F72585")
            val cx = band.center(i)
            val animatedClose = lerp(candle.open, candle.close, local)
            b.line(
                Vec2(cx, y(lerp(candle.open, candle.high, local))),
                Vec2(cx, y(lerp(candle.open, candle.low, local))),
                Paint(color, 1.8, false),
            )
            val bodyTop = y(max(candle.open, animatedClose))
            val bodyBottom = y(min(candle.open, animatedClose))
            b.rect(
                Rect2(band.start(i), bodyTop, band.bandwidth, max(2.0, bodyBottom - bodyTop)),
                Paint(color),
                cornerRadius = 2.0,
            )
        }
        val ma = movingAverage()
        val maPoints =
            ma.mapIndexedNotNull { i, value ->
                value?.let { Vec2(band.center(i), y(it)) }
            }
        if (maPoints.size >= 2) {
            val reveal = windowProgress(t, candles.size * 0.06, 0.7)
            b.polyline(
                PathMath.prefix(maPoints, reveal),
                Paint(Rgba.fromHex("#FFC300"), 2.4, false),
            )
        }
        return b.build(t, "candlestick")
    }
}

/** Box plot from raw samples: quartiles computed, whiskers animate out. */
object BoxPlot {
    data class Stats(
        val min: Double,
        val q1: Double,
        val median: Double,
        val q3: Double,
        val max: Double,
        val outliers: List<Double>,
    )

    fun stats(samples: List<Double>): Stats {
        require(samples.isNotEmpty()) { "samples empty" }
        val sorted = samples.sorted()

        fun quantile(f: Double): Double {
            val pos = f * (sorted.size - 1)
            val lower = kotlin.math.floor(pos).toInt()
            val upper = min(sorted.size - 1, lower + 1)
            return lerp(sorted[lower], sorted[upper], pos - lower)
        }
        val q1 = quantile(0.25)
        val median = quantile(0.5)
        val q3 = quantile(0.75)
        val iqr = q3 - q1
        val lowFence = q1 - 1.5 * iqr
        val highFence = q3 + 1.5 * iqr
        val inside = sorted.filter { it in lowFence..highFence }
        return Stats(
            min = inside.firstOrNull() ?: sorted.first(),
            q1 = q1,
            median = median,
            q3 = q3,
            max = inside.lastOrNull() ?: sorted.last(),
            outliers = sorted.filter { it < lowFence || it > highFence },
        )
    }

    fun frameAt(
        groups: List<Pair<String, List<Double>>>,
        box: Rect2,
        t: Double,
        style: ChartStyle = ChartStyle(),
    ): MotionFrame {
        val all = groups.flatMap { it.second }
        if (all.isEmpty()) return MotionFrame(t, emptyList(), "boxplot")
        val lo = all.min()
        val hi = all.max()
        val pad = max(1e-9, (hi - lo) * 0.08)

        fun x(value: Double): Double = box.left + inverseLerp(lo - pad, hi + pad, value) * box.width
        val b = FrameBuilder()
        val rowH = box.height / max(1, groups.size)
        groups.forEachIndexed { i, (label, samples) ->
            val s = stats(samples)
            val cy = box.top + rowH * (i + 0.5)
            val local = Easing.OUT_CUBIC.apply(windowProgress(t, i * 0.14, 0.7))
            val color = style.colorFor(i)
            val boxRect =
                Rect2(
                    x(lerp(s.median, s.q1, local)),
                    cy - rowH * 0.26,
                    max(2.0, x(lerp(s.median, s.q3, local)) - x(lerp(s.median, s.q1, local))),
                    rowH * 0.52,
                )
            b.line(
                Vec2(x(lerp(s.median, s.min, local)), cy),
                Vec2(x(lerp(s.median, s.max, local)), cy),
                Paint(color, 2.2, false),
            )
            b.rect(boxRect, Paint(color.scaleAlpha(0.42)), cornerRadius = 4.0)
            b.polyline(
                boxRect.corners(),
                Paint(color, 2.0, false),
                closed = true,
            )
            b.line(
                Vec2(x(s.median), boxRect.top),
                Vec2(x(s.median), boxRect.bottom),
                Paint(Rgba.WHITE, 2.6, false),
            )
            for (outlier in s.outliers) {
                b.circle(Vec2(x(outlier), cy), 3.4, Paint(color))
            }
            b.text(
                label,
                Vec2(box.left - label.length * 7.0 - 10.0, cy + 5.0),
                13.0,
                Paint(style.labelColor),
                bold = true,
            )
        }
        return b.build(t, "boxplot")
    }
}

/** Mosaic tile flip transition: tiles flip in seeded order revealing B. */
class MosaicFlipEngine(
    private val box: Rect2,
    private val cols: Int = 6,
    private val rows: Int = 10,
    private val seed: Long = 29L,
) {
    fun tileProgress(
        col: Int,
        row: Int,
        progress: Double,
    ): Double {
        val delay = hash01(seed, (row * cols + col).toLong()) * 0.55
        return windowProgress(progress, delay, 0.45)
    }

    fun frameAt(
        sceneA: List<DrawCommand>,
        sceneB: List<DrawCommand>,
        progress: Double,
        t: Double,
    ): MotionFrame {
        val b = FrameBuilder()
        val tileW = box.width / cols
        val tileH = box.height / rows
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val tile = Rect2(box.left + col * tileW, box.top + row * tileH, tileW, tileH)
                val local = tileProgress(col, row, clamp01(progress))
                val flip = Easing.IN_OUT_CUBIC.apply(local)
                val showingB = flip >= 0.5
                val scaleX = abs(cos(flip * PI))
                val scaledTile =
                    Rect2(
                        tile.center.x - tile.width * max(0.02, scaleX) / 2.0,
                        tile.top,
                        tile.width * max(0.02, scaleX),
                        tile.height,
                    )
                b.clip(scaledTile.corners())
                b.addAll(if (showingB) sceneB else sceneA)
                // Shading while edge-on.
                val shade = sin(flip * PI) * 0.45
                if (shade > 0.02) {
                    b.rect(tile, Paint(Rgba.BLACK.scaleAlpha(shade)))
                }
                b.restore()
            }
        }
        return b.build(t, "mosaic-flip")
    }
}

/** Fake page curl: corner fold with shadow and backside tint. */
fun pageCurlFrame(
    box: Rect2,
    progress: Double,
    t: Double,
    pageColor: Rgba = Rgba.fromHex("#F4F1DE"),
    backColor: Rgba = Rgba.fromHex("#E0DCC8"),
    background: Rgba = Rgba.fromHex("#0A1128"),
): MotionFrame {
    val b = FrameBuilder()
    b.rect(box, Paint(background))
    val p = Easing.IN_OUT_CUBIC.apply(clamp01(progress))
    if (p <= 0.0) {
        b.rect(box, Paint(pageColor))
        return b.build(t, "page-curl")
    }
    // Fold line travels from bottom-right toward top-left diagonal.
    val foldX = lerp(box.right, box.left - box.width * 0.4, p)
    val foldY = lerp(box.bottom, box.top - box.height * 0.2, p)
    val curlRadius = 26.0 + sin(p * PI) * 54.0
    // Remaining flat page.
    val flat =
        listOf(
            Vec2(box.left, box.top),
            Vec2(min(box.right, foldX + curlRadius), box.top),
            Vec2(foldX, foldY),
            Vec2(box.left, min(box.bottom, foldY + curlRadius)),
        )
    b.polygon(PathMath.clipToRect(flat, box), Paint(pageColor))
    // Curled flap (backside) as a curved quad.
    val flap = ArrayList<Vec2>()
    val steps = 24
    for (i in 0..steps) {
        val f = i.toDouble() / steps
        val angle = f * PI * 0.92
        flap.add(
            Vec2(
                foldX + sin(angle) * curlRadius * 1.25,
                foldY + (1.0 - cos(angle)) * curlRadius * 0.72 + f * curlRadius * 0.4,
            ),
        )
    }
    for (i in steps downTo 0) {
        val f = i.toDouble() / steps
        flap.add(Vec2(foldX + f * curlRadius * 0.4, foldY + curlRadius + f * 8.0))
    }
    b.polygon(flap, Paint(backColor))
    b.polyline(flap, Paint(Rgba.BLACK.scaleAlpha(0.18), 1.4, false), closed = true)
    // Soft shadow under the curl.
    b.add(
        DrawCommand.Ellipse(
            Vec2(foldX + curlRadius * 0.7, foldY + curlRadius * 1.15),
            curlRadius * 1.15,
            curlRadius * 0.30,
            0.5,
            Paint(Rgba.BLACK.scaleAlpha(0.30 * sin(p * PI))),
        ),
    )
    return b.build(t, "page-curl")
}

/** Neon sign: tube text with glow layers and seeded flicker dropouts. */
class NeonSignEngine(
    private val text: String,
    private val center: Vec2,
    private val fontSize: Double = 54.0,
    private val color: Rgba = Rgba.fromHex("#FF2E97"),
    private val seed: Long = 31L,
) {
    fun flickerAt(t: Double): Double {
        val step = kotlin.math.floor(t * 18.0).toLong()
        val roll = hash01(seed, step)
        return when {
            roll < 0.045 -> 0.18
            roll < 0.09 -> 0.55
            else -> 0.94 + 0.06 * sin(t * 47.0)
        }
    }

    fun frameAt(
        t: Double,
        turnOnSeconds: Double = 0.9,
    ): MotionFrame {
        val b = FrameBuilder()
        val on = windowProgress(t, 0.0, turnOnSeconds)
        val flicker =
            if (on < 1.0) {
                // Startup stutter.
                if (hash01(seed, (t * 22.0).toLong()) < 0.35 + on * 0.6) 1.0 else 0.12
            } else {
                flickerAt(t)
            }
        val width = ApproxMetrics.measure(text, fontSize, bold = true)
        val origin = Vec2(center.x - width / 2.0, center.y + fontSize * 0.36)
        // Backing board.
        b.rect(
            Rect2(
                center.x - width / 2.0 - 26.0,
                center.y - fontSize * 0.78,
                width + 52.0,
                fontSize * 1.56,
            ),
            Paint(Rgba(0.04, 0.05, 0.10, 0.92)),
            cornerRadius = 14.0,
        )
        for ((scale, alpha) in listOf(1.06 to 0.10, 1.03 to 0.18, 1.0 to 0.34)) {
            b.text(
                text,
                origin,
                fontSize,
                Paint(color.scaleAlpha(alpha * flicker), strokeWidth = 7.0, filled = false),
                scaleX = scale,
                scaleY = scale,
                bold = true,
            )
        }
        b.text(
            text,
            origin,
            fontSize,
            Paint(color.scaleAlpha(flicker), strokeWidth = 2.6, filled = false),
            bold = true,
        )
        b.text(
            text,
            origin,
            fontSize,
            Paint(Rgba.WHITE.scaleAlpha(0.92 * flicker), strokeWidth = 1.1, filled = false),
            bold = true,
        )
        return b.build(t, "neon-sign")
    }
}

/** Smoke puffs rising and expanding (closed-form per puff). */
class SmokeEngine(
    private val origin: Vec2,
    private val count: Int = 34,
    private val seed: Long = 37L,
    private val riseHeight: Double = 260.0,
    private val tint: Rgba = Rgba(0.82, 0.85, 0.90),
) {
    private data class Puff(
        val phase: Double,
        val drift: Double,
        val size: Double,
        val wobble: Double,
    )

    private val puffs: List<Puff> =
        run {
            val rng = Rng(seed)
            List(count) {
                Puff(
                    phase = rng.nextDouble(),
                    drift = (rng.nextDouble() - 0.5) * 70.0,
                    size = 13.0 + rng.nextDouble() * 22.0,
                    wobble = rng.nextDouble() * TAU,
                )
            }
        }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        val sorted = puffs.sortedBy { wrap01(it.phase + t * 0.09) }
        for (puff in sorted) {
            val life = wrap01(puff.phase + t * 0.09)
            val y = origin.y - life * riseHeight
            val x =
                origin.x + puff.drift * life +
                    sin(puff.wobble + t * 0.9 + life * 5.0) * 9.0 * life
            val radius = puff.size * (0.45 + life * 1.35)
            val alpha = envelope(life, 0.14, 0.42) * 0.30
            b.circle(Vec2(x, y), radius, Paint(tint.scaleAlpha(alpha)))
            b.circle(
                Vec2(x - radius * 0.3, y - radius * 0.25),
                radius * 0.62,
                Paint(tint.scaleAlpha(alpha * 0.7)),
            )
        }
        return b.build(t, "smoke")
    }
}

/** Spark burst: fast streaks with gravity and twinkle (welding/magic). */
class SparkBurstEngine(
    private val origin: Vec2,
    private val count: Int = 90,
    private val seed: Long = 41L,
    private val color: Rgba = Rgba.fromHex("#FFC300"),
) {
    private data class Spark(
        val angle: Double,
        val speed: Double,
        val delay: Double,
        val size: Double,
    )

    private val sparks: List<Spark> =
        run {
            val rng = Rng(seed)
            List(count) {
                Spark(
                    angle = rng.nextDouble() * TAU,
                    speed = 130.0 + rng.nextDouble() * 330.0,
                    delay = rng.nextDouble() * 0.08,
                    size = 1.0 + rng.nextDouble() * 2.0,
                )
            }
        }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        val gravity = 520.0
        for (spark in sparks) {
            val local = t - spark.delay
            if (local < 0.0 || local > 1.1) continue

            fun posAt(time: Double): Vec2 =
                origin +
                    Vec2(
                        cos(spark.angle) * spark.speed * time,
                        sin(spark.angle) * spark.speed * time + 0.5 * gravity * time * time,
                    )
            val pos = posAt(local)
            val prev = posAt(max(0.0, local - 0.028))
            val alpha =
                clamp01(1.0 - local / 1.1) *
                    (0.65 + 0.35 * sin(local * 60.0 + spark.angle * 9.0))
            b.line(prev, pos, Paint(color.scaleAlpha(alpha), spark.size, false))
            b.circle(pos, spark.size * 0.8, Paint(Rgba.WHITE.scaleAlpha(alpha)))
        }
        if (t in 0.0..0.22) {
            val flash = 1.0 - t / 0.22
            b.circle(origin, 30.0 * flash + 6.0, Paint(Rgba.WHITE.scaleAlpha(0.55 * flash)))
        }
        return b.build(t, "spark-burst")
    }
}

/** Ribbon trail following a moving point (wand/underline flourish). */
class RibbonTrailEngine(
    private val color: Rgba = Rgba.fromHex("#F72585"),
    private val trailSeconds: Double = 0.85,
    private val width: Double = 13.0,
) {
    fun frameAt(
        t: Double,
        path: (Double) -> Vec2,
    ): MotionFrame {
        val b = FrameBuilder()
        val samples = 42
        val points =
            (0 until samples).map { i ->
                val f = i.toDouble() / (samples - 1)
                path(t - trailSeconds * (1.0 - f)) to f
            }
        for (i in 0 until samples - 1) {
            val (a, fa) = points[i]
            val (bb, fb) = points[i + 1]
            val dir = (bb - a).normalized().perpendicular()
            val wa = width * fa * fa / 2.0
            val wb = width * fb * fb / 2.0
            val quad = listOf(a + dir * wa, bb + dir * wb, bb - dir * wb, a - dir * wa)
            b.polygon(quad, Paint(color.scaleAlpha(0.12 + 0.78 * fb)))
        }
        val head = path(t)
        b.circle(head, width * 0.42, Paint(Rgba.WHITE.scaleAlpha(0.95)))
        b.circle(head, width * 0.85, Paint(color.scaleAlpha(0.35)))
        return b.build(t, "ribbon-trail")
    }
}

/** Big countdown numbers with ring progress and pulse on each second. */
class CountdownEngine(
    private val center: Vec2,
    private val fromSeconds: Int = 5,
    private val color: Rgba = Rgba.WHITE,
    private val accent: Rgba = Rgba.fromHex("#FFC300"),
) {
    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        val remaining = max(0.0, fromSeconds - t)
        val whole = kotlin.math.ceil(remaining).toInt()
        val frac = remaining - kotlin.math.floor(remaining)
        val pulse =
            if (remaining > 0.0) {
                1.0 + 0.16 * kotlin.math.exp(-frac * 5.0)
            } else {
                1.0
            }
        val label = if (remaining <= 0.0) "¡VAMOS!" else whole.toString()
        val fontSize = if (remaining <= 0.0) 44.0 else 120.0
        val width = ApproxMetrics.measure(label, fontSize, bold = true)
        b.circle(
            center,
            104.0,
            Paint(Rgba(1.0, 1.0, 1.0, 0.14), strokeWidth = 9.0, filled = false),
        )
        b.add(
            DrawCommand.Arc(
                center,
                104.0,
                -PI / 2.0,
                TAU * clamp01(remaining / fromSeconds),
                Paint(accent, strokeWidth = 9.0, filled = false),
            ),
        )
        b.text(
            label,
            Vec2(center.x - width * pulse / 2.0, center.y + fontSize * 0.36 * pulse),
            fontSize,
            Paint(color),
            scaleX = pulse,
            scaleY = pulse,
            bold = true,
        )
        return b.build(t, "countdown")
    }
}

/** Quote card: giant quote mark, wrapped quote reveal, attribution. */
class QuoteCardEngine(
    private val quote: String,
    private val attribution: String,
    private val box: Rect2,
    private val color: Rgba = Rgba.WHITE,
    private val accent: Rgba = Rgba.fromHex("#FFC300"),
) {
    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        val markPop = SpringSpec.BOUNCY.valueAt(t, 0.0, 1.0)
        b.text(
            "“",
            Vec2(box.left + 6.0, box.top + 96.0),
            130.0,
            Paint(accent.scaleAlpha(0.9)),
            scaleX = markPop,
            scaleY = markPop,
            bold = true,
        )
        val fontSize =
            TextLayout.fitFontSize(
                quote,
                Rect2(box.left + 18.0, box.top + 90.0, box.width - 36.0, box.height * 0.52),
                minSize = 18.0,
                maxSize = 40.0,
            )
        val lines =
            TextLayout.layoutBlock(
                quote,
                Rect2(box.left + 18.0, box.top + 90.0, box.width - 36.0, box.height * 0.52),
                fontSize,
                align = TextLayout.Align.LEFT,
            )
        lines.forEachIndexed { i, (line, origin, _) ->
            val local = Easing.OUT_CUBIC.apply(windowProgress(t, 0.25 + i * 0.16, 0.55))
            if (local <= 0.0) return@forEachIndexed
            b.text(
                line,
                origin + Vec2(0.0, (1.0 - local) * 16.0),
                fontSize,
                Paint(color.scaleAlpha(local)),
                bold = true,
            )
        }
        val attrLocal = windowProgress(t, 0.25 + lines.size * 0.16 + 0.2, 0.5)
        if (attrLocal > 0.0) {
            val y = box.top + 90.0 + box.height * 0.52 + 44.0
            b.addAll(
                emphasisUnderline(
                    Rect2(box.left + 18.0, y - 18.0, 54.0, 4.0),
                    attrLocal,
                    accent,
                    UnderlineStyle.SOLID,
                ),
            )
            b.text(
                "— $attribution",
                Vec2(box.left + 18.0, y + 22.0),
                19.0,
                Paint(color.scaleAlpha(0.75 * attrLocal)),
            )
        }
        return b.build(t, "quote-card")
    }
}

/** Vertical text column (rotated label / spine text) with reveal. */
fun verticalTextFrame(
    text: String,
    center: Vec2,
    fontSize: Double,
    t: Double,
    color: Rgba = Rgba.WHITE,
    direction: Double = -1.0,
): MotionFrame {
    val b = FrameBuilder()
    val width = ApproxMetrics.measure(text, fontSize, bold = true)
    val reveal = Easing.OUT_CUBIC.apply(windowProgress(t, 0.0, 0.8))
    b.clip(
        Rect2(
            center.x - fontSize,
            center.y - width / 2.0 * reveal - 8.0,
            fontSize * 2.0,
            width * reveal + 16.0,
        ).corners(),
    )
    b.text(
        text,
        Vec2(center.x - width / 2.0, center.y + fontSize * 0.36),
        fontSize,
        Paint(color),
        rotation = direction * PI / 2.0,
        bold = true,
    )
    b.restore()
    return b.build(t, "vertical-text")
}
