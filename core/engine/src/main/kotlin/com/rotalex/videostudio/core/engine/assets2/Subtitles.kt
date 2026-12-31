package com.rotalex.videostudio.core.engine.assets2

/**
 * Subtitle / caption track model: SRT and WebVTT parsing, timing validation
 * (overlap, reading speed, line length), shifting, merging and re-export.
 * Caption assets are first-class citizens of the catalog, so their content
 * gets the same validation treatment as media streams.
 */

data class SubtitleCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speaker: String? = null,
    val settings: String = "",
) {
    val durationMs: Long get() = endMs - startMs
    val lines: List<String> get() = text.split('\n')

    /** Visible characters, markup stripped. */
    val visibleText: String
        get() =
            text
                .replace(Regex("<[^>]+>"), "")
                .replace(Regex("\\{[^}]+\\}"), "")
                .replace("\n", " ")
                .trim()

    val charCount: Int get() = visibleText.length

    /** Reading speed in characters per second. */
    fun charsPerSecond(): Double {
        if (durationMs <= 0) return Double.POSITIVE_INFINITY
        return charCount * 1000.0 / durationMs
    }

    fun wordsPerMinute(): Double {
        if (durationMs <= 0) return Double.POSITIVE_INFINITY
        val words = visibleText.split(Regex("\\s+")).count { it.isNotEmpty() }
        return words * 60_000.0 / durationMs
    }

    fun shifted(deltaMs: Long): SubtitleCue =
        copy(
            startMs = maxOf(0L, startMs + deltaMs),
            endMs = maxOf(0L, endMs + deltaMs),
        )

    fun scaled(factor: Double): SubtitleCue =
        copy(
            startMs = (startMs * factor).toLong(),
            endMs = (endMs * factor).toLong(),
        )
}

