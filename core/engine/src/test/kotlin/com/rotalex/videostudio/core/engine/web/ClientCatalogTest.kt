package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WebClientTest {
    @Test fun retryPolicy() {
        val policy = RetryPolicy()
        assertTrue(policy.shouldRetry(HttpMethod.GET, 500, 0, false))
        assertTrue(policy.shouldRetry(HttpMethod.GET, null, 0, false))
        assertFalse(policy.shouldRetry(HttpMethod.GET, 404, 0, false))
        assertFalse(policy.shouldRetry(HttpMethod.POST, 500, 0, false))
        assertTrue(policy.shouldRetry(HttpMethod.POST, 500, 0, true))
        assertFalse(policy.shouldRetry(HttpMethod.GET, 500, 4, false))
        val rng = SeededRandom(1)
        assertTrue(policy.delayMs(2, null, rng) > policy.delayMs(0, null, rng))
        assertEquals(5000, policy.delayMs(0, 5, rng))
    }

    @Test fun apiClientRetriesThenSucceeds() {
        var calls = 0
        val client =
            ApiClient(
                Transport {
                    calls++
                    if (calls < 3) ClientResponse(503, "{}") else ClientResponse(200, """{"ok":true}""")
                },
                rng = SeededRandom(2),
            )
        val result = client.execute(ClientRequest(HttpMethod.GET, "/x"))
        assertEquals(200, result.response.status)
        assertEquals(3, result.attempts)
        assertEquals(2, result.delaysMs.size)
        var postCalls = 0
        val postClient =
            ApiClient(
                Transport {
                    postCalls++
                    ClientResponse(500, "{}")
                },
            )
        val postResult = postClient.execute(ClientRequest(HttpMethod.POST, "/x", "{}"))
        assertEquals(1, postResult.attempts) // no idempotency key: no retry
        val keyed = ApiClient(Transport { ClientResponse(500, "{}") })
        val keyedResult =
            keyed.execute(
                ClientRequest(HttpMethod.POST, "/x", "{}", idempotencyKey = "k-12345678"),
            )
        assertEquals(4, keyedResult.attempts)
    }

    @Test fun responseCacheDecisions() {
        val cache = ResponseCache()
        assertEquals(ResponseCache.Decision.MISS, cache.lookup("/a", 0).first)
        cache.store("/a", ClientResponse(200, "{}", etag = "\"e1\""), 0, maxAgeMs = 1000)
        assertEquals(ResponseCache.Decision.FRESH, cache.lookup("/a", 500).first)
        assertEquals(ResponseCache.Decision.STALE_REVALIDATE, cache.lookup("/a", 2000).first)
        val (decision, entry) = cache.lookup("/a", 10_000_000)
        assertEquals(ResponseCache.Decision.MISS, decision)
        assertEquals("\"e1\"", entry!!.etag)
        cache.store("/accounts/1/projects", ClientResponse(200, "{}"), 0)
        assertEquals(1, cache.invalidate("/accounts/1"))
    }

    @Test fun autosaveDebounce() {
        val autosave = AutosavePolicy(debounceMs = 1000, maxWaitMs = 5000)
        assertFalse(autosave.shouldSave(0))
        autosave.edited(0)
        assertFalse(autosave.shouldSave(500))
        autosave.edited(800)
        assertFalse(autosave.shouldSave(1500))
        assertTrue(autosave.shouldSave(1800))
        autosave.saveStarted()
        assertFalse(autosave.shouldSave(2000))
        autosave.saveSucceeded(2000)
        assertFalse(autosave.isDirty())
        autosave.edited(3000)
        assertTrue(autosave.shouldSave(8000)) // max wait
        assertEquals(4000, autosave.nextSaveAtMs())
    }

    @Test fun offlineQueueCoalesceAndPoison() {
        val queue = OfflineQueue()
        queue.enqueue(
            QueuedMutation(
                "m1",
                ClientRequest(HttpMethod.PUT, "/doc", "v1"),
                0,
                coalesceKey = "doc",
            ),
        )
        queue.enqueue(
            QueuedMutation(
                "m2",
                ClientRequest(HttpMethod.PUT, "/doc", "v2"),
                1,
                coalesceKey = "doc",
            ),
        )
        assertEquals(1, queue.size())
        assertEquals("v2", queue.peek()!!.request.bodyJson)
        queue.enqueue(
            QueuedMutation(
                "m3",
                ClientRequest(HttpMethod.POST, "/render"),
                2,
            ),
        )
        assertFalse(queue.failed("m3", 503))
        assertTrue(queue.failed("m3", 422)) // poison dropped
        assertEquals(1, queue.size())
        assertTrue(queue.ack("m2"))
        assertEquals(0, queue.size())
    }

    @Test fun optimisticDocument() {
        val doc = OptimisticDocument("v1", 1)
        doc.applyLocal("v2-local")
        assertEquals("v2-local", doc.current)
        assertEquals("v1", doc.rollback())
        doc.applyLocal("v2")
        doc.confirm(2)
        assertEquals("v2", doc.confirmed)
        assertEquals(2, doc.confirmedVersion)
        doc.applyLocal("v3-local")
        val rebased = doc.rebase("v3-server", 3) { server, local -> "$server+$local" }
        assertTrue(rebased)
        assertEquals("v3-server+v3-local", doc.current)
        assertEquals("v3-server", doc.confirmed)
    }

    @Test fun presence() {
        val tracker = PresenceTracker(staleAfterMs = 1000)
        tracker.update(
            PresenceUser(
                "u1",
                "Ana",
                PresenceTracker.colorFor("u1"),
                90,
                setOf("clip_a"),
                0,
                editingClipId = "clip_a",
            ),
        )
        tracker.update(
            PresenceUser(
                "u2",
                "Beto",
                PresenceTracker.colorFor("u2"),
                120,
                emptySet(),
                0,
            ),
        )
        assertEquals(2, tracker.active(500).size)
        assertEquals(1, tracker.active(500, excludeUserId = "u1").size)
        assertEquals("Ana", tracker.editorsOf("clip_a", 500).first().displayName)
        assertEquals(0, tracker.active(2000).size)
        assertEquals(2, tracker.prune(2000))
        assertEquals(PresenceTracker.colorFor("u1"), PresenceTracker.colorFor("u1"))
    }

    @Test fun commandPalette() {
        val commands = CommandPalette.fromShortcuts()
        val results = CommandPalette.search(commands, "dividir", "es")
        assertTrue(results.any { it.id == "edit.split" })
        val fuzzy = CommandPalette.search(commands, "rndrzr", "es")
        assertTrue(fuzzy.isNotEmpty())
        val recent =
            CommandPalette.search(
                commands,
                "",
                "es",
                recentIds = listOf("edit.split"),
            )
        assertEquals("edit.split", recent.first().id)
        assertNotNull(CommandPalette.score("abc", "a-b-c"))
        assertNull(CommandPalette.score("xyz", "abc"))
        assertTrue(
            CommandPalette.score("split", "split clip")!! >
                CommandPalette.score("split", "s p l i t")!!,
        )
    }

    @Test fun forms() {
        var form = FormState.loginForm()
        assertFalse(form.isValid)
        form = form.set("email", "no-es-email").blur("email")
        assertEquals("email", form.visibleError("email"))
        form = form.set("email", "jessica@example.com")
        assertNull(form.visibleError("email"))
        form = form.set("password", "x")
        assertTrue(form.isValid)
        assertTrue(form.isDirty)
        var register =
            FormState
                .registerForm()
                .set("displayName", "Jessica")
                .set("email", "j@example.com")
                .set("password", "short")
        assertFalse(register.isValid)
        register = register.set("password", "Una-Clave-Larga-42!")
        assertTrue(register.isValid, register.validateAll().fields.toString())
    }

    @Test fun accessibilityHelpers() {
        val items =
            listOf(
                Accessibility.Focusable("a", "A"),
                Accessibility.Focusable("b", "B", disabled = true),
                Accessibility.Focusable("c", "C", tabIndex = 1),
                Accessibility.Focusable("d", "D"),
            )
        assertEquals(listOf("c", "a", "d"), Accessibility.tabOrder(items).map { it.id })
        assertEquals("a", Accessibility.nextFocus(items, "c"))
        assertEquals("c", Accessibility.nextFocus(items, "a", backwards = true))
        assertEquals(2, Accessibility.rovingIndex(1, "Right", 5))
        assertEquals(4, Accessibility.rovingIndex(1, "End", 5))
        assertEquals(0, Accessibility.rovingIndex(1, "PageUp", 5))
        val announcement =
            Accessibility.announceClip(
                Clip("c", "t", "Intro", 90, 60),
                30,
                "es",
            )
        assertTrue(announcement.contains("Intro"))
        assertTrue(announcement.contains("00:00:03:00"))
    }
}

