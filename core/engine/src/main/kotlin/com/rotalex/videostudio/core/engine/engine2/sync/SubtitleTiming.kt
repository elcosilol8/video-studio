package com.rotalex.videostudio.core.engine.engine2.sync

import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate

/**
 * Subtitle and karaoke timing.
 *
 * Cues are frame-exact (converted from millisecond authoring times through
 * the rational frame rate), word timings distribute a cue's duration by
 * character weight, and validation enforces readability rules (minimum
 * duration, max characters per second, no overlaps) before burn-in.
 */

data class WordTiming(
    val word: String,
    val startFrame: Long,
    val endFrame: Long,
) {
    val frames: Long get() = endFrame - startFrame
}

data class Cue(
    val index: Int,
    val startFrame: Long,
    val endFrame: Long,
    val text: String,
    val words: List<WordTiming> = emptyList(),
) {
    init {
        require(endFrame > startFrame) { "cue must have positive duration" }
        require(text.isNotBlank())
    }

    val frames: Long get() = endFrame - startFrame

    fun durationMillis(frameRate: FrameRate): Long = frameRate.durationMicros(frames) / 1000

    fun charsPerSecond(frameRate: FrameRate): Double {
        val seconds = durationMillis(frameRate) / 1000.0
        return if (seconds <= 0) Double.POSITIVE_INFINITY else text.length / seconds
    }

    fun wordAt(frame: Long): WordTiming? = words.firstOrNull { frame in it.startFrame until it.endFrame }
}

object SubtitleTiming {
    fun cueFromMillis(
        index: Int,
        startMillis: Long,
        endMillis: Long,
        text: String,
        frameRate: FrameRate,
    ): Cue {
        val startFrame = frameRate.microsToFrame(startMillis * 1000)
        val endFrame = maxOf(startFrame + 1, frameRate.microsToFrame(endMillis * 1000))
        return Cue(index, startFrame, endFrame, text, distributeWords(text, startFrame, endFrame))
    }

