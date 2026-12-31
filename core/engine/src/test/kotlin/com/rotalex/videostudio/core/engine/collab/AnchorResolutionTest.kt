package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AnchorResolutionTest {
    private val anchor = Anchor.RangeAnchor(FrameRange(100, 160))

    @Test fun `insert before shifts, after keeps, inside expands`() {
        val before = AnchorRemapper.remap(anchor, TimelineEdit.InsertFrames(50, 25))
        assertEquals(FrameRange(125, 185), before.anchor.range)
        assertEquals(1000, before.confidencePermille)

        val after = AnchorRemapper.remap(anchor, TimelineEdit.InsertFrames(200, 25))
        assertEquals(FrameRange(100, 160), after.anchor.range)

        val inside = AnchorRemapper.remap(anchor, TimelineEdit.InsertFrames(130, 10))
        assertEquals(FrameRange(100, 170), inside.anchor.range)
        assertEquals(900, inside.confidencePermille)
    }

    @Test fun `delete before shifts left, covering orphans, partial shrinks`() {
        val before = AnchorRemapper.remap(anchor, TimelineEdit.DeleteFrames(FrameRange(0, 49)))
        assertEquals(FrameRange(50, 110), before.anchor.range)

        val covering = AnchorRemapper.remap(anchor, TimelineEdit.DeleteFrames(FrameRange(90, 200)))
        assertTrue(covering.orphaned)
        assertEquals(0, covering.confidencePermille)

        val partial = AnchorRemapper.remap(anchor, TimelineEdit.DeleteFrames(FrameRange(100, 129)))
        assertFalse(partial.orphaned)
        assertEquals(FrameRange(100, 130), partial.anchor.range)
        assertTrue(partial.confidencePermille in 1..999)
    }

    @Test fun `orphan policies`() {
        val edit = TimelineEdit.DeleteFrames(FrameRange(0, 500))
        val keep = AnchorRemapper.remap(anchor, edit, OrphanPolicy.KEEP_ORIGINAL)
        assertEquals(anchor, keep.anchor)
        val demote = AnchorRemapper.remap(anchor, edit, OrphanPolicy.DEMOTE_TO_GLOBAL)
        assertEquals(Anchor.GlobalAnchor, demote.anchor)
        val clamped = AnchorRemapper.clampOrphan(anchor, timelineFrames = 120)
        assertEquals(FrameRange(100, 119), clamped.range)
    }

    @Test fun `move range follows contained anchor`() {
        val moved = AnchorRemapper.remap(anchor, TimelineEdit.MoveRange(FrameRange(90, 200), 500))
        assertEquals(FrameRange(510, 570), moved.anchor.range)
        // Untouched material after the moved block ripples.
        val other = Anchor.RangeAnchor(FrameRange(300, 320))
        val rippled = AnchorRemapper.remap(other, TimelineEdit.MoveRange(FrameRange(90, 200), 500))
        assertEquals(FrameRange(189, 209), rippled.anchor.range)
    }

    @Test fun `retime scales contained range and shifts later`() {
        val slowMo = TimelineEdit.RetimeRange(FrameRange(0, 999), speedNumerator = 1, speedDenominator = 2)
        assertEquals(2000L, slowMo.newLength)
        val inside = AnchorRemapper.remap(anchor, slowMo)
        assertEquals(FrameRange(200, 321), inside.anchor.range)
        val later = Anchor.RangeAnchor(FrameRange(1500, 1510))
        val shifted =
            AnchorRemapper.remap(
                later,
                TimelineEdit.RetimeRange(FrameRange(0, 999), 2, 1), // 2x speed, half length
            )
        assertEquals(FrameRange(1000, 1010), shifted.anchor.range)
    }

    @Test fun `clip trim follows source moment or orphans`() {
        val clipAnchor = Anchor.ClipAnchor("clip-1", FrameRange(100, 199), sourceOffsetFrames = 50)
        val trim = TimelineEdit.TrimClip("clip-1", FrameRange(100, 199), FrameRange(120, 199))
        val followed = AnchorRemapper.remap(clipAnchor, trim)
        assertFalse(followed.orphaned)
        assertTrue(150L in followed.anchor.range!!)

        val trimmedOut = Anchor.ClipAnchor("clip-1", FrameRange(100, 199), sourceOffsetFrames = 5)
        val orphaned = AnchorRemapper.remap(trimmedOut, trim)
        assertTrue(orphaned.orphaned)

        val removed = AnchorRemapper.remap(clipAnchor, TimelineEdit.RemoveClip("clip-1"))
        assertTrue(removed.orphaned)
        val otherClip = AnchorRemapper.remap(clipAnchor, TimelineEdit.RemoveClip("clip-2"))
        assertFalse(otherClip.orphaned)
    }

    @Test fun `element removal orphans only that element`() {
        val element = Anchor.ElementAnchor("title-1", FrameRange(0, 90))
        assertTrue(AnchorRemapper.remap(element, TimelineEdit.RemoveElement("title-1")).orphaned)
        assertFalse(AnchorRemapper.remap(element, TimelineEdit.RemoveElement("logo")).orphaned)
    }

    @Test fun `remapAll compounds confidence and stops at orphan`() {
        val edits =
            listOf(
                TimelineEdit.InsertFrames(0, 10),
                TimelineEdit.InsertFrames(140, 10), // inside after first shift
            )
        val result = AnchorRemapper.remapAll(anchor, edits)
        assertEquals(FrameRange(110, 180), result.anchor.range)
        assertEquals(900, result.confidencePermille)

        val doomed =
            AnchorRemapper.remapAll(
                anchor,
                listOf(
                    TimelineEdit.DeleteFrames(FrameRange(0, 500)),
                    TimelineEdit.InsertFrames(0, 10),
                ),
            )
        assertTrue(doomed.orphaned)
    }

    @Test fun `batch remap reports moved orphaned unchanged`() {
        val threads =
            listOf(
                Fixtures.thread(id = "a", anchor = Anchor.RangeAnchor(FrameRange(100, 160))),
                Fixtures.thread(id = "b", anchor = Anchor.RangeAnchor(FrameRange(10, 20))),
                Fixtures.thread(id = "c", anchor = Anchor.GlobalAnchor),
                Fixtures.thread(
                    id = "d",
                    status = ThreadStatus.ARCHIVED,
                    anchor = Anchor.RangeAnchor(FrameRange(100, 160)),
                ),
            )
        val report =
            AnchorRemapper.remapThreads(
                threads,
                listOf(TimelineEdit.DeleteFrames(FrameRange(0, 49))),
                timelineFrames = 1000,
            )
        assertEquals(1, report.moved)
        assertEquals(1, report.orphaned)
        assertEquals(2, report.unchanged)
        val movedThread = report.threads.first { it.id == ThreadId("a") }
        assertEquals(FrameRange(50, 110), movedThread.anchor.range)
        assertTrue(report.threads.first { it.id == ThreadId("b") }.orphaned)
    }

    @Test fun `global anchor never moves`() {
        val result =
            AnchorRemapper.remap(
                Anchor.GlobalAnchor,
                TimelineEdit.DeleteFrames(FrameRange(0, 9999)),
            )
        assertFalse(result.orphaned)
        assertEquals(Anchor.GlobalAnchor, result.anchor)
    }

    @Test fun `drift comparison`() {
        val before = listOf(Fixtures.thread(id = "a"), Fixtures.thread(id = "b"))
        val after =
            listOf(
                before[0].withAnchor(Anchor.RangeAnchor(FrameRange(150, 210)), false),
                before[1],
            )
        val drift = AnchorDrift.compare(before, after)
        assertEquals(1, drift.size)
        assertEquals(50L, drift.first().frameDelta)
    }
}