class CatalogsTest {
    @Test fun effectCatalogSanity() {
        assertTrue(EffectCatalog.ALL.size >= 85)
        assertEquals(
            EffectCatalog.ALL.size,
            EffectCatalog.ALL
                .map { it.id }
                .toSet()
                .size,
        )
        for (effect in EffectCatalog.ALL) {
            assertTrue(effect.params.isNotEmpty(), effect.id)
            assertTrue(effect.labelEs.isNotBlank() && effect.labelEn.isNotBlank(), effect.id)
            for (param in effect.params) {
                assertTrue(param.min <= param.defaultValue, "${effect.id}.${param.name}")
                assertTrue(param.defaultValue <= param.max, "${effect.id}.${param.name}")
            }
            val (values, issues) = effect.validate(emptyMap())
            assertTrue(issues.isEmpty(), effect.id)
            assertEquals(effect.defaults(), values)
        }
        assertTrue(
            EffectCatalog.families().containsAll(
                listOf("color", "blur", "audio", "transition", "text"),
            ),
        )
        assertTrue(EffectCatalog.search("desenfoque").isNotEmpty())
        val blur = EffectCatalog.byId("gaussian-blur")!!
        val (clamped, issues) = blur.validate(mapOf("radius" to 9999.0, "nope" to 1.0))
        assertEquals(200.0, clamped["radius"])
        assertEquals(1, issues.size)
        assertNotNull(EffectCatalog.appliedDefaults("karaoke"))
    }

