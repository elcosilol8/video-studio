package com.rotalex.videostudio.core.engine.segments
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GeneratedCoverageTest {
    @Test fun changeKind_scene_content() {
        assertEquals(ChangeScope.LOCAL, ChangeKind.SCENE_CONTENT.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.SCENE_CONTENT, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.LOCAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_scene_preset() {
        assertEquals(ChangeScope.LOCAL, ChangeKind.SCENE_PRESET.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.SCENE_PRESET, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.LOCAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_text_content() {
        assertEquals(ChangeScope.LOCAL, ChangeKind.TEXT_CONTENT.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.TEXT_CONTENT, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.LOCAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_asset_replaced() {
        assertEquals(ChangeScope.LOCAL, ChangeKind.ASSET_REPLACED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.ASSET_REPLACED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.LOCAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_scene_inserted() {
        assertEquals(ChangeScope.FROM_RANGE_ONWARD, ChangeKind.SCENE_INSERTED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.SCENE_INSERTED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.FROM_RANGE_ONWARD) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_scene_deleted() {
        assertEquals(ChangeScope.FROM_RANGE_ONWARD, ChangeKind.SCENE_DELETED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.SCENE_DELETED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.FROM_RANGE_ONWARD) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_scene_retimed() {
        assertEquals(ChangeScope.FROM_RANGE_ONWARD, ChangeKind.SCENE_RETIMED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.SCENE_RETIMED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.FROM_RANGE_ONWARD) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_transition_changed() {
        assertEquals(ChangeScope.LOCAL, ChangeKind.TRANSITION_CHANGED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.TRANSITION_CHANGED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.LOCAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_global_style() {
        assertEquals(ChangeScope.GLOBAL, ChangeKind.GLOBAL_STYLE.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.GLOBAL_STYLE, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.GLOBAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_canvas_changed() {
        assertEquals(ChangeScope.GLOBAL, ChangeKind.CANVAS_CHANGED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.CANVAS_CHANGED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.GLOBAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_frame_rate_changed() {
        assertEquals(ChangeScope.GLOBAL, ChangeKind.FRAME_RATE_CHANGED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.FRAME_RATE_CHANGED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.GLOBAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_encode_profile_changed() {
        assertEquals(ChangeScope.GLOBAL, ChangeKind.ENCODE_PROFILE_CHANGED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.ENCODE_PROFILE_CHANGED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.GLOBAL) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_audio_changed() {
        assertEquals(ChangeScope.NONE, ChangeKind.AUDIO_CHANGED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.AUDIO_CHANGED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.NONE) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_captions_changed() {
        assertEquals(ChangeScope.NONE, ChangeKind.CAPTIONS_CHANGED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.CAPTIONS_CHANGED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.NONE) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun changeKind_metadata_changed() {
        assertEquals(ChangeScope.NONE, ChangeKind.METADATA_CHANGED.defaultScope)
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.METADATA_CHANGED, FrameRange(300L, 600L)),
                ),
            )
        when (ChangeScope.NONE) {
            ChangeScope.NONE -> assertTrue(result.isNoOp)
            ChangeScope.GLOBAL -> assertTrue(result.isFullRebuild(plan.segments.size))
            ChangeScope.LOCAL -> assertTrue(result.invalidatedIndexes.isNotEmpty())
            ChangeScope.FROM_RANGE_ONWARD -> {
                assertFalse(result.invalidatedIndexes.contains(0))
                assertTrue(result.invalidatedIndexes.contains(plan.segments.lastIndex))
            }
        }
    }

    @Test fun frameRate_fps_24() {
        val rate = FrameRate.FPS_24
        assertEquals(24, rate.numerator)
        assertEquals(1, rate.denominator)
        assertTrue(rate.fps > 0.0)
        val oneSecondFrames = Math.round(rate.fps)
        val micros = rate.microsForFrames(oneSecondFrames)
        assertTrue(micros in 900_000L..1_100_000L, micros.toString())
        val plan = SegmentPlanner.plan(1800L, rate)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        assertTrue(plan.durationMicros > 0L)
    }

    @Test fun frameRate_fps_25() {
        val rate = FrameRate.FPS_25
        assertEquals(25, rate.numerator)
        assertEquals(1, rate.denominator)
        assertTrue(rate.fps > 0.0)
        val oneSecondFrames = Math.round(rate.fps)
        val micros = rate.microsForFrames(oneSecondFrames)
        assertTrue(micros in 900_000L..1_100_000L, micros.toString())
        val plan = SegmentPlanner.plan(1800L, rate)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        assertTrue(plan.durationMicros > 0L)
    }

    @Test fun frameRate_fps_30() {
        val rate = FrameRate.FPS_30
        assertEquals(30, rate.numerator)
        assertEquals(1, rate.denominator)
        assertTrue(rate.fps > 0.0)
        val oneSecondFrames = Math.round(rate.fps)
        val micros = rate.microsForFrames(oneSecondFrames)
        assertTrue(micros in 900_000L..1_100_000L, micros.toString())
        val plan = SegmentPlanner.plan(1800L, rate)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        assertTrue(plan.durationMicros > 0L)
    }

    @Test fun frameRate_fps_50() {
        val rate = FrameRate.FPS_50
        assertEquals(50, rate.numerator)
        assertEquals(1, rate.denominator)
        assertTrue(rate.fps > 0.0)
        val oneSecondFrames = Math.round(rate.fps)
        val micros = rate.microsForFrames(oneSecondFrames)
        assertTrue(micros in 900_000L..1_100_000L, micros.toString())
        val plan = SegmentPlanner.plan(1800L, rate)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        assertTrue(plan.durationMicros > 0L)
    }

    @Test fun frameRate_fps_60() {
        val rate = FrameRate.FPS_60
        assertEquals(60, rate.numerator)
        assertEquals(1, rate.denominator)
        assertTrue(rate.fps > 0.0)
        val oneSecondFrames = Math.round(rate.fps)
        val micros = rate.microsForFrames(oneSecondFrames)
        assertTrue(micros in 900_000L..1_100_000L, micros.toString())
        val plan = SegmentPlanner.plan(1800L, rate)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        assertTrue(plan.durationMicros > 0L)
    }

    @Test fun frameRate_fps_23_976() {
        val rate = FrameRate.FPS_23_976
        assertEquals(24000, rate.numerator)
        assertEquals(1001, rate.denominator)
        assertTrue(rate.fps > 0.0)
        val oneSecondFrames = Math.round(rate.fps)
        val micros = rate.microsForFrames(oneSecondFrames)
        assertTrue(micros in 900_000L..1_100_000L, micros.toString())
        val plan = SegmentPlanner.plan(1800L, rate)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        assertTrue(plan.durationMicros > 0L)
    }

    @Test fun frameRate_fps_29_97() {
        val rate = FrameRate.FPS_29_97
        assertEquals(30000, rate.numerator)
        assertEquals(1001, rate.denominator)
        assertTrue(rate.fps > 0.0)
        val oneSecondFrames = Math.round(rate.fps)
        val micros = rate.microsForFrames(oneSecondFrames)
        assertTrue(micros in 900_000L..1_100_000L, micros.toString())
        val plan = SegmentPlanner.plan(1800L, rate)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        assertTrue(plan.durationMicros > 0L)
    }

    @Test fun frameRate_fps_59_94() {
        val rate = FrameRate.FPS_59_94
        assertEquals(60000, rate.numerator)
        assertEquals(1001, rate.denominator)
        assertTrue(rate.fps > 0.0)
        val oneSecondFrames = Math.round(rate.fps)
        val micros = rate.microsForFrames(oneSecondFrames)
        assertTrue(micros in 900_000L..1_100_000L, micros.toString())
        val plan = SegmentPlanner.plan(1800L, rate)
        assertEquals(1800L, plan.segments.sumOf { it.frameCount })
        assertTrue(plan.durationMicros > 0L)
    }

    @Test fun gopSize12() {
        val config =
            SegmentPlannerConfig(
                gopSize = 12,
                gopsPerSegment = 5,
                minSegmentFrames = 12L,
                maxSegmentFrames = 360L,
            )
        val plan = SegmentPlanner.plan(600L, FrameRate.FPS_30, config)
        assertTrue(plan.isFullyGopAligned())
        assertEquals(60L, config.nominalSegmentFrames)
        for (segment in plan.segments.dropLast(1)) {
            assertEquals(0L, segment.range.endFrameExclusive % 12L)
        }
    }

    @Test fun gopSize24() {
        val config =
            SegmentPlannerConfig(
                gopSize = 24,
                gopsPerSegment = 5,
                minSegmentFrames = 24L,
                maxSegmentFrames = 720L,
            )
        val plan = SegmentPlanner.plan(1200L, FrameRate.FPS_30, config)
        assertTrue(plan.isFullyGopAligned())
        assertEquals(120L, config.nominalSegmentFrames)
        for (segment in plan.segments.dropLast(1)) {
            assertEquals(0L, segment.range.endFrameExclusive % 24L)
        }
    }

    @Test fun gopSize30() {
        val config =
            SegmentPlannerConfig(
                gopSize = 30,
                gopsPerSegment = 5,
                minSegmentFrames = 30L,
                maxSegmentFrames = 900L,
            )
        val plan = SegmentPlanner.plan(1500L, FrameRate.FPS_30, config)
        assertTrue(plan.isFullyGopAligned())
        assertEquals(150L, config.nominalSegmentFrames)
        for (segment in plan.segments.dropLast(1)) {
            assertEquals(0L, segment.range.endFrameExclusive % 30L)
        }
    }

    @Test fun gopSize48() {
        val config =
            SegmentPlannerConfig(
                gopSize = 48,
                gopsPerSegment = 5,
                minSegmentFrames = 48L,
                maxSegmentFrames = 1440L,
            )
        val plan = SegmentPlanner.plan(2400L, FrameRate.FPS_30, config)
        assertTrue(plan.isFullyGopAligned())
        assertEquals(240L, config.nominalSegmentFrames)
        for (segment in plan.segments.dropLast(1)) {
            assertEquals(0L, segment.range.endFrameExclusive % 48L)
        }
    }

    @Test fun gopSize60() {
        val config =
            SegmentPlannerConfig(
                gopSize = 60,
                gopsPerSegment = 5,
                minSegmentFrames = 60L,
                maxSegmentFrames = 1800L,
            )
        val plan = SegmentPlanner.plan(3000L, FrameRate.FPS_30, config)
        assertTrue(plan.isFullyGopAligned())
        assertEquals(300L, config.nominalSegmentFrames)
        for (segment in plan.segments.dropLast(1)) {
            assertEquals(0L, segment.range.endFrameExclusive % 60L)
        }
    }

    @Test fun gopSize90() {
        val config =
            SegmentPlannerConfig(
                gopSize = 90,
                gopsPerSegment = 5,
                minSegmentFrames = 90L,
                maxSegmentFrames = 2700L,
            )
        val plan = SegmentPlanner.plan(4500L, FrameRate.FPS_30, config)
        assertTrue(plan.isFullyGopAligned())
        assertEquals(450L, config.nominalSegmentFrames)
        for (segment in plan.segments.dropLast(1)) {
            assertEquals(0L, segment.range.endFrameExclusive % 90L)
        }
    }

    @Test fun gopSize120() {
        val config =
            SegmentPlannerConfig(
                gopSize = 120,
                gopsPerSegment = 5,
                minSegmentFrames = 120L,
                maxSegmentFrames = 3600L,
            )
        val plan = SegmentPlanner.plan(6000L, FrameRate.FPS_30, config)
        assertTrue(plan.isFullyGopAligned())
        assertEquals(600L, config.nominalSegmentFrames)
        for (segment in plan.segments.dropLast(1)) {
            assertEquals(0L, segment.range.endFrameExclusive % 120L)
        }
    }

    @Test fun gopSize240() {
        val config =
            SegmentPlannerConfig(
                gopSize = 240,
                gopsPerSegment = 5,
                minSegmentFrames = 240L,
                maxSegmentFrames = 7200L,
            )
        val plan = SegmentPlanner.plan(12000L, FrameRate.FPS_30, config)
        assertTrue(plan.isFullyGopAligned())
        assertEquals(1200L, config.nominalSegmentFrames)
        for (segment in plan.segments.dropLast(1)) {
            assertEquals(0L, segment.range.endFrameExclusive % 240L)
        }
    }

    @Test fun scopeOverrideWins() {
        val change =
            TimelineChange(
                ChangeKind.AUDIO_CHANGED,
                FrameRange(0L, 300L),
                scopeOverride = ChangeScope.GLOBAL,
            )
        assertEquals(ChangeScope.GLOBAL, change.scope)
    }

    @Test fun casLookupReducesEncodeWork() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val result =
            SegmentInvalidation.invalidate(
                plan,
                listOf(
                    TimelineChange(ChangeKind.GLOBAL_STYLE, FrameRange(0L, 10L)),
                ),
            )
        val keys =
            plan.segments.associate {
                it.index to
                    CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "k${it.index}".encodeToByteArray())
            }
        val work = SegmentInvalidation.encodeWorkAfterCasLookup(result, keys) { it == keys[0] }
        assertFalse(work.contains(0))
        assertEquals(plan.segments.size - 1, work.size)
    }
}
