package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class FactoryApiAuthTest {
    private lateinit var f: Fixture

    @BeforeEach fun setup() {
        f = Fixture()
    }

    @Test fun registerCreatesOwnerAccountAndSession() {
        val response = f.register()
        val body = response.json()
        assertEquals("owner", body.obj("account")!!.string("role"))
        assertEquals("jessica-studio", body.obj("account")!!.string("slug"))
        val me = f.get("/api/v1/auth/me")
        assertStatus(200, me)
        assertEquals("jessica@example.com", me.json().obj("user")!!.string("email"))
        assertEquals(
            1,
            me
                .json()
                .arr("accounts")!!
                .items.size,
        )
    }

    @Test fun registerValidation() {
        val bad =
            f.post(
                "/api/v1/auth/register",
                """{"email":"nope","password":"short","displayName":""}""",
                authenticated = false,
            )
        assertProblem(bad, 422, "validation-failed")
        assertTrue(
            bad
                .json()
                .arr("errors")!!
                .items.size >= 3,
        )
        f.register()
        val duplicate =
            f.post(
                "/api/v1/auth/register",
                """{"email":"jessica@example.com","password":"otra-clave-larga","displayName":"Otra"}""",
                authenticated = false,
            )
        assertProblem(duplicate, 409, "email-taken")
        val unknown =
            f.post(
                "/api/v1/auth/register",
                """{"email":"x@example.com","password":"una-clave-larga","displayName":"X","admin":true}""",
                authenticated = false,
            )
        assertProblem(unknown, 422, "validation-failed")
    }

    @Test fun loginLogoutAndSessionRevocation() {
        f.register()
        val wrong =
            f.post(
                "/api/v1/auth/login",
                """{"email":"jessica@example.com","password":"clave-equivocada"}""",
                authenticated = false,
            )
        assertProblem(wrong, 401, "invalid-credentials")
        val unknownUser =
            f.post(
                "/api/v1/auth/login",
                """{"email":"nadie@example.com","password":"clave-equivocada"}""",
                authenticated = false,
            )
        assertProblem(unknownUser, 401, "invalid-credentials")
        val login =
            f.post(
                "/api/v1/auth/login",
                """{"email":"jessica@example.com","password":"una-clave-larga-1"}""",
                authenticated = false,
            )
        assertStatus(200, login)
        f.captureSession(login)
        assertStatus(200, f.get("/api/v1/auth/me"))
        assertStatus(204, f.post("/api/v1/auth/logout"))
        assertProblem(f.get("/api/v1/auth/me"), 401, "unauthorized")
    }

    @Test fun loginLockoutAfterFailures() {
        f.register()
        repeat(5) {
            f.post(
                "/api/v1/auth/login",
                """{"email":"jessica@example.com","password":"mala-clave-123"}""",
                authenticated = false,
            )
        }
        val locked =
            f.post(
                "/api/v1/auth/login",
                """{"email":"jessica@example.com","password":"una-clave-larga-1"}""",
                authenticated = false,
            )
        assertProblem(locked, 429, "login-locked")
        f.nowMs += 31_000
        val ok =
            f.post(
                "/api/v1/auth/login",
                """{"email":"jessica@example.com","password":"una-clave-larga-1"}""",
                authenticated = false,
            )
        assertStatus(200, ok)
    }

    @Test fun csrfRequiredForMutations() {
        f.register()
        val noCsrf =
            f.request(
                HttpMethod.POST,
                "/api/v1/accounts/${f.accountId}/projects",
                """{"name":"X"}""",
                Headers.of(
                    "Cookie" to
                        "${f.sessions.config.cookieName}=${f.cookie}",
                ),
                authenticated = false,
            )
        assertProblem(noCsrf, 403, "csrf-missing")
        val wrongCsrf =
            f.post(
                "/api/v1/accounts/${f.accountId}/projects",
                """{"name":"X"}""",
                Headers.of("X-CSRF-Token" to "forged"),
            )
        assertProblem(wrongCsrf, 403, "csrf-invalid")
        // safe methods do not need it
        val get =
            f.request(
                HttpMethod.GET,
                "/api/v1/accounts/${f.accountId}/projects",
                null,
                Headers.of("Cookie" to "${f.sessions.config.cookieName}=${f.cookie}"),
                authenticated = false,
            )
        assertStatus(200, get)
    }

    @Test fun passwordChangeRevokesOtherSessions() {
        f.register()
        val second =
            f.post(
                "/api/v1/auth/login",
                """{"email":"jessica@example.com","password":"una-clave-larga-1"}""",
                authenticated = false,
            )
        val secondCookie =
            second.headers
                .getAll("Set-Cookie")
                .first()
                .substringAfter('=')
                .substringBefore(';')
        assertStatus(
            204,
            f.post(
                "/api/v1/auth/password",
                """{"currentPassword":"una-clave-larga-1","newPassword":"otra-clave-larga-2"}""",
            ),
        )
        val withSecond =
            f.request(
                HttpMethod.GET,
                "/api/v1/auth/me",
                null,
                Headers.of("Cookie" to "${f.sessions.config.cookieName}=$secondCookie"),
                authenticated = false,
            )
        assertProblem(withSecond, 401, "unauthorized")
        val oldLogin =
            f.post(
                "/api/v1/auth/login",
                """{"email":"jessica@example.com","password":"una-clave-larga-1"}""",
                authenticated = false,
            )
        assertProblem(oldLogin, 401, "invalid-credentials")
    }

    @Test fun forgotAndResetPassword() {
        f.register()
        val accepted =
            f.post(
                "/api/v1/auth/password/forgot",
                """{"email":"jessica@example.com"}""",
                authenticated = false,
            )
        assertStatus(202, accepted)
        val unknown =
            f.post(
                "/api/v1/auth/password/forgot",
                """{"email":"nadie@example.com"}""",
                authenticated = false,
            )
        assertStatus(202, unknown) // no enumeration
        val token = f.api.tokens.mint("password-reset", f.userId, f.nowMs, 3600_000)
        assertStatus(
            204,
            f.post(
                "/api/v1/auth/password/reset",
                """{"token":"$token","newPassword":"clave-nueva-larga"}""",
                authenticated = false,
            ),
        )
        assertProblem(f.get("/api/v1/auth/me"), 401, "unauthorized")
        val badToken =
            f.post(
                "/api/v1/auth/password/reset",
                """{"token":"forged","newPassword":"clave-nueva-larga"}""",
                authenticated = false,
            )
        assertProblem(badToken, 400, "token-invalid")
    }

    @Test fun sessionsListAndRevoke() {
        f.register()
        f.post(
            "/api/v1/auth/login",
            """{"email":"jessica@example.com","password":"una-clave-larga-1"}""",
            authenticated = false,
        )
        val sessions =
            f
                .get("/api/v1/auth/sessions")
                .json()
                .arr("items")!!
                .items
        assertEquals(2, sessions.size)
        val revoked = f.post("/api/v1/auth/sessions/revoke-all")
        assertEquals(1, revoked.json().int("revoked"))
        assertEquals(
            1,
            f
                .get("/api/v1/auth/sessions")
                .json()
                .arr("items")!!
                .items.size,
        )
    }
}

