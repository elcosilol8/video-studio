package com.rotalex.videostudio.core.engine.web

/** Middleware pipeline (#90): each stage is a pure function over the request context
 *  and a `next` continuation, so the whole chain is unit-testable without a socket.
 *  The Ktor adapter installs equivalents (CORS, StatusPages, RateLimit, CallLogging)
 *  or delegates to this chain; behaviour is defined here either way. */

typealias Handler = (RequestContext) -> HttpResponse
typealias Middleware = (RequestContext, Handler) -> HttpResponse

class Pipeline(
    private val middlewares: List<Middleware>,
    private val terminal: Handler,
) {
    fun handle(ctx: RequestContext): HttpResponse {
        var next = terminal
        for (mw in middlewares.asReversed()) {
            val current = next
            next = { c -> mw(c, current) }
        }
        return next(ctx)
    }

    companion object {
        fun of(
            vararg middlewares: Middleware,
            terminal: Handler,
        ) = Pipeline(middlewares.toList(), terminal)
    }
}

object RequestIds {
    fun middleware(rng: SeededRandom): Middleware =
        mw@{ ctx, next ->
            val incoming =
                ctx.request
                    .header("X-Request-Id")
                    ?.takeIf { it.length in 8..64 && it.all { c -> c.isLetterOrDigit() || c in "-_" } }
            val id = incoming ?: rng.token("req_", 12)
            ctx.attributes["requestId"] = id
            next(ctx).withHeader("X-Request-Id", id)
        }
}

object SecurityHeaders {
    data class Config(
        val hstsMaxAgeSeconds: Long = 31_536_000,
        val frameOptions: String = "DENY",
        val contentSecurityPolicy: String =
            "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; " +
                "style-src 'self' 'unsafe-inline'; script-src 'self'; connect-src 'self'; " +
                "font-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'none'",
        val referrerPolicy: String = "strict-origin-when-cross-origin",
        val permissionsPolicy: String = "camera=(), microphone=(), geolocation=(), payment=()",
    )

    fun middleware(config: Config = Config()): Middleware =
        mw@{ ctx, next ->
            var r = next(ctx)
            if (ctx.request.isSecure) {
                r =
                    r.withHeader(
                        "Strict-Transport-Security",
                        "max-age=${config.hstsMaxAgeSeconds}; includeSubDomains",
                    )
            }
            r
                .withHeader("X-Content-Type-Options", "nosniff")
                .withHeader("X-Frame-Options", config.frameOptions)
                .withHeader("Content-Security-Policy", config.contentSecurityPolicy)
                .withHeader("Referrer-Policy", config.referrerPolicy)
                .withHeader("Permissions-Policy", config.permissionsPolicy)
                .withHeader("Cross-Origin-Opener-Policy", "same-origin")
        }
}

data class CorsConfig(
    val allowedOrigins: Set<String>,
    val allowedMethods: List<HttpMethod> =
        listOf(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE),
    val allowedHeaders: List<String> =
        listOf(
            "Content-Type",
            "Authorization",
            "X-CSRF-Token",
            "If-Match",
            "If-None-Match",
            "Idempotency-Key",
            "Last-Event-ID",
        ),
    val exposedHeaders: List<String> =
        listOf(
            "ETag",
            "X-Request-Id",
            "Retry-After",
            "RateLimit-Limit",
            "RateLimit-Remaining",
            "RateLimit-Reset",
        ),
    val allowCredentials: Boolean = true,
    val maxAgeSeconds: Long = 600,
) {
    init {
        require(!allowCredentials || "*" !in allowedOrigins) {
            "credentialed CORS cannot use wildcard origin"
        }
    }

    fun originAllowed(origin: String): Boolean =
        origin in allowedOrigins ||
            "*" in allowedOrigins ||
            allowedOrigins.any {
                it.startsWith("*.") &&
                    origin.substringAfter("://").endsWith(it.substring(1))
            }
}

