package com.rotalex.videostudio.core.engine.character2

import com.rotalex.videostudio.core.engine.scene.pull.ImageBuffer
import com.rotalex.videostudio.core.engine.scene.pull.Roi
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Rasterizer for resolved skin parts (numbers 65 + 67 wiring).
 *
 * Assets/skins/poses/director resolved *what* to draw, but nothing turned
 * a [ResolvedPart] into pixels: the only renderer in the tree drew the rig
 * skeleton. This rasterizer composites draw-ordered parts with their full
 * transform chain — placement (position/scale/facing) x slot rest position
 * x pose slot transform x attachment (offset/scale/rotation/flip) x asset
 * pivot — sampling source pixels bilinearly in premultiplied space so
 * rotated/scaled alpha edges do not fringe.
 *
 * Coordinate convention: stage pixels, y down. Slot rest positions are in
 * design pixels relative to the character origin at the floor centre, so
 * head slots have negative y. Pose offsets are authored at a 900 px design
 * height and scaled by designHeight/900 (see [StandardPoses]).
 *
 * Pure function of its inputs: same parts/pose/time/roi, same pixels.
 */

/** Decoded source pixels for one asset frame, packed ARGB, row-major. */
public class AssetPixels(
    public val width: Int,
    public val height: Int,
    public val argb: IntArray,
) {
    init {
        require(width > 0 && height > 0) { "asset pixels must be non-empty" }
        require(argb.size == width * height) { "argb.size=${argb.size} != $width*$height" }
    }
}

/**
 * Supplies decoded pixels per asset. Implementations own decoding (PNG
 * files, video frames, vector rasterization); the rasterizer owns
 * transforms and compositing. Return null for an asset with no pixels
 * available — the part is skipped and reported, never drawn as garbage.
 */
public fun interface CharacterPixelSource {
    public fun pixels(
        asset: CharacterAsset,
        timeSeconds: Double,
    ): AssetPixels?
}

/** Pixel source backed by an in-memory map (tests, preloaded atlases). */
public class MapPixelSource(
    private val byAssetId: Map<String, AssetPixels>,
) : CharacterPixelSource {
    override fun pixels(
        asset: CharacterAsset,
        timeSeconds: Double,
    ): AssetPixels? = byAssetId[asset.id]
}

/**
 * Video-alpha source: frame lists per asset id, frame chosen by the
 * asset's own loop mode/rate via [CharacterAsset.frameAtTime], so seeking
 * to any time shows the same frame a linear render would.
 */
public class VideoPixelSource(
    private val framesByAssetId: Map<String, List<AssetPixels>>,
    private val fallback: CharacterPixelSource? = null,
) : CharacterPixelSource {
    override fun pixels(
        asset: CharacterAsset,
        timeSeconds: Double,
    ): AssetPixels? {
        val frames = framesByAssetId[asset.id]
            ?: return fallback?.pixels(asset, timeSeconds)
        if (frames.isEmpty()) return null
        val index = asset.frameAtTime(timeSeconds).coerceIn(0, frames.size - 1)
        return frames[index]
    }
}

/**
 * Flat procedural shapes a VECTOR asset can rasterize as without a
 * file. Distinct from the path-based [VectorShape] asset payload.
 */
public enum class ProceduralVectorShape { ELLIPSE, RECT, ROUNDED_RECT, CAPSULE }

/**
 * Procedural source for VECTOR assets: one flat colour shape per asset id
 * (or a default), rasterized at design resolution with analytic edge
 * coverage. Palette swaps recolour it downstream like any other part.
 */
