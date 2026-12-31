package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VersionsTemplatesTest {
    private val now = TestFixtures.NOW

    private fun worldWithVideo(): Triple<TestFixtures.World, Account, CatalogVideo> {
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
                initialMetadata = mapOf("title" to "Hola", "color" to "#FFC300"),
                nowEpochSec = now,
            )
        return Triple(world, created.account, video)
    }

    @Test
    fun `version graph branches and history`() {
        val (world, account, video) = worldWithVideo()
        val ownerId = account.ownerUserId
        val v2 =
            world.catalogService.addVersion(
                account.id,
                ownerId,
                video.id,
                mapOf("title" to "Hola 2", "color" to "#FFC300"),
                "retitle",
                nowEpochSec = now + 10,
            )
        val branch =
            world.catalogService.addVersion(
                account.id,
                ownerId,
                video.id,
                mapOf("title" to "Hola alt", "color" to "#4CC9F0"),
                "alt color",
                branch = "experimento",
                parentVersionId = video.currentVersionId,
                nowEpochSec = now + 20,
            )
        assertEquals(2, v2.number)
        assertEquals(3, branch.number)
        val graph = world.catalog.versionGraph(video.id)
        assertEquals(setOf("main", "experimento"), graph.branches())
        assertEquals(2, graph.history(branch.id).size)
        assertTrue(graph.isAncestor(video.currentVersionId!!, branch.id))
        val common = graph.commonAncestor(v2.id, branch.id)
        assertEquals(video.currentVersionId, common!!.id)
        assertTrue(graph.integrityProblems().isEmpty())
    }

    @Test
    fun `identical metadata does not create duplicate version`() {
        val (world, account, video) = worldWithVideo()
        val again =
            world.catalogService.addVersion(
                account.id,
                account.ownerUserId,
                video.id,
                mapOf("title" to "Hola", "color" to "#FFC300"),
                "same",
                nowEpochSec = now + 10,
            )
        assertEquals(1, again.number)
        assertEquals(1, world.catalog.versionsOf(video.id).size)
    }

    @Test
    fun `metadata diff and three way merge`() {
        val base = mapOf("a" to "1", "b" to "2", "c" to "3")
        val ours = mapOf("a" to "10", "b" to "2", "d" to "4")
        val theirs = mapOf("a" to "1", "b" to "20", "c" to "3")
        val diff = MetadataDiffer.diff(base, ours)
        assertEquals(mapOf("d" to "4"), diff.added)
        assertEquals(mapOf("c" to "3"), diff.removed)
        assertEquals("1" to "10", diff.changed["a"])
        val merged = MetadataDiffer.merge(base, ours, theirs)
        assertTrue(merged.isClean)
        assertEquals("10", merged.merged["a"])
        assertEquals("20", merged.merged["b"])
        val conflict =
            MetadataDiffer.merge(
                base,
                base + ("a" to "x"),
                base + ("a" to "y"),
            )
        assertFalse(conflict.isClean)
        assertEquals("a", conflict.conflicts[0].key)
    }

    @Test
    fun `rollback creates new version with old metadata`() {
        val (world, account, video) = worldWithVideo()
        world.catalogService.addVersion(
            account.id,
            account.ownerUserId,
            video.id,
            mapOf("title" to "Nuevo"),
            "change",
            nowEpochSec = now + 10,
        )
        val rolled =
            world.catalogService.rollbackToVersion(
                account.id,
                account.ownerUserId,
                video.id,
                video.currentVersionId!!,
                now + 20,
            )
        assertEquals(3, rolled.number)
        assertEquals("Hola", rolled.metadata["title"])
    }

    @Test
    fun `version retention keeps tagged and heads`() {
        val (world, account, video) = worldWithVideo()
        var parent = video.currentVersionId
        repeat(5) { index ->
            val version =
                world.catalogService.addVersion(
                    account.id,
                    account.ownerUserId,
                    video.id,
                    mapOf("title" to "V$index"),
                    "change $index",
                    parentVersionId = parent,
                    nowEpochSec = now + index,
                )
            parent = version.id
        }
        val versions = world.catalog.versionsOf(video.id)
        val prunable =
            VersionRetention.prunable(
                versions,
                keepRecent = 2,
                nowEpochSec = now + 200 * 86_400L,
            )
        assertTrue(prunable.isNotEmpty())
        assertFalse(prunable.any { it.number >= 5 })
    }

    @Test
    fun `parameter schema binding validation and defaults`() {
        val schema = ParameterSchema(CommonParameters.standardSet())
        val bound = schema.bind(mapOf("title" to "Mi título"))
        assertTrue(bound.isValid, bound.problems.toString())
        assertEquals("#FFC300", bound.values["accentColor"])
        assertEquals("9:16", bound.values["aspectRatio"])
        val missing = schema.bind(emptyMap())
        assertFalse(missing.isValid)
        assertTrue(missing.problems.containsKey("title"))
        val badColor =
            schema.bind(
                mapOf("title" to "X", "accentColor" to "amarillo"),
            )
        assertTrue(badColor.problems.containsKey("accentColor"))
        val unknown = schema.bind(mapOf("title" to "X", "nope" to "1"))
        assertEquals(setOf("nope"), unknown.unknownKeys)
    }

    @Test
    fun `parameter types validate`() {
        val percent =
            TemplateParameter(
                "opacity",
                "Opacity",
                ParameterType.PERCENT,
                defaultValue = "80",
            )
        assertNull(percent.validateValue("50"))
        assertNotNull(percent.validateValue("150"))
        assertNotNull(percent.validateValue("abc"))
        val enumParam =
            TemplateParameter(
                "style",
                "Style",
                ParameterType.ENUM,
                enumOptions = listOf("a", "b"),
                defaultValue = "a",
            )
        assertNotNull(enumParam.validateValue("c"))
        val date = TemplateParameter("date", "Date", ParameterType.DATE)
        assertNull(date.validateValue("2026-12-30"))
        assertNotNull(date.validateValue("30/12/2026"))
    }

    @Test
    fun `schema migration renames and drops`() {
        val oldSchema =
            ParameterSchema(
                listOf(
                    TemplateParameter("headline", "Headline", ParameterType.TEXT),
                    TemplateParameter("legacy", "Legacy", ParameterType.TEXT),
                ),
            )
        val newSchema =
            ParameterSchema(
                listOf(
                    TemplateParameter(
                        "title",
                        "Title",
                        ParameterType.TEXT,
                        required = true,
                    ),
                    TemplateParameter(
                        "accentColor",
                        "Accent",
                        ParameterType.COLOR,
                        defaultValue = "#FFC300",
                    ),
                ),
            )
        val migrated =
            newSchema.migrate(
                mapOf("headline" to "Hola", "legacy" to "x"),
                renames = mapOf("headline" to "title"),
            )
        assertTrue(migrated.isValid)
        assertEquals("Hola", migrated.values["title"])
        assertFalse(migrated.values.containsKey("legacy"))
        val diff = oldSchema.diffAgainst(newSchema)
        assertTrue(diff.isBreaking)
    }

    @Test
    fun `template creation instantiation and fork`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val (template, version) =
            world.catalogService.createTemplate(
                created.account.id,
                created.owner.id,
                "Hook educativo",
                TemplateCategory.EDUCATION,
                "desc",
                ParameterSchema(CommonParameters.standardSet()),
                "scenes/hook.scene",
                now,
            )
        assertEquals("1.0.0", version.semver())
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Serie",
                nowEpochSec = now,
            )
        val (video, videoVersion) =
            world.catalogService.createVideoFromTemplate(
                created.account.id,
                created.owner.id,
                project.id,
                template.id,
                mapOf("title" to "Dejá de procrastinar"),
                now,
            )
        assertEquals("Dejá de procrastinar", video.title)
        assertEquals(template.id, video.templateId)
        assertEquals("#FFC300", videoVersion.metadata["accentColor"])
        assertEquals(
            1,
            world.catalog.templateOrThrow(template.id).useCount,
        )
        val fork =
            TemplateInstantiation.fork(
                world.ids,
                template.copy(visibility = TemplateVisibility.PUBLIC),
                "acc_other",
                "usr_other",
                now,
                emptySet(),
            )
        assertEquals(template.id, fork.forkedFromTemplateId)
        assertEquals(TemplateStatus.DRAFT, fork.status)
    }

    @Test
    fun `template version bump follows schema diff`() {
        val ids = IdFactory(41L)
        val schemaV1 = ParameterSchema(CommonParameters.standardSet())
        val version =
            TemplateVersion(
                id = ids.next(IdKind.TEMPLATE_VERSION),
                templateId = "tpl_x",
                major = 1,
                minor = 2,
                patch = 3,
                schema = schemaV1,
                sceneGraphRef = "scene",
                createdByUserId = "usr",
                createdAtEpochSec = now,
            )
        val withExtra =
            ParameterSchema(
                CommonParameters.standardSet() +
                    TemplateParameter(
                        "extra",
                        "Extra",
                        ParameterType.TEXT,
                    ),
            )
        assertEquals(
            "1.3.0",
            version.bump(withExtra, "scene", ids, "usr", now).semver(),
        )
        val breaking =
            ParameterSchema(
                CommonParameters.standardSet().drop(1),
            )
        assertEquals(
            "2.0.0",
            version.bump(breaking, "scene", ids, "usr", now).semver(),
        )
        assertEquals(
            "1.2.4",
            version.bump(schemaV1, "scene2", ids, "usr", now).semver(),
        )
    }

    @Test
    fun `starter templates catalog`() {
        assertTrue(StarterTemplates.ALL.size >= 40)
        assertNotNull(StarterTemplates.bySlug("pas-story"))
        assertTrue(
            StarterTemplates.byCategory(TemplateCategory.EDUCATION).isNotEmpty(),
        )
        assertTrue(StarterTemplates.search("podcast").isNotEmpty())
        val world = TestFixtures.World()
        val created = world.createAccount()
        val installed =
            world.catalogService.installStarterTemplates(
                created.account.id,
                created.owner.id,
                now,
            )
        assertEquals(StarterTemplates.ALL.size, installed.size)
        val again =
            world.catalogService.installStarterTemplates(
                created.account.id,
                created.owner.id,
                now,
            )
        assertTrue(again.isEmpty())
    }

    @Test
    fun `template ratings`() {
        val ids = IdFactory(51L)
        val template =
            CatalogTemplate(
                id = ids.next(IdKind.TEMPLATE),
                accountId = "acc_test",
                name = "T",
                slug = "t-template",
                ownerUserId = "usr",
                createdAtEpochSec = now,
                updatedAtEpochSec = now,
            )
        assertNull(template.averageRating())
        val rated = template.recordRating(5, now).recordRating(3, now)
        assertEquals(4.0, rated.averageRating()!!, 0.001)
        assertThrows(IllegalArgumentException::class.java) {
            template.recordRating(6, now)
        }
    }
}
