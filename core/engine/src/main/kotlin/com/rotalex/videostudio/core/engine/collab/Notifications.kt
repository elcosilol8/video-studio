package com.rotalex.videostudio.core.engine.collab

/**
 * Notification routing and digests. Rules decide immediate vs batched
 * delivery, quiet hours, muted kinds and per-kind channels. All time math
 * takes explicit timestamps plus a fixed UTC offset (no tz database here;
 * the host resolves DST and passes the current offset).
 */

enum class NotificationChannel { IN_APP, EMAIL, PUSH, WEBHOOK }

enum class NotificationKind(
    val defaultPriority: Priority,
) {
    MENTION(Priority.HIGH),
    REPLY(Priority.NORMAL),
    ASSIGNED(Priority.HIGH),
    APPROVAL_NEEDED(Priority.HIGH),
    APPROVED(Priority.NORMAL),
    CHANGES_REQUESTED(Priority.HIGH),
    DEADLINE_SOON(Priority.URGENT),
    ROUND_OPENED(Priority.NORMAL),
    THREAD_RESOLVED(Priority.LOW),
    CONFLICT(Priority.URGENT),
    GATE_PASSED(Priority.NORMAL),
    GATE_BLOCKED(Priority.HIGH),
}

data class Notification(
    val id: NotificationId,
    val recipientId: UserId,
    val actorId: UserId? = null,
    val kind: NotificationKind,
    val createdAtMicros: Long,
    val videoId: VideoId? = null,
    val threadId: ThreadId? = null,
    val roundId: RoundId? = null,
    val summary: String = "",
    val priority: Priority = kind.defaultPriority,
    val readAtMicros: Long? = null,
    val deliveredChannels: Set<NotificationChannel> = emptySet(),
) {
    val isRead: Boolean get() = readAtMicros != null

    fun markRead(atMicros: Long): Notification = if (isRead) this else copy(readAtMicros = atMicros)

    /** Dedupe key: same recipient+kind+target collapses in a digest. */
    val dedupeKey: String
        get() = "${recipientId.value}|$kind|${threadId?.value ?: roundId?.value ?: videoId?.value ?: "-"}"
}

data class DigestRule(
    val userId: UserId,
    /** Batch window; 0 means deliver everything immediately. */
    val windowMinutes: Int = 60,
    /** Flush early once this many are pending. */
    val minBatchToFlush: Int = 10,
    /** Quiet hours in local minutes-of-day; may wrap midnight. Null = none. */
    val quietStartMinute: Int? = null,
    val quietEndMinute: Int? = null,
    val utcOffsetMinutes: Int = 0,
    val mutedKinds: Set<NotificationKind> = emptySet(),
    val onlyMentionsAndAssignments: Boolean = false,
    val channelsByKind: Map<NotificationKind, Set<NotificationChannel>> = emptyMap(),
    val defaultChannels: Set<NotificationChannel> = setOf(NotificationChannel.IN_APP, NotificationChannel.EMAIL),
    /** Urgent notifications break quiet hours. */
    val urgentBreaksQuiet: Boolean = true,
) {
    init {
        require(windowMinutes in 0..1440) { "windowMinutes outside 0..1440" }
        require(minBatchToFlush >= 1) { "minBatchToFlush must be positive" }
        require(quietStartMinute == null || quietStartMinute in 0..1439) { "quiet start invalid" }
        require(quietEndMinute == null || quietEndMinute in 0..1439) { "quiet end invalid" }
        require((quietStartMinute == null) == (quietEndMinute == null)) {
            "quiet hours need both start and end"
        }
        require(utcOffsetMinutes in -720..840) { "utc offset outside -12h..+14h" }
    }

    fun channelsFor(kind: NotificationKind): Set<NotificationChannel> = channelsByKind[kind] ?: defaultChannels

    fun accepts(kind: NotificationKind): Boolean {
        if (kind in mutedKinds) return false
        if (onlyMentionsAndAssignments &&
            kind != NotificationKind.MENTION &&
            kind != NotificationKind.ASSIGNED &&
            kind != NotificationKind.APPROVAL_NEEDED
        ) {
            return false
        }
        return true
    }

    fun localMinuteOfDay(nowMicros: Long): Int {
        val localMicros = nowMicros + utcOffsetMinutes * TimeUnits.MICROS_PER_MINUTE
        val minuteOfDay = (localMicros / TimeUnits.MICROS_PER_MINUTE) % 1440
        return ((minuteOfDay + 1440) % 1440).toInt()
    }

    fun inQuietHours(nowMicros: Long): Boolean {
        val start = quietStartMinute ?: return false
        val end = quietEndMinute ?: return false
        if (start == end) return false
        val minute = localMinuteOfDay(nowMicros)
        return if (start < end) {
            minute in start until end
        } else {
            minute >= start || minute < end // wraps midnight
        }
    }

    /** Next instant quiet hours end, or [nowMicros] if not quiet. */
    fun quietEndsAt(nowMicros: Long): Long {
        if (!inQuietHours(nowMicros)) return nowMicros
        val end = quietEndMinute!!
        val minute = localMinuteOfDay(nowMicros)
        val minutesUntilEnd = ((end - minute) + 1440) % 1440
        val intoMinute = nowMicros % TimeUnits.MICROS_PER_MINUTE
        return nowMicros + minutesUntilEnd * TimeUnits.MICROS_PER_MINUTE - intoMinute
    }
}

