package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TimelineGeometryTest {
    private val doc = sampleDocument()
    private val viewport = Viewport(pxPerFrame = 2.0, scrollFrame = 0, widthPx = 1200)
    private val layout = TimelineGeometry.layoutTracks(doc.tracks)

    @Test fun trackLayout() {
        assertEquals(3, layout.size)
        assertEquals(TimelineGeometry.RULER_HEIGHT_PX, layout[0].topPx)
        assertEquals(layout[0].bottomPx, layout[1].topPx)
        assertEquals(layout.last().bottomPx, TimelineGeometry.totalHeightPx(layout))
        assertEquals(
            "trk_text",
            TimelineGeometry.trackAtY(layout, layout[0].topPx + 1)?.trackId,
        )
        assertNull(TimelineGeometry.trackAtY(layout, 0))
    }

    @Test fun hitTesting() {
        val videoLayout = layout.first { it.trackId == "trk_video" }
        val y = videoLayout.topPx + videoLayout.heightPx / 2
        // clip_a spans frames 0..90 -> x 160..340 at 2px/frame
        val body = TimelineGeometry.hitTest(doc, viewport, layout, 250, y)
        assertEquals("clip_a", body?.clipId)
        assertEquals(TimelineGeometry.HitZone.BODY, body?.zone)
        val trimStart = TimelineGeometry.hitTest(doc, viewport, layout, 162, y)
        assertEquals(TimelineGeometry.HitZone.TRIM_START, trimStart?.zone)
        val trimEnd = TimelineGeometry.hitTest(doc, viewport, layout, 338, y)
        assertEquals(TimelineGeometry.HitZone.TRIM_END, trimEnd?.zone)
        assertNull(TimelineGeometry.hitTest(doc, viewport, layout, 5000, y))
    }

    @Test fun rulerAndTimecode() {
        val ticks = TimelineGeometry.rulerTicks(viewport, fps = 30)
        assertTrue(ticks.isNotEmpty())
        assertEquals("00:00:00", ticks.first().second)
        assertEquals("01:05:15", TimelineGeometry.timecode(65 * 30 + 15, 30))
        assertEquals(65L * 30, TimelineGeometry.parseTimecode("01:05", 30))
        assertEquals(65L * 30 + 15, TimelineGeometry.parseTimecode("00:01:05:15", 30))
        assertNull(TimelineGeometry.parseTimecode("abc", 30))
    }

    @Test fun marqueeAndSnap() {
        val selected =
            TimelineGeometry.marqueeSelect(
                doc,
                viewport,
                layout,
                x0 = 160,
                y0 = layout[0].topPx,
                x1 = 340,
                y1 = layout[1].bottomPx,
            )
        assertTrue("clip_a" in selected)
        assertTrue("clip_title" in selected)
        assertFalse("clip_c" in selected)
        val candidates =
            TimelineGeometry.snapCandidates(
                doc,
                playheadFrame = 45,
                excludeClipIds = setOf("clip_a"),
            )
        assertTrue(90L in candidates) // clip_b start / marker
        assertEquals(90, TimelineGeometry.snap(88, candidates, 5))
        assertEquals(82, TimelineGeometry.snap(82, candidates, 5))
        assertEquals(88, TimelineGeometry.snap(88, candidates, 0))
    }

    @Test fun dragCommit() {
        val clip = doc.clip("clip_title")!!
        val drag =
            DragSession(
                clip.id,
                TimelineGeometry.HitZone.BODY,
                startFrame = 30,
                originalStart = clip.startFrame,
                originalEnd = clip.endFrame,
                originalTrackId = clip.trackId,
            )
        assertEquals(115, drag.previewFrame(130, emptyList(), 0))
        val result =
            drag.commit(
                doc,
                pointerFrame = 130,
                targetTrackId = null,
                snapCandidates = listOf(120),
                snapThresholdFrames = 10,
            )
        assertTrue(result.applied)
        assertEquals(120, result.document.clip("clip_title")!!.startFrame)
        val trim =
            DragSession(
                "clip_a",
                TimelineGeometry.HitZone.TRIM_END,
                startFrame = 90,
                originalStart = 0,
                originalEnd = 90,
                originalTrackId = "trk_video",
            )
        val trimmed = trim.commit(doc, 60, null, emptyList(), 0)
        assertTrue(trimmed.applied)
        assertEquals(60, trimmed.document.clip("clip_a")!!.durationFrames)
    }

    @Test fun waveformAndThumbs() {
        val peaks = FloatArray(100) { if (it == 50) 1f else 0.1f }
        val columns = WaveformGeometry.columns(peaks, doc.clip("clip_a")!!, 10)
        assertEquals(10, columns.size)
        assertEquals(1f, columns.max())
        val thumbs = WaveformGeometry.thumbnailFrames(doc.clip("clip_b")!!, 360)
        assertEquals(4, thumbs.size)
        assertEquals(thumbs.sorted(), thumbs)
    }
}
