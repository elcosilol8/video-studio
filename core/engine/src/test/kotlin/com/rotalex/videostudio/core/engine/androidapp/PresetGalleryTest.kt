package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PresetGalleryTest {
    private fun preset(
        id: String,
        family: String = "kinetic",
        popularity: Int = 0,
        requiredPlan: PlanTier = PlanTier.FREE,
        tags: List<String> = emptyList(),
    ): PresetSummary =
        PresetSummary(
            id = id,
            name = "Preset $id",
            family = family,
            tags = tags,
            popularity = popularity,
            requiredPlan = requiredPlan,
            addedAtMs = Fixtures.NOW,
        )

    private val catalogue =
        PresetCatalogue(
            presets =
                listOf(
                    preset("p1", popularity = 10, tags = listOf("title")),
                    preset("p2", popularity = 50),
                    preset("p3", family = "data", popularity = 30, requiredPlan = PlanTier.PRO),
                    preset("p4", family = "data", popularity = 5),
                ),
        )

    @Test
    fun `families sections and sorting`() {
        assertEquals(listOf("data", "kinetic"), catalogue.families)
        val sections = catalogue.sections()
        assertEquals(listOf("p2", "p1"), sections["kinetic"]!!.map { it.id })
        assertEquals(
            listOf("p2", "p3", "p1", "p4"),
            catalogue.search("").map { it.id },
        )
        assertEquals(
            listOf("p1"),
            catalogue.search("title").map { it.id },
        )
    }

    @Test
    fun `plan gating in search and application`() {
        val available =
            catalogue.search(
                "",
                plan = PlanTier.FREE,
                onlyAvailable = true,
            )
        assertFalse(available.any { it.id == "p3" })
        val proPreset = catalogue.byId("p3")!!
        assertTrue(
            planPresetApplication(proPreset, Fixtures.video(), PlanTier.FREE, 0).isErr,
        )
        assertTrue(
            planPresetApplication(proPreset, Fixtures.video(), PlanTier.PRO, 0).isOk,
        )
    }

    @Test
    fun `favourites and recents`() {
        var updated = catalogue.toggleFavourite("p1")
        assertEquals(listOf("p1"), updated.favourites().map { it.id })
        updated = updated.toggleFavourite("p1")
        assertTrue(updated.favourites().isEmpty())

        updated = updated.recordUse("p2").recordUse("p1").recordUse("p2")
        assertEquals(listOf("p2", "p1"), updated.recents().map { it.id })
    }

    @Test
    fun `application validates aspect and insert point`() {
        val vertical = preset("p1")
        val landscapeVideo = Fixtures.video(widthPx = 1920, heightPx = 1080)
        assertTrue(
            planPresetApplication(vertical, landscapeVideo, PlanTier.PRO, 0).isErr,
        )
        assertTrue(
            planPresetApplication(vertical, Fixtures.video(), PlanTier.PRO, 999_999).isErr,
        )
        val application =
            planPresetApplication(
                vertical,
                Fixtures.video(),
                PlanTier.PRO,
                insertAtMs = 1_000,
            ).valueOrNull()!!
        assertEquals(1_000, application.insertAtMs)
    }

    @Test
    fun `template clone respects plan quota and title uniqueness`() {
        val template =
            ProjectTemplate(
                id = "t1",
                name = "Podcast clips",
                description = "",
                category = "social",
                videoCount = 3,
            )
        assertEquals(
            "Podcast clips (2)",
            planTemplateClone(
                template,
                PlanTier.FREE,
                quota = null,
                existingTitles = listOf("Podcast clips"),
            ).valueOrNull(),
        )
        val fullQuota =
            QuotaSnapshot(
                PlanTier.FREE,
                projectCount = 3,
                renderMinutesUsed = 0,
                storageUsedBytes = 0,
                memberCount = 1,
                periodEndsAtMs = Fixtures.NOW,
            )
        assertTrue(
            planTemplateClone(template, PlanTier.FREE, fullQuota, emptyList()).isErr,
        )
    }

    @Test
    fun `sample project is local only`() {
        val sample = sampleProject(Fixtures.accountId, Fixtures.NOW)
        assertEquals(EntitySyncState.LOCAL_ONLY, sample.syncState)
        assertTrue(sample.tags.contains("sample"))
    }
}