public class VectorShapeSource(
    private val shapeByAssetId: Map<String, ProceduralVectorShape> = emptyMap(),
    private val colorByAssetId: Map<String, Int> = emptyMap(),
    private val defaultShape: ProceduralVectorShape = ProceduralVectorShape.CAPSULE,
    private val defaultColorArgb: Int = 0xFFFFC300.toInt(),
    private val fallback: CharacterPixelSource? = null,
) : CharacterPixelSource {
    override fun pixels(
        asset: CharacterAsset,
        timeSeconds: Double,
    ): AssetPixels? {
        if (asset.kind != CharacterAssetKind.VECTOR) {
            return fallback?.pixels(asset, timeSeconds)
        }
        val w = max(1, asset.designWidth.toInt())
        val h = max(1, asset.designHeight.toInt())
        val shape = shapeByAssetId[asset.id] ?: defaultShape
        val color = colorByAssetId[asset.id] ?: defaultColorArgb
        val rgb = color and 0x00FFFFFF
        val argb = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val u = (x + 0.5) / w * 2.0 - 1.0
                val v = (y + 0.5) / h * 2.0 - 1.0
                val coverage = coverage(shape, u, v, w, h)
                if (coverage > 0.0) {
                    val a = (coverage * 255.0 + 0.5).toInt().coerceIn(0, 255)
                    argb[y * w + x] = (a shl 24) or rgb
                }
            }
        }
        return AssetPixels(w, h, argb)
    }

    private fun coverage(
        shape: ProceduralVectorShape,
        u: Double,
        v: Double,
        w: Int,
        h: Int,
    ): Double {
        val edge = 2.0 / min(w, h)
        val d =
            when (shape) {
                ProceduralVectorShape.ELLIPSE -> kotlin.math.sqrt(u * u + v * v) - 1.0
                ProceduralVectorShape.RECT -> max(abs(u), abs(v)) - 1.0
                ProceduralVectorShape.ROUNDED_RECT -> {
                    val qx = abs(u) - 0.72
                    val qy = abs(v) - 0.72
                    kotlin.math.sqrt(max(qx, 0.0) * max(qx, 0.0) + max(qy, 0.0) * max(qy, 0.0)) +
                        min(max(qx, qy), 0.0) - 0.28
                }
                ProceduralVectorShape.CAPSULE -> {
                    val cy = v.coerceIn(-0.55, 0.55)
                    kotlin.math.sqrt(u * u + (v - cy) * (v - cy)) - 0.45
                }
            }
        return (0.5 - d / edge).coerceIn(0.0, 1.0)
    }
}

/** Everything needed to draw one cast member at one instant. */
public data class MemberRenderSpec(
    public val slots: List<CharacterSlot>,
    public val library: CharacterAssetLibrary,
    public val skinStack: SkinStack,
    /** Slot rest positions, design px relative to floor-centre origin. */
    public val slotPositions: Map<String, Point2>,
    public val designHeight: Double,
    public val pixelSource: CharacterPixelSource,
    public val opacity: Double = 1.0,
) {
    init {
        require(designHeight > 0.0) { "design height must be positive" }
        require(opacity in 0.0..1.0) { "opacity must be in 0..1" }
    }
}

/** Raster outcome: pixels plus asset ids that had no source pixels. */
public class CharacterRasterResult(
    public val image: ImageBuffer,
    public val missingAssetIds: List<String>,
)

public object CharacterRasterizer {
    /**
     * Draws [members] (already in draw order, back to front) into [roi] of
     * a stage whose pixel (0,0) is the stage origin. [poses] and
     * [placements] are keyed by character id; a member without a pose is
     * drawn at rest, without a placement at the stage centre floor.
     */
    public fun render(
        members: List<Pair<String, MemberRenderSpec>>,
        placements: Map<String, CharacterPlacement>,
        poses: Map<String, CharacterPose>,
        stage: Stage,
        roi: Roi,
        backgroundArgb: Int,
        timeSeconds: Double,
    ): CharacterRasterResult {
        val canvas = IntArray(roi.w * roi.h) { backgroundArgb }
        val missing = ArrayList<String>()
        for ((characterId, spec) in members) {
            val placement =
                placements[characterId]
                    ?: CharacterPlacement(
                        characterId,
                        Point2(stage.width / 2.0, stage.floorY),
                    )
            val pose = poses[characterId] ?: CharacterPose("rest")
            drawMember(canvas, roi, spec, placement, pose, timeSeconds, missing)
        }
        return CharacterRasterResult(
            ImageBuffer(roi.w, roi.h, canvas),
            missing.distinct().sorted(),
        )
    }

