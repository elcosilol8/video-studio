package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UsageAndAdaptersTest {
    private fun catalog(): AssetCatalog {
        val catalog = AssetCatalog()
        catalog.add(
            Fixtures.asset(
                id = "root",
                projectIds = setOf("proj-1", "proj-2"),
            ),
        )
        catalog.add(
            Fixtures.asset(
                id = "proxy",
                name = "proxy.mp4",
                hashSeed = 2,
                parentId = AssetId("root"),
                role = AssetRole.PROXY,
                sizeBytes = 5_000_000,
            ),
        )
        catalog.add(
            Fixtures.asset(
                id = "orphan",
                name = "suelto.mp4",
                hashSeed = 3,
                lastAccessedAtMs = Fixtures.NOW - 200 * Fixtures.DAY,
            ),
        )
        return catalog
    }

    @Test
    fun `usage graph from catalog`() {
        val catalog = catalog()
        val graph = UsageGraph.fromCatalog(catalog)
        assertEquals(3, graph.referenceCount)
        assertEquals(
            setOf("proj-1", "proj-2"),
            graph.projectsUsing(AssetId("root")),
        )
        assertTrue(graph.isReferenced(AssetId("root")))
        assertFalse(graph.isReferenced(AssetId("orphan")))
        assertEquals(
            listOf("orphan"),
            graph.orphans(catalog).map { it.id.value },
        )
        assertEquals(AssetId("root"), graph.mostUsed(1).first().first)
        assertEquals(1, graph.removeFrom("proj-1"))
        assertEquals(setOf("proj-2"), graph.projectsUsing(AssetId("root")))
    }

    @Test
    fun `deletion impact analysis`() {
        val catalog = catalog()
        val graph = UsageGraph.fromCatalog(catalog)
        val rootImpact =
            ImpactAnalysis.deletionImpact(
                catalog.get(AssetId("root"))!!,
                catalog,
                graph,
            )
        assertFalse(rootImpact.safeToDelete)
        assertEquals(listOf(AssetId("proxy")), rootImpact.derivedAssets)
        assertEquals(2, rootImpact.projectsAffected.size)
        assertTrue(rootImpact.reasons.isNotEmpty())

        val orphanImpact =
            ImpactAnalysis.deletionImpact(
                catalog.get(AssetId("orphan"))!!,
                catalog,
                graph,
            )
        assertTrue(orphanImpact.safeToDelete)
        assertEquals(
            listOf(AssetId("proxy")),
            ImpactAnalysis.transitiveDependents(AssetId("root"), catalog),
        )
        assertEquals(
            55_000_000L,
            ImpactAnalysis.subtreeBytes(AssetId("root"), catalog),
        )
    }

    @Test
    fun `lineage cycles broken links and topological order`() {
        val catalog = AssetCatalog()
        catalog.add(
            Fixtures.asset(
                id = "a",
                parentId = AssetId("b"),
                role = AssetRole.PROXY,
            ),
        )
        catalog.add(
            Fixtures.asset(
                id = "b",
                name = "b.mp4",
                hashSeed = 2,
                parentId = AssetId("a"),
                role = AssetRole.PROXY,
            ),
        )
        catalog.add(
            Fixtures.asset(
                id = "c",
                name = "c.mp4",
                hashSeed = 3,
                parentId = AssetId("ghost"),
                role = AssetRole.PROXY,
            ),
        )
        val cycles = ImpactAnalysis.findLineageCycles(catalog)
        assertEquals(1, cycles.size)
        assertEquals(setOf("a", "b"), cycles.first().map { it.value }.toSet())
        assertEquals(
            listOf("c"),
            ImpactAnalysis.brokenLineage(catalog).map { it.id.value },
        )
        assertTrue(ImpactAnalysis.topologicalOrder(catalog.all()).isErr)

        val healthy = catalog()
        val ordered = ImpactAnalysis.topologicalOrder(healthy.all())
        assertTrue(ordered.isOk)
        val ids = ordered.getOrNull()!!.map { it.id.value }
        assertTrue(ids.indexOf("root") < ids.indexOf("proxy"))
    }

    @Test
    fun `project accounting`() {
        val catalog = catalog()
        val graph = UsageGraph.fromCatalog(catalog)
        val usage = ProjectAccounting.usageByProject(catalog, graph)
        assertEquals(2, usage.size)
        assertTrue(usage.all { it.assetCount == 1 })
        val shared = ProjectAccounting.sharedAssets(catalog)
        assertEquals(1, shared.size)
        assertEquals(2, shared.first().second)
    }

    @Test
    fun `storage keys`() {
        val hash = Fixtures.hash(1)
        val key = StorageKeys.originalKey("acc-1", hash, "MP4")
        assertTrue(key.startsWith("accounts/acc-1/originals/"))
        assertTrue(key.endsWith(".mp4"))
        assertEquals(hash, StorageKeys.hashFromOriginalKey(key))
        assertNull(StorageKeys.hashFromOriginalKey("random/key"))
        val variant =
            PlannedVariant(
                id = "web-r0",
                kind = VariantKind.TRANSCODE,
                role = AssetRole.TRANSCODE,
                container = ContainerFormat.WEBM,
                videoCodec = VideoCodec.VP9,
                audioCodec = AudioCodec.OPUS,
                imageFormat = null,
                dimensions = Dimensions.HD,
                frameRate = Rational.FPS_30,
                videoBitrateBps = 1_000_000,
                audioBitrateBps = 96_000,
                estimatedBytes = 1000,
            )
        assertTrue(
            StorageKeys.variantKey("acc-1", hash, variant).endsWith("web-r0.webm"),
        )
        assertTrue(StorageKeys.quarantineKey("acc-1", hash).contains("quarantine"))
    }

    @Test
    fun `in memory object storage`() {
        val storage = InMemoryObjectStorage()
        val put = storage.put("a/b/clip.mp4", byteArrayOf(1, 2, 3))
        assertTrue(put.isOk)
        assertEquals(Hashing.sha256Hex(byteArrayOf(1, 2, 3)), put.getOrNull())
        assertTrue(storage.exists("a/b/clip.mp4"))
        assertEquals(3L, storage.sizeOf("a/b/clip.mp4"))
        assertTrue(storage.get("a/b/clip.mp4").getOrNull()!!.contentEquals(byteArrayOf(1, 2, 3)))
        assertEquals(listOf("a/b/clip.mp4"), storage.listKeys("a/"))
        assertTrue(storage.put("../evil", byteArrayOf(1)).isErr)
        assertTrue(storage.move("a/b/clip.mp4", "a/c/clip.mp4").isOk)
        assertFalse(storage.exists("a/b/clip.mp4"))
        assertEquals(true, storage.delete("a/c/clip.mp4").getOrNull())
        assertEquals(false, storage.delete("a/c/clip.mp4").getOrNull())
        assertTrue(storage.get("missing").isErr)
    }

    @Test
    fun `fake prober scanner decoder`() {
        val prober = FakeProber()
        val video = prober.probe("clip.mp4", Fixtures.mp4Header())
        assertTrue(video.isOk)
        assertEquals(MediaKind.VIDEO, video.getOrNull()?.inferredKind())
        val image = prober.probe("foto.png", Fixtures.pngHeader())
        assertEquals(MediaKind.IMAGE, image.getOrNull()?.inferredKind())
        assertTrue(prober.probe("mystery.xyz", byteArrayOf(0, 1, 2)).isErr)

        val scanner = FakeMalwareScanner()
        assertTrue(scanner.scan("hola".toByteArray(), "clip.mp4").isClean)
        assertEquals(
            ScanVerdict.INFECTED,
            scanner
                .scan(
                    "xx EICAR-STANDARD-ANTIVIRUS-TEST-FILE yy".toByteArray(),
                    "clip.mp4",
                ).verdict,
        )
        assertEquals(
            ScanVerdict.SUSPICIOUS,
            scanner.scan("hola".toByteArray(), "setup.exe").verdict,
        )

        val decoder = FakeGrayscaleDecoder(32, 32)
        val decoded = decoder.decode("foto.jpg").getOrNull()!!
        assertEquals(32, decoded.width)
        val hash = PerceptualHashing.averageHash(decoded.pixels, 32, 32)
        assertNotNull(hash)
        // Same key decodes identically.
        val again = decoder.decode("foto.jpg").getOrNull()!!
        assertEquals(decoded, again)
    }

    @Test
    fun `fake transcode executor lifecycle`() {
        val source = Fixtures.asset()
        val plan = TranscodePlanner.plan(source, Fixtures.videoProbe()).getOrNull()!!
        val executor = FakeTranscodeExecutor(stepRatio = 0.5)
        val jobId = executor.submit("originals/clip.mp4", plan).getOrNull()!!
        val first = executor.status(jobId).getOrNull()!!
        assertTrue(first.all { it.state == TranscodeState.RUNNING })
        assertFalse(executor.isComplete(jobId))
        val done = executor.status(jobId).getOrNull()!!
        assertTrue(done.all { it.state == TranscodeState.SUCCEEDED })
        assertTrue(done.all { it.outputKey != null })

        val failing =
            FakeTranscodeExecutor(
                stepRatio = 1.0,
                failingVariantIds = setOf(plan.variants.first().id),
            )
        val failJob = failing.submit("k", plan).getOrNull()!!
        val failStatus = failing.status(failJob).getOrNull()!!
        assertEquals(1, failStatus.count { it.state == TranscodeState.FAILED })

        val cancelling = FakeTranscodeExecutor()
        val cancelJob = cancelling.submit("k", plan).getOrNull()!!
        assertTrue(cancelling.cancel(cancelJob).isOk)
        assertTrue(
            cancelling
                .status(cancelJob)
                .getOrNull()!!
                .all { it.state == TranscodeState.CANCELLED },
        )
        assertTrue(executor.status("nope").isErr)
    }

    @Test
    fun `import service end to end`() {
        val catalog = AssetCatalog()
        val storage = InMemoryObjectStorage()
        val service =
            AssetImportService(
                catalog = catalog,
                storage = storage,
                prober = FakeProber(),
                scanner = FakeMalwareScanner(),
            )
        val bytes = Fixtures.mp4Header() + ByteArray(100_000) { (it % 97).toByte() }
        val outcome =
            service.importBytes(
                accountId = "acc-1",
                fileName = "Atardecer Final.mp4",
                bytes = bytes,
                declaredMime = MimeType.parse("video/mp4"),
                licenseId = LicenseId("lic-1"),
                ownerId = "jessica",
                tags = setOf("Drone"),
                nowMs = Fixtures.NOW,
            )
        assertEquals(ImportDecision.ACCEPT, outcome.verdict.decision)
        assertNotNull(outcome.asset)
        assertEquals(AssetStatus.ACTIVE, outcome.asset?.status)
        assertEquals(setOf("drone"), outcome.asset?.tags)
        assertTrue(storage.exists(outcome.storageKey!!))
        assertEquals(1, catalog.size)

        // Same bytes again: duplicate warning, unique name, still catalogued.
        val second =
            service.importBytes(
                accountId = "acc-1",
                fileName = "Atardecer Final.mp4",
                bytes = bytes,
                declaredMime = MimeType.parse("video/mp4"),
                licenseId = LicenseId("lic-1"),
                ownerId = "jessica",
                tags = emptySet(),
                nowMs = Fixtures.NOW + 1000,
            )
        assertNotNull(second.verdict.duplicateOf)
        assertTrue(second.asset!!.name.contains("(2)"))

        // Infected content is rejected and not stored.
        val infected =
            service.importBytes(
                accountId = "acc-1",
                fileName = "evil.mp4",
                bytes =
                    Fixtures.mp4Header() +
                        "EICAR-STANDARD-ANTIVIRUS-TEST-FILE".toByteArray(),
                declaredMime = MimeType.parse("video/mp4"),
                licenseId = null,
                ownerId = "jessica",
                tags = emptySet(),
                nowMs = Fixtures.NOW,
            )
        assertEquals(ImportDecision.REJECT, infected.verdict.decision)
        assertNull(infected.asset)
        assertEquals(2, catalog.size)
    }
}
