package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Animated data engines, ideas 16-19. Typed data in, pure seek(t) geometry
 * out. Scales/ticks/monotone interpolation are implemented here (D3-style
 * mathematics reimplemented, no dependency) so cards never parse strings.
 */

data class Datum(
    val label: String,
    val value: Double,
    val color: Rgba? = null,
)

sealed interface Scale {
    fun map(v: Double): Double

    fun invert(y: Double): Double
}

class LinearScale(
    val domainMin: Double,
    val domainMax: Double,
    val rangeMin: Double,
    val rangeMax: Double,
    val clampOutput: Boolean = false,
) : Scale {
    override fun map(v: Double): Double {
        val f = inverseLerp(domainMin, domainMax, v)
        val out = lerp(rangeMin, rangeMax, f)
        return if (clampOutput) {
            clamp(out, min(rangeMin, rangeMax), max(rangeMin, rangeMax))
        } else {
            out
        }
    }

    override fun invert(y: Double): Double = lerp(domainMin, domainMax, inverseLerp(rangeMin, rangeMax, y))

    fun ticks(count: Int = 5): List<Double> = niceTicks(domainMin, domainMax, count)
}

class LogScale(
    val domainMin: Double,
    val domainMax: Double,
    val rangeMin: Double,
    val rangeMax: Double,
) : Scale {
    init {
        require(domainMin > 0.0 && domainMax > domainMin) { "log domain" }
    }

    override fun map(v: Double): Double {
        val f = inverseLerp(log10(domainMin), log10(domainMax), log10(max(v, 1e-12)))
        return lerp(rangeMin, rangeMax, f)
    }

    override fun invert(y: Double): Double {
        val f = inverseLerp(rangeMin, rangeMax, y)
        return 10.0.pow(lerp(log10(domainMin), log10(domainMax), f))
    }

    fun decadeTicks(): List<Double> {
        val out = ArrayList<Double>()
        var p = floor(log10(domainMin)).toInt()
        while (10.0.pow(p) <= domainMax) {
            val v = 10.0.pow(p)
            if (v >= domainMin) out.add(v)
            p++
        }
        return out
    }
}

class SqrtScale(
    val domainMin: Double,
    val domainMax: Double,
    val rangeMin: Double,
    val rangeMax: Double,
) : Scale {
    override fun map(v: Double): Double {
        val f = inverseLerp(sqrt(max(0.0, domainMin)), sqrt(max(0.0, domainMax)), sqrt(max(0.0, v)))
        return lerp(rangeMin, rangeMax, f)
    }

    override fun invert(y: Double): Double {
        val f = inverseLerp(rangeMin, rangeMax, y)
        val s = lerp(sqrt(max(0.0, domainMin)), sqrt(max(0.0, domainMax)), f)
        return s * s
    }
}

/** Band scale for categorical bars (D3 scaleBand semantics). */
class BandScale(
    val categories: List<String>,
    val rangeMin: Double,
    val rangeMax: Double,
    val paddingInner: Double = 0.25,
    val paddingOuter: Double = 0.12,
) {
    val step: Double
        get() {
            val n = categories.size
            if (n == 0) return 0.0
            return (rangeMax - rangeMin) /
                max(1.0, n - paddingInner + 2.0 * paddingOuter)
        }
    val bandwidth: Double get() = step * (1.0 - paddingInner)

    fun start(index: Int): Double = rangeMin + step * (paddingOuter + index)

    fun center(index: Int): Double = start(index) + bandwidth / 2.0

    fun indexOf(category: String): Int = categories.indexOf(category)
}

/** Fritsch-Carlson monotone cubic interpolation (no overshoot on data). */
class MonotoneCubic(
    xs: List<Double>,
    ys: List<Double>,
) {
    private val x: DoubleArray
    private val y: DoubleArray
    private val m: DoubleArray // tangents

    init {
        require(xs.size == ys.size && xs.size >= 2) { "monotone needs 2+ points" }
        require((1 until xs.size).all { xs[it] > xs[it - 1] }) { "xs increasing" }
        x = xs.toDoubleArray()
        y = ys.toDoubleArray()
        val n = xs.size
        val d = DoubleArray(n - 1) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]) }
        m = DoubleArray(n)
        m[0] = d[0]
        m[n - 1] = d[n - 2]
        for (i in 1 until n - 1) {
            m[i] = if (d[i - 1] * d[i] <= 0.0) 0.0 else (d[i - 1] + d[i]) / 2.0
        }
        for (i in 0 until n - 1) {
            if (abs(d[i]) < 1e-12) {
                m[i] = 0.0
                m[i + 1] = 0.0
            } else {
                val a = m[i] / d[i]
                val b = m[i + 1] / d[i]
                val s = a * a + b * b
                if (s > 9.0) {
                    val tau = 3.0 / sqrt(s)
                    m[i] = tau * a * d[i]
                    m[i + 1] = tau * b * d[i]
                }
            }
        }
    }

    fun valueAt(xv: Double): Double {
        if (xv <= x.first()) return y.first()
        if (xv >= x.last()) return y.last()
        var i = 0
        while (i < x.size - 2 && x[i + 1] < xv) i++
        val h = x[i + 1] - x[i]
        val t = (xv - x[i]) / h
        val t2 = t * t
        val t3 = t2 * t
        val h00 = 2 * t3 - 3 * t2 + 1
        val h10 = t3 - 2 * t2 + t
        val h01 = -2 * t3 + 3 * t2
        val h11 = t3 - t2
        return h00 * y[i] + h10 * h * m[i] + h01 * y[i + 1] + h11 * h * m[i + 1]
    }

    fun sample(count: Int): List<Pair<Double, Double>> {
        require(count >= 2) { "count >= 2" }
        return (0 until count).map { i ->
            val xv = lerp(x.first(), x.last(), i.toDouble() / (count - 1))
            xv to valueAt(xv)
        }
    }
}

