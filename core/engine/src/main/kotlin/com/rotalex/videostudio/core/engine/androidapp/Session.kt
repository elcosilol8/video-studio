package com.rotalex.videostudio.core.engine.androidapp

/**
 * Session and account model: tokens, refresh planning, account switching,
 * roles/permissions and quota snapshots. Tokens themselves are opaque
 * strings held by the platform secure storage adapter; this model only
 * tracks expiry and lifecycle decisions, never logs token material.
 */
public enum class AccountRole {
    OWNER,
    ADMIN,
    EDITOR,
    VIEWER,
    ;

    public fun canEdit(): Boolean = this != VIEWER

    public fun canManageMembers(): Boolean = this == OWNER || this == ADMIN

    public fun canManageBilling(): Boolean = this == OWNER

    public fun canDeleteAccount(): Boolean = this == OWNER

    public fun canPublish(): Boolean = this != VIEWER

    public fun canRender(): Boolean = this != VIEWER

    public fun atLeast(other: AccountRole): Boolean = ordinal <= other.ordinal
}

public enum class PlanTier {
    FREE,
    CREATOR,
    PRO,
    TEAM,
    ;

    public val maxProjects: Int get() =
        when (this) {
            FREE -> 3
            CREATOR -> 25
            PRO -> 200
            TEAM -> 1_000
        }
    public val maxRenderMinutesPerMonth: Int get() =
        when (this) {
            FREE -> 30
            CREATOR -> 300
            PRO -> 2_000
            TEAM -> 10_000
        }
    public val maxStorageBytes: Long get() =
        when (this) {
            FREE -> 2 * Bytes.GB
            CREATOR -> 50 * Bytes.GB
            PRO -> 500 * Bytes.GB
            TEAM -> 2_000 * Bytes.GB
        }
    public val maxResolutionHeight: Int get() =
        when (this) {
            FREE -> 720
            CREATOR -> 1080
            PRO -> 2160
            TEAM -> 2160
        }
    public val watermark: Boolean get() = this == FREE
    public val maxMembers: Int get() =
        when (this) {
            FREE -> 1
            CREATOR -> 1
            PRO -> 3
            TEAM -> 50
        }
}

public data class AccountSummary(
    public val id: AccountId,
    public val displayName: String,
    public val email: String,
    public val role: AccountRole,
    public val plan: PlanTier,
    public val avatarUrl: String? = null,
) {
    init {
        require(displayName.isNotBlank()) { "display name required" }
        require(email.contains('@')) { "email must contain @" }
    }

    public val initials: String
        get() =
            displayName
                .trim()
                .split(Regex("\\s+"))
                .take(2)
                .joinToString("") { it.first().uppercase() }
}

/** Token metadata only. The secret lives in EncryptedSharedPreferences/Keystore. */
public data class TokenSet(
    public val accessExpiresAtMs: EpochMs,
    public val refreshExpiresAtMs: EpochMs,
    public val scopes: Set<String> = emptySet(),
    public val issuedAtMs: EpochMs = 0,
) {
    public fun accessValidAt(
        nowMs: EpochMs,
        skewMs: Long = DEFAULT_SKEW_MS,
    ): Boolean = nowMs + skewMs < accessExpiresAtMs

    public fun refreshValidAt(nowMs: EpochMs): Boolean = nowMs < refreshExpiresAtMs

    public fun accessRemainingMs(nowMs: EpochMs): Long = (accessExpiresAtMs - nowMs).coerceAtLeast(0)

    /** Refresh proactively when less than [fraction] of the lifetime remains. */
    public fun shouldRefreshAt(
        nowMs: EpochMs,
        fraction: Double = 0.2,
    ): Boolean {
        if (!refreshValidAt(nowMs)) return false
        val lifetime = accessExpiresAtMs - issuedAtMs
        if (lifetime <= 0) return !accessValidAt(nowMs, skewMs = 0)
        return accessRemainingMs(nowMs) < lifetime * fraction
    }

    public fun hasScope(scope: String): Boolean = scope in scopes

    public companion object {
        public const val DEFAULT_SKEW_MS: Long = 30_000
    }
}

