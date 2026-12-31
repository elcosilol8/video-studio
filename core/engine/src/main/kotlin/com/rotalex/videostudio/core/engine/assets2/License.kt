package com.rotalex.videostudio.core.engine.assets2

/**
 * License and attribution tracking with compliance checks.
 *
 * The model is deliberately explicit (boolean rights + numeric limits)
 * instead of parsing legal text: the catalog stores what a human or a stock
 * provider asserted, and [ComplianceChecker] evaluates a concrete use
 * against it. Built-in templates cover the licenses a video factory meets
 * in practice; they are summaries, not legal advice.
 */

/** Family of a license, for grouping and default expectations. */
enum class LicenseFamily {
    PUBLIC_DOMAIN,
    PERMISSIVE,
    COPYLEFT,
    CREATIVE_COMMONS,
    STOCK_ROYALTY_FREE,
    STOCK_RIGHTS_MANAGED,
    PROPRIETARY,
    UNKNOWN,
}

/** A concrete license grant attached to one or more assets. */
data class LicenseRecord(
    val id: LicenseId,
    val spdxId: String?,
    val name: String,
    val family: LicenseFamily,
    val licensor: String = "",
    val attributionName: String = "",
    val attributionUrl: String? = null,
    val sourceUrl: String? = null,
    val commercialUse: Boolean,
    val modificationAllowed: Boolean,
    val distributionAllowed: Boolean,
    val attributionRequired: Boolean,
    val shareAlike: Boolean = false,
    val noDerivatives: Boolean = false,
    val patentGrant: Boolean = false,
    val trademarkUse: Boolean = false,
    /** ISO country codes where use is allowed; empty means worldwide. */
    val territories: Set<String> = emptySet(),
    /** ISO country codes explicitly excluded. */
    val excludedTerritories: Set<String> = emptySet(),
    /** Epoch ms when the grant expires; null means perpetual. */
    val expiresAtMs: Long? = null,
    /** Maximum number of published works using the asset; null = unlimited. */
    val maxUses: Int? = null,
    /** Maximum audience size (views/copies) covered; null = unlimited. */
    val maxAudience: Long? = null,
    /** Maximum seats (team members) covered; null = unlimited. */
    val maxSeats: Int? = null,
    /** Media where use is allowed (e.g. "online", "broadcast"); empty = all. */
    val allowedMedia: Set<String> = emptySet(),
    val resaleAllowed: Boolean = false,
    val standaloneRedistributionAllowed: Boolean = false,
    val notes: String = "",
    val purchasedAtMs: Long? = null,
    val priceCents: Long? = null,
    val currency: String? = null,
) {
    fun isExpired(nowMs: Long): Boolean = expiresAtMs != null && nowMs >= expiresAtMs

    fun daysUntilExpiry(nowMs: Long): Long? = expiresAtMs?.let { daysBetween(nowMs, it) }

    fun territoryAllowed(countryCode: String?): Boolean {
        if (countryCode == null) return true
        val code = countryCode.uppercase()
        if (code in excludedTerritories.map { it.uppercase() }) return false
        if (territories.isEmpty()) return true
        return code in territories.map { it.uppercase() }
    }

    fun validate(): ValidationReport {
        val issues = IssueCollector()
        if (name.isBlank()) issues.error("license.name", "name", "blank license name")
        if (attributionRequired && attributionName.isBlank() && licensor.isBlank()) {
            issues.warning(
                "license.attribution.missing",
                "attributionName",
                "attribution required but no name to credit",
            )
        }
        if (noDerivatives && modificationAllowed) {
            issues.error("license.contradiction", "noDerivatives", "ND license cannot allow modification")
        }
        if (maxUses != null && maxUses <= 0) issues.error("license.maxUses", "maxUses", "must be positive")
        if (maxAudience != null && maxAudience <= 0) {
            issues.error("license.maxAudience", "maxAudience", "must be positive")
        }
        if (maxSeats != null && maxSeats <= 0) issues.error("license.maxSeats", "maxSeats", "must be positive")
        if (priceCents != null && priceCents < 0) issues.error("license.price", "priceCents", "negative price")
        if (priceCents != null && currency == null) {
            issues.warning("license.currency", "currency", "price without currency")
        }
        for (code in territories + excludedTerritories) {
            if (!Regex("[A-Za-z]{2}").matches(code)) {
                issues.error("license.territory", "territories", "invalid country code '$code'")
            }
        }
        val overlap =
            territories
                .map { it.uppercase() }
                .intersect(excludedTerritories.map { it.uppercase() }.toSet())
        if (overlap.isNotEmpty()) {
            issues.error("license.territory.overlap", "territories", "territory both allowed and excluded: $overlap")
        }
        return issues.build()
    }
}

