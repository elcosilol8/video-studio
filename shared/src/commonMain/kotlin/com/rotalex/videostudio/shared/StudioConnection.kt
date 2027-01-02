package com.rotalex.videostudio.shared

/**
 * Coordinates of the studio API server a client connects to.
 * Every client (Android, desktop, web) is only a client: the
 * server is a separate process (`video-studio serve`, or
 * `video-studio web --with-server`), local or public, and the
 * user points the client at it from settings. The token travels
 * as the `X-Studio-Token` header, never in a URL.
 */
data class StudioConnection(
    val serverUrl: String = DEFAULT_SERVER_URL,
    val token: String? = null,
) {
    /** Normalized copy: trimmed URL without trailing slash. */
    fun normalized(): StudioConnection =
        copy(
            serverUrl = serverUrl.trim().trimEnd('/'),
            token = token?.trim()?.takeIf { it.isNotEmpty() },
        )

    companion object {
        /** Local API server started by `video-studio serve`. */
        const val DEFAULT_SERVER_URL: String = "http://127.0.0.1:8080"
    }
}

/**
 * Outcome of resolving which connection a client starts with:
 * either coordinates it may connect with right away, or no
 * usable connection yet, in which case the UI shows the
 * connection form prefilled with [NeedsConnection.prefill]
 * instead of the studio (or a doomed attempt against a server
 * with another server's token).
 */
sealed interface StudioConnectionResolution {
    data class Configured(
        val connection: StudioConnection,
    ) : StudioConnectionResolution

    data class NeedsConnection(
        val prefill: StudioConnection,
    ) : StudioConnectionResolution
}

/**
 * Resolves the starting connection from server-injected
 * coordinates (the web bundle's `__STUDIO_CONFIG__`: apiBase
 * always, token only when the serving process may hand it to
 * the page, e.g. loopback) and the connection stored on this
 * device.
 *
 * A stored token belongs to the stored server only: when the
 * injected apiBase names a different server and no token was
 * injected, the stored token must never be sent to it, so the
 * result is [StudioConnectionResolution.NeedsConnection]
 * prefilled with the injected server and no token. The stored
 * token is reused only when the stored server matches the
 * injected one. An injected token without an injected apiBase
 * is ignored, since its server is unknown. With nothing
 * injected, the stored connection wins; with neither, the
 * client starts on the connection form like Android.
 */
fun resolveStudioConnection(
    injectedApiBase: String?,
    injectedToken: String?,
    stored: StudioConnection?,
): StudioConnectionResolution {
    val injectedBase = injectedApiBase?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    val storedConnection =
        stored?.normalized()?.takeIf { it.serverUrl.isNotEmpty() }
    return when {
        injectedBase == null ->
            storedConnection?.let { StudioConnectionResolution.Configured(it) }
                ?: StudioConnectionResolution.NeedsConnection(StudioConnection())
        !injectedToken.isNullOrBlank() ->
            StudioConnectionResolution.Configured(
                StudioConnection(injectedBase, injectedToken).normalized(),
            )
        storedConnection != null && storedConnection.serverUrl == injectedBase ->
            StudioConnectionResolution.Configured(
                StudioConnection(injectedBase, storedConnection.token).normalized(),
            )
        else ->
            StudioConnectionResolution.NeedsConnection(
                StudioConnection(serverUrl = injectedBase),
            )
    }
}

/** Outcome of validating the connection settings form. */
sealed interface StudioConnectionValidation {
    data class Valid(
        val connection: StudioConnection,
    ) : StudioConnectionValidation

    data class Invalid(
        val message: String,
    ) : StudioConnectionValidation
}

/**
 * Validates manual connection input the same way on every
 * client: an absolute http(s) server URL is required, the token
 * is optional at form level (the server answers unauthorized
 * when it is missing or wrong, which the probe surfaces).
 */
fun validateStudioConnection(
    serverUrl: String,
    token: String?,
): StudioConnectionValidation {
    val trimmed = serverUrl.trim()
    return when {
        trimmed.isEmpty() ->
            StudioConnectionValidation.Invalid("Ingresá primero la dirección del servidor.")
        !trimmed.startsWith("http://") && !trimmed.startsWith("https://") ->
            StudioConnectionValidation.Invalid(
                "La dirección del servidor debe empezar con http:// o https://.",
            )
        trimmed.contains(' ') ->
            StudioConnectionValidation.Invalid("La dirección del servidor no puede contener espacios.")
        else ->
            StudioConnectionValidation.Valid(
                StudioConnection(serverUrl = trimmed, token = token).normalized(),
            )
    }
}

/**
 * Parses a pairing link (`videostudio://connect?url=..&token=..`)
 * as printed by `video-studio serve` for QR/manual pairing.
 * Returns null for anything that is not a well-formed link.
 */
fun parsePairingCode(raw: String): StudioConnection? {
    val text = raw.trim()
    val prefix = "videostudio://connect?"
    val params =
        if (!text.startsWith(prefix)) {
            emptyMap()
        } else {
            text
                .removePrefix(prefix)
                .split('&')
                .mapNotNull { part ->
                    val split = part.indexOf('=')
                    if (split <= 0) {
                        null
                    } else {
                        part.substring(0, split) to
                            percentDecode(part.substring(split + 1))
                    }
                }.toMap()
        }
    val url = params["url"]?.takeIf { it.isNotBlank() }
    return url?.let {
        StudioConnection(serverUrl = it, token = params["token"]).normalized()
    }
}

private const val HEX_RADIX: Int = 16
private const val PERCENT_ESCAPE_LENGTH: Int = 3

private fun percentDecode(value: String): String {
    val bytes = mutableListOf<Byte>()
    var index = 0
    while (index < value.length) {
        val char = value[index]
        if (char == '%' && index + 2 < value.length) {
            val hex = value.substring(index + 1, index + PERCENT_ESCAPE_LENGTH).toIntOrNull(HEX_RADIX)
            if (hex != null) {
                bytes.add(hex.toByte())
                index += PERCENT_ESCAPE_LENGTH
                continue
            }
        }
        if (char == '+') {
            bytes.add(' '.code.toByte())
        } else {
            char.toString().encodeToByteArray().forEach { bytes.add(it) }
        }
        index++
    }
    return bytes.toByteArray().decodeToString()
}
