package com.rotalex.videostudio.core.engine.web

/** OpenAPI generation from the route table + the Ktor adapter contract (#90).
 *
 *  Library decision (declared in docs/numero-90.md): Ktor Server (JetBrains,
 *  Apache-2.0) with Netty/CIO engine, ktor-server-sse for progress, content
 *  negotiation via kotlinx.serialization. Nothing in this package imports Ktor:
 *  [HttpServerAdapter] is the seam, [FakeHttpServer] is the tested fake, and
 *  [KtorAdapterSpec] emits the exact wiring the repo-side module must implement.
 *  That keeps this package compilable standalone and the framework replaceable
 *  (http4k/Javalin were the evaluated alternatives). */

object OpenApiGenerator {
    fun generate(
        router: Router,
        title: String,
        version: String,
        serverUrl: String = "/api/v1",
    ): JsonObject {
        val paths = LinkedHashMap<String, JsonValue>()
        val grouped = router.all().groupBy { openApiPath(it.pattern) }
        for ((path, routes) in grouped.toSortedMap()) {
            val ops = LinkedHashMap<String, JsonValue>()
            for (route in routes) ops[route.method.wire.lowercase()] = operation(route)
            paths[path] = JsonObject(ops)
        }
        return jsonObj {
            "openapi" to "3.1.0"
            "info" to
                jsonObj {
                    "title" to title
                    "version" to version
                    "description" to "Deterministic video factory API. Errors are RFC 9457 problem+json."
                }
            "servers" to jsonArr(listOf(jsonObj { "url" to serverUrl }))
            "paths" to JsonObject(paths)
            "components" to
                jsonObj {
                    "securitySchemes" to
                        jsonObj {
                            "sessionCookie" to
                                jsonObj {
                                    "type" to "apiKey"
                                    "in" to "cookie"
                                    "name" to "__Host-vs_session"
                                }
                            "apiKey" to
                                jsonObj {
                                    "type" to "http"
                                    "scheme" to "bearer"
                                    "description" to "vsk_live_... API key"
                                }
                        }
                    "schemas" to schemas()
                    "responses" to
                        jsonObj {
                            "Problem" to
                                jsonObj {
                                    "description" to "RFC 9457 problem"
                                    "content" to
                                        jsonObj {
                                            "application/problem+json" to
                                                jsonObj {
                                                    "schema" to jsonObj { "\$ref" to "#/components/schemas/Problem" }
                                                }
                                        }
                                }
                        }
                }
        }
    }

    fun openApiPath(pattern: RoutePattern): String =
        "/" +
            pattern.segments
                .joinToString("/") {
                    when (it) {
                        is Segment.Static -> it.value
                        is Segment.Param -> "{${it.name}}"
                        is Segment.Wildcard -> "{${it.name}}"
                    }
                }.trim('/')

    private fun operation(route: Route): JsonObject =
        jsonObj {
            "operationId" to route.name
            if (route.description.isNotEmpty()) "summary" to route.description
            "tags" to jsonArr(listOf(JsonString(route.name.substringBefore('.'))))
            val params =
                route.pattern.segments.mapNotNull { seg ->
                    when (seg) {
                        is Segment.Param ->
                            jsonObj {
                                "name" to seg.name
                                "in" to "path"
                                "required" to true
                                "schema" to
                                    jsonObj {
                                        "type" to if (seg.constraint == ParamConstraint.INT) "integer" else "string"
                                        if (seg.constraint == ParamConstraint.SLUG) {
                                            "pattern" to "^[a-z0-9]+(-[a-z0-9]+)*$"
                                        }
                                    }
                            }
                        is Segment.Wildcard ->
                            jsonObj {
                                "name" to seg.name
                                "in" to "path"
                                "required" to true
                                "schema" to jsonObj { "type" to "string" }
                            }
                        is Segment.Static -> null
                    }
                }
            if (params.isNotEmpty()) "parameters" to jsonArr(params)
            if (route.method in setOf(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH)) {
                "requestBody" to
                    jsonObj {
                        "required" to false
                        "content" to
                            jsonObj {
                                "application/json" to
                                    jsonObj {
                                        "schema" to jsonObj { "type" to "object" }
                                    }
                            }
                    }
            }
            "responses" to
                jsonObj {
                    val ok =
                        when {
                            route.name.endsWith(".create") || route.name.contains("duplicate") -> "201"
                            route.method == HttpMethod.DELETE -> "204"
                            route.name.startsWith("renders.create") || route.name.endsWith(".retry") -> "202"
                            else -> "200"
                        }
                    ok to
                        jsonObj {
                            "description" to "OK"
                            if (ok != "204") {
                                "content" to
                                    jsonObj {
                                        val isSse = route.name.endsWith("events") || route.name.endsWith("Events")
                                        (if (isSse) "text/event-stream" else "application/json") to
                                            jsonObj {
                                                "schema" to jsonObj { "type" to if (isSse) "string" else "object" }
                                            }
                                    }
                            }
                        }
                    "400" to jsonObj { "\$ref" to "#/components/responses/Problem" }
                    "401" to jsonObj { "\$ref" to "#/components/responses/Problem" }
                    "403" to jsonObj { "\$ref" to "#/components/responses/Problem" }
                    "404" to jsonObj { "\$ref" to "#/components/responses/Problem" }
                    "409" to jsonObj { "\$ref" to "#/components/responses/Problem" }
                    "422" to jsonObj { "\$ref" to "#/components/responses/Problem" }
                    "429" to jsonObj { "\$ref" to "#/components/responses/Problem" }
                }
            when (route.auth) {
                AuthRequirement.PUBLIC -> Unit
                AuthRequirement.API_KEY ->
                    "security" to
                        jsonArr(
                            listOf(
                                jsonObj { "apiKey" to jsonArr(emptyList()) },
                            ),
                        )
                AuthRequirement.SESSION_OR_API_KEY ->
                    "security" to
                        jsonArr(
                            listOf(
                                jsonObj { "sessionCookie" to jsonArr(emptyList()) },
                                jsonObj { "apiKey" to jsonArr(emptyList()) },
                            ),
                        )
                else ->
                    "security" to
                        jsonArr(
                            listOf(
                                jsonObj { "sessionCookie" to jsonArr(emptyList()) },
                            ),
                        )
            }
            route.deprecatedSince?.let { "deprecated" to true }
        }

