package com.rotalex.videostudio.core.engine.engine2.encode

import com.rotalex.videostudio.core.engine.engine2.cas.Canvas
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.core.Rational

/**
 * Thumbnail and sprite-sheet planning: which frames become covers,
 * previews and scrub sprites, at which sizes. Frame selection avoids
 * black/fade frames by scoring supplied frame statistics; layout math is
 * exact so sprite coordinates match the generated sheet.
 */

data class FrameStats(
    val frame: Long,
    val meanLuma: Double,
    val lumaVariance: Double,
    val sharpness: Double,
    val faceScore: Double = 0.0,
) {
    init {
        require(meanLuma in 0.0..1.0 && lumaVariance >= 0.0 && sharpness >= 0.0)
    }

    /** Cover-worthiness: bright enough, detailed, sharp, faces preferred. */
    fun coverScore(): Double {
        val brightness = 1.0 - kotlin.math.abs(meanLuma - 0.55) * 1.6
        val detail = minOf(1.0, lumaVariance * 8.0)
        val sharp = minOf(1.0, sharpness)
        return (brightness.coerceAtLeast(0.0) * 0.35 + detail * 0.3 + sharp * 0.2 + faceScore * 0.15)
    }

    val isNearBlack: Boolean get() = meanLuma < 0.03
    val isNearWhite: Boolean get() = meanLuma > 0.97
}

object ThumbnailPlanner {
    /** Best cover frame from candidates, excluding near-black/white. */
    fun pickCover(candidates: List<FrameStats>): FrameStats? =
        candidates
            .filter { !it.isNearBlack && !it.isNearWhite }
            .maxWithOrNull(compareBy<FrameStats> { it.coverScore() }.thenBy { -it.frame })

    /**
     * Evenly spaced preview frames with a minimum separation, preferring
     * higher scores within each bucket.
     */
    fun pickPreviews(
        candidates: List<FrameStats>,
        count: Int,
        totalFrames: Long,
    ): List<FrameStats> {
        require(count >= 1 && totalFrames > 0)
        if (candidates.isEmpty()) return emptyList()
        val bucketSize = totalFrames.toDouble() / count
        val picked = mutableListOf<FrameStats>()
        for (bucket in 0 until count) {
            val start = bucket * bucketSize
            val end = (bucket + 1) * bucketSize
            val inBucket = candidates.filter { it.frame >= start && it.frame < end }
            val best =
                inBucket.maxWithOrNull(
                    compareBy<FrameStats> { it.coverScore() }.thenBy { -it.frame },
                )
            if (best != null) picked += best
        }
        return picked.sortedBy { it.frame }
    }

    data class SpriteSheet(
        val columns: Int,
        val rows: Int,
        val thumbWidth: Int,
        val thumbHeight: Int,
        val frames: List<Long>,
    ) {
        val sheetWidth: Int get() = columns * thumbWidth
        val sheetHeight: Int get() = rows * thumbHeight

        fun cellOf(index: Int): Pair<Int, Int> {
            require(index in frames.indices)
            return (index % columns) to (index / columns)
        }

        fun uvOf(index: Int): DoubleArray {
            val (col, row) = cellOf(index)
            return doubleArrayOf(
                col.toDouble() / columns,
                row.toDouble() / rows,
                (col + 1).toDouble() / columns,
                (row + 1).toDouble() / rows,
            )
        }

        /** Frame shown for a scrub position in [0,1]. */
        fun frameAtPosition(position: Double): Long {
            if (frames.isEmpty()) return 0
            val index =
                (position.coerceIn(0.0, 1.0) * frames.size)
                    .toInt()
                    .coerceAtMost(frames.lastIndex)
            return frames[index]
        }
    }

    fun planSpriteSheet(
        totalFrames: Long,
        intervalFrames: Long,
        canvas: Canvas,
        thumbDensity: Density,
        columns: Int = 10,
    ): SpriteSheet {
        require(totalFrames > 0 && intervalFrames > 0 && columns >= 1)
        val frames = mutableListOf<Long>()
        var frame = 0L
        while (frame < totalFrames) {
            frames += frame
            frame += intervalFrames
        }
        val rows = (frames.size + columns - 1) / columns
        return SpriteSheet(
            columns = columns,
            rows = maxOf(1, rows),
            thumbWidth = canvas.pixelWidth(thumbDensity),
            thumbHeight = canvas.pixelHeight(thumbDensity),
            frames = frames,
        )
    }

    /** Rendition sizes for a cover image at standard densities. */
    fun coverRenditions(canvas: Canvas): List<Pair<String, Pair<Int, Int>>> =
        listOf(
            "full" to (canvas.pixelWidth(Density.X1) to canvas.pixelHeight(Density.X1)),
            "half" to (canvas.pixelWidth(Density.of(1, 2)) to canvas.pixelHeight(Density.of(1, 2))),
            "quarter" to (canvas.pixelWidth(Density.of(1, 4)) to canvas.pixelHeight(Density.of(1, 4))),
            "grid" to (canvas.pixelWidth(Density.of(1, 3)) to canvas.pixelHeight(Density.of(1, 3))),
        )

    /** Grid-safe crop: center 3:4 region of a 9:16 cover (profile grid). */
    fun gridCrop(canvas: Canvas): IntArray {
        val targetAspect = Rational(3, 4)
        val canvasAspect = canvas.aspect
        return if (canvasAspect > targetAspect) {
            val cropWidth = (Rational.of(canvas.height.toLong()) * targetAspect).floorToLong().toInt()
            intArrayOf((canvas.width - cropWidth) / 2, 0, cropWidth, canvas.height)
        } else {
            val cropHeight = (Rational.of(canvas.width.toLong()) / targetAspect).floorToLong().toInt()
            intArrayOf(0, (canvas.height - cropHeight) / 2, canvas.width, cropHeight)
        }
    }
}
