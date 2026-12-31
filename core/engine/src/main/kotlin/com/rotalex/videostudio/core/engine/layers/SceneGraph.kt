package com.rotalex.videostudio.core.engine.layers

/** Layer with its tree position. */
data class LayerNode(
    val layer: Layer,
    val parentId: LayerId?,
    val depth: Int,
    val indexInParent: Int,
)

/** Result of comparing two scenes by layer identity. */
data class SceneDiff(
    val added: Set<LayerId>,
    val removed: Set<LayerId>,
    val changed: Set<LayerId>,
    val unchanged: Set<LayerId>,
) {
    /** True when nothing changed. */
    fun isEmpty(): Boolean = added.isEmpty() && removed.isEmpty() && changed.isEmpty()
}

/**
 * Scene tree operations. Every edit returns a new [Scene]; the input is
 * never mutated. Layer order is bottom-to-top everywhere.
 */
object SceneGraph {
    /** All layers depth-first (parent before children), with positions. */
    fun flatten(scene: Scene): List<LayerNode> {
        val result = mutableListOf<LayerNode>()

        fun walk(
            layers: List<Layer>,
            parentId: LayerId?,
            depth: Int,
        ) {
            layers.forEachIndexed { index, layer ->
                result.add(LayerNode(layer, parentId, depth, index))
                walk(layer.children, layer.id, depth + 1)
            }
        }
        walk(scene.layers, null, 0)
        return result
    }

    /** Total layer count including nested. */
    fun count(scene: Scene): Int = flatten(scene).size

    /** Maximum nesting depth (top-level = 0, empty scene = -1). */
    fun maxDepth(scene: Scene): Int = flatten(scene).maxOfOrNull { it.depth } ?: -1

    /** Finds a layer by id, or null. */
    fun find(
        scene: Scene,
        id: LayerId,
    ): Layer? = flatten(scene).firstOrNull { it.layer.id == id }?.layer

    /** True when [id] exists. */
    fun contains(
        scene: Scene,
        id: LayerId,
    ): Boolean = find(scene, id) != null

    /** Parent id of [id], null for top-level or missing. */
    fun parentOf(
        scene: Scene,
        id: LayerId,
    ): LayerId? = flatten(scene).firstOrNull { it.layer.id == id }?.parentId

    /** Id path from a top-level ancestor down to [id] (inclusive). */
    fun pathTo(
        scene: Scene,
        id: LayerId,
    ): List<LayerId> {
        val nodes = flatten(scene).associateBy { it.layer.id }
        if (id !in nodes) return emptyList()
        val path = mutableListOf<LayerId>()
        var current: LayerId? = id
        while (current != null) {
            path.add(current)
            current = nodes[current]?.parentId
        }
        return path.reversed()
    }

    /** Ancestor layers of [id], topmost first. */
    fun ancestors(
        scene: Scene,
        id: LayerId,
    ): List<Layer> = pathTo(scene, id).dropLast(1).mapNotNull { find(scene, it) }

    /** Descendant ids of [id] (excluding itself). */
    fun descendants(
        scene: Scene,
        id: LayerId,
    ): Set<LayerId> {
        val layer = find(scene, id) ?: return emptySet()
        val result = mutableSetOf<LayerId>()

        fun walk(children: List<Layer>) {
            for (child in children) {
                result.add(child.id)
                walk(child.children)
            }
        }
        walk(layer.children)
        return result
    }

    /** Layers of one kind. */
    fun findByKind(
        scene: Scene,
        kind: LayerKind,
    ): List<Layer> = flatten(scene).map { it.layer }.filter { it.kind == kind }

    /** Layers carrying [tag]. */
    fun findByTag(
        scene: Scene,
        tag: String,
    ): List<Layer> = flatten(scene).map { it.layer }.filter { tag in it.tags }

    /** Leaf layers (no children). */
    fun leaves(scene: Scene): List<Layer> = flatten(scene).map { it.layer }.filter { it.children.isEmpty() }

    /** Adds [layer] under [parentId] (null = top level) at [index] (default end/top). */
    fun addLayer(
        scene: Scene,
        parentId: LayerId?,
        layer: Layer,
        index: Int? = null,
    ): Scene {
        require(!contains(scene, layer.id)) { "duplicate layer id: ${layer.id}" }
        if (parentId == null) {
            val layers = scene.layers.toMutableList()
            layers.add(index?.coerceIn(0, layers.size) ?: layers.size, layer)
            return scene.copy(layers = layers)
        }
        val parent =
            find(scene, parentId)
                ?: throw IllegalArgumentException("parent not found: $parentId")
        require(parent.isContainer()) { "layer $parentId (${parent.kind}) cannot have children" }
        return updateLayer(scene, parentId) { p ->
            val children = p.children.toMutableList()
            children.add(index?.coerceIn(0, children.size) ?: children.size, layer)
            p.copy(children = children)
        }
    }

    /** Removes a layer and its subtree. Missing id returns the scene unchanged. */
    fun removeLayer(
        scene: Scene,
        id: LayerId,
    ): Scene {
        fun removeFrom(layers: List<Layer>): List<Layer> = layers.filter { it.id != id }.map { it.copy(children = removeFrom(it.children)) }
        return scene.copy(layers = removeFrom(scene.layers))
    }

