package com.rotalex.videostudio.core.engine.platform

import kotlin.math.exp

/**
 * Number 102 — character behavior: emotion dynamics, a behavior state
 * machine, gesture library and idle-life scheduling (deepens ideas 66-67).
 *
 * The director (see Director.kt) asks for intents ("explain", "celebrate");
 * behavior turns intents plus emotion into timed gestures and expressions.
 * All randomness is seeded and all time is a parameter, so a scene renders
 * identically on every machine.
 */

/** Pleasure/arousal/dominance emotion point, each axis in [-1, 1]. */
public data class EmotionState(
    public val pleasure: Double,
    public val arousal: Double,
    public val dominance: Double,
) {
    init {
        platformRequire(pleasure in -1.0..1.0, "emotion.range", "pleasure out of -1..1")
        platformRequire(arousal in -1.0..1.0, "emotion.range", "arousal out of -1..1")
        platformRequire(dominance in -1.0..1.0, "emotion.range", "dominance out of -1..1")
    }

    public fun lerpTo(
        other: EmotionState,
        t: Double,
    ): EmotionState =
        EmotionState(
            lerp(pleasure, other.pleasure, t),
            lerp(arousal, other.arousal, t),
            lerp(dominance, other.dominance, t),
        )

    /** Moves toward [target] with exponential decay; [rate] is per second. */
    public fun decayToward(
        target: EmotionState,
        rate: Double,
        dtSeconds: Double,
    ): EmotionState {
        platformRequire(rate >= 0 && dtSeconds >= 0, "emotion.decay", "rate/dt must not be negative")
        val t = 1.0 - exp(-rate * dtSeconds)
        return lerpTo(target, t)
    }

    /** Adds an impulse, clamped to the cube. */
    public fun impulse(
        dPleasure: Double,
        dArousal: Double,
        dDominance: Double,
    ): EmotionState =
        EmotionState(
            clampDouble(pleasure + dPleasure, -1.0, 1.0),
            clampDouble(arousal + dArousal, -1.0, 1.0),
            clampDouble(dominance + dDominance, -1.0, 1.0),
        )

    public fun distanceTo(other: EmotionState): Double {
        val dp = pleasure - other.pleasure
        val da = arousal - other.arousal
        val dd = dominance - other.dominance
        return kotlin.math.sqrt(dp * dp + da * da + dd * dd)
    }

    /** Energy level 0..1 derived from arousal, for gesture amplitude scaling. */
    public fun energy(): Double = clamp01(0.5 + arousal * 0.5)

    public companion object {
        public val NEUTRAL: EmotionState = EmotionState(0.0, 0.0, 0.0)
    }
}

/** A scripted emotional beat: at [timeSeconds] emotion impulses toward [target]. */
public data class EmotionBeat(
    public val timeSeconds: Double,
    public val target: EmotionState,
    public val strength: Double,
    public val label: String,
) {
    init {
        platformRequire(timeSeconds >= 0, "emotion.beat_time", "beat time must not be negative")
        platformRequire(strength in 0.0..1.0, "emotion.beat_strength", "strength must be 0..1")
    }
}

/**
 * Emotion timeline: baseline mood plus beats that pull emotion toward a
 * target and then decay back. Sampled purely by time: beats before t are
 * folded in order with decay between them.
 */
public class EmotionTrack(
    public val baseline: EmotionState,
    beats: List<EmotionBeat>,
    public val decayRatePerSecond: Double = 0.35,
) {
    public val beats: List<EmotionBeat> = beats.sortedBy { it.timeSeconds }

    init {
        platformRequire(decayRatePerSecond > 0, "emotion.decay", "decay rate must be positive")
    }

    public fun sample(timeSeconds: Double): EmotionState {
        var emotion = baseline
        var cursor = 0.0
        for (beat in beats) {
            if (beat.timeSeconds > timeSeconds) break
            emotion = emotion.decayToward(baseline, decayRatePerSecond, beat.timeSeconds - cursor)
            emotion = emotion.lerpTo(beat.target, beat.strength)
            cursor = beat.timeSeconds
        }
        return emotion.decayToward(baseline, decayRatePerSecond, maxOf(0.0, timeSeconds - cursor))
    }

    /** Expression matching the emotion at [timeSeconds]. */
    public fun expressionAt(timeSeconds: Double): Expression {
        val emotion = sample(timeSeconds)
        return expressionForMood(emotion.pleasure, emotion.arousal)
    }
}