data class ChartStyle(
    val axisColor: Rgba = Rgba(1.0, 1.0, 1.0, 0.35),
    val gridColor: Rgba = Rgba(1.0, 1.0, 1.0, 0.10),
    val labelColor: Rgba = Rgba(1.0, 1.0, 1.0, 0.85),
    val palette: List<Rgba> =
        listOf(
            Rgba.fromHex("#4CC9F0"),
            Rgba.fromHex("#FFC300"),
            Rgba.fromHex("#F72585"),
            Rgba.fromHex("#4361EE"),
            Rgba.fromHex("#06D6A0"),
            Rgba.fromHex("#FF5714"),
            Rgba.fromHex("#B388FF"),
            Rgba.fromHex("#80ED99"),
        ),
    val labelSize: Double = 13.0,
    val valueSize: Double = 15.0,
) {
    fun colorFor(
        index: Int,
        datum: Datum? = null,
    ): Rgba = datum?.color ?: palette[((index % palette.size) + palette.size) % palette.size]
}

/** Idea 16a: staggered growing bars (vertical or horizontal). */
class BarChartEngine(
    private val data: List<Datum>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
    private val horizontal: Boolean = false,
    private val staggerSeconds: Double = 0.08,
    private val growSeconds: Double = 0.7,
    private val showValues: Boolean = true,
    private val baselineZero: Boolean = true,
) {
    data class Bar(
        val datum: Datum,
        val index: Int,
        val rect: Rect2,
        val progress: Double,
        val displayedValue: Double,
        val color: Rgba,
    )

    val maxValue: Double get() = max(0.0, data.maxOfOrNull { it.value } ?: 0.0)
    val minValue: Double get() = min(0.0, data.minOfOrNull { it.value } ?: 0.0)

    fun barsAt(t: Double): List<Bar> {
        if (data.isEmpty()) return emptyList()
        val lo = if (baselineZero) minValue else (data.minOf { it.value })
        val hi = if (baselineZero) maxValue else (data.maxOf { it.value })
        val span = if (abs(hi - lo) < 1e-12) 1.0 else hi - lo
        return data.mapIndexed { i, d ->
            val local = windowProgress(t, i * staggerSeconds, growSeconds)
            val eased = Easing.OUT_CUBIC.apply(local)
            val rect =
                if (!horizontal) {
                    val band = BandScale(data.map { it.label }, plot.left, plot.right)
                    val animated = if (baselineZero) d.value * eased else lo + (d.value - lo) * eased
                    val valueY = plot.bottom - (animated - lo) / span * plot.height
                    val zeroY = plot.bottom - (0.0 - lo) / span * plot.height
                    Rect2(band.start(i), min(valueY, zeroY), band.bandwidth, abs(zeroY - valueY))
                } else {
                    val band = BandScale(data.map { it.label }, plot.top, plot.bottom)
                    val animated = if (baselineZero) d.value * eased else lo + (d.value - lo) * eased
                    val valueX = plot.left + (animated - lo) / span * plot.width
                    val zeroX = plot.left + (0.0 - lo) / span * plot.width
                    Rect2(min(valueX, zeroX), band.start(i), abs(valueX - zeroX), band.bandwidth)
                }
            Bar(d, i, rect, eased, d.value * eased, style.colorFor(i, d))
        }
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        // Gridlines + axis.
        val lo = if (baselineZero) minValue else (data.minOfOrNull { it.value } ?: 0.0)
        val hi = if (baselineZero) maxValue else (data.maxOfOrNull { it.value } ?: 1.0)
        for (tick in niceTicks(lo, hi, 4)) {
            val f = inverseLerp(lo, hi, tick)
            if (!horizontal) {
                val y = plot.bottom - f * plot.height
                b.line(Vec2(plot.left, y), Vec2(plot.right, y), Paint(style.gridColor, 1.0, false))
                b.text(
                    formatCompact(tick),
                    Vec2(plot.left - 34.0, y + 4.0),
                    style.labelSize * 0.85,
                    Paint(style.labelColor),
                )
            } else {
                val x = plot.left + f * plot.width
                b.line(Vec2(x, plot.top), Vec2(x, plot.bottom), Paint(style.gridColor, 1.0, false))
                b.text(
                    formatCompact(tick),
                    Vec2(x - 10.0, plot.bottom + 16.0),
                    style.labelSize * 0.85,
                    Paint(style.labelColor),
                )
            }
        }
        for (bar in barsAt(t)) {
            if (bar.rect.width > 0.5 && bar.rect.height > 0.5) {
                b.rect(bar.rect, Paint(bar.color), cornerRadius = 4.0)
            }
            if (showValues && bar.progress > 0.05) {
                val text = formatCompact(bar.displayedValue)
                if (!horizontal) {
                    b.text(
                        text,
                        Vec2(
                            bar.rect.center.x - text.length * style.valueSize * 0.30,
                            bar.rect.top - 6.0,
                        ),
                        style.valueSize,
                        Paint(style.labelColor),
                        bold = true,
                    )
                    b.text(
                        bar.datum.label,
                        Vec2(
                            bar.rect.center.x - bar.datum.label.length * style.labelSize * 0.28,
                            plot.bottom + 18.0,
                        ),
                        style.labelSize,
                        Paint(style.labelColor),
                    )
                } else {
                    b.text(
                        text,
                        Vec2(bar.rect.right + 6.0, bar.rect.center.y + 5.0),
                        style.valueSize,
                        Paint(style.labelColor),
                        bold = true,
                    )
                    b.text(
                        bar.datum.label,
                        Vec2(
                            plot.left - bar.datum.label.length * style.labelSize * 0.56 - 8.0,
                            bar.rect.center.y + 5.0,
                        ),
                        style.labelSize,
                        Paint(style.labelColor),
                    )
                }
            }
        }
        return b.build(t, "bar-chart")
    }
}

