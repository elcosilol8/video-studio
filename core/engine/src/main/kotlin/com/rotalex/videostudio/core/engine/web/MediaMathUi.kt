package com.rotalex.videostudio.core.engine.web

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Media/UI math for the web editor (#91): waveform peaks, thumbnail strips,
 *  virtualized lists/grids, histogram/scopes summaries, audio metering. */
object Waveform {
    data class Peak(
        val min: Float,
        val max: Float,
        val rms: Float,
    )

    /** Downsamples PCM to one peak per pixel column. Deterministic, single pass. */
    fun peaks(
        samples: FloatArray,
        columns: Int,
    ): List<Peak> {
        require(columns > 0)
        if (samples.isEmpty()) return List(columns) { Peak(0f, 0f, 0f) }
        val perColumn = max(1, samples.size / columns)
        return (0 until columns).map { column ->
            val start = column * perColumn
            val end =
                if (column == columns - 1) {
                    samples.size
                } else {
                    min(samples.size, start + perColumn)
                }
            var mn = Float.MAX_VALUE
            var mx = -Float.MAX_VALUE
            var sumSq = 0.0
            for (i in start until end) {
                val s = samples[i]
                if (s < mn) mn = s
                if (s > mx) mx = s
                sumSq += s * s
            }
            val count = max(1, end - start)
            Peak(
                if (mn == Float.MAX_VALUE) 0f else mn,
                if (mx == -Float.MAX_VALUE) 0f else mx,
                sqrt(sumSq / count).toFloat(),
            )
        }
    }

    fun toDb(amplitude: Double): Double = if (amplitude <= 0) -120.0 else 20 * kotlin.math.log10(amplitude)

    fun fromDb(db: Double): Double = Math.pow(10.0, db / 20)

    /** Integrated loudness approximation (mean square, no K-weighting) for meters. */
    fun integratedLufs(samples: FloatArray): Double {
        if (samples.isEmpty()) return -120.0
        val meanSquare = samples.sumOf { (it * it).toDouble() } / samples.size
        return if (meanSquare <= 0) -120.0 else -0.691 + 10 * kotlin.math.log10(meanSquare)
    }

    fun truePeakDb(samples: FloatArray): Double {
        var peak = 0.0
        for (s in samples) peak = max(peak, abs(s.toDouble()))
        return toDb(peak)
    }

    data class MeterReading(
        val peakDb: Double,
        val rmsDb: Double,
        val clipping: Boolean,
    )

    fun meter(
        samples: FloatArray,
        previousPeakDb: Double,
        decayDbPerSecond: Double,
        dtMs: Long,
    ): MeterReading {
        val peak = truePeakDb(samples)
        val held = max(peak, previousPeakDb - decayDbPerSecond * dtMs / 1000)
        val rms =
            if (samples.isEmpty()) {
                -120.0
            } else {
                toDb(sqrt(samples.sumOf { (it * it).toDouble() } / samples.size))
            }
        return MeterReading(held, rms, peak >= -0.3)
    }
}

object ThumbnailStrip {
    /** Which source frames to show across a clip at the current zoom. */
    fun framesForClip(
        clip: Clip,
        pxPerFrame: Double,
        thumbWidthPx: Int = 96,
    ): List<Long> {
        val clipPx = clip.durationFrames * pxPerFrame
        val count = max(1, (clipPx / thumbWidthPx).toInt())
        if (count == 1) return listOf(clip.startFrame)
        return (0 until count).map { i ->
            clip.startFrame + clip.durationFrames * i / count
        }
    }

    fun sourceFrame(
        clip: Clip,
        timelineFrame: Long,
    ): Long = clip.sourceInFrame + ((timelineFrame - clip.startFrame) * clip.speed).toLong()

    fun cacheKey(
        assetId: String,
        sourceFrame: Long,
        widthPx: Int,
    ): String = "thumb:$assetId:$sourceFrame:$widthPx"
}

class VirtualList(
    val itemHeightPx: Int,
    val overscan: Int = 5,
) {
    data class Window(
        val firstIndex: Int,
        val lastIndex: Int,
        val offsetTopPx: Int,
        val totalHeightPx: Int,
    )

    fun window(
        scrollTopPx: Int,
        viewportHeightPx: Int,
        itemCount: Int,
    ): Window {
        if (itemCount <= 0) return Window(0, -1, 0, 0)
        val first = max(0, scrollTopPx / itemHeightPx - overscan)
        val last =
            min(
                itemCount - 1,
                (scrollTopPx + viewportHeightPx) / itemHeightPx + overscan,
            )
        return Window(first, last, first * itemHeightPx, itemCount * itemHeightPx)
    }

    fun scrollToIndex(
        index: Int,
        viewportHeightPx: Int,
        align: String = "start",
    ): Int =
        when (align) {
            "end" -> max(0, (index + 1) * itemHeightPx - viewportHeightPx)
            "center" -> max(0, index * itemHeightPx - viewportHeightPx / 2 + itemHeightPx / 2)
            else -> index * itemHeightPx
        }
}

class VirtualGrid(
    val cellWidthPx: Int,
    val cellHeightPx: Int,
    val gapPx: Int = 12,
    val overscanRows: Int = 2,
) {
    fun columns(containerWidthPx: Int): Int = max(1, (containerWidthPx + gapPx) / (cellWidthPx + gapPx))

    fun rows(
        itemCount: Int,
        containerWidthPx: Int,
    ): Int {
        val cols = columns(containerWidthPx)
        return (itemCount + cols - 1) / cols
    }

    data class Window(
        val firstIndex: Int,
        val lastIndex: Int,
        val totalHeightPx: Int,
        val columns: Int,
    )

    fun window(
        scrollTopPx: Int,
        viewportHeightPx: Int,
        itemCount: Int,
        containerWidthPx: Int,
    ): Window {
        val cols = columns(containerWidthPx)
        val rowHeight = cellHeightPx + gapPx
        val totalRows = rows(itemCount, containerWidthPx)
        val firstRow = max(0, scrollTopPx / rowHeight - overscanRows)
        val lastRow =
            min(
                totalRows - 1,
                (scrollTopPx + viewportHeightPx) / rowHeight + overscanRows,
            )
        return Window(
            firstRow * cols,
            min(itemCount - 1, (lastRow + 1) * cols - 1),
            totalRows * rowHeight - gapPx,
            cols,
        )
    }
}

object Histogram {
    /** 256-bin luma histogram + clipped shadow/highlight fractions. */
    data class Result(
        val bins: IntArray,
        val shadowClipFraction: Double,
        val highlightClipFraction: Double,
        val mean: Double,
    ) {
        override fun equals(other: Any?) = other is Result && bins.contentEquals(other.bins)

        override fun hashCode() = bins.contentHashCode()
    }

    fun luma(pixels: IntArray): Result {
        val bins = IntArray(256)
        var sum = 0L
        for (pixel in pixels) {
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val y = (0.2126 * r + 0.7152 * g + 0.0722 * b).toInt().coerceIn(0, 255)
            bins[y]++
            sum += y
        }
        val total = max(1, pixels.size)
        return Result(
            bins,
            bins[0].toDouble() / total,
            bins[255].toDouble() / total,
            sum.toDouble() / total,
        )
    }

    fun rgb(pixels: IntArray): Triple<IntArray, IntArray, IntArray> {
        val r = IntArray(256)
        val g = IntArray(256)
        val b = IntArray(256)
        for (pixel in pixels) {
            r[(pixel shr 16) and 0xFF]++
            g[(pixel shr 8) and 0xFF]++
            b[pixel and 0xFF]++
        }
        return Triple(r, g, b)
    }
}

object Dashboard {
    data class Stat(
        val label: String,
        val value: String,
        val deltaPercent: Double?,
        val sparkline: List<Double>,
    )

    fun sparklinePoints(
        values: List<Double>,
        widthPx: Int,
        heightPx: Int,
    ): List<Pair<Double, Double>> {
        if (values.isEmpty()) return emptyList()
        val minV = values.min()
        val maxV = values.max()
        val range = if (maxV - minV == 0.0) 1.0 else maxV - minV
        return values.mapIndexed { index, value ->
            val x =
                if (values.size == 1) {
                    widthPx / 2.0
                } else {
                    index.toDouble() / (values.size - 1) * widthPx
                }
            val y = heightPx - (value - minV) / range * heightPx
            x to y
        }
    }

    fun deltaPercent(
        current: Double,
        previous: Double,
    ): Double? = if (previous == 0.0) null else (current - previous) / abs(previous) * 100

    fun greeting(
        hourLocal: Int,
        locale: String = "es",
    ): String {
        val es = locale.startsWith("es")
        return when (hourLocal) {
            in 6..11 -> if (es) "Buen día" else "Good morning"
            in 12..19 -> if (es) "Buenas tardes" else "Good afternoon"
            else -> if (es) "Buenas noches" else "Good evening"
        }
    }
}
