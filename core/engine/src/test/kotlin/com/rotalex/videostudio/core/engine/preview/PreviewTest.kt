package com.rotalex.videostudio.core.engine.preview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun frame(
    frameIndex: Long,
    quality: PreviewQuality = PreviewQuality.FULL,
    revision: Long = 0L,
    size: FrameSize = FrameSize(4, 4),
    fill: Byte = 7,
): PreviewFrame =
    PreviewFrame(
        FrameKey("comp", frameIndex, revision),
        quality,
        size.atQuality(quality),
        ByteArray(size.atQuality(quality).rgbaBytes.toInt()) { fill },
        renderedAtNanos = 0L,
        renderCostNanos = 1_000L,
    )

class PreviewTypesTest {
    @Test
    fun `quality ordering and satisfaction`() {
        assertTrue(PreviewQuality.FULL.satisfies(PreviewQuality.PROXY))
        assertFalse(PreviewQuality.PROXY.satisfies(PreviewQuality.FULL))
        assertEquals(PreviewQuality.HALF, PreviewQuality.PROXY.upgraded())
        assertNull(PreviewQuality.FULL.upgraded())
        assertEquals(PreviewQuality.HALF, PreviewQuality.FULL.downgraded())
        assertEquals(PreviewQuality.PROXY, PreviewQuality.forMinScale(0.1))
        assertEquals(PreviewQuality.FULL, PreviewQuality.forMinScale(0.9))
    }

    @Test
    fun `frame key canonical round trip`() {
        val key = FrameKey("my.comp", 123L, 4L)
        assertEquals("my.comp@123#r4", key.canonical())
        assertEquals(key, FrameKey.parse(key.canonical()))
        assertNull(FrameKey.parse("garbage"))
        assertNull(FrameKey.parse("comp@-1#r0"))
        assertEquals(FrameKey("my.comp", 0L, 4L), key.shifted(-999L))
    }

    @Test
    fun `frame key hash is stable and discriminating`() {
        val a = FrameKey("c", 1L, 0L)
        assertEquals(a.stableHash(), FrameKey("c", 1L, 0L).stableHash())
        assertTrue(a.stableHash() != FrameKey("c", 2L, 0L).stableHash())
        assertTrue(a.stableHash() != FrameKey("c", 1L, 1L).stableHash())
    }

    @Test
    fun `frame size scaling`() {
        val full = FrameSize(1080, 1920)
        assertEquals(FrameSize(270, 480), full.atQuality(PreviewQuality.PROXY))
        assertEquals(FrameSize(540, 960), full.atQuality(PreviewQuality.HALF))
        assertEquals(1080L * 1920L * 4L, full.rgbaBytes)
        assertTrue(FrameSize(2, 2).fitsIn(full))
        assertFalse(full.fitsIn(FrameSize(2, 2)))
    }

    @Test
    fun `proxy is never an exact still`() {
        assertFalse(frame(0, PreviewQuality.PROXY).isExactStill)
        assertFalse(frame(0, PreviewQuality.HALF).isExactStill)
        assertTrue(frame(0, PreviewQuality.FULL).isExactStill)
    }

    @Test
    fun `frame rejects mismatched buffer`() {
        assertThrows(IllegalArgumentException::class.java) {
            PreviewFrame(
                FrameKey("c", 0L, 0L),
                PreviewQuality.FULL,
                FrameSize(4, 4),
                ByteArray(3),
                0L,
                0L,
            )
        }
    }

    @Test
    fun `request priority orders intents`() {
        fun req(
            intent: PreviewIntent,
            quality: PreviewQuality,
        ) = PreviewRequest(FrameKey("c", 0L, 0L), quality, intent, 1L)
        assertTrue(
            req(PreviewIntent.STILL, PreviewQuality.FULL).priority <
                req(PreviewIntent.SETTLE, PreviewQuality.FULL).priority,
        )
        assertTrue(
            req(PreviewIntent.SCRUB, PreviewQuality.PROXY).priority <
                req(PreviewIntent.PREFETCH, PreviewQuality.PROXY).priority,
        )
        assertTrue(
            req(PreviewIntent.SCRUB, PreviewQuality.PROXY).asStill().quality ==
                PreviewQuality.FULL,
        )
    }

