package com.rotalex.videostudio.core.engine.factory

/** Built-in roles. Custom roles layer extra grants/denies on top of these. */
enum class Role(
    val displayName: String,
    val power: Int,
) {
    GUEST("Guest", 0),
    VIEWER("Viewer", 10),
    REVIEWER("Reviewer", 20),
    CREATOR("Creator", 30),
    EDITOR("Editor", 40),
    BILLING("Billing", 35),
    AI_AGENT("AI agent", 25),
    ADMIN("Admin", 80),
    OWNER("Owner", 100),
    ;

    fun atLeast(other: Role): Boolean = power >= other.power

    companion object {
        fun humanRoles(): List<Role> = entries.filter { it != AI_AGENT }

        fun assignableBy(actor: Role): List<Role> =
            when (actor) {
                OWNER -> entries.toList()
                ADMIN -> entries.filter { it != OWNER && it != ADMIN }
                else -> emptyList()
            }
    }
}

enum class RiskLevel { LOW, MEDIUM, HIGH, CRITICAL }

enum class Resource {
    ACCOUNT,
    MEMBER,
    TEAM,
    ROLE,
    INVITATION,
    API_KEY,
    BILLING,
    QUOTA,
    PROJECT,
    VIDEO,
    VERSION,
    TEMPLATE,
    FOLDER,
    COLLECTION,
    ASSET,
    RENDITION,
    SHARE,
    COMMENT,
    REVIEW,
    EXPORT,
    IMPORT,
    AUDIT,
    POLICY,
    NOTIFICATION,
    PUBLISH,
    ANALYTICS,
    BRAND,
    SETTINGS,
    AI,
}

enum class Action {
    APPROVE,
    APPROVE_ACTION,
    APPROVE_OVERAGE,
    ARCHIVE,
    ASSIGN,
    BRANCH,
    BROADCAST,
    CANCEL,
    CHANGE_PLAN,
    CHANGE_ROLE,
    CREATE,
    CREATE_LINK,
    DELETE,
    DELETE_ANY,
    DOWNLOAD,
    DOWNLOAD_INVOICE,
    DRY_RUN,
    DUPLICATE,
    EXPORT,
    EXPORT_DATA,
    FORK,
    GRANT_ACCESS,
    INVITE,
    MANAGE_CHANNELS,
    MANAGE_LIMITS,
    MANAGE_MEMBERS,
    MOVE,
    OVERRIDE,
    PUBLISH,
    READ,
    READ_ACTIVITY,
    READ_AUDIT,
    READ_CALENDAR,
    READ_INVOICES,
    READ_LEDGER,
    READ_OWN,
    READ_REVENUE,
    REMOVE,
    RENDER,
    REORDER,
    REPLACE,
    REQUEST,
    REQUEST_CHANGES,
    RESEND,
    RESOLVE,
    REVOKE,
    REVOKE_LINK,
    ROLLBACK,
    ROTATE,
    RUN_RECIPE,
    SCHEDULE,
    SHARE,
    SUSPEND,
    TAG,
    TRANSFER,
    TRANSFER_OWNERSHIP,
    UNPUBLISH,
    UPDATE,
    UPDATE_OWN,
    UPDATE_PAYMENT,
    UPLOAD,
}

/**
 * Permission catalog. Each entry names the resource, the action, a risk
 * level used for audit/confirmation UX, and the built-in roles that hold it
 * by default. Custom roles and per-member overrides are evaluated in
 * [Authorization]; this catalog is the single source of truth for defaults.
 */
