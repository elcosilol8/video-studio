package com.rotalex.videostudio.core.engine.mcp2

/**
 * Error taxonomy for the MCP surface.
 *
 * Two channels exist in MCP and they must not be confused:
 *  - JSON-RPC protocol errors (malformed request, unknown method/tool,
 *    invalid params shape) — the client, not the model, handles these.
 *  - Tool execution errors (`isError: true` content) — the model sees these
 *    and can self-correct, so they must be precise, bounded and actionable.
 *
 * Every failure inside this package is an [McpFailure] carrying a stable
 * machine code, a retry classification and a human message. Codes are part of
 * the public contract for skills/recipes; renaming one is a breaking change.
 */
enum class ErrorKind(
    val jsonRpcCode: Int,
    val retryableByDefault: Boolean,
) {
    PARSE_ERROR(-32700, false),
    INVALID_REQUEST(-32600, false),
    METHOD_NOT_FOUND(-32601, false),
    INVALID_PARAMS(-32602, false),
    INTERNAL_ERROR(-32603, true),

    // Server-defined range (-32000..-32099) per JSON-RPC 2.0.
    UNAUTHENTICATED(-32001, false),
    PERMISSION_DENIED(-32002, false),
    APPROVAL_REQUIRED(-32003, false),
    NOT_FOUND(-32004, false),
    CONFLICT(-32005, false),
    VALIDATION_FAILED(-32006, false),
    QUOTA_EXCEEDED(-32007, true),
    RATE_LIMITED(-32008, true),
    PRECONDITION_FAILED(-32009, false),
    DRY_RUN_REQUIRED(-32010, false),
    IDEMPOTENCY_CONFLICT(-32011, false),
    CANCELLED(-32012, false),
    TIMEOUT(-32013, true),
    UPSTREAM_UNAVAILABLE(-32014, true),
    UNSUPPORTED(-32015, false),
    PAYLOAD_TOO_LARGE(-32016, false),
}

data class McpFailure(
    val kind: ErrorKind,
    val code: String,
    override val message: String,
    val details: JsonObject = JsonObject.EMPTY,
    val retryable: Boolean = kind.retryableByDefault,
    /** Suggested wait before retrying, when the failure is transient. */
    val retryAfterMs: Long? = null,
    /** What the caller should do next, phrased for a model reader. */
    val hint: String? = null,
) : Exception("$code: $message") {
    fun toJson(): JsonObject {
        val fields =
            linkedMapOf<String, JsonValue>(
                "code" to jStr(code),
                "kind" to jStr(kind.name.lowercase()),
                "message" to jStr(message),
                "retryable" to jBool(retryable),
            )
        retryAfterMs?.let { fields["retryAfterMs"] = jNum(it) }
        hint?.let { fields["hint"] = jStr(it) }
        if (details.fields.isNotEmpty()) fields["details"] = details
        return JsonObject(fields)
    }

    /** JSON-RPC error object. */
    fun toJsonRpcError(): JsonObject =
        jObj(
            "code" to jNum(kind.jsonRpcCode),
            "message" to jStr(message),
            "data" to toJson(),
        )

    companion object {
        fun validation(violations: List<SchemaViolation>): McpFailure =
            McpFailure(
                kind = ErrorKind.VALIDATION_FAILED,
                code = "validation_failed",
                message =
                    "arguments do not match the tool schema: " +
                        violations.take(5).joinToString("; ") { it.toString() },
                details =
                    jObj(
                        "violations" to
                            JsonArray(
                                violations.map {
                                    jObj(
                                        "pointer" to jStr(it.pointer),
                                        "keyword" to jStr(it.keyword),
                                        "message" to jStr(it.message),
                                    )
                                },
                            ),
                    ),
                hint = "Fix every listed field and call again; do not retry unchanged.",
            )

        fun permissionDenied(
            action: String,
            reason: String,
            requiredScope: String? = null,
        ): McpFailure =
            McpFailure(
                kind = ErrorKind.PERMISSION_DENIED,
                code = "permission_denied",
                message = "not allowed to $action: $reason",
                details =
                    jObj(
                        "action" to jStr(action),
                        "reason" to jStr(reason),
                        "requiredScope" to requiredScope.toJson(),
                    ),
                hint = "Ask the account owner to grant the missing scope, or use a read-only alternative.",
            )

        fun notFound(
            what: String,
            id: String,
        ): McpFailure =
            McpFailure(
                kind = ErrorKind.NOT_FOUND,
                code = "not_found",
                message = "$what '$id' does not exist or is not visible to this account",
                details = jObj("resource" to jStr(what), "id" to jStr(id)),
                hint = "List the parent collection to discover valid ids instead of guessing.",
            )

        fun conflict(
            message: String,
            details: JsonObject = JsonObject.EMPTY,
        ): McpFailure =
            McpFailure(
                kind = ErrorKind.CONFLICT,
                code = "conflict",
                message = message,
                details = details,
                hint = "Re-read the current state, then retry against the fresh version.",
            )

        fun approvalRequired(
            approvalId: String,
            action: String,
        ): McpFailure =
            McpFailure(
                kind = ErrorKind.APPROVAL_REQUIRED,
                code = "approval_required",
                message = "'$action' needs human approval before it can run",
                details = jObj("approvalId" to jStr(approvalId), "action" to jStr(action)),
                hint = "Poll approvals.get with this id; continue only after status is approved.",
            )

        fun quotaExceeded(
            scope: String,
            limit: Long,
            used: Long,
            retryAfterMs: Long?,
        ): McpFailure =
            McpFailure(
                kind = ErrorKind.QUOTA_EXCEEDED,
                code = "quota_exceeded",
                message = "quota '$scope' exhausted: $used of $limit used",
                details = jObj("scope" to jStr(scope), "limit" to jNum(limit), "used" to jNum(used)),
                retryAfterMs = retryAfterMs,
                hint = "Reduce the batch size or wait for the quota window to reset.",
            )

        fun dryRunRequired(
            tool: String,
            reason: String,
        ): McpFailure =
            McpFailure(
                kind = ErrorKind.DRY_RUN_REQUIRED,
                code = "dry_run_required",
                message = "'$tool' must be planned with dryRun=true first: $reason",
                details = jObj("tool" to jStr(tool), "reason" to jStr(reason)),
                hint = "Call the same tool with dryRun=true, review the plan, then apply with the plan token.",
            )

        fun internal(message: String): McpFailure =
            McpFailure(
                kind = ErrorKind.INTERNAL_ERROR,
                code = "internal_error",
                message = message,
                hint = "Retry once; if it persists, report the audit id to the operator.",
            )

        fun unsupported(message: String): McpFailure =
            McpFailure(
                kind = ErrorKind.UNSUPPORTED,
                code = "unsupported",
                message = message,
            )

        fun invalidParams(message: String): McpFailure =
            McpFailure(
                kind = ErrorKind.INVALID_PARAMS,
                code = "invalid_params",
                message = message,
            )
    }
}

