package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.FrameChunk
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Executor pool a scheduled chunk unit runs on (strict-engine Phase 4). */
enum class ChunkPool {
    RENDER,
    IO,
    ENCODE,
}

/**
 * Canonical GOP-aligned partition (Phase 4 deviation fix, idea
 * 54): chunk boundaries are a pure function of the timeline —
 * unit sizes are whole multiples of [GOP_FRAMES] (a requested
 * size is rounded down to the grid, never below one GOP) and
 * interior boundaries sit on the GOP grid — never of measured
 * durations.
 * Sequential and parallel renders therefore share one partition
 * and one pixel hash; timing-adaptive splitting, which changed
 * boundary pixels, is not used in production.
 */
object CanonicalPartition {
    const val GOP_FRAMES: Int = 60

    fun chunkSizeFor(requestedChunkSize: Int): Int =
        if (requestedChunkSize >= GOP_FRAMES) {
            requestedChunkSize / GOP_FRAMES * GOP_FRAMES
        } else {
            requestedChunkSize.coerceAtLeast(1)
        }
}

/** One schedulable chunk of work. [id] is its stable identity in assembly order. */
data class ScheduledUnit<T>(
    val id: String,
    val chunk: FrameChunk,
    val pool: ChunkPool,
    val work: (ScheduledUnit<T>) -> T,
)

/** One finished unit: exactly one of [value]/[error] is set. */
data class ScheduledOutcome<T>(
    val unit: ScheduledUnit<T>,
    val value: T?,
    val error: Throwable?,
    val durationMs: Long,
)

/** Scheduler tuning: pool sizes, byte budget, reservation size and splitting thresholds. */
data class ChunkSchedulerConfig(
    val maxParallel: Int,
    val ioParallel: Int,
    val encodeParallel: Int = 1,
    val budgetBytes: Long,
    val bytesPerFrame: Long,
    val splitThresholdMs: Long,
    val minSplitFrames: Int,
    val maxChunkRetries: Int = ChunkScheduler.DEFAULT_MAX_CHUNK_RETRIES,
)

/**
 * Parallel chunk scheduler (strict-engine Phase 4).
 *
 * Units start in submission order (earliest pending chunk is the
 * critical path) subject to an in-flight byte budget: before a
 * unit starts it reserves `frameCount * bytesPerFrame`, and
 * budget is released only when the unit is assembled in order —
 * so completed-but-unassembled chunks keep holding budget and
 * the reorder window toward the encoder stays bounded by it. A
 * single unit always progresses, even if its reservation exceeds
 * the whole budget. Render and cache-I/O work run on separate
 * pools sized by the caller.
 *
 * A unit slower than [splitThresholdMs] splits the next
 * unstarted render unit of at least `2 * [minSplitFrames]` frames
 * into two halves when a caller explicitly opts in with a finite
 * threshold; production uses [CanonicalPartition] instead and
 * never enables it. Transient `IllegalStateException` failures
 * requeue within a per-job retry budget ([maxChunkRetries]
 * total). Cancellation (via [isCancelled] polling or thread
 * interrupt of the calling thread) shuts both pools down and
 * throws [CancellationException]; in-flight renders are
 * interrupted (and their child processes destroyed by
 * `ProcessCommandRunner`).
 */

