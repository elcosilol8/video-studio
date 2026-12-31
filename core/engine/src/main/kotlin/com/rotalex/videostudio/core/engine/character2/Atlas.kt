package com.rotalex.videostudio.core.engine.character2

import kotlin.math.max
import kotlin.math.min

/** Integer rectangle inside a texture atlas. */
public data class AtlasRect(
    public val x: Int,
    public val y: Int,
    public val width: Int,
    public val height: Int,
) {
    public val right: Int get() = x + width
    public val bottom: Int get() = y + height
    public val area: Int get() = width * height

    public fun contains(other: AtlasRect): Boolean = other.x >= x && other.y >= y && other.right <= right && other.bottom <= bottom

    public fun intersects(other: AtlasRect): Boolean = x < other.right && right > other.x && y < other.bottom && bottom > other.y

    /** UV coordinates (u0, v0, u1, v1) inside an atlas of the given size. */
    public fun uv(
        atlasWidth: Int,
        atlasHeight: Int,
    ): DoubleArray =
        doubleArrayOf(
            x.toDouble() / atlasWidth,
            y.toDouble() / atlasHeight,
            right.toDouble() / atlasWidth,
            bottom.toDouble() / atlasHeight,
        )
}

/** One sprite placed in an atlas, with its source trim information. */
public data class AtlasEntry(
    public val id: String,
    public val rect: AtlasRect,
    public val rotated: Boolean = false,
    public val trimOffsetX: Int = 0,
    public val trimOffsetY: Int = 0,
    public val sourceWidth: Int = rect.width,
    public val sourceHeight: Int = rect.height,
) {
    /** Width as stored (swapped when rotated 90 degrees). */
    public val storedWidth: Int get() = rect.width
    public val storedHeight: Int get() = rect.height
}

/** Sprite to pack: id plus pixel size (after trimming). */
public data class SpriteSpec(
    public val id: String,
    public val width: Int,
    public val height: Int,
    public val trimOffsetX: Int = 0,
    public val trimOffsetY: Int = 0,
    public val sourceWidth: Int = width,
    public val sourceHeight: Int = height,
) {
    init {
        require(width > 0 && height > 0) { "sprite size must be positive" }
    }

    public val area: Int get() = width * height
}

/** Packing result: atlas size, placements, and what did not fit. */
public data class AtlasPackResult(
    public val atlasWidth: Int,
    public val atlasHeight: Int,
    public val entries: List<AtlasEntry>,
    public val unpacked: List<String>,
) {
    public val occupancy: Double
        get() =
            if (atlasWidth * atlasHeight == 0) {
                0.0
            } else {
                entries.sumOf { it.rect.area }.toDouble() / (atlasWidth * atlasHeight)
            }

    public fun entry(id: String): AtlasEntry? = entries.firstOrNull { it.id == id }
}

/**
 * MaxRects bin packing (best short side fit) for character part atlases.
 * Deterministic: sprites are sorted by height then id before packing, so
 * the same input set always produces the same atlas — required for
 * reproducible builds and golden-image tests.
 */
