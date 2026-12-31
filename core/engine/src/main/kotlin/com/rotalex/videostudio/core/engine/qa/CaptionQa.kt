package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs

/**
 * Caption / karaoke QA (number 97): timing, reading speed, line breaking
 * and word-sync checks for burned subtitles. A Reel whose captions run
 * ahead of the voice or flash for 200 ms fails here before it fails with
 * the audience.
 */

public data class CaptionWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
) {
    init {
        require(endMs >= startMs) { "word '$text' ends before it starts" }
    }

    public val durationMs: Long get() = endMs - startMs
}

public data class CaptionCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val lines: List<String>,
    val words: List<CaptionWord> = emptyList(),
) {
    init {
        require(endMs > startMs) { "cue $index must have positive duration" }
        require(lines.isNotEmpty()) { "cue $index has no lines" }
    }

    public val durationMs: Long get() = endMs - startMs
    public val text: String get() = lines.joinToString(" ")
    public val charCount: Int get() = lines.sumOf { it.length }

    /** Characters per second: the standard subtitle reading-speed metric. */
    public val charsPerSecond: Double get() = charCount * 1000.0 / durationMs

    public val wordsPerMinute: Double
        get() = text.split(Regex("\\s+")).count { it.isNotEmpty() } * 60_000.0 / durationMs
}

public data class CaptionRules(
    val maxCharsPerSecond: Double = 21.0,
    val maxLineLength: Int = 42,
    val maxLines: Int = 2,
    val minCueDurationMs: Long = 800L,
    val maxCueDurationMs: Long = 7000L,
    val minGapMs: Long = 80L,
    val maxWordSyncDriftMs: Long = 120L,
) {
    public companion object {
        /** Burned karaoke on vertical video: shorter lines, faster turnover. */
        public val KARAOKE_REEL: CaptionRules =
            CaptionRules(
                maxCharsPerSecond = 24.0,
                maxLineLength = 32,
                maxLines = 3,
                minCueDurationMs = 500L,
                maxCueDurationMs = 5000L,
                minGapMs = 40L,
            )

        /** Accessibility-first profile (slower reading speed). */
        public val ACCESSIBLE: CaptionRules =
            CaptionRules(
                maxCharsPerSecond = 17.0,
                maxLineLength = 38,
                maxLines = 2,
                minCueDurationMs = 1200L,
            )
    }
}

public object CaptionQa {
    public fun validate(
        cues: List<CaptionCue>,
        rules: CaptionRules = CaptionRules(),
    ): CheckResult {
        val problems = mutableListOf<String>()
        val sorted = cues.sortedBy { it.startMs }
        for ((position, cue) in sorted.withIndex()) {
            if (cue.charsPerSecond > rules.maxCharsPerSecond) {
                problems += "cue ${cue.index}: ${QaMath.formatFixed(cue.charsPerSecond, 1)} chars/s " +
                    "> ${rules.maxCharsPerSecond}"
            }
            if (cue.lines.size > rules.maxLines) {
                problems += "cue ${cue.index}: ${cue.lines.size} lines > ${rules.maxLines}"
            }
            for (line in cue.lines) {
                if (line.length > rules.maxLineLength) {
                    problems += "cue ${cue.index}: line of ${line.length} chars > ${rules.maxLineLength}"
                }
                if (line != line.trim()) {
                    problems += "cue ${cue.index}: line has leading/trailing whitespace"
                }
            }
            if (cue.durationMs < rules.minCueDurationMs) {
                problems += "cue ${cue.index}: duration ${cue.durationMs}ms < ${rules.minCueDurationMs}ms"
            }
            if (cue.durationMs > rules.maxCueDurationMs) {
                problems += "cue ${cue.index}: duration ${cue.durationMs}ms > ${rules.maxCueDurationMs}ms"
            }
            if (position > 0) {
                val previous = sorted[position - 1]
                val gap = cue.startMs - previous.endMs
                if (gap < 0) {
                    problems += "cue ${cue.index} overlaps cue ${previous.index} by ${-gap}ms"
                } else if (gap < rules.minGapMs && gap > 0) {
                    problems += "cue ${cue.index}: gap ${gap}ms < ${rules.minGapMs}ms (flicker between cues)"
                }
            }
            problems += wordSyncProblems(cue, rules)
        }
        val worstCps = cues.maxOfOrNull { it.charsPerSecond } ?: 0.0
        val measurements =
            listOf(
                Measurement("cueCount", cues.size.toDouble()),
                Measurement("worstCharsPerSecond", worstCps, "cps", "<= ${rules.maxCharsPerSecond}", worstCps <= rules.maxCharsPerSecond),
                Measurement("problemCount", problems.size.toDouble(), "", "== 0", problems.isEmpty()),
            )
        return if (problems.isEmpty()) {
            CheckResult.pass("captions", "caption timing and readability", measurements)
        } else {
            CheckResult.fail(
                "captions",
                "caption timing and readability",
                problems.take(12).joinToString("; ") +
                    if (problems.size > 12) " … and ${problems.size - 12} more" else "",
                Severity.HIGH,
                measurements,
            )
        }
    }

