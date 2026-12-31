package com.rotalex.videostudio.core.engine.collab

/**
 * Escalation and reminder scheduling. Given rounds/threads/change requests
 * and an explicit `now`, decides who gets nudged, who gets escalated to,
 * and when the next reminder is due. No timers live here; a host polls.
 */

enum class EscalationLevel { NONE, REMIND, ESCALATE_ASSIGNEE_MANAGER, ESCALATE_OWNER, AUTO_EXPIRE }

data class EscalationPolicy(
    /** Fraction of the deadline window after which reminders start. */
    val remindAtPermille: Int = 500,
    val escalateAtPermille: Int = 900,
    val ownerAtPermille: Int = 1200,
    val expireAtPermille: Int = 2000,
    val reminderCooldownMicros: Long = TimeUnits.hours(12),
) {
    init {
        require(remindAtPermille in 0..1000) { "remindAt outside 0..1000" }
        require(escalateAtPermille >= remindAtPermille) { "escalate before remind" }
        require(ownerAtPermille >= escalateAtPermille) { "owner before escalate" }
        require(expireAtPermille >= ownerAtPermille) { "expire before owner" }
        require(reminderCooldownMicros > 0) { "cooldown must be positive" }
    }

    fun levelFor(elapsedPermille: Int): EscalationLevel =
        when {
            elapsedPermille >= expireAtPermille -> EscalationLevel.AUTO_EXPIRE
            elapsedPermille >= ownerAtPermille -> EscalationLevel.ESCALATE_OWNER
            elapsedPermille >= escalateAtPermille -> EscalationLevel.ESCALATE_ASSIGNEE_MANAGER
            elapsedPermille >= remindAtPermille -> EscalationLevel.REMIND
            else -> EscalationLevel.NONE
        }
}

data class EscalationAction(
    val level: EscalationLevel,
    val entityKind: EntityKind,
    val entityId: String,
    val notifyUsers: List<UserId>,
    val reason: String,
    val elapsedPermille: Int,
)

object EscalationEngine {
    /** Elapsed fraction of [start, deadline] at [now], permille, uncapped. */
    fun elapsedPermille(
        startMicros: Long,
        deadlineMicros: Long,
        nowMicros: Long,
    ): Int {
        val window = deadlineMicros - startMicros
        if (window <= 0) return if (nowMicros >= deadlineMicros) 1000 else 0
        return ((nowMicros - startMicros) * 1000 / window).toInt()
    }

    fun forRound(
        round: ReviewRound,
        policy: EscalationPolicy,
        nowMicros: Long,
        ownerId: UserId? = null,
        lastReminderAtMicros: Long? = null,
    ): EscalationAction? {
        if (!round.status.isActive) return null
        val deadline = round.deadlineMicros ?: return null
        val start = round.openedAtMicros ?: round.createdAtMicros
        val elapsed = elapsedPermille(start, deadline, nowMicros)
        val level = policy.levelFor(elapsed)
        if (level == EscalationLevel.NONE) return null
        if (level == EscalationLevel.REMIND &&
            lastReminderAtMicros != null &&
            nowMicros - lastReminderAtMicros < policy.reminderCooldownMicros
        ) {
            return null
        }
        val pending = round.pendingRequired.map { it.userId }
        if (pending.isEmpty() && level != EscalationLevel.AUTO_EXPIRE) return null
        val notify =
            when (level) {
                EscalationLevel.REMIND -> pending
                EscalationLevel.ESCALATE_ASSIGNEE_MANAGER -> pending + round.createdBy
                EscalationLevel.ESCALATE_OWNER ->
                    (pending + round.createdBy + listOfNotNull(ownerId)).distinct()
                EscalationLevel.AUTO_EXPIRE -> listOf(round.createdBy) + listOfNotNull(ownerId)
                EscalationLevel.NONE -> emptyList()
            }
        return EscalationAction(
            level,
            EntityKind.ROUND,
            round.id.value,
            notify,
            "round '${round.title}' at ${elapsed / 10}% of deadline, ${pending.size} pending",
            elapsed,
        )
    }

    fun forChangeRequest(
        cr: ChangeRequest,
        policy: EscalationPolicy,
        nowMicros: Long,
        ownerId: UserId? = null,
    ): EscalationAction? {
        if (!cr.status.isOpen) return null
        val elapsed = elapsedPermille(cr.createdAtMicros, cr.effectiveDueMicros, nowMicros)
        // Blockers escalate one level earlier than their elapsed fraction.
        val adjusted = if (cr.severity == Severity.BLOCKER) elapsed + 200 else elapsed
        val level = policy.levelFor(adjusted)
        if (level == EscalationLevel.NONE) return null
        val notify =
            listOfNotNull(
                cr.assigneeId,
                cr.reporterId,
                if (level.ordinal >= EscalationLevel.ESCALATE_OWNER.ordinal) ownerId else null,
            ).distinct()
        return EscalationAction(
            level,
            EntityKind.CHANGE_REQUEST,
            cr.id.value,
            notify,
            "change request '${cr.title}' (${cr.severity}) at ${elapsed / 10}% of SLA",
            elapsed,
        )
    }

