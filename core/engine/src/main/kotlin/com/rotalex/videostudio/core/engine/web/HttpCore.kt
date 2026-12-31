package com.rotalex.videostudio.core.engine.web

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** HTTP primitives for the webapp backend (#90). Pure JVM, no framework types leak in. */

enum class HttpMethod(
    val wire: String,
    val safe: Boolean,
    val idempotent: Boolean,
) {
    GET("GET", true, true),
    HEAD("HEAD", true, true),
    POST("POST", false, false),
    PUT("PUT", false, true),
    PATCH("PATCH", false, false),
    DELETE("DELETE", false, true),
    OPTIONS("OPTIONS", true, true),
    ;

    companion object {
        fun parse(raw: String): HttpMethod? = entries.firstOrNull { it.wire.equals(raw.trim(), true) }
    }
}

enum class HttpStatus(
    val code: Int,
    val reason: String,
) {
    OK(200, "OK"),
    CREATED(201, "Created"),
    ACCEPTED(202, "Accepted"),
    NO_CONTENT(204, "No Content"),
    PARTIAL_CONTENT(206, "Partial Content"),
    MOVED_PERMANENTLY(301, "Moved Permanently"),
    FOUND(302, "Found"),
    SEE_OTHER(303, "See Other"),
    NOT_MODIFIED(304, "Not Modified"),
    TEMPORARY_REDIRECT(307, "Temporary Redirect"),
    PERMANENT_REDIRECT(308, "Permanent Redirect"),
    BAD_REQUEST(400, "Bad Request"),
    UNAUTHORIZED(401, "Unauthorized"),
    PAYMENT_REQUIRED(402, "Payment Required"),
    FORBIDDEN(403, "Forbidden"),
    NOT_FOUND(404, "Not Found"),
    METHOD_NOT_ALLOWED(405, "Method Not Allowed"),
    CONFLICT(409, "Conflict"),
    GONE(410, "Gone"),
    PRECONDITION_FAILED(412, "Precondition Failed"),
    PAYLOAD_TOO_LARGE(413, "Payload Too Large"),
    UNSUPPORTED_MEDIA_TYPE(415, "Unsupported Media Type"),
    RANGE_NOT_SATISFIABLE(416, "Range Not Satisfiable"),
    UNPROCESSABLE(422, "Unprocessable Entity"),
    LOCKED(423, "Locked"),
    TOO_MANY_REQUESTS(429, "Too Many Requests"),
    INTERNAL(500, "Internal Server Error"),
    NOT_IMPLEMENTED(501, "Not Implemented"),
    BAD_GATEWAY(502, "Bad Gateway"),
    SERVICE_UNAVAILABLE(503, "Service Unavailable"),
    GATEWAY_TIMEOUT(504, "Gateway Timeout"),
    ;

    val isSuccess get() = code in 200..299
    val isClientError get() = code in 400..499
    val isServerError get() = code in 500..599
    val isRedirect get() = code in 300..399

    companion object {
        fun of(code: Int): HttpStatus? = entries.firstOrNull { it.code == code }
    }
}

/** Case-insensitive multi-value header map preserving insertion order and original casing. */
class Headers private constructor(
    private val map: LinkedHashMap<String, MutableList<Pair<String, String>>>,
) {
    constructor() : this(LinkedHashMap())

    fun add(
        name: String,
        value: String,
    ): Headers {
        require(isValidHeaderName(name)) { "invalid header name: $name" }
        require(value.none { it == '\r' || it == '\n' || it == '\u0000' }) { "invalid header value" }
        map.getOrPut(name.lowercase()) { mutableListOf() }.add(name to value.trim())
        return this
    }

    fun set(
        name: String,
        value: String,
    ): Headers {
        remove(name)
        return add(name, value)
    }

    fun remove(name: String): Headers {
        map.remove(name.lowercase())
        return this
    }

    operator fun get(name: String): String? = map[name.lowercase()]?.firstOrNull()?.second

    fun getAll(name: String): List<String> = map[name.lowercase()]?.map { it.second } ?: emptyList()

    fun contains(name: String): Boolean = map.containsKey(name.lowercase())

    fun names(): List<String> = map.values.map { it.first().first }

    fun entries(): List<Pair<String, String>> = map.values.flatten()

    fun copy(): Headers {
        val h = Headers()
        entries().forEach { h.add(it.first, it.second) }
        return h
    }

    override fun equals(other: Any?): Boolean = other is Headers && entries() == other.entries()

    override fun hashCode(): Int = entries().hashCode()

    override fun toString(): String = entries().joinToString("\n") { "${it.first}: ${it.second}" }

    companion object {
        fun of(vararg pairs: Pair<String, String>): Headers {
            val h = Headers()
            pairs.forEach { h.add(it.first, it.second) }
            return h
        }

        fun isValidHeaderName(name: String): Boolean = name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "!#$%&'*+-.^_`|~" }

        /** Parses a raw header block; folded lines (obs-fold) are rejected, not silently joined. */
        fun parseBlock(block: String): Headers {
            val h = Headers()
            for (line in block.split("\r\n", "\n")) {
                if (line.isBlank()) continue
                require(!line.startsWith(" ") && !line.startsWith("\t")) { "folded header rejected" }
                val idx = line.indexOf(':')
                require(idx > 0) { "malformed header line" }
                h.add(line.substring(0, idx).trim(), line.substring(idx + 1).trim())
            }
            return h
        }
    }
}

