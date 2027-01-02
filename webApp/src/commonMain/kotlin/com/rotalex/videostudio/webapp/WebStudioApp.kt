package com.rotalex.videostudio.webapp

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.StudioEditorShell
import com.rotalex.videostudio.shared.StudioEditorShellConfig
import com.rotalex.videostudio.shared.StudioTheme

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
 *
 * When [initialNeedsConnection] is set (nothing stored, or the
 * injected server differs from the stored one and no token was
 * injected; see resolveStudioConnection), the app starts on
 * the connection form with no way back, like Android: nothing
 * of the studio shows, and no request is sent, until the user
 * connects. With a usable connection the shell shows first and
 * its full placeholder covers a server that is down.
 */
@Composable
fun WebStudioApp(
    initialConnection: StudioConnection = StudioConnection(),
    initialNeedsConnection: Boolean = false,
    onSaveConnection: (StudioConnection) -> Unit = {},
    clientFactory: (StudioConnection) -> StudioApiClient,
) {
    var connection by remember { mutableStateOf(initialConnection.normalized()) }
    var hasConnection by remember { mutableStateOf(!initialNeedsConnection) }
    var showConnection by remember { mutableStateOf(initialNeedsConnection) }
    StudioTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            if (showConnection) {
                WebConnectionSettings(
                    initial = connection,
                    clientFactory = clientFactory,
                    onBack =
                        if (hasConnection) {
                            { showConnection = false }
                        } else {
                            null
                        },
                    onConnect = { saved ->
                        connection = saved
                        hasConnection = true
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