public sealed interface SessionState {
    public data object SignedOut : SessionState

    public data class SigningIn(
        public val startedAtMs: EpochMs,
    ) : SessionState

    public data class SignedIn(
        public val account: AccountSummary,
        public val tokens: TokenSet,
        public val signedInAtMs: EpochMs,
    ) : SessionState

    /** Access token expired, refresh in flight; UI keeps showing cached data. */
    public data class Refreshing(
        public val account: AccountSummary,
        public val tokens: TokenSet,
        public val attempt: Int,
    ) : SessionState

    /** Refresh failed permanently; user must sign in again. */
    public data class Expired(
        public val account: AccountSummary,
        public val atMs: EpochMs,
    ) : SessionState

    /** Offline with a still-valid refresh token: local work continues. */
    public data class OfflineGrace(
        public val account: AccountSummary,
        public val tokens: TokenSet,
        public val sinceMs: EpochMs,
    ) : SessionState
}

public sealed interface SessionEvent {
    public data class SignInStarted(
        public val atMs: EpochMs,
    ) : SessionEvent

    public data class SignInSucceeded(
        public val account: AccountSummary,
        public val tokens: TokenSet,
        public val atMs: EpochMs,
    ) : SessionEvent

    public data class SignInFailed(
        public val error: AppError,
    ) : SessionEvent

    public data class AccessTokenExpiring(
        public val atMs: EpochMs,
    ) : SessionEvent

    public data class RefreshSucceeded(
        public val tokens: TokenSet,
        public val atMs: EpochMs,
    ) : SessionEvent

    public data class RefreshFailed(
        public val error: AppError,
        public val atMs: EpochMs,
    ) : SessionEvent

    public data class WentOffline(
        public val atMs: EpochMs,
    ) : SessionEvent

    public data class CameOnline(
        public val atMs: EpochMs,
    ) : SessionEvent

    public data object SignedOutByUser : SessionEvent

    public data class AccountSwitched(
        public val account: AccountSummary,
        public val tokens: TokenSet,
        public val atMs: EpochMs,
    ) : SessionEvent

    public data class RoleChanged(
        public val role: AccountRole,
    ) : SessionEvent

    public data class PlanChanged(
        public val plan: PlanTier,
    ) : SessionEvent
}

public sealed interface SessionEffect {
    public data object StartTokenRefresh : SessionEffect

    public data object ClearLocalAccountData : SessionEffect

    public data object CancelAccountWork : SessionEffect

    public data class ShowMessage(
        public val message: String,
    ) : SessionEffect

    public data object NavigateToSignIn : SessionEffect

    public data object NavigateHome : SessionEffect

    public data class ScheduleRefreshAt(
        public val atMs: EpochMs,
    ) : SessionEffect
}

public data class SessionTransition(
    public val state: SessionState,
    public val effects: List<SessionEffect> = emptyList(),
)

