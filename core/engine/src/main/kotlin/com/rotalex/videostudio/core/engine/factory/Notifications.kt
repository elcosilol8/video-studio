package com.rotalex.videostudio.core.engine.factory

enum class NotificationKind(
    val category: String,
    val defaultEnabled: Boolean,
) {
    INVITATION_RECEIVED("membership", true),
    MEMBER_JOINED("membership", true),
    ROLE_CHANGED("membership", true),
    OWNERSHIP_TRANSFER("membership", true),
    QUOTA_WARNING("quota", true),
    QUOTA_EXCEEDED("quota", true),
    RENDER_COMPLETED("render", true),
    RENDER_FAILED("render", true),
    REVIEW_REQUESTED("review", true),
    REVIEW_APPROVED("review", true),
    REVIEW_CHANGES_REQUESTED("review", true),
    COMMENT_MENTION("social", true),
    VIDEO_PUBLISHED("publish", false),
    PUBLISH_SCHEDULED("publish", false),
    INVOICE_ISSUED("billing", true),
    PAYMENT_FAILED("billing", true),
    PLAN_CHANGED("billing", true),
    API_KEY_EXPIRING("security", true),
    API_KEY_CREATED("security", true),
    ACCOUNT_SUSPENDED("security", true),
    EXPORT_READY("data", true),
    IMPORT_COMPLETED("data", true),
    WEEKLY_DIGEST("digest", false),
    TEMPLATE_SHARED("catalog", false),
    VERSION_TAGGED("catalog", false),
}

enum class NotificationChannel { IN_APP, EMAIL, PUSH, WEBHOOK }

data class NotificationPreferences(
    val userId: String,
    val disabledKinds: Set<NotificationKind> = emptySet(),
    val enabledKinds: Set<NotificationKind> = emptySet(),
    val channels: Set<NotificationChannel> =
        setOf(
            NotificationChannel.IN_APP,
            NotificationChannel.EMAIL,
        ),
    val quietHoursStart: Int? = null,
    val quietHoursEnd: Int? = null,
    val digestHourLocal: Int = 9,
    val timezoneOffsetMinutes: Int = -180,
) {
    init {
        require(channels.isNotEmpty()) { "at least one channel" }
        require(digestHourLocal in 0..23) { "digest hour out of range" }
        if (quietHoursStart != null || quietHoursEnd != null) {
            require(quietHoursStart != null && quietHoursEnd != null) {
                "quiet hours need both bounds"
            }
            require(quietHoursStart in 0..23 && quietHoursEnd in 0..23) {
                "quiet hours out of range"
            }
        }
    }

    fun isEnabled(kind: NotificationKind): Boolean = kind !in disabledKinds && (kind.defaultEnabled || kind in enabledKinds)

    fun withKind(
        kind: NotificationKind,
        enabled: Boolean,
    ): NotificationPreferences =
        if (enabled) {
            copy(disabledKinds = disabledKinds - kind, enabledKinds = enabledKinds + kind)
        } else {
            copy(disabledKinds = disabledKinds + kind, enabledKinds = enabledKinds - kind)
        }

    fun inQuietHours(nowEpochSec: Long): Boolean {
        val start = quietHoursStart ?: return false
        val end = quietHoursEnd ?: return false
        val localHour =
            FactoryTime
                .FixedOffset("user", timezoneOffsetMinutes)
                .localDateTime(nowEpochSec)
                .hour
        return if (start <= end) {
            localHour in start until end
        } else {
            localHour >= start || localHour < end
        }
    }

    /** Channels to actually use now; urgent kinds bypass quiet hours. */
    fun channelsFor(
        kind: NotificationKind,
        nowEpochSec: Long,
    ): Set<NotificationChannel> {
        if (!isEnabled(kind)) return emptySet()
        val urgent = kind in URGENT_KINDS
        return if (inQuietHours(nowEpochSec) && !urgent) {
            channels intersect setOf(NotificationChannel.IN_APP)
        } else {
            channels
        }
    }

    fun nextDigestAt(nowEpochSec: Long): Long =
        FactoryTime.nextLocalTime(
            nowEpochSec,
            FactoryTime.FixedOffset("user", timezoneOffsetMinutes),
            digestHourLocal,
            0,
        )

    companion object {
        val URGENT_KINDS: Set<NotificationKind> =
            setOf(
                NotificationKind.PAYMENT_FAILED,
                NotificationKind.ACCOUNT_SUSPENDED,
                NotificationKind.OWNERSHIP_TRANSFER,
                NotificationKind.QUOTA_EXCEEDED,
            )
    }
}

data class FactoryNotification(
    val id: String,
    val accountId: String,
    val userId: String,
    val kind: NotificationKind,
    val title: String,
    val body: String,
    val resourceId: String? = null,
    val createdAtEpochSec: Long,
    val readAtEpochSec: Long? = null,
) {
    val isRead: Boolean get() = readAtEpochSec != null

    fun markRead(nowEpochSec: Long): FactoryNotification = if (isRead) this else copy(readAtEpochSec = nowEpochSec)
}

class NotificationInbox {
    private val items = mutableListOf<FactoryNotification>()

    fun add(notification: FactoryNotification) {
        items += notification
    }

    fun forUser(
        userId: String,
        unreadOnly: Boolean = false,
    ): List<FactoryNotification> =
        items
            .filter { it.userId == userId && (!unreadOnly || !it.isRead) }
            .sortedByDescending { it.createdAtEpochSec }

    fun unreadCount(userId: String): Int = items.count { it.userId == userId && !it.isRead }

    fun markAllRead(
        userId: String,
        nowEpochSec: Long,
    ): Int {
        var changed = 0
        for (index in items.indices) {
            val item = items[index]
            if (item.userId == userId && !item.isRead) {
                items[index] = item.markRead(nowEpochSec)
                changed += 1
            }
        }
        return changed
    }

    fun pruneReadBefore(cutoffEpochSec: Long): Int {
        val before = items.size
        items.removeAll { it.isRead && it.createdAtEpochSec < cutoffEpochSec }
        return before - items.size
    }

    /** Digest grouping: counts by kind for the weekly summary email. */
    fun digestSummary(
        userId: String,
        sinceEpochSec: Long,
    ): Map<NotificationKind, Int> =
        items
            .filter { it.userId == userId && it.createdAtEpochSec >= sinceEpochSec }
            .groupingBy { it.kind }
            .eachCount()
}
