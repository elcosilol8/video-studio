package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Ids
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Canonical chunk splitting (phase-4 deviation fix).
 *
 * Phase 4 shipped splitting as an opt-in flag that defaulted off, so most
 * renders ran as one giant chunk: no parallelism, no resume, no CAS reuse
 * of partial progress. Splitting is now canonical — always on, with the
 * chunk boundaries a pure function of (frame range, cost model, policy).
 * The same inputs produce the same chunks on every machine, which is what
 * makes CAS keys for chunks stable across producers.
 *
 * Boundaries prefer keyframe-aligned cuts (multiples of the GOP size) when
 * the cost balance allows, because encoded segments must start at a
 * keyframe to be independently decodable.
 */

data class SplitPolicy(
    val targetChunkFrames: Long,
    val minChunkFrames: Long,
    val maxChunkFrames: Long,
    val maxChunks: Int,
    val gopSize: Long = 0,
    val alignToGop: Boolean = true,
) {
    init {
        require(targetChunkFrames > 0)
        require(minChunkFrames in 1..targetChunkFrames)
        require(maxChunkFrames >= targetChunkFrames)
        require(maxChunks >= 1)
        require(gopSize >= 0)
    }

    companion object {
        /** 2 s chunks at 30 fps, GOP-aligned: the factory default. */
        val DEFAULT =
            SplitPolicy(
                targetChunkFrames = 60,
                minChunkFrames = 15,
                maxChunkFrames = 240,
                maxChunks = 4096,
                gopSize = 60,
            )
        val FINE = SplitPolicy(30, 10, 120, 8192, gopSize = 30)
        val COARSE = SplitPolicy(300, 60, 900, 1024, gopSize = 60)
    }
}

data class Chunk(
    val index: Int,
    val range: FrameRange,
    val estimatedCost: Double,
    val keyframeAlignedStart: Boolean,
) {
    val id: String get() = Ids.sequential("chunk", index.toLong(), 5)
    val frames: Long get() = range.length
}

data class SplitPlan(
    val total: FrameRange,
    val chunks: List<Chunk>,
    val policy: SplitPolicy,
) {
    val totalCost: Double get() = chunks.sumOf { it.estimatedCost }
    val maxChunkCost: Double get() = chunks.maxOfOrNull { it.estimatedCost } ?: 0.0
    val minChunkCost: Double get() = chunks.minOfOrNull { it.estimatedCost } ?: 0.0

    /** Imbalance ratio: 1.0 is perfect; the scheduler uses it to size workers. */
    val imbalance: Double
        get() =
            if (chunks.isEmpty() || totalCost == 0.0) {
                1.0
            } else {
                maxChunkCost / (totalCost / chunks.size)
            }

    fun chunkContaining(frame: Long): Chunk? = chunks.firstOrNull { frame in it.range }

    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        if (chunks.isEmpty()) {
            if (!total.isEmpty) problems += "non-empty range produced no chunks"
            return problems
        }
        if (chunks.first().range.start != total.start) problems += "first chunk does not start at range start"
        if (chunks.last().range.endExclusive != total.endExclusive) problems += "last chunk does not end at range end"
        for (i in 1 until chunks.size) {
            if (chunks[i].range.start != chunks[i - 1].range.endExclusive) {
                problems += "gap or overlap before chunk $i"
            }
            if (chunks[i].index != i) problems += "chunk index out of order at $i"
        }
        return problems
    }

    fun render(): String =
        buildString {
            appendLine("split [${total.start},${total.endExclusive}) into ${chunks.size} chunks imbalance=${"%.3f".format(imbalance)}")
            for (chunk in chunks) {
                appendLine(
                    "  ${chunk.id} [${chunk.range.start},${chunk.range.endExclusive}) " +
                        "frames=${chunk.frames} cost=${"%.1f".format(chunk.estimatedCost)} " +
                        "keyframe=${chunk.keyframeAlignedStart}",
                )
            }
        }
}

