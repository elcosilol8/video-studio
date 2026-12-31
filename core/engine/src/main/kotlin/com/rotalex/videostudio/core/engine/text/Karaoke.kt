package com.rotalex.videostudio.core.engine.text

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Karaoke timing over grapheme clusters (number 69, advanced text).
 *
 * Timings attach to clusters, never to UTF-16 units, so an emoji ZWJ
 * sequence or an Indic conjunct highlights as one unit. A [KaraokeTrack]
 * is built from word timings (the usual ASR output) by distributing each
 * word's span across its clusters, or directly from per-cluster timings.
 * Playback queries are pure functions of time: progress, active cluster
 * and sweep fraction are deterministic and seek-safe.
 */

/** Timing of one grapheme cluster, in milliseconds on the media clock. */
public data class ClusterTiming(
    public val clusterIndex: Int,
    public val text: String,
    public val startMs: Long,
    public val endMs: Long,
    public val wordIndex: Int,
) {
    init {
        require(endMs >= startMs) { "cluster end before start" }
    }

    /** Duration in milliseconds (may be zero for an instant cluster). */
    public val durationMs: Long get() = endMs - startMs

    /** True when [timeMs] falls inside this cluster's span. */
    public fun contains(timeMs: Long): Boolean = timeMs in startMs until max(endMs, startMs + 1)

    /** Linear progress 0..1 of this cluster at [timeMs]. */
    public fun progressAt(timeMs: Long): Double =
        when {
            timeMs <= startMs -> 0.0
            timeMs >= endMs -> 1.0
            durationMs == 0L -> 1.0
            else -> (timeMs - startMs).toDouble() / durationMs.toDouble()
        }
}

/** A word with its media-clock span, as produced by forced alignment. */
public data class WordTiming(
    public val word: String,
    public val startMs: Long,
    public val endMs: Long,
) {
    init {
        require(endMs >= startMs) { "word end before start" }
        require(word.isNotEmpty()) { "word must not be empty" }
    }

    /** Duration in milliseconds. */
    public val durationMs: Long get() = endMs - startMs
}

/** How cluster spans are distributed inside a word. */
public enum class ClusterDistribution {
    /** Equal time per cluster. */
    EQUAL,

    /** Time proportional to a per-cluster speech weight (vowels longer). */
    WEIGHTED,

    /** Equal time per code point (legacy ASR behaviour). */
    PER_CODE_POINT,
}

/** Easing applied to the highlight sweep inside a cluster. */
public enum class SweepEasing {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    STEP,
}

/** Applies [easing] to a linear 0..1 progress value. */
public fun applySweepEasing(
    easing: SweepEasing,
    t: Double,
): Double {
    val x = t.coerceIn(0.0, 1.0)
    return when (easing) {
        SweepEasing.LINEAR -> x
        SweepEasing.EASE_IN -> x * x
        SweepEasing.EASE_OUT -> 1.0 - (1.0 - x) * (1.0 - x)
        SweepEasing.EASE_IN_OUT ->
            if (x < 0.5) 2.0 * x * x else 1.0 - (-2.0 * x + 2.0).pow(2) / 2.0
        SweepEasing.STEP -> if (x >= 1.0) 1.0 else 0.0
    }
}

/** Speech weight of a cluster: vowels and long clusters hold longer. */
public fun clusterSpeechWeight(clusterText: String): Double {
    if (clusterText.isBlank()) return 0.35
    val first = clusterText[0].lowercaseChar()
    var weight =
        when (first) {
            'a', 'e', 'i', 'o', 'u', 'á', 'é', 'í', 'ó', 'ú', 'à', 'è',
            'ì', 'ò', 'ù', 'ä', 'ë', 'ï', 'ö', 'ü', 'â', 'ê', 'î', 'ô',
            'û', 'ã', 'õ', 'y',
            -> 1.35
            'm', 'n', 'l', 'r', 's', 'z', 'f', 'v', 'j', 'h' -> 0.95
            else -> 0.80
        }
    // Extra code points (marks, ZWJ parts) add a little hold time.
    val extra = clusterText.codePointCount(0, clusterText.length) - 1
    weight += 0.12 * extra
    if (clusterText.any { it in ".,;:!?…" }) weight += 0.55
    return weight
}