object PercentCodec {
    private val unreserved = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~".toSet()

    fun encode(
        raw: String,
        plusForSpace: Boolean = false,
    ): String {
        val sb = StringBuilder()
        for (b in raw.toByteArray(StandardCharsets.UTF_8)) {
            val c = b.toInt().toChar()
            when {
                c in unreserved -> sb.append(c)
                c == ' ' && plusForSpace -> sb.append('+')
                else -> sb.append('%').append("%02X".format(b.toInt() and 0xFF))
            }
        }
        return sb.toString()
    }

    fun decode(
        raw: String,
        plusAsSpace: Boolean = false,
    ): String? {
        val bytes = mutableListOf<Byte>()
        var i = 0
        while (i < raw.length) {
            when {
                raw[i] == '%' -> {
                    if (i + 2 >= raw.length) return null
                    val hex = raw.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
                    bytes.add(hex.toByte())
                    i += 3
                }
                raw[i] == '+' && plusAsSpace -> {
                    bytes.add(' '.code.toByte())
                    i++
                }
                else -> {
                    raw[i].toString().toByteArray(StandardCharsets.UTF_8).forEach { bytes.add(it) }
                    i++
                }
            }
        }
        return String(bytes.toByteArray(), StandardCharsets.UTF_8)
    }

    /** Path segment encoding keeps sub-delims that are legal in a segment. */
    fun encodeSegment(raw: String): String = encode(raw).replace("%3A", ":").replace("%40", "@")
}