    private fun drawMember(
        canvas: IntArray,
        roi: Roi,
        spec: MemberRenderSpec,
        placement: CharacterPlacement,
        pose: CharacterPose,
        timeSeconds: Double,
        missing: MutableList<String>,
    ) {
        val palette = spec.skinStack.resolvePalette()
        val poseScale = spec.designHeight / 900.0
        val facingSign = if (placement.facing == Facing.LEFT) -1.0 else 1.0
        val parts = resolveSkinParts(spec.skinStack, spec.slots, spec.library)
        for (part in parts) {
            val source = spec.pixelSource.pixels(part.asset, timeSeconds)
            if (source == null) {
                missing.add(part.asset.id)
                continue
            }
            val slotRest = spec.slotPositions[part.slot.name] ?: Point2.ZERO
            val slotPose = pose.slot(part.slot.name)
            val localX =
                slotRest.x + part.attachment.offset.x + slotPose.offset.x * poseScale
            val localY =
                slotRest.y + part.attachment.offset.y + slotPose.offset.y * poseScale
            val pivotWorld =
                Point2(
                    placement.position.x + facingSign * localX * placement.scale,
                    placement.position.y + localY * placement.scale,
                )
            val rotationDegrees =
                (part.attachment.rotationDegrees + slotPose.rotationDegrees) * facingSign
            val scaleX =
                placement.scale * part.attachment.scale * slotPose.scaleX *
                    (if (part.attachment.flipX) -1.0 else 1.0)
            val scaleY =
                placement.scale * part.attachment.scale * slotPose.scaleY *
                    (if (part.attachment.flipY) -1.0 else 1.0)
            val opacity = spec.opacity * part.attachment.opacity * slotPose.opacity
            if (opacity <= 0.0) continue
            drawPart(
                canvas = canvas,
                roi = roi,
                part = part,
                source = source,
                palette = palette,
                pivotWorld = pivotWorld,
                rotationDegrees = rotationDegrees,
                scaleX = facingSign * scaleX,
                scaleY = scaleY,
                opacity = opacity,
            )
        }
    }

    private fun drawPart(
        canvas: IntArray,
        roi: Roi,
        part: ResolvedPart,
        source: AssetPixels,
        palette: Map<Int, Int>,
        pivotWorld: Point2,
        rotationDegrees: Double,
        scaleX: Double,
        scaleY: Double,
        opacity: Double,
    ) {
        if (scaleX == 0.0 || scaleY == 0.0) return
        val asset = part.asset
        val pivotDesign = asset.pivotPixels()
        val theta = rotationDegrees * Math.PI / 180.0
        val cosT = cos(theta)
        val sinT = sin(theta)
        // World-space bounding box of the four design corners.
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        val corners =
            listOf(
                Point2(0.0, 0.0),
                Point2(asset.designWidth, 0.0),
                Point2(0.0, asset.designHeight),
                Point2(asset.designWidth, asset.designHeight),
            )
        for (corner in corners) {
            val dx = (corner.x - pivotDesign.x) * scaleX
            val dy = (corner.y - pivotDesign.y) * scaleY
            val wx = pivotWorld.x + dx * cosT - dy * sinT
            val wy = pivotWorld.y + dx * sinT + dy * cosT
            minX = min(minX, wx)
            minY = min(minY, wy)
            maxX = max(maxX, wx)
            maxY = max(maxY, wy)
        }
        val x0 = max(roi.x, floor(minX).toInt())
        val y0 = max(roi.y, floor(minY).toInt())
        val x1 = min(roi.x + roi.w - 1, ceil(maxX).toInt())
        val y1 = min(roi.y + roi.h - 1, ceil(maxY).toInt())
        if (x1 < x0 || y1 < y0) return

        val tint = part.attachment.tintArgb
        val tintR = ((tint shr 16) and 0xFF) / 255.0
        val tintG = ((tint shr 8) and 0xFF) / 255.0
        val tintB = (tint and 0xFF) / 255.0
        val srcScaleX = source.width / asset.designWidth
        val srcScaleY = source.height / asset.designHeight

        for (py in y0..y1) {
            for (px in x0..x1) {
                val relX = px + 0.5 - pivotWorld.x
                val relY = py + 0.5 - pivotWorld.y
                val unrotX = relX * cosT + relY * sinT
                val unrotY = -relX * sinT + relY * cosT
                val designX = pivotDesign.x + unrotX / scaleX
                val designY = pivotDesign.y + unrotY / scaleY
                if (designX < 0.0 || designY < 0.0 ||
                    designX >= asset.designWidth || designY >= asset.designHeight
                ) {
                    continue
                }
                val sample =
                    sampleBilinear(
                        source,
                        designX * srcScaleX - 0.5,
                        designY * srcScaleY - 0.5,
                        asset,
                        palette,
                    ) ?: continue
                val srcA = sample[0] * opacity
                if (srcA <= 0.0) continue
                val idx = (py - roi.y) * roi.w + (px - roi.x)
                canvas[idx] =
                    alphaOver(
                        dst = canvas[idx],
                        srcPremultR = sample[1] * tintR * opacity,
                        srcPremultG = sample[2] * tintG * opacity,
                        srcPremultB = sample[3] * tintB * opacity,
                        srcA = srcA,
                    )
            }
        }
    }

