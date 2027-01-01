package com.rotalex.videostudio.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.rotalex.videostudio.core.domain.Account
import com.rotalex.videostudio.core.domain.StudioProject
import com.rotalex.videostudio.core.engine.render.ThemeTokensLoader
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioConnectionValidation
import com.rotalex.videostudio.shared.StudioEditorShell
import com.rotalex.videostudio.shared.StudioEditorShellConfig
import com.rotalex.videostudio.shared.StudioIcons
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
                    onBack = { showConnection = false },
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
                        onOpenSettings = { showConnection = true },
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

/**
 * Connection settings as a full Material screen: scaffold with
 * back navigation, server URL + token fields with leading
 * icons, probe as secondary, save-and-connect as primary.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesktopConnectionSettings(
    initial: StudioConnection,
    onBack: () -> Unit,
    onSave: (StudioConnection) -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    var serverDraft by remember(initial) { mutableStateOf(initial.serverUrl) }
    var tokenDraft by remember(initial) { mutableStateOf(initial.token.orEmpty()) }
    var status by remember { mutableStateOf<String?>(null) }
    var probing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Servidor y token") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(StudioIcons.ArrowBack, contentDescription = "Volver")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            Text(
                "Conectar al API server",
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                "La app es cliente de un servidor separado: local con " +
                    "video-studio serve (http://127.0.0.1:8080) o público con su " +
                    "URL https. El token es el que imprime serve al arrancar.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = serverDraft,
                onValueChange = { serverDraft = it },
                label = { Text("URL del API server") },
                leadingIcon = { Icon(StudioIcons.Link, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = tokenDraft,
                onValueChange = { tokenDraft = it },
                label = { Text("Token de acceso") },
                leadingIcon = { Icon(StudioIcons.Lock, contentDescription = null) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            status?.let { message ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        if (probing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        }
                        Text(message, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Button(
                onClick = {
                    when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                        is StudioConnectionValidation.Valid -> onSave(validation.connection)
                        is StudioConnectionValidation.Invalid -> status = validation.message
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(
                    StudioIcons.Link,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                Text("Guardar y conectar")
            }
            OutlinedButton(
                onClick = {
                    when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                        is StudioConnectionValidation.Valid ->
                            scope.launch {
                                probing = true
                                status = "Probando ${validation.connection.serverUrl}…"
                                status =
                                    withContext(ioDispatcher) {
                                        probeStudioServer(validation.connection)
                                    }
                                probing = false
                            }
                        is StudioConnectionValidation.Invalid -> status = validation.message
                    }
                },
                enabled = !probing,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(
                    StudioIcons.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                Text(if (probing) "Probando…" else "Probar conexión")
            }
        }
    }
}

internal fun defaultBaseUrl(): String {
    val env = System.getenv("VIDEO_STUDIO_API_URL")?.takeIf { it.isNotBlank() }
    return env ?: StudioConnection.DEFAULT_SERVER_URL
}

internal fun defaultToken(): String? = System.getenv("VIDEO_STUDIO_TOKEN")?.takeIf { it.isNotBlank() }