    private fun wordSyncProblems(
        cue: CaptionCue,
        rules: CaptionRules,
    ): List<String> {
        if (cue.words.isEmpty()) return emptyList()
        val problems = mutableListOf<String>()
        val sortedWords = cue.words.sortedBy { it.startMs }
        for (word in sortedWords) {
            if (word.startMs < cue.startMs - rules.maxWordSyncDriftMs ||
                word.endMs > cue.endMs + rules.maxWordSyncDriftMs
            ) {
                problems += "cue ${cue.index}: word '${word.text}' at ${word.startMs}-${word.endMs}ms " +
                    "outside cue ${cue.startMs}-${cue.endMs}ms"
            }
            if (word.durationMs == 0L) {
                problems += "cue ${cue.index}: word '${word.text}' has zero duration (karaoke flash)"
            }
        }
        for (i in 1 until sortedWords.size) {
            if (sortedWords[i].startMs < sortedWords[i - 1].startMs) {
                problems += "cue ${cue.index}: words out of order"
                break
            }
        }
        // The spoken words should reconstruct the cue text (normalised).
        val spoken = sortedWords.joinToString(" ") { it.text }
        val similarity = TextDiff.wordSimilarity(spoken, cue.text)
        if (similarity < 0.9) {
            problems += "cue ${cue.index}: karaoke words diverge from cue text " +
                "(similarity ${QaMath.formatFixed(similarity, 2)})"
        }
        return problems
    }

    /**
     * Coverage: fraction of the voice track that has captions on screen.
     * Gaps during speech are the failure; gaps during pauses are fine, so
     * the denominator is speech time, supplied as [speechSegmentsMs].
     */
    public fun speechCoverage(
        cues: List<CaptionCue>,
        speechSegmentsMs: List<LongRange>,
        minCoverage: Double = 0.95,
    ): CheckResult {
        val speechTotal = speechSegmentsMs.sumOf { it.last - it.first + 1 }
        require(speechTotal > 0) { "no speech segments" }
        var covered = 0L
        for (segment in speechSegmentsMs) {
            // Union of cue overlaps with this segment.
            val overlaps =
                cues
                    .mapNotNull { cue ->
                        val start = maxOf(cue.startMs, segment.first)
                        val end = minOf(cue.endMs, segment.last)
                        if (end > start) start..end else null
                    }.sortedBy { it.first }
            var currentStart = -1L
            var currentEnd = -1L
            for (overlap in overlaps) {
                if (currentStart < 0) {
                    currentStart = overlap.first
                    currentEnd = overlap.last
                } else if (overlap.first <= currentEnd) {
                    currentEnd = maxOf(currentEnd, overlap.last)
                } else {
                    covered += currentEnd - currentStart
                    currentStart = overlap.first
                    currentEnd = overlap.last
                }
            }
            if (currentStart >= 0) covered += currentEnd - currentStart
        }
        val coverage = covered.toDouble() / speechTotal
        val measurement =
            Measurement(
                "speechCaptionCoverage",
                coverage,
                "",
                ">= $minCoverage",
                coverage >= minCoverage,
            )
        return if (coverage >= minCoverage) {
            CheckResult.pass("caption-coverage", "caption speech coverage", listOf(measurement))
        } else {
            CheckResult.fail(
                "caption-coverage",
                "caption speech coverage",
                "only ${QaMath.formatFixed(coverage * 100, 1)}% of speech has captions",
                Severity.HIGH,
                listOf(measurement),
            )
        }
    }

    /**
     * Line-breaking quality: penalises orphan short last lines and wildly
     * unbalanced lines, the two things that look broken on a phone.
     */
    public fun lineBreakQuality(cue: CaptionCue): Double {
        if (cue.lines.size < 2) return 1.0
        val lengths = cue.lines.map { it.length }
        val mean = lengths.average()
        if (mean == 0.0) return 1.0
        val variance = lengths.sumOf { (it - mean) * (it - mean) } / lengths.size
        val balanceScore = 1.0 - (kotlin.math.sqrt(variance) / mean).coerceIn(0.0, 1.0)
        val orphanPenalty = if (lengths.last() <= 3 && lengths.first() > 12) 0.4 else 0.0
        return (balanceScore - orphanPenalty).coerceIn(0.0, 1.0)
    }

