package com.rotalex.videostudio.core.engine.i18n

import kotlin.math.abs
import kotlin.math.ceil

/**
 * Subtitle line breaking and reading-speed quality checks.
 *
 * Line breaking prefers balanced lines (a pyramid / inverted pyramid is
 * easier to read than one full line plus a widow word), breaks at
 * punctuation and conjunctions when it can, and honours kinsoku rules
 * for Japanese/Chinese: closing punctuation never starts a line, opening
 * punctuation never ends one.
 */

/** Tunable limits for subtitle QA; defaults come from [LocaleProfile]. */
data class SubtitleRules(
    val maxCps: Double = 20.0,
    val maxLineChars: Int = 42,
    val maxLines: Int = 2,
    val minCueMs: Long = 833,
    val maxCueMs: Long = 7000,
    val minGapMs: Long = 80,
    /** Warn when a cue is readable but close to the CPS limit. */
    val cpsWarningRatio: Double = 0.9,
    /** Adult vs children reading speed is a profile choice, not code. */
    val requireTerminalPunctuation: Boolean = false,
) {
    init {
        require(maxCps > 0) { "maxCps must be positive" }
        require(maxLineChars > 0) { "maxLineChars must be positive" }
        require(maxLines in 1..4) { "maxLines out of range" }
        require(minCueMs >= 0 && maxCueMs >= minCueMs) { "cue duration range invalid" }
    }

    companion object {
        /** Rules from a locale profile, with project overrides applied. */
        fun fromProfile(
            profile: LocaleProfile,
            maxCps: Double = profile.subtitleMaxCps.toDouble(),
            maxLineChars: Int = profile.subtitleMaxLineChars,
            maxLines: Int = profile.subtitleMaxLines,
            minCueMs: Long = profile.subtitleMinCueMs,
        ): SubtitleRules =
            SubtitleRules(
                maxCps = maxCps,
                maxLineChars = maxLineChars,
                maxLines = maxLines,
                minCueMs = minCueMs,
            )

        /** Stricter rules for children's programmes (lower CPS). */
        fun children(profile: LocaleProfile): SubtitleRules =
            SubtitleRules(
                maxCps = (profile.subtitleMaxCps * 0.75).coerceAtLeast(10.0),
                maxLineChars = profile.subtitleMaxLineChars,
                maxLines = profile.subtitleMaxLines,
                minCueMs = maxOf(profile.subtitleMinCueMs, 1000),
            )
    }
}

/** One QA finding against a cue (index is 0-based in track order). */
data class SubtitleIssue(
    val cueIndex: Int,
    val code: String,
    val severity: CatalogIssueSeverity,
    val detail: String,
)

/** QA result for a whole track. */
data class SubtitleQaReport(
    val locale: LanguageTag,
    val cueCount: Int,
    val issues: List<SubtitleIssue>,
) {
    val errors: List<SubtitleIssue>
        get() = issues.filter { it.severity == CatalogIssueSeverity.ERROR }
    val warnings: List<SubtitleIssue>
        get() = issues.filter { it.severity == CatalogIssueSeverity.WARNING }
    val isClean: Boolean get() = issues.isEmpty()
    val passes: Boolean get() = errors.isEmpty()

    /** Issues grouped by code, counts descending, for summary UI. */
    fun countsByCode(): Map<String, Int> =
        issues
            .groupingBy { it.code }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .associate { it.key to it.value }
}

/** Line breaking algorithms. */
object LineBreaker {
    /** Characters that must not start a line (kinsoku + Latin closers). */
    private val NO_LINE_START: Set<Char> =
        setOf(
            '、',
            '。',
            '，',
            '．',
            '：',
            '；',
            '？',
            '！',
            '）',
            '〕',
            '］',
            '｝',
            '〉',
            '》',
            '」',
            '』',
            '】',
            '〙',
            '〗',
            '〟',
            '’',
            '”',
            '｠',
            '»',
            'ゝ',
            'ゞ',
            'ー',
            'ァ',
            'ィ',
            'ゥ',
            'ェ',
            'ォ',
            'ッ',
            'ャ',
            'ュ',
            'ョ',
            'ヮ',
            'ヵ',
            'ヶ',
            'ぁ',
            'ぃ',
            'ぅ',
            'ぇ',
            'ぉ',
            'っ',
            'ゃ',
            'ゅ',
            'ょ',
            'ゎ',
            'ㇰ',
            'ㇱ',
            'ㇲ',
            'ㇳ',
            'ㇴ',
            'ㇵ',
            'ㇶ',
            'ㇷ',
            'ㇸ',
            'ㇹ',
            'ㇺ',
            'ㇻ',
            'ㇼ',
            'ㇽ',
            'ㇾ',
            'ㇿ',
            '々',
            '〻',
            '…',
            '‥',
            '.',
            ',',
            '!',
            '?',
            ';',
            ':',
            ')',
            ']',
            '}',
            '%',
        )

