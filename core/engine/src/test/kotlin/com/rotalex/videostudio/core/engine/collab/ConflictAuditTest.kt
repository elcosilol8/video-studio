package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ConflictAuditTest {
    @Test fun `version vector causality`() {
        val a = VersionVector().increment(Fixtures.editor).increment(Fixtures.editor)
        val b = VersionVector().increment(Fixtures.reviewer)
        assertTrue(a.isConcurrentWith(b))
        val merged = a.merge(b)
        assertTrue(merged.dominates(a))
        assertTrue(merged.dominates(b))
        assertFalse(merged.isConcurrentWith(a))
        assertEquals(2L, merged[Fixtures.editor])
        assertEquals(mapOf(Fixtures.reviewer to 1L), a.missingFrom(merged))
        assertEquals(merged, VersionVector.decode(merged.encode()))
        assertNull(VersionVector.decode("bad-format"))
        assertEquals(VersionVector(), VersionVector.decode(""))
    }

    private fun setField(
        actor: UserId,
        field: String,
        value: String,
        at: Long,
    ) = EditOperation.SetField("thread-1", EntityKind.THREAD, field, value, actor, at, VersionVector())

    @Test fun `same field concurrent edit conflicts, different fields merge`() {
        val local = listOf(setField(Fixtures.editor, "title", "Local title", Fixtures.T0))
        val remote = listOf(setField(Fixtures.reviewer, "title", "Remote title", Fixtures.T0 + 1))
        val conflicts = ConflictDetector.detect(local, remote)
        assertEquals(1, conflicts.size)
        assertEquals(ConflictKind.SAME_FIELD, conflicts.first().kind)
        assertEquals(remote.first(), conflicts.first().lwwWinner())

        val otherField = listOf(setField(Fixtures.reviewer, "priority", "HIGH", Fixtures.T0 + 1))
        assertTrue(ConflictDetector.detect(local, otherField).isEmpty())

        val sameValue = listOf(setField(Fixtures.reviewer, "title", "Local title", Fixtures.T0 + 1))
        assertTrue(ConflictDetector.detect(local, sameValue).isEmpty())
    }

    @Test fun `status race is manual, tags merge, delete vs edit manual`() {
        val status =
            ConflictDetector.detect(
                listOf(setField(Fixtures.editor, "status", "RESOLVED", Fixtures.T0)),
                listOf(setField(Fixtures.reviewer, "status", "REOPENED", Fixtures.T0)),
            )
        assertEquals(ResolutionStrategy.MANUAL, status.first().suggested)
        assertTrue(ConflictDetector.resolve(status.first(), ResolutionStrategy.MANUAL).isEmpty())

        val tags =
            ConflictDetector.detect(
                listOf(setField(Fixtures.editor, "tags", "audio", Fixtures.T0)),
                listOf(setField(Fixtures.reviewer, "tags", "color", Fixtures.T0)),
            )
        assertEquals(ResolutionStrategy.MERGE_BOTH, tags.first().suggested)
        assertEquals(2, ConflictDetector.resolve(tags.first(), ResolutionStrategy.MERGE_BOTH).size)

        val delete =
            EditOperation.DeleteEntity(
                "thread-1",
                EntityKind.THREAD,
                Fixtures.editor,
                Fixtures.T0,
                VersionVector(),
            )
        val deleteConflicts =
            ConflictDetector.detect(
                listOf(delete),
                listOf(setField(Fixtures.reviewer, "title", "x", Fixtures.T0)),
            )
        assertEquals(ConflictKind.DELETE_VS_EDIT, deleteConflicts.first().kind)
    }

    @Test fun `add comment never conflicts with field edits`() {
        val add =
            EditOperation.AddComment(
                "thread-1",
                CommentId("c9"),
                "hi",
                Fixtures.editor,
                Fixtures.T0,
                VersionVector(),
            )
        val conflicts =
            ConflictDetector.detect(
                listOf(add),
                listOf(setField(Fixtures.reviewer, "title", "x", Fixtures.T0)),
            )
        assertTrue(conflicts.isEmpty())
    }

    @Test fun `three way field and set merge`() {
        assertEquals("remote", ConflictDetector.mergeField("base", "base", "remote").value)
        assertEquals("local", ConflictDetector.mergeField("base", "local", "base").value)
        assertFalse(ConflictDetector.mergeField("base", "same", "same").needsManual)
        assertTrue(ConflictDetector.mergeField("base", "l", "r").needsManual)
        val merged =
            ConflictDetector.mergeSets(
                setOf("a", "b"),
                setOf("a", "c"),
                setOf("a", "b", "d"),
            )
        assertEquals(setOf("a", "c", "d"), merged) // b removed by local
    }

    @Test fun `text transform converges for concurrent inserts`() {
        val doc = "hello world"
        val a = TextOp.Insert(5, " brave", Fixtures.editor)
        val b = TextOp.Insert(11, "!", Fixtures.reviewer)
        val (left, right) = TextTransform.converge(doc, a, b)
        assertEquals(left, right)
        assertEquals("hello brave world!", left)
    }

    @Test fun `text transform same position tie break converges`() {
        val doc = "ab"
        val a = TextOp.Insert(1, "X", UserId("alice"))
        val b = TextOp.Insert(1, "Y", UserId("bob"))
        val (left, right) = TextTransform.converge(doc, a, b)
        assertEquals(left, right)
        assertEquals("aXYb", left)
    }

    @Test fun `text transform insert vs delete converges`() {
        val doc = "hello world"
        val insert = TextOp.Insert(11, "!", Fixtures.editor)
        val delete = TextOp.Delete(0, 6, Fixtures.reviewer)
        val (left, right) = TextTransform.converge(doc, insert, delete)
        assertEquals(left, right)
        assertEquals("world!", left)
    }

    @Test fun `text transform overlapping deletes`() {
        val doc = "0123456789"
        val a = TextOp.Delete(2, 4, Fixtures.editor) // removes 2345
        val b = TextOp.Delete(4, 4, Fixtures.reviewer) // removes 4567
        val (left, right) = TextTransform.converge(doc, a, b)
        assertEquals(left, right)
        assertEquals("0189", left)
    }

    // -- audit ----------------------------------------------------------------

    private fun logWithEntries(count: Int): AuditLog {
        val log = AuditLog()
        for (i in 1..count) {
            log.append(
                "audit-$i",
                Fixtures.T0 + i,
                Fixtures.editor,
                AuditAction.COMMENT_POSTED,
                EntityKind.COMMENT,
                "c$i",
                Fixtures.video,
                mapOf("thread" to "thread-1"),
            )
        }
        return log
    }

    @Test fun `audit chain verifies and detects tampering`() {
        val log = logWithEntries(5)
        assertTrue(log.verify().valid)
        assertEquals(5L, log.headSeq())
        val tampered =
            log.all().mapIndexed { index, entry ->
                if (index == 2) entry.copy(details = mapOf("thread" to "other")) else entry
            }
        val check = AuditLog.verifyChain(tampered)
        assertFalse(check.valid)
        assertEquals(3L, check.brokenAtSeq)
        val reordered = log.all().reversed()
        assertFalse(AuditLog.verifyChain(reordered).valid)
    }

    @Test fun `audit restore rejects broken chain`() {
        val log = logWithEntries(3)
        val restored = AuditLog()
        assertTrue(restored.restore(log.all()).isOk)
        assertEquals(log.fingerprint(), restored.fingerprint())
        val broken = log.all().drop(1)
        assertTrue(AuditLog().restore(broken) is Outcome.Err)
    }

    @Test fun `audit query filters`() {
        val log = logWithEntries(4)
        log.append(
            "audit-x",
            Fixtures.T0 + 99,
            Fixtures.reviewer,
            AuditAction.THREAD_RESOLVED,
            EntityKind.THREAD,
            "thread-1",
            Fixtures.video,
        )
        assertEquals(1, log.query(AuditLog.AuditQuery(actorId = Fixtures.reviewer)).size)
        assertEquals(4, log.query(AuditLog.AuditQuery(action = AuditAction.COMMENT_POSTED)).size)
        assertEquals(1, log.historyOf("thread-1").size)
        assertEquals(5, log.exportLines().size)
        assertEquals(4, log.countsByActor()[Fixtures.editor])
    }

    @Test fun `audit segments and retention plan`() {
        val log = logWithEntries(10)
        val segments = log.segments(3)
        assertEquals(4, segments.size)
        assertEquals(1L, segments.first().fromSeq)
        assertEquals(10L, segments.last().toSeq)
        val plan = AuditRetention.plan(log, segmentSize = 3, keepLastSegments = 2)
        assertEquals(listOf(0, 1), plan.archiveSegments)
        assertEquals(7L, plan.keepFromSeq)
        val noArchive = AuditRetention.plan(logWithEntries(2), 3, 2)
        assertTrue(noArchive.archiveSegments.isEmpty())
    }
}
