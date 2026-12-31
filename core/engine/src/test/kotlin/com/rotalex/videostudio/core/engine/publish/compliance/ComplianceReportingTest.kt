package com.rotalex.videostudio.core.engine.publish.compliance

import com.rotalex.videostudio.core.engine.publish.adapters.FakeHttpTransport
import com.rotalex.videostudio.core.engine.publish.adapters.FallbackJsonCodec
import com.rotalex.videostudio.core.engine.publish.adapters.HttpPlatformPublisher
import com.rotalex.videostudio.core.engine.publish.adapters.HttpRequest
import com.rotalex.videostudio.core.engine.publish.adapters.HttpResponse
import com.rotalex.videostudio.core.engine.publish.adapters.LibraryCivilClock
import com.rotalex.videostudio.core.engine.publish.calendar.PlannedPost
import com.rotalex.videostudio.core.engine.publish.captions.AdaptedCaption
import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.core.CivilDateTime
import com.rotalex.videostudio.core.engine.publish.core.CivilTime
import com.rotalex.videostudio.core.engine.publish.core.GapOverlapPolicy
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.distribution.PublishJob
import com.rotalex.videostudio.core.engine.publish.distribution.PublishOutcome
import com.rotalex.videostudio.core.engine.publish.distribution.PublishTarget
import com.rotalex.videostudio.core.engine.publish.metrics.MetricAggregate
import com.rotalex.videostudio.core.engine.publish.packaging.AssetKind
import com.rotalex.videostudio.core.engine.publish.packaging.Checksums
import com.rotalex.videostudio.core.engine.publish.packaging.CoverCandidate
import com.rotalex.videostudio.core.engine.publish.packaging.CoverScorer
import com.rotalex.videostudio.core.engine.publish.packaging.CoverSpec
import com.rotalex.videostudio.core.engine.publish.packaging.PackageAsset
import com.rotalex.videostudio.core.engine.publish.packaging.PackageNaming
import com.rotalex.videostudio.core.engine.publish.packaging.PublishPackage
import com.rotalex.videostudio.core.engine.publish.platforms.MediaSpec
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.reporting.Csv
import com.rotalex.videostudio.core.engine.publish.reporting.IcsExporter
import com.rotalex.videostudio.core.engine.publish.reporting.JsonParser
import com.rotalex.videostudio.core.engine.publish.reporting.JsonValue
import com.rotalex.videostudio.core.engine.publish.reporting.ReportBuilder
import com.rotalex.videostudio.core.engine.publish.reporting.asDouble
import com.rotalex.videostudio.core.engine.publish.reporting.asString
import com.rotalex.videostudio.core.engine.publish.reporting.objField
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComplianceReportingTest {
    @Test
    fun `disclosure wording is ensured per platform`() {
        val reels =
            DisclosurePolicy.ensureWording(
                "Probá esto",
                setOf(DisclosureKind.SPONSORED),
                Platform.INSTAGRAM_REELS,
                "es",
            )
        assertTrue(reels.contains("patrocinado", ignoreCase = true))
        val again =
            DisclosurePolicy.ensureWording(
                reels,
                setOf(DisclosureKind.SPONSORED),
                Platform.INSTAGRAM_REELS,
                "es",
            )
        assertEquals(reels, again)
        // AI label exists on Reels: caption wording not forced.
        val ai =
            DisclosurePolicy.ensureWording(
                "Video nuevo",
                setOf(DisclosureKind.AI_GENERATED),
                Platform.INSTAGRAM_REELS,
                "es",
            )
        assertEquals("Video nuevo", ai)
        // Threads has no AI label: wording is appended.
        val aiThreads =
            DisclosurePolicy.ensureWording(
                "Video nuevo",
                setOf(DisclosureKind.AI_GENERATED),
                Platform.THREADS,
                "es",
            )
        assertTrue(aiThreads.contains("IA"))
    }

    @Test
    fun `licence gate blocks unknown noncommercial and missing attribution`() {
        val credits =
            listOf(
                AssetCredit("a1", "music", "Song", "Artist", LicenceKind.CC_BY),
                AssetCredit("a2", "footage", "Clip", "Maker", LicenceKind.CC_BY_NC),
                AssetCredit("a3", "music", "Mystery", "Nobody", LicenceKind.UNKNOWN),
            )
        val issues = CreditChecker.check(credits, monetised = true, creditsText = "")
        assertTrue(issues.any { it.code == "credit.licence.unknown" && it.blocker })
        assertTrue(issues.any { it.code == "credit.licence.noncommercial" })
        assertTrue(issues.any { it.code == "credit.attribution.missing" })
        val block = CreditChecker.creditsBlock(credits, "es")
        assertTrue(block.contains("Artist"))
        val clean =
            CreditChecker.check(
                listOf(credits[0]),
                monetised = true,
                creditsText = block,
            )
        assertTrue(clean.isEmpty(), clean.toString())
        val derivative =
            CreditChecker.check(
                listOf(
                    AssetCredit("a4", "footage", "Clip", "Maker", LicenceKind.CC_BY_ND, modified = true),
                ),
                monetised = false,
                creditsText = "Maker",
            )
        assertTrue(derivative.any { it.code == "credit.licence.no_derivatives" })
    }

    @Test
    fun `subtitle round trip srt and vtt`() {
        val srt =
            """
            1
            00:00:00,000 --> 00:00:02,500
            Hola, esto es una prueba

            2
            00:00:02,500 --> 00:00:05,000
            Segunda línea
            """.trimIndent()
        val track = SubtitleCodec.parse(srt, "es")
        assertEquals(2, track.cues.size)
        assertEquals(SubtitleFormat.SRT, track.format)
        assertEquals(2.5, track.cues[0].endSeconds)
        val vtt = SubtitleCodec.render(track, SubtitleFormat.VTT)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:02.500 --> 00:00:05.000"))
        val reparsed = SubtitleCodec.parse(vtt, "es")
        assertEquals(track.cues, reparsed.cues)
        assertEquals("01:02:03,456", SubtitleCodec.formatTimestamp(3723.456, SubtitleFormat.SRT))
    }

    @Test
    fun `subtitle validator catches reading speed and overlap`() {
        val track =
            SubtitleTrack(
                language = "es",
                cues =
                    listOf(
                        SubtitleCue(0.0, 1.0, "x".repeat(60)),
                        SubtitleCue(0.5, 3.0, "solapa"),
                        SubtitleCue(10.0, 20.0, "muy larga"),
                    ),
                format = SubtitleFormat.SRT,
            )
        val issues = SubtitleValidator.validate(track, videoDurationSeconds = 15.0)
        val codes = issues.map { it.code }
        assertTrue("subtitle.reading_speed" in codes, codes.toString())
        assertTrue("subtitle.overlap" in codes)
        assertTrue("subtitle.timing.long" in codes)
        assertTrue("subtitle.beyond_video" in codes)
        val good =
            SubtitleTrack(
                "es",
                listOf(SubtitleCue(0.0, 2.0, "Hola"), SubtitleCue(2.0, 4.0, "Chau")),
                SubtitleFormat.SRT,
            )
        assertTrue(SubtitleValidator.validate(good, 10.0).isEmpty())
        assertEquals(0.4, SubtitleValidator.coverage(good, 10.0), 1e-9)
    }

    @Test
    fun `alt text building and validation`() {
        val alt =
            AltTextBuilder.build(
                language = "es",
                subject = "Una persona frente a una lista de tareas",
                action = "Tacha la primera tarea",
                onScreenText = "Empezá por lo más chico",
                durationSeconds = 45.0,
            )
        assertTrue(alt.contains("Descripción del video"))
        assertTrue(alt.contains("45 segundos"))
        assertTrue(AltTextBuilder.validate(alt).isEmpty())
        assertTrue(AltTextBuilder.validate("mirá #esto https://x.com").size == 2)
        assertTrue(AltTextBuilder.validate("").isNotEmpty())
    }

    @Test
    fun `region restrictions and brand safety`() {
        val check =
            RestrictionCheck(
                AudienceRestriction.REGION_LIMITED,
                allowedRegions = setOf("AR", "UY"),
                blockedRegions = setOf("UY"),
            )
        assertTrue(check.regionAllowed("ar"))
        assertFalse(check.regionAllowed("UY"))
        assertFalse(check.regionAllowed("BR"))
        assertEquals(
            listOf("casino"),
            BrandSafety.screen("Jugá al CASINO hoy", listOf("casino", "apuestas")),
        )
        assertTrue(BrandSafety.universalFlags("ingresos garantizados").isNotEmpty())
    }

    @Test
    fun `json render parse round trip`() {
        val value =
            JsonValue.Obj(
                listOf(
                    "name" to JsonValue.Str("hazlo \"ahora\"\n"),
                    "views" to JsonValue.Num(1234.0),
                    "rate" to JsonValue.Num(0.125),
                    "tags" to JsonValue.Arr(listOf(JsonValue.Str("a"), JsonValue.Str("b"))),
                    "ok" to JsonValue.Bool(true),
                    "none" to JsonValue.Null,
                ),
            )
        val rendered = value.render()
        val parsed = JsonParser.parse(rendered)
        assertEquals("hazlo \"ahora\"\n", parsed?.objField("name")?.asString())
        assertEquals(1234.0, parsed?.objField("views")?.asDouble())
        assertEquals(0.125, parsed?.objField("rate")?.asDouble())
        assertNull(JsonParser.parse("{not json"))
        assertNull(JsonParser.parse("[1,2"))
        assertNull(JsonParser.parse("{} extra"))
    }

    @Test
    fun `csv round trip with quoting`() {
        val rows =
            listOf(
                listOf("platform", "caption", "views"),
                listOf("instagram_reels", "Hola, \"mundo\"\nsegunda línea", "1000"),
                listOf("threads", "simple", "50"),
            )
        val rendered = Csv.render(rows)
        assertEquals(rows, Csv.parse(rendered))
    }

    @Test
    fun `ics export contains folded events`() {
        val posts =
            listOf(
                PlannedPost(
                    id = "plan-1",
                    accountId = "acc",
                    videoId = "video-1",
                    platforms = setOf(Platform.INSTAGRAM_REELS, Platform.THREADS),
                    epochSecond = 1_800_000_000,
                    topic = "Hábitos, parte 1; introducción",
                ),
            )
        val ics = IcsExporter.exportPosts(posts, "Hazlo Ahora", generatedAtEpochSecond = 1_799_000_000)
        assertTrue(ics.contains("BEGIN:VCALENDAR"))
        assertTrue(ics.contains("UID:plan-1@video-studio"))
        assertTrue(ics.contains("DTSTART:"))
        assertTrue(ics.lines().all { it.length <= 76 })
        assertEquals(
            "20261230T100000Z",
            IcsExporter.icsTimestamp(
                ZoneRules.UTC.toEpochSecond(
                    CivilDateTime(CivilDate(2026, 12, 30), CivilTime(10, 0)),
                )!!,
            ),
        )
    }

    @Test
    fun `weekly digest renders metrics and recommendations`() {
        val aggregate =
            MetricAggregate(
                "acc",
                mapOf(
                    "views" to 12345.0,
                    "likes" to 500.0,
                    "comments" to 40.0,
                    "shares" to 60.0,
                    "saves" to 80.0,
                    "follows" to 25.0,
                    "completion_rate" to 0.55,
                ),
                snapshotCount = 7,
            )
        val digest =
            ReportBuilder.weeklyDigest(
                accountLabel = "@hazlo.ahora._",
                windowLabel = "Semana del 2026-12-28",
                aggregate = aggregate,
                comparison = null,
                recommendations = emptyList(),
                language = "es",
            )
        assertTrue(digest.contains("Reporte semanal"))
        assertTrue(digest.contains("12.3k"))
        val chat =
            ReportBuilder.chatDigest(
                "@hazlo.ahora._",
                aggregate,
                emptyList(),
                ZoneRules.BUENOS_AIRES,
                1_800_000_000,
            )
        assertTrue(chat.contains("Views 12.3k"))
        val csv = ReportBuilder.metricsCsv(listOf(aggregate), listOf("views", "shares"))
        assertTrue(csv.contains("key,posts,views,shares"))
        val json = ReportBuilder.aggregateJson(aggregate)
        assertEquals("acc", JsonParser.parse(json)?.objField("key")?.asString())
    }

    @Test
    fun `package checksum changes with caption and manifest is stable`() {
        fun buildPackage(captionText: String) =
            PublishPackage(
                packageId = "pkg-1",
                videoId = "video-1",
                accountId = "acc-1",
                media = MediaSpec(1080, 1920, 45.0, 20_000_000, "h264", "aac", 30.0, true, -14.0),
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
                    ),
                assets =
                    listOf(
                        PackageAsset(
                            id = "video",
                            kind = AssetKind.VIDEO,
                            fileName = "video.mp4",
                            sizeBytes = 20_000_000,
                            sha256Hex = Checksums.sha256Hex("bytes"),
                        ),
                        PackageAsset(
                            id = "cover",
                            kind = AssetKind.COVER,
                            fileName = "cover.jpg",
                            sizeBytes = 200_000,
                            sha256Hex = Checksums.sha256Hex("cover"),
                        ),
                    ),
                cover = CoverSpec(1080, 1920, 200_000, "jpg", "Dejá de postergar", true),
                createdAtEpochSecond = 1_800_000_000,
            )
        val first = buildPackage("Hook A")
        val second = buildPackage("Hook B")
        assertNotEquals(first.contentChecksum(), second.contentChecksum())
        assertEquals(first.contentChecksum(), buildPackage("Hook A").contentChecksum())
        assertTrue(first.completenessIssues().isEmpty(), first.completenessIssues().toString())
        assertTrue(first.manifestText().contains("checksum=" + first.contentChecksum()))
        assertTrue(Checksums.verify("bytes".encodeToByteArray(), Checksums.sha256Hex("bytes")))
        val badCover = CoverSpec(720, 1280, 9_000_000, "bmp", "", false)
        assertTrue(badCover.issues().size >= 4)
    }

    @Test
    fun `package naming is deterministic and safe`() {
        val name =
            PackageNaming.fileName(
                dateIso = "2026-12-30",
                accountHandle = "@hazlo.ahora._",
                title = "¿Cómo dejar de postergar?",
                platform = Platform.INSTAGRAM_REELS,
                kind = AssetKind.VIDEO,
                extension = "mp4",
            )
        assertTrue(name.startsWith("2026-12-30_"))
        assertTrue(name.endsWith(".mp4"))
        assertTrue(PackageNaming.isSafeFileName(name))
        assertFalse(PackageNaming.isSafeFileName("../evil.mp4"))
        assertEquals(
            name,
            PackageNaming.fileName(
                "2026-12-30",
                "@hazlo.ahora._",
                "¿Cómo dejar de postergar?",
                Platform.INSTAGRAM_REELS,
                AssetKind.VIDEO,
                "mp4",
            ),
        )
    }

    @Test
    fun `cover scorer prefers contrast and sane text coverage`() {
        val good = CoverCandidate("good", 7.0, 0.2, true, 0.55, 0.9)
        val weak = CoverCandidate("weak", 2.0, 0.6, false, 0.2, 0.3)
        assertTrue(CoverScorer.score(good) > CoverScorer.score(weak))
        assertEquals(
            "good",
            CoverScorer
                .rank(listOf(weak, good))
                .first()
                .first.id,
        )
    }

    @Test
    fun `http publisher over fake transport`() {
        val transport = FakeHttpTransport()
        transport.script(
            "https://api.example.com/publish",
            HttpResponse(200, """{"id":"remote-1","url":"https://example.com/p/1"}"""),
        )
        val publisher =
            object : HttpPlatformPublisher(
                Platform.TIKTOK,
                transport,
                "https://api.example.com",
            ) {
                override val publishPath: String = "/publish"
                override val remoteIdField: String = "id"
            }
        val job =
            PublishJob(
                id = "job-1",
                videoId = "video-1",
                target = PublishTarget("acc", Platform.TIKTOK, "@x"),
                caption = AdaptedCaption(Platform.TIKTOK, "Hook", null, null, emptyList(), false, false),
                scheduledEpochSecond = 1000,
                state = com.rotalex.videostudio.core.engine.publish.distribution.JobState.APPROVED,
            )
        val request =
            com.rotalex.videostudio.core.engine.publish.distribution
                .PayloadBuilder
                .build(job, "asset-1", nowEpochSecond = 2000)
        val outcome = publisher.publish(request, nowEpochSecond = 2000)
        assertTrue(outcome is PublishOutcome.Published)
        assertEquals("remote-1", (outcome as PublishOutcome.Published).remotePostId)
        assertEquals(1, transport.calls.size)
        assertEquals(request.idempotencyKey, transport.calls.first().idempotencyKey)

        transport.script(
            "https://api.example.com/publish",
            HttpResponse(429, "rate limit exceeded"),
        )
        val failed = publisher.publish(request, nowEpochSecond = 3000)
        assertTrue(failed is PublishOutcome.Failed)
        assertEquals(
            "quota.rate_limited",
            (failed as PublishOutcome.Failed).error.code,
        )
    }

    @Test
    fun `http request redacts credentials and requires https`() {
        val request =
            HttpRequest(
                method = "GET",
                url = "https://api.example.com/me",
                headers = mapOf("Authorization" to "Bearer secret", "Accept" to "application/json"),
            )
        assertEquals("•••", request.redactedHeaders()["Authorization"])
        assertEquals("application/json", request.redactedHeaders()["Accept"])
        assertTrue(runCatching { HttpRequest("GET", "http://insecure.example.com") }.isFailure)
    }

    @Test
    fun `library clock and json codec fallbacks`() {
        val clock = LibraryCivilClock()
        val civil = CivilDateTime(CivilDate(2026, 12, 30), CivilTime(19, 0))
        val epoch =
            clock.toEpochSecond(
                civil,
                "America/Argentina/Buenos_Aires",
                GapOverlapPolicy.SHIFT_FORWARD_EARLIER,
            )
        assertEquals(civil, clock.toCivil(epoch!!, "America/Argentina/Buenos_Aires"))
        assertNull(clock.zone("Nowhere/Special"))
        val encoded = FallbackJsonCodec.encodeStringMap(mapOf("b" to "2", "a" to "1"))
        assertEquals(mapOf("a" to "1", "b" to "2"), FallbackJsonCodec.decodeStringMap(encoded))
        assertNull(FallbackJsonCodec.decodeStringMap("[1,2]"))
    }
}
