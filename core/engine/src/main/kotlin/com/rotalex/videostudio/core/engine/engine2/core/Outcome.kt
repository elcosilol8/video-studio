package com.rotalex.videostudio.core.engine.engine2.core

/**
 * Explicit outcome type for engine operations. The strict engine never hides
 * failure behind a fallback: every rejection carries a typed, inspectable
 * reason so callers (CLI, MCP, web) can surface it verbatim.
 */
sealed interface Outcome<out T> {
    data class Ok<out T>(
        val value: T,
    ) : Outcome<T>

    data class Err(
        val error: EngineError,
    ) : Outcome<Nothing>

    val isOk: Boolean get() = this is Ok

    fun valueOrNull(): T? = (this as? Ok)?.value

    fun errorOrNull(): EngineError? = (this as? Err)?.error

    fun <R> map(transform: (T) -> R): Outcome<R> =
        when (this) {
            is Ok -> Ok(transform(value))
            is Err -> this
        }

    fun <R> flatMap(transform: (T) -> Outcome<R>): Outcome<R> =
        when (this) {
            is Ok -> transform(value)
            is Err -> this
        }

    companion object {
        fun <T> ok(value: T): Outcome<T> = Ok(value)

        fun <T> err(error: EngineError): Outcome<T> = Err(error)
    }
}

/** Recover from an error with a fallback value. Extension (not a member)
 *  so Err : Outcome<Nothing> does not create a broken bridge cast. */
fun <T> Outcome<T>.recover(fallback: (EngineError) -> T): T =
    when (this) {
        is Outcome.Ok -> value
        is Outcome.Err -> fallback(error)
    }

sealed class EngineError(
    val code: String,
    val message: String,
    val detail: Map<String, String> = emptyMap(),
) {
    override fun toString(): String =
        if (detail.isEmpty()) {
            "$code: $message"
        } else {
            "$code: $message " + detail.entries.joinToString(" ") { "${it.key}=${it.value}" }
        }

    /** Canonical single-line rendering for logs and reports. */
    fun canonical(): String {
        val w = CanonicalWriter().field("code", code).field("msg", message)
        detail.toSortedMap().forEach { (k, v) -> w.field("d_" + k, v) }
        return w.build()
    }
}

class InvalidInput(
    field: String,
    reason: String,
) : EngineError("invalid_input", "invalid $field: $reason", mapOf("field" to field))

class LegacyKeyRejected(
    keyPreview: String,
    reason: String,
) : EngineError(
        "legacy_key_rejected",
        "legacy CAS key rejected (no fallback): $reason",
        mapOf("key" to keyPreview.take(80)),
    )

class CasMiss(
    key: String,
) : EngineError("cas_miss", "content not present in CAS", mapOf("key" to key.take(80)))

class CasCorrupt(
    key: String,
    expected: String,
    actual: String,
) : EngineError(
        "cas_corrupt",
        "CAS entry failed integrity check",
        mapOf("key" to key.take(80), "expected" to expected.take(16), "actual" to actual.take(16)),
    )

class QuotaExceeded(
    account: String,
    resource: String,
    requested: Long,
    available: Long,
) : EngineError(
        "quota_exceeded",
        "quota exceeded for $resource",
        mapOf(
            "account" to account,
            "resource" to resource,
            "requested" to requested.toString(),
            "available" to available.toString(),
        ),
    )

class CapacityExceeded(
    resource: String,
    requested: Long,
    capacity: Long,
) : EngineError(
        "capacity_exceeded",
        "capacity exceeded for $resource",
        mapOf("resource" to resource, "requested" to requested.toString(), "capacity" to capacity.toString()),
    )

class ReservationExpired(
    id: String,
    expiredAt: Long,
    now: Long,
) : EngineError(
        "reservation_expired",
        "reservation lease expired",
        mapOf("id" to id, "expired_at" to expiredAt.toString(), "now" to now.toString()),
    )

class UnknownEntity(
    kind: String,
    id: String,
) : EngineError("unknown_entity", "unknown $kind", mapOf("kind" to kind, "id" to id))

class StateConflict(
    entity: String,
    expected: String,
    actual: String,
) : EngineError(
        "state_conflict",
        "state conflict on $entity",
        mapOf("entity" to entity, "expected" to expected, "actual" to actual),
    )

class MeasurementInvalid(
    reason: String,
    detail: Map<String, String> = emptyMap(),
) : EngineError("measurement_invalid", reason, detail)

class GateRejected(
    gate: String,
    reason: String,
    detail: Map<String, String> = emptyMap(),
) : EngineError("gate_rejected", "$gate gate rejected: $reason", detail + ("gate" to gate))

class BackpressureRejected(
    queue: String,
    depth: Int,
    limit: Int,
) : EngineError(
        "backpressure",
        "queue $queue is full",
        mapOf("queue" to queue, "depth" to depth.toString(), "limit" to limit.toString()),
    )

/** Collects validation problems instead of failing on the first one. */
class Validator {
    private val problems = mutableListOf<String>()

    fun check(
        condition: Boolean,
        problem: String,
    ): Validator {
        if (!condition) problems += problem
        return this
    }

    fun checkRange(
        field: String,
        value: Long,
        min: Long,
        max: Long,
    ): Validator = check(value in min..max, "$field=$value outside [$min,$max]")

    fun checkNonBlank(
        field: String,
        value: String,
    ): Validator = check(value.isNotBlank(), "$field must not be blank")

    fun checkPattern(
        field: String,
        value: String,
        pattern: Regex,
    ): Validator = check(pattern.matches(value), "$field='$value' does not match ${pattern.pattern}")

    val isValid: Boolean get() = problems.isEmpty()

    fun problems(): List<String> = problems.toList()

    fun <T> outcome(value: () -> T): Outcome<T> =
        if (isValid) {
            Outcome.ok(value())
        } else {
            Outcome.err(InvalidInput("validation", problems.joinToString("; ")))
        }
}

object Ids {
    private val slugPattern = Regex("[a-z0-9][a-z0-9._-]{0,63}")

    fun isSlug(value: String): Boolean = slugPattern.matches(value)

    /** Deterministic id from content: prefix + first 16 hex of SHA-256. */
    fun contentId(
        prefix: String,
        canonical: String,
    ): String = prefix + "-" + Hashing.sha256Hex(canonical).substring(0, 16)

    /** Sequential id with zero padding, sortable as text. */
    fun sequential(
        prefix: String,
        sequence: Long,
        width: Int = 8,
    ): String {
        require(sequence >= 0)
        return prefix + "-" + sequence.toString().padStart(width, '0')
    }
}
