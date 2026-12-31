package com.rotalex.videostudio.core.engine.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KaraokeTest {
    private fun sampleTrack(): KaraokeTrack =
        KaraokeTrack.fromWords(
            listOf(
                WordTiming("hola", 0, 400),
                WordTiming("mundo", 500, 1100),
            ),
        )

    @Test
    fun `track built from words covers clusters and space`() {
        val track = sampleTrack()
        assertEquals("hola mundo", track.text)
        assertEquals(10, track.clusters.size) // 4 + space + 5
        assertEquals(0L, track.startMs)
        assertEquals(1100L, track.endMs)
        assertEquals(2, track.wordCount)
        assertTrue(track.validate().isEmpty())
    }

    @Test
    fun `word spans match input timings`() {
        val track = sampleTrack()
        assertEquals(0L to 400L, track.wordSpan(0))
        assertEquals(500L to 1100L, track.wordSpan(1))
        assertNull(track.wordSpan(9))
        // clustersOfWord includes the trailing space cluster.
        assertEquals(5, track.clustersOfWord(0).size)
        assertEquals(5, track.clustersOfWord(1).size)
    }

    @Test
    fun `active cluster and word over time`() {
        val track = sampleTrack()
        assertEquals(-1, track.activeClusterAt(-10))
        assertEquals(0, track.activeClusterAt(0))
        assertEquals(0, track.activeWordAt(100))
        assertEquals(1, track.activeWordAt(700))
        // After the end the last cluster stays active.
        assertEquals(track.clusters.lastIndex, track.activeClusterAt(99999))
        assertTrue(track.isActiveAt(600))
        assertFalse(track.isActiveAt(1100))
    }

    @Test
    fun `progress is monotonic and bounded`() {
        val track = sampleTrack()
        assertEquals(0.0, track.progressAt(-100), 1e-9)
        assertEquals(0.0, track.progressAt(0), 1e-9)
        assertEquals(1.0, track.progressAt(1100), 1e-9)
        assertEquals(1.0, track.progressAt(5000), 1e-9)
        var previous = 0.0
        for (t in 0..1100 step 25) {
            val p = track.progressAt(t.toLong())
            assertTrue(p >= previous, "progress went backwards at $t")
            assertTrue(p in 0.0..1.0)
            previous = p
        }
    }

    @Test
    fun `cluster progress per cluster`() {
        val track = sampleTrack()
        val atStart = track.clusterProgressAt(0)
        assertTrue(atStart.all { it == 0.0 })
        val atEnd = track.clusterProgressAt(1100)
        assertTrue(atEnd.all { it == 1.0 })
        assertEquals(track.clusters.size, track.completedClustersAt(1100))
        assertEquals(0, track.completedClustersAt(0))
    }

    @Test
    fun `weighted distribution gives vowels more time`() {
        val track =
            KaraokeTrack.fromWords(
                listOf(WordTiming("ba", 0, 1000)),
                distribution = ClusterDistribution.WEIGHTED,
            )
        val b = track.clusters[0]
        val a = track.clusters[1]
        assertTrue(a.durationMs > b.durationMs)
        assertEquals(1000L, a.endMs)
    }

    @Test
    fun `equal distribution splits evenly`() {
        val track =
            KaraokeTrack.fromWords(
                listOf(WordTiming("abcd", 0, 1000)),
                distribution = ClusterDistribution.EQUAL,
                joinWithSpaces = false,
            )
        assertTrue(track.clusters.all { it.durationMs == 250L })
    }

    @Test
    fun `emoji cluster is one karaoke unit`() {
        val track =
            KaraokeTrack.fromWords(
                listOf(WordTiming("a👍🏽b", 0, 900)),
                distribution = ClusterDistribution.EQUAL,
                joinWithSpaces = false,
            )
        assertEquals(3, track.clusters.size)
        assertEquals("👍🏽", track.clusters[1].text)
    }

    @Test
    fun `from line span spreads over span`() {
        val track = KaraokeTrack.fromLineSpan("hola mundo", 1000, 3000)
        assertEquals(1000L, track.startMs)
        assertEquals(3000L, track.endMs)
        assertEquals("hola mundo", track.text)
        assertEquals(2, track.wordCount)
    }

    @Test
    fun `from explicit cluster spans`() {
        val track =
            KaraokeTrack.fromClusters(
                "ab cd",
                listOf(0L to 100L, 100L to 200L, 200L to 250L, 250L to 400L, 400L to 500L),
            )
        assertEquals(5, track.clusters.size)
        assertEquals(0, track.clusters[0].wordIndex)
        assertEquals(1, track.clusters[3].wordIndex)
    }

    @Test
    fun `shift and scale`() {
        val track = sampleTrack()
        val shifted = track.shifted(1000)
        assertEquals(1000L, shifted.startMs)
        assertEquals(2100L, shifted.endMs)
        val scaled = track.scaled(2.0)
        assertEquals(0L, scaled.startMs)
        assertEquals(2200L, scaled.endMs)
        assertEquals(track.durationMs * 2, scaled.durationMs)
    }

    @Test
    fun `made contiguous tiles the span`() {
        val track =
            KaraokeTrack(
                listOf(
                    ClusterTiming(0, "a", 0, 50, 0),
                    ClusterTiming(1, "b", 100, 200, 0),
                ),
            )
        val fixed = track.madeContiguous()
        assertEquals(100L, fixed.clusters[0].endMs)
        assertEquals(200L, fixed.clusters[1].endMs)
    }

    @Test
    fun `validate reports overlaps`() {
        val track =
            KaraokeTrack(
                listOf(
                    ClusterTiming(0, "a", 0, 200, 0),
                    ClusterTiming(1, "b", 100, 300, 0),
                ),
            )
        assertTrue(track.validate().any { it.contains("overlap") })
    }

    @Test
    fun `easing functions`() {
        assertEquals(0.5, applySweepEasing(SweepEasing.LINEAR, 0.5), 1e-9)
        assertEquals(0.25, applySweepEasing(SweepEasing.EASE_IN, 0.5), 1e-9)
        assertEquals(0.75, applySweepEasing(SweepEasing.EASE_OUT, 0.5), 1e-9)
        assertEquals(0.5, applySweepEasing(SweepEasing.EASE_IN_OUT, 0.5), 1e-9)
        assertEquals(0.0, applySweepEasing(SweepEasing.STEP, 0.99), 1e-9)
        assertEquals(1.0, applySweepEasing(SweepEasing.STEP, 1.0), 1e-9)
        // Out-of-range clamps.
        assertEquals(1.0, applySweepEasing(SweepEasing.LINEAR, 2.0), 1e-9)
        assertEquals(0.0, applySweepEasing(SweepEasing.LINEAR, -1.0), 1e-9)
    }

    @Test
    fun `speech weight ordering`() {
        assertTrue(clusterSpeechWeight("a") > clusterSpeechWeight("b"))
        assertTrue(clusterSpeechWeight(" ") < clusterSpeechWeight("a"))
        assertTrue(clusterSpeechWeight(".") > clusterSpeechWeight("b"))
    }

    @Test
    fun `timeline queries`() {
        val words =
            (0 until 6).map { i ->
                WordTiming("w$i", i * 500L, i * 500L + 400)
            }
        val timeline = KaraokeTimeline.fromWords(words, wordsPerLine = 2)
        assertEquals(3, timeline.lines.size)
        assertEquals(0, timeline.activeLineAt(100))
        assertEquals(-1, timeline.activeLineAt(950)) // gap
        assertEquals(1, timeline.activeLineAt(1100))
        assertEquals(2, timeline.linesInRange(0, 1600).size)
        assertTrue(timeline.longestGapMs() > 0)
        assertEquals(timeline.lines[1], timeline.nextLineAfter(0))
        assertNull(timeline.nextLineAfter(99999))
        val shifted = timeline.shifted(100)
        assertEquals(100L, shifted.lines[0].startMs)
    }

    @Test
    fun `empty track behavior`() {
        val track = KaraokeTrack(emptyList())
        assertEquals(0.0, track.progressAt(100), 1e-9)
        assertEquals(-1, track.activeClusterAt(100))
        assertEquals(0, track.wordCount)
        assertEquals("", track.text)
    }

    @Test
    fun `clamp sweep`() {
        assertEquals(0.0, clampSweep(-0.5), 1e-9)
        assertEquals(0.5, clampSweep(0.5), 1e-9)
        assertEquals(1.0, clampSweep(1.5), 1e-9)
    }
}