object Cors {
    fun middleware(config: CorsConfig): Middleware =
        mw@{ ctx, next ->
            val origin = ctx.request.header("Origin")
            if (origin == null) return@mw next(ctx)
            if (!config.originAllowed(origin)) {
                if (ctx.request.method == HttpMethod.OPTIONS) throw Problems.forbidden("origin not allowed", "cors")
                return@mw next(ctx) // non-browser / same-origin flows still work; no ACAO emitted
            }
            val allowOrigin = if ("*" in config.allowedOrigins && !config.allowCredentials) "*" else origin
            if (ctx.request.method == HttpMethod.OPTIONS &&
                ctx.request.header("Access-Control-Request-Method") != null
            ) {
                val requested =
                    ctx.request
                        .header("Access-Control-Request-Headers")
                        ?.split(',')
                        ?.map { it.trim() } ?: emptyList()
                val bad = requested.filter { h -> config.allowedHeaders.none { it.equals(h, true) } }
                if (bad.isNotEmpty()) throw Problems.forbidden("headers not allowed: ${bad.joinToString()}", "cors")
                var r =
                    HttpResponse(HttpStatus.NO_CONTENT)
                        .withHeader("Access-Control-Allow-Origin", allowOrigin)
                        .withHeader(
                            "Access-Control-Allow-Methods",
                            config.allowedMethods.joinToString(", ") { it.wire },
                        ).withHeader("Access-Control-Allow-Headers", config.allowedHeaders.joinToString(", "))
                        .withHeader("Access-Control-Max-Age", config.maxAgeSeconds.toString())
                        .withHeader("Vary", "Origin, Access-Control-Request-Headers")
                if (config.allowCredentials) r = r.withHeader("Access-Control-Allow-Credentials", "true")
                return@mw r
            }
            var r =
                next(ctx)
                    .withHeader("Access-Control-Allow-Origin", allowOrigin)
                    .withHeader("Access-Control-Expose-Headers", config.exposedHeaders.joinToString(", "))
                    .withHeader("Vary", "Origin")
            if (config.allowCredentials) r = r.withHeader("Access-Control-Allow-Credentials", "true")
            r
        }
}

/** Token bucket with injected time; one bucket per key, refill is continuous. */
class TokenBucket(
    val capacity: Double,
    val refillPerSecond: Double,
) {
    private var tokens: Double = capacity
    private var lastMs: Long = Long.MIN_VALUE

    @Synchronized fun tryAcquire(
        nowMs: Long,
        cost: Double = 1.0,
    ): Boolean {
        refill(nowMs)
        if (tokens < cost) return false
        tokens -= cost
        return true
    }

    @Synchronized fun remaining(nowMs: Long): Double {
        refill(nowMs)
        return tokens
    }

    @Synchronized fun retryAfterMs(
        nowMs: Long,
        cost: Double = 1.0,
    ): Long {
        refill(nowMs)
        if (tokens >= cost) return 0
        return ((cost - tokens) / refillPerSecond * 1000).toLong().coerceAtLeast(1)
    }

    private fun refill(nowMs: Long) {
        if (lastMs == Long.MIN_VALUE) {
            lastMs = nowMs
            return
        }
        if (nowMs <= lastMs) return
        tokens = minOf(capacity, tokens + (nowMs - lastMs) / 1000.0 * refillPerSecond)
        lastMs = nowMs
    }
}

class RateLimiter(
    val capacity: Double,
    val refillPerSecond: Double,
    val maxKeys: Int = 10_000,
) {
    private val buckets = LinkedHashMap<String, TokenBucket>()

    @Synchronized fun bucket(key: String): TokenBucket {
        buckets[key]?.let { return it }
        if (buckets.size >= maxKeys) buckets.remove(buckets.keys.first())
        val b = TokenBucket(capacity, refillPerSecond)
        buckets[key] = b
        return b
    }

    fun middleware(
        keyOf: (RequestContext) -> String,
        costOf: (RequestContext) -> Double = { 1.0 },
    ): Middleware =
        mw@{ ctx, next ->
            val bucket = bucket(keyOf(ctx))
            val cost = costOf(ctx)
            if (!bucket.tryAcquire(ctx.nowMs, cost)) {
                val retry = (bucket.retryAfterMs(ctx.nowMs, cost) + 999) / 1000
                throw Problems.rateLimited(maxOf(1, retry))
            }
            next(ctx)
                .withHeader("RateLimit-Limit", capacity.toLong().toString())
                .withHeader("RateLimit-Remaining", bucket.remaining(ctx.nowMs).toLong().toString())
                .withHeader(
                    "RateLimit-Reset",
                    ((bucket.retryAfterMs(ctx.nowMs, capacity) + 999) / 1000).toString(),
                )
        }
}

