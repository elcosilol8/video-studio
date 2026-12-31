package com.rotalex.videostudio.core.engine.factory

enum class QuotaKind {
    /** Current count of existing things (projects, seats, storage). */
    GAUGE,

    /** Consumption inside a billing period; resets at period rollover. */
    PERIOD,

    /** Simultaneously in flight right now (concurrent renders). */
    CONCURRENT,
}

/**
 * Every metered dimension of the factory. [overageAllowed] dimensions may
 * exceed the plan limit at a per-unit price; the rest hard-stop.
 */
enum class QuotaDimension(
    val displayName: String,
    val unit: String,
    val kind: QuotaKind,
    val overageAllowed: Boolean,
) {
    SEATS("Seats", "seats", QuotaKind.GAUGE, false),
    PROJECTS("Projects", "projects", QuotaKind.GAUGE, false),
    TEMPLATES("Templates", "templates", QuotaKind.GAUGE, false),
    STORAGE_BYTES("Storage", "bytes", QuotaKind.GAUGE, false),
    VIDEOS_PER_MONTH("Videos per month", "videos", QuotaKind.PERIOD, true),
    RENDER_MINUTES_PER_MONTH("Render minutes per month", "minutes", QuotaKind.PERIOD, true),
    RENDER_SECONDS_PER_MONTH("Render seconds per month", "seconds", QuotaKind.PERIOD, true),
    EXPORTS_PER_MONTH("Exports per month", "exports", QuotaKind.PERIOD, true),
    CONCURRENT_RENDERS("Concurrent renders", "renders", QuotaKind.CONCURRENT, false),
    API_CALLS_PER_DAY("API calls per day", "calls", QuotaKind.PERIOD, true),
    AI_ACTIONS_PER_MONTH("AI actions per month", "actions", QuotaKind.PERIOD, true),
    SHARE_LINKS("Active share links", "links", QuotaKind.GAUGE, false),
    TEAMS("Teams", "teams", QuotaKind.GAUGE, false),
    CUSTOM_ROLES("Custom roles", "roles", QuotaKind.GAUGE, false),
    API_KEYS("API keys", "keys", QuotaKind.GAUGE, false),
    WEBHOOKS("Webhooks", "webhooks", QuotaKind.GAUGE, false),
    ASSETS("Assets", "assets", QuotaKind.GAUGE, false),
    VERSIONS_PER_VIDEO("Versions per video", "versions", QuotaKind.GAUGE, false),
    COLLECTIONS("Collections", "collections", QuotaKind.GAUGE, false),
    FOLDERS("Folders", "folders", QuotaKind.GAUGE, false),
    ;

    fun format(amount: Long): String =
        when (this) {
            STORAGE_BYTES -> TextRules.humanBytes(amount)
            RENDER_SECONDS_PER_MONTH -> TextRules.humanDuration(amount)
            else -> "$amount $unit"
        }
}

/** Resolved limits for one account: plan defaults plus explicit overrides. */
data class QuotaLimits(
    val limits: Map<QuotaDimension, Long>,
    val softThresholdPercent: Int = 90,
) {
    init {
        require(softThresholdPercent in 50..100) { "soft threshold out of range" }
        require(limits.values.all { it >= -1 }) { "limits must be -1 (unlimited) or >= 0" }
    }

    fun limit(dimension: QuotaDimension): Long = limits[dimension] ?: -1L

    fun isUnlimited(dimension: QuotaDimension): Boolean = limit(dimension) < 0

    fun withOverride(
        dimension: QuotaDimension,
        value: Long,
    ): QuotaLimits = copy(limits = limits + (dimension to value))

    fun withoutOverride(dimension: QuotaDimension): QuotaLimits = copy(limits = limits - dimension)

    companion object {
        fun fromPlan(plan: PlanDefinition): QuotaLimits =
            QuotaLimits(
                mapOf(
                    QuotaDimension.SEATS to plan.includedSeats.toLong(),
                    QuotaDimension.PROJECTS to plan.maxProjects.toLong(),
                    QuotaDimension.TEMPLATES to plan.maxTemplates.toLong(),
                    QuotaDimension.STORAGE_BYTES to if (plan.maxStorageBytes < 0) -1L else plan.maxStorageBytes,
                    QuotaDimension.VIDEOS_PER_MONTH to plan.maxVideosPerMonth.toLong(),
                    QuotaDimension.RENDER_MINUTES_PER_MONTH to plan.maxRenderMinutesPerMonth.toLong(),
                    QuotaDimension.RENDER_SECONDS_PER_MONTH to
                        if (plan.maxRenderMinutesPerMonth < 0) {
                            -1L
                        } else {
                            plan.maxRenderMinutesPerMonth * 60L
                        },
                    QuotaDimension.EXPORTS_PER_MONTH to plan.maxExportsPerMonth.toLong(),
                    QuotaDimension.CONCURRENT_RENDERS to plan.maxConcurrentRenders.toLong(),
                    QuotaDimension.API_CALLS_PER_DAY to
                        when (plan.tier) {
                            PlanTier.FREE -> 1_000L
                            PlanTier.CREATOR -> 10_000L
                            PlanTier.STUDIO -> 100_000L
                            PlanTier.AGENCY -> 500_000L
                            PlanTier.ENTERPRISE -> 5_000_000L
                            PlanTier.INTERNAL -> -1L
                        },
                    QuotaDimension.AI_ACTIONS_PER_MONTH to
                        when (plan.tier) {
                            PlanTier.FREE -> 0L
                            PlanTier.CREATOR -> 500L
                            PlanTier.STUDIO -> 5_000L
                            PlanTier.AGENCY -> 25_000L
                            PlanTier.ENTERPRISE -> 250_000L
                            PlanTier.INTERNAL -> -1L
                        },
                    QuotaDimension.TEAMS to
                        when (plan.tier) {
                            PlanTier.FREE -> 0L
                            PlanTier.CREATOR -> 3L
                            PlanTier.STUDIO -> 20L
                            PlanTier.AGENCY -> 100L
                            PlanTier.ENTERPRISE -> 1_000L
                            PlanTier.INTERNAL -> -1L
                        },
                    QuotaDimension.CUSTOM_ROLES to
                        when (plan.tier) {
                            PlanTier.FREE, PlanTier.CREATOR -> 0L
                            PlanTier.STUDIO -> 10L
                            PlanTier.AGENCY -> 50L
                            PlanTier.ENTERPRISE -> 500L
                            PlanTier.INTERNAL -> -1L
                        },
                ),
            )
    }
}

