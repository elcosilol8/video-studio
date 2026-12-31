package com.rotalex.videostudio.core.engine.assets2

/**
 * Catalog health, license-risk and storage reports: the read-only analytics
 * layer over catalog + licenses + placements + usage graph. Reports render
 * to Markdown for humans and to plain maps for JSON APIs.
 */

/** One scored health dimension, 0 (bad) .. 100 (perfect). */
data class HealthDimension(
    val name: String,
    val score: Int,
    val detail: String,
)

data class CatalogHealthReport(
    val accountId: String,
    val generatedAtMs: Long,
    val assetCount: Int,
    val dimensions: List<HealthDimension>,
    val findings: List<String>,
) {
    val overallScore: Int
        get() =
            if (dimensions.isEmpty()) {
                100
            } else {
                dimensions.sumOf { it.score } / dimensions.size
            }

    val grade: String
        get() =
            when {
                overallScore >= 90 -> "A"
                overallScore >= 75 -> "B"
                overallScore >= 60 -> "C"
                overallScore >= 40 -> "D"
                else -> "F"
            }

    fun toMarkdown(): String {
        val sb = StringBuilder()
        sb.append("# Catalog health: ").append(accountId).append('\n')
        sb
            .append("Assets: ")
            .append(assetCount)
            .append(" | Score: ")
            .append(overallScore)
            .append(" (")
            .append(grade)
            .append(")\n\n")
        sb.append("| Dimension | Score | Detail |\n|---|---:|---|\n")
        for (dimension in dimensions) {
            sb
                .append("| ")
                .append(dimension.name)
                .append(" | ")
                .append(dimension.score)
                .append(" | ")
                .append(dimension.detail)
                .append(" |\n")
        }
        if (findings.isNotEmpty()) {
            sb.append("\n## Findings\n")
            for (finding in findings) sb.append("- ").append(finding).append('\n')
        }
        return sb.toString()
    }

    fun toJson(): Map<String, Any?> =
        linkedMapOf(
            "accountId" to accountId,
            "generatedAtMs" to generatedAtMs,
            "assetCount" to assetCount,
            "overallScore" to overallScore,
            "grade" to grade,
            "dimensions" to
                dimensions.map {
                    linkedMapOf<String, Any?>(
                        "name" to it.name,
                        "score" to it.score,
                        "detail" to it.detail,
                    )
                },
            "findings" to findings,
        )
}

object CatalogHealth {
    fun report(
        accountId: String,
        catalog: AssetCatalog,
        licensesById: Map<LicenseId, LicenseRecord>,
        graph: UsageGraph,
        nowMs: Long,
    ): CatalogHealthReport {
        val assets = catalog.all().filter { it.accountId == accountId }
        val findings = ArrayList<String>()
        if (assets.isEmpty()) {
            return CatalogHealthReport(
                accountId,
                nowMs,
                0,
                listOf(HealthDimension("empty", 100, "no assets")),
                listOf("catalog is empty"),
            )
        }
        val dimensions = ArrayList<HealthDimension>()

        // Licensing coverage.
        val unlicensed = ComplianceChecker.unlicensedAssets(assets, licensesById)
        val licensedRatio = 1.0 - unlicensed.size.toDouble() / assets.size
        dimensions.add(
            HealthDimension(
                "licensing",
                (licensedRatio * 100).toInt(),
                "${assets.size - unlicensed.size}/${assets.size} assets licensed",
            ),
        )
        if (unlicensed.isNotEmpty()) {
            findings.add("${unlicensed.size} asset(s) without a known license")
        }

        // Tagging coverage.
        val tagged = assets.count { it.tags.isNotEmpty() }
        dimensions.add(
            HealthDimension(
                "tagging",
                tagged * 100 / assets.size,
                "$tagged/${assets.size} assets tagged",
            ),
        )

        // Description coverage.
        val described = assets.count { it.description.isNotBlank() }
        dimensions.add(
            HealthDimension(
                "descriptions",
                described * 100 / assets.size,
                "$described/${assets.size} assets described",
            ),
        )

        // Duplication waste.
        val stats = catalog.stats(accountId)
        val dedupScore =
            if (stats.totalBytes == 0L) {
                100
            } else {
                (100 - (stats.dedupRatio * 200).toInt()).coerceIn(0, 100)
            }
        dimensions.add(
            HealthDimension(
                "deduplication",
                dedupScore,
                "${ByteSize(stats.duplicateBytes).human()} duplicated of " +
                    ByteSize(stats.totalBytes).human(),
            ),
        )
        if (stats.duplicateBytes > 0) {
            findings.add(
                "deduplication could reclaim ${ByteSize(stats.duplicateBytes).human()}",
            )
        }

        // Quarantine backlog.
        val quarantined = assets.count { it.status == AssetStatus.QUARANTINED }
        val quarantineScore = (100 - quarantined * 5).coerceIn(0, 100)
        dimensions.add(
            HealthDimension(
                "quarantine",
                quarantineScore,
                "$quarantined asset(s) quarantined",
            ),
        )
        if (quarantined > 0) findings.add("$quarantined asset(s) waiting in quarantine")

        // Orphans.
        val orphans = graph.orphans(catalog).filter { it.accountId == accountId }
        val orphanScore = (100 - orphans.size * 100 / assets.size).coerceIn(0, 100)
        dimensions.add(
            HealthDimension(
                "usage",
                orphanScore,
                "${orphans.size} original(s) not referenced by any project",
            ),
        )

        // Broken lineage.
        val broken =
            ImpactAnalysis
                .brokenLineage(catalog)
                .filter { it.accountId == accountId }
        dimensions.add(
            HealthDimension(
                "lineage",
                if (broken.isEmpty()) 100 else 40,
                "${broken.size} asset(s) with missing parent",
            ),
        )
        if (broken.isNotEmpty()) {
            findings.add("${broken.size} derived asset(s) lost their parent")
        }

        // Expiring licenses.
        val expiring =
            ComplianceChecker.expiringLicenses(
                licensesById.values,
                nowMs,
                withinDays = 90,
            )
        dimensions.add(
            HealthDimension(
                "license-expiry",
                (100 - expiring.size * 10).coerceIn(0, 100),
                "${expiring.size} license(s) expiring within 90 days",
            ),
        )
        for ((license, days) in expiring.take(5)) {
            findings.add("license '${license.name}' expires in $days day(s)")
        }

        return CatalogHealthReport(accountId, nowMs, assets.size, dimensions, findings)
    }
}

