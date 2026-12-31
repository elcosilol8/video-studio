package com.rotalex.videostudio.androidapp

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import com.rotalex.videostudio.shared.StudioAppConfig
import com.rotalex.videostudio.shared.StudioAppShell
import com.rotalex.videostudio.shared.StudioConnection
import com.rotalex.videostudio.shared.createStudioApiClient

/**
 * Android studio app: the shared adaptive shell (see
 * StudioAppShell) as a client of the studio API server. The
 * app always opens — with no server configured or reachable it
 * shows the complete placeholder UI with sample data, and the
 * connection is set from its Ajustes section, persisted by
 * [onSaveConnection] (URL in private preferences, token
 * encrypted). Dynamic color schemes are injected by the
 * activity on API 31+.
 */
@Composable
fun AndroidStudioApp(
    initialConnection: StudioConnection,
    onSaveConnection: (StudioConnection) -> Unit,
    lightScheme: ColorScheme? = null,
    darkScheme: ColorScheme? = null,
) {
    StudioAppShell(
        config =
            StudioAppConfig(
                initialConnection = initialConnection,
                clientFactory = { connection ->
                    createStudioApiClient(
                        baseUrl = connection.serverUrl,
                        tokenProvider = { connection.token },
                    )
                },
                onSaveConnection = onSaveConnection,
                platformHint =
                    "En el celular, 127.0.0.1 es el propio celular: " +
                        "para tu máquina usá su IP local, por ejemplo " +
                        "http://192.168.1.10:8080; un servidor público " +
                        "va con su URL https. El token es el de " +
                        "serve --token y se guarda cifrado en el equipo.",
                lightScheme = lightScheme,
                darkScheme = darkScheme,
            ),
    )
}
