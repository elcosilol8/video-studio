package com.rotalex.videostudio.core.engine.assets2

import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Storage tiering, retention policies, quota accounting and lifecycle
 * evaluation. Pure policy math over catalog records; moving bytes between
 * buckets is an adapter concern.
 */

enum class StorageTier(
    val id: String,
    /** Indicative price per GiB-month in USD cents (declared, configurable). */
    val centsPerGibMonth: Double,
    /** Typical first-byte latency class. */
    val retrievalLatencyMs: Long,
    val minStorageDays: Int,
) {
    HOT("hot", 2.3, 50, 0),
    WARM("warm", 1.25, 200, 30),
    COLD("cold", 0.4, 3_600_000, 90),
    ARCHIVE("archive", 0.1, 43_200_000, 180),
    ;

    /** Monthly cost in cents for [bytes] stored in this tier. */
    fun monthlyCostCents(bytes: Long): Double = ByteSize(bytes).gib * centsPerGibMonth

    fun isColderThan(other: StorageTier): Boolean = ordinal > other.ordinal

    fun isHotterThan(other: StorageTier): Boolean = ordinal < other.ordinal

    companion object {
        fun fromId(id: String): StorageTier? = entries.firstOrNull { it.id == id.lowercase() }
    }
}

/** Where one asset's bytes currently live. */
data class TierPlacement(
    val assetId: AssetId,
    val tier: StorageTier,
    val sinceMs: Long,
    val replicas: Int = 1,
    val region: String = "default",
) {
    fun daysInTier(nowMs: Long): Long = daysBetween(sinceMs, nowMs)

    /** Early-deletion fee exposure when leaving before the minimum duration. */
    fun earlyExitDays(nowMs: Long): Long = maxOf(0L, tier.minStorageDays - daysInTier(nowMs))
}

/**
 * Lifecycle rule: assets matching the conditions move to [targetTier] (or
 * are trashed/purged when [action] says so). Rules are evaluated in order;
 * the first matching rule wins.
 */
enum class LifecycleAction { MOVE_TO_TIER, TRASH, PURGE, NOTIFY }

data class LifecycleRule(
    val id: String,
    val action: LifecycleAction,
    val targetTier: StorageTier? = null,
    val kinds: Set<MediaKind>? = null,
    val roles: Set<AssetRole>? = null,
    val statuses: Set<AssetStatus>? = null,
    val minAgeDays: Long? = null,
    val minIdleDays: Long? = null,
    val minSizeBytes: Long? = null,
    val maxAccessCount: Long? = null,
    val requireUnpinned: Boolean = true,
    val requireNoLegalHold: Boolean = true,
    val requireNotInProject: Boolean = false,
    val tagsAny: Set<String> = emptySet(),
    val tagsNone: Set<String> = emptySet(),
) {
    fun matches(
        asset: AssetRecord,
        nowMs: Long,
    ): Boolean {
        if (kinds != null && asset.kind !in kinds) return false
        if (roles != null && asset.role !in roles) return false
        if (statuses != null && asset.status !in statuses) return false
        if (minAgeDays != null && asset.ageDays(nowMs) < minAgeDays) return false
        if (minIdleDays != null && asset.idleDays(nowMs) < minIdleDays) return false
        if (minSizeBytes != null && asset.sizeBytes < minSizeBytes) return false
        if (maxAccessCount != null && asset.accessCount > maxAccessCount) return false
        if (requireUnpinned && asset.pinned) return false
        if (requireNoLegalHold && asset.legalHold) return false
        if (requireNotInProject && asset.projectIds.isNotEmpty()) return false
        if (tagsAny.isNotEmpty() && asset.tags.intersect(tagsAny).isEmpty()) return false
        if (asset.tags.intersect(tagsNone).isNotEmpty()) return false
        return true
    }

    fun validate(): ValidationReport {
        val issues = IssueCollector()
        if (id.isBlank()) issues.error("rule.id", "id", "blank rule id")
        if (action == LifecycleAction.MOVE_TO_TIER && targetTier == null) {
            issues.error("rule.tier", "targetTier", "MOVE_TO_TIER requires a target tier")
        }
        if (minAgeDays != null && minAgeDays < 0) issues.error("rule.age", "minAgeDays", "negative")
        if (minIdleDays != null && minIdleDays < 0) issues.error("rule.idle", "minIdleDays", "negative")
        return issues.build()
    }
}

