package com.rotalex.videostudio.core.engine.web

/** Operations/admin models (#90): health aggregation, job administration,
 *  data export, abuse limits. Read models over the same repository seam. */
data class HealthReport(
    val status: String,
    val checks: Map<String, String>,
    val atMs: Long,
    val version: String = "1.0.0",
) {
    fun toJson() =
        jsonObj {
            "status" to status
            "at" to atMs
            "version" to version
            "checks" to
                jsonObj {
                    checks.entries
                        .sortedBy { it.key }
                        .forEach { (k, v) -> k to v }
                }
        }

    companion object {
        fun aggregate(
            checks: Map<String, Boolean>,
            atMs: Long,
        ): HealthReport {
            val status =
                when {
                    checks.values.all { it } -> "ok"
                    checks["database"] == false || checks["storage"] == false -> "down"
                    else -> "degraded"
                }
            return HealthReport(
                status,
                checks.mapValues { if (it.value) "ok" else "failing" },
                atMs,
            )
        }
    }
}

data class QueueStats(
    val queued: Int,
    val running: Int,
    val doneLastHour: Int,
    val failedLastHour: Int,
    val avgWaitMs: Long,
    val avgRenderMs: Long,
    val oldestQueuedAgeMs: Long,
) {
    fun toJson() =
        jsonObj {
            "queued" to queued
            "running" to running
            "doneLastHour" to doneLastHour
            "failedLastHour" to failedLastHour
            "avgWaitMs" to avgWaitMs
            "avgRenderMs" to avgRenderMs
            "oldestQueuedAgeMs" to oldestQueuedAgeMs
        }

    companion object {
        fun fromJobs(
            jobs: List<RenderJobDto>,
            nowMs: Long,
        ): QueueStats {
            val hourAgo = nowMs - 3600_000
            val finished = jobs.filter { (it.finishedAtMs ?: 0) >= hourAgo }
            val waits =
                jobs.mapNotNull { job ->
                    job.startedAtMs?.let { it - job.createdAtMs }
                }
            val renders =
                jobs.mapNotNull { job ->
                    val started = job.startedAtMs
                    val finishedAt = job.finishedAtMs
                    if (started != null && finishedAt != null) finishedAt - started else null
                }
            return QueueStats(
                queued = jobs.count { it.status == RenderStatus.QUEUED },
                running = jobs.count { !it.isTerminal && it.status != RenderStatus.QUEUED },
                doneLastHour = finished.count { it.status == RenderStatus.DONE },
                failedLastHour = finished.count { it.status == RenderStatus.FAILED },
                avgWaitMs = if (waits.isEmpty()) 0 else waits.average().toLong(),
                avgRenderMs = if (renders.isEmpty()) 0 else renders.average().toLong(),
                oldestQueuedAgeMs =
                    jobs
                        .filter { it.status == RenderStatus.QUEUED }
                        .maxOfOrNull { nowMs - it.createdAtMs } ?: 0,
            )
        }
    }
}

object DataExport {
    /** GDPR-style account export manifest: everything, with checksums. */
    fun manifest(
        account: AccountDto,
        members: List<MemberDto>,
        projects: List<ProjectDto>,
        videos: List<VideoDto>,
        assets: List<AssetDto>,
        audit: List<AuditEntryDto>,
        exportedAtMs: Long,
    ): JsonObject =
        jsonObj {
            "formatVersion" to 1
            "exportedAt" to exportedAtMs
            "account" to account.toJson()
            "members" to jsonArr(members.map { it.toJson() })
            "projects" to jsonArr(projects.map { it.toJson() })
            "videos" to jsonArr(videos.map { it.toJson(includeDocument = true) })
            "assets" to jsonArr(assets.map { it.toJson() })
            "audit" to jsonArr(audit.map { it.toJson() })
            "counts" to
                jsonObj {
                    "projects" to projects.size
                    "videos" to videos.size
                    "assets" to assets.size
                    "members" to members.size
                }
        }

    fun estimatedBytes(
        assets: List<AssetDto>,
        videos: List<VideoDto>,
    ): Long =
        assets.sumOf { it.sizeBytes } +
            videos.sumOf {
                it.document
                    .render()
                    .length
                    .toLong()
            }
}

object AbuseLimits {
    data class Limits(
        val maxProjectsPerDay: Int = 50,
        val maxUploadsPerHour: Int = 200,
        val maxRendersPerHour: Int = 120,
        val maxInvitesPerDay: Int = 50,
        val maxCommentsPerMinute: Int = 30,
    )

    class Counter(
        val windowMs: Long,
        val limit: Int,
    ) {
        private val events = ArrayDeque<Long>()

        @Synchronized fun tryRecord(nowMs: Long): Boolean {
            while (events.isNotEmpty() && nowMs - events.first() > windowMs) {
                events.removeFirst()
            }
            if (events.size >= limit) return false
            events.addLast(nowMs)
            return true
        }

        @Synchronized fun count(nowMs: Long): Int {
            while (events.isNotEmpty() && nowMs - events.first() > windowMs) {
                events.removeFirst()
            }
            return events.size
        }

        @Synchronized fun retryAfterMs(nowMs: Long): Long {
            if (events.size < limit || events.isEmpty()) return 0
            return maxOf(0, windowMs - (nowMs - events.first()))
        }
    }

    class Guard(
        val limits: Limits = Limits(),
    ) {
        private val counters = mutableMapOf<String, Counter>()

        private fun counter(
            key: String,
            windowMs: Long,
            limit: Int,
        ): Counter = counters.getOrPut(key) { Counter(windowMs, limit) }

        fun check(
            accountId: String,
            action: String,
            nowMs: Long,
        ) {
            val (window, limit) =
                when (action) {
                    "project.create" -> 24 * 3600_000L to limits.maxProjectsPerDay
                    "asset.upload" -> 3600_000L to limits.maxUploadsPerHour
                    "render.create" -> 3600_000L to limits.maxRendersPerHour
                    "member.invite" -> 24 * 3600_000L to limits.maxInvitesPerDay
                    "comment.create" -> 60_000L to limits.maxCommentsPerMinute
                    else -> return
                }
            val counter = counter("$accountId:$action", window, limit)
            if (!counter.tryRecord(nowMs)) {
                throw Problems.rateLimited(
                    maxOf(1, (counter.retryAfterMs(nowMs) + 999) / 1000),
                )
            }
        }
    }
}

object RetentionPolicy {
    const val TRASH_DAYS = 30L
    const val AUDIT_DAYS = 365L
    const val FAILED_RENDER_DAYS = 30L

    fun trashPurgeAt(deletedAtMs: Long): Long = deletedAtMs + TRASH_DAYS * 24 * 3600_000L

    fun shouldPurgeTrash(
        deletedAtMs: Long,
        nowMs: Long,
    ): Boolean = nowMs >= trashPurgeAt(deletedAtMs)

    fun auditToKeep(
        entries: List<AuditEntryDto>,
        nowMs: Long,
    ): List<AuditEntryDto> = entries.filter { nowMs - it.atMs <= AUDIT_DAYS * 24 * 3600_000L }

    fun jobsToPrune(
        jobs: List<RenderJobDto>,
        nowMs: Long,
    ): List<RenderJobDto> =
        jobs.filter {
            it.isTerminal &&
                it.status != RenderStatus.DONE &&
                (it.finishedAtMs ?: 0) < nowMs - FAILED_RENDER_DAYS * 24 * 3600_000L
        }
}
