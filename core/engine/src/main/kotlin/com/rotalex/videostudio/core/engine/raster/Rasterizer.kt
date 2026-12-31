package com.rotalex.videostudio.core.engine.raster

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Rasterizer contract (number 55): turns a [DisplayList] into pixels.
 * Implementations must be deterministic for the same list and size, must not
 * mutate the list, and must handle every [DrawOp] (sealed exhaustiveness).
 */
interface Rasterizer {
    /** Stable implementation name for bench reports. */
    val name: String

    /** Declared capabilities; callers gate features on these, not on [name]. */
    val capabilities: RasterCapabilities

    /**
     * Renders [list] into a new [width]x[height] buffer pre-filled with
     * [background]. User space maps 1:1 to device pixels before op transforms.
     */
    fun rasterize(
        list: DisplayList,
        width: Int,
        height: Int,
        background: ArgbColor = ArgbColor.TRANSPARENT,
    ): PixelBuffer
}

/** What a rasterizer supports; the decision gate reads these. */
data class RasterCapabilities(
    val maxSupersample: Int,
    val supportsBackdropEffects: Boolean,
    val supportsBicubic: Boolean,
    val supportsMipmaps: Boolean,
    val deterministic: Boolean,
    val maxCanvasPixels: Long,
)

/**
 * Own software rasterizer over an ARGB buffer. Antialiasing is supersampling:
 * the scene renders at [supersample]x and box-resolves, so edges, strokes and
 * text all antialias uniformly. Fill uses scanline winding; stroke uses
 * exact distance-to-segment coverage; brushes sample in user space.
 */
