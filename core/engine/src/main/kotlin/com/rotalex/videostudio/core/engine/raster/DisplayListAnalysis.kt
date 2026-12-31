package com.rotalex.videostudio.core.engine.raster

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Display-list analysis: relative cost estimation, tile partitioning for
 * parallel/partial rendering, and dirty-rect diffing between frames.
 */

/** Relative cost estimate for a list; units are "solid filled pixels". */
data class CostEstimate(
    val totalUnits: Double,
    val fillUnits: Double,
    val strokeUnits: Double,
    val imageUnits: Double,
    val textUnits: Double,
    val backdropUnits: Double,
    val opCount: Int,
) {
    /** Dominant cost category name. */
    fun dominant(): String {
        val categories =
            listOf(
                "fill" to fillUnits,
                "stroke" to strokeUnits,
                "image" to imageUnits,
                "text" to textUnits,
                "backdrop" to backdropUnits,
            )
        return categories.maxByOrNull { it.second }?.first ?: "none"
    }
}

/** Estimates relative render cost without rendering. */
object DisplayListCost {
    /** Cost of one op given a canvas area for unbounded ops. */
    fun opCost(
        op: DrawOp,
        canvasArea: Double,
    ): Double {
        val area = op.bounds()?.area() ?: canvasArea
        return when (op) {
            is DrawOp.FillPath ->
                area * op.paint.brush.relativeCost() *
                    shadowFactor(op.shadow)
            is DrawOp.FillRect ->
                area * op.paint.brush.relativeCost() *
                    shadowFactor(op.shadow)
            is DrawOp.FillRRect ->
                area * op.paint.brush.relativeCost() *
                    shadowFactor(op.shadow)
            is DrawOp.FillCircle ->
                area * 0.785 * op.paint.brush.relativeCost() *
                    shadowFactor(op.shadow)
            is DrawOp.FillEllipse ->
                area * 0.785 * op.paint.brush.relativeCost() *
                    shadowFactor(op.shadow)
            is DrawOp.StrokePath ->
                strokeArea(op.path.length(), op.paint) *
                    op.paint.brush.relativeCost()
            is DrawOp.StrokeRect ->
                strokeArea(
                    2.0 * (op.rect.width + op.rect.height),
                    op.paint,
                ) * op.paint.brush.relativeCost()
            is DrawOp.StrokeRRect ->
                strokeArea(
                    2.0 * (op.rect.width + op.rect.height),
                    op.paint,
                ) * op.paint.brush.relativeCost()
            is DrawOp.StrokeCircle ->
                strokeArea(
                    2.0 * kotlin.math.PI * op.radius,
                    op.paint,
                ) * op.paint.brush.relativeCost()
            is DrawOp.StrokeEllipse ->
                strokeArea(
                    kotlin.math.PI * (op.radiusX + op.radiusY),
                    op.paint,
                ) * op.paint.brush.relativeCost()
            is DrawOp.DrawLine ->
                strokeArea(
                    op.from.distanceTo(op.to),
                    op.paint,
                ) * op.paint.brush.relativeCost()
            is DrawOp.DrawPolyline ->
                strokeArea(
                    polylineLength(op.points, op.closed),
                    op.paint,
                ) * op.paint.brush.relativeCost()
            is DrawOp.DrawImage ->
                area *
                    when (op.filterQuality) {
                        FilterQuality.None -> 1.5
                        FilterQuality.Low -> 3.0
                        FilterQuality.Medium -> 8.0
                        FilterQuality.High -> 9.0
                    } * shadowFactor(op.shadow)
            is DrawOp.DrawText -> {
                val glyphArea =
                    op.text.count { it != ' ' && it != '\n' } *
                        op.style.fontSize * op.style.fontSize * 0.35
                glyphArea * op.paint.brush.relativeCost()
            }
            is DrawOp.DrawColor -> canvasArea
            is DrawOp.ApplyBackdropEffect ->
                area *
                    when (op.kind) {
                        BackdropEffectKind.Blur -> 12.0
                        BackdropEffectKind.Sharpen -> 6.0
                        BackdropEffectKind.ColorMatrix -> 4.0
                        BackdropEffectKind.BrightnessContrast -> 3.0
                        BackdropEffectKind.Saturation -> 4.0
                        BackdropEffectKind.Vignette -> 3.0
                    }
            is DrawOp.BeginAlphaLayer -> area * 1.5
            is DrawOp.ClipPath -> area * 0.5
            is DrawOp.ClipRect, is DrawOp.ClipRRect -> area * 0.1
            else -> 0.0
        }
    }

