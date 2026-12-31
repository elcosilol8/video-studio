package com.rotalex.videostudio.core.engine.collab

/**
 * Storage and transport ports plus in-memory implementations.
 *
 * Library note (see docs/numero-105.md): no Kotlin/KMP library provides
 * timeline-anchored review semantics. Realtime CRDT libraries (Automerge,
 * Yjs) are JS/Rust-first with no maintained KMP binding; Liveblocks is a
 * hosted JS service. So the core is from scratch behind these ports, and a
 * host may adapt Ktor WebSockets / kotlinx.serialization behind them without
 * touching domain logic.
 */

interface CollabStore {
    fun putThread(thread: CommentThread)

    fun thread(id: ThreadId): CommentThread?

    fun threadsForVideo(videoId: VideoId): List<CommentThread>

    fun allThreads(): List<CommentThread>

    fun removeThread(id: ThreadId): Boolean

    fun putRound(round: ReviewRound)

    fun round(id: RoundId): ReviewRound?

    fun roundsForVideo(videoId: VideoId): List<ReviewRound>

    fun putGate(gate: ApprovalGate)

    fun gate(id: GateId): ApprovalGate?

    fun allGates(): List<ApprovalGate>

    fun putChangeRequest(cr: ChangeRequest)

    fun changeRequest(id: ChangeRequestId): ChangeRequest?

    fun changeRequestsForVideo(videoId: VideoId): List<ChangeRequest>

    fun allChangeRequests(): List<ChangeRequest>

    fun putParticipant(
        videoId: VideoId,
        participant: Participant,
    )

    fun participants(videoId: VideoId): List<Participant>

    fun participant(
        videoId: VideoId,
        userId: UserId,
    ): Participant?

    fun putDigestRule(rule: DigestRule)

    fun digestRule(userId: UserId): DigestRule?
}

/** Reference in-memory store with secondary indexes kept consistent on put. */
class InMemoryCollabStore : CollabStore {
    private val threads = LinkedHashMap<ThreadId, CommentThread>()
    private val rounds = LinkedHashMap<RoundId, ReviewRound>()
    private val gates = LinkedHashMap<GateId, ApprovalGate>()
    private val changeRequests = LinkedHashMap<ChangeRequestId, ChangeRequest>()
    private val participantsByVideo = mutableMapOf<VideoId, LinkedHashMap<UserId, Participant>>()
    private val digestRules = mutableMapOf<UserId, DigestRule>()

    // Indexes: value -> thread ids. Rebuilt per-thread on every put/remove.
    private val byAssignee = mutableMapOf<UserId, MutableSet<ThreadId>>()
    private val byTag = mutableMapOf<String, MutableSet<ThreadId>>()
    private val byStatus = mutableMapOf<ThreadStatus, MutableSet<ThreadId>>()

    override fun putThread(thread: CommentThread) {
        threads[thread.id]?.let { deindex(it) }
        threads[thread.id] = thread
        index(thread)
    }

    private fun index(thread: CommentThread) {
        thread.assigneeId?.let { byAssignee.getOrPut(it) { mutableSetOf() }.add(thread.id) }
        thread.tags.forEach { byTag.getOrPut(it) { mutableSetOf() }.add(thread.id) }
        byStatus.getOrPut(thread.status) { mutableSetOf() }.add(thread.id)
    }

    private fun deindex(thread: CommentThread) {
        thread.assigneeId?.let { byAssignee[it]?.remove(thread.id) }
        thread.tags.forEach { byTag[it]?.remove(thread.id) }
        byStatus[thread.status]?.remove(thread.id)
    }

    override fun thread(id: ThreadId): CommentThread? = threads[id]

    override fun threadsForVideo(videoId: VideoId): List<CommentThread> =
        threads.values
            .filter { it.videoId == videoId }
            .sortedWith(compareBy({ it.anchor.range?.start ?: Long.MAX_VALUE }, { it.id.value }))

    override fun allThreads(): List<CommentThread> = threads.values.toList()

    override fun removeThread(id: ThreadId): Boolean {
        val existing = threads.remove(id) ?: return false
        deindex(existing)
        return true
    }

    fun threadsAssignedTo(userId: UserId): List<CommentThread> =
        (byAssignee[userId] ?: emptySet())
            .mapNotNull { threads[it] }
            .sortedBy { it.createdAtMicros }

    fun threadsWithTag(tag: String): List<CommentThread> =
        (byTag[tag.lowercase()] ?: emptySet())
            .mapNotNull { threads[it] }
            .sortedBy { it.createdAtMicros }

    fun threadsWithStatus(status: ThreadStatus): List<CommentThread> =
        (byStatus[status] ?: emptySet())
            .mapNotNull { threads[it] }
            .sortedBy { it.createdAtMicros }

    override fun putRound(round: ReviewRound) {
        rounds[round.id] = round
    }

    override fun round(id: RoundId): ReviewRound? = rounds[id]

    override fun roundsForVideo(videoId: VideoId): List<ReviewRound> =
        rounds.values.filter { it.videoId == videoId }.sortedBy { it.roundNumber }

    override fun putGate(gate: ApprovalGate) {
        gates[gate.id] = gate
    }

    override fun gate(id: GateId): ApprovalGate? = gates[id]

    override fun allGates(): List<ApprovalGate> = gates.values.toList()

    override fun putChangeRequest(cr: ChangeRequest) {
        changeRequests[cr.id] = cr
    }

    override fun changeRequest(id: ChangeRequestId): ChangeRequest? = changeRequests[id]

