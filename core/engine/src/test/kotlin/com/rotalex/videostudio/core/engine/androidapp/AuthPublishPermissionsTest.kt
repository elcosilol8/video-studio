package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AuthFlowsTest {
    @Test
    fun `email validation`() {
        assertEquals("user@example.com", validateEmail(" User@Example.COM ").valueOrNull())
        assertTrue(validateEmail("").isErr)
        assertTrue(validateEmail("no-at-sign").isErr)
        assertTrue(validateEmail("a@@b.com").isErr)
        assertTrue(validateEmail("a@b").isErr)
        assertTrue(validateEmail(".a@b.com").isErr)
        assertTrue(validateEmail("a@b..com").isErr)
    }

    @Test
    fun `password strength scoring`() {
        assertEquals(
            PasswordStrength.TOO_WEAK,
            assessPassword("abc").strength,
        )
        assertFalse(assessPassword("password123").acceptable)
        assertTrue(assessPassword("correct horse battery staple").acceptable)
        assertTrue(
            assessPassword("Xk9#mQ2\$vL8p").strength >= PasswordStrength.STRONG,
        )
        val reused = assessPassword("jessica2026!", email = "jessica@example.com")
        assertTrue(reused.issues.any { it.contains("email") })
    }

    @Test
    fun `sign in form state and lockout`() {
        var form = SignInForm(email = "a@b.com", password = "secret")
        assertTrue(form.canSubmit)
        form = form.onSubmitStarted()
        assertFalse(form.canSubmit)
        form = form.onSubmitFailed(AppError.Unauthorized("bad credentials"))
        assertEquals("", form.password) // cleared on failure
        assertEquals(0, form.lockoutSeconds())
        assertEquals(30, form.copy(attempts = 6).lockoutSeconds())
        assertEquals(600, form.copy(attempts = 20).lockoutSeconds())
    }

    @Test
    fun `sign up requires terms and acceptable password`() {
        val form =
            SignUpForm(
                displayName = "Jessica",
                email = "a@b.com",
                password = "correct horse battery",
                acceptedTerms = false,
            )
        assertFalse(form.canSubmit)
        assertTrue(form.copy(acceptedTerms = true).canSubmit)
    }

    @Test
    fun `otp entry paste backspace and resend cooldown`() {
        var otp = OtpState(sentAtMs = Fixtures.NOW, expiresAtMs = Fixtures.NOW + 600_000)
        otp =
            otp
                .input('1')
                .input('2')
                .input('x')
                .input('3')
        assertEquals("123", otp.code)
        otp = otp.backspace()
        assertEquals("12", otp.code)
        otp = otp.paste("Your code is 482 916!")
        assertEquals("482916", otp.code)
        assertTrue(otp.isComplete)
        assertFalse(otp.canResend(Fixtures.NOW + 10_000))
        assertTrue(otp.canResend(Fixtures.NOW + 31_000))
        val resent = otp.onResent(Fixtures.NOW + 31_000)
        assertEquals("", resent.code)
        assertEquals(1, resent.resends)
        assertTrue(resent.expiredAt(Fixtures.NOW + 31_000 + 600_001))
    }

    @Test
    fun `onboarding progression and skipping`() {
        var state = OnboardingState()
        assertEquals(OnboardingStep.WELCOME, state.step)
        state = state.next().next()
        assertEquals(OnboardingStep.NOTIFICATION_PRIMING, state.step)
        state = state.skip()
        assertTrue(state.skippedNotifications)
        assertEquals(OnboardingStep.FIRST_PROJECT, state.step)
        state = state.skip()
        assertTrue(state.isDone)
        assertEquals(100, state.progress.percent)
    }

    @Test
    fun `offered providers order`() {
        assertEquals(
            listOf(AuthProvider.PASSKEY, AuthProvider.GOOGLE, AuthProvider.EMAIL_PASSWORD),
            offeredProviders(passkeyAvailable = true, googleAvailable = true),
        )
        assertEquals(
            listOf(AuthProvider.EMAIL_PASSWORD),
            offeredProviders(passkeyAvailable = false, googleAvailable = false),
        )
    }
}

class PublishShareTest {
    @Test
    fun `caption assembly and remaining count`() {
        val draft =
            PublishDraft(
                videoId = Fixtures.videoId,
                platform = PublishPlatform.THREADS,
                caption = "New video",
                hashtags = listOf("kotlin", "#android"),
            )
        assertEquals("New video\n\n#kotlin #android", draft.fullCaption)
        assertEquals(500 - draft.fullCaption.length, draft.captionRemaining)
    }

