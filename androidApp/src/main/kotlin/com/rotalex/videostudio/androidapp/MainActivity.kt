package com.rotalex.videostudio.androidapp

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.rotalex.videostudio.shared.parsePairingCode
import com.rotalex.videostudio.shared.StudioIcons
import com.rotalex.videostudio.shared.StudioTheme
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Default API server address shown in configuration. */
const val DEFAULT_API_BASE_URL: String = "http://127.0.0.1:8080"

private const val HTTP_OK: Int = 200
private const val HTTP_UNAUTHORIZED: Int = 401
private const val PROBE_TIMEOUT_MS: Int = 5000

/**
 * Android entry point. The app is a client of the studio API
 * server: configuration (server URL + access token) is always
 * reachable from the top app bar overflow menu, persists on device (URL in
 * private preferences, token encrypted in [SecureTokenStore]),
 * and can be tested against the server before saving. Debug
 * intent extras still seed stored configuration.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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

        var resolution by mutableStateOf(resolve())
        var showConfig by mutableStateOf(resolution is EndpointResolution.Missing)
        setContent {
            StudioTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val current = resolution
                    if (showConfig || current is EndpointResolution.Missing) {
                        val configured = (current as? EndpointResolution.Configured)?.config
                        EndpointConfigScreen(
                            initialBaseUrl = configured?.baseUrl ?: DEFAULT_API_BASE_URL,
                            initialToken = configured?.token ?: "",
                            canCancel = current is EndpointResolution.Configured,
                            onCancel = { showConfig = false },
                            onSave = { baseUrl, token ->
                                prefs.edit().putString(KEY_BASE_URL, baseUrl).apply()
                                tokenStore.save(token)
                                resolution = resolve()
                                showConfig = false
                            },
                        )
                    } else if (current is EndpointResolution.Configured) {
                        ConnectedShell(
                            config = current.config,
                            onOpenConfig = { showConfig = true },
                        )
                    }
                }
            }
        }
    }


    private companion object {
        const val PREFS_NAME = "studio-endpoint"
        const val KEY_BASE_URL = "base_url"
    }
}

/** Connected state: the shared shell owns bars, navigation and CRUD. */
@Composable
private fun ConnectedShell(
    config: EndpointConfig,
    onOpenConfig: () -> Unit,
) {
    AndroidStudioApp(
        baseUrl = config.baseUrl,
        token = config.token,
        onOpenSettings = onOpenConfig,
    )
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
            HTTP_UNAUTHORIZED -> "Unauthorized: token rechazado. Usá el que imprime video-studio serve."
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

/**
 * Connection-first gate: nothing of the studio shows until the
 * server answers. One primary action (connect, which probes
 * first), connection test as secondary, status on a tonal
 * surface. Values persist only on this device; the token is
 * stored encrypted.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EndpointConfigScreen(
    initialBaseUrl: String,
    initialToken: String,
    canCancel: Boolean,
    onCancel: () -> Unit,
    onSave: (baseUrl: String, token: String?) -> Unit,
) {
    var baseUrl by remember { mutableStateOf(initialBaseUrl) }
    var token by remember { mutableStateOf(initialToken) }
    var status by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Conectar") },
                navigationIcon = {
                    if (canCancel) {
                        IconButton(onClick = onCancel) {
                            Icon(StudioIcons.ArrowBack, contentDescription = "Volver")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(modifier = configColumnModifier(innerPadding)) {
            ConfigHeader()
            Spacer(modifier = Modifier.height(24.dp))
            ConfigFields(
                baseUrl = baseUrl,
                token = token,
                onBaseUrlChange = { baseUrl = it },
                onTokenChange = { token = it },
            )
            Spacer(modifier = Modifier.height(16.dp))
            PairingCard(pairing) { value, parsed ->
                pairing = value
                if (parsed != null) {
                    baseUrl = parsed.serverUrl
                    token = parsed.token.orEmpty()
                    status = "Código de emparejamiento leído. Tocá Conectar."
                }
            }
            status?.let { message ->
                Spacer(modifier = Modifier.height(16.dp))
                ConfigStatus(message, testing)
            }
            Spacer(modifier = Modifier.height(24.dp))
            ConfigActions(
                testing = testing,
                canCancel = canCancel,
                onCancel = onCancel,
                onSaveClick = {
                    probe(baseUrl, token, { status = it }, { testing = it }) { url, value ->
                        onSave(url, value)
                    }
                },
                onTestClick = {
                    probe(baseUrl, token, { status = it }, { testing = it }, null)
                },
            )
        }
    }
}

/** Insets-aware scroll column for the connect gate. */
@Composable
private fun configColumnModifier(innerPadding: androidx.compose.foundation.layout.PaddingValues) =
    Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .consumeWindowInsets(innerPadding)
        .imePadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 16.dp)

