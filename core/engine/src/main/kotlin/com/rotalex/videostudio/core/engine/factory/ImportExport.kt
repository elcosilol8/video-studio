package com.rotalex.videostudio.core.engine.factory

/**
 * Catalog export/import as a versioned JSON manifest with a content checksum.
 * Export is deterministic (sorted keys, stable ordering) so two exports of
 * the same catalog are byte-identical and diffable.
 */
object CatalogManifest {
    const val FORMAT: String = "video-studio-catalog"
    const val FORMAT_VERSION: Int = 1

    fun exportProject(
        project: Project,
        videos: List<CatalogVideo>,
        versionsByVideo: Map<String, List<VideoVersion>>,
        exportedAtEpochSec: Long,
    ): String {
        val manifest =
            jsonObj(
                "format" to jsonStr(FORMAT),
                "formatVersion" to jsonNum(FORMAT_VERSION),
                "exportedAt" to jsonStr(FactoryTime.formatEpochSec(exportedAtEpochSec)),
                "project" to projectJson(project),
                "videos" to
                    jsonArr(
                        videos.sortedBy { it.createdAtEpochSec }.map { video ->
                            videoJson(video, versionsByVideo[video.id] ?: emptyList())
                        },
                    ),
            )
        val body = JsonWriter.write(manifest, indent = 2)
        val checksum = fnv1a64Hex(body)
        val sealed =
            JsonValue.Obj(
                manifest.fields + ("checksum" to JsonValue.Str(checksum)),
            )
        return JsonWriter.write(sealed, indent = 2)
    }

    fun projectJson(project: Project): JsonValue.Obj =
        jsonObj(
            "id" to jsonStr(project.id),
            "name" to jsonStr(project.name),
            "slug" to jsonStr(project.slug),
            "description" to jsonStr(project.description),
            "kind" to jsonStr(project.kind.name),
            "status" to jsonStr(project.status.name),
            "tags" to jsonStrArr(project.tags.sorted()),
            "aspectRatio" to jsonStr(project.defaultAspectRatio.label),
            "createdAt" to jsonNum(project.createdAtEpochSec),
        )

    fun videoJson(
        video: CatalogVideo,
        versions: List<VideoVersion>,
    ): JsonValue.Obj =
        jsonObj(
            "id" to jsonStr(video.id),
            "title" to jsonStr(video.title),
            "slug" to jsonStr(video.slug),
            "description" to jsonStr(video.description),
            "kind" to jsonStr(video.kind.name),
            "status" to jsonStr(video.status.name),
            "tags" to jsonStrArr(video.tags.sorted()),
            "caption" to jsonStr(video.caption),
            "hashtags" to jsonStrArr(video.hashtags),
            "spec" to
                jsonObj(
                    "aspectRatio" to jsonStr(video.spec.aspectRatio.label),
                    "widthPx" to jsonNum(video.spec.widthPx),
                    "heightPx" to jsonNum(video.spec.heightPx),
                    "fps" to jsonNum(video.spec.fps),
                    "durationMs" to jsonNum(video.spec.durationMs),
                    "language" to jsonStr(video.spec.language),
                ),
            "versions" to
                jsonArr(
                    versions.sortedBy { it.number }.map { version ->
                        jsonObj(
                            "number" to jsonNum(version.number),
                            "branch" to jsonStr(version.branch),
                            "label" to jsonStr(version.label),
                            "changeSummary" to jsonStr(version.changeSummary),
                            "contentHash" to jsonStr(version.contentHash),
                            "metadata" to
                                JsonValue.Obj(
                                    version.metadata.mapValues { JsonValue.Str(it.value) },
                                ),
                        )
                    },
                ),
        )

    data class ImportPlan(
        val projectName: String,
        val projectKind: ProjectKind,
        val videos: List<ImportVideo>,
        val warnings: List<String>,
    )

    data class ImportVideo(
        val title: String,
        val kind: VideoKind,
        val spec: VideoSpec,
        val tags: Set<String>,
        val caption: String,
        val hashtags: List<String>,
        val metadata: Map<String, String>,
    )

