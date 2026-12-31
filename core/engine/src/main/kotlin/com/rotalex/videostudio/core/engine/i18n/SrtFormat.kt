package com.rotalex.videostudio.core.engine.i18n

/**
 * SubRip (.srt) parsing and serialization with diagnostics.
 *
 * Real-world SRT files are messy: missing indices, `.` instead of `,`
 * in timestamps, position coordinates after the end time, HTML-ish tags,
 * Windows line endings, BOMs. The parser recovers per cue and reports
 * what it had to forgive; the serializer always emits clean canonical
 * SRT (numbered, comma milliseconds, blank line between cues).
 */

/** A recoverable parse problem, with 1-based line number. */
data class ParseDiagnostic(
    val line: Int,
    val code: String,
    val detail: String,
)

/** Result of parsing a subtitle file: track plus what was forgiven. */
data class SubtitleParseResult(
    val track: SubtitleTrack,
    val diagnostics: List<ParseDiagnostic>,
) {
    val hasDiagnostics: Boolean get() = diagnostics.isNotEmpty()
}

object SrtFormat {
    private val TIMING_PATTERN =
        Regex(
            """(\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}|\d{1,2}:\d{2}[,.]\d{1,3})\s*-->\s*""" +
                """(\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}|\d{1,2}:\d{2}[,.]\d{1,3})(.*)""",
        )

    private val COORD_PATTERN = Regex("""X1:(\d+)\s+X2:(\d+)\s+Y1:(\d+)\s+Y2:(\d+)""")

    /**
     * Parses [content] as SRT for [locale]. Speaker labels of the form
     * `NAME:` at the start of the first line are lifted into
     * [SubtitleCue.speaker] only when [extractSpeakers] is set, because
     * colons are also ordinary punctuation.
     */
    fun parse(
        content: String,
        locale: LanguageTag,
        extractSpeakers: Boolean = false,
    ): SubtitleParseResult {
        val diagnostics = mutableListOf<ParseDiagnostic>()
        val cues = mutableListOf<SubtitleCue>()
        val normalized = content.removePrefix("").replace("\r\n", "\n").replace('\r', '\n')
        val blocks = splitBlocks(normalized)
        var expectedIndex = 1
        for ((startLine, blockLines) in blocks) {
            if (blockLines.all { it.isBlank() }) continue
            var cursor = 0
            var declaredIndex: Int? = null
            val first = blockLines[0].trim()
            if (first.all { it.isDigit() } && first.isNotEmpty()) {
                declaredIndex = first.toIntOrNull()
                cursor = 1
            }
            if (declaredIndex != null && declaredIndex != expectedIndex) {
                diagnostics +=
                    ParseDiagnostic(
                        startLine,
                        "index-out-of-sequence",
                        "expected $expectedIndex, found $declaredIndex",
                    )
            }
            expectedIndex++
            if (cursor >= blockLines.size) {
                diagnostics +=
                    ParseDiagnostic(
                        startLine,
                        "missing-timing",
                        "block has an index but no timing line",
                    )
                continue
            }
            val timingLine = blockLines[cursor].trim()
            val match = TIMING_PATTERN.matchEntire(timingLine)
            if (match == null) {
                diagnostics +=
                    ParseDiagnostic(
                        startLine + cursor,
                        "bad-timing-line",
                        "cannot parse timing: '$timingLine'",
                    )
                continue
            }
            val startMs = Timecodes.parse(match.groupValues[1])
            val endMs = Timecodes.parse(match.groupValues[2])
            if (startMs == null || endMs == null) {
                diagnostics +=
                    ParseDiagnostic(
                        startLine + cursor,
                        "bad-timestamp",
                        "cannot parse timestamps in '$timingLine'",
                    )
                continue
            }
            if (timingLine.contains('.') && !timingLine.contains(',')) {
                diagnostics +=
                    ParseDiagnostic(
                        startLine + cursor,
                        "dot-milliseconds",
                        "SRT timestamps should use ',' before milliseconds",
                    )
            }
            val trailing = match.groupValues[3].trim()
            val settings = mutableMapOf<String, String>()
            if (trailing.isNotEmpty()) {
                val coords = COORD_PATTERN.find(trailing)
                if (coords != null) {
                    settings["x1"] = coords.groupValues[1]
                    settings["x2"] = coords.groupValues[2]
                    settings["y1"] = coords.groupValues[3]
                    settings["y2"] = coords.groupValues[4]
                } else {
                    diagnostics +=
                        ParseDiagnostic(
                            startLine + cursor,
                            "trailing-timing-junk",
                            "ignored '$trailing' after end time",
                        )
                }
            }
            val textLines = blockLines.drop(cursor + 1)
            if (textLines.isEmpty()) {
                diagnostics +=
                    ParseDiagnostic(
                        startLine + cursor,
                        "empty-cue-text",
                        "cue has no text lines",
                    )
                continue
            }
            var text = textLines.joinToString("\n") { it.trimEnd() }
            var speaker: String? = null
            if (extractSpeakers) {
                val speakerMatch =
                    Regex("""^([A-ZÁÉÍÓÚÑ][A-ZÁÉÍÓÚÑ0-9 ]{1,30}):\s*(.*)$""")
                        .find(text.lineSequence().first())
                if (speakerMatch != null) {
                    speaker =
                        speakerMatch.groupValues[1]
                            .trim()
                            .lowercase()
                            .replaceFirstChar { it.uppercase() }
                    val rest = text.lineSequence().drop(1).joinToString("\n")
                    text = speakerMatch.groupValues[2] +
                        if (rest.isEmpty()) "" else "\n$rest"
                }
            }
            if (endMs < startMs) {
                diagnostics +=
                    ParseDiagnostic(
                        startLine + cursor,
                        "end-before-start",
                        "end ${Timecodes.formatSrt(endMs)} before start ${Timecodes.formatSrt(startMs)}; swapped",
                    )
                cues += SubtitleCue(endMs, startMs, text, speaker, settings = settings)
            } else {
                if (endMs == startMs) {
                    diagnostics +=
                        ParseDiagnostic(
                            startLine + cursor,
                            "zero-duration",
                            "cue has zero duration",
                        )
                }
                cues += SubtitleCue(startMs, endMs, text, speaker, settings = settings)
            }
        }
        if (cues.isEmpty() && normalized.isNotBlank()) {
            diagnostics += ParseDiagnostic(1, "no-cues", "no cues could be parsed")
        }
        val unsorted = cues.zipWithNext().any { (a, b) -> b.startMs < a.startMs }
        if (unsorted) {
            diagnostics += ParseDiagnostic(1, "cues-out-of-order", "cues sorted by start time")
        }
        return SubtitleParseResult(SubtitleTrack(locale, cues), diagnostics)
    }

