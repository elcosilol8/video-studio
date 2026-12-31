package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import kotlin.math.max
import kotlin.math.min

/**
 * Adaptive concurrency (AIMD) and circuit breaking for downstream
 * resources (encoder processes, storage, network): additive increase on
 * success, multiplicative decrease on failure/latency spikes. Keeps the
 * factory at the edge of capacity without tipping into swap or thrash —
 * the dynamic counterpart of static reservations.
 */
class AdaptiveConcurrency(
    private val minLimit: Int,
    private val maxLimit: Int,
    initialLimit: Int,
    private val latencyThresholdMillis: Long,
) {
    init {
        require(minLimit >= 1 && maxLimit >= minLimit)
        require(initialLimit in minLimit..maxLimit)
        require(latencyThresholdMillis > 0)
    }

    private var limit: Double = initialLimit.toDouble()
    private var inFlight: Int = 0
    private var successes: Long = 0
    private var failures: Long = 0
    private var rejections: Long = 0

    fun currentLimit(): Int = limit.toInt().coerceIn(minLimit, maxLimit)

    fun inFlight(): Int = inFlight

    /** Try to enter; false means caller must queue/backpressure. */
    fun tryAcquire(): Boolean {
        if (inFlight >= currentLimit()) {
            rejections++
            return false
        }
        inFlight++
        return true
    }

    fun onSuccess(latencyMillis: Long) {
        check(inFlight > 0) { "onSuccess without acquire" }
        inFlight--
        successes++
        if (latencyMillis <= latencyThresholdMillis) {
            // Additive increase: +1/limit per success (~+1 per window).
            limit = min(maxLimit.toDouble(), limit + 1.0 / limit)
        } else {
            // Latency spike: gentle decrease.
            limit = max(minLimit.toDouble(), limit * 0.95)
        }
    }

    fun onFailure() {
        check(inFlight > 0) { "onFailure without acquire" }
        inFlight--
        failures++
        // Multiplicative decrease.
        limit = max(minLimit.toDouble(), limit * 0.5)
    }

    data class Stats(
        val limit: Int,
        val inFlight: Int,
        val successes: Long,
        val failures: Long,
        val rejections: Long,
    )

    fun stats(): Stats = Stats(currentLimit(), inFlight, successes, failures, rejections)
}

enum class CircuitState { CLOSED, OPEN, HALF_OPEN }

/**
 * Circuit breaker over logical time: opens after consecutive failures,
 * half-opens after cooldown to probe recovery with a single call.
 */
class CircuitBreaker(
    private val failureThreshold: Int,
    private val cooldownMillis: Long,
    private val halfOpenSuccessesNeeded: Int = 1,
) {
    init {
        require(failureThreshold >= 1 && cooldownMillis > 0 && halfOpenSuccessesNeeded >= 1)
    }

    private var state: CircuitState = CircuitState.CLOSED
    private var consecutiveFailures: Int = 0
    private var openedAt: LogicalTime? = null
    private var halfOpenSuccesses: Int = 0
    private var halfOpenInFlight: Boolean = false
    private var totalOpened: Long = 0

    fun state(now: LogicalTime): CircuitState {
        maybeHalfOpen(now)
        return state
    }

    fun allowRequest(now: LogicalTime): Boolean {
        maybeHalfOpen(now)
        return when (state) {
            CircuitState.CLOSED -> true
            CircuitState.OPEN -> false
            CircuitState.HALF_OPEN -> {
                if (halfOpenInFlight) {
                    false
                } else {
                    halfOpenInFlight = true
                    true
                }
            }
        }
    }

    fun onSuccess(now: LogicalTime) {
        when (state) {
            CircuitState.CLOSED -> consecutiveFailures = 0
            CircuitState.HALF_OPEN -> {
                halfOpenInFlight = false
                halfOpenSuccesses++
                if (halfOpenSuccesses >= halfOpenSuccessesNeeded) {
                    state = CircuitState.CLOSED
                    consecutiveFailures = 0
                    halfOpenSuccesses = 0
                    openedAt = null
                }
            }
            CircuitState.OPEN -> Unit
        }
    }

    fun onFailure(now: LogicalTime) {
        when (state) {
            CircuitState.CLOSED -> {
                consecutiveFailures++
                if (consecutiveFailures >= failureThreshold) open(now)
            }
            CircuitState.HALF_OPEN -> {
                halfOpenInFlight = false
                halfOpenSuccesses = 0
                open(now)
            }
            CircuitState.OPEN -> Unit
        }
    }

    private fun open(now: LogicalTime) {
        state = CircuitState.OPEN
        openedAt = now
        totalOpened++
    }

    private fun maybeHalfOpen(now: LogicalTime) {
        val opened = openedAt
        if (state == CircuitState.OPEN && opened != null && now - opened >= cooldownMillis) {
            state = CircuitState.HALF_OPEN
            halfOpenSuccesses = 0
            halfOpenInFlight = false
        }
    }

    fun timesOpened(): Long = totalOpened

    fun consecutiveFailures(): Int = consecutiveFailures

    fun millisUntilHalfOpen(now: LogicalTime): Long {
        val opened = openedAt ?: return 0
        if (state != CircuitState.OPEN) return 0
        return max(0L, cooldownMillis - (now - opened))
    }
}
