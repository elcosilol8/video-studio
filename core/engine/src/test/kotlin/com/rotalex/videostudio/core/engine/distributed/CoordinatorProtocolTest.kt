package com.rotalex.videostudio.core.engine.distributed
import com.rotalex.videostudio.core.engine.segments.CasKeys
import com.rotalex.videostudio.core.engine.segments.CasObjectKind
import com.rotalex.videostudio.core.engine.segments.FrameRate
import com.rotalex.videostudio.core.engine.segments.SegmentManifests
import com.rotalex.videostudio.core.engine.segments.SegmentPlanner
import com.rotalex.videostudio.core.engine.segments.Sha256
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CoordinatorProtocolTest {
    private fun setup(): Triple<RenderCoordinator, InMemoryRemoteCas, List<ByteArray>> {
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_30)
        val manifest =
            SegmentManifests.fromPlan(plan, "proj", "1.0") { segment ->
                CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "key-${segment.index}".encodeToByteArray())
            }
        val cas = InMemoryRemoteCas()
        val payloads =
            manifest.entries.map { entry ->
                val bytes = "payload-${entry.segmentIndex}".encodeToByteArray()
                cas.put(entry.key, bytes, Sha256.hex(bytes), "setup", 1L)
                bytes
            }
        return Triple(RenderCoordinator(manifest, cas), cas, payloads)
    }

    @Test fun coordinatorCompletesRender() {
        val (coordinator, _, payloads) = setup()
        assertEquals(0, coordinator.progress().readySegments)
        var guard = 0
        while (!coordinator.progress().isComplete && guard < 20) {
            guard++
            val (task, lease) = coordinator.leaseNext("w1") ?: break
            val bytes = payloads[task.segmentIndex]
            val result =
                coordinator.complete(
                    task.taskId,
                    lease.fencingToken,
                    task.expectedKey,
                    Sha256.hex(bytes),
                    bytes.size.toLong(),
                    120L,
                )
            assertTrue(result is CompletionResult.Accepted, result.toString())
        }
        assertTrue(coordinator.progress().isComplete)
        assertTrue(coordinator.manifest().isComplete())
        assertEquals(1.0, coordinator.progress().readyFraction, 1e-9)
    }

    @Test fun coordinatorRejectsMissingCasObject() {
        val plan = SegmentPlanner.plan(300L, FrameRate.FPS_30)
        val manifest =
            SegmentManifests.fromPlan(plan, "proj", "1.0") {
                CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "k".encodeToByteArray())
            }
        val coordinator = RenderCoordinator(manifest, InMemoryRemoteCas())
        val (task, lease) = coordinator.leaseNext("w1")!!
        val result =
            coordinator.complete(
                task.taskId,
                lease.fencingToken,
                task.expectedKey,
                Sha256.hex("x"),
                1L,
                10L,
            )
        assertTrue(result is CompletionResult.WrongResultKey)
        assertFalse(coordinator.progress().isComplete)
    }

    @Test fun taskIdCodec() {
        assertEquals("segment-7", RenderCoordinator.taskIdFor(7))
        assertEquals(7, RenderCoordinator.segmentIndexOf("segment-7"))
        assertThrows(IllegalArgumentException::class.java) { RenderCoordinator.segmentIndexOf("nope") }
    }

    @Test fun protocolRoundTrips() {
        val key = CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "k".encodeToByteArray())
        val messages: List<WorkerMessage> =
            listOf(
                WorkerMessage.Hello("worker 1", 4, "hw-fingerprint"),
                WorkerMessage.RequestWork("worker-1"),
                WorkerMessage.GrantLease("segment-0", 0, 0L, 300L, key, 42L, 1000L),
                WorkerMessage.NoWork(250L),
                WorkerMessage.Heartbeat("segment-0", 42L),
                WorkerMessage.Complete("segment-0", 42L, key, Sha256.hex("bytes"), 12345L, 900L),
                WorkerMessage.Fail("segment-0", 42L, ErrorClass.TRANSIENT, "network blip = bad"),
            )
        for (message in messages) {
            val line = WorkerProtocolCodec.serialize(message)
            assertFalse(line.contains("\n"))
            assertEquals(message, WorkerProtocolCodec.parse(line), line)
        }
    }

    @Test fun protocolRejectsDrift() {
        assertThrows(IllegalArgumentException::class.java) { WorkerProtocolCodec.parse("bogus x=1") }
        assertThrows(IllegalArgumentException::class.java) { WorkerProtocolCodec.parse("request worker=w extra=1") }
        assertThrows(IllegalArgumentException::class.java) { WorkerProtocolCodec.parse("request") }
        assertThrows(IllegalArgumentException::class.java) { WorkerProtocolCodec.parse("nowork retryAfter=abc") }
    }
}
