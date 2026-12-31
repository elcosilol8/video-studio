package com.rotalex.videostudio.core.engine.androidapp

/**
 * Preset gallery model: catalogue browsing, family filters, search,
 * favourites/recents, plan gating and apply-to-video planning. Preset
 * definitions themselves belong to the engine/preset packages; this is
 * the Android browsing experience around them.
 */
public data class PresetSummary(
    public val id: String,
    public val name: String,
    public val family: String,
    public val description: String = "",
    public val tags: List<String> = emptyList(),
    public val thumbnailUri: String? = null,
    public val previewVideoUri: String? = null,
    public val durationMs: Long = 5_000,
    public val requiredPlan: PlanTier = PlanTier.FREE,
    public val aspectRatios: Set<String> = setOf("9:16"),
    public val usesCharacter: Boolean = false,
    public val popularity: Int = 0,
    public val addedAtMs: EpochMs = 0,
) {
    public fun availableOn(plan: PlanTier): Boolean = plan.ordinal >= requiredPlan.ordinal
}

public enum class PresetSort { POPULAR, NEWEST, NAME, DURATION }

public data class PresetCatalogue(
    public val presets: List<PresetSummary>,
    public val favouriteIds: Set<String> = emptySet(),
    public val recentIds: List<String> = emptyList(),
) {
    public val families: List<String>
        get() = presets.map { it.family }.distinct().sorted()

    public fun byId(id: String): PresetSummary? = presets.firstOrNull { it.id == id }

    public fun favourites(): List<PresetSummary> = presets.filter { it.id in favouriteIds }

    public fun recents(): List<PresetSummary> = recentIds.mapNotNull { byId(it) }

    public fun toggleFavourite(id: String): PresetCatalogue =
        copy(
            favouriteIds =
                if (id in favouriteIds) {
                    favouriteIds - id
                } else {
                    favouriteIds + id
                },
        )

    /** Records use: most-recent-first, deduplicated, capped. */
    public fun recordUse(
        id: String,
        cap: Int = 20,
    ): PresetCatalogue = copy(recentIds = (listOf(id) + recentIds.filterNot { it == id }).take(cap))

    public fun search(
        query: String,
        family: String? = null,
        plan: PlanTier = PlanTier.FREE,
        onlyAvailable: Boolean = false,
        sort: PresetSort = PresetSort.POPULAR,
    ): List<PresetSummary> {
        var result = presets
        if (family != null) result = result.filter { it.family == family }
        if (onlyAvailable) result = result.filter { it.availableOn(plan) }
        val needle = query.trim().lowercase()
        if (needle.isNotEmpty()) {
            result =
                result.filter { preset ->
                    preset.name.lowercase().contains(needle) ||
                        preset.family.lowercase().contains(needle) ||
                        preset.description.lowercase().contains(needle) ||
                        preset.tags.any { it.lowercase().contains(needle) }
                }
        }
        return when (sort) {
            PresetSort.POPULAR -> result.sortedByDescending { it.popularity }
            PresetSort.NEWEST -> result.sortedByDescending { it.addedAtMs }
            PresetSort.NAME -> result.sortedBy { it.name.lowercase() }
            PresetSort.DURATION -> result.sortedBy { it.durationMs }
        }
    }

    /** Family sections for the gallery home, popular first inside each. */
    public fun sections(maxPerFamily: Int = 10): Map<String, List<PresetSummary>> =
        families
            .associateWith { family ->
                search(query = "", family = family).take(maxPerFamily)
            }.filterValues { it.isNotEmpty() }
}

/**
 * Applying a preset to a video: checks plan, aspect compatibility and
 * duration fit, and describes the timeline operation for the editor.
 */
public data class PresetApplication(
    public val presetId: String,
    public val videoId: VideoId,
    public val insertAtMs: Long,
    public val durationMs: Long,
    public val replacesExisting: Boolean,
)

public fun planPresetApplication(
    preset: PresetSummary,
    video: VideoSummary,
    plan: PlanTier,
    insertAtMs: Long,
    replacesExisting: Boolean = false,
): AppResult<PresetApplication> {
    if (!preset.availableOn(plan)) {
        return err(AppError.QuotaExceeded("preset_plan", preset.requiredPlan.ordinal.toLong()))
    }
    if (video.aspectLabel !in preset.aspectRatios) {
        return err(
            AppError.Validation(
                "aspect",
                "Preset is designed for ${preset.aspectRatios.joinToString(", ")}; " +
                    "video is ${video.aspectLabel}",
            ),
        )
    }
    if (insertAtMs < 0 || insertAtMs > video.durationMs) {
        return err(AppError.Validation("insertAtMs", "insert point outside video"))
    }
    return ok(
        PresetApplication(
            presetId = preset.id,
            videoId = video.id,
            insertAtMs = insertAtMs,
            durationMs = preset.durationMs,
            replacesExisting = replacesExisting,
        ),
    )
}

/** Template projects: starter projects cloned into the user's account. */
public data class ProjectTemplate(
    public val id: String,
    public val name: String,
    public val description: String,
    public val category: String,
    public val videoCount: Int,
    public val requiredPlan: PlanTier = PlanTier.FREE,
    public val thumbnailUri: String? = null,
    public val popularity: Int = 0,
) {
    public fun availableOn(plan: PlanTier): Boolean = plan.ordinal >= requiredPlan.ordinal
}

public fun planTemplateClone(
    template: ProjectTemplate,
    plan: PlanTier,
    quota: QuotaSnapshot?,
    existingTitles: Collection<String>,
): AppResult<String> {
    if (!template.availableOn(plan)) {
        return err(AppError.QuotaExceeded("template_plan", template.requiredPlan.ordinal.toLong()))
    }
    if (quota != null) {
        val check = quota.canCreateProject()
        if (check.isErr) return err(check.errorOrNull()!!)
    }
    return ok(uniqueTitle(template.name, existingTitles))
}

/**
 * First-run content: sample project offered on onboarding so the editor is
 * never empty. Marked clearly and deletable like any project.
 */
public fun sampleProject(
    accountId: AccountId,
    nowMs: EpochMs,
): ProjectSummary =
    ProjectSummary(
        id = ProjectId("sample-welcome"),
        accountId = accountId,
        title = "Welcome — try editing me",
        description = "A sample project to explore the editor.",
        videoCount = 1,
        tags = listOf("sample"),
        createdAtMs = nowMs,
        updatedAtMs = nowMs,
        syncState = EntitySyncState.LOCAL_ONLY,
    )
