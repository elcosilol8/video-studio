package com.rotalex.videostudio.core.engine.androidapp

/**
 * Offline-first sync: an outbox of mutations made locally, pushed in order
 * when connectivity allows, with idempotency keys, coalescing of superseded
 * edits, dependency ordering and deterministic retry scheduling.
 *
 * The outbox is persisted by the shell (Room/SQLDelight behind
 * [OutboxRepository]); this file is the pure policy: what to send next,
 * what may be merged, what happens on each server verdict.
 */
public enum class MutationKind {
    CREATE_PROJECT,
    UPDATE_PROJECT,
    DELETE_PROJECT,
    CREATE_VIDEO,
    UPDATE_VIDEO,
    DELETE_VIDEO,
    UPLOAD_ASSET,
    DELETE_ASSET,
    UPDATE_SETTINGS,
    UPDATE_PROFILE,
    PUBLISH_REQUEST,
    RENDER_REQUEST,
}

public enum class MutationState {
    PENDING,
    IN_FLIGHT,
    ACKED,
    FAILED_PERMANENT,
    CONFLICTED,
    SUPERSEDED,
}

public data class Mutation(
    public val id: OperationId,
    public val accountId: AccountId,
    public val kind: MutationKind,
    /** Entity the mutation touches, e.g. project id. Coalescing key part. */
    public val entityId: String,
    /** Serialised payload (JSON produced by the shell's serializer). */
    public val payload: String,
    public val createdAtMs: EpochMs,
    public val state: MutationState = MutationState.PENDING,
    public val attempts: Int = 0,
    public val nextAttemptAtMs: EpochMs = 0,
    /** Mutations that must be acked before this one may be sent. */
    public val dependsOn: Set<OperationId> = emptySet(),
    /** Client-generated idempotency key; stable across retries. */
    public val idempotencyKey: String = id.value,
    public val baseVersion: Long = 0,
    public val lastError: String? = null,
) {
    init {
        require(entityId.isNotBlank()) { "entity id required" }
        require(attempts >= 0) { "negative attempts" }
    }

    public val isTerminal: Boolean
        get() =
            state == MutationState.ACKED ||
                state == MutationState.FAILED_PERMANENT ||
                state == MutationState.SUPERSEDED

    public val payloadBytes: Int get() = payload.encodeToByteArray().size

    /** Whether a newer mutation of [otherKind] on the same entity replaces this. */
    public fun isSupersededBy(otherKind: MutationKind): Boolean =
        when (kind) {
            MutationKind.UPDATE_PROJECT ->
                otherKind == MutationKind.UPDATE_PROJECT || otherKind == MutationKind.DELETE_PROJECT
            MutationKind.UPDATE_VIDEO ->
                otherKind == MutationKind.UPDATE_VIDEO || otherKind == MutationKind.DELETE_VIDEO
            MutationKind.UPDATE_SETTINGS -> otherKind == MutationKind.UPDATE_SETTINGS
            MutationKind.UPDATE_PROFILE -> otherKind == MutationKind.UPDATE_PROFILE
            else -> false
        }
}

