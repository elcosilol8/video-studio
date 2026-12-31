package com.rotalex.videostudio.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private const val SETTINGS_MAX_WIDTH_DP: Int = 720

/**
 * Settings: server URL + token with a real probe before saving,
 * plus appearance. Saving reconnects the whole shell; until the
 * probe succeeds the placeholder UI stays fully usable.
 */
@Composable
internal fun SettingsSection(state: StudioAppState) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .widthIn(max = SETTINGS_MAX_WIDTH_DP.dp)
                .testTag("settings-section"),
    ) {
        PlaceholderBanner(state)
        ConnectionCard(state)
        AppearanceCard(state)
    }
}

@Composable
private fun ConnectionCard(state: StudioAppState) {
    var serverDraft by remember(state.connection) {
        mutableStateOf(state.connection.serverUrl)
    }
    var tokenDraft by remember(state.connection) {
        mutableStateOf(state.connection.token.orEmpty())
    }
    var showToken by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            ConnectionHeader(state)
            ServerUrlField(serverDraft) { serverDraft = it }
            TokenField(tokenDraft, showToken, { tokenDraft = it }) { showToken = !showToken }
            ConnectionActions(
                testing = testing,
                onTest = {
                    when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                        is StudioConnectionValidation.Invalid -> {
                            status = validation.message
                        }

                        is StudioConnectionValidation.Valid -> {
                            testing = true
                            status = "Probando " + validation.connection.serverUrl + "…"
                            scope.launch {
                                status = probeConnection(state, validation.connection)
                                testing = false
                            }
                        }
                    }
                },
                onSave = {
                    when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                        is StudioConnectionValidation.Invalid -> {
                            status = validation.message
                        }

                        is StudioConnectionValidation.Valid -> {
                            status = "Guardado. Conectando…"
                            state.saveAndConnect(validation.connection)
                        }
                    }
                },
            )
            Text(
                status ?: state.config.platformHint,
                style = MaterialTheme.typography.bodySmall,
                modifier =
                    Modifier
                        .testTag("connection-probe-status")
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun ServerUrlField(
    serverUrl: String,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = serverUrl,
        onValueChange = onChange,
        label = { Text("URL del servidor") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("server-url"),
    )
}

@Composable
private fun ConnectionHeader(state: StudioAppState) {
    Text(
        "Conexión al servidor",
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() },
    )
    Text(
        state.phase.statusLabel() + " · " + state.connection.serverUrl,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun TokenField(
    token: String,
    showToken: Boolean,
    onChange: (String) -> Unit,
    onToggleShow: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = token,
            onValueChange = onChange,
            label = { Text("Token de acceso") },
            singleLine = true,
            visualTransformation =
                if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            modifier = Modifier.weight(1f).testTag("server-token"),
        )
        TextButton(onClick = onToggleShow, modifier = Modifier.testTag("toggle-token")) {
            Text(if (showToken) "Ocultar" else "Mostrar")
        }
    }
}

@Composable
private fun ConnectionActions(
    testing: Boolean,
    onTest: () -> Unit,
    onSave: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(
            onClick = onTest,
            enabled = !testing,
            modifier = Modifier.testTag("test-connection"),
        ) { Text(if (testing) "Probando…" else "Probar conexión") }
        Button(onClick = onSave, modifier = Modifier.testTag("save-connection")) {
            Text("Guardar y conectar")
        }
    }
}

/** Probes [connection] with an authenticated projects request. */
internal suspend fun probeConnection(
    state: StudioAppState,
    connection: StudioConnection,
): String {
    val api = state.config.clientFactory(connection)
    return runCatching { api.listProjects() }
        .fold(
            onSuccess = { projects ->
                "Conexión correcta: el servidor aceptó el token (" +
                    projects.size + " proyectos)."
            },
            onFailure = { error ->
                when (val phase = connectionPhaseForFailure(error)) {
                    StudioConnectionPhase.Unauthorized -> {
                        "Unauthorized: el servidor rechazó el token. " +
                            "Revisá el token de serve --token."
                    }

                    is StudioConnectionPhase.Offline -> {
                        "No se pudo conectar: " + phase.reason
                    }

                    else -> {
                        "No se pudo conectar."
                    }
                }
            },
        )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceCard(state: StudioAppState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Text(
                "Apariencia",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "Tema propio de Video Studio (semilla violeta) en claro y oscuro.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioThemeMode.entries.forEach { mode ->
                    if (state.themeMode == mode) {
                        Button(
                            onClick = { state.themeMode = mode },
                            modifier = Modifier.testTag("theme-" + mode.name),
                        ) { Text(mode.label) }
                    } else {
                        OutlinedButton(
                            onClick = { state.themeMode = mode },
                            modifier = Modifier.testTag("theme-" + mode.name),
                        ) { Text(mode.label) }
                    }
                }
            }
        }
    }
}

/** About: identity, version, server and honest capability limits. */
@Composable
internal fun AboutSection(state: StudioAppState) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .widthIn(max = SETTINGS_MAX_WIDTH_DP.dp)
                .testTag("about-section"),
    ) {
        PlaceholderBanner(state)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(16.dp),
            ) {
                Text(
                    "Video Studio",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text("Versión " + state.config.appVersion)
                Text(
                    "Cliente multiplataforma (Android, desktop y web) del API server " +
                        "de video-studio: proyectos, editor de cues con preview 9:16 " +
                        "y jobs de render.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Servidor: " + state.connection.serverUrl +
                        " · " + state.phase.statusLabel(),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        OfflineCard(state)
    }
}

@Composable
private fun OfflineCard(state: StudioAppState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Text(
                "Sin servidor",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "La app abre igual y se puede recorrer completa con datos de " +
                    "ejemplo marcados. Guardar, crear, eliminar, cancelar y " +
                    "renderizar requieren el servidor y quedan deshabilitados " +
                    "con el motivo visible hasta conectar en Ajustes. Las " +
                    "ediciones de ejemplo son locales y se descartan.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!state.phase.serverActionsEnabled) {
                Button(
                    onClick = { state.section = StudioSection.Settings },
                    modifier = Modifier.testTag("about-connect"),
                ) { Text("Conectar servidor") }
            }
        }
    }
}
