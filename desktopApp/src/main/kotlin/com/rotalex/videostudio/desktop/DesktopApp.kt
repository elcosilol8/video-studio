package com.rotalex.videostudio.desktop

import androidx.compose.runtime.Composable
import com.rotalex.videostudio.core.engine.render.ThemeTokensLoader
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioAppConfig
import com.rotalex.videostudio.shared.StudioAppShell
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioState
import com.rotalex.videostudio.shared.createStudioApiClient

/**
 * Desktop studio app: the shared adaptive shell (see
 * StudioAppShell) as a client of a separate API server (local
 * or public), never a server itself. With no server reachable
 * the shell opens on the complete placeholder UI with sample
 * data; connection settings live in its Ajustes section and
 * persist through [connectionStore]. Theme tokens resolve from
 * the bundled token packs on disk instead of the API (the
 * engine loader is JVM-only, so it is injected as a lambda).
 */
@Suppress("LongParameterList")
@Composable
fun DesktopStudioApp(
    initialState: StudioState = StudioState(),
    loadOnStart: Boolean = true,
    apiClient: StudioApiClient? = null,
    baseUrl: String = defaultBaseUrl(),
    token: String? = defaultToken(),
    connectionStore: DesktopConnectionStore? = null,
) {
    StudioAppShell(
        config =
            StudioAppConfig(
                initialConnection = StudioConnection(baseUrl, token),
                clientFactory = { connection ->
                    apiClient ?: createStudioApiClient(
                        baseUrl = connection.serverUrl,
                        tokenProvider = { connection.token },
                    )
                },
                onSaveConnection = { saved -> connectionStore?.save(saved) },
                platformHint =
                    "Servidor local: video-studio serve " +
                        "(http://127.0.0.1:8080). Un servidor público va " +
                        "con su URL https. La conexión se guarda en las " +
                        "preferencias del sistema.",
                bundledAccounts = ThemeTokensLoader.bundledAccounts(),
                localThemeRoles = { account ->
                    ThemeTokensLoader.paletteRoles(
                        ThemeTokensLoader().loadBundled(account),
                    )
                },
                loadOnStart = loadOnStart,
                initialEditorState = initialState,
            ),
    )
}

internal fun defaultBaseUrl(): String {
    val env = System.getenv("VIDEO_STUDIO_API_URL")?.takeIf { it.isNotBlank() }
    return env ?: StudioConnection.DEFAULT_SERVER_URL
}

internal fun defaultToken(): String? = System.getenv("VIDEO_STUDIO_TOKEN")?.takeIf { it.isNotBlank() }