/** Pure session reducer. Illegal transitions are ignored, never crash. */
public fun reduceSession(
    state: SessionState,
    event: SessionEvent,
): SessionTransition =
    when (event) {
        is SessionEvent.SignInStarted ->
            if (state is SessionState.SignedOut || state is SessionState.Expired) {
                SessionTransition(SessionState.SigningIn(event.atMs))
            } else {
                SessionTransition(state)
            }

        is SessionEvent.SignInSucceeded ->
            SessionTransition(
                SessionState.SignedIn(event.account, event.tokens, event.atMs),
                listOf(
                    SessionEffect.NavigateHome,
                    SessionEffect.ScheduleRefreshAt(refreshAtMs(event.tokens)),
                ),
            )

        is SessionEvent.SignInFailed ->
            SessionTransition(
                SessionState.SignedOut,
                listOf(SessionEffect.ShowMessage("Sign-in failed")),
            )

        is SessionEvent.AccessTokenExpiring ->
            when (state) {
                is SessionState.SignedIn ->
                    SessionTransition(
                        SessionState.Refreshing(state.account, state.tokens, attempt = 1),
                        listOf(SessionEffect.StartTokenRefresh),
                    )
                else -> SessionTransition(state)
            }

        is SessionEvent.RefreshSucceeded ->
            when (state) {
                is SessionState.Refreshing ->
                    SessionTransition(
                        SessionState.SignedIn(state.account, event.tokens, event.atMs),
                        listOf(SessionEffect.ScheduleRefreshAt(refreshAtMs(event.tokens))),
                    )
                is SessionState.OfflineGrace ->
                    SessionTransition(
                        SessionState.SignedIn(state.account, event.tokens, event.atMs),
                        listOf(SessionEffect.ScheduleRefreshAt(refreshAtMs(event.tokens))),
                    )
                else -> SessionTransition(state)
            }

        is SessionEvent.RefreshFailed ->
            when (state) {
                is SessionState.Refreshing -> {
                    val permanent =
                        event.error is AppError.Unauthorized ||
                            !state.tokens.refreshValidAt(event.atMs)
                    when {
                        permanent ->
                            SessionTransition(
                                SessionState.Expired(state.account, event.atMs),
                                listOf(SessionEffect.NavigateToSignIn),
                            )
                        event.error is AppError.Offline || event.error is AppError.Network ->
                            SessionTransition(
                                SessionState.OfflineGrace(state.account, state.tokens, event.atMs),
                            )
                        state.attempt >= MAX_REFRESH_ATTEMPTS ->
                            SessionTransition(
                                SessionState.Expired(state.account, event.atMs),
                                listOf(SessionEffect.NavigateToSignIn),
                            )
                        else ->
                            SessionTransition(
                                state.copy(attempt = state.attempt + 1),
                                listOf(SessionEffect.StartTokenRefresh),
                            )
                    }
                }
                else -> SessionTransition(state)
            }

        is SessionEvent.WentOffline ->
            when (state) {
                is SessionState.SignedIn ->
                    if (state.tokens.refreshValidAt(event.atMs)) {
                        SessionTransition(
                            SessionState.OfflineGrace(state.account, state.tokens, event.atMs),
                        )
                    } else {
                        SessionTransition(state)
                    }
                else -> SessionTransition(state)
            }

        is SessionEvent.CameOnline ->
            when (state) {
                is SessionState.OfflineGrace ->
                    SessionTransition(
                        SessionState.Refreshing(state.account, state.tokens, attempt = 1),
                        listOf(SessionEffect.StartTokenRefresh),
                    )
                else -> SessionTransition(state)
            }

        SessionEvent.SignedOutByUser ->
            SessionTransition(
                SessionState.SignedOut,
                listOf(
                    SessionEffect.CancelAccountWork,
                    SessionEffect.ClearLocalAccountData,
                    SessionEffect.NavigateToSignIn,
                ),
            )

        is SessionEvent.AccountSwitched ->
            SessionTransition(
                SessionState.SignedIn(event.account, event.tokens, event.atMs),
                listOf(
                    SessionEffect.CancelAccountWork,
                    SessionEffect.NavigateHome,
                    SessionEffect.ScheduleRefreshAt(refreshAtMs(event.tokens)),
                ),
            )

        is SessionEvent.RoleChanged ->
            SessionTransition(
                mapAccount(state) { it.copy(role = event.role) },
            )

        is SessionEvent.PlanChanged ->
            SessionTransition(
                mapAccount(state) { it.copy(plan = event.plan) },
            )
    }

private fun mapAccount(
    state: SessionState,
    transform: (AccountSummary) -> AccountSummary,
): SessionState =
    when (state) {
        is SessionState.SignedIn -> state.copy(account = transform(state.account))
        is SessionState.Refreshing -> state.copy(account = transform(state.account))
        is SessionState.OfflineGrace -> state.copy(account = transform(state.account))
        is SessionState.Expired -> state.copy(account = transform(state.account))
        else -> state
    }

/** When to proactively refresh: at 80% of access-token lifetime. */
public fun refreshAtMs(tokens: TokenSet): EpochMs {
    val lifetime = tokens.accessExpiresAtMs - tokens.issuedAtMs
    if (lifetime <= 0) return tokens.accessExpiresAtMs
    return tokens.issuedAtMs + (lifetime * 0.8).toLong()
}

public const val MAX_REFRESH_ATTEMPTS: Int = 3