enum class Permission(
    val resource: Resource,
    val action: Action,
    val risk: RiskLevel,
    val defaultRoles: Set<Role>,
) {
    ACCOUNT_READ(
        Resource.ACCOUNT,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    ACCOUNT_UPDATE(Resource.ACCOUNT, Action.UPDATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    ACCOUNT_DELETE(Resource.ACCOUNT, Action.DELETE, RiskLevel.CRITICAL, setOf(Role.OWNER)),
    ACCOUNT_TRANSFER_OWNERSHIP(Resource.ACCOUNT, Action.TRANSFER_OWNERSHIP, RiskLevel.CRITICAL, setOf(Role.OWNER)),
    ACCOUNT_SUSPEND(Resource.ACCOUNT, Action.SUSPEND, RiskLevel.CRITICAL, setOf(Role.OWNER)),
    ACCOUNT_EXPORT_DATA(Resource.ACCOUNT, Action.EXPORT_DATA, RiskLevel.CRITICAL, setOf(Role.OWNER)),
    MEMBER_READ(
        Resource.MEMBER,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    MEMBER_INVITE(Resource.MEMBER, Action.INVITE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    MEMBER_REMOVE(Resource.MEMBER, Action.REMOVE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    MEMBER_CHANGE_ROLE(Resource.MEMBER, Action.CHANGE_ROLE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    MEMBER_READ_ACTIVITY(Resource.MEMBER, Action.READ_ACTIVITY, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    TEAM_READ(
        Resource.TEAM,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    TEAM_CREATE(Resource.TEAM, Action.CREATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    TEAM_UPDATE(Resource.TEAM, Action.UPDATE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    TEAM_DELETE(Resource.TEAM, Action.DELETE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    TEAM_MANAGE_MEMBERS(Resource.TEAM, Action.MANAGE_MEMBERS, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    ROLE_READ(
        Resource.ROLE,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    ROLE_CREATE(Resource.ROLE, Action.CREATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    ROLE_UPDATE(Resource.ROLE, Action.UPDATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    ROLE_DELETE(Resource.ROLE, Action.DELETE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    ROLE_ASSIGN(Resource.ROLE, Action.ASSIGN, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    INVITATION_READ(Resource.INVITATION, Action.READ, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    INVITATION_CREATE(Resource.INVITATION, Action.CREATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    INVITATION_REVOKE(Resource.INVITATION, Action.REVOKE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    INVITATION_RESEND(Resource.INVITATION, Action.RESEND, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    API_KEY_READ(Resource.API_KEY, Action.READ, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    API_KEY_CREATE(Resource.API_KEY, Action.CREATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    API_KEY_REVOKE(Resource.API_KEY, Action.REVOKE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    API_KEY_ROTATE(Resource.API_KEY, Action.ROTATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    BILLING_READ(Resource.BILLING, Action.READ, RiskLevel.MEDIUM, setOf(Role.BILLING, Role.ADMIN, Role.OWNER)),
    BILLING_UPDATE_PAYMENT(Resource.BILLING, Action.UPDATE_PAYMENT, RiskLevel.CRITICAL, setOf(Role.BILLING, Role.OWNER)),
    BILLING_CHANGE_PLAN(Resource.BILLING, Action.CHANGE_PLAN, RiskLevel.HIGH, setOf(Role.BILLING, Role.OWNER)),
    BILLING_READ_INVOICES(Resource.BILLING, Action.READ_INVOICES, RiskLevel.MEDIUM, setOf(Role.BILLING, Role.ADMIN, Role.OWNER)),
    BILLING_DOWNLOAD_INVOICE(Resource.BILLING, Action.DOWNLOAD_INVOICE, RiskLevel.MEDIUM, setOf(Role.BILLING, Role.ADMIN, Role.OWNER)),
    QUOTA_READ(
        Resource.QUOTA,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    QUOTA_MANAGE_LIMITS(Resource.QUOTA, Action.MANAGE_LIMITS, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    QUOTA_READ_LEDGER(Resource.QUOTA, Action.READ_LEDGER, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    QUOTA_APPROVE_OVERAGE(Resource.QUOTA, Action.APPROVE_OVERAGE, RiskLevel.CRITICAL, setOf(Role.BILLING, Role.OWNER)),
    PROJECT_READ(
        Resource.PROJECT,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    PROJECT_CREATE(
        Resource.PROJECT,
        Action.CREATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    PROJECT_UPDATE(
        Resource.PROJECT,
        Action.UPDATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    PROJECT_DELETE(Resource.PROJECT, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    PROJECT_ARCHIVE(Resource.PROJECT, Action.ARCHIVE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    PROJECT_DUPLICATE(
        Resource.PROJECT,
        Action.DUPLICATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    PROJECT_TRANSFER(Resource.PROJECT, Action.TRANSFER, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    VIDEO_READ(
        Resource.VIDEO,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.GUEST, Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER),
    ),
    VIDEO_CREATE(Resource.VIDEO, Action.CREATE, RiskLevel.MEDIUM, setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT)),
    VIDEO_UPDATE(Resource.VIDEO, Action.UPDATE, RiskLevel.MEDIUM, setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT)),
    VIDEO_DELETE(Resource.VIDEO, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    VIDEO_RENDER(Resource.VIDEO, Action.RENDER, RiskLevel.MEDIUM, setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT)),
    VIDEO_PUBLISH(Resource.VIDEO, Action.PUBLISH, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    VIDEO_ARCHIVE(Resource.VIDEO, Action.ARCHIVE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    VIDEO_DUPLICATE(
        Resource.VIDEO,
        Action.DUPLICATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    VERSION_READ(
        Resource.VERSION,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    VERSION_CREATE(
        Resource.VERSION,
        Action.CREATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    VERSION_DELETE(Resource.VERSION, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    VERSION_TAG(Resource.VERSION, Action.TAG, RiskLevel.MEDIUM, setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT)),
    VERSION_ROLLBACK(Resource.VERSION, Action.ROLLBACK, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    VERSION_BRANCH(
        Resource.VERSION,
        Action.BRANCH,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    TEMPLATE_READ(
        Resource.TEMPLATE,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    TEMPLATE_CREATE(
        Resource.TEMPLATE,
        Action.CREATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    TEMPLATE_UPDATE(
        Resource.TEMPLATE,
        Action.UPDATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    TEMPLATE_DELETE(Resource.TEMPLATE, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    TEMPLATE_PUBLISH(Resource.TEMPLATE, Action.PUBLISH, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    TEMPLATE_FORK(
        Resource.TEMPLATE,
        Action.FORK,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    TEMPLATE_SHARE(Resource.TEMPLATE, Action.SHARE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    FOLDER_READ(
        Resource.FOLDER,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    FOLDER_CREATE(
        Resource.FOLDER,
        Action.CREATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    FOLDER_UPDATE(
        Resource.FOLDER,
        Action.UPDATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    FOLDER_DELETE(Resource.FOLDER, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    FOLDER_MOVE(Resource.FOLDER, Action.MOVE, RiskLevel.MEDIUM, setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT)),
    COLLECTION_READ(
        Resource.COLLECTION,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    COLLECTION_CREATE(
        Resource.COLLECTION,
        Action.CREATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    COLLECTION_UPDATE(
        Resource.COLLECTION,
        Action.UPDATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    COLLECTION_DELETE(Resource.COLLECTION, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    COLLECTION_REORDER(
        Resource.COLLECTION,
        Action.REORDER,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    ASSET_READ(
        Resource.ASSET,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    ASSET_UPLOAD(Resource.ASSET, Action.UPLOAD, RiskLevel.MEDIUM, setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT)),
    ASSET_DELETE(Resource.ASSET, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    ASSET_REPLACE(
        Resource.ASSET,
        Action.REPLACE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    RENDITION_READ(
        Resource.RENDITION,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    RENDITION_CREATE(
        Resource.RENDITION,
        Action.CREATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    RENDITION_DELETE(Resource.RENDITION, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    RENDITION_DOWNLOAD(
        Resource.RENDITION,
        Action.DOWNLOAD,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    SHARE_READ(Resource.SHARE, Action.READ, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    SHARE_CREATE_LINK(Resource.SHARE, Action.CREATE_LINK, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    SHARE_REVOKE_LINK(Resource.SHARE, Action.REVOKE_LINK, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    SHARE_GRANT_ACCESS(Resource.SHARE, Action.GRANT_ACCESS, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    COMMENT_READ(
        Resource.COMMENT,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER),
    ),
    COMMENT_CREATE(
        Resource.COMMENT,
        Action.CREATE,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER),
    ),
    COMMENT_UPDATE_OWN(
        Resource.COMMENT,
        Action.UPDATE_OWN,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER),
    ),
    COMMENT_DELETE_ANY(Resource.COMMENT, Action.DELETE_ANY, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    COMMENT_RESOLVE(Resource.COMMENT, Action.RESOLVE, RiskLevel.MEDIUM, setOf(Role.REVIEWER, Role.EDITOR, Role.ADMIN, Role.OWNER)),
    REVIEW_READ(
        Resource.REVIEW,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    REVIEW_REQUEST(
        Resource.REVIEW,
        Action.REQUEST,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    REVIEW_APPROVE(Resource.REVIEW, Action.APPROVE, RiskLevel.MEDIUM, setOf(Role.REVIEWER, Role.EDITOR, Role.ADMIN, Role.OWNER)),
    REVIEW_REQUEST_CHANGES(
        Resource.REVIEW,
        Action.REQUEST_CHANGES,
        RiskLevel.MEDIUM,
        setOf(Role.REVIEWER, Role.EDITOR, Role.ADMIN, Role.OWNER),
    ),
    REVIEW_OVERRIDE(Resource.REVIEW, Action.OVERRIDE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    EXPORT_READ(
        Resource.EXPORT,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    EXPORT_CREATE(
        Resource.EXPORT,
        Action.CREATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    EXPORT_DOWNLOAD(
        Resource.EXPORT,
        Action.DOWNLOAD,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    EXPORT_DELETE(Resource.EXPORT, Action.DELETE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    IMPORT_CREATE(
        Resource.IMPORT,
        Action.CREATE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    IMPORT_READ(
        Resource.IMPORT,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    IMPORT_CANCEL(Resource.IMPORT, Action.CANCEL, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    AUDIT_READ(Resource.AUDIT, Action.READ, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    AUDIT_EXPORT(Resource.AUDIT, Action.EXPORT, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    POLICY_READ(Resource.POLICY, Action.READ, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    POLICY_CREATE(Resource.POLICY, Action.CREATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    POLICY_UPDATE(Resource.POLICY, Action.UPDATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    POLICY_DELETE(Resource.POLICY, Action.DELETE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    NOTIFICATION_READ_OWN(
        Resource.NOTIFICATION,
        Action.READ_OWN,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    NOTIFICATION_UPDATE_OWN(
        Resource.NOTIFICATION,
        Action.UPDATE_OWN,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    NOTIFICATION_BROADCAST(Resource.NOTIFICATION, Action.BROADCAST, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    PUBLISH_SCHEDULE(Resource.PUBLISH, Action.SCHEDULE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    PUBLISH_UNPUBLISH(Resource.PUBLISH, Action.UNPUBLISH, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    PUBLISH_READ_CALENDAR(
        Resource.PUBLISH,
        Action.READ_CALENDAR,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    PUBLISH_MANAGE_CHANNELS(Resource.PUBLISH, Action.MANAGE_CHANNELS, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    ANALYTICS_READ(
        Resource.ANALYTICS,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    ANALYTICS_EXPORT(Resource.ANALYTICS, Action.EXPORT, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    ANALYTICS_READ_REVENUE(Resource.ANALYTICS, Action.READ_REVENUE, RiskLevel.MEDIUM, setOf(Role.BILLING, Role.ADMIN, Role.OWNER)),
    BRAND_READ(
        Resource.BRAND,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    BRAND_UPDATE(Resource.BRAND, Action.UPDATE, RiskLevel.HIGH, setOf(Role.EDITOR, Role.ADMIN, Role.OWNER)),
    SETTINGS_READ(
        Resource.SETTINGS,
        Action.READ,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    SETTINGS_UPDATE(Resource.SETTINGS, Action.UPDATE, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    AI_RUN_RECIPE(
        Resource.AI,
        Action.RUN_RECIPE,
        RiskLevel.MEDIUM,
        setOf(Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    AI_DRY_RUN(
        Resource.AI,
        Action.DRY_RUN,
        RiskLevel.LOW,
        setOf(Role.VIEWER, Role.REVIEWER, Role.CREATOR, Role.EDITOR, Role.ADMIN, Role.OWNER, Role.AI_AGENT),
    ),
    AI_APPROVE_ACTION(Resource.AI, Action.APPROVE_ACTION, RiskLevel.MEDIUM, setOf(Role.REVIEWER, Role.EDITOR, Role.ADMIN, Role.OWNER)),
    AI_READ_AUDIT(Resource.AI, Action.READ_AUDIT, RiskLevel.HIGH, setOf(Role.ADMIN, Role.OWNER)),
    ;

    fun grantedTo(role: Role): Boolean = role in defaultRoles

    fun requiresConfirmation(): Boolean = risk == RiskLevel.CRITICAL

    fun key(): String = name.lowercase().replace('_', ':')

    companion object {
        fun forRole(role: Role): Set<Permission> = entries.filter { it.grantedTo(role) }.toSet()

        fun forResource(resource: Resource): List<Permission> = entries.filter { it.resource == resource }

        fun byKey(key: String): Permission? = entries.firstOrNull { it.key() == key.lowercase() || it.name == key.uppercase() }

        fun critical(): List<Permission> = entries.filter { it.risk == RiskLevel.CRITICAL }

        /** Permissions a role gains moving to [to]; used in role-change previews. */
        fun gained(
            from: Role,
            to: Role,
        ): Set<Permission> = forRole(to) - forRole(from)

        fun lost(
            from: Role,
            to: Role,
        ): Set<Permission> = forRole(from) - forRole(to)
    }
}

/** Scope a grant applies to. Narrower scopes win when resolving conflicts. */
sealed interface PermissionScope {
    val specificity: Int

    data object AccountWide : PermissionScope {
        override val specificity: Int = 0
    }

    data class TeamScope(
        val teamId: String,
    ) : PermissionScope {
        override val specificity: Int = 10
    }

    data class ProjectScope(
        val projectId: String,
    ) : PermissionScope {
        override val specificity: Int = 20
    }

    data class ResourceScope(
        val resourceId: String,
    ) : PermissionScope {
        override val specificity: Int = 30
    }

    fun covers(other: PermissionScope): Boolean =
        when (this) {
            AccountWide -> true
            is TeamScope -> other is TeamScope && teamId == other.teamId
            is ProjectScope -> other is ProjectScope && projectId == other.projectId
            is ResourceScope -> other is ResourceScope && resourceId == other.resourceId
        }

    fun describe(): String =
        when (this) {
            AccountWide -> "account"
            is TeamScope -> "team:$teamId"
            is ProjectScope -> "project:$projectId"
            is ResourceScope -> "resource:$resourceId"
        }
}

enum class GrantEffect { ALLOW, DENY }

/** One explicit grant or deny, possibly expiring. Denies always win ties. */
data class PermissionGrant(
    val permission: Permission,
    val effect: GrantEffect,
    val scope: PermissionScope = PermissionScope.AccountWide,
    val expiresAtEpochSec: Long? = null,
    val grantedByUserId: String? = null,
    val reason: String? = null,
) {
    fun isActive(nowEpochSec: Long): Boolean = expiresAtEpochSec == null || expiresAtEpochSec > nowEpochSec

    fun describe(): String =
        "${effect.name} ${permission.key()} @ ${scope.describe()}" +
            (expiresAtEpochSec?.let { " until ${FactoryTime.formatEpochSec(it)}" } ?: "")
}

/** Custom role defined by an account on top of a base built-in role. */
data class CustomRole(
    val id: String,
    val accountId: String,
    val name: String,
    val baseRole: Role,
    val grants: List<PermissionGrant> = emptyList(),
    val createdByUserId: String,
    val createdAtEpochSec: Long,
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.ROLE)) { "malformed role id" }
        require(name.isNotBlank() && name.length <= 64) { "invalid role name" }
        require(baseRole != Role.OWNER) { "custom roles cannot be based on OWNER" }
    }

    fun effectivePermissions(nowEpochSec: Long): Set<Permission> {
        val result = Permission.forRole(baseRole).toMutableSet()
        for (grant in grants.filter { it.isActive(nowEpochSec) }) {
            if (grant.scope == PermissionScope.AccountWide) {
                if (grant.effect == GrantEffect.ALLOW) {
                    result += grant.permission
                } else {
                    result -= grant.permission
                }
            }
        }
        return result
    }

    fun withGrant(grant: PermissionGrant): CustomRole = copy(grants = grants + grant, revision = revision.next())

    fun withoutPermission(permission: Permission): CustomRole =
        copy(grants = grants.filter { it.permission != permission }, revision = revision.next())

    /** Escalation guard: a custom role may never hold owner-only permissions. */
    fun escalationProblems(): List<String> =
        grants
            .filter { it.effect == GrantEffect.ALLOW }
            .filter { it.permission.defaultRoles == setOf(Role.OWNER) }
            .map { "custom role cannot grant owner-only ${it.permission.key()}" }
}
