package com.rotalex.videostudio.core.engine.factory

enum class TemplateVisibility { PRIVATE, ACCOUNT, SHARED, PUBLIC }

enum class TemplateStatus { DRAFT, PUBLISHED, DEPRECATED, ARCHIVED }

enum class TemplateCategory {
    EDUCATION,
    MARKETING,
    SOCIAL,
    NEWS,
    MUSIC,
    PODCAST,
    PRODUCT,
    TUTORIAL,
    MEME,
    ANNOUNCEMENT,
    DATA_VIZ,
    STORY,
    OTHER,
}

data class TemplateVersion(
    val id: String,
    val templateId: String,
    val major: Int,
    val minor: Int,
    val patch: Int,
    val schema: ParameterSchema,
    val sceneGraphRef: String,
    val changelog: String = "",
    val createdByUserId: String,
    val createdAtEpochSec: Long,
    val deprecated: Boolean = false,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.TEMPLATE_VERSION)) {
            "malformed template version id"
        }
        require(major >= 0 && minor >= 0 && patch >= 0) { "semver must not be negative" }
        require(sceneGraphRef.isNotBlank()) { "scene graph reference required" }
    }

    fun semver(): String = "$major.$minor.$patch"

    fun isNewerThan(other: TemplateVersion): Boolean = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }) > 0

    /** Next version given whether the schema change breaks existing bindings. */
    fun bump(
        schema: ParameterSchema,
        sceneGraphRef: String,
        ids: IdFactory,
        createdByUserId: String,
        nowEpochSec: Long,
        changelog: String = "",
    ): TemplateVersion {
        val diff = this.schema.diffAgainst(schema)
        val (newMajor, newMinor, newPatch) =
            when {
                diff.isBreaking -> Triple(major + 1, 0, 0)
                diff.added.isNotEmpty() -> Triple(major, minor + 1, 0)
                else -> Triple(major, minor, patch + 1)
            }
        return TemplateVersion(
            id = ids.next(IdKind.TEMPLATE_VERSION),
            templateId = templateId,
            major = newMajor,
            minor = newMinor,
            patch = newPatch,
            schema = schema,
            sceneGraphRef = sceneGraphRef,
            changelog = changelog,
            createdByUserId = createdByUserId,
            createdAtEpochSec = nowEpochSec,
        )
    }
}

data class CatalogTemplate(
    val id: String,
    val accountId: String,
    val name: String,
    val slug: String,
    val description: String = "",
    val category: TemplateCategory = TemplateCategory.OTHER,
    val status: TemplateStatus = TemplateStatus.DRAFT,
    val visibility: TemplateVisibility = TemplateVisibility.PRIVATE,
    val tags: Set<String> = emptySet(),
    val currentVersionId: String? = null,
    val versionCount: Int = 0,
    val forkedFromTemplateId: String? = null,
    val forkCount: Int = 0,
    val useCount: Int = 0,
    val ratingSum: Int = 0,
    val ratingCount: Int = 0,
    val thumbnailAssetId: String? = null,
    val ownerUserId: String,
    val createdAtEpochSec: Long,
    val updatedAtEpochSec: Long,
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.TEMPLATE)) { "malformed template id" }
        require(name.isNotBlank() && name.length <= 120) { "invalid template name" }
        require(TextRules.isSlug(slug)) { "invalid template slug" }
        require(tags.all { TagRules.isValid(it) }) { "invalid tag" }
        require(useCount >= 0 && forkCount >= 0 && ratingCount >= 0) {
            "counts must not be negative"
        }
        require(ratingCount == 0 || ratingSum in ratingCount..ratingCount * 5) {
            "rating sum out of range"
        }
    }

    fun averageRating(): Double? = if (ratingCount == 0) null else ratingSum.toDouble() / ratingCount

    fun publish(nowEpochSec: Long): CatalogTemplate {
        check(currentVersionId != null) { "cannot publish a template without a version" }
        check(status == TemplateStatus.DRAFT || status == TemplateStatus.DEPRECATED) {
            "cannot publish from $status"
        }
        return copy(
            status = TemplateStatus.PUBLISHED,
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )
    }

    fun deprecate(nowEpochSec: Long): CatalogTemplate =
        copy(
            status = TemplateStatus.DEPRECATED,
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )

    fun archive(nowEpochSec: Long): CatalogTemplate =
        copy(
            status = TemplateStatus.ARCHIVED,
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )

    fun withVisibility(
        visibility: TemplateVisibility,
        nowEpochSec: Long,
    ): CatalogTemplate =
        copy(
            visibility = visibility,
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )

    fun recordUse(nowEpochSec: Long): CatalogTemplate = copy(useCount = useCount + 1, updatedAtEpochSec = nowEpochSec)

    fun recordFork(nowEpochSec: Long): CatalogTemplate = copy(forkCount = forkCount + 1, updatedAtEpochSec = nowEpochSec)

    fun recordRating(
        stars: Int,
        nowEpochSec: Long,
    ): CatalogTemplate {
        require(stars in 1..5) { "stars must be 1..5" }
        return copy(
            ratingSum = ratingSum + stars,
            ratingCount = ratingCount + 1,
            updatedAtEpochSec = nowEpochSec,
        )
    }

    fun isUsableBy(
        accountId: String,
        role: Role,
    ): Boolean =
        when {
            status == TemplateStatus.ARCHIVED -> false
            this.accountId == accountId -> role != Role.GUEST
            visibility == TemplateVisibility.PUBLIC -> true
            visibility == TemplateVisibility.SHARED -> true
            else -> false
        }

    fun summaryLine(): String =
        "$name · $category · $status · $useCount uses" +
            (averageRating()?.let { " · ★%.1f".format(it) } ?: "")
}