    private fun strokeArea(
        length: Double,
        paint: Paint,
    ): Double = length * max(1.0, paint.stroke.width)

    private fun shadowFactor(shadow: Shadow?): Double = if (shadow == null) 1.0 else 1.0 + min(6.0, shadow.blurRadius * 0.35)

    /** Total estimate for [list] on a [canvasWidth]x[canvasHeight] canvas. */
    fun estimate(
        list: DisplayList,
        canvasWidth: Int,
        canvasHeight: Int,
    ): CostEstimate {
        val canvasArea = canvasWidth.toDouble() * canvasHeight.toDouble()
        var fill = 0.0
        var stroke = 0.0
        var image = 0.0
        var text = 0.0
        var backdrop = 0.0
        for (op in list.ops) {
            val cost = opCost(op, canvasArea)
            when (op) {
                is DrawOp.FillPath, is DrawOp.FillRect, is DrawOp.FillRRect,
                is DrawOp.FillCircle, is DrawOp.FillEllipse, is DrawOp.DrawColor,
                -> fill += cost
                is DrawOp.StrokePath, is DrawOp.StrokeRect, is DrawOp.StrokeRRect,
                is DrawOp.StrokeCircle, is DrawOp.StrokeEllipse,
                is DrawOp.DrawLine, is DrawOp.DrawPolyline,
                -> stroke += cost
                is DrawOp.DrawImage -> image += cost
                is DrawOp.DrawText -> text += cost
                is DrawOp.ApplyBackdropEffect -> backdrop += cost
                else -> fill += cost
            }
        }
        return CostEstimate(
            totalUnits = fill + stroke + image + text + backdrop,
            fillUnits = fill,
            strokeUnits = stroke,
            imageUnits = image,
            textUnits = text,
            backdropUnits = backdrop,
            opCount = list.size,
        )
    }

    /** Overdraw factor: estimated filled area over canvas area. */
    fun overdraw(
        list: DisplayList,
        canvasWidth: Int,
        canvasHeight: Int,
    ): Double {
        val canvasArea = canvasWidth.toDouble() * canvasHeight.toDouble()
        if (canvasArea == 0.0) return 0.0
        return estimate(list, canvasWidth, canvasHeight).totalUnits / canvasArea
    }
}

/** One tile of a partitioned canvas. */
data class Tile(
    val column: Int,
    val row: Int,
    val rect: Rect,
) {
    /** Stable tile id "col,row". */
    fun id(): String = "$column,$row"
}

/** Tile partitioning and per-tile op assignment. */
object Tiling {
    /** Grid of [tileSize] tiles covering [width]x[height]; edge tiles shrink. */
    fun tiles(
        width: Int,
        height: Int,
        tileSize: Int,
    ): List<Tile> {
        require(tileSize > 0) { "tileSize must be positive" }
        val result = mutableListOf<Tile>()
        var row = 0
        var y = 0
        while (y < height) {
            var column = 0
            var x = 0
            while (x < width) {
                result.add(
                    Tile(
                        column,
                        row,
                        Rect(
                            x.toDouble(),
                            y.toDouble(),
                            min(width, x + tileSize).toDouble(),
                            min(height, y + tileSize).toDouble(),
                        ),
                    ),
                )
                x += tileSize
                column++
            }
            y += tileSize
            row++
        }
        return result
    }

    /**
     * Assigns ops to tiles by bounds. State ops (save/clip/transform/layer)
     * go to every tile so each tile's list is self-contained; unbounded
     * drawing ops (drawColor, backdrop) also go everywhere. Order preserved.
     */
    fun partition(
        list: DisplayList,
        width: Int,
        height: Int,
        tileSize: Int,
    ): Map<Tile, DisplayList> {
        val tileList = tiles(width, height, tileSize)
        val buckets = tileList.associateWith { mutableListOf<DrawOp>() }
        for (op in list.ops) {
            val bounds = op.bounds()
            val everywhere =
                bounds == null ||
                    op is DrawOp.Save ||
                    op is DrawOp.Restore ||
                    op is DrawOp.SetTransform ||
                    op is DrawOp.ConcatTransform ||
                    op is DrawOp.ClipRect ||
                    op is DrawOp.ClipRRect ||
                    op is DrawOp.ClipPath ||
                    op is DrawOp.BeginAlphaLayer ||
                    op is DrawOp.EndAlphaLayer ||
                    op is DrawOp.DrawColor ||
                    op is DrawOp.ApplyBackdropEffect
            for (tile in tileList) {
                if (everywhere || bounds!!.intersects(tile.rect)) {
                    buckets.getValue(tile).add(op)
                }
            }
        }
        return buckets.mapValues { (_, ops) -> DisplayList(ops) }
    }

