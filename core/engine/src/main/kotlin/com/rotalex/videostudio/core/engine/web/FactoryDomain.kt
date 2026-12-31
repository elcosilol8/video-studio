package com.rotalex.videostudio.core.engine.web

/** Factory domain as the web API sees it (#90). These are wire DTOs + repository
 *  seams, not the engine's internal model: the real factory package (#88/#89)
 *  implements [FactoryRepository]; [InMemoryFactoryRepository] is the tested fake. */

enum class PlanTier(
    val maxProjects: Int,
    val maxMembers: Int,
    val renderMinutesPerMonth: Long,
    val storageBytes: Long,
    val maxConcurrentRenders: Int,
) {
    FREE(3, 1, 30, 1L shl 30, 1),
    CREATOR(25, 3, 600, 50L shl 30, 2),
    STUDIO(200, 15, 6000, 500L shl 30, 6),
    ENTERPRISE(
        Int.MAX_VALUE,
        Int.MAX_VALUE,
        Long.MAX_VALUE / 2,
        Long.MAX_VALUE / 2,
        32,
    ),
    ;

    companion object {
        fun parse(s: String?) = entries.firstOrNull { it.name.equals(s, true) }
    }
}

data class AccountDto(
    val id: String,
    val slug: String,
    val name: String,
    val plan: PlanTier,
    val createdAtMs: Long,
    val ownerId: String,
    val storageUsedBytes: Long = 0,
    val renderMinutesUsed: Long = 0,
    val suspended: Boolean = false,
) {
    fun toJson(role: Role? = null) =
        jsonObj {
            "id" to id
            "slug" to slug
            "name" to name
            "plan" to plan.name.lowercase()
            "createdAt" to createdAtMs
            "ownerId" to ownerId
            "storageUsedBytes" to storageUsedBytes
            "storageLimitBytes" to plan.storageBytes
            "renderMinutesUsed" to renderMinutesUsed
            "renderMinutesLimit" to plan.renderMinutesPerMonth
            "suspended" to suspended
            putIf("role", role?.let { JsonString(it.name.lowercase()) })
        }
}

data class UserDto(
    val id: String,
    val email: String,
    val displayName: String,
    val createdAtMs: Long,
    val emailVerified: Boolean = false,
    val locale: String = "es",
    val timezone: String = "America/Argentina/Buenos_Aires",
) {
    fun toJson() =
        jsonObj {
            "id" to id
            "email" to email
            "displayName" to displayName
            "createdAt" to createdAtMs
            "emailVerified" to emailVerified
            "locale" to locale
            "timezone" to timezone
        }
}

data class MemberDto(
    val accountId: String,
    val userId: String,
    val email: String,
    val displayName: String,
    val role: Role,
    val joinedAtMs: Long,
) {
    fun toJson() =
        jsonObj {
            "accountId" to accountId
            "userId" to userId
            "email" to email
            "displayName" to displayName
            "role" to role.name.lowercase()
            "joinedAt" to joinedAtMs
        }
}

enum class ProjectStatus { ACTIVE, ARCHIVED, TRASHED }

data class ProjectDto(
    val id: String,
    val accountId: String,
    val name: String,
    val slug: String,
    val description: String = "",
    val status: ProjectStatus = ProjectStatus.ACTIVE,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val videoCount: Int = 0,
    val coverAssetId: String? = null,
    val tags: List<String> = emptyList(),
    val version: Long = 1,
) {
    val etag get() = "\"proj-$id-v$version\""

    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "name" to name
            "slug" to slug
            "description" to description
            "status" to status.name.lowercase()
            "createdAt" to createdAtMs
            "updatedAt" to updatedAtMs
            "videoCount" to videoCount
            putIf("coverAssetId", coverAssetId?.let { JsonString(it) })
            "tags" to tags.toJsonArray()
            "version" to version
        }
}

