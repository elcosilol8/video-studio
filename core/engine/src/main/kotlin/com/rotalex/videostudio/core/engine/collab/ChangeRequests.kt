package com.rotalex.videostudio.core.engine.collab

/**
 * Change requests: actionable work items derived from review. Unlike a
 * comment thread (discussion), a change request has severity, an SLA, an
 * assignee, a checklist and a verification step.
 */

enum class ChangeRequestStatus {
    OPEN,
    ACCEPTED,
    IN_PROGRESS,
    DONE,
    VERIFIED,
    REJECTED,
    WONTFIX,
    ;

    val isOpen: Boolean get() = this == OPEN || this == ACCEPTED || this == IN_PROGRESS
    val isTerminal: Boolean get() = this == VERIFIED || this == REJECTED || this == WONTFIX
}

enum class Severity(
    val rank: Int,
    val slaMicros: Long,
) {
    NIT(0, TimeUnits.days(14)),
    MINOR(1, TimeUnits.days(7)),
    MAJOR(2, TimeUnits.days(2)),
    BLOCKER(3, TimeUnits.hours(8)),
    ;

    companion object {
        fun parse(raw: String): Severity? = entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }

        fun fromKind(kind: CommentKind): Severity =
            when (kind) {
                CommentKind.BLOCKER -> BLOCKER
                CommentKind.ISSUE -> MAJOR
                CommentKind.SUGGESTION, CommentKind.QUESTION -> MINOR
                CommentKind.NOTE, CommentKind.PRAISE -> NIT
            }
    }
}

data class CrChecklistItem(
    val id: String,
    val text: String,
    val done: Boolean = false,
    val doneBy: UserId? = null,
) {
    init {
        require(id.isNotBlank()) { "checklist id must not be blank" }
        require(text.isNotBlank()) { "checklist text must not be blank" }
    }
}

data class ChangeRequest(
    val id: ChangeRequestId,
    val videoId: VideoId,
    val threadId: ThreadId? = null,
    val roundId: RoundId? = null,
    val title: String,
    val description: String = "",
    val severity: Severity = Severity.MINOR,
    val status: ChangeRequestStatus = ChangeRequestStatus.OPEN,
    val reporterId: UserId,
    val assigneeId: UserId? = null,
    val createdAtMicros: Long,
    val dueAtMicros: Long? = null,
    val anchor: Anchor = Anchor.GlobalAnchor,
    val checklist: List<CrChecklistItem> = emptyList(),
    val estimateMinutes: Int? = null,
    val actualMinutes: Int? = null,
    val resolvedInVersion: String? = null,
    val verifiedBy: UserId? = null,
    val rejectionReason: String? = null,
    val history: List<CrHistoryEntry> = emptyList(),
) {
    init {
        require(title.isNotBlank() && title.length <= 200) { "invalid title" }
        require(estimateMinutes == null || estimateMinutes >= 0) { "estimate must not be negative" }
        require(actualMinutes == null || actualMinutes >= 0) { "actual must not be negative" }
        require(checklist.map { it.id }.distinct().size == checklist.size) { "duplicate checklist ids" }
    }

    /** Explicit due date wins; otherwise severity SLA from creation. */
    val effectiveDueMicros: Long get() = dueAtMicros ?: (createdAtMicros + severity.slaMicros)

    fun isOverdueAt(nowMicros: Long): Boolean = status.isOpen && nowMicros > effectiveDueMicros

    fun slaRemainingMicros(nowMicros: Long): Long = effectiveDueMicros - nowMicros

    fun checklistDone(): Pair<Int, Int> = checklist.count { it.done } to checklist.size

    fun checklistComplete(): Boolean = checklist.all { it.done }

    fun ageMicros(nowMicros: Long): Long = (nowMicros - createdAtMicros).coerceAtLeast(0)

    /** Triage rank: severity, overdue, age, unassigned. Higher = sooner. */
    fun triageRank(nowMicros: Long): Long {
        var rank = severity.rank * 1_000_000L
        if (isOverdueAt(nowMicros)) rank += 500_000L
        if (assigneeId == null && status.isOpen) rank += 100_000L
        rank += (ageMicros(nowMicros) / TimeUnits.MICROS_PER_HOUR).coerceAtMost(99_999L)
        return rank
    }
}

data class CrHistoryEntry(
    val atMicros: Long,
    val actorId: UserId,
    val from: ChangeRequestStatus,
    val to: ChangeRequestStatus,
    val note: String? = null,
)

