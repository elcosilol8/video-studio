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
