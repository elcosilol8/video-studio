package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TeamCollaborationTest {
    private fun member(
        userId: String,
        role: AccountRole,
        email: String = "$userId@example.com",
    ): TeamMember = TeamMember(userId, "User $userId", email, role, Fixtures.NOW)

    private fun invite(
        email: String = "new@example.com",
        role: AccountRole = AccountRole.EDITOR,
        expiresAtMs: Long = Fixtures.NOW + 7L * 86_400_000,
    ): TeamInvite =
        TeamInvite(
            id = "inv-1",
            accountId = Fixtures.accountId,
            email = email,
            role = role,
            code = "ABCD-2345",
            invitedBy = "owner",
            createdAtMs = Fixtures.NOW,
            expiresAtMs = expiresAtMs,
        )

    @Test
    fun `invite validation role duplicates and seats`() {
        val team = TeamState(members = listOf(member("owner", AccountRole.OWNER)))
        assertTrue(
            team.invite(invite(), AccountRole.EDITOR, PlanTier.TEAM, Fixtures.NOW).isErr,
        )
        assertTrue(
            team
                .invite(
                    invite(role = AccountRole.OWNER),
                    AccountRole.OWNER,
                    PlanTier.TEAM,
                    Fixtures.NOW,
                ).isErr,
        )
        val invited =
            team
                .invite(
                    invite(),
                    AccountRole.ADMIN,
                    PlanTier.TEAM,
                    Fixtures.NOW,
                ).valueOrNull()!!
        assertEquals(1, invited.pendingInvites(Fixtures.NOW).size)
        // Duplicate pending invite rejected.
        assertTrue(
            invited
                .invite(
                    invite().copy(id = "inv-2"),
                    AccountRole.ADMIN,
                    PlanTier.TEAM,
                    Fixtures.NOW,
                ).isErr,
        )
        // Free plan has one seat: already full.
        assertTrue(
            team.invite(invite(), AccountRole.OWNER, PlanTier.FREE, Fixtures.NOW).isErr,
        )
    }

    @Test
    fun `accept invite by code and expiry`() {
        var team = TeamState(members = listOf(member("owner", AccountRole.OWNER)))
        team =
            team
                .invite(invite(), AccountRole.OWNER, PlanTier.TEAM, Fixtures.NOW)
                .valueOrNull()!!
        val accepted =
            team
                .acceptInvite(
                    "ABCD-2345",
                    member("new-user", AccountRole.VIEWER, email = "new@example.com"),
                    Fixtures.NOW + 1_000,
                ).valueOrNull()!!
        assertEquals(2, accepted.members.size)
        // Role comes from the invite, not the joining profile.
        assertEquals(AccountRole.EDITOR, accepted.member("new-user")!!.role)
        // Second use fails.
        assertTrue(
            accepted
                .acceptInvite(
                    "ABCD-2345",
                    member("other", AccountRole.VIEWER),
                    Fixtures.NOW,
                ).isErr,
        )
        // Expired invite fails.
        var expiredTeam = TeamState(members = listOf(member("owner", AccountRole.OWNER)))
        expiredTeam =
            expiredTeam
                .invite(
                    invite(expiresAtMs = Fixtures.NOW + 1_000),
                    AccountRole.OWNER,
                    PlanTier.TEAM,
                    Fixtures.NOW,
                ).valueOrNull()!!
        assertTrue(
            expiredTeam
                .acceptInvite(
                    "ABCD-2345",
                    member("late", AccountRole.VIEWER),
                    Fixtures.NOW + 2_000,
                ).isErr,
        )
    }

    @Test
    fun `last owner protections`() {
        val team =
            TeamState(
                members =
                    listOf(
                        member("owner", AccountRole.OWNER),
                        member("admin", AccountRole.ADMIN),
                    ),
            )
        assertTrue(
            team.changeRole("owner", AccountRole.ADMIN, AccountRole.OWNER).isErr,
        )
        assertTrue(team.removeMember("owner", AccountRole.ADMIN).isErr)
        val promoted =
            team
                .changeRole("admin", AccountRole.OWNER, AccountRole.OWNER)
                .valueOrNull()!!
        assertEquals(2, promoted.owners.size)
        // Now demotion is allowed.
        assertTrue(
            promoted.changeRole("owner", AccountRole.ADMIN, AccountRole.OWNER).isOk,
        )
        // Admin cannot promote to owner.
        assertTrue(
            team.changeRole("admin", AccountRole.OWNER, AccountRole.ADMIN).isErr,
        )
    }

    @Test
    fun `invite codes are deterministic from seed`() {
        assertEquals(mintInviteCode(SeededRng(5)), mintInviteCode(SeededRng(5)))
        assertEquals(9, mintInviteCode(SeededRng(5)).length)
    }

    @Test
    fun `comment threads anchored first unresolved first`() {
        fun comment(
            id: String,
            atVideoMs: Long? = null,
            resolved: Boolean = false,
            parentId: String? = null,
            createdAtMs: Long = Fixtures.NOW,
        ): Comment =
            Comment(
                id = id,
                projectId = Fixtures.projectId,
                videoId = Fixtures.videoId,
                authorId = "u1",
                authorName = "Jessica",
                body = "note $id",
                atVideoMs = atVideoMs,
                createdAtMs = createdAtMs,
                resolved = resolved,
                parentId = parentId,
            )
        val threads =
            buildThreads(
                listOf(
                    comment("c-resolved", atVideoMs = 1_000, resolved = true),
                    comment("c-late", atVideoMs = 20_000),
                    comment("c-early", atVideoMs = 5_000),
                    comment("c-reply", parentId = "c-early", createdAtMs = Fixtures.NOW + 1),
                    comment("c-general"),
                ),
            )
        assertEquals(
            listOf("c-early", "c-late", "c-general", "c-resolved"),
            threads.map { it.root.id },
        )
        assertEquals(1, threads.first().replies.size)
        assertTrue(validateCommentBody("  hi  ").isOk)
        assertTrue(validateCommentBody("").isErr)
    }

    @Test
    fun `presence filters stale entries`() {
        val entries =
            listOf(
                PresenceEntry("u1", "Ana", Fixtures.projectId, Fixtures.NOW),
                PresenceEntry("u2", "Ben", Fixtures.projectId, Fixtures.NOW - 120_000),
                PresenceEntry("u3", "Cid", Fixtures.projectId2, Fixtures.NOW),
            )
        val active = activePresence(entries, Fixtures.projectId, Fixtures.NOW)
        assertEquals(listOf("u1"), active.map { it.userId })
    }
}