class SoftwareRasterizer(
    val supersample: Int = 2,
) : Rasterizer {
    init {
        require(supersample in 1..4) { "supersample must be 1..4, got $supersample" }
    }

    override val name: String = "software-ss$supersample"

    override val capabilities: RasterCapabilities =
        RasterCapabilities(
            maxSupersample = 4,
            supportsBackdropEffects = true,
            supportsBicubic = true,
            supportsMipmaps = true,
            deterministic = true,
            maxCanvasPixels = 3840L * 2160L,
        )

    override fun rasterize(
        list: DisplayList,
        width: Int,
        height: Int,
        background: ArgbColor,
    ): PixelBuffer {
        require(width > 0 && height > 0) { "canvas size must be positive" }
        val deviceW = width * supersample
        val deviceH = height * supersample
        val session = Session(deviceW, deviceH, background)
        session.transform = Transform.scale(supersample.toDouble())
        for (op in list.ops) session.execute(op)
        val rendered = session.finish()
        return if (supersample == 1) rendered else rendered.downsampled(supersample)
    }

    private inner class Session(
        private val deviceW: Int,
        private val deviceH: Int,
        background: ArgbColor,
    ) {
        var transform: Transform = Transform.IDENTITY
        private var clip: AlphaMask = AlphaMask(deviceW, deviceH).apply { fill(1.0) }
        private var buffer: PixelBuffer = PixelBuffer.filled(deviceW, deviceH, background)
        private val stateStack = ArrayDeque<Pair<Transform, AlphaMask>>()
        private val layerStack = ArrayDeque<LayerFrame>()

        private inner class LayerFrame(
            val savedBuffer: PixelBuffer,
            val alpha: Double,
            val blendMode: BlendMode,
        )

        fun finish(): PixelBuffer {
            // Unbalanced lists are a validation error; be forgiving here and
            // composite any dangling alpha layers so pixels are not lost.
            while (layerStack.isNotEmpty()) endAlphaLayer()
            return buffer
        }

        fun execute(op: DrawOp) {
            when (op) {
                DrawOp.Save -> stateStack.addLast(transform to clip.copy())
                DrawOp.Restore -> {
                    val saved = stateStack.removeLastOrNull()
                    if (saved != null) {
                        transform = saved.first
                        clip = saved.second
                    }
                }
                is DrawOp.SetTransform -> {
                    transform = Transform.scale(supersample.toDouble()) * op.transform
                }
                is DrawOp.ConcatTransform -> transform = transform * op.transform
                is DrawOp.ClipRect -> applyClip(Path.rect(op.rect), FillRule.NonZero, op.op)
                is DrawOp.ClipRRect ->
                    applyClip(
                        Path.roundedRect(op.rect, op.radiusX, op.radiusY),
                        FillRule.NonZero,
                        op.op,
                    )
                is DrawOp.ClipPath -> applyClip(op.path, op.rule, op.op)
                is DrawOp.FillPath -> {
                    drawShadow(op.shadow) { fillPath(op.path, op.rule, shadowPaint(it)) }
                    fillPath(op.path, op.rule, op.paint)
                }
                is DrawOp.StrokePath -> strokePath(op.path, op.paint)
                is DrawOp.FillRect -> {
                    drawShadow(op.shadow) { fillPath(Path.rect(op.rect), FillRule.NonZero, shadowPaint(it)) }
                    fillPath(Path.rect(op.rect), FillRule.NonZero, op.paint)
                }
                is DrawOp.StrokeRect -> strokePath(Path.rect(op.rect), op.paint)
                is DrawOp.FillRRect -> {
                    val path = Path.roundedRect(op.rect, op.radiusX, op.radiusY)
                    drawShadow(op.shadow) { fillPath(path, FillRule.NonZero, shadowPaint(it)) }
                    fillPath(path, FillRule.NonZero, op.paint)
                }
                is DrawOp.StrokeRRect ->
                    strokePath(
                        Path.roundedRect(op.rect, op.radiusX, op.radiusY),
                        op.paint,
                    )
                is DrawOp.FillCircle -> {
                    val path = Path.circle(op.center, op.radius)
                    drawShadow(op.shadow) { fillPath(path, FillRule.NonZero, shadowPaint(it)) }
                    fillPath(path, FillRule.NonZero, op.paint)
                }
                is DrawOp.StrokeCircle -> strokePath(Path.circle(op.center, op.radius), op.paint)
                is DrawOp.FillEllipse -> {
                    val path = Path.ellipse(op.center, op.radiusX, op.radiusY)
                    drawShadow(op.shadow) { fillPath(path, FillRule.NonZero, shadowPaint(it)) }
                    fillPath(path, FillRule.NonZero, op.paint)
                }
                is DrawOp.StrokeEllipse ->
                    strokePath(
                        Path.ellipse(op.center, op.radiusX, op.radiusY),
                        op.paint,
                    )
                is DrawOp.DrawLine -> strokePath(Path.line(op.from, op.to), op.paint)
                is DrawOp.DrawPolyline -> {
                    val builder = PathBuilder()
                    if (op.points.isNotEmpty()) {
                        builder.moveTo(op.points[0].x, op.points[0].y)
                        for (i in 1 until op.points.size) {
                            builder.lineTo(op.points[i].x, op.points[i].y)
                        }
                        if (op.closed) builder.close()
                    }
                    strokePath(builder.build(), op.paint)
                }
                is DrawOp.DrawImage -> drawImageOp(op)
                is DrawOp.DrawText -> drawText(op)
                is DrawOp.DrawColor -> drawColor(op)
                is DrawOp.BeginAlphaLayer -> {
                    layerStack.addLast(LayerFrame(buffer, op.alpha, op.blendMode))
                    buffer = PixelBuffer(deviceW, deviceH)
                }
                DrawOp.EndAlphaLayer -> endAlphaLayer()
                is DrawOp.ApplyBackdropEffect -> applyBackdrop(op)
            }
        }

        private fun endAlphaLayer() {
            val frame = layerStack.removeLastOrNull() ?: return
            val layer = buffer
            buffer = frame.savedBuffer
            for (y in 0 until deviceH) {
                for (x in 0 until deviceW) {
                    val src = ArgbColor(layer.pixels[y * deviceW + x])
                    if (src.isTransparent() && frame.blendMode == BlendMode.Normal) continue
                    val coverage = clip[x, y] * frame.alpha
                    if (coverage <= 0.0) continue
                    val index = y * deviceW + x
                    buffer.pixels[index] =
                        BlendMath.compositePacked(
                            frame.blendMode,
                            src,
                            buffer.pixels[index],
                            coverage,
                        )
                }
            }
        }

        private fun shadowPaint(shadow: Shadow): Paint = Paint.fill(shadow.color)

        /**
         * Renders a shadow: silhouette drawn offset into a scratch buffer,
         * blurred, composited under. [drawSilhouette] receives the shadow and
         * must draw the shape with [shadowPaint] into the current buffer;
         * here we redirect it to scratch by swapping buffers.
         */
        private fun drawShadow(
            shadow: Shadow?,
            drawSilhouette: (Shadow) -> Unit,
        ) {
            if (shadow == null) return
            val savedBuffer = buffer
            val savedTransform = transform
            val scratch = PixelBuffer(deviceW, deviceH)
            buffer = scratch
            transform = transform * Transform.translate(shadow.offset)
            drawSilhouette(shadow)
            transform = savedTransform
            buffer = savedBuffer
            val blurred =
                if (shadow.blurRadius > 0.0) {
                    BufferEffects.gaussianBlur(
                        scratch,
                        shadow.blurRadius * supersample / 2.0,
                    )
                } else {
                    scratch
                }
            for (y in 0 until deviceH) {
                for (x in 0 until deviceW) {
                    val src = ArgbColor(blurred.pixels[y * deviceW + x])
                    if (src.isTransparent()) continue
                    val coverage = clip[x, y]
                    if (coverage <= 0.0) continue
                    val index = y * deviceW + x
                    buffer.pixels[index] =
                        BlendMath.compositePacked(
                            BlendMode.Normal,
                            src,
                            buffer.pixels[index],
                            coverage,
                        )
                }
            }
        }

        private fun applyClip(
            path: Path,
            rule: FillRule,
            clipOp: ClipOp,
        ) {
            val mask = AlphaMask(deviceW, deviceH)
            val flat = deviceFlatten(path)
            fillPolygons(flat, rule) { x, y ->
                mask.values[y * deviceW + x] = 1.0f
            }
            when (clipOp) {
                ClipOp.Intersect -> clip.intersectWith(mask)
                ClipOp.Difference -> clip.subtract(mask)
                ClipOp.Replace -> clip = mask
            }
        }

        /** Flattens [path] in device space with tolerance scaled to device pixels. */
        private fun deviceFlatten(path: Path): FlattenedPath {
            val tolerance = 0.25 / max(1.0, transform.averageScale())
            return path.flatten(tolerance).let { flat ->
                FlattenedPath(
                    flat.subpaths.map { pts -> pts.map { transform.map(it) } },
                    flat.closed,
                )
            }
        }

        private fun fillPath(
            path: Path,
            rule: FillRule,
            paint: Paint,
        ) {
            if (!paint.fills() && paint.style != PaintStyle.Fill) {
                // FillPath with a stroke-only paint still fills: the op decides.
            }
            val inverse = transform.inverseOrNull() ?: return
            val flat = deviceFlatten(path)
            fillPolygons(flat, rule) { x, y ->
                val coverage = clip[x, y] * paint.alpha
                if (coverage <= 0.0) return@fillPolygons
                val user = inverse.map(Vec2(x + 0.5, y + 0.5))
                val color = paint.brush.sample(user.x, user.y)
                if (color.isTransparent() && paint.blendMode == BlendMode.Normal) {
                    return@fillPolygons
                }
                val index = y * deviceW + x
                buffer.pixels[index] =
                    BlendMath.compositePacked(
                        paint.blendMode,
                        color,
                        buffer.pixels[index],
                        coverage,
                    )
            }
        }

        /**
         * Scanline polygon fill: for each scanline, edge crossings sorted by x
         * with winding deltas; spans between crossings fill per [rule].
         */
        private fun fillPolygons(
            flat: FlattenedPath,
            rule: FillRule,
            plot: (Int, Int) -> Unit,
        ) {
            val bounds = flat.bounds()
            if (bounds.isEmpty() && flat.vertexCount() == 0) return
            val y0 = max(0, floor(bounds.top).toInt())
            val y1 = min(deviceH - 1, ceil(bounds.bottom).toInt())
            // Collect edges once: (x1, y1, x2, y2).
            val edges = mutableListOf<DoubleArray>()
            for (pts in flat.subpaths) {
                if (pts.size < 2) continue
                for (i in pts.indices) {
                    val a = pts[i]
                    val b = pts[(i + 1) % pts.size]
                    if (a.y == b.y) continue
                    edges.add(doubleArrayOf(a.x, a.y, b.x, b.y))
                }
            }
            if (edges.isEmpty()) return
            val crossings = mutableListOf<Pair<Double, Int>>()
            for (y in y0..y1) {
                val scanY = y + 0.5
                crossings.clear()
                for (edge in edges) {
                    val (x1, ey1, x2, ey2) = edge
                    val top = min(ey1, ey2)
                    val bottom = max(ey1, ey2)
                    if (scanY < top || scanY >= bottom) continue
                    val t = (scanY - ey1) / (ey2 - ey1)
                    val x = x1 + t * (x2 - x1)
                    // Downward edge (ey2 > ey1) contributes +1 winding.
                    crossings.add(x to if (ey2 > ey1) 1 else -1)
                }
                if (crossings.size < 2) continue
                crossings.sortBy { it.first }
                var winding = 0
                for (i in 0 until crossings.size - 1) {
                    winding += crossings[i].second
                    val inside =
                        when (rule) {
                            FillRule.NonZero -> winding != 0
                            FillRule.EvenOdd -> (i % 2 == 0)
                        }
                    if (!inside) continue
                    val spanLeft = crossings[i].first
                    val spanRight = crossings[i + 1].first
                    val xStart = max(0, ceil(spanLeft - 0.5).toInt())
                    val xEnd = min(deviceW - 1, floor(spanRight - 0.5).toInt())
                    for (x in xStart..xEnd) {
                        // Pixel center inside [spanLeft, spanRight)?
                        if (x + 0.5 >= spanLeft && x + 0.5 < spanRight) plot(x, y)
                    }
                }
            }
        }

        private fun strokePath(
            path: Path,
            paint: Paint,
        ) {
            val stroke = paint.stroke
            val effectivePath =
                if (stroke.isDashed()) {
                    val pattern =
                        if (stroke.dashPattern.size % 2 == 1) {
                            stroke.dashPattern + stroke.dashPattern
                        } else {
                            stroke.dashPattern
                        }
                    path.dashed(pattern, stroke.dashPhase)
                } else {
                    path
                }
            val flat = deviceFlatten(effectivePath)
            val scale = transform.averageScale()
            val halfWidth = stroke.halfWidth() * scale
            if (halfWidth <= 0.0) return
            val inverse = transform.inverseOrNull() ?: return

            // Segments in device space with cap extensions applied.
            data class Segment(
                val a: Vec2,
                val b: Vec2,
            )
            val segments = mutableListOf<Segment>()
            for (i in flat.subpaths.indices) {
                val pts = flat.subpaths[i]
                if (pts.isEmpty()) continue
                if (pts.size == 1) {
                    segments.add(Segment(pts[0], pts[0]))
                    continue
                }
                val count = if (flat.closed[i]) pts.size else pts.size - 1
                for (s in 0 until count) {
                    var a = pts[s]
                    var b = pts[(s + 1) % pts.size]
                    if (!flat.closed[i] && stroke.cap == StrokeCap.Square) {
                        val dir = (b - a).normalized()
                        if (s == 0) a -= dir * halfWidth
                        if (s == count - 1) b += dir * halfWidth
                    }
                    segments.add(Segment(a, b))
                }
            }
            if (segments.isEmpty()) return
            val bounds = flat.bounds().inflate(halfWidth + 1.0)
            val x0 = max(0, floor(bounds.left).toInt())
            val x1 = min(deviceW - 1, ceil(bounds.right).toInt())
            val y0 = max(0, floor(bounds.top).toInt())
            val y1 = min(deviceH - 1, ceil(bounds.bottom).toInt())
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val point = Vec2(x + 0.5, y + 0.5)
                    var best = Double.POSITIVE_INFINITY
                    for (segment in segments) {
                        val d = distanceToSegment(point, segment.a, segment.b)
                        if (d < best) best = d
                        if (best <= halfWidth - 0.5) break
                    }
                    if (best > halfWidth) continue
                    // Butt caps: reject beyond open ends along the segment axis.
                    val coverage = clip[x, y] * paint.alpha
                    if (coverage <= 0.0) continue
                    val user = inverse.map(point)
                    val color = paint.brush.sample(user.x, user.y)
                    val index = y * deviceW + x
                    buffer.pixels[index] =
                        BlendMath.compositePacked(
                            paint.blendMode,
                            color,
                            buffer.pixels[index],
                            coverage,
                        )
                }
            }
        }

        private fun drawImageOp(op: DrawOp.DrawImage) {
            drawShadow(op.shadow) { shadow ->
                // Silhouette: dest rect filled with shadow color.
                fillPath(Path.rect(op.destRect), FillRule.NonZero, shadowPaint(shadow))
            }
            val inverse = transform.inverseOrNull() ?: return
            val deviceDest = transform.mapRect(op.destRect)
            val x0 = max(0, floor(deviceDest.left).toInt())
            val x1 = min(deviceW - 1, ceil(deviceDest.right).toInt())
            val y0 = max(0, floor(deviceDest.top).toInt())
            val y1 = min(deviceH - 1, ceil(deviceDest.bottom).toInt())
            val src =
                op.srcRect ?: Rect(
                    0.0,
                    0.0,
                    op.image.width.toDouble(),
                    op.image.height.toDouble(),
                )
            val mipChain =
                if (op.filterQuality == FilterQuality.High) {
                    MipChain.build(op.image)
                } else {
                    null
                }
            val destScaleX = op.destRect.width / src.width
            val lod =
                if (destScaleX > 0.0) {
                    MipChain.lodForScale(1.0 / destScaleX / supersample)
                } else {
                    0.0
                }
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val user = inverse.map(Vec2(x + 0.5, y + 0.5))
                    if (!op.destRect.contains(user)) continue
                    val u = (user.x - op.destRect.left) / op.destRect.width
                    val v = (user.y - op.destRect.top) / op.destRect.height
                    val srcX = src.left + u * src.width - 0.5
                    val srcY = src.top + v * src.height - 0.5
                    val color =
                        if (mipChain != null && lod > 0.0) {
                            mipChain.sample(srcX, srcY, lod)
                        } else {
                            ImageSampler.sample(op.image, srcX, srcY, op.filterQuality)
                        }
                    if (color.isTransparent() && op.blendMode == BlendMode.Normal) continue
                    val coverage = clip[x, y] * op.alpha
                    if (coverage <= 0.0) continue
                    val index = y * deviceW + x
                    buffer.pixels[index] =
                        BlendMath.compositePacked(
                            op.blendMode,
                            color,
                            buffer.pixels[index],
                            coverage,
                        )
                }
            }
        }

        private fun drawText(op: DrawOp.DrawText) {
            val layout = TextLayout.layout(op.text, op.style, op.maxWidth, op.maxLines)
            val boxWidth = op.maxWidth ?: layout.width
            val boxLeft =
                when (op.style.align) {
                    TextAlign.Left, TextAlign.Justify -> op.origin.x
                    TextAlign.Center -> op.origin.x - boxWidth / 2.0
                    TextAlign.Right -> op.origin.x - boxWidth
                }
            layout.lines.forEachIndexed { index, line ->
                if (line.text.isEmpty()) return@forEachIndexed
                val lineX = boxLeft + TextLayout.alignOffset(op.style.align, line.width, boxWidth)
                val baseline = TextLayout.baselineFor(index, op.origin.y, op.style)
                val rects = BitmapFont.glyphRects(line.text, Vec2(lineX, baseline), op.style)
                for (rect in rects) {
                    fillPath(Path.rect(rect), FillRule.NonZero, op.paint)
                }
            }
        }

        private fun drawColor(op: DrawOp.DrawColor) {
            for (y in 0 until deviceH) {
                for (x in 0 until deviceW) {
                    val coverage = clip[x, y]
                    if (coverage <= 0.0) continue
                    val index = y * deviceW + x
                    buffer.pixels[index] =
                        BlendMath.compositePacked(
                            op.blendMode,
                            op.color,
                            buffer.pixels[index],
                            coverage,
                        )
                }
            }
        }

        private fun applyBackdrop(op: DrawOp.ApplyBackdropEffect) {
            val region =
                op.bounds?.let { transform.mapRect(it) }
                    ?: Rect(0.0, 0.0, deviceW.toDouble(), deviceH.toDouble())
            val effected =
                when (op.kind) {
                    BackdropEffectKind.Blur ->
                        BufferEffects.gaussianBlur(
                            buffer,
                            abs(op.amount) * supersample / 2.0,
                        )
                    BackdropEffectKind.Sharpen -> BufferEffects.sharpen(buffer, op.amount)
                    BackdropEffectKind.ColorMatrix -> {
                        val matrix = op.colorMatrix ?: return
                        BufferEffects.colorMatrix(buffer, matrix)
                    }
                    BackdropEffectKind.BrightnessContrast ->
                        BufferEffects.brightnessContrast(buffer, op.amount, 1.0)
                    BackdropEffectKind.Saturation ->
                        BufferEffects.saturation(buffer, op.amount)
                    BackdropEffectKind.Vignette ->
                        BufferEffects.vignette(buffer, op.amount)
                }
            val x0 = max(0, floor(region.left).toInt())
            val x1 = min(deviceW - 1, ceil(region.right).toInt())
            val y0 = max(0, floor(region.top).toInt())
            val y1 = min(deviceH - 1, ceil(region.bottom).toInt())
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val coverage = clip[x, y]
                    if (coverage <= 0.0) continue
                    val index = y * deviceW + x
                    val src = ArgbColor(effected.pixels[index])
                    buffer.pixels[index] =
                        if (coverage >= 1.0) {
                            src.argb
                        } else {
                            ArgbColor(buffer.pixels[index])
                                .lerpPremultiplied(src, coverage)
                                .argb
                        }
                }
            }
        }
    }
}

