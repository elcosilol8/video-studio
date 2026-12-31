package com.rotalex.videostudio.core.engine.character2

import kotlin.math.abs

/**
 * A slot is a named attachment point on the character (head, torso,
 * leftHand...). A skin fills slots with assets; swapping skins swaps the
 * whole look without touching animation, because poses reference slots,
 * never asset ids directly.
 */
public data class CharacterSlot(
    public val name: String,
    public val defaultAssetId: String? = null,
    public val required: Boolean = false,
    public val drawOrder: Int = 0,
    public val tintable: Boolean = true,
) {
    init {
        require(name.isNotBlank()) { "slot name must not be blank" }
    }
}

/** Attachment of one asset into one slot, with local offset/scale/flip. */
public data class SlotAttachment(
    public val slotName: String,
    public val assetId: String,
    public val offset: Point2 = Point2.ZERO,
    public val scale: Double = 1.0,
    public val rotationDegrees: Double = 0.0,
    public val flipX: Boolean = false,
    public val flipY: Boolean = false,
    public val tintArgb: Int = 0xFFFFFFFF.toInt(),
    public val opacity: Double = 1.0,
    public val visible: Boolean = true,
) {
    init {
        require(scale > 0.0) { "attachment scale must be positive" }
        require(opacity in 0.0..1.0) { "opacity must be in 0..1" }
    }
}

/**
 * A skin: slot -> attachment mapping plus a palette for recolouring
 * vector parts. Skins layer: a base skin plus overrides (outfit over
 * body, accessory over outfit) resolved by [SkinStack].
 */
public data class CharacterSkin(
    public val id: String,
    public val displayName: String,
    public val attachments: Map<String, SlotAttachment> = emptyMap(),
    public val paletteSwaps: Map<Int, Int> = emptyMap(),
    public val hiddenSlots: Set<String> = emptySet(),
) {
    init {
        require(id.isNotBlank()) { "skin id must not be blank" }
    }

    public fun attachment(slotName: String): SlotAttachment? = attachments[slotName]

    public fun withAttachment(attachment: SlotAttachment): CharacterSkin =
        copy(attachments = attachments + (attachment.slotName to attachment))

    public fun withoutSlot(slotName: String): CharacterSkin =
        copy(attachments = attachments - slotName, hiddenSlots = hiddenSlots + slotName)
}

/** Ordered skin layers resolved into one effective attachment map. */
public class SkinStack(
    private val layers: List<CharacterSkin>,
) {
    init {
        require(layers.isNotEmpty()) { "skin stack needs a base skin" }
    }

    /** Effective attachments: later layers override earlier per slot. */
    public fun resolve(): Map<String, SlotAttachment> {
        val result = LinkedHashMap<String, SlotAttachment>()
        for (skin in layers) {
            for (slot in skin.hiddenSlots) result.remove(slot)
            for ((slot, attachment) in skin.attachments) result[slot] = attachment
        }
        return result
    }

    /** Merged palette swaps; later layers win per source colour. */
    public fun resolvePalette(): Map<Int, Int> {
        val result = LinkedHashMap<Int, Int>()
        for (skin in layers) result.putAll(skin.paletteSwaps)
        return result
    }

    public fun attachment(slotName: String): SlotAttachment? = resolve()[slotName]
}

/** Problem found while validating a skin against slots and assets. */
public data class SkinIssue(
    public val slotName: String,
    public val message: String,
    public val isError: Boolean,
)

/** Validates skins against the slot definitions and the asset library. */
public object SkinValidator {
    public fun validate(
        skin: CharacterSkin,
        slots: List<CharacterSlot>,
        library: CharacterAssetLibrary,
    ): List<SkinIssue> {
        val issues = ArrayList<SkinIssue>()
        val slotByName = slots.associateBy { it.name }
        for ((slotName, attachment) in skin.attachments) {
            val slot = slotByName[slotName]
            if (slot == null) {
                issues.add(SkinIssue(slotName, "unknown slot '$slotName'", true))
                continue
            }
            if (library.get(attachment.assetId) == null) {
                issues.add(
                    SkinIssue(slotName, "asset '${attachment.assetId}' not in library", true),
                )
            }
            if (!slot.tintable && attachment.tintArgb != 0xFFFFFFFF.toInt()) {
                issues.add(SkinIssue(slotName, "slot is not tintable but tint is set", false))
            }
        }
        for (slot in slots) {
            if (slot.required &&
                slot.name !in skin.attachments &&
                slot.defaultAssetId == null &&
                slot.name !in skin.hiddenSlots
            ) {
                issues.add(SkinIssue(slot.name, "required slot has no attachment", true))
            }
        }
        return issues
    }

