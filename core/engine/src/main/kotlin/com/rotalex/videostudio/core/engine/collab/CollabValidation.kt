package com.rotalex.videostudio.core.engine.collab

/**
 * Cross-entity validation: invariants a single data class cannot see, e.g.
 * a round whose gate approvers are not participants, or threads anchored
 * beyond the timeline. Returns structured issues, never throws.
 */

enum class IssueSeverity { ERROR, WARNING }

data class ValidationIssue(
    val severity: IssueSeverity,
    val code: String,
    val entityId: String,
    val message: String,
)

data class ValidationReport(
    val issues: List<ValidationIssue>,
) {
    val errors: List<ValidationIssue> get() = issues.filter { it.severity == IssueSeverity.ERROR }
    val warnings: List<ValidationIssue> get() = issues.filter { it.severity == IssueSeverity.WARNING }
    val isValid: Boolean get() = errors.isEmpty()

    fun describe(): String =
        if (issues.isEmpty()) {
            "valid"
        } else {
            issues.joinToString("\n") { "[${it.severity}] ${it.code} ${it.entityId}: ${it.message}" }
        }
}

object CollabValidation {
    fun validateVideoReview(
        videoId: VideoId,
        participants: List<Participant>,
        threads: List<CommentThread>,
        rounds: List<ReviewRound>,
        gates: List<ApprovalGate>,
        changeRequests: List<ChangeRequest>,
        timelineFrames: Long? = null,
        nowMicros: Long = 0L,
    ): ValidationReport {
        val issues = mutableListOf<ValidationIssue>()

        fun error(
            code: String,
            entity: String,
            message: String,
        ) {
            issues.add(ValidationIssue(IssueSeverity.ERROR, code, entity, message))
        }

        fun warn(
            code: String,
            entity: String,
            message: String,
        ) {
            issues.add(ValidationIssue(IssueSeverity.WARNING, code, entity, message))
        }

        val participantIds = participants.map { it.userId }.toSet()
        if (participants.none { it.role == Role.OWNER }) {
            warn("no-owner", videoId.value, "video has no owner participant")
        }
        if (participantIds.size != participants.size) {
            error("duplicate-participant", videoId.value, "duplicate participant ids")
        }

        val threadIds = threads.map { it.id }.toSet()
        if (threadIds.size != threads.size) {
            error("duplicate-thread", videoId.value, "duplicate thread ids")
        }
        for (thread in threads) {
            if (thread.videoId != videoId) {
                error("thread-video-mismatch", thread.id.value, "thread belongs to ${thread.videoId}")
            }
            if (thread.createdBy !in participantIds) {
                warn("thread-author-unknown", thread.id.value, "author ${thread.createdBy} is not a participant")
            }
            if (thread.assigneeId != null && thread.assigneeId !in participantIds) {
                warn("assignee-unknown", thread.id.value, "assignee ${thread.assigneeId} is not a participant")
            }
            if (timelineFrames != null &&
                thread.anchor.range != null &&
                thread.anchor.range!!.endInclusive >= timelineFrames &&
                !thread.orphaned
            ) {
                error(
                    "anchor-beyond-timeline",
                    thread.id.value,
                    "anchor ends at ${thread.anchor.range!!.endInclusive}, timeline has $timelineFrames frames",
                )
            }
            if (thread.status.isActive && thread.visibleComments.isEmpty()) {
                warn("empty-thread", thread.id.value, "active thread without visible comments")
            }
            if (thread.isOverdueAt(nowMicros)) {
                warn("thread-overdue", thread.id.value, "thread past its due date")
            }
            val commentIds = thread.comments.map { it.id }
            if (commentIds.distinct().size != commentIds.size) {
                error("duplicate-comment", thread.id.value, "duplicate comment ids in thread")
            }
        }

        val gateById = gates.associateBy { it.id }
        for (round in rounds) {
            RoundEngine.validate(round).forEach { problem ->
                error("round-invalid", round.id.value, problem)
            }
            for (participant in round.participants) {
                if (participant.userId !in participantIds) {
                    warn(
                        "round-participant-unknown",
                        round.id.value,
                        "${participant.userId} is not a video participant",
                    )
                }
            }
            for (threadId in round.threadIds) {
                if (threadId !in threadIds) {
                    error("round-thread-missing", round.id.value, "thread $threadId not found")
                }
            }
            val gate = round.gateId?.let { gateById[it] }
            if (round.gateId != null && gate == null) {
                error("round-gate-missing", round.id.value, "gate ${round.gateId} not found")
            }
            if (gate != null) {
                GatePolicies.validate(gate).forEach { problem ->
                    error("gate-invalid", gate.id.value, problem)
                }
                val roundUsers = round.participants.map { it.userId }.toSet()
                for (approver in gate.approvers) {
                    if (approver.userId !in roundUsers) {
                        warn(
                            "approver-not-in-round",
                            gate.id.value,
                            "approver ${approver.userId} cannot decide in round ${round.id}",
                        )
                    }
                }
                if (gate.staleApprovals(round.versionHash).isNotEmpty() && round.status.isActive) {
                    warn(
                        "stale-approvals",
                        gate.id.value,
                        "${gate.staleApprovals(round.versionHash).size} approval(s) for an older version",
                    )
                }
            }
            if (round.isOverdueAt(nowMicros)) {
                warn("round-overdue", round.id.value, "round past deadline with pending reviewers")
            }
        }

        val activeRounds = rounds.filter { it.status.isActive }
        if (activeRounds.size > 1) {
            warn(
                "multiple-active-rounds",
                videoId.value,
                "${activeRounds.size} active rounds; approvals may bind to different versions",
            )
        }

        for (cr in changeRequests) {
            if (cr.threadId != null && cr.threadId !in threadIds) {
                error("cr-thread-missing", cr.id.value, "thread ${cr.threadId} not found")
            }
            if (cr.status.isOpen && cr.assigneeId == null && cr.severity == Severity.BLOCKER) {
                error("blocker-unassigned", cr.id.value, "open blocker without assignee")
            }
            if (cr.isOverdueAt(nowMicros)) {
                warn("cr-overdue", cr.id.value, "change request past SLA")
            }
            if (cr.status == ChangeRequestStatus.DONE && cr.resolvedInVersion.isNullOrBlank()) {
                error("cr-done-no-version", cr.id.value, "DONE without resolvedInVersion")
            }
        }

        return ValidationReport(
            issues.sortedWith(
                compareBy({ it.severity.ordinal }, { it.code }, { it.entityId }),
            ),
        )
    }

    /** Checks a digest rule against a user's role (guests get in-app only). */
    fun validateDigestRule(
        rule: DigestRule,
        role: Role,
    ): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()
        if (role == Role.GUEST && rule.defaultChannels.any { it != NotificationChannel.IN_APP }) {
            issues.add(
                ValidationIssue(
                    IssueSeverity.WARNING,
                    "guest-channels",
                    rule.userId.value,
                    "guest notifications should stay in-app",
                ),
            )
        }
        if (rule.windowMinutes > 0 && rule.minBatchToFlush == 1) {
            issues.add(
                ValidationIssue(
                    IssueSeverity.WARNING,
                    "digest-flushes-always",
                    rule.userId.value,
                    "minBatchToFlush=1 makes the digest window meaningless",
                ),
            )
        }
        return issues
    }
}
