package com.rotalex.videostudio.core.engine.factory

enum class AccountKind { PERSONAL, TEAM, AGENCY, CLIENT, INTERNAL }

enum class AccountStatus {
    ACTIVE,
    TRIALING,
    PAST_DUE,
    SUSPENDED,
    PENDING_DELETION,
    DELETED,
    ;

    fun canRender(): Boolean = this == ACTIVE || this == TRIALING

    fun canEdit(): Boolean = this == ACTIVE || this == TRIALING || this == PAST_DUE

    fun canRead(): Boolean = this != DELETED

    fun isTerminal(): Boolean = this == DELETED

    companion object {
        private val transitions: Map<AccountStatus, Set<AccountStatus>> =
            mapOf(
                ACTIVE to setOf(PAST_DUE, SUSPENDED, PENDING_DELETION),
                TRIALING to setOf(ACTIVE, SUSPENDED, PENDING_DELETION),
                PAST_DUE to setOf(ACTIVE, SUSPENDED, PENDING_DELETION),
                SUSPENDED to setOf(ACTIVE, PENDING_DELETION),
                PENDING_DELETION to setOf(ACTIVE, DELETED),
                DELETED to emptySet(),
            )

        fun canTransition(
            from: AccountStatus,
            to: AccountStatus,
        ): Boolean = from == to || transitions[from]?.contains(to) == true

        fun allowedFrom(from: AccountStatus): Set<AccountStatus> = transitions[from] ?: emptySet()
    }
}

/** Brand identity applied to every video an account produces by default. */
data class BrandKit(
    val primaryColor: String = "#2A3A5F",
    val accentColor: String = "#FFC300",
    val secondaryColor: String = "#4CC9F0",
    val backgroundColor: String = "#0A1128",
    val textColor: String = "#FFFFFF",
    val fontFamily: String = "Inter",
    val logoAssetId: String? = null,
    val watermarkEnabled: Boolean = false,
    val watermarkOpacityPercent: Int = 80,
    val cornerRadiusPx: Int = 16,
) {
    init {
        listOf(primaryColor, accentColor, secondaryColor, backgroundColor, textColor)
            .forEach { require(TextRules.isHexColor(it)) { "invalid brand color: $it" } }
        require(fontFamily.isNotBlank()) { "font family required" }
        require(watermarkOpacityPercent in 0..100) { "watermark opacity out of range" }
        require(cornerRadiusPx in 0..128) { "corner radius out of range" }
    }

    fun normalized(): BrandKit =
        copy(
            primaryColor = TextRules.normalizeHexColor(primaryColor),
            accentColor = TextRules.normalizeHexColor(accentColor),
            secondaryColor = TextRules.normalizeHexColor(secondaryColor),
            backgroundColor = TextRules.normalizeHexColor(backgroundColor),
            textColor = TextRules.normalizeHexColor(textColor),
        )

    /** WCAG AA for normal text is 4.5:1; returns failing pairs by name. */
    fun contrastProblems(): List<String> {
        val problems = mutableListOf<String>()
        if (TextRules.contrastRatio(textColor, backgroundColor) < 4.5) {
            problems += "textColor on backgroundColor below 4.5:1"
        }
        if (TextRules.contrastRatio(accentColor, backgroundColor) < 3.0) {
            problems += "accentColor on backgroundColor below 3:1 (large text/UI)"
        }
        if (TextRules.contrastRatio(primaryColor, backgroundColor) < 1.5) {
            problems += "primaryColor nearly invisible on backgroundColor"
        }
        return problems
    }

    fun palette(): List<String> =
        listOf(primaryColor, accentColor, secondaryColor, backgroundColor, textColor)
            .map { TextRules.normalizeHexColor(it) }
            .distinct()
}

data class AccountSettings(
    val defaultLocale: String = "es-AR",
    val timezoneOffsetMinutes: Int = -180,
    val defaultAspectRatio: String = "9:16",
    val defaultFps: Int = 30,
    val defaultResolutionWidth: Int = 1080,
    val defaultResolutionHeight: Int = 1920,
    val autoArchiveAfterDays: Int? = null,
    val requireReviewBeforePublish: Boolean = false,
    val allowPublicShareLinks: Boolean = true,
    val allowTemplateForking: Boolean = true,
    val aiAccessEnabled: Boolean = true,
    val aiDryRunByDefault: Boolean = true,
    val retentionDaysOverride: Int? = null,
    val notifyOnQuotaPercent: List<Int> = listOf(70, 90, 100),
) {
    init {
        require(defaultLocale.matches(Regex("^[a-z]{2}(-[A-Z]{2})?$"))) { "invalid locale" }
        require(timezoneOffsetMinutes in -720..840) { "timezone offset out of range" }
        require(defaultFps in listOf(12, 15, 24, 25, 30, 50, 60)) { "unsupported fps" }
        require(defaultResolutionWidth in 144..7680 && defaultResolutionHeight in 144..7680) {
            "resolution out of range"
        }
        require(autoArchiveAfterDays == null || autoArchiveAfterDays >= 7) { "auto-archive too aggressive" }
        require(retentionDaysOverride == null || retentionDaysOverride >= 30) { "retention too short" }
        require(notifyOnQuotaPercent.all { it in 1..100 }) { "quota notify percent out of range" }
        require(notifyOnQuotaPercent == notifyOnQuotaPercent.sorted().distinct()) {
            "quota notify percents must be sorted and unique"
        }
    }

    fun offset(): FactoryTime.FixedOffset = FactoryTime.FixedOffset(defaultLocale, timezoneOffsetMinutes)
}

