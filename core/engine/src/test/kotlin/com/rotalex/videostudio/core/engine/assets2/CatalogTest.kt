package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CatalogTest {
    private fun catalogWith(vararg assets: AssetRecord): AssetCatalog {
        val catalog = AssetCatalog()
        for (asset in assets) {
            val result = catalog.add(asset)
            assertTrue(result.isOk, "add failed: ${result.errorOrNull()}")
        }
        return catalog
    }

    @Test
    fun `add get and duplicate id`() {
        val catalog = AssetCatalog()
        val asset = Fixtures.asset()
        assertTrue(catalog.add(asset).isOk)
        assertEquals(asset, catalog.get(asset.id))
        assertTrue(catalog.contains(asset.id))
        val duplicate = catalog.add(asset)
        assertTrue(duplicate.isErr)
        assertEquals(AssetErrorCode.ALREADY_EXISTS, duplicate.errorOrNull()?.code)
        assertNull(catalog.get(AssetId("missing")))
        assertTrue(catalog.require(AssetId("missing")).isErr)
    }

    @Test
    fun `add rejects structurally invalid asset`() {
        val catalog = AssetCatalog()
        val bad = Fixtures.asset(name = "path/name.mp4")
        val result = catalog.add(bad)
        assertTrue(result.isErr)
        assertEquals(AssetErrorCode.VALIDATION_FAILED, result.errorOrNull()?.code)
        assertEquals(0, catalog.size)
    }

    @Test
    fun `duplicate content policies`() {
        val catalog = AssetCatalog()
        val first = Fixtures.asset(id = "a-1", hashSeed = 9)
        val second = Fixtures.asset(id = "a-2", name = "copy.mp4", hashSeed = 9)
        assertTrue(catalog.add(first).isOk)

        val rejected = catalog.add(second, duplicatePolicy = DuplicatePolicy.REJECT)
        assertTrue(rejected.isErr)
        assertEquals(AssetErrorCode.DUPLICATE_CONTENT, rejected.errorOrNull()?.code)

        val returned = catalog.add(second, duplicatePolicy = DuplicatePolicy.RETURN_EXISTING)
        assertEquals(first.id, returned.getOrNull()?.id)
        assertEquals(1, catalog.size)

        assertTrue(catalog.add(second, duplicatePolicy = DuplicatePolicy.ALLOW).isOk)
        assertEquals(2, catalog.findByHash(first.hash).size)
        assertEquals(first.id, catalog.findByHash(first.hash).first().id)
    }

    @Test
    fun `update with optimistic concurrency`() {
        val catalog = catalogWith(Fixtures.asset())
        val current = catalog.get(AssetId("asset-1"))!!
        val updated =
            catalog.update(
                current.copy(name = "renamed.mp4"),
                current.version,
                Fixtures.NOW,
            )
        assertTrue(updated.isOk)
        assertEquals(2, updated.getOrNull()?.version)
        assertEquals("renamed.mp4", catalog.get(current.id)?.name)

        val stale =
            catalog.update(
                current.copy(name = "again.mp4"),
                current.version,
                Fixtures.NOW,
            )
        assertTrue(stale.isErr)
        assertEquals(AssetErrorCode.VERSION_CONFLICT, stale.errorOrNull()?.code)
    }

    @Test
    fun `update forbids immutable field changes`() {
        val catalog = catalogWith(Fixtures.asset())
        val current = catalog.get(AssetId("asset-1"))!!
        val changedHash = current.copy(hash = Fixtures.hash(99))
        val result = catalog.update(changedHash, current.version, Fixtures.NOW)
        assertTrue(result.isErr)
        assertEquals(AssetErrorCode.VALIDATION_FAILED, result.errorOrNull()?.code)
    }

    @Test
    fun `mutate convenience and tag normalization`() {
        val catalog = catalogWith(Fixtures.asset(tags = setOf("Drone", "PLAYA")))
        val stored = catalog.get(AssetId("asset-1"))!!
        assertEquals(setOf("drone", "playa"), stored.tags)
        val mutated =
            catalog.mutate(stored.id, Fixtures.NOW) {
                it.copy(description = "atardecer")
            }
        assertTrue(mutated.isOk)
        assertEquals("atardecer", catalog.get(stored.id)?.description)
        assertTrue(catalog.mutate(AssetId("nope"), Fixtures.NOW) { it }.isErr)
    }

    @Test
    fun `status transitions are guarded`() {
        val catalog = catalogWith(Fixtures.asset(status = AssetStatus.PENDING))
        val id = AssetId("asset-1")
        assertTrue(catalog.transition(id, AssetStatus.ACTIVE, Fixtures.NOW).isOk)
        assertTrue(catalog.transition(id, AssetStatus.ARCHIVED, Fixtures.NOW).isOk)
        // ARCHIVED -> QUARANTINED is not legal.
        assertTrue(catalog.transition(id, AssetStatus.QUARANTINED, Fixtures.NOW).isErr)
        assertTrue(catalog.transition(id, AssetStatus.ACTIVE, Fixtures.NOW).isOk)
        assertTrue(catalog.transition(id, AssetStatus.TRASHED, Fixtures.NOW).isOk)
        assertTrue(catalog.transition(id, AssetStatus.PURGED, Fixtures.NOW).isOk)
        assertTrue(catalog.transition(id, AssetStatus.ACTIVE, Fixtures.NOW).isErr)
        // Same-status transition is a no-op success.
        assertTrue(catalog.transition(id, AssetStatus.PURGED, Fixtures.NOW).isOk)
    }

    @Test
    fun `legal hold blocks trash and remove`() {
        val catalog = catalogWith(Fixtures.asset(legalHold = true))
        val id = AssetId("asset-1")
        assertTrue(catalog.transition(id, AssetStatus.TRASHED, Fixtures.NOW).isErr)
        assertTrue(catalog.remove(id, Fixtures.NOW).isErr)
        assertTrue(catalog.remove(id, Fixtures.NOW, force = true).isOk)
        assertEquals(0, catalog.size)
    }

    @Test
    fun `remove refuses when derived assets exist`() {
        val parent = Fixtures.asset(id = "parent")
        val child =
            Fixtures.asset(
                id = "child",
                name = "thumb.jpg",
                kind = MediaKind.IMAGE,
                mime = "image/jpeg",
                hashSeed = 2,
                parentId = parent.id,
                role = AssetRole.THUMBNAIL,
                durationMs = null,
            )
        val catalog = catalogWith(parent, child)
        val result = catalog.remove(parent.id, Fixtures.NOW)
        assertTrue(result.isErr)
        assertEquals(AssetErrorCode.REFERENCED, result.errorOrNull()?.code)
        assertTrue(catalog.remove(child.id, Fixtures.NOW).isOk)
        assertTrue(catalog.remove(parent.id, Fixtures.NOW).isOk)
        assertTrue(catalog.findByHash(parent.hash).isEmpty())
    }

    @Test
    fun `touch records access without version bump`() {
        val catalog = catalogWith(Fixtures.asset())
        val before = catalog.get(AssetId("asset-1"))!!
        val after = catalog.touch(before.id, Fixtures.NOW)!!
        assertEquals(before.accessCount + 1, after.accessCount)
        assertEquals(Fixtures.NOW, after.lastAccessedAtMs)
        assertEquals(before.version, after.version)
        assertNull(catalog.touch(AssetId("nope"), Fixtures.NOW))
    }

    @Test
    fun `query filters sorting and paging`() {
        val catalog =
            catalogWith(
                Fixtures.asset(
                    id = "v1",
                    name = "playa.mp4",
                    hashSeed = 1,
                    tags = setOf("drone", "playa"),
                    sizeBytes = 10_000_000,
                ),
                Fixtures.asset(
                    id = "v2",
                    name = "montana.mp4",
                    hashSeed = 2,
                    tags = setOf("drone"),
                    sizeBytes = 90_000_000,
                ),
                Fixtures.asset(
                    id = "i1",
                    name = "foto.jpg",
                    kind = MediaKind.IMAGE,
                    mime = "image/jpeg",
                    hashSeed = 3,
                    durationMs = null,
                    tags = setOf("playa"),
                ),
                Fixtures.asset(
                    id = "v3",
                    name = "ciudad.mp4",
                    hashSeed = 4,
                    status = AssetStatus.ARCHIVED,
                ),
            )
        val videos = catalog.query(AssetQuery(kinds = setOf(MediaKind.VIDEO)))
        assertEquals(3, videos.total)
        val drone = catalog.query(AssetQuery(tagsAll = setOf("drone")))
        assertEquals(2, drone.total)
        val playaOrDrone = catalog.query(AssetQuery(tagsAny = setOf("playa", "drone")))
        assertEquals(3, playaOrDrone.total)
        val notPlaya = catalog.query(AssetQuery(tagsNone = setOf("playa")))
        assertEquals(2, notPlaya.total)
        val big = catalog.query(AssetQuery(minSizeBytes = 60_000_000))
        assertEquals(listOf("v2"), big.items.map { it.id.value })
        val byName =
            catalog.query(
                AssetQuery(nameContains = "PLAYA", sort = AssetSort.NAME_ASC),
            )
        assertEquals(listOf("v1"), byName.items.map { it.id.value })
        val page1 = catalog.query(AssetQuery(limit = 2, offset = 0, sort = AssetSort.NAME_ASC))
        assertEquals(2, page1.items.size)
        assertTrue(page1.hasMore)
        assertEquals(2, page1.pageCount)
        val page2 = catalog.query(AssetQuery(limit = 2, offset = 2, sort = AssetSort.NAME_ASC))
        assertEquals(2, page2.items.size)
        assertFalse(page2.hasMore)
        assertEquals(4, catalog.count(AssetQuery()))
        val unlicensed = catalog.query(AssetQuery(withoutLicense = true))
        assertEquals(4, unlicensed.total)
    }

    @Test
    fun `collections nesting path and removal`() {
        val catalog = AssetCatalog()
        val root =
            AssetCollection(
                CollectionId("broll"),
                "acc-1",
                "B-roll",
                createdAtMs = Fixtures.NOW,
                updatedAtMs = Fixtures.NOW,
            )
        val child =
            AssetCollection(
                CollectionId("drones"),
                "acc-1",
                "Drones",
                parentId = root.id,
                createdAtMs = Fixtures.NOW,
                updatedAtMs = Fixtures.NOW,
            )
        assertTrue(catalog.addCollection(root).isOk)
        assertTrue(catalog.addCollection(child).isOk)
        assertTrue(catalog.addCollection(child).isErr)
        assertEquals("B-roll / Drones", catalog.collectionPath(child.id))
        assertEquals(setOf(root.id, child.id), catalog.collectionSubtree(root.id))
        // Cycle rejection.
        assertTrue(catalog.reparentCollection(root.id, child.id, Fixtures.NOW).isErr)
        // Cannot remove a collection with children.
        assertTrue(catalog.removeCollection(root.id, Fixtures.NOW).isErr)

        val asset = Fixtures.asset().copy(collectionIds = setOf(child.id))
        catalog.add(asset)
        assertEquals(1, catalog.assetsInCollection(child.id).size)
        assertTrue(catalog.removeCollection(child.id, Fixtures.NOW).isOk)
        assertTrue(catalog.get(asset.id)?.collectionIds?.isEmpty() == true)
    }

    @Test
    fun `tag counts rename and bulk tag`() {
        val catalog =
            catalogWith(
                Fixtures.asset(id = "a1", hashSeed = 1, tags = setOf("drone", "playa")),
                Fixtures.asset(id = "a2", name = "b.mp4", hashSeed = 2, tags = setOf("drone")),
                Fixtures.asset(id = "a3", name = "c.mp4", hashSeed = 3, tags = setOf("ciudad")),
            )
        val counts = catalog.tagCounts()
        assertEquals("drone" to 2, counts.first())
        val renamed = catalog.renameTag("drone", "aereo", Fixtures.NOW)
        assertEquals(2, renamed.getOrNull())
        assertEquals(setOf("aereo", "playa"), catalog.get(AssetId("a1"))?.tags)
        // Merge into existing tag.
        assertEquals(1, catalog.renameTag("ciudad", "playa", Fixtures.NOW).getOrNull())
        assertEquals(setOf("playa"), catalog.get(AssetId("a3"))?.tags)
        val bulk =
            catalog.bulkTag(
                listOf(AssetId("a1"), AssetId("a2"), AssetId("missing")),
                setOf("Verano"),
                Fixtures.NOW,
            )
        assertEquals(2, bulk)
        assertTrue(catalog.get(AssetId("a1"))!!.tags.contains("verano"))
        assertEquals(0, catalog.bulkTag(listOf(AssetId("a1")), setOf("verano"), Fixtures.NOW))
    }

    @Test
    fun `unique name suggestion`() {
        val catalog = catalogWith(Fixtures.asset(name = "clip.mp4"))
        assertEquals("otro.mp4", catalog.uniqueName("acc-1", "otro.mp4"))
        assertEquals("clip (2).mp4", catalog.uniqueName("acc-1", "clip.mp4"))
        assertEquals("clip.mp4", catalog.uniqueName("other-acc", "clip.mp4"))
    }

    @Test
    fun `lineage children and root`() {
        val root = Fixtures.asset(id = "root")
        val proxy =
            Fixtures.asset(
                id = "proxy",
                name = "proxy.mp4",
                hashSeed = 2,
                parentId = root.id,
                role = AssetRole.PROXY,
            )
        val thumb =
            Fixtures.asset(
                id = "thumb",
                name = "thumb.jpg",
                kind = MediaKind.IMAGE,
                mime = "image/jpeg",
                hashSeed = 3,
                parentId = proxy.id,
                role = AssetRole.THUMBNAIL,
                durationMs = null,
            )
        val catalog = catalogWith(root, proxy, thumb)
        assertEquals(listOf("proxy"), catalog.childrenOf(root.id).map { it.id.value })
        assertEquals(
            listOf("thumb", "proxy", "root"),
            catalog.lineage(thumb.id).map { it.id.value },
        )
        assertEquals(root.id, catalog.rootOf(thumb.id)?.id)
        assertTrue(root.isOriginal)
        assertFalse(proxy.isOriginal)
    }

    @Test
    fun `stats largest and idle`() {
        val catalog =
            catalogWith(
                Fixtures.asset(
                    id = "a1",
                    hashSeed = 1,
                    sizeBytes = 100,
                    tags = setOf("x"),
                    licenseId = LicenseId("lic-1"),
                ),
                Fixtures.asset(id = "a2", name = "b.mp4", hashSeed = 1, sizeBytes = 100),
                Fixtures.asset(
                    id = "a3",
                    name = "c.jpg",
                    kind = MediaKind.IMAGE,
                    mime = "image/jpeg",
                    hashSeed = 3,
                    sizeBytes = 50,
                    durationMs = null,
                    lastAccessedAtMs = Fixtures.NOW - 90 * Fixtures.DAY,
                ),
            )
        val stats = catalog.stats()
        assertEquals(3, stats.assetCount)
        assertEquals(250, stats.totalBytes)
        assertEquals(2, stats.uniqueHashes)
        assertEquals(100, stats.duplicateBytes)
        assertEquals(1, stats.taggedCount)
        assertEquals(1, stats.licensedCount)
        assertEquals(2, stats.byKind[MediaKind.VIDEO])
        assertEquals(
            "a1",
            catalog
                .largest(1)
                .first()
                .id.value,
        )
        val idle = catalog.idleAssets(Fixtures.NOW - 30 * Fixtures.DAY)
        assertEquals(listOf("a3"), idle.map { it.id.value })
    }

    @Test
    fun `audit log records mutations`() {
        val catalog = catalogWith(Fixtures.asset())
        catalog.transition(AssetId("asset-1"), AssetStatus.ARCHIVED, Fixtures.NOW, "jessica")
        val log = catalog.auditLog()
        assertEquals(2, log.size)
        assertEquals("add", log[0].action)
        assertEquals("transition", log[1].action)
        assertEquals(2, catalog.auditFor(AssetId("asset-1")).size)
        assertTrue(log[1].sequence > log[0].sequence)
    }

    @Test
    fun `snapshot and restore`() {
        val catalog =
            catalogWith(
                Fixtures.asset(id = "a1", hashSeed = 1),
                Fixtures.asset(id = "a2", name = "b.mp4", hashSeed = 2),
            )
        val snapshot = catalog.snapshot()
        val restored = AssetCatalog()
        restored.restore(snapshot, Fixtures.NOW)
        assertEquals(2, restored.size)
        assertEquals(1, restored.findByHash(Fixtures.hash(1)).size)
        assertNotNull(restored.get(AssetId("a2")))
    }

    @Test
    fun `asset record derived values and validation warnings`() {
        val asset = Fixtures.asset(sizeBytes = 8_000_000, durationMs = 1000)
        assertEquals(64_000_000L, asset.averageBitrateBps())
        assertEquals("mp4", asset.extension)
        assertEquals("sunset", asset.stem)
        assertEquals(10, asset.ageDays(Fixtures.NOW))
        assertEquals(1, asset.idleDays(Fixtures.NOW))
        val tagged = asset.withTag("Drone")
        assertTrue(tagged.tags.contains("drone"))
        assertFalse(tagged.withoutTag("drone").tags.contains("drone"))

        val noDuration = Fixtures.asset(durationMs = null)
        assertTrue(noDuration.validate().codes().contains("duration.missing"))
        val zeroSize = Fixtures.asset(sizeBytes = 0)
        assertTrue(zeroSize.validate().codes().contains("size.zero"))
        val mismatch = Fixtures.asset(kind = MediaKind.AUDIO, mime = "video/mp4")
        assertTrue(mismatch.validate().codes().contains("kind.mime"))
    }
}
