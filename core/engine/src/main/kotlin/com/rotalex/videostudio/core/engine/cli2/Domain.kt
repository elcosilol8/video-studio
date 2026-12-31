package com.rotalex.videostudio.core.engine.cli2

/**
 * Factory domain model as the CLI sees it. Deliberately self-contained:
 * the CLI package must compile standalone, so it defines its own view of
 * accounts/projects/videos/renders and talks to the rest of the factory
 * through [FactoryService]. State machines live here so CLI, TUI and MCP
 * surfaces reject the same illegal transitions.
 */
enum class AccountPlan(
    val maxProjects: Int,
    val maxVideosPerMonth: Int,
    val maxRenderMinutes: Int,
    val maxMembers: Int,
    val maxStorageBytes: Long,
) {
    FREE(2, 30, 60, 1, 1L shl 30),
    CREATOR(10, 300, 600, 3, 20L shl 30),
    STUDIO(50, 3000, 6000, 15, 200L shl 30),
    UNLIMITED(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE),
    ;

    companion object {
        fun parse(raw: String): AccountPlan? = entries.firstOrNull { it.name.equals(raw, true) }
    }
}

enum class MemberRole {
    OWNER,
    EDITOR,
    VIEWER,
    ;

    fun canMutate(): Boolean = this != VIEWER

    fun canAdmin(): Boolean = this == OWNER

    companion object {
        fun parse(raw: String): MemberRole? = entries.firstOrNull { it.name.equals(raw, true) }
    }
}

enum class ProjectStatus { ACTIVE, PAUSED, ARCHIVED }

enum class VideoStatus { DRAFT, QUEUED, RENDERING, READY, PUBLISHED, FAILED, ARCHIVED }

enum class RenderStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

enum class PublishStatus { DRAFT, SCHEDULED, PUBLISHED, FAILED, WITHDRAWN }

enum class Priority(
    val weight: Int,
) {
    LOW(0),
    NORMAL(1),
    HIGH(2),
    URGENT(3),
    ;

    companion object {
        fun parse(raw: String): Priority? = entries.firstOrNull { it.name.equals(raw, true) }
    }
}

/** Legal transitions; anything not listed is rejected with a hint. */
object StateMachines {
    val video: Map<VideoStatus, Set<VideoStatus>> =
        mapOf(
            VideoStatus.DRAFT to setOf(VideoStatus.QUEUED, VideoStatus.ARCHIVED),
            VideoStatus.QUEUED to setOf(VideoStatus.RENDERING, VideoStatus.DRAFT),
            VideoStatus.RENDERING to setOf(VideoStatus.READY, VideoStatus.FAILED),
            VideoStatus.READY to
                setOf(
                    VideoStatus.PUBLISHED,
                    VideoStatus.QUEUED,
                    VideoStatus.ARCHIVED,
                ),
            VideoStatus.PUBLISHED to setOf(VideoStatus.ARCHIVED),
            VideoStatus.FAILED to
                setOf(
                    VideoStatus.QUEUED,
                    VideoStatus.DRAFT,
                    VideoStatus.ARCHIVED,
                ),
            VideoStatus.ARCHIVED to setOf(VideoStatus.DRAFT),
        )
    val render: Map<RenderStatus, Set<RenderStatus>> =
        mapOf(
            RenderStatus.QUEUED to setOf(RenderStatus.RUNNING, RenderStatus.CANCELLED),
            RenderStatus.RUNNING to
                setOf(
                    RenderStatus.DONE,
                    RenderStatus.FAILED,
                    RenderStatus.CANCELLED,
                ),
            RenderStatus.DONE to emptySet(),
            RenderStatus.FAILED to setOf(RenderStatus.QUEUED),
            RenderStatus.CANCELLED to setOf(RenderStatus.QUEUED),
        )
    val publish: Map<PublishStatus, Set<PublishStatus>> =
        mapOf(
            PublishStatus.DRAFT to setOf(PublishStatus.SCHEDULED, PublishStatus.PUBLISHED),
            PublishStatus.SCHEDULED to
                setOf(
                    PublishStatus.PUBLISHED,
                    PublishStatus.DRAFT,
                    PublishStatus.FAILED,
                ),
            PublishStatus.PUBLISHED to setOf(PublishStatus.WITHDRAWN),
            PublishStatus.FAILED to setOf(PublishStatus.SCHEDULED, PublishStatus.DRAFT),
            PublishStatus.WITHDRAWN to setOf(PublishStatus.DRAFT),
        )