public class AtlasPacker(
    private val maxWidth: Int = 2048,
    private val maxHeight: Int = 2048,
    private val padding: Int = 2,
    private val allowRotation: Boolean = true,
    private val powerOfTwo: Boolean = true,
) {
    init {
        require(maxWidth > 0 && maxHeight > 0) { "atlas size must be positive" }
        require(padding >= 0) { "padding must be non-negative" }
    }

    /** Packs [sprites] into one atlas; overflow ids land in [AtlasPackResult.unpacked]. */
    public fun pack(sprites: List<SpriteSpec>): AtlasPackResult {
        val sorted =
            sprites.sortedWith(
                compareByDescending<SpriteSpec> { it.height }.thenBy { it.id },
            )
        val freeRects = ArrayList<AtlasRect>()
        freeRects.add(AtlasRect(0, 0, maxWidth, maxHeight))
        val entries = ArrayList<AtlasEntry>()
        val unpacked = ArrayList<String>()
        for (sprite in sorted) {
            val placement = findPlacement(freeRects, sprite)
            if (placement == null) {
                unpacked.add(sprite.id)
                continue
            }
            val (rect, rotated) = placement
            entries.add(
                AtlasEntry(
                    id = sprite.id,
                    rect = rect,
                    rotated = rotated,
                    trimOffsetX = sprite.trimOffsetX,
                    trimOffsetY = sprite.trimOffsetY,
                    sourceWidth = sprite.sourceWidth,
                    sourceHeight = sprite.sourceHeight,
                ),
            )
            splitFreeRects(freeRects, rect.expandedBy(padding))
            pruneFreeRects(freeRects)
        }
        val usedWidth = entries.maxOfOrNull { it.rect.right } ?: 0
        val usedHeight = entries.maxOfOrNull { it.rect.bottom } ?: 0
        return AtlasPackResult(
            atlasWidth = if (powerOfTwo) nextPowerOfTwo(max(1, usedWidth)) else usedWidth,
            atlasHeight = if (powerOfTwo) nextPowerOfTwo(max(1, usedHeight)) else usedHeight,
            entries = entries.sortedBy { it.id },
            unpacked = unpacked,
        )
    }

    /** Packs into as many atlases as needed. */
    public fun packMulti(sprites: List<SpriteSpec>): List<AtlasPackResult> {
        val results = ArrayList<AtlasPackResult>()
        var remaining = sprites
        while (remaining.isNotEmpty()) {
            val result = pack(remaining)
            if (result.entries.isEmpty()) {
                // A sprite larger than the atlas: report it alone.
                results.add(
                    AtlasPackResult(
                        maxWidth,
                        maxHeight,
                        emptyList(),
                        remaining.map { it.id },
                    ),
                )
                break
            }
            results.add(result)
            val packedIds = result.entries.map { it.id }.toSet()
            remaining = remaining.filter { it.id !in packedIds }
        }
        return results
    }

    private fun findPlacement(
        freeRects: List<AtlasRect>,
        sprite: SpriteSpec,
    ): Pair<AtlasRect, Boolean>? {
        var best: Pair<AtlasRect, Boolean>? = null
        var bestShortSide = Int.MAX_VALUE
        var bestLongSide = Int.MAX_VALUE

        fun consider(
            width: Int,
            height: Int,
            rotated: Boolean,
        ) {
            for (free in freeRects) {
                if (width > free.width || height > free.height) continue
                val leftoverX = free.width - width
                val leftoverY = free.height - height
                val shortSide = min(leftoverX, leftoverY)
                val longSide = max(leftoverX, leftoverY)
                if (shortSide < bestShortSide ||
                    (shortSide == bestShortSide && longSide < bestLongSide)
                ) {
                    bestShortSide = shortSide
                    bestLongSide = longSide
                    best = AtlasRect(free.x, free.y, width, height) to rotated
                }
            }
        }
        consider(sprite.width, sprite.height, rotated = false)
        if (allowRotation && sprite.width != sprite.height) {
            consider(sprite.height, sprite.width, rotated = true)
        }
        return best
    }

    private fun splitFreeRects(
        freeRects: MutableList<AtlasRect>,
        used: AtlasRect,
    ) {
        var index = 0
        while (index < freeRects.size) {
            val free = freeRects[index]
            if (!free.intersects(used)) {
                index++
                continue
            }
            freeRects.removeAt(index)
            // Left strip
            if (used.x > free.x) {
                freeRects.add(AtlasRect(free.x, free.y, used.x - free.x, free.height))
            }
            // Right strip
            if (used.right < free.right) {
                freeRects.add(
                    AtlasRect(used.right, free.y, free.right - used.right, free.height),
                )
            }
            // Top strip
            if (used.y > free.y) {
                freeRects.add(AtlasRect(free.x, free.y, free.width, used.y - free.y))
            }
            // Bottom strip
            if (used.bottom < free.bottom) {
                freeRects.add(
                    AtlasRect(free.x, used.bottom, free.width, free.bottom - used.bottom),
                )
            }
        }
    }

    private fun pruneFreeRects(freeRects: MutableList<AtlasRect>) {
        var i = 0
        while (i < freeRects.size) {
            var j = i + 1
            var removedI = false
            while (j < freeRects.size) {
                when {
                    freeRects[j].contains(freeRects[i]) -> {
                        freeRects.removeAt(i)
                        removedI = true
                        break
                    }
                    freeRects[i].contains(freeRects[j]) -> freeRects.removeAt(j)
                    else -> j++
                }
            }
            if (!removedI) i++
        }
    }

    private fun AtlasRect.expandedBy(amount: Int): AtlasRect = AtlasRect(x, y, width + amount, height + amount)
}

/** Smallest power of two >= [value] (value >= 1). */
public fun nextPowerOfTwo(value: Int): Int {
    require(value >= 1) { "value must be positive" }
    var result = 1
    while (result < value) result = result shl 1
    return result
}

/**
 * Trims transparent borders of a sprite, returning the spec to pack plus
 * offsets needed to reconstruct the original placement.
 */
public fun trimSprite(
    id: String,
    pixels: IntArray,
    width: Int,
    height: Int,
    threshold: Int = 0,
): SpriteSpec? {
    val bounds =
        AlphaAnalysis.contentBounds(pixels, width, height, threshold)
            ?: return null
    return SpriteSpec(
        id = id,
        width = bounds.width.toInt(),
        height = bounds.height.toInt(),
        trimOffsetX = bounds.x.toInt(),
        trimOffsetY = bounds.y.toInt(),
        sourceWidth = width,
        sourceHeight = height,
    )
}

