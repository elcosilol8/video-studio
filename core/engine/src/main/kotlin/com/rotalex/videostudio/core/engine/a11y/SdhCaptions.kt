package com.rotalex.videostudio.core.engine.a11y

import kotlin.math.max

/** SDH (subtitles for the deaf and hard of hearing) rendering options. */
data class SdhOptions(
    val speakerLabels: Boolean = true,
    val soundEffectsInBrackets: Boolean = true,
    val musicSymbol: Boolean = true,
    val uppercaseSpeaker: Boolean = true,
    val labelOnlyOnChange: Boolean = true,
    val maxCps: Double = 20.0,
    val childProfile: Boolean = false,
) {
    /** Effective CPS limit: children read slower. */
    val effectiveMaxCps: Double get() = if (childProfile) minOf(maxCps, 13.0) else maxCps
}

/** Reading-speed verdict for one cue. */
enum class ReadingVerdict { COMFORTABLE, ACCEPTABLE, TOO_FAST, FLASH }

/** Per-cue reading analysis. */
data class CueReading(
    val cueIndex: Int,
    val cps: Double,
    val wpm: Double,
    val requiredMs: Long,
    val verdict: ReadingVerdict,
)

/** Aggregate reading-speed report for a caption track. */
data class ReadingReport(
    val cues: List<CueReading>,
    val meanCps: Double,
    val p95Cps: Double,
    val tooFastCount: Int,
    val flashCount: Int,
) {
    /** True when every cue is readable at the profile limit. */
    val passes: Boolean get() = tooFastCount == 0 && flashCount == 0
}

/**
 * Builds SDH captions from a [SemanticLedger]: dialogue is segmented with
 * [CaptionSegmenter], non-speech sounds become bracketed cues, music gets
 * its symbol, and speakers are labelled when they change. Also owns the
 * reading-speed (CPS) analysis used by QA.
 */
object SdhCaptions {
    private val musicGlyph = "♪"

    /**
     * Converts ledger events into SDH cues. Dialogue/narration text is split
     * into timed pseudo-words proportionally to character length when only
     * event-level timing exists, then segmented optimally.
     */
    fun fromLedger(
        ledger: SemanticLedger,
        constraints: CaptionConstraints = CaptionConstraints(),
        options: SdhOptions = SdhOptions(),
    ): List<CaptionCue> {
        val cues = mutableListOf<CaptionCue>()
        var lastSpeaker: String? = null
        for (event in ledger.captionEvents()) {
            when (event.kind) {
                SemanticKind.DIALOGUE, SemanticKind.NARRATION -> {
                    val words = pseudoWords(event)
                    val segmented = CaptionSegmenter.segment(words, constraints).cues
                    for ((position, cue) in segmented.withIndex()) {
                        val label =
                            if (options.speakerLabels &&
                                event.speaker != null &&
                                (!options.labelOnlyOnChange || event.speaker != lastSpeaker || position > 0 && segmented.size > 1 && false)
                            ) {
                                speakerLabel(event.speaker, options)
                            } else {
                                null
                            }
                        val lines =
                            if (label != null && position == 0) {
                                prefixFirstLine(cue.lines, label, constraints.maxCharsPerLine)
                            } else {
                                cue.lines
                            }
                        cues += cue.copy(lines = lines, speaker = event.speaker, kind = event.kind)
                    }
                    if (event.speaker != null) lastSpeaker = event.speaker
                }
                SemanticKind.SOUND_EFFECT, SemanticKind.AMBIENCE -> {
                    val body = event.text.trim().removeSurrounding("[", "]")
                    val rendered = if (options.soundEffectsInBrackets) "[$body]" else body
                    cues += singleCue(event, rendered, constraints)
                }
                SemanticKind.MUSIC -> {
                    val body = event.text.trim()
                    val rendered = if (options.musicSymbol) "$musicGlyph $body $musicGlyph" else body
                    cues += singleCue(event, rendered, constraints)
                }
                SemanticKind.SPEAKER_CHANGE -> {
                    val name = event.speaker ?: event.text.trim()
                    if (name.isNotEmpty()) cues += singleCue(event, speakerLabel(name, options), constraints)
                    lastSpeaker = name
                }
                else -> Unit
            }
        }
        return cues
            .sortedWith(compareBy({ it.range.startMs }, { it.range.endMs }))
            .mapIndexed { index, cue -> cue.copy(index = index) }
    }

    /** Splits an event's text into words timed proportionally to length. */
    fun pseudoWords(event: SemanticEvent): List<TimedWord> {
        val tokens =
            event.text
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val totalChars = tokens.sumOf { it.length + 1 }
        val duration = max(1L, event.range.durationMs)
        var cursor = event.range.startMs
        return tokens.mapIndexed { index, token ->
            val share = duration * (token.length + 1) / totalChars
            val end = if (index == tokens.lastIndex) event.range.endMs else cursor + max(1L, share)
            TimedWord(token, cursor, max(cursor + 1, end), event.speaker).also { cursor = end }
        }
    }

    private fun singleCue(
        event: SemanticEvent,
        text: String,
        c: CaptionConstraints,
    ): CaptionCue {
        val lines =
            CaptionSegmenter.breakLines(text, c.maxCharsPerLine, c.maxLines)
                ?: listOf(text.take(c.maxCharsPerLine))
        val end = max(event.range.endMs, event.range.startMs + c.minDurationMs)
        return CaptionCue(0, TimeRange(event.range.startMs, end), lines, event.speaker, event.kind)
    }

