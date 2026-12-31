package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AudioBeatCoverTest {
    @Test fun beatGridAndSnap() {
        val beats =
            BeatGrid.grid(
                bpm = 120.0,
                offsetFrames = 0,
                durationFrames = 300,
                fps = 30,
            )
        assertEquals(21, beats.size) // every 15 frames
        assertTrue(beats[0].isDownbeat)
        assertFalse(beats[1].isDownbeat)
        assertEquals(90, BeatGrid.snapToBeat(beats, 88, 5))
        assertEquals(80, BeatGrid.snapToBeat(beats, 80, 3))
        assertEquals(
            120.0,
            BeatGrid.estimateBpm(
                listOf(0, 500, 1000, 1500, 2000, 2500),
            )!!,
            1.0,
        )
        assertNull(BeatGrid.estimateBpm(listOf(0, 500)))
    }

    @Test fun onsetDetection() {
        val energy = FloatArray(200) { 0.1f }
        for (index in listOf(20, 60, 100, 140, 180)) energy[index] = 1.0f
        val onsets = BeatGrid.detectOnsets(energy, sampleRate = 48000, hopSamples = 512)
        assertTrue(onsets.size >= 4, onsets.toString())
    }

    @Test fun duckingAutomation() {
        val voice =
            listOf(
                Clip("v1", "trk_audio", "Voice", 100, 100),
                Clip("v2", "trk_audio", "Voice", 210, 50),
            )
        val segments = Ducking.automation(voice, durationFrames = 400)
        assertEquals(0.0, Ducking.gainAt(segments, 0))
        assertEquals(-9.0, Ducking.gainAt(segments, 150))
        assertEquals(-9.0, Ducking.gainAt(segments, 205)) // merged gap
        assertEquals(0.0, Ducking.gainAt(segments, 390))
        val keyframes = Ducking.toKeyframes(segments, 30)
        assertTrue(keyframes.isNotEmpty())
        assertEquals(keyframes.map { it.frame }.sorted(), keyframes.map { it.frame })
        assertEquals(
            listOf(Ducking.Segment(0, 400, 0.0)),
            Ducking.automation(emptyList(), 400),
        )
    }

    @Test fun coverDesign() {
        val cover = CoverDesign(title = "Dejá de postergar hoy")
        assertTrue(cover.validate().isEmpty(), cover.validate().joinToString())
        assertTrue(cover.titleLines().size in 1..3)
        val crop = cover.gridCrop()
        assertEquals(1440, crop[3])
        assertTrue(cover.titleInsideGridCrop())
        val bad = cover.copy(title = "", titleColor = "#0A1128")
        assertTrue(bad.validate().size >= 2)
        assertTrue(CoverDesign.TEMPLATES.contains("neon-night"))
    }

    @Test fun sceneAndSilenceDetection() {
        val scores = DoubleArray(300) { 0.05 }
        scores[90] = 0.9
        scores[200] = 0.95
        val cuts = SceneDetection.cuts(scores, fps = 30)
        assertEquals(listOf(90L, 200L), cuts)
        val scenes = SceneDetection.scenes(cuts, 300)
        assertEquals(3, scenes.size)
        val thumbs = SceneDetection.thumbnails(scores, scenes)
        assertEquals(3, thumbs.size)
        val energy = DoubleArray(100) { -20.0 }
        for (i in 40..60) energy[i] = -60.0
        val silences = SilenceDetection.silences(energy, hopMs = 100)
        assertEquals(1, silences.size)
        assertEquals(4000, silences[0].startMs)
        val keep = SilenceDetection.keepRanges(silences, durationMs = 10000)
        assertEquals(2, keep.size)
        assertTrue(keep[0].endMs < silences[0].endMs)
    }
}

class PublishCalendarTest {
    private val day = 24 * 3600_000L