    @Test
    fun `cancellation token first reason wins`() {
        val token = CancellationToken()
        assertTrue(token.cancel(CancellationReason.DOCUMENT_EDITED))
        assertFalse(token.cancel(CancellationReason.SHUTDOWN))
        assertEquals(CancellationReason.DOCUMENT_EDITED, token.cancellationReason)
        assertThrows(PreviewCancelledException::class.java) { token.throwIfCancelled() }
        assertNull(token.ifActive { 1 })
    }

    @Test
    fun `frame clock conversions`() {
        val clock = FrameClock.FPS_30
        assertEquals(30L, clock.frameAt(1.0))
        assertEquals(1.0, clock.secondsAt(30L), 1e-9)
        assertEquals(0L, clock.frameAt(-5.0))
        assertTrue(clock.sameFrame(0.01, 0.02))
        assertEquals(90L, clock.frameCount(3.0))
    }

    @Test
    fun `cost model estimates and affordability`() {
        val model = RenderCostModel()
        assertNull(model.estimateNanos(PreviewQuality.FULL))
        assertEquals(PreviewQuality.PROXY, model.affordableQuality(1_000_000L))
        model.observe(PreviewQuality.FULL, 8_000_000L)
        assertEquals(8_000_000L, model.estimateNanos(PreviewQuality.FULL))
        // Proxy estimate scales by area (1/16).
        assertEquals(500_000L, model.estimateNanos(PreviewQuality.PROXY))
        assertEquals(PreviewQuality.FULL, model.affordableQuality(16_000_000L))
        assertEquals(PreviewQuality.PROXY, model.affordableQuality(1_000_000L))
        model.reset()
        assertEquals(0, model.sampleCount(PreviewQuality.FULL))
    }
}

class GenerationGateTest {
    @Test
    fun `latest wins publish`() {
        val gate = GenerationGate()
        val first = gate.advance()
        val second = gate.advance()
        assertFalse(gate.tryPublish(first))
        assertTrue(gate.tryPublish(second))
        assertEquals(1L, gate.droppedStaleCount)
        assertEquals(second, gate.lastPublishedGeneration)
    }

    @Test
    fun `same generation can upgrade proxy to still`() {
        val gate = GenerationGate()
        val generation = gate.advance()
        assertTrue(gate.tryPublish(generation))
        assertTrue(gate.tryPublish(generation))
    }

    @Test
    fun `advance cancels previous token`() {
        val gate = GenerationGate()
        gate.advance()
        val token = gate.currentToken
        gate.advance()
        assertTrue(token.isCancelled)
        assertFalse(gate.currentToken.isCancelled)
    }

    @Test
    fun `mailbox keeps only latest`() {
        val mailbox = LatestWinsMailbox<Int>()
        assertNull(mailbox.offer(1))
        assertEquals(1, mailbox.offer(2))
        assertEquals(2, mailbox.offer(3))
        assertEquals(3, mailbox.take())
        assertNull(mailbox.take())
        assertEquals(2L, mailbox.replacedCount)
        assertEquals(1L, mailbox.takenCount)
    }

    @Test
    fun `in flight registry cancels older`() {
        val registry = InFlightRegistry()
        val old = registry.register(1L, "old")
        val new = registry.register(2L, "new")
        assertEquals(1, registry.cancelOlderThan(2L))
        assertTrue(old.isCancelled)
        assertFalse(new.isCancelled)
        registry.finish(old)
        registry.finish(new)
        assertTrue(registry.isIdle())
        assertEquals(1L, registry.cancelledCount)
        assertEquals(1L, registry.completedCount)
    }

    @Test
    fun `settle debouncer`() {
        val debouncer = SettleDebouncer(quietNanos = 100L)
        debouncer.onMove(10L, 0L)
        assertFalse(debouncer.isSettleDue(50L))
        assertEquals(50L, debouncer.nanosUntilDue(50L))
        assertTrue(debouncer.isSettleDue(100L))
        debouncer.markSettled(10L)
        assertFalse(debouncer.isSettleDue(1_000L))
        debouncer.onMove(11L, 1_000L)
        assertEquals(11L, debouncer.pendingFrame())
    }
}

