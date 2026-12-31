package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * Cross-account fairness for the factory scheduler.
 *
 * Weighted fair queuing over virtual time: each account accumulates
 * virtual service proportional to work done divided by its weight, and the
 * scheduler always prefers the account with the least virtual service.
 * A heavy account therefore cannot starve others, and a paid/heavier
 * weight account proportionally gets more throughput — deterministically,
 * with no wall-clock dependence.
 */

data class AccountWeight(
    val account: AccountId,
    val weight: Double,
) {
    init {
        require(weight > 0.0 && weight.isFinite())
    }
}

class FairnessTracker(
    defaultWeight: Double = 1.0,
) {
    init {
        require(defaultWeight > 0.0)
    }

    private val weights = mutableMapOf<String, Double>()
    private val virtualService = mutableMapOf<String, Double>()
    private val workDone = mutableMapOf<String, Double>()
    private val jobsCompleted = mutableMapOf<String, Long>()
    private val defaultW = defaultWeight
    private var virtualTime: Double = 0.0

    fun setWeight(
        account: AccountId,
        weight: Double,
    ) {
        require(weight > 0.0 && weight.isFinite())
        weights[account.value] = weight
        // Registering an account makes it known from now: its virtual
        // service starts at the current virtual time baseline (0 for a
        // fresh tracker), not at whatever virtual time later becomes.
        if (account.value !in virtualService) {
            virtualService[account.value] = virtualTime
        }
    }

    fun weightOf(account: AccountId): Double = weights[account.value] ?: defaultW

    fun virtualServiceOf(account: AccountId): Double = virtualService[account.value] ?: 0.0

    fun workDoneBy(account: AccountId): Double = workDone[account.value] ?: 0.0

    fun jobsCompletedBy(account: AccountId): Long = jobsCompleted[account.value] ?: 0L

    /**
     * Record completed work. Virtual service advances by work/weight; the
     * global virtual time tracks the minimum over known accounts so a new
     * account starts at current virtual time instead of monopolizing the
     * scheduler with a zero balance.
     */
    fun recordWork(
        account: AccountId,
        workUnits: Double,
    ) {
        require(workUnits >= 0.0 && workUnits.isFinite())
        val current = virtualService[account.value] ?: virtualTime
        virtualService[account.value] = current + workUnits / weightOf(account)
        workDone[account.value] = (workDone[account.value] ?: 0.0) + workUnits
        jobsCompleted[account.value] = (jobsCompleted[account.value] ?: 0L) + 1
        virtualTime = virtualService.values.minOrNull() ?: virtualTime
    }

    /** Virtual finish tag if [workUnits] were scheduled for [account] now. */
    fun virtualFinish(
        account: AccountId,
        workUnits: Double,
    ): Double {
        val start = maxOf(virtualService[account.value] ?: virtualTime, virtualTime)
        return start + workUnits / weightOf(account)
    }

    /**
     * Order pending items fairly: by virtual finish tag, then by the
     * caller's sequence (stable, deterministic). Items are not mutated;
     * accounting happens when work completes via [recordWork].
     */
    fun <T> orderFairly(
        items: List<T>,
        accountOf: (T) -> AccountId,
        workOf: (T) -> Double,
        sequenceOf: (T) -> Long,
    ): List<T> {
        // Simulate virtual service so consecutive items of one account are
        // charged against each other, not all against the same start tag.
        val simulated = HashMap(virtualService)
        val tagged =
            items.map { item ->
                val account = accountOf(item)
                val start = maxOf(simulated[account.value] ?: virtualTime, virtualTime)
                val finish = start + workOf(item) / weightOf(account)
                simulated[account.value] = finish
                item to finish
            }
        return tagged
            .sortedWith(
                compareBy<Pair<T, Double>> { it.second }
                    .thenBy { workDoneBy(accountOf(it.first)) }
                    .thenBy { sequenceOf(it.first) },
            ).map { it.first }
    }

    /** Share of total work per account, for quota/report surfaces. */
    fun workShares(): Map<String, Double> {
        val total = workDone.values.sum()
        if (total == 0.0) return emptyMap()
        return workDone.mapValues { it.value / total }.toSortedMap()
    }

    /**
     * Fairness deviation: max/min ratio of normalized service among
     * accounts that did work. 1.0 is perfectly fair.
     */
    fun deviation(): Double {
        val active = virtualService.values.filter { it > 0.0 }
        if (active.size < 2) return 1.0
        val min = active.min()
        val max = active.max()
        return if (min <= 0.0) Double.POSITIVE_INFINITY else max / min
    }

    fun render(): String =
        buildString {
            appendLine("fairness virtualTime=${"%.2f".format(virtualTime)} deviation=${"%.3f".format(deviation())}")
            val accounts = (virtualService.keys + workDone.keys).sorted()
            for (account in accounts) {
                appendLine(
                    "  $account weight=${weightOf(AccountId(account))} " +
                        "virtual=${"%.2f".format(virtualService[account] ?: 0.0)} " +
                        "work=${"%.1f".format(workDone[account] ?: 0.0)} " +
                        "jobs=${jobsCompleted[account] ?: 0}",
                )
            }
        }
}

/**
 * Token bucket rate limiter per account (renders/minute style quotas).
 * Refill is a pure function of logical time.
 */
class TokenBucket(
    private val capacity: Double,
    private val refillPerMillis: Double,
    startAt: LogicalTime,
) {
    init {
        require(capacity > 0.0)
        require(refillPerMillis >= 0.0)
    }

    private var tokens: Double = capacity
    private var lastRefill: LogicalTime = startAt

    private fun refill(now: LogicalTime) {
        if (now > lastRefill) {
            tokens = minOf(capacity, tokens + (now - lastRefill) * refillPerMillis)
            lastRefill = now
        }
    }

    fun available(now: LogicalTime): Double {
        refill(now)
        return tokens
    }

    fun tryAcquire(
        cost: Double,
        now: LogicalTime,
    ): Boolean {
        require(cost >= 0.0)
        refill(now)
        if (tokens < cost) return false
        tokens -= cost
        return true
    }

    /** Milliseconds until [cost] tokens are available; 0 if already available. */
    fun millisUntil(
        cost: Double,
        now: LogicalTime,
    ): Long {
        refill(now)
        if (tokens >= cost) return 0L
        if (refillPerMillis == 0.0) return Long.MAX_VALUE
        return kotlin.math.ceil((cost - tokens) / refillPerMillis).toLong()
    }
}

class AccountRateLimiter(
    private val capacity: Double,
    private val refillPerMillis: Double,
    private val perAccountCapacity: Map<String, Double> = emptyMap(),
) {
    private val buckets = mutableMapOf<String, TokenBucket>()

    private fun bucket(
        account: AccountId,
        now: LogicalTime,
    ): TokenBucket =
        buckets.getOrPut(account.value) {
            TokenBucket(perAccountCapacity[account.value] ?: capacity, refillPerMillis, now)
        }

    fun tryAcquire(
        account: AccountId,
        cost: Double,
        now: LogicalTime,
    ): Boolean = bucket(account, now).tryAcquire(cost, now)

    fun millisUntil(
        account: AccountId,
        cost: Double,
        now: LogicalTime,
    ): Long = bucket(account, now).millisUntil(cost, now)

    fun available(
        account: AccountId,
        now: LogicalTime,
    ): Double = bucket(account, now).available(now)
}
