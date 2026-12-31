package com.rotalex.videostudio.core.engine.factory

/**
 * In-memory catalog store (projects, videos, versions, templates, folders,
 * collections, assets, renditions) with slug uniqueness per account,
 * optimistic concurrency and a search index kept in sync on every write.
 */
class CatalogRepository {
    private val projects = mutableMapOf<String, Project>()
    private val videos = mutableMapOf<String, CatalogVideo>()
    private val versions = mutableMapOf<String, VideoVersion>()
    private val templates = mutableMapOf<String, CatalogTemplate>()
    private val templateVersions = mutableMapOf<String, TemplateVersion>()
    private val folders = mutableMapOf<String, Folder>()
    private val collections = mutableMapOf<String, VideoCollection>()
    private val assets = mutableMapOf<String, CatalogAsset>()
    private val renditions = mutableMapOf<String, Rendition>()
    private val shareLinks = mutableMapOf<String, ShareLink>()
    private val grants = mutableMapOf<String, ResourceGrant>()
    private val comments = mutableMapOf<String, CatalogComment>()
    private val reviews = mutableMapOf<String, ReviewRequest>()
    val index: CatalogIndex = CatalogIndex()

    // -- projects ---------------------------------------------------------
    fun saveProject(
        project: Project,
        expectedRevision: Revision? = null,
    ): Project {
        checkRevision(projects[project.id]?.revision, expectedRevision, "project")
        val clash =
            projects.values.any {
                it.id != project.id &&
                    it.accountId == project.accountId &&
                    it.slug == project.slug &&
                    it.status != ProjectStatus.TRASHED
            }
        if (clash) {
            throw FactoryException(
                FactoryErrorCode.DUPLICATE,
                "project slug '${project.slug}' already exists in account",
            )
        }
        projects[project.id] = project
        index.upsert(CatalogDocuments.ofProject(project))
        return project
    }

    fun project(id: String): Project? = projects[id]

