package com.rotalex.videostudio.core.engine.a11y

import kotlin.math.max
import kotlin.math.min

/** How an audio-description track is delivered. */
enum class AdDelivery { STANDARD_GAPS, EXTENDED, INTEGRATED }

/** One audio-description utterance placed in a dialogue gap. */
data class AdUtterance(
    val range: TimeRange,
    val text: String,
    val sourceEventId: String,
    val priority: SemanticPriority,
    val estimatedSpeechMs: Long,
) {
    /** Slack between estimated speech and the available window. */
    val slackMs: Long get() = range.durationMs - estimatedSpeechMs

    /** True when the narration fits the window at the planned rate. */
    val fits: Boolean get() = slackMs >= 0L
}

/** A description that could not be placed, with the reason. */
data class UnplacedDescription(
    val eventId: String,
    val text: String,
    val reason: String,
)

/** Result of planning an audio-description track. */
data class AdPlan(
    val utterances: List<AdUtterance>,
    val unplaced: List<UnplacedDescription>,
    val delivery: AdDelivery,
    val totalSpeechMs: Long,
    val gapCoverageRatio: Double,
) {
    /** True when every critical/high description was placed. */
    val complete: Boolean get() = unplaced.none { it.reason.startsWith("critical") }
}

/** Options for audio-description planning. */
data class AdOptions(
    val wordsPerMinute: Double = 160.0,
    val minGapMs: Long = 700L,
    val guardMs: Long = 120L,
    val delivery: AdDelivery = AdDelivery.STANDARD_GAPS,
    val maxUtteranceMs: Long = 12_000L,
) {
    init {
        require(wordsPerMinute in 60.0..320.0) { "wordsPerMinute out of range" }
        require(minGapMs >= 0L && guardMs >= 0L) { "gaps must be >= 0" }
    }
}

/**
 * Plans audio description into the gaps of a semantic ledger.
 *
 * Standard AD may only speak where nobody else does, so placement is a
 * scheduling problem: description events (visual actions, on-screen text)
 * compete for dialogue-free gaps. The planner assigns each description to
 * the earliest gap that can hold it at the narration rate, highest priority
 * first, splitting long descriptions at sentence boundaries when a single
 * gap is too small. Extended delivery reports how much the picture would
 * need to pause instead of dropping content.
 */
object AudioDescription {
    private val blockingKinds =
        setOf(
            SemanticKind.DIALOGUE,
            SemanticKind.NARRATION,
            SemanticKind.MUSIC,
        )

    /** Estimated narration time for [text] at [wordsPerMinute]. */
    fun estimateSpeechMs(
        text: String,
        wordsPerMinute: Double,
    ): Long {
        val words = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        if (words == 0) return 0L
        val byWords = words * 60_000.0 / wordsPerMinute
        // Punctuation pauses: commas and sentence ends add breath time.
        val pauses = text.count { it == ',' } * 120.0 + text.count { it in ".!?" } * 250.0
        return (byWords + pauses).toLong()
    }

    /** Dialogue-free gaps of [ledger] usable for description. */
    fun usableGaps(
        ledger: SemanticLedger,
        options: AdOptions = AdOptions(),
    ): List<TimeRange> =
        ledger
            .gaps(blockingKinds, options.minGapMs)
            .mapNotNull { gap ->
                val start = gap.startMs + options.guardMs
                val end = gap.endMs - options.guardMs
                if (end - start >= options.minGapMs - options.guardMs * 2 && end > start) TimeRange(start, end) else null
            }.filter { it.durationMs >= 300L }

    /** Plans description for every description-needing event in [ledger]. */
    fun plan(
        ledger: SemanticLedger,
        options: AdOptions = AdOptions(),
    ): AdPlan {
        val gaps = usableGaps(ledger, options).toMutableList()
        val totalGapMs = gaps.sumOf { it.durationMs }
        val descriptions =
            ledger
                .descriptionEvents()
                .filter { it.text.isNotBlank() }
                .sortedWith(
                    compareByDescending<SemanticEvent> { it.priority.weight }
                        .thenBy { it.range.startMs },
                )
        val utterances = mutableListOf<AdUtterance>()
        val unplaced = mutableListOf<UnplacedDescription>()

        for (event in descriptions) {
            val pieces = splitForSpeech(event.text, options)
            var placedAll = true
            for (piece in pieces) {
                val needed = estimateSpeechMs(piece, options.wordsPerMinute)
                val gapIndex = findGap(gaps, event, needed, options)
                if (gapIndex < 0) {
                    placedAll = false
                    if (options.delivery == AdDelivery.EXTENDED) {
                        // Extended AD pauses the picture at the event start.
                        val start = event.range.startMs
                        utterances +=
                            AdUtterance(
                                TimeRange(start, start + needed),
                                piece,
                                event.id,
                                event.priority,
                                needed,
                            )
                        placedAll = true
                    }
                    continue
                }
                val gap = gaps[gapIndex]
                val start = max(gap.startMs, min(event.range.startMs, gap.endMs - needed))
                val placed = TimeRange(start, start + needed)
                utterances += AdUtterance(placed, piece, event.id, event.priority, needed)
                // Carve the used interval out of the free-gap list.
                gaps.removeAt(gapIndex)
                if (placed.startMs - gap.startMs >= 300L) gaps += TimeRange(gap.startMs, placed.startMs)
                if (gap.endMs - placed.endMs >= 300L) gaps += TimeRange(placed.endMs, gap.endMs)
                gaps.sortBy { it.startMs }
            }
            if (!placedAll) {
                val prefix = if (event.priority.weight >= SemanticPriority.HIGH.weight) "critical: " else ""
                unplaced +=
                    UnplacedDescription(
                        event.id,
                        event.text,
                        prefix + "no dialogue gap can hold ${estimateSpeechMs(event.text, options.wordsPerMinute)}ms of narration",
                    )
            }
        }

        val sorted = utterances.sortedBy { it.range.startMs }
        val speechMs = sorted.sumOf { it.estimatedSpeechMs }
        return AdPlan(
            utterances = sorted,
            unplaced = unplaced,
            delivery = options.delivery,
            totalSpeechMs = speechMs,
            gapCoverageRatio = if (totalGapMs == 0L) 0.0 else speechMs.toDouble() / totalGapMs,
        )
    }

