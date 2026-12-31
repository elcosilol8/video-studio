package com.rotalex.videostudio.core.engine.distributed

/**
 * Idempotent retries (idea 75): a retried segment encode/upload must be
 * safe to repeat. Idempotency keys derive from the segment key + operation,
 * a dedup ledger records completed operations, and backoff is exponential
 * with deterministic jitter (seeded by the key, so tests and replays agree
 * and workers do not synchronize their retries into a thundering herd).
 */

/** Retry policy. */
public data class RetryPolicy(
    public val maxAttempts: Int = 5,
    public val baseDelayMillis: Long = 250L,
    public val maxDelayMillis: Long = 30_000L,
    public val multiplier: Double = 2.0,
    public val jitterFraction: Double = 0.25,
) {
    init {
        require(maxAttempts > 0) { "maxAttempts must be positive" }
        require(baseDelayMillis > 0L) { "baseDelayMillis must be positive" }
        require(maxDelayMillis >= baseDelayMillis) { "maxDelayMillis below base" }
        require(multiplier >= 1.0) { "multiplier must be at least 1" }
        require(jitterFraction in 0.0..1.0) { "jitterFraction must be in [0,1]" }
    }
}

/** Whether an error is worth retrying. */
public enum class ErrorClass {
    /** Network blip, worker restart, CAS 5xx: retry. */
    TRANSIENT,

    /** Bad input, wrong key, validation failure: never retry as-is. */
    PERMANENT,

    /** Lease lost / fencing: retry only via a fresh lease. */
    LEASE_LOST,
}

/** Pure retry arithmetic. */
public object IdempotentRetry {
    /**
     * Delay before attempt [attempt] (1-based retry number), with
     * deterministic jitter seeded by [idempotencyKey].
     */
    public fun delayMillis(
        policy: RetryPolicy,
        attempt: Int,
        idempotencyKey: String,
    ): Long {
        require(attempt >= 1) { "attempt is 1-based" }
        require(idempotencyKey.isNotBlank()) { "idempotencyKey required" }
        val exponential = policy.baseDelayMillis * Math.pow(policy.multiplier, (attempt - 1).toDouble())
        val capped = minOf(exponential, policy.maxDelayMillis.toDouble())
        val jitterUnit = deterministicUnit(idempotencyKey, attempt)
        val jitter = capped * policy.jitterFraction * (jitterUnit * 2.0 - 1.0)
        return (capped + jitter).toLong().coerceAtLeast(1L)
    }

    /** True when another attempt is allowed after [attemptsSpent]. */
    public fun shouldRetry(
        policy: RetryPolicy,
        attemptsSpent: Int,
        errorClass: ErrorClass,
    ): Boolean = errorClass == ErrorClass.TRANSIENT && attemptsSpent < policy.maxAttempts

    /** Idempotency key for one operation on one segment object. */
    public fun idempotencyKey(
        operation: String,
        segmentKeyText: String,
    ): String {
        require(operation.isNotBlank() && segmentKeyText.isNotBlank()) { "operation and segment key required" }
        return operation + ":" + segmentKeyText
    }

    /**
     * Deterministic pseudo-random unit in [0,1) from a string seed.
     * FNV-1a based: stable across processes and Kotlin versions, unlike
     * hashCode-based schemes that invite accidental dependence.
     */
    public fun deterministicUnit(
        seed: String,
        salt: Int,
    ): Double {
        var hash = -3750763034362895579L // FNV-1a 64 offset basis
        val prime = 1099511628211L
        for (byte in seed.encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xffL)
            hash *= prime
        }
        hash = hash xor salt.toLong()
        hash *= prime
        val positive = hash and Long.MAX_VALUE
        return (positive % 1_000_000L) / 1_000_000.0
    }

    /** Total worst-case retry delay across all attempts, for budget checks. */
    public fun totalDelayBudgetMillis(
        policy: RetryPolicy,
        idempotencyKey: String,
    ): Long = (1 until policy.maxAttempts).sumOf { delayMillis(policy, it, idempotencyKey) }
}

/** Record of one completed idempotent operation. */
public data class LedgerEntry(
    public val idempotencyKey: String,
    public val resultDigestHex: String,
    public val completedAt: LamportTimestamp,
    public val workerId: String,
)

/**
 * Dedup ledger: first completion wins; a duplicate presenting the same
 * result is a no-op success, a duplicate presenting a different result is
 * an integrity conflict that must surface, never overwrite.
 */
public class DedupLedger {
    private val entries = mutableMapOf<String, LedgerEntry>()

    /** Outcome of recording a completion. */
    public sealed interface RecordResult {
        /** First completion recorded. */
        public data class Recorded(
            public val entry: LedgerEntry,
        ) : RecordResult

        /** Duplicate with identical result: idempotent no-op. */
        public data class DuplicateIdentical(
            public val entry: LedgerEntry,
        ) : RecordResult

        /** Duplicate with different result: conflict, original kept. */
        public data class Conflict(
            public val existing: LedgerEntry,
            public val presentedDigestHex: String,
        ) : RecordResult
    }

    /** Records a completion under its idempotency key. */
    public fun record(entry: LedgerEntry): RecordResult {
        val existing = entries[entry.idempotencyKey]
        if (existing == null) {
            entries[entry.idempotencyKey] = entry
            return RecordResult.Recorded(entry)
        }
        return if (existing.resultDigestHex == entry.resultDigestHex) {
            RecordResult.DuplicateIdentical(existing)
        } else {
            RecordResult.Conflict(existing, entry.resultDigestHex)
        }
    }

    /** True when the operation already completed. */
    public fun contains(idempotencyKey: String): Boolean = entries.containsKey(idempotencyKey)

    /** Recorded entry, null when absent. */
    public fun entry(idempotencyKey: String): LedgerEntry? = entries[idempotencyKey]

    /** Number of recorded operations. */
    public fun size(): Int = entries.size
}