public data class Outbox(
    public val mutations: List<Mutation> = emptyList(),
    public val capacity: Int = DEFAULT_CAPACITY,
) {
    public val pendingCount: Int
        get() = mutations.count { it.state == MutationState.PENDING }
    public val inFlightCount: Int
        get() = mutations.count { it.state == MutationState.IN_FLIGHT }
    public val conflictedCount: Int
        get() = mutations.count { it.state == MutationState.CONFLICTED }
    public val isEmpty: Boolean get() = mutations.none { !it.isTerminal }
    public val totalPayloadBytes: Long
        get() = mutations.filter { !it.isTerminal }.sumOf { it.payloadBytes.toLong() }

    public fun byId(id: OperationId): Mutation? = mutations.firstOrNull { it.id == id }

    /**
     * Enqueues a mutation, coalescing superseded pending edits on the same
     * entity. In-flight mutations are never coalesced (already on the wire).
     */
    public fun enqueue(mutation: Mutation): AppResult<Outbox> {
        if (mutations.any { it.id == mutation.id && !it.isTerminal }) {
            return err(AppError.Conflict("duplicate operation id"))
        }
        val active = mutations.count { !it.isTerminal }
        if (active >= capacity) {
            return err(AppError.QuotaExceeded("outbox", capacity.toLong()))
        }
        val coalesced =
            mutations.map { existing ->
                if (existing.state == MutationState.PENDING &&
                    existing.entityId == mutation.entityId &&
                    existing.accountId == mutation.accountId &&
                    existing.isSupersededBy(mutation.kind)
                ) {
                    existing.copy(state = MutationState.SUPERSEDED)
                } else {
                    existing
                }
            }
        // Dependencies on superseded mutations are satisfied by the new one.
        val supersededIds =
            coalesced
                .filter { it.state == MutationState.SUPERSEDED }
                .map { it.id }
                .toSet()
        val adjusted =
            if (mutation.dependsOn.any { it in supersededIds }) {
                mutation.copy(dependsOn = mutation.dependsOn - supersededIds)
            } else {
                mutation
            }
        return ok(copy(mutations = coalesced + adjusted))
    }

    /**
     * Next batch to push: pending, due, dependencies acked (or superseded),
     * oldest first, bounded by count and total payload bytes.
     */
    public fun nextBatch(
        nowMs: EpochMs,
        maxCount: Int = 20,
        maxBytes: Long = 512 * Bytes.KB,
        accountId: AccountId? = null,
    ): List<Mutation> {
        val ackedIds =
            mutations
                .filter { it.state == MutationState.ACKED || it.state == MutationState.SUPERSEDED }
                .map { it.id }
                .toSet()
        val eligible =
            mutations
                .filter { it.state == MutationState.PENDING }
                .filter { accountId == null || it.accountId == accountId }
                .filter { it.nextAttemptAtMs <= nowMs }
                .filter { mutation -> mutation.dependsOn.all { it in ackedIds } }
                .sortedWith(compareBy({ it.createdAtMs }, { it.id.value }))
        val batch = ArrayList<Mutation>()
        var bytes = 0L
        for (mutation in eligible) {
            if (batch.size >= maxCount) break
            val size = mutation.payloadBytes.toLong()
            if (batch.isNotEmpty() && bytes + size > maxBytes) break
            batch += mutation
            bytes += size
        }
        return batch
    }

    public fun markInFlight(ids: Set<OperationId>): Outbox =
        mapMutations { mutation ->
            if (mutation.id in ids && mutation.state == MutationState.PENDING) {
                mutation.copy(state = MutationState.IN_FLIGHT, attempts = mutation.attempts + 1)
            } else {
                mutation
            }
        }

    public fun markAcked(ids: Set<OperationId>): Outbox =
        mapMutations { mutation ->
            if (mutation.id in ids) {
                mutation.copy(state = MutationState.ACKED, lastError = null)
            } else {
                mutation
            }
        }

    /**
     * A push attempt failed. Retryable errors reschedule with backoff;
     * permanent errors park the mutation and cascade-fail its dependents
     * (they can never succeed if their prerequisite was rejected).
     */
    public fun markFailed(
        id: OperationId,
        error: AppError,
        nowMs: EpochMs,
        policy: BackoffPolicy,
        rng: SeededRng,
    ): Outbox {
        val target = byId(id) ?: return this
        val retryable = policy.shouldRetry(target.attempts, error)
        var result =
            mapMutations { mutation ->
                if (mutation.id != id) {
                    mutation
                } else if (retryable) {
                    mutation.copy(
                        state = MutationState.PENDING,
                        nextAttemptAtMs = nowMs + policy.delayMs(target.attempts.coerceAtLeast(1), rng),
                        lastError = error.code,
                    )
                } else {
                    mutation.copy(
                        state = MutationState.FAILED_PERMANENT,
                        lastError = error.code,
                    )
                }
            }
        if (!retryable) {
            result = result.cascadeFailDependents(id)
        }
        return result
    }

    public fun markConflicted(
        id: OperationId,
        detail: String,
    ): Outbox =
        mapMutations { mutation ->
            if (mutation.id == id) {
                mutation.copy(state = MutationState.CONFLICTED, lastError = detail)
            } else {
                mutation
            }
        }

    /** User resolved a conflict by rebasing onto the server version. */
    public fun rebaseConflicted(
        id: OperationId,
        newPayload: String,
        newBaseVersion: Long,
        nowMs: EpochMs,
    ): Outbox =
        mapMutations { mutation ->
            if (mutation.id == id && mutation.state == MutationState.CONFLICTED) {
                mutation.copy(
                    state = MutationState.PENDING,
                    payload = newPayload,
                    baseVersion = newBaseVersion,
                    attempts = 0,
                    nextAttemptAtMs = nowMs,
                    lastError = null,
                )
            } else {
                mutation
            }
        }

    /** User discarded a conflicted/failed mutation; dependents cascade-fail. */
    public fun discard(id: OperationId): Outbox {
        val dropped =
            mapMutations { mutation ->
                if (mutation.id == id && !mutation.isTerminal) {
                    mutation.copy(state = MutationState.SUPERSEDED)
                } else {
                    mutation
                }
            }
        return dropped
    }

    private fun cascadeFailDependents(failedId: OperationId): Outbox {
        var current = this
        var frontier = setOf(failedId)
        while (frontier.isNotEmpty()) {
            val next = HashSet<OperationId>()
            current =
                current.mapMutations { mutation ->
                    if (!mutation.isTerminal && mutation.dependsOn.any { it in frontier }) {
                        next += mutation.id
                        mutation.copy(
                            state = MutationState.FAILED_PERMANENT,
                            lastError = "dependency_failed",
                        )
                    } else {
                        mutation
                    }
                }
            frontier = next
        }
        return current
    }

    /** Drops terminal mutations older than the retention window. */
    public fun prune(
        nowMs: EpochMs,
        retentionMs: Long = 7L * 24 * 3600 * 1000,
    ): Outbox =
        copy(
            mutations =
                mutations.filterNot {
                    it.isTerminal && nowMs - it.createdAtMs > retentionMs
                },
        )

    /** Crash recovery: anything in flight when the process died is retried. */
    public fun recoverInFlight(nowMs: EpochMs): Outbox =
        mapMutations { mutation ->
            if (mutation.state == MutationState.IN_FLIGHT) {
                mutation.copy(state = MutationState.PENDING, nextAttemptAtMs = nowMs)
            } else {
                mutation
            }
        }

    public fun forAccount(accountId: AccountId): Outbox = copy(mutations = mutations.filter { it.accountId == accountId })

    public fun withoutAccount(accountId: AccountId): Outbox = copy(mutations = mutations.filterNot { it.accountId == accountId })

    /** Earliest time a pending mutation becomes due; null when none pending. */
    public fun nextDueAtMs(): EpochMs? =
        mutations
            .filter { it.state == MutationState.PENDING }
            .minOfOrNull { it.nextAttemptAtMs }

    private fun mapMutations(transform: (Mutation) -> Mutation): Outbox = copy(mutations = mutations.map(transform))

    public companion object {
        public const val DEFAULT_CAPACITY: Int = 1_000
    }
}