/** Stacked bars: segments accumulate, each grows in sequence. */
class StackedBarEngine(
    private val series: List<Pair<String, List<Double>>>, // category -> segment values
    private val segmentLabels: List<String>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
) {
    data class Segment(
        val category: Int,
        val segment: Int,
        val rect: Rect2,
        val value: Double,
    )

    fun segmentsAt(t: Double): List<Segment> {
        if (series.isEmpty()) return emptyList()
        val totals = series.map { it.second.sumOf { v -> max(0.0, v) } }
        val maxTotal = max(1e-9, totals.max())
        val band = BandScale(series.map { it.first }, plot.left, plot.right)
        val out = ArrayList<Segment>()
        series.forEachIndexed { ci, (_, values) ->
            var acc = 0.0
            values.forEachIndexed { si, v ->
                val local = windowProgress(t, ci * 0.08 + si * 0.12, 0.55)
                val eased = Easing.OUT_CUBIC.apply(local)
                val h = max(0.0, v) / maxTotal * plot.height * eased
                val yBottom = plot.bottom - acc / maxTotal * plot.height
                out.add(
                    Segment(
                        ci,
                        si,
                        Rect2(band.start(ci), yBottom - h, band.bandwidth, h),
                        v * eased,
                    ),
                )
                acc += max(0.0, v)
            }
        }
        return out
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (s in segmentsAt(t)) {
            if (s.rect.height > 0.5) {
                b.rect(s.rect, Paint(style.colorFor(s.segment)), cornerRadius = 2.0)
            }
        }
        // Legend.
        segmentLabels.forEachIndexed { i, label ->
            val x = plot.left + i * 86.0
            b.rect(Rect2(x, plot.bottom + 14.0, 12.0, 12.0), Paint(style.colorFor(i)), 2.0)
            b.text(label, Vec2(x + 16.0, plot.bottom + 25.0), style.labelSize, Paint(style.labelColor))
        }
        return b.build(t, "stacked-bars")
    }
}

/** Idea 16b: line/area chart that draws on, monotone curve, end dot + label. */
class LineChartEngine(
    private val points: List<Pair<Double, Double>>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
    private val area: Boolean = true,
    private val drawSeconds: Double = 1.2,
    private val smooth: Boolean = true,
) {
    init {
        require(points.size >= 2) { "line needs 2+ points" }
    }

    private val xMin = points.minOf { it.first }
    private val xMax = points.maxOf { it.first }
    private val yMinRaw = points.minOf { it.second }
    private val yMaxRaw = points.maxOf { it.second }
    private val yPad = max(1e-9, (yMaxRaw - yMinRaw) * 0.12)
    val yMin: Double = yMinRaw - yPad
    val yMax: Double = yMaxRaw + yPad
    private val curve =
        if (smooth) {
            MonotoneCubic(points.map { it.first }, points.map { it.second })
        } else {
            null
        }

    fun toScreen(
        x: Double,
        y: Double,
    ): Vec2 =
        Vec2(
            plot.left + inverseLerp(xMin, xMax, x) * plot.width,
            plot.bottom - inverseLerp(yMin, yMax, y) * plot.height,
        )

    fun curvePoints(samples: Int = 120): List<Vec2> =
        if (curve != null) {
            curve.sample(samples).map { (x, y) -> toScreen(x, y) }
        } else {
            points.map { (x, y) -> toScreen(x, y) }
        }

    fun visiblePointsAt(t: Double): List<Vec2> {
        val progress = Easing.IN_OUT_CUBIC.apply(windowProgress(t, 0.0, drawSeconds))
        return PathMath.prefix(curvePoints(), progress)
    }

    fun headAt(t: Double): Vec2? = visiblePointsAt(t).lastOrNull()

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (tick in niceTicks(yMin, yMax, 4)) {
            val y = toScreen(xMin, tick).y
            b.line(Vec2(plot.left, y), Vec2(plot.right, y), Paint(style.gridColor, 1.0, false))
            b.text(
                formatCompact(tick),
                Vec2(plot.left - 36.0, y + 4.0),
                style.labelSize * 0.85,
                Paint(style.labelColor),
            )
        }
        val visible = visiblePointsAt(t)
        val color = style.colorFor(0)
        if (area && visible.size >= 2) {
            val areaPoly =
                visible +
                    listOf(
                        Vec2(visible.last().x, plot.bottom),
                        Vec2(visible.first().x, plot.bottom),
                    )
            b.polygon(areaPoly, Paint(color.scaleAlpha(0.22)))
        }
        b.polyline(visible, Paint(color, strokeWidth = 3.0, filled = false))
        // Data dots appear as the head passes them.
        val progress = Easing.IN_OUT_CUBIC.apply(windowProgress(t, 0.0, drawSeconds))
        points.forEachIndexed { i, (x, y) ->
            val f = inverseLerp(xMin, xMax, x)
            if (f <= progress + 1e-9) {
                val p = toScreen(x, y)
                val pop = clamp01((progress - f) / 0.05)
                b.circle(p, 4.5 * pop, Paint(color))
                b.circle(p, 2.0 * pop, Paint(Rgba.WHITE))
                if (i == points.size - 1 && progress >= 1.0) {
                    b.text(
                        formatCompact(y),
                        Vec2(p.x - 12.0, p.y - 12.0),
                        style.valueSize,
                        Paint(style.labelColor),
                        bold = true,
                    )
                }
            }
        }
        headAt(t)?.let { head ->
            if (progress < 1.0) b.circle(head, 6.0, Paint(color.scaleAlpha(0.35)))
        }
        return b.build(t, "line-chart")
    }
}