    fun canVideo(
        from: VideoStatus,
        to: VideoStatus,
    ): Boolean = to in (video[from] ?: emptySet())

    fun canRender(
        from: RenderStatus,
        to: RenderStatus,
    ): Boolean = to in (render[from] ?: emptySet())

    fun canPublish(
        from: PublishStatus,
        to: PublishStatus,
    ): Boolean = to in (publish[from] ?: emptySet())

    fun videoHint(from: VideoStatus): String =
        "from ${from.name.lowercase()} you can go to: " +
            (video[from]?.joinToString(", ") { it.name.lowercase() } ?: "nothing")
}

data class Account(
    val id: String,
    val slug: String,
    val name: String,
    val plan: AccountPlan = AccountPlan.FREE,
    val createdAtMs: Long = 0,
    val archived: Boolean = false,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "slug" to slug
            "name" to name
            "plan" to plan.name.lowercase()
            "createdAt" to createdAtMs
            "archived" to archived
            "limits" to
                jsonObj {
                    "projects" to plan.maxProjects
                    "videosPerMonth" to plan.maxVideosPerMonth
                    "renderMinutes" to plan.maxRenderMinutes
                    "members" to plan.maxMembers
                    "storageBytes" to plan.maxStorageBytes
                }
        }
}

data class Member(
    val accountId: String,
    val userId: String,
    val email: String,
    val role: MemberRole,
    val invitedAtMs: Long = 0,
    val accepted: Boolean = true,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "accountId" to accountId
            "userId" to userId
            "email" to email
            "role" to role.name.lowercase()
            "invitedAt" to invitedAtMs
            "accepted" to accepted
        }
}

data class Project(
    val id: String,
    val accountId: String,
    val slug: String,
    val name: String,
    val description: String = "",
    val status: ProjectStatus = ProjectStatus.ACTIVE,
    val defaultPreset: String? = null,
    val tags: List<String> = emptyList(),
    val createdAtMs: Long = 0,
    val updatedAtMs: Long = 0,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "slug" to slug
            "name" to name
            "description" to description
            "status" to status.name.lowercase()
            putIf("defaultPreset", defaultPreset)
            "tags" to jsonArr(tags)
            "createdAt" to createdAtMs
            "updatedAt" to updatedAtMs
        }
}

data class Video(
    val id: String,
    val projectId: String,
    val accountId: String,
    val slug: String,
    val title: String,
    val status: VideoStatus = VideoStatus.DRAFT,
    val preset: String? = null,
    val template: String? = null,
    val durationMs: Long = 45_000,
    val resolution: Resolution = Resolution.REEL,
    val fps: Double = 30.0,
    val caption: String = "",
    val tags: List<String> = emptyList(),
    val version: Int = 1,
    val createdAtMs: Long = 0,
    val updatedAtMs: Long = 0,
) {
    val frameCount: Long get() = (durationMs * fps / 1000.0).toLong()

    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "projectId" to projectId
            "accountId" to accountId
            "slug" to slug
            "title" to title
            "status" to status.name.lowercase()
            putIf("preset", preset)
            putIf("template", template)
            "durationMs" to durationMs
            "duration" to Validate.formatDurationMs(durationMs)
            "resolution" to resolution.toString()
            "aspect" to resolution.aspectLabel()
            "fps" to fps
            "frames" to frameCount
            "caption" to caption
            "tags" to jsonArr(tags)
            "version" to version
            "createdAt" to createdAtMs
            "updatedAt" to updatedAtMs
        }
}

