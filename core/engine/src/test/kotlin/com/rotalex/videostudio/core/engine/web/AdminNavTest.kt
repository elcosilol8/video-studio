package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AdminOpsTest {
    @Test fun healthAggregation() {
        assertEquals(
            "ok",
            HealthReport
                .aggregate(
                    mapOf("database" to true, "storage" to true, "queue" to true),
                    0,
                ).status,
        )
        assertEquals(
            "down",
            HealthReport
                .aggregate(
                    mapOf("database" to false, "queue" to true),
                    0,
                ).status,
        )
        assertEquals(
            "degraded",
            HealthReport
                .aggregate(
                    mapOf("database" to true, "queue" to false),
                    0,
                ).status,
        )
        assertTrue(
            HealthReport
                .aggregate(mapOf("database" to true), 5)
                .toJson()
                .render()
                .contains("\"status\":\"ok\""),
        )
    }

    @Test fun queueStats() {
        val now = 10_000_000L
        val jobs =
            listOf(
                RenderJobDto(
                    "j1",
                    "a1",
                    "v1",
                    RenderStatus.DONE,
                    0,
                    1080,
                    1920,
                    30,
                    createdAtMs = now - 600_000,
                    startedAtMs = now - 590_000,
                    finishedAtMs = now - 530_000,
                ),
                RenderJobDto(
                    "j2",
                    "a1",
                    "v1",
                    RenderStatus.QUEUED,
                    0,
                    1080,
                    1920,
                    30,
                    createdAtMs = now - 120_000,
                ),
                RenderJobDto(
                    "j3",
                    "a1",
                    "v1",
                    RenderStatus.FAILED,
                    0,
                    1080,
                    1920,
                    30,
                    createdAtMs = now - 300_000,
                    startedAtMs = now - 290_000,
                    finishedAtMs = now - 200_000,
                    errorMessage = "boom",
                ),
            )
        val stats = QueueStats.fromJobs(jobs, now)
        assertEquals(1, stats.queued)
        assertEquals(1, stats.doneLastHour)
        assertEquals(1, stats.failedLastHour)
        assertEquals(120_000, stats.oldestQueuedAgeMs)
        assertTrue(stats.avgRenderMs > 0)
    }

    @Test fun abuseGuard() {
        val guard = AbuseLimits.Guard(AbuseLimits.Limits(maxCommentsPerMinute = 2))
        guard.check("acc_1", "comment.create", 0)
        guard.check("acc_1", "comment.create", 1000)
        val ex =
            assertThrows(ApiException::class.java) {
                guard.check("acc_1", "comment.create", 2000)
            }
        assertEquals(429, ex.status.code)
        guard.check("acc_2", "comment.create", 2000) // other account unaffected
        guard.check("acc_1", "comment.create", 70_000) // window passed
        guard.check("acc_1", "unknown.action", 70_000) // no-op
    }

    @Test fun retention() {
        val day = 24 * 3600_000L
        assertFalse(RetentionPolicy.shouldPurgeTrash(0, 29 * day))
        assertTrue(RetentionPolicy.shouldPurgeTrash(0, 31 * day))
        val audit =
            listOf(
                AuditEntryDto("e1", "a1", "u1", "project.create", "project", "p1", 0),
                AuditEntryDto(
                    "e2",
                    "a1",
                    "u1",
                    "project.create",
                    "project",
                    "p2",
                    400 * day,
                ),
            )
        assertEquals(
            listOf("e2"),
            RetentionPolicy.auditToKeep(audit, 400 * day).map { it.id },
        )
    }

    @Test fun dataExportManifest() {
        val account = AccountDto("acc_1", "estudio", "Estudio", PlanTier.FREE, 0, "u1")
        val manifest =
            DataExport.manifest(
                account,
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                123,
            )
        assertEquals(1, manifest.long("formatVersion"))
        assertEquals(123, manifest.long("exportedAt"))
        assertEquals(0, manifest.obj("counts")!!.long("projects"))
    }
}

class NavigationUiTest {
    @Test fun routeRoundTrip() {
        val routes =
            listOf(
                AppRoute.Dashboard,
                AppRoute.Projects,
                AppRoute.Project("prj_1"),
                AppRoute.Editor("vid_1"),
                AppRoute.Calendar,
                AppRoute.Assets,
                AppRoute.Templates,
                AppRoute.Settings("security"),
                AppRoute.Members,
                AppRoute.Billing,
                AppRoute.Trash,
                AppRoute.Share("tok123"),
            )
        for (route in routes) {
            assertEquals(
                route,
                AppRoute.parse(route.path()),
                route.path(),
            )
        }
        assertNull(AppRoute.parse("/nope/deep/path"))
        assertEquals(AppRoute.Projects, AppRoute.parse("/projects?sort=name"))
        assertFalse(AppRoute.Share("t").requiresAuth)
        assertTrue(AppRoute.Editor("v").requiresAuth)
    }

    @Test fun navHistory() {
        var nav = NavState()
        nav = nav.navigate(AppRoute.Projects)
        nav = nav.navigate(AppRoute.Project("prj_1"))
        nav = nav.navigate(AppRoute.Project("prj_1")) // no-op
        assertEquals(2, nav.history.size)
        nav = nav.back()
        assertEquals(AppRoute.Projects, nav.route)
        nav = nav.forward()
        assertEquals(AppRoute.Project("prj_1"), nav.route)
        nav = nav.switchAccount("acc_2")
        assertEquals(AppRoute.Dashboard, nav.route)
        assertTrue(nav.history.isEmpty())
        assertEquals(2, NavState(route = AppRoute.Project("p")).breadcrumbs().size)
    }

