package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * Aging priority queue for scheduler tasks: effective priority grows with
 * waiting time so background work eventually runs, while interactive work
 * still jumps ahead. Implemented as a binary heap keyed by
 * (effectivePriority, sequence) with lazy re-keying on poll — aging is
 * evaluated against logical time supplied by the caller.
 */
class AgingPriorityQueue<T>(
    private val basePriorityOf: (T) -> Int,
    private val sequenceOf: (T) -> Long,
    private val agingStepMillis: Long,
    private val maxPriority: Int,
) {
    init {
        require(agingStepMillis > 0)
    }

    private data class Entry<T>(
        val item: T,
        val enqueuedAt: LogicalTime,
    )

    private val entries = mutableListOf<Entry<T>>()

    fun offer(
        item: T,
        now: LogicalTime,
    ) {
        entries += Entry(item, now)
    }

    fun size(): Int = entries.size

    fun isEmpty(): Boolean = entries.isEmpty()

    fun effectivePriority(
        item: T,
        enqueuedAt: LogicalTime,
        now: LogicalTime,
    ): Int {
        val waited = maxOf(0L, now - enqueuedAt)
        val boost = (waited / agingStepMillis).toInt()
        return minOf(maxPriority, basePriorityOf(item) + boost)
    }

    /** Highest effective priority; ties broken by lowest sequence (FIFO). */
    fun poll(now: LogicalTime): T? {
        if (entries.isEmpty()) return null
        var bestIndex = 0
        var bestPriority = effectivePriority(entries[0].item, entries[0].enqueuedAt, now)
        var bestSequence = sequenceOf(entries[0].item)
        for (i in 1 until entries.size) {
            val priority = effectivePriority(entries[i].item, entries[i].enqueuedAt, now)
            val sequence = sequenceOf(entries[i].item)
            if (priority > bestPriority || (priority == bestPriority && sequence < bestSequence)) {
                bestIndex = i
                bestPriority = priority
                bestSequence = sequence
            }
        }
        return entries.removeAt(bestIndex).item
    }

    fun peek(now: LogicalTime): T? {
        if (entries.isEmpty()) return null
        return entries
            .maxWithOrNull(
                compareBy<Entry<T>> { effectivePriority(it.item, it.enqueuedAt, now) }
                    .thenBy { -sequenceOf(it.item) },
            )?.item
    }

    /** Snapshot in poll order at [now], without mutating the queue. */
    fun orderedSnapshot(now: LogicalTime): List<T> =
        entries
            .sortedWith(
                compareByDescending<Entry<T>> { effectivePriority(it.item, it.enqueuedAt, now) }
                    .thenBy { sequenceOf(it.item) },
            ).map { it.item }

    fun removeIf(predicate: (T) -> Boolean): Int {
        val before = entries.size
        entries.removeAll { predicate(it.item) }
        return before - entries.size
    }

    fun clear() = entries.clear()
}

/**
 * Bounded recent-history ring for scheduler decisions: the last N dispatch
 * decisions with reasons, for debugging "why did this run before that".
 */
data class DispatchDecision(
    val at: LogicalTime,
    val taskId: String,
    val account: String,
    val reason: String,
    val effectivePriority: Int,
)

class DecisionLog(
    private val capacity: Int = 1000,
) {
    init {
        require(capacity > 0)
    }

    private val decisions = ArrayDeque<DispatchDecision>()

    fun record(decision: DispatchDecision) {
        decisions.addLast(decision)
        while (decisions.size > capacity) decisions.removeFirst()
    }

    fun recent(limit: Int = 50): List<DispatchDecision> = decisions.takeLast(limit)

    fun forAccount(account: String): List<DispatchDecision> = decisions.filter { it.account == account }

    fun render(limit: Int = 50): String =
        buildString {
            appendLine("dispatch decisions retained=${decisions.size}")
            for (decision in recent(limit)) {
                appendLine(
                    "  at=${decision.at.millis} task=${decision.taskId} account=${decision.account} " +
                        "priority=${decision.effectivePriority} reason=${decision.reason}",
                )
            }
        }
}
