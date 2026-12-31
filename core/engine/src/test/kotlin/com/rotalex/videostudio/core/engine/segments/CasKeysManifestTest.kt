package com.rotalex.videostudio.core.engine.segments
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CasKeysManifestTest {
    private fun inputs(
        start: Long = 0L,
        end: Long = 300L,
        scene: String = "scene-a",
    ): SegmentKeyInputs =
        SegmentKeyInputs(
            projectFingerprint = "proj",
            sceneFingerprint = scene,
            range = FrameRange(start, end),
            canvas = CanvasIdentity(1080, 1920, FrameRate.FPS_30, "yuv420p", 1, 13, 1, true),
            encode = EncodeIdentity("libx264", "medium|crf18", 60, 3, "crf", 18),
            engineVersion = "1.0",
        )

    @Test fun keyIsDeterministic() {
        assertEquals(CasKeys.segmentKey(inputs()), CasKeys.segmentKey(inputs()))
    }

    @Test fun keyChangesWithScene() {
        assertNotEquals(CasKeys.segmentKey(inputs()), CasKeys.segmentKey(inputs(scene = "scene-b")))
    }

    @Test fun keyChangesWithRange() {
        assertNotEquals(CasKeys.segmentKey(inputs()), CasKeys.segmentKey(inputs(300L, 600L)))
    }

    @Test fun keyChangesWithKind() {
        val draft = inputs().copy(kind = CasObjectKind.DRAFT_SEGMENT)
        assertNotEquals(CasKeys.segmentKey(inputs()), CasKeys.segmentKey(draft))
        assertTrue(CasKeys.segmentKey(draft).text.startsWith("draft:"))
    }

    @Test fun extraFieldOrderDoesNotMatter() {
        val a = inputs().copy(extraFields = mapOf("x" to "1", "y" to "2"))
        val b = inputs().copy(extraFields = mapOf("y" to "2", "x" to "1"))
        assertEquals(CasKeys.segmentKey(a), CasKeys.segmentKey(b))
    }

    @Test fun keyParseRoundTrip() {
        val key = CasKeys.segmentKey(inputs())
        assertEquals(key, CasKey.parse(key.text))
        assertNull(CasKey.parse("nope"))
        assertNull(CasKey.parse("seg:nothex"))
        assertNull(CasKey.parse("unknown:" + key.digestHex))
    }

    @Test fun shardPathShape() {
        val key = CasKeys.segmentKey(inputs())
        val path = key.shardPath("mp4")
        assertEquals(3, path.split('/').size)
        assertTrue(path.endsWith(".mp4"))
        assertTrue(path.contains(key.digestHex))
    }

    @Test fun merkleRootCommitsToOrder() {
        val a = CasKeys.segmentKey(inputs(0L, 300L))
        val b = CasKeys.segmentKey(inputs(300L, 600L))
        assertNotEquals(CasKeys.manifestRoot(listOf(a, b)), CasKeys.manifestRoot(listOf(b, a)))
    }

    @Test fun merkleInclusionProofVerifies() {
        val keys = (0 until 7).map { CasKeys.segmentKey(inputs(it * 300L, it * 300L + 300L)) }
        val root = CasKeys.manifestRoot(keys)
        for (index in keys.indices) {
            val proof = CasKeys.inclusionProof(keys, index)
            assertTrue(CasKeys.verifyInclusion(keys[index], index, keys.size, proof, root), "index $index")
        }
        val proof = CasKeys.inclusionProof(keys, 0)
        assertFalse(CasKeys.verifyInclusion(keys[1], 0, keys.size, proof, root))
    }

    private fun manifest(ready: Boolean = false): SegmentManifest {
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_30)
        val base =
            SegmentManifests.fromPlan(plan, "proj", "1.0") { segment ->
                CasKeys.segmentKey(inputs(segment.range.startFrame, segment.range.endFrameExclusive))
            }
        if (!ready) return base
        var result = base
        for (entry in base.entries) {
            result =
                result.withEntry(
                    entry.copy(
                        state = SegmentObjectState.READY,
                        byteSize = 1000L,
                        contentDigestHex = Sha256.hex("bytes-${entry.segmentIndex}"),
                    ),
                )
        }
        return result
    }

    @Test fun manifestCodecRoundTrip() {
        val original = manifest(ready = true)
        val parsed = SegmentManifestCodec.parse(SegmentManifestCodec.serialize(original))
        assertEquals(original, parsed)
        assertEquals(original.rootHex, parsed.rootHex)
        assertEquals(original.manifestKey, parsed.manifestKey)
    }

    @Test fun manifestCodecRejectsTampering() {
        val text = SegmentManifestCodec.serialize(manifest())
        val tampered = text.replace("totalFrames=900", "totalFrames=901")
        assertThrows(IllegalArgumentException::class.java) { SegmentManifestCodec.parse(tampered) }
    }

    @Test fun manifestCompletionMath() {
        assertFalse(manifest().isComplete())
        assertEquals(0.0, manifest().frameCompletion(), 1e-9)
        assertTrue(manifest(ready = true).isComplete())
        assertEquals(1.0, manifest(ready = true).frameCompletion(), 1e-9)
        assertEquals(3000L, manifest(ready = true).totalBytes)
    }

    @Test fun manifestDiffAndReuse() {
        val old = manifest(ready = true)
        val plan = SegmentPlanner.plan(900L, FrameRate.FPS_30)
        val changed =
            SegmentManifests.fromPlan(plan, "proj", "1.0") { segment ->
                if (segment.index == 1) {
                    CasKeys.segmentKey(inputs(segment.range.startFrame, segment.range.endFrameExclusive, "scene-b"))
                } else {
                    CasKeys.segmentKey(inputs(segment.range.startFrame, segment.range.endFrameExclusive))
                }
            }
        val diff = SegmentManifests.diff(old, changed)
        assertEquals(listOf(1), diff.encodeWorkIndexes)
        assertEquals(2, diff.reusedIndexes.size)
        val applied = SegmentManifests.applyReuse(old, changed)
        assertEquals(2, applied.entries.count { it.isUsable })
        assertFalse(applied.entries[1].isUsable)
    }
}
