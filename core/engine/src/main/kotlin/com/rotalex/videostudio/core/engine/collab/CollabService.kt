package com.rotalex.videostudio.core.engine.collab

/**
 * Orchestration service: enforces capabilities, writes audit entries, emits
 * realtime events and queues notifications for every review action. All
 * collaborators are injected; time and ids are deterministic in tests.
 */
class CollabService(
    val store: CollabStore,
    val audit: AuditLog = AuditLog(),
    val presence: PresenceRegistry = PresenceRegistry(),
    val activity: ActivityFeed = ActivityFeed(),
    val inbox: NotificationInbox = NotificationInbox(),
    private val clock: CollabClock,
    private val ids: IdGenerator = SequentialIdGenerator(),
    private val transport: RealtimeTransport = FakeTransport(),
) {
    private fun now(): Long = clock.nowMicros()

    private fun roleOf(
        videoId: VideoId,
        userId: UserId,
    ): Role? = store.participant(videoId, userId)?.role

    private fun requireCapability(
        videoId: VideoId,
        userId: UserId,
        capability: Capability,
    ): Outcome<Role> {
        val participant =
            store.participant(videoId, userId)
                ?: return err(CollabError.NotFound("participant", userId.value))
        if (!participant.can(capability)) {
            return err(CollabError.Forbidden(participant.role, capability))
        }
        return ok(participant.role)
    }

    private fun notify(
        recipient: UserId,
        actor: UserId,
        kind: NotificationKind,
        videoId: VideoId,
        summary: String,
        threadId: ThreadId? = null,
        roundId: RoundId? = null,
    ) {
        if (recipient == actor) return
        inbox.add(
            Notification(
                id = NotificationId(ids.next("notif")),
                recipientId = recipient,
                actorId = actor,
                kind = kind,
                createdAtMicros = now(),
                videoId = videoId,
                threadId = threadId,
                roundId = roundId,
                summary = summary,
            ),
        )
    }

    private fun recordActivity(
        videoId: VideoId,
        actor: UserId,
        kind: ActivityKind,
        targetId: String?,
        summary: String,
    ) {
        activity.record(
            ActivityEvent(
                id = ids.next("act"),
                videoId = videoId,
                actorId = actor,
                kind = kind,
                atMicros = now(),
                targetId = targetId,
                summary = summary,
            ),
        )
    }

    // -- participants -------------------------------------------------------

    fun invite(
        videoId: VideoId,
        inviter: UserId,
        invitee: Participant,
    ): Outcome<Participant> {
        val existing = store.participants(videoId)
        if (existing.isNotEmpty()) {
            requireCapability(videoId, inviter, Capability.MANAGE_PARTICIPANTS)
                .let { if (it is Outcome.Err) return it }
        }
        if (store.participant(videoId, invitee.userId) != null) {
            return err(CollabError.Duplicate("participant", invitee.userId.value))
        }
        val stored = invitee.copy(invitedBy = inviter, joinedAtMicros = now())
        store.putParticipant(videoId, stored)
        audit.append(
            ids.next("audit"),
            now(),
            inviter,
            AuditAction.PARTICIPANT_INVITED,
            EntityKind.THREAD,
            invitee.userId.value,
            videoId,
            mapOf("role" to invitee.role.name),
        )
        return ok(stored)
    }

    fun changeRole(
        videoId: VideoId,
        actor: UserId,
        target: UserId,
        newRole: Role,
    ): Outcome<Participant> {
        requireCapability(videoId, actor, Capability.MANAGE_PARTICIPANTS)
            .let { if (it is Outcome.Err) return it }
        val participant =
            store.participant(videoId, target)
                ?: return err(CollabError.NotFound("participant", target.value))
        if (participant.role == Role.OWNER &&
            newRole != Role.OWNER &&
            store.participants(videoId).count { it.role == Role.OWNER } == 1
        ) {
            return err(CollabError.Validation("role", "cannot demote the only owner"))
        }
        val updated = participant.copy(role = newRole)
        store.putParticipant(videoId, updated)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.ROLE_CHANGED,
            EntityKind.THREAD,
            target.value,
            videoId,
            mapOf("from" to participant.role.name, "to" to newRole.name),
        )
        return ok(updated)
    }

    // -- threads ------------------------------------------------------------

    data class NewThread(
        val anchor: Anchor,
        val title: String,
        val body: String,
        val kind: CommentKind = CommentKind.NOTE,
        val priority: Priority = Priority.NORMAL,
        val assigneeId: UserId? = null,
        val dueAtMicros: Long? = null,
        val tags: Set<String> = emptySet(),
        val roundId: RoundId? = null,
    )

    fun postThread(
        videoId: VideoId,
        author: UserId,
        spec: NewThread,
    ): Outcome<CommentThread> {
        requireCapability(videoId, author, Capability.POST_COMMENT)
            .let { if (it is Outcome.Err) return it }
        val problems = CommentText.validateBody(spec.body)
        if (problems.isNotEmpty()) return err(CollabError.Validation("body", problems.first()))
        if (spec.title.isBlank()) return err(CollabError.Validation("title", "title must not be blank"))
        val threadId = ThreadId(ids.next("thread"))
        val comment =
            Comment(
                id = CommentId(ids.next("comment")),
                threadId = threadId,
                authorId = author,
                body = spec.body,
                createdAtMicros = now(),
                mentions = CommentText.extractMentions(spec.body),
            )
        val thread =
            CommentThread(
                id = threadId,
                videoId = videoId,
                anchor = spec.anchor,
                title = spec.title,
                kind = spec.kind,
                priority = spec.priority,
                createdBy = author,
                createdAtMicros = now(),
                assigneeId = spec.assigneeId,
                dueAtMicros = spec.dueAtMicros,
                tags = spec.tags.map { it.lowercase() }.toSet(),
                comments = listOf(comment),
                roundId = spec.roundId,
            )
        store.putThread(thread)
        spec.roundId?.let { roundId ->
            store.round(roundId)?.let { store.putRound(RoundEngine.attachThread(it, threadId)) }
        }
        audit.append(
            ids.next("audit"),
            now(),
            author,
            AuditAction.THREAD_CREATED,
            EntityKind.THREAD,
            threadId.value,
            videoId,
            mapOf("kind" to spec.kind.name, "title" to spec.title),
        )
        recordActivity(videoId, author, ActivityKind.COMMENTED, threadId.value, spec.title)
        transport.broadcast(videoId, CollabEvent.ThreadChanged(videoId, threadId, thread.status))
        comment.mentionedUsers.forEach { mentioned ->
            notify(
                mentioned,
                author,
                NotificationKind.MENTION,
                videoId,
                CommentText.excerpt(spec.body),
                threadId = threadId,
            )
        }
        spec.assigneeId?.let { assignee ->
            notify(assignee, author, NotificationKind.ASSIGNED, videoId, spec.title, threadId = threadId)
        }
        return ok(thread)
    }

    fun reply(
        threadId: ThreadId,
        author: UserId,
        body: String,
    ): Outcome<CommentThread> {
        val thread =
            store.thread(threadId)
                ?: return err(CollabError.NotFound("thread", threadId.value))
        requireCapability(thread.videoId, author, Capability.REPLY)
            .let { if (it is Outcome.Err) return it }
        if (thread.status.isTerminal) {
            return err(CollabError.InvalidTransition("thread", thread.status.name, "reply"))
        }
        val problems = CommentText.validateBody(body)
        if (problems.isNotEmpty()) return err(CollabError.Validation("body", problems.first()))
        val comment =
            Comment(
                id = CommentId(ids.next("comment")),
                threadId = threadId,
                authorId = author,
                body = body,
                createdAtMicros = now(),
                mentions = CommentText.extractMentions(body),
                parentCommentId = thread.visibleComments.lastOrNull()?.id,
            )
        val updated = thread.withComment(comment)
        store.putThread(updated)
        audit.append(
            ids.next("audit"),
            now(),
            author,
            AuditAction.COMMENT_POSTED,
            EntityKind.COMMENT,
            comment.id.value,
            thread.videoId,
            mapOf("thread" to threadId.value),
        )
        recordActivity(thread.videoId, author, ActivityKind.REPLIED, threadId.value, thread.title)
        transport.broadcast(
            thread.videoId,
            CollabEvent.CommentPosted(thread.videoId, threadId, comment.id, author),
        )
        val recipients = (thread.participants + comment.mentionedUsers) - author
        recipients.forEach { recipient ->
            val kind =
                if (recipient in comment.mentionedUsers) {
                    NotificationKind.MENTION
                } else {
                    NotificationKind.REPLY
                }
            notify(
                recipient,
                author,
                kind,
                thread.videoId,
                CommentText.excerpt(body),
                threadId = threadId,
            )
        }
        return ok(updated)
    }

    fun resolveThread(
        threadId: ThreadId,
        actor: UserId,
    ): Outcome<CommentThread> {
        val thread =
            store.thread(threadId)
                ?: return err(CollabError.NotFound("thread", threadId.value))
        requireCapability(thread.videoId, actor, Capability.RESOLVE_THREAD)
            .let { if (it is Outcome.Err) return it }
        val resolved = thread.resolve(actor, now())
        if (resolved is Outcome.Err) return resolved
        val updated = (resolved as Outcome.Ok).value
        store.putThread(updated)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.THREAD_RESOLVED,
            EntityKind.THREAD,
            threadId.value,
            thread.videoId,
        )
        recordActivity(thread.videoId, actor, ActivityKind.RESOLVED, threadId.value, thread.title)
        transport.broadcast(
            thread.videoId,
            CollabEvent.ThreadChanged(thread.videoId, threadId, updated.status),
        )
        (thread.participants - actor).forEach { recipient ->
            notify(
                recipient,
                actor,
                NotificationKind.THREAD_RESOLVED,
                thread.videoId,
                thread.title,
                threadId = threadId,
            )
        }
        return ok(updated)
    }

    fun reopenThread(
        threadId: ThreadId,
        actor: UserId,
    ): Outcome<CommentThread> {
        val thread =
            store.thread(threadId)
                ?: return err(CollabError.NotFound("thread", threadId.value))
        requireCapability(thread.videoId, actor, Capability.REOPEN_THREAD)
            .let { if (it is Outcome.Err) return it }
        val reopened = thread.reopen()
        if (reopened is Outcome.Err) return reopened
        val updated = (reopened as Outcome.Ok).value
        store.putThread(updated)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.THREAD_REOPENED,
            EntityKind.THREAD,
            threadId.value,
            thread.videoId,
        )
        recordActivity(thread.videoId, actor, ActivityKind.REOPENED, threadId.value, thread.title)
        transport.broadcast(
            thread.videoId,
            CollabEvent.ThreadChanged(thread.videoId, threadId, updated.status),
        )
        return ok(updated)
    }

    fun assignThread(
        threadId: ThreadId,
        actor: UserId,
        assignee: UserId?,
    ): Outcome<CommentThread> {
        val thread =
            store.thread(threadId)
                ?: return err(CollabError.NotFound("thread", threadId.value))
        requireCapability(thread.videoId, actor, Capability.ASSIGN_THREAD)
            .let { if (it is Outcome.Err) return it }
        if (assignee != null && store.participant(thread.videoId, assignee) == null) {
            return err(CollabError.NotFound("participant", assignee.value))
        }
        val updated = thread.assign(assignee)
        store.putThread(updated)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.THREAD_ASSIGNED,
            EntityKind.THREAD,
            threadId.value,
            thread.videoId,
            mapOf("assignee" to (assignee?.value ?: "-")),
        )
        assignee?.let {
            notify(it, actor, NotificationKind.ASSIGNED, thread.videoId, thread.title, threadId = threadId)
        }
        return ok(updated)
    }

    /** Applies timeline edits to every thread anchor of a video. */
    fun applyTimelineEdits(
        videoId: VideoId,
        actor: UserId,
        edits: List<TimelineEdit>,
        timelineFrames: Long? = null,
    ): Outcome<AnchorRemapper.BatchReport> {
        requireCapability(videoId, actor, Capability.EDIT_TIMELINE)
            .let { if (it is Outcome.Err) return it }
        val threads = store.threadsForVideo(videoId)
        val report = AnchorRemapper.remapThreads(threads, edits, timelineFrames = timelineFrames)
        report.threads.forEach { store.putThread(it) }
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.ANCHOR_REMAPPED,
            EntityKind.TIMELINE,
            videoId.value,
            videoId,
            mapOf(
                "moved" to report.moved.toString(),
                "orphaned" to report.orphaned.toString(),
                "edits" to edits.size.toString(),
            ),
        )
        recordActivity(
            videoId,
            actor,
            ActivityKind.EDITED_TIMELINE,
            videoId.value,
            "${edits.size} timeline edit(s)",
        )
        return ok(report)
    }

    // -- rounds and gates ---------------------------------------------------

    fun createRound(
        videoId: VideoId,
        creator: UserId,
        versionLabel: String,
        versionHash: String,
        title: String,
        reviewers: List<Pair<UserId, Role>>,
        deadlineMicros: Long? = null,
        gate: ApprovalGate? = null,
        instructions: String = "",
    ): Outcome<ReviewRound> {
        requireCapability(videoId, creator, Capability.CREATE_ROUND)
            .let { if (it is Outcome.Err) return it }
        if (reviewers.isEmpty()) {
            return err(CollabError.Validation("reviewers", "round needs reviewers"))
        }
        val previous = store.roundsForVideo(videoId).maxByOrNull { it.roundNumber }
        val round =
            ReviewRound(
                id = RoundId(ids.next("round")),
                videoId = videoId,
                versionLabel = versionLabel,
                versionHash = versionHash,
                title = title,
                createdBy = creator,
                createdAtMicros = now(),
                deadlineMicros = deadlineMicros,
                participants =
                    reviewers.map {
                        RoundParticipant(it.first, it.second, required = true, invitedAtMicros = now())
                    },
                gateId = gate?.id,
                roundNumber = (previous?.roundNumber ?: 0) + 1,
                supersedesRoundId = previous?.id,
                instructions = instructions,
            )
        val problems = RoundEngine.validate(round)
        if (problems.isNotEmpty()) return err(CollabError.Validation("round", problems.first()))
        gate?.let { store.putGate(it) }
        store.putRound(round)
        audit.append(
            ids.next("audit"),
            now(),
            creator,
            AuditAction.ROUND_CREATED,
            EntityKind.ROUND,
            round.id.value,
            videoId,
            mapOf("version" to versionLabel, "round" to round.roundNumber.toString()),
        )
        return ok(round)
    }

    fun openRound(
        roundId: RoundId,
        actor: UserId,
    ): Outcome<ReviewRound> {
        val round =
            store.round(roundId)
                ?: return err(CollabError.NotFound("round", roundId.value))
        requireCapability(round.videoId, actor, Capability.CREATE_ROUND)
            .let { if (it is Outcome.Err) return it }
        val opened = RoundEngine.open(round, now())
        if (opened is Outcome.Err) return opened
        val updated = (opened as Outcome.Ok).value
        store.putRound(updated)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.ROUND_OPENED,
            EntityKind.ROUND,
            roundId.value,
            round.videoId,
        )
        recordActivity(round.videoId, actor, ActivityKind.ROUND_OPENED, roundId.value, round.title)
        transport.broadcast(round.videoId, CollabEvent.RoundChanged(round.videoId, roundId, updated.status))
        updated.participants.forEach { participant ->
            notify(
                participant.userId,
                actor,
                NotificationKind.ROUND_OPENED,
                round.videoId,
                round.title,
                roundId = roundId,
            )
            notify(
                participant.userId,
                actor,
                NotificationKind.APPROVAL_NEEDED,
                round.videoId,
                round.title,
                roundId = roundId,
            )
        }
        return ok(updated)
    }

    fun decide(
        roundId: RoundId,
        actor: UserId,
        decision: ParticipantDecision,
        note: String? = null,
    ): Outcome<ReviewRound> {
        val round =
            store.round(roundId)
                ?: return err(CollabError.NotFound("round", roundId.value))
        requireCapability(round.videoId, actor, Capability.APPROVE_GATE)
            .let { if (it is Outcome.Err) return it }
        val recorded = RoundEngine.recordDecision(round, actor, decision, now(), note)
        if (recorded is Outcome.Err) return recorded
        var updated = (recorded as Outcome.Ok).value
        // Mirror the decision into the gate, if any.
        round.gateId?.let { gateId ->
            store.gate(gateId)?.let { gate ->
                val gateDecision =
                    when (decision) {
                        ParticipantDecision.APPROVED -> GateDecision.APPROVED
                        ParticipantDecision.CHANGES_REQUESTED -> GateDecision.CHANGES_REQUESTED
                        ParticipantDecision.ABSTAINED -> GateDecision.ABSTAINED
                        else -> null
                    }
                if (gateDecision != null) {
                    gate
                        .withApproval(ApprovalRecord(actor, gateDecision, now(), round.versionHash, note))
                        .valueOrNull()
                        ?.let { store.putGate(it) }
                }
            }
        }
        store.putRound(updated)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.DECISION_RECORDED,
            EntityKind.ROUND,
            roundId.value,
            round.videoId,
            mapOf("decision" to decision.name),
        )
        val activityKind =
            when (decision) {
                ParticipantDecision.APPROVED -> ActivityKind.APPROVED
                ParticipantDecision.CHANGES_REQUESTED -> ActivityKind.REQUESTED_CHANGES
                else -> ActivityKind.COMMENTED
            }
        recordActivity(round.videoId, actor, activityKind, roundId.value, round.title)
        transport.broadcast(round.videoId, CollabEvent.RoundChanged(round.videoId, roundId, updated.status))
        if (decision == ParticipantDecision.CHANGES_REQUESTED) {
            notify(
                round.createdBy,
                actor,
                NotificationKind.CHANGES_REQUESTED,
                round.videoId,
                round.title,
                roundId = roundId,
            )
        }
        if (decision == ParticipantDecision.APPROVED) {
            notify(
                round.createdBy,
                actor,
                NotificationKind.APPROVED,
                round.videoId,
                round.title,
                roundId = roundId,
            )
        }
        return ok(updated)
    }

    /** Gate evaluation with live blocker/change-request counts from the store. */
    fun evaluateGate(
        gateId: GateId,
        videoId: VideoId,
        versionHash: String,
    ): Outcome<GateOutcome> {
        val gate =
            store.gate(gateId)
                ?: return err(CollabError.NotFound("gate", gateId.value))
        val threads = store.threadsForVideo(videoId)
        val context =
            GateContext(
                versionHash = versionHash,
                nowMicros = now(),
                openBlockers = threads.count { it.status.isActive && it.kind == CommentKind.BLOCKER },
                openChangeRequests = store.changeRequestsForVideo(videoId).count { it.status.isOpen },
                openIssues = threads.count { it.status.isActive && it.kind == CommentKind.ISSUE },
            )
        val outcome = GateEvaluator.evaluate(gate, context)
        val action = if (outcome.passed) AuditAction.GATE_PASSED else AuditAction.GATE_BLOCKED
        audit.append(
            ids.next("audit"),
            now(),
            UserId("system"),
            action,
            EntityKind.GATE,
            gateId.value,
            videoId,
            mapOf("status" to outcome.status.name, "score" to "${outcome.score}/${outcome.neededScore}"),
        )
        transport.broadcast(videoId, CollabEvent.GateEvaluated(videoId, gateId, outcome.status))
        return ok(outcome)
    }

    /** Direct gate approval by an approver who is not a round participant. */
    fun approveGate(
        gateId: GateId,
        videoId: VideoId,
        actor: UserId,
        decision: GateDecision,
        versionHash: String,
        note: String? = null,
    ): Outcome<ApprovalGate> {
        requireCapability(videoId, actor, Capability.APPROVE_GATE)
            .let { if (it is Outcome.Err) return it }
        val gate =
            store.gate(gateId)
                ?: return err(CollabError.NotFound("gate", gateId.value))
        val updated =
            gate.withApproval(
                ApprovalRecord(actor, decision, now(), versionHash, note),
            )
        if (updated is Outcome.Err) return updated
        val stored = (updated as Outcome.Ok).value
        store.putGate(stored)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            if (decision == GateDecision.APPROVED) {
                AuditAction.GATE_APPROVED
            } else {
                AuditAction.GATE_REJECTED
            },
            EntityKind.GATE,
            gateId.value,
            videoId,
            mapOf("decision" to decision.name, "versionHash" to versionHash),
        )
        return ok(stored)
    }

    // -- change requests ------------------------------------------------------

    fun raiseChangeRequest(
        threadId: ThreadId,
        actor: UserId,
    ): Outcome<ChangeRequest> {
        val thread =
            store.thread(threadId)
                ?: return err(CollabError.NotFound("thread", threadId.value))
        requireCapability(thread.videoId, actor, Capability.REQUEST_CHANGES)
            .let { if (it is Outcome.Err) return it }
        val existing =
            store
                .changeRequestsForVideo(thread.videoId)
                .firstOrNull { it.threadId == threadId && it.status.isOpen }
        if (existing != null) return ok(existing)
        val created =
            ChangeRequestEngine.fromThread(
                ChangeRequestId(ids.next("cr")),
                thread,
                now(),
            )
        if (created is Outcome.Err) return created
        val cr = (created as Outcome.Ok).value
        store.putChangeRequest(cr)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.CHANGE_REQUEST_CREATED,
            EntityKind.CHANGE_REQUEST,
            cr.id.value,
            thread.videoId,
            mapOf("severity" to cr.severity.name, "thread" to threadId.value),
        )
        cr.assigneeId?.let {
            notify(it, actor, NotificationKind.ASSIGNED, thread.videoId, cr.title, threadId = threadId)
        }
        return ok(cr)
    }

    fun transitionChangeRequest(
        crId: ChangeRequestId,
        actor: UserId,
        to: ChangeRequestStatus,
        note: String? = null,
        resolvedInVersion: String? = null,
    ): Outcome<ChangeRequest> {
        val cr =
            store.changeRequest(crId)
                ?: return err(CollabError.NotFound("change-request", crId.value))
        requireCapability(cr.videoId, actor, Capability.EDIT_TIMELINE)
            .let { if (it is Outcome.Err) return it }
        val moved =
            ChangeRequestEngine.transition(
                cr,
                to,
                actor,
                now(),
                note,
                resolvedInVersion,
            )
        if (moved is Outcome.Err) return moved
        val updated = (moved as Outcome.Ok).value
        store.putChangeRequest(updated)
        audit.append(
            ids.next("audit"),
            now(),
            actor,
            AuditAction.CHANGE_REQUEST_TRANSITION,
            EntityKind.CHANGE_REQUEST,
            crId.value,
            cr.videoId,
            mapOf("from" to cr.status.name, "to" to to.name),
        )
        return ok(updated)
    }

    // -- presence, digests, conflicts -----------------------------------------

    fun joinPresence(session: PresenceSession): Outcome<PresenceSession> {
        val joined = presence.join(session)
        if (joined is Outcome.Ok) {
            recordActivity(
                session.videoId,
                session.userId,
                ActivityKind.JOINED,
                session.id.value,
                session.state.name,
            )
            transport.broadcast(
                session.videoId,
                CollabEvent.PresenceChanged(session.videoId, session.userId, session.state),
            )
        }
        return joined
    }

    fun digestFor(userId: UserId): Digest? {
        val rule = store.digestRule(userId) ?: DigestRule(userId)
        val pending = inbox.unreadFor(userId)
        val digest = DigestEngine.buildIfDue(pending, rule, now()) ?: return null
        audit.append(
            ids.next("audit"),
            now(),
            UserId("system"),
            AuditAction.DIGEST_SENT,
            EntityKind.THREAD,
            userId.value,
            null,
            mapOf("count" to digest.notifications.size.toString()),
        )
        return digest
    }

    fun reportConflicts(
        videoId: VideoId,
        conflicts: List<EditConflict>,
    ): Int {
        for (conflict in conflicts) {
            audit.append(
                ids.next("audit"),
                now(),
                UserId("system"),
                AuditAction.CONFLICT_DETECTED,
                conflict.entityKind,
                conflict.entityId,
                videoId,
                mapOf("field" to conflict.field, "kind" to conflict.kind.name),
            )
            transport.broadcast(videoId, CollabEvent.ConflictRaised(videoId, conflict.id, conflict.entityId))
            notify(
                conflict.local.actorId,
                UserId("system"),
                NotificationKind.CONFLICT,
                videoId,
                "Conflict on ${conflict.field}",
            )
            notify(
                conflict.remote.actorId,
                UserId("system"),
                NotificationKind.CONFLICT,
                videoId,
                "Conflict on ${conflict.field}",
            )
        }
        return conflicts.size
    }

    /** Review summary for a video, ready for UI/CLI rendering. */
    data class VideoReviewSummary(
        val videoId: VideoId,
        val threadStats: ThreadStats,
        val openChangeRequests: Int,
        val overdueChangeRequests: Int,
        val activeRounds: Int,
        val presentUsers: Int,
        val unreadFor: Map<UserId, Int>,
    )

    fun summary(videoId: VideoId): VideoReviewSummary {
        val threads = store.threadsForVideo(videoId)
        val crs = store.changeRequestsForVideo(videoId)
        return VideoReviewSummary(
            videoId = videoId,
            threadStats = ThreadStats.of(threads, now()),
            openChangeRequests = crs.count { it.status.isOpen },
            overdueChangeRequests = crs.count { it.isOverdueAt(now()) },
            activeRounds = store.roundsForVideo(videoId).count { it.status.isActive },
            presentUsers = presence.presentUsers(videoId, now()).size,
            unreadFor =
                store.participants(videoId).associate {
                    it.userId to inbox.unreadCount(it.userId)
                },
        )
    }
}