    private fun splitBlocks(content: String): List<Pair<Int, List<String>>> {
        val blocks = mutableListOf<Pair<Int, List<String>>>()
        var current = mutableListOf<String>()
        var currentStart = 1
        content.lines().forEachIndexed { index, line ->
            if (line.isBlank()) {
                if (current.isNotEmpty()) {
                    blocks += currentStart to current
                    current = mutableListOf()
                }
            } else {
                if (current.isEmpty()) currentStart = index + 1
                current += line
            }
        }
        if (current.isNotEmpty()) blocks += currentStart to current
        return blocks
    }

    /**
     * Serializes [track] as canonical SRT. [includeSpeakers] writes
     * `NAME:` prefixes; [stripMarkup] removes tags for players that
     * would show them literally.
     */
    fun serialize(
        track: SubtitleTrack,
        includeSpeakers: Boolean = false,
        stripMarkup: Boolean = false,
    ): String {
        val out = StringBuilder()
        track.cues.forEachIndexed { index, cue ->
            out.append(index + 1).append('\n')
            out
                .append(Timecodes.formatSrt(cue.startMs))
                .append(" --> ")
                .append(Timecodes.formatSrt(cue.endMs))
            val coords = listOf("x1", "x2", "y1", "y2").map { cue.settings[it] }
            if (coords.all { it != null }) {
                out
                    .append(" X1:")
                    .append(coords[0])
                    .append(" X2:")
                    .append(coords[1])
                    .append(" Y1:")
                    .append(coords[2])
                    .append(" Y2:")
                    .append(coords[3])
            }
            out.append('\n')
            var text = cue.text
            if (stripMarkup) text = SubtitleMarkup.strip(text)
            val speaker = cue.speaker
            if (includeSpeakers && speaker != null) {
                text = "${speaker.uppercase()}: $text"
            }
            out.append(text).append("\n\n")
        }
        return out.toString()
    }

    /** True when [content] looks like SRT (a timing line with `,mmm`). */
    fun looksLikeSrt(content: String): Boolean =
        content.lineSequence().take(20).any {
            it.contains("-->") && Regex("""\d,\d{3}""").containsMatchIn(it)
        }
}
