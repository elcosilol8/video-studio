package com.rotalex.videostudio.core.engine.character2

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One character in a multi-character scene: identity, design size, skin,
 * behaviour machine and procedural face. The director owns placement and
 * interaction; each character owns its own acting state.
 */
public class SceneCharacter(
    public val id: String,
    public val displayName: String,
    public val designHeight: Double,
    public val skinStack: SkinStack,
    public val behavior: BehaviorMachine,
    public val face: ProceduralFace,
    public var emotion: EmotionState = EmotionState.NEUTRAL,
    public var situation: Situation = Situation.IDLE,
) {
    init {
        require(id.isNotBlank()) { "character id must not be blank" }
        require(designHeight > 0.0) { "design height must be positive" }
    }

    /** Width estimate from a typical 0.42 width/height ratio. */
    public val designWidth: Double get() = designHeight * 0.42
}

/** Placement of a character on stage (design coordinates, y = floor). */
public data class CharacterPlacement(
    public val characterId: String,
    public val position: Point2,
    public val scale: Double = 1.0,
    public val facing: Facing = Facing.FRONT,
    public val depth: Double = 0.0,
) {
    init {
        require(scale > 0.0) { "placement scale must be positive" }
    }

    /** Draw order key: deeper (larger depth) draws first. */
    public val drawOrder: Double get() = -depth
}

public enum class Facing { LEFT, RIGHT, FRONT, BACK }

/** Dialogue turn: who speaks, when, with what emotion/situation. */
public data class DialogueTurn(
    public val characterId: String,
    public val startSeconds: Double,
    public val endSeconds: Double,
    public val text: String = "",
    public val emotion: EmotionState = EmotionState.NEUTRAL,
    public val situation: Situation = Situation.TALKING,
) {
    init {
        require(endSeconds >= startSeconds) { "turn end before start" }
    }

    public val duration: Double get() = endSeconds - startSeconds

    public fun contains(timeSeconds: Double): Boolean = timeSeconds >= startSeconds && timeSeconds < endSeconds
}

/** Stage definition: floor line, safe area, camera framing. */
public data class Stage(
    public val width: Double,
    public val height: Double,
    public val floorY: Double,
    public val safeMargin: Double = 40.0,
) {
    init {
        require(width > 0 && height > 0) { "stage size must be positive" }
        require(floorY in 0.0..height) { "floor must be on stage" }
    }

    public val safeRect: Rect2
        get() = Rect2(safeMargin, safeMargin, width - safeMargin * 2, height - safeMargin * 2)

    public companion object {
        /** Vertical 1080x1920 stage, floor at 82% height. */
        public val VERTICAL: Stage = Stage(1080.0, 1920.0, 1574.0)

        /** Horizontal 1920x1080 stage, floor at 86% height. */
        public val HORIZONTAL: Stage = Stage(1920.0, 1080.0, 929.0)
    }
}

/** Resolved per-character state for one frame. */
public data class CharacterFrameState(
    public val characterId: String,
    public val placement: CharacterPlacement,
    public val behavior: BehaviorStep,
    public val face: ProceduralFaceState,
    public val mouth: MouthShape,
    public val gazeTargetId: String?,
    public val speaking: Boolean,
    public val bounds: Rect2,
)

/** Whole-scene resolved state for one frame, draw-ordered. */
public data class SceneFrameState(
    public val timeSeconds: Double,
    public val characters: List<CharacterFrameState>,
    public val activeSpeakerId: String?,
)

/**
 * Multi-character scene director. Responsibilities:
 * - blocking: place characters without overlap, respecting stage bounds
 * - dialogue: who speaks, who listens, gaze follows the speaker
 * - reactions: listeners react at turn boundaries with seeded variety
 * - framing: scale/position so the group fits the stage
 * Evaluation is a pure function of time given the same script, except
 * behaviour machines which advance monotonically (documented state).
 */