/** What the character is doing at the behavior level. */
public enum class BehaviorState {
    IDLE,
    LISTENING,
    SPEAKING,
    EXPLAINING,
    POINTING,
    THINKING,
    CELEBRATING,
    APOLOGIZING,
    WAITING,
    REACTING,
    WALKING,
    SITTING,
}

/** Events that drive behavior transitions. */
public enum class BehaviorEvent {
    SPEECH_START,
    SPEECH_END,
    QUESTION_ASKED,
    ANSWER_READY,
    POINT_AT_CONTENT,
    SUCCESS,
    FAILURE,
    USER_IDLE,
    USER_RETURNED,
    THINK_REQUESTED,
    RESET,
}

/** One allowed transition with its guard description. */
public data class BehaviorTransition(
    public val from: BehaviorState,
    public val event: BehaviorEvent,
    public val to: BehaviorState,
    public val minDwellSeconds: Double,
)

/** Outcome of attempting a transition. */
public sealed interface TransitionOutcome {
    public data class Moved(
        public val from: BehaviorState,
        public val to: BehaviorState,
    ) : TransitionOutcome

    public data class Stayed(
        public val state: BehaviorState,
        public val reason: String,
    ) : TransitionOutcome
}

/**
 * Behavior state machine with minimum dwell times, so the character does
 * not flicker between states when events arrive in bursts. RESET always
 * returns to IDLE from anywhere.
 */
public class BehaviorMachine(
    transitions: List<BehaviorTransition> = DefaultBehaviorTransitions.all,
    initialState: BehaviorState = BehaviorState.IDLE,
    startTimeSeconds: Double = 0.0,
) {
    private val transitions: List<BehaviorTransition> = transitions.toList()
    public var state: BehaviorState = initialState
        private set
    public var enteredAtSeconds: Double = startTimeSeconds
        private set
    private val history = ArrayList<Pair<Double, BehaviorState>>()

    init {
        history.add(startTimeSeconds to initialState)
    }

    public fun dwellSeconds(nowSeconds: Double): Double = maxOf(0.0, nowSeconds - enteredAtSeconds)

    public fun fire(
        event: BehaviorEvent,
        nowSeconds: Double,
    ): TransitionOutcome {
        if (event == BehaviorEvent.RESET) {
            return moveTo(BehaviorState.IDLE, nowSeconds)
        }
        val transition =
            transitions.firstOrNull { it.from == state && it.event == event }
                ?: return TransitionOutcome.Stayed(state, "no transition from $state on $event")
        if (dwellSeconds(nowSeconds) < transition.minDwellSeconds) {
            return TransitionOutcome.Stayed(
                state,
                "minimum dwell ${transition.minDwellSeconds}s not reached in $state",
            )
        }
        return moveTo(transition.to, nowSeconds)
    }

    private fun moveTo(
        target: BehaviorState,
        nowSeconds: Double,
    ): TransitionOutcome {
        val from = state
        state = target
        enteredAtSeconds = nowSeconds
        history.add(nowSeconds to target)
        return TransitionOutcome.Moved(from, target)
    }

    /** Events that would currently move the machine (dwell permitting). */
    public fun availableEvents(nowSeconds: Double): List<BehaviorEvent> =
        transitions
            .filter { it.from == state && dwellSeconds(nowSeconds) >= it.minDwellSeconds }
            .map { it.event }
            .distinct()

    public fun history(): List<Pair<Double, BehaviorState>> = history.toList()

    /** State at a past time, from recorded history. */
    public fun stateAt(timeSeconds: Double): BehaviorState =
        history.lastOrNull { it.first <= timeSeconds }?.second ?: history.first().second
}

/** Gesture category; the director picks by intent, behavior by category. */
public enum class GestureCategory {
    GREETING,
    EMPHASIS,
    DEICTIC,
    ICONIC,
    BEAT,
    EMOTIONAL,
    IDLE,
    TRANSITION,
}

/**
 * One gesture: a timed pose clip plus the emotion/energy it suits.
 * [amplitude] scales joint offsets from rest; [energy] is the arousal it
 * matches best, used when picking among same-category gestures.
 */
