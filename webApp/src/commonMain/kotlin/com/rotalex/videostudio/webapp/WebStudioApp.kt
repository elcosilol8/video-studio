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
import com.rotalex.videostudio.shared.StudioEditorShell

/**
 * Browser studio shell: the shared adaptive editor (see
 * StudioEditorShell) on the platform-injected API client
 * (same-origin by default), plus the access-token bar. The
 * token is the value passed to `serve --token`; it persists
 * through [onSaveToken] (localStorage on the web) and saving
 * remounts the shell so every API request reloads with it.
 * Without this bar the web client read a token nobody could
 * enter and every protected route answered unauthorized.
 */
@Composable
fun WebStudioApp(
    apiClient: StudioApiClient,
    initialToken: String = "",
    onSaveToken: (String) -> Unit = {},
) {
    var draft by remember { mutableStateOf(initialToken) }
    var savedVersion by remember { mutableStateOf(0) }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Access token (serve --token)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        onSaveToken(draft.trim())
                        savedVersion += 1
                    },
                    modifier = Modifier.padding(start = 12.dp),
                ) {
                    Text("Save token")
                }
            }
        }
        Box(modifier = Modifier.weight(1f)) {
            key(savedVersion) {
                StudioEditorShell(apiClient = apiClient)
            }
        }
    }
}