data class SubtitleTrack(
    val language: String,
    val cues: List<SubtitleCue>,
    val format: String = "vtt",
    val title: String = "",
) {
    val durationMs: Long get() = cues.maxOfOrNull { it.endMs } ?: 0L
    val cueCount: Int get() = cues.size

    fun cueAt(ms: Long): SubtitleCue? = cues.firstOrNull { ms in it.startMs until it.endMs }

    fun cuesInRange(range: TimeRangeMs): List<SubtitleCue> = cues.filter { it.endMs > range.startMs && it.startMs < range.endMs }

    /** Coverage ratio: spoken/captioned time over total duration. */
    fun coverageRatio(totalDurationMs: Long): Double {
        if (totalDurationMs <= 0) return 0.0
        var covered = 0L
        var cursor = 0L
        for (cue in cues.sortedBy { it.startMs }) {
            val start = maxOf(cue.startMs, cursor)
            if (cue.endMs > start) {
                covered += cue.endMs - start
                cursor = cue.endMs
            }
        }
        return covered.toDouble() / totalDurationMs
    }

    fun shifted(deltaMs: Long): SubtitleTrack = copy(cues = cues.map { it.shifted(deltaMs) })

    /**
     * Linear drift correction: maps [fromMs] -> [toMs] anchor points,
     * the standard fix for subtitles synced to a different frame rate.
     */
    fun driftCorrected(
        anchor1FromMs: Long,
        anchor1ToMs: Long,
        anchor2FromMs: Long,
        anchor2ToMs: Long,
    ): SubtitleTrack {
        require(anchor2FromMs != anchor1FromMs) { "anchors must differ" }
        val slope = (anchor2ToMs - anchor1ToMs).toDouble() / (anchor2FromMs - anchor1FromMs)
        val intercept = anchor1ToMs - slope * anchor1FromMs
        return copy(
            cues =
                cues.map { cue ->
                    cue.copy(
                        startMs = maxOf(0L, (slope * cue.startMs + intercept).toLong()),
                        endMs = maxOf(0L, (slope * cue.endMs + intercept).toLong()),
                    )
                },
        )
    }

    /** Frame-rate conversion factor, e.g. 23.976 -> 25 fps subtitles. */
    fun frameRateConverted(
        fromFps: Double,
        toFps: Double,
    ): SubtitleTrack {
        require(fromFps > 0 && toFps > 0) { "fps must be positive" }
        return copy(cues = cues.map { it.scaled(fromFps / toFps) })
    }

    fun validate(
        maxCharsPerSecond: Double = 21.0,
        maxLineLength: Int = 42,
        maxLines: Int = 2,
        minCueDurationMs: Long = 800,
        maxCueDurationMs: Long = 7000,
    ): ValidationReport {
        val issues = IssueCollector()
        if (cues.isEmpty()) {
            issues.error("subtitle.empty", "cues", "track has no cues")
            return issues.build()
        }
        val sorted = cues.sortedBy { it.startMs }
        for ((position, cue) in sorted.withIndex()) {
            val field = "cues[${cue.index}]"
            if (cue.endMs <= cue.startMs) {
                issues.error("subtitle.timing", field, "end is not after start")
            }
            if (cue.durationMs in 1 until minCueDurationMs) {
                issues.warning(
                    "subtitle.short",
                    field,
                    "cue shorter than ${minCueDurationMs}ms (${cue.durationMs}ms)",
                )
            }
            if (cue.durationMs > maxCueDurationMs) {
                issues.warning(
                    "subtitle.long",
                    field,
                    "cue longer than ${maxCueDurationMs}ms (${cue.durationMs}ms)",
                )
            }
            if (cue.charsPerSecond() > maxCharsPerSecond) {
                issues.warning(
                    "subtitle.reading-speed",
                    field,
                    "${"%.1f".format(cue.charsPerSecond())} chars/s exceeds $maxCharsPerSecond",
                )
            }
            if (cue.lines.size > maxLines) {
                issues.warning(
                    "subtitle.lines",
                    field,
                    "${cue.lines.size} lines exceeds $maxLines",
                )
            }
            for (line in cue.lines) {
                val visible = line.replace(Regex("<[^>]+>"), "")
                if (visible.length > maxLineLength) {
                    issues.warning(
                        "subtitle.line-length",
                        field,
                        "line of ${visible.length} chars exceeds $maxLineLength",
                    )
                }
            }
            if (cue.visibleText.isBlank()) {
                issues.warning("subtitle.blank", field, "blank cue text")
            }
            val next = sorted.getOrNull(position + 1)
            if (next != null && next.startMs < cue.endMs) {
                issues.warning(
                    "subtitle.overlap",
                    field,
                    "overlaps next cue by ${cue.endMs - next.startMs}ms",
                )
            }
        }
        return issues.build()
    }

    /** Merges cues separated by less than [gapMs] when combined text fits. */
    fun mergeShortGaps(
        gapMs: Long = 120,
        maxChars: Int = 84,
    ): SubtitleTrack {
        val sorted = cues.sortedBy { it.startMs }
        val merged = ArrayList<SubtitleCue>()
        for (cue in sorted) {
            val last = merged.lastOrNull()
            if (last != null &&
                cue.startMs - last.endMs <= gapMs &&
                last.charCount + cue.charCount <= maxChars &&
                last.speaker == cue.speaker
            ) {
                merged[merged.size - 1] =
                    last.copy(
                        endMs = cue.endMs,
                        text = last.text + "\n" + cue.text,
                    )
            } else {
                merged.add(cue)
            }
        }
        return copy(cues = merged.mapIndexed { i, cue -> cue.copy(index = i + 1) })
    }

    fun toSrt(): String {
        val sb = StringBuilder()
        for ((position, cue) in cues.sortedBy { it.startMs }.withIndex()) {
            sb.append(position + 1).append('\n')
            sb
                .append(formatSrtTime(cue.startMs))
                .append(" --> ")
                .append(formatSrtTime(cue.endMs))
                .append('\n')
            sb.append(cue.text).append("\n\n")
        }
        return sb.toString()
    }

    fun toVtt(): String {
        val sb = StringBuilder()
        sb.append("WEBVTT")
        if (title.isNotEmpty()) sb.append(" - ").append(title)
        sb.append("\n\n")
        for (cue in cues.sortedBy { it.startMs }) {
            sb
                .append(formatVttTime(cue.startMs))
                .append(" --> ")
                .append(formatVttTime(cue.endMs))
            if (cue.settings.isNotEmpty()) sb.append(' ').append(cue.settings)
            sb.append('\n')
            if (cue.speaker != null) {
                sb
                    .append("<v ")
                    .append(cue.speaker)
                    .append('>')
                    .append(cue.text)
                    .append("</v>")
            } else {
                sb.append(cue.text)
            }
            sb.append("\n\n")
        }
        return sb.toString()
    }

    companion object {
        fun formatSrtTime(ms: Long): String {
            val hours = ms / 3_600_000
            val minutes = (ms / 60_000) % 60
            val seconds = (ms / 1000) % 60
            val millis = ms % 1000
            return String.format(
                java.util.Locale.US,
                "%02d:%02d:%02d,%03d",
                hours,
                minutes,
                seconds,
                millis,
            )
        }

        fun formatVttTime(ms: Long): String = formatSrtTime(ms).replace(',', '.')

        /** Parses `HH:MM:SS,mmm` / `MM:SS.mmm` timestamps. */
        fun parseTimestamp(raw: String): Long? {
            val normalized = raw.trim().replace(',', '.')
            val parts = normalized.split(':')
            if (parts.size !in 2..3) return null
            val seconds = parts.last().toDoubleOrNull() ?: return null
            if (seconds < 0 || seconds >= 60.0) return null
            var totalMinutes = 0L
            for (part in parts.dropLast(1)) {
                val value = part.toLongOrNull() ?: return null
                if (value < 0) return null
                totalMinutes = totalMinutes * 60 + value
            }
            return totalMinutes * 60_000 + (seconds * 1000).toLong()
        }
    }
}

