package com.rotalex.videostudio.core.engine.render

import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Outcome of acquiring the render lock: a recovery warning when a stale lock was taken over. */
data class LockAcquisition(
    val recoveredWarning: String? = null,
)

/**
 * Atomic per-package render lock (strict-engine Phase 1).
 *
 * Acquisition is `Files.createFile` (atomic create-or-fail), so
 * two racing renders cannot both enter. The lock records
 * `pid=<pid> started=<epochMs> slug=<slug>`; a pre-existing lock
 * is stale — and recovered with a reported warning — when its
 * pid is dead, or when it is older than [MAX_LOCK_AGE_MS] even
 * if the pid still lives. Live locks and legacy/unparseable
 * lock files abort untouched: their owner may be a long render.
 * Recovery renames the stale lock to a unique sibling before
 * creating the new one, so a racing process that just recovered
 * the same stale lock can never have its live lock deleted by
 * this one: exactly one rename wins, the loser aborts.
 */
object RenderLock {
    const val MAX_LOCK_AGE_MS: Long = 24L * 60L * 60L * 1000L
    private const val MS_PER_SECOND: Long = 1000L

    fun acquire(
        lockPath: Path,
        slug: String,
        pid: Long,
        nowMs: Long,
        pidAlive: (Long) -> Boolean,
    ): LockAcquisition {
        val content = "pid=$pid started=$nowMs slug=$slug\n"
        if (tryCreate(lockPath, content)) return LockAcquisition()
        val existing = runCatching { Files.readString(lockPath) }.getOrNull().orEmpty()
        check(isStale(existing, nowMs, pidAlive)) {
            "Render already in progress (lock exists): $lockPath"
        }
        val warning = recoveryWarning(existing, nowMs, lockPath)
        val claimed = claimStale(lockPath, existing)
        check(claimed != null) {
            "Render already in progress (lock exists): $lockPath"
        }
        try {
            check(tryCreate(lockPath, content)) {
                "Render already in progress (lock exists): $lockPath"
            }
        } finally {
            Files.deleteIfExists(claimed)
        }
        return LockAcquisition(recoveredWarning = warning)
    }

    // The FileAlreadyExistsException IS the handled outcome (false = lock taken), never swallowed silently.
    @Suppress("SwallowedException")
    private fun tryCreate(
        lockPath: Path,
        content: String,
    ): Boolean =
        try {
            Files.createFile(lockPath)
            Files.writeString(lockPath, content)
            true
        } catch (error: FileAlreadyExistsException) {
            false
        }

    /**
     * Atomically renames the stale lock aside and verifies the
     * renamed content is still the stale content we judged; a
     * different content means another process recovered first
     * and this lock is live, so it is restored best-effort and
     * recovery aborts.
     */
    private fun claimStale(
        lockPath: Path,
        expectedContent: String,
    ): Path? {
        val claimed = lockPath.resolveSibling(lockPath.fileName.toString() + ".stale-" + UUID.randomUUID())
        val moved = runCatching { Files.move(lockPath, claimed) }.getOrNull()
        val movedContent =
            moved?.let { runCatching { Files.readString(it) }.getOrNull().orEmpty() }
        if (moved != null && movedContent != expectedContent) {
            runCatching { Files.move(moved, lockPath) }
        }
        return moved?.takeIf { movedContent == expectedContent }
    }

    private fun isStale(
        content: String,
        nowMs: Long,
        pidAlive: (Long) -> Boolean,
    ): Boolean {
        val fields = parse(content)
        val pid = fields["pid"]?.toLongOrNull() ?: return false
        val started = fields["started"]?.toLongOrNull()
        return !pidAlive(pid) || (started != null && nowMs - started > MAX_LOCK_AGE_MS)
    }

    private fun recoveryWarning(
        content: String,
        nowMs: Long,
        lockPath: Path,
    ): String {
        val fields = parse(content)
        val started = fields["started"]?.toLongOrNull()
        val ageSeconds = started?.let { ((nowMs - it) / MS_PER_SECOND).coerceAtLeast(0L) }
        return "Recovered stale render lock (pid ${fields["pid"] ?: "?"}, " +
            "age ${ageSeconds ?: "?"}s) at $lockPath"
    }

    private fun parse(content: String): Map<String, String> =
        content
            .trim()
            .split(Regex("\\s+"))
            .mapNotNull { token ->
                val parts = token.split("=", limit = 2)
                if (parts.size == 2) parts[0] to parts[1] else null
            }.toMap()
}