class AssetLibraryTest {
    private fun asset(
        id: String,
        kind: MediaKind = MediaKind.VIDEO,
        sizeMb: Long = 10,
        downloaded: Boolean = true,
        useCount: Int = 0,
        lastUsedAtMs: Long? = null,
    ): AssetSummary =
        AssetSummary(
            id = AssetId(id),
            accountId = Fixtures.accountId,
            name = "$id.mp4",
            kind = kind,
            sizeBytes = sizeMb * Bytes.MB,
            localUri = if (downloaded) "file:///$id" else null,
            createdAtMs = Fixtures.NOW,
            lastUsedAtMs = lastUsedAtMs,
            useCount = useCount,
        )

    @Test
    fun `filter and sort assets`() {
        val assets =
            listOf(
                asset("a", MediaKind.VIDEO, sizeMb = 50, useCount = 2),
                asset("b", MediaKind.AUDIO, sizeMb = 5, useCount = 9),
                asset("c", MediaKind.VIDEO, sizeMb = 20, downloaded = false),
            )
        assertEquals(
            2,
            filterAssets(assets, AssetKindFilter.VIDEO, "").size,
        )
        assertEquals(
            1,
            filterAssets(assets, AssetKindFilter.VIDEO, "", onlyDownloaded = true).size,
        )
        assertEquals(
            "b",
            sortAssets(assets, AssetSort.MOST_USED).first().id.value,
        )
        assertEquals(
            "a",
            sortAssets(assets, AssetSort.SIZE).first().id.value,
        )
    }

    @Test
    fun `collections add remove reorder`() {
        var collection = AssetCollection("col-1", "B-roll")
        collection = collection.add(AssetId("a")).add(AssetId("b")).add(AssetId("a"))
        assertEquals(2, collection.assetIds.size)
        collection = collection.reorder(0, 1)
        assertEquals(listOf(AssetId("b"), AssetId("a")), collection.assetIds)
        collection = collection.remove(AssetId("b"))
        assertEquals(listOf(AssetId("a")), collection.assetIds)
        assertEquals(collection, collection.reorder(5, 0))
    }

    @Test
    fun `delete decision warns when in use`() {
        val usage =
            AssetUsage(
                AssetId("a"),
                setOf(Fixtures.projectId),
                setOf(Fixtures.videoId),
            )
        assertTrue(
            assetDeleteDecision(asset("a"), usage, AccountRole.EDITOR)
                is AssetDeleteDecision.WarnInUse,
        )
        assertEquals(
            AssetDeleteDecision.SafeToDelete,
            assetDeleteDecision(
                asset("a"),
                AssetUsage(AssetId("a"), emptySet(), emptySet()),
                AccountRole.EDITOR,
            ),
        )
        assertTrue(
            assetDeleteDecision(asset("a"), usage, AccountRole.VIEWER)
                is AssetDeleteDecision.Blocked,
        )
        assertEquals("Used in 1 project", usage.summary)
    }