class RamLruCacheTest {
    @Test
    fun `put get and stats`() {
        val cache = RamLruCache(10_000L)
        val f = frame(1)
        assertTrue(cache.put(f))
        assertEquals(f, cache.get(f.key, PreviewQuality.FULL))
        assertNull(cache.get(FrameKey("comp", 2L, 0L), PreviewQuality.FULL))
        assertEquals(1L, cache.hits)
        assertEquals(1L, cache.misses)
        assertEquals(0.5, cache.hitRatio, 1e-9)
    }

    @Test
    fun `proxy does not satisfy full lookup`() {
        val cache = RamLruCache(10_000L)
        val proxy = frame(1, PreviewQuality.PROXY)
        cache.put(proxy)
        assertNull(cache.get(proxy.key, PreviewQuality.FULL))
        assertNotNull(cache.get(proxy.key, PreviewQuality.PROXY))
    }

    @Test
    fun `full replaces proxy and proxy never downgrades`() {
        val cache = RamLruCache(10_000L)
        val proxy = frame(1, PreviewQuality.PROXY)
        val full = frame(1, PreviewQuality.FULL)
        cache.put(proxy)
        assertTrue(cache.put(full))
        assertEquals(1, cache.entryCount)
        assertEquals(PreviewQuality.FULL, cache.cachedQuality(full.key))
        assertFalse(cache.put(proxy))
        assertEquals(PreviewQuality.FULL, cache.cachedQuality(full.key))
    }

    @Test
    fun `lru eviction order`() {
        val oneFrame = frame(0).byteSize
        val cache = RamLruCache(oneFrame * 2)
        cache.put(frame(1))
        cache.put(frame(2))
        cache.get(FrameKey("comp", 1L, 0L), PreviewQuality.FULL) // touch 1
        cache.put(frame(3)) // evicts 2
        assertTrue(cache.contains(FrameKey("comp", 1L, 0L)))
        assertFalse(cache.contains(FrameKey("comp", 2L, 0L)))
        assertTrue(cache.contains(FrameKey("comp", 3L, 0L)))
        assertEquals(1L, cache.evictions)
    }

    @Test
    fun `pinned entries survive eviction and trim`() {
        val oneFrame = frame(0).byteSize
        val cache = RamLruCache(oneFrame * 2)
        cache.put(frame(1))
        cache.pin(FrameKey("comp", 1L, 0L))
        cache.put(frame(2))
        cache.put(frame(3))
        assertTrue(cache.contains(FrameKey("comp", 1L, 0L)))
        assertEquals(1, cache.trimTo(oneFrame)) // evicts unpinned, pinned survives
        assertTrue(cache.contains(FrameKey("comp", 1L, 0L)))
        cache.unpin(FrameKey("comp", 1L, 0L))
        assertEquals(1, cache.trimTo(0L))
    }

    @Test
    fun `oversized frame refused`() {
        val cache = RamLruCache(10L)
        assertFalse(cache.put(frame(1)))
        assertEquals(1L, cache.refusals)
        assertEquals(0, cache.entryCount)
    }

    @Test
    fun `invalidate revision and composition`() {
        val cache = RamLruCache(100_000L)
        cache.put(frame(1, revision = 0L))
        cache.put(frame(2, revision = 1L))
        assertEquals(1, cache.invalidateRevision("comp", 1L))
        assertEquals(1, cache.entryCount)
        assertEquals(1, cache.invalidateComposition("comp"))
        assertEquals(0, cache.entryCount)
        assertEquals(0L, cache.sizeBytes)
    }
}