data class VideoVersion(
    val id: String,
    val videoId: String,
    val number: Int,
    val note: String = "",
    val preset: String? = null,
    val durationMs: Long = 0,
    val createdAtMs: Long = 0,
    val contentHash: String = "",
) {
    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "videoId" to videoId
            "number" to number
            "note" to note
            putIf("preset", preset)
            "durationMs" to durationMs
            "createdAt" to createdAtMs
            "contentHash" to contentHash
        }
}

data class Preset(
    val id: String,
    val slug: String,
    val name: String,
    val family: String,
    val description: String = "",
    val builtin: Boolean = true,
    val durationMs: Long = 45_000,
    val resolution: Resolution = Resolution.REEL,
    val params: Map<String, String> = emptyMap(),
    val tags: List<String> = emptyList(),
) {
    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "slug" to slug
            "name" to name
            "family" to family
            "description" to description
            "builtin" to builtin
            "durationMs" to durationMs
            "resolution" to resolution.toString()
            "params" to
                JsonValue.Obj(
                    LinkedHashMap(
                        params.mapValues { JsonValue.Str(it.value) },
                    ),
                )
            "tags" to jsonArr(tags)
        }
}

data class Template(
    val id: String,
    val accountId: String,
    val slug: String,
    val name: String,
    val preset: String,
    val captionPattern: String = "",
    val defaultTags: List<String> = emptyList(),
    val createdAtMs: Long = 0,
) {
    /** Expand `{title}`, `{n}`, `{date}` placeholders deterministically. */
    fun expandCaption(
        title: String,
        number: Int,
        date: String,
    ): String =
        captionPattern
            .replace("{title}", title)
            .replace("{n}", number.toString())
            .replace("{date}", date)

    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "slug" to slug
            "name" to name
            "preset" to preset
            "captionPattern" to captionPattern
            "defaultTags" to jsonArr(defaultTags)
            "createdAt" to createdAtMs
        }
}

enum class AssetKind {
    IMAGE,
    AUDIO,
    FONT,
    VIDEO,
    DATA,
    ;

    companion object {
        fun parse(raw: String): AssetKind? = entries.firstOrNull { it.name.equals(raw, true) }

        fun fromPath(path: String): AssetKind =
            when (
                path.substringAfterLast('.', "").lowercase()
            ) {
                "png", "jpg", "jpeg", "webp", "gif", "svg" -> IMAGE
                "mp3", "wav", "ogg", "flac", "m4a" -> AUDIO
                "ttf", "otf", "woff", "woff2" -> FONT
                "mp4", "mov", "webm", "mkv" -> VIDEO
                else -> DATA
            }
    }
}

data class Asset(
    val id: String,
    val accountId: String,
    val name: String,
    val path: String,
    val kind: AssetKind,
    val sizeBytes: Long = 0,
    val contentHash: String = "",
    val createdAtMs: Long = 0,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "name" to name
            "path" to path
            "kind" to kind.name.lowercase()
            "sizeBytes" to sizeBytes
            "size" to Validate.formatBytes(sizeBytes)
            "contentHash" to contentHash
            "createdAt" to createdAtMs
        }
}

data class RenderJob(
    val id: String,
    val videoId: String,
    val accountId: String,
    val status: RenderStatus = RenderStatus.QUEUED,
    val priority: Priority = Priority.NORMAL,
    val progressFrames: Long = 0,
    val totalFrames: Long = 0,
    val attempt: Int = 1,
    val error: String? = null,
    val outputPath: String? = null,
    val workers: Int = 1,
    val queuedAtMs: Long = 0,
    val startedAtMs: Long? = null,
    val finishedAtMs: Long? = null,
) {
    val fraction: Double
        get() =
            if (totalFrames <= 0) {
                0.0
            } else {
                (progressFrames.toDouble() / totalFrames).coerceIn(0.0, 1.0)
            }
    val isTerminal: Boolean
        get() = status == RenderStatus.DONE || status == RenderStatus.CANCELLED

    fun elapsedMs(nowMs: Long): Long = (finishedAtMs ?: nowMs) - (startedAtMs ?: queuedAtMs)

    fun etaMs(nowMs: Long): Long? {
        val started = startedAtMs ?: return null
        if (progressFrames <= 0 || totalFrames <= progressFrames) return null
        val elapsed = nowMs - started
        if (elapsed <= 0) return null
        val perFrame = elapsed.toDouble() / progressFrames
        return ((totalFrames - progressFrames) * perFrame).toLong()
    }

    fun toJson(nowMs: Long = 0): JsonValue =
        jsonObj {
            "id" to id
            "videoId" to videoId
            "accountId" to accountId
            "status" to status.name.lowercase()
            "priority" to priority.name.lowercase()
            "progressFrames" to progressFrames
            "totalFrames" to totalFrames
            "progress" to fraction
            "attempt" to attempt
            putIf("error", error)
            putIf("outputPath", outputPath)
            "workers" to workers
            "queuedAt" to queuedAtMs
            putIf("startedAt", startedAtMs)
            putIf("finishedAt", finishedAtMs)
            etaMs(nowMs)?.let { put("etaMs", it) }
        }
}

