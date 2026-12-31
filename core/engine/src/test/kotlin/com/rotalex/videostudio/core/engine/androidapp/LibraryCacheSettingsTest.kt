package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProjectLibraryTest {
    private val projects =
        listOf(
            Fixtures.project(ProjectId("prj-1"), "Launch teaser", Fixtures.NOW, favorite = true, tags = listOf("promo")),
            Fixtures.project(ProjectId("prj-2"), "Tutorial series", Fixtures.NOW - 86_400_000),
            Fixtures.project(ProjectId("prj-3"), "Old draft", Fixtures.NOW - 30L * 86_400_000, archived = true),
            Fixtures.project(ProjectId("prj-4"), "Deleted thing", Fixtures.NOW, trashed = true),
        )

    @Test
    fun `filters by tab and query`() {
        assertEquals(2, filterProjects(projects, ProjectFilter.ALL, "", Fixtures.NOW).size)
        assertEquals(1, filterProjects(projects, ProjectFilter.FAVORITES, "", Fixtures.NOW).size)
        assertEquals(1, filterProjects(projects, ProjectFilter.ARCHIVED, "", Fixtures.NOW).size)
        assertEquals(1, filterProjects(projects, ProjectFilter.TRASH, "", Fixtures.NOW).size)
        assertEquals(
            1,
            filterProjects(projects, ProjectFilter.ALL, "promo", Fixtures.NOW).size,
        )
        assertEquals(
            2,
            filterProjects(projects, ProjectFilter.RECENT, "", Fixtures.NOW).size,
        )
    }

    @Test
    fun `sorting modes`() {
        val visible = filterProjects(projects, ProjectFilter.ALL, "", Fixtures.NOW)
        assertEquals(
            "Launch teaser",
            sortProjects(visible, ProjectSort.RECENTLY_UPDATED).first().title,
        )
        assertEquals(
            "Launch teaser",
            sortProjects(visible, ProjectSort.TITLE_ASC).first().title,
        )
        assertEquals(
            "Tutorial series",
            sortProjects(visible, ProjectSort.TITLE_DESC).first().title,
        )
    }

    @Test
    fun `search ranking prefers exact and prefix title matches`() {
        val ranked =
            rankSearchResults(
                listOf(
                    Fixtures.project(ProjectId("prj-a"), "My launch video"),
                    Fixtures.project(ProjectId("prj-b"), "Launch"),
                    Fixtures.project(ProjectId("prj-c"), "Launch teaser"),
                    Fixtures.project(ProjectId("prj-d"), "Unrelated", tags = listOf("launch")),
                ),
                "launch",
            )
        assertEquals(
            listOf("prj-b", "prj-c", "prj-a", "prj-d"),
            ranked.map { it.id.value },
        )
    }

    @Test
    fun `bulk selection and available actions`() {
        var selection = BulkSelection().toggle(Fixtures.projectId)
        assertTrue(selection.active)
        selection = selection.toggle(Fixtures.projectId)
        assertTrue(selection.isEmpty)
        selection = selection.selectAll(listOf(Fixtures.projectId, Fixtures.projectId2))
        assertEquals(2, selection.count)

        val trashed = listOf(Fixtures.project(trashed = true))
        val adminActions = availableBulkActions(trashed, AccountRole.ADMIN)
        assertTrue(adminActions.contains(BulkAction.DELETE_FOREVER))
        assertTrue(adminActions.contains(BulkAction.RESTORE))
        val editorActions = availableBulkActions(trashed, AccountRole.EDITOR)
        assertFalse(editorActions.contains(BulkAction.DELETE_FOREVER))
        assertTrue(availableBulkActions(trashed, AccountRole.VIEWER).isEmpty())
    }

    @Test
    fun `trash policy timeline`() {
        val trashedAt = Fixtures.NOW
        assertEquals(30, TrashPolicy.daysLeft(trashedAt, Fixtures.NOW))
        assertFalse(TrashPolicy.shouldWarn(trashedAt, Fixtures.NOW))
        assertTrue(
            TrashPolicy.shouldWarn(trashedAt, Fixtures.NOW + 26L * 86_400_000),
        )
        assertTrue(
            TrashPolicy.shouldPurge(trashedAt, Fixtures.NOW + 31L * 86_400_000),
        )
        assertEquals(0, TrashPolicy.daysLeft(trashedAt, Fixtures.NOW + 31L * 86_400_000))
    }

    @Test
    fun `unique titles and validation`() {
        assertEquals("Video", uniqueTitle("Video", listOf("Other")))
        assertEquals("Video (2)", uniqueTitle("Video", listOf("video")))
        assertEquals(
            "Video (3)",
            uniqueTitle("Video", listOf("Video", "Video (2)")),
        )
        assertTrue(validateProjectTitle("  Hello  ").valueOrNull() == "Hello")
        assertTrue(validateProjectTitle("   ").isErr)
        assertTrue(validateProjectTitle("x".repeat(121)).isErr)
    }

    @Test
    fun `home feed composition`() {
        val feed =
            buildHomeFeed(
                projects = projects,
                renderQueue = RenderQueueState(jobs = listOf(Fixtures.job())),
                sync = SyncState(outbox = Outbox(listOf(Fixtures.mutation()))),
                quota = null,
            )
        assertEquals(2, feed.recentProjects.size)
        assertEquals(1, feed.favoriteProjects.size)
        assertEquals(1, feed.activeRenderCount)
        assertEquals(1, feed.pendingSyncCount)
    }

    @Test
    fun `date grouping`() {
        val day = 86_400_000L
        assertEquals(
            DateGroup.TODAY,
            dateGroupFor(Fixtures.NOW, Fixtures.NOW - 1_000, Fixtures.NOW - day, Fixtures.NOW - 7 * day, Fixtures.NOW - 30 * day),
        )
        assertEquals(
            DateGroup.OLDER,
            dateGroupFor(
                Fixtures.NOW - 60 * day,
                Fixtures.NOW,
                Fixtures.NOW - day,
                Fixtures.NOW - 7 * day,
                Fixtures.NOW - 30 * day,
            ),
        )
    }
}

