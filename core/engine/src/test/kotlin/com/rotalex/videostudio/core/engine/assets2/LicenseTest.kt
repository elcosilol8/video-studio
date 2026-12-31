package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LicenseTest {
    private fun context(
        commercial: Boolean = true,
        modified: Boolean = true,
        attributionProvided: Boolean = true,
        atMs: Long = Fixtures.NOW,
    ) = UsageContext(
        commercial = commercial,
        modified = modified,
        attributionProvided = attributionProvided,
        atMs = atMs,
    )

    @Test
    fun `catalog templates and spdx lookup`() {
        assertNotNull(LicenseCatalog.byId(LicenseId("cc-by-4.0")))
        assertEquals("cc-by-4.0", LicenseCatalog.bySpdx("CC-BY-4.0")?.id?.value)
        assertEquals("mit", LicenseCatalog.bySpdx("mit")?.id?.value)
        assertNull(LicenseCatalog.bySpdx("NOPE-1.0"))
        val cc0 = LicenseCatalog.byId(LicenseId("cc0-1.0"))!!
        assertFalse(cc0.attributionRequired)
        assertTrue(cc0.commercialUse)
        val nc = LicenseCatalog.byId(LicenseId("cc-by-nc-4.0"))!!
        assertFalse(nc.commercialUse)
        val nd = LicenseCatalog.byId(LicenseId("cc-by-nd-4.0"))!!
        assertTrue(nd.noDerivatives)
        assertFalse(nd.modificationAllowed)
        assertTrue(LicenseCatalog.templates.size >= 25)
        for (template in LicenseCatalog.templates) {
            assertFalse(template.validate().hasErrors, "template ${template.id} invalid")
        }
    }

    @Test
    fun `instantiate template with grant details`() {
        val result =
            LicenseCatalog.instantiate(
                templateId = "stock-rf-standard",
                newId = LicenseId("lic-stock-1"),
                licensor = "StockCo",
                maxAudience = 500_000,
                expiresAtMs = Fixtures.NOW + 365 * Fixtures.DAY,
            )
        assertTrue(result.isOk)
        val license = result.getOrNull()!!
        assertEquals("StockCo", license.attributionName)
        assertEquals(500_000L, license.maxAudience)
        assertFalse(license.isExpired(Fixtures.NOW))
        assertTrue(license.isExpired(Fixtures.NOW + 366 * Fixtures.DAY))
        assertEquals(365, license.daysUntilExpiry(Fixtures.NOW))
        assertTrue(
            LicenseCatalog.instantiate("nope", LicenseId("x")).isErr,
        )
    }

    @Test
    fun `detect creative commons from free text`() {
        assertEquals("cc-by-4.0", LicenseCatalog.detectCreativeCommons("CC BY 4.0"))
        assertEquals(
            "cc-by-nc-sa-4.0",
            LicenseCatalog.detectCreativeCommons("Licensed under CC BY-NC-SA"),
        )
        assertEquals("cc-by-nd-4.0", LicenseCatalog.detectCreativeCommons("cc-by-nd 3.0"))
        assertEquals("cc0-1.0", LicenseCatalog.detectCreativeCommons("CC0 public domain"))
        assertNull(LicenseCatalog.detectCreativeCommons("all rights reserved"))
    }

    @Test
    fun `compliance happy path with obligations`() {
        val asset = Fixtures.asset(licenseId = LicenseId("lic-1"))
        val license = Fixtures.license()
        val verdict = ComplianceChecker.check(asset, license, context())
        assertTrue(verdict.allowed, "findings: ${verdict.findings}")
        assertTrue(verdict.obligations.any { it.contains("Ana Perez") })
    }

    @Test
    fun `compliance blocks noncommercial and derivatives`() {
        val asset = Fixtures.asset(licenseId = LicenseId("lic-1"))
        val nc = Fixtures.license(templateId = "cc-by-nc-4.0")
        val verdict = ComplianceChecker.check(asset, nc, context(commercial = true))
        assertFalse(verdict.allowed)
        assertTrue(verdict.blockers.any { it.code == "license.noncommercial" })
        assertTrue(
            ComplianceChecker.check(asset, nc, context(commercial = false)).allowed,
        )
        val nd = Fixtures.license(templateId = "cc-by-nd-4.0")
        val ndVerdict = ComplianceChecker.check(asset, nd, context(modified = true))
        assertFalse(ndVerdict.allowed)
        assertTrue(
            ComplianceChecker.check(asset, nd, context(modified = false)).allowed,
        )
    }

    @Test
    fun `compliance missing and unknown license`() {
        val asset = Fixtures.asset()
        val missing = ComplianceChecker.check(asset, null, context())
        assertFalse(missing.allowed)
        assertEquals("license.missing", missing.blockers.first().code)
        val unknown = Fixtures.license(templateId = "unknown")
        assertFalse(ComplianceChecker.check(asset, unknown, context()).allowed)
    }

    @Test
    fun `compliance expiry territory medium and limits`() {
        val asset = Fixtures.asset(licenseId = LicenseId("lic-1"))
        val base =
            Fixtures.license(templateId = "stock-rm").copy(
                territories = setOf("AR", "UY"),
                allowedMedia = setOf("online"),
                expiresAtMs = Fixtures.NOW + 10 * Fixtures.DAY,
                maxUses = 2,
                maxAudience = 100_000,
                maxSeats = 3,
            )
        val okContext =
            context().copy(
                territory = "AR",
                medium = "online",
                audienceSize = 50_000,
                seatCount = 2,
                useIndex = 1,
            )
        val okVerdict = ComplianceChecker.check(asset, base, okContext)
        assertTrue(okVerdict.allowed, "findings: ${okVerdict.findings}")
        assertTrue(okVerdict.warnings.any { it.code == "license.expiring" })

        val badTerritory =
            ComplianceChecker.check(
                asset,
                base,
                okContext.copy(territory = "BR"),
            )
        assertFalse(badTerritory.allowed)
        assertTrue(badTerritory.blockers.any { it.code == "license.territory" })

        val badMedium =
            ComplianceChecker.check(
                asset,
                base,
                okContext.copy(medium = "broadcast"),
            )
        assertFalse(badMedium.allowed)

        val expired =
            ComplianceChecker.check(
                asset,
                base,
                okContext.copy(atMs = Fixtures.NOW + 11 * Fixtures.DAY),
            )
        assertFalse(expired.allowed)
        assertTrue(expired.blockers.any { it.code == "license.expired" })

        val tooManyUses =
            ComplianceChecker.check(
                asset,
                base,
                okContext.copy(useIndex = 3),
            )
        assertFalse(tooManyUses.allowed)
        val lastUse = ComplianceChecker.check(asset, base, okContext.copy(useIndex = 2))
        assertTrue(lastUse.allowed)
        assertTrue(lastUse.warnings.any { it.code == "license.last-use" })

        val audience =
            ComplianceChecker.check(
                asset,
                base,
                okContext.copy(audienceSize = 200_000),
            )
        assertFalse(audience.allowed)
        val seats = ComplianceChecker.check(asset, base, okContext.copy(seatCount = 9))
        assertFalse(seats.allowed)
    }

    @Test
    fun `compliance standalone and resale for stock`() {
        val asset = Fixtures.asset(licenseId = LicenseId("lic-1"))
        val stock = Fixtures.license(templateId = "stock-rf-standard")
        val standalone =
            ComplianceChecker.check(
                asset,
                stock,
                context().copy(standalone = true),
            )
        assertFalse(standalone.allowed)
        val resale = ComplianceChecker.check(asset, stock, context().copy(resale = true))
        assertFalse(resale.allowed)
        assertTrue(ComplianceChecker.check(asset, stock, context()).allowed)
    }

    @Test
    fun `check all detects sharealike conflicts`() {
        val assetA = Fixtures.asset(id = "a1", hashSeed = 1, licenseId = LicenseId("lic-a"))
        val assetB =
            Fixtures.asset(
                id = "a2",
                name = "b.mp4",
                hashSeed = 2,
                licenseId = LicenseId("lic-b"),
            )
        val licenses =
            mapOf(
                LicenseId("lic-a") to Fixtures.license(id = "lic-a", templateId = "cc-by-sa-4.0"),
                LicenseId("lic-b") to Fixtures.license(id = "lic-b", templateId = "gpl-3.0"),
            )
        val verdict = ComplianceChecker.checkAll(listOf(assetA, assetB), licenses, context())
        assertFalse(verdict.allowed)
        assertTrue(verdict.blockers.any { it.code == "license.sharealike.conflict" })

        val single = ComplianceChecker.checkAll(listOf(assetA), licenses, context())
        assertTrue(single.allowed)
        assertTrue(single.obligations.any { it.contains("Share alike") })
    }

    @Test
    fun `attribution formats and credits block`() {
        val asset = Fixtures.asset(name = "atardecer.mp4", licenseId = LicenseId("lic-1"))
        val license = Fixtures.license()
        assertEquals(
            "\"atardecer\" by Ana Perez (CC-BY-4.0)",
            Attribution.creditLine(asset, license),
        )
        val markdown = Attribution.creditLineMarkdown(asset, license)
        assertTrue(markdown.contains("[atardecer](https://example.org/asset)"))
        val html = Attribution.creditLineHtml(asset, license)
        assertTrue(html.contains("<a href="))
        val tasl = Attribution.tasl(asset, license)
        assertEquals("Ana Perez", tasl["author"])
        assertEquals("CC-BY-4.0", tasl["license"])

        val cc0Asset =
            Fixtures.asset(
                id = "a2",
                name = "libre.mp4",
                hashSeed = 2,
                licenseId = LicenseId("lic-2"),
            )
        val licenses =
            mapOf(
                LicenseId("lic-1") to license,
                LicenseId("lic-2") to Fixtures.license(id = "lic-2", templateId = "cc0-1.0"),
            )
        val credits = Attribution.creditsBlock(listOf(asset, cc0Asset), licenses)
        assertTrue(credits.contains("Ana Perez"))
        assertFalse(credits.contains("libre"))
        assertTrue(Attribution.creditsContain(credits, asset, license))
        assertFalse(Attribution.creditsContain("nothing here", asset, license))
        assertEquals("", Attribution.creditsBlock(listOf(cc0Asset), licenses))
    }

    @Test
    fun `license store usage counting and spend`() {
        val store = LicenseStore()
        val license =
            Fixtures.license(templateId = "stock-rm").copy(
                maxUses = 2,
                priceCents = 4999,
                currency = "USD",
            )
        assertTrue(store.put(license).isOk)
        assertEquals(2, store.remainingUses(license.id))
        assertEquals(1, store.recordUse(license.id).getOrNull())
        assertEquals(2, store.recordUse(license.id).getOrNull())
        assertTrue(store.recordUse(license.id).isErr)
        assertEquals(0, store.remainingUses(license.id))
        assertEquals(4999L, store.spendByCurrency()["USD"])
        assertTrue(store.recordUse(LicenseId("missing")).isErr)
        val invalid = license.copy(id = LicenseId("bad"), maxUses = 0)
        assertTrue(store.put(invalid).isErr)
    }

    @Test
    fun `expiring licenses and unlicensed assets`() {
        val soon =
            Fixtures.license(id = "lic-soon").copy(
                expiresAtMs = Fixtures.NOW + 5 * Fixtures.DAY,
            )
        val later =
            Fixtures.license(id = "lic-later").copy(
                expiresAtMs = Fixtures.NOW + 300 * Fixtures.DAY,
            )
        val perpetual = Fixtures.license(id = "lic-forever")
        val expiring =
            ComplianceChecker.expiringLicenses(
                listOf(later, soon, perpetual),
                Fixtures.NOW,
                withinDays = 90,
            )
        assertEquals(1, expiring.size)
        assertEquals(5L, expiring.first().second)

        val assets =
            listOf(
                Fixtures.asset(id = "a1", licenseId = LicenseId("lic-soon")),
                Fixtures.asset(id = "a2", name = "b.mp4", hashSeed = 2),
            )
        val unlicensed =
            ComplianceChecker.unlicensedAssets(
                assets,
                mapOf(LicenseId("lic-soon") to soon),
            )
        assertEquals(listOf("a2"), unlicensed.map { it.id.value })
    }

    @Test
    fun `license validation catches contradictions`() {
        val bad =
            Fixtures.license().copy(
                noDerivatives = true,
                modificationAllowed = true,
                territories = setOf("AR"),
                excludedTerritories = setOf("ar"),
            )
        val report = bad.validate()
        assertTrue(report.codes().contains("license.contradiction"))
        assertTrue(report.codes().contains("license.territory.overlap"))
        val badCode = Fixtures.license().copy(territories = setOf("ARG"))
        assertTrue(badCode.validate().codes().contains("license.territory"))
    }
}
