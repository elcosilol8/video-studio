package com.rotalex.videostudio.core.engine.collab

/**
 * Review rounds: a version of a video is sent to a set of reviewers, who
 * approve, request changes or comment, against a deadline and a gate.
 */

enum class RoundStatus {
    DRAFT,
    OPEN,
    IN_REVIEW,
    CHANGES_REQUESTED,
    APPROVED,
    CLOSED,
    CANCELLED,
    EXPIRED,
    ;

    val isActive: Boolean get() = this == OPEN || this == IN_REVIEW || this == CHANGES_REQUESTED
    val isTerminal: Boolean get() = this == CLOSED || this == CANCELLED || this == EXPIRED
}

enum class ParticipantDecision { PENDING, APPROVED, CHANGES_REQUESTED, COMMENTED, ABSTAINED }

data class RoundParticipant(
    val userId: UserId,
    val role: Role,
    val required: Boolean = true,
    val invitedAtMicros: Long = 0L,
    val respondedAtMicros: Long? = null,
    val decision: ParticipantDecision = ParticipantDecision.PENDING,
    val decisionNote: String? = null,
) {
    val hasResponded: Boolean get() = decision != ParticipantDecision.PENDING

    fun responseMicros(): Long? = respondedAtMicros?.let { it - invitedAtMicros }
}

data class ReviewRound(
    val id: RoundId,
    val videoId: VideoId,
    val versionLabel: String,
    /** Content hash of the exact version under review; approvals bind to it. */
    val versionHash: String,
    val title: String,
    val status: RoundStatus = RoundStatus.DRAFT,
    val createdBy: UserId,
    val createdAtMicros: Long,
    val openedAtMicros: Long? = null,
    val deadlineMicros: Long? = null,
    val closedAtMicros: Long? = null,
    val participants: List<RoundParticipant> = emptyList(),
    val threadIds: Set<ThreadId> = emptySet(),
    val gateId: GateId? = null,
    val roundNumber: Int = 1,
    val supersedesRoundId: RoundId? = null,
    val instructions: String = "",
) {
    init {
        require(versionLabel.isNotBlank()) { "versionLabel must not be blank" }
        require(versionHash.isNotBlank()) { "versionHash must not be blank" }
        require(title.isNotBlank()) { "title must not be blank" }
        require(roundNumber >= 1) { "roundNumber starts at 1" }
        require(participants.map { it.userId }.distinct().size == participants.size) {
            "duplicate round participants"
        }
        require(deadlineMicros == null || deadlineMicros > createdAtMicros) {
            "deadline must be after creation"
        }
    }

    val requiredParticipants: List<RoundParticipant> get() = participants.filter { it.required }
    val pendingRequired: List<RoundParticipant>
        get() = requiredParticipants.filter { it.decision == ParticipantDecision.PENDING }
    val approvals: Int get() = participants.count { it.decision == ParticipantDecision.APPROVED }
    val changeRequests: Int get() = participants.count { it.decision == ParticipantDecision.CHANGES_REQUESTED }

    fun participant(userId: UserId): RoundParticipant? = participants.firstOrNull { it.userId == userId }

    fun isParticipant(userId: UserId): Boolean = participant(userId) != null

    fun completionPermille(): Int {
        if (requiredParticipants.isEmpty()) return 1000
        val done = requiredParticipants.count { it.hasResponded }
        return done * 1000 / requiredParticipants.size
    }

    fun isOverdueAt(nowMicros: Long): Boolean = status.isActive && deadlineMicros != null && nowMicros > deadlineMicros

    fun timeRemainingMicros(nowMicros: Long): Long? = deadlineMicros?.let { it - nowMicros }

    /** Derived status from participant decisions, ignoring manual close. */
    fun derivedStatus(): RoundStatus =
        when {
            status.isTerminal || status == RoundStatus.DRAFT -> status
            changeRequests > 0 && pendingRequired.isEmpty() -> RoundStatus.CHANGES_REQUESTED
            requiredParticipants.isNotEmpty() &&
                pendingRequired.isEmpty() &&
                requiredParticipants.all {
                    it.decision == ParticipantDecision.APPROVED || it.decision == ParticipantDecision.ABSTAINED
                } -> RoundStatus.APPROVED
            participants.any { it.hasResponded } -> RoundStatus.IN_REVIEW
            else -> RoundStatus.OPEN
        }
}

