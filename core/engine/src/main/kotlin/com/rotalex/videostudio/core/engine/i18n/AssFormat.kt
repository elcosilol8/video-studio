package com.rotalex.videostudio.core.engine.i18n

/**
 * Advanced SubStation Alpha (.ass) export and subset parsing: script
 * info, V4+ styles and dialogue events. ASS is the styling-rich target
 * for burned-in captions; parsing covers the fields this package emits
 * plus common third-party files, with override tags stripped to text.
 */
object AssFormat {
    /** Serializes [track] with [styles] at the given play resolution. */
    fun serialize(
        track: SubtitleTrack,
        styles: List<CaptionStyle> = listOf(CaptionStyle.BROADCAST),
        playResX: Int = 1920,
        playResY: Int = 1080,
        title: String = track.title ?: "video-studio",
        karaoke: Boolean = false,
    ): String {
        require(styles.isNotEmpty()) { "at least one style is required" }
        val out = StringBuilder()
        out.append("[Script Info]\n")
        out.append("Title: ").append(title).append('\n')
        out.append("ScriptType: v4.00+\n")
        out.append("PlayResX: ").append(playResX).append('\n')
        out.append("PlayResY: ").append(playResY).append('\n')
        out.append("WrapStyle: 0\n")
        out.append("ScaledBorderAndShadow: yes\n\n")
        out.append("[V4+ Styles]\n")
        out.append(
            "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, " +
                "OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, " +
                "ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, " +
                "Alignment, MarginL, MarginR, MarginV, Encoding\n",
        )
        for (style in styles) {
            out.append(style.toAssStyleLine(playResY)).append('\n')
        }
        out.append("\n[Events]\n")
        out.append(
            "Format: Layer, Start, End, Style, Name, MarginL, MarginR, " +
                "MarginV, Effect, Text\n",
        )
        for (cue in track.cues) {
            val styleName =
                cue.styleRef?.takeIf { ref ->
                    styles.any { it.name == ref }
                } ?: styles[0].name
            val text =
                if (karaoke) {
                    Karaoke.assPayload(cue)
                } else {
                    cue.text
                        .replace("\n", "\\N")
                        .replace("<i>", "{\\i1}")
                        .replace("</i>", "{\\i0}")
                        .replace("<b>", "{\\b1}")
                        .replace("</b>", "{\\b0}")
                        .replace("<u>", "{\\u1}")
                        .replace("</u>", "{\\u0}")
                }
            out
                .append("Dialogue: 0,")
                .append(Timecodes.formatAss(cue.startMs))
                .append(',')
                .append(Timecodes.formatAss(cue.endMs))
                .append(',')
                .append(styleName)
                .append(',')
                .append(cue.speaker ?: "")
                .append(",0,0,0,,")
                .append(text)
                .append('\n')
        }
        return out.toString()
    }

    /** Parsed ASS file: track, style names, play resolution, diagnostics. */
    data class AssFile(
        val track: SubtitleTrack,
        val styleNames: List<String>,
        val playResX: Int?,
        val playResY: Int?,
        val title: String?,
        val diagnostics: List<ParseDiagnostic>,
    )