class QueryParams private constructor(
    private val map: LinkedHashMap<String, MutableList<String>>,
) {
    constructor() : this(LinkedHashMap())

    fun add(
        name: String,
        value: String,
    ): QueryParams {
        map.getOrPut(name) { mutableListOf() }.add(value)
        return this
    }

    operator fun get(name: String): String? = map[name]?.firstOrNull()

    fun getAll(name: String): List<String> = map[name]?.toList() ?: emptyList()

    fun names(): Set<String> = map.keys.toSet()

    fun int(
        name: String,
        default: Int? = null,
    ): Int? = get(name)?.toIntOrNull() ?: default

    fun long(
        name: String,
        default: Long? = null,
    ): Long? = get(name)?.toLongOrNull() ?: default

    fun bool(
        name: String,
        default: Boolean = false,
    ): Boolean =
        when (get(name)?.lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> default
        }

    fun csv(name: String): List<String> = get(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    fun encode(): String =
        map.entries
            .flatMap { (k, vs) -> vs.map { k to it } }
            .joinToString("&") { "${PercentCodec.encode(it.first, true)}=${PercentCodec.encode(it.second, true)}" }

    override fun equals(other: Any?): Boolean = other is QueryParams && map == other.map

    override fun hashCode(): Int = map.hashCode()

    override fun toString(): String = encode()

    companion object {
        fun parse(raw: String?): QueryParams {
            val q = QueryParams()
            if (raw.isNullOrEmpty()) return q
            for (part in raw.trimStart('?').split('&')) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                val k = PercentCodec.decode(if (eq < 0) part else part.substring(0, eq), true) ?: continue
                val v = if (eq < 0) "" else PercentCodec.decode(part.substring(eq + 1), true) ?: continue
                q.add(k, v)
            }
            return q
        }

        fun of(vararg pairs: Pair<String, String>): QueryParams {
            val q = QueryParams()
            pairs.forEach { q.add(it.first, it.second) }
            return q
        }
    }
}

data class ContentType(
    val type: String,
    val subtype: String,
    val params: Map<String, String> = emptyMap(),
) {
    val mime get() = "$type/$subtype"
    val charset get() = params["charset"]?.lowercase()
    val isJson get() = subtype == "json" || subtype.endsWith("+json")

    fun withCharset(cs: String = "utf-8") = copy(params = params + ("charset" to cs))

    override fun toString(): String = mime + if (params.isEmpty()) "" else params.entries.joinToString("") { "; ${it.key}=${it.value}" }

    companion object {
        val JSON = ContentType("application", "json", mapOf("charset" to "utf-8"))
        val PROBLEM_JSON = ContentType("application", "problem+json")
        val HTML = ContentType("text", "html", mapOf("charset" to "utf-8"))
        val PLAIN = ContentType("text", "plain", mapOf("charset" to "utf-8"))
        val EVENT_STREAM = ContentType("text", "event-stream")
        val FORM = ContentType("application", "x-www-form-urlencoded")
        val MULTIPART = ContentType("multipart", "form-data")
        val OCTET = ContentType("application", "octet-stream")

        fun parse(raw: String?): ContentType? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(';').map { it.trim() }
            val main = parts[0].lowercase().split('/')
            if (main.size != 2 || main.any { it.isEmpty() }) return null
            val params =
                parts
                    .drop(1)
                    .mapNotNull {
                        val eq = it.indexOf('=')
                        if (eq < 0) {
                            null
                        } else {
                            it.substring(0, eq).trim().lowercase() to it.substring(eq + 1).trim().trim('"')
                        }
                    }.toMap()
            return ContentType(main[0], main[1], params)
        }

        fun forExtension(ext: String): ContentType =
            when (ext.lowercase().trimStart('.')) {
                "html", "htm" -> HTML
                "css" -> ContentType("text", "css")
                "js", "mjs" -> ContentType("text", "javascript")
                "json", "map" -> JSON
                "png" -> ContentType("image", "png")
                "jpg", "jpeg" -> ContentType("image", "jpeg")
                "webp" -> ContentType("image", "webp")
                "avif" -> ContentType("image", "avif")
                "gif" -> ContentType("image", "gif")
                "svg" -> ContentType("image", "svg+xml")
                "ico" -> ContentType("image", "x-icon")
                "mp4" -> ContentType("video", "mp4")
                "webm" -> ContentType("video", "webm")
                "mov" -> ContentType("video", "quicktime")
                "mp3" -> ContentType("audio", "mpeg")
                "wav" -> ContentType("audio", "wav")
                "ogg" -> ContentType("audio", "ogg")
                "woff2" -> ContentType("font", "woff2")
                "woff" -> ContentType("font", "woff")
                "ttf" -> ContentType("font", "ttf")
                "otf" -> ContentType("font", "otf")
                "pdf" -> ContentType("application", "pdf")
                "zip" -> ContentType("application", "zip")
                "txt", "md" -> PLAIN
                "xml" -> ContentType("application", "xml")
                "wasm" -> ContentType("application", "wasm")
                "srt" -> ContentType("application", "x-subrip")
                "vtt" -> ContentType("text", "vtt")
                else -> OCTET
            }
    }
}