data class ScheduleEntry(
    val id: String,
    val videoId: String,
    val accountId: String,
    val platform: String,
    val date: String,
    val timeMinutes: Int,
    val status: PublishStatus = PublishStatus.SCHEDULED,
    val caption: String = "",
    val createdAtMs: Long = 0,
) {
    /** Absolute ordering key; date is ISO so lexicographic order works. */
    val sortKey: String get() = "$date ${Validate.formatTimeOfDay(timeMinutes)}"

    fun overlaps(
        other: ScheduleEntry,
        windowMinutes: Int = 30,
    ): Boolean =
        platform == other.platform &&
            date == other.date &&
            kotlin.math.abs(timeMinutes - other.timeMinutes) < windowMinutes &&
            status == PublishStatus.SCHEDULED &&
            other.status == PublishStatus.SCHEDULED

    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "videoId" to videoId
            "accountId" to accountId
            "platform" to platform
            "date" to date
            "time" to Validate.formatTimeOfDay(timeMinutes)
            "status" to status.name.lowercase()
            "caption" to caption
            "createdAt" to createdAtMs
        }
}

data class MetricPoint(
    val videoId: String,
    val accountId: String,
    val platform: String,
    val date: String,
    val views: Long = 0,
    val likes: Long = 0,
    val comments: Long = 0,
    val shares: Long = 0,
    val saves: Long = 0,
    val watchSeconds: Long = 0,
) {
    val interactions: Long get() = likes + comments + shares + saves
    val engagementRate: Double
        get() = if (views <= 0) 0.0 else interactions.toDouble() / views

    fun toJson(): JsonValue =
        jsonObj {
            "videoId" to videoId
            "accountId" to accountId
            "platform" to platform
            "date" to date
            "views" to views
            "likes" to likes
            "comments" to comments
            "shares" to shares
            "saves" to saves
            "interactions" to interactions
            "engagementRate" to engagementRate
            "watchSeconds" to watchSeconds
        }
}

data class AuditEntry(
    val id: String,
    val atMs: Long,
    val actor: String,
    val action: String,
    val target: String,
    val detail: String = "",
    val dryRun: Boolean = false,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "id" to id
            "at" to atMs
            "actor" to actor
            "action" to action
            "target" to target
            "detail" to detail
            "dryRun" to dryRun
        }
}

