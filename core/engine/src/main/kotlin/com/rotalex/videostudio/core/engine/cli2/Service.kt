package com.rotalex.videostudio.core.engine.cli2

/**
 * The factory boundary for the CLI. [FactoryService] is what a real
 * backend (local engine, HTTP API, MCP bridge) implements;
 * [InMemoryFactory] is a complete, deterministic implementation used by
 * tests, `vs demo`, dry-run planning and offline TUI sessions. It is a
 * real store with quotas, permissions, state machines and an audit log —
 * not a stub returning canned answers.
 */
sealed class ServiceResult<out T> {
    data class Ok<T>(
        val value: T,
    ) : ServiceResult<T>()

    data class Err(
        val error: CliError,
    ) : ServiceResult<Nothing>()

    fun <R> map(f: (T) -> R): ServiceResult<R> =
        when (this) {
            is Ok -> Ok(f(value))
            is Err -> this
        }

    fun valueOrNull(): T? = (this as? Ok)?.value

    fun errorOrNull(): CliError? = (this as? Err)?.error
}

fun <T> ok(value: T): ServiceResult<T> = ServiceResult.Ok(value)

fun err(
    code: String,
    message: String,
    hint: String? = null,
    exit: ExitCode = ExitCode.VALIDATION,
): ServiceResult.Err = ServiceResult.Err(CliError(code, message, hint, exit))

interface FactoryService {
    fun listAccounts(): ServiceResult<List<Account>>

    fun getAccount(ref: String): ServiceResult<Account>

    fun createAccount(
        slug: String,
        name: String,
        plan: AccountPlan,
    ): ServiceResult<Account>

    fun updateAccount(
        ref: String,
        name: String?,
        plan: AccountPlan?,
    ): ServiceResult<Account>

    fun archiveAccount(ref: String): ServiceResult<Account>

    fun listMembers(accountRef: String): ServiceResult<List<Member>>

    fun inviteMember(
        accountRef: String,
        email: String,
        role: MemberRole,
    ): ServiceResult<Member>

    fun removeMember(
        accountRef: String,
        email: String,
    ): ServiceResult<Member>

    fun quota(accountRef: String): ServiceResult<QuotaUsage>

    fun listProjects(accountRef: String): ServiceResult<List<Project>>

    fun getProject(ref: String): ServiceResult<Project>

    fun createProject(
        accountRef: String,
        slug: String,
        name: String,
        description: String,
        tags: List<String>,
    ): ServiceResult<Project>

    fun updateProject(
        ref: String,
        name: String?,
        description: String?,
        status: ProjectStatus?,
        defaultPreset: String?,
        tags: List<String>?,
    ): ServiceResult<Project>

    fun archiveProject(ref: String): ServiceResult<Project>

    fun duplicateProject(
        ref: String,
        newSlug: String,
    ): ServiceResult<Project>

    fun listVideos(
        projectRef: String? = null,
        accountRef: String? = null,
    ): ServiceResult<List<Video>>

    fun getVideo(ref: String): ServiceResult<Video>

    fun createVideo(
        projectRef: String,
        slug: String,
        title: String,
        preset: String?,
        template: String?,
        durationMs: Long,
        resolution: Resolution,
        fps: Double,
        caption: String,
        tags: List<String>,
    ): ServiceResult<Video>

    fun updateVideo(
        ref: String,
        title: String?,
        caption: String?,
        tags: List<String>?,
        preset: String?,
    ): ServiceResult<Video>

    fun transitionVideo(
        ref: String,
        to: VideoStatus,
    ): ServiceResult<Video>

    fun duplicateVideo(
        ref: String,
        newSlug: String,
    ): ServiceResult<Video>

    fun listVersions(videoRef: String): ServiceResult<List<VideoVersion>>

    fun snapshotVersion(
        videoRef: String,
        note: String,
    ): ServiceResult<VideoVersion>

    fun listPresets(): ServiceResult<List<Preset>>

    fun getPreset(ref: String): ServiceResult<Preset>

    fun createPreset(
        accountRef: String,
        slug: String,
        name: String,
        family: String,
        baseSlug: String?,
        params: Map<String, String>,
    ): ServiceResult<Preset>

    fun listTemplates(accountRef: String): ServiceResult<List<Template>>

    fun createTemplate(
        accountRef: String,
        slug: String,
        name: String,
        preset: String,
        captionPattern: String,
        tags: List<String>,
    ): ServiceResult<Template>

    fun listAssets(accountRef: String): ServiceResult<List<Asset>>

    fun addAsset(
        accountRef: String,
        path: String,
        sizeBytes: Long,
    ): ServiceResult<Asset>

    fun removeAsset(ref: String): ServiceResult<Asset>

    fun enqueueRender(
        videoRef: String,
        priority: Priority,
        workers: Int,
    ): ServiceResult<RenderJob>

    fun listRenders(accountRef: String? = null): ServiceResult<List<RenderJob>>

    fun getRender(ref: String): ServiceResult<RenderJob>

    fun cancelRender(ref: String): ServiceResult<RenderJob>

    fun retryRender(ref: String): ServiceResult<RenderJob>

    /** Advance running jobs by [frames]; start queued jobs up to [maxConcurrent]. */
    fun tickRenders(
        frames: Long,
        maxConcurrent: Int,
    ): ServiceResult<List<RenderJob>>

