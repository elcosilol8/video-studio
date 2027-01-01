package com.rotalex.videostudio.core.engine.render

import java.nio.file.Files
import java.nio.file.Path

/**
 * Swap activity observed over one measured interval: pages
 * swapped in/out system-wide while the interval ran.
 *
 * A bench run taken while the machine swaps measures the swap
 * file, not the engine (strict-engine Phase 4 deviation). The
 * fingerprint's swap *total* cannot detect that; only the
 * before/after delta of the kernel counters can. Counters are
 * system-wide, so unrelated swap activity also contaminates —
 * correctly: it still perturbs the measurement.
 */
data class SwapDelta(
    val swapInPages: Long,
    val swapOutPages: Long,
) {
    val contaminated: Boolean get() = swapInPages > 0L || swapOutPages > 0L

    companion object {
        val NONE: SwapDelta = SwapDelta(0L, 0L)
    }
}

/**
 * Reads cumulative swap counters (`pswpin`/`pswpout` in
 * `/proc/vmstat` on Linux). Returns null where the counters are
 * unavailable — declared unknown, never fabricated as zero.
 */
object SwapActivitySampler {
    private val vmstat: Path = Path.of("/proc/vmstat")

    fun counters(): SwapDelta? {
        if (!Files.isRegularFile(vmstat)) return null
        val text = runCatching { Files.readString(vmstat) }.getOrNull() ?: return null
        return parseVmstat(text)
    }

    /** Delta between two cumulative readings; null when either is unknown. */
    fun delta(
        before: SwapDelta?,
        after: SwapDelta?,
    ): SwapDelta? =
        if (before == null || after == null) {
            null
        } else {
            SwapDelta(
                swapInPages = (after.swapInPages - before.swapInPages).coerceAtLeast(0L),
                swapOutPages = (after.swapOutPages - before.swapOutPages).coerceAtLeast(0L),
            )
        }

    /** Parses `pswpin`/`pswpout` lines out of vmstat text; null when absent. */
    internal fun parseVmstat(text: String): SwapDelta? {
        var swapIn: Long? = null
        var swapOut: Long? = null
        for (line in text.lineSequence()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size != 2) continue
            when (parts[0]) {
                "pswpin" -> swapIn = parts[1].toLongOrNull()
                "pswpout" -> swapOut = parts[1].toLongOrNull()
            }
        }
        val inPages = swapIn ?: return null
        val outPages = swapOut ?: return null
        return SwapDelta(swapInPages = inPages, swapOutPages = outPages)
    }
}