data class Account(
    val id: String,
    val slug: String,
    val displayName: String,
    val kind: AccountKind,
    val status: AccountStatus,
    val planTier: PlanTier,
    val ownerUserId: String,
    val createdAtEpochSec: Long,
    val updatedAtEpochSec: Long,
    val brandKit: BrandKit = BrandKit(),
    val settings: AccountSettings = AccountSettings(),
    val featureOverrides: Map<PlanFeature, Boolean> = emptyMap(),
    val suspendedReason: String? = null,
    val deletionRequestedAtEpochSec: Long? = null,
    val deletionScheduledAtEpochSec: Long? = null,
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.ACCOUNT)) { "malformed account id" }
        require(TextRules.isSlug(slug)) { "invalid account slug: $slug" }
        require(displayName.isNotBlank() && displayName.length <= 120) { "invalid display name" }
        require(updatedAtEpochSec >= createdAtEpochSec) { "updated before created" }
        if (status == AccountStatus.SUSPENDED) {
            require(!suspendedReason.isNullOrBlank()) { "suspension requires a reason" }
        }
        if (status == AccountStatus.PENDING_DELETION) {
            require(deletionScheduledAtEpochSec != null) { "pending deletion requires a schedule" }
        }
    }

    fun plan(): PlanDefinition = PlanCatalog.definition(planTier)

    fun hasFeature(feature: PlanFeature): Boolean = featureOverrides[feature] ?: plan().hasFeature(feature)

    fun transitionTo(
        target: AccountStatus,
        nowEpochSec: Long,
        reason: String? = null,
        deletionGraceDays: Int = 30,
    ): Account {
        if (!AccountStatus.canTransition(status, target)) {
            throw FactoryException(
                FactoryErrorCode.STATE_TRANSITION,
                "account cannot move from $status to $target",
            )
        }
        return copy(
            status = target,
            updatedAtEpochSec = nowEpochSec,
            suspendedReason = if (target == AccountStatus.SUSPENDED) reason else null,
            deletionRequestedAtEpochSec =
                if (target == AccountStatus.PENDING_DELETION) nowEpochSec else deletionRequestedAtEpochSec,
            deletionScheduledAtEpochSec =
                when (target) {
                    AccountStatus.PENDING_DELETION -> nowEpochSec + deletionGraceDays * 86_400L
                    AccountStatus.ACTIVE -> null
                    else -> deletionScheduledAtEpochSec
                },
            revision = revision.next(),
        )
    }

    fun rename(
        newName: String,
        nowEpochSec: Long,
    ): Account {
        require(newName.isNotBlank() && newName.length <= 120) { "invalid display name" }
        return copy(displayName = newName.trim(), updatedAtEpochSec = nowEpochSec, revision = revision.next())
    }

    fun withPlan(
        tier: PlanTier,
        nowEpochSec: Long,
    ): Account = copy(planTier = tier, updatedAtEpochSec = nowEpochSec, revision = revision.next())

    fun withSettings(
        settings: AccountSettings,
        nowEpochSec: Long,
    ): Account = copy(settings = settings, updatedAtEpochSec = nowEpochSec, revision = revision.next())

    fun withBrandKit(
        brandKit: BrandKit,
        nowEpochSec: Long,
    ): Account = copy(brandKit = brandKit.normalized(), updatedAtEpochSec = nowEpochSec, revision = revision.next())

    fun deletionDue(nowEpochSec: Long): Boolean =
        status == AccountStatus.PENDING_DELETION &&
            (deletionScheduledAtEpochSec ?: Long.MAX_VALUE) <= nowEpochSec

    fun summaryLine(): String = "$displayName (@$slug) · $kind · ${plan().displayName} · $status"
}

/** Slug allocation with deterministic collision suffixes. */
object SlugAllocator {
    fun allocate(
        desired: String,
        taken: Set<String>,
    ): String {
        val base = TextRules.slugify(desired)
        if (base !in taken && base !in RESERVED) return base
        var suffix = 2
        while (true) {
            val candidate = "$base-$suffix"
            if (candidate !in taken && candidate !in RESERVED) return candidate
            suffix += 1
        }
    }

    fun isAvailable(
        slug: String,
        taken: Set<String>,
    ): Boolean = TextRules.isSlug(slug) && slug !in taken && slug !in RESERVED

    val RESERVED: Set<String> =
        setOf(
            "admin",
            "api",
            "app",
            "www",
            "support",
            "help",
            "billing",
            "settings",
            "login",
            "signup",
            "account",
            "accounts",
            "projects",
            "templates",
            "video-studio",
            "rotalex",
            "system",
            "root",
            "null",
            "undefined",
        )
}

/** Per-account feature flag evaluation with explicit override precedence. */
object FeatureGate {
    fun evaluate(
        account: Account,
        feature: PlanFeature,
    ): FResult<Unit> =
        if (account.hasFeature(feature)) {
            fOk(Unit)
        } else {
            fErr(
                FactoryErrorCode.PLAN_LIMIT,
                "feature ${feature.displayName} requires a higher plan than ${account.plan().displayName}",
            )
        }

    fun require(
        account: Account,
        feature: PlanFeature,
    ) {
        evaluate(account, feature).getOrThrow()
    }

    fun missing(
        account: Account,
        features: Set<PlanFeature>,
    ): Set<PlanFeature> = features.filter { !account.hasFeature(it) }.toSet()
}