/** Built-in license templates (summaries of the public license terms). */
object LicenseCatalog {
    private fun template(
        id: String,
        spdx: String?,
        name: String,
        family: LicenseFamily,
        commercial: Boolean = true,
        modification: Boolean = true,
        distribution: Boolean = true,
        attribution: Boolean = true,
        shareAlike: Boolean = false,
        noDerivatives: Boolean = false,
        patent: Boolean = false,
    ): LicenseRecord =
        LicenseRecord(
            id = LicenseId(id),
            spdxId = spdx,
            name = name,
            family = family,
            commercialUse = commercial,
            modificationAllowed = modification,
            distributionAllowed = distribution,
            attributionRequired = attribution,
            shareAlike = shareAlike,
            noDerivatives = noDerivatives,
            patentGrant = patent,
        )

    val templates: List<LicenseRecord> =
        listOf(
            template(
                "cc0-1.0",
                "CC0-1.0",
                "CC0 1.0 Universal",
                LicenseFamily.PUBLIC_DOMAIN,
                attribution = false,
            ),
            template(
                "public-domain",
                null,
                "Public Domain",
                LicenseFamily.PUBLIC_DOMAIN,
                attribution = false,
            ),
            template("mit", "MIT", "MIT License", LicenseFamily.PERMISSIVE),
            template(
                "apache-2.0",
                "Apache-2.0",
                "Apache License 2.0",
                LicenseFamily.PERMISSIVE,
                patent = true,
            ),
            template("bsd-2-clause", "BSD-2-Clause", "BSD 2-Clause", LicenseFamily.PERMISSIVE),
            template("bsd-3-clause", "BSD-3-Clause", "BSD 3-Clause", LicenseFamily.PERMISSIVE),
            template("isc", "ISC", "ISC License", LicenseFamily.PERMISSIVE),
            template("zlib", "Zlib", "zlib License", LicenseFamily.PERMISSIVE),
            template("ofl-1.1", "OFL-1.1", "SIL Open Font License 1.1", LicenseFamily.PERMISSIVE),
            template(
                "mpl-2.0",
                "MPL-2.0",
                "Mozilla Public License 2.0",
                LicenseFamily.COPYLEFT,
                shareAlike = true,
                patent = true,
            ),
            template(
                "gpl-3.0",
                "GPL-3.0-only",
                "GNU GPL v3",
                LicenseFamily.COPYLEFT,
                shareAlike = true,
                patent = true,
            ),
            template(
                "lgpl-3.0",
                "LGPL-3.0-only",
                "GNU LGPL v3",
                LicenseFamily.COPYLEFT,
                shareAlike = true,
                patent = true,
            ),
            template(
                "agpl-3.0",
                "AGPL-3.0-only",
                "GNU AGPL v3",
                LicenseFamily.COPYLEFT,
                shareAlike = true,
                patent = true,
            ),
            template(
                "cc-by-4.0",
                "CC-BY-4.0",
                "Creative Commons Attribution 4.0",
                LicenseFamily.CREATIVE_COMMONS,
            ),
            template(
                "cc-by-sa-4.0",
                "CC-BY-SA-4.0",
                "Creative Commons Attribution-ShareAlike 4.0",
                LicenseFamily.CREATIVE_COMMONS,
                shareAlike = true,
            ),
            template(
                "cc-by-nc-4.0",
                "CC-BY-NC-4.0",
                "Creative Commons Attribution-NonCommercial 4.0",
                LicenseFamily.CREATIVE_COMMONS,
                commercial = false,
            ),
            template(
                "cc-by-nc-sa-4.0",
                "CC-BY-NC-SA-4.0",
                "Creative Commons Attribution-NonCommercial-ShareAlike 4.0",
                LicenseFamily.CREATIVE_COMMONS,
                commercial = false,
                shareAlike = true,
            ),
            template(
                "cc-by-nd-4.0",
                "CC-BY-ND-4.0",
                "Creative Commons Attribution-NoDerivatives 4.0",
                LicenseFamily.CREATIVE_COMMONS,
                modification = false,
                noDerivatives = true,
            ),
            template(
                "cc-by-nc-nd-4.0",
                "CC-BY-NC-ND-4.0",
                "Creative Commons Attribution-NonCommercial-NoDerivatives 4.0",
                LicenseFamily.CREATIVE_COMMONS,
                commercial = false,
                modification = false,
                noDerivatives = true,
            ),
            template(
                "pixabay",
                null,
                "Pixabay Content License",
                LicenseFamily.STOCK_ROYALTY_FREE,
                attribution = false,
            ),
            template(
                "pexels",
                null,
                "Pexels License",
                LicenseFamily.STOCK_ROYALTY_FREE,
                attribution = false,
            ),
            template(
                "unsplash",
                null,
                "Unsplash License",
                LicenseFamily.STOCK_ROYALTY_FREE,
                attribution = false,
            ),
            template(
                "stock-rf-standard",
                null,
                "Stock Royalty-Free (standard)",
                LicenseFamily.STOCK_ROYALTY_FREE,
            ),
            template(
                "stock-rf-extended",
                null,
                "Stock Royalty-Free (extended)",
                LicenseFamily.STOCK_ROYALTY_FREE,
            ),
            template("stock-rm", null, "Stock Rights-Managed", LicenseFamily.STOCK_RIGHTS_MANAGED),
            template(
                "editorial-only",
                null,
                "Editorial Use Only",
                LicenseFamily.STOCK_RIGHTS_MANAGED,
                commercial = false,
            ),
            template(
                "proprietary",
                null,
                "Proprietary / All Rights Reserved",
                LicenseFamily.PROPRIETARY,
                commercial = false,
                modification = false,
                distribution = false,
            ),
            template(
                "unknown",
                null,
                "Unknown License",
                LicenseFamily.UNKNOWN,
                commercial = false,
                modification = false,
                distribution = false,
            ),
        )