    /** Characters that must not end a line (openers). */
    private val NO_LINE_END: Set<Char> =
        setOf(
            '（',
            '〔',
            '［',
            '｛',
            '〈',
            '《',
            '「',
            '『',
            '【',
            '〘',
            '〖',
            '〝',
            '‘',
            '“',
            '｟',
            '«',
            '(',
            '[',
            '{',
        )

    /**
     * Breaks [text] into at most [maxLines] lines of at most
     * [maxLineChars] visible characters, balanced. Existing `\n` breaks
     * are honoured as hard breaks first. When the text cannot fit, the
     * least-bad breaking is returned (overflow stays visible for QA
     * instead of being silently truncated).
     */
    fun breakLines(
        text: String,
        maxLineChars: Int,
        maxLines: Int = 2,
    ): List<String> {
        require(maxLineChars > 0) { "maxLineChars must be positive" }
        require(maxLines >= 1) { "maxLines must be >= 1" }
        val hardParts = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (hardParts.isEmpty()) return emptyList()
        if (hardParts.size >= maxLines) {
            // Already at/over the line budget: keep hard breaks, wrap any
            // single over-long part only if it is the sole part.
            return if (hardParts.size == 1) {
                wrapBalanced(hardParts[0], maxLineChars, maxLines)
            } else {
                hardParts
            }
        }
        if (hardParts.size > 1) return hardParts
        return wrapBalanced(hardParts[0], maxLineChars, maxLines)
    }

    /** Breaks using a locale profile's line limits. */
    fun breakLines(
        text: String,
        profile: LocaleProfile,
    ): List<String> = breakLines(text, profile.subtitleMaxLineChars, profile.subtitleMaxLines)

    /**
     * Balanced wrapping by dynamic programming: minimise the sum of
     * squared slack over all but the last line, with penalties for
     * breaking after weak words and bonuses for breaking at punctuation.
     * Spaceless scripts break per grapheme with kinsoku constraints.
     */
    fun wrapBalanced(
        text: String,
        maxLineChars: Int,
        maxLines: Int,
    ): List<String> {
        val trimmed = TextMetrics.collapseWhitespace(text)
        if (trimmed.isEmpty()) return emptyList()
        if (TextMetrics.graphemeCount(trimmed) <= maxLineChars) return listOf(trimmed)
        val script = TextMetrics.dominantScript(trimmed)
        val tokens =
            if (script.isSpaceless) {
                TextMetrics.graphemes(trimmed).filter { it.isNotBlank() }
            } else {
                trimmed.split(' ')
            }
        val separator = if (script.isSpaceless) "" else " "
        if (tokens.size == 1) return hardSplitToken(tokens[0], maxLineChars, maxLines)
        return wrapTokens(tokens, separator, maxLineChars, maxLines)
    }

    private fun hardSplitToken(
        token: String,
        maxLineChars: Int,
        maxLines: Int,
    ): List<String> {
        val clusters = TextMetrics.graphemes(token)
        val lines = mutableListOf<String>()
        var index = 0
        while (index < clusters.size && lines.size < maxLines - 1) {
            lines +=
                clusters
                    .subList(index, minOf(index + maxLineChars, clusters.size))
                    .joinToString("")
            index += maxLineChars
        }
        if (index < clusters.size) {
            lines += clusters.subList(index, clusters.size).joinToString("")
        }
        return lines
    }

