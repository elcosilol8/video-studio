package com.rotalex.videostudio.core.engine.web

/** RFC 9457 problem+json errors. Every API failure is one of these; handlers throw, the
 *  pipeline renders. `code` is the stable machine string clients branch on. */
data class FieldError(
    val field: String,
    val code: String,
    val message: String,
) {
    fun toJson() =
        jsonObj {
            "field" to field
            "code" to code
            "message" to message
        }
}

open class ApiException(
    val status: HttpStatus,
    val code: String,
    override val message: String,
    val fieldErrors: List<FieldError> = emptyList(),
    val retryAfterSeconds: Long? = null,
    val extra: Map<String, JsonValue> = emptyMap(),
) : Exception(message) {
    fun toProblem(
        instance: String? = null,
        requestId: String? = null,
    ): JsonObject =
        jsonObj {
            "type" to "https://videostudio.example/problems/$code"
            "title" to status.reason
            "status" to status.code
            "code" to code
            "detail" to message
            putIf("instance", instance?.let { JsonString(it) })
            putIf("requestId", requestId?.let { JsonString(it) })
            if (fieldErrors.isNotEmpty()) "errors" to jsonArr(fieldErrors.map { it.toJson() })
            extra.forEach { (k, v) -> k to v }
        }

    fun toResponse(
        instance: String? = null,
        requestId: String? = null,
    ): HttpResponse {
        var r =
            HttpResponse(
                status,
                Headers.of("Content-Type" to ContentType.PROBLEM_JSON.toString()),
                toProblem(instance, requestId).render().toByteArray(Charsets.UTF_8),
            )
        retryAfterSeconds?.let { r = r.withHeader("Retry-After", it.toString()) }
        return r
    }
}

object Problems {
    fun badRequest(
        msg: String,
        code: String = "bad-request",
    ) = ApiException(HttpStatus.BAD_REQUEST, code, msg)

    fun validation(errors: List<FieldError>) =
        ApiException(
            HttpStatus.UNPROCESSABLE,
            "validation-failed",
            errors.firstOrNull()?.message ?: "validation failed",
            errors,
        )

    fun validation(
        field: String,
        code: String,
        msg: String,
    ) = validation(listOf(FieldError(field, code, msg)))

    fun unauthorized(msg: String = "authentication required") = ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", msg)

    fun forbidden(
        msg: String = "not allowed",
        code: String = "forbidden",
    ) = ApiException(HttpStatus.FORBIDDEN, code, msg)

    fun notFound(
        what: String,
        id: String,
    ) = ApiException(HttpStatus.NOT_FOUND, "not-found", "$what '$id' not found")

    fun conflict(
        msg: String,
        code: String = "conflict",
    ) = ApiException(HttpStatus.CONFLICT, code, msg)

    fun precondition(msg: String = "resource changed since it was read; re-read and retry") =
        ApiException(HttpStatus.PRECONDITION_FAILED, "precondition-failed", msg)

    fun payloadTooLarge(limit: Long) =
        ApiException(
            HttpStatus.PAYLOAD_TOO_LARGE,
            "payload-too-large",
            "body exceeds $limit bytes",
        )

    fun unsupportedMedia(expected: String) =
        ApiException(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "unsupported-media-type",
            "expected $expected",
        )

    fun rateLimited(retryAfter: Long) =
        ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "rate-limited",
            "too many requests",
            retryAfterSeconds = retryAfter,
        )

    fun quotaExceeded(
        what: String,
        limit: Long,
        used: Long,
    ) = ApiException(
        HttpStatus.PAYMENT_REQUIRED,
        "quota-exceeded",
        "$what quota exceeded: $used/$limit",
        extra =
            mapOf(
                "quota" to
                    jsonObj {
                        "resource" to what
                        "limit" to limit
                        "used" to used
                    },
            ),
    )

    fun locked(msg: String) = ApiException(HttpStatus.LOCKED, "locked", msg)

    fun unavailable(
        msg: String = "service unavailable",
        retryAfter: Long? = null,
    ) = ApiException(HttpStatus.SERVICE_UNAVAILABLE, "unavailable", msg, retryAfterSeconds = retryAfter)

    fun internal(msg: String = "internal error") = ApiException(HttpStatus.INTERNAL, "internal", msg)

    fun methodNotAllowed(allowed: List<HttpMethod>): ApiException =
        ApiException(
            HttpStatus.METHOD_NOT_ALLOWED,
            "method-not-allowed",
            "allowed: ${allowed.joinToString(", ") { it.wire }}",
            extra = mapOf("allow" to allowed.map { it.wire }.toJsonArray()),
        )
}

/** Accumulates field errors so one 422 reports every problem, not just the first. */
class Validator {
    val errors = mutableListOf<FieldError>()

    fun check(
        field: String,
        condition: Boolean,
        code: String,
        message: String,
    ): Boolean {
        if (!condition) errors += FieldError(field, code, message)
        return condition
    }

    fun required(
        field: String,
        value: String?,
    ): String? {
        if (value.isNullOrBlank()) {
            errors += FieldError(field, "required", "$field is required")
            return null
        }
        return value.trim()
    }

    fun length(
        field: String,
        value: String?,
        min: Int,
        max: Int,
    ) {
        if (value == null) return
        check(field, value.length in min..max, "length", "$field must be $min..$max characters")
    }

