package com.rotalex.videostudio.core.engine.layers

/** One undoable step: the scene after the edit plus its label. */
data class HistoryEntry(
    val scene: Scene,
    val label: String,
)

/**
 * Undo/redo history over immutable scenes, with transaction grouping
 * (a drag produces one entry, not fifty) and a bounded stack.
 */
class SceneHistory(
    initial: Scene,
    private val capacity: Int = 100,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val undoStack = ArrayDeque<HistoryEntry>()
    private val redoStack = ArrayDeque<HistoryEntry>()
    private var transactionBase: Scene? = null
    private var transactionLabel: String = ""

    /** Current scene. */
    var current: Scene = initial
        private set

    /** True when undo is possible. */
    fun canUndo(): Boolean = undoStack.isNotEmpty()

    /** True when redo is possible. */
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    /** Label of the step undo would revert, or null. */
    fun undoLabel(): String? = undoStack.lastOrNull()?.label

    /** Label of the step redo would reapply, or null. */
    fun redoLabel(): String? = redoStack.lastOrNull()?.label

    /** Number of undoable steps. */
    fun undoDepth(): Int = undoStack.size

    /**
     * Applies an edit: pushes the previous scene for undo and clears redo.
     * Inside a transaction, edits accumulate without pushing.
     */
    fun execute(
        newScene: Scene,
        label: String,
    ) {
        if (newScene == current) return
        if (transactionBase != null) {
            current = newScene
            return
        }
        undoStack.addLast(HistoryEntry(current, label))
        while (undoStack.size > capacity) undoStack.removeFirst()
        redoStack.clear()
        current = newScene
    }

    /** Begins grouping edits into one undo step. */
    fun beginTransaction(label: String) {
        check(transactionBase == null) { "transaction already open" }
        transactionBase = current
        transactionLabel = label
    }

    /** Commits the transaction as a single undo step (no-op when unchanged). */
    fun commitTransaction() {
        val base = transactionBase ?: return
        transactionBase = null
        if (current != base) {
            undoStack.addLast(HistoryEntry(base, transactionLabel))
            while (undoStack.size > capacity) undoStack.removeFirst()
            redoStack.clear()
        }
    }

    /** Rolls back to the scene at transaction start. */
    fun rollbackTransaction() {
        val base = transactionBase ?: return
        transactionBase = null
        current = base
    }

    /** True while a transaction is open. */
    fun inTransaction(): Boolean = transactionBase != null

    /** Undoes one step; returns the scene, or null when nothing to undo. */
    fun undo(): Scene? {
        val entry = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(HistoryEntry(current, entry.label))
        current = entry.scene
        return current
    }

    /** Redoes one step; returns the scene, or null. */
    fun redo(): Scene? {
        val entry = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(HistoryEntry(current, entry.label))
        current = entry.scene
        return current
    }

    /** Clears history, keeping the current scene. */
    fun clear() {
        undoStack.clear()
        redoStack.clear()
        transactionBase = null
    }
}

/** Selection of layer ids with range/kind helpers. */
data class Selection(
    val ids: Set<LayerId> = emptySet(),
) {
    /** True when nothing is selected. */
    fun isEmpty(): Boolean = ids.isEmpty()

    /** Number selected. */
    fun size(): Int = ids.size

    /** True when [id] is selected. */
    fun contains(id: LayerId): Boolean = id in ids

    /** Selects only [id]. */
    fun select(id: LayerId): Selection = Selection(setOf(id))

    /** Toggles [id]. */
    fun toggle(id: LayerId): Selection = Selection(if (id in ids) ids - id else ids + id)

    /** Adds [id]. */
    fun add(id: LayerId): Selection = Selection(ids + id)

    /** Removes [id]. */
    fun remove(id: LayerId): Selection = Selection(ids - id)

    /** Clears the selection. */
    fun clear(): Selection = Selection()

    /** Selects every layer in [scene]. */
    fun selectAll(scene: Scene): Selection = Selection(SceneGraph.flatten(scene).map { it.layer.id }.toSet())

    /** Selects layers of one kind. */
    fun selectByKind(
        scene: Scene,
        kind: LayerKind,
    ): Selection = Selection(SceneGraph.findByKind(scene, kind).map { it.id }.toSet())

    /** Selects layers with a tag. */
    fun selectByTag(
        scene: Scene,
        tag: String,
    ): Selection = Selection(SceneGraph.findByTag(scene, tag).map { it.id }.toSet())

    /** Inverts the selection within [scene]. */
    fun invert(scene: Scene): Selection {
        val all = SceneGraph.flatten(scene).map { it.layer.id }.toSet()
        return Selection(all - ids)
    }

    /** Selects the flatten-order range between [from] and [to] inclusive. */
    fun selectRange(
        scene: Scene,
        from: LayerId,
        to: LayerId,
    ): Selection {
        val order = SceneGraph.flatten(scene).map { it.layer.id }
        val start = order.indexOf(from)
        val end = order.indexOf(to)
        if (start < 0 || end < 0) return this
        val range = if (start <= end) start..end else end..start
        return Selection(order.slice(range).toSet())
    }

    /** Drops ids that no longer exist in [scene]. */
    fun pruned(scene: Scene): Selection {
        val existing = SceneGraph.flatten(scene).map { it.layer.id }.toSet()
        return Selection(ids intersect existing)
    }

    /** Selected layers in scene order. */
    fun layers(scene: Scene): List<Layer> = SceneGraph.flatten(scene).map { it.layer }.filter { it.id in ids }
}

/** Ready-made edit commands producing (scene, label) for [SceneHistory]. */
object SceneCommands {
    /** Add layer command. */
    fun addLayer(
        scene: Scene,
        parentId: LayerId?,
        layer: Layer,
    ): Pair<Scene, String> = SceneGraph.addLayer(scene, parentId, layer) to "Add ${layer.name}"

    /** Remove layer command. */
    fun removeLayer(
        scene: Scene,
        id: LayerId,
    ): Pair<Scene, String> {
        val name = SceneGraph.find(scene, id)?.name ?: id.value
        return SceneGraph.removeLayer(scene, id) to "Remove $name"
    }

    /** Move/reparent command. */
    fun moveLayer(
        scene: Scene,
        id: LayerId,
        newParentId: LayerId?,
        index: Int? = null,
    ): Pair<Scene, String> = SceneGraph.moveLayer(scene, id, newParentId, index) to "Move layer"

    /** Duplicate command. */
    fun duplicateLayer(
        scene: Scene,
        id: LayerId,
    ): Pair<Scene, String> = SceneGraph.duplicateLayer(scene, id) to "Duplicate layer"

    /** Set opacity command. */
    fun setOpacity(
        scene: Scene,
        id: LayerId,
        opacity: Double,
    ): Pair<Scene, String> = SceneGraph.setOpacity(scene, id, opacity) to "Set opacity"

    /** Toggle visibility command. */
    fun toggleVisible(
        scene: Scene,
        id: LayerId,
    ): Pair<Scene, String> {
        val layer = SceneGraph.find(scene, id)
        val next = !(layer?.visible ?: true)
        return SceneGraph.setVisible(scene, id, next) to if (next) "Show layer" else "Hide layer"
    }

    /** Executes a command pair on [history]. */
    fun execute(
        history: SceneHistory,
        command: Pair<Scene, String>,
    ) {
        history.execute(command.first, command.second)
    }
}
