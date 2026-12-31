package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CollabOpsTest {
    private val doc = sampleDocument()

    @Test fun applyOps() {
        val moved =
            CollabOps.apply(
                doc,
                CollabOp.MoveClip(
                    "o1",
                    "ana",
                    0,
                    1,
                    "clip_title",
                    200,
                    null,
                ),
            )
        assertTrue(moved.applied)
        assertEquals(200, moved.document.clip("clip_title")!!.startFrame)
        val renamed =
            CollabOps.apply(
                doc,
                CollabOp.RenameClip(
                    "o2",
                    "ana",
                    0,
                    1,
                    "clip_a",
                    "Apertura",
                ),
            )
        assertEquals("Apertura", renamed.document.clip("clip_a")!!.name)
        val property =
            CollabOps.apply(
                doc,
                CollabOp.SetProperty(
                    "o3",
                    "ana",
                    0,
                    1,
                    "clip_a",
                    "opacity",
                    40.0,
                ),
            )
        assertEquals(0.4, property.document.clip("clip_a")!!.opacity, 0.001)
        assertFalse(
            CollabOps
                .apply(
                    doc,
                    CollabOp.SetProperty(
                        "o4",
                        "ana",
                        0,
                        1,
                        "clip_a",
                        "nope",
                        1.0,
                    ),
                ).applied,
        )
        assertFalse(
            CollabOps
                .apply(
                    doc,
                    CollabOp.RemoveClip(
                        "o5",
                        "ana",
                        0,
                        1,
                        "missing",
                    ),
                ).applied,
        )
    }

    @Test fun conflictRules() {
        val moveA = CollabOp.MoveClip("o1", "ana", 100, 1, "clip_a", 400, null)
        val moveB = CollabOp.MoveClip("o2", "beto", 200, 1, "clip_a", 500, null)
        val opacity = CollabOp.SetProperty("o3", "beto", 200, 1, "clip_a", "opacity", 50.0)
        val scale = CollabOp.SetProperty("o4", "ana", 100, 1, "clip_a", "scale", 120.0)
        val otherClip = CollabOp.MoveClip("o5", "beto", 200, 1, "clip_title", 400, null)
        assertTrue(CollabOps.conflicts(moveA, moveB))
        assertFalse(CollabOps.conflicts(moveA, opacity))
        assertFalse(CollabOps.conflicts(opacity, scale))
        assertTrue(
            CollabOps.conflicts(
                opacity,
                CollabOp.SetProperty("o6", "ana", 0, 1, "clip_a", "opacity", 10.0),
            ),
        )
        assertFalse(CollabOps.conflicts(moveA, otherClip))
        assertEquals(moveB, CollabOps.winner(moveA, moveB))
    }

    @Test fun mergeNonConflicting() {
        val local = listOf(CollabOp.MoveClip("l1", "ana", 100, 1, "clip_title", 200, null))
        val remote =
            listOf(
                CollabOp.SetProperty(
                    "r1",
                    "beto",
                    100,
                    1,
                    "clip_a",
                    "opacity",
                    50.0,
                ),
            )
        val merged = CollabOps.merge(doc, local, remote)
        assertEquals(2, merged.applied.size)
        assertTrue(merged.dropped.isEmpty())
        assertEquals(200, merged.document.clip("clip_title")!!.startFrame)
        assertEquals(0.5, merged.document.clip("clip_a")!!.opacity, 0.001)
    }

    @Test fun mergeConflictingGeometry() {
        val local = listOf(CollabOp.MoveClip("l1", "ana", 100, 1, "clip_title", 200, null))
        val remote = listOf(CollabOp.MoveClip("r1", "beto", 200, 1, "clip_title", 150, null))
        val merged = CollabOps.merge(doc, local, remote)
        assertEquals(1, merged.applied.size)
        assertEquals(1, merged.dropped.size)
        assertEquals(150, merged.document.clip("clip_title")!!.startFrame)
    }

    @Test fun versionVectors() {
        val a = VersionVector()
        a.increment("ana")
        a.increment("ana")
        val b = VersionVector()
        b.increment("beto")
        assertTrue(a.concurrentWith(b))
        assertFalse(a.dominates(b))
        a.merge(b)
        assertTrue(a.dominates(b))
        assertEquals(2, a.get("ana"))
        assertEquals(1, a.get("beto"))
        assertEquals(0, a.get("nadie"))
    }

    @Test fun opLogDedupAndCapacity() {
        val log = OpLog(capacity = 3)
        val op = CollabOp.RenameClip("o1", "ana", 0, 1, "clip_a", "X")
        assertTrue(log.append(op))
        assertFalse(log.append(op))
        repeat(3) { i ->
            log.append(CollabOp.RenameClip("o${i + 2}", "ana", 0, 2, "clip_a", "Y$i"))
        }
        assertEquals(3, log.size())
        assertEquals(3, log.since(2).size)
        assertEquals(3, log.byActor("ana").size)
    }
}
