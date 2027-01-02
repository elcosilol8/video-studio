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

/*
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

/** Offset from a pixel corner to its centre, in pixels. */
private const val PIXEL_CENTER_OFFSET: Double = 0.5

/** Added before truncating to an integer channel value (round half up). */
private const val ROUNDING_OFFSET: Double = 0.5

/** Coverage at the exact shape edge, before the analytic falloff. */
private const val HALF_COVERAGE: Double = 0.5

/** Largest value of one 8-bit colour channel. */
private const val MAX_CHANNEL: Int = 255

/** Mask isolating one 8-bit colour channel after shifting it down. */
private const val CHANNEL_MASK: Int = 0xFF

/** Mask keeping the RGB channels of a packed ARGB colour, dropping alpha. */
private const val RGB_MASK: Int = 0x00FFFFFF

private const val ALPHA_SHIFT: Int = 24
private const val RED_SHIFT: Int = 16
private const val GREEN_SHIFT: Int = 8

/** Rounded-rect corner centre offset in normalised shape space. */
private const val ROUNDED_RECT_INSET: Double = 0.72

/** Rounded-rect corner radius in normalised shape space. */
private const val ROUNDED_RECT_RADIUS: Double = 0.28

/** Capsule spine half-length in normalised shape space. */
private const val CAPSULE_CENTER_LIMIT: Double = 0.55

/** Capsule radius in normalised shape space. */
private const val CAPSULE_RADIUS: Double = 0.45

/** Design height pose offsets are authored at, in pixels. */
private const val POSE_DESIGN_HEIGHT: Double = 900.0

private const val DEGREES_IN_HALF_CIRCLE: Double = 180.0

/** Colour-key distance at or below which a pixel is fully transparent. */
private const val COLOR_KEY_TRANSPARENT_DISTANCE: Double = 0.04

/** Colour-key distance span over which alpha feathers from 0 to 1. */
private const val COLOR_KEY_FEATHER_WIDTH: Double = 0.12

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
        return when {
            frames == null -> fallback?.pixels(asset, timeSeconds)
            frames.isEmpty() -> null
            else -> frames[asset.frameAtTime(timeSeconds).coerceIn(0, frames.size - 1)]
        }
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
        val rgb = color and RGB_MASK
        val argb = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val u = (x + PIXEL_CENTER_OFFSET) / w * 2.0 - 1.0
                val v = (y + PIXEL_CENTER_OFFSET) / h * 2.0 - 1.0
                val coverage = coverage(shape, u, v, w, h)
                if (coverage > 0.0) {
                    val a =
                        (coverage * MAX_CHANNEL + ROUNDING_OFFSET)
                            .toInt()
                            .coerceIn(0, MAX_CHANNEL)
                    argb[y * w + x] = (a shl ALPHA_SHIFT) or rgb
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
                ProceduralVectorShape.ELLIPSE -> {
                    kotlin.math.sqrt(u * u + v * v) - 1.0
                }

                ProceduralVectorShape.RECT -> {
                    max(abs(u), abs(v)) - 1.0
                }

                ProceduralVectorShape.ROUNDED_RECT -> {
                    val qx = abs(u) - ROUNDED_RECT_INSET
                    val qy = abs(v) - ROUNDED_RECT_INSET
                    kotlin.math.sqrt(max(qx, 0.0) * max(qx, 0.0) + max(qy, 0.0) * max(qy, 0.0)) +
                        min(max(qx, qy), 0.0) - ROUNDED_RECT_RADIUS
                }

                ProceduralVectorShape.CAPSULE -> {
                    val cy = v.coerceIn(-CAPSULE_CENTER_LIMIT, CAPSULE_CENTER_LIMIT)
                    kotlin.math.sqrt(u * u + (v - cy) * (v - cy)) - CAPSULE_RADIUS
                }
            }
        return (HALF_COVERAGE - d / edge).coerceIn(0.0, 1.0)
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

/**
 * One raster pass: [members] already in draw order (back to front),
 * [placements] and [poses] keyed by character id, drawn into [roi] of a
 * stage whose pixel (0,0) is the stage origin at [timeSeconds] over
 * [backgroundArgb]. A member without a pose is drawn at rest, without a
 * placement at the stage centre floor.
 */