/**
 * Per-frame cost model. Cost is a pure function of frame index so splitting
 * stays deterministic; scene complexity hints come from analysis passes.
 */
fun interface FrameCostModel {
    fun costOf(frame: Long): Double

    companion object {
        val UNIFORM = FrameCostModel { 1.0 }

        /** Cost spikes at scene cuts (keyframe + full re-render of layers). */
        fun withSceneCuts(
            cuts: Set<Long>,
            cutMultiplier: Double = 4.0,
        ): FrameCostModel = FrameCostModel { frame -> if (frame in cuts) cutMultiplier else 1.0 }

        /** Cost proportional to active layer count per frame. */
        fun fromLayerCounts(
            counts: Map<Long, Int>,
            base: Double = 1.0,
            perLayer: Double = 0.35,
        ): FrameCostModel = FrameCostModel { frame -> base + perLayer * (counts[frame] ?: 0) }
    }
}

object CanonicalSplitter {
    /**
     * Split [total] canonically. Algorithm:
     *  1. choose chunk count from length/target, clamped by min/max frames
     *     and maxChunks;
     *  2. walk frames accumulating cost, cutting when the accumulated cost
     *     reaches the fair share (totalCost/chunkCount), subject to min/max
     *     chunk frame bounds;
     *  3. when GOP alignment is on, a cut may move forward to the next GOP
     *     boundary if that stays within maxChunkFrames and does not starve
     *     the remaining chunks below minChunkFrames.
     */
    fun split(
        total: FrameRange,
        policy: SplitPolicy,
        cost: FrameCostModel = FrameCostModel.UNIFORM,
    ): SplitPlan {
        if (total.isEmpty) return SplitPlan(total, emptyList(), policy)
        val length = total.length
        var chunkCount = ceil(length.toDouble() / policy.targetChunkFrames).toInt()
        chunkCount = chunkCount.coerceAtLeast(1)
        chunkCount = min(chunkCount, policy.maxChunks)
        // Respect min chunk size: never create chunks smaller than min
        // (except a single chunk for a short range).
        val maxByMin = max(1, (length / policy.minChunkFrames).toInt())
        chunkCount = min(chunkCount, maxByMin)
        // Respect max chunk size: enough chunks that none must exceed max.
        val minByMax = ceil(length.toDouble() / policy.maxChunkFrames).toInt()
        chunkCount = max(chunkCount, min(minByMax, policy.maxChunks))

        val costs = DoubleArray(length.toInt()) { cost.costOf(total.start + it).coerceAtLeast(0.0) }
        val totalCost = costs.sum()
        val fairShare = if (chunkCount == 0) totalCost else totalCost / chunkCount

        val chunks = mutableListOf<Chunk>()
        var chunkStart = total.start
        var accumulated = 0.0
        var framesInChunk = 0L
        var frame = total.start
        while (frame < total.endExclusive) {
            val frameCost = costs[(frame - total.start).toInt()]
            accumulated += frameCost
            framesInChunk++
            frame++
            val remainingFrames = total.endExclusive - frame
            val remainingChunks = chunkCount - chunks.size - 1
            val isLastChunk = remainingChunks == 0
            if (isLastChunk) continue
            val reachedShare = accumulated >= fairShare
            val reachedMax = framesInChunk >= policy.maxChunkFrames
            val mustCutForMin =
                remainingFrames <= remainingChunks * policy.minChunkFrames &&
                    framesInChunk >= policy.minChunkFrames
            val canCut =
                framesInChunk >= policy.minChunkFrames &&
                    remainingFrames >= remainingChunks * policy.minChunkFrames
            var cutHere = canCut && (reachedShare || reachedMax || mustCutForMin)
            if (cutHere && policy.alignToGop && policy.gopSize > 0 && !reachedMax) {
                // Prefer cutting at a GOP boundary: if the next boundary is
                // close and legal, keep accumulating until it.
                val nextBoundary = ((frame + policy.gopSize - 1) / policy.gopSize) * policy.gopSize
                val extra = nextBoundary - frame
                // Align only if the extra frames do not unbalance cost:
                // expensive regions must cut short even off-GOP.
                var extraCost = 0.0
                var probe = frame
                while (probe < nextBoundary && probe < total.endExclusive) {
                    extraCost += costs[(probe - total.start).toInt()]
                    probe++
                }
                if (extra > 0 &&
                    framesInChunk + extra <= policy.maxChunkFrames &&
                    remainingFrames - extra >= remainingChunks * policy.minChunkFrames &&
                    accumulated + extraCost <= fairShare * 1.25
                ) {
                    cutHere = false
                }
            }
            if (cutHere) {
                chunks += makeChunk(chunks.size, chunkStart, frame, accumulated, policy)
                chunkStart = frame
                accumulated = 0.0
                framesInChunk = 0
            }
        }
        if (chunkStart < total.endExclusive || chunks.isEmpty()) {
            chunks += makeChunk(chunks.size, chunkStart, total.endExclusive, accumulated, policy)
        }
        // Merge a runt tail into its predecessor when it violates min size
        // and merging stays within max size.
        val merged = mergeRunts(chunks, policy)
        return SplitPlan(total, merged, policy)
    }

