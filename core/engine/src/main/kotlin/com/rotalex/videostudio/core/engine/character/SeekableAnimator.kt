package com.rotalex.videostudio.core.engine.character

/**
 * Seek-pure animator (number 64 wiring).
 *
 * [AnimatorStateMachine] is driven by imperative `goTo` calls, so the pose
 * at time t depends on the caller's history: seeking backwards, rendering
 * chunks in parallel, or evaluating frames out of order cannot reproduce a
 * linear render. [SeekableAnimator] declares the same transitions as data
 * ([AnimatorEvent] list) and [sample] is a pure function of t: it rebuilds
 * the machine, applies every event at or before t in declaration order,
 * and samples. Equal t always gives an equal pose, in any call order.
 */
data class AnimatorEvent(
    val atSeconds: Double,
    val state: String,
    val fadeSeconds: Double = 0.25,
) {
    init {
        require(atSeconds >= 0.0) { "event time must be >= 0: $atSeconds" }
        require(fadeSeconds >= 0.0) { "fade must be >= 0: $fadeSeconds" }
    }
}

class SeekableAnimator(
    states: Map<String, PoseClip>,
    private val initial: String,
    private val speeds: Map<String, Double> = emptyMap(),
    events: List<AnimatorEvent> = emptyList(),
) {
    private val states: Map<String, PoseClip> = states.toMap()
    private val events: List<AnimatorEvent> = events.sortedBy { it.atSeconds }

    init {
        require(initial in this.states) { "estado inicial inexistente: $initial" }
        for (event in this.events) {
            require(event.state in this.states) { "estado inexistente: ${event.state}" }
        }
        for ((state, speed) in speeds) {
            require(state in this.states) { "velocidad para estado inexistente: $state" }
            require(speed > 0.0) { "velocidad debe ser positiva: $state=$speed" }
        }
    }

    /** State in effect at [tSeconds] (last event at or before t, else initial). */
    fun stateAt(tSeconds: Double): String {
        var current = initial
        for (event in events) {
            if (event.atSeconds <= tSeconds) current = event.state else break
        }
        return current
    }

    /** Pure pose sample: same t, same pose, regardless of call history. */
    fun sample(tSeconds: Double): Pose {
        val machine = AnimatorStateMachine(states, initial, speeds)
        for (event in events) {
            if (event.atSeconds > tSeconds) break
            machine.goTo(event.state, event.atSeconds, event.fadeSeconds)
        }
        return machine.sample(tSeconds)
    }

    /** True while a crossfade declared in [events] is active at [tSeconds]. */
    fun isTransitioning(tSeconds: Double): Boolean =
        events.any {
            tSeconds >= it.atSeconds && tSeconds < it.atSeconds + it.fadeSeconds
        }
}
