package com.rotalex.videostudio.core.engine.segments
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class DraftVerificationEtcTest {
    private fun inputs(): SegmentKeyInputs =
        SegmentKeyInputs(
            projectFingerprint = "proj",
            sceneFingerprint = "scene",
            range = FrameRange(0L, 300L),
            canvas = CanvasIdentity(1080, 1920, FrameRate.FPS_30, "yuv420p", 1, 13, 1, true),
            encode = EncodeIdentity("libx264", "medium|crf18", 60, 3, "crf", 18),
            engineVersion = "1.0",
        )

    @Test fun draftDerivationKeepsRangeAndGop() {
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_30)
        val spec = DraftSegments.derive(plan.segments[0], inputs())
        assertEquals(plan.segments[0].range, spec.range)
        assertEquals(60, spec.draftEncode.gopSize)
        assertEquals(540, spec.draftCanvas.width)
        assertEquals(960, spec.draftCanvas.height)
        assertTrue(spec.draftKey.text.startsWith("draft:"))
        assertNotEquals(CasKeys.segmentKey(inputs()), spec.draftKey)
    }

    @Test fun draftDimensionsRespectMinimums() {
        val (w, h) = DraftSegments.draftDimensions(1080, 1920, DraftPolicy(scaleDivisor = 8))
        assertTrue(w >= 270 || w == 1080)
        assertTrue(h >= 480 || h == 1920)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
        assertEquals(2, DraftSegments.evenDown(3))
    }

    @Test fun previewSourcesClassification() {
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_30)
        var manifest =
            SegmentManifests.fromPlan(plan, "proj", "1.0") {
                CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "k${it.index}".encodeToByteArray())
            }
        val first = manifest.entries[0]
        manifest =
            manifest.withEntry(
                first.copy(
                    state = SegmentObjectState.READY,
                    byteSize = 100L,
                    contentDigestHex = Sha256.hex("b"),
                ),
            )
        val sources = DraftSegments.previewSources(manifest, setOf(1))
        assertEquals(listOf(0), sources.finalIndexes)
        assertEquals(listOf(1), sources.draftIndexes)
        assertEquals(listOf(2), sources.missingIndexes)
        assertFalse(sources.isPlayable)
        assertTrue(DraftSegments.previewSources(manifest, setOf(1, 2)).isPlayable)
    }

    @Test fun draftEstimateSmallerThanFinal() {
        val spec = DraftSegments.derive(SegmentPlanner.plan(300L, FrameRate.FPS_30).segments[0], inputs())
        val estimate = DraftSegments.estimateDraftBytes(1_000_000L, inputs().canvas, spec.draftCanvas, DraftPolicy())
        assertTrue(estimate in 1L until 1_000_000L)
    }

    private fun probe(): SegmentProbe =
        SegmentProbe(
            codec = "h264",
            profile = "High",
            width = 1080,
            height = 1920,
            pixelFormat = "yuv420p",
            frameCount = 300L,
            firstPacketKeyframe = true,
            keyframeFrameIndexes = listOf(0L, 60L, 120L, 180L, 240L),
            colorPrimaries = 1,
            transferCharacteristics = 13,
            matrixCoefficients = 1,
            fullRange = true,
            byteSize = 1_000_000L,
            durationMicros = 10_000_000L,
        )

    private fun expectation(): SegmentExpectation = SegmentExpectation(FrameRange(0L, 300L), inputs().canvas, inputs().encode, "h264")

    @Test fun verificationAcceptsGoodSegment() {
        assertTrue(SegmentVerification.verify(probe(), expectation()).isValid)
        assertEquals(listOf(0L, 60L, 120L), SegmentVerification.expectedKeyframes(180L, 60))
    }

    @Test fun verificationRejectsDefects() {
        assertFalse(SegmentVerification.verify(probe().copy(firstPacketKeyframe = false), expectation()).isValid)
        assertFalse(SegmentVerification.verify(probe().copy(frameCount = 299L), expectation()).isValid)
        assertFalse(SegmentVerification.verify(probe().copy(width = 720), expectation()).isValid)
        assertFalse(SegmentVerification.verify(probe().copy(codec = "hevc"), expectation()).isValid)
        val offGrid =
            SegmentVerification.verify(
                probe().copy(keyframeFrameIndexes = listOf(0L, 61L, 120L, 180L, 240L)),
                expectation(),
            )
        assertTrue(offGrid.problems.any { it is VerificationProblem.KeyframeOffGopGrid })
        assertTrue(offGrid.problems.any { it is VerificationProblem.MissingGopKeyframe })
    }

    @Test fun localCasLayoutAndEviction() {
        val key = CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "a".encodeToByteArray())
        val path = LocalCasLayout.objectPath(key)
        assertTrue(LocalCasLayout.isObjectPath(path, CasObjectKind.ENCODED_SEGMENT))
        assertFalse(LocalCasLayout.isObjectPath(path, CasObjectKind.DRAFT_SEGMENT))
        val entries =
            listOf(
                CasEntryInfo(key, 600L, 1L, pinned = false),
                CasEntryInfo(CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "b".encodeToByteArray()), 600L, 2L, pinned = true),
            )
        val victims = LocalCasLayout.evictionVictims(entries, CasEvictionPolicy(1000L), freeBytes = 0L)
        assertEquals(listOf(key), victims)
        assertEquals(600L, LocalCasLayout.pinnedBytes(entries))
        assertFalse(LocalCasLayout.isOverPinned(entries, CasEvictionPolicy(1000L)))
    }

    @Test fun audioRangesTileWithoutDrift() {
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_29_97)
        val format = AudioFormat()
        val ranges = AudioSegmentPlan.rangesFor(plan, format)
        assertEquals(0L, ranges.first().startSample)
        for (i in 1 until ranges.size) {
            assertEquals(ranges[i - 1].endSampleExclusive, ranges[i].startSample)
        }
        assertEquals(AudioSegmentPlan.totalSamples(plan, format), ranges.last().endSampleExclusive)
        assertEquals(1024, ranges.first().primingToTrimSamples)
        assertEquals(0, ranges[1].primingToTrimSamples)
        assertTrue(kotlin.math.abs(AudioSegmentPlan.endDriftSamples(plan, format)) <= 1L)
    }

    @Test fun loudnessTargets() {
        assertEquals(-14.0, LoudnessTarget.SOCIAL.integratedLufs, 1e-9)
        assertTrue(LoudnessTarget.SOCIAL.loudnormFilter().startsWith("loudnorm=I=-14"))
        assertEquals(48000L, AudioSegmentPlan.sampleAtFrame(30L, FrameRate.FPS_30, 48000))
    }

    @Test fun schedulerPolicies() {
        val plan = SegmentPlanner.plan(3600L, FrameRate.FPS_30)
        for (policy in SchedulePolicy.entries) {
            val schedule = SegmentScheduler.schedule(plan, 4, policy, playheadFrame = 1800L)
            assertEquals(plan.segments.size, schedule.jobs.size, policy.name)
            assertTrue(schedule.estimatedMakespanMillis > 0L)
            assertTrue(SegmentScheduler.speedup(schedule) >= 1.0)
            assertTrue(SegmentScheduler.efficiency(schedule) <= 1.0)
        }
        val cached = SegmentScheduler.schedule(plan, 4, alreadyCached = setOf(0, 1))
        assertEquals(listOf(0, 1), cached.skippedIndexes)
        assertEquals(plan.segments.size - 2, cached.jobs.size)
    }

    @Test fun playheadFirstStartsNearPlayhead() {
        val plan = SegmentPlanner.plan(3600L, FrameRate.FPS_30)
        val schedule = SegmentScheduler.schedule(plan, 2, SchedulePolicy.PLAYHEAD_FIRST, playheadFrame = 3300L)
        val first = schedule.inStartOrder.first()
        assertEquals(plan.segmentAt(3300L)?.index, first.segmentIndex)
    }
}
