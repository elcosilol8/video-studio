package com.rotalex.videostudio.core.engine.engine2.sync

import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate

/**
 * Caption sidecar export (WebVTT / SRT / ASS) from frame-exact cues, plus
 * a WebVTT parser for round-tripping. Times derive from the rational
 * frame rate; no floating-point drift in cue boundaries.
 */
object CaptionExport {
    fun toWebVtt(
        cues: List<Cue>,
        frameRate: FrameRate,
    ): String =
        buildString {
            appendLine("WEBVTT")
            appendLine()
            for (cue in cues.sortedBy { it.startFrame }) {
                appendLine("${vttTime(cue.startFrame, frameRate)} --> ${vttTime(cue.endFrame, frameRate)}")
                appendLine(cue.text)
                appendLine()
            }
        }

    fun toSrt(
        cues: List<Cue>,
        frameRate: FrameRate,
    ): String =
        buildString {
            cues.sortedBy { it.startFrame }.forEachIndexed { index, cue ->
                appendLine(index + 1)
                appendLine("${srtTime(cue.startFrame, frameRate)} --> ${srtTime(cue.endFrame, frameRate)}")
                appendLine(cue.text)
                appendLine()
            }
        }

    fun toAss(
        cues: List<Cue>,
        frameRate: FrameRate,
        canvasWidth: Int = 1080,
        canvasHeight: Int = 1920,
        fontSize: Int = 54,
    ): String =
        buildString {
            appendLine("[Script Info]")
            appendLine("Title: video-studio captions")
            appendLine("ScriptType: v4.00+")
            appendLine("PlayResX: $canvasWidth")
            appendLine("PlayResY: $canvasHeight")
            appendLine()
            appendLine("[V4+ Styles]")
            appendLine(
                "Format: Name, Fontname, Fontsize, PrimaryColour, OutlineColour, " +
                    "Bold, Outline, Shadow, Alignment, MarginV",
            )
            appendLine("Style: Default,Arial,$fontSize,&H00FFFFFF,&H00000000,-1,3,0,2,${canvasHeight / 8}")
            appendLine()
            appendLine("[Events]")
            appendLine("Format: Layer, Start, End, Style, Text")
            for (cue in cues.sortedBy { it.startFrame }) {
                val text = cue.text.replace("\n", "\\N")
                appendLine(
                    "Dialogue: 0,${assTime(cue.startFrame, frameRate)}," +
                        "${assTime(cue.endFrame, frameRate)},Default,$text",
                )
            }
        }

    private fun frameMillis(
        frame: Long,
        frameRate: FrameRate,
    ): Long = frameRate.frameToMicros(frame) / 1000

    private fun vttTime(
        frame: Long,
        frameRate: FrameRate,
    ): String {
        val millis = frameMillis(frame, frameRate)
        return "%02d:%02d:%02d.%03d".format(
            millis / 3_600_000,
            (millis / 60_000) % 60,
            (millis / 1000) % 60,
            millis % 1000,
        )
    }

    private fun srtTime(
        frame: Long,
        frameRate: FrameRate,
    ): String = vttTime(frame, frameRate).replace('.', ',')

    private fun assTime(
        frame: Long,
        frameRate: FrameRate,
    ): String {
        val millis = frameMillis(frame, frameRate)
        return "%d:%02d:%02d.%02d".format(
            millis / 3_600_000,
            (millis / 60_000) % 60,
            (millis / 1000) % 60,
            (millis % 1000) / 10,
        )
    }

    /** Parse WebVTT back into millisecond cues (frame conversion is caller's). */
    data class TimedCue(
        val startMillis: Long,
        val endMillis: Long,
        val lines: List<String>,
    )

    fun parseWebVtt(text: String): List<TimedCue> {
        val cues = mutableListOf<TimedCue>()
        val blocks = text.trim().split(Regex("\\n\\s*\\n"))
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val timingIndex = lines.indexOfFirst { "-->" in it }
            if (timingIndex < 0) continue
            val parts = lines[timingIndex].split("-->").map { it.trim() }
            if (parts.size != 2) continue
            val start = parseVttTime(parts[0]) ?: continue
            val end = parseVttTime(parts[1].split(" ").first()) ?: continue
            val cueLines = lines.drop(timingIndex + 1)
            if (cueLines.isNotEmpty()) cues += TimedCue(start, end, cueLines)
        }
        return cues
    }

    private fun parseVttTime(text: String): Long? {
        val match =
            Regex("""(?:(\d+):)?(\d{2}):(\d{2})\.(\d{3})""").matchEntire(text)
                ?: return null
        val (hours, minutes, seconds, millis) = match.destructured
        return (hours.toLongOrNull() ?: 0) * 3_600_000 +
            minutes.toLong() * 60_000 + seconds.toLong() * 1000 + millis.toLong()
    }
}