    /** Fills missing slots from slot defaults, returning a complete skin. */
    public fun withDefaults(
        skin: CharacterSkin,
        slots: List<CharacterSlot>,
    ): CharacterSkin {
        val attachments = LinkedHashMap(skin.attachments)
        for (slot in slots) {
            if (slot.name !in attachments && slot.name !in skin.hiddenSlots) {
                slot.defaultAssetId?.let { assetId ->
                    attachments[slot.name] = SlotAttachment(slot.name, assetId)
                }
            }
        }
        return skin.copy(attachments = attachments)
    }
}

/**
 * Colour operations for skins: palette swaps, tinting, hue rotation.
 * Works on packed ARGB; hue math in HSL so outfit recolours keep shading.
 */
public object SkinColor {
    /** Applies exact palette swaps to a raster (new array). */
    public fun applyPaletteSwap(
        pixels: IntArray,
        swaps: Map<Int, Int>,
    ): IntArray {
        if (swaps.isEmpty()) return pixels.copyOf()
        return IntArray(pixels.size) { i -> swaps[pixels[i]] ?: pixels[i] }
    }

    /** Applies palette swaps with colour-distance tolerance. */
    public fun applyPaletteSwapFuzzy(
        pixels: IntArray,
        swaps: Map<Int, Int>,
        tolerance: Double = 0.05,
    ): IntArray {
        if (swaps.isEmpty()) return pixels.copyOf()
        val entries = swaps.entries.toList()
        return IntArray(pixels.size) { i ->
            val pixel = pixels[i]
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha == 0) return@IntArray pixel
            var best: Int? = null
            var bestDistance = Double.MAX_VALUE
            for ((from, to) in entries) {
                val distance = colorDistance(pixel, from)
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = to
                }
            }
            if (best != null && bestDistance <= tolerance) {
                (alpha shl 24) or (best and 0x00FFFFFF)
            } else {
                pixel
            }
        }
    }

    /** Euclidean distance in normalised RGB. */
    public fun colorDistance(
        a: Int,
        b: Int,
    ): Double {
        val dr = (((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) / 255.0
        val dg = (((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) / 255.0
        val db = ((a and 0xFF) - (b and 0xFF)) / 255.0
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
    }

    /** Multiplies colour channels by [tintArgb] (alpha untouched). */
    public fun applyTint(
        pixels: IntArray,
        tintArgb: Int,
    ): IntArray {
        if (tintArgb == 0xFFFFFFFF.toInt()) return pixels.copyOf()
        val tr = (tintArgb shr 16) and 0xFF
        val tg = (tintArgb shr 8) and 0xFF
        val tb = tintArgb and 0xFF
        return IntArray(pixels.size) { i ->
            val pixel = pixels[i]
            val alpha = pixel and 0xFF000000.toInt()
            val r = ((pixel shr 16) and 0xFF) * tr / 255
            val g = ((pixel shr 8) and 0xFF) * tg / 255
            val b = (pixel and 0xFF) * tb / 255
            alpha or (r shl 16) or (g shl 8) or b
        }
    }

    /** Rotates hue by [degrees] for every pixel, preserving alpha. */
    public fun rotateHue(
        pixels: IntArray,
        degrees: Double,
    ): IntArray = IntArray(pixels.size) { i -> rotateHuePixel(pixels[i], degrees) }

    public fun rotateHuePixel(
        argb: Int,
        degrees: Double,
    ): Int {
        val alpha = (argb ushr 24) and 0xFF
        if (alpha == 0) return argb
        val r = ((argb shr 16) and 0xFF) / 255.0
        val g = ((argb shr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        val hsl = rgbToHsl(r, g, b)
        val rotated = hslToRgb((hsl.first + degrees) % 360.0, hsl.second, hsl.third)
        return (alpha shl 24) or
            ((rotated.first * 255 + 0.5).toInt() shl 16) or
            ((rotated.second * 255 + 0.5).toInt() shl 8) or
            (rotated.third * 255 + 0.5).toInt()
    }

    /** RGB (0..1) to HSL (hue degrees, saturation, lightness). */
    public fun rgbToHsl(
        r: Double,
        g: Double,
        b: Double,
    ): Triple<Double, Double, Double> {
        val maxChannel = maxOf(r, g, b)
        val minChannel = minOf(r, g, b)
        val lightness = (maxChannel + minChannel) / 2.0
        if (maxChannel == minChannel) return Triple(0.0, 0.0, lightness)
        val delta = maxChannel - minChannel
        val saturation =
            if (lightness > 0.5) {
                delta / (2.0 - maxChannel - minChannel)
            } else {
                delta / (maxChannel + minChannel)
            }
        val hue =
            when (maxChannel) {
                r -> 60.0 * (((g - b) / delta) % 6.0)
                g -> 60.0 * ((b - r) / delta + 2.0)
                else -> 60.0 * ((r - g) / delta + 4.0)
            }
        return Triple(if (hue < 0) hue + 360.0 else hue, saturation, lightness)
    }

    /** HSL to RGB (0..1). */
    public fun hslToRgb(
        hue: Double,
        saturation: Double,
        lightness: Double,
    ): Triple<Double, Double, Double> {
        val h = ((hue % 360.0) + 360.0) % 360.0
        val chroma = (1.0 - abs(2.0 * lightness - 1.0)) * saturation
        val x = chroma * (1.0 - abs((h / 60.0) % 2.0 - 1.0))
        val m = lightness - chroma / 2.0
        val (r, g, b) =
            when {
                h < 60 -> Triple(chroma, x, 0.0)
                h < 120 -> Triple(x, chroma, 0.0)
                h < 180 -> Triple(0.0, chroma, x)
                h < 240 -> Triple(0.0, x, chroma)
                h < 300 -> Triple(x, 0.0, chroma)
                else -> Triple(chroma, 0.0, x)
            }
        return Triple(r + m, g + m, b + m)
    }

    /** Interpolates two ARGB colours (straight alpha). */
    public fun lerpArgb(
        a: Int,
        b: Int,
        t: Double,
    ): Int {
        fun channel(shift: Int): Int {
            val ca = (a shr shift) and 0xFF
            val cb = (b shr shift) and 0xFF
            return (ca + (cb - ca) * t + 0.5).toInt().coerceIn(0, 255)
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or
            (channel(8) shl 8) or channel(0)
    }

    /** Adjusts brightness/contrast/saturation in one pass. */
    public fun adjust(
        pixels: IntArray,
        brightness: Double = 0.0,
        contrast: Double = 1.0,
        saturation: Double = 1.0,
    ): IntArray =
        IntArray(pixels.size) { i ->
            val pixel = pixels[i]
            val alpha = pixel and 0xFF000000.toInt()
            var r = ((pixel shr 16) and 0xFF) / 255.0
            var g = ((pixel shr 8) and 0xFF) / 255.0
            var b = (pixel and 0xFF) / 255.0
            val grey = 0.2126 * r + 0.7152 * g + 0.0722 * b
            r = grey + (r - grey) * saturation
            g = grey + (g - grey) * saturation
            b = grey + (b - grey) * saturation

            fun finish(v: Double): Int = (((v - 0.5) * contrast + 0.5 + brightness).coerceIn(0.0, 1.0) * 255 + 0.5).toInt()
            alpha or (finish(r) shl 16) or (finish(g) shl 8) or finish(b)
        }
}

/**
 * Resolved draw entry for one slot at render time: asset plus the final
 * transform inputs the compositor needs, already skin-resolved.
 */
public data class ResolvedPart(
    public val slot: CharacterSlot,
    public val attachment: SlotAttachment,
    public val asset: CharacterAsset,
) {
    public val drawOrder: Int get() = slot.drawOrder

    /** Design-space size after attachment scale. */
    public fun scaledSize(): Point2 = Point2(asset.designWidth * attachment.scale, asset.designHeight * attachment.scale)
}

/** Resolves a skin stack into draw-ordered parts. */
public fun resolveSkinParts(
    stack: SkinStack,
    slots: List<CharacterSlot>,
    library: CharacterAssetLibrary,
): List<ResolvedPart> {
    val attachments = stack.resolve()
    val parts = ArrayList<ResolvedPart>()
    for (slot in slots) {
        val attachment =
            attachments[slot.name] ?: slot.defaultAssetId?.let {
                SlotAttachment(slot.name, it)
            } ?: continue
        if (!attachment.visible) continue
        val asset = library.get(attachment.assetId) ?: continue
        parts.add(ResolvedPart(slot, attachment, asset))
    }
    return parts.sortedBy { it.drawOrder }
}

/** Bounding rect of a resolved part placed at [slotPosition]. */
public fun partBounds(
    part: ResolvedPart,
    slotPosition: Point2,
): Rect2 {
    val size = part.scaledSize()
    val pivot = part.asset.pivotPixels() * part.attachment.scale
    val topLeft =
        Point2(
            slotPosition.x + part.attachment.offset.x - pivot.x,
            slotPosition.y + part.attachment.offset.y - pivot.y,
        )
    return Rect2(topLeft.x, topLeft.y, size.x, size.y)
}

/** Whole-character bounds from placed parts. */
public fun characterBounds(
    parts: List<ResolvedPart>,
    slotPositions: Map<String, Point2>,
): Rect2? {
    var result: Rect2? = null
    for (part in parts) {
        val position = slotPositions[part.slot.name] ?: continue
        val bounds = partBounds(part, position)
        result = result?.union(bounds) ?: bounds
    }
    return result
}