class FactoryApiProjectsTest {
    private lateinit var f: Fixture

    @BeforeEach fun setup() {
        f = Fixture()
        f.register()
    }

    @Test fun projectCrudWithEtag() {
        val projectId = f.createProject()
        val get = f.get("/api/v1/accounts/${f.accountId}/projects/$projectId")
        assertStatus(200, get)
        val etag = get.headers["ETag"]!!
        val cached =
            f.get(
                "/api/v1/accounts/${f.accountId}/projects/$projectId",
                Headers.of("If-None-Match" to etag),
            )
        assertStatus(304, cached)
        val updated =
            f.patch(
                "/api/v1/accounts/${f.accountId}/projects/$projectId",
                """{"name":"Hazlo Ahora v2","tags":["reels","ciencia"]}""",
                Headers.of("If-Match" to etag),
            )
        assertStatus(200, updated)
        assertEquals(2, updated.json().int("version"))
        val stale =
            f.patch(
                "/api/v1/accounts/${f.accountId}/projects/$projectId",
                """{"name":"Stale"}""",
                Headers.of("If-Match" to etag),
            )
        assertProblem(stale, 412, "precondition-failed")
    }

    @Test fun projectQuotaAndSlugUniqueness() {
        f.createProject("Uno")
        f.createProject("Dos")
        f.createProject("Tres")
        val fourth = f.post("/api/v1/accounts/${f.accountId}/projects", """{"name":"Cuatro"}""")
        assertProblem(fourth, 402, "quota-exceeded")
        val usage = f.get("/api/v1/accounts/${f.accountId}/usage")
        // owner is admin-equivalent; billing read allowed for owner
        assertStatus(200, usage)
        assertEquals(3, usage.json().obj("projects")!!.int("used"))
    }