data class QuotaUsage(
    val accountId: String,
    val plan: AccountPlan,
    val projects: Int,
    val videosThisMonth: Int,
    val renderMinutesUsed: Int,
    val members: Int,
    val storageBytes: Long,
) {
    private fun fraction(
        used: Long,
        limit: Long,
    ): Double =
        if (limit == Long.MAX_VALUE || limit <= 0) {
            0.0
        } else {
            (used.toDouble() / limit).coerceIn(0.0, 1.0)
        }

    fun rows(): List<Triple<String, Double, String>> =
        listOf(
            Triple(
                "projects",
                fraction(projects.toLong(), plan.maxProjects.toLong()),
                "$projects / ${plan.maxProjects}",
            ),
            Triple(
                "videos/month",
                fraction(videosThisMonth.toLong(), plan.maxVideosPerMonth.toLong()),
                "$videosThisMonth / ${plan.maxVideosPerMonth}",
            ),
            Triple(
                "render minutes",
                fraction(renderMinutesUsed.toLong(), plan.maxRenderMinutes.toLong()),
                "$renderMinutesUsed / ${plan.maxRenderMinutes}",
            ),
            Triple(
                "members",
                fraction(members.toLong(), plan.maxMembers.toLong()),
                "$members / ${plan.maxMembers}",
            ),
            Triple(
                "storage",
                fraction(storageBytes, plan.maxStorageBytes),
                "${Validate.formatBytes(storageBytes)} / ${Validate.formatBytes(plan.maxStorageBytes)}",
            ),
        )

    fun exceeded(): List<String> = rows().filter { it.second >= 1.0 }.map { it.first }

    fun toJson(): JsonValue =
        jsonObj {
            "accountId" to accountId
            "plan" to plan.name.lowercase()
            "projects" to projects
            "videosThisMonth" to videosThisMonth
            "renderMinutesUsed" to renderMinutesUsed
            "members" to members
            "storageBytes" to storageBytes
            "exceeded" to jsonArr(exceeded())
        }
}

/** Caption rules per platform, checked before scheduling/publishing. */
object CaptionRules {
    data class Rule(
        val maxLength: Int,
        val maxHashtags: Int,
        val maxMentions: Int,
    )

    val rules: Map<String, Rule> =
        mapOf(
            "instagram" to Rule(2200, 30, 20),
            "threads" to Rule(500, 10, 10),
            "tiktok" to Rule(2200, 100, 20),
            "youtube" to Rule(5000, 15, 20),
            "x" to Rule(280, 10, 10),
        )

    fun platforms(): List<String> = rules.keys.sorted()

    fun hashtags(caption: String): List<String> = Regex("""#([A-Za-z0-9_]+)""").findAll(caption).map { it.groupValues[1] }.toList()

    fun mentions(caption: String): List<String> = Regex("""@([A-Za-z0-9_.]+)""").findAll(caption).map { it.groupValues[1] }.toList()

    fun validate(
        platform: String,
        caption: String,
    ): List<String> {
        val rule =
            rules[platform.lowercase()]
                ?: return listOf(
                    "unknown platform '$platform' " +
                        "(known: ${platforms().joinToString(", ")})",
                )
        val problems = mutableListOf<String>()
        if (caption.length > rule.maxLength) {
            problems.add("caption is ${caption.length} chars; $platform allows ${rule.maxLength}")
        }
        val tags = hashtags(caption)
        if (tags.size > rule.maxHashtags) {
            problems.add("${tags.size} hashtags; $platform allows ${rule.maxHashtags}")
        }
        val dupes = tags.groupBy { it.lowercase() }.filter { it.value.size > 1 }.keys
        if (dupes.isNotEmpty()) {
            problems.add("duplicate hashtags: ${dupes.joinToString(", ") { "#$it" }}")
        }
        val ms = mentions(caption)
        if (ms.size > rule.maxMentions) {
            problems.add("${ms.size} mentions; $platform allows ${rule.maxMentions}")
        }
        return problems
    }

    /** Trim a caption to a platform limit at a word boundary, keeping hashtags. */
    fun fit(
        platform: String,
        caption: String,
    ): String {
        val rule = rules[platform.lowercase()] ?: return caption
        if (caption.length <= rule.maxLength) return caption
        val tags =
            hashtags(caption)
                .take(rule.maxHashtags)
                .joinToString(" ") { "#$it" }
        val body =
            caption
                .replace(Regex("""#[A-Za-z0-9_]+"""), "")
                .trim()
                .replace(Regex("""\s+"""), " ")
        val budget = rule.maxLength - tags.length - if (tags.isEmpty()) 0 else 1
        val cut =
            if (body.length <= budget) {
                body
            } else {
                body
                    .substring(0, maxOf(0, budget - 1))
                    .substringBeforeLast(' ', body.substring(0, maxOf(0, budget - 1))) + "…"
            }
        return if (tags.isEmpty()) cut else "$cut $tags"
    }
}