    private fun makeChunk(
        index: Int,
        start: Long,
        end: Long,
        cost: Double,
        policy: SplitPolicy,
    ): Chunk =
        Chunk(
            index = index,
            range = FrameRange(start, end),
            estimatedCost = cost,
            keyframeAlignedStart = policy.gopSize > 0 && start % policy.gopSize == 0L,
        )

    private fun mergeRunts(
        chunks: List<Chunk>,
        policy: SplitPolicy,
    ): List<Chunk> {
        if (chunks.size < 2) return chunks
        val out = chunks.toMutableList()
        var i = out.lastIndex
        while (i > 0) {
            val chunk = out[i]
            val prev = out[i - 1]
            if (chunk.frames < policy.minChunkFrames &&
                prev.frames + chunk.frames <= policy.maxChunkFrames
            ) {
                out[i - 1] =
                    prev.copy(
                        range = FrameRange(prev.range.start, chunk.range.endExclusive),
                        estimatedCost = prev.estimatedCost + chunk.estimatedCost,
                    )
                out.removeAt(i)
            }
            i--
        }
        return out.mapIndexed { index, chunk -> chunk.copy(index = index) }
    }

    /**
     * Re-split only the missing ranges (CAS coverage holes) so a resumed
     * render reuses the same boundaries for work already done.
     */
    fun splitMissing(
        missing: List<FrameRange>,
        policy: SplitPolicy,
        cost: FrameCostModel = FrameCostModel.UNIFORM,
    ): List<Chunk> {
        val chunks = mutableListOf<Chunk>()
        for (range in FrameRange.coalesce(missing)) {
            val plan = split(range, policy, cost)
            for (chunk in plan.chunks) {
                chunks += chunk.copy(index = chunks.size)
            }
        }
        return chunks
    }

    /**
     * Deterministic assignment of chunks to workers: longest-processing-time
     * first onto the least loaded worker, ties by worker index. This is the
     * canonical schedule; work stealing may deviate at runtime but the plan
     * (and its cost estimate) is reproducible.
     */
    fun assignToWorkers(
        chunks: List<Chunk>,
        workers: Int,
    ): List<List<Chunk>> {
        require(workers >= 1)
        val loads = DoubleArray(workers)
        val assignment = List(workers) { mutableListOf<Chunk>() }
        val ordered = chunks.sortedWith(compareByDescending<Chunk> { it.estimatedCost }.thenBy { it.index })
        for (chunk in ordered) {
            var best = 0
            for (w in 1 until workers) if (loads[w] < loads[best]) best = w
            assignment[best] += chunk
            loads[best] += chunk.estimatedCost
        }
        return assignment.map { list -> list.sortedBy { it.index } }
    }

    fun makespan(assignment: List<List<Chunk>>): Double = assignment.maxOfOrNull { worker -> worker.sumOf { it.estimatedCost } } ?: 0.0
}
