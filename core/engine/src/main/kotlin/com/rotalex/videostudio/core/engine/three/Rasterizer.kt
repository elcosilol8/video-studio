package com.rotalex.videostudio.core.engine.three

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * RGBA8 software framebuffer with a float depth buffer. This is the
 * 2.5D compositing target: 3D layers rasterise here, then the buffer is
 * handed to the 2D compositor as one layer image.
 */
public class FrameBuffer(
    public val width: Int,
    public val height: Int,
) {
    init {
        require(width > 0 && height > 0) { "framebuffer size must be positive" }
    }

    /** Packed 0xAARRGGBB pixels, row-major, origin top-left. */
    public val pixels: IntArray = IntArray(width * height)

    /** NDC depth per pixel; +infinity = untouched. Smaller is closer. */
    public val depth: FloatArray = FloatArray(width * height) { Float.POSITIVE_INFINITY }

    public fun clear(colorArgb: Int = 0) {
        pixels.fill(colorArgb)
        depth.fill(Float.POSITIVE_INFINITY)
    }

    public fun index(
        x: Int,
        y: Int,
    ): Int = y * width + x

    public fun inBounds(
        x: Int,
        y: Int,
    ): Boolean = x in 0 until width && y in 0 until height

    public fun pixelAt(
        x: Int,
        y: Int,
    ): Int = pixels[index(x, y)]

    public fun depthAt(
        x: Int,
        y: Int,
    ): Float = depth[index(x, y)]

    /** Source-over blends [argb] at (x, y) without depth testing. */
    public fun blendPixel(
        x: Int,
        y: Int,
        argb: Int,
    ) {
        if (!inBounds(x, y)) return
        val idx = index(x, y)
        pixels[idx] = sourceOver(pixels[idx], argb)
    }

    /** Depth-tested write; returns true when the fragment won. */
    public fun writeDepthTested(
        x: Int,
        y: Int,
        argb: Int,
        fragmentDepth: Float,
    ): Boolean {
        if (!inBounds(x, y)) return false
        val idx = index(x, y)
        if (fragmentDepth >= depth[idx]) return false
        depth[idx] = fragmentDepth
        pixels[idx] = sourceOver(pixels[idx], argb)
        return true
    }

    /** Counts pixels whose alpha is non-zero (coverage diagnostics). */
    public fun coveredPixelCount(): Int = pixels.count { (it ushr 24) != 0 }

    /** Tight bounds of non-transparent pixels, or null when empty. */
    public fun contentBounds(): IntArray? {
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if ((pixels[index(x, y)] ushr 24) != 0) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX < 0) null else intArrayOf(minX, minY, maxX, maxY)
    }
}

