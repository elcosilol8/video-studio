package com.rotalex.videostudio.studio.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.response.header
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import java.nio.file.Files
import java.nio.file.Path

/**
 * Runtime config injected into the web bundle by the web
 * server: where the backend API lives and, on loopback only,
 * the session token so the web client authenticates without
 * manual entry. Served as `/config.js` and loaded before
 * `webApp.js`; never cached.
 */
internal fun studioWebConfigJs(
    apiBase: String,
    token: String?,
): String {
    val tokenField =
        if (token.isNullOrEmpty()) {
            ""
        } else {
            ",\"token\":\"${escapeJsString(token)}\""
        }
    return "window.__STUDIO_CONFIG__={\"apiBase\":\"${escapeJsString(apiBase)}\"$tokenField};"
}

private fun escapeJsString(value: String): String =
    value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")

/**
 * Injects the `config.js` script tag into the bundle shell
 * when the built index.html does not reference it yet, so
 * older bundles also pick up the runtime config.
 */
internal fun injectStudioConfigScript(indexHtml: String): String =
    if (indexHtml.contains("config.js")) {
        indexHtml
    } else {
        indexHtml.replace(
            "<script src=\"webApp.js\"></script>",
            "<script src=\"config.js\"></script>\n<script src=\"webApp.js\"></script>",
        )
    }

/**
 * The web client server: static hosting for the Compose Wasm
 * bundle, separate from the API server. `video-studio web`
 * runs only this; `--with-server` additionally runs the API in
 * the same execution. The page CSP allows connecting to the
 * configured backend origin, to loopback servers, and to any
 * https server the user points the client at from settings
 * (for example a Cloudflare tunnel); the token still gates
 * every API call.
 */
internal fun Application.registerStudioWebRoutes(
    assetsDir: Path,
    apiBase: String,
    token: String?,
) {
    installStudioWebSecurityHeaders(apiBase)
    routing {
        get("/config.js") {
            call.response.headers.append("Cache-Control", "no-store")
            call.respondText(
                studioWebConfigJs(apiBase, token),
                ContentType("application", "javascript"),
            )
        }
        get("/") {
            val index = assetsDir.resolve("index.html")
            if (Files.isRegularFile(index)) {
                call.respondText(
                    injectStudioConfigScript(Files.readString(index)),
                    ContentType.Text.Html,
                )
            } else {
                call.respondText("studio web shell not built yet", ContentType.Text.Plain)
            }
        }
        get("/{path...}") {
            val relative =
                call.parameters
                    .getAll("path")
                    ?.joinToString("/")
                    .orEmpty()
            val root = assetsDir.toAbsolutePath().normalize()
            val target = root.resolve(relative).normalize()
            val index = assetsDir.resolve("index.html")
            when {
                relative.isNotEmpty() && target.startsWith(root) && Files.isRegularFile(target) -> {
                    call.respondFile(target.toFile())
                }

                target.startsWith(root) && Files.isRegularFile(index) -> {
                    call.respondText(
                        injectStudioConfigScript(Files.readString(index)),
                        ContentType.Text.Html,
                    )
                }

                else -> {
                    call.respondText("asset not found: $relative", ContentType.Text.Plain)
                }
            }
        }
    }
}

/** Security headers for every web client response; CSP connect-src covers [apiBase]. */
private fun Application.installStudioWebSecurityHeaders(apiBase: String) {
    install(DefaultHeaders) {
        header(
            "Content-Security-Policy",
            "default-src 'self'; " +
                "script-src 'self' 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval' blob:; " +
                "style-src 'self' 'unsafe-inline'; " +
                "img-src 'self' data: blob:; " +
                "font-src 'self' data:; " +
                "connect-src 'self' $apiBase https: http://127.0.0.1:* http://localhost:*; " +
                "object-src 'none'; " +
                "base-uri 'self'; " +
                "frame-ancestors 'none'",
        )
        header("X-Content-Type-Options", "nosniff")
    }
}

/**
 * Blocking web client server used by `video-studio web` when it
 * runs without the API server: serves the bundle and injects
 * [apiBase] (and [token] only when explicitly supplied) as the
 * client connection defaults. The client still lets the user
 * change server and token in settings.
 */
class StudioWebServer(
    private val assetsDir: Path,
    private val host: String = StudioServer.DEFAULT_HOST,
    private val port: Int = StudioServer.DEFAULT_WEB_PORT,
    private val apiBase: String = "http://127.0.0.1:${StudioServer.DEFAULT_PORT}",
    private val token: String? = null,
) {
    fun start() {
        val loopback =
            host == StudioServer.DEFAULT_HOST || host.equals("localhost", ignoreCase = true)
        embeddedServer(CIO, port = port, host = host) {
            registerStudioWebRoutes(assetsDir, apiBase, if (loopback) token else null)
        }.start(wait = true)
    }
}

/** Starts the web server without blocking; caller owns shutdown. */
internal fun startStudioWebServer(
    assetsDir: Path,
    host: String,
    webPort: Int,
    apiBase: String,
    token: String?,
): EmbeddedServer<*, *> =
    embeddedServer(CIO, port = webPort, host = host) {
        registerStudioWebRoutes(assetsDir, apiBase, token)
    }.start(wait = false)

/**
 * The studio token presented by a request: the `X-Studio-Token`
 * header the web client sends, or `Authorization: Bearer <token>`
 * for curl and generic HTTP clients. Both carry the same
 * `--token` value; surrounding whitespace is ignored so a token
 * pasted with a trailing newline still authenticates.
 */
internal fun ApplicationCall.presentedStudioToken(): String? {
    val header = request.headers[STUDIO_TOKEN_HEADER]?.trim()?.takeIf { it.isNotEmpty() }
    val authorization = request.headers[HttpHeaders.Authorization]?.trim().orEmpty()
    val bearer =
        if (authorization.startsWith(BEARER_PREFIX, ignoreCase = true)) {
            authorization.substring(BEARER_PREFIX.length).trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
    return header ?: bearer
}

private const val BEARER_PREFIX: String = "Bearer "

/**
 * CORS for web clients: only [webOrigins] (each with its
 * localhost twin) may call the API from the browser, with the
 * studio token headers. Preflight answers before auth; actual
 * requests still require the token, so CORS never grants
 * access by itself.
 */
internal fun Application.installStudioWebCors(webOrigins: Set<String>) {
    val allowed =
        webOrigins
            .flatMap { origin ->
                listOf(origin, origin.replace("127.0.0.1", "localhost"))
            }.toSet()
    intercept(io.ktor.server.application.ApplicationCallPipeline.Call) {
        val origin = call.request.headers[HttpHeaders.Origin]
        if (origin != null && origin in allowed) {
            call.response.header(HttpHeaders.AccessControlAllowOrigin, origin)
            call.response.header(HttpHeaders.Vary, HttpHeaders.Origin)
            if (call.request.local.method.value == "OPTIONS") {
                call.response.header(
                    HttpHeaders.AccessControlAllowMethods,
                    "GET, POST, PUT, DELETE, OPTIONS",
                )
                call.response.header(
                    HttpHeaders.AccessControlAllowHeaders,
                    "Content-Type, Authorization, $STUDIO_TOKEN_HEADER",
                )
                call.respondText("", ContentType.Text.Plain, HttpStatusCode.NoContent)
                finish()
            }
        }
    }
}
