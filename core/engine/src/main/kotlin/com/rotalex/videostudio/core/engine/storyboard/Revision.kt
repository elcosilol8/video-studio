package com.rotalex.videostudio.core.engine.storyboard

/**
 * Script revision diffing: compares two drafts scene by scene and element
 * by element, so a storyboard/shot list built from draft A can be audited
 * against draft B (which scenes changed, which dialogue lines moved,
 * how the estimated duration drifted).
 *
 * Scene matching: by explicit number when both drafts carry one, else by
 * heading + position similarity. Element diff inside a matched scene is
 * an LCS alignment over normalized element signatures.
 */

/** Change kind for a scene or element. */
enum class ChangeKind {
    ADDED,
    REMOVED,
    MODIFIED,
    MOVED,
    UNCHANGED,
}

/** Diff of one matched (or added/removed) scene pair. */
data class SceneDiff(
    val oldNumber: Int?,
    val newNumber: Int?,
    val kind: ChangeKind,
    val headingChanged: Boolean,
    val addedElements: List<ScriptElement>,
    val removedElements: List<ScriptElement>,
    val oldDialogueWords: Int,
    val newDialogueWords: Int,
) {
    val dialogueWordDelta: Int get() = newDialogueWords - oldDialogueWords
    val isUnchanged: Boolean
        get() =
            kind == ChangeKind.UNCHANGED &&
                !headingChanged &&
                addedElements.isEmpty() &&
                removedElements.isEmpty()
}

/** Whole-draft diff summary. */
data class ScriptDiff(
    val scenes: List<SceneDiff>,
    val oldSceneCount: Int,
    val newSceneCount: Int,
    val oldEstimatedSeconds: Double,
    val newEstimatedSeconds: Double,
) {
    val addedScenes: List<SceneDiff>
        get() = scenes.filter { it.kind == ChangeKind.ADDED }
    val removedScenes: List<SceneDiff>
        get() = scenes.filter { it.kind == ChangeKind.REMOVED }
    val modifiedScenes: List<SceneDiff>
        get() = scenes.filter { it.kind == ChangeKind.MODIFIED }
    val unchangedScenes: List<SceneDiff>
        get() = scenes.filter { it.isUnchanged }
    val durationDeltaSeconds: Double
        get() =
            StoryboardMath.seconds3(
                newEstimatedSeconds - oldEstimatedSeconds,
            )

    /** True when nothing changed at scene/element level. */
    val isIdentical: Boolean
        get() =
            scenes.all { it.isUnchanged } &&
                oldSceneCount == newSceneCount
}

object ScriptRevision {
    /**
     * Diffs [old] against [new]. Matching prefers explicit scene numbers,
     * then identical headings, then same ordinal position.
     */
    fun diff(
        old: Script,
        new: Script,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): ScriptDiff {
        val matches = matchScenes(old, new)
        val diffs = mutableListOf<SceneDiff>()
        val matchedOld = matches.mapNotNull { it.first?.number }.toSet()
        val matchedNew = matches.mapNotNull { it.second?.number }.toSet()

        for ((oldScene, newScene) in matches) {
            if (oldScene != null && newScene != null) {
                diffs.add(diffScene(oldScene, newScene))
            }
        }
        for (scene in old.scenes) {
            if (scene.number !in matchedOld) {
                diffs.add(
                    SceneDiff(
                        oldNumber = scene.number,
                        newNumber = null,
                        kind = ChangeKind.REMOVED,
                        headingChanged = false,
                        addedElements = emptyList(),
                        removedElements = scene.elements,
                        oldDialogueWords = scene.dialogueWordCount,
                        newDialogueWords = 0,
                    ),
                )
            }
        }
        for (scene in new.scenes) {
            if (scene.number !in matchedNew) {
                diffs.add(
                    SceneDiff(
                        oldNumber = null,
                        newNumber = scene.number,
                        kind = ChangeKind.ADDED,
                        headingChanged = false,
                        addedElements = scene.elements,
                        removedElements = emptyList(),
                        oldDialogueWords = 0,
                        newDialogueWords = scene.dialogueWordCount,
                    ),
                )
            }
        }
        val ordered =
            diffs.sortedWith(
                compareBy(
                    { it.newNumber ?: Int.MAX_VALUE },
                    { it.oldNumber ?: Int.MAX_VALUE },
                ),
            )
        return ScriptDiff(
            scenes = ordered,
            oldSceneCount = old.sceneCount,
            newSceneCount = new.sceneCount,
            oldEstimatedSeconds =
                NarrationTiming
                    .timeScript(old, profile)
                    .totalSeconds,
            newEstimatedSeconds =
                NarrationTiming
                    .timeScript(new, profile)
                    .totalSeconds,
        )
    }

