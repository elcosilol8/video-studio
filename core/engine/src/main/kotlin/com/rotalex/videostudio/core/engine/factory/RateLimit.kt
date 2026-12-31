package com.rotalex.videostudio.core.engine.factory

/**
 * Deterministic token bucket. Refill is computed from elapsed time passed in
 * by the caller, never from a wall clock, so limiter behavior is testable
 * and replayable.
 */
class TokenBucket(
    val capacity: Int,
    val refillPerSecond: Double,
    initialTokens: Double = capacity.toDouble(),
    private var lastRefillEpochSec: Long = 0L,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
        require(refillPerSecond > 0) { "refill rate must be positive" }
        require(initialTokens in 0.0..capacity.toDouble()) { "initial tokens out of range" }
    }

    private var tokens: Double = initialTokens

    private fun refill(nowEpochSec: Long) {
        if (nowEpochSec <= lastRefillEpochSec) return
        val elapsed = nowEpochSec - lastRefillEpochSec
        tokens = minOf(capacity.toDouble(), tokens + elapsed * refillPerSecond)
        lastRefillEpochSec = nowEpochSec
    }

    fun available(nowEpochSec: Long): Double {
        refill(nowEpochSec)
        return tokens
    }

    data class Decision(
        val allowed: Boolean,
        val remaining: Double,
        val retryAfterSec: Long,
    )

    fun tryAcquire(
        cost: Int = 1,
        nowEpochSec: Long,
    ): Decision {
        require(cost > 0) { "cost must be positive" }
        refill(nowEpochSec)
        return if (tokens >= cost) {
            tokens -= cost
            Decision(true, tokens, 0L)
        } else {
            val deficit = cost - tokens
            val retryAfter = kotlin.math.ceil(deficit / refillPerSecond).toLong()
            Decision(false, tokens, maxOf(1L, retryAfter))
        }
    }

    fun reset(nowEpochSec: Long) {
        tokens = capacity.toDouble()
        lastRefillEpochSec = nowEpochSec
    }
}

/** Sliding-window limiter over explicit timestamps. */
class SlidingWindowLimiter(
    val maxEvents: Int,
    val windowSec: Long,
) {
    init {
        require(maxEvents > 0 && windowSec > 0) { "invalid window limiter" }
    }

    private val timestamps = ArrayDeque<Long>()

    private fun prune(nowEpochSec: Long) {
        while (timestamps.isNotEmpty() && timestamps.first() <= nowEpochSec - windowSec) {
            timestamps.removeFirst()
        }
    }

    fun tryAcquire(nowEpochSec: Long): Boolean {
        prune(nowEpochSec)
        if (timestamps.size >= maxEvents) return false
        timestamps.addLast(nowEpochSec)
        return true
    }

    fun count(nowEpochSec: Long): Int {
        prune(nowEpochSec)
        return timestamps.size
    }

    fun retryAfterSec(nowEpochSec: Long): Long {
        prune(nowEpochSec)
        if (timestamps.size < maxEvents) return 0L
        return maxOf(1L, timestamps.first() + windowSec - nowEpochSec)
    }
}

/** Keyed limiters: one bucket per account/user/api-key/action tuple. */
class RateLimiterRegistry(
    private val capacityFor: (String) -> Int,
    private val refillFor: (String) -> Double,
) {
    private val buckets = mutableMapOf<String, TokenBucket>()

    private fun bucket(key: String): TokenBucket =
        buckets.getOrPut(key) {
            TokenBucket(capacityFor(key), refillFor(key))
        }

    fun tryAcquire(
        key: String,
        cost: Int = 1,
        nowEpochSec: Long,
    ): TokenBucket.Decision = bucket(key).tryAcquire(cost, nowEpochSec)

    fun require(
        key: String,
        cost: Int = 1,
        nowEpochSec: Long,
    ) {
        val decision = tryAcquire(key, cost, nowEpochSec)
        if (!decision.allowed) {
            throw FactoryException(
                FactoryErrorCode.RATE_LIMITED,
                "rate limited for $key; retry in ${decision.retryAfterSec}s",
                mapOf("retryAfterSec" to decision.retryAfterSec.toString()),
            )
        }
    }

    fun activeKeys(): Set<String> = buckets.keys.toSet()

    fun evictIdle(nowEpochSec: Long): Int {
        val idle =
            buckets
                .filter { (_, bucket) ->
                    bucket.available(nowEpochSec) >= bucket.capacity
                }.keys
        idle.forEach { buckets.remove(it) }
        return idle.size
    }

    companion object {
        /** Plan-aware defaults: burst = 2x sustained per-minute allowance. */
        fun forPlan(plan: PlanDefinition): RateLimiterRegistry {
            val perMinute =
                when (plan.tier) {
                    PlanTier.FREE -> 60
                    PlanTier.CREATOR -> 300
                    PlanTier.STUDIO -> 1_200
                    PlanTier.AGENCY -> 3_000
                    PlanTier.ENTERPRISE -> 10_000
                    PlanTier.INTERNAL -> 60_000
                }
            return RateLimiterRegistry(
                capacityFor = { perMinute * 2 },
                refillFor = { perMinute / 60.0 },
            )
        }

        fun key(
            accountId: String,
            actorId: String,
            action: String,
        ): String = "$accountId|$actorId|$action"
    }
}

/** Exponential backoff schedule with seeded jitter, for retry guidance. */
object Backoff {
    fun delaySec(
        attempt: Int,
        baseSec: Long = 1,
        maxSec: Long = 300,
    ): Long {
        require(attempt >= 0) { "attempt must not be negative" }
        var delay = baseSec
        repeat(attempt) { delay = minOf(maxSec, delay * 2) }
        return minOf(maxSec, delay)
    }

    fun delayWithJitterSec(
        attempt: Int,
        rng: SeededRandom,
        baseSec: Long = 1,
    ): Long {
        val base = delaySec(attempt, baseSec)
        val jitter = (base * rng.nextDouble() * 0.5).toLong()
        return base + jitter
    }

    fun schedule(
        attempts: Int,
        baseSec: Long = 1,
    ): List<Long> = (0 until attempts).map { delaySec(it, baseSec) }
}