    fun forThread(
        thread: CommentThread,
        policy: EscalationPolicy,
        nowMicros: Long,
        staleAfterMicros: Long = TimeUnits.days(3),
    ): EscalationAction? {
        if (!thread.status.isActive) return null
        val due = thread.dueAtMicros
        if (due != null) {
            val elapsed = elapsedPermille(thread.createdAtMicros, due, nowMicros)
            val level = policy.levelFor(elapsed)
            if (level == EscalationLevel.NONE) return null
            return EscalationAction(
                level,
                EntityKind.THREAD,
                thread.id.value,
                listOfNotNull(thread.assigneeId, thread.createdBy).distinct(),
                "thread '${thread.title}' at ${elapsed / 10}% of due window",
                elapsed,
            )
        }
        val idle = nowMicros - thread.lastActivityMicros
        if (idle <= staleAfterMicros) return null
        val level =
            if (idle > staleAfterMicros * 3) {
                EscalationLevel.ESCALATE_ASSIGNEE_MANAGER
            } else {
                EscalationLevel.REMIND
            }
        return EscalationAction(
            level,
            EntityKind.THREAD,
            thread.id.value,
            listOfNotNull(thread.assigneeId ?: thread.createdBy),
            "thread '${thread.title}' idle for ${TimeUnits.humanize(idle)}",
            (idle * 1000 / staleAfterMicros).toInt(),
        )
    }

    /** All actions due across a video's review state, most severe first. */
    fun sweep(
        rounds: List<ReviewRound>,
        crs: List<ChangeRequest>,
        threads: List<CommentThread>,
        policy: EscalationPolicy,
        nowMicros: Long,
        ownerId: UserId? = null,
    ): List<EscalationAction> {
        val actions = mutableListOf<EscalationAction>()
        rounds.forEach { forRound(it, policy, nowMicros, ownerId)?.let(actions::add) }
        crs.forEach { forChangeRequest(it, policy, nowMicros, ownerId)?.let(actions::add) }
        threads.forEach { forThread(it, policy, nowMicros)?.let(actions::add) }
        return actions.sortedWith(
            compareByDescending<EscalationAction> { it.level.ordinal }
                .thenByDescending { it.elapsedPermille }
                .thenBy { it.entityId },
        )
    }

    /** Converts actions into notifications for the inbox/router. */
    fun toNotifications(
        actions: List<EscalationAction>,
        nowMicros: Long,
        ids: IdGenerator,
    ): List<Notification> =
        actions.flatMap { action ->
            action.notifyUsers.map { user ->
                Notification(
                    id = NotificationId(ids.next("notif")),
                    recipientId = user,
                    actorId = null,
                    kind =
                        if (action.level.ordinal >= EscalationLevel.ESCALATE_OWNER.ordinal) {
                            NotificationKind.DEADLINE_SOON
                        } else {
                            NotificationKind.APPROVAL_NEEDED
                        },
                    createdAtMicros = nowMicros,
                    summary = action.reason,
                    priority =
                        when (action.level) {
                            EscalationLevel.AUTO_EXPIRE, EscalationLevel.ESCALATE_OWNER -> Priority.URGENT
                            EscalationLevel.ESCALATE_ASSIGNEE_MANAGER -> Priority.HIGH
                            else -> Priority.NORMAL
                        },
                )
            }
        }

    /** Next instant at which any round crosses a new escalation level. */
    fun nextEscalationAt(
        rounds: List<ReviewRound>,
        policy: EscalationPolicy,
        nowMicros: Long,
    ): Long? {
        val thresholds =
            listOf(
                policy.remindAtPermille,
                policy.escalateAtPermille,
                policy.ownerAtPermille,
                policy.expireAtPermille,
            )
        var next: Long? = null
        for (round in rounds) {
            if (!round.status.isActive) continue
            val deadline = round.deadlineMicros ?: continue
            val start = round.openedAtMicros ?: round.createdAtMicros
            val window = deadline - start
            if (window <= 0) continue
            for (threshold in thresholds) {
                val at = start + window * threshold / 1000
                if (at > nowMicros && (next == null || at < next)) next = at
            }
        }
        return next
    }
}
