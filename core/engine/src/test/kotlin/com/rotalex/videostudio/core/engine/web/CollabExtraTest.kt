package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class CollabApiTest {
    private lateinit var f: Fixture
    private lateinit var projectId: String
    private lateinit var videoId: String

    @BeforeEach fun setup() {
        f = Fixture()
        f.register()
        f.repo.updateAccount(f.repo.accountById(f.accountId)!!.copy(plan = PlanTier.STUDIO))
        projectId = f.createProject()
        videoId = f.createVideo(projectId)
    }

    @Test fun webhooksCrudAndTestDelivery() {
        val created =
            f.post(
                "/api/v1/accounts/${f.accountId}/webhooks",
                """{"url":"https://example.com/hook","events":["render.done"]}""",
            )
        assertStatus(201, created)
        val secret = created.json().string("secret")!!
        assertTrue(secret.startsWith("whsec_"))
        val webhookId = created.json().obj("webhook")!!.string("id")!!
        val listed = f.get("/api/v1/accounts/${f.accountId}/webhooks")
        assertFalse(listed.bodyText.contains(secret))
        val test = f.post("/api/v1/accounts/${f.accountId}/webhooks/$webhookId/test")
        assertStatus(200, test)
        val payload = test.json().obj("payload")!!
        assertTrue(
            Webhooks.verify(
                secret,
                payload.render(),
                test.json().string("signature")!!,
                f.nowMs / 1000,
            ),
        )
        val badUrl =
            f.post(
                "/api/v1/accounts/${f.accountId}/webhooks",
                """{"url":"http://example.com/hook"}""",
            )
        assertProblem(badUrl, 422, "validation-failed")
        val badEvent =
            f.post(
                "/api/v1/accounts/${f.accountId}/webhooks",
                """{"url":"https://example.com/h","events":["moon.landing"]}""",
            )
        assertProblem(badEvent, 422, "validation-failed")
        assertStatus(204, f.delete("/api/v1/accounts/${f.accountId}/webhooks/$webhookId"))
    }

    @Test fun commentsThreadsResolveDelete() {
        val created =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/comments",
                """{"body":"El hook tarda @editora","frame":90}""",
            )
        assertStatus(201, created)
        val commentId = created.json().string("id")!!
        assertEquals(
            listOf("editora"),
            created
                .json()
                .arr("mentions")!!
                .items
                .map { it.asString() },
        )
        val reply =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/comments",
                """{"body":"Lo acorto","parentId":"$commentId"}""",
            )
        assertStatus(201, reply)
        val listed = f.get("/api/v1/accounts/${f.accountId}/videos/$videoId/comments")
        assertEquals(1, listed.json().int("openCount"))
        assertEquals(
            1,
            listed
                .json()
                .arr("threads")!!
                .items[0]
                .asObject()!!
                .arr("replies")!!
                .items.size,
        )
        val resolved =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/comments/$commentId/resolve",
            )
        assertStatus(200, resolved)
        assertNotNull(resolved.json().long("resolvedAt"))
        val openOnly =
            f.get(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/comments?includeResolved=false",
            )
        assertEquals(
            0,
            openOnly
                .json()
                .arr("threads")!!
                .items.size,
        )
        assertStatus(
            204,
            f.delete(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/comments/$commentId",
            ),
        )
        val after = f.get("/api/v1/accounts/${f.accountId}/videos/$videoId/comments")
        assertEquals(
            0,
            after
                .json()
                .arr("threads")!!
                .items.size,
        )
    }

    @Test fun shareLinksPublicResolveAndRevoke() {
        val created =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/share-links",
                """{"access":"comment","expiresInDays":7}""",
            )
        assertStatus(201, created)
        val token = created.json().string("token")!!
        val linkId = created.json().obj("shareLink")!!.string("id")!!
        val resolved = f.get("/api/v1/share/$token", authenticated = false)
        assertStatus(200, resolved)
        assertEquals("comment", resolved.json().string("access"))
        val oembed =
            f.get(
                "/api/v1/oembed?url=https://app.example.com/share/$token",
                authenticated = false,
            )
        assertStatus(200, oembed)
        assertEquals("video", oembed.json().string("type"))
        assertTrue(oembed.json().string("html")!!.contains("iframe"))
        assertStatus(
            204,
            f.delete(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/share-links/$linkId",
            ),
        )
        assertProblem(
            f.get("/api/v1/share/$token", authenticated = false),
            404,
            "not-found",
        )
    }

    @Test fun shareLinkPasswordAndExpiry() {
        val created =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/share-links",
                """{"access":"view","password":"clave-compartida","expiresInDays":1}""",
            )
        val token = created.json().string("token")!!
        assertProblem(
            f.get("/api/v1/share/$token", authenticated = false),
            404,
            "not-found",
        )
        assertStatus(
            200,
            f.get(
                "/api/v1/share/$token?password=clave-compartida",
                authenticated = false,
            ),
        )
        f.nowMs += 2 * 24 * 3600_000L
        assertProblem(
            f.get(
                "/api/v1/share/$token?password=clave-compartida",
                authenticated = false,
            ),
            404,
            "not-found",
        )
    }

    @Test fun notificationsEndpoints() {
        f.api.notifications.push(
            Notification(
                "ntf_1",
                f.userId,
                "render.done",
                "Render listo",
                "",
                "/videos/$videoId",
                f.nowMs,
                accountId = f.accountId,
            ),
        )
        val listed = f.get("/api/v1/notifications")
        assertStatus(200, listed)
        assertEquals(1, listed.json().int("unreadCount"))
        assertStatus(204, f.post("/api/v1/notifications/ntf_1/read"))
        assertEquals(0, f.get("/api/v1/notifications").json().int("unreadCount"))
        f.api.notifications.push(
            Notification(
                "ntf_2",
                f.userId,
                "invite",
                "Invitación",
                "",
                null,
                f.nowMs,
            ),
        )
        val readAll = f.post("/api/v1/notifications/read-all")
        assertEquals(1, readAll.json().int("marked"))
    }

    @Test fun featureFlagsEndpoint() {
        val response = f.get("/api/v1/accounts/${f.accountId}/features")
        assertStatus(200, response)
        val features =
            response
                .json()
                .arr("features")!!
                .items
                .map { it.asString() }
        assertTrue("web-editor-v2" in features)
        assertFalse("ai-voice" in features)
        val flags = FeatureFlags.DEFAULTS
        assertEquals(
            flags.isEnabled("collab-presence", "acc_x"),
            flags.isEnabled("collab-presence", "acc_x"),
        )
    }

    @Test fun accountSettingsModel() {
        val settings = AccountSettings()
        assertTrue(settings.validate().isEmpty())
        val updated =
            AccountSettings.fromJson(
                jsonObj {
                    "defaultFps" to 24
                    "brandColors" to listOf("#FFC300").toJsonArray()
                    "weeklyDigest" to true
                },
            )
        assertEquals(24, updated.defaultFps)
        assertTrue(updated.weeklyDigest)
        assertEquals(settings.defaultPresetId, updated.defaultPresetId)
        val bad = settings.copy(defaultPresetId = "nope", brandColors = listOf("not-a-color"))
        assertEquals(2, bad.validate().size)
        assertEquals(updated, AccountSettings.fromJson(updated.toJson()))
    }
}

