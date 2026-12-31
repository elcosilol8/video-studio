package com.rotalex.videostudio.webapp
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioTheme
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.browser.window

@JsFun("() => window.__STUDIO_CONFIG__ ? window.__STUDIO_CONFIG__.apiBase : null")
private external fun studioConfigApiBase(): String?

@JsFun("() => window.__STUDIO_CONFIG__ ? window.__STUDIO_CONFIG__.token : null")
private external fun studioConfigToken(): String?

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val initial =
        StudioConnection(
            serverUrl =
                window.localStorage.getItem("studio.apiBase")
                    ?: studioConfigApiBase()
                    ?: StudioConnection.DEFAULT_SERVER_URL,
            token = window.localStorage.getItem("studio.token") ?: studioConfigToken(),
        ).normalized()
    ComposeViewport(
        viewportContainerId = "composeApplication",
        configure = { isA11YEnabled = true },
    ) {
        StudioTheme {
            WebStudioApp(
                initialConnection = initial,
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
}
