package com.rotalex.videostudio.studio.server

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

/** Where a resolved studio token came from, for startup diagnostics. */
enum class StudioTokenSource {
    EXPLICIT,
    STORED,
    GENERATED,
    ROTATED,
}

/** A studio token plus its provenance and backing file, when stored. */
data class ResolvedStudioToken(
    val token: String,
    val source: StudioTokenSource,
    val file: Path? = null,
)

/**
 * Persistent studio token: generated once, stored in the user
 * config directory, and reused by every later `serve` run so
 * web, Android and desktop clients keep working across server
 * restarts with the same token. An explicit `--token` wins and
 * is not written; `--rotate-token` replaces the stored token.
 */
class StudioTokenStore(
    private val file: Path = defaultStudioTokenFile(),
) {
    fun resolve(
        explicit: String?,
        rotate: Boolean = false,
    ): ResolvedStudioToken {
        val supplied = explicit?.trim()?.takeIf { it.isNotEmpty() }
        val stored =
            if (!rotate && supplied == null && Files.isRegularFile(file)) {
                Files.readString(file).trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return when {
            supplied != null && !rotate ->
                ResolvedStudioToken(supplied, StudioTokenSource.EXPLICIT)
            stored != null ->
                ResolvedStudioToken(stored, StudioTokenSource.STORED, file)
            else -> {
                val generated = supplied ?: generateStudioToken()
                write(generated)
                ResolvedStudioToken(
                    generated,
                    if (rotate) StudioTokenSource.ROTATED else StudioTokenSource.GENERATED,
                    file,
                )
            }
        }
    }

    private fun write(token: String) {
        file.parent?.let { Files.createDirectories(it) }
        Files.writeString(file, token + "\n")
        runCatching {
            Files.setPosixFilePermissions(
                file,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }
}

/** Default token file under the per-user config directory. */
fun defaultStudioTokenFile(
    env: Map<String, String> = System.getenv(),
    home: Path = Path.of(System.getProperty("user.home")),
    osName: String = System.getProperty("os.name").orEmpty(),
): Path {
    val configDir =
        when {
            osName.contains("win", ignoreCase = true) ->
                Path.of(env["APPDATA"] ?: home.resolve("AppData").resolve("Roaming").toString())
            osName.contains("mac", ignoreCase = true) ->
                home.resolve("Library").resolve("Application Support")
            else ->
                Path.of(env["XDG_CONFIG_HOME"] ?: home.resolve(".config").toString())
        }
    return configDir.resolve("video-studio").resolve("studio-token")
}