/** Server verdict for one pushed mutation. */
public sealed interface PushVerdict {
    public data class Acked(
        public val id: OperationId,
        public val serverVersion: Long,
    ) : PushVerdict

    public data class Rejected(
        public val id: OperationId,
        public val error: AppError,
    ) : PushVerdict

    public data class Conflict(
        public val id: OperationId,
        public val serverVersion: Long,
        public val serverPayload: String,
    ) : PushVerdict
}

public data class SyncState(
    public val outbox: Outbox = Outbox(),
    public val phase: SyncPhase = SyncPhase.IDLE,
    public val lastSyncAtMs: EpochMs? = null,
    public val lastPullCursor: String? = null,
    public val consecutiveFailures: Int = 0,
    public val pullInFlight: Boolean = false,
) {
    public val isSyncing: Boolean
        get() = phase == SyncPhase.PUSHING || phase == SyncPhase.PULLING
}

public enum class SyncPhase { IDLE, PUSHING, PULLING, WAITING_RETRY, BLOCKED_CONFLICT }

public sealed interface SyncIntent {
    public data class Enqueue(
        public val mutation: Mutation,
    ) : SyncIntent

    public data class ConnectivityRestored(
        public val atMs: EpochMs,
    ) : SyncIntent

    public data class PushRequested(
        public val atMs: EpochMs,
        public val manual: Boolean = false,
    ) : SyncIntent

