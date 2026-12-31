package com.rotalex.videostudio.core.engine.androidapp

/**
 * Error presentation and privacy-respecting telemetry: mapping internal
 * errors to user copy/actions, and an analytics event queue that honours
 * opt-out, batches, and never carries user content.
 */
public data class UserError(
    public val title: String,
    public val message: String,
    public val primaryAction: ErrorAction,
    public val secondaryAction: ErrorAction? = null,
    public val showAs: ErrorSurface = ErrorSurface.SNACKBAR,
)

public enum class ErrorAction {
    RETRY,
    SIGN_IN,
    GO_OFFLINE_MODE,
    FREE_STORAGE,
    UPGRADE,
    DISMISS,
    CONTACT_SUPPORT,
    REVIEW_CONFLICT,
}

public enum class ErrorSurface { SNACKBAR, DIALOG, INLINE, BANNER, SILENT }

public fun presentError(
    error: AppError,
    context: String = "",
): UserError =
    when (error) {
        is AppError.Validation ->
            UserError(
                title = "Check the highlighted fields",
                message = error.reason,
                primaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.INLINE,
            )
        is AppError.NotFound ->
            UserError(
                title = "Not found",
                message = "This ${error.what} may have been deleted.",
                primaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.DIALOG,
            )
        is AppError.Unauthorized ->
            UserError(
                title = "Session expired",
                message = "Sign in again to continue. Your local work is safe.",
                primaryAction = ErrorAction.SIGN_IN,
                showAs = ErrorSurface.DIALOG,
            )
        is AppError.Forbidden ->
            UserError(
                title = "Not allowed",
                message = "Your role does not allow this action.",
                primaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.DIALOG,
            )
        is AppError.Conflict ->
            UserError(
                title = "Sync conflict",
                message = "This changed on another device. Review both versions.",
                primaryAction = ErrorAction.REVIEW_CONFLICT,
                secondaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.DIALOG,
            )
        is AppError.Offline ->
            UserError(
                title = "You're offline",
                message =
                    if (error.queued) {
                        "Saved on this device; it will sync when you reconnect."
                    } else {
                        "This needs a connection."
                    },
                primaryAction = ErrorAction.GO_OFFLINE_MODE,
                showAs = ErrorSurface.SNACKBAR,
            )
        is AppError.Network ->
            UserError(
                title = "Connection problem",
                message =
                    when (error.status) {
                        429 -> "Too many requests. Wait a moment and retry."
                        in 500..599 -> "The server had a problem. Retry in a moment."
                        else -> "Could not reach the server."
                    },
                primaryAction = ErrorAction.RETRY,
                secondaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.SNACKBAR,
            )
        is AppError.StorageFull ->
            UserError(
                title = "Not enough storage",
                message =
                    "Needs ${Bytes.format(error.neededBytes)}, " +
                        "${Bytes.format(error.availableBytes)} free.",
                primaryAction = ErrorAction.FREE_STORAGE,
                secondaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.DIALOG,
            )
        is AppError.QuotaExceeded ->
            UserError(
                title = "Plan limit reached",
                message = "Your plan allows ${error.limit} ${error.quota}.",
                primaryAction = ErrorAction.UPGRADE,
                secondaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.DIALOG,
            )
        is AppError.Cancelled ->
            UserError(
                title = "Cancelled",
                message = "",
                primaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.SILENT,
            )
        is AppError.Unsupported ->
            UserError(
                title = "Not supported on this device",
                message = "${error.feature} needs Android API ${error.minSdk} or newer.",
                primaryAction = ErrorAction.DISMISS,
                showAs = ErrorSurface.DIALOG,
            )
        is AppError.Internal ->
            UserError(
                title = "Something went wrong",
                message = "Retry, and contact support if it keeps happening.",
                primaryAction = ErrorAction.RETRY,
                secondaryAction = ErrorAction.CONTACT_SUPPORT,
                showAs = ErrorSurface.SNACKBAR,
            )
    }

/**
 * Analytics events: a closed taxonomy. Property values are enums/numbers/
 * booleans by construction — there is no free-text field to leak titles,
 * emails or file names into telemetry.
 */
public sealed interface AnalyticsEvent {
    public val name: String

    public fun properties(): Map<String, String>

    public data class ScreenViewed(
        public val route: String,
    ) : AnalyticsEvent {
        override val name: String = "screen_viewed"

        override fun properties(): Map<String, String> = mapOf("route" to route)
    }

    public data class ProjectCreated(
        public val fromTemplate: Boolean,
    ) : AnalyticsEvent {
        override val name: String = "project_created"

        override fun properties(): Map<String, String> = mapOf("from_template" to fromTemplate.toString())
    }

    public data class RenderQueued(
        public val target: RenderTarget,
        public val heightPx: Int,
        public val durationSeconds: Long,
    ) : AnalyticsEvent {
        override val name: String = "render_queued"

        override fun properties(): Map<String, String> =
            mapOf(
                "target" to target.name,
                "height_px" to heightPx.toString(),
                "duration_s" to durationSeconds.toString(),
            )
    }

