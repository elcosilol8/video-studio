package com.rotalex.videostudio.core.engine.androidapp

/**
 * Asset library model: assets, collections, filtering/sorting, usage
 * tracking (which projects use an asset) and safe deletion.
 */
public data class AssetSummary(
    public val id: AssetId,
    public val accountId: AccountId,
    public val name: String,
    public val kind: MediaKind,
    public val sizeBytes: Long,
    public val durationMs: Long? = null,
    public val widthPx: Int? = null,
    public val heightPx: Int? = null,
    public val thumbnailUri: String? = null,
    public val localUri: String? = null,
    public val remoteUrl: String? = null,
    public val createdAtMs: EpochMs = 0,
    public val lastUsedAtMs: EpochMs? = null,
    public val useCount: Int = 0,
    public val tags: List<String> = emptyList(),
    public val syncState: EntitySyncState = EntitySyncState.SYNCED,
    public val favorite: Boolean = false,
) {
    public val isDownloaded: Boolean get() = localUri != null
    public val sizeLabel: String get() = Bytes.format(sizeBytes)
    public val durationLabel: String?
        get() = durationMs?.let { Timecode.formatShort(it) }
}

public enum class AssetSort { RECENT, NAME, SIZE, MOST_USED, RECENTLY_USED }

public fun filterAssets(
    assets: List<AssetSummary>,
    kind: AssetKindFilter,
    query: String,
    onlyDownloaded: Boolean = false,
    onlyFavorites: Boolean = false,
): List<AssetSummary> {
    var result = assets
    result =
        when (kind) {
            AssetKindFilter.ALL -> result
            AssetKindFilter.VIDEO -> result.filter { it.kind == MediaKind.VIDEO }
            AssetKindFilter.AUDIO -> result.filter { it.kind == MediaKind.AUDIO }
            AssetKindFilter.IMAGE -> result.filter { it.kind == MediaKind.IMAGE }
            AssetKindFilter.FONT -> result.filter { it.kind == MediaKind.FONT }
            AssetKindFilter.TEMPLATE -> result.filter { it.tags.contains("template") }
        }
    if (onlyDownloaded) result = result.filter { it.isDownloaded }
    if (onlyFavorites) result = result.filter { it.favorite }
    val needle = query.trim().lowercase()
    if (needle.isNotEmpty()) {
        result =
            result.filter { asset ->
                asset.name.lowercase().contains(needle) ||
                    asset.tags.any { it.lowercase().contains(needle) }
            }
    }
    return result
}

public fun sortAssets(
    assets: List<AssetSummary>,
    sort: AssetSort,
): List<AssetSummary> =
    when (sort) {
        AssetSort.RECENT -> assets.sortedByDescending { it.createdAtMs }
        AssetSort.NAME -> assets.sortedBy { it.name.lowercase() }
        AssetSort.SIZE -> assets.sortedByDescending { it.sizeBytes }
        AssetSort.MOST_USED -> assets.sortedByDescending { it.useCount }
        AssetSort.RECENTLY_USED ->
            assets.sortedByDescending { it.lastUsedAtMs ?: it.createdAtMs }
    }

public data class AssetCollection(
    public val id: String,
    public val name: String,
    public val assetIds: List<AssetId> = emptyList(),
    public val createdAtMs: EpochMs = 0,
) {
    public fun add(assetId: AssetId): AssetCollection = if (assetId in assetIds) this else copy(assetIds = assetIds + assetId)

    public fun remove(assetId: AssetId): AssetCollection = copy(assetIds = assetIds - assetId)

    public fun reorder(
        fromIndex: Int,
        toIndex: Int,
    ): AssetCollection {
        if (fromIndex !in assetIds.indices || toIndex !in assetIds.indices) return this
        val mutable = assetIds.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        return copy(assetIds = mutable)
    }
}

/** Which projects reference an asset; deletion warns when in use. */
public data class AssetUsage(
    public val assetId: AssetId,
    public val projectIds: Set<ProjectId>,
    public val videoIds: Set<VideoId>,
) {
    public val isUsed: Boolean get() = projectIds.isNotEmpty()
    public val summary: String
        get() =
            when {
                !isUsed -> "Not used in any project"
                projectIds.size == 1 -> "Used in 1 project"
                else -> "Used in ${projectIds.size} projects"
            }
}

public sealed interface AssetDeleteDecision {
    public data object SafeToDelete : AssetDeleteDecision

    public data class WarnInUse(
        public val usage: AssetUsage,
    ) : AssetDeleteDecision

    public data class Blocked(
        public val reason: String,
    ) : AssetDeleteDecision
}

public fun assetDeleteDecision(
    asset: AssetSummary,
    usage: AssetUsage,
    role: AccountRole,
): AssetDeleteDecision =
    when {
        !role.canEdit() -> AssetDeleteDecision.Blocked("Viewers cannot delete assets")
        asset.syncState == EntitySyncState.PENDING_UPLOAD ->
            AssetDeleteDecision.Blocked("Asset is still uploading")
        usage.isUsed -> AssetDeleteDecision.WarnInUse(usage)
        else -> AssetDeleteDecision.SafeToDelete
    }

/** Library storage breakdown by kind, for the storage screen. */
public fun assetBytesByKind(assets: List<AssetSummary>): Map<MediaKind, Long> =
    assets
        .groupBy { it.kind }
        .mapValues { (_, list) -> list.sumOf { it.sizeBytes } }

/**
 * Download-on-demand policy: assets referenced by an open project download
 * immediately; library browsing downloads thumbnails only; metered links
 * defer large originals.
 */
public enum class AssetFetch { THUMBNAIL_ONLY, ORIGINAL, DEFER }

public fun assetFetchDecision(
    asset: AssetSummary,
    neededForEditing: Boolean,
    connectivity: ConnectivityState,
    prefs: NetworkPreferences,
): AssetFetch {
    if (asset.isDownloaded) return AssetFetch.ORIGINAL
    if (!neededForEditing) return AssetFetch.THUMBNAIL_ONLY
    return when (networkDecision(connectivity, prefs, NetworkWorkKind.ASSET_DOWNLOAD)) {
        NetworkDecision.Allowed -> AssetFetch.ORIGINAL
        else ->
            if (asset.sizeBytes <= 5 * Bytes.MB) {
                AssetFetch.ORIGINAL
            } else {
                AssetFetch.DEFER
            }
    }
}

/** Recently used assets for the editor's media panel. */
public fun recentlyUsedAssets(
    assets: List<AssetSummary>,
    limit: Int = 20,
): List<AssetSummary> =
    sortAssets(assets.filter { it.lastUsedAtMs != null }, AssetSort.RECENTLY_USED)
        .take(limit)
