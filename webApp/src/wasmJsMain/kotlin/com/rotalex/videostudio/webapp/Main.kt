package com.rotalex.videostudio.webapp
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioConnectionResolution
import com.rotalex.videostudio.shared.resolveStudioConnection
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.browser.window

@JsFun("() => window.__STUDIO_CONFIG__ ? window.__STUDIO_CONFIG__.apiBase : null")
private external fun studioConfigApiBase(): String?

@JsFun("() => window.__STUDIO_CONFIG__ ? window.__STUDIO_CONFIG__.token : null")
private external fun studioConfigToken(): String?

/**
 * Web entry point. The serving process injects
 * `__STUDIO_CONFIG__` (apiBase always, token only when it may
 * hand it to the page); resolveStudioConnection pairs it with
 * the stored connection without ever sending a stored token
 * to a different server, and starts on the connection form
 * when there is no usable connection yet.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val stored =
        window.localStorage.getItem("studio.apiBase")?.takeIf { it.isNotBlank() }?.let { apiBase ->
            StudioConnection(
                serverUrl = apiBase,
                token = window.localStorage.getItem("studio.token"),
            )
        }
    val resolution =
        resolveStudioConnection(
            injectedApiBase = studioConfigApiBase(),
            injectedToken = studioConfigToken(),
            stored = stored,
        )
    val initial =
        when (resolution) {
            is StudioConnectionResolution.Configured -> resolution.connection
            is StudioConnectionResolution.NeedsConnection -> resolution.prefill
        }
    ComposeViewport(
        viewportContainerId = "composeApplication",
        configure = { isA11YEnabled = true },
    ) {
        WebStudioApp(
            initialConnection = initial,
            initialNeedsConnection = resolution is StudioConnectionResolution.NeedsConnection,
            onSaveConnection = { connection ->
                window.localStorage.setItem("studio.apiBase", connection.serverUrl)
                window.localStorage.setItem("studio.token", connection.token ?: "")
            },
            clientFactory = { connection ->
                StudioApiClient(
                    baseUrl = connection.serverUrl,
                    tokenProvider = { connection.token },
                    client = HttpClient(Js),
                )
            },
        )
    }
}