    @Test fun fontCatalogSanity() {
        assertTrue(FontCatalog.FONTS.size >= 28)
        assertEquals(
            FontCatalog.FONTS.size,
            FontCatalog.FONTS
                .map { it.id }
                .toSet()
                .size,
        )
        for (style in FontCatalog.TEXT_STYLES) {
            assertNotNull(FontCatalog.font(style.fontId), style.id)
            assertTrue(style.contrastOk(), style.id)
        }
        assertEquals(700, FontCatalog.font("inter")!!.nearestWeight(650))
        assertTrue(FontCatalog.font("jetbrains-mono")!!.cssFamily().contains("monospace"))
        assertTrue(FontCatalog.byCategory("condensed").size >= 4)
        assertTrue(FontCatalog.search("mono").isNotEmpty())
    }

    @Test fun i18nCompleteness() {
        assertTrue(Messages.missingKeys().isEmpty(), Messages.missingKeys().joinToString())
        assertTrue(
            Messages.placeholderMismatches().isEmpty(),
            Messages.placeholderMismatches().joinToString(),
        )
        assertTrue(Messages.ES.size >= 100)
        assertEquals("Proyectos", Messages.get("es", "nav.projects"))
        assertEquals("Projects", Messages.get("en", "nav.projects"))
        assertEquals("3 videos", Messages.get("es", "project.videos", mapOf("count" to 3)))
        assertEquals("missing.key", Messages.get("es", "missing.key"))
    }

    @Test fun localeFormatting() {
        assertEquals("1.234.567", LocaleFormat.number(1234567.0, "es"))
        assertEquals("1,234,567", LocaleFormat.number(1234567.0, "en"))
        assertEquals("1.234,5", LocaleFormat.number(1234.5, "es", 1))
        assertEquals("50%", LocaleFormat.percent(0.5, "es"))
        assertEquals("30/12/2026", LocaleFormat.date(1798588800000, "es"))
        assertEquals("recién", LocaleFormat.relativeTime(1000, 2000, "es"))
        assertTrue(LocaleFormat.relativeTime(0, 3600_000, "es").contains("hora"))
        // civil-from-days round trip against known epoch dates
        assertEquals(Triple(1970, 1, 1), LocaleFormat.civilFromDays(0))
        assertEquals(Triple(2000, 2, 29), LocaleFormat.civilFromDays(11016))
        assertEquals(Triple(2026, 12, 30), LocaleFormat.civilFromDays(20817))
    }

