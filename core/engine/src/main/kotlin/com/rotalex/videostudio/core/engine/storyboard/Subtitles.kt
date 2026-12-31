package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.max

/**
 * Subtitle / caption generation from shots and narration timing.
 *
 * Produces SRT and WebVTT as pure functions, with reading-speed (CPS)
 * validation: captions above ~20 chars/second are flagged, lines are
 * wrapped to a max width, and cue timing never overlaps or goes
 * backwards. Word-level karaoke cues are available for burned-in
 * captions in vertical video.
 */

/** One subtitle cue. Times in seconds from piece start. */
data class SubtitleCue(
    val index: Int,
    val startSeconds: Double,
    val endSeconds: Double,
    val lines: List<String>,
    val speaker: String? = null,
) {
    init {
        require(index >= 1) { "cue index must be >= 1" }
        require(endSeconds > startSeconds) { "cue must have positive span" }
    }

    val text: String get() = lines.joinToString("\n")
    val durationSeconds: Double get() = endSeconds - startSeconds

    /** Characters per second, the standard readability metric. */
    val charsPerSecond: Double
        get() = text.replace("\n", " ").length / durationSeconds
}

/** Caption style constraints. */
data class CaptionStyle(
    val maxCharsPerLine: Int = 42,
    val maxLines: Int = 2,
    val maxCharsPerSecond: Double = 20.0,
    val minCueSeconds: Double = 0.8,
    val maxCueSeconds: Double = 6.0,
    val gapSeconds: Double = 0.04,
) {
    init {
        require(maxCharsPerLine >= 10) { "maxCharsPerLine too small" }
        require(maxLines in 1..4) { "maxLines out of range" }
        require(maxCharsPerSecond > 0) { "maxCharsPerSecond must be > 0" }
        require(minCueSeconds > 0) { "minCueSeconds must be > 0" }
        require(maxCueSeconds >= minCueSeconds) { "maxCue < minCue" }
    }

    companion object {
        /** Vertical short-form burned captions: short lines, fast. */
        val VERTICAL =
            CaptionStyle(
                maxCharsPerLine = 28,
                maxLines = 2,
                maxCharsPerSecond = 22.0,
                minCueSeconds = 0.6,
                maxCueSeconds = 4.0,
            )

        /** Broadcast-style subtitles. */
        val BROADCAST = CaptionStyle()
    }
}

object SubtitleEngine {
    /**
     * Builds cues from a shot list: dialogue shots become cues timed to
     * the shot window, split when the text exceeds style limits.
     */
    fun cuesFromShots(
        shotList: ShotList,
        style: CaptionStyle = CaptionStyle.VERTICAL,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val starts = shotList.startTimes()
        for (shot in shotList.shots) {
            if (shot.dialogueText.isBlank()) continue
            val start = starts[shot.id] ?: 0.0
            val chunks =
                NarrationTiming.captionChunks(
                    shot.dialogueText,
                    maxWords = 7,
                    maxChars = style.maxCharsPerLine * style.maxLines,
                )
            if (chunks.isEmpty()) continue
            // Distribute the shot window by chunk syllable weight.
            val weights =
                chunks.map { chunk ->
                    max(
                        1,
                        TextMetrics.words(chunk).sumOf {
                            NarrationTiming.countSyllables(it, profile.language)
                        },
                    ).toDouble()
                }
            val totalWeight = weights.sum()
            var cursor = start
            for ((i, chunk) in chunks.withIndex()) {
                val span = shot.durationSeconds * weights[i] / totalWeight
                val end =
                    if (i == chunks.lastIndex) {
                        start + shot.durationSeconds
                    } else {
                        cursor + span
                    }
                cues.add(
                    SubtitleCue(
                        index = cues.size + 1,
                        startSeconds = StoryboardMath.seconds3(cursor),
                        endSeconds =
                            StoryboardMath.seconds3(
                                max(cursor + 0.1, end - style.gapSeconds),
                            ),
                        lines = wrap(chunk, style),
                        speaker = shot.characters.firstOrNull(),
                    ),
                )
                cursor = end
            }
        }
        return cues
    }

    /**
     * Builds cues directly from narration text and a start offset,
     * timing each chunk by the voice profile estimate.
     */
    fun cuesFromNarration(
        text: String,
        startSeconds: Double = 0.0,
        style: CaptionStyle = CaptionStyle.VERTICAL,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): List<SubtitleCue> {
        val chunks =
            NarrationTiming.captionChunks(
                text,
                maxWords = 7,
                maxChars = style.maxCharsPerLine * style.maxLines,
            )
        val cues = mutableListOf<SubtitleCue>()
        var cursor = startSeconds
        for (chunk in chunks) {
            val estimate = NarrationTiming.estimate(chunk, profile)
            val span =
                StoryboardMath.clamp(
                    estimate.totalSeconds,
                    style.minCueSeconds,
                    style.maxCueSeconds,
                )
            cues.add(
                SubtitleCue(
                    index = cues.size + 1,
                    startSeconds = StoryboardMath.seconds3(cursor),
                    endSeconds = StoryboardMath.seconds3(cursor + span),
                    lines = wrap(chunk, style),
                ),
            )
            cursor += span + style.gapSeconds
        }
        return cues
    }

