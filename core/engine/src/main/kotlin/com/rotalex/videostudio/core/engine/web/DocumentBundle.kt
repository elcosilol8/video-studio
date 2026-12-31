package com.rotalex.videostudio.core.engine.web

/** Deep document validation + project bundle import/export manifest (#90/#91).
 *  The same validation runs in the browser (instant feedback) and the API
 *  (authoritative), because both consume this model. */
data class DocumentIssue(
    val path: String,
    val code: String,
    val message: String,
    val severity: Severity = Severity.ERROR,
) {
    enum class Severity { ERROR, WARNING }

    fun toJson() =
        jsonObj {
            "path" to path
            "code" to code
            "message" to message
            "severity" to severity.name.lowercase()
        }
}

object DocumentValidator {
    fun validate(
        doc: TimelineDocument,
        assetIds: Set<String>? = null,
    ): List<DocumentIssue> {
        val issues = mutableListOf<DocumentIssue>()
        doc.validate().forEach { issues += DocumentIssue("document", "structure", it) }
        for (clip in doc.clips) {
            val path = "clips.${clip.id}"
            if (assetIds != null && clip.assetId != null && clip.assetId !in assetIds) {
                issues +=
                    DocumentIssue(
                        path,
                        "missing-asset",
                        "clip references missing asset ${clip.assetId}",
                    )
            }
            val presetId = clip.presetId
            if (presetId != null &&
                EffectCatalog.byId(presetId) == null &&
                !presetId.startsWith("pst_")
            ) {
                issues +=
                    DocumentIssue(
                        path,
                        "unknown-effect",
                        "unknown effect/preset ${clip.presetId}",
                        DocumentIssue.Severity.WARNING,
                    )
            }
            for (property in clip.properties) {
                val schema = PropertyCatalog.byId(property.name)
                if (schema == null) {
                    issues +=
                        DocumentIssue(
                            "$path.${property.name}",
                            "unknown-property",
                            "unknown property ${property.name}",
                            DocumentIssue.Severity.WARNING,
                        )
                    continue
                }
                val values = listOf(property.staticValue) + property.keyframes.map { it.value }
                val scaled = if (property.name == "opacity") values.map { it * 100 } else values
                if (scaled.any { it < schema.min || it > schema.max }) {
                    issues +=
                        DocumentIssue(
                            "$path.${property.name}",
                            "range",
                            "${property.name} outside ${schema.min}..${schema.max}",
                        )
                }
                val frames = property.keyframes.map { it.frame }
                if (frames != frames.sorted() || frames.toSet().size != frames.size) {
                    issues +=
                        DocumentIssue(
                            "$path.${property.name}",
                            "keyframes",
                            "keyframes must be sorted and unique",
                        )
                }
                if (frames.any { it < 0 || it > clip.durationFrames }) {
                    issues +=
                        DocumentIssue(
                            "$path.${property.name}",
                            "keyframes",
                            "keyframe outside clip range",
                        )
                }
            }
            if ((clip.text?.length ?: 0) > 500) {
                issues += DocumentIssue(path, "text-length", "text clip over 500 characters")
            }
            if (clip.volumeDb > 12) {
                issues +=
                    DocumentIssue(
                        path,
                        "volume",
                        "volume above +12 dB will clip",
                        DocumentIssue.Severity.WARNING,
                    )
            }
        }
        if (doc.durationFrames == 0L) {
            issues +=
                DocumentIssue(
                    "document",
                    "empty",
                    "timeline is empty",
                    DocumentIssue.Severity.WARNING,
                )
        }
        val audioTracks = doc.tracks.count { it.kind == TrackKind.AUDIO }
        if (audioTracks == 0 && doc.clips.isNotEmpty()) {
            issues +=
                DocumentIssue(
                    "document",
                    "no-audio",
                    "no audio track",
                    DocumentIssue.Severity.WARNING,
                )
        }
        return issues
    }

    fun errors(
        doc: TimelineDocument,
        assetIds: Set<String>? = null,
    ) = validate(doc, assetIds).filter { it.severity == DocumentIssue.Severity.ERROR }

    /** Pre-render checklist the UI shows before enqueueing. */
    fun renderChecklist(
        doc: TimelineDocument,
        preset: ExportPreset,
        assetIds: Set<String>? = null,
    ): List<DocumentIssue> {
        val issues = validate(doc, assetIds).toMutableList()
        if (doc.width != preset.width || doc.height != preset.height) {
            issues +=
                DocumentIssue(
                    "canvas",
                    "scale",
                    "canvas ${doc.width}x${doc.height} scales to ${preset.width}x${preset.height}",
                    DocumentIssue.Severity.WARNING,
                )
        }
        preset.maxDurationMs?.let { limit ->
            if (doc.durationMs > limit) {
                issues +=
                    DocumentIssue(
                        "duration",
                        "platform-limit",
                        "duration ${doc.durationMs}ms exceeds ${preset.platform} limit ${limit}ms",
                    )
            }
        }
        if (doc.fps != preset.fps) {
            issues +=
                DocumentIssue(
                    "fps",
                    "fps-convert",
                    "fps ${doc.fps} converts to ${preset.fps}",
                    DocumentIssue.Severity.WARNING,
                )
        }
        return issues
    }
}