    /** Tiles intersecting any of [rects]. */
    fun tilesForRects(
        rects: List<Rect>,
        width: Int,
        height: Int,
        tileSize: Int,
    ): List<Tile> =
        tiles(width, height, tileSize).filter { tile ->
            rects.any { it.intersects(tile.rect) }
        }
}

/** Dirty-region computation between two frames' display lists. */
object DirtyRegions {
    /**
     * Rects that may differ between [old] and [new]: bounds of ops whose
     * canonical form changed at the same index, plus added/removed ops.
     * Returns null when a full redraw is required (backdrop reads, drawColor
     * change, or structural state changes that make bounds unreliable).
     */
    fun diff(
        old: DisplayList,
        new: DisplayList,
    ): List<Rect>? {
        if (old.readsBackdrop() || new.readsBackdrop()) return null
        val dirty = mutableListOf<Rect>()
        val maxSize = max(old.size, new.size)
        for (i in 0 until maxSize) {
            val oldOp = old.ops.getOrNull(i)
            val newOp = new.ops.getOrNull(i)
            if (oldOp == newOp) continue
            for (op in listOfNotNull(oldOp, newOp)) {
                when (op) {
                    is DrawOp.DrawColor -> return null
                    is DrawOp.SetTransform, is DrawOp.ConcatTransform,
                    is DrawOp.ClipRect, is DrawOp.ClipRRect, is DrawOp.ClipPath,
                    is DrawOp.BeginAlphaLayer, is DrawOp.EndAlphaLayer,
                    DrawOp.Save, DrawOp.Restore,
                    -> return null
                    else -> op.bounds()?.let { if (!it.isEmpty()) dirty.add(it) }
                }
            }
        }
        return mergeRects(dirty)
    }

    /** Merges overlapping/touching rects until stable. */
    fun mergeRects(
        rects: List<Rect>,
        gap: Double = 0.0,
    ): List<Rect> {
        if (rects.isEmpty()) return emptyList()
        val result = rects.filter { !it.isEmpty() }.toMutableList()
        var merged = true
        while (merged) {
            merged = false
            outer@ for (i in result.indices) {
                for (j in i + 1 until result.size) {
                    if (result[i].inflate(gap).intersects(result[j].inflate(gap)) ||
                        result[i].inflate(gap).contains(result[j]) ||
                        result[j].inflate(gap).contains(result[i])
                    ) {
                        result[i] = result[i].union(result[j])
                        result.removeAt(j)
                        merged = true
                        break@outer
                    }
                }
            }
        }
        return result.sortedWith(compareBy({ it.top }, { it.left }))
    }

    /** Total dirty area as a fraction of the canvas. */
    fun dirtyFraction(
        rects: List<Rect>,
        canvasWidth: Int,
        canvasHeight: Int,
    ): Double {
        val canvasArea = canvasWidth.toDouble() * canvasHeight.toDouble()
        if (canvasArea == 0.0) return 0.0
        return min(1.0, rects.sumOf { it.area() } / canvasArea)
    }

    /** True when partial redraw is worthwhile (dirty fraction below [threshold]). */
    fun partialRedrawWorthwhile(
        rects: List<Rect>?,
        canvasWidth: Int,
        canvasHeight: Int,
        threshold: Double = 0.6,
    ): Boolean {
        if (rects == null) return false
        return dirtyFraction(rects, canvasWidth, canvasHeight) < threshold
    }

    /** Snaps rects outward to a [grid] (tile alignment for partial renders). */
    fun snapToGrid(
        rects: List<Rect>,
        grid: Int,
    ): List<Rect> {
        require(grid > 0) { "grid must be positive" }
        return rects.map { rect ->
            Rect(
                (kotlin.math.floor(rect.left / grid) * grid),
                (kotlin.math.floor(rect.top / grid) * grid),
                ceil(rect.right / grid) * grid,
                ceil(rect.bottom / grid) * grid,
            )
        }
    }
}
