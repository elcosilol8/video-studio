package com.rotalex.videostudio.core.engine.i18n

import kotlin.math.roundToLong

/**
 * Subtitle cue and track model: timing, retiming, splitting/merging and
 * track statistics. Times are integer milliseconds on the video timeline;
 * no floating point ever reaches a serialized file.
 */

/**
 * One subtitle cue. [text] may contain `\n` line breaks and light markup
 * (`<i>`, `<b>`, `<v Speaker>` in WebVTT payloads); [plainText] strips it
 * for measurement. [settings] carries WebVTT cue settings verbatim.
 */
data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speaker: String? = null,
    val identifier: String? = null,
    val styleRef: String? = null,
    val settings: Map<String, String> = emptyMap(),
) {
    init {
        require(startMs >= 0) { "cue start must be >= 0: $startMs" }
        require(endMs >= startMs) { "cue end $endMs before start $startMs" }
    }

    /** On-screen duration in milliseconds. */
    val durationMs: Long get() = endMs - startMs

    /** Duration in seconds, for CPS math. */
    val durationSeconds: Double get() = durationMs / 1000.0

    /** Display lines as authored. */
    val lines: List<String> get() = text.split('\n')

    /** Text with markup tags removed and entities decoded. */
    val plainText: String get() = SubtitleMarkup.strip(text)

    /** Plain text on one line (line breaks become spaces). */
    val plainOneLine: String
        get() = TextMetrics.collapseWhitespace(plainText.replace('\n', ' '))

    /** Visible characters of the plain text, line breaks excluded. */
    val charCount: Int
        get() = lines.sumOf { TextMetrics.graphemeCount(SubtitleMarkup.strip(it)) }

    /** Characters per second the viewer must read. */
    val charsPerSecond: Double
        get() =
            if (durationMs == 0L) {
                Double.POSITIVE_INFINITY
            } else {
                charCount / durationSeconds
            }

    /** Words per minute the viewer must read. */
    val wordsPerMinute: Double
        get() =
            if (durationMs == 0L) {
                Double.POSITIVE_INFINITY
            } else {
                TextMetrics.wordCount(plainOneLine) / (durationMs / 60_000.0)
            }

    /** True when [timeMs] is inside [startMs, endMs). */
    fun contains(timeMs: Long): Boolean = timeMs in startMs until endMs

    /** True when this cue overlaps [other] in time. */
    fun overlaps(other: SubtitleCue): Boolean = startMs < other.endMs && other.startMs < endMs

    /** Gap between this cue's end and [other]'s start (negative = overlap). */
    fun gapTo(other: SubtitleCue): Long = other.startMs - endMs

    /** Copy shifted by [deltaMs], clamped so start stays >= 0. */
    fun shifted(deltaMs: Long): SubtitleCue {
        val shift = maxOf(deltaMs, -startMs)
        return copy(startMs = startMs + shift, endMs = endMs + shift)
    }

    /** Copy with new timing. */
    fun retimed(
        startMs: Long,
        endMs: Long,
    ): SubtitleCue = copy(startMs = startMs, endMs = endMs)

    /** Copy with text replaced (speaker/settings preserved). */
    fun withText(newText: String): SubtitleCue = copy(text = newText)

    /**
     * Splits this cue at [atMs] into two cues, dividing the text at the
     * word boundary nearest the proportional position. Returns a single
     * cue list when the split point is outside or text cannot divide.
     */
    fun splitAt(atMs: Long): List<SubtitleCue> {
        if (atMs <= startMs || atMs >= endMs) return listOf(this)
        val words = plainOneLine.split(' ').filter { it.isNotEmpty() }
        if (words.size < 2) return listOf(this)
        val fraction = (atMs - startMs).toDouble() / durationMs
        val totalChars = words.sumOf { it.length + 1 }
        var accumulated = 0
        var splitIndex = 1
        var bestDistance = Double.MAX_VALUE
        for (index in 1 until words.size) {
            accumulated += words[index - 1].length + 1
            val distance = kotlin.math.abs(accumulated.toDouble() / totalChars - fraction)
            if (distance < bestDistance) {
                bestDistance = distance
                splitIndex = index
            }
        }
        val first =
            copy(
                endMs = atMs,
                text = words.take(splitIndex).joinToString(" "),
                identifier = identifier?.let { "$it-a" },
            )
        val second =
            copy(
                startMs = atMs,
                text = words.drop(splitIndex).joinToString(" "),
                identifier = identifier?.let { "$it-b" },
            )
        return listOf(first, second)
    }

    /** Splits into [parts] cues of equal duration, text divided by words. */
    fun splitInto(parts: Int): List<SubtitleCue> {
        require(parts >= 1) { "parts must be >= 1" }
        if (parts == 1) return listOf(this)
        var cues = listOf(this)
        // Repeated proportional splits keep word division balanced.
        var remaining = parts
        while (remaining > 1) {
            val longest = cues.maxByOrNull { it.durationMs } ?: break
            val at = longest.startMs + longest.durationMs / 2
            val split = longest.splitAt(at)
            if (split.size == 1) break
            cues = cues.flatMap { if (it === longest) split else listOf(it) }
            remaining--
        }
        return cues.sortedBy { it.startMs }
    }
}