enum class VideoStatus { DRAFT, READY, RENDERING, RENDERED, FAILED, PUBLISHED, ARCHIVED }

data class VideoDto(
    val id: String,
    val accountId: String,
    val projectId: String,
    val title: String,
    val status: VideoStatus = VideoStatus.DRAFT,
    val width: Int = 1080,
    val height: Int = 1920,
    val fps: Int = 30,
    val durationMs: Long = 0,
    val presetId: String? = null,
    val templateId: String? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val version: Long = 1,
    val document: JsonObject = JsonObject(linkedMapOf()),
    val thumbnailAssetId: String? = null,
    val caption: String = "",
    val hashtags: List<String> = emptyList(),
) {
    val etag get() = "\"vid-$id-v$version\""
    val aspectRatio get() = if (height == 0) 0.0 else width.toDouble() / height

    fun toJson(includeDocument: Boolean = false) =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "projectId" to projectId
            "title" to title
            "status" to status.name.lowercase()
            "width" to width
            "height" to height
            "fps" to fps
            "durationMs" to durationMs
            putIf("presetId", presetId?.let { JsonString(it) })
            putIf("templateId", templateId?.let { JsonString(it) })
            "createdAt" to createdAtMs
            "updatedAt" to updatedAtMs
            "version" to version
            putIf("thumbnailAssetId", thumbnailAssetId?.let { JsonString(it) })
            "caption" to caption
            "hashtags" to hashtags.toJsonArray()
            if (includeDocument) "document" to document
        }
}

data class VideoVersionDto(
    val id: String,
    val videoId: String,
    val number: Long,
    val createdAtMs: Long,
    val authorId: String,
    val note: String = "",
    val documentHash: String,
) {
    fun toJson() =
        jsonObj {
            "id" to id
            "videoId" to videoId
            "number" to number
            "createdAt" to createdAtMs
            "authorId" to authorId
            "note" to note
            "documentHash" to documentHash
        }
}

enum class AssetKind { IMAGE, VIDEO, AUDIO, FONT, SUBTITLE, OTHER }

data class AssetDto(
    val id: String,
    val accountId: String,
    val name: String,
    val kind: AssetKind,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val createdAtMs: Long,
    val folder: String = "",
    val tags: List<String> = emptyList(),
) {
    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "name" to name
            "kind" to kind.name.lowercase()
            "mimeType" to mimeType
            "sizeBytes" to sizeBytes
            "sha256" to sha256
            putIf("width", width?.let { JsonNumber.of(it) })
            putIf("height", height?.let { JsonNumber.of(it) })
            putIf("durationMs", durationMs?.let { JsonNumber.of(it) })
            "createdAt" to createdAtMs
            "folder" to folder
            "tags" to tags.toJsonArray()
        }

    companion object {
        fun kindForMime(mime: String): AssetKind =
            when {
                mime.startsWith("image/") -> AssetKind.IMAGE
                mime.startsWith("video/") -> AssetKind.VIDEO
                mime.startsWith("audio/") -> AssetKind.AUDIO
                mime.startsWith("font/") || mime.contains("font") -> AssetKind.FONT
                mime.contains("subrip") || mime == "text/vtt" -> AssetKind.SUBTITLE
                else -> AssetKind.OTHER
            }
    }
}

data class TemplateDto(
    val id: String,
    val accountId: String?,
    val name: String,
    val description: String = "",
    val category: String = "general",
    val width: Int = 1080,
    val height: Int = 1920,
    val document: JsonObject = JsonObject(linkedMapOf()),
    val createdAtMs: Long,
    val builtin: Boolean = false,
) {
    fun toJson(includeDocument: Boolean = false) =
        jsonObj {
            "id" to id
            putIf("accountId", accountId?.let { JsonString(it) })
            "name" to name
            "description" to description
            "category" to category
            "width" to width
            "height" to height
            "createdAt" to createdAtMs
            "builtin" to builtin
            if (includeDocument) "document" to document
        }
}