/** Multi-series line chart with staggered draw-on per series. */
class MultiLineEngine(
    private val series: List<Pair<String, List<Pair<Double, Double>>>>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
) {
    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        series.forEachIndexed { i, (label, pts) ->
            val engine =
                LineChartEngine(
                    pts,
                    plot,
                    style.copy(palette = listOf(style.colorFor(i))),
                    area = false,
                )
            val local = max(0.0, t - i * 0.25)
            val frame = engine.frameAt(local)
            // Skip grid/labels of later series to avoid overdrawing axes.
            val cmds =
                if (i == 0) {
                    frame.commands
                } else {
                    frame.commands.filter {
                        it is DrawCommand.Polyline || it is DrawCommand.Circle
                    }
                }
            b.addAll(cmds)
            val legendX = plot.left + i * 96.0
            b.line(
                Vec2(legendX, plot.bottom + 20.0),
                Vec2(legendX + 22.0, plot.bottom + 20.0),
                Paint(style.colorFor(i), strokeWidth = 3.0, filled = false),
            )
            b.text(
                label,
                Vec2(legendX + 27.0, plot.bottom + 25.0),
                style.labelSize,
                Paint(style.labelColor),
            )
        }
        return b.build(t, "multi-line")
    }
}

/** Idea 16c: donut chart with sweep-in slices and center total counter. */
class DonutEngine(
    private val data: List<Datum>,
    private val center: Vec2,
    private val radius: Double,
    private val thickness: Double = 34.0,
    private val style: ChartStyle = ChartStyle(),
    private val gapAngle: Double = 0.02,
) {
    data class Slice(
        val datum: Datum,
        val index: Int,
        val startAngle: Double,
        val sweepAngle: Double,
        val fraction: Double,
        val color: Rgba,
    )

    val total: Double get() = data.sumOf { max(0.0, it.value) }

    fun slicesAt(t: Double): List<Slice> {
        if (total <= 0.0) return emptyList()
        val reveal = Easing.OUT_CUBIC.apply(windowProgress(t, 0.0, 1.0))
        var angle = -PI / 2.0
        return data.mapIndexed { i, d ->
            val frac = max(0.0, d.value) / total
            val sweep = max(0.0, frac * TAU - gapAngle) * reveal
            val slice = Slice(d, i, angle, sweep, frac, style.colorFor(i, d))
            angle += frac * TAU
            slice
        }
    }

    /** Annular sector polygon for one slice. */
    fun slicePolygon(
        slice: Slice,
        samples: Int = 40,
    ): List<Vec2> {
        if (slice.sweepAngle <= 0.0) return emptyList()
        val outer =
            (0..samples).map { i ->
                val a = slice.startAngle + slice.sweepAngle * i / samples
                center + Vec2.fromPolar(a, radius)
            }
        val inner =
            (samples downTo 0).map { i ->
                val a = slice.startAngle + slice.sweepAngle * i / samples
                center + Vec2.fromPolar(a, radius - thickness)
            }
        return outer + inner
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        // Track ring.
        b.circle(
            center,
            radius - thickness / 2.0,
            Paint(style.gridColor, strokeWidth = thickness, filled = false),
        )
        for (slice in slicesAt(t)) {
            b.polygon(slicePolygon(slice), Paint(slice.color))
            val mid = slice.startAngle + slice.sweepAngle / 2.0
            val labelPos = center + Vec2.fromPolar(mid, radius + 18.0)
            val pct = "${(slice.fraction * 100).toInt()}%"
            val alpha = clamp01((t - 0.5 - slice.index * 0.08) / 0.3)
            if (alpha > 0.0) {
                b.text(
                    pct,
                    labelPos - Vec2(pct.length * 4.5, 0.0),
                    style.valueSize,
                    Paint(style.labelColor.scaleAlpha(alpha)),
                    bold = true,
                )
            }
        }
        val counter = CounterEngine(0.0, total, durationSeconds = 1.0)
        val totalText = counter.textAt(t)
        b.text(
            totalText,
            center - Vec2(totalText.length * 9.0, -6.0),
            30.0,
            Paint(style.labelColor),
            bold = true,
        )
        return b.build(t, "donut")
    }
}

/** Idea 16d: radar/spider chart, polygon scales in with spring per axis. */
class RadarEngine(
    private val axes: List<String>,
    private val series: List<Pair<String, List<Double>>>, // values 0..1 per axis
    private val center: Vec2,
    private val radius: Double,
    private val style: ChartStyle = ChartStyle(),
) {
    init {
        require(axes.size >= 3) { "radar needs 3+ axes" }
        require(series.all { it.second.size == axes.size }) { "series size = axes" }
    }

    fun axisPoint(
        index: Int,
        fraction: Double,
    ): Vec2 {
        val angle = -PI / 2.0 + index * TAU / axes.size
        return center + Vec2.fromPolar(angle, radius * clamp01(fraction))
    }

    fun seriesPolygon(
        seriesIndex: Int,
        t: Double,
    ): List<Vec2> {
        val values = series[seriesIndex].second
        return values.mapIndexed { i, v ->
            val local = t - seriesIndex * 0.18 - i * 0.03
            val scale = if (local < 0.0) 0.0 else SpringSpec.SNAPPY.valueAt(local, 0.0, 1.0)
            axisPoint(i, clamp01(v) * scale)
        }
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (ring in 1..4) {
            val pts = axes.indices.map { axisPoint(it, ring / 4.0) }
            b.polyline(pts, Paint(style.gridColor, 1.0, false), closed = true)
        }
        axes.forEachIndexed { i, label ->
            b.line(center, axisPoint(i, 1.0), Paint(style.axisColor, 1.0, false))
            val lp = axisPoint(i, 1.14)
            b.text(
                label,
                lp - Vec2(label.length * 3.6, -4.0),
                style.labelSize,
                Paint(style.labelColor),
            )
        }
        series.forEachIndexed { si, _ ->
            val poly = seriesPolygon(si, t)
            val color = style.colorFor(si)
            b.polygon(poly, Paint(color.scaleAlpha(0.28)))
            b.polyline(poly, Paint(color, 2.6, false), closed = true)
            for (p in poly) b.circle(p, 3.4, Paint(color))
        }
        return b.build(t, "radar")
    }
}