/** Probes the server; only a successful probe may enter the app. */
private fun probe(
    baseUrl: String,
    token: String,
    onStatus: (String) -> Unit,
    onTesting: (Boolean) -> Unit,
    onConnected: ((String, String?) -> Unit)?,
) {
    when (val validation = validateEndpointInput(baseUrl, token)) {
        is EndpointInputValidation.Invalid -> onStatus(validation.message)
        is EndpointInputValidation.Valid -> {
            onTesting(true)
            onStatus("Conectando…")
            Executors.newSingleThreadExecutor().execute {
                val result = probeStudioServer(validation.baseUrl, validation.token)
                onTesting(false)
                if (onConnected != null && result.startsWith("Conexión correcta")) {
                    onConnected(validation.baseUrl, validation.token)
                } else {
                    onStatus(result)
                }
            }
        }
    }
}

/** Status line on a tonal surface, with progress while probing. */
@Composable
private fun ConfigStatus(message: String, testing: Boolean) {
    val failed = !testing && !message.startsWith("Conexión correcta") &&
        !message.startsWith("Código")
    Surface(
        color = if (failed) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (failed) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            if (testing) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
            }
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Pairing link input inside its own tonal card. */
@Composable
private fun PairingCard(
    value: String,
    onChange: (String, com.rotalex.videostudio.shared.StudioConnection?) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Text("Emparejar", style = MaterialTheme.typography.titleMedium)
            Text(
                "Pegá el código que imprime video-studio serve y se completan " +
                    "la URL y el token.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = value,
                onValueChange = { onChange(it, parsePairingCode(it)) },
                label = { Text("Código de emparejamiento") },
                leadingIcon = {
                    Icon(StudioIcons.QrCode, contentDescription = null)
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Configuration actions: one primary, test secondary, cancel tertiary. */
@Composable
private fun ConfigActions(
    testing: Boolean,
    canCancel: Boolean,
    onCancel: () -> Unit,
    onSaveClick: () -> Unit,
    onTestClick: () -> Unit,
) {
    Column {
        Button(
            onClick = onSaveClick,
            enabled = !testing,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Icon(
                StudioIcons.Link,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
            Text(if (testing) "Conectando…" else "Conectar")
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = onTestClick,
            enabled = !testing,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Icon(
                StudioIcons.Refresh,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
            Text(if (testing) "Probando…" else "Probar conexión")
        }
        if (canCancel) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                Text("Cancelar")
            }
        }
    }
}

/** Server URL and token inputs with leading icons and support text. */
@Composable
private fun ConfigFields(
    baseUrl: String,
    token: String,
    onBaseUrlChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
) {
    Column {
        OutlinedTextField(
            value = baseUrl,
            onValueChange = onBaseUrlChange,
            label = { Text("URL del API server") },
            supportingText = {
                Text("En el celular usá la IP local de tu máquina, no 127.0.0.1")
            },
            leadingIcon = { Icon(StudioIcons.Link, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = token,
            onValueChange = onTokenChange,
            label = { Text("Token de acceso") },
            supportingText = { Text("El que imprime video-studio serve al arrancar") },
            leadingIcon = { Icon(StudioIcons.Lock, contentDescription = null) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Connection title with the studio mark and explanation. */
@Composable
private fun ConfigHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                Icon(
                    StudioIcons.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Text("Video Studio", style = MaterialTheme.typography.headlineMedium)
        Text(
            "La app consume el API server de video-studio. Ingresá su dirección " +
                "y el token de acceso que imprime video-studio serve. Por ejemplo " +
                "http://192.168.1.10:8080 en tu Wi-Fi; un servidor público va con " +
                "su URL https.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