data class PresetDto(
    val id: String,
    val accountId: String?,
    val name: String,
    val family: String,
    val description: String = "",
    val params: JsonObject = JsonObject(linkedMapOf()),
    val createdAtMs: Long,
    val builtin: Boolean = false,
) {
    fun toJson() =
        jsonObj {
            "id" to id
            putIf("accountId", accountId?.let { JsonString(it) })
            "name" to name
            "family" to family
            "description" to description
            "params" to params
            "createdAt" to createdAtMs
            "builtin" to builtin
        }
}

enum class RenderStatus { QUEUED, PREPARING, RENDERING, ENCODING, UPLOADING, DONE, FAILED, CANCELLED }

data class RenderJobDto(
    val id: String,
    val accountId: String,
    val videoId: String,
    val status: RenderStatus,
    val priority: Int = 0,
    val width: Int,
    val height: Int,
    val fps: Int,
    val format: String = "mp4",
    val framesTotal: Long = 0,
    val framesDone: Long = 0,
    val createdAtMs: Long,
    val startedAtMs: Long? = null,
    val finishedAtMs: Long? = null,
    val outputAssetId: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val attempts: Int = 0,
    val requestedBy: String = "",
) {
    val isTerminal get() = status in setOf(RenderStatus.DONE, RenderStatus.FAILED, RenderStatus.CANCELLED)
    val fraction get() =
        if (framesTotal <= 0) {
            0.0
        } else {
            (framesDone.toDouble() / framesTotal).coerceIn(0.0, 1.0)
        }

    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "videoId" to videoId
            "status" to status.name.lowercase()
            "priority" to priority
            "width" to width
            "height" to height
            "fps" to fps
            "format" to format
            "framesTotal" to framesTotal
            "framesDone" to framesDone
            "fraction" to fraction
            "createdAt" to createdAtMs
            putIf("startedAt", startedAtMs?.let { JsonNumber.of(it) })
            putIf("finishedAt", finishedAtMs?.let { JsonNumber.of(it) })
            putIf("outputAssetId", outputAssetId?.let { JsonString(it) })
            putIf("errorCode", errorCode?.let { JsonString(it) })
            putIf("errorMessage", errorMessage?.let { JsonString(it) })
            "attempts" to attempts
            "requestedBy" to requestedBy
        }

    fun progress(
        atMs: Long,
        etaMs: Long? = null,
    ) = RenderProgress(
        id,
        ProgressPhase.valueOf(status.name),
        framesDone,
        framesTotal,
        etaMs = etaMs,
        errorCode = errorCode,
        atMs = atMs,
    )
}

data class AuditEntryDto(
    val id: String,
    val accountId: String,
    val actorId: String,
    val action: String,
    val targetType: String,
    val targetId: String,
    val atMs: Long,
    val detail: String = "",
) {
    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "actorId" to actorId
            "action" to action
            "targetType" to targetType
            "targetId" to targetId
            "at" to atMs
            "detail" to detail
        }
}

data class InviteDto(
    val id: String,
    val accountId: String,
    val email: String,
    val role: Role,
    val invitedBy: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val acceptedAtMs: Long? = null,
) {
    fun isPending(nowMs: Long) = acceptedAtMs == null && nowMs < expiresAtMs

    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "email" to email
            "role" to role.name.lowercase()
            "invitedBy" to invitedBy
            "createdAt" to createdAtMs
            "expiresAt" to expiresAtMs
            putIf("acceptedAt", acceptedAtMs?.let { JsonNumber.of(it) })
        }
}

interface FactoryRepository {
    fun userById(id: String): UserDto?

    fun userByEmail(email: String): UserDto?

    fun createUser(
        user: UserDto,
        passwordRecord: String,
    ): UserDto

    fun passwordRecord(userId: String): String?

    fun updatePassword(
        userId: String,
        record: String,
    )

