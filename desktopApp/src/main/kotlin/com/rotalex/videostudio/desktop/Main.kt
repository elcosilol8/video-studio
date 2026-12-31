package com.rotalex.videostudio.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

/**
 * Desktop entry point: a client of a separate API server.
 * `video-studio-desktop [--url=<api-url>] [--token=<token>]`;
 * env vars `VIDEO_STUDIO_API_URL` / `VIDEO_STUDIO_TOKEN` and
 * then the stored settings (edited in the app) act as
 * defaults. Start the server separately with
 * `video-studio serve`, local or public.
 */
fun main(args: Array<String>) {
    val store = DesktopConnectionStore()
    val connection =
        resolveDesktopConnection(
            argUrl = args.firstOrNull { it.startsWith("--url=") }?.removePrefix("--url="),
            argToken = args.firstOrNull { it.startsWith("--token=") }?.removePrefix("--token="),
            envUrl = System.getenv("VIDEO_STUDIO_API_URL"),
            envToken = System.getenv("VIDEO_STUDIO_TOKEN"),
            stored = store.load(),
        )
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = "Video Studio",
            state = rememberWindowState(width = 1280.dp, height = 860.dp),
        ) {
            DesktopStudioApp(
                baseUrl = connection.serverUrl,
                token = connection.token,
                connectionStore = store,
            )
        }
    }
}
