package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.captions.AdaptedCaption
import com.rotalex.videostudio.core.engine.publish.captions.BioLink
import com.rotalex.videostudio.core.engine.publish.captions.BioLinkRotation
import com.rotalex.videostudio.core.engine.publish.captions.LinkManager
import com.rotalex.videostudio.core.engine.publish.compliance.AssetCredit
import com.rotalex.videostudio.core.engine.publish.compliance.LicenceKind
import com.rotalex.videostudio.core.engine.publish.compliance.SubtitleCue
import com.rotalex.videostudio.core.engine.publish.compliance.SubtitleFormat
import com.rotalex.videostudio.core.engine.publish.compliance.SubtitleTrack
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.metrics.AudienceInsights
import com.rotalex.videostudio.core.engine.publish.metrics.PostPerformance
import com.rotalex.videostudio.core.engine.publish.packaging.AssetKind
import com.rotalex.videostudio.core.engine.publish.packaging.Checksums
import com.rotalex.videostudio.core.engine.publish.packaging.CoverSpec
import com.rotalex.videostudio.core.engine.publish.packaging.PackageAsset
import com.rotalex.videostudio.core.engine.publish.packaging.PublishPackage
import com.rotalex.videostudio.core.engine.publish.platforms.MediaSpec
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadinessGateTest {
    private fun pkg(
        captionText: String = "3 formas de empezar\n\nGuardalo para hoy #habitos",
        loudness: Double = -14.0,
        credits: List<AssetCredit> = emptyList(),
        subtitles: List<SubtitleTrack> = emptyList(),
    ) = PublishPackage(
        packageId = "pkg-1",
        videoId = "video-1",
        accountId = "acc-1",
        media = MediaSpec(1080, 1920, 45.0, 20_000_000, "h264", "aac", 30.0, true, loudness),
        captions =
            mapOf(
                Platform.INSTAGRAM_REELS to
                    AdaptedCaption(
                        Platform.INSTAGRAM_REELS,
                        captionText,
                        null,
                        null,
                        emptyList(),
                        false,
                        false,
                    ),
                Platform.THREADS to
                    AdaptedCaption(
                        Platform.THREADS,
                        captionText,
                        null,
                        null,
                        emptyList(),
                        false,
                        false,
                    ),
            ),
        assets =
            listOf(
                PackageAsset("video", AssetKind.VIDEO, "v.mp4", 20_000_000, Checksums.sha256Hex("v")),
                PackageAsset("cover", AssetKind.COVER, "c.jpg", 200_000, Checksums.sha256Hex("c")),
            ),
        subtitleTracks = subtitles,
        credits = credits,
        cover = CoverSpec(1080, 1920, 200_000, "jpg", "Empezá chico", true),
        createdAtEpochSecond = 1_800_000_000,
    )

    @Test
    fun `clean package is ready on every platform`() {
        val report = ReadinessGate.evaluate(pkg(), ReadinessContext())
        assertTrue(report.isReady, report.failedGates.toString() + report.details)
        assertEquals(pkg().contentChecksum(), report.checksum)
        assertEquals(
            setOf(Platform.INSTAGRAM_REELS, Platform.THREADS),
            ReadinessGate.readyPlatforms(pkg(), ReadinessContext()),
        )
    }

    @Test
    fun `loudness failure blocks media gates`() {
        val report = ReadinessGate.evaluate(pkg(loudness = -22.0), ReadinessContext())
        assertFalse(report.isReady)
        assertTrue(report.failedGates.contains("media.instagram_reels"))
        assertTrue(report.failedGates.contains("media.threads"))
    }

    @Test
    fun `sponsored caption without disclosure blocks`() {
        val report =
            ReadinessGate.evaluate(
                pkg(),
                ReadinessContext(sponsored = true),
            )
        assertFalse(report.isReady)
        assertTrue(report.failedGates.any { it.startsWith("caption.") })
        val disclosed =
            ReadinessGate.evaluate(
                pkg(captionText = "Probalo\n\nGuardalo. Contenido patrocinado."),
                ReadinessContext(sponsored = true),
            )
        assertTrue(disclosed.isReady, disclosed.failedGates.toString())
    }

    @Test
    fun `unknown licence and missing subtitles block`() {
        val credits =
            listOf(
                AssetCredit("a1", "music", "Song", "Artist", LicenceKind.UNKNOWN),
            )
        val report =
            ReadinessGate.evaluate(
                pkg(credits = credits),
                ReadinessContext(requireSubtitles = true),
            )
        assertTrue(report.failedGates.contains("credits.licences"))
        assertTrue(report.failedGates.contains("subtitles.present"))
        val withSubtitles =
            ReadinessGate.evaluate(
                pkg(
                    subtitles =
                        listOf(
                            SubtitleTrack(
                                "es",
                                listOf(SubtitleCue(0.0, 2.0, "Hola"), SubtitleCue(2.0, 4.0, "Chau")),
                                SubtitleFormat.SRT,
                            ),
                        ),
                ),
                ReadinessContext(requireSubtitles = true),
            )
        assertTrue(withSubtitles.isReady, withSubtitles.failedGates.toString())
    }

    @Test
    fun `utm tagging round trips and strips`() {
        val tagged =
            LinkManager.tag(
                "https://example.com/guia?ref=bio#seccion",
                Platform.INSTAGRAM_REELS,
                campaign = "Hábitos enero",
                videoId = "video-1",
            )
        assertTrue(tagged.contains("utm_source=instagram_reels"))
        assertTrue(tagged.contains("ref=bio"))
        assertTrue(tagged.endsWith("#seccion"))
        val parsed = LinkManager.parseUtm(tagged)
        assertEquals("instagram_reels", parsed?.source)
        assertEquals("habitos-enero", parsed?.campaign)
        assertEquals("video-1", parsed?.content)
        val stripped = LinkManager.stripUtm(tagged)
        assertEquals("https://example.com/guia?ref=bio#seccion", stripped)
        assertNull(LinkManager.parseUtm("https://example.com/sin-utm"))
    }

    @Test
    fun `bio link rotation expires back to default`() {
        val default = BioLink("https://example.com", "Inicio", null, 0)
        val rotation = BioLinkRotation(default)
        rotation.rotate(
            BioLink(
                "https://example.com/guia",
                "Guía",
                "video-1",
                setAtEpochSecond = 1000,
                expiresAtEpochSecond = 2000,
            ),
        )
        assertEquals("Guía", rotation.current(1500).label)
        assertEquals("Inicio", rotation.current(2500).label)
        assertEquals(1, rotation.history().size)
    }

    @Test
    fun `audience insights segment by platform topic and hour`() {
        val zone = ZoneRules.BUENOS_AIRES
        val base =
            zone.toEpochSecond(
                com.rotalex.videostudio.core.engine.publish.core.CivilDateTime(
                    com.rotalex.videostudio.core.engine.publish.core
                        .CivilDate(2026, 12, 28),
                    com.rotalex.videostudio.core.engine.publish.core
                        .CivilTime(19, 0),
                ),
            )!!
        val posts =
            (0 until 12).map { index ->
                PostPerformance(
                    videoId = "v$index",
                    platform = if (index % 2 == 0) Platform.INSTAGRAM_REELS else Platform.TIKTOK,
                    publishedEpochSecond = base + index * 86400L,
                    topic = if (index % 3 == 0) "habitos" else "foco",
                    formatId = "mini-story",
                    views = 1000L + index * 500,
                    interactions = 100L,
                    completionRate = 0.5,
                )
            }
        val byPlatform = AudienceInsights.byPlatform(posts)
        assertEquals(2, byPlatform.size)
        assertTrue(byPlatform.all { it.postCount == 6 })
        val byTopic = AudienceInsights.byTopic(posts)
        assertTrue(byTopic.any { it.segment == "habitos" && it.postCount == 4 })
        val byHour = AudienceInsights.byHour(posts, zone)
        assertEquals(listOf("19"), byHour.map { it.segment })
        val byWeekday = AudienceInsights.byWeekday(posts, zone)
        assertTrue(byWeekday.isNotEmpty())
        val share = AudienceInsights.platformViewShare(posts)
        assertEquals(1.0, share.values.sum(), 1e-9)
        assertTrue(AudienceInsights.topPostConcentration(posts) < 0.2)
        assertTrue(AudienceInsights.bestSegment(byPlatform) != null)
    }
}
