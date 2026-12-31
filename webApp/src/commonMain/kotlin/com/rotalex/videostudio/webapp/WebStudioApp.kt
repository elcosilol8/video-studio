package com.rotalex.videostudio.webapp

import androidx.compose.runtime.Composable
import com.rotalex.videostudio.shared.StudioApiClient
import com.rotalex.videostudio.shared.StudioAppConfig
import com.rotalex.videostudio.shared.StudioAppShell
import com.rotalex.videostudio.shared.StudioConnection

/**
 * Browser studio app: the shared adaptive shell (see
 * StudioAppShell) as a client of a separate API server. With
 * no server reachable it opens on the complete placeholder UI
 * with sample data; connection settings live in its Ajustes
 * section and persist through [onSaveConnection]
 * (localStorage on the web). A public server origin must also
 * be the `--api-url` the page was launched with, because the
 * page CSP only allows connecting there and to loopback.
 */
@Composable
fun WebStudioApp(
    initialConnection: StudioConnection = StudioConnection(),
    onSaveConnection: (StudioConnection) -> Unit = {},
    clientFactory: (StudioConnection) -> StudioApiClient,
) {
    StudioAppShell(
        config =
            StudioAppConfig(
                initialConnection = initialConnection,
                clientFactory = clientFactory,
                onSaveConnection = onSaveConnection,
                platformHint =
                    "Servidor local: video-studio serve " +
                        "(http://127.0.0.1:8080). Un servidor público " +
                        "debe ser el --api-url con el que se lanzó esta " +
                        "página (la CSP solo permite conectar ahí y a " +
                        "loopback).",
            ),
    )
}
