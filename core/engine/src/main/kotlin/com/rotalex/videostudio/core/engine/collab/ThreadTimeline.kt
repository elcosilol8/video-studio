package com.rotalex.videostudio.core.engine.collab

/**
 * Unified per-thread timeline: comments, status changes and audit entries
 * merged into one chronological story for the thread detail view.
 */

sealed interface TimelineEntry {
    val atMicros: Long
    val actorId: UserId?

    fun describe(): String

    data class Posted(
        val comment: Comment,
    ) : TimelineEntry {
        override val atMicros: Long get() = comment.createdAtMicros
        override val actorId: UserId get() = comment.authorId

        override fun describe(): String = "${comment.authorId} commented: ${CommentText.excerpt(comment.body, 80)}"
    }

    data class Edited(
        val comment: Comment,
    ) : TimelineEntry {
        override val atMicros: Long get() = comment.editedAtMicros ?: comment.createdAtMicros
        override val actorId: UserId get() = comment.authorId

        override fun describe(): String = "${comment.authorId} edited a comment (v${comment.version})"
    }

    data class Audit(
        val entry: AuditEntry,
    ) : TimelineEntry {
        override val atMicros: Long get() = entry.atMicros
        override val actorId: UserId get() = entry.actorId

        override fun describe(): String = "${entry.actorId} ${entry.action.name.lowercase().replace('_', ' ')}"
    }

    data class ReactionSummary(
        val commentId: CommentId,
        val emoji: String,
        val users: List<UserId>,
        override val atMicros: Long,
    ) : TimelineEntry {
        override val actorId: UserId? = null

        override fun describe(): String = "$emoji from ${users.joinToString(", ") { it.value }}"
    }
}

object ThreadTimeline {
    fun build(
        thread: CommentThread,
        audit: AuditLog? = null,
    ): List<TimelineEntry> {
        val entries = mutableListOf<TimelineEntry>()
        for (comment in thread.comments) {
            entries.add(TimelineEntry.Posted(comment))
            if (comment.isEdited) entries.add(TimelineEntry.Edited(comment))
            val reactionsByEmoji = comment.reactions.groupBy { it.emoji }
            for ((emoji, reactions) in reactionsByEmoji) {
                entries.add(
                    TimelineEntry.ReactionSummary(
                        comment.id,
                        emoji,
                        reactions.map { it.userId }.sortedBy { it.value },
                        reactions.maxOf { it.atMicros },
                    ),
                )
            }
        }
        audit?.historyOf(thread.id.value)?.forEach { entry ->
            // Comment posts already appear as Posted entries.
            if (entry.action != AuditAction.COMMENT_POSTED) {
                entries.add(TimelineEntry.Audit(entry))
            }
        }
        return entries.sortedWith(compareBy({ it.atMicros }, { it.describe() }))
    }

    /** Days with activity, for a mini activity sparkline. */
    fun activityByDay(entries: List<TimelineEntry>): Map<Long, Int> =
        entries
            .groupingBy { Math.floorDiv(it.atMicros, TimeUnits.MICROS_PER_DAY) }
            .eachCount()
            .toSortedMap()

    /** Longest silence between consecutive entries, micros. */
    fun longestSilenceMicros(entries: List<TimelineEntry>): Long {
        if (entries.size < 2) return 0
        val sorted = entries.sortedBy { it.atMicros }
        return sorted.zipWithNext().maxOf { (a, b) -> b.atMicros - a.atMicros }
    }
}

/** Notification preference presets a user can pick in one tap. */
object NotificationPresets {
    fun all(userId: UserId): DigestRule =
        DigestRule(
            userId,
            windowMinutes = 0,
            defaultChannels = setOf(NotificationChannel.IN_APP, NotificationChannel.PUSH),
        )

    fun balanced(
        userId: UserId,
        utcOffsetMinutes: Int = 0,
    ): DigestRule =
        DigestRule(
            userId,
            windowMinutes = 60,
            minBatchToFlush = 8,
            quietStartMinute = 22 * 60,
            quietEndMinute = 8 * 60,
            utcOffsetMinutes = utcOffsetMinutes,
            channelsByKind =
                mapOf(
                    NotificationKind.MENTION to setOf(NotificationChannel.IN_APP, NotificationChannel.PUSH),
                    NotificationKind.DEADLINE_SOON to
                        setOf(
                            NotificationChannel.IN_APP,
                            NotificationChannel.PUSH,
                            NotificationChannel.EMAIL,
                        ),
                ),
        )

    fun quiet(
        userId: UserId,
        utcOffsetMinutes: Int = 0,
    ): DigestRule =
        DigestRule(
            userId,
            windowMinutes = 24 * 60,
            minBatchToFlush = 50,
            quietStartMinute = 20 * 60,
            quietEndMinute = 9 * 60,
            utcOffsetMinutes = utcOffsetMinutes,
            onlyMentionsAndAssignments = true,
            defaultChannels = setOf(NotificationChannel.IN_APP),
        )

    fun dailyDigest(
        userId: UserId,
        utcOffsetMinutes: Int = 0,
    ): DigestRule =
        DigestRule(
            userId,
            windowMinutes = 24 * 60,
            minBatchToFlush = 100,
            utcOffsetMinutes = utcOffsetMinutes,
            defaultChannels = setOf(NotificationChannel.EMAIL),
        )

    fun presetNames(): List<String> = listOf("all", "balanced", "quiet", "daily-digest")

    fun byName(
        name: String,
        userId: UserId,
        utcOffsetMinutes: Int = 0,
    ): DigestRule? =
        when (name.lowercase()) {
            "all" -> all(userId)
            "balanced" -> balanced(userId, utcOffsetMinutes)
            "quiet" -> quiet(userId, utcOffsetMinutes)
            "daily-digest" -> dailyDigest(userId, utcOffsetMinutes)
            else -> null
        }

    /** Preview: how a sample notification set would be delivered. */
    data class Preview(
        val immediate: Int,
        val digested: Int,
        val suppressed: Int,
        val deferred: Int,
    )

    fun preview(
        rule: DigestRule,
        samples: List<Notification>,
        nowMicros: Long,
    ): Preview {
        val plans = NotificationRouter.planAll(samples, rule, nowMicros)
        return Preview(
            immediate = plans.count { it.decision == DeliveryDecision.IMMEDIATE },
            digested = plans.count { it.decision == DeliveryDecision.DIGEST },
            suppressed = plans.count { it.decision == DeliveryDecision.SUPPRESSED },
            deferred = plans.count { it.decision == DeliveryDecision.DEFER_QUIET },
        )
    }
}
