package com.rotalex.videostudio.androidapp

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

private const val HTTP_OK: Int = 200
private const val HTTP_UNAUTHORIZED: Int = 401
private const val PROBE_TIMEOUT_MS: Int = 5000

/**
 * Result of probing the API server with the entered token:
 * health first, then an authenticated projects request so a
 * wrong token reports unauthorized instead of a false success.
 */
internal fun probeStudioServer(
    baseUrl: String,
    token: String?,
): String {
    val root = baseUrl.trim().trimEnd('/')
    return try {
        val health = getStatus("$root/api/health", token)
        if (health != HTTP_OK) {
            return "El servidor respondió $health. Revisá la dirección."
        }
        when (val projects = getStatus("$root/api/projects", token)) {
            HTTP_OK -> "Conexión correcta: el servidor aceptó el token."
            HTTP_UNAUTHORIZED -> "Token rechazado. Usá el que imprime video-studio serve."
            else -> "El servidor respondió $projects al consultar los proyectos."
        }
    } catch (_: IOException) {
        "No se pudo conectar con $root. " +
            "En el celular, 127.0.0.1 es el propio celular: usá la IP local de tu máquina."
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