object BodyLimit {
    fun middleware(maxBytes: Long): Middleware =
        mw@{ ctx, next ->
            val declared = ctx.request.header("Content-Length")?.toLongOrNull()
            if (declared != null && declared > maxBytes) throw Problems.payloadTooLarge(maxBytes)
            if (ctx.request.body.size > maxBytes) throw Problems.payloadTooLarge(maxBytes)
            next(ctx)
        }
}

object JsonContentType {
    fun middleware(): Middleware =
        mw@{ ctx, next ->
            if (ctx.request.method in setOf(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH) &&
                ctx.request.body.isNotEmpty()
            ) {
                val ct = ctx.request.contentType
                if (ct == null || !ct.isJson) throw Problems.unsupportedMedia("application/json")
            }
            next(ctx)
        }
}

/** Conditional GET: turns a 200 with ETag into 304 when the client copy is fresh. */
object ConditionalGet {
    fun middleware(): Middleware =
        mw@{ ctx, next ->
            val response = next(ctx)
            if (ctx.request.method !in setOf(HttpMethod.GET, HttpMethod.HEAD)) return@mw response
            val etag = response.headers["ETag"] ?: return@mw response
            if (response.status != HttpStatus.OK) return@mw response
            if (ETags.matches(ctx.request.header("If-None-Match"), etag)) {
                HttpResponse(
                    HttpStatus.NOT_MODIFIED,
                    response.headers.copy().apply {
                        remove("Content-Type")
                        remove("Content-Length")
                    },
                )
            } else {
                response
            }
        }
}

/** gzip negotiation; actual compression is the adapter's job, decision + headers here. */
object CompressionNegotiation {
    fun choose(
        request: HttpRequest,
        bodySize: Int,
        minBytes: Int = 1024,
    ): String? {
        if (bodySize < minBytes) return null
        val ct = request.contentType
        if (ct != null &&
            ct.type in setOf("video", "audio", "image") &&
            ct.subtype != "svg+xml"
        ) {
            return null
        }
        val header = request.header("Accept-Encoding") ?: return null
        return when {
            AcceptNegotiation.acceptsEncoding(header, "br") -> "br"
            AcceptNegotiation.acceptsEncoding(header, "gzip") -> "gzip"
            else -> null
        }
    }

    fun middleware(
        minBytes: Int = 1024,
        compressor: (String, ByteArray) -> ByteArray,
    ): Middleware =
        mw@{ ctx, next ->
            val response = next(ctx)
            if (response.headers.contains("Content-Encoding")) return@mw response
            val encoding =
                choose(ctx.request, response.body.size, minBytes)
                    ?: return@mw response
            val compressed = compressor(encoding, response.body)
            if (compressed.size >= response.body.size) return@mw response
            response
                .copy(body = compressed)
                .withHeader("Content-Encoding", encoding)
                .withHeader("Vary", "Accept-Encoding")
        }

    fun gzip(bytes: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip
            .GZIPOutputStream(out)
            .use { it.write(bytes) }
        return out.toByteArray()
    }

    fun gunzip(bytes: ByteArray): ByteArray =
        java.util.zip
            .GZIPInputStream(java.io.ByteArrayInputStream(bytes))
            .readBytes()
}

data class AccessLogEntry(
    val requestId: String,
    val method: HttpMethod,
    val path: String,
    val status: Int,
    val durationMs: Long,
    val userId: String?,
    val accountId: String?,
    val bytesOut: Int,
    val userAgent: String?,
) {
    fun toJson() =
        jsonObj {
            "requestId" to requestId
            "method" to method.wire
            "path" to path
            "status" to status
            "durationMs" to durationMs
            putIf("userId", userId?.let { JsonString(it) })
            putIf("accountId", accountId?.let { JsonString(it) })
            "bytesOut" to bytesOut
        }

    /** Path with ids redacted so logs do not become a second copy of user data. */
    fun redactedPath(): String =
        path.split('/').joinToString("/") { seg ->
            if (seg.length >= 12 && seg.any { it.isDigit() }) ":id" else seg
        }
}

