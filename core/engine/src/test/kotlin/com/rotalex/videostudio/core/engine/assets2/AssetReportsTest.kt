package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AssetReportsTest {
    private fun setup(): Triple<AssetCatalog, Map<LicenseId, LicenseRecord>, UsageGraph> {
        val catalog = AssetCatalog()
        catalog.add(
            Fixtures.asset(
                id = "a1",
                tags = setOf("drone"),
                description = "Atardecer",
                licenseId = LicenseId("lic-1"),
                projectIds = setOf("proj-1"),
            ),
        )
        catalog.add(Fixtures.asset(id = "a2", name = "copia.mp4", hashSeed = 1))
        catalog.add(
            Fixtures.asset(
                id = "a3",
                name = "q.mp4",
                hashSeed = 3,
                status = AssetStatus.QUARANTINED,
            ),
        )
        val licenses = mapOf(LicenseId("lic-1") to Fixtures.license())
        return Triple(catalog, licenses, UsageGraph.fromCatalog(catalog))
    }

    @Test
    fun `health report scores and findings`() {
        val (catalog, licenses, graph) = setup()
        val report =
            CatalogHealth.report(
                "acc-1",
                catalog,
                licenses,
                graph,
                Fixtures.NOW,
            )
        assertEquals(3, report.assetCount)
        assertTrue(report.overallScore in 0..100)
        assertTrue(report.grade in setOf("A", "B", "C", "D", "F"))
        val licensing = report.dimensions.first { it.name == "licensing" }
        assertEquals(33, licensing.score)
        assertTrue(report.findings.any { it.contains("without a known license") })
        assertTrue(report.findings.any { it.contains("quarantine") })
        val markdown = report.toMarkdown()
        assertTrue(markdown.contains("# Catalog health"))
        assertTrue(markdown.contains("| licensing |"))
        val json = report.toJson()
        assertEquals("acc-1", json["accountId"])
        assertTrue(MiniJson.write(json).contains("overallScore"))
    }

    @Test
    fun `health report empty catalog`() {
        val report =
            CatalogHealth.report(
                "acc-1",
                AssetCatalog(),
                emptyMap(),
                UsageGraph(),
                Fixtures.NOW,
            )
        assertEquals(0, report.assetCount)
        assertEquals(100, report.overallScore)
    }

    @Test
    fun `license risk report`() {
        val (catalog, licenses, _) = setup()
        val report = LicenseRisk.report(catalog.all(), licenses, Fixtures.NOW)
        assertEquals(3, report.totalAssets)
        assertEquals(2, report.unlicensed)
        assertEquals(1, report.attributionRequired)
        assertEquals(2, report.commercialBlockers)
        assertEquals(1, report.byFamily[LicenseFamily.CREATIVE_COMMONS])
        assertTrue(report.toMarkdown().contains("License risk"))

        val ncLicenses =
            mapOf(
                LicenseId("lic-1") to Fixtures.license(templateId = "cc-by-nc-4.0"),
            )
        val ncReport = LicenseRisk.report(catalog.all(), ncLicenses, Fixtures.NOW)
        assertEquals(1, ncReport.nonCommercialOnly)
    }

    @Test
    fun `storage and duplicate reports`() {
        val (catalog, _, _) = setup()
        val storage =
            StorageReports.report(
                accountId = "acc-1",
                catalog = catalog,
                placements = emptyMap(),
                quota = StorageQuota("acc-1", 1_000_000_000),
                nowMs = Fixtures.NOW,
            )
        assertEquals(3, storage.usage.assetCount)
        assertTrue(storage.quotaUsedRatio!! > 0.0)
        assertTrue(storage.toMarkdown().contains("# Storage"))

        val duplicates = DuplicateReports.report(catalog)
        assertEquals(1, duplicates.groups.size)
        assertEquals(50_000_000L, duplicates.totalWastedBytes)
        assertTrue(duplicates.toMarkdown().contains("reclaimable"))
    }
}
