package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncOutboxTest {
    @Test
    fun `enqueue coalesces superseded pending edits`() {
        var outbox = Outbox()
        outbox = outbox.enqueue(Fixtures.mutation(id = "op-1")).valueOrNull()!!
        outbox =
            outbox
                .enqueue(
                    Fixtures.mutation(id = "op-2", payload = """{"title":"Newer"}"""),
                ).valueOrNull()!!
        assertEquals(1, outbox.pendingCount)
        assertEquals(
            MutationState.SUPERSEDED,
            outbox.byId(OperationId("op-1"))!!.state,
        )
        // A delete supersedes a pending update too.
        outbox =
            outbox
                .enqueue(
                    Fixtures.mutation(id = "op-3", kind = MutationKind.DELETE_PROJECT),
                ).valueOrNull()!!
        assertEquals(1, outbox.pendingCount)
        assertEquals(MutationKind.DELETE_PROJECT, outbox.nextBatch(Fixtures.NOW).first().kind)
    }

    @Test
    fun `in flight mutations are never coalesced`() {
        var outbox = Outbox()
        outbox = outbox.enqueue(Fixtures.mutation(id = "op-1")).valueOrNull()!!
        outbox = outbox.markInFlight(setOf(OperationId("op-1")))
        outbox = outbox.enqueue(Fixtures.mutation(id = "op-2")).valueOrNull()!!
        assertEquals(MutationState.IN_FLIGHT, outbox.byId(OperationId("op-1"))!!.state)
        assertEquals(1, outbox.pendingCount)
    }

    @Test
    fun `dependencies gate the next batch`() {
        var outbox = Outbox()
        outbox =
            outbox
                .enqueue(
                    Fixtures.mutation(id = "op-1", kind = MutationKind.CREATE_PROJECT),
                ).valueOrNull()!!
        outbox =
            outbox
                .enqueue(
                    Fixtures.mutation(
                        id = "op-2",
                        kind = MutationKind.CREATE_VIDEO,
                        entityId = Fixtures.videoId.value,
                        dependsOn = setOf(OperationId("op-1")),
                    ),
                ).valueOrNull()!!
        var batch = outbox.nextBatch(Fixtures.NOW)
        assertEquals(listOf("op-1"), batch.map { it.id.value })
        outbox = outbox.markAcked(setOf(OperationId("op-1")))
        batch = outbox.nextBatch(Fixtures.NOW)
        assertEquals(listOf("op-2"), batch.map { it.id.value })
    }

    @Test
    fun `batch respects count and byte limits`() {
        var outbox = Outbox()
        repeat(30) { index ->
            outbox =
                outbox
                    .enqueue(
                        Fixtures.mutation(
                            id = "op-$index",
                            kind = MutationKind.CREATE_VIDEO,
                            entityId = "vid-$index",
                            createdAtMs = Fixtures.NOW + index,
                        ),
                    ).valueOrNull()!!
        }
        assertEquals(20, outbox.nextBatch(Fixtures.NOW + 100).size)
        assertEquals(5, outbox.nextBatch(Fixtures.NOW + 100, maxCount = 5).size)
        val byteLimited = outbox.nextBatch(Fixtures.NOW + 100, maxBytes = 10)
        assertEquals(1, byteLimited.size) // at least one always goes
    }

    @Test
    fun `retryable failure reschedules with backoff`() {
        var outbox = Outbox()
        outbox = outbox.enqueue(Fixtures.mutation()).valueOrNull()!!
        outbox = outbox.markInFlight(setOf(OperationId("op-1")))
        outbox =
            outbox.markFailed(
                OperationId("op-1"),
                AppError.Network(500, ""),
                Fixtures.NOW,
                BackoffPolicy.SYNC,
                SeededRng(3),
            )
        val mutation = outbox.byId(OperationId("op-1"))!!
        assertEquals(MutationState.PENDING, mutation.state)
        assertTrue(mutation.nextAttemptAtMs > Fixtures.NOW)
        assertTrue(outbox.nextBatch(Fixtures.NOW).isEmpty())
        assertEquals(1, outbox.nextBatch(mutation.nextAttemptAtMs).size)
    }

    @Test
    fun `permanent failure cascade fails dependents`() {
        var outbox = Outbox()
        outbox =
            outbox
                .enqueue(
                    Fixtures.mutation(id = "op-1", kind = MutationKind.CREATE_PROJECT),
                ).valueOrNull()!!
        outbox =
            outbox
                .enqueue(
                    Fixtures.mutation(
                        id = "op-2",
                        kind = MutationKind.CREATE_VIDEO,
                        entityId = "vid-9",
                        dependsOn = setOf(OperationId("op-1")),
                    ),
                ).valueOrNull()!!
        outbox =
            outbox
                .enqueue(
                    Fixtures.mutation(
                        id = "op-3",
                        kind = MutationKind.UPDATE_VIDEO,
                        entityId = "vid-9",
                        dependsOn = setOf(OperationId("op-2")),
                    ),
                ).valueOrNull()!!
        outbox = outbox.markInFlight(setOf(OperationId("op-1")))
        outbox =
            outbox.markFailed(
                OperationId("op-1"),
                AppError.Validation("title", "bad"),
                Fixtures.NOW,
                BackoffPolicy.SYNC,
                SeededRng(1),
            )
        assertEquals(
            MutationState.FAILED_PERMANENT,
            outbox.byId(OperationId("op-2"))!!.state,
        )
        assertEquals(
            MutationState.FAILED_PERMANENT,
            outbox.byId(OperationId("op-3"))!!.state,
        )
    }

    @Test
    fun `capacity and duplicate ids are rejected`() {
        var outbox = Outbox(capacity = 2)
        outbox = outbox.enqueue(Fixtures.mutation(id = "op-1", entityId = "a")).valueOrNull()!!
        assertTrue(outbox.enqueue(Fixtures.mutation(id = "op-1", entityId = "b")).isErr)
        outbox = outbox.enqueue(Fixtures.mutation(id = "op-2", entityId = "b")).valueOrNull()!!
        val third = outbox.enqueue(Fixtures.mutation(id = "op-3", entityId = "c"))
        assertTrue(third.isErr)
        assertTrue(third.errorOrNull() is AppError.QuotaExceeded)
    }

    @Test
    fun `crash recovery requeues in flight and prune drops old terminal`() {
        var outbox = Outbox()
        outbox = outbox.enqueue(Fixtures.mutation()).valueOrNull()!!
        outbox = outbox.markInFlight(setOf(OperationId("op-1")))
        outbox = outbox.recoverInFlight(Fixtures.NOW + 1_000)
        assertEquals(MutationState.PENDING, outbox.byId(OperationId("op-1"))!!.state)
        outbox = outbox.markAcked(setOf(OperationId("op-1")))
        val pruned = outbox.prune(Fixtures.NOW + 8L * 24 * 3600 * 1000)
        assertTrue(pruned.mutations.isEmpty())
    }

    @Test
    fun `conflict rebase and discard`() {
        var outbox = Outbox()
        outbox = outbox.enqueue(Fixtures.mutation()).valueOrNull()!!
        outbox = outbox.markConflicted(OperationId("op-1"), "server version 7")
        assertEquals(1, outbox.conflictedCount)
        outbox =
            outbox.rebaseConflicted(
                OperationId("op-1"),
                """{"title":"Merged"}""",
                7,
                Fixtures.NOW,
            )
        val mutation = outbox.byId(OperationId("op-1"))!!
        assertEquals(MutationState.PENDING, mutation.state)
        assertEquals(7, mutation.baseVersion)
        assertEquals(0, mutation.attempts)
    }

    @Test
    fun `sync reducer push verdicts then pull`() {
        var state = SyncState()
        var reduction =
            SyncReducer.reduce(
                state,
                SyncIntent.Enqueue(Fixtures.mutation()),
            )
        state = reduction.state
        reduction =
            SyncReducer.reduce(
                state,
                SyncIntent.ConnectivityRestored(Fixtures.NOW),
            )
        state = reduction.state
        assertEquals(SyncPhase.PUSHING, state.phase)
        assertTrue(reduction.effects.any { it is SyncEffect.PushBatch })

        reduction =
            SyncReducer.reduce(
                state,
                SyncIntent.PushVerdicts(
                    listOf(PushVerdict.Acked(OperationId("op-1"), serverVersion = 3)),
                    Fixtures.NOW + 500,
                ),
            )
        state = reduction.state
        assertEquals(SyncPhase.PULLING, state.phase)
        assertTrue(reduction.effects.any { it is SyncEffect.PullChanges })

        reduction =
            SyncReducer.reduce(
                state,
                SyncIntent.PullCompleted("cursor-9", Fixtures.NOW + 900),
            )
        state = reduction.state
        assertEquals(SyncPhase.IDLE, state.phase)
        assertEquals("cursor-9", state.lastPullCursor)
        assertEquals(
            "All changes synced",
            syncStatusLabel(
                state,
                ConnectivityState.Online(Transport.WIFI, metered = false),
            ),
        )
    }

    @Test
    fun `sync reducer transport failure schedules retry`() {
        var state = SyncState()
        state = SyncReducer.reduce(state, SyncIntent.Enqueue(Fixtures.mutation())).state
        state =
            SyncReducer
                .reduce(
                    state,
                    SyncIntent.ConnectivityRestored(Fixtures.NOW),
                ).state
        val reduction =
            SyncReducer.reduce(
                state,
                SyncIntent.PushTransportFailed(AppError.Network(null, "timeout"), Fixtures.NOW),
            )
        assertEquals(SyncPhase.WAITING_RETRY, reduction.state.phase)
        assertTrue(reduction.effects.any { it is SyncEffect.ScheduleRetryAt })
        assertEquals(1, reduction.state.consecutiveFailures)
        assertEquals(1, reduction.state.outbox.pendingCount)
    }

    @Test
    fun `sync reducer conflict blocks and notifies`() {
        var state = SyncState()
        state = SyncReducer.reduce(state, SyncIntent.Enqueue(Fixtures.mutation())).state
        state =
            SyncReducer
                .reduce(
                    state,
                    SyncIntent.ConnectivityRestored(Fixtures.NOW),
                ).state
        val reduction =
            SyncReducer.reduce(
                state,
                SyncIntent.PushVerdicts(
                    listOf(PushVerdict.Conflict(OperationId("op-1"), 7, "{}")),
                    Fixtures.NOW,
                ),
            )
        assertEquals(SyncPhase.BLOCKED_CONFLICT, reduction.state.phase)
        assertTrue(reduction.effects.any { it is SyncEffect.NotifyConflict })
    }
}

