package com.rotalex.videostudio.core.engine.collab

/**
 * Anchoring comments to transcript words. A reviewer can select spoken
 * words; the anchor stores the word span plus its frame range, and can be
 * re-located after a transcript edit by fuzzy phrase search.
 */

data class TranscriptWord(
    val index: Int,
    val text: String,
    val startFrame: Long,
    val endFrame: Long,
    val speakerId: String? = null,
) {
    init {
        require(index >= 0) { "word index must not be negative" }
        require(endFrame >= startFrame) { "word end before start" }
        require(text.isNotBlank()) { "word text required" }
    }

    val normalized: String get() = text.lowercase().trim('.', ',', '!', '?', '"', '\'')
}

data class Transcript(
    val videoId: VideoId,
    val words: List<TranscriptWord>,
) {
    init {
        require(words.zipWithNext().all { (a, b) -> a.index < b.index }) {
            "words must be ordered by index"
        }
    }

    fun wordAtFrame(frame: Long): TranscriptWord? =
        words.firstOrNull { frame in it.startFrame..it.endFrame }
            ?: words.minByOrNull { kotlin.math.abs(it.startFrame - frame) }

    fun wordsInRange(range: FrameRange): List<TranscriptWord> = words.filter { FrameRange(it.startFrame, it.endFrame).overlaps(range) }

    fun textInRange(range: FrameRange): String = wordsInRange(range).joinToString(" ") { it.text }

    fun speakers(): Set<String> = words.mapNotNull { it.speakerId }.toSet()

    fun speakingFramesBySpeaker(): Map<String, Long> =
        words
            .filter { it.speakerId != null }
            .groupBy { it.speakerId!! }
            .mapValues { (_, speakerWords) ->
                speakerWords.sumOf { it.endFrame - it.startFrame + 1 }
            }
}

data class TranscriptAnchor(
    val startWordIndex: Int,
    val endWordIndex: Int,
    val quotedText: String,
    val frameRange: FrameRange,
) {
    init {
        require(endWordIndex >= startWordIndex) { "word span inverted" }
    }

    fun toAnchor(): Anchor = Anchor.RangeAnchor(frameRange)
}

object TranscriptAnchoring {
    fun anchorForSpan(
        transcript: Transcript,
        startWord: Int,
        endWord: Int,
    ): TranscriptAnchor? {
        val span = transcript.words.filter { it.index in startWord..endWord }
        if (span.isEmpty()) return null
        return TranscriptAnchor(
            startWordIndex = span.first().index,
            endWordIndex = span.last().index,
            quotedText = span.joinToString(" ") { it.text },
            frameRange = FrameRange(span.first().startFrame, span.last().endFrame),
        )
    }

    fun anchorForFrameRange(
        transcript: Transcript,
        range: FrameRange,
    ): TranscriptAnchor? {
        val span = transcript.wordsInRange(range)
        if (span.isEmpty()) return null
        return anchorForSpan(transcript, span.first().index, span.last().index)
    }

    /**
     * Finds a phrase in the transcript (normalised, punctuation-insensitive).
     * Returns every match as a word span, earliest first.
     */
    fun findPhrase(
        transcript: Transcript,
        phrase: String,
    ): List<TranscriptAnchor> {
        val wanted =
            phrase
                .lowercase()
                .split(Regex("\\s+"))
                .map { it.trim('.', ',', '!', '?', '"', '\'') }
                .filter { it.isNotEmpty() }
        if (wanted.isEmpty() || wanted.size > transcript.words.size) return emptyList()
        val results = mutableListOf<TranscriptAnchor>()
        for (start in 0..transcript.words.size - wanted.size) {
            val window = transcript.words.subList(start, start + wanted.size)
            if (window.map { it.normalized } == wanted) {
                anchorForSpan(transcript, window.first().index, window.last().index)
                    ?.let { results.add(it) }
            }
        }
        return results
    }

    /**
     * Re-locates an anchor after transcript edits: exact phrase first, then
     * best fuzzy window by token overlap. Null when nothing is close.
     */
    fun relocate(
        anchor: TranscriptAnchor,
        newTranscript: Transcript,
        minSimilarityPermille: Int = 600,
    ): TranscriptAnchor? {
        val exact = findPhrase(newTranscript, anchor.quotedText)
        if (exact.isNotEmpty()) {
            // Prefer the match nearest the original frame.
            return exact.minByOrNull {
                kotlin.math.abs(it.frameRange.start - anchor.frameRange.start)
            }
        }
        val wanted =
            anchor.quotedText
                .lowercase()
                .split(Regex("\\s+"))
                .map { it.trim('.', ',', '!', '?') }
                .filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return null
        var best: TranscriptAnchor? = null
        var bestScore = 0
        val windowSize = wanted.size
        if (windowSize > newTranscript.words.size) return null
        for (start in 0..newTranscript.words.size - windowSize) {
            val window = newTranscript.words.subList(start, start + windowSize)
            val matches = window.indices.count { window[it].normalized == wanted[it] }
            val score = matches * 1000 / windowSize
            if (score > bestScore) {
                bestScore = score
                best = anchorForSpan(newTranscript, window.first().index, window.last().index)
            }
        }
        return if (bestScore >= minSimilarityPermille) best else null
    }

    /** Caption cue check: words per second and line length heuristics. */
    data class CaptionIssue(
        val wordIndex: Int,
        val message: String,
    )

    fun captionIssues(
        transcript: Transcript,
        rate: FrameRate,
        maxWordsPerSecond: Int = 4,
    ): List<CaptionIssue> {
        val issues = mutableListOf<CaptionIssue>()
        for (word in transcript.words) {
            val durationMicros = rate.framesToMicros(word.endFrame - word.startFrame + 1)
            if (durationMicros > 0) {
                val wordsPerSecond = 1_000_000.0 / durationMicros
                if (wordsPerSecond > maxWordsPerSecond * 3) {
                    issues.add(
                        CaptionIssue(
                            word.index,
                            "word '${word.text}' flashed too fast to read",
                        ),
                    )
                }
            }
            if (word.text.length > 24) {
                issues.add(CaptionIssue(word.index, "very long token '${word.text.take(12)}…'"))
            }
        }
        return issues
    }
}