public val SessionState.accountOrNull: AccountSummary?
    get() =
        when (this) {
            is SessionState.SignedIn -> account
            is SessionState.Refreshing -> account
            is SessionState.OfflineGrace -> account
            is SessionState.Expired -> account
            else -> null
        }

/** Whether the UI may show account data (cached or fresh). */
public val SessionState.canShowAccountData: Boolean
    get() =
        this is SessionState.SignedIn ||
            this is SessionState.Refreshing ||
            this is SessionState.OfflineGrace

/** Whether mutations may be queued locally (offline-first: almost always). */
public val SessionState.canQueueMutations: Boolean
    get() = canShowAccountData

/** Whether a network call is worth attempting right now. */
public fun SessionState.canCallApi(nowMs: EpochMs): Boolean =
    when (this) {
        is SessionState.SignedIn -> tokens.accessValidAt(nowMs)
        is SessionState.Refreshing -> false
        else -> false
    }

/** Multiple signed-in accounts on one device (account switcher). */
public data class AccountRoster(
    public val accounts: List<AccountSummary> = emptyList(),
    public val activeId: AccountId? = null,
) {
    init {
        require(accounts.map { it.id }.distinct().size == accounts.size) { "duplicate account" }
        require(activeId == null || accounts.any { it.id == activeId }) { "active not in roster" }
    }

    public val active: AccountSummary? get() = accounts.firstOrNull { it.id == activeId }

    public fun upsert(
        account: AccountSummary,
        makeActive: Boolean = false,
    ): AccountRoster {
        val replaced = accounts.filterNot { it.id == account.id } + account
        return copy(
            accounts = replaced.sortedBy { it.displayName.lowercase() },
            activeId = if (makeActive || activeId == null) account.id else activeId,
        )
    }

    public fun remove(id: AccountId): AccountRoster {
        val remaining = accounts.filterNot { it.id == id }
        return copy(
            accounts = remaining,
            activeId = if (activeId == id) remaining.firstOrNull()?.id else activeId,
        )
    }

    public fun activate(id: AccountId): AppResult<AccountRoster> =
        if (accounts.any { it.id == id }) {
            ok(copy(activeId = id))
        } else {
            err(AppError.NotFound("account", id.value))
        }
}

/** Quota snapshot shown in the account tab and checked before actions. */
public data class QuotaSnapshot(
    public val plan: PlanTier,
    public val projectCount: Int,
    public val renderMinutesUsed: Int,
    public val storageUsedBytes: Long,
    public val memberCount: Int,
    public val periodEndsAtMs: EpochMs,
) {
    public val projectsRemaining: Int get() = (plan.maxProjects - projectCount).coerceAtLeast(0)
    public val renderMinutesRemaining: Int
        get() = (plan.maxRenderMinutesPerMonth - renderMinutesUsed).coerceAtLeast(0)
    public val storageRemainingBytes: Long
        get() = (plan.maxStorageBytes - storageUsedBytes).coerceAtLeast(0)

    public fun canCreateProject(): AppResult<Unit> =
        if (projectsRemaining > 0) {
            ok(Unit)
        } else {
            err(AppError.QuotaExceeded("projects", plan.maxProjects.toLong()))
        }

    public fun canRender(
        estimatedMinutes: Int,
        heightPx: Int,
    ): AppResult<Unit> {
        if (heightPx > plan.maxResolutionHeight) {
            return err(AppError.QuotaExceeded("resolution", plan.maxResolutionHeight.toLong()))
        }
        if (estimatedMinutes > renderMinutesRemaining) {
            return err(
                AppError.QuotaExceeded(
                    "render_minutes",
                    plan.maxRenderMinutesPerMonth.toLong(),
                ),
            )
        }
        return ok(Unit)
    }

    public fun canStore(additionalBytes: Long): AppResult<Unit> =
        if (additionalBytes <= storageRemainingBytes) {
            ok(Unit)
        } else {
            err(AppError.QuotaExceeded("storage", plan.maxStorageBytes))
        }

    public fun usageFraction(kind: QuotaKind): Double =
        when (kind) {
            QuotaKind.PROJECTS -> ratio(projectCount.toLong(), plan.maxProjects.toLong())
            QuotaKind.RENDER_MINUTES ->
                ratio(renderMinutesUsed.toLong(), plan.maxRenderMinutesPerMonth.toLong())
            QuotaKind.STORAGE -> ratio(storageUsedBytes, plan.maxStorageBytes)
            QuotaKind.MEMBERS -> ratio(memberCount.toLong(), plan.maxMembers.toLong())
        }

    /** Quotas at or above 90% — the UI warns before the user hits the wall. */
    public fun nearLimit(): List<QuotaKind> = QuotaKind.entries.filter { usageFraction(it) >= 0.9 }

    private fun ratio(
        used: Long,
        limit: Long,
    ): Double = if (limit <= 0) 1.0 else (used.toDouble() / limit).coerceIn(0.0, 1.0)
}

