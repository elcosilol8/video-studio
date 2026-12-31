package com.rotalex.videostudio.core.engine.a11y

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One timed word, the atomic unit the caption segmenter cuts between. */
data class TimedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val speaker: String? = null,
) {
    init {
        require(text.isNotBlank()) { "word text must not be blank" }
        require(endMs >= startMs) { "word end before start" }
    }

    /** Duration of the spoken word. */
    val durationMs: Long get() = endMs - startMs
}

/** Constraints a caption cue must satisfy. Defaults follow common SDH practice. */
data class CaptionConstraints(
    val maxCharsPerLine: Int = 42,
    val maxLines: Int = 2,
    val minDurationMs: Long = 1_000L,
    val maxDurationMs: Long = 7_000L,
    val maxCps: Double = 20.0,
    val minGapMs: Long = 80L,
    val preferSentenceBreaks: Boolean = true,
) {
    init {
        require(maxCharsPerLine in 10..80) { "maxCharsPerLine out of range" }
        require(maxLines in 1..3) { "maxLines out of range" }
        require(minDurationMs > 0 && maxDurationMs >= minDurationMs) { "bad duration window" }
        require(maxCps > 0.0) { "maxCps must be positive" }
        require(minGapMs >= 0L) { "minGapMs must be >= 0" }
    }

    /** Maximum characters a cue may hold across all its lines. */
    val maxCharsPerCue: Int get() = maxCharsPerLine * maxLines
}

/** One caption cue: display text already broken into lines, with timing. */
data class CaptionCue(
    val index: Int,
    val range: TimeRange,
    val lines: List<String>,
    val speaker: String? = null,
    val kind: SemanticKind = SemanticKind.DIALOGUE,
) {
    /** Full cue text with lines joined by newline. */
    val text: String get() = lines.joinToString("\n")

    /** Visible character count excluding line breaks. */
    val charCount: Int get() = lines.sumOf { it.length }

    /** Characters per second while the cue is on screen. */
    val cps: Double get() =
        if (range.durationMs == 0L) {
            Double.POSITIVE_INFINITY
        } else {
            charCount * 1000.0 / range.durationMs
        }

    /** Words per minute while the cue is on screen. */
    val wpm: Double get() {
        val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
        return if (range.durationMs == 0L) Double.POSITIVE_INFINITY else words * 60_000.0 / range.durationMs
    }
}

/** Result of segmentation: cues plus the total cost the DP minimised. */
data class SegmentationResult(
    val cues: List<CaptionCue>,
    val totalCost: Double,
    val relaxed: Boolean,
)

/**
 * Optimal caption segmentation by dynamic programming.
 *
 * Given timed words, finds the cut points minimising a cost that penalises
 * reading-speed violations, unbalanced lines, short/long cues, mid-sentence
 * breaks and speaker changes inside a cue. A greedy splitter cannot do this:
 * a locally good cut often forces an unreadable cue later. The DP is
 * O(n * maxWordsPerCue) because cue length is bounded by the char limit.
 */
object CaptionSegmenter {
    private val sentenceEnd = setOf('.', '!', '?', '…')
    private val clauseEnd = setOf(',', ';', ':', '—', ')')

    /**
     * Segments [words] into optimal cues under [constraints]. When no fully
     * feasible segmentation exists (e.g. one very long word), constraints are
     * relaxed in a documented order and [SegmentationResult.relaxed] is set,
     * rather than dropping words.
     */
    fun segment(
        words: List<TimedWord>,
        constraints: CaptionConstraints = CaptionConstraints(),
    ): SegmentationResult {
        if (words.isEmpty()) return SegmentationResult(emptyList(), 0.0, relaxed = false)
        val sorted = words.sortedWith(compareBy({ it.startMs }, { it.endMs }))
        val strict = runDp(sorted, constraints, allowViolations = false)
        if (strict != null) return strict
        val relaxed =
            runDp(sorted, constraints, allowViolations = true)
                ?: error("segmentation must always succeed when violations are allowed")
        return relaxed.copy(relaxed = true)
    }