/** Retention settings that bound what lifecycle rules may do. */
data class RetentionPolicy(
    /** Assets younger than this are never trashed/purged by policy. */
    val minKeepDays: Long = 30,
    /** Days in trash before purge is allowed. */
    val trashGraceDays: Long = 30,
    /** Originals are kept at least this long regardless of idleness. */
    val originalMinKeepDays: Long = 365,
    /** Derived variants may be regenerated, so they age out faster. */
    val derivedMaxIdleDays: Long = 90,
    val keepPinnedForever: Boolean = true,
    val keepLicensedForever: Boolean = false,
) {
    fun validate(): ValidationReport {
        val issues = IssueCollector()
        if (minKeepDays < 0) issues.error("retention.minKeep", "minKeepDays", "negative")
        if (trashGraceDays < 0) issues.error("retention.grace", "trashGraceDays", "negative")
        if (originalMinKeepDays < minKeepDays) {
            issues.warning(
                "retention.original",
                "originalMinKeepDays",
                "originals kept less than the general minimum",
            )
        }
        return issues.build()
    }
}

/** One lifecycle decision for one asset. */
data class LifecycleDecision(
    val assetId: AssetId,
    val ruleId: String,
    val action: LifecycleAction,
    val fromTier: StorageTier?,
    val toTier: StorageTier?,
    val reason: String,
    val estimatedMonthlySavingCents: Double,
)

object LifecycleEngine {
    /** Sensible default policy set for a video factory catalog. */
    fun defaultRules(): List<LifecycleRule> =
        listOf(
            LifecycleRule(
                id = "purge-old-trash",
                action = LifecycleAction.PURGE,
                statuses = setOf(AssetStatus.TRASHED),
                minIdleDays = 30,
            ),
            LifecycleRule(
                id = "derived-to-cold",
                action = LifecycleAction.MOVE_TO_TIER,
                targetTier = StorageTier.COLD,
                roles =
                    setOf(
                        AssetRole.PROXY,
                        AssetRole.TRANSCODE,
                        AssetRole.SPRITE,
                        AssetRole.WAVEFORM,
                        AssetRole.PREVIEW,
                    ),
                minIdleDays = 90,
            ),
            LifecycleRule(
                id = "idle-originals-to-warm",
                action = LifecycleAction.MOVE_TO_TIER,
                targetTier = StorageTier.WARM,
                roles = setOf(AssetRole.ORIGINAL),
                minIdleDays = 60,
            ),
            LifecycleRule(
                id = "very-idle-to-cold",
                action = LifecycleAction.MOVE_TO_TIER,
                targetTier = StorageTier.COLD,
                minIdleDays = 365,
            ),
            LifecycleRule(
                id = "ancient-to-archive",
                action = LifecycleAction.MOVE_TO_TIER,
                targetTier = StorageTier.ARCHIVE,
                minIdleDays = 730,
                minAgeDays = 730,
            ),
            LifecycleRule(
                id = "quarantine-review",
                action = LifecycleAction.NOTIFY,
                statuses = setOf(AssetStatus.QUARANTINED),
                minAgeDays = 14,
            ),
        )

    /**
     * Evaluates rules over assets. Retention policy vetoes destructive
     * actions; tier moves only happen towards colder tiers unless a rule
     * explicitly targets a hotter one for recently accessed assets.
     */
    fun evaluate(
        assets: List<AssetRecord>,
        placements: Map<AssetId, TierPlacement>,
        rules: List<LifecycleRule>,
        retention: RetentionPolicy,
        nowMs: Long,
    ): List<LifecycleDecision> {
        val decisions = ArrayList<LifecycleDecision>()
        for (asset in assets) {
            if (asset.status == AssetStatus.PURGED) continue
            val placement = placements[asset.id]
            for (rule in rules) {
                if (!rule.matches(asset, nowMs)) continue
                val decision = decide(asset, placement, rule, retention, nowMs)
                if (decision != null) {
                    decisions.add(decision)
                    break
                }
            }
        }
        return decisions.sortedWith(
            compareByDescending<LifecycleDecision> { it.estimatedMonthlySavingCents }
                .thenBy { it.assetId.value },
        )
    }

