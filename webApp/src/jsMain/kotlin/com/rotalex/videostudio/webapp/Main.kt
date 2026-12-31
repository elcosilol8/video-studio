package com.rotalex.videostudio.webapp
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioTheme
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.browser.window

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val config = window.asDynamic().__STUDIO_CONFIG__
    val apiBase = (config?.apiBase as? String) ?: ""
    val configToken = config?.token as? String
    val client =
        StudioApiClient(
            baseUrl = apiBase,
            tokenProvider = { configToken ?: window.localStorage.getItem("studio.token") },
            client = HttpClient(Js),
        )
    ComposeViewport(
        viewportContainerId = "composeApplication",
        configure = { isA11YEnabled = true },
    ) {
        StudioTheme {
            WebStudioApp(
                apiClient = client,
                initialToken = configToken ?: window.localStorage.getItem("studio.token") ?: "",
                onSaveToken = { token -> window.localStorage.setItem("studio.token", token) },
            )
        }
    }
}
