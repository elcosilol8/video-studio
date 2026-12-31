package com.rotalex.videostudio.core.engine.androidapp

/**
 * Remote config / feature flags with offline cache and deterministic
 * rollout bucketing, plus the in-app update policy.
 */
public data class FeatureFlag(
    public val key: String,
    public val defaultValue: Boolean,
    public val description: String,
)

public object Flags {
    public val CLOUD_RENDER: FeatureFlag =
        FeatureFlag(
            "cloud_render",
            false,
            "Render on cloud workers",
        )
    public val NEW_EDITOR_PANELS: FeatureFlag =
        FeatureFlag(
            "new_editor_panels",
            false,
            "Redesigned editor panels",
        )
    public val PRESET_GALLERY_V2: FeatureFlag =
        FeatureFlag(
            "preset_gallery_v2",
            true,
            "New preset gallery",
        )
    public val COLLABORATION: FeatureFlag =
        FeatureFlag(
            "collaboration",
            false,
            "Shared projects and comments",
        )
    public val PUBLISH_DIRECT: FeatureFlag =
        FeatureFlag(
            "publish_direct",
            false,
            "Publish straight to platforms",
        )

    public val ALL: List<FeatureFlag> =
        listOf(
            CLOUD_RENDER,
            NEW_EDITOR_PANELS,
            PRESET_GALLERY_V2,
            COLLABORATION,
            PUBLISH_DIRECT,
        )
}

public data class RemoteConfig(
    public val values: Map<String, String> = emptyMap(),
    public val fetchedAtMs: EpochMs? = null,
    public val ttlMs: Long = 12L * 3600 * 1000,
) {
    public fun isStale(nowMs: EpochMs): Boolean {
        val fetched = fetchedAtMs ?: return true
        return nowMs - fetched > ttlMs
    }

    public fun boolean(
        key: String,
        default: Boolean,
    ): Boolean = values[key]?.toBooleanStrictOrNull() ?: default

    public fun int(
        key: String,
        default: Int,
    ): Int = values[key]?.toIntOrNull() ?: default

    public fun string(
        key: String,
        default: String,
    ): String = values[key] ?: default

    /**
     * Flag evaluation with percentage rollout: the bucket is a stable hash
     * of (flag, account), so a user does not flap between launches and the
     * same account gets the same answer on every device.
     */
    public fun isEnabled(
        flag: FeatureFlag,
        accountId: AccountId?,
    ): Boolean {
        val explicit = values[flag.key]?.toBooleanStrictOrNull()
        if (explicit != null) return explicit
        val rolloutPercent = values["${flag.key}.rollout"]?.toIntOrNull()
        if (rolloutPercent != null && accountId != null) {
            val bucket =
                (stableHash("${flag.key}:${accountId.value}") % 100)
                    .toInt()
                    .let { if (it < 0) -it else it }
            return bucket < rolloutPercent.coerceIn(0, 100)
        }
        return flag.defaultValue
    }
}

/** Minimum-version gate: force update, suggest update, or stay quiet. */
public sealed interface UpdateDecision {
    public data object UpToDate : UpdateDecision

    public data class OptionalUpdate(
        public val latest: SemVer,
        public val message: String,
    ) : UpdateDecision

    public data class ForcedUpdate(
        public val minimum: SemVer,
        public val message: String,
    ) : UpdateDecision
}

public data class UpdateInfo(
    public val latestVersion: SemVer,
    public val minimumSupportedVersion: SemVer,
    public val message: String = "",
    public val storeUrl: String? = null,
)

public fun updateDecision(
    current: SemVer,
    info: UpdateInfo,
): UpdateDecision =
    when {
        current < info.minimumSupportedVersion ->
            UpdateDecision.ForcedUpdate(
                info.minimumSupportedVersion,
                info.message.ifBlank { "This version is no longer supported. Please update." },
            )
        info.latestVersion.isNewerThan(current) ->
            UpdateDecision.OptionalUpdate(
                info.latestVersion,
                info.message.ifBlank { "A new version is available." },
            )
        else -> UpdateDecision.UpToDate
    }

/**
 * "What's new" gating: show once per version, only after onboarding, and
 * never interrupt an active render/edit session.
 */
public fun shouldShowWhatsNew(
    currentVersion: SemVer,
    lastSeenVersion: String?,
    onboardingDone: Boolean,
    editorOpen: Boolean,
): Boolean {
    if (!onboardingDone || editorOpen) return false
    val lastSeen = lastSeenVersion?.let { SemVer.parse(it) } ?: return false
    return currentVersion.isNewerThan(lastSeen) &&
        currentVersion.major == lastSeen.major
}

/** App shortcuts (long-press launcher icon) as data. */
public data class AppShortcut(
    public val id: String,
    public val shortLabel: String,
    public val longLabel: String,
    public val targetRoute: String,
    public val rank: Int,
)

public fun appShortcuts(
    accountId: AccountId?,
    lastProjectId: ProjectId?,
    activeRenderCount: Int,
): List<AppShortcut> {
    val shortcuts = ArrayList<AppShortcut>()
    if (accountId != null) {
        shortcuts +=
            AppShortcut(
                id = "new_project",
                shortLabel = "New project",
                longLabel = "Create a new project",
                targetRoute = RouteCodec.encode(Destination.ProjectList(accountId)),
                rank = 0,
            )
    }
    if (lastProjectId != null) {
        shortcuts +=
            AppShortcut(
                id = "continue",
                shortLabel = "Continue editing",
                longLabel = "Continue your last project",
                targetRoute = RouteCodec.encode(Destination.ProjectDetail(lastProjectId)),
                rank = 1,
            )
    }
    shortcuts +=
        AppShortcut(
            id = "renders",
            shortLabel = if (activeRenderCount > 0) "Renders ($activeRenderCount)" else "Renders",
            longLabel = "Open the render queue",
            targetRoute = RouteCodec.encode(Destination.RenderQueue()),
            rank = 2,
        )
    return shortcuts.sortedBy { it.rank }.take(4)
}

/** Home-screen widget state: last project + render progress. */
public data class WidgetState(
    public val projectTitle: String?,
    public val projectId: ProjectId?,
    public val activeRenderCount: Int,
    public val renderProgress: Progress,
    public val updatedAtMs: EpochMs,
) {
    public val headline: String
        get() =
            when {
                activeRenderCount > 0 ->
                    "Rendering · ${renderProgress.label()}"
                projectTitle != null -> "Continue: $projectTitle"
                else -> "Create a video"
            }
}

public fun widgetState(
    projects: List<ProjectSummary>,
    renderQueue: RenderQueueState,
    nowMs: EpochMs,
): WidgetState {
    val last =
        projects
            .filter { it.isVisibleInAll }
            .maxByOrNull { it.lastOpenedAtMs ?: it.updatedAtMs }
    val summary = renderSummary(renderQueue)
    return WidgetState(
        projectTitle = last?.title,
        projectId = last?.id,
        activeRenderCount = renderQueue.activeJobs.size,
        renderProgress = summary.overallProgress,
        updatedAtMs = nowMs,
    )
}
