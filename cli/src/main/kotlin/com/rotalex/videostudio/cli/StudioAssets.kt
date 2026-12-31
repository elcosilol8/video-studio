package com.rotalex.videostudio.cli

import java.nio.file.Files
import java.nio.file.Path

/**
 * Locates a locally built web client distribution under the
 * workspace, used by `web` (and `serve --with-web`) as the
 * developer precedence source ahead of the cache and the
 * Release download. The Compose Wasm bundle wins, then the
 * Compose JS bundle, then the legacy studio web shell.
 * Developers build them with `:webApp:wasmJsBrowserDistribution`
 * (or `:studio:web:build` for the legacy shell).
 */
object StudioAssets {
    private val CANDIDATES: List<String> =
        listOf(
            "webApp/build/dist/wasmJs/productionExecutable",
            "webApp/build/dist/js/productionExecutable",
            "studio/web/build/dist",
        )

    /**
     * Locates the built shell (`index.html`) under the first
     * candidate distribution that has one; null when nothing
     * was built.
     */
    fun findAssets(root: Path): Path? {
        for (candidate in CANDIDATES) {
            val dist = root.resolve(candidate)
            if (!Files.isDirectory(dist)) continue
            val found =
                Files.walk(dist).use { stream ->
                    stream
                        .filter { Files.isRegularFile(it) && it.fileName.toString() == "index.html" }
                        .findFirst()
                        .orElse(null)
                        ?.parent
                }
            if (found != null) return found
        }
        return null
    }
}