    public data class PushVerdicts(
        public val verdicts: List<PushVerdict>,
        public val atMs: EpochMs,
    ) : SyncIntent

    public data class PushTransportFailed(
        public val error: AppError,
        public val atMs: EpochMs,
    ) : SyncIntent

    public data class PullStarted(
        public val atMs: EpochMs,
    ) : SyncIntent

    public data class PullCompleted(
        public val cursor: String,
        public val atMs: EpochMs,
    ) : SyncIntent

    public data class PullFailed(
        public val error: AppError,
        public val atMs: EpochMs,
    ) : SyncIntent

    public data class ConflictResolved(
        public val id: OperationId,
        public val payload: String,
        public val baseVersion: Long,
        public val atMs: EpochMs,
    ) : SyncIntent

    public data class DiscardMutation(
        public val id: OperationId,
    ) : SyncIntent

    public data class ProcessRecovered(
        public val atMs: EpochMs,
    ) : SyncIntent

    public data class AccountDataCleared(
        public val accountId: AccountId,
    ) : SyncIntent
}

public sealed interface SyncEffect {
    public data class PushBatch(
        public val mutations: List<Mutation>,
    ) : SyncEffect

    public data class PullChanges(
        public val cursor: String?,
    ) : SyncEffect

    public data class ScheduleRetryAt(
        public val atMs: EpochMs,
    ) : SyncEffect

    public data class PersistOutbox(
        public val outbox: Outbox,
    ) : SyncEffect

    public data class NotifyConflict(
        public val count: Int,
    ) : SyncEffect

    public data class ShowError(
        public val error: AppError,
    ) : SyncEffect
}

/**
 * Sync reducer. Push and pull never run concurrently (pull after push so
 * the server echoes our own writes with their final versions).
 */
