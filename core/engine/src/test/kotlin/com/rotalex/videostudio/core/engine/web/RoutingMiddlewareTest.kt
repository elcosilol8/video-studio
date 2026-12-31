package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RoutingTest {
    private fun router(): Router {
        val r = Router()
        r.get("projects.list", "/accounts/:accountId<id>/projects") { HttpResponse.text("list") }
        r.get("projects.get", "/accounts/:accountId<id>/projects/:projectId<id>") {
            HttpResponse.text(it.param("projectId"))
        }
        r.get("projects.bySlug", "/accounts/:accountId<id>/projects/by-slug/:slug<slug>") {
            HttpResponse.text("slug:" + it.param("slug"))
        }
        r.post("projects.create", "/accounts/:accountId<id>/projects") {
            HttpResponse.text("created")
        }
        r.get("files.get", "/files/*path") { HttpResponse.text(it.param("path")) }
        r.get("root", "/") { HttpResponse.text("root") }
        return r
    }

    @Test fun matchesParamsAndConstraints() {
        val match = router().match(HttpMethod.GET, "/accounts/acc_1/projects/prj_2")
        assertTrue(match is MatchResult.Found)
        val found = match as MatchResult.Found
        assertEquals("projects.get", found.route.name)
        assertEquals("acc_1", found.params["accountId"])
        assertEquals("prj_2", found.params["projectId"])
        // id constraint rejects slugs with dashes at that position? prj-2 is not an id
        val bad = router().match(HttpMethod.GET, "/accounts/acc_1/projects/not an id!")
        assertTrue(bad is MatchResult.NotFound)
    }

    @Test fun staticBeatsParam() {
        val match =
            router().match(
                HttpMethod.GET,
                "/accounts/acc_1/projects/by-slug/mi-proyecto",
            ) as MatchResult.Found
        assertEquals("projects.bySlug", match.route.name)
        assertEquals("mi-proyecto", match.params["slug"])
    }

    @Test fun methodNotAllowedListsAllow() {
        val match = router().match(HttpMethod.DELETE, "/accounts/acc_1/projects")
        assertTrue(match is MatchResult.MethodNotAllowed)
        val allowed = (match as MatchResult.MethodNotAllowed).allowed
        assertTrue(HttpMethod.GET in allowed)
        assertTrue(HttpMethod.POST in allowed)
        assertTrue(HttpMethod.HEAD in allowed)
    }

    @Test fun headFallsBackToGet() {
        val match = router().match(HttpMethod.HEAD, "/accounts/acc_1/projects")
        assertTrue(match is MatchResult.Found)
    }

    @Test fun wildcardCapturesRest() {
        val match = router().match(HttpMethod.GET, "/files/a/b/c.txt") as MatchResult.Found
        assertEquals("a/b/c.txt", match.params["path"])
        val empty = router().match(HttpMethod.GET, "/files") as MatchResult.Found
        assertEquals("", empty.params["path"])
    }

    @Test fun reverseRouting() {
        val r = router()
        assertEquals(
            "/accounts/acc_1/projects/prj_2",
            r.urlFor("projects.get", mapOf("accountId" to "acc_1", "projectId" to "prj_2")),
        )
        assertEquals(
            "/accounts/acc_1/projects?limit=10",
            r.urlFor(
                "projects.list",
                mapOf("accountId" to "acc_1"),
                QueryParams.of("limit" to "10"),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            r.urlFor("projects.get", mapOf("accountId" to "acc_1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            r.urlFor("nope")
        }
    }

    @Test fun conflictsDetectedAtRegistration() {
        val r = Router()
        r.get("a.one", "/things/:id") { HttpResponse.text("1") }
        assertThrows(IllegalArgumentException::class.java) {
            r.get("a.two", "/things/:other") { HttpResponse.text("2") }
        }
        // different method is fine; static sibling is fine (precedence resolves)
        r.post("a.create", "/things/:id") { HttpResponse.text("3") }
        r.get("a.special", "/things/special") { HttpResponse.text("4") }
        assertThrows(IllegalArgumentException::class.java) {
            r.get("a.one", "/other") { HttpResponse.text("5") }
        }
    }

    @Test fun patternValidation() {
        assertThrows(IllegalArgumentException::class.java) { RoutePattern.parse("no-slash") }
        assertThrows(IllegalArgumentException::class.java) { RoutePattern.parse("/x/*rest/more") }
        assertThrows(IllegalArgumentException::class.java) { RoutePattern.parse("/x/:id/:id") }
        assertThrows(IllegalArgumentException::class.java) { RoutePattern.parse("/x/:id<nope>") }
        assertThrows(IllegalArgumentException::class.java) { RoutePattern.parse("/x/pre-:id") }
    }

    @Test fun pathNormalization() {
        assertEquals("/a/b", Router.normalizePath("//a///b/"))
        assertEquals("/a/c", Router.normalizePath("/a/b/../c"))
        assertEquals("/", Router.normalizePath("/../.."))
        assertEquals("/a", Router.normalizePath("/a?x=1#frag"))
    }

    @Test fun apiVersioning() {
        val versioning = ApiVersioning(1, listOf(ApiVersion(1), ApiVersion(2, "2027-01-01", "2027-07-01")))
        val (version, path) = versioning.extract("/api/v1/projects")
        assertEquals(1, version!!.major)
        assertEquals("/projects", path)
        val (missing, _) = versioning.extract("/api/v9/projects")
        assertNull(missing)
        val decorated =
            versioning.decorate(
                HttpResponse.text("x"),
                ApiVersion(2, "2027-01-01", "2027-07-01"),
            )
        assertEquals("2", decorated.headers["API-Version"])
        assertEquals("2027-07-01", decorated.headers["Sunset"])
    }

    @Test fun percentEncodedParamsDecoded() {
        val r = Router()
        r.get("search", "/search/:term") { HttpResponse.text(it.param("term")) }
        val match = r.match(HttpMethod.GET, "/search/hola%20mundo") as MatchResult.Found
        assertEquals("hola mundo", match.params["term"])
    }
}

class MiddlewareTest {
    private fun ctx(
        method: HttpMethod = HttpMethod.GET,
        path: String = "/x",
        headers: Headers = Headers(),
        body: ByteArray = ByteArray(0),
        nowMs: Long = 1000,
    ): RequestContext =
        RequestContext(
            HttpRequest(method, path, headers = headers, body = body),
            emptyMap(),
            nowMs = nowMs,
        )

    @Test fun pipelineOrderAndShortCircuit() {
        val order = mutableListOf<String>()
        val pipeline =
            Pipeline.of(
                { c, next ->
                    order += "a-in"
                    val r = next(c)
                    order += "a-out"
                    r
                },
                { c, next ->
                    order += "b-in"
                    val r = next(c)
                    order += "b-out"
                    r
                },
            ) {
                order += "handler"
                HttpResponse.text("ok")
            }
        assertEquals("ok", pipeline.handle(ctx()).bodyText)
        assertEquals(listOf("a-in", "b-in", "handler", "b-out", "a-out"), order)
        val blocked =
            Pipeline.of({ _, _ -> HttpResponse.text("blocked") }) {
                error("must not run")
            }
        assertEquals("blocked", blocked.handle(ctx()).bodyText)
    }

    @Test fun securityHeaders() {
        val pipeline = Pipeline.of(SecurityHeaders.middleware()) { HttpResponse.text("ok") }
        val secure =
            pipeline.handle(
                RequestContext(
                    HttpRequest(HttpMethod.GET, "/x", scheme = "https"),
                    emptyMap(),
                ),
            )
        assertNotNull(secure.headers["Strict-Transport-Security"])
        assertEquals("nosniff", secure.headers["X-Content-Type-Options"])
        assertTrue(secure.headers["Content-Security-Policy"]!!.contains("frame-ancestors 'none'"))
        val insecure =
            pipeline.handle(
                RequestContext(
                    HttpRequest(HttpMethod.GET, "/x", scheme = "http"),
                    emptyMap(),
                ),
            )
        assertNull(insecure.headers["Strict-Transport-Security"])
    }

    @Test fun corsPreflightAndActual() {
        val config = CorsConfig(setOf("https://app.example.com"))
        val pipeline = Pipeline.of(Cors.middleware(config)) { HttpResponse.text("ok") }
        val preflight =
            pipeline.handle(
                ctx(
                    HttpMethod.OPTIONS,
                    "/x",
                    Headers.of(
                        "Origin" to "https://app.example.com",
                        "Access-Control-Request-Method" to "POST",
                        "Access-Control-Request-Headers" to "Content-Type, X-CSRF-Token",
                    ),
                ),
            )
        assertEquals(204, preflight.status.code)
        assertEquals(
            "https://app.example.com",
            preflight.headers["Access-Control-Allow-Origin"],
        )
        assertEquals("true", preflight.headers["Access-Control-Allow-Credentials"])
        val actual =
            pipeline.handle(
                ctx(
                    headers =
                        Headers.of(
                            "Origin" to "https://app.example.com",
                        ),
                ),
            )
        assertEquals("https://app.example.com", actual.headers["Access-Control-Allow-Origin"])
        val foreign =
            pipeline.handle(
                ctx(
                    headers =
                        Headers.of(
                            "Origin" to "https://evil.example.com",
                        ),
                ),
            )
        assertNull(foreign.headers["Access-Control-Allow-Origin"])
        assertThrows(ApiException::class.java) {
            pipeline.handle(
                ctx(
                    HttpMethod.OPTIONS,
                    "/x",
                    Headers.of(
                        "Origin" to "https://evil.example.com",
                        "Access-Control-Request-Method" to "POST",
                    ),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            CorsConfig(setOf("*"), allowCredentials = true)
        }
    }

    @Test fun corsSubdomainWildcard() {
        val config = CorsConfig(setOf("*.example.com"))
        assertTrue(config.originAllowed("https://app.example.com"))
        assertFalse(config.originAllowed("https://example.com.evil.com"))
    }

    @Test fun tokenBucketRefills() {
        val bucket = TokenBucket(capacity = 10.0, refillPerSecond = 1.0)
        repeat(10) { assertTrue(bucket.tryAcquire(0)) }
        assertFalse(bucket.tryAcquire(0))
        assertEquals(1000, bucket.retryAfterMs(0))
        assertTrue(bucket.tryAcquire(1000))
        assertFalse(bucket.tryAcquire(1000))
        assertEquals(5.0, bucket.remaining(6000), 0.001)
    }

    @Test fun rateLimitMiddleware() {
        val limiter = RateLimiter(capacity = 2.0, refillPerSecond = 0.1)
        val pipeline = Pipeline.of(limiter.middleware({ "ip" })) { HttpResponse.text("ok") }
        assertEquals(200, pipeline.handle(ctx(nowMs = 0)).status.code)
        val second = pipeline.handle(ctx(nowMs = 0))
        assertEquals("0", second.headers["RateLimit-Remaining"])
        val ex = assertThrows(ApiException::class.java) { pipeline.handle(ctx(nowMs = 0)) }
        assertEquals(429, ex.status.code)
        assertNotNull(ex.retryAfterSeconds)
    }

    @Test fun bodyLimitAndJsonContentType() {
        val limited = Pipeline.of(BodyLimit.middleware(10)) { HttpResponse.text("ok") }
        assertThrows(ApiException::class.java) {
            limited.handle(ctx(HttpMethod.POST, body = ByteArray(11)))
        }
        val jsonOnly = Pipeline.of(JsonContentType.middleware()) { HttpResponse.text("ok") }
        assertThrows(ApiException::class.java) {
            jsonOnly.handle(
                ctx(
                    HttpMethod.POST,
                    headers =
                        Headers.of(
                            "Content-Type" to "text/plain",
                        ),
                    body = "hi".toByteArray(),
                ),
            )
        }
        assertEquals(
            200,
            jsonOnly
                .handle(
                    ctx(
                        HttpMethod.POST,
                        headers =
                            Headers.of(
                                "Content-Type" to "application/json",
                            ),
                        body = "{}".toByteArray(),
                    ),
                ).status.code,
        )
    }

    @Test fun conditionalGet() {
        val etag = ETags.strong("body")
        val pipeline =
            Pipeline.of(ConditionalGet.middleware()) {
                HttpResponse.text("body").withEtag(etag)
            }
        val fresh = pipeline.handle(ctx(headers = Headers.of("If-None-Match" to etag)))
        assertEquals(304, fresh.status.code)
        assertEquals(0, fresh.body.size)
        val stale = pipeline.handle(ctx(headers = Headers.of("If-None-Match" to "\"old\"")))
        assertEquals(200, stale.status.code)
    }

    @Test fun compressionNegotiation() {
        val request =
            HttpRequest(
                HttpMethod.GET,
                "/x",
                headers = Headers.of("Accept-Encoding" to "gzip, br"),
            )
        assertEquals("br", CompressionNegotiation.choose(request, 5000))
        assertNull(CompressionNegotiation.choose(request, 100))
        val gzipOnly =
            HttpRequest(
                HttpMethod.GET,
                "/x",
                headers = Headers.of("Accept-Encoding" to "gzip"),
            )
        assertEquals("gzip", CompressionNegotiation.choose(gzipOnly, 5000))
        val original = "hola ".repeat(500).toByteArray()
        val compressed = CompressionNegotiation.gzip(original)
        assertTrue(compressed.size < original.size)
        assertArrayEquals(original, CompressionNegotiation.gunzip(compressed))
        val pipeline =
            Pipeline.of(
                CompressionNegotiation.middleware { _, bytes ->
                    CompressionNegotiation.gzip(bytes)
                },
            ) {
                HttpResponse.text("x".repeat(5000))
            }
        val response =
            pipeline.handle(
                ctx(
                    headers =
                        Headers.of(
                            "Accept-Encoding" to "gzip",
                        ),
                ),
            )
        assertEquals("gzip", response.headers["Content-Encoding"])
    }

    @Test fun errorHandlingRendersProblems() {
        val pipeline =
            Pipeline.of(ErrorHandling.middleware()) {
                throw Problems.notFound("project", "prj_x")
            }
        val response = pipeline.handle(ctx())
        assertProblem(response, 404, "not-found")
        var reported: Throwable? = null
        val crashing =
            Pipeline.of(ErrorHandling.middleware { reported = it }) {
                throw IllegalStateException("boom with secrets")
            }
        val crash = crashing.handle(ctx())
        assertProblem(crash, 500, "internal")
        assertFalse(crash.bodyText.contains("secrets"))
        assertNotNull(reported)
    }

    @Test fun idempotencyReplayAndConflict() {
        val store = IdempotencyStore()
        var calls = 0
        val pipeline =
            Pipeline.of(store.middleware()) {
                calls++
                HttpResponse.json("""{"n":$calls}""", HttpStatus.CREATED)
            }
        val headers = Headers.of("Idempotency-Key" to "key-12345678")
        val first =
            pipeline.handle(
                ctx(
                    HttpMethod.POST,
                    "/renders",
                    headers,
                    "{}".toByteArray(),
                    nowMs = 0,
                ),
            )
        val replay =
            pipeline.handle(
                ctx(
                    HttpMethod.POST,
                    "/renders",
                    headers,
                    "{}".toByteArray(),
                    nowMs = 1000,
                ),
            )
        assertEquals(1, calls)
        assertEquals(first.bodyText, replay.bodyText)
        assertEquals("true", replay.headers["Idempotent-Replay"])
        val ex =
            assertThrows(ApiException::class.java) {
                pipeline.handle(
                    ctx(
                        HttpMethod.POST,
                        "/renders",
                        headers,
                        """{"other":1}""".toByteArray(),
                        nowMs = 2000,
                    ),
                )
            }
        assertEquals("idempotency-key-reuse", ex.code)
        // failures are not stored: a retry may succeed
        var fail = true
        val flaky =
            Pipeline.of(store.middleware()) {
                if (fail) {
                    fail = false
                    throw Problems.unavailable()
                }
                HttpResponse.json("{}")
            }
        assertThrows(ApiException::class.java) {
            flaky.handle(ctx(HttpMethod.POST, "/other", headers, "{}".toByteArray(), nowMs = 0))
        }
        assertEquals(
            200,
            flaky
                .handle(
                    ctx(
                        HttpMethod.POST,
                        "/other",
                        headers,
                        "{}".toByteArray(),
                        nowMs = 1,
                    ),
                ).status.code,
        )
    }

    @Test fun accessLogRedactsIds() {
        val entries = mutableListOf<AccessLogEntry>()
        var tick = 0L
        val pipeline =
            Pipeline.of(
                AccessLog.middleware({ entries += it }, {
                    tick += 5
                    tick
                }),
            ) {
                HttpResponse.text("ok")
            }
        pipeline.handle(ctx(path = "/accounts/acc_123456789/projects"))
        assertEquals(1, entries.size)
        assertEquals("/accounts/:id/projects", entries[0].redactedPath())
        assertEquals(200, entries[0].status)
    }

    @Test fun requestIds() {
        val pipeline =
            Pipeline.of(RequestIds.middleware(SeededRandom(3))) {
                HttpResponse.text("ok")
            }
        val generated = pipeline.handle(ctx())
        assertTrue(generated.headers["X-Request-Id"]!!.startsWith("req_"))
        val echoed = pipeline.handle(ctx(headers = Headers.of("X-Request-Id" to "trace-1234")))
        assertEquals("trace-1234", echoed.headers["X-Request-Id"])
        val bad = pipeline.handle(ctx(headers = Headers.of("X-Request-Id" to "bad id with spaces!!")))
        assertTrue(bad.headers["X-Request-Id"]!!.startsWith("req_"))
    }
}
