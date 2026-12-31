package com.rotalex.videostudio.core.engine.androidapp

/** Shared fixtures for the androidapp model tests. */
internal object Fixtures {
    val accountId = AccountId("acc-1")
    val otherAccountId = AccountId("acc-2")
    val projectId = ProjectId("prj-1")
    val projectId2 = ProjectId("prj-2")
    val videoId = VideoId("vid-1")
    val videoId2 = VideoId("vid-2")
    val jobId = RenderJobId("job-1")
    val jobId2 = RenderJobId("job-2")
    val deviceId = DeviceId("pixel-8")
    val otherDeviceId = DeviceId("galaxy-a05")

    const val NOW: Long = 1_800_000_000_000L

    fun account(
        role: AccountRole = AccountRole.OWNER,
        plan: PlanTier = PlanTier.PRO,
        id: AccountId = accountId,
    ): AccountSummary =
        AccountSummary(
            id = id,
            displayName = "Jessica Rios",
            email = "jessica@example.com",
            role = role,
            plan = plan,
        )

    fun tokens(
        issuedAtMs: Long = NOW,
        accessLifetimeMs: Long = 3600_000,
        refreshLifetimeMs: Long = 30L * 24 * 3600 * 1000,
    ): TokenSet =
        TokenSet(
            accessExpiresAtMs = issuedAtMs + accessLifetimeMs,
            refreshExpiresAtMs = issuedAtMs + refreshLifetimeMs,
            scopes = setOf("projects", "render"),
            issuedAtMs = issuedAtMs,
        )

    fun signedInState(): SessionState.SignedIn = SessionState.SignedIn(account(), tokens(), NOW)

    fun spec(
        durationMs: Long = 60_000,
        heightPx: Int = 1920,
        widthPx: Int = 1080,
        fps: Int = 30,
    ): RenderSpec =
        RenderSpec(
            widthPx = widthPx,
            heightPx = heightPx,
            fps = fps,
            durationMs = durationMs,
        )

    fun job(
        id: RenderJobId = jobId,
        phase: RenderPhase = RenderPhase.QUEUED,
        priority: RenderPriority = RenderPriority.NORMAL,
        target: RenderTarget = RenderTarget.LOCAL_DEVICE,
        createdAtMs: Long = NOW,
        title: String = "Launch teaser",
    ): RenderJob =
        RenderJob(
            id = id,
            accountId = accountId,
            projectId = projectId,
            videoId = videoId,
            title = title,
            spec = spec(),
            target = target,
            priority = priority,
            phase = phase,
            createdAtMs = createdAtMs,
        )

    fun mutation(
        id: String = "op-1",
        kind: MutationKind = MutationKind.UPDATE_PROJECT,
        entityId: String = projectId.value,
        createdAtMs: Long = NOW,
        payload: String = """{"title":"New"}""",
        dependsOn: Set<OperationId> = emptySet(),
    ): Mutation =
        Mutation(
            id = OperationId(id),
            accountId = accountId,
            kind = kind,
            entityId = entityId,
            payload = payload,
            createdAtMs = createdAtMs,
            dependsOn = dependsOn,
        )

    fun project(
        id: ProjectId = projectId,
        title: String = "Launch teaser",
        updatedAtMs: Long = NOW,
        favorite: Boolean = false,
        archived: Boolean = false,
        trashed: Boolean = false,
        tags: List<String> = emptyList(),
    ): ProjectSummary =
        ProjectSummary(
            id = id,
            accountId = accountId,
            title = title,
            videoCount = 3,
            favorite = favorite,
            archived = archived,
            trashed = trashed,
            tags = tags,
            createdAtMs = NOW - 86_400_000,
            updatedAtMs = updatedAtMs,
        )

    fun video(
        durationMs: Long = 45_000,
        widthPx: Int = 1080,
        heightPx: Int = 1920,
    ): VideoSummary =
        VideoSummary(
            id = videoId,
            projectId = projectId,
            title = "Launch teaser",
            durationMs = durationMs,
            widthPx = widthPx,
            heightPx = heightPx,
            createdAtMs = NOW,
            updatedAtMs = NOW,
        )

    fun navSignedIn(): NavState =
        NavState
            .initial(signedIn = true, onboardingDone = true)
            .onSignedIn(accountId)
}