object ChangeRequestEngine {
    private val allowed: Map<ChangeRequestStatus, Set<ChangeRequestStatus>> =
        mapOf(
            ChangeRequestStatus.OPEN to
                setOf(
                    ChangeRequestStatus.ACCEPTED,
                    ChangeRequestStatus.IN_PROGRESS,
                    ChangeRequestStatus.REJECTED,
                    ChangeRequestStatus.WONTFIX,
                ),
            ChangeRequestStatus.ACCEPTED to
                setOf(
                    ChangeRequestStatus.IN_PROGRESS,
                    ChangeRequestStatus.REJECTED,
                    ChangeRequestStatus.WONTFIX,
                ),
            ChangeRequestStatus.IN_PROGRESS to
                setOf(
                    ChangeRequestStatus.DONE,
                    ChangeRequestStatus.OPEN,
                    ChangeRequestStatus.WONTFIX,
                ),
            ChangeRequestStatus.DONE to
                setOf(
                    ChangeRequestStatus.VERIFIED,
                    ChangeRequestStatus.IN_PROGRESS,
                ),
            ChangeRequestStatus.VERIFIED to setOf(ChangeRequestStatus.IN_PROGRESS),
            ChangeRequestStatus.REJECTED to setOf(ChangeRequestStatus.OPEN),
            ChangeRequestStatus.WONTFIX to setOf(ChangeRequestStatus.OPEN),
        )

    fun canTransition(
        from: ChangeRequestStatus,
        to: ChangeRequestStatus,
    ): Boolean = to in (allowed[from] ?: emptySet())

    fun transition(
        cr: ChangeRequest,
        to: ChangeRequestStatus,
        actor: UserId,
        nowMicros: Long,
        note: String? = null,
        resolvedInVersion: String? = null,
        actualMinutes: Int? = null,
    ): Outcome<ChangeRequest> {
        if (!canTransition(cr.status, to)) {
            return err(CollabError.InvalidTransition("change-request", cr.status.name, to.name))
        }
        if (to == ChangeRequestStatus.DONE && !cr.checklistComplete()) {
            return err(
                CollabError.Validation(
                    "checklist",
                    "checklist incomplete: ${cr.checklistDone().first}/${cr.checklistDone().second}",
                ),
            )
        }
        if (to == ChangeRequestStatus.DONE && resolvedInVersion.isNullOrBlank()) {
            return err(CollabError.Validation("resolvedInVersion", "DONE needs the fixing version"))
        }
        if ((to == ChangeRequestStatus.REJECTED || to == ChangeRequestStatus.WONTFIX) && note.isNullOrBlank()) {
            return err(CollabError.Validation("note", "rejection needs a reason"))
        }
        if (to == ChangeRequestStatus.VERIFIED && actor == cr.assigneeId) {
            return err(CollabError.Validation("verifiedBy", "assignee cannot verify own fix"))
        }
        return ok(
            cr.copy(
                status = to,
                resolvedInVersion = resolvedInVersion ?: cr.resolvedInVersion,
                actualMinutes = actualMinutes ?: cr.actualMinutes,
                verifiedBy = if (to == ChangeRequestStatus.VERIFIED) actor else cr.verifiedBy,
                rejectionReason =
                    if (to == ChangeRequestStatus.REJECTED || to == ChangeRequestStatus.WONTFIX) {
                        note
                    } else {
                        cr.rejectionReason
                    },
                history = cr.history + CrHistoryEntry(nowMicros, actor, cr.status, to, note),
            ),
        )
    }

    fun assign(
        cr: ChangeRequest,
        to: UserId?,
    ): Outcome<ChangeRequest> {
        if (cr.status.isTerminal) {
            return err(CollabError.InvalidTransition("change-request", cr.status.name, "assign"))
        }
        return ok(cr.copy(assigneeId = to))
    }

    fun setChecklistItem(
        cr: ChangeRequest,
        itemId: String,
        done: Boolean,
        by: UserId,
    ): Outcome<ChangeRequest> {
        if (cr.checklist.none { it.id == itemId }) {
            return err(CollabError.NotFound("checklist item", itemId))
        }
        return ok(
            cr.copy(
                checklist =
                    cr.checklist.map {
                        if (it.id == itemId) it.copy(done = done, doneBy = if (done) by else null) else it
                    },
            ),
        )
    }

    fun addChecklistItem(
        cr: ChangeRequest,
        item: CrChecklistItem,
    ): Outcome<ChangeRequest> {
        if (cr.checklist.any { it.id == item.id }) {
            return err(CollabError.Duplicate("checklist item", item.id))
        }
        return ok(cr.copy(checklist = cr.checklist + item))
    }