class PanelsExtraTest {
    @Test fun effectStackOperations() {
        var stack = EffectStackState("clip_a")
        stack = stack.add("gaussian-blur").add("vignette").add("nope")
        assertEquals(2, stack.effects.size)
        stack = stack.setParam(0, "radius", 9999.0)
        assertEquals(200.0, stack.effects[0].values["radius"])
        stack = stack.toggle(1)
        assertEquals(1, stack.enabledEffects().size)
        stack = stack.move(1, 0)
        assertEquals("vignette", stack.effects[0].effectId)
        stack = stack.duplicate(0)
        assertEquals(3, stack.effects.size)
        stack = stack.setMix(0, 2.0)
        assertEquals(1.0, stack.effects[0].mix)
        stack = stack.remove(0)
        assertEquals(2, stack.effects.size)
        assertTrue(stack.toJson().render().contains("clip_a"))
    }

    @Test fun mixerGainsAndSolo() {
        val mixer =
            MixerState(
                listOf(
                    MixerChannel("music", "Music", volumeDb = -6.0, pan = 0.0, peakDb = -3.0),
                    MixerChannel("voice", "Voice", volumeDb = 0.0, pan = -1.0, peakDb = -6.0),
                ),
            )
        val (left, right) = mixer.gains(mixer.channels[1])
        assertTrue(left > right)
        assertEquals(2, mixer.audibleChannels().size)
        val soloed = mixer.update("voice") { it.copy(solo = true) }
        assertEquals(listOf("voice"), soloed.audibleChannels().map { it.trackId })
        assertEquals(0.0 to 0.0, soloed.gains(soloed.channels[0]))
        val muted = mixer.copy(masterMuted = true)
        assertTrue(muted.audibleChannels().isEmpty())
        val fromDoc = MixerState.fromDocument(sampleDocument())
        assertEquals(1, fromDoc.channels.size)
        assertEquals("trk_audio", fromDoc.channels[0].trackId)
    }