    fun accountById(id: String): AccountDto?

    fun accountBySlug(slug: String): AccountDto?

    fun createAccount(account: AccountDto): AccountDto

    fun updateAccount(account: AccountDto): AccountDto

    fun membershipsOf(userId: String): List<Membership>

    fun membersOf(accountId: String): List<MemberDto>

    fun addMember(member: MemberDto)

    fun removeMember(
        accountId: String,
        userId: String,
    ): Boolean

    fun projectsOf(accountId: String): List<ProjectDto>

    fun projectById(id: String): ProjectDto?

    fun saveProject(project: ProjectDto): ProjectDto

    fun deleteProject(id: String): Boolean

    fun videosOf(projectId: String): List<VideoDto>

    fun videoById(id: String): VideoDto?

    fun saveVideo(video: VideoDto): VideoDto

    fun deleteVideo(id: String): Boolean

    fun versionsOf(videoId: String): List<VideoVersionDto>

    fun addVersion(version: VideoVersionDto)

    fun assetsOf(accountId: String): List<AssetDto>

    fun assetById(id: String): AssetDto?

    fun saveAsset(asset: AssetDto): AssetDto

    fun deleteAsset(id: String): Boolean

    fun templatesOf(accountId: String): List<TemplateDto>

    fun templateById(id: String): TemplateDto?

    fun saveTemplate(template: TemplateDto): TemplateDto

    fun deleteTemplate(id: String): Boolean

    fun presetsOf(accountId: String): List<PresetDto>

    fun presetById(id: String): PresetDto?

    fun savePreset(preset: PresetDto): PresetDto

    fun deletePreset(id: String): Boolean

    fun jobsOf(accountId: String): List<RenderJobDto>

    fun jobById(id: String): RenderJobDto?

    fun saveJob(job: RenderJobDto): RenderJobDto

    fun auditOf(accountId: String): List<AuditEntryDto>

    fun addAudit(entry: AuditEntryDto)

    fun invitesOf(accountId: String): List<InviteDto>

    fun inviteById(id: String): InviteDto?

    fun saveInvite(invite: InviteDto): InviteDto

    fun deleteInvite(id: String): Boolean
}

/** Tested in-memory fake. Also the reference for uniqueness/ordering semantics. */
class InMemoryFactoryRepository : FactoryRepository {
    private val users = LinkedHashMap<String, UserDto>()
    private val passwords = mutableMapOf<String, String>()
    private val accounts = LinkedHashMap<String, AccountDto>()
    private val members = mutableListOf<MemberDto>()
    private val projects = LinkedHashMap<String, ProjectDto>()
    private val videos = LinkedHashMap<String, VideoDto>()
    private val versions = mutableListOf<VideoVersionDto>()
    private val assets = LinkedHashMap<String, AssetDto>()
    private val templates = LinkedHashMap<String, TemplateDto>()
    private val presets = LinkedHashMap<String, PresetDto>()
    private val jobs = LinkedHashMap<String, RenderJobDto>()
    private val audit = mutableListOf<AuditEntryDto>()
    private val invites = LinkedHashMap<String, InviteDto>()

    override fun userById(id: String) = users[id]

    override fun userByEmail(email: String) = users.values.firstOrNull { it.email.equals(email, true) }

    override fun createUser(
        user: UserDto,
        passwordRecord: String,
    ): UserDto {
        if (userByEmail(user.email) != null) {
            throw Problems.conflict("email already registered", "email-taken")
        }
        users[user.id] = user
        passwords[user.id] = passwordRecord
        return user
    }

    override fun passwordRecord(userId: String) = passwords[userId]

    override fun updatePassword(
        userId: String,
        record: String,
    ) {
        passwords[userId] = record
    }

    override fun accountById(id: String) = accounts[id]

    override fun accountBySlug(slug: String) = accounts.values.firstOrNull { it.slug.equals(slug, true) }