data class Cookie(
    val name: String,
    val value: String,
    val path: String = "/",
    val domain: String? = null,
    val maxAgeSeconds: Long? = null,
    val secure: Boolean = true,
    val httpOnly: Boolean = true,
    val sameSite: SameSite = SameSite.LAX,
) {
    enum class SameSite(
        val wire: String,
    ) {
        STRICT("Strict"),
        LAX("Lax"),
        NONE("None"),
    }

    init {
        require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "!#$%&'*+-.^_`|~" }) { "bad cookie name" }
        require(value.none { it == ';' || it == '\r' || it == '\n' || it == ' ' }) { "bad cookie value" }
        require(sameSite != SameSite.NONE || secure) { "SameSite=None requires Secure" }
        if (name.startsWith("__Host-")) require(secure && path == "/" && domain == null) { "__Host- prefix rules" }
        if (name.startsWith("__Secure-")) require(secure) { "__Secure- requires Secure" }
    }

    fun serialize(): String =
        buildString {
            append(name).append('=').append(value)
            append("; Path=").append(path)
            domain?.let { append("; Domain=").append(it) }
            maxAgeSeconds?.let { append("; Max-Age=").append(it) }
            if (secure) append("; Secure")
            if (httpOnly) append("; HttpOnly")
            append("; SameSite=").append(sameSite.wire)
        }

    fun expired(): Cookie = copy(value = "", maxAgeSeconds = 0)

    companion object {
        fun parseRequestHeader(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for (part in raw.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim().trim('"')
                if (k.isNotEmpty() && k !in out) out[k] = v
            }
            return out
        }
    }
}

data class HttpRequest(
    val method: HttpMethod,
    val path: String,
    val query: QueryParams = QueryParams(),
    val headers: Headers = Headers(),
    val body: ByteArray = ByteArray(0),
    val remoteAddress: String = "127.0.0.1",
    val scheme: String = "https",
    val host: String = "localhost",
    val receivedAtMs: Long = 0,
    val pathParams: Map<String, String> = emptyMap(),
) {
    val bodyText: String get() = String(body, StandardCharsets.UTF_8)
    val contentType: ContentType? get() = ContentType.parse(headers["Content-Type"])
    val cookies: Map<String, String> get() = Cookie.parseRequestHeader(headers["Cookie"])
    val isSecure get() = scheme == "https" || headers["X-Forwarded-Proto"] == "https"

    fun header(name: String): String? = headers[name]

    fun bearerToken(): String? =
        headers["Authorization"]?.let {
            if (it.startsWith("Bearer ", true)) it.substring(7).trim().ifEmpty { null } else null
        }

    fun withPathParams(p: Map<String, String>) = copy(pathParams = p)

    fun accepts(mime: String): Boolean {
        val accept = headers["Accept"] ?: return true
        return AcceptNegotiation.bestMatch(accept, listOf(mime)) != null
    }

    override fun equals(other: Any?): Boolean =
        other is HttpRequest &&
            method == other.method &&
            path == other.path &&
            query == other.query &&
            headers == other.headers &&
            body.contentEquals(other.body)

    override fun hashCode(): Int = 31 * method.hashCode() + path.hashCode()
}

