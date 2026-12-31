package com.rotalex.videostudio.core.engine.mcp2

/**
 * Quotas, rate limits and cost accounting.
 *
 * Three distinct mechanisms that are often conflated:
 *  - Rate limit (token bucket per principal): stops call floods, refills
 *    continuously, retryable after a computed wait.
 *  - Quota (budget per account/principal over a window): stops runaway cost,
 *    resets at window boundaries, checked with the operation's cost model
 *    before execution and settled with actual cost after.
 *  - Cost ledger: append-only record of what each call cost, so a dry-run
 *    estimate can be compared with reality and budgets tuned from data.
 *
 * All time is passed in; buckets refill lazily from elapsed time.
 */
data class TokenBucket(
    val capacity: Long,
    val refillPerSecond: Double,
    private var tokens: Double = capacity.toDouble(),
    private var lastRefillMs: Long = 0,
) {
    init {
        require(capacity > 0 && refillPerSecond > 0) { "bucket capacity and refill must be positive" }
    }

    private fun refill(nowMs: Long) {
        if (nowMs <= lastRefillMs) return
        val elapsedSeconds = (nowMs - lastRefillMs) / 1_000.0
        tokens = minOf(capacity.toDouble(), tokens + elapsedSeconds * refillPerSecond)
        lastRefillMs = nowMs
    }

    fun available(nowMs: Long): Long {
        refill(nowMs)
        return tokens.toLong()
    }

    /** Attempts to take [cost] tokens; on failure reports the wait needed. */
    fun tryTake(
        cost: Long,
        nowMs: Long,
    ): TakeResult {
        require(cost >= 0) { "cost must not be negative" }
        refill(nowMs)
        if (tokens >= cost) {
            tokens -= cost
            return TakeResult.Granted(tokens.toLong())
        }
        val deficit = cost - tokens
        val waitMs = (deficit / refillPerSecond * 1_000).toLong() + 1
        return TakeResult.Denied(waitMs, tokens.toLong())
    }

    sealed interface TakeResult {
        data class Granted(
            val remaining: Long,
        ) : TakeResult

        data class Denied(
            val retryAfterMs: Long,
            val remaining: Long,
        ) : TakeResult
    }
}

enum class QuotaScope(
    val label: String,
) {
    RENDER_UNITS("render_units"),
    PUBLISHES("publishes"),
    STORAGE_BYTES("storage_bytes"),
    TOOL_CALLS("tool_calls"),
    COST_UNITS("cost_units"),
}

data class QuotaLimit(
    val scope: QuotaScope,
    val limit: Long,
    val windowMs: Long,
) {
    init {
        require(limit >= 0 && windowMs > 0) { "invalid quota limit" }
    }
}

data class QuotaUsage(
    val scope: QuotaScope,
    val used: Long,
    val limit: Long,
    val windowStartMs: Long,
    val windowEndMs: Long,
) {
    val remaining: Long get() = maxOf(0, limit - used)
    val fractionUsed: Double get() = if (limit == 0L) 1.0 else used.toDouble() / limit

    fun toJson(nowMs: Long): JsonObject =
        jObj(
            "scope" to jStr(scope.label),
            "used" to jNum(used),
            "limit" to jNum(limit),
            "remaining" to jNum(remaining),
            "fractionUsed" to jNum(fractionUsed),
            "windowEndMs" to jNum(windowEndMs),
            "resetsInMs" to jNum(maxOf(0, windowEndMs - nowMs)),
        )
}

/**
 * Fixed-window quotas keyed by (account, principal-or-null, scope). A null
 * principal is the account-wide budget; per-principal budgets layer under it,
 * so one runaway agent cannot starve the account and the account cap still
 * bounds the sum.
 */