    /**
     * Word-by-word karaoke cues: one cue per word showing the current
     * chunk with the active word uppercased (renderer-agnostic marker).
     */
    fun karaokeCues(
        text: String,
        startSeconds: Double = 0.0,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
        wordsPerChunk: Int = 5,
    ): List<SubtitleCue> {
        require(wordsPerChunk >= 1) { "wordsPerChunk must be >= 1" }
        val timings = NarrationTiming.wordTimings(text, profile)
        if (timings.isEmpty()) return emptyList()
        val cues = mutableListOf<SubtitleCue>()
        for ((i, timing) in timings.withIndex()) {
            val chunkStart = (i / wordsPerChunk) * wordsPerChunk
            val chunkEnd = minOf(timings.size, chunkStart + wordsPerChunk)
            val display =
                (chunkStart until chunkEnd).joinToString(" ") { j ->
                    if (j == i) timings[j].word.uppercase() else timings[j].word
                }
            cues.add(
                SubtitleCue(
                    index = cues.size + 1,
                    startSeconds =
                        StoryboardMath.seconds3(
                            startSeconds + timing.startSeconds,
                        ),
                    endSeconds =
                        StoryboardMath.seconds3(
                            startSeconds +
                                max(
                                    timing.endSeconds,
                                    timing.startSeconds + 0.08,
                                ),
                        ),
                    lines = listOf(display),
                ),
            )
        }
        return cues
    }

    /** Wraps text into at most [CaptionStyle.maxLines] balanced lines. */
    fun wrap(
        text: String,
        style: CaptionStyle,
    ): List<String> {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        if (flat.length <= style.maxCharsPerLine) return listOf(flat)
        val words = flat.split(" ")
        if (style.maxLines == 1) return listOf(flat)
        // Choose the split minimizing the longest line (balanced wrap).
        var bestSplit = words.size / 2
        var bestScore = Int.MAX_VALUE
        for (split in 1 until words.size) {
            val first = words.subList(0, split).joinToString(" ")
            val second = words.subList(split, words.size).joinToString(" ")
            val score = max(first.length, second.length)
            if (score < bestScore) {
                bestScore = score
                bestSplit = split
            }
        }
        val first = words.subList(0, bestSplit).joinToString(" ")
        val rest = words.subList(bestSplit, words.size).joinToString(" ")
        if (style.maxLines == 2 || rest.length <= style.maxCharsPerLine) {
            return listOf(first, rest)
        }
        // Recurse for 3-4 line styles.
        val tailStyle = style.copy(maxLines = style.maxLines - 1)
        return listOf(first) + wrap(rest, tailStyle)
    }

    /** SRT rendering: `HH:MM:SS,mmm`. */
    fun toSrt(
        cues: List<SubtitleCue>,
        includeSpeaker: Boolean = false,
    ): String {
        val sb = StringBuilder()
        for (cue in cues) {
            sb.append(cue.index).append('\n')
            sb
                .append(srtTime(cue.startSeconds))
                .append(" --> ")
                .append(srtTime(cue.endSeconds))
                .append('\n')
            if (includeSpeaker && cue.speaker != null) {
                sb.append(cue.speaker).append(": ")
            }
            sb.append(cue.text).append("\n\n")
        }
        return sb.toString()
    }

    /** WebVTT rendering: `HH:MM:SS.mmm` with voice tags for speakers. */
    fun toWebVtt(cues: List<SubtitleCue>): String {
        val sb = StringBuilder()
        sb.append("WEBVTT\n\n")
        for (cue in cues) {
            sb.append(cue.index).append('\n')
            sb
                .append(vttTime(cue.startSeconds))
                .append(" --> ")
                .append(vttTime(cue.endSeconds))
                .append('\n')
            if (cue.speaker != null) {
                sb
                    .append("<v ")
                    .append(cue.speaker)
                    .append('>')
                    .append(cue.text.replace("\n", " "))
                    .append("</v>\n\n")
            } else {
                sb.append(cue.text).append("\n\n")
            }
        }
        return sb.toString()
    }

    fun srtTime(seconds: Double): String = formatCueTime(seconds, ',')

    fun vttTime(seconds: Double): String = formatCueTime(seconds, '.')

    private fun formatCueTime(
        seconds: Double,
        separator: Char,
    ): String {
        val totalMs = kotlin.math.round(max(0.0, seconds) * 1000).toLong()
        val ms = (totalMs % 1000).toInt()
        val s = ((totalMs / 1000) % 60).toInt()
        val m = ((totalMs / 60000) % 60).toInt()
        val h = (totalMs / 3600000).toInt()
        return h.toString().padStart(2, '0') + ":" +
            m.toString().padStart(2, '0') + ":" +
            s.toString().padStart(2, '0') + separator +
            ms.toString().padStart(3, '0')
    }

