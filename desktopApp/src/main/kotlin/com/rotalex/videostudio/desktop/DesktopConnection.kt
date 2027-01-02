@file:Suppress("MatchingDeclarationName")

package com.rotalex.videostudio.desktop

import com.rotalex.videostudio.shared.StudioConnection
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.prefs.Preferences

/**
 * Persisted desktop client connection (server URL + token) in
 * the OS user preferences store. The desktop app is only a
 * client: it connects manually, from settings, to a local or
 * public API server (`video-studio serve`); nothing here
 * starts a server. Command-line `--url`/`--token` and the
 * `VIDEO_STUDIO_API_URL`/`VIDEO_STUDIO_TOKEN` env vars override
 * the stored values for one launch without persisting.
 */
class DesktopConnectionStore(
    private val preferences: Preferences =
        Preferences.userNodeForPackage(DesktopConnectionStore::class.java),
) {
    fun load(): StudioConnection? {
        val url = preferences.get(KEY_SERVER_URL, null)?.takeIf { it.isNotBlank() } ?: return null
        return StudioConnection(
            serverUrl = url,
            token = preferences.get(KEY_TOKEN, null),
        ).normalized()
    }

    fun save(connection: StudioConnection) {
        val normalized = connection.normalized()
        preferences.put(KEY_SERVER_URL, normalized.serverUrl)
        if (normalized.token == null) {
            preferences.remove(KEY_TOKEN)
        } else {
            preferences.put(KEY_TOKEN, normalized.token)
        }
        preferences.flush()
    }

    private companion object {
        const val KEY_SERVER_URL: String = "server_url"
        const val KEY_TOKEN: String = "token"
    }
}

/**
 * Launch precedence: explicit argument, then environment, then
 * stored settings, then the local default server. The stored
 * token belongs to the stored server only: when an argument
 * or environment URL names a different server and no token
 * came with it, the stored token is not inherited, so it is
 * never sent to another server.
 */
internal fun resolveDesktopConnection(
    argUrl: String?,
    argToken: String?,
    envUrl: String?,
    envToken: String?,
    stored: StudioConnection?,
): StudioConnection {
    val serverUrl =
        argUrl?.takeIf { it.isNotBlank() }
            ?: envUrl?.takeIf { it.isNotBlank() }
            ?: stored?.serverUrl
            ?: StudioConnection.DEFAULT_SERVER_URL
    val storedToken =
        stored?.takeIf { it.normalized().serverUrl == serverUrl.trim().trimEnd('/') }?.token
    return StudioConnection(
        serverUrl = serverUrl,
        token =
            argToken?.takeIf { it.isNotBlank() }
                ?: envToken?.takeIf { it.isNotBlank() }
                ?: storedToken,
    ).normalized()
}

/**
 * Whether the desktop app starts on the connection form, like
 * Android: only when nothing is stored and no argument or
 * environment coordinate was given for this launch. With a
 * stored connection the shell shows first and its full
 * placeholder covers a server that is down.
 */
internal fun desktopNeedsConnection(
    argUrl: String?,
    argToken: String?,
    envUrl: String?,
    envToken: String?,
    stored: StudioConnection?,
): Boolean =
    stored == null &&
        listOf(argUrl, argToken, envUrl, envToken).all { it.isNullOrBlank() }

private const val HTTP_OK: Int = 200
private const val HTTP_UNAUTHORIZED: Int = 401
private const val PROBE_TIMEOUT_MS: Int = 5000

/**
 * Probes the API server with the entered token: health first,
 * then an authenticated projects request so a wrong token
 * reports unauthorized instead of a false success. Blocking;
 * call from a background dispatcher.
 */
internal fun probeStudioServer(connection: StudioConnection): String {
    val root = connection.normalized().serverUrl
    return try {
        val health = getStatus("$root/api/health", connection.token)
        if (health != HTTP_OK) {
            return "El servidor respondió $health. Revisá la dirección."
        }
        when (val projects = getStatus("$root/api/projects", connection.token)) {
            HTTP_OK -> "Conexión correcta: el servidor aceptó el token."
            HTTP_UNAUTHORIZED -> "Token rechazado. Usá el que imprime video-studio serve."
            else -> "El servidor respondió $projects al consultar los proyectos."
        }
    } catch (_: IOException) {
        "No se pudo conectar con $root. " +
            "Iniciá el servidor con video-studio serve y revisá la dirección."
    }
}

private fun getStatus(
    url: String,
    token: String?,
): Int {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = PROBE_TIMEOUT_MS
    connection.readTimeout = PROBE_TIMEOUT_MS
    token?.trim()?.takeIf { it.isNotEmpty() }?.let {
        connection.setRequestProperty("X-Studio-Token", it)
    }
    return try {
        connection.responseCode
    } finally {
        connection.disconnect()
    }
}
