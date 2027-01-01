package com.rotalex.videostudio.core.engine.character2

import kotlin.math.max
import kotlin.math.min

/**
 * Situations a character can be in. Behaviour selection is situation
 * driven: the director declares what is happening (talking, listening,
 * reacting...) and the state machine picks poses/gestures that fit,
 * instead of the timeline author keyframing every idle.
 */
public enum class Situation {
    IDLE,
    TALKING,
    LISTENING,
    THINKING,
    REACTING,
    LAUGHING,
    SURPRISED,
    SAD,
    CELEBRATING,
    POINTING,
    WAVING,
    WALKING,
    SITTING,
    SLEEPING,
    WORKING,
    WAITING,
}

/** Emotion values in -1..1 (valence/arousal) plus discrete intensities. */
public data class EmotionState(
    public val valence: Double = 0.0, // -1 negative .. 1 positive
    public val arousal: Double = 0.0, // -1 calm .. 1 excited
    public val dominance: Double = 0.0, // -1 submissive .. 1 assertive
) {
    init {
        require(valence in -1.0..1.0 && arousal in -1.0..1.0 && dominance in -1.0..1.0) {
            "emotion axes must be in -1..1"
        }
    }

    public fun lerp(
        other: EmotionState,
        t: Double,
    ): EmotionState =
        EmotionState(
            valence + (other.valence - valence) * t,
            arousal + (other.arousal - arousal) * t,
            dominance + (other.dominance - dominance) * t,
        )

    /** Distance in emotion space, for transition cost. */
    public fun distanceTo(other: EmotionState): Double {
        val dv = valence - other.valence
        val da = arousal - other.arousal
        val dd = dominance - other.dominance
        return kotlin.math.sqrt(dv * dv + da * da + dd * dd)
    }

    /** Nearest named emotion for UI/logging. */
    public fun label(): String =
        when {
            valence > 0.5 && arousal >= 0.5 -> "joyful"
            valence > 0.4 && arousal < -0.2 -> "content"
            valence < -0.5 && arousal > 0.4 -> "angry"
            valence < -0.5 && arousal < -0.2 -> "sad"
            arousal > 0.7 -> "excited"
            arousal < -0.6 -> "sleepy"
            valence < -0.3 -> "uneasy"
            else -> "neutral"
        }

    public companion object {
        public val NEUTRAL: EmotionState = EmotionState()
        public val HAPPY: EmotionState = EmotionState(0.8, 0.5, 0.3)
        public val SAD: EmotionState = EmotionState(-0.8, -0.4, -0.4)
        public val ANGRY: EmotionState = EmotionState(-0.7, 0.8, 0.7)
        public val SURPRISED: EmotionState = EmotionState(0.2, 0.9, -0.2)
        public val CALM: EmotionState = EmotionState(0.3, -0.6, 0.1)
        public val EXCITED: EmotionState = EmotionState(0.9, 0.95, 0.5)
    }
}

/**
 * One behaviour state: what the character does while in it. [poseId]
 * references the pose library (rig lane), [gestureIds] are one-shot
 * overlays the state may trigger, [loopSeconds] is the base loop length.
 */
public data class BehaviorState(
    public val id: String,
    public val situation: Situation,
    public val poseId: String,
    public val emotion: EmotionState = EmotionState.NEUTRAL,
    public val gestureIds: List<String> = emptyList(),
    public val loopSeconds: Double = 2.0,
    public val energy: Double = 1.0,
    public val minDurationSeconds: Double = 0.4,
    public val maxDurationSeconds: Double = Double.MAX_VALUE,
    public val interruptible: Boolean = true,
    public val priority: Int = 0,
) {
    init {
        require(id.isNotBlank()) { "state id must not be blank" }
        require(loopSeconds > 0.0) { "loop duration must be positive" }
        require(minDurationSeconds >= 0.0) { "min duration must be non-negative" }
        require(maxDurationSeconds >= minDurationSeconds) { "max < min duration" }
    }
}

/** Guard conditions on a transition. */
public sealed interface TransitionGuard {
    public fun allows(context: BehaviorContext): Boolean

