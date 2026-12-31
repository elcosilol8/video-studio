package com.rotalex.videostudio.core.engine.layers

import com.rotalex.videostudio.core.engine.raster.DirtyRegions
import com.rotalex.videostudio.core.engine.raster.Rect

/**
 * Hash-based invalidation (number 56): every layer/subtree/scene has a
 * stable hash; a frame re-renders only layers whose hash changed, and the
 * dirty region is the union of their bounds. This is what makes preset
 * tweaks and scrubbing cheap instead of full re-renders.
 */
object StableHash {
    private const val OFFSET: Long = -3750763034362895579L
    private const val PRIME: Long = 1099511628211L

    /** FNV-1a 64-bit of a string. */
    fun ofString(text: String): Long {
        var hash = OFFSET
        for (ch in text) {
            hash = hash xor ch.code.toLong()
            hash *= PRIME
        }
        return hash
    }

    /** Combines hashes in order (order matters). */
    fun combine(vararg hashes: Long): Long {
        var hash = OFFSET
        for (h in hashes) {
            var value = h
            repeat(8) {
                hash = hash xor (value and 0xFF)
                hash *= PRIME
                value = value ushr 8
            }
        }
        return hash
    }

    /** Hash of a double by its exact bits. */
    fun ofDouble(value: Double): Long = combine(value.toRawBits())

    /** Hash of an int. */
    fun ofInt(value: Int): Long = combine(value.toLong())
}

/** Hashing, dirty computation and the layer render cache. */
object Invalidation {
    /**
     * Hash of one layer's own fields (not children): kind, transform,
     * opacity, blend, timing, props, effects, masks, matte, visibility.
     * Name/tags/locked are excluded: they do not affect pixels.
     */
    fun layerHash(layer: Layer): Long {
        val sb = StringBuilder()
        sb.append(layer.kind.name).append('|')
        sb.append(layer.transform).append('|')
        sb.append(layer.opacity).append('|')
        sb.append(layer.blendMode.name).append('|')
        sb.append(layer.visible).append('|')
        sb.append(layer.timing).append('|')
        for ((key, value) in layer.props.toSortedMap()) {
            sb
                .append(key)
                .append('=')
                .append(valueToString(value))
                .append(';')
        }
        sb.append('|')
        for (effect in layer.effects) {
            sb.append(effect.kind.name).append(effect.enabled)
            for ((k, v) in effect.params.toSortedMap()) {
                sb
                    .append(k)
                    .append('=')
                    .append(v)
                    .append(',')
            }
            sb.append(';')
        }
        sb.append('|').append(layer.masks.size)
        for (mask in layer.masks) {
            sb
                .append(mask.mode)
                .append(mask.feather)
                .append(mask.inverted)
                .append(mask.opacity)
                .append(mask.path.commands.size)
        }
        sb.append('|').append(layer.matte?.toString() ?: "-")
        return StableHash.ofString(sb.toString())
    }

    private fun valueToString(value: LayerValue): String =
        when (value) {
            is LayerValue.Num -> "n:${value.value}"
            is LayerValue.Str -> "s:${value.value}"
            is LayerValue.Bool -> "b:${value.value}"
            is LayerValue.Col -> "c:${value.value.argb}"
            is LayerValue.Vec -> "v:${value.value.x},${value.value.y}"
            is LayerValue.RectVal -> "r:${value.value}"
            is LayerValue.NumList -> "nl:${value.value.joinToString(",")}"
            is LayerValue.ColList -> "cl:${value.value.joinToString(",") { it.argb.toString() }}"
            is LayerValue.StrList -> "sl:${value.value.joinToString(",")}"
        }

    /** Hash of a layer including its whole subtree (children in order). */
    fun subtreeHash(layer: Layer): Long {
        var hash = layerHash(layer)
        for (child in layer.children) {
            hash = StableHash.combine(hash, subtreeHash(child))
        }
        return hash
    }

    /** Subtree hash per layer id for a scene. */
    fun subtreeHashes(scene: Scene): Map<LayerId, Long> {
        val result = mutableMapOf<LayerId, Long>()

        fun walk(layer: Layer): Long {
            var hash = layerHash(layer)
            for (child in layer.children) hash = StableHash.combine(hash, walk(child))
            result[layer.id] = hash
            return hash
        }
        scene.layers.forEach { walk(it) }
        return result
    }

    /** Whole-scene hash including canvas and background. */
    fun sceneHash(scene: Scene): Long {
        var hash =
            StableHash.combine(
                StableHash.ofInt(scene.width),
                StableHash.ofInt(scene.height),
                StableHash.ofInt(scene.background.argb),
                StableHash.ofInt(scene.fps),
            )
        for (layer in scene.layers) hash = StableHash.combine(hash, subtreeHash(layer))
        return hash
    }

    /** Cache key for one layer render at one frame/size. */
    data class LayerCacheKey(
        val layerId: LayerId,
        val subtreeHash: Long,
        val frame: Int,
        val canvasWidth: Int,
        val canvasHeight: Int,
    )

    /** Builds the cache key for [layer] in [scene] at [frame]. */
    fun cacheKey(
        scene: Scene,
        layer: Layer,
        frame: Int,
    ): LayerCacheKey =
        LayerCacheKey(
            layer.id,
            subtreeHash(layer),
            frame,
            scene.width,
            scene.height,
        )
}