object RoundEngine {
    private val allowed: Map<RoundStatus, Set<RoundStatus>> =
        mapOf(
            RoundStatus.DRAFT to setOf(RoundStatus.OPEN, RoundStatus.CANCELLED),
            RoundStatus.OPEN to
                setOf(
                    RoundStatus.IN_REVIEW,
                    RoundStatus.CHANGES_REQUESTED,
                    RoundStatus.APPROVED,
                    RoundStatus.CLOSED,
                    RoundStatus.CANCELLED,
                    RoundStatus.EXPIRED,
                ),
            RoundStatus.IN_REVIEW to
                setOf(
                    RoundStatus.CHANGES_REQUESTED,
                    RoundStatus.APPROVED,
                    RoundStatus.CLOSED,
                    RoundStatus.CANCELLED,
                    RoundStatus.EXPIRED,
                ),
            RoundStatus.CHANGES_REQUESTED to
                setOf(
                    RoundStatus.IN_REVIEW,
                    RoundStatus.CLOSED,
                    RoundStatus.CANCELLED,
                    RoundStatus.EXPIRED,
                ),
            RoundStatus.APPROVED to setOf(RoundStatus.CLOSED, RoundStatus.IN_REVIEW),
            RoundStatus.CLOSED to emptySet(),
            RoundStatus.CANCELLED to emptySet(),
            RoundStatus.EXPIRED to setOf(RoundStatus.OPEN),
        )

    fun canTransition(
        from: RoundStatus,
        to: RoundStatus,
    ): Boolean = to in (allowed[from] ?: emptySet())

    fun transition(
        round: ReviewRound,
        to: RoundStatus,
        nowMicros: Long,
    ): Outcome<ReviewRound> {
        if (!canTransition(round.status, to)) {
            return err(CollabError.InvalidTransition("round", round.status.name, to.name))
        }
        if (to == RoundStatus.OPEN && round.participants.none { it.required }) {
            return err(CollabError.Validation("participants", "round needs at least one required participant"))
        }
        return ok(
            round.copy(
                status = to,
                openedAtMicros = if (to == RoundStatus.OPEN && round.openedAtMicros == null) nowMicros else round.openedAtMicros,
                closedAtMicros = if (to.isTerminal) nowMicros else round.closedAtMicros,
            ),
        )
    }

    fun open(
        round: ReviewRound,
        nowMicros: Long,
    ): Outcome<ReviewRound> = transition(round, RoundStatus.OPEN, nowMicros)

    fun recordDecision(
        round: ReviewRound,
        userId: UserId,
        decision: ParticipantDecision,
        nowMicros: Long,
        note: String? = null,
    ): Outcome<ReviewRound> {
        if (!round.status.isActive) {
            return err(CollabError.InvalidTransition("round", round.status.name, "decision"))
        }
        if (decision == ParticipantDecision.PENDING) {
            return err(CollabError.Validation("decision", "cannot record PENDING"))
        }
        val participant =
            round.participant(userId)
                ?: return err(CollabError.NotFound("round participant", userId.value))
        if (round.deadlineMicros != null &&
            nowMicros > round.deadlineMicros &&
            decision == ParticipantDecision.APPROVED
        ) {
            return err(CollabError.Expired("round", round.id.value, round.deadlineMicros))
        }
        val updated =
            round.copy(
                participants =
                    round.participants.map {
                        if (it.userId == userId) {
                            it.copy(
                                decision = decision,
                                respondedAtMicros = nowMicros,
                                decisionNote = note,
                            )
                        } else {
                            it
                        }
                    },
            )
        // Keep the stored status in sync with what decisions imply.
        val derived = updated.derivedStatus()
        return ok(
            if (derived != updated.status && canTransition(updated.status, derived)) {
                updated.copy(status = derived)
            } else {
                updated
            },
        )
    }