    public data object Always : TransitionGuard {
        override fun allows(context: BehaviorContext): Boolean = true
    }

    public data class EmotionAbove(
        public val axis: Axis,
        public val threshold: Double,
    ) : TransitionGuard {
        public enum class Axis { VALENCE, AROUSAL, DOMINANCE }

        override fun allows(context: BehaviorContext): Boolean {
            val value =
                when (axis) {
                    Axis.VALENCE -> context.emotion.valence
                    Axis.AROUSAL -> context.emotion.arousal
                    Axis.DOMINANCE -> context.emotion.dominance
                }
            return value > threshold
        }
    }

    public data class TimeInStateAbove(
        public val seconds: Double,
    ) : TransitionGuard {
        override fun allows(context: BehaviorContext): Boolean = context.timeInStateSeconds > seconds
    }

    public data class SituationIs(
        public val situation: Situation,
    ) : TransitionGuard {
        override fun allows(context: BehaviorContext): Boolean = context.situation == situation
    }

    public data class All(
        public val guards: List<TransitionGuard>,
    ) : TransitionGuard {
        override fun allows(context: BehaviorContext): Boolean = guards.all { it.allows(context) }
    }

    public data class Any(
        public val guards: List<TransitionGuard>,
    ) : TransitionGuard {
        override fun allows(context: BehaviorContext): Boolean = guards.any { it.allows(context) }
    }

    public data class Not(
        public val guard: TransitionGuard,
    ) : TransitionGuard {
        override fun allows(context: BehaviorContext): Boolean = !guard.allows(context)
    }
}

/** Transition between behaviour states with blend and cooldown. */
public data class BehaviorTransition(
    public val fromStateId: String,
    public val toStateId: String,
    public val guard: TransitionGuard = TransitionGuard.Always,
    public val blendSeconds: Double = 0.25,
    public val cooldownSeconds: Double = 0.0,
    public val weight: Double = 1.0,
) {
    init {
        require(blendSeconds >= 0.0) { "blend must be non-negative" }
        require(weight > 0.0) { "weight must be positive" }
    }
}

/** Runtime context the guards and selection read. */
public data class BehaviorContext(
    public val situation: Situation,
    public val emotion: EmotionState,
    public val timeInStateSeconds: Double,
    public val timeSeconds: Double,
    public val speaking: Boolean = false,
    public val partnerSpeaking: Boolean = false,
    public val gazeFocus: Point2? = null,
)

/** Result of one state-machine step. */
public data class BehaviorStep(
    public val state: BehaviorState,
    public val previousState: BehaviorState?,
    public val blendFactor: Double,
    public val timeInStateSeconds: Double,
    public val triggeredGesture: String?,
)

/**
 * Behaviour state machine. Deterministic given the same context sequence
 * and seed: weighted choices hash (seed, decisionIndex). Transitions
 * respect min duration, interruptibility, guards and cooldowns, so a
 * character never flickers between states frame to frame.
 */