object AccessLog {
    fun middleware(
        sink: (AccessLogEntry) -> Unit,
        clockMs: () -> Long,
    ): Middleware =
        mw@{ ctx, next ->
            val start = clockMs()
            var status = 500
            var bytes = 0
            try {
                val r = next(ctx)
                status = r.status.code
                bytes = r.body.size
                r
            } catch (e: ApiException) {
                status = e.status.code
                throw e
            } finally {
                sink(
                    AccessLogEntry(
                        ctx.attributes["requestId"] as? String ?: ctx.requestId,
                        ctx.request.method,
                        ctx.request.path,
                        status,
                        clockMs() - start,
                        ctx.principal?.userId,
                        ctx.params["accountId"],
                        bytes,
                        ctx.request.header("User-Agent")?.take(120),
                    ),
                )
            }
        }
}

/** Converts thrown problems (and unexpected failures) into problem+json responses. */
object ErrorHandling {
    fun middleware(onUnexpected: (Throwable) -> Unit = {}): Middleware =
        mw@{ ctx, next ->
            try {
                next(ctx)
            } catch (e: ApiException) {
                e.toResponse(ctx.request.path, ctx.attributes["requestId"] as? String)
            } catch (e: IllegalArgumentException) {
                Problems.badRequest(e.message ?: "bad request").toResponse(ctx.request.path)
            } catch (e: Throwable) {
                onUnexpected(e)
                Problems.internal().toResponse(
                    ctx.request.path,
                    ctx.attributes["requestId"] as? String,
                )
            }
        }
}

/** Idempotency-Key support for unsafe endpoints: replay returns the first response. */
class IdempotencyStore(
    val ttlMs: Long = 24 * 3600_000L,
    val maxEntries: Int = 10_000,
) {
    data class Record(
        val fingerprint: String,
        val status: HttpStatus,
        val body: ByteArray,
        val createdAtMs: Long,
        var inFlight: Boolean = false,
    )

    private val records = LinkedHashMap<String, Record>()

    fun middleware(): Middleware =
        mw@{ ctx, next ->
            val key = ctx.request.header("Idempotency-Key") ?: return@mw next(ctx)
            if (ctx.request.method in Csrf.SAFE_METHODS) return@mw next(ctx)
            if (key.length !in 8..128) {
                throw Problems.validation(
                    "Idempotency-Key",
                    "length",
                    "Idempotency-Key must be 8..128 characters",
                )
            }
            val scope =
                (ctx.principal?.userId ?: "anon") + "|" + ctx.request.method.wire +
                    "|" + ctx.request.path + "|" + key
            val fingerprint = ETags.sha256Hex(ctx.request.body)
            val existing = records[scope]
            if (existing != null && ctx.nowMs - existing.createdAtMs <= ttlMs) {
                if (existing.fingerprint != fingerprint) {
                    throw Problems.conflict(
                        "Idempotency-Key reused with a different body",
                        "idempotency-key-reuse",
                    )
                }
                if (existing.inFlight) {
                    throw Problems.conflict(
                        "request with this key is in flight",
                        "idempotency-in-flight",
                    )
                }
                return@mw HttpResponse(
                    existing.status,
                    Headers.of(
                        "Content-Type" to ContentType.JSON.toString(),
                        "Idempotent-Replay" to "true",
                    ),
                    existing.body,
                )
            }
            if (records.size >= maxEntries) records.remove(records.keys.first())
            records[scope] = Record(fingerprint, HttpStatus.OK, ByteArray(0), ctx.nowMs, inFlight = true)
            try {
                val response = next(ctx)
                if (response.status.isSuccess) {
                    records[scope] = Record(fingerprint, response.status, response.body, ctx.nowMs)
                } else {
                    records.remove(scope)
                }
                response
            } catch (e: Throwable) {
                records.remove(scope)
                throw e
            }
        }

    fun prune(nowMs: Long): Int {
        val before = records.size
        records.entries.removeAll { nowMs - it.value.createdAtMs > ttlMs }
        return before - records.size
    }
}
