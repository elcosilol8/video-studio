package com.rotalex.videostudio.webapp
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioTheme
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.browser.window

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val config = window.asDynamic().__STUDIO_CONFIG__
    val initial =
        StudioConnection(
            // Server-injected config wins over stored settings: a
            // stale saved token/server must never shadow the token
            // this server just handed the page (the old 401 bug).
            serverUrl =
                (config?.apiBase as? String)?.takeIf { it.isNotBlank() }
                    ?: window.localStorage.getItem("studio.apiBase")?.takeIf { it.isNotBlank() }
                    ?: StudioConnection.DEFAULT_SERVER_URL,
            token =

                (config?.token as? String)?.takeIf { it.isNotBlank() }

                    ?: window.localStorage.getItem("studio.token")?.takeIf { it.isNotBlank() },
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
