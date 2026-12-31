package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ThreadLinkingTest {
    private fun link(
        from: String,
        to: String,
        kind: LinkKind,
    ) = ThreadLink(ThreadId(from), ThreadId(to), kind, Fixtures.editor, Fixtures.T0)

    @Test fun `blocks graph rejects cycles and finds transitive blockers`() {
        val graph = ThreadLinkGraph()
        assertTrue(graph.add(link("a", "b", LinkKind.BLOCKS)).isOk)
        assertTrue(graph.add(link("b", "c", LinkKind.BLOCKS)).isOk)
        assertTrue(graph.add(link("c", "a", LinkKind.BLOCKS)) is Outcome.Err)
        assertEquals(setOf(ThreadId("a"), ThreadId("b")), graph.blockersOf(ThreadId("c")))
        assertTrue(graph.reaches(ThreadId("a"), ThreadId("c"), LinkKind.BLOCKS))
        assertFalse(graph.reaches(ThreadId("c"), ThreadId("a"), LinkKind.BLOCKS))
        assertTrue(graph.add(link("a", "b", LinkKind.BLOCKS)) is Outcome.Err)
        assertTrue(graph.remove(ThreadId("b"), ThreadId("c"), LinkKind.BLOCKS))
        assertEquals(emptySet<ThreadId>(), graph.blockersOf(ThreadId("c")))
        assertEquals(setOf(ThreadId("a")), graph.blockersOf(ThreadId("b")))
    }

    @Test fun `duplicate canonical resolution`() {
        val graph = ThreadLinkGraph()
        graph.add(link("dup1", "main", LinkKind.DUPLICATE_OF))
        graph.add(link("dup2", "main", LinkKind.DUPLICATE_OF))
        assertEquals(ThreadId("main"), graph.canonicalOf(ThreadId("dup1")))
        assertEquals(ThreadId("main"), graph.canonicalOf(ThreadId("main")))
        assertEquals(2, graph.duplicatesOf(ThreadId("main")).size)
        assertTrue(graph.add(link("dup1", "other", LinkKind.DUPLICATE_OF)) is Outcome.Err)
        assertThrows(IllegalArgumentException::class.java) {
            link("x", "x", LinkKind.RELATES_TO)
        }
    }

    @Test fun `saved views validate share and round trip`() {
        val store = SavedViewStore()
        assertTrue(
            store
                .save(
                    SavedView(
                        "v1",
                        Fixtures.editor,
                        "My blockers",
                        "kind:blocker is:open",
                    ),
                ).isOk,
        )
        assertTrue(
            store.save(
                SavedView(
                    "v2",
                    Fixtures.editor,
                    "Bad",
                    "status:bogus",
                ),
            ) is Outcome.Err,
        )
        assertTrue(
            store
                .save(
                    SavedView(
                        "v3",
                        Fixtures.reviewer,
                        "Shared",
                        "tag:audio",
                        shared = true,
                    ),
                ).isOk,
        )
        assertEquals(2, store.viewsFor(Fixtures.editor).size)
        assertEquals(1, store.viewsFor(Fixtures.client).size)
        assertFalse(store.delete("v1", Fixtures.client))
        assertTrue(store.delete("v1", Fixtures.editor))

        val encoded = store.encodeAll()
        val restored = SavedViewStore()
        assertEquals(1, restored.decodeAll(encoded).valueOrNull())
        assertEquals("Shared", restored.viewsFor(Fixtures.client).first().name)
        assertTrue(restored.decodeAll("garbage") is Outcome.Err)
    }
}

class AnchorSuggestionsTest {
    @Test fun `suggestions ranked by specificity`() {
        val state =
            PlayerState(
                playheadFrame = 250,
                selectedElementId = "title",
                clipUnderPlayhead = PlayerState.ClipSpan("clip-1", FrameRange(200, 300), 50),
                selectionRange = FrameRange(240, 260),
                sceneId = "intro",
            )
        val suggestions = AnchorSuggestions.suggest(state, FrameRate.FPS_25)
        assertTrue(suggestions.first().anchor is Anchor.ElementAnchor)
        assertTrue(suggestions.last().anchor is Anchor.GlobalAnchor)
        assertEquals(
            suggestions.map { it.specificity },
            suggestions.map { it.specificity }.sortedDescending(),
        )
        val bare = AnchorSuggestions.best(PlayerState(playheadFrame = 10), FrameRate.FPS_25)
        assertTrue(bare.anchor is Anchor.FrameAnchor)
    }

    @Test fun `snap frame to nearby anchor or boundary`() {
        val threads = listOf(Fixtures.thread(anchor = Anchor.FrameAnchor(100)))
        assertEquals(100L, AnchorSuggestions.snapFrame(108, threads, emptyList(), 15))
        assertEquals(108L, AnchorSuggestions.snapFrame(108, threads, emptyList(), 5))
        assertEquals(200L, AnchorSuggestions.snapFrame(195, emptyList(), listOf(200), 15))
    }
}

class ThreadSurgeryTest {
    @Test fun `split thread moves later comments`() {
        var thread = Fixtures.thread()
        thread =
            thread.withComment(
                Comment(
                    CommentId("c2"),
                    thread.id,
                    Fixtures.editor,
                    "second topic",
                    Fixtures.T0 + 10,
                ),
            )
        thread =
            thread.withComment(
                Comment(
                    CommentId("c3"),
                    thread.id,
                    Fixtures.reviewer,
                    "more on second",
                    Fixtures.T0 + 20,
                ),
            )
        val result =
            ThreadSurgery
                .split(
                    thread,
                    CommentId("c2"),
                    ThreadId("split-1"),
                    "Second topic",
                    Fixtures.editor,
                    Fixtures.T0 + 30,
                ).valueOrNull()!!
        assertEquals(1, result.original.comments.size)
        assertEquals(2, result.splitOff.comments.size)
        assertTrue(result.splitOff.comments.all { it.threadId == ThreadId("split-1") })
        assertEquals(ThreadStatus.OPEN, result.splitOff.status)
        assertTrue(
            ThreadSurgery.split(
                thread,
                thread.comments.first().id,
                ThreadId("x"),
                "t",
                Fixtures.editor,
                Fixtures.T0,
            ) is Outcome.Err,
        )
        assertTrue(
            ThreadSurgery.split(
                thread,
                CommentId("missing"),
                ThreadId("x"),
                "t",
                Fixtures.editor,
                Fixtures.T0,
            ) is Outcome.Err,
        )
    }

    @Test fun `merge duplicate threads`() {
        val canonical = Fixtures.thread(id = "main", tags = setOf("audio"))
        val duplicate =
            Fixtures.thread(
                id = "dup",
                kind = CommentKind.BLOCKER,
                tags = setOf("color"),
                priority = Priority.URGENT,
                createdAt = Fixtures.T0 + 100,
            )
        val result =
            ThreadSurgery
                .mergeThreads(canonical, duplicate, Fixtures.T0 + 200)
                .valueOrNull()!!
        assertEquals(2, result.canonical.comments.size)
        assertEquals(setOf("audio", "color"), result.canonical.tags)
        assertEquals(CommentKind.BLOCKER, result.canonical.kind)
        assertEquals(Priority.URGENT, result.canonical.priority)
        assertEquals(ThreadStatus.ARCHIVED, result.archivedDuplicate.status)
        assertTrue(
            ThreadSurgery.mergeThreads(canonical, canonical, Fixtures.T0)
                is Outcome.Err,
        )
    }
}
