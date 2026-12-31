package com.rotalex.videostudio.core.engine.collab

/** Shared fixtures. Times are micros; T0 is an arbitrary deterministic epoch. */
object Fixtures {
    const val T0: Long = 1_700_000_000_000_000L
    val owner = UserId("owner")
    val editor = UserId("editor")
    val reviewer = UserId("reviewer")
    val client = UserId("client")
    val guest = UserId("guest")
    val video = VideoId("video-1")

    fun thread(
        id: String = "thread-1",
        title: String = "Fix the audio dip",
        kind: CommentKind = CommentKind.ISSUE,
        status: ThreadStatus = ThreadStatus.OPEN,
        anchor: Anchor = Anchor.RangeAnchor(FrameRange(100, 160)),
        createdBy: UserId = reviewer,
        createdAt: Long = T0,
        assignee: UserId? = editor,
        body: String = "Audio dips here, please check @editor",
        tags: Set<String> = setOf("audio"),
        priority: Priority = Priority.NORMAL,
        dueAt: Long? = null,
        roundId: RoundId? = null,
    ): CommentThread {
        val threadId = ThreadId(id)
        val resolved = status == ThreadStatus.RESOLVED
        return CommentThread(
            id = threadId,
            videoId = video,
            anchor = anchor,
            title = title,
            kind = kind,
            priority = priority,
            status = status,
            createdBy = createdBy,
            createdAtMicros = createdAt,
            assigneeId = assignee,
            dueAtMicros = dueAt,
            tags = tags,
            comments =
                listOf(
                    Comment(
                        id = CommentId("$id-c1"),
                        threadId = threadId,
                        authorId = createdBy,
                        body = body,
                        createdAtMicros = createdAt,
                        mentions = CommentText.extractMentions(body),
                    ),
                ),
            resolvedBy = if (resolved) editor else null,
            resolvedAtMicros = if (resolved) createdAt + TimeUnits.hours(2) else null,
            roundId = roundId,
        )
    }

    fun round(
        id: String = "round-1",
        status: RoundStatus = RoundStatus.OPEN,
        versionHash: String = "hash-v1",
        deadline: Long? = T0 + TimeUnits.days(2),
        gateId: GateId? = null,
    ): ReviewRound =
        ReviewRound(
            id = RoundId(id),
            videoId = video,
            versionLabel = "v1",
            versionHash = versionHash,
            title = "First cut review",
            status = status,
            createdBy = editor,
            createdAtMicros = T0,
            openedAtMicros = if (status == RoundStatus.DRAFT) null else T0,
            deadlineMicros = deadline,
            participants =
                listOf(
                    RoundParticipant(reviewer, Role.REVIEWER, required = true, invitedAtMicros = T0),
                    RoundParticipant(client, Role.REVIEWER, required = true, invitedAtMicros = T0),
                ),
            gateId = gateId,
        )

    fun service(clock: ManualClock = ManualClock(T0)): CollabService {
        val store = InMemoryCollabStore()
        val service = CollabService(store, clock = clock)
        service.invite(video, owner, Participant(owner, "Owner", Role.OWNER))
        service.invite(video, owner, Participant(editor, "Editor", Role.EDITOR))
        service.invite(video, owner, Participant(reviewer, "Reviewer", Role.REVIEWER))
        service.invite(video, owner, Participant(client, "Client", Role.REVIEWER))
        service.invite(video, owner, Participant(guest, "Guest", Role.GUEST))
        return service
    }
}