    /**
     * Picks the best gap for a description: prefer gaps overlapping or just
     * before the visual event (describe before it happens when possible,
     * never long after), then the tightest fit to waste least gap space.
     */
    private fun findGap(
        gaps: List<TimeRange>,
        event: SemanticEvent,
        neededMs: Long,
        options: AdOptions,
    ): Int {
        var bestIndex = -1
        var bestScore = Double.POSITIVE_INFINITY
        for ((index, gap) in gaps.withIndex()) {
            if (gap.durationMs < neededMs) continue
            if (neededMs > options.maxUtteranceMs && gap.durationMs < neededMs) continue
            // Describing more than 4s after the visual is confusing.
            if (gap.startMs > event.range.endMs + 4_000L) continue
            val distance =
                when {
                    gap.overlaps(event.range) -> 0.0
                    gap.endMs <= event.range.startMs -> (event.range.startMs - gap.endMs) / 1000.0
                    else -> (gap.startMs - event.range.endMs) / 500.0 // after is worse
                }
            val waste = (gap.durationMs - neededMs) / 1000.0
            val score = distance * 2.0 + waste * 0.25
            if (score < bestScore) {
                bestScore = score
                bestIndex = index
            }
        }
        return bestIndex
    }

    /** Splits long description text into sentence pieces that fit one gap. */
    fun splitForSpeech(
        text: String,
        options: AdOptions = AdOptions(),
    ): List<String> {
        val trimmed = text.trim()
        if (estimateSpeechMs(trimmed, options.wordsPerMinute) <= options.maxUtteranceMs) {
            return listOf(trimmed)
        }
        val sentences = trimmed.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        val pieces = mutableListOf<String>()
        var current = StringBuilder()
        for (sentence in sentences) {
            val candidate = if (current.isEmpty()) sentence else "$current $sentence"
            if (estimateSpeechMs(candidate, options.wordsPerMinute) <= options.maxUtteranceMs || current.isEmpty()) {
                current = StringBuilder(candidate)
            } else {
                pieces += current.toString()
                current = StringBuilder(sentence)
            }
        }
        if (current.isNotEmpty()) pieces += current.toString()
        return pieces
    }

    /**
     * Suggests a shortened description that fits [availableMs] by dropping
     * low-information clauses. Returns null when even the first clause is
     * too long, signalling the script itself must change.
     */
    fun shortenToFit(
        text: String,
        availableMs: Long,
        options: AdOptions = AdOptions(),
    ): String? {
        if (estimateSpeechMs(text, options.wordsPerMinute) <= availableMs) return text.trim()
        val clauses = text.split(Regex("[,;]")).map { it.trim() }.filter { it.isNotEmpty() }
        var kept = ""
        for (clause in clauses) {
            val candidate = if (kept.isEmpty()) clause else "$kept, $clause"
            if (estimateSpeechMs(candidate, options.wordsPerMinute) <= availableMs) kept = candidate else break
        }
        return kept.ifEmpty { null }
    }

    /** Ducking gain (dB) for programme audio under an AD utterance. */
    fun duckingGainDb(
        utterance: AdUtterance,
        baseDb: Double = -12.0,
    ): Double = if (utterance.priority == SemanticPriority.CRITICAL) baseDb - 3.0 else baseDb

    /** Validates a plan: no overlaps, everything fits its window. */
    fun validate(
        plan: AdPlan,
        ledger: SemanticLedger,
    ): List<String> {
        val problems = mutableListOf<String>()
        val sorted = plan.utterances.sortedBy { it.range.startMs }
        for (i in 0 until sorted.size - 1) {
            if (sorted[i].range.overlaps(sorted[i + 1].range)) {
                problems += "utterances ${sorted[i].sourceEventId} and ${sorted[i + 1].sourceEventId} overlap"
            }
        }
        for (utterance in sorted) {
            if (!utterance.fits) problems += "utterance for ${utterance.sourceEventId} does not fit its gap"
            if (utterance.range.endMs > ledger.timelineMs && plan.delivery == AdDelivery.STANDARD_GAPS) {
                problems += "utterance for ${utterance.sourceEventId} ends after timeline"
            }
        }
        return problems
    }
}
