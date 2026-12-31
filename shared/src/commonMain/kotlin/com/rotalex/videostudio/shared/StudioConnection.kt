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
            StudioConnectionValidation.Invalid("Enter the server URL first.")
        !trimmed.startsWith("http://") && !trimmed.startsWith("https://") ->
            StudioConnectionValidation.Invalid(
                "The server URL must start with http:// or https://.",
            )
        trimmed.contains(' ') ->
            StudioConnectionValidation.Invalid("The server URL must not contain spaces.")
        else ->
            StudioConnectionValidation.Valid(
                StudioConnection(serverUrl = trimmed, token = token).normalized(),
            )
    }
}
