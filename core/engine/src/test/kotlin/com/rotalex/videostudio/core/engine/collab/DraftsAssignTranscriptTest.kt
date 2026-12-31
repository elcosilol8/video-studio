package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class DraftsAssignTranscriptTest {
    @Test fun `draft autosave versions and empty deletes`() {
        val store = DraftStore()
        val draft =
            CommentDraft(
                Fixtures.editor,
                Fixtures.video,
                body = "wip",
                updatedAtMicros = Fixtures.T0,
            )
        assertEquals(1, store.save(draft)!!.version)
        assertEquals(2, store.save(draft.copy(body = "wip more"))!!.version)
        assertEquals("wip more", store.draftFor(Fixtures.editor, Fixtures.video)!!.body)
        assertNull(store.save(draft.copy(body = "", title = "")))
        assertNull(store.draftFor(Fixtures.editor, Fixtures.video))
        store.save(draft)
        assertEquals(1, store.pruneExpired(Fixtures.T0 + TimeUnits.days(8)))
        assertEquals(0, store.count())
    }

    @Test fun `typing indicators expire`() {
        val typing = TypingIndicators(ttlMicros = TimeUnits.minutes(1))
        typing.typing(Fixtures.editor, ThreadId("t1"), Fixtures.T0)
        typing.typing(Fixtures.reviewer, ThreadId("t1"), Fixtures.T0)
        assertEquals(
            listOf(Fixtures.reviewer),
            typing.typingIn(ThreadId("t1"), Fixtures.T0, excluding = Fixtures.editor),
        )
        assertTrue(
            typing
                .typingIn(
                    ThreadId("t1"),
                    Fixtures.T0 + TimeUnits.minutes(2),
                ).isEmpty(),
        )
        typing.stopped(Fixtures.editor, ThreadId("t1"))
        assertEquals(1, typing.prune(Fixtures.T0 + TimeUnits.minutes(2)))
    }

    @Test fun `read receipts track unread exactly`() {
        var thread = Fixtures.thread()
        val receipts = ReadReceipts()
        // Author does not count own comment as unread; others do.
        assertEquals(0, receipts.unreadCount(Fixtures.reviewer, thread))
        assertEquals(1, receipts.unreadCount(Fixtures.editor, thread))
        receipts.markSeen(Fixtures.editor, thread)
        assertEquals(0, receipts.unreadCount(Fixtures.editor, thread))
        thread =
            thread.withComment(
                Comment(
                    CommentId("c2"),
                    thread.id,
                    Fixtures.reviewer,
                    "more",
                    Fixtures.T0 + 1000,
                ),
            )
        assertEquals(1, receipts.unreadCount(Fixtures.editor, thread))
        assertEquals(listOf(thread), receipts.threadsWithUnread(Fixtures.editor, listOf(thread)))
        receipts.markSeen(Fixtures.editor, thread)
        assertEquals(
            listOf(Fixtures.editor),
            receipts.seenBy(thread, listOf(Fixtures.editor, Fixtures.client)),
        )
    }

    @Test fun `auto assignment by expertise then load`() {
        val assigner = AutoAssigner(AutoAssigner.defaultRules())
        val profiles =
            listOf(
                AssignerProfile(Fixtures.editor, expertiseTags = setOf("audio")),
                AssignerProfile(Fixtures.client, expertiseTags = setOf("color")),
            )
        val audioThread = Fixtures.thread(tags = setOf("audio"))
        val decision = assigner.assign(audioThread, profiles, emptyMap())
        assertEquals(Fixtures.editor, decision.assignee)
        assertEquals("expertise", decision.ruleName)

        val untagged = Fixtures.thread(id = "t2", tags = emptySet())
        val loaded = assigner.assign(untagged, profiles, mapOf(Fixtures.editor to 5))
        assertEquals(Fixtures.client, loaded.assignee)
        assertEquals("least-loaded", loaded.ruleName)

        // Author never self-assigns; caps respected.
        val capped =
            assigner.assign(
                untagged,
                listOf(AssignerProfile(Fixtures.editor, maxOpenAssigned = 1)),
                mapOf(Fixtures.editor to 1),
            )
        assertNull(capped.assignee)
    }

    @Test fun `round robin and fixed rules`() {
        val assigner =
            AutoAssigner(
                listOf(
                    AssignmentRule.FixedForKind(CommentKind.BLOCKER, Fixtures.owner),
                    AssignmentRule.RoundRobin(listOf(Fixtures.editor, Fixtures.client)),
                ),
            )
        val profiles =
            listOf(
                AssignerProfile(Fixtures.owner),
                AssignerProfile(Fixtures.editor),
                AssignerProfile(Fixtures.client),
            )
        val blocker = Fixtures.thread(kind = CommentKind.BLOCKER)
        assertEquals(Fixtures.owner, assigner.assign(blocker, profiles, emptyMap()).assignee)
        val first = assigner.assign(Fixtures.thread(id = "a"), profiles, emptyMap())
        val second = assigner.assign(Fixtures.thread(id = "b"), profiles, emptyMap())
        assertEquals(Fixtures.editor, first.assignee)
        assertEquals(Fixtures.client, second.assignee)
    }

    @Test fun `batch assignment balances load`() {
        val assigner = AutoAssigner(listOf(AssignmentRule.LeastLoaded()))
        val profiles = listOf(AssignerProfile(Fixtures.editor), AssignerProfile(Fixtures.client))
        val threads = (1..4).map { Fixtures.thread(id = "t$it") }
        val decisions = assigner.assignBatch(threads, profiles, emptyMap())
        val counts = decisions.mapNotNull { it.second.assignee }.groupingBy { it }.eachCount()
        assertEquals(2, counts[Fixtures.editor])
        assertEquals(2, counts[Fixtures.client])
    }

    private fun transcript(): Transcript {
        val words = listOf("welcome", "to", "the", "studio", "today", "we", "edit", "video")
        return Transcript(
            Fixtures.video,
            words.mapIndexed { index, text ->
                TranscriptWord(
                    index,
                    text,
                    index * 25L,
                    index * 25L + 20,
                    speakerId = if (index < 4) "host" else "guest",
                )
            },
        )
    }

    @Test fun `transcript anchoring and phrase search`() {
        val transcript = transcript()
        val anchor = TranscriptAnchoring.anchorForSpan(transcript, 2, 4)!!
        assertEquals("the studio today", anchor.quotedText)
        assertEquals(FrameRange(50, 120), anchor.frameRange)
        val found = TranscriptAnchoring.findPhrase(transcript, "We edit video!")
        assertEquals(1, found.size)
        assertEquals(5, found.first().startWordIndex)
        assertEquals("studio", transcript.wordAtFrame(80)!!.text)
        assertEquals(setOf("host", "guest"), transcript.speakers())
        assertTrue(transcript.speakingFramesBySpeaker()["host"]!! > 0)
    }

    @Test fun `transcript relocate after edit`() {
        val original = transcript()
        val anchor = TranscriptAnchoring.anchorForSpan(original, 5, 7)!!
        // Edited transcript: a word changed, timing shifted.
        val editedWords = listOf("welcome", "to", "the", "studio", "today", "we", "cut", "video")
        val edited =
            Transcript(
                Fixtures.video,
                editedWords.mapIndexed { index, text ->
                    TranscriptWord(index, text, index * 30L, index * 30L + 25)
                },
            )
        val relocated = TranscriptAnchoring.relocate(anchor, edited)
        assertNotNull(relocated)
        assertEquals(5, relocated!!.startWordIndex)
        // Completely different transcript: no relocation.
        val alien =
            Transcript(
                Fixtures.video,
                (0..7).map {
                    TranscriptWord(it, "word$it", it * 25L, it * 25L + 20)
                },
            )
        assertNull(TranscriptAnchoring.relocate(anchor, alien))
    }

    @Test fun `json codec round trip and errors`() {
        val value =
            JsonValue.Obj(
                mapOf(
                    "name" to JsonValue.Str("hola \"mundo\"\n"),
                    "count" to JsonValue.Num(42),
                    "ratio" to JsonValue.Real(1.5),
                    "ok" to JsonValue.Bool(true),
                    "none" to JsonValue.Null,
                    "items" to JsonValue.Arr(listOf(JsonValue.Num(1), JsonValue.Str("x"))),
                ),
            )
        val rendered = value.render()
        // Sorted keys.
        assertTrue(rendered.indexOf("\"count\"") < rendered.indexOf("\"name\""))
        val parsed = JsonCodec.parse(rendered)
        assertTrue(parsed is JsonCodec.ParseResult.Ok)
        assertEquals(value, (parsed as JsonCodec.ParseResult.Ok).value)
        assertEquals("hola \"mundo\"\n", parsed.value["name"]!!.asString())
        assertEquals(42L, parsed.value["count"]!!.asLong())

        assertTrue(JsonCodec.parse("{bad}") is JsonCodec.ParseResult.Failed)
        assertTrue(JsonCodec.parse("[1,2") is JsonCodec.ParseResult.Failed)
        assertTrue(JsonCodec.parse("{} extra") is JsonCodec.ParseResult.Failed)
        assertEquals(
            JsonValue.Str("A"),
            (JsonCodec.parse("\"\\u0041\"") as JsonCodec.ParseResult.Ok).value,
        )
    }

    @Test fun `collab json shapes`() {
        val json = CollabJson.thread(Fixtures.thread())
        assertEquals("thread-1", json["id"]!!.asString())
        assertEquals(1, json["comments"]!!.asList().size)
        val roundJson = CollabJson.round(Fixtures.round())
        assertEquals(0L, roundJson["completionPermille"]!!.asLong())
        val rendered = json.render()
        assertTrue(JsonCodec.parse(rendered) is JsonCodec.ParseResult.Ok)
    }

    @Test fun `search index narrows and relates`() {
        val index = ThreadSearchIndex()
        index.indexAll(
            listOf(
                Fixtures.thread(id = "a", title = "Audio dip intro", body = "audio drops"),
                Fixtures.thread(id = "b", title = "Audio sync", body = "sync offset audio"),
                Fixtures.thread(
                    id = "c",
                    title = "Color warm",
                    body = "orange skin",
                    tags = setOf("color"),
                ),
            ),
        )
        assertEquals(3, index.size)
        val page = index.search(ThreadQuery(text = "audio"))
        assertEquals(2, page.totalMatches)
        val related = index.related(ThreadId("a"))
        assertEquals(
            "b",
            related
                .first()
                .first.id.value,
        )
        assertTrue(index.topTerms().any { it.first == "audio" && it.second == 2 })
        index.remove(ThreadId("a"))
        assertEquals(1, index.search(ThreadQuery(text = "audio")).totalMatches)
        val topics =
            TopicExtractor.topics(
                listOf(
                    Fixtures.thread(id = "x", title = "audio problem"),
                    Fixtures.thread(id = "y", title = "audio again"),
                ),
            )
        assertTrue(topics.any { it.term == "audio" && it.threadCount == 2 })
    }

    @Test fun `burndown and status report`() {
        val day = TimeUnits.MICROS_PER_DAY
        val base = (Fixtures.T0 / day) * day
        val threads =
            listOf(
                Fixtures.thread(
                    id = "a",
                    createdAt = base - 2 * day,
                    status = ThreadStatus.RESOLVED,
                ),
                Fixtures.thread(id = "b", createdAt = base - day),
                Fixtures.thread(id = "c", createdAt = base),
            )
        val buckets = ReviewReports.burndown(threads, base + TimeUnits.hours(12), days = 3)
        assertEquals(3, buckets.size)
        assertEquals(1, buckets[0].created)
        assertEquals(1, buckets[2].created)
        assertTrue(buckets.last().openAtEndOfDay >= 2)
        val report =
            ReviewReports.statusReport(
                "My Video",
                threads,
                listOf(Fixtures.round()),
                emptyList(),
                Fixtures.T0,
            )
        assertTrue(report.contains("Review status: My Video"))
        assertTrue(report.contains("Approval readiness"))
        assertNull(ReviewReports.projectedDaysToClear(emptyList()))
    }
}