enum class DeliveryDecision { IMMEDIATE, DIGEST, SUPPRESSED, DEFER_QUIET }

data class PlannedDelivery(
    val notification: Notification,
    val decision: DeliveryDecision,
    val channels: Set<NotificationChannel>,
    val deliverAtMicros: Long,
)

object NotificationRouter {
    fun plan(
        notification: Notification,
        rule: DigestRule,
        nowMicros: Long,
    ): PlannedDelivery {
        require(notification.recipientId == rule.userId) { "rule belongs to another user" }
        val channels = rule.channelsFor(notification.kind)
        if (!rule.accepts(notification.kind) || channels.isEmpty()) {
            return PlannedDelivery(notification, DeliveryDecision.SUPPRESSED, emptySet(), nowMicros)
        }
        // Never notify people about their own actions.
        if (notification.actorId == notification.recipientId) {
            return PlannedDelivery(notification, DeliveryDecision.SUPPRESSED, emptySet(), nowMicros)
        }
        val urgent = notification.priority == Priority.URGENT
        if (rule.inQuietHours(nowMicros) && !(urgent && rule.urgentBreaksQuiet)) {
            return PlannedDelivery(
                notification,
                DeliveryDecision.DEFER_QUIET,
                channels,
                rule.quietEndsAt(nowMicros),
            )
        }
        if (urgent || rule.windowMinutes == 0) {
            return PlannedDelivery(notification, DeliveryDecision.IMMEDIATE, channels, nowMicros)
        }
        val digestAt = notification.createdAtMicros + rule.windowMinutes * TimeUnits.MICROS_PER_MINUTE
        return PlannedDelivery(
            notification,
            DeliveryDecision.DIGEST,
            channels,
            maxOf(digestAt, nowMicros),
        )
    }

    fun planAll(
        notifications: List<Notification>,
        rule: DigestRule,
        nowMicros: Long,
    ): List<PlannedDelivery> = notifications.map { plan(it, rule, nowMicros) }
}

data class Digest(
    val recipientId: UserId,
    val builtAtMicros: Long,
    val notifications: List<Notification>,
    val channels: Set<NotificationChannel>,
    val subject: String,
    val bodyLines: List<String>,
)

object DigestEngine {
    /**
     * Builds a digest if one is due: window elapsed since the oldest pending
     * item, or the batch reached [DigestRule.minBatchToFlush]. Quiet hours
     * hold the digest unless it contains an urgent item that may break them.
     */
    fun buildIfDue(
        pending: List<Notification>,
        rule: DigestRule,
        nowMicros: Long,
    ): Digest? {
        val mine =
            pending
                .filter { it.recipientId == rule.userId && rule.accepts(it.kind) }
                .filter { it.actorId != it.recipientId }
        if (mine.isEmpty()) return null
        val deduped = dedupe(mine)
        val oldest = deduped.minOf { it.createdAtMicros }
        val windowElapsed = nowMicros - oldest >= rule.windowMinutes * TimeUnits.MICROS_PER_MINUTE
        val batchFull = deduped.size >= rule.minBatchToFlush
        val hasUrgent = deduped.any { it.priority == Priority.URGENT }
        if (!windowElapsed && !batchFull && !hasUrgent) return null
        if (rule.inQuietHours(nowMicros) && !(hasUrgent && rule.urgentBreaksQuiet)) return null
        return build(deduped, rule, nowMicros)
    }

    fun build(
        notifications: List<Notification>,
        rule: DigestRule,
        nowMicros: Long,
    ): Digest {
        val sorted =
            notifications.sortedWith(
                compareByDescending<Notification> { it.priority.rank }
                    .thenBy { it.createdAtMicros }
                    .thenBy { it.id.value },
            )
        val channels = sorted.flatMap { rule.channelsFor(it.kind) }.toSet()
        val byKind = sorted.groupingBy { it.kind }.eachCount()
        val subject =
            when {
                sorted.size == 1 -> subjectFor(sorted.first())
                byKind.size == 1 -> "${sorted.size} × ${label(sorted.first().kind)}"
                else ->
                    "${sorted.size} updates: " +
                        byKind.entries
                            .sortedByDescending { it.value }
                            .joinToString(", ") { "${it.value} ${label(it.key)}" }
            }
        val lines =
            sorted.map { n ->
                val actor = n.actorId?.value ?: "system"
                "[${n.priority}] ${label(n.kind)} from $actor: ${n.summary.ifBlank { subjectFor(n) }}"
            }
        return Digest(rule.userId, nowMicros, sorted, channels, subject, lines)
    }

