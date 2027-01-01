package com.rotalex.videostudio.tui

import java.net.HttpURLConnection
import java.net.URL

/**
 * Connection of the TUI client to a studio API server. The
 * token is carried for probing only and is never rendered.
 * [connected] false means the interactive TUI shows the full
 * connection placeholder instead of the dashboard.
 */
data class TuiConnection(
    val serverUrl: String,
    val token: String?,
    val connected: Boolean,
    val message: String,
)

/**
 * Probes [serverUrl] the same way the other clients do:
 * `GET /api/health`, then the token-protected
 * `GET /api/projects` with the `X-Studio-Token` header, so a
 * reachable server with a wrong token is reported as such
 * instead of looking connected.
 */
fun probeTuiConnection(
    serverUrl: String,
    token: String?,
    timeoutMs: Int = PROBE_TIMEOUT_MS,
): TuiConnection {
    val root = serverUrl.trim().trimEnd('/')
    if (!root.startsWith("http://") && !root.startsWith("https://")) {
        return TuiConnection(
            serverUrl = root,
            token = token,
            connected = false,
            message = "Server address must start with http:// or https://",
        )
    }
    val health = getStatus("$root/api/health", token, timeoutMs)
    if (health == null || health <= 0) {
        return TuiConnection(
            serverUrl = root,
            token = token,
            connected = false,
            message = "Server unreachable. Start it with: video-studio serve",
        )
    }
    if (health !in HTTP_SUCCESS) {
        return TuiConnection(
            serverUrl = root,
            token = token,
            connected = false,
            message = "Server answered HTTP $health on /api/health",
        )
    }
    val projectsStatus = getStatus("$root/api/projects", token, timeoutMs)
    return when (val projects = projectsStatus?.takeIf { it > 0 }) {
        null ->
            TuiConnection(
                serverUrl = root,
                token = token,
                connected = false,
                message = "Server unreachable. Start it with: video-studio serve",
            )
        in HTTP_SUCCESS ->
            TuiConnection(
                serverUrl = root,
                token = token,
                connected = true,
                message = "Connected",
            )
        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN ->
            TuiConnection(
                serverUrl = root,
                token = token,
                connected = false,
                message = "Token rejected. Press c and enter the token printed by serve.",
            )
        else ->
            TuiConnection(
                serverUrl = root,
                token = token,
                connected = false,
                message = "Server answered HTTP $projects on /api/projects",
            )
    }
}

private fun getStatus(
    url: String,
    token: String?,
    timeoutMs: Int,
): Int? =
    try {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.requestMethod = "GET"
        token?.trim()?.takeIf { it.isNotEmpty() }?.let {
            connection.setRequestProperty("X-Studio-Token", it)
        }
        try {
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    } catch (_: Exception) {
        null
    }

private val HTTP_SUCCESS = 200..299
private const val HTTP_UNAUTHORIZED: Int = 401
private const val HTTP_FORBIDDEN: Int = 403
private const val PROBE_TIMEOUT_MS: Int = 2_000