class MediaImportTest {
    private fun media(
        name: String = "clip.mp4",
        mime: String? = "video/mp4",
        size: Long = 50 * Bytes.MB,
        durationMs: Long? = 30_000,
        width: Int? = 1080,
        height: Int? = 1920,
        hash: String? = null,
    ): PickedMedia =
        PickedMedia(
            uri = "content://media/$name",
            displayName = name,
            mimeType = mime,
            sizeBytes = size,
            durationMs = durationMs,
            widthPx = width,
            heightPx = height,
            contentHash = hash,
        )

    @Test
    fun `kind detection by mime then extension`() {
        assertEquals(MediaKind.VIDEO, mediaKindFor("video/mp4", "x.bin"))
        assertEquals(MediaKind.AUDIO, mediaKindFor(null, "song.flac"))
        assertEquals(MediaKind.IMAGE, mediaKindFor(null, "photo.HEIC"))
        assertEquals(MediaKind.FONT, mediaKindFor(null, "font.ttf"))
        assertEquals(MediaKind.UNKNOWN, mediaKindFor(null, "archive.zip"))
    }

    @Test
    fun `import plans by format`() {
        val limits = ImportLimits()
        val mp4 = planImport(media(), limits) as ImportVerdict.Accepted
        assertTrue(mp4.plan.actions.contains(ImportAction.COPY_AS_IS))
        assertTrue(mp4.plan.actions.contains(ImportAction.GENERATE_THUMBNAIL))

        val mov =
            planImport(
                media(name = "clip.mov", mime = "video/quicktime"),
                limits,
            ) as ImportVerdict.Accepted
        assertTrue(mov.plan.actions.contains(ImportAction.REMUX))

        val avi =
            planImport(
                media(name = "clip.avi", mime = "video/x-msvideo"),
                limits,
            ) as ImportVerdict.Accepted
        assertTrue(avi.plan.actions.contains(ImportAction.TRANSCODE))

        val uhd =
            planImport(
                media(width = 2160, height = 3840),
                limits,
            ) as ImportVerdict.Accepted
        assertTrue(uhd.plan.actions.contains(ImportAction.GENERATE_PROXY))
        assertTrue(uhd.plan.estimatedStoredBytes > 50 * Bytes.MB)
    }

    @Test
    fun `import rejections`() {
        val limits = ImportLimits(maxFileBytes = 10 * Bytes.MB)
        val tooBig = planImport(media(), limits)
        assertTrue(tooBig is ImportVerdict.Rejected)
        assertEquals("file_too_large", (tooBig as ImportVerdict.Rejected).reason)

        val unknown =
            planImport(
                media(name = "x.zip", mime = "application/zip", size = 1_000),
                ImportLimits(),
            )
        assertEquals(
            "unsupported_type",
            (unknown as ImportVerdict.Rejected).reason,
        )

        val noStorage =
            planImport(
                media(),
                ImportLimits(),
                freeStorageBytes = 1_000,
            )
        assertEquals(
            "insufficient_storage",
            (noStorage as ImportVerdict.Rejected).reason,
        )
    }

    @Test
    fun `duplicate detection by content hash`() {
        val existing = mapOf("hash-1" to AssetId("ast-1"))
        val verdict = planImport(media(hash = "hash-1"), ImportLimits(), existing)
        assertTrue(verdict is ImportVerdict.Duplicate)
        assertEquals(AssetId("ast-1"), (verdict as ImportVerdict.Duplicate).existingAssetId)
    }