    @Test fun projectListSearchSortPaginate() {
        f.repo.updateAccount(f.repo.accountById(f.accountId)!!.copy(plan = PlanTier.STUDIO))
        val ids = (1..12).map { f.createProject("Proyecto $it") }
        val page1 = f.get("/api/v1/accounts/${f.accountId}/projects?limit=5&sort=name")
        assertStatus(200, page1)
        assertEquals(
            5,
            page1
                .json()
                .arr("items")!!
                .items.size,
        )
        assertTrue(page1.json().bool("hasMore")!!)
        val cursor = page1.json().string("nextCursor")!!
        val page2 = f.get("/api/v1/accounts/${f.accountId}/projects?limit=5&sort=name&cursor=$cursor")
        val firstIds =
            page1
                .json()
                .arr("items")!!
                .items
                .map { it.asObject()!!.string("id") }
        val secondIds =
            page2
                .json()
                .arr("items")!!
                .items
                .map { it.asObject()!!.string("id") }
        assertTrue(firstIds.intersect(secondIds.toSet()).isEmpty())
        val search = f.get("/api/v1/accounts/${f.accountId}/projects?q=proyecto%201")
        assertTrue(
            search
                .json()
                .arr("items")!!
                .items
                .isNotEmpty(),
        )
        val badSort = f.get("/api/v1/accounts/${f.accountId}/projects?sort=banana")
        assertProblem(badSort, 422, "validation-failed")
        val badCursor = f.get("/api/v1/accounts/${f.accountId}/projects?cursor=forged")
        assertProblem(badCursor, 422, "validation-failed")
        assertEquals(12, ids.toSet().size)
    }

    @Test fun trashRestorePermanentDelete() {
        val projectId = f.createProject()
        val videoId = f.createVideo(projectId)
        val permanentEarly =
            f.delete(
                "/api/v1/accounts/${f.accountId}/projects/$projectId?permanent=true",
            )
        assertProblem(permanentEarly, 409, "not-trashed")
        assertStatus(204, f.delete("/api/v1/accounts/${f.accountId}/projects/$projectId"))
        val listed = f.get("/api/v1/accounts/${f.accountId}/projects")
        assertEquals(
            0,
            listed
                .json()
                .arr("items")!!
                .items.size,
        )
        val withTrashed = f.get("/api/v1/accounts/${f.accountId}/projects?includeTrashed=true")
        assertEquals(
            1,
            withTrashed
                .json()
                .arr("items")!!
                .items.size,
        )
        assertStatus(
            200,
            f.post(
                "/api/v1/accounts/${f.accountId}/projects/$projectId/restore",
            ),
        )
        assertStatus(204, f.delete("/api/v1/accounts/${f.accountId}/projects/$projectId"))
        assertStatus(
            204,
            f.delete(
                "/api/v1/accounts/${f.accountId}/projects/$projectId?permanent=true",
            ),
        )
        assertProblem(
            f.get("/api/v1/accounts/${f.accountId}/projects/$projectId"),
            404,
            "not-found",
        )
        assertProblem(
            f.get("/api/v1/accounts/${f.accountId}/videos/$videoId"),
            404,
            "not-found",
        )
    }