    @Test fun captionValidation() {
        val post =
            ScheduledPost(
                "p1",
                "v1",
                PublishPlatform.THREADS,
                0,
                caption = "x".repeat(600),
                hashtags = listOf("a", "b"),
            )
        assertTrue(post.validate().any { it.contains("Threads") })
        val ok =
            ScheduledPost(
                "p2",
                "v1",
                PublishPlatform.INSTAGRAM,
                0,
                caption = "Hola",
                hashtags = listOf("ciencia", "reels"),
            )
        assertTrue(ok.validate().isEmpty())
        assertEquals("Hola\n#ciencia #reels", ok.captionWithHashtags())
    }

    @Test fun calendarBucketsAndConflicts() {
        val base = 1_700_000_000_000L
        val posts =
            listOf(
                ScheduledPost("p1", "v1", PublishPlatform.INSTAGRAM, base),
                ScheduledPost("p2", "v2", PublishPlatform.INSTAGRAM, base + 1800_000),
                ScheduledPost("p3", "v3", PublishPlatform.TIKTOK, base + 1800_000),
                ScheduledPost("p4", "v4", PublishPlatform.INSTAGRAM, base + day),
            )
        val buckets = PublishCalendar.bucketByDay(posts, base, days = 3)
        assertEquals(3, buckets.size)
        assertEquals(4, buckets.sumOf { it.posts.size })
        val conflicts = PublishCalendar.conflicts(posts, minGapMs = 3600_000)
        assertEquals(1, conflicts.size)
        assertEquals("p1", conflicts[0].first.id)
    }

    @Test fun nextSlotRespectsGapAndQuiet() {
        val base = 1_700_000_000_000L
        val posts = listOf(ScheduledPost("p1", "v1", PublishPlatform.INSTAGRAM, base))
        val slot = PublishCalendar.nextSlot(posts, PublishPlatform.INSTAGRAM, base)
        assertTrue(slot > base)
        assertTrue(
            kotlin.math.abs(slot - base) >= 3 * 3600_000L ||
                ((slot - 3 * 3600_000L) / 3600_000 % 24) in 7..22,
        )
        assertTrue(PublishCalendar.bestTimesHint(PublishPlatform.INSTAGRAM).contains(19))
    }

    @Test fun analytics() {
        val metrics =
            listOf(
                VideoMetrics("v1", 1000, 100, 20, 10, 30, 30_000_000, 30_000, 45_000, 12),
                VideoMetrics("v2", 100, 2, 0, 0, 0, 1_000_000, 10_000, 45_000, 0),
            )
        val totals = Analytics.totals(metrics)
        assertEquals(1100, totals.views)
        assertEquals("v1", Analytics.topBy(metrics, { it.engagementRate }).first().videoId)
        assertTrue(metrics[0].engagementRate > metrics[1].engagementRate)
        assertEquals(11, Analytics.retentionCurve(metrics[0]).size)
        assertTrue(Analytics.verdict(metrics[0], "es").isNotBlank())
        assertTrue(
            Analytics
                .verdict(metrics[1].copy(views = 0), "es")
                .contains("sin datos"),
        )
        assertTrue(metrics[0].toJson().render().contains("engagementRate"))
    }

    @Test fun stockSearchLicenses() {
        val items =
            listOf(
                StockSearch.StockItem(
                    "s1",
                    "Ciudad de noche",
                    AssetKind.VIDEO,
                    "CC0",
                    "Pexels",
                    1080,
                    1920,
                    10000,
                    listOf("ciudad", "noche"),
                ),
                StockSearch.StockItem(
                    "s2",
                    "Ciudad de día",
                    AssetKind.VIDEO,
                    "Editorial",
                    "Agency",
                    1080,
                    1920,
                    10000,
                    listOf("ciudad"),
                ),
                StockSearch.StockItem(
                    "s3",
                    "Música calma",
                    AssetKind.AUDIO,
                    "CC-BY",
                    "Jamendo",
                    null,
                    null,
                    60000,
                    listOf("calma"),
                ),
            )
        assertEquals(
            listOf("s1"),
            StockSearch.filter(items, "ciudad").map { it.id },
        )
        assertEquals(
            2,
            StockSearch
                .filter(
                    items,
                    "ciudad",
                    commercialOnly = false,
                ).size,
        )
        assertNull(StockSearch.attribution(items[0]))
        assertTrue(StockSearch.attribution(items[2])!!.contains("CC BY"))
    }
}

