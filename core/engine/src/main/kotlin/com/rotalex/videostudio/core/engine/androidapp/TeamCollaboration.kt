package com.rotalex.videostudio.core.engine.androidapp

/**
 * Team collaboration model: members, invites, comments and the activity
 * feed. Sharing is account-scoped; roles come from [AccountRole] and every
 * mutation here is also an outbox mutation when offline.
 */
public data class TeamMember(
    public val userId: String,
    public val displayName: String,
    public val email: String,
    public val role: AccountRole,
    public val joinedAtMs: EpochMs,
    public val lastActiveAtMs: EpochMs? = null,
    public val avatarUrl: String? = null,
) {
    public val isOwner: Boolean get() = role == AccountRole.OWNER
}

public enum class InviteState { PENDING, ACCEPTED, EXPIRED, REVOKED, DECLINED }

public data class TeamInvite(
    public val id: String,
    public val accountId: AccountId,
    public val email: String,
    public val role: AccountRole,
    public val code: String,
    public val invitedBy: String,
    public val createdAtMs: EpochMs,
    public val expiresAtMs: EpochMs,
    public val state: InviteState = InviteState.PENDING,
) {
    public fun isExpiredAt(nowMs: EpochMs): Boolean = state == InviteState.PENDING && nowMs > expiresAtMs

    public fun effectiveState(nowMs: EpochMs): InviteState = if (isExpiredAt(nowMs)) InviteState.EXPIRED else state

    public fun inviteUrl(): String = DeepLinks.inviteUrl(code)
}

public data class TeamState(
    public val members: List<TeamMember> = emptyList(),
    public val invites: List<TeamInvite> = emptyList(),
) {
    public val owners: List<TeamMember> get() = members.filter { it.isOwner }

    public fun member(userId: String): TeamMember? = members.firstOrNull { it.userId == userId }

    public fun pendingInvites(nowMs: EpochMs): List<TeamInvite> = invites.filter { it.effectiveState(nowMs) == InviteState.PENDING }

    /**
     * Inviting validates: inviter role, plan member cap (counting pending
     * invites), duplicate member/invite, and that nobody invites an owner
     * (ownership transfer is a separate, explicit flow).
     */
    public fun invite(
        invite: TeamInvite,
        inviterRole: AccountRole,
        plan: PlanTier,
        nowMs: EpochMs,
    ): AppResult<TeamState> {
        if (!inviterRole.canManageMembers()) {
            return err(AppError.Forbidden("invite_member"))
        }
        if (invite.role == AccountRole.OWNER) {
            return err(AppError.Validation("role", "cannot invite as owner"))
        }
        if (validateEmail(invite.email).isErr) {
            return err(AppError.Validation("email", "enter a valid email"))
        }
        if (members.any { it.email.equals(invite.email, ignoreCase = true) }) {
            return err(AppError.Conflict("already a member"))
        }
        if (pendingInvites(nowMs).any {
                it.email.equals(invite.email, ignoreCase = true)
            }
        ) {
            return err(AppError.Conflict("invite already pending"))
        }
        val seatsUsed = members.size + pendingInvites(nowMs).size
        if (seatsUsed >= plan.maxMembers) {
            return err(AppError.QuotaExceeded("members", plan.maxMembers.toLong()))
        }
        return ok(copy(invites = invites + invite))
    }

    public fun revokeInvite(
        inviteId: String,
        actorRole: AccountRole,
    ): AppResult<TeamState> {
        if (!actorRole.canManageMembers()) return err(AppError.Forbidden("revoke_invite"))
        val invite =
            invites.firstOrNull { it.id == inviteId }
                ?: return err(AppError.NotFound("invite", inviteId))
        if (invite.state != InviteState.PENDING) {
            return err(AppError.Conflict("invite is not pending"))
        }
        return ok(
            copy(
                invites =
                    invites.map {
                        if (it.id == inviteId) it.copy(state = InviteState.REVOKED) else it
                    },
            ),
        )
    }

    /**
     * Role changes: admins cannot promote above themselves, the last owner
     * cannot be demoted or removed (the account would be orphaned).
     */
    public fun changeRole(
        userId: String,
        newRole: AccountRole,
        actorRole: AccountRole,
    ): AppResult<TeamState> {
        if (!actorRole.canManageMembers()) return err(AppError.Forbidden("change_role"))
        val member = member(userId) ?: return err(AppError.NotFound("member", userId))
        if (newRole == AccountRole.OWNER && actorRole != AccountRole.OWNER) {
            return err(AppError.Forbidden("promote_to_owner"))
        }
        if (member.isOwner && newRole != AccountRole.OWNER && owners.size <= 1) {
            return err(AppError.Conflict("cannot demote the last owner"))
        }
        return ok(
            copy(
                members =
                    members.map {
                        if (it.userId == userId) it.copy(role = newRole) else it
                    },
            ),
        )
    }

    public fun removeMember(
        userId: String,
        actorRole: AccountRole,
    ): AppResult<TeamState> {
        if (!actorRole.canManageMembers()) return err(AppError.Forbidden("remove_member"))
        val member = member(userId) ?: return err(AppError.NotFound("member", userId))
        if (member.isOwner && owners.size <= 1) {
            return err(AppError.Conflict("cannot remove the last owner"))
        }
        if (member.isOwner && actorRole != AccountRole.OWNER) {
            return err(AppError.Forbidden("remove_owner"))
        }
        return ok(copy(members = members.filterNot { it.userId == userId }))
    }

    /** Accepting an invite by code; expired/revoked codes fail cleanly. */
    public fun acceptInvite(
        code: String,
        newMember: TeamMember,
        nowMs: EpochMs,
    ): AppResult<TeamState> {
        val invite =
            invites.firstOrNull { it.code == code }
                ?: return err(AppError.NotFound("invite", code))
        return when (invite.effectiveState(nowMs)) {
            InviteState.PENDING ->
                ok(
                    copy(
                        members = members + newMember.copy(role = invite.role),
                        invites =
                            invites.map {
                                if (it.id == invite.id) it.copy(state = InviteState.ACCEPTED) else it
                            },
                    ),
                )
            InviteState.EXPIRED -> err(AppError.Validation("invite", "invite expired"))
            InviteState.REVOKED -> err(AppError.Validation("invite", "invite revoked"))
            else -> err(AppError.Conflict("invite already used"))
        }
    }
}