public data class Gesture(
    public val id: String,
    public val category: GestureCategory,
    public val durationSeconds: Double,
    public val amplitude: Double,
    public val energy: Double,
    public val poseKeyframes: List<Pair<Double, Map<String, Double>>>,
    public val expressionId: String,
    public val description: String,
) {
    init {
        PlatformIds.requireValid(id, "gesture")
        platformRequire(durationSeconds > 0, "gesture.duration", "duration must be positive")
        platformRequire(amplitude in 0.0..2.0, "gesture.amplitude", "amplitude must be 0..2")
        platformRequire(energy in 0.0..1.0, "gesture.energy", "energy must be 0..1")
        platformRequire(poseKeyframes.isNotEmpty(), "gesture.keyframes", "gesture needs keyframes")
    }

    /** Builds the animation clip for this gesture at [energyScale]. */
    public fun toClip(energyScale: Double = 1.0): AnimationClip {
        val scale = clampDouble(amplitude * energyScale, 0.0, 2.0)
        val keyframes =
            poseKeyframes.map { (fraction, angles) ->
                val scaled = angles.mapValues { (_, angle) -> angle * scale }
                Keyframe(fraction * durationSeconds, Pose(scaled), Easing.EASE_IN_OUT)
            }
        return AnimationClip(id, keyframes, ClipLoopMode.ONCE)
    }

    /** Pose at a local time within the gesture. */
    public fun poseAt(
        localSeconds: Double,
        energyScale: Double = 1.0,
    ): Pose = toClip(energyScale).sample(localSeconds)
}

/** A gesture placed on the scene timeline. */
public data class GestureEvent(
    public val gesture: Gesture,
    public val startSeconds: Double,
    public val energyScale: Double = 1.0,
) {
    public val endSeconds: Double get() = startSeconds + gesture.durationSeconds

    public fun contains(timeSeconds: Double): Boolean = timeSeconds in startSeconds..<endSeconds
}

/**
 * Gesture timeline: at most one gesture at a time; overlapping requests are
 * queued after the current gesture or dropped when they would start stale.
 */
public class GestureTimeline {
    private val events = ArrayList<GestureEvent>()

    public fun events(): List<GestureEvent> = events.toList()

    /**
     * Schedules [gesture] at or after [earliestStartSeconds]. Returns the
     * actual start, or null when the queue delay would exceed [maxDelaySeconds].
     */
    public fun schedule(
        gesture: Gesture,
        earliestStartSeconds: Double,
        energyScale: Double = 1.0,
        maxDelaySeconds: Double = 1.5,
    ): Double? {
        val lastEnd = events.maxOfOrNull { it.endSeconds } ?: earliestStartSeconds
        val start = maxOf(earliestStartSeconds, lastEnd)
        if (start - earliestStartSeconds > maxDelaySeconds) return null
        events.add(GestureEvent(gesture, start, energyScale))
        events.sortBy { it.startSeconds }
        return start
    }

    /** Gesture active at [timeSeconds], if any. */
    public fun activeAt(timeSeconds: Double): GestureEvent? = events.firstOrNull { it.contains(timeSeconds) }

    /** Pose contributed by gestures at [timeSeconds]; null means rest/idle. */
    public fun poseAt(timeSeconds: Double): Pose? {
        val active = activeAt(timeSeconds) ?: return null
        return active.gesture.poseAt(timeSeconds - active.startSeconds, active.energyScale)
    }

    /** Removes gestures that ended before [timeSeconds]; returns how many. */
    public fun pruneBefore(timeSeconds: Double): Int {
        val before = events.size
        events.removeAll { it.endSeconds < timeSeconds }
        return before - events.size
    }
}

/** Picks the gesture in [category] whose energy best matches [emotion]. */
public fun pickGesture(
    category: GestureCategory,
    emotion: EmotionState,
    random: SeededRandom,
    excludeIds: Set<String> = emptySet(),
): Gesture? {
    val candidates = Gestures.byCategory(category).filter { it.id !in excludeIds }
    if (candidates.isEmpty()) return null
    val energy = emotion.energy()
    val weights =
        candidates.map { gesture ->
            val distance = kotlin.math.abs(gesture.energy - energy)
            1.0 / (0.15 + distance)
        }
    return random.pickWeighted(candidates, weights)
}

/**
 * Idle-life scheduler: inserts small idle gestures during long speech gaps
 * so the character never freezes, respecting a minimum gap and cooldown.
 */
