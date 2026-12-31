package com.rotalex.videostudio.core.engine.androidapp

/**
 * Project/video library model: list items, sorting, filtering, search,
 * grouping and bulk actions for the Projects and Library tabs.
 */
public data class ProjectSummary(
    public val id: ProjectId,
    public val accountId: AccountId,
    public val title: String,
    public val description: String = "",
    public val videoCount: Int = 0,
    public val favorite: Boolean = false,
    public val archived: Boolean = false,
    public val trashed: Boolean = false,
    public val shared: Boolean = false,
    public val tags: List<String> = emptyList(),
    public val coverUri: String? = null,
    public val createdAtMs: EpochMs = 0,
    public val updatedAtMs: EpochMs = 0,
    public val lastOpenedAtMs: EpochMs? = null,
    public val syncState: EntitySyncState = EntitySyncState.SYNCED,
    public val sizeBytes: Long = 0,
) {
    public val isVisibleInAll: Boolean get() = !archived && !trashed
}

public enum class EntitySyncState { SYNCED, PENDING_UPLOAD, CONFLICTED, LOCAL_ONLY, DOWNLOADING }

public data class VideoSummary(
    public val id: VideoId,
    public val projectId: ProjectId,
    public val title: String,
    public val durationMs: Long = 0,
    public val widthPx: Int = 1080,
    public val heightPx: Int = 1920,
    public val thumbnailUri: String? = null,
    public val createdAtMs: EpochMs = 0,
    public val updatedAtMs: EpochMs = 0,
    public val lastRenderAtMs: EpochMs? = null,
    public val publishedPlatforms: Set<String> = emptySet(),
    public val syncState: EntitySyncState = EntitySyncState.SYNCED,
) {
    public val aspectLabel: String
        get() =
            when {
                heightPx > widthPx -> "9:16"
                widthPx > heightPx -> "16:9"
                else -> "1:1"
            }
    public val durationLabel: String get() = Timecode.formatShort(durationMs)
}

public enum class ProjectSort { RECENTLY_UPDATED, RECENTLY_OPENED, TITLE_ASC, TITLE_DESC, OLDEST_FIRST, LARGEST_FIRST }

public fun filterProjects(
    projects: List<ProjectSummary>,
    filter: ProjectFilter,
    query: String,
    nowMs: EpochMs,
): List<ProjectSummary> {
    val byFilter =
        when (filter) {
            ProjectFilter.ALL -> projects.filter { it.isVisibleInAll }
            ProjectFilter.RECENT ->
                projects.filter {
                    it.isVisibleInAll && nowMs - it.updatedAtMs <= 7L * 24 * 3600 * 1000
                }
            ProjectFilter.FAVORITES -> projects.filter { it.favorite && !it.trashed }
            ProjectFilter.SHARED -> projects.filter { it.shared && !it.trashed }
            ProjectFilter.ARCHIVED -> projects.filter { it.archived && !it.trashed }
            ProjectFilter.TRASH -> projects.filter { it.trashed }
        }
    val trimmed = query.trim().lowercase()
    if (trimmed.isEmpty()) return byFilter
    return byFilter.filter { project ->
        project.title.lowercase().contains(trimmed) ||
            project.description.lowercase().contains(trimmed) ||
            project.tags.any { it.lowercase().contains(trimmed) }
    }
}

public fun sortProjects(
    projects: List<ProjectSummary>,
    sort: ProjectSort,
): List<ProjectSummary> =
    when (sort) {
        ProjectSort.RECENTLY_UPDATED -> projects.sortedByDescending { it.updatedAtMs }
        ProjectSort.RECENTLY_OPENED ->
            projects.sortedByDescending { it.lastOpenedAtMs ?: it.updatedAtMs }
        ProjectSort.TITLE_ASC -> projects.sortedBy { it.title.lowercase() }
        ProjectSort.TITLE_DESC -> projects.sortedByDescending { it.title.lowercase() }
        ProjectSort.OLDEST_FIRST -> projects.sortedBy { it.createdAtMs }
        ProjectSort.LARGEST_FIRST -> projects.sortedByDescending { it.sizeBytes }
    }

