package com.rotalex.videostudio.tui

import com.jakewharton.mosaic.runMosaicMain
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.system.exitProcess

private const val DEFAULT_REFRESH_INTERVAL_MS = 5_000L

/**
 * Everything the interactive dashboard needs from its host.
 *
 * [snapshotProvider] is re-read on every manual and periodic refresh, so
 * a workspace or server that appears while the placeholder is on screen
 * turns the dashboard live without a restart. [actionExecutor] runs one
 * catalog action; in placeholder mode the reducer never calls it.
 */
data class TuiAppConfig(
    val initial: TuiSource,
    val snapshotProvider: () -> TuiSource,
    val actionExecutor: (actionId: String, jobId: String?) -> TuiActionResult,
    val refreshIntervalMs: Long = DEFAULT_REFRESH_INTERVAL_MS,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val onExit: () -> Unit = { exitProcess(0) },
)

/** Runs the interactive Mosaic dashboard against the current terminal. */
fun runTuiMosaic(config: TuiAppConfig) {
    runMosaicMain {
        TuiApp(config)
    }
}
