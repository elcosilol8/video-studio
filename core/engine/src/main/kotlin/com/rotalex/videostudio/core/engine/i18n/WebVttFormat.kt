package com.rotalex.videostudio.core.engine.i18n

/**
 * WebVTT parsing and serialization: header, NOTE / STYLE / REGION blocks,
 * cue identifiers, cue settings (align, position, line, size, vertical),
 * voice spans `<v Speaker>`, class spans and timestamp tags for karaoke.
 *
 * The model keeps style/region blocks verbatim so a round trip does not
 * lose author styling; caption styling generation lives in
 * CaptionStyling.kt.
 */

/** A WebVTT REGION block, kept as parsed key/value pairs. */
data class VttRegion(
    val id: String?,
    val settings: Map<String, String>,
) {
    /** Serializes back to a REGION block. */
    fun serialize(): String =
        buildString {
            append("REGION\n")
            if (id != null) append("id:").append(id).append('\n')
            for ((key, value) in settings) {
                if (key == "id") continue
                append(key).append(':').append(value).append('\n')
            }
        }
}

/** A parsed WebVTT file: track plus the non-cue blocks. */
data class WebVttFile(
    val track: SubtitleTrack,
    val headerComment: String? = null,
    val styles: List<String> = emptyList(),
    val regions: List<VttRegion> = emptyList(),
    val notes: List<String> = emptyList(),
    val diagnostics: List<ParseDiagnostic> = emptyList(),
)

/** Parsed cue settings with typed accessors over the raw map. */
data class VttCueSettings(
    val raw: Map<String, String> = emptyMap(),
) {
    /** `align:start|center|end|left|right`, default center. */
    val align: String get() = raw["align"] ?: "center"

    /** `position:NN%` as a fraction, null when unset. */
    val positionPercent: Double?
        get() = raw["position"]?.substringBefore(',')?.removeSuffix("%")?.toDoubleOrNull()

    /** `size:NN%` as a fraction, null when unset. */
    val sizePercent: Double?
        get() = raw["size"]?.removeSuffix("%")?.toDoubleOrNull()

    /** `line:NN` (line number) or `line:NN%`; raw value kept. */
    val line: String? get() = raw["line"]

    /** `vertical:rl|lr` for vertical text, null for horizontal. */
    val vertical: String? get() = raw["vertical"]

    /** `region:id` reference, null when unset. */
    val region: String? get() = raw["region"]

    /** Settings string for the timing line, stable key order. */
    fun serialize(): String {
        val order = listOf("region", "vertical", "line", "position", "size", "align")
        val parts = mutableListOf<String>()
        for (key in order) raw[key]?.let { parts += "$key:$it" }
        for ((key, value) in raw) {
            if (key !in order) parts += "$key:$value"
        }
        return parts.joinToString(" ")
    }

    companion object {
        /** Parses the settings tail of a timing line. */
        fun parse(tail: String): VttCueSettings {
            val map = LinkedHashMap<String, String>()
            for (piece in tail.trim().split(Regex("\\s+"))) {
                if (piece.isEmpty()) continue
                val colon = piece.indexOf(':')
                if (colon > 0) {
                    map[piece.substring(0, colon)] = piece.substring(colon + 1)
                }
            }
            return VttCueSettings(map)
        }

        /** Bottom-center default used by most players. */
        val BOTTOM_CENTER = VttCueSettings(mapOf("align" to "center"))

        /** Top-center, for forced narrative / signs. */
        val TOP_CENTER =
            VttCueSettings(
                mapOf("align" to "center", "line" to "5%"),
            )
    }
}

object WebVttFormat {
    private val TIMING_PATTERN =
        Regex(
            """(\d{1,2}:\d{2}(?::\d{2})?[,.]\d{1,3})\s*-->\s*""" +
                """(\d{1,2}:\d{2}(?::\d{2})?[,.]\d{1,3})(.*)""",
        )

    private val TIMESTAMP_TAG = Regex("""<(\d{1,2}:\d{2}(?::\d{2})?\.\d{3})>""")

    /** True when [content] starts with the WEBVTT signature. */
    fun looksLikeVtt(content: String): Boolean = content.removePrefix("").trimStart().startsWith("WEBVTT")

