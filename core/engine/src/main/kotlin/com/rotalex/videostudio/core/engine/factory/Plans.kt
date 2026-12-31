package com.rotalex.videostudio.core.engine.factory

/** Subscription tiers. Ordinal order is the upgrade ladder; do not reorder. */
enum class PlanTier { FREE, CREATOR, STUDIO, AGENCY, ENTERPRISE, INTERNAL }

enum class SupportLevel { COMMUNITY, EMAIL, PRIORITY, DEDICATED }

/** Feature gates with the lowest tier that includes them. */
enum class PlanFeature(
    val displayName: String,
    val minimumTierOrdinal: Int,
) {
    CUSTOM_BRANDING("Custom branding", 1),
    API_ACCESS("API access", 1),
    MCP_ACCESS("MCP / AI access", 1),
    TEAM_ROLES("Custom team roles", 2),
    SSO("Single sign-on", 4),
    AUDIT_LOG("Audit log", 2),
    ADVANCED_ANALYTICS("Advanced analytics", 2),
    WHITE_LABEL("White label exports", 3),
    PRIORITY_RENDER("Priority render queue", 2),
    BATCH_RENDER("Batch rendering", 1),
    TEMPLATE_SHARING("Template sharing", 1),
    PRIVATE_TEMPLATES("Private templates", 0),
    VERSION_HISTORY("Version history", 0),
    REVIEW_WORKFLOW("Review workflow", 2),
    SCHEDULED_PUBLISH("Scheduled publishing", 1),
    MULTI_ACCOUNT("Multiple accounts", 3),
    DATA_EXPORT("Full data export", 0),
    CUSTOM_FONTS("Custom fonts", 1),
    BRAND_KIT("Brand kit", 1),
    WEBHOOKS("Webhooks", 2),
    SLA("Uptime SLA", 4),
    DEDICATED_SUPPORT("Dedicated support", 4),
    CUSTOM_RETENTION("Custom retention", 3),
    IP_ALLOWLIST("IP allowlist", 4),
    SCIM("SCIM provisioning", 4),
    AI_RECIPES("AI recipes", 1),
    HEADLESS_CLI("Headless CLI", 1),
    OFFLINE_QUEUE("Offline render queue", 1),
    ;

    fun includedIn(tier: PlanTier): Boolean = tier == PlanTier.INTERNAL || tier.ordinal >= minimumTierOrdinal

    companion object {
        fun forTier(tier: PlanTier): Set<PlanFeature> = entries.filter { it.includedIn(tier) }.toSet()

        fun unlockedByUpgrade(
            from: PlanTier,
            to: PlanTier,
        ): Set<PlanFeature> = forTier(to) - forTier(from)

        fun lostByDowngrade(
            from: PlanTier,
            to: PlanTier,
        ): Set<PlanFeature> = forTier(from) - forTier(to)
    }
}

/**
 * Immutable plan definition. A limit of -1 means unlimited; every consumer
 * must go through [isUnlimited] / [allows] instead of comparing raw values.
 */
data class PlanDefinition(
    val tier: PlanTier,
    val displayName: String,
    val monthlyPrice: Money,
    val includedSeats: Int,
    val maxProjects: Int,
    val maxVideosPerMonth: Int,
    val maxRenderMinutesPerMonth: Int,
    val maxStorageBytes: Long,
    val maxTemplates: Int,
    val maxConcurrentRenders: Int,
    val maxExportsPerMonth: Int,
    val retentionDays: Int,
    val supportLevel: SupportLevel,
) {
    fun annualPrice(): Money = monthlyPrice.times(10)

    fun features(): Set<PlanFeature> = PlanFeature.forTier(tier)

    fun hasFeature(feature: PlanFeature): Boolean = feature.includedIn(tier)

    fun isUnlimited(limit: Long): Boolean = limit < 0

    fun allows(
        limit: Long,
        used: Long,
    ): Boolean = limit < 0 || used <= limit

    fun headroom(
        limit: Long,
        used: Long,
    ): Long = if (limit < 0) Long.MAX_VALUE else limit - used

    fun usageFraction(
        limit: Long,
        used: Long,
    ): Double = if (limit <= 0) 0.0 else (used.toDouble() / limit).coerceIn(0.0, 1.0)
}