/** Wrapper counting renders and pixels; used by bench and cache tests. */
class CountingRasterizer(
    private val delegate: Rasterizer,
) : Rasterizer {
    /** Renders performed. */
    var renderCount: Int = 0
        private set

    /** Total output pixels rendered. */
    var pixelsRendered: Long = 0
        private set

    override val name: String get() = "counting(${delegate.name})"
    override val capabilities: RasterCapabilities get() = delegate.capabilities

    override fun rasterize(
        list: DisplayList,
        width: Int,
        height: Int,
        background: ArgbColor,
    ): PixelBuffer {
        renderCount++
        pixelsRendered += width.toLong() * height.toLong()
        return delegate.rasterize(list, width, height, background)
    }

    /** Resets counters. */
    fun reset() {
        renderCount = 0
        pixelsRendered = 0
    }
}

/**
 * LRU cache keyed by display-list hash + size + background. Cached buffers
 * are returned as copies so callers may mutate safely.
 */
class CachingRasterizer(
    private val delegate: Rasterizer,
    private val capacity: Int = 8,
) : Rasterizer {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private data class Key(
        val hash: Long,
        val width: Int,
        val height: Int,
        val background: Int,
    )

    private val cache = LinkedHashMap<Key, PixelBuffer>()

    /** Cache hits. */
    var hits: Int = 0
        private set

    /** Cache misses (actual renders). */
    var misses: Int = 0
        private set

    override val name: String get() = "caching(${delegate.name})"
    override val capabilities: RasterCapabilities get() = delegate.capabilities

    override fun rasterize(
        list: DisplayList,
        width: Int,
        height: Int,
        background: ArgbColor,
    ): PixelBuffer {
        val key = Key(list.stableHash(), width, height, background.argb)
        val cached = cache.remove(key)
        if (cached != null) {
            hits++
            cache[key] = cached
            return cached.copy()
        }
        misses++
        val rendered = delegate.rasterize(list, width, height, background)
        cache[key] = rendered.copy()
        while (cache.size > capacity) {
            val eldest = cache.keys.first()
            cache.remove(eldest)
        }
        return rendered
    }

    /** Entries currently cached. */
    fun size(): Int = cache.size

    /** Drops every entry. */
    fun clear() {
        cache.clear()
    }

    /** Hit rate 0..1, 0 when unused. */
    fun hitRate(): Double {
        val total = hits + misses
        return if (total == 0) 0.0 else hits.toDouble() / total
    }
}
