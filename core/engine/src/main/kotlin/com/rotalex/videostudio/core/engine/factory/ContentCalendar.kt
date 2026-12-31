package com.rotalex.videostudio.core.engine.factory

/**
 * Editorial calendar planning over the catalog: cadence targets per project,
 * gap analysis and slot suggestions. Publishing itself (channels, captions
 * per platform, analytics loop) belongs to the publish package; this is the
 * catalog-side planning model it consumes.
 */
data class CadenceRule(
    val projectId: String,
    val videosPerWeek: Int,
    val preferredWeekdays: Set<Int> = setOf(0, 2, 4),
    val preferredHourLocal: Int = 19,
    val timezoneOffsetMinutes: Int = -180,
) {
    init {
        require(videosPerWeek in 1..21) { "videos per week out of range" }
        require(preferredWeekdays.all { it in 0..6 }) { "weekday out of range" }
        require(preferredWeekdays.isNotEmpty()) { "at least one weekday" }
        require(preferredHourLocal in 0..23) { "hour out of range" }
    }
}

data class CalendarSlot(
    val projectId: String,
    val atEpochSec: Long,
    val videoId: String?,
    val isGap: Boolean,
)

object ContentCalendar {
    /** Planned slots for the next [weeks] weeks given a cadence rule. */
    fun plannedSlots(
        rule: CadenceRule,
        fromEpochSec: Long,
        weeks: Int,
        scheduledVideos: List<CatalogVideo>,
    ): List<CalendarSlot> {
        require(weeks in 1..12) { "weeks out of range" }
        val offset = FactoryTime.FixedOffset("calendar", rule.timezoneOffsetMinutes)
        val startDate = offset.localDateTime(fromEpochSec).date
        val slots = mutableListOf<CalendarSlot>()
        val scheduledByDay =
            scheduledVideos
                .filter { it.scheduledAtEpochSec != null }
                .groupBy {
                    offset.localDateTime(it.scheduledAtEpochSec!!).date
                }
        var weekStart = startDate.plusDays(-startDate.dayOfWeek().toLong())
        repeat(weeks) {
            val daysThisWeek =
                rule.preferredWeekdays
                    .sorted()
                    .take(rule.videosPerWeek)
            for (weekday in daysThisWeek) {
                val date = weekStart.plusDays(weekday.toLong())
                if (date.toEpochDay() < startDate.toEpochDay()) continue
                val at =
                    offset.toEpochSec(
                        FactoryTime.CivilDateTime(
                            date,
                            rule.preferredHourLocal,
                            0,
                            0,
                        ),
                    )
                val video = scheduledByDay[date]?.firstOrNull()
                slots +=
                    CalendarSlot(
                        projectId = rule.projectId,
                        atEpochSec = at,
                        videoId = video?.id,
                        isGap = video == null,
                    )
            }
            weekStart = weekStart.plusDays(7)
        }
        return slots.sortedBy { it.atEpochSec }
    }

    data class CadenceReport(
        val projectId: String,
        val targetPerWeek: Int,
        val publishedLast4Weeks: Int,
        val scheduledNext2Weeks: Int,
        val gapsNext2Weeks: Int,
        val adherenceFraction: Double,
    ) {
        fun describe(): String =
            "target $targetPerWeek/week, published $publishedLast4Weeks " +
                "in 4w, scheduled $scheduledNext2Weeks, gaps $gapsNext2Weeks"
    }

    fun report(
        rule: CadenceRule,
        videos: List<CatalogVideo>,
        nowEpochSec: Long,
    ): CadenceReport {
        val published =
            videos.count {
                it.projectId == rule.projectId &&
                    it.status == VideoStatus.PUBLISHED &&
                    (it.publishedAtEpochSec ?: 0L) >= nowEpochSec - 28 * 86_400L
            }
        val slots =
            plannedSlots(
                rule,
                nowEpochSec,
                weeks = 2,
                scheduledVideos =
                    videos.filter {
                        it.projectId == rule.projectId &&
                            it.status == VideoStatus.SCHEDULED
                    },
            )
        val scheduled = slots.count { !it.isGap }
        val gaps = slots.count { it.isGap }
        val adherence =
            if (rule.videosPerWeek == 0) {
                1.0
            } else {
                (published.toDouble() / (rule.videosPerWeek * 4))
                    .coerceIn(0.0, 1.0)
            }
        return CadenceReport(
            projectId = rule.projectId,
            targetPerWeek = rule.videosPerWeek,
            publishedLast4Weeks = published,
            scheduledNext2Weeks = scheduled,
            gapsNext2Weeks = gaps,
            adherenceFraction = adherence,
        )
    }

