package com.rotalex.videostudio.core.engine.engine2.invalidate

import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InvalidationTest {
    private fun graph(): InvalidationGraph {
        val graph = InvalidationGraph()
        graph.addNode(InvalidationNode("asset", NodeKind.ASSET, FrameRange(0, 600)))
        graph.addNode(InvalidationNode("layer", NodeKind.LAYER, FrameRange(0, 600)))
        graph.addNode(InvalidationNode("scene", NodeKind.SCENE, FrameRange(0, 1800)))
        graph.addNode(InvalidationNode("output", NodeKind.OUTPUT, FrameRange(0, 1800)))
        graph.addEdge(InvalidationEdge("asset", "layer"))
        graph.addEdge(InvalidationEdge("layer", "scene", frameOffset = 300))
        graph.addEdge(InvalidationEdge("scene", "output"))
        return graph
    }

    @Test
    fun propagationWithOffset() {
        val dirty = graph().propagate(mapOf("asset" to listOf(FrameRange(60, 120)))).valueOrNull()!!
        assertEquals(listOf(FrameRange(60, 120)), dirty.rangesFor("layer"))
        assertEquals(listOf(FrameRange(360, 420)), dirty.rangesFor("scene"))
        assertEquals(listOf(FrameRange(360, 420)), dirty.rangesFor("output"))
        assertEquals(60L, dirty.dirtyFrames("output"))
    }

    @Test
    fun propagationClipsToNodeRange() {
        val dirty = graph().propagate(mapOf("asset" to listOf(FrameRange(550, 900)))).valueOrNull()!!
        assertEquals(listOf(FrameRange(550, 600)), dirty.rangesFor("layer"))
        assertEquals(listOf(FrameRange(850, 900)), dirty.rangesFor("scene"))
    }

    @Test
    fun cycleRejected() {
        val graph = graph()
        assertFalse(graph.addEdge(InvalidationEdge("output", "asset")).isOk)
        assertFalse(graph.addEdge(InvalidationEdge("asset", "missing")).isOk)
    }

    @Test
    fun timeScaleSpreadsDirtiness() {
        val graph = InvalidationGraph()
        graph.addNode(InvalidationNode("src", NodeKind.ASSET, FrameRange(0, 300)))
        graph.addNode(InvalidationNode("slowmo", NodeKind.LAYER, FrameRange(0, 600)))
        // Half-speed layer: 1 source frame covers 2 output frames.
        graph.addEdge(InvalidationEdge("src", "slowmo", timeScaleNum = 2, timeScaleDen = 1))
        val dirty = graph.propagate(mapOf("src" to listOf(FrameRange(10, 20)))).valueOrNull()!!
        assertEquals(listOf(FrameRange(20, 40)), dirty.rangesFor("slowmo"))
    }

    @Test
    fun diamondCoalesces() {
        val graph = InvalidationGraph()
        graph.addNode(InvalidationNode("a", NodeKind.ASSET, FrameRange(0, 100)))
        graph.addNode(InvalidationNode("b", NodeKind.LAYER, FrameRange(0, 100)))
        graph.addNode(InvalidationNode("c", NodeKind.LAYER, FrameRange(0, 100)))
        graph.addNode(InvalidationNode("d", NodeKind.SCENE, FrameRange(0, 100)))
        graph.addEdge(InvalidationEdge("a", "b"))
        graph.addEdge(InvalidationEdge("a", "c"))
        graph.addEdge(InvalidationEdge("b", "d"))
        graph.addEdge(InvalidationEdge("c", "d"))
        val dirty = graph.propagate(mapOf("a" to listOf(FrameRange(10, 20)))).valueOrNull()!!
        assertEquals(listOf(FrameRange(10, 20)), dirty.rangesFor("d"))
        assertEquals(listOf("a", "b", "c", "d"), graph.topologicalOrder().sorted())
        assertEquals(setOf("b", "c", "d"), graph.dependentsOf("a"))
    }

    @Test
    fun chunkInvalidationPlan() {
        val chunks = (0 until 10).map { FrameRange(it * 60L, it * 60L + 60) }
        val plan = ChunkInvalidation.plan(chunks, listOf(FrameRange(100, 200)))
        // Chunks 1 (60-120), 2 (120-180), 3 (180-240) overlap.
        assertEquals(3, plan.rerender.size)
        assertEquals(7, plan.reuse.size)
        assertEquals(0.7, plan.reuseFraction, 1e-9)
    }

    @Test
    fun editOpsDirtyRanges() {
        val timeline =
            TimelineModel(
                listOf(
                    ClipPlacement("c1", "v1", 0, 0, 300),
                    ClipPlacement("c2", "v1", 300, 0, 300),
                    ClipPlacement("c3", "v1", 600, 0, 300),
                ),
            )
        assertEquals(900L, timeline.durationFrames())
        // Split changes no pixels.
        assertTrue(EditOp.SplitClip("c2", 450).dirtyRanges(timeline).isEmpty())
        // Ripple delete dirties everything after.
        assertEquals(
            listOf(FrameRange(300, 900)),
            EditOp.RippleDelete("c2").dirtyRanges(timeline),
        )
        // Trim shorter dirties the tail.
        assertEquals(
            listOf(FrameRange(200, 300)),
            EditOp.TrimClip("c1", 200).dirtyRanges(timeline),
        )
        val afterSplit = EditPlanner.apply(timeline, EditOp.SplitClip("c2", 450))!!
        assertEquals(4, afterSplit.allClips().size)
        val afterRipple = EditPlanner.apply(timeline, EditOp.RippleDelete("c2"))!!
        assertEquals(600L, afterRipple.durationFrames())
        assertEquals(300L, afterRipple.clipAt("v1", 350)?.outputStart)
    }

    @Test
    fun timelineValidationAndGaps() {
        val overlapping =
            TimelineModel(
                listOf(
                    ClipPlacement("c1", "v1", 0, 0, 300),
                    ClipPlacement("c2", "v1", 200, 0, 300),
                ),
            )
        assertTrue(overlapping.validate().isNotEmpty())
        val gapped =
            TimelineModel(
                listOf(
                    ClipPlacement("c1", "v1", 0, 0, 300),
                    ClipPlacement("c2", "v1", 400, 0, 300),
                ),
            )
        assertEquals(listOf(FrameRange(300, 400)), gapped.gaps("v1"))
        assertEquals(null, gapped.clipAt("v1", 350))
    }
}