    @Test fun duplicateProjectCopiesVideos() {
        val projectId = f.createProject()
        f.createVideo(projectId, "Uno")
        f.createVideo(projectId, "Dos")
        val copy = f.post("/api/v1/accounts/${f.accountId}/projects/$projectId/duplicate", "{}")
        assertStatus(201, copy)
        assertEquals(2, copy.json().int("videoCount"))
        assertNotEquals(projectId, copy.json().string("id"))
    }

    @Test fun crossAccountAccessIs404() {
        val projectId = f.createProject()
        // register a second user on the same API
        val second =
            f.post(
                "/api/v1/auth/register",
                """{"email":"otra@example.com","password":"una-clave-larga-9","displayName":"Otra"}""",
                authenticated = false,
            )
        assertStatus(201, second)
        val secondCookie =
            second.headers
                .getAll("Set-Cookie")
                .first()
                .substringAfter('=')
                .substringBefore(';')
        val secondCsrf = second.json().string("csrfToken")!!
        val response =
            f.request(
                HttpMethod.GET,
                "/api/v1/accounts/${f.accountId}/projects/$projectId",
                null,
                Headers.of(
                    "Cookie" to "${f.sessions.config.cookieName}=$secondCookie",
                    "X-CSRF-Token" to secondCsrf,
                ),
                authenticated = false,
            )
        assertProblem(response, 404, "not-found")
    }

    @Test fun membersInviteAcceptAndRoles() {
        // invite a second registered user
        val second =
            f.post(
                "/api/v1/auth/register",
                """{"email":"editora@example.com","password":"una-clave-larga-9","displayName":"Editora"}""",
                authenticated = false,
            )
        assertStatus(201, second)
        val invite =
            f.post(
                "/api/v1/accounts/${f.accountId}/members/invites",
                """{"email":"editora@example.com","role":"editor"}""",
            )
        // free plan allows 1 member: quota hits first
        assertProblem(invite, 402, "quota-exceeded")
        f.repo.updateAccount(f.repo.accountById(f.accountId)!!.copy(plan = PlanTier.STUDIO))
        val invite2 =
            f.post(
                "/api/v1/accounts/${f.accountId}/members/invites",
                """{"email":"editora@example.com","role":"editor"}""",
            )
        assertStatus(201, invite2)
        val inviteId = invite2.json().string("id")!!
        val token = f.api.tokens.mint("invite", inviteId, f.nowMs, 3600_000, f.accountId)
        // accept as the invited user
        val login =
            f.post(
                "/api/v1/auth/login",
                """{"email":"editora@example.com","password":"una-clave-larga-9"}""",
                authenticated = false,
            )
        val cookie2 =
            login.headers
                .getAll("Set-Cookie")
                .first()
                .substringAfter('=')
                .substringBefore(';')
        val csrf2 = login.json().string("csrfToken")!!
        val accept =
            f.request(
                HttpMethod.POST,
                "/api/v1/invites/accept",
                """{"token":"$token"}""",
                Headers.of(
                    "Cookie" to "${f.sessions.config.cookieName}=$cookie2",
                    "X-CSRF-Token" to csrf2,
                    "Content-Type" to "application/json",
                ),
                authenticated = false,
            )
        assertStatus(200, accept)
        assertEquals("editor", accept.json().string("role"))
        val members = f.get("/api/v1/accounts/${f.accountId}/members")
        assertEquals(
            2,
            members
                .json()
                .arr("items")!!
                .items.size,
        )
        // last owner cannot be demoted/removed
        val demote =
            f.patch(
                "/api/v1/accounts/${f.accountId}/members/${f.userId}",
                """{"role":"viewer"}""",
            )
        assertProblem(demote, 409, "last-owner")
    }

