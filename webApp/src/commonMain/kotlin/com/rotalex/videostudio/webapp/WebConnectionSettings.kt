package com.rotalex.videostudio.webapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import com.rotalex.videostudio.shared.StudioIcons
import com.rotalex.videostudio.shared.parsePairingCode
import com.rotalex.videostudio.shared.validateStudioConnection
import kotlinx.coroutines.launch

private const val HTTP_UNAUTHORIZED: Int = 401

/**
 * Connection settings as a full Material screen. Back
 * navigation shows only when a connection already exists
 * ([onBack] non-null); as the starting gate there is no way
 * back into a studio that never connected. Guardar y conectar
 * probes the server with the entered token first and only
 * enters the studio when it answers, like Android and
 * desktop; a pairing code pasted from `serve` fills server
 * and token.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebConnectionSettings(
    initial: StudioConnection,
    clientFactory: (StudioConnection) -> StudioApiClient,
    onBack: (() -> Unit)?,
    onConnect: (StudioConnection) -> Unit,
) {
    var serverDraft by remember(initial) { mutableStateOf(initial.serverUrl) }
    var tokenDraft by remember(initial) { mutableStateOf(initial.token ?: "") }
    var pairingDraft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var probing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = { WebConnectionTopBar(onBack) },
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.webConnectionColumn(innerPadding),
        ) {
            WebConnectionHeader()
            WebConnectionFields(
                serverDraft = serverDraft,
                tokenDraft = tokenDraft,
                onServerChange = { serverDraft = it },
                onTokenChange = { tokenDraft = it },
            )
            WebConnectionPairingField(
                pairingDraft = pairingDraft,
                onPairingChange = { value ->
                    pairingDraft = value
                    parsePairingCode(value)?.let { parsed ->
                        serverDraft = parsed.serverUrl
                        tokenDraft = parsed.token ?: ""
                        error = null
                    }
                },
            )
            WebConnectionStatus(probing = probing, error = error)
            WebConnectionConnectButton(
                probing = probing,
                onClick = {
                    when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                        is StudioConnectionValidation.Valid -> {
                            scope.launch {
                                probing = true
                                error = null
                                val failure = probeStudioConnection(clientFactory, validation.connection)
                                probing = false
                                if (failure == null) {
                                    onConnect(validation.connection)
                                } else {
                                    error = failure
                                }
                            }
                        }

                        is StudioConnectionValidation.Invalid -> {
                            error = validation.message
                        }
                    }
                },
            )
        }
    }
}

/**
 * Probes [connection] by listing projects; returns the error
 * message to show, or null when the server answered.
 */
private suspend fun probeStudioConnection(
    clientFactory: (StudioConnection) -> StudioApiClient,
    connection: StudioConnection,
): String? =
    runCatching {
        clientFactory(connection).listProjects()
    }.fold(
        onSuccess = { null },
        onFailure = { failure ->
            if ((failure as? StudioApiException)?.status == HTTP_UNAUTHORIZED) {
                "Token rechazado. Revisá el token que imprime el servidor."
            } else {
                "No se pudo conectar. Revisá la dirección " +
                    "y que el servidor esté iniciado."
            }
        },
    )

/** Top app bar; back navigation only when [onBack] is set. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebConnectionTopBar(onBack: (() -> Unit)?) {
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

/** Pairing code input; a parsed code fills server and token. */
@Composable
private fun WebConnectionPairingField(
    pairingDraft: String,
    onPairingChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = pairingDraft,
        onValueChange = onPairingChange,
        label = { Text("Código de emparejamiento") },
        supportingText = { Text("Pegá el código que imprime video-studio serve.") },
        leadingIcon = { Icon(StudioIcons.Link, contentDescription = null) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Guardar y conectar button, disabled while probing. */
@Composable
private fun WebConnectionConnectButton(
    probing: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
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

/** Scrollable full-size column inside the scaffold insets. */
@Composable
private fun Modifier.webConnectionColumn(innerPadding: PaddingValues): Modifier =
    fillMaxSize()
        .padding(innerPadding)
        .consumeWindowInsets(innerPadding)
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 16.dp)

/** Probing indicator and validation error, when present. */
@Composable
private fun WebConnectionStatus(
    probing: Boolean,
    error: String?,
) {
    if (probing) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp))
    }
    error?.let { message ->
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
}