    /**
     * Parses [content]. A missing signature is a diagnostic, not a
     * failure, when cue blocks are otherwise readable.
     */
    fun parse(
        content: String,
        locale: LanguageTag,
    ): WebVttFile {
        val diagnostics = mutableListOf<ParseDiagnostic>()
        val normalized = content.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.lines()
        var index = 0
        var headerComment: String? = null
        if (lines.isNotEmpty() && lines[0].startsWith("WEBVTT")) {
            headerComment =
                lines[0]
                    .removePrefix("WEBVTT")
                    .trim()
                    .removePrefix("-")
                    .trim()
                    .ifEmpty { null }
            index = 1
            // Header metadata lines until the first blank line.
            val metadata = mutableListOf<String>()
            while (index < lines.size && lines[index].isNotBlank()) {
                metadata += lines[index]
                index++
            }
            if (metadata.isNotEmpty() && headerComment == null) {
                headerComment = metadata.joinToString("\n")
            }
        } else {
            diagnostics +=
                ParseDiagnostic(
                    1,
                    "missing-signature",
                    "file does not start with WEBVTT",
                )
        }

        val styles = mutableListOf<String>()
        val regions = mutableListOf<VttRegion>()
        val notes = mutableListOf<String>()
        val cues = mutableListOf<SubtitleCue>()

        while (index < lines.size) {
            // Skip blank separators.
            while (index < lines.size && lines[index].isBlank()) index++
            if (index >= lines.size) break
            val blockStart = index + 1
            val block = mutableListOf<String>()
            while (index < lines.size && lines[index].isNotBlank()) {
                block += lines[index]
                index++
            }
            if (block.isEmpty()) continue
            val head = block[0].trim()
            when {
                head == "NOTE" || head.startsWith("NOTE ") || head.startsWith("NOTE\t") -> {
                    val first = head.removePrefix("NOTE").trim()
                    notes += (listOf(first) + block.drop(1)).joinToString("\n").trim()
                }
                head == "STYLE" -> {
                    styles += block.drop(1).joinToString("\n")
                }
                head == "REGION" -> {
                    val settings = LinkedHashMap<String, String>()
                    for (line in block.drop(1)) {
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            settings[line.substring(0, colon).trim()] =
                                line.substring(colon + 1).trim()
                        }
                    }
                    regions += VttRegion(settings["id"], settings)
                }
                else -> {
                    val cue = parseCueBlock(block, blockStart, diagnostics)
                    if (cue != null) cues += cue
                }
            }
        }
        if (cues.isEmpty() && normalized.isNotBlank()) {
            diagnostics += ParseDiagnostic(1, "no-cues", "no cues could be parsed")
        }
        return WebVttFile(
            track = SubtitleTrack(locale, cues),
            headerComment = headerComment,
            styles = styles,
            regions = regions,
            notes = notes,
            diagnostics = diagnostics,
        )
    }

    private fun parseCueBlock(
        block: List<String>,
        blockStartLine: Int,
        diagnostics: MutableList<ParseDiagnostic>,
    ): SubtitleCue? {
        var cursor = 0
        var identifier: String? = null
        if (!block[0].contains("-->")) {
            identifier = block[0].trim()
            cursor = 1
        }
        if (cursor >= block.size) {
            diagnostics +=
                ParseDiagnostic(
                    blockStartLine,
                    "missing-timing",
                    "cue identifier without timing line",
                )
            return null
        }
        val timingLine = block[cursor].trim()
        val match = TIMING_PATTERN.matchEntire(timingLine)
        if (match == null) {
            diagnostics +=
                ParseDiagnostic(
                    blockStartLine + cursor,
                    "bad-timing-line",
                    "cannot parse timing: '$timingLine'",
                )
            return null
        }
        val startMs = Timecodes.parse(match.groupValues[1])
        val endMs = Timecodes.parse(match.groupValues[2])
        if (startMs == null || endMs == null) {
            diagnostics +=
                ParseDiagnostic(
                    blockStartLine + cursor,
                    "bad-timestamp",
                    "cannot parse timestamps in '$timingLine'",
                )
            return null
        }
        if (timingLine.contains(',')) {
            diagnostics +=
                ParseDiagnostic(
                    blockStartLine + cursor,
                    "comma-milliseconds",
                    "WebVTT timestamps should use '.' before milliseconds",
                )
        }
        val settings = VttCueSettings.parse(match.groupValues[3])
        val textLines = block.drop(cursor + 1)
        if (textLines.isEmpty()) {
            diagnostics +=
                ParseDiagnostic(
                    blockStartLine + cursor,
                    "empty-cue-text",
                    "cue has no payload",
                )
            return null
        }
        var text = textLines.joinToString("\n")
        var speaker = SubtitleMarkup.voiceSpeaker(text)
        if (speaker != null) {
            // Lift the voice span into metadata and keep clean text.
            text =
                text
                    .replace(Regex("""<v\s+[^>]+>"""), "")
                    .replace("</v>", "")
                    .trim()
        }
        val styleRef = settings.region
        return if (endMs < startMs) {
            diagnostics +=
                ParseDiagnostic(
                    blockStartLine + cursor,
                    "end-before-start",
                    "timestamps swapped",
                )
            SubtitleCue(endMs, startMs, text, speaker, identifier, styleRef, settings.raw)
        } else {
            SubtitleCue(startMs, endMs, text, speaker, identifier, styleRef, settings.raw)
        }
    }

    /**
     * Serializes a track as WebVTT. Speakers become `<v Name>` spans when
     * [voiceSpans] is set; cue settings and identifiers are preserved.
     */
    fun serialize(
        track: SubtitleTrack,
        headerComment: String? = null,
        styles: List<String> = emptyList(),
        regions: List<VttRegion> = emptyList(),
        voiceSpans: Boolean = true,
    ): String {
        val out = StringBuilder()
        out.append("WEBVTT")
        if (headerComment != null) out.append(" - ").append(headerComment)
        out.append("\n\n")
        for (region in regions) {
            out.append(region.serialize()).append('\n')
        }
        for (style in styles) {
            out.append("STYLE\n").append(style).append("\n\n")
        }
        for (cue in track.cues) {
            if (cue.identifier != null) out.append(cue.identifier).append('\n')
            out
                .append(Timecodes.formatVtt(cue.startMs))
                .append(" --> ")
                .append(Timecodes.formatVtt(cue.endMs))
            val settings = VttCueSettings(cue.settings).serialize()
            if (settings.isNotEmpty()) out.append(' ').append(settings)
            out.append('\n')
            if (voiceSpans && cue.speaker != null) {
                out
                    .append("<v ")
                    .append(cue.speaker)
                    .append('>')
                    .append(cue.text)
                    .append("</v>")
            } else {
                out.append(cue.text)
            }
            out.append("\n\n")
        }
        return out.toString()
    }

    /** Serializes a whole parsed file back, preserving blocks. */
    fun serialize(file: WebVttFile): String = serialize(file.track, file.headerComment, file.styles, file.regions)

    /**
     * Karaoke timestamp tags inside a cue payload:
     * `word <00:00:01.500>word ...` -> (timeMs, following text) pairs.
     * The first pair uses the cue start for text before the first tag.
     */
    fun karaokeSegments(cue: SubtitleCue): List<Pair<Long, String>> {
        val segments = mutableListOf<Pair<Long, String>>()
        var lastTime = cue.startMs
        var lastIndex = 0
        for (match in TIMESTAMP_TAG.findAll(cue.text)) {
            val before = cue.text.substring(lastIndex, match.range.first)
            if (before.isNotEmpty() || segments.isEmpty()) {
                segments += lastTime to SubtitleMarkup.strip(before)
            }
            lastTime = Timecodes.parse(match.groupValues[1]) ?: lastTime
            lastIndex = match.range.last + 1
        }
        val tail = cue.text.substring(lastIndex)
        if (tail.isNotEmpty() || segments.isEmpty()) {
            segments += lastTime to SubtitleMarkup.strip(tail)
        }
        return segments
    }

    /** Builds a karaoke payload from word timings inside [cue]. */
    fun karaokePayload(
        cue: SubtitleCue,
        wordStartsMs: List<Long>,
    ): String {
        val words = cue.plainOneLine.split(' ').filter { it.isNotEmpty() }
        require(wordStartsMs.size == words.size) {
            "word timings ${wordStartsMs.size} != words ${words.size}"
        }
        val out = StringBuilder()
        words.forEachIndexed { index, word ->
            if (index > 0) {
                out.append(" <").append(Timecodes.formatVtt(wordStartsMs[index])).append("> ")
            }
            out.append(word)
        }
        return out.toString()
    }
}