    fun projectOrThrow(id: String): Project =
        projects[id]
            ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "project not found: $id")

    fun projectsOf(
        accountId: String,
        includeTrashed: Boolean = false,
    ): List<Project> =
        projects.values
            .filter { it.accountId == accountId }
            .filter { includeTrashed || it.status != ProjectStatus.TRASHED }
            .sortedByDescending { it.updatedAtEpochSec }

    fun projectSlugs(accountId: String): Set<String> = projectsOf(accountId, includeTrashed = true).map { it.slug }.toSet()

    // -- videos -----------------------------------------------------------
    fun saveVideo(
        video: CatalogVideo,
        expectedRevision: Revision? = null,
    ): CatalogVideo {
        checkRevision(videos[video.id]?.revision, expectedRevision, "video")
        if (video.projectId !in projects) {
            throw FactoryException(
                FactoryErrorCode.NOT_FOUND,
                "project not found: ${video.projectId}",
            )
        }
        videos[video.id] = video
        index.upsert(CatalogDocuments.ofVideo(video))
        return video
    }

    fun video(id: String): CatalogVideo? = videos[id]

    fun videoOrThrow(id: String): CatalogVideo =
        videos[id]
            ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "video not found: $id")

    fun videosOf(
        accountId: String,
        includeTrashed: Boolean = false,
    ): List<CatalogVideo> =
        videos.values
            .filter { it.accountId == accountId }
            .filter { includeTrashed || it.status != VideoStatus.TRASHED }
            .sortedByDescending { it.updatedAtEpochSec }

    fun videosOfProject(projectId: String): List<CatalogVideo> =
        videos.values
            .filter {
                it.projectId == projectId && it.status != VideoStatus.TRASHED
            }.sortedByDescending { it.updatedAtEpochSec }

    fun videosByStatus(
        accountId: String,
        status: VideoStatus,
    ): List<CatalogVideo> = videosOf(accountId, includeTrashed = true).filter { it.status == status }

    fun scheduledVideos(
        accountId: String,
        untilEpochSec: Long,
    ): List<CatalogVideo> =
        videosOf(accountId)
            .filter {
                it.status == VideoStatus.SCHEDULED &&
                    (it.scheduledAtEpochSec ?: Long.MAX_VALUE) <= untilEpochSec
            }.sortedBy { it.scheduledAtEpochSec }

    // -- versions ---------------------------------------------------------
    fun saveVersion(version: VideoVersion): VideoVersion {
        if (version.videoId !in videos) {
            throw FactoryException(
                FactoryErrorCode.NOT_FOUND,
                "video not found: ${version.videoId}",
            )
        }
        versions[version.id] = version
        return version
    }

    fun version(id: String): VideoVersion? = versions[id]

    fun versionsOf(videoId: String): List<VideoVersion> = versions.values.filter { it.videoId == videoId }.sortedBy { it.number }

    fun versionGraph(videoId: String): VersionGraph = VersionGraph(versionsOf(videoId))

    fun deleteVersion(id: String): Boolean {
        val version = versions[id] ?: return false
        val video = videos[version.videoId]
        if (video?.currentVersionId == id) {
            throw FactoryException(
                FactoryErrorCode.DEPENDENCY_BLOCKED,
                "cannot delete the current version",
            )
        }
        val hasChildren = versions.values.any { it.parentVersionId == id }
        if (hasChildren) {
            throw FactoryException(
                FactoryErrorCode.DEPENDENCY_BLOCKED,
                "cannot delete a version with children",
            )
        }
        versions.remove(id)
        return true
    }

    // -- templates --------------------------------------------------------
    fun saveTemplate(
        template: CatalogTemplate,
        expectedRevision: Revision? = null,
    ): CatalogTemplate {
        checkRevision(templates[template.id]?.revision, expectedRevision, "template")
        val clash =
            templates.values.any {
                it.id != template.id &&
                    it.accountId == template.accountId &&
                    it.slug == template.slug
            }
        if (clash) {
            throw FactoryException(
                FactoryErrorCode.DUPLICATE,
                "template slug '${template.slug}' already exists in account",
            )
        }
        templates[template.id] = template
        index.upsert(CatalogDocuments.ofTemplate(template))
        return template
    }

    fun template(id: String): CatalogTemplate? = templates[id]

    fun templateOrThrow(id: String): CatalogTemplate =
        templates[id]
            ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "template not found: $id")

    fun templatesOf(accountId: String): List<CatalogTemplate> =
        templates.values
            .filter { it.accountId == accountId }
            .sortedByDescending { it.updatedAtEpochSec }

    fun publicTemplates(): List<CatalogTemplate> =
        templates.values
            .filter {
                it.visibility == TemplateVisibility.PUBLIC &&
                    it.status == TemplateStatus.PUBLISHED
            }.sortedByDescending { it.useCount }

    fun templateSlugs(accountId: String): Set<String> = templatesOf(accountId).map { it.slug }.toSet()

    fun saveTemplateVersion(version: TemplateVersion): TemplateVersion {
        if (version.templateId !in templates) {
            throw FactoryException(
                FactoryErrorCode.NOT_FOUND,
                "template not found: ${version.templateId}",
            )
        }
        templateVersions[version.id] = version
        return version
    }

    fun templateVersion(id: String): TemplateVersion? = templateVersions[id]

    fun templateVersionsOf(templateId: String): List<TemplateVersion> =
        templateVersions.values
            .filter { it.templateId == templateId }
            .sortedWith(compareBy({ it.major }, { it.minor }, { it.patch }))

    fun latestTemplateVersion(templateId: String): TemplateVersion? = templateVersionsOf(templateId).lastOrNull()

    // -- folders / collections -------------------------------------------
    fun saveFolder(folder: Folder): Folder {
        folders[folder.id] = folder
        return folder
    }

    fun folder(id: String): Folder? = folders[id]

    fun foldersOf(accountId: String): List<Folder> = folders.values.filter { it.accountId == accountId }

    fun deleteFolder(
        id: String,
        nowEpochSec: Long,
    ): Boolean {
        val folder = folders[id] ?: return false
        val childFolders = folders.values.filter { it.parentId == id }
        for (child in childFolders) {
            folders[child.id] = child.copy(parentId = folder.parentId)
        }
        for (project in projects.values.filter { it.folderId == id }) {
            saveProject(project.moveToFolder(folder.parentId, nowEpochSec))
        }
        folders.remove(id)
        return true
    }

    fun saveCollection(collection: VideoCollection): VideoCollection {
        collections[collection.id] = collection
        return collection
    }

    fun collection(id: String): VideoCollection? = collections[id]

    fun collectionsOf(accountId: String): List<VideoCollection> =
        collections.values
            .filter { it.accountId == accountId }
            .sortedBy { it.name.lowercase() }

    fun collectionsContaining(videoId: String): List<VideoCollection> = collections.values.filter { it.contains(videoId) }

    // -- assets / renditions ---------------------------------------------
    fun saveAsset(asset: CatalogAsset): CatalogAsset {
        assets[asset.id] = asset
        index.upsert(CatalogDocuments.ofAsset(asset))
        return asset
    }

    fun asset(id: String): CatalogAsset? = assets[id]

    fun assetsOf(accountId: String): List<CatalogAsset> =
        assets.values
            .filter { it.accountId == accountId }
            .sortedByDescending { it.createdAtEpochSec }

    fun assetByChecksum(
        accountId: String,
        checksum: String,
    ): CatalogAsset? =
        assets.values.firstOrNull {
            it.accountId == accountId && it.checksum == checksum
        }

    fun deleteAsset(id: String): Boolean {
        val removed = assets.remove(id) != null
        if (removed) index.remove("asset", id)
        return removed
    }

    fun saveRendition(rendition: Rendition): Rendition {
        renditions[rendition.id] = rendition
        return rendition
    }

    fun rendition(id: String): Rendition? = renditions[id]

    fun renditionsOf(videoId: String): List<Rendition> =
        renditions.values
            .filter { it.videoId == videoId }
            .sortedByDescending { it.createdAtEpochSec }

    fun readyRendition(
        videoId: String,
        presetName: String,
        nowEpochSec: Long,
    ): Rendition? =
        renditionsOf(videoId).firstOrNull {
            it.presetName == presetName &&
                it.effectiveStatus(nowEpochSec) == RenditionStatus.READY
        }

    // -- sharing / comments / reviews ------------------------------------
    fun saveShareLink(link: ShareLink): ShareLink {
        shareLinks[link.id] = link
        return link
    }

    fun shareLinkByToken(rawToken: String): ShareLink? = shareLinks.values.firstOrNull { it.matchesToken(rawToken) }

    fun shareLinksOf(accountId: String): List<ShareLink> = shareLinks.values.filter { it.accountId == accountId }

    fun saveGrant(grant: ResourceGrant): ResourceGrant {
        grants[grant.id] = grant
        return grant
    }

    fun grantsFor(
        resourceKind: String,
        resourceId: String,
    ): List<ResourceGrant> =
        grants.values.filter {
            it.resourceKind == resourceKind && it.resourceId == resourceId
        }

    fun deleteGrant(id: String): Boolean = grants.remove(id) != null

    fun saveComment(comment: CatalogComment): CatalogComment {
        comments[comment.id] = comment
        return comment
    }

    fun commentsFor(
        resourceKind: String,
        resourceId: String,
    ): List<CatalogComment> =
        comments.values
            .filter { it.resourceKind == resourceKind && it.resourceId == resourceId }
            .sortedBy { it.createdAtEpochSec }

    fun saveReview(review: ReviewRequest): ReviewRequest {
        reviews[review.id] = review
        return review
    }

    fun review(id: String): ReviewRequest? = reviews[id]

    fun pendingReviewsFor(reviewerUserId: String): List<ReviewRequest> =
        reviews.values
            .filter {
                it.status == ReviewStatus.PENDING &&
                    reviewerUserId in it.reviewerUserIds
            }.sortedBy { it.createdAtEpochSec }

    fun reviewsOfVideo(videoId: String): List<ReviewRequest> =
        reviews.values
            .filter { it.videoId == videoId }
            .sortedByDescending { it.createdAtEpochSec }

    // -- cross-cutting ----------------------------------------------------
    fun dependencyEdges(accountId: String): List<CatalogDependency> {
        val edges = mutableListOf<CatalogDependency>()
        for (video in videosOf(accountId, includeTrashed = true)) {
            edges +=
                CatalogDependency(
                    "project",
                    video.projectId,
                    "video",
                    video.id,
                    DependencyKind.PROJECT_CONTAINS_VIDEO,
                )
            video.templateId?.let { templateId ->
                edges +=
                    CatalogDependency(
                        "video",
                        video.id,
                        "template",
                        templateId,
                        DependencyKind.VIDEO_USES_TEMPLATE,
                    )
            }
            video.thumbnailAssetId?.let { assetId ->
                edges +=
                    CatalogDependency(
                        "video",
                        video.id,
                        "asset",
                        assetId,
                        DependencyKind.VIDEO_USES_ASSET,
                    )
            }
        }
        for (template in templatesOf(accountId)) {
            template.forkedFromTemplateId?.let { sourceId ->
                edges +=
                    CatalogDependency(
                        "template",
                        template.id,
                        "template",
                        sourceId,
                        DependencyKind.TEMPLATE_FORKED_FROM,
                    )
            }
        }
        for (collection in collectionsOf(accountId)) {
            for (videoId in collection.videoIds()) {
                edges +=
                    CatalogDependency(
                        "collection",
                        collection.id,
                        "video",
                        videoId,
                        DependencyKind.COLLECTION_CONTAINS_VIDEO,
                    )
            }
        }
        return edges
    }

    fun storageBytesOf(accountId: String): Long =
        assetsOf(accountId).sumOf { it.sizeBytes } +
            videosOf(accountId, includeTrashed = true).sumOf { it.storageBytes }

    fun countsOf(accountId: String): Map<String, Int> =
        mapOf(
            "projects" to projectsOf(accountId).size,
            "videos" to videosOf(accountId).size,
            "templates" to templatesOf(accountId).size,
            "folders" to foldersOf(accountId).size,
            "collections" to collectionsOf(accountId).size,
            "assets" to assetsOf(accountId).size,
        )

    private fun checkRevision(
        current: Revision?,
        expected: Revision?,
        what: String,
    ) {
        if (current != null && expected != null && current != expected) {
            throw FactoryException(
                FactoryErrorCode.VERSION_CONFLICT,
                "$what revision conflict: expected $expected, found $current",
            )
        }
    }
}
