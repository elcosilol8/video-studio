package com.rotalex.videostudio.core.engine.web

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Beat grid, audio ducking automation, cover/thumbnail designer model (#91). */
object BeatGrid {
    data class Beat(
        val frame: Long,
        val strength: Double,
        val isDownbeat: Boolean,
    )

    /** Builds a beat grid from BPM + offset; the editor snaps cuts to it. */
    fun grid(
        bpm: Double,
        offsetFrames: Long,
        durationFrames: Long,
        fps: Int,
        beatsPerBar: Int = 4,
    ): List<Beat> {
        require(bpm in 30.0..300.0 && fps > 0)
        val framesPerBeat = 60.0 * fps / bpm
        val beats = mutableListOf<Beat>()
        var index = 0
        while (true) {
            val frame = offsetFrames + (index * framesPerBeat).toLong()
            if (frame > durationFrames) break
            if (frame >= 0) {
                beats +=
                    Beat(
                        frame,
                        if (index % beatsPerBar == 0) 1.0 else 0.6,
                        index % beatsPerBar == 0,
                    )
            }
            index++
        }
        return beats
    }

    fun nearestBeat(
        beats: List<Beat>,
        frame: Long,
    ): Beat? = beats.minByOrNull { abs(it.frame - frame) }

    fun snapToBeat(
        beats: List<Beat>,
        frame: Long,
        thresholdFrames: Long,
    ): Long {
        val beat = nearestBeat(beats, frame) ?: return frame
        return if (abs(beat.frame - frame) <= thresholdFrames) beat.frame else frame
    }

    /** Estimates BPM from onset times (median inter-onset interval). */
    fun estimateBpm(onsetMs: List<Long>): Double? {
        if (onsetMs.size < 4) return null
        val intervals =
            onsetMs
                .sorted()
                .zipWithNext { a, b -> b - a }
                .filter { it in 200..2000 }
                .sorted()
        if (intervals.isEmpty()) return null
        val median = intervals[intervals.size / 2]
        var bpm = 60_000.0 / median
        while (bpm < 70) bpm *= 2
        while (bpm > 180) bpm /= 2
        return bpm
    }

    /** Onset detection on an energy envelope: local maxima above adaptive threshold. */
    fun detectOnsets(
        energy: FloatArray,
        sampleRate: Int,
        hopSamples: Int = 512,
        thresholdFactor: Double = 1.5,
    ): List<Long> {
        if (energy.size < 3) return emptyList()
        val onsets = mutableListOf<Long>()
        var lastOnsetIndex = -10
        for (i in 1 until energy.lastIndex) {
            val window = energy.slice(max(0, i - 10)..min(energy.lastIndex, i + 10))
            val mean = window.average()
            if (energy[i] > mean * thresholdFactor &&
                energy[i] >= energy[i - 1] &&
                energy[i] >= energy[i + 1] &&
                i - lastOnsetIndex > 5
            ) {
                onsets += i.toLong() * hopSamples * 1000 / sampleRate
                lastOnsetIndex = i
            }
        }
        return onsets
    }
}

object Ducking {
    data class Segment(
        val startFrame: Long,
        val endFrame: Long,
        val gainDb: Double,
    )

    /** Music gain automation: dip under voice clips with attack/release ramps. */
    fun automation(
        voiceClips: List<Clip>,
        durationFrames: Long,
        duckDb: Double = -9.0,
        attackFrames: Long = 6,
        releaseFrames: Long = 12,
    ): List<Segment> {
        if (voiceClips.isEmpty()) return listOf(Segment(0, durationFrames, 0.0))
        val intervals =
            voiceClips
                .map {
                    max(0, it.startFrame - attackFrames) to min(durationFrames, it.endFrame + releaseFrames)
                }.sortedBy { it.first }
        val merged = mutableListOf<Pair<Long, Long>>()
        for (interval in intervals) {
            val last = merged.lastOrNull()
            if (last != null && interval.first <= last.second) {
                merged[merged.lastIndex] = last.first to max(last.second, interval.second)
            } else {
                merged += interval
            }
        }
        val segments = mutableListOf<Segment>()
        var cursor = 0L
        for ((start, end) in merged) {
            if (start > cursor) segments += Segment(cursor, start, 0.0)
            segments += Segment(start, end, duckDb)
            cursor = end
        }
        if (cursor < durationFrames) segments += Segment(cursor, durationFrames, 0.0)
        return segments
    }

    fun gainAt(
        segments: List<Segment>,
        frame: Long,
    ): Double = segments.firstOrNull { frame in it.startFrame until it.endFrame }?.gainDb ?: 0.0

    fun toKeyframes(
        segments: List<Segment>,
        fps: Int,
    ): List<Keyframe> {
        val keyframes = mutableListOf<Keyframe>()
        for (segment in segments) {
            keyframes += Keyframe(segment.startFrame, segment.gainDb, Easing.EASE_IN_OUT)
            keyframes +=
                Keyframe(
                    max(segment.startFrame, segment.endFrame - 1),
                    segment.gainDb,
                    Easing.EASE_IN_OUT,
                )
        }
        return keyframes.distinctBy { it.frame }.sortedBy { it.frame }
    }
}

data class CoverDesign(
    val title: String,
    val subtitle: String = "",
    val templateId: String = "bold-title",
    val backgroundAssetId: String? = null,
    val backgroundColor: String = "#0A1128",
    val titleColor: String = "#FFFFFF",
    val accentColor: String = "#FFC300",
    val fontId: String = "anton",
    val titleSizePx: Int = 120,
    val align: String = "center",
    val showSafeGrid: Boolean = true,
    val frameAtMs: Long = 0,
) {
    fun validate(): List<String> {
        val issues = mutableListOf<String>()
        if (title.isBlank()) issues += "title is empty"
        if (title.length > 80) issues += "title too long for a cover"
        if (subtitle.length > 120) issues += "subtitle too long"
        if (titleSizePx !in 32..240) issues += "title size out of range"
        val bg = Rgba.parse(backgroundColor)
        val fg = Rgba.parse(titleColor)
        if (bg == null || fg == null) {
            issues += "invalid color"
        } else if (!fg.meetsWcag(bg, largeText = true)) {
            issues += "title contrast below WCAG AA large"
        }
        if (FontCatalog.font(fontId) == null) issues += "unknown font"
        return issues
    }

    /** Title lines wrapped for a 1080-wide cover, max 3 lines. */
    fun titleLines(maxChars: Int = 14): List<String> = Captions.wrap(title.uppercase(), maxChars).take(3)

    fun gridCrop(
        width: Int = 1080,
        height: Int = 1920,
    ): IntArray {
        // Profile grid shows 3:4 center crop of the 9:16 cover.
        val cropHeight = width * 4 / 3
        val y = max(0, (height - cropHeight) / 2)
        return intArrayOf(0, y, width, min(cropHeight, height))
    }

    fun titleInsideGridCrop(
        width: Int = 1080,
        height: Int = 1920,
    ): Boolean {
        val crop = gridCrop(width, height)
        val titleBlockHeight = titleLines().size * titleSizePx
        val titleTop = (height - titleBlockHeight) / 2
        return titleTop >= crop[1] && titleTop + titleBlockHeight <= crop[1] + crop[3]
    }

    companion object {
        val TEMPLATES =
            listOf(
                "bold-title",
                "neon-night",
                "poster",
                "minimal",
                "split-face",
                "big-number",
                "quote",
                "before-after",
            )
    }
}

object SceneDetection {
    /** Cut points from frame-difference scores above an adaptive threshold. */
    fun cuts(
        scores: DoubleArray,
        fps: Int,
        minSceneFrames: Long = 15,
        thresholdFactor: Double = 3.0,
    ): List<Long> {
        if (scores.isEmpty()) return emptyList()
        val mean = scores.average()
        val threshold = max(0.25, mean * thresholdFactor)
        val cuts = mutableListOf<Long>()
        var lastCut = -minSceneFrames
        for (i in scores.indices) {
            if (scores[i] >= threshold && i - lastCut >= minSceneFrames) {
                cuts += i.toLong()
                lastCut = i.toLong()
            }
        }
        return cuts
    }

    fun scenes(
        cuts: List<Long>,
        durationFrames: Long,
    ): List<Pair<Long, Long>> {
        val boundaries =
            listOf(0L) + cuts.filter { it in 1 until durationFrames } +
                listOf(durationFrames)
        return boundaries.zipWithNext { a, b -> a to b }.filter { it.second > it.first }
    }

    /** Picks the sharpest frame (max score) inside each scene as its thumbnail. */
    fun thumbnails(
        scores: DoubleArray,
        scenes: List<Pair<Long, Long>>,
    ): List<Long> =
        scenes.map { (start, end) ->
            var best = start
            var bestScore = -1.0
            for (frame in start until min(end, scores.size.toLong())) {
                if (scores[frame.toInt()] > bestScore) {
                    bestScore = scores[frame.toInt()]
                    best = frame
                }
            }
            best
        }
}

object SilenceDetection {
    data class Range(
        val startMs: Long,
        val endMs: Long,
    ) {
        val durationMs get() = endMs - startMs
    }

    fun silences(
        energyDb: DoubleArray,
        hopMs: Long,
        thresholdDb: Double = -45.0,
        minDurationMs: Long = 400,
    ): List<Range> {
        val ranges = mutableListOf<Range>()
        var start: Long? = null
        for (i in energyDb.indices) {
            val silent = energyDb[i] < thresholdDb
            if (silent && start == null) start = i * hopMs
            if (!silent && start != null) {
                val end = i * hopMs
                if (end - start >= minDurationMs) ranges += Range(start, end)
                start = null
            }
        }
        if (start != null) {
            val end = energyDb.size * hopMs
            if (end - start >= minDurationMs) ranges += Range(start, end)
        }
        return ranges
    }

    /** Jump-cut plan: keep ranges with padding around speech. */
    fun keepRanges(
        silences: List<Range>,
        durationMs: Long,
        paddingMs: Long = 120,
    ): List<Range> {
        val keep = mutableListOf<Range>()
        var cursor = 0L
        for (silence in silences.sortedBy { it.startMs }) {
            val cutStart = silence.startMs + paddingMs
            val cutEnd = silence.endMs - paddingMs
            if (cutEnd <= cutStart) continue
            if (cutStart > cursor) keep += Range(cursor, cutStart)
            cursor = max(cursor, cutEnd)
        }
        if (cursor < durationMs) keep += Range(cursor, durationMs)
        return keep.filter { it.durationMs > 0 }
    }
}