    private fun schemas(): JsonObject {
        fun obj(
            vararg props: Pair<String, String>,
            required: List<String> = emptyList(),
        ) = jsonObj {
            "type" to "object"
            "properties" to jsonObj { props.forEach { (k, t) -> k to jsonObj { "type" to t } } }
            if (required.isNotEmpty()) "required" to required.toJsonArray()
        }
        return jsonObj {
            "Problem" to
                obj(
                    Pair("type", "string"),
                    Pair("title", "string"),
                    Pair("status", "integer"),
                    Pair("code", "string"),
                    Pair("detail", "string"),
                    Pair("requestId", "string"),
                    required = listOf("type", "title", "status", "code"),
                )
            "Account" to
                obj(
                    Pair("id", "string"),
                    Pair("slug", "string"),
                    Pair("name", "string"),
                    Pair("plan", "string"),
                    Pair("role", "string"),
                    required = listOf("id", "slug", "name"),
                )
            "Project" to
                obj(
                    Pair("id", "string"),
                    Pair("accountId", "string"),
                    Pair("name", "string"),
                    Pair("slug", "string"),
                    Pair("status", "string"),
                    Pair("videoCount", "integer"),
                    Pair("version", "integer"),
                    required = listOf("id", "name", "slug"),
                )
            "Video" to
                obj(
                    Pair("id", "string"),
                    Pair("projectId", "string"),
                    Pair("title", "string"),
                    Pair("status", "string"),
                    Pair("width", "integer"),
                    Pair("height", "integer"),
                    Pair("fps", "integer"),
                    Pair("durationMs", "integer"),
                    Pair("version", "integer"),
                    required = listOf("id", "title"),
                )
            "RenderJob" to
                obj(
                    Pair("id", "string"),
                    Pair("videoId", "string"),
                    Pair("status", "string"),
                    Pair("framesDone", "integer"),
                    Pair("framesTotal", "integer"),
                    Pair("fraction", "number"),
                    required = listOf("id", "status"),
                )
            "Asset" to
                obj(
                    Pair("id", "string"),
                    Pair("name", "string"),
                    Pair("kind", "string"),
                    Pair("mimeType", "string"),
                    Pair("sizeBytes", "integer"),
                    Pair("sha256", "string"),
                    required = listOf("id", "name"),
                )
            "Page" to
                obj(
                    Pair("items", "array"),
                    Pair("nextCursor", "string"),
                    Pair("total", "integer"),
                    Pair("limit", "integer"),
                    Pair("hasMore", "boolean"),
                    required = listOf("items"),
                )
        }
    }