data class HttpResponse(
    val status: HttpStatus = HttpStatus.OK,
    val headers: Headers = Headers(),
    val body: ByteArray = ByteArray(0),
) {
    val bodyText: String get() = String(body, StandardCharsets.UTF_8)

    fun withHeader(
        name: String,
        value: String,
    ): HttpResponse = copy(headers = headers.copy().set(name, value))

    fun addHeader(
        name: String,
        value: String,
    ): HttpResponse = copy(headers = headers.copy().add(name, value))

    fun withCookie(cookie: Cookie): HttpResponse = addHeader("Set-Cookie", cookie.serialize())

    fun withEtag(etag: String): HttpResponse = withHeader("ETag", etag)

    fun withCacheControl(cc: CacheControl): HttpResponse = withHeader("Cache-Control", cc.serialize())

    override fun equals(other: Any?): Boolean =
        other is HttpResponse &&
            status == other.status &&
            headers == other.headers &&
            body.contentEquals(other.body)

    override fun hashCode(): Int = 31 * status.hashCode() + body.contentHashCode()

    companion object {
        fun json(
            body: String,
            status: HttpStatus = HttpStatus.OK,
        ): HttpResponse =
            HttpResponse(
                status,
                Headers.of("Content-Type" to ContentType.JSON.toString()),
                body.toByteArray(StandardCharsets.UTF_8),
            )

        fun text(
            body: String,
            status: HttpStatus = HttpStatus.OK,
        ): HttpResponse =
            HttpResponse(
                status,
                Headers.of("Content-Type" to ContentType.PLAIN.toString()),
                body.toByteArray(StandardCharsets.UTF_8),
            )

        fun html(
            body: String,
            status: HttpStatus = HttpStatus.OK,
        ): HttpResponse =
            HttpResponse(
                status,
                Headers.of("Content-Type" to ContentType.HTML.toString()),
                body.toByteArray(StandardCharsets.UTF_8),
            )

        fun noContent(): HttpResponse = HttpResponse(HttpStatus.NO_CONTENT)

        fun redirect(
            location: String,
            status: HttpStatus = HttpStatus.SEE_OTHER,
        ): HttpResponse = HttpResponse(status, Headers.of("Location" to location))

        fun notModified(etag: String? = null): HttpResponse {
            var r = HttpResponse(HttpStatus.NOT_MODIFIED)
            if (etag != null) r = r.withEtag(etag)
            return r
        }
    }
}

data class CacheControl(
    val maxAgeSeconds: Long? = null,
    val sharedMaxAgeSeconds: Long? = null,
    val private: Boolean = false,
    val noStore: Boolean = false,
    val noCache: Boolean = false,
    val mustRevalidate: Boolean = false,
    val immutable: Boolean = false,
    val staleWhileRevalidateSeconds: Long? = null,
    val staleIfErrorSeconds: Long? = null,
) {
    fun serialize(): String {
        if (noStore) return "no-store"
        val parts = mutableListOf<String>()
        if (private) {
            parts += "private"
        } else if (maxAgeSeconds != null) {
            parts += "public"
        }
        if (noCache) parts += "no-cache"
        maxAgeSeconds?.let { parts += "max-age=$it" }
        sharedMaxAgeSeconds?.let { parts += "s-maxage=$it" }
        if (mustRevalidate) parts += "must-revalidate"
        if (immutable) parts += "immutable"
        staleWhileRevalidateSeconds?.let { parts += "stale-while-revalidate=$it" }
        staleIfErrorSeconds?.let { parts += "stale-if-error=$it" }
        return parts.joinToString(", ").ifEmpty { "no-cache" }
    }

    companion object {
        val NO_STORE = CacheControl(noStore = true)
        val PRIVATE_NO_CACHE = CacheControl(private = true, noCache = true)

        fun immutableAsset(days: Long = 365) = CacheControl(maxAgeSeconds = days * 86400, immutable = true)

        fun parse(raw: String?): CacheControl {
            if (raw.isNullOrBlank()) return CacheControl()
            var cc = CacheControl()
            for (part in raw.split(',')) {
                val p = part.trim().lowercase()
                val eq = p.indexOf('=')
                val k = if (eq < 0) p else p.substring(0, eq)
                val v = if (eq < 0) null else p.substring(eq + 1).toLongOrNull()
                cc =
                    when (k) {
                        "no-store" -> cc.copy(noStore = true)
                        "no-cache" -> cc.copy(noCache = true)
                        "private" -> cc.copy(private = true)
                        "must-revalidate" -> cc.copy(mustRevalidate = true)
                        "immutable" -> cc.copy(immutable = true)
                        "max-age" -> cc.copy(maxAgeSeconds = v)
                        "s-maxage" -> cc.copy(sharedMaxAgeSeconds = v)
                        "stale-while-revalidate" -> cc.copy(staleWhileRevalidateSeconds = v)
                        "stale-if-error" -> cc.copy(staleIfErrorSeconds = v)
                        else -> cc
                    }
            }
            return cc
        }
    }
}