public class IdleScheduler(
    seed: Long,
    public val minGapSeconds: Double = 2.5,
    public val cooldownSeconds: Double = 4.0,
) {
    private val random = SeededRandom.forStream(seed, "idle-gestures")

    init {
        platformRequire(minGapSeconds > 0 && cooldownSeconds >= 0, "idle.schedule", "bad idle timing")
    }

    /**
     * Plans idle gestures inside [speechGaps] (start to end seconds).
     * Returns gesture events that fit entirely inside a gap.
     */
    public fun plan(
        speechGaps: List<Pair<Double, Double>>,
        emotion: EmotionState,
    ): List<GestureEvent> {
        val planned = ArrayList<GestureEvent>()
        var lastEnd = Double.NEGATIVE_INFINITY
        for ((gapStart, gapEnd) in speechGaps.sortedBy { it.first }) {
            var cursor = gapStart
            while (gapEnd - cursor >= minGapSeconds) {
                if (cursor - lastEnd < cooldownSeconds - 1e-9) {
                    cursor = lastEnd + cooldownSeconds
                    continue
                }
                val gesture = pickGesture(GestureCategory.IDLE, emotion, random) ?: break
                if (cursor + gesture.durationSeconds > gapEnd) break
                planned.add(GestureEvent(gesture, cursor))
                lastEnd = cursor + gesture.durationSeconds
                cursor = lastEnd + random.nextDoubleIn(0.5, 2.0)
            }
        }
        return planned
    }
}

/** Speech beat alignment: gesture stroke should land on the stressed word. */
public data class SpeechBeat(
    public val timeSeconds: Double,
    public val strength: Double,
    public val word: String,
) {
    init {
        platformRequire(strength in 0.0..1.0, "beat.strength", "strength must be 0..1")
    }
}

/**
 * Schedules beat gestures so their stroke (40% into the gesture) lands on
 * strong speech beats, skipping beats that are too close together.
 */
public fun scheduleBeatGestures(
    beats: List<SpeechBeat>,
    emotion: EmotionState,
    seed: Long,
    minSpacingSeconds: Double = 0.9,
    minStrength: Double = 0.55,
): List<GestureEvent> {
    val random = SeededRandom.forStream(seed, "beat-gestures")
    val timeline = GestureTimeline()
    val scheduled = ArrayList<GestureEvent>()
    var lastStroke = Double.NEGATIVE_INFINITY
    for (beat in beats.sortedBy { it.timeSeconds }) {
        if (beat.strength < minStrength) continue
        if (beat.timeSeconds - lastStroke < minSpacingSeconds) continue
        val gesture = pickGesture(GestureCategory.BEAT, emotion, random) ?: continue
        val start = beat.timeSeconds - gesture.durationSeconds * 0.4
        if (start < 0) continue
        val actualStart = timeline.schedule(gesture, start, maxDelaySeconds = 0.25) ?: continue
        scheduled.add(GestureEvent(gesture, actualStart))
        lastStroke = beat.timeSeconds
    }
    return scheduled
}