    private fun decide(
        asset: AssetRecord,
        placement: TierPlacement?,
        rule: LifecycleRule,
        retention: RetentionPolicy,
        nowMs: Long,
    ): LifecycleDecision? {
        val fromTier = placement?.tier ?: StorageTier.HOT
        when (rule.action) {
            LifecycleAction.PURGE -> {
                if (asset.legalHold) return null
                if (retention.keepPinnedForever && asset.pinned) return null
                if (asset.ageDays(nowMs) < retention.minKeepDays) return null
                if (asset.status == AssetStatus.TRASHED &&
                    asset.idleDays(nowMs) < retention.trashGraceDays
                ) {
                    return null
                }
                if (asset.isOriginal && asset.ageDays(nowMs) < retention.originalMinKeepDays) {
                    return null
                }
                return LifecycleDecision(
                    asset.id,
                    rule.id,
                    rule.action,
                    fromTier,
                    null,
                    "retention expired for ${asset.name}",
                    fromTier.monthlyCostCents(asset.sizeBytes),
                )
            }
            LifecycleAction.TRASH -> {
                if (asset.legalHold) return null
                if (retention.keepPinnedForever && asset.pinned) return null
                if (asset.ageDays(nowMs) < retention.minKeepDays) return null
                if (asset.isOriginal && asset.ageDays(nowMs) < retention.originalMinKeepDays) {
                    return null
                }
                if (retention.keepLicensedForever && asset.licenseId != null) return null
                return LifecycleDecision(
                    asset.id,
                    rule.id,
                    rule.action,
                    fromTier,
                    null,
                    "idle ${asset.idleDays(nowMs)}d, moved to trash",
                    0.0,
                )
            }
            LifecycleAction.MOVE_TO_TIER -> {
                val target = rule.targetTier ?: return null
                if (target == fromTier) return null
                if (target.isHotterThan(fromTier) && asset.idleDays(nowMs) > 7) {
                    // Only reheat assets that are actually being used.
                    return null
                }
                val saving =
                    fromTier.monthlyCostCents(asset.sizeBytes) -
                        target.monthlyCostCents(asset.sizeBytes)
                return LifecycleDecision(
                    asset.id,
                    rule.id,
                    rule.action,
                    fromTier,
                    target,
                    "idle ${asset.idleDays(nowMs)}d: $fromTier -> $target",
                    saving,
                )
            }
            LifecycleAction.NOTIFY -> {
                return LifecycleDecision(
                    asset.id,
                    rule.id,
                    rule.action,
                    fromTier,
                    fromTier,
                    "needs review: ${asset.name} (${asset.status})",
                    0.0,
                )
            }
        }
    }

    /** Total monthly saving of a decision set, in cents. */
    fun totalMonthlySavingCents(decisions: List<LifecycleDecision>): Double = decisions.sumOf { it.estimatedMonthlySavingCents }
}

/** Per-account storage quota and usage. */
data class StorageQuota(
    val accountId: String,
    val limitBytes: Long,
    val softLimitRatio: Double = 0.9,
) {
    init {
        require(limitBytes >= 0) { "negative quota" }
        require(softLimitRatio in 0.0..1.0) { "soft limit ratio out of range" }
    }

    fun usageRatio(usedBytes: Long): Double = if (limitBytes == 0L) 1.0 else usedBytes.toDouble() / limitBytes

    fun remainingBytes(usedBytes: Long): Long = maxOf(0L, limitBytes - usedBytes)

    fun isOverSoftLimit(usedBytes: Long): Boolean = usageRatio(usedBytes) >= softLimitRatio

    fun isOverHardLimit(usedBytes: Long): Boolean = usedBytes > limitBytes

    /** Whether adding [additionalBytes] fits, and by how much it overflows. */
    fun checkAddition(
        usedBytes: Long,
        additionalBytes: Long,
    ): AssetResult<Long> {
        val projected = usedBytes + additionalBytes
        return if (projected <= limitBytes) {
            AssetResult.ok(limitBytes - projected)
        } else {
            AssetResult.err(
                AssetErrorCode.QUOTA_EXCEEDED,
                "quota exceeded by ${ByteSize(projected - limitBytes).human()}",
                listOf(
                    "used=${ByteSize(usedBytes).human()}",
                    "limit=${ByteSize(limitBytes).human()}",
                    "addition=${ByteSize(additionalBytes).human()}",
                ),
            )
        }
    }
}