/**
 * Builds atlas pixels by blitting sprite rasters into their entries.
 * Rotated entries are stored rotated 90 degrees clockwise.
 */
public fun buildAtlasPixels(
    result: AtlasPackResult,
    spritePixels: Map<String, IntArray>,
    spriteSizes: Map<String, Pair<Int, Int>>,
): IntArray {
    val atlas = IntArray(result.atlasWidth * result.atlasHeight)
    for (entry in result.entries) {
        val pixels = spritePixels[entry.id] ?: continue
        val (spriteWidth, spriteHeight) = spriteSizes[entry.id] ?: continue
        // Source region is the trimmed area inside the original sprite.
        val sourceX = entry.trimOffsetX
        val sourceY = entry.trimOffsetY
        val trimmedWidth = if (entry.rotated) entry.rect.height else entry.rect.width
        val trimmedHeight = if (entry.rotated) entry.rect.width else entry.rect.height
        for (y in 0 until trimmedHeight) {
            for (x in 0 until trimmedWidth) {
                val sx = sourceX + x
                val sy = sourceY + y
                if (sx !in 0 until spriteWidth || sy !in 0 until spriteHeight) continue
                val pixel = pixels[sy * spriteWidth + sx]
                val (dx, dy) =
                    if (entry.rotated) {
                        // Clockwise: (x, y) -> (height-1-y, x)
                        (entry.rect.x + (trimmedHeight - 1 - y)) to (entry.rect.y + x)
                    } else {
                        (entry.rect.x + x) to (entry.rect.y + y)
                    }
                if (dx in 0 until result.atlasWidth && dy in 0 until result.atlasHeight) {
                    atlas[dy * result.atlasWidth + dx] = pixel
                }
            }
        }
    }
    return atlas
}

/** Extrudes edge pixels into the padding ring to stop mip bleeding. */
public fun extrudeEdges(
    atlasPixels: IntArray,
    atlasWidth: Int,
    atlasHeight: Int,
    entries: List<AtlasEntry>,
    amount: Int = 1,
) {
    require(atlasPixels.size == atlasWidth * atlasHeight) { "pixel count mismatch" }
    for (entry in entries) {
        val rect = entry.rect
        for (step in 1..amount) {
            // Top and bottom rows
            for (x in rect.x until rect.right) {
                copyPixel(atlasPixels, atlasWidth, atlasHeight, x, rect.y, x, rect.y - step)
                copyPixel(
                    atlasPixels,
                    atlasWidth,
                    atlasHeight,
                    x,
                    rect.bottom - 1,
                    x,
                    rect.bottom - 1 + step,
                )
            }
            // Left and right columns (including corners)
            for (y in rect.y - step until rect.bottom + step) {
                val clampedY = y.coerceIn(rect.y, rect.bottom - 1)
                copyPixel(atlasPixels, atlasWidth, atlasHeight, rect.x, clampedY, rect.x - step, y)
                copyPixel(
                    atlasPixels,
                    atlasWidth,
                    atlasHeight,
                    rect.right - 1,
                    clampedY,
                    rect.right - 1 + step,
                    y,
                )
            }
        }
    }
}

private fun copyPixel(
    pixels: IntArray,
    width: Int,
    height: Int,
    fromX: Int,
    fromY: Int,
    toX: Int,
    toY: Int,
) {
    if (fromX !in 0 until width || fromY !in 0 until height) return
    if (toX !in 0 until width || toY !in 0 until height) return
    pixels[toY * width + toX] = pixels[fromY * width + fromX]
}

/** Simple shelf packer kept for comparison/fallback on tiny sets. */
public fun packShelves(
    sprites: List<SpriteSpec>,
    atlasWidth: Int,
    padding: Int = 2,
): AtlasPackResult {
    val sorted = sprites.sortedByDescending { it.height }
    val entries = ArrayList<AtlasEntry>()
    val unpacked = ArrayList<String>()
    var cursorX = 0
    var cursorY = 0
    var shelfHeight = 0
    for (sprite in sorted) {
        if (sprite.width > atlasWidth) {
            unpacked.add(sprite.id)
            continue
        }
        if (cursorX + sprite.width > atlasWidth) {
            cursorX = 0
            cursorY += shelfHeight + padding
            shelfHeight = 0
        }
        entries.add(
            AtlasEntry(
                sprite.id,
                AtlasRect(cursorX, cursorY, sprite.width, sprite.height),
                trimOffsetX = sprite.trimOffsetX,
                trimOffsetY = sprite.trimOffsetY,
                sourceWidth = sprite.sourceWidth,
                sourceHeight = sprite.sourceHeight,
            ),
        )
        cursorX += sprite.width + padding
        shelfHeight = max(shelfHeight, sprite.height)
    }
    return AtlasPackResult(
        atlasWidth = atlasWidth,
        atlasHeight = cursorY + shelfHeight,
        entries = entries,
        unpacked = unpacked,
    )
}
