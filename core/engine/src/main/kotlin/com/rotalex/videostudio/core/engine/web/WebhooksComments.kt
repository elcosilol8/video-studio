package com.rotalex.videostudio.core.engine.web

/** Webhooks + timecoded review comments (#90/#91). */
data class WebhookEndpoint(
    val id: String,
    val accountId: String,
    val url: String,
    val events: Set<String>,
    val secret: String,
    val enabled: Boolean = true,
    val createdAtMs: Long,
    var failureCount: Int = 0,
    var disabledAtMs: Long? = null,
) {
    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "url" to url
            "events" to events.sorted().toJsonArray()
            "enabled" to enabled
            "createdAt" to createdAtMs
            "failureCount" to failureCount
            // secret is never serialized after creation
        }

    companion object {
        val KNOWN_EVENTS =
            setOf(
                "render.done",
                "render.failed",
                "video.created",
                "video.updated",
                "video.deleted",
                "project.created",
                "project.deleted",
                "asset.created",
                "member.joined",
                "member.removed",
                "account.updated",
            )

        fun validateUrl(url: String): String? =
            when {
                !url.startsWith("https://") &&
                    !url.startsWith("http://127.0.0.1") &&
                    !url.startsWith("http://localhost") -> "webhook URL must be https"
                url.contains('@') && url.substringBefore('/').contains('@') ->
                    "webhook URL must not embed credentials"
                url.length > 2048 -> "webhook URL too long"
                else -> null
            }
    }
}

data class WebhookDelivery(
    val id: String,
    val endpointId: String,
    val event: String,
    val payloadJson: String,
    val attempt: Int,
    val status: String,
    val responseCode: Int?,
    val atMs: Long,
    val nextRetryAtMs: Long?,
)

object Webhooks {
    /** Stripe-style signature: t=<unix>,v1=<hmac of "t.body">. */
    fun sign(
        secret: String,
        body: String,
        timestampSeconds: Long,
    ): String {
        val mac = Cursors.hmacHex(secret, "$timestampSeconds.$body")
        return "t=$timestampSeconds,v1=$mac"
    }

    fun verify(
        secret: String,
        body: String,
        header: String,
        nowSeconds: Long,
        toleranceSeconds: Long = 300,
    ): Boolean {
        val parts =
            header
                .split(',')
                .mapNotNull {
                    val eq = it.indexOf('=')
                    if (eq < 0) {
                        null
                    } else {
                        it.substring(0, eq).trim() to it.substring(eq + 1).trim()
                    }
                }.toMap()
        val t = parts["t"]?.toLongOrNull() ?: return false
        val v1 = parts["v1"] ?: return false
        if (kotlin.math.abs(nowSeconds - t) > toleranceSeconds) return false
        val expected = Cursors.hmacHex(secret, "$t.$body")
        return ETags.constantTimeEquals(expected, v1)
    }

    fun payload(
        event: String,
        accountId: String,
        data: JsonObject,
        atMs: Long,
        eventId: String,
    ): JsonObject =
        jsonObj {
            "id" to eventId
            "type" to event
            "accountId" to accountId
            "createdAt" to atMs
            "data" to data
        }

    /** Delivery retry schedule: 1m, 5m, 30m, 2h, 8h, then give up + auto-disable. */
    fun retryDelayMs(attempt: Int): Long? =
        when (attempt) {
            0 -> 60_000
            1 -> 300_000
            2 -> 1_800_000
            3 -> 7_200_000
            4 -> 28_800_000
            else -> null
        }

    fun recordOutcome(
        endpoint: WebhookEndpoint,
        success: Boolean,
        nowMs: Long,
    ): WebhookEndpoint =
        if (success) {
            endpoint.copy(failureCount = 0)
        } else {
            val failures = endpoint.failureCount + 1
            if (failures >= 10) {
                endpoint.copy(
                    failureCount = failures,
                    enabled = false,
                    disabledAtMs = nowMs,
                )
            } else {
                endpoint.copy(failureCount = failures)
            }
        }

    fun endpointsFor(
        endpoints: List<WebhookEndpoint>,
        event: String,
    ): List<WebhookEndpoint> = endpoints.filter { it.enabled && (event in it.events || "*" in it.events) }
}