/** Result type used across the package instead of exceptions for expected failures. */
sealed interface Outcome<out T> {
    data class Ok<out T>(
        val value: T,
    ) : Outcome<T>

    data class Err(
        val failure: McpFailure,
    ) : Outcome<Nothing>

    val isOk: Boolean get() = this is Ok

    fun valueOrNull(): T? = (this as? Ok)?.value

    fun failureOrNull(): McpFailure? = (this as? Err)?.failure

    fun getOrThrow(): T =
        when (this) {
            is Ok -> value
            is Err -> throw failure
        }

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

        fun err(failure: McpFailure): Outcome<Nothing> = Err(failure)

        /** Runs [block], converting [McpFailure] to Err and anything else to internal_error. */
        fun <T> catching(block: () -> T): Outcome<T> =
            try {
                Ok(block())
            } catch (e: McpFailure) {
                Err(e)
            } catch (e: IllegalArgumentException) {
                Err(McpFailure.invalidParams(e.message ?: "invalid argument"))
            } catch (e: Exception) {
                Err(McpFailure.internal(e.message ?: e::class.simpleName ?: "unknown failure"))
            }
    }
}

/** Retry policy with deterministic exponential backoff (seeded jitter, no wall clock). */
data class RetryPolicy(
    val maxAttempts: Int = 3,
    val baseDelayMs: Long = 250,
    val maxDelayMs: Long = 30_000,
    val multiplier: Double = 2.0,
    val jitterSeed: Long = 0x5EEDL,
) {
    init {
        require(maxAttempts in 1..10) { "maxAttempts must be 1..10" }
        require(baseDelayMs >= 0 && maxDelayMs >= baseDelayMs) { "invalid delay bounds" }
        require(multiplier >= 1.0) { "multiplier must be >= 1" }
    }

    /** Delay before attempt [attempt] (1-based retry number), honoring server retryAfter. */
    fun delayBeforeRetry(
        attempt: Int,
        failure: McpFailure,
    ): Long {
        failure.retryAfterMs?.let { return minOf(it, maxDelayMs) }
        var delay = baseDelayMs.toDouble()
        repeat(attempt - 1) { delay *= multiplier }
        val rng = SeededRng(jitterSeed + attempt * 1_000_003L)
        val jitter = (delay * 0.2 * rng.nextDouble()).toLong()
        return minOf(delay.toLong() + jitter, maxDelayMs)
    }

    fun shouldRetry(
        attempt: Int,
        failure: McpFailure,
    ): Boolean = attempt < maxAttempts && failure.retryable

    companion object {
        val NONE = RetryPolicy(maxAttempts = 1)
        val STANDARD = RetryPolicy()
        val PATIENT = RetryPolicy(maxAttempts = 5, baseDelayMs = 1_000, maxDelayMs = 120_000)
    }
}