    /** Route-table lint used in CI: names, descriptions for public routes, SSE naming. */
    fun lint(router: Router): List<String> {
        val issues = mutableListOf<String>()
        for (route in router.all()) {
            if (!route.name.matches(Regex("[a-zA-Z]+(\\.[a-zA-Z]+)+"))) {
                issues += "route name not dotted: ${route.name}"
            }
            if (route.auth == AuthRequirement.PUBLIC &&
                route.description.isEmpty() &&
                !route.name.startsWith("system.")
            ) {
                issues += "public route without description: ${route.name}"
            }
            if (route.pattern.raw.contains("//")) issues += "double slash: ${route.name}"
        }
        val dupes =
            router
                .all()
                .groupBy { it.method to it.pattern.raw }
                .filter { it.value.size > 1 }
                .keys
        dupes.forEach { issues += "duplicate route: ${it.first} ${it.second}" }
        return issues
    }
}

data class ServerConfig(
    val host: String = "127.0.0.1",
    val port: Int = 8080,
    val publicBaseUrl: String = "http://127.0.0.1:8080",
    val trustProxy: Boolean = false,
    val maxBodyBytes: Long = 8 * 1024 * 1024,
    val requestTimeoutMs: Long = 30_000,
    val sseHeartbeatMs: Long = 15_000,
    val corsOrigins: Set<String> = setOf("http://127.0.0.1:5173"),
    val engine: String = "netty",
) {
    fun validate(): List<String> {
        val issues = mutableListOf<String>()
        if (port !in 0..65535) issues += "port out of range"
        if (engine !in setOf("netty", "cio", "jetty")) issues += "unknown engine $engine"
        if (publicBaseUrl.startsWith("http://") &&
            !publicBaseUrl.contains("127.0.0.1") &&
            !publicBaseUrl.contains("localhost")
        ) {
            issues += "public base URL should be https outside localhost"
        }
        if (maxBodyBytes < 1024) issues += "maxBodyBytes too small"
        if (sseHeartbeatMs < 1000) issues += "sseHeartbeatMs too small"
        return issues
    }

    companion object {
        /** Env-style parsing with declared defaults; unknown keys are reported. */
        fun fromEnv(env: Map<String, String>): Pair<ServerConfig, List<String>> {
            val known =
                setOf(
                    "VS_HOST",
                    "VS_PORT",
                    "VS_PUBLIC_URL",
                    "VS_TRUST_PROXY",
                    "VS_MAX_BODY_BYTES",
                    "VS_ENGINE",
                    "VS_CORS_ORIGINS",
                )
            val unknown = env.keys.filter { it.startsWith("VS_") && it !in known }
            val config =
                ServerConfig(
                    host = env["VS_HOST"] ?: "127.0.0.1",
                    port = env["VS_PORT"]?.toIntOrNull() ?: 8080,
                    publicBaseUrl = env["VS_PUBLIC_URL"] ?: "http://127.0.0.1:8080",
                    trustProxy = env["VS_TRUST_PROXY"] == "true",
                    maxBodyBytes = env["VS_MAX_BODY_BYTES"]?.toLongOrNull() ?: 8 * 1024 * 1024,
                    engine = env["VS_ENGINE"] ?: "netty",
                    corsOrigins =
                        env["VS_CORS_ORIGINS"]
                            ?.split(',')
                            ?.map { it.trim() }
                            ?.filter { it.isNotEmpty() }
                            ?.toSet()
                            ?: setOf("http://127.0.0.1:5173"),
                )
            return config to unknown.map { "unknown env var $it" }
        }
    }
}

/** The seam a real framework implements. Handlers never see framework types. */
interface HttpServerAdapter {
    val name: String

    fun start(
        config: ServerConfig,
        dispatch: (HttpRequest) -> HttpResponse,
    )

    fun stop(graceMs: Long)

    val isRunning: Boolean
    val boundPort: Int?
}

/** Tested fake: dispatch in-process, record lifecycle. Also used by UI tests. */
class FakeHttpServer : HttpServerAdapter {
    override val name = "fake"
    private var dispatchFn: ((HttpRequest) -> HttpResponse)? = null
    override var isRunning: Boolean = false
        private set
    override var boundPort: Int? = null
        private set
    var requestsServed: Long = 0
        private set
    var lastConfig: ServerConfig? = null
        private set

    override fun start(
        config: ServerConfig,
        dispatch: (HttpRequest) -> HttpResponse,
    ) {
        check(!isRunning) { "already running" }
        val issues = config.validate()
        require(issues.isEmpty()) { issues.joinToString("; ") }
        dispatchFn = dispatch
        isRunning = true
        boundPort = if (config.port == 0) 49152 else config.port
        lastConfig = config
    }

    override fun stop(graceMs: Long) {
        isRunning = false
        boundPort = null
        dispatchFn = null
    }

    fun handle(request: HttpRequest): HttpResponse {
        check(isRunning) { "server not running" }
        requestsServed++
        return dispatchFn!!(request)
    }