public class SceneDirector(
    public val stage: Stage,
    characters: List<SceneCharacter>,
    private val seed: Long = 1L,
) {
    private val charactersById: Map<String, SceneCharacter> =
        characters.associateBy { it.id }
    private val placements = LinkedHashMap<String, CharacterPlacement>()
    private var dialogue: List<DialogueTurn> = emptyList()
    private val lipSyncByCharacter = HashMap<String, LipSyncTimeline>()
    private val emotionDrifts = HashMap<String, EmotionDrift>()

    init {
        require(characters.isNotEmpty()) { "scene needs at least one character" }
        require(charactersById.size == characters.size) { "duplicate character ids" }
        for (character in characters) {
            emotionDrifts[character.id] = EmotionDrift(character.emotion)
        }
    }

    public fun character(id: String): SceneCharacter = charactersById[id] ?: throw IllegalArgumentException("unknown character '$id'")

    public fun characters(): List<SceneCharacter> = charactersById.values.toList()

    public fun setDialogue(turns: List<DialogueTurn>) {
        for (turn in turns) {
            require(turn.characterId in charactersById) {
                "dialogue for unknown character '${turn.characterId}'"
            }
        }
        dialogue = turns.sortedBy { it.startSeconds }
    }

    public fun setLipSync(
        characterId: String,
        timeline: LipSyncTimeline,
    ) {
        require(characterId in charactersById) { "unknown character '$characterId'" }
        lipSyncByCharacter[characterId] = timeline
    }

    public fun place(placement: CharacterPlacement) {
        require(placement.characterId in charactersById) {
            "placement for unknown character '${placement.characterId}'"
        }
        placements[placement.characterId] = placement
    }

    public fun placement(characterId: String): CharacterPlacement? = placements[characterId]

    /**
     * Auto-blocking: spreads characters evenly across the safe width on
     * the floor line, scaling the group down if it would overflow.
     * Speaker (first in [focusOrder]) gets centre when count is odd.
     */
    public fun autoBlock(focusOrder: List<String> = charactersById.keys.toList()) {
        val ids = focusOrder.filter { it in charactersById }
        val safe = stage.safeRect
        val totalDesignWidth = ids.sumOf { character(it).designWidth }
        val spacing = safe.width * 0.04
        val neededWidth = totalDesignWidth + spacing * max(0, ids.size - 1)
        val groupScale = if (neededWidth > safe.width) safe.width / neededWidth else 1.0
        val scaledWidths = ids.map { character(it).designWidth * groupScale }
        val totalScaled = scaledWidths.sum() + spacing * max(0, ids.size - 1)
        var cursorX = stage.width / 2.0 - totalScaled / 2.0
        ids.forEachIndexed { index, id ->
            val width = scaledWidths[index]
            val centerX = cursorX + width / 2.0
            // Slight depth stagger so silhouettes separate.
            val depth = if (index % 2 == 0) 0.0 else 24.0
            placements[id] =
                CharacterPlacement(
                    characterId = id,
                    position = Point2(centerX, stage.floorY - depth * 0.35),
                    scale = groupScale * (1.0 - depth / 900.0),
                    facing = facingForPosition(centerX),
                    depth = depth,
                )
            cursorX += width + spacing
        }
    }

    private fun facingForPosition(centerX: Double): Facing {
        val third = stage.width / 3.0
        return when {
            centerX < third -> Facing.RIGHT
            centerX > third * 2 -> Facing.LEFT
            else -> Facing.FRONT
        }
    }

    /**
     * Resolves character overlaps by pushing placements apart along X
     * (iterative relaxation, bounded). Returns remaining overlap pairs.
     */
    public fun resolveOverlaps(maxIterations: Int = 24): List<Pair<String, String>> {
        val ids = placements.keys.toList()
        repeat(maxIterations) {
            var moved = false
            for (i in ids.indices) {
                for (j in i + 1 until ids.size) {
                    val a = placements.getValue(ids[i])
                    val b = placements.getValue(ids[j])
                    val boundsA = boundsOf(a)
                    val boundsB = boundsOf(b)
                    val overlap = boundsA.intersection(boundsB) ?: continue
                    if (overlap.width <= 1.0) continue
                    val push = overlap.width / 2.0 + 1.0
                    val direction = if (a.position.x <= b.position.x) -1.0 else 1.0
                    placements[ids[i]] =
                        a.copy(
                            position = Point2(a.position.x + direction * push, a.position.y),
                        )
                    placements[ids[j]] =
                        b.copy(
                            position = Point2(b.position.x - direction * push, b.position.y),
                        )
                    moved = true
                }
            }
            clampPlacementsToStage()
            if (!moved) return overlappingPairs()
        }
        return overlappingPairs()
    }

    private fun clampPlacementsToStage() {
        for ((id, placement) in placements) {
            val character = character(id)
            val halfWidth = character.designWidth * placement.scale / 2.0
            val clampedX =
                placement.position.x.coerceIn(
                    stage.safeMargin + halfWidth,
                    stage.width - stage.safeMargin - halfWidth,
                )
            if (clampedX != placement.position.x) {
                placements[id] =
                    placement.copy(
                        position = Point2(clampedX, placement.position.y),
                    )
            }
        }
    }

    /** Pairs whose bounds currently overlap by more than a few pixels. */
    public fun overlappingPairs(): List<Pair<String, String>> {
        val ids = placements.keys.toList()
        val pairs = ArrayList<Pair<String, String>>()
        for (i in ids.indices) {
            for (j in i + 1 until ids.size) {
                val overlap =
                    boundsOf(placements.getValue(ids[i]))
                        .intersection(boundsOf(placements.getValue(ids[j])))
                if (overlap != null && overlap.width > 4.0) {
                    pairs.add(ids[i] to ids[j])
                }
            }
        }
        return pairs
    }

    /** Design-space bounds of a placed character (feet at placement y). */
    public fun boundsOf(placement: CharacterPlacement): Rect2 {
        val character = character(placement.characterId)
        val width = character.designWidth * placement.scale
        val height = character.designHeight * placement.scale
        return Rect2(
            placement.position.x - width / 2.0,
            placement.position.y - height,
            width,
            height,
        )
    }

    /** Speaker at [timeSeconds], or null during pauses. */
    public fun speakerAt(timeSeconds: Double): DialogueTurn? = dialogue.firstOrNull { it.contains(timeSeconds) }

    /** Next turn after [timeSeconds] (for anticipation looks). */
    public fun nextTurn(timeSeconds: Double): DialogueTurn? = dialogue.firstOrNull { it.startSeconds > timeSeconds }

    /**
     * Evaluates the whole scene at [timeSeconds]. Behaviour machines
     * advance, so call with monotonically increasing times per render;
     * everything else is a pure function of time.
     */
    public fun evaluateAt(timeSeconds: Double): SceneFrameState {
        val turn = speakerAt(timeSeconds)
        val speakerId = turn?.characterId
        val upcoming = nextTurn(timeSeconds)
        val states = ArrayList<CharacterFrameState>()
        for (character in charactersById.values) {
            val placement =
                placements[character.id] ?: CharacterPlacement(
                    character.id,
                    Point2(stage.width / 2.0, stage.floorY),
                )
            val speaking = character.id == speakerId
            val situation = situationFor(character, speaking, turn, upcoming, timeSeconds)
            val targetEmotion =
                when {
                    speaking && turn != null -> turn.emotion
                    else -> character.emotion
                }
            val emotion =
                emotionDrifts
                    .getValue(character.id)
                    .update(targetEmotion, timeSeconds)
            val gazeTargetId =
                when {
                    speaking -> listenerToLookAt(character.id, timeSeconds)
                    speakerId != null -> speakerId
                    upcoming != null &&
                        upcoming.startSeconds - timeSeconds < 0.45 -> upcoming.characterId
                    else -> null
                }
            val gazeFocus =
                gazeTargetId?.let { targetId ->
                    gazeDirectionToward(placement, placements[targetId])
                }
            val behaviorStep =
                character.behavior.step(
                    BehaviorContext(
                        situation = situation,
                        emotion = emotion,
                        timeInStateSeconds = 0.0,
                        timeSeconds = timeSeconds,
                        speaking = speaking,
                        partnerSpeaking = speakerId != null && !speaking,
                        gazeFocus = gazeFocus,
                    ),
                )
            val faceState =
                character.face.stateAt(
                    timeSeconds = timeSeconds,
                    brow = browFor(situation, emotion),
                    gazeFocus = gazeFocus,
                    energy = behaviorStep.state.energy,
                )
            val mouth =
                lipSyncByCharacter[character.id]?.mouthAt(timeSeconds)
                    ?: if (speaking) {
                        MouthShape(0.45, 0.1, 0.6, 0.4, 0.0, 0.0)
                    } else {
                        MouthShape.REST
                    }
            states.add(
                CharacterFrameState(
                    characterId = character.id,
                    placement = placement,
                    behavior = behaviorStep,
                    face = faceState,
                    mouth = mouth,
                    gazeTargetId = gazeTargetId,
                    speaking = speaking,
                    bounds = boundsOf(placement),
                ),
            )
        }
        return SceneFrameState(
            timeSeconds = timeSeconds,
            characters = states.sortedBy { it.placement.drawOrder },
            activeSpeakerId = speakerId,
        )
    }

    private fun situationFor(
        character: SceneCharacter,
        speaking: Boolean,
        turn: DialogueTurn?,
        upcoming: DialogueTurn?,
        timeSeconds: Double,
    ): Situation {
        if (speaking && turn != null) return turn.situation
        // Reaction beat right after someone else's turn ends.
        val lastTurn = dialogue.lastOrNull { it.endSeconds <= timeSeconds }
        if (lastTurn != null &&
            lastTurn.characterId != character.id &&
            timeSeconds - lastTurn.endSeconds < 0.7 &&
            abs(lastTurn.emotion.arousal) > 0.55
        ) {
            return if (lastTurn.emotion.valence > 0.4) {
                Situation.LAUGHING
            } else {
                Situation.REACTING
            }
        }
        if (turn != null) return Situation.LISTENING
        if (upcoming != null &&
            upcoming.characterId == character.id &&
            upcoming.startSeconds - timeSeconds < 0.6
        ) {
            return Situation.THINKING
        }
        return character.situation
    }

    private fun listenerToLookAt(
        speakerId: String,
        timeSeconds: Double,
    ): String? {
        val listeners = charactersById.keys.filter { it != speakerId }
        if (listeners.isEmpty()) return null
        // Speaker shifts gaze between listeners every few seconds.
        val slot = (timeSeconds / 2.6).toLong()
        val random = SeededRandom(seed * 41L + speakerId.hashCode())
        val index =
            (random.unitAt(slot) * listeners.size)
                .toInt()
                .coerceIn(0, listeners.size - 1)
        return listeners[index]
    }

    private fun gazeDirectionToward(
        from: CharacterPlacement,
        to: CharacterPlacement?,
    ): Point2? {
        if (to == null) return null
        val dx = to.position.x - from.position.x
        val dy = (to.position.y - from.position.y) * 0.4
        val length = max(1.0, kotlin.math.sqrt(dx * dx + dy * dy))
        return Point2(
            (dx / length * 1.6).coerceIn(-1.0, 1.0),
            (dy / length).coerceIn(-0.6, 0.6),
        )
    }

    /**
     * Camera framing that fits all placed characters with headroom:
     * returns (scale, offset) to apply to the stage.
     */
    public fun framingTransform(headroomFraction: Double = 0.08): Pair<Double, Point2> {
        if (placements.isEmpty()) return 1.0 to Point2.ZERO
        var bounds: Rect2? = null
        for (placement in placements.values) {
            val rect = boundsOf(placement)
            bounds = bounds?.union(rect) ?: rect
        }
        val group = bounds ?: return 1.0 to Point2.ZERO
        val headroom = group.height * headroomFraction
        val neededWidth = group.width * 1.06
        val neededHeight = group.height + headroom
        val scale =
            min(stage.width / neededWidth, stage.height / neededHeight)
                .coerceAtMost(1.6)
        val offsetX = stage.width / 2.0 - group.center.x * scale
        val offsetY = stage.floorY - group.bottom * scale
        return scale to Point2(offsetX, offsetY)
    }
}

/** Validates a dialogue script: overlaps, gaps, unknown speakers. */
public fun validateDialogue(
    turns: List<DialogueTurn>,
    characterIds: Set<String>,
): List<String> {
    val problems = ArrayList<String>()
    val sorted = turns.sortedBy { it.startSeconds }
    for (turn in sorted) {
        if (turn.characterId !in characterIds) {
            problems.add("turn for unknown character '${turn.characterId}'")
        }
        if (turn.duration < 0.15) {
            problems.add(
                "turn by '${turn.characterId}' at ${turn.startSeconds}s " +
                    "is shorter than 0.15s",
            )
        }
    }
    for (i in 1 until sorted.size) {
        val previous = sorted[i - 1]
        val current = sorted[i]
        if (current.startSeconds < previous.endSeconds) {
            problems.add(
                "overlapping turns at ${current.startSeconds}s " +
                    "('${previous.characterId}' and '${current.characterId}')",
            )
        }
    }
    return problems
}