    @Test fun listState() {
        var list = ListState<String>()
        list = list.toggleSelect("a").toggleSelect("b").toggleSelect("a")
        assertEquals(setOf("b"), list.selectedIds)
        list = list.selectAll(listOf("x", "y"))
        assertEquals(2, list.selectedIds.size)
        assertTrue(list.clearSelection().selectedIds.isEmpty())
        val sorted = list.toggleSort("name")
        assertEquals("name", sorted.sortKey)
        assertTrue(sorted.ascending)
        assertFalse(sorted.toggleSort("name").ascending)
        assertTrue(ListState<String>().isEmpty)
    }

    @Test fun settingsValidationAndJson() {
        val settings = UserSettings(locale = "en", theme = "dark", defaultFps = 60)
        assertTrue(settings.validate().isEmpty())
        val restored = UserSettings.fromJson(settings.toJson())
        assertEquals(settings, restored)
        assertTrue(UserSettings(locale = "fr").validate().isNotEmpty())
        assertTrue(UserSettings(defaultFps = 17).validate().isNotEmpty())
        assertTrue(UserSettings(autosaveSeconds = 1).validate().isNotEmpty())
    }

    @Test fun dashboardAndUpload() {
        assertEquals("Buen día", DashboardModel.greeting(9))
        assertEquals("Buenas noches", DashboardModel.greeting(23))
        val summary = DashboardModel.Summary(3, 12, 40, 900, 1000, 2, 5)
        assertTrue(summary.storageWarning)
        assertEquals(0.9, summary.storageFraction, 0.001)
        val plan = UploadClient.plan(10 * 1024 * 1024, 4 * 1024 * 1024)
        assertEquals(3, plan.chunkCount)
        assertEquals(8L * 1024 * 1024..10L * 1024 * 1024 - 1, plan.chunkRange(2))
        assertEquals(listOf(1), UploadClient.missingChunks(plan, setOf(0, 2)))
        val progress = UploadClient.Progress(5_000_000, 10_000_000, 0, 1000)
        assertEquals(0.5, progress.fraction, 0.001)
        assertEquals(1000, progress.etaMs)
        assertNull(UploadClient.acceptFile("clip.mp4", 1000, 10_000))
        assertTrue(UploadClient.acceptFile("evil.exe", 1000, 10_000) != null)
        assertTrue(UploadClient.acceptFile("clip.mp4", 20_000, 10_000) != null)
    }
}

class ToastsDialogsTest {
    @Test fun toastQueue() {
        var queue = ToastQueue(maxVisible = 2)
        queue = queue.push(Toast("t1", ToastKind.SUCCESS, "Guardado", createdAtMs = 0))
        queue = queue.push(Toast("t2", ToastKind.SUCCESS, "Guardado", createdAtMs = 100))
        assertEquals(1, queue.toasts.size) // deduped
        queue = queue.push(Toast("t3", ToastKind.ERROR, "Falló", createdAtMs = 0))
        assertEquals(1, queue.visible(60_000).size) // error never expires, success pruned
        assertEquals("alert", queue.toasts.last().ariaRole)
        assertTrue(queue.dismiss("t3").toasts.none { it.id == "t3" })
    }

    @Test fun dialogs() {
        val dialog = DialogState.deleteProject("Mi proyecto")
        assertFalse(dialog.confirmEnabled)
        assertTrue(dialog.type("Mi proyecto").confirmEnabled)
        assertFalse(dialog.type("Mi proyecto").setBusy(true).confirmEnabled)
        var stack =
            DialogStack()
                .open(dialog)
                .open(DialogState.unsavedChanges())
        assertEquals("unsaved", stack.top?.id)
        stack = stack.escape()
        assertEquals("delete-project", stack.top?.id)
        val busy = stack.updateTop { it.setBusy(true) }
        assertEquals(stack.dialogs.size, busy.escape().dialogs.size)
    }

    @Test fun focusTrapAndBanners() {
        assertEquals(0, FocusTrap.next(2, 3, backwards = false))
        assertEquals(2, FocusTrap.next(0, 3, backwards = true))
        assertEquals(-1, FocusTrap.next(0, 0, backwards = false))
        val banners =
            Banners.forSummary(
                DashboardModel.Summary(1, 1, 0, 1000, 1000, 2, 0),
                "es",
            )
        assertTrue(banners.any { it.id == "storage-full" && !it.dismissible })
        assertTrue(banners.any { it.id == "renders-pending" })
    }

    @Test fun relativeTime() {
        assertEquals("ahora", RelativeTime.format(1000, 2000))
        assertEquals("hace 5 min", RelativeTime.format(0, 5 * 60_000))
        assertEquals("2h ago", RelativeTime.format(0, 2 * 3600_000, "en"))
        assertEquals("1:05", RelativeTime.duration(65_000))
        assertEquals("1:01:05", RelativeTime.duration(3665_000))
        assertEquals("1.0 KB", RelativeTime.bytes(1024))
        assertEquals("500 B", RelativeTime.bytes(500))
    }
}