/** Source-over alpha compositing of packed ARGB values. */
public fun sourceOver(
    destination: Int,
    source: Int,
): Int {
    val sourceAlpha = (source ushr 24) and 0xFF
    if (sourceAlpha == 0) return destination
    if (sourceAlpha == 255) return source
    val destAlpha = (destination ushr 24) and 0xFF
    val sa = sourceAlpha / 255.0
    val da = destAlpha / 255.0
    val outAlpha = sa + da * (1.0 - sa)
    if (outAlpha <= 0.0) return 0

    fun channel(shift: Int): Int {
        val s = (source shr shift) and 0xFF
        val d = (destination shr shift) and 0xFF
        return ((s * sa + d * da * (1.0 - sa)) / outAlpha + 0.5).toInt().coerceIn(0, 255)
    }
    val alpha = (outAlpha * 255.0 + 0.5).toInt().coerceIn(0, 255)
    return (alpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/** Packs float colour + alpha (0..1) into ARGB. */
public fun packArgb(
    color: Color3,
    alpha: Double,
): Int {
    fun channel(v: Double): Int = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
    return (channel(alpha) shl 24) or (channel(color.r) shl 16) or
        (channel(color.g) shl 8) or channel(color.b)
}

/** Unpacks ARGB into colour + alpha. */
public fun unpackArgb(argb: Int): Pair<Color3, Double> =
    Color3(
        ((argb shr 16) and 0xFF) / 255.0,
        ((argb shr 8) and 0xFF) / 255.0,
        (argb and 0xFF) / 255.0,
    ) to ((argb ushr 24) and 0xFF) / 255.0

/** Texture wrap modes for UV sampling. */
public enum class TextureWrap { CLAMP, REPEAT, MIRROR }

/** Texture filter modes. */
public enum class TextureFilter { NEAREST, BILINEAR }

/**
 * CPU texture: packed ARGB pixels with wrap/filter sampling. Mipmaps are
 * generated on demand by box filtering for minification quality.
 */
public class Texture2D(
    public val width: Int,
    public val height: Int,
    public val pixels: IntArray,
    public val wrap: TextureWrap = TextureWrap.CLAMP,
    public val filter: TextureFilter = TextureFilter.BILINEAR,
) {
    init {
        require(width > 0 && height > 0) { "texture size must be positive" }
        require(pixels.size == width * height) { "pixel count must match size" }
    }

    private var mipLevels: List<Texture2D>? = null

    public fun texel(
        x: Int,
        y: Int,
    ): Int = pixels[y * width + x]

    private fun wrapCoordinate(
        value: Int,
        size: Int,
    ): Int =
        when (wrap) {
            TextureWrap.CLAMP -> value.coerceIn(0, size - 1)
            TextureWrap.REPEAT -> ((value % size) + size) % size
            TextureWrap.MIRROR -> {
                val period = size * 2
                val wrapped = ((value % period) + period) % period
                if (wrapped < size) wrapped else period - 1 - wrapped
            }
        }

    private fun wrapUv(u: Double): Double =
        when (wrap) {
            TextureWrap.CLAMP -> u.coerceIn(0.0, 1.0)
            TextureWrap.REPEAT -> u - floor(u)
            TextureWrap.MIRROR -> {
                val period = u - 2.0 * floor(u / 2.0)
                if (period <= 1.0) period else 2.0 - period
            }
        }

    /** Samples at [uv] (v=0 is the bottom row, glTF convention). */
    public fun sample(uv: Vec2): Pair<Color3, Double> {
        val u = wrapUv(uv.x)
        val v = wrapUv(uv.y)
        return when (filter) {
            TextureFilter.NEAREST -> {
                val x = wrapCoordinate(floor(u * width).toInt(), width)
                val y = wrapCoordinate(floor((1.0 - v) * height).toInt(), height)
                unpackArgb(texel(x, y))
            }
            TextureFilter.BILINEAR -> {
                val fx = u * width - 0.5
                val fy = (1.0 - v) * height - 0.5
                val x0 = floor(fx).toInt()
                val y0 = floor(fy).toInt()
                val tx = fx - x0
                val ty = fy - y0
                val c00 = unpackArgb(texel(wrapCoordinate(x0, width), wrapCoordinate(y0, height)))
                val c10 = unpackArgb(texel(wrapCoordinate(x0 + 1, width), wrapCoordinate(y0, height)))
                val c01 = unpackArgb(texel(wrapCoordinate(x0, width), wrapCoordinate(y0 + 1, height)))
                val c11 = unpackArgb(texel(wrapCoordinate(x0 + 1, width), wrapCoordinate(y0 + 1, height)))
                val top = c00.first.lerp(c10.first, tx)
                val bottom = c01.first.lerp(c11.first, tx)
                val alphaTop = c00.second + (c10.second - c00.second) * tx
                val alphaBottom = c01.second + (c11.second - c01.second) * tx
                top.lerp(bottom, ty) to (alphaTop + (alphaBottom - alphaTop) * ty)
            }
        }
    }

    /** Builds (once) and returns the mip chain, level 0 = this texture. */
    public fun mips(): List<Texture2D> {
        mipLevels?.let { return it }
        val levels = ArrayList<Texture2D>()
        levels.add(this)
        var current = this
        while (current.width > 1 || current.height > 1) {
            val nextWidth = max(1, current.width / 2)
            val nextHeight = max(1, current.height / 2)
            val nextPixels = IntArray(nextWidth * nextHeight)
            for (y in 0 until nextHeight) {
                for (x in 0 until nextWidth) {
                    var r = 0
                    var g = 0
                    var b = 0
                    var a = 0
                    var count = 0
                    for (dy in 0..1) {
                        for (dx in 0..1) {
                            val sx = min(current.width - 1, x * 2 + dx)
                            val sy = min(current.height - 1, y * 2 + dy)
                            val pixel = current.texel(sx, sy)
                            a += (pixel ushr 24) and 0xFF
                            r += (pixel shr 16) and 0xFF
                            g += (pixel shr 8) and 0xFF
                            b += pixel and 0xFF
                            count++
                        }
                    }
                    nextPixels[y * nextWidth + x] =
                        ((a / count) shl 24) or ((r / count) shl 16) or
                        ((g / count) shl 8) or (b / count)
                }
            }
            current = Texture2D(nextWidth, nextHeight, nextPixels, wrap, filter)
            levels.add(current)
        }
        mipLevels = levels
        return levels
    }

    /** Samples with a mip level chosen from the UV footprint [lod]. */
    public fun sampleLod(
        uv: Vec2,
        lod: Double,
    ): Pair<Color3, Double> {
        val levels = mips()
        val level = lod.toInt().coerceIn(0, levels.size - 1)
        return levels[level].sample(uv)
    }

    public companion object {
        /** Solid colour texture (1x1). */
        public fun solid(argb: Int): Texture2D = Texture2D(1, 1, intArrayOf(argb))

        /** Checkerboard for UV debugging. */
        public fun checkerboard(
            size: Int = 64,
            cells: Int = 8,
            colorA: Int = 0xFFFFFFFF.toInt(),
            colorB: Int = 0xFF000000.toInt(),
        ): Texture2D {
            val pixels = IntArray(size * size)
            val cellSize = size / cells
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val cell = (x / cellSize + y / cellSize) % 2
                    pixels[y * size + x] = if (cell == 0) colorA else colorB
                }
            }
            return Texture2D(size, size, pixels, TextureWrap.REPEAT, TextureFilter.NEAREST)
        }
    }
}