    /**
     * Parses dialogue events and style names. Override blocks `{...}`
     * are stripped (karaoke `\k` timings are lost to plain text; the
     * cue timing remains).
     */
    fun parse(
        content: String,
        locale: LanguageTag,
    ): AssFile {
        val diagnostics = mutableListOf<ParseDiagnostic>()
        val cues = mutableListOf<SubtitleCue>()
        val styleNames = mutableListOf<String>()
        var playResX: Int? = null
        var playResY: Int? = null
        var title: String? = null
        var section = ""
        var eventFormat: List<String> =
            listOf(
                "Layer",
                "Start",
                "End",
                "Style",
                "Name",
                "MarginL",
                "MarginR",
                "MarginV",
                "Effect",
                "Text",
            )
        var styleFormat: List<String> = emptyList()

        val normalized = content.removePrefix("").replace("\r\n", "\n").replace('\r', '\n')
        normalized.lines().forEachIndexed { lineIndex, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(";")) return@forEachIndexed
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.lowercase()
                return@forEachIndexed
            }
            when {
                section == "[script info]" -> {
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).trim().lowercase()
                        val value = line.substring(colon + 1).trim()
                        when (key) {
                            "title" -> title = value
                            "playresx" -> playResX = value.toIntOrNull()
                            "playresy" -> playResY = value.toIntOrNull()
                        }
                    }
                }
                section == "[v4+ styles]" || section == "[v4 styles]" -> {
                    if (line.startsWith("Format:")) {
                        styleFormat =
                            line
                                .removePrefix("Format:")
                                .split(',')
                                .map { it.trim() }
                    } else if (line.startsWith("Style:")) {
                        val fields =
                            splitFields(
                                line.removePrefix("Style:").trim(),
                                styleFormat.size.coerceAtLeast(1),
                            )
                        val nameIndex =
                            styleFormat
                                .indexOfFirst {
                                    it.equals("Name", ignoreCase = true)
                                }.coerceAtLeast(0)
                        fields.getOrNull(nameIndex)?.let { styleNames += it.trim() }
                    }
                }
                section == "[events]" -> {
                    if (line.startsWith("Format:")) {
                        eventFormat =
                            line
                                .removePrefix("Format:")
                                .split(',')
                                .map { it.trim() }
                    } else if (line.startsWith("Dialogue:")) {
                        val cue =
                            parseDialogue(
                                line.removePrefix("Dialogue:").trim(),
                                eventFormat,
                                lineIndex + 1,
                                diagnostics,
                            )
                        if (cue != null) cues += cue
                    } else if (line.startsWith("Comment:")) {
                        diagnostics +=
                            ParseDiagnostic(
                                lineIndex + 1,
                                "comment-event",
                                "comment event skipped",
                            )
                    }
                }
            }
        }
        if (cues.isEmpty() && normalized.isNotBlank()) {
            diagnostics += ParseDiagnostic(1, "no-cues", "no dialogue events parsed")
        }
        return AssFile(
            track = SubtitleTrack(locale, cues, title),
            styleNames = styleNames,
            playResX = playResX,
            playResY = playResY,
            title = title,
            diagnostics = diagnostics,
        )
    }

    private fun splitFields(
        text: String,
        expected: Int,
    ): List<String> {
        if (expected <= 1) return listOf(text)
        val fields = mutableListOf<String>()
        var rest = text
        repeat(expected - 1) {
            val comma = rest.indexOf(',')
            if (comma < 0) {
                fields += rest
                rest = ""
            } else {
                fields += rest.substring(0, comma)
                rest = rest.substring(comma + 1)
            }
        }
        fields += rest
        return fields
    }

    private fun parseDialogue(
        payload: String,
        format: List<String>,
        lineNumber: Int,
        diagnostics: MutableList<ParseDiagnostic>,
    ): SubtitleCue? {
        val fields = splitFields(payload, format.size)

        fun field(name: String): String? {
            val index = format.indexOfFirst { it.equals(name, ignoreCase = true) }
            return if (index < 0) null else fields.getOrNull(index)?.trim()
        }
        val startMs = field("Start")?.let { Timecodes.parse(it) }
        val endMs = field("End")?.let { Timecodes.parse(it) }
        if (startMs == null || endMs == null) {
            diagnostics +=
                ParseDiagnostic(
                    lineNumber,
                    "bad-timestamp",
                    "dialogue with unparseable timing",
                )
            return null
        }
        val rawText = field("Text") ?: ""
        val text =
            rawText
                .replace(Regex("""\{[^}]*\}"""), "")
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .replace("\\h", " ")
                .trim()
        if (text.isEmpty()) {
            diagnostics +=
                ParseDiagnostic(
                    lineNumber,
                    "empty-cue-text",
                    "dialogue without visible text",
                )
            return null
        }
        return SubtitleCue(
            startMs = minOf(startMs, endMs),
            endMs = maxOf(startMs, endMs),
            text = text,
            speaker = field("Name")?.ifEmpty { null },
            styleRef = field("Style")?.ifEmpty { null },
        )
    }

    /** True when [content] carries ASS section headers. */
    fun looksLikeAss(content: String): Boolean = content.contains("[Script Info]") || content.contains("[V4+ Styles]")
}