    private val byId: Map<String, LicenseRecord> = templates.associateBy { it.id.value }
    private val bySpdx: Map<String, LicenseRecord> =
        templates.mapNotNull { t -> t.spdxId?.let { it.lowercase() to t } }.toMap()

    fun byId(id: LicenseId): LicenseRecord? = byId[id.value]

    fun bySpdx(spdxId: String): LicenseRecord? = bySpdx[spdxId.trim().lowercase()]

    /** Instantiates a template as a concrete grant with licensor details. */
    fun instantiate(
        templateId: String,
        newId: LicenseId,
        licensor: String = "",
        attributionName: String = "",
        attributionUrl: String? = null,
        sourceUrl: String? = null,
        expiresAtMs: Long? = null,
        maxUses: Int? = null,
        maxAudience: Long? = null,
        territories: Set<String> = emptySet(),
    ): AssetResult<LicenseRecord> {
        val base =
            byId[templateId]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "unknown license template: $templateId")
        return AssetResult.ok(
            base.copy(
                id = newId,
                licensor = licensor,
                attributionName = attributionName.ifBlank { licensor },
                attributionUrl = attributionUrl,
                sourceUrl = sourceUrl,
                expiresAtMs = expiresAtMs,
                maxUses = maxUses,
                maxAudience = maxAudience,
                territories = territories,
            ),
        )
    }

    /**
     * Parses a Creative Commons style identifier from free text such as
     * "CC BY-NC-SA 4.0" or "cc-by 3.0". Returns the template id if found.
     */
    fun detectCreativeCommons(text: String): String? {
        val normalized = foldAccents(text).replace(Regex("[^a-z0-9]+"), "-").trim('-')
        if (!normalized.contains("cc")) return null
        val hasBy = normalized.contains("by")
        if (!hasBy && !normalized.contains("cc0")) return null
        if (normalized.contains("cc0")) return "cc0-1.0"
        val nc =
            normalized.contains("-nc") ||
                normalized.contains("noncommercial") ||
                normalized.contains("non-commercial")
        val nd = normalized.contains("-nd") || normalized.contains("noderiv")
        val sa =
            normalized.contains("-sa") ||
                normalized.contains("sharealike") ||
                normalized.contains("share-alike")
        return when {
            nc && nd -> "cc-by-nc-nd-4.0"
            nc && sa -> "cc-by-nc-sa-4.0"
            nc -> "cc-by-nc-4.0"
            nd -> "cc-by-nd-4.0"
            sa -> "cc-by-sa-4.0"
            else -> "cc-by-4.0"
        }
    }
}

