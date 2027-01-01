package com.rotalex.videostudio.webapp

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
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioApiException
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioConnectionValidation
import com.rotalex.videostudio.shared.StudioEditorShell
import com.rotalex.videostudio.shared.StudioEditorShellConfig
import com.rotalex.videostudio.shared.StudioIcons
import com.rotalex.videostudio.shared.StudioTheme
import com.rotalex.videostudio.shared.parsePairingCode
import com.rotalex.videostudio.shared.validateStudioConnection
import kotlinx.coroutines.launch

/**
 * Browser studio shell: the shared adaptive editor (see
 * StudioEditorShell) as a client of a separate API server,
 * wrapped in the designed [StudioTheme] like every client.
 * Connection settings open from the shell top app bar overflow
 * menu (MoreVert → Ajustes → Cambiar servidor y token) as a
 * full screen; saving persists through [onSaveConnection]
 * (localStorage on the web) and remounts the shell with a
 * client for the new coordinates. The page CSP allows
 * connecting to the launch origin, loopback, and any https
 * server entered here (for example a Cloudflare tunnel).
 */
@Composable
fun WebStudioApp(
    initialConnection: StudioConnection = StudioConnection(),
    onSaveConnection: (StudioConnection) -> Unit = {},
    clientFactory: (StudioConnection) -> StudioApiClient,
) {
    var connection by remember { mutableStateOf(initialConnection.normalized()) }
    var showConnection by remember { mutableStateOf(false) }
    StudioTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            if (showConnection) {
                WebConnectionSettings(
                    initial = connection,
                    clientFactory = clientFactory,
                    onBack = { showConnection = false },
                    onConnect = { saved ->
                        connection = saved
                        onSaveConnection(saved)
                        showConnection = false
                    },
                )
            } else {
                key(connection) {
                    val client = remember(connection) { clientFactory(connection) }
                    StudioEditorShell(
                        apiClient = client,
                        config =
                            StudioEditorShellConfig(
                                serverLabel = connection.serverUrl,
                                onOpenSettings = { showConnection = true },
                            ),
                    )
                }
            }
        }
    }
}

/**
 * Connection settings as a full Material screen with back
 * navigation. Guardar y conectar probes the server with the
 * entered token first and only enters the studio when it
 * answers, like Android and desktop; a pairing code pasted
 * from `serve` fills server and token.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebConnectionSettings(
    initial: StudioConnection,
    clientFactory: (StudioConnection) -> StudioApiClient,
    onBack: () -> Unit,
    onConnect: (StudioConnection) -> Unit,
) {
    var serverDraft by remember(initial) { mutableStateOf(initial.serverUrl) }
    var tokenDraft by remember(initial) { mutableStateOf(initial.token ?: "") }
    var pairingDraft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var probing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Video Studio") },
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
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            WebConnectionHeader()
            WebConnectionFields(
                serverDraft = serverDraft,
                tokenDraft = tokenDraft,
                onServerChange = { serverDraft = it },
                onTokenChange = { tokenDraft = it },
            )
            OutlinedTextField(
                value = pairingDraft,
                onValueChange = { value ->
                    pairingDraft = value
                    parsePairingCode(value)?.let { parsed ->
                        serverDraft = parsed.serverUrl
                        tokenDraft = parsed.token ?: ""
                        error = null
                    }
                },
                label = { Text("Código de emparejamiento") },
                supportingText = { Text("Pegá el código que imprime video-studio serve.") },
                leadingIcon = { Icon(StudioIcons.Link, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (probing) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
            }
            error?.let { message -> WebConnectionError(message) }
            FilledTonalButton(
                onClick = {
                    when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                        is StudioConnectionValidation.Valid ->
                            scope.launch {
                                probing = true
                                error = null
                                runCatching {
                                    clientFactory(validation.connection).listProjects()
                                }.onSuccess {
                                    probing = false
                                    onConnect(validation.connection)
                                }.onFailure { failure ->
                                    probing = false
                                    error =
                                        if ((failure as? StudioApiException)?.status == 401) {
                                            "Token rechazado. Revisá el token que imprime el servidor."
                                        } else {
                                            "No se pudo conectar. Revisá la dirección " +
                                                "y que el servidor esté iniciado."
                                        }
                                }
                            }
                        is StudioConnectionValidation.Invalid -> error = validation.message
                    }
                },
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
        }
    }
}

/** Connection title and explanation. */
@Composable
private fun WebConnectionHeader() {
    Text(
        "Conectar al servidor",
        style = MaterialTheme.typography.headlineSmall,
    )
    Text(
        "Servidor local con video-studio serve o público con su " +
            "dirección https. El token es el que imprime el servidor al arrancar.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Server address and token inputs with leading icons. */
@Composable
private fun WebConnectionFields(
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

/** Validation error on an error-container surface. */
@Composable
private fun WebConnectionError(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(16.dp),
        )
    }
}