object SubtitleParser {
    private val TIMING_LINE =
        Regex(
            """^\s*(\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}|\d{1,2}:\d{2}[,.]\d{1,3})\s+-->\s+""" +
                """(\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}|\d{1,2}:\d{2}[,.]\d{1,3})(.*)$""",
        )

    fun parseSrt(
        text: String,
        language: String = "und",
    ): AssetResult<SubtitleTrack> {
        val blocks = splitBlocks(text)
        val cues = ArrayList<SubtitleCue>()
        for (block in blocks) {
            val lines = block.lines().filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            var cursor = 0
            if (lines[0].trim().toIntOrNull() != null) cursor = 1
            if (cursor >= lines.size) continue
            val match =
                TIMING_LINE.matchEntire(lines[cursor].trim())
                    ?: return AssetResult.err(
                        AssetErrorCode.PARSE_ERROR,
                        "invalid SRT timing line: '${lines[cursor]}'",
                    )
            val start = SubtitleTrack.parseTimestamp(match.groupValues[1])
            val end = SubtitleTrack.parseTimestamp(match.groupValues[2])
            if (start == null || end == null) {
                return AssetResult.err(AssetErrorCode.PARSE_ERROR, "invalid SRT timestamp")
            }
            val cueText = lines.drop(cursor + 1).joinToString("\n").trim()
            cues.add(SubtitleCue(cues.size + 1, start, end, cueText))
        }
        if (cues.isEmpty()) {
            return AssetResult.err(AssetErrorCode.PARSE_ERROR, "no cues found in SRT")
        }
        return AssetResult.ok(SubtitleTrack(language, cues, format = "srt"))
    }

    fun parseVtt(
        text: String,
        language: String = "und",
    ): AssetResult<SubtitleTrack> {
        val normalized = text.trimStart('\uFEFF')
        if (!normalized.startsWith("WEBVTT")) {
            return AssetResult.err(AssetErrorCode.PARSE_ERROR, "missing WEBVTT header")
        }
        val body =
            normalized
                .substringAfter("\n\n", "")
                .ifEmpty { normalized.substringAfter("\r\n\r\n", "") }
        val blocks = splitBlocks(body)
        val cues = ArrayList<SubtitleCue>()
        for (block in blocks) {
            val lines = block.lines().filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val first = lines[0].trim()
            if (first.startsWith("NOTE") ||
                first.startsWith("STYLE") ||
                first.startsWith("REGION")
            ) {
                continue
            }
            var cursor = 0
            if (!TIMING_LINE.matches(first)) cursor = 1 // cue identifier line
            if (cursor >= lines.size) continue
            val match = TIMING_LINE.matchEntire(lines[cursor].trim()) ?: continue
            val start = SubtitleTrack.parseTimestamp(match.groupValues[1]) ?: continue
            val end = SubtitleTrack.parseTimestamp(match.groupValues[2]) ?: continue
            val settings = match.groupValues[3].trim()
            var cueText = lines.drop(cursor + 1).joinToString("\n").trim()
            var speaker: String? = null
            val voiceMatch =
                Regex("""^<v\s+([^>]+)>(.*)</v>$""", RegexOption.DOT_MATCHES_ALL)
                    .matchEntire(cueText)
            if (voiceMatch != null) {
                speaker = voiceMatch.groupValues[1].trim()
                cueText = voiceMatch.groupValues[2].trim()
            }
            cues.add(
                SubtitleCue(
                    cues.size + 1,
                    start,
                    end,
                    cueText,
                    speaker = speaker,
                    settings = settings,
                ),
            )
        }
        if (cues.isEmpty()) {
            return AssetResult.err(AssetErrorCode.PARSE_ERROR, "no cues found in WebVTT")
        }
        return AssetResult.ok(SubtitleTrack(language, cues, format = "vtt"))
    }

    /** Detects the format from content and parses accordingly. */
    fun parse(
        text: String,
        language: String = "und",
    ): AssetResult<SubtitleTrack> {
        val trimmed = text.trimStart('\uFEFF', ' ', '\n', '\r')
        return if (trimmed.startsWith("WEBVTT")) {
            parseVtt(text, language)
        } else {
            parseSrt(text, language)
        }
    }

    private fun splitBlocks(text: String): List<String> =
        text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split(Regex("\n\\s*\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