/** A concrete intended use of an asset, evaluated by [ComplianceChecker]. */
data class UsageContext(
    val commercial: Boolean,
    val modified: Boolean = false,
    val redistributed: Boolean = true,
    val standalone: Boolean = false,
    val resale: Boolean = false,
    val territory: String? = null,
    val medium: String? = null,
    val audienceSize: Long? = null,
    val seatCount: Int? = null,
    val useIndex: Int = 1,
    val attributionProvided: Boolean = false,
    val atMs: Long,
)

/** One compliance finding. */
data class ComplianceFinding(
    val severity: IssueSeverity,
    val code: String,
    val message: String,
    val assetId: AssetId? = null,
)

/** Result of checking one asset/license against a usage context. */
data class ComplianceVerdict(
    val allowed: Boolean,
    val findings: List<ComplianceFinding>,
    val obligations: List<String>,
) {
    val blockers: List<ComplianceFinding>
        get() = findings.filter { it.severity == IssueSeverity.BLOCKER }
    val warnings: List<ComplianceFinding>
        get() = findings.filter { it.severity == IssueSeverity.WARNING }
}

object ComplianceChecker {
    /** Days before expiry at which a warning is raised. */
    const val EXPIRY_WARNING_DAYS: Long = 30

    fun check(
        asset: AssetRecord,
        license: LicenseRecord?,
        context: UsageContext,
    ): ComplianceVerdict {
        val findings = ArrayList<ComplianceFinding>()
        val obligations = ArrayList<String>()

        fun blocker(
            code: String,
            message: String,
        ) {
            findings.add(ComplianceFinding(IssueSeverity.BLOCKER, code, message, asset.id))
        }

        fun warning(
            code: String,
            message: String,
        ) {
            findings.add(ComplianceFinding(IssueSeverity.WARNING, code, message, asset.id))
        }

        if (license == null) {
            blocker("license.missing", "asset '${asset.name}' has no license record")
            return ComplianceVerdict(false, findings, obligations)
        }
        if (license.family == LicenseFamily.UNKNOWN) {
            blocker("license.unknown", "license of '${asset.name}' is unknown")
        }
        if (context.commercial && !license.commercialUse) {
            blocker("license.noncommercial", "'${license.name}' forbids commercial use")
        }
        if (context.modified && !license.modificationAllowed) {
            blocker("license.no-modification", "'${license.name}' forbids modification")
        }
        if (context.modified && license.noDerivatives) {
            blocker("license.no-derivatives", "'${license.name}' forbids derivative works")
        }
        if (context.redistributed && !license.distributionAllowed) {
            blocker("license.no-distribution", "'${license.name}' forbids distribution")
        }
        if (context.standalone &&
            !license.standaloneRedistributionAllowed &&
            license.family in
            setOf(
                LicenseFamily.STOCK_ROYALTY_FREE,
                LicenseFamily.STOCK_RIGHTS_MANAGED,
            )
        ) {
            blocker(
                "license.standalone",
                "stock license forbids standalone redistribution of '${asset.name}'",
            )
        }
        if (context.resale && !license.resaleAllowed) {
            blocker("license.resale", "'${license.name}' forbids resale")
        }
        if (!license.territoryAllowed(context.territory)) {
            blocker(
                "license.territory",
                "'${license.name}' does not cover territory ${context.territory}",
            )
        }
        if (context.medium != null &&
            license.allowedMedia.isNotEmpty() &&
            context.medium.lowercase() !in license.allowedMedia.map { it.lowercase() }
        ) {
            blocker("license.medium", "'${license.name}' does not cover medium ${context.medium}")
        }
        if (license.isExpired(context.atMs)) {
            blocker("license.expired", "'${license.name}' expired before use date")
        } else {
            val daysLeft = license.daysUntilExpiry(context.atMs)
            if (daysLeft != null && daysLeft <= EXPIRY_WARNING_DAYS) {
                warning("license.expiring", "'${license.name}' expires in $daysLeft day(s)")
            }
        }
        if (license.maxUses != null && context.useIndex > license.maxUses) {
            blocker(
                "license.max-uses",
                "use #${context.useIndex} exceeds limit of ${license.maxUses}",
            )
        } else if (license.maxUses != null && context.useIndex == license.maxUses) {
            warning("license.last-use", "this is the last licensed use")
        }
        if (license.maxAudience != null &&
            context.audienceSize != null &&
            context.audienceSize > license.maxAudience
        ) {
            blocker(
                "license.audience",
                "audience ${context.audienceSize} exceeds licensed ${license.maxAudience}",
            )
        }
        if (license.maxSeats != null &&
            context.seatCount != null &&
            context.seatCount > license.maxSeats
        ) {
            blocker(
                "license.seats",
                "${context.seatCount} seats exceed licensed ${license.maxSeats}",
            )
        }
        if (license.attributionRequired) {
            obligations.add(Attribution.creditLine(asset, license))
            if (!context.attributionProvided) {
                warning("license.attribution", "attribution required but not marked as provided")
            }
        }
        if (license.shareAlike && context.redistributed) {
            obligations.add("Share alike: derivative work must use ${license.name} terms")
        }
        if (license.family == LicenseFamily.COPYLEFT && context.redistributed) {
            obligations.add("Copyleft: corresponding source / license text must accompany distribution")
        }
        val allowed = findings.none { it.severity == IssueSeverity.BLOCKER }
        return ComplianceVerdict(allowed, findings, obligations)
    }

