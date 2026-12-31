package com.rotalex.videostudio.androidapp

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.Modifier
import com.rotalex.videostudio.shared.StudioConnection
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Default API server address shown in configuration. */
const val DEFAULT_API_BASE_URL: String = "http://127.0.0.1:8080"

private const val HTTP_OK: Int = 200
private const val HTTP_UNAUTHORIZED: Int = 401
private const val PROBE_TIMEOUT_MS: Int = 5000

/**
 * Android entry point. The app is a client of the studio API
 * server and always opens on the shared adaptive shell: with
 * no server configured or reachable it renders the complete
 * placeholder UI with sample data, and the connection (server
 * URL + access token) is edited and probed from the shell's
 * Ajustes section, persisting on device (URL in private
 * preferences, token encrypted in [SecureTokenStore]). Debug
 * intent extras still seed stored configuration; release
 * builds without stored configuration start from the local
 * default address in placeholder mode instead of a blocking
 * configuration screen.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDebuggable =
            (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val tokenStore = SecureTokenStore(this)
        val intentUrl = intent?.getStringExtra("api_url")
        val intentToken = intent?.getStringExtra("token")

        fun resolve() =
            StudioEndpointResolver.resolve(
                isDebuggable = isDebuggable,
                storedBaseUrl = prefs.getString(KEY_BASE_URL, null),
                storedToken = tokenStore.load(),
                intentBaseUrl = intentUrl,
                intentToken = intentToken,
            )

        val initial = resolve()
        if (
            shouldPersistIntentEndpoint(
                isDebuggable = isDebuggable,
                resolution = initial,
                storedBaseUrl = prefs.getString(KEY_BASE_URL, null),
                intentUrl = intentUrl,
                intentToken = intentToken,
            )
        ) {
            val configured = initial as EndpointResolution.Configured
            prefs.edit().putString(KEY_BASE_URL, configured.config.baseUrl).apply()
            tokenStore.save(configured.config.token)
        }

        val connection =
            when (val resolution = resolve()) {
                is EndpointResolution.Configured -> {
                    StudioConnection(resolution.config.baseUrl, resolution.config.token)
                }

                EndpointResolution.Missing -> {
                    StudioConnection(DEFAULT_API_BASE_URL, null)
                }
            }
        val dynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        setContent {
            Surface(modifier = Modifier.fillMaxSize()) {
                AndroidStudioApp(
                    initialConnection = connection,
                    onSaveConnection = { saved ->
                        prefs.edit().putString(KEY_BASE_URL, saved.serverUrl).apply()
                        tokenStore.save(saved.token)
                    },
                    lightScheme = if (dynamic) dynamicLightColorScheme(this) else null,
                    darkScheme = if (dynamic) dynamicDarkColorScheme(this) else null,
                )
            }
        }
    }

    private companion object {
        const val PREFS_NAME = "studio-endpoint"
        const val KEY_BASE_URL = "base_url"
    }
}

/**
 * Result of probing the API server with the entered token:
 * health first, then an authenticated projects request so a
 * wrong token reports unauthorized instead of a false success.
 */
internal fun probeStudioServer(
    baseUrl: String,
    token: String?,
): String {
    val root = baseUrl.trim().trimEnd('/')
    return try {
        val health = getStatus("$root/api/health", token)
        if (health != HTTP_OK) {
            return "El servidor respondió $health en /api/health. Revisá la URL."
        }
        when (val projects = getStatus("$root/api/projects", token)) {
            HTTP_OK -> "Conexión correcta: el servidor aceptó el token."
            HTTP_UNAUTHORIZED -> "Unauthorized: el servidor rechazó el token. Revisá el token de serve --token."
            else -> "El servidor respondió $projects en /api/projects."
        }
    } catch (error: IOException) {
        "No se pudo conectar con $root (${error.message ?: error.javaClass.simpleName}). " +
            "En el celular, 127.0.0.1 es el propio celular: usá la IP local de tu máquina."
    }
}

private fun getStatus(
    url: String,
    token: String?,
): Int {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = PROBE_TIMEOUT_MS
    connection.readTimeout = PROBE_TIMEOUT_MS
    token?.trim()?.takeIf { it.isNotEmpty() }?.let {
        connection.setRequestProperty("X-Studio-Token", it)
    }
    return try {
        connection.responseCode
    } finally {
        connection.disconnect()
    }
}