object ETags {
    fun strong(bytes: ByteArray): String = "\"" + sha256Hex(bytes).take(32) + "\""

    fun strong(text: String): String = strong(text.toByteArray(StandardCharsets.UTF_8))

    fun weak(bytes: ByteArray): String = "W/" + strong(bytes)

    fun matches(
        header: String?,
        etag: String,
        weakComparison: Boolean = true,
    ): Boolean {
        if (header.isNullOrBlank()) return false
        val target = if (weakComparison) etag.removePrefix("W/") else etag
        return header.split(',').any {
            val t = it.trim()
            t == "*" || (if (weakComparison) t.removePrefix("W/") else t) == target
        }
    }

    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(StandardCharsets.UTF_8))

    /** Constant-time comparison for tokens/signatures. */
    fun constantTimeEquals(
        a: String,
        b: String,
    ): Boolean = MessageDigest.isEqual(a.toByteArray(StandardCharsets.UTF_8), b.toByteArray(StandardCharsets.UTF_8))
}

data class ByteRange(
    val start: Long,
    val endInclusive: Long,
) {
    val length get() = endInclusive - start + 1

    fun contentRange(total: Long) = "bytes $start-$endInclusive/$total"
}

sealed interface RangeResult {
    data object None : RangeResult

    data class Single(
        val range: ByteRange,
    ) : RangeResult

    data class Multi(
        val ranges: List<ByteRange>,
    ) : RangeResult

    data object Unsatisfiable : RangeResult
}

object Ranges {
    fun parse(
        header: String?,
        totalSize: Long,
    ): RangeResult {
        if (header.isNullOrBlank() || totalSize <= 0) return RangeResult.None
        val h = header.trim()
        if (!h.startsWith("bytes=", true)) return RangeResult.None
        val out = mutableListOf<ByteRange>()
        for (part in h.substring(6).split(',')) {
            val p = part.trim()
            val dash = p.indexOf('-')
            if (dash < 0) return RangeResult.None
            val a = p.substring(0, dash).trim()
            val b = p.substring(dash + 1).trim()
            val range =
                when {
                    a.isEmpty() -> { // suffix
                        val suffix = b.toLongOrNull() ?: return RangeResult.None
                        if (suffix <= 0) return RangeResult.Unsatisfiable
                        ByteRange(maxOf(0, totalSize - suffix), totalSize - 1)
                    }
                    b.isEmpty() -> {
                        val start = a.toLongOrNull() ?: return RangeResult.None
                        if (start >= totalSize) return RangeResult.Unsatisfiable
                        ByteRange(start, totalSize - 1)
                    }
                    else -> {
                        val start = a.toLongOrNull() ?: return RangeResult.None
                        val end = b.toLongOrNull() ?: return RangeResult.None
                        if (start > end || start >= totalSize) return RangeResult.Unsatisfiable
                        ByteRange(start, minOf(end, totalSize - 1))
                    }
                }
            out += range
        }
        return if (out.size == 1) RangeResult.Single(out[0]) else RangeResult.Multi(out)
    }

