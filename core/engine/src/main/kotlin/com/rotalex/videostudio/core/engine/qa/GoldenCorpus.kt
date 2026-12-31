package com.rotalex.videostudio.core.engine.qa

/**
 * Golden corpus management (number 97): which frames deserve to be goldens,
 * how coverage is measured across the preset x parameter matrix, and how a
 * review queue is prioritised when hundreds of goldens change at once.
 * Selection is greedy max-coverage over perceptual-hash space: pick the
 * frame that adds the most uncovered visual territory, repeat.
 */

public data class CorpusCandidate(
    val id: String,
    val presetId: String,
    val perceptualHash: Long,
    val tags: Set<String> = emptySet(),
    val parameters: Map<String, String> = emptyMap(),
)

public object CorpusSelection {
    /**
     * Greedy k-center style selection: start from the candidate farthest
     * from the corpus centroid hash, then repeatedly add the candidate whose
     * minimum distance to the selected set is largest. Deterministic ties by id.
     */
    public fun selectDiverse(
        candidates: List<CorpusCandidate>,
        count: Int,
    ): List<CorpusCandidate> {
        require(count >= 0) { "count must not be negative" }
        if (count == 0 || candidates.isEmpty()) return emptyList()
        val sorted = candidates.sortedBy { it.id }
        if (count >= sorted.size) return sorted
        // Seed: candidate with the largest mean distance to all others.
        var seed = sorted.first()
        var bestMean = -1.0
        for (candidate in sorted) {
            val mean =
                sorted
                    .sumOf {
                        PerceptualHash.hammingDistance(candidate.perceptualHash, it.perceptualHash)
                    }.toDouble() / sorted.size
            if (mean > bestMean) {
                bestMean = mean
                seed = candidate
            }
        }
        val selected = mutableListOf(seed)
        val remaining = sorted.filter { it.id != seed.id }.toMutableList()
        while (selected.size < count && remaining.isNotEmpty()) {
            var best: CorpusCandidate? = null
            var bestMinDistance = -1
            for (candidate in remaining) {
                val minDistance =
                    selected.minOf {
                        PerceptualHash.hammingDistance(candidate.perceptualHash, it.perceptualHash)
                    }
                if (minDistance > bestMinDistance) {
                    bestMinDistance = minDistance
                    best = candidate
                }
            }
            selected += best!!
            remaining -= best
        }
        return selected
    }

    /** Coverage of a candidate pool by a selected subset, 0..1. */
    public fun coverage(
        pool: List<CorpusCandidate>,
        selected: List<CorpusCandidate>,
        maxDistance: Int = 8,
    ): Double {
        if (pool.isEmpty()) return 1.0
        if (selected.isEmpty()) return 0.0
        val covered =
            pool.count { candidate ->
                selected.any {
                    PerceptualHash.hammingDistance(candidate.perceptualHash, it.perceptualHash) <= maxDistance
                }
            }
        return covered.toDouble() / pool.size
    }

    /** Redundant goldens: pairs closer than [maxDistance] (one can retire). */
    public fun redundantPairs(
        entries: List<CorpusCandidate>,
        maxDistance: Int = 2,
    ): List<Pair<String, String>> {
        val pairs = mutableListOf<Pair<String, String>>()
        val sorted = entries.sortedBy { it.id }
        for (i in sorted.indices) {
            for (j in i + 1 until sorted.size) {
                if (sorted[i].presetId != sorted[j].presetId) continue
                val distance =
                    PerceptualHash.hammingDistance(
                        sorted[i].perceptualHash,
                        sorted[j].perceptualHash,
                    )
                if (distance <= maxDistance) pairs += sorted[i].id to sorted[j].id
            }
        }
        return pairs
    }
}

/**
 * Coverage matrix over dimensions (preset x aspect x theme x density…).
 * Cells are combinations; the matrix reports which cells have goldens and
 * which are holes, and suggests the cheapest next golden (the hole whose
 * row/column are otherwise covered).
 */