    /** Checks a whole set of assets (e.g. everything in one video). */
    fun checkAll(
        assets: List<AssetRecord>,
        licensesById: Map<LicenseId, LicenseRecord>,
        context: UsageContext,
    ): ComplianceVerdict {
        val findings = ArrayList<ComplianceFinding>()
        val obligations = LinkedHashSet<String>()
        for (asset in assets) {
            val license = asset.licenseId?.let { licensesById[it] }
            val verdict = check(asset, license, context)
            findings.addAll(verdict.findings)
            obligations.addAll(verdict.obligations)
        }
        // Share-alike conflicts: two different SA licenses in one work.
        val shareAlikeLicenses =
            assets
                .mapNotNull { asset ->
                    asset.licenseId?.let { licensesById[it] }
                }.filter { it.shareAlike }
                .map { it.name }
                .distinct()
        if (shareAlikeLicenses.size > 1) {
            findings.add(
                ComplianceFinding(
                    IssueSeverity.BLOCKER,
                    "license.sharealike.conflict",
                    "conflicting share-alike licenses: ${shareAlikeLicenses.joinToString(", ")}",
                ),
            )
        }
        val nonCommercial =
            assets
                .mapNotNull { asset ->
                    asset.licenseId?.let { licensesById[it] }
                }.any { !it.commercialUse }
        val shareAlike = shareAlikeLicenses.isNotEmpty()
        if (nonCommercial && shareAlike && context.commercial) {
            findings.add(
                ComplianceFinding(
                    IssueSeverity.BLOCKER,
                    "license.nc-sa.conflict",
                    "non-commercial material cannot be relicensed share-alike for commercial use",
                ),
            )
        }
        val allowed = findings.none { it.severity == IssueSeverity.BLOCKER }
        return ComplianceVerdict(allowed, findings, obligations.toList())
    }