    /** Drafts that could fill the next gaps, oldest first. */
    fun fillSuggestions(
        slots: List<CalendarSlot>,
        drafts: List<CatalogVideo>,
    ): List<Pair<CalendarSlot, CatalogVideo>> {
        val gaps = slots.filter { it.isGap }.sortedBy { it.atEpochSec }
        val candidates =
            drafts
                .filter { it.status == VideoStatus.DRAFT || it.status == VideoStatus.READY }
                .sortedBy { it.updatedAtEpochSec }
        return gaps.zip(candidates)
    }

    /** Days with more than [maxPerDay] scheduled videos (audience fatigue). */
    fun overloadedDays(
        videos: List<CatalogVideo>,
        maxPerDay: Int = 3,
        timezoneOffsetMinutes: Int = -180,
    ): Map<FactoryTime.CivilDate, Int> {
        val offset = FactoryTime.FixedOffset("calendar", timezoneOffsetMinutes)
        return videos
            .filter { it.scheduledAtEpochSec != null }
            .groupBy { offset.localDateTime(it.scheduledAtEpochSec!!).date }
            .mapValues { it.value.size }
            .filterValues { it > maxPerDay }
    }
}

/** Moving projects/videos between accounts (agency -> client handover). */
object AccountTransfer {
    data class TransferPlan(
        val projectIds: List<String>,
        val videoCount: Int,
        val templateCount: Int,
        val storageBytes: Long,
        val blockers: List<String>,
    ) {
        val allowed: Boolean get() = blockers.isEmpty()
    }

    fun plan(
        catalog: CatalogRepository,
        sourceAccount: Account,
        targetAccount: Account,
        projectIds: List<String>,
        targetUsage: AccountUsageSnapshot,
        nowEpochSec: Long,
    ): TransferPlan {
        val blockers = mutableListOf<String>()
        if (sourceAccount.id == targetAccount.id) {
            blockers += "source and target are the same account"
        }
        if (!targetAccount.status.canEdit()) {
            blockers += "target account is ${targetAccount.status}"
        }
        var videoCount = 0
        var storage = 0L
        val templateIds = mutableSetOf<String>()
        for (projectId in projectIds) {
            val project = catalog.project(projectId)
            if (project == null || project.accountId != sourceAccount.id) {
                blockers += "project $projectId not in source account"
                continue
            }
            val videos = catalog.videosOfProject(projectId)
            videoCount += videos.size
            storage += videos.sumOf { it.storageBytes }
            videos.mapNotNull { it.templateId }.forEach { templateIds += it }
            val slugClash =
                catalog
                    .projectsOf(targetAccount.id)
                    .any { it.slug == project.slug }
            if (slugClash) {
                blockers += "slug '${project.slug}' already exists in target"
            }
        }
        val targetPlan = targetAccount.plan()
        if (!targetPlan.allows(
                targetPlan.maxProjects.toLong(),
                (targetUsage.projects + projectIds.size).toLong(),
            )
        ) {
            blockers += "target project quota would be exceeded"
        }
        if (!targetPlan.allows(
                targetPlan.maxStorageBytes,
                targetUsage.storageBytes + storage,
            )
        ) {
            blockers += "target storage quota would be exceeded"
        }
        return TransferPlan(
            projectIds = projectIds,
            videoCount = videoCount,
            templateCount = templateIds.size,
            storageBytes = storage,
            blockers = blockers,
        )
    }

    /**
     * Executes a transfer by re-homing projects and their videos. Templates
     * stay in the source account (videos keep the reference); ownership of
     * the moved resources goes to the target owner.
     */
    fun execute(
        catalog: CatalogRepository,
        sourceAccount: Account,
        targetAccount: Account,
        plan: TransferPlan,
        nowEpochSec: Long,
    ): List<Project> {
        if (!plan.allowed) {
            throw FactoryException(
                FactoryErrorCode.DEPENDENCY_BLOCKED,
                "transfer blocked: ${plan.blockers.joinToString("; ")}",
            )
        }
        val moved = mutableListOf<Project>()
        for (projectId in plan.projectIds) {
            val project = catalog.projectOrThrow(projectId)
            val videos = catalog.videosOfProject(projectId)
            val movedProject =
                catalog.saveProject(
                    project.copy(
                        accountId = targetAccount.id,
                        ownerUserId = targetAccount.ownerUserId,
                        folderId = null,
                        updatedAtEpochSec = nowEpochSec,
                        revision = project.revision.next(),
                    ),
                )
            for (video in videos) {
                catalog.saveVideo(
                    video.copy(
                        accountId = targetAccount.id,
                        ownerUserId = targetAccount.ownerUserId,
                        folderId = null,
                        updatedAtEpochSec = nowEpochSec,
                        revision = video.revision.next(),
                    ),
                )
                for (version in catalog.versionsOf(video.id)) {
                    catalog.saveVersion(
                        version.copy(accountId = targetAccount.id),
                    )
                }
            }
            moved += movedProject
        }
        return moved
    }
}