class CasTest {
    @Test
    fun `content address deterministic`() {
        val a = ContentAddress.of(byteArrayOf(1, 2, 3))
        assertEquals(a, ContentAddress.of(byteArrayOf(1, 2, 3)))
        assertTrue(a != ContentAddress.of(byteArrayOf(1, 2, 4)))
        assertEquals(32, a.hex.length)
        assertEquals(a, ContentAddress.parse(a.hex))
        assertNull(ContentAddress.parse("zz"))
        assertEquals("${a.shard}/${a.hex.substring(2)}", a.relativePath())
    }

    @Test
    fun `put is idempotent and get copies`() {
        val store = InMemoryCasStore()
        val bytes = byteArrayOf(9, 8, 7)
        val first = store.put(bytes, 0L)
        val second = store.put(bytes, 10L)
        assertEquals(first, second)
        assertEquals(1, store.entryCount())
        assertEquals(1L, store.duplicatePuts)
        val read = store.get(first, 20L)!!
        read[0] = 0
        assertEquals(9, store.get(first, 30L)!![0].toInt())
    }

    @Test
    fun `corrupt blob is rejected and dropped`() {
        val store = InMemoryCasStore()
        val address = store.put(byteArrayOf(1, 2, 3, 4), 0L)
        assertTrue(store.corruptForTest(address))
        assertNull(store.get(address, 1L))
        assertEquals(1L, store.corruptReads)
        assertFalse(store.contains(address))
    }

    @Test
    fun `gc respects references and access order`() {
        val store = InMemoryCasStore()
        val a = store.put(ByteArray(100) { 1 }, 0L)
        val b = store.put(ByteArray(100) { 2 }, 1L)
        val c = store.put(ByteArray(100) { 3 }, 2L)
        store.retain(a)
        store.get(b, 100L) // b most recently used
        val freed = store.gc(200L)
        assertEquals(100L, freed)
        assertTrue(store.contains(a))
        assertTrue(store.contains(b))
        assertFalse(store.contains(c))
        store.release(a)
        store.gc(0L)
        assertEquals(0, store.entryCount())
    }

    @Test
    fun `still index refuses proxies and round trips`() {
        val store = InMemoryCasStore()
        val index = StillIndex(store)
        assertNull(index.storeStill(frame(1, PreviewQuality.PROXY), 0L))
        val full = frame(1, PreviewQuality.FULL)
        assertNotNull(index.storeStill(full, 0L))
        val loaded = index.loadStill(full.key, FrameSize(4, 4), 1L)
        assertNotNull(loaded)
        assertTrue(loaded!!.isExactStill)
        assertTrue(loaded.pixels.contentEquals(full.pixels))
        val serialized = index.serialize()
        val restored = StillIndex(store)
        assertEquals(1, restored.deserialize(serialized))
        assertNotNull(restored.loadStill(full.key, FrameSize(4, 4), 2L))
    }
}

class ScrubPlannerTest {
    @Test
    fun `easings endpoints and monotonic samples`() {
        for (name in Easings.names) {
            assertEquals(0.0, Easings.byName(name, 0.0)!!, 1e-9, name)
            assertEquals(1.0, Easings.byName(name, 1.0)!!, 1e-9, name)
        }
        assertNull(Easings.byName("nope", 0.5))
        assertEquals(0.5, Easings.linear(0.5), 1e-9)
        assertTrue(Easings.cubicOut(0.5) > 0.5)
        assertTrue(Easings.cubicIn(0.5) < 0.5)
    }

    @Test
    fun `velocity tracker prediction and reversal`() {
        val tracker = ScrubVelocityTracker()
        tracker.onPosition(0L, 0L)
        tracker.onPosition(30L, 1_000_000_000L)
        assertEquals(30.0, tracker.framesPerSecond, 1e-9)
        assertEquals(1, tracker.direction)
        assertEquals(60L, tracker.predict(30L, 1_000_000_000L, 1000L))
        tracker.onPosition(0L, 2_000_000_000L)
        assertEquals(-1, tracker.direction)
        assertEquals(0L, tracker.predict(0L, 1_000_000_000L, 1000L))
    }

