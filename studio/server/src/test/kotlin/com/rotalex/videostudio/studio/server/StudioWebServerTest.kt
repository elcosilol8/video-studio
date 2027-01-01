package com.rotalex.videostudio.studio.server

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StudioWebServerTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `web config carries api base and token and shell loads it first`() =
        testApplication {
            Files.writeString(
                temp.resolve("index.html"),
                "<html><body><script src=\"webApp.js\"></script></body></html>",
            )
            application {
                registerStudioWebRoutes(temp, apiBase = "http://127.0.0.1:8080", token = "s3cret-token")
            }

            val config = client.get("/config.js")
            assertEquals(HttpStatusCode.OK, config.status)
            val configBody = config.bodyAsText()
            assertTrue(configBody.contains("\"apiBase\":\"http://127.0.0.1:8080\""), configBody)
            assertTrue(configBody.contains("\"token\":\"s3cret-token\""), configBody)

            val shell = client.get("/").bodyAsText()
            assertTrue(shell.indexOf("config.js") in 0 until shell.indexOf("webApp.js"), shell)
        }

    @Test
    fun `api and web share one application with injected config and diagnosed 401`() =
        testApplication {
            Files.writeString(
                temp.resolve("index.html"),
                "<html><body><script src=\"webApp.js\"></script></body></html>",
            )
            application {
                registerStudioRoutes(
                    ProjectStore(temp.resolve("projects")),
                    authToken = "s3cret-token",
                    assetsDir = temp,
                )
            }
            val configBody = client.get("/config.js").bodyAsText()
            assertTrue(configBody.contains("\"token\":\"s3cret-token\""), configBody)
            assertTrue(client.get("/").bodyAsText().contains("config.js"))
            val missing = client.get("/api/projects")
            assertEquals(HttpStatusCode.Unauthorized, missing.status)
            assertTrue(missing.bodyAsText().contains("missing studio token"))
            val wrong =
                client.get("/api/projects") { header("X-Studio-Token", "stale-token") }
            assertEquals(HttpStatusCode.Unauthorized, wrong.status)
            val wrongBody = wrong.bodyAsText()
            assertTrue(wrongBody.contains("token mismatch"), wrongBody)
            assertTrue(wrongBody.contains("video-studio serve"), wrongBody)
            val ok =
                client.get("/api/projects") { header("X-Studio-Token", "s3cret-token") }
            assertEquals(HttpStatusCode.OK, ok.status)
        }

    @Test
    fun `backend answers CORS only for the web origin and still requires token`() =
        testApplication {
            application {
                registerStudioRoutes(
                    ProjectStore(temp.resolve("projects")),
                    authToken = "s3cret-token",
                    options = StudioRouteOptions(webOrigins = setOf("http://127.0.0.1:8081")),
                )
            }

            val preflight =
                client.options("/api/projects") {
                    header("Origin", "http://127.0.0.1:8081")
                    header("Access-Control-Request-Method", "GET")
                    header("Access-Control-Request-Headers", "x-studio-token")
                }
            assertEquals(HttpStatusCode.NoContent, preflight.status)
            assertEquals(
                "http://127.0.0.1:8081",
                preflight.headers["Access-Control-Allow-Origin"],
            )

            val allowed =
                client.get("/api/projects") {
                    header("Origin", "http://127.0.0.1:8081")
                    header("X-Studio-Token", "s3cret-token")
                }
            assertEquals(HttpStatusCode.OK, allowed.status)
            assertEquals("http://127.0.0.1:8081", allowed.headers["Access-Control-Allow-Origin"])

            val foreign =
                client.get("/api/projects") {
                    header("Origin", "http://evil.example")
                    header("X-Studio-Token", "s3cret-token")
                }
            assertEquals(null, foreign.headers["Access-Control-Allow-Origin"])

            val noToken =
                client.get("/api/projects") {
                    header("Origin", "http://127.0.0.1:8081")
                }
            assertEquals(HttpStatusCode.Unauthorized, noToken.status)
        }
}