    override fun createAccount(account: AccountDto): AccountDto {
        if (accountBySlug(account.slug) != null) {
            throw Problems.conflict("slug already taken", "slug-taken")
        }
        accounts[account.id] = account
        return account
    }

    override fun updateAccount(account: AccountDto): AccountDto {
        accounts[account.id] = account
        return account
    }

    override fun membershipsOf(userId: String) = members.filter { it.userId == userId }.map { Membership(it.accountId, it.role) }

    override fun membersOf(accountId: String) = members.filter { it.accountId == accountId }

    override fun addMember(member: MemberDto) {
        members.removeAll { it.accountId == member.accountId && it.userId == member.userId }
        members += member
    }

    override fun removeMember(
        accountId: String,
        userId: String,
    ) = members.removeAll { it.accountId == accountId && it.userId == userId }

    override fun projectsOf(accountId: String) =
        projects.values
            .filter { it.accountId == accountId }
            .map { it.copy(videoCount = videos.values.count { v -> v.projectId == it.id }) }

    override fun projectById(id: String) =
        projects[id]?.let {
            it.copy(videoCount = videos.values.count { v -> v.projectId == it.id })
        }

    override fun saveProject(project: ProjectDto): ProjectDto {
        val clash =
            projects.values.firstOrNull {
                it.accountId == project.accountId &&
                    it.slug == project.slug &&
                    it.id != project.id &&
                    it.status != ProjectStatus.TRASHED
            }
        if (clash != null) throw Problems.conflict("project slug already used", "slug-taken")
        projects[project.id] = project
        return project
    }

    override fun deleteProject(id: String) = projects.remove(id) != null

    override fun videosOf(projectId: String) = videos.values.filter { it.projectId == projectId }

    override fun videoById(id: String) = videos[id]

    override fun saveVideo(video: VideoDto): VideoDto {
        videos[video.id] = video
        return video
    }

    override fun deleteVideo(id: String) = videos.remove(id) != null

    override fun versionsOf(videoId: String) = versions.filter { it.videoId == videoId }.sortedByDescending { it.number }

    override fun addVersion(version: VideoVersionDto) {
        versions += version
    }

    override fun assetsOf(accountId: String) = assets.values.filter { it.accountId == accountId }

    override fun assetById(id: String) = assets[id]

    override fun saveAsset(asset: AssetDto): AssetDto {
        assets[asset.id] = asset
        return asset
    }

    override fun deleteAsset(id: String) = assets.remove(id) != null

    override fun templatesOf(accountId: String) = templates.values.filter { it.accountId == null || it.accountId == accountId }

    override fun templateById(id: String) = templates[id]

    override fun saveTemplate(template: TemplateDto): TemplateDto {
        templates[template.id] = template
        return template
    }

    override fun deleteTemplate(id: String) = templates.remove(id) != null

    override fun presetsOf(accountId: String) = presets.values.filter { it.accountId == null || it.accountId == accountId }

    override fun presetById(id: String) = presets[id]

    override fun savePreset(preset: PresetDto): PresetDto {
        presets[preset.id] = preset
        return preset
    }

    override fun deletePreset(id: String) = presets.remove(id) != null

    override fun jobsOf(accountId: String) = jobs.values.filter { it.accountId == accountId }

    override fun jobById(id: String) = jobs[id]

    override fun saveJob(job: RenderJobDto): RenderJobDto {
        jobs[job.id] = job
        return job
    }

    override fun auditOf(accountId: String) = audit.filter { it.accountId == accountId }.sortedByDescending { it.atMs }

    override fun addAudit(entry: AuditEntryDto) {
        audit += entry
    }

    override fun invitesOf(accountId: String) = invites.values.filter { it.accountId == accountId }

    override fun inviteById(id: String) = invites[id]

    override fun saveInvite(invite: InviteDto): InviteDto {
        invites[invite.id] = invite
        return invite
    }