/** Vertex after projection: screen position plus interpolants. */
public data class ScreenVertex(
    public val screenX: Double,
    public val screenY: Double,
    public val ndcZ: Double,
    public val invW: Double,
    public val worldPosition: Vec3,
    public val normal: Vec3,
    public val uv: Vec2,
    public val color: Vec4,
)

/** Rasteriser options: culling, depth behaviour, wireframe overlay. */
public data class RasterOptions(
    public val cullBackFaces: Boolean = true,
    public val depthTest: Boolean = true,
    public val depthWrite: Boolean = true,
    public val wireframe: Boolean = false,
    public val wireframeColor: Int = 0xFF00FF00.toInt(),
)

/**
 * Software triangle rasteriser with perspective-correct interpolation and
 * a z-buffer. Barycentric edge functions, top-left fill rule approximated
 * by pixel-centre sampling — deterministic for identical inputs, which is
 * what chunked rendering needs at layer boundaries.
 */
public class Rasterizer(
    private val options: RasterOptions = RasterOptions(),
) {
    /**
     * Draws one triangle. [shade] receives interpolated world position,
     * normal, uv and vertex colour and returns packed ARGB; returning an
     * alpha of 0 discards the fragment (alpha cutout).
     */
    public fun drawTriangle(
        target: FrameBuffer,
        a: ScreenVertex,
        b: ScreenVertex,
        c: ScreenVertex,
        shade: (Vec3, Vec3, Vec2, Vec4) -> Int,
    ) {
        val area = edgeFunction(a, b, c.screenX, c.screenY)
        if (abs(area) < 1e-12) return
        if (options.cullBackFaces && area < 0.0) return
        val minX = max(0, floor(minOf(a.screenX, b.screenX, c.screenX)).toInt())
        val maxX = min(target.width - 1, ceil(maxOf(a.screenX, b.screenX, c.screenX)).toInt())
        val minY = max(0, floor(minOf(a.screenY, b.screenY, c.screenY)).toInt())
        val maxY = min(target.height - 1, ceil(maxOf(a.screenY, b.screenY, c.screenY)).toInt())
        if (minX > maxX || minY > maxY) return
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                val px = x + 0.5
                val py = y + 0.5
                val w0 = edgeFunction(b, c, px, py) / area
                val w1 = edgeFunction(c, a, px, py) / area
                val w2 = edgeFunction(a, b, px, py) / area
                if (w0 < 0.0 || w1 < 0.0 || w2 < 0.0) continue
                // Perspective-correct weights.
                val invW = w0 * a.invW + w1 * b.invW + w2 * c.invW
                if (invW <= 0.0) continue
                val p0 = w0 * a.invW / invW
                val p1 = w1 * b.invW / invW
                val p2 = w2 * c.invW / invW
                val depth = (w0 * a.ndcZ + w1 * b.ndcZ + w2 * c.ndcZ).toFloat()
                val idx = target.index(x, y)
                if (options.depthTest && depth >= target.depth[idx]) continue
                val world = a.worldPosition * p0 + b.worldPosition * p1 + c.worldPosition * p2
                val normal = (a.normal * p0 + b.normal * p1 + c.normal * p2).normalized()
                val uv = a.uv * p0 + b.uv * p1 + c.uv * p2
                val color = a.color * p0 + b.color * p1 + c.color * p2
                val argb = shade(world, normal, uv, color)
                if ((argb ushr 24) == 0) continue
                if (options.depthWrite) target.depth[idx] = depth
                target.pixels[idx] = sourceOver(target.pixels[idx], argb)
            }
        }
        if (options.wireframe) {
            drawLine(target, a.screenX, a.screenY, b.screenX, b.screenY, options.wireframeColor)
            drawLine(target, b.screenX, b.screenY, c.screenX, c.screenY, options.wireframeColor)
            drawLine(target, c.screenX, c.screenY, a.screenX, a.screenY, options.wireframeColor)
        }
    }

    private fun edgeFunction(
        a: ScreenVertex,
        b: ScreenVertex,
        px: Double,
        py: Double,
    ): Double =
        (px - a.screenX) * (b.screenY - a.screenY) -
            (py - a.screenY) * (b.screenX - a.screenX)

    /** Bresenham line, alpha-blended, no depth test. */
    public fun drawLine(
        target: FrameBuffer,
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
        argb: Int,
    ) {
        var ix = floor(x0).toInt()
        var iy = floor(y0).toInt()
        val endX = floor(x1).toInt()
        val endY = floor(y1).toInt()
        val dx = abs(endX - ix)
        val dy = -abs(endY - iy)
        val stepX = if (ix < endX) 1 else -1
        val stepY = if (iy < endY) 1 else -1
        var error = dx + dy
        var guard = 0
        while (guard++ < 100000) {
            target.blendPixel(ix, iy, argb)
            if (ix == endX && iy == endY) break
            val doubled = 2 * error
            if (doubled >= dy) {
                error += dy
                ix += stepX
            }
            if (doubled <= dx) {
                error += dx
                iy += stepY
            }
        }
    }

    /** Filled axis-aligned rectangle (for solid layers / debug overlays). */
    public fun fillRect(
        target: FrameBuffer,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        argb: Int,
    ) {
        val startX = max(0, x)
        val startY = max(0, y)
        val endX = min(target.width, x + width)
        val endY = min(target.height, y + height)
        for (py in startY until endY) {
            for (px in startX until endX) {
                target.blendPixel(px, py, argb)
            }
        }
    }
}

