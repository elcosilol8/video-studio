package com.rotalex.videostudio.core.engine.web

/** Router (#90): segment patterns with typed params, wildcards, precedence
 *  (static > typed param > param > wildcard), conflict detection at registration,
 *  reverse routing, and 405/Allow computation. Framework-free: the Ktor adapter
 *  registers the same table; the fake server dispatches through it directly. */

sealed interface Segment {
    data class Static(
        val value: String,
    ) : Segment

    data class Param(
        val name: String,
        val constraint: ParamConstraint = ParamConstraint.ANY,
    ) : Segment

    data class Wildcard(
        val name: String,
    ) : Segment

    val rank: Int get() =
        when (this) {
            is Static -> 3
            is Param -> if (constraint == ParamConstraint.ANY) 1 else 2
            is Wildcard -> 0
        }
}

enum class ParamConstraint(
    val test: (String) -> Boolean,
    val label: String,
) {
    ANY({ it.isNotEmpty() }, "any"),
    ID({ Validator.ID_RE.matches(it) }, "id"),
    SLUG({ Validator.SLUG_RE.matches(it) }, "slug"),
    INT({ it.toLongOrNull() != null }, "int"),
    UUID({ it.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) }, "uuid"),
}

class RoutePattern private constructor(
    val raw: String,
    val segments: List<Segment>,
) {
    val paramNames: List<String> =
        segments.mapNotNull {
            when (it) {
                is Segment.Param -> it.name
                is Segment.Wildcard -> it.name
                is Segment.Static -> null
            }
        }

    fun match(path: String): Map<String, String>? {
        val parts = splitPath(path)
        val params = LinkedHashMap<String, String>()
        var i = 0
        for (seg in segments) {
            when (seg) {
                is Segment.Wildcard -> {
                    params[seg.name] = parts.drop(i).joinToString("/")
                    return params
                }
                is Segment.Static -> {
                    if (i >= parts.size || parts[i] != seg.value) return null
                    i++
                }
                is Segment.Param -> {
                    if (i >= parts.size) return null
                    val decoded = PercentCodec.decode(parts[i]) ?: return null
                    if (!seg.constraint.test(decoded)) return null
                    params[seg.name] = decoded
                    i++
                }
            }
        }
        return if (i == parts.size) params else null
    }

    /** Specificity vector compared lexicographically; longer wins ties. */
    fun specificity(): List<Int> = segments.map { it.rank }

    fun build(params: Map<String, String>): String {
        val sb = StringBuilder()
        for (seg in segments) {
            when (seg) {
                is Segment.Static -> sb.append('/').append(seg.value)
                is Segment.Param -> {
                    val v = params[seg.name] ?: throw IllegalArgumentException("missing param ${seg.name} for $raw")
                    require(seg.constraint.test(v)) { "param ${seg.name}='$v' violates ${seg.constraint.label}" }
                    sb.append('/').append(PercentCodec.encodeSegment(v))
                }
                is Segment.Wildcard -> {
                    val v = params[seg.name] ?: throw IllegalArgumentException("missing wildcard ${seg.name}")
                    if (v.isNotEmpty()) sb.append('/').append(v.split('/').joinToString("/") { PercentCodec.encodeSegment(it) })
                }
            }
        }
        return if (sb.isEmpty()) "/" else sb.toString()
    }

    /** True when both patterns can match a common path with equal specificity (ambiguous). */
    fun conflictsWith(other: RoutePattern): Boolean {
        val a = segments
        val b = other.segments
        var i = 0
        while (true) {
            val sa = a.getOrNull(i)
            val sb = b.getOrNull(i)
            if (sa == null && sb == null) return true
            if (sa is Segment.Wildcard || sb is Segment.Wildcard) {
                // Wildcard loses to anything more specific, so only wildcard/wildcard conflicts.
                return sa is Segment.Wildcard && sb is Segment.Wildcard
            }
            if (sa == null || sb == null) return false
            if (sa is Segment.Static && sb is Segment.Static && sa.value != sb.value) return false
            if (sa.rank != sb.rank) return false // precedence resolves it deterministically
            i++
        }
    }

    override fun toString() = raw

    companion object {
        fun parse(raw: String): RoutePattern {
            require(raw.startsWith("/")) { "route must start with /: $raw" }
            val parts = splitPath(raw)
            val segments =
                parts.mapIndexed { idx, part ->
                    when {
                        part.startsWith("*") -> {
                            require(idx == parts.lastIndex) { "wildcard must be last: $raw" }
                            Segment.Wildcard(part.drop(1).ifEmpty { "rest" })
                        }
                        part.startsWith(":") -> {
                            val body = part.drop(1)
                            val lt = body.indexOf('<')
                            if (lt < 0) {
                                Segment.Param(body)
                            } else {
                                require(body.endsWith(">")) { "bad constraint in $raw" }
                                val name = body.substring(0, lt)
                                val label = body.substring(lt + 1, body.length - 1)
                                val c =
                                    ParamConstraint.entries.firstOrNull { it.label == label }
                                        ?: throw IllegalArgumentException("unknown constraint '$label' in $raw")
                                Segment.Param(name, c)
                            }
                        }
                        part.contains(':') || part.contains('*') ->
                            throw IllegalArgumentException("partial-segment params not supported: $raw")
                        else -> Segment.Static(part)
                    }
                }
            val names =
                segments.mapNotNull {
                    when (it) {
                        is Segment.Param -> it.name
                        is Segment.Wildcard -> it.name
                        else -> null
                    }
                }
            require(names.size == names.toSet().size) { "duplicate param name in $raw" }
            require(names.all { it.matches(Regex("[A-Za-z][A-Za-z0-9_]*")) }) { "bad param name in $raw" }
            return RoutePattern(raw, segments)
        }

        fun splitPath(path: String): List<String> = path.trim().trim('/').let { if (it.isEmpty()) emptyList() else it.split('/') }
    }
}