    /**
     * Distribute cue duration across words proportional to word length
     * (+1 for the following space), Bresenham-exact so word boundaries
     * are monotonic and the last word ends at the cue end.
     */
    fun distributeWords(
        text: String,
        startFrame: Long,
        endFrame: Long,
    ): List<WordTiming> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val weights = words.map { it.length + 1 }
        val totalWeight = weights.sum()
        val totalFrames = endFrame - startFrame
        val timings = mutableListOf<WordTiming>()
        var cursor = startFrame
        var accumulatedWeight = 0
        words.forEachIndexed { i, word ->
            accumulatedWeight += weights[i]
            val boundary =
                if (i == words.lastIndex) {
                    endFrame
                } else {
                    startFrame + totalFrames * accumulatedWeight / totalWeight
                }
            val end = maxOf(cursor + 1, boundary).coerceAtMost(endFrame)
            timings += WordTiming(word, cursor, end)
            cursor = end
        }
        return timings
    }

    data class ValidationPolicy(
        val minDurationMillis: Long = 800,
        val maxDurationMillis: Long = 7000,
        val maxCharsPerSecond: Double = 21.0,
        val maxCharsPerLine: Int = 42,
        val maxLines: Int = 2,
        val minGapFrames: Long = 2,
    )

    fun validate(
        cues: List<Cue>,
        frameRate: FrameRate,
        policy: ValidationPolicy = ValidationPolicy(),
    ): List<String> {
        val problems = mutableListOf<String>()
        val sorted = cues.sortedBy { it.startFrame }
        sorted.forEachIndexed { i, cue ->
            val duration = cue.durationMillis(frameRate)
            if (duration < policy.minDurationMillis) {
                problems += "cue ${cue.index} too short: ${duration}ms < ${policy.minDurationMillis}ms"
            }
            if (duration > policy.maxDurationMillis) {
                problems += "cue ${cue.index} too long: ${duration}ms > ${policy.maxDurationMillis}ms"
            }
            val cps = cue.charsPerSecond(frameRate)
            if (cps > policy.maxCharsPerSecond) {
                problems += "cue ${cue.index} reading speed ${"%.1f".format(cps)} cps > ${policy.maxCharsPerSecond}"
            }
            val lines = cue.text.split('\n')
            if (lines.size > policy.maxLines) {
                problems += "cue ${cue.index} has ${lines.size} lines > ${policy.maxLines}"
            }
            lines.forEach { line ->
                if (line.length > policy.maxCharsPerLine) {
                    problems += "cue ${cue.index} line too long: ${line.length} > ${policy.maxCharsPerLine}"
                }
            }
            if (i > 0) {
                val previous = sorted[i - 1]
                if (cue.startFrame < previous.endFrame) {
                    problems += "cue ${cue.index} overlaps cue ${previous.index}"
                } else if (cue.startFrame - previous.endFrame < policy.minGapFrames) {
                    problems += "cue ${cue.index} gap ${cue.startFrame - previous.endFrame} frames < ${policy.minGapFrames}"
                }
            }
        }
        return problems
    }

    /**
     * Split a long cue into readable pieces at word boundaries, timing
     * each piece by its share of the original duration.
     */
    fun splitCue(
        cue: Cue,
        maxChars: Int,
    ): List<Cue> {
        require(maxChars > 0)
        if (cue.text.length <= maxChars) return listOf(cue)
        val words = cue.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val pieces = mutableListOf<String>()
        var current = StringBuilder()
        for (word in words) {
            if (current.isNotEmpty() && current.length + 1 + word.length > maxChars) {
                pieces += current.toString()
                current = StringBuilder()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(word)
        }
        if (current.isNotEmpty()) pieces += current.toString()
        val totalChars = pieces.sumOf { it.length }
        val result = mutableListOf<Cue>()
        var cursor = cue.startFrame
        var accumulated = 0
        pieces.forEachIndexed { i, piece ->
            accumulated += piece.length
            val end =
                if (i == pieces.lastIndex) {
                    cue.endFrame
                } else {
                    cue.startFrame + cue.frames * accumulated / totalChars
                }
            val safeEnd = maxOf(cursor + 1, end).coerceAtMost(cue.endFrame)
            result +=
                Cue(
                    index = cue.index * 100 + i,
                    startFrame = cursor,
                    endFrame = safeEnd,
                    text = piece,
                    words = distributeWords(piece, cursor, safeEnd),
                )
            cursor = safeEnd
        }
        return result
    }

    /** Shift all cues by a frame offset (sync correction), dropping negatives. */
    fun shift(
        cues: List<Cue>,
        offsetFrames: Long,
    ): List<Cue> =
        cues.mapNotNull { cue ->
            val start = cue.startFrame + offsetFrames
            val end = cue.endFrame + offsetFrames
            if (end <= 0) {
                null
            } else {
                cue.copy(
                    startFrame = maxOf(0, start),
                    endFrame = end,
                    words =
                        cue.words.map {
                            it.copy(
                                startFrame = maxOf(0, it.startFrame + offsetFrames),
                                endFrame = maxOf(1, it.endFrame + offsetFrames),
                            )
                        },
                )
            }
        }

    /** SRT rendering with frame-exact timestamps. */
    fun toSrt(
        cues: List<Cue>,
        frameRate: FrameRate,
    ): String =
        buildString {
            cues.sortedBy { it.startFrame }.forEachIndexed { i, cue ->
                appendLine(i + 1)
                appendLine("${srtTime(cue.startFrame, frameRate)} --> ${srtTime(cue.endFrame, frameRate)}")
                appendLine(cue.text)
                appendLine()
            }
        }

    private fun srtTime(
        frame: Long,
        frameRate: FrameRate,
    ): String {
        val millis = frameRate.frameToMicros(frame) / 1000
        val ms = millis % 1000
        val seconds = (millis / 1000) % 60
        val minutes = (millis / 60_000) % 60
        val hours = millis / 3_600_000
        return "%02d:%02d:%02d,%03d".format(hours, minutes, seconds, ms)
    }
}