public class BehaviorMachine(
    states: List<BehaviorState>,
    transitions: List<BehaviorTransition>,
    initialStateId: String,
    private val seed: Long = 1L,
) {
    private val statesById: Map<String, BehaviorState> = states.associateBy { it.id }
    private val transitionsByFrom: Map<String, List<BehaviorTransition>> =
        transitions.groupBy { it.fromStateId }
    private val random = SeededRandom(seed * 29L + 1L)

    public var currentState: BehaviorState =
        statesById[initialStateId]
            ?: throw IllegalArgumentException("unknown initial state '$initialStateId'")
        private set
    private var previousState: BehaviorState? = null
    private var stateEnteredAt: Double = -1.0e9
    private var blendStartedAt: Double = -1.0
    private var blendDuration: Double = 0.0
    private var decisionIndex: Long = 0
    private val lastTransitionAt = HashMap<String, Double>()
    private var nextGestureAt: Double = 0.0

    init {
        require(states.isNotEmpty()) { "machine needs states" }
        for (transition in transitions) {
            require(transition.fromStateId in statesById) {
                "transition from unknown state '${transition.fromStateId}'"
            }
            require(transition.toStateId in statesById) {
                "transition to unknown state '${transition.toStateId}'"
            }
        }
    }

    /**
     * Advances the machine to [context].timeSeconds and returns the
     * resolved state plus blend factor toward it (0..1).
     */
    public fun step(context: BehaviorContext): BehaviorStep {
        val timeInState = context.timeSeconds - stateEnteredAt
        val candidate = chooseTransition(context, timeInState)
        var triggeredGesture: String? = null
        if (candidate != null) {
            previousState = currentState
            currentState = statesById.getValue(candidate.toStateId)
            stateEnteredAt = context.timeSeconds
            blendStartedAt = context.timeSeconds
            blendDuration = candidate.blendSeconds
            lastTransitionAt["${candidate.fromStateId}->${candidate.toStateId}"] =
                context.timeSeconds
            nextGestureAt = context.timeSeconds + gestureInterval()
        } else if (currentState.gestureIds.isNotEmpty() &&
            context.timeSeconds >= nextGestureAt
        ) {
            val gestures = currentState.gestureIds
            val index =
                (random.unitAt(decisionIndex++ * 3 + 50) * gestures.size)
                    .toInt()
                    .coerceIn(0, gestures.size - 1)
            triggeredGesture = gestures[index]
            nextGestureAt = context.timeSeconds + gestureInterval()
        }
        val blendFactor =
            if (blendDuration <= 0.0) {
                1.0
            } else {
                ((context.timeSeconds - blendStartedAt) / blendDuration).coerceIn(0.0, 1.0)
            }
        return BehaviorStep(
            state = currentState,
            previousState = if (blendFactor < 1.0) previousState else null,
            blendFactor = smoothStep(blendFactor),
            timeInStateSeconds = context.timeSeconds - stateEnteredAt,
            triggeredGesture = triggeredGesture,
        )
    }

    private fun gestureInterval(): Double = 2.2 + random.unitAt(decisionIndex++ * 3 + 51) * 2.8

    private fun chooseTransition(
        context: BehaviorContext,
        timeInState: Double,
    ): BehaviorTransition? {
        val forced = timeInState >= currentState.maxDurationSeconds
        if (!forced) {
            if (timeInState < currentState.minDurationSeconds) return null
            if (!currentState.interruptible) return null
        }
        val outgoing = transitionsByFrom[currentState.id] ?: return null
        val eligible =
            outgoing.filter { transition ->
                val target = statesById.getValue(transition.toStateId)
                val situationMatches = target.situation == context.situation || forced
                val cooldownOk =
                    transition.cooldownSeconds <= 0.0 ||
                        context.timeSeconds -
                        (
                            lastTransitionAt["${transition.fromStateId}->${transition.toStateId}"]
                                ?: Double.NEGATIVE_INFINITY
                        ) >= transition.cooldownSeconds
                situationMatches &&
                    cooldownOk &&
                    transition.guard.allows(context.copy(timeInStateSeconds = timeInState))
            }
        if (eligible.isEmpty()) return null
        // Prefer staying when the situation already matches and nothing
        // forces a change: only switch for a different situation, a
        // higher-priority target, or when forced.
        val situationChanged = currentState.situation != context.situation
        val meaningful =
            eligible.filter { transition ->
                val target = statesById.getValue(transition.toStateId)
                forced || situationChanged || target.priority > currentState.priority
            }
        if (meaningful.isEmpty()) return null
        return weightedChoice(meaningful, context)
    }

    private fun weightedChoice(
        candidates: List<BehaviorTransition>,
        context: BehaviorContext,
    ): BehaviorTransition {
        // Weight by declared weight and emotion proximity to the target.
        val weights =
            candidates.map { transition ->
                val target = statesById.getValue(transition.toStateId)
                val emotionFit = 1.0 / (1.0 + target.emotion.distanceTo(context.emotion))
                transition.weight * emotionFit * (1.0 + target.priority * 0.25)
            }
        val total = weights.sum()
        var pick = random.unitAt(decisionIndex++ * 3 + 52) * total
        for (i in candidates.indices) {
            pick -= weights[i]
            if (pick <= 0.0) return candidates[i]
        }
        return candidates.last()
    }

    /** Forces a state (director override), honouring blend. */
    public fun forceState(
        stateId: String,
        timeSeconds: Double,
        blendSeconds: Double = 0.2,
    ) {
        val target =
            statesById[stateId]
                ?: throw IllegalArgumentException("unknown state '$stateId'")
        previousState = currentState
        currentState = target
        stateEnteredAt = timeSeconds
        blendStartedAt = timeSeconds
        blendDuration = blendSeconds
    }

    public fun state(id: String): BehaviorState? = statesById[id]

    public fun allStates(): List<BehaviorState> = statesById.values.toList()

    public fun statesFor(situation: Situation): List<BehaviorState> = statesById.values.filter { it.situation == situation }
}

