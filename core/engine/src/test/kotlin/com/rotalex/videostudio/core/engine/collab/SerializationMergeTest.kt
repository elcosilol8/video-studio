package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SerializationMergeTest {
    @Test fun `canonical codec round trip with escapes`() {
        val fields = mapOf("a" to "x;y=z", "b" to "line1\nline2", "c" to "back\\slash")
        val encoded = CanonicalCodec.encode(fields)
        assertEquals(fields, CanonicalCodec.decode(encoded))
        // Sorted keys: deterministic bytes.
        assertEquals(encoded, CanonicalCodec.encode(fields.toList().reversed().toMap()))
        assertNull(CanonicalCodec.decode("no-equals"))
        assertNull(CanonicalCodec.decode("a=1;a=2"))
        assertEquals(emptyMap<String, String>(), CanonicalCodec.decode(""))
    }

    @Test fun `anchor codec round trips every kind`() {
        val anchors =
            listOf(
                Anchor.FrameAnchor(42),
                Anchor.RangeAnchor(FrameRange(10, 20), "V1"),
                Anchor.ClipAnchor("clip-1", FrameRange(0, 99), 12),
                Anchor.TrackAnchor("A1", FrameRange(5, 6)),
                Anchor.TrackAnchor("A2"),
                Anchor.ElementAnchor("title", FrameRange(0, 50), 500, 250),
                Anchor.SceneAnchor("intro", FrameRange(0, 300)),
                Anchor.GlobalAnchor,
            )
        for (anchor in anchors) {
            assertEquals(
                anchor,
                AnchorCodec.decodeFromString(AnchorCodec.encodeToString(anchor)),
                "anchor $anchor",
            )
        }
        assertNull(AnchorCodec.decodeFromString("kind=bogus"))
    }

    @Test fun `thread codec round trip`() {
        var thread = Fixtures.thread(title = "Título con ; y = signos")
        thread =
            thread.withComment(
                Comment(
                    id = CommentId("c2"),
                    threadId = thread.id,
                    authorId = Fixtures.editor,
                    body = "Reply\nwith lines and @client",
                    createdAtMicros = Fixtures.T0 + 1000,
                    mentions = CommentText.extractMentions("Reply @client"),
                    reactions = listOf(Reaction(Fixtures.client, "👍", Fixtures.T0 + 2000)),
                    attachments =
                        listOf(
                            Attachment(
                                AttachmentId("att-1"),
                                "frame;1.png",
                                "image/png",
                                12345,
                                "abc123",
                            ),
                        ),
                ),
            )
        val encoded = ThreadCodec.encode(thread)
        val decoded = ThreadCodec.decode(encoded)!!
        assertEquals(thread.id, decoded.id)
        assertEquals(thread.title, decoded.title)
        assertEquals(thread.anchor, decoded.anchor)
        assertEquals(thread.tags, decoded.tags)
        assertEquals(2, decoded.comments.size)
        assertEquals(thread.comments[1].body, decoded.comments[1].body)
        assertEquals(1, decoded.comments[1].reactions.size)
        assertEquals(
            "frame;1.png",
            decoded.comments[1]
                .attachments
                .first()
                .fileName,
        )
        // Fingerprint stable across encode cycles.
        assertEquals(ThreadCodec.fingerprint(thread), ThreadCodec.fingerprint(decoded))
        assertNull(ThreadCodec.decode("garbage"))
        assertNull(ThreadCodec.decode(""))
    }

    @Test fun `round and notification codec round trip`() {
        var round = Fixtures.round(gateId = GateId("g1"))
        round =
            RoundEngine
                .recordDecision(
                    round,
                    Fixtures.reviewer,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + 5,
                    "looks good",
                ).valueOrNull()!!
        val decoded = RoundCodec.decode(RoundCodec.encode(round))!!
        assertEquals(round.id, decoded.id)
        assertEquals(round.versionHash, decoded.versionHash)
        assertEquals(
            ParticipantDecision.APPROVED,
            decoded.participant(Fixtures.reviewer)!!.decision,
        )
        assertEquals(GateId("g1"), decoded.gateId)

        val notification =
            Notification(
                id = NotificationId("n1"),
                recipientId = Fixtures.reviewer,
                actorId = Fixtures.editor,
                kind = NotificationKind.MENTION,
                createdAtMicros = Fixtures.T0,
                videoId = Fixtures.video,
                threadId = ThreadId("t1"),
                summary = "hola; chau",
            )
        assertEquals(notification, NotificationCodec.decode(NotificationCodec.encode(notification)))
    }

    @Test fun `markdown and csv export`() {
        val threads =
            listOf(
                Fixtures.thread(id = "b", title = "Second, with comma"),
                Fixtures.thread(id = "a", status = ThreadStatus.RESOLVED),
            )
        val markdown = ReviewExport.markdown("My Video", threads, FrameRate.FPS_25)
        assertTrue(markdown.contains("# Review: My Video"))
        assertTrue(markdown.contains("[x]"))
        assertTrue(markdown.contains("00:00:04:00")) // frame 100 at 25fps
        val csv = ReviewExport.csv(threads, FrameRate.FPS_25)
        assertTrue(csv.lines().first().startsWith("thread_id"))
        assertTrue(csv.contains("\"Second, with comma\""))
    }

    // -- merge ------------------------------------------------------------------

    @Test fun `merge thread disjoint edits clean`() {
        val base = Fixtures.thread()
        val local = base.copy(title = "Local title", version = 2)
        val remote = base.assign(Fixtures.client).copy(version = 2)
        val result = MergeEngine.mergeThread(base, local, remote)
        assertTrue(result.clean)
        assertEquals("Local title", result.merged.title)
        assertEquals(Fixtures.client, result.merged.assigneeId)
    }

    @Test fun `merge thread same field conflict reported`() {
        val base = Fixtures.thread()
        val local = base.copy(title = "Local")
        val remote = base.copy(title = "Remote")
        val result = MergeEngine.mergeThread(base, local, remote)
        assertFalse(result.clean)
        assertEquals("title", result.conflicts.first().field)
    }

    @Test fun `merge comments unions replies from both sides`() {
        val base = Fixtures.thread()
        val localReply =
            Comment(
                CommentId("cl"),
                base.id,
                Fixtures.editor,
                "local reply",
                Fixtures.T0 + 10,
            )
        val remoteReply =
            Comment(
                CommentId("cr"),
                base.id,
                Fixtures.client,
                "remote reply",
                Fixtures.T0 + 20,
            )
        val result =
            MergeEngine.mergeThread(
                base,
                base.withComment(localReply),
                base.withComment(remoteReply),
            )
        assertTrue(result.clean)
        assertEquals(3, result.merged.comments.size)
    }

    @Test fun `merge comment edit vs delete conflicts`() {
        val base = Fixtures.thread()
        val commentId = base.comments.first().id
        val edited =
            base
                .withEditedComment(
                    commentId,
                    "edited body",
                    Fixtures.reviewer,
                    Fixtures.T0 + 10,
                ).valueOrNull()!!
        val deleted = base.copy(comments = base.comments.map { it.copy(deleted = true) })
        // Deletion flag merges; body edit survives.
        val result = MergeEngine.mergeThread(base, edited, deleted)
        assertEquals(
            "edited body",
            result.merged.comments
                .first()
                .body,
        )
        assertTrue(
            result.merged.comments
                .first()
                .deleted,
        )
    }

    @Test fun `merge round decisions`() {
        val base = Fixtures.round()
        val local =
            RoundEngine
                .recordDecision(
                    base,
                    Fixtures.reviewer,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + 1,
                ).valueOrNull()!!
        val remote =
            RoundEngine
                .recordDecision(
                    base,
                    Fixtures.client,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + 2,
                ).valueOrNull()!!
        val result = MergeEngine.mergeRound(base, local, remote)
        assertTrue(result.clean)
        assertEquals(2, result.merged.approvals)

        val conflicting =
            RoundEngine
                .recordDecision(
                    base,
                    Fixtures.reviewer,
                    ParticipantDecision.CHANGES_REQUESTED,
                    Fixtures.T0 + 3,
                ).valueOrNull()!!
        val conflictResult = MergeEngine.mergeRound(base, local, conflicting)
        assertFalse(conflictResult.clean)
    }

    @Test fun `merge gate unions approvals`() {
        val base = GatePolicies.clientApproval(GateId("g"), Fixtures.client, Fixtures.editor)
        val local =
            base
                .withApproval(
                    ApprovalRecord(
                        Fixtures.client,
                        GateDecision.APPROVED,
                        Fixtures.T0,
                        "hash-v1",
                    ),
                ).valueOrNull()!!
        val remote =
            base
                .withApproval(
                    ApprovalRecord(
                        Fixtures.editor,
                        GateDecision.APPROVED,
                        Fixtures.T0,
                        "hash-v1",
                    ),
                ).valueOrNull()!!
        val merged = MergeEngine.mergeGate(base, local, remote).merged
        assertTrue(GateEvaluator.evaluate(merged, GateContext("hash-v1", Fixtures.T0)).passed)
    }

    @Test fun `merge replicas adds new threads from both sides`() {
        val base = listOf(Fixtures.thread(id = "base"))
        val local = base + Fixtures.thread(id = "local-new")
        val remote = base + Fixtures.thread(id = "remote-new")
        val result =
            MergeEngine.mergeReplicas(
                base,
                local,
                remote,
                emptyList(),
                emptyList(),
                emptyList(),
            )
        assertEquals(3, result.threads.size)
        assertTrue(result.conflicts.isEmpty())
    }
}
