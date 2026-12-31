package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CalendarTransferAssetsTest {
    private val now = TestFixtures.NOW

    @Test
    fun `cadence slots and gaps`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        val rule =
            CadenceRule(
                projectId = project.id,
                videosPerWeek = 3,
                preferredWeekdays = setOf(0, 2, 4),
                preferredHourLocal = 19,
            )
        val slots =
            ContentCalendar.plannedSlots(
                rule,
                now,
                weeks = 2,
                scheduledVideos = emptyList(),
            )
        assertTrue(slots.isNotEmpty())
        assertTrue(slots.all { it.isGap })
        val report =
            ContentCalendar.report(
                rule,
                world.catalog.videosOf(created.account.id),
                now,
            )
        assertEquals(3, report.targetPerWeek)
        assertTrue(report.gapsNext2Weeks > 0)
        val (draft, _) =
            world.catalogService.createVideo(
                created.account.id,
                created.owner.id,
                project.id,
                "Borrador",
                nowEpochSec = now,
            )
        val suggestions =
            ContentCalendar.fillSuggestions(
                slots,
                listOf(draft),
            )
        assertEquals(1, suggestions.size)
        assertEquals(draft.id, suggestions[0].second.id)
    }

    @Test
    fun `overloaded days detected`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        val videos =
            (1..4).map { index ->
                val (video, _) =
                    world.catalogService.createVideo(
                        created.account.id,
                        created.owner.id,
                        project.id,
                        "Video $index",
                        nowEpochSec = now,
                    )
                video.copy(
                    status = VideoStatus.SCHEDULED,
                    scheduledAtEpochSec = now + 86_400L + index * 3600L,
                )
            }
        val overloaded = ContentCalendar.overloadedDays(videos, maxPerDay = 3)
        assertEquals(1, overloaded.size)
        assertEquals(4, overloaded.values.first())
    }

    @Test
    fun `project transfer between accounts`() {
        val world = TestFixtures.World()
        val agency =
            world.createAccount(
                PlanTier.AGENCY,
                AccountKind.AGENCY,
                name = "Agencia",
                email = "agency@example.com",
            )
        val client =
            world.accountService.createAccount(
                "client@example.com",
                "Cliente",
                "Cliente SA",
                AccountKind.CLIENT,
                PlanTier.STUDIO,
                now,
            )
        val project =
            world.catalogService.createProject(
                agency.account.id,
                agency.owner.id,
                "Campaña cliente",
                ProjectKind.CLIENT_WORK,
                nowEpochSec = now,
            )
        world.catalogService.createVideo(
            agency.account.id,
            agency.owner.id,
            project.id,
            "Spot",
            nowEpochSec = now,
        )
        val plan =
            AccountTransfer.plan(
                world.catalog,
                agency.account,
                client.account,
                listOf(project.id),
                AccountUsageSnapshot(),
                now,
            )
        assertTrue(plan.allowed, plan.blockers.toString())
        assertEquals(1, plan.videoCount)
        val moved =
            AccountTransfer.execute(
                world.catalog,
                agency.account,
                client.account,
                plan,
                now + 100,
            )
        assertEquals(client.account.id, moved[0].accountId)
        assertEquals(
            1,
            world.catalog.videosOf(client.account.id).size,
        )
        assertEquals(
            0,
            world.catalog.videosOf(agency.account.id).size,
        )
        // Versions moved too.
        val video = world.catalog.videosOf(client.account.id).first()
        assertEquals(
            client.account.id,
            world.catalog
                .versionsOf(video.id)
                .first()
                .accountId,
        )
    }

    @Test
    fun `transfer blocked by slug clash and quota`() {
        val world = TestFixtures.World()
        val agency =
            world.createAccount(
                PlanTier.AGENCY,
                AccountKind.AGENCY,
                name = "Agencia",
                email = "agency@example.com",
            )
        val client =
            world.accountService.createAccount(
                "client@example.com",
                "Cliente",
                "Cliente",
                AccountKind.CLIENT,
                PlanTier.FREE,
                now,
            )
        val project =
            world.catalogService.createProject(
                agency.account.id,
                agency.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        world.catalogService.createProject(
            client.account.id,
            client.owner.id,
            "Serie",
            nowEpochSec = now,
        )
        val plan =
            AccountTransfer.plan(
                world.catalog,
                agency.account,
                client.account,
                listOf(project.id),
                AccountUsageSnapshot(projects = 3),
                now,
            )
        assertFalse(plan.allowed)
        assertTrue(plan.blockers.any { it.contains("slug") })
        assertTrue(plan.blockers.any { it.contains("quota") })
    }

    @Test
    fun `license classification and credits`() {
        val ids = IdFactory(91L)

        fun asset(
            name: String,
            license: String,
            attribution: String? = null,
        ) = CatalogAsset(
            id = ids.next(IdKind.ASSET),
            accountId = "acc_test",
            name = name,
            kind = AssetKind.AUDIO,
            mimeType = "audio/mpeg",
            sizeBytes = 1000,
            checksum = "h$name",
            license = license,
            attribution = attribution,
            createdAtEpochSec = now,
        )
        val assets =
            listOf(
                asset("tema.mp3", "CC BY 4.0", "Autor Uno"),
                asset("efecto.wav", "CC0"),
                asset("foto.jpg", "CC BY-NC 4.0", "Autor Dos"),
                asset("misterio.bin", ""),
            )
        val report = AssetLibrary.licenseReport(assets)
        assertEquals(4, report.total)
        assertEquals(1, report.restrictedForCommercial.size)
        assertEquals(1, report.unknownLicense.size)
        assertFalse(report.isClean)
        val credits = AssetLibrary.creditsMarkdown("Mi video", assets)
        assertTrue(credits.contains("Autor Uno"))
        assertEquals(
            AssetLibrary.LicenseClass.PUBLIC_DOMAIN,
            AssetLibrary.classifyLicense("CC0 1.0"),
        )
    }

    @Test
    fun `font parsing and families`() {
        val ids = IdFactory(92L)

        fun font(name: String) =
            CatalogAsset(
                id = ids.next(IdKind.ASSET),
                accountId = "acc_test",
                name = name,
                kind = AssetKind.FONT,
                mimeType = "font/ttf",
                sizeBytes = 100,
                checksum = "h$name",
                createdAtEpochSec = now,
            )
        val fonts =
            listOf(
                font("Inter-Regular.ttf"),
                font("Inter-Bold.ttf"),
                font("Inter-BoldItalic.ttf"),
                font("Archivo-Black.ttf"),
            )
        val families = AssetLibrary.fontFamilies(fonts)
        assertEquals(3, families["Inter"]!!.size)
        assertEquals(
            700,
            families["Inter"]!!
                .first {
                    it.asset.name.contains("Bold.ttf")
                }.weight,
        )
        assertTrue(families["Inter"]!!.any { it.italic })
        assertEquals(900, families["Archivo"]!!.first().weight)
    }
}