/** Deterministic invite code from a seeded RNG (server mints real codes). */
public fun mintInviteCode(rng: SeededRng): String {
    val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    return buildString {
        repeat(4) { append(alphabet[rng.nextInt(alphabet.length)]) }
        append('-')
        repeat(4) { append(alphabet[rng.nextInt(alphabet.length)]) }
    }
}

/** Comments anchored to a video timestamp or a project. */
public data class Comment(
    public val id: String,
    public val projectId: ProjectId,
    public val videoId: VideoId?,
    public val authorId: String,
    public val authorName: String,
    public val body: String,
    public val atVideoMs: Long?,
    public val createdAtMs: EpochMs,
    public val editedAtMs: EpochMs? = null,
    public val resolved: Boolean = false,
    public val parentId: String? = null,
) {
    public val isReply: Boolean get() = parentId != null
    public val isAnchored: Boolean get() = atVideoMs != null
}

public fun validateCommentBody(body: String): AppResult<String> {
    val trimmed = body.trim()
    return when {
        trimmed.isEmpty() -> err(AppError.Validation("body", "comment is empty"))
        trimmed.length > 2_000 -> err(AppError.Validation("body", "comment too long"))
        else -> ok(trimmed)
    }
}

/** Thread view: top-level comments with their replies, anchored first. */
public data class CommentThread(
    public val root: Comment,
    public val replies: List<Comment>,
)

public fun buildThreads(comments: List<Comment>): List<CommentThread> {
    val repliesByParent = comments.filter { it.isReply }.groupBy { it.parentId }
    return comments
        .filter { !it.isReply }
        .sortedWith(
            compareBy<Comment> { it.resolved }
                .thenBy { it.atVideoMs ?: Long.MAX_VALUE }
                .thenBy { it.createdAtMs },
        ).map { root ->
            CommentThread(
                root = root,
                replies =
                    (repliesByParent[root.id] ?: emptyList())
                        .sortedBy { it.createdAtMs },
            )
        }
}

public enum class ActivityKind {
    PROJECT_CREATED,
    PROJECT_RENAMED,
    VIDEO_ADDED,
    VIDEO_EDITED,
    RENDER_COMPLETED,
    RENDER_FAILED,
    COMMENT_ADDED,
    MEMBER_JOINED,
    MEMBER_INVITED,
    PUBLISHED,
    ASSET_UPLOADED,
    PROJECT_ARCHIVED,
}

public data class ActivityEntry(
    public val id: String,
    public val kind: ActivityKind,
    public val actorName: String,
    public val projectId: ProjectId?,
    public val summary: String,
    public val atMs: EpochMs,
    public val stamp: StampedEvent? = null,
)

/** Activity feed ordering: causal stamp when present, else wall time. */
public fun sortActivity(entries: List<ActivityEntry>): List<ActivityEntry> =
    entries.sortedWith { a, b ->
        val stampA = a.stamp
        val stampB = b.stamp
        if (stampA != null && stampB != null) {
            stampB.compareTo(stampA)
        } else {
            b.atMs.compareTo(a.atMs)
        }
    }

/** Presence: who is looking at the project right now (ephemeral). */
public data class PresenceEntry(
    public val userId: String,
    public val displayName: String,
    public val projectId: ProjectId,
    public val lastSeenAtMs: EpochMs,
    public val editingVideoId: VideoId? = null,
)

public fun activePresence(
    entries: List<PresenceEntry>,
    projectId: ProjectId,
    nowMs: EpochMs,
    timeoutMs: Long = 60_000,
): List<PresenceEntry> =
    entries
        .filter { it.projectId == projectId && nowMs - it.lastSeenAtMs <= timeoutMs }
        .distinctBy { it.userId }
        .sortedBy { it.displayName.lowercase() }
