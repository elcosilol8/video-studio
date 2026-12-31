package com.rotalex.videostudio.core.engine.a11y

/** Subtitle file formats supported for export/import. */
enum class SubtitleFormat { WEBVTT, SRT }

/** A parsed subtitle file: cues plus any header metadata. */
data class SubtitleFile(
    val format: SubtitleFormat,
    val cues: List<CaptionCue>,
    val metadata: Map<String, String>,
)

/**
 * WebVTT and SRT serialisation for caption tracks.
 *
 * Writers are deterministic (stable ordering, LF newlines, no trailing
 * spaces) so exported files diff cleanly in version control. Parsers accept
 * the common real-world variations: BOM, CRLF, cue identifiers, VTT cue
 * settings, NOTE/STYLE blocks, and comma or dot millisecond separators.
 */
object SubtitleExport {
    /** Formats milliseconds as a WebVTT timestamp `HH:MM:SS.mmm`. */
    fun vttTimestamp(ms: Long): String = timestamp(ms, '.')

    /** Formats milliseconds as an SRT timestamp `HH:MM:SS,mmm`. */
    fun srtTimestamp(ms: Long): String = timestamp(ms, ',')

    private fun timestamp(
        ms: Long,
        separator: Char,
    ): String {
        require(ms >= 0L) { "timestamp must be >= 0" }
        val hours = ms / 3_600_000L
        val minutes = (ms % 3_600_000L) / 60_000L
        val seconds = (ms % 60_000L) / 1_000L
        val millis = ms % 1_000L
        return "%02d:%02d:%02d%c%03d".format(hours, minutes, seconds, separator, millis)
    }

    /** Parses `HH:MM:SS.mmm`, `MM:SS.mmm` or SRT comma variants to ms. */
    fun parseTimestamp(text: String): Long {
        val cleaned = text.trim().replace(',', '.')
        val parts = cleaned.split(":")
        require(parts.size in 2..3) { "bad timestamp: $text" }
        val secondsPart = parts.last().split(".")
        require(secondsPart.size == 2) { "timestamp needs milliseconds: $text" }
        val hours = if (parts.size == 3) parts[0].toLong() else 0L
        val minutes = parts[parts.size - 2].toLong()
        val seconds = secondsPart[0].toLong()
        val millis = secondsPart[1].padEnd(3, '0').take(3).toLong()
        require(minutes in 0..59 && seconds in 0..59) { "timestamp component out of range: $text" }
        return ((hours * 60 + minutes) * 60 + seconds) * 1_000L + millis
    }

    /** Serialises cues as WebVTT, with optional header metadata. */
    fun toWebVtt(
        cues: List<CaptionCue>,
        metadata: Map<String, String> = emptyMap(),
    ): String {
        val out = StringBuilder("WEBVTT")
        for ((key, value) in metadata.toSortedMap()) out.append("\n$key: $value")
        out.append("\n")
        for (cue in cues.sortedBy { it.range.startMs }) {
            out.append("\n${cue.index + 1}\n")
            out.append("${vttTimestamp(cue.range.startMs)} --> ${vttTimestamp(cue.range.endMs)}\n")
            out.append(escapeVtt(cue.text)).append("\n")
        }
        return out.toString()
    }

    /** Serialises cues as SRT. */
    fun toSrt(cues: List<CaptionCue>): String {
        val out = StringBuilder()
        for ((position, cue) in cues.sortedBy { it.range.startMs }.withIndex()) {
            if (position > 0) out.append("\n")
            out.append("${position + 1}\n")
            out.append("${srtTimestamp(cue.range.startMs)} --> ${srtTimestamp(cue.range.endMs)}\n")
            out.append(cue.text).append("\n")
        }
        return out.toString()
    }

