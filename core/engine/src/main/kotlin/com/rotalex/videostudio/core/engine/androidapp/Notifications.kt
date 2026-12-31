package com.rotalex.videostudio.core.engine.androidapp

/**
 * Notification model: channels, permission state, grouping, dedup, quiet
 * hours, actions and the in-app inbox. The shell maps [NotificationSpec]
 * onto NotificationCompat; every policy decision (show now? group? silence?
 * collapse?) is made here and is testable without Android.
 */
public enum class NotificationChannelId(
    public val androidId: String,
    public val displayName: String,
    public val defaultImportance: Importance,
) {
    RENDER_PROGRESS("render_progress", "Render progress", Importance.LOW),
    RENDER_DONE("render_done", "Render finished", Importance.DEFAULT),
    SYNC("sync", "Sync", Importance.LOW),
    COLLABORATION("collaboration", "Collaboration", Importance.DEFAULT),
    PUBLISHING("publishing", "Publishing", Importance.DEFAULT),
    ACCOUNT("account", "Account", Importance.HIGH),
    PROMOTIONS("promotions", "Tips and offers", Importance.LOW),
}

public enum class Importance { MIN, LOW, DEFAULT, HIGH, MAX }

public enum class NotificationKind {
    RENDER_COMPLETED,
    RENDER_FAILED,
    RENDER_PROGRESS,
    SYNC_CONFLICT,
    SYNC_FAILED,
    PROJECT_SHARED,
    COMMENT_ADDED,
    INVITE_RECEIVED,
    PUBLISH_SUCCEEDED,
    PUBLISH_FAILED,
    SCHEDULED_POST_DUE,
    STORAGE_ALMOST_FULL,
    QUOTA_ALMOST_FULL,
    SESSION_EXPIRED,
    UPDATE_AVAILABLE,
    TIP,
}

public fun channelFor(kind: NotificationKind): NotificationChannelId =
    when (kind) {
        NotificationKind.RENDER_PROGRESS -> NotificationChannelId.RENDER_PROGRESS
        NotificationKind.RENDER_COMPLETED, NotificationKind.RENDER_FAILED ->
            NotificationChannelId.RENDER_DONE
        NotificationKind.SYNC_CONFLICT, NotificationKind.SYNC_FAILED ->
            NotificationChannelId.SYNC
        NotificationKind.PROJECT_SHARED, NotificationKind.COMMENT_ADDED,
        NotificationKind.INVITE_RECEIVED,
        -> NotificationChannelId.COLLABORATION
        NotificationKind.PUBLISH_SUCCEEDED, NotificationKind.PUBLISH_FAILED,
        NotificationKind.SCHEDULED_POST_DUE,
        -> NotificationChannelId.PUBLISHING
        NotificationKind.STORAGE_ALMOST_FULL, NotificationKind.QUOTA_ALMOST_FULL,
        NotificationKind.SESSION_EXPIRED, NotificationKind.UPDATE_AVAILABLE,
        ->
            NotificationChannelId.ACCOUNT
        NotificationKind.TIP -> NotificationChannelId.PROMOTIONS
    }

public data class NotificationAction(
    public val id: String,
    public val label: String,
    /** Deep link or route opened when tapped; null = dismiss only. */
    public val targetRoute: String? = null,
    public val destructive: Boolean = false,
)

public data class NotificationSpec(
    /** Stable id: re-posting with the same id replaces, never duplicates. */
    public val id: Int,
    public val kind: NotificationKind,
    public val title: String,
    public val body: String,
    public val channel: NotificationChannelId = channelFor(kind),
    public val importance: Importance = channel.defaultImportance,
    public val groupKey: String? = null,
    public val targetRoute: String? = null,
    public val actions: List<NotificationAction> = emptyList(),
    public val progress: Progress? = null,
    public val ongoing: Boolean = false,
    public val autoCancel: Boolean = true,
    public val createdAtMs: EpochMs = 0,
    /** Dedup key: same key inside the window collapses to one notification. */
    public val dedupKey: String? = null,
) {
    init {
        require(title.isNotBlank()) { "notification title required" }
        require(actions.size <= 3) { "Android shows at most 3 actions" }
    }

    public val isSilentProgress: Boolean
        get() = kind == NotificationKind.RENDER_PROGRESS
}