data class BundleManifest(
    val formatVersion: Int = 1,
    val exportedAtMs: Long,
    val accountSlug: String,
    val project: ProjectDto,
    val videos: List<VideoDto>,
    val assets: List<AssetDto>,
    val templates: List<TemplateDto> = emptyList(),
) {
    fun toJson() =
        jsonObj {
            "formatVersion" to formatVersion
            "exportedAt" to exportedAtMs
            "accountSlug" to accountSlug
            "project" to project.toJson()
            "videos" to jsonArr(videos.map { it.toJson(includeDocument = true) })
            "assets" to jsonArr(assets.map { it.toJson() })
            "templates" to jsonArr(templates.map { it.toJson(includeDocument = true) })
            "checksum" to checksum()
        }

    fun checksum(): String {
        val canonical =
            videos.joinToString("|") { it.id + JsonPatch.fingerprint(it.document) } +
                assets.joinToString("|") { it.id + it.sha256 }
        return ETags.sha256Hex(canonical)
    }

    /** Asset files the bundle must contain, with content-addressed names. */
    fun assetFiles(): List<Pair<String, String>> =
        assets.map { asset ->
            val ext = asset.name.substringAfterLast('.', "bin")
            "assets/${asset.sha256}.$ext" to asset.id
        }

    data class ImportPlan(
        val projectName: String,
        val videoCount: Int,
        val assetsToUpload: List<AssetDto>,
        val assetsAlreadyPresent: List<AssetDto>,
        val warnings: List<String>,
    )

    fun planImport(
        existingAssetHashes: Set<String>,
        existingProjectSlugs: Set<String>,
    ): ImportPlan {
        val warnings = mutableListOf<String>()
        if (formatVersion > 1) warnings += "bundle format v$formatVersion is newer than supported v1"
        val name =
            if (project.slug in existingProjectSlugs) {
                project.name + " (imported)"
            } else {
                project.name
            }
        val referenced =
            videos
                .flatMap { video ->
                    TimelineDocument.fromJson(video.document).clips.mapNotNull { it.assetId }
                }.toSet()
        val missing = referenced - assets.map { it.id }.toSet()
        if (missing.isNotEmpty()) warnings += "${missing.size} referenced assets not in bundle"
        return ImportPlan(
            name,
            videos.size,
            assets.filter { it.sha256 !in existingAssetHashes },
            assets.filter { it.sha256 in existingAssetHashes },
            warnings,
        )
    }

    companion object {
        fun fromJson(o: JsonObject): BundleManifest? {
            val projectObj = o.obj("project") ?: return null
            val project =
                ProjectDto(
                    projectObj.string("id") ?: return null,
                    projectObj.string("accountId") ?: "",
                    projectObj.string("name") ?: return null,
                    projectObj.string("slug") ?: return null,
                    projectObj.string("description") ?: "",
                    ProjectStatus.ACTIVE,
                    projectObj.long("createdAt") ?: 0,
                    projectObj.long("updatedAt") ?: 0,
                )
            val videos =
                (o.arr("videos")?.items ?: emptyList()).mapNotNull { item ->
                    val v = item.asObject() ?: return@mapNotNull null
                    VideoDto(
                        v.string("id") ?: return@mapNotNull null,
                        v.string("accountId") ?: "",
                        v.string("projectId") ?: project.id,
                        v.string("title") ?: "",
                        VideoStatus.DRAFT,
                        v.int("width") ?: 1080,
                        v.int("height") ?: 1920,
                        v.int("fps") ?: 30,
                        v.long("durationMs") ?: 0,
                        v.string("presetId"),
                        v.string("templateId"),
                        v.long("createdAt") ?: 0,
                        v.long("updatedAt") ?: 0,
                        document = v.obj("document") ?: JsonObject(linkedMapOf()),
                    )
                }
            val assets =
                (o.arr("assets")?.items ?: emptyList()).mapNotNull { item ->
                    val a = item.asObject() ?: return@mapNotNull null
                    AssetDto(
                        a.string("id") ?: return@mapNotNull null,
                        a.string("accountId") ?: "",
                        a.string("name") ?: "",
                        AssetKind.entries.firstOrNull { it.name.equals(a.string("kind"), true) }
                            ?: AssetKind.OTHER,
                        a.string("mimeType") ?: "application/octet-stream",
                        a.long("sizeBytes") ?: 0,
                        a.string("sha256") ?: "",
                        createdAtMs = a.long("createdAt") ?: 0,
                    )
                }
            return BundleManifest(
                o.int("formatVersion") ?: 1,
                o.long("exportedAt") ?: 0,
                o.string("accountSlug") ?: "",
                project,
                videos,
                assets,
            )
        }
    }
}

