package com.rotalex.videostudio.core.engine.render

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Outcome of acquiring the render lock: a recovery warning when a
 * stale lock was taken over, plus the held OS file lock. The
 * holder must [close] it when the render ends; closing deletes
 * the lock file (while the OS lock is still held) and releases.
 */
class LockAcquisition(
    val recoveredWarning: String? = null,
    private val channel: FileChannel? = null,
    private val fileLock: FileLock? = null,
    private val lockPath: Path? = null,
    private val token: String? = null,
) : Closeable {
    override fun close() {
        val path = lockPath
        if (path != null && token != null) {
            // Delete only our own lock file, and only while the OS
            // lock is still held: a contender that opened the old
            // inode detects the unlink via its token re-read (see
            // acquire) and aborts instead of double-holding.
            val current = runCatching { Files.readString(path) }.getOrNull()
            if (current != null && current.contains("token=$token")) {
                runCatching { Files.deleteIfExists(path) }
            }
        }
        runCatching { fileLock?.release() }
        runCatching { channel?.close() }
        if (path != null && token != null) {
            val current = runCatching { Files.readString(path) }.getOrNull()
            if (current != null && current.contains("token=$token")) {
                runCatching { Files.deleteIfExists(path) }
            }
        }
    }
}

/**
 * Per-package render lock (strict-engine Phase 1, race-fixed).
 *
 * Mutual exclusion is an OS advisory file lock
 * ([FileChannel.tryLock]) held for the whole render, not file
 * existence: the previous create-or-fail + delete-and-recreate
 * stale recovery had a race where two recoverers could delete
 * each other's fresh lock and both enter. With the OS lock,
 * exactly one contender holds it; a crashed holder releases it
 * automatically, so recovery needs no deletion at all.
 *
 * The file content (`pid=… started=… slug=… token=…`) remains
 * as diagnostics and as the legacy guard: a lock file written
 * by an older binary (which held no OS lock) whose pid is alive
 * and younger than [MAX_LOCK_AGE_MS], or whose content is
 * unparseable, still aborts untouched — its owner may be a long
 * render. A dead-pid or over-age legacy file is taken over with
 * a reported warning. After writing our content we re-read it
 * through the path and verify our token: if the path was
 * unlinked/replaced under us (previous holder closing), we
 * abort rather than hold a lock nobody else can see.
 */
object RenderLock {
    const val MAX_LOCK_AGE_MS: Long = 24L * 60L * 60L * 1000L
    private const val MS_PER_SECOND: Long = 1000L
    private const val MAX_LOCK_BYTES: Int = 4096

    // Any failure after taking the OS lock must release it before propagating.
    @Suppress("TooGenericExceptionCaught")
    fun acquire(
        lockPath: Path,
        slug: String,
        pid: Long,
        nowMs: Long,
        pidAlive: (Long) -> Boolean,
    ): LockAcquisition {
        Files.createDirectories(lockPath.toAbsolutePath().parent)
        val channel =
            FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
            )
        val fileLock = tryLock(channel, lockPath)
        try {
            val existing = readChannel(channel)
            val warning = legacyGuard(existing, pid, nowMs, lockPath, pidAlive)
            val token = UUID.randomUUID().toString()
            val content = "pid=$pid started=$nowMs slug=$slug token=$token\n"
            channel.truncate(0)
            channel.position(0)
            channel.write(ByteBuffer.wrap(content.encodeToByteArray()))
            channel.force(true)
            val throughPath = runCatching { Files.readString(lockPath) }.getOrNull()
            val visible =
                if (throughPath != null) {
                    throughPath.contains("token=$token")
                } else {
                    Files.exists(lockPath) && readChannel(channel).contains("token=$token")
                }
            check(visible) {
                "Render already in progress (lock exists): $lockPath"
            }
            return LockAcquisition(
                recoveredWarning = warning,
                channel = channel,
                fileLock = fileLock,
                lockPath = lockPath,
                token = token,
            )
        } catch (error: Throwable) {
            runCatching { fileLock.release() }
            runCatching { channel.close() }
            throw error
        }
    }

    /**
     * Takes the OS lock or aborts as already-in-progress, closing
     * [channel] either way it fails. Same-JVM contention surfaces
     * as [OverlappingFileLockException]; it is kept as the cause
     * instead of being swallowed.
     */
    private fun tryLock(
        channel: FileChannel,
        lockPath: Path,
    ): FileLock {
        val fileLock =
            try {
                channel.tryLock()
            } catch (error: OverlappingFileLockException) {
                runCatching { channel.close() }
                val failure =
                    IllegalStateException("Render already in progress (lock exists): $lockPath")
                failure.initCause(error)
                throw failure
            }
        if (fileLock == null) {
            runCatching { channel.close() }
            error("Render already in progress (lock exists): $lockPath")
        }
        return fileLock
    }

    /**
     * Null when [existing] is empty (fresh file: no warning), a
     * recovery warning when it is a stale legacy lock, and an
     * abort when a legacy holder may still be rendering.
     */
    private fun legacyGuard(
        existing: String,
        ownPid: Long,
        nowMs: Long,
        lockPath: Path,
        pidAlive: (Long) -> Boolean,
    ): String? {
        if (existing.isBlank()) return null
        val fields = parse(existing)
        val ownerPid = fields["pid"]?.toLongOrNull()
        check(ownerPid != null) { "Render already in progress (lock exists): $lockPath" }
        val started = fields["started"]?.toLongOrNull()
        val stale = ownerPid == ownPid || !pidAlive(ownerPid) || (started != null && nowMs - started > MAX_LOCK_AGE_MS)
        check(stale) { "Render already in progress (lock exists): $lockPath" }
        val ageSeconds = started?.let { ((nowMs - it) / MS_PER_SECOND).coerceAtLeast(0L) }
        return "Recovered stale render lock (pid $ownerPid, age ${ageSeconds ?: "?"}s) at $lockPath"
    }

    private fun readChannel(channel: FileChannel): String {
        val size = channel.size()
        if (size <= 0L) return ""
        val buffer = ByteBuffer.allocate(size.toInt().coerceAtMost(MAX_LOCK_BYTES))
        channel.position(0)
        while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
            // drain until EOF or buffer full
        }
        return String(buffer.array(), 0, buffer.position(), Charsets.UTF_8)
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