/** Search ranking: exact title > title prefix > title contains > tag > description. */
public fun rankSearchResults(
    projects: List<ProjectSummary>,
    query: String,
): List<ProjectSummary> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return projects

    fun score(project: ProjectSummary): Int {
        val title = project.title.lowercase()
        return when {
            title == needle -> 100
            title.startsWith(needle) -> 80
            title.contains(needle) -> 60
            project.tags.any { it.lowercase() == needle } -> 50
            project.tags.any { it.lowercase().contains(needle) } -> 40
            project.description.lowercase().contains(needle) -> 20
            else -> 0
        }
    }
    return projects
        .map { it to score(it) }
        .filter { it.second > 0 }
        .sortedWith(
            compareByDescending<Pair<ProjectSummary, Int>> { it.second }
                .thenByDescending { it.first.updatedAtMs },
        ).map { it.first }
}

public enum class DateGroup { TODAY, YESTERDAY, THIS_WEEK, THIS_MONTH, OLDER }

/** Groups by local day boundaries supplied by the caller (timezone-aware). */
public fun dateGroupFor(
    atMs: EpochMs,
    startOfTodayMs: EpochMs,
    startOfYesterdayMs: EpochMs,
    startOfWeekMs: EpochMs,
    startOfMonthMs: EpochMs,
): DateGroup =
    when {
        atMs >= startOfTodayMs -> DateGroup.TODAY
        atMs >= startOfYesterdayMs -> DateGroup.YESTERDAY
        atMs >= startOfWeekMs -> DateGroup.THIS_WEEK
        atMs >= startOfMonthMs -> DateGroup.THIS_MONTH
        else -> DateGroup.OLDER
    }

public fun groupProjectsByDate(
    projects: List<ProjectSummary>,
    startOfTodayMs: EpochMs,
    startOfYesterdayMs: EpochMs,
    startOfWeekMs: EpochMs,
    startOfMonthMs: EpochMs,
): Map<DateGroup, List<ProjectSummary>> =
    projects
        .groupBy {
            dateGroupFor(
                it.updatedAtMs,
                startOfTodayMs,
                startOfYesterdayMs,
                startOfWeekMs,
                startOfMonthMs,
            )
        }.toSortedMap(compareBy { it.ordinal })

/** Multi-select state for bulk actions in list screens. */
public data class BulkSelection(
    public val selectedIds: Set<ProjectId> = emptySet(),
    public val active: Boolean = false,
) {
    public val count: Int get() = selectedIds.size
    public val isEmpty: Boolean get() = selectedIds.isEmpty()

    public fun toggle(id: ProjectId): BulkSelection {
        val next = if (id in selectedIds) selectedIds - id else selectedIds + id
        return BulkSelection(next, active = next.isNotEmpty())
    }

    public fun selectAll(ids: Collection<ProjectId>): BulkSelection = BulkSelection(ids.toSet(), active = ids.isNotEmpty())

    public fun clear(): BulkSelection = BulkSelection()

    public fun retainExisting(existing: Set<ProjectId>): BulkSelection {
        val kept = selectedIds intersect existing
        return BulkSelection(kept, active = kept.isNotEmpty())
    }
}

public enum class BulkAction { ARCHIVE, UNARCHIVE, FAVORITE, UNFAVORITE, TRASH, RESTORE, DELETE_FOREVER, EXPORT }

