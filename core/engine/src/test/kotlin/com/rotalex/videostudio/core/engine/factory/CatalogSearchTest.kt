package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CatalogSearchTest {
    private val now = TestFixtures.NOW

    private fun populatedWorld(): Pair<TestFixtures.World, Account> {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val project =
            world.catalogService.createProject(
                created.account.id,
                created.owner.id,
                "Hábitos",
                tags = setOf("educacion"),
                nowEpochSec = now,
            )
        world.catalogService.createVideo(
            created.account.id,
            created.owner.id,
            project.id,
            "Cómo dejar de procrastinar",
            nowEpochSec = now,
        )
        world.catalogService.createVideo(
            created.account.id,
            created.owner.id,
            project.id,
            "Procrastinación y cerebro",
            nowEpochSec = now + 10,
        )
        world.catalogService.createVideo(
            created.account.id,
            created.owner.id,
            project.id,
            "Receta de pan casero",
            nowEpochSec = now + 20,
        )
        return world to created.account
    }

    @Test
    fun `search finds by title tokens with ranking`() {
        val (world, account) = populatedWorld()
        val page =
            world.catalogService.search(
                account.id,
                SearchQuery(text = "procrastinar", accountId = account.id),
                now + 100,
            )
        assertEquals(1, page.totalMatches)
        assertEquals(
            "Cómo dejar de procrastinar",
            page.hits[0].document.title,
        )
        assertTrue(page.hits[0].matchedFields.contains("title"))
    }

    @Test
    fun `prefix search matches partial words`() {
        val (world, account) = populatedWorld()
        val page =
            world.catalogService.search(
                account.id,
                SearchQuery(text = "procrast", accountId = account.id),
                now + 100,
            )
        assertEquals(2, page.totalMatches)
    }

    @Test
    fun `filters by kind status and tags`() {
        val (world, account) = populatedWorld()
        val videosOnly =
            world.catalogService.search(
                account.id,
                SearchQuery(
                    accountId = account.id,
                    kinds = setOf("video"),
                ),
                now + 100,
            )
        assertEquals(3, videosOnly.totalMatches)
        val drafts =
            world.catalogService.search(
                account.id,
                SearchQuery(
                    accountId = account.id,
                    kinds = setOf("video"),
                    statuses = setOf("DRAFT"),
                ),
                now + 100,
            )
        assertEquals(3, drafts.totalMatches)
        val tagged =
            world.catalogService.search(
                account.id,
                SearchQuery(
                    accountId = account.id,
                    tagsAll = setOf("educacion"),
                ),
                now + 100,
            )
        assertEquals(1, tagged.totalMatches)
        assertEquals("project", tagged.hits[0].document.resourceKind)
    }

    @Test
    fun `account isolation in search`() {
        val (world, account) = populatedWorld()
        val other =
            world.accountService.createAccount(
                "other@example.com",
                "Other",
                "Otra cuenta",
                AccountKind.PERSONAL,
                PlanTier.FREE,
                now,
            )
        val page =
            world.catalogService.search(
                other.account.id,
                SearchQuery(text = "procrastinar", accountId = other.account.id),
                now + 100,
            )
        assertEquals(0, page.totalMatches)
        assertTrue(account.id != other.account.id)
    }

    @Test
    fun `cursor pagination walks all results`() {
        val (world, account) = populatedWorld()
        val first =
            world.catalogService.search(
                account.id,
                SearchQuery(accountId = account.id, limit = 2),
                now + 100,
            )
        assertEquals(2, first.hits.size)
        assertNotNull(first.nextCursor)
        val second =
            world.catalogService.search(
                account.id,
                SearchQuery(
                    accountId = account.id,
                    limit = 2,
                    cursor = first.nextCursor,
                ),
                now + 100,
            )
        assertEquals(first.totalMatches - 2, second.hits.size)
        val ids = (first.hits + second.hits).map { it.document.resourceId }
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test
    fun `sort orders`() {
        val (world, account) = populatedWorld()
        val byTitle =
            world.catalogService.search(
                account.id,
                SearchQuery(
                    accountId = account.id,
                    kinds = setOf("video"),
                    sort = SearchSort.TITLE_ASC,
                ),
                now + 100,
            )
        assertEquals(
            "Cómo dejar de procrastinar",
            byTitle.hits[0].document.title,
        )
        val newest =
            world.catalogService.search(
                account.id,
                SearchQuery(
                    accountId = account.id,
                    kinds = setOf("video"),
                    sort = SearchSort.NEWEST,
                ),
                now + 100,
            )
        assertEquals("Receta de pan casero", newest.hits[0].document.title)
    }

    @Test
    fun `facets and suggestions`() {
        val (world, account) = populatedWorld()
        val facets =
            world.catalog.index.facets(
                SearchQuery(accountId = account.id),
                now + 100,
            )
        assertEquals(3, facets["kind"]!!["video"])
        assertEquals(1, facets["kind"]!!["project"])
        val suggestions = world.catalog.index.suggest(account.id, "procr")
        assertTrue(suggestions.any { it.startsWith("procr") })
    }

    @Test
    fun `query dsl parsing`() {
        val parsed =
            SearchQueryParser.parse(
                "hook tag:educacion status:READY kind:video -borrador sort:newest",
                "acc_test",
            )
        assertEquals("hook", parsed.query.text)
        assertEquals(setOf("educacion"), parsed.query.tagsAll)
        assertEquals(setOf("READY"), parsed.query.statuses)
        assertEquals(setOf("video"), parsed.query.kinds)
        assertEquals(listOf("borrador"), parsed.excludedTerms)
        assertEquals(SearchSort.NEWEST, parsed.query.sort)
        assertTrue(parsed.warnings.isEmpty())
        val withPhrase =
            SearchQueryParser.parse(
                "\"dejar de procrastinar\" after:2026-01-01 campo:valor",
                "acc_test",
            )
        assertEquals("dejar de procrastinar", withPhrase.query.text)
        assertNotNull(withPhrase.query.createdAfterEpochSec)
        assertTrue(withPhrase.warnings.any { it.contains("campo") })
    }

    @Test
    fun `index updates on rename and delete`() {
        val (world, account) = populatedWorld()
        val video =
            world.catalog
                .videosOf(account.id)
                .first { it.title.contains("pan") }
        world.catalog.saveVideo(video.retitle("Pizza casera", now + 50))
        val oldSearch =
            world.catalogService.search(
                account.id,
                SearchQuery(text = "pan", accountId = account.id),
                now + 100,
            )
        assertEquals(0, oldSearch.totalMatches)
        val newSearch =
            world.catalogService.search(
                account.id,
                SearchQuery(text = "pizza", accountId = account.id),
                now + 100,
            )
        assertEquals(1, newSearch.totalMatches)
        assertTrue(world.catalog.index.remove("video", video.id))
        assertNull(world.catalog.index.document("video", video.id))
    }
}

class CollectionsSharingReviewTest {
    private val now = TestFixtures.NOW

    @Test
    fun `collection ordering operations`() {
        val ids = IdFactory(61L)
        var collection =
            VideoCollection(
                id = ids.next(IdKind.COLLECTION),
                accountId = "acc_test",
                name = "Serie",
                slug = "serie",
                ownerUserId = "usr",
                createdAtEpochSec = now,
                updatedAtEpochSec = now,
            )
        collection =
            collection
                .add("vid_1", now)
                .add("vid_2", now)
                .add("vid_3", now)
        assertEquals(listOf("vid_1", "vid_2", "vid_3"), collection.videoIds())
        collection = collection.move("vid_3", 0, now)
        assertEquals(listOf("vid_3", "vid_1", "vid_2"), collection.videoIds())
        assertEquals("vid_1", collection.nextAfter("vid_3"))
        assertEquals("vid_3", collection.previousBefore("vid_1"))
        assertNull(collection.nextAfter("vid_2"))
        collection = collection.remove("vid_1", now)
        assertEquals(listOf("vid_3", "vid_2"), collection.videoIds())
        assertEquals(
            listOf(0, 1),
            collection.orderedItems().map { it.position },
        )
        val shuffled = collection.shuffle(42L, now)
        assertEquals(collection.videoIds().toSet(), shuffled.videoIds().toSet())
        assertEquals(0.5, collection.progress(setOf("vid_3")), 0.001)
    }

    @Test
    fun `series scheduler skips weekends`() {
        val ids = IdFactory(62L)
        var collection =
            VideoCollection(
                id = ids.next(IdKind.COLLECTION),
                accountId = "acc_test",
                name = "Serie",
                slug = "serie",
                ownerUserId = "usr",
                createdAtEpochSec = now,
                updatedAtEpochSec = now,
            )
        repeat(5) { collection = collection.add("vid_$it", now) }
        val friday =
            FactoryTime
                .CivilDateTime(
                    FactoryTime.CivilDate(2026, 12, 25),
                    12,
                    0,
                    0,
                ).toEpochSec()
        val slots =
            SeriesScheduler.schedule(
                collection,
                friday,
                cadenceDays = 1,
                skipWeekends = true,
            )
        assertEquals(5, slots.size)
        for (slot in slots.drop(1)) {
            val date = FactoryTime.fromEpochSec(slot.publishAtEpochSec).date
            assertFalse(date.isWeekend(), "slot on weekend: $date")
        }
        assertEquals(1, slots[0].episodeNumber)
    }

    @Test
    fun `share link lifecycle and access resolution`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val actor =
            world.accounts.actorContext(
                created.account.id,
                created.owner.id,
            )
        val (link, rawToken) =
            SharingService.createLink(
                world.ids,
                world.rng,
                created.account,
                actor,
                "video",
                "vid_1",
                ShareAccessLevel.VIEW,
                now,
                ttlDays = 7,
                maxUses = 2,
                password = "secreto",
            )
        assertTrue(link.matchesToken(rawToken))
        assertTrue(link.isUsable(now))
        assertFalse(link.isUsable(now + 8 * 86_400L))
        val denied =
            SharingService.resolveAccess(
                null,
                emptyList(),
                link,
                "video",
                "vid_1",
                null,
                null,
                now,
            )
        assertFalse(denied.allowed)
        val allowed =
            SharingService.resolveAccess(
                null,
                emptyList(),
                link,
                "video",
                "vid_1",
                null,
                "secreto",
                now,
            )
        assertTrue(allowed.allowed)
        assertEquals(ShareAccessLevel.VIEW, allowed.level)
        val exhausted = link.recordUse().recordUse()
        assertFalse(exhausted.isUsable(now))
        assertFalse(link.revoke().isUsable(now))
    }

    @Test
    fun `resource grants by email`() {
        val ids = IdFactory(63L)
        val grant =
            ResourceGrant(
                id = ids.next(IdKind.GRANT),
                accountId = "acc_test",
                resourceKind = "project",
                resourceId = "prj_1",
                granteeEmail = "cliente@example.com",
                accessLevel = ShareAccessLevel.COMMENT,
                grantedByUserId = "usr_owner",
                createdAtEpochSec = now,
                expiresAtEpochSec = now + 86_400L,
            )
        assertTrue(grant.matches(null, "CLIENTE@example.com"))
        assertFalse(grant.matches(null, "otro@example.com"))
        val decision =
            SharingService.resolveAccess(
                null,
                listOf(grant),
                null,
                "project",
                "prj_1",
                "cliente@example.com",
                null,
                now,
            )
        assertTrue(decision.allowed)
        assertEquals(ShareAccessLevel.COMMENT, decision.level)
        val expired =
            SharingService.resolveAccess(
                null,
                listOf(grant),
                null,
                "project",
                "prj_1",
                "cliente@example.com",
                null,
                now + 2 * 86_400L,
            )
        assertFalse(expired.allowed)
    }

    @Test
    fun `review workflow approvals`() {
        val ids = IdFactory(64L)
        var review =
            ReviewRequest(
                id = ids.next(IdKind.REVIEW),
                accountId = "acc_test",
                videoId = "vid_1",
                versionId = "ver_1",
                requestedByUserId = "usr_creator",
                reviewerUserIds = setOf("usr_r1", "usr_r2"),
                createdAtEpochSec = now,
                requiredApprovals = 2,
            )
        review = review.approve("usr_r1", now + 10)
        assertEquals(ReviewStatus.PENDING, review.status)
        assertEquals(1, review.approvalsRemaining())
        review = review.approve("usr_r2", now + 20)
        assertEquals(ReviewStatus.APPROVED, review.status)
        assertTrue(review.isStale(now + 10 * 86_400L).not())
        val other =
            ReviewRequest(
                id = ids.next(IdKind.REVIEW),
                accountId = "acc_test",
                videoId = "vid_1",
                versionId = "ver_1",
                requestedByUserId = "usr_creator",
                reviewerUserIds = setOf("usr_r1"),
                createdAtEpochSec = now,
            )
        val changes = other.requestChanges("usr_r1", now, "acortar intro")
        assertEquals(ReviewStatus.CHANGES_REQUESTED, changes.status)
        assertTrue(other.isStale(now + 4 * 86_400L))
    }

    @Test
    fun `comments threads and mentions`() {
        val ids = IdFactory(65L)
        val root =
            CatalogComment(
                id = ids.next(IdKind.COMMENT),
                accountId = "acc_test",
                resourceKind = "video",
                resourceId = "vid_1",
                authorUserId = "usr_a",
                body = "Revisá esto @jessica",
                createdAtEpochSec = now,
                atTimeMs = 12_000,
                mentions = CatalogComment.extractMentions("Revisá esto @jessica"),
            )
        assertEquals(setOf("jessica"), root.mentions)
        val reply =
            CatalogComment(
                id = ids.next(IdKind.COMMENT),
                accountId = "acc_test",
                resourceKind = "video",
                resourceId = "vid_1",
                authorUserId = "usr_b",
                body = "Listo",
                createdAtEpochSec = now + 60,
                parentCommentId = root.id,
            )
        val threads = CommentThreads.build(listOf(root, reply))
        assertEquals(1, threads.size)
        assertEquals(1, threads[0].replies.size)
        assertEquals(1, CommentThreads.unresolvedCount(listOf(root, reply)))
        assertEquals(
            1,
            CommentThreads.timelineComments(listOf(root, reply)).size,
        )
        assertEquals(
            0,
            CommentThreads.unresolvedCount(
                listOf(root.resolve("usr_a"), reply),
            ),
        )
    }

    @Test
    fun `retention purge plan respects legal hold`() {
        val candidates =
            listOf(
                RetentionPolicy.RetentionCandidate(
                    "video",
                    "vid_old",
                    now - 40 * 86_400L,
                    1000,
                ),
                RetentionPolicy.RetentionCandidate(
                    "video",
                    "vid_recent",
                    now - 10 * 86_400L,
                    2000,
                ),
                RetentionPolicy.RetentionCandidate(
                    "video",
                    "vid_hold",
                    now - 90 * 86_400L,
                    4000,
                ),
            )
        val plan =
            RetentionPolicy.purgePlan(
                candidates,
                now,
                legalHoldResourceIds = setOf("vid_hold"),
            )
        assertEquals(listOf("vid_old"), plan.map { it.resourceId })
        assertEquals(1000L, RetentionPolicy.reclaimableBytes(plan))
        assertEquals(
            20L,
            RetentionPolicy.daysUntilPurge(now - 10 * 86_400L, now),
        )
    }

    @Test
    fun `dependency graph impact and cycles`() {
        val edges =
            listOf(
                CatalogDependency(
                    "video",
                    "vid_1",
                    "template",
                    "tpl_1",
                    DependencyKind.VIDEO_USES_TEMPLATE,
                ),
                CatalogDependency(
                    "collection",
                    "col_1",
                    "video",
                    "vid_1",
                    DependencyKind.COLLECTION_CONTAINS_VIDEO,
                ),
                CatalogDependency(
                    "project",
                    "prj_1",
                    "video",
                    "vid_1",
                    DependencyKind.PROJECT_CONTAINS_VIDEO,
                ),
            )
        val graph = DependencyGraph(edges)
        val impact = graph.impactOf("template", "tpl_1")
        assertFalse(impact.isSafeToDelete)
        assertEquals(3, impact.transitiveDependents.size)
        assertTrue(graph.impactOf("collection", "col_1").isSafeToDelete)
        assertEquals(
            setOf("template:tpl_1"),
            graph.allDependencies("video", "vid_1"),
        )
        val order = graph.topologicalOrder()
        assertTrue(order.indexOf("template:tpl_1") < order.indexOf("video:vid_1"))
        val cyclic =
            DependencyGraph(
                edges +
                    CatalogDependency(
                        "template",
                        "tpl_1",
                        "video",
                        "vid_1",
                        DependencyKind.TEMPLATE_USES_ASSET,
                    ),
            )
        assertNotNull(cyclic.findCycle())
    }
}