/** An immutable, queryable karaoke track over one caption line. */
public class KaraokeTrack(
    public val clusters: List<ClusterTiming>,
    public val easing: SweepEasing = SweepEasing.LINEAR,
) {
    init {
        for (i in 1 until clusters.size) {
            require(clusters[i].startMs >= clusters[i - 1].startMs) {
                "cluster timings must be sorted by start"
            }
        }
    }

    /** Full text reconstructed from cluster texts. */
    public val text: String get() = clusters.joinToString("") { it.text }

    /** Start of the first cluster, or 0 for an empty track. */
    public val startMs: Long get() = clusters.firstOrNull()?.startMs ?: 0L

    /** End of the last cluster, or 0 for an empty track. */
    public val endMs: Long get() = clusters.lastOrNull()?.endMs ?: 0L

    /** Total span in milliseconds. */
    public val durationMs: Long get() = endMs - startMs

    /** Number of distinct words in the track. */
    public val wordCount: Int
        get() = clusters.maxOfOrNull { it.wordIndex + 1 } ?: 0

    /**
     * Index of the cluster active at [timeMs], or -1 before the track
     * starts. After the end, the last cluster stays active. Gaps between
     * clusters keep the previous cluster active (highlight holds).
     */
    public fun activeClusterAt(timeMs: Long): Int {
        if (clusters.isEmpty() || timeMs < clusters[0].startMs) return -1
        var lo = 0
        var hi = clusters.size - 1
        var result = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (clusters[mid].startMs <= timeMs) {
                result = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return result
    }

    /** Word index active at [timeMs], or -1 before the track starts. */
    public fun activeWordAt(timeMs: Long): Int {
        val idx = activeClusterAt(timeMs)
        return if (idx < 0) -1 else clusters[idx].wordIndex
    }

    /**
     * Overall highlight progress 0..1 at [timeMs], measured in cluster
     * units: completed clusters plus eased progress of the active one,
     * divided by the cluster count. Monotonic non-decreasing in time.
     */
    public fun progressAt(timeMs: Long): Double {
        if (clusters.isEmpty()) return 0.0
        if (timeMs <= startMs) return 0.0
        if (timeMs >= endMs) return 1.0
        val idx = activeClusterAt(timeMs)
        if (idx < 0) return 0.0
        val active = clusters[idx]
        val within = applySweepEasing(easing, active.progressAt(timeMs))
        return ((idx + within) / clusters.size).coerceIn(0.0, 1.0)
    }

    /** Per-cluster eased progress at [timeMs], one entry per cluster. */
    public fun clusterProgressAt(timeMs: Long): DoubleArray =
        DoubleArray(clusters.size) { i ->
            applySweepEasing(easing, clusters[i].progressAt(timeMs))
        }

    /** Clusters fully sung at [timeMs] (end <= time). */
    public fun completedClustersAt(timeMs: Long): Int = clusters.count { it.endMs <= timeMs }

    /** True when [timeMs] is inside the track span. */
    public fun isActiveAt(timeMs: Long): Boolean = clusters.isNotEmpty() && timeMs in startMs until endMs

    /** Clusters belonging to word [wordIndex]. */
    public fun clustersOfWord(wordIndex: Int): List<ClusterTiming> = clusters.filter { it.wordIndex == wordIndex }

    /**
     * Span of word [wordIndex] as (startMs, endMs), or null if absent.
     * Trailing space clusters (which carry the inter-word gap) are
     * excluded, so the span matches the original word timing.
     */
    public fun wordSpan(wordIndex: Int): Pair<Long, Long>? {
        val word = clustersOfWord(wordIndex).filter { it.text.isNotBlank() }
        if (word.isEmpty()) return null
        return word.first().startMs to word.last().endMs
    }

    /**
     * Returns a copy shifted by [offsetMs] (e.g. caption delay), keeping
     * easing and relative timings.
     */
    public fun shifted(offsetMs: Long): KaraokeTrack =
        KaraokeTrack(
            clusters.map {
                it.copy(startMs = it.startMs + offsetMs, endMs = it.endMs + offsetMs)
            },
            easing,
        )

    /**
     * Returns a copy time-scaled around [anchorMs] by [factor]
     * (2.0 = twice as slow). Rounding is half-up and deterministic.
     */
    public fun scaled(
        factor: Double,
        anchorMs: Long = startMs,
    ): KaraokeTrack {
        require(factor > 0.0) { "factor must be positive" }

        fun map(t: Long): Long = anchorMs + Math.round((t - anchorMs) * factor)
        return KaraokeTrack(
            clusters.map { it.copy(startMs = map(it.startMs), endMs = map(it.endMs)) },
            easing,
        )
    }

    /**
     * Repairs overlaps/gaps so cluster spans tile [startMs]..[endMs]
     * contiguously: each cluster ends where the next begins.
     */
    public fun madeContiguous(): KaraokeTrack {
        if (clusters.size < 2) return this
        val fixed =
            clusters.mapIndexed { i, c ->
                if (i == clusters.lastIndex) {
                    c
                } else {
                    c.copy(endMs = max(c.startMs, clusters[i + 1].startMs))
                }
            }
        return KaraokeTrack(fixed, easing)
    }

    /** Validation problems (empty when the track is well-formed). */
    public fun validate(): List<String> {
        val problems = ArrayList<String>()
        for (i in clusters.indices) {
            val c = clusters[i]
            if (c.clusterIndex != i) {
                problems += "cluster $i has clusterIndex ${c.clusterIndex}"
            }
            if (c.text.isEmpty()) problems += "cluster $i is empty"
            if (i > 0) {
                val prev = clusters[i - 1]
                if (c.startMs < prev.endMs) {
                    problems += "cluster $i overlaps previous cluster"
                }
                if (c.wordIndex < prev.wordIndex) {
                    problems += "cluster $i word index goes backwards"
                }
            }
        }
        return problems
    }

    public companion object {
        /**
         * Builds a track from word timings. Words are joined with single
         * space clusters that belong to the preceding word and take the
         * gap time (or zero when words abut).
         */
        public fun fromWords(
            words: List<WordTiming>,
            distribution: ClusterDistribution = ClusterDistribution.WEIGHTED,
            easing: SweepEasing = SweepEasing.LINEAR,
            joinWithSpaces: Boolean = true,
        ): KaraokeTrack {
            val out = ArrayList<ClusterTiming>()
            var clusterIndex = 0
            words.forEachIndexed { wi, word ->
                val parts = GraphemeSegmenter.segment(word.word)
                val weights =
                    parts.map { part ->
                        when (distribution) {
                            ClusterDistribution.EQUAL -> 1.0
                            ClusterDistribution.WEIGHTED ->
                                clusterSpeechWeight(part.text)
                            ClusterDistribution.PER_CODE_POINT ->
                                part.codePointCount.toDouble()
                        }
                    }
                val totalWeight = weights.sum().coerceAtLeast(1e-9)
                var cursor = word.startMs.toDouble()
                parts.forEachIndexed { pi, part ->
                    val isLast = pi == parts.lastIndex
                    val span = word.durationMs * weights[pi] / totalWeight
                    val start = Math.round(cursor)
                    val end = if (isLast) word.endMs else Math.round(cursor + span)
                    out +=
                        ClusterTiming(
                            clusterIndex = clusterIndex++,
                            text = part.text,
                            startMs = start,
                            endMs = max(start, end),
                            wordIndex = wi,
                        )
                    cursor += span
                }
                if (joinWithSpaces && wi < words.lastIndex) {
                    val gapStart = word.endMs
                    val gapEnd = max(gapStart, words[wi + 1].startMs)
                    out +=
                        ClusterTiming(
                            clusterIndex = clusterIndex++,
                            text = " ",
                            startMs = gapStart,
                            endMs = gapEnd,
                            wordIndex = wi,
                        )
                }
            }
            return KaraokeTrack(out, easing)
        }

        /**
         * Builds a track for [text] spread evenly over a span, weighted
         * by cluster speech weight. Used when only line timing is known.
         */
        public fun fromLineSpan(
            text: String,
            startMs: Long,
            endMs: Long,
            easing: SweepEasing = SweepEasing.LINEAR,
        ): KaraokeTrack {
            require(endMs >= startMs) { "end before start" }
            val parts = GraphemeSegmenter.segment(text)
            if (parts.isEmpty()) return KaraokeTrack(emptyList(), easing)
            val weights = parts.map { clusterSpeechWeight(it.text) }
            val total = weights.sum().coerceAtLeast(1e-9)
            val out = ArrayList<ClusterTiming>(parts.size)
            var cursor = startMs.toDouble()
            var wordIndex = 0
            parts.forEachIndexed { i, part ->
                val span = (endMs - startMs) * weights[i] / total
                val start = Math.round(cursor)
                val end =
                    if (i == parts.lastIndex) {
                        endMs
                    } else {
                        Math.round(cursor + span)
                    }
                out +=
                    ClusterTiming(
                        clusterIndex = i,
                        text = part.text,
                        startMs = start,
                        endMs = max(start, end),
                        wordIndex = wordIndex,
                    )
                if (part.isWhitespace) wordIndex++
                cursor += span
            }
            return KaraokeTrack(out, easing)
        }

        /** Builds a track from explicit per-cluster timings. */
        public fun fromClusters(
            text: String,
            spans: List<Pair<Long, Long>>,
            easing: SweepEasing = SweepEasing.LINEAR,
        ): KaraokeTrack {
            val parts = GraphemeSegmenter.segment(text)
            require(parts.size == spans.size) {
                "spans (${spans.size}) must match clusters (${parts.size})"
            }
            var wordIndex = 0
            val out =
                parts.mapIndexed { i, part ->
                    val timing =
                        ClusterTiming(
                            clusterIndex = i,
                            text = part.text,
                            startMs = spans[i].first,
                            endMs = spans[i].second,
                            wordIndex = wordIndex,
                        )
                    if (part.isWhitespace) wordIndex++
                    timing
                }
            return KaraokeTrack(out, easing)
        }
    }
}

/** A sequence of karaoke lines on one media clock. */
public class KaraokeTimeline(
    public val lines: List<KaraokeTrack>,
) {
    init {
        for (i in 1 until lines.size) {
            require(lines[i].startMs >= lines[i - 1].startMs) {
                "lines must be sorted by start"
            }
        }
    }

    /** Index of the line active at [timeMs], or -1 in a gap/before start. */
    public fun activeLineAt(timeMs: Long): Int {
        var result = -1
        for (i in lines.indices) {
            if (timeMs >= lines[i].startMs && timeMs < lines[i].endMs) {
                result = i
            }
        }
        return result
    }

    /** Next line starting after [timeMs], or null. */
    public fun nextLineAfter(timeMs: Long): KaraokeTrack? = lines.firstOrNull { it.startMs > timeMs }

    /** Total covered time (sum of line spans) in milliseconds. */
    public val coveredMs: Long get() = lines.sumOf { it.durationMs }

    /** Gaps between consecutive lines as (startMs, endMs) pairs. */
    public fun gaps(): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        for (i in 1 until lines.size) {
            val gapStart = lines[i - 1].endMs
            val gapEnd = lines[i].startMs
            if (gapEnd > gapStart) out += gapStart to gapEnd
        }
        return out
    }

    /** Longest gap between lines, or 0 when lines abut/overlap. */
    public fun longestGapMs(): Long = gaps().maxOfOrNull { it.second - it.first } ?: 0L

    /** Lines overlapping [fromMs]..[toMs]. */
    public fun linesInRange(
        fromMs: Long,
        toMs: Long,
    ): List<KaraokeTrack> = lines.filter { it.endMs > fromMs && it.startMs < toMs }

    /** Copy with every line shifted by [offsetMs]. */
    public fun shifted(offsetMs: Long): KaraokeTimeline = KaraokeTimeline(lines.map { it.shifted(offsetMs) })

    public companion object {
        /** Timeline from word timings grouped into lines of [wordsPerLine]. */
        public fun fromWords(
            words: List<WordTiming>,
            wordsPerLine: Int,
            distribution: ClusterDistribution = ClusterDistribution.WEIGHTED,
            easing: SweepEasing = SweepEasing.LINEAR,
        ): KaraokeTimeline {
            require(wordsPerLine > 0) { "wordsPerLine must be positive" }
            return KaraokeTimeline(
                words.chunked(wordsPerLine).map {
                    KaraokeTrack.fromWords(it, distribution, easing)
                },
            )
        }
    }
}

/** Clamps a sweep fraction so the highlight never overshoots the line. */
public fun clampSweep(fraction: Double): Double = min(1.0, max(0.0, fraction))