class ConflictResolutionTest {
    @Test
    fun `vector clock relations and merge`() {
        val a = VectorClock().tick(Fixtures.deviceId).tick(Fixtures.deviceId)
        val b = VectorClock().tick(Fixtures.otherDeviceId)
        assertTrue(a.isConcurrentWith(b))
        val merged = a.merge(b)
        assertEquals(2, merged.entries[Fixtures.deviceId.value])
        assertEquals(1, merged.entries[Fixtures.otherDeviceId.value])
        assertTrue(a.happensBefore(merged))
        assertEquals(
            VectorClock.Relation.EQUAL,
            merged.relationTo(merged),
        )
        assertEquals(merged, VectorClock.decode(merged.encode()))
        assertEquals(null, VectorClock.decode("bad:format:x"))
    }

    private fun field(
        value: String,
        atMs: Long,
        device: DeviceId = Fixtures.deviceId,
    ) = FieldValue(value, atMs, device)

    private fun metadata(
        title: String = "Base",
        favorite: Boolean = false,
        tags: List<String> = listOf("a"),
        deleted: Boolean = false,
        atMs: Long = Fixtures.NOW,
        device: DeviceId = Fixtures.deviceId,
    ): ProjectMetadata =
        ProjectMetadata(
            projectId = Fixtures.projectId,
            title = field(title, atMs, device),
            description = field("", atMs, device),
            favorite = FieldValue(favorite, atMs, device),
            archived = FieldValue(false, atMs, device),
            tags = FieldValue(tags, atMs, device),
            coverVideoId = FieldValue(null, atMs, device),
            deleted = FieldValue(deleted, atMs, device),
        )