    @Test
    fun `validation catches limits and scheduling errors`() {
        val draft =
            PublishDraft(
                videoId = Fixtures.videoId,
                platform = PublishPlatform.X,
                caption = "x".repeat(300),
                scheduledAtMs = Fixtures.NOW - 1_000,
            )
        val validation =
            validatePublishDraft(
                draft,
                Fixtures.video(),
                Fixtures.NOW,
                AccountRole.OWNER,
            )
        assertFalse(validation.canPublish)
        assertTrue(validation.errors.any { it.contains("over") })
        assertTrue(validation.errors.any { it.contains("past") })

        val viewerValidation =
            validatePublishDraft(
                draft.copy(caption = "ok", scheduledAtMs = null),
                Fixtures.video(),
                Fixtures.NOW,
                AccountRole.VIEWER,
            )
        assertFalse(viewerValidation.canPublish)
    }

    @Test
    fun `validation warns on aspect mismatch and duplicates`() {
        val draft =
            PublishDraft(
                videoId = Fixtures.videoId,
                platform = PublishPlatform.YOUTUBE,
                caption = "hello",
                hashtags = listOf("kotlin", "Kotlin"),
            )
        val validation =
            validatePublishDraft(
                draft,
                Fixtures.video(widthPx = 1080, heightPx = 1920),
                Fixtures.NOW,
                AccountRole.OWNER,
            )
        assertTrue(validation.canPublish)
        assertTrue(validation.warnings.any { it.contains("prefers") })
        assertTrue(validation.warnings.any { it.contains("Duplicate") })
    }

    @Test
    fun `hashtag and mention extraction`() {
        val caption = "Hola @jessica.dev mirá #Kotlin #android_dev #123"
        assertEquals(listOf("Kotlin", "android_dev", "123"), extractHashtags(caption))
        assertEquals(listOf("jessica.dev"), extractMentions(caption))
        assertEquals("kotlin", normaliseHashtag("#kotlin!"))
        assertEquals(null, normaliseHashtag("#!!!"))
    }

    @Test
    fun `caption truncation keeps words intact`() {
        val caption = "This is a fairly long caption about rendering videos"
        val truncated = truncateCaption(caption, 20)
        assertTrue(truncated.length <= 20)
        assertTrue(truncated.endsWith("…"))
        assertEquals("short", truncateCaption("short", 20))
    }

    @Test
    fun `share payload targets depend on file and link`() {
        val withFile =
            SharePayload(
                Fixtures.videoId,
                "Teaser",
                "content://media/1",
                null,
            )
        assertTrue(withFile.availableTargets().contains(ShareTarget.SYSTEM_SHARE))
        assertFalse(withFile.availableTargets().contains(ShareTarget.COPY_LINK))
        val withLink =
            SharePayload(
                Fixtures.videoId,
                "Teaser",
                null,
                "https://videostudio.app/v/vid-1",
            )
        assertTrue(withLink.availableTargets().contains(ShareTarget.COPY_LINK))
        val spec = withFile.intentSpec(ShareTarget.SYSTEM_SHARE)
        assertEquals("video/mp4", spec["type"])
    }

    @Test
    fun `scheduled posts due and next`() {
        val posts =
            listOf(
                ScheduledPost(
                    "p1",
                    PublishDraft(
                        Fixtures.videoId,
                        PublishPlatform.TIKTOK,
                        scheduledAtMs = Fixtures.NOW - 1_000,
                    ),
                ),
                ScheduledPost(
                    "p2",
                    PublishDraft(
                        Fixtures.videoId,
                        PublishPlatform.TIKTOK,
                        scheduledAtMs = Fixtures.NOW + 3_600_000,
                    ),
                ),
                ScheduledPost(
                    "p3",
                    PublishDraft(
                        Fixtures.videoId,
                        PublishPlatform.TIKTOK,
                        scheduledAtMs = Fixtures.NOW - 2_000,
                    ),
                    state = ScheduledPostState.PUBLISHED,
                ),
            )
        assertEquals(listOf("p1"), dueScheduledPosts(posts, Fixtures.NOW).map { it.id })
        assertEquals("p2", nextScheduledPost(posts, Fixtures.NOW)?.id)
    }
}

class PermissionsTest {
    @Test
    fun `permission state by api level`() {
        val oldDevice = PermissionTracker(apiLevel = 32)
        assertEquals(
            PermissionState.NOT_REQUIRED,
            oldDevice.stateOf(AppPermission.NOTIFICATIONS),
        )
        assertTrue(oldDevice.isGranted(AppPermission.NOTIFICATIONS))
        val newDevice = PermissionTracker(apiLevel = 34)
        assertEquals(
            PermissionState.NOT_DETERMINED,
            newDevice.stateOf(AppPermission.NOTIFICATIONS),
        )
    }