    /** Keeps the newest notification per dedupe key. */
    fun dedupe(notifications: List<Notification>): List<Notification> =
        notifications
            .groupBy { it.dedupeKey }
            .map { (_, group) -> group.maxBy { it.createdAtMicros } }
            .sortedBy { it.createdAtMicros }

    fun label(kind: NotificationKind): String =
        when (kind) {
            NotificationKind.MENTION -> "mentions"
            NotificationKind.REPLY -> "replies"
            NotificationKind.ASSIGNED -> "assignments"
            NotificationKind.APPROVAL_NEEDED -> "approvals needed"
            NotificationKind.APPROVED -> "approvals"
            NotificationKind.CHANGES_REQUESTED -> "change requests"
            NotificationKind.DEADLINE_SOON -> "deadline warnings"
            NotificationKind.ROUND_OPENED -> "new review rounds"
            NotificationKind.THREAD_RESOLVED -> "resolved threads"
            NotificationKind.CONFLICT -> "edit conflicts"
            NotificationKind.GATE_PASSED -> "gates passed"
            NotificationKind.GATE_BLOCKED -> "gates blocked"
        }

    fun subjectFor(notification: Notification): String {
        val actor = notification.actorId?.value ?: "Someone"
        return when (notification.kind) {
            NotificationKind.MENTION -> "$actor mentioned you"
            NotificationKind.REPLY -> "$actor replied to your thread"
            NotificationKind.ASSIGNED -> "$actor assigned you a thread"
            NotificationKind.APPROVAL_NEEDED -> "Your approval is needed"
            NotificationKind.APPROVED -> "$actor approved"
            NotificationKind.CHANGES_REQUESTED -> "$actor requested changes"
            NotificationKind.DEADLINE_SOON -> "Review deadline approaching"
            NotificationKind.ROUND_OPENED -> "New review round opened"
            NotificationKind.THREAD_RESOLVED -> "$actor resolved a thread"
            NotificationKind.CONFLICT -> "Concurrent edit conflict"
            NotificationKind.GATE_PASSED -> "Approval gate passed"
            NotificationKind.GATE_BLOCKED -> "Approval gate blocked"
        }
    }

    /** Deadline warnings to emit for rounds closing within [withinMicros]. */
    fun deadlineWarnings(
        rounds: List<ReviewRound>,
        nowMicros: Long,
        withinMicros: Long,
        ids: IdGenerator,
    ): List<Notification> =
        RoundEngine.needingReminder(rounds, nowMicros, withinMicros).flatMap { round ->
            round.pendingRequired.map { participant ->
                Notification(
                    id = NotificationId(ids.next("notif")),
                    recipientId = participant.userId,
                    kind = NotificationKind.DEADLINE_SOON,
                    createdAtMicros = nowMicros,
                    videoId = round.videoId,
                    roundId = round.id,
                    summary =
                        "Round '${round.title}' closes in " +
                            TimeUnits.humanize((round.deadlineMicros ?: nowMicros) - nowMicros),
                )
            }
        }
}

/** Unread inbox with per-kind counts and bulk read. */
class NotificationInbox {
    private val items = LinkedHashMap<NotificationId, Notification>()

    fun add(notification: Notification): Boolean {
        if (items.containsKey(notification.id)) return false
        items[notification.id] = notification
        return true
    }

    fun unreadFor(userId: UserId): List<Notification> =
        items.values
            .filter { it.recipientId == userId && !it.isRead }
            .sortedWith(
                compareByDescending<Notification> { it.priority.rank }
                    .thenByDescending { it.createdAtMicros },
            )

    fun unreadCount(userId: UserId): Int = unreadFor(userId).size

    fun unreadByKind(userId: UserId): Map<NotificationKind, Int> = unreadFor(userId).groupingBy { it.kind }.eachCount()

    fun markRead(
        id: NotificationId,
        atMicros: Long,
    ): Boolean {
        val existing = items[id] ?: return false
        items[id] = existing.markRead(atMicros)
        return true
    }

    fun markAllRead(
        userId: UserId,
        atMicros: Long,
    ): Int {
        var count = 0
        for ((id, notification) in items.entries.toList()) {
            if (notification.recipientId == userId && !notification.isRead) {
                items[id] = notification.markRead(atMicros)
                count++
            }
        }
        return count
    }

    /** Drops read notifications older than [retentionMicros]. */
    fun prune(
        nowMicros: Long,
        retentionMicros: Long,
    ): Int {
        val keys =
            items.values
                .filter {
                    it.isRead && nowMicros - (it.readAtMicros ?: nowMicros) > retentionMicros
                }.map { it.id }
        keys.forEach { items.remove(it) }
        return keys.size
    }

    fun size(): Int = items.size
}