    @Test fun apiKeysFlow() {
        val created =
            f.post(
                "/api/v1/accounts/${f.accountId}/api-keys",
                """{"name":"ci","scopes":["project_read","render_create"]}""",
            )
        assertStatus(201, created)
        val plaintext = created.json().string("plaintext")!!
        val keyId = created.json().obj("apiKey")!!.string("id")!!
        val listed = f.get("/api/v1/accounts/${f.accountId}/api-keys")
        assertFalse(listed.bodyText.contains(plaintext))
        // use the key: read projects, cannot create (scope)
        val read =
            f.request(
                HttpMethod.GET,
                "/api/v1/accounts/${f.accountId}/projects",
                null,
                Headers.of("Authorization" to "Bearer $plaintext"),
                authenticated = false,
            )
        assertStatus(200, read)
        val write =
            f.request(
                HttpMethod.POST,
                "/api/v1/accounts/${f.accountId}/projects",
                """{"name":"Desde CI"}""",
                Headers.of(
                    "Authorization" to "Bearer $plaintext",
                    "Content-Type" to "application/json",
                ),
                authenticated = false,
            )
        assertProblem(write, 403, "forbidden")
        assertStatus(204, f.delete("/api/v1/accounts/${f.accountId}/api-keys/$keyId"))
        val afterRevoke =
            f.request(
                HttpMethod.GET,
                "/api/v1/accounts/${f.accountId}/projects",
                null,
                Headers.of("Authorization" to "Bearer $plaintext"),
                authenticated = false,
            )
        assertProblem(afterRevoke, 401, "unauthorized")
        val badScope =
            f.post(
                "/api/v1/accounts/${f.accountId}/api-keys",
                """{"name":"x","scopes":["fly"]}""",
            )
        assertProblem(badScope, 422, "validation-failed")
    }

    @Test fun auditTrailRecordsActions() {
        val projectId = f.createProject()
        f.delete("/api/v1/accounts/${f.accountId}/projects/$projectId")
        val audit = f.get("/api/v1/accounts/${f.accountId}/audit")
        assertStatus(200, audit)
        val actions =
            audit
                .json()
                .arr("items")!!
                .items
                .map { it.asObject()!!.string("action") }
        assertTrue("project.created" in actions)
        assertTrue("project.deleted" in actions)
        assertTrue("account.created" in actions)
    }

    @Test fun unknownRouteAndMethod() {
        assertProblem(f.get("/api/v1/nope"), 404, "not-found")
        val method = f.request(HttpMethod.DELETE, "/api/v1/auth/me")
        assertProblem(method, 405, "method-not-allowed")
        assertTrue(method.headers["Allow"]!!.contains("GET"))
        assertProblem(f.get("/api/v9/projects"), 404, "not-found")
        val health = f.get("/api/v1/health", authenticated = false)
        assertStatus(200, health)
        assertEquals("ok", health.json().string("status"))
    }

    @Test fun openApiDocument() {
        f.router.let { router ->
            val doc = OpenApiGenerator.generate(router, "API", "1.0.0")
            assertEquals("3.1.0", doc.string("openapi"))
            val paths = doc.obj("paths")!!
            assertTrue(paths.fields.containsKey("/accounts/{accountId}/projects"))
            assertTrue(paths.fields.size > 30)
            assertTrue(
                OpenApiGenerator.lint(router).isEmpty(),
                OpenApiGenerator.lint(router).joinToString(),
            )
            val sketch = KtorAdapterSpec.routeSketch(router)
            assertTrue(sketch.contains("install(SSE)"))
            assertTrue(KtorAdapterSpec.gradleSnippet().contains("ktor-server-sse"))
        }
    }
}