/** Idea 17: gauge / speedometer with spring needle overshoot and ticks. */
class GaugeEngine(
    private val minValue: Double,
    private val maxValue: Double,
    private val center: Vec2,
    private val radius: Double,
    private val style: ChartStyle = ChartStyle(),
    private val startAngle: Double = PI * 0.75,
    private val sweepAngle: Double = PI * 1.5,
    private val zones: List<Pair<Double, Rgba>> = emptyList(), // upper bound -> color
    private val unit: String = "",
) {
    init {
        require(maxValue > minValue) { "gauge range" }
    }

    fun angleFor(value: Double): Double = startAngle + sweepAngle * clamp01(inverseLerp(minValue, maxValue, value))

    /** Needle value with spring from min to [target] starting at t=0. */
    fun needleValueAt(
        t: Double,
        target: Double,
    ): Double = SpringSpec(90.0, 0.55).valueAt(max(0.0, t), minValue, target)

    fun frameAt(
        t: Double,
        target: Double,
    ): MotionFrame {
        val b = FrameBuilder()
        val needle = needleValueAt(t, target)
        // Zone arcs (or single track).
        if (zones.isEmpty()) {
            b.add(
                DrawCommand.Arc(
                    center,
                    radius,
                    startAngle,
                    sweepAngle,
                    Paint(style.gridColor, strokeWidth = 16.0, filled = false),
                ),
            )
            val frac = clamp01(inverseLerp(minValue, maxValue, needle))
            b.add(
                DrawCommand.Arc(
                    center,
                    radius,
                    startAngle,
                    sweepAngle * frac,
                    Paint(style.colorFor(0), strokeWidth = 16.0, filled = false),
                ),
            )
        } else {
            var from = minValue
            for ((upper, color) in zones.sortedBy { it.first }) {
                val a0 = angleFor(from)
                val a1 = angleFor(min(upper, maxValue))
                b.add(
                    DrawCommand.Arc(
                        center,
                        radius,
                        a0,
                        max(0.0, a1 - a0),
                        Paint(color.scaleAlpha(0.75), strokeWidth = 16.0, filled = false),
                    ),
                )
                from = upper
            }
        }
        // Ticks + labels.
        for (tick in niceTicks(minValue, maxValue, 6)) {
            val a = angleFor(tick)
            val inner = center + Vec2.fromPolar(a, radius - 16.0)
            val outer = center + Vec2.fromPolar(a, radius - 26.0)
            b.line(inner, outer, Paint(style.axisColor, 2.0, false))
            val lp = center + Vec2.fromPolar(a, radius - 44.0)
            val label = formatCompact(tick)
            b.text(
                label,
                lp - Vec2(label.length * 3.4, -4.0),
                style.labelSize * 0.9,
                Paint(style.labelColor),
            )
        }
        // Needle with counterweight tail.
        val na = angleFor(needle)
        val tip = center + Vec2.fromPolar(na, radius - 30.0)
        val tail = center - Vec2.fromPolar(na, radius * 0.22)
        b.line(tail, tip, Paint(Rgba.WHITE, strokeWidth = 4.0, filled = false))
        b.circle(center, 9.0, Paint(Rgba.WHITE))
        b.circle(center, 4.5, Paint(style.colorFor(0)))
        val valueText = formatCompact(needle) + unit
        b.text(
            valueText,
            center + Vec2(-valueText.length * 8.0, radius * 0.52),
            28.0,
            Paint(style.labelColor),
            bold = true,
        )
        return b.build(t, "gauge")
    }
}

/** Polar clock / progress ring: concentric arcs for h/m/s or fractions. */
class PolarClockEngine(
    private val center: Vec2,
    private val radius: Double,
    private val style: ChartStyle = ChartStyle(),
) {
    fun frameAt(
        hours: Double,
        minutes: Double,
        seconds: Double,
        t: Double,
    ): MotionFrame {
        val b = FrameBuilder()
        val rings =
            listOf(
                Triple(wrap01(hours / 12.0), radius, style.colorFor(0)),
                Triple(wrap01(minutes / 60.0), radius - 22.0, style.colorFor(1)),
                Triple(wrap01(seconds / 60.0), radius - 44.0, style.colorFor(2)),
            )
        for ((frac, r, color) in rings) {
            b.circle(center, r, Paint(style.gridColor, strokeWidth = 13.0, filled = false))
            b.add(
                DrawCommand.Arc(
                    center,
                    r,
                    -PI / 2.0,
                    frac * TAU,
                    Paint(color, strokeWidth = 13.0, filled = false),
                ),
            )
            val tip = center + Vec2.fromPolar(-PI / 2.0 + frac * TAU, r)
            b.circle(tip, 7.0, Paint(color))
        }
        return b.build(t, "polar-clock")
    }
}

/**
 * Idea 18: draw-on strokes. Any polyline reveals by arc length with a
 * glowing head; presets: check, arrow, circle-around, underline, route.
 */
