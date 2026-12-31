package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.cas.CasStats
import com.rotalex.videostudio.core.engine.engine2.core.JsonParser
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.diag.ReportJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PriorityQueueTest {
    private data class Item(
        val name: String,
        val priority: Int,
        val sequence: Long,
    )

    private fun queue(): AgingPriorityQueue<Item> =
        AgingPriorityQueue(
            basePriorityOf = { it.priority },
            sequenceOf = { it.sequence },
            agingStepMillis = 1000,
            maxPriority = 10,
        )

    @Test
    fun highestPriorityFirstFifoTieBreak() {
        val queue = queue()
        queue.offer(Item("low", 1, 1), LogicalTime(0))
        queue.offer(Item("high-a", 5, 2), LogicalTime(0))
        queue.offer(Item("high-b", 5, 3), LogicalTime(0))
        assertEquals("high-a", queue.poll(LogicalTime(0))?.name)
        assertEquals("high-b", queue.poll(LogicalTime(0))?.name)
        assertEquals("low", queue.poll(LogicalTime(0))?.name)
        assertTrue(queue.isEmpty())
    }

    @Test
    fun agingLetsBackgroundCatchUp() {
        val queue = queue()
        queue.offer(Item("background", 0, 1), LogicalTime(0))
        queue.offer(Item("interactive", 3, 2), LogicalTime(10_000))
        // At t=10s background aged +10 (capped), interactive is fresh at 3.
        assertEquals("background", queue.poll(LogicalTime(10_000))?.name)
        assertEquals("interactive", queue.poll(LogicalTime(10_000))?.name)
    }

    @Test
    fun snapshotDoesNotMutate() {
        val queue = queue()
        queue.offer(Item("a", 1, 1), LogicalTime(0))
        queue.offer(Item("b", 2, 2), LogicalTime(0))
        assertEquals(listOf("b", "a"), queue.orderedSnapshot(LogicalTime(0)).map { it.name })
        assertEquals(2, queue.size())
        assertEquals("b", queue.peek(LogicalTime(0))?.name)
        assertEquals(1, queue.removeIf { it.name == "a" })
        assertEquals(1, queue.size())
    }

    @Test
    fun decisionLogBounded() {
        val log = DecisionLog(capacity = 3)
        repeat(5) {
            log.record(DispatchDecision(LogicalTime(it.toLong()), "task-$it", "cuenta-a", "priority", 1))
        }
        assertEquals(3, log.recent().size)
        assertEquals("task-4", log.recent().last().taskId)
        assertTrue(log.render().contains("task-4"))
    }

    @Test
    fun reportJsonRoundTrip() {
        val stats =
            CasStats(
                entries = 10,
                totalBytes = 12345,
                byAccount = mapOf("cuenta-a" to 12345L),
                byDensityBucket = mapOf("d1_1" to 12345L),
                byKind = mapOf("frames" to 12345L),
                pinnedEntries = 2,
                referencedEntries = 3,
            )
        val json = ReportJson.casStats(stats)
        val parsed = JsonParser.parse(json.render())
        assertEquals(json, parsed)
        assertTrue(json.renderCompact().contains("\"totalBytes\":12345"))
    }
}
