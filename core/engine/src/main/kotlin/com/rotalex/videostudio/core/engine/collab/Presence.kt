package com.rotalex.videostudio.core.engine.collab

/**
 * Presence and activity: who is here, where their playhead/selection is, and
 * what happened recently. Heartbeats carry an explicit `now`; stale sessions
 * expire deterministically.
 */

enum class PresenceState {
    ONLINE,
    AWAY,
    BUSY,
    IN_REVIEW,
    EDITING,
    OFFLINE,
    ;

    val isVisible: Boolean get() = this != OFFLINE
    val isActive: Boolean get() = this == ONLINE || this == IN_REVIEW || this == EDITING
}

enum class DeviceKind { WEB, ANDROID, DESKTOP, CLI, MCP_AGENT }

data class CursorPosition(
    val frame: Long,
    val trackId: String? = null,
    val xPermille: Int? = null,
    val yPermille: Int? = null,
) {
    init {
        require(frame >= 0) { "cursor frame must not be negative" }
        require(xPermille == null || xPermille in 0..1000) { "xPermille outside 0..1000" }
        require(yPermille == null || yPermille in 0..1000) { "yPermille outside 0..1000" }
    }
}

data class Selection(
    val range: FrameRange? = null,
    val elementIds: Set<String> = emptySet(),
    val trackIds: Set<String> = emptySet(),
) {
    val isEmpty: Boolean get() = range == null && elementIds.isEmpty() && trackIds.isEmpty()

    fun overlaps(other: Selection): Boolean {
        if (elementIds.intersect(other.elementIds).isNotEmpty()) return true
        if (trackIds.intersect(other.trackIds).isNotEmpty()) return true
        val a = range
        val b = other.range
        return a != null && b != null && a.overlaps(b)
    }

    fun sharedElements(other: Selection): Set<String> = elementIds.intersect(other.elementIds)
}

data class PresenceSession(
    val id: SessionId,
    val userId: UserId,
    val videoId: VideoId,
    val state: PresenceState = PresenceState.ONLINE,
    val joinedAtMicros: Long,
    val lastHeartbeatMicros: Long,
    val cursor: CursorPosition? = null,
    val selection: Selection = Selection(),
    val device: DeviceKind = DeviceKind.WEB,
    val followingUserId: UserId? = null,
) {
    fun idleMicros(nowMicros: Long): Long = (nowMicros - lastHeartbeatMicros).coerceAtLeast(0)

    fun isStaleAt(
        nowMicros: Long,
        ttlMicros: Long,
    ): Boolean = idleMicros(nowMicros) > ttlMicros

    /** Effective state: long-idle active sessions read as AWAY. */
    fun effectiveState(
        nowMicros: Long,
        awayAfterMicros: Long,
    ): PresenceState = if (state.isActive && idleMicros(nowMicros) > awayAfterMicros) PresenceState.AWAY else state
}

/** Deterministic avatar colours: same user, same colour, every client. */
object PresenceColors {
    val palette: List<String> =
        listOf(
            "#FFC300",
            "#4CC9F0",
            "#F72585",
            "#7209B7",
            "#3A0CA3",
            "#4361EE",
            "#06D6A0",
            "#EF476F",
            "#FFD166",
            "#118AB2",
            "#073B4C",
            "#9B5DE5",
        )

    fun colorFor(userId: UserId): String = palette[StableHash.bucket(userId.value, palette.size)]

    fun initials(displayName: String): String {
        val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "?"
        return if (parts.size == 1) {
            parts[0].take(2).uppercase()
        } else {
            (parts.first().take(1) + parts.last().take(1)).uppercase()
        }
    }
}

/**
 * In-memory presence registry. One user may hold several sessions (web +
 * phone); presence queries collapse them per user, freshest wins.
 */