/** Usage breakdown by tier/kind/status for one account. */
data class UsageReport(
    val accountId: String,
    val totalBytes: Long,
    val assetCount: Int,
    val bytesByTier: Map<StorageTier, Long>,
    val bytesByKind: Map<MediaKind, Long>,
    val bytesByStatus: Map<AssetStatus, Long>,
    val monthlyCostCents: Double,
    val deduplicatedBytes: Long,
) {
    fun costByTierCents(): Map<StorageTier, Double> = bytesByTier.mapValues { (tier, bytes) -> tier.monthlyCostCents(bytes) }

    fun summaryLine(): String =
        "$accountId: $assetCount assets, ${ByteSize(totalBytes).human()}, " +
            "${"%.2f".format(monthlyCostCents / 100.0)} USD/month"
}

object UsageAccounting {
    fun report(
        accountId: String,
        assets: List<AssetRecord>,
        placements: Map<AssetId, TierPlacement>,
    ): UsageReport {
        val scope = assets.filter { it.accountId == accountId && it.status != AssetStatus.PURGED }
        val bytesByTier = HashMap<StorageTier, Long>()
        val bytesByKind = HashMap<MediaKind, Long>()
        val bytesByStatus = HashMap<AssetStatus, Long>()
        var monthlyCost = 0.0
        for (asset in scope) {
            val tier = placements[asset.id]?.tier ?: StorageTier.HOT
            val replicas = placements[asset.id]?.replicas ?: 1
            bytesByTier[tier] = (bytesByTier[tier] ?: 0L) + asset.sizeBytes
            bytesByKind[asset.kind] = (bytesByKind[asset.kind] ?: 0L) + asset.sizeBytes
            bytesByStatus[asset.status] = (bytesByStatus[asset.status] ?: 0L) + asset.sizeBytes
            monthlyCost += tier.monthlyCostCents(asset.sizeBytes) * replicas
        }
        val dedup = DedupIndex()
        for (asset in scope) dedup.register(asset.id, asset.hash, asset.sizeBytes)
        return UsageReport(
            accountId = accountId,
            totalBytes = scope.sumOf { it.sizeBytes },
            assetCount = scope.size,
            bytesByTier = bytesByTier,
            bytesByKind = bytesByKind,
            bytesByStatus = bytesByStatus,
            monthlyCostCents = monthlyCost,
            deduplicatedBytes = dedup.storedBytes(),
        )
    }

    /**
     * Linear-regression growth forecast from (timestampMs, usedBytes)
     * samples. Returns projected bytes at [atMs], or null with <2 samples.
     */
    fun forecastBytes(
        samples: List<Pair<Long, Long>>,
        atMs: Long,
    ): Long? {
        if (samples.size < 2) return null
        val sorted = samples.sortedBy { it.first }
        val t0 = sorted.first().first
        val xs = sorted.map { (it.first - t0).toDouble() / DAY_MS }
        val ys = sorted.map { it.second.toDouble() }
        val n = xs.size
        val meanX = xs.average()
        val meanY = ys.average()
        var numerator = 0.0
        var denominator = 0.0
        for (i in 0 until n) {
            numerator += (xs[i] - meanX) * (ys[i] - meanY)
            denominator += (xs[i] - meanX) * (xs[i] - meanX)
        }
        if (denominator == 0.0) return sorted.last().second
        val slopePerDay = numerator / denominator
        val intercept = meanY - slopePerDay * meanX
        val targetDays = (atMs - t0).toDouble() / DAY_MS
        return maxOf(0L, (intercept + slopePerDay * targetDays).roundToLong())
    }

    /** Days until quota exhaustion at the observed growth rate; null if flat. */
    fun daysUntilQuota(
        samples: List<Pair<Long, Long>>,
        quotaBytes: Long,
        nowMs: Long,
    ): Long? {
        val current = forecastBytes(samples, nowMs) ?: return null
        if (current >= quotaBytes) return 0
        val in30Days = forecastBytes(samples, nowMs + 30 * DAY_MS) ?: return null
        val perDay = (in30Days - current) / 30.0
        if (perDay <= 0) return null
        return ((quotaBytes - current) / perDay).roundToLong()
    }

