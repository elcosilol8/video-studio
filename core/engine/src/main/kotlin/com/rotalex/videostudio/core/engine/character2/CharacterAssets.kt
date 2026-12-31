package com.rotalex.videostudio.core.engine.character2

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Asset kinds a 2D character can be built from. Vector assets scale
 * losslessly, PNG-alpha assets are raster parts, video-alpha assets are
 * pre-rendered loops (hair sway, cloth) with an alpha channel.
 * This package complements the rig/IK lane: it owns what a part *is*
 * (source, pivot, alpha behaviour), not how bones move it.
 */
public enum class CharacterAssetKind { VECTOR, PNG_ALPHA, VIDEO_ALPHA }

/** Alpha interpretation of a raster/video asset. */
public enum class AlphaMode {
    /** Colour is stored unassociated; alpha multiplies at composite. */
    STRAIGHT,

    /** Colour already multiplied by alpha. */
    PREMULTIPLIED,

    /** No alpha channel; a key colour is removed at load. */
    COLOR_KEY,

    /** Fully opaque rectangle. */
    OPAQUE,
}

/** 2D point in character space (pixels at design resolution, y down). */
public data class Point2(
    public val x: Double,
    public val y: Double,
) {
    public operator fun plus(other: Point2): Point2 = Point2(x + other.x, y + other.y)

    public operator fun minus(other: Point2): Point2 = Point2(x - other.x, y - other.y)

    public operator fun times(scalar: Double): Point2 = Point2(x * scalar, y * scalar)

    public fun distanceTo(other: Point2): Double {
        val dx = x - other.x
        val dy = y - other.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    public fun lerp(
        other: Point2,
        t: Double,
    ): Point2 = Point2(x + (other.x - x) * t, y + (other.y - y) * t)

    public fun isFinite(): Boolean = x.isFinite() && y.isFinite()

    public companion object {
        public val ZERO: Point2 = Point2(0.0, 0.0)
    }
}

/** Axis-aligned rectangle in character space. */
public data class Rect2(
    public val x: Double,
    public val y: Double,
    public val width: Double,
    public val height: Double,
) {
    init {
        require(width >= 0.0 && height >= 0.0) { "rect size must be non-negative" }
    }

    public val left: Double get() = x
    public val top: Double get() = y
    public val right: Double get() = x + width
    public val bottom: Double get() = y + height
    public val center: Point2 get() = Point2(x + width / 2, y + height / 2)
    public val area: Double get() = width * height
    public val isEmpty: Boolean get() = width <= 0.0 || height <= 0.0

    public fun contains(point: Point2): Boolean = point.x in left..right && point.y in top..bottom

    public fun intersects(other: Rect2): Boolean =
        left < other.right &&
            right > other.left &&
            top < other.bottom &&
            bottom > other.top

    public fun intersection(other: Rect2): Rect2? {
        val ix = max(left, other.left)
        val iy = max(top, other.top)
        val ir = min(right, other.right)
        val ib = min(bottom, other.bottom)
        return if (ir <= ix || ib <= iy) null else Rect2(ix, iy, ir - ix, ib - iy)
    }

    public fun union(other: Rect2): Rect2 {
        val ux = min(left, other.left)
        val uy = min(top, other.top)
        return Rect2(ux, uy, max(right, other.right) - ux, max(bottom, other.bottom) - uy)
    }

    public fun expanded(amount: Double): Rect2 = Rect2(x - amount, y - amount, width + amount * 2, height + amount * 2)

    public fun translated(offset: Point2): Rect2 = Rect2(x + offset.x, y + offset.y, width, height)

    public fun scaled(factor: Double): Rect2 = Rect2(x * factor, y * factor, width * factor, height * factor)
}

/**
 * One character part asset. [pivot] is normalised (0..1) inside the asset
 * bounds — the point the rig rotates/scales around. [designWidth] /
 * [designHeight] are the size at the character's design resolution, used
 * to compute render scale for raster assets.
 */
public data class CharacterAsset(
    public val id: String,
    public val kind: CharacterAssetKind,
    public val sourcePath: String,
    public val designWidth: Double,
    public val designHeight: Double,
    public val pivot: Point2 = Point2(0.5, 0.5),
    public val alphaMode: AlphaMode = AlphaMode.STRAIGHT,
    public val keyColorArgb: Int = 0,
    public val frameCount: Int = 1,
    public val frameRate: Double = 0.0,
    public val loopMode: VideoLoopMode = VideoLoopMode.LOOP,
    public val tags: Set<String> = emptySet(),
) {
    init {
        require(id.isNotBlank()) { "asset id must not be blank" }
        require(designWidth > 0.0 && designHeight > 0.0) { "design size must be positive" }
        require(pivot.x in 0.0..1.0 && pivot.y in 0.0..1.0) { "pivot must be normalised" }
        require(frameCount >= 1) { "frame count must be positive" }
        if (kind == CharacterAssetKind.VIDEO_ALPHA) {
            require(frameRate > 0.0) { "video asset needs a frame rate" }
        }
    }

    public val aspectRatio: Double get() = designWidth / designHeight
    public val isAnimated: Boolean get() = frameCount > 1

    /** Pivot in design pixels from the asset's top-left. */
    public fun pivotPixels(): Point2 = Point2(pivot.x * designWidth, pivot.y * designHeight)

    /** Scale needed to render at [targetHeight] pixels tall. */
    public fun scaleForHeight(targetHeight: Double): Double = targetHeight / designHeight

    /** True when rendering at [scale] would upscale a raster asset. */
    public fun isUpscaledAt(scale: Double): Boolean = kind != CharacterAssetKind.VECTOR && scale > 1.0

    /** Duration of one video loop in seconds (0 for stills). */
    public fun loopDurationSeconds(): Double = if (frameRate > 0.0) frameCount / frameRate else 0.0

    /** Frame index shown at [timeSeconds] under the loop mode. */
    public fun frameAtTime(timeSeconds: Double): Int {
        if (frameCount <= 1 || frameRate <= 0.0) return 0
        val rawFrame = timeSeconds * frameRate
        return when (loopMode) {
            VideoLoopMode.LOOP ->
                ((rawFrame.toLong() % frameCount) + frameCount).toInt() % frameCount
            VideoLoopMode.ONCE -> rawFrame.toInt().coerceIn(0, frameCount - 1)
            VideoLoopMode.PING_PONG -> {
                val period = (frameCount - 1) * 2
                if (period <= 0) {
                    0
                } else {
                    val phase = ((rawFrame.toLong() % period) + period).toInt() % period
                    if (phase < frameCount) phase else period - phase
                }
            }
            VideoLoopMode.HOLD_LAST -> rawFrame.toInt().coerceIn(0, frameCount - 1)
        }
    }
}

/** Playback behaviour of a video-alpha asset. */
public enum class VideoLoopMode { LOOP, ONCE, PING_PONG, HOLD_LAST }

/** Validation problem found in an asset set. */
public data class AssetIssue(
    public val assetId: String,
    public val severity: Severity,
    public val message: String,
) {
    public enum class Severity { ERROR, WARNING }
}

/**
 * Registry of character assets with validation: duplicate ids, missing
 * pivots on rotating parts, raster assets below design resolution, video
 * assets whose loop does not divide the scene frame rate cleanly.
 */
public class CharacterAssetLibrary {
    private val assets = LinkedHashMap<String, CharacterAsset>()

    public fun register(asset: CharacterAsset): CharacterAsset {
        require(asset.id !in assets) { "duplicate asset id '${asset.id}'" }
        assets[asset.id] = asset
        return asset
    }

    public fun get(id: String): CharacterAsset? = assets[id]

    public fun require(id: String): CharacterAsset = assets[id] ?: throw IllegalArgumentException("unknown character asset '$id'")

    public fun all(): List<CharacterAsset> = assets.values.toList()

    public fun byKind(kind: CharacterAssetKind): List<CharacterAsset> = assets.values.filter { it.kind == kind }

    public fun byTag(tag: String): List<CharacterAsset> = assets.values.filter { tag in it.tags }

    public val size: Int get() = assets.size

    /** Validates the whole set against render expectations. */
    public fun validate(
        sceneFrameRate: Double = 30.0,
        maxRenderScale: Double = 2.0,
    ): List<AssetIssue> {
        val issues = ArrayList<AssetIssue>()
        for (asset in assets.values) {
            if (asset.sourcePath.isBlank()) {
                issues.add(AssetIssue(asset.id, AssetIssue.Severity.ERROR, "missing source path"))
            }
            if (asset.kind == CharacterAssetKind.PNG_ALPHA &&
                asset.alphaMode == AlphaMode.OPAQUE
            ) {
                issues.add(
                    AssetIssue(
                        asset.id,
                        AssetIssue.Severity.WARNING,
                        "PNG part declared opaque; edges will show as rectangles",
                    ),
                )
            }
            if (asset.isUpscaledAt(maxRenderScale)) {
                issues.add(
                    AssetIssue(
                        asset.id,
                        AssetIssue.Severity.WARNING,
                        "raster asset upscaled ${maxRenderScale}x at max render scale",
                    ),
                )
            }
            if (asset.kind == CharacterAssetKind.VIDEO_ALPHA && asset.frameRate > 0) {
                val ratio = sceneFrameRate / asset.frameRate
                if (abs(ratio - kotlin.math.round(ratio)) > 1e-6 &&
                    abs(1.0 / ratio - kotlin.math.round(1.0 / ratio)) > 1e-6
                ) {
                    issues.add(
                        AssetIssue(
                            asset.id,
                            AssetIssue.Severity.WARNING,
                            "video frame rate ${asset.frameRate} does not divide " +
                                "scene rate $sceneFrameRate; frames will judder",
                        ),
                    )
                }
            }
            if (asset.alphaMode == AlphaMode.COLOR_KEY && asset.keyColorArgb == 0) {
                issues.add(
                    AssetIssue(
                        asset.id,
                        AssetIssue.Severity.ERROR,
                        "color-key asset without a key colour",
                    ),
                )
            }
        }
        return issues
    }

    /** Total design-space pixel area (memory proxy for raster parts). */
    public fun totalRasterPixels(): Double =
        assets.values
            .filter { it.kind != CharacterAssetKind.VECTOR }
            .sumOf { it.designWidth * it.designHeight }
}

/**
 * Alpha analysis over a packed-ARGB raster: tight content bounds, coverage,
 * and premultiplication conversions. Pure functions over IntArray so they
 * run identically in tests and in the render pipeline.
 */
public object AlphaAnalysis {
    /** Tight bounds of pixels with alpha > [threshold], or null if none. */
    public fun contentBounds(
        pixels: IntArray,
        width: Int,
        height: Int,
        threshold: Int = 0,
    ): Rect2? {
        require(pixels.size == width * height) { "pixel count mismatch" }
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                val alpha = (pixels[y * width + x] ushr 24) and 0xFF
                if (alpha > threshold) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return null
        return Rect2(
            minX.toDouble(),
            minY.toDouble(),
            (maxX - minX + 1).toDouble(),
            (maxY - minY + 1).toDouble(),
        )
    }

    /** Fraction of pixels with any alpha, and mean alpha. */
    public fun coverage(pixels: IntArray): Pair<Double, Double> {
        if (pixels.isEmpty()) return 0.0 to 0.0
        var covered = 0
        var alphaSum = 0L
        for (pixel in pixels) {
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha > 0) covered++
            alphaSum += alpha
        }
        return (covered.toDouble() / pixels.size) to
            (alphaSum.toDouble() / pixels.size / 255.0)
    }

    /** Alpha-weighted centroid in pixel coordinates. */
    public fun centroid(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): Point2 {
        require(pixels.size == width * height) { "pixel count mismatch" }
        var weightSum = 0.0
        var xSum = 0.0
        var ySum = 0.0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val alpha = ((pixels[y * width + x] ushr 24) and 0xFF) / 255.0
                weightSum += alpha
                xSum += x * alpha
                ySum += y * alpha
            }
        }
        return if (weightSum <= 0.0) {
            Point2(width / 2.0, height / 2.0)
        } else {
            Point2(xSum / weightSum, ySum / weightSum)
        }
    }

    /** Straight -> premultiplied conversion (new array). */
    public fun premultiply(pixels: IntArray): IntArray =
        IntArray(pixels.size) { i ->
            val pixel = pixels[i]
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha == 255) {
                pixel
            } else {
                val r = ((pixel shr 16) and 0xFF) * alpha / 255
                val g = ((pixel shr 8) and 0xFF) * alpha / 255
                val b = (pixel and 0xFF) * alpha / 255
                (alpha shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

    /** Premultiplied -> straight conversion (new array). */
    public fun unpremultiply(pixels: IntArray): IntArray =
        IntArray(pixels.size) { i ->
            val pixel = pixels[i]
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha == 0 || alpha == 255) {
                if (alpha == 0) 0 else pixel
            } else {
                val r = min(255, ((pixel shr 16) and 0xFF) * 255 / alpha)
                val g = min(255, ((pixel shr 8) and 0xFF) * 255 / alpha)
                val b = min(255, (pixel and 0xFF) * 255 / alpha)
                (alpha shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

    /**
     * Removes a key colour: alpha fades to 0 within [tolerance] of the key
     * and the key colour is despilled from semi-transparent pixels.
     */
    public fun applyColorKey(
        pixels: IntArray,
        keyArgb: Int,
        tolerance: Double = 0.15,
    ): IntArray {
        val keyR = (keyArgb shr 16) and 0xFF
        val keyG = (keyArgb shr 8) and 0xFF
        val keyB = keyArgb and 0xFF
        return IntArray(pixels.size) { i ->
            val pixel = pixels[i]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val dr = (r - keyR) / 255.0
            val dg = (g - keyG) / 255.0
            val db = (b - keyB) / 255.0
            val distance = kotlin.math.sqrt(dr * dr + dg * dg + db * db)
            val alphaFactor = (distance / max(tolerance, 1e-9)).coerceIn(0.0, 1.0)
            val alpha = (alphaFactor * 255.0 + 0.5).toInt()
            if (alpha == 0) {
                0
            } else {
                // Despill: pull colour away from the key by the removed amount.
                val spill = 1.0 - alphaFactor
                val outR = (r + (r - keyR) * spill).toInt().coerceIn(0, 255)
                val outG = (g + (g - keyG) * spill).toInt().coerceIn(0, 255)
                val outB = (b + (b - keyB) * spill).toInt().coerceIn(0, 255)
                (alpha shl 24) or (outR shl 16) or (outG shl 8) or outB
            }
        }
    }

    /** Erodes alpha by [radius] pixels (removes colour fringes). */
    public fun erodeAlpha(
        pixels: IntArray,
        width: Int,
        height: Int,
        radius: Int = 1,
    ): IntArray {
        require(pixels.size == width * height) { "pixel count mismatch" }
        if (radius <= 0) return pixels.copyOf()
        val result = pixels.copyOf()
        for (y in 0 until height) {
            for (x in 0 until width) {
                var minAlpha = 255
                for (dy in -radius..radius) {
                    for (dx in -radius..radius) {
                        val sx = x + dx
                        val sy = y + dy
                        val alpha =
                            if (sx in 0 until width && sy in 0 until height) {
                                (pixels[sy * width + sx] ushr 24) and 0xFF
                            } else {
                                0
                            }
                        if (alpha < minAlpha) minAlpha = alpha
                    }
                }
                val pixel = pixels[y * width + x]
                result[y * width + x] = (minAlpha shl 24) or (pixel and 0x00FFFFFF)
            }
        }
        return result
    }
}

/** Vector path command for vector character parts. */
public sealed interface VectorCommand {
    public data class MoveTo(
        public val point: Point2,
    ) : VectorCommand

    public data class LineTo(
        public val point: Point2,
    ) : VectorCommand

    public data class CubicTo(
        public val control1: Point2,
        public val control2: Point2,
        public val end: Point2,
    ) : VectorCommand

    public data class QuadraticTo(
        public val control: Point2,
        public val end: Point2,
    ) : VectorCommand

    public data object Close : VectorCommand
}

/** One filled/stroked vector shape of a vector asset. */
public data class VectorShape(
    public val commands: List<VectorCommand>,
    public val fillArgb: Int? = null,
    public val strokeArgb: Int? = null,
    public val strokeWidth: Double = 0.0,
    public val opacity: Double = 1.0,
) {
    init {
        require(opacity in 0.0..1.0) { "opacity must be in 0..1" }
    }

    /** Conservative bounds from anchor and control points. */
    public fun bounds(): Rect2 {
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE

        fun include(point: Point2) {
            minX = min(minX, point.x)
            minY = min(minY, point.y)
            maxX = max(maxX, point.x)
            maxY = max(maxY, point.y)
        }
        for (command in commands) {
            when (command) {
                is VectorCommand.MoveTo -> include(command.point)
                is VectorCommand.LineTo -> include(command.point)
                is VectorCommand.CubicTo -> {
                    include(command.control1)
                    include(command.control2)
                    include(command.end)
                }
                is VectorCommand.QuadraticTo -> {
                    include(command.control)
                    include(command.end)
                }
                VectorCommand.Close -> Unit
            }
        }
        if (minX == Double.MAX_VALUE) return Rect2(0.0, 0.0, 0.0, 0.0)
        val pad = strokeWidth / 2.0
        return Rect2(minX - pad, minY - pad, maxX - minX + strokeWidth, maxY - minY + strokeWidth)
    }
}

/** Vector asset payload: shapes in design coordinates. */
public data class VectorAssetData(
    public val assetId: String,
    public val shapes: List<VectorShape>,
) {
    public fun bounds(): Rect2? = shapes.map { it.bounds() }.reduceOrNull { acc, rect -> acc.union(rect) }

    /** Recolours every fill/stroke matching [fromArgb] to [toArgb]. */
    public fun recolored(
        fromArgb: Int,
        toArgb: Int,
    ): VectorAssetData =
        copy(
            shapes =
                shapes.map { shape ->
                    shape.copy(
                        fillArgb = if (shape.fillArgb == fromArgb) toArgb else shape.fillArgb,
                        strokeArgb = if (shape.strokeArgb == fromArgb) toArgb else shape.strokeArgb,
                    )
                },
        )

    /** Distinct colours used, for palette-swap skin generation. */
    public fun palette(): Set<Int> {
        val colors = LinkedHashSet<Int>()
        for (shape in shapes) {
            shape.fillArgb?.let { colors.add(it) }
            shape.strokeArgb?.let { colors.add(it) }
        }
        return colors
    }
}