    /**
     * Scene matching as (old, new) pairs. Greedy in three passes:
     * explicit numbers, identical heading+location, same position.
     */
    fun matchScenes(
        old: Script,
        new: Script,
    ): List<Pair<Scene?, Scene?>> {
        val pairs = mutableListOf<Pair<Scene, Scene>>()
        val usedOld = mutableSetOf<Int>()
        val usedNew = mutableSetOf<Int>()

        // Pass 1: explicit numbers.
        for (oldScene in old.scenes) {
            val explicit = oldScene.explicitNumber ?: continue
            val candidate =
                new.scenes.firstOrNull {
                    it.explicitNumber == explicit && it.number !in usedNew
                } ?: continue
            pairs.add(oldScene to candidate)
            usedOld.add(oldScene.number)
            usedNew.add(candidate.number)
        }
        // Pass 2: identical rendered heading, nearest position wins.
        for (oldScene in old.scenes) {
            if (oldScene.number in usedOld) continue
            val candidates =
                new.scenes.filter {
                    it.number !in usedNew &&
                        it.heading.render() == oldScene.heading.render()
                }
            val candidate =
                candidates.minByOrNull {
                    kotlin.math.abs(it.number - oldScene.number)
                } ?: continue
            pairs.add(oldScene to candidate)
            usedOld.add(oldScene.number)
            usedNew.add(candidate.number)
        }
        // Pass 3: same ordinal position with same location.
        for (oldScene in old.scenes) {
            if (oldScene.number in usedOld) continue
            val candidate =
                new.scenes.firstOrNull {
                    it.number == oldScene.number &&
                        it.number !in usedNew &&
                        it.heading.locationKey == oldScene.heading.locationKey
                } ?: continue
            pairs.add(oldScene to candidate)
            usedOld.add(oldScene.number)
            usedNew.add(candidate.number)
        }
        return pairs.map { it.first as Scene? to it.second as Scene? }
    }

    /** Element-level diff of a matched scene pair via LCS alignment. */
    fun diffScene(
        old: Scene,
        new: Scene,
    ): SceneDiff {
        val oldSigs = old.elements.map { signature(it) }
        val newSigs = new.elements.map { signature(it) }
        val lcs = lcsTable(oldSigs, newSigs)

        val removed = mutableListOf<ScriptElement>()
        val added = mutableListOf<ScriptElement>()
        var i = oldSigs.size
        var j = newSigs.size
        while (i > 0 && j > 0) {
            when {
                oldSigs[i - 1] == newSigs[j - 1] -> {
                    i--
                    j--
                }
                lcs[i - 1][j] >= lcs[i][j - 1] -> {
                    removed.add(old.elements[i - 1])
                    i--
                }
                else -> {
                    added.add(new.elements[j - 1])
                    j--
                }
            }
        }
        while (i > 0) {
            removed.add(old.elements[i - 1])
            i--
        }
        while (j > 0) {
            added.add(new.elements[j - 1])
            j--
        }
        val headingChanged = old.heading.render() != new.heading.render()
        val moved = old.number != new.number
        val kind =
            when {
                added.isEmpty() &&
                    removed.isEmpty() &&
                    !headingChanged &&
                    !moved -> ChangeKind.UNCHANGED
                added.isEmpty() && removed.isEmpty() && !headingChanged ->
                    ChangeKind.MOVED
                else -> ChangeKind.MODIFIED
            }
        return SceneDiff(
            oldNumber = old.number,
            newNumber = new.number,
            kind = kind,
            headingChanged = headingChanged,
            addedElements = added.reversed(),
            removedElements = removed.reversed(),
            oldDialogueWords = old.dialogueWordCount,
            newDialogueWords = new.dialogueWordCount,
        )
    }

    /** Normalized element signature for alignment. */
    fun signature(element: ScriptElement): String {
        val text =
            element.text
                .lowercase()
                .replace(Regex("\\s+"), " ")
                .trim()
        return element.kind.name + "|" + (element.character ?: "") + "|" + text
    }