    private fun wrapTokens(
        tokens: List<String>,
        separator: String,
        maxLineChars: Int,
        maxLines: Int,
    ): List<String> {
        val n = tokens.size
        val tokenLengths = tokens.map { TextMetrics.graphemeCount(it) }

        // lineLength(i, j): tokens[i until j] joined.
        fun lineLength(
            i: Int,
            j: Int,
        ): Int = tokenLengths.subList(i, j).sum() + separator.length * (j - i - 1)

        fun breakPenalty(beforeIndex: Int): Double {
            // Penalty for breaking before tokens[beforeIndex].
            if (beforeIndex <= 0 || beforeIndex >= n) return 0.0
            val prev = tokens[beforeIndex - 1]
            val next = tokens[beforeIndex]
            var penalty = 0.0
            if (next.firstOrNull() in NO_LINE_START) penalty += 10_000.0
            if (prev.lastOrNull() in NO_LINE_END) penalty += 10_000.0
            // Prefer breaking after clause punctuation.
            if (prev.endsWith(',') || prev.endsWith(';') || prev.endsWith(':')) penalty -= 40.0
            if (prev.endsWith('.') || prev.endsWith('!') || prev.endsWith('?')) penalty -= 80.0
            if (prev.endsWith('—') || prev.endsWith('–')) penalty -= 30.0
            // Avoid leaving articles/prepositions at line end (es/en/pt/fr/de).
            val weak =
                setOf(
                    "el",
                    "la",
                    "los",
                    "las",
                    "un",
                    "una",
                    "de",
                    "del",
                    "a",
                    "en",
                    "y",
                    "o",
                    "que",
                    "the",
                    "an",
                    "of",
                    "to",
                    "in",
                    "and",
                    "or",
                    "o",
                    "os",
                    "as",
                    "um",
                    "uma",
                    "do",
                    "da",
                    "e",
                    "le",
                    "les",
                    "des",
                    "du",
                    "et",
                    "der",
                    "die",
                    "das",
                    "und",
                    "den",
                    "dem",
                )
            if (prev.lowercase().trim(',', '.', ';', ':') in weak) penalty += 60.0
            // Avoid a one-word last line (widow).
            if (beforeIndex == n - 1) penalty += 120.0
            return penalty
        }

        // DP over (token index, lines used). Cost = squared slack of each
        // closed line + break penalties; overflow is heavily penalised
        // but allowed so output always exists.
        val infinity = Double.POSITIVE_INFINITY
        val cost = Array(n + 1) { DoubleArray(maxLines + 1) { infinity } }
        val choice = Array(n + 1) { IntArray(maxLines + 1) { -1 } }
        cost[0][0] = 0.0
        for (linesUsed in 0 until maxLines) {
            for (start in 0 until n) {
                val base = cost[start][linesUsed]
                if (base == infinity) continue
                for (end in start + 1..n) {
                    val length = lineLength(start, end)
                    val isLastLine = linesUsed == maxLines - 1 || end == n
                    if (length > maxLineChars && end > start + 1 && !isLastLine) {
                        // Longer only gets worse for non-final lines,
                        // unless kinsoku forces it; keep scanning a bit.
                        if (length > maxLineChars + 8) break
                    }
                    val slack = (maxLineChars - length).toDouble()
                    val lineCost =
                        when {
                            length > maxLineChars -> 5_000.0 + (length - maxLineChars) * 200.0
                            end == n -> 0.0 // last line slack is free
                            else -> slack * slack
                        }
                    val total = base + lineCost + breakPenalty(end)
                    val nextLines = linesUsed + 1
                    if (end == n) {
                        // Finishing early is allowed: record at any depth
                        // by also writing the final state.
                        if (total < cost[n][nextLines]) {
                            cost[n][nextLines] = total
                            choice[n][nextLines] = start
                        }
                    } else if (nextLines < maxLines || end == n) {
                        if (total < cost[end][nextLines]) {
                            cost[end][nextLines] = total
                            choice[end][nextLines] = start
                        }
                    }
                }
            }
        }
        var bestLines = -1
        var bestCost = infinity
        for (linesUsed in 1..maxLines) {
            if (cost[n][linesUsed] < bestCost) {
                bestCost = cost[n][linesUsed]
                bestLines = linesUsed
            }
        }
        if (bestLines < 0) {
            // Fallback: greedy (should not happen; DP always reaches n).
            return greedyWrap(tokens, separator, maxLineChars)
        }
        val breaks = mutableListOf<Int>()
        var at = n
        var depth = bestLines
        while (at > 0 && depth > 0) {
            val prev = choice[at][depth]
            if (prev < 0) break
            breaks += prev
            at = prev
            depth--
        }
        val starts = breaks.reversed()
        val lines = mutableListOf<String>()
        for (index in starts.indices) {
            val from = starts[index]
            val to = if (index + 1 < starts.size) starts[index + 1] else n
            lines += tokens.subList(from, to).joinToString(separator)
        }
        return lines.ifEmpty { listOf(tokens.joinToString(separator)) }
    }

    /** Simple greedy wrap, kept as a predictable baseline. */
    fun greedyWrap(
        text: String,
        maxLineChars: Int,
    ): List<String> {
        val tokens =
            TextMetrics
                .collapseWhitespace(text)
                .split(' ')
                .filter { it.isNotEmpty() }
        return greedyWrap(tokens, " ", maxLineChars)
    }