public object SyncReducer : Reducer<SyncState, SyncIntent, SyncEffect> {
    override fun reduce(
        state: SyncState,
        intent: SyncIntent,
    ): Reduction<SyncState, SyncEffect> =
        when (intent) {
            is SyncIntent.Enqueue ->
                when (val result = state.outbox.enqueue(intent.mutation)) {
                    is AppResult.Ok ->
                        Reduction(
                            state.copy(outbox = result.value),
                            listOf(SyncEffect.PersistOutbox(result.value)),
                        )
                    is AppResult.Err -> Reduction(state, listOf(SyncEffect.ShowError(result.error)))
                }

            is SyncIntent.ConnectivityRestored, is SyncIntent.PushRequested -> {
                val atMs =
                    when (intent) {
                        is SyncIntent.ConnectivityRestored -> intent.atMs
                        is SyncIntent.PushRequested -> intent.atMs
                        else -> 0
                    }
                startPush(state, atMs)
            }

            is SyncIntent.PushVerdicts -> {
                var outbox = state.outbox
                var conflicts = 0
                for (verdict in intent.verdicts) {
                    outbox =
                        when (verdict) {
                            is PushVerdict.Acked -> outbox.markAcked(setOf(verdict.id))
                            is PushVerdict.Rejected ->
                                outbox.markFailed(
                                    verdict.id,
                                    verdict.error,
                                    intent.atMs,
                                    BackoffPolicy.SYNC,
                                    SeededRng(
                                        verdict.id.value
                                            .hashCode()
                                            .toLong(),
                                    ),
                                )
                            is PushVerdict.Conflict -> {
                                conflicts++
                                outbox.markConflicted(
                                    verdict.id,
                                    "server version ${verdict.serverVersion}",
                                )
                            }
                        }
                }
                val effects = ArrayList<SyncEffect>()
                effects += SyncEffect.PersistOutbox(outbox)
                if (conflicts > 0) effects += SyncEffect.NotifyConflict(outbox.conflictedCount)
                val moreDue = outbox.nextBatch(intent.atMs).isNotEmpty()
                val nextState =
                    state.copy(
                        outbox = outbox,
                        phase =
                            when {
                                outbox.conflictedCount > 0 && !moreDue -> SyncPhase.BLOCKED_CONFLICT
                                moreDue -> SyncPhase.PUSHING
                                else -> SyncPhase.PULLING
                            },
                        lastSyncAtMs = intent.atMs,
                        consecutiveFailures = 0,
                    )
                if (moreDue) {
                    val batch = outbox.nextBatch(intent.atMs)
                    val marked = outbox.markInFlight(batch.map { it.id }.toSet())
                    effects += SyncEffect.PushBatch(batch)
                    Reduction(nextState.copy(outbox = marked), effects)
                } else {
                    effects += SyncEffect.PullChanges(state.lastPullCursor)
                    Reduction(nextState.copy(pullInFlight = true), effects)
                }
            }

            is SyncIntent.PushTransportFailed -> {
                // Whole batch failed: everything in flight goes back to pending.
                val inFlight =
                    state.outbox.mutations
                        .filter { it.state == MutationState.IN_FLIGHT }
                var outbox = state.outbox
                for (mutation in inFlight) {
                    outbox =
                        outbox.markFailed(
                            mutation.id,
                            intent.error,
                            intent.atMs,
                            BackoffPolicy.SYNC,
                            SeededRng(
                                mutation.id.value
                                    .hashCode()
                                    .toLong() + mutation.attempts,
                            ),
                        )
                }
                val failures = state.consecutiveFailures + 1
                val retryAt = outbox.nextDueAtMs()
                val effects = ArrayList<SyncEffect>()
                effects += SyncEffect.PersistOutbox(outbox)
                if (retryAt != null && intent.error.retryable) {
                    effects += SyncEffect.ScheduleRetryAt(retryAt)
                }
                Reduction(
                    state.copy(
                        outbox = outbox,
                        phase = SyncPhase.WAITING_RETRY,
                        consecutiveFailures = failures,
                    ),
                    effects,
                )
            }

            is SyncIntent.PullStarted ->
                Reduction(
                    state.copy(phase = SyncPhase.PULLING, pullInFlight = true),
                    listOf(SyncEffect.PullChanges(state.lastPullCursor)),
                )

            is SyncIntent.PullCompleted ->
                Reduction(
                    state.copy(
                        phase =
                            if (state.outbox.conflictedCount > 0) {
                                SyncPhase.BLOCKED_CONFLICT
                            } else {
                                SyncPhase.IDLE
                            },
                        lastPullCursor = intent.cursor,
                        lastSyncAtMs = intent.atMs,
                        pullInFlight = false,
                        consecutiveFailures = 0,
                    ),
                )

            is SyncIntent.PullFailed ->
                Reduction(
                    state.copy(
                        phase = SyncPhase.WAITING_RETRY,
                        pullInFlight = false,
                        consecutiveFailures = state.consecutiveFailures + 1,
                    ),
                    listOf(
                        SyncEffect.ScheduleRetryAt(
                            intent.atMs +
                                BackoffPolicy.SYNC.delayMs(
                                    (state.consecutiveFailures + 1).coerceAtMost(BackoffPolicy.SYNC.maxAttempts),
                                    SeededRng(intent.atMs),
                                ),
                        ),
                    ),
                )

            is SyncIntent.ConflictResolved -> {
                val outbox =
                    state.outbox.rebaseConflicted(
                        intent.id,
                        intent.payload,
                        intent.baseVersion,
                        intent.atMs,
                    )
                startPush(state.copy(outbox = outbox), intent.atMs)
            }

            is SyncIntent.DiscardMutation -> {
                val outbox = state.outbox.discard(intent.id)
                Reduction(
                    state.copy(
                        outbox = outbox,
                        phase =
                            if (outbox.conflictedCount == 0 &&
                                state.phase == SyncPhase.BLOCKED_CONFLICT
                            ) {
                                SyncPhase.IDLE
                            } else {
                                state.phase
                            },
                    ),
                    listOf(SyncEffect.PersistOutbox(outbox)),
                )
            }

            is SyncIntent.ProcessRecovered -> {
                val outbox =
                    state.outbox
                        .recoverInFlight(intent.atMs)
                        .prune(intent.atMs)
                Reduction(
                    state.copy(outbox = outbox, phase = SyncPhase.IDLE, pullInFlight = false),
                    listOf(SyncEffect.PersistOutbox(outbox)),
                )
            }

            is SyncIntent.AccountDataCleared -> {
                val outbox = state.outbox.withoutAccount(intent.accountId)
                Reduction(
                    state.copy(outbox = outbox, lastPullCursor = null),
                    listOf(SyncEffect.PersistOutbox(outbox)),
                )
            }
        }