    fun slice(
        bytes: ByteArray,
        range: ByteRange,
    ): ByteArray = bytes.copyOfRange(range.start.toInt(), (range.endInclusive + 1).toInt())
}

object AcceptNegotiation {
    data class MediaRange(
        val type: String,
        val subtype: String,
        val q: Double,
        val order: Int,
    ) {
        fun matches(mime: String): Boolean {
            val parts = mime.lowercase().split('/')
            if (parts.size != 2) return false
            return (type == "*" || type == parts[0]) && (subtype == "*" || subtype == parts[1])
        }

        val specificity get() = (if (type != "*") 1 else 0) + (if (subtype != "*") 1 else 0)
    }

    fun parse(accept: String?): List<MediaRange> {
        if (accept.isNullOrBlank()) return listOf(MediaRange("*", "*", 1.0, 0))
        return accept.split(',').mapIndexedNotNull { i, raw ->
            val parts = raw.split(';').map { it.trim() }
            val main = parts[0].lowercase().split('/')
            if (main.size != 2) return@mapIndexedNotNull null
            val q =
                parts
                    .drop(1)
                    .firstOrNull { it.startsWith("q=") }
                    ?.substring(2)
                    ?.toDoubleOrNull()
                    ?.coerceIn(0.0, 1.0) ?: 1.0
            MediaRange(main[0], main[1], q, i)
        }
    }

    fun qualityFor(
        accept: String?,
        mime: String,
    ): Double {
        val ranges = parse(accept).filter { it.matches(mime) }
        if (ranges.isEmpty()) return 0.0
        return ranges.maxWithOrNull(compareBy<MediaRange> { it.specificity }.thenBy { -it.order })?.q ?: 0.0
    }

    fun bestMatch(
        accept: String?,
        offered: List<String>,
    ): String? =
        offered
            .map { it to qualityFor(accept, it) }
            .filter { it.second > 0 }
            .maxWithOrNull(
                compareBy<Pair<String, Double>> { it.second }
                    .thenBy { -offered.indexOf(it.first) },
            )?.first

    fun acceptsEncoding(
        header: String?,
        encoding: String,
    ): Boolean {
        if (header.isNullOrBlank()) return encoding == "identity"
        var starQ: Double? = null
        for (part in header.split(',')) {
            val pieces = part.split(';').map { it.trim() }
            val q =
                pieces
                    .drop(1)
                    .firstOrNull { it.startsWith("q=") }
                    ?.substring(2)
                    ?.toDoubleOrNull() ?: 1.0
            if (pieces[0].equals(encoding, true)) return q > 0
            if (pieces[0] == "*") starQ = q
        }
        return (starQ ?: 0.0) > 0 || encoding == "identity"
    }
}

/** Deterministic seeded RNG (SplitMix64) for ids/tokens in tests; production injects secure bytes. */
class SeededRandom(
    seed: Long,
) {
    private var state: Long = seed

    fun nextLong(): Long {
        state += -7046029254386353131L
        var z = state
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    fun nextInt(bound: Int): Int {
        require(bound > 0)
        return ((nextLong() ushr 1) % bound).toInt()
    }

    fun nextBytes(n: Int): ByteArray {
        val out = ByteArray(n)
        var i = 0
        while (i < n) {
            var v = nextLong()
            repeat(8) {
                if (i < n) out[i++] = v.toByte()
                v = v ushr 8
            }
        }
        return out
    }

    fun hex(nBytes: Int): String = nextBytes(nBytes).joinToString("") { "%02x".format(it) }

    fun token(
        prefix: String = "",
        nBytes: Int = 24,
    ): String = prefix + base64Url(nextBytes(nBytes))

    companion object {
        fun base64Url(bytes: ByteArray): String =
            java.util.Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(bytes)

        fun base64UrlDecode(s: String): ByteArray? =
            try {
                java.util.Base64
                    .getUrlDecoder()
                    .decode(s)
            } catch (e: IllegalArgumentException) {
                null
            }
    }
}
