package com.rotalex.videostudio.core.engine.segments
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ConcatInvalidationTest {
    private fun params(): SegmentStreamParameters =
        SegmentStreamParameters(
            "h264",
            "High",
            "4.2",
            1080,
            1920,
            "yuv420p",
            FrameRate.FPS_30,
            1,
            30,
            1,
            13,
            1,
            true,
            "aac",
            48000,
            2,
        )

    private fun readyManifest(): SegmentManifest {
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_30)
        var manifest =
            SegmentManifests.fromPlan(plan, "proj", "1.0") { segment ->
                CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "key-${segment.index}".encodeToByteArray())
            }
        for (entry in manifest.entries) {
            manifest =
                manifest.withEntry(
                    entry.copy(
                        state = SegmentObjectState.READY,
                        byteSize = 5000L,
                        contentDigestHex = Sha256.hex("bytes-${entry.segmentIndex}"),
                    ),
                )
        }
        return manifest
    }

    @Test fun validConcatPlan() {
        val plan = ConcatPlans.fromManifest(readyManifest(), "out.mp4", { params() })
        assertTrue(plan.isValid())
        assertEquals(900L, plan.totalFrames)
        assertEquals(15000L, plan.totalBytes)
        assertTrue(plan.ffmpegArguments("list.txt").contains("copy"))
        assertEquals(3, plan.concatListContent { "/cas/${it.digestHex}.mp4" }.lines().count { it.startsWith("file ") })
    }

    @Test fun concatRejectsMissingKeyframe() {
        val plan = ConcatPlans.fromManifest(readyManifest(), "out.mp4", { params() }, { it.segmentIndex != 1 })
        val problems = plan.validate()
        assertTrue(problems.any { it is ConcatProblem.MissingKeyframe && it.segmentIndex == 1 })
    }

    @Test fun concatRejectsParameterMismatch() {
        val plan =
            ConcatPlans.fromManifest(readyManifest(), "out.mp4", { entry ->
                if (entry.segmentIndex == 2) params().copy(width = 720) else params()
            })
        val problems = plan.validate()
        assertTrue(problems.any { it is ConcatProblem.ParameterMismatch && "width" in it.fields })
    }

    @Test fun concatRequiresCompleteManifest() {
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_30)
        val incomplete =
            SegmentManifests.fromPlan(plan, "proj", "1.0") {
                CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "k".encodeToByteArray())
            }
        assertThrows(IllegalArgumentException::class.java) {
            ConcatPlans.fromManifest(incomplete, "out.mp4", { params() })
        }
    }

    @Test fun localChangeInvalidatesOnlyTouched() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.SCENE_CONTENT, FrameRange(310L, 400L)),
                ),
            )
        assertEquals(setOf(1), result.invalidatedIndexes)
        assertTrue(result.keptFraction(plan.segments.size) > 0.5)
    }

    @Test fun audioChangeInvalidatesNothing() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.AUDIO_CHANGED, FrameRange(0L, 1800L)),
                ),
            )
        assertTrue(result.isNoOp)
    }

    @Test fun globalChangeInvalidatesAll() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.GLOBAL_STYLE, FrameRange(0L, 10L)),
                ),
            )
        assertTrue(result.isFullRebuild(plan.segments.size))
    }

    @Test fun insertInvalidatesFromRangeOnward() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.SCENE_INSERTED, FrameRange(300L, 300L)),
                ),
            )
        assertFalse(result.invalidatedIndexes.contains(0))
        assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
    }

    @Test fun transitionAlsoInvalidatesNext() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.TRANSITION_CHANGED, FrameRange(290L, 300L)),
                ),
            )
        assertTrue(result.invalidatedIndexes.containsAll(setOf(0, 1)))
    }

    @Test fun guardExpansionWidensBlastRadius() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val narrow = SegmentInvalidation.invalidateWithGuard(plan, FrameRange(300L, 310L), 0L)
        val wide = SegmentInvalidation.invalidateWithGuard(plan, FrameRange(300L, 310L), 60L)
        assertTrue(wide.invalidatedIndexes.size >= narrow.invalidatedIndexes.size)
    }

    @Test fun earlyCutoffIdentical() {
        val digest = Sha256.hex("same")
        val decision = EarlyCutoff.decide(0, digest, 100L, digest, 100L, freshVerified = true)
        assertEquals(CutoffVerdict.IDENTICAL_CUTOFF, decision.verdict)
        assertEquals(100L, decision.bytesSaved)
    }

    @Test fun earlyCutoffChangedAndRejected() {
        val a = Sha256.hex("a")
        val b = Sha256.hex("b")
        assertEquals(
            CutoffVerdict.CHANGED_PROPAGATE,
            EarlyCutoff.decide(0, a, 100L, b, 100L, true).verdict,
        )
        assertEquals(
            CutoffVerdict.REJECTED_KEEP_STORED,
            EarlyCutoff.decide(0, a, 100L, b, 100L, false).verdict,
        )
        assertEquals(
            CutoffVerdict.NEW_OBJECT,
            EarlyCutoff.decide(0, "", 0L, b, 100L, true).verdict,
        )
    }

    @Test fun propagationSummaryMath() {
        val digest = Sha256.hex("same")
        val decisions =
            listOf(
                EarlyCutoff.decide(0, digest, 100L, digest, 100L, true),
                EarlyCutoff.decide(1, digest, 100L, Sha256.hex("new"), 120L, true),
            )
        val summary = EarlyCutoff.propagationSummary(decisions)
        assertTrue(summary.needsRemux)
        assertEquals(listOf(1), summary.changedIndexes)
        assertEquals(100L, summary.bytesSaved)
        assertFalse(summary.outputUnchanged)
    }
}