    /** Derives a change request from a blocking/issue thread. */
    fun fromThread(
        id: ChangeRequestId,
        thread: CommentThread,
        nowMicros: Long,
        estimateMinutes: Int? = null,
    ): Outcome<ChangeRequest> {
        if (!thread.kind.blocksApproval && thread.kind != CommentKind.SUGGESTION) {
            return err(CollabError.Validation("kind", "${thread.kind} threads do not become change requests"))
        }
        val firstBody = thread.visibleComments.firstOrNull()?.body ?: ""
        val checklist =
            thread.visibleComments
                .flatMap { CommentText.checklist(it.body) }
                .mapIndexed { index, item -> CrChecklistItem("item-${index + 1}", item.text, item.done) }
        return ok(
            ChangeRequest(
                id = id,
                videoId = thread.videoId,
                threadId = thread.id,
                roundId = thread.roundId,
                title = thread.title,
                description = CommentText.excerpt(firstBody, 500),
                severity = Severity.fromKind(thread.kind),
                reporterId = thread.createdBy,
                assigneeId = thread.assigneeId,
                createdAtMicros = nowMicros,
                dueAtMicros = thread.dueAtMicros,
                anchor = thread.anchor,
                checklist = checklist,
                estimateMinutes = estimateMinutes,
            ),
        )
    }

    /** Open queue sorted for triage. */
    fun triageQueue(
        crs: List<ChangeRequest>,
        nowMicros: Long,
    ): List<ChangeRequest> =
        crs
            .filter { it.status.isOpen }
            .sortedWith(
                compareByDescending<ChangeRequest> { it.triageRank(nowMicros) }
                    .thenBy { it.createdAtMicros }
                    .thenBy { it.id.value },
            )

    data class CrSummary(
        val open: Int,
        val overdue: Int,
        val blockersOpen: Int,
        val unassigned: Int,
        val doneAwaitingVerify: Int,
        val verified: Int,
        val estimateMinutesOpen: Int,
        val bySeverity: Map<Severity, Int>,
        val byAssignee: Map<UserId, Int>,
    )

    fun summarize(
        crs: List<ChangeRequest>,
        nowMicros: Long,
    ): CrSummary {
        val open = crs.filter { it.status.isOpen }
        return CrSummary(
            open = open.size,
            overdue = open.count { it.isOverdueAt(nowMicros) },
            blockersOpen = open.count { it.severity == Severity.BLOCKER },
            unassigned = open.count { it.assigneeId == null },
            doneAwaitingVerify = crs.count { it.status == ChangeRequestStatus.DONE },
            verified = crs.count { it.status == ChangeRequestStatus.VERIFIED },
            estimateMinutesOpen = open.sumOf { it.estimateMinutes ?: 0 },
            bySeverity = open.groupingBy { it.severity }.eachCount(),
            byAssignee = open.mapNotNull { it.assigneeId }.groupingBy { it }.eachCount(),
        )
    }

    /** Estimate accuracy over finished items: actual/estimate permille. */
    fun estimateAccuracyPermille(crs: List<ChangeRequest>): Int? {
        val finished =
            crs.filter {
                (it.status == ChangeRequestStatus.DONE || it.status == ChangeRequestStatus.VERIFIED) &&
                    (it.estimateMinutes ?: 0) > 0 &&
                    it.actualMinutes != null
            }
        if (finished.isEmpty()) return null
        val estimate = finished.sumOf { it.estimateMinutes!! }
        val actual = finished.sumOf { it.actualMinutes!! }
        return actual * 1000 / estimate
    }

    /** Workload per assignee in estimated minutes, heaviest first. */
    fun workload(crs: List<ChangeRequest>): List<Pair<UserId, Int>> =
        crs
            .filter { it.status.isOpen && it.assigneeId != null }
            .groupBy { it.assigneeId!! }
            .mapValues { (_, items) -> items.sumOf { it.estimateMinutes ?: 30 } }
            .entries
            .sortedByDescending { it.value }
            .map { it.key to it.value }

    /** Suggests the least-loaded candidate for a new request. */
    fun suggestAssignee(
        crs: List<ChangeRequest>,
        candidates: List<UserId>,
    ): UserId? {
        if (candidates.isEmpty()) return null
        val loads = workload(crs).toMap()
        return candidates.minWithOrNull(
            compareBy<UserId> { loads[it] ?: 0 }.thenBy { it.value },
        )
    }
}