public data class CharacterRasterRequest(
    public val members: List<Pair<String, MemberRenderSpec>>,
    public val placements: Map<String, CharacterPlacement>,
    public val poses: Map<String, CharacterPose>,
    public val stage: Stage,
    public val roi: Roi,
    public val backgroundArgb: Int,
    public val timeSeconds: Double,
)

/** Raster outcome: pixels plus asset ids that had no source pixels. */
public class CharacterRasterResult(
    public val image: ImageBuffer,
    public val missingAssetIds: List<String>,
)

public object CharacterRasterizer {
    /** Draws one [CharacterRasterRequest] into a fresh image. */
    public fun render(request: CharacterRasterRequest): CharacterRasterResult {
        val roi = request.roi
        val canvas = IntArray(roi.w * roi.h) { request.backgroundArgb }
        val missing = ArrayList<String>()
        val context = MemberDrawContext(canvas, roi, request.timeSeconds, missing)
        for ((characterId, spec) in request.members) {
            val placement =
                request.placements[characterId]
                    ?: CharacterPlacement(
                        characterId,
                        Point2(request.stage.width / 2.0, request.stage.floorY),
                    )
            val pose = request.poses[characterId] ?: CharacterPose("rest")
            drawMember(context, spec, placement, pose)
        }
        return CharacterRasterResult(
            ImageBuffer(roi.w, roi.h, canvas),
            missing.distinct().sorted(),
        )
    }

    private fun drawMember(
        context: MemberDrawContext,
        spec: MemberRenderSpec,
        placement: CharacterPlacement,
        pose: CharacterPose,
    ) {
        val state =
            MemberDrawState(
                spec = spec,
                placement = placement,
                pose = pose,
                palette = spec.skinStack.resolvePalette(),
                poseScale = spec.designHeight / POSE_DESIGN_HEIGHT,
                facingSign = if (placement.facing == Facing.LEFT) -1.0 else 1.0,
            )
        val parts = resolveSkinParts(spec.skinStack, spec.slots, spec.library)
        for (part in parts) {
            drawResolvedPart(context, state, part)
        }
    }

    private fun drawResolvedPart(
        context: MemberDrawContext,
        state: MemberDrawState,
        part: ResolvedPart,
    ) {
        val spec = state.spec
        val placement = state.placement
        val source = spec.pixelSource.pixels(part.asset, context.timeSeconds)
        if (source == null) {
            context.missing.add(part.asset.id)
            return
        }
        val slotRest = spec.slotPositions[part.slot.name] ?: Point2.ZERO
        val slotPose = state.pose.slot(part.slot.name)
        val localX =
            slotRest.x + part.attachment.offset.x + slotPose.offset.x * state.poseScale
        val localY =
            slotRest.y + part.attachment.offset.y + slotPose.offset.y * state.poseScale
        val pivotWorld =
            Point2(
                placement.position.x + state.facingSign * localX * placement.scale,
                placement.position.y + localY * placement.scale,
            )
        val rotationDegrees =
            (part.attachment.rotationDegrees + slotPose.rotationDegrees) * state.facingSign
        val scaleX =
            placement.scale * part.attachment.scale * slotPose.scaleX *
                (if (part.attachment.flipX) -1.0 else 1.0)
        val scaleY =
            placement.scale * part.attachment.scale * slotPose.scaleY *
                (if (part.attachment.flipY) -1.0 else 1.0)
        val opacity = spec.opacity * part.attachment.opacity * slotPose.opacity
        if (opacity <= 0.0) return
        drawPart(
            context,
            PartDrawRequest(
                part = part,
                source = source,
                palette = state.palette,
                pivotWorld = pivotWorld,
                rotationDegrees = rotationDegrees,
                scaleX = state.facingSign * scaleX,
                scaleY = scaleY,
                opacity = opacity,
            ),
        )
    }

    private fun drawPart(
        context: MemberDrawContext,
        request: PartDrawRequest,
    ) {
        if (request.scaleX == 0.0 || request.scaleY == 0.0) return
        val transform = PartTransform(request)
        val bounds = partBounds(context.roi, request, transform) ?: return
        for (py in bounds.y0..bounds.y1) {
            for (px in bounds.x0..bounds.x1) {
                compositePixel(context, request, transform, px, py)
            }
        }
    }