    @Test
    fun `gop layout`() {
        val gop = GopLayout(30L)
        assertEquals(60L, gop.keyframeFor(75L))
        assertEquals(15L, gop.decodeDistance(75L))
        assertTrue(gop.isKeyframe(90L))
        assertEquals(listOf(30L, 60L, 90L), gop.keyframesIn(10L, 100L))
        assertTrue(gop.sameGop(31L, 59L))
        assertFalse(gop.sameGop(29L, 30L))
    }

    @Test
    fun `fast scrub plans predicted proxy first`() {
        val planner = ScrubPlanner()
        val tracker = ScrubVelocityTracker()
        tracker.onPosition(0L, 0L)
        tracker.onPosition(300L, 1_000_000_000L) // 300 fps: fast
        val plan = planner.planScrub("comp", 0L, 300L, 10_000L, tracker)
        assertTrue(plan.isNotEmpty())
        assertEquals(PreviewQuality.PROXY, plan.first().quality)
        assertEquals(PreviewIntent.SCRUB, plan.first().intent)
        assertTrue(plan.any { it.intent == PreviewIntent.PREFETCH })
        assertTrue(plan.zipWithNext().all { (a, b) -> a.priority <= b.priority })
    }

    @Test
    fun `settled scrub plans exact still`() {
        val planner = ScrubPlanner()
        planner.costModel.observe(PreviewQuality.FULL, 1_000_000L)
        val tracker = ScrubVelocityTracker()
        val plan = planner.planScrub("comp", 0L, 10L, 1000L, tracker)
        assertEquals(1, plan.size)
        assertEquals(PreviewQuality.FULL, plan.first().quality)
        assertEquals(10L, plan.first().key.frameIndex)
    }

    @Test
    fun `still plan empty when exact cached`() {
        val planner = ScrubPlanner()
        assertTrue(planner.planStill("comp", 0L, 5L, exactCached = true).isEmpty())
        val plan = planner.planStill("comp", 0L, 5L, exactCached = false)
        assertEquals(PreviewQuality.FULL, plan.single().quality)
        assertEquals(PreviewIntent.STILL, plan.single().intent)
    }

    @Test
    fun `work queue priority then latest generation`() {
        val queue = PreviewWorkQueue()

        fun req(
            frame: Long,
            intent: PreviewIntent,
            generation: Long,
        ) = PreviewRequest(FrameKey("c", frame, 0L), PreviewQuality.PROXY, intent, generation)
        queue.offer(req(1L, PreviewIntent.PREFETCH, 1L))
        queue.offer(req(2L, PreviewIntent.SCRUB, 1L))
        queue.offer(req(3L, PreviewIntent.SCRUB, 2L))
        queue.offer(req(4L, PreviewIntent.STILL, 1L))
        assertEquals(4L, queue.poll()!!.key.frameIndex)
        assertEquals(3L, queue.poll()!!.key.frameIndex) // newer generation first
        assertEquals(2, queue.purgeOlderThan(2L))
        assertTrue(queue.isEmpty())
    }
}

class PreviewCoordinatorTest {
    private class FakeRenderer(
        var costNanos: Long = 1_000_000L,
        var failNext: Boolean = false,
    ) : PreviewRenderer {
        var renders: Int = 0

        override fun render(
            key: FrameKey,
            quality: PreviewQuality,
            fullSize: FrameSize,
            token: CancellationToken,
            nowNanos: Long,
        ): PreviewFrame {
            renders++
            if (failNext) {
                failNext = false
                throw IllegalStateException("boom")
            }
            token.throwIfCancelled()
            val size = fullSize.atQuality(quality)
            return PreviewFrame(
                key,
                quality,
                size,
                ByteArray(size.rgbaBytes.toInt()) { key.frameIndex.toByte() },
                nowNanos,
                costNanos,
            )
        }
    }

    private fun coordinator(renderer: FakeRenderer) = PreviewCoordinator("comp", FrameSize(8, 8), renderer)