object DrawOn {
    fun stroke(
        points: List<Vec2>,
        phase: Double,
        color: Rgba,
        width: Double = 3.5,
        closed: Boolean = false,
        headGlow: Boolean = true,
    ): List<DrawCommand> {
        val eased = Easing.IN_OUT_CUBIC.apply(clamp01(phase))
        val visible = PathMath.prefix(points, eased, closed)
        if (visible.size < 2) return emptyList()
        val out = ArrayList<DrawCommand>()
        out.add(DrawCommand.Polyline(visible, false, Paint(color, width, filled = false)))
        if (headGlow && eased in 0.001..0.999) {
            out.add(DrawCommand.Circle(visible.last(), width * 2.1, Paint(color.scaleAlpha(0.35))))
            out.add(DrawCommand.Circle(visible.last(), width * 0.9, Paint(Rgba.WHITE)))
        }
        return out
    }

    fun check(
        center: Vec2,
        size: Double,
        phase: Double,
        color: Rgba,
    ): List<DrawCommand> {
        val pts =
            listOf(
                center + Vec2(-size * 0.5, 0.0),
                center + Vec2(-size * 0.14, size * 0.38),
                center + Vec2(size * 0.55, -size * 0.42),
            )
        return stroke(pts, phase, color, width = size * 0.11)
    }

    fun cross(
        center: Vec2,
        size: Double,
        phase: Double,
        color: Rgba,
    ): List<DrawCommand> {
        val first =
            stroke(
                listOf(center + Vec2(-size / 2, -size / 2), center + Vec2(size / 2, size / 2)),
                windowProgress(phase, 0.0, 0.55),
                color,
                width = size * 0.11,
            )
        val second =
            stroke(
                listOf(center + Vec2(size / 2, -size / 2), center + Vec2(-size / 2, size / 2)),
                windowProgress(phase, 0.45, 0.55),
                color,
                width = size * 0.11,
            )
        return first + second
    }

    fun arrow(
        from: Vec2,
        to: Vec2,
        phase: Double,
        color: Rgba,
        curve: Double = 0.0,
    ): List<DrawCommand> {
        val mid = from.lerpTo(to, 0.5) + (to - from).perpendicular().normalized() * curve
        val shaft = CubicBezier(from, from.lerpTo(mid, 0.6), to.lerpTo(mid, 0.6), to)
        val pts = shaft.sampleByArcLength(48)
        val out = ArrayList(stroke(pts, windowProgress(phase, 0.0, 0.8), color, 3.5))
        val headPhase = windowProgress(phase, 0.72, 0.28)
        if (headPhase > 0.0) {
            val dir = (to - mid).normalized()
            val len = 16.0 * Easing.OUT_BACK.apply(headPhase)
            for (sign in listOf(1.0, -1.0)) {
                val wing = to - dir.rotate(sign * 0.48) * len
                out.add(
                    DrawCommand.Line(to, wing, Paint(color, 3.5, filled = false)),
                )
            }
        }
        return out
    }

    fun circleAround(
        box: Rect2,
        phase: Double,
        color: Rgba,
        seed: Long = 5L,
    ): List<DrawCommand> {
        val center = box.center
        val rx = box.width / 2.0 + 10.0
        val ry = box.height / 2.0 + 8.0
        val noise = Noise2D(seed)
        val pts =
            (0..72).map { i ->
                val a = -PI / 2.0 + i / 72.0 * TAU * 1.04
                val wobble = 1.0 + noise.value(cos(a) * 1.7, sin(a) * 1.7) * 0.035
                center + Vec2(cos(a) * rx * wobble, sin(a) * ry * wobble)
            }
        return stroke(pts, phase, color, width = 3.2)
    }

    /** Dashed route on a fake map with a traveling pin. */
    fun route(
        waypoints: List<Vec2>,
        phase: Double,
        color: Rgba,
        dashOn: Double = 9.0,
        dashOff: Double = 7.0,
    ): List<DrawCommand> {
        if (waypoints.size < 2) return emptyList()
        val curve = catmullRom(waypoints).flatMap { it.sampleByArcLength(24) }
        val total = PathMath.length(curve)
        val eased = Easing.IN_OUT_CUBIC.apply(clamp01(phase))
        val out = ArrayList<DrawCommand>()
        var dist = 0.0
        val visibleDist = total * eased
        while (dist < visibleDist) {
            val segEnd = min(visibleDist, dist + dashOn)
            val seg = PathMath.slice(curve, dist / total, segEnd / total)
            if (seg.size >= 2) {
                out.add(DrawCommand.Polyline(seg, false, Paint(color, 3.4, filled = false)))
            }
            dist += dashOn + dashOff
        }
        val pin = PathMath.pointAt(curve, visibleDist)
        out.add(DrawCommand.Circle(pin, 9.0, Paint(color)))
        out.add(DrawCommand.Circle(pin, 3.6, Paint(Rgba.WHITE)))
        out.add(
            DrawCommand.Polygon(
                listOf(pin + Vec2(-6.0, 6.0), pin + Vec2(6.0, 6.0), pin + Vec2(0.0, 17.0)),
                Paint(color),
            ),
        )
        return out
    }
}

/**
 * Idea 19: bar-chart race. Values interpolate between keyframe snapshots;
 * rows reorder by animated rank so bars overtake smoothly, labels follow.
 */