object SearchRanking {
    data class Hit(
        val kind: String,
        val id: String,
        val title: String,
        val score: Int,
        val updatedAtMs: Long,
    )

    fun rank(
        query: String,
        hits: List<Hit>,
        nowMs: Long,
        limit: Int = 20,
    ): List<Hit> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return hits.sortedByDescending { it.updatedAtMs }.take(limit)
        return hits
            .mapNotNull { hit ->
                val title = hit.title.lowercase()
                val base =
                    when {
                        title == q -> 100
                        title.split(Regex("\\s+")).any { it == q } -> 90
                        title.startsWith(q) -> 80
                        title.split(Regex("\\s+")).any { it.startsWith(q) } -> 60
                        title.contains(q) -> 40
                        else -> CommandPalette.score(q, title) ?: return@mapNotNull null
                    }
                val recency =
                    when {
                        nowMs - hit.updatedAtMs < 24 * 3600_000L -> 10
                        nowMs - hit.updatedAtMs < 7 * 24 * 3600_000L -> 5
                        else -> 0
                    }
                hit.copy(score = base + recency)
            }.sortedWith(
                compareByDescending<Hit> { it.score }
                    .thenByDescending { it.updatedAtMs },
            ).take(limit)
    }

    fun highlightRanges(
        title: String,
        query: String,
    ): List<IntRange> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val lower = title.lowercase()
        val ranges = mutableListOf<IntRange>()
        var from = 0
        while (true) {
            val idx = lower.indexOf(q, from)
            if (idx < 0) break
            ranges += idx until idx + q.length
            from = idx + q.length
        }
        return ranges
    }
}

object BillingUi {
    data class PlanCard(
        val tier: PlanTier,
        val priceMonthlyUsd: Int,
        val featuresEs: List<String>,
        val featuresEn: List<String>,
        val highlighted: Boolean = false,
    )

    val PLANS =
        listOf(
            PlanCard(
                PlanTier.FREE,
                0,
                listOf("3 proyectos", "30 min de render/mes", "1 GB", "1 render simultáneo"),
                listOf("3 projects", "30 render min/month", "1 GB", "1 concurrent render"),
            ),
            PlanCard(
                PlanTier.CREATOR,
                12,
                listOf("25 proyectos", "600 min de render/mes", "50 GB", "2 renders simultáneos", "3 miembros"),
                listOf("25 projects", "600 render min/month", "50 GB", "2 concurrent renders", "3 members"),
                highlighted = true,
            ),
            PlanCard(
                PlanTier.STUDIO,
                39,
                listOf("200 proyectos", "6000 min de render/mes", "500 GB", "6 renders simultáneos", "15 miembros"),
                listOf("200 projects", "6000 render min/month", "500 GB", "6 concurrent renders", "15 members"),
            ),
            PlanCard(
                PlanTier.ENTERPRISE,
                149,
                listOf("Proyectos ilimitados", "Render prioritario", "Miembros ilimitados", "Soporte dedicado"),
                listOf("Unlimited projects", "Priority rendering", "Unlimited members", "Dedicated support"),
            ),
        )

    fun usageFraction(
        used: Long,
        limit: Long,
    ): Double =
        if (limit <= 0 || limit == Long.MAX_VALUE / 2) {
            0.0
        } else {
            (used.toDouble() / limit).coerceIn(0.0, 1.0)
        }

    fun usageLevel(fraction: Double): String =
        when {
            fraction >= 1.0 -> "exceeded"
            fraction >= 0.9 -> "critical"
            fraction >= 0.75 -> "warning"
            else -> "ok"
        }

    fun recommendedUpgrade(
        account: AccountDto,
        projects: Int,
        members: Int,
    ): PlanTier? {
        val needs =
            PlanTier.entries.firstOrNull { tier ->
                tier.maxProjects >= projects &&
                    tier.maxMembers >= members &&
                    tier.storageBytes >= account.storageUsedBytes &&
                    tier.renderMinutesPerMonth >= account.renderMinutesUsed
            } ?: return PlanTier.ENTERPRISE
        return if (needs.ordinal > account.plan.ordinal) needs else null
    }
}