    /**
     * Bilinear sample in premultiplied space. Returns [a, r, g, b] with
     * rgb premultiplied by a, each 0..1, or null when fully transparent.
     */
    private fun sampleBilinear(
        source: AssetPixels,
        sx: Double,
        sy: Double,
        asset: CharacterAsset,
        palette: Map<Int, Int>,
    ): DoubleArray? {
        val x0 = floor(sx).toInt()
        val y0 = floor(sy).toInt()
        val fx = sx - x0
        val fy = sy - y0
        var a = 0.0
        var r = 0.0
        var g = 0.0
        var b = 0.0
        for (dy in 0..1) {
            for (dx in 0..1) {
                val weight = (if (dx == 0) 1.0 - fx else fx) * (if (dy == 0) 1.0 - fy else fy)
                if (weight == 0.0) continue
                val cx = (x0 + dx).coerceIn(0, source.width - 1)
                val cy = (y0 + dy).coerceIn(0, source.height - 1)
                var pixel = source.argb[cy * source.width + cx]
                if (palette.isNotEmpty()) pixel = palette[pixel] ?: pixel
                val premult = toPremultiplied(pixel, asset)
                a += premult[0] * weight
                r += premult[1] * weight
                g += premult[2] * weight
                b += premult[3] * weight
            }
        }
        if (a <= 0.0) return null
        return doubleArrayOf(a, r, g, b)
    }

    private fun toPremultiplied(
        pixel: Int,
        asset: CharacterAsset,
    ): DoubleArray {
        var a = ((pixel ushr 24) and 0xFF) / 255.0
        var r = ((pixel shr 16) and 0xFF) / 255.0
        var g = ((pixel shr 8) and 0xFF) / 255.0
        var b = (pixel and 0xFF) / 255.0
        when (asset.alphaMode) {
            AlphaMode.STRAIGHT -> {
                r *= a
                g *= a
                b *= a
            }
            AlphaMode.PREMULTIPLIED -> Unit
            AlphaMode.OPAQUE -> a = 1.0
            AlphaMode.COLOR_KEY -> {
                val key = asset.keyColorArgb
                val kr = ((key shr 16) and 0xFF) / 255.0
                val kg = ((key shr 8) and 0xFF) / 255.0
                val kb = (key and 0xFF) / 255.0
                val distance =
                    max(abs(r - kr), max(abs(g - kg), abs(b - kb)))
                a = ((distance - 0.04) / 0.12).coerceIn(0.0, 1.0)
                r *= a
                g *= a
                b *= a
            }
        }
        return doubleArrayOf(a, r, g, b)
    }

    private fun alphaOver(
        dst: Int,
        srcPremultR: Double,
        srcPremultG: Double,
        srcPremultB: Double,
        srcA: Double,
    ): Int {
        val dstA = ((dst ushr 24) and 0xFF) / 255.0
        val dstR = ((dst shr 16) and 0xFF) / 255.0 * dstA
        val dstG = ((dst shr 8) and 0xFF) / 255.0 * dstA
        val dstB = (dst and 0xFF) / 255.0 * dstA
        val inv = 1.0 - srcA
        val outA = srcA + dstA * inv
        if (outA <= 0.0) return 0
        fun channel(
            src: Double,
            dstPremult: Double,
        ): Int {
            val premult = src + dstPremult * inv
            return (premult / outA * 255.0 + 0.5).toInt().coerceIn(0, 255)
        }
        val a = (outA * 255.0 + 0.5).toInt().coerceIn(0, 255)
        return (a shl 24) or
            (channel(srcPremultR, dstR) shl 16) or
            (channel(srcPremultG, dstG) shl 8) or
            channel(srcPremultB, dstB)
    }
}