public fun availableBulkActions(
    selected: List<ProjectSummary>,
    role: AccountRole,
): List<BulkAction> {
    if (selected.isEmpty() || !role.canEdit()) return emptyList()
    val actions = ArrayList<BulkAction>()
    if (selected.any { !it.favorite }) actions += BulkAction.FAVORITE
    if (selected.any { it.favorite }) actions += BulkAction.UNFAVORITE
    if (selected.any { !it.archived && !it.trashed }) actions += BulkAction.ARCHIVE
    if (selected.any { it.archived }) actions += BulkAction.UNARCHIVE
    if (selected.any { !it.trashed }) actions += BulkAction.TRASH
    if (selected.any { it.trashed }) actions += BulkAction.RESTORE
    if (selected.all { it.trashed } && role.atLeast(AccountRole.ADMIN)) {
        actions += BulkAction.DELETE_FOREVER
    }
    actions += BulkAction.EXPORT
    return actions
}

/** Trash auto-purge policy: 30 days, with a warning at 25. */
public object TrashPolicy {
    public const val RETENTION_MS: Long = 30L * 24 * 3600 * 1000
    public const val WARN_AFTER_MS: Long = 25L * 24 * 3600 * 1000

    public fun daysLeft(
        trashedAtMs: EpochMs,
        nowMs: EpochMs,
    ): Int {
        val elapsed = nowMs - trashedAtMs
        val remaining = RETENTION_MS - elapsed
        return if (remaining <= 0) 0 else (remaining / (24L * 3600 * 1000)).toInt()
    }

    public fun shouldPurge(
        trashedAtMs: EpochMs,
        nowMs: EpochMs,
    ): Boolean = nowMs - trashedAtMs >= RETENTION_MS

    public fun shouldWarn(
        trashedAtMs: EpochMs,
        nowMs: EpochMs,
    ): Boolean = nowMs - trashedAtMs >= WARN_AFTER_MS && !shouldPurge(trashedAtMs, nowMs)
}

/** Duplicate-title handling when creating/copying projects. */
public fun uniqueTitle(
    desired: String,
    existingTitles: Collection<String>,
): String {
    val taken = existingTitles.map { it.lowercase() }.toSet()
    if (desired.lowercase() !in taken) return desired
    var counter = 2
    while (true) {
        val candidate = "$desired ($counter)"
        if (candidate.lowercase() !in taken) return candidate
        counter++
    }
}

public fun validateProjectTitle(title: String): AppResult<String> {
    val trimmed = title.trim()
    return when {
        trimmed.isEmpty() -> err(AppError.Validation("title", "title is required"))
        trimmed.length > 120 -> err(AppError.Validation("title", "title too long"))
        trimmed.any { it.isISOControl() } ->
            err(AppError.Validation("title", "control characters not allowed"))
        else -> ok(trimmed)
    }
}

/** Home screen composition: recents, continue-editing, render status. */
public data class HomeFeed(
    public val continueEditing: ProjectSummary?,
    public val recentProjects: List<ProjectSummary>,
    public val favoriteProjects: List<ProjectSummary>,
    public val activeRenderCount: Int,
    public val pendingSyncCount: Int,
    public val quotaWarnings: List<QuotaKind>,
)

public fun buildHomeFeed(
    projects: List<ProjectSummary>,
    renderQueue: RenderQueueState,
    sync: SyncState,
    quota: QuotaSnapshot?,
    recentLimit: Int = 10,
): HomeFeed {
    val visible = projects.filter { it.isVisibleInAll }
    val continueEditing =
        visible
            .filter { it.lastOpenedAtMs != null }
            .maxByOrNull { it.lastOpenedAtMs ?: 0 }
    return HomeFeed(
        continueEditing = continueEditing,
        recentProjects =
            sortProjects(visible, ProjectSort.RECENTLY_UPDATED)
                .take(recentLimit),
        favoriteProjects =
            visible
                .filter { it.favorite }
                .sortedByDescending { it.updatedAtMs },
        activeRenderCount = renderQueue.activeJobs.size,
        pendingSyncCount = sync.outbox.pendingCount,
        quotaWarnings = quota?.nearLimit() ?: emptyList(),
    )
}