    /** Applies [transform] to the layer with [id]. */
    fun updateLayer(
        scene: Scene,
        id: LayerId,
        transform: (Layer) -> Layer,
    ): Scene {
        fun walk(layers: List<Layer>): List<Layer> =
            layers.map { layer ->
                if (layer.id == id) {
                    transform(layer)
                } else {
                    layer.copy(children = walk(layer.children))
                }
            }
        return scene.copy(layers = walk(scene.layers))
    }

    /** Applies [transform] to every layer. */
    fun mapLayers(
        scene: Scene,
        transform: (Layer) -> Layer,
    ): Scene {
        fun walk(layers: List<Layer>): List<Layer> =
            layers.map { layer ->
                transform(layer.copy(children = walk(layer.children)))
            }
        return scene.copy(layers = walk(scene.layers))
    }

    /**
     * Moves [id] under [newParentId] (null = top) at [index]. Rejects cycles
     * (moving a layer into its own subtree) and non-container parents.
     */
    fun moveLayer(
        scene: Scene,
        id: LayerId,
        newParentId: LayerId?,
        index: Int? = null,
    ): Scene {
        val layer = find(scene, id) ?: throw IllegalArgumentException("layer not found: $id")
        if (newParentId != null) {
            require(newParentId != id) { "cannot move a layer into itself" }
            require(newParentId !in descendants(scene, id)) {
                "cannot move $id into its own descendant $newParentId (cycle)"
            }
            val parent =
                find(scene, newParentId)
                    ?: throw IllegalArgumentException("parent not found: $newParentId")
            require(parent.isContainer()) { "layer $newParentId cannot have children" }
        }
        val without = removeLayer(scene, id)
        return addLayer(without, newParentId, layer, index)
    }

    /** Moves a layer one step toward the top within its parent; no-op at the top. */
    fun bringForward(
        scene: Scene,
        id: LayerId,
    ): Scene = reorder(scene, id, +1)

    /** Moves a layer one step toward the bottom; no-op at the bottom. */
    fun sendBackward(
        scene: Scene,
        id: LayerId,
    ): Scene = reorder(scene, id, -1)

    private fun reorder(
        scene: Scene,
        id: LayerId,
        delta: Int,
    ): Scene {
        val node = flatten(scene).firstOrNull { it.layer.id == id } ?: return scene
        val siblings =
            if (node.parentId == null) {
                scene.layers
            } else {
                find(scene, node.parentId)?.children ?: return scene
            }
        val target = node.indexInParent + delta
        if (target !in siblings.indices) return scene
        val reordered = siblings.toMutableList()
        val moved = reordered.removeAt(node.indexInParent)
        reordered.add(target, moved)
        return if (node.parentId == null) {
            scene.copy(layers = reordered)
        } else {
            updateLayer(scene, node.parentId) { it.copy(children = reordered) }
        }
    }

    /**
     * Duplicates a subtree with fresh ids ([idSuffix] appended, uniquified)
     * inserted right above the original.
     */
    fun duplicateLayer(
        scene: Scene,
        id: LayerId,
        idSuffix: String = "-copy",
    ): Scene {
        val original = find(scene, id) ?: throw IllegalArgumentException("layer not found: $id")
        val existing = flatten(scene).map { it.layer.id.value }.toMutableSet()

        fun freshId(base: String): LayerId {
            var candidate = base + idSuffix
            var counter = 2
            while (candidate in existing) {
                candidate = base + idSuffix + counter
                counter++
            }
            existing.add(candidate)
            return LayerId(candidate)
        }

        fun clone(layer: Layer): Layer =
            layer.copy(
                id = freshId(layer.id.value),
                name = layer.name + " copy",
                children = layer.children.map { clone(it) },
            )
        val parentId = parentOf(scene, id)
        val node = flatten(scene).first { it.layer.id == id }
        return addLayer(scene, parentId, clone(original), node.indexInParent + 1)
    }

    /** Sets visibility of a layer. */
    fun setVisible(
        scene: Scene,
        id: LayerId,
        visible: Boolean,
    ): Scene = updateLayer(scene, id) { it.copy(visible = visible) }

    /** Sets opacity of a layer. */
    fun setOpacity(
        scene: Scene,
        id: LayerId,
        opacity: Double,
    ): Scene = updateLayer(scene, id) { it.copy(opacity = opacity.coerceIn(0.0, 1.0)) }

    /** Renames a layer. */
    fun rename(
        scene: Scene,
        id: LayerId,
        name: String,
    ): Scene = updateLayer(scene, id) { it.copy(name = name) }

    /**
     * Diff by identity + structural hash: added/removed/changed/unchanged.
     * A changed descendant also marks its ancestors changed (subtree hash).
     */
    fun diff(
        old: Scene,
        new: Scene,
    ): SceneDiff {
        val oldHashes = Invalidation.subtreeHashes(old)
        val newHashes = Invalidation.subtreeHashes(new)
        val added = newHashes.keys - oldHashes.keys
        val removed = oldHashes.keys - newHashes.keys
        val common = oldHashes.keys intersect newHashes.keys
        val changed = common.filter { oldHashes[it] != newHashes[it] }.toSet()
        return SceneDiff(added, removed, changed, common - changed)
    }
}