/** Markup helpers shared by SRT / WebVTT / ASS payloads. */
object SubtitleMarkup {
    private val TAG_PATTERN = Regex("<[^>]*>")
    private val VOICE_PATTERN = Regex("<v\\s+([^>]+)>")

    /** Removes `<...>` tags and decodes the common HTML entities. */
    fun strip(text: String): String =
        text
            .replace(TAG_PATTERN, "")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")

    /** Speaker from a WebVTT `<v Name>` voice tag, if present. */
    fun voiceSpeaker(text: String): String? =
        VOICE_PATTERN
            .find(text)
            ?.groupValues
            ?.get(1)
            ?.trim()

    /** Escapes text for inclusion in a WebVTT payload. */
    fun escapeVtt(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    /** Wraps [text] in italic tags (SRT/WebVTT common subset). */
    fun italic(text: String): String = "<i>$text</i>"

    /** Wraps [text] in bold tags. */
    fun bold(text: String): String = "<b>$text</b>"

    /** True when the text carries any markup tag. */
    fun hasMarkup(text: String): Boolean = TAG_PATTERN.containsMatchIn(text)

    /** Tag names used in [text], in order, without duplicates. */
    fun tagsIn(text: String): List<String> =
        TAG_PATTERN
            .findAll(text)
            .map {
                it.value
                    .trim('<', '>', '/')
                    .substringBefore(' ')
                    .lowercase()
            }.filter { it.isNotEmpty() }
            .distinct()
            .toList()
}

/** Timestamp parsing/formatting for subtitle formats. */
object Timecodes {
    /** SRT timestamp: `HH:MM:SS,mmm`. */
    fun formatSrt(ms: Long): String {
        require(ms >= 0) { "timestamp must be >= 0" }
        val hours = ms / 3_600_000
        val minutes = (ms % 3_600_000) / 60_000
        val seconds = (ms % 60_000) / 1000
        val millis = ms % 1000
        return "%02d:%02d:%02d,%03d".format(hours, minutes, seconds, millis)
    }

    /** WebVTT timestamp: `HH:MM:SS.mmm` (hours always present). */
    fun formatVtt(ms: Long): String = formatSrt(ms).replace(',', '.')

    /** Short WebVTT timestamp `MM:SS.mmm` when under an hour. */
    fun formatVttShort(ms: Long): String {
        require(ms >= 0) { "timestamp must be >= 0" }
        if (ms >= 3_600_000) return formatVtt(ms)
        val minutes = ms / 60_000
        val seconds = (ms % 60_000) / 1000
        val millis = ms % 1000
        return "%02d:%02d.%03d".format(minutes, seconds, millis)
    }

    /** ASS timestamp: `H:MM:SS.cc` (centiseconds). */
    fun formatAss(ms: Long): String {
        require(ms >= 0) { "timestamp must be >= 0" }
        val hours = ms / 3_600_000
        val minutes = (ms % 3_600_000) / 60_000
        val seconds = (ms % 60_000) / 1000
        val centis = (ms % 1000) / 10
        return "%d:%02d:%02d.%02d".format(hours, minutes, seconds, centis)
    }

