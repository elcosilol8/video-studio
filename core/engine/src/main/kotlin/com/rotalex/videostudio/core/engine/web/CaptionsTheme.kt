package com.rotalex.videostudio.core.engine.web

import kotlin.math.max
import kotlin.math.min

/** Captions editor model + theme/responsive tokens (#91). */
data class CaptionCue(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speaker: String? = null,
) {
    val durationMs get() = endMs - startMs
    val charsPerSecond: Double get() =
        if (durationMs <= 0) Double.MAX_VALUE else text.length * 1000.0 / durationMs

    fun toJson() =
        jsonObj {
            "id" to id
            "startMs" to startMs
            "endMs" to endMs
            "text" to text
            putIf("speaker", speaker?.let { JsonString(it) })
        }
}

data class CaptionStyle(
    val fontFamily: String = "Inter",
    val fontSizePx: Int = 48,
    val bold: Boolean = true,
    val color: String = "#FFFFFF",
    val background: String = "#000000",
    val backgroundOpacity: Double = 0.55,
    val position: String = "bottom",
    val karaoke: Boolean = true,
    val karaokeColor: String = "#FFC300",
    val maxCharsPerLine: Int = 32,
    val maxLines: Int = 2,
) {
    fun validate(): List<String> {
        val issues = mutableListOf<String>()
        if (fontSizePx !in 12..160) issues += "fontSizePx out of range"
        if (Rgba.parse(color) == null) issues += "invalid color"
        if (Rgba.parse(background) == null) issues += "invalid background"
        if (position !in setOf("top", "center", "bottom")) issues += "invalid position"
        if (maxCharsPerLine !in 10..80) issues += "maxCharsPerLine out of range"
        if (maxLines !in 1..4) issues += "maxLines out of range"
        val fg = Rgba.parse(color)
        val bg = Rgba.parse(background)
        if (fg != null && bg != null && fg.contrastRatio(bg) < 4.5) {
            issues += "caption contrast below WCAG AA"
        }
        return issues
    }
}

object Captions {
    fun validate(
        cues: List<CaptionCue>,
        style: CaptionStyle = CaptionStyle(),
    ): List<String> {
        val issues = mutableListOf<String>()
        val sorted = cues.sortedBy { it.startMs }
        for ((index, cue) in sorted.withIndex()) {
            if (cue.startMs < 0) issues += "cue ${cue.id} starts before 0"
            if (cue.endMs <= cue.startMs) issues += "cue ${cue.id} has no duration"
            if (cue.durationMs < 400) issues += "cue ${cue.id} shorter than 400ms"
            if (cue.durationMs > 7000) issues += "cue ${cue.id} longer than 7s"
            if (cue.charsPerSecond > 21) issues += "cue ${cue.id} reads too fast (${cue.charsPerSecond.toInt()} cps)"
            if (cue.text.isBlank()) issues += "cue ${cue.id} is empty"
            val lines = wrap(cue.text, style.maxCharsPerLine)
            if (lines.size > style.maxLines) issues += "cue ${cue.id} needs ${lines.size} lines"
            if (index > 0 && cue.startMs < sorted[index - 1].endMs) {
                issues += "cue ${cue.id} overlaps previous cue"
            }
        }
        return issues
    }

