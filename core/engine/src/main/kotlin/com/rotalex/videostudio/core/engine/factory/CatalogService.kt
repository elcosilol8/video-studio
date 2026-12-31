package com.rotalex.videostudio.core.engine.factory

/**
 * Facade for number 89: the per-account catalog of projects, videos,
 * versions and templates. Every mutation checks permissions and quotas,
 * writes through the repository, and records audit + activity.
 */
class CatalogService(
    private val catalog: CatalogRepository,
    private val accounts: AccountRepository,
    private val accountService: AccountService,
    private val ids: IdFactory,
    private val audit: AuditLog,
    private val activity: ActivityFeed,
) {
    private fun actor(
        accountId: String,
        userId: String,
    ): ActorContext = accounts.actorContext(accountId, userId)

    private fun requireAccountActive(accountId: String): Account {
        val account = accounts.accountOrThrow(accountId)
        if (!account.status.canEdit()) {
            throw FactoryException(
                FactoryErrorCode.ACCOUNT_SUSPENDED,
                "account is ${account.status} and cannot be edited",
            )
        }
        return account
    }

    fun createProject(
        accountId: String,
        actorUserId: String,
        name: String,
        kind: ProjectKind = ProjectKind.OTHER,
        description: String = "",
        folderId: String? = null,
        tags: Set<String> = emptySet(),
        nowEpochSec: Long,
    ): Project {
        val account = requireAccountActive(accountId)
        Authorization.require(
            actor(accountId, actorUserId),
            Permission.PROJECT_CREATE,
            nowEpochSec = nowEpochSec,
        )
        val engine = accountService.quotaEngine(account)
        engine
            .check(
                QuotaDimension.PROJECTS,
                catalog.projectsOf(accountId).size.toLong() + 1,
                nowEpochSec,
            ).let { result ->
                // check() compares against used+amount; here amount is the new
                // total gauge, so compare directly with the limit instead.
                val limit = engine.limits.limit(QuotaDimension.PROJECTS)
                if (limit >= 0 && catalog.projectsOf(accountId).size >= limit) {
                    throw FactoryException(
                        FactoryErrorCode.QUOTA_EXCEEDED,
                        "project limit reached for ${account.plan().displayName} ($limit)",
                    )
                }
                result.valueOrNull()
            }
        if (folderId != null) {
            val folder =
                catalog.folder(folderId)
                    ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "folder not found")
            require(folder.accountId == accountId) { "folder belongs to another account" }
        }
        val project =
            catalog.saveProject(
                Project(
                    id = ids.next(IdKind.PROJECT),
                    accountId = accountId,
                    name = name.trim(),
                    slug = SlugAllocator.allocate(name, catalog.projectSlugs(accountId)),
                    description = description,
                    kind = kind,
                    folderId = folderId,
                    tags = tags.map { TagRules.normalize(it) }.toSet(),
                    ownerUserId = actorUserId,
                    createdAtEpochSec = nowEpochSec,
                    updatedAtEpochSec = nowEpochSec,
                ),
            )
        record(
            accountId,
            actorUserId,
            AuditCategory.PROJECT,
            "project.created",
            "project",
            project.id,
            "Project '${project.name}' created",
            nowEpochSec,
        )
        return project
    }

    fun createVideo(
        accountId: String,
        actorUserId: String,
        projectId: String,
        title: String,
        kind: VideoKind = VideoKind.REEL,
        spec: VideoSpec = VideoSpec(),
        templateId: String? = null,
        templateVersionId: String? = null,
        initialMetadata: Map<String, String> = emptyMap(),
        nowEpochSec: Long,
    ): Pair<CatalogVideo, VideoVersion> {
        val account = requireAccountActive(accountId)
        Authorization.require(
            actor(accountId, actorUserId),
            Permission.VIDEO_CREATE,
            PermissionScope.ProjectScope(projectId),
            nowEpochSec,
        )
        val project = catalog.projectOrThrow(projectId)
        require(project.accountId == accountId) { "project belongs to another account" }
        val engine = accountService.quotaEngine(account)
        engine
            .consume(
                QuotaDimension.VIDEOS_PER_MONTH,
                1,
                actorUserId,
                null,
                nowEpochSec,
            ).getOrThrow()
        val video =
            catalog.saveVideo(
                CatalogVideo(
                    id = ids.next(IdKind.VIDEO),
                    accountId = accountId,
                    projectId = projectId,
                    title = title.trim(),
                    slug =
                        SlugAllocator.allocate(
                            title,
                            catalog.videosOfProject(projectId).map { it.slug }.toSet(),
                        ),
                    kind = kind,
                    spec = spec,
                    templateId = templateId,
                    templateVersionId = templateVersionId,
                    ownerUserId = actorUserId,
                    createdAtEpochSec = nowEpochSec,
                    updatedAtEpochSec = nowEpochSec,
                ),
            )
        val version =
            catalog.saveVersion(
                VideoVersion(
                    id = ids.next(IdKind.VERSION),
                    accountId = accountId,
                    videoId = video.id,
                    number = 1,
                    parentVersionId = null,
                    label = "initial",
                    changeSummary = "created",
                    metadata = initialMetadata,
                    contentHash = VideoVersion.hashOf(initialMetadata),
                    createdByUserId = actorUserId,
                    createdAtEpochSec = nowEpochSec,
                ),
            )
        val withVersion =
            catalog.saveVideo(
                video.copy(currentVersionId = version.id, versionCount = 1),
            )
        refreshProjectCounts(projectId, nowEpochSec)
        record(
            accountId,
            actorUserId,
            AuditCategory.VIDEO,
            "video.created",
            "video",
            video.id,
            "Video '${video.title}' created",
            nowEpochSec,
        )
        return withVersion to version
    }

    fun createVideoFromTemplate(
        accountId: String,
        actorUserId: String,
        projectId: String,
        templateId: String,
        input: Map<String, String>,
        nowEpochSec: Long,
    ): Pair<CatalogVideo, VideoVersion> {
        val template = catalog.templateOrThrow(templateId)
        val version =
            template.currentVersionId
                ?.let { catalog.templateVersion(it) }
                ?: catalog.latestTemplateVersion(templateId)
                ?: throw FactoryException(
                    FactoryErrorCode.TEMPLATE_INVALID,
                    "template has no version",
                )
        val actorContext = actor(accountId, actorUserId)
        val result =
            TemplateInstantiation.instantiate(
                template,
                version,
                input,
                accountId,
                actorContext.role ?: Role.GUEST,
            )
        val created =
            createVideo(
                accountId,
                actorUserId,
                projectId,
                result.suggestedTitle,
                spec = result.suggestedSpec,
                templateId = templateId,
                templateVersionId = version.id,
                initialMetadata = result.boundValues,
                nowEpochSec = nowEpochSec,
            )
        catalog.saveTemplate(template.recordUse(nowEpochSec))
        return created
    }

    fun addVersion(
        accountId: String,
        actorUserId: String,
        videoId: String,
        metadata: Map<String, String>,
        changeSummary: String,
        branch: String = "main",
        parentVersionId: String? = null,
        nowEpochSec: Long,
    ): VideoVersion {
        requireAccountActive(accountId)
        Authorization.require(
            actor(accountId, actorUserId),
            Permission.VERSION_CREATE,
            nowEpochSec = nowEpochSec,
        )
        val video = catalog.videoOrThrow(videoId)
        require(video.accountId == accountId) { "video belongs to another account" }
        val graph = catalog.versionGraph(videoId)
        val parent = parentVersionId ?: video.currentVersionId
        val hash = VideoVersion.hashOf(metadata)
        graph.findByContentHash(hash)?.let { existing ->
            if (existing.id == parent || existing.parentVersionId == parent) return existing
        }
        val version =
            catalog.saveVersion(
                graph.createVersion(
                    ids,
                    accountId,
                    videoId,
                    parent,
                    branch,
                    "",
                    changeSummary,
                    metadata,
                    actorUserId,
                    nowEpochSec,
                ),
            )
        catalog.saveVideo(
            video.copy(
                currentVersionId = version.id,
                versionCount = catalog.versionsOf(videoId).size,
                updatedAtEpochSec = nowEpochSec,
                revision = video.revision.next(),
            ),
        )
        record(
            accountId,
            actorUserId,
            AuditCategory.VIDEO,
            "version.created",
            "video",
            videoId,
            "Version ${version.displayName()} of '${video.title}': $changeSummary",
            nowEpochSec,
        )
        return version
    }

    fun rollbackToVersion(
        accountId: String,
        actorUserId: String,
        videoId: String,
        versionId: String,
        nowEpochSec: Long,
    ): VideoVersion {
        Authorization.require(
            actor(accountId, actorUserId),
            Permission.VERSION_ROLLBACK,
            nowEpochSec = nowEpochSec,
        )
        val target =
            catalog.version(versionId)
                ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "version not found")
        require(target.videoId == videoId) { "version belongs to another video" }
        return addVersion(
            accountId,
            actorUserId,
            videoId,
            target.metadata,
            "rollback to ${target.displayName()}",
            nowEpochSec = nowEpochSec,
        )
    }

    fun transitionVideo(
        accountId: String,
        actorUserId: String,
        videoId: String,
        target: VideoStatus,
        nowEpochSec: Long,
    ): CatalogVideo {
        val permission =
            when (target) {
                VideoStatus.PUBLISHED, VideoStatus.SCHEDULED -> Permission.VIDEO_PUBLISH
                VideoStatus.TRASHED -> Permission.VIDEO_DELETE
                VideoStatus.ARCHIVED -> Permission.VIDEO_ARCHIVE
                else -> Permission.VIDEO_UPDATE
            }
        Authorization.require(
            actor(accountId, actorUserId),
            permission,
            nowEpochSec = nowEpochSec,
        )
        val video = catalog.videoOrThrow(videoId)
        require(video.accountId == accountId) { "video belongs to another account" }
        if (target == VideoStatus.PUBLISHED) {
            val account = accounts.accountOrThrow(accountId)
            if (account.settings.requireReviewBeforePublish) {
                val approved =
                    catalog.reviewsOfVideo(videoId).any {
                        it.status == ReviewStatus.APPROVED ||
                            it.status == ReviewStatus.OVERRIDDEN
                    }
                if (!approved) {
                    throw FactoryException(
                        FactoryErrorCode.FORBIDDEN,
                        "account requires an approved review before publishing",
                    )
                }
            }
        }
        val updated =
            catalog.saveVideo(
                video.transitionTo(target, nowEpochSec),
                expectedRevision = video.revision,
            )
        record(
            accountId,
            actorUserId,
            AuditCategory.VIDEO,
            "video.${target.name.lowercase()}",
            "video",
            videoId,
            "Video '${video.title}' -> $target",
            nowEpochSec,
        )
        return updated
    }

    fun duplicateProject(
        accountId: String,
        actorUserId: String,
        projectId: String,
        newName: String,
        nowEpochSec: Long,
    ): Project {
        Authorization.require(
            actor(accountId, actorUserId),
            Permission.PROJECT_DUPLICATE,
            nowEpochSec = nowEpochSec,
        )
        val source = catalog.projectOrThrow(projectId)
        require(source.accountId == accountId) { "project belongs to another account" }
        val copy =
            createProject(
                accountId,
                actorUserId,
                newName,
                source.kind,
                source.description,
                source.folderId,
                source.tags,
                nowEpochSec,
            )
        for (video in catalog.videosOfProject(projectId)) {
            val (newVideo, _) =
                createVideo(
                    accountId,
                    actorUserId,
                    copy.id,
                    video.title,
                    video.kind,
                    video.spec,
                    video.templateId,
                    video.templateVersionId,
                    catalog.version(video.currentVersionId ?: "")?.metadata
                        ?: emptyMap(),
                    nowEpochSec,
                )
            catalog.saveVideo(
                newVideo.copy(
                    tags = video.tags,
                    caption = video.caption,
                    hashtags = video.hashtags,
                    description = video.description,
                ),
            )
        }
        return catalog.projectOrThrow(copy.id)
    }

    fun createTemplate(
        accountId: String,
        actorUserId: String,
        name: String,
        category: TemplateCategory,
        description: String,
        schema: ParameterSchema,
        sceneGraphRef: String,
        nowEpochSec: Long,
    ): Pair<CatalogTemplate, TemplateVersion> {
        val account = requireAccountActive(accountId)
        Authorization.require(
            actor(accountId, actorUserId),
            Permission.TEMPLATE_CREATE,
            nowEpochSec = nowEpochSec,
        )
        val limit =
            accountService
                .quotaEngine(account)
                .limits
                .limit(QuotaDimension.TEMPLATES)
        if (limit >= 0 && catalog.templatesOf(accountId).size >= limit) {
            throw FactoryException(
                FactoryErrorCode.QUOTA_EXCEEDED,
                "template limit reached for ${account.plan().displayName} ($limit)",
            )
        }
        val template =
            catalog.saveTemplate(
                CatalogTemplate(
                    id = ids.next(IdKind.TEMPLATE),
                    accountId = accountId,
                    name = name.trim(),
                    slug = SlugAllocator.allocate(name, catalog.templateSlugs(accountId)),
                    description = description,
                    category = category,
                    ownerUserId = actorUserId,
                    createdAtEpochSec = nowEpochSec,
                    updatedAtEpochSec = nowEpochSec,
                ),
            )
        val version =
            catalog.saveTemplateVersion(
                TemplateVersion(
                    id = ids.next(IdKind.TEMPLATE_VERSION),
                    templateId = template.id,
                    major = 1,
                    minor = 0,
                    patch = 0,
                    schema = schema,
                    sceneGraphRef = sceneGraphRef,
                    changelog = "initial version",
                    createdByUserId = actorUserId,
                    createdAtEpochSec = nowEpochSec,
                ),
            )
        val published =
            catalog.saveTemplate(
                template.copy(currentVersionId = version.id, versionCount = 1),
            )
        record(
            accountId,
            actorUserId,
            AuditCategory.TEMPLATE,
            "template.created",
            "template",
            template.id,
            "Template '${template.name}' created",
            nowEpochSec,
        )
        return published to version
    }

    fun installStarterTemplates(
        accountId: String,
        actorUserId: String,
        nowEpochSec: Long,
    ): List<CatalogTemplate> {
        requireAccountActive(accountId)
        Authorization.require(
            actor(accountId, actorUserId),
            Permission.TEMPLATE_CREATE,
            nowEpochSec = nowEpochSec,
        )
        val existingSlugs = catalog.templateSlugs(accountId)
        val installed = mutableListOf<CatalogTemplate>()
        for (starter in StarterTemplates.ALL) {
            if (starter.slug in existingSlugs) continue
            val (template, version) =
                starter.materialize(
                    ids,
                    accountId,
                    actorUserId,
                    nowEpochSec,
                )
            catalog.saveTemplate(template)
            catalog.saveTemplateVersion(version)
            installed += template
        }
        return installed
    }

    fun search(
        accountId: String,
        query: SearchQuery,
        nowEpochSec: Long,
    ): SearchPage {
        require(query.accountId == accountId) { "query account mismatch" }
        return catalog.index.search(query, nowEpochSec)
    }

    fun refreshProjectCounts(
        projectId: String,
        nowEpochSec: Long,
    ): Project {
        val project = catalog.projectOrThrow(projectId)
        val videos = catalog.videosOfProject(projectId)
        return catalog.saveProject(
            project.withCounts(
                videoCount = videos.size,
                storageBytes = videos.sumOf { it.storageBytes },
                nowEpochSec = nowEpochSec,
            ),
        )
    }

    data class CatalogOverview(
        val counts: Map<String, Int>,
        val storageBytes: Long,
        val videosByStatus: Map<VideoStatus, Int>,
        val recentActivity: List<ActivityEntry>,
    )

    fun overview(
        accountId: String,
        nowEpochSec: Long,
    ): CatalogOverview =
        CatalogOverview(
            counts = catalog.countsOf(accountId),
            storageBytes = catalog.storageBytesOf(accountId),
            videosByStatus =
                catalog
                    .videosOf(accountId)
                    .groupingBy { it.status }
                    .eachCount(),
            recentActivity = activity.recent(accountId, 20),
        )

    private fun record(
        accountId: String,
        actorUserId: String,
        category: AuditCategory,
        action: String,
        resourceKind: String,
        resourceId: String,
        summary: String,
        nowEpochSec: Long,
    ) {
        audit.record(
            accountId,
            actorUserId,
            category = category,
            action = action,
            resourceId = resourceId,
            summary = summary,
            atEpochSec = nowEpochSec,
        )
        activity.record(
            ActivityEntry(
                accountId,
                actorUserId,
                action,
                resourceKind,
                resourceId,
                summary,
                nowEpochSec,
            ),
        )
        accounts.emit(
            FactoryEvent(action, accountId, resourceId, actorUserId, nowEpochSec),
        )
    }
}