    @Test
    fun `batch import dedups within batch and respects storage`() {
        val items =
            listOf(
                media(name = "a.mp4", hash = "h1"),
                media(name = "a-copy.mp4", hash = "h1"),
                media(name = "b.mp4", hash = "h2"),
            )
        val plan = planBatchImport(items, ImportLimits())
        assertEquals(2, plan.accepted.size)
        assertEquals(1, plan.duplicates.size)
        assertTrue(plan.totalStoredBytes > 0)
    }

    @Test
    fun `file name sanitising`() {
        assertEquals("my_video.mp4", sanitiseFileName("my/video.mp4"))
        assertEquals("media", sanitiseFileName("///"))
        assertTrue(sanitiseFileName("a".repeat(200) + ".mp4").length <= 120)
    }

    @Test
    fun `upload chunk planning resumes`() {
        val chunks = planUploadChunks(totalBytes = 12 * Bytes.MB, chunkBytes = 5 * Bytes.MB)
        assertEquals(3, chunks.size)
        assertEquals(12 * Bytes.MB, chunks.sumOf { it.sizeBytes })
        val resumed =
            planUploadChunks(
                totalBytes = 12 * Bytes.MB,
                chunkBytes = 5 * Bytes.MB,
                alreadyUploadedBytes = 5 * Bytes.MB,
            )
        assertEquals(2, resumed.size)
        assertEquals(5 * Bytes.MB, resumed.first().offsetBytes)
        assertTrue(planUploadChunks(0).isEmpty())
    }

    @Test
    fun `rotation swaps display dimensions`() {
        val rotated = media(width = 1920, height = 1080).copy(rotationDegrees = 90)
        assertEquals(1080, rotated.displayWidthPx)
        assertEquals(1920, rotated.displayHeightPx)
    }
}

class CacheStorageTest {
    private fun entry(
        key: String,
        sizeMb: Long,
        category: CacheCategory = CacheCategory.THUMBNAILS,
        accessedAtMs: Long = Fixtures.NOW,
        pinned: Boolean = false,
        accessCount: Int = 0,
    ): CacheEntry =
        CacheEntry(
            key = key,
            category = category,
            sizeBytes = sizeMb * Bytes.MB,
            createdAtMs = Fixtures.NOW,
            lastAccessAtMs = accessedAtMs,
            accessCount = accessCount,
            pinned = pinned,
        )

    @Test
    fun `lru eviction keeps recent and pinned`() {
        val index = CacheIndex(CachePolicy(maxBytes = 100 * Bytes.MB))
        index.put(entry("old", 60, accessedAtMs = Fixtures.NOW - 100_000), Fixtures.NOW)
        index.put(entry("pinned", 30, accessedAtMs = Fixtures.NOW - 200_000, pinned = true), Fixtures.NOW)
        val evicted = index.put(entry("new", 60), Fixtures.NOW)!!
        assertTrue(evicted.contains("old"))
        assertTrue(index.contains("pinned"))
        assertTrue(index.contains("new"))
        assertTrue(index.totalBytes <= 100 * Bytes.MB)
    }

    @Test
    fun `entry larger than cap is refused`() {
        val index = CacheIndex(CachePolicy(maxBytes = 10 * Bytes.MB))
        assertEquals(null, index.put(entry("huge", 50), Fixtures.NOW))
    }

    @Test
    fun `ttl expiry on get and purge`() {
        val index = CacheIndex()
        val old =
            entry("frame", 1, CacheCategory.PREVIEW_FRAMES)
                .copy(createdAtMs = Fixtures.NOW - 2L * 86_400_000)
        index.put(old, Fixtures.NOW)
        assertEquals(null, index.get("frame", Fixtures.NOW))

        index.put(
            entry("resp", 1, CacheCategory.NETWORK_RESPONSES)
                .copy(createdAtMs = Fixtures.NOW - 2 * 3600_000),
            Fixtures.NOW,
        )
        assertTrue(index.purgeExpired(Fixtures.NOW) > 0)
        assertFalse(index.contains("resp"))
    }

    @Test
    fun `category caps evict within category`() {
        val policy =
            CachePolicy(
                maxBytes = 1 * Bytes.GB,
                categoryCaps = mapOf(CacheCategory.PROXIES to 50 * Bytes.MB),
            )
        val index = CacheIndex(policy)
        index.put(entry("p1", 40, CacheCategory.PROXIES, accessedAtMs = Fixtures.NOW - 1_000), Fixtures.NOW)
        index.put(entry("p2", 40, CacheCategory.PROXIES), Fixtures.NOW)
        assertFalse(index.contains("p1"))
        assertTrue(index.contains("p2"))
        assertEquals(40 * Bytes.MB, index.bytesFor(CacheCategory.PROXIES))
    }