enum class LedgerEntryKind { CONSUME, RELEASE, RESERVE, COMMIT, EXPIRE, ADJUST, RESET }

data class QuotaLedgerEntry(
    val id: String,
    val accountId: String,
    val dimension: QuotaDimension,
    val kind: LedgerEntryKind,
    val amount: Long,
    val actorUserId: String?,
    val resourceId: String?,
    val atEpochSec: Long,
    val periodStartEpochSec: Long,
    val note: String = "",
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.QUOTA_LEDGER)) { "malformed ledger id" }
        require(amount >= 0) { "ledger amount must not be negative; kind carries the sign" }
    }

    /** Signed contribution to current usage. */
    fun signedAmount(): Long =
        when (kind) {
            LedgerEntryKind.CONSUME, LedgerEntryKind.COMMIT -> amount
            LedgerEntryKind.RELEASE -> -amount
            LedgerEntryKind.RESERVE, LedgerEntryKind.EXPIRE, LedgerEntryKind.RESET -> 0L
            LedgerEntryKind.ADJUST -> amount
        }
}

enum class ReservationStatus { ACTIVE, COMMITTED, RELEASED, EXPIRED }

data class QuotaReservation(
    val id: String,
    val accountId: String,
    val dimension: QuotaDimension,
    val amount: Long,
    val resourceId: String?,
    val createdAtEpochSec: Long,
    val expiresAtEpochSec: Long,
    val status: ReservationStatus = ReservationStatus.ACTIVE,
    val committedAmount: Long? = null,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.RESERVATION)) { "malformed reservation id" }
        require(amount > 0) { "reservation amount must be positive" }
        require(expiresAtEpochSec > createdAtEpochSec) { "reservation must expire after creation" }
    }

    fun isActive(nowEpochSec: Long): Boolean = status == ReservationStatus.ACTIVE && nowEpochSec < expiresAtEpochSec

    fun effectiveStatus(nowEpochSec: Long): ReservationStatus =
        if (status == ReservationStatus.ACTIVE && nowEpochSec >= expiresAtEpochSec) {
            ReservationStatus.EXPIRED
        } else {
            status
        }

    fun commit(actualAmount: Long): QuotaReservation {
        check(status == ReservationStatus.ACTIVE) { "only active reservations can commit" }
        require(actualAmount >= 0) { "committed amount must not be negative" }
        return copy(status = ReservationStatus.COMMITTED, committedAmount = actualAmount)
    }

    fun release(): QuotaReservation {
        check(status == ReservationStatus.ACTIVE) { "only active reservations can release" }
        return copy(status = ReservationStatus.RELEASED)
    }
}

data class QuotaStatus(
    val dimension: QuotaDimension,
    val limit: Long,
    val used: Long,
    val reserved: Long,
    val softThresholdPercent: Int,
) {
    val unlimited: Boolean get() = limit < 0
    val effectiveUsed: Long get() = used + reserved
    val remaining: Long get() = if (unlimited) Long.MAX_VALUE else limit - effectiveUsed
    val fractionUsed: Double
        get() = if (limit <= 0) 0.0 else (effectiveUsed.toDouble() / limit).coerceAtLeast(0.0)
    val percentUsed: Int get() = (fractionUsed * 100).toInt()
    val isSoftExceeded: Boolean
        get() = !unlimited && percentUsed >= softThresholdPercent && !isHardExceeded
    val isHardExceeded: Boolean get() = !unlimited && effectiveUsed > limit
    val isAtLimit: Boolean get() = !unlimited && effectiveUsed >= limit

    fun canConsume(amount: Long): Boolean = unlimited || dimension.overageAllowed || effectiveUsed + amount <= limit

    fun describe(): String =
        "${dimension.displayName}: ${dimension.format(effectiveUsed)} / " +
            if (unlimited) "unlimited" else dimension.format(limit) + " ($percentUsed%)"
}