    @Test fun textPanel() {
        var panel = TextPanelState(text = "Una frase bastante larga para probar el ajuste")
        panel = panel.applyStyle("karaoke-bold")
        assertEquals("montserrat", panel.fontId)
        assertTrue(panel.estimatedLines(1080) >= 2)
        assertTrue(panel.fitsCanvas(1080, 1920))
        assertTrue(panel.validate().isEmpty())
        assertEquals("HOLA", panel.copy(text = "hola", uppercase = true).displayText())
        val huge = panel.copy(fontSizePx = 400, text = "x".repeat(500))
        assertFalse(huge.fitsCanvas(1080, 1920))
    }

    @Test fun colorGrade() {
        assertTrue(ColorGradeState().isNeutral())
        val pixel = Rgba(128, 100, 80)
        assertEquals(pixel, ColorGradeState().applyToPixel(pixel))
        val noir = ColorGradeState.PRESETS["noir"]!!.applyToPixel(pixel)
        assertTrue(kotlin.math.abs(noir.r - noir.g) < kotlin.math.abs(pixel.r - pixel.g))
        val warm = ColorGradeState.PRESETS["warm"]!!.applyToPixel(pixel)
        assertTrue(warm.r >= pixel.r)
        val bright = ColorGradeState(exposure = 50.0).applyToPixel(pixel)
        assertTrue(bright.r > pixel.r)
    }

    @Test fun batchRender() {
        val videos =
            listOf(
                VideoDto(
                    "v1",
                    "acc",
                    "prj",
                    "Uno",
                    durationMs = 30_000,
                    createdAtMs = 0,
                    updatedAtMs = 0,
                ),
                VideoDto(
                    "v2",
                    "acc",
                    "prj",
                    "Dos",
                    durationMs = 120_000,
                    createdAtMs = 0,
                    updatedAtMs = 0,
                ),
            )
        val batch = BatchRenderState(listOf("v1", "v2"), staggerMinutes = 30)
        assertTrue(batch.validate(videos).any { it.contains("Dos") })
        assertTrue(BatchRenderState(listOf("v1")).validate(videos).isEmpty())
        assertEquals(300_000, batch.estimatedTotalMs(videos))
        assertEquals(listOf(0L, 1800_000L), batch.scheduleTimes(0))
        assertTrue(BatchRenderState().validate(videos).isNotEmpty())
    }

    @Test fun sharingEmbedAndOg() {
        val html = Sharing.embedHtml("https://app.example.com", "shr_token")
        assertTrue(html.contains("https://app.example.com/embed/shr_token"))
        assertTrue(html.contains("allowfullscreen"))
        val og =
            Sharing.openGraph(
                "Título",
                "Descripción",
                "https://x/v",
                "https://x/img.png",
                "https://x/v.mp4",
            )
        assertEquals("video.other", og["og:type"])
        assertEquals("player", og["twitter:card"])
    }
}