    private fun escapeVtt(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun unescapeVtt(text: String): String =
        text
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace(Regex("<[^>]+>"), "")

    /** Detects format from content and parses it. */
    fun parse(content: String): SubtitleFile {
        val cleaned = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        return if (cleaned.trimStart().startsWith("WEBVTT")) parseWebVtt(cleaned) else parseSrt(cleaned)
    }

    /** Parses WebVTT content. */
    fun parseWebVtt(content: String): SubtitleFile {
        val cleaned = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val blocks = cleaned.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
        val metadata = mutableMapOf<String, String>()
        val cues = mutableListOf<CaptionCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }
            val first = lines.first()
            when {
                first.startsWith("WEBVTT") -> {
                    for (line in lines.drop(1)) {
                        val colon = line.indexOf(':')
                        if (colon > 0) metadata[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
                    }
                }
                first.startsWith("NOTE") || first.startsWith("STYLE") || first.startsWith("REGION") -> Unit
                else -> {
                    val timingIndex = lines.indexOfFirst { it.contains("-->") }
                    if (timingIndex < 0) continue
                    val cue = parseCueBlock(lines, timingIndex, cues.size, vtt = true)
                    if (cue != null) cues += cue
                }
            }
        }
        return SubtitleFile(SubtitleFormat.WEBVTT, cues, metadata)
    }

    /** Parses SRT content. */
    fun parseSrt(content: String): SubtitleFile {
        val cleaned = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val blocks = cleaned.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
        val cues = mutableListOf<CaptionCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }
            val timingIndex = lines.indexOfFirst { it.contains("-->") }
            if (timingIndex < 0) continue
            val cue = parseCueBlock(lines, timingIndex, cues.size, vtt = false)
            if (cue != null) cues += cue
        }
        return SubtitleFile(SubtitleFormat.SRT, cues, emptyMap())
    }

    private fun parseCueBlock(
        lines: List<String>,
        timingIndex: Int,
        index: Int,
        vtt: Boolean,
    ): CaptionCue? {
        val timing = lines[timingIndex]
        val arrow = timing.indexOf("-->")
        val startText = timing.substring(0, arrow).trim()
        val rest = timing.substring(arrow + 3).trim()
        val endText = rest.split(Regex("\\s+")).first()
        val start = runCatching { parseTimestamp(startText) }.getOrNull() ?: return null
        val end = runCatching { parseTimestamp(endText) }.getOrNull() ?: return null
        if (end < start) return null
        val textLines =
            lines
                .drop(timingIndex + 1)
                .map { if (vtt) unescapeVtt(it) else it.replace(Regex("<[^>]+>"), "") }
                .filter { it.isNotBlank() }
        if (textLines.isEmpty()) return null
        return CaptionCue(index, TimeRange(start, end), textLines)
    }

    /**
     * Shifts every cue by [deltaMs] (negative shifts clamp at zero and may
     * shorten the first cues). Used to sync tracks to a trimmed master.
     */
    fun shift(
        cues: List<CaptionCue>,
        deltaMs: Long,
    ): List<CaptionCue> =
        cues.map { cue ->
            val start = maxOf(0L, cue.range.startMs + deltaMs)
            val end = maxOf(start, cue.range.endMs + deltaMs)
            cue.copy(range = TimeRange(start, end))
        }

    /** Scales cue timings by [factor] (e.g. 25fps to 23.976fps conversion). */
    fun scale(
        cues: List<CaptionCue>,
        factor: Double,
    ): List<CaptionCue> {
        require(factor > 0.0) { "factor must be positive" }
        return cues.map { cue ->
            cue.copy(
                range =
                    TimeRange(
                        (cue.range.startMs * factor).toLong(),
                        (cue.range.endMs * factor).toLong(),
                    ),
            )
        }
    }

    /** Frame-rate conversion factor between two frame rates. */
    fun frameRateFactor(
        fromFps: Double,
        toFps: Double,
    ): Double {
        require(fromFps > 0 && toFps > 0) { "fps must be positive" }
        return fromFps / toFps
    }

    /**
     * Validates a track for export: monotonic starts, no overlaps beyond
     * [allowedOverlapMs], positive durations, non-empty text.
     */
    fun validate(
        cues: List<CaptionCue>,
        allowedOverlapMs: Long = 0L,
    ): List<String> {
        val problems = mutableListOf<String>()
        val sorted = cues.sortedBy { it.range.startMs }
        for ((position, cue) in sorted.withIndex()) {
            if (cue.range.durationMs <= 0L) problems += "cue ${cue.index} has non-positive duration"
            if (cue.text.isBlank()) problems += "cue ${cue.index} has empty text"
            if (position > 0) {
                val previous = sorted[position - 1]
                val overlap = previous.range.endMs - cue.range.startMs
                if (overlap > allowedOverlapMs) {
                    problems += "cue ${cue.index} overlaps previous by ${overlap}ms"
                }
            }
        }
        return problems
    }
}
