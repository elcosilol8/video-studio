package com.rotalex.videostudio.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import com.rotalex.videostudio.shared.parsePairingCode
import com.rotalex.videostudio.shared.validateStudioConnection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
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

/**
 * Connection settings as a full Material screen: scaffold with
 * back navigation, server URL + token fields with leading
 * icons, pairing-code paste, probe as secondary, and
 * save-and-connect as primary — which probes first and only
 * enters the studio when the server answers, like Android.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesktopConnectionSettings(
    initial: StudioConnection,
    onBack: (() -> Unit)?,
    onSave: (StudioConnection) -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    var form by remember(initial) {
        mutableStateOf(
            ConnectionFormState(
                serverDraft = initial.serverUrl,
                tokenDraft = initial.token.orEmpty(),
            ),
        )
    }
    Scaffold(topBar = { ConnectionTopBar(onBack) }) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            ConnectionHeader()
            ConnectionFields(
                serverDraft = form.serverDraft,
                tokenDraft = form.tokenDraft,
                onServerChange = { value -> form = form.copy(serverDraft = value) },
                onTokenChange = { value -> form = form.copy(tokenDraft = value) },
            )
            PairingCodeField(
                value = form.pairingDraft,
                onValueChange = { value -> form = form.withPairingCode(value) },
            )
            form.status?.let { message -> ConnectionStatus(message, form.probing) }
            ConnectionProbeActions(
                form = form,
                ioDispatcher = ioDispatcher,
                onFormChange = { transform -> form = transform(form) },
                onSave = onSave,
            )
        }
    }
}

/** Connection form drafts plus probe status, hoisted as one immutable state. */
private data class ConnectionFormState(
    val serverDraft: String,
    val tokenDraft: String,
    val pairingDraft: String = "",
    val status: String? = null,
    val probing: Boolean = false,
) {
    /** Applies a pasted pairing code, filling server/token when it parses. */
    fun withPairingCode(value: String): ConnectionFormState {
        val parsed = parsePairingCode(value)
        return if (parsed == null) {
            copy(pairingDraft = value)
        } else {
            copy(
                pairingDraft = value,
                serverDraft = parsed.serverUrl,
                tokenDraft = parsed.token.orEmpty(),
                status = "Código de emparejamiento leído. Tocá Guardar y conectar.",
            )
        }
    }
}

/** Pairing-code paste field; a parsed code fills the server and token drafts. */
@Composable
private fun PairingCodeField(
    value: String,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text("Código de emparejamiento") },
        supportingText = { Text("Pegá el código que imprime video-studio serve.") },
        leadingIcon = { Icon(StudioIcons.Link, contentDescription = null) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Save-and-connect / probe buttons wired to the validation and probe flow. */
@Composable
private fun ConnectionProbeActions(
    form: ConnectionFormState,
    ioDispatcher: CoroutineDispatcher,
    onFormChange: ((ConnectionFormState) -> ConnectionFormState) -> Unit,
    onSave: (StudioConnection) -> Unit,
) {
    val scope = rememberCoroutineScope()
    ConnectionActions(
        probing = form.probing,
        onSaveClick = {
            scope.launchConnectionProbe(
                form = form,
                ioDispatcher = ioDispatcher,
                connectingStatus = "Conectando…",
                onFormChange = onFormChange,
                onSave = onSave,
            )
        },
        onProbeClick = {
            scope.launchConnectionProbe(
                form = form,
                ioDispatcher = ioDispatcher,
                connectingStatus = "Probando la conexión…",
                onFormChange = onFormChange,
                onSave = null,
            )
        },
    )
}

/**
 * Validates the drafts, probes the server off the UI thread, and
 * either saves (save-and-connect, only when the server answers)
 * or reports the probe result as the status. Form updates are
 * transforms so edits made while probing are not reverted.
 */
private fun CoroutineScope.launchConnectionProbe(
    form: ConnectionFormState,
    ioDispatcher: CoroutineDispatcher,
    connectingStatus: String,
    onFormChange: ((ConnectionFormState) -> ConnectionFormState) -> Unit,
    onSave: ((StudioConnection) -> Unit)?,
) {
    when (val validation = validateStudioConnection(form.serverDraft, form.tokenDraft)) {
        is StudioConnectionValidation.Valid ->
            launch {
                onFormChange { it.copy(probing = true, status = connectingStatus) }
                val result =
                    withContext(ioDispatcher) {
                        probeStudioServer(validation.connection)
                    }
                onFormChange { it.copy(probing = false) }
                if (onSave != null && result.startsWith("Conexión correcta")) {
                    onSave(validation.connection)
                } else {
                    onFormChange { it.copy(status = result) }
                }
            }
        is StudioConnectionValidation.Invalid ->
            onFormChange { it.copy(status = validation.message) }
    }
}

/** Connection screen top app bar with back navigation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionTopBar(onBack: (() -> Unit)?) {
    TopAppBar(
        title = { Text("Video Studio") },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(StudioIcons.ArrowBack, contentDescription = "Volver")
                }
            }
        },
    )
}

/** Connection title and explanation. */
@Composable
private fun ConnectionHeader() {
    Text(
        "Conectar al servidor",
        style = MaterialTheme.typography.headlineSmall,
    )
    Text(
        "La app se conecta a un servidor separado: local con " +
            "video-studio serve o público con su dirección https. " +
            "El token es el que imprime el servidor al arrancar.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Server address and token inputs with leading icons. */
@Composable
private fun ConnectionFields(
    serverDraft: String,
    tokenDraft: String,
    onServerChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = serverDraft,
        onValueChange = onServerChange,
        label = { Text("Dirección del servidor") },
        leadingIcon = { Icon(StudioIcons.Link, contentDescription = null) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = tokenDraft,
        onValueChange = onTokenChange,
        label = { Text("Token de acceso") },
        leadingIcon = { Icon(StudioIcons.Lock, contentDescription = null) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Probe status on a tonal surface, with progress while probing. */
@Composable
private fun ConnectionStatus(
    message: String,
    probing: Boolean,
) {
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

/** Save-and-connect as primary, connection test as secondary. */
@Composable
private fun ConnectionActions(
    probing: Boolean,
    onSaveClick: () -> Unit,
    onProbeClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onSaveClick,
        enabled = !probing,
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
        onClick = onProbeClick,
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

internal fun defaultBaseUrl(): String {
    val env = System.getenv("VIDEO_STUDIO_API_URL")?.takeIf { it.isNotBlank() }
    return env ?: StudioConnection.DEFAULT_SERVER_URL
}

internal fun defaultToken(): String? = System.getenv("VIDEO_STUDIO_TOKEN")?.takeIf { it.isNotBlank() }
