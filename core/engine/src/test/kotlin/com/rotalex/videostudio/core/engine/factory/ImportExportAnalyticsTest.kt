package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImportExportAnalyticsTest {
    private val now = TestFixtures.NOW

    @Test
    fun `json round trip`() {
        val value =
            jsonObj(
                "name" to jsonStr("Hola \"mundo\"\n"),
                "count" to jsonNum(42),
                "ratio" to JsonValue.Num(1.5),
                "active" to jsonBool(true),
                "tags" to jsonStrArr(listOf("a", "b")),
                "nested" to jsonObj("x" to JsonValue.Null),
            )
        val text = JsonWriter.write(value, indent = 2)
        val parsed = JsonParser.parse(text) as JsonValue.Obj
        assertEquals("Hola \"mundo\"\n", parsed.string("name"))
        assertEquals(42L, parsed.long("count"))
        assertEquals(true, parsed.bool("active"))
        assertEquals(2, parsed.array("tags").size)
        // Deterministic: same input, same bytes.
        assertEquals(text, JsonWriter.write(value, indent = 2))
        assertThrows(JsonParseException::class.java) {
            JsonParser.parse("{not json")
        }
        assertThrows(JsonParseException::class.java) {
            JsonParser.parse("[1,2")
        }
        val unicode = JsonParser.parse("\"\\u00e9\"") as JsonValue.Str
        assertEquals("é", unicode.value)
    }

    @Test
    fun `catalog export import round trip`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie Exportable",
                ProjectKind.SOCIAL_SERIES,
                nowEpochSec = now,
            )
        val (video, _) =
            world.catalogService.createVideo(
                created.account.id,
                created.owner.id,
                project.id,
                "Video uno",
                initialMetadata = mapOf("title" to "Video uno"),
                nowEpochSec = now,
            )
        world.catalogService.addVersion(
            created.account.id,
            created.owner.id,
            video.id,
            mapOf("title" to "Video uno v2"),
            "mejora",
            nowEpochSec = now + 10,
        )
        val manifest =
            CatalogManifest.exportProject(
                world.catalog.projectOrThrow(project.id),
                world.catalog.videosOfProject(project.id),
                mapOf(video.id to world.catalog.versionsOf(video.id)),
                now + 100,
            )
        assertTrue(manifest.contains("video-studio-catalog"))
        val plan = CatalogManifest.planImport(manifest)
        assertEquals("Serie Exportable", plan.projectName)
        assertEquals(1, plan.videos.size)
        assertEquals("Video uno v2", plan.videos[0].metadata["title"])
        assertTrue(plan.warnings.isEmpty(), plan.warnings.toString())

        val other =
            world.accountService.createAccount(
                "importer@example.com",
                "Importer",
                "Cuenta destino",
                AccountKind.PERSONAL,
                PlanTier.STUDIO,
                now,
            )
        val imported =
            CatalogManifest.executeImport(
                world.catalogService,
                other.account.id,
                other.owner.id,
                plan,
                now + 200,
            )
        assertEquals(1, world.catalog.videosOfProject(imported.id).size)
    }

    @Test
    fun `import rejects bad manifests and warns on tamper`() {
        assertThrows(FactoryException::class.java) {
            CatalogManifest.planImport("{}")
        }
        assertThrows(FactoryException::class.java) {
            CatalogManifest.planImport("not json at all")
        }
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        val manifest =
            CatalogManifest.exportProject(
                project,
                emptyList(),
                emptyMap(),
                now,
            )
        val tampered = manifest.replace("Serie", "Otra")
        val plan = CatalogManifest.planImport(tampered)
        assertTrue(plan.warnings.any { it.contains("checksum") })
    }

    @Test
    fun `account export manifest`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val text =
            AccountExport.manifest(
                created.account,
                world.accounts.membershipsOf(created.account.id),
                mapOf("projects" to 3),
                now,
            )
        val parsed = JsonParser.parse(text) as JsonValue.Obj
        assertEquals("video-studio-account", parsed.string("format"))
        assertEquals(1, parsed.array("members").size)
    }

    @Test
    fun `analytics rollups`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        repeat(4) { index ->
            world.catalogService.createVideo(
                created.account.id,
                created.owner.id,
                project.id,
                "Video $index",
                nowEpochSec = now - index * 86_400L,
            )
        }
        val videos = world.catalog.videosOf(created.account.id)
        assertEquals(4, CatalogAnalytics.videosByStatus(videos)[VideoStatus.DRAFT])
        val byWeek = CatalogAnalytics.productionByWeek(videos, 4, now)
        assertEquals(4, byWeek.size)
        assertEquals(4, byWeek.sumOf { it.second })
        assertEquals(0.0, CatalogAnalytics.publishRate(videos), 0.001)
        assertTrue(CatalogAnalytics.averageDurationMs(videos) > 0)
        val report =
            CatalogAnalytics.storageReport(
                listOf(world.catalog.projectOrThrow(project.id)),
                emptyList(),
                now,
            )
        assertNotNull(report.describe())
    }

    @Test
    fun `storage forecast`() {
        val snapshots =
            listOf(
                now to 1_000_000L,
                now + 10 * 86_400L to 2_000_000L,
            )
        val forecast =
            CatalogAnalytics.forecastStorageBytes(
                snapshots,
                now + 20 * 86_400L,
            )
        assertEquals(3_000_000L, forecast)
        assertEquals(
            10L,
            CatalogAnalytics.daysUntilStorageFull(1_000_000, 2_000_000, 100_000),
        )
        assertEquals(
            null,
            CatalogAnalytics.daysUntilStorageFull(1_000_000, -1, 100_000),
        )
    }

    @Test
    fun `bulk operations report per item failures`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        val videoIds =
            (1..3).map { index ->
                world.catalogService
                    .createVideo(
                        created.account.id,
                        created.owner.id,
                        project.id,
                        "Video $index",
                        nowEpochSec = now,
                    ).first.id
            }
        val tagged =
            BulkOperations.tagVideos(
                world.catalog,
                videoIds + "vid_missing",
                addTags = setOf("lote"),
                removeTags = emptySet(),
                now,
            )
        assertEquals(3, tagged.succeeded.size)
        assertEquals(1, tagged.failures.size)
        assertTrue(
            world.catalog
                .videoOrThrow(videoIds[0])
                .tags
                .contains("lote"),
        )
        val transitioned =
            BulkOperations.transitionVideos(
                world.catalogService,
                created.account.id,
                created.owner.id,
                videoIds,
                VideoStatus.RENDERING,
                now,
            )
        assertTrue(transitioned.allSucceeded)
        val invalid =
            BulkOperations.transitionVideos(
                world.catalogService,
                created.account.id,
                created.owner.id,
                videoIds,
                VideoStatus.PUBLISHED,
                now,
            )
        assertEquals(3, invalid.failures.size)
    }

    @Test
    fun `smart filters and built in views`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        world.catalogService.createVideo(
            created.account.id,
            created.owner.id,
            project.id,
            "Borrador",
            nowEpochSec = now,
        )
        val videos = world.catalog.videosOf(created.account.id)
        val drafts = SmartFilter(statuses = setOf(VideoStatus.DRAFT))
        assertEquals(1, drafts.apply(videos, now).size)
        assertTrue(drafts.describe().contains("DRAFT"))
        val views = BuiltInViews.all(created.account.id, created.owner.id, now)
        assertTrue(views.any { it.name == "Drafts" })
        assertTrue(views.all { it.visibleTo(created.owner.id) })
    }

    @Test
    fun `naming hygiene and duplicates`() {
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
            listOf("Untitled", "MI VIDEO GRITADO", "final.mp4")
                .map { title ->
                    world.catalogService
                        .createVideo(
                            created.account.id,
                            created.owner.id,
                            project.id,
                            title,
                            nowEpochSec = now,
                        ).first
                }
        val problems = NamingAndDuplicates.checkVideoNames(videos)
        assertEquals(3, problems.size)
        assertEquals(
            "Tip 4",
            NamingAndDuplicates.nextInSeries(
                listOf("Tip 1", "Tip 3"),
                "Tip",
            ),
        )
        assertEquals(
            "Hola (2)",
            NamingAndDuplicates.uniqueTitle("Hola", setOf("Hola")),
        )
        val dupA = videos[0].copy(title = "Cómo procrastinar menos")
        val dupB = videos[1].copy(title = "Cómo procrastinar menos!")
        val pairs = NamingAndDuplicates.nearDuplicateVideos(listOf(dupA, dupB))
        assertEquals(1, pairs.size)
    }

    @Test
    fun `reports render csv and markdown`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie, con coma",
                nowEpochSec = now,
            )
        world.catalogService.createVideo(
            created.account.id,
            created.owner.id,
            project.id,
            "Video",
            nowEpochSec = now,
        )
        val csv =
            FactoryReports.videosCsv(
                world.catalog.videosOf(created.account.id),
            )
        assertTrue(csv.lines().size >= 2)
        assertTrue(csv.contains("Video"))
        val markdown = FactoryReports.projectsMarkdown(listOf(project))
        assertTrue(markdown.contains("Serie, con coma"))
        val quota =
            FactoryReports.quotaMarkdown(
                world.accountService
                    .quotaEngine(created.account)
                    .allStatuses(now),
            )
        assertTrue(quota.contains("Projects"))
    }

    @Test
    fun `catalog overview integration`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        world.catalogService.createVideo(
            created.account.id,
            created.owner.id,
            project.id,
            "Video",
            nowEpochSec = now,
        )
        val overview = world.catalogService.overview(created.account.id, now)
        assertEquals(1, overview.counts["projects"])
        assertEquals(1, overview.counts["videos"])
        assertEquals(1, overview.videosByStatus[VideoStatus.DRAFT])
        assertTrue(overview.recentActivity.isNotEmpty())
        assertFalse(world.accounts.integrityProblems().isNotEmpty())
        assertEquals(-1, world.audit.verifyChain())
    }

    @Test
    fun `duplicate project copies videos`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Original",
                nowEpochSec = now,
            )
        repeat(2) { index ->
            world.catalogService.createVideo(
                created.account.id,
                created.owner.id,
                project.id,
                "Video $index",
                nowEpochSec = now,
            )
        }
        val copy =
            world.catalogService.duplicateProject(
                created.account.id,
                created.owner.id,
                project.id,
                "Copia",
                now,
            )
        assertEquals(2, world.catalog.videosOfProject(copy.id).size)
        assertEquals(2, world.catalog.videosOfProject(project.id).size)
    }
}