/** Deterministic notification ids derived from the entity they describe. */
public object NotificationIds {
    public fun forRender(jobId: RenderJobId): Int = 10_000 + (stableHash(jobId.value) % 100_000).toInt().let { if (it < 0) -it else it }

    public fun forRenderProgress(): Int = 9_001

    public fun forSync(accountId: AccountId): Int = 20_000 + (stableHash(accountId.value) % 10_000).toInt().let { if (it < 0) -it else it }

    public fun forInboxItem(itemId: String): Int = 30_000 + (stableHash(itemId) % 100_000).toInt().let { if (it < 0) -it else it }

    public const val GROUP_SUMMARY_BASE: Int = 8_000
}

public enum class NotificationPermission {
    /** Pre-Android 13: no runtime permission needed. */
    NOT_REQUIRED,
    GRANTED,
    DENIED_CAN_ASK,
    DENIED_PERMANENT,
    NOT_ASKED,
}

public data class NotificationPreferences(
    public val enabledChannels: Set<NotificationChannelId> =
        NotificationChannelId.entries.toSet() - NotificationChannelId.PROMOTIONS,
    public val quietHours: QuietHours? = null,
    public val renderDoneEnabled: Boolean = true,
    public val collaborationEnabled: Boolean = true,
    public val publishingEnabled: Boolean = true,
    public val groupRenderNotifications: Boolean = true,
) {
    public fun channelEnabled(channel: NotificationChannelId): Boolean = channel in enabledChannels
}

/** Quiet hours in local minutes-of-day; may wrap past midnight. */
public data class QuietHours(
    public val startMinuteOfDay: Int,
    public val endMinuteOfDay: Int,
) {
    init {
        require(startMinuteOfDay in 0..1439) { "start minute out of range" }
        require(endMinuteOfDay in 0..1439) { "end minute out of range" }
    }

    public fun contains(minuteOfDay: Int): Boolean {
        require(minuteOfDay in 0..1439) { "minute out of range" }
        return if (startMinuteOfDay <= endMinuteOfDay) {
            minuteOfDay in startMinuteOfDay until endMinuteOfDay
        } else {
            minuteOfDay >= startMinuteOfDay || minuteOfDay < endMinuteOfDay
        }
    }

    public companion object {
        public fun of(
            startHour: Int,
            endHour: Int,
        ): QuietHours = QuietHours(startHour * 60, endHour * 60)
    }
}

public sealed interface NotificationDecision {
    public data class Post(
        public val spec: NotificationSpec,
    ) : NotificationDecision

    public data class PostSilently(
        public val spec: NotificationSpec,
    ) : NotificationDecision

    /** Keep in the in-app inbox only (permission denied / channel off). */
    public data class InboxOnly(
        public val reason: String,
    ) : NotificationDecision

    public data class Suppressed(
        public val reason: String,
    ) : NotificationDecision
}

/**
 * The posting policy. Order matters: permission and channel gates first,
 * then dedup, then quiet hours (which downgrade to silent rather than
 * dropping — the user still finds it in the shade/inbox).
 */
public fun decideNotification(
    spec: NotificationSpec,
    permission: NotificationPermission,
    prefs: NotificationPreferences,
    minuteOfDay: Int,
    appInForeground: Boolean,
    recentlyPostedDedupKeys: Map<String, EpochMs>,
    nowMs: EpochMs,
    dedupWindowMs: Long = 60_000,
): NotificationDecision {
    if (permission == NotificationPermission.DENIED_PERMANENT ||
        permission == NotificationPermission.DENIED_CAN_ASK ||
        permission == NotificationPermission.NOT_ASKED
    ) {
        return NotificationDecision.InboxOnly("permission_not_granted")
    }
    if (!prefs.channelEnabled(spec.channel)) {
        return NotificationDecision.InboxOnly("channel_disabled")
    }
    when (spec.kind) {
        NotificationKind.RENDER_COMPLETED, NotificationKind.RENDER_FAILED ->
            if (!prefs.renderDoneEnabled) return NotificationDecision.InboxOnly("kind_disabled")
        NotificationKind.PROJECT_SHARED, NotificationKind.COMMENT_ADDED,
        NotificationKind.INVITE_RECEIVED,
        ->
            if (!prefs.collaborationEnabled) return NotificationDecision.InboxOnly("kind_disabled")
        NotificationKind.PUBLISH_SUCCEEDED, NotificationKind.PUBLISH_FAILED,
        NotificationKind.SCHEDULED_POST_DUE,
        ->
            if (!prefs.publishingEnabled) return NotificationDecision.InboxOnly("kind_disabled")
        else -> Unit
    }
    val dedupKey = spec.dedupKey
    if (dedupKey != null) {
        val last = recentlyPostedDedupKeys[dedupKey]
        if (last != null && nowMs - last < dedupWindowMs) {
            return NotificationDecision.Suppressed("duplicate")
        }
    }
    // Don't notify about things the user is already looking at.
    if (appInForeground && spec.kind == NotificationKind.RENDER_COMPLETED) {
        return NotificationDecision.InboxOnly("app_in_foreground")
    }
    val quiet = prefs.quietHours?.contains(minuteOfDay) == true
    val urgent = spec.importance == Importance.HIGH || spec.importance == Importance.MAX
    if (quiet && !urgent && !spec.ongoing) {
        return NotificationDecision.PostSilently(
            spec.copy(importance = Importance.LOW),
        )
    }
    return NotificationDecision.Post(spec)
}

