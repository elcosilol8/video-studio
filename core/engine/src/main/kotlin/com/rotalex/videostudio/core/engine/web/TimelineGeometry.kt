package com.rotalex.videostudio.core.engine.web

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Timeline geometry (#91): pixel<->frame/track mapping, hit-testing, drag
 *  sessions and marquee selection. The canvas shell feeds pointer events in
 *  pixels; every decision (what was grabbed, where it lands, what snaps)
 *  is computed here and unit-tested without a DOM. */
data class TrackLayout(
    val trackId: String,
    val topPx: Int,
    val heightPx: Int,
) {
    val bottomPx: Int get() = topPx + heightPx

    fun containsY(yPx: Int): Boolean = yPx in topPx until bottomPx
}

object TimelineGeometry {
    const val RULER_HEIGHT_PX = 28
    const val TRACK_HEADER_WIDTH_PX = 160

    fun layoutTracks(tracks: List<Track>): List<TrackLayout> {
        var top = RULER_HEIGHT_PX
        return tracks.map { track ->
            val height = track.heightPx.coerceIn(24, 240)
            TrackLayout(track.id, top, height).also { top += height }
        }
    }

    fun totalHeightPx(layout: List<TrackLayout>): Int = layout.maxOfOrNull { it.bottomPx } ?: RULER_HEIGHT_PX

    fun trackAtY(
        layout: List<TrackLayout>,
        yPx: Int,
    ): TrackLayout? = layout.firstOrNull { it.containsY(yPx) }

    fun clipRect(
        clip: Clip,
        viewport: Viewport,
        track: TrackLayout,
    ): IntArray {
        val x = TRACK_HEADER_WIDTH_PX + viewport.frameToPx(clip.startFrame).toInt()
        val width = max(2, (clip.durationFrames * viewport.pxPerFrame).toInt())
        return intArrayOf(x, track.topPx + 2, width, track.heightPx - 4)
    }

    enum class HitZone { BODY, TRIM_START, TRIM_END, FADE_IN, FADE_OUT, KEYFRAME }

    data class Hit(
        val clipId: String,
        val zone: HitZone,
        val frame: Long,
    )

    /** What a pointer press grabs. Edge zones win over body; topmost track
     *  (first in layout order) wins overlaps. */
    fun hitTest(
        doc: TimelineDocument,
        viewport: Viewport,
        layout: List<TrackLayout>,
        xPx: Int,
        yPx: Int,
        edgePx: Int = 6,
    ): Hit? {
        val track = trackAtY(layout, yPx) ?: return null
        val frame = viewport.pxToFrame((xPx - TRACK_HEADER_WIDTH_PX).toDouble())
        val clip =
            doc
                .clipsOn(track.trackId)
                .firstOrNull { frame in it.startFrame until it.endFrame } ?: return null
        val rect = clipRect(clip, viewport, track)
        val zone =
            when {
                xPx - rect[0] <= edgePx -> HitZone.TRIM_START
                rect[0] + rect[2] - xPx <= edgePx -> HitZone.TRIM_END
                else -> HitZone.BODY
            }
        return Hit(clip.id, zone, frame)
    }

    fun playheadXPx(
        viewport: Viewport,
        playheadFrame: Long,
    ): Int = TRACK_HEADER_WIDTH_PX + viewport.frameToPx(playheadFrame).toInt()

    fun rulerTicks(
        viewport: Viewport,
        fps: Int,
    ): List<Pair<Long, String>> {
        // Choose a tick step so labels are at least ~80px apart.
        val stepsSeconds = listOf(1, 2, 5, 10, 15, 30, 60, 120, 300)
        val stepFrames =
            stepsSeconds
                .map { it.toLong() * fps }
                .firstOrNull { it * viewport.pxPerFrame >= 80 }
                ?: (300L * fps)
        val first = (viewport.scrollFrame / stepFrames) * stepFrames
        val ticks = mutableListOf<Pair<Long, String>>()
        var frame = first
        while (frame <= viewport.endFrame) {
            ticks += frame to timecode(frame, fps)
            frame += stepFrames
        }
        return ticks
    }

    fun timecode(
        frame: Long,
        fps: Int,
    ): String {
        val totalSeconds = if (fps > 0) frame / fps else 0
        val ff = if (fps > 0) frame % fps else 0
        val mm = totalSeconds / 60
        val ss = totalSeconds % 60
        return "%02d:%02d:%02d".format(mm, ss, ff)
    }

    fun parseTimecode(
        text: String,
        fps: Int,
    ): Long? {
        val parts = text.trim().split(":").map { it.toLongOrNull() ?: return null }
        return when (parts.size) {
            2 -> (parts[0] * 60 + parts[1]) * fps
            3 -> ((parts[0] * 60 + parts[1]) * 60 + parts[2]) * fps
            4 -> (((parts[0] * 60 + parts[1]) * 60 + parts[2]) * fps) + parts[3]
            else -> null
        }
    }

    /** Marquee (rubber-band) selection over a pixel rectangle. */
    fun marqueeSelect(
        doc: TimelineDocument,
        viewport: Viewport,
        layout: List<TrackLayout>,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
    ): Set<String> {
        val left = min(x0, x1)
        val right = max(x0, x1)
        val top = min(y0, y1)
        val bottom = max(y0, y1)
        val fromFrame = viewport.pxToFrame((left - TRACK_HEADER_WIDTH_PX).toDouble())
        val toFrame = viewport.pxToFrame((right - TRACK_HEADER_WIDTH_PX).toDouble())
        val trackIds =
            layout
                .filter { it.bottomPx > top && it.topPx < bottom }
                .map { it.trackId }
                .toSet()
        return doc.clips
            .filter { clip ->
                clip.trackId in trackIds &&
                    clip.startFrame < toFrame &&
                    clip.endFrame > fromFrame
            }.map { it.id }
            .toSet()
    }

    /** Snap candidates near a frame: playhead, clip edges, markers, beats. */
    fun snapCandidates(
        doc: TimelineDocument,
        playheadFrame: Long,
        excludeClipIds: Set<String> = emptySet(),
        extraFrames: List<Long> = emptyList(),
    ): List<Long> {
        val candidates = sortedSetOf(playheadFrame, 0L)
        for (clip in doc.clips) {
            if (clip.id in excludeClipIds) continue
            candidates += clip.startFrame
            candidates += clip.endFrame
        }
        doc.markers.forEach { candidates += it.frame }
        doc.inFrame?.let { candidates += it }
        doc.outFrame?.let { candidates += it }
        candidates += extraFrames
        return candidates.toList()
    }

    fun snap(
        frame: Long,
        candidates: List<Long>,
        thresholdFrames: Long,
    ): Long {
        if (thresholdFrames <= 0) return frame
        val nearest = candidates.minByOrNull { abs(it - frame) } ?: return frame
        return if (abs(nearest - frame) <= thresholdFrames) nearest else frame
    }
}

data class DragSession(
    val clipId: String,
    val zone: TimelineGeometry.HitZone,
    val startFrame: Long,
    val originalStart: Long,
    val originalEnd: Long,
    val originalTrackId: String,
    val groupClipIds: Set<String> = emptySet(),
) {
    /** Preview position for a pointer frame; commit applies TimelineOps. */
    fun previewFrame(
        pointerFrame: Long,
        snapCandidates: List<Long>,
        snapThresholdFrames: Long,
    ): Long {
        val delta = pointerFrame - startFrame
        val raw =
            when (zone) {
                TimelineGeometry.HitZone.BODY -> max(0, originalStart + delta)
                TimelineGeometry.HitZone.TRIM_START ->
                    (originalStart + delta).coerceIn(0, originalEnd - 1)
                TimelineGeometry.HitZone.TRIM_END -> max(originalStart + 1, originalEnd + delta)
                else -> pointerFrame
            }
        return TimelineGeometry.snap(raw, snapCandidates, snapThresholdFrames)
    }

    fun commit(
        doc: TimelineDocument,
        pointerFrame: Long,
        targetTrackId: String?,
        snapCandidates: List<Long>,
        snapThresholdFrames: Long,
    ): EditResult {
        val frame = previewFrame(pointerFrame, snapCandidates, snapThresholdFrames)
        return when (zone) {
            TimelineGeometry.HitZone.BODY ->
                TimelineOps.moveClip(doc, clipId, frame, targetTrackId)
            TimelineGeometry.HitZone.TRIM_START ->
                TimelineOps.trimClip(doc, clipId, TimelineOps.Edge.START, frame)
            TimelineGeometry.HitZone.TRIM_END ->
                TimelineOps.trimClip(doc, clipId, TimelineOps.Edge.END, frame)
            else -> EditResult.reject(doc, "zone not draggable")
        }
    }
}

object WaveformGeometry {
    /** Peak columns for a clip's visible waveform at a pixel width. */
    fun columns(
        peaks: FloatArray,
        clip: Clip,
        widthPx: Int,
    ): FloatArray {
        if (peaks.isEmpty() || widthPx <= 0) return FloatArray(0)
        val out = FloatArray(widthPx)
        for (x in 0 until widthPx) {
            val from = (x.toLong() * peaks.size / widthPx).toInt()
            val to = max(from + 1, ((x + 1).toLong() * peaks.size / widthPx).toInt())
            var peak = 0f
            for (i in from until min(to, peaks.size)) peak = max(peak, abs(peaks[i]))
            out[x] = peak.coerceIn(0f, 1f)
        }
        return out
    }

    fun thumbnailFrames(
        clip: Clip,
        widthPx: Int,
        thumbWidthPx: Int = 90,
    ): List<Long> {
        val count = max(1, widthPx / thumbWidthPx)
        return (0 until count).map { i ->
            clip.sourceInFrame + clip.durationFrames * i / count
        }
    }
}