class PresenceRegistry(
    private val ttlMicros: Long = TimeUnits.minutes(2),
    private val awayAfterMicros: Long = TimeUnits.minutes(5),
) {
    private val sessions = LinkedHashMap<SessionId, PresenceSession>()

    fun join(session: PresenceSession): Outcome<PresenceSession> {
        if (sessions.containsKey(session.id)) {
            return err(CollabError.Duplicate("session", session.id.value))
        }
        sessions[session.id] = session
        return ok(session)
    }

    fun heartbeat(
        sessionId: SessionId,
        nowMicros: Long,
        cursor: CursorPosition? = null,
        selection: Selection? = null,
        state: PresenceState? = null,
    ): Outcome<PresenceSession> {
        val existing =
            sessions[sessionId]
                ?: return err(CollabError.NotFound("session", sessionId.value))
        if (nowMicros < existing.lastHeartbeatMicros) {
            return err(CollabError.Validation("now", "heartbeat from the past"))
        }
        val updated =
            existing.copy(
                lastHeartbeatMicros = nowMicros,
                cursor = cursor ?: existing.cursor,
                selection = selection ?: existing.selection,
                state = state ?: existing.state,
            )
        sessions[sessionId] = updated
        return ok(updated)
    }

    fun leave(sessionId: SessionId): Boolean = sessions.remove(sessionId) != null

    fun leaveAll(
        userId: UserId,
        videoId: VideoId,
    ): Int {
        val keys = sessions.values.filter { it.userId == userId && it.videoId == videoId }.map { it.id }
        keys.forEach { sessions.remove(it) }
        return keys.size
    }

    /** Removes stale sessions; returns the expired ones for notifications. */
    fun expireStale(nowMicros: Long): List<PresenceSession> {
        val stale = sessions.values.filter { it.isStaleAt(nowMicros, ttlMicros) }
        stale.forEach { sessions.remove(it.id) }
        return stale.sortedBy { it.id.value }
    }

    fun sessionsFor(
        videoId: VideoId,
        nowMicros: Long,
    ): List<PresenceSession> =
        sessions.values
            .filter { it.videoId == videoId && !it.isStaleAt(nowMicros, ttlMicros) }
            .sortedWith(compareBy({ it.userId.value }, { it.id.value }))

    /** One entry per user: their freshest session. */
    fun presentUsers(
        videoId: VideoId,
        nowMicros: Long,
    ): List<PresenceSession> =
        sessionsFor(videoId, nowMicros)
            .groupBy { it.userId }
            .map { (_, userSessions) -> userSessions.maxBy { it.lastHeartbeatMicros } }
            .filter { it.effectiveState(nowMicros, awayAfterMicros).isVisible }
            .sortedBy { it.userId.value }

    fun isPresent(
        userId: UserId,
        videoId: VideoId,
        nowMicros: Long,
    ): Boolean = presentUsers(videoId, nowMicros).any { it.userId == userId }

    /** Users whose playhead is within [windowFrames] of [frame]. */
    fun viewersNear(
        videoId: VideoId,
        frame: Long,
        windowFrames: Long,
        nowMicros: Long,
    ): List<PresenceSession> =
        presentUsers(videoId, nowMicros).filter { session ->
            val cursor = session.cursor ?: return@filter false
            kotlin.math.abs(cursor.frame - frame) <= windowFrames
        }

    /** Pairs of users with overlapping selections: soft-collision warning. */
    fun selectionCollisions(
        videoId: VideoId,
        nowMicros: Long,
    ): List<Pair<UserId, UserId>> {
        val present = presentUsers(videoId, nowMicros).filter { !it.selection.isEmpty }
        val pairs = mutableListOf<Pair<UserId, UserId>>()
        for (i in present.indices) {
            for (j in i + 1 until present.size) {
                if (present[i].selection.overlaps(present[j].selection)) {
                    pairs.add(present[i].userId to present[j].userId)
                }
            }
        }
        return pairs
    }

    fun followersOf(
        userId: UserId,
        videoId: VideoId,
        nowMicros: Long,
    ): List<UserId> = presentUsers(videoId, nowMicros).filter { it.followingUserId == userId }.map { it.userId }

    fun count(): Int = sessions.size

    fun clear() = sessions.clear()
}

enum class ActivityKind {
    JOINED,
    LEFT,
    COMMENTED,
    REPLIED,
    RESOLVED,
    REOPENED,
    APPROVED,
    REQUESTED_CHANGES,
    ROUND_OPENED,
    ROUND_CLOSED,
    EDITED_TIMELINE,
    ASSIGNED,
    MENTIONED,
    GATE_PASSED,
    GATE_BLOCKED,
    CONFLICT_DETECTED,
}

data class ActivityEvent(
    val id: String,
    val videoId: VideoId,
    val actorId: UserId,
    val kind: ActivityKind,
    val atMicros: Long,
    val targetId: String? = null,
    val summary: String = "",
) {
    init {
        require(id.isNotBlank()) { "activity id must not be blank" }
    }
}

/** Bounded activity feed with coalescing of rapid same-actor bursts. */
class ActivityFeed(
    private val capacity: Int = 500,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val events = ArrayDeque<ActivityEvent>()

    fun record(event: ActivityEvent) {
        events.addLast(event)
        while (events.size > capacity) events.removeFirst()
    }

    fun latest(
        videoId: VideoId,
        limit: Int = 50,
    ): List<ActivityEvent> = events.filter { it.videoId == videoId }.takeLast(limit).reversed()

    fun since(
        videoId: VideoId,
        sinceMicros: Long,
    ): List<ActivityEvent> = events.filter { it.videoId == videoId && it.atMicros > sinceMicros }

    fun byActor(
        actorId: UserId,
        limit: Int = 50,
    ): List<ActivityEvent> = events.filter { it.actorId == actorId }.takeLast(limit).reversed()

    fun countsByKind(videoId: VideoId): Map<ActivityKind, Int> = events.filter { it.videoId == videoId }.groupingBy { it.kind }.eachCount()

    /**
     * Collapses consecutive events by the same actor+kind within
     * [windowMicros] into one entry with a count, for feed display.
     */
    data class Coalesced(
        val event: ActivityEvent,
        val count: Int,
    )

    fun coalesced(
        videoId: VideoId,
        windowMicros: Long,
        limit: Int = 50,
    ): List<Coalesced> {
        val ordered = events.filter { it.videoId == videoId }
        val result = mutableListOf<Coalesced>()
        for (event in ordered) {
            val last = result.lastOrNull()
            if (last != null &&
                last.event.actorId == event.actorId &&
                last.event.kind == event.kind &&
                event.atMicros - last.event.atMicros <= windowMicros
            ) {
                result[result.lastIndex] = Coalesced(event, last.count + 1)
            } else {
                result.add(Coalesced(event, 1))
            }
        }
        return result.takeLast(limit).reversed()
    }

    fun size(): Int = events.size
}