    fun schedule(
        videoRef: String,
        platform: String,
        date: String,
        timeMinutes: Int,
        caption: String,
    ): ServiceResult<ScheduleEntry>

    fun listSchedule(accountRef: String): ServiceResult<List<ScheduleEntry>>

    fun cancelSchedule(ref: String): ServiceResult<ScheduleEntry>

    fun publishNow(
        videoRef: String,
        platform: String,
        caption: String,
    ): ServiceResult<ScheduleEntry>

    fun recordMetrics(point: MetricPoint): ServiceResult<MetricPoint>

    fun listMetrics(
        accountRef: String,
        videoRef: String? = null,
    ): ServiceResult<List<MetricPoint>>

    fun auditLog(limit: Int = 100): ServiceResult<List<AuditEntry>>

    fun cacheStats(): ServiceResult<JsonValue>

    fun clearCache(olderThanMs: Long?): ServiceResult<JsonValue>
}

class InMemoryFactory(
    seed: Long = 42,
    private val clock: () -> Long = { 0L },
    val actor: String = "cli",
    val actorRole: MemberRole = MemberRole.OWNER,
) : FactoryService {
    private val rng = SeededRng(seed)
    private val accounts = LinkedHashMap<String, Account>()
    private val members = mutableListOf<Member>()
    private val projects = LinkedHashMap<String, Project>()
    private val videos = LinkedHashMap<String, Video>()
    private val versions = mutableListOf<VideoVersion>()
    private val presets = LinkedHashMap<String, Preset>()
    private val templates = LinkedHashMap<String, Template>()
    private val assets = LinkedHashMap<String, Asset>()
    private val renders = LinkedHashMap<String, RenderJob>()
    private val schedule = LinkedHashMap<String, ScheduleEntry>()
    private val metrics = mutableListOf<MetricPoint>()
    private val audit = mutableListOf<AuditEntry>()
    private var cacheBytes: Long = 0
    private var cacheEntries: Int = 0

    init {
        seedBuiltinPresets()
    }

    private fun now(): Long = clock()

    private fun log(
        action: String,
        target: String,
        detail: String = "",
    ) {
        audit.add(AuditEntry(rng.id("aud"), now(), actor, action, target, detail))
    }

    private fun requireMutate(): ServiceResult.Err? =
        if (actorRole.canMutate()) {
            null
        } else {
            err(
                "permission-denied",
                "role ${actorRole.name.lowercase()} cannot mutate state",
                "ask an account owner for editor access",
                ExitCode.PERMISSION,
            )
        }

    private fun requireAdmin(): ServiceResult.Err? =
        if (actorRole.canAdmin()) {
            null
        } else {
            err(
                "permission-denied",
                "only the account owner can do this",
                null,
                ExitCode.PERMISSION,
            )
        }

    private fun findAccount(ref: String): Account? = accounts[ref] ?: accounts.values.firstOrNull { it.slug == ref }

    private fun findProject(ref: String): Project? = projects[ref] ?: projects.values.firstOrNull { it.slug == ref }

    private fun findVideo(ref: String): Video? = videos[ref] ?: videos.values.firstOrNull { it.slug == ref }

    private fun findPreset(ref: String): Preset? = presets[ref] ?: presets.values.firstOrNull { it.slug == ref }

    private fun notFound(
        kind: String,
        ref: String,
        known: Collection<String>,
    ): ServiceResult.Err {
        val near = TextUtil.suggest(ref, known)
        return err(
            "not-found",
            "$kind '$ref' not found",
            if (near.isNotEmpty()) {
                "did you mean: ${near.joinToString(", ")}?"
            } else {
                "list them with the matching list command"
            },
            ExitCode.NOT_FOUND,
        )
    }

    // ---- accounts ----
    override fun listAccounts(): ServiceResult<List<Account>> = ok(accounts.values.sortedBy { it.slug })

    override fun getAccount(ref: String): ServiceResult<Account> =
        findAccount(ref)?.let { ok(it) }
            ?: notFound("account", ref, accounts.values.map { it.slug })

    override fun createAccount(
        slug: String,
        name: String,
        plan: AccountPlan,
    ): ServiceResult<Account> {
        requireMutate()?.let { return it }
        if (!Validate.isSlug(slug)) {
            return err("invalid-slug", "account slug '$slug' must be lowercase-words")
        }
        if (accounts.values.any { it.slug == slug }) {
            return err(
                "conflict",
                "account slug '$slug' already exists",
                null,
                ExitCode.CONFLICT,
            )
        }
        val account = Account(rng.id("acc"), slug, name.ifBlank { slug }, plan, now())
        accounts[account.id] = account
        members.add(Member(account.id, actor, "$actor@local", MemberRole.OWNER, now()))
        log("account.create", account.id, slug)
        return ok(account)
    }

    override fun updateAccount(
        ref: String,
        name: String?,
        plan: AccountPlan?,
    ): ServiceResult<Account> {
        requireAdmin()?.let { return it }
        val account =
            findAccount(ref)
                ?: return notFound("account", ref, accounts.values.map { it.slug })
        val updated =
            account.copy(
                name = name ?: account.name,
                plan = plan ?: account.plan,
            )
        accounts[account.id] = updated
        log("account.update", account.id)
        return ok(updated)
    }

    override fun archiveAccount(ref: String): ServiceResult<Account> {
        requireAdmin()?.let { return it }
        val account =
            findAccount(ref)
                ?: return notFound("account", ref, accounts.values.map { it.slug })
        val active =
            projects.values.count {
                it.accountId == account.id && it.status == ProjectStatus.ACTIVE
            }
        if (active > 0) {
            return err(
                "conflict",
                "account has $active active project(s)",
                "archive the projects first",
                ExitCode.CONFLICT,
            )
        }
        val updated = account.copy(archived = true)
        accounts[account.id] = updated
        log("account.archive", account.id)
        return ok(updated)
    }

    override fun listMembers(accountRef: String): ServiceResult<List<Member>> {
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        return ok(
            members
                .filter { it.accountId == account.id }
                .sortedBy { it.email },
        )
    }

    override fun inviteMember(
        accountRef: String,
        email: String,
        role: MemberRole,
    ): ServiceResult<Member> {
        requireAdmin()?.let { return it }
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        if (!Validate.isEmail(email)) {
            return err("invalid-email", "'$email' is not an email address")
        }
        if (members.any { it.accountId == account.id && it.email == email }) {
            return err("conflict", "$email is already a member", null, ExitCode.CONFLICT)
        }
        val count = members.count { it.accountId == account.id }
        if (count >= account.plan.maxMembers) {
            return err(
                "quota-exceeded",
                "plan ${account.plan.name.lowercase()} allows ${account.plan.maxMembers} member(s)",
                "upgrade the plan or remove a member",
                ExitCode.QUOTA,
            )
        }
        val member = Member(account.id, rng.id("usr"), email, role, now(), accepted = false)
        members.add(member)
        log("member.invite", account.id, email)
        return ok(member)
    }

    override fun removeMember(
        accountRef: String,
        email: String,
    ): ServiceResult<Member> {
        requireAdmin()?.let { return it }
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        val member =
            members.firstOrNull { it.accountId == account.id && it.email == email }
                ?: return notFound(
                    "member",
                    email,
                    members.filter { it.accountId == account.id }.map { it.email },
                )
        if (member.role == MemberRole.OWNER &&
            members.count { it.accountId == account.id && it.role == MemberRole.OWNER } == 1
        ) {
            return err(
                "conflict",
                "cannot remove the only owner",
                "transfer ownership first",
                ExitCode.CONFLICT,
            )
        }
        members.remove(member)
        log("member.remove", account.id, email)
        return ok(member)
    }

    override fun quota(accountRef: String): ServiceResult<QuotaUsage> {
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        val accountProjects = projects.values.filter { it.accountId == account.id }
        val accountVideos = videos.values.filter { it.accountId == account.id }
        val renderMinutes =
            renders.values
                .filter { it.accountId == account.id && it.status == RenderStatus.DONE }
                .sumOf { (it.totalFrames / 30 / 60).toInt() }
        val storage =
            assets.values
                .filter { it.accountId == account.id }
                .sumOf { it.sizeBytes } + cacheBytes
        return ok(
            QuotaUsage(
                account.id,
                account.plan,
                accountProjects.count { it.status != ProjectStatus.ARCHIVED },
                accountVideos.size,
                renderMinutes,
                members.count { it.accountId == account.id },
                storage,
            ),
        )
    }

    // ---- projects ----
    override fun listProjects(accountRef: String): ServiceResult<List<Project>> {
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        return ok(
            projects.values
                .filter { it.accountId == account.id }
                .sortedBy { it.slug },
        )
    }

    override fun getProject(ref: String): ServiceResult<Project> =
        findProject(ref)?.let { ok(it) }
            ?: notFound("project", ref, projects.values.map { it.slug })

    override fun createProject(
        accountRef: String,
        slug: String,
        name: String,
        description: String,
        tags: List<String>,
    ): ServiceResult<Project> {
        requireMutate()?.let { return it }
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        if (account.archived) {
            return err(
                "conflict",
                "account '${account.slug}' is archived",
                null,
                ExitCode.CONFLICT,
            )
        }
        if (!Validate.isSlug(slug)) {
            return err("invalid-slug", "project slug '$slug' must be lowercase-words")
        }
        if (projects.values.any { it.accountId == account.id && it.slug == slug }) {
            return err(
                "conflict",
                "project slug '$slug' already exists in ${account.slug}",
                null,
                ExitCode.CONFLICT,
            )
        }
        val active =
            projects.values.count {
                it.accountId == account.id && it.status != ProjectStatus.ARCHIVED
            }
        if (active >= account.plan.maxProjects) {
            return err(
                "quota-exceeded",
                "plan ${account.plan.name.lowercase()} allows ${account.plan.maxProjects} project(s)",
                "archive a project or upgrade",
                ExitCode.QUOTA,
            )
        }
        val project =
            Project(
                rng.id("prj"),
                account.id,
                slug,
                name.ifBlank { slug },
                description,
                tags = tags.map { Validate.normalizeTag(it) }.distinct(),
                createdAtMs = now(),
                updatedAtMs = now(),
            )
        projects[project.id] = project
        log("project.create", project.id, slug)
        return ok(project)
    }

    override fun updateProject(
        ref: String,
        name: String?,
        description: String?,
        status: ProjectStatus?,
        defaultPreset: String?,
        tags: List<String>?,
    ): ServiceResult<Project> {
        requireMutate()?.let { return it }
        val project =
            findProject(ref)
                ?: return notFound("project", ref, projects.values.map { it.slug })
        if (defaultPreset != null && findPreset(defaultPreset) == null) {
            return notFound("preset", defaultPreset, presets.values.map { it.slug })
        }
        val updated =
            project.copy(
                name = name ?: project.name,
                description = description ?: project.description,
                status = status ?: project.status,
                defaultPreset = defaultPreset ?: project.defaultPreset,
                tags = tags?.map { Validate.normalizeTag(it) }?.distinct() ?: project.tags,
                updatedAtMs = now(),
            )
        projects[project.id] = updated
        log("project.update", project.id)
        return ok(updated)
    }

    override fun archiveProject(ref: String): ServiceResult<Project> = updateProject(ref, null, null, ProjectStatus.ARCHIVED, null, null)

    override fun duplicateProject(
        ref: String,
        newSlug: String,
    ): ServiceResult<Project> {
        val source =
            findProject(ref)
                ?: return notFound("project", ref, projects.values.map { it.slug })
        val account = accounts[source.accountId]!!
        val created =
            createProject(
                account.slug,
                newSlug,
                source.name + " copy",
                source.description,
                source.tags,
            )
        val copy = created.valueOrNull() ?: return created
        for (video in videos.values.filter { it.projectId == source.id }) {
            createVideo(
                copy.slug,
                video.slug,
                video.title,
                video.preset,
                video.template,
                video.durationMs,
                video.resolution,
                video.fps,
                video.caption,
                video.tags,
            )
        }
        log("project.duplicate", copy.id, "from ${source.slug}")
        return ok(copy)
    }

    // ---- videos ----
    override fun listVideos(
        projectRef: String?,
        accountRef: String?,
    ): ServiceResult<List<Video>> {
        var result = videos.values.toList()
        if (projectRef != null) {
            val project =
                findProject(projectRef)
                    ?: return notFound("project", projectRef, projects.values.map { it.slug })
            result = result.filter { it.projectId == project.id }
        }
        if (accountRef != null) {
            val account =
                findAccount(accountRef)
                    ?: return notFound("account", accountRef, accounts.values.map { it.slug })
            result = result.filter { it.accountId == account.id }
        }
        return ok(result.sortedWith(compareBy({ it.createdAtMs }, { it.slug })))
    }

    override fun getVideo(ref: String): ServiceResult<Video> =
        findVideo(ref)?.let { ok(it) }
            ?: notFound("video", ref, videos.values.map { it.slug })

    override fun createVideo(
        projectRef: String,
        slug: String,
        title: String,
        preset: String?,
        template: String?,
        durationMs: Long,
        resolution: Resolution,
        fps: Double,
        caption: String,
        tags: List<String>,
    ): ServiceResult<Video> {
        requireMutate()?.let { return it }
        val project =
            findProject(projectRef)
                ?: return notFound("project", projectRef, projects.values.map { it.slug })
        if (!Validate.isSlug(slug)) {
            return err("invalid-slug", "video slug '$slug' must be lowercase-words")
        }
        if (videos.values.any { it.projectId == project.id && it.slug == slug }) {
            return err(
                "conflict",
                "video slug '$slug' already exists in ${project.slug}",
                null,
                ExitCode.CONFLICT,
            )
        }
        val effectivePreset = preset ?: project.defaultPreset
        if (effectivePreset != null && findPreset(effectivePreset) == null) {
            return notFound("preset", effectivePreset, presets.values.map { it.slug })
        }
        if (durationMs !in 1_000..600_000) {
            return err(
                "invalid-duration",
                "duration ${Validate.formatDurationMs(durationMs)} outside 1s..10m",
            )
        }
        val account = accounts[project.accountId]!!
        val monthCount = videos.values.count { it.accountId == account.id }
        if (monthCount >= account.plan.maxVideosPerMonth) {
            return err(
                "quota-exceeded",
                "monthly video quota reached (${account.plan.maxVideosPerMonth})",
                "upgrade the plan",
                ExitCode.QUOTA,
            )
        }
        val video =
            Video(
                rng.id("vid"),
                project.id,
                account.id,
                slug,
                title.ifBlank { slug },
                preset = effectivePreset,
                template = template,
                durationMs = durationMs,
                resolution = resolution,
                fps = fps,
                caption = caption,
                tags = tags.map { Validate.normalizeTag(it) }.distinct(),
                createdAtMs = now(),
                updatedAtMs = now(),
            )
        videos[video.id] = video
        versions.add(
            VideoVersion(
                rng.id("ver"),
                video.id,
                1,
                "created",
                effectivePreset,
                durationMs,
                now(),
                contentHash(video),
            ),
        )
        log("video.create", video.id, slug)
        return ok(video)
    }

    private fun contentHash(video: Video): String = Json.sha256Hex(video.toJson()).substring(0, 16)

    override fun updateVideo(
        ref: String,
        title: String?,
        caption: String?,
        tags: List<String>?,
        preset: String?,
    ): ServiceResult<Video> {
        requireMutate()?.let { return it }
        val video =
            findVideo(ref)
                ?: return notFound("video", ref, videos.values.map { it.slug })
        if (video.status == VideoStatus.RENDERING) {
            return err(
                "conflict",
                "video is rendering; wait or cancel the render",
                null,
                ExitCode.CONFLICT,
            )
        }
        if (preset != null && findPreset(preset) == null) {
            return notFound("preset", preset, presets.values.map { it.slug })
        }
        val updated =
            video.copy(
                title = title ?: video.title,
                caption = caption ?: video.caption,
                tags = tags?.map { Validate.normalizeTag(it) }?.distinct() ?: video.tags,
                preset = preset ?: video.preset,
                updatedAtMs = now(),
            )
        videos[video.id] = updated
        log("video.update", video.id)
        return ok(updated)
    }

    override fun transitionVideo(
        ref: String,
        to: VideoStatus,
    ): ServiceResult<Video> {
        requireMutate()?.let { return it }
        val video =
            findVideo(ref)
                ?: return notFound("video", ref, videos.values.map { it.slug })
        if (!StateMachines.canVideo(video.status, to)) {
            return err(
                "invalid-transition",
                "video cannot go from ${video.status.name.lowercase()} to ${to.name.lowercase()}",
                StateMachines.videoHint(video.status),
                ExitCode.CONFLICT,
            )
        }
        val updated = video.copy(status = to, updatedAtMs = now())
        videos[video.id] = updated
        log("video.transition", video.id, "${video.status}->$to")
        return ok(updated)
    }

    override fun duplicateVideo(
        ref: String,
        newSlug: String,
    ): ServiceResult<Video> {
        val video =
            findVideo(ref)
                ?: return notFound("video", ref, videos.values.map { it.slug })
        val project = projects[video.projectId]!!
        return createVideo(
            project.slug,
            newSlug,
            video.title + " copy",
            video.preset,
            video.template,
            video.durationMs,
            video.resolution,
            video.fps,
            video.caption,
            video.tags,
        )
    }

    override fun listVersions(videoRef: String): ServiceResult<List<VideoVersion>> {
        val video =
            findVideo(videoRef)
                ?: return notFound("video", videoRef, videos.values.map { it.slug })
        return ok(versions.filter { it.videoId == video.id }.sortedBy { it.number })
    }

    override fun snapshotVersion(
        videoRef: String,
        note: String,
    ): ServiceResult<VideoVersion> {
        requireMutate()?.let { return it }
        val video =
            findVideo(videoRef)
                ?: return notFound("video", videoRef, videos.values.map { it.slug })
        val number =
            (
                versions
                    .filter { it.videoId == video.id }
                    .maxOfOrNull { it.number } ?: 0
            ) + 1
        val version =
            VideoVersion(
                rng.id("ver"),
                video.id,
                number,
                note,
                video.preset,
                video.durationMs,
                now(),
                contentHash(video),
            )
        versions.add(version)
        videos[video.id] = video.copy(version = number, updatedAtMs = now())
        log("video.snapshot", video.id, "v$number")
        return ok(version)
    }

    // ---- presets / templates / assets ----
    private fun seedBuiltinPresets() {
        val families =
            listOf(
                Triple("kinetic-type", "typography", "Kinetic typography hook"),
                Triple("story-arc", "story", "PAS mini-story with open loop"),
                Triple("data-bars", "data", "Animated bar chart explainer"),
                Triple("physics-drop", "physics", "Physics-driven reveal"),
                Triple("neon-night", "style", "Neon night poster style"),
                Triple("poster-pop", "style", "Flat poster color switches"),
                Triple("stick-figure", "character", "Stick figure presenter"),
                Triple("metaballs-bg", "background", "Metaball gradient background"),
                Triple("fourier-draw", "math", "Fourier epicycles drawing"),
                Triple("karaoke-captions", "captions", "Burned karaoke captions"),
            )
        for ((slug, family, name) in families) {
            val preset =
                Preset(
                    rng.id("pst"),
                    slug,
                    name,
                    family,
                    builtin = true,
                    tags = listOf(family),
                )
            presets[preset.id] = preset
        }
    }

    override fun listPresets(): ServiceResult<List<Preset>> = ok(presets.values.sortedWith(compareBy({ it.family }, { it.slug })))

    override fun getPreset(ref: String): ServiceResult<Preset> =
        findPreset(ref)?.let { ok(it) }
            ?: notFound("preset", ref, presets.values.map { it.slug })

    override fun createPreset(
        accountRef: String,
        slug: String,
        name: String,
        family: String,
        baseSlug: String?,
        params: Map<String, String>,
    ): ServiceResult<Preset> {
        requireMutate()?.let { return it }
        findAccount(accountRef)
            ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        if (!Validate.isSlug(slug)) {
            return err("invalid-slug", "preset slug '$slug' must be lowercase-words")
        }
        if (presets.values.any { it.slug == slug }) {
            return err(
                "conflict",
                "preset slug '$slug' already exists",
                null,
                ExitCode.CONFLICT,
            )
        }
        val base =
            baseSlug?.let {
                findPreset(it) ?: return notFound("preset", it, presets.values.map { p -> p.slug })
            }
        val preset =
            Preset(
                rng.id("pst"),
                slug,
                name.ifBlank { slug },
                family,
                description = base?.let { "derived from ${it.slug}" } ?: "",
                builtin = false,
                durationMs = base?.durationMs ?: 45_000,
                resolution = base?.resolution ?: Resolution.REEL,
                params = (base?.params ?: emptyMap()) + params,
            )
        presets[preset.id] = preset
        log("preset.create", preset.id, slug)
        return ok(preset)
    }

    override fun listTemplates(accountRef: String): ServiceResult<List<Template>> {
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        return ok(
            templates.values
                .filter { it.accountId == account.id }
                .sortedBy { it.slug },
        )
    }

    override fun createTemplate(
        accountRef: String,
        slug: String,
        name: String,
        preset: String,
        captionPattern: String,
        tags: List<String>,
    ): ServiceResult<Template> {
        requireMutate()?.let { return it }
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        if (findPreset(preset) == null) {
            return notFound("preset", preset, presets.values.map { it.slug })
        }
        if (templates.values.any { it.accountId == account.id && it.slug == slug }) {
            return err(
                "conflict",
                "template slug '$slug' already exists",
                null,
                ExitCode.CONFLICT,
            )
        }
        val template =
            Template(
                rng.id("tpl"),
                account.id,
                slug,
                name.ifBlank { slug },
                preset,
                captionPattern,
                tags.map { Validate.normalizeTag(it) },
                now(),
            )
        templates[template.id] = template
        log("template.create", template.id, slug)
        return ok(template)
    }

    override fun listAssets(accountRef: String): ServiceResult<List<Asset>> {
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        return ok(
            assets.values
                .filter { it.accountId == account.id }
                .sortedBy { it.name },
        )
    }

    override fun addAsset(
        accountRef: String,
        path: String,
        sizeBytes: Long,
    ): ServiceResult<Asset> {
        requireMutate()?.let { return it }
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        if (name.isBlank()) return err("invalid-path", "asset path has no file name")
        val used = assets.values.filter { it.accountId == account.id }.sumOf { it.sizeBytes }
        if (used + sizeBytes > account.plan.maxStorageBytes) {
            return err(
                "quota-exceeded",
                "storage quota would be exceeded",
                "remove assets or upgrade",
                ExitCode.QUOTA,
            )
        }
        val asset =
            Asset(
                rng.id("ast"),
                account.id,
                name,
                path,
                AssetKind.fromPath(path),
                sizeBytes,
                Json.sha256Hex(JsonValue.Str(path + sizeBytes)).substring(0, 16),
                now(),
            )
        assets[asset.id] = asset
        log("asset.add", asset.id, name)
        return ok(asset)
    }

    override fun removeAsset(ref: String): ServiceResult<Asset> {
        requireMutate()?.let { return it }
        val asset =
            assets[ref] ?: assets.values.firstOrNull { it.name == ref }
                ?: return notFound("asset", ref, assets.values.map { it.name })
        assets.remove(asset.id)
        log("asset.remove", asset.id, asset.name)
        return ok(asset)
    }

    // ---- renders ----
    override fun enqueueRender(
        videoRef: String,
        priority: Priority,
        workers: Int,
    ): ServiceResult<RenderJob> {
        requireMutate()?.let { return it }
        val video =
            findVideo(videoRef)
                ?: return notFound("video", videoRef, videos.values.map { it.slug })
        if (renders.values.any {
                it.videoId == video.id &&
                    (it.status == RenderStatus.QUEUED || it.status == RenderStatus.RUNNING)
            }
        ) {
            return err(
                "conflict",
                "video already has an active render",
                "cancel it or wait",
                ExitCode.CONFLICT,
            )
        }
        if (video.status == VideoStatus.ARCHIVED) {
            return err("conflict", "archived videos cannot render", null, ExitCode.CONFLICT)
        }
        val job =
            RenderJob(
                rng.id("rnd"),
                video.id,
                video.accountId,
                priority = priority,
                totalFrames = video.frameCount,
                workers = workers.coerceIn(1, 16),
                queuedAtMs = now(),
            )
        renders[job.id] = job
        if (StateMachines.canVideo(video.status, VideoStatus.QUEUED)) {
            videos[video.id] = video.copy(status = VideoStatus.QUEUED, updatedAtMs = now())
        }
        log("render.enqueue", job.id, video.slug)
        return ok(job)
    }

    /** Queue order: priority first, then FIFO. */
    fun queueOrder(): List<RenderJob> =
        renders.values
            .filter { it.status == RenderStatus.QUEUED }
            .sortedWith(
                compareByDescending<RenderJob> { it.priority.weight }
                    .thenBy { it.queuedAtMs }
                    .thenBy { it.id },
            )

    override fun listRenders(accountRef: String?): ServiceResult<List<RenderJob>> {
        var result = renders.values.toList()
        if (accountRef != null) {
            val account =
                findAccount(accountRef)
                    ?: return notFound("account", accountRef, accounts.values.map { it.slug })
            result = result.filter { it.accountId == account.id }
        }
        return ok(
            result.sortedWith(
                compareByDescending<RenderJob> { it.priority.weight }
                    .thenBy { it.queuedAtMs },
            ),
        )
    }

    override fun getRender(ref: String): ServiceResult<RenderJob> =
        renders[ref]?.let { ok(it) }
            ?: notFound("render", ref, renders.keys)

    override fun cancelRender(ref: String): ServiceResult<RenderJob> {
        requireMutate()?.let { return it }
        val job = renders[ref] ?: return notFound("render", ref, renders.keys)
        if (!StateMachines.canRender(job.status, RenderStatus.CANCELLED)) {
            return err(
                "invalid-transition",
                "render is ${job.status.name.lowercase()} and cannot be cancelled",
                null,
                ExitCode.CONFLICT,
            )
        }
        val updated = job.copy(status = RenderStatus.CANCELLED, finishedAtMs = now())
        renders[job.id] = updated
        videos[job.videoId]?.let { video ->
            if (video.status == VideoStatus.RENDERING || video.status == VideoStatus.QUEUED) {
                videos[video.id] = video.copy(status = VideoStatus.DRAFT, updatedAtMs = now())
            }
        }
        log("render.cancel", job.id)
        return ok(updated)
    }

    override fun retryRender(ref: String): ServiceResult<RenderJob> {
        requireMutate()?.let { return it }
        val job = renders[ref] ?: return notFound("render", ref, renders.keys)
        if (!StateMachines.canRender(job.status, RenderStatus.QUEUED)) {
            return err(
                "invalid-transition",
                "only failed or cancelled renders can retry (this one is ${job.status.name.lowercase()})",
                null,
                ExitCode.CONFLICT,
            )
        }
        val updated =
            job.copy(
                status = RenderStatus.QUEUED,
                progressFrames = 0,
                attempt = job.attempt + 1,
                error = null,
                queuedAtMs = now(),
                startedAtMs = null,
                finishedAtMs = null,
            )
        renders[job.id] = updated
        log("render.retry", job.id, "attempt ${updated.attempt}")
        return ok(updated)
    }

    override fun tickRenders(
        frames: Long,
        maxConcurrent: Int,
    ): ServiceResult<List<RenderJob>> {
        // Start queued jobs while slots are free.
        var running = renders.values.count { it.status == RenderStatus.RUNNING }
        for (job in queueOrder()) {
            if (running >= maxConcurrent) break
            renders[job.id] = job.copy(status = RenderStatus.RUNNING, startedAtMs = now())
            videos[job.videoId]?.let { video ->
                if (StateMachines.canVideo(video.status, VideoStatus.RENDERING)) {
                    videos[video.id] =
                        video.copy(
                            status = VideoStatus.RENDERING,
                            updatedAtMs = now(),
                        )
                }
            }
            running++
        }
        val changed = mutableListOf<RenderJob>()
        for (job in renders.values.filter { it.status == RenderStatus.RUNNING }) {
            val progress =
                minOf(
                    job.totalFrames,
                    job.progressFrames + frames * job.workers,
                )
            val done = progress >= job.totalFrames
            val updated =
                job.copy(
                    progressFrames = progress,
                    status = if (done) RenderStatus.DONE else RenderStatus.RUNNING,
                    finishedAtMs = if (done) now() else null,
                    outputPath = if (done) "out/${job.videoId}.mp4" else job.outputPath,
                )
            renders[job.id] = updated
            changed.add(updated)
            if (done) {
                videos[job.videoId]?.let { video ->
                    videos[video.id] =
                        video.copy(
                            status = VideoStatus.READY,
                            updatedAtMs = now(),
                        )
                }
                cacheEntries += 1
                cacheBytes += job.totalFrames * 4096
                log("render.done", job.id)
            }
        }
        return ok(changed)
    }

    // ---- schedule / publish ----
    override fun schedule(
        videoRef: String,
        platform: String,
        date: String,
        timeMinutes: Int,
        caption: String,
    ): ServiceResult<ScheduleEntry> {
        requireMutate()?.let { return it }
        val video =
            findVideo(videoRef)
                ?: return notFound("video", videoRef, videos.values.map { it.slug })
        if (!Validate.isValidDate(date)) {
            return err("invalid-date", "'$date' is not a date (yyyy-mm-dd)")
        }
        val effectiveCaption = caption.ifBlank { video.caption }
        val problems = CaptionRules.validate(platform, effectiveCaption)
        if (problems.isNotEmpty()) {
            return err(
                "invalid-caption",
                problems.joinToString("; "),
                "try: vs publish fit --platform $platform",
            )
        }
        val entry =
            ScheduleEntry(
                rng.id("sch"),
                video.id,
                video.accountId,
                platform.lowercase(),
                date,
                timeMinutes,
                caption = effectiveCaption,
                createdAtMs = now(),
            )
        val clash = schedule.values.firstOrNull { it.overlaps(entry) }
        if (clash != null) {
            return err(
                "schedule-conflict",
                "another $platform post is scheduled at ${clash.sortKey} (within 30m)",
                "pick a different time or cancel ${clash.id}",
                ExitCode.CONFLICT,
            )
        }
        schedule[entry.id] = entry
        log("schedule.create", entry.id, "${entry.platform} ${entry.sortKey}")
        return ok(entry)
    }

    override fun listSchedule(accountRef: String): ServiceResult<List<ScheduleEntry>> {
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        return ok(
            schedule.values
                .filter { it.accountId == account.id }
                .sortedBy { it.sortKey },
        )
    }

    override fun cancelSchedule(ref: String): ServiceResult<ScheduleEntry> {
        requireMutate()?.let { return it }
        val entry = schedule[ref] ?: return notFound("schedule entry", ref, schedule.keys)
        if (entry.status == PublishStatus.PUBLISHED) {
            return err(
                "conflict",
                "already published; withdraw it instead",
                null,
                ExitCode.CONFLICT,
            )
        }
        val updated = entry.copy(status = PublishStatus.DRAFT)
        schedule[entry.id] = updated
        log("schedule.cancel", entry.id)
        return ok(updated)
    }

    override fun publishNow(
        videoRef: String,
        platform: String,
        caption: String,
    ): ServiceResult<ScheduleEntry> {
        requireMutate()?.let { return it }
        val video =
            findVideo(videoRef)
                ?: return notFound("video", videoRef, videos.values.map { it.slug })
        if (video.status != VideoStatus.READY && video.status != VideoStatus.PUBLISHED) {
            return err(
                "conflict",
                "video is ${video.status.name.lowercase()}; only ready videos publish",
                "render it first: vs render enqueue ${video.slug}",
                ExitCode.CONFLICT,
            )
        }
        val effectiveCaption = caption.ifBlank { video.caption }
        val problems = CaptionRules.validate(platform, effectiveCaption)
        if (problems.isNotEmpty()) {
            return err("invalid-caption", problems.joinToString("; "))
        }
        val entry =
            ScheduleEntry(
                rng.id("sch"),
                video.id,
                video.accountId,
                platform.lowercase(),
                "1970-01-01",
                0,
                PublishStatus.PUBLISHED,
                effectiveCaption,
                now(),
            )
        schedule[entry.id] = entry
        videos[video.id] = video.copy(status = VideoStatus.PUBLISHED, updatedAtMs = now())
        log("publish.now", entry.id, platform)
        return ok(entry)
    }

    // ---- metrics / audit / cache ----
    override fun recordMetrics(point: MetricPoint): ServiceResult<MetricPoint> {
        requireMutate()?.let { return it }
        if (!Validate.isValidDate(point.date)) {
            return err("invalid-date", "'${point.date}' is not a date (yyyy-mm-dd)")
        }
        metrics.removeAll {
            it.videoId == point.videoId &&
                it.platform == point.platform &&
                it.date == point.date
        }
        metrics.add(point)
        return ok(point)
    }

    override fun listMetrics(
        accountRef: String,
        videoRef: String?,
    ): ServiceResult<List<MetricPoint>> {
        val account =
            findAccount(accountRef)
                ?: return notFound("account", accountRef, accounts.values.map { it.slug })
        var result = metrics.filter { it.accountId == account.id }
        if (videoRef != null) {
            val video =
                findVideo(videoRef)
                    ?: return notFound("video", videoRef, videos.values.map { it.slug })
            result = result.filter { it.videoId == video.id }
        }
        return ok(result.sortedWith(compareBy({ it.date }, { it.platform })))
    }

    override fun auditLog(limit: Int): ServiceResult<List<AuditEntry>> = ok(audit.takeLast(limit.coerceIn(1, 10000)).reversed())

    override fun cacheStats(): ServiceResult<JsonValue> =
        ok(
            jsonObj {
                "entries" to cacheEntries
                "bytes" to cacheBytes
                "size" to Validate.formatBytes(cacheBytes)
            },
        )

    override fun clearCache(olderThanMs: Long?): ServiceResult<JsonValue> {
        requireMutate()?.let { return it }
        val freedBytes = cacheBytes
        val freedEntries = cacheEntries
        cacheBytes = 0
        cacheEntries = 0
        log("cache.clear", "cache", "$freedEntries entries")
        return ok(
            jsonObj {
                "freedEntries" to freedEntries
                "freedBytes" to freedBytes
                "freed" to Validate.formatBytes(freedBytes)
                putIf("olderThanMs", olderThanMs)
            },
        )
    }

    /** Full snapshot for export/import and dry-run diffing. */
    fun snapshot(): JsonValue =
        jsonObj {
            "accounts" to JsonValue.Arr(accounts.values.map { it.toJson() })
            "projects" to JsonValue.Arr(projects.values.map { it.toJson() })
            "videos" to JsonValue.Arr(videos.values.map { it.toJson() })
            "presets" to JsonValue.Arr(presets.values.map { it.toJson() })
            "templates" to JsonValue.Arr(templates.values.map { it.toJson() })
            "assets" to JsonValue.Arr(assets.values.map { it.toJson() })
            "renders" to JsonValue.Arr(renders.values.map { it.toJson(now()) })
            "schedule" to JsonValue.Arr(schedule.values.map { it.toJson() })
            "metrics" to JsonValue.Arr(metrics.map { it.toJson() })
            "audit" to JsonValue.Arr(audit.map { it.toJson() })
        }

    /** Demo seed used by `vs demo` and TUI previews; fully deterministic. */
    fun seedDemo() {
        val account =
            createAccount("hazlo-ahora", "Hazlo Ahora", AccountPlan.CREATOR)
                .valueOrNull() ?: return
        createProject(
            account.slug,
            "reels",
            "Reels diarios",
            "Mini-historias",
            listOf("productividad"),
        )
        createProject(account.slug, "experimentos", "Experimentos", "", listOf("lab"))
        val presetsCycle = listOf("story-arc", "kinetic-type", "neon-night", "data-bars")
        for (i in 1..6) {
            createVideo(
                "reels",
                "dia-$i",
                "Día $i: micro-acción",
                presetsCycle[i % presetsCycle.size],
                null,
                45_000,
                Resolution.REEL,
                30.0,
                "Día $i #hazloahora",
                listOf("reel"),
            )
        }
        enqueueRender("dia-1", Priority.HIGH, 2)
        enqueueRender("dia-2", Priority.NORMAL, 2)
        schedule("dia-3", "instagram", "2027-01-04", 19 * 60, "Día 3 #hazloahora")
        for (i in 1..6) {
            recordMetrics(
                MetricPoint(
                    videos.values.first { it.slug == "dia-$i" }.id,
                    account.id,
                    "instagram",
                    "2027-01-0$i",
                    views = i * 37L,
                    likes = i * 3L,
                    comments = i.toLong(),
                    shares = 1,
                    saves = i.toLong(),
                ),
            )
        }
    }
}