    /** Parses and validates a manifest without mutating anything. */
    fun planImport(manifestText: String): ImportPlan {
        val root =
            try {
                JsonParser.parse(manifestText) as? JsonValue.Obj
                    ?: throw FactoryException(
                        FactoryErrorCode.IMPORT_INVALID,
                        "manifest root must be an object",
                    )
            } catch (error: JsonParseException) {
                throw FactoryException(
                    FactoryErrorCode.IMPORT_INVALID,
                    "invalid JSON: ${error.message}",
                )
            }
        if (root.string("format") != FORMAT) {
            throw FactoryException(
                FactoryErrorCode.IMPORT_INVALID,
                "unknown format: ${root.string("format")}",
            )
        }
        val formatVersion = root.long("formatVersion") ?: 0L
        if (formatVersion > FORMAT_VERSION) {
            throw FactoryException(
                FactoryErrorCode.IMPORT_INVALID,
                "manifest format v$formatVersion is newer than supported v$FORMAT_VERSION",
            )
        }
        val warnings = mutableListOf<String>()
        val checksum = root.string("checksum")
        if (checksum != null) {
            val unsealed = JsonValue.Obj(root.fields - "checksum")
            val expected = fnv1a64Hex(JsonWriter.write(unsealed, indent = 2))
            if (expected != checksum) {
                warnings += "checksum mismatch: manifest may have been edited"
            }
        } else {
            warnings += "manifest has no checksum"
        }
        val project =
            root.obj("project")
                ?: throw FactoryException(
                    FactoryErrorCode.IMPORT_INVALID,
                    "manifest has no project",
                )
        val projectName =
            project.string("name")?.takeIf { it.isNotBlank() }
                ?: throw FactoryException(
                    FactoryErrorCode.IMPORT_INVALID,
                    "project name required",
                )
        val projectKind =
            project
                .string("kind")
                ?.let { name -> ProjectKind.entries.firstOrNull { it.name == name } }
                ?: ProjectKind.OTHER
        val videos =
            root.array("videos").mapNotNull { entry ->
                val obj = entry as? JsonValue.Obj ?: return@mapNotNull null
                val title =
                    obj.string("title")?.takeIf { it.isNotBlank() }
                        ?: run {
                            warnings += "skipped video without title"
                            return@mapNotNull null
                        }
                val specObj = obj.obj("spec")
                val aspect =
                    specObj
                        ?.string("aspectRatio")
                        ?.let { AspectRatio.fromLabel(it) } ?: AspectRatio.VERTICAL_9_16
                val spec =
                    runCatching {
                        VideoSpec(
                            aspectRatio = aspect,
                            widthPx = (specObj?.long("widthPx") ?: aspect.width.toLong()).toInt(),
                            heightPx = (specObj?.long("heightPx") ?: aspect.height.toLong()).toInt(),
                            fps = (specObj?.long("fps") ?: 30L).toInt(),
                            durationMs = specObj?.long("durationMs") ?: 45_000L,
                            language = specObj?.string("language") ?: "es",
                        )
                    }.getOrElse {
                        warnings += "video '$title' spec invalid, using defaults"
                        VideoSpec(aspectRatio = aspect, widthPx = aspect.width, heightPx = aspect.height)
                    }
                val latestMetadata =
                    obj
                        .array("versions")
                        .mapNotNull { it as? JsonValue.Obj }
                        .maxByOrNull { it.long("number") ?: 0L }
                        ?.obj("metadata")
                        ?.fields
                        ?.mapValues { (_, value) -> (value as? JsonValue.Str)?.value ?: "" }
                        ?: emptyMap()
                ImportVideo(
                    title = title,
                    kind =
                        obj
                            .string("kind")
                            ?.let { name -> VideoKind.entries.firstOrNull { it.name == name } }
                            ?: VideoKind.REEL,
                    spec = spec,
                    tags =
                        obj
                            .array("tags")
                            .mapNotNull { (it as? JsonValue.Str)?.value }
                            .map { TagRules.normalize(it) }
                            .toSet(),
                    caption = obj.string("caption") ?: "",
                    hashtags =
                        obj
                            .array("hashtags")
                            .mapNotNull { (it as? JsonValue.Str)?.value },
                    metadata = latestMetadata,
                )
            }
        return ImportPlan(projectName, projectKind, videos, warnings)
    }

    /** Executes a validated import plan through the catalog service. */
    fun executeImport(
        service: CatalogService,
        accountId: String,
        actorUserId: String,
        plan: ImportPlan,
        nowEpochSec: Long,
    ): Project {
        val project =
            service.createProject(
                accountId,
                actorUserId,
                plan.projectName,
                plan.projectKind,
                nowEpochSec = nowEpochSec,
            )
        for (video in plan.videos) {
            service.createVideo(
                accountId,
                actorUserId,
                project.id,
                video.title,
                video.kind,
                video.spec,
                initialMetadata = video.metadata,
                nowEpochSec = nowEpochSec,
            )
        }
        return project
    }
}

/** Account-level data export manifest (GDPR-style portability). */
object AccountExport {
    fun manifest(
        account: Account,
        memberships: List<Membership>,
        counts: Map<String, Int>,
        exportedAtEpochSec: Long,
    ): String {
        val root =
            jsonObj(
                "format" to jsonStr("video-studio-account"),
                "formatVersion" to jsonNum(1),
                "exportedAt" to jsonStr(FactoryTime.formatEpochSec(exportedAtEpochSec)),
                "account" to
                    jsonObj(
                        "id" to jsonStr(account.id),
                        "slug" to jsonStr(account.slug),
                        "displayName" to jsonStr(account.displayName),
                        "kind" to jsonStr(account.kind.name),
                        "plan" to jsonStr(account.planTier.name),
                        "status" to jsonStr(account.status.name),
                        "createdAt" to jsonNum(account.createdAtEpochSec),
                    ),
                "members" to
                    jsonArr(
                        memberships.map { membership ->
                            jsonObj(
                                "userId" to jsonStr(membership.userId),
                                "role" to jsonStr(membership.role.name),
                                "status" to jsonStr(membership.status.name),
                                "joinedAt" to jsonNum(membership.joinedAtEpochSec),
                            )
                        },
                    ),
                "catalogCounts" to
                    JsonValue.Obj(
                        counts.mapValues { JsonValue.Num(it.value.toDouble()) },
                    ),
            )
        return JsonWriter.write(root, indent = 2)
    }
}
