package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProjectsVideosTest {
    private val now = TestFixtures.NOW

    @Test
    fun `project lifecycle and tags`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie Procrastinación",
                ProjectKind.SOCIAL_SERIES,
                tags = setOf("Educación", "hábitos"),
                nowEpochSec = now,
            )
        assertEquals("serie-procrastinacion", project.slug)
        assertEquals(setOf("educacion", "habitos"), project.tags)
        val active = project.transitionTo(ProjectStatus.ACTIVE, now + 10)
        assertEquals(ProjectStatus.ACTIVE, active.status)
        assertThrows(FactoryException::class.java) {
            project.transitionTo(ProjectStatus.IN_REVIEW, now)
        }
        val trashed = active.transitionTo(ProjectStatus.TRASHED, now + 20)
        assertNotNull(trashed.trashedAtEpochSec)
        val restored = trashed.transitionTo(ProjectStatus.DRAFT, now + 30)
        assertEquals(null, restored.trashedAtEpochSec)
    }

    @Test
    fun `project quota enforced`() {
        val world = TestFixtures.World()
        val created = world.createAccount(PlanTier.FREE)
        repeat(3) { index ->
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Proyecto $index",
                nowEpochSec = now,
            )
        }
        val error =
            assertThrows(FactoryException::class.java) {
                world.catalogService.createProject(
                    created.account.id,
                    created.owner.id,
                    "Cuarto",
                    nowEpochSec = now,
                )
            }
        assertEquals(FactoryErrorCode.QUOTA_EXCEEDED, error.code)
    }

    @Test
    fun `viewer cannot create project`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val viewer =
            world.addMember(
                created.account.id,
                created.owner.id,
                "viewer@example.com",
                Role.VIEWER,
            )
        assertThrows(FactoryException::class.java) {
            world.catalogService.createProject(
                created.account.id,
                viewer.userId,
                "Nope",
                nowEpochSec = now,
            )
        }
    }

    @Test
    fun `folder tree moves and cycle guard`() {
        val ids = IdFactory(21L)

        fun folder(
            name: String,
            parentId: String?,
        ) = Folder(
            id = ids.next(IdKind.FOLDER),
            accountId = "acc_test",
            name = name,
            parentId = parentId,
            createdAtEpochSec = now,
        )
        val root = folder("Root", null)
        val child = folder("Child", root.id)
        val grandchild = folder("Grandchild", child.id)
        val folders = listOf(root, child, grandchild)
        assertEquals(
            "Root / Child / Grandchild",
            FolderTree.pathString(folders, grandchild.id),
        )
        assertEquals(2, FolderTree.descendants(folders, root.id).size)
        assertFalse(FolderTree.validateMove(folders, root.id, grandchild.id).isOk)
        assertTrue(FolderTree.validateMove(folders, grandchild.id, root.id).isOk)
        assertEquals(3, FolderTree.flatten(folders).size)
        assertTrue(FolderTree.integrityProblems(folders).isEmpty())
    }

    @Test
    fun `tag rules suggest and relate`() {
        assertEquals("educacion", TagRules.normalize("Educación"))
        assertEquals(
            setOf("uno", "dos", "tres"),
            TagRules.parseList("uno, dos; tres"),
        )
        val suggestions =
            TagRules.suggest(
                "educasion",
                setOf("educacion", "deporte"),
            )
        assertEquals(listOf("educacion"), suggestions)
        val related =
            TagRules.relatedTags(
                "educacion",
                listOf(setOf("educacion", "habitos"), setOf("educacion", "ciencia")),
            )
        assertTrue(related.containsAll(listOf("habitos", "ciencia")))
    }

    @Test
    fun `video creation creates initial version and counts`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        val (video, version) =
            world.catalogService.createVideo(
                created.account.id,
                created.owner.id,
                project.id,
                "Por qué procrastinás",
                nowEpochSec = now,
            )
        assertEquals(1, version.number)
        assertEquals(version.id, video.currentVersionId)
        assertEquals(
            1,
            world.catalog.projectOrThrow(project.id).videoCount,
        )
        val engine = world.accountService.quotaEngine(created.account)
        assertEquals(1L, engine.used(QuotaDimension.VIDEOS_PER_MONTH, now))
    }

    @Test
    fun `video status flow and scheduling`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        val (video, _) =
            world.catalogService.createVideo(
                created.account.id,
                created.owner.id,
                project.id,
                "Video",
                nowEpochSec = now,
            )
        assertThrows(FactoryException::class.java) {
            world.catalogService.transitionVideo(
                created.account.id,
                created.owner.id,
                video.id,
                VideoStatus.PUBLISHED,
                now,
            )
        }
        world.catalogService.transitionVideo(
            created.account.id,
            created.owner.id,
            video.id,
            VideoStatus.RENDERING,
            now,
        )
        val ready =
            world.catalogService.transitionVideo(
                created.account.id,
                created.owner.id,
                video.id,
                VideoStatus.READY,
                now,
            )
        val scheduled = ready.schedule(now + 3600, now)
        assertEquals(VideoStatus.SCHEDULED, scheduled.status)
        assertThrows(IllegalArgumentException::class.java) {
            ready.schedule(now - 10, now)
        }
    }

    @Test
    fun `caption problems detected`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        val (video, _) =
            world.catalogService.createVideo(
                created.account.id,
                created.owner.id,
                project.id,
                "Video",
                nowEpochSec = now,
            )
        assertTrue(video.captionProblems().contains("caption is empty"))
        val withCaption =
            video.withCaption(
                "Texto",
                listOf("#habitos", "#habitos"),
                now,
            )
        assertTrue(
            withCaption.captionProblems().any { it.contains("duplicate") },
        )
        assertTrue(withCaption.fullCaption().contains("#habitos"))
    }

    @Test
    fun `aspect ratios and spec math`() {
        assertEquals(
            AspectRatio.VERTICAL_9_16,
            AspectRatio.fromLabel("9:16"),
        )
        assertEquals(
            AspectRatio.LANDSCAPE_16_9,
            AspectRatio.closest(1920, 1080),
        )
        assertTrue(AspectRatio.VERTICAL_9_16.isVertical())
        val spec = VideoSpec(durationMs = 45_000, fps = 30)
        assertEquals(1350L, spec.frameCount())
        assertThrows(IllegalArgumentException::class.java) {
            VideoSpec(widthPx = 1081)
        }
    }

    @Test
    fun `rendition presets compatibility`() {
        assertTrue(RenditionPresets.ALL.size >= 25)
        val reel = RenditionPresets.byName("instagram-reel-1080")!!
        assertEquals(AspectRatio.VERTICAL_9_16, reel.aspectRatio)
        assertTrue(reel.estimatedBytes(45.0) > 0)
        val compatible =
            RenditionPresets.compatible(
                45.0,
                AspectRatio.VERTICAL_9_16,
            )
        assertTrue(compatible.any { it.name == "instagram-reel-1080" })
        assertFalse(compatible.any { it.name == "whatsapp-status" })
        val problems =
            RenditionPresets.validateAgainst(
                reel,
                VideoSpec(durationMs = 120_000),
            )
        assertTrue(problems.any { it.contains("duration") })
    }

    @Test
    fun `asset dedup and attribution`() {
        val ids = IdFactory(31L)

        fun asset(
            name: String,
            checksum: String,
            size: Long,
        ) = CatalogAsset(
            id = ids.next(IdKind.ASSET),
            accountId = "acc_test",
            name = name,
            kind = AssetKind.IMAGE,
            mimeType = "image/png",
            sizeBytes = size,
            checksum = checksum,
            createdAtEpochSec = now,
        )
        val assets =
            listOf(
                asset("a.png", "hash1", 1000),
                asset("b.png", "hash1", 1000),
                asset("c.png", "hash2", 500),
            )
        assertEquals(1, AssetRules.duplicates(assets).size)
        assertEquals(1000L, AssetRules.reclaimableBytes(assets))
        assertEquals("image/png", AssetRules.mimeForFileName("foto.PNG"))
        assertEquals(AssetKind.AUDIO, AssetRules.kindForMime("audio/mpeg"))
        val ccAsset = asset("d.png", "hash3", 10).copy(license = "CC BY 4.0")
        assertTrue(ccAsset.needsAttribution())
        assertFalse(ccAsset.copy(attribution = "Autor").needsAttribution())
    }
}