    private fun speakerLabel(
        speaker: String,
        options: SdhOptions,
    ): String {
        val name = if (options.uppercaseSpeaker) speaker.uppercase() else speaker
        return "$name:"
    }

    private fun prefixFirstLine(
        lines: List<String>,
        label: String,
        maxChars: Int,
    ): List<String> {
        if (lines.isEmpty()) return listOf(label)
        val first = "$label ${lines.first()}"
        if (first.length <= maxChars) return listOf(first) + lines.drop(1)
        // Label does not fit beside the text: give it its own first line and
        // re-wrap the remaining text under it when there is room.
        val body = lines.joinToString(" ")
        val rewrapped = CaptionSegmenter.breakLines(body, maxChars, 2)
        return if (rewrapped != null && rewrapped.size == 1) {
            listOf(label, rewrapped.first())
        } else {
            listOf(label) + lines.take(1)
        }
    }

    /** Minimum on-screen time to read [chars] characters at [maxCps]. */
    fun requiredDurationMs(
        chars: Int,
        maxCps: Double,
        minDurationMs: Long = 1_000L,
    ): Long {
        require(maxCps > 0.0) { "maxCps must be positive" }
        val byReading = (chars * 1000.0 / maxCps).toLong()
        return max(minDurationMs, byReading)
    }

    /** Classifies one cue's reading speed. */
    fun verdict(
        cue: CaptionCue,
        options: SdhOptions = SdhOptions(),
    ): ReadingVerdict {
        val limit = options.effectiveMaxCps
        return when {
            cue.range.durationMs < 500L -> ReadingVerdict.FLASH
            cue.cps <= limit * 0.75 -> ReadingVerdict.COMFORTABLE
            cue.cps <= limit -> ReadingVerdict.ACCEPTABLE
            else -> ReadingVerdict.TOO_FAST
        }
    }

    /** Full reading-speed report for a track. */
    fun analyze(
        cues: List<CaptionCue>,
        options: SdhOptions = SdhOptions(),
    ): ReadingReport {
        val readings =
            cues.map { cue ->
                CueReading(
                    cueIndex = cue.index,
                    cps = cue.cps,
                    wpm = cue.wpm,
                    requiredMs = requiredDurationMs(cue.charCount, options.effectiveMaxCps),
                    verdict = verdict(cue, options),
                )
            }
        val sortedCps = readings.map { it.cps }.sorted()
        val p95 =
            if (sortedCps.isEmpty()) {
                0.0
            } else {
                sortedCps[minOf(sortedCps.lastIndex, (sortedCps.size * 0.95).toInt())]
            }
        return ReadingReport(
            cues = readings,
            meanCps = if (readings.isEmpty()) 0.0 else readings.sumOf { it.cps } / readings.size,
            p95Cps = p95,
            tooFastCount = readings.count { it.verdict == ReadingVerdict.TOO_FAST },
            flashCount = readings.count { it.verdict == ReadingVerdict.FLASH },
        )
    }

    /**
     * Repairs a track so every cue meets the CPS limit by extending cue ends
     * into following gaps first, then shifting later cues when [allowShift].
     * Cues that still cannot fit are returned unchanged and reported by index.
     */
    fun repairTiming(
        cues: List<CaptionCue>,
        options: SdhOptions = SdhOptions(),
        allowShift: Boolean = false,
        timelineMs: Long = Long.MAX_VALUE,
    ): Pair<List<CaptionCue>, List<Int>> {
        val out = cues.sortedBy { it.range.startMs }.toMutableList()
        val unrepaired = mutableListOf<Int>()
        for (i in out.indices) {
            val cue = out[i]
            val required = requiredDurationMs(cue.charCount, options.effectiveMaxCps)
            if (cue.range.durationMs >= required) continue
            val desiredEnd = cue.range.startMs + required
            val nextStart = if (i + 1 < out.size) out[i + 1].range.startMs else timelineMs
            when {
                desiredEnd <= nextStart -> out[i] = cue.copy(range = TimeRange(cue.range.startMs, desiredEnd))
                allowShift -> {
                    val shift = desiredEnd - nextStart
                    out[i] = cue.copy(range = TimeRange(cue.range.startMs, desiredEnd))
                    for (j in i + 1 until out.size) {
                        val later = out[j]
                        out[j] = later.copy(range = later.range.shifted(shift))
                    }
                }
                else -> {
                    val cappedEnd = max(cue.range.endMs, nextStart - 1)
                    if (cappedEnd > cue.range.endMs) {
                        out[i] = cue.copy(range = TimeRange(cue.range.startMs, cappedEnd))
                    }
                    if (out[i].range.durationMs < required) unrepaired += cue.index
                }
            }
        }
        return out to unrepaired
    }

    /** True when [text] looks like an SDH non-speech cue, e.g. "[door slams]". */
    fun isNonSpeechCue(text: String): Boolean {
        val trimmed = text.trim()
        return (trimmed.startsWith("[") && trimmed.endsWith("]")) ||
            trimmed.contains(musicGlyph)
    }

    /** Strips SDH decorations, returning plain dialogue text. */
    fun plainText(cue: CaptionCue): String =
        cue.text
            .replace(musicGlyph, "")
            .trim()
            .replace(Regex("^\\[[^]]*]\\s*"), "")
            .replace(Regex("^[A-ZÁÉÍÓÚÑ][A-ZÁÉÍÓÚÑ ]{1,30}:\\s*"), "")
            .trim()
}