    private fun runDp(
        words: List<TimedWord>,
        c: CaptionConstraints,
        allowViolations: Boolean,
    ): SegmentationResult? {
        val n = words.size
        val infinity = Double.POSITIVE_INFINITY
        val best = DoubleArray(n + 1) { infinity }
        val parent = IntArray(n + 1) { -1 }
        best[0] = 0.0
        for (end in 1..n) {
            var chars = 0
            var start = end - 1
            while (start >= 0) {
                chars += words[start].text.length + if (start < end - 1) 1 else 0
                if (chars > c.maxCharsPerCue && end - start > 1) break
                if (best[start] < infinity) {
                    val cost = cueCost(words, start, end, c, allowViolations)
                    if (cost < infinity && best[start] + cost < best[end]) {
                        best[end] = best[start] + cost
                        parent[end] = start
                    }
                }
                start--
            }
        }
        if (best[n] >= infinity) return null
        val spans = mutableListOf<Pair<Int, Int>>()
        var cursor = n
        while (cursor > 0) {
            val prev = parent[cursor]
            check(prev >= 0) { "broken DP parent chain" }
            spans += prev to cursor
            cursor = prev
        }
        spans.reverse()
        val cues = spans.mapIndexed { index, (from, to) -> buildCue(index, words, from, to, c) }
        return SegmentationResult(applyMinGap(cues, c), best[n], relaxed = false)
    }

    /**
     * Cost of one cue covering words [from, to). Returns infinity when the cue
     * is infeasible and violations are not allowed.
     */
    internal fun cueCost(
        words: List<TimedWord>,
        from: Int,
        to: Int,
        c: CaptionConstraints,
        allowViolations: Boolean,
    ): Double {
        val slice = words.subList(from, to)
        val text = slice.joinToString(" ") { it.text }
        val startMs = slice.first().startMs
        val endMs = max(slice.last().endMs, startMs + 1)
        val durationMs = endMs - startMs
        val lines = breakLines(text, c.maxCharsPerLine, c.maxLines)
        var cost = 0.0
        var violation = 0.0

        if (lines == null) {
            violation += 500.0 + (text.length - c.maxCharsPerCue).coerceAtLeast(0) * 10.0
        } else {
            // Prefer balanced lines: penalise raggedness quadratically.
            val lengths = lines.map { it.length }
            val mean = lengths.average()
            cost += lengths.sumOf { (it - mean) * (it - mean) } * 0.02
            // Prefer fuller cues, but not crammed ones.
            val fill = text.length.toDouble() / c.maxCharsPerCue
            cost += abs(fill - 0.72) * 6.0
        }

        val cps = text.length * 1000.0 / durationMs
        if (cps > c.maxCps) {
            violation += (cps - c.maxCps) * 25.0
        } else {
            cost += (cps / c.maxCps) * 2.0
        }

        if (durationMs < c.minDurationMs) violation += (c.minDurationMs - durationMs) / 50.0
        if (durationMs > c.maxDurationMs) violation += (durationMs - c.maxDurationMs) / 100.0

        // Speaker change inside one cue is confusing; force a cut there.
        val speakers = slice.mapNotNull { it.speaker }.toSet()
        if (speakers.size > 1) violation += 400.0

        // Break quality at the end of this cue.
        val lastChar =
            slice
                .last()
                .text
                .trimEnd()
                .lastOrNull()
        if (c.preferSentenceBreaks && to < words.size) {
            cost +=
                when (lastChar) {
                    in sentenceEnd -> -4.0
                    in clauseEnd -> 1.0
                    else -> 7.0
                }
            // A long pause after this word is a natural cut point.
            val pause = words[to].startMs - slice.last().endMs
            if (pause >= 400L) cost -= min(4.0, pause / 250.0)
            if (pause < 0L) cost += 3.0 // overlapping speech
        }
        // Very short cues flash; discourage unless the text itself is short.
        if (slice.size == 1 && text.length < 12 && to < words.size) cost += 5.0
        // Fixed per-cue cost keeps the DP from fragmenting into tiny cues.
        cost += 3.0

        return if (violation > 0.0 && !allowViolations) Double.POSITIVE_INFINITY else cost + violation
    }