    /** Compound growth projection for capacity planning. */
    fun compoundProjection(
        currentBytes: Long,
        monthlyGrowthRatio: Double,
        months: Int,
    ): Long {
        require(months >= 0) { "negative months" }
        return (currentBytes * (1.0 + monthlyGrowthRatio).pow(months)).roundToLong()
    }
}

/**
 * Eviction scoring for freeing space under quota pressure. Higher score =
 * better eviction candidate (large, idle, derived, rarely accessed).
 */
object EvictionPlanner {
    fun score(
        asset: AssetRecord,
        nowMs: Long,
    ): Double {
        if (asset.pinned || asset.legalHold) return Double.NEGATIVE_INFINITY
        if (asset.status == AssetStatus.PURGED) return Double.NEGATIVE_INFINITY
        val sizeScore = kotlin.math.ln(1.0 + asset.sizeBytes.toDouble()) / kotlin.math.ln(10.0)
        val idleScore = minOf(asset.idleDays(nowMs), 730L).toDouble() / 365.0
        val accessPenalty = kotlin.math.ln(1.0 + asset.accessCount.toDouble())
        val roleBonus =
            when (asset.role) {
                AssetRole.ORIGINAL -> 0.0
                AssetRole.PROXY, AssetRole.TRANSCODE, AssetRole.PREVIEW -> 2.0
                AssetRole.SPRITE, AssetRole.WAVEFORM -> 1.5
                AssetRole.THUMBNAIL, AssetRole.POSTER -> 1.0
                else -> 0.5
            }
        val projectPenalty = if (asset.projectIds.isNotEmpty()) 3.0 else 0.0
        return sizeScore + idleScore * 2.0 + roleBonus - accessPenalty - projectPenalty
    }

    /**
     * Greedy selection of assets to evict (trash) to free at least
     * [bytesToFree], best candidates first. Originals are only included
     * when [allowOriginals] is set.
     */
    fun planEviction(
        assets: List<AssetRecord>,
        bytesToFree: Long,
        nowMs: Long,
        allowOriginals: Boolean = false,
    ): List<AssetRecord> {
        if (bytesToFree <= 0) return emptyList()
        val candidates =
            assets
                .filter { it.status == AssetStatus.ACTIVE || it.status == AssetStatus.ARCHIVED }
                .filter { allowOriginals || !it.isOriginal }
                .map { it to score(it, nowMs) }
                .filter { it.second != Double.NEGATIVE_INFINITY }
                .sortedByDescending { it.second }
        val selected = ArrayList<AssetRecord>()
        var freed = 0L
        for ((asset, _) in candidates) {
            if (freed >= bytesToFree) break
            selected.add(asset)
            freed += asset.sizeBytes
        }
        return selected
    }
}

/** Restore planning for archived assets (cost + wait estimate). */
data class RestoreEstimate(
    val assetId: AssetId,
    val fromTier: StorageTier,
    val sizeBytes: Long,
    val waitMs: Long,
    val retrievalCostCents: Double,
)

object RestorePlanner {
    /** Indicative retrieval price per GiB in USD cents by tier. */
    private val retrievalCentsPerGib =
        mapOf(
            StorageTier.HOT to 0.0,
            StorageTier.WARM to 1.0,
            StorageTier.COLD to 3.0,
            StorageTier.ARCHIVE to 2.5,
        )

    fun estimate(
        asset: AssetRecord,
        placement: TierPlacement?,
    ): RestoreEstimate {
        val tier = placement?.tier ?: StorageTier.HOT
        val cost = ByteSize(asset.sizeBytes).gib * (retrievalCentsPerGib[tier] ?: 0.0)
        return RestoreEstimate(
            assetId = asset.id,
            fromTier = tier,
            sizeBytes = asset.sizeBytes,
            waitMs = tier.retrievalLatencyMs,
            retrievalCostCents = cost,
        )
    }

    fun estimateBatch(
        assets: List<AssetRecord>,
        placements: Map<AssetId, TierPlacement>,
    ): List<RestoreEstimate> = assets.map { estimate(it, placements[it.id]) }

    /** Assets that must be restored before a render can start. */
    fun blockingRestores(
        assets: List<AssetRecord>,
        placements: Map<AssetId, TierPlacement>,
    ): List<RestoreEstimate> = estimateBatch(assets, placements).filter { it.fromTier.ordinal >= StorageTier.COLD.ordinal }
}