private fun smoothStep(t: Double): Double {
    val clamped = t.coerceIn(0.0, 1.0)
    return clamped * clamped * (3.0 - 2.0 * clamped)
}

/** Standard behaviour set covering the common situations. */
public object StandardBehaviors {
    public fun states(): List<BehaviorState> =
        listOf(
            BehaviorState("idle", Situation.IDLE, "pose_idle", loopSeconds = 3.2, energy = 0.6),
            BehaviorState("idle_look", Situation.IDLE, "pose_idle_look", loopSeconds = 2.6, energy = 0.7),
            BehaviorState(
                "talking",
                Situation.TALKING,
                "pose_talk",
                gestureIds = listOf("gesture_hand_wave", "gesture_nod", "gesture_open_palm"),
                loopSeconds = 1.8,
                energy = 1.0,
                priority = 2,
            ),
            BehaviorState(
                "talking_excited",
                Situation.TALKING,
                "pose_talk_excited",
                emotion = EmotionState.EXCITED,
                gestureIds = listOf("gesture_both_hands", "gesture_point_up"),
                loopSeconds = 1.4,
                energy = 1.4,
                priority = 3,
            ),
            BehaviorState(
                "listening",
                Situation.LISTENING,
                "pose_listen",
                gestureIds = listOf("gesture_nod_small"),
                loopSeconds = 2.8,
                energy = 0.7,
            ),
            BehaviorState(
                "thinking",
                Situation.THINKING,
                "pose_think",
                loopSeconds = 3.6,
                energy = 0.5,
                minDurationSeconds = 1.2,
            ),
            BehaviorState(
                "reacting",
                Situation.REACTING,
                "pose_react",
                loopSeconds = 1.0,
                energy = 1.3,
                minDurationSeconds = 0.5,
                priority = 4,
            ),
            BehaviorState(
                "laughing",
                Situation.LAUGHING,
                "pose_laugh",
                emotion = EmotionState.HAPPY,
                loopSeconds = 0.9,
                energy = 1.5,
                priority = 4,
            ),
            BehaviorState(
                "surprised",
                Situation.SURPRISED,
                "pose_surprise",
                emotion = EmotionState.SURPRISED,
                loopSeconds = 0.8,
                minDurationSeconds = 0.6,
                interruptible = false,
                priority = 5,
            ),
            BehaviorState(
                "sad",
                Situation.SAD,
                "pose_sad",
                emotion = EmotionState.SAD,
                loopSeconds = 3.4,
                energy = 0.4,
            ),
            BehaviorState(
                "celebrating",
                Situation.CELEBRATING,
                "pose_celebrate",
                emotion = EmotionState.EXCITED,
                loopSeconds = 1.2,
                energy = 1.6,
                priority = 4,
            ),
            BehaviorState(
                "pointing",
                Situation.POINTING,
                "pose_point",
                loopSeconds = 1.6,
                energy = 1.0,
                priority = 3,
            ),
            BehaviorState(
                "waving",
                Situation.WAVING,
                "pose_wave",
                loopSeconds = 1.4,
                energy = 1.1,
                priority = 3,
            ),
            BehaviorState(
                "waiting",
                Situation.WAITING,
                "pose_wait",
                gestureIds = listOf("gesture_foot_tap", "gesture_check_watch"),
                loopSeconds = 3.0,
                energy = 0.6,
            ),
            BehaviorState(
                "sleeping",
                Situation.SLEEPING,
                "pose_sleep",
                emotion = EmotionState.CALM,
                loopSeconds = 4.5,
                energy = 0.2,
            ),
            BehaviorState(
                "working",
                Situation.WORKING,
                "pose_work",
                loopSeconds = 2.2,
                energy = 0.9,
            ),
            BehaviorState(
                "walking",
                Situation.WALKING,
                "pose_walk",
                loopSeconds = 0.9,
                energy = 1.2,
                priority = 2,
            ),
            BehaviorState(
                "sitting",
                Situation.SITTING,
                "pose_sit",
                gestureIds = listOf("gesture_nod_small"),
                loopSeconds = 3.4,
                energy = 0.5,
            ),
        )

