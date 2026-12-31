package com.rotalex.videostudio.core.engine.segments

/**
 * Early cutoff (idea 54): when a re-rendered segment produces byte-identical
 * output to what the CAS already holds, downstream work stops. This is the
 * segment-level analogue of build-system early cutoff and is what makes
 * "edit, preview, undo" and cosmetic preset changes nearly free.
 */

/** Outcome of comparing a fresh encode against the stored object. */
public enum class CutoffVerdict {
    /** Fresh bytes identical: keep stored object, skip downstream. */
    IDENTICAL_CUTOFF,

    /** Fresh bytes differ: store and propagate. */
    CHANGED_PROPAGATE,

    /** No stored object existed: store, nothing to cut off. */
    NEW_OBJECT,

    /** Fresh encode failed verification: keep stored object, report failure. */
    REJECTED_KEEP_STORED,
}

/** Evidence for one cutoff decision. */
public data class CutoffDecision(
    public val segmentIndex: Int,
    public val verdict: CutoffVerdict,
    public val storedDigestHex: String,
    public val freshDigestHex: String,
    public val storedBytes: Long,
    public val freshBytes: Long,
) {
    /** Bytes of downstream copy/mux work avoided by a cutoff. */
    public val bytesSaved: Long get() = if (verdict == CutoffVerdict.IDENTICAL_CUTOFF) storedBytes else 0L
}

/** Pure cutoff logic over digests; byte comparison stays in the CAS layer. */
public object EarlyCutoff {
    /**
     * Decides for one segment. [freshVerified] is the probe/verification
     * result for the fresh encode (keyframe first, frame count, parameters).
     */
    public fun decide(
        segmentIndex: Int,
        storedDigestHex: String,
        storedBytes: Long,
        freshDigestHex: String,
        freshBytes: Long,
        freshVerified: Boolean,
    ): CutoffDecision {
        require(segmentIndex >= 0) { "segmentIndex must not be negative" }
        require(storedBytes >= 0L && freshBytes >= 0L) { "byte sizes must not be negative" }
        require(storedDigestHex.isEmpty() || Sha256.isDigestHex(storedDigestHex)) { "bad stored digest" }
        require(Sha256.isDigestHex(freshDigestHex)) { "bad fresh digest" }
        val verdict =
            when {
                !freshVerified -> CutoffVerdict.REJECTED_KEEP_STORED
                storedDigestHex.isEmpty() -> CutoffVerdict.NEW_OBJECT
                storedDigestHex == freshDigestHex && storedBytes == freshBytes -> CutoffVerdict.IDENTICAL_CUTOFF
                else -> CutoffVerdict.CHANGED_PROPAGATE
            }
        return CutoffDecision(segmentIndex, verdict, storedDigestHex, freshDigestHex, storedBytes, freshBytes)
    }

    /**
     * Chain cutoff: given per-segment decisions in timeline order, returns
     * the indexes whose change must propagate to the final mux. Identical
     * segments never force a re-mux by themselves; a single changed segment
     * forces exactly one re-mux of the whole file (stream copy, cheap).
     */
    public fun propagationSummary(decisions: List<CutoffDecision>): PropagationSummary {
        val changed = decisions.filter { it.verdict == CutoffVerdict.CHANGED_PROPAGATE || it.verdict == CutoffVerdict.NEW_OBJECT }
        val identical = decisions.filter { it.verdict == CutoffVerdict.IDENTICAL_CUTOFF }
        val rejected = decisions.filter { it.verdict == CutoffVerdict.REJECTED_KEEP_STORED }
        return PropagationSummary(
            changedIndexes = changed.map { it.segmentIndex }.sorted(),
            identicalIndexes = identical.map { it.segmentIndex }.sorted(),
            rejectedIndexes = rejected.map { it.segmentIndex }.sorted(),
            needsRemux = changed.isNotEmpty(),
            bytesSaved = identical.sumOf { it.bytesSaved },
        )
    }

    /**
     * Pre-encode cutoff: if the new segment key equals the old key, the
     * encode itself can be skipped entirely (stronger than byte cutoff).
     * Returns indexes that still need encoding.
     */
    public fun encodeWorkAfterKeyComparison(
        oldKeysByIndex: Map<Int, CasKey>,
        newKeysByIndex: Map<Int, CasKey>,
    ): Set<Int> =
        newKeysByIndex.entries
            .filter { (index, key) -> oldKeysByIndex[index] != key }
            .map { it.key }
            .toSortedSet()
}

/** Aggregate propagation verdict for one render pass. */
public data class PropagationSummary(
    public val changedIndexes: List<Int>,
    public val identicalIndexes: List<Int>,
    public val rejectedIndexes: List<Int>,
    public val needsRemux: Boolean,
    public val bytesSaved: Long,
) {
    /** True when the previous output file remains valid untouched. */
    public val outputUnchanged: Boolean get() = !needsRemux && rejectedIndexes.isEmpty()
}