/** Builders for the notifications the app actually sends. */
public object NotificationFactory {
    public fun renderCompleted(
        job: RenderJob,
        nowMs: EpochMs,
    ): NotificationSpec =
        NotificationSpec(
            id = NotificationIds.forRender(job.id),
            kind = NotificationKind.RENDER_COMPLETED,
            title = "Render finished",
            body = "\"${job.title}\" is ready · ${job.spec.label()}",
            groupKey = "renders",
            targetRoute = RouteCodec.encode(Destination.RenderDetail(job.id)),
            actions =
                listOf(
                    NotificationAction(
                        id = "watch",
                        label = "Watch",
                        targetRoute = RouteCodec.encode(Destination.VideoPlayer(job.videoId)),
                    ),
                    NotificationAction(
                        id = "share",
                        label = "Share",
                        targetRoute = RouteCodec.encode(Destination.ShareSheet(job.videoId)),
                    ),
                ),
            createdAtMs = nowMs,
            dedupKey = "render-done:${job.id.value}",
        )

    public fun renderFailed(
        job: RenderJob,
        nowMs: EpochMs,
    ): NotificationSpec =
        NotificationSpec(
            id = NotificationIds.forRender(job.id),
            kind = NotificationKind.RENDER_FAILED,
            title = "Render failed",
            body = "\"${job.title}\" could not be rendered. Tap to retry.",
            groupKey = "renders",
            targetRoute = RouteCodec.encode(Destination.RenderDetail(job.id)),
            actions =
                listOf(
                    NotificationAction(id = "retry", label = "Retry"),
                ),
            createdAtMs = nowMs,
            dedupKey = "render-failed:${job.id.value}:${job.attempts}",
        )

    public fun renderProgress(
        summary: RenderSummary,
        nowMs: EpochMs,
    ): NotificationSpec =
        NotificationSpec(
            id = NotificationIds.forRenderProgress(),
            kind = NotificationKind.RENDER_PROGRESS,
            title = summary.headline,
            body =
                if (summary.queuedCount > 0) {
                    "${summary.queuedCount} more in queue"
                } else {
                    ""
                },
            progress = summary.overallProgress,
            ongoing = true,
            autoCancel = false,
            targetRoute = RouteCodec.encode(Destination.RenderQueue()),
            createdAtMs = nowMs,
        )

    public fun syncConflict(
        count: Int,
        accountId: AccountId,
        nowMs: EpochMs,
    ): NotificationSpec =
        NotificationSpec(
            id = NotificationIds.forSync(accountId),
            kind = NotificationKind.SYNC_CONFLICT,
            title = "Sync conflict",
            body =
                if (count == 1) {
                    "1 change needs your review"
                } else {
                    "$count changes need your review"
                },
            targetRoute = RouteCodec.encode(Destination.NotificationsInbox),
            createdAtMs = nowMs,
            dedupKey = "sync-conflict:${accountId.value}",
        )

    public fun publishSucceeded(
        videoTitle: String,
        platform: String,
        videoId: VideoId,
        nowMs: EpochMs,
    ): NotificationSpec =
        NotificationSpec(
            id = NotificationIds.forInboxItem("publish:${videoId.value}:$platform"),
            kind = NotificationKind.PUBLISH_SUCCEEDED,
            title = "Published to $platform",
            body = "\"$videoTitle\" is live",
            groupKey = "publishing",
            targetRoute = RouteCodec.encode(Destination.VideoPlayer(videoId)),
            createdAtMs = nowMs,
            dedupKey = "publish-ok:${videoId.value}:$platform",
        )