    /** Splits text into balanced lines of at most [maxLineLength] (greedy + rebalance). */
    public fun breakLines(
        text: String,
        maxLineLength: Int,
        maxLines: Int = 2,
    ): List<String> {
        require(maxLineLength > 0 && maxLines > 0) { "bad line constraints" }
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return listOf("")
        if (text.trim().length <= maxLineLength) return listOf(text.trim())
        // Try every split point for 2 lines; pick the most balanced legal one.
        if (maxLines >= 2) {
            var best: List<String>? = null
            var bestScore = -1.0
            for (split in 1 until words.size) {
                val first = words.subList(0, split).joinToString(" ")
                val second = words.subList(split, words.size).joinToString(" ")
                if (first.length > maxLineLength || second.length > maxLineLength) continue
                val score = lineBreakQuality(CaptionCue(0, 0, 1000, listOf(first, second)))
                if (score > bestScore) {
                    bestScore = score
                    best = listOf(first, second)
                }
            }
            if (best != null) return best
        }
        // Greedy fallback for long text.
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        for (word in words) {
            if (current.isNotEmpty() && current.length + 1 + word.length > maxLineLength) {
                lines += current.toString()
                current = StringBuilder()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(word)
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines
    }

    /** SRT serialisation (export/interchange) with exact timestamp format. */
    public fun toSrt(cues: List<CaptionCue>): String =
        buildString {
            for ((position, cue) in cues.sortedBy { it.startMs }.withIndex()) {
                appendLine((position + 1).toString())
                appendLine("${srtTimestamp(cue.startMs)} --> ${srtTimestamp(cue.endMs)}")
                for (line in cue.lines) appendLine(line)
                appendLine()
            }
        }.trimEnd() + "\n"

    public fun srtTimestamp(ms: Long): String {
        require(ms >= 0) { "negative timestamp" }
        val hours = ms / 3_600_000
        val minutes = (ms % 3_600_000) / 60_000
        val seconds = (ms % 60_000) / 1000
        val millis = ms % 1000
        return "%02d:%02d:%02d,%03d".format(hours, minutes, seconds, millis)
    }

    /** Parses SRT back; tolerant of CRLF and missing indices. */
    public fun parseSrt(text: String): List<CaptionCue> {
        val cues = mutableListOf<CaptionCue>()
        val blocks = text.replace("\r\n", "\n").split(Regex("\n\\s*\n"))
        var index = 0
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val timingIndex = lines.indexOfFirst { it.contains("-->") }
            if (timingIndex < 0) continue
            val parts = lines[timingIndex].split("-->").map { it.trim() }
            if (parts.size != 2) continue
            val start = parseSrtTimestamp(parts[0]) ?: continue
            val end = parseSrtTimestamp(parts[1]) ?: continue
            val textLines = lines.drop(timingIndex + 1)
            if (textLines.isEmpty() || end <= start) continue
            cues += CaptionCue(index++, start, end, textLines)
        }
        return cues
    }

    public fun parseSrtTimestamp(raw: String): Long? {
        val match =
            Regex("(\\d+):(\\d{2}):(\\d{2})[,.](\\d{3})").matchEntire(raw.trim())
                ?: return null
        val (h, m, s, ms) = match.destructured
        return h.toLong() * 3_600_000 + m.toLong() * 60_000 + s.toLong() * 1000 + ms.toLong()
    }

    /** WebVTT serialisation. */
    public fun toWebVtt(cues: List<CaptionCue>): String =
        buildString {
            appendLine("WEBVTT")
            appendLine()
            for (cue in cues.sortedBy { it.startMs }) {
                appendLine("${vttTimestamp(cue.startMs)} --> ${vttTimestamp(cue.endMs)}")
                for (line in cue.lines) appendLine(line)
                appendLine()
            }
        }.trimEnd() + "\n"

    public fun vttTimestamp(ms: Long): String = srtTimestamp(ms).replace(',', '.')

    /**
     * Karaoke highlight schedule: which word is active at [timeMs], and the
     * fill fraction through it. Pure function of time (seek-safe).
     */
    public fun activeWord(
        cue: CaptionCue,
        timeMs: Long,
    ): Pair<Int, Double>? {
        val words = cue.words.sortedBy { it.startMs }
        for ((index, word) in words.withIndex()) {
            if (timeMs in word.startMs until word.endMs) {
                val fraction =
                    if (word.durationMs == 0L) {
                        1.0
                    } else {
                        (timeMs - word.startMs).toDouble() / word.durationMs
                    }
                return index to fraction.coerceIn(0.0, 1.0)
            }
        }
        return null
    }

    /** Drift between caption timing and a reference (voice) timing per cue. */
    public fun syncDrift(
        cues: List<CaptionCue>,
        referenceStartMs: List<Long>,
        maxDriftMs: Long = 150L,
    ): CheckResult {
        require(cues.size == referenceStartMs.size) { "cue/reference count mismatch" }
        if (cues.isEmpty()) return CheckResult.pass("caption-sync", "caption sync drift")
        val drifts = cues.zip(referenceStartMs).map { (cue, ref) -> abs(cue.startMs - ref) }
        val worst = drifts.max()
        val mean = drifts.average()
        val measurements =
            listOf(
                Measurement("worstDriftMs", worst.toDouble(), "ms", "<= $maxDriftMs", worst <= maxDriftMs),
                Measurement("meanDriftMs", mean, "ms"),
            )
        return if (worst <= maxDriftMs) {
            CheckResult.pass("caption-sync", "caption sync drift", measurements)
        } else {
            CheckResult.fail(
                "caption-sync",
                "caption sync drift",
                "worst cue starts ${worst}ms from the voice (budget ${maxDriftMs}ms)",
                Severity.MEDIUM,
                measurements,
            )
        }
    }
}