    @Test
    fun `one sided changes merge cleanly`() {
        val base = metadata()
        val local = metadata(title = "Local title", atMs = Fixtures.NOW + 1_000)
        val remote = metadata(favorite = true, atMs = Fixtures.NOW + 2_000)
        val merge = mergeMetadata(base, local, remote)
        assertEquals("Local title", merge.merged.title.value)
        assertEquals(true, merge.merged.favorite.value)
        assertTrue(merge.contestedFields.isEmpty())
        assertFalse(merge.needsUserChoice)
    }

    @Test
    fun `contested title needs user choice, later writer wins provisionally`() {
        val base = metadata()
        val local = metadata(title = "Mine", atMs = Fixtures.NOW + 1_000)
        val remote =
            metadata(
                title = "Theirs",
                atMs = Fixtures.NOW + 2_000,
                device = Fixtures.otherDeviceId,
            )
        val merge = mergeMetadata(base, local, remote)
        assertEquals(listOf("title"), merge.contestedFields)
        assertTrue(merge.needsUserChoice)
        assertEquals("Theirs", merge.merged.title.value)
    }

    @Test
    fun `tags merge as set union minus removals`() {
        val base = metadata(tags = listOf("a", "b"))
        val local = metadata(tags = listOf("a", "c"), atMs = Fixtures.NOW + 1)
        val remote = metadata(tags = listOf("a", "b", "d"), atMs = Fixtures.NOW + 2)
        val merge = mergeMetadata(base, local, remote)
        assertEquals(listOf("a", "c", "d"), merge.merged.tags.value)
        assertFalse(merge.needsUserChoice)
    }