class RaceEngine(
    private val snapshots: List<Map<String, Double>>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
    private val secondsPerSnapshot: Double = 1.6,
    private val maxRows: Int = 8,
) {
    init {
        require(snapshots.size >= 2) { "race needs 2+ snapshots" }
        require(secondsPerSnapshot > 0.0) { "secondsPerSnapshot > 0" }
    }

    private val names: List<String> = snapshots.flatMap { it.keys }.distinct()
    val totalDuration: Double get() = (snapshots.size - 1) * secondsPerSnapshot

    fun valuesAt(t: Double): Map<String, Double> {
        val pos = clamp(t / secondsPerSnapshot, 0.0, (snapshots.size - 1).toDouble())
        val i = min(snapshots.size - 2, floor(pos).toInt())
        val f = Easing.IN_OUT_CUBIC.apply(pos - i)
        return names.associateWith { name ->
            val a = snapshots[i][name] ?: 0.0
            val b = snapshots[i + 1][name] ?: 0.0
            lerp(a, b, f)
        }
    }

    data class Row(
        val name: String,
        val value: Double,
        val rank: Double, // animated fractional rank
        val rect: Rect2,
        val color: Rgba,
    )

    fun rowsAt(t: Double): List<Row> {
        val values = valuesAt(t)
        val sorted = values.entries.sortedByDescending { it.value }
        val maxValue = max(1e-9, sorted.firstOrNull()?.value ?: 1.0)
        val rowH = plot.height / max(1, min(maxRows, names.size))

        // Fractional rank: interpolate rank between snapshots for smooth swaps.
        fun ranksAt(time: Double): Map<String, Double> {
            val v = valuesAt(time)
            return v.entries
                .sortedByDescending { it.value }
                .mapIndexed { idx, e -> e.key to idx.toDouble() }
                .toMap()
        }
        val eps = secondsPerSnapshot * 0.5
        val rankNow = ranksAt(t)
        val rankPrev = ranksAt(max(0.0, t - eps))
        val rankNext = ranksAt(min(totalDuration, t + eps))
        return sorted
            .take(maxRows)
            .map { (name, value) ->
                val r0 = rankPrev[name] ?: rankNow.getValue(name)
                val r1 = rankNow.getValue(name)
                val r2 = rankNext[name] ?: r1
                // Smooth rank via quadratic blend around current snapshot boundary.
                val rank = (r0 + 2.0 * r1 + r2) / 4.0
                val y = plot.top + rank * rowH + rowH * 0.14
                val w = value / maxValue * plot.width
                Row(
                    name = name,
                    value = value,
                    rank = rank,
                    rect = Rect2(plot.left, y, w, rowH * 0.68),
                    color = style.colorFor(names.indexOf(name)),
                )
            }.sortedBy { it.rank }
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (row in rowsAt(t)) {
            b.rect(row.rect, Paint(row.color), cornerRadius = 4.0)
            b.text(
                row.name,
                Vec2(
                    plot.left - row.name.length * style.labelSize * 0.56 - 8.0,
                    row.rect.center.y + 5.0,
                ),
                style.labelSize,
                Paint(style.labelColor),
                bold = true,
            )
            b.text(
                formatCompact(row.value),
                Vec2(row.rect.right + 7.0, row.rect.center.y + 5.0),
                style.valueSize,
                Paint(style.labelColor),
            )
        }
        return b.build(t, "race")
    }
}

/** Waterfall: cumulative steps with connectors, gains/losses colored. */
class WaterfallEngine(
    private val steps: List<Datum>, // signed deltas; first is the start total
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
) {
    data class StepBar(
        val datum: Datum,
        val rect: Rect2,
        val cumulative: Double,
        val positive: Boolean,
    )

    fun barsAt(t: Double): List<StepBar> {
        if (steps.isEmpty()) return emptyList()
        val cumulative = ArrayList<Double>()
        var acc = 0.0
        for (s in steps) {
            acc += s.value
            cumulative.add(acc)
        }
        val lo = min(0.0, cumulative.min())
        val hi = max(0.0, cumulative.max())
        val span = max(1e-9, hi - lo)

        fun y(v: Double): Double = plot.bottom - (v - lo) / span * plot.height
        val band = BandScale(steps.map { it.label }, plot.left, plot.right)
        var prev = 0.0
        return steps.mapIndexed { i, s ->
            val local = Easing.OUT_CUBIC.apply(windowProgress(t, i * 0.14, 0.5))
            val from = prev
            val to = prev + s.value * local
            val rect =
                Rect2(
                    band.start(i),
                    min(y(from), y(to)),
                    band.bandwidth,
                    abs(y(to) - y(from)),
                )
            prev += s.value
            StepBar(s, rect, cumulative[i], s.value >= 0.0)
        }
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        val bars = barsAt(t)
        bars.forEachIndexed { i, bar ->
            val color =
                when {
                    i == 0 || i == bars.size - 1 -> style.colorFor(3)
                    bar.positive -> Rgba.fromHex("#06D6A0")
                    else -> Rgba.fromHex("#F72585")
                }
            if (bar.rect.height > 0.5) b.rect(bar.rect, Paint(color), 3.0)
            if (i > 0) {
                val prevBar = bars[i - 1]
                val y =
                    if (bars[i - 1].datum.value >= 0.0 || i == 1) {
                        prevBar.rect.top
                    } else {
                        prevBar.rect.bottom
                    }
                b.line(
                    Vec2(prevBar.rect.right, y),
                    Vec2(bar.rect.left, y),
                    Paint(style.axisColor, 1.2, false, dashOn = 4.0, dashOff = 4.0),
                )
            }
            b.text(
                bar.datum.label,
                Vec2(bar.rect.center.x - bar.datum.label.length * 3.6, plot.bottom + 18.0),
                style.labelSize,
                Paint(style.labelColor),
            )
        }
        return b.build(t, "waterfall")
    }
}