    private fun startPush(
        state: SyncState,
        atMs: EpochMs,
    ): Reduction<SyncState, SyncEffect> {
        if (state.phase == SyncPhase.PUSHING || state.pullInFlight) {
            return Reduction(state)
        }
        val batch = state.outbox.nextBatch(atMs)
        if (batch.isEmpty()) {
            // Nothing to push: still pull, unless a retry is scheduled later.
            val nextDue = state.outbox.nextDueAtMs()
            return if (nextDue != null && nextDue > atMs) {
                Reduction(
                    state.copy(phase = SyncPhase.WAITING_RETRY),
                    listOf(SyncEffect.ScheduleRetryAt(nextDue)),
                )
            } else {
                Reduction(
                    state.copy(phase = SyncPhase.PULLING, pullInFlight = true),
                    listOf(SyncEffect.PullChanges(state.lastPullCursor)),
                )
            }
        }
        val marked = state.outbox.markInFlight(batch.map { it.id }.toSet())
        return Reduction(
            state.copy(outbox = marked, phase = SyncPhase.PUSHING),
            listOf(SyncEffect.PersistOutbox(marked), SyncEffect.PushBatch(batch)),
        )
    }
}

/** Human-readable sync status for the projects tab header. */
public fun syncStatusLabel(
    state: SyncState,
    connectivity: ConnectivityState,
): String =
    when {
        connectivity is ConnectivityState.Offline ->
            if (state.outbox.pendingCount > 0) {
                "Offline · ${state.outbox.pendingCount} change(s) waiting"
            } else {
                "Offline"
            }
        state.phase == SyncPhase.PUSHING -> "Syncing changes…"
        state.phase == SyncPhase.PULLING -> "Checking for updates…"
        state.phase == SyncPhase.BLOCKED_CONFLICT ->
            "${state.outbox.conflictedCount} conflict(s) need review"
        state.phase == SyncPhase.WAITING_RETRY -> "Sync will retry automatically"
        state.outbox.pendingCount > 0 -> "${state.outbox.pendingCount} change(s) to sync"
        else -> "All changes synced"
    }
