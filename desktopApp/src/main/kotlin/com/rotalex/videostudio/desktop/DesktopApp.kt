package com.rotalex.videostudio.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.rotalex.videostudio.core.domain.Account
import com.rotalex.videostudio.core.domain.StudioProject
import com.rotalex.videostudio.core.engine.render.ThemeTokensLoader
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioEditorShell
import com.rotalex.videostudio.shared.StudioEditorShellConfig
import com.rotalex.videostudio.shared.StudioState
import com.rotalex.videostudio.shared.StudioTheme
import com.rotalex.videostudio.shared.createStudioApiClient

/**
 * Desktop studio shell: a client of a separate API server
 * (local or public), never a server itself. The shared editor
 * owns the only top app bar; connection settings open from its
 * overflow menu (MoreVert → Ajustes → Cambiar servidor y
 * token) as a full screen with back navigation. Theme tokens
 * resolve from the bundled token packs on disk instead of the
 * API (the engine loader is JVM-only, so it is injected as a
 * lambda from here). The `initial*` seeds exist for headless
 * render tests and previews.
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
    darkTheme: Boolean? = null,
    initialProjects: List<StudioProject> = emptyList(),
    initialAccounts: List<Account> = emptyList(),
    initialSectionName: String? = null,
    initialShowSettings: Boolean = false,
    initialShowConnection: Boolean = false,
    openCreateProject: Boolean = false,
) {
    var connection by remember(baseUrl, token) {
        mutableStateOf(StudioConnection(baseUrl, token).normalized())
    }
    var showConnection by remember { mutableStateOf(initialShowConnection) }
    var connectionFromSettings by remember { mutableStateOf(false) }
    val theme: @Composable (@Composable () -> Unit) -> Unit = { content ->
        if (darkTheme == null) {
            StudioTheme(content = content)
        } else {
            StudioTheme(darkTheme = darkTheme, content = content)
        }
    }
    theme {
        Surface(modifier = Modifier.fillMaxSize()) {
            if (showConnection) {
                DesktopConnectionSettings(
                    initial = connection,
                    onBack =
                        if (connectionFromSettings) {
                            { showConnection = false }
                        } else {
                            null
                        },
                    onSave = { saved ->
                        connection = saved
                        connectionStore?.save(saved)
                        showConnection = false
                    },
                )
            } else {
                key(connection) {
                    DesktopEditor(
                        initialState = initialState,
                        loadOnStart = loadOnStart,
                        apiClient = apiClient,
                        connection = connection,
                        initialProjects = initialProjects,
                        initialAccounts = initialAccounts,
                        initialSectionName = initialSectionName,
                        initialShowSettings = initialShowSettings,
                        openCreateProject = openCreateProject,
                        onOpenSettings = {
                            connectionFromSettings = true
                            showConnection = true
                        },
                    )
                }
            }
        }
    }
}

/** Shared editor bound to the current server connection. */
@Suppress("LongParameterList")
@Composable
private fun DesktopEditor(
    initialState: StudioState,
    loadOnStart: Boolean,
    apiClient: StudioApiClient?,
    connection: StudioConnection,
    initialProjects: List<StudioProject>,
    initialAccounts: List<Account>,
    initialSectionName: String?,
    initialShowSettings: Boolean,
    openCreateProject: Boolean,
    onOpenSettings: () -> Unit,
) {
    val client =
        remember(apiClient, connection) {
            apiClient ?: createStudioApiClient(
                baseUrl = connection.serverUrl,
                tokenProvider = { connection.token },
            )
        }
    StudioEditorShell(
        apiClient = client,
        config =
            StudioEditorShellConfig(
                initialState = initialState,
                loadOnStart = loadOnStart,
                bundledAccounts = ThemeTokensLoader.bundledAccounts(),
                localThemeRoles = { account ->
                    ThemeTokensLoader.paletteRoles(
                        ThemeTokensLoader().loadBundled(account),
                    )
                },
                serverLabel = connection.serverUrl,
                onOpenSettings = onOpenSettings,
                initialProjects = initialProjects,
                initialAccounts = initialAccounts,
                initialSectionName = initialSectionName,
                initialShowSettings = initialShowSettings,
                openCreateProject = openCreateProject,
            ),
    )
}

internal fun defaultBaseUrl(): String {
    val env = System.getenv("VIDEO_STUDIO_API_URL")?.takeIf { it.isNotBlank() }
    return env ?: StudioConnection.DEFAULT_SERVER_URL
}

internal fun defaultToken(): String? = System.getenv("VIDEO_STUDIO_TOKEN")?.takeIf { it.isNotBlank() }