    @Test
    fun `settle displays exact still and caches it`() {
        val renderer = FakeRenderer(costNanos = 1_000L)
        val coordinator = coordinator(renderer)
        coordinator.planner.costModel.observe(PreviewQuality.FULL, 1_000L)
        coordinator.onSettle(10L, 1000L, 0L)
        coordinator.pumpAll(0L)
        assertTrue(coordinator.displayedIsExactStill)
        assertEquals(10L, coordinator.displayedFrame!!.key.frameIndex)
        val rendersAfterFirst = renderer.renders
        coordinator.onSettle(10L, 1000L, 1L)
        coordinator.pumpAll(1L)
        assertEquals(rendersAfterFirst, renderer.renders) // served from RAM
        assertTrue(coordinator.metrics().servedFromRam >= 1)
    }

    @Test
    fun `still request never satisfied by cached proxy`() {
        val renderer = FakeRenderer()
        val coordinator = coordinator(renderer)
        val key = FrameKey("comp", 5L, 0L)
        coordinator.ramCache.put(
            PreviewFrame(
                key,
                PreviewQuality.PROXY,
                FrameSize(2, 2),
                ByteArray(16),
                0L,
                0L,
            ),
        )
        coordinator.requestStill(5L)
        coordinator.pumpAll(0L)
        assertTrue(coordinator.displayedIsExactStill)
        assertEquals(1, renderer.renders)
    }

    @Test
    fun `exact still reloads from cas after ram eviction`() {
        val renderer = FakeRenderer()
        val coordinator = coordinator(renderer)
        coordinator.requestStill(7L)
        coordinator.pumpAll(0L)
        assertEquals(1, renderer.renders)
        coordinator.ramCache.clear()
        coordinator.requestStill(7L)
        coordinator.pumpAll(1L)
        assertEquals(1, renderer.renders) // CAS served it
        assertEquals(1L, coordinator.metrics().servedFromCas)
        assertTrue(coordinator.displayedIsExactStill)
    }

    @Test
    fun `scrub supersedes queued work`() {
        val renderer = FakeRenderer()
        val coordinator = coordinator(renderer)
        coordinator.onScrub(10L, 1000L, 0L)
        coordinator.onScrub(20L, 1000L, 1_000_000_000L)
        coordinator.pumpAll(2_000_000_000L)
        val displayed = coordinator.displayedFrame
        assertNotNull(displayed)
        assertEquals(20L, displayed!!.key.frameIndex)
    }

    @Test
    fun `document edit invalidates caches and bumps revision`() {
        val renderer = FakeRenderer()
        val coordinator = coordinator(renderer)
        coordinator.requestStill(3L)
        coordinator.pumpAll(0L)
        assertEquals(0L, coordinator.currentRevision)
        coordinator.onDocumentEdited()
        assertEquals(1L, coordinator.currentRevision)
        assertEquals(0, coordinator.ramCache.entryCount)
        assertEquals(0, coordinator.stillIndex.size)
        coordinator.requestStill(3L)
        coordinator.pumpAll(1L)
        assertEquals(2, renderer.renders) // re-rendered at new revision
        assertEquals(1L, coordinator.displayedFrame!!.key.revision)
    }

    @Test
    fun `render failure becomes failed outcome`() {
        val renderer = FakeRenderer(failNext = true)
        val coordinator = coordinator(renderer)
        coordinator.requestStill(1L)
        coordinator.pumpAll(0L)
        val outcomes = coordinator.drainOutcomes()
        assertTrue(outcomes.any { it is PreviewOutcome.Failed })
        assertEquals(1L, coordinator.metrics().failed)
        assertNull(coordinator.displayedFrame)
    }

    @Test
    fun `offer upgrade never downgrades exact still`() {
        val renderer = FakeRenderer()
        val coordinator = coordinator(renderer)
        val generation = coordinator.requestStill(9L)
        coordinator.pumpAll(0L)
        assertTrue(coordinator.displayedIsExactStill)
        val proxy =
            PreviewFrame(
                FrameKey("comp", 9L, 0L),
                PreviewQuality.PROXY,
                FrameSize(2, 2),
                ByteArray(16),
                0L,
                0L,
            )
        assertFalse(coordinator.offerUpgrade(proxy, generation))
        assertTrue(coordinator.displayedIsExactStill)
        assertFalse(coordinator.offerUpgrade(proxy, generation - 1))
    }
}