    @Test fun onboardingTour() {
        assertEquals("welcome", Onboarding.nextStep(emptySet())!!.id)
        assertEquals(0.0, Onboarding.progress(emptySet()), 0.001)
        val all = Onboarding.EDITOR_TOUR.map { it.id }.toSet()
        assertNull(Onboarding.nextStep(all))
        assertEquals(1.0, Onboarding.progress(all), 0.001)
    }

    @Test fun documentValidatorAndChecklist() {
        val doc = sampleDocument()
        assertTrue(
            DocumentValidator
                .errors(doc, setOf("ast_1", "ast_2", "ast_3", "ast_4"))
                .isEmpty(),
        )
        val missing = DocumentValidator.validate(doc, setOf("ast_1"))
        assertTrue(missing.any { it.code == "missing-asset" })
        val checklist =
            DocumentValidator.renderChecklist(
                doc,
                ExportPresets.byId("reels-1080x1920")!!,
            )
        assertTrue(checklist.none { it.severity == DocumentIssue.Severity.ERROR })
        val square =
            DocumentValidator.renderChecklist(
                doc,
                ExportPresets.byId("square-1080")!!,
            )
        assertTrue(square.any { it.code == "scale" })
        val badProp =
            doc.copy(
                clips =
                    doc.clips.map {
                        if (it.id == "clip_a") {
                            it.copy(
                                properties =
                                    listOf(
                                        AnimatedProperty("opacity", listOf(Keyframe(10, 2.0), Keyframe(5, 0.5))),
                                    ),
                            )
                        } else {
                            it
                        }
                    },
            )
        val issues = DocumentValidator.validate(badProp)
        assertTrue(issues.any { it.code == "range" })
        assertTrue(issues.any { it.code == "keyframes" })
    }

    @Test fun bundleManifest() {
        val project =
            ProjectDto(
                "prj_1",
                "acc_1",
                "Hazlo",
                "hazlo",
                createdAtMs = 0,
                updatedAtMs = 0,
            )
        val video =
            VideoDto(
                "vid_1",
                "acc_1",
                "prj_1",
                "Video 1",
                createdAtMs = 0,
                updatedAtMs = 0,
                document = sampleDocument().toJson(),
            )
        val asset =
            AssetDto(
                "ast_1",
                "acc_1",
                "cover.png",
                AssetKind.IMAGE,
                "image/png",
                100,
                "a".repeat(64),
                createdAtMs = 0,
            )
        val bundle =
            BundleManifest(
                exportedAtMs = 1000,
                accountSlug = "jessica",
                project = project,
                videos = listOf(video),
                assets = listOf(asset),
            )
        val json = bundle.toJson()
        assertEquals(bundle.checksum(), json.string("checksum"))
        val restored = BundleManifest.fromJson(json)!!
        assertEquals("hazlo", restored.project.slug)
        assertEquals(1, restored.videos.size)
        assertEquals(listOf("assets/${"a".repeat(64)}.png" to "ast_1"), bundle.assetFiles())
        val plan = bundle.planImport(setOf("a".repeat(64)), setOf("hazlo"))
        assertEquals("Hazlo (imported)", plan.projectName)
        assertEquals(1, plan.assetsAlreadyPresent.size)
        assertEquals(0, plan.assetsToUpload.size)
        assertTrue(plan.warnings.any { it.contains("not in bundle") })
    }

    @Test fun searchRankingAndHighlight() {
        val hits =
            listOf(
                SearchRanking.Hit("video", "1", "Ciencia del hábito", 0, 0),
                SearchRanking.Hit("video", "2", "Hábitos atómicos", 0, 1000),
                SearchRanking.Hit("project", "3", "Otra cosa", 0, 2000),
            )
        val ranked = SearchRanking.rank("hábito", hits, 3000)
        assertEquals("1", ranked.first().id)
        assertTrue(ranked.none { it.id == "3" })
        assertEquals(
            listOf(0 until 7),
            SearchRanking.highlightRanges("Ciencia pura", "ciencia"),
        )
        assertTrue(SearchRanking.highlightRanges("Hola", "").isEmpty())
    }