    /** Parses an SRT file back into cues (round-trip / import). */
    fun parseSrt(text: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val blocks =
            text
                .replace("\r\n", "\n")
                .trim()
                .split(Regex("\n\\s*\n"))
        for (block in blocks) {
            if (block.isBlank()) continue
            val lines =
                block
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            if (lines.size < 2) continue
            val timeLineIndex = lines.indexOfFirst { it.contains("-->") }
            if (timeLineIndex < 0) continue
            val parts = lines[timeLineIndex].split("-->")
            if (parts.size != 2) continue
            val start = parseCueTime(parts[0].trim()) ?: continue
            val end = parseCueTime(parts[1].trim()) ?: continue
            val textLines = lines.drop(timeLineIndex + 1)
            if (textLines.isEmpty() || end <= start) continue
            cues.add(
                SubtitleCue(
                    index = cues.size + 1,
                    startSeconds = start,
                    endSeconds = end,
                    lines = textLines,
                ),
            )
        }
        return cues
    }

    /** Parses `HH:MM:SS,mmm` or `MM:SS.mmm`; null when malformed. */
    fun parseCueTime(text: String): Double? {
        val normalized = text.replace(',', '.')
        val parts = normalized.split(":")
        if (parts.size !in 2..3) return null
        var total = 0.0
        for ((i, part) in parts.withIndex()) {
            val value = part.toDoubleOrNull() ?: return null
            if (value < 0) return null
            if (i > 0 && value >= 60.0) return null
            total = total * 60 + value
        }
        return StoryboardMath.seconds3(total)
    }

    /** Reading-speed and shape validation for a cue list. */
    fun validate(
        cues: List<SubtitleCue>,
        style: CaptionStyle = CaptionStyle.VERTICAL,
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        var previous: SubtitleCue? = null
        for (cue in cues) {
            if (cue.charsPerSecond > style.maxCharsPerSecond) {
                findings.add(
                    Finding(
                        "caption-too-fast",
                        Severity.WARNING,
                        "Cue ${cue.index} reads at " +
                            "${StoryboardMath.roundTo(cue.charsPerSecond, 1)} " +
                            "chars/s (limit ${style.maxCharsPerSecond}): " +
                            "'${cue.text.replace("\n", " ").take(40)}'",
                        0,
                    ),
                )
            }
            if (cue.lines.size > style.maxLines) {
                findings.add(
                    Finding(
                        "caption-too-many-lines",
                        Severity.WARNING,
                        "Cue ${cue.index} has ${cue.lines.size} lines " +
                            "(limit ${style.maxLines})",
                        0,
                    ),
                )
            }
            for (line in cue.lines) {
                if (line.length > style.maxCharsPerLine) {
                    findings.add(
                        Finding(
                            "caption-line-too-long",
                            Severity.INFO,
                            "Cue ${cue.index} line is ${line.length} chars " +
                                "(limit ${style.maxCharsPerLine})",
                            0,
                        ),
                    )
                    break
                }
            }
            if (cue.durationSeconds < style.minCueSeconds) {
                findings.add(
                    Finding(
                        "caption-too-short",
                        Severity.INFO,
                        "Cue ${cue.index} shows for " +
                            "${StoryboardMath.roundTo(cue.durationSeconds, 2)}s",
                        0,
                    ),
                )
            }
            val prev = previous
            if (prev != null && cue.startSeconds < prev.endSeconds) {
                findings.add(
                    Finding(
                        "caption-overlap",
                        Severity.ERROR,
                        "Cue ${cue.index} starts before cue ${prev.index} " +
                            "ends",
                        0,
                    ),
                )
            }
            previous = cue
        }
        return findings
    }

    /** Shifts every cue by [offsetSeconds] (clamped at zero). */
    fun shift(
        cues: List<SubtitleCue>,
        offsetSeconds: Double,
    ): List<SubtitleCue> =
        cues.map { cue ->
            val start = max(0.0, cue.startSeconds + offsetSeconds)
            cue.copy(
                startSeconds = StoryboardMath.seconds3(start),
                endSeconds =
                    StoryboardMath.seconds3(
                        start + cue.durationSeconds,
                    ),
            )
        }

    /** Scales cue timing by [factor] (speed change compensation). */
    fun scale(
        cues: List<SubtitleCue>,
        factor: Double,
    ): List<SubtitleCue> {
        require(factor > 0) { "factor must be > 0" }
        return cues.map { cue ->
            cue.copy(
                startSeconds =
                    StoryboardMath.seconds3(
                        cue.startSeconds * factor,
                    ),
                endSeconds =
                    StoryboardMath.seconds3(
                        cue.endSeconds * factor,
                    ),
            )
        }
    }
}