    /** Fully-connected transitions (any state can reach any situation). */
    public fun transitions(states: List<BehaviorState>): List<BehaviorTransition> {
        val result = ArrayList<BehaviorTransition>()
        for (from in states) {
            for (to in states) {
                if (from.id == to.id) continue
                result.add(
                    BehaviorTransition(
                        fromStateId = from.id,
                        toStateId = to.id,
                        guard = TransitionGuard.SituationIs(to.situation),
                        blendSeconds = blendBetween(from, to),
                        cooldownSeconds = 0.8,
                    ),
                )
            }
        }
        return result
    }

    /** Blend time grows with emotion distance and energy difference. */
    public fun blendBetween(
        from: BehaviorState,
        to: BehaviorState,
    ): Double {
        val emotionDistance = from.emotion.distanceTo(to.emotion)
        val energyDifference = abs(from.energy - to.energy)
        return (0.18 + emotionDistance * 0.12 + energyDifference * 0.08)
            .coerceIn(0.12, 0.6)
    }

    /** Ready-to-use machine with the standard set. */
    public fun machine(seed: Long = 1L): BehaviorMachine {
        val states = states()
        return BehaviorMachine(states, transitions(states), "idle", seed)
    }
}

private fun abs(value: Double): Double = if (value < 0) -value else value

/** Emotion drift toward a target with separate rise/fall rates. */
public class EmotionDrift(
    initial: EmotionState = EmotionState.NEUTRAL,
    private val riseRatePerSecond: Double = 0.8,
    private val fallRatePerSecond: Double = 0.35,
) {
    public var current: EmotionState = initial
        private set
    private var lastTime: Double? = null

    /** Advances emotion toward [target] at [timeSeconds]; returns current. */
    public fun update(
        target: EmotionState,
        timeSeconds: Double,
    ): EmotionState {
        val previous = lastTime
        lastTime = timeSeconds
        if (previous == null) return current
        val dt = max(0.0, timeSeconds - previous)

        fun approach(
            from: Double,
            to: Double,
        ): Double {
            val rate = if (abs(to) > abs(from)) riseRatePerSecond else fallRatePerSecond
            val factor = 1.0 - kotlin.math.exp(-rate * dt)
            return from + (to - from) * factor
        }
        current =
            EmotionState(
                approach(current.valence, target.valence),
                approach(current.arousal, target.arousal),
                approach(current.dominance, target.dominance),
            )
        return current
    }
}

/** Maps a situation + emotion to brow state for the face renderer. */
public fun browFor(
    situation: Situation,
    emotion: EmotionState,
): BrowState {
    val base =
        when (situation) {
            Situation.SURPRISED, Situation.REACTING -> BrowState.SURPRISED
            Situation.SAD -> BrowState.SAD
            Situation.LAUGHING, Situation.CELEBRATING -> BrowState.HAPPY
            Situation.THINKING, Situation.WORKING -> BrowState.FOCUSED
            Situation.SLEEPING -> BrowState(0.0, 0.0, 0.05)
            else -> BrowState.NEUTRAL
        }
    val angerAmount = max(0.0, -emotion.valence) * max(0.0, emotion.arousal)
    return base.lerp(BrowState.ANGRY, min(1.0, angerAmount))
}