    @Test
    fun `delete racing edit needs user choice`() {
        val base = metadata()
        val local = metadata(deleted = true, atMs = Fixtures.NOW + 1_000)
        val remote = metadata(title = "Edited remotely", atMs = Fixtures.NOW + 2_000)
        val merge = mergeMetadata(base, local, remote)
        assertTrue(merge.needsUserChoice)
        assertTrue(merge.contestedFields.contains("deleted"))
    }

    @Test
    fun `field resolution is deterministic across devices`() {
        val local = FieldValue("x", Fixtures.NOW, Fixtures.deviceId)
        val remote = FieldValue("y", Fixtures.NOW, Fixtures.otherDeviceId)
        // Same timestamp: higher device id wins on both sides.
        assertEquals(resolveField(local, remote), resolveField(remote, local))
    }

    @Test
    fun `tombstones purge after retention`() {
        val store = TombstoneStore(retentionMs = 1_000)
        store.add(Tombstone("prj-1", Fixtures.NOW, Fixtures.deviceId))
        assertTrue(store.isDeleted("prj-1"))
        assertEquals(0, store.purge(Fixtures.NOW + 500))
        assertEquals(1, store.purge(Fixtures.NOW + 2_000))
        assertFalse(store.isDeleted("prj-1"))
    }

    @Test
    fun `conflict choice payloads`() {
        val case =
            ConflictCase(
                mutationId = OperationId("op-1"),
                entityId = "prj-1",
                localSummary = "Mine",
                remoteSummary = "Theirs",
                contestedFields = listOf("title"),
                detectedAtMs = Fixtures.NOW,
                localPayload = """{"title":"Mine"}""",
                remotePayload = """{"title":"Theirs"}""",
                remoteVersion = 7,
            )
        assertEquals(
            case.localPayload,
            resolveConflictChoice(case, ConflictChoice.KEEP_MINE, null).valueOrNull(),
        )
        assertEquals(
            null,
            resolveConflictChoice(case, ConflictChoice.KEEP_THEIRS, null).valueOrNull(),
        )
        assertTrue(
            resolveConflictChoice(case, ConflictChoice.MERGED, null).isErr,
        )
        assertEquals(
            """{"title":"Merged"}""",
            resolveConflictChoice(
                case,
                ConflictChoice.MERGED,
                """{"title":"Merged"}""",
            ).valueOrNull(),
        )
    }
}