    public fun storageAlmostFull(
        usedBytes: Long,
        limitBytes: Long,
        nowMs: EpochMs,
    ): NotificationSpec =
        NotificationSpec(
            id = NotificationIds.forInboxItem("storage-full"),
            kind = NotificationKind.STORAGE_ALMOST_FULL,
            title = "Storage almost full",
            body = "${Bytes.format(usedBytes)} of ${Bytes.format(limitBytes)} used",
            targetRoute = RouteCodec.encode(Destination.StorageManager),
            createdAtMs = nowMs,
            dedupKey = "storage-full",
        )

    public fun groupSummary(
        groupKey: String,
        count: Int,
        nowMs: EpochMs,
    ): NotificationSpec =
        NotificationSpec(
            id =
                NotificationIds.GROUP_SUMMARY_BASE +
                    (stableHash(groupKey) % 1_000).toInt().let { if (it < 0) -it else it },
            kind = NotificationKind.RENDER_COMPLETED,
            title = "$count updates",
            body = "Tap to see them",
            groupKey = groupKey,
            createdAtMs = nowMs,
        )
}

/** In-app inbox item: every notification also lands here, permission or not. */
public data class InboxItem(
    public val id: String,
    public val kind: NotificationKind,
    public val title: String,
    public val body: String,
    public val targetRoute: String?,
    public val createdAtMs: EpochMs,
    public val read: Boolean = false,
    public val accountId: AccountId? = null,
)

public data class NotificationState(
    public val inbox: List<InboxItem> = emptyList(),
    public val permission: NotificationPermission = NotificationPermission.NOT_ASKED,
    public val preferences: NotificationPreferences = NotificationPreferences(),
    public val postedDedupKeys: Map<String, EpochMs> = emptyMap(),
    public val activeNotificationIds: Set<Int> = emptySet(),
) {
    public val unreadCount: Int get() = inbox.count { !it.read }
    public val unread: List<InboxItem> get() = inbox.filter { !it.read }

    public fun inboxForAccount(accountId: AccountId): List<InboxItem> = inbox.filter { it.accountId == null || it.accountId == accountId }
}

public sealed interface NotificationIntent {
    public data class Post(
        public val spec: NotificationSpec,
        public val minuteOfDay: Int,
        public val appInForeground: Boolean,
        public val nowMs: EpochMs,
        public val accountId: AccountId? = null,
    ) : NotificationIntent

    public data class MarkRead(
        public val itemId: String,
    ) : NotificationIntent

    public data object MarkAllRead : NotificationIntent

    public data class Dismiss(
        public val itemId: String,
    ) : NotificationIntent

    public data object ClearRead : NotificationIntent

    public data class PermissionChanged(
        public val permission: NotificationPermission,
    ) : NotificationIntent

    public data class PreferencesChanged(
        public val preferences: NotificationPreferences,
    ) : NotificationIntent

    public data class NotificationTapped(
        public val notificationId: Int,
    ) : NotificationIntent

    public data class NotificationDismissedByUser(
        public val notificationId: Int,
    ) : NotificationIntent
}

public sealed interface NotificationEffect {
    public data class PostToShade(
        public val spec: NotificationSpec,
        public val silent: Boolean,
    ) : NotificationEffect

    public data class CancelFromShade(
        public val notificationId: Int,
    ) : NotificationEffect

    public data class OpenRoute(
        public val route: String,
    ) : NotificationEffect

    public data class PersistInbox(
        public val state: NotificationState,
    ) : NotificationEffect
}