    /** Licenses expiring within [withinDays], soonest first. */
    fun expiringLicenses(
        licenses: Collection<LicenseRecord>,
        nowMs: Long,
        withinDays: Long = 90,
    ): List<Pair<LicenseRecord, Long>> =
        licenses
            .mapNotNull { license ->
                license.daysUntilExpiry(nowMs)?.let { days -> license to days }
            }.filter { it.second in 0..withinDays }
            .sortedBy { it.second }

    /** Assets whose license is missing or unknown. */
    fun unlicensedAssets(
        assets: List<AssetRecord>,
        licensesById: Map<LicenseId, LicenseRecord>,
    ): List<AssetRecord> =
        assets.filter { asset ->
            val license = asset.licenseId?.let { licensesById[it] }
            license == null || license.family == LicenseFamily.UNKNOWN
        }
}

/** Attribution / credits generation in several output formats. */
object Attribution {
    /** One-line credit, e.g. `"Sunset" by Ana (CC-BY-4.0)`. */
    fun creditLine(
        asset: AssetRecord,
        license: LicenseRecord,
    ): String {
        val author = license.attributionName.ifBlank { license.licensor }
        val title = MimeRegistry.stemOf(asset.name)
        val licenseLabel = license.spdxId ?: license.name
        return if (author.isBlank()) {
            "\"$title\" ($licenseLabel)"
        } else {
            "\"$title\" by $author ($licenseLabel)"
        }
    }

    fun creditLineMarkdown(
        asset: AssetRecord,
        license: LicenseRecord,
    ): String {
        val author = license.attributionName.ifBlank { license.licensor }
        val title = escapeMarkdown(MimeRegistry.stemOf(asset.name))
        val licenseLabel = license.spdxId ?: license.name
        val titlePart =
            if (license.sourceUrl != null) {
                "[$title](${license.sourceUrl})"
            } else {
                "\"$title\""
            }
        val authorPart =
            when {
                author.isBlank() -> ""
                license.attributionUrl != null -> " by [${escapeMarkdown(author)}](${license.attributionUrl})"
                else -> " by ${escapeMarkdown(author)}"
            }
        return "$titlePart$authorPart ($licenseLabel)"
    }

    fun creditLineHtml(
        asset: AssetRecord,
        license: LicenseRecord,
    ): String {
        val author = license.attributionName.ifBlank { license.licensor }
        val title = escapeHtml(MimeRegistry.stemOf(asset.name))
        val licenseLabel = escapeHtml(license.spdxId ?: license.name)
        val titlePart =
            if (license.sourceUrl != null) {
                "<a href=\"${escapeHtml(license.sourceUrl)}\">$title</a>"
            } else {
                "&quot;$title&quot;"
            }
        val authorPart =
            when {
                author.isBlank() -> ""
                license.attributionUrl != null ->
                    " by <a href=\"${escapeHtml(license.attributionUrl)}\">${escapeHtml(author)}</a>"
                else -> " by ${escapeHtml(author)}"
            }
        return "$titlePart$authorPart ($licenseLabel)"
    }

