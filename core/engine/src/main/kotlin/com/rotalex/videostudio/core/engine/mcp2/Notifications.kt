package com.rotalex.videostudio.core.engine.mcp2

/**
 * Server-initiated notifications: progress, resource updates, approval
 * decisions, render completion, tool-list changes.
 *
 * Notifications are how an agent avoids polling: subscribe to a resource,
 * get `notifications/resources/updated`; start a render with a progress
 * token, get progress events. Delivery is per-session with a bounded queue;
 * a slow client drops low-priority progress events rather than blocking the
 * factory, but never silently drops approval or completion events.
 */
enum class NotificationKind(
    val method: String,
    val droppable: Boolean,
) {
    PROGRESS("notifications/progress", droppable = true),
    RESOURCE_UPDATED("notifications/resources/updated", droppable = false),
    TOOLS_CHANGED("notifications/tools/list_changed", droppable = false),
    RESOURCES_CHANGED("notifications/resources/list_changed", droppable = false),
    PROMPTS_CHANGED("notifications/prompts/list_changed", droppable = false),
    LOG("notifications/message", droppable = true),
    APPROVAL_DECIDED("notifications/factory/approval_decided", droppable = false),
    RENDER_FINISHED("notifications/factory/render_finished", droppable = false),
    PUBLICATION_STATUS("notifications/factory/publication_status", droppable = false),
}

data class FactoryNotification(
    val kind: NotificationKind,
    val params: JsonObject,
    val atMs: Long,
    /** Account the event belongs to; sessions only receive their account's. */
    val accountId: String,
    /** Resource URI for subscription filtering, when applicable. */
    val resourceUri: String? = null,
) {
    fun toJsonRpc(): JsonObject = JsonRpc.notification(kind.method, params)

    companion object {
        fun progress(
            accountId: String,
            progressToken: JsonValue,
            progress: Double,
            total: Double?,
            message: String?,
            atMs: Long,
        ): FactoryNotification {
            val params =
                linkedMapOf<String, JsonValue>(
                    "progressToken" to progressToken,
                    "progress" to jNum(progress),
                )
            total?.let { params["total"] = jNum(it) }
            message?.let { params["message"] = jStr(it) }
            return FactoryNotification(NotificationKind.PROGRESS, JsonObject(params), atMs, accountId)
        }

        fun resourceUpdated(
            accountId: String,
            uri: String,
            atMs: Long,
        ): FactoryNotification =
            FactoryNotification(
                NotificationKind.RESOURCE_UPDATED,
                jObj("uri" to jStr(uri)),
                atMs,
                accountId,
                resourceUri = uri,
            )

        fun approvalDecided(
            accountId: String,
            approvalId: String,
            status: ApprovalStatus,
            toolName: String,
            atMs: Long,
        ): FactoryNotification =
            FactoryNotification(
                NotificationKind.APPROVAL_DECIDED,
                jObj(
                    "approvalId" to jStr(approvalId),
                    "status" to jStr(status.label),
                    "toolName" to jStr(toolName),
                ),
                atMs,
                accountId,
            )

        fun renderFinished(
            accountId: String,
            renderId: String,
            videoId: String,
            status: String,
            atMs: Long,
        ): FactoryNotification =
            FactoryNotification(
                NotificationKind.RENDER_FINISHED,
                jObj(
                    "renderId" to jStr(renderId),
                    "videoId" to jStr(videoId),
                    "status" to jStr(status),
                ),
                atMs,
                accountId,
                resourceUri = "videostudio://videos/$videoId",
            )

        fun publicationStatus(
            accountId: String,
            publicationId: String,
            status: String,
            atMs: Long,
        ): FactoryNotification =
            FactoryNotification(
                NotificationKind.PUBLICATION_STATUS,
                jObj("publicationId" to jStr(publicationId), "status" to jStr(status)),
                atMs,
                accountId,
            )

        fun toolsChanged(
            accountId: String,
            atMs: Long,
        ): FactoryNotification = FactoryNotification(NotificationKind.TOOLS_CHANGED, JsonObject.EMPTY, atMs, accountId)
    }
}

/**
 * Per-session bounded queue. When full, droppable events (progress, logs)
 * are shed first; if the queue is full of non-droppable events, the oldest
 * is dropped and counted, so loss is always observable.
 */