/** License risk summary for one account. */
data class LicenseRiskReport(
    val totalAssets: Int,
    val unlicensed: Int,
    val nonCommercialOnly: Int,
    val attributionRequired: Int,
    val shareAlike: Int,
    val expiringSoon: Int,
    val expired: Int,
    val byFamily: Map<LicenseFamily, Int>,
) {
    /** Assets that block a commercial publish today. */
    val commercialBlockers: Int get() = unlicensed + nonCommercialOnly + expired

    fun toMarkdown(): String {
        val sb = StringBuilder()
        sb.append("# License risk\n")
        sb.append("- Assets: ").append(totalAssets).append('\n')
        sb.append("- Unlicensed/unknown: ").append(unlicensed).append('\n')
        sb.append("- Non-commercial only: ").append(nonCommercialOnly).append('\n')
        sb.append("- Attribution required: ").append(attributionRequired).append('\n')
        sb.append("- Share-alike: ").append(shareAlike).append('\n')
        sb.append("- Expiring within 90 days: ").append(expiringSoon).append('\n')
        sb.append("- Expired: ").append(expired).append('\n')
        sb.append("- Commercial blockers: ").append(commercialBlockers).append('\n')
        if (byFamily.isNotEmpty()) {
            sb.append("\n| Family | Assets |\n|---|---:|\n")
            for ((family, count) in byFamily.entries.sortedByDescending { it.value }) {
                sb
                    .append("| ")
                    .append(family.name)
                    .append(" | ")
                    .append(count)
                    .append(" |\n")
            }
        }
        return sb.toString()
    }
}

object LicenseRisk {
    fun report(
        assets: List<AssetRecord>,
        licensesById: Map<LicenseId, LicenseRecord>,
        nowMs: Long,
    ): LicenseRiskReport {
        var unlicensed = 0
        var nonCommercial = 0
        var attribution = 0
        var shareAlike = 0
        var expiring = 0
        var expired = 0
        val byFamily = HashMap<LicenseFamily, Int>()
        for (asset in assets) {
            val license = asset.licenseId?.let { licensesById[it] }
            if (license == null || license.family == LicenseFamily.UNKNOWN) {
                unlicensed++
                byFamily[LicenseFamily.UNKNOWN] =
                    (byFamily[LicenseFamily.UNKNOWN] ?: 0) + 1
                continue
            }
            byFamily[license.family] = (byFamily[license.family] ?: 0) + 1
            if (!license.commercialUse) nonCommercial++
            if (license.attributionRequired) attribution++
            if (license.shareAlike) shareAlike++
            if (license.isExpired(nowMs)) {
                expired++
            } else {
                val days = license.daysUntilExpiry(nowMs)
                if (days != null && days <= 90) expiring++
            }
        }
        return LicenseRiskReport(
            totalAssets = assets.size,
            unlicensed = unlicensed,
            nonCommercialOnly = nonCommercial,
            attributionRequired = attribution,
            shareAlike = shareAlike,
            expiringSoon = expiring,
            expired = expired,
            byFamily = byFamily,
        )
    }
}