    /** LCS length table for two signature lists. */
    fun lcsTable(
        a: List<String>,
        b: List<String>,
    ): Array<IntArray> {
        val table = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in 1..a.size) {
            for (j in 1..b.size) {
                table[i][j] =
                    if (a[i - 1] == b[j - 1]) {
                        table[i - 1][j - 1] + 1
                    } else {
                        maxOf(table[i - 1][j], table[i][j - 1])
                    }
            }
        }
        return table
    }

    /** Similarity 0..1 between two scenes (element signature overlap). */
    fun sceneSimilarity(
        a: Scene,
        b: Scene,
    ): Double {
        val aSigs = a.elements.map { signature(it) }
        val bSigs = b.elements.map { signature(it) }
        if (aSigs.isEmpty() && bSigs.isEmpty()) return 1.0
        if (aSigs.isEmpty() || bSigs.isEmpty()) return 0.0
        val lcs = lcsTable(aSigs, bSigs)[aSigs.size][bSigs.size]
        return StoryboardMath.roundTo(
            2.0 * lcs / (aSigs.size + bSigs.size),
            4,
        )
    }

    /** Human-readable diff report in Markdown (Spanish). */
    fun diffMarkdown(diff: ScriptDiff): String {
        val sb = StringBuilder()
        sb.append(Markdown.heading(1, "Diferencias entre versiones"))
        sb
            .append("- Escenas: ")
            .append(diff.oldSceneCount)
            .append(" → ")
            .append(diff.newSceneCount)
            .append('\n')
        sb
            .append("- Duración estimada: ")
            .append(StoryboardMath.formatTimecode(diff.oldEstimatedSeconds))
            .append(" → ")
            .append(StoryboardMath.formatTimecode(diff.newEstimatedSeconds))
            .append(" (")
            .append(
                if (diff.durationDeltaSeconds >= 0) "+" else "",
            ).append(JsonWriter.formatNumber(diff.durationDeltaSeconds))
            .append(" s)\n")
        sb
            .append("- Añadidas: ")
            .append(diff.addedScenes.size)
            .append(" · Eliminadas: ")
            .append(diff.removedScenes.size)
            .append(" · Modificadas: ")
            .append(diff.modifiedScenes.size)
            .append(" · Sin cambios: ")
            .append(diff.unchangedScenes.size)
            .append("\n\n")
        sb.append(
            Markdown.table(
                listOf("Antes", "Ahora", "Cambio", "Δ palabras diálogo"),
                diff.scenes.map { scene ->
                    listOf(
                        scene.oldNumber?.toString() ?: "—",
                        scene.newNumber?.toString() ?: "—",
                        scene.kind.name.lowercase(),
                        scene.dialogueWordDelta.toString(),
                    )
                },
            ),
        )
        return sb.toString()
    }

    /**
     * Applies a scene reorder: returns the script with scenes in the
     * order given by [newOrder] (scene numbers), renumbered. Scenes not
     * listed keep their relative order at the end.
     */
    fun reorderScenes(
        script: Script,
        newOrder: List<Int>,
    ): Script {
        val byNumber = script.scenes.associateBy { it.number }
        val ordered = mutableListOf<Scene>()
        val used = mutableSetOf<Int>()
        for (number in newOrder) {
            val scene = byNumber[number] ?: continue
            if (used.add(number)) ordered.add(scene)
        }
        for (scene in script.scenes) {
            if (used.add(scene.number)) ordered.add(scene)
        }
        return script.copy(
            scenes =
                ordered.mapIndexed { i, scene ->
                    scene.renumbered(i + 1)
                },
        )
    }

    /**
     * Renumbers explicit scene numbers sequentially, preserving letter
     * suffixes order (12, 12A, 13 -> 1, 2, 3 with a mapping report).
     */
    fun renumberExplicit(script: Script): Pair<Script, Map<String, String>> {
        val mapping = LinkedHashMap<String, String>()
        val scenes =
            script.scenes.mapIndexed { i, scene ->
                val newExplicit = (i + 1).toString()
                if (scene.explicitNumber != null) {
                    mapping[scene.explicitNumber] = newExplicit
                }
                scene.copy(explicitNumber = newExplicit)
            }
        return script.copy(scenes = scenes) to mapping
    }
}