class NotificationQueue(
    private val capacity: Int = 256,
) {
    init {
        require(capacity in 16..4096) { "capacity must be 16..4096" }
    }

    private val queue = ArrayDeque<FactoryNotification>()
    var droppedDroppable: Long = 0
        private set
    var droppedCritical: Long = 0
        private set

    val size: Int get() = queue.size

    fun offer(notification: FactoryNotification): Boolean {
        if (queue.size < capacity) {
            queue.addLast(notification)
            return true
        }
        if (notification.kind.droppable) {
            droppedDroppable++
            return false
        }
        // Make room by shedding the oldest droppable event if one exists.
        val droppableIndex = queue.indexOfFirst { it.kind.droppable }
        if (droppableIndex >= 0) {
            queue.removeAt(droppableIndex)
            droppedDroppable++
        } else {
            queue.removeFirst()
            droppedCritical++
        }
        queue.addLast(notification)
        return true
    }

    fun drain(max: Int = Int.MAX_VALUE): List<FactoryNotification> {
        val out = ArrayList<FactoryNotification>()
        while (queue.isNotEmpty() && out.size < max) {
            out.add(queue.removeFirst())
        }
        return out
    }

    fun peek(): FactoryNotification? = queue.firstOrNull()
}

/**
 * Routes notifications to sessions: same account only, resource events only
 * to subscribers of that URI (or its parent collection URI), everything else
 * to all sessions of the account.
 */
class NotificationHub {
    private val queues = HashMap<String, NotificationQueue>()

    fun queueFor(sessionId: String): NotificationQueue = queues.getOrPut(sessionId) { NotificationQueue() }

    fun publish(
        notification: FactoryNotification,
        sessions: List<McpSession>,
    ): Int {
        var delivered = 0
        for (session in sessions) {
            if (session.state == SessionState.CLOSED) continue
            if (session.grant.accountId != notification.accountId) continue
            val uri = notification.resourceUri
            if (uri != null && notification.kind == NotificationKind.RESOURCE_UPDATED) {
                val subscribed =
                    session.isSubscribed(uri) ||
                        session.subscriptions().any { sub -> uri.startsWith(sub) }
                if (!subscribed) continue
            }
            if (queueFor(session.id).offer(notification)) delivered++
        }
        return delivered
    }

    fun drain(
        sessionId: String,
        max: Int = Int.MAX_VALUE,
    ): List<JsonObject> = queueFor(sessionId).drain(max).map { it.toJsonRpc() }

    fun forget(sessionId: String) {
        queues.remove(sessionId)
    }

    fun stats(sessionId: String): JsonObject {
        val queue = queueFor(sessionId)
        return jObj(
            "queued" to jNum(queue.size),
            "droppedDroppable" to jNum(queue.droppedDroppable),
            "droppedCritical" to jNum(queue.droppedCritical),
        )
    }
}

/**
 * Progress reporting for long operations (renders, batches, recipes):
 * monotonic, bounded, and rate-limited so a chatty operation cannot flood
 * the client. Time is passed in; emission decisions are deterministic.
 */
class ProgressReporter(
    private val accountId: String,
    private val progressToken: JsonValue,
    private val total: Double,
    private val minIntervalMs: Long = 250,
    private val minDeltaFraction: Double = 0.01,
) {
    private var lastEmittedMs: Long = Long.MIN_VALUE
    private var lastProgress: Double = -1.0
    var emittedCount: Int = 0
        private set

    init {
        require(total > 0) { "total must be positive" }
    }

    /** Returns a notification to send, or null when this update is throttled. */
    fun update(
        progress: Double,
        message: String?,
        nowMs: Long,
    ): FactoryNotification? {
        val clamped = progress.coerceIn(0.0, total)
        if (clamped < lastProgress) return null // never go backwards
        val isFinal = clamped >= total
        val deltaFraction = (clamped - lastProgress) / total
        val intervalOk = nowMs - lastEmittedMs >= minIntervalMs
        if (!isFinal && lastProgress >= 0 && (!intervalOk || deltaFraction < minDeltaFraction)) {
            return null
        }
        lastProgress = clamped
        lastEmittedMs = nowMs
        emittedCount++
        return FactoryNotification.progress(
            accountId,
            progressToken,
            clamped,
            total,
            message,
            nowMs,
        )
    }

    fun fraction(): Double = if (lastProgress < 0) 0.0 else lastProgress / total

    fun isComplete(): Boolean = lastProgress >= total
}