    /**
     * Breaks [text] into at most [maxLines] lines of at most [maxCharsPerLine]
     * characters, minimising raggedness. Returns null when impossible.
     * A single word longer than a line is hard-split as a last resort.
     */
    fun breakLines(
        text: String,
        maxCharsPerLine: Int,
        maxLines: Int,
    ): List<String>? {
        val words = text.split(" ").filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        if (words.any { it.length > maxCharsPerLine }) {
            val pieces =
                words.flatMap { word ->
                    if (word.length <= maxCharsPerLine) {
                        listOf(word)
                    } else {
                        word.chunked(maxCharsPerLine)
                    }
                }
            return packGreedy(pieces, maxCharsPerLine, maxLines)
        }
        // DP over words x lines minimising squared slack of all but last line.
        val n = words.size
        val prefix = IntArray(n + 1)
        for (i in words.indices) prefix[i + 1] = prefix[i] + words[i].length + 1

        fun lineLength(
            from: Int,
            to: Int,
        ): Int = prefix[to] - prefix[from] - 1
        val infinity = Double.POSITIVE_INFINITY
        var dp = DoubleArray(n + 1) { infinity }.also { it[0] = 0.0 }
        val parents = mutableListOf<IntArray>()
        for (line in 1..maxLines) {
            val next = DoubleArray(n + 1) { infinity }
            val parent = IntArray(n + 1) { -1 }
            for (end in 1..n) {
                for (start in 0 until end) {
                    if (dp[start] >= infinity) continue
                    val len = lineLength(start, end)
                    if (len > maxCharsPerLine) continue
                    val slack = (maxCharsPerLine - len).toDouble()
                    val penalty = if (end == n) slack * 0.1 else slack * slack * 0.01
                    if (dp[start] + penalty < next[end]) {
                        next[end] = dp[start] + penalty
                        parent[end] = start
                    }
                }
            }
            parents += parent
            dp = next
            if (dp[n] < infinity) {
                val lines = mutableListOf<String>()
                var cursor = n
                for (l in line downTo 1) {
                    val prev = parents[l - 1][cursor]
                    if (prev < 0) break
                    lines += words.subList(prev, cursor).joinToString(" ")
                    cursor = prev
                }
                if (cursor == 0) return lines.reversed()
            }
        }
        return null
    }

    private fun packGreedy(
        pieces: List<String>,
        maxCharsPerLine: Int,
        maxLines: Int,
    ): List<String>? {
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        for (piece in pieces) {
            val candidate = if (current.isEmpty()) piece else "$current $piece"
            if (candidate.length <= maxCharsPerLine) {
                current = StringBuilder(candidate)
            } else {
                if (current.isNotEmpty()) lines += current.toString()
                current = StringBuilder(piece)
            }
        }
        if (current.isNotEmpty()) lines += current.toString()
        return if (lines.size <= maxLines) lines else null
    }

    private fun buildCue(
        index: Int,
        words: List<TimedWord>,
        from: Int,
        to: Int,
        c: CaptionConstraints,
    ): CaptionCue {
        val slice = words.subList(from, to)
        val text = slice.joinToString(" ") { it.text }
        val lines =
            breakLines(text, c.maxCharsPerLine, c.maxLines)
                ?: listOf(text.take(c.maxCharsPerLine), text.drop(c.maxCharsPerLine).take(c.maxCharsPerLine))
                    .filter { it.isNotEmpty() }
        val start = slice.first().startMs
        var end = max(slice.last().endMs, start + 1)
        // Extend short cues toward the minimum duration when speech allows.
        if (end - start < c.minDurationMs) {
            val nextStart = if (to < words.size) words[to].startMs else end + c.minDurationMs
            end = min(start + c.minDurationMs, max(end, nextStart - c.minGapMs))
            if (end <= start) end = start + 1
        }
        return CaptionCue(index, TimeRange(start, end), lines, slice.firstNotNullOfOrNull { it.speaker })
    }

    private fun applyMinGap(
        cues: List<CaptionCue>,
        c: CaptionConstraints,
    ): List<CaptionCue> {
        if (cues.size < 2 || c.minGapMs == 0L) return cues
        val out = cues.toMutableList()
        for (i in 0 until out.size - 1) {
            val current = out[i]
            val next = out[i + 1]
            val gap = next.range.startMs - current.range.endMs
            if (gap < c.minGapMs) {
                val newEnd = max(current.range.startMs + 1, next.range.startMs - c.minGapMs)
                out[i] = current.copy(range = TimeRange(current.range.startMs, newEnd))
            }
        }
        return out
    }
}
