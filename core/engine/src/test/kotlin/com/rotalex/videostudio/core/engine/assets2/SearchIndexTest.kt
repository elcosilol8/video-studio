package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SearchIndexTest {
    private fun index(): AssetSearchIndex {
        val index = AssetSearchIndex()
        index.addAsset(
            Fixtures.asset(
                id = "a1",
                name = "atardecer-playa.mp4",
                hashSeed = 1,
                tags = setOf("drone", "playa"),
                description = "Tomas aereas del atardecer sobre el mar",
                licenseId = LicenseId("lic-1"),
            ),
        )
        index.addAsset(
            Fixtures.asset(
                id = "a2",
                name = "montana-nieve.mp4",
                hashSeed = 2,
                tags = setOf("drone", "montana"),
                description = "Vuelo sobre la cordillera nevada",
            ),
        )
        index.addAsset(
            Fixtures.asset(
                id = "a3",
                name = "ciudad-noche.mp4",
                hashSeed = 3,
                tags = setOf("ciudad"),
                description = "Luces de la ciudad al anochecer, atardecer urbano",
            ),
        )
        index.addAsset(
            Fixtures.asset(
                id = "a4",
                name = "retrato.jpg",
                kind = MediaKind.IMAGE,
                mime = "image/jpeg",
                hashSeed = 4,
                durationMs = null,
                tags = setOf("retrato"),
                description = "Retrato en la playa",
            ),
        )
        return index
    }

    @Test
    fun `tokenizer folds accents splits and drops stopwords`() {
        assertEquals(
            listOf("camara", "lenta", "atardecer"),
            Tokenizer.tokenize("Cámara lenta del atardecer"),
        )
        assertEquals(
            listOf("video", "final", "v2"),
            Tokenizer.tokenize("videoFinal_v2"),
        )
        assertEquals(
            listOf("drone", "4k"),
            Tokenizer.tokenize("drone 4K!"),
        )
        val frequencies = Tokenizer.termFrequencies("playa playa mar")
        assertEquals(2, frequencies["playa"])
        assertEquals(1, frequencies["mar"])
    }

    @Test
    fun `edit distance and trigram similarity`() {
        assertEquals(0, Tokenizer.editDistance("playa", "playa"))
        assertEquals(1, Tokenizer.editDistance("playa", "playas"))
        assertEquals(3, Tokenizer.editDistance("kitten", "sitting"))
        assertTrue(Tokenizer.editDistance("abc", "xyz", maxDistance = 1) > 1)
        assertEquals(1.0, Tokenizer.trigramSimilarity("playa", "playa"), 0.001)
        assertTrue(
            Tokenizer.trigramSimilarity("atardecer", "atardeceres") >
                Tokenizer.trigramSimilarity("atardecer", "montana"),
        )
    }

    @Test
    fun `basic ranked search`() {
        val index = index()
        assertEquals(4, index.documentCount)
        val results = index.search("atardecer")
        assertEquals(2, results.totalMatches)
        // Name match (a1) outranks description-only match (a3).
        assertEquals(
            "a1",
            results.hits
                .first()
                .assetId.value,
        )
        assertTrue(
            results.hits
                .first()
                .matchedTerms
                .contains("atardecer"),
        )
        assertTrue(
            results.hits
                .first()
                .matchedFields
                .contains(IndexField.NAME),
        )

        val drone = index.search("drone")
        assertEquals(2, drone.totalMatches)
        val none = index.search("volcan")
        assertEquals(0, none.totalMatches)
    }

    @Test
    fun `query language filters phrases exclusions`() {
        val index = index()
        val tagged = index.search("tag:drone")
        assertEquals(2, tagged.totalMatches)
        val videos = index.search("kind:video atardecer")
        assertEquals(2, videos.totalMatches)
        val images = index.search("kind:image playa")
        assertEquals(listOf("a4"), images.hits.map { it.assetId.value })
        val phrase = index.search("\"atardecer sobre\"")
        assertEquals(listOf("a1"), phrase.hits.map { it.assetId.value })
        val excluded = index.search("drone -montana")
        assertEquals(listOf("a1"), excluded.hits.map { it.assetId.value })
        val field = index.search("name:ciudad")
        assertEquals(listOf("a3"), field.hits.map { it.assetId.value })
        val parsed = QueryParser.parse("tag:drone kind:video size:>10mb hola")
        assertEquals(setOf("drone"), parsed.tagFilters)
        assertEquals(setOf(MediaKind.VIDEO), parsed.kindFilters)
        assertEquals(10_000_000L, parsed.minSizeBytes)
        assertEquals(listOf("hola"), parsed.terms)
    }

    @Test
    fun `facets completion suggestions related`() {
        val index = index()
        val results = index.search("drone")
        assertEquals(2, results.facets.byKind[MediaKind.VIDEO])
        assertTrue(results.facets.topTags.any { it.first == "drone" && it.second == 2 })
        assertEquals(1, results.facets.licensedCount)

        assertTrue(index.complete("ata").contains("atardecer"))
        assertTrue(index.complete("zzz").isEmpty())
        val typo = index.search("atardecr")
        assertEquals(0, typo.totalMatches)
        assertTrue(typo.suggestions.contains("atardecer"))

        val related = index.related(AssetId("a1"))
        assertTrue(related.none { it.assetId == AssetId("a1") })
        assertTrue(index.topTerms(5).isNotEmpty())
    }

    @Test
    fun `index update and removal`() {
        val index = index()
        assertTrue(index.remove(AssetId("a1")))
        assertFalse(index.remove(AssetId("a1")))
        assertEquals(1, index.search("atardecer").totalMatches)
        // Re-adding with new text replaces old postings.
        index.addAsset(
            Fixtures.asset(
                id = "a2",
                name = "volcan.mp4",
                hashSeed = 2,
                description = "Erupcion del volcan",
            ),
        )
        assertEquals(1, index.search("volcan").totalMatches)
        assertEquals(0, index.search("cordillera").totalMatches)
        index.clear()
        assertEquals(0, index.documentCount)
        assertEquals(0, index.search("volcan").totalMatches)
    }

    @Test
    fun `account scoping and licensed filter`() {
        val index = AssetSearchIndex()
        index.addAsset(Fixtures.asset(id = "a1", accountId = "acc-1"))
        index.addAsset(
            Fixtures.asset(
                id = "a2",
                name = "otro.mp4",
                hashSeed = 2,
                accountId = "acc-2",
                licenseId = LicenseId("lic-1"),
            ),
        )
        val scoped = index.search("sunset", accountId = "acc-1")
        assertEquals(listOf("a1"), scoped.hits.map { it.assetId.value })
        val licensed =
            index.search(
                SearchQuery(terms = listOf("otro"), onlyLicensed = true),
            )
        assertEquals(1, licensed.totalMatches)
        val unlicensedOnly =
            index.search(
                SearchQuery(terms = listOf("sunset"), onlyLicensed = true),
            )
        assertEquals(0, unlicensedOnly.totalMatches)
    }
}
