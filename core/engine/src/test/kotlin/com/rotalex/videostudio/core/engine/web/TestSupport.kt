package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/** Shared fixtures: a wired FactoryApi with a registered owner, deterministic
 *  clock values passed explicitly, seeded RNG. */
class Fixture(
    seed: Long = 42,
) {
    val repo = InMemoryFactoryRepository()
    val sessions = SessionStore(secret = "test-secret")
    val apiKeys = ApiKeyStore()
    val hub = SseHub()
    val api = FactoryApi(repo, sessions, apiKeys, hub, "test-secret", SeededRandom(seed))
    val router: Router = api.buildRouter()
    var nowMs: Long = 1_700_000_000_000
    lateinit var cookie: String
    lateinit var csrf: String
    lateinit var accountId: String
    lateinit var userId: String

    fun request(
        method: HttpMethod,
        path: String,
        body: String? = null,
        headers: Headers = Headers(),
        authenticated: Boolean = true,
    ): HttpResponse {
        val h = headers.copy()
        if (authenticated && ::cookie.isInitialized) {
            if (!h.contains("Cookie")) h.set("Cookie", "${sessions.config.cookieName}=$cookie")
            if (!h.contains("X-CSRF-Token")) h.set("X-CSRF-Token", csrf)
        }
        if (body != null && !h.contains("Content-Type")) h.set("Content-Type", "application/json")
        val query = QueryParams.parse(path.substringAfter('?', ""))
        val cleanPath = path.substringBefore('?')
        return api.dispatch(
            router,
            HttpRequest(
                method,
                cleanPath,
                query,
                h,
                body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0),
                remoteAddress = "10.0.0.1",
            ),
            nowMs,
        )
    }

    fun get(
        path: String,
        headers: Headers = Headers(),
        authenticated: Boolean = true,
    ) = request(HttpMethod.GET, path, null, headers, authenticated)

    fun post(
        path: String,
        body: String = "{}",
        headers: Headers = Headers(),
        authenticated: Boolean = true,
    ) = request(HttpMethod.POST, path, body, headers, authenticated)

    fun patch(
        path: String,
        body: String,
        headers: Headers = Headers(),
    ) = request(HttpMethod.PATCH, path, body, headers)

    fun put(
        path: String,
        body: String,
        headers: Headers = Headers(),
    ) = request(HttpMethod.PUT, path, body, headers)

    fun delete(
        path: String,
        headers: Headers = Headers(),
    ) = request(HttpMethod.DELETE, path, null, headers)

    fun register(
        email: String = "jessica@example.com",
        password: String = "una-clave-larga-1",
        name: String = "Jessica",
    ): HttpResponse {
        val response =
            post(
                "/api/v1/auth/register",
                """{"email":"$email","password":"$password","displayName":"$name"}""",
                authenticated = false,
            )
        assertEquals(201, response.status.code, response.bodyText)
        captureSession(response)
        val body = JsonParser.parse(response.bodyText).asObject()!!
        accountId = body.obj("account")!!.string("id")!!
        userId = body.obj("user")!!.string("id")!!
        return response
    }

    fun captureSession(response: HttpResponse) {
        val setCookie = response.headers.getAll("Set-Cookie").first()
        cookie = setCookie.substringAfter('=').substringBefore(';')
        csrf = JsonParser.parse(response.bodyText).asObject()!!.string("csrfToken")!!
    }

    fun createProject(name: String = "Hazlo Ahora"): String {
        val response = post("/api/v1/accounts/$accountId/projects", """{"name":"$name"}""")
        assertEquals(201, response.status.code, response.bodyText)
        return JsonParser.parse(response.bodyText).asObject()!!.string("id")!!
    }

    fun createVideo(
        projectId: String,
        title: String = "Video 1",
        extra: String = "",
    ): String {
        val response =
            post(
                "/api/v1/accounts/$accountId/projects/$projectId/videos",
                """{"title":"$title"$extra}""",
            )
        assertEquals(201, response.status.code, response.bodyText)
        return JsonParser.parse(response.bodyText).asObject()!!.string("id")!!
    }
}

fun HttpResponse.json(): JsonObject = JsonParser.parse(bodyText).asObject()!!

fun assertStatus(
    expected: Int,
    response: HttpResponse,
) {
    assertEquals(
        expected,
        response.status.code,
        "expected $expected, body=${response.bodyText.take(400)}",
    )
}

fun assertProblem(
    response: HttpResponse,
    status: Int,
    code: String,
) {
    assertStatus(status, response)
    val body = response.json()
    assertEquals(code, body.string("code"), response.bodyText)
    assertTrue(body.string("type")!!.contains(code))
}

fun sampleDocument(): TimelineDocument {
    val video = Track("trk_video", TrackKind.VIDEO, "Video")
    val audio = Track("trk_audio", TrackKind.AUDIO, "Audio")
    val text = Track("trk_text", TrackKind.TEXT, "Text")
    return TimelineDocument(
        30,
        1080,
        1920,
        listOf(text, video, audio),
        listOf(
            Clip("clip_a", "trk_video", "Intro", 0, 90, assetId = "ast_1"),
            Clip("clip_b", "trk_video", "Main", 90, 180, assetId = "ast_2"),
            Clip("clip_c", "trk_video", "Outro", 270, 60, assetId = "ast_3"),
            Clip("clip_music", "trk_audio", "Music", 0, 330, assetId = "ast_4"),
            Clip("clip_title", "trk_text", "Title", 15, 60, text = "Hola"),
        ),
        markers = listOf(Marker("mrk_1", 90, "hook")),
    )
}
