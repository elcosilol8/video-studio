package com.rotalex.videostudio.core.engine.character2

import kotlin.math.floor

/** Remainder below this many seconds counts as landing on a quantum. */
private const val SEEK_EPSILON_SECONDS: Double = 1e-9

/**
 * Seek purity for the stateful acting layer (numbers 64-67 wiring).
 *
 * [BehaviorMachine], [EmotionDrift] and [SceneDirector.evaluateAt] advance
 * monotonically: asking for frame 900 before frame 12, or rendering chunks
 * in parallel, produces different acting than a linear render. That breaks
 * the pull graph contract (a node function must be a pure function of
 * params + frame, or the CAS lies).
 *
 * The fix used here is deterministic replay: a seekable wrapper rebuilds a
 * fresh machine/director from its factory and steps it at a fixed quantum
 * from t=0 to the requested time. The result depends only on (factory
 * configuration, timeline, quantum, t) — never on call order, thread, or
 * previous seeks. Cost is O(t / quantum) steps per seek; at the default
 * 1/30 s quantum a 60 s scene replays 1800 cheap steps, which is the price
 * of exact chunked/parallel rendering. Callers that render linearly may
 * keep using the monotonic machines directly.
 */

/** One span of declared acting context on a [BehaviorTimeline]. */
public data class SituationSegment(
    public val startSeconds: Double,
    public val situation: Situation,
    public val emotion: EmotionState = EmotionState.NEUTRAL,
    public val speaking: Boolean = false,
    public val partnerSpeaking: Boolean = false,
) {
    init {
        require(startSeconds >= 0.0) { "segment start must be >= 0" }
    }
}

/**
 * Declared situation/emotion over time: the input a director would feed a
 * behaviour machine, as data. Segments are sorted by start; the segment in
 * effect at t is the last one starting at or before t (the first segment
 * also covers times before its start, so t=0 is always defined).
 */
public class BehaviorTimeline(
    segments: List<SituationSegment>,
) {
    private val segments: List<SituationSegment> = segments.sortedBy { it.startSeconds }

    init {
        require(this.segments.isNotEmpty()) { "timeline needs at least one segment" }
    }

    public fun segmentAt(timeSeconds: Double): SituationSegment {
        var current = segments.first()
        for (segment in segments) {
            if (segment.startSeconds <= timeSeconds) current = segment else break
        }
        return current
    }

    public fun contextAt(timeSeconds: Double): BehaviorContext {
        val segment = segmentAt(timeSeconds)
        return BehaviorContext(
            situation = segment.situation,
            emotion = segment.emotion,
            timeInStateSeconds = 0.0,
            timeSeconds = timeSeconds,
            speaking = segment.speaking,
            partnerSpeaking = segment.partnerSpeaking,
        )
    }
}

/** A gesture a behaviour machine triggered during replay, with its time. */
public data class GestureEvent(
    public val gestureId: String,
    public val atSeconds: Double,
)

/** Result of a seekable behaviour evaluation at one instant. */
public data class SeekableBehaviorFrame(
    public val step: BehaviorStep,
    /** Every gesture triggered from t=0 up to the seek time, in order. */
    public val gestures: List<GestureEvent>,
) {
    /** Most recent gesture still inside [windowSeconds] of [timeSeconds]. */
    public fun activeGesture(
        timeSeconds: Double,
        windowSeconds: Double = 0.9,
    ): GestureEvent? =
        gestures.lastOrNull { timeSeconds - it.atSeconds in 0.0..windowSeconds }
}

/**
 * Pure-seek wrapper over a [BehaviorMachine] factory plus a declared
 * [BehaviorTimeline]. [stepAt] may be called in any order, from any
 * thread, any number of times: equal inputs give equal outputs.
 */
public class SeekableBehavior(
    private val machineFactory: () -> BehaviorMachine,
    private val timeline: BehaviorTimeline,
    private val quantumSeconds: Double = DEFAULT_QUANTUM_SECONDS,
) {
    init {
        require(quantumSeconds > 0.0) { "quantum must be positive" }
    }

    public fun stepAt(timeSeconds: Double): SeekableBehaviorFrame {
        require(timeSeconds >= 0.0) { "seek time must be >= 0: $timeSeconds" }
        val machine = machineFactory()
        val gestures = ArrayList<GestureEvent>()
        var last: BehaviorStep? = null
        val wholeSteps = floor(timeSeconds / quantumSeconds).toLong()
        var k = 0L
        while (k <= wholeSteps) {
            val t = k * quantumSeconds
            val step = machine.step(timeline.contextAt(t))
            step.triggeredGesture?.let { gestures.add(GestureEvent(it, t)) }
            last = step
            k++
        }
        val remainder = timeSeconds - wholeSteps * quantumSeconds
        if (remainder > SEEK_EPSILON_SECONDS) {
            val step = machine.step(timeline.contextAt(timeSeconds))
            step.triggeredGesture?.let { gestures.add(GestureEvent(it, timeSeconds)) }
            last = step
        }
        return SeekableBehaviorFrame(
            step = checkNotNull(last) { "replay produced no step" },
            gestures = gestures,
        )
    }

    public companion object {
        public const val DEFAULT_QUANTUM_SECONDS: Double = 1.0 / 30.0
    }
}

/**
 * Pure-seek wrapper over a [SceneDirector] factory. The factory must build
 * a fully configured director (cast, blocking, dialogue, lip-sync) with
 * fresh behaviour machines on every call; [frameAt] replays
 * [SceneDirector.evaluateAt] at a fixed quantum from t=0, so multi-
 * character acting is identical under linear, chunked, reversed or
 * parallel frame evaluation.
 */
public class SeekableDirector(
    private val directorFactory: () -> SceneDirector,
    private val quantumSeconds: Double = SeekableBehavior.DEFAULT_QUANTUM_SECONDS,
) {
    init {
        require(quantumSeconds > 0.0) { "quantum must be positive" }
    }

    public fun frameAt(timeSeconds: Double): SceneFrameState {
        require(timeSeconds >= 0.0) { "seek time must be >= 0: $timeSeconds" }
        val director = directorFactory()
        var last: SceneFrameState? = null
        val wholeSteps = floor(timeSeconds / quantumSeconds).toLong()
        var k = 0L
        while (k <= wholeSteps) {
            last = director.evaluateAt(k * quantumSeconds)
            k++
        }
        val remainder = timeSeconds - wholeSteps * quantumSeconds
        if (remainder > SEEK_EPSILON_SECONDS) {
            last = director.evaluateAt(timeSeconds)
        }
        return checkNotNull(last) { "replay produced no frame" }
    }
}