    fun wrap(
        text: String,
        maxChars: Int,
    ): List<String> {
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        for (word in text.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            if (current.isEmpty()) {
                current.append(word)
            } else if (current.length + 1 + word.length <= maxChars) {
                current.append(' ').append(word)
            } else {
                lines += current.toString()
                current = StringBuilder(word)
            }
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines.ifEmpty { listOf("") }
    }

    /** Splits long cues at word boundaries into readable chunks, timing proportional. */
    fun splitLong(
        cue: CaptionCue,
        maxChars: Int = 64,
        idFor: (Int) -> String,
    ): List<CaptionCue> {
        if (cue.text.length <= maxChars) return listOf(cue)
        val words = cue.text.split(Regex("\\s+"))
        val chunks = mutableListOf<String>()
        var current = StringBuilder()
        for (word in words) {
            if (current.isNotEmpty() && current.length + 1 + word.length > maxChars) {
                chunks += current.toString()
                current = StringBuilder(word)
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(word)
            }
        }
        if (current.isNotEmpty()) chunks += current.toString()
        val totalChars = chunks.sumOf { it.length }.coerceAtLeast(1)
        var cursor = cue.startMs
        return chunks.mapIndexed { index, text ->
            val share =
                if (index == chunks.lastIndex) {
                    cue.endMs - cursor
                } else {
                    cue.durationMs * text.length / totalChars
                }
            val chunk =
                cue.copy(
                    id = idFor(index),
                    startMs = cursor,
                    endMs = cursor + max(400, share),
                    text = text,
                )
            cursor = chunk.endMs
            chunk
        }
    }

    fun shift(
        cues: List<CaptionCue>,
        deltaMs: Long,
    ): List<CaptionCue> =
        cues.map {
            it.copy(
                startMs = max(0, it.startMs + deltaMs),
                endMs = max(0, it.endMs + deltaMs),
            )
        }

    fun cueAt(
        cues: List<CaptionCue>,
        atMs: Long,
    ): CaptionCue? = cues.firstOrNull { atMs in it.startMs until it.endMs }

    /** Karaoke word timing: proportional to word length within the cue. */
    fun wordTimings(cue: CaptionCue): List<Triple<String, Long, Long>> {
        val words = cue.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val total = words.sumOf { it.length + 1 }.toDouble()
        var cursor = cue.startMs.toDouble()
        return words.map { word ->
            val span = cue.durationMs * (word.length + 1) / total
            val start = cursor.toLong()
            cursor += span
            Triple(word, start, min(cue.endMs, cursor.toLong()))
        }
    }

    fun toSrt(cues: List<CaptionCue>): String =
        cues
            .sortedBy { it.startMs }
            .mapIndexed { index, cue ->
                "${index + 1}\n${srtTime(cue.startMs)} --> ${srtTime(cue.endMs)}\n${cue.text}\n"
            }.joinToString("\n")

    fun toVtt(cues: List<CaptionCue>): String =
        "WEBVTT\n\n" +
            cues
                .sortedBy { it.startMs }
                .joinToString("\n") { cue ->
                    "${vttTime(cue.startMs)} --> ${vttTime(cue.endMs)}\n${cue.text}\n"
                }

    fun parseSrt(
        text: String,
        idFor: (Int) -> String,
    ): List<CaptionCue> {
        val cues = mutableListOf<CaptionCue>()
        val blocks = text.replace("\r\n", "\n").split(Regex("\n\\s*\n"))
        for (block in blocks) {
            val lines = block.lines().filter { it.isNotBlank() }
            val timingIndex = lines.indexOfFirst { it.contains("-->") }
            if (timingIndex < 0) continue
            val parts = lines[timingIndex].split("-->").map { it.trim() }
            val start = parseSrtTime(parts[0]) ?: continue
            val end = parseSrtTime(parts[1]) ?: continue
            val body = lines.drop(timingIndex + 1).joinToString("\n")
            cues += CaptionCue(idFor(cues.size), start, end, body)
        }
        return cues
    }

    private fun srtTime(ms: Long): String {
        val h = ms / 3600_000
        val m = (ms / 60_000) % 60
        val s = (ms / 1000) % 60
        val millis = ms % 1000
        return "%02d:%02d:%02d,%03d".format(h, m, s, millis)
    }

    private fun vttTime(ms: Long): String = srtTime(ms).replace(',', '.')

    private fun parseSrtTime(text: String): Long? {
        val parts = text.trim().replace(',', '.').split(':')
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val secParts = parts[2].split('.')
        val s = secParts[0].toLongOrNull() ?: return null
        val millis =
            secParts
                .getOrNull(1)
                ?.padEnd(3, '0')
                ?.take(3)
                ?.toLongOrNull() ?: 0
        return ((h * 60 + m) * 60 + s) * 1000 + millis
    }
}

enum class ThemeMode { LIGHT, DARK, SYSTEM }

enum class Density { COMPACT, COMFORTABLE, SPACIOUS }

data class ThemeTokens(
    val mode: ThemeMode,
    val background: String,
    val surface: String,
    val surfaceMuted: String,
    val text: String,
    val textMuted: String,
    val border: String,
    val accent: String,
    val onAccent: String,
    val danger: String,
    val success: String,
    val warning: String,
    val radiusPx: Int = 10,
    val density: Density = Density.COMFORTABLE,
) {
    fun spacing(step: Int): Int {
        val base =
            when (density) {
                Density.COMPACT -> 3
                Density.COMFORTABLE -> 4
                Density.SPACIOUS -> 6
            }
        return base * step
    }

    fun contrastIssues(): List<String> {
        val issues = mutableListOf<String>()

        fun check(
            fg: String,
            bg: String,
            label: String,
            large: Boolean = false,
        ) {
            val f = Rgba.parse(fg)
            val b = Rgba.parse(bg)
            if (f != null && b != null && !f.meetsWcag(b, large)) {
                issues += "$label contrast ${"%.2f".format(f.contrastRatio(b))} below AA"
            }
        }
        check(text, background, "text/background")
        check(text, surface, "text/surface")
        check(textMuted, background, "muted/background")
        check(onAccent, accent, "onAccent/accent", large = true)
        return issues
    }

    fun toCssVariables(): String =
        buildString {
            appendLine(":root {")
            appendLine("  --vs-bg: $background;")
            appendLine("  --vs-surface: $surface;")
            appendLine("  --vs-surface-muted: $surfaceMuted;")
            appendLine("  --vs-text: $text;")
            appendLine("  --vs-text-muted: $textMuted;")
            appendLine("  --vs-border: $border;")
            appendLine("  --vs-accent: $accent;")
            appendLine("  --vs-on-accent: $onAccent;")
            appendLine("  --vs-danger: $danger;")
            appendLine("  --vs-success: $success;")
            appendLine("  --vs-warning: $warning;")
            appendLine("  --vs-radius: ${radiusPx}px;")
            appendLine("}")
        }

    companion object {
        val DARK =
            ThemeTokens(
                ThemeMode.DARK,
                "#0A1128",
                "#121C3A",
                "#1A2650",
                "#F5F7FF",
                "#A8B3D1",
                "#2A3766",
                "#FFC300",
                "#0A1128",
                "#FF5C5C",
                "#3DDC84",
                "#FFB020",
            )
        val LIGHT =
            ThemeTokens(
                ThemeMode.LIGHT,
                "#F7F8FC",
                "#FFFFFF",
                "#EEF1F8",
                "#101736",
                "#4A5578",
                "#D6DCEC",
                "#8A6D00",
                "#FFFFFF",
                "#C62828",
                "#137333",
                "#8A5A00",
            )

        fun resolve(
            mode: ThemeMode,
            systemDark: Boolean,
        ): ThemeTokens =
            when (mode) {
                ThemeMode.DARK -> DARK
                ThemeMode.LIGHT -> LIGHT
                ThemeMode.SYSTEM -> if (systemDark) DARK else LIGHT
            }
    }
}

enum class Breakpoint { COMPACT, MEDIUM, EXPANDED, LARGE }

object Responsive {
    fun breakpoint(widthPx: Int): Breakpoint =
        when {
            widthPx < 640 -> Breakpoint.COMPACT
            widthPx < 1024 -> Breakpoint.MEDIUM
            widthPx < 1440 -> Breakpoint.EXPANDED
            else -> Breakpoint.LARGE
        }

    /** Which panels make sense at each width; editor collapses to preview+timeline on phones. */
    fun defaultLayout(widthPx: Int): LayoutState =
        when (breakpoint(widthPx)) {
            Breakpoint.COMPACT ->
                LayoutState(
                    LayoutState.defaultPanels().map {
                        it.copy(visible = false)
                    },
                    timelineHeightPx = 220,
                )
            Breakpoint.MEDIUM ->
                LayoutState(
                    LayoutState.defaultPanels().map {
                        it.copy(visible = it.id == PanelId.INSPECTOR)
                    },
                    timelineHeightPx = 280,
                )
            Breakpoint.EXPANDED -> LayoutState()
            Breakpoint.LARGE -> LayoutState(timelineHeightPx = 380, previewRatio = 0.6)
        }

    fun touchTargetOk(
        sizePx: Int,
        pointerCoarse: Boolean,
    ): Boolean = if (pointerCoarse) sizePx >= 44 else sizePx >= 24
}