data class Route(
    val name: String,
    val method: HttpMethod,
    val pattern: RoutePattern,
    val handler: (RequestContext) -> HttpResponse,
    val auth: AuthRequirement = AuthRequirement.SESSION,
    val scopes: Set<String> = emptySet(),
    val description: String = "",
    val requestSchema: String? = null,
    val responseSchema: String? = null,
    val deprecatedSince: String? = null,
)

enum class AuthRequirement { PUBLIC, SESSION, SESSION_OR_API_KEY, API_KEY, ADMIN }

class RequestContext(
    val request: HttpRequest,
    val params: Map<String, String>,
    var principal: Principal? = null,
    val requestId: String = "",
    val nowMs: Long = 0,
    val attributes: MutableMap<String, Any?> = mutableMapOf(),
) {
    fun param(name: String): String =
        params[name]
            ?: throw Problems.badRequest("missing path param $name")

    fun query(name: String): String? = request.query[name]

    fun jsonBody(): JsonObject {
        val ct = request.contentType
        if (ct != null && !ct.isJson) throw Problems.unsupportedMedia("application/json")
        if (request.body.isEmpty()) return JsonObject(linkedMapOf())
        val parsed =
            try {
                JsonParser.parse(request.bodyText)
            } catch (
                e: JsonParseException,
            ) {
                throw Problems.badRequest("invalid JSON: ${e.message}", "invalid-json")
            }
        return parsed.asObject() ?: throw Problems.badRequest("JSON object expected", "invalid-json")
    }

    fun requirePrincipal(): Principal = principal ?: throw Problems.unauthorized()

    fun etagMatches(etag: String): Boolean = ETags.matches(request.header("If-None-Match"), etag)

    fun requireIfMatch(currentEtag: String) {
        val header = request.header("If-Match") ?: return
        if (!ETags.matches(header, currentEtag, weakComparison = false)) throw Problems.precondition()
    }
}

sealed interface MatchResult {
    data class Found(
        val route: Route,
        val params: Map<String, String>,
    ) : MatchResult

    data class MethodNotAllowed(
        val allowed: List<HttpMethod>,
    ) : MatchResult

    data object NotFound : MatchResult
}

class Router {
    private val routes = mutableListOf<Route>()
    private val byName = mutableMapOf<String, Route>()

    fun add(route: Route): Router {
        require(route.name !in byName) { "duplicate route name ${route.name}" }
        for (existing in routes) {
            if (existing.method == route.method && existing.pattern.conflictsWith(route.pattern)) {
                throw IllegalArgumentException(
                    "route conflict: ${route.method} ${route.pattern} vs ${existing.method} ${existing.pattern}",
                )
            }
        }
        routes += route
        byName[route.name] = route
        return this
    }

    fun route(
        name: String,
        method: HttpMethod,
        pattern: String,
        auth: AuthRequirement = AuthRequirement.SESSION,
        scopes: Set<String> = emptySet(),
        description: String = "",
        handler: (RequestContext) -> HttpResponse,
    ): Router = add(Route(name, method, RoutePattern.parse(pattern), handler, auth, scopes, description))

    fun get(
        name: String,
        pattern: String,
        auth: AuthRequirement = AuthRequirement.SESSION,
        scopes: Set<String> = emptySet(),
        description: String = "",
        handler: (RequestContext) -> HttpResponse,
    ) = route(name, HttpMethod.GET, pattern, auth, scopes, description, handler)

