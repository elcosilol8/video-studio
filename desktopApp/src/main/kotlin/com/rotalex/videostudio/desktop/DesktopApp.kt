package com.rotalex.videostudio.desktop
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.rotalex.videostudio.core.engine.render.ThemeTokensLoader
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioConnectionValidation
import com.rotalex.videostudio.shared.StudioEditorShell
import com.rotalex.videostudio.shared.StudioEditorShellConfig
import com.rotalex.videostudio.shared.StudioState
import com.rotalex.videostudio.shared.StudioTheme
import com.rotalex.videostudio.shared.createStudioApiClient
import com.rotalex.videostudio.shared.validateStudioConnection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Desktop studio shell: a client of a separate API server
 * (local or public), never a server itself. The top bar shows
 * the connected server and opens settings, where server URL
 * and token are edited, probed against the server, and
 * persisted. Theme tokens resolve from the bundled token
 * packs on disk instead of the API (the engine loader is
 * JVM-only, so it is injected as a lambda from here).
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
    var connection by remember(baseUrl, token) {
        mutableStateOf(StudioConnection(baseUrl, token).normalized())
    }
    var showSettings by remember { mutableStateOf(false) }
    StudioTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                DesktopTopBar(
                    serverUrl = connection.serverUrl,
                    showSettings = showSettings,
                    onToggleSettings = { showSettings = !showSettings },
                )
                if (showSettings) {
                    DesktopConnectionSettings(
                        initial = connection,
                        onSave = { saved ->
                            connection = saved
                            connectionStore?.save(saved)
                            showSettings = false
                        },
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    key(connection) {
                        DesktopEditor(
                            initialState = initialState,
                            loadOnStart = loadOnStart,
                            apiClient = apiClient,
                            connection = connection,
                        )
                    }
                }
            }
        }
    }
}

/** Top bar: connected server identity and settings entry. */
@Composable
private fun DesktopTopBar(
    serverUrl: String,
    showSettings: Boolean,
    onToggleSettings: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Video Studio", style = MaterialTheme.typography.titleMedium)
            Text(
                serverUrl,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onToggleSettings) {
            Text(if (showSettings) "Close settings" else "Settings")
        }
    }
}

/** Shared editor bound to the current server connection. */
@Composable
private fun DesktopEditor(
    initialState: StudioState,
    loadOnStart: Boolean,
    apiClient: StudioApiClient?,
    connection: StudioConnection,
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
            ),
    )
}

/** Manual connection form: server URL + token, probe, save. */
@Composable
private fun DesktopConnectionSettings(
    initial: StudioConnection,
    onSave: (StudioConnection) -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    var serverDraft by remember(initial) { mutableStateOf(initial.serverUrl) }
    var tokenDraft by remember(initial) { mutableStateOf(initial.token.orEmpty()) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = serverDraft,
                onValueChange = { serverDraft = it },
                label = { Text("Server URL") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = tokenDraft,
                onValueChange = { tokenDraft = it },
                label = { Text("Access token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
        }
        DesktopConnectionActions(
            onTest = {
                when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                    is StudioConnectionValidation.Valid ->
                        scope.launch {
                            status = "Probing ${validation.connection.serverUrl}..."
                            status =
                                withContext(ioDispatcher) {
                                    probeStudioServer(validation.connection)
                                }
                        }
                    is StudioConnectionValidation.Invalid -> status = validation.message
                }
            },
            onSave = {
                when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                    is StudioConnectionValidation.Valid -> onSave(validation.connection)
                    is StudioConnectionValidation.Invalid -> status = validation.message
                }
            },
        )
        Text(
            status ?: "Local example: http://127.0.0.1:8080 (video-studio serve). " +
                "A public server works the same with its https URL.",
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Settings actions: probe as secondary, save as primary. */
@Composable
private fun DesktopConnectionActions(
    onTest: () -> Unit,
    onSave: () -> Unit,
) {
    Row(
        modifier = Modifier.padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(onClick = onTest) {
            Text("Test connection")
        }
        Button(
            onClick = onSave,
            modifier = Modifier.padding(start = 12.dp),
        ) {
            Text("Save and connect")
        }
    }
}

internal fun defaultBaseUrl(): String {
    val env = System.getenv("VIDEO_STUDIO_API_URL")?.takeIf { it.isNotBlank() }
    return env ?: StudioConnection.DEFAULT_SERVER_URL
}

internal fun defaultToken(): String? = System.getenv("VIDEO_STUDIO_TOKEN")?.takeIf { it.isNotBlank() }