class ChunkScheduler(
    private val config: ChunkSchedulerConfig,
    private val isCancelled: () -> Boolean = { false },
    private val ticker: () -> Long = { System.nanoTime() },
) {
    fun <T> run(
        units: List<ScheduledUnit<T>>,
        actualBytes: (ScheduledOutcome<T>) -> Long? = { null },
        onAssembled: (ScheduledOutcome<T>) -> Unit,
    ): List<ScheduledOutcome<T>> {
        if (units.isEmpty()) return emptyList()
        val renderPool =
            Executors.newFixedThreadPool(config.maxParallel.coerceAtLeast(1), daemonFactory("chunk-render"))
        val ioPool =
            Executors.newFixedThreadPool(config.ioParallel.coerceAtLeast(1), daemonFactory("chunk-io"))
        val encodePool =
            Executors.newFixedThreadPool(config.encodeParallel.coerceAtLeast(1), daemonFactory("chunk-encode"))
        val state = SchedulerState(units)
        try {
            val pools =
                mapOf(
                    ChunkPool.RENDER to renderPool,
                    ChunkPool.IO to ioPool,
                    ChunkPool.ENCODE to encodePool,
                )
            return drive(state, pools, onAssembled, actualBytes)
        } catch (error: CancellationException) {
            throw error
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("chunk scheduler interrupted")
        } finally {
            renderPool.shutdownNow()
            ioPool.shutdownNow()
            encodePool.shutdownNow()
        }
    }

    private fun <T> drive(
        state: SchedulerState<T>,
        pools: Map<ChunkPool, ExecutorService>,
        onAssembled: (ScheduledOutcome<T>) -> Unit,
        actualBytes: (ScheduledOutcome<T>) -> Long?,
    ): List<ScheduledOutcome<T>> {
        val outcomes = mutableListOf<ScheduledOutcome<T>>()
        while (state.assembledCount < state.expectedOrder.size) {
            checkCancelled()
            state.tryStartNext(pools)
            val nextId = state.expectedOrder[state.assembleIndex]
            val outcome = state.awaitOutcome(nextId)
            if (outcome != null) {
                if (outcome.error == null) {
                    onAssembled(outcome)
                    state.learnActualBytes(outcome, actualBytes(outcome))
                    state.release(outcome)
                    outcomes += outcome
                    state.maybeSplitAfter(outcome)
                } else {
                    // Requeues within the retry budget or throws the failure.
                    state.retryOrThrow(outcome)
                }
            }
        }
        return outcomes
    }

    private fun checkCancelled() {
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw CancellationException("chunk scheduling cancelled")
        }
    }

    private inner class Entry<T>(
        val unit: ScheduledUnit<T>,
        val reservationBytes: Long,
    )

    @Suppress("TooManyFunctions") // one cohesive scheduler state machine
    private inner class SchedulerState<T>(
        units: List<ScheduledUnit<T>>,
    ) {
        private val lock = ReentrantLock()
        private val completed = lock.newCondition()
        private val pending = mutableListOf<Entry<T>>()
        private val results = mutableMapOf<String, ScheduledOutcome<T>>()
        val expectedOrder: MutableList<String> = units.map { it.id }.toMutableList()
        var assembleIndex: Int = 0
        var assembledCount: Int = 0
        var retriesUsed: Int = 0
        private var inFlightBytes: Long = 0
        private val reservedById = mutableMapOf<String, Long>()
        private val running = mutableMapOf<ChunkPool, Int>()
        private var learnedBytesPerFrame: Long = config.bytesPerFrame

        init {
            units.forEach { unit -> pending += Entry(unit, reservationFor(unit.chunk)) }
        }

        fun tryStartNext(pools: Map<ChunkPool, ExecutorService>) {
            lock.withLock {
                var progressed = true
                while (progressed && pending.isNotEmpty()) {
                    progressed = false
                    val index =
                        pending.indexOfFirst { entry ->
                            poolHasCapacity(entry.unit.pool) &&
                                (inFlightBytes == 0L || inFlightBytes + entry.reservationBytes <= config.budgetBytes)
                        }
                    if (index >= 0) {
                        val next = pending.removeAt(index)
                        inFlightBytes += next.reservationBytes
                        reservedById[next.unit.id] = next.reservationBytes
                        running[next.unit.pool] = (running[next.unit.pool] ?: 0) + 1
                        pools.getValue(next.unit.pool).execute { runEntry(next) }
                        progressed = true
                    }
                }
            }
        }

        private fun poolHasCapacity(pool: ChunkPool): Boolean {
            val capacity =
                when (pool) {
                    ChunkPool.RENDER -> config.maxParallel
                    ChunkPool.IO -> config.ioParallel
                    ChunkPool.ENCODE -> config.encodeParallel
                }
            return (running[pool] ?: 0) < capacity
        }

        /**
         * Reservation learning (real bytes, not raw RGBA): after a
         * unit assembles, its measured PNG bytes per frame replace
         * the estimate for pending units, so the in-flight budget
         * tracks disk/reorder bytes actually observed this job.
         */
        fun learnActualBytes(
            outcome: ScheduledOutcome<T>,
            actual: Long?,
        ) {
            if (actual == null || actual <= 0 || outcome.unit.chunk.frameCount <= 0) return
            lock.withLock {
                learnedBytesPerFrame = (actual / outcome.unit.chunk.frameCount).coerceAtLeast(1)
                pending.replaceAll { entry ->
                    val frames =
                        entry
                            .unit
                            .chunk
                            .frameCount
                            .toLong()
                    Entry(entry.unit, frames * learnedBytesPerFrame)
                }
            }
        }

        fun awaitOutcome(id: String): ScheduledOutcome<T>? =
            lock.withLock {
                val ready = results[id]
                if (ready == null) {
                    completed.await(AWAIT_POLL_MS, TimeUnit.MILLISECONDS)
                    results[id]
                } else {
                    ready
                }
            }

        fun release(outcome: ScheduledOutcome<T>) {
            lock.withLock {
                inFlightBytes -= reservedById.remove(outcome.unit.id) ?: reservationFor(outcome.unit.chunk)
                results.remove(outcome.unit.id)
                assembleIndex++
                assembledCount++
            }
        }

        /** Requeues a transiently failed unit within the per-job retry budget; true when requeued. */
        fun retryOrThrow(outcome: ScheduledOutcome<T>): Boolean {
            val error = outcome.error ?: return false
            val retryable =
                error is IllegalStateException && !isCancelled() && retriesUsed < config.maxChunkRetries
            if (!retryable) throw error
            lock.withLock {
                retriesUsed++
                results.remove(outcome.unit.id)
                inFlightBytes -= reservedById.remove(outcome.unit.id) ?: reservationFor(outcome.unit.chunk)
                pending.addFirst(Entry(outcome.unit, reservationFor(outcome.unit.chunk)))
            }
            return true
        }

        fun maybeSplitAfter(completedOutcome: ScheduledOutcome<T>) {
            if (completedOutcome.durationMs <= config.splitThresholdMs) return
            lock.withLock {
                val index =
                    pending.indexOfFirst { entry ->
                        entry.unit.pool == ChunkPool.RENDER && entry.unit.chunk.frameCount >= 2 * config.minSplitFrames
                    }
                if (index < 0) return
                val parent = pending.removeAt(index)
                val children = splitUnit(parent.unit)
                val orderIndex = expectedOrder.indexOf(parent.unit.id)
                expectedOrder.removeAt(orderIndex)
                expectedOrder.addAll(orderIndex, children.map { it.id })
                children.asReversed().forEach { child ->
                    pending.add(index, Entry(child, reservationFor(child.chunk)))
                }
            }
        }

        private fun splitUnit(unit: ScheduledUnit<T>): List<ScheduledUnit<T>> {
            val firstCount = unit.chunk.frameCount / 2
            val first =
                unit.chunk.copy(frameCount = firstCount)
            val second =
                unit.chunk.copy(
                    startFrame = unit.chunk.startFrame + firstCount,
                    frameCount = unit.chunk.frameCount - firstCount,
                )
            return listOf(
                unit.copy(id = unit.id + "a", chunk = first),
                unit.copy(id = unit.id + "b", chunk = second),
            )
        }

        // Worker failures are captured as outcomes by design (the assembler thread rethrows in order).
        @Suppress("TooGenericExceptionCaught")
        private fun runEntry(entry: Entry<T>) {
            val startNs = ticker()
            val outcome =
                try {
                    if (isCancelled()) {
                        ScheduledOutcome(entry.unit, null, CancellationException("cancelled"), elapsedMs(startNs))
                    } else {
                        ScheduledOutcome(entry.unit, entry.unit.work(entry.unit), null, elapsedMs(startNs))
                    }
                } catch (error: InterruptedException) {
                    Thread.currentThread().interrupt()
                    ScheduledOutcome(entry.unit, null, CancellationException("interrupted"), elapsedMs(startNs))
                } catch (error: Exception) {
                    ScheduledOutcome(entry.unit, null, error, elapsedMs(startNs))
                }
            lock.withLock {
                running[entry.unit.pool] = ((running[entry.unit.pool] ?: 1) - 1).coerceAtLeast(0)
                results[entry.unit.id] = outcome
                completed.signalAll()
            }
        }

        private fun reservationFor(chunk: FrameChunk): Long = chunk.frameCount.toLong() * learnedBytesPerFrame

        private fun elapsedMs(startNs: Long): Long = (ticker() - startNs) / NANOS_PER_MS
    }

    private fun daemonFactory(prefix: String): ThreadFactory =
        ThreadFactory { runnable ->
            Thread(runnable, "$prefix-${System.nanoTime()}").apply { isDaemon = true }
        }

    companion object {
        const val DEFAULT_MAX_CHUNK_RETRIES: Int = 2
        private const val NANOS_PER_MS: Long = 1_000_000L
        private const val AWAIT_POLL_MS: Long = 25L
    }
}