    @Test
    fun `ask strategy follows denial history`() {
        var tracker = PermissionTracker(apiLevel = 34)
        assertEquals(
            AskStrategy.PRIME_THEN_ASK,
            tracker.askStrategy(AppPermission.CAMERA),
        )
        tracker = tracker.onResult(AppPermission.CAMERA, granted = false, shouldShowRationale = true)
        assertEquals(
            AskStrategy.SHOW_RATIONALE_THEN_ASK,
            tracker.askStrategy(AppPermission.CAMERA),
        )
        tracker = tracker.onResult(AppPermission.CAMERA, granted = false, shouldShowRationale = false)
        assertEquals(
            AskStrategy.OPEN_SYSTEM_SETTINGS,
            tracker.askStrategy(AppPermission.CAMERA),
        )
        tracker = tracker.onResult(AppPermission.CAMERA, granted = true, shouldShowRationale = false)
        assertEquals(
            AskStrategy.ALREADY_GRANTED,
            tracker.askStrategy(AppPermission.CAMERA),
        )
        assertEquals(3, tracker.askCounts[AppPermission.CAMERA])
    }

    @Test
    fun `feature availability degrades gracefully`() {
        val tracker = PermissionTracker(apiLevel = 34)
        val gallery = featureAvailability(GatedFeature.IN_APP_GALLERY, tracker)
        assertFalse(gallery.available)
        assertEquals(AppPermission.MEDIA_VIDEO, gallery.missingPermission)
        assertTrue(gallery.alternative!!.contains("picker", ignoreCase = true))

        val granted =
            tracker.onResult(
                AppPermission.MEDIA_VIDEO,
                granted = true,
                shouldShowRationale = false,
            )
        assertTrue(featureAvailability(GatedFeature.IN_APP_GALLERY, granted).available)
    }

    @Test
    fun `recent searches dedup and suggest`() {
        val recent = RecentSearches(capacity = 3)
        recent.record("kotlin")
        recent.record("android")
        recent.record("Kotlin")
        assertEquals(listOf("Kotlin", "android"), recent.all())
        recent.record("render")
        recent.record("presets")
        assertEquals(3, recent.size)
        assertEquals(listOf("presets"), recent.suggestions("pre"))
        assertEquals(recent.all(), recent.suggestions(""))
    }
}

class ErrorsTelemetryTest {
    @Test
    fun `error presentation maps to actions`() {
        assertEquals(
            ErrorAction.SIGN_IN,
            presentError(AppError.Unauthorized("x")).primaryAction,
        )
        assertEquals(
            ErrorSurface.SILENT,
            presentError(AppError.Cancelled(byUser = true)).showAs,
        )
        val offline = presentError(AppError.Offline(queued = true))
        assertTrue(offline.message.contains("sync"))
        val quota = presentError(AppError.QuotaExceeded("projects", 3))
        assertEquals(ErrorAction.UPGRADE, quota.primaryAction)
    }

    @Test
    fun `telemetry queue honours opt out and batching`() {
        val queue = TelemetryQueue(capacity = 10, batchSize = 2)
        queue.enqueue(
            AnalyticsEvent.ScreenViewed("home"),
            Fixtures.NOW,
            "s1",
            enabled = false,
        )
        assertEquals(0, queue.size)
        assertEquals(1, queue.droppedCount)
        queue.enqueue(
            AnalyticsEvent.ScreenViewed("home"),
            Fixtures.NOW,
            "s1",
            enabled = true,
        )
        assertFalse(queue.flushDue(Fixtures.NOW))
        assertTrue(queue.flushDue(Fixtures.NOW + 10 * 60_000))
        queue.enqueue(
            AnalyticsEvent.ProjectCreated(fromTemplate = true),
            Fixtures.NOW,
            "s1",
            enabled = true,
        )
        assertTrue(queue.flushDue(Fixtures.NOW))
        assertEquals(2, queue.drainBatch().size)
        queue.enqueue(
            AnalyticsEvent.FeatureUsed("export"),
            Fixtures.NOW,
            "s1",
            enabled = true,
        )
        queue.purge()
        assertEquals(0, queue.size)
    }

    @Test
    fun `log scrubber removes emails tokens and paths`() {
        val scrubbed =
            LogScrubber.scrub(
                "user jessica@example.com token Bearer abc.def-123 path /storage/emulated/0/secret.mp4",
            )
        assertFalse(scrubbed.contains("jessica@example.com"))
        assertFalse(scrubbed.contains("abc.def-123"))
        assertFalse(scrubbed.contains("/storage"))
        assertTrue(scrubbed.contains("<email>"))
    }

    @Test
    fun `ring log caps and exports scrubbed`() {
        val log = RingLog(capacity = 2)
        log.log(LogLevel.INFO, "sync", "started", Fixtures.NOW)
        log.log(LogLevel.WARN, "sync", "retry for a@b.com", Fixtures.NOW)
        log.log(LogLevel.ERROR, "sync", "failed", Fixtures.NOW)
        assertEquals(2, log.size)
        assertFalse(log.export().contains("a@b.com"))
        assertEquals(1, log.entries(LogLevel.ERROR).size)
    }
}