/** Heatmap grid fading in by diagonal wave; color ramp from values. */
class HeatmapEngine(
    private val values: List<List<Double>>, // rows x cols, any range
    private val plot: Rect2,
    private val ramp: ColorRamp = ColorRamp.heat(),
    private val style: ChartStyle = ChartStyle(),
) {
    fun cellRect(
        row: Int,
        col: Int,
    ): Rect2 {
        val rows = max(1, values.size)
        val cols = max(1, values.maxOfOrNull { it.size } ?: 1)
        val cw = plot.width / cols
        val ch = plot.height / rows
        return Rect2(plot.left + col * cw + 1.5, plot.top + row * ch + 1.5, cw - 3.0, ch - 3.0)
    }

    fun frameAt(t: Double): MotionFrame {
        val flat = values.flatten()
        val lo = flat.minOrNull() ?: 0.0
        val hi = flat.maxOrNull() ?: 1.0
        val b = FrameBuilder()
        values.forEachIndexed { r, row ->
            row.forEachIndexed { c, v ->
                val delay = (r + c) * 0.045
                val local = Easing.OUT_CUBIC.apply(windowProgress(t, delay, 0.45))
                if (local <= 0.0) return@forEachIndexed
                val f = inverseLerp(lo, hi, v)
                val rect = cellRect(r, c)
                val scaled =
                    Rect2(
                        rect.center.x - rect.width * local / 2.0,
                        rect.center.y - rect.height * local / 2.0,
                        rect.width * local,
                        rect.height * local,
                    )
                b.rect(scaled, Paint(ramp.colorAt(f).scaleAlpha(0.25 + 0.75 * local)), 3.0)
            }
        }
        return b.build(t, "heatmap")
    }
}

/** Funnel: trapezoid stages narrowing, conversion labels between stages. */
class FunnelEngine(
    private val stages: List<Datum>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
) {
    fun frameAt(t: Double): MotionFrame {
        if (stages.isEmpty()) return MotionFrame(t, emptyList(), "funnel")
        val b = FrameBuilder()
        val maxValue = max(1e-9, stages.maxOf { it.value })
        val stageH = plot.height / stages.size
        stages.forEachIndexed { i, s ->
            val local = Easing.OUT_CUBIC.apply(windowProgress(t, i * 0.16, 0.55))
            val wTop = s.value / maxValue * plot.width * local
            val nextValue = stages.getOrNull(i + 1)?.value ?: s.value * 0.82
            val wBottom = nextValue / maxValue * plot.width * local
            val y = plot.top + i * stageH
            val cx = plot.center.x
            val poly =
                listOf(
                    Vec2(cx - wTop / 2.0, y + 2.0),
                    Vec2(cx + wTop / 2.0, y + 2.0),
                    Vec2(cx + wBottom / 2.0, y + stageH - 2.0),
                    Vec2(cx - wBottom / 2.0, y + stageH - 2.0),
                )
            b.polygon(poly, Paint(style.colorFor(i, s).scaleAlpha(0.35 + 0.65 * local)))
            if (local > 0.4) {
                val label = "${s.label}  ${formatCompact(s.value)}"
                b.text(
                    label,
                    Vec2(cx - label.length * 4.4, y + stageH / 2.0 + 5.0),
                    style.valueSize,
                    Paint(Rgba.WHITE.scaleAlpha(local)),
                    bold = true,
                )
            }
            if (i > 0 && stages[i - 1].value > 0.0) {
                val conv = s.value / stages[i - 1].value * 100.0
                val text = "${conv.toInt()}%"
                b.text(
                    text,
                    Vec2(plot.right - 44.0, y + 4.0),
                    style.labelSize,
                    Paint(style.labelColor.scaleAlpha(local)),
                )
            }
        }
        return b.build(t, "funnel")
    }
}

/** Slope chart: before/after pairs with animated connecting lines. */
class SlopeEngine(
    private val pairs: List<Triple<String, Double, Double>>,
    private val plot: Rect2,
    private val style: ChartStyle = ChartStyle(),
    private val leftLabel: String = "Antes",
    private val rightLabel: String = "Después",
) {
    fun frameAt(t: Double): MotionFrame {
        if (pairs.isEmpty()) return MotionFrame(t, emptyList(), "slope")
        val all = pairs.flatMap { listOf(it.second, it.third) }
        val lo = all.min()
        val hi = all.max()
        val span = max(1e-9, hi - lo)

        fun y(v: Double): Double = plot.bottom - (v - lo) / span * plot.height
        val b = FrameBuilder()
        b.text(leftLabel, Vec2(plot.left - 8.0, plot.top - 12.0), style.labelSize, Paint(style.labelColor), bold = true)
        b.text(rightLabel, Vec2(plot.right - 52.0, plot.top - 12.0), style.labelSize, Paint(style.labelColor), bold = true)
        pairs.forEachIndexed { i, (label, a, c) ->
            val local = Easing.IN_OUT_CUBIC.apply(windowProgress(t, i * 0.1, 0.8))
            val from = Vec2(plot.left + 40.0, y(a))
            val to = Vec2(plot.right - 40.0, y(c))
            val head = from.lerpTo(to, local)
            val color = if (c >= a) Rgba.fromHex("#06D6A0") else Rgba.fromHex("#F72585")
            b.line(from, head, Paint(color, 2.8, false))
            b.circle(from, 4.5, Paint(color))
            if (local >= 1.0) b.circle(to, 4.5, Paint(color))
            b.text(
                "$label ${formatCompact(a)}",
                Vec2(plot.left - label.length * 7.0 - 26.0, from.y + 5.0),
                style.labelSize,
                Paint(style.labelColor),
            )
            if (local > 0.85) {
                b.text(
                    formatCompact(c),
                    Vec2(to.x + 10.0, to.y + 5.0),
                    style.labelSize,
                    Paint(style.labelColor.scaleAlpha((local - 0.85) / 0.15)),
                    bold = true,
                )
            }
        }
        return b.build(t, "slope")
    }
}