/** Default behavior transitions shipped with the character. */
public object DefaultBehaviorTransitions {
    public val all: List<BehaviorTransition> =
        listOf(
            BehaviorTransition(
                from = BehaviorState.IDLE,
                event = BehaviorEvent.SPEECH_START,
                to = BehaviorState.SPEAKING,
                minDwellSeconds = 0.0,
            ),
            BehaviorTransition(
                from = BehaviorState.IDLE,
                event = BehaviorEvent.THINK_REQUESTED,
                to = BehaviorState.THINKING,
                minDwellSeconds = 0.0,
            ),
            BehaviorTransition(
                from = BehaviorState.IDLE,
                event = BehaviorEvent.QUESTION_ASKED,
                to = BehaviorState.LISTENING,
                minDwellSeconds = 0.0,
            ),
            BehaviorTransition(
                from = BehaviorState.IDLE,
                event = BehaviorEvent.POINT_AT_CONTENT,
                to = BehaviorState.POINTING,
                minDwellSeconds = 0.0,
            ),
            BehaviorTransition(
                from = BehaviorState.SPEAKING,
                event = BehaviorEvent.SPEECH_END,
                to = BehaviorState.IDLE,
                minDwellSeconds = 0.4,
            ),
            BehaviorTransition(
                from = BehaviorState.SPEAKING,
                event = BehaviorEvent.POINT_AT_CONTENT,
                to = BehaviorState.POINTING,
                minDwellSeconds = 0.3,
            ),
            BehaviorTransition(
                from = BehaviorState.SPEAKING,
                event = BehaviorEvent.SUCCESS,
                to = BehaviorState.CELEBRATING,
                minDwellSeconds = 0.3,
            ),
            BehaviorTransition(
                from = BehaviorState.SPEAKING,
                event = BehaviorEvent.FAILURE,
                to = BehaviorState.APOLOGIZING,
                minDwellSeconds = 0.3,
            ),
            BehaviorTransition(
                from = BehaviorState.EXPLAINING,
                event = BehaviorEvent.SPEECH_END,
                to = BehaviorState.IDLE,
                minDwellSeconds = 0.4,
            ),
            BehaviorTransition(
                from = BehaviorState.EXPLAINING,
                event = BehaviorEvent.POINT_AT_CONTENT,
                to = BehaviorState.POINTING,
                minDwellSeconds = 0.3,
            ),
            BehaviorTransition(
                from = BehaviorState.POINTING,
                event = BehaviorEvent.SPEECH_END,
                to = BehaviorState.IDLE,
                minDwellSeconds = 0.5,
            ),
            BehaviorTransition(
                from = BehaviorState.POINTING,
                event = BehaviorEvent.SPEECH_START,
                to = BehaviorState.EXPLAINING,
                minDwellSeconds = 0.4,
            ),
            BehaviorTransition(
                from = BehaviorState.LISTENING,
                event = BehaviorEvent.ANSWER_READY,
                to = BehaviorState.SPEAKING,
                minDwellSeconds = 0.2,
            ),
            BehaviorTransition(
                from = BehaviorState.LISTENING,
                event = BehaviorEvent.THINK_REQUESTED,
                to = BehaviorState.THINKING,
                minDwellSeconds = 0.2,
            ),
            BehaviorTransition(
                from = BehaviorState.THINKING,
                event = BehaviorEvent.ANSWER_READY,
                to = BehaviorState.EXPLAINING,
                minDwellSeconds = 0.8,
            ),
            BehaviorTransition(
                from = BehaviorState.THINKING,
                event = BehaviorEvent.SPEECH_START,
                to = BehaviorState.SPEAKING,
                minDwellSeconds = 0.5,
            ),
            BehaviorTransition(
                from = BehaviorState.CELEBRATING,
                event = BehaviorEvent.SPEECH_END,
                to = BehaviorState.IDLE,
                minDwellSeconds = 1.2,
            ),
            BehaviorTransition(
                from = BehaviorState.APOLOGIZING,
                event = BehaviorEvent.SPEECH_END,
                to = BehaviorState.IDLE,
                minDwellSeconds = 1.0,
            ),
            BehaviorTransition(
                from = BehaviorState.WAITING,
                event = BehaviorEvent.USER_RETURNED,
                to = BehaviorState.IDLE,
                minDwellSeconds = 0.0,
            ),
            BehaviorTransition(
                from = BehaviorState.IDLE,
                event = BehaviorEvent.USER_IDLE,
                to = BehaviorState.WAITING,
                minDwellSeconds = 5.0,
            ),
            BehaviorTransition(
                from = BehaviorState.SPEAKING,
                event = BehaviorEvent.USER_IDLE,
                to = BehaviorState.WAITING,
                minDwellSeconds = 3.0,
            ),
            BehaviorTransition(
                from = BehaviorState.REACTING,
                event = BehaviorEvent.SPEECH_END,
                to = BehaviorState.IDLE,
                minDwellSeconds = 0.6,
            ),
            BehaviorTransition(
                from = BehaviorState.IDLE,
                event = BehaviorEvent.SUCCESS,
                to = BehaviorState.CELEBRATING,
                minDwellSeconds = 0.0,
            ),
            BehaviorTransition(
                from = BehaviorState.IDLE,
                event = BehaviorEvent.FAILURE,
                to = BehaviorState.REACTING,
                minDwellSeconds = 0.0,
            ),
            BehaviorTransition(
                from = BehaviorState.SITTING,
                event = BehaviorEvent.SPEECH_START,
                to = BehaviorState.SPEAKING,
                minDwellSeconds = 0.3,
            ),
            BehaviorTransition(
                from = BehaviorState.WALKING,
                event = BehaviorEvent.SPEECH_END,
                to = BehaviorState.IDLE,
                minDwellSeconds = 0.5,
            ),
        )
}