    fun get(
        path: String,
        headers: Headers = Headers(),
    ): HttpResponse =
        handle(
            HttpRequest(
                HttpMethod.GET,
                path.substringBefore('?'),
                QueryParams.parse(path.substringAfter('?', "")),
                headers,
            ),
        )

    fun postJson(
        path: String,
        json: String,
        headers: Headers = Headers(),
    ): HttpResponse {
        val h = headers.copy()
        if (!h.contains("Content-Type")) {
            h.set("Content-Type", "application/json")
        }
        return handle(
            HttpRequest(
                HttpMethod.POST,
                path,
                headers = h,
                body = json.toByteArray(Charsets.UTF_8),
            ),
        )
    }
}

/** Declarative spec of the Ktor wiring, generated so the repo-side module is a
 *  mechanical transcription and reviewers can diff intent vs implementation. */
object KtorAdapterSpec {
    data class Dependency(
        val coordinates: String,
        val purpose: String,
    )

    val dependencies =
        listOf(
            Dependency("io.ktor:ktor-server-core", "routing, application pipeline"),
            Dependency("io.ktor:ktor-server-netty", "production engine (CIO for native)"),
            Dependency("io.ktor:ktor-server-sse", "Server-Sent Events progress streams"),
            Dependency("io.ktor:ktor-server-content-negotiation", "JSON via kotlinx.serialization"),
            Dependency("io.ktor:ktor-serialization-kotlinx-json", "serialization bridge"),
            Dependency("io.ktor:ktor-server-cors", "CORS (policy defined in CorsConfig)"),
            Dependency("io.ktor:ktor-server-status-pages", "problem+json error rendering"),
            Dependency("io.ktor:ktor-server-rate-limit", "rate limiting (buckets defined here)"),
            Dependency("io.ktor:ktor-server-call-logging", "access log (entry model here)"),
            Dependency("io.ktor:ktor-server-compression", "gzip/deflate"),
            Dependency("io.ktor:ktor-server-conditional-headers", "ETag / Last-Modified"),
            Dependency("io.ktor:ktor-server-partial-content", "range responses for media"),
            Dependency("io.ktor:ktor-server-default-headers", "security headers baseline"),
            Dependency("io.ktor:ktor-server-forwarded-header", "X-Forwarded-* behind tunnel/VPS proxy"),
        )

    fun gradleSnippet(version: String = "3.2.0"): String =
        buildString {
            appendLine("// Ktor adapter module (repo-side). Versions pinned in the version catalog.")
            dependencies.forEach { appendLine("implementation(\"${it.coordinates}:$version\") // ${it.purpose}") }
        }

    /** Ktor route registration sketch generated from the real table. */
    fun routeSketch(router: Router): String =
        buildString {
            appendLine("// Generated from Router table; handlers delegate to FactoryApi.dispatch.")
            appendLine("fun Application.factoryRoutes(api: FactoryApi, router: Router) {")
            appendLine("    install(SSE)")
            appendLine("    routing {")
            for (route in router.all()) {
                val ktorPath =
                    route.pattern.segments.joinToString("/", prefix = "/") { seg ->
                        when (seg) {
                            is Segment.Static -> seg.value
                            is Segment.Param -> "{${seg.name}}"
                            is Segment.Wildcard -> "{${seg.name}...}"
                        }
                    }
                val isSse = route.name.endsWith("events") || route.name.endsWith("Events")
                if (isSse) {
                    appendLine("        sse(\"$ktorPath\") { /* ${route.name}: stream hub subscription */ }")
                } else {
                    appendLine("        ${route.method.wire.lowercase()}(\"$ktorPath\") { /* ${route.name} */ }")
                }
            }
            appendLine("    }")
            appendLine("}")
        }

    fun pluginChecklist(): List<String> =
        listOf(
            "ContentNegotiation with kotlinx Json (ignoreUnknownKeys=false to match Validator)",
            "StatusPages mapping ApiException -> problem+json, no stack traces to clients",
            "CORS from CorsConfig; credentials only with explicit origins",
            "RateLimit keyed by userId or IP using TokenBucket parameters",
            "SSE heartbeat from SseHub.heartbeatIntervalMs; send stream.ready first",
            "Compression gzip only; SSE responses excluded",
            "ConditionalHeaders + PartialContent for asset/static responses",
            "ForwardedHeaders only when ServerConfig.trustProxy is true",
            "CallLogging with redactedPath(); never log Authorization or Cookie",
            "Graceful shutdown: stop accepting, drain SSE with stream.closing, then stop engine",
        )
}