    private fun greedyWrap(
        tokens: List<String>,
        separator: String,
        maxLineChars: Int,
    ): List<String> {
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        for (token in tokens) {
            val candidate =
                if (current.isEmpty()) {
                    token
                } else {
                    current.toString() + separator + token
                }
            if (TextMetrics.graphemeCount(candidate) <= maxLineChars || current.isEmpty()) {
                current = StringBuilder(candidate)
            } else {
                lines += current.toString()
                current = StringBuilder(token)
            }
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines
    }

    /**
     * Re-breaks every cue of [track] to the profile limits, preserving
     * markup-free text and speaker labels as a `- ` dialogue dash when
     * two speakers share a cue is the caller's job; here speaker stays
     * metadata.
     */
    fun rebreakTrack(
        track: SubtitleTrack,
        profile: LocaleProfile,
    ): SubtitleTrack =
        track.mapText { cue ->
            breakLines(cue.plainText, profile).joinToString("\n")
        }

    /** True when [line] starts with a character that must not start one. */
    fun startsWithForbidden(line: String): Boolean = line.firstOrNull() in NO_LINE_START

    /** True when [line] ends with an opening character. */
    fun endsWithForbidden(line: String): Boolean = line.lastOrNull() in NO_LINE_END
}

/** Reading-speed math and track QA. */
object ReadingSpeed {
    /** Milliseconds needed to read [text] at [maxCps]. */
    fun requiredMs(
        text: String,
        maxCps: Double,
    ): Long {
        require(maxCps > 0) { "maxCps must be positive" }
        val chars =
            TextMetrics.graphemeCount(
                TextMetrics.collapseWhitespace(SubtitleMarkup.strip(text)),
            )
        return ceil(chars / maxCps * 1000).toLong()
    }

    /** Milliseconds needed for [cue]'s text under [rules]. */
    fun requiredMs(
        cue: SubtitleCue,
        rules: SubtitleRules,
    ): Long = maxOf(requiredMs(cue.plainOneLine, rules.maxCps), rules.minCueMs)

    /** CPS of [text] shown for [durationMs]. */
    fun cps(
        text: String,
        durationMs: Long,
    ): Double {
        if (durationMs <= 0) return Double.POSITIVE_INFINITY
        val chars =
            TextMetrics.graphemeCount(
                TextMetrics.collapseWhitespace(SubtitleMarkup.strip(text)),
            )
        return chars / (durationMs / 1000.0)
    }

    /**
     * Suggests a duration for a new cue: reading time clamped to
     * [rules.minCueMs]..[rules.maxCueMs], never beyond [availableMs]
     * when given (next cue start minus gap).
     */
    fun suggestedDurationMs(
        text: String,
        rules: SubtitleRules,
        availableMs: Long? = null,
    ): Long {
        var duration =
            requiredMs(text, rules.maxCps)
                .coerceIn(rules.minCueMs, rules.maxCueMs)
        if (availableMs != null) duration = minOf(duration, maxOf(availableMs, 0))
        return duration
    }

    /** Full QA pass over [track] under [rules]. */
    fun checkTrack(
        track: SubtitleTrack,
        rules: SubtitleRules,
    ): SubtitleQaReport {
        val issues = mutableListOf<SubtitleIssue>()
        track.cues.forEachIndexed { index, cue ->
            checkCue(cue, index, rules, issues)
            val next = track.cues.getOrNull(index + 1)
            if (next != null) {
                val gap = cue.gapTo(next)
                when {
                    gap < 0 ->
                        issues +=
                            SubtitleIssue(
                                index,
                                "overlap",
                                CatalogIssueSeverity.ERROR,
                                "overlaps next cue by ${-gap} ms",
                            )
                    gap < rules.minGapMs ->
                        issues +=
                            SubtitleIssue(
                                index,
                                "gap-too-small",
                                CatalogIssueSeverity.WARNING,
                                "gap $gap ms < ${rules.minGapMs} ms",
                            )
                }
            }
        }
        return SubtitleQaReport(track.locale, track.size, issues)
    }

    /** QA with rules derived from the track locale's profile. */
    fun checkTrack(track: SubtitleTrack): SubtitleQaReport =
        checkTrack(
            track,
            SubtitleRules.fromProfile(LocaleProfiles.resolve(track.locale)),
        )