public object NotificationReducer :
    Reducer<NotificationState, NotificationIntent, NotificationEffect> {
    private const val INBOX_CAPACITY = 200

    override fun reduce(
        state: NotificationState,
        intent: NotificationIntent,
    ): Reduction<NotificationState, NotificationEffect> =
        when (intent) {
            is NotificationIntent.Post -> {
                val decision =
                    decideNotification(
                        spec = intent.spec,
                        permission = state.permission,
                        prefs = state.preferences,
                        minuteOfDay = intent.minuteOfDay,
                        appInForeground = intent.appInForeground,
                        recentlyPostedDedupKeys = state.postedDedupKeys,
                        nowMs = intent.nowMs,
                    )
                when (decision) {
                    is NotificationDecision.Suppressed -> Reduction(state)
                    else -> {
                        val item =
                            InboxItem(
                                id = "inbox-${intent.spec.id}-${intent.nowMs}",
                                kind = intent.spec.kind,
                                title = intent.spec.title,
                                body = intent.spec.body,
                                targetRoute = intent.spec.targetRoute,
                                createdAtMs = intent.nowMs,
                                accountId = intent.accountId,
                            )
                        // Progress notifications never enter the inbox.
                        val inbox =
                            if (intent.spec.isSilentProgress) {
                                state.inbox
                            } else {
                                (listOf(item) + state.inbox).take(INBOX_CAPACITY)
                            }
                        val dedup =
                            intent.spec.dedupKey?.let { key ->
                                state.postedDedupKeys + (key to intent.nowMs)
                            } ?: state.postedDedupKeys
                        val effects = ArrayList<NotificationEffect>()
                        var active = state.activeNotificationIds
                        when (decision) {
                            is NotificationDecision.Post -> {
                                effects += NotificationEffect.PostToShade(decision.spec, silent = false)
                                active = active + decision.spec.id
                            }
                            is NotificationDecision.PostSilently -> {
                                effects += NotificationEffect.PostToShade(decision.spec, silent = true)
                                active = active + decision.spec.id
                            }
                            else -> Unit
                        }
                        val next =
                            state.copy(
                                inbox = inbox,
                                postedDedupKeys = dedup,
                                activeNotificationIds = active,
                            )
                        effects += NotificationEffect.PersistInbox(next)
                        Reduction(next, effects)
                    }
                }
            }

            is NotificationIntent.MarkRead ->
                Reduction(
                    state.copy(
                        inbox =
                            state.inbox.map {
                                if (it.id == intent.itemId) it.copy(read = true) else it
                            },
                    ),
                )

            NotificationIntent.MarkAllRead ->
                Reduction(
                    state.copy(inbox = state.inbox.map { it.copy(read = true) }),
                )

            is NotificationIntent.Dismiss ->
                Reduction(
                    state.copy(inbox = state.inbox.filterNot { it.id == intent.itemId }),
                )

            NotificationIntent.ClearRead ->
                Reduction(
                    state.copy(inbox = state.inbox.filterNot { it.read }),
                )

            is NotificationIntent.PermissionChanged ->
                Reduction(
                    state.copy(permission = intent.permission),
                )

            is NotificationIntent.PreferencesChanged ->
                Reduction(
                    state.copy(preferences = intent.preferences),
                )

            is NotificationIntent.NotificationTapped -> {
                val item =
                    state.inbox.firstOrNull {
                        NotificationIds.forInboxItem(it.id) == intent.notificationId
                    }
                val next =
                    state.copy(
                        activeNotificationIds = state.activeNotificationIds - intent.notificationId,
                    )
                val route = item?.targetRoute
                Reduction(
                    next,
                    if (route != null) listOf(NotificationEffect.OpenRoute(route)) else emptyList(),
                )
            }

            is NotificationIntent.NotificationDismissedByUser ->
                Reduction(
                    state.copy(
                        activeNotificationIds = state.activeNotificationIds - intent.notificationId,
                    ),
                )
        }
}

/**
 * When to ask for the notification permission: after the first render is
 * queued (contextual), never on first launch, and stop after two denials.
 */
public data class PermissionPromptPolicy(
    public val timesAsked: Int = 0,
    public val lastAskedAtMs: EpochMs? = null,
    public val firstRenderQueued: Boolean = false,
) {
    public fun shouldAsk(
        permission: NotificationPermission,
        nowMs: EpochMs,
    ): Boolean {
        if (permission != NotificationPermission.NOT_ASKED &&
            permission != NotificationPermission.DENIED_CAN_ASK
        ) {
            return false
        }
        if (!firstRenderQueued) return false
        if (timesAsked >= 2) return false
        val last = lastAskedAtMs
        if (last != null && nowMs - last < 7L * 24 * 3600 * 1000) return false
        return true
    }

    public fun onAsked(nowMs: EpochMs): PermissionPromptPolicy = copy(timesAsked = timesAsked + 1, lastAskedAtMs = nowMs)
}