    override fun deleteInvite(id: String) = invites.remove(id) != null

    fun seedBuiltinTemplate(template: TemplateDto) {
        templates[template.id] = template
    }

    fun seedBuiltinPreset(preset: PresetDto) {
        presets[preset.id] = preset
    }
}

/** Sorting/filtering/search shared by list endpoints. */
object ListQuery {
    data class Spec(
        val sort: String,
        val descending: Boolean,
        val search: String?,
        val filters: Map<String, String>,
    )

    fun parse(
        query: QueryParams,
        allowedSorts: Set<String>,
        defaultSort: String = "createdAt",
        allowedFilters: Set<String> = emptySet(),
    ): Spec {
        val rawSort = query["sort"] ?: defaultSort
        val descending = rawSort.startsWith("-")
        val sort = rawSort.trimStart('-', '+')
        if (sort !in allowedSorts) {
            throw Problems.validation(
                "sort",
                "one-of",
                "sort must be one of ${allowedSorts.sorted().joinToString(", ")}",
            )
        }
        val filters = allowedFilters.mapNotNull { f -> query[f]?.let { f to it } }.toMap()
        return Spec(sort, descending, query["q"]?.trim()?.lowercase()?.ifEmpty { null }, filters)
    }

    fun <T> apply(
        items: List<T>,
        spec: Spec,
        key: (T, String) -> Comparable<*>?,
        searchable: (T) -> String,
        filterValue: (T, String) -> String?,
    ): List<T> {
        var out = items
        spec.search?.let { q -> out = out.filter { searchable(it).lowercase().contains(q) } }
        for ((f, v) in spec.filters) out = out.filter { filterValue(it, f)?.equals(v, true) == true }
        val comparator =
            Comparator<T> { a, b ->
                val ka = key(a, spec.sort)
                val kb = key(b, spec.sort)

                @Suppress("UNCHECKED_CAST")
                val c =
                    when {
                        ka == null && kb == null -> 0
                        ka == null -> -1
                        kb == null -> 1
                        else -> (ka as Comparable<Any>).compareTo(kb)
                    }
                if (spec.descending) -c else c
            }
        return out.sortedWith(comparator)
    }

    /** Page a sorted list by cursor over (sortValue,id); stable under inserts before cursor. */
    fun <T> page(
        sorted: List<T>,
        query: QueryParams,
        spec: Spec,
        secret: String,
        sortValue: (T) -> String,
        id: (T) -> String,
    ): Page<T> {
        val limit = Pagination.limit(query)
        val sortKey = (if (spec.descending) "-" else "") + spec.sort
        var startAfter = -1
        query["cursor"]?.let { cursor ->
            val decoded =
                Cursors.decode(cursor, sortKey, secret)
                    ?: throw Problems.validation("cursor", "invalid", "cursor is invalid or for another sort")
            startAfter = sorted.indexOfFirst { id(it) == decoded.lastId }
            if (startAfter < 0) {
                // Cursor item deleted: resume at first item strictly after its sort value.
                startAfter =
                    sorted.indexOfLast {
                        val cmp = sortValue(it).compareTo(decoded.lastValue)
                        if (spec.descending) cmp > 0 else cmp < 0
                    }
            }
        }
        return Pagination.slice(sorted, limit, startAfter) {
            Cursors.encode(sortKey, sortValue(it), id(it), secret)
        }
    }
}

object Slugs {
    fun fromName(name: String): String {
        val normalized =
            java.text.Normalizer
                .normalize(name, java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
        return normalized
            .ifEmpty { "untitled" }
            .take(64)
            .trim('-')
            .ifEmpty { "untitled" }
    }

    fun unique(
        base: String,
        taken: (String) -> Boolean,
    ): String {
        if (!taken(base)) return base
        var n = 2
        while (taken("$base-$n")) n++
        return "$base-$n"
    }
}
