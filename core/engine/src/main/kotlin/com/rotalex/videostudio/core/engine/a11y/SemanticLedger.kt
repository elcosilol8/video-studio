package com.rotalex.videostudio.core.engine.a11y

import kotlin.math.max
import kotlin.math.min

/** Kind of semantic event recorded on the accessibility ledger. */
enum class SemanticKind {
    DIALOGUE,
    NARRATION,
    SOUND_EFFECT,
    MUSIC,
    VISUAL_ACTION,
    ON_SCREEN_TEXT,
    SPEAKER_CHANGE,
    SCENE_CHANGE,
    SILENCE,
    AMBIENCE,
    IMPORTANT_VISUAL,
}

/** Importance of a semantic event for captioning and audio description. */
enum class SemanticPriority(
    val weight: Int,
) {
    CRITICAL(100),
    HIGH(70),
    NORMAL(40),
    LOW(15),
    DECORATIVE(0),
}

/** A half-open time range in milliseconds: [startMs, endMs). */
data class TimeRange(
    val startMs: Long,
    val endMs: Long,
) {
    init {
        require(startMs >= 0L) { "startMs must be >= 0" }
        require(endMs >= startMs) { "endMs must be >= startMs" }
    }

    /** Duration in milliseconds. */
    val durationMs: Long get() = endMs - startMs

    /** True when [ms] lies inside this range. */
    fun contains(ms: Long): Boolean = ms in startMs until endMs || (durationMs == 0L && ms == startMs)

    /** True when this range intersects [other] with positive length. */
    fun overlaps(other: TimeRange): Boolean = startMs < other.endMs && other.startMs < endMs

    /** Intersection, or null when disjoint. */
    fun intersect(other: TimeRange): TimeRange? {
        val s = max(startMs, other.startMs)
        val e = min(endMs, other.endMs)
        return if (e > s) TimeRange(s, e) else null
    }

    /** Smallest range covering both ranges. */
    fun union(other: TimeRange): TimeRange = TimeRange(min(startMs, other.startMs), max(endMs, other.endMs))

    /** Gap between disjoint ranges in ms; 0 when overlapping or touching. */
    fun gapTo(other: TimeRange): Long =
        when {
            overlaps(other) -> 0L
            endMs <= other.startMs -> other.startMs - endMs
            else -> startMs - other.endMs
        }

    /** This range shifted by [deltaMs], clamped so it never starts before zero. */
    fun shifted(deltaMs: Long): TimeRange {
        val s = max(0L, startMs + deltaMs)
        return TimeRange(s, s + durationMs)
    }

    /** This range expanded by [padMs] on both sides, clamped at zero. */
    fun expanded(padMs: Long): TimeRange = TimeRange(max(0L, startMs - padMs), endMs + padMs)
}

/** One immutable entry of the semantic ledger. */
data class SemanticEvent(
    val id: String,
    val kind: SemanticKind,
    val range: TimeRange,
    val text: String,
    val speaker: String? = null,
    val priority: SemanticPriority = SemanticPriority.NORMAL,
    val language: String = "es",
    val sourceSceneId: String? = null,
    val tags: Set<String> = emptySet(),
) {
    init {
        require(id.isNotBlank()) { "id must not be blank" }
        require(language.isNotBlank()) { "language must not be blank" }
    }

    /** True for events a deaf viewer cannot perceive without captions. */
    val needsCaption: Boolean
        get() =
            kind in
                setOf(
                    SemanticKind.DIALOGUE,
                    SemanticKind.NARRATION,
                    SemanticKind.SOUND_EFFECT,
                    SemanticKind.MUSIC,
                    SemanticKind.SPEAKER_CHANGE,
                    SemanticKind.AMBIENCE,
                ) &&
                priority != SemanticPriority.DECORATIVE

    /** True for events a blind viewer cannot perceive without audio description. */
    val needsAudioDescription: Boolean
        get() =
            kind in
                setOf(
                    SemanticKind.VISUAL_ACTION,
                    SemanticKind.ON_SCREEN_TEXT,
                    SemanticKind.IMPORTANT_VISUAL,
                    SemanticKind.SCENE_CHANGE,
                ) &&
                priority != SemanticPriority.DECORATIVE

    /** Character count used by reading-speed calculations. */
    val charCount: Int get() = text.trim().length
}