    /** World-space bounding box of the part's design corners, clipped to [roi]. */
    private fun partBounds(
        roi: Roi,
        request: PartDrawRequest,
        transform: PartTransform,
    ): PixelBounds? {
        val asset = request.part.asset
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
            val dx = (corner.x - transform.pivotDesign.x) * request.scaleX
            val dy = (corner.y - transform.pivotDesign.y) * request.scaleY
            val wx = request.pivotWorld.x + dx * transform.cosT - dy * transform.sinT
            val wy = request.pivotWorld.y + dx * transform.sinT + dy * transform.cosT
            minX = min(minX, wx)
            minY = min(minY, wy)
            maxX = max(maxX, wx)
            maxY = max(maxY, wy)
        }
        val bounds =
            PixelBounds(
                x0 = max(roi.x, floor(minX).toInt()),
                y0 = max(roi.y, floor(minY).toInt()),
                x1 = min(roi.x + roi.w - 1, ceil(maxX).toInt()),
                y1 = min(roi.y + roi.h - 1, ceil(maxY).toInt()),
            )
        return if (bounds.x1 < bounds.x0 || bounds.y1 < bounds.y0) null else bounds
    }

    /** Composites one stage pixel of a part over the canvas, if covered. */
    private fun compositePixel(
        context: MemberDrawContext,
        request: PartDrawRequest,
        transform: PartTransform,
        px: Int,
        py: Int,
    ) {
        val asset = request.part.asset
        val relX = px + PIXEL_CENTER_OFFSET - request.pivotWorld.x
        val relY = py + PIXEL_CENTER_OFFSET - request.pivotWorld.y
        val unrotX = relX * transform.cosT + relY * transform.sinT
        val unrotY = -relX * transform.sinT + relY * transform.cosT
        val designX = transform.pivotDesign.x + unrotX / request.scaleX
        val designY = transform.pivotDesign.y + unrotY / request.scaleY
        val insideX = designX in 0.0..<asset.designWidth
        val insideY = designY in 0.0..<asset.designHeight
        val sample =
            if (insideX && insideY) {
                sampleBilinear(
                    request.source,
                    designX * transform.srcScaleX - PIXEL_CENTER_OFFSET,
                    designY * transform.srcScaleY - PIXEL_CENTER_OFFSET,
                    asset,
                    request.palette,
                )
            } else {
                null
            }
        if (sample != null) {
            val srcA = sample.a * request.opacity
            if (srcA > 0.0) {
                val roi = context.roi
                val idx = (py - roi.y) * roi.w + (px - roi.x)
                context.canvas[idx] =
                    alphaOver(
                        dst = context.canvas[idx],
                        srcPremultR = sample.r * transform.tintR * request.opacity,
                        srcPremultG = sample.g * transform.tintG * request.opacity,
                        srcPremultB = sample.b * transform.tintB * request.opacity,
                        srcA = srcA,
                    )
            }
        }
    }

    /**
     * Bilinear sample in premultiplied space: rgb premultiplied by a,
     * each 0..1, or null when fully transparent.
     */
    private fun sampleBilinear(
        source: AssetPixels,
        sx: Double,
        sy: Double,
        asset: CharacterAsset,
        palette: Map<Int, Int>,
    ): PremultipliedColor? {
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
                a += premult.a * weight
                r += premult.r * weight
                g += premult.g * weight
                b += premult.b * weight
            }
        }
        if (a <= 0.0) return null
        return PremultipliedColor(a, r, g, b)
    }

    private fun toPremultiplied(
        pixel: Int,
        asset: CharacterAsset,
    ): PremultipliedColor {
        var a = channel(pixel, ALPHA_SHIFT)
        var r = channel(pixel, RED_SHIFT)
        var g = channel(pixel, GREEN_SHIFT)
        var b = channel(pixel, 0)
        when (asset.alphaMode) {
            AlphaMode.STRAIGHT -> {
                r *= a
                g *= a
                b *= a
            }

            AlphaMode.PREMULTIPLIED -> {
                Unit
            }

            AlphaMode.OPAQUE -> {
                a = 1.0
            }

            AlphaMode.COLOR_KEY -> {
                val key = asset.keyColorArgb
                val kr = channel(key, RED_SHIFT)
                val kg = channel(key, GREEN_SHIFT)
                val kb = channel(key, 0)
                val distance =
                    max(abs(r - kr), max(abs(g - kg), abs(b - kb)))
                a =
                    ((distance - COLOR_KEY_TRANSPARENT_DISTANCE) / COLOR_KEY_FEATHER_WIDTH)
                        .coerceIn(0.0, 1.0)
                r *= a
                g *= a
                b *= a
            }
        }
        return PremultipliedColor(a, r, g, b)
    }

    private fun alphaOver(
        dst: Int,
        srcPremultR: Double,
        srcPremultG: Double,
        srcPremultB: Double,
        srcA: Double,
    ): Int {
        val dstA = channel(dst, ALPHA_SHIFT)
        val dstR = channel(dst, RED_SHIFT) * dstA
        val dstG = channel(dst, GREEN_SHIFT) * dstA
        val dstB = channel(dst, 0) * dstA
        val inv = 1.0 - srcA
        val outA = srcA + dstA * inv
        if (outA <= 0.0) return 0

        fun channelByte(
            src: Double,
            dstPremult: Double,
        ): Int {
            val premult = src + dstPremult * inv
            return (premult / outA * MAX_CHANNEL + ROUNDING_OFFSET)
                .toInt()
                .coerceIn(0, MAX_CHANNEL)
        }

        val a = (outA * MAX_CHANNEL + ROUNDING_OFFSET).toInt().coerceIn(0, MAX_CHANNEL)
        return (a shl ALPHA_SHIFT) or
            (channelByte(srcPremultR, dstR) shl RED_SHIFT) or
            (channelByte(srcPremultG, dstG) shl GREEN_SHIFT) or
            channelByte(srcPremultB, dstB)
    }

    /** One packed-ARGB channel at [shift], normalised to 0..1. */
    private fun channel(
        pixel: Int,
        shift: Int,
    ): Double = ((pixel shr shift) and CHANNEL_MASK).toDouble() / MAX_CHANNEL

    /** Colour with rgb premultiplied by alpha, each channel 0..1. */
    private data class PremultipliedColor(
        val a: Double,
        val r: Double,
        val g: Double,
        val b: Double,
    )

    /** Canvas and bookkeeping shared by every member of one render pass. */
    private class MemberDrawContext(
        val canvas: IntArray,
        val roi: Roi,
        val timeSeconds: Double,
        val missing: MutableList<String>,
    )

    /** Per-member values resolved once, before drawing its parts. */
    private data class MemberDrawState(
        val spec: MemberRenderSpec,
        val placement: CharacterPlacement,
        val pose: CharacterPose,
        val palette: Map<Int, Int>,
        val poseScale: Double,
        val facingSign: Double,
    )

    /** Everything needed to draw one resolved part. */
    private data class PartDrawRequest(
        val part: ResolvedPart,
        val source: AssetPixels,
        val palette: Map<Int, Int>,
        val pivotWorld: Point2,
        val rotationDegrees: Double,
        val scaleX: Double,
        val scaleY: Double,
        val opacity: Double,
    )

    /** Inclusive pixel bounds of a part on the stage. */
    private data class PixelBounds(
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
    )

    /** Per-part values derived once, before the per-pixel loop. */
    private class PartTransform(
        request: PartDrawRequest,
    ) {
        val pivotDesign: Point2 = request.part.asset.pivotPixels()
        private val theta: Double =
            request.rotationDegrees * Math.PI / DEGREES_IN_HALF_CIRCLE
        val cosT: Double = cos(theta)
        val sinT: Double = sin(theta)
        val tintR: Double = channel(request.part.attachment.tintArgb, RED_SHIFT)
        val tintG: Double = channel(request.part.attachment.tintArgb, GREEN_SHIFT)
        val tintB: Double = channel(request.part.attachment.tintArgb, 0)
        val srcScaleX: Double = request.source.width / request.part.asset.designWidth
        val srcScaleY: Double = request.source.height / request.part.asset.designHeight
    }
}
