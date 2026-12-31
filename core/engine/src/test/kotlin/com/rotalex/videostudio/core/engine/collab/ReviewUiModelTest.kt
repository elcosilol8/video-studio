package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ReviewUiModelTest {
    @Test fun `default shortcuts have no conflicts`() {
        val map = ShortcutMap.defaults()
        assertTrue(map.conflicts.isEmpty())
        assertEquals(ReviewAction.NEXT_THREAD, map.actionFor("j"))
        assertEquals(ReviewAction.RESOLVE_THREAD, map.actionFor("e"))
        assertEquals(ReviewAction.REOPEN_THREAD, map.actionFor("e", shift = true))
        assertEquals(ReviewAction.APPROVE, map.actionFor("a", ctrl = true))
        assertNull(map.actionFor("z"))
        assertEquals("Ctrl+A", map.shortcutFor(ReviewAction.APPROVE)!!.chord)
    }

    @Test fun `shortcut conflicts detected and rebind`() {
        val map =
            ShortcutMap(
                listOf(
                    Shortcut(ReviewAction.NEXT_THREAD, "j"),
                    Shortcut(ReviewAction.PREVIOUS_THREAD, "j"),
                ),
            )
        assertEquals(1, map.conflicts.size)
        val rebound =
            ShortcutMap
                .defaults()
                .withRebind(Shortcut(ReviewAction.NEXT_THREAD, "n"))
        assertEquals(ReviewAction.NEXT_THREAD, rebound.actionFor("n"))
        assertNull(rebound.actionFor("j"))
    }

    @Test fun `mention autocomplete ranking`() {
        val participants =
            listOf(
                Participant(UserId("editor"), "Ed Editor", Role.EDITOR),
                Participant(UserId("edna"), "Edna Reviewer", Role.REVIEWER),
                Participant(UserId("client"), "Client", Role.REVIEWER),
            )
        val suggestions = MentionAutocomplete.suggest("ed", participants)
        assertEquals(UserId("editor"), suggestions.first().userId)
        assertTrue(suggestions.none { it.userId == UserId("client") })
        val all =
            MentionAutocomplete.suggest(
                "",
                participants,
                recentCollaborators = listOf(UserId("client")),
            )
        assertEquals(3, all.size)
        assertEquals(UserId("client"), all.first().userId)
    }

    @Test fun `partial mention detection and apply`() {
        val body = "hola @edi chau"
        val partial = MentionAutocomplete.partialMentionAt(body, 9)
        assertEquals(5 to "edi", partial)
        val (newBody, cursor) = MentionAutocomplete.applyMention(body, 9, Fixtures.editor)
        assertEquals("hola @editor  chau", newBody)
        assertEquals(13, cursor)
        assertNull(MentionAutocomplete.partialMentionAt("mail a@b.com", 8))
        assertNull(MentionAutocomplete.partialMentionAt("sin mencion", 5))
    }

    @Test fun `canned replies`() {
        assertTrue(
            CannedReplies
                .forKind(CommentKind.ISSUE)
                .any { it.id == "check-audio" },
        )
        assertTrue(
            CannedReplies
                .forKind(CommentKind.PRAISE)
                .none { it.id == "check-audio" },
        )
        assertEquals("Fixed", CannedReplies.byId("fixed")!!.title)
    }

    @Test fun `moderation slow mode and auto hide threshold`() {
        val queue = ModerationQueue()
        val thread = Fixtures.thread()
        queue.report(
            ContentReport(
                "r1",
                Fixtures.editor,
                thread.id,
                reason = ReportReason.ABUSE,
                createdAtMicros = Fixtures.T0,
            ),
        )
        assertFalse(queue.shouldAutoHide(thread.id, threshold = 3))
        assertTrue(queue.shouldAutoHide(thread.id, threshold = 1))
        queue.setState("c1", ModerationState.REMOVED)
        assertFalse(queue.isVisible("c1"))
        assertTrue(queue.isVisible("other"))
    }

    @Test fun `weekly digest empty state`() {
        val digest =
            WeeklyDigestBuilder.build(
                Fixtures.video,
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                Fixtures.T0,
            )
        assertEquals(0, digest.openThreads)
        assertEquals(1000, digest.readinessPermille)
        assertTrue(digest.render("V").contains("0 open"))
    }
}