public class CoverageMatrix(
    private val dimensions: Map<String, List<String>>,
) {
    init {
        require(dimensions.isNotEmpty()) { "need at least one dimension" }
        require(dimensions.values.all { it.isNotEmpty() }) { "dimension values must not be empty" }
    }

    private val covered = mutableSetOf<Map<String, String>>()

    public val totalCells: Int get() = dimensions.values.fold(1) { acc, values -> acc * values.size }

    public fun allCells(): List<Map<String, String>> {
        var cells = listOf(emptyMap<String, String>())
        for ((dimension, values) in dimensions.toSortedMap()) {
            cells = cells.flatMap { cell -> values.map { value -> cell + (dimension to value) } }
        }
        return cells
    }

    public fun markCovered(cell: Map<String, String>) {
        require(cell.keys == dimensions.keys) { "cell must specify every dimension" }
        for ((dimension, value) in cell) {
            require(value in dimensions.getValue(dimension)) {
                "value '$value' not in dimension '$dimension'"
            }
        }
        covered += cell
    }

    public fun coverageFraction(): Double = if (totalCells == 0) 1.0 else covered.size.toDouble() / totalCells

    public fun holes(): List<Map<String, String>> = allCells().filter { it !in covered }

    /** Per-dimension value coverage: fraction of cells with that value covered. */
    public fun dimensionCoverage(dimension: String): Map<String, Double> {
        val values =
            dimensions[dimension]
                ?: throw IllegalArgumentException("unknown dimension '$dimension'")
        val cells = allCells()
        return values.associateWith { value ->
            val withValue = cells.filter { it[dimension] == value }
            if (withValue.isEmpty()) {
                0.0
            } else {
                withValue.count { it in covered }.toDouble() / withValue.size
            }
        }
    }

    /**
     * Next golden to add: the hole maximising (uncovered neighbours), i.e.
     * the cell that teaches the corpus the most. Ties break lexicographically
     * on the canonical cell string for determinism.
     */
    public fun suggestNext(): Map<String, String>? {
        val holes = holes()
        if (holes.isEmpty()) return null

        fun neighbourScore(cell: Map<String, String>): Int =
            dimensions.keys.sumOf { dimension ->
                dimensions.getValue(dimension).count { value ->
                    value != cell[dimension] &&
                        (cell + (dimension to value)) !in covered
                }
            }
        return holes
            .sortedWith(
                compareByDescending<Map<String, String>> { neighbourScore(it) }
                    .thenBy { Canonical.of(it) },
            ).first()
    }

    public fun toCheckResult(minCoverage: Double = 0.8): CheckResult {
        val fraction = coverageFraction()
        val measurement =
            Measurement(
                "matrixCoverage",
                fraction,
                "",
                ">= $minCoverage",
                fraction >= minCoverage,
            )
        return if (fraction >= minCoverage) {
            CheckResult.pass("golden-coverage", "golden coverage matrix", listOf(measurement))
        } else {
            CheckResult.fail(
                "golden-coverage",
                "golden coverage matrix",
                "${covered.size}/$totalCells cells covered; next suggested: ${suggestNext()}",
                Severity.MEDIUM,
                listOf(measurement),
            )
        }
    }
}

/** One changed golden awaiting human review. */
public data class GoldenChange(
    val entryId: String,
    val presetId: String,
    val perceptualDistance: Int,
    val mismatchFraction: Double,
    val psnrDb: Double,
    val changedAtEpochMs: Long,
)

/**
 * Review-queue prioritisation: biggest perceptual jumps first (most likely
 * real regressions), grouped by preset so one preset's systematic change is
 * reviewed as one decision, with auto-approvable noise separated out.
 */
public object ReviewQueue {
    public data class Triage(
        val autoApprovable: List<GoldenChange>,
        val needsReview: List<GoldenChange>,
        val byPreset: Map<String, List<GoldenChange>>,
        val systematicPresets: List<String>,
    )

    public fun triage(
        changes: List<GoldenChange>,
        autoApproveMaxDistance: Int = 2,
        autoApproveMaxMismatch: Double = 0.0005,
        systematicThreshold: Int = 5,
    ): Triage {
        val (auto, review) =
            changes.partition {
                it.perceptualDistance <= autoApproveMaxDistance &&
                    it.mismatchFraction <= autoApproveMaxMismatch
            }
        val sortedReview =
            review.sortedWith(
                compareByDescending<GoldenChange> { it.perceptualDistance }
                    .thenByDescending { it.mismatchFraction }
                    .thenBy { it.entryId },
            )
        val byPreset = sortedReview.groupBy { it.presetId }
        val systematic =
            byPreset.entries
                .filter { it.value.size >= systematicThreshold }
                .map { it.key }
                .sorted()
        return Triage(
            autoApprovable = auto.sortedBy { it.entryId },
            needsReview = sortedReview,
            byPreset = byPreset,
            systematicPresets = systematic,
        )
    }

    /** Estimated review effort in minutes (heuristic, declared as such). */
    public fun estimatedReviewMinutes(triage: Triage): Double {
        var minutes = triage.autoApprovable.size * 0.1
        for ((preset, changes) in triage.byPreset) {
            minutes +=
                if (preset in triage.systematicPresets) {
                    2.0 + changes.size * 0.2
                } else {
                    changes.size * 1.5
                }
        }
        return minutes
    }
}

/**
 * Failure triage and minimisation (number 97): classify a QA failure,
 * bisect for the first bad frame/commit, and delta-debug an input down to
 * the smallest reproducer.
 */