/**
 * Clips a polygon (view space) against the near plane z = -near, returning
 * interpolated vertices. Sutherland–Hodgman for the one plane that breaks
 * perspective division; other planes are handled by screen bounds.
 */
public fun clipPolygonNearPlane(
    polygon: List<Vertex3>,
    near: Double,
): List<Vertex3> {
    if (polygon.isEmpty()) return emptyList()
    val output = ArrayList<Vertex3>()

    fun inside(vertex: Vertex3): Boolean = vertex.position.z <= -near

    fun intersect(
        a: Vertex3,
        b: Vertex3,
    ): Vertex3 {
        val t = (-near - a.position.z) / (b.position.z - a.position.z)
        return a.lerp(b, t)
    }
    var previous = polygon.last()
    var previousInside = inside(previous)
    for (current in polygon) {
        val currentInside = inside(current)
        when {
            currentInside && !previousInside -> {
                output.add(intersect(previous, current))
                output.add(current)
            }
            currentInside && previousInside -> output.add(current)
            !currentInside && previousInside -> output.add(intersect(previous, current))
            else -> Unit
        }
        previous = current
        previousInside = currentInside
    }
    return output
}

/** Triangulates a convex polygon as a fan (post-clip triangles). */
public fun fanTriangulate(polygon: List<Vertex3>): List<Triple<Vertex3, Vertex3, Vertex3>> {
    if (polygon.size < 3) return emptyList()
    return (1 until polygon.size - 1).map { i ->
        Triple(polygon[0], polygon[i], polygon[i + 1])
    }
}