/** Storage report combining usage, quota and lifecycle opportunities. */
data class StorageReport(
    val usage: UsageReport,
    val quota: StorageQuota?,
    val quotaUsedRatio: Double?,
    val lifecycleDecisions: List<LifecycleDecision>,
    val potentialMonthlySavingCents: Double,
) {
    fun toMarkdown(): String {
        val sb = StringBuilder()
        sb.append("# Storage: ").append(usage.accountId).append('\n')
        sb.append("- Assets: ").append(usage.assetCount).append('\n')
        sb
            .append("- Total: ")
            .append(ByteSize(usage.totalBytes).human())
            .append(" (deduplicated: ")
            .append(ByteSize(usage.deduplicatedBytes).human())
            .append(")\n")
        sb
            .append("- Monthly cost: ")
            .append(String.format(java.util.Locale.US, "%.2f", usage.monthlyCostCents / 100.0))
            .append(" USD\n")
        if (quota != null && quotaUsedRatio != null) {
            sb
                .append("- Quota: ")
                .append(ByteSize(quota.limitBytes).human())
                .append(" (")
                .append((quotaUsedRatio * 100).toInt())
                .append("% used)\n")
        }
        if (usage.bytesByTier.isNotEmpty()) {
            sb.append("\n| Tier | Size | USD/month |\n|---|---|---:|\n")
            for ((tier, bytes) in usage.bytesByTier.entries.sortedBy { it.key.ordinal }) {
                sb
                    .append("| ")
                    .append(tier.id)
                    .append(" | ")
                    .append(ByteSize(bytes).human())
                    .append(" | ")
                    .append(
                        String.format(
                            java.util.Locale.US,
                            "%.2f",
                            tier.monthlyCostCents(bytes) / 100.0,
                        ),
                    ).append(" |\n")
            }
        }
        if (lifecycleDecisions.isNotEmpty()) {
            sb
                .append("\nLifecycle opportunities: ")
                .append(lifecycleDecisions.size)
                .append(" action(s), potential saving ")
                .append(
                    String.format(
                        java.util.Locale.US,
                        "%.2f",
                        potentialMonthlySavingCents / 100.0,
                    ),
                ).append(" USD/month\n")
        }
        return sb.toString()
    }
}

object StorageReports {
    fun report(
        accountId: String,
        catalog: AssetCatalog,
        placements: Map<AssetId, TierPlacement>,
        quota: StorageQuota?,
        rules: List<LifecycleRule> = LifecycleEngine.defaultRules(),
        retention: RetentionPolicy = RetentionPolicy(),
        nowMs: Long,
    ): StorageReport {
        val assets = catalog.all().filter { it.accountId == accountId }
        val usage = UsageAccounting.report(accountId, catalog.all(), placements)
        val decisions =
            LifecycleEngine.evaluate(
                assets,
                placements,
                rules,
                retention,
                nowMs,
            )
        return StorageReport(
            usage = usage,
            quota = quota,
            quotaUsedRatio = quota?.usageRatio(usage.totalBytes),
            lifecycleDecisions = decisions,
            potentialMonthlySavingCents =
                LifecycleEngine.totalMonthlySavingCents(decisions),
        )
    }
}

/** Duplicate-content report with reclaimable bytes per group. */
data class DuplicateReport(
    val groups: List<DuplicateGroup>,
    val totalWastedBytes: Long,
) {
    fun toMarkdown(): String {
        val sb = StringBuilder()
        sb.append("# Duplicates\n")
        sb
            .append(groups.size)
            .append(" group(s), ")
            .append(ByteSize(totalWastedBytes).human())
            .append(" reclaimable\n")
        for (group in groups.take(20)) {
            sb
                .append("- ")
                .append(group.hash.short())
                .append(": ")
                .append(group.assetIds.size)
                .append(" copies, ")
                .append(ByteSize(group.wastedBytes).human())
                .append(" wasted\n")
        }
        return sb.toString()
    }
}

object DuplicateReports {
    fun report(
        catalog: AssetCatalog,
        accountId: String? = null,
    ): DuplicateReport {
        val index = DedupIndex()
        val scope =
            catalog
                .all()
                .filter { accountId == null || it.accountId == accountId }
                .filter { it.status != AssetStatus.PURGED }
                .sortedBy { it.createdAtMs }
        for (asset in scope) index.register(asset.id, asset.hash, asset.sizeBytes)
        val groups = index.duplicateGroups()
        return DuplicateReport(groups, groups.sumOf { it.wastedBytes })
    }
}