    fun post(
        name: String,
        pattern: String,
        auth: AuthRequirement = AuthRequirement.SESSION,
        scopes: Set<String> = emptySet(),
        description: String = "",
        handler: (RequestContext) -> HttpResponse,
    ) = route(name, HttpMethod.POST, pattern, auth, scopes, description, handler)

    fun put(
        name: String,
        pattern: String,
        auth: AuthRequirement = AuthRequirement.SESSION,
        scopes: Set<String> = emptySet(),
        description: String = "",
        handler: (RequestContext) -> HttpResponse,
    ) = route(name, HttpMethod.PUT, pattern, auth, scopes, description, handler)

    fun patch(
        name: String,
        pattern: String,
        auth: AuthRequirement = AuthRequirement.SESSION,
        scopes: Set<String> = emptySet(),
        description: String = "",
        handler: (RequestContext) -> HttpResponse,
    ) = route(name, HttpMethod.PATCH, pattern, auth, scopes, description, handler)

    fun delete(
        name: String,
        pattern: String,
        auth: AuthRequirement = AuthRequirement.SESSION,
        scopes: Set<String> = emptySet(),
        description: String = "",
        handler: (RequestContext) -> HttpResponse,
    ) = route(name, HttpMethod.DELETE, pattern, auth, scopes, description, handler)

    fun match(
        method: HttpMethod,
        path: String,
    ): MatchResult {
        val normalized = normalizePath(path)
        val pathMatches = routes.mapNotNull { r -> r.pattern.match(normalized)?.let { r to it } }
        if (pathMatches.isEmpty()) return MatchResult.NotFound
        val methodMatches =
            pathMatches.filter { (r, _) ->
                r.method == method || (method == HttpMethod.HEAD && r.method == HttpMethod.GET)
            }
        if (methodMatches.isEmpty()) {
            val allowed =
                pathMatches
                    .map { it.first.method }
                    .distinct()
                    .let { if (HttpMethod.GET in it && HttpMethod.HEAD !in it) it + HttpMethod.HEAD else it }
            return MatchResult.MethodNotAllowed(allowed.sortedBy { it.ordinal })
        }
        val best = methodMatches.maxWithOrNull { a, b -> compareSpecificity(a.first, b.first) }!!
        return MatchResult.Found(best.first, best.second)
    }

    private fun compareSpecificity(
        a: Route,
        b: Route,
    ): Int {
        val sa = a.pattern.specificity()
        val sb = b.pattern.specificity()
        for (i in 0 until maxOf(sa.size, sb.size)) {
            val d = (sa.getOrNull(i) ?: -1).compareTo(sb.getOrNull(i) ?: -1)
            if (d != 0) return d
        }
        return 0
    }

    fun urlFor(
        name: String,
        params: Map<String, String> = emptyMap(),
        query: QueryParams? = null,
    ): String {
        val route = byName[name] ?: throw IllegalArgumentException("unknown route $name")
        val base = route.pattern.build(params)
        val q = query?.encode().orEmpty()
        return if (q.isEmpty()) base else "$base?$q"
    }

    fun all(): List<Route> = routes.toList()

    fun byName(name: String): Route? = byName[name]

    companion object {
        /** Collapses duplicate slashes and dot segments; rejects traversal above root. */
        fun normalizePath(path: String): String {
            val raw = path.substringBefore('?').substringBefore('#')
            val out = mutableListOf<String>()
            for (part in raw.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> {
                        if (out.isNotEmpty()) out.removeAt(out.lastIndex)
                    }
                    else -> out += part
                }
            }
            return "/" + out.joinToString("/")
        }
    }
}

/** Versioned API prefix handling: /api/v1/... with a deprecation/sunset policy. */
data class ApiVersion(
    val major: Int,
    val deprecatedSince: String? = null,
    val sunset: String? = null,
)

class ApiVersioning(
    val current: Int,
    val supported: List<ApiVersion>,
) {
    fun extract(path: String): Pair<ApiVersion?, String> {
        val m = Regex("^/api/v([0-9]+)(/.*)?$").find(path) ?: return null to path
        val major = m.groupValues[1].toInt()
        val version = supported.firstOrNull { it.major == major }
        return version to (m.groupValues[2].ifEmpty { "/" })
    }

    fun decorate(
        response: HttpResponse,
        version: ApiVersion,
    ): HttpResponse {
        var r = response.withHeader("API-Version", version.major.toString())
        version.deprecatedSince?.let { r = r.withHeader("Deprecation", it) }
        version.sunset?.let { r = r.withHeader("Sunset", it) }
        return r
    }
}