    fun range(
        field: String,
        value: Long?,
        min: Long,
        max: Long,
    ) {
        if (value == null) return
        check(field, value in min..max, "range", "$field must be $min..$max")
    }

    fun range(
        field: String,
        value: Double?,
        min: Double,
        max: Double,
    ) {
        if (value == null) return
        check(field, value.isFinite() && value in min..max, "range", "$field must be $min..$max")
    }

    fun oneOf(
        field: String,
        value: String?,
        allowed: Collection<String>,
    ) {
        if (value == null) return
        check(field, value in allowed, "one-of", "$field must be one of ${allowed.joinToString(", ")}")
    }

    fun pattern(
        field: String,
        value: String?,
        regex: Regex,
        hint: String,
    ) {
        if (value == null) return
        check(field, regex.matches(value), "pattern", "$field $hint")
    }

    fun slug(
        field: String,
        value: String?,
    ) = pattern(field, value, SLUG_RE, "must be lowercase letters, digits and single dashes")

    fun email(
        field: String,
        value: String?,
    ) {
        if (value == null) return
        val ok = value.length <= 254 && EMAIL_RE.matches(value)
        check(field, ok, "email", "$field must be a valid email address")
    }

    fun hexColor(
        field: String,
        value: String?,
    ) = pattern(field, value, HEX_COLOR_RE, "must be #RRGGBB or #RRGGBBAA")

    fun id(
        field: String,
        value: String?,
    ) = pattern(field, value, ID_RE, "must be a valid id")

    fun noUnknownFields(
        body: JsonObject,
        allowed: Set<String>,
    ) {
        for (k in body.fields.keys) {
            if (k !in allowed) {
                errors += FieldError(k, "unknown-field", "unknown field '$k'")
            }
        }
    }

    fun throwIfAny() {
        if (errors.isNotEmpty()) throw Problems.validation(errors.toList())
    }

    companion object {
        val SLUG_RE = Regex("[a-z0-9]+(-[a-z0-9]+)*")
        val EMAIL_RE = Regex("[A-Za-z0-9.!#\$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+")
        val HEX_COLOR_RE = Regex("#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?")
        val ID_RE = Regex("[A-Za-z][A-Za-z0-9_-]{2,63}")
    }
}

/** Cursor pagination: opaque, tamper-evident, bound to the sort key it was minted for. */
object Cursors {
    fun encode(
        sortKey: String,
        lastValue: String,
        lastId: String,
        secret: String,
    ): String {
        val payload = listOf(sortKey, lastValue, lastId).joinToString("\u001F")
        val sig = hmacHex(secret, payload).take(16)
        return SeededRandom.base64Url("$payload\u001F$sig".toByteArray(Charsets.UTF_8))
    }

    data class Decoded(
        val sortKey: String,
        val lastValue: String,
        val lastId: String,
    )

    fun decode(
        cursor: String,
        expectedSortKey: String,
        secret: String,
    ): Decoded? {
        val bytes = SeededRandom.base64UrlDecode(cursor) ?: return null
        val parts = String(bytes, Charsets.UTF_8).split('\u001F')
        if (parts.size != 4 || parts[0] != expectedSortKey) return null
        val payload = parts.take(3).joinToString("\u001F")
        if (!ETags.constantTimeEquals(hmacHex(secret, payload).take(16), parts[3])) return null
        return Decoded(parts[0], parts[1], parts[2])
    }

    fun hmacHex(
        secret: String,
        data: String,
    ): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

data class Page<T>(
    val items: List<T>,
    val nextCursor: String?,
    val total: Int? = null,
    val limit: Int,
    val hasMore: Boolean,
) {
    fun <R> map(f: (T) -> R): Page<R> = Page(items.map(f), nextCursor, total, limit, hasMore)

    fun toJson(itemJson: (T) -> JsonValue): JsonObject =
        jsonObj {
            "items" to jsonArr(items.map(itemJson))
            putIf("nextCursor", nextCursor?.let { JsonString(it) })
            putIf("total", total?.let { JsonNumber.of(it) })
            "limit" to limit
            "hasMore" to hasMore
        }
}

object Pagination {
    const val DEFAULT_LIMIT = 50
    const val MAX_LIMIT = 200

    fun limit(query: QueryParams): Int {
        val raw = query["limit"] ?: return DEFAULT_LIMIT
        val n = raw.toIntOrNull() ?: throw Problems.validation("limit", "not-a-number", "limit must be a number")
        if (n !in 1..MAX_LIMIT) throw Problems.validation("limit", "range", "limit must be 1..$MAX_LIMIT")
        return n
    }

    /** Slices an already-sorted list; caller supplies the cursor minter for the last item. */
    fun <T> slice(
        sorted: List<T>,
        limit: Int,
        afterIndex: Int,
        cursorOf: (T) -> String,
    ): Page<T> {
        val from = (afterIndex + 1).coerceIn(0, sorted.size)
        val window = sorted.drop(from).take(limit + 1)
        val hasMore = window.size > limit
        val items = window.take(limit)
        return Page(
            items,
            if (hasMore && items.isNotEmpty()) cursorOf(items.last()) else null,
            sorted.size,
            limit,
            hasMore,
        )
    }
}