class QuotaManager(
    limits: List<QuotaLimit>,
) {
    private val limitsByScope: Map<QuotaScope, QuotaLimit> = limits.associateBy { it.scope }

    private data class Key(
        val accountId: String,
        val principalId: String?,
        val scope: QuotaScope,
    )

    private data class Window(
        var startMs: Long,
        var used: Long,
    )

    // Windows are kept per aligned start so querying a later window does not
    // destroy the previous one (usage/refund for an earlier instant must
    // still see it). Only the current and previous windows are retained.
    private val windows = HashMap<Key, HashMap<Long, Window>>()

    private fun windowFor(
        key: Key,
        limit: QuotaLimit,
        nowMs: Long,
    ): Window {
        val alignedStart = nowMs - (nowMs % limit.windowMs)
        val byStart = windows.getOrPut(key) { HashMap() }
        byStart.keys.removeAll { it < alignedStart - limit.windowMs }
        return byStart.getOrPut(alignedStart) { Window(alignedStart, 0) }
    }

    fun usage(
        accountId: String,
        principalId: String?,
        scope: QuotaScope,
        nowMs: Long,
    ): QuotaUsage? {
        val limit = limitsByScope[scope] ?: return null
        val window = windowFor(Key(accountId, principalId, scope), limit, nowMs)
        return QuotaUsage(scope, window.used, limit.limit, window.startMs, window.startMs + limit.windowMs)
    }

    fun allUsage(
        accountId: String,
        principalId: String?,
        nowMs: Long,
    ): List<QuotaUsage> = QuotaScope.entries.mapNotNull { usage(accountId, principalId, it, nowMs) }

    /**
     * Checks (without consuming) whether [amount] fits both the account and
     * principal budgets for [scope]. Returns the binding failure, if any.
     */
    fun check(
        accountId: String,
        principalId: String,
        scope: QuotaScope,
        amount: Long,
        nowMs: Long,
    ): Outcome<Unit> {
        val limit = limitsByScope[scope] ?: return Outcome.ok(Unit)
        for (principal in listOf<String?>(null, principalId)) {
            val window = windowFor(Key(accountId, principal, scope), limit, nowMs)
            if (window.used + amount > limit.limit) {
                val retryAfter = window.startMs + limit.windowMs - nowMs
                return Outcome.err(
                    McpFailure.quotaExceeded(
                        scope = scope.label + if (principal == null) " (account)" else " (principal)",
                        limit = limit.limit,
                        used = window.used,
                        retryAfterMs = retryAfter,
                    ),
                )
            }
        }
        return Outcome.ok(Unit)
    }

    /** Consumes after a successful check; returns usage snapshots. */
    fun consume(
        accountId: String,
        principalId: String,
        scope: QuotaScope,
        amount: Long,
        nowMs: Long,
    ): List<QuotaUsage> {
        val limit = limitsByScope[scope] ?: return emptyList()
        val result = ArrayList<QuotaUsage>()
        for (principal in listOf<String?>(null, principalId)) {
            val window = windowFor(Key(accountId, principal, scope), limit, nowMs)
            window.used += amount
            result.add(QuotaUsage(scope, window.used, limit.limit, window.startMs, window.startMs + limit.windowMs))
        }
        return result
    }

    /** Refunds a reservation when execution fails before doing the work. */
    fun refund(
        accountId: String,
        principalId: String,
        scope: QuotaScope,
        amount: Long,
        nowMs: Long,
    ) {
        val limit = limitsByScope[scope] ?: return
        for (principal in listOf<String?>(null, principalId)) {
            val window = windowFor(Key(accountId, principal, scope), limit, nowMs)
            window.used = maxOf(0, window.used - amount)
        }
    }

    companion object {
        /** Sensible defaults for a creator account; plans override these. */
        fun creatorDefaults(): QuotaManager =
            QuotaManager(
                listOf(
                    QuotaLimit(QuotaScope.COST_UNITS, limit = 100_000, windowMs = 24 * 60 * 60 * 1_000L),
                    QuotaLimit(QuotaScope.RENDER_UNITS, limit = 50_000, windowMs = 24 * 60 * 60 * 1_000L),
                    QuotaLimit(QuotaScope.PUBLISHES, limit = 30, windowMs = 24 * 60 * 60 * 1_000L),
                    QuotaLimit(QuotaScope.TOOL_CALLS, limit = 5_000, windowMs = 60 * 60 * 1_000L),
                    QuotaLimit(QuotaScope.STORAGE_BYTES, limit = 20L * 1024 * 1024 * 1024, windowMs = 365L * 24 * 60 * 60 * 1_000),
                ),
            )
    }
}

/** Per-principal rate limiting with separate buckets for reads and writes. */
class RateLimiter(
    private val readBucket: () -> TokenBucket = { TokenBucket(capacity = 120, refillPerSecond = 10.0) },
    private val writeBucket: () -> TokenBucket = { TokenBucket(capacity = 30, refillPerSecond = 2.0) },
) {
    private val buckets = HashMap<String, Pair<TokenBucket, TokenBucket>>()

    fun check(
        principalId: String,
        tier: RiskTier,
        nowMs: Long,
    ): Outcome<Unit> {
        val (reads, writes) = buckets.getOrPut(principalId) { readBucket() to writeBucket() }
        val bucket = if (tier == RiskTier.READ) reads else writes
        return when (val result = bucket.tryTake(1, nowMs)) {
            is TokenBucket.TakeResult.Granted -> Outcome.ok(Unit)
            is TokenBucket.TakeResult.Denied ->
                Outcome.err(
                    McpFailure(
                        kind = ErrorKind.RATE_LIMITED,
                        code = "rate_limited",
                        message = "too many ${if (tier == RiskTier.READ) "read" else "write"} calls; slow down",
                        retryAfterMs = result.retryAfterMs,
                        hint = "Wait retryAfterMs, then continue; batch list calls instead of polling tightly.",
                    ),
                )
        }
    }
}