/** What must re-render between two scene versions. */
data class InvalidationResult(
    val changedLayerIds: Set<LayerId>,
    val addedLayerIds: Set<LayerId>,
    val removedLayerIds: Set<LayerId>,
    val dirtyRects: List<Rect>,
    val fullRedraw: Boolean,
) {
    /** True when nothing needs re-rendering. */
    fun isClean(): Boolean =
        !fullRedraw &&
            changedLayerIds.isEmpty() &&
            addedLayerIds.isEmpty() &&
            removedLayerIds.isEmpty()

    /** Dirty area fraction of the canvas. */
    fun dirtyFraction(
        canvasWidth: Int,
        canvasHeight: Int,
    ): Double = if (fullRedraw) 1.0 else DirtyRegions.dirtyFraction(dirtyRects, canvasWidth, canvasHeight)
}

/** Computes invalidation between scene versions. */
object InvalidationEngine {
    /**
     * Compares [old] and [new] at [frame]. Bounds come from
     * [SceneComposer.layerBounds]; canvas/background changes, adjustment or
     * matte involvement force a full redraw (backdrop dependence).
     */
    fun compute(
        old: Scene,
        new: Scene,
        frame: Int,
    ): InvalidationResult {
        if (old.width != new.width ||
            old.height != new.height ||
            old.background != new.background
        ) {
            return InvalidationResult(emptySet(), emptySet(), emptySet(), emptyList(), true)
        }
        val diff = SceneGraph.diff(old, new)
        if (diff.isEmpty()) {
            return InvalidationResult(emptySet(), emptySet(), emptySet(), emptyList(), false)
        }
        val affected = diff.changed + diff.added + diff.removed
        val backdropSensitive =
            affected.any { id ->
                val layer = SceneGraph.find(new, id) ?: SceneGraph.find(old, id)
                layer != null && (layer.kind == LayerKind.Adjustment || layer.matte != null)
            }
        if (backdropSensitive) {
            return InvalidationResult(diff.changed, diff.added, diff.removed, emptyList(), true)
        }
        val rects = mutableListOf<Rect>()
        for (id in affected) {
            SceneComposer.layerBounds(old, id, frame)?.let { rects.add(it) }
            SceneComposer.layerBounds(new, id, frame)?.let { rects.add(it) }
        }
        // Only report leaf-most changes: ancestors change by hash propagation
        // but their bounds already cover descendants; keep all for safety in
        // ids, merge rects for area.
        return InvalidationResult(
            changedLayerIds = diff.changed,
            addedLayerIds = diff.added,
            removedLayerIds = diff.removed,
            dirtyRects = DirtyRegions.mergeRects(rects),
            fullRedraw = false,
        )
    }
}

/**
 * Manual dirty tracker for interactive editing: mark layers/rects dirty,
 * propagate to ancestors, consume as one merged region.
 */
class DirtyTracker {
    private val dirtyIds = mutableSetOf<LayerId>()
    private val dirtyRects = mutableListOf<Rect>()
    private var fullRedraw = false

    /** Marks a layer dirty (optionally with its rect). */
    fun markDirty(
        id: LayerId,
        rect: Rect? = null,
    ) {
        dirtyIds.add(id)
        if (rect != null && !rect.isEmpty()) dirtyRects.add(rect)
    }

    /** Marks a raw rect dirty. */
    fun markRect(rect: Rect) {
        if (!rect.isEmpty()) dirtyRects.add(rect)
    }

    /** Marks everything dirty. */
    fun markFullRedraw() {
        fullRedraw = true
    }

    /** Adds ancestors of every dirty layer (their composites change too). */
    fun propagateToAncestors(scene: Scene) {
        val additions = mutableSetOf<LayerId>()
        for (id in dirtyIds) {
            additions.addAll(SceneGraph.pathTo(scene, id).dropLast(1))
        }
        dirtyIds.addAll(additions)
    }

    /** True when anything is dirty. */
    fun isDirty(): Boolean = fullRedraw || dirtyIds.isNotEmpty() || dirtyRects.isNotEmpty()

    /** Dirty layer ids snapshot. */
    fun dirtyLayerIds(): Set<LayerId> = dirtyIds.toSet()

    /** Consumes and clears, returning merged rects (null = full redraw). */
    fun consume(): List<Rect>? {
        val result = if (fullRedraw) null else DirtyRegions.mergeRects(dirtyRects)
        dirtyIds.clear()
        dirtyRects.clear()
        fullRedraw = false
        return result
    }
}

/** Bounded LRU cache with hit/miss statistics, for layer renders. */
class LayerRenderCache<V>(
    private val capacity: Int = 32,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val entries = LinkedHashMap<Invalidation.LayerCacheKey, V>()

    /** Cache hits. */
    var hits: Int = 0
        private set

    /** Cache misses. */
    var misses: Int = 0
        private set

    /** Evictions due to capacity. */
    var evictions: Int = 0
        private set

    /** Gets or computes and stores a value. */
    fun getOrPut(
        key: Invalidation.LayerCacheKey,
        compute: () -> V,
    ): V {
        val existing = entries.remove(key)
        if (existing != null) {
            hits++
            entries[key] = existing
            return existing
        }
        misses++
        val value = compute()
        entries[key] = value
        while (entries.size > capacity) {
            entries.remove(entries.keys.first())
            evictions++
        }
        return value
    }

    /** Drops entries for one layer (all frames). */
    fun invalidateLayer(id: LayerId) {
        val keys = entries.keys.filter { it.layerId == id }
        keys.forEach { entries.remove(it) }
    }

    /** Drops everything. */
    fun clear() {
        entries.clear()
    }

    /** Current entry count. */
    fun size(): Int = entries.size

    /** Hit rate 0..1. */
    fun hitRate(): Double {
        val total = hits + misses
        return if (total == 0) 0.0 else hits.toDouble() / total
    }
}