/** Instantiation: template + bound parameters -> video draft metadata. */
object TemplateInstantiation {
    data class InstantiationResult(
        val templateId: String,
        val templateVersionId: String,
        val boundValues: Map<String, String>,
        val suggestedTitle: String,
        val suggestedSpec: VideoSpec,
        val warnings: List<String>,
    )

    fun instantiate(
        template: CatalogTemplate,
        version: TemplateVersion,
        input: Map<String, String>,
        accountId: String,
        role: Role,
    ): InstantiationResult {
        if (!template.isUsableBy(accountId, role)) {
            throw FactoryException(
                FactoryErrorCode.FORBIDDEN,
                "template '${template.name}' is not usable by this account",
            )
        }
        if (version.templateId != template.id) {
            throw FactoryException(
                FactoryErrorCode.VALIDATION,
                "version belongs to another template",
            )
        }
        val binding = version.schema.bind(input)
        binding.throwIfInvalid()
        val warnings = mutableListOf<String>()
        if (binding.unknownKeys.isNotEmpty()) {
            warnings += "ignored unknown parameters: ${binding.unknownKeys.sorted()}"
        }
        if (version.deprecated || template.status == TemplateStatus.DEPRECATED) {
            warnings += "template version is deprecated"
        }
        val values = binding.values
        val aspect =
            values["aspectRatio"]
                ?.let { AspectRatio.fromLabel(it) } ?: AspectRatio.VERTICAL_9_16
        val durationMs = values["durationMs"]?.toLongOrNull() ?: 45_000L
        val spec =
            VideoSpec(
                aspectRatio = aspect,
                widthPx = aspect.width,
                heightPx = aspect.height,
                durationMs = durationMs.coerceIn(500, 3_600_000),
                captionsBurnedIn = values["captionsEnabled"] != "false",
                hasAudio = values["voiceEnabled"] != "false",
            )
        return InstantiationResult(
            templateId = template.id,
            templateVersionId = version.id,
            boundValues = values,
            suggestedTitle = values["title"] ?: template.name,
            suggestedSpec = spec,
            warnings = warnings,
        )
    }

    /** Fork copies the template into another account, keeping lineage. */
    fun fork(
        ids: IdFactory,
        source: CatalogTemplate,
        targetAccountId: String,
        ownerUserId: String,
        nowEpochSec: Long,
        takenSlugs: Set<String>,
    ): CatalogTemplate {
        require(
            source.visibility == TemplateVisibility.PUBLIC ||
                source.visibility == TemplateVisibility.SHARED ||
                source.accountId == targetAccountId,
        ) {
            "template is not forkable"
        }
        return CatalogTemplate(
            id = ids.next(IdKind.TEMPLATE),
            accountId = targetAccountId,
            name = source.name + " (fork)",
            slug = SlugAllocator.allocate(source.slug, takenSlugs),
            description = source.description,
            category = source.category,
            status = TemplateStatus.DRAFT,
            visibility = TemplateVisibility.PRIVATE,
            tags = source.tags,
            forkedFromTemplateId = source.id,
            thumbnailAssetId = source.thumbnailAssetId,
            ownerUserId = ownerUserId,
            createdAtEpochSec = nowEpochSec,
            updatedAtEpochSec = nowEpochSec,
        )
    }
}
