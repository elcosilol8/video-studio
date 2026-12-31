package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CommentModelTest {
    @Test fun `mention extraction skips emails and escapes`() {
        val body = "Hi @editor and @client.name, mail me at a@b.com, not @@ghost, end @reviewer."
        val mentions = CommentText.extractMentions(body)
        assertEquals(
            listOf(UserId("editor"), UserId("client.name"), UserId("reviewer")),
            mentions.map { it.userId },
        )
        for (mention in mentions) {
            assertTrue(body.substring(mention.offset, mention.endExclusive).startsWith("@"))
        }
    }

    @Test fun `hashtags checklist and timecodes`() {
        val body = "Fix #Audio and #color-grade at 00:01:23:10\n- [ ] duck music\n- [x] raise voice\n* [ ] export"
        assertEquals(listOf("audio", "color-grade"), CommentText.extractHashtags(body))
        val checklist = CommentText.checklist(body)
        assertEquals(3, checklist.size)
        assertEquals(1, checklist.count { it.done })
        assertEquals(listOf("00:01:23:10"), CommentText.timecodes(body))
    }

    @Test fun `excerpt truncates on word boundary`() {
        val body = "word ".repeat(60).trim()
        val excerpt = CommentText.excerpt(body, 50)
        assertTrue(excerpt.length <= 50)
        assertTrue(excerpt.endsWith("…"))
        assertEquals("short", CommentText.excerpt("short", 50))
        assertEquals("a b c", CommentText.excerpt("a\n\n b   c", 50))
    }

    @Test fun `plain text strips markdown`() {
        assertEquals("bold link text", CommentText.plainText("**bold** [link](http://x) `text`"))
    }

    @Test fun `body validation`() {
        assertTrue(CommentText.validateBody("").isNotEmpty())
        assertTrue(CommentText.validateBody("ok").isEmpty())
        assertTrue(CommentText.validateBody("x".repeat(Comment.MAX_BODY_CHARS + 1)).isNotEmpty())
    }

    @Test fun `thread lifecycle resolve reopen archive`() {
        val thread = Fixtures.thread()
        val resolved = thread.resolve(Fixtures.editor, Fixtures.T0 + 1000).valueOrNull()!!
        assertEquals(ThreadStatus.RESOLVED, resolved.status)
        assertEquals(Fixtures.editor, resolved.resolvedBy)
        assertTrue(thread.resolve(Fixtures.editor, Fixtures.T0).isOk)
        assertTrue(resolved.resolve(Fixtures.editor, Fixtures.T0) is Outcome.Err)
        val reopened = resolved.reopen().valueOrNull()!!
        assertEquals(ThreadStatus.REOPENED, reopened.status)
        assertNull(reopened.resolvedBy)
        assertTrue(thread.reopen() is Outcome.Err)
        val archived = reopened.archive().valueOrNull()!!
        assertTrue(archived.archive() is Outcome.Err)
    }

    @Test fun `blocking thread with incomplete checklist cannot resolve`() {
        val thread =
            Fixtures.thread(
                kind = CommentKind.BLOCKER,
                body = "Must fix:\n- [ ] audio\n- [x] color",
            )
        assertTrue(thread.resolve(Fixtures.editor, Fixtures.T0) is Outcome.Err)
        val note = Fixtures.thread(kind = CommentKind.NOTE, body = "- [ ] optional")
        assertTrue(note.resolve(Fixtures.editor, Fixtures.T0).isOk)
        assertEquals(1 to 2, thread.checklistProgress())
    }

    @Test fun `edit comment only by author and bumps version`() {
        val thread = Fixtures.thread()
        val commentId = thread.comments.first().id
        assertTrue(thread.withEditedComment(commentId, "new", Fixtures.client, Fixtures.T0 + 1) is Outcome.Err)
        val edited =
            thread
                .withEditedComment(
                    commentId,
                    "updated @client",
                    Fixtures.reviewer,
                    Fixtures.T0 + 1,
                ).valueOrNull()!!
        val comment = edited.comments.first()
        assertEquals(2, comment.version)
        assertEquals(setOf(Fixtures.client), comment.mentionedUsers)
        assertTrue(comment.isEdited)
    }

    @Test fun `reactions toggle and count`() {
        val comment = Fixtures.thread().comments.first()
        val reacted =
            comment
                .toggleReaction(Fixtures.editor, "👍", Fixtures.T0)
                .toggleReaction(Fixtures.client, "👍", Fixtures.T0)
                .toggleReaction(Fixtures.client, "🎉", Fixtures.T0)
        assertEquals(mapOf("👍" to 2, "🎉" to 1), reacted.reactionCounts())
        val unreacted = reacted.toggleReaction(Fixtures.editor, "👍", Fixtures.T0)
        assertEquals(1, unreacted.reactionCounts()["👍"])
        assertFalse(unreacted.hasReacted(Fixtures.editor, "👍"))
    }

    @Test fun `thread participants mentions overdue and queue rank`() {
        val thread = Fixtures.thread(dueAt = Fixtures.T0 + TimeUnits.hours(1))
        assertTrue(Fixtures.reviewer in thread.participants)
        assertTrue(Fixtures.editor in thread.participants)
        assertEquals(setOf(Fixtures.editor), thread.allMentionedUsers)
        assertFalse(thread.isOverdueAt(Fixtures.T0))
        assertTrue(thread.isOverdueAt(Fixtures.T0 + TimeUnits.hours(2)))
        assertTrue(thread.awaits(Fixtures.editor))
        val blocker = Fixtures.thread(id = "t2", kind = CommentKind.BLOCKER)
        assertTrue(blocker.queueRank(Fixtures.T0) > thread.queueRank(Fixtures.T0))
    }

    @Test fun `tags normalized and validated`() {
        val thread = Fixtures.thread().withTag("  Color ")
        assertTrue("color" in thread.tags)
        assertFalse("color" in thread.withoutTag("COLOR").tags)
        assertThrows(IllegalArgumentException::class.java) {
            Fixtures.thread().copy(tags = setOf("Upper"))
        }
    }

    @Test fun `thread stats aggregate`() {
        val threads =
            listOf(
                Fixtures.thread(id = "a", kind = CommentKind.BLOCKER),
                Fixtures.thread(id = "b", status = ThreadStatus.RESOLVED),
                Fixtures.thread(id = "c", assignee = null, dueAt = Fixtures.T0 - 1),
            )
        val stats = ThreadStats.of(threads, Fixtures.T0)
        assertEquals(3, stats.total)
        assertEquals(2, stats.open)
        assertEquals(1, stats.resolved)
        assertEquals(1, stats.blockersOpen)
        assertEquals(1, stats.unassignedOpen)
        assertEquals(1, stats.overdue)
        assertEquals(333, stats.resolutionRatePermille)
    }

    @Test fun `duplicate comment rejected`() {
        val thread = Fixtures.thread()
        assertThrows(IllegalArgumentException::class.java) {
            thread.withComment(thread.comments.first())
        }
    }
}