    fun addParticipant(
        round: ReviewRound,
        participant: RoundParticipant,
    ): Outcome<ReviewRound> {
        if (round.status.isTerminal) {
            return err(CollabError.InvalidTransition("round", round.status.name, "add participant"))
        }
        if (round.isParticipant(participant.userId)) {
            return err(CollabError.Duplicate("round participant", participant.userId.value))
        }
        return ok(round.copy(participants = round.participants + participant))
    }

    fun removeParticipant(
        round: ReviewRound,
        userId: UserId,
    ): Outcome<ReviewRound> {
        val participant =
            round.participant(userId)
                ?: return err(CollabError.NotFound("round participant", userId.value))
        if (participant.hasResponded) {
            return err(CollabError.Validation("participant", "cannot remove after responding"))
        }
        return ok(round.copy(participants = round.participants.filterNot { it.userId == userId }))
    }

    fun attachThread(
        round: ReviewRound,
        threadId: ThreadId,
    ): ReviewRound = round.copy(threadIds = round.threadIds + threadId)

    /**
     * Opens the next round for a new version, carrying participants over and
     * resetting decisions. Unresolved threads are carried by the caller.
     */
    fun nextRound(
        previous: ReviewRound,
        newId: RoundId,
        versionLabel: String,
        versionHash: String,
        nowMicros: Long,
        deadlineMicros: Long? = null,
    ): Outcome<ReviewRound> {
        if (versionHash == previous.versionHash) {
            return err(CollabError.Validation("versionHash", "new round needs a new version"))
        }
        return ok(
            previous.copy(
                id = newId,
                versionLabel = versionLabel,
                versionHash = versionHash,
                status = RoundStatus.DRAFT,
                createdAtMicros = nowMicros,
                openedAtMicros = null,
                closedAtMicros = null,
                deadlineMicros = deadlineMicros,
                participants =
                    previous.participants.map {
                        it.copy(
                            decision = ParticipantDecision.PENDING,
                            respondedAtMicros = null,
                            decisionNote = null,
                            invitedAtMicros = nowMicros,
                        )
                    },
                threadIds = emptySet(),
                roundNumber = previous.roundNumber + 1,
                supersedesRoundId = previous.id,
            ),
        )
    }

    /** Rounds needing a reminder: active, deadline within [withinMicros], pending required. */
    fun needingReminder(
        rounds: List<ReviewRound>,
        nowMicros: Long,
        withinMicros: Long,
    ): List<ReviewRound> =
        rounds
            .filter { round ->
                round.status.isActive &&
                    round.pendingRequired.isNotEmpty() &&
                    round.deadlineMicros != null &&
                    round.deadlineMicros - nowMicros in 0..withinMicros
            }.sortedBy { it.deadlineMicros }

    fun expired(
        rounds: List<ReviewRound>,
        nowMicros: Long,
    ): List<ReviewRound> = rounds.filter { it.isOverdueAt(nowMicros) }.sortedBy { it.deadlineMicros }

    /** Median response time of participants who responded, or null. */
    fun medianResponseMicros(round: ReviewRound): Long? {
        val times = round.participants.mapNotNull { it.responseMicros() }.sorted()
        if (times.isEmpty()) return null
        return if (times.size % 2 == 1) {
            times[times.size / 2]
        } else {
            (times[times.size / 2 - 1] + times[times.size / 2]) / 2
        }
    }

    fun validate(round: ReviewRound): List<String> {
        val problems = mutableListOf<String>()
        if (round.participants.isEmpty()) problems.add("no participants")
        if (round.participants.none { it.required }) problems.add("no required participant")
        if (round.participants.any { it.role == Role.GUEST && it.required }) {
            problems.add("guest cannot be a required reviewer")
        }
        if (round.deadlineMicros != null &&
            round.openedAtMicros != null &&
            round.deadlineMicros <= round.openedAtMicros
        ) {
            problems.add("deadline before opening")
        }
        if (round.instructions.length > 5_000) problems.add("instructions too long")
        return problems
    }
}