class TimelinePropertyTest {
    /** Seeded random edit sequences must never break document invariants:
     *  no overlaps, no negative starts, valid structure after every op. */
    @Test fun randomEditsKeepInvariants() {
        val rng = SeededRandom(2026)
        var doc = sampleDocument()
        var counter = 0
        repeat(300) {
            val clips = doc.clips
            if (clips.isEmpty()) return@repeat
            val clip = clips[rng.nextInt(clips.size)]
            val result =
                when (rng.nextInt(6)) {
                    0 ->
                        TimelineOps.moveClip(
                            doc,
                            clip.id,
                            (rng.nextInt(600)).toLong(),
                        )
                    1 ->
                        TimelineOps.trimClip(
                            doc,
                            clip.id,
                            if (rng.nextInt(2) == 0) TimelineOps.Edge.START else TimelineOps.Edge.END,
                            (rng.nextInt(600)).toLong(),
                        )
                    2 ->
                        TimelineOps.splitClip(
                            doc,
                            clip.id,
                            clip.startFrame + 1 + rng.nextInt(maxOf(1, clip.durationFrames.toInt() - 1)),
                            "clip_split_${counter++}",
                        )
                    3 ->
                        TimelineOps.setSpeed(
                            doc,
                            clip.id,
                            listOf(0.5, 1.0, 1.5, 2.0)[rng.nextInt(4)],
                        )
                    4 ->
                        TimelineOps.removeClips(
                            doc,
                            setOf(clip.id),
                            ripple = rng.nextInt(2) == 0,
                        )
                    else ->
                        TimelineOps.duplicateClips(
                            doc,
                            setOf(clip.id),
                            (rng.nextInt(400)).toLong(),
                        ) { "clip_dup_${counter++}" }
                }
            if (result.applied) {
                doc = result.document
                assertTrue(
                    doc.overlaps().isEmpty(),
                    "overlap after op: ${doc.overlaps()}",
                )
                assertTrue(doc.clips.all { it.startFrame >= 0 && it.durationFrames > 0 })
                val structural =
                    doc.validate().filter {
                        it.contains("overlap") ||
                            it.contains("before 0") ||
                            it.contains("no duration")
                    }
                assertTrue(structural.isEmpty(), structural.joinToString())
            } else {
                assertEquals(doc, result.document)
            }
        }
        assertTrue(doc.clips.isNotEmpty())
    }

    @Test fun undoAllReturnsToStart() {
        val undo = UndoStack(capacity = 500)
        var state = EditorState(sampleDocument())
        val original = state.document
        val rng = SeededRandom(7)
        repeat(30) { step ->
            val clip = state.document.clips.firstOrNull() ?: return@repeat
            val result =
                TimelineOps.moveClip(
                    state.document,
                    clip.id,
                    400L + step * 10,
                )
            state =
                state
                    .reduce(
                        EditorAction.ApplyEdit("move $step", result),
                        undo,
                        step.toLong(),
                    ).first
        }
        var guard = 0
        while (undo.canUndo && guard++ < 100) {
            state = state.reduce(EditorAction.Undo, undo, 1000).first
        }
        assertEquals(original, state.document)
    }

    @Test fun jsonRoundTripRandomDocuments() {
        val rng = SeededRandom(99)
        repeat(25) { iteration ->
            val clips =
                (0 until 1 + rng.nextInt(8)).map { i ->
                    Clip(
                        "clip_$i",
                        "trk_video",
                        "Clip $i",
                        i * 100L,
                        30L + rng.nextInt(60),
                        opacity = rng.nextInt(100) / 100.0,
                        speed = listOf(0.5, 1.0, 2.0)[rng.nextInt(3)],
                    )
                }
            val doc =
                TimelineDocument(
                    30,
                    1080,
                    1920,
                    listOf(Track("trk_video", TrackKind.VIDEO, "Video")),
                    clips,
                )
            val restored =
                TimelineDocument.fromJson(
                    JsonParser.parse(doc.toJson().render()).asObject()!!,
                )
            assertEquals(doc.clips, restored.clips, "iteration $iteration")
        }
    }
}