/** A validation problem found in a ledger. */
data class LedgerIssue(
    val eventId: String?,
    val code: String,
    val message: String,
    val severity: SemanticPriority,
)

/** Coverage summary of a ledger over a timeline. */
data class LedgerCoverage(
    val timelineMs: Long,
    val captionedMs: Long,
    val describedMs: Long,
    val dialogueMs: Long,
    val silenceMs: Long,
    val eventCount: Int,
    val uncoveredCriticalIds: List<String>,
) {
    /** Fraction of the timeline covered by caption-needing events, 0..1. */
    val captionRatio: Double get() = if (timelineMs == 0L) 0.0 else captionedMs.toDouble() / timelineMs

    /** Fraction of the timeline covered by description-needing events, 0..1. */
    val descriptionRatio: Double get() = if (timelineMs == 0L) 0.0 else describedMs.toDouble() / timelineMs
}

/**
 * Immutable semantic ledger: the single source of truth describing what a
 * video means over time. Captions, SDH, audio description, the calm variant
 * and semantic QA are all derived from a ledger, never edited independently,
 * so the accessible tracks cannot drift away from the picture.
 */
class SemanticLedger(
    events: List<SemanticEvent>,
    val timelineMs: Long,
) {
    /** Events sorted by start, then end, then id (deterministic order). */
    val events: List<SemanticEvent> =
        events.sortedWith(
            compareBy({ it.range.startMs }, { it.range.endMs }, { it.id }),
        )

    init {
        require(timelineMs >= 0L) { "timelineMs must be >= 0" }
        val ids = this.events.map { it.id }
        require(ids.size == ids.toSet().size) { "duplicate event ids in ledger" }
    }

    /** Events of one [kind], in ledger order. */
    fun ofKind(kind: SemanticKind): List<SemanticEvent> = events.filter { it.kind == kind }

    /** Events active at [ms]. */
    fun at(ms: Long): List<SemanticEvent> = events.filter { it.range.contains(ms) }

    /** Events intersecting [range]. */
    fun inRange(range: TimeRange): List<SemanticEvent> = events.filter { it.range.overlaps(range) }

    /** Distinct speakers in first-appearance order. */
    fun speakers(): List<String> = events.mapNotNull { it.speaker }.distinct()

    /** Events that must appear in captions. */
    fun captionEvents(): List<SemanticEvent> = events.filter { it.needsCaption }

    /** Events that must be covered by audio description. */
    fun descriptionEvents(): List<SemanticEvent> = events.filter { it.needsAudioDescription }

    /** Returns a new ledger with [event] added. */
    fun plus(event: SemanticEvent): SemanticLedger = SemanticLedger(events + event, timelineMs)

    /** Returns a new ledger without the event [id]. */
    fun minus(id: String): SemanticLedger = SemanticLedger(events.filterNot { it.id == id }, timelineMs)

    /** Returns a new ledger keeping only events matching [predicate]. */
    fun filter(predicate: (SemanticEvent) -> Boolean): SemanticLedger = SemanticLedger(events.filter(predicate), timelineMs)

    /**
     * Merges adjacent events of the same kind and speaker separated by at most
     * [maxGapMs], joining their text with a single space. Useful to coalesce
     * word-level dialogue into utterance-level entries before captioning.
     */
    fun coalesce(maxGapMs: Long): SemanticLedger {
        if (events.isEmpty()) return this
        val out = mutableListOf<SemanticEvent>()
        var current = events.first()
        for (next in events.drop(1)) {
            val mergeable =
                next.kind == current.kind &&
                    next.speaker == current.speaker &&
                    next.language == current.language &&
                    next.range.startMs - current.range.endMs in 0..maxGapMs
            current =
                if (mergeable) {
                    current.copy(
                        range = current.range.union(next.range),
                        text = listOf(current.text.trim(), next.text.trim()).filter { it.isNotEmpty() }.joinToString(" "),
                        priority = if (next.priority.weight > current.priority.weight) next.priority else current.priority,
                        tags = current.tags + next.tags,
                    )
                } else {
                    out += current
                    next
                }
        }
        out += current
        return SemanticLedger(out, timelineMs)
    }

    /**
     * Free intervals where no event of [blocking] kinds is active. These are
     * the gaps audio description can be inserted into.
     */
    fun gaps(
        blocking: Set<SemanticKind>,
        minGapMs: Long = 0L,
    ): List<TimeRange> {
        val busy = mergeRanges(events.filter { it.kind in blocking }.map { it.range })
        val free = mutableListOf<TimeRange>()
        var cursor = 0L
        for (range in busy) {
            if (range.startMs > cursor) free += TimeRange(cursor, range.startMs)
            cursor = max(cursor, range.endMs)
        }
        if (cursor < timelineMs) free += TimeRange(cursor, timelineMs)
        return free.filter { it.durationMs >= minGapMs }
    }

    /** Validates structural and accessibility invariants of the ledger. */
    fun validate(): List<LedgerIssue> {
        val issues = mutableListOf<LedgerIssue>()
        for (event in events) {
            if (event.range.endMs > timelineMs) {
                issues += LedgerIssue(event.id, "beyond-timeline", "event ends after timeline", SemanticPriority.HIGH)
            }
            if (event.needsCaption && event.text.isBlank()) {
                issues += LedgerIssue(event.id, "empty-caption-text", "caption event has no text", SemanticPriority.CRITICAL)
            }
            if (event.kind == SemanticKind.DIALOGUE && event.speaker.isNullOrBlank()) {
                issues += LedgerIssue(event.id, "dialogue-without-speaker", "dialogue has no speaker", SemanticPriority.NORMAL)
            }
            if (event.range.durationMs == 0L && event.priority == SemanticPriority.CRITICAL) {
                issues += LedgerIssue(event.id, "zero-duration-critical", "critical event has zero duration", SemanticPriority.HIGH)
            }
        }
        val dialogue = ofKind(SemanticKind.DIALOGUE)
        for (i in dialogue.indices) {
            for (j in i + 1 until dialogue.size) {
                if (dialogue[i].range.overlaps(dialogue[j].range) && dialogue[i].speaker != dialogue[j].speaker) {
                    issues +=
                        LedgerIssue(
                            dialogue[j].id,
                            "overlapping-dialogue",
                            "dialogue overlaps ${dialogue[i].id} from another speaker",
                            SemanticPriority.NORMAL,
                        )
                }
            }
        }
        return issues
    }

    /** Coverage statistics over the whole timeline. */
    fun coverage(): LedgerCoverage {
        fun coveredMs(predicate: (SemanticEvent) -> Boolean): Long =
            mergeRanges(events.filter(predicate).map { it.range }).sumOf { it.durationMs }
        val uncovered =
            events
                .filter {
                    it.priority == SemanticPriority.CRITICAL && it.text.isBlank()
                }.map { it.id }
        return LedgerCoverage(
            timelineMs = timelineMs,
            captionedMs = coveredMs { it.needsCaption },
            describedMs = coveredMs { it.needsAudioDescription },
            dialogueMs = coveredMs { it.kind == SemanticKind.DIALOGUE || it.kind == SemanticKind.NARRATION },
            silenceMs = coveredMs { it.kind == SemanticKind.SILENCE },
            eventCount = events.size,
            uncoveredCriticalIds = uncovered,
        )
    }

    /** Deterministic fingerprint of ledger content (FNV-1a over canonical text). */
    fun fingerprint(): Long {
        var hash = -3750763034362895579L // FNV offset basis

        fun mix(value: String) {
            for (ch in value) {
                hash = hash xor ch.code.toLong()
                hash *= 1099511628211L
            }
            hash = hash xor 0x2cL
            hash *= 1099511628211L
        }
        mix(timelineMs.toString())
        for (event in events) {
            mix(event.id)
            mix(event.kind.name)
            mix(event.range.startMs.toString())
            mix(event.range.endMs.toString())
            mix(event.text)
            mix(event.speaker ?: "")
            mix(event.priority.name)
            mix(event.language)
        }
        return hash
    }

    companion object {
        /** Merges overlapping/touching ranges into a sorted disjoint list. */
        fun mergeRanges(ranges: List<TimeRange>): List<TimeRange> {
            if (ranges.isEmpty()) return emptyList()
            val sorted = ranges.sortedWith(compareBy({ it.startMs }, { it.endMs }))
            val out = mutableListOf<TimeRange>()
            var current = sorted.first()
            for (next in sorted.drop(1)) {
                current =
                    if (next.startMs <= current.endMs) {
                        current.union(next)
                    } else {
                        out += current
                        next
                    }
            }
            out += current
            return out
        }
    }
}