    private fun checkCue(
        cue: SubtitleCue,
        index: Int,
        rules: SubtitleRules,
        issues: MutableList<SubtitleIssue>,
    ) {
        fun error(
            code: String,
            detail: String,
        ) {
            issues += SubtitleIssue(index, code, CatalogIssueSeverity.ERROR, detail)
        }

        fun warning(
            code: String,
            detail: String,
        ) {
            issues += SubtitleIssue(index, code, CatalogIssueSeverity.WARNING, detail)
        }
        val plain = cue.plainText
        if (plain.isBlank()) {
            error("empty-cue", "cue has no visible text")
            return
        }
        if (cue.durationMs < rules.minCueMs) {
            error(
                "duration-too-short",
                "${cue.durationMs} ms < ${rules.minCueMs} ms minimum",
            )
        }
        if (cue.durationMs > rules.maxCueMs) {
            warning(
                "duration-too-long",
                "${cue.durationMs} ms > ${rules.maxCueMs} ms maximum",
            )
        }
        val cps = cue.charsPerSecond
        when {
            cps > rules.maxCps ->
                error(
                    "reading-speed",
                    "%.1f CPS > %.1f CPS limit".format(cps, rules.maxCps),
                )
            cps > rules.maxCps * rules.cpsWarningRatio ->
                warning(
                    "reading-speed-near-limit",
                    "%.1f CPS near %.1f CPS limit".format(cps, rules.maxCps),
                )
        }
        val lines = cue.lines
        if (lines.size > rules.maxLines) {
            error("too-many-lines", "${lines.size} lines > ${rules.maxLines}")
        }
        lines.forEachIndexed { lineIndex, line ->
            val plainLine = SubtitleMarkup.strip(line)
            val length = TextMetrics.graphemeCount(plainLine)
            if (length > rules.maxLineChars) {
                error(
                    "line-too-long",
                    "line ${lineIndex + 1}: $length chars > ${rules.maxLineChars}",
                )
            }
            if (plainLine != plainLine.trim()) {
                warning("line-whitespace", "line ${lineIndex + 1} has edge whitespace")
            }
            if (plainLine.contains("  ")) {
                warning("double-space", "line ${lineIndex + 1} has double spaces")
            }
            if (LineBreaker.startsWithForbidden(plainLine.trim())) {
                warning(
                    "line-starts-with-punctuation",
                    "line ${lineIndex + 1} starts with closing punctuation",
                )
            }
            if (LineBreaker.endsWithForbidden(plainLine.trim())) {
                warning(
                    "line-ends-with-opener",
                    "line ${lineIndex + 1} ends with opening punctuation",
                )
            }
        }
        if (lines.size == 2) {
            val first = TextMetrics.graphemeCount(SubtitleMarkup.strip(lines[0]))
            val second = TextMetrics.graphemeCount(SubtitleMarkup.strip(lines[1]))
            if (abs(first - second) > rules.maxLineChars / 2 && minOf(first, second) < 8) {
                warning(
                    "unbalanced-lines",
                    "line lengths $first / $second are very unbalanced",
                )
            }
        }
        if (rules.requireTerminalPunctuation) {
            val last = cue.plainOneLine.lastOrNull()
            if (last != null && last !in setOf('.', '!', '?', '…', '。', '！', '？', '"', '”', '»')) {
                warning("no-terminal-punctuation", "cue does not end with punctuation")
            }
        }
        if (cue.plainOneLine.contains("...")) {
            warning("three-dots", "use … instead of ...")
        }
        if (cue.plainOneLine.any { it == '\t' }) {
            warning("tab-character", "cue contains a tab")
        }
    }

    /**
     * Auto-fix pass: re-break lines, extend into gaps for CPS, fix
     * overlaps. Returns the fixed track plus the report of what remains.
     * Text content is never rewritten beyond line breaks.
     */
    fun autoFix(
        track: SubtitleTrack,
        profile: LocaleProfile,
        rules: SubtitleRules = SubtitleRules.fromProfile(profile),
    ): Pair<SubtitleTrack, SubtitleQaReport> {
        var fixed = LineBreaker.rebreakTrack(track, profile)
        fixed = fixed.extendIntoGaps(maxExtensionMs = 2000, minGapMs = rules.minGapMs)
        fixed = fixed.fixOverlaps(minGapMs = 0)
        // Enforce minimum duration where the following gap allows it.
        val cues =
            fixed.cues.mapIndexed { index, cue ->
                if (cue.durationMs >= rules.minCueMs) {
                    cue
                } else {
                    val nextStart = fixed.cues.getOrNull(index + 1)?.startMs ?: Long.MAX_VALUE
                    val limit = minOf(cue.startMs + rules.minCueMs, nextStart - rules.minGapMs)
                    if (limit > cue.endMs) cue.copy(endMs = limit) else cue
                }
            }
        fixed = SubtitleTrack(fixed.locale, cues, fixed.title, fixed.forced, fixed.sdh)
        return fixed to checkTrack(fixed, rules)
    }
}
