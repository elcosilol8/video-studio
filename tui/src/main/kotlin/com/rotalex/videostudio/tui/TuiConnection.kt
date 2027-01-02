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
    return if (!root.startsWith("http://") && !root.startsWith("https://")) {
        disconnected(
            root,
            token,
            "Server address must start with http:// or https://",
        )
    } else {
        probeEndpoints(root, token, timeoutMs)
    }
}

private fun probeEndpoints(
    root: String,
    token: String?,
    timeoutMs: Int,
): TuiConnection {
    val health = getStatus("$root/api/health", token, timeoutMs)
    return when {
        health == null || health <= 0 -> {
            disconnected(root, token, UNREACHABLE_MESSAGE)
        }

        health !in HTTP_SUCCESS -> {
            disconnected(root, token, "Server answered HTTP $health on /api/health")
        }

        else -> {
            projectsResult(root, token, timeoutMs)
        }
    }
}

private fun projectsResult(
    root: String,
    token: String?,
    timeoutMs: Int,
): TuiConnection {
    val projects = getStatus("$root/api/projects", token, timeoutMs)?.takeIf { it > 0 }
    return when (projects) {
        null -> {
            disconnected(root, token, UNREACHABLE_MESSAGE)
        }

        in HTTP_SUCCESS -> {
            TuiConnection(
                serverUrl = root,
                token = token,
                connected = true,
                message = "Connected",
            )
        }

        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> {
            disconnected(
                root,
                token,
                "Token rejected. Press c and enter the token printed by serve.",
            )
        }

        else -> {
            disconnected(
                root,
                token,
                "Server answered HTTP $projects on /api/projects",
            )
        }
    }
}

private fun disconnected(
    root: String,
    token: String?,
    message: String,
): TuiConnection =
    TuiConnection(
        serverUrl = root,
        token = token,
        connected = false,
        message = message,
    )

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

private const val UNREACHABLE_MESSAGE: String =
    "Server unreachable. Start it with: video-studio serve"
private const val HTTP_OK: Int = 200
private const val HTTP_SUCCESS_MAX: Int = 299
private val HTTP_SUCCESS = HTTP_OK..HTTP_SUCCESS_MAX
private const val HTTP_UNAUTHORIZED: Int = 401
private const val HTTP_FORBIDDEN: Int = 403
private const val PROBE_TIMEOUT_MS: Int = 2_000