object PlanCatalog {
    private const val GIB: Long = 1_073_741_824L

    fun definition(tier: PlanTier): PlanDefinition =
        when (tier) {
            PlanTier.FREE ->
                PlanDefinition(
                    tier = PlanTier.FREE,
                    displayName = "Free",
                    monthlyPrice = Money(0, "USD"),
                    includedSeats = 1,
                    maxProjects = 3,
                    maxVideosPerMonth = 10,
                    maxRenderMinutesPerMonth = 30,
                    maxStorageBytes = 1L * GIB,
                    maxTemplates = 5,
                    maxConcurrentRenders = 1,
                    maxExportsPerMonth = 10,
                    retentionDays = 30,
                    supportLevel = SupportLevel.COMMUNITY,
                )
            PlanTier.CREATOR ->
                PlanDefinition(
                    tier = PlanTier.CREATOR,
                    displayName = "Creator",
                    monthlyPrice = Money(1200, "USD"),
                    includedSeats = 2,
                    maxProjects = 25,
                    maxVideosPerMonth = 100,
                    maxRenderMinutesPerMonth = 300,
                    maxStorageBytes = 25L * GIB,
                    maxTemplates = 50,
                    maxConcurrentRenders = 2,
                    maxExportsPerMonth = 100,
                    retentionDays = 90,
                    supportLevel = SupportLevel.EMAIL,
                )
            PlanTier.STUDIO ->
                PlanDefinition(
                    tier = PlanTier.STUDIO,
                    displayName = "Studio",
                    monthlyPrice = Money(3900, "USD"),
                    includedSeats = 10,
                    maxProjects = 200,
                    maxVideosPerMonth = 1000,
                    maxRenderMinutesPerMonth = 2000,
                    maxStorageBytes = 250L * GIB,
                    maxTemplates = 500,
                    maxConcurrentRenders = 5,
                    maxExportsPerMonth = 1000,
                    retentionDays = 365,
                    supportLevel = SupportLevel.PRIORITY,
                )
            PlanTier.AGENCY ->
                PlanDefinition(
                    tier = PlanTier.AGENCY,
                    displayName = "Agency",
                    monthlyPrice = Money(9900, "USD"),
                    includedSeats = 50,
                    maxProjects = 2000,
                    maxVideosPerMonth = 10000,
                    maxRenderMinutesPerMonth = 12000,
                    maxStorageBytes = 2000L * GIB,
                    maxTemplates = 5000,
                    maxConcurrentRenders = 15,
                    maxExportsPerMonth = 10000,
                    retentionDays = 1095,
                    supportLevel = SupportLevel.PRIORITY,
                )
            PlanTier.ENTERPRISE ->
                PlanDefinition(
                    tier = PlanTier.ENTERPRISE,
                    displayName = "Enterprise",
                    monthlyPrice = Money(49900, "USD"),
                    includedSeats = 500,
                    maxProjects = 20000,
                    maxVideosPerMonth = 100000,
                    maxRenderMinutesPerMonth = 120000,
                    maxStorageBytes = 20000L * GIB,
                    maxTemplates = 50000,
                    maxConcurrentRenders = 50,
                    maxExportsPerMonth = 100000,
                    retentionDays = 2555,
                    supportLevel = SupportLevel.DEDICATED,
                )
            PlanTier.INTERNAL ->
                PlanDefinition(
                    tier = PlanTier.INTERNAL,
                    displayName = "Internal",
                    monthlyPrice = Money(0, "USD"),
                    includedSeats = 1000,
                    maxProjects = -1,
                    maxVideosPerMonth = -1,
                    maxRenderMinutesPerMonth = -1,
                    maxStorageBytes = -1L * GIB,
                    maxTemplates = -1,
                    maxConcurrentRenders = 100,
                    maxExportsPerMonth = -1,
                    retentionDays = 3650,
                    supportLevel = SupportLevel.DEDICATED,
                )
        }

    fun all(): List<PlanDefinition> = PlanTier.entries.map { definition(it) }

