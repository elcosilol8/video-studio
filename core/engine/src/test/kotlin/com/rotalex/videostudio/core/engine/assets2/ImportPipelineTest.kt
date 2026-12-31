package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImportPipelineTest {
    @Test
    fun `magic sniffing common formats`() {
        assertEquals("image/png", MagicSniffer.sniff(Fixtures.pngHeader()).toString())
        assertEquals("image/jpeg", MagicSniffer.sniff(Fixtures.jpegHeader()).toString())
        assertEquals("video/mp4", MagicSniffer.sniff(Fixtures.mp4Header()).toString())
        assertEquals(
            "video/quicktime",
            MagicSniffer.sniff(Fixtures.mp4Header("qt  ")).toString(),
        )
        assertEquals(
            "audio/mp4",
            MagicSniffer.sniff(Fixtures.mp4Header("M4A ")).toString(),
        )
        assertEquals(
            "image/avif",
            MagicSniffer.sniff(Fixtures.mp4Header("avif")).toString(),
        )
        val webp = ByteArray(16)
        "RIFF".toByteArray().copyInto(webp, 0)
        "WEBP".toByteArray().copyInto(webp, 8)
        assertEquals("image/webp", MagicSniffer.sniff(webp).toString())
        val wav = ByteArray(16)
        "RIFF".toByteArray().copyInto(wav, 0)
        "WAVE".toByteArray().copyInto(wav, 8)
        assertEquals("audio/wav", MagicSniffer.sniff(wav).toString())
        assertEquals(
            "audio/flac",
            MagicSniffer.sniff("fLaC".toByteArray() + ByteArray(8)).toString(),
        )
        assertEquals(
            "font/woff2",
            MagicSniffer.sniff("wOF2".toByteArray() + ByteArray(8)).toString(),
        )
        assertEquals(
            "application/pdf",
            MagicSniffer.sniff("%PDF-1.7".toByteArray()).toString(),
        )
        assertNull(MagicSniffer.sniff(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)))
    }

    @Test
    fun `magic sniffing text formats`() {
        assertEquals(
            "image/svg+xml",
            MagicSniffer.sniff("<svg xmlns='x'></svg>".toByteArray()).toString(),
        )
        assertEquals(
            "text/vtt",
            MagicSniffer
                .sniff("WEBVTT\n\n00:00.000 --> 00:01.000\nhola".toByteArray())
                .toString(),
        )
        assertEquals(
            "application/x-subrip",
            MagicSniffer
                .sniff("1\n00:00:01,000 --> 00:00:02,000\nhola".toByteArray())
                .toString(),
        )
        assertEquals(
            "application/json",
            MagicSniffer.sniff("{\"a\":1}".toByteArray()).toString(),
        )
    }

    @Test
    fun `mime mismatch detection with equivalents`() {
        assertTrue(
            MagicSniffer.isMismatch(
                MimeType.parse("image/png")!!,
                MimeType.parse("video/mp4")!!,
            ),
        )
        assertFalse(
            MagicSniffer.isMismatch(
                MimeType.parse("audio/x-wav")!!,
                MimeType.parse("audio/wav")!!,
            ),
        )
        assertFalse(MagicSniffer.isMismatch(MimeType.parse("image/png")!!, null))
    }

    @Test
    fun `file name sanitization`() {
        assertEquals("clip.mp4", FileNameSanitizer.sanitize("clip.mp4"))
        assertEquals("clip.mp4", FileNameSanitizer.sanitize("/home/user/clip.mp4"))
        assertEquals("clip.mp4", FileNameSanitizer.sanitize("..\\..\\clip.mp4"))
        assertEquals("mi video final.mp4", FileNameSanitizer.sanitize("mi  video: final?.mp4"))
        assertEquals("_con.mp4", FileNameSanitizer.sanitize("con.mp4"))
        assertEquals("asset", FileNameSanitizer.sanitize("..."))
        val long = FileNameSanitizer.sanitize("a".repeat(300) + ".mp4", maxLength = 50)
        assertTrue(long.length <= 50)
        assertTrue(long.endsWith(".mp4"))
        assertTrue(FileNameSanitizer.isSafe("clip final.mp4"))
        assertFalse(FileNameSanitizer.isSafe("a/b.mp4"))
        assertFalse(FileNameSanitizer.isSafe(".hidden"))
        assertTrue(FileNameSanitizer.problems("con.mp4").isNotEmpty())
    }

    @Test
    fun `path traversal detection`() {
        assertTrue(FileNameSanitizer.isPathTraversal("../etc/passwd"))
        assertTrue(FileNameSanitizer.isPathTraversal("a/../../b"))
        assertTrue(FileNameSanitizer.isPathTraversal("/absolute/path"))
        assertTrue(FileNameSanitizer.isPathTraversal("C:\\windows\\system32"))
        assertFalse(FileNameSanitizer.isPathTraversal("videos/clip.mp4"))
        assertFalse(FileNameSanitizer.isPathTraversal("a/b/../c.mp4"))
    }

    private fun candidate(
        name: String = "clip.mp4",
        sizeBytes: Long = 10_000_000,
        declared: String? = "video/mp4",
        header: ByteArray = Fixtures.mp4Header(),
        hash: ContentHash? = Fixtures.hash(1),
        probe: MediaProbe? = Fixtures.videoProbe(sizeBytes = 10_000_000),
        licenseId: LicenseId? = LicenseId("lic-1"),
    ) = ImportCandidate(
        fileName = name,
        sizeBytes = sizeBytes,
        declaredMime = declared?.let { MimeType.parse(it) },
        headerBytes = header,
        hash = hash,
        probe = probe,
        licenseId = licenseId,
    )

    @Test
    fun `valid import is accepted`() {
        val verdict = ImportValidator.validate(candidate(), scanClean = true)
        assertEquals(ImportDecision.ACCEPT, verdict.decision)
        assertEquals(MediaKind.VIDEO, verdict.detectedKind)
        assertEquals("clip.mp4", verdict.sanitizedName)
        assertNull(verdict.duplicateOf)
    }

    @Test
    fun `empty and oversized files are rejected`() {
        val empty = ImportValidator.validate(candidate(sizeBytes = 0))
        assertEquals(ImportDecision.REJECT, empty.decision)
        val huge =
            ImportValidator.validate(
                candidate(sizeBytes = 100L * 1024 * 1024 * 1024),
            )
        assertEquals(ImportDecision.REJECT, huge.decision)
        assertTrue(huge.allIssues.any { it.code == "import.size.too-large" })
    }

    @Test
    fun `mime mismatch quarantines or rejects by policy`() {
        val lying = candidate(declared = "image/png")
        val verdict = ImportValidator.validate(lying, scanClean = true)
        assertEquals(ImportDecision.QUARANTINE, verdict.decision)
        assertTrue(verdict.allIssues.any { it.code == "import.mime.mismatch" })
        val strict =
            ImportValidator.validate(
                lying,
                ImportLimits(rejectMimeMismatch = true),
                scanClean = true,
            )
        assertEquals(ImportDecision.REJECT, strict.decision)
    }

    @Test
    fun `missing probe hash and license handling`() {
        val noProbe = ImportValidator.validate(candidate(probe = null), scanClean = true)
        assertEquals(ImportDecision.QUARANTINE, noProbe.decision)
        val noHash = ImportValidator.validate(candidate(hash = null), scanClean = true)
        assertEquals(ImportDecision.QUARANTINE, noHash.decision)
        val noLicense =
            ImportValidator.validate(
                candidate(licenseId = null),
                scanClean = true,
            )
        assertEquals(ImportDecision.ACCEPT, noLicense.decision)
        assertTrue(noLicense.allIssues.any { it.code == "import.license.missing" })
        val strictLicense =
            ImportValidator.validate(
                candidate(licenseId = null),
                ImportLimits(requireLicense = true),
                scanClean = true,
            )
        assertEquals(ImportDecision.QUARANTINE, strictLicense.decision)
    }

    @Test
    fun `duplicate and scan verdicts`() {
        val existing = mapOf(Fixtures.hash(1) to AssetId("existing-1"))
        val verdict =
            ImportValidator.validate(
                candidate(),
                existingHashes = existing,
                scanClean = true,
            )
        assertEquals(AssetId("existing-1"), verdict.duplicateOf)
        assertEquals(ImportDecision.ACCEPT, verdict.decision)
        val infected = ImportValidator.validate(candidate(), scanClean = false)
        assertEquals(ImportDecision.REJECT, infected.decision)
    }

    @Test
    fun `duration and pixel limits`() {
        val longProbe = Fixtures.videoProbe(durationMs = 20L * 60 * 60 * 1000)
        val verdict = ImportValidator.validate(candidate(probe = longProbe))
        assertEquals(ImportDecision.REJECT, verdict.decision)
        assertTrue(verdict.allIssues.any { it.code == "import.duration" })
    }

    @Test
    fun `batch planning dedup names and quota`() {
        val candidates =
            listOf(
                candidate(name = "clip.mp4", hash = Fixtures.hash(1)),
                candidate(name = "clip.mp4", hash = Fixtures.hash(2)),
                candidate(name = "copia.mp4", hash = Fixtures.hash(1)),
                candidate(name = "vacio.mp4", sizeBytes = 0, hash = Fixtures.hash(3)),
            )
        val plan = BatchImportPlanner.plan(candidates)
        assertEquals(2, plan.accepted.size)
        assertEquals(1, plan.quarantined.size)
        assertEquals(1, plan.rejected.size)
        assertEquals("clip.mp4", plan.items[0].finalName)
        assertEquals("clip (2).mp4", plan.items[1].finalName)
        assertEquals(0, plan.items[2].duplicateWithinBatchOf)
        assertTrue(plan.summaryLine().contains("4 files"))

        val quotaPlan =
            BatchImportPlanner.plan(
                candidates.take(2),
                quotaRemainingBytes = 15_000_000,
            )
        assertEquals(1, quotaPlan.accepted.size)
        assertEquals(1, quotaPlan.rejected.size)
    }

    @Test
    fun `csv manifest parsing`() {
        val csv =
            """
            file,tags,license,collection,description
            playa.mp4,"drone;playa",cc-by-4.0,B-roll,"Atardecer, en la costa"
            foto.jpg,retrato,,Fotos,
            """.trimIndent()
        val result = ImportManifest.parseCsv(csv)
        assertTrue(result.isOk, "parse failed: ${result.errorOrNull()}")
        val rows = result.getOrNull()!!
        assertEquals(2, rows.size)
        assertEquals(setOf("drone", "playa"), rows[0].tags)
        assertEquals("cc-by-4.0", rows[0].licenseTemplateId)
        assertEquals("B-roll", rows[0].collectionName)
        assertEquals("Atardecer, en la costa", rows[0].description)
        assertNull(rows[1].licenseTemplateId)
        assertTrue(ImportManifest.parseCsv("").isErr)
        assertTrue(ImportManifest.parseCsv("tags\ndrone").isErr)
        assertEquals(
            listOf("a", "b\"c", "d"),
            ImportManifest.splitCsvLine("a,\"b\"\"c\",d"),
        )
        assertNotNull(rows.first())
    }
}