/** Conversions between subtitle formats, timing-preserving. */
object SubtitleConvert {
    /** SRT text -> WebVTT text for [locale]. */
    fun srtToVtt(
        srt: String,
        locale: LanguageTag,
    ): String {
        val parsed = SrtFormat.parse(srt, locale)
        return WebVttFormat.serialize(parsed.track)
    }

    /** WebVTT text -> SRT text for [locale]. */
    fun vttToSrt(
        vtt: String,
        locale: LanguageTag,
    ): String {
        val parsed = WebVttFormat.parse(vtt, locale)
        return SrtFormat.serialize(parsed.track)
    }

    /**
     * Detects the format of [content] by signature / timing style and
     * parses it. Returns null when neither shape is recognisable.
     */
    fun parseAny(
        content: String,
        locale: LanguageTag,
    ): SubtitleParseResult? =
        when {
            WebVttFormat.looksLikeVtt(content) -> {
                val file = WebVttFormat.parse(content, locale)
                SubtitleParseResult(file.track, file.diagnostics)
            }
            SrtFormat.looksLikeSrt(content) -> SrtFormat.parse(content, locale)
            content.contains("-->") -> {
                // Timing lines without a signature: try WebVTT shape first.
                val file = WebVttFormat.parse(content, locale)
                if (file.track.isEmpty()) {
                    SrtFormat.parse(content, locale)
                } else {
                    SubtitleParseResult(file.track, file.diagnostics)
                }
            }
            else -> null
        }
}