    @Test
    fun `fetch decision defers large originals on metered`() {
        val remote = asset("big", sizeMb = 200, downloaded = false)
        val metered = ConnectivityState.Online(Transport.CELLULAR, metered = true)
        assertEquals(
            AssetFetch.DEFER,
            assetFetchDecision(remote, neededForEditing = true, metered, NetworkPreferences()),
        )
        assertEquals(
            AssetFetch.THUMBNAIL_ONLY,
            assetFetchDecision(remote, neededForEditing = false, metered, NetworkPreferences()),
        )
        val wifi = ConnectivityState.Online(Transport.WIFI, metered = false)
        assertEquals(
            AssetFetch.ORIGINAL,
            assetFetchDecision(remote, neededForEditing = true, wifi, NetworkPreferences()),
        )
        val small = asset("small", sizeMb = 2, downloaded = false)
        assertEquals(
            AssetFetch.ORIGINAL,
            assetFetchDecision(small, neededForEditing = true, metered, NetworkPreferences()),
        )
    }
}

class DataExportBackupTest {
    private fun manifest(): ProjectArchiveManifest =
        ProjectArchiveManifest(
            projectId = Fixtures.projectId,
            projectTitle = "Launch teaser",
            exportedAtMs = Fixtures.NOW,
            exportedByAccountId = Fixtures.accountId,
            appVersion = "1.4.0",
            entries =
                listOf(
                    ArchiveEntry(
                        "project.json",
                        10_000,
                        "a".repeat(64),
                        ArchiveEntryKind.PROJECT_DOCUMENT,
                    ),
                    ArchiveEntry(
                        "videos/vid-1.json",
                        20_000,
                        "b".repeat(64),
                        ArchiveEntryKind.VIDEO_DOCUMENT,
                    ),
                    ArchiveEntry(
                        "assets/clip.mp4",
                        5 * Bytes.MB,
                        "c".repeat(64),
                        ArchiveEntryKind.ASSET,
                    ),
                ),
        )

    @Test
    fun `manifest codec round trips and validates`() {
        val original = manifest()
        assertTrue(original.isValid())
        assertEquals(1, original.assetCount)
        assertEquals(original, ProjectArchiveManifest.decode(original.encode()))
    }

    @Test
    fun `manifest validation catches unsafe and future archives`() {
        val unsafe =
            manifest().copy(
                entries =
                    manifest().entries +
                        ArchiveEntry(
                            "../escape.txt",
                            1,
                            "d".repeat(64),
                            ArchiveEntryKind.ASSET,
                        ),
            )
        assertFalse(unsafe.isValid())
        val future = manifest().copy(formatVersion = 99)
        assertTrue(future.validate().any { it.contains("newer") })
        val noProject =
            manifest().copy(
                entries =
                    manifest().entries.filter {
                        it.kind != ArchiveEntryKind.PROJECT_DOCUMENT
                    },
            )
        assertFalse(noProject.isValid())
    }

    @Test
    fun `export plan sizes by options`() {
        val assets =
            listOf(
                AssetSummary(
                    AssetId("a"),
                    Fixtures.accountId,
                    "a.mp4",
                    MediaKind.VIDEO,
                    sizeBytes = 100 * Bytes.MB,
                ),
            )
        val full =
            planExport(
                Fixtures.project(),
                listOf(Fixtures.video()),
                assets,
                renderOutputs = emptyList(),
                includeRenderOutputs = false,
                includeOriginalAssets = true,
            )
        val light =
            planExport(
                Fixtures.project(),
                listOf(Fixtures.video()),
                assets,
                renderOutputs = emptyList(),
                includeRenderOutputs = false,
                includeOriginalAssets = false,
            )
        assertTrue(full.estimatedBytes > light.estimatedBytes)
        assertEquals(full.entryCount, light.entryCount)
    }

    @Test
    fun `account deletion flow and grace period`() {
        var state = AccountDeletionState(sharedProjectCount = 2)
        assertTrue(state.warnings.isNotEmpty())
        state = state.advance(Fixtures.NOW)
        assertEquals(DeletionStep.CONFIRM_IDENTITY, state.step)
        state = state.advance(Fixtures.NOW)
        state = state.advance(Fixtures.NOW)
        assertEquals(DeletionStep.GRACE_PERIOD, state.step)
        assertEquals(30, state.daysUntilPurge(Fixtures.NOW))
        // Cancel works during grace.
        assertEquals(DeletionStep.EXPLAIN, state.cancel()!!.step)
        // Purge after grace.
        val purged = state.advance(Fixtures.NOW + AccountDeletionState.GRACE_PERIOD_MS)
        assertEquals(DeletionStep.PURGED, purged.step)
        assertEquals(null, purged.cancel())
    }

    @Test
    fun `wipe plans by reason`() {
        assertTrue(wipePlan(WipeReason.SIGN_OUT).contains(WipeTarget.TOKENS))
        assertFalse(wipePlan(WipeReason.ACCOUNT_SWITCH).contains(WipeTarget.TOKENS))
        assertTrue(wipePlan(WipeReason.ACCOUNT_SWITCH).contains(WipeTarget.OUTBOX))
    }
}