    @Test fun billingUi() {
        assertEquals(4, BillingUi.PLANS.size)
        assertEquals(0.5, BillingUi.usageFraction(50, 100), 0.001)
        assertEquals("critical", BillingUi.usageLevel(0.95))
        assertEquals("ok", BillingUi.usageLevel(0.5))
        val account =
            AccountDto(
                "acc",
                "slug",
                "Name",
                PlanTier.FREE,
                0,
                "usr",
                storageUsedBytes = 2L shl 30,
            )
        assertEquals(
            PlanTier.CREATOR,
            BillingUi.recommendedUpgrade(account, projects = 10, members = 1),
        )
        val fine = AccountDto("acc", "slug", "Name", PlanTier.STUDIO, 0, "usr")
        assertNull(BillingUi.recommendedUpgrade(fine, projects = 10, members = 2))
    }

    @Test fun mediaMath() {
        val samples = FloatArray(1000) { kotlin.math.sin(it * 0.1).toFloat() }
        val peaks = Waveform.peaks(samples, 50)
        assertEquals(50, peaks.size)
        assertTrue(peaks.all { it.min <= it.max })
        assertTrue(peaks.maxOf { it.max } > 0.9f)
        assertEquals(-120.0, Waveform.toDb(0.0), 0.001)
        assertEquals(0.0, Waveform.toDb(1.0), 0.001)
        assertEquals(1.0, Waveform.fromDb(0.0), 0.001)
        assertTrue(Waveform.integratedLufs(samples) in -10.0..0.0)
        val meter = Waveform.meter(floatArrayOf(1.0f, -1.0f), -20.0, 10.0, 100)
        assertTrue(meter.clipping)
        val clip = Clip("c", "t", "C", 0, 300)
        val thumbs = ThumbnailStrip.framesForClip(clip, pxPerFrame = 1.0)
        assertTrue(thumbs.size in 2..4)
        assertEquals(0, thumbs.first())
        val list = VirtualList(itemHeightPx = 50, overscan = 2)
        val window = list.window(scrollTopPx = 500, viewportHeightPx = 500, itemCount = 100)
        assertEquals(8, window.firstIndex)
        assertEquals(5000, window.totalHeightPx)
        val grid = VirtualGrid(cellWidthPx = 100, cellHeightPx = 100, gapPx = 10)
        assertEquals(4, grid.columns(430))
        assertEquals(3, grid.rows(10, 430))
        val histogram = Histogram.luma(intArrayOf(0x000000, 0xFFFFFF, 0xFF0000))
        assertEquals(3, histogram.bins.sum())
        assertTrue(histogram.shadowClipFraction > 0)
        assertEquals(3, Dashboard.sparklinePoints(listOf(1.0, 3.0, 2.0), 100, 50).size)
        assertEquals(50.0, Dashboard.deltaPercent(150.0, 100.0)!!, 0.001)
        assertEquals("Buen día", Dashboard.greeting(9, "es"))
    }

    @Test fun commentsAndNotifications() {
        val comments =
            listOf(
                ReviewComment(
                    "c1",
                    "vid",
                    "u1",
                    "Ana",
                    "esto @beto miralo",
                    frame = 90,
                    createdAtMs = 0,
                ),
                ReviewComment(
                    "c2",
                    "vid",
                    "u2",
                    "Beto",
                    "de acuerdo",
                    createdAtMs = 100,
                    parentId = "c1",
                ),
                ReviewComment(
                    "c3",
                    "vid",
                    "u1",
                    "Ana",
                    "otro",
                    frame = 180,
                    createdAtMs = 200,
                    resolvedAtMs = 300,
                ),
            )
        assertEquals(listOf("beto"), ReviewComment.extractMentions(comments[0].body))
        val threads = ReviewThreads.threads(comments)
        assertEquals(2, threads.size)
        assertEquals(1, threads[0].replies.size)
        assertEquals(1, ReviewThreads.openCount(comments))
        assertEquals(listOf(90L to 1), ReviewThreads.markersOnTimeline(comments))
        val approval = VideoApproval("vid", 3, ApprovalState.APPROVED, "u1", 0)
        assertTrue(approval.canPublish(3))
        assertFalse(approval.canPublish(4))
        val center = NotificationCenter()
        center.push(Notification("n1", "u1", "render.done", "Listo", "", "/v/1", 0))
        center.push(Notification("n2", "u1", "render.done", "Listo", "", "/v/1", 1000))
        assertEquals(1, center.unreadCount("u1")) // collapsed duplicate
        assertTrue(center.markRead("u1", "n1", 2000))
        assertEquals(0, center.unreadCount("u1"))
    }
}