data class ReviewComment(
    val id: String,
    val videoId: String,
    val authorId: String,
    val authorName: String,
    val body: String,
    val frame: Long? = null,
    val createdAtMs: Long,
    val resolvedAtMs: Long? = null,
    val resolvedBy: String? = null,
    val parentId: String? = null,
    val mentions: List<String> = emptyList(),
) {
    val isResolved get() = resolvedAtMs != null

    fun toJson() =
        jsonObj {
            "id" to id
            "videoId" to videoId
            "authorId" to authorId
            "authorName" to authorName
            "body" to body
            putIf("frame", frame?.let { JsonNumber.of(it) })
            "createdAt" to createdAtMs
            putIf("resolvedAt", resolvedAtMs?.let { JsonNumber.of(it) })
            putIf("parentId", parentId?.let { JsonString(it) })
            "mentions" to mentions.toJsonArray()
        }

    companion object {
        fun extractMentions(body: String): List<String> =
            Regex("@([A-Za-z0-9_.-]{2,40})")
                .findAll(body)
                .map { it.groupValues[1] }
                .distinct()
                .toList()

        fun validate(body: String): String? =
            when {
                body.isBlank() -> "comment is empty"
                body.length > 4000 -> "comment too long"
                else -> null
            }
    }
}

object ReviewThreads {
    data class Thread(
        val root: ReviewComment,
        val replies: List<ReviewComment>,
    ) {
        val isResolved get() = root.isResolved
        val lastActivityMs get() =
            maxOf(
                root.createdAtMs,
                replies.maxOfOrNull { it.createdAtMs } ?: 0,
            )
    }

    fun threads(
        comments: List<ReviewComment>,
        includeResolved: Boolean = true,
    ): List<Thread> {
        val roots = comments.filter { it.parentId == null }
        return roots
            .map { root ->
                Thread(
                    root,
                    comments
                        .filter { it.parentId == root.id }
                        .sortedBy { it.createdAtMs },
                )
            }.filter { includeResolved || !it.isResolved }
            .sortedWith(
                compareBy<Thread> { it.root.frame ?: Long.MAX_VALUE }
                    .thenBy { it.root.createdAtMs },
            )
    }

    fun openCount(comments: List<ReviewComment>): Int = comments.count { it.parentId == null && !it.isResolved }

    fun markersOnTimeline(comments: List<ReviewComment>): List<Pair<Long, Int>> =
        comments
            .filter { it.frame != null && it.parentId == null && !it.isResolved }
            .groupBy { it.frame!! }
            .map { it.key to it.value.size }
            .sortedBy { it.first }
}

enum class ApprovalState { PENDING, APPROVED, CHANGES_REQUESTED }

data class VideoApproval(
    val videoId: String,
    val version: Long,
    val state: ApprovalState,
    val decidedBy: String?,
    val decidedAtMs: Long?,
    val note: String = "",
) {
    fun canPublish(currentVersion: Long): Boolean = state == ApprovalState.APPROVED && version == currentVersion
}

data class Notification(
    val id: String,
    val userId: String,
    val kind: String,
    val title: String,
    val body: String,
    val link: String?,
    val createdAtMs: Long,
    var readAtMs: Long? = null,
    val accountId: String? = null,
) {
    fun toJson() =
        jsonObj {
            "id" to id
            "kind" to kind
            "title" to title
            "body" to body
            putIf("link", link?.let { JsonString(it) })
            "createdAt" to createdAtMs
            putIf("readAt", readAtMs?.let { JsonNumber.of(it) })
            putIf("accountId", accountId?.let { JsonString(it) })
        }
}

class NotificationCenter(
    val maxPerUser: Int = 200,
) {
    private val byUser = mutableMapOf<String, ArrayDeque<Notification>>()

    fun push(notification: Notification) {
        val list = byUser.getOrPut(notification.userId) { ArrayDeque() }
        // Collapse duplicates of the same kind+link within an hour.
        val duplicate =
            list.firstOrNull {
                it.kind == notification.kind &&
                    it.link == notification.link &&
                    it.readAtMs == null &&
                    notification.createdAtMs - it.createdAtMs < 3600_000
            }
        if (duplicate != null) return
        list.addFirst(notification)
        while (list.size > maxPerUser) list.removeLast()
    }

    fun list(
        userId: String,
        unreadOnly: Boolean = false,
        limit: Int = 50,
    ): List<Notification> =
        (byUser[userId] ?: emptyList())
            .filter { !unreadOnly || it.readAtMs == null }
            .take(limit)

    fun unreadCount(userId: String): Int = (byUser[userId] ?: emptyList()).count { it.readAtMs == null }

    fun markRead(
        userId: String,
        id: String,
        nowMs: Long,
    ): Boolean {
        val n = byUser[userId]?.firstOrNull { it.id == id } ?: return false
        n.readAtMs = nowMs
        return true
    }

    fun markAllRead(
        userId: String,
        nowMs: Long,
    ): Int {
        var count = 0
        byUser[userId]?.forEach {
            if (it.readAtMs == null) {
                it.readAtMs = nowMs
                count++
            }
        }
        return count
    }
}