    /**
     * Full credits block for a video description. Only assets whose license
     * requires attribution are listed, grouped by license, de-duplicated.
     */
    fun creditsBlock(
        assets: List<AssetRecord>,
        licensesById: Map<LicenseId, LicenseRecord>,
        header: String = "Credits",
    ): String {
        val credited =
            assets.mapNotNull { asset ->
                val license = asset.licenseId?.let { licensesById[it] } ?: return@mapNotNull null
                if (!license.attributionRequired) null else asset to license
            }
        if (credited.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append(header).append(":\n")
        val grouped = credited.groupBy { it.second.name }
        for ((licenseName, entries) in grouped.entries.sortedBy { it.key }) {
            sb.append("- ").append(licenseName).append(":\n")
            val lines =
                entries
                    .map { (asset, license) -> creditLine(asset, license) }
                    .distinct()
                    .sorted()
            for (line in lines) sb.append("  - ").append(line).append('\n')
        }
        return sb.toString().trimEnd()
    }

    /** TASL (Title, Author, Source, License) structured credit. */
    fun tasl(
        asset: AssetRecord,
        license: LicenseRecord,
    ): Map<String, String> =
        linkedMapOf(
            "title" to MimeRegistry.stemOf(asset.name),
            "author" to license.attributionName.ifBlank { license.licensor },
            "source" to (license.sourceUrl ?: ""),
            "license" to (license.spdxId ?: license.name),
        )

    /** True when a credits text already contains the required credit. */
    fun creditsContain(
        creditsText: String,
        asset: AssetRecord,
        license: LicenseRecord,
    ): Boolean {
        if (!license.attributionRequired) return true
        val folded = foldAccents(creditsText)
        val author = foldAccents(license.attributionName.ifBlank { license.licensor })
        val title = foldAccents(MimeRegistry.stemOf(asset.name))
        val authorOk = author.isBlank() || folded.contains(author)
        val titleOk = title.isBlank() || folded.contains(title)
        return authorOk && titleOk
    }
}

/** In-memory license store with usage counting. */
class LicenseStore {
    private val licenses = LinkedHashMap<LicenseId, LicenseRecord>()
    private val usageCounts = HashMap<LicenseId, Int>()

    fun put(license: LicenseRecord): AssetResult<LicenseRecord> {
        val report = license.validate()
        if (report.hasErrors) {
            return AssetResult.err(
                AssetErrorCode.VALIDATION_FAILED,
                "license failed validation",
                report.errors.map { "${it.field}: ${it.message}" },
            )
        }
        licenses[license.id] = license
        return AssetResult.ok(license)
    }

    fun get(id: LicenseId): LicenseRecord? = licenses[id]

    fun all(): List<LicenseRecord> = licenses.values.toList()

    fun asMap(): Map<LicenseId, LicenseRecord> = licenses.toMap()

    fun remove(id: LicenseId): LicenseRecord? = licenses.remove(id)

    /** Records one published use; returns the new count or an error at limit. */
    fun recordUse(id: LicenseId): AssetResult<Int> {
        val license =
            licenses[id]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "license not found: $id")
        val next = (usageCounts[id] ?: 0) + 1
        if (license.maxUses != null && next > license.maxUses) {
            return AssetResult.err(
                AssetErrorCode.LICENSE_VIOLATION,
                "license ${license.name} allows ${license.maxUses} use(s)",
            )
        }
        usageCounts[id] = next
        return AssetResult.ok(next)
    }

    fun usageCount(id: LicenseId): Int = usageCounts[id] ?: 0

    fun remainingUses(id: LicenseId): Int? {
        val license = licenses[id] ?: return null
        val max = license.maxUses ?: return null
        return maxOf(0, max - usageCount(id))
    }

    /** Total spend grouped by currency, in cents. */
    fun spendByCurrency(): Map<String, Long> {
        val totals = HashMap<String, Long>()
        for (license in licenses.values) {
            val price = license.priceCents ?: continue
            val currency = license.currency ?: "?"
            totals[currency] = (totals[currency] ?: 0L) + price
        }
        return totals
    }
}