    /**
     * Parses SRT/WebVTT/ASS timestamps: `HH:MM:SS,mmm`, `MM:SS.mmm`,
     * `H:MM:SS.cc`, also plain seconds `12.5`. Null when malformed.
     */
    fun parse(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val parts = text.split(':')
        return when (parts.size) {
            1 ->
                text
                    .replace(',', '.')
                    .toDoubleOrNull()
                    ?.let { (it * 1000).roundToLong() }
            2, 3 -> {
                val secondsPart = parts.last().replace(',', '.')
                val seconds = secondsPart.toDoubleOrNull() ?: return null
                val minutes = parts[parts.size - 2].toLongOrNull() ?: return null
                val hours =
                    if (parts.size == 3) {
                        parts[0].toLongOrNull() ?: return null
                    } else {
                        0L
                    }
                if (minutes !in 0..59 && parts.size == 3) return null
                if (seconds < 0 || seconds >= 60) return null
                ((hours * 3600 + minutes * 60) * 1000) + (seconds * 1000).roundToLong()
            }
            else -> null
        }
    }

    /** Parses or throws with the offending value in the message. */
    fun parseOrThrow(raw: String): Long = parse(raw) ?: throw IllegalArgumentException("invalid timestamp: '$raw'")
}

/** Aggregate timing/reading statistics for a track. */
data class TrackStatistics(
    val cueCount: Int,
    val totalCueMs: Long,
    val firstStartMs: Long?,
    val lastEndMs: Long?,
    val meanDurationMs: Double,
    val meanCps: Double,
    val maxCps: Double,
    val overlapCount: Int,
    val totalChars: Int,
    val totalWords: Int,
) {
    /** Fraction of the span covered by cues, 0.0..1.0. */
    val coverageFraction: Double
        get() {
            val start = firstStartMs ?: return 0.0
            val end = lastEndMs ?: return 0.0
            val span = end - start
            return if (span <= 0) 0.0 else totalCueMs.toDouble() / span
        }
}

/**
 * An ordered subtitle track for one locale. Construction sorts cues by
 * start (stable), so every operation can assume order.
 */
class SubtitleTrack(
    val locale: LanguageTag,
    cues: List<SubtitleCue>,
    val title: String? = null,
    /** Forced-narrative track (signs/foreign dialogue only). */
    val forced: Boolean = false,
    /** SDH track: includes sound descriptions and speaker labels. */
    val sdh: Boolean = false,
) {
    val cues: List<SubtitleCue> =
        cues.sortedWith(
            compareBy<SubtitleCue> { it.startMs }.thenBy { it.endMs },
        )

    /** Number of cues. */
    val size: Int get() = cues.size

    /** True when there are no cues. */
    fun isEmpty(): Boolean = cues.isEmpty()

    /** End of the last cue, 0 when empty. */
    val durationMs: Long get() = cues.maxOfOrNull { it.endMs } ?: 0L

    /** Cues visible at [timeMs] (usually zero or one). */
    fun cuesAt(timeMs: Long): List<SubtitleCue> = cues.filter { it.contains(timeMs) }

    /** First cue starting at or after [timeMs]. */
    fun nextCue(timeMs: Long): SubtitleCue? = cues.firstOrNull { it.startMs >= timeMs }

    /** Cues intersecting [fromMs, toMs). */
    fun cuesInRange(
        fromMs: Long,
        toMs: Long,
    ): List<SubtitleCue> = cues.filter { it.startMs < toMs && fromMs < it.endMs }

    /** Pairs of consecutive cues that overlap. */
    fun overlaps(): List<Pair<SubtitleCue, SubtitleCue>> = cues.zipWithNext().filter { (a, b) -> a.overlaps(b) }

    /** Gaps between consecutive cues, in order. */
    fun gaps(): List<Long> = cues.zipWithNext().map { (a, b) -> a.gapTo(b) }

    /** Speakers present, in first-appearance order. */
    fun speakers(): List<String> = cues.mapNotNull { it.speaker }.distinct()

    /** Statistics snapshot; see [TrackStatistics]. */
    fun statistics(): TrackStatistics {
        if (cues.isEmpty()) {
            return TrackStatistics(0, 0, null, null, 0.0, 0.0, 0.0, 0, 0, 0)
        }
        val totalMs = cues.sumOf { it.durationMs }
        val cpsValues = cues.filter { it.durationMs > 0 }.map { it.charsPerSecond }
        return TrackStatistics(
            cueCount = cues.size,
            totalCueMs = totalMs,
            firstStartMs = cues.first().startMs,
            lastEndMs = durationMs,
            meanDurationMs = totalMs.toDouble() / cues.size,
            meanCps = if (cpsValues.isEmpty()) 0.0 else cpsValues.average(),
            maxCps = cpsValues.maxOrNull() ?: 0.0,
            overlapCount = overlaps().size,
            totalChars = cues.sumOf { it.charCount },
            totalWords = cues.sumOf { TextMetrics.wordCount(it.plainOneLine) },
        )
    }

    /** Copy with every cue shifted by [deltaMs] (clamped at 0). */
    fun shifted(deltaMs: Long): SubtitleTrack = SubtitleTrack(locale, cues.map { it.shifted(deltaMs) }, title, forced, sdh)

    /**
     * Linear drift correction: maps [fromA]..[fromB] on the subtitle
     * timeline onto [toA]..[toB] on the video timeline. This is the
     * two-point sync fix for a track timed against a different cut.
     */
    fun driftCorrected(
        fromA: Long,
        toA: Long,
        fromB: Long,
        toB: Long,
    ): SubtitleTrack {
        require(fromB != fromA) { "drift anchor points must differ" }
        val scale = (toB - toA).toDouble() / (fromB - fromA)

        fun map(timeMs: Long): Long = (toA + (timeMs - fromA) * scale).roundToLong().coerceAtLeast(0)
        return SubtitleTrack(
            locale,
            cues.map { it.retimed(map(it.startMs), maxOf(map(it.endMs), map(it.startMs))) },
            title,
            forced,
            sdh,
        )
    }

    /**
     * Frame-rate conversion: timings authored at [fromFps] played at
     * [toFps] (classic 23.976 -> 25 PAL speedup and reverse).
     */
    fun fpsConverted(
        fromFps: Double,
        toFps: Double,
    ): SubtitleTrack {
        require(fromFps > 0 && toFps > 0) { "fps values must be positive" }
        val scale = fromFps / toFps

        fun map(timeMs: Long): Long = (timeMs * scale).roundToLong()
        return SubtitleTrack(
            locale,
            cues.map { it.retimed(map(it.startMs), map(it.endMs)) },
            title,
            forced,
            sdh,
        )
    }

    /**
     * Merges consecutive cues from the same speaker separated by at most
     * [maxGapMs], joining text with a space (or newline when
     * [joinWithNewline]). Merged cues keep the first identifier.
     */
    fun mergeAdjacent(
        maxGapMs: Long,
        joinWithNewline: Boolean = false,
    ): SubtitleTrack {
        if (cues.isEmpty()) return this
        val merged = mutableListOf<SubtitleCue>()
        for (cue in cues) {
            val last = merged.lastOrNull()
            if (last != null &&
                last.speaker == cue.speaker &&
                last.gapTo(cue) in 0..maxGapMs
            ) {
                val separator = if (joinWithNewline) "\n" else " "
                merged[merged.lastIndex] =
                    last.copy(
                        endMs = cue.endMs,
                        text = last.text.trimEnd() + separator + cue.text.trimStart(),
                    )
            } else {
                merged += cue
            }
        }
        return SubtitleTrack(locale, merged, title, forced, sdh)
    }

    /**
     * Extends cue end times into following silence up to [maxExtensionMs]
     * and at most [minGapMs] before the next cue, easing reading speed
     * without overlapping. The standard "borrow time" pass.
     */
    fun extendIntoGaps(
        maxExtensionMs: Long,
        minGapMs: Long = 80,
    ): SubtitleTrack {
        val adjusted =
            cues.mapIndexed { index, cue ->
                val nextStart = cues.getOrNull(index + 1)?.startMs ?: Long.MAX_VALUE
                val limit = minOf(cue.endMs + maxExtensionMs, nextStart - minGapMs)
                if (limit > cue.endMs) cue.copy(endMs = limit) else cue
            }
        return SubtitleTrack(locale, adjusted, title, forced, sdh)
    }

    /**
     * Removes overlaps by trimming the earlier cue's end to the next
     * cue's start minus [minGapMs]; cues that would become empty are
     * dropped only when [dropEmpty] is set, otherwise kept at 1 ms.
     */
    fun fixOverlaps(
        minGapMs: Long = 0,
        dropEmpty: Boolean = false,
    ): SubtitleTrack {
        val fixed = mutableListOf<SubtitleCue>()
        for (index in cues.indices) {
            val cue = cues[index]
            val next = cues.getOrNull(index + 1)
            if (next != null && cue.endMs > next.startMs - minGapMs) {
                val newEnd = next.startMs - minGapMs
                when {
                    newEnd > cue.startMs -> fixed += cue.copy(endMs = newEnd)
                    dropEmpty -> Unit
                    else -> fixed += cue.copy(endMs = cue.startMs + 1)
                }
            } else {
                fixed += cue
            }
        }
        return SubtitleTrack(locale, fixed, title, forced, sdh)
    }

    /** Copy keeping only cues intersecting the range, optionally clipped. */
    fun slice(
        fromMs: Long,
        toMs: Long,
        clip: Boolean = false,
    ): SubtitleTrack {
        val kept =
            cuesInRange(fromMs, toMs).map { cue ->
                if (clip) {
                    cue.retimed(maxOf(cue.startMs, fromMs), minOf(cue.endMs, toMs))
                } else {
                    cue
                }
            }
        return SubtitleTrack(locale, kept, title, forced, sdh)
    }

    /** Copy with text transformed cue by cue. */
    fun mapText(transform: (SubtitleCue) -> String): SubtitleTrack =
        SubtitleTrack(
            locale,
            cues.map { it.withText(transform(it)) },
            title,
            forced,
            sdh,
        )

    /** Copy in another locale (after translation), timing preserved. */
    fun withLocale(newLocale: LanguageTag): SubtitleTrack = SubtitleTrack(newLocale, cues, title, forced, sdh)

    /**
     * Aligns this track's texts onto [reference] timings by index — the
     * shape of a translation that must reuse the source timing exactly.
     * Extra texts are appended after the reference end; missing texts
     * leave reference cues untranslated and reported by the caller via
     * size comparison.
     */
    fun retimedLike(reference: SubtitleTrack): SubtitleTrack {
        val retimed =
            cues.mapIndexed { index, cue ->
                val ref = reference.cues.getOrNull(index)
                if (ref == null) cue else cue.retimed(ref.startMs, ref.endMs)
            }
        return SubtitleTrack(locale, retimed, title, forced, sdh)
    }

    companion object {
        /** Empty track for [locale]. */
        fun empty(locale: LanguageTag): SubtitleTrack = SubtitleTrack(locale, emptyList())
    }
}

/**
 * Selects the best track for a viewer: language match first, then
 * preference for non-forced, then SDH according to [preferSdh].
 */
object TrackSelector {
    fun select(
        tracks: List<SubtitleTrack>,
        requested: LanguageTag,
        preferSdh: Boolean = false,
        allowForced: Boolean = true,
    ): SubtitleTrack? {
        val candidates = tracks.filter { allowForced || !it.forced }
        return candidates
            .map { track -> track to score(track, requested, preferSdh) }
            .filter { it.second >= 0 }
            .maxWithOrNull(
                compareBy<Pair<SubtitleTrack, Int>> { it.second }
                    .thenBy { -candidates.indexOf(it.first) },
            )?.first
    }

    private fun score(
        track: SubtitleTrack,
        requested: LanguageTag,
        preferSdh: Boolean,
    ): Int {
        val languageScore = track.locale.matchScore(requested)
        if (languageScore < 0) return -1
        var score = languageScore * 10
        // A forced track only carries signs/foreign dialogue; it must
        // never beat a full track as the main subtitle, even exact-locale.
        if (track.forced) score -= 600
        if (track.sdh == preferSdh) score += 5
        if (track.isEmpty()) score -= 1000
        return score
    }

    /** Available locales of [tracks], best match for [requested] first. */
    fun rankedLocales(
        tracks: List<SubtitleTrack>,
        requested: LanguageTag,
    ): List<LanguageTag> = LocaleNegotiator.rank(requested, tracks.map { it.locale })
}
