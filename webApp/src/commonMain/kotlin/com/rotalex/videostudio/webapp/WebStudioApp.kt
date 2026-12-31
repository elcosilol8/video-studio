package com.rotalex.videostudio.webapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioConnectionValidation
import com.rotalex.videostudio.shared.StudioEditorShell
import com.rotalex.videostudio.shared.validateStudioConnection

/**
 * Browser studio shell: the shared adaptive editor (see
 * StudioEditorShell) as a client of a separate API server.
 * The connection bar is the web client's settings: server URL
 * (local `video-studio serve` by default, or a public server)
 * and access token, persisted through [onSaveConnection]
 * (localStorage on the web); saving remounts the shell with a
 * client for the new coordinates. A public server origin must
 * also be the `--api-url` the page was launched with, because
 * the page CSP only allows connecting there and to loopback.
 */
@Composable
fun WebStudioApp(
    initialConnection: StudioConnection = StudioConnection(),
    onSaveConnection: (StudioConnection) -> Unit = {},
    clientFactory: (StudioConnection) -> StudioApiClient,
) {
    var connection by remember { mutableStateOf(initialConnection.normalized()) }
    var serverDraft by remember { mutableStateOf(connection.serverUrl) }
    var tokenDraft by remember { mutableStateOf(connection.token ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(modifier = Modifier.fillMaxSize()) {
        WebConnectionBar(
            serverDraft = serverDraft,
            tokenDraft = tokenDraft,
            status = error ?: "Connected to ${connection.serverUrl}",
            onServerChange = { serverDraft = it },
            onTokenChange = { tokenDraft = it },
            onConnect = {
                when (val validation = validateStudioConnection(serverDraft, tokenDraft)) {
                    is StudioConnectionValidation.Valid -> {
                        error = null
                        connection = validation.connection
                        onSaveConnection(validation.connection)
                    }
                    is StudioConnectionValidation.Invalid -> error = validation.message
                }
            },
        )
        Box(modifier = Modifier.weight(1f)) {
            key(connection) {
                val client = remember(connection) { clientFactory(connection) }
                StudioEditorShell(apiClient = client)
            }
        }
    }
}

/** Connection settings bar: server URL, token, connect. */
@Composable
private fun WebConnectionBar(
    serverDraft: String,
    tokenDraft: String,
    status: String,
    onServerChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onConnect: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = serverDraft,
                    onValueChange = onServerChange,
                    label = { Text("Server URL") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = tokenDraft,
                    onValueChange = onTokenChange,
                    label = { Text("Access token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
                Button(
                    onClick = onConnect,
                    modifier = Modifier.padding(start = 12.dp),
                ) {
                    Text("Connect")
                }
            }
            Text(status, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