    /** Cheapest tier satisfying every requested minimum; null if none does. */
    fun cheapestFor(
        seats: Int = 1,
        projects: Int = 0,
        videosPerMonth: Int = 0,
        renderMinutesPerMonth: Int = 0,
        storageBytes: Long = 0,
        features: Set<PlanFeature> = emptySet(),
    ): PlanDefinition? =
        all()
            .filter { it.tier != PlanTier.INTERNAL }
            .firstOrNull { plan ->
                plan.includedSeats >= seats &&
                    plan.allows(plan.maxProjects.toLong(), projects.toLong()) &&
                    plan.allows(plan.maxVideosPerMonth.toLong(), videosPerMonth.toLong()) &&
                    plan.allows(plan.maxRenderMinutesPerMonth.toLong(), renderMinutesPerMonth.toLong()) &&
                    plan.allows(plan.maxStorageBytes, storageBytes) &&
                    features.all { plan.hasFeature(it) }
            }

    data class PlanChangeAssessment(
        val from: PlanTier,
        val to: PlanTier,
        val isUpgrade: Boolean,
        val unlocked: Set<PlanFeature>,
        val lost: Set<PlanFeature>,
        val monthlyDelta: Money,
        val blockers: List<String>,
    ) {
        val allowed: Boolean get() = blockers.isEmpty()
    }

    /**
     * Assesses a plan change against current usage. Downgrades that would put
     * the account over a hard limit are blocked with named blockers instead of
     * silently truncating data.
     */
    fun assessChange(
        from: PlanTier,
        to: PlanTier,
        usage: AccountUsageSnapshot,
    ): PlanChangeAssessment {
        val target = definition(to)
        val blockers = mutableListOf<String>()
        if (to == PlanTier.INTERNAL && from != PlanTier.INTERNAL) {
            blockers += "INTERNAL tier cannot be self-selected"
        }
        if (!target.allows(target.includedSeats.toLong(), usage.seats.toLong())) {
            blockers += "seats ${usage.seats} exceeds ${target.includedSeats}"
        }
        if (!target.allows(target.maxProjects.toLong(), usage.projects.toLong())) {
            blockers += "projects ${usage.projects} exceeds ${target.maxProjects}"
        }
        if (!target.allows(target.maxStorageBytes, usage.storageBytes)) {
            blockers += "storage ${TextRules.humanBytes(usage.storageBytes)} exceeds " +
                TextRules.humanBytes(target.maxStorageBytes)
        }
        if (!target.allows(target.maxTemplates.toLong(), usage.templates.toLong())) {
            blockers += "templates ${usage.templates} exceeds ${target.maxTemplates}"
        }
        return PlanChangeAssessment(
            from = from,
            to = to,
            isUpgrade = to.ordinal > from.ordinal,
            unlocked = PlanFeature.unlockedByUpgrade(from, to),
            lost = PlanFeature.lostByDowngrade(from, to),
            monthlyDelta = target.monthlyPrice - definition(from).monthlyPrice,
            blockers = blockers,
        )
    }

    /** Prorated charge for switching plans mid-period, in minor units. */
    fun proratedCharge(
        from: PlanTier,
        to: PlanTier,
        period: TimeWindow,
        changeAtEpochSec: Long,
    ): Money {
        require(period.contains(changeAtEpochSec) || changeAtEpochSec == period.endEpochSec) {
            "change instant outside period"
        }
        val remaining = period.endEpochSec - changeAtEpochSec
        if (remaining <= 0 || period.durationSec <= 0) return Money.zero("USD")
        val deltaMinor =
            definition(to).monthlyPrice.minorUnits -
                definition(from).monthlyPrice.minorUnits
        val prorated = deltaMinor * remaining / period.durationSec
        return Money(prorated, "USD")
    }
}

/** Point-in-time usage used for plan and quota decisions. */
data class AccountUsageSnapshot(
    val seats: Int = 0,
    val projects: Int = 0,
    val videosThisMonth: Int = 0,
    val renderMinutesThisMonth: Int = 0,
    val storageBytes: Long = 0,
    val templates: Int = 0,
    val concurrentRenders: Int = 0,
    val exportsThisMonth: Int = 0,
) {
    init {
        require(seats >= 0 && projects >= 0 && storageBytes >= 0) { "usage must not be negative" }
    }
}
