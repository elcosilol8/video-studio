package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class HashAndJsonTest {
    @Test
    fun `sha256 known vectors`() {
        // FIPS 180-4 example vectors.
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Hashing.sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashing.sha256OfText("abc").hex,
        )
        val chunks = listOf("a".toByteArray(), "b".toByteArray(), "c".toByteArray())
        assertEquals(Hashing.sha256OfText("abc"), Hashing.sha256(chunks))
        assertTrue(Hashing.verify("abc".toByteArray(), Hashing.sha256OfText("abc")))
        assertFalse(Hashing.verify("abd".toByteArray(), Hashing.sha256OfText("abc")))
        assertTrue(
            Hashing.hashesEqual(Hashing.sha256OfText("x"), Hashing.sha256OfText("x")),
        )
        assertEquals(
            Hashing.fingerprint(listOf("a", "b")),
            Hashing.fingerprint(listOf("a", "b")),
        )
        assertNotEquals(
            Hashing.fingerprint(listOf("a", "b")),
            Hashing.fingerprint(listOf("b", "a")),
        )
        assertEquals(
            Hashing.fingerprintUnordered(listOf("a", "b")),
            Hashing.fingerprintUnordered(listOf("b", "a")),
        )
    }

    @Test
    fun `chunk manifest and delta`() {
        val data = ByteArray(1000) { (it % 251).toByte() }
        val manifest = Chunking.manifest(data, chunkSize = 256)
        assertEquals(1000, manifest.totalBytes)
        assertEquals(4, manifest.chunkCount)
        assertEquals(232, manifest.chunks.last().sizeBytes)
        assertEquals(Hashing.sha256(data), manifest.wholeHash)

        val modified = data.copyOf()
        modified[300] = (modified[300] + 1).toByte()
        val manifest2 = Chunking.manifest(modified, chunkSize = 256)
        assertEquals(listOf(1), manifest2.changedChunks(manifest))
        assertEquals(256, manifest2.deltaBytesFrom(manifest))
        assertEquals(0.75, manifest.similarityTo(manifest2), 0.001)
        assertEquals(1.0, manifest.similarityTo(manifest), 0.001)
        assertNotEquals(manifest.merkleRoot, manifest2.merkleRoot)

        val empty = Chunking.manifest(ByteArray(0))
        assertEquals(1, empty.chunkCount)
        assertEquals(0, empty.totalBytes)
    }

    @Test
    fun `chunk size selection`() {
        assertEquals(Chunking.MIN_CHUNK_SIZE, Chunking.chunkSizeFor(0))
        assertEquals(Chunking.MIN_CHUNK_SIZE, Chunking.chunkSizeFor(1_000_000))
        val big = Chunking.chunkSizeFor(100L * 1024 * 1024 * 1024)
        assertTrue(big >= 16 * 1024 * 1024)
        assertTrue(big <= Chunking.MAX_CHUNK_SIZE)
    }

    @Test
    fun `merkle root and proofs`() {
        val leaves = (0 until 7).map { Hashing.sha256OfText("leaf-$it") }
        val root = Chunking.merkleRoot(leaves)
        for (index in leaves.indices) {
            val proof = Chunking.merkleProof(leaves, index)
            assertTrue(
                Chunking.verifyMerkleProof(leaves[index], index, proof, root, leaves.size),
                "proof failed for leaf $index",
            )
            val wrongLeaf = Hashing.sha256OfText("other")
            assertFalse(
                Chunking.verifyMerkleProof(wrongLeaf, index, proof, root, leaves.size),
            )
        }
        assertEquals(leaves[0], Chunking.merkleRoot(listOf(leaves[0])))
        assertEquals(Hashing.sha256(ByteArray(0)), Chunking.merkleRoot(emptyList()))
        // Even count too.
        val even = leaves.take(4)
        val evenRoot = Chunking.merkleRoot(even)
        assertTrue(
            Chunking.verifyMerkleProof(
                even[3],
                3,
                Chunking.merkleProof(even, 3),
                evenRoot,
                4,
            ),
        )
    }

    @Test
    fun `content defined chunking is stable under insertion`() {
        val random = SeededRandom(1234)
        val data = ByteArray(512 * 1024) { random.nextInt(256).toByte() }
        val boundaries =
            Chunking.contentDefinedBoundaries(
                data,
                minSize = 4096,
                maxSize = 65536,
                maskBits = 13,
            )
        assertTrue(boundaries.isNotEmpty())
        assertEquals(data.size, boundaries.last())
        assertTrue(boundaries.zipWithNext().all { (a, b) -> b > a })
        // Inserting bytes at the front should preserve most later boundaries
        // (shifted by the insertion size).
        val inserted = ByteArray(100) { 7 } + data
        val boundaries2 =
            Chunking.contentDefinedBoundaries(
                inserted,
                minSize = 4096,
                maxSize = 65536,
                maskBits = 13,
            )
        val shifted = boundaries.map { it + 100 }.toSet()
        val preserved = boundaries2.count { it in shifted }
        assertTrue(
            preserved >= boundaries.size / 2,
            "expected most boundaries preserved, got $preserved/${boundaries.size}",
        )
    }

    @Test
    fun `dedup index accounting`() {
        val index = DedupIndex()
        val hashA = Fixtures.hash(1)
        val hashB = Fixtures.hash(2)
        assertTrue(index.register(AssetId("a1"), hashA, 1000))
        assertFalse(index.register(AssetId("a2"), hashA, 1000))
        assertTrue(index.register(AssetId("b1"), hashB, 500))
        assertEquals(AssetId("a1"), index.canonicalOf(hashA))
        assertEquals(2, index.referenceCount(hashA))
        assertTrue(index.isDuplicate(AssetId("a2")))
        assertFalse(index.isDuplicate(AssetId("a1")))
        assertEquals(1500, index.storedBytes())
        assertEquals(2500, index.referencedBytes())
        assertEquals(1000, index.savedBytes())
        val groups = index.duplicateGroups()
        assertEquals(1, groups.size)
        assertEquals(1000, groups.first().wastedBytes)
        assertFalse(index.unregister(AssetId("a2")))
        assertTrue(index.unregister(AssetId("a1")))
        assertEquals(1, index.uniqueContents)
        assertEquals(listOf(hashB), index.orphans(emptySet()))
        assertTrue(index.orphans(setOf(AssetId("b1"))).isEmpty())
    }

    @Test
    fun `dedup from catalog ignores purged`() {
        val catalog = AssetCatalog()
        catalog.add(Fixtures.asset(id = "a1", hashSeed = 1, sizeBytes = 100))
        catalog.add(Fixtures.asset(id = "a2", name = "b.mp4", hashSeed = 1, sizeBytes = 100))
        catalog.add(
            Fixtures.asset(
                id = "a3",
                name = "c.mp4",
                hashSeed = 1,
                sizeBytes = 100,
                status = AssetStatus.PURGED,
            ),
        )
        val index = DedupIndex.fromCatalog(catalog)
        assertEquals(2, index.referenceCount(Fixtures.hash(1)))
        assertEquals(100, index.savedBytes())
    }

    private fun gradientImage(
        width: Int,
        height: Int,
        invert: Boolean = false,
    ): IntArray {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var value = x * 255 / maxOf(1, width - 1)
                if (invert) value = 255 - value
                pixels[y * width + x] = value
            }
        }
        return pixels
    }

    @Test
    fun `perceptual hashes distinguish and match`() {
        val image = gradientImage(64, 64)
        val same = gradientImage(64, 64)
        val inverted = gradientImage(64, 64, invert = true)
        val aHash = PerceptualHashing.averageHash(image, 64, 64)
        assertEquals(0, aHash.hammingDistance(PerceptualHashing.averageHash(same, 64, 64)))
        assertTrue(
            aHash.hammingDistance(PerceptualHashing.averageHash(inverted, 64, 64)) > 40,
        )
        val dHash = PerceptualHashing.differenceHash(image, 64, 64)
        assertEquals(0, dHash.hammingDistance(PerceptualHashing.differenceHash(same, 64, 64)))
        val pHash = PerceptualHashing.dctHash(image, 64, 64)
        assertEquals(0, pHash.hammingDistance(PerceptualHashing.dctHash(same, 64, 64)))
        assertTrue(pHash.isNearDuplicate(PerceptualHashing.dctHash(same, 64, 64)))
        assertEquals(1.0, aHash.similarity(aHash), 0.001)
        // Slight noise stays near.
        val noisy = image.copyOf()
        val random = SeededRandom(5)
        for (i in noisy.indices) {
            noisy[i] = (noisy[i] + random.nextInt(11) - 5).coerceIn(0, 255)
        }
        assertTrue(
            aHash.hammingDistance(PerceptualHashing.averageHash(noisy, 64, 64)) <= 6,
        )
        // Hex round trip.
        assertEquals(aHash, PerceptualHash.fromHex(aHash.toHex()))
        assertNull(PerceptualHash.fromHex("zz"))
    }

    @Test
    fun `near duplicate clustering and bk tree`() {
        val base = PerceptualHash(0L)
        val near = PerceptualHash(0b101L)
        val alsoNear = PerceptualHash(0b111L)
        val far = PerceptualHash(-1L)
        val hashes =
            mapOf(
                AssetId("a") to base,
                AssetId("b") to near,
                AssetId("c") to alsoNear,
                AssetId("d") to far,
            )
        val clusters = NearDuplicates.cluster(hashes, maxDistance = 4)
        assertEquals(1, clusters.size)
        assertEquals(3, clusters.first().assetIds.size)
        val nearest = NearDuplicates.nearest(base, hashes, limit = 2, maxDistance = 10)
        assertEquals(AssetId("a"), nearest.first().first)

        val index = PerceptualIndex()
        for ((id, hash) in hashes) index.add(id, hash)
        assertEquals(4, index.size)
        val found = index.search(base, maxDistance = 4)
        assertEquals(setOf("a", "b", "c"), found.map { it.first.value }.toSet())
        assertTrue(index.search(far, maxDistance = 0).map { it.first } == listOf(AssetId("d")))
    }

    @Test
    fun `byte analysis helpers`() {
        val text = "hello world, this is plain text".toByteArray()
        assertTrue(ByteAnalysis.looksLikeText(text))
        assertFalse(ByteAnalysis.looksLikeText(byteArrayOf(0, 1, 2, 3)))
        assertEquals(0.5, ByteAnalysis.zeroRatio(byteArrayOf(0, 0, 1, 2)), 0.001)
        val random = SeededRandom(9)
        val noise = ByteArray(8192) { random.nextInt(256).toByte() }
        assertTrue(ByteAnalysis.entropy(noise) > 7.5)
        assertTrue(ByteAnalysis.entropy(ByteArray(1024)) < 0.1)
        assertTrue(ByteAnalysis.byteStdDev(ByteArray(100) { 5 }) < 0.001)
    }

    @Test
    fun `mini json parse and write round trip`() {
        val document =
            linkedMapOf<String, Any?>(
                "name" to "playa \"norte\"\n",
                "count" to 42L,
                "ratio" to 1.5,
                "flag" to true,
                "nothing" to null,
                "tags" to listOf("drone", "mar"),
                "nested" to mapOf("a" to 1L, "b" to listOf(1L, 2L, 3L)),
            )
        val json = MiniJson.write(document)
        val parsed = MiniJson.parse(json).asJsonObject()!!
        assertEquals("playa \"norte\"\n", parsed.jsonString("name"))
        assertEquals(42L, parsed.jsonLong("count"))
        assertEquals(1.5, parsed.jsonDouble("ratio")!!, 0.001)
        assertEquals(true, parsed.jsonBoolean("flag"))
        assertEquals(listOf("drone", "mar"), parsed.jsonStringList("tags"))
        // Deterministic: writing the parsed value again gives the same text.
        assertEquals(json, MiniJson.write(parsed))
        // Keys are sorted.
        assertTrue(json.indexOf("\"count\"") < json.indexOf("\"flag\""))
    }

    @Test
    fun `mini json edge cases`() {
        assertEquals(123L, MiniJson.parse("123"))
        assertEquals(-4.5, MiniJson.parse("-4.5"))
        assertEquals(1000.0, MiniJson.parse("1e3"))
        assertEquals("é", MiniJson.parse("\"\\u00e9\""))
        assertEquals("😀", MiniJson.parse("\"\\ud83d\\ude00\""))
        assertEquals(emptyList<Any?>(), MiniJson.parse("[]"))
        assertEquals(emptyMap<String, Any?>(), MiniJson.parse("{}"))
        assertNull(MiniJson.parseOrNull("{broken"))
        assertNull(MiniJson.parseOrNull("[1,]"))
        assertNull(MiniJson.parseOrNull("{\"a\":}"))
        assertNull(MiniJson.parseOrNull("tru"))
        assertNull(MiniJson.parseOrNull("01x"))
        assertThrows<MiniJson.ParseException> { MiniJson.parse("{") }
        val pretty = MiniJson.writePretty(mapOf("a" to listOf(mapOf("b" to 1L))))
        assertTrue(pretty.contains("\n"))
        assertEquals(mapOf("a" to listOf(mapOf("b" to 1L))), MiniJson.parse(pretty))
    }

    @Test
    fun `snapshot codec round trip with checksum`() {
        val catalog = AssetCatalog()
        catalog.addCollection(
            AssetCollection(
                CollectionId("broll"),
                "acc-1",
                "B-roll",
                createdAtMs = Fixtures.NOW,
                updatedAtMs = Fixtures.NOW,
            ),
        )
        catalog.add(
            Fixtures
                .asset(
                    id = "a1",
                    tags = setOf("drone", "playa"),
                    licenseId = LicenseId("lic-1"),
                ).copy(collectionIds = setOf(CollectionId("broll"))),
        )
        catalog.add(
            Fixtures.asset(
                id = "a2",
                name = "foto.jpg",
                kind = MediaKind.IMAGE,
                mime = "image/jpeg",
                hashSeed = 2,
                durationMs = null,
            ),
        )
        val exported = AssetSnapshotCodec.export(catalog.snapshot(), Fixtures.NOW)
        val imported = AssetSnapshotCodec.import(exported)
        assertTrue(imported.isOk, "import failed: ${imported.errorOrNull()}")
        val snapshot = imported.getOrNull()!!
        assertEquals(2, snapshot.assets.size)
        assertEquals(1, snapshot.collections.size)
        val a1 = snapshot.assets.first { it.id == AssetId("a1") }
        assertEquals(setOf("drone", "playa"), a1.tags)
        assertEquals(LicenseId("lic-1"), a1.licenseId)
        assertEquals(Dimensions.FHD, a1.dimensions)

        // Tampering breaks the checksum.
        val tampered = exported.replace("sunset.mp4", "evil.mp4")
        assertTrue(AssetSnapshotCodec.import(tampered).isErr)
        assertEquals(
            AssetErrorCode.CORRUPT_DATA,
            AssetSnapshotCodec.import(tampered).errorOrNull()?.code,
        )
        assertTrue(AssetSnapshotCodec.import("not json").isErr)
        assertTrue(
            AssetSnapshotCodec.import("{\"schemaVersion\": 99, \"payload\": {}}").isErr,
        )
    }

    @Test
    fun `chunk manifest json round trip`() {
        val manifest = Chunking.manifest(ByteArray(500) { it.toByte() }, 128)
        val json = MiniJson.write(manifest.toJson())
        val parsed = ChunkManifest.fromJson(MiniJson.parse(json).asJsonObject()!!)
        assertTrue(parsed.isOk)
        assertEquals(manifest, parsed.getOrNull())
        assertTrue(ChunkManifest.fromJson(emptyMap()).isErr)
    }
}