    @Test
    fun `clear account and category`() {
        val index = CacheIndex()
        index.put(entry("a", 10).copy(accountId = Fixtures.accountId), Fixtures.NOW)
        index.put(entry("b", 10).copy(accountId = Fixtures.otherAccountId), Fixtures.NOW)
        assertEquals(10 * Bytes.MB, index.clearAccount(Fixtures.accountId))
        assertFalse(index.contains("a"))
        assertTrue(index.contains("b"))
    }

    @Test
    fun `storage report and preflight check`() {
        val report =
            StorageReport(
                totalDeviceBytes = 128 * Bytes.GB,
                freeDeviceBytes = 800 * Bytes.MB,
                appBytesByCategory =
                    mapOf(
                        CacheCategory.THUMBNAILS to 300 * Bytes.MB,
                        CacheCategory.PROXIES to 700 * Bytes.MB,
                    ),
                projectDataBytes = 2 * Bytes.GB,
                databaseBytes = 50 * Bytes.MB,
            )
        assertTrue(report.isLowStorage)
        assertEquals(StorageWarning.LOW, storageWarning(report))
        assertEquals(CacheCategory.PROXIES, report.largestCategory())
        val check = checkStorageFor(neededOutputBytes = 600 * Bytes.MB, report = report)
        assertFalse(check.ok)
        assertTrue(check.suggestion!!.contains("cache", ignoreCase = true))
        val okCheck = checkStorageFor(neededOutputBytes = 100 * Bytes.MB, report = report)
        assertTrue(okCheck.ok)
    }
}

class SettingsTest {
    @Test
    fun `codec round trips`() {
        val settings =
            AppSettings(
                theme = ThemeMode.DARK,
                language = AppLanguage.SPANISH,
                defaultResolution = DefaultResolution.P720,
                defaultFps = 60,
                renderPolicy = RenderPolicy(requireCharging = true, minBatteryPercent = 35),
                notificationPreferences =
                    NotificationPreferences(
                        quietHours = QuietHours.of(23, 7),
                    ),
                onboardingDone = true,
                lastSeenVersion = "1.4.0",
            )
        val decoded = SettingsCodec.decode(SettingsCodec.encode(settings))
        assertEquals(settings.theme, decoded.theme)
        assertEquals(settings.language, decoded.language)
        assertEquals(settings.defaultResolution, decoded.defaultResolution)
        assertEquals(60, decoded.defaultFps)
        assertTrue(decoded.renderPolicy.requireCharging)
        assertEquals(35, decoded.renderPolicy.minBatteryPercent)
        assertEquals(
            QuietHours.of(23, 7),
            decoded.notificationPreferences.quietHours,
        )
        assertTrue(decoded.onboardingDone)
        assertEquals("1.4.0", decoded.lastSeenVersion)
    }

    @Test
    fun `migration from v1 schema`() {
        val v1 =
            mapOf(
                "schemaVersion" to "1",
                "dark_mode" to "true",
                "resolution_height" to "720",
                "wifi_only" to "true",
                "render_on_battery" to "false",
            )
        val decoded = SettingsCodec.decode(v1)
        assertEquals(ThemeMode.DARK, decoded.theme)
        assertEquals(DefaultResolution.P720, decoded.defaultResolution)
        assertFalse(decoded.networkPreferences.syncOnMetered)
        assertTrue(decoded.renderPolicy.requireCharging)
        assertEquals(AppSettings.CURRENT_SCHEMA, decoded.schemaVersion)
    }

    @Test
    fun `corrupt values fall back to defaults`() {
        val decoded =
            SettingsCodec.decode(
                mapOf(
                    "schemaVersion" to "4",
                    "theme" to "PURPLE",
                    "defaultFps" to "not-a-number",
                    "cacheLimitBytes" to "-5",
                ),
            )
        assertEquals(ThemeMode.SYSTEM, decoded.theme)
        assertEquals(30, decoded.defaultFps)
        assertTrue(decoded.cacheLimitBytes >= 100 * Bytes.MB)
    }

    @Test
    fun `settings rows reflect plan and permission`() {
        val rows =
            settingsRows(
                AppSettings(defaultResolution = DefaultResolution.P2160),
                PlanTier.FREE,
                NotificationPermission.DENIED_PERMANENT,
            )
        val resolution = rows.first { it.id == "defaultResolution" }
        assertTrue(resolution.summary.contains("needs upgrade"))
        val notifications = rows.first { it.id == "notifications" }
        assertTrue(notifications.summary.contains("system settings"))
    }
}