    public data class RenderFinished(
        public val success: Boolean,
        public val elapsedSeconds: Long,
        public val attempts: Int,
    ) : AnalyticsEvent {
        override val name: String = "render_finished"

        override fun properties(): Map<String, String> =
            mapOf(
                "success" to success.toString(),
                "elapsed_s" to elapsedSeconds.toString(),
                "attempts" to attempts.toString(),
            )
    }

    public data class SyncCompleted(
        public val pushedCount: Int,
        public val conflictCount: Int,
    ) : AnalyticsEvent {
        override val name: String = "sync_completed"

        override fun properties(): Map<String, String> =
            mapOf(
                "pushed" to pushedCount.toString(),
                "conflicts" to conflictCount.toString(),
            )
    }

    public data class OfflinePeriodEnded(
        public val durationSeconds: Long,
    ) : AnalyticsEvent {
        override val name: String = "offline_period_ended"

        override fun properties(): Map<String, String> = mapOf("duration_s" to durationSeconds.toString())
    }

    public data class FeatureUsed(
        public val feature: String,
    ) : AnalyticsEvent {
        override val name: String = "feature_used"

        override fun properties(): Map<String, String> = mapOf("feature" to feature)
    }

    public data class ErrorShown(
        public val errorCode: String,
        public val surface: ErrorSurface,
    ) : AnalyticsEvent {
        override val name: String = "error_shown"

        override fun properties(): Map<String, String> =
            mapOf(
                "code" to errorCode,
                "surface" to surface.name,
            )
    }
}

public data class QueuedEvent(
    public val event: AnalyticsEvent,
    public val atMs: EpochMs,
    public val sessionId: String,
)

/**
 * Telemetry queue with opt-out and batching. When analytics is disabled,
 * events are dropped at enqueue time — not stored "just in case".
 */
public class TelemetryQueue(
    private val capacity: Int = 500,
    private val batchSize: Int = 50,
) {
    private val queue = ArrayDeque<QueuedEvent>()
    public var droppedCount: Long = 0
        private set

    public val size: Int get() = queue.size

    public fun enqueue(
        event: AnalyticsEvent,
        atMs: EpochMs,
        sessionId: String,
        enabled: Boolean,
    ) {
        if (!enabled) {
            droppedCount++
            return
        }
        if (queue.size >= capacity) {
            queue.removeFirst()
            droppedCount++
        }
        queue.addLast(QueuedEvent(event, atMs, sessionId))
    }

    /** Whether a flush is due: full batch or oldest event too old. */
    public fun flushDue(
        nowMs: EpochMs,
        maxAgeMs: Long = 5 * 60_000,
    ): Boolean {
        if (queue.isEmpty()) return false
        if (queue.size >= batchSize) return true
        return nowMs - queue.first().atMs >= maxAgeMs
    }

    public fun drainBatch(): List<QueuedEvent> {
        val batch = queue.take(batchSize)
        repeat(batch.size) { queue.removeFirst() }
        return batch
    }

    /** Opt-out after the fact purges everything queued. */
    public fun purge() {
        droppedCount += queue.size
        queue.clear()
    }

    public fun peek(): List<QueuedEvent> = queue.toList()
}

/**
 * Crash-report scrubbing: strips anything that looks like an email, token
 * or file path from free text before it leaves the device.
 */
public object LogScrubber {
    private val emailPattern = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val bearerPattern = Regex("(?i)bearer\\s+[A-Za-z0-9._-]+")
    private val pathPattern = Regex("(/storage|/data|/sdcard)[^\\s\"']*")
    private val longTokenPattern = Regex("\\b[A-Za-z0-9_-]{40,}\\b")

    public fun scrub(text: String): String =
        text
            .replace(emailPattern, "<email>")
            .replace(bearerPattern, "Bearer <token>")
            .replace(pathPattern, "<path>")
            .replace(longTokenPattern, "<token>")
}

/** Structured log line model (the shell writes via Logcat/file). */
public enum class LogLevel { DEBUG, INFO, WARN, ERROR }

public data class LogEntry(
    public val level: LogLevel,
    public val tag: String,
    public val message: String,
    public val atMs: EpochMs,
) {
    public fun render(): String = "${level.name.first()}/$tag: ${LogScrubber.scrub(message)}"
}

public class RingLog(
    private val capacity: Int = 1_000,
) {
    private val entries = ArrayDeque<LogEntry>()

    public fun log(
        level: LogLevel,
        tag: String,
        message: String,
        atMs: EpochMs,
    ) {
        entries.addLast(LogEntry(level, tag, message, atMs))
        while (entries.size > capacity) entries.removeFirst()
    }

    public fun entries(minLevel: LogLevel = LogLevel.DEBUG): List<LogEntry> = entries.filter { it.level.ordinal >= minLevel.ordinal }

    /** Export for a support bundle, already scrubbed. */
    public fun export(): String = entries.joinToString("\n") { it.render() }

    public val size: Int get() = entries.size
}