data class CostEntry(
    val atMs: Long,
    val accountId: String,
    val principalId: String,
    val toolName: String,
    val estimatedUnits: Long,
    val actualUnits: Long,
    val dryRun: Boolean,
)

/** Append-only cost ledger with estimate-vs-actual analysis. */
class CostLedger {
    private val entries = ArrayList<CostEntry>()

    fun record(entry: CostEntry) {
        entries.add(entry)
    }

    fun totalFor(
        accountId: String,
        fromMs: Long,
        toMs: Long,
        includeDryRuns: Boolean = false,
    ): Long =
        entries
            .filter {
                it.accountId == accountId && it.atMs in fromMs..toMs && (includeDryRuns || !it.dryRun)
            }.sumOf { it.actualUnits }

    fun byTool(
        accountId: String,
        fromMs: Long,
        toMs: Long,
    ): Map<String, Long> =
        entries
            .filter { it.accountId == accountId && it.atMs in fromMs..toMs && !it.dryRun }
            .groupBy { it.toolName }
            .mapValues { (_, own) -> own.sumOf { it.actualUnits } }
            .entries
            .sortedByDescending { it.value }
            .associate { it.key to it.value }

    fun byPrincipal(
        accountId: String,
        fromMs: Long,
        toMs: Long,
    ): Map<String, Long> =
        entries
            .filter { it.accountId == accountId && it.atMs in fromMs..toMs && !it.dryRun }
            .groupBy { it.principalId }
            .mapValues { (_, own) -> own.sumOf { it.actualUnits } }

    /**
     * Estimate accuracy per tool: mean ratio actual/estimated. Ratios far
     * from 1.0 mean the cost model needs tuning before quotas can be trusted.
     */
    fun estimateAccuracy(): Map<String, Double> =
        entries
            .filter { !it.dryRun && it.estimatedUnits > 0 }
            .groupBy { it.toolName }
            .mapValues { (_, own) ->
                own.sumOf { it.actualUnits }.toDouble() / own.sumOf { it.estimatedUnits }.toDouble()
            }

    fun entries(): List<CostEntry> = entries.toList()
}

/**
 * Idempotency store. A model that retries after a timeout must not create
 * two videos or publish twice: the same key + same arguments replay the
 * stored result; the same key + different arguments is a conflict that
 * surfaces the bug instead of guessing.
 */
class IdempotencyStore(
    private val ttlMs: Long = 24 * 60 * 60 * 1_000L,
) {
    data class StoredResult(
        val key: String,
        val toolName: String,
        val argumentsFingerprint: String,
        val result: JsonObject,
        val storedAtMs: Long,
    )

    private val byKey = LinkedHashMap<String, StoredResult>()

    sealed interface Lookup {
        data object Miss : Lookup

        data class Replay(
            val stored: StoredResult,
        ) : Lookup

        data class Conflict(
            val stored: StoredResult,
        ) : Lookup
    }

    fun lookup(
        accountId: String,
        principalId: String,
        key: String,
        toolName: String,
        arguments: JsonObject,
        nowMs: Long,
    ): Lookup {
        val scopedKey = "$accountId/$principalId/$key"
        val stored = byKey[scopedKey] ?: return Lookup.Miss
        if (nowMs - stored.storedAtMs > ttlMs) {
            byKey.remove(scopedKey)
            return Lookup.Miss
        }
        val fingerprint = Sha256.fingerprint(arguments)
        return if (stored.toolName == toolName && stored.argumentsFingerprint == fingerprint) {
            Lookup.Replay(stored)
        } else {
            Lookup.Conflict(stored)
        }
    }

    fun store(
        accountId: String,
        principalId: String,
        key: String,
        toolName: String,
        arguments: JsonObject,
        result: JsonObject,
        nowMs: Long,
    ) {
        val scopedKey = "$accountId/$principalId/$key"
        byKey[scopedKey] =
            StoredResult(
                key = key,
                toolName = toolName,
                argumentsFingerprint = Sha256.fingerprint(arguments),
                result = result,
                storedAtMs = nowMs,
            )
    }

    fun prune(nowMs: Long): Int {
        val expired = byKey.entries.filter { nowMs - it.value.storedAtMs > ttlMs }.map { it.key }
        expired.forEach { byKey.remove(it) }
        return expired.size
    }

    val size: Int get() = byKey.size

    companion object {
        /** Keys are caller-chosen; bound their shape so they are safe to log. */
        fun validateKey(key: String): Outcome<Unit> =
            if (key.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{7,127}"))) {
                Outcome.ok(Unit)
            } else {
                Outcome.err(
                    McpFailure.invalidParams(
                        "idempotency key must be 8-128 chars of [A-Za-z0-9._-], starting alphanumeric",
                    ),
                )
            }
    }
}