public enum class QuotaKind { PROJECTS, RENDER_MINUTES, STORAGE, MEMBERS }

/**
 * Permission gate: combines role, plan and session into one decision with a
 * user-presentable reason, so every screen asks the same question.
 */
public sealed interface GateDecision {
    public data object Allowed : GateDecision

    public data class Denied(
        public val reason: String,
        public val upgradeHint: Boolean,
    ) : GateDecision

    public data object NeedsSignIn : GateDecision
}

public enum class GatedAction {
    CREATE_PROJECT,
    EDIT_PROJECT,
    DELETE_PROJECT,
    RENDER,
    PUBLISH,
    INVITE_MEMBER,
    MANAGE_BILLING,
    EXPORT_4K,
    REMOVE_WATERMARK,
}

public fun gate(
    session: SessionState,
    action: GatedAction,
    quota: QuotaSnapshot?,
): GateDecision {
    val account = session.accountOrNull ?: return GateDecision.NeedsSignIn
    if (session is SessionState.Expired) return GateDecision.NeedsSignIn
    val role = account.role
    val plan = account.plan
    return when (action) {
        GatedAction.CREATE_PROJECT ->
            when {
                !role.canEdit() -> GateDecision.Denied("Viewers cannot create projects", false)
                quota != null && quota.projectsRemaining == 0 ->
                    GateDecision.Denied("Project limit reached", true)
                else -> GateDecision.Allowed
            }
        GatedAction.EDIT_PROJECT ->
            if (role.canEdit()) {
                GateDecision.Allowed
            } else {
                GateDecision.Denied("Viewers cannot edit", false)
            }
        GatedAction.DELETE_PROJECT ->
            if (role.atLeast(AccountRole.ADMIN)) {
                GateDecision.Allowed
            } else {
                GateDecision.Denied("Only admins can delete projects", false)
            }
        GatedAction.RENDER ->
            when {
                !role.canRender() -> GateDecision.Denied("Viewers cannot render", false)
                quota != null && quota.renderMinutesRemaining == 0 ->
                    GateDecision.Denied("Render minutes exhausted", true)
                else -> GateDecision.Allowed
            }
        GatedAction.PUBLISH ->
            if (role.canPublish()) {
                GateDecision.Allowed
            } else {
                GateDecision.Denied("Viewers cannot publish", false)
            }
        GatedAction.INVITE_MEMBER ->
            when {
                !role.canManageMembers() ->
                    GateDecision.Denied("Only admins can invite members", false)
                quota != null && quota.memberCount >= plan.maxMembers ->
                    GateDecision.Denied("Member limit reached", true)
                else -> GateDecision.Allowed
            }
        GatedAction.MANAGE_BILLING ->
            if (role.canManageBilling()) {
                GateDecision.Allowed
            } else {
                GateDecision.Denied("Only the owner manages billing", false)
            }
        GatedAction.EXPORT_4K ->
            if (plan.maxResolutionHeight >= 2160) {
                GateDecision.Allowed
            } else {
                GateDecision.Denied("4K export needs Pro", true)
            }
        GatedAction.REMOVE_WATERMARK ->
            if (!plan.watermark) {
                GateDecision.Allowed
            } else {
                GateDecision.Denied("Watermark removal needs a paid plan", true)
            }
    }
}
