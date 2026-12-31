package com.rotalex.videostudio.core.engine.segments
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ExportPlanTest {
    private fun manifest(state: SegmentObjectState): SegmentManifest {
        val plan = SegmentPlanner.plan(600L, FrameRate.FPS_30)
        var manifest =
            SegmentManifests.fromPlan(plan, "proj", "1.0") {
                CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "k${it.index}".encodeToByteArray())
            }
        for (entry in manifest.entries) {
            manifest =
                manifest.withEntry(
                    entry.copy(
                        state = state,
                        byteSize = 1000L,
                        contentDigestHex = Sha256.hex("b${entry.segmentIndex}"),
                    ),
                )
        }
        return manifest
    }

    @Test fun verifiedExportAllowed() {
        val verdict =
            SegmentExportPlan.evaluate(
                ExportRequest(ExportKind.FINAL_FILE, "out.mp4"),
                manifest(SegmentObjectState.VERIFIED),
                emptyList(),
            )
        assertTrue(verdict.canExport)
        assertTrue(verdict.blockers.isEmpty())
        assertEquals(600L, verdict.totalFrames)
    }

    @Test fun readyButUnverifiedBlockedWhenRequired() {
        val verdict =
            SegmentExportPlan.evaluate(
                ExportRequest(ExportKind.FINAL_FILE, "out.mp4", requireVerified = true),
                manifest(SegmentObjectState.READY),
                emptyList(),
            )
        assertFalse(verdict.canExport)
        assertTrue(verdict.blockers.any { it.contains("unverified") })
        val relaxed =
            SegmentExportPlan.evaluate(
                ExportRequest(ExportKind.DRAFT_FILE, "out.mp4", requireVerified = false),
                manifest(SegmentObjectState.READY),
                emptyList(),
            )
        assertTrue(relaxed.canExport)
    }

    @Test fun badExtensionAndConcatProblemsBlock() {
        val verdict =
            SegmentExportPlan.evaluate(
                ExportRequest(ExportKind.FINAL_FILE, "out.avi"),
                manifest(SegmentObjectState.VERIFIED),
                listOf(ConcatProblem.MissingKeyframe(0)),
            )
        assertFalse(verdict.canExport)
        assertEquals(2, verdict.blockers.size)
    }

    @Test fun suggestedNames() {
        val name = SegmentExportPlan.suggestedOutputName("abcdef0123456789", ExportKind.FINAL_FILE)
        assertEquals("videostudio-abcdef012345-final.mp4", name)
        assertThrows(IllegalArgumentException::class.java) {
            SegmentExportPlan.suggestedOutputName("x", ExportKind.FINAL_FILE, "avi")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExportRequest(ExportKind.FINAL_FILE, "../escape.mp4")
        }
    }
}