    override fun changeRequestsForVideo(videoId: VideoId): List<ChangeRequest> =
        changeRequests.values.filter { it.videoId == videoId }.sortedBy { it.createdAtMicros }

    override fun allChangeRequests(): List<ChangeRequest> = changeRequests.values.toList()

    override fun putParticipant(
        videoId: VideoId,
        participant: Participant,
    ) {
        participantsByVideo.getOrPut(videoId) { LinkedHashMap() }[participant.userId] = participant
    }

    override fun participants(videoId: VideoId): List<Participant> = participantsByVideo[videoId]?.values?.toList() ?: emptyList()

    override fun participant(
        videoId: VideoId,
        userId: UserId,
    ): Participant? = participantsByVideo[videoId]?.get(userId)

    override fun putDigestRule(rule: DigestRule) {
        digestRules[rule.userId] = rule
    }

    override fun digestRule(userId: UserId): DigestRule? = digestRules[userId]

    data class Counts(
        val threads: Int,
        val rounds: Int,
        val gates: Int,
        val changeRequests: Int,
    )

    fun counts(): Counts = Counts(threads.size, rounds.size, gates.size, changeRequests.size)

    fun clear() {
        threads.clear()
        rounds.clear()
        gates.clear()
        changeRequests.clear()
        participantsByVideo.clear()
        digestRules.clear()
        byAssignee.clear()
        byTag.clear()
        byStatus.clear()
    }
}

/** Outbound realtime port. A host adapts WebSockets/SSE behind this. */
interface RealtimeTransport {
    fun broadcast(
        videoId: VideoId,
        event: CollabEvent,
    )

    fun sendTo(
        userId: UserId,
        event: CollabEvent,
    )
}

sealed interface CollabEvent {
    val videoId: VideoId

    data class ThreadChanged(
        override val videoId: VideoId,
        val threadId: ThreadId,
        val status: ThreadStatus,
    ) : CollabEvent

    data class CommentPosted(
        override val videoId: VideoId,
        val threadId: ThreadId,
        val commentId: CommentId,
        val authorId: UserId,
    ) : CollabEvent

    data class RoundChanged(
        override val videoId: VideoId,
        val roundId: RoundId,
        val status: RoundStatus,
    ) : CollabEvent

    data class GateEvaluated(
        override val videoId: VideoId,
        val gateId: GateId,
        val status: GateStatus,
    ) : CollabEvent

    data class PresenceChanged(
        override val videoId: VideoId,
        val userId: UserId,
        val state: PresenceState,
    ) : CollabEvent

    data class ConflictRaised(
        override val videoId: VideoId,
        val conflictId: String,
        val entityId: String,
    ) : CollabEvent
}

/** Recording fake transport for tests and offline hosts. */
class FakeTransport : RealtimeTransport {
    val broadcasts = mutableListOf<CollabEvent>()
    val direct = mutableListOf<Pair<UserId, CollabEvent>>()

    override fun broadcast(
        videoId: VideoId,
        event: CollabEvent,
    ) {
        broadcasts.add(event)
    }

    override fun sendTo(
        userId: UserId,
        event: CollabEvent,
    ) {
        direct.add(userId to event)
    }

    fun clear() {
        broadcasts.clear()
        direct.clear()
    }
}

/** Text codec port; host may back it with kotlinx.serialization. */
interface TextCodec {
    fun encode(fields: Map<String, String>): String

    fun decode(text: String): Map<String, String>?
}

/**
 * Deterministic `key=value;key=value` codec with escaping, sorted keys.
 * Used for persistence/export where byte-stability matters (hashing, diffs).
 */
object CanonicalCodec : TextCodec {
    override fun encode(fields: Map<String, String>): String =
        fields.entries
            .sortedBy { it.key }
            .joinToString(";") { "${escape(it.key)}=${escape(it.value)}" }

    override fun decode(text: String): Map<String, String>? {
        if (text.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (part in splitUnescaped(text, ';')) {
            val eq = indexOfUnescaped(part, '=')
            if (eq <= 0) return null
            val key = unescape(part.substring(0, eq)) ?: return null
            val value = unescape(part.substring(eq + 1)) ?: return null
            if (result.put(key, value) != null) return null // duplicate key
        }
        return result
    }

    fun escape(raw: String): String =
        buildString {
            for (c in raw) {
                when (c) {
                    '\\' -> append("\\\\")
                    ';' -> append("\\;")
                    '=' -> append("\\=")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(c)
                }
            }
        }

    fun unescape(raw: String): String? =
        buildString {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c != '\\') {
                    append(c)
                    i++
                    continue
                }
                if (i + 1 >= raw.length) return null
                when (raw[i + 1]) {
                    '\\' -> append('\\')
                    ';' -> append(';')
                    '=' -> append('=')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    else -> return null
                }
                i += 2
            }
        }

    private fun splitUnescaped(
        text: String,
        delimiter: Char,
    ): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                current.append(c)
                current.append(text[i + 1])
                i += 2
            } else if (c == delimiter) {
                parts.add(current.toString())
                current.clear()
                i++
            } else {
                current.append(c)
                i++
            }
        }
        parts.add(current.toString())
        return parts
    }

    private fun indexOfUnescaped(
        text: String,
        target: Char,
    ): Int {
        var i = 0
        while (i < text.length) {
            if (text[i] == '\\') {
                i += 2
                continue
            }
            if (text[i] == target) return i
            i++
        }
        return -1
    }
}
