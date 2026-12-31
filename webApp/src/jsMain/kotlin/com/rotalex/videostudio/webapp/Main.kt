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
            serverUrl =
                window.localStorage.getItem("studio.apiBase")
                    ?: (config?.apiBase as? String)
                    ?: StudioConnection.DEFAULT_SERVER_URL,
            token = window.localStorage.getItem("studio.token") ?: (config?.token as? String),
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