/** Gesture library. Keyframe angles are offsets in degrees from rest. */
public object Gestures {
    public val all: List<Gesture> =
        listOf(
            Gesture(
                id = "wave-hello",
                category = GestureCategory.GREETING,
                durationSeconds = 1.2,
                amplitude = 1.0,
                energy = 0.7,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.35 to mapOf("upper-arm-right" to 55.0, "forearm-right" to 75.0),
                        0.6 to mapOf("upper-arm-right" to 65.0, "forearm-right" to 45.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "happy",
                description = "wave with the right hand",
            ),
            Gesture(
                id = "nod-greeting",
                category = GestureCategory.GREETING,
                durationSeconds = 0.8,
                amplitude = 0.7,
                energy = 0.4,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("head" to -12.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "content",
                description = "small nod",
            ),
            Gesture(
                id = "bow-slight",
                category = GestureCategory.GREETING,
                durationSeconds = 1.4,
                amplitude = 0.8,
                energy = 0.35,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.45 to mapOf("spine" to -18.0, "head" to -10.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "content",
                description = "slight bow",
            ),
            Gesture(
                id = "open-palms",
                category = GestureCategory.EMPHASIS,
                durationSeconds = 1.0,
                amplitude = 1.0,
                energy = 0.6,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to
                            mapOf("upper-arm-left" to -35.0, "upper-arm-right" to -35.0, "forearm-left" to -20.0, "forearm-right" to -20.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "happy",
                description = "both palms open toward viewer",
            ),
            Gesture(
                id = "fist-pump",
                category = GestureCategory.EMPHASIS,
                durationSeconds = 0.7,
                amplitude = 1.2,
                energy = 0.9,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.35 to mapOf("upper-arm-right" to 70.0, "forearm-right" to 40.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "joyful",
                description = "fist pump",
            ),
            Gesture(
                id = "count-one",
                category = GestureCategory.EMPHASIS,
                durationSeconds = 0.9,
                amplitude = 0.8,
                energy = 0.5,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-right" to -20.0, "forearm-right" to 55.0, "hand-right" to 20.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "raise one finger",
            ),
            Gesture(
                id = "count-two",
                category = GestureCategory.EMPHASIS,
                durationSeconds = 0.9,
                amplitude = 0.8,
                energy = 0.5,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-right" to -15.0, "forearm-right" to 60.0, "hand-right" to 25.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "raise two fingers",
            ),
            Gesture(
                id = "count-three",
                category = GestureCategory.EMPHASIS,
                durationSeconds = 0.9,
                amplitude = 0.8,
                energy = 0.55,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-right" to -10.0, "forearm-right" to 65.0, "hand-right" to 30.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "raise three fingers",
            ),
            Gesture(
                id = "point-right",
                category = GestureCategory.DEICTIC,
                durationSeconds = 1.1,
                amplitude = 1.0,
                energy = 0.55,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.35 to mapOf("upper-arm-right" to 0.0, "forearm-right" to 0.0, "head" to 8.0),
                        0.8 to mapOf("upper-arm-right" to 0.0, "forearm-right" to 0.0, "head" to 8.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "point to content on the right",
            ),
            Gesture(
                id = "point-left",
                category = GestureCategory.DEICTIC,
                durationSeconds = 1.1,
                amplitude = 1.0,
                energy = 0.55,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.35 to mapOf("upper-arm-left" to 180.0, "forearm-left" to 180.0, "head" to -8.0),
                        0.8 to mapOf("upper-arm-left" to 180.0, "forearm-left" to 180.0, "head" to -8.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "point to content on the left",
            ),
            Gesture(
                id = "point-up",
                category = GestureCategory.DEICTIC,
                durationSeconds = 1.0,
                amplitude = 1.0,
                energy = 0.6,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.35 to mapOf("upper-arm-right" to 80.0, "forearm-right" to 85.0, "head" to 14.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "happy",
                description = "point up at a title",
            ),
            Gesture(
                id = "point-down",
                category = GestureCategory.DEICTIC,
                durationSeconds = 1.0,
                amplitude = 0.9,
                energy = 0.5,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.35 to mapOf("upper-arm-right" to -70.0, "forearm-right" to -80.0, "head" to -12.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "point down at a caption",
            ),
            Gesture(
                id = "present-both",
                category = GestureCategory.DEICTIC,
                durationSeconds = 1.3,
                amplitude = 1.0,
                energy = 0.6,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to
                            mapOf(
                                "upper-arm-left" to -150.0,
                                "upper-arm-right" to -30.0,
                                "forearm-left" to -140.0,
                                "forearm-right" to -40.0,
                            ),
                        1.0 to mapOf(),
                    ),
                expressionId = "proud",
                description = "present with both arms",
            ),
            Gesture(
                id = "big-circle",
                category = GestureCategory.ICONIC,
                durationSeconds = 1.4,
                amplitude = 1.1,
                energy = 0.65,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.3 to mapOf("upper-arm-right" to 60.0, "forearm-right" to 30.0),
                        0.6 to mapOf("upper-arm-right" to -40.0, "forearm-right" to -70.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "happy",
                description = "trace a big circle (whole/complete)",
            ),
            Gesture(
                id = "small-pinch",
                category = GestureCategory.ICONIC,
                durationSeconds = 0.9,
                amplitude = 0.7,
                energy = 0.4,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-right" to -25.0, "forearm-right" to 45.0, "hand-right" to 35.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "pinch fingers (small/tiny)",
            ),
            Gesture(
                id = "spread-wide",
                category = GestureCategory.ICONIC,
                durationSeconds = 1.2,
                amplitude = 1.1,
                energy = 0.7,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.45 to mapOf("upper-arm-left" to 160.0, "upper-arm-right" to 20.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "surprised",
                description = "arms spread wide (huge)",
            ),
            Gesture(
                id = "stack-layers",
                category = GestureCategory.ICONIC,
                durationSeconds = 1.3,
                amplitude = 0.9,
                energy = 0.5,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.3 to mapOf("upper-arm-right" to -30.0, "forearm-right" to -10.0),
                        0.6 to mapOf("upper-arm-left" to -150.0, "forearm-left" to -170.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "stack invisible layers",
            ),
            Gesture(
                id = "rising-graph",
                category = GestureCategory.ICONIC,
                durationSeconds = 1.2,
                amplitude = 1.0,
                energy = 0.65,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf("upper-arm-right" to -60.0),
                        0.7 to mapOf("upper-arm-right" to 35.0, "forearm-right" to 20.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "proud",
                description = "hand rises like a graph",
            ),
            Gesture(
                id = "falling-graph",
                category = GestureCategory.ICONIC,
                durationSeconds = 1.2,
                amplitude = 0.9,
                energy = 0.45,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf("upper-arm-right" to 30.0),
                        0.7 to mapOf("upper-arm-right" to -65.0, "forearm-right" to -75.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "sad",
                description = "hand falls like a graph",
            ),
            Gesture(
                id = "beat-down",
                category = GestureCategory.BEAT,
                durationSeconds = 0.55,
                amplitude = 0.8,
                energy = 0.6,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf("upper-arm-right" to -15.0),
                        0.4 to mapOf("upper-arm-right" to -45.0, "forearm-right" to -55.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "downward beat stroke",
            ),
            Gesture(
                id = "beat-side",
                category = GestureCategory.BEAT,
                durationSeconds = 0.55,
                amplitude = 0.7,
                energy = 0.55,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-right" to -5.0, "forearm-right" to -35.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "sideways beat stroke",
            ),
            Gesture(
                id = "beat-both",
                category = GestureCategory.BEAT,
                durationSeconds = 0.6,
                amplitude = 0.9,
                energy = 0.7,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-left" to -140.0, "upper-arm-right" to -40.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "determined",
                description = "two-handed beat",
            ),
            Gesture(
                id = "head-tilt-beat",
                category = GestureCategory.BEAT,
                durationSeconds = 0.6,
                amplitude = 0.6,
                energy = 0.45,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("head" to -9.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "thinking",
                description = "head tilt on the beat",
            ),
            Gesture(
                id = "celebrate-jump",
                category = GestureCategory.EMOTIONAL,
                durationSeconds = 1.1,
                amplitude = 1.3,
                energy = 0.95,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-left" to 140.0, "upper-arm-right" to 40.0, "thigh-left" to -70.0, "thigh-right" to -110.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "joyful",
                description = "arms up with a hop",
            ),
            Gesture(
                id = "shrug",
                category = GestureCategory.EMOTIONAL,
                durationSeconds = 1.0,
                amplitude = 0.9,
                energy = 0.4,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.45 to
                            mapOf(
                                "shoulder-left" to 25.0,
                                "shoulder-right" to -25.0,
                                "upper-arm-left" to -120.0,
                                "upper-arm-right" to -60.0,
                                "head" to -6.0,
                            ),
                        1.0 to mapOf(),
                    ),
                expressionId = "confused",
                description = "shrug, palms up",
            ),
            Gesture(
                id = "facepalm",
                category = GestureCategory.EMOTIONAL,
                durationSeconds = 1.2,
                amplitude = 0.9,
                energy = 0.5,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.45 to mapOf("upper-arm-right" to -40.0, "forearm-right" to 80.0, "head" to -14.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "embarrassed",
                description = "hand to face",
            ),
            Gesture(
                id = "thumbs-up",
                category = GestureCategory.EMOTIONAL,
                durationSeconds = 0.9,
                amplitude = 1.0,
                energy = 0.75,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-right" to -20.0, "forearm-right" to 50.0, "hand-right" to 40.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "happy",
                description = "thumbs up",
            ),
            Gesture(
                id = "thumbs-down",
                category = GestureCategory.EMOTIONAL,
                durationSeconds = 0.9,
                amplitude = 0.9,
                energy = 0.5,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.4 to mapOf("upper-arm-right" to -20.0, "forearm-right" to 50.0, "hand-right" to -140.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "disgusted",
                description = "thumbs down",
            ),
            Gesture(
                id = "apology-bow",
                category = GestureCategory.EMOTIONAL,
                durationSeconds = 1.5,
                amplitude = 0.8,
                energy = 0.3,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.5 to mapOf("spine" to -22.0, "head" to -16.0, "upper-arm-left" to -100.0, "upper-arm-right" to -80.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "sad",
                description = "apologetic bow",
            ),
            Gesture(
                id = "weight-shift",
                category = GestureCategory.IDLE,
                durationSeconds = 2.2,
                amplitude = 0.5,
                energy = 0.25,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.5 to mapOf("hips" to 6.0, "spine" to -4.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "neutral",
                description = "shift weight side to side",
            ),
            Gesture(
                id = "look-around",
                category = GestureCategory.IDLE,
                durationSeconds = 2.4,
                amplitude = 0.6,
                energy = 0.3,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.3 to mapOf("head" to 16.0),
                        0.65 to mapOf("head" to -14.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "neutral",
                description = "glance around",
            ),
            Gesture(
                id = "scratch-head",
                category = GestureCategory.IDLE,
                durationSeconds = 1.8,
                amplitude = 0.7,
                energy = 0.35,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.45 to mapOf("upper-arm-right" to 65.0, "forearm-right" to 110.0, "head" to -8.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "thinking",
                description = "scratch head",
            ),
            Gesture(
                id = "stretch",
                category = GestureCategory.IDLE,
                durationSeconds = 2.0,
                amplitude = 0.9,
                energy = 0.4,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.5 to mapOf("upper-arm-left" to 150.0, "upper-arm-right" to 30.0, "spine" to 6.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "tired",
                description = "stretch arms up",
            ),
            Gesture(
                id = "tap-foot",
                category = GestureCategory.IDLE,
                durationSeconds = 1.6,
                amplitude = 0.5,
                energy = 0.45,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.25 to mapOf("foot-right" to 18.0),
                        0.5 to mapOf("foot-right" to -6.0),
                        0.75 to mapOf("foot-right" to 18.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "focused",
                description = "tap foot impatiently",
            ),
            Gesture(
                id = "turn-to-content",
                category = GestureCategory.TRANSITION,
                durationSeconds = 0.9,
                amplitude = 0.9,
                energy = 0.5,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.6 to mapOf("chest" to 18.0, "head" to 22.0),
                        1.0 to mapOf("chest" to 18.0, "head" to 22.0),
                    ),
                expressionId = "focused",
                description = "turn toward the content area",
            ),
            Gesture(
                id = "turn-to-camera",
                category = GestureCategory.TRANSITION,
                durationSeconds = 0.9,
                amplitude = 0.9,
                energy = 0.5,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf("chest" to 18.0, "head" to 22.0),
                        0.6 to mapOf(),
                        1.0 to mapOf(),
                    ),
                expressionId = "happy",
                description = "turn back to camera",
            ),
            Gesture(
                id = "step-aside",
                category = GestureCategory.TRANSITION,
                durationSeconds = 1.0,
                amplitude = 0.8,
                energy = 0.45,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.6 to mapOf("thigh-left" to -70.0, "thigh-right" to -105.0, "hips" to -6.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "neutral",
                description = "step aside to reveal content",
            ),
            Gesture(
                id = "lean-in",
                category = GestureCategory.TRANSITION,
                durationSeconds = 1.1,
                amplitude = 0.8,
                energy = 0.6,
                poseKeyframes =
                    listOf(
                        0.0 to mapOf(),
                        0.5 to mapOf("spine" to -14.0, "head" to -6.0),
                        1.0 to mapOf(),
                    ),
                expressionId = "playful",
                description = "lean toward camera (secret/emphasis)",
            ),
        )

    private val byId: Map<String, Gesture> = all.associateBy { it.id }

    public fun find(id: String): Gesture? = byId[id]

    public fun require(id: String): Gesture = byId[id] ?: throw PlatformException("gesture.unknown", "unknown gesture '$id'")

    public fun byCategory(category: GestureCategory): List<Gesture> = all.filter { it.category == category }
}