public enum class FailureKind {
    DETERMINISM,
    VISUAL_REGRESSION,
    AUDIO,
    PERFORMANCE,
    METADATA,
    CAPTION,
    HARNESS,
    UNKNOWN,
}

public object FailureTriage {
    public fun classify(result: CheckResult): FailureKind {
        val haystack = (result.id + " " + result.title + " " + result.message).lowercase()
        return when {
            result.verdict == QaVerdict.ERROR -> FailureKind.HARNESS
            "determin" in haystack || "seek" in haystack || "chunk-invariance" in haystack ->
                FailureKind.DETERMINISM
            "budget" in haystack || "regression:" in haystack && "median" in haystack ->
                FailureKind.PERFORMANCE
            "lufs" in haystack || "audio" in haystack || "clipped" in haystack -> FailureKind.AUDIO
            "caption" in haystack || "karaoke" in haystack -> FailureKind.CAPTION
            "media" in haystack || "codec" in haystack || "fps" in haystack -> FailureKind.METADATA
            "golden" in haystack ||
                "palette" in haystack ||
                "ssim" in haystack ||
                "frame" in haystack ||
                "sharpness" in haystack -> FailureKind.VISUAL_REGRESSION
            else -> FailureKind.UNKNOWN
        }
    }

    public fun classifyReport(report: QaReport): Map<FailureKind, List<String>> =
        report.results
            .filter { it.verdict.isBlocking }
            .groupBy { classify(it) }
            .mapValues { (_, results) -> results.map { it.id }.sorted() }

    /**
     * First-bad bisection over an index range where [isBad] is monotone
     * (good…good bad…bad). Returns the first bad index, or -1 if none bad,
     * or [from] if already bad at the start. Evaluations are counted.
     */
    public fun bisectFirstBad(
        from: Int,
        until: Int,
        isBad: (Int) -> Boolean,
    ): Pair<Int, Int> {
        require(until > from) { "empty range" }
        var evaluations = 0

        fun probe(index: Int): Boolean {
            evaluations++
            return isBad(index)
        }
        if (!probe(until - 1)) return -1 to evaluations
        if (probe(from)) return from to evaluations
        var lo = from // known good
        var hi = until - 1 // known bad
        while (hi - lo > 1) {
            val mid = lo + (hi - lo) / 2
            if (probe(mid)) hi = mid else lo = mid
        }
        return hi to evaluations
    }

    /**
     * Delta debugging (ddmin) over a list input: finds a 1-minimal subset
     * that still triggers [fails]. Used to shrink a failing scene/preset
     * parameter set to the elements that matter.
     */
    public fun <T> ddmin(
        input: List<T>,
        fails: (List<T>) -> Boolean,
    ): List<T> {
        require(fails(input)) { "ddmin input must fail" }
        var current = input
        var granularity = 2
        while (current.size >= 2) {
            val chunkSize = (current.size + granularity - 1) / granularity
            var reduced = false
            var start = 0
            while (start < current.size) {
                val candidate =
                    current.filterIndexed { index, _ ->
                        index < start || index >= start + chunkSize
                    }
                if (candidate.isNotEmpty() && fails(candidate)) {
                    current = candidate
                    granularity = maxOf(2, granularity - 1)
                    reduced = true
                    break
                }
                start += chunkSize
            }
            if (!reduced) {
                if (granularity >= current.size) break
                granularity = minOf(current.size, granularity * 2)
            }
        }
        // Final 1-minimality pass.
        var i = 0
        while (i < current.size) {
            val candidate = current.filterIndexed { index, _ -> index != i }
            if (candidate.isNotEmpty() && fails(candidate)) {
                current = candidate
            } else {
                i++
            }
        }
        return current
    }

    /** Suggested next action per failure kind (for reports aimed at humans). */
    public fun suggestedAction(kind: FailureKind): String =
        when (kind) {
            FailureKind.DETERMINISM ->
                "Do not update goldens. Find the wall-clock/unseeded-RNG/order dependence first."
            FailureKind.VISUAL_REGRESSION ->
                "Review the diff tiles; if intentional, promote goldens with a note."
            FailureKind.AUDIO ->
                "Check loudness normalisation and true-peak limiter settings."
            FailureKind.PERFORMANCE ->
                "Compare against baseline samples; check for new allocations in the frame loop."
            FailureKind.METADATA ->
                "Check encoder settings against the platform spec."
            FailureKind.CAPTION ->
                "Check caption timing source and reading-speed rules."
            FailureKind.HARNESS ->
                "Fix the QA harness itself; results are not trustworthy until then."
            FailureKind.UNKNOWN ->
                "Inspect the check evidence manually."
        }
}
